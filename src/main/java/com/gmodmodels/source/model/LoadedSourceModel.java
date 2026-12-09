package com.gmodmodels.source.model;

import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Complete immutable representation of a loaded Source Engine model ready for animation and rendering.
 *
 * @param modelId          Canonical model identifier (e.g. {@code builtin:alyx} or {@code custom/kleiner}).
 * @param displayName      Human-readable model display name.
 * @param bones            Skeleton bone hierarchy in topological order.
 * @param bodyParts        Bodyparts (bodygroups) containing selectable sub-models and meshes.
 * @param materials        Material table referenced by mesh {@code materialIndex} and {@code skinFamilies}.
 * @param skinFamilies     Skin lookup table {@code skinFamilies[skinIndex][materialSlot] -> materialIndex}.
 * @param attachments      Named bone-bound attachment points.
 * @param sequences        Available skeletal animation sequences.
 * @param flexNames        Distinct facial flex controller/shape names exposed by this model.
 * @param recommendedScale Suggested scale multiplier to fit Minecraft character proportions.
 * @param rootYawOffsetDeg Root yaw alignment offset in degrees.
 * @param eyePosition      Model eye position in Minecraft-converted model space.
 * @param hullMin          Minimum collision/render hull bound.
 * @param hullMax          Maximum collision/render hull bound.
 */
public record LoadedSourceModel(
        String modelId,
        String displayName,
        List<SourceBone> bones,
        List<SourceBodyPart> bodyParts,
        List<SourceMaterial> materials,
        int[][] skinFamilies,
        List<SourceAttachment> attachments,
        List<SourceSequence> sequences,
        List<String> flexNames,
        float recommendedScale,
        float rootYawOffsetDeg,
        Vector3f eyePosition,
        Vector3f hullMin,
        Vector3f hullMax
) {
    private static final int[][] EMPTY_SKINS = new int[0][];

    public LoadedSourceModel {
        modelId = modelId != null ? modelId : "";
        displayName = displayName != null ? displayName : "";
        bones = bones != null ? List.copyOf(bones) : List.of();
        bodyParts = bodyParts != null ? List.copyOf(bodyParts) : List.of();
        materials = materials != null ? List.copyOf(materials) : List.of();
        skinFamilies = copySkinFamilies(skinFamilies);
        attachments = attachments != null ? List.copyOf(attachments) : List.of();
        sequences = sequences != null ? List.copyOf(sequences) : List.of();
        flexNames = flexNames != null ? List.copyOf(flexNames) : List.of();
        recommendedScale = Float.isFinite(recommendedScale) && recommendedScale > 0.0f ? recommendedScale : 1.0f;
        rootYawOffsetDeg = Float.isFinite(rootYawOffsetDeg) ? rootYawOffsetDeg : 0.0f;
        eyePosition = eyePosition != null ? new Vector3f(eyePosition) : new Vector3f(0.0f, 1.62f, 0.0f);
        hullMin = hullMin != null ? new Vector3f(hullMin) : new Vector3f(-0.3f, 0.0f, -0.3f);
        hullMax = hullMax != null ? new Vector3f(hullMax) : new Vector3f(0.3f, 1.8f, 0.3f);
    }

    private static int[][] copySkinFamilies(int[][] input) {
        if (input == null || input.length == 0) {
            return EMPTY_SKINS;
        }
        int[][] copy = new int[input.length][];
        for (int i = 0; i < input.length; i++) {
            copy[i] = input[i] != null ? input[i].clone() : new int[0];
        }
        return copy;
    }

    /**
     * Resolves the material index in {@link #materials()} for a given skin index and mesh material slot.
     *
     * @param skin         Requested skin family index.
     * @param materialSlot Mesh material slot index.
     * @return Resolved index into {@link #materials()}, or {@code -1} if no materials are present.
     */
    public int resolveMaterialIndex(int skin, int materialSlot) {
        if (materials.isEmpty()) {
            return -1;
        }
        int resolvedIndex = materialSlot;
        if (skinFamilies.length > 0) {
            int skinIndex = (skin >= 0 && skin < skinFamilies.length) ? skin : 0;
            int[] family = skinFamilies[skinIndex];
            if (materialSlot >= 0 && materialSlot < family.length) {
                resolvedIndex = family[materialSlot];
            }
        }
        if (resolvedIndex >= 0 && resolvedIndex < materials.size()) {
            return resolvedIndex;
        }
        return (materialSlot >= 0 && materialSlot < materials.size()) ? materialSlot : 0;
    }

    /**
     * Collects all active {@link SourceMesh} instances for the supplied bodygroup selections.
     *
     * @param bodygroups Map of {@link SourceBodyPart#name()} to selected sub-model index.
     * @return Immutable list of active meshes across all bodyparts.
     */
    public List<SourceMesh> collectActiveMeshes(Map<String, Integer> bodygroups) {
        if (bodyParts.isEmpty()) {
            return List.of();
        }
        List<SourceMesh> active = new ArrayList<>();
        for (SourceBodyPart part : bodyParts) {
            List<SourceSubModel> subModels = part.subModels();
            if (subModels.isEmpty()) {
                continue;
            }
            int selected = 0;
            if (bodygroups != null) {
                Integer requested = bodygroups.get(part.name());
                if (requested != null && requested >= 0 && requested < subModels.size()) {
                    selected = requested;
                }
            }
            active.addAll(subModels.get(selected).meshes());
        }
        return List.copyOf(active);
    }

    /**
     * Finds an attachment by name (exact match first, then case-insensitive).
     */
    public @Nullable SourceAttachment findAttachment(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        for (SourceAttachment attachment : attachments) {
            if (attachment.name().equals(name)) {
                return attachment;
            }
        }
        for (SourceAttachment attachment : attachments) {
            if (attachment.name().equalsIgnoreCase(name)) {
                return attachment;
            }
        }
        return null;
    }

    /**
     * Finds a sequence by name (exact match first, then case-insensitive).
     */
    public @Nullable SourceSequence findSequence(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        for (SourceSequence sequence : sequences) {
            if (sequence.name().equals(name)) {
                return sequence;
            }
        }
        for (SourceSequence sequence : sequences) {
            if (sequence.name().equalsIgnoreCase(name)) {
                return sequence;
            }
        }
        return null;
    }
}
