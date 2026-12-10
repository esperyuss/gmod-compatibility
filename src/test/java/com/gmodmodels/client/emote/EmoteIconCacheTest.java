package com.gmodmodels.client.emote;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmoteIconCacheTest {

    @Test
    void downscalesLargeSquarePngToMaxThumbnailDim() throws IOException {
        BufferedImage img = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        int expectedArgb = (0x80 << 24) | (0xE0 << 16) | (0x70 << 8) | 0x20;
        for (int y = 0; y < 512; y++) {
            for (int x = 0; x < 512; x++) {
                img.setRGB(x, y, expectedArgb);
            }
        }
        byte[] pngBytes = encode(img, "png");

        EmoteIconCache.DecodedThumbnail thumb = EmoteIconCache.decodeThumbnail(
                pngBytes, EmoteIconCache.MAX_THUMBNAIL_DIM);
        assertNotNull(thumb);
        assertEquals(32, thumb.width());
        assertEquals(32, thumb.height());
        assertEquals(32 * 32, thumb.abgrPixels().length);

        int centerAbgr = thumb.abgrPixels()[16 * 32 + 16];
        int a = (centerAbgr >>> 24) & 0xFF;
        int b = (centerAbgr >>> 16) & 0xFF;
        int g = (centerAbgr >>> 8) & 0xFF;
        int r = centerAbgr & 0xFF;
        assertEquals(0x80, a);
        assertTrue(Math.abs(r - 0xE0) <= 2, "Expected R ~0xE0, got " + r);
        assertTrue(Math.abs(g - 0x70) <= 2, "Expected G ~0x70, got " + g);
        assertTrue(Math.abs(b - 0x20) <= 2, "Expected B ~0x20, got " + b);
    }

    @Test
    void downscalesWideJpegPreservingAspectRatio() throws IOException {
        BufferedImage img = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        int expectedRgb = (30 << 16) | (140 << 8) | 220;
        for (int y = 0; y < 200; y++) {
            for (int x = 0; x < 400; x++) {
                img.setRGB(x, y, expectedRgb);
            }
        }
        byte[] jpgBytes = encode(img, "jpg");

        EmoteIconCache.DecodedThumbnail thumb = EmoteIconCache.decodeThumbnail(
                jpgBytes, EmoteIconCache.MAX_THUMBNAIL_DIM);
        assertNotNull(thumb);
        assertEquals(32, thumb.width());
        assertEquals(16, thumb.height());
        assertEquals(32 * 16, thumb.abgrPixels().length);

        int centerAbgr = thumb.abgrPixels()[8 * 32 + 16];
        int a = (centerAbgr >>> 24) & 0xFF;
        int b = (centerAbgr >>> 16) & 0xFF;
        int g = (centerAbgr >>> 8) & 0xFF;
        int r = centerAbgr & 0xFF;
        assertEquals(255, a);
        assertTrue(Math.abs(r - 30) <= 12, "Expected R ~30, got " + r);
        assertTrue(Math.abs(g - 140) <= 12, "Expected G ~140, got " + g);
        assertTrue(Math.abs(b - 220) <= 12, "Expected B ~220, got " + b);
    }

    @Test
    void doesNotUpscaleSmallIcons() throws IOException {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        int argb = (0xFF << 24) | (0x40 << 16) | (0x90 << 8) | 0xC0;
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, argb);
            }
        }
        byte[] pngBytes = encode(img, "png");

        EmoteIconCache.DecodedThumbnail thumb = EmoteIconCache.decodeThumbnail(
                pngBytes, EmoteIconCache.MAX_THUMBNAIL_DIM);
        assertNotNull(thumb);
        assertEquals(16, thumb.width());
        assertEquals(16, thumb.height());
        assertEquals(16 * 16, thumb.abgrPixels().length);
    }

    @Test
    void handlesNullEmptyAndCorruptInputGracefully() throws IOException {
        assertNull(EmoteIconCache.decodeThumbnail(null, EmoteIconCache.MAX_THUMBNAIL_DIM));
        assertNull(EmoteIconCache.decodeThumbnail(new byte[0], EmoteIconCache.MAX_THUMBNAIL_DIM));
        assertNull(EmoteIconCache.decodeThumbnail(
                "not a valid image".getBytes(StandardCharsets.UTF_8),
                EmoteIconCache.MAX_THUMBNAIL_DIM));

        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        assertNull(EmoteIconCache.decodeThumbnail(encode(img, "png"), 0));
    }

    private static byte[] encode(BufferedImage img, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, format, out), "ImageIO writer missing for " + format);
        return out.toByteArray();
    }
}
