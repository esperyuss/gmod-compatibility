package com.gmodmodels.client.render;

import com.gmodmodels.source.model.SourceMaterial;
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
                || (!mat.translucent() && !mat.additive() && !mat.alphaTest())
                || mat.blendTintByBaseAlpha()
                || mat.selfIllum();
    }
}
