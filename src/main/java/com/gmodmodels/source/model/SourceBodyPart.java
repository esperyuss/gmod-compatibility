package com.gmodmodels.source.model;

import java.util.List;

/**
 * Bodypart (bodygroup) container from a Source Engine MDL.
 *
 * @param name      Bodygroup name.
 * @param base      Source MDL bodypart bit-stride base value.
 * @param subModels Available sub-model variants for this bodygroup; index {@code 0} is the default.
 */
public record SourceBodyPart(
        String name,
        int base,
        List<SourceSubModel> subModels
) {
    public SourceBodyPart {
        name = name != null ? name : "";
        subModels = subModels != null ? List.copyOf(subModels) : List.of();
    }
}
