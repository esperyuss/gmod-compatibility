package com.gmodmodels.source.model;

import java.util.List;

/**
 * Sub-model choice within a {@link SourceBodyPart} (bodygroup variant).
 *
 * @param name   Sub-model name (may be blank for hidden/empty bodygroup options).
 * @param meshes Immutable list of meshes belonging to this sub-model.
 */
public record SourceSubModel(
        String name,
        List<SourceMesh> meshes
) {
    public SourceSubModel {
        name = name != null ? name : "";
        meshes = meshes != null ? List.copyOf(meshes) : List.of();
    }
}
