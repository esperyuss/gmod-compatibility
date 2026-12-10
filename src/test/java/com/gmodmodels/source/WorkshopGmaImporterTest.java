package com.gmodmodels.source;

import com.gmodmodels.source.gma.GmaArchive;
import com.gmodmodels.source.gma.WorkshopBinExtractor;
import com.gmodmodels.source.gma.WorkshopGmaImporter;
import com.gmodmodels.source.vfs.SourceVfs;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.LZMAOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class WorkshopGmaImporterTest {
    @TempDir
    Path tempDir;

    @Test
    void scansAndCopiesNonDestructivelyAndIsIdempotent() throws IOException {
        Path workshopRoot = tempDir.resolve("workshop_4000");
        Path targetModelsDir = tempDir.resolve("gmod_models");

        Path sub1 = workshopRoot.resolve("3739979761");
        Path sub2Nested = workshopRoot.resolve("3740081823").resolve("sub");
        Path sub3Multi = workshopRoot.resolve("3800000000");
        Path sub4Empty = workshopRoot.resolve("3900000000");
        Files.createDirectories(sub1);
        Files.createDirectories(sub2Nested);
        Files.createDirectories(sub3Multi);
        Files.createDirectories(sub4Empty);

        byte[] bytes1 = "GMAD_ONE_PAYLOAD".getBytes(StandardCharsets.UTF_8);
        byte[] bytes2 = "GMAD_TWO_NESTED_PAYLOAD".getBytes(StandardCharsets.UTF_8);
        byte[] bytes3a = "GMAD_THREE_ALPHA".getBytes(StandardCharsets.UTF_8);
        byte[] bytes3b = "GMAD_THREE_BETA_EXT".getBytes(StandardCharsets.UTF_8);

        Path src1 = sub1.resolve("gmpublisher.gma");
        Path src2 = sub2Nested.resolve("addon.gma");
        Path src3a = sub3Multi.resolve("alpha.gma");
        Path src3b = sub3Multi.resolve("beta.gma");
        Files.write(src1, bytes1);
        Files.write(src2, bytes2);
        Files.write(src3a, bytes3a);
        Files.write(src3b, bytes3b);

        List<WorkshopGmaImporter.DiscoveredWorkshopGma> scanned =
                WorkshopGmaImporter.scanWorkshop(workshopRoot, targetModelsDir);
        assertEquals(4, scanned.size());
        assertEquals("3739979761.gma", scanned.get(0).targetFileName());
        assertEquals("3740081823.gma", scanned.get(1).targetFileName());
        assertEquals("3800000000.gma", scanned.get(2).targetFileName());
        assertEquals("3800000000_2.gma", scanned.get(3).targetFileName());
        assertTrue(scanned.stream().noneMatch(WorkshopGmaImporter.DiscoveredWorkshopGma::alreadyUpToDate));

        // First import copies all 4 files
        WorkshopGmaImporter.ImportResult first = WorkshopGmaImporter.importFromWorkshop(workshopRoot, targetModelsDir);
        assertNull(first.errorMessage());
        assertEquals(4, first.copiedCount());
        assertEquals(0, first.skippedCount());
        assertEquals(0, first.failedCount());
        assertEquals(List.of("3739979761.gma", "3740081823.gma", "3800000000.gma", "3800000000_2.gma"),
                first.importedFileNames());

        // Copies have exact original bytes
        assertArrayEquals(bytes1, Files.readAllBytes(targetModelsDir.resolve("3739979761.gma")));
        assertArrayEquals(bytes2, Files.readAllBytes(targetModelsDir.resolve("3740081823.gma")));
        assertArrayEquals(bytes3a, Files.readAllBytes(targetModelsDir.resolve("3800000000.gma")));
        assertArrayEquals(bytes3b, Files.readAllBytes(targetModelsDir.resolve("3800000000_2.gma")));

        // CRITICAL: every original file in workshopRoot still exists untouched
        assertTrue(Files.isRegularFile(src1));
        assertTrue(Files.isRegularFile(src2));
        assertTrue(Files.isRegularFile(src3a));
        assertTrue(Files.isRegularFile(src3b));
        assertArrayEquals(bytes1, Files.readAllBytes(src1));
        assertArrayEquals(bytes2, Files.readAllBytes(src2));
        assertArrayEquals(bytes3a, Files.readAllBytes(src3a));
        assertArrayEquals(bytes3b, Files.readAllBytes(src3b));

        // Second import is idempotent (0 copied, 4 skipped)
        WorkshopGmaImporter.ImportResult second = WorkshopGmaImporter.importFromWorkshop(workshopRoot, targetModelsDir);
        assertNull(second.errorMessage());
        assertEquals(0, second.copiedCount());
        assertEquals(4, second.skippedCount());
        assertEquals(0, second.failedCount());

        // Modifying a source .gma size triggers re-copy of only that file
        byte[] updatedBytes1 = "GMAD_ONE_PAYLOAD_UPDATED_V2".getBytes(StandardCharsets.UTF_8);
        Files.write(src1, updatedBytes1);
        WorkshopGmaImporter.ImportResult third = WorkshopGmaImporter.importFromWorkshop(workshopRoot, targetModelsDir);
        assertNull(third.errorMessage());
        assertEquals(1, third.copiedCount());
        assertEquals(3, third.skippedCount());
        assertEquals(List.of("3739979761.gma"), third.importedFileNames());
        assertArrayEquals(updatedBytes1, Files.readAllBytes(targetModelsDir.resolve("3739979761.gma")));
    }

    @Test
    void parsesQuotedUserPathsAndGuardsAgainstSelfDirectory() throws IOException {
        Optional<Path> parsed = WorkshopGmaImporter.parseUserPath(
                "  \"E:\\Juegos Steam\\steamapps\\workshop\\content\\4000\"  ");
        assertTrue(parsed.isPresent());
        assertEquals(Path.of("E:\\Juegos Steam\\steamapps\\workshop\\content\\4000"), parsed.get());

        assertTrue(WorkshopGmaImporter.parseUserPath(null).isEmpty());
        assertTrue(WorkshopGmaImporter.parseUserPath("   ").isEmpty());
        assertTrue(WorkshopGmaImporter.parseUserPath("\"\"").isEmpty());

        Path sameDir = tempDir.resolve("same_dir");
        Files.createDirectories(sameDir.resolve("12345"));
        Path directGma = sameDir.resolve("Emotes extra.gma");
        Path nestedGma = sameDir.resolve("12345").resolve("test.gma");
        Files.writeString(directGma, "GMAD_DIRECT");
        Files.writeString(nestedGma, "GMAD_NESTED");

        // Scanning gmod_models/ itself or a .gma already inside gmod_models/ MUST discover them as already in-place
        List<WorkshopGmaImporter.DiscoveredWorkshopGma> sameDirScanned =
                WorkshopGmaImporter.scanWorkshop(sameDir, sameDir);
        assertEquals(2, sameDirScanned.size());
        assertTrue(sameDirScanned.stream().allMatch(WorkshopGmaImporter.DiscoveredWorkshopGma::alreadyUpToDate));

        List<WorkshopGmaImporter.DiscoveredWorkshopGma> directScanned =
                WorkshopGmaImporter.scanWorkshop(directGma, sameDir);
        assertEquals(1, directScanned.size());
        assertEquals("Emotes extra.gma", directScanned.get(0).targetFileName());
        assertTrue(directScanned.get(0).alreadyUpToDate());

        // Importing already-in-place .gma files/folders must succeed cleanly as a no-op (no copy, no error, no duplicates)
        WorkshopGmaImporter.ImportResult selfDirResult = WorkshopGmaImporter.importFromWorkshop(sameDir, sameDir);
        assertNull(selfDirResult.errorMessage());
        assertEquals(0, selfDirResult.copiedCount());
        assertEquals(2, selfDirResult.skippedCount());
        assertEquals(0, selfDirResult.failedCount());

        WorkshopGmaImporter.ImportResult directFileResult = WorkshopGmaImporter.importFromWorkshop(directGma, sameDir);
        assertNull(directFileResult.errorMessage());
        assertEquals(0, directFileResult.copiedCount());
        assertEquals(1, directFileResult.skippedCount());
        assertEquals(0, directFileResult.failedCount());
        assertFalse(Files.exists(sameDir.resolve("same_dir.gma")), "Must not duplicate in-place GMA under folder name");
        assertFalse(Files.exists(sameDir.resolve("12345.gma")), "Must not duplicate nested in-place GMA");
    }

    @Test
    void scansAndExtractsLzmaZipGzipAndRawGmaBinArchivesNonDestructively() throws IOException {
        Path workshopRoot = tempDir.resolve("workshop_bins");
        Path targetModelsDir = tempDir.resolve("gmod_models_bins");

        Path lzmaDir = workshopRoot.resolve("555148163");
        Path zipDir = workshopRoot.resolve("666000111");
        Path gzipDir = workshopRoot.resolve("777000222");
        Path rawDir = workshopRoot.resolve("888000333");
        Path garbageDir = workshopRoot.resolve("999000444");
        Files.createDirectories(lzmaDir);
        Files.createDirectories(zipDir);
        Files.createDirectories(gzipDir);
        Files.createDirectories(rawDir);
        Files.createDirectories(garbageDir);

        byte[] gmaLzma = buildMinimalValidGma("Lzma Test Addon", "models/test/lzma_probe.txt", "hello-lzma");
        byte[] gmaZip = buildMinimalValidGma("Zip Test Addon", "models/test/zip_probe.txt", "hello-zip");
        byte[] gmaGzip = buildMinimalValidGma("Gzip Test Addon", "models/test/gzip_probe.txt", "hello-gzip");
        byte[] gmaRaw = buildMinimalValidGma("Raw Test Addon", "models/test/raw_probe.txt", "hello-raw");

        Path lzmaBin = lzmaDir.resolve("396679215174474006_legacy.bin");
        Path zipBin = zipDir.resolve("wrapped_zip.bin");
        Path gzipBin = gzipDir.resolve("wrapped_gzip.bin");
        Path rawBin = rawDir.resolve("plain_gmad.bin");
        Path garbageBin = garbageDir.resolve("not_a_gma.bin");

        writeLzmaAlone(lzmaBin, gmaLzma);
        writeZipBin(zipBin, "nested_addon.gma", gmaZip);
        writeGzipBin(gzipBin, gmaGzip);
        Files.write(rawBin, gmaRaw);
        Files.write(garbageBin, new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B, 0x0C, 0x0D});

        assertEquals(WorkshopBinExtractor.ContainerFormat.LZMA, WorkshopBinExtractor.probeGmaBin(lzmaBin).format());
        assertEquals(gmaLzma.length, WorkshopBinExtractor.probeGmaBin(lzmaBin).uncompressedSizeBytes());
        assertEquals(WorkshopBinExtractor.ContainerFormat.ZIP, WorkshopBinExtractor.probeGmaBin(zipBin).format());
        assertEquals(WorkshopBinExtractor.ContainerFormat.GZIP, WorkshopBinExtractor.probeGmaBin(gzipBin).format());
        assertEquals(WorkshopBinExtractor.ContainerFormat.RAW_GMAD, WorkshopBinExtractor.probeGmaBin(rawBin).format());
        assertEquals("Lzma Test Addon", WorkshopBinExtractor.probeGmaBin(lzmaBin).addonName());
        assertEquals("Zip Test Addon", WorkshopBinExtractor.probeGmaBin(zipBin).addonName());
        assertNull(WorkshopBinExtractor.probeGmaBin(garbageBin), "Unrelated .bin must be ignored");

        List<WorkshopGmaImporter.DiscoveredWorkshopGma> scanned =
                WorkshopGmaImporter.scanWorkshop(workshopRoot, targetModelsDir);
        assertEquals(4, scanned.size(), "All 4 valid GMA .bin archives should be discovered and garbage ignored");
        assertEquals("Lzma Test Addon.gma", scanned.get(0).targetFileName());
        assertEquals("Zip Test Addon.gma", scanned.get(1).targetFileName());
        assertEquals("Gzip Test Addon.gma", scanned.get(2).targetFileName());
        assertEquals("Raw Test Addon.gma", scanned.get(3).targetFileName());
        assertTrue(scanned.stream().noneMatch(WorkshopGmaImporter.DiscoveredWorkshopGma::alreadyUpToDate));

        // First import extracts all 4 into valid GMAD .gma archives named after their GMAD addon display name
        WorkshopGmaImporter.ImportResult first = WorkshopGmaImporter.importFromWorkshop(workshopRoot, targetModelsDir);
        assertNull(first.errorMessage());
        assertEquals(4, first.copiedCount());
        assertEquals(0, first.skippedCount());
        assertEquals(0, first.failedCount());

        assertArrayEquals(gmaLzma, Files.readAllBytes(targetModelsDir.resolve("Lzma Test Addon.gma")));
        assertArrayEquals(gmaZip, Files.readAllBytes(targetModelsDir.resolve("Zip Test Addon.gma")));
        assertArrayEquals(gmaGzip, Files.readAllBytes(targetModelsDir.resolve("Gzip Test Addon.gma")));
        assertArrayEquals(gmaRaw, Files.readAllBytes(targetModelsDir.resolve("Raw Test Addon.gma")));

        // Verify extracted archives open cleanly with GmaArchive
        GmaArchive openedLzma = GmaArchive.open(targetModelsDir.resolve("Lzma Test Addon.gma"));
        assertEquals("Lzma Test Addon", openedLzma.name());
        assertEquals("hello-lzma", new String(openedLzma.readEntry("models/test/lzma_probe.txt"), StandardCharsets.UTF_8));

        // Original .bin files remain untouched
        assertTrue(Files.isRegularFile(lzmaBin));
        assertTrue(Files.isRegularFile(zipBin));
        assertTrue(Files.isRegularFile(gzipBin));
        assertTrue(Files.isRegularFile(rawBin));

        // Second import is idempotent (0 extracted, 4 skipped)
        WorkshopGmaImporter.ImportResult second = WorkshopGmaImporter.importFromWorkshop(workshopRoot, targetModelsDir);
        assertNull(second.errorMessage());
        assertEquals(0, second.copiedCount());
        assertEquals(4, second.skippedCount());
        assertEquals(0, second.failedCount());

        // Direct single .bin file import uses addon display name too
        Path directTarget = tempDir.resolve("direct_bin_target");
        WorkshopGmaImporter.ImportResult directRes = WorkshopGmaImporter.importSingleGma(lzmaBin, directTarget);
        assertNull(directRes.errorMessage());
        assertEquals(1, directRes.copiedCount());
        assertArrayEquals(gmaLzma, Files.readAllBytes(directTarget.resolve("Lzma Test Addon.gma")));

        // Placing a .bin directly inside gmod_models/ auto-extracts under addon display name and mounts via SourceVfs
        Path vfsDir = tempDir.resolve("vfs_bin_auto");
        Files.createDirectories(vfsDir);
        writeLzmaAlone(vfsDir.resolve("auto_legacy.bin"), gmaLzma);
        SourceVfs vfs = new SourceVfs(vfsDir, false);
        assertTrue(Files.isRegularFile(vfsDir.resolve("Lzma Test Addon.gma")), "SourceVfs should extract sibling .gma named after addon");
        assertNotNull(vfs.readBytesByVirtualPath("models/test/lzma_probe.txt"));
    }

    @Test
    void renamesExistingGmaFilesInModelsDirToAddonNamesWithDisambiguationAndIdempotency() throws IOException {
        // Sanitizer edge cases
        assertEquals("Dishonored 2 Folding Blade SWEP", GmaArchive.sanitizeAddonFileName("Dishonored 2 Folding Blade SWEP"));
        assertEquals("Niko (OneShot) Playermodel", GmaArchive.sanitizeAddonFileName("  Niko (OneShot) Playermodel... "));
        assertEquals("[PM_NPC] Dry Bones_ Test_", GmaArchive.sanitizeAddonFileName("[PM/NPC] Dry Bones: Test?"));
        assertEquals("CON_addon", GmaArchive.sanitizeAddonFileName("CON"));
        assertNull(GmaArchive.sanitizeAddonFileName("   ...  "));

        Path modelsDir = tempDir.resolve("gmod_models_rename");
        Files.createDirectories(modelsDir);

        byte[] dh2 = buildMinimalValidGma("Dishonored 2 Folding Blade SWEP", "models/test/dh2.txt", "dh2");
        byte[] act1 = buildMinimalValidGma("ActMod", "models/test/act1.txt", "act1");
        byte[] act2 = buildMinimalValidGma("ActMod", "models/test/act2.txt", "act2");
        byte[] alreadyNamed = buildMinimalValidGma("Niko (OneShot) Playermodel", "models/test/niko.txt", "niko");

        Files.write(modelsDir.resolve("3787118085.gma"), dh2);
        Files.write(modelsDir.resolve("2538387266.gma"), act1);
        Files.write(modelsDir.resolve("Motor emotes.gma"), act2);
        Files.write(modelsDir.resolve("Niko (OneShot) Playermodel.gma"), alreadyNamed);

        SourceVfs vfs = new SourceVfs(modelsDir, false);

        assertTrue(Files.isRegularFile(modelsDir.resolve("Dishonored 2 Folding Blade SWEP.gma")));
        assertFalse(Files.exists(modelsDir.resolve("3787118085.gma")));
        assertTrue(Files.isRegularFile(modelsDir.resolve("ActMod.gma")));
        assertTrue(Files.isRegularFile(modelsDir.resolve("ActMod (Motor emotes).gma")));
        assertTrue(Files.isRegularFile(modelsDir.resolve("Niko (OneShot) Playermodel.gma")));
        assertNotNull(vfs.readBytesByVirtualPath("models/test/dh2.txt"));
        assertNotNull(vfs.readBytesByVirtualPath("models/test/act1.txt"));
        assertNotNull(vfs.readBytesByVirtualPath("models/test/act2.txt"));
        assertNotNull(vfs.readBytesByVirtualPath("models/test/niko.txt"));

        // Second rescan MUST be strictly idempotent (no ActMod (ActMod (Motor emotes)).gma loop!)
        vfs.rescan();
        assertTrue(Files.isRegularFile(modelsDir.resolve("Dishonored 2 Folding Blade SWEP.gma")));
        assertTrue(Files.isRegularFile(modelsDir.resolve("ActMod.gma")));
        assertTrue(Files.isRegularFile(modelsDir.resolve("ActMod (Motor emotes).gma")));
        assertTrue(Files.isRegularFile(modelsDir.resolve("Niko (OneShot) Playermodel.gma")));
    }

    @Test
    void extractsRealSteamWorkshopLegacyBinWhenPresent() throws IOException {
        Path realLegacyBin = Path.of("E:\\Juegos Steam\\steamapps\\workshop\\content\\4000\\555148163\\396679215174474006_legacy.bin");
        Assumptions.assumeTrue(Files.isRegularFile(realLegacyBin), "Real Steam Workshop legacy .bin not present locally");

        WorkshopBinExtractor.ProbeResult probe = WorkshopBinExtractor.probeGmaBin(realLegacyBin);
        assertNotNull(probe, "Real legacy .bin must be detected as a GMA archive");
        assertEquals(WorkshopBinExtractor.ContainerFormat.LZMA, probe.format());
        assertTrue(probe.uncompressedSizeBytes() > 1_000_000L);
        assertNotNull(probe.addonName(), "Real legacy .bin should expose its GMAD addon name");

        Path targetDir = tempDir.resolve("real_bin_out");
        WorkshopGmaImporter.ImportResult res = WorkshopGmaImporter.importFromWorkshop(realLegacyBin.getParent(), targetDir);
        assertNull(res.errorMessage());
        assertEquals(1, res.copiedCount());
        assertEquals(0, res.failedCount());
        assertEquals(1, res.importedFileNames().size());

        String expectedFileName = GmaArchive.sanitizeAddonFileName(probe.addonName()) + ".gma";
        assertEquals(expectedFileName, res.importedFileNames().get(0));
        Path extractedGma = targetDir.resolve(expectedFileName);
        assertTrue(Files.isRegularFile(extractedGma));
        assertEquals(probe.uncompressedSizeBytes(), Files.size(extractedGma));

        GmaArchive archive = GmaArchive.open(extractedGma);
        assertEquals(probe.addonName(), archive.name().trim());
        assertFalse(archive.entries().isEmpty(), "Extracted real GMA archive must contain entries");
        assertTrue(Files.isRegularFile(realLegacyBin), "Original Steam Workshop .bin must remain untouched");
    }

    private static void writeLzmaAlone(Path dest, byte[] payload) throws IOException {
        LZMA2Options opts = new LZMA2Options(1);
        try (OutputStream fos = Files.newOutputStream(dest);
             LZMAOutputStream lzma = new LZMAOutputStream(fos, opts, payload.length)) {
            lzma.write(payload);
        }
    }

    private static void writeZipBin(Path dest, String entryName, byte[] payload) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(dest))) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(payload);
            zos.closeEntry();
        }
    }

    private static void writeGzipBin(Path dest, byte[] payload) throws IOException {
        try (GZIPOutputStream gzos = new GZIPOutputStream(Files.newOutputStream(dest))) {
            gzos.write(payload);
        }
    }

    private static byte[] buildMinimalValidGma(String addonName, String entryPath, String content) throws IOException {
        byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeBytes("GMAD");
        dos.writeByte(3); // version 3
        dos.write(longLE(0L)); // steamId
        dos.write(longLE(1700000000L)); // timestamp
        dos.writeByte(0); // requiredContent terminator
        dos.write(addonName.getBytes(StandardCharsets.UTF_8));
        dos.writeByte(0);
        dos.write("desc".getBytes(StandardCharsets.UTF_8));
        dos.writeByte(0);
        dos.write("author".getBytes(StandardCharsets.UTF_8));
        dos.writeByte(0);
        dos.write(intLE(1)); // addonVersion
        // Single file entry
        dos.write(intLE(1)); // fileNumber = 1
        dos.write(entryPath.getBytes(StandardCharsets.UTF_8));
        dos.writeByte(0);
        dos.write(longLE(contentBytes.length));
        dos.write(intLE(0)); // crc
        dos.write(intLE(0)); // end of entries
        dos.write(contentBytes);
        dos.flush();
        return baos.toByteArray();
    }

    private static byte[] intLE(int v) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
    }

    private static byte[] longLE(long v) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array();
    }
}
