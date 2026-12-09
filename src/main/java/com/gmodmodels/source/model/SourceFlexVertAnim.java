package com.gmodmodels.source.model;

/**
 * Single vertex morph target delta for a Source Engine facial flex.
 *
 * <p>Standardized vertex indexing: {@code vertexIndex} is a zero-based index directly into the
 * owning {@link SourceMesh}'s vertex arrays ({@code positions[vertexIndex * 3 + 0..2]},
 * {@code normals[vertexIndex * 3 + 0..2]}). Loaders must remap VVD/MDL mesh-relative or
 * model-relative indices to this {@link SourceMesh}-local vertex index during import.
 *
 * @param vertexIndex  Zero-based vertex index within the owning {@link SourceMesh}.
 * @param deltaX       Position X offset at weight {@code 1.0}.
 * @param deltaY       Position Y offset at weight {@code 1.0}.
 * @param deltaZ       Position Z offset at weight {@code 1.0}.
 * @param normalDeltaX Normal X offset at weight {@code 1.0}.
 * @param normalDeltaY Normal Y offset at weight {@code 1.0}.
 * @param normalDeltaZ Normal Z offset at weight {@code 1.0}.
 * @param wrinkleDelta Optional wrinkle weight delta ({@code 0.0f} when unused).
 */
public record SourceFlexVertAnim(
        int vertexIndex,
        float deltaX,
        float deltaY,
        float deltaZ,
        float normalDeltaX,
        float normalDeltaY,
        float normalDeltaZ,
        float wrinkleDelta
) {
    public SourceFlexVertAnim(
            int vertexIndex,
            float deltaX,
            float deltaY,
            float deltaZ,
            float normalDeltaX,
            float normalDeltaY,
            float normalDeltaZ
    ) {
        this(vertexIndex, deltaX, deltaY, deltaZ, normalDeltaX, normalDeltaY, normalDeltaZ, 0.0f);
    }
}
