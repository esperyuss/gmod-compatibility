package com.gmodmodels.client.render;

import com.gmodmodels.animation.EmoteRetargeter;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerModelPart;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Zero-mixin full-body emote renderer for vanilla Steve/Alex players.
 *
 * <p>Resets all {@link PlayerModel} parts cleanly, applies the full 6-DOF {@link EmoteRetargeter.VanillaEmotePose}
 * (grounded root translation, pelvis rotation around hip pivot {@code y = 0.75}, torso-pivoted head &amp; shoulders,
 * limb ZYX Euler rotations, and 2nd-layer skin overlays respecting {@link Player#isModelPartShown}),
 * and renders via {@link RenderType#entityTranslucent(ResourceLocation)}.
 */
public final class VanillaEmotePlayerRenderer {
    private static final float PLAYER_RENDER_SCALE = 0.9375f;
    private static final float HIP_PIVOT_BLOCKS = 0.75f;
    private static final float MODEL_TOP_OFFSET_BLOCKS = 0.751f;
    private static final float HIP_PIVOT_MODEL_UNITS = 12.0f;

    private VanillaEmotePlayerRenderer() {
    }

    public static void render(
            Player player,
            PlayerRenderer playerRenderer,
            EmoteRetargeter.VanillaEmotePose pose,
            float facingYaw,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight
    ) {
        if (!(player instanceof AbstractClientPlayer clientPlayer)
                || playerRenderer == null
                || pose == null
                || !pose.valid()) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        boolean bodyVisible = !clientPlayer.isInvisible();
        boolean translucent = !bodyVisible && !clientPlayer.isInvisibleTo(mc.player);
        if (!bodyVisible && !translucent) {
            return;
        }

        PlayerModel<AbstractClientPlayer> model = playerRenderer.getModel();
        if (model == null) {
            return;
        }

        poseStack.pushPose();
        try {
            resetModelState(model);

            // Preserve Steve vs slim Alex rest offsets before pivoting around hips (y = 12 model units)
            Vector3f bodyEuler = pose.bodyEulerRad();
            Matrix3f bodyRot = new Matrix3f().rotationZYX(bodyEuler.z, bodyEuler.y, bodyEuler.x);

            Vector3f bodyPivot = pivotAroundHips(bodyRot, model.body.x, model.body.y, model.body.z);
            Vector3f headPivot = pivotAroundHips(bodyRot, model.head.x, model.head.y, model.head.z);
            Vector3f rightArmPivot = pivotAroundHips(bodyRot, model.rightArm.x, model.rightArm.y, model.rightArm.z);
            Vector3f leftArmPivot = pivotAroundHips(bodyRot, model.leftArm.x, model.leftArm.y, model.leftArm.z);

            model.body.setPos(bodyPivot.x, bodyPivot.y, bodyPivot.z);
            model.body.setRotation(bodyEuler.x, bodyEuler.y, bodyEuler.z);

            Vector3f headEuler = pose.headEulerRad();
            model.head.setPos(headPivot.x, headPivot.y, headPivot.z);
            model.head.setRotation(headEuler.x, headEuler.y, headEuler.z);

            Vector3f rightArmEuler = pose.rightArmEulerRad();
            model.rightArm.setPos(rightArmPivot.x, rightArmPivot.y, rightArmPivot.z);
            model.rightArm.setRotation(rightArmEuler.x, rightArmEuler.y, rightArmEuler.z);

            Vector3f leftArmEuler = pose.leftArmEulerRad();
            model.leftArm.setPos(leftArmPivot.x, leftArmPivot.y, leftArmPivot.z);
            model.leftArm.setRotation(leftArmEuler.x, leftArmEuler.y, leftArmEuler.z);

            Vector3f rightLegEuler = pose.rightLegEulerRad();
            model.rightLeg.setRotation(rightLegEuler.x, rightLegEuler.y, rightLegEuler.z);

            Vector3f leftLegEuler = pose.leftLegEulerRad();
            model.leftLeg.setRotation(leftLegEuler.x, leftLegEuler.y, leftLegEuler.z);

            // Synchronize 2nd-layer skin overlays with base parts
            model.hat.copyFrom(model.head);
            model.jacket.copyFrom(model.body);
            model.rightSleeve.copyFrom(model.rightArm);
            model.leftSleeve.copyFrom(model.leftArm);
            model.rightPants.copyFrom(model.rightLeg);
            model.leftPants.copyFrom(model.leftLeg);

            model.setAllVisible(true);
            model.hat.visible = clientPlayer.isModelPartShown(PlayerModelPart.HAT);
            model.jacket.visible = clientPlayer.isModelPartShown(PlayerModelPart.JACKET);
            model.leftPants.visible = clientPlayer.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
            model.rightPants.visible = clientPlayer.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
            model.leftSleeve.visible = clientPlayer.isModelPartShown(PlayerModelPart.LEFT_SLEEVE);
            model.rightSleeve.visible = clientPlayer.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE);

            // Undo vanilla PlayerRenderer crouch Y offset (-2/16 * scale)
            float entityScale = clientPlayer.getScale();
            if (clientPlayer.isCrouching()) {
                poseStack.translate(0.0, (double) (entityScale * 2.0f) / 16.0, 0.0);
            }

            float safeFacingYaw = Float.isFinite(facingYaw) ? facingYaw : clientPlayer.yBodyRot;
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0f - safeFacingYaw));

            float modelScale = PLAYER_RENDER_SCALE * entityScale;
            poseStack.scale(modelScale, modelScale, modelScale);
            poseStack.scale(-1.0f, -1.0f, 1.0f);

            // Apply grounded root offset (Character Space +X Left, +Y Up, +Z Fwd -> ModelPart Space +X, -Y, -Z)
            Vector3f rootOffset = pose.rootOffsetBlocks();
            poseStack.translate(rootOffset.x, -rootOffset.y, -rootOffset.z);

            // Apply pelvis 3D rotation around hip pivot y = 0.75 blocks above feet
            poseStack.translate(0.0f, -HIP_PIVOT_BLOCKS, 0.0f);
            Vector3f pelvisEuler = pose.pelvisEulerRad();
            if (pelvisEuler.z != 0.0f) {
                poseStack.mulPose(Axis.ZP.rotation(pelvisEuler.z));
            }
            if (pelvisEuler.y != 0.0f) {
                poseStack.mulPose(Axis.YP.rotation(pelvisEuler.y));
            }
            if (pelvisEuler.x != 0.0f) {
                poseStack.mulPose(Axis.XP.rotation(pelvisEuler.x));
            }
            poseStack.translate(0.0f, -MODEL_TOP_OFFSET_BLOCKS, 0.0f);

            ResourceLocation skinTexture = clientPlayer.getSkin().texture();
            RenderType renderType = translucent
                    ? RenderType.itemEntityTranslucentCull(skinTexture)
                    : RenderType.entityTranslucent(skinTexture);
            VertexConsumer vertexConsumer = bufferSource.getBuffer(renderType);
            int overlayCoords = LivingEntityRenderer.getOverlayCoords(clientPlayer, 0.0f);
            int color = translucent ? 0x26FFFFFF : 0xFFFFFFFF;
            model.renderToBuffer(poseStack, vertexConsumer, packedLight, overlayCoords, color);
        } finally {
            poseStack.popPose();
            resetModelState(model);
        }
    }

    private static Vector3f pivotAroundHips(Matrix3f bodyRot, float restX, float restY, float restZ) {
        Vector3f local = new Vector3f(restX, restY - HIP_PIVOT_MODEL_UNITS, restZ);
        bodyRot.transform(local);
        local.y += HIP_PIVOT_MODEL_UNITS;
        return local;
    }

    private static void resetModelState(PlayerModel<?> model) {
        model.attackTime = 0.0f;
        model.crouching = false;
        model.riding = false;
        model.young = false;
        model.swimAmount = 0.0f;

        model.head.resetPose();
        model.hat.resetPose();
        model.body.resetPose();
        model.jacket.resetPose();
        model.rightArm.resetPose();
        model.rightSleeve.resetPose();
        model.leftArm.resetPose();
        model.leftSleeve.resetPose();
        model.rightLeg.resetPose();
        model.rightPants.resetPose();
        model.leftLeg.resetPose();
        model.leftPants.resetPose();
    }
}
