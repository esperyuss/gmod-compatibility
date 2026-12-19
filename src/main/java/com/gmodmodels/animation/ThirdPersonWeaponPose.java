package com.gmodmodels.animation;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.common.weapon.TfaSwepData;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The model, bone palette and outer transform shared by the held item and projectile origin. */
public record ThirdPersonWeaponPose(
        LoadedSourceModel model, ModelPoseResult pose, Matrix4f transform, boolean animated, boolean maskArms
) {
    public static @Nullable ThirdPersonWeaponPose onSourcePlayer(
            ISourceModelManager manager, GModWeaponConfig config, TfaSwepData tfa,
            @Nullable LoadedSourceModel view, @Nullable WeaponAnimPlaybackState.SourcePose sourcePose,
            LoadedSourceModel player, ModelPoseResult playerPose, boolean rightHand,
            float playerScale, float headYaw, float headPitch
    ) {
        ModelPoseResult animated = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                view, sourcePose, player, playerPose, rightHand, headYaw, headPitch,
                config.worldmodelScale(), playerScale);
        if (animated != null) {
            return animated(view, animated, tfa, rightHand);
        }

        LoadedSourceModel world = worldModel(manager, config, view);
        if (world == null) {
            return null;
        }
        ModelPoseResult merged = tryBuildThirdPersonBoneMergedPose(
                world, config, player, playerPose, rightHand, playerScale);
        if (merged != null) {
            return new ThirdPersonWeaponPose(world, merged, new Matrix4f(), false, false);
        }
        if (tfa.worldOffset() != null) {
            int hand = findPlayerHandBoneIndex(player, playerPose, rightHand);
            if (hand >= 0) {
                Matrix4f basis = WeaponAnimPlaybackState.computeTfaWorldOffsetBasis(
                        playerPose.worldBoneMatrices()[hand], tfa.worldOffset(), config.worldmodelScale(), playerScale);
                return new ThirdPersonWeaponPose(world, WeaponAnimPlaybackState.evaluateBindPoseWithBasis(world, basis),
                        new Matrix4f(), false, false);
            }
        }

        var grip = SourceHandAttachmentResolver.resolveHandGrip(player, playerPose, rightHand);
        if (grip == null) {
            return null;
        }
        Matrix4f transform = SourceHandAttachmentResolver.computeThirdPersonItemMatrix(grip, playerScale)
                .rotateY((float) (Math.PI / 2.0));
        boolean mask = config.worldModelId().isBlank() || world.modelId().equals(config.modelId());
        return new ThirdPersonWeaponPose(world, WeaponAnimPlaybackState.evaluateWorldBindPose(
                world, config.worldmodelScale()), transform, false, mask);
    }

    public static @Nullable ThirdPersonWeaponPose inVanillaHand(
            ISourceModelManager manager, GModWeaponConfig config, TfaSwepData tfa,
            @Nullable LoadedSourceModel view, @Nullable WeaponAnimPlaybackState.SourcePose sourcePose,
            boolean rightHand
    ) {
        ModelPoseResult animated = WeaponArmRetargeter.buildVanillaHandLocalWeaponPose(
                view, sourcePose, rightHand, config.worldmodelScale());
        if (animated != null) {
            return animated(view, animated, tfa, rightHand);
        }
        LoadedSourceModel world = worldModel(manager, config, view);
        if (world == null) {
            return null;
        }
        ModelPoseResult pose = WeaponAnimPlaybackState.evaluateWorldBindPose(world, 1.0f);
        Matrix4f transform = WeaponModelBounds.of(world, pose).inHand(rightHand, config.worldmodelScale());
        return new ThirdPersonWeaponPose(world, pose, transform, false, false);
    }

    private static ThirdPersonWeaponPose animated(
            LoadedSourceModel view, ModelPoseResult pose, TfaSwepData tfa, boolean rightHand
    ) {
        Matrix4f mirror = new Matrix4f().scaling(rightHand ? 1.0f : -1.0f, 1.0f, 1.0f);
        return new ThirdPersonWeaponPose(view, WeaponAnimPlaybackState.applyBoneModScales(view, pose, tfa),
                mirror, true, false);
    }

    private static @Nullable LoadedSourceModel worldModel(
            ISourceModelManager manager, GModWeaponConfig config, @Nullable LoadedSourceModel view
    ) {
        LoadedSourceModel world = manager.getOrLoad(config.effectiveWorldModelId());
        return world != null ? world : view;
    }

    private static @Nullable ModelPoseResult tryBuildThirdPersonBoneMergedPose(
            LoadedSourceModel worldModel,
            GModWeaponConfig weaponConfig,
            LoadedSourceModel playerModel,
            ModelPoseResult playerPose,
            boolean rightHand,
            float playerScale
    ) {
        List<SourceBone> wBones = worldModel.bones();
        List<SourceBone> pBones = playerModel.bones();
        Matrix4f[] pWorld = playerPose.worldBoneMatrices();
        if (wBones.isEmpty() || pBones.isEmpty() || pWorld.length == 0) {
            return null;
        }

        // Index player bones by exact lowercase and stripped ValveBiped name
        Map<String, Integer> playerExact = new HashMap<>(pBones.size() * 2);
        Map<String, Integer> playerShort = new HashMap<>(pBones.size() * 2);
        for (int i = 0; i < pBones.size() && i < pWorld.length; i++) {
            if (pWorld[i] == null) {
                continue;
            }
            String lower = pBones.get(i).name().toLowerCase(Locale.ROOT);
            playerExact.putIfAbsent(lower, i);
            playerShort.putIfAbsent(stripValveBipedPrefix(lower), i);
        }

        // Find a root bone on worldModel matching a player bone that actually drives worldModel vertices
        int matchedWorldRoot = -1;
        int matchedPlayerBone = -1;
        List<SourceMesh> activeMeshes = worldModel.collectActiveMeshes(weaponConfig.bodygroups());

        for (int wi = 0; wi < wBones.size(); wi++) {
            SourceBone wb = wBones.get(wi);
            if (wb.parentIndex() >= 0 && wb.parentIndex() < wBones.size() && wb.parentIndex() != wi) {
                continue;
            }
            int pIdx = findMatchingPlayerHandBone(wb.name(), rightHand, playerExact, playerShort);
            if (pIdx < 0) {
                continue;
            }
            BitSet subtree = collectBoneSubtree(wBones, wi);
            if (hasSkinnedVertices(activeMeshes, subtree)) {
                matchedWorldRoot = wi;
                matchedPlayerBone = pIdx;
                break;
            }
        }

        if (matchedWorldRoot < 0 || matchedPlayerBone < 0) {
            return null;
        }

        // Strip player model's root scale factor and apply exact Source-to-meters * worldmodelScale * playerScale
        Matrix4f playerHandMat = pWorld[matchedPlayerBone];
        float targetScale = WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS
                * weaponConfig.worldmodelScale()
                * playerScale;
        Matrix4f attachMat = buildRescaledBoneTransform(playerHandMat, targetScale);

        int count = wBones.size();
        Matrix4f[] worldOut = new Matrix4f[count];
        byte[] state = new byte[count];
        worldOut[matchedWorldRoot] = attachMat;
        state[matchedWorldRoot] = 2;

        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveWorldBindHierarchy(i, wBones, attachMat, worldOut, state);
            }
        }

        Matrix4f[] skinning = new Matrix4f[count];
        for (int i = 0; i < count; i++) {
            skinning[i] = new Matrix4f(worldOut[i]).mul(wBones.get(i).poseToBone());
        }
        return new ModelPoseResult(skinning, worldOut, Map.of());
    }

    private static void resolveWorldBindHierarchy(
            int idx,
            List<SourceBone> bones,
            Matrix4f rootAttach,
            Matrix4f[] worldOut,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = bones.get(idx);
        Matrix4f local = new Matrix4f().translationRotate(
                bone.restPos(),
                new Quaternionf(bone.restQuat()).normalize()
        );
        int parent = bone.parentIndex();
        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveWorldBindHierarchy(parent, bones, rootAttach, worldOut, state);
            }
            worldOut[idx] = new Matrix4f(worldOut[parent]).mul(local);
        } else {
            worldOut[idx] = new Matrix4f(rootAttach).mul(local);
        }
        state[idx] = 2;
    }

    private static Matrix4f buildRescaledBoneTransform(Matrix4f sourceMat, float uniformScale) {
        Vector3f pos = sourceMat.getTranslation(new Vector3f());
        Vector3f colX = new Vector3f(sourceMat.m00(), sourceMat.m01(), sourceMat.m02());
        Vector3f colY = new Vector3f(sourceMat.m10(), sourceMat.m11(), sourceMat.m12());
        Vector3f colZ = new Vector3f(sourceMat.m20(), sourceMat.m21(), sourceMat.m22());

        float lx = colX.length();
        float ly = colY.length();
        float lz = colZ.length();
        if (Float.isFinite(lx) && lx > 1.0e-6f) {
            colX.div(lx);
        } else {
            colX.set(1.0f, 0.0f, 0.0f);
        }
        if (Float.isFinite(ly) && ly > 1.0e-6f) {
            colY.div(ly);
        } else {
            colY.set(0.0f, 1.0f, 0.0f);
        }
        if (Float.isFinite(lz) && lz > 1.0e-6f) {
            colZ.div(lz);
        } else {
            colZ.set(0.0f, 0.0f, 1.0f);
        }

        float s = Float.isFinite(uniformScale) && uniformScale > 0.0f
                ? uniformScale
                : WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
        return new Matrix4f(
                colX.x * s, colX.y * s, colX.z * s, 0.0f,
                colY.x * s, colY.y * s, colY.z * s, 0.0f,
                colZ.x * s, colZ.y * s, colZ.z * s, 0.0f,
                pos.x, pos.y, pos.z, 1.0f
        );
    }

    private static int findMatchingPlayerHandBone(
            String worldBoneName,
            boolean rightHand,
            Map<String, Integer> playerExact,
            Map<String, Integer> playerShort
    ) {
        String lower = worldBoneName.toLowerCase(Locale.ROOT);
        if (!rightHand) {
            // If a right-hand-authored w_ model (e.g. ValveBiped.Bip01_R_Hand) is held in the left hand,
            // remap it to the player's matching left-hand bone.
            String remapped = swapRightToLeftBoneName(lower);
            if (!remapped.equals(lower)) {
                Integer idx = playerExact.get(remapped);
                if (idx != null) {
                    return idx;
                }
                idx = playerShort.get(stripValveBipedPrefix(remapped));
                if (idx != null) {
                    return idx;
                }
            }
        }
        Integer idx = playerExact.get(lower);
        if (idx != null) {
            return idx;
        }
        idx = playerShort.get(stripValveBipedPrefix(lower));
        return idx != null ? idx : -1;
    }

    private static String swapRightToLeftBoneName(String lower) {
        if (lower.contains("_r_")) {
            return lower.replace("_r_", "_l_");
        }
        if (lower.endsWith("_r")) {
            return lower.substring(0, lower.length() - 2) + "_l";
        }
        if (lower.contains("right")) {
            return lower.replace("right", "left");
        }
        return lower;
    }

    private static String stripValveBipedPrefix(String lowerName) {
        if (lowerName.startsWith("valvebiped.")) {
            return lowerName.substring("valvebiped.".length());
        }
        return lowerName;
    }

    private static BitSet collectBoneSubtree(List<SourceBone> bones, int rootIdx) {
        BitSet bits = new BitSet();
        if (rootIdx < 0 || rootIdx >= bones.size()) {
            return bits;
        }
        bits.set(rootIdx);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < bones.size(); i++) {
                if (bits.get(i)) {
                    continue;
                }
                int parent = bones.get(i).parentIndex();
                if (parent >= 0 && parent < bones.size() && bits.get(parent)) {
                    bits.set(i);
                    changed = true;
                }
            }
        }
        return bits;
    }

    private static boolean hasSkinnedVertices(List<SourceMesh> meshes, BitSet boneSet) {
        for (SourceMesh mesh : meshes) {
            int vertCount = mesh.vertexCount();
            int[] boneIds = mesh.boneIds();
            float[] weights = mesh.boneWeights();
            for (int v = 0; v < vertCount; v++) {
                int base = v * 4;
                if (base + 3 >= boneIds.length || base + 3 >= weights.length) {
                    break;
                }
                float matchedW = 0.0f;
                float totalW = 0.0f;
                for (int k = 0; k < 4; k++) {
                    float w = weights[base + k];
                    if (w <= 0.0f) {
                        continue;
                    }
                    totalW += w;
                    int id = boneIds[base + k];
                    if (id >= 0 && boneSet.get(id)) {
                        matchedW += w;
                    }
                }
                if (totalW > 0.0f && matchedW >= totalW * 0.45f) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int findPlayerHandBoneIndex(
            LoadedSourceModel playerModel,
            ModelPoseResult playerPose,
            boolean rightHand
    ) {
        Matrix4f[] pWorld = playerPose.worldBoneMatrices();
        List<SourceBone> pBones = playerModel.bones();
        if (pWorld.length == 0 || pBones.isEmpty()) {
            return -1;
        }
        Map<String, Integer> playerExact = new HashMap<>(pBones.size() * 2);
        Map<String, Integer> playerShort = new HashMap<>(pBones.size() * 2);
        for (int i = 0; i < pBones.size() && i < pWorld.length; i++) {
            if (pWorld[i] == null) {
                continue;
            }
            String lower = pBones.get(i).name().toLowerCase(Locale.ROOT);
            playerExact.putIfAbsent(lower, i);
            playerShort.putIfAbsent(stripValveBipedPrefix(lower), i);
        }
        return findMatchingPlayerHandBone("ValveBiped.Bip01_R_Hand", rightHand, playerExact, playerShort);
    }
}
