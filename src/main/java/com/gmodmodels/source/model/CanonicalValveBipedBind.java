package com.gmodmodels.source.model;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Canonical HL2/GMod male ValveBiped bind-pose transforms used to repair animation-only {@code .mdl}
 * packs compiled with degenerate zeroed/identity {@code mstudiobone_t} headers (such as wOS
 * DynaBase packs compiled without a reference mesh).
 *
 * <p>100% dedicated-server safe (pure Java + JOML, zero client/Minecraft dependencies).
 */
public final class CanonicalValveBipedBind {

    private static final float ZERO_POS_EPS_SQ = 0.25f; // < 0.5 Source units
    private static final float IDENTITY_QUAT_MIN_ABS_W = 0.995f;
    private static final int MIN_MATCHED_CANONICAL_BONES = 8;

    private record CanonicalTransform(Vector3f pos, Quaternionf quat) {
        private CanonicalTransform {
            pos = new Vector3f(pos);
            quat = normalizeOrIdentity(quat);
        }
    }

    private static final Map<String, CanonicalTransform> CANONICAL_BY_NAME = buildCanonicalMap();

    private CanonicalValveBipedBind() {
    }

    private static Map<String, CanonicalTransform> buildCanonicalMap() {
        Map<String, CanonicalTransform> m = new HashMap<>(96);

        // Torso & head
        put(m, "valvebiped.bip01_pelvis", -0.000005f, -0.533615f, 38.566917f, 0.707107f, 0.000000f, 0.000000f, 0.707107f);
        put(m, "valvebiped.bip01_spine", 0.000005f, 3.345127f, -2.981901f, 0.477968f, 0.521101f, 0.477968f, 0.521101f);
        put(m, "valvebiped.bip01_spine1", 4.018318f, 0.000000f, 0.000000f, 0.000000f, 0.000000f, -0.014620f, 0.999893f);
        put(m, "valvebiped.bip01_spine2", 3.518551f, 0.000000f, 0.000000f, 0.000000f, 0.000000f, 0.050147f, 0.998742f);
        put(m, "valvebiped.bip01_spine4", 8.942642f, 0.000000f, 0.000000f, 0.000000f, 0.000000f, 0.096896f, 0.995295f);
        put(m, "valvebiped.bip01_neck1", 3.307270f, -0.000003f, 0.000000f, 0.980019f, 0.198904f, 0.000000f, 0.000001f);
        put(m, "valvebiped.bip01_head1", 3.593719f, 0.000004f, 0.000000f, 0.000000f, 0.000000f, 0.201896f, 0.979407f);
        put(m, "valvebiped.forward", 1.999992f, -3.000003f, 0.000000f, -0.557208f, 0.435338f, -0.435338f, 0.557208f);

        // Right arm & attachment
        put(m, "valvebiped.bip01_r_clavicle", 2.033352f, 1.000772f, -1.937610f, -0.459704f, -0.549862f, 0.578901f, -0.388841f);
        put(m, "valvebiped.bip01_r_upperarm", 6.028142f, 0.000000f, 0.000000f, 0.698925f, -0.214051f, -0.194551f, 0.654092f);
        put(m, "valvebiped.bip01_r_forearm", 11.692543f, 0.000000f, 0.000008f, 0.000000f, 0.000000f, -0.030181f, 0.999544f);
        put(m, "valvebiped.bip01_r_hand", 11.481701f, 0.000000f, 0.000000f, -0.704694f, 0.022218f, 0.053200f, 0.707165f);
        put(m, "valvebiped.anim_attachment_rh", 2.676088f, -1.712444f, 0.000000f, -0.500000f, 0.500000f, -0.500000f, 0.500000f);

        // Left arm & attachment
        put(m, "valvebiped.bip01_l_clavicle", 2.033344f, 1.000768f, 1.937660f, 0.473368f, 0.528721f, 0.598273f, -0.372084f);
        put(m, "valvebiped.bip01_l_upperarm", 6.028146f, 0.000000f, 0.000000f, -0.674987f, 0.220898f, -0.186740f, 0.678767f);
        put(m, "valvebiped.bip01_l_forearm", 11.692551f, 0.000000f, 0.000008f, 0.000000f, 0.000000f, -0.030181f, 0.999544f);
        put(m, "valvebiped.bip01_l_hand", 11.481674f, 0.000000f, -0.000023f, 0.707603f, -0.022002f, 0.053294f, 0.704254f);
        put(m, "valvebiped.anim_attachment_lh", 2.676090f, -1.712452f, 0.000000f, 0.500000f, 0.500000f, 0.500000f, 0.500000f);

        // Right leg
        put(m, "valvebiped.bip01_r_thigh", -3.890452f, 0.000004f, 0.000007f, -0.485531f, 0.514062f, -0.488210f, 0.511518f);
        put(m, "valvebiped.bip01_r_calf", 17.848158f, 0.000000f, 0.000000f, 0.000000f, 0.000000f, 0.017093f, 0.999854f);
        put(m, "valvebiped.bip01_r_foot", 16.525246f, 0.000000f, 0.000000f, 0.027002f, 0.007674f, -0.510680f, 0.859312f);
        put(m, "valvebiped.bip01_r_toe0", 6.879452f, 0.000000f, 0.000000f, -0.039357f, 0.010299f, -0.287866f, 0.956806f);

        // Left leg
        put(m, "valvebiped.bip01_l_thigh", 3.890452f, -0.000004f, -0.000003f, -0.488211f, 0.511517f, -0.485533f, 0.514060f);
        put(m, "valvebiped.bip01_l_calf", 17.848154f, 0.000000f, 0.000000f, 0.000000f, 0.000000f, 0.017099f, 0.999854f);
        put(m, "valvebiped.bip01_l_foot", 16.525238f, 0.000000f, 0.000000f, -0.022407f, -0.010406f, -0.510634f, 0.859443f);
        put(m, "valvebiped.bip01_l_toe0", 6.879447f, 0.000000f, 0.000000f, -0.003920f, -0.000361f, -0.288050f, 0.957607f);

        // Left fingers (15 bones)
        put(m, "valvebiped.bip01_l_finger4", 3.859711f, -0.142406f, -1.191975f, -0.182619f, 0.167582f, -0.396200f, 0.884077f);
        put(m, "valvebiped.bip01_l_finger41", 1.312561f, 0.000006f, 0.000000f, 0.001054f, 0.004716f, -0.218090f, 0.975917f);
        put(m, "valvebiped.bip01_l_finger42", 0.729359f, 0.000006f, -0.000001f, 0.000303f, 0.002467f, -0.121846f, 0.992546f);
        put(m, "valvebiped.bip01_l_finger3", 3.942326f, 0.046768f, -0.431443f, -0.056697f, 0.064096f, -0.390260f, 0.916719f);
        put(m, "valvebiped.bip01_l_finger31", 1.539097f, 0.000002f, 0.000000f, 0.000276f, 0.002213f, -0.123581f, 0.992332f);
        put(m, "valvebiped.bip01_l_finger32", 1.196323f, -0.000006f, -0.000001f, 0.000787f, 0.003595f, -0.213738f, 0.976884f);
        put(m, "valvebiped.bip01_l_finger2", 3.883694f, -0.046780f, 0.431443f, 0.044253f, -0.002002f, -0.289883f, 0.956036f);
        put(m, "valvebiped.bip01_l_finger21", 1.719572f, 0.000004f, 0.000000f, 0.000503f, 0.002712f, -0.182214f, 0.983255f);
        put(m, "valvebiped.bip01_l_finger22", 1.209171f, -0.000002f, 0.000000f, 0.000167f, 0.001533f, -0.107988f, 0.994151f);
        put(m, "valvebiped.bip01_l_finger1", 3.859865f, -0.137959f, 1.332468f, 0.164538f, -0.066609f, -0.254928f, 0.950527f);
        put(m, "valvebiped.bip01_l_finger11", 1.719431f, 0.000008f, 0.000000f, 0.000368f, 0.002004f, -0.180509f, 0.983571f);
        put(m, "valvebiped.bip01_l_finger12", 1.099667f, 0.000002f, 0.000002f, 0.000158f, 0.001288f, -0.121861f, 0.992546f);
        put(m, "valvebiped.bip01_l_finger0", 0.806053f, -0.348934f, 1.321259f, -0.599404f, -0.047587f, -0.473060f, 0.643944f);
        put(m, "valvebiped.bip01_l_finger01", 1.789783f, -0.000003f, 0.000006f, -0.000421f, 0.003669f, 0.114012f, 0.993473f);
        put(m, "valvebiped.bip01_l_finger02", 1.207005f, -0.000001f, 0.000000f, -0.001017f, 0.005541f, 0.180433f, 0.983571f);

        // Right fingers (15 bones)
        put(m, "valvebiped.bip01_r_finger4", 3.859671f, -0.132576f, 1.193108f, 0.181325f, -0.170265f, -0.395051f, 0.884345f);
        put(m, "valvebiped.bip01_r_finger41", 1.312565f, 0.000002f, -0.000001f, -0.001301f, -0.005822f, -0.218066f, 0.975916f);
        put(m, "valvebiped.bip01_r_finger42", 0.729366f, 0.000010f, 0.000001f, -0.000374f, -0.003044f, -0.121831f, 0.992546f);
        put(m, "valvebiped.bip01_r_finger3", 3.942295f, 0.050327f, 0.431043f, 0.055523f, -0.066813f, -0.389800f, 0.916793f);
        put(m, "valvebiped.bip01_r_finger31", 1.539093f, 0.000000f, 0.000000f, -0.000362f, -0.002905f, -0.123568f, 0.992332f);
        put(m, "valvebiped.bip01_r_finger32", 1.196323f, 0.000000f, 0.000000f, -0.001033f, -0.004720f, -0.213716f, 0.976884f);
        put(m, "valvebiped.bip01_r_finger2", 3.883657f, -0.050335f, -0.431043f, -0.044915f, -0.000188f, -0.289887f, 0.956006f);
        put(m, "valvebiped.bip01_r_finger21", 1.719572f, -0.000004f, 0.000000f, -0.000726f, -0.003920f, -0.182193f, 0.983255f);
        put(m, "valvebiped.bip01_r_finger22", 1.209183f, -0.000004f, 0.000000f, -0.000241f, -0.002217f, -0.107977f, 0.994151f);
        put(m, "valvebiped.bip01_r_finger1", 3.859829f, -0.148937f, -1.331282f, -0.165063f, 0.064645f, -0.255430f, 0.950437f);
        put(m, "valvebiped.bip01_r_finger11", 1.719425f, 0.000000f, -0.000001f, -0.000597f, -0.003252f, -0.180489f, 0.983571f);
        put(m, "valvebiped.bip01_r_finger12", 1.099663f, -0.000002f, 0.000001f, -0.000257f, -0.002090f, -0.121852f, 0.992546f);
        put(m, "valvebiped.bip01_r_finger0", 0.806017f, -0.359840f, -1.318334f, 0.598286f, 0.044506f, -0.473358f, 0.644985f);
        put(m, "valvebiped.bip01_r_finger01", 1.789783f, 0.000003f, -0.000004f, 0.000359f, -0.003130f, 0.114028f, 0.993473f);
        put(m, "valvebiped.bip01_r_finger02", 1.206997f, 0.000000f, 0.000004f, 0.000868f, -0.004730f, 0.180456f, 0.983571f);

        // Common ValveBiped aliases
        m.put("valvebiped.bip01_neck", m.get("valvebiped.bip01_neck1"));
        m.put("valvebiped.bip01_head", m.get("valvebiped.bip01_head1"));
        m.put("valvebiped.bip01_l_toe", m.get("valvebiped.bip01_l_toe0"));
        m.put("valvebiped.bip01_r_toe", m.get("valvebiped.bip01_r_toe0"));
        m.put("valvebiped.bip01_spine3", m.get("valvebiped.bip01_spine2"));

        return Map.copyOf(m);
    }

