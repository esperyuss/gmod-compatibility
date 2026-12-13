package com.gmodmodels.animation;

import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.common.weapon.TfaSwepData;
import com.gmodmodels.common.weapon.WeaponAnimationMap;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceSequence;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Pure deterministic, server-safe weapon animation state machine driving all sequences on a
 * GMod/Source weapon model (draw, crouch-draw, holster, locomotion & transitions, attacks,
 * crouch-attacks, lunge, block/parry, reload, inspect, and explicit sequence preview/cycling).
 *
 * <p>Bypasses {@link ProceduralValveBipedAnimator} completely and evaluates directly via
 * {@link MdlSequencePlayer} with smooth crossfade (honoring {@code STUDIO_SNAP} for instant swings),
 * MDL animation event firing, and Source-to-Camera first-person basis conversion.
 */
public final class WeaponAnimPlaybackState {
    public static final float DEFAULT_CROSSFADE_SECONDS = 0.08f;
    public static final float SOURCE_UNITS_TO_METERS = 0.0254f;

    /**
     * Unrotated, unscaled Source-space bone pose snapshot paired with the sampled bone-local
     * transforms, active sequence metadata, and normalized clip progress {@code [0, 1]}, used for
     * third-person arm retargeting and animated weapon attachment.
     */
    public record SourcePose(
            Matrix4f[] sourceBoneMatrices,
            Vector3f[] localPositions,
            Quaternionf[] localRotations,
            @Nullable String sequenceName,
            WeaponAnimSlot slot,
            float normalizedTime,
            boolean oneShotActive
    ) {
        private static final Matrix4f[] EMPTY_MATRICES = new Matrix4f[0];
        private static final Vector3f[] EMPTY_VECTORS = new Vector3f[0];
        private static final Quaternionf[] EMPTY_QUATS = new Quaternionf[0];

        public SourcePose {
            sourceBoneMatrices = sourceBoneMatrices != null ? sourceBoneMatrices : EMPTY_MATRICES;
            localPositions = localPositions != null ? localPositions : EMPTY_VECTORS;
            localRotations = localRotations != null ? localRotations : EMPTY_QUATS;
            slot = slot != null ? slot : WeaponAnimSlot.IDLE;
            normalizedTime = Float.isFinite(normalizedTime) ? Math.max(0.0f, Math.min(1.0f, normalizedTime)) : 0.0f;
        }

        public SourcePose(
                Matrix4f[] sourceBoneMatrices,
                Vector3f[] localPositions,
                Quaternionf[] localRotations,
                @Nullable String sequenceName,
                WeaponAnimSlot slot
        ) {
            this(sourceBoneMatrices, localPositions, localRotations, sequenceName, slot, 0.0f, false);
        }
    }

    private String boundModelId = "";
    private WeaponAnimationMap animMap = WeaponAnimationMap.EMPTY;
    private @Nullable SourceModelMetadata lastMetadata;
    private TfaSwepData tfaData = TfaSwepData.EMPTY;

    private String currentSequence = "";
    private WeaponAnimSlot currentSlot = WeaponAnimSlot.IDLE;
    private float sequenceTimeSec;
    private boolean looping = true;
    private boolean oneShotActive;
    private boolean customLocked;
    private boolean holdFinalFrameOnComplete;
    private boolean pendingInitialEvents;
    private int customCycleIndex = -1;

    private final Map<WeaponAnimSlot, Integer> variantCursors = new EnumMap<>(WeaponAnimSlot.class);

    // Previous locomotion flags for automatic transition triggering
    private boolean locomotionInitialized;
    private boolean wasCrouching;
    private boolean wasSprinting;
    private boolean wasMoving;
    private boolean wasOnGround = true;
    private boolean wasBlocking;

    // Crossfade pose buffers (bone-local Source space)
    private Vector3f @Nullable [] lastPosePos;
    private Quaternionf @Nullable [] lastPoseRot;
    private Vector3f @Nullable [] crossfadeFromPos;
    private Quaternionf @Nullable [] crossfadeFromRot;
    private float crossfadeElapsed;
    private float crossfadeDuration;
    private int cachedBoneCount = -1;

    public void bind(@Nullable LoadedSourceModel model, @Nullable SourceModelMetadata metadata) {
        bind(model, metadata, null);
    }

    public void bind(
            @Nullable LoadedSourceModel model,
            @Nullable SourceModelMetadata metadata,
            @Nullable TfaSwepData tfa
    ) {
        String nextId = model != null ? model.modelId() : "";
        if (nextId.equals(boundModelId) && model != null && cachedBoneCount == model.bones().size()) {
            if (metadata != null) {
                this.lastMetadata = metadata;
            }
            if (tfa != null) {
                this.tfaData = tfa;
            }
            return;
        }
        reset();
        this.boundModelId = nextId;
        this.lastMetadata = metadata;
        this.tfaData = tfa != null ? tfa : TfaSwepData.EMPTY;
        if (model != null) {
            this.animMap = WeaponAnimationMap.analyze(model, metadata);
            this.cachedBoneCount = model.bones().size();
            selectInitialIdle(model);
        }
    }

    public void reset() {
        boundModelId = "";
        animMap = WeaponAnimationMap.EMPTY;
        lastMetadata = null;
        tfaData = TfaSwepData.EMPTY;
        currentSequence = "";
        currentSlot = WeaponAnimSlot.IDLE;
        sequenceTimeSec = 0.0f;
        looping = true;
        oneShotActive = false;
        customLocked = false;
        holdFinalFrameOnComplete = false;
        pendingInitialEvents = false;
        customCycleIndex = -1;
        variantCursors.clear();
        locomotionInitialized = false;
        wasCrouching = false;
        wasSprinting = false;
        wasMoving = false;
        wasOnGround = true;
        wasBlocking = false;
        lastPosePos = null;
        lastPoseRot = null;
        crossfadeFromPos = null;
        crossfadeFromRot = null;
        crossfadeElapsed = 0.0f;
        crossfadeDuration = 0.0f;
        cachedBoneCount = -1;
    }

