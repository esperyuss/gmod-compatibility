package com.gmodmodels.animation;

import com.gmodmodels.source.model.SourceBone;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Case-insensitive resolver mapping Source/GMod/Mixamo bone names to canonical ValveBiped slots.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class ValveBipedMapper {

    /**
     * Canonical ValveBiped skeletal bone slots used by procedural animation.
     */
    public enum ValveBipedBone {
        PELVIS,
        SPINE,
        SPINE1,
        SPINE2,
        SPINE4,
        NECK,
        HEAD,
        L_CLAVICLE,
        L_UPPERARM,
        L_FOREARM,
        L_HAND,
        R_CLAVICLE,
        R_UPPERARM,
        R_FOREARM,
        R_HAND,
        L_THIGH,
        L_CALF,
        L_FOOT,
        L_TOE,
        R_THIGH,
        R_CALF,
        R_FOOT,
        R_TOE
    }

    /**
     * Resolved bone index table for a {@link com.gmodmodels.source.model.LoadedSourceModel}.
     */
    public static final class MappedSkeleton {
        private final EnumMap<ValveBipedBone, Integer> slotToBoneIndex;

        private MappedSkeleton(EnumMap<ValveBipedBone, Integer> slotToBoneIndex) {
            this.slotToBoneIndex = slotToBoneIndex;
        }

        public int indexOf(ValveBipedBone slot) {
            Integer idx = slotToBoneIndex.get(slot);
            return idx != null ? idx : -1;
        }

        public boolean has(ValveBipedBone slot) {
            return slotToBoneIndex.containsKey(slot);
        }

        public int mappedCount() {
            return slotToBoneIndex.size();
        }
    }

    private static final Map<String, ValveBipedBone> PRIMARY_ALIASES = new HashMap<>();
    private static final Map<String, ValveBipedBone> FALLBACK_ALIASES = new HashMap<>();

    static {
        // Primary ValveBiped.Bip01_* names (lowercase)
        registerPrimary("valvebiped.bip01_pelvis", ValveBipedBone.PELVIS);
        registerPrimary("valvebiped.bip01_spine", ValveBipedBone.SPINE);
        registerPrimary("valvebiped.bip01_spine1", ValveBipedBone.SPINE1);
        registerPrimary("valvebiped.bip01_spine2", ValveBipedBone.SPINE2);
        registerPrimary("valvebiped.bip01_spine3", ValveBipedBone.SPINE2);
        registerPrimary("valvebiped.bip01_spine4", ValveBipedBone.SPINE4);
        registerPrimary("valvebiped.bip01_neck1", ValveBipedBone.NECK);
        registerPrimary("valvebiped.bip01_neck", ValveBipedBone.NECK);
        registerPrimary("valvebiped.bip01_head1", ValveBipedBone.HEAD);
        registerPrimary("valvebiped.bip01_head", ValveBipedBone.HEAD);

        registerPrimary("valvebiped.bip01_l_clavicle", ValveBipedBone.L_CLAVICLE);
        registerPrimary("valvebiped.bip01_l_upperarm", ValveBipedBone.L_UPPERARM);
        registerPrimary("valvebiped.bip01_l_forearm", ValveBipedBone.L_FOREARM);
        registerPrimary("valvebiped.bip01_l_hand", ValveBipedBone.L_HAND);

        registerPrimary("valvebiped.bip01_r_clavicle", ValveBipedBone.R_CLAVICLE);
        registerPrimary("valvebiped.bip01_r_upperarm", ValveBipedBone.R_UPPERARM);
        registerPrimary("valvebiped.bip01_r_forearm", ValveBipedBone.R_FOREARM);
        registerPrimary("valvebiped.bip01_r_hand", ValveBipedBone.R_HAND);

        registerPrimary("valvebiped.bip01_l_thigh", ValveBipedBone.L_THIGH);
        registerPrimary("valvebiped.bip01_l_calf", ValveBipedBone.L_CALF);
        registerPrimary("valvebiped.bip01_l_foot", ValveBipedBone.L_FOOT);
        registerPrimary("valvebiped.bip01_l_toe0", ValveBipedBone.L_TOE);
        registerPrimary("valvebiped.bip01_l_toe", ValveBipedBone.L_TOE);

        registerPrimary("valvebiped.bip01_r_thigh", ValveBipedBone.R_THIGH);
        registerPrimary("valvebiped.bip01_r_calf", ValveBipedBone.R_CALF);
        registerPrimary("valvebiped.bip01_r_foot", ValveBipedBone.R_FOOT);
        registerPrimary("valvebiped.bip01_r_toe0", ValveBipedBone.R_TOE);
        registerPrimary("valvebiped.bip01_r_toe", ValveBipedBone.R_TOE);

        // Common Bip01_* without ValveBiped. prefix
        registerFallback("bip01_pelvis", ValveBipedBone.PELVIS);
        registerFallback("bip01_spine", ValveBipedBone.SPINE);
        registerFallback("bip01_spine1", ValveBipedBone.SPINE1);
        registerFallback("bip01_spine2", ValveBipedBone.SPINE2);
        registerFallback("bip01_spine3", ValveBipedBone.SPINE2);
        registerFallback("bip01_spine4", ValveBipedBone.SPINE4);
        registerFallback("bip01_neck1", ValveBipedBone.NECK);
        registerFallback("bip01_neck", ValveBipedBone.NECK);
        registerFallback("bip01_head1", ValveBipedBone.HEAD);
        registerFallback("bip01_head", ValveBipedBone.HEAD);
        registerFallback("bip01_l_clavicle", ValveBipedBone.L_CLAVICLE);
        registerFallback("bip01_l_upperarm", ValveBipedBone.L_UPPERARM);
        registerFallback("bip01_l_forearm", ValveBipedBone.L_FOREARM);
        registerFallback("bip01_l_hand", ValveBipedBone.L_HAND);
        registerFallback("bip01_r_clavicle", ValveBipedBone.R_CLAVICLE);
        registerFallback("bip01_r_upperarm", ValveBipedBone.R_UPPERARM);
        registerFallback("bip01_r_forearm", ValveBipedBone.R_FOREARM);
        registerFallback("bip01_r_hand", ValveBipedBone.R_HAND);
        registerFallback("bip01_l_thigh", ValveBipedBone.L_THIGH);
        registerFallback("bip01_l_calf", ValveBipedBone.L_CALF);
        registerFallback("bip01_l_foot", ValveBipedBone.L_FOOT);
        registerFallback("bip01_l_toe0", ValveBipedBone.L_TOE);
        registerFallback("bip01_l_toe", ValveBipedBone.L_TOE);
        registerFallback("bip01_r_thigh", ValveBipedBone.R_THIGH);
        registerFallback("bip01_r_calf", ValveBipedBone.R_CALF);
        registerFallback("bip01_r_foot", ValveBipedBone.R_FOOT);
        registerFallback("bip01_r_toe0", ValveBipedBone.R_TOE);
        registerFallback("bip01_r_toe", ValveBipedBone.R_TOE);

        // TF2 / SFM / GMod bip_* conventions
        registerFallback("bip_pelvis", ValveBipedBone.PELVIS);
        registerFallback("bip_spine_0", ValveBipedBone.SPINE);
        registerFallback("bip_spine", ValveBipedBone.SPINE);
        registerFallback("bip_spine_1", ValveBipedBone.SPINE1);
        registerFallback("bip_spine_2", ValveBipedBone.SPINE2);
        registerFallback("bip_spine_3", ValveBipedBone.SPINE4);
        registerFallback("bip_neck", ValveBipedBone.NECK);
        registerFallback("bip_head", ValveBipedBone.HEAD);

        registerFallback("bip_collar_l", ValveBipedBone.L_CLAVICLE);
        registerFallback("bip_clavicle_l", ValveBipedBone.L_CLAVICLE);
        registerFallback("bip_l_clavicle", ValveBipedBone.L_CLAVICLE);
        registerFallback("bip_upperarm_l", ValveBipedBone.L_UPPERARM);
        registerFallback("bip_l_upperarm", ValveBipedBone.L_UPPERARM);
        registerFallback("bip_lowerarm_l", ValveBipedBone.L_FOREARM);
        registerFallback("bip_forearm_l", ValveBipedBone.L_FOREARM);
        registerFallback("bip_l_forearm", ValveBipedBone.L_FOREARM);
        registerFallback("bip_hand_l", ValveBipedBone.L_HAND);
        registerFallback("bip_l_hand", ValveBipedBone.L_HAND);

        registerFallback("bip_collar_r", ValveBipedBone.R_CLAVICLE);
        registerFallback("bip_clavicle_r", ValveBipedBone.R_CLAVICLE);
        registerFallback("bip_r_clavicle", ValveBipedBone.R_CLAVICLE);
        registerFallback("bip_upperarm_r", ValveBipedBone.R_UPPERARM);
        registerFallback("bip_r_upperarm", ValveBipedBone.R_UPPERARM);
        registerFallback("bip_lowerarm_r", ValveBipedBone.R_FOREARM);
        registerFallback("bip_forearm_r", ValveBipedBone.R_FOREARM);
        registerFallback("bip_r_forearm", ValveBipedBone.R_FOREARM);
        registerFallback("bip_hand_r", ValveBipedBone.R_HAND);
        registerFallback("bip_r_hand", ValveBipedBone.R_HAND);

        // UE4 Mannequin / Blender / generic humanoid conventions
        registerFallback("pelvis", ValveBipedBone.PELVIS);
        registerFallback("hips", ValveBipedBone.PELVIS);
        registerFallback("spine", ValveBipedBone.SPINE);
        registerFallback("spine_01", ValveBipedBone.SPINE);
        registerFallback("spine_02", ValveBipedBone.SPINE1);
        registerFallback("spine_03", ValveBipedBone.SPINE2);
        registerFallback("neck", ValveBipedBone.NECK);
        registerFallback("neck_01", ValveBipedBone.NECK);
        registerFallback("head", ValveBipedBone.HEAD);
        registerFallback("clavicle_l", ValveBipedBone.L_CLAVICLE);
        registerFallback("l_clavicle", ValveBipedBone.L_CLAVICLE);
        registerFallback("upperarm_l", ValveBipedBone.L_UPPERARM);
        registerFallback("l_upperarm", ValveBipedBone.L_UPPERARM);
        registerFallback("lowerarm_l", ValveBipedBone.L_FOREARM);
        registerFallback("forearm_l", ValveBipedBone.L_FOREARM);
        registerFallback("l_forearm", ValveBipedBone.L_FOREARM);
        registerFallback("hand_l", ValveBipedBone.L_HAND);
        registerFallback("l_hand", ValveBipedBone.L_HAND);
        registerFallback("clavicle_r", ValveBipedBone.R_CLAVICLE);
        registerFallback("r_clavicle", ValveBipedBone.R_CLAVICLE);
        registerFallback("upperarm_r", ValveBipedBone.R_UPPERARM);
        registerFallback("r_upperarm", ValveBipedBone.R_UPPERARM);
        registerFallback("lowerarm_r", ValveBipedBone.R_FOREARM);
        registerFallback("forearm_r", ValveBipedBone.R_FOREARM);
        registerFallback("r_forearm", ValveBipedBone.R_FOREARM);
        registerFallback("hand_r", ValveBipedBone.R_HAND);
        registerFallback("r_hand", ValveBipedBone.R_HAND);
        registerFallback("thigh_l", ValveBipedBone.L_THIGH);
        registerFallback("l_thigh", ValveBipedBone.L_THIGH);
        registerFallback("calf_l", ValveBipedBone.L_CALF);
        registerFallback("l_calf", ValveBipedBone.L_CALF);
        registerFallback("shin_l", ValveBipedBone.L_CALF);
        registerFallback("foot_l", ValveBipedBone.L_FOOT);
        registerFallback("l_foot", ValveBipedBone.L_FOOT);
        registerFallback("toe_l", ValveBipedBone.L_TOE);
        registerFallback("l_toe", ValveBipedBone.L_TOE);
        registerFallback("thigh_r", ValveBipedBone.R_THIGH);
        registerFallback("r_thigh", ValveBipedBone.R_THIGH);
        registerFallback("calf_r", ValveBipedBone.R_CALF);
        registerFallback("r_calf", ValveBipedBone.R_CALF);
        registerFallback("shin_r", ValveBipedBone.R_CALF);
        registerFallback("foot_r", ValveBipedBone.R_FOOT);
        registerFallback("r_foot", ValveBipedBone.R_FOOT);
        registerFallback("toe_r", ValveBipedBone.R_TOE);
        registerFallback("r_toe", ValveBipedBone.R_TOE);

        registerFallback("bip_hip_l", ValveBipedBone.L_THIGH);
        registerFallback("bip_thigh_l", ValveBipedBone.L_THIGH);
        registerFallback("bip_l_thigh", ValveBipedBone.L_THIGH);
        registerFallback("bip_knee_l", ValveBipedBone.L_CALF);
        registerFallback("bip_calf_l", ValveBipedBone.L_CALF);
        registerFallback("bip_l_calf", ValveBipedBone.L_CALF);
        registerFallback("bip_foot_l", ValveBipedBone.L_FOOT);
        registerFallback("bip_l_foot", ValveBipedBone.L_FOOT);
        registerFallback("bip_toe_l", ValveBipedBone.L_TOE);
        registerFallback("bip_l_toe", ValveBipedBone.L_TOE);

        registerFallback("bip_hip_r", ValveBipedBone.R_THIGH);
        registerFallback("bip_thigh_r", ValveBipedBone.R_THIGH);
        registerFallback("bip_r_thigh", ValveBipedBone.R_THIGH);
        registerFallback("bip_knee_r", ValveBipedBone.R_CALF);
        registerFallback("bip_calf_r", ValveBipedBone.R_CALF);
        registerFallback("bip_r_calf", ValveBipedBone.R_CALF);
        registerFallback("bip_foot_r", ValveBipedBone.R_FOOT);
        registerFallback("bip_r_foot", ValveBipedBone.R_FOOT);
        registerFallback("bip_toe_r", ValveBipedBone.R_TOE);
        registerFallback("bip_r_toe", ValveBipedBone.R_TOE);

        // Mixamo (mixamorig:*) fallback
        registerFallback("mixamorig:hips", ValveBipedBone.PELVIS);
        registerFallback("mixamorig:spine", ValveBipedBone.SPINE);
        registerFallback("mixamorig:spine1", ValveBipedBone.SPINE1);
        registerFallback("mixamorig:spine2", ValveBipedBone.SPINE2);
        registerFallback("mixamorig:neck", ValveBipedBone.NECK);
        registerFallback("mixamorig:head", ValveBipedBone.HEAD);

        registerFallback("mixamorig:leftshoulder", ValveBipedBone.L_CLAVICLE);
        registerFallback("mixamorig:leftarm", ValveBipedBone.L_UPPERARM);
        registerFallback("mixamorig:leftforearm", ValveBipedBone.L_FOREARM);
        registerFallback("mixamorig:lefthand", ValveBipedBone.L_HAND);

        registerFallback("mixamorig:rightshoulder", ValveBipedBone.R_CLAVICLE);
        registerFallback("mixamorig:rightarm", ValveBipedBone.R_UPPERARM);
        registerFallback("mixamorig:rightforearm", ValveBipedBone.R_FOREARM);
        registerFallback("mixamorig:righthand", ValveBipedBone.R_HAND);

        registerFallback("mixamorig:leftupleg", ValveBipedBone.L_THIGH);
        registerFallback("mixamorig:leftleg", ValveBipedBone.L_CALF);
        registerFallback("mixamorig:leftfoot", ValveBipedBone.L_FOOT);
        registerFallback("mixamorig:lefttoebase", ValveBipedBone.L_TOE);

        registerFallback("mixamorig:rightupleg", ValveBipedBone.R_THIGH);
        registerFallback("mixamorig:rightleg", ValveBipedBone.R_CALF);
        registerFallback("mixamorig:rightfoot", ValveBipedBone.R_FOOT);
        registerFallback("mixamorig:righttoebase", ValveBipedBone.R_TOE);
    }

    private ValveBipedMapper() {
    }

    private static void registerPrimary(String name, ValveBipedBone slot) {
        PRIMARY_ALIASES.put(name, slot);
    }

    private static void registerFallback(String name, ValveBipedBone slot) {
        FALLBACK_ALIASES.put(name, slot);
    }

    /**
     * Resolves a single bone name (case-insensitive) to a canonical {@link ValveBipedBone} slot, or {@code null}.
     */
    public static ValveBipedBone resolve(String boneName) {
        if (boneName == null || boneName.isBlank()) {
            return null;
        }
        String normalized = boneName.trim().toLowerCase(Locale.ROOT);
        ValveBipedBone primary = PRIMARY_ALIASES.get(normalized);
        if (primary != null) {
            return primary;
        }
        ValveBipedBone fallback = FALLBACK_ALIASES.get(normalized);
        if (fallback != null) {
            return fallback;
        }

        // Normalize space/hyphen separators (e.g. "Bip01 L UpperArm" -> "bip01_l_upperarm")
        String underscored = normalized.replace(' ', '_').replace('-', '_');
        primary = PRIMARY_ALIASES.get(underscored);
        if (primary != null) {
            return primary;
        }
        fallback = FALLBACK_ALIASES.get(underscored);
        if (fallback != null) {
            return fallback;
        }

        // Strip arbitrary namespace prefix before ':' or '.' if it ends with a known Bip01/mixamo suffix
        int colonIdx = underscored.lastIndexOf(':');
        if (colonIdx >= 0 && colonIdx + 1 < underscored.length()) {
            String afterColon = underscored.substring(colonIdx + 1);
            ValveBipedBone mixamoHit = FALLBACK_ALIASES.get("mixamorig:" + afterColon);
            if (mixamoHit != null) {
                return mixamoHit;
            }
            ValveBipedBone directHit = FALLBACK_ALIASES.get(afterColon);
            if (directHit != null) {
                return directHit;
            }
        }
        int dotIdx = underscored.lastIndexOf('.');
        if (dotIdx >= 0 && dotIdx + 1 < underscored.length()) {
            String afterDot = underscored.substring(dotIdx + 1);
            ValveBipedBone dotHit = FALLBACK_ALIASES.get(afterDot);
            if (dotHit != null) {
                return dotHit;
            }
        }
        return null;
    }

    /**
     * Maps all bones in a skeleton to canonical {@link ValveBipedBone} slots, preferring exact
     * {@code ValveBiped.Bip01_*} names over fallback aliases when duplicates exist.
     */
    public static MappedSkeleton mapSkeleton(List<SourceBone> bones) {
        EnumMap<ValveBipedBone, Integer> result = new EnumMap<>(ValveBipedBone.class);
        if (bones == null || bones.isEmpty()) {
            return new MappedSkeleton(result);
        }

        // Pass 1: primary ValveBiped.Bip01_* names
        for (int i = 0; i < bones.size(); i++) {
            SourceBone bone = bones.get(i);
            String normalized = bone.name().trim().toLowerCase(Locale.ROOT);
            ValveBipedBone slot = PRIMARY_ALIASES.get(normalized);
            if (slot != null) {
                result.putIfAbsent(slot, i);
            }
        }

        // Pass 2: fallback aliases for any remaining slots
        for (int i = 0; i < bones.size(); i++) {
            SourceBone bone = bones.get(i);
            ValveBipedBone slot = resolve(bone.name());
            if (slot != null) {
                result.putIfAbsent(slot, i);
            }
        }

        return new MappedSkeleton(result);
    }
}
