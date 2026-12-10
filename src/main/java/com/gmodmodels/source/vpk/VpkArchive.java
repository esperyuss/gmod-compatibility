package com.gmodmodels.source.vpk;

import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Lazy {@link FileChannel} reader for Valve Pack ({@code .vpk}) v1 and v2 archives.
 *
 * <p>Only the directory tree is parsed into lightweight {@link Entry} metadata; file payloads
 * (including inline {@code preloadBytes} and chunk {@code _NNN.vpk} data) are read lazily on demand
 * without retaining persistent OS file handles.
 */
public final class VpkArchive {
    public static final int VPK_SIGNATURE = 0x55AA1234;
    public static final int INLINE_ARCHIVE_INDEX = 0x7FFF;
    private static final int ENTRY_TERMINATOR = 0xFFFF;
    private static final Set<String> ASSET_ONLY_EXTENSIONS = Set.of("vmt", "vtf", "mdl", "vvd", "vtx", "ani");

    public record Entry(
            String path,
            int archiveIndex,
            long entryOffset,
            int entryLength,
            int preloadOffset,
            int preloadBytes
    ) {
    }

    private final Path dirVpkPath;
    private final int version;
    private final int headerSize;
    private final long treeSize;
    private final boolean assetOnly;
    private final Map<String, Entry> entries;

    private VpkArchive(
            Path dirVpkPath,
            int version,
            int headerSize,
            long treeSize,
            boolean assetOnly,
            Map<String, Entry> entries
    ) {
        this.dirVpkPath = dirVpkPath;
        this.version = version;
        this.headerSize = headerSize;
        this.treeSize = treeSize;
        this.assetOnly = assetOnly;
        this.entries = Collections.unmodifiableMap(entries);
    }

    public static VpkArchive open(Path dirVpkPath) throws IOException {
        return open(dirVpkPath, false);
    }

    public static VpkArchive open(Path dirVpkPath, boolean assetOnly) throws IOException {
        Objects.requireNonNull(dirVpkPath, "dirVpkPath");
        long fileSize = Files.size(dirVpkPath);
        if (fileSize < 12) {
            throw new IOException("VPK file too small: " + dirVpkPath);
        }

        int version;
        int headerSize;
        long treeSize;
        byte[] treeBytes;

        try (FileChannel channel = FileChannel.open(dirVpkPath, StandardOpenOption.READ)) {
            ByteBuffer hdr = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
            hdr.limit(12);
            readFully(channel, hdr, 0L, dirVpkPath);
            hdr.flip();

            int signature = hdr.getInt();
            if (signature != VPK_SIGNATURE) {
                throw new IOException("Invalid VPK signature 0x" + Integer.toHexString(signature) + " in " + dirVpkPath);
            }
            version = hdr.getInt();
            treeSize = hdr.getInt() & 0xFFFFFFFFL;

            if (version == 1) {
                headerSize = 12;
            } else if (version == 2) {
                if (fileSize < 28) {
                    throw new IOException("Truncated VPK v2 header in " + dirVpkPath);
                }
                headerSize = 28;
            } else {
                throw new IOException("Unsupported VPK version " + version + " in " + dirVpkPath);
            }

            if (treeSize > Integer.MAX_VALUE - 8 || headerSize + treeSize > fileSize) {
                throw new IOException("Invalid or truncated VPK directory tree in " + dirVpkPath);
            }

            treeBytes = new byte[(int) treeSize];
            if (treeBytes.length > 0) {
                readFully(channel, ByteBuffer.wrap(treeBytes), headerSize, dirVpkPath);
            }
        }

        Map<String, Entry> entryMap = parseDirectoryTree(treeBytes, headerSize, assetOnly, dirVpkPath);
        return new VpkArchive(dirVpkPath, version, headerSize, treeSize, assetOnly, entryMap);
    }

