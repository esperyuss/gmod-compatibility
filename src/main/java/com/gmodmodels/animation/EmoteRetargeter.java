package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.CanonicalValveBipedBind;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure JOML, 100% server-safe full-body emote retargeting, crossfading, timing, and vanilla
 * 6-DOF {@code HumanoidModel} pose extraction.
 *
 * <p>Retargets Source Engine ValveBiped emote animations (ActMod {@code .mdl}/{@code .ani}) and
 * built-in procedural emotes onto any ValveBiped, Bip01, or Mixamo playermodel with:
 * <ul>
 *     <li>Bind-direction limb alignment across all 23 {@link ValveBipedBone} slots + 30 fingers,</li>
 *     <li>Topological forward kinematics keeping {@link SourceBone#restPos()} untouched ({@code 0.0000} limb stretch),</li>
 *     <li>Proportional pelvis displacement and floor grounding with {@code >= 0.02} block safety clamp,</li>
 *     <li>Proper right-handed rotations ({@code det > 0}) and NaN-free skinning matrices.</li>
 * </ul>
 */
public final class EmoteRetargeter {

    private static final float HALF_PI = (float) (Math.PI / 2.0);
    private static final float TWO_PI = (float) (Math.PI * 2.0);
    private static final float PROCEDURAL_DEFAULT_DURATION_SEC = 3.0f;
    private static final float MIN_PELVIS_RATIO = 0.005f;
    private static final float MAX_PELVIS_RATIO = 0.25f;
    private static final float FLOOR_SAFETY_MIN_Y = 0.02f;
    private static final float VANILLA_PELVIS_HEIGHT_BLOCKS = 0.75f;
    private static final float VANILLA_LEG_LENGTH_BLOCKS = 0.75f;
    private static final int STUDIO_DELTA = 0x0004;

    /**
     * Source Engine canonical entity-space to Character-Space rotation ({@code Ry(-PI/2) * Rx(-PI/2)}):
     * maps Source {@code +X} (Entity Forward) -> {@code +Z_char}, {@code +Y} (Entity Left) -> {@code +X_char},
     * and {@code +Z} (Entity Up) -> {@code +Y_char}.
     *
     * <p>In Source Engine ({@code studiomdl}, HL2/GMod {@code m_anm}/{@code f_anm}, ActMod, DynaBase),
     * reference bind skeletons commonly face {@code -Y_src} while compiled animation sequences always
     * orient the animated root/pelvis in entity forward space ({@code +X_src}). Transforming bind poses
     * with {@link #deriveEmoteRootToChar} and animated poses with this entity-space basis removes the
     * spurious {@code +90 deg} bind-vs-animation yaw mismatch while remaining an exact no-op for
     * {@code +X_src}-forward bind rigs.
     */
    private static final Quaternionf SOURCE_ENTITY_TO_CHAR = new Quaternionf()
            .rotateY(-HALF_PI)
            .rotateX(-HALF_PI)
            .normalize();

    private static final Pattern VALVE_FINGER_PATTERN = Pattern.compile("finger([0-4])([12])?(?:$|[^0-9])");

    /**
     * Full 6-DOF vanilla Steve/Alex {@code HumanoidModel} emote pose in Minecraft {@code ModelPart}
     * ZYX Euler angles (radians) and grounded root translation offset (blocks).
     */
    public record VanillaEmotePose(
            Vector3f rootOffsetBlocks,
            Vector3f pelvisEulerRad,
            Vector3f bodyEulerRad,
            Vector3f headEulerRad,
            Vector3f rightArmEulerRad,
            Vector3f leftArmEulerRad,
            Vector3f rightLegEulerRad,
            Vector3f leftLegEulerRad,
            boolean valid
    ) {
        public static final VanillaEmotePose INVALID = new VanillaEmotePose(
                new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f(),
                new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f(),
                false
        );

        public VanillaEmotePose {
            rootOffsetBlocks = sanitizeVec(rootOffsetBlocks);
            pelvisEulerRad = sanitizeVec(pelvisEulerRad);
            bodyEulerRad = sanitizeVec(bodyEulerRad);
            headEulerRad = sanitizeVec(headEulerRad);
            rightArmEulerRad = sanitizeVec(rightArmEulerRad);
            leftArmEulerRad = sanitizeVec(leftArmEulerRad);
            rightLegEulerRad = sanitizeVec(rightLegEulerRad);
            leftLegEulerRad = sanitizeVec(leftLegEulerRad);
        }
    }

    private EmoteRetargeter() {
    }

    // -------------------------------------------------------------------------
    // Emote Sample Timing & One-Shot Lifecycle
    // -------------------------------------------------------------------------

    /**
     * Returns an {@link EmoteDefinition} with {@code looping} overridden to the requested mode.
     *
     * <p>When forcing one-shot playback ({@code looping == false}), ActMod intro-loop fields
     * ({@code introTimeSec}, {@code loopResetTimeSec}, {@code loopStartCycle}) are cleared so
     * {@link #computeEmoteSampleTime} and {@link #isOneShotFinished} treat it as a clean one-shot.
     */
    public static @Nullable EmoteDefinition withLoopOverride(@Nullable EmoteDefinition def, boolean looping) {
        if (def == null) {
            return null;
        }
        if (def.looping() == looping) {
            return def;
        }
        return new EmoteDefinition(
                def.id(),
                def.displayName(),
                def.category(),
                def.mdlPath(),
                def.sequenceName(),
                looping,
                looping ? def.introTimeSec() : 0.0f,
                looping ? def.loopResetTimeSec() : 0.0f,
                looping ? def.loopStartCycle() : 0.0f,
                def.traversal(),
                def.moveSpeed(),
                def.walkSequenceName(),
                def.soundStartPath(),
                def.soundLoopPath(),
                def.soundStartExtraPath(),
                def.soundStartExtraDelaySec(),
                def.iconPath(),
                def.builtinProcedural()
        );
    }

    /**
     * Computes the effective sequence sample time (seconds) for an emote at {@code elapsedSeconds}.
     *
     * <p>Supports ActMod intro-then-loop schedules ({@code introTimeSec / loopResetTimeSec / loopStartCycle}),
     * standard looping emotes modulo sequence duration, and one-shot emotes clamped to duration.
     */
    public static float computeEmoteSampleTime(
            @Nullable EmoteDefinition def,
            @Nullable SourceSequence seq,
            float elapsedSeconds
    ) {
        float elapsed = Float.isFinite(elapsedSeconds) ? Math.max(0.0f, elapsedSeconds) : 0.0f;
        float seqDuration = (seq != null && Float.isFinite(seq.durationSeconds()) && seq.durationSeconds() > 1.0e-6f)
                ? seq.durationSeconds()
                : 0.0f;

        if (def == null) {
            if (seqDuration <= 1.0e-6f) {
                return 0.0f;
            }
            return seq.isLooping() ? positiveMod(elapsed, seqDuration) : Math.min(elapsed, seqDuration);
        }

        float effectiveDuration = seqDuration > 1.0e-6f ? seqDuration : PROCEDURAL_DEFAULT_DURATION_SEC;

        boolean hasIntroLoop = def.introTimeSec() > 1.0e-4f
                && def.loopResetTimeSec() > 1.0e-4f
                && def.loopStartCycle() > 1.0e-6f;

        if (hasIntroLoop && def.looping()) {
            float durationForCycle = seqDuration > 1.0e-6f
                    ? seqDuration
                    : Math.max(def.introTimeSec(), def.loopResetTimeSec() / Math.max(0.01f, 1.0f - clamp(def.loopStartCycle(), 0.0f, 0.99f)));
            float introTime = def.introTimeSec();
            if (elapsed < introTime) {
                return Math.min(elapsed, durationForCycle);
            }
            float loopStartSec = clamp(def.loopStartCycle(), 0.0f, 0.999f) * durationForCycle;
            float loopPeriod = def.loopResetTimeSec();
            float afterIntro = elapsed - introTime;
            float loopOffset = positiveMod(afterIntro, loopPeriod);
            return Math.min(durationForCycle, loopStartSec + loopOffset);
        }

        if (def.looping()) {
            return positiveMod(elapsed, effectiveDuration);
        }
        return Math.min(elapsed, effectiveDuration);
    }

    /**
     * Returns {@code true} when a non-looping (one-shot) emote has reached or passed its duration.
     * Always returns {@code false} for looping emotes.
     */
    public static boolean isOneShotFinished(
            @Nullable EmoteDefinition def,
            @Nullable SourceSequence seq,
            float elapsedSeconds
    ) {
        if (!Float.isFinite(elapsedSeconds) || elapsedSeconds < 0.0f) {
            return false;
        }
        if (def == null) {
            if (seq == null || seq.isLooping()) {
                return false;
            }
            float dur = seq.durationSeconds() > 1.0e-6f ? seq.durationSeconds() : PROCEDURAL_DEFAULT_DURATION_SEC;
            return elapsedSeconds >= dur;
        }
        if (def.looping()) {
            return false;
        }
        float dur = (seq != null && seq.durationSeconds() > 1.0e-6f)
                ? seq.durationSeconds()
                : PROCEDURAL_DEFAULT_DURATION_SEC;
        return elapsedSeconds >= dur;
    }

    // -------------------------------------------------------------------------
    // Full-Body Source Playermodel Retargeting
    // -------------------------------------------------------------------------

    /**
     * Retargets a full-body emote (from an ActMod {@code .mdl}/{@code .ani} sequence or a built-in
     * procedural emote) onto {@code playerModel} with zero limb-length stretch and floor grounding.
     */
    public static ModelPoseResult retargetFullBody(
            @Nullable LoadedSourceModel playerModel,
            @Nullable ModelAppearanceConfig playerConfig,
            @Nullable LoadedSourceModel emoteRig,
            @Nullable SourceSequence emoteSeq,
            float elapsedSeconds,
            @Nullable EmoteDefinition def
    ) {
        if (playerModel == null || playerModel.bones().isEmpty()) {
            return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
        }

        ModelAppearanceConfig cfg = playerConfig != null ? playerConfig : ModelAppearanceConfig.DEFAULT;
        List<SourceBone> pBones = playerModel.bones();
        int pCount = pBones.size();

        float recScale = Float.isFinite(playerModel.recommendedScale()) && playerModel.recommendedScale() > 1.0e-5f
                ? playerModel.recommendedScale()
                : 1.0f;
        float cfgScale = Float.isFinite(cfg.scale()) && cfg.scale() > 1.0e-5f ? cfg.scale() : 1.0f;
        float playerTotalScale = recScale * cfgScale;

        float playerYawDeg = playerModel.rootYawOffsetDeg() - cfg.yawOffsetDeg();
        Quaternionf qRootP = new Quaternionf()
                .rotateY((float) Math.toRadians(Float.isFinite(playerYawDeg) ? playerYawDeg : 0.0f))
                .rotateX(-HALF_PI)
                .normalize();

        Vector3f[] pBindPosUnit = new Vector3f[pCount];
        Quaternionf[] pBindRotChar = new Quaternionf[pCount];
        solveBindPoseChar(pBones, qRootP, pBindPosUnit, pBindRotChar);

        Vector3f[] pBindPosBlocks = new Vector3f[pCount];
        for (int i = 0; i < pCount; i++) {
            pBindPosBlocks[i] = new Vector3f(pBindPosUnit[i]).mul(playerTotalScale);
        }

        MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(pBones);

        boolean useProcedural = (def != null && def.builtinProcedural())
                || emoteRig == null
                || emoteSeq == null
                || emoteRig.bones().isEmpty()
                || emoteSeq.frames().isEmpty();

        if (useProcedural) {
            return evaluateProceduralSourceEmote(
                    pBones, pRig, pBindPosBlocks, pBindRotChar, playerTotalScale, elapsedSeconds, def
            );
        }

        emoteRig = CanonicalValveBipedBind.repairRigIfDegenerate(emoteRig);
        List<SourceBone> eBones = emoteRig.bones();
        int eCount = eBones.size();
        MappedSkeleton eRig = ValveBipedMapper.mapSkeleton(eBones);

        float sampleTime = computeEmoteSampleTime(def, emoteSeq, elapsedSeconds);
        Vector3f[] eLocalPos = MdlSequencePlayer.allocateBindPositions(emoteRig);
        Quaternionf[] eLocalRot = MdlSequencePlayer.allocateBindRotations(emoteRig);
        MdlSequencePlayer.sample(emoteRig, emoteSeq, sampleTime, false, eLocalPos, eLocalRot);

        Matrix4f[] eBindSrc = solveSourcePoseWorld(eBones, null, null);
        Matrix4f[] eAnimSrc = solveSourcePoseWorld(eBones, eLocalPos, eLocalRot);

        Quaternionf qBindToChar = deriveEmoteRootToChar(eRig, eBindSrc);
        Quaternionf qAnimToChar = deriveEmoteAnimToChar(eBones, eRig, emoteSeq, qBindToChar);

        Vector3f[] eBindPosChar = new Vector3f[eCount];
        Quaternionf[] eBindRotChar = new Quaternionf[eCount];
        Vector3f[] eAnimPosChar = new Vector3f[eCount];
        Quaternionf[] eAnimRotChar = new Quaternionf[eCount];
        for (int i = 0; i < eCount; i++) {
            eBindPosChar[i] = qBindToChar.transform(eBindSrc[i].getTranslation(new Vector3f()), new Vector3f());
            eBindRotChar[i] = new Quaternionf(qBindToChar).mul(extractUnitRotation(eBindSrc[i])).normalize();
            eAnimPosChar[i] = qAnimToChar.transform(eAnimSrc[i].getTranslation(new Vector3f()), new Vector3f());
            eAnimRotChar[i] = new Quaternionf(qAnimToChar).mul(extractUnitRotation(eAnimSrc[i])).normalize();
        }

        Quaternionf[] targetWorldRot = new Quaternionf[pCount];
        EnumMap<ValveBipedBone, Quaternionf> slotAlignQuats = new EnumMap<>(ValveBipedBone.class);

        // 1. Spine, Pelvis, Neck, Head, Clavicles: delta_s * pBindRotChar[t]
        ValveBipedBone[] directDeltaSlots = {
                ValveBipedBone.PELVIS,
                ValveBipedBone.SPINE,
                ValveBipedBone.SPINE1,
                ValveBipedBone.SPINE2,
                ValveBipedBone.SPINE4,
                ValveBipedBone.NECK,
                ValveBipedBone.HEAD,
                ValveBipedBone.L_CLAVICLE,
                ValveBipedBone.R_CLAVICLE
        };
        for (ValveBipedBone slot : directDeltaSlots) {
            int tIdx = pRig.indexOf(slot);
            int sIdx = eRig.indexOf(slot);
            if (tIdx >= 0 && sIdx >= 0) {
                Quaternionf delta = computeDelta(eBindRotChar[sIdx], eAnimRotChar[sIdx]);
                targetWorldRot[tIdx] = new Quaternionf(delta).mul(pBindRotChar[tIdx]).normalize();
            }
        }

        // Spine4 -> Spine2 fallback for rigs like Mixamo lacking Spine4
        if (!pRig.has(ValveBipedBone.SPINE4) && eRig.has(ValveBipedBone.SPINE4) && pRig.has(ValveBipedBone.SPINE2)) {
            int tIdx = pRig.indexOf(ValveBipedBone.SPINE2);
            int sIdx = eRig.indexOf(ValveBipedBone.SPINE4);
            if (targetWorldRot[tIdx] == null) {
                Quaternionf delta = computeDelta(eBindRotChar[sIdx], eAnimRotChar[sIdx]);
                targetWorldRot[tIdx] = new Quaternionf(delta).mul(pBindRotChar[tIdx]).normalize();
            }
        }

        // 2. Arms (L & R): UPPERARM, FOREARM with limb bind alignment; HAND + fingers inherit FOREARM qAlign
        retargetArmSide(
                pBones, eBones, pRig, eRig, true,
                pBindPosBlocks, pBindRotChar, eBindPosChar, eBindRotChar, eAnimRotChar,
                slotAlignQuats, targetWorldRot
        );
        retargetArmSide(
                pBones, eBones, pRig, eRig, false,
                pBindPosBlocks, pBindRotChar, eBindPosChar, eBindRotChar, eAnimRotChar,
                slotAlignQuats, targetWorldRot
        );

        // 3. Legs (L & R): THIGH, CALF, FOOT with limb bind alignment; TOE inherits FOOT qAlign
        retargetLegSide(
                pRig, eRig, true,
                pBindPosBlocks, pBindRotChar, eBindPosChar, eBindRotChar, eAnimRotChar,
                slotAlignQuats, targetWorldRot
        );
        retargetLegSide(
                pRig, eRig, false,
                pBindPosBlocks, pBindRotChar, eBindPosChar, eBindRotChar, eAnimRotChar,
                slotAlignQuats, targetWorldRot
        );

        // 4. Proportional Pelvis Displacement
        int pPelvisIdx = pRig.indexOf(ValveBipedBone.PELVIS);
        int ePelvisIdx = eRig.indexOf(ValveBipedBone.PELVIS);
        float pBindMinFootY = measureMinFootY(pRig, pBindPosBlocks);
        float eBindMinFootY = measureMinFootY(eRig, eBindPosChar);
        float eAnimMinFootY = measureMinFootY(eRig, eAnimPosChar);

        float hTargetPelvisToFeet = (pPelvisIdx >= 0)
                ? Math.max(0.05f, pBindPosBlocks[pPelvisIdx].y - pBindMinFootY)
                : 0.90f * playerTotalScale;
        float hEmotePelvisToFeet = (ePelvisIdx >= 0)
                ? Math.max(1.0e-3f, eBindPosChar[ePelvisIdx].y - eBindMinFootY)
                : 38.0f;
        float pelvisRatio = clamp(hTargetPelvisToFeet / Math.max(hEmotePelvisToFeet, 1.0e-3f), MIN_PELVIS_RATIO, MAX_PELVIS_RATIO);

        Vector3f pelvisTargetPos = null;
        if (pPelvisIdx >= 0 && ePelvisIdx >= 0) {
            Vector3f dPelvisEmote = new Vector3f(eAnimPosChar[ePelvisIdx]).sub(eBindPosChar[ePelvisIdx]);
            if (isFinite(dPelvisEmote)) {
                pelvisTargetPos = new Vector3f(pBindPosBlocks[pPelvisIdx]).fma(pelvisRatio, dPelvisEmote);
            }
        }

        // 5. Topological FK rebuild (bone.restPos() untouched -> 0.0000 limb stretch!)
        Matrix4f[] outWorld = rebuildFullBodyFk(
                pBones, pBindPosBlocks, pBindRotChar, targetWorldRot,
                pPelvisIdx, pelvisTargetPos, playerTotalScale
        );

        // 6. Floor grounding shift + floor-safety clamp (minAllMappedJointsY >= 0.02f)
        float emoteLiftY = Math.max(0.0f, (eAnimMinFootY - eBindMinFootY) * pelvisRatio);
        float animMinFootY = measureMinFootYFromMatrices(pRig, outWorld);
        float dy = (pBindMinFootY + emoteLiftY) - animMinFootY;

        float minAllMappedY = measureMinMappedJointY(pRig, outWorld) + dy;
        if (minAllMappedY < FLOOR_SAFETY_MIN_Y) {
            dy += (FLOOR_SAFETY_MIN_Y - minAllMappedY);
        }
        if (Float.isFinite(dy) && Math.abs(dy) > 1.0e-6f) {
            for (int i = 0; i < pCount; i++) {
                outWorld[i].m31(outWorld[i].m31() + dy);
            }
        }

        // 7. Recompute skinning matrices cleanly with NaN guard
        return finalizePose(pBones, outWorld, pBindPosBlocks, pBindRotChar, playerTotalScale);
    }

    // -------------------------------------------------------------------------
    // Pose Crossfade
    // -------------------------------------------------------------------------

    /**
     * Smoothly blends two {@link ModelPoseResult}s using cubic {@code smoothstep(alpha)}
     * (SLERP world rotations + LERP world translations + LERP uniform scale), then recomputes
     * skinning matrices from {@code playerModel.bones()}.
     */
    public static ModelPoseResult crossfadePoses(
            @Nullable ModelPoseResult from,
            @Nullable ModelPoseResult to,
            float alpha,
            @Nullable LoadedSourceModel playerModel
    ) {
        if (from == null && to == null) {
            return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
        }
        if (from == null || from.worldBoneMatrices().length == 0) {
            return copyPose(to);
        }
        if (to == null || to.worldBoneMatrices().length == 0) {
            return copyPose(from);
        }

        float rawT = Float.isFinite(alpha) ? clamp(alpha, 0.0f, 1.0f) : 1.0f;
        float t = smoothstep(rawT);
        if (t <= 1.0e-6f) {
            return copyPose(from);
        }
        if (t >= 1.0f - 1.0e-6f) {
            return copyPose(to);
        }

        Matrix4f[] fromW = from.worldBoneMatrices();
        Matrix4f[] toW = to.worldBoneMatrices();
        int count = Math.min(fromW.length, toW.length);
        List<SourceBone> bones = playerModel != null ? playerModel.bones() : List.of();

        Matrix4f[] outWorld = new Matrix4f[count];
        Matrix4f[] outSkinning = new Matrix4f[count];

        Vector3f posA = new Vector3f();
        Vector3f posB = new Vector3f();
        Vector3f posOut = new Vector3f();
        Quaternionf rotOut = new Quaternionf();

        for (int i = 0; i < count; i++) {
            Matrix4f mA = fromW[i] != null ? fromW[i] : new Matrix4f();
            Matrix4f mB = toW[i] != null ? toW[i] : new Matrix4f();

            mA.getTranslation(posA);
            mB.getTranslation(posB);
            posA.lerp(posB, t, posOut);

            Quaternionf rotA = extractUnitRotation(mA);
            Quaternionf rotB = extractUnitRotation(mB);
            if (rotA.dot(rotB) < 0.0f) {
                rotA.set(-rotA.x, -rotA.y, -rotA.z, -rotA.w);
            }
            rotA.slerp(rotB, t, rotOut).normalize();

            float scaleA = extractUniformScale(mA, 1.0f);
            float scaleB = extractUniformScale(mB, 1.0f);
            float scaleOut = scaleA + (scaleB - scaleA) * t;
            if (!Float.isFinite(scaleOut) || scaleOut <= 1.0e-6f) {
                scaleOut = 1.0f;
            }

            outWorld[i] = new Matrix4f().translationRotateScale(posOut, rotOut, scaleOut);
            if (i < bones.size()) {
                outSkinning[i] = new Matrix4f(outWorld[i]).mul(bones.get(i).poseToBone());
            } else {
                outSkinning[i] = new Matrix4f(outWorld[i]);
            }
        }

        Map<String, Float> blendedFlex = blendFlexWeights(from.resolvedFlexWeights(), to.resolvedFlexWeights(), t);
        return new ModelPoseResult(outSkinning, outWorld, blendedFlex);
    }

    // -------------------------------------------------------------------------
    // Vanilla Steve/Alex 6-DOF Emote Pose Extraction
    // -------------------------------------------------------------------------

    /**
     * Extracts a full 6-DOF vanilla Steve/Alex {@link VanillaEmotePose} (grounded root offset +
     * pelvis, body, head, rightArm, leftArm, rightLeg, leftLeg ZYX Euler radians) from either an
     * ActMod {@code .mdl}/{@code .ani} sequence or a built-in procedural emote.
     */
    public static VanillaEmotePose computeVanillaPlayerPose(
            @Nullable LoadedSourceModel emoteRig,
            @Nullable SourceSequence emoteSeq,
            float elapsedSeconds,
            @Nullable EmoteDefinition def
    ) {
        boolean useProcedural = (def != null && def.builtinProcedural())
                || emoteRig == null
                || emoteSeq == null
                || emoteRig.bones().isEmpty()
                || emoteSeq.frames().isEmpty();

        if (useProcedural) {
            return computeProceduralVanillaPose(elapsedSeconds, def);
        }

        emoteRig = CanonicalValveBipedBind.repairRigIfDegenerate(emoteRig);
        List<SourceBone> eBones = emoteRig.bones();
        int eCount = eBones.size();
        MappedSkeleton eRig = ValveBipedMapper.mapSkeleton(eBones);

        float sampleTime = computeEmoteSampleTime(def, emoteSeq, elapsedSeconds);
        Vector3f[] eLocalPos = MdlSequencePlayer.allocateBindPositions(emoteRig);
        Quaternionf[] eLocalRot = MdlSequencePlayer.allocateBindRotations(emoteRig);
        MdlSequencePlayer.sample(emoteRig, emoteSeq, sampleTime, false, eLocalPos, eLocalRot);

        Matrix4f[] eBindSrc = solveSourcePoseWorld(eBones, null, null);
        Matrix4f[] eAnimSrc = solveSourcePoseWorld(eBones, eLocalPos, eLocalRot);

        Quaternionf qBindToChar = deriveEmoteRootToChar(eRig, eBindSrc);
        Quaternionf qAnimToChar = deriveEmoteAnimToChar(eBones, eRig, emoteSeq, qBindToChar);

        Vector3f[] eBindPosChar = new Vector3f[eCount];
        Quaternionf[] eBindRotChar = new Quaternionf[eCount];
        Vector3f[] eAnimPosChar = new Vector3f[eCount];
        Quaternionf[] eAnimRotChar = new Quaternionf[eCount];
        for (int i = 0; i < eCount; i++) {
            eBindPosChar[i] = qBindToChar.transform(eBindSrc[i].getTranslation(new Vector3f()), new Vector3f());
            eBindRotChar[i] = new Quaternionf(qBindToChar).mul(extractUnitRotation(eBindSrc[i])).normalize();
            eAnimPosChar[i] = qAnimToChar.transform(eAnimSrc[i].getTranslation(new Vector3f()), new Vector3f());
            eAnimRotChar[i] = new Quaternionf(qAnimToChar).mul(extractUnitRotation(eAnimSrc[i])).normalize();
        }

        // 1. Pelvis rotation
        int pelvisIdx = eRig.indexOf(ValveBipedBone.PELVIS);
        Quaternionf deltaPelvis = (pelvisIdx >= 0)
                ? computeDelta(eBindRotChar[pelvisIdx], eAnimRotChar[pelvisIdx])
                : new Quaternionf();
        Quaternionf invDeltaPelvis = new Quaternionf(deltaPelvis).conjugate().normalize();
        Vector3f pelvisEuler = charQuatToModelPartEulerZYX(deltaPelvis);

        // 2. Body (torso) rotation in pelvis-local space
        int spineIdx = firstPresent(eRig, ValveBipedBone.SPINE4, ValveBipedBone.SPINE2, ValveBipedBone.SPINE1, ValveBipedBone.SPINE);
        Quaternionf deltaSpineWorld = (spineIdx >= 0)
                ? computeDelta(eBindRotChar[spineIdx], eAnimRotChar[spineIdx])
                : new Quaternionf(deltaPelvis);
        Quaternionf deltaSpineRel = new Quaternionf(invDeltaPelvis).mul(deltaSpineWorld).normalize();
        Vector3f bodyEuler = charQuatToModelPartEulerZYX(deltaSpineRel);

        // 3. Head rotation in pelvis-local space
        int headIdx = firstPresent(eRig, ValveBipedBone.HEAD, ValveBipedBone.NECK);
        Quaternionf deltaHeadWorld = (headIdx >= 0)
                ? computeDelta(eBindRotChar[headIdx], eAnimRotChar[headIdx])
                : new Quaternionf(deltaSpineWorld);
        Quaternionf deltaHeadRel = new Quaternionf(invDeltaPelvis).mul(deltaHeadWorld).normalize();
        Vector3f headEuler = charQuatToModelPartEulerZYX(deltaHeadRel);

        // 4. Right & Left Arms via 60/40 upperArm + shoulder->hand chord in pelvis-local space
        Vector3f rightArmEuler = computeVanillaArmEuler(
                eRig, eAnimPosChar, invDeltaPelvis,
                ValveBipedBone.R_UPPERARM, ValveBipedBone.R_FOREARM, ValveBipedBone.R_HAND
        );
        Vector3f leftArmEuler = computeVanillaArmEuler(
                eRig, eAnimPosChar, invDeltaPelvis,
                ValveBipedBone.L_UPPERARM, ValveBipedBone.L_FOREARM, ValveBipedBone.L_HAND
        );

        // 5. Right & Left Legs via thigh->foot chord in pelvis-local space
        Vector3f rLegDirWorld = computeLegDirectionWorld(eRig, eAnimPosChar, ValveBipedBone.R_THIGH, ValveBipedBone.R_CALF, ValveBipedBone.R_FOOT);
        Vector3f lLegDirWorld = computeLegDirectionWorld(eRig, eAnimPosChar, ValveBipedBone.L_THIGH, ValveBipedBone.L_CALF, ValveBipedBone.L_FOOT);

        Vector3f rLegDirLocal = invDeltaPelvis.transform(new Vector3f(rLegDirWorld), new Vector3f()).normalize();
        Vector3f lLegDirLocal = invDeltaPelvis.transform(new Vector3f(lLegDirWorld), new Vector3f()).normalize();
        Vector3f rightLegEuler = directionCharToVanillaEulerZYX(rLegDirLocal);
        Vector3f leftLegEuler = directionCharToVanillaEulerZYX(lLegDirLocal);

        // 6. Grounded root offset in blocks
        float eBindMinFootY = measureMinFootY(eRig, eBindPosChar);
        float eAnimMinFootY = measureMinFootY(eRig, eAnimPosChar);
        float hEmotePelvisToFeet = (pelvisIdx >= 0)
                ? Math.max(1.0e-3f, eBindPosChar[pelvisIdx].y - eBindMinFootY)
                : 38.0f;
        float vanillaRatio = clamp(VANILLA_PELVIS_HEIGHT_BLOCKS / hEmotePelvisToFeet, MIN_PELVIS_RATIO, MAX_PELVIS_RATIO);

        Vector3f dPelvisBlocks = new Vector3f();
        if (pelvisIdx >= 0) {
            dPelvisBlocks.set(eAnimPosChar[pelvisIdx]).sub(eBindPosChar[pelvisIdx]).mul(vanillaRatio);
        }
        float emoteLiftY = Math.max(0.0f, (eAnimMinFootY - eBindMinFootY) * vanillaRatio);
        float minFootYRel = Math.min(rLegDirWorld.y, lLegDirWorld.y) * VANILLA_LEG_LENGTH_BLOCKS;
        float groundedY = emoteLiftY - VANILLA_PELVIS_HEIGHT_BLOCKS - minFootYRel;
        groundedY = clamp(groundedY, -0.55f, 1.50f);

        Vector3f rootOffset = new Vector3f(
                clamp(dPelvisBlocks.x, -1.5f, 1.5f),
                groundedY,
                clamp(dPelvisBlocks.z, -1.5f, 1.5f)
        );

        return new VanillaEmotePose(
                rootOffset, pelvisEuler, bodyEuler, headEuler,
                rightArmEuler, leftArmEuler, rightLegEuler, leftLegEuler,
                true
        );
    }

    // -------------------------------------------------------------------------
    // Built-In Procedural Emotes (Source Playermodel + Vanilla Steve/Alex)
    // -------------------------------------------------------------------------

    private enum ProceduralArchetype {
        WAVE,
        DANCE,
        SIT,
        CHEER
    }

    private static ProceduralArchetype resolveProceduralArchetype(@Nullable EmoteDefinition def) {
        String id = (def != null && def.id() != null) ? def.id().trim().toLowerCase(Locale.ROOT) : "";
        if (id.contains("dance")) {
            return ProceduralArchetype.DANCE;
        }
        if (id.contains("sit")) {
            return ProceduralArchetype.SIT;
        }
        if (id.contains("cheer") || id.contains("celebrat") || id.contains("clap") || id.contains("jump")) {
            return ProceduralArchetype.CHEER;
        }
        return ProceduralArchetype.WAVE;
    }

    private static ModelPoseResult evaluateProceduralSourceEmote(
            List<SourceBone> pBones,
            MappedSkeleton pRig,
            Vector3f[] pBindPosBlocks,
            Quaternionf[] pBindRotChar,
            float playerTotalScale,
            float elapsedSeconds,
            @Nullable EmoteDefinition def
    ) {
        ProceduralArchetype kind = resolveProceduralArchetype(def);
        float sampleTime = computeEmoteSampleTime(def, null, elapsedSeconds);
        // Exact 3.0s periodic base angular frequency so procedural loops have zero seam
        float w = TWO_PI / PROCEDURAL_DEFAULT_DURATION_SEC;
        float phase = sampleTime * w;

        int pCount = pBones.size();
        Quaternionf[] targetWorldRot = new Quaternionf[pCount];
        Vector3f pelvisDeltaOffset = new Vector3f();
        float desiredLiftY = 0.0f;

        // Character-space rotation deltas for torso/pelvis/head & target limb directions
        Quaternionf qPelvis = new Quaternionf();
        Quaternionf qSpine = new Quaternionf();
        Quaternionf qHead = new Quaternionf();

        Vector3f rUpperDir = new Vector3f(-0.18f, -0.96f, 0.20f);
        Vector3f rForearmDir = new Vector3f(-0.12f, -0.94f, 0.32f);
        Vector3f lUpperDir = new Vector3f(0.18f, -0.96f, 0.20f);
        Vector3f lForearmDir = new Vector3f(0.12f, -0.94f, 0.32f);
        Vector3f rThighDir = new Vector3f(-0.04f, -0.99f, 0.05f);
        Vector3f rCalfDir = new Vector3f(-0.04f, -0.99f, -0.05f);
        Vector3f lThighDir = new Vector3f(0.04f, -0.99f, 0.05f);
        Vector3f lCalfDir = new Vector3f(0.04f, -0.99f, -0.05f);

        switch (kind) {
            case WAVE -> {
                float waveOsc = (float) Math.sin(phase * 3.0f);
                float sway = (float) Math.sin(phase) * 0.06f;
                qPelvis.rotateZ(-sway * 0.6f);
                qSpine.rotateZ(-0.08f - sway).rotateY(-0.12f);
                qHead.rotateZ(0.10f + sway * 0.8f).rotateX(-0.06f).rotateY(0.12f);

                // Right arm raised high & waving enthusiastically
                rUpperDir.set(-0.62f, 0.68f, 0.38f);
                rForearmDir.set(-0.22f + waveOsc * 0.45f, 0.88f, 0.35f);
                // Left arm relaxed at hip
                lUpperDir.set(0.22f, -0.95f, 0.16f);
                lForearmDir.set(0.08f, -0.88f, 0.46f);
            }
            case DANCE -> {
                float beat = (float) Math.sin(phase * 2.0f);
                float beat2 = (float) Math.sin(phase * 4.0f);
                float cosBeat = (float) Math.cos(phase * 2.0f);

                pelvisDeltaOffset.set(beat * 0.09f, -0.06f + Math.abs(beat) * 0.05f, 0.0f);
                qPelvis.rotateY(beat * 0.24f).rotateZ(beat * 0.10f);
                qSpine.rotateY(-beat * 0.18f).rotateZ(-beat * 0.12f).rotateX(0.08f + beat2 * 0.05f);
                qHead.rotateY(beat * 0.14f).rotateZ(cosBeat * 0.12f).rotateX(-0.05f + beat2 * 0.06f);

                // Alternating groove arm pumps
                rUpperDir.set(-0.55f - beat * 0.20f, -0.25f + beat * 0.55f, 0.72f);
                rForearmDir.set(0.20f + beat * 0.35f, 0.55f + beat * 0.35f, 0.72f);
                lUpperDir.set(0.55f - beat * 0.20f, -0.25f - beat * 0.55f, 0.72f);
                lForearmDir.set(-0.20f + beat * 0.35f, 0.55f - beat * 0.35f, 0.72f);

                // Rhythmic knee bounce & weight shift
                float rKnee = Math.max(0.0f, beat);
                float lKnee = Math.max(0.0f, -beat);
                rThighDir.set(-0.14f, -0.90f, 0.38f + rKnee * 0.28f);
                rCalfDir.set(-0.10f, -0.96f, -0.22f - rKnee * 0.20f);
                lThighDir.set(0.14f, -0.90f, 0.38f + lKnee * 0.28f);
                lCalfDir.set(0.10f, -0.96f, -0.22f - lKnee * 0.20f);
            }
            case SIT -> {
                float breathe = (float) Math.sin(phase) * 0.03f;
                float look = (float) Math.sin(phase) * 0.18f;
                qPelvis.rotateX(-0.12f);
                qSpine.rotateX(0.08f + breathe);
                qHead.rotateY(look).rotateX(0.04f);

                // Relaxed hands resting near knees/ground
                rUpperDir.set(-0.22f, -0.82f, 0.52f);
                rForearmDir.set(0.05f, -0.58f, 0.81f);
                lUpperDir.set(0.22f, -0.82f, 0.52f);
                lForearmDir.set(-0.05f, -0.58f, 0.81f);

                // Seated legs angled forward
                rThighDir.set(-0.20f, -0.18f, 0.96f);
                rCalfDir.set(-0.16f, -0.78f, 0.60f);
                lThighDir.set(0.20f, -0.18f, 0.96f);
                lCalfDir.set(0.16f, -0.78f, 0.60f);
            }
            case CHEER -> {
                float pump = (float) Math.sin(phase * 2.0f);
                float hop = Math.max(0.0f, (float) Math.sin(phase * 2.0f));
                int pelvisIdx = pRig.indexOf(ValveBipedBone.PELVIS);
                float hPelvis = pelvisIdx >= 0
                        ? Math.max(0.25f, pBindPosBlocks[pelvisIdx].y - measureMinFootY(pRig, pBindPosBlocks))
                        : 0.90f;
                desiredLiftY = hop * 0.22f * clamp(hPelvis / 0.90f, 0.3f, 2.0f);
                qPelvis.rotateX(-0.06f * hop);
                qSpine.rotateX(-0.12f - 0.08f * pump).rotateZ(pump * 0.06f);
                qHead.rotateX(-0.18f - 0.06f * hop);

                // Both arms thrust high overhead in V-shape celebration
                rUpperDir.set(-0.48f, 0.82f + pump * 0.12f, 0.26f);
                rForearmDir.set(-0.25f, 0.92f, 0.28f + pump * 0.14f);
                lUpperDir.set(0.48f, 0.82f - pump * 0.12f, 0.26f);
                lForearmDir.set(0.25f, 0.92f, 0.28f - pump * 0.14f);

                // Energetic athletic stance / hop bend
                rThighDir.set(-0.16f, -0.94f, 0.28f * hop);
                rCalfDir.set(-0.14f, -0.92f, -0.34f * hop);
                lThighDir.set(0.16f, -0.94f, 0.28f * hop);
                lCalfDir.set(0.14f, -0.92f, -0.34f * hop);
            }
        }

        // Compose hierarchical torso world deltas
        Quaternionf qSpineWorld = new Quaternionf(qPelvis).mul(qSpine).normalize();
        Quaternionf qHeadWorld = new Quaternionf(qSpineWorld).mul(qHead).normalize();

        applyDirectSlotRotation(pRig, ValveBipedBone.PELVIS, qPelvis, pBindRotChar, targetWorldRot);
        applyDirectSlotRotation(pRig, ValveBipedBone.SPINE, slerpIdentity(qSpineWorld, 0.35f), pBindRotChar, targetWorldRot);
        applyDirectSlotRotation(pRig, ValveBipedBone.SPINE1, slerpIdentity(qSpineWorld, 0.65f), pBindRotChar, targetWorldRot);
        applyDirectSlotRotation(pRig, ValveBipedBone.SPINE2, slerpIdentity(qSpineWorld, 0.85f), pBindRotChar, targetWorldRot);
        applyDirectSlotRotation(pRig, ValveBipedBone.SPINE4, qSpineWorld, pBindRotChar, targetWorldRot);
        applyDirectSlotRotation(pRig, ValveBipedBone.NECK, slerpQuat(qSpineWorld, qHeadWorld, 0.5f), pBindRotChar, targetWorldRot);
        applyDirectSlotRotation(pRig, ValveBipedBone.HEAD, qHeadWorld, pBindRotChar, targetWorldRot);

        // Aim arms & legs using bind-direction alignment so T-pose / A-pose / Mixamo match identically
        applyProceduralLimb(pRig, ValveBipedBone.R_UPPERARM, ValveBipedBone.R_FOREARM, ValveBipedBone.R_HAND,
                rUpperDir, rForearmDir, pBindPosBlocks, pBindRotChar, targetWorldRot);
        applyProceduralLimb(pRig, ValveBipedBone.L_UPPERARM, ValveBipedBone.L_FOREARM, ValveBipedBone.L_HAND,
                lUpperDir, lForearmDir, pBindPosBlocks, pBindRotChar, targetWorldRot);
        applyProceduralLimb(pRig, ValveBipedBone.R_THIGH, ValveBipedBone.R_CALF, ValveBipedBone.R_FOOT,
                rThighDir, rCalfDir, pBindPosBlocks, pBindRotChar, targetWorldRot);
        applyProceduralLimb(pRig, ValveBipedBone.L_THIGH, ValveBipedBone.L_CALF, ValveBipedBone.L_FOOT,
                lThighDir, lCalfDir, pBindPosBlocks, pBindRotChar, targetWorldRot);

        int pPelvisIdx = pRig.indexOf(ValveBipedBone.PELVIS);
        Vector3f pelvisTargetPos = (pPelvisIdx >= 0)
                ? new Vector3f(pBindPosBlocks[pPelvisIdx]).add(pelvisDeltaOffset)
                : null;

        Matrix4f[] outWorld = rebuildFullBodyFk(
                pBones, pBindPosBlocks, pBindRotChar, targetWorldRot,
                pPelvisIdx, pelvisTargetPos, playerTotalScale
        );

        // Grounding + floor-safety clamp
        float pBindMinFootY = measureMinFootY(pRig, pBindPosBlocks);
        float animMinFootY = measureMinFootYFromMatrices(pRig, outWorld);
        float dy = (pBindMinFootY + desiredLiftY) - animMinFootY;
        float minAllMappedY = measureMinMappedJointY(pRig, outWorld) + dy;
        if (minAllMappedY < FLOOR_SAFETY_MIN_Y) {
            dy += (FLOOR_SAFETY_MIN_Y - minAllMappedY);
        }
        if (Float.isFinite(dy) && Math.abs(dy) > 1.0e-6f) {
            for (int i = 0; i < pCount; i++) {
                outWorld[i].m31(outWorld[i].m31() + dy);
            }
        }

        return finalizePose(pBones, outWorld, pBindPosBlocks, pBindRotChar, playerTotalScale);
    }

    private static VanillaEmotePose computeProceduralVanillaPose(float elapsedSeconds, @Nullable EmoteDefinition def) {
        ProceduralArchetype kind = resolveProceduralArchetype(def);
        float sampleTime = computeEmoteSampleTime(def, null, elapsedSeconds);
        float w = TWO_PI / PROCEDURAL_DEFAULT_DURATION_SEC;
        float phase = sampleTime * w;

        Quaternionf qPelvis = new Quaternionf();
        Quaternionf qBody = new Quaternionf();
        Quaternionf qHead = new Quaternionf();
        Vector3f rootOffset = new Vector3f();

        Vector3f rArmDir = new Vector3f(-0.15f, -0.97f, 0.18f);
        Vector3f lArmDir = new Vector3f(0.15f, -0.97f, 0.18f);
        Vector3f rLegDir = new Vector3f(-0.04f, -0.99f, 0.04f);
        Vector3f lLegDir = new Vector3f(0.04f, -0.99f, 0.04f);

        switch (kind) {
            case WAVE -> {
                float waveOsc = (float) Math.sin(phase * 3.0f);
                float sway = (float) Math.sin(phase) * 0.05f;
                qPelvis.rotateZ(-sway * 0.5f);
                qBody.rotateZ(-0.08f - sway).rotateY(-0.10f);
                qHead.rotateZ(0.10f + sway).rotateX(-0.06f).rotateY(0.12f);

                rArmDir.set(-0.46f + waveOsc * 0.34f, 0.80f, 0.34f);
                lArmDir.set(0.18f, -0.94f, 0.24f);
            }
            case DANCE -> {
                float beat = (float) Math.sin(phase * 2.0f);
                float beat2 = (float) Math.sin(phase * 4.0f);
                float cosBeat = (float) Math.cos(phase * 2.0f);

                qPelvis.rotateY(beat * 0.22f).rotateZ(beat * 0.10f);
                qBody.rotateY(-beat * 0.18f).rotateZ(-beat * 0.10f).rotateX(0.08f + beat2 * 0.05f);
                qHead.rotateY(beat * 0.14f).rotateZ(cosBeat * 0.12f).rotateX(-0.04f + beat2 * 0.05f);

                rArmDir.set(-0.35f + beat * 0.25f, 0.15f + beat * 0.65f, 0.72f);
                lArmDir.set(0.35f + beat * 0.25f, 0.15f - beat * 0.65f, 0.72f);

                float rStep = Math.max(0.0f, beat);
                float lStep = Math.max(0.0f, -beat);
                rLegDir.set(-0.14f, -0.92f, 0.26f * rStep);
                lLegDir.set(0.14f, -0.92f, 0.26f * lStep);
                rootOffset.set(beat * 0.08f, -0.05f + Math.abs(beat) * 0.05f, 0.0f);
            }
            case SIT -> {
                float breathe = (float) Math.sin(phase) * 0.03f;
                float look = (float) Math.sin(phase) * 0.18f;
                qPelvis.rotateX(-0.08f);
                qBody.rotateX(0.06f + breathe);
                qHead.rotateY(look).rotateX(0.04f);

                rArmDir.set(-0.16f, -0.74f, 0.65f);
                lArmDir.set(0.16f, -0.74f, 0.65f);
                rLegDir.set(-0.18f, -0.22f, 0.96f);
                lLegDir.set(0.18f, -0.22f, 0.96f);
                rootOffset.set(0.0f, -0.46f, 0.0f);
            }
            case CHEER -> {
                float pump = (float) Math.sin(phase * 2.0f);
                float hop = Math.max(0.0f, (float) Math.sin(phase * 2.0f));
                qPelvis.rotateX(-0.05f * hop);
                qBody.rotateX(-0.10f - 0.06f * pump).rotateZ(pump * 0.05f);
                qHead.rotateX(-0.16f - 0.05f * hop);

                rArmDir.set(-0.42f, 0.88f + pump * 0.08f, 0.26f);
                lArmDir.set(0.42f, 0.88f - pump * 0.08f, 0.26f);
                rLegDir.set(-0.16f, -0.96f, -0.14f * hop);
                lLegDir.set(0.16f, -0.96f, -0.14f * hop);
                rootOffset.set(0.0f, hop * 0.22f, 0.0f);
            }
        }

        return new VanillaEmotePose(
                rootOffset,
                charQuatToModelPartEulerZYX(qPelvis),
                charQuatToModelPartEulerZYX(qBody),
                charQuatToModelPartEulerZYX(qHead),
                directionCharToVanillaEulerZYX(rArmDir.normalize()),
                directionCharToVanillaEulerZYX(lArmDir.normalize()),
                directionCharToVanillaEulerZYX(rLegDir.normalize()),
                directionCharToVanillaEulerZYX(lLegDir.normalize()),
                true
        );
    }

    // -------------------------------------------------------------------------
    // Limb Retargeting Helpers
    // -------------------------------------------------------------------------

    private static void retargetArmSide(
            List<SourceBone> pBones,
            List<SourceBone> eBones,
            MappedSkeleton pRig,
            MappedSkeleton eRig,
            boolean rightSide,
            Vector3f[] pBindPos,
            Quaternionf[] pBindRot,
            Vector3f[] eBindPos,
            Quaternionf[] eBindRot,
            Quaternionf[] eAnimRot,
            EnumMap<ValveBipedBone, Quaternionf> slotAlignQuats,
            Quaternionf[] outTargetWorldRot
    ) {
        ValveBipedBone upperSlot = rightSide ? ValveBipedBone.R_UPPERARM : ValveBipedBone.L_UPPERARM;
        ValveBipedBone forearmSlot = rightSide ? ValveBipedBone.R_FOREARM : ValveBipedBone.L_FOREARM;
        ValveBipedBone handSlot = rightSide ? ValveBipedBone.R_HAND : ValveBipedBone.L_HAND;

        int tUpper = pRig.indexOf(upperSlot);
        int sUpper = eRig.indexOf(upperSlot);
        int tForearm = pRig.indexOf(forearmSlot);
        int sForearm = eRig.indexOf(forearmSlot);
        int tHand = pRig.indexOf(handSlot);
        int sHand = eRig.indexOf(handSlot);

        Quaternionf qAlignUpper = new Quaternionf();
        if (tUpper >= 0 && sUpper >= 0 && tForearm >= 0 && sForearm >= 0) {
            qAlignUpper = computeAlignQuat(
                    pBindPos[tUpper], pBindPos[tForearm],
                    eBindPos[sUpper], eBindPos[sForearm],
                    new Quaternionf()
            );
        }
        slotAlignQuats.put(upperSlot, qAlignUpper);
        if (tUpper >= 0 && sUpper >= 0) {
            Quaternionf delta = computeDelta(eBindRot[sUpper], eAnimRot[sUpper]);
            outTargetWorldRot[tUpper] = new Quaternionf(delta).mul(qAlignUpper).mul(pBindRot[tUpper]).normalize();
        }

        Quaternionf qAlignForearm = new Quaternionf(qAlignUpper);
        if (tForearm >= 0 && sForearm >= 0 && tHand >= 0 && sHand >= 0) {
            qAlignForearm = computeAlignQuat(
                    pBindPos[tForearm], pBindPos[tHand],
                    eBindPos[sForearm], eBindPos[sHand],
                    qAlignUpper
            );
        }
        slotAlignQuats.put(forearmSlot, qAlignForearm);
        if (tForearm >= 0 && sForearm >= 0) {
            Quaternionf delta = computeDelta(eBindRot[sForearm], eAnimRot[sForearm]);
            outTargetWorldRot[tForearm] = new Quaternionf(delta).mul(qAlignForearm).mul(pBindRot[tForearm]).normalize();
        }

        // HAND inherits parent limb (FOREARM) qAlign
        slotAlignQuats.put(handSlot, qAlignForearm);
        if (tHand >= 0 && sHand >= 0) {
            Quaternionf delta = computeDelta(eBindRot[sHand], eAnimRot[sHand]);
            outTargetWorldRot[tHand] = new Quaternionf(delta).mul(qAlignForearm).mul(pBindRot[tHand]).normalize();

            // Fingers (Finger0..4, segments 0/1/2) inherit parent limb qAlign
            Map<Integer, Integer> pFingers = collectFingerMap(pBones, tHand, rightSide);
            Map<Integer, Integer> eFingers = collectFingerMap(eBones, sHand, rightSide);
            for (Map.Entry<Integer, Integer> entry : pFingers.entrySet()) {
                Integer sFingerIdx = eFingers.get(entry.getKey());
                int tFingerIdx = entry.getValue();
                if (sFingerIdx != null && sFingerIdx >= 0 && sFingerIdx < eAnimRot.length) {
                    Quaternionf deltaFinger = computeDelta(eBindRot[sFingerIdx], eAnimRot[sFingerIdx]);
                    outTargetWorldRot[tFingerIdx] = new Quaternionf(deltaFinger)
                            .mul(qAlignForearm)
                            .mul(pBindRot[tFingerIdx])
                            .normalize();
                }
            }
        }
    }

    private static void retargetLegSide(
            MappedSkeleton pRig,
            MappedSkeleton eRig,
            boolean rightSide,
            Vector3f[] pBindPos,
            Quaternionf[] pBindRot,
            Vector3f[] eBindPos,
            Quaternionf[] eBindRot,
            Quaternionf[] eAnimRot,
            EnumMap<ValveBipedBone, Quaternionf> slotAlignQuats,
            Quaternionf[] outTargetWorldRot
    ) {
        ValveBipedBone thighSlot = rightSide ? ValveBipedBone.R_THIGH : ValveBipedBone.L_THIGH;
        ValveBipedBone calfSlot = rightSide ? ValveBipedBone.R_CALF : ValveBipedBone.L_CALF;
        ValveBipedBone footSlot = rightSide ? ValveBipedBone.R_FOOT : ValveBipedBone.L_FOOT;
        ValveBipedBone toeSlot = rightSide ? ValveBipedBone.R_TOE : ValveBipedBone.L_TOE;

        int tThigh = pRig.indexOf(thighSlot);
        int sThigh = eRig.indexOf(thighSlot);
        int tCalf = pRig.indexOf(calfSlot);
        int sCalf = eRig.indexOf(calfSlot);
        int tFoot = pRig.indexOf(footSlot);
        int sFoot = eRig.indexOf(footSlot);
        int tToe = pRig.indexOf(toeSlot);
        int sToe = eRig.indexOf(toeSlot);

        Quaternionf qAlignThigh = new Quaternionf();
        if (tThigh >= 0 && sThigh >= 0 && tCalf >= 0 && sCalf >= 0) {
            qAlignThigh = computeAlignQuat(
                    pBindPos[tThigh], pBindPos[tCalf],
                    eBindPos[sThigh], eBindPos[sCalf],
                    new Quaternionf()
            );
        }
        slotAlignQuats.put(thighSlot, qAlignThigh);
        if (tThigh >= 0 && sThigh >= 0) {
            Quaternionf delta = computeDelta(eBindRot[sThigh], eAnimRot[sThigh]);
            outTargetWorldRot[tThigh] = new Quaternionf(delta).mul(qAlignThigh).mul(pBindRot[tThigh]).normalize();
        }

        Quaternionf qAlignCalf = new Quaternionf(qAlignThigh);
        if (tCalf >= 0 && sCalf >= 0 && tFoot >= 0 && sFoot >= 0) {
            qAlignCalf = computeAlignQuat(
                    pBindPos[tCalf], pBindPos[tFoot],
                    eBindPos[sCalf], eBindPos[sFoot],
                    qAlignThigh
            );
        }
        slotAlignQuats.put(calfSlot, qAlignCalf);
        if (tCalf >= 0 && sCalf >= 0) {
            Quaternionf delta = computeDelta(eBindRot[sCalf], eAnimRot[sCalf]);
            outTargetWorldRot[tCalf] = new Quaternionf(delta).mul(qAlignCalf).mul(pBindRot[tCalf]).normalize();
        }

        Quaternionf qAlignFoot = new Quaternionf(qAlignCalf);
        if (tFoot >= 0 && sFoot >= 0 && tToe >= 0 && sToe >= 0) {
            qAlignFoot = computeAlignQuat(
                    pBindPos[tFoot], pBindPos[tToe],
                    eBindPos[sFoot], eBindPos[sToe],
                    qAlignCalf
            );
        }
        slotAlignQuats.put(footSlot, qAlignFoot);
        if (tFoot >= 0 && sFoot >= 0) {
            Quaternionf delta = computeDelta(eBindRot[sFoot], eAnimRot[sFoot]);
            outTargetWorldRot[tFoot] = new Quaternionf(delta).mul(qAlignFoot).mul(pBindRot[tFoot]).normalize();
        }

        // TOE inherits parent limb (FOOT) qAlign
        slotAlignQuats.put(toeSlot, qAlignFoot);
        if (tToe >= 0 && sToe >= 0) {
            Quaternionf delta = computeDelta(eBindRot[sToe], eAnimRot[sToe]);
            outTargetWorldRot[tToe] = new Quaternionf(delta).mul(qAlignFoot).mul(pBindRot[tToe]).normalize();
        }
    }

    private static void applyDirectSlotRotation(
            MappedSkeleton rig,
            ValveBipedBone slot,
            Quaternionf deltaChar,
            Quaternionf[] pBindRot,
            Quaternionf[] targetWorldRot
    ) {
        int idx = rig.indexOf(slot);
        if (idx >= 0) {
            targetWorldRot[idx] = new Quaternionf(deltaChar).mul(pBindRot[idx]).normalize();
        }
    }

    private static void applyProceduralLimb(
            MappedSkeleton rig,
            ValveBipedBone upperSlot,
            ValveBipedBone lowerSlot,
            ValveBipedBone endSlot,
            Vector3f desiredUpperDir,
            Vector3f desiredLowerDir,
            Vector3f[] pBindPos,
            Quaternionf[] pBindRot,
            Quaternionf[] targetWorldRot
    ) {
        int uIdx = rig.indexOf(upperSlot);
        int lIdx = rig.indexOf(lowerSlot);
        int eIdx = rig.indexOf(endSlot);
        if (uIdx < 0 || lIdx < 0) {
            return;
        }
        Vector3f dUpperTarget = new Vector3f(desiredUpperDir).normalize();
        Vector3f dLowerTarget = new Vector3f(desiredLowerDir).normalize();

        Vector3f dUpperBind = safeDirection(pBindPos[uIdx], pBindPos[lIdx]);
        Quaternionf qUpper = dUpperBind != null ? safeRotationTo(dUpperBind, dUpperTarget) : new Quaternionf();
        targetWorldRot[uIdx] = new Quaternionf(qUpper).mul(pBindRot[uIdx]).normalize();

        Vector3f dLowerBind = (eIdx >= 0) ? safeDirection(pBindPos[lIdx], pBindPos[eIdx]) : null;
        Quaternionf qLower = dLowerBind != null ? safeRotationTo(dLowerBind, dLowerTarget) : new Quaternionf(qUpper);
        targetWorldRot[lIdx] = new Quaternionf(qLower).mul(pBindRot[lIdx]).normalize();

        if (eIdx >= 0) {
            targetWorldRot[eIdx] = new Quaternionf(qLower).mul(pBindRot[eIdx]).normalize();
        }
    }

    // -------------------------------------------------------------------------
    // Topological Forward Kinematics & Finalization
    // -------------------------------------------------------------------------

    private static Matrix4f[] rebuildFullBodyFk(
            List<SourceBone> bones,
            Vector3f[] bindPosBlocks,
            Quaternionf[] bindRotChar,
            Quaternionf[] targetWorldRot,
            int pelvisIdx,
            @Nullable Vector3f pelvisTargetPos,
            float playerTotalScale
    ) {
        int count = bones.size();
        Matrix4f[] outWorld = new Matrix4f[count];
        byte[] state = new byte[count];
        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveFkBone(
                        i, bones, bindPosBlocks, bindRotChar, targetWorldRot,
                        pelvisIdx, pelvisTargetPos, playerTotalScale, outWorld, state
                );
            }
        }
        return outWorld;
    }

    private static void resolveFkBone(
            int idx,
            List<SourceBone> bones,
            Vector3f[] bindPosBlocks,
            Quaternionf[] bindRotChar,
            Quaternionf[] targetWorldRot,
            int pelvisIdx,
            @Nullable Vector3f pelvisTargetPos,
            float playerTotalScale,
            Matrix4f[] outWorld,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = bones.get(idx);
        int parent = bone.parentIndex();
        boolean hasParent = parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1;

        if (hasParent && state[parent] == 0) {
            resolveFkBone(
                    parent, bones, bindPosBlocks, bindRotChar, targetWorldRot,
                    pelvisIdx, pelvisTargetPos, playerTotalScale, outWorld, state
            );
        }

        Quaternionf desiredRot = targetWorldRot[idx];
        if (idx == pelvisIdx && pelvisTargetPos != null) {
            Quaternionf rot = desiredRot != null ? safeNormalize(desiredRot) : safeNormalize(bindRotChar[idx]);
            outWorld[idx] = new Matrix4f().translationRotateScale(pelvisTargetPos, rot, playerTotalScale);
        } else if (desiredRot != null) {
            Vector3f pos = hasParent
                    ? outWorld[parent].transformPosition(bone.restPos(), new Vector3f())
                    : new Vector3f(bindPosBlocks[idx]);
            outWorld[idx] = new Matrix4f().translationRotateScale(pos, safeNormalize(desiredRot), playerTotalScale);
        } else if (hasParent) {
            // Unmapped child bone (hair, skirt, tail, accessories) rigidly inherits parent transform
            Matrix4f localRest = new Matrix4f().translationRotate(bone.restPos(), safeNormalize(bone.restQuat()));
            outWorld[idx] = new Matrix4f(outWorld[parent]).mul(localRest);
        } else {
            outWorld[idx] = new Matrix4f().translationRotateScale(
                    bindPosBlocks[idx], safeNormalize(bindRotChar[idx]), playerTotalScale
            );
        }
        state[idx] = 2;
    }

    private static ModelPoseResult finalizePose(
            List<SourceBone> bones,
            Matrix4f[] outWorld,
            Vector3f[] bindPosBlocks,
            Quaternionf[] bindRotChar,
            float playerTotalScale
    ) {
        int count = bones.size();
        Matrix4f[] skinning = new Matrix4f[count];
        for (int i = 0; i < count; i++) {
            if (outWorld[i] == null || !isFinite(outWorld[i])) {
                outWorld[i] = new Matrix4f().translationRotateScale(
                        bindPosBlocks[i], safeNormalize(bindRotChar[i]), playerTotalScale
                );
            }
            Matrix4f skin = new Matrix4f(outWorld[i]).mul(bones.get(i).poseToBone());
            skinning[i] = isFinite(skin) ? skin : new Matrix4f();
        }
        return new ModelPoseResult(skinning, outWorld, Map.of());
    }

    // -------------------------------------------------------------------------
    // Emote Root Basis & Grounding Helpers
    // -------------------------------------------------------------------------

    /**
     * Derives {@code qEmoteToChar = Ry(emoteYaw) * Rx(-PI/2)} aligning {@code L_UPPERARM - R_UPPERARM}
     * onto {@code +X_char} (Left) and {@code TOE - FOOT} onto {@code +Z_char} (Forward).
     */
    private static Quaternionf deriveEmoteRootToChar(MappedSkeleton eRig, Matrix4f[] eBindSrc) {
        Quaternionf zUpToYUp = new Quaternionf().rotateX(-HALF_PI);

        // Primary: align L_UPPERARM - R_UPPERARM (or fallback bilateral pair) onto +X_char
        ValveBipedBone[][] lrPairs = {
                {ValveBipedBone.L_UPPERARM, ValveBipedBone.R_UPPERARM},
                {ValveBipedBone.L_CLAVICLE, ValveBipedBone.R_CLAVICLE},
                {ValveBipedBone.L_THIGH, ValveBipedBone.R_THIGH},
                {ValveBipedBone.L_FOOT, ValveBipedBone.R_FOOT}
        };
        for (ValveBipedBone[] pair : lrPairs) {
            int lIdx = eRig.indexOf(pair[0]);
            int rIdx = eRig.indexOf(pair[1]);
            if (lIdx >= 0 && rIdx >= 0 && lIdx < eBindSrc.length && rIdx < eBindSrc.length) {
                Vector3f diffSrc = eBindSrc[lIdx].getTranslation(new Vector3f())
                        .sub(eBindSrc[rIdx].getTranslation(new Vector3f()));
                if (isFinite(diffSrc) && diffSrc.lengthSquared() > 1.0e-5f) {
                    Vector3f lrYUp = zUpToYUp.transform(diffSrc, new Vector3f());
                    lrYUp.y = 0.0f;
                    if (lrYUp.lengthSquared() > 1.0e-6f) {
                        float yawRad = (float) Math.atan2(lrYUp.z, lrYUp.x);
                        Quaternionf q = new Quaternionf().rotateY(yawRad).rotateX(-HALF_PI).normalize();
                        // Cross-check against TOE - FOOT forward direction if present
                        Vector3f fwdSrc = averageFootToToe(eRig, eBindSrc);
                        if (fwdSrc != null) {
                            Vector3f fwdChar = q.transform(fwdSrc, new Vector3f());
                            fwdChar.y = 0.0f;
                            if (fwdChar.lengthSquared() > 1.0e-5f && fwdChar.z < -0.5f * fwdChar.length()) {
                                q = new Quaternionf().rotateY(yawRad + (float) Math.PI).rotateX(-HALF_PI).normalize();
                            }
                        }
                        return q;
                    }
                }
            }
        }

        // Secondary: align TOE - FOOT directly onto +Z_char
        Vector3f fwdSrc = averageFootToToe(eRig, eBindSrc);
        if (fwdSrc != null) {
            Vector3f fwdYUp = zUpToYUp.transform(fwdSrc, new Vector3f());
            fwdYUp.y = 0.0f;
            if (fwdYUp.lengthSquared() > 1.0e-6f) {
                float yawRad = (float) Math.atan2(-fwdYUp.x, fwdYUp.z);
                return new Quaternionf().rotateY(yawRad).rotateX(-HALF_PI).normalize();
            }
        }
        return zUpToYUp;
    }

    /**
     * Resolves the Source-to-Character basis for animated frames. Full-body Source sequences that key
     * the pelvis (or an ancestor root bone) are authored in Source Entity Space ({@code +X} forward,
     * {@code +Y} left, {@code +Z} up), whereas delta/unkeyed-root sequences remain in bind-pose space.
     */
    private static Quaternionf deriveEmoteAnimToChar(
            List<SourceBone> eBones,
            MappedSkeleton eRig,
            @Nullable SourceSequence emoteSeq,
            Quaternionf qBindToChar
    ) {
        if (hasAnimatedPelvisChain(eBones, eRig, emoteSeq)) {
            return new Quaternionf(SOURCE_ENTITY_TO_CHAR);
        }
        return new Quaternionf(qBindToChar);
    }

    private static boolean hasAnimatedPelvisChain(
            List<SourceBone> eBones,
            MappedSkeleton eRig,
            @Nullable SourceSequence emoteSeq
    ) {
        if (emoteSeq == null || emoteSeq.frames().isEmpty() || eBones.isEmpty()) {
            return false;
        }
        if ((emoteSeq.flags() & STUDIO_DELTA) != 0) {
            return false;
        }
        int cur = eRig.indexOf(ValveBipedBone.PELVIS);
        if (cur < 0) {
            cur = 0;
        }
        List<SourceBoneKeyframe> frames = emoteSeq.frames();
        int checkSamples = Math.min(frames.size(), 5);
        int guard = eBones.size();
        while (cur >= 0 && cur < eBones.size() && guard-- > 0) {
            for (int k = 0; k < checkSamples; k++) {
                int fIdx = (checkSamples <= 1)
                        ? 0
                        : (int) ((long) k * (frames.size() - 1) / (checkSamples - 1));
                Map<Integer, Quaternionf> rots = frames.get(fIdx).rotations();
                if (rots != null && rots.containsKey(cur)) {
                    return true;
                }
            }
            int parent = eBones.get(cur).parentIndex();
            if (parent == cur) {
                break;
            }
            cur = parent;
        }
        return false;
    }

    private static @Nullable Vector3f averageFootToToe(MappedSkeleton rig, Matrix4f[] matrices) {
        Vector3f sum = new Vector3f();
        int count = 0;
        ValveBipedBone[][] pairs = {
                {ValveBipedBone.L_FOOT, ValveBipedBone.L_TOE},
                {ValveBipedBone.R_FOOT, ValveBipedBone.R_TOE}
        };
        for (ValveBipedBone[] pair : pairs) {
            int fIdx = rig.indexOf(pair[0]);
            int tIdx = rig.indexOf(pair[1]);
            if (fIdx >= 0 && tIdx >= 0 && fIdx < matrices.length && tIdx < matrices.length) {
                Vector3f diff = matrices[tIdx].getTranslation(new Vector3f())
                        .sub(matrices[fIdx].getTranslation(new Vector3f()));
                if (isFinite(diff) && diff.lengthSquared() > 1.0e-6f) {
                    sum.add(diff);
                    count++;
                }
            }
        }
        return count > 0 ? sum.div(count) : null;
    }

    private static float measureMinFootY(MappedSkeleton rig, Vector3f[] positions) {
        ValveBipedBone[] footSlots = {
                ValveBipedBone.L_TOE, ValveBipedBone.R_TOE,
                ValveBipedBone.L_FOOT, ValveBipedBone.R_FOOT
        };
        float minY = Float.POSITIVE_INFINITY;
        for (ValveBipedBone slot : footSlots) {
            int idx = rig.indexOf(slot);
            if (idx >= 0 && idx < positions.length && positions[idx] != null && Float.isFinite(positions[idx].y)) {
                minY = Math.min(minY, positions[idx].y);
            }
        }
        if (Float.isFinite(minY)) {
            return minY;
        }
        for (Vector3f pos : positions) {
            if (pos != null && Float.isFinite(pos.y)) {
                minY = Math.min(minY, pos.y);
            }
        }
        return Float.isFinite(minY) ? minY : 0.0f;
    }

    private static float measureMinFootYFromMatrices(MappedSkeleton rig, Matrix4f[] matrices) {
        ValveBipedBone[] footSlots = {
                ValveBipedBone.L_TOE, ValveBipedBone.R_TOE,
                ValveBipedBone.L_FOOT, ValveBipedBone.R_FOOT
        };
        float minY = Float.POSITIVE_INFINITY;
        for (ValveBipedBone slot : footSlots) {
            int idx = rig.indexOf(slot);
            if (idx >= 0 && idx < matrices.length && matrices[idx] != null && Float.isFinite(matrices[idx].m31())) {
                minY = Math.min(minY, matrices[idx].m31());
            }
        }
        if (Float.isFinite(minY)) {
            return minY;
        }
        return measureMinMappedJointY(rig, matrices);
    }

    private static float measureMinMappedJointY(MappedSkeleton rig, Matrix4f[] matrices) {
        float minY = Float.POSITIVE_INFINITY;
        for (ValveBipedBone slot : ValveBipedBone.values()) {
            int idx = rig.indexOf(slot);
            if (idx >= 0 && idx < matrices.length && matrices[idx] != null && Float.isFinite(matrices[idx].m31())) {
                minY = Math.min(minY, matrices[idx].m31());
            }
        }
        if (Float.isFinite(minY)) {
            return minY;
        }
        for (Matrix4f m : matrices) {
            if (m != null && Float.isFinite(m.m31())) {
                minY = Math.min(minY, m.m31());
            }
        }
        return Float.isFinite(minY) ? minY : 0.0f;
    }

    // -------------------------------------------------------------------------
    // Vanilla Euler Extraction Helpers
    // -------------------------------------------------------------------------

    private static Vector3f computeVanillaArmEuler(
            MappedSkeleton rig,
            Vector3f[] animPosChar,
            Quaternionf invDeltaPelvis,
            ValveBipedBone upperSlot,
            ValveBipedBone forearmSlot,
            ValveBipedBone handSlot
    ) {
        int uIdx = rig.indexOf(upperSlot);
        int fIdx = rig.indexOf(forearmSlot);
        int hIdx = rig.indexOf(handSlot);
        if (uIdx < 0) {
            return new Vector3f();
        }
        Vector3f dUpper = (fIdx >= 0) ? safeDirection(animPosChar[uIdx], animPosChar[fIdx]) : null;
        Vector3f dChord = (hIdx >= 0) ? safeDirection(animPosChar[uIdx], animPosChar[hIdx]) : null;

        Vector3f combined = new Vector3f();
        if (dUpper != null && dChord != null) {
            combined.set(dUpper).mul(0.6f).fma(0.4f, dChord);
        } else if (dChord != null) {
            combined.set(dChord);
        } else if (dUpper != null) {
            combined.set(dUpper);
        } else {
            return new Vector3f();
        }
        if (combined.lengthSquared() < 1.0e-6f) {
            return new Vector3f();
        }
        combined.normalize();
        invDeltaPelvis.transform(combined).normalize();
        return directionCharToVanillaEulerZYX(combined);
    }

    private static Vector3f computeLegDirectionWorld(
            MappedSkeleton rig,
            Vector3f[] animPosChar,
            ValveBipedBone thighSlot,
            ValveBipedBone calfSlot,
            ValveBipedBone footSlot
    ) {
        int tIdx = rig.indexOf(thighSlot);
        int cIdx = rig.indexOf(calfSlot);
        int fIdx = rig.indexOf(footSlot);
        if (tIdx >= 0 && fIdx >= 0) {
            Vector3f dir = safeDirection(animPosChar[tIdx], animPosChar[fIdx]);
            if (dir != null) {
                return dir;
            }
        }
        if (tIdx >= 0 && cIdx >= 0) {
            Vector3f dir = safeDirection(animPosChar[tIdx], animPosChar[cIdx]);
            if (dir != null) {
                return dir;
            }
        }
        return new Vector3f(0.0f, -1.0f, 0.0f);
    }

    /**
     * Converts a Character-Space rotation quaternion ({@code +X Left, +Y Up, +Z Forward}) into
     * Minecraft {@code ModelPart} ZYX Euler angles ({@code Rz * Ry * Rx}, radians) via exact
     * proper basis conjugation {@code diag(1, -1, -1)}.
     */
    private static Vector3f charQuatToModelPartEulerZYX(Quaternionf qChar) {
        Quaternionf unit = safeNormalize(qChar);
        // Conjugate by Rx(PI) = diag(1, -1, -1): (x, y, z, w) -> (+x, -y, -z, +w)
        Quaternionf qMp = new Quaternionf(unit.x, -unit.y, -unit.z, unit.w).normalize();
        Matrix3f rot = new Matrix3f().set(qMp);
        Vector3f euler = rot.getEulerAnglesZYX(new Vector3f());
        return sanitizeVec(euler);
    }

    /**
     * Maps a unit Character-Space limb direction {@code dChar} ({@code +X Left, +Y Up, +Z Forward})
     * into Minecraft {@code ModelPart} space ({@code mx = d.x, my = -d.y, mz = -d.z}) and decomposes
     * into ZYX Euler radians ({@code xRot, yRot, zRot}) without {@code y = +-180 deg} gimbal flips.
     */
    private static Vector3f directionCharToVanillaEulerZYX(Vector3f dChar) {
        if (dChar == null || !isFinite(dChar) || dChar.lengthSquared() < 1.0e-8f) {
            return new Vector3f();
        }
        Vector3f yAxis = new Vector3f(dChar.x, -dChar.y, -dChar.z).normalize();

        Vector3f xAxis;
        Vector3f zAxis;
        if (Math.abs(yAxis.x) < 0.95f) {
            xAxis = new Vector3f(1.0f, 0.0f, 0.0f).fma(-yAxis.x, yAxis).normalize();
            zAxis = new Vector3f(xAxis).cross(yAxis).normalize();
        } else {
            zAxis = new Vector3f(0.0f, 0.0f, 1.0f).fma(-yAxis.z, yAxis).normalize();
            xAxis = new Vector3f(yAxis).cross(zAxis).normalize();
        }

        Matrix3f basis = new Matrix3f(xAxis, yAxis, zAxis);
        Vector3f euler = basis.getEulerAnglesZYX(new Vector3f());
        return sanitizeVec(euler);
    }

    // -------------------------------------------------------------------------
    // Finger & Skeleton Resolution Helpers
    // -------------------------------------------------------------------------

    private static Map<Integer, Integer> collectFingerMap(List<SourceBone> bones, int handIdx, boolean rightSide) {
        Map<Integer, Integer> map = new HashMap<>();
        for (int i = 0; i < bones.size(); i++) {
            if (!isDescendant(bones, i, handIdx)) {
                continue;
            }
            int key = canonicalFingerKey(bones.get(i).name(), rightSide);
            if (key >= 0) {
                map.putIfAbsent(key, i);
            }
        }
        return map;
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

    private static int canonicalFingerKey(String boneName, boolean expectRight) {
        if (boneName == null || boneName.isBlank()) {
            return -1;
        }
        String lower = boneName.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("weapon") || lower.contains("attach")
                || lower.contains("sword") || lower.contains("blade") || lower.contains("gun")) {
            return -1;
        }
        boolean hasRight = lower.contains("_r_") || lower.endsWith("_r") || lower.contains("right");
        boolean hasLeft = lower.contains("_l_") || lower.endsWith("_l") || lower.contains("left");
        if (hasRight && !hasLeft && !expectRight) {
            return -1;
        }
        if (hasLeft && !hasRight && expectRight) {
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
                int num = c - '0';
                segment = (lower.contains("mixamorig") || num == 3)
                        ? Math.max(0, Math.min(2, num - 1))
                        : Math.max(0, Math.min(2, num));
                break;
            }
        }
        return finger * 3 + segment;
    }

    private static int firstPresent(MappedSkeleton rig, ValveBipedBone... slots) {
        for (ValveBipedBone slot : slots) {
            int idx = rig.indexOf(slot);
            if (idx >= 0) {
                return idx;
            }
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // Bind & Source Skeleton Solvers + Math Primitives
    // -------------------------------------------------------------------------

    private static Matrix4f[] solveSourcePoseWorld(
            List<SourceBone> bones,
            @Nullable Vector3f[] localPos,
            @Nullable Quaternionf[] localRot
    ) {
        int count = bones.size();
        Matrix4f[] local = new Matrix4f[count];
        for (int i = 0; i < count; i++) {
            SourceBone b = bones.get(i);
            Vector3f p = (localPos != null && i < localPos.length && localPos[i] != null) ? localPos[i] : b.restPos();
            Quaternionf r = (localRot != null && i < localRot.length && localRot[i] != null) ? localRot[i] : b.restQuat();
            local[i] = new Matrix4f().translationRotate(p, safeNormalize(r));
        }
        Matrix4f[] world = new Matrix4f[count];
        byte[] state = new byte[count];
        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveSourceWorldBone(i, bones, local, world, state);
            }
        }
        return world;
    }

    private static void resolveSourceWorldBone(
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
                resolveSourceWorldBone(parent, bones, local, world, state);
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

    private static Quaternionf computeAlignQuat(
            Vector3f tParentPos,
            Vector3f tChildPos,
            Vector3f sParentPos,
            Vector3f sChildPos,
            Quaternionf fallback
    ) {
        Vector3f dT = safeDirection(tParentPos, tChildPos);
        Vector3f dS = safeDirection(sParentPos, sChildPos);
        if (dT == null || dS == null) {
            return new Quaternionf(fallback);
        }
        return safeRotationTo(dT, dS);
    }

    private static Quaternionf computeDelta(Quaternionf qBindChar, Quaternionf qAnimChar) {
        return new Quaternionf(qAnimChar).mul(new Quaternionf(qBindChar).conjugate()).normalize();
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

    private static Quaternionf slerpIdentity(Quaternionf q, float t) {
        return slerpQuat(new Quaternionf(), q, t);
    }

    private static Quaternionf slerpQuat(Quaternionf a, Quaternionf b, float t) {
        Quaternionf qa = safeNormalize(a);
        Quaternionf qb = safeNormalize(b);
        if (qa.dot(qb) < 0.0f) {
            qa.set(-qa.x, -qa.y, -qa.z, -qa.w);
        }
        return qa.slerp(qb, clamp(t, 0.0f, 1.0f), new Quaternionf()).normalize();
    }

    private static ModelPoseResult copyPose(ModelPoseResult src) {
        Matrix4f[] w = src.worldBoneMatrices();
        Matrix4f[] s = src.skinningMatrices();
        Matrix4f[] wCopy = new Matrix4f[w.length];
        Matrix4f[] sCopy = new Matrix4f[s.length];
        for (int i = 0; i < w.length; i++) {
            wCopy[i] = w[i] != null ? new Matrix4f(w[i]) : new Matrix4f();
        }
        for (int i = 0; i < s.length; i++) {
            sCopy[i] = s[i] != null ? new Matrix4f(s[i]) : new Matrix4f();
        }
        return new ModelPoseResult(sCopy, wCopy, src.resolvedFlexWeights());
    }

    private static Map<String, Float> blendFlexWeights(Map<String, Float> from, Map<String, Float> to, float t) {
        if ((from == null || from.isEmpty()) && (to == null || to.isEmpty())) {
            return Map.of();
        }
        Map<String, Float> out = new LinkedHashMap<>();
        if (from != null) {
            for (Map.Entry<String, Float> e : from.entrySet()) {
                float a = e.getValue() != null && Float.isFinite(e.getValue()) ? e.getValue() : 0.0f;
                float b = (to != null && to.get(e.getKey()) != null && Float.isFinite(to.get(e.getKey())))
                        ? to.get(e.getKey())
                        : 0.0f;
                out.put(e.getKey(), clamp(a + (b - a) * t, 0.0f, 1.0f));
            }
        }
        if (to != null) {
            for (Map.Entry<String, Float> e : to.entrySet()) {
                if (!out.containsKey(e.getKey())) {
                    float b = e.getValue() != null && Float.isFinite(e.getValue()) ? e.getValue() : 0.0f;
                    out.put(e.getKey(), clamp(b * t, 0.0f, 1.0f));
                }
            }
        }
        return out;
    }

    private static Quaternionf safeNormalize(@Nullable Quaternionf q) {
        if (q == null || !Float.isFinite(q.x) || !Float.isFinite(q.y)
                || !Float.isFinite(q.z) || !Float.isFinite(q.w)
                || q.lengthSquared() < 1.0e-10f) {
            return new Quaternionf();
        }
        return new Quaternionf(q).normalize();
    }

    private static Vector3f sanitizeVec(@Nullable Vector3f v) {
        if (v == null || !isFinite(v)) {
            return new Vector3f();
        }
        return new Vector3f(v);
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

    private static float smoothstep(float x) {
        float c = clamp(x, 0.0f, 1.0f);
        return c * c * (3.0f - 2.0f * c);
    }

    private static float positiveMod(float value, float modulus) {
        if (!Float.isFinite(modulus) || modulus <= 1.0e-6f) {
            return 0.0f;
        }
        float mod = value % modulus;
        if (mod < 0.0f) {
            mod += modulus;
        }
        if (mod >= modulus || !Float.isFinite(mod)) {
            return 0.0f;
        }
        return mod;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
