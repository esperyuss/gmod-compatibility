package com.gmodmodels.source.gma;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tukaani.xz.LZMAInputStream;
import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Non-destructive detector and streaming extractor for Garry's Mod Steam Workshop {@code .bin} archives
 * (most commonly LZMA-compressed {@code *_legacy.bin} files wrapping a {@code GMAD} {@code .gma} addon,
 * plus raw {@code GMAD}, ZIP, GZIP, and XZ wrappers).
 *
 * <p>100% server-safe (zero client or LWJGL dependencies).
 */
public final class WorkshopBinExtractor {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorkshopBinExtractor.class);

    private static final byte[] GMAD_MAGIC = {'G', 'M', 'A', 'D'};
    private static final byte[] XZ_MAGIC = {(byte) 0xFD, '7', 'z', 'X', 'Z', 0x00};
    private static final int LZMA_MEMORY_LIMIT_KIB = 256 * 1024; // 256 MiB
    private static final long MAX_EXTRACTED_GMA_BYTES = 4L * 1024L * 1024L * 1024L; // 4 GiB safety cap
    private static final int STREAM_BUFFER_SIZE = 64 * 1024;

    public enum ContainerFormat {
        RAW_GMAD,
        LZMA,
        ZIP,
        GZIP,
        XZ
    }

    /**
     * Metadata probed from a {@code .bin} file confirmed to contain a {@code GMAD} archive.
     *
     * @param format                Detected outer wrapper format.
     * @param uncompressedSizeBytes Exact uncompressed {@code .gma} byte length if known from the container header,
     *                              or {@code -1L} when the wrapper does not advertise an uncompressed length.
     * @param addonName             Raw GMAD header addon name if readable from the inner stream, or {@code null}.
     */
    public record ProbeResult(
            ContainerFormat format,
            long uncompressedSizeBytes,
            @Nullable String addonName
    ) {
        public ProbeResult(ContainerFormat format, long uncompressedSizeBytes) {
            this(format, uncompressedSizeBytes, null);
        }
    }

    private WorkshopBinExtractor() {
    }

    public static boolean isGmaFileName(@Nullable Path path) {
        if (path == null || path.getFileName() == null) {
            return false;
        }
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gma");
    }

    public static boolean isBinFileName(@Nullable Path path) {
        if (path == null || path.getFileName() == null) {
            return false;
        }
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".bin");
    }

    public static boolean isGmaOrBinFileName(@Nullable Path path) {
        return isGmaFileName(path) || isBinFileName(path);
    }

    /**
     * Quickly inspects {@code binFile} (reading only header bytes / the first 4 decompressed bytes)
     * to determine whether it wraps a valid {@code GMAD} archive. Returns {@code null} for unrelated
     * or corrupt {@code .bin} files.
     */
    public static @Nullable ProbeResult probeGmaBin(@Nullable Path binFile) {
        if (binFile == null || !Files.isRegularFile(binFile)) {
            return null;
        }
        long fileSize;
        try {
            fileSize = Files.size(binFile);
        } catch (IOException e) {
            return null;
        }
        if (fileSize < 4L) {
            return null;
        }

        byte[] header = new byte[(int) Math.min(13L, fileSize)];
        try (InputStream raw = Files.newInputStream(binFile, StandardOpenOption.READ)) {
            if (readFully(raw, header, header.length) < 4) {
                return null;
            }
        } catch (IOException e) {
            return null;
        }

        // 1. Raw GMAD renamed to .bin
        if (isGmadMagic(header)) {
            return new ProbeResult(ContainerFormat.RAW_GMAD, fileSize, GmaArchive.readAddonName(binFile));
        }

        // 2. ZIP wrapper (PK\x03\x04)
        if (header[0] == 'P' && header[1] == 'K' && header[2] == 0x03 && header[3] == 0x04) {
            return probeZip(binFile);
        }

        // 3. GZIP wrapper (1F 8B)
        if ((header[0] & 0xFF) == 0x1F && (header[1] & 0xFF) == 0x8B) {
            return probeGzip(binFile);
        }

        // 4. XZ wrapper (FD 37 7A 58 5A 00)
        if (header.length >= XZ_MAGIC.length && startsWith(header, XZ_MAGIC)) {
            return probeXz(binFile);
        }

        // 5. LZMA-Alone (.lzma / GMod Steam Workshop *_legacy.bin): 13-byte header
        if (header.length >= 13 && looksLikeLzmaHeader(header)) {
            return probeLzma(binFile, header);
        }

        return null;
    }

    /**
     * Non-destructively decompresses/extracts the inner {@code GMAD} archive from {@code binFile}
     * into {@code destGmaFile} via a sibling temporary file and atomic replace. Never modifies {@code binFile}.
     *
     * @return Total bytes written to {@code destGmaFile}.
     */
    public static long extractGmaFromBin(Path binFile, Path destGmaFile) throws IOException {
        ProbeResult probe = probeGmaBin(binFile);
        if (probe == null) {
            throw new IOException("File does not contain a valid GMAD archive: " + binFile);
        }

        Path parent = destGmaFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path tempFile = destGmaFile.resolveSibling(
                destGmaFile.getFileName().toString() + ".tmp_" + System.nanoTime()
        );
        try {
            long written;
            switch (probe.format()) {
                case RAW_GMAD -> {
                    Files.copy(binFile, tempFile, StandardCopyOption.REPLACE_EXISTING);
                    written = Files.size(tempFile);
                }
                case LZMA -> {
                    try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), STREAM_BUFFER_SIZE);
                         InputStream lzma = new LZMAInputStream(fis, LZMA_MEMORY_LIMIT_KIB)) {
                        written = streamVerifiedGmadToFile(lzma, tempFile, binFile);
                    }
                }
                case GZIP -> {
                    try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), STREAM_BUFFER_SIZE);
                         InputStream gzip = new GZIPInputStream(fis, STREAM_BUFFER_SIZE)) {
                        written = streamVerifiedGmadToFile(gzip, tempFile, binFile);
                    }
                }
                case XZ -> {
                    try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), STREAM_BUFFER_SIZE);
                         InputStream xz = new XZInputStream(fis, LZMA_MEMORY_LIMIT_KIB)) {
                        written = streamVerifiedGmadToFile(xz, tempFile, binFile);
                    }
                }
                case ZIP -> written = extractGmaFromZip(binFile, tempFile);
                default -> throw new IOException("Unsupported .bin format " + probe.format() + " for " + binFile);
            }

            try {
                Files.move(tempFile, destGmaFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicEx) {
                Files.move(tempFile, destGmaFile, StandardCopyOption.REPLACE_EXISTING);
            }
            return written;
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
            }
            if (e instanceof IOException io) {
                throw io;
            }
            throw new IOException("Failed extracting GMA from " + binFile + ": " + e.getMessage(), e);
        }
    }

    private static boolean looksLikeLzmaHeader(byte[] header13) {
        int props = header13[0] & 0xFF;
        if (props >= 225) { // 9 * 5 * 5
            return false;
        }
        ByteBuffer bb = ByteBuffer.wrap(header13).order(ByteOrder.LITTLE_ENDIAN);
        long dictSize = Integer.toUnsignedLong(bb.getInt(1));
        if (dictSize > 512L * 1024L * 1024L) {
            return false;
        }
        long uncompSize = bb.getLong(5);
        return uncompSize == -1L || (uncompSize >= 4L && uncompSize <= MAX_EXTRACTED_GMA_BYTES);
    }

    private static @Nullable ProbeResult probeLzma(Path binFile, byte[] header13) {
        ByteBuffer bb = ByteBuffer.wrap(header13).order(ByteOrder.LITTLE_ENDIAN);
        long uncompSize = bb.getLong(5);
        try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), 16 * 1024);
             InputStream lzma = new LZMAInputStream(fis, LZMA_MEMORY_LIMIT_KIB)) {
            byte[] magic = new byte[4];
            if (readFully(lzma, magic, 4) == 4 && isGmadMagic(magic)) {
                String addonName = GmaArchive.readAddonNameAfterMagic(lzma);
                return new ProbeResult(ContainerFormat.LZMA, uncompSize > 0L ? uncompSize : -1L, addonName);
            }
        } catch (IOException e) {
            LOGGER.debug("Skipping non-LZMA/non-GMA .bin '{}': {}", binFile, e.getMessage());
        }
        return null;
    }

    private static @Nullable ProbeResult probeGzip(Path binFile) {
        try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), 16 * 1024);
             InputStream gzip = new GZIPInputStream(fis, 16 * 1024)) {
            byte[] magic = new byte[4];
            if (readFully(gzip, magic, 4) == 4 && isGmadMagic(magic)) {
                String addonName = GmaArchive.readAddonNameAfterMagic(gzip);
                return new ProbeResult(ContainerFormat.GZIP, -1L, addonName);
            }
        } catch (IOException e) {
            LOGGER.debug("Skipping non-GMA GZIP .bin '{}': {}", binFile, e.getMessage());
        }
        return null;
    }

    private static @Nullable ProbeResult probeXz(Path binFile) {
        try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), 16 * 1024);
             InputStream xz = new XZInputStream(fis, LZMA_MEMORY_LIMIT_KIB)) {
            byte[] magic = new byte[4];
            if (readFully(xz, magic, 4) == 4 && isGmadMagic(magic)) {
                String addonName = GmaArchive.readAddonNameAfterMagic(xz);
                return new ProbeResult(ContainerFormat.XZ, -1L, addonName);
            }
        } catch (IOException e) {
            LOGGER.debug("Skipping non-GMA XZ .bin '{}': {}", binFile, e.getMessage());
        }
        return null;
    }

    private static @Nullable ProbeResult probeZip(Path binFile) {
        try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), 16 * 1024);
             ZipInputStream zis = new ZipInputStream(fis)) {
            ZipEntry entry;
            int inspected = 0;
            while ((entry = zis.getNextEntry()) != null && inspected++ < 64) {
                if (entry.isDirectory()) {
                    continue;
                }
                byte[] magic = new byte[4];
                if (readFully(zis, magic, 4) == 4 && isGmadMagic(magic)) {
                    String addonName = GmaArchive.readAddonNameAfterMagic(zis);
                    long sz = entry.getSize();
                    return new ProbeResult(ContainerFormat.ZIP, sz > 0L ? sz : -1L, addonName);
                }
            }
        } catch (IOException e) {
            LOGGER.debug("Skipping non-GMA ZIP .bin '{}': {}", binFile, e.getMessage());
        }
        return null;
    }

    private static long extractGmaFromZip(Path binFile, Path tempFile) throws IOException {
        try (InputStream fis = new BufferedInputStream(Files.newInputStream(binFile), STREAM_BUFFER_SIZE);
             ZipInputStream zis = new ZipInputStream(fis)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                byte[] magic = new byte[4];
                int n = readFully(zis, magic, 4);
                if (n == 4 && isGmadMagic(magic)) {
                    return writeRemainderToFile(magic, zis, tempFile, binFile);
                }
            }
        }
        throw new IOException("No GMAD entry found inside ZIP .bin: " + binFile);
    }

    private static long streamVerifiedGmadToFile(InputStream in, Path tempFile, Path sourceLabel) throws IOException {
        byte[] magic = new byte[4];
        if (readFully(in, magic, 4) < 4 || !isGmadMagic(magic)) {
            throw new IOException("Decompressed payload does not start with GMAD header: " + sourceLabel);
        }
        return writeRemainderToFile(magic, in, tempFile, sourceLabel);
    }

    private static long writeRemainderToFile(byte[] magic4, InputStream in, Path tempFile, Path sourceLabel) throws IOException {
        long total = 0L;
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        try (OutputStream out = new BufferedOutputStream(
                Files.newOutputStream(tempFile, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE),
                STREAM_BUFFER_SIZE)) {
            out.write(magic4, 0, 4);
            total = 4L;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_EXTRACTED_GMA_BYTES) {
                    throw new IOException("Extracted GMA exceeds safety limit (" + MAX_EXTRACTED_GMA_BYTES + " bytes): " + sourceLabel);
                }
                out.write(buffer, 0, read);
            }
        }
        return total;
    }

    private static int readFully(InputStream in, byte[] dst, int len) throws IOException {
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

    private static boolean isGmadMagic(byte[] bytes) {
        return bytes.length >= 4
                && bytes[0] == GMAD_MAGIC[0]
                && bytes[1] == GMAD_MAGIC[1]
                && bytes[2] == GMAD_MAGIC[2]
                && bytes[3] == GMAD_MAGIC[3];
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
