package com.gmodmodels.source.vtf;

import com.gmodmodels.source.model.SourceTextureData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Pure-Java decoder for Valve Texture Format ({@code .vtf}) v7.1 through v7.5.
 *
 * <p>Handles v7.3+ resource directory lookup ({@code 0x30} high-res image offset) as well as v7.1/v7.2
 * sequential headers, skipping smallest-to-largest mipmaps to decode the highest-resolution mip 0
 * (frame 0, face 0, slice 0) into top-to-bottom RGBA8888 {@link SourceTextureData}.
 */
public final class VtfParser {
    private static final int VTF_MAGIC = 0x00465456; // "VTF\0"
    private static final int TEXTUREFLAGS_CLAMPS = 0x00000004;
    private static final int TEXTUREFLAGS_CLAMPT = 0x00000008;
    private static final int TEXTUREFLAGS_ENVMAP = 0x00004000;

    // Source ImageFormat enum IDs
    public static final int IMAGE_FORMAT_NONE = -1;
    public static final int IMAGE_FORMAT_RGBA8888 = 0;
    public static final int IMAGE_FORMAT_ABGR8888 = 1;
    public static final int IMAGE_FORMAT_RGB888 = 2;
    public static final int IMAGE_FORMAT_BGR888 = 3;
    public static final int IMAGE_FORMAT_RGB565 = 4;
    public static final int IMAGE_FORMAT_I8 = 5;
    public static final int IMAGE_FORMAT_IA88 = 6;
    public static final int IMAGE_FORMAT_P8 = 7;
    public static final int IMAGE_FORMAT_A8 = 8;
    public static final int IMAGE_FORMAT_RGB888_BLUESCREEN = 9;
    public static final int IMAGE_FORMAT_BGR888_BLUESCREEN = 10;
    public static final int IMAGE_FORMAT_ARGB8888 = 11;
    public static final int IMAGE_FORMAT_BGRA8888 = 12;
    public static final int IMAGE_FORMAT_DXT1 = 13;
    public static final int IMAGE_FORMAT_DXT3 = 14;
    public static final int IMAGE_FORMAT_DXT5 = 15;
    public static final int IMAGE_FORMAT_BGRX8888 = 16;
    public static final int IMAGE_FORMAT_BGR565 = 17;
    public static final int IMAGE_FORMAT_BGRX5551 = 18;
    public static final int IMAGE_FORMAT_BGRA4444 = 19;
    public static final int IMAGE_FORMAT_DXT1_ONEBITALPHA = 20;
    public static final int IMAGE_FORMAT_BGRA5551 = 21;
    public static final int IMAGE_FORMAT_UV88 = 22;
    public static final int IMAGE_FORMAT_RGBA16161616F = 24;
    public static final int IMAGE_FORMAT_RGBA16161616 = 25;

    private VtfParser() {
    }

