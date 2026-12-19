package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSequence;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Pure JOML, 100% server-safe first-person weapon arm masking and geometric arm retargeting.
 *
 * <p>Identifies and hides weapon-baked arms/hands/gloves/sleeves (both on legacy {@code v_*}
 * viewmodels with non-ValveBiped bone names such as Far Cry's {@code Bone01..Bone80} and on
 * {@code c_*} models with visible dummy arms), discovers articulated or rigid arm chains on the
 * weapon viewmodel, and solves the equipped Source playermodel's arms into camera space anchored
 * cleanly at the weapon's hands and forearms.
 */
public final class FirstPersonWeaponArms {

    private static final float HALF_PI = (float) (Math.PI / 2.0);
    private static final float MIN_SCALE = 1.0e-4f;
    private static final int STRICT_ARM_VERTEX_THRESHOLD = 12;
    private static final float MESH_FULL_EXCLUSION_RATIO = 0.70f;
    private static final float MAX_WRIST_BEND_RAD = (float) Math.toRadians(65.0);
    private static final float MAX_CURL_RAD = 1.0f;
    private static final float DEFAULT_GRIP_CURL_RAD = 0.55f;

    private static final Set<String> WEAPON_MATERIAL_TOKENS = Set.of(
            "handguard", "handle", "handles", "handgun", "handguns",
            "firearm", "firearms", "sidearm", "sidearms",
            "armory", "armor", "armour", "armored",
            "charm", "charms", "alarm",
            "weapon", "weapons", "rifle", "pistol", "shotgun", "sniper",
            "blade", "sword", "knife", "barrel", "scope", "sight",
            "receiver", "stock", "bipod", "magazine", "bullet", "shell",
            "rocket", "grenade", "bat", "crowbar", "cannon", "launcher",
            "clip", "muzzle"
    );

    private static final Set<String> ARM_MATERIAL_TOKENS = Set.of(
            "hand", "hands", "vhand", "vhands",
            "arm", "arms", "varm", "varms",
            "forearm", "forearms", "upperarm",
            "glove", "gloves", "sleeve", "sleeves",
            "wrist", "wrists", "palm", "finger", "fingers",
            "thumb", "knuckle", "viewhand", "viewhands",
            "viewarm", "viewarms", "fpshand", "fpshands",
            "fpsarm", "fpsarms", "carms"
    );

    private static final Set<String> ARM_PARENT_DIRS = Set.of(
            "v_hand", "v_hands", "hands", "arms",
            "gloves", "sleeves", "viewhands", "viewarms"
    );

    private static final Map<LoadedSourceModel, Map<String, BakedArmMask>> MASK_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<LoadedSourceModel, Map<String, WeaponArmRig>> RIG_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Per-mesh baked arm exclusion mask for first-person weapon rendering.
     */
    public record BakedArmMask(
            Set<SourceMesh> excludedMeshes,
            Map<SourceMesh, BitSet> excludedBonesByMesh,
            boolean hasAnyBakedArms
    ) {
        public static final BakedArmMask EMPTY = new BakedArmMask(Set.of(), Map.of(), false);

        public BakedArmMask {
            excludedMeshes = excludedMeshes != null ? excludedMeshes : Set.of();
            excludedBonesByMesh = excludedBonesByMesh != null ? excludedBonesByMesh : Map.of();
        }

        public boolean isMeshFullyExcluded(@Nullable SourceMesh mesh) {
            return mesh != null && excludedMeshes.contains(mesh);
        }

        public @Nullable BitSet excludedBonesFor(@Nullable SourceMesh mesh) {
            return mesh != null ? excludedBonesByMesh.get(mesh) : null;
        }
    }

    /**
     * Single discovered arm chain (articulated or rigid weapon-bone vertex cluster) on a viewmodel.
     */
    public record WeaponArmChainSpec(
            boolean rightSide,
            int upperArmBone,
            int forearmBone,
            int handBone,
            int[] fingerKnuckleBones,
            int[] fingerTipBones,
            boolean rigidCluster,
            @Nullable Vector3f localUpperPos,
            @Nullable Vector3f localForearmPos,
            @Nullable Vector3f localHandPos,
            @Nullable Vector3f localFingerPos
    ) {
    }

    /**
     * Pair of discovered weapon arm chains ready for geometric retargeting.
     */
    public record WeaponArmRig(
            @Nullable WeaponArmChainSpec rightArm,
            @Nullable WeaponArmChainSpec leftArm
    ) {
        public static final WeaponArmRig EMPTY = new WeaponArmRig(null, null);

        public boolean hasAnyArm() {
            return rightArm != null || leftArm != null;
        }
    }

    /**
     * Solved first-person playermodel arm pose alongside the bone subset to render.
     */
    public record GeometricArmPoseResult(
            ModelPoseResult pose,
            BitSet includedBones,
            boolean hasRightArm,
            boolean hasLeftArm
    ) {
    }

    private record ArmBoneBuckets(
            BitSet rightStrict,
            BitSet leftStrict,
            BitSet neutralStrict,
            BitSet rightHand,
            BitSet leftHand
    ) {
    }

    private record PlayerArmChain(
            int clavicle,
            int upperArm,
            int forearm,
            int hand,
            List<Integer> fingerKnuckles,
            int thumbBone
    ) {
        boolean isValid() {
            return upperArm >= 0 && forearm >= 0 && hand >= 0;
        }
    }

    private FirstPersonWeaponArms() {
    }

    /**
     * Analyzes visible active meshes on {@code weaponModel} and produces a mask identifying baked
     * first-person arm/hand/glove/sleeve geometry while protecting all weapon parts and guarding
     * against stripping the entire model.
     */
    public static BakedArmMask analyzeBakedArms(
            @Nullable LoadedSourceModel weaponModel,
            int skin,
            @Nullable Map<String, Integer> bodygroups
    ) {
        if (weaponModel == null || weaponModel.bones().isEmpty()) {
            return BakedArmMask.EMPTY;
        }
        Map<String, Integer> safeBg = bodygroups != null ? bodygroups : Map.of();
        String key = buildAppearanceCacheKey(skin, safeBg);

        Map<String, BakedArmMask> perModel = MASK_CACHE.get(weaponModel);
        if (perModel != null) {
            synchronized (perModel) {
                BakedArmMask cached = perModel.get(key);
                if (cached != null) {
                    return cached;
                }
            }
        }

        BakedArmMask computed = computeBakedArmMask(weaponModel, skin, safeBg);
        Map<String, BakedArmMask> targetMap = MASK_CACHE.computeIfAbsent(
                weaponModel, k -> Collections.synchronizedMap(new HashMap<>()));
        synchronized (targetMap) {
            targetMap.put(key, computed);
        }
        return computed;
    }

    /**
     * Extracts right/left viewmodel arm chains (from standard named bones, structural finger-hub
     * discovery on anonymous rigs, or rigid weapon-bone vertex clusters) cached per appearance.
     */
    public static WeaponArmRig extractWeaponArmRig(
            @Nullable LoadedSourceModel weaponModel,
            int skin,
            @Nullable Map<String, Integer> bodygroups,
            @Nullable BakedArmMask mask
    ) {
        if (weaponModel == null || weaponModel.bones().isEmpty()) {
            return WeaponArmRig.EMPTY;
        }
        Map<String, Integer> safeBg = bodygroups != null ? bodygroups : Map.of();
        BakedArmMask effectiveMask = mask != null ? mask : analyzeBakedArms(weaponModel, skin, safeBg);
        String key = buildAppearanceCacheKey(skin, safeBg);

        Map<String, WeaponArmRig> perModel = RIG_CACHE.get(weaponModel);
        if (perModel != null) {
            synchronized (perModel) {
                WeaponArmRig cached = perModel.get(key);
                if (cached != null) {
                    return cached;
                }
            }
        }

        WeaponArmRig computed = discoverWeaponArmRig(weaponModel, effectiveMask);
        Map<String, WeaponArmRig> targetMap = RIG_CACHE.computeIfAbsent(
                weaponModel, k -> Collections.synchronizedMap(new HashMap<>()));
        synchronized (targetMap) {
            targetMap.put(key, computed);
        }
        return computed;
    }

