package com.gmodmodels.source;

import com.gmodmodels.source.builtin.BuiltinTestModelGenerator;
import com.gmodmodels.source.model.SourceTextureData;
import com.gmodmodels.source.vtf.VtfParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class VtfParserTest {
    @Test
    void decodesDxt5AndRgba8888V73WithResourceDirectory() throws IOException {
        byte[] src = new byte[4 * 4 * 4];
        for (int i = 0; i < 16; i++) {
            src[i * 4] = (byte) 200;
            src[i * 4 + 1] = (byte) 100;
            src[i * 4 + 2] = (byte) 50;
            src[i * 4 + 3] = (byte) 180;
        }
        byte[] dxt5Vtf = BuiltinTestModelGenerator.encodeVtfDxt5(4, 4, src);
        SourceTextureData tex = VtfParser.parse("test_dxt5.vtf", dxt5Vtf);
        assertEquals(4, tex.width());
        assertEquals(4, tex.height());
        assertEquals(64, tex.rgbaBytes().length);
        assertTrue(Math.abs((tex.rgbaBytes()[0] & 0xFF) - 200) <= 16);
        assertTrue(Math.abs((tex.rgbaBytes()[1] & 0xFF) - 100) <= 16);
        assertTrue(Math.abs((tex.rgbaBytes()[2] & 0xFF) - 50) <= 16);
        assertTrue(Math.abs((tex.rgbaBytes()[3] & 0xFF) - 180) <= 8);
    }

    @Test
    void decodesV71WithMipmapSkippingAndMultipleUncompressedFormats() throws IOException {
        // Test BGRA8888 with 2 mipmaps (mip1=2x2 skipped, mip0=4x4 read) + CLAMP_S/T
        int mip1Size = 2 * 2 * 4;
        int mip0Size = 4 * 4 * 4;
        byte[] file = new byte[64 + mip1Size + mip0Size];
        ByteBuffer buf = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, 0x00465456);
        buf.putInt(4, 7);
        buf.putInt(8, 1);
        buf.putInt(12, 64);
        buf.putShort(16, (short) 4);
        buf.putShort(18, (short) 4);
        buf.putInt(20, 0x0C); // CLAMPS | CLAMPT
        buf.putShort(24, (short) 1);
        buf.putInt(52, VtfParser.IMAGE_FORMAT_BGRA8888);
        buf.put(56, (byte) 2); // 2 mipmaps
        buf.putInt(57, VtfParser.IMAGE_FORMAT_NONE);

        // Fill mip0 pixel (0,0) with BGRA = (10, 20, 30, 250) -> RGBA (30, 20, 10, 250)
        int mip0Start = 64 + mip1Size;
        file[mip0Start] = 10;
        file[mip0Start + 1] = 20;
        file[mip0Start + 2] = 30;
        file[mip0Start + 3] = (byte) 250;

        SourceTextureData parsed = VtfParser.parse("bgra.vtf", file);
        assertTrue(parsed.clampS());
        assertTrue(parsed.clampT());
        assertEquals(30, parsed.rgbaBytes()[0] & 0xFF);
        assertEquals(20, parsed.rgbaBytes()[1] & 0xFF);
        assertEquals(10, parsed.rgbaBytes()[2] & 0xFF);
        assertEquals(250, parsed.rgbaBytes()[3] & 0xFF);
    }

    @Test
    void decodesDxt1Dxt3Rgb565I8Ia88Rgba16F() throws IOException {
        // DXT1_ONEBITALPHA: c0=0x0000, c1=0xFFFF (c0 <= c1 -> code 3 is alpha 0)
        byte[] dxt1 = new byte[8];
        dxt1[0] = 0; dxt1[1] = 0;
        dxt1[2] = (byte) 0xFF; dxt1[3] = (byte) 0xFF;
        // pixel 0 code 0 (black, alpha 255), pixel 1 code 3 (transparent, alpha 0)
        dxt1[4] = (byte) (0 | (3 << 2));
        SourceTextureData t1 = VtfParser.parse("dxt1", buildSingleMipV73(4, 4, VtfParser.IMAGE_FORMAT_DXT1_ONEBITALPHA, dxt1));
        assertEquals(255, t1.rgbaBytes()[3] & 0xFF);
        assertEquals(0, t1.rgbaBytes()[7] & 0xFF);

        // DXT3: pixel 0 alpha nibble = 0xF (255), pixel 1 = 0x8 (136)
        byte[] dxt3 = new byte[16];
        dxt3[0] = (byte) 0x8F;
        dxt3[8] = (byte) 0xFF; dxt3[9] = (byte) 0xFF;
        SourceTextureData t3 = VtfParser.parse("dxt3", buildSingleMipV73(4, 4, VtfParser.IMAGE_FORMAT_DXT3, dxt3));
        assertEquals(255, t3.rgbaBytes()[3] & 0xFF);
        assertEquals(136, t3.rgbaBytes()[7] & 0xFF);

        // RGB565 pure red (0xF800)
        byte[] rgb565 = new byte[]{0x00, (byte) 0xF8};
        SourceTextureData t565 = VtfParser.parse("rgb565", buildSingleMipV73(1, 1, VtfParser.IMAGE_FORMAT_RGB565, rgb565));
        assertEquals(255, t565.rgbaBytes()[0] & 0xFF);
        assertEquals(0, t565.rgbaBytes()[1] & 0xFF);
        assertEquals(0, t565.rgbaBytes()[2] & 0xFF);

        // IA88
        SourceTextureData tia = VtfParser.parse("ia88", buildSingleMipV73(1, 1, VtfParser.IMAGE_FORMAT_IA88, new byte[]{99, 42}));
        assertEquals(99, tia.rgbaBytes()[0] & 0xFF);
        assertEquals(99, tia.rgbaBytes()[1] & 0xFF);
        assertEquals(42, tia.rgbaBytes()[3] & 0xFF);

        // RGBA16161616F (1.0f = 0x3C00 in float16)
        byte[] f16 = new byte[]{0x00, 0x3C, 0x00, 0x00, 0x00, 0x3C, 0x00, 0x3C};
        SourceTextureData tf16 = VtfParser.parse("f16", buildSingleMipV73(1, 1, VtfParser.IMAGE_FORMAT_RGBA16161616F, f16));
        assertEquals(255, tf16.rgbaBytes()[0] & 0xFF);
        assertEquals(0, tf16.rgbaBytes()[1] & 0xFF);
        assertEquals(255, tf16.rgbaBytes()[2] & 0xFF);
        assertEquals(255, tf16.rgbaBytes()[3] & 0xFF);
    }

    private static byte[] buildSingleMipV73(int w, int h, int format, byte[] data) {
        int hdr = 96;
        ByteBuffer buf = ByteBuffer.allocate(hdr + data.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, 0x00465456);
        buf.putInt(4, 7);
        buf.putInt(8, 3);
        buf.putInt(12, hdr);
        buf.putShort(16, (short) w);
        buf.putShort(18, (short) h);
        buf.putShort(24, (short) 1);
        buf.putInt(52, format);
        buf.put(56, (byte) 1);
        buf.putInt(57, VtfParser.IMAGE_FORMAT_NONE);
        buf.putShort(63, (short) 1);
        buf.putInt(68, 1);
        buf.put(80, (byte) 0x30);
        buf.putInt(84, hdr);
        System.arraycopy(data, 0, buf.array(), hdr, data.length);
        return buf.array();
    }
}
