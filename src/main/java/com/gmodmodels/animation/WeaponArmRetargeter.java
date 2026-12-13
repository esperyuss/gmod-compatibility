package com.gmodmodels.animation;

import com.gmodmodels.animation.FirstPersonWeaponArms.WeaponArmChainSpec;
import com.gmodmodels.animation.FirstPersonWeaponArms.WeaponArmRig;
import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.common.weapon.WeaponAnimationMap;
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

import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure JOML, 100% server-safe third-person weapon arm retargeting and animated weapon attachment math.
 *
 * <p>Implements bind-normalized skeletal retargeting from Source {@code c_arms} viewmodels onto any
 * ValveBiped / Bip01 / Mixamo playermodel with zero limb-length drift, proper right-handed rotations
 * ({@code det > 0}), YZ-plane sagittal mirroring for left-handed/offhand players, procedural arm
 * pose fallbacks for weapons without {@code c_arms}, animated third-person weapon attachment,
 * hand-local animated weapon poses for vanilla Steve/Alex, and ZYX Euler arm angles for Minecraft's
 * {@code HumanoidModel}.
 */
public final class WeaponArmRetargeter {

    private static final float HALF_PI = (float) (Math.PI / 2.0);
    private static final float MAX_CLAVICLE_ANGLE_RAD = (float) Math.toRadians(25.0);
    private static final float CLAVICLE_DELTA_DAMPING = 0.5f;
    private static final float CLAVICLE_AIM_DAMPING = 0.35f;
    private static final float AIM_YAW_CLAMP_DEG = 45.0f;
    private static final float AIM_YAW_WEIGHT = 0.25f;
    private static final float AIM_PITCH_CLAMP_DEG = 60.0f;
    private static final float AIM_PITCH_WEIGHT = 0.85f;
    private static final float BAKED_ARM_WEIGHT_THRESHOLD = 0.01f;
    private static final float LEAF_PROXY_OFFSET_SQ_MAX = 0.25f;
    private static final float MAX_RANGED_RECOIL_DEG = 12.0f;
    private static final float MAX_ANON_ARM_DELTA_RAD = (float) Math.toRadians(85.0);
    private static final float MAX_ANON_HAND_DELTA_RAD = (float) Math.toRadians(65.0);
    private static final float MAX_PRIMARY_ATTACK_HAND_DELTA_RAD = (float) Math.toRadians(40.0);
    private static final float TIER1_SMALL_FOREARM_DELTA_RAD = (float) Math.toRadians(8.0);

    /**
     * Canonical Source Viewmodel -> Minecraft Character Space ({@code +X Left, +Y Up, +Z Forward}),
     * matching {@link WeaponAnimPlaybackState#computeViewmodelBasis(float)} rotated 180° around Y:
     * {@code +X_src -> +Z_char} forward, {@code +Y_src -> +X_char} left, {@code +Z_src -> +Y_char} up.
     */
    private static final Quaternionf Q_SRC_VM_TO_CHAR = new Quaternionf()
            .rotateY(-HALF_PI)
            .rotateX(-HALF_PI)
            .normalize();

    private static final Map<LoadedSourceModel, AnonymousRigRef> ANON_RIG_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final Pattern VALVE_FINGER_PATTERN = Pattern.compile("finger([0-4])([12])?(?:$|[^0-9])");

    /**
     * Euler angles (radians) in Minecraft {@code ModelPart} ZYX order ({@code Rz * Ry * Rx})
     * for a vanilla {@code HumanoidModel} arm.
     */
    public record VanillaArmAngles(float xRot, float yRot, float zRot, boolean valid) {
        public static final VanillaArmAngles INVALID = new VanillaArmAngles(0.0f, 0.0f, 0.0f, false);
    }

    /**
     * Pair of vanilla {@code HumanoidModel} arm poses: {@code primaryArm} is the weapon-holding arm
     * and {@code secondaryArm} is the optional off-arm.
     */
    public record VanillaArmsPose(VanillaArmAngles primaryArm, VanillaArmAngles secondaryArm) {
        public static final VanillaArmsPose INVALID = new VanillaArmsPose(VanillaArmAngles.INVALID, VanillaArmAngles.INVALID);

        public VanillaArmsPose {
            primaryArm = primaryArm != null ? primaryArm : VanillaArmAngles.INVALID;
            secondaryArm = secondaryArm != null ? secondaryArm : VanillaArmAngles.INVALID;
        }
    }

    private record ArmChain(
            int clavicle,
            int upperArm,
            int forearm,
            int hand,
            Map<Integer, Integer> fingersByKey
    ) {
        boolean isValid() {
            return upperArm >= 0 && forearm >= 0 && hand >= 0;
        }
    }

    private record ProceduralArmDirections(
            Vector3f upperDir,
            Vector3f forearmDir,
            Vector3f handFwd,
            Vector3f handUp,
            @Nullable Vector3f offUpperDir,
            @Nullable Vector3f offForearmDir,
            @Nullable Vector3f offHandFwd,
            @Nullable Vector3f offHandUp
    ) {
        ProceduralArmDirections(
                Vector3f upperDir,
                Vector3f forearmDir,
                @Nullable Vector3f offUpperDir,
                @Nullable Vector3f offForearmDir
        ) {
            this(
                    upperDir,
                    forearmDir,
                    new Vector3f(forearmDir),
                    new Vector3f(0.0f, 1.0f, 0.0f),
                    offUpperDir,
                    offForearmDir,
                    offForearmDir != null ? new Vector3f(offForearmDir) : null,
                    offForearmDir != null ? new Vector3f(0.0f, 1.0f, 0.0f) : null
            );
        }
    }

    private record ArmDirs(
            Vector3f upperDir,
            Vector3f forearmDir,
            Vector3f handDir
    ) {
    }

    private record AnonymousRigRef(
            WeaponArmRig rig,
            @Nullable ArmDirs rightIdle,
            @Nullable ArmDirs leftIdle
    ) {
        static final AnonymousRigRef EMPTY = new AnonymousRigRef(WeaponArmRig.EMPTY, null, null);
    }

    private WeaponArmRetargeter() {
    }

    /**
     * Returns {@code true} if {@code weaponModel} contains at least one connected ValveBiped/Bip01/Mixamo
     * arm chain ({@code UpperArm -> Forearm -> Hand}) suitable for third-person skeletal retargeting.
     */
    public static boolean hasRetargetableArms(@Nullable LoadedSourceModel weaponModel) {
        if (weaponModel == null || weaponModel.bones().isEmpty()) {
            return false;
        }
        List<SourceBone> bones = weaponModel.bones();
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(bones);
        return resolveArmChain(bones, rig, true, true).isValid()
                || resolveArmChain(bones, rig, false, true).isValid();
    }

    /**
     * Returns {@code true} if {@code weaponModel} can drive third-person arm motion either via
     * named ValveBiped/Mixamo chains or via an extracted anonymous {@code v_*} arm rig.
     */
    public static boolean hasThirdPersonArmMotion(@Nullable LoadedSourceModel weaponModel) {
        if (hasRetargetableArms(weaponModel)) {
            return true;
        }
        if (weaponModel == null || weaponModel.bones().isEmpty()) {
            return false;
        }
        return FirstPersonWeaponArms.extractWeaponArmRig(weaponModel, 0, Map.of(), null).hasAnyArm();
    }

