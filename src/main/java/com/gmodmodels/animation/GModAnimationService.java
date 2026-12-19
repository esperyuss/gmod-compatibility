package com.gmodmodels.animation;

import com.gmodmodels.animation.SkeletonSolver.SolvedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.IAnimationService;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceSequence;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Default {@link IAnimationService} orchestrating sequence/procedural animation, hybrid smooth
 * state transitions, jiggle-bone physics, hierarchical skinning matrix generation, and facial
 * flex evaluation with bounded LRU per-instance state.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class GModAnimationService implements IAnimationService {

    private static final int DEFAULT_MAX_INSTANCES = 512;
    private static final int DEFAULT_MAX_SKELETON_CACHE = 128;

    private final int maxInstances;
    private final Supplier<AnimationTransitionSettings> settingsSupplier;
    private final JiggleBoneSimulator jiggleSimulator;
    private final Map<String, InstanceAnimState> instanceStates;
    private final Map<String, MappedSkeleton> skeletonCache;

    public GModAnimationService() {
        this(DEFAULT_MAX_INSTANCES, AnimationTransitionSettings::fromClientConfig);
    }

    public GModAnimationService(int maxInstances) {
        this(maxInstances, AnimationTransitionSettings::fromClientConfig);
    }

    public GModAnimationService(int maxInstances, Supplier<AnimationTransitionSettings> settingsSupplier) {
        this.maxInstances = Math.max(16, maxInstances);
        this.settingsSupplier = settingsSupplier != null
                ? settingsSupplier
                : AnimationTransitionSettings::fromClientConfig;
        this.jiggleSimulator = new JiggleBoneSimulator(this.maxInstances);
        this.instanceStates = new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, InstanceAnimState> eldest) {
                return size() > GModAnimationService.this.maxInstances;
            }
        };
        this.skeletonCache = new LinkedHashMap<>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, MappedSkeleton> eldest) {
                return size() > DEFAULT_MAX_SKELETON_CACHE;
            }
        };
    }

    private enum FullBodyKind {
        GROUND_LOCOMOTION,
        SIT,
        SWIM,
        ELYTRA,
        PRESET_OR_SEQUENCE
    }

    private record FullBodyMode(FullBodyKind kind, String detail) {
    }

    private static final class InstanceAnimState {
        float lastAgeSeconds;
        float frozenAgeSeconds;
        boolean hasLastAge;
        boolean wasFrozen;

        boolean initialized;
        String lastModelId;
        int lastBoneCount;

        float airborneProgress;
        float sprintProgress;
        float crouchProgress;
        float holdRightProgress;
        float holdLeftProgress;
        float smoothedWalkAmount;

        FullBodyMode lastFullBodyMode;
        Vector3f[] lastOutputPos;
        Quaternionf[] lastOutputRot;
        Vector3f[] crossfadeFromPos;
        Quaternionf[] crossfadeFromRot;
        float crossfadeElapsed;
        float crossfadeDuration;
    }

    @Override
    public ModelPoseResult evaluate(String instanceKey, LoadedSourceModel model, EntityAnimInput input) {
        if (model == null || input == null) {
            return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
        }

        String key = (instanceKey != null && !instanceKey.isBlank()) ? instanceKey : "__default__";
        List<SourceBone> bones = model.bones();
        int boneCount = bones.size();

        // Pre-fetch skeleton mapping and instance state without nesting locks
        MappedSkeleton rig = boneCount > 0 ? getOrMapSkeleton(model) : null;
        InstanceAnimState state;
        synchronized (this) {
            state = instanceStates.computeIfAbsent(key, k -> new InstanceAnimState());
        }

        AnimationTransitionSettings settings = resolveSettings();

        Vector3f[] localPos = new Vector3f[boneCount];
        Quaternionf[] localRot = new Quaternionf[boneCount];
        for (int i = 0; i < boneCount; i++) {
            SourceBone bone = bones.get(i);
            localPos[i] = new Vector3f(bone.restPos());
            localRot[i] = new Quaternionf(bone.restQuat()).normalize();
        }

        float dt;
        EntityAnimInput effectiveInput;

        synchronized (state) {
            boolean frozen = input.config().frozen();
            float effectiveAge;
            if (frozen) {
                if (!state.wasFrozen) {
                    state.frozenAgeSeconds = state.hasLastAge ? state.lastAgeSeconds : input.ageSeconds();
                    state.wasFrozen = true;
                }
                effectiveAge = state.frozenAgeSeconds;
                dt = 0.0f;
            } else {
                state.wasFrozen = false;
                effectiveAge = Float.isFinite(input.ageSeconds()) ? input.ageSeconds() : 0.0f;
                if (Float.isFinite(input.deltaSeconds()) && input.deltaSeconds() > 0.0f) {
                    dt = input.deltaSeconds();
                } else if (state.hasLastAge) {
                    dt = Math.max(0.0f, effectiveAge - state.lastAgeSeconds);
                } else {
                    dt = 0.0f;
                }
                state.lastAgeSeconds = effectiveAge;
                state.hasLastAge = true;
            }

            effectiveInput = (effectiveAge == input.ageSeconds())
                    ? input
                    : withAgeSeconds(input, effectiveAge);

            float targetAirborne = effectiveInput.onGround() ? 0.0f : 1.0f;
            float targetSprint = effectiveInput.sprinting() ? 1.0f : 0.0f;
            float targetCrouch = effectiveInput.crouching() ? 1.0f : 0.0f;
            float targetHoldRight = effectiveInput.holdingRightItem() ? 1.0f : 0.0f;
            float targetHoldLeft = effectiveInput.holdingLeftItem() ? 1.0f : 0.0f;
            float targetWalk = clamp(effectiveInput.limbSwingAmount(), 0.0f, 1.5f);
            FullBodyMode newMode = classifyFullBodyMode(model, effectiveInput);

            boolean resetNeeded = !state.initialized
                    || !Objects.equals(state.lastModelId, model.modelId())
                    || state.lastBoneCount != boneCount;

            if (resetNeeded) {
                state.initialized = true;
                state.lastModelId = model.modelId();
                state.lastBoneCount = boneCount;
                state.airborneProgress = targetAirborne;
                state.sprintProgress = targetSprint;
                state.crouchProgress = targetCrouch;
                state.holdRightProgress = targetHoldRight;
                state.holdLeftProgress = targetHoldLeft;
                state.smoothedWalkAmount = targetWalk;
                state.lastFullBodyMode = newMode;
                state.crossfadeDuration = 0.0f;
                state.crossfadeElapsed = 0.0f;
                state.lastOutputPos = null;
                state.lastOutputRot = null;
                state.crossfadeFromPos = null;
                state.crossfadeFromRot = null;
            } else if (!frozen && dt > 0.0f) {
                float duration = settings.transitionDurationSec();
                float step = dt / duration;

                state.airborneProgress = settings.jumpWalk()
                        ? moveToward(state.airborneProgress, targetAirborne, step)
                        : targetAirborne;
                state.sprintProgress = settings.walkSprint()
                        ? moveToward(state.sprintProgress, targetSprint, step)
                        : targetSprint;
                state.crouchProgress = settings.crouch()
                        ? moveToward(state.crouchProgress, targetCrouch, step)
                        : targetCrouch;
                state.holdRightProgress = settings.heldItem()
                        ? moveToward(state.holdRightProgress, targetHoldRight, step)
                        : targetHoldRight;
                state.holdLeftProgress = settings.heldItem()
                        ? moveToward(state.holdLeftProgress, targetHoldLeft, step)
                        : targetHoldLeft;

                if (settings.walkIdle()) {
                    if (Math.abs(targetWalk - state.smoothedWalkAmount) < 1e-4f) {
                        state.smoothedWalkAmount = targetWalk;
                    } else {
                        float alpha = 1.0f - (float) Math.exp(-3.5 * dt / duration);
                        state.smoothedWalkAmount += (targetWalk - state.smoothedWalkAmount) * alpha;
                        if (Math.abs(targetWalk - state.smoothedWalkAmount) < 1e-4f) {
                            state.smoothedWalkAmount = targetWalk;
                        }
                    }
                } else {
                    state.smoothedWalkAmount = targetWalk;
                }

                FullBodyMode prevMode = state.lastFullBodyMode;
                if (!Objects.equals(prevMode, newMode)) {
                    if (shouldCrossfade(prevMode, newMode, settings)
                            && state.lastOutputPos != null
                            && state.lastOutputRot != null
                            && state.lastOutputPos.length == boneCount
                            && state.lastOutputRot.length == boneCount) {
                        state.crossfadeFromPos = copyPositions(state.lastOutputPos, state.crossfadeFromPos);
                        state.crossfadeFromRot = copyRotations(state.lastOutputRot, state.crossfadeFromRot);
                        state.crossfadeElapsed = 0.0f;
                        state.crossfadeDuration = duration;
                    } else {
                        state.crossfadeDuration = 0.0f;
                        state.crossfadeElapsed = 0.0f;
                    }
                    state.lastFullBodyMode = newMode;
                }
            }

            ProceduralBlendWeights weights = new ProceduralBlendWeights(
                    smoothstep(state.airborneProgress),
                    state.smoothedWalkAmount,
                    smoothstep(state.sprintProgress),
                    smoothstep(state.crouchProgress),
                    smoothstep(state.holdRightProgress),
                    smoothstep(state.holdLeftProgress)
            );

            if (boneCount > 0) {
                evaluateBonePose(model, rig, effectiveInput, weights, localPos, localRot);

                if (state.crossfadeDuration > 0.0f
                        && state.crossfadeFromPos != null
                        && state.crossfadeFromRot != null
                        && state.crossfadeFromPos.length == boneCount
                        && state.crossfadeFromRot.length == boneCount) {
                    if (!frozen && dt > 0.0f) {
                        state.crossfadeElapsed += dt;
                    }
                    float rawT = Math.min(1.0f, state.crossfadeElapsed / state.crossfadeDuration);
                    float t = smoothstep(rawT);
                    Quaternionf fromQ = new Quaternionf();
                    for (int i = 0; i < boneCount; i++) {
                        state.crossfadeFromPos[i].lerp(localPos[i], t, localPos[i]);
                        fromQ.set(state.crossfadeFromRot[i]);
                        if (fromQ.dot(localRot[i]) < 0.0f) {
                            fromQ.set(-fromQ.x, -fromQ.y, -fromQ.z, -fromQ.w);
                        }
                        fromQ.slerp(localRot[i], t, localRot[i]).normalize();
                    }
                    if (rawT >= 1.0f) {
                        state.crossfadeDuration = 0.0f;
                        state.crossfadeElapsed = 0.0f;
                    }
                }

                state.lastOutputPos = copyPositions(localPos, state.lastOutputPos);
                state.lastOutputRot = copyRotations(localRot, state.lastOutputRot);
            }
        }

        SolvedSkeleton solved = SkeletonSolver.solve(model, effectiveInput, localPos, localRot);

        if (boneCount > 0 && isJiggleBonesEnabled()) {
            jiggleSimulator.simulate(
                    key,
                    model,
                    effectiveInput,
                    dt,
                    solved.worldBoneMatrices(),
                    solved.skinningMatrices()
            );
        }

        Map<String, Float> resolvedFlexWeights = FlexEvaluator.evaluate(key, model, effectiveInput);
        return new ModelPoseResult(solved.skinningMatrices(), solved.worldBoneMatrices(), resolvedFlexWeights);
    }

    @Override
    public synchronized void evictInstance(String instanceKey) {
        if (instanceKey != null) {
            instanceStates.remove(instanceKey);
            jiggleSimulator.evictInstance(instanceKey);
        }
    }

    @Override
    public synchronized void clearAll() {
        instanceStates.clear();
        skeletonCache.clear();
        jiggleSimulator.clearAll();
    }

    public synchronized int trackedInstanceCount() {
        return instanceStates.size();
    }

    private AnimationTransitionSettings resolveSettings() {
        AnimationTransitionSettings s = settingsSupplier.get();
        return s != null ? s : AnimationTransitionSettings.DEFAULT;
    }

    /** Single simulation sample without advancing a render instance, jiggle physics or facial flexes. */
    public static ModelPoseResult sampleBodyPose(LoadedSourceModel model, EntityAnimInput input) {
        Vector3f[] positions = MdlSequencePlayer.allocateBindPositions(model);
        Quaternionf[] rotations = MdlSequencePlayer.allocateBindRotations(model);
        evaluateBonePose(model, ValveBipedMapper.mapSkeleton(model.bones()), input,
                ProceduralBlendWeights.fromRawInput(input), positions, rotations);
        SolvedSkeleton solved = SkeletonSolver.solve(model, input, positions, rotations);
        return new ModelPoseResult(solved.skinningMatrices(), solved.worldBoneMatrices(), Map.of());
    }

    private static void evaluateBonePose(
            LoadedSourceModel model,
            MappedSkeleton rig,
            EntityAnimInput input,
            ProceduralBlendWeights weights,
            Vector3f[] localPos,
            Quaternionf[] localRot
    ) {
        String poseMode = input.config().poseMode() != null
                ? input.config().poseMode().trim().toUpperCase(Locale.ROOT)
                : "AUTO";

        if ("SEQUENCE".equals(poseMode)) {
            String seqName = input.config().sequenceName();
            if (MdlSequencePlayer.sampleByName(model, seqName, input.ageSeconds(), true, localPos, localRot)) {
                return;
            }
            // Fall back cleanly to procedural AUTO when requested sequence is missing
        } else if (!isPresetPose(poseMode)) {
            // Allow direct sequence selection if poseMode names a sequence
            SourceSequence directSeq = model.findSequence(input.config().poseMode());
            if (directSeq != null && MdlSequencePlayer.sample(model, directSeq, input.ageSeconds(), true, localPos, localRot)) {
                return;
            }
        }

        ProceduralValveBipedAnimator.animate(model, rig, input, weights, localPos, localRot);
    }

    private MappedSkeleton getOrMapSkeleton(LoadedSourceModel model) {
        String cacheKey = model.modelId() + "#" + model.bones().size();
        synchronized (this) {
            MappedSkeleton cached = skeletonCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }
        MappedSkeleton mapped = ValveBipedMapper.mapSkeleton(model.bones());
        synchronized (this) {
            skeletonCache.put(cacheKey, mapped);
        }
        return mapped;
    }

    private static FullBodyMode classifyFullBodyMode(LoadedSourceModel model, EntityAnimInput input) {
        String rawPose = input.config().poseMode();
        String poseMode = (rawPose != null && !rawPose.isBlank())
                ? rawPose.trim().toUpperCase(Locale.ROOT)
                : "AUTO";

        if ("SEQUENCE".equals(poseMode)) {
            String seqName = input.config().sequenceName();
            SourceSequence seq = model.findSequence(seqName);
            if (seq != null && !seq.frames().isEmpty()) {
                return new FullBodyMode(FullBodyKind.PRESET_OR_SEQUENCE, "SEQUENCE:" + seq.name().toLowerCase(Locale.ROOT));
            }
            // Missing sequence falls back to AUTO
        } else if (!"AUTO".equals(poseMode)) {
            if (isPresetPose(poseMode)) {
                return new FullBodyMode(FullBodyKind.PRESET_OR_SEQUENCE, poseMode);
            }
            SourceSequence directSeq = model.findSequence(rawPose);
            if (directSeq != null && !directSeq.frames().isEmpty()) {
                return new FullBodyMode(FullBodyKind.PRESET_OR_SEQUENCE, "SEQUENCE:" + directSeq.name().toLowerCase(Locale.ROOT));
            }
        }

        if (input.passenger()) {
            return new FullBodyMode(FullBodyKind.SIT, "");
        }
        if (input.fallFlying()) {
            return new FullBodyMode(FullBodyKind.ELYTRA, "");
        }
        if (input.swimming()) {
            return new FullBodyMode(FullBodyKind.SWIM, "");
        }
        return new FullBodyMode(FullBodyKind.GROUND_LOCOMOTION, "");
    }

    private static boolean shouldCrossfade(
            FullBodyMode prev,
            FullBodyMode next,
            AnimationTransitionSettings settings
    ) {
        if (prev == null || next == null || prev.equals(next)) {
            return false;
        }
        FullBodyKind a = prev.kind();
        FullBodyKind b = next.kind();
        if (a == FullBodyKind.PRESET_OR_SEQUENCE || b == FullBodyKind.PRESET_OR_SEQUENCE) {
            return settings.poseChange();
        }
        if ((a == FullBodyKind.SIT || b == FullBodyKind.SIT) && settings.sit()) {
            return true;
        }
        if ((a == FullBodyKind.SWIM || b == FullBodyKind.SWIM) && settings.swim()) {
            return true;
        }
        if ((a == FullBodyKind.ELYTRA || b == FullBodyKind.ELYTRA) && settings.elytra()) {
            return true;
        }
        return false;
    }

    private static Vector3f[] copyPositions(Vector3f[] src, Vector3f[] dst) {
        Vector3f[] out = (dst != null && dst.length == src.length) ? dst : new Vector3f[src.length];
        for (int i = 0; i < src.length; i++) {
            if (out[i] == null) {
                out[i] = new Vector3f(src[i]);
            } else {
                out[i].set(src[i]);
            }
        }
        return out;
    }

    private static Quaternionf[] copyRotations(Quaternionf[] src, Quaternionf[] dst) {
        Quaternionf[] out = (dst != null && dst.length == src.length) ? dst : new Quaternionf[src.length];
        for (int i = 0; i < src.length; i++) {
            if (out[i] == null) {
                out[i] = new Quaternionf(src[i]);
            } else {
                out[i].set(src[i]);
            }
        }
        return out;
    }

    private static float moveToward(float current, float target, float maxDelta) {
        float diff = target - current;
        if (Math.abs(diff) <= maxDelta) {
            return target;
        }
        return current + Math.copySign(maxDelta, diff);
    }

    private static float smoothstep(float x) {
        float p = clamp(x, 0.0f, 1.0f);
        return p * p * (3.0f - 2.0f * p);
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static boolean isPresetPose(String poseMode) {
        return switch (poseMode) {
            case "AUTO", "IDLE", "WAVE", "SIT", "T_POSE", "A_POSE" -> true;
            default -> false;
        };
    }

    private static EntityAnimInput withAgeSeconds(EntityAnimInput input, float ageSeconds) {
        return new EntityAnimInput(
                ageSeconds,
                input.deltaSeconds(),
                input.limbSwing(),
                input.limbSwingAmount(),
                input.headYawDeg(),
                input.headPitchDeg(),
                input.attackAnim(),
                input.crouching(),
                input.sprinting(),
                input.onGround(),
                input.swimming(),
                input.fallFlying(),
                input.passenger(),
                input.holdingRightItem(),
                input.holdingLeftItem(),
                input.worldPosition(),
                input.bodyYawDeg(),
                input.config()
        );
    }

    private static boolean isJiggleBonesEnabled() {
        try {
            return ModClientConfig.enableJiggleBones.get();
        } catch (IllegalStateException ignored) {
            return true;
        }
    }
}