    /**
     * Solves the equipped Source playermodel's arm bones into camera space anchored directly onto
     * the weapon's discovered hand/forearm/upperarm targets, preserving exact player limb lengths
     * and proper right-handed ({@code det > 0}) bone transforms.
     */
    public static @Nullable GeometricArmPoseResult buildGeometricFirstPersonArmPose(
            @Nullable LoadedSourceModel playerModel,
            @Nullable LoadedSourceModel weaponModel,
            @Nullable ModelPoseResult weaponPose,
            int weaponSkin,
            @Nullable Map<String, Integer> weaponBodygroups,
            @Nullable BakedArmMask mask,
            float viewmodelScale
    ) {
        if (playerModel == null || playerModel.bones().isEmpty()
                || weaponModel == null || weaponModel.bones().isEmpty()
                || weaponPose == null || weaponPose.worldBoneMatrices().length == 0) {
            return null;
        }

        BakedArmMask effectiveMask = mask != null ? mask : analyzeBakedArms(weaponModel, weaponSkin, weaponBodygroups);
        WeaponArmRig wRig = extractWeaponArmRig(weaponModel, weaponSkin, weaponBodygroups, effectiveMask);
        if (!wRig.hasAnyArm()) {
            return null;
        }

        List<SourceBone> pBones = playerModel.bones();
        MappedSkeleton pMapped = ValveBipedMapper.mapSkeleton(pBones);
        PlayerArmChain pRight = resolvePlayerArmChain(pBones, pMapped, true);
        PlayerArmChain pLeft = resolvePlayerArmChain(pBones, pMapped, false);
        if (!pRight.isValid() && !pLeft.isValid()) {
            return null;
        }

        Matrix4f[] weaponWorld = weaponPose.worldBoneMatrices();
        Matrix4f[] pBindSrc = solveSourceBindWorld(pBones);
        Quaternionf qBindToCam = derivePlayerBindToCam(pMapped, pBindSrc);

        int pCount = pBones.size();
        Vector3f[] pBindPosCam = new Vector3f[pCount];
        Quaternionf[] pBindRotCam = new Quaternionf[pCount];
        for (int i = 0; i < pCount; i++) {
            pBindPosCam[i] = qBindToCam.transform(pBindSrc[i].getTranslation(new Vector3f()));
            pBindRotCam[i] = new Quaternionf(qBindToCam).mul(extractUnitRotation(pBindSrc[i])).normalize();
        }

        float safeVmScale = Float.isFinite(viewmodelScale) && viewmodelScale > 0.0f ? viewmodelScale : 1.0f;
        float recScale = playerModel.recommendedScale();
        float basePlayerScale = (Float.isFinite(recScale) && recScale > MIN_SCALE)
                ? recScale
                : WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
        float naturalScale = basePlayerScale * safeVmScale;

        Matrix4f[] worldOut = new Matrix4f[pCount];
        float[] resolvedScales = new float[pCount];
        BitSet includedBones = new BitSet(pCount);

        boolean solvedRight = false;
        if (wRig.rightArm() != null && pRight.isValid()) {
            solvedRight = solveSinglePlayerArm(
                    true, wRig.rightArm(), weaponWorld,
                    pBones, pRight, pBindPosCam, pBindRotCam,
                    naturalScale, worldOut, resolvedScales
            );
            if (solvedRight) {
                includedBones.or(SourceHandAttachmentResolver.collectArmBoneIndices(playerModel, true));
            }
        }

        boolean solvedLeft = false;
        if (wRig.leftArm() != null && pLeft.isValid()) {
            solvedLeft = solveSinglePlayerArm(
                    false, wRig.leftArm(), weaponWorld,
                    pBones, pLeft, pBindPosCam, pBindRotCam,
                    naturalScale, worldOut, resolvedScales
            );
            if (solvedLeft) {
                includedBones.or(SourceHandAttachmentResolver.collectArmBoneIndices(playerModel, false));
            }
        }

        if (!solvedRight && !solvedLeft || includedBones.isEmpty()) {
            return null;
        }

        // Anchor Spine4, Spine2, Spine1, Spine, Pelvis behind the solved shoulders so any shoulder/armpit
        // vertices blended between UpperArm and torso bones never pull toward fallbackBasis near the camera.
        anchorUnmatchedTorsoAncestors(pBones, includedBones, worldOut, resolvedScales, naturalScale);

        Matrix4f fallbackBasis = WeaponAnimPlaybackState.computeViewmodelBasis(safeVmScale);
        byte[] state = new byte[pCount];
        for (int i = 0; i < pCount; i++) {
            if (worldOut[i] != null) {
                state[i] = 2;
            }
        }
        for (int i = 0; i < pCount; i++) {
            if (state[i] == 0) {
                resolveRemainingBone(i, pBones, fallbackBasis, worldOut, state);
            }
        }

        Matrix4f[] skinning = new Matrix4f[pCount];
        for (int i = 0; i < pCount; i++) {
            skinning[i] = new Matrix4f(worldOut[i]).mul(pBones.get(i).poseToBone());
        }
        return new GeometricArmPoseResult(
                new ModelPoseResult(skinning, worldOut, Map.of()),
                includedBones,
                solvedRight,
                solvedLeft
        );
    }

    /**
     * Returns {@code true} if a VMT material path/name clearly designates baked viewmodel hands,
     * arms, gloves, or sleeves, while protecting firearm components (handguards, handles, armor, etc.).
     */
    public static boolean isArmMaterialName(@Nullable String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return false;
        }
        String normalized = materialName.trim().replace('\\', '/');
        if (normalized.toLowerCase(Locale.ROOT).endsWith(".vmt")) {
            normalized = normalized.substring(0, normalized.length() - 4);
        }
        int lastSlash = normalized.lastIndexOf('/');
        String rawStem = lastSlash >= 0 ? normalized.substring(lastSlash + 1) : normalized;
        if (rawStem.isBlank()) {
            return false;
        }
        String parentDir = "";
        if (lastSlash > 0) {
            int prevSlash = normalized.lastIndexOf('/', lastSlash - 1);
            parentDir = normalized.substring(prevSlash + 1, lastSlash).toLowerCase(Locale.ROOT);
        }

        List<String> tokens = tokenizeStem(rawStem);
        for (String tok : tokens) {
            if (WEAPON_MATERIAL_TOKENS.contains(tok)
                    || WEAPON_MATERIAL_TOKENS.contains(stripTrailingDigits(tok))) {
                return false;
            }
        }
        for (String tok : tokens) {
            String trimmed = stripTrailingDigits(tok);
            if (ARM_MATERIAL_TOKENS.contains(tok) || ARM_MATERIAL_TOKENS.contains(trimmed)) {
                return true;
            }
        }

