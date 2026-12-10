package com.gmodmodels.animation;

import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceBone;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.BitSet;
import java.util.List;
import java.util.Locale;

/**
 * Resolves Source Engine MDL hand {@code $attachment} points, fallback hand/finger bone grips,
 * arm bone hierarchies, and scale-free first/third-person item alignment transforms.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class SourceHandAttachmentResolver {
    private static final String[] RIGHT_ATTACHMENT_CANDIDATES = {
            "anim_attachment_RH",
            "righthand",
            "right_hand",
            "hand_r",
            "r_hand",
            "weapon_hand_r",
            "weapon_bone_r",
            "weapon_bone",
            "hand_right"
    };

    private static final String[] LEFT_ATTACHMENT_CANDIDATES = {
            "anim_attachment_LH",
            "lefthand",
            "left_hand",
            "hand_l",
            "l_hand",
            "weapon_hand_l",
            "weapon_bone_l",
            "hand_left"
    };

    public record ResolvedHandGrip(
            Vector3f position,
            Quaternionf orientation,
            Vector3f forearmPosition,
            Vector3f handPosition,
            float forearmLength,
            int upperArmBoneIndex,
            int forearmBoneIndex,
            int handBoneIndex,
            boolean fromMdlAttachment,
            String sourceName
    ) {
    }

    private SourceHandAttachmentResolver() {
    }

    /**
     * Resolves the model-space grip transform for {@code rightHand} using MDL {@code $attachment}
     * transforms first, then falling back to hand and child finger bones.
     */
    public static @Nullable ResolvedHandGrip resolveHandGrip(
            @Nullable LoadedSourceModel model,
            @Nullable ModelPoseResult pose,
            boolean rightHand
    ) {
        if (model == null || pose == null || pose.worldBoneMatrices().length == 0) {
            return null;
        }
        List<SourceBone> bones = model.bones();
        Matrix4f[] worldBones = pose.worldBoneMatrices();

        ValveBipedMapper.MappedSkeleton rig = ValveBipedMapper.mapSkeleton(bones);
        int upperArmIdx = rig.indexOf(rightHand ? ValveBipedMapper.ValveBipedBone.R_UPPERARM : ValveBipedMapper.ValveBipedBone.L_UPPERARM);
        int forearmIdx = rig.indexOf(rightHand ? ValveBipedMapper.ValveBipedBone.R_FOREARM : ValveBipedMapper.ValveBipedBone.L_FOREARM);
        int handIdx = rig.indexOf(rightHand ? ValveBipedMapper.ValveBipedBone.R_HAND : ValveBipedMapper.ValveBipedBone.L_HAND);

        if (upperArmIdx < 0) {
            upperArmIdx = findSideBoneIndex(bones, rightHand, "upperarm", "shoulder");
        }
        if (forearmIdx < 0) {
            forearmIdx = findSideBoneIndex(bones, rightHand, "forearm", "lowerarm");
        }
        if (handIdx < 0) {
            handIdx = findSideBoneIndex(bones, rightHand, "hand", "wrist");
        }

        // Priority 1: Explicit MDL $attachment (e.g. anim_attachment_RH / anim_attachment_LH)
        SourceAttachment attachment = findHandAttachment(model, rightHand);
        if (attachment != null) {
            Matrix4f raw = pose.getAttachmentMatrix(model, attachment.name());
            if (raw != null) {
                if (handIdx < 0) {
                    handIdx = attachment.boneIndex();
                }
                Vector3f pos = raw.getTranslation(new Vector3f());
                Vector3f handPos = (handIdx >= 0 && handIdx < worldBones.length && worldBones[handIdx] != null)
                        ? worldBones[handIdx].getTranslation(new Vector3f())
                        : new Vector3f(pos);
                Vector3f forearmPos = resolveForearmPosition(bones, worldBones, forearmIdx, handIdx, handPos);
                float forearmLen = safeForearmLength(forearmPos, handPos);

                Vector3f col0 = new Vector3f(raw.m00(), raw.m01(), raw.m02());
                Vector3f col2 = new Vector3f(raw.m20(), raw.m21(), raw.m22());
                if (col0.lengthSquared() < 1.0e-8f) {
                    col0.set(handPos).sub(forearmPos);
                }
                Quaternionf orientation = buildScaleFreeOrientation(col0, col2);

                return new ResolvedHandGrip(
                        pos,
                        orientation,
                        forearmPos,
                        handPos,
                        forearmLen,
                        upperArmIdx,
                        forearmIdx,
                        handIdx,
                        true,
                        attachment.name()
                );
            }
        }

        // Priority 2: Hand bone + child finger centroid fallback
        if (handIdx < 0 || handIdx >= worldBones.length || worldBones[handIdx] == null) {
            return null;
        }
        Vector3f handPos = worldBones[handIdx].getTranslation(new Vector3f());
        Vector3f forearmPos = resolveForearmPosition(bones, worldBones, forearmIdx, handIdx, handPos);
        float forearmLen = safeForearmLength(forearmPos, handPos);

        Vector3f childAvg = new Vector3f();
        int childCount = 0;
        for (int i = 0; i < bones.size() && i < worldBones.length; i++) {
            if (bones.get(i).parentIndex() == handIdx && worldBones[i] != null) {
                childAvg.add(worldBones[i].getTranslation(new Vector3f()));
                childCount++;
            }
        }

        Vector3f gripPos;
        Vector3f fwd = new Vector3f();
        if (childCount > 0) {
            childAvg.div(childCount);
            gripPos = new Vector3f(handPos).lerp(childAvg, 0.35f);
            fwd.set(childAvg).sub(handPos);
        } else {
            fwd.set(handPos).sub(forearmPos);
            if (fwd.lengthSquared() < 1.0e-6f) {
                fwd.set(0.0f, -1.0f, 0.0f);
            } else {
                fwd.normalize();
            }
            gripPos = new Vector3f(handPos).fma(forearmLen * 0.20f, fwd);
        }

        if (fwd.lengthSquared() < 1.0e-6f) {
            fwd.set(0.0f, -1.0f, 0.0f);
        } else {
            fwd.normalize();
        }
        Vector3f refUp = Math.abs(fwd.y) < 0.9f ? new Vector3f(0.0f, 1.0f, 0.0f) : new Vector3f(0.0f, 0.0f, -1.0f);
        Quaternionf orientation = buildScaleFreeOrientation(fwd, refUp);

        return new ResolvedHandGrip(
                gripPos,
                orientation,
                forearmPos,
                handPos,
                forearmLen,
                upperArmIdx,
                forearmIdx,
                handIdx,
                false,
                "bone:" + bones.get(handIdx).name()
        );
    }

    /**
     * Collects all bone indices belonging to the requested arm from upperarm down through all
     * descendant wrist, hand, finger, and sleeve bones.
     */
    public static BitSet collectArmBoneIndices(@Nullable LoadedSourceModel model, boolean rightHand) {
        BitSet bits = new BitSet();
        if (model == null || model.bones().isEmpty()) {
            return bits;
        }
        List<SourceBone> bones = model.bones();
        ValveBipedMapper.MappedSkeleton rig = ValveBipedMapper.mapSkeleton(bones);

        int armRoot = rig.indexOf(rightHand ? ValveBipedMapper.ValveBipedBone.R_UPPERARM : ValveBipedMapper.ValveBipedBone.L_UPPERARM);
        if (armRoot < 0) {
            armRoot = rig.indexOf(rightHand ? ValveBipedMapper.ValveBipedBone.R_FOREARM : ValveBipedMapper.ValveBipedBone.L_FOREARM);
        }
        if (armRoot < 0) {
            armRoot = rig.indexOf(rightHand ? ValveBipedMapper.ValveBipedBone.R_HAND : ValveBipedMapper.ValveBipedBone.L_HAND);
        }
        if (armRoot < 0) {
            armRoot = findSideBoneIndex(bones, rightHand, "upperarm", "arm");
        }
        if (armRoot < 0) {
            armRoot = findSideBoneIndex(bones, rightHand, "forearm", "lowerarm");
        }
        if (armRoot < 0) {
            armRoot = findSideBoneIndex(bones, rightHand, "hand", "wrist");
        }

        if (armRoot >= 0 && armRoot < bones.size()) {
            bits.set(armRoot);
            expandDescendants(bones, bits);
        }

        // Also include any disconnected side-specific forearm/hand/finger bones
        for (int i = 0; i < bones.size(); i++) {
            if (bits.get(i)) {
                continue;
            }
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if (matchesSide(lower, rightHand) && (lower.contains("forearm")
                    || lower.contains("lowerarm")
                    || lower.contains("hand")
                    || lower.contains("wrist")
                    || lower.contains("finger")
                    || lower.contains("thumb"))) {
                bits.set(i);
            }
        }
        expandDescendants(bones, bits);
        return bits;
    }

    /**
     * Collects descendant finger/thumb bone indices under the requested hand bone.
     */
    public static BitSet collectFingerBoneIndices(@Nullable LoadedSourceModel model, boolean rightHand) {
        BitSet fingers = new BitSet();
        if (model == null || model.bones().isEmpty()) {
            return fingers;
        }
        List<SourceBone> bones = model.bones();
        ValveBipedMapper.MappedSkeleton rig = ValveBipedMapper.mapSkeleton(bones);
        int handIdx = rig.indexOf(rightHand ? ValveBipedMapper.ValveBipedBone.R_HAND : ValveBipedMapper.ValveBipedBone.L_HAND);
        if (handIdx < 0) {
            handIdx = findSideBoneIndex(bones, rightHand, "hand", "wrist");
        }
        if (handIdx < 0 || handIdx >= bones.size()) {
            return fingers;
        }

        BitSet subtree = new BitSet();
        subtree.set(handIdx);
        expandDescendants(bones, subtree);
        subtree.clear(handIdx);

        // Exclude any weapon attachment bones if they happen to live under hand
        for (int i = subtree.nextSetBit(0); i >= 0; i = subtree.nextSetBit(i + 1)) {
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if (!lower.contains("weapon") && !lower.contains("attach")) {
                fingers.set(i);
            }
        }
        return fingers;
    }

    /**
     * Computes the roll-free, scale-normalized viewmodel matrix aligning a Source arm's grip
     * point and forearm orientation into Minecraft first-person item space.
     */
    public static Matrix4f computeFirstPersonArmMatrix(
            ResolvedHandGrip grip,
            boolean rightArm,
            boolean holdingItem,
            boolean isBlockItem
    ) {
        if (grip == null) {
            return new Matrix4f();
        }
        Vector3f modelFwd = new Vector3f(grip.handPosition()).sub(grip.forearmPosition());
        if (modelFwd.lengthSquared() < 1.0e-5f) {
            grip.orientation().transform(new Vector3f(0.0f, 0.0f, -1.0f), modelFwd);
        }
        if (modelFwd.lengthSquared() < 1.0e-5f) {
            modelFwd.set(0.0f, -1.0f, 0.0f);
        } else {
            modelFwd.normalize();
        }

        Vector3f modelRawUp = grip.orientation().transform(new Vector3f(0.0f, 1.0f, 0.0f));
        Vector3f modelUp = orthogonalize(modelRawUp, modelFwd);
        Vector3f modelRight = new Vector3f(modelFwd).cross(modelUp).normalize();
        Matrix3f modelFrame = new Matrix3f(modelRight, modelUp, new Vector3f(modelFwd).negate());

        float side = rightArm ? 1.0f : -1.0f;
        Vector3f targetGripPos;
        Vector3f targetFwd;
        Vector3f targetRawUp;
        if (holdingItem) {
            targetGripPos = computeHeldGripTargetOffset(rightArm, isBlockItem);
            targetFwd = new Vector3f(-side * 0.30f, 0.28f, -0.91f).normalize();
            targetRawUp = new Vector3f(-side * 0.18f, 0.94f, 0.28f).normalize();
        } else {
            targetGripPos = new Vector3f(0.0f, -0.52f, 0.0f);
            targetFwd = new Vector3f(0.0f, -1.0f, 0.0f);
            targetRawUp = new Vector3f(-side * 0.25f, 0.0f, -0.97f).normalize();
        }

        Vector3f targetUp = orthogonalize(targetRawUp, targetFwd);
        Vector3f targetRight = new Vector3f(targetFwd).cross(targetUp).normalize();
        Matrix3f targetFrame = new Matrix3f(targetRight, targetUp, new Vector3f(targetFwd).negate());

        Matrix3f alignRot = new Matrix3f(targetFrame).mul(new Matrix3f(modelFrame).transpose());
        float vmScale = clamp(0.32f / Math.max(grip.forearmLength(), 0.08f), 0.45f, 2.2f);

        return new Matrix4f()
                .translate(targetGripPos)
                .mul(new Matrix4f(alignRot))
                .scale(vmScale)
                .translate(-grip.position().x, -grip.position().y, -grip.position().z);
    }

    public static Vector3f computeHeldGripTargetOffset(boolean rightArm, boolean isBlockItem) {
        float side = rightArm ? 1.0f : -1.0f;
        return new Vector3f(
                side * 0.04f,
                isBlockItem ? -0.14f : -0.10f,
                isBlockItem ? 0.08f : 0.05f
        );
    }

    /**
     * Computes a scale-free third-person item matrix from {@code grip}, scaling the Minecraft item
     * cleanly by {@code modelScale} rather than inheriting Source's ~0.025 {@code recommendedScale}.
     */
    public static Matrix4f computeThirdPersonItemMatrix(ResolvedHandGrip grip, float modelScale) {
        if (grip == null) {
            return new Matrix4f();
        }
        float s = Float.isFinite(modelScale) ? Math.max(0.25f, Math.min(4.0f, modelScale)) : 1.0f;
        return new Matrix4f()
                .translate(grip.position())
                .rotate(grip.orientation())
                .scale(s);
    }

    private static @Nullable SourceAttachment findHandAttachment(LoadedSourceModel model, boolean rightHand) {
        String[] candidates = rightHand ? RIGHT_ATTACHMENT_CANDIDATES : LEFT_ATTACHMENT_CANDIDATES;
        for (String name : candidates) {
            SourceAttachment exact = model.findAttachment(name);
            if (exact != null) {
                return exact;
            }
        }
        for (SourceAttachment att : model.attachments()) {
            String lower = att.name().toLowerCase(Locale.ROOT);
            for (String candidate : candidates) {
                if (lower.contains(candidate.toLowerCase(Locale.ROOT))) {
                    return att;
                }
            }
        }
        return null;
    }

    private static Vector3f resolveForearmPosition(
            List<SourceBone> bones,
            Matrix4f[] worldBones,
            int forearmIdx,
            int handIdx,
            Vector3f handPos
    ) {
        if (forearmIdx >= 0 && forearmIdx < worldBones.length && worldBones[forearmIdx] != null) {
            return worldBones[forearmIdx].getTranslation(new Vector3f());
        }
        if (handIdx >= 0 && handIdx < bones.size()) {
            int parent = bones.get(handIdx).parentIndex();
            if (parent >= 0 && parent < worldBones.length && worldBones[parent] != null) {
                return worldBones[parent].getTranslation(new Vector3f());
            }
        }
        return new Vector3f(handPos).add(0.0f, 0.25f, 0.0f);
    }

    private static float safeForearmLength(Vector3f forearmPos, Vector3f handPos) {
        float dist = forearmPos.distance(handPos);
        if (!Float.isFinite(dist) || dist < 1.0e-3f) {
            return 0.25f;
        }
        return dist;
    }

    private static Quaternionf buildScaleFreeOrientation(Vector3f rawFwd, Vector3f rawUp) {
        Vector3f fwd = new Vector3f(rawFwd);
        if (!Float.isFinite(fwd.x) || !Float.isFinite(fwd.y) || !Float.isFinite(fwd.z)
                || fwd.lengthSquared() < 1.0e-8f) {
            fwd.set(0.0f, 0.0f, -1.0f);
        } else {
            fwd.normalize();
        }
        Vector3f right = new Vector3f(fwd).cross(rawUp);
        if (!Float.isFinite(right.x) || right.lengthSquared() < 1.0e-8f) {
            Vector3f altRef = Math.abs(fwd.y) < 0.9f ? new Vector3f(0.0f, 1.0f, 0.0f) : new Vector3f(1.0f, 0.0f, 0.0f);
            right.set(fwd).cross(altRef);
        }
        right.normalize();
        Vector3f up = new Vector3f(right).cross(fwd).normalize();
        Matrix3f rotMat = new Matrix3f(right, up, new Vector3f(fwd).negate());
        return new Quaternionf().setFromNormalized(rotMat).normalize();
    }

    private static Vector3f orthogonalize(Vector3f vec, Vector3f unitAxis) {
        Vector3f out = new Vector3f(vec).fma(-vec.dot(unitAxis), unitAxis);
        if (!Float.isFinite(out.x) || !Float.isFinite(out.y) || !Float.isFinite(out.z)
                || out.lengthSquared() < 1.0e-6f) {
            Vector3f alt = Math.abs(unitAxis.y) < 0.9f
                    ? new Vector3f(0.0f, 1.0f, 0.0f)
                    : new Vector3f(1.0f, 0.0f, 0.0f);
            out.set(alt).fma(-alt.dot(unitAxis), unitAxis);
        }
        return out.normalize();
    }

    private static void expandDescendants(List<SourceBone> bones, BitSet set) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < bones.size(); i++) {
                if (set.get(i)) {
                    continue;
                }
                int parent = bones.get(i).parentIndex();
                if (parent >= 0 && parent < bones.size() && set.get(parent)) {
                    set.set(i);
                    changed = true;
                }
            }
        }
    }

    private static int findSideBoneIndex(
            List<SourceBone> bones,
            boolean rightHand,
            String primaryKeyword,
            String altKeyword
    ) {
        for (int i = 0; i < bones.size(); i++) {
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if (matchesSide(lower, rightHand) && lower.contains(primaryKeyword)) {
                return i;
            }
        }
        for (int i = 0; i < bones.size(); i++) {
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if (matchesSide(lower, rightHand) && lower.contains(altKeyword)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matchesSide(String lowerName, boolean rightHand) {
        String sideToken = rightHand ? "_r_" : "_l_";
        String altSuffix = rightHand ? "_r" : "_l";
        String dotSide = rightHand ? ".r" : ".l";
        String mixamoPrefix = rightHand ? "right" : "left";
        return lowerName.contains(sideToken)
                || lowerName.endsWith(altSuffix)
                || lowerName.endsWith(dotSide)
                || lowerName.contains(mixamoPrefix)
                || lowerName.startsWith(rightHand ? "r_" : "l_");
    }

    private static float clamp(float val, float min, float max) {
        if (!Float.isFinite(val)) {
            return min;
        }
        return Math.max(min, Math.min(max, val));
    }
}
