package com.gmodmodels.source.model;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Immutable skeleton bone definition from a Source Engine MDL.
 *
 * @param index        Zero-based bone index in {@link LoadedSourceModel#bones()}.
 * @param name         Bone name (e.g. {@code ValveBiped.Bip01_Head}).
 * @param parentIndex  Parent bone index, or {@code -1} for root bones.
 * @param restPos      Bind-pose local translation relative to the parent bone (Minecraft-converted space).
 * @param restQuat     Bind-pose local orientation relative to the parent bone.
 * @param poseToBone   Inverse bind matrix transforming model-space vertices into bone-local space.
 * @param flags        MDL bone flags bitmask.
 * @param jiggleParams Optional jiggle bone simulation parameters, or {@code null} if not a jiggle bone.
 */
public record SourceBone(
        int index,
        String name,
        int parentIndex,
        Vector3f restPos,
        Quaternionf restQuat,
        Matrix4f poseToBone,
        int flags,
        @Nullable JiggleBoneParams jiggleParams
) {
    public SourceBone {
        name = name != null ? name : "";
        restPos = restPos != null ? new Vector3f(restPos) : new Vector3f();
        restQuat = restQuat != null ? new Quaternionf(restQuat) : new Quaternionf();
        poseToBone = poseToBone != null ? new Matrix4f(poseToBone) : new Matrix4f();
    }
}
