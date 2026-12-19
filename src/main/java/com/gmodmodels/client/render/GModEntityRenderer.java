package com.gmodmodels.client.render;

import com.gmodmodels.animation.EmoteRetargeter;
import com.gmodmodels.animation.JiggleBoneSimulator;
import com.gmodmodels.animation.SkeletonSolver;
import com.gmodmodels.animation.SourceRagdollSolver;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.client.emote.ClientEmoteController;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.physics.MinecraftVoxelCollider;
import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.api.IGModModelEntity;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceSequence;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link EntityRenderer} for world-placed entities implementing {@link IGModModelEntity}.
 */
public final class GModEntityRenderer extends EntityRenderer<Entity> {
    private static final double LOOK_AT_PLAYER_RANGE = 12.0;
    private static final float FOV_FULL_DEG = 75.0f;
    private static final float FOV_ZERO_DEG = 120.0f;
    private static final double LOOK_DAMPING_RATE = 10.0;
    private static final int MAX_LOOK_STATES = 256;
    private static final float EMOTE_CROSSFADE_SEC = 0.18f;

    private final SourceModelRenderer modelRenderer;
    private final JiggleBoneSimulator emoteJiggleSimulator = new JiggleBoneSimulator();
    private final Map<Integer, LookState> lookStates = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, LookState> eldest) {
            return size() > MAX_LOOK_STATES;
        }
    };

    public GModEntityRenderer(EntityRendererProvider.Context context, SourceModelRenderer modelRenderer) {
        super(context);
        this.modelRenderer = modelRenderer;
        this.shadowRadius = 0.4f;
    }

    @Override
    public void render(
            Entity entity,
            float entityYaw,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight
    ) {
        if (!(entity instanceof IGModModelEntity modelEntity)) {
            return;
        }
        if (!SourceModelRenderer.shouldRenderCurrentPass()) {
            return;
        }

        ModelAppearanceConfig config = modelEntity.getAppearance();
        float modelYaw = Mth.rotLerp(partialTick, entity.yRotO, entity.getYRot());
        if (!Float.isFinite(modelYaw)) {
            modelYaw = modelEntity.getModelYaw();
        }
        Quaternionf qRender = modelEntity.getInterpolatedOrientation(partialTick);
        Vector3f localCom = modelEntity.getLocalCenterOfMass();
        float comHeight = modelEntity.getComHeightOffset(partialTick);

        ISourceModelManager manager = SourceModelRegistry.get();
        LoadedSourceModel model = (manager != null && config.isActive())
                ? manager.getOrLoad(config.modelId())
                : null;

        poseStack.pushPose();
        poseStack.translate(0.0f, comHeight, 0.0f);
        poseStack.mulPose(qRender);
        poseStack.translate(-localCom.x, -localCom.y, -localCom.z);

        if (model != null) {
            String instanceKey = "figure:" + entity.getId();
            GModFigureEntity figureEntity = entity instanceof GModFigureEntity figure ? figure : null;
            GModFigureEntity ragdoll = figureEntity != null && figureEntity.isRagdolled() ? figureEntity : null;
            boolean gamePaused = ClientEmoteController.getInstance().syncAndGetGamePaused();
            boolean animationPaused = config.frozen() || gamePaused;
            boolean inShadowPass = IrisCompat.isRenderingShadowPass();
            float dt = inShadowPass ? 0.0f : modelRenderer.computeDeltaSeconds(instanceKey, animationPaused);
            float ageSeconds = config.frozen() ? 0.0f : (entity.tickCount + partialTick) / 20.0f;

            double entityX = Mth.lerp(partialTick, entity.xo, entity.getX());
            double entityY = Mth.lerp(partialTick, entity.yo, entity.getY());
            double entityZ = Mth.lerp(partialTick, entity.zo, entity.getZ());
            Vector3f worldPos = new Vector3f((float) entityX, (float) entityY, (float) entityZ);

            LookState lookState = lookStates.computeIfAbsent(entity.getId(), ignored -> new LookState());

            EmoteDefinition rawEmoteDef = (ragdoll == null && figureEntity != null && figureEntity.hasActiveEmote())
                    ? EmoteCatalog.getInstance().findById(figureEntity.getEmoteId())
                    : null;
            boolean figureEmotePlaying = rawEmoteDef != null
                    && !(rawEmoteDef.id().equals(lookState.activeEmoteId)
                            && lookState.activeEmoteNonce == figureEntity.getEmoteNonce()
                            && lookState.emoteOneShotFinished
                            && !figureEntity.isEmoteLoop());

            float targetHeadYaw = 0.0f;
            float targetHeadPitch = 0.0f;
            Vector3f localUp = qRender.transform(new Vector3f(0.0f, 1.0f, 0.0f));
            if (ragdoll == null && !figureEmotePlaying && config.lookAtPlayer() && !animationPaused
                    && localUp.y > 0.7f && entity.level() != null) {
                Player nearest = entity.level().getNearestPlayer(entity, LOOK_AT_PLAYER_RANGE);
                if (nearest != null) {
                    Vec3 playerEye = nearest.getEyePosition(partialTick);
                    double dx = playerEye.x - entityX;
                    double dz = playerEye.z - entityZ;
                    double horizDist = Math.sqrt(dx * dx + dz * dz);
                    double pitchHoriz = Math.max(horizDist, 0.75);

                    float fovWeight = 0.0f;
                    float rawYaw = 0.0f;
                    if (horizDist > 0.05) {
                        float targetYaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
                        float wrappedOffset = Mth.wrapDegrees(targetYaw - modelYaw);
                        float absYaw = Math.abs(wrappedOffset);
                        if (absYaw <= FOV_FULL_DEG) {
                            fovWeight = 1.0f;
                        } else if (absYaw < FOV_ZERO_DEG) {
                            float t = (FOV_ZERO_DEG - absYaw) / (FOV_ZERO_DEG - FOV_FULL_DEG);
                            fovWeight = t * t * (3.0f - 2.0f * t);
                        }
                        rawYaw = Mth.clamp(wrappedOffset, -65.0f, 65.0f);
                    }

                    float safeEyeOffset = (model.eyePosition().y > 0.25f
                            ? model.eyePosition().y
                            : Math.max(0.5f, model.hullMax().y * 0.88f)) * config.scale();
                    double eyeY = entityY + safeEyeOffset;
                    double dy = playerEye.y - eyeY;
                    float rawPitch = Mth.clamp((float) (-Math.toDegrees(Math.atan2(dy, pitchHoriz))), -35.0f, 35.0f);

                    targetHeadYaw = rawYaw * fovWeight;
                    targetHeadPitch = rawPitch * fovWeight;
                }
            }

            if (!inShadowPass && !animationPaused && dt > 0.0f) {
                float alpha = 1.0f - (float) Math.exp(-LOOK_DAMPING_RATE * dt);
                lookState.yaw += (targetHeadYaw - lookState.yaw) * alpha;
                lookState.pitch += (targetHeadPitch - lookState.pitch) * alpha;
            }
            float headYawDeg = figureEmotePlaying ? 0.0f : lookState.yaw;
            float headPitchDeg = figureEmotePlaying ? 0.0f : lookState.pitch;

            boolean grounded = entity.onGround()
                    || (entity.level() != null && !entity.level().noCollision(entity, entity.getBoundingBox().move(0.0, -0.15, 0.0)));

            EntityAnimInput input = new EntityAnimInput(
                    ragdoll == null ? ageSeconds : 0.0f,
                    dt,
                    0.0f,
                    0.0f,
                    headYawDeg,
                    headPitchDeg,
                    0.0f,
                    false,
                    false,
                    grounded,
                    false,
                    false,
                    false,
                    false,
                    false,
                    worldPos,
                    modelYaw,
                    config
            );

            ModelPoseResult pose = SourceModelRenderer.evaluatePose(instanceKey, model, input);
            if (ragdoll != null) {
                if (!inShadowPass) {
                    lookState.resetEmote();
                }
                boolean solverOutdated = lookState.ragdollSolver == null
                        || lookState.bones != model.bones()
                        || Math.abs(lookState.ragdollScale - config.scale()) > 1.0e-4f
                        || Math.abs(lookState.ragdollYawOffset - config.yawOffsetDeg()) > 1.0e-3f;
                if (solverOutdated) {
                    Matrix4f[] bindWorld = SkeletonSolver.solveBindWorldMatrices(model, input);
                    PhysicsShapeProfile profile = ragdoll.getPhysicsProfile();
                    Vector3f he = profile.halfExtents();
                    float torsoHalfThickness = Math.min(he.x, he.z);
                    lookState.ragdollSolver = new SourceRagdollSolver(
                            model.bones(), bindWorld, torsoHalfThickness, entity.getId());
                    lookState.bones = model.bones();
                    lookState.ragdollScale = config.scale();
                    lookState.ragdollYawOffset = config.yawOffsetDeg();
                    lookState.hasLastRenderPos = false;
                }

                float progress = ragdoll.recoveryProgress();
                float easedRecovery = progress * progress * (3.0f - 2.0f * progress);
                float ragdollWeight = 1.0f - easedRecovery;

                if (lookState.ragdollSolver.isSupported()) {
                    Vector3f smoothVel = computeFrameVelocity(lookState, entity, entityX, entityY, entityZ, dt, inShadowPass);
                    if ((!inShadowPass && !animationPaused) || !lookState.ragdollSolver.isInitialized()) {
                        float stepDt = (inShadowPass || animationPaused) ? 0.0f : dt;
                        MinecraftVoxelCollider collider = entity.level() != null
                                ? new MinecraftVoxelCollider(entity.level(), entity)
                                : null;
                        lookState.ragdollSolver.step(
                                stepDt,
                                worldPos,
                                comHeight,
                                localCom,
                                qRender,
                                smoothVel,
                                ragdoll.getClientAngularVelocity(),
                                ragdoll.isGrabbed(),
                                grounded,
                                progress,
                                pose,
                                collider
                        );
                    }
                    lookState.ragdollSolver.applyToPose(
                            pose,
                            worldPos,
                            comHeight,
                            localCom,
                            qRender,
                            ragdollWeight
                    );
                }
            } else {
                lookState.ragdollSolver = null;
                lookState.bones = null;
                lookState.hasLastRenderPos = false;

                if (rawEmoteDef != null && figureEntity != null) {
                    pose = evaluateFigureEmotePose(
                            figureEntity,
                            model,
                            config,
                            input,
                            pose,
                            rawEmoteDef,
                            lookState,
                            dt,
                            partialTick,
                            animationPaused,
                            inShadowPass
                    );
                } else if (!inShadowPass) {
                    lookState.resetEmote();
                }
            }
            modelRenderer.renderPreEvaluatedWorldModel(
                    model,
                    config,
                    pose,
                    poseStack,
                    bufferSource,
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    0.0f,
                    partialTick
            );
        } else if (SourceModelRenderer.isMissingModelError3DEnabled()) {
            ErrorModelRenderer.render(
                    poseStack,
                    bufferSource,
                    modelRenderer.getTextureManager().getWhiteMcLocation(),
                    packedLight,
                    config.scale()
            );
        }

        poseStack.popPose();

        // Render custom name tag cleanly if present
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
    }

    @Override
    protected float getShadowRadius(Entity entity) {
        if (!SourceModelRenderer.isModelShadowsEnabled()) {
            return 0.0f;
        }
        if (entity instanceof IGModModelEntity modelEntity) {
            return modelEntity.getVisualShadowRadius();
        }
        return super.getShadowRadius(entity);
    }

    @Override
    public ResourceLocation getTextureLocation(Entity entity) {
        return modelRenderer.getTextureManager().getWhiteMcLocation();
    }

    private static Vector3f computeFrameVelocity(
            LookState lookState,
            Entity entity,
            double rx,
            double ry,
            double rz,
            float dt,
            boolean inShadowPass
    ) {
        Vector3f fallback = new Vector3f(
                (float) (entity.getX() - entity.xo),
                (float) (entity.getY() - entity.yo),
                (float) (entity.getZ() - entity.zo)
        ).mul(20.0f);
        if (inShadowPass) {
            return lookState.hasLastRenderPos ? new Vector3f(lookState.smoothedVel) : fallback;
        }
        if (lookState.hasLastRenderPos && dt > 1.0e-4f) {
            Vector3f frameVel = new Vector3f(
                    (float) ((rx - lookState.lastRenderX) / dt),
                    (float) ((ry - lookState.lastRenderY) / dt),
                    (float) ((rz - lookState.lastRenderZ) / dt)
            );
            if (Float.isFinite(frameVel.lengthSquared()) && frameVel.lengthSquared() < 1600.0f) {
                float alpha = 1.0f - (float) Math.exp(-dt / 0.035f);
                lookState.smoothedVel.lerp(frameVel, alpha);
            }
        } else {
            lookState.smoothedVel.set(fallback);
        }
        lookState.lastRenderX = rx;
        lookState.lastRenderY = ry;
        lookState.lastRenderZ = rz;
        lookState.hasLastRenderPos = true;
        return new Vector3f(lookState.smoothedVel);
    }

    private ModelPoseResult evaluateFigureEmotePose(
            GModFigureEntity figure,
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            EntityAnimInput input,
            ModelPoseResult basePose,
            EmoteDefinition rawDef,
            LookState lookState,
            float dt,
            float partialTick,
            boolean animationPaused,
            boolean inShadowPass
    ) {
        boolean emoteLoop = figure.isEmoteLoop();
        float emoteSpeed = figure.getEmoteSpeed();
        int emoteNonce = figure.getEmoteNonce();
        long emoteStartTick = figure.getEmoteStartTick();
        boolean syncedEmote = emoteStartTick >= 0L && figure.level() != null;
        EmoteDefinition effectiveDef = EmoteRetargeter.withLoopOverride(rawDef, emoteLoop);

        int boneCount = model.bones().size();
        boolean emoteChanged = !rawDef.id().equals(lookState.activeEmoteId)
                || lookState.activeEmoteNonce != emoteNonce
                || lookState.activeEmoteStartTick != emoteStartTick;

        float evalElapsedSec;
        float evalBlendElapsedSec;
        boolean evalOneShotFinished;
        ModelPoseResult evalBlendFromPose;

        if (syncedEmote) {
            float syncedElapsed = GModFigureEntity.computeSyncedEmoteElapsedSeconds(
                    figure.level().getGameTime(),
                    emoteStartTick,
                    partialTick,
                    emoteSpeed
            );
            if (!inShadowPass) {
                if (emoteChanged) {
                    boolean skipInitialBlend = syncedElapsed > EMOTE_CROSSFADE_SEC && lookState.lastEmotePose == null;
                    if (skipInitialBlend) {
                        lookState.emoteBlendFromPose = null;
                        lookState.emoteBlendElapsedSec = EMOTE_CROSSFADE_SEC;
                    } else {
                        lookState.emoteBlendFromPose = (lookState.lastEmotePose != null
                                && lookState.lastEmotePose.worldBoneMatrices().length == boneCount)
                                ? lookState.lastEmotePose
                                : basePose;
                        lookState.emoteBlendElapsedSec = 0.0f;
                    }
                    lookState.emoteElapsedSec = syncedElapsed;
                    lookState.emoteOneShotFinished = false;
                    lookState.activeEmoteId = rawDef.id();
                    lookState.activeEmoteNonce = emoteNonce;
                    lookState.activeEmoteStartTick = emoteStartTick;
                } else if (lookState.emoteOneShotFinished && emoteLoop) {
                    lookState.emoteBlendFromPose = (lookState.lastEmotePose != null
                            && lookState.lastEmotePose.worldBoneMatrices().length == boneCount)
                            ? lookState.lastEmotePose
                            : basePose;
                    lookState.emoteElapsedSec = syncedElapsed;
                    lookState.emoteBlendElapsedSec = 0.0f;
                    lookState.emoteOneShotFinished = false;
                }

                updateSyncedFigureEmoteTimers(lookState, animationPaused, syncedElapsed, dt);

                evalElapsedSec = lookState.emoteElapsedSec;
                evalBlendElapsedSec = lookState.emoteBlendElapsedSec;
                evalOneShotFinished = lookState.emoteOneShotFinished;
                evalBlendFromPose = lookState.emoteBlendFromPose;
            } else {
                // Shadow passes must remain read-only: never mutate LookState.
                evalElapsedSec = animationPaused
                        ? (emoteChanged ? syncedElapsed : lookState.emoteElapsedSec)
                        : syncedElapsed;
                evalBlendElapsedSec = emoteChanged ? EMOTE_CROSSFADE_SEC : lookState.emoteBlendElapsedSec;
                evalOneShotFinished = !emoteChanged && lookState.emoteOneShotFinished && !emoteLoop;
                evalBlendFromPose = emoteChanged ? null : lookState.emoteBlendFromPose;
            }
        } else if (!inShadowPass) {
            if (emoteChanged) {
                lookState.emoteBlendFromPose = (lookState.lastEmotePose != null
                        && lookState.lastEmotePose.worldBoneMatrices().length == boneCount)
                        ? lookState.lastEmotePose
                        : basePose;
                lookState.emoteElapsedSec = 0.0f;
                lookState.emoteBlendElapsedSec = 0.0f;
                lookState.emoteOneShotFinished = false;
                lookState.activeEmoteId = rawDef.id();
                lookState.activeEmoteNonce = emoteNonce;
                lookState.activeEmoteStartTick = emoteStartTick;
            } else if (lookState.emoteOneShotFinished && emoteLoop) {
                lookState.emoteBlendFromPose = (lookState.lastEmotePose != null
                        && lookState.lastEmotePose.worldBoneMatrices().length == boneCount)
                        ? lookState.lastEmotePose
                        : basePose;
                lookState.emoteElapsedSec = 0.0f;
                lookState.emoteBlendElapsedSec = 0.0f;
                lookState.emoteOneShotFinished = false;
            }

            advanceUnsyncedFigureEmoteTimers(lookState, animationPaused, dt, emoteSpeed);

            evalElapsedSec = lookState.emoteElapsedSec;
            evalBlendElapsedSec = lookState.emoteBlendElapsedSec;
            evalOneShotFinished = lookState.emoteOneShotFinished;
            evalBlendFromPose = lookState.emoteBlendFromPose;
        } else {
            // Shadow passes must remain read-only: never advance timers or mutate crossfade state.
            if (emoteChanged) {
                evalElapsedSec = 0.0f;
                evalBlendElapsedSec = 0.0f;
                evalOneShotFinished = false;
                evalBlendFromPose = (lookState.lastEmotePose != null
                        && lookState.lastEmotePose.worldBoneMatrices().length == boneCount)
                        ? lookState.lastEmotePose
                        : basePose;
            } else {
                evalElapsedSec = lookState.emoteElapsedSec;
                evalBlendElapsedSec = lookState.emoteBlendElapsedSec;
                evalOneShotFinished = lookState.emoteOneShotFinished && !emoteLoop;
                evalBlendFromPose = lookState.emoteBlendFromPose;
            }
        }

        EmoteCatalog.DecodedEmoteClip clip = EmoteCatalog.getInstance().loadClip(rawDef.id(), false);
        LoadedSourceModel emoteRig = clip != null ? clip.emoteRig() : null;
        SourceSequence emoteSeq = clip != null ? clip.sequence() : null;

        if (!evalOneShotFinished && !emoteLoop
                && EmoteRetargeter.isOneShotFinished(effectiveDef, emoteSeq, evalElapsedSec)) {
            evalOneShotFinished = true;
            evalBlendFromPose = (lookState.lastEmotePose != null
                    && lookState.lastEmotePose.worldBoneMatrices().length == boneCount)
                    ? lookState.lastEmotePose
                    : basePose;
            evalBlendElapsedSec = 0.0f;
            if (!inShadowPass) {
                lookState.emoteOneShotFinished = true;
                lookState.emoteBlendFromPose = evalBlendFromPose;
                lookState.emoteBlendElapsedSec = 0.0f;
            }
        }

        if (evalOneShotFinished) {
            if (evalBlendFromPose != null
                    && evalBlendFromPose.worldBoneMatrices().length == boneCount
                    && evalBlendElapsedSec < EMOTE_CROSSFADE_SEC) {
                float returnAlpha = Mth.clamp(evalBlendElapsedSec / EMOTE_CROSSFADE_SEC, 0.0f, 1.0f);
                ModelPoseResult blended = EmoteRetargeter.crossfadePoses(evalBlendFromPose, basePose, returnAlpha, model);
                return preserveFlexWeights(blended, basePose);
            }
            if (!inShadowPass) {
                lookState.emoteBlendFromPose = null;
                lookState.lastEmotePose = null;
            }
            return basePose;
        }

        ModelPoseResult targetPose = EmoteRetargeter.retargetFullBody(
                model,
                config,
                emoteRig,
                emoteSeq,
                evalElapsedSec,
                effectiveDef
        );

        ModelPoseResult resolvedPose;
        if (evalBlendFromPose != null
                && evalBlendFromPose.worldBoneMatrices().length == boneCount
                && evalBlendElapsedSec < EMOTE_CROSSFADE_SEC) {
            float alpha = Mth.clamp(evalBlendElapsedSec / EMOTE_CROSSFADE_SEC, 0.0f, 1.0f);
            resolvedPose = EmoteRetargeter.crossfadePoses(evalBlendFromPose, targetPose, alpha, model);
        } else {
            resolvedPose = targetPose;
            if (!inShadowPass) {
                lookState.emoteBlendFromPose = null;
            }
        }

        if (!inShadowPass
                && !animationPaused
                && dt > 0.0f
                && resolvedPose.worldBoneMatrices().length == boneCount
                && resolvedPose.skinningMatrices().length == boneCount) {
            emoteJiggleSimulator.simulate(
                    "figure_emote:" + figure.getId(),
                    model,
                    input,
                    dt,
                    resolvedPose.worldBoneMatrices(),
                    resolvedPose.skinningMatrices()
            );
        }

        resolvedPose = preserveFlexWeights(resolvedPose, basePose);
        if (!inShadowPass) {
            lookState.lastEmotePose = resolvedPose;
        }
        return resolvedPose;
    }

    private static ModelPoseResult preserveFlexWeights(ModelPoseResult pose, ModelPoseResult basePose) {
        if (pose.resolvedFlexWeights().isEmpty() && !basePose.resolvedFlexWeights().isEmpty()) {
            return new ModelPoseResult(pose.skinningMatrices(), pose.worldBoneMatrices(), basePose.resolvedFlexWeights());
        }
        return pose;
    }

    static void advanceUnsyncedFigureEmoteTimers(
            LookState lookState,
            boolean animationPaused,
            float dt,
            float emoteSpeed
    ) {
        if (!animationPaused && dt > 0.0f) {
            if (!lookState.emoteOneShotFinished) {
                lookState.emoteElapsedSec += dt * emoteSpeed;
            }
            lookState.emoteBlendElapsedSec += dt;
        }
    }

    static void updateSyncedFigureEmoteTimers(
            LookState lookState,
            boolean animationPaused,
            float syncedElapsed,
            float dt
    ) {
        if (!animationPaused) {
            lookState.emoteElapsedSec = syncedElapsed;
            if (dt > 0.0f) {
                lookState.emoteBlendElapsedSec += dt;
            }
        }
    }

    static final class LookState {
        float yaw;
        float pitch;
        SourceRagdollSolver ragdollSolver;
        List<SourceBone> bones;
        float ragdollScale;
        float ragdollYawOffset;
        double lastRenderX;
        double lastRenderY;
        double lastRenderZ;
        boolean hasLastRenderPos;
        final Vector3f smoothedVel = new Vector3f();

        String activeEmoteId;
        int activeEmoteNonce;
        long activeEmoteStartTick = GModFigureEntity.UNSYNCED_EMOTE_START_TICK;
        float emoteElapsedSec;
        boolean emoteOneShotFinished;
        ModelPoseResult emoteBlendFromPose;
        float emoteBlendElapsedSec;
        ModelPoseResult lastEmotePose;

        void resetEmote() {
            activeEmoteId = null;
            activeEmoteNonce = 0;
            activeEmoteStartTick = GModFigureEntity.UNSYNCED_EMOTE_START_TICK;
            emoteElapsedSec = 0.0f;
            emoteOneShotFinished = false;
            emoteBlendFromPose = null;
            emoteBlendElapsedSec = 0.0f;
            lastEmotePose = null;
        }
    }
}