    public String currentSequence() {
        return currentSequence;
    }

    public WeaponAnimSlot currentSlot() {
        return currentSlot;
    }

    public float sequenceTimeSeconds() {
        return sequenceTimeSec;
    }

    public boolean isLooping() {
        return looping;
    }

    public boolean isOneShotActive() {
        return oneShotActive;
    }

    public WeaponAnimationMap animationMap() {
        return animMap;
    }

    public boolean triggerDraw(boolean crouching) {
        if (crouching && playSlot(WeaponAnimSlot.CROUCH_DRAW, false, true, false)) {
            return true;
        }
        return playSlot(WeaponAnimSlot.DRAW, false, true, false);
    }

    public boolean triggerHolster() {
        return playSlot(WeaponAnimSlot.HOLSTER, false, true, true);
    }

    public boolean triggerPrimaryAttack(boolean crouching) {
        if (crouching && playSlot(WeaponAnimSlot.CROUCH_ATTACK, false, true, false)) {
            return true;
        }
        return playSlot(WeaponAnimSlot.PRIMARY_ATTACK, false, true, false);
    }

    public boolean triggerPrimaryHit() {
        if (playSlot(WeaponAnimSlot.PRIMARY_HIT, false, true, false)) {
            return true;
        }
        return playSlot(WeaponAnimSlot.PRIMARY_ATTACK, false, true, false);
    }

    public boolean triggerSecondaryAttack() {
        if (playSlot(WeaponAnimSlot.SECONDARY_ATTACK, false, true, false)) {
            return true;
        }
        if (playSlot(WeaponAnimSlot.LUNGE, false, true, false)) {
            return true;
        }
        return playSlot(WeaponAnimSlot.PRIMARY_ATTACK, false, true, false);
    }

    public boolean triggerLungeStart() {
        return playSlot(WeaponAnimSlot.LUNGE_START, false, true, true);
    }

    public boolean triggerLunge() {
        if (playSlot(WeaponAnimSlot.LUNGE, false, true, false)) {
            return true;
        }
        return playSlot(WeaponAnimSlot.PRIMARY_ATTACK, false, true, false);
    }

    public boolean triggerBlockHit() {
        return playSlot(WeaponAnimSlot.BLOCK_HIT, false, true, false);
    }

    public boolean triggerReload() {
        return playSlot(WeaponAnimSlot.RELOAD, false, true, false);
    }

    public boolean triggerInspect() {
        return playSlot(WeaponAnimSlot.INSPECT, false, true, false);
    }

    /**
     * Triggers {@link WeaponAnimSlot#CROUCH_JUMP} (if {@code crouching} and present) or
     * {@link WeaponAnimSlot#JUMP} (if present) as a non-blocking one-shot without interrupting
     * higher-priority combat attacks, lunge, block, or holster animations.
     */
    public void triggerJump(boolean crouching) {
        if (customLocked) {
            return;
        }
        if (oneShotActive && isCombatOneShot(currentSlot)) {
            return;
        }
        if (currentSlot == WeaponAnimSlot.BLOCK_LOOP || wasBlocking) {
            return;
        }
        if (crouching && playSlot(WeaponAnimSlot.CROUCH_JUMP, false, true, false)) {
            return;
        }
        playSlot(WeaponAnimSlot.JUMP, false, true, false);
    }

    /**
     * Plays any sequence on the bound weapon model by exact (case-insensitive) name.
     */
    public boolean playSequence(@Nullable String exactName) {
        return playSequence(exactName, null);
    }

    /**
     * Plays any sequence on the bound weapon model with optional explicit loop override (useful for GUI preview).
     */
    public boolean playSequence(@Nullable String exactName, @Nullable Boolean forceLoop) {
        if (exactName == null || exactName.isBlank()) {
            return false;
        }
        String matched = findExactSequenceName(exactName);
        if (matched == null) {
            return false;
        }
        WeaponAnimSlot slot = animMap.slotOf(matched);
        boolean seqLoop = forceLoop != null ? forceLoop : isSequenceLooping(matched, slot);
        switchToSequence(matched, slot, seqLoop, !seqLoop, false, true);
        int idx = animMap.allSequences().indexOf(matched);
        if (idx >= 0) {
            customCycleIndex = idx;
        }
        return true;
    }

    /**
     * Cycles to the next sequence across ALL sequences on the weapon model.
     *
     * @return The newly activated sequence name, or {@code ""} if the model has no sequences.
     */
    public String cycleNextSequence() {
        List<String> all = animMap.allSequences();
        if (all.isEmpty()) {
            return "";
        }
        customCycleIndex = (customCycleIndex + 1) % all.size();
        String next = all.get(customCycleIndex);
        WeaponAnimSlot slot = animMap.slotOf(next);
        boolean seqLoop = isSequenceLooping(next, slot);
        switchToSequence(next, slot, seqLoop, !seqLoop, false, true);
        return next;
    }

    /**
     * Releases any explicit custom preview lock so normal locomotion/action animation resumes.
     */
    public void clearCustomLock() {
        this.customLocked = false;
    }

