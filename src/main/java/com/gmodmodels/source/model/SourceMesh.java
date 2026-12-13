package com.gmodmodels.source.model;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Triangle mesh belonging to a {@link SourceSubModel}, with pre-converted Minecraft-space vertex attributes.
 *
 * <p>Array lengths for a mesh with {@code N = vertexCount()} vertices:
 * <ul>
 *   <li>{@code positions}: {@code 3 * N} floats ({@code x, y, z})</li>
 *   <li>{@code normals}: {@code 3 * N} floats ({@code nx, ny, nz})</li>
 *   <li>{@code tangents}: {@code 4 * N} floats ({@code tx, ty, tz, handedness})</li>
 *   <li>{@code uvs}: {@code 2 * N} floats ({@code u, v})</li>
 *   <li>{@code boneIds}: {@code 4 * N} ints (up to 4 bone indices per vertex)</li>
 *   <li>{@code boneWeights}: {@code 4 * N} floats (matching weights summing to {@code 1.0})</li>
 *   <li>{@code indices}: {@code 3 * triangleCount} ints (CCW triangle list indexing {@code [0, N)})</li>
 * </ul>
 *
 * <p>Callers must treat all backing arrays as immutable.
 */
public record SourceMesh(
        int materialIndex,
        float[] positions,
        float[] normals,
        float[] tangents,
        float[] uvs,
        int[] boneIds,
        float[] boneWeights,
        int[] indices,
        List<SourceFlex> flexes,
        @Nullable SourceEyeballProjection eyeballProjection
) {
    private static final float[] EMPTY_FLOATS = new float[0];
    private static final int[] EMPTY_INTS = new int[0];

    public SourceMesh {
        positions = positions != null ? positions : EMPTY_FLOATS;
        normals = normals != null ? normals : EMPTY_FLOATS;
        tangents = tangents != null ? tangents : EMPTY_FLOATS;
        uvs = uvs != null ? uvs : EMPTY_FLOATS;
        boneIds = boneIds != null ? boneIds : EMPTY_INTS;
        boneWeights = boneWeights != null ? boneWeights : EMPTY_FLOATS;
        indices = indices != null ? indices : EMPTY_INTS;
        flexes = flexes != null ? List.copyOf(flexes) : List.of();
    }

    public SourceMesh(
            int materialIndex,
            float[] positions,
            float[] normals,
            float[] tangents,
            float[] uvs,
            int[] boneIds,
            float[] boneWeights,
            int[] indices,
            List<SourceFlex> flexes
    ) {
        this(materialIndex, positions, normals, tangents, uvs, boneIds, boneWeights, indices, flexes, null);
    }

    public int vertexCount() {
        return positions.length / 3;
    }

    public int triangleCount() {
        return indices.length / 3;
    }
}
