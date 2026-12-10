package com.gmodmodels.client.sound;

import com.gmodmodels.source.gma.GmaArchive;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.openal.AL10;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure JVM + LWJGL STB / JLayer unit tests for {@link ClientSourceAudioPlayer}'s
 * {@code .ogg} and {@code .mp3} emote audio decoders and stereo-to-mono downmix
 * (no OpenAL/OpenGL context required).
 */
class EmoteAudioDecoderTest {
    private static Path resolveOptionalAsset(String sysProp, String envVar) {
        for (String raw : new String[]{System.getProperty(sysProp), System.getenv(envVar)}) {
            if (raw != null && !raw.isBlank()) {
                Path p = Path.of(raw.trim());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    @Test
    void rejectsNullEmptyAndCorruptAudioBytesSafely() {
        assertNull(ClientSourceAudioPlayer.decodeOggVorbis(null));
        assertNull(ClientSourceAudioPlayer.decodeOggVorbis(new byte[0]));
        assertNull(ClientSourceAudioPlayer.decodeOggVorbis(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));

        assertNull(ClientSourceAudioPlayer.decodeMp3(null));
        assertNull(ClientSourceAudioPlayer.decodeMp3(new byte[0]));
        assertNull(ClientSourceAudioPlayer.decodeMp3(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));

        assertNull(ClientSourceAudioPlayer.decodeAudioBytes("sound/test.ogg", null));
        assertNull(ClientSourceAudioPlayer.decodeAudioBytes("sound/test.mp3", new byte[]{0, 1, 2}));
        assertNull(ClientSourceAudioPlayer.decodeAudioBytes("sound/test.unknown", new byte[]{9, 8, 7, 6}));
    }

    @Test
    void decodesRealOggTracksFromEmotesExtraGmaAndDownmixesToMono() throws Exception {
        Path emotesExtraGma = resolveOptionalAsset("gmodmodels.test.emotesExtraGma", "GMODMODELS_TEST_EMOTES_EXTRA_GMA");
        Assumptions.assumeTrue(emotesExtraGma != null,
                "Skipping real OGG test: missing Emotes extra.gma");

        GmaArchive archive = GmaArchive.open(emotesExtraGma);
        List<GmaArchive.Entry> oggEntries = archive.entries().stream()
                .filter(e -> e.path().toLowerCase(Locale.ROOT).endsWith(".ogg") && e.size() > 1024)
                .limit(3)
                .toList();
        assertFalse(oggEntries.isEmpty(), "Expected at least one .ogg track in Emotes extra.gma");

        for (GmaArchive.Entry entry : oggEntries) {
            byte[] raw = archive.readEntry(entry);
            ClientSourceAudioPlayer.DecodedWav direct = ClientSourceAudioPlayer.decodeOggVorbis(raw);
            assertDecoded16BitPcmValid(direct, entry.path() + " (decodeOggVorbis)");

            ClientSourceAudioPlayer.DecodedWav dispatched = ClientSourceAudioPlayer.decodeAudioBytes(entry.path(), raw);
            assertDecoded16BitPcmValid(dispatched, entry.path() + " (decodeAudioBytes)");
            assertEquals(direct.sampleRate(), dispatched.sampleRate());
            assertEquals(direct.channels(), dispatched.channels());
            assertEquals(direct.dataLength(), dispatched.dataLength());

            ClientSourceAudioPlayer.DecodedWav mono = ClientSourceAudioPlayer.downmixPcmToMono(direct);
            assertNotNull(mono, "Stereo->mono downmix failed for " + entry.path());
            assertEquals(AL10.AL_FORMAT_MONO16, mono.alFormat());
            assertEquals(1, mono.channels());
            assertEquals(direct.sampleRate(), mono.sampleRate());
            assertEquals(16, mono.bitsPerSample());
            assertEquals(direct.dataLength() / direct.channels(), mono.dataLength());
            assertTrue(computePeakAbsSample16(mono) > 100, "Downmixed OGG PCM was unexpectedly silent for " + entry.path());
        }
    }

    @Test
    void decodesRealMp3TracksFromMotorEmotesGmaAndDownmixesToMono() throws Exception {
        Path motorEmotesGma = resolveOptionalAsset("gmodmodels.test.motorEmotesGma", "GMODMODELS_TEST_MOTOR_EMOTES_GMA");
        Assumptions.assumeTrue(motorEmotesGma != null,
                "Skipping real MP3 test: missing Motor emotes.gma");

        GmaArchive archive = GmaArchive.open(motorEmotesGma);
        // Pick reasonably sized MP3 tracks so the unit test stays fast while exercising real ActMod MP3s
        List<GmaArchive.Entry> mp3Entries = archive.entries().stream()
                .filter(e -> e.path().toLowerCase(Locale.ROOT).endsWith(".mp3")
                        && e.size() > 4096
                        && e.size() < 600_000)
                .limit(3)
                .toList();
        assertFalse(mp3Entries.isEmpty(), "Expected at least one .mp3 track in Motor emotes.gma");

        for (GmaArchive.Entry entry : mp3Entries) {
            byte[] raw = archive.readEntry(entry);
            ClientSourceAudioPlayer.DecodedWav direct = ClientSourceAudioPlayer.decodeMp3(raw);
            assertDecoded16BitPcmValid(direct, entry.path() + " (decodeMp3)");

            ClientSourceAudioPlayer.DecodedWav dispatched = ClientSourceAudioPlayer.decodeAudioBytes(entry.path(), raw);
            assertDecoded16BitPcmValid(dispatched, entry.path() + " (decodeAudioBytes)");
            assertEquals(direct.sampleRate(), dispatched.sampleRate());
            assertEquals(direct.channels(), dispatched.channels());
            assertEquals(direct.dataLength(), dispatched.dataLength());

            ClientSourceAudioPlayer.DecodedWav mono = ClientSourceAudioPlayer.downmixPcmToMono(direct);
            assertNotNull(mono, "Stereo->mono downmix failed for " + entry.path());
            assertEquals(AL10.AL_FORMAT_MONO16, mono.alFormat());
            assertEquals(1, mono.channels());
            assertEquals(direct.sampleRate(), mono.sampleRate());
            assertEquals(16, mono.bitsPerSample());
            assertEquals(direct.dataLength() / direct.channels(), mono.dataLength());
            assertTrue(computePeakAbsSample16(mono) > 100, "Downmixed MP3 PCM was unexpectedly silent for " + entry.path());
        }
    }

    private static void assertDecoded16BitPcmValid(ClientSourceAudioPlayer.DecodedWav decoded, String label) {
        assertNotNull(decoded, "Decoded PCM should not be null for " + label);
        assertTrue(decoded.sampleRate() >= 8000 && decoded.sampleRate() <= 96000,
                "Unexpected sample rate " + decoded.sampleRate() + " for " + label);
        assertTrue(decoded.channels() == 1 || decoded.channels() == 2,
                "Expected 1 or 2 channels, got " + decoded.channels() + " for " + label);
        assertEquals(16, decoded.bitsPerSample(), "Expected 16-bit PCM for " + label);
        int expectedFormat = decoded.channels() == 1 ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
        assertEquals(expectedFormat, decoded.alFormat(), "Unexpected OpenAL format for " + label);
        assertTrue(decoded.dataLength() > 0, "Decoded PCM length must be > 0 for " + label);
        assertEquals(0, decoded.dataLength() % (decoded.channels() * 2),
                "PCM byte length must be frame-aligned for " + label);
        assertTrue(decoded.dataOffset() + decoded.dataLength() <= decoded.sourceBytes().length,
                "PCM slice out of bounds for " + label);
        int peak = computePeakAbsSample16(decoded);
        assertTrue(peak > 100, "Decoded PCM appears completely silent (peak=" + peak + ") for " + label);
    }

    private static int computePeakAbsSample16(ClientSourceAudioPlayer.DecodedWav wav) {
        ByteBuffer bb = ByteBuffer.wrap(wav.sourceBytes(), wav.dataOffset(), wav.dataLength())
                .order(ByteOrder.LITTLE_ENDIAN);
        int sampleCount = wav.dataLength() / 2;
        int stride = Math.max(1, sampleCount / 4096);
        int peak = 0;
        for (int i = 0; i < sampleCount; i += stride) {
            int val = Math.abs((int) bb.getShort(wav.dataOffset() + i * 2));
            if (val > peak) {
                peak = val;
            }
        }
        return peak;
    }
}