    /**
     * Advances the state machine by {@code dtSeconds}, updates locomotion/blocking transitions,
     * and returns all {@link SourceSequenceEvent}s triggered during this step.
     */
    public List<SourceSequenceEvent> advance(
            @Nullable LoadedSourceModel model,
            @Nullable SourceModelMetadata metadata,
            float dtSeconds,
            boolean moving,
            boolean sprinting,
            boolean crouching,
            boolean onGround,
            boolean blocking
    ) {
        if (model == null) {
            return List.of();
        }
        bind(model, metadata);
        if (metadata != null) {
            this.lastMetadata = metadata;
        }

        float dt = Float.isFinite(dtSeconds) && dtSeconds > 0.0f ? Math.min(dtSeconds, 0.5f) : 0.0f;

        if (!customLocked) {
            handleLocomotionTransitions(moving, sprinting, crouching, onGround, blocking);
        }

        List<SourceSequenceEvent> firedEvents = new ArrayList<>();

        // Update crossfade timer
        if (crossfadeDuration > 0.0f && crossfadeElapsed < crossfadeDuration) {
            crossfadeElapsed = Math.min(crossfadeDuration, crossfadeElapsed + dt);
        }

        SourceSequence activeSeq = model.findSequence(currentSequence);
        if (activeSeq == null && !model.sequences().isEmpty()) {
            selectInitialIdle(model);
            activeSeq = model.findSequence(currentSequence);
        }

        if (activeSeq != null) {
            float duration = activeSeq.durationSeconds();
            SourceSequenceMeta activeMeta = lastMetadata != null ? lastMetadata.findSequenceMeta(activeSeq.name()) : null;
            String actName = activeMeta != null ? activeMeta.activityName() : "";
            float speedMul = tfaData.resolveSpeedMultiplier(activeSeq.name(), actName, duration);
            float effectiveDt = dt * speedMul;

            float prevTime = sequenceTimeSec;
            float newTime = prevTime + effectiveDt;

            List<SourceSequenceEvent> seqEvents = lastMetadata != null
                    ? lastMetadata.eventsFor(activeSeq.name())
                    : List.of();
            List<TfaSwepData.TimedSoundEvent> tfaEvents = tfaData.resolveSoundEventsFor(activeSeq.name(), actName);

            if (pendingInitialEvents && (!seqEvents.isEmpty() || !tfaEvents.isEmpty())) {
                collectEventsInRange(seqEvents, duration, -1.0e-4f, newTime, true, firedEvents);
                collectTfaSoundEventsInRange(tfaEvents, duration, -1.0e-4f, newTime, true, firedEvents);
                pendingInitialEvents = false;
            } else if (effectiveDt > 0.0f && (!seqEvents.isEmpty() || !tfaEvents.isEmpty())) {
                if (looping && duration > 1.0e-5f) {
                    float prevMod = prevTime % duration;
                    float endUnwrapped = prevMod + effectiveDt;
                    if (endUnwrapped < duration) {
                        collectEventsInRange(seqEvents, duration, prevMod, endUnwrapped, false, firedEvents);
                        collectTfaSoundEventsInRange(tfaEvents, duration, prevMod, endUnwrapped, false, firedEvents);
                    } else {
                        collectEventsInRange(seqEvents, duration, prevMod, duration, false, firedEvents);
                        collectTfaSoundEventsInRange(tfaEvents, duration, prevMod, duration, false, firedEvents);
                        float remainder = endUnwrapped % duration;
                        collectEventsInRange(seqEvents, duration, -1.0e-4f, remainder, true, firedEvents);
                        collectTfaSoundEventsInRange(tfaEvents, duration, -1.0e-4f, remainder, true, firedEvents);
                    }
                } else {
                    collectEventsInRange(seqEvents, duration, prevTime, newTime, false, firedEvents);
                    collectTfaSoundEventsInRange(tfaEvents, duration, prevTime, newTime, false, firedEvents);
                }
            }

            if (looping) {
                sequenceTimeSec = duration > 1.0e-5f ? (newTime % duration) : 0.0f;
            } else if (newTime >= duration) {
                if (holdFinalFrameOnComplete) {
                    sequenceTimeSec = duration;
                } else {
                    sequenceTimeSec = duration;
                    oneShotActive = false;
                    customLocked = false;
                    // Transition cleanly to steady-state locomotion/block loop
                    String nextLoop = resolveSteadyStateSequence(model, moving, sprinting, crouching, blocking);
                    if (nextLoop != null && !nextLoop.equalsIgnoreCase(currentSequence)) {
                        WeaponAnimSlot nextSlot = animMap.slotOf(nextLoop);
                        switchToSequence(nextLoop, nextSlot, true, false, false, false);
                        // Also collect t=0 events on the new sequence if any
                        List<SourceSequenceEvent> nextEvents = lastMetadata != null
                                ? lastMetadata.eventsFor(nextLoop)
                                : List.of();
                        SourceSequenceMeta nextMeta = lastMetadata != null ? lastMetadata.findSequenceMeta(nextLoop) : null;
                        String nextAct = nextMeta != null ? nextMeta.activityName() : "";
                        List<TfaSwepData.TimedSoundEvent> nextTfaEvents = tfaData.resolveSoundEventsFor(nextLoop, nextAct);
                        if (!nextEvents.isEmpty() || !nextTfaEvents.isEmpty()) {
                            SourceSequence ns = model.findSequence(nextLoop);
                            float nd = ns != null ? ns.durationSeconds() : 0.0f;
                            collectEventsInRange(nextEvents, nd, -1.0e-4f, 0.0f, true, firedEvents);
                            collectTfaSoundEventsInRange(nextTfaEvents, nd, -1.0e-4f, 0.0f, true, firedEvents);
                            pendingInitialEvents = false;
                        }
                    }
                }
            } else {
                sequenceTimeSec = newTime;
            }
        }

        // Snapshot latest bone-local pose so any future crossfade starts from exact current pose
        captureCurrentLocalPose(model);

        wasMoving = moving;
        wasSprinting = sprinting;
        wasCrouching = crouching;
        wasOnGround = onGround;
        wasBlocking = blocking;
        locomotionInitialized = true;

        return firedEvents.isEmpty() ? List.of() : List.copyOf(firedEvents);
    }

    /**
     * Evaluates the current animated pose into world-bone and skinning matrices without invoking
     * {@link ProceduralValveBipedAnimator}.
     *
     * @param model          Loaded weapon model.
     * @param scale          Additional user scale multiplier (1.0 = natural Source inch-to-meter scale).
     * @param viewmodelBasis {@code true} for first-person Source-to-Camera basis
     *                       ({@code rotateY(+90°) * rotateX(-90°) * scale(0.0254f * scale)}),
     *                       {@code false} for standard world/preview basis.
     */
    public ModelPoseResult evaluatePose(
            @Nullable LoadedSourceModel model,
            float scale,
            boolean viewmodelBasis
    ) {
        if (model == null || model.bones().isEmpty()) {
            return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
        }
        if (!model.modelId().equals(boundModelId)) {
            bind(model, lastMetadata);
        }

        float safeScale = Float.isFinite(scale) && scale > 0.0f ? scale : 1.0f;
        Vector3f[] localPos = MdlSequencePlayer.allocateBindPositions(model);
        Quaternionf[] localRot = MdlSequencePlayer.allocateBindRotations(model);
        sampleBlendedLocalPose(model, localPos, localRot);

        Matrix4f rootBasis = viewmodelBasis
                ? computeViewmodelBasis(safeScale)
                : SkeletonSolver.computeRootBasis(model.rootYawOffsetDeg(), model.recommendedScale() * safeScale);

        ModelPoseResult base = solveWithExplicitBasis(model, rootBasis, localPos, localRot);
        return applyBoneModScales(model, base, tfaData);
    }

