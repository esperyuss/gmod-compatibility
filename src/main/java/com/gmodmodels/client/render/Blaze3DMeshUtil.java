package com.gmodmodels.client.render;

import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceTextureData;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * Pure-Java utility methods for preparing Source Engine triangle meshes and materials
 * for Minecraft's Blaze3D {@code VertexFormat.Mode.QUADS} entity render pipeline
 * (including Iris shaderpack compatibility).
 */
public final class Blaze3DMeshUtil {
    private Blaze3DMeshUtil() {
    }

    /**
     * Expands a CCW triangle-list index array into 4-index degenerate quads {@code (i0, i1, i2, i2)}
     * suitable for {@code VertexFormat.Mode.QUADS}.
     *
     * <p>Trailing incomplete triangles ({@code < 3} remaining indices) and any triangle referencing an
     * out-of-range vertex index are skipped cleanly without shifting quad alignment.
     *
     * @param triangleIndices Source triangle-list indices (3 per triangle).
     * @param vertexCount     Total vertex count in the owning mesh.
     * @return Expanded quad-index array (length is always a multiple of 4).
     */
    public static int[] expandTrianglesToQuadIndices(int @Nullable [] triangleIndices, int vertexCount) {
        if (triangleIndices == null || triangleIndices.length < 3 || vertexCount <= 0) {
            return new int[0];
        }

        int maxTriangles = triangleIndices.length / 3;
        int[] expanded = new int[maxTriangles * 4];
        int out = 0;

        for (int t = 0; t + 2 < triangleIndices.length; t += 3) {
            int i0 = triangleIndices[t];
            int i1 = triangleIndices[t + 1];
            int i2 = triangleIndices[t + 2];
            if (i0 < 0 || i0 >= vertexCount
                    || i1 < 0 || i1 >= vertexCount
                    || i2 < 0 || i2 >= vertexCount) {
                continue;
            }
            expanded[out++] = i0;
            expanded[out++] = i1;
            expanded[out++] = i2;
            expanded[out++] = i2;
        }

        return out == expanded.length ? expanded : Arrays.copyOf(expanded, out);
    }

    /**
     * Returns {@code true} when a material's base texture alpha channel should be forced to opaque
     * ({@code 255}) for Blaze3D/Iris rendering so Source Engine specular, self-illum, or tint masks
     * stored in base alpha are never alpha-discarded by shaderpacks or shadow passes.
     */
    public static boolean shouldForceOpaqueAlpha(@Nullable SourceMaterial mat) {
        return mat == null
                || mat.isEyeShader()
                || (!mat.translucent() && !mat.additive() && !mat.alphaTest())
                || mat.blendTintByBaseAlpha()
                || mat.selfIllum();
    }

    /**
     * Composites a Source {@code Eyes} shader's {@code $iris} texture over the representative sclera
     * color of its {@code $basetexture} into a single clamped, opaque RGBA8888 texture suitable for
     * single-texture pipelines (such as Blaze3D / Iris fallback).
     *
     * <p>Where {@code irisTexture} has alpha {@code 0} (e.g. transparent borders around a cartoon pupil),
     * the sclera RGB shows through; where {@code irisTexture} is opaque (e.g. full-sclera + pupil
     * textures), {@code irisTexture}'s RGB is preserved verbatim.
     */
    public static SourceTextureData compositeEyesTexture(
            @Nullable SourceTextureData baseTexture,
            SourceTextureData irisTexture
    ) {
        int scleraR = 255;
        int scleraG = 255;
        int scleraB = 255;
        if (baseTexture != null
                && baseTexture.width() > 0
                && baseTexture.height() > 0
                && baseTexture.rgbaBytes().length >= baseTexture.width() * baseTexture.height() * 4) {
            byte[] baseRgba = baseTexture.rgbaBytes();
            int bw = baseTexture.width();
            int bh = baseTexture.height();
            int stepX = Math.max(1, bw / 32);
            int stepY = Math.max(1, bh / 32);
            long sumR = 0L;
            long sumG = 0L;
            long sumB = 0L;
            long samples = 0L;
            for (int y = 0; y < bh; y += stepY) {
                for (int x = 0; x < bw; x += stepX) {
                    int idx = (y * bw + x) * 4;
                    sumR += baseRgba[idx] & 0xFF;
                    sumG += baseRgba[idx + 1] & 0xFF;
                    sumB += baseRgba[idx + 2] & 0xFF;
                    samples++;
                }
            }
            if (samples > 0L) {
                scleraR = (int) (sumR / samples);
                scleraG = (int) (sumG / samples);
                scleraB = (int) (sumB / samples);
            }
        }

        int w = irisTexture.width();
        int h = irisTexture.height();
        byte[] src = irisTexture.rgbaBytes();
        byte[] out = new byte[w * h * 4];
        int pixels = Math.min(w * h, src.length / 4);
        for (int i = 0; i < pixels; i++) {
            int idx = i * 4;
            int r = src[idx] & 0xFF;
            int g = src[idx + 1] & 0xFF;
            int b = src[idx + 2] & 0xFF;
            int a = src[idx + 3] & 0xFF;
            int invA = 255 - a;
            out[idx] = (byte) ((scleraR * invA + r * a + 127) / 255);
            out[idx + 1] = (byte) ((scleraG * invA + g * a + 127) / 255);
            out[idx + 2] = (byte) ((scleraB * invA + b * a + 127) / 255);
            out[idx + 3] = (byte) 0xFF;
        }
        return new SourceTextureData(irisTexture.name() + "#eyes_composite", w, h, out, true, true);
    }
}
