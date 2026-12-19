package com.gmodmodels.client.render;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.animation.ThirdPersonWeaponPose;
import com.gmodmodels.animation.WeaponAnimPlaybackState;
import com.gmodmodels.animation.WeaponModelBounds;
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

/**
 * Custom {@link BlockEntityWithoutLevelRenderer} rendering configured {@link GModWeaponItem}
 * stacks via Blaze3D in third-person on vanilla players, dropped {@code ItemEntity} entities,
 * item frames, and GUI/hotbar slots, with a clean 2D icon fallback when unconfigured or missing.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class GModWeaponItemRenderer extends BlockEntityWithoutLevelRenderer {
    private static final ResourceLocation FALLBACK_ICON_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "textures/item/gmod_weapon.png");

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
                WeaponLuaHints hints = manager.getWeaponLuaHints(config.modelId(), config.worldModelId());
                TfaSwepData tfa = hints != null ? hints.tfa() : TfaSwepData.EMPTY;
                ThirdPersonWeaponPose held = ThirdPersonWeaponPose.inVanillaHand(
                        manager, config, tfa,
                        framePose != null ? framePose.model() : manager.getOrLoad(config.modelId()),
                        framePose != null ? framePose.sourcePose() : null, rightHand);
                if (held != null) {
                    var appearance = GModWeaponRenderer.buildWeaponAppearance(held.model().modelId(), config);
                    poseStack.pushPose();
                    try {
                        poseStack.translate(0.5f, 0.5f, 0.5f);
                        poseStack.mulPose(held.transform());
                        if (!held.animated() || tfa.showViewModel()) {
                            GModRenderEvents.getRenderer().renderPreEvaluatedBlaze3D(
                                    held.model(), appearance, held.pose(), poseStack, bufferSource, packedLight, packedOverlay);
                        }
                        if (held.animated() && !tfa.renderableVElements().isEmpty()) {
                            GModWeaponRenderer.renderTfaAttachedElements(
                                    GModRenderEvents.getRenderer(), manager, held.model(), held.pose().worldBoneMatrices(),
                                    tfa.renderableVElements(), appearance, true, poseStack, bufferSource,
                                    packedLight, packedOverlay, 0.0f);
                        }
                        if (!IrisCompat.isRenderingShadowPass()) {
                            ClientWeaponMuzzle.capture(activePlayer, hand, config, held.model(), held.pose(),
                                    poseStack, false, Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false));
                        }
                    } finally {
                        poseStack.popPose();
                    }
                    return;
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
        WeaponModelBounds bounds = WeaponModelBounds.of(model, pose);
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
            WeaponModelBounds bounds,
            GModWeaponConfig config
    ) {
        poseStack.translate(0.5f, 0.5f, 0.5f);

        switch (ctx) {
            case GUI -> {
                float fit = 0.85f / bounds.maxExtent();
                poseStack.mulPose(Axis.ZP.rotationDegrees(35.0f));
                poseStack.mulPose(Axis.YP.rotationDegrees(-20.0f));
                poseStack.mulPose(Axis.XP.rotationDegrees(10.0f));
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx(), -bounds.cy(), -bounds.cz());
            }
            case FIXED -> {
                float fit = 0.85f / bounds.maxExtent();
                poseStack.mulPose(Axis.ZP.rotationDegrees(35.0f));
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx(), -bounds.cy(), -bounds.cz());
            }
            case GROUND -> {
                float fit = (0.75f / bounds.maxExtent()) * Math.min(1.5f, config.worldmodelScale());
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx(), -bounds.cy(), -bounds.cz());
            }
            case THIRD_PERSON_RIGHT_HAND, THIRD_PERSON_LEFT_HAND -> poseStack.mulPose(
                    bounds.inHand(ctx == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, config.worldmodelScale()));
            case FIRST_PERSON_RIGHT_HAND, FIRST_PERSON_LEFT_HAND -> {
                boolean leftHand = (ctx == ItemDisplayContext.FIRST_PERSON_LEFT_HAND);
                if (leftHand) {
                    poseStack.scale(-1.0f, 1.0f, 1.0f);
                }
                poseStack.mulPose(Axis.YP.rotationDegrees(90.0f));
                float fit = 0.90f / bounds.maxExtent();
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx(), -bounds.cy(), -bounds.cz());
            }
            default -> {
                float fit = 0.85f / bounds.maxExtent();
                poseStack.scale(fit, fit, fit);
                poseStack.translate(-bounds.cx(), -bounds.cy(), -bounds.cz());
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
}