    /**
     * Evaluates the current sequence (including any active crossfade) into unrotated, unscaled
     * Source-space bone world matrices ({@code sourceBoneMatrices}, solving the hierarchy without
     * {@code rootBasis}) alongside the sampled {@code localPositions} and {@code localRotations}.
     * Guarantees finite, NaN-free outputs.
     */
    public SourcePose evaluateSourcePose(@Nullable LoadedSourceModel model) {
        String activeSeqName = currentSequence.isEmpty() ? null : currentSequence;
        if (model == null || model.bones().isEmpty()) {
            return new SourcePose(new Matrix4f[0], new Vector3f[0], new Quaternionf[0], activeSeqName, currentSlot, 0.0f, false);
        }
        if (!model.modelId().equals(boundModelId)) {
            bind(model, lastMetadata);
            activeSeqName = currentSequence.isEmpty() ? null : currentSequence;
        }

        Vector3f[] localPos = MdlSequencePlayer.allocateBindPositions(model);
        Quaternionf[] localRot = MdlSequencePlayer.allocateBindRotations(model);
        sampleBlendedLocalPose(model, localPos, localRot);
        sanitizeLocalPose(model, localPos, localRot);

        SourceSequence activeSeq = model.findSequence(currentSequence);
        float dur = activeSeq != null ? activeSeq.durationSeconds() : 0.0f;
        float normTime = (Float.isFinite(dur) && dur > 1.0e-5f)
                ? Math.max(0.0f, Math.min(1.0f, sequenceTimeSec / dur))
                : 0.0f;

        Matrix4f[] sourceBones = solveWorldOnly(model, new Matrix4f(), localPos, localRot);
        return new SourcePose(sourceBones, localPos, localRot, activeSeqName, currentSlot, normTime, oneShotActive);
    }

    private void sampleBlendedLocalPose(
            LoadedSourceModel model,
            Vector3f[] localPos,
            Quaternionf[] localRot
    ) {
        SourceSequence seq = model.findSequence(currentSequence);
        if (seq != null && !seq.frames().isEmpty()) {
            MdlSequencePlayer.sampleLocalPose(model, seq, sequenceTimeSec, looping, localPos, localRot);
        }

        if (crossfadeDuration > 0.0f
                && crossfadeElapsed < crossfadeDuration
                && crossfadeFromPos != null
                && crossfadeFromRot != null
                && crossfadeFromPos.length == localPos.length) {
            float alpha = Math.max(0.0f, Math.min(1.0f, crossfadeElapsed / crossfadeDuration));
            MdlSequencePlayer.blendLocalPoses(crossfadeFromPos, crossfadeFromRot, localPos, localRot, alpha, localPos, localRot);
        }
        applyBoneModPosRot(model, localPos, localRot, tfaData);
    }

    private static void sanitizeLocalPose(
            LoadedSourceModel model,
            Vector3f[] localPos,
            Quaternionf[] localRot
    ) {
        List<SourceBone> bones = model.bones();
        int count = bones.size();
        for (int i = 0; i < count; i++) {
            SourceBone bone = bones.get(i);
            Vector3f p = localPos[i];
            if (p == null || !Float.isFinite(p.x) || !Float.isFinite(p.y) || !Float.isFinite(p.z)) {
                Vector3f rest = bone.restPos();
                localPos[i] = (Float.isFinite(rest.x) && Float.isFinite(rest.y) && Float.isFinite(rest.z))
                        ? new Vector3f(rest)
                        : new Vector3f();
            }
            Quaternionf q = localRot[i];
            if (q == null || !Float.isFinite(q.x) || !Float.isFinite(q.y)
                    || !Float.isFinite(q.z) || !Float.isFinite(q.w)
                    || q.lengthSquared() < 1.0e-10f) {
                Quaternionf rest = bone.restQuat();
                if (Float.isFinite(rest.x) && Float.isFinite(rest.y)
                        && Float.isFinite(rest.z) && Float.isFinite(rest.w)
                        && rest.lengthSquared() >= 1.0e-10f) {
                    localRot[i] = new Quaternionf(rest).normalize();
                } else {
                    localRot[i] = new Quaternionf();
                }
            } else {
                q.normalize();
            }
        }
    }

    /**
     * Computes the explicit Source-to-Camera first-person viewmodel basis:
     * {@code rotateY(+90°) * rotateX(-90°) * scale(0.0254f * scale)}, mapping Source {@code +X} forward
     * to Minecraft camera {@code -Z}, Source {@code +Y} left to {@code -X}, and Source {@code +Z} up to {@code +Y}.
     */
    public static Matrix4f computeViewmodelBasis(float viewmodelScale) {
        float safeScale = Float.isFinite(viewmodelScale) && viewmodelScale > 0.0f ? viewmodelScale : 1.0f;
        return new Matrix4f()
                .rotateY((float) (Math.PI / 2.0))
                .rotateX((float) (-Math.PI / 2.0))
                .scale(SOURCE_UNITS_TO_METERS * safeScale);
    }

