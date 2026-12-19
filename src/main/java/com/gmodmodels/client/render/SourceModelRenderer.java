package com.gmodmodels.client.render;

import com.gmodmodels.animation.EmoteRetargeter;
import com.gmodmodels.animation.FirstPersonWeaponArms;
import com.gmodmodels.animation.FlexEvaluator;
import com.gmodmodels.animation.SourceHandAttachmentResolver;
import com.gmodmodels.api.AnimationServiceRegistry;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.IAnimationService;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.api.IClientModelRenderer;
import com.gmodmodels.client.emote.EmoteIconCache;
import com.gmodmodels.client.sound.ClientSourceAudioPlayer;
import com.gmodmodels.client.weapon.ClientWeaponAnimController;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.entity.GModProjectileEntity;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceEyeballProjection;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Primary Source Engine model renderer implementing {@link IClientModelRenderer}.
 *
 * <p>Uses the custom GLSL 330 {@code VertexLitGeneric} pipeline by default and automatically
 * switches to the CPU-skinned Blaze3D {@link VertexConsumer} fallback when an Iris shaderpack
 * is active or {@link ModClientConfig#forceVanillaShaderFallback} is enabled.
 */
public final class SourceModelRenderer implements IClientModelRenderer {
    private static final String PREVIEW_INSTANCE_KEY = "__gui_preview__";
    private static final float MAX_DELTA_SECONDS = 0.05f;

    private final SourceShaderProgram shaderProgram = new SourceShaderProgram();
    private final SourceTextureManager textureManager = new SourceTextureManager();
    private final GpuMeshCache meshCache = new GpuMeshCache();
    private final Map<String, Long> lastFrameTimesNanos = new ConcurrentHashMap<>();
    private final Map<String, float[]> visiblePreviewBoundsCache = new ConcurrentHashMap<>();
    private @Nullable ByteBufferBuilder guiPreviewBufferBuilder;

    // Scratch CPU buffers for Blaze3D fallback path (render thread only)
    private float[] cpuMorphedPos = new float[0];
    private float[] cpuMorphedNorm = new float[0];
    private float[] cpuSkinnedPos = new float[0];
    private float[] cpuSkinnedNorm = new float[0];

    public SourceTextureManager getTextureManager() {
        return textureManager;
    }

    public float computeDeltaSeconds(String instanceKey, boolean frozen) {
        long now = System.nanoTime();
        Long prev = lastFrameTimesNanos.put(instanceKey, now);
        if (frozen || prev == null) {
            return 0.0f;
        }
        float dt = (now - prev) * 1.0e-9f;
        if (!Float.isFinite(dt) || dt < 0.0f) {
            return 0.0f;
        }
        return Math.min(dt, MAX_DELTA_SECONDS);
    }

    @Override
    public void invalidateGpuCaches() {
        RenderSystem.assertOnRenderThreadOrInit();
        shaderProgram.dispose();
        textureManager.invalidate();
        meshCache.invalidate();
        lastFrameTimesNanos.clear();
        visiblePreviewBoundsCache.clear();
        ClientSourceAudioPlayer.getInstance().stopAllEmoteAudio();
        ClientSourceAudioPlayer.getInstance().dispose();
        ClientWeaponAnimController.getInstance().clearAll();
        EmoteIconCache.getInstance().invalidate();
        if (guiPreviewBufferBuilder != null) {
            guiPreviewBufferBuilder.close();
            guiPreviewBufferBuilder = null;
        }
    }

    private ByteBufferBuilder ensureGuiPreviewBufferBuilder() {
        if (guiPreviewBufferBuilder == null) {
            guiPreviewBufferBuilder = new ByteBufferBuilder(262144);
        }
        return guiPreviewBufferBuilder;
    }

    @Override
    public EntityRenderer<Entity> createFigureRenderer(EntityRendererProvider.Context context) {
        return new GModEntityRenderer(context, this);
    }

    @Override
    public EntityRenderer<GModProjectileEntity> createProjectileRenderer(EntityRendererProvider.Context context) {
        return new GModProjectileRenderer(context, this);
    }

    @Override
    public void renderGuiPreview(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            float yawDeg,
            float pitchDeg,
            float zoom,
            ModelAppearanceConfig config,
            float partialTick
    ) {
        renderGuiPreviewWithEmote(graphics, x, y, width, height, yawDeg, pitchDeg, zoom, 0.0f, 0.0f, 0.0f, config, null, 0.0f, partialTick);
    }

    @Override
    public void renderGuiPreview(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            float yawDeg,
            float pitchDeg,
            float zoom,
            float panX,
            float panY,
            float panZ,
            ModelAppearanceConfig config,
            float partialTick
    ) {
        renderGuiPreviewWithEmote(graphics, x, y, width, height, yawDeg, pitchDeg, zoom, panX, panY, panZ, config, null, 0.0f, partialTick);
    }

    /**
     * Renders the GUI 3D preview, optionally retargeting a live {@link EmoteDefinition} animation
     * onto {@code config}'s playermodel (or {@code builtin:gmod_test_dummy} when vanilla is active).
     */
    public void renderGuiPreviewWithEmote(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            float yawDeg,
            float pitchDeg,
            float zoom,
            ModelAppearanceConfig config,
            @Nullable EmoteDefinition previewEmote,
            float emoteElapsedSec,
            float partialTick
    ) {
        renderGuiPreviewWithEmote(
                graphics, x, y, width, height, yawDeg, pitchDeg, zoom,
                0.0f, 0.0f, 0.0f, config, previewEmote, emoteElapsedSec, partialTick
        );
    }

    /**
     * Renders the GUI 3D preview with optional emote playback and camera-space pan offsets
     * ({@code panX} horizontal, {@code panY} vertical, {@code panZ} depth) applied along the
     * viewer axes.
     */
    public void renderGuiPreviewWithEmote(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            float yawDeg,
            float pitchDeg,
            float zoom,
            float panX,
            float panY,
            float panZ,
            ModelAppearanceConfig config,
            @Nullable EmoteDefinition previewEmote,
            float emoteElapsedSec,
            float partialTick
    ) {
        if (width <= 0 || height <= 0 || config == null) {
            return;
        }
        if (!config.isActive() && previewEmote == null) {
            return;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        ModelAppearanceConfig effectiveConfig = config.isActive()
                ? config
                : config.withModelId("builtin:gmod_test_dummy");
        LoadedSourceModel model = manager != null ? manager.getOrLoad(effectiveConfig.modelId()) : null;
        if (model == null && previewEmote != null && manager != null) {
            model = manager.getOrLoad("builtin:gmod_test_dummy");
        }
        if (model == null && !isMissingModelError3DEnabled()) {
            return;
        }

        graphics.flush();

        Minecraft mc = Minecraft.getInstance();
        Window window = mc.getWindow();
        double guiScale = Math.max(1.0, window.getGuiScale());
        int fbWidth = Math.max(1, window.getWidth());
        int fbHeight = Math.max(1, window.getHeight());

        int vpX = Math.max(0, (int) Math.round(x * guiScale));
        int vpY = Math.max(0, fbHeight - (int) Math.round((y + height) * guiScale));
        int vpW = Math.max(1, Math.min(fbWidth - vpX, (int) Math.round(width * guiScale)));
        int vpH = Math.max(1, Math.min(fbHeight - vpY, (int) Math.round(height * guiScale)));

        IntBuffer prevViewport = BufferUtils.createIntBuffer(4);
        IntBuffer prevScissorBox = BufferUtils.createIntBuffer(4);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, prevViewport);
        boolean prevScissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, prevScissorBox);

        try {
            GlStateManager._viewport(vpX, vpY, vpW, vpH);
            GlStateManager._enableScissorTest();
            GlStateManager._scissorBox(vpX, vpY, vpW, vpH);
            GlStateManager._depthMask(true);
            GL11.glDepthMask(true);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);

            float aspect = (float) vpW / (float) vpH;
            Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(36.0), aspect, 0.05f, 100.0f);

            if (model == null) {
                float distance = (1.80f * effectiveConfig.scale() * 1.48f) / Math.max(zoom, 0.25f);
                Matrix4f modelView = new Matrix4f()
                        .translate(0.0f, 0.0f, -distance)
                        .translate(panX, panY, panZ)
                        .rotateX((float) Math.toRadians(pitchDeg))
                        .rotateY((float) Math.toRadians(yawDeg))
                        .translate(0.0f, -0.90f * effectiveConfig.scale(), 0.0f);
                renderGuiErrorModel(projection, modelView);
                return;
            }

            float ageSeconds = (mc.player != null ? mc.player.tickCount + partialTick : (System.nanoTime() * 1.0e-9f)) / 20.0f;
            float dt = computeDeltaSeconds(PREVIEW_INSTANCE_KEY, effectiveConfig.frozen());
            EntityAnimInput input = new EntityAnimInput(
                    ageSeconds,
                    dt,
                    0.0f,
                    0.0f,
                    0.0f,
                    0.0f,
                    0.0f,
                    false,
                    false,
                    true,
                    false,
                    false,
                    false,
                    false,
                    false,
                    new Vector3f(),
                    0.0f,
                    effectiveConfig
            );
            ModelPoseResult pose;
            if (previewEmote != null) {
                EmoteCatalog.DecodedEmoteClip clip = EmoteCatalog.getInstance().loadClip(previewEmote.id(), false);
                pose = EmoteRetargeter.retargetFullBody(
                        model,
                        effectiveConfig,
                        clip != null ? clip.emoteRig() : null,
                        clip != null ? clip.sequence() : null,
                        emoteElapsedSec,
                        previewEmote
                );
            } else {
                pose = evaluatePose(PREVIEW_INSTANCE_KEY, model, input);
            }

            float centerX = 0.0f;
            float centerY = 0.90f * effectiveConfig.scale();
            float centerZ = 0.0f;
            float spanY = 1.80f * effectiveConfig.scale();
            float minY = model.hullMin().y * effectiveConfig.scale();
            float maxY = model.hullMax().y * effectiveConfig.scale();
            if (Float.isFinite(minY) && Float.isFinite(maxY) && maxY > minY) {
                centerY = (minY + maxY) * 0.5f;
                spanY = Math.max(0.45f, maxY - minY);
            }
            if (previewEmote == null) {
                float[] visibleBounds = resolveVisiblePreviewBoundsIfMixed(model, effectiveConfig, pose);
                if (visibleBounds != null) {
                    float safeScale = Math.max(0.001f, effectiveConfig.scale());
                    centerX = visibleBounds[0] * safeScale;
                    centerY = visibleBounds[1] * safeScale;
                    centerZ = visibleBounds[2] * safeScale;
                    spanY = Math.max(0.28f * safeScale, visibleBounds[3] * safeScale);
                }
            }
            float distance = (spanY * 1.48f) / Math.max(zoom, 0.25f);

            Matrix4f modelView = new Matrix4f()
                    .translate(0.0f, 0.0f, -distance)
                    .translate(panX, panY, panZ)
                    .rotateX((float) Math.toRadians(pitchDeg))
                    .rotateY((float) Math.toRadians(yawDeg))
                    .translate(-centerX, -centerY, -centerZ);

            if (!shouldUseGuiVanillaFallback()) {
                Vector3f keyDir = new Vector3f(0.55f, 0.72f, 0.65f).normalize();
                Vector3f fillDir = new Vector3f(-0.65f, 0.35f, -0.55f).normalize();
                Vector3f skyCol = new Vector3f(0.95f, 0.96f, 1.0f);
                Vector3f blockCol = new Vector3f(0.35f, 0.33f, 0.30f);

                renderWithShader(
                        model,
                        effectiveConfig,
                        pose,
                        null,
                        modelView,
                        projection,
                        blockCol,
                        skyCol,
                        keyDir,
                        fillDir,
                        0.0f,
                        false,
                        0.0f,
                        1.0f,
                        0.0f, 0.0f, 0.0f, 1.0f
                );
            } else {
                renderGuiFallbackBlaze3D(model, effectiveConfig, pose, projection, modelView);
            }
        } finally {
            GlStateManager._depthMask(prevDepthMask);
            GL11.glDepthMask(prevDepthMask);
            GlStateManager._viewport(prevViewport.get(0), prevViewport.get(1), prevViewport.get(2), prevViewport.get(3));
            GlStateManager._scissorBox(prevScissorBox.get(0), prevScissorBox.get(1), prevScissorBox.get(2), prevScissorBox.get(3));
            if (prevScissorEnabled) {
                GlStateManager._enableScissorTest();
            } else {
                GlStateManager._disableScissorTest();
            }
        }
    }

    public ModelPoseResult renderWorldModel(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            EntityAnimInput animInput,
            String instanceKey,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords,
            float hurtOverlay,
            float partialTick
    ) {
        if (!shouldRenderCurrentPass()) {
            return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
        }
        ModelPoseResult pose = evaluatePose(instanceKey, model, animInput);
        renderResolvedWorldModel(
                model, config, pose, null, poseStack, bufferSource, packedLight, overlayCoords, hurtOverlay, partialTick
        );
        return pose;
    }

    /**
     * Renders a model using a pre-evaluated {@link ModelPoseResult}, bypassing
     * {@link IAnimationService} and {@code ProceduralValveBipedAnimator}.
     */
    public void renderPreEvaluatedWorldModel(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords,
            float hurtOverlay,
            float partialTick
    ) {
        renderPreEvaluatedWorldModel(
                model, config, pose, null, poseStack, bufferSource, packedLight, overlayCoords, hurtOverlay, partialTick
        );
    }

    /**
     * Renders a model using a pre-evaluated {@link ModelPoseResult}, optionally stripping baked
     * first-person arm geometry according to {@code excludedArms}.
     */
    public void renderPreEvaluatedWorldModel(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            @Nullable FirstPersonWeaponArms.BakedArmMask excludedArms,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords,
            float hurtOverlay,
            float partialTick
    ) {
        if (model == null || config == null || pose == null || !shouldRenderCurrentPass()) {
            return;
        }
        renderResolvedWorldModel(
                model, config, pose, excludedArms, poseStack, bufferSource, packedLight, overlayCoords, hurtOverlay, partialTick
        );
    }

    /**
     * Renders a model using a pre-evaluated {@link ModelPoseResult} directly through Blaze3D's
     * {@link VertexConsumer} pipeline (ideal for item renderers, GUI icons, and Iris compatibility).
     */
    public void renderPreEvaluatedBlaze3D(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords
    ) {
        if (model == null || config == null || pose == null) {
            return;
        }
        renderWithBlaze3D(model, config, pose, null, poseStack, bufferSource, packedLight, overlayCoords);
    }

    /**
     * Renders only the mesh triangles skinned to {@code includedBones} using a pre-evaluated
     * {@link ModelPoseResult} (used for first-person {@code c_arms} bone-merging).
     */
    public void renderPreEvaluatedArmSubset(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            BitSet includedBones,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        if (model == null || config == null || pose == null
                || includedBones == null || includedBones.isEmpty()
                || !shouldRenderCurrentPass()) {
            return;
        }
        List<SourceMesh> activeMeshes = model.collectActiveMeshes(config.bodygroups());
        if (activeMeshes.isEmpty()) {
            return;
        }

        if (!shouldUseVanillaFallback()) {
            BitSet rightArmBones = SourceHandAttachmentResolver.collectArmBoneIndices(model, true);
            BitSet leftArmBones = SourceHandAttachmentResolver.collectArmBoneIndices(model, false);
            boolean drawRight = !rightArmBones.isEmpty() && includedBones.intersects(rightArmBones);
            boolean drawLeft = !leftArmBones.isEmpty() && includedBones.intersects(leftArmBones);

            if (drawRight || drawLeft) {
                if (bufferSource instanceof MultiBufferSource.BufferSource batchSource) {
                    batchSource.endBatch();
                }
                Matrix4f worldView = new Matrix4f(RenderSystem.getModelViewMatrix());
                Matrix4f modelView = new Matrix4f(worldView).mul(poseStack.last().pose());
                Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
                LightingColors lights = computeMinecraftLighting(packedLight, partialTick);
                Matrix3f viewRot = new Matrix3f(worldView);
                Vector3f keyDir = viewRot.transform(new Vector3f(0.42f, 0.84f, 0.35f).normalize()).normalize();
                Vector3f fillDir = viewRot.transform(new Vector3f(-0.55f, 0.25f, -0.45f).normalize()).normalize();

                renderArmSubsetsWithShader(
                        model,
                        config,
                        pose,
                        activeMeshes,
                        drawRight ? rightArmBones : null,
                        drawLeft ? leftArmBones : null,
                        modelView,
                        projection,
                        lights.blockColor,
                        lights.skyColor,
                        keyDir,
                        fillDir
                );
                return;
            }
        }

        renderArmWithBlaze3D(
                model,
                config,
                pose,
                activeMeshes,
                includedBones,
                poseStack,
                bufferSource,
                packedLight
        );
    }

    private void renderResolvedWorldModel(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            @Nullable FirstPersonWeaponArms.BakedArmMask excludedArms,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords,
            float hurtOverlay,
            float partialTick
    ) {
        if (!shouldUseVanillaFallback()) {
            Matrix4f worldView = new Matrix4f(RenderSystem.getModelViewMatrix());
            Matrix4f modelView = new Matrix4f(worldView).mul(poseStack.last().pose());
            Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());

            LightingColors lights = computeMinecraftLighting(packedLight, partialTick);
            Matrix3f viewRot = new Matrix3f(worldView);
            Vector3f keyDir = viewRot.transform(new Vector3f(0.42f, 0.84f, 0.35f).normalize()).normalize();
            Vector3f fillDir = viewRot.transform(new Vector3f(-0.55f, 0.25f, -0.45f).normalize()).normalize();

            float fogStart = RenderSystem.getShaderFogStart();
            float fogEnd = RenderSystem.getShaderFogEnd();
            float[] fogCol = RenderSystem.getShaderFogColor();
            float fogR = fogCol.length > 0 ? fogCol[0] : 0.0f;
            float fogG = fogCol.length > 1 ? fogCol[1] : 0.0f;
            float fogB = fogCol.length > 2 ? fogCol[2] : 0.0f;
            float fogA = fogCol.length > 3 ? fogCol[3] : 1.0f;
            boolean useFog = fogEnd > fogStart && fogEnd < 10000.0f;

            renderWithShader(
                    model,
                    config,
                    pose,
                    excludedArms,
                    modelView,
                    projection,
                    lights.blockColor,
                    lights.skyColor,
                    keyDir,
                    fillDir,
                    hurtOverlay,
                    useFog,
                    fogStart,
                    fogEnd,
                    fogR, fogG, fogB, fogA
            );
        } else {
            renderWithBlaze3D(
                    model,
                    config,
                    pose,
                    excludedArms,
                    poseStack,
                    bufferSource,
                    packedLight,
                    overlayCoords
            );
        }
    }

    public boolean canRenderFirstPersonArm(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            HumanoidArm arm
    ) {
        if (model == null || config == null || !config.isActive()) {
            return false;
        }
        BitSet armBones = SourceHandAttachmentResolver.collectArmBoneIndices(model, arm == HumanoidArm.RIGHT);
        if (armBones.isEmpty()) {
            return false;
        }
        List<SourceMesh> activeMeshes = model.collectActiveMeshes(config.bodygroups());
        return hasAnyArmTriangles(activeMeshes, armBones);
    }

    public boolean renderFirstPersonArm(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            HumanoidArm arm,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        return renderFirstPersonArmInternal(
                model, config, arm, false, false, poseStack, bufferSource, packedLight, partialTick);
    }

    public boolean renderFirstPersonHeldArm(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            HumanoidArm arm,
            boolean isBlockItem,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        return renderFirstPersonArmInternal(
                model, config, arm, true, isBlockItem, poseStack, bufferSource, packedLight, partialTick);
    }

    private boolean renderFirstPersonArmInternal(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            HumanoidArm arm,
            boolean holdingItem,
            boolean isBlockItem,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        boolean rightArm = (arm == HumanoidArm.RIGHT);
        BitSet armBones = SourceHandAttachmentResolver.collectArmBoneIndices(model, rightArm);
        if (armBones.isEmpty()) {
            return false;
        }

        List<SourceMesh> activeMeshes = model.collectActiveMeshes(config.bodygroups());
        if (!hasAnyArmTriangles(activeMeshes, armBones)) {
            return false;
        }

        ModelAppearanceConfig fpConfig = config.withPoseMode("A_POSE").withScale(1.0f);
        EntityAnimInput armInput = new EntityAnimInput(
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false,
                holdingItem && rightArm,
                holdingItem && !rightArm,
                new Vector3f(), 0.0f, fpConfig
        );
        String instanceKey = rightArm ? "__first_person_arm_r__" : "__first_person_arm_l__";
        ModelPoseResult pose = evaluatePose(instanceKey, model, armInput);

        SourceHandAttachmentResolver.ResolvedHandGrip grip =
                SourceHandAttachmentResolver.resolveHandGrip(model, pose, rightArm);
        if (grip == null) {
            return false;
        }

        Matrix4f armMatrix = SourceHandAttachmentResolver.computeFirstPersonArmMatrix(
                grip, rightArm, holdingItem, isBlockItem);

        poseStack.pushPose();
        poseStack.mulPose(armMatrix);

        if (!shouldUseVanillaFallback()) {
            if (bufferSource instanceof MultiBufferSource.BufferSource batchSource) {
                batchSource.endBatch();
            }
            Matrix4f worldView = new Matrix4f(RenderSystem.getModelViewMatrix());
            Matrix4f modelView = new Matrix4f(worldView).mul(poseStack.last().pose());
            Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
            LightingColors lights = computeMinecraftLighting(packedLight, partialTick);
            Matrix3f viewRot = new Matrix3f(worldView);
            Vector3f keyDir = viewRot.transform(new Vector3f(0.42f, 0.84f, 0.35f).normalize()).normalize();
            Vector3f fillDir = viewRot.transform(new Vector3f(-0.55f, 0.25f, -0.45f).normalize()).normalize();

            renderArmWithShader(
                    model, fpConfig, pose, activeMeshes, armBones, rightArm,
                    modelView, projection, lights.blockColor, lights.skyColor, keyDir, fillDir
            );
        } else {
            renderArmWithBlaze3D(
                    model, fpConfig, pose, activeMeshes, armBones,
                    poseStack, bufferSource, packedLight
            );
        }

        poseStack.popPose();
        return true;
    }

    private void renderWithShader(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            @Nullable FirstPersonWeaponArms.BakedArmMask excludedArms,
            Matrix4f modelView,
            Matrix4f projection,
            Vector3f blockLightColor,
            Vector3f skyLightColor,
            Vector3f lightDir0,
            Vector3f lightDir1,
            float hurtOverlay,
            boolean useFog,
            float fogStart,
            float fogEnd,
            float fogR, float fogG, float fogB, float fogA
    ) {
        if (!shaderProgram.ensureInitialized()) {
            return;
        }

        List<SourceMesh> activeMeshes = model.collectActiveMeshes(config.bodygroups());
        if (activeMeshes.isEmpty()) {
            return;
        }

        List<SourceMesh> opaqueMeshes = new ArrayList<>();
        List<SourceMesh> translucentMeshes = new ArrayList<>();
        partitionMeshes(model, config.skin(), activeMeshes, excludedArms, opaqueMeshes, translucentMeshes);

        Matrix3f normalMatrix = new Matrix3f(modelView).invert().transpose();
        Vector3f playerColor = unpackRgb(config.playerColorRgb());
        boolean mirrored = RenderPassPolicy.shouldFlipFrontFace(projection, modelView);

        try (GlStateGuard ignored = new GlStateGuard()) {
            shaderProgram.use();
            shaderProgram.uploadBoneMatrices(pose.skinningMatrices());
            shaderProgram.setTransformUniforms(modelView, projection, normalMatrix);
            shaderProgram.setLightingUniforms(blockLightColor, skyLightColor, lightDir0, lightDir1, hurtOverlay);
            shaderProgram.setFogUniforms(useFog, fogStart, fogEnd, fogR, fogG, fogB, fogA);

            // Pass 1: Opaque and alpha-tested meshes
            GlStateManager._disableBlend();
            GlStateManager._enableDepthTest();
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
            GlStateManager._depthMask(true);

            for (SourceMesh mesh : opaqueMeshes) {
                SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
                bindMaterialAndConfigureCull(mat, mesh.eyeballProjection(), playerColor, mirrored);
                BitSet exclBones = excludedArms != null ? excludedArms.excludedBonesFor(mesh) : null;
                if (exclBones != null && !exclBones.isEmpty()) {
                    meshCache.drawExcludingBones(mesh, pose.resolvedFlexWeights(), exclBones);
                } else {
                    meshCache.draw(mesh, pose.resolvedFlexWeights());
                }
            }

            // Pass 2: Translucent and additive meshes with depth-write disabled
            if (!translucentMeshes.isEmpty()) {
                GlStateManager._enableBlend();
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._depthMask(false);

                for (SourceMesh mesh : translucentMeshes) {
                    SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
                    if (mat != null && mat.additive()) {
                        GlStateManager._blendFuncSeparate(
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA
                        );
                    } else {
                        GlStateManager._blendFuncSeparate(
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA
                        );
                    }
                    bindMaterialAndConfigureCull(mat, mesh.eyeballProjection(), playerColor, mirrored);
                    BitSet exclBones = excludedArms != null ? excludedArms.excludedBonesFor(mesh) : null;
                    if (exclBones != null && !exclBones.isEmpty()) {
                        meshCache.drawExcludingBones(mesh, pose.resolvedFlexWeights(), exclBones);
                    } else {
                        meshCache.draw(mesh, pose.resolvedFlexWeights());
                    }
                }

                GlStateManager._depthMask(true);
            }
        }
    }

    private void renderArmWithShader(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            List<SourceMesh> activeMeshes,
            BitSet armBones,
            boolean rightArm,
            Matrix4f modelView,
            Matrix4f projection,
            Vector3f blockLightColor,
            Vector3f skyLightColor,
            Vector3f lightDir0,
            Vector3f lightDir1
    ) {
        renderArmSubsetsWithShader(
                model,
                config,
                pose,
                activeMeshes,
                rightArm ? armBones : null,
                rightArm ? null : armBones,
                modelView,
                projection,
                blockLightColor,
                skyLightColor,
                lightDir0,
                lightDir1
        );
    }

    private void renderArmSubsetsWithShader(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            List<SourceMesh> activeMeshes,
            @Nullable BitSet rightArmBones,
            @Nullable BitSet leftArmBones,
            Matrix4f modelView,
            Matrix4f projection,
            Vector3f blockLightColor,
            Vector3f skyLightColor,
            Vector3f lightDir0,
            Vector3f lightDir1
    ) {
        if (!shaderProgram.ensureInitialized()) {
            return;
        }
        Matrix3f normalMatrix = new Matrix3f(modelView).invert().transpose();
        Vector3f playerColor = unpackRgb(config.playerColorRgb());
        boolean mirrored = RenderPassPolicy.shouldFlipFrontFace(projection, modelView);

        try (GlStateGuard ignored = new GlStateGuard()) {
            shaderProgram.use();
            shaderProgram.uploadBoneMatrices(pose.skinningMatrices());
            shaderProgram.setTransformUniforms(modelView, projection, normalMatrix);
            shaderProgram.setLightingUniforms(blockLightColor, skyLightColor, lightDir0, lightDir1, 0.0f);
            shaderProgram.setFogUniforms(false, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f, 1.0f);

            GlStateManager._disableBlend();
            GlStateManager._enableDepthTest();
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
            GlStateManager._depthMask(true);

            List<SourceMesh> translucentMeshes = new ArrayList<>();
            for (SourceMesh mesh : activeMeshes) {
                SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
                if (mat != null && mat.isInvisible()) {
                    continue;
                }
                if (mat != null && (mat.translucent() || mat.additive())) {
                    translucentMeshes.add(mesh);
                    continue;
                }
                bindMaterialAndConfigureCull(mat, mesh.eyeballProjection(), playerColor, mirrored);
                if (rightArmBones != null) {
                    meshCache.drawArmSubset(mesh, pose.resolvedFlexWeights(), rightArmBones, true);
                }
                if (leftArmBones != null) {
                    meshCache.drawArmSubset(mesh, pose.resolvedFlexWeights(), leftArmBones, false);
                }
            }

            if (!translucentMeshes.isEmpty()) {
                GlStateManager._enableBlend();
                GlStateManager._depthMask(false);
                for (SourceMesh mesh : translucentMeshes) {
                    SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
                    if (mat != null && mat.additive()) {
                        GlStateManager._blendFuncSeparate(
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA
                        );
                    } else {
                        GlStateManager._blendFuncSeparate(
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA
                        );
                    }
                    bindMaterialAndConfigureCull(mat, mesh.eyeballProjection(), playerColor, mirrored);
                    if (rightArmBones != null) {
                        meshCache.drawArmSubset(mesh, pose.resolvedFlexWeights(), rightArmBones, true);
                    }
                    if (leftArmBones != null) {
                        meshCache.drawArmSubset(mesh, pose.resolvedFlexWeights(), leftArmBones, false);
                    }
                }
                GlStateManager._depthMask(true);
            }
        }
    }

    private static int resolveEyeMode(@Nullable SourceMaterial mat) {
        if (mat == null || !mat.isEyeShader() || mat.irisTexture() == null) {
            return 0;
        }
        if (mat.isEyeRefractShader() || mat.baseTexture() == null) {
            return 2;
        }
        return 1;
    }

    private void bindMaterialAndConfigureCull(
            @Nullable SourceMaterial mat,
            @Nullable SourceEyeballProjection eyeProjection,
            Vector3f playerColor,
            boolean mirrored
    ) {
        int frontFace = mirrored ? GL11.GL_CW : GL11.GL_CCW;
        if (mat == null) {
            bindTextureUnit(0, textureManager.getMissingCheckerGlId());
            bindTextureUnit(1, textureManager.getFlatNormalGlId());
            bindTextureUnit(2, textureManager.getBlackMaskGlId());
            bindTextureUnit(3, textureManager.getWhiteGlId());
            bindTextureUnit(4, textureManager.getBlackMaskGlId());
            bindTextureUnit(SourceShaderProgram.IRIS_TEXTURE_UNIT, textureManager.getWhiteGlId());

            GlStateManager._enableCull();
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glFrontFace(frontFace);

            Vector3f ones = new Vector3f(1.0f, 1.0f, 1.0f);
            shaderProgram.setMaterialUniforms(
                    false, false, false, false, false,
                    true, false, 0.5f, false, false, false,
                    5.0f, 1.0f, new Vector3f(0.0f, 0.5f, 1.0f), false, ones, false,
                    false, 4.0f, 1.0f, false,
                    ones, ones, ones, 1.0f
            );
            shaderProgram.setEyeUniforms(0, null);
            return;
        }

        if (mat.nocull()) {
            GlStateManager._disableCull();
        } else {
            GlStateManager._enableCull();
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glFrontFace(frontFace);
        }

        int eyeMode = resolveEyeMode(mat);
        boolean hasBump = mat.bumpMap() != null;
        boolean hasPhongExpTex = mat.phongExponentTexture() != null;
        boolean hasLightwarp = mat.lightwarpTexture() != null;
        boolean hasSelfIllumMask = mat.selfIllumMask() != null;

        bindTextureUnit(0, textureManager.getOrUploadBaseTexture(mat.baseTexture()));
        bindTextureUnit(1, textureManager.getOrUploadNormalTexture(mat.bumpMap()));
        bindTextureUnit(2, textureManager.getOrUploadMaskTexture(mat.phongExponentTexture()));
        bindTextureUnit(3, textureManager.getOrUploadLightwarpTexture(mat.lightwarpTexture()));
        bindTextureUnit(4, textureManager.getOrUploadMaskTexture(mat.selfIllumMask()));
        bindTextureUnit(
                SourceShaderProgram.IRIS_TEXTURE_UNIT,
                eyeMode != 0 ? textureManager.getOrUploadIrisTexture(mat.irisTexture()) : textureManager.getWhiteGlId()
        );

        Vector3f effectiveColor2 = mat.hasPlayerColorProxy() ? new Vector3f(1.0f, 1.0f, 1.0f) : mat.color2();
        Vector3f effectivePlayerColor = mat.hasPlayerColorProxy() ? playerColor : new Vector3f(1.0f, 1.0f, 1.0f);

        shaderProgram.setMaterialUniforms(
                hasBump,
                mat.phong(),
                hasPhongExpTex,
                hasLightwarp,
                hasSelfIllumMask,
                mat.halfLambert(),
                mat.alphaTest(),
                mat.alphaTestRef(),
                mat.selfIllum(),
                mat.blendTintByBaseAlpha(),
                mat.isUnlit(),
                mat.phongExponent(),
                mat.phongBoost(),
                mat.phongFresnelRanges(),
                mat.phongAlbedoTint(),
                mat.phongTint(),
                mat.baseMapAlphaPhongMask(),
                mat.rimLight(),
                mat.rimExponent(),
                mat.rimBoost(),
                mat.rimMask(),
                effectiveColor2,
                effectivePlayerColor,
                mat.selfIllumTint(),
                mat.alpha()
        );
        shaderProgram.setEyeUniforms(eyeMode, eyeMode != 0 ? eyeProjection : null);
    }

    private static void bindTextureUnit(int unit, int glTextureId) {
        int target = GL13.GL_TEXTURE0 + unit;
        GlStateManager._activeTexture(target);
        GL13.glActiveTexture(target);
        GlStateManager._bindTexture(glTextureId);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, glTextureId);
    }

    private void renderWithBlaze3D(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            @Nullable FirstPersonWeaponArms.BakedArmMask excludedArms,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords
    ) {
        List<SourceMesh> activeMeshes = model.collectActiveMeshes(config.bodygroups());
        if (activeMeshes.isEmpty()) {
            return;
        }
        List<SourceMesh> opaqueMeshes = new ArrayList<>();
        List<SourceMesh> translucentMeshes = new ArrayList<>();
        partitionMeshes(model, config.skin(), activeMeshes, excludedArms, opaqueMeshes, translucentMeshes);

        for (SourceMesh mesh : opaqueMeshes) {
            emitBlaze3DMeshFiltered(model, config, pose, mesh, excludedArms, poseStack, bufferSource, packedLight, overlayCoords);
        }
        for (SourceMesh mesh : translucentMeshes) {
            emitBlaze3DMeshFiltered(model, config, pose, mesh, excludedArms, poseStack, bufferSource, packedLight, overlayCoords);
        }
    }

    private void emitBlaze3DMeshFiltered(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            SourceMesh mesh,
            @Nullable FirstPersonWeaponArms.BakedArmMask excludedArms,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords
    ) {
        BitSet exclBones = excludedArms != null ? excludedArms.excludedBonesFor(mesh) : null;
        if (exclBones != null && !exclBones.isEmpty()) {
            int[] filtered = GpuMeshCache.buildBoneExcludedIndices(mesh, exclBones);
            if (filtered.length > 0) {
                emitBlaze3DMesh(model, config, pose, mesh, filtered, poseStack, bufferSource, packedLight, overlayCoords);
            }
            return;
        }
        emitBlaze3DMesh(model, config, pose, mesh, null, poseStack, bufferSource, packedLight, overlayCoords);
    }

    private void renderArmWithBlaze3D(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            List<SourceMesh> activeMeshes,
            BitSet armBones,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight
    ) {
        for (SourceMesh mesh : activeMeshes) {
            SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
            if (mat != null && (mat.isInvisible() || mat.translucent() || mat.additive())) {
                continue;
            }
            int[] filteredIndices = GpuMeshCache.buildArmFilteredIndices(mesh, armBones);
            if (filteredIndices.length > 0) {
                emitBlaze3DMesh(
                        model, config, pose, mesh, filteredIndices,
                        poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY
                );
            }
        }
    }

    private void withCleanGui3DTransform(Matrix4f projection, Consumer<MultiBufferSource.BufferSource> drawAction) {
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.identity();
        RenderSystem.applyModelViewMatrix();
        Lighting.setupForEntityInInventory();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        try {
            MultiBufferSource.BufferSource previewBuf = MultiBufferSource.immediate(ensureGuiPreviewBufferBuilder());
            drawAction.accept(previewBuf);
            previewBuf.endBatch();
        } finally {
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
            Lighting.setupFor3DItems();
        }
    }

    private void renderGuiFallbackBlaze3D(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            Matrix4f projection,
            Matrix4f modelView
    ) {
        withCleanGui3DTransform(projection, previewBuf -> {
            PoseStack guiPose = new PoseStack();
            guiPose.last().pose().set(modelView);
            guiPose.last().normal().set(new Matrix3f(modelView).invert().transpose());

            renderWithBlaze3D(
                    model,
                    config,
                    pose,
                    null,
                    guiPose,
                    previewBuf,
                    LightTexture.FULL_BRIGHT,
                    OverlayTexture.NO_OVERLAY
            );
        });
    }

    private void emitBlaze3DMesh(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose,
            SourceMesh mesh,
            int @Nullable [] overrideIndices,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int overlayCoords
    ) {
        int vertCount = mesh.vertexCount();
        int[] indices = overrideIndices != null ? overrideIndices : mesh.indices();
        if (vertCount == 0 || indices.length == 0) {
            return;
        }

        SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
        if (mat != null && mat.isInvisible()) {
            return;
        }
        int eyeMode = resolveEyeMode(mat);
        boolean forceOpaqueAlpha = Blaze3DMeshUtil.shouldForceOpaqueAlpha(mat);
        ResourceLocation texLoc = (eyeMode != 0)
                ? textureManager.getOrUploadMinecraftEyeTexture(mat)
                : textureManager.getOrUploadMinecraftBaseTexture(
                        mat != null ? mat.baseTexture() : null,
                        forceOpaqueAlpha
                );
        SourceEyeballProjection eyeProj = (eyeMode != 0) ? mesh.eyeballProjection() : null;

        boolean translucent = mat != null && (mat.translucent() || mat.additive());
        boolean fullBright = mat != null && (mat.selfIllum() || mat.isUnlit());
        RenderType renderType;
        if (translucent) {
            renderType = RenderType.entityTranslucent(texLoc);
        } else if (mat != null && mat.alphaTest()) {
            renderType = mat.nocull() ? RenderType.entityCutoutNoCull(texLoc) : RenderType.entityCutout(texLoc);
        } else {
            renderType = (mat != null && mat.nocull()) ? RenderType.entityCutoutNoCull(texLoc) : RenderType.entitySolid(texLoc);
        }
        int effectiveLight = fullBright ? LightTexture.FULL_BRIGHT : packedLight;

        int posLen = vertCount * 3;
        ensureCpuScratchCapacity(posLen);

        FlexEvaluator.applyFlexMorphs(mesh, pose.resolvedFlexWeights(), cpuMorphedPos, cpuMorphedNorm);
        skinVerticesCpu(
                vertCount,
                cpuMorphedPos,
                cpuMorphedNorm,
                mesh.boneIds(),
                mesh.boneWeights(),
                pose.skinningMatrices(),
                cpuSkinnedPos,
                cpuSkinnedNorm
        );

        int r = 255;
        int g = 255;
        int b = 255;
        int a = mat != null ? Math.max(0, Math.min(255, Math.round(mat.alpha() * 255.0f))) : 255;
        if (mat != null) {
            Vector3f tint = mat.hasPlayerColorProxy()
                    ? unpackRgb(config.playerColorRgb())
                    : mat.color2();
            r = Math.max(0, Math.min(255, Math.round(tint.x * 255.0f)));
            g = Math.max(0, Math.min(255, Math.round(tint.y * 255.0f)));
            b = Math.max(0, Math.min(255, Math.round(tint.z * 255.0f)));
        }

        VertexConsumer consumer = bufferSource.getBuffer(renderType);
        PoseStack.Pose stackPose = poseStack.last();
        Matrix4f poseMat = stackPose.pose();
        Matrix4f fullModelView = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(poseMat);
        boolean mirrored = RenderPassPolicy.shouldFlipFrontFace(RenderSystem.getProjectionMatrix(), fullModelView);
        float[] uvs = mesh.uvs();
        Vector3f tmpNormal = new Vector3f();

        // Blaze3D entity RenderTypes use VertexFormat.Mode.QUADS: emit each triangle as a degenerate quad (i0, i1, i2, i2)
        for (int t = 0; t + 2 < indices.length; t += 3) {
            int i0 = indices[t];
            int i1 = indices[t + 1];
            int i2 = indices[t + 2];
            if (i0 < 0 || i0 >= vertCount
                    || i1 < 0 || i1 >= vertCount
                    || i2 < 0 || i2 >= vertCount) {
                continue;
            }
            if (eyeProj != null) {
                int p0 = i0 * 3;
                int p1 = i1 * 3;
                int p2 = i2 * 3;
                boolean backTri = eyeProj.projectForward(cpuMorphedPos[p0], cpuMorphedPos[p0 + 1], cpuMorphedPos[p0 + 2]) < 0.0f
                        && eyeProj.projectForward(cpuMorphedPos[p1], cpuMorphedPos[p1 + 1], cpuMorphedPos[p1 + 2]) < 0.0f
                        && eyeProj.projectForward(cpuMorphedPos[p2], cpuMorphedPos[p2 + 1], cpuMorphedPos[p2 + 2]) < 0.0f;
                float u0 = backTri ? 0.0f : eyeProj.projectU(cpuMorphedPos[p0], cpuMorphedPos[p0 + 1], cpuMorphedPos[p0 + 2]);
                float v0 = backTri ? 0.0f : eyeProj.projectV(cpuMorphedPos[p0], cpuMorphedPos[p0 + 1], cpuMorphedPos[p0 + 2]);
                float u1 = backTri ? 0.0f : eyeProj.projectU(cpuMorphedPos[p1], cpuMorphedPos[p1 + 1], cpuMorphedPos[p1 + 2]);
                float v1 = backTri ? 0.0f : eyeProj.projectV(cpuMorphedPos[p1], cpuMorphedPos[p1 + 1], cpuMorphedPos[p1 + 2]);
                float u2 = backTri ? 0.0f : eyeProj.projectU(cpuMorphedPos[p2], cpuMorphedPos[p2 + 1], cpuMorphedPos[p2 + 2]);
                float v2 = backTri ? 0.0f : eyeProj.projectV(cpuMorphedPos[p2], cpuMorphedPos[p2 + 1], cpuMorphedPos[p2 + 2]);
                if (mirrored) {
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i0, u0, v0, r, g, b, a, overlayCoords, effectiveLight);
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i2, u2, v2, r, g, b, a, overlayCoords, effectiveLight);
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i1, u1, v1, r, g, b, a, overlayCoords, effectiveLight);
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i1, u1, v1, r, g, b, a, overlayCoords, effectiveLight);
                } else {
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i0, u0, v0, r, g, b, a, overlayCoords, effectiveLight);
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i1, u1, v1, r, g, b, a, overlayCoords, effectiveLight);
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i2, u2, v2, r, g, b, a, overlayCoords, effectiveLight);
                    emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, i2, u2, v2, r, g, b, a, overlayCoords, effectiveLight);
                }
                continue;
            }
            if (mirrored) {
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i0, r, g, b, a, overlayCoords, effectiveLight);
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i2, r, g, b, a, overlayCoords, effectiveLight);
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i1, r, g, b, a, overlayCoords, effectiveLight);
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i1, r, g, b, a, overlayCoords, effectiveLight);
            } else {
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i0, r, g, b, a, overlayCoords, effectiveLight);
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i1, r, g, b, a, overlayCoords, effectiveLight);
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i2, r, g, b, a, overlayCoords, effectiveLight);
                emitBlaze3DVertex(consumer, stackPose, poseMat, uvs, tmpNormal, i2, r, g, b, a, overlayCoords, effectiveLight);
            }
        }
    }

    private void emitBlaze3DVertex(
            VertexConsumer consumer,
            PoseStack.Pose stackPose,
            Matrix4f poseMat,
            float[] uvs,
            Vector3f tmpNormal,
            int idx,
            int r,
            int g,
            int b,
            int a,
            int overlayCoords,
            int effectiveLight
    ) {
        int uvBase = idx * 2;
        float u = (uvBase + 1 < uvs.length && Float.isFinite(uvs[uvBase])) ? uvs[uvBase] : 0.0f;
        float v = (uvBase + 1 < uvs.length && Float.isFinite(uvs[uvBase + 1])) ? uvs[uvBase + 1] : 0.0f;
        emitBlaze3DVertexUv(consumer, stackPose, poseMat, tmpNormal, idx, u, v, r, g, b, a, overlayCoords, effectiveLight);
    }

    private void emitBlaze3DVertexUv(
            VertexConsumer consumer,
            PoseStack.Pose stackPose,
            Matrix4f poseMat,
            Vector3f tmpNormal,
            int idx,
            float u,
            float v,
            int r,
            int g,
            int b,
            int a,
            int overlayCoords,
            int effectiveLight
    ) {
        int pBase = idx * 3;
        float px = cpuSkinnedPos[pBase];
        float py = cpuSkinnedPos[pBase + 1];
        float pz = cpuSkinnedPos[pBase + 2];
        if (!Float.isFinite(px)) px = 0.0f;
        if (!Float.isFinite(py)) py = 0.0f;
        if (!Float.isFinite(pz)) pz = 0.0f;
        if (!Float.isFinite(u)) u = 0.0f;
        if (!Float.isFinite(v)) v = 0.0f;

        float nx = cpuSkinnedNorm[pBase];
        float ny = cpuSkinnedNorm[pBase + 1];
        float nz = cpuSkinnedNorm[pBase + 2];
        if (!Float.isFinite(nx) || !Float.isFinite(ny) || !Float.isFinite(nz)) {
            nx = 0.0f;
            ny = 1.0f;
            nz = 0.0f;
        }
        stackPose.transformNormal(nx, ny, nz, tmpNormal);
        float lenSq = tmpNormal.lengthSquared();
        if (Float.isFinite(lenSq) && lenSq > 1.0e-8f) {
            tmpNormal.mul((float) (1.0 / Math.sqrt(lenSq)));
        } else {
            tmpNormal.set(0.0f, 1.0f, 0.0f);
        }

        consumer.addVertex(poseMat, px, py, pz)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(overlayCoords)
                .setLight(effectiveLight)
                .setNormal(tmpNormal.x, tmpNormal.y, tmpNormal.z);
    }

    private void renderGuiErrorModel(Matrix4f projection, Matrix4f modelView) {
        withCleanGui3DTransform(projection, previewBuf -> {
            PoseStack guiPose = new PoseStack();
            guiPose.last().pose().set(modelView);
            guiPose.last().normal().set(new Matrix3f(modelView).invert().transpose());

            ErrorModelRenderer.render(
                    guiPose,
                    previewBuf,
                    textureManager.getWhiteMcLocation(),
                    LightTexture.FULL_BRIGHT,
                    1.0f
            );
        });
    }

    private void ensureCpuScratchCapacity(int floatCount) {
        if (cpuMorphedPos.length < floatCount) {
            cpuMorphedPos = new float[floatCount];
            cpuMorphedNorm = new float[floatCount];
            cpuSkinnedPos = new float[floatCount];
            cpuSkinnedNorm = new float[floatCount];
        }
    }

    private static void skinVerticesCpu(
            int vertCount,
            float[] inPos,
            float[] inNorm,
            int[] boneIds,
            float[] boneWeights,
            Matrix4f[] skinningMatrices,
            float[] outPos,
            float[] outNorm
    ) {
        int boneCount = skinningMatrices.length;
        for (int v = 0; v < vertCount; v++) {
            int p3 = v * 3;
            int b4 = v * 4;
            float px = inPos[p3];
            float py = inPos[p3 + 1];
            float pz = inPos[p3 + 2];
            float nx = inNorm[p3];
            float ny = inNorm[p3 + 1];
            float nz = inNorm[p3 + 2];

            float totalW = 0.0f;
            if (boneCount > 0 && b4 + 3 < boneIds.length && b4 + 3 < boneWeights.length) {
                for (int k = 0; k < 4; k++) {
                    float w = Math.max(0.0f, boneWeights[b4 + k]);
                    int id = boneIds[b4 + k];
                    if (w > 0.0f && id >= 0 && id < boneCount && skinningMatrices[id] != null) {
                        totalW += w;
                    }
                }
            }

            if (totalW <= 1e-5f) {
                outPos[p3] = px;
                outPos[p3 + 1] = py;
                outPos[p3 + 2] = pz;
                outNorm[p3] = nx;
                outNorm[p3 + 1] = ny;
                outNorm[p3 + 2] = nz;
                continue;
            }

            float invW = 1.0f / totalW;
            float sx = 0.0f, sy = 0.0f, sz = 0.0f;
            float snx = 0.0f, sny = 0.0f, snz = 0.0f;

            for (int k = 0; k < 4; k++) {
                float w = Math.max(0.0f, boneWeights[b4 + k]);
                int id = boneIds[b4 + k];
                if (w <= 0.0f || id < 0 || id >= boneCount) {
                    continue;
                }
                Matrix4f m = skinningMatrices[id];
                if (m == null) {
                    continue;
                }
                float nw = w * invW;
                sx += (m.m00() * px + m.m10() * py + m.m20() * pz + m.m30()) * nw;
                sy += (m.m01() * px + m.m11() * py + m.m21() * pz + m.m31()) * nw;
                sz += (m.m02() * px + m.m12() * py + m.m22() * pz + m.m32()) * nw;

                snx += (m.m00() * nx + m.m10() * ny + m.m20() * nz) * nw;
                sny += (m.m01() * nx + m.m11() * ny + m.m21() * nz) * nw;
                snz += (m.m02() * nx + m.m12() * ny + m.m22() * nz) * nw;
            }

            outPos[p3] = sx;
            outPos[p3 + 1] = sy;
            outPos[p3 + 2] = sz;

            float nLenSq = snx * snx + sny * sny + snz * snz;
            if (nLenSq > 1e-8f) {
                float invLen = (float) (1.0 / Math.sqrt(nLenSq));
                outNorm[p3] = snx * invLen;
                outNorm[p3 + 1] = sny * invLen;
                outNorm[p3 + 2] = snz * invLen;
            } else {
                outNorm[p3] = 0.0f;
                outNorm[p3 + 1] = 1.0f;
                outNorm[p3 + 2] = 0.0f;
            }
        }
    }

    public static ModelPoseResult evaluatePose(String instanceKey, LoadedSourceModel model, EntityAnimInput input) {
        IAnimationService animService = AnimationServiceRegistry.get();
        if (animService != null) {
            return animService.evaluate(instanceKey, model, input);
        }
        return new ModelPoseResult(new Matrix4f[0], new Matrix4f[0], Map.of());
    }

    private static void partitionMeshes(
            LoadedSourceModel model,
            int skin,
            List<SourceMesh> activeMeshes,
            @Nullable FirstPersonWeaponArms.BakedArmMask excludedArms,
            List<SourceMesh> opaqueOut,
            List<SourceMesh> translucentOut
    ) {
        for (SourceMesh mesh : activeMeshes) {
            if (excludedArms != null && excludedArms.isMeshFullyExcluded(mesh)) {
                continue;
            }
            SourceMaterial mat = resolveMaterial(model, skin, mesh);
            if (mat != null && mat.isInvisible()) {
                continue;
            }
            if (mat != null && (mat.translucent() || mat.additive())) {
                translucentOut.add(mesh);
            } else {
                opaqueOut.add(mesh);
            }
        }
    }

    private float @Nullable [] resolveVisiblePreviewBoundsIfMixed(
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            ModelPoseResult pose
    ) {
        List<SourceMesh> activeMeshes = model.collectActiveMeshes(config.bodygroups());
        if (activeMeshes.isEmpty()) {
            return null;
        }
        boolean hasInvisible = false;
        boolean hasVisible = false;
        for (SourceMesh mesh : activeMeshes) {
            SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
            if (mat != null && mat.isInvisible()) {
                hasInvisible = true;
            } else {
                hasVisible = true;
            }
        }
        if (!hasInvisible || !hasVisible) {
            return null;
        }

        String cacheKey = model.modelId() + "|" + config.skin() + "|" + config.bodygroups();
        float[] cached = visiblePreviewBoundsCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        float safeScale = Math.max(0.001f, config.scale());
        float invScale = 1.0f / safeScale;
        Matrix4f[] skinMatrices = pose.skinningMatrices();
        int boneCount = skinMatrices.length;

        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        boolean anyVertex = false;

        for (SourceMesh mesh : activeMeshes) {
            SourceMaterial mat = resolveMaterial(model, config.skin(), mesh);
            if (mat != null && mat.isInvisible()) {
                continue;
            }
            int vertCount = mesh.vertexCount();
            float[] pos = mesh.positions();
            int[] boneIds = mesh.boneIds();
            float[] weights = mesh.boneWeights();
            for (int v = 0; v < vertCount; v++) {
                int p3 = v * 3;
                if (p3 + 2 >= pos.length) {
                    break;
                }
                float px = pos[p3];
                float py = pos[p3 + 1];
                float pz = pos[p3 + 2];

                float sx = 0.0f;
                float sy = 0.0f;
                float sz = 0.0f;
                float totalW = 0.0f;
                int b4 = v * 4;
                if (boneCount > 0 && b4 + 3 < boneIds.length && b4 + 3 < weights.length) {
                    for (int k = 0; k < 4; k++) {
                        float w = Math.max(0.0f, weights[b4 + k]);
                        int id = boneIds[b4 + k];
                        if (w > 0.0f && id >= 0 && id < boneCount && skinMatrices[id] != null) {
                            totalW += w;
                        }
                    }
                    if (totalW > 1e-5f) {
                        float invW = 1.0f / totalW;
                        for (int k = 0; k < 4; k++) {
                            float w = Math.max(0.0f, weights[b4 + k]);
                            int id = boneIds[b4 + k];
                            if (w <= 0.0f || id < 0 || id >= boneCount) {
                                continue;
                            }
                            Matrix4f m = skinMatrices[id];
                            if (m == null) {
                                continue;
                            }
                            float nw = w * invW;
                            sx += (m.m00() * px + m.m10() * py + m.m20() * pz + m.m30()) * nw;
                            sy += (m.m01() * px + m.m11() * py + m.m21() * pz + m.m31()) * nw;
                            sz += (m.m02() * px + m.m12() * py + m.m22() * pz + m.m32()) * nw;
                        }
                    }
                }
                if (totalW <= 1e-5f) {
                    sx = px;
                    sy = py;
                    sz = pz;
                } else {
                    sx *= invScale;
                    sy *= invScale;
                    sz *= invScale;
                }
                if (!Float.isFinite(sx) || !Float.isFinite(sy) || !Float.isFinite(sz)) {
                    continue;
                }
                minX = Math.min(minX, sx);
                minY = Math.min(minY, sy);
                minZ = Math.min(minZ, sz);
                maxX = Math.max(maxX, sx);
                maxY = Math.max(maxY, sy);
                maxZ = Math.max(maxZ, sz);
                anyVertex = true;
            }
        }
        if (!anyVertex) {
            return null;
        }
        float cx = (minX + maxX) * 0.5f;
        float cy = (minY + maxY) * 0.5f;
        float cz = (minZ + maxZ) * 0.5f;
        float span = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        float[] result = new float[]{cx, cy, cz, span};
        visiblePreviewBoundsCache.put(cacheKey, result);
        return result;
    }

    private static @Nullable SourceMaterial resolveMaterial(LoadedSourceModel model, int skin, SourceMesh mesh) {
        int matIdx = model.resolveMaterialIndex(skin, mesh.materialIndex());
        if (matIdx < 0 || matIdx >= model.materials().size()) {
            return null;
        }
        return model.materials().get(matIdx);
    }

    private static boolean hasAnyArmTriangles(List<SourceMesh> meshes, BitSet armBones) {
        for (SourceMesh mesh : meshes) {
            if (GpuMeshCache.buildArmFilteredIndices(mesh, armBones).length > 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isForceVanillaShaderFallbackEnabled() {
        try {
            return ModClientConfig.forceVanillaShaderFallback.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return false;
        }
    }

    private boolean shouldUseGuiVanillaFallback() {
        return RenderPassPolicy.shouldUseGuiVanillaFallback(
                isForceVanillaShaderFallbackEnabled(),
                shaderProgram.ensureInitialized()
        );
    }

    private boolean shouldUseVanillaFallback() {
        return RenderPassPolicy.shouldUseWorldVanillaFallback(
                IrisCompat.isShaderPackInUse(),
                isForceVanillaShaderFallbackEnabled(),
                shaderProgram.ensureInitialized()
        );
    }

    public static boolean isModelShadowsEnabled() {
        try {
            return ModClientConfig.renderModelShadows.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return true;
        }
    }

    public static boolean shouldRenderCurrentPass() {
        return RenderPassPolicy.shouldRenderCurrentPass(
                isModelShadowsEnabled(),
                IrisCompat.isRenderingShadowPass()
        );
    }

    public static boolean isMissingModelError3DEnabled() {
        try {
            return ModClientConfig.missingModelFallback.get() == ModClientConfig.MissingModelFallback.ERROR_3D;
        } catch (IllegalStateException ignored) {
            return true;
        }
    }

    private static Vector3f unpackRgb(int rgb) {
        return new Vector3f(
                ((rgb >> 16) & 0xFF) / 255.0f,
                ((rgb >> 8) & 0xFF) / 255.0f,
                (rgb & 0xFF) / 255.0f
        );
    }

    private static LightingColors computeMinecraftLighting(int packedLight, float partialTick) {
        int blockLevel = LightTexture.block(packedLight);
        int skyLevel = LightTexture.sky(packedLight);

        float blockNorm = blockLevel / 15.0f;
        float blockFactor = blockNorm / (4.0f - 3.0f * blockNorm);
        blockFactor = Math.max(0.05f, blockFactor);

        float skyNorm = skyLevel / 15.0f;
        float skyFactor = skyNorm / (4.0f - 3.0f * skyNorm);
        Minecraft mc = Minecraft.getInstance();
        float skyDarken = mc.level != null ? mc.level.getSkyDarken(partialTick) : 1.0f;
        skyFactor = Math.max(0.06f, skyFactor * skyDarken);

        Vector3f blockColor = new Vector3f(1.0f, 0.90f, 0.78f).mul(blockFactor);
        Vector3f skyColor = new Vector3f(0.90f, 0.95f, 1.0f).mul(skyFactor);
        return new LightingColors(blockColor, skyColor);
    }

    private record LightingColors(Vector3f blockColor, Vector3f skyColor) {
    }
}
