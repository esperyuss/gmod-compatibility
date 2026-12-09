package com.gmodmodels.source.model;

/**
 * Decoded VTF texture image stored as top-to-bottom RGBA8888 pixels.
 *
 * <p>Callers must treat {@code rgbaBytes} as immutable.
 *
 * @param name      Canonical texture path/name.
 * @param width     Image width in pixels.
 * @param height    Image height in pixels.
 * @param rgbaBytes Pixel data in RGBA8888 order ({@code width * height * 4} bytes), top-to-bottom.
 * @param clampS    Whether horizontal UVs clamp to edge ({@code CLAMP_S}).
 * @param clampT    Whether vertical UVs clamp to edge ({@code CLAMP_T}).
 */
public record SourceTextureData(
        String name,
        int width,
        int height,
        byte[] rgbaBytes,
        boolean clampS,
        boolean clampT
) {
    private static final byte[] EMPTY_BYTES = new byte[0];

    public SourceTextureData {
        name = name != null ? name : "";
        width = Math.max(0, width);
        height = Math.max(0, height);
        rgbaBytes = rgbaBytes != null ? rgbaBytes : EMPTY_BYTES;
    }
}