    /**
     * Evaluates a pure bind-pose identity transform for worldmodels (such as 1-bone {@code w_dh2_sword.mdl})
     * so bone-merging onto a player hand uses the grip bind pose instead of a dropped-world {@code idle} rotation.
     */
    public static ModelPoseResult evaluateWorldBindPose(@Nullable LoadedSourceModel model, float worldmodelScale) {
        if (model == null || model.bones().isEmpty()) {
            return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
        }
        float safeScale = Float.isFinite(worldmodelScale) && worldmodelScale > 0.0f ? worldmodelScale : 1.0f;
        Matrix4f rootBasis = new Matrix4f()
                .rotateX((float) (-Math.PI / 2.0))
                .scale(SOURCE_UNITS_TO_METERS * safeScale);
        return solveWithExplicitBasis(model, rootBasis, null, null);
    }

    /**
     * Evaluates a model's bind pose using an explicit {@code rootBasis} transform (used for TFA
     * {@code VElements}/{@code WElements} sub-models and {@code SWEP.Offset} worldmodels).
     */
    public static ModelPoseResult evaluateBindPoseWithBasis(@Nullable LoadedSourceModel model, @Nullable Matrix4f rootBasis) {
        if (model == null || model.bones().isEmpty()) {
            return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
        }
        Matrix4f basis = rootBasis != null ? rootBasis : new Matrix4f();
        return solveWithExplicitBasis(model, basis, null, null);
    }

    private void handleLocomotionTransitions(
            boolean moving,
            boolean sprinting,
            boolean crouching,
            boolean onGround,
            boolean blocking
    ) {
        boolean isHighPriorityOneShot = oneShotActive && isCombatOneShot(currentSlot);

        // Blocking transitions take priority over locomotion transitions (and release hold-final-frame lunge)
        if (locomotionInitialized && blocking != wasBlocking && !isAttackLock(currentSlot)) {
            if (blocking) {
                if (crouching && playSlot(WeaponAnimSlot.BLOCK_CROUCH_START, false, true, false)) {
                    return;
                }
                if (playSlot(WeaponAnimSlot.BLOCK_START, false, true, false)) {
                    return;
                }
                if (playSlot(WeaponAnimSlot.BLOCK_LOOP, true, false, false)) {
                    return;
                }
            } else {
                if (crouching && playSlot(WeaponAnimSlot.BLOCK_CROUCH_END, false, true, false)) {
                    return;
                }
                if (playSlot(WeaponAnimSlot.BLOCK_END, false, true, false)) {
                    return;
                }
            }
        }

        if (isHighPriorityOneShot) {
            return;
        }

        // Jump takeoff transition
        if (locomotionInitialized && wasOnGround && !onGround && !blocking) {
            if (crouching && playSlot(WeaponAnimSlot.CROUCH_JUMP, false, true, false)) {
                return;
            }
            if (playSlot(WeaponAnimSlot.JUMP, false, true, false)) {
                return;
            }
        }

        // Crouch start/end transitions on ground
        if (locomotionInitialized && onGround && !blocking && crouching != wasCrouching) {
            if (crouching && playSlot(WeaponAnimSlot.CROUCH_START, false, true, false)) {
                return;
            }
            if (!crouching && playSlot(WeaponAnimSlot.CROUCH_END, false, true, false)) {
                return;
            }
        }

        // Sprint start/end transitions
        boolean nowRunning = sprinting && moving && onGround && !crouching && !blocking;
        boolean wasRunning = wasSprinting && wasMoving && wasOnGround && !wasCrouching && !wasBlocking;
        if (locomotionInitialized && nowRunning && !wasRunning && currentSlot != WeaponAnimSlot.RUN_LOOP) {
            if (playSlot(WeaponAnimSlot.RUN_START, false, true, false)) {
                return;
            }
        } else if (locomotionInitialized && !nowRunning && wasRunning && currentSlot == WeaponAnimSlot.RUN_LOOP) {
            if (playSlot(WeaponAnimSlot.RUN_END, false, true, false)) {
                return;
            }
        }

        // Steady-state loop selection when no one-shot transition is playing
        if (!oneShotActive) {
            WeaponAnimSlot targetSlot = resolveSteadyStateSlot(moving, sprinting, crouching, blocking);
            String targetSeq = firstAvailableSteadySequence(targetSlot);
            if (targetSeq != null && !targetSeq.equalsIgnoreCase(currentSequence)) {
                switchToSequence(targetSeq, animMap.slotOf(targetSeq), true, false, false, false);
            }
        }
    }

    private boolean playSlot(WeaponAnimSlot slot, boolean loop, boolean oneShot, boolean holdFinalFrame) {
        List<String> variants = animMap.getVariants(slot);
        if (variants.isEmpty()) {
            return false;
        }
        int cursor = variantCursors.getOrDefault(slot, 0);
        String chosen = variants.get(cursor % variants.size());
        variantCursors.put(slot, (cursor + 1) % variants.size());
        switchToSequence(chosen, slot, loop, oneShot, holdFinalFrame, false);
        return true;
    }

    private void switchToSequence(
            String sequenceName,
            WeaponAnimSlot slot,
            boolean loop,
            boolean oneShot,
            boolean holdFinalFrame,
            boolean lockCustom
    ) {
        boolean snap = lastMetadata != null && lastMetadata.isSnap(sequenceName);
        if (!snap && lastPosePos != null && lastPoseRot != null && lastPosePos.length == cachedBoneCount && cachedBoneCount > 0) {
            if (crossfadeFromPos == null || crossfadeFromPos.length != cachedBoneCount) {
                crossfadeFromPos = new Vector3f[cachedBoneCount];
                crossfadeFromRot = new Quaternionf[cachedBoneCount];
                for (int i = 0; i < cachedBoneCount; i++) {
                    crossfadeFromPos[i] = new Vector3f(lastPosePos[i]);
                    crossfadeFromRot[i] = new Quaternionf(lastPoseRot[i]);
                }
            } else {
                for (int i = 0; i < cachedBoneCount; i++) {
                    crossfadeFromPos[i].set(lastPosePos[i]);
                    crossfadeFromRot[i].set(lastPoseRot[i]);
                }
            }
            crossfadeElapsed = 0.0f;
            crossfadeDuration = DEFAULT_CROSSFADE_SECONDS;
        } else {
            crossfadeElapsed = 0.0f;
            crossfadeDuration = 0.0f;
        }

        this.currentSequence = sequenceName;
        this.currentSlot = slot;
        this.sequenceTimeSec = 0.0f;
        this.looping = loop;
        this.oneShotActive = oneShot;
        this.holdFinalFrameOnComplete = holdFinalFrame;
        this.customLocked = lockCustom;
        this.pendingInitialEvents = true;
    }

