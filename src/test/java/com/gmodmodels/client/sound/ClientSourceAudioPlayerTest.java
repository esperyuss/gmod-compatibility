package com.gmodmodels.client.sound;

import org.junit.jupiter.api.Test;
import org.lwjgl.openal.AL10;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure JVM unit tests for {@link ClientSourceAudioPlayer}'s stereo-to-mono PCM downmixing
 * and linear spatial distance attenuation (no OpenAL/OpenGL context required).
 */
class ClientSourceAudioPlayerTest {

    @Test
    void downmix16BitStereoAveragesSamplesExactlyWithoutOverflow() {
        short[] stereoSamples = {
                1000, 3000,                 // avg = 2000
                -1000, 1000,                // avg = 0
                Short.MAX_VALUE, Short.MAX_VALUE,   // avg = 32767 (no int16 overflow)
                Short.MIN_VALUE, Short.MIN_VALUE,   // avg = -32768 (no int16 overflow)
                -20000, -10000,             // avg = -15000
                12345, -2345                // avg = 5000
        };
        short[] expectedMono = {
                2000,
                0,
                Short.MAX_VALUE,
                Short.MIN_VALUE,
                -15000,
                5000
        };

        byte[] wavBytes = buildPcmWav(2, 48000, 16, shortsToLittleEndianBytes(stereoSamples));
        ClientSourceAudioPlayer.DecodedWav parsed = ClientSourceAudioPlayer.parseWavPcm(wavBytes);
        assertNotNull(parsed);
        assertEquals(AL10.AL_FORMAT_STEREO16, parsed.alFormat());
        assertEquals(2, parsed.channels());
        assertEquals(48000, parsed.sampleRate());
        assertEquals(16, parsed.bitsPerSample());

        ClientSourceAudioPlayer.DecodedWav mono = ClientSourceAudioPlayer.downmixPcmToMono(parsed);
        assertNotNull(mono);
        assertEquals(AL10.AL_FORMAT_MONO16, mono.alFormat());
        assertEquals(1, mono.channels());
        assertEquals(48000, mono.sampleRate());
        assertEquals(16, mono.bitsPerSample());
        assertEquals(0, mono.dataOffset());
        assertEquals(expectedMono.length * 2, mono.dataLength());

        ByteBuffer bb = ByteBuffer.wrap(mono.sourceBytes(), mono.dataOffset(), mono.dataLength())
                .order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < expectedMono.length; i++) {
            assertEquals(expectedMono[i], bb.getShort(), "Mismatch at 16-bit frame " + i);
        }
    }

    @Test
    void downmix8BitStereoAveragesUnsignedSamplesExactly() {
        byte[] stereoPcm = {
                (byte) 128, (byte) 128, // silence -> 128
                (byte) 0,   (byte) 255, // (0 + 255) / 2 = 127
                (byte) 100, (byte) 200, // (100 + 200) / 2 = 150
                (byte) 255, (byte) 255, // max -> 255
                (byte) 0,   (byte) 0    // min -> 0
        };
        int[] expectedMono = {128, 127, 150, 255, 0};

        byte[] wavBytes = buildPcmWav(2, 22050, 8, stereoPcm);
        ClientSourceAudioPlayer.DecodedWav parsed = ClientSourceAudioPlayer.parseWavPcm(wavBytes);
        assertNotNull(parsed);
        assertEquals(AL10.AL_FORMAT_STEREO8, parsed.alFormat());

        ClientSourceAudioPlayer.DecodedWav mono = ClientSourceAudioPlayer.downmixPcmToMono(parsed);
        assertNotNull(mono);
        assertEquals(AL10.AL_FORMAT_MONO8, mono.alFormat());
        assertEquals(1, mono.channels());
        assertEquals(22050, mono.sampleRate());
        assertEquals(8, mono.bitsPerSample());
        assertEquals(0, mono.dataOffset());
        assertEquals(expectedMono.length, mono.dataLength());

        for (int i = 0; i < expectedMono.length; i++) {
            assertEquals(expectedMono[i], mono.sourceBytes()[i] & 0xFF, "Mismatch at 8-bit frame " + i);
        }
    }

    @Test
    void downmixPassesThroughMonoInputsUnchangedAndRejectsInvalid() {
        byte[] mono16Wav = buildPcmWav(1, 44100, 16, shortsToLittleEndianBytes(new short[]{1200, -3400, 0}));
        ClientSourceAudioPlayer.DecodedWav parsed16 = ClientSourceAudioPlayer.parseWavPcm(mono16Wav);
        assertNotNull(parsed16);
        assertSame(parsed16, ClientSourceAudioPlayer.downmixPcmToMono(parsed16));

        byte[] mono8Wav = buildPcmWav(1, 22050, 8, new byte[]{(byte) 128, (byte) 200});
        ClientSourceAudioPlayer.DecodedWav parsed8 = ClientSourceAudioPlayer.parseWavPcm(mono8Wav);
        assertNotNull(parsed8);
        assertSame(parsed8, ClientSourceAudioPlayer.downmixPcmToMono(parsed8));

        assertNull(ClientSourceAudioPlayer.downmixPcmToMono(null));
        ClientSourceAudioPlayer.DecodedWav badChannels = new ClientSourceAudioPlayer.DecodedWav(
                AL10.AL_FORMAT_STEREO16, 4, 44100, 16, new byte[16], 0, 16);
        assertNull(ClientSourceAudioPlayer.downmixPcmToMono(badChannels));
    }

    @Test
    void distanceAttenuationIsLinearClampedAndGuardsInvalidInputs() {
        float maxDist = 16.0f;

        // Exact reference points
        assertEquals(1.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(0.0, maxDist), 1e-6f);
        assertEquals(0.75f, ClientSourceAudioPlayer.computeDistanceAttenuation(4.0, maxDist), 1e-6f);
        assertEquals(0.5f, ClientSourceAudioPlayer.computeDistanceAttenuation(8.0, maxDist), 1e-6f);
        assertEquals(0.25f, ClientSourceAudioPlayer.computeDistanceAttenuation(12.0, maxDist), 1e-6f);
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(16.0, maxDist), 1e-6f);
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(24.0, maxDist), 1e-6f);

        // Negative distance clamps to full gain (origin)
        assertEquals(1.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(-0.5, maxDist), 1e-6f);
        assertEquals(1.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(-100.0, maxDist), 1e-6f);

        // Non-finite distance guards -> 0.0
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(Double.NaN, maxDist), 1e-6f);
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(Double.POSITIVE_INFINITY, maxDist), 1e-6f);
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(Double.NEGATIVE_INFINITY, maxDist), 1e-6f);

        // Invalid maxDistance guards -> 0.0
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(4.0, 0.0f), 1e-6f);
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(4.0, -16.0f), 1e-6f);
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(4.0, Float.NaN), 1e-6f);
        assertEquals(0.0f, ClientSourceAudioPlayer.computeDistanceAttenuation(4.0, Float.POSITIVE_INFINITY), 1e-6f);
    }

    private static byte[] shortsToLittleEndianBytes(short[] samples) {
        ByteBuffer buf = ByteBuffer.allocate(samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (short s : samples) {
            buf.putShort(s);
        }
        return buf.array();
    }

    private static byte[] buildPcmWav(int channels, int sampleRate, int bitsPerSample, byte[] pcmData) {
        int blockAlign = channels * (bitsPerSample / 8);
        int byteRate = sampleRate * blockAlign;
        int riffChunkSize = 36 + pcmData.length;

        ByteBuffer buf = ByteBuffer.allocate(44 + pcmData.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.put("RIFF".getBytes(StandardCharsets.ISO_8859_1));
        buf.putInt(riffChunkSize);
        buf.put("WAVE".getBytes(StandardCharsets.ISO_8859_1));
        buf.put("fmt ".getBytes(StandardCharsets.ISO_8859_1));
        buf.putInt(16);
        buf.putShort((short) 1); // PCM
        buf.putShort((short) channels);
        buf.putInt(sampleRate);
        buf.putInt(byteRate);
        buf.putShort((short) blockAlign);
        buf.putShort((short) bitsPerSample);
        buf.put("data".getBytes(StandardCharsets.ISO_8859_1));
        buf.putInt(pcmData.length);
        buf.put(pcmData);
        return buf.array();
    }
}