    private static Map<String, Entry> parseDirectoryTree(
            byte[] tree,
            int headerSize,
            boolean assetOnly,
            Path dirVpkPath
    ) throws IOException {
        Map<String, Entry> map = new LinkedHashMap<>();
        ByteBuffer buf = ByteBuffer.wrap(tree).order(ByteOrder.LITTLE_ENDIAN);
        int len = tree.length;
        int pos = 0;

        while (pos < len) {
            int extEnd = findNull(tree, pos);
            if (extEnd < 0) {
                throw new IOException("Unterminated extension string in VPK tree: " + dirVpkPath);
            }
            String ext = new String(tree, pos, extEnd - pos, StandardCharsets.UTF_8);
            pos = extEnd + 1;
            if (ext.isEmpty()) {
                break;
            }

            String extLower = ext.toLowerCase(Locale.ROOT);
            boolean keepExtension = !assetOnly || ASSET_ONLY_EXTENSIONS.contains(extLower);
            String extSuffix = ext.equals(" ") ? "" : "." + ext;

            while (pos < len) {
                int dirEnd = findNull(tree, pos);
                if (dirEnd < 0) {
                    throw new IOException("Unterminated path string in VPK tree: " + dirVpkPath);
                }
                String dir = new String(tree, pos, dirEnd - pos, StandardCharsets.UTF_8);
                pos = dirEnd + 1;
                if (dir.isEmpty()) {
                    break;
                }

                boolean isRootDir = dir.equals(" ");

                while (pos < len) {
                    int nameEnd = findNull(tree, pos);
                    if (nameEnd < 0) {
                        throw new IOException("Unterminated filename string in VPK tree: " + dirVpkPath);
                    }
                    String name = new String(tree, pos, nameEnd - pos, StandardCharsets.UTF_8);
                    pos = nameEnd + 1;
                    if (name.isEmpty()) {
                        break;
                    }

                    if (pos + 18 > len) {
                        throw new IOException("Truncated VPK entry header in " + dirVpkPath);
                    }
                    // crc (4 bytes) skipped at pos
                    int preloadBytes = buf.getShort(pos + 4) & 0xFFFF;
                    int archiveIndex = buf.getShort(pos + 6) & 0xFFFF;
                    long entryOffset = buf.getInt(pos + 8) & 0xFFFFFFFFL;
                    long entryLengthLong = buf.getInt(pos + 12) & 0xFFFFFFFFL;
                    int terminator = buf.getShort(pos + 16) & 0xFFFF;
                    pos += 18;

                    if (terminator != ENTRY_TERMINATOR) {
                        throw new IOException("Invalid VPK entry terminator 0x"
                                + Integer.toHexString(terminator) + " in " + dirVpkPath);
                    }
                    if (pos + preloadBytes > len) {
                        throw new IOException("Truncated VPK preload section in " + dirVpkPath);
                    }

                    int preloadOffset = headerSize + pos;
                    pos += preloadBytes;

                    if (keepExtension && entryLengthLong <= Integer.MAX_VALUE - preloadBytes) {
                        String rawPath = isRootDir ? (name + extSuffix) : (dir + "/" + name + extSuffix);
                        String normPath = SourceVfs.normalize(rawPath);
                        if (!normPath.isEmpty()) {
                            map.putIfAbsent(normPath, new Entry(
                                    normPath,
                                    archiveIndex,
                                    entryOffset,
                                    (int) entryLengthLong,
                                    preloadOffset,
                                    preloadBytes
                            ));
                        }
                    }
                }
            }
        }
        return map;
    }