    private void selectInitialIdle(LoadedSourceModel model) {
        String idle = animMap.firstOf(WeaponAnimSlot.IDLE);
        if (idle == null && !model.sequences().isEmpty()) {
            idle = model.sequences().get(0).name();
        }
        if (idle != null) {
            WeaponAnimSlot slot = animMap.slotOf(idle);
            this.currentSequence = idle;
            this.currentSlot = slot;
            this.sequenceTimeSec = 0.0f;
            this.looping = true;
            this.oneShotActive = false;
            this.customLocked = false;
            this.holdFinalFrameOnComplete = false;
            this.pendingInitialEvents = true;
        }
    }

    private @Nullable String resolveSteadyStateSequence(
            LoadedSourceModel model,
            boolean moving,
            boolean sprinting,
            boolean crouching,
            boolean blocking
    ) {
        WeaponAnimSlot desired = resolveSteadyStateSlot(moving, sprinting, crouching, blocking);
        String seq = firstAvailableSteadySequence(desired);
        if (seq != null) {
            return seq;
        }
        return !model.sequences().isEmpty() ? model.sequences().get(0).name() : null;
    }

    private WeaponAnimSlot resolveSteadyStateSlot(boolean moving, boolean sprinting, boolean crouching, boolean blocking) {
        if (blocking) {
            return WeaponAnimSlot.BLOCK_LOOP;
        }
        if (crouching && moving) {
            return WeaponAnimSlot.CROUCH_WALK;
        }
        if (crouching) {
            return WeaponAnimSlot.CROUCH_IDLE;
        }
        if (sprinting && moving) {
            return WeaponAnimSlot.RUN_LOOP;
        }
        if (moving) {
            return WeaponAnimSlot.WALK;
        }
        return WeaponAnimSlot.IDLE;
    }

    private @Nullable String firstAvailableSteadySequence(WeaponAnimSlot desired) {
        return switch (desired) {
            case BLOCK_LOOP -> firstNonNull(WeaponAnimSlot.BLOCK_LOOP, WeaponAnimSlot.IDLE);
            case CROUCH_WALK -> firstNonNull(WeaponAnimSlot.CROUCH_WALK, WeaponAnimSlot.WALK, WeaponAnimSlot.CROUCH_IDLE, WeaponAnimSlot.IDLE);
            case CROUCH_IDLE -> firstNonNull(WeaponAnimSlot.CROUCH_IDLE, WeaponAnimSlot.IDLE);
            case RUN_LOOP -> firstNonNull(WeaponAnimSlot.RUN_LOOP, WeaponAnimSlot.WALK, WeaponAnimSlot.IDLE);
            case WALK -> firstNonNull(WeaponAnimSlot.WALK, WeaponAnimSlot.IDLE);
            default -> firstNonNull(WeaponAnimSlot.IDLE);
        };
    }