    private static void put(
            Map<String, CanonicalTransform> map,
            String name,
            float px, float py, float pz,
            float qx, float qy, float qz, float qw
    ) {
        map.put(name, new CanonicalTransform(new Vector3f(px, py, pz), new Quaternionf(qx, qy, qz, qw)));
    }

    private static @Nullable CanonicalTransform lookup(@Nullable String boneName) {
        if (boneName == null || boneName.isBlank()) {
            return null;
        }
        String norm = boneName.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        CanonicalTransform hit = CANONICAL_BY_NAME.get(norm);
        if (hit != null) {
            return hit;
        }
        if (!norm.startsWith("valvebiped.")) {
            hit = CANONICAL_BY_NAME.get("valvebiped." + norm);
            if (hit != null) {
                return hit;
            }
        }
        int dotIdx = norm.lastIndexOf('.');
        if (dotIdx >= 0 && dotIdx + 1 < norm.length()) {
            return CANONICAL_BY_NAME.get("valvebiped." + norm.substring(dotIdx + 1));
        }
        return null;
    }

    /**
     * Returns {@code true} when {@code bones} represents a ValveBiped skeleton whose bind headers
     * are completely zeroed/identity (all {@code restPos} near zero and all {@code restQuat} near identity).
     */
    public static boolean isDegenerateZeroBindPose(@Nullable List<SourceBone> bones) {
        if (bones == null || bones.isEmpty()) {
            return false;
        }
        boolean hasPelvis = false;
        boolean hasArm = false;
        boolean hasLeg = false;
        int matchedCanonicalCount = 0;

        for (SourceBone bone : bones) {
            Vector3f pos = bone.restPos();
            if (!Float.isFinite(pos.x) || !Float.isFinite(pos.y) || !Float.isFinite(pos.z)
                    || pos.lengthSquared() >= ZERO_POS_EPS_SQ) {
                return false;
            }
            Quaternionf q = normalizeOrIdentity(bone.restQuat());
            if (Math.abs(q.w) <= IDENTITY_QUAT_MIN_ABS_W) {
                return false;
            }

            if (lookup(bone.name()) != null) {
                matchedCanonicalCount++;
                String lower = bone.name().trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
                if (lower.endsWith("bip01_pelvis")) {
                    hasPelvis = true;
                } else if (lower.endsWith("bip01_l_upperarm") || lower.endsWith("bip01_r_upperarm")) {
                    hasArm = true;
                } else if (lower.endsWith("bip01_l_thigh") || lower.endsWith("bip01_r_thigh")) {
                    hasLeg = true;
                }
            }
        }
        return hasPelvis && hasArm && hasLeg && matchedCanonicalCount >= MIN_MATCHED_CANONICAL_BONES;
    }