    /**
     * Returns {@code true} if any active mesh vertex in {@code weaponModel} is weighted ({@code > 0.01f})
     * to ValveBiped arm, hand, finger, clavicle, or {@code Spine4} bones (detecting legacy {@code v_}
     * viewmodels with baked-in arms while returning {@code false} for modern {@code c_} weapons such as
     * {@code dh2_sword.mdl} whose arm bones have zero skinned vertices).
     */
    public static boolean hasBakedArmMeshes(@Nullable LoadedSourceModel weaponModel) {
        if (weaponModel == null || weaponModel.bones().isEmpty()) {
            return false;
        }
        List<SourceBone> bones = weaponModel.bones();
        BitSet armBones = collectBakedArmCandidateBones(bones);
        if (armBones.isEmpty()) {
            return false;
        }

        List<SourceMesh> activeMeshes = weaponModel.collectActiveMeshes(Map.of());
        List<SourceMaterial> materials = weaponModel.materials();
        for (SourceMesh mesh : activeMeshes) {
            int matIdx = weaponModel.resolveMaterialIndex(0, mesh.materialIndex());
            if (matIdx >= 0 && matIdx < materials.size() && materials.get(matIdx).isInvisible()) {
                continue;
            }
            int vertCount = mesh.vertexCount();
            int[] boneIds = mesh.boneIds();
            float[] weights = mesh.boneWeights();
            for (int v = 0; v < vertCount; v++) {
                int base = v * 4;
                if (base + 3 >= boneIds.length || base + 3 >= weights.length) {
                    break;
                }
                for (int k = 0; k < 4; k++) {
                    float w = weights[base + k];
                    if (w > BAKED_ARM_WEIGHT_THRESHOLD) {
                        int boneId = boneIds[base + k];
                        if (boneId >= 0 && armBones.get(boneId)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Retargets third-person weapon arm animations (from {@code c_arms} or procedural slot fallback)
     * onto a Source playermodel's evaluated {@code basePlayerPose} without mutating the input pose.
     *
     * <p>Preserves exact player limb bone lengths ({@code bone.restPos()} untouched), keeps all output
     * bone transforms proper right-handed ({@code det > 0}), mirrors across the sagittal YZ plane when
     * {@code rightHand == false}, guards disconnected hierarchies, and propagates unmatched child bones
     * (sleeves, twists, accessories) rigidly from their retargeted parents.
     */
    public static ModelPoseResult applyThirdPersonWeaponArms(
            @Nullable LoadedSourceModel playerModel,
            @Nullable ModelPoseResult basePlayerPose,
            @Nullable LoadedSourceModel weaponModel,
            @Nullable WeaponAnimPlaybackState.SourcePose weaponSourcePose,
            boolean rightHand,
            boolean allowOffArm,
            float headYawDeg,
            float headPitchDeg,
            float playerTotalScale
    ) {
        return applyThirdPersonWeaponArms(
                playerModel,
                basePlayerPose,
                weaponModel,
                weaponSourcePose,
                rightHand,
                allowOffArm,
                headYawDeg,
                headPitchDeg,
                playerTotalScale,
                0.0f,
                false
        );
    }

    /**
     * Retargets third-person weapon arm animations (from {@code c_arms}, discovered anonymous
     * {@code v_*} viewmodel arm rigs, or ranged/melee procedural slot fallbacks) onto a Source
     * playermodel's evaluated {@code basePlayerPose} without mutating the input pose.
     *
     * <p>Honors {@code playerYawOffsetDeg} so bind poses match rotated playermodels, applies
     * two-axis orthonormal frame alignment on hands/forearms for upright weapon orientation, and
     * adds smooth ranged recoil kick during {@code PRIMARY_ATTACK} / {@code CROUCH_ATTACK}.
     */
    public static ModelPoseResult applyThirdPersonWeaponArms(
            @Nullable LoadedSourceModel playerModel,
            @Nullable ModelPoseResult basePlayerPose,
            @Nullable LoadedSourceModel weaponModel,
            @Nullable WeaponAnimPlaybackState.SourcePose weaponSourcePose,
            boolean rightHand,
            boolean allowOffArm,
            float headYawDeg,
            float headPitchDeg,
            float playerTotalScale,
            float playerYawOffsetDeg,
            boolean rangedWeapon
    ) {
        if (playerModel == null || basePlayerPose == null
                || playerModel.bones().isEmpty()
                || basePlayerPose.worldBoneMatrices().length == 0) {
            return basePlayerPose;
        }

        List<SourceBone> pBones = playerModel.bones();
        int pCount = pBones.size();
        if (basePlayerPose.worldBoneMatrices().length < pCount
                || basePlayerPose.skinningMatrices().length < pCount) {
            return basePlayerPose;
        }

        MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(pBones);
        ArmChain pPrimary = resolveArmChain(pBones, pRig, rightHand, false);
        ArmChain pSecondary = allowOffArm ? resolveArmChain(pBones, pRig, !rightHand, false) : emptyChain();
        if (!pPrimary.isValid() && !pSecondary.isValid()) {
            return basePlayerPose;
        }

        // Compute player bind pose in MC Character Space (+X Left, +Y Up, +Z Forward) at unit scale
        float safeYawOff = Float.isFinite(playerYawOffsetDeg) ? playerYawOffsetDeg : 0.0f;
        Quaternionf pRootRot = new Quaternionf()
                .rotateY((float) Math.toRadians(playerModel.rootYawOffsetDeg() - safeYawOff))
                .rotateX(-HALF_PI);
        Vector3f[] pBindPosChar = new Vector3f[pCount];
        Quaternionf[] pBindRotChar = new Quaternionf[pCount];
        solveBindPoseChar(pBones, pRootRot, pBindPosChar, pBindRotChar);

        Quaternionf qAim = computeAimOverlay(headYawDeg, headPitchDeg);
        WeaponAnimSlot slot = weaponSourcePose != null && weaponSourcePose.slot() != null
                ? weaponSourcePose.slot()
                : WeaponAnimSlot.IDLE;
        float normTime = weaponSourcePose != null ? weaponSourcePose.normalizedTime() : 0.0f;
        Quaternionf[] targetWorldRot = new Quaternionf[pCount];

        boolean hasNamedSourcePose = weaponModel != null
                && weaponSourcePose != null
                && !weaponModel.bones().isEmpty()
                && weaponSourcePose.sourceBoneMatrices().length >= weaponModel.bones().size()
                && hasRetargetableArms(weaponModel);

        if (hasNamedSourcePose) {
            List<SourceBone> wBones = weaponModel.bones();
            int wCount = wBones.size();
            MappedSkeleton wRig = ValveBipedMapper.mapSkeleton(wBones);

            Matrix4f[] wBindSrc = solveSourceBindWorld(wBones);
            Quaternionf qVmBindToChar = deriveVmBindToChar(wRig, wBindSrc);
            Quaternionf qVmAnimToChar = deriveVmAnimToChar(wRig, wBindSrc, weaponSourcePose.sourceBoneMatrices(), qVmBindToChar);

            Vector3f[] wBindPosChar = new Vector3f[wCount];
            Quaternionf[] wBindRotChar = new Quaternionf[wCount];
            Quaternionf[] wAnimRotChar = new Quaternionf[wCount];
            for (int i = 0; i < wCount; i++) {
                Vector3f bp = wBindSrc[i].getTranslation(new Vector3f());
                wBindPosChar[i] = qVmBindToChar.transform(bp, new Vector3f());
                wBindRotChar[i] = new Quaternionf(qVmBindToChar).mul(extractUnitRotation(wBindSrc[i])).normalize();

                Matrix4f animMat = weaponSourcePose.sourceBoneMatrices()[i];
                Quaternionf animSrcRot = animMat != null ? extractUnitRotation(animMat) : extractUnitRotation(wBindSrc[i]);
                wAnimRotChar[i] = new Quaternionf(qVmAnimToChar).mul(animSrcRot).normalize();
            }

            ArmChain wRight = resolveArmChain(wBones, wRig, true, true);
            ArmChain wLeft = resolveArmChain(wBones, wRig, false, true);

            // Weapon's primary authored arm is normally right; fall back to left if weapon only defines left arm
            boolean sourcePrimaryIsRight = wRight.isValid();
            ArmChain wPrimary = sourcePrimaryIsRight ? wRight : wLeft;
            ArmChain wSecondary = sourcePrimaryIsRight ? wLeft : wRight;

            Quaternionf effectiveAim = qAim;
            if (rangedWeapon && (slot == WeaponAnimSlot.PRIMARY_ATTACK || slot == WeaponAnimSlot.CROUCH_ATTACK)) {
                Quaternionf fDelta = computeSourceDelta(
                        wBindRotChar[wPrimary.forearm()], wAnimRotChar[wPrimary.forearm()], false
                );
                if (quaternionAngleRad(fDelta) < TIER1_SMALL_FOREARM_DELTA_RAD) {
                    Quaternionf qSubtleRecoil = computeRangedRecoilOverlay(true, slot, normTime, 0.5f);
                    effectiveAim = new Quaternionf(qAim).mul(qSubtleRecoil).normalize();
                }
            }

            if (pPrimary.isValid() && wPrimary.isValid()) {
                boolean mirrorPrimary = (sourcePrimaryIsRight != rightHand);
                retargetArmChain(
                        pPrimary, wPrimary,
                        pBindPosChar, pBindRotChar,
                        wBindPosChar, wBindRotChar, wAnimRotChar,
                        effectiveAim, mirrorPrimary, targetWorldRot
                );
            }
            if (allowOffArm && pSecondary.isValid() && wSecondary.isValid()) {
                boolean mirrorSecondary = (sourcePrimaryIsRight != rightHand);
                retargetArmChain(
                        pSecondary, wSecondary,
                        pBindPosChar, pBindRotChar,
                        wBindPosChar, wBindRotChar, wAnimRotChar,
                        effectiveAim, mirrorSecondary, targetWorldRot
                );
            }
        } else {
            AnonymousRigRef anonRef = (weaponModel != null
                    && weaponSourcePose != null
                    && !weaponModel.bones().isEmpty()
                    && weaponSourcePose.sourceBoneMatrices().length >= weaponModel.bones().size())
                    ? getAnonymousRigRef(weaponModel)
                    : AnonymousRigRef.EMPTY;

            Quaternionf qRecoil = computeRangedRecoilOverlay(rangedWeapon, slot, normTime, 1.0f);
            Quaternionf qAimAndRecoil = new Quaternionf(qAim).mul(qRecoil).normalize();

            if (anonRef.rig().hasAnyArm()) {
                applyAnonymousWeaponArmPose(
                        pBones,
                        pPrimary,
                        pSecondary,
                        pBindPosChar,
                        pBindRotChar,
                        anonRef,
                        weaponSourcePose.sourceBoneMatrices(),
                        rightHand,
                        allowOffArm,
                        rangedWeapon,
                        slot,
                        normTime,
                        qAimAndRecoil,
                        targetWorldRot
                );
            } else {
                // Procedural 3rd-person weapon arm poses driven by WeaponAnimSlot (ranged vs melee)
                ProceduralArmDirections dirs = rangedWeapon
                        ? proceduralRangedDirectionsForSlot(slot, normTime)
                        : proceduralDirectionsForSlot(slot);

                if (pPrimary.isValid()) {
                    applyProceduralArmChain(
                            pBones, pPrimary, rightHand,
                            pBindPosChar, pBindRotChar,
                            dirs.upperDir(), dirs.forearmDir(), dirs.handFwd(), dirs.handUp(),
                            qAimAndRecoil, !rightHand, targetWorldRot
                    );
                }
                if (allowOffArm && pSecondary.isValid() && dirs.offUpperDir() != null && dirs.offForearmDir() != null) {
                    applyProceduralArmChain(
                            pBones, pSecondary, !rightHand,
                            pBindPosChar, pBindRotChar,
                            dirs.offUpperDir(), dirs.offForearmDir(),
                            dirs.offHandFwd() != null ? dirs.offHandFwd() : dirs.offForearmDir(),
                            dirs.offHandUp() != null ? dirs.offHandUp() : new Vector3f(0.0f, 1.0f, 0.0f),
                            qAimAndRecoil, !rightHand, targetWorldRot
                    );
                }
            }
        }

        return rebuildPoseTopologically(pBones, basePlayerPose, targetWorldRot, playerTotalScale);
    }

    /**
     * Computes an animated third-person weapon pose locked to the player's retargeted hand bone
     * (enabling live folding/unfolding blade animations such as {@code dh2_draw}/{@code dh2_holster}
     * in third person).
     *
     * <p>Returns {@code null} if {@code weaponModel} has baked arm meshes (legacy {@code v_} model),
     * lacks its Source hand anchor bone ({@code ValveBiped.Bip01_R_Hand}), or the player lacks the
     * target hand bone — signaling the caller to fall back to paired {@code w_} worldmodel rendering.
     *
     * <p>When {@code rightHand == false}, all bone matrices keep strictly positive determinant
     * ({@code det > 0}) around the mirrored hand position {@code (-hx, hy, hz)} with pre-mirrored aim
     * rotation so the caller can wrap the draw call in {@code poseStack.scale(-1, 1, 1)} for automatic
     * {@code GL_FRONT_FACE} winding reversal.
     */
    public static @Nullable ModelPoseResult buildThirdPersonAnimatedWeaponPose(
            @Nullable LoadedSourceModel weaponModel,
            @Nullable WeaponAnimPlaybackState.SourcePose weaponSourcePose,
            @Nullable LoadedSourceModel playerModel,
            @Nullable ModelPoseResult retargetedPlayerPose,
            boolean rightHand,
            float headYawDeg,
            float headPitchDeg,
            float worldmodelScale,
            float playerAppearanceScale
    ) {
        if (weaponModel == null || weaponSourcePose == null || playerModel == null || retargetedPlayerPose == null) {
            return null;
        }
        List<SourceBone> wBones = weaponModel.bones();
        Matrix4f[] sourceBones = weaponSourcePose.sourceBoneMatrices();
        if (wBones.isEmpty() || sourceBones.length < wBones.size()) {
            return null;
        }
        if (hasBakedArmMeshes(weaponModel)) {
            return null;
        }

        MappedSkeleton wRig = ValveBipedMapper.mapSkeleton(wBones);
        int wHandIdx = findWeaponHandAnchor(wBones, wRig);
        if (wHandIdx < 0 || wHandIdx >= sourceBones.length || sourceBones[wHandIdx] == null) {
            return null;
        }

        List<SourceBone> pBones = playerModel.bones();
        Matrix4f[] pWorld = retargetedPlayerPose.worldBoneMatrices();
        if (pBones.isEmpty() || pWorld.length == 0) {
            return null;
        }
        MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(pBones);
        int pHandIdx = pRig.indexOf(rightHand ? ValveBipedBone.R_HAND : ValveBipedBone.L_HAND);
        if (pHandIdx < 0 || pHandIdx >= pWorld.length || pWorld[pHandIdx] == null) {
            return null;
        }

        Matrix4f wHandMat = sourceBones[wHandIdx];
        Matrix4f invWHand = safeInvert(wHandMat);
        if (invWHand == null) {
            return null;
        }

        Matrix4f[] wBindSrc = solveSourceBindWorld(wBones);
        Quaternionf qVmBindToChar = deriveVmBindToChar(wRig, wBindSrc);
        Quaternionf qVmAnimToChar = deriveVmAnimToChar(wRig, wBindSrc, sourceBones, qVmBindToChar);
        Quaternionf qAim = computeAimOverlay(headYawDeg, headPitchDeg);
        Quaternionf qVmHandSrc = extractUnitRotation(wHandMat);

        Vector3f pHandPos = pWorld[pHandIdx].getTranslation(new Vector3f());
        if (!isFinite(pHandPos)) {
            return null;
        }

        float safeWmScale = Float.isFinite(worldmodelScale) && worldmodelScale > 0.0f ? worldmodelScale : 1.0f;
        float safePlayerScale = Float.isFinite(playerAppearanceScale) && playerAppearanceScale > 0.0f ? playerAppearanceScale : 1.0f;
        float finalScale = WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS * safeWmScale * safePlayerScale;

        Vector3f attachPos = rightHand
                ? new Vector3f(pHandPos)
                : new Vector3f(-pHandPos.x, pHandPos.y, pHandPos.z);
        Quaternionf effectiveAim = rightHand ? qAim : mirrorX(qAim);
        Quaternionf attachRot = new Quaternionf(effectiveAim)
                .mul(qVmAnimToChar)
                .mul(qVmHandSrc)
                .normalize();

        Matrix4f mAttach = new Matrix4f().translationRotateScale(attachPos, attachRot, finalScale);
        Matrix4f attachMulInvHand = new Matrix4f(mAttach).mul(invWHand);

        int count = wBones.size();
        Matrix4f[] worldOut = new Matrix4f[count];
        Matrix4f[] skinningOut = new Matrix4f[count];
        for (int b = 0; b < count; b++) {
            Matrix4f srcMat = sourceBones[b] != null ? sourceBones[b] : wBindSrc[b];
            worldOut[b] = new Matrix4f(attachMulInvHand).mul(srcMat);
            skinningOut[b] = new Matrix4f(worldOut[b]).mul(wBones.get(b).poseToBone());
        }
        return new ModelPoseResult(skinningOut, worldOut, Map.of());
    }

    /**
     * Computes a hand-local animated weapon pose
     * {@code S(0.0254f * worldmodelScale) * inv(W_vm_src[R_Hand]) * W_vm_src[b]} for rendering
     * live animated folding weapons in vanilla Steve/Alex third-person hands.
     *
     * <p>Returns {@code null} if {@code weaponModel} has baked arm meshes or lacks {@code R_Hand}.
     */
    public static @Nullable ModelPoseResult buildVanillaHandLocalWeaponPose(
            @Nullable LoadedSourceModel weaponModel,
            @Nullable WeaponAnimPlaybackState.SourcePose weaponSourcePose,
            boolean rightHand,
            float worldmodelScale
    ) {
        if (weaponModel == null || weaponSourcePose == null) {
            return null;
        }
        List<SourceBone> wBones = weaponModel.bones();
        Matrix4f[] sourceBones = weaponSourcePose.sourceBoneMatrices();
        if (wBones.isEmpty() || sourceBones.length < wBones.size()) {
            return null;
        }
        if (hasBakedArmMeshes(weaponModel)) {
            return null;
        }

        MappedSkeleton wRig = ValveBipedMapper.mapSkeleton(wBones);
        int wHandIdx = findWeaponHandAnchor(wBones, wRig);
        if (wHandIdx < 0 || wHandIdx >= sourceBones.length || sourceBones[wHandIdx] == null) {
            return null;
        }

        Matrix4f invWHand = safeInvert(sourceBones[wHandIdx]);
        if (invWHand == null) {
            return null;
        }

        float safeWmScale = Float.isFinite(worldmodelScale) && worldmodelScale > 0.0f ? worldmodelScale : 1.0f;
        float scale = WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS * safeWmScale;
        Matrix4f prefix = new Matrix4f().scaling(scale).mul(invWHand);

        int count = wBones.size();
        Matrix4f[] worldOut = new Matrix4f[count];
        Matrix4f[] skinningOut = new Matrix4f[count];
        for (int b = 0; b < count; b++) {
            Matrix4f srcMat = sourceBones[b] != null ? sourceBones[b] : new Matrix4f();
            worldOut[b] = new Matrix4f(prefix).mul(srcMat);
            skinningOut[b] = new Matrix4f(worldOut[b]).mul(wBones.get(b).poseToBone());
        }
        return new ModelPoseResult(skinningOut, worldOut, Map.of());
    }

    /**
     * Computes Minecraft {@code HumanoidModel} arm Euler angles ({@code xRot, yRot, zRot} in ZYX order)
     * for vanilla Steve/Alex players holding a GMod weapon.
     *
     * <p>Extracts the Character-Space {@code Shoulder -> Hand} chord direction from {@code weaponSourcePose}
     * (or falls back to procedural {@link WeaponAnimSlot} poses when the weapon lacks {@code c_arms}),
     * applies sagittal mirroring when {@code rightHand == false} and head pitch aim overlay, maps
     * Character Space to {@code ModelPart} space via {@code (mx = d.x, my = -d.y, mz = -d.z)},
     * builds a proper orthonormal basis with {@code +Y = dMp}, and decomposes with
     * {@link Matrix3f#getEulerAnglesZYX(Vector3f)} to avoid {@code y = ±180°} gimbal flips.
     */
    public static VanillaArmsPose computeVanillaArmsPose(
            @Nullable LoadedSourceModel weaponModel,
            @Nullable WeaponAnimPlaybackState.SourcePose weaponSourcePose,
            boolean rightHand,
            boolean allowOffArm,
            float headPitchDeg
    ) {
        return computeVanillaArmsPose(
                weaponModel,
                weaponSourcePose,
                rightHand,
                allowOffArm,
                headPitchDeg,
                false
        );
    }

    /**
     * Computes Minecraft {@code HumanoidModel} arm Euler angles ({@code xRot, yRot, zRot} in ZYX order)
     * for vanilla Steve/Alex players holding a GMod weapon (supporting named {@code c_arms},
     * discovered anonymous {@code v_*} arm rigs, and ranged/melee procedural stances with recoil).
     */
    public static VanillaArmsPose computeVanillaArmsPose(
            @Nullable LoadedSourceModel weaponModel,
            @Nullable WeaponAnimPlaybackState.SourcePose weaponSourcePose,
            boolean rightHand,
            boolean allowOffArm,
            float headPitchDeg,
            boolean rangedWeapon
    ) {
        float pitchRad = computeClampedAimPitchRad(headPitchDeg);
        Quaternionf qPitch = new Quaternionf().rotateX(pitchRad);

        WeaponAnimSlot slot = weaponSourcePose != null && weaponSourcePose.slot() != null
                ? weaponSourcePose.slot()
                : WeaponAnimSlot.IDLE;
        float normTime = weaponSourcePose != null ? weaponSourcePose.normalizedTime() : 0.0f;

        boolean hasNamedSourcePose = weaponModel != null
                && weaponSourcePose != null
                && !weaponModel.bones().isEmpty()
                && weaponSourcePose.sourceBoneMatrices().length >= weaponModel.bones().size()
                && hasRetargetableArms(weaponModel);

        if (hasNamedSourcePose) {
            List<SourceBone> wBones = weaponModel.bones();
            Matrix4f[] sourceBones = weaponSourcePose.sourceBoneMatrices();
            MappedSkeleton wRig = ValveBipedMapper.mapSkeleton(wBones);

            Matrix4f[] wBindSrc = solveSourceBindWorld(wBones);
            Quaternionf qVmBindToChar = deriveVmBindToChar(wRig, wBindSrc);
            Quaternionf qVmAnimToChar = deriveVmAnimToChar(wRig, wBindSrc, sourceBones, qVmBindToChar);

            ArmChain wRight = resolveArmChain(wBones, wRig, true, true);
            ArmChain wLeft = resolveArmChain(wBones, wRig, false, true);
            boolean sourcePrimaryIsRight = wRight.isValid();
            ArmChain wPrimary = sourcePrimaryIsRight ? wRight : wLeft;
            ArmChain wSecondary = sourcePrimaryIsRight ? wLeft : wRight;
            boolean mirror = (sourcePrimaryIsRight != rightHand);

            Quaternionf qEffPitch = qPitch;
            if (rangedWeapon && (slot == WeaponAnimSlot.PRIMARY_ATTACK || slot == WeaponAnimSlot.CROUCH_ATTACK)) {
                Quaternionf qBindFore = new Quaternionf(qVmBindToChar)
                        .mul(extractUnitRotation(wBindSrc[wPrimary.forearm()])).normalize();
                Quaternionf qAnimFore = new Quaternionf(qVmAnimToChar)
                        .mul(extractUnitRotation(sourceBones[wPrimary.forearm()])).normalize();
                Quaternionf fDelta = computeSourceDelta(qBindFore, qAnimFore, false);
                if (quaternionAngleRad(fDelta) < TIER1_SMALL_FOREARM_DELTA_RAD) {
                    Quaternionf qSubtleRecoil = computeRangedRecoilOverlay(true, slot, normTime, 0.5f);
                    qEffPitch = new Quaternionf(qPitch).mul(qSubtleRecoil).normalize();
                }
            }

            VanillaArmAngles primary = computeVanillaArmFromChain(wPrimary, sourceBones, qVmAnimToChar, qEffPitch, mirror);
            VanillaArmAngles secondary = (allowOffArm && wSecondary.isValid())
                    ? computeVanillaArmFromChain(wSecondary, sourceBones, qVmAnimToChar, qEffPitch, mirror)
                    : VanillaArmAngles.INVALID;
            return new VanillaArmsPose(primary, secondary);
        }

        AnonymousRigRef anonRef = (weaponModel != null
                && weaponSourcePose != null
                && !weaponModel.bones().isEmpty()
                && weaponSourcePose.sourceBoneMatrices().length >= weaponModel.bones().size())
                ? getAnonymousRigRef(weaponModel)
                : AnonymousRigRef.EMPTY;

        Quaternionf qRecoil = computeRangedRecoilOverlay(rangedWeapon, slot, normTime, 1.0f);
        Quaternionf qPitchAndRecoil = new Quaternionf(qPitch).mul(qRecoil).normalize();

        if (anonRef.rig().hasAnyArm()) {
            return computeVanillaAnonymousArmsPose(
                    anonRef,
                    weaponSourcePose.sourceBoneMatrices(),
                    rightHand,
                    allowOffArm,
                    rangedWeapon,
                    slot,
                    normTime,
                    qPitchAndRecoil
            );
        }

        // Procedural fallback for weapons without c_arms or discovered arm chains
        ProceduralArmDirections dirs = rangedWeapon
                ? proceduralRangedDirectionsForSlot(slot, normTime)
                : proceduralDirectionsForSlot(slot);

        // Combine upper + forearm procedural directions into an effective Shoulder->Hand chord
        Vector3f primaryChord = new Vector3f(dirs.upperDir()).normalize()
                .add(new Vector3f(dirs.forearmDir()).normalize());
        if (primaryChord.lengthSquared() < 1.0e-6f) {
            primaryChord.set(0.0f, -0.35f, 0.94f);
        } else {
            primaryChord.normalize();
        }
        if (!rightHand) {
            mirrorXInPlace(primaryChord);
        }
        qPitchAndRecoil.transform(primaryChord);
        VanillaArmAngles primary = directionCharToVanillaAngles(primaryChord);

        VanillaArmAngles secondary = VanillaArmAngles.INVALID;
        if (allowOffArm && dirs.offUpperDir() != null && dirs.offForearmDir() != null) {
            Vector3f offChord = new Vector3f(dirs.offUpperDir()).normalize()
                    .add(new Vector3f(dirs.offForearmDir()).normalize());
            if (offChord.lengthSquared() >= 1.0e-6f) {
                offChord.normalize();
                if (!rightHand) {
                    mirrorXInPlace(offChord);
                }
                qPitchAndRecoil.transform(offChord);
                secondary = directionCharToVanillaAngles(offChord);
            }
        }
        return new VanillaArmsPose(primary, secondary);
    }

    // -------------------------------------------------------------------------
    // Core Bind-Normalized Retargeting Helpers
    // -------------------------------------------------------------------------

    private static void retargetArmChain(
            ArmChain target,
            ArmChain source,
            Vector3f[] pBindPosChar,
            Quaternionf[] pBindRotChar,
            Vector3f[] wBindPosChar,
            Quaternionf[] wBindRotChar,
            Quaternionf[] wAnimRotChar,
            Quaternionf qAim,
            boolean mirror,
            Quaternionf[] outTargetWorldRot
    ) {
        // 1. Clavicle (optional, damped 0.5 and clamped <= 25 deg so shoulders shrug without caving into chest)
        if (target.clavicle() >= 0 && source.clavicle() >= 0) {
            Quaternionf qAlignClav = computeAlignQuat(
                    pBindPosChar[target.clavicle()], pBindPosChar[target.upperArm()],
                    wBindPosChar[source.clavicle()], wBindPosChar[source.upperArm()],
                    mirror, new Quaternionf()
            );
            qAlignClav = clampQuaternionAngle(qAlignClav, MAX_CLAVICLE_ANGLE_RAD);

            Quaternionf deltaClav = computeSourceDelta(
                    wBindRotChar[source.clavicle()], wAnimRotChar[source.clavicle()], mirror
            );
            deltaClav = dampAndClamp(deltaClav, CLAVICLE_DELTA_DAMPING, MAX_CLAVICLE_ANGLE_RAD);
            Quaternionf aimClav = dampAndClamp(qAim, CLAVICLE_AIM_DAMPING, MAX_CLAVICLE_ANGLE_RAD);

            outTargetWorldRot[target.clavicle()] = new Quaternionf(aimClav)
                    .mul(deltaClav)
                    .mul(qAlignClav)
                    .mul(pBindRotChar[target.clavicle()])
                    .normalize();
        }

        // 2. UpperArm (aligned via UpperArm -> Forearm)
        Quaternionf qAlignUpper = computeAlignQuat(
                pBindPosChar[target.upperArm()], pBindPosChar[target.forearm()],
                wBindPosChar[source.upperArm()], wBindPosChar[source.forearm()],
                mirror, new Quaternionf()
        );
        Quaternionf deltaUpper = computeSourceDelta(
                wBindRotChar[source.upperArm()], wAnimRotChar[source.upperArm()], mirror
        );
        outTargetWorldRot[target.upperArm()] = new Quaternionf(qAim)
                .mul(deltaUpper)
                .mul(qAlignUpper)
                .mul(pBindRotChar[target.upperArm()])
                .normalize();

        // 3. Forearm (aligned via Forearm -> Hand)
        Quaternionf qAlignForearm = computeAlignQuat(
                pBindPosChar[target.forearm()], pBindPosChar[target.hand()],
                wBindPosChar[source.forearm()], wBindPosChar[source.hand()],
                mirror, qAlignUpper
        );
        Quaternionf deltaForearm = computeSourceDelta(
                wBindRotChar[source.forearm()], wAnimRotChar[source.forearm()], mirror
        );
        outTargetWorldRot[target.forearm()] = new Quaternionf(qAim)
                .mul(deltaForearm)
                .mul(qAlignForearm)
                .mul(pBindRotChar[target.forearm()])
                .normalize();

        // 4. Hand (aligned via Hand -> middle/avg finger if both skeletons have fingers, else reuses Forearm's qAlign)
        Quaternionf qAlignHand = computeHandAlignQuat(
                target, source, pBindPosChar, wBindPosChar, mirror, qAlignForearm
        );
        Quaternionf deltaHand = computeSourceDelta(
                wBindRotChar[source.hand()], wAnimRotChar[source.hand()], mirror
        );
        outTargetWorldRot[target.hand()] = new Quaternionf(qAim)
                .mul(deltaHand)
                .mul(qAlignHand)
                .mul(pBindRotChar[target.hand()])
                .normalize();

        // 5. Fingers (Finger0..4, segments 0/1/2)
        if (!target.fingersByKey().isEmpty() && !source.fingersByKey().isEmpty()) {
            for (Map.Entry<Integer, Integer> entry : target.fingersByKey().entrySet()) {
                int fingerKey = entry.getKey();
                int tFingerIdx = entry.getValue();
                Integer sFingerIdx = source.fingersByKey().get(fingerKey);
                if (sFingerIdx == null || sFingerIdx < 0 || sFingerIdx >= wAnimRotChar.length) {
                    continue;
                }
                Quaternionf deltaFinger = computeSourceDelta(
                        wBindRotChar[sFingerIdx], wAnimRotChar[sFingerIdx], mirror
                );
                outTargetWorldRot[tFingerIdx] = new Quaternionf(qAim)
                        .mul(deltaFinger)
                        .mul(qAlignHand)
                        .mul(pBindRotChar[tFingerIdx])
                        .normalize();
            }
        }
    }

    private static void applyProceduralArmChain(
            List<SourceBone> pBones,
            ArmChain target,
            boolean targetIsRightArmBone,
            Vector3f[] pBindPosChar,
            Quaternionf[] pBindRotChar,
            Vector3f desiredUpperDirRight,
            Vector3f desiredForearmDirRight,
            Vector3f desiredHandFwdRight,
            Vector3f desiredHandUpRight,
            Quaternionf qAimAndRecoil,
            boolean mirror,
            Quaternionf[] outTargetWorldRot
    ) {
        Vector3f targetUpperDir = new Vector3f(desiredUpperDirRight);
        Vector3f targetForearmDir = new Vector3f(desiredForearmDirRight);
        Vector3f targetHandFwd = new Vector3f(desiredHandFwdRight);
        Vector3f targetHandUp = new Vector3f(desiredHandUpRight);
        if (mirror) {
            mirrorXInPlace(targetUpperDir);
            mirrorXInPlace(targetForearmDir);
            mirrorXInPlace(targetHandFwd);
            mirrorXInPlace(targetHandUp);
        }
        applyDirectionalArmChain(
                pBones,
                target,
                targetIsRightArmBone,
                pBindPosChar,
                pBindRotChar,
                targetUpperDir,
                targetForearmDir,
                targetHandFwd,
                targetHandUp,
                qAimAndRecoil,
                outTargetWorldRot
        );
    }

    private static void applyDirectionalArmChain(
            List<SourceBone> pBones,
            ArmChain target,
            boolean targetIsRightArmBone,
            Vector3f[] pBindPosChar,
            Quaternionf[] pBindRotChar,
            Vector3f targetUpperDir,
            Vector3f targetForearmDir,
            Vector3f targetHandFwd,
            Vector3f targetHandUp,
            Quaternionf qAimAndRecoil,
            Quaternionf[] outTargetWorldRot
    ) {
        Vector3f safeUpper = new Vector3f(targetUpperDir);
        if (safeUpper.lengthSquared() < 1.0e-6f) {
            safeUpper.set(0.0f, -0.5f, 0.86f);
        }
        safeUpper.normalize();

        Vector3f safeForearm = new Vector3f(targetForearmDir);
        if (safeForearm.lengthSquared() < 1.0e-6f) {
            safeForearm.set(safeUpper);
        }
        safeForearm.normalize();

        Vector3f safeHandFwd = new Vector3f(targetHandFwd);
        if (safeHandFwd.lengthSquared() < 1.0e-6f) {
            safeHandFwd.set(safeForearm);
        }
        safeHandFwd.normalize();

        Vector3f safeHandUp = orthogonalize(targetHandUp, safeHandFwd);

        Vector3f dTUpper = safeDirection(pBindPosChar[target.upperArm()], pBindPosChar[target.forearm()]);
        Vector3f dTForearm = safeDirection(pBindPosChar[target.forearm()], pBindPosChar[target.hand()]);
        Vector3f[] bindHandFrame = computePlayerBindHandFrame(
                pBones, target, targetIsRightArmBone, pBindPosChar, pBindRotChar,
                dTForearm != null ? dTForearm : new Vector3f(targetIsRightArmBone ? -1.0f : 1.0f, 0.0f, 0.0f)
        );
        Vector3f bFwd = bindHandFrame[0];
        Vector3f bUp = bindHandFrame[1];

        Quaternionf qHandAlign = alignOrthonormalFrame(bFwd, bUp, safeHandFwd, safeHandUp);
        Quaternionf qForearmAlign = dTForearm != null
                ? alignOrthonormalFrame(
                        dTForearm,
                        orthogonalize(bUp, dTForearm),
                        safeForearm,
                        orthogonalize(safeHandUp, safeForearm)
                )
                : new Quaternionf(qHandAlign);
        Quaternionf qUpperAlign;
        if (dTUpper != null) {
            Vector3f alignedUpper = qForearmAlign.transform(new Vector3f(dTUpper));
            qUpperAlign = new Quaternionf(safeRotationTo(alignedUpper, safeUpper))
                    .mul(qForearmAlign)
                    .normalize();
        } else {
            qUpperAlign = new Quaternionf(qForearmAlign);
        }

        if (target.clavicle() >= 0) {
            Quaternionf clavDelta = dampAndClamp(qUpperAlign, 0.25f, MAX_CLAVICLE_ANGLE_RAD);
            Quaternionf aimClav = dampAndClamp(qAimAndRecoil, CLAVICLE_AIM_DAMPING, MAX_CLAVICLE_ANGLE_RAD);
            outTargetWorldRot[target.clavicle()] = new Quaternionf(aimClav)
                    .mul(clavDelta)
                    .mul(pBindRotChar[target.clavicle()])
                    .normalize();
        }

        outTargetWorldRot[target.upperArm()] = new Quaternionf(qAimAndRecoil)
                .mul(qUpperAlign)
                .mul(pBindRotChar[target.upperArm()])
                .normalize();

        outTargetWorldRot[target.forearm()] = new Quaternionf(qAimAndRecoil)
                .mul(qForearmAlign)
                .mul(pBindRotChar[target.forearm()])
                .normalize();

        outTargetWorldRot[target.hand()] = new Quaternionf(qAimAndRecoil)
                .mul(qHandAlign)
                .mul(pBindRotChar[target.hand()])
                .normalize();
    }

    private static Vector3f[] computePlayerBindHandFrame(
            List<SourceBone> pBones,
            ArmChain target,
            boolean targetIsRightArmBone,
            Vector3f[] pBindPosChar,
            Quaternionf[] pBindRotChar,
            Vector3f fallbackForearmDir
    ) {
        String handName = pBones.get(target.hand()).name();
        String lower = handName != null ? handName.toLowerCase(Locale.ROOT) : "";
        if (lower.contains("bip01_") || lower.startsWith("valvebiped.")) {
            Quaternionf rot = pBindRotChar[target.hand()];
            Vector3f bFwd = rot.transform(new Vector3f(1.0f, 0.0f, 0.0f)).normalize();
            Vector3f bUp = rot.transform(new Vector3f(0.0f, 0.0f, targetIsRightArmBone ? -1.0f : 1.0f)).normalize();
            if (bFwd.dot(fallbackForearmDir) >= 0.3f) {
                bUp = orthogonalize(bUp, bFwd);
                return new Vector3f[]{bFwd, bUp};
            }
        }

        Vector3f bFwd = null;
        int[] preferredKeys = {6, 3, 9};
        for (int key : preferredKeys) {
            Integer fIdx = target.fingersByKey().get(key);
            if (fIdx != null && fIdx >= 0 && fIdx < pBindPosChar.length) {
                bFwd = safeDirection(pBindPosChar[target.hand()], pBindPosChar[fIdx]);
                if (bFwd != null) {
                    break;
                }
            }
        }
        if (bFwd == null) {
            bFwd = new Vector3f(fallbackForearmDir).normalize();
        }

        Vector3f bUp = null;
        for (int thumbKey : new int[]{0, 1}) {
            Integer tIdx = target.fingersByKey().get(thumbKey);
            if (tIdx != null && tIdx >= 0 && tIdx < pBindPosChar.length) {
                Vector3f rel = new Vector3f(pBindPosChar[tIdx]).sub(pBindPosChar[target.hand()]);
                if (isFinite(rel) && rel.lengthSquared() > 1.0e-5f) {
                    Vector3f orth = new Vector3f(rel).fma(-rel.dot(bFwd), bFwd);
                    if (isFinite(orth) && orth.lengthSquared() > 1.0e-6f) {
                        bUp = orth.normalize();
                        break;
                    }
                }
            }
        }
        if (bUp == null) {
            bUp = orthogonalize(new Vector3f(0.0f, 0.0f, 1.0f), bFwd);
        }
        return new Vector3f[]{bFwd, bUp};
    }

    // -------------------------------------------------------------------------
    // Tier 1.5 Anonymous Viewmodel Rig Retargeting & Ranged Recoil
    // -------------------------------------------------------------------------

    private static Quaternionf computeRangedRecoilOverlay(
            boolean rangedWeapon,
            WeaponAnimSlot slot,
            float normalizedTime,
            float scale
    ) {
        if (!rangedWeapon || (slot != WeaponAnimSlot.PRIMARY_ATTACK
                && slot != WeaponAnimSlot.CROUCH_ATTACK
                && slot != WeaponAnimSlot.PRIMARY_HIT)) {
            return new Quaternionf();
        }
        float t = clamp(normalizedTime, 0.0f, 1.0f);
        float envelope;
        if (t < 0.16f) {
            envelope = 0.55f + 0.45f * (float) Math.sin((t / 0.16f) * HALF_PI);
        } else {
            float decay = Math.max(0.0f, 1.0f - (t - 0.16f) / 0.84f);
            envelope = decay * decay;
        }
        float recoilRad = (float) Math.toRadians(MAX_RANGED_RECOIL_DEG * scale) * envelope;
        // Negative X rotation in MC Character Space (+X Left, +Y Up, +Z Fwd) pitches +Z barrel UP toward +Y
        return new Quaternionf().rotateX(-recoilRad).normalize();
    }

    private static void applyAnonymousWeaponArmPose(
            List<SourceBone> pBones,
            ArmChain pPrimary,
            ArmChain pSecondary,
            Vector3f[] pBindPosChar,
            Quaternionf[] pBindRotChar,
            AnonymousRigRef anonRef,
            Matrix4f[] sourceBones,
            boolean rightHand,
            boolean allowOffArm,
            boolean rangedWeapon,
            WeaponAnimSlot slot,
            float normTime,
            Quaternionf qAimAndRecoil,
            Quaternionf[] outTargetWorldRot
    ) {
        ProceduralArmDirections baseDirs = rangedWeapon
                ? proceduralRangedDirectionsForSlot(WeaponAnimSlot.IDLE, normTime)
                : proceduralDirectionsForSlot(WeaponAnimSlot.IDLE);

        WeaponArmChainSpec rightSpec = anonRef.rig().rightArm();
        ArmDirs rightIdle = anonRef.rightIdle();
        if (pPrimary.isValid()) {
            Vector3f upper = new Vector3f(baseDirs.upperDir());
            Vector3f forearm = new Vector3f(baseDirs.forearmDir());
            Vector3f handFwd = new Vector3f(baseDirs.handFwd());
            Vector3f handUp = new Vector3f(baseDirs.handUp());

            if (rightSpec != null && rightIdle != null) {
                ArmDirs anim = extractAnonymousChainDirsChar(rightSpec, sourceBones);
                if (anim != null) {
                    Quaternionf dUpper = clampQuaternionAngle(safeRotationTo(rightIdle.upperDir(), anim.upperDir()), MAX_ANON_ARM_DELTA_RAD);
                    Quaternionf dForearm = clampQuaternionAngle(safeRotationTo(rightIdle.forearmDir(), anim.forearmDir()), MAX_ANON_ARM_DELTA_RAD);
                    Quaternionf dHand = clampQuaternionAngle(safeRotationTo(rightIdle.handDir(), anim.handDir()), MAX_ANON_HAND_DELTA_RAD);
                    if (rangedWeapon && (slot == WeaponAnimSlot.PRIMARY_ATTACK || slot == WeaponAnimSlot.CROUCH_ATTACK)) {
                        dHand = dampAndClamp(dHand, 0.55f, MAX_PRIMARY_ATTACK_HAND_DELTA_RAD);
                    }
                    dUpper.transform(upper).normalize();
                    dForearm.transform(forearm).normalize();
                    dHand.transform(handFwd).normalize();
                    dHand.transform(handUp).normalize();
                }
            } else {
                ProceduralArmDirections fallback = rangedWeapon
                        ? proceduralRangedDirectionsForSlot(slot, normTime)
                        : proceduralDirectionsForSlot(slot);
                upper.set(fallback.upperDir());
                forearm.set(fallback.forearmDir());
                handFwd.set(fallback.handFwd());
                handUp.set(fallback.handUp());
            }

            if (!rightHand) {
                mirrorXInPlace(upper);
                mirrorXInPlace(forearm);
                mirrorXInPlace(handFwd);
                mirrorXInPlace(handUp);
            }
            applyDirectionalArmChain(
                    pBones, pPrimary, rightHand,
                    pBindPosChar, pBindRotChar,
                    upper, forearm, handFwd, handUp,
                    qAimAndRecoil, outTargetWorldRot
            );
        }

        WeaponArmChainSpec leftSpec = anonRef.rig().leftArm();
        ArmDirs leftIdle = anonRef.leftIdle();
        if (allowOffArm && pSecondary.isValid()) {
            Vector3f offUpper = baseDirs.offUpperDir() != null ? new Vector3f(baseDirs.offUpperDir()) : null;
            Vector3f offForearm = baseDirs.offForearmDir() != null ? new Vector3f(baseDirs.offForearmDir()) : null;
            Vector3f offHandFwd = baseDirs.offHandFwd() != null ? new Vector3f(baseDirs.offHandFwd()) : null;
            Vector3f offHandUp = baseDirs.offHandUp() != null ? new Vector3f(baseDirs.offHandUp()) : null;

            if (offUpper != null && offForearm != null && leftSpec != null && leftIdle != null) {
                if (offHandFwd == null) {
                    offHandFwd = new Vector3f(offForearm);
                }
                if (offHandUp == null) {
                    offHandUp = new Vector3f(0.45f, 0.89f, 0.0f);
                }
                ArmDirs anim = extractAnonymousChainDirsChar(leftSpec, sourceBones);
                if (anim != null) {
                    Quaternionf dUpper = clampQuaternionAngle(safeRotationTo(leftIdle.upperDir(), anim.upperDir()), MAX_ANON_ARM_DELTA_RAD);
                    Quaternionf dForearm = clampQuaternionAngle(safeRotationTo(leftIdle.forearmDir(), anim.forearmDir()), MAX_ANON_ARM_DELTA_RAD);
                    Quaternionf dHand = clampQuaternionAngle(safeRotationTo(leftIdle.handDir(), anim.handDir()), MAX_ANON_HAND_DELTA_RAD);
                    dUpper.transform(offUpper).normalize();
                    dForearm.transform(offForearm).normalize();
                    dHand.transform(offHandFwd).normalize();
                    dHand.transform(offHandUp).normalize();
                }
            } else {
                ProceduralArmDirections fallback = rangedWeapon
                        ? proceduralRangedDirectionsForSlot(slot, normTime)
                        : proceduralDirectionsForSlot(slot);
                offUpper = fallback.offUpperDir() != null ? new Vector3f(fallback.offUpperDir()) : null;
                offForearm = fallback.offForearmDir() != null ? new Vector3f(fallback.offForearmDir()) : null;
                offHandFwd = fallback.offHandFwd() != null ? new Vector3f(fallback.offHandFwd()) : offForearm;
                offHandUp = fallback.offHandUp() != null ? new Vector3f(fallback.offHandUp()) : new Vector3f(0.0f, 1.0f, 0.0f);
            }

            if (offUpper != null && offForearm != null) {
                if (offHandFwd == null) {
                    offHandFwd = new Vector3f(offForearm);
                }
                if (offHandUp == null) {
                    offHandUp = new Vector3f(0.0f, 1.0f, 0.0f);
                }
                if (!rightHand) {
                    mirrorXInPlace(offUpper);
                    mirrorXInPlace(offForearm);
                    mirrorXInPlace(offHandFwd);
                    mirrorXInPlace(offHandUp);
                }
                applyDirectionalArmChain(
                        pBones, pSecondary, !rightHand,
                        pBindPosChar, pBindRotChar,
                        offUpper, offForearm, offHandFwd, offHandUp,
                        qAimAndRecoil, outTargetWorldRot
                );
            }
        }
    }

    private static VanillaArmsPose computeVanillaAnonymousArmsPose(
            AnonymousRigRef anonRef,
            Matrix4f[] sourceBones,
            boolean rightHand,
            boolean allowOffArm,
            boolean rangedWeapon,
            WeaponAnimSlot slot,
            float normTime,
            Quaternionf qPitchAndRecoil
    ) {
        ProceduralArmDirections baseDirs = rangedWeapon
                ? proceduralRangedDirectionsForSlot(WeaponAnimSlot.IDLE, normTime)
                : proceduralDirectionsForSlot(WeaponAnimSlot.IDLE);

        Vector3f pUpper = new Vector3f(baseDirs.upperDir());
        Vector3f pForearm = new Vector3f(baseDirs.forearmDir());
        WeaponArmChainSpec rightSpec = anonRef.rig().rightArm();
        ArmDirs rightIdle = anonRef.rightIdle();
        if (rightSpec != null && rightIdle != null) {
            ArmDirs anim = extractAnonymousChainDirsChar(rightSpec, sourceBones);
            if (anim != null) {
                Quaternionf dUpper = clampQuaternionAngle(safeRotationTo(rightIdle.upperDir(), anim.upperDir()), MAX_ANON_ARM_DELTA_RAD);
                Quaternionf dFore = clampQuaternionAngle(safeRotationTo(rightIdle.forearmDir(), anim.forearmDir()), MAX_ANON_ARM_DELTA_RAD);
                dUpper.transform(pUpper).normalize();
                dFore.transform(pForearm).normalize();
            }
        } else {
            ProceduralArmDirections fallback = rangedWeapon
                    ? proceduralRangedDirectionsForSlot(slot, normTime)
                    : proceduralDirectionsForSlot(slot);
            pUpper.set(fallback.upperDir());
            pForearm.set(fallback.forearmDir());
        }

        Vector3f primaryChord = new Vector3f(pUpper).add(pForearm);
        if (primaryChord.lengthSquared() < 1.0e-6f) {
            primaryChord.set(0.0f, -0.35f, 0.94f);
        } else {
            primaryChord.normalize();
        }
        if (!rightHand) {
            mirrorXInPlace(primaryChord);
        }
        qPitchAndRecoil.transform(primaryChord);
        VanillaArmAngles primary = directionCharToVanillaAngles(primaryChord);

        VanillaArmAngles secondary = VanillaArmAngles.INVALID;
        if (allowOffArm) {
            Vector3f oUpper = baseDirs.offUpperDir() != null ? new Vector3f(baseDirs.offUpperDir()) : null;
            Vector3f oForearm = baseDirs.offForearmDir() != null ? new Vector3f(baseDirs.offForearmDir()) : null;
            WeaponArmChainSpec leftSpec = anonRef.rig().leftArm();
            ArmDirs leftIdle = anonRef.leftIdle();
            if (oUpper != null && oForearm != null && leftSpec != null && leftIdle != null) {
                ArmDirs anim = extractAnonymousChainDirsChar(leftSpec, sourceBones);
                if (anim != null) {
                    Quaternionf dUpper = clampQuaternionAngle(safeRotationTo(leftIdle.upperDir(), anim.upperDir()), MAX_ANON_ARM_DELTA_RAD);
                    Quaternionf dFore = clampQuaternionAngle(safeRotationTo(leftIdle.forearmDir(), anim.forearmDir()), MAX_ANON_ARM_DELTA_RAD);
                    dUpper.transform(oUpper).normalize();
                    dFore.transform(oForearm).normalize();
                }
            } else {
                ProceduralArmDirections fallback = rangedWeapon
                        ? proceduralRangedDirectionsForSlot(slot, normTime)
                        : proceduralDirectionsForSlot(slot);
                oUpper = fallback.offUpperDir() != null ? new Vector3f(fallback.offUpperDir()) : null;
                oForearm = fallback.offForearmDir() != null ? new Vector3f(fallback.offForearmDir()) : null;
            }
            if (oUpper != null && oForearm != null) {
                Vector3f offChord = new Vector3f(oUpper).add(oForearm);
                if (offChord.lengthSquared() >= 1.0e-6f) {
                    offChord.normalize();
                    if (!rightHand) {
                        mirrorXInPlace(offChord);
                    }
                    qPitchAndRecoil.transform(offChord);
                    secondary = directionCharToVanillaAngles(offChord);
                }
            }
        }
        return new VanillaArmsPose(primary, secondary);
    }

    private static AnonymousRigRef getAnonymousRigRef(LoadedSourceModel weaponModel) {
        AnonymousRigRef cached = ANON_RIG_CACHE.get(weaponModel);
        if (cached != null) {
            return cached;
        }
        WeaponArmRig rig = FirstPersonWeaponArms.extractWeaponArmRig(weaponModel, 0, Map.of(), null);
        if (!rig.hasAnyArm()) {
            ANON_RIG_CACHE.put(weaponModel, AnonymousRigRef.EMPTY);
            return AnonymousRigRef.EMPTY;
        }

        SourceSequence idleSeq = findReferenceIdleSequence(weaponModel);
        Matrix4f[] idleWorld = solveSourceWorldPose(weaponModel, idleSeq);
        ArmDirs rightIdle = rig.rightArm() != null ? extractAnonymousChainDirsChar(rig.rightArm(), idleWorld) : null;
        ArmDirs leftIdle = rig.leftArm() != null ? extractAnonymousChainDirsChar(rig.leftArm(), idleWorld) : null;

        AnonymousRigRef ref = new AnonymousRigRef(rig, rightIdle, leftIdle);
        ANON_RIG_CACHE.put(weaponModel, ref);
        return ref;
    }

    private static @Nullable SourceSequence findReferenceIdleSequence(LoadedSourceModel model) {
        WeaponAnimationMap map = WeaponAnimationMap.analyze(model, null);
        String mappedIdle = map.firstOf(WeaponAnimSlot.IDLE);
        if (mappedIdle != null) {
            SourceSequence seq = model.findSequence(mappedIdle);
            if (seq != null && !seq.frames().isEmpty()) {
                return seq;
            }
        }
        for (SourceSequence seq : model.sequences()) {
            String lower = seq.name().toLowerCase(Locale.ROOT);
            if (lower.contains("idle") && !seq.frames().isEmpty()) {
                return seq;
            }
        }
        for (SourceSequence seq : model.sequences()) {
            if (!seq.frames().isEmpty()) {
                return seq;
            }
        }
        return null;
    }

    private static Matrix4f[] solveSourceWorldPose(LoadedSourceModel model, @Nullable SourceSequence seq) {
        List<SourceBone> bones = model.bones();
        int count = bones.size();
        Vector3f[] localPos = MdlSequencePlayer.allocateBindPositions(model);
        Quaternionf[] localRot = MdlSequencePlayer.allocateBindRotations(model);
        if (seq != null && !seq.frames().isEmpty()) {
            MdlSequencePlayer.sample(model, seq, 0.0f, false, localPos, localRot);
        }
        Matrix4f[] local = new Matrix4f[count];
        for (int i = 0; i < count; i++) {
            local[i] = new Matrix4f().translationRotate(localPos[i], safeNormalize(localRot[i]));
        }
        Matrix4f[] world = new Matrix4f[count];
        byte[] state = new byte[count];
        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveSourceBindBone(i, bones, local, world, state);
            }
        }
        return world;
    }

    private static @Nullable ArmDirs extractAnonymousChainDirsChar(
            WeaponArmChainSpec chain,
            Matrix4f[] srcWorld
    ) {
        Vector3f wHandSrc = evalAnonymousPoint(chain, chain.handBone(), chain.localHandPos(), srcWorld);
        Vector3f wForearmSrc = chain.rigidCluster()
                ? evalAnonymousPoint(chain, chain.handBone(), chain.localForearmPos(), srcWorld)
                : evalAnonymousPoint(chain, chain.forearmBone(), null, srcWorld);
        if (wHandSrc == null || wForearmSrc == null) {
            return null;
        }
        Vector3f wUpperSrc = chain.rigidCluster()
                ? evalAnonymousPoint(chain, chain.handBone(), chain.localUpperPos(), srcWorld)
                : (chain.upperArmBone() >= 0 ? evalAnonymousPoint(chain, chain.upperArmBone(), null, srcWorld) : null);
        Vector3f wKnucklesSrc = chain.rigidCluster()
                ? evalAnonymousPoint(chain, chain.handBone(), chain.localFingerPos(), srcWorld)
                : evalAnonymousAveragePoints(chain.fingerKnuckleBones(), srcWorld);

        Vector3f pHand = Q_SRC_VM_TO_CHAR.transform(wHandSrc, new Vector3f());
        Vector3f pForearm = Q_SRC_VM_TO_CHAR.transform(wForearmSrc, new Vector3f());
        Vector3f forearmDir = safeDirection(pForearm, pHand);
        if (forearmDir == null) {
            return null;
        }

        Vector3f upperDir = null;
        if (wUpperSrc != null) {
            Vector3f pUpper = Q_SRC_VM_TO_CHAR.transform(wUpperSrc, new Vector3f());
            upperDir = safeDirection(pUpper, pForearm);
        }
        if (upperDir == null) {
            upperDir = chain.rightSide()
                    ? new Vector3f(-0.22f, -0.45f, 0.86f).normalize()
                    : new Vector3f(0.22f, -0.45f, 0.86f).normalize();
        }

        Vector3f handDir = null;
        if (wKnucklesSrc != null) {
            Vector3f pKnuckles = Q_SRC_VM_TO_CHAR.transform(wKnucklesSrc, new Vector3f());
            Vector3f raw = safeDirection(pHand, pKnuckles);
            if (raw != null) {
                handDir = clampDirectionAngle(forearmDir, raw, MAX_ANON_HAND_DELTA_RAD);
            }
        }
        if (handDir == null) {
            handDir = new Vector3f(forearmDir);
        }
        return new ArmDirs(upperDir, forearmDir, handDir);
    }

    private static @Nullable Vector3f evalAnonymousPoint(
            WeaponArmChainSpec chain,
            int boneIdx,
            @Nullable Vector3f localPos,
            Matrix4f[] srcWorld
    ) {
        if (boneIdx < 0 || boneIdx >= srcWorld.length || srcWorld[boneIdx] == null) {
            return null;
        }
        if (chain.rigidCluster() && localPos != null) {
            Vector3f out = srcWorld[boneIdx].transformPosition(new Vector3f(localPos));
            return isFinite(out) ? out : null;
        }
        Vector3f out = srcWorld[boneIdx].getTranslation(new Vector3f());
        return isFinite(out) ? out : null;
    }

    private static @Nullable Vector3f evalAnonymousAveragePoints(int[] boneIndices, Matrix4f[] srcWorld) {
        if (boneIndices == null || boneIndices.length == 0) {
            return null;
        }
        Vector3f sum = new Vector3f();
        int count = 0;
        for (int b : boneIndices) {
            if (b >= 0 && b < srcWorld.length && srcWorld[b] != null) {
                Vector3f p = srcWorld[b].getTranslation(new Vector3f());
                if (isFinite(p)) {
                    sum.add(p);
                    count++;
                }
            }
        }
        return count > 0 ? sum.div(count) : null;
    }

    private static ModelPoseResult rebuildPoseTopologically(
            List<SourceBone> bones,
            ModelPoseResult basePose,
            Quaternionf[] targetWorldRot,
            float playerTotalScale
    ) {
        int count = bones.size();
        Matrix4f[] baseWorld = basePose.worldBoneMatrices();
        Matrix4f[] baseSkinning = basePose.skinningMatrices();

        Matrix4f[] outWorld = new Matrix4f[count];
        Matrix4f[] outSkinning = new Matrix4f[count];
        boolean[] modified = new boolean[count];
        byte[] state = new byte[count];
        float fallbackScale = Float.isFinite(playerTotalScale) && playerTotalScale > 1.0e-5f ? playerTotalScale : 1.0f;

        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveRetargetedBone(i, bones, baseWorld, targetWorldRot, fallbackScale, outWorld, modified, state);
            }
        }

        for (int i = 0; i < count; i++) {
            if (modified[i]) {
                outSkinning[i] = new Matrix4f(outWorld[i]).mul(bones.get(i).poseToBone());
            } else {
                outSkinning[i] = baseSkinning[i] != null
                        ? new Matrix4f(baseSkinning[i])
                        : new Matrix4f(outWorld[i]).mul(bones.get(i).poseToBone());
            }
        }
        return new ModelPoseResult(outSkinning, outWorld, basePose.resolvedFlexWeights());
    }

    private static void resolveRetargetedBone(
            int idx,
            List<SourceBone> bones,
            Matrix4f[] baseWorld,
            Quaternionf[] targetWorldRot,
            float fallbackScale,
            Matrix4f[] outWorld,
            boolean[] modified,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = bones.get(idx);
        int parent = bone.parentIndex();
        boolean hasParent = parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1;

        if (hasParent && state[parent] == 0) {
            resolveRetargetedBone(parent, bones, baseWorld, targetWorldRot, fallbackScale, outWorld, modified, state);
        }

        Quaternionf desiredRot = targetWorldRot[idx];
        boolean parentModified = hasParent && modified[parent];

        if (desiredRot != null) {
            Vector3f pos;
            float scale;
            if (hasParent && outWorld[parent] != null) {
                pos = outWorld[parent].transformPosition(bone.restPos(), new Vector3f());
                scale = extractUniformScale(outWorld[parent], fallbackScale);
            } else if (baseWorld[idx] != null) {
                pos = baseWorld[idx].getTranslation(new Vector3f());
                scale = extractUniformScale(baseWorld[idx], fallbackScale);
            } else {
                pos = new Vector3f(bone.restPos()).mul(fallbackScale);
                scale = fallbackScale;
            }
            Quaternionf safeRot = safeNormalize(desiredRot);
            outWorld[idx] = new Matrix4f().translationRotateScale(pos, safeRot, scale);
            modified[idx] = true;
        } else if (parentModified && outWorld[parent] != null) {
            // Propagate unmatched child bones (sleeves, twists, accessories, unmapped fingers) rigidly
            Matrix4f localRest = new Matrix4f().translationRotate(bone.restPos(), safeNormalize(bone.restQuat()));
            outWorld[idx] = new Matrix4f(outWorld[parent]).mul(localRest);
            modified[idx] = true;
        } else {
            outWorld[idx] = baseWorld[idx] != null ? new Matrix4f(baseWorld[idx]) : new Matrix4f();
            modified[idx] = false;
        }

        state[idx] = 2;
    }

    // -------------------------------------------------------------------------
    // Coordinate-Frame & Basis Derivation
    // -------------------------------------------------------------------------

    private static Quaternionf deriveVmBindToChar(MappedSkeleton wRig, Matrix4f[] wBindSrc) {
        Quaternionf zUpToYUp = new Quaternionf().rotateX(-HALF_PI);
        Vector3f lrSrc = findLeftMinusRightVector(wRig, wBindSrc);
        if (lrSrc == null) {
            return zUpToYUp;
        }
        Vector3f lrYUp = zUpToYUp.transform(lrSrc, new Vector3f());
        lrYUp.y = 0.0f;
        float lenSq = lrYUp.x * lrYUp.x + lrYUp.z * lrYUp.z;
        if (!Float.isFinite(lenSq) || lenSq < 1.0e-6f) {
            return zUpToYUp;
        }
        // Ry(yaw) * (vx, 0, vz) = (vx cos + vz sin, 0, -vx sin + vz cos) -> align onto (+1, 0, 0) via yaw = atan2(vz, vx)
        float yawRad = (float) Math.atan2(lrYUp.z, lrYUp.x);
        return new Quaternionf().rotateY(yawRad).rotateX(-HALF_PI).normalize();
    }

    private static Quaternionf deriveVmAnimToChar(
            MappedSkeleton wRig,
            Matrix4f[] wBindSrc,
            Matrix4f[] wAnimSrc,
            Quaternionf qVmBindToChar
    ) {
        int spine4 = wRig.indexOf(ValveBipedBone.SPINE4);
        if (spine4 >= 0 && spine4 < wBindSrc.length && spine4 < wAnimSrc.length
                && wBindSrc[spine4] != null && wAnimSrc[spine4] != null) {
            Quaternionf bindChar = new Quaternionf(qVmBindToChar).mul(extractUnitRotation(wBindSrc[spine4])).normalize();
            Quaternionf animInBindFrame = new Quaternionf(qVmBindToChar).mul(extractUnitRotation(wAnimSrc[spine4])).normalize();
            Quaternionf diffChar = new Quaternionf(animInBindFrame).mul(new Quaternionf(bindChar).conjugate()).normalize();

            // Extract Y-axis twist angle of Spine4 relative to bind pose and snap to nearest 90 deg frame yaw
            // (On dh2_sword, Spine4 rotates +90 deg Z in animation -> +90 deg Y in char space -> Ry(-90) * Rx(-90))
            float twistRad = extractYTwistAngleRad(diffChar);
            float snappedRad = Math.round(twistRad / HALF_PI) * HALF_PI;
            return new Quaternionf().rotateY(-snappedRad).mul(qVmBindToChar).normalize();
        }
        // Standard Source viewmodel space (+X Forward, +Y Left, +Z Up) -> MC Character Space (+X Left, +Y Up, +Z Forward)
        return new Quaternionf().rotateY(-HALF_PI).rotateX(-HALF_PI).normalize();
    }

    private static @Nullable Vector3f findLeftMinusRightVector(MappedSkeleton rig, Matrix4f[] matrices) {
        ValveBipedBone[][] pairs = {
                {ValveBipedBone.L_UPPERARM, ValveBipedBone.R_UPPERARM},
                {ValveBipedBone.L_CLAVICLE, ValveBipedBone.R_CLAVICLE},
                {ValveBipedBone.L_FOREARM, ValveBipedBone.R_FOREARM},
                {ValveBipedBone.L_HAND, ValveBipedBone.R_HAND}
        };
        for (ValveBipedBone[] pair : pairs) {
            int lIdx = rig.indexOf(pair[0]);
            int rIdx = rig.indexOf(pair[1]);
            if (lIdx >= 0 && rIdx >= 0 && lIdx < matrices.length && rIdx < matrices.length
                    && matrices[lIdx] != null && matrices[rIdx] != null) {
                Vector3f diff = matrices[lIdx].getTranslation(new Vector3f())
                        .sub(matrices[rIdx].getTranslation(new Vector3f()));
                if (isFinite(diff) && diff.lengthSquared() > 1.0e-5f) {
                    return diff;
                }
            }
        }
        return null;
    }

    private static Quaternionf computeAimOverlay(float headYawDeg, float headPitchDeg) {
        float safeYawDeg = Float.isFinite(headYawDeg) ? clamp(headYawDeg, -AIM_YAW_CLAMP_DEG, AIM_YAW_CLAMP_DEG) : 0.0f;
        float yawRad = (float) Math.toRadians(safeYawDeg) * AIM_YAW_WEIGHT;
        float pitchRad = computeClampedAimPitchRad(headPitchDeg);
        // MC +headPitchDeg = look DOWN = +X_char right-hand rotation (rotates +Z forward down toward -Y)
        return new Quaternionf().rotateY(yawRad).rotateX(pitchRad).normalize();
    }

    private static float computeClampedAimPitchRad(float headPitchDeg) {
        float safePitchDeg = Float.isFinite(headPitchDeg) ? clamp(headPitchDeg, -AIM_PITCH_CLAMP_DEG, AIM_PITCH_CLAMP_DEG) : 0.0f;
        return (float) Math.toRadians(safePitchDeg) * AIM_PITCH_WEIGHT;
    }

    // -------------------------------------------------------------------------
    // Vanilla Steve/Alex Euler Helpers
    // -------------------------------------------------------------------------

    private static VanillaArmAngles computeVanillaArmFromChain(
            ArmChain chain,
            Matrix4f[] sourceBones,
            Quaternionf qVmAnimToChar,
            Quaternionf qPitch,
            boolean mirror
    ) {
        if (!chain.isValid()
                || chain.upperArm() >= sourceBones.length
                || chain.hand() >= sourceBones.length
                || sourceBones[chain.upperArm()] == null
                || sourceBones[chain.hand()] == null) {
            return VanillaArmAngles.INVALID;
        }
        Vector3f pShoulderSrc = sourceBones[chain.upperArm()].getTranslation(new Vector3f());
        Vector3f pHandSrc = sourceBones[chain.hand()].getTranslation(new Vector3f());
        Vector3f chordSrc = new Vector3f(pHandSrc).sub(pShoulderSrc);
        if (!isFinite(chordSrc) || chordSrc.lengthSquared() < 1.0e-6f) {
            return VanillaArmAngles.INVALID;
        }

        Vector3f dChar = qVmAnimToChar.transform(chordSrc, new Vector3f()).normalize();
        if (mirror) {
            mirrorXInPlace(dChar);
        }
        qPitch.transform(dChar).normalize();
        return directionCharToVanillaAngles(dChar);
    }

    /**
     * Maps a unit Character-Space arm direction {@code dChar} ({@code +X Left, +Y Up, +Z Forward})
     * into Minecraft {@code ModelPart} space ({@code mx = d.x, my = -d.y, mz = -d.z}, where {@code +Y}
     * is the resting downward arm axis), constructs an orthonormal right-handed basis with
     * {@code +Y = dMp}, and decomposes it via {@link Matrix3f#getEulerAnglesZYX(Vector3f)}.
     */
    private static VanillaArmAngles directionCharToVanillaAngles(Vector3f dChar) {
        if (dChar == null || !isFinite(dChar) || dChar.lengthSquared() < 1.0e-8f) {
            return VanillaArmAngles.INVALID;
        }
        Vector3f yAxis = new Vector3f(dChar.x, -dChar.y, -dChar.z).normalize();

        Vector3f xAxis;
        Vector3f zAxis;
        if (Math.abs(yAxis.x) < 0.95f) {
            // Project rest +X (1, 0, 0) orthogonal to yAxis -> keeps yRot near 0 without ±180° flips
            xAxis = new Vector3f(1.0f, 0.0f, 0.0f).fma(-yAxis.x, yAxis).normalize();
            zAxis = new Vector3f(xAxis).cross(yAxis).normalize();
        } else {
            // Near-horizontal sideways arm: project rest +Z (0, 0, 1) orthogonal to yAxis
            zAxis = new Vector3f(0.0f, 0.0f, 1.0f).fma(-yAxis.z, yAxis).normalize();
            xAxis = new Vector3f(yAxis).cross(zAxis).normalize();
        }

        Matrix3f basis = new Matrix3f(xAxis, yAxis, zAxis);
        Vector3f euler = basis.getEulerAnglesZYX(new Vector3f());
        if (!isFinite(euler)) {
            return VanillaArmAngles.INVALID;
        }
        return new VanillaArmAngles(euler.x, euler.y, euler.z, true);
    }

    // -------------------------------------------------------------------------
    // Skeleton & Finger Resolution Helpers
    // -------------------------------------------------------------------------

    private static ArmChain emptyChain() {
        return new ArmChain(-1, -1, -1, -1, Map.of());
    }

    private static ArmChain resolveArmChain(
            List<SourceBone> bones,
            MappedSkeleton rig,
            boolean rightSide,
            boolean allowLeafProxy
    ) {
        int clavicle = rig.indexOf(rightSide ? ValveBipedBone.R_CLAVICLE : ValveBipedBone.L_CLAVICLE);
        int upperArm = rig.indexOf(rightSide ? ValveBipedBone.R_UPPERARM : ValveBipedBone.L_UPPERARM);
        int forearm = rig.indexOf(rightSide ? ValveBipedBone.R_FOREARM : ValveBipedBone.L_FOREARM);
        int hand = rig.indexOf(rightSide ? ValveBipedBone.R_HAND : ValveBipedBone.L_HAND);
        int oppositeUpperArm = rig.indexOf(rightSide ? ValveBipedBone.L_UPPERARM : ValveBipedBone.R_UPPERARM);

        if (upperArm < 0 || forearm < 0 || hand < 0) {
            return emptyChain();
        }
        // Guard disconnected hierarchies (allowing 1-hop zero-offset leaf proxy bones on source weapons)
        if (!isChainDescendant(bones, forearm, upperArm, oppositeUpperArm, allowLeafProxy)
                || !isChainDescendant(bones, hand, forearm, oppositeUpperArm, allowLeafProxy)) {
            return emptyChain();
        }
        if (clavicle >= 0 && !isChainDescendant(bones, upperArm, clavicle, oppositeUpperArm, allowLeafProxy)) {
            clavicle = -1;
        }

        Map<Integer, Integer> fingers = collectFingerMap(bones, hand, rightSide, oppositeUpperArm, allowLeafProxy);
        return new ArmChain(clavicle, upperArm, forearm, hand, fingers);
    }

    private static boolean isChainDescendant(
            List<SourceBone> bones,
            int childIdx,
            int ancestorIdx,
            int oppositeUpperArm,
            boolean allowLeafProxy
    ) {
        if (isDescendant(bones, childIdx, ancestorIdx)) {
            return true;
        }
        if (!allowLeafProxy
                || childIdx < 0 || childIdx >= bones.size()
                || ancestorIdx < 0 || ancestorIdx >= bones.size()
                || childIdx == ancestorIdx) {
            return false;
        }
        SourceBone ancBone = bones.get(ancestorIdx);
        int ancDriver = ancBone.parentIndex();
        if (ancDriver < 0 || ancDriver >= bones.size()
                || ancBone.restPos().lengthSquared() > LEAF_PROXY_OFFSET_SQ_MAX) {
            return false;
        }
        if (oppositeUpperArm >= 0
                && (oppositeUpperArm == ancDriver || isDescendant(bones, oppositeUpperArm, ancDriver))) {
            return false;
        }
        ValveBipedBone driverSlot = ValveBipedMapper.resolve(bones.get(ancDriver).name());
        if (driverSlot == ValveBipedBone.PELVIS
                || driverSlot == ValveBipedBone.SPINE
                || driverSlot == ValveBipedBone.SPINE1
                || driverSlot == ValveBipedBone.SPINE2
                || driverSlot == ValveBipedBone.SPINE4) {
            return false;
        }
        int childParent = bones.get(childIdx).parentIndex();
        if (childParent < 0 || childParent >= bones.size() || childParent == ancDriver) {
            return false;
        }
        return isDescendant(bones, childParent, ancDriver);
    }

    private static boolean isDescendant(List<SourceBone> bones, int childIdx, int ancestorIdx) {
        if (childIdx < 0 || childIdx >= bones.size() || ancestorIdx < 0 || ancestorIdx >= bones.size()) {
            return false;
        }
        if (childIdx == ancestorIdx) {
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

    private static Map<Integer, Integer> collectFingerMap(
            List<SourceBone> bones,
            int handIdx,
            boolean rightSide,
            int oppositeUpperArm,
            boolean allowLeafProxy
    ) {
        Map<Integer, Integer> map = new HashMap<>();
        // Pass 1 prioritizes canonical ValveBiped.Bip01_*_Finger* proxies over driver UE4 finger bones
        for (int pass = 0; pass < 2; pass++) {
            boolean valveOnly = (pass == 0);
            for (int i = 0; i < bones.size(); i++) {
                if (!isChainDescendant(bones, i, handIdx, oppositeUpperArm, allowLeafProxy)) {
                    continue;
                }
                String name = bones.get(i).name();
                if (valveOnly && (name == null || !VALVE_FINGER_PATTERN.matcher(name.trim().toLowerCase(Locale.ROOT)).find())) {
                    continue;
                }
                int key = canonicalFingerKey(name, rightSide);
                if (key >= 0) {
                    map.putIfAbsent(key, i);
                }
            }
        }
        return map;
    }

    private static int canonicalFingerKey(String boneName, boolean expectRight) {
        if (boneName == null || boneName.isBlank()) {
            return -1;
        }
        String lower = boneName.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("weapon") || lower.contains("attach") || lower.contains("metacarpal")
                || lower.contains("sword") || lower.contains("blade") || lower.contains("gun")) {
            return -1;
        }
        if (!matchesSideOrUnspecified(lower, expectRight)) {
            return -1;
        }

        Matcher valveMatcher = VALVE_FINGER_PATTERN.matcher(lower);
        if (valveMatcher.find()) {
            int finger = valveMatcher.group(1).charAt(0) - '0';
            String segGroup = valveMatcher.group(2);
            int segment = (segGroup != null && !segGroup.isEmpty()) ? (segGroup.charAt(0) - '0') : 0;
            return finger * 3 + Math.min(2, Math.max(0, segment));
        }

        int finger = -1;
        if (lower.contains("thumb")) {
            finger = 0;
        } else if (lower.contains("index")) {
            finger = 1;
        } else if (lower.contains("middle")) {
            finger = 2;
        } else if (lower.contains("ring")) {
            finger = 3;
        } else if (lower.contains("pinky") || lower.contains("little")) {
            finger = 4;
        }
        if (finger < 0) {
            return -1;
        }

        int segment = 0;
        for (int idx = lower.length() - 1; idx >= 0; idx--) {
            char c = lower.charAt(idx);
            if (c >= '0' && c <= '9') {
                int end = idx + 1;
                int start = idx;
                while (start > 0 && Character.isDigit(lower.charAt(start - 1))) {
                    start--;
                }
                int num = Integer.parseInt(lower.substring(start, end));
                boolean zeroPadded = (end - start) >= 2 && lower.charAt(start) == '0';
                // Mixamo (1/2/3), UE4 (_01/_02/_03), and TF2 (0/1/2)
                if (lower.contains("mixamorig") || zeroPadded || num == 3) {
                    segment = Math.max(0, Math.min(2, num - 1));
                } else {
                    segment = Math.max(0, Math.min(2, num));
                }
                break;
            }
        }
        return finger * 3 + segment;
    }

    private static boolean matchesSideOrUnspecified(String lower, boolean expectRight) {
        boolean hasRight = lower.contains("_r_") || lower.endsWith("_r") || lower.contains("right");
        boolean hasLeft = lower.contains("_l_") || lower.endsWith("_l") || lower.contains("left");
        if (hasRight && !hasLeft) {
            return expectRight;
        }
        if (hasLeft && !hasRight) {
            return !expectRight;
        }
        return true;
    }

    private static int findWeaponHandAnchor(List<SourceBone> bones, MappedSkeleton rig) {
        int rHand = rig.indexOf(ValveBipedBone.R_HAND);
        if (rHand >= 0) {
            return rHand;
        }
        for (int i = 0; i < bones.size(); i++) {
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if ((lower.contains("_r_hand") || lower.contains("hand_r") || lower.contains("righthand"))
                    && !lower.contains("weapon") && !lower.contains("attach")) {
                return i;
            }
        }
        return -1;
    }

    private static BitSet collectBakedArmCandidateBones(List<SourceBone> bones) {
        BitSet armBones = new BitSet(bones.size());
        for (int i = 0; i < bones.size(); i++) {
            String name = bones.get(i).name();
            ValveBipedBone mapped = ValveBipedMapper.resolve(name);
            if (mapped != null) {
                switch (mapped) {
                    case SPINE4, L_CLAVICLE, L_UPPERARM, L_FOREARM, L_HAND,
                         R_CLAVICLE, R_UPPERARM, R_FOREARM, R_HAND -> {
                        armBones.set(i);
                        continue;
                    }
                    default -> {
                    }
                }
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("weapon") || lower.contains("attach") || lower.contains("root")
                    || lower.contains("blade") || lower.contains("sword") || lower.contains("knife")
                    || lower.contains("gun") || lower.contains("mag") || lower.contains("bolt")
                    || lower.contains("slide") || lower.contains("trigger") || lower.contains("muzzle")
                    || lower.contains("barrel") || lower.contains("scope")) {
                continue;
            }
            if (lower.contains("spine4") || lower.contains("clavicle")
                    || lower.contains("upperarm") || lower.contains("forearm") || lower.contains("lowerarm")
                    || lower.contains("wrist") || lower.contains("ulna") || lower.contains("bicep")
                    || lower.contains("tricep") || lower.contains("elbow")
                    || lower.contains("finger") || lower.contains("thumb")
                    || lower.contains("_r_hand") || lower.contains("_l_hand")
                    || lower.contains("hand_r") || lower.contains("hand_l")
                    || lower.contains("righthand") || lower.contains("lefthand")) {
                armBones.set(i);
            }
        }
        return armBones;
    }

    private static Quaternionf computeHandAlignQuat(
            ArmChain target,
            ArmChain source,
            Vector3f[] pBindPosChar,
            Vector3f[] wBindPosChar,
            boolean mirror,
            Quaternionf fallbackForearmAlign
    ) {
        // Prefer middle finger knuckle (Finger2, key = 2*3 = 6), then index (key = 3), then centroid of matched knuckles
        int[] preferredKeys = {6, 3, 9, 0};
        for (int key : preferredKeys) {
            Integer tFinger = target.fingersByKey().get(key);
            Integer sFinger = source.fingersByKey().get(key);
            if (tFinger != null && sFinger != null) {
                return computeAlignQuat(
                        pBindPosChar[target.hand()], pBindPosChar[tFinger],
                        wBindPosChar[source.hand()], wBindPosChar[sFinger],
                        mirror, fallbackForearmAlign
                );
            }
        }
        return new Quaternionf(fallbackForearmAlign);
    }

    private static Quaternionf computeAlignQuat(
            Vector3f tParentPos,
            Vector3f tChildPos,
            Vector3f sParentPos,
            Vector3f sChildPos,
            boolean mirror,
            Quaternionf fallback
    ) {
        Vector3f dT = safeDirection(tParentPos, tChildPos);
        Vector3f dS = safeDirection(sParentPos, sChildPos);
        if (dT == null || dS == null) {
            return new Quaternionf(fallback);
        }
        if (mirror) {
            mirrorXInPlace(dS);
        }
        return safeRotationTo(dT, dS);
    }

    private static Quaternionf computeSourceDelta(Quaternionf qBindChar, Quaternionf qAnimChar, boolean mirror) {
        Quaternionf delta = new Quaternionf(qAnimChar).mul(new Quaternionf(qBindChar).conjugate()).normalize();
        return mirror ? mirrorX(delta) : delta;
    }

    // -------------------------------------------------------------------------
    // Procedural Fallback Poses (Character Space +X Left, +Y Up, +Z Forward, authored for Right Arm)
    // -------------------------------------------------------------------------

    private static ProceduralArmDirections proceduralDirectionsForSlot(WeaponAnimSlot slot) {
        return switch (slot) {
            case PRIMARY_ATTACK, PRIMARY_HIT, SECONDARY_ATTACK -> new ProceduralArmDirections(
                    new Vector3f(0.18f, -0.15f, 0.97f),
                    new Vector3f(0.45f, -0.35f, 0.82f),
                    new Vector3f(0.35f, -0.75f, 0.56f),
                    new Vector3f(-0.10f, -0.20f, 0.97f)
            );
            case CROUCH_ATTACK -> new ProceduralArmDirections(
                    new Vector3f(0.28f, -0.35f, 0.89f),
                    new Vector3f(0.58f, -0.25f, 0.77f),
                    new Vector3f(0.30f, -0.65f, 0.70f),
                    new Vector3f(-0.15f, -0.25f, 0.96f)
            );
            case BLOCK_START, BLOCK_LOOP, BLOCK_CROUCH_START, BLOCK_HIT -> new ProceduralArmDirections(
                    new Vector3f(0.10f, -0.10f, 0.99f),
                    new Vector3f(0.65f, 0.55f, 0.52f),
                    new Vector3f(0.15f, -0.20f, 0.97f),
                    new Vector3f(-0.45f, 0.35f, 0.82f)
            );
            case BLOCK_END, BLOCK_CROUCH_END -> new ProceduralArmDirections(
                    new Vector3f(-0.15f, -0.55f, 0.82f),
                    new Vector3f(0.20f, 0.10f, 0.97f),
                    new Vector3f(0.25f, -0.70f, 0.67f),
                    new Vector3f(-0.10f, -0.25f, 0.96f)
            );
            case LUNGE_START -> new ProceduralArmDirections(
                    new Vector3f(-0.45f, 0.10f, 0.88f),
                    new Vector3f(0.15f, 0.45f, 0.88f),
                    new Vector3f(0.20f, -0.35f, 0.91f),
                    new Vector3f(-0.20f, 0.15f, 0.97f)
            );
            case LUNGE -> new ProceduralArmDirections(
                    new Vector3f(0.05f, 0.05f, 0.99f),
                    new Vector3f(0.05f, 0.02f, 0.99f),
                    new Vector3f(0.45f, -0.65f, 0.61f),
                    new Vector3f(0.20f, -0.45f, 0.87f)
            );
            case RELOAD -> new ProceduralArmDirections(
                    new Vector3f(0.12f, -0.48f, 0.87f),
                    new Vector3f(0.55f, 0.10f, 0.83f),
                    new Vector3f(-0.10f, -0.48f, 0.87f),
                    new Vector3f(-0.55f, 0.15f, 0.82f)
            );
            case INSPECT -> new ProceduralArmDirections(
                    new Vector3f(0.08f, -0.25f, 0.96f),
                    new Vector3f(0.42f, 0.45f, 0.78f),
                    new Vector3f(-0.08f, -0.35f, 0.93f),
                    new Vector3f(-0.35f, 0.30f, 0.89f)
            );
            case DRAW, CROUCH_DRAW -> new ProceduralArmDirections(
                    new Vector3f(-0.22f, -0.68f, 0.70f),
                    new Vector3f(0.18f, 0.08f, 0.98f),
                    new Vector3f(0.28f, -0.75f, 0.60f),
                    new Vector3f(-0.08f, -0.30f, 0.95f)
            );
            case HOLSTER -> new ProceduralArmDirections(
                    new Vector3f(-0.18f, -0.94f, 0.28f),
                    new Vector3f(-0.05f, -0.88f, 0.47f),
                    null,
                    null
            );
            case RUN_START, RUN_LOOP, RUN_END -> new ProceduralArmDirections(
                    new Vector3f(-0.12f, -0.70f, 0.70f),
                    new Vector3f(0.40f, -0.15f, 0.90f),
                    new Vector3f(0.22f, -0.65f, 0.73f),
                    new Vector3f(-0.25f, -0.10f, 0.96f)
            );
            case JUMP, CROUCH_JUMP -> new ProceduralArmDirections(
                    new Vector3f(-0.28f, -0.45f, 0.85f),
                    new Vector3f(0.18f, 0.25f, 0.95f),
                    new Vector3f(0.32f, -0.50f, 0.80f),
                    new Vector3f(-0.15f, 0.10f, 0.98f)
            );
            default -> new ProceduralArmDirections(
                    new Vector3f(-0.18f, -0.62f, 0.76f),
                    new Vector3f(0.15f, 0.12f, 0.98f),
                    new Vector3f(0.25f, -0.72f, 0.65f),
                    new Vector3f(-0.10f, -0.20f, 0.97f)
            );
        };
    }

    private static ProceduralArmDirections proceduralRangedDirectionsForSlot(WeaponAnimSlot slot, float normalizedTime) {
        float t = clamp(normalizedTime, 0.0f, 1.0f);
        return switch (slot) {
            case RELOAD -> {
                float magPhase = (float) Math.sin(t * Math.PI);
                Vector3f upper = new Vector3f(-0.22f, -0.45f, 0.86f).lerp(new Vector3f(-0.14f, -0.35f, 0.92f), magPhase).normalize();
                Vector3f forearm = new Vector3f(0.26f, 0.08f, 0.96f).lerp(new Vector3f(0.32f, 0.28f, 0.90f), magPhase).normalize();
                Vector3f handFwd = new Vector3f(0.00f, 0.02f, 1.00f).lerp(new Vector3f(0.18f, 0.25f, 0.95f), magPhase).normalize();
                Vector3f handUp = new Vector3f(0.00f, 1.00f, 0.00f).lerp(new Vector3f(0.28f, 0.96f, 0.00f), magPhase).normalize();
                Vector3f offUpper = new Vector3f(0.18f, -0.42f, 0.89f).lerp(new Vector3f(0.08f, -0.78f, 0.62f), magPhase).normalize();
                Vector3f offForearm = new Vector3f(-0.38f, 0.16f, 0.91f).lerp(new Vector3f(-0.18f, -0.35f, 0.92f), magPhase).normalize();
                Vector3f offHandFwd = new Vector3f(-0.25f, 0.12f, 0.96f).lerp(new Vector3f(-0.10f, -0.20f, 0.97f), magPhase).normalize();
                Vector3f offHandUp = new Vector3f(0.45f, 0.89f, 0.00f).lerp(new Vector3f(0.20f, 0.98f, 0.00f), magPhase).normalize();
                yield new ProceduralArmDirections(upper, forearm, handFwd, handUp, offUpper, offForearm, offHandFwd, offHandUp);
            }
            case DRAW, CROUCH_DRAW -> {
                Vector3f upper = new Vector3f(-0.18f, -0.68f, 0.71f).lerp(new Vector3f(-0.22f, -0.45f, 0.86f), t).normalize();
                Vector3f forearm = new Vector3f(0.22f, -0.15f, 0.96f).lerp(new Vector3f(0.26f, 0.08f, 0.96f), t).normalize();
                Vector3f handFwd = new Vector3f(0.10f, -0.10f, 0.99f).lerp(new Vector3f(0.00f, 0.02f, 1.00f), t).normalize();
                Vector3f offUpper = new Vector3f(0.22f, -0.62f, 0.75f).lerp(new Vector3f(0.18f, -0.42f, 0.89f), t).normalize();
                Vector3f offForearm = new Vector3f(-0.25f, -0.10f, 0.96f).lerp(new Vector3f(-0.38f, 0.16f, 0.91f), t).normalize();
                Vector3f offHandFwd = new Vector3f(-0.15f, -0.05f, 0.98f).lerp(new Vector3f(-0.25f, 0.12f, 0.96f), t).normalize();
                yield new ProceduralArmDirections(
                        upper, forearm, handFwd, new Vector3f(0.0f, 1.0f, 0.0f),
                        offUpper, offForearm, offHandFwd, new Vector3f(0.45f, 0.89f, 0.0f)
                );
            }
            case HOLSTER -> new ProceduralArmDirections(
                    new Vector3f(-0.18f, -0.94f, 0.28f),
                    new Vector3f(-0.05f, -0.88f, 0.47f),
                    new Vector3f(0.00f, -0.82f, 0.57f),
                    new Vector3f(0.00f, 0.00f, 1.00f),
                    null, null, null, null
            );
            case RUN_START, RUN_LOOP, RUN_END -> new ProceduralArmDirections(
                    new Vector3f(-0.18f, -0.58f, 0.79f),
                    new Vector3f(0.45f, -0.05f, 0.89f),
                    new Vector3f(0.55f, -0.05f, 0.83f),
                    new Vector3f(0.00f, 1.00f, 0.00f),
                    new Vector3f(0.18f, -0.52f, 0.83f),
                    new Vector3f(-0.30f, 0.05f, 0.95f),
                    new Vector3f(-0.15f, 0.08f, 0.98f),
                    new Vector3f(0.35f, 0.94f, 0.00f)
            );
            case INSPECT -> new ProceduralArmDirections(
                    new Vector3f(-0.12f, -0.32f, 0.94f),
                    new Vector3f(0.38f, 0.28f, 0.88f),
                    new Vector3f(0.35f, 0.22f, 0.91f),
                    new Vector3f(-0.40f, 0.91f, 0.00f),
                    new Vector3f(0.15f, -0.38f, 0.91f),
                    new Vector3f(-0.32f, 0.24f, 0.92f),
                    new Vector3f(-0.20f, 0.22f, 0.95f),
                    new Vector3f(0.45f, 0.89f, 0.00f)
            );
            default -> new ProceduralArmDirections(
                    new Vector3f(-0.22f, -0.45f, 0.86f),
                    new Vector3f(0.26f, 0.08f, 0.96f),
                    new Vector3f(0.00f, 0.02f, 1.00f),
                    new Vector3f(0.00f, 1.00f, 0.00f),
                    new Vector3f(0.18f, -0.42f, 0.89f),
                    new Vector3f(-0.38f, 0.16f, 0.91f),
                    new Vector3f(-0.25f, 0.12f, 0.96f),
                    new Vector3f(0.45f, 0.89f, 0.00f)
            );
        };
    }

    // -------------------------------------------------------------------------
    // Bind Skeleton Solvers & Low-Level Math Utilities
    // -------------------------------------------------------------------------

    private static Matrix4f[] solveSourceBindWorld(List<SourceBone> bones) {
        int count = bones.size();
        Matrix4f[] local = new Matrix4f[count];
        for (int i = 0; i < count; i++) {
            SourceBone b = bones.get(i);
            local[i] = new Matrix4f().translationRotate(b.restPos(), safeNormalize(b.restQuat()));
        }
        Matrix4f[] world = new Matrix4f[count];
        byte[] state = new byte[count];
        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveSourceBindBone(i, bones, local, world, state);
            }
        }
        return world;
    }

    private static void resolveSourceBindBone(
            int idx,
            List<SourceBone> bones,
            Matrix4f[] local,
            Matrix4f[] world,
            byte[] state
    ) {
        state[idx] = 1;
        int parent = bones.get(idx).parentIndex();
        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveSourceBindBone(parent, bones, local, world, state);
            }
            world[idx] = new Matrix4f(world[parent]).mul(local[idx]);
        } else {
            world[idx] = new Matrix4f(local[idx]);
        }
        state[idx] = 2;
    }

    private static void solveBindPoseChar(
            List<SourceBone> bones,
            Quaternionf rootRot,
            Vector3f[] outPos,
            Quaternionf[] outRot
    ) {
        int count = bones.size();
        byte[] state = new byte[count];
        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveBindPoseCharBone(i, bones, rootRot, outPos, outRot, state);
            }
        }
    }

    private static void resolveBindPoseCharBone(
            int idx,
            List<SourceBone> bones,
            Quaternionf rootRot,
            Vector3f[] outPos,
            Quaternionf[] outRot,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = bones.get(idx);
        int parent = bone.parentIndex();
        Quaternionf localRot = safeNormalize(bone.restQuat());

        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveBindPoseCharBone(parent, bones, rootRot, outPos, outRot, state);
            }
            outPos[idx] = outRot[parent].transform(new Vector3f(bone.restPos())).add(outPos[parent]);
            outRot[idx] = new Quaternionf(outRot[parent]).mul(localRot).normalize();
        } else {
            outPos[idx] = rootRot.transform(new Vector3f(bone.restPos()));
            outRot[idx] = new Quaternionf(rootRot).mul(localRot).normalize();
        }
        state[idx] = 2;
    }

    /**
     * Sagittal YZ-plane mirror of a rotation quaternion ({@code x -> -x}):
     * {@code mirrorX(qx, qy, qz, qw) = (+qx, -qy, -qz, +qw)}, strictly proper ({@code det = +1}).
     */
    private static Quaternionf mirrorX(Quaternionf q) {
        return new Quaternionf(q.x, -q.y, -q.z, q.w).normalize();
    }

    private static void mirrorXInPlace(Vector3f v) {
        v.x = -v.x;
    }

    private static float extractYTwistAngleRad(Quaternionf q) {
        // Swing-twist decomposition around +Y axis (0, 1, 0): twist = normalize(0, qy, 0, qw)
        float qy = q.y;
        float qw = q.w;
        float normSq = qy * qy + qw * qw;
        if (!Float.isFinite(normSq) || normSq < 1.0e-10f) {
            return 0.0f;
        }
        if (qw < 0.0f) {
            qy = -qy;
            qw = -qw;
        }
        return 2.0f * (float) Math.atan2(qy, qw);
    }

    private static Quaternionf dampAndClamp(Quaternionf q, float weight, float maxAngleRad) {
        Quaternionf unit = safeNormalize(q);
        if (unit.w < 0.0f) {
            unit.set(-unit.x, -unit.y, -unit.z, -unit.w);
        }
        Quaternionf damped = new Quaternionf().slerp(unit, clamp(weight, 0.0f, 1.0f)).normalize();
        return clampQuaternionAngle(damped, maxAngleRad);
    }

    private static Quaternionf clampQuaternionAngle(Quaternionf q, float maxAngleRad) {
        Quaternionf unit = safeNormalize(q);
        if (unit.w < 0.0f) {
            unit.set(-unit.x, -unit.y, -unit.z, -unit.w);
        }
        float halfAngle = (float) Math.acos(clamp(unit.w, -1.0f, 1.0f));
        float angle = 2.0f * halfAngle;
        if (angle <= maxAngleRad || angle < 1.0e-6f) {
            return unit;
        }
        float sinHalf = (float) Math.sqrt(Math.max(0.0f, 1.0f - unit.w * unit.w));
        if (sinHalf < 1.0e-6f) {
            return new Quaternionf();
        }
        return new Quaternionf().fromAxisAngleRad(
                unit.x / sinHalf,
                unit.y / sinHalf,
                unit.z / sinHalf,
                maxAngleRad
        ).normalize();
    }

    private static float quaternionAngleRad(Quaternionf q) {
        Quaternionf unit = safeNormalize(q);
        float absW = Math.min(1.0f, Math.abs(unit.w));
        return 2.0f * (float) Math.acos(absW);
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
        if (fromUnit == null || toUnit == null || !isFinite(fromUnit) || !isFinite(toUnit)) {
            return new Quaternionf();
        }
        Quaternionf q = new Quaternionf().rotationTo(fromUnit, toUnit);
        return safeNormalize(q);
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
        c2.div(l2);
        // Re-orthogonalize to ensure a clean right-handed rotation matrix
        c2.set(c0).cross(c1);
        if (c2.lengthSquared() < 1.0e-6f) {
            return new Quaternionf();
        }
        c2.normalize();
        c1.set(c2).cross(c0).normalize();
        Matrix3f rot3 = new Matrix3f(c0, c1, c2);
        return safeNormalize(new Quaternionf().setFromNormalized(rot3));
    }

    private static float extractUniformScale(Matrix4f mat, float fallback) {
        if (mat == null) {
            return fallback;
        }
        float lx = (float) Math.sqrt(mat.m00() * mat.m00() + mat.m01() * mat.m01() + mat.m02() * mat.m02());
        float ly = (float) Math.sqrt(mat.m10() * mat.m10() + mat.m11() * mat.m11() + mat.m12() * mat.m12());
        float lz = (float) Math.sqrt(mat.m20() * mat.m20() + mat.m21() * mat.m21() + mat.m22() * mat.m22());
        float avg = (lx + ly + lz) / 3.0f;
        return Float.isFinite(avg) && avg > 1.0e-6f ? avg : fallback;
    }

    private static @Nullable Matrix4f safeInvert(Matrix4f mat) {
        if (mat == null) {
            return null;
        }
        float det = mat.determinant();
        if (!Float.isFinite(det) || Math.abs(det) < 1.0e-12f) {
            return null;
        }
        Matrix4f inv = new Matrix4f(mat).invert();
        return isFinite(inv) ? inv : null;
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

    private static boolean isFinite(Matrix4f m) {
        return Float.isFinite(m.m00()) && Float.isFinite(m.m01()) && Float.isFinite(m.m02()) && Float.isFinite(m.m03())
                && Float.isFinite(m.m10()) && Float.isFinite(m.m11()) && Float.isFinite(m.m12()) && Float.isFinite(m.m13())
                && Float.isFinite(m.m20()) && Float.isFinite(m.m21()) && Float.isFinite(m.m22()) && Float.isFinite(m.m23())
                && Float.isFinite(m.m30()) && Float.isFinite(m.m31()) && Float.isFinite(m.m32()) && Float.isFinite(m.m33());
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
