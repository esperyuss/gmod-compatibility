package com.gmodmodels.animation;

import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

/**
 * Hierarchical skeleton solver converting bone-local {@code (pos, quat)} transforms into
 * Minecraft Y-up {@code worldBoneMatrices} and final {@code skinningMatrices}.
 *
 * <p>Preserves the bind-pose identity invariant: when all local transforms equal
 * {@code (bone.restPos(), bone.restQuat())}, {@code worldBoneMatrices[i] * bone.poseToBone()}
 * equals the Source-to-Minecraft root basis transform.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class SkeletonSolver {

    /**
     * Output pair of solved model-space bone matrices and final GPU/CPU skinning matrices.
     */
    public record SolvedSkeleton(
            Matrix4f[] worldBoneMatrices,
            Matrix4f[] skinningMatrices
    ) {
    }

    private SkeletonSolver() {
    }

    /**
     * Computes the Source Z-up to Minecraft Y-up root basis transform:
     * {@code rotateY(rootYawOffsetDeg - config.yawOffsetDeg) * rotateX(-PI/2) * scale(recommendedScale * config.scale)}.
     */
    public static Matrix4f computeRootBasis(LoadedSourceModel model, EntityAnimInput input) {
        float recScale = model != null ? model.recommendedScale() : 1.0f;
        float cfgScale = (input != null && input.config() != null) ? input.config().scale() : 1.0f;
        float baseYawDeg = model != null ? model.rootYawOffsetDeg() : 0.0f;
        float userYawOffsetDeg = (input != null && input.config() != null) ? input.config().yawOffsetDeg() : 0.0f;
        float yawDeg = baseYawDeg - userYawOffsetDeg;
        return computeRootBasis(yawDeg, recScale * cfgScale);
    }

    /**
     * Computes the Source Z-up to Minecraft Y-up root basis transform from explicit yaw and uniform scale.
     */
    public static Matrix4f computeRootBasis(float rootYawOffsetDeg, float totalScale) {
        float safeScale = Float.isFinite(totalScale) && totalScale > 0.0f ? totalScale : 1.0f;
        float yawRad = (float) Math.toRadians(Float.isFinite(rootYawOffsetDeg) ? rootYawOffsetDeg : 0.0f);
        return new Matrix4f()
                .rotateY(yawRad)
                .rotateX((float) (-Math.PI / 2.0))
                .scale(safeScale);
    }

    /**
     * Solves hierarchical world-space bone matrices and skinning matrices from local bone transforms.
     *
     * @param model          Loaded Source model.
     * @param input          Entity animation input (used for appearance scale).
     * @param localPositions Per-bone local positions (length {@code model.bones().size()}).
     * @param localRotations Per-bone local rotations (length {@code model.bones().size()}).
     */
    public static SolvedSkeleton solve(
            LoadedSourceModel model,
            EntityAnimInput input,
            Vector3f[] localPositions,
            Quaternionf[] localRotations
    ) {
        if (model == null || model.bones().isEmpty()) {
            return new SolvedSkeleton(new Matrix4f[0], new Matrix4f[0]);
        }

        List<SourceBone> bones = model.bones();
        int boneCount = bones.size();
        Matrix4f rootBasis = computeRootBasis(model, input);

        Matrix4f[] localMatrices = new Matrix4f[boneCount];
        for (int i = 0; i < boneCount; i++) {
            SourceBone bone = bones.get(i);
            Vector3f pos = (localPositions != null && i < localPositions.length && localPositions[i] != null)
                    ? localPositions[i]
                    : bone.restPos();
            Quaternionf rot = (localRotations != null && i < localRotations.length && localRotations[i] != null)
                    ? localRotations[i]
                    : bone.restQuat();

            Quaternionf unitRot = new Quaternionf(rot).normalize();
            localMatrices[i] = new Matrix4f().translationRotate(pos, unitRot);
        }

        Matrix4f[] worldBoneMatrices = new Matrix4f[boneCount];
        // Track recursion state (0 = unvisited, 1 = visiting, 2 = done) to stay safe on out-of-order parents
        byte[] state = new byte[boneCount];
        for (int i = 0; i < boneCount; i++) {
            if (state[i] == 0) {
                resolveBoneWorld(i, bones, localMatrices, rootBasis, worldBoneMatrices, state);
            }
        }

        Matrix4f[] skinningMatrices = new Matrix4f[boneCount];
        for (int i = 0; i < boneCount; i++) {
            skinningMatrices[i] = new Matrix4f(worldBoneMatrices[i]).mul(bones.get(i).poseToBone());
        }

        return new SolvedSkeleton(worldBoneMatrices, skinningMatrices);
    }

    /**
     * Solves bone world-space matrices in unscaled/unrotated Source space (without {@code rootBasis})
     * or with {@code rootBasis} for bind pose inspection.
     */
    public static Matrix4f[] solveBindWorldMatrices(LoadedSourceModel model, EntityAnimInput input) {
        if (model == null || model.bones().isEmpty()) {
            return new Matrix4f[0];
        }
        return solve(model, input, null, null).worldBoneMatrices();
    }

    private static void resolveBoneWorld(
            int index,
            List<SourceBone> bones,
            Matrix4f[] localMatrices,
            Matrix4f rootBasis,
            Matrix4f[] worldOut,
            byte[] state
    ) {
        state[index] = 1;
        SourceBone bone = bones.get(index);
        int parent = bone.parentIndex();

        if (parent >= 0 && parent < bones.size() && parent != index && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveBoneWorld(parent, bones, localMatrices, rootBasis, worldOut, state);
            }
            worldOut[index] = new Matrix4f(worldOut[parent]).mul(localMatrices[index]);
        } else {
            worldOut[index] = new Matrix4f(rootBasis).mul(localMatrices[index]);
        }
        state[index] = 2;
    }
}