    /**
     * Repairs a degenerate zeroed ValveBiped bone list by restoring canonical HL2/GMod bind-pose
     * transforms and recomputing consistent inverse-bind matrices ({@code poseToBone}).
     * Returns the original list unchanged when the skeleton is not degenerate.
     */
    public static List<SourceBone> repairBonesIfDegenerate(@Nullable List<SourceBone> bones) {
        if (bones == null || bones.isEmpty() || !isDegenerateZeroBindPose(bones)) {
            return bones != null ? bones : List.of();
        }

        int count = bones.size();
        Vector3f[] repairedPos = new Vector3f[count];
        Quaternionf[] repairedQuat = new Quaternionf[count];
        for (int i = 0; i < count; i++) {
            SourceBone b = bones.get(i);
            CanonicalTransform canon = lookup(b.name());
            if (canon != null) {
                repairedPos[i] = new Vector3f(canon.pos());
                repairedQuat[i] = new Quaternionf(canon.quat());
            } else {
                repairedPos[i] = new Vector3f(b.restPos());
                repairedQuat[i] = normalizeOrIdentity(b.restQuat());
            }
        }

        Matrix4f[] worldBind = new Matrix4f[count];
        byte[] state = new byte[count];
        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveWorldBind(i, bones, repairedPos, repairedQuat, worldBind, state);
            }
        }

        List<SourceBone> repaired = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            SourceBone b = bones.get(i);
            Matrix4f world = worldBind[i];
            Matrix4f poseToBone = Math.abs(world.determinant()) > 1.0e-8f
                    ? new Matrix4f(world).invert()
                    : new Matrix4f();
            repaired.add(new SourceBone(
                    b.index(),
                    b.name(),
                    b.parentIndex(),
                    repairedPos[i],
                    repairedQuat[i],
                    poseToBone,
                    b.flags(),
                    b.jiggleParams()
            ));
        }
        return List.copyOf(repaired);
    }

    /**
     * Repairs a meshless or rigged {@link LoadedSourceModel} if its skeleton has a degenerate zeroed
     * ValveBiped bind pose. Returns the original instance immediately (zero allocation) otherwise.
     */
    public static @Nullable LoadedSourceModel repairRigIfDegenerate(@Nullable LoadedSourceModel rig) {
        if (rig == null || !isDegenerateZeroBindPose(rig.bones())) {
            return rig;
        }
        List<SourceBone> repairedBones = repairBonesIfDegenerate(rig.bones());
        float curScale = rig.recommendedScale();
        float repairedScale = (!Float.isFinite(curScale) || curScale <= 0.0f || Math.abs(curScale - 1.0f) < 1.0e-4f)
                ? 0.0254f
                : curScale;
        return new LoadedSourceModel(
                rig.modelId(),
                rig.displayName(),
                repairedBones,
                rig.bodyParts(),
                rig.materials(),
                rig.skinFamilies(),
                rig.attachments(),
                rig.sequences(),
                rig.flexNames(),
                repairedScale,
                0.0f,
                rig.eyePosition(),
                rig.hullMin(),
                rig.hullMax()
        );
    }

    private static void resolveWorldBind(
            int idx,
            List<SourceBone> bones,
            Vector3f[] pos,
            Quaternionf[] quat,
            Matrix4f[] worldBind,
            byte[] state
    ) {
        state[idx] = 1;
        Matrix4f local = new Matrix4f().translationRotate(pos[idx], quat[idx]);
        int parent = bones.get(idx).parentIndex();
        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveWorldBind(parent, bones, pos, quat, worldBind, state);
            }
            worldBind[idx] = new Matrix4f(worldBind[parent]).mul(local);
        } else {
            worldBind[idx] = local;
        }
        state[idx] = 2;
    }

    private static Quaternionf normalizeOrIdentity(@Nullable Quaternionf q) {
        if (q == null || !Float.isFinite(q.x) || !Float.isFinite(q.y)
                || !Float.isFinite(q.z) || !Float.isFinite(q.w)
                || q.lengthSquared() < 1.0e-10f) {
            return new Quaternionf();
        }
        return new Quaternionf(q).normalize();
    }
}
