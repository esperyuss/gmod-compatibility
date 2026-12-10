package com.gmodmodels.source.gma;

import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
 * Parser and lazy {@link FileChannel} reader for Garry's Mod Addon ({@code .gma}, GMAD v1-v3) archives.
 *
 * <p>Reads only the header and file table eagerly; individual file payloads are read lazily on demand
 * via positional {@link FileChannel} reads so large addons do not consume heap memory or hold persistent
 * Windows file locks.
 */
public final class GmaArchive {
    private static final byte[] MAGIC = {'G', 'M', 'A', 'D'};
    private static final int MAX_HEADER_STRING_BYTES = 1024 * 64;
    private static final int MAX_ENTRIES = 100_000;
    private static final int MAX_ADDON_FILENAME_LEN = 120;
    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"
    );

    public record Entry(
            String path,
            long offset,
            long size,
            int crc
    ) {
    }

    private final Path archivePath;
    private final int version;
    private final long steamId;
    private final long timestamp;
    private final List<String> requiredContent;
    private final String name;
    private final String description;
    private final String author;
    private final int addonVersion;
    private final long dataOffset;
    private final List<Entry> entries;
    private final Map<String, Entry> entryMap;

    private GmaArchive(
            Path archivePath,
            int version,
            long steamId,
            long timestamp,
            List<String> requiredContent,
            String name,
            String description,
            String author,
            int addonVersion,
            long dataOffset,
            List<Entry> entries,
            Map<String, Entry> entryMap
    ) {
        this.archivePath = archivePath;
        this.version = version;
        this.steamId = steamId;
        this.timestamp = timestamp;
        this.requiredContent = List.copyOf(requiredContent);
        this.name = name;
        this.description = description;
        this.author = author;
        this.addonVersion = addonVersion;
        this.dataOffset = dataOffset;
        this.entries = List.copyOf(entries);
        this.entryMap = Collections.unmodifiableMap(entryMap);
    }

    public static GmaArchive open(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        long fileSize = Files.size(path);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            ChannelReader reader = new ChannelReader(channel, fileSize);
            byte[] magic = reader.readBytes(4);
            for (int i = 0; i < 4; i++) {
                if (magic[i] != MAGIC[i]) {
                    throw new IOException("Invalid GMA magic in " + path);
                }
            }

            int version = reader.readUnsignedByte();
            if (version < 1 || version > 3) {
                throw new IOException("Unsupported GMA version " + version + " in " + path);
            }

            long steamId = reader.readLongLE();
            long timestamp = reader.readLongLE();

            List<String> required = new ArrayList<>();
            if (version > 1) {
                while (true) {
                    String content = reader.readCString();
                    if (content.isEmpty()) {
                        break;
                    }
                    required.add(content);
                }
            }

            String addonName = reader.readCString();
            String addonDescription = reader.readCString();
            String addonAuthor = reader.readCString();
            int addonVer = reader.readIntLE();

            List<RawFileEntry> rawEntries = new ArrayList<>();
            long runningOffset = 0L;
            while (rawEntries.size() < MAX_ENTRIES) {
                long fileNumber = reader.readUnsignedIntLE();
                if (fileNumber == 0L) {
                    break;
                }
                String entryPath = normalizePath(reader.readCString());
                long entrySize = reader.readLongLE();
                int entryCrc = reader.readIntLE();
                if (entrySize < 0) {
                    throw new IOException("Negative GMA entry size for " + entryPath + " in " + path);
                }
                rawEntries.add(new RawFileEntry(entryPath, runningOffset, entrySize, entryCrc));
                runningOffset += entrySize;
            }

            long payloadStart = reader.position();
            if (payloadStart + runningOffset > fileSize) {
                throw new IOException("Truncated GMA payload in " + path);
            }

            List<Entry> builtEntries = new ArrayList<>(rawEntries.size());
            Map<String, Entry> map = new LinkedHashMap<>(rawEntries.size());
            for (RawFileEntry raw : rawEntries) {
                Entry entry = new Entry(raw.path(), payloadStart + raw.relativeOffset(), raw.size(), raw.crc());
                builtEntries.add(entry);
                if (!raw.path().isEmpty()) {
                    map.putIfAbsent(raw.path().toLowerCase(Locale.ROOT), entry);
                }
            }

            return new GmaArchive(
                    path,
                    version,
                    steamId,
                    timestamp,
                    required,
                    addonName,
                    addonDescription,
                    addonAuthor,
                    addonVer,
                    payloadStart,
                    builtEntries,
                    map
            );
        }
    }

    public Path archivePath() {
        return archivePath;
    }

    public int version() {
        return version;
    }

    public long steamId() {
        return steamId;
    }

    public long timestamp() {
        return timestamp;
    }

    public List<String> requiredContent() {
        return requiredContent;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public String author() {
        return author;
    }

    public int addonVersion() {
        return addonVersion;
    }

    public long dataOffset() {
        return dataOffset;
    }

    public List<Entry> entries() {
        return entries;
    }

    public Entry findEntry(String virtualPath) {
        if (virtualPath == null || virtualPath.isBlank()) {
            return null;
        }
        return entryMap.get(normalizePath(virtualPath).toLowerCase(Locale.ROOT));
    }

    public boolean contains(String virtualPath) {
        return findEntry(virtualPath) != null;
    }

    public byte[] readEntry(String virtualPath) throws IOException {
        Entry entry = findEntry(virtualPath);
        if (entry == null) {
            throw new IOException("Entry not found in GMA " + archivePath.getFileName() + ": " + virtualPath);
        }
        return readEntry(entry);
    }

    public byte[] readEntry(Entry entry) throws IOException {
        Objects.requireNonNull(entry, "entry");
        if (entry.size() > Integer.MAX_VALUE - 8) {
            throw new IOException("GMA entry too large to load into byte array: " + entry.path() + " (" + entry.size() + ")");
        }
        int len = (int) entry.size();
        byte[] result = new byte[len];
        if (len == 0) {
            return result;
        }
        ByteBuffer buf = ByteBuffer.wrap(result);
        try (FileChannel channel = FileChannel.open(archivePath, StandardOpenOption.READ)) {
            long pos = entry.offset();
            while (buf.hasRemaining()) {
                int read = channel.read(buf, pos);
                if (read < 0) {
                    throw new IOException("Unexpected EOF reading GMA entry " + entry.path() + " from " + archivePath);
                }
                pos += read;
            }
        }
        return result;
    }

    /**
     * Reads only the GMAD header up to the addon display name (typically &lt; 128 bytes) without
     * parsing the file table. Returns {@code null} if {@code path} is not a valid GMAD v1-v3 archive
     * or has a blank addon name.
     */
    public static @Nullable String readAddonName(@Nullable Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return null;
        }
        try (InputStream in = Files.newInputStream(path, StandardOpenOption.READ)) {
            byte[] magic = new byte[4];
            if (readStreamFully(in, magic, 4) < 4) {
                return null;
            }
            for (int i = 0; i < 4; i++) {
                if (magic[i] != MAGIC[i]) {
                    return null;
                }
            }
            return readAddonNameAfterMagic(in);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Reads the GMAD addon display name from a stream positioned immediately after the 4-byte
     * {@code "GMAD"} magic header. Returns {@code null} on invalid version/EOF or blank name.
     */
    public static @Nullable String readAddonNameAfterMagic(@Nullable InputStream in) {
        if (in == null) {
            return null;
        }
        try {
            int version = in.read();
            if (version < 1 || version > 3) {
                return null;
            }
            // Skip steamId (8B) + timestamp (8B)
            byte[] skipBuf = new byte[16];
            if (readStreamFully(in, skipBuf, 16) < 16) {
                return null;
            }
            if (version > 1) {
                int guard = 0;
                while (guard++ < 1024) {
                    String req = readStreamCString(in);
                    if (req == null) {
                        return null;
                    }
                    if (req.isEmpty()) {
                        break;
                    }
                }
            }
            String addonName = readStreamCString(in);
            if (addonName == null) {
                return null;
            }
            String trimmed = addonName.trim();
            return trimmed.isEmpty() ? null : trimmed;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Sanitizes a GMAD addon display name into a cross-platform, Windows-safe filename stem
     * (without the {@code .gma} extension), or returns {@code null} if nothing usable remains.
     */
    public static @Nullable String sanitizeAddonFileName(@Nullable String rawAddonName) {
        if (rawAddonName == null || rawAddonName.isBlank()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(rawAddonName.length());
        for (int i = 0; i < rawAddonName.length(); i++) {
            char c = rawAddonName.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                sb.append(' ');
            } else if (c == '\\' || c == '/' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String collapsed = sb.toString().replaceAll("\\s+", " ").trim();
        while (collapsed.endsWith(".") || collapsed.endsWith(" ")) {
            collapsed = collapsed.substring(0, collapsed.length() - 1);
        }
        while (collapsed.startsWith(".") || collapsed.startsWith(" ")) {
            collapsed = collapsed.substring(1);
        }
        if (collapsed.length() > MAX_ADDON_FILENAME_LEN) {
            collapsed = collapsed.substring(0, MAX_ADDON_FILENAME_LEN).trim();
            while (collapsed.endsWith(".") || collapsed.endsWith(" ")) {
                collapsed = collapsed.substring(0, collapsed.length() - 1);
            }
        }
        if (collapsed.isEmpty()) {
            return null;
        }
        if (WINDOWS_RESERVED_NAMES.contains(collapsed.toLowerCase(Locale.ROOT))) {
            collapsed = collapsed + "_addon";
        }
        return collapsed;
    }

    private static int readStreamFully(InputStream in, byte[] dst, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(dst, off, len - off);
            if (n < 0) {
                break;
            }
            off += n;
        }
        return off;
    }

    private static @Nullable String readStreamCString(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        while (true) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            if (b == 0) {
                return baos.toString(StandardCharsets.UTF_8);
            }
            if (baos.size() >= MAX_HEADER_STRING_BYTES) {
                return null;
            }
            baos.write(b);
        }
    }

    public static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        String normalized = path.replace('\\', '/').trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        return normalized;
    }

    private record RawFileEntry(String path, long relativeOffset, long size, int crc) {
    }

    private static final class ChannelReader {
        private final FileChannel channel;
        private final long fileSize;
        private final ByteBuffer buffer = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN);
        private long bufferFileStart = 0L;

        ChannelReader(FileChannel channel, long fileSize) {
            this.channel = channel;
            this.fileSize = fileSize;
            this.buffer.limit(0);
        }

        long position() {
            return bufferFileStart + buffer.position();
        }

        private void ensureAvailable(int needed) throws IOException {
            if (buffer.remaining() >= needed) {
                return;
            }
            int remaining = buffer.remaining();
            bufferFileStart = position();
            buffer.compact();
            while (buffer.position() < needed) {
                int read = channel.read(buffer);
                if (read < 0) {
                    if (buffer.position() < needed) {
                        throw new IOException("Unexpected EOF in GMA header at offset " + bufferFileStart);
                    }
                    break;
                }
            }
            buffer.flip();
            if (buffer.remaining() < needed && remaining < needed && position() >= fileSize) {
                throw new IOException("Unexpected EOF in GMA header");
            }
        }

        int readUnsignedByte() throws IOException {
            ensureAvailable(1);
            return buffer.get() & 0xFF;
        }

        int readIntLE() throws IOException {
            ensureAvailable(4);
            return buffer.getInt();
        }

        long readUnsignedIntLE() throws IOException {
            ensureAvailable(4);
            return buffer.getInt() & 0xFFFFFFFFL;
        }

        long readLongLE() throws IOException {
            ensureAvailable(8);
            return buffer.getLong();
        }

        byte[] readBytes(int count) throws IOException {
            byte[] out = new byte[count];
            int offset = 0;
            while (offset < count) {
                ensureAvailable(1);
                int toCopy = Math.min(count - offset, buffer.remaining());
                buffer.get(out, offset, toCopy);
                offset += toCopy;
            }
            return out;
        }

        String readCString() throws IOException {
            byte[] scratch = new byte[256];
            int len = 0;
            while (true) {
                int b = readUnsignedByte();
                if (b == 0) {
                    return new String(scratch, 0, len, StandardCharsets.UTF_8);
                }
                if (len >= MAX_HEADER_STRING_BYTES) {
                    throw new IOException("GMA string exceeded max length");
                }
                if (len == scratch.length) {
                    byte[] grown = new byte[scratch.length * 2];
                    System.arraycopy(scratch, 0, grown, 0, len);
                    scratch = grown;
                }
                scratch[len++] = (byte) b;
            }
        }
    }
}
