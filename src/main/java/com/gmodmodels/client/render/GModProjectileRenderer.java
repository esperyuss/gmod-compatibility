package com.gmodmodels.client.render;

import com.gmodmodels.animation.SkeletonSolver;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.common.entity.GModProjectileEntity;
import com.gmodmodels.common.weapon.WeaponProjectileSpec.ProjectileKind;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * {@link EntityRenderer} for {@link GModProjectileEntity}, rendering either the addon-included
 * Source {@code .mdl} projectile (e.g. {@code rocket_rlx.mdl}, {@code grenade_ag36.mdl}) or
 * category-specific procedural 3D GMod projectiles (bullets with glowing tracer streaks, buckshot
 * pellets, fallback rockets/grenades, bolts, and cyan energy bolts).
 */
public final class GModProjectileRenderer extends EntityRenderer<GModProjectileEntity> {
    private static final int MAX_CACHED_BIND_POSES = 32;

    private record CachedBindPose(
            LoadedSourceModel model,
            ModelPoseResult pose,
            Vector3f center,
            float baseScale,
            float alignYawDeg,
            float alignPitchDeg,
            float tailLocalZ
    ) {
    }

    private final SourceModelRenderer modelRenderer;
    private final Map<UUID, ProjectileLaunchVisual.FirstPersonPath> firstPersonPaths = new WeakHashMap<>();
    private final Map<String, CachedBindPose> bindPoseCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedBindPose> eldest) {
            return size() > MAX_CACHED_BIND_POSES;
        }
    };

    public GModProjectileRenderer(EntityRendererProvider.Context context, SourceModelRenderer modelRenderer) {
        super(context);
        this.modelRenderer = modelRenderer;
        this.shadowRadius = 0.0f;
    }

    @Override
    public boolean shouldRender(GModProjectileEntity entity, Frustum frustum, double x, double y, double z) {
        // A turning player's world barrel can be outside the camera while the hand is still visible.
        return super.shouldRender(entity, frustum, x, y, z)
                || (entity.tickCount <= 1 && entity.getAimDistance() > 0.0f
                    && entity.getTrackingStart().distanceToSqr(x, y, z) <= 64.0
                    && ClientWeaponMuzzle.isLocalFirstPerson(entity));
    }

    @Override
    public void render(
            GModProjectileEntity entity,
            float entityYaw,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight
    ) {
        if (!SourceModelRenderer.shouldRenderCurrentPass()) {
            return;
        }

        Vec3 vel = entity.getDeltaMovement();
        if (vel.lengthSqr() < 1.0e-6) {
            vel = Vec3.directionFromRotation(entity.getXRot(), entity.getYRot());
        }
        ProjectileKind kind = entity.getProjectileKind();
        var visual = projectileVisual(entity, kind, vel, partialTick);
        Vec3 dir = visual.direction();
        poseStack.pushPose();
        poseStack.translate(visual.offset().x, visual.offset().y, visual.offset().z);

        double horiz = Math.hypot(dir.x, dir.z);
        float yawRad = (float) Math.atan2(dir.x, dir.z);
        float pitchRad = (float) -Math.atan2(dir.y, horiz);

        poseStack.mulPose(Axis.YP.rotation(yawRad));
        poseStack.mulPose(Axis.XP.rotation(pitchRad));

        String modelId = entity.getProjectileModelId();
        boolean renderedMdl = false;

        if (!modelId.isEmpty()) {
            ISourceModelManager manager = SourceModelRegistry.get();
            LoadedSourceModel model = manager != null ? manager.getOrLoad(modelId) : null;
            if (model != null && !model.bones().isEmpty()) {
                CachedBindPose cached = getOrCreateBindPose(modelId, model);
                float totalScale = cached.baseScale() * entity.getModelScale();

                poseStack.pushPose();
                poseStack.scale(totalScale, totalScale, totalScale);
                if (cached.alignYawDeg() != 0.0f) {
                    poseStack.mulPose(Axis.YP.rotationDegrees(cached.alignYawDeg()));
                }
                if (cached.alignPitchDeg() != 0.0f) {
                    poseStack.mulPose(Axis.XP.rotationDegrees(cached.alignPitchDeg()));
                }
                poseStack.translate(-cached.center().x(), -cached.center().y(), -cached.center().z());

                ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(modelId);
                modelRenderer.renderPreEvaluatedWorldModel(
                        model,
                        cfg,
                        cached.pose(),
                        poseStack,
                        bufferSource,
                        packedLight,
                        OverlayTexture.NO_OVERLAY,
                        0.0f,
                        partialTick
                );
                poseStack.popPose();

                if (kind == ProjectileKind.ROCKET) {
                    renderRocketExhaust(poseStack, bufferSource, cached.tailLocalZ() * totalScale);
                }
                renderedMdl = true;
            }
        }

        if (!renderedMdl) {
            renderProceduralProjectile(poseStack, bufferSource, packedLight, kind, visual.travel());
        }

        poseStack.popPose();
    }

    private ProjectileLaunchVisual projectileVisual(
            GModProjectileEntity entity, ProjectileKind kind, Vec3 velocity, float partialTick
    ) {
        boolean firstPerson = ClientWeaponMuzzle.isLocalFirstPerson(entity);
        boolean launching = entity.tickCount <= 1;
        if (firstPerson && kind.isBullet() && entity.getAimDistance() > 0.0f) {
            var path = firstPersonPaths.get(entity.getUUID());
            if (path == null && launching) {
                path = ProjectileLaunchVisual.FirstPersonPath.create(
                        entity.getTrackingStart(),
                        ClientWeaponMuzzle.renderedOrigin(entity, partialTick, true), entity.getAimDistance());
                if (path != null) {
                    firstPersonPaths.put(entity.getUUID(), path);
                }
            }
            if (path != null) {
                return path.interpolate(new Vec3(entity.xOld, entity.yOld, entity.zOld),
                        entity.position(), velocity, partialTick);
            }
        }
        if (launching) {
            return ProjectileLaunchVisual.sample(entity.getPosition(0.0f), entity.position(), velocity,
                    ClientWeaponMuzzle.renderedOrigin(entity, partialTick, firstPerson),
                    entity.tickCount == 0 ? 0.0f : partialTick);
        }
        return new ProjectileLaunchVisual(Vec3.ZERO, velocity.normalize(), Float.POSITIVE_INFINITY);
    }

    @Override
    public ResourceLocation getTextureLocation(GModProjectileEntity entity) {
        return modelRenderer.getTextureManager().getWhiteMcLocation();
    }

    private CachedBindPose getOrCreateBindPose(String modelId, LoadedSourceModel model) {
        CachedBindPose existing = bindPoseCache.get(modelId);
        if (existing != null && existing.model() == model) {
            return existing;
        }

        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(modelId);
        EntityAnimInput staticInput = new EntityAnimInput(
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0.0f, cfg
        );
        SkeletonSolver.SolvedSkeleton solved = SkeletonSolver.solve(model, staticInput, null, null);
        ModelPoseResult pose = new ModelPoseResult(solved.skinningMatrices(), solved.worldBoneMatrices(), Map.of());

        Vector3f min = new Vector3f(model.hullMin());
        Vector3f max = new Vector3f(model.hullMax());
        Vector3f span = new Vector3f(max).sub(min);
        float spanX = Math.max(0.01f, Math.abs(span.x));
        float spanY = Math.max(0.01f, Math.abs(span.y));
        float spanZ = Math.max(0.01f, Math.abs(span.z));
        float maxSpan = Math.max(spanX, Math.max(spanY, spanZ));

        float desiredLen = Math.max(0.24f, Math.min(1.15f, maxSpan));
        float baseScale = maxSpan > 1.0e-4f ? (desiredLen / maxSpan) : 1.0f;

        float alignYaw = 0.0f;
        float alignPitch = 0.0f;
        float tailZ = -maxSpan * 0.5f;
        if (spanX > spanZ * 1.4f && spanX >= spanY) {
            alignYaw = -90.0f;
            tailZ = -spanX * 0.5f;
        } else if (spanY > spanZ * 1.4f && spanY >= spanX) {
            alignPitch = 90.0f;
            tailZ = -spanY * 0.5f;
        } else {
            tailZ = -spanZ * 0.5f;
        }

        Vector3f center = new Vector3f(min).add(max).mul(0.5f);
        CachedBindPose created = new CachedBindPose(model, pose, center, baseScale, alignYaw, alignPitch, tailZ);
        bindPoseCache.put(modelId, created);
        return created;
    }

    private void renderRocketExhaust(PoseStack poseStack, MultiBufferSource bufferSource, float tailZ) {
        ResourceLocation whiteTex = modelRenderer.getTextureManager().getWhiteMcLocation();
        VertexConsumer emissive = bufferSource.getBuffer(RenderType.entityTranslucentEmissive(whiteTex));
        Matrix4f mat = poseStack.last().pose();
        Vector3f normOut = new Vector3f();
        PoseStack.Pose pose = poseStack.last();

        addBox(emissive, mat, pose, normOut,
                -0.045f, -0.045f, tailZ - 0.14f,
                0.045f, 0.045f, tailZ + 0.02f,
                255, 165, 55, 220, LightTexture.FULL_BRIGHT);
    }

    private void renderProceduralProjectile(
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            ProjectileKind kind,
            float travel
    ) {
        ResourceLocation whiteTex = modelRenderer.getTextureManager().getWhiteMcLocation();
        Matrix4f mat = poseStack.last().pose();
        PoseStack.Pose pose = poseStack.last();
        Vector3f normOut = new Vector3f();

        VertexConsumer solid = bufferSource.getBuffer(RenderType.entitySolid(whiteTex));
        VertexConsumer emissive = bufferSource.getBuffer(RenderType.entityTranslucentEmissive(whiteTex));

        switch (kind) {
            case BULLET -> {
                addBox(solid, mat, pose, normOut, -0.016f, -0.016f, Math.max(-travel, -0.04f), 0.016f, 0.016f, 0.12f,
                        215, 170, 65, 255, packedLight);
                if (travel > 0.03f) {
                    addBox(emissive, mat, pose, normOut, -0.009f, -0.009f, Math.max(-travel, -0.68f), 0.009f, 0.009f, -0.03f,
                            255, 210, 100, 175, LightTexture.FULL_BRIGHT);
                }
            }
            case HEAVY_BULLET -> {
                addBox(solid, mat, pose, normOut, -0.020f, -0.020f, Math.max(-travel, -0.05f), 0.020f, 0.020f, 0.18f,
                        230, 185, 75, 255, packedLight);
                if (travel > 0.04f) {
                    addBox(emissive, mat, pose, normOut, -0.012f, -0.012f, Math.max(-travel, -1.15f), 0.012f, 0.012f, -0.04f,
                            255, 225, 130, 195, LightTexture.FULL_BRIGHT);
                }
            }
            case SHOTGUN_PELLET -> {
                addBox(solid, mat, pose, normOut, -0.014f, -0.014f, Math.max(-travel, -0.03f), 0.014f, 0.014f, 0.04f,
                        195, 195, 205, 255, packedLight);
                if (travel > 0.02f) {
                    addBox(emissive, mat, pose, normOut, -0.007f, -0.007f, Math.max(-travel, -0.30f), 0.007f, 0.007f, -0.02f,
                            255, 185, 90, 165, LightTexture.FULL_BRIGHT);
                }
            }
            case ROCKET -> {
                addBox(solid, mat, pose, normOut, -0.055f, -0.055f, -0.26f, 0.055f, 0.055f, 0.22f,
                        95, 110, 75, 255, packedLight);
                addBox(solid, mat, pose, normOut, -0.042f, -0.042f, 0.22f, 0.042f, 0.042f, 0.36f,
                        180, 55, 45, 255, packedLight);
                addBox(solid, mat, pose, normOut, -0.080f, -0.012f, -0.27f, 0.080f, 0.012f, -0.17f,
                        75, 80, 75, 255, packedLight);
                addBox(solid, mat, pose, normOut, -0.012f, -0.080f, -0.27f, 0.012f, 0.080f, -0.17f,
                        75, 80, 75, 255, packedLight);
                addBox(emissive, mat, pose, normOut, -0.042f, -0.042f, -0.44f, 0.042f, 0.042f, -0.25f,
                        255, 165, 55, 225, LightTexture.FULL_BRIGHT);
            }
            case GRENADE -> {
                addBox(solid, mat, pose, normOut, -0.050f, -0.050f, -0.12f, 0.050f, 0.050f, 0.04f,
                        185, 155, 65, 255, packedLight);
                addBox(solid, mat, pose, normOut, -0.045f, -0.045f, 0.04f, 0.045f, 0.045f, 0.16f,
                        95, 120, 75, 255, packedLight);
                addBox(emissive, mat, pose, normOut, -0.022f, -0.022f, -0.20f, 0.022f, 0.022f, -0.11f,
                        255, 140, 45, 190, LightTexture.FULL_BRIGHT);
            }
            case BOLT -> {
                addBox(solid, mat, pose, normOut, -0.014f, -0.014f, -0.26f, 0.014f, 0.014f, 0.20f,
                        115, 125, 138, 255, packedLight);
                addBox(emissive, mat, pose, normOut, -0.018f, -0.018f, 0.20f, 0.018f, 0.018f, 0.34f,
                        255, 130, 35, 240, LightTexture.FULL_BRIGHT);
            }
            case ENERGY -> {
                addBox(emissive, mat, pose, normOut, -0.020f, -0.020f, -0.25f, 0.020f, 0.020f, 0.28f,
                        240, 252, 255, 250, LightTexture.FULL_BRIGHT);
                addBox(emissive, mat, pose, normOut, -0.045f, -0.045f, -0.34f, 0.045f, 0.045f, 0.34f,
                        65, 215, 255, 140, LightTexture.FULL_BRIGHT);
            }
        }
    }

    private static void addBox(
            VertexConsumer consumer,
            Matrix4f mat,
            PoseStack.Pose pose,
            Vector3f normOut,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            int r, int g, int b, int a,
            int light
    ) {
        // +Z (Front)
        addQuad(consumer, mat, pose, normOut, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0, 0, 1, r, g, b, a, light);
        // -Z (Back)
        addQuad(consumer, mat, pose, normOut, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0, 0, -1, r, g, b, a, light);
        // +X (Right)
        addQuad(consumer, mat, pose, normOut, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1, 0, 0, r, g, b, a, light);
        // -X (Left)
        addQuad(consumer, mat, pose, normOut, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1, 0, 0, r, g, b, a, light);
        // +Y (Top)
        addQuad(consumer, mat, pose, normOut, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0, 1, 0, r, g, b, a, light);
        // -Y (Bottom)
        addQuad(consumer, mat, pose, normOut, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0, -1, 0, r, g, b, a, light);
    }

    private static void addQuad(
            VertexConsumer consumer,
            Matrix4f mat,
            PoseStack.Pose pose,
            Vector3f normOut,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float nx, float ny, float nz,
            int r, int g, int b, int a,
            int light
    ) {
        pose.transformNormal(nx, ny, nz, normOut);
        addVert(consumer, mat, x0, y0, z0, r, g, b, a, light, normOut);
        addVert(consumer, mat, x1, y1, z1, r, g, b, a, light, normOut);
        addVert(consumer, mat, x2, y2, z2, r, g, b, a, light, normOut);
        addVert(consumer, mat, x3, y3, z3, r, g, b, a, light, normOut);
    }

    private static void addVert(
            VertexConsumer consumer,
            Matrix4f mat,
            float x, float y, float z,
            int r, int g, int b, int a,
            int light,
            Vector3f norm
    ) {
        consumer.addVertex(mat, x, y, z)
                .setColor(r, g, b, a)
                .setUv(0.5f, 0.5f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light)
                .setNormal(norm.x, norm.y, norm.z);
    }
}
