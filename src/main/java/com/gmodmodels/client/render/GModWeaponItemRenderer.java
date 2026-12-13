package com.gmodmodels.client.render;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.animation.WeaponAnimPlaybackState;
import com.gmodmodels.animation.WeaponArmRetargeter;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.weapon.ClientWeaponAnimController;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.registry.ModItems;
import com.gmodmodels.common.weapon.TfaSwepData;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Custom {@link BlockEntityWithoutLevelRenderer} rendering configured {@link GModWeaponItem}
 * stacks via Blaze3D in third-person on vanilla players, dropped {@code ItemEntity} entities,
 * item frames, and GUI/hotbar slots, with a clean 2D icon fallback when unconfigured or missing.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class GModWeaponItemRenderer extends BlockEntityWithoutLevelRenderer {
    private static final ResourceLocation FALLBACK_ICON_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "textures/item/gmod_weapon.png");

    private static final Map<LoadedSourceModel, ModelBounds> BOUNDS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    public GModWeaponItemRenderer(
            BlockEntityRenderDispatcher blockEntityRenderDispatcher,
            EntityModelSet entityModelSet
    ) {
        super(blockEntityRenderDispatcher, entityModelSet);
    }

    @SubscribeEvent
    public static void onRegisterClientExtensions(RegisterClientExtensionsEvent event) {
        event.registerItem(new IClientItemExtensions() {
            private @Nullable GModWeaponItemRenderer renderer;

            @Override
            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (renderer == null) {
                    Minecraft mc = Minecraft.getInstance();
                    renderer = new GModWeaponItemRenderer(
                            mc.getBlockEntityRenderDispatcher(),
                            mc.getEntityModels()
                    );
                }
                return renderer;
            }

            @Override
            public @Nullable HumanoidModel.ArmPose getArmPose(
                    LivingEntity entity,
                    InteractionHand hand,
                    ItemStack itemStack
            ) {
                return GModVanillaArmPose.getArmPose(entity, hand, itemStack);
            }
        }, ModItems.GMOD_WEAPON.get());
    }

    @Override
    public void renderByItem(
            ItemStack stack,
            ItemDisplayContext displayContext,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay
    ) {
        if (stack == null || stack.isEmpty() || poseStack == null || bufferSource == null) {
            return;
        }

        GModWeaponConfig config = GModWeaponItem.getConfig(stack);
        if (!config.isConfigured()) {
            renderFallbackIconQuad(poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            renderFallbackIconQuad(poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        if (displayContext == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                || displayContext == ItemDisplayContext.THIRD_PERSON_LEFT_HAND) {
            Player activePlayer = GModVanillaArmPose.getActiveVanillaPlayer();
            if (activePlayer != null) {
                boolean rightHand = (displayContext == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND);
                InteractionHand hand = (rightHand == (activePlayer.getMainArm() == HumanoidArm.RIGHT))
                        ? InteractionHand.MAIN_HAND
                        : InteractionHand.OFF_HAND;
                ClientWeaponAnimController.WeaponFramePose framePose =
                        ClientWeaponAnimController.getInstance().getCachedSourcePose(
                                activePlayer,
                                hand,
                                config.modelId()
                        );
                if (framePose != null && framePose.model() != null && framePose.sourcePose() != null) {
                    ModelPoseResult handLocalPose = WeaponArmRetargeter.buildVanillaHandLocalWeaponPose(
                            framePose.model(),
                            framePose.sourcePose(),
                            rightHand,
                            config.worldmodelScale()
                    );
                    if (handLocalPose != null) {
                        WeaponLuaHints tfaHints = manager.getWeaponLuaHints(config.modelId(), config.worldModelId());
                        TfaSwepData tfa = tfaHints != null ? tfaHints.tfa() : TfaSwepData.EMPTY;
                        handLocalPose = WeaponAnimPlaybackState.applyBoneModScales(framePose.model(), handLocalPose, tfa);

                        ModelAppearanceConfig animatedAppearance = GModWeaponRenderer.buildWeaponAppearance(
                                framePose.model().modelId(),
                                config
                        );
                        List<TfaSwepData.AttachedElement> vElems = tfa.renderableVElements();
                        poseStack.pushPose();
                        try {
                            poseStack.translate(0.5f, 0.5f, 0.5f);
                            if (!rightHand) {
                                poseStack.scale(-1.0f, 1.0f, 1.0f);
                            }
                            if (tfa.showViewModel()) {
                                GModRenderEvents.getRenderer().renderPreEvaluatedBlaze3D(
                                        framePose.model(),
                                        animatedAppearance,
                                        handLocalPose,
                                        poseStack,
                                        bufferSource,
                                        packedLight,
                                        packedOverlay
                                );
                            }
                            if (!vElems.isEmpty()) {
                                GModWeaponRenderer.renderTfaAttachedElements(
                                        GModRenderEvents.getRenderer(),
                                        manager,
                                        framePose.model(),
                                        handLocalPose.worldBoneMatrices(),
                                        vElems,
                                        animatedAppearance,
                                        true,
                                        poseStack,
                                        bufferSource,
                                        packedLight,
                                        packedOverlay,
                                        0.0f
                                );
                            }
                        } finally {
                            poseStack.popPose();
                        }
                        return;
                    }
                }
            }
        }

        String worldId = config.effectiveWorldModelId();
        LoadedSourceModel model = manager.getOrLoad(worldId);
        if (model == null && !worldId.equals(config.modelId())) {
            model = manager.getOrLoad(config.modelId());
        }
        if (model == null) {
            renderFallbackIconQuad(poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        ModelPoseResult pose = WeaponAnimPlaybackState.evaluateWorldBindPose(model, 1.0f);
        ModelBounds bounds = getOrComputeBounds(model, pose);
        ModelAppearanceConfig appearance = GModWeaponRenderer.buildWeaponAppearance(model.modelId(), config);

        poseStack.pushPose();
        try {
            applyDisplayContextTransform(poseStack, displayContext, bounds, config);
            GModRenderEvents.getRenderer().renderPreEvaluatedBlaze3D(
                    model,
                    appearance,
                    pose,
                    poseStack,
                    bufferSource,
                    packedLight,
                    packedOverlay
            );
        } finally {
            poseStack.popPose();
        }
    }

    private static void applyDisplayContextTransform(
            PoseStack poseStack,
            ItemDisplayContext ctx,
            ModelBounds bounds,
            GModWeaponConfig config
    ) {
        poseStack.translate(0.5f, 0.5f, 0.5f);

        switch (ctx) {
            case GUI -> {
                float fit = 0.85f / bounds.maxExtent;
                poseStack.mulPose(Axis.ZP.rotationDegrees(35.0f));
                poseStack.mulPose(Axis.YP.rotationDegrees(-20.0f));
                poseStack.mulPose(Axis.XP.rotationDegrees(10.0f));
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx, -bounds.cy, -bounds.cz);
            }
            case FIXED -> {
                float fit = 0.85f / bounds.maxExtent;
                poseStack.mulPose(Axis.ZP.rotationDegrees(35.0f));
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx, -bounds.cy, -bounds.cz);
            }
            case GROUND -> {
                float fit = (0.75f / bounds.maxExtent) * Math.min(1.5f, config.worldmodelScale());
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx, -bounds.cy, -bounds.cz);
            }
            case THIRD_PERSON_RIGHT_HAND, THIRD_PERSON_LEFT_HAND -> {
                boolean leftHand = (ctx == ItemDisplayContext.THIRD_PERSON_LEFT_HAND);
                if (leftHand) {
                    poseStack.scale(-1.0f, 1.0f, 1.0f);
                }
                // Align Source +X forward from evaluateWorldBindPose onto vanilla hand forward (-Z)
                poseStack.mulPose(Axis.YP.rotationDegrees(90.0f));

                float scale = config.worldmodelScale();
                float scaledExtent = bounds.maxExtent * scale;
                if (scaledExtent > 2.2f) {
                    scale = 2.2f / bounds.maxExtent;
                } else if (scaledExtent < 0.25f) {
                    scale = 0.25f / bounds.maxExtent;
                }
                poseStack.scale(scale, scale, scale);

                // If the model's bind origin sits near the mesh (authored grip at origin), preserve grip;
                // otherwise re-center so offset props stay in Steve/Alex's hand.
                float distFromOrigin = (float) Math.sqrt(
                        bounds.cx * bounds.cx + bounds.cy * bounds.cy + bounds.cz * bounds.cz);
                if (distFromOrigin > bounds.maxExtent * 0.85f) {
                    poseStack.translate(-bounds.cx, -bounds.cy, -bounds.cz);
                }
            }
            case FIRST_PERSON_RIGHT_HAND, FIRST_PERSON_LEFT_HAND -> {
                boolean leftHand = (ctx == ItemDisplayContext.FIRST_PERSON_LEFT_HAND);
                if (leftHand) {
                    poseStack.scale(-1.0f, 1.0f, 1.0f);
                }
                poseStack.mulPose(Axis.YP.rotationDegrees(90.0f));
                float fit = 0.90f / bounds.maxExtent;
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx, -bounds.cy, -bounds.cz);
            }
            default -> {
                float fit = 0.85f / bounds.maxExtent;
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx, -bounds.cy, -bounds.cz);
            }
        }
    }

    private static void renderFallbackIconQuad(
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay
    ) {
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.entityCutoutNoCull(FALLBACK_ICON_TEXTURE));
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Vector3f normal = new Vector3f(0.0f, 0.0f, 1.0f);
        pose.transformNormal(0.0f, 0.0f, 1.0f, normal);
        if (normal.lengthSquared() > 1.0e-6f) {
            normal.normalize();
        } else {
            normal.set(0.0f, 0.0f, 1.0f);
        }

        float z = 0.5f;
        consumer.addVertex(mat, 0.0f, 0.0f, z)
                .setColor(255, 255, 255, 255)
                .setUv(0.0f, 1.0f)
                .setOverlay(packedOverlay)
                .setLight(packedLight)
                .setNormal(normal.x, normal.y, normal.z);
        consumer.addVertex(mat, 1.0f, 0.0f, z)
                .setColor(255, 255, 255, 255)
                .setUv(1.0f, 1.0f)
                .setOverlay(packedOverlay)
                .setLight(packedLight)
                .setNormal(normal.x, normal.y, normal.z);
        consumer.addVertex(mat, 1.0f, 1.0f, z)
                .setColor(255, 255, 255, 255)
                .setUv(1.0f, 0.0f)
                .setOverlay(packedOverlay)
                .setLight(packedLight)
                .setNormal(normal.x, normal.y, normal.z);
        consumer.addVertex(mat, 0.0f, 1.0f, z)
                .setColor(255, 255, 255, 255)
                .setUv(0.0f, 0.0f)
                .setOverlay(packedOverlay)
                .setLight(packedLight)
                .setNormal(normal.x, normal.y, normal.z);
    }

    private static ModelBounds getOrComputeBounds(LoadedSourceModel model, ModelPoseResult pose) {
        ModelBounds cached = BOUNDS_CACHE.get(model);
        if (cached != null) {
            return cached;
        }
        ModelBounds computed = computeBounds(model, pose);
        BOUNDS_CACHE.put(model, computed);
        return computed;
    }

    private static ModelBounds computeBounds(LoadedSourceModel model, ModelPoseResult pose) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;

        Matrix4f[] skin = pose.skinningMatrices();
        List<SourceMesh> activeMeshes = model.collectActiveMeshes(Map.of());
        List<SourceMaterial> materials = model.materials();
        List<SourceMesh> visibleMeshes = new ArrayList<>(activeMeshes.size());
        for (SourceMesh mesh : activeMeshes) {
            int matIdx = model.resolveMaterialIndex(0, mesh.materialIndex());
            if (matIdx >= 0 && matIdx < materials.size() && materials.get(matIdx).isInvisible()) {
                continue;
            }
            visibleMeshes.add(mesh);
        }
        List<SourceMesh> meshes = !visibleMeshes.isEmpty() ? visibleMeshes : activeMeshes;
        boolean anyVertex = false;

        for (SourceMesh mesh : meshes) {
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
                if (skin.length > 0 && b4 + 3 < boneIds.length && b4 + 3 < weights.length) {
                    for (int k = 0; k < 4; k++) {
                        float w = Math.max(0.0f, weights[b4 + k]);
                        int id = boneIds[b4 + k];
                        if (w > 0.0f && id >= 0 && id < skin.length && skin[id] != null) {
                            totalW += w;
                        }
                    }
                    if (totalW > 1.0e-5f) {
                        float invW = 1.0f / totalW;
                        for (int k = 0; k < 4; k++) {
                            float w = Math.max(0.0f, weights[b4 + k]);
                            int id = boneIds[b4 + k];
                            if (w > 0.0f && id >= 0 && id < skin.length && skin[id] != null) {
                                Matrix4f m = skin[id];
                                float nw = w * invW;
                                sx += (m.m00() * px + m.m10() * py + m.m20() * pz + m.m30()) * nw;
                                sy += (m.m01() * px + m.m11() * py + m.m21() * pz + m.m31()) * nw;
                                sz += (m.m02() * px + m.m12() * py + m.m22() * pz + m.m32()) * nw;
                            }
                        }
                    }
                }
                if (totalW <= 1.0e-5f) {
                    sx = px * WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
                    sy = pz * WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
                    sz = -py * WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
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
            return new ModelBounds(0.0f, 0.0f, 0.0f, 1.0f);
        }

        float cx = (minX + maxX) * 0.5f;
        float cy = (minY + maxY) * 0.5f;
        float cz = (minZ + maxZ) * 0.5f;
        float extent = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        if (!Float.isFinite(extent) || extent < 0.05f) {
            extent = 0.5f;
        }
        return new ModelBounds(cx, cy, cz, extent);
    }

    private record ModelBounds(float cx, float cy, float cz, float maxExtent) {
    }
}