        String rawStemLower = rawStem.toLowerCase(Locale.ROOT);
        if (!rawStemLower.startsWith("w_") && !parentDir.isEmpty()) {
            return ARM_PARENT_DIRS.contains(parentDir) || parentDir.startsWith("c_arms");
        }
        return false;
    }

    /**
     * Returns {@code true} if a TFA {@code VElements} attached model path is a standalone hands/arms mesh.
     */
    public static boolean isHandsElementModelPath(@Nullable String modelPath) {
        if (modelPath == null || modelPath.isBlank()) {
            return false;
        }
        String norm = modelPath.trim().toLowerCase(Locale.ROOT).replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        String file = slash >= 0 ? norm.substring(slash + 1) : norm;
        if (file.endsWith(".mdl")) {
            file = file.substring(0, file.length() - 4);
        }
        return file.startsWith("c_arms")
                || file.startsWith("v_hands")
                || file.startsWith("v_hand")
                || file.equals("hands")
                || file.equals("arms");
    }

    // -------------------------------------------------------------------------
    // Baked Arm Mask Analysis
    // -------------------------------------------------------------------------

    private static BakedArmMask computeBakedArmMask(
            LoadedSourceModel weaponModel,
            int skin,
            Map<String, Integer> bodygroups
    ) {
        List<SourceMesh> activeMeshes = weaponModel.collectActiveMeshes(bodygroups);
        List<SourceMaterial> materials = weaponModel.materials();
        List<SourceMesh> visibleMeshes = new ArrayList<>(activeMeshes.size());
        for (SourceMesh mesh : activeMeshes) {
            int matIdx = weaponModel.resolveMaterialIndex(skin, mesh.materialIndex());
            if (matIdx >= 0 && matIdx < materials.size() && materials.get(matIdx).isInvisible()) {
                continue;
            }
            visibleMeshes.add(mesh);
        }
        if (visibleMeshes.isEmpty()) {
            return BakedArmMask.EMPTY;
        }

        ArmBoneBuckets buckets = classifyArmBones(weaponModel.bones());
        Set<SourceMesh> excludedMeshes = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<SourceMesh, BitSet> excludedBonesByMesh = new IdentityHashMap<>();

        for (SourceMesh mesh : visibleMeshes) {
            int matIdx = weaponModel.resolveMaterialIndex(skin, mesh.materialIndex());
            SourceMaterial mat = (matIdx >= 0 && matIdx < materials.size()) ? materials.get(matIdx) : null;
            if (mat != null && isArmMaterialName(mat.name())) {
                excludedMeshes.add(mesh);
                continue;
            }

            int rStrict = countDominantVertices(mesh, buckets.rightStrict());
            int lStrict = countDominantVertices(mesh, buckets.leftStrict());
            int nStrict = countDominantVertices(mesh, buckets.neutralStrict());
            int strictTotal = rStrict + lStrict + nStrict;
            if (strictTotal < STRICT_ARM_VERTEX_THRESHOLD) {
                continue;
            }

            BitSet meshArmBones = new BitSet(weaponModel.bones().size());
            meshArmBones.or(buckets.rightStrict());
            meshArmBones.or(buckets.leftStrict());
            meshArmBones.or(buckets.neutralStrict());
            if (rStrict >= 6) {
                meshArmBones.or(buckets.rightHand());
            }
            if (lStrict >= 6) {
                meshArmBones.or(buckets.leftHand());
            }

            int armTotalVerts = countDominantVertices(mesh, meshArmBones);
            if (armTotalVerts >= Math.ceil(mesh.vertexCount() * MESH_FULL_EXCLUSION_RATIO)) {
                excludedMeshes.add(mesh);
            } else {
                excludedBonesByMesh.put(mesh, meshArmBones);
            }
        }

        if (excludedMeshes.isEmpty() && excludedBonesByMesh.isEmpty()) {
            return BakedArmMask.EMPTY;
        }

        // All-mesh safety guard: never strip every visible triangle of a model
        int remainingTris = 0;
        for (SourceMesh mesh : visibleMeshes) {
            if (excludedMeshes.contains(mesh)) {
                continue;
            }
            BitSet exclBones = excludedBonesByMesh.get(mesh);
            if (exclBones == null) {
                remainingTris += mesh.indices().length / 3;
            } else {
                remainingTris += countRemainingTriangles(mesh, exclBones);
            }
            if (remainingTris > 0) {
                break;
            }
        }
        if (remainingTris <= 0) {
            return BakedArmMask.EMPTY;
        }

        return new BakedArmMask(
                Collections.unmodifiableSet(excludedMeshes),
                Collections.unmodifiableMap(excludedBonesByMesh),
                true
        );
    }

    private static ArmBoneBuckets classifyArmBones(List<SourceBone> bones) {
        int n = bones.size();
        BitSet rightStrict = new BitSet(n);
        BitSet leftStrict = new BitSet(n);
        BitSet neutralStrict = new BitSet(n);
        BitSet rightHand = new BitSet(n);
        BitSet leftHand = new BitSet(n);

        for (int i = 0; i < n; i++) {
            String rawName = bones.get(i).name();
            ValveBipedBone mapped = ValveBipedMapper.resolve(rawName);
            if (mapped != null) {
                switch (mapped) {
                    case R_CLAVICLE, R_UPPERARM, R_FOREARM -> {
                        rightStrict.set(i);
                        continue;
                    }
                    case L_CLAVICLE, L_UPPERARM, L_FOREARM -> {
                        leftStrict.set(i);
                        continue;
                    }
                    case SPINE4 -> {
                        neutralStrict.set(i);
                        continue;
                    }
                    case R_HAND -> {
                        rightHand.set(i);
                        continue;
                    }
                    case L_HAND -> {
                        leftHand.set(i);
                        continue;
                    }
                    default -> {
                    }
                }
            }

            String cleaned = stripWeaponRigPrefixes(rawName);
            if (containsWeaponBoneKeyword(cleaned)) {
                continue;
            }
            int side = detectBoneSide(cleaned); // +1 right, -1 left, 0 neutral

            if (isHandBoneName(cleaned)) {
                if (side >= 0) {
                    if (side > 0) {
                        rightHand.set(i);
                    }
                }
                if (side < 0) {
                    leftHand.set(i);
                }
                continue;
            }

            if (isStrictArmOrFingerBoneName(cleaned)) {
                if (side > 0) {
                    rightStrict.set(i);
                } else if (side < 0) {
                    leftStrict.set(i);
                } else {
                    neutralStrict.set(i);
                }
            }
        }
        return new ArmBoneBuckets(rightStrict, leftStrict, neutralStrict, rightHand, leftHand);
    }

    private static String stripWeaponRigPrefixes(String name) {
        if (name == null) {
            return "";
        }
        String s = name.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        if (s.startsWith("v_weapon.")) {
            s = s.substring("v_weapon.".length());
        }
        if (s.startsWith("valvebiped.")) {
            s = s.substring("valvebiped.".length());
        }
        if (s.startsWith("bip01_")) {
            s = s.substring("bip01_".length());
        } else if (s.startsWith("bip_")) {
            s = s.substring("bip_".length());
        }
        return s;
    }

    private static boolean containsWeaponBoneKeyword(String cleaned) {
        return cleaned.contains("weapon") || cleaned.contains("gun")
                || cleaned.contains("rifle") || cleaned.contains("pistol")
                || cleaned.contains("blade") || cleaned.contains("sword")
                || cleaned.contains("knife") || cleaned.contains("bat")
                || cleaned.contains("melee") || cleaned.contains("mag")
                || cleaned.contains("clip") || cleaned.contains("bolt")
                || cleaned.contains("slide") || cleaned.contains("trigger")
                || cleaned.contains("muzzle") || cleaned.contains("barrel")
                || cleaned.contains("scope") || cleaned.contains("sight")
                || cleaned.contains("stock") || cleaned.contains("reload")
                || cleaned.contains("shell") || cleaned.contains("spitfire")
                || cleaned.contains("attach") || cleaned.contains("hammer")
                || cleaned.contains("eject") || cleaned.contains("bipod")
                || cleaned.contains("suppressor") || cleaned.contains("silencer")
                || cleaned.contains("laser") || cleaned.contains("flashlight");
    }

    private static boolean isStrictArmOrFingerBoneName(String cleaned) {
        return cleaned.contains("clavicle")
                || cleaned.contains("upperarm")
                || cleaned.contains("forearm")
                || cleaned.contains("lowerarm")
                || cleaned.contains("ulna")
                || cleaned.contains("bicep")
                || cleaned.contains("tricep")
                || cleaned.contains("elbow")
                || cleaned.contains("wrist")
                || cleaned.contains("finger")
                || cleaned.contains("thumb")
                || cleaned.contains("index")
                || cleaned.contains("middle")
                || cleaned.contains("ring")
                || cleaned.contains("pinky")
                || cleaned.contains("little")
                || cleaned.contains("metacarpal")
                || cleaned.contains("left_arm")
                || cleaned.contains("right_arm")
                || cleaned.contains("l_arm")
                || cleaned.contains("r_arm")
                || cleaned.contains("arm_l")
                || cleaned.contains("arm_r")
                || cleaned.contains("leftarm")
                || cleaned.contains("rightarm")
                || cleaned.contains("sleeve")
                || cleaned.contains("glove");
    }

    private static boolean isHandBoneName(String cleaned) {
        if (cleaned.contains("handguard") || cleaned.contains("handle") || cleaned.contains("handgun")) {
            return false;
        }
        return cleaned.contains("hand_r") || cleaned.contains("r_hand")
                || cleaned.contains("right_hand") || cleaned.contains("righthand")
                || cleaned.contains("hand_l") || cleaned.contains("l_hand")
                || cleaned.contains("left_hand") || cleaned.contains("lefthand")
                || cleaned.equals("hand");
    }

    private static int detectBoneSide(String cleaned) {
        boolean right = cleaned.contains("_r_") || cleaned.endsWith("_r") || cleaned.startsWith("r_")
                || cleaned.contains("right") || cleaned.contains(".r");
        boolean left = cleaned.contains("_l_") || cleaned.endsWith("_l") || cleaned.startsWith("l_")
                || cleaned.contains("left") || cleaned.contains(".l");
        if (right && !left) {
            return 1;
        }
        if (left && !right) {
            return -1;
        }
        return 0;
    }

    private static int countDominantVertices(SourceMesh mesh, BitSet boneSet) {
        if (boneSet.isEmpty()) {
            return 0;
        }
        int count = 0;
        int vertCount = mesh.vertexCount();
        int[] boneIds = mesh.boneIds();
        float[] weights = mesh.boneWeights();
        for (int v = 0; v < vertCount; v++) {
            if (isVertexDominatedBy(v, vertCount, boneIds, weights, boneSet)) {
                count++;
            }
        }
        return count;
    }

    private static int countRemainingTriangles(SourceMesh mesh, BitSet excludedBones) {
        int[] indices = mesh.indices();
        int[] boneIds = mesh.boneIds();
        float[] weights = mesh.boneWeights();
        int vertCount = mesh.vertexCount();
        int remaining = 0;
        for (int t = 0; t + 2 < indices.length; t += 3) {
            int i0 = indices[t];
            int i1 = indices[t + 1];
            int i2 = indices[t + 2];
            if (!isVertexDominatedBy(i0, vertCount, boneIds, weights, excludedBones)
                    && !isVertexDominatedBy(i1, vertCount, boneIds, weights, excludedBones)
                    && !isVertexDominatedBy(i2, vertCount, boneIds, weights, excludedBones)) {
                remaining++;
            }
        }
        return remaining;
    }

    static boolean isVertexDominatedBy(
            int vertIdx,
            int vertCount,
            int[] boneIds,
            float[] weights,
            BitSet boneSet
    ) {
        if (vertIdx < 0 || vertIdx >= vertCount) {
            return false;
        }
        int base = vertIdx * 4;
        if (base + 3 >= boneIds.length || base + 3 >= weights.length) {
            return false;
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
        return totalW > 0.0f && matchedW >= totalW * 0.45f;
    }

    // -------------------------------------------------------------------------
    // Weapon Arm Chain Discovery (Named + Structural + Rigid Cluster)
    // -------------------------------------------------------------------------

    private static WeaponArmRig discoverWeaponArmRig(LoadedSourceModel weaponModel, BakedArmMask mask) {
        List<SourceBone> wBones = weaponModel.bones();
        MappedSkeleton wMapped = ValveBipedMapper.mapSkeleton(wBones);

        // Strategy 1: Named ValveBiped / Bip01 / CS:S / generic arm chains
        WeaponArmChainSpec namedRight = findNamedWeaponArmChain(wBones, wMapped, true);
        WeaponArmChainSpec namedLeft = findNamedWeaponArmChain(wBones, wMapped, false);
        if (namedRight != null || namedLeft != null) {
            return new WeaponArmRig(namedRight, namedLeft);
        }

        // Strategy 2: Structural discovery from baked-arm meshes (e.g. Far Cry Bone01..Bone80 + rigid weapon clusters)
        List<SourceMesh> armMeshes = collectBakedArmMeshes(weaponModel, mask);
        if (armMeshes.isEmpty()) {
            return WeaponArmRig.EMPTY;
        }

        int boneCount = wBones.size();
        int[] armVerts = new int[boneCount];
        int[] weaponVerts = new int[boneCount];
        for (SourceMesh mesh : weaponModel.collectActiveMeshes(Map.of())) {
            boolean isArm = mask.isMeshFullyExcluded(mesh) || mask.excludedBonesFor(mesh) != null;
            int[] target = isArm ? armVerts : weaponVerts;
            int vc = mesh.vertexCount();
            int[] bids = mesh.boneIds();
            float[] bw = mesh.boneWeights();
            for (int v = 0; v < vc; v++) {
                int dom = dominantBoneIndex(v, bids, bw);
                if (dom >= 0 && dom < boneCount) {
                    target[dom]++;
                }
            }
        }

        boolean[] isWeaponBodyBone = new boolean[boneCount];
        for (int i = 0; i < boneCount; i++) {
            String cleaned = stripWeaponRigPrefixes(wBones.get(i).name());
            if (weaponVerts[i] >= 12 || containsWeaponBoneKeyword(cleaned) || cleaned.startsWith("root")) {
                isWeaponBodyBone[i] = true;
            }
        }

        List<List<Integer>> children = buildChildAdjacency(wBones);
        int[] subtreeArmVerts = new int[boneCount];
        int[] subtreeMaxDepth = new int[boneCount];
        computeSubtreeStats(wBones, children, armVerts, isWeaponBodyBone, subtreeArmVerts, subtreeMaxDepth);

        List<WeaponArmChainSpec> discovered = new ArrayList<>(2);
        List<Integer> handHubs = new ArrayList<>();
        for (int b = 0; b < boneCount; b++) {
            if (isWeaponBodyBone[b]) {
                continue;
            }
            if (armVerts[b] < 10 && subtreeArmVerts[b] < 60) {
                continue;
            }
            List<Integer> fingerRoots = new ArrayList<>();
            for (int c : children.get(b)) {
                if (!isWeaponBodyBone[c] && subtreeArmVerts[c] >= 4 && subtreeMaxDepth[c] <= 4) {
                    fingerRoots.add(c);
                }
            }
            if (fingerRoots.size() < 2) {
                continue;
            }
            int forearm = wBones.get(b).parentIndex();
            if (forearm < 0 || forearm >= boneCount || isWeaponBodyBone[forearm] || armVerts[forearm] < 10) {
                continue;
            }
            handHubs.add(b);
        }

        // Remove any candidate whose ancestor is already another hand hub
        Set<Integer> handHubSet = new HashSet<>(handHubs);
        List<Integer> filteredHubs = new ArrayList<>(handHubs.size());
        for (int h : handHubs) {
            if (!hasAncestorInSet(wBones, h, handHubSet)) {
                filteredHubs.add(h);
            }
        }

        Set<Integer> usedArmBones = new HashSet<>();
        for (int h : filteredHubs) {
            int f = wBones.get(h).parentIndex();
            if (f < 0 || childrenParentOtherWeaponOrHub(wBones, children, f, h, isWeaponBodyBone, handHubSet)) {
                continue;
            }
            int u = wBones.get(f).parentIndex();
            if (u >= 0 && u < boneCount) {
                if (isWeaponBodyBone[u] || armVerts[u] < 10
                        || childrenParentOtherWeaponOrHub(wBones, children, u, f, isWeaponBodyBone, handHubSet)) {
                    u = -1;
                }
            } else {
                u = -1;
            }

            List<Integer> knuckles = new ArrayList<>();
            List<Integer> tips = new ArrayList<>();
            for (int c : children.get(h)) {
                if (!isWeaponBodyBone[c] && subtreeArmVerts[c] >= 4 && subtreeMaxDepth[c] <= 4) {
                    knuckles.add(c);
                    int tip = findDeepestDescendant(c, children, isWeaponBodyBone);
                    if (tip >= 0 && tip != c) {
                        tips.add(tip);
                    }
                }
            }

            usedArmBones.add(h);
            usedArmBones.add(f);
            if (u >= 0) {
                usedArmBones.add(u);
            }
            markSubtree(h, children, usedArmBones);

            discovered.add(new WeaponArmChainSpec(
                    true,
                    u,
                    f,
                    h,
                    toIntArray(knuckles),
                    toIntArray(tips),
                    false,
                    null,
                    null,
                    null,
                    null
            ));
        }

        Matrix4f[] idleCamWorld = evaluateIdleCameraWorld(weaponModel);

        // Rigid baked-arm cluster fallback (e.g. v_mp5 & v_jackhammer where left/right hand is skinned to 'weapon')
        if (discovered.size() < 2) {
            int bestRigidBone = -1;
            int bestRigidVerts = 0;
            for (int b = 0; b < boneCount; b++) {
                if (usedArmBones.contains(b)) {
                    continue;
                }
                if (armVerts[b] >= 24 && armVerts[b] > bestRigidVerts) {
                    bestRigidVerts = armVerts[b];
                    bestRigidBone = b;
                }
            }
            if (bestRigidBone >= 0 && bestRigidBone < idleCamWorld.length && idleCamWorld[bestRigidBone] != null) {
                WeaponArmChainSpec rigid = buildRigidClusterSpec(
                        weaponModel, armMeshes, bestRigidBone, idleCamWorld[bestRigidBone]
                );
                if (rigid != null) {
                    discovered.add(rigid);
                }
            }
        }

        if (discovered.isEmpty()) {
            return WeaponArmRig.EMPTY;
        }

        // Keep top 2 candidates if more than 2 exist
        if (discovered.size() > 2) {
            discovered.sort((a, b) -> Integer.compare(
                    chainVertWeight(b, armVerts, children, subtreeArmVerts),
                    chainVertWeight(a, armVerts, children, subtreeArmVerts)
            ));
            discovered = new ArrayList<>(discovered.subList(0, 2));
        }

        if (discovered.size() == 2) {
            WeaponArmChainSpec a = discovered.get(0);
            WeaponArmChainSpec b = discovered.get(1);
            float ax = proximalCameraPos(a, idleCamWorld).x;
            float bx = proximalCameraPos(b, idleCamWorld).x;
            if (ax >= bx) {
                return new WeaponArmRig(withSide(a, true), withSide(b, false));
            } else {
                return new WeaponArmRig(withSide(b, true), withSide(a, false));
            }
        }

        WeaponArmChainSpec single = discovered.get(0);
        Vector3f prox = proximalCameraPos(single, idleCamWorld);
        Vector3f handP = handCameraPos(single, idleCamWorld);
        // Camera space: +X is Right, -X is Left. Forearm angled toward +X from the left means proximal < hand
        boolean isLeft = (prox.x <= 0.0f && handP.x <= 0.08f) || (prox.x < handP.x - 0.04f);
        if (isLeft) {
            return new WeaponArmRig(null, withSide(single, false));
        } else {
            return new WeaponArmRig(withSide(single, true), null);
        }
    }

    private static @Nullable WeaponArmChainSpec findNamedWeaponArmChain(
            List<SourceBone> bones,
            MappedSkeleton mapped,
            boolean rightSide
    ) {
        int upper = mapped.indexOf(rightSide ? ValveBipedBone.R_UPPERARM : ValveBipedBone.L_UPPERARM);
        int forearm = mapped.indexOf(rightSide ? ValveBipedBone.R_FOREARM : ValveBipedBone.L_FOREARM);
        int hand = mapped.indexOf(rightSide ? ValveBipedBone.R_HAND : ValveBipedBone.L_HAND);

        if (upper < 0 || forearm < 0 || hand < 0) {
            // CS:S v_weapon.* / generic fallback: try Upper/Arm -> Forearm/Arm -> Hand
            forearm = forearm >= 0 ? forearm : findNamedSideBone(bones, rightSide, "forearm", "lowerarm", "arm");
            hand = hand >= 0 ? hand : findNamedSideBone(bones, rightSide, "hand", "wrist", null);
            upper = upper >= 0 ? upper : findNamedSideBone(bones, rightSide, "upperarm", null, null);
        }
        if (hand < 0 || forearm < 0 || hand == forearm) {
            return null;
        }
        if (upper == forearm || upper == hand) {
            upper = -1;
        }

        List<Integer> knuckles = new ArrayList<>();
        List<Integer> tips = new ArrayList<>();
        List<List<Integer>> children = buildChildAdjacency(bones);
        for (int c : children.get(hand)) {
            String cleaned = stripWeaponRigPrefixes(bones.get(c).name());
            if (containsWeaponBoneKeyword(cleaned) || cleaned.contains("ulna") || cleaned.contains("wrist")
                    || cleaned.contains("twist")) {
                continue;
            }
            knuckles.add(c);
            int tip = findDeepestDescendant(c, children, new boolean[bones.size()]);
            if (tip >= 0 && tip != c) {
                tips.add(tip);
            }
        }
        return new WeaponArmChainSpec(
                rightSide,
                upper,
                forearm,
                hand,
                toIntArray(knuckles),
                toIntArray(tips),
                false,
                null,
                null,
                null,
                null
        );
    }

    private static @Nullable WeaponArmChainSpec buildRigidClusterSpec(
            LoadedSourceModel weaponModel,
            List<SourceMesh> armMeshes,
            int boneIdx,
            Matrix4f idleBoneCamWorld
    ) {
        SourceBone bone = weaponModel.bones().get(boneIdx);
        Matrix4f invBind = bone.poseToBone();

        record PtPair(Vector3f localPt, float camZ) {
        }
        List<PtPair> pts = new ArrayList<>();
        for (SourceMesh mesh : armMeshes) {
            int vc = mesh.vertexCount();
            float[] pos = mesh.positions();
            int[] bids = mesh.boneIds();
            float[] bw = mesh.boneWeights();
            for (int v = 0; v < vc; v++) {
                if (dominantBoneIndex(v, bids, bw) != boneIdx) {
                    continue;
                }
                int p3 = v * 3;
                if (p3 + 2 >= pos.length) {
                    break;
                }
                Vector3f local = invBind.transformPosition(
                        new Vector3f(pos[p3], pos[p3 + 1], pos[p3 + 2]));
                if (!isFinite(local)) {
                    continue;
                }
                Vector3f cam = idleBoneCamWorld.transformPosition(new Vector3f(local));
                pts.add(new PtPair(local, cam.z));
            }
        }
        if (pts.size() < 24) {
            return null;
        }

        // Camera forward is -Z, so -cam.z ascending sorts back-most (proximal forearm) -> front-most (fingers)
        pts.sort(Comparator.comparingDouble(p -> -p.camZ));
        int n = pts.size();
        int slice = Math.max(2, n / 7);
        Vector3f back15 = new Vector3f();
        for (int i = 0; i < slice; i++) {
            back15.add(pts.get(i).localPt);
        }
        back15.div(slice);

        int qStart = (n * 65) / 100;
        int qEnd = Math.max(qStart + 1, (n * 85) / 100);
        Vector3f q75 = new Vector3f();
        for (int i = qStart; i < qEnd; i++) {
            q75.add(pts.get(i).localPt);
        }
        q75.div(qEnd - qStart);

        Vector3f front15 = new Vector3f();
        for (int i = n - slice; i < n; i++) {
            front15.add(pts.get(i).localPt);
        }
        front15.div(slice);

        if (back15.distance(q75) < 1.0e-3f) {
            return null;
        }

        Vector3f localHand = new Vector3f(q75);
        Vector3f localForearm = new Vector3f(back15).lerp(q75, 0.35f);
        Vector3f localUpper = new Vector3f(back15).fma(0.45f, new Vector3f(back15).sub(q75));
        Vector3f localFinger = new Vector3f(front15);

        return new WeaponArmChainSpec(
                true,
                -1,
                -1,
                boneIdx,
                new int[0],
                new int[0],
                true,
                localUpper,
                localForearm,
                localHand,
                localFinger
        );
    }

    // -------------------------------------------------------------------------
    // Geometric First-Person Arm Retargeting Solver (Camera Space +X R, +Y U, -Z Fwd)
    // -------------------------------------------------------------------------

    private static boolean solveSinglePlayerArm(
            boolean rightSide,
            WeaponArmChainSpec targetChain,
            Matrix4f[] weaponWorld,
            List<SourceBone> pBones,
            PlayerArmChain pChain,
            Vector3f[] pBindPosCam,
            Quaternionf[] pBindRotCam,
            float naturalScale,
            Matrix4f[] outWorld,
            float[] outScales
    ) {
        Vector3f wHand = evalChainPoint(targetChain, targetChain.handBone(), targetChain.localHandPos(), weaponWorld);
        Vector3f wForearm = targetChain.rigidCluster()
                ? evalChainPoint(targetChain, targetChain.handBone(), targetChain.localForearmPos(), weaponWorld)
                : evalChainPoint(targetChain, targetChain.forearmBone(), null, weaponWorld);
        if (wHand == null || wForearm == null) {
            return false;
        }

        Vector3f wUpper = targetChain.rigidCluster()
                ? evalChainPoint(targetChain, targetChain.handBone(), targetChain.localUpperPos(), weaponWorld)
                : (targetChain.upperArmBone() >= 0
                        ? evalChainPoint(targetChain, targetChain.upperArmBone(), null, weaponWorld)
                        : null);

        Vector3f wKnuckles = targetChain.rigidCluster()
                ? evalChainPoint(targetChain, targetChain.handBone(), targetChain.localFingerPos(), weaponWorld)
                : evalAveragePoints(targetChain.fingerKnuckleBones(), weaponWorld);
        Vector3f wTips = targetChain.rigidCluster()
                ? null
                : evalAveragePoints(targetChain.fingerTipBones(), weaponWorld);

        Vector3f tForearmDir = safeDirection(wForearm, wHand);
        if (tForearmDir == null) {
            return false;
        }

        Vector3f tUpperDir = wUpper != null ? safeDirection(wUpper, wForearm) : null;
        if (tUpperDir == null) {
            float sideSign = rightSide ? 1.0f : -1.0f;
            Vector3f fallbackShoulder = new Vector3f(wForearm).add(sideSign * 0.08f, -0.10f, 0.24f);
            tUpperDir = safeDirection(fallbackShoulder, wForearm);
            if (tUpperDir == null) {
                tUpperDir = new Vector3f(0.0f, 0.2f, -0.98f).normalize();
            }
        }

        Vector3f tHandDir = wKnuckles != null ? safeDirection(wHand, wKnuckles) : null;
        if (tHandDir == null) {
            tHandDir = new Vector3f(tForearmDir);
        } else {
            tHandDir = clampDirectionAngle(tForearmDir, tHandDir, MAX_WRIST_BEND_RAD);
        }

        Vector3f tPalmInward = null;
        float curlAngleRad = DEFAULT_GRIP_CURL_RAD;
        if (wKnuckles != null && wTips != null) {
            Vector3f curlVec = new Vector3f(wTips).sub(wKnuckles);
            float curlLen = curlVec.length();
            if (Float.isFinite(curlLen) && curlLen > 1.0e-4f) {
                Vector3f perp = new Vector3f(curlVec).fma(-curlVec.dot(tHandDir), tHandDir);
                float perpLen = perp.length();
                if (Float.isFinite(perpLen) && perpLen >= 0.20f * curlLen) {
                    tPalmInward = perp.div(perpLen);
                    float dot = Math.max(-1.0f, Math.min(1.0f, new Vector3f(curlVec).div(curlLen).dot(tHandDir)));
                    curlAngleRad = Math.min(MAX_CURL_RAD, (float) Math.acos(dot));
                }
            }
        }
        if (tPalmInward == null) {
            Vector3f fallbackInward = rightSide
                    ? new Vector3f(-0.85f, -0.35f, 0.0f)
                    : new Vector3f(0.70f, 0.65f, 0.0f);
            tPalmInward = orthogonalize(fallbackInward, tHandDir);
            curlAngleRad = DEFAULT_GRIP_CURL_RAD;
        }

        float pForearmLen = pBindPosCam[pChain.hand()].distance(pBindPosCam[pChain.forearm()]);
        float pUpperLen = pBindPosCam[pChain.forearm()].distance(pBindPosCam[pChain.upperArm()]);
        if (!Float.isFinite(pForearmLen) || pForearmLen < 1.0e-4f
                || !Float.isFinite(pUpperLen) || pUpperLen < 1.0e-4f) {
            return false;
        }

        float wForearmLen = wHand.distance(wForearm);
        float armScale = clamp(wForearmLen / pForearmLen, naturalScale * 0.70f, naturalScale * 1.40f);

        // Player bind-pose directions & palm frame (in Camera-Bind space)
        Vector3f pBindUpperDir = safeDirection(pBindPosCam[pChain.upperArm()], pBindPosCam[pChain.forearm()]);
        Vector3f pBindForearmDir = safeDirection(pBindPosCam[pChain.forearm()], pBindPosCam[pChain.hand()]);
        if (pBindUpperDir == null || pBindForearmDir == null) {
            return false;
        }

        Vector3f pBindHandFwd = computePlayerBindHandFwd(pChain, pBindPosCam, pBindForearmDir);
        Vector3f pBindThumbSide = computePlayerBindThumbSide(pChain, pBindPosCam, pBindHandFwd);
        Vector3f pBindPalmRaw = rightSide
                ? new Vector3f(pBindThumbSide).cross(pBindHandFwd)
                : new Vector3f(pBindHandFwd).cross(pBindThumbSide);
        Vector3f pBindPalmInward = orthogonalize(pBindPalmRaw, pBindHandFwd);

        Quaternionf qHandAlign = alignOrthonormalFrame(pBindHandFwd, pBindPalmInward, tHandDir, tPalmInward);
        Quaternionf qForearmAlign = alignOrthonormalFrame(
                pBindForearmDir,
                orthogonalize(pBindPalmInward, pBindForearmDir),
                tForearmDir,
                orthogonalize(tPalmInward, tForearmDir)
        );
        Vector3f alignedUpper = qForearmAlign.transform(new Vector3f(pBindUpperDir));
        Quaternionf qUpperAlign = new Quaternionf(safeRotationTo(alignedUpper, tUpperDir))
                .mul(qForearmAlign)
                .normalize();

        // Hand-anchored back-chaining: exact wrist placement & exact bone lengths (zero elbow gaps)
        Vector3f posHand = new Vector3f(wHand);
        Vector3f posForearm = new Vector3f(posHand).fma(-pForearmLen * armScale, tForearmDir);
        Vector3f posUpper = new Vector3f(posForearm).fma(-pUpperLen * armScale, tUpperDir);

        Quaternionf rotHand = new Quaternionf(qHandAlign).mul(pBindRotCam[pChain.hand()]).normalize();
        Quaternionf rotForearm = new Quaternionf(qForearmAlign).mul(pBindRotCam[pChain.forearm()]).normalize();
        Quaternionf rotUpper = new Quaternionf(qUpperAlign).mul(pBindRotCam[pChain.upperArm()]).normalize();

        outWorld[pChain.hand()] = new Matrix4f().translationRotateScale(posHand, rotHand, armScale);
        outScales[pChain.hand()] = armScale;
        outWorld[pChain.forearm()] = new Matrix4f().translationRotateScale(posForearm, rotForearm, armScale);
        outScales[pChain.forearm()] = armScale;
        outWorld[pChain.upperArm()] = new Matrix4f().translationRotateScale(posUpper, rotUpper, armScale);
        outScales[pChain.upperArm()] = armScale;

        if (pChain.clavicle() >= 0) {
            Vector3f bindOffset = new Vector3f(pBindPosCam[pChain.upperArm()])
                    .sub(pBindPosCam[pChain.clavicle()]);
            Vector3f posClav = new Vector3f(posUpper)
                    .sub(qUpperAlign.transform(bindOffset).mul(armScale));
            Quaternionf rotClav = new Quaternionf(qUpperAlign).mul(pBindRotCam[pChain.clavicle()]).normalize();
            outWorld[pChain.clavicle()] = new Matrix4f().translationRotateScale(posClav, rotClav, armScale);
            outScales[pChain.clavicle()] = armScale;
        }

        // Propagate descendants under UpperArm/Forearm/Hand topologically, applying subtle natural curl
        // to non-thumb fingers around the palm curl axis (tHandDir x tPalmInward).
        Vector3f curlAxis = new Vector3f(tHandDir).cross(tPalmInward);
        float curlAxisLenSq = curlAxis.lengthSquared();
        if (Float.isFinite(curlAxisLenSq) && curlAxisLenSq > 1.0e-8f) {
            curlAxis.div((float) Math.sqrt(curlAxisLenSq));
        } else {
            curlAxis.set(0.0f, 1.0f, 0.0f);
        }

        int pCount = pBones.size();
        int[] fingerDepth = computeNonThumbFingerDepth(pBones, pChain.hand(), pChain.thumbBone());
        List<List<Integer>> pChildren = buildChildAdjacency(pBones);
        int rootStart = pChain.clavicle() >= 0 ? pChain.clavicle() : pChain.upperArm();
        propagateArmDescendants(
                rootStart, pBones, pChildren, outWorld, outScales,
                fingerDepth, curlAxis, curlAngleRad
        );
        return true;
    }

    private static void propagateArmDescendants(
            int parentIdx,
            List<SourceBone> pBones,
            List<List<Integer>> pChildren,
            Matrix4f[] outWorld,
            float[] outScales,
            int[] fingerDepth,
            Vector3f curlAxis,
            float curlAngleRad
    ) {
        Matrix4f parentMat = outWorld[parentIdx];
        if (parentMat == null) {
            return;
        }
        float parentScale = outScales[parentIdx] > MIN_SCALE ? outScales[parentIdx] : 1.0f;
        Quaternionf parentRot = extractUnitRotation(parentMat);

        for (int childIdx : pChildren.get(parentIdx)) {
            if (outWorld[childIdx] == null) {
                SourceBone childBone = pBones.get(childIdx);
                int depth = fingerDepth[childIdx];
                if (depth > 0 && curlAngleRad > 1.0e-3f) {
                    float w = switch (depth) {
                        case 1 -> 0.35f;
                        case 2 -> 0.35f;
                        default -> 0.25f;
                    };
                    Vector3f childPos = parentMat.transformPosition(childBone.restPos(), new Vector3f());
                    Quaternionf baseChildRot = new Quaternionf(parentRot)
                            .mul(safeNormalize(childBone.restQuat()))
                            .normalize();
                    Quaternionf qCurl = new Quaternionf().fromAxisAngleRad(curlAxis, w * curlAngleRad);
                    Quaternionf finalRot = new Quaternionf(qCurl).mul(baseChildRot).normalize();
                    outWorld[childIdx] = new Matrix4f().translationRotateScale(childPos, finalRot, parentScale);
                } else {
                    Matrix4f local = new Matrix4f().translationRotate(
                            childBone.restPos(), safeNormalize(childBone.restQuat()));
                    outWorld[childIdx] = new Matrix4f(parentMat).mul(local);
                }
                outScales[childIdx] = parentScale;
            }
            propagateArmDescendants(
                    childIdx, pBones, pChildren, outWorld, outScales,
                    fingerDepth, curlAxis, curlAngleRad
            );
        }
    }

    private static int[] computeNonThumbFingerDepth(List<SourceBone> bones, int handIdx, int thumbBone) {
        int[] depth = new int[bones.size()];
        List<List<Integer>> children = buildChildAdjacency(bones);
        for (int c : children.get(handIdx)) {
            if (c == thumbBone) {
                continue;
            }
            String lower = bones.get(c).name().toLowerCase(Locale.ROOT);
            if (lower.contains("thumb") || lower.contains("finger0")
                    || lower.contains("weapon") || lower.contains("attach")
                    || lower.contains("wrist") || lower.contains("ulna")) {
                continue;
            }
            if (lower.contains("finger") || lower.contains("index") || lower.contains("middle")
                    || lower.contains("ring") || lower.contains("pinky") || lower.contains("little")) {
                markFingerDepth(c, 1, children, depth);
            }
        }
        return depth;
    }

    private static void markFingerDepth(int idx, int d, List<List<Integer>> children, int[] depth) {
        depth[idx] = d;
        for (int c : children.get(idx)) {
            markFingerDepth(c, d + 1, children, depth);
        }
    }

    /**
     * Anchors unmatched torso and shoulder ancestors (clavicles, {@code Spine4}, {@code Spine2},
     * {@code Spine1}, {@code Spine}, {@code Pelvis}) directly behind the solved first-person arm
     * bones using the player's Source bind-pose offsets and the anchors' rotation and scale.
     *
     * <p>Also re-anchors a wildly displaced dummy torso bone (such as a zeroed {@code Bip01_Spine4}
     * placeholder inside a weapon rig) when it sits far beyond the bind-pose shoulder distance from
     * every matched arm bone.
     */
    public static void anchorUnmatchedTorsoAncestors(
            List<SourceBone> pBones,
            @Nullable BitSet includedArmBones,
            Matrix4f[] worldOut,
            @Nullable float[] resolvedScales,
            float fallbackScale
    ) {
        if (pBones == null || pBones.isEmpty() || worldOut == null || worldOut.length < pBones.size()) {
            return;
        }
        int pCount = pBones.size();
        float safeFallbackScale = Float.isFinite(fallbackScale) && fallbackScale > MIN_SCALE
                ? fallbackScale : WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;

        Matrix4f[] bindSrc = solveSourceBindWorld(pBones);
        Vector3f[] bindPos = new Vector3f[pCount];
        Quaternionf[] bindRot = new Quaternionf[pCount];
        for (int i = 0; i < pCount; i++) {
            bindPos[i] = bindSrc[i].getTranslation(new Vector3f());
            bindRot[i] = extractUnitRotation(bindSrc[i]);
        }

        // Collect root bones of the included arm subset(s) (e.g. R_UpperArm, L_UpperArm).
        List<Integer> armRoots = new ArrayList<>(4);
        for (int i = 0; i < pCount; i++) {
            if (worldOut[i] == null || !isFiniteMatrixTranslation(worldOut[i])) {
                continue;
            }
            if (includedArmBones != null && includedArmBones.get(i)) {
                int parent = pBones.get(i).parentIndex();
                if (parent < 0 || parent >= pCount || !includedArmBones.get(parent)
                        || worldOut[parent] == null || !isFiniteMatrixTranslation(worldOut[parent])) {
                    armRoots.add(i);
                }
            }
        }
        if (armRoots.isEmpty()) {
            return;
        }

        // Promote each arm root up through valid already-solved ancestors (e.g. Clavicle, Spine4),
        // stopping before any wildly displaced dummy bone (e.g. zeroed Spine4 in some weapon rigs).
        Set<Integer> effectiveAnchors = new HashSet<>();
        BitSet validSolvedParents = new BitSet(pCount);
        BitSet suspectedDummyParents = new BitSet(pCount);
        for (int root : armRoots) {
            int cur = root;
            BitSet visited = new BitSet(pCount);
            visited.set(cur);
            while (true) {
                int parent = pBones.get(cur).parentIndex();
                if (parent < 0 || parent >= pCount || visited.get(parent)) {
                    break;
                }
                Matrix4f parentMat = worldOut[parent];
                if (parentMat == null || !isFiniteMatrixTranslation(parentMat)) {
                    break;
                }
                float curScale = resolvedScaleOf(cur, worldOut, resolvedScales, safeFallbackScale);
                float expectedDist = bindPos[cur].distance(bindPos[parent]) * curScale;
                float actualDist = worldOut[cur].getTranslation(new Vector3f())
                        .distance(parentMat.getTranslation(new Vector3f()));
                if (expectedDist > 1.0e-4f && actualDist > Math.max(0.25f, expectedDist * 3.0f)) {
                    suspectedDummyParents.set(parent);
                    break;
                }
                validSolvedParents.set(parent);
                visited.set(parent);
                cur = parent;
            }
            effectiveAnchors.add(cur);
        }

        // Re-anchor a suspected dummy parent only if no arm root validated it.
        suspectedDummyParents.andNot(validSolvedParents);
        if (includedArmBones != null) {
            suspectedDummyParents.andNot(includedArmBones);
        }

        // Accumulate implied (position, qDelta, scale) for every unmatched (or dummy) ancestor.
        Vector3f[] posSum = new Vector3f[pCount];
        Quaternionf[] quatRef = new Quaternionf[pCount];
        Quaternionf[] quatSum = new Quaternionf[pCount];
        float[] scaleSum = new float[pCount];
        int[] counts = new int[pCount];

        for (int anchor : effectiveAnchors) {
            Matrix4f anchorMat = worldOut[anchor];
            Vector3f anchorPos = anchorMat.getTranslation(new Vector3f());
            float anchorScale = resolvedScaleOf(anchor, worldOut, resolvedScales, safeFallbackScale);
            Quaternionf qDelta = extractUnitRotation(anchorMat)
                    .mul(new Quaternionf(bindRot[anchor]).conjugate())
                    .normalize();

            BitSet visited = new BitSet(pCount);
            visited.set(anchor);
            int parent = pBones.get(anchor).parentIndex();
            while (parent >= 0 && parent < pCount && !visited.get(parent)) {
                visited.set(parent);
                boolean needsAnchor = worldOut[parent] == null
                        || !isFiniteMatrixTranslation(worldOut[parent])
                        || suspectedDummyParents.get(parent);
                if (needsAnchor) {
                    Vector3f bindOffset = new Vector3f(bindPos[anchor]).sub(bindPos[parent]).mul(anchorScale);
                    Vector3f impliedPos = new Vector3f(anchorPos).sub(qDelta.transform(bindOffset));
                    if (counts[parent] == 0) {
                        posSum[parent] = impliedPos;
                        quatRef[parent] = new Quaternionf(qDelta);
                        quatSum[parent] = new Quaternionf(qDelta);
                        scaleSum[parent] = anchorScale;
                    } else {
                        posSum[parent].add(impliedPos);
                        Quaternionf aligned = new Quaternionf(qDelta);
                        if (quatRef[parent].dot(aligned) < 0.0f) {
                            aligned.x = -aligned.x;
                            aligned.y = -aligned.y;
                            aligned.z = -aligned.z;
                            aligned.w = -aligned.w;
                        }
                        quatSum[parent].x += aligned.x;
                        quatSum[parent].y += aligned.y;
                        quatSum[parent].z += aligned.z;
                        quatSum[parent].w += aligned.w;
                        scaleSum[parent] += anchorScale;
                    }
                    counts[parent]++;
                }
                parent = pBones.get(parent).parentIndex();
            }
        }

        for (int i = 0; i < pCount; i++) {
            int c = counts[i];
            if (c <= 0) {
                continue;
            }
            Vector3f finalPos = posSum[i].div(c);
            float finalScale = scaleSum[i] / c;
            Quaternionf avgDelta = safeNormalize(quatSum[i]);
            Quaternionf finalRot = new Quaternionf(avgDelta).mul(bindRot[i]).normalize();
            worldOut[i] = new Matrix4f().translationRotateScale(finalPos, finalRot, finalScale);
            if (resolvedScales != null && i < resolvedScales.length) {
                resolvedScales[i] = finalScale;
            }
        }
    }

    private static boolean isFiniteMatrixTranslation(Matrix4f mat) {
        return Float.isFinite(mat.m30()) && Float.isFinite(mat.m31()) && Float.isFinite(mat.m32());
    }

    private static float resolvedScaleOf(
            int boneIdx,
            Matrix4f[] worldOut,
            @Nullable float[] resolvedScales,
            float fallbackScale
    ) {
        if (resolvedScales != null && boneIdx >= 0 && boneIdx < resolvedScales.length) {
            float s = resolvedScales[boneIdx];
            if (Float.isFinite(s) && s > MIN_SCALE) {
                return s;
            }
        }
        return extractUniformScale(worldOut[boneIdx], fallbackScale);
    }

    private static float extractUniformScale(@Nullable Matrix4f mat, float fallbackScale) {
        if (mat == null) {
            return fallbackScale;
        }
        float l0 = (float) Math.sqrt(mat.m00() * mat.m00() + mat.m01() * mat.m01() + mat.m02() * mat.m02());
        float l1 = (float) Math.sqrt(mat.m10() * mat.m10() + mat.m11() * mat.m11() + mat.m12() * mat.m12());
        float l2 = (float) Math.sqrt(mat.m20() * mat.m20() + mat.m21() * mat.m21() + mat.m22() * mat.m22());
        float avg = (l0 + l1 + l2) / 3.0f;
        return Float.isFinite(avg) && avg > MIN_SCALE ? avg : fallbackScale;
    }

    private static void resolveRemainingBone(
            int idx,
            List<SourceBone> bones,
            Matrix4f rootBasis,
            Matrix4f[] worldOut,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = bones.get(idx);
        Matrix4f local = new Matrix4f().translationRotate(bone.restPos(), safeNormalize(bone.restQuat()));
        int parent = bone.parentIndex();
        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveRemainingBone(parent, bones, rootBasis, worldOut, state);
            }
            worldOut[idx] = new Matrix4f(worldOut[parent]).mul(local);
        } else {
            worldOut[idx] = new Matrix4f(rootBasis).mul(local);
        }
        state[idx] = 2;
    }

    // -------------------------------------------------------------------------
    // Player Arm Chain & Frame Helpers
    // -------------------------------------------------------------------------

    private static PlayerArmChain resolvePlayerArmChain(
            List<SourceBone> bones,
            MappedSkeleton mapped,
            boolean rightSide
    ) {
        int clavicle = mapped.indexOf(rightSide ? ValveBipedBone.R_CLAVICLE : ValveBipedBone.L_CLAVICLE);
        int upper = mapped.indexOf(rightSide ? ValveBipedBone.R_UPPERARM : ValveBipedBone.L_UPPERARM);
        int forearm = mapped.indexOf(rightSide ? ValveBipedBone.R_FOREARM : ValveBipedBone.L_FOREARM);
        int hand = mapped.indexOf(rightSide ? ValveBipedBone.R_HAND : ValveBipedBone.L_HAND);

        if (upper < 0) {
            upper = findNamedSideBone(bones, rightSide, "upperarm", "arm", null);
        }
        if (forearm < 0) {
            forearm = findNamedSideBone(bones, rightSide, "forearm", "lowerarm", null);
        }
        if (hand < 0) {
            hand = findNamedSideBone(bones, rightSide, "hand", "wrist", null);
        }
        if (upper < 0 || forearm < 0 || hand < 0 || !isDescendant(bones, hand, forearm) || !isDescendant(bones, forearm, upper)) {
            return new PlayerArmChain(-1, -1, -1, -1, List.of(), -1);
        }
        if (clavicle >= 0 && !isDescendant(bones, upper, clavicle)) {
            clavicle = -1;
        }

        List<Integer> knuckles = new ArrayList<>();
        int thumb = -1;
        for (int i = 0; i < bones.size(); i++) {
            if (bones.get(i).parentIndex() != hand) {
                continue;
            }
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if (lower.contains("weapon") || lower.contains("attach") || lower.contains("metacarpal")) {
                continue;
            }
            if (lower.contains("thumb") || lower.contains("finger0")) {
                thumb = i;
            } else if (lower.contains("finger") || lower.contains("index")
                    || lower.contains("middle") || lower.contains("ring")
                    || lower.contains("pinky") || lower.contains("little")) {
                knuckles.add(i);
            }
        }
        return new PlayerArmChain(clavicle, upper, forearm, hand, knuckles, thumb);
    }

    private static Vector3f computePlayerBindHandFwd(
            PlayerArmChain pChain,
            Vector3f[] pBindPosCam,
            Vector3f fallbackForearmDir
    ) {
        if (!pChain.fingerKnuckles().isEmpty()) {
            Vector3f avg = new Vector3f();
            int count = 0;
            for (int fIdx : pChain.fingerKnuckles()) {
                avg.add(pBindPosCam[fIdx]);
                count++;
            }
            if (count > 0) {
                avg.div(count);
                Vector3f dir = safeDirection(pBindPosCam[pChain.hand()], avg);
                if (dir != null) {
                    return dir;
                }
            }
        }
        return new Vector3f(fallbackForearmDir);
    }

    private static Vector3f computePlayerBindThumbSide(
            PlayerArmChain pChain,
            Vector3f[] pBindPosCam,
            Vector3f handFwd
    ) {
        if (pChain.thumbBone() >= 0) {
            Vector3f rel = new Vector3f(pBindPosCam[pChain.thumbBone()]).sub(pBindPosCam[pChain.hand()]);
            if (isFinite(rel) && rel.lengthSquared() > 1.0e-5f) {
                Vector3f orth = new Vector3f(rel).fma(-rel.dot(handFwd), handFwd);
                if (isFinite(orth) && orth.lengthSquared() > 1.0e-6f) {
                    return orth.normalize();
                }
            }
        }
        return orthogonalize(new Vector3f(0.0f, 0.0f, -1.0f), handFwd);
    }

    private static Quaternionf derivePlayerBindToCam(MappedSkeleton mapped, Matrix4f[] bindSrc) {
        Quaternionf zUpToYUp = new Quaternionf().rotateX(-HALF_PI);
        ValveBipedBone[][] pairs = {
                {ValveBipedBone.L_UPPERARM, ValveBipedBone.R_UPPERARM},
                {ValveBipedBone.L_CLAVICLE, ValveBipedBone.R_CLAVICLE},
                {ValveBipedBone.L_FOREARM, ValveBipedBone.R_FOREARM},
                {ValveBipedBone.L_HAND, ValveBipedBone.R_HAND}
        };
        for (ValveBipedBone[] pair : pairs) {
            int l = mapped.indexOf(pair[0]);
            int r = mapped.indexOf(pair[1]);
            if (l >= 0 && r >= 0 && l < bindSrc.length && r < bindSrc.length) {
                Vector3f lrSrc = bindSrc[l].getTranslation(new Vector3f())
                        .sub(bindSrc[r].getTranslation(new Vector3f()));
                if (isFinite(lrSrc) && lrSrc.lengthSquared() > 1.0e-5f) {
                    Vector3f lrYUp = zUpToYUp.transform(lrSrc, new Vector3f());
                    lrYUp.y = 0.0f;
                    float lenSq = lrYUp.x * lrYUp.x + lrYUp.z * lrYUp.z;
                    if (Float.isFinite(lenSq) && lenSq > 1.0e-6f) {
                        // Align Left - Right onto Camera -X (Left) via (cos, sin) = (-lrYUp.x/|v|, -lrYUp.z/|v|)
                        float yaw = (float) Math.atan2(-lrYUp.z, -lrYUp.x);
                        return new Quaternionf().rotateY(yaw).rotateX(-HALF_PI).normalize();
                    }
                }
            }
        }
        return WeaponAnimPlaybackState.computeViewmodelBasis(1.0f).getUnnormalizedRotation(new Quaternionf()).normalize();
    }

    // -------------------------------------------------------------------------
    // Small Utilities & Graph Helpers
    // -------------------------------------------------------------------------

    private static Matrix4f[] evaluateIdleCameraWorld(LoadedSourceModel model) {
        List<SourceBone> bones = model.bones();
        int n = bones.size();
        Vector3f[] localPos = MdlSequencePlayer.allocateBindPositions(model);
        Quaternionf[] localRot = MdlSequencePlayer.allocateBindRotations(model);

        SourceSequence idleSeq = null;
        for (SourceSequence seq : model.sequences()) {
            String lower = seq.name().toLowerCase(Locale.ROOT);
            if (lower.contains("idle") && !seq.frames().isEmpty()) {
                idleSeq = seq;
                break;
            }
        }
        if (idleSeq == null && !model.sequences().isEmpty()) {
            idleSeq = model.sequences().get(0);
        }
        if (idleSeq != null && !idleSeq.frames().isEmpty()) {
            MdlSequencePlayer.sample(model, idleSeq, 0.0f, false, localPos, localRot);
        }

        Matrix4f[] local = new Matrix4f[n];
        for (int i = 0; i < n; i++) {
            local[i] = new Matrix4f().translationRotate(localPos[i], safeNormalize(localRot[i]));
        }
        Matrix4f basis = WeaponAnimPlaybackState.computeViewmodelBasis(1.0f);
        Matrix4f[] world = new Matrix4f[n];
        byte[] state = new byte[n];
        for (int i = 0; i < n; i++) {
            if (state[i] == 0) {
                resolveRemainingBoneWithLocal(i, bones, basis, local, world, state);
            }
        }
        return world;
    }

    private static void resolveRemainingBoneWithLocal(
            int idx,
            List<SourceBone> bones,
            Matrix4f rootBasis,
            Matrix4f[] local,
            Matrix4f[] world,
            byte[] state
    ) {
        state[idx] = 1;
        int parent = bones.get(idx).parentIndex();
        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveRemainingBoneWithLocal(parent, bones, rootBasis, local, world, state);
            }
            world[idx] = new Matrix4f(world[parent]).mul(local[idx]);
        } else {
            world[idx] = new Matrix4f(rootBasis).mul(local[idx]);
        }
        state[idx] = 2;
    }

    private static Matrix4f[] solveSourceBindWorld(List<SourceBone> bones) {
        int n = bones.size();
        Matrix4f[] local = new Matrix4f[n];
        for (int i = 0; i < n; i++) {
            SourceBone b = bones.get(i);
            local[i] = new Matrix4f().translationRotate(b.restPos(), safeNormalize(b.restQuat()));
        }
        Matrix4f[] world = new Matrix4f[n];
        byte[] state = new byte[n];
        Matrix4f identity = new Matrix4f();
        for (int i = 0; i < n; i++) {
            if (state[i] == 0) {
                resolveRemainingBoneWithLocal(i, bones, identity, local, world, state);
            }
        }
        return world;
    }

    private static @Nullable Vector3f evalChainPoint(
            WeaponArmChainSpec chain,
            int boneIdx,
            @Nullable Vector3f localOffset,
            Matrix4f[] world
    ) {
        if (boneIdx < 0 || boneIdx >= world.length || world[boneIdx] == null) {
            return null;
        }
        if (localOffset != null) {
            Vector3f pt = world[boneIdx].transformPosition(localOffset, new Vector3f());
            return isFinite(pt) ? pt : null;
        }
        Vector3f pt = world[boneIdx].getTranslation(new Vector3f());
        return isFinite(pt) ? pt : null;
    }

    private static @Nullable Vector3f evalAveragePoints(int[] boneIndices, Matrix4f[] world) {
        if (boneIndices == null || boneIndices.length == 0) {
            return null;
        }
        Vector3f sum = new Vector3f();
        int count = 0;
        for (int idx : boneIndices) {
            if (idx >= 0 && idx < world.length && world[idx] != null) {
                Vector3f p = world[idx].getTranslation(new Vector3f());
                if (isFinite(p)) {
                    sum.add(p);
                    count++;
                }
            }
        }
        return count > 0 ? sum.div(count) : null;
    }

    private static Vector3f proximalCameraPos(WeaponArmChainSpec spec, Matrix4f[] camWorld) {
        if (spec.rigidCluster()) {
            Vector3f p = evalChainPoint(spec, spec.handBone(), spec.localForearmPos(), camWorld);
            return p != null ? p : new Vector3f();
        }
        int b = spec.upperArmBone() >= 0 ? spec.upperArmBone() : spec.forearmBone();
        return (b >= 0 && b < camWorld.length && camWorld[b] != null)
                ? camWorld[b].getTranslation(new Vector3f())
                : new Vector3f();
    }

    private static Vector3f handCameraPos(WeaponArmChainSpec spec, Matrix4f[] camWorld) {
        Vector3f p = evalChainPoint(spec, spec.handBone(), spec.localHandPos(), camWorld);
        return p != null ? p : new Vector3f();
    }

    private static WeaponArmChainSpec withSide(WeaponArmChainSpec spec, boolean rightSide) {
        if (spec.rightSide() == rightSide) {
            return spec;
        }
        return new WeaponArmChainSpec(
                rightSide,
                spec.upperArmBone(),
                spec.forearmBone(),
                spec.handBone(),
                spec.fingerKnuckleBones(),
                spec.fingerTipBones(),
                spec.rigidCluster(),
                spec.localUpperPos(),
                spec.localForearmPos(),
                spec.localHandPos(),
                spec.localFingerPos()
        );
    }

    private static List<SourceMesh> collectBakedArmMeshes(LoadedSourceModel model, BakedArmMask mask) {
        List<SourceMesh> out = new ArrayList<>();
        out.addAll(mask.excludedMeshes());
        out.addAll(mask.excludedBonesByMesh().keySet());
        return out;
    }

    private static int dominantBoneIndex(int vertIdx, int[] boneIds, float[] weights) {
        int base = vertIdx * 4;
        if (base + 3 >= boneIds.length || base + 3 >= weights.length) {
            return -1;
        }
        int bestId = -1;
        float bestW = 0.0f;
        for (int k = 0; k < 4; k++) {
            float w = weights[base + k];
            int id = boneIds[base + k];
            if (id >= 0 && w > bestW) {
                bestW = w;
                bestId = id;
            }
        }
        return bestId;
    }

    private static List<List<Integer>> buildChildAdjacency(List<SourceBone> bones) {
        List<List<Integer>> children = new ArrayList<>(bones.size());
        for (int i = 0; i < bones.size(); i++) {
            children.add(new ArrayList<>());
        }
        for (int i = 0; i < bones.size(); i++) {
            int p = bones.get(i).parentIndex();
            if (p >= 0 && p < bones.size() && p != i) {
                children.get(p).add(i);
            }
        }
        return children;
    }

    private static void computeSubtreeStats(
            List<SourceBone> bones,
            List<List<Integer>> children,
            int[] armVerts,
            boolean[] isWeaponBodyBone,
            int[] subtreeVerts,
            int[] subtreeDepth
    ) {
        boolean[] visited = new boolean[bones.size()];
        for (int i = 0; i < bones.size(); i++) {
            if (!visited[i]) {
                dfsStats(i, children, armVerts, isWeaponBodyBone, subtreeVerts, subtreeDepth, visited);
            }
        }
    }

    private static void dfsStats(
            int idx,
            List<List<Integer>> children,
            int[] armVerts,
            boolean[] isWeaponBodyBone,
            int[] subtreeVerts,
            int[] subtreeDepth,
            boolean[] visited
    ) {
        visited[idx] = true;
        int sumV = armVerts[idx];
        int maxD = 0;
        for (int c : children.get(idx)) {
            if (!visited[c]) {
                dfsStats(c, children, armVerts, isWeaponBodyBone, subtreeVerts, subtreeDepth, visited);
            }
            if (!isWeaponBodyBone[c]) {
                sumV += subtreeVerts[c];
                maxD = Math.max(maxD, subtreeDepth[c] + 1);
            }
        }
        subtreeVerts[idx] = sumV;
        subtreeDepth[idx] = maxD;
    }

    private static boolean hasAncestorInSet(List<SourceBone> bones, int idx, Set<Integer> set) {
        int cur = bones.get(idx).parentIndex();
        int guard = bones.size();
        while (cur >= 0 && cur < bones.size() && guard-- > 0) {
            if (set.contains(cur)) {
                return true;
            }
            int next = bones.get(cur).parentIndex();
            if (next == cur) {
                break;
            }
            cur = next;
        }
        return false;
    }

    private static boolean childrenParentOtherWeaponOrHub(
            List<SourceBone> bones,
            List<List<Integer>> children,
            int parent,
            int expectedChild,
            boolean[] isWeaponBodyBone,
            Set<Integer> handHubs
    ) {
        for (int c : children.get(parent)) {
            if (c == expectedChild) {
                continue;
            }
            if (isWeaponBodyBone[c] || handHubs.contains(c)) {
                return true;
            }
        }
        return false;
    }

    private static int findDeepestDescendant(int start, List<List<Integer>> children, boolean[] isWeaponBodyBone) {
        int best = start;
        int cur = start;
        for (int hop = 0; hop < 8; hop++) {
            int next = -1;
            for (int c : children.get(cur)) {
                if (!isWeaponBodyBone[c]) {
                    next = c;
                    break;
                }
            }
            if (next < 0) {
                break;
            }
            best = next;
            cur = next;
        }
        return best;
    }

    private static void markSubtree(int idx, List<List<Integer>> children, Set<Integer> out) {
        out.add(idx);
        for (int c : children.get(idx)) {
            if (out.add(c)) {
                markSubtree(c, children, out);
            }
        }
    }

    private static int chainVertWeight(
            WeaponArmChainSpec spec,
            int[] armVerts,
            List<List<Integer>> children,
            int[] subtreeArmVerts
    ) {
        if (spec.rigidCluster()) {
            return armVerts[spec.handBone()];
        }
        int total = subtreeArmVerts[spec.handBone()];
        if (spec.forearmBone() >= 0) {
            total += armVerts[spec.forearmBone()];
        }
        if (spec.upperArmBone() >= 0) {
            total += armVerts[spec.upperArmBone()];
        }
        return total;
    }

    private static int findNamedSideBone(
            List<SourceBone> bones,
            boolean rightSide,
            String kw1,
            @Nullable String kw2,
            @Nullable String kw3
    ) {
        String[] kws = {kw1, kw2, kw3};
        for (String kw : kws) {
            if (kw == null) {
                continue;
            }
            for (int i = 0; i < bones.size(); i++) {
                String cleaned = stripWeaponRigPrefixes(bones.get(i).name());
                if (containsWeaponBoneKeyword(cleaned)) {
                    continue;
                }
                int side = detectBoneSide(cleaned);
                if (((rightSide && side > 0) || (!rightSide && side < 0)) && cleaned.contains(kw)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean isDescendant(List<SourceBone> bones, int childIdx, int ancestorIdx) {
        if (childIdx < 0 || childIdx >= bones.size() || ancestorIdx < 0 || ancestorIdx >= bones.size() || childIdx == ancestorIdx) {
            return false;
        }
        int cur = bones.get(childIdx).parentIndex();
        int guard = bones.size();
        while (cur >= 0 && cur < bones.size() && guard-- > 0) {
            if (cur == ancestorIdx) {
                return true;
            }
            int next = bones.get(cur).parentIndex();
            if (next == cur) {
                break;
            }
            cur = next;
        }
        return false;
    }

    private static int[] toIntArray(List<Integer> list) {
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    private static List<String> tokenizeStem(String stem) {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < stem.length(); i++) {
            char c = stem.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                if (cur.length() > 0) {
                    tokens.add(cur.toString().toLowerCase(Locale.ROOT));
                    cur.setLength(0);
                }
            } else {
                if (i > 0 && Character.isUpperCase(c) && Character.isLowerCase(stem.charAt(i - 1)) && cur.length() > 0) {
                    tokens.add(cur.toString().toLowerCase(Locale.ROOT));
                    cur.setLength(0);
                }
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            tokens.add(cur.toString().toLowerCase(Locale.ROOT));
        }
        return tokens;
    }

    private static String stripTrailingDigits(String token) {
        int end = token.length();
        while (end > 0 && Character.isDigit(token.charAt(end - 1))) {
            end--;
        }
        return end > 0 ? token.substring(0, end) : token;
    }

    private static String buildAppearanceCacheKey(int skin, Map<String, Integer> bodygroups) {
        if (bodygroups.isEmpty()) {
            return Integer.toString(skin);
        }
        return skin + "|" + bodygroups;
    }

    private static Quaternionf alignOrthonormalFrame(
            Vector3f fromPrimary,
            Vector3f fromSecondary,
            Vector3f toPrimary,
            Vector3f toSecondary
    ) {
        Vector3f p1 = new Vector3f(fromPrimary).normalize();
        Vector3f p2 = orthogonalize(fromSecondary, p1);
        Vector3f p3 = new Vector3f(p1).cross(p2).normalize();
        Matrix3f mFrom = new Matrix3f(p1, p2, p3);

        Vector3f t1 = new Vector3f(toPrimary).normalize();
        Vector3f t2 = orthogonalize(toSecondary, t1);
        Vector3f t3 = new Vector3f(t1).cross(t2).normalize();
        Matrix3f mTo = new Matrix3f(t1, t2, t3);

        Matrix3f rot = new Matrix3f(mTo).mul(new Matrix3f(mFrom).transpose());
        return safeNormalize(new Quaternionf().setFromNormalized(rot));
    }

    private static Vector3f clampDirectionAngle(Vector3f refUnit, Vector3f targetUnit, float maxAngleRad) {
        float dot = Math.max(-1.0f, Math.min(1.0f, refUnit.dot(targetUnit)));
        float angle = (float) Math.acos(dot);
        if (!Float.isFinite(angle) || angle <= maxAngleRad || angle < 1.0e-5f) {
            return targetUnit;
        }
        Vector3f axis = new Vector3f(refUnit).cross(targetUnit);
        if (axis.lengthSquared() < 1.0e-8f) {
            return new Vector3f(refUnit);
        }
        axis.normalize();
        return new Quaternionf().fromAxisAngleRad(axis, maxAngleRad)
                .transform(refUnit, new Vector3f())
                .normalize();
    }

    private static Vector3f orthogonalize(Vector3f vec, Vector3f unitAxis) {
        Vector3f out = new Vector3f(vec).fma(-vec.dot(unitAxis), unitAxis);
        if (!isFinite(out) || out.lengthSquared() < 1.0e-6f) {
            Vector3f alt = Math.abs(unitAxis.y) < 0.9f
                    ? new Vector3f(0.0f, 1.0f, 0.0f)
                    : new Vector3f(1.0f, 0.0f, 0.0f);
            out.set(alt).fma(-alt.dot(unitAxis), unitAxis);
        }
        return out.normalize();
    }

    private static @Nullable Vector3f safeDirection(Vector3f from, Vector3f to) {
        if (from == null || to == null) {
            return null;
        }
        Vector3f diff = new Vector3f(to).sub(from);
        if (!isFinite(diff) || diff.lengthSquared() < 1.0e-8f) {
            return null;
        }
        return diff.normalize();
    }

    private static Quaternionf safeRotationTo(Vector3f fromUnit, Vector3f toUnit) {
        if (!isFinite(fromUnit) || !isFinite(toUnit)) {
            return new Quaternionf();
        }
        return safeNormalize(new Quaternionf().rotationTo(fromUnit, toUnit));
    }

    private static Quaternionf extractUnitRotation(Matrix4f mat) {
        if (mat == null) {
            return new Quaternionf();
        }
        Vector3f c0 = new Vector3f(mat.m00(), mat.m01(), mat.m02());
        Vector3f c1 = new Vector3f(mat.m10(), mat.m11(), mat.m12());
        Vector3f c2 = new Vector3f(mat.m20(), mat.m21(), mat.m22());
        float l0 = c0.length();
        float l1 = c1.length();
        float l2 = c2.length();
        if (!Float.isFinite(l0) || !Float.isFinite(l1) || !Float.isFinite(l2)
                || l0 < 1.0e-6f || l1 < 1.0e-6f || l2 < 1.0e-6f) {
            return new Quaternionf();
        }
        c0.div(l0);
        c1.div(l1);
        c2.set(c0).cross(c1);
        if (c2.lengthSquared() < 1.0e-6f) {
            return new Quaternionf();
        }
        c2.normalize();
        c1.set(c2).cross(c0).normalize();
        return safeNormalize(new Quaternionf().setFromNormalized(new Matrix3f(c0, c1, c2)));
    }

    private static Quaternionf safeNormalize(@Nullable Quaternionf q) {
        if (q == null || !Float.isFinite(q.x) || !Float.isFinite(q.y)
                || !Float.isFinite(q.z) || !Float.isFinite(q.w)
                || q.lengthSquared() < 1.0e-10f) {
            return new Quaternionf();
        }
        return new Quaternionf(q).normalize();
    }

    private static boolean isFinite(Vector3f v) {
        return Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z);
    }

    private static float clamp(float val, float min, float max) {
        if (!Float.isFinite(val)) {
            return min;
        }
        return Math.max(min, Math.min(max, val));
    }
}
