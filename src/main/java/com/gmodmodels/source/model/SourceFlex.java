package com.gmodmodels.source.model;

import java.util.List;

/**
 * Named facial flex morph target belonging to a {@link SourceMesh}.
 *
 * @param name      Flex name (e.g. {@code blink}, {@code smile}).
 * @param vertAnims Immutable list of per-vertex morph deltas referencing vertices of the owning {@link SourceMesh}.
 */
public record SourceFlex(
        String name,
        List<SourceFlexVertAnim> vertAnims
) {
    public SourceFlex {
        name = name != null ? name : "";
        vertAnims = vertAnims != null ? List.copyOf(vertAnims) : List.of();
    }
}