    public byte[] readEntry(Entry entry) throws IOException {
        Objects.requireNonNull(entry, "entry");
        long totalLong = (long) entry.preloadBytes() + (long) entry.entryLength();
        if (entry.preloadBytes() < 0 || entry.entryLength() < 0 || totalLong > Integer.MAX_VALUE - 8) {
            throw new IOException("Invalid VPK entry size for " + entry.path() + ": " + totalLong);
        }

        byte[] out = new byte[(int) totalLong];
        if (out.length == 0) {
            return out;
        }

        if (entry.archiveIndex() == INLINE_ARCHIVE_INDEX) {
            try (FileChannel channel = FileChannel.open(dirVpkPath, StandardOpenOption.READ)) {
                if (entry.preloadBytes() > 0) {
                    ByteBuffer preloadBuf = ByteBuffer.wrap(out, 0, entry.preloadBytes());
                    readFully(channel, preloadBuf, entry.preloadOffset(), dirVpkPath);
                }
                if (entry.entryLength() > 0) {
                    long inlineOffset = (long) headerSize + treeSize + entry.entryOffset();
                    ByteBuffer bodyBuf = ByteBuffer.wrap(out, entry.preloadBytes(), entry.entryLength());
                    readFully(channel, bodyBuf, inlineOffset, dirVpkPath);
                }
            }
            return out;
        }

        if (entry.preloadBytes() > 0) {
            try (FileChannel dirChannel = FileChannel.open(dirVpkPath, StandardOpenOption.READ)) {
                ByteBuffer preloadBuf = ByteBuffer.wrap(out, 0, entry.preloadBytes());
                readFully(dirChannel, preloadBuf, entry.preloadOffset(), dirVpkPath);
            }
        }

        if (entry.entryLength() > 0) {
            Path chunkPath = resolveChunkPath(dirVpkPath, entry.archiveIndex());
            try (FileChannel chunkChannel = FileChannel.open(chunkPath, StandardOpenOption.READ)) {
                ByteBuffer bodyBuf = ByteBuffer.wrap(out, entry.preloadBytes(), entry.entryLength());
                readFully(chunkChannel, bodyBuf, entry.entryOffset(), chunkPath);
            }
        }
        return out;
    }

    public static Path resolveChunkPath(Path dirVpkPath, int archiveIndex) {
        String fileName = dirVpkPath.getFileName().toString();
        String lower = fileName.toLowerCase(Locale.ROOT);
        String chunkSuffix = String.format(Locale.ROOT, "_%03d.vpk", archiveIndex);
        String chunkName;
        if (lower.endsWith("_dir.vpk")) {
            chunkName = fileName.substring(0, fileName.length() - "_dir.vpk".length()) + chunkSuffix;
        } else if (lower.endsWith(".vpk")) {
            chunkName = fileName.substring(0, fileName.length() - ".vpk".length()) + chunkSuffix;
        } else {
            chunkName = fileName + chunkSuffix;
        }
        Path parent = dirVpkPath.getParent();
        return parent != null ? parent.resolve(chunkName) : Path.of(chunkName);
    }

    public boolean contains(String normalizedLowerPath) {
        if (normalizedLowerPath == null || normalizedLowerPath.isEmpty()) {
            return false;
        }
        return entries.containsKey(normalizedLowerPath);
    }

    public @Nullable Entry findEntry(String normalizedLowerPath) {
        if (normalizedLowerPath == null || normalizedLowerPath.isEmpty()) {
            return null;
        }
        return entries.get(normalizedLowerPath);
    }

    public List<String> listMdlPaths() {
        if (assetOnly) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String key : entries.keySet()) {
            if (key.endsWith(".mdl")) {
                result.add(key);
            }
        }
        return result;
    }

    public int entryCount() {
        return entries.size();
    }

    public int version() {
        return version;
    }

    public Path dirPath() {
        return dirVpkPath;
    }

    private static int findNull(byte[] data, int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == 0) {
                return i;
            }
        }
        return -1;
    }

    private static void readFully(FileChannel channel, ByteBuffer dst, long position, Path source) throws IOException {
        long pos = position;
        while (dst.hasRemaining()) {
            int read = channel.read(dst, pos);
            if (read < 0) {
                throw new IOException("Unexpected EOF reading VPK " + source + " at offset " + pos);
            }
            pos += read;
        }
    }
}