    public static SourceTextureData parse(String name, byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 64) {
            throw new IOException("VTF file too small: " + name);
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int signature = buf.getInt(0);
        if (signature != VTF_MAGIC) {
            throw new IOException("Invalid VTF signature in " + name);
        }
        int major = buf.getInt(4);
        int minor = buf.getInt(8);
        if (major != 7 || minor < 0 || minor > 5) {
            throw new IOException("Unsupported VTF version " + major + "." + minor + " in " + name);
        }

        int headerSize = buf.getInt(12);
        int width = buf.getShort(16) & 0xFFFF;
        int height = buf.getShort(18) & 0xFFFF;
        int flags = buf.getInt(20);
        int frames = Math.max(1, buf.getShort(24) & 0xFFFF);
        int highResFormat = buf.getInt(52);
        int mipmapCount = Math.max(1, buf.get(56) & 0xFF);
        int lowResFormat = buf.getInt(57);
        int lowResWidth = buf.get(61) & 0xFF;
        int lowResHeight = buf.get(62) & 0xFF;

        int depth = 1;
        if (minor >= 2 && bytes.length >= 65) {
            depth = Math.max(1, buf.getShort(63) & 0xFFFF);
        }

        int faces = (flags & TEXTUREFLAGS_ENVMAP) != 0 ? (minor < 5 ? 7 : 6) : 1;

        int highResOffset = -1;
        if (minor >= 3 && bytes.length >= 80) {
            int numResources = buf.getInt(68);
            int resStart = 80;
            for (int i = 0; i < numResources && resStart + (i + 1) * 8 <= bytes.length; i++) {
                int entryPos = resStart + i * 8;
                int tag0 = buf.get(entryPos) & 0xFF;
                int tag1 = buf.get(entryPos + 1) & 0xFF;
                int tag2 = buf.get(entryPos + 2) & 0xFF;
                int rsrcOffset = buf.getInt(entryPos + 4);
                if (tag0 == 0x30 && tag1 == 0x00 && tag2 == 0x00) {
                    highResOffset = rsrcOffset;
                    break;
                }
            }
        }

        if (highResOffset < 0) {
            int lowResBytes = 0;
            if (lowResFormat != IMAGE_FORMAT_NONE && lowResWidth > 0 && lowResHeight > 0) {
                lowResBytes = computeImageSize(lowResWidth, lowResHeight, lowResFormat);
            }
            highResOffset = Math.max(headerSize, 64) + lowResBytes;
        }

        // Mipmaps are stored smallest (mipmapCount - 1) to largest (0)
        long skipBytes = 0L;
        for (int mip = mipmapCount - 1; mip >= 1; mip--) {
            int mw = Math.max(1, width >> mip);
            int mh = Math.max(1, height >> mip);
            int md = Math.max(1, depth >> mip);
            skipBytes += (long) frames * faces * md * computeImageSize(mw, mh, highResFormat);
        }

        long mip0PosLong = highResOffset + skipBytes;
        int mip0Size = computeImageSize(width, height, highResFormat);
        if (mip0PosLong < 0 || mip0PosLong + mip0Size > bytes.length) {
            // Retry without envmap 7th sphere-map face if v7.1-v7.4 file omitted it
            if ((flags & TEXTUREFLAGS_ENVMAP) != 0 && faces == 7) {
                long skip6 = 0L;
                for (int mip = mipmapCount - 1; mip >= 1; mip--) {
                    int mw = Math.max(1, width >> mip);
                    int mh = Math.max(1, height >> mip);
                    int md = Math.max(1, depth >> mip);
                    skip6 += (long) frames * 6 * md * computeImageSize(mw, mh, highResFormat);
                }
                if (highResOffset + skip6 + mip0Size <= bytes.length) {
                    mip0PosLong = highResOffset + skip6;
                }
            }
        }

        if (mip0PosLong < 0 || mip0PosLong + mip0Size > bytes.length) {
            throw new IOException("Truncated VTF mip 0 data in " + name
                    + " (offset=" + mip0PosLong + ", size=" + mip0Size + ", fileLen=" + bytes.length + ")");
        }

        byte[] rgba = decodeToRgba8888(bytes, (int) mip0PosLong, width, height, highResFormat);
        boolean clampS = (flags & TEXTUREFLAGS_CLAMPS) != 0;
        boolean clampT = (flags & TEXTUREFLAGS_CLAMPT) != 0;
        return new SourceTextureData(name, width, height, rgba, clampS, clampT);
    }

    public static int computeImageSize(int width, int height, int format) throws IOException {
        return switch (format) {
            case IMAGE_FORMAT_DXT1, IMAGE_FORMAT_DXT1_ONEBITALPHA -> {
                int bw = Math.max(1, (width + 3) / 4);
                int bh = Math.max(1, (height + 3) / 4);
                yield bw * bh * 8;
            }
            case IMAGE_FORMAT_DXT3, IMAGE_FORMAT_DXT5 -> {
                int bw = Math.max(1, (width + 3) / 4);
                int bh = Math.max(1, (height + 3) / 4);
                yield bw * bh * 16;
            }
            case IMAGE_FORMAT_RGBA8888, IMAGE_FORMAT_ABGR8888, IMAGE_FORMAT_ARGB8888,
                 IMAGE_FORMAT_BGRA8888, IMAGE_FORMAT_BGRX8888 -> width * height * 4;
            case IMAGE_FORMAT_RGB888, IMAGE_FORMAT_BGR888,
                 IMAGE_FORMAT_RGB888_BLUESCREEN, IMAGE_FORMAT_BGR888_BLUESCREEN -> width * height * 3;
            case IMAGE_FORMAT_RGB565, IMAGE_FORMAT_BGR565, IMAGE_FORMAT_BGRA5551,
                 IMAGE_FORMAT_BGRX5551, IMAGE_FORMAT_BGRA4444, IMAGE_FORMAT_IA88,
                 IMAGE_FORMAT_UV88 -> width * height * 2;
            case IMAGE_FORMAT_I8, IMAGE_FORMAT_A8 -> width * height;
            case IMAGE_FORMAT_RGBA16161616, IMAGE_FORMAT_RGBA16161616F -> width * height * 8;
            default -> throw new IOException("Unsupported VTF image format ID: " + format);
        };
    }

