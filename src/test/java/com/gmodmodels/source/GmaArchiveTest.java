package com.gmodmodels.source;

import com.gmodmodels.source.gma.GmaArchive;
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

class GmaArchiveTest {
    @TempDir
    Path tempDir;

    @Test
    void parsesGmadV3AndReadsEntriesLazily() throws IOException {
        byte[] payloadA = "hello gma model".getBytes(StandardCharsets.UTF_8);
        byte[] payloadB = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};

        Path gmaPath = tempDir.resolve("test_addon.gma");
        byte[] raw = buildGmaV3(
                76561198000000001L,
                1700000000L,
                List.of("Half-Life 2"),
                "Test Addon",
                "{\"description\":\"Unit test\"}",
                "Antigravity",
                42,
                Map.of(
                        "models\\Test\\Dummy.mdl", payloadA,
                        "materials/test/tex.vtf", payloadB
                )
        );
        Files.write(gmaPath, raw);

        GmaArchive archive = GmaArchive.open(gmaPath);
        assertEquals(3, archive.version());
        assertEquals(76561198000000001L, archive.steamId());
        assertEquals(1700000000L, archive.timestamp());
        assertEquals(List.of("Half-Life 2"), archive.requiredContent());
        assertEquals("Test Addon", archive.name());
        assertEquals("Antigravity", archive.author());
        assertEquals(42, archive.addonVersion());
        assertEquals(2, archive.entries().size());

        assertTrue(archive.contains("MODELS/test/dummy.MDL"));
        assertArrayEquals(payloadA, archive.readEntry("models/test/dummy.mdl"));
        assertArrayEquals(payloadB, archive.readEntry("MATERIALS\\TEST\\TEX.VTF"));
    }

    @Test
    void rejectsInvalidMagic() throws IOException {
        Path badPath = tempDir.resolve("bad.gma");
        Files.write(badPath, "NOPE\u0003rest".getBytes(StandardCharsets.US_ASCII));
        assertThrows(IOException.class, () -> GmaArchive.open(badPath));
    }

    public static byte[] buildGmaV3(
            long steamId,
            long timestamp,
            List<String> required,
            String name,
            String description,
            String author,
            int addonVersion,
            Map<String, byte[]> entries
    ) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{'G', 'M', 'A', 'D'});
        out.write(3); // version
        writeLongLE(out, steamId);
        writeLongLE(out, timestamp);
        for (String req : required) {
            writeCString(out, req);
        }
        out.write(0); // end requiredContent
        writeCString(out, name);
        writeCString(out, description);
        writeCString(out, author);
        writeIntLE(out, addonVersion);

        int fileNum = 1;
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            writeIntLE(out, fileNum++);
            writeCString(out, entry.getKey());
            writeLongLE(out, entry.getValue().length);
            writeIntLE(out, 0x12345678);
        }
        writeIntLE(out, 0); // terminator

        for (byte[] data : entries.values()) {
            out.write(data);
        }
        return out.toByteArray();
    }

    private static void writeCString(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
        out.write(0);
    }

    private static void writeIntLE(ByteArrayOutputStream out, int v) throws IOException {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array());
    }

    private static void writeLongLE(ByteArrayOutputStream out, long v) throws IOException {
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array());
    }
}
