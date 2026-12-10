package com.gmodmodels.client.render;

import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.IGModModelEntity;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.LinkedHashMap;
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

    private final SourceModelRenderer modelRenderer;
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
            boolean inShadowPass = IrisCompat.isRenderingShadowPass();
            float dt = inShadowPass ? 0.0f : modelRenderer.computeDeltaSeconds(instanceKey, config.frozen());
            float ageSeconds = config.frozen() ? 0.0f : (entity.tickCount + partialTick) / 20.0f;

            double entityX = Mth.lerp(partialTick, entity.xo, entity.getX());
            double entityY = Mth.lerp(partialTick, entity.yo, entity.getY());
            double entityZ = Mth.lerp(partialTick, entity.zo, entity.getZ());
            Vector3f worldPos = new Vector3f((float) entityX, (float) entityY, (float) entityZ);

            float targetHeadYaw = 0.0f;
            float targetHeadPitch = 0.0f;
            Vector3f localUp = qRender.transform(new Vector3f(0.0f, 1.0f, 0.0f));
            if (config.lookAtPlayer() && !config.frozen() && localUp.y > 0.7f && entity.level() != null) {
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

            LookState lookState = lookStates.computeIfAbsent(entity.getId(), ignored -> new LookState());
            if (!inShadowPass && !config.frozen() && dt > 0.0f) {
                float alpha = 1.0f - (float) Math.exp(-LOOK_DAMPING_RATE * dt);
                lookState.yaw += (targetHeadYaw - lookState.yaw) * alpha;
                lookState.pitch += (targetHeadPitch - lookState.pitch) * alpha;
            }
            float headYawDeg = lookState.yaw;
            float headPitchDeg = lookState.pitch;

            boolean grounded = entity.onGround()
                    || (entity.level() != null && !entity.level().noCollision(entity, entity.getBoundingBox().move(0.0, -0.15, 0.0)));

            EntityAnimInput input = new EntityAnimInput(
                    ageSeconds,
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

            modelRenderer.renderWorldModel(
                    model,
                    config,
                    input,
                    instanceKey,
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

    private static final class LookState {
        float yaw;
        float pitch;
    }
}