    private static byte[] decodeToRgba8888(byte[] src, int offset, int width, int height, int format)
            throws IOException {
        byte[] out = new byte[width * height * 4];
        switch (format) {
            case IMAGE_FORMAT_RGBA8888 -> System.arraycopy(src, offset, out, 0, out.length);
            case IMAGE_FORMAT_ABGR8888 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 4;
                    int d = i * 4;
                    out[d] = src[s + 3];
                    out[d + 1] = src[s + 2];
                    out[d + 2] = src[s + 1];
                    out[d + 3] = src[s];
                }
            }
            case IMAGE_FORMAT_ARGB8888 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 4;
                    int d = i * 4;
                    out[d] = src[s + 1];
                    out[d + 1] = src[s + 2];
                    out[d + 2] = src[s + 3];
                    out[d + 3] = src[s];
                }
            }
            case IMAGE_FORMAT_BGRA8888 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 4;
                    int d = i * 4;
                    out[d] = src[s + 2];
                    out[d + 1] = src[s + 1];
                    out[d + 2] = src[s];
                    out[d + 3] = src[s + 3];
                }
            }
            case IMAGE_FORMAT_BGRX8888 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 4;
                    int d = i * 4;
                    out[d] = src[s + 2];
                    out[d + 1] = src[s + 1];
                    out[d + 2] = src[s];
                    out[d + 3] = (byte) 0xFF;
                }
            }
            case IMAGE_FORMAT_RGB888, IMAGE_FORMAT_RGB888_BLUESCREEN -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 3;
                    int d = i * 4;
                    out[d] = src[s];
                    out[d + 1] = src[s + 1];
                    out[d + 2] = src[s + 2];
                    out[d + 3] = (byte) 0xFF;
                }
            }
            case IMAGE_FORMAT_BGR888, IMAGE_FORMAT_BGR888_BLUESCREEN -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 3;
                    int d = i * 4;
                    out[d] = src[s + 2];
                    out[d + 1] = src[s + 1];
                    out[d + 2] = src[s];
                    out[d + 3] = (byte) 0xFF;
                }
            }
            case IMAGE_FORMAT_RGB565 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 2;
                    int v = (src[s] & 0xFF) | ((src[s + 1] & 0xFF) << 8);
                    int r5 = (v >>> 11) & 0x1F;
                    int g6 = (v >>> 5) & 0x3F;
                    int b5 = v & 0x1F;
                    int d = i * 4;
                    out[d] = (byte) ((r5 << 3) | (r5 >>> 2));
                    out[d + 1] = (byte) ((g6 << 2) | (g6 >>> 4));
                    out[d + 2] = (byte) ((b5 << 3) | (b5 >>> 2));
                    out[d + 3] = (byte) 0xFF;
                }
            }
            case IMAGE_FORMAT_BGR565 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 2;
                    int v = (src[s] & 0xFF) | ((src[s + 1] & 0xFF) << 8);
                    int b5 = (v >>> 11) & 0x1F;
                    int g6 = (v >>> 5) & 0x3F;
                    int r5 = v & 0x1F;
                    int d = i * 4;
                    out[d] = (byte) ((r5 << 3) | (r5 >>> 2));
                    out[d + 1] = (byte) ((g6 << 2) | (g6 >>> 4));
                    out[d + 2] = (byte) ((b5 << 3) | (b5 >>> 2));
                    out[d + 3] = (byte) 0xFF;
                }
            }
            case IMAGE_FORMAT_BGRA5551, IMAGE_FORMAT_BGRX5551 -> {
                boolean opaque = (format == IMAGE_FORMAT_BGRX5551);
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 2;
                    int v = (src[s] & 0xFF) | ((src[s + 1] & 0xFF) << 8);
                    int a = opaque ? 255 : (((v & 0x8000) != 0) ? 255 : 0);
                    int r5 = (v >>> 10) & 0x1F;
                    int g5 = (v >>> 5) & 0x1F;
                    int b5 = v & 0x1F;
                    int d = i * 4;
                    out[d] = (byte) ((r5 << 3) | (r5 >>> 2));
                    out[d + 1] = (byte) ((g5 << 3) | (g5 >>> 2));
                    out[d + 2] = (byte) ((b5 << 3) | (b5 >>> 2));
                    out[d + 3] = (byte) a;
                }
            }
            case IMAGE_FORMAT_BGRA4444 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 2;
                    int v = (src[s] & 0xFF) | ((src[s + 1] & 0xFF) << 8);
                    int d = i * 4;
                    out[d] = (byte) (((v >>> 8) & 0xF) * 17);
                    out[d + 1] = (byte) (((v >>> 4) & 0xF) * 17);
                    out[d + 2] = (byte) ((v & 0xF) * 17);
                    out[d + 3] = (byte) (((v >>> 12) & 0xF) * 17);
                }
            }
            case IMAGE_FORMAT_I8 -> {
                for (int i = 0; i < width * height; i++) {
                    byte lum = src[offset + i];
                    int d = i * 4;
                    out[d] = lum;
                    out[d + 1] = lum;
                    out[d + 2] = lum;
                    out[d + 3] = (byte) 0xFF;
                }
            }
            case IMAGE_FORMAT_IA88 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 2;
                    byte lum = src[s];
                    byte a = src[s + 1];
                    int d = i * 4;
                    out[d] = lum;
                    out[d + 1] = lum;
                    out[d + 2] = lum;
                    out[d + 3] = a;
                }
            }
            case IMAGE_FORMAT_A8 -> {
                for (int i = 0; i < width * height; i++) {
                    int d = i * 4;
                    out[d] = (byte) 0xFF;
                    out[d + 1] = (byte) 0xFF;
                    out[d + 2] = (byte) 0xFF;
                    out[d + 3] = src[offset + i];
                }
            }
            case IMAGE_FORMAT_UV88 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 2;
                    int d = i * 4;
                    out[d] = src[s];
                    out[d + 1] = src[s + 1];
                    out[d + 2] = (byte) 0xFF;
                    out[d + 3] = (byte) 0xFF;
                }
            }
            case IMAGE_FORMAT_RGBA16161616 -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 8;
                    int d = i * 4;
                    out[d] = src[s + 1];
                    out[d + 1] = src[s + 3];
                    out[d + 2] = src[s + 5];
                    out[d + 3] = src[s + 7];
                }
            }
            case IMAGE_FORMAT_RGBA16161616F -> {
                for (int i = 0; i < width * height; i++) {
                    int s = offset + i * 8;
                    int d = i * 4;
                    for (int ch = 0; ch < 4; ch++) {
                        int h = (src[s + ch * 2] & 0xFF) | ((src[s + ch * 2 + 1] & 0xFF) << 8);
                        float f = float16ToFloat(h);
                        int clamped = Math.max(0, Math.min(255, Math.round(f * 255.0f)));
                        out[d + ch] = (byte) clamped;
                    }
                }
            }
            case IMAGE_FORMAT_DXT1 -> decodeDxt1(src, offset, width, height, out, false);
            case IMAGE_FORMAT_DXT1_ONEBITALPHA -> decodeDxt1(src, offset, width, height, out, true);
            case IMAGE_FORMAT_DXT3 -> decodeDxt3(src, offset, width, height, out);
            case IMAGE_FORMAT_DXT5 -> decodeDxt5(src, offset, width, height, out);
            default -> throw new IOException("Unsupported VTF image format ID: " + format);
        }
        return out;
    }

    private static void decodeDxt1(byte[] src, int offset, int width, int height, byte[] out, boolean oneBitAlpha) {
        int blocksX = Math.max(1, (width + 3) / 4);
        int blocksY = Math.max(1, (height + 3) / 4);
        int[] colors = new int[16];
        int ptr = offset;

        for (int by = 0; by < blocksY; by++) {
            for (int bx = 0; bx < blocksX; bx++) {
                int c0 = readU16(src, ptr);
                int c1 = readU16(src, ptr + 2);
                int indices = readI32(src, ptr + 4);
                ptr += 8;

                decodeColorPalette(c0, c1, colors, oneBitAlpha, false);

                for (int py = 0; py < 4; py++) {
                    int y = by * 4 + py;
                    if (y >= height) {
                        continue;
                    }
                    for (int px = 0; px < 4; px++) {
                        int x = bx * 4 + px;
                        if (x >= width) {
                            continue;
                        }
                        int code = (indices >>> (2 * (py * 4 + px))) & 0x03;
                        int cOff = code * 4;
                        int dst = (y * width + x) * 4;
                        out[dst] = (byte) colors[cOff];
                        out[dst + 1] = (byte) colors[cOff + 1];
                        out[dst + 2] = (byte) colors[cOff + 2];
                        out[dst + 3] = (byte) colors[cOff + 3];
                    }
                }
            }
        }
    }

    private static void decodeDxt3(byte[] src, int offset, int width, int height, byte[] out) {
        int blocksX = Math.max(1, (width + 3) / 4);
        int blocksY = Math.max(1, (height + 3) / 4);
        int[] colors = new int[16];
        int ptr = offset;

        for (int by = 0; by < blocksY; by++) {
            for (int bx = 0; bx < blocksX; bx++) {
                long alphaBits = readI64(src, ptr);
                int c0 = readU16(src, ptr + 8);
                int c1 = readU16(src, ptr + 10);
                int indices = readI32(src, ptr + 12);
                ptr += 16;

                decodeColorPalette(c0, c1, colors, false, true);

                for (int py = 0; py < 4; py++) {
                    int y = by * 4 + py;
                    if (y >= height) {
                        continue;
                    }
                    for (int px = 0; px < 4; px++) {
                        int x = bx * 4 + px;
                        if (x >= width) {
                            continue;
                        }
                        int bitIdx = py * 4 + px;
                        int alpha4 = (int) ((alphaBits >>> (4 * bitIdx)) & 0x0FL);
                        int alpha = alpha4 * 17;
                        int code = (indices >>> (2 * bitIdx)) & 0x03;
                        int cOff = code * 4;
                        int dst = (y * width + x) * 4;
                        out[dst] = (byte) colors[cOff];
                        out[dst + 1] = (byte) colors[cOff + 1];
                        out[dst + 2] = (byte) colors[cOff + 2];
                        out[dst + 3] = (byte) alpha;
                    }
                }
            }
        }
    }

    private static void decodeDxt5(byte[] src, int offset, int width, int height, byte[] out) {
        int blocksX = Math.max(1, (width + 3) / 4);
        int blocksY = Math.max(1, (height + 3) / 4);
        int[] alphas = new int[8];
        int[] colors = new int[16];
        int ptr = offset;

        for (int by = 0; by < blocksY; by++) {
            for (int bx = 0; bx < blocksX; bx++) {
                int a0 = src[ptr] & 0xFF;
                int a1 = src[ptr + 1] & 0xFF;
                long alphaIndices = 0L;
                for (int k = 0; k < 6; k++) {
                    alphaIndices |= ((long) (src[ptr + 2 + k] & 0xFF)) << (8 * k);
                }
                alphas[0] = a0;
                alphas[1] = a1;
                if (a0 > a1) {
                    alphas[2] = (6 * a0 + 1 * a1) / 7;
                    alphas[3] = (5 * a0 + 2 * a1) / 7;
                    alphas[4] = (4 * a0 + 3 * a1) / 7;
                    alphas[5] = (3 * a0 + 4 * a1) / 7;
                    alphas[6] = (2 * a0 + 5 * a1) / 7;
                    alphas[7] = (1 * a0 + 6 * a1) / 7;
                } else {
                    alphas[2] = (4 * a0 + 1 * a1) / 5;
                    alphas[3] = (3 * a0 + 2 * a1) / 5;
                    alphas[4] = (2 * a0 + 3 * a1) / 5;
                    alphas[5] = (1 * a0 + 4 * a1) / 5;
                    alphas[6] = 0;
                    alphas[7] = 255;
                }

                int c0 = readU16(src, ptr + 8);
                int c1 = readU16(src, ptr + 10);
                int indices = readI32(src, ptr + 12);
                ptr += 16;

                decodeColorPalette(c0, c1, colors, false, true);

                for (int py = 0; py < 4; py++) {
                    int y = by * 4 + py;
                    if (y >= height) {
                        continue;
                    }
                    for (int px = 0; px < 4; px++) {
                        int x = bx * 4 + px;
                        if (x >= width) {
                            continue;
                        }
                        int bitIdx = py * 4 + px;
                        int aCode = (int) ((alphaIndices >>> (3 * bitIdx)) & 0x07L);
                        int cCode = (indices >>> (2 * bitIdx)) & 0x03;
                        int cOff = cCode * 4;
                        int dst = (y * width + x) * 4;
                        out[dst] = (byte) colors[cOff];
                        out[dst + 1] = (byte) colors[cOff + 1];
                        out[dst + 2] = (byte) colors[cOff + 2];
                        out[dst + 3] = (byte) alphas[aCode];
                    }
                }
            }
        }
    }

    private static void decodeColorPalette(int c0, int c1, int[] outRgba, boolean oneBitAlpha, boolean forceFourColor) {
        int r0 = ((c0 >>> 11) & 0x1F);
        int g0 = ((c0 >>> 5) & 0x3F);
        int b0 = (c0 & 0x1F);
        r0 = (r0 << 3) | (r0 >>> 2);
        g0 = (g0 << 2) | (g0 >>> 4);
        b0 = (b0 << 3) | (b0 >>> 2);

        int r1 = ((c1 >>> 11) & 0x1F);
        int g1 = ((c1 >>> 5) & 0x3F);
        int b1 = (c1 & 0x1F);
        r1 = (r1 << 3) | (r1 >>> 2);
        g1 = (g1 << 2) | (g1 >>> 4);
        b1 = (b1 << 3) | (b1 >>> 2);

        outRgba[0] = r0;
        outRgba[1] = g0;
        outRgba[2] = b0;
        outRgba[3] = 255;

        outRgba[4] = r1;
        outRgba[5] = g1;
        outRgba[6] = b1;
        outRgba[7] = 255;

        if (forceFourColor || c0 > c1) {
            outRgba[8] = (2 * r0 + r1) / 3;
            outRgba[9] = (2 * g0 + g1) / 3;
            outRgba[10] = (2 * b0 + b1) / 3;
            outRgba[11] = 255;

            outRgba[12] = (r0 + 2 * r1) / 3;
            outRgba[13] = (g0 + 2 * g1) / 3;
            outRgba[14] = (b0 + 2 * b1) / 3;
            outRgba[15] = 255;
        } else {
            outRgba[8] = (r0 + r1) / 2;
            outRgba[9] = (g0 + g1) / 2;
            outRgba[10] = (b0 + b1) / 2;
            outRgba[11] = 255;

            outRgba[12] = 0;
            outRgba[13] = 0;
            outRgba[14] = 0;
            outRgba[15] = oneBitAlpha ? 0 : 255;
        }
    }

    private static int readU16(byte[] src, int off) {
        return (src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8);
    }

    private static int readI32(byte[] src, int off) {
        return (src[off] & 0xFF)
                | ((src[off + 1] & 0xFF) << 8)
                | ((src[off + 2] & 0xFF) << 16)
                | ((src[off + 3] & 0xFF) << 24);
    }

    private static long readI64(byte[] src, int off) {
        long lo = readI32(src, off) & 0xFFFFFFFFL;
        long hi = readI32(src, off + 4) & 0xFFFFFFFFL;
        return lo | (hi << 32);
    }

    public static float float16ToFloat(int half) {
        int sign = (half >>> 15) & 0x1;
        int exp = (half >>> 10) & 0x1F;
        int mant = half & 0x3FF;
        int bits;
        if (exp == 0) {
            if (mant == 0) {
                bits = sign << 31;
            } else {
                int shift = 0;
                while ((mant & 0x400) == 0) {
                    mant <<= 1;
                    shift++;
                }
                mant &= 0x3FF;
                int newExp = 127 - 15 - shift + 1;
                bits = (sign << 31) | (newExp << 23) | (mant << 13);
            }
        } else if (exp == 31) {
            bits = (sign << 31) | (0xFF << 23) | (mant << 13);
        } else {
            bits = (sign << 31) | ((exp + (127 - 15)) << 23) | (mant << 13);
        }
        return Float.intBitsToFloat(bits);
    }
}
