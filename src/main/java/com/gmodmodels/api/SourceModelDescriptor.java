package com.gmodmodels.api;

/**
 * Lightweight metadata descriptor for an available Source Engine model.
 *
 * @param modelId      Canonical model identifier (e.g. {@code builtin:alyx} or {@code custom/hl2/alyx}).
 * @param displayName  Human-readable name shown in selection UIs.
 * @param sourceOrigin Origin label (e.g. {@code Builtin}, {@code gmod_models/}, or pack name).
 * @param builtin      Whether this model is bundled inside the mod resources.
 */
public record SourceModelDescriptor(
        String modelId,
        String displayName,
        String sourceOrigin,
        boolean builtin
) {
    public SourceModelDescriptor {
        modelId = modelId != null ? modelId : "";
        displayName = displayName != null ? displayName : "";
        sourceOrigin = sourceOrigin != null ? sourceOrigin : "";
    }
}