    private @Nullable String firstNonNull(WeaponAnimSlot... order) {
        for (WeaponAnimSlot slot : order) {
            String candidate = animMap.firstOf(slot);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private @Nullable String findExactSequenceName(String query) {
        for (String seq : animMap.allSequences()) {
            if (seq.equals(query)) {
                return seq;
            }
        }
        for (String seq : animMap.allSequences()) {
            if (seq.equalsIgnoreCase(query)) {
                return seq;
            }
        }
        return null;
    }

    private boolean isSequenceLooping(String seqName, WeaponAnimSlot slot) {
        if (lastMetadata != null) {
            var meta = lastMetadata.findSequenceMeta(seqName);
            if (meta != null) {
                return meta.isLooping();
            }
        }
        return slot.isLoopingByDefault();
    }

    private static boolean isCombatOneShot(WeaponAnimSlot slot) {
        return switch (slot) {
            case DRAW, CROUCH_DRAW, HOLSTER, PRIMARY_ATTACK, CROUCH_ATTACK, PRIMARY_HIT,
                 SECONDARY_ATTACK, LUNGE_START, LUNGE, BLOCK_START, BLOCK_CROUCH_START,
                 BLOCK_END, BLOCK_CROUCH_END, BLOCK_HIT, RELOAD, INSPECT -> true;
            default -> false;
        };
    }

    private static boolean isAttackLock(WeaponAnimSlot slot) {
        return switch (slot) {
            case DRAW, CROUCH_DRAW, HOLSTER, PRIMARY_ATTACK, CROUCH_ATTACK, PRIMARY_HIT, LUNGE -> true;
            default -> false;
        };
    }

    private void captureCurrentLocalPose(LoadedSourceModel model) {
        int boneCount = model.bones().size();
        if (boneCount <= 0) {
            return;
        }
        if (lastPosePos == null || lastPosePos.length != boneCount) {
            lastPosePos = MdlSequencePlayer.allocateBindPositions(model);
            lastPoseRot = MdlSequencePlayer.allocateBindRotations(model);
        }
        SourceSequence seq = model.findSequence(currentSequence);
        if (seq != null && !seq.frames().isEmpty()) {
            MdlSequencePlayer.sampleLocalPose(model, seq, sequenceTimeSec, looping, lastPosePos, lastPoseRot);
        } else {
            MdlSequencePlayer.copyBindPose(model, lastPosePos, lastPoseRot);
        }
        if (crossfadeDuration > 0.0f
                && crossfadeElapsed < crossfadeDuration
                && crossfadeFromPos != null
                && crossfadeFromRot != null
                && crossfadeFromPos.length == boneCount) {
            float alpha = Math.max(0.0f, Math.min(1.0f, crossfadeElapsed / crossfadeDuration));
            MdlSequencePlayer.blendLocalPoses(crossfadeFromPos, crossfadeFromRot, lastPosePos, lastPoseRot, alpha, lastPosePos, lastPoseRot);
        }
        applyBoneModPosRot(model, lastPosePos, lastPoseRot, tfaData);
    }

    /**
     * Applies TFA {@code SWEP.ViewModelBoneMods} local position and angle offsets in Source bone space.
     */
    public static void applyBoneModPosRot(
            @Nullable LoadedSourceModel model,
            Vector3f @Nullable [] localPos,
            Quaternionf @Nullable [] localRot,
            @Nullable TfaSwepData tfa
    ) {
        if (model == null || localPos == null || localRot == null || tfa == null || tfa.viewModelBoneMods().isEmpty()) {
            return;
        }
        List<SourceBone> bones = model.bones();
        int count = Math.min(bones.size(), Math.min(localPos.length, localRot.length));
        for (int i = 0; i < count; i++) {
            TfaSwepData.BoneMod mod = tfa.findBoneMod(bones.get(i).name());
            if (mod == null) {
                continue;
            }
            Vector3f dp = mod.pos();
            if (localPos[i] != null && (Math.abs(dp.x) > 1e-5f || Math.abs(dp.y) > 1e-5f || Math.abs(dp.z) > 1e-5f)) {
                localPos[i].add(dp);
            }
            Vector3f da = mod.angleDeg();
            if (localRot[i] != null && (Math.abs(da.x) > 1e-4f || Math.abs(da.y) > 1e-4f || Math.abs(da.z) > 1e-4f)) {
                Quaternionf deltaQ = new Quaternionf()
                        .rotateZ((float) Math.toRadians(da.y))
                        .rotateY((float) Math.toRadians(-da.x))
                        .rotateX((float) Math.toRadians(da.z));
                localRot[i].mul(deltaQ).normalize();
            }
        }
    }

    /**
     * Applies TFA {@code ViewModelBoneMods} scale factors strictly to skinning matrices while keeping
     * {@code worldBoneMatrices} unscaled so {@code VElements} and {@code c_arms} attach at full scale.
     */
    public static ModelPoseResult applyBoneModScales(
            @Nullable LoadedSourceModel model,
            @Nullable ModelPoseResult pose,
            @Nullable TfaSwepData tfa
    ) {
        if (model == null || pose == null || tfa == null || tfa.viewModelBoneMods().isEmpty()) {
            return pose;
        }
        List<SourceBone> bones = model.bones();
        Matrix4f[] world = pose.worldBoneMatrices();
        Matrix4f[] srcSkin = pose.skinningMatrices();
        if (bones.isEmpty() || world.length < bones.size() || srcSkin.length < bones.size()) {
            return pose;
        }

        boolean anyScaled = false;
        for (SourceBone bone : bones) {
            TfaSwepData.BoneMod mod = tfa.findBoneMod(bone.name());
            if (mod != null && (Math.abs(mod.scale().x - 1.0f) > 1e-4f
                    || Math.abs(mod.scale().y - 1.0f) > 1e-4f
                    || Math.abs(mod.scale().z - 1.0f) > 1e-4f)) {
                anyScaled = true;
                break;
            }
        }
        if (!anyScaled) {
            return pose;
        }

        Matrix4f[] newSkin = new Matrix4f[srcSkin.length];
        for (int i = 0; i < bones.size(); i++) {
            TfaSwepData.BoneMod mod = tfa.findBoneMod(bones.get(i).name());
            if (mod != null && world[i] != null && (Math.abs(mod.scale().x - 1.0f) > 1e-4f
                    || Math.abs(mod.scale().y - 1.0f) > 1e-4f
                    || Math.abs(mod.scale().z - 1.0f) > 1e-4f)) {
                Vector3f sc = mod.scale();
                newSkin[i] = new Matrix4f(world[i])
                        .scale(sc.x, sc.y, sc.z)
                        .mul(bones.get(i).poseToBone());
            } else {
                newSkin[i] = srcSkin[i] != null ? new Matrix4f(srcSkin[i]) : new Matrix4f();
            }
        }
        for (int i = bones.size(); i < srcSkin.length; i++) {
            newSkin[i] = srcSkin[i];
        }
        return new ModelPoseResult(newSkin, world, pose.resolvedFlexWeights());
    }

    /**
     * Computes the world transform matrix for a TFA/SCK {@code VElements} or {@code WElements}
     * attached sub-model from its parent bone matrix using exact TFA {@code client/mods.lua} math.
     */
    public static Matrix4f computeTfaElementMatrix(
            Matrix4f parentBoneWorld,
            TfaSwepData.AttachedElement element
    ) {
        Vector3f pos = element.pos();
        Vector3f ang = element.angleDeg();
        Vector3f size = element.size();
        return new Matrix4f(parentBoneWorld)
                .translate(pos.x, -pos.y, pos.z)
                .rotateZ((float) Math.toRadians(ang.y))
                .rotateY((float) Math.toRadians(-ang.x))
                .rotateX((float) Math.toRadians(ang.z))
                .scale(size.x, size.y, size.z);
    }

    /**
     * Computes the third-person root basis matrix for a TFA worldmodel with {@code SWEP.Offset}
     * ({@code WorldModelOffsetUpdate} math) attached to a player hand bone matrix.
     */
    public static Matrix4f computeTfaWorldOffsetBasis(
            Matrix4f playerHandWorld,
            TfaSwepData.WorldModelOffset offset,
            float worldmodelScale,
            float playerScale
    ) {
        Vector3f origin = playerHandWorld.getTranslation(new Vector3f());
        Vector3f colX = new Vector3f(playerHandWorld.m00(), playerHandWorld.m01(), playerHandWorld.m02());
        Vector3f colY = new Vector3f(playerHandWorld.m10(), playerHandWorld.m11(), playerHandWorld.m12());
        Vector3f colZ = new Vector3f(playerHandWorld.m20(), playerHandWorld.m21(), playerHandWorld.m22());

        if (colX.lengthSquared() > 1e-10f) {
            colX.normalize();
        } else {
            colX.set(1, 0, 0);
        }
        if (colY.lengthSquared() > 1e-10f) {
            colY.normalize();
        } else {
            colY.set(0, 1, 0);
        }
        if (colZ.lengthSquared() > 1e-10f) {
            colZ.normalize();
        } else {
            colZ.set(0, 0, 1);
        }

        float safeWm = Float.isFinite(worldmodelScale) && worldmodelScale > 0.0f ? worldmodelScale : 1.0f;
        float safePl = Float.isFinite(playerScale) && playerScale > 0.0f ? playerScale : 1.0f;
        float metersPerUnit = SOURCE_UNITS_TO_METERS * safePl;

        // Hand bone local Source axes: Forward = +colX, Right = -colY, Up = +colZ
        Vector3f worldPos = new Vector3f(origin)
                .fma(offset.posForward() * metersPerUnit, colX)
                .fma(-offset.posRight() * metersPerUnit, colY)
                .fma(offset.posUp() * metersPerUnit, colZ);

        float finalScale = SOURCE_UNITS_TO_METERS * offset.scale() * safeWm * safePl;
        return new Matrix4f(
                colX.x, colX.y, colX.z, 0.0f,
                colY.x, colY.y, colY.z, 0.0f,
                colZ.x, colZ.y, colZ.z, 0.0f,
                worldPos.x, worldPos.y, worldPos.z, 1.0f
        )
                .rotateZ((float) Math.toRadians(offset.angUp()))
                .rotateY((float) Math.toRadians(-offset.angRight()))
                .rotateX((float) Math.toRadians(offset.angForward()))
                .scale(finalScale);
    }

    private static void collectTfaSoundEventsInRange(
            List<TfaSwepData.TimedSoundEvent> events,
            float duration,
            float startExclusive,
            float endInclusive,
            boolean includeZero,
            List<SourceSequenceEvent> out
    ) {
        if (events.isEmpty()) {
            return;
        }
        for (TfaSwepData.TimedSoundEvent ev : events) {
            float eventTime = ev.timeSeconds();
            boolean hit = includeZero
                    ? (eventTime <= endInclusive && eventTime >= 0.0f)
                    : (eventTime > startExclusive && eventTime <= endInclusive);
            if (hit) {
                float cycle = duration > 1.0e-5f ? Math.max(0.0f, Math.min(1.0f, eventTime / duration)) : 0.0f;
                out.add(new SourceSequenceEvent(0, cycle, SourceSequenceEvent.EVENT_CLIENT_SOUND, 0, ev.soundName()));
            }
        }
    }

    private static void collectEventsInRange(
            List<SourceSequenceEvent> events,
            float duration,
            float startExclusive,
            float endInclusive,
            boolean includeZero,
            List<SourceSequenceEvent> out
    ) {
        for (SourceSequenceEvent ev : events) {
            float eventTime = ev.cycle() * duration;
            if (includeZero && eventTime <= endInclusive && eventTime >= 0.0f) {
                out.add(ev);
            } else if (!includeZero && eventTime > startExclusive && eventTime <= endInclusive) {
                out.add(ev);
            }
        }
    }

    private static Matrix4f[] solveWorldOnly(
            LoadedSourceModel model,
            Matrix4f rootBasis,
            Vector3f @Nullable [] localPositions,
            Quaternionf @Nullable [] localRotations
    ) {
        List<SourceBone> bones = model.bones();
        int boneCount = bones.size();
        Matrix4f[] localMatrices = new Matrix4f[boneCount];
        for (int i = 0; i < boneCount; i++) {
            SourceBone bone = bones.get(i);
            Vector3f pos = (localPositions != null && i < localPositions.length && localPositions[i] != null)
                    ? localPositions[i]
                    : bone.restPos();
            Quaternionf rot = (localRotations != null && i < localRotations.length && localRotations[i] != null)
                    ? localRotations[i]
                    : bone.restQuat();
            Quaternionf safeRot = new Quaternionf(rot);
            if (!Float.isFinite(safeRot.x) || !Float.isFinite(safeRot.y)
                    || !Float.isFinite(safeRot.z) || !Float.isFinite(safeRot.w)
                    || safeRot.lengthSquared() < 1.0e-10f) {
                safeRot.identity();
            } else {
                safeRot.normalize();
            }
            localMatrices[i] = new Matrix4f().translationRotate(pos, safeRot);
        }

        Matrix4f[] worldBones = new Matrix4f[boneCount];
        byte[] state = new byte[boneCount];
        for (int i = 0; i < boneCount; i++) {
            if (state[i] == 0) {
                resolveBone(i, bones, localMatrices, rootBasis, worldBones, state);
            }
        }
        return worldBones;
    }

    private static ModelPoseResult solveWithExplicitBasis(
            LoadedSourceModel model,
            Matrix4f rootBasis,
            Vector3f @Nullable [] localPositions,
            Quaternionf @Nullable [] localRotations
    ) {
        List<SourceBone> bones = model.bones();
        int boneCount = bones.size();
        Matrix4f[] worldBones = solveWorldOnly(model, rootBasis, localPositions, localRotations);

        Matrix4f[] skinning = new Matrix4f[boneCount];
        for (int i = 0; i < boneCount; i++) {
            skinning[i] = new Matrix4f(worldBones[i]).mul(bones.get(i).poseToBone());
        }
        return new ModelPoseResult(skinning, worldBones, Map.of());
    }

    private static void resolveBone(
            int index,
            List<SourceBone> bones,
            Matrix4f[] localMatrices,
            Matrix4f rootBasis,
            Matrix4f[] worldOut,
            byte[] state
    ) {
        state[index] = 1;
        int parent = bones.get(index).parentIndex();
        if (parent >= 0 && parent < bones.size() && parent != index && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveBone(parent, bones, localMatrices, rootBasis, worldOut, state);
            }
            worldOut[index] = new Matrix4f(worldOut[parent]).mul(localMatrices[index]);
        } else {
            worldOut[index] = new Matrix4f(rootBasis).mul(localMatrices[index]);
        }
        state[index] = 2;
    }
}
