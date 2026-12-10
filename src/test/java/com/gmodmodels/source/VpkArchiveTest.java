package com.gmodmodels.source;

import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.source.builtin.BuiltinTestModelGenerator;
import com.gmodmodels.source.vfs.SourceVfs;
import com.gmodmodels.source.vpk.VpkArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VpkArchiveTest {
    @TempDir
    Path tempDir;

    @Test
    void parsesVpkV1InlineAndRootEntries() throws IOException {
        byte[] rootPayload = "root-config-data".getBytes(StandardCharsets.UTF_8);
        byte[] vmtPayload = "\"VertexLitGeneric\" { \"$basetexture\" \"models/test\" }".getBytes(StandardCharsets.UTF_8);

        Path vpkPath = tempDir.resolve("inline_v1.vpk");
        writeSyntheticVpk(
                vpkPath,
                1,
                List.of(
                        new SynthEntry("txt", " ", "readme", VpkArchive.INLINE_ARCHIVE_INDEX, new byte[0], rootPayload),
                        new SynthEntry("vmt", "materials/models", "test", VpkArchive.INLINE_ARCHIVE_INDEX, new byte[0], vmtPayload)
                ),
                null
        );

        VpkArchive archive = VpkArchive.open(vpkPath);
        assertEquals(1, archive.version());
        assertEquals(2, archive.entryCount());
        assertTrue(archive.contains("readme.txt"));
        assertTrue(archive.contains("materials/models/test.vmt"));
        assertArrayEquals(rootPayload, archive.readEntry(archive.findEntry("readme.txt")));
        assertArrayEquals(vmtPayload, archive.readEntry(archive.findEntry("materials/models/test.vmt")));
    }

    @Test
    void parsesVpkV2WithPreloadAndChunkAndAssetOnlyFilter() throws IOException {
        byte[] preload = "PRELOAD:".getBytes(StandardCharsets.UTF_8);
        byte[] chunkBody = "CHUNK_PAYLOAD_BYTES".getBytes(StandardCharsets.UTF_8);
        byte[] combined = new byte[preload.length + chunkBody.length];
        System.arraycopy(preload, 0, combined, 0, preload.length);
        System.arraycopy(chunkBody, 0, combined, preload.length, chunkBody.length);

        Map<String, byte[]> bundle = BuiltinTestModelGenerator.generateBundle();
        byte[] mdlBytes = bundle.get("models/builtin/gmod_test_dummy.mdl");
        byte[] vvdBytes = bundle.get("models/builtin/gmod_test_dummy.vvd");
        byte[] vtxBytes = bundle.get("models/builtin/gmod_test_dummy.dx90.vtx");
        byte[] soundBytes = "WAVDATA".getBytes(StandardCharsets.UTF_8);

        Path dirVpk = tempDir.resolve("base_assets_dir.vpk");
        Path chunk0 = tempDir.resolve("base_assets_000.vpk");

        writeSyntheticVpk(
                dirVpk,
                2,
                List.of(
                        new SynthEntry("vtf", "materials/shared", "albedo", 0, preload, chunkBody),
                        new SynthEntry("wav", "sound/shared", "click", VpkArchive.INLINE_ARCHIVE_INDEX, new byte[]{1, 2}, soundBytes),
                        new SynthEntry("mdl", "models/shared", "npc", VpkArchive.INLINE_ARCHIVE_INDEX, new byte[0], mdlBytes),
                        new SynthEntry("vvd", "models/shared", "npc", VpkArchive.INLINE_ARCHIVE_INDEX, new byte[0], vvdBytes),
                        new SynthEntry("vtx", "models/shared", "npc.dx90", VpkArchive.INLINE_ARCHIVE_INDEX, new byte[0], vtxBytes)
                ),
                chunk0
        );

        // Full open exposes .mdl and .wav
        VpkArchive full = VpkArchive.open(dirVpk, false);
        assertEquals(2, full.version());
        assertEquals(5, full.entryCount());
        assertEquals(List.of("models/shared/npc.mdl"), full.listMdlPaths());
        assertTrue(full.contains("sound/shared/click.wav"));
        assertArrayEquals(combined, full.readEntry(full.findEntry("materials/shared/albedo.vtf")));

        // Asset-only open skips .wav and hides .mdl from listMdlPaths() while still serving .vtf
        VpkArchive assetOnly = VpkArchive.open(dirVpk, true);
        assertFalse(assetOnly.contains("sound/shared/click.wav"));
        assertTrue(assetOnly.contains("materials/shared/albedo.vtf"));
        assertTrue(assetOnly.listMdlPaths().isEmpty());
        assertArrayEquals(combined, assetOnly.readEntry(assetOnly.findEntry("materials/shared/albedo.vtf")));

        // SourceVfs with extraAssetVpks resolves the missing .vtf without exposing VPK .mdl in listModels()
        Path modelsDir = tempDir.resolve("gmod_models");
        SourceVfs vfs = new SourceVfs(modelsDir, false, List.of(dirVpk));
        List<SourceModelDescriptor> listed = vfs.listModels();
        assertEquals(SourceVfs.BUILTIN_MODEL_COUNT, listed.size());
        assertEquals(SourceVfs.BUILTIN_MODEL_ID, listed.get(0).modelId());
        assertTrue(vfs.exists("materials/shared/albedo.vtf", null));
        assertArrayEquals(combined, vfs.readBytes("materials/shared/albedo.vtf", null));
    }

    private record SynthEntry(
            String ext,
            String dir,
            String name,
            int archiveIndex,
            byte[] preload,
            byte[] data
    ) {
    }

    private static void writeSyntheticVpk(
            Path dirVpkPath,
            int version,
            List<SynthEntry> entries,
            Path chunk0Path
    ) throws IOException {
        ByteArrayOutputStream inlineData = new ByteArrayOutputStream();
        ByteArrayOutputStream chunkData = new ByteArrayOutputStream();
        ByteArrayOutputStream tree = new ByteArrayOutputStream();

        for (SynthEntry e : entries) {
            long offset;
            if (e.archiveIndex() == VpkArchive.INLINE_ARCHIVE_INDEX) {
                offset = inlineData.size();
                inlineData.write(e.data());
            } else {
                offset = chunkData.size();
                chunkData.write(e.data());
            }

            writeCString(tree, e.ext());
            writeCString(tree, e.dir());
            writeCString(tree, e.name());

            ByteBuffer entryHdr = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN);
            entryHdr.putInt(0xCAFEBABE); // crc
            entryHdr.putShort((short) e.preload().length);
            entryHdr.putShort((short) e.archiveIndex());
            entryHdr.putInt((int) offset);
            entryHdr.putInt(e.data().length);
            entryHdr.putShort((short) 0xFFFF);
            tree.write(entryHdr.array());
            tree.write(e.preload());

            tree.write(0); // end filenames in dir
            tree.write(0); // end dirs in ext
        }
        tree.write(0); // end extensions

        byte[] treeBytes = tree.toByteArray();
        byte[] inlineBytes = inlineData.toByteArray();

        int headerSize = version == 2 ? 28 : 12;
        ByteBuffer hdr = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(VpkArchive.VPK_SIGNATURE);
        hdr.putInt(version);
        hdr.putInt(treeBytes.length);
        if (version == 2) {
            hdr.putInt(inlineBytes.length); // fileDataSectionSize
            hdr.putInt(0); // archiveMD5SectionSize
            hdr.putInt(0); // otherMD5SectionSize
            hdr.putInt(0); // signatureSectionSize
        }

        ByteArrayOutputStream dirOut = new ByteArrayOutputStream();
        dirOut.write(hdr.array());
        dirOut.write(treeBytes);
        dirOut.write(inlineBytes);
        Files.write(dirVpkPath, dirOut.toByteArray());

        if (chunk0Path != null) {
            Files.write(chunk0Path, chunkData.toByteArray());
        }
    }

    private static void writeCString(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
        out.write(0);
    }
}
