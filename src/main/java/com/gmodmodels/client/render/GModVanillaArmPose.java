package com.gmodmodels.client.render;

import com.gmodmodels.animation.WeaponArmRetargeter;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.weapon.ClientWeaponAnimController;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.source.model.LoadedSourceModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.common.asm.enumextension.EnumProxy;
import net.neoforged.neoforge.client.IArmPoseTransformer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Custom NeoForge {@link HumanoidModel.ArmPose} enum extensions and vanilla player render tracking
 * for third-person GMod weapon animations on vanilla Steve/Alex players (zero mixins).
 *
 * <p>Client-only class referenced from client code and {@code META-INF/enumextensions.json}
 * (which NeoForge only applies when {@code HumanoidModel$ArmPose} is loaded on the client).
 */
public final class GModVanillaArmPose {
    private static final float CROUCH_ARM_PITCH_COMPENSATION = 0.4f;

    public static final EnumProxy<HumanoidModel.ArmPose> ONE_HANDED_ENUM_PARAMS = new EnumProxy<>(
            HumanoidModel.ArmPose.class,
            false,
            (IArmPoseTransformer) GModVanillaArmPose::applyArmTransform
    );

    public static final EnumProxy<HumanoidModel.ArmPose> TWO_HANDED_ENUM_PARAMS = new EnumProxy<>(
            HumanoidModel.ArmPose.class,
            true,
            (IArmPoseTransformer) GModVanillaArmPose::applyArmTransform
    );

    private static final Deque<Player> ACTIVE_VANILLA_PLAYERS = new ArrayDeque<>(4);

    private GModVanillaArmPose() {
    }

    /**
     * Resolves the custom {@link HumanoidModel.ArmPose} for a player holding a configured
     * {@link GModWeaponItem}, or returns {@code null} to keep vanilla pose handling.
     */
    public static @Nullable HumanoidModel.ArmPose getArmPose(
            @Nullable LivingEntity entity,
            @Nullable InteractionHand hand,
            @Nullable ItemStack stack
    ) {
        if (!(entity instanceof Player player) || hand == null || stack == null || stack.isEmpty()) {
            return null;
        }
        if (!(stack.getItem() instanceof GModWeaponItem)) {
            return null;
        }
        GModWeaponConfig cfg = GModWeaponItem.getConfig(stack);
        if (!cfg.isConfigured()) {
            return null;
        }
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return null;
        }
        LoadedSourceModel weaponModel = manager.getOrLoad(cfg.modelId());
        if (weaponModel == null) {
            return null;
        }

        InteractionHand otherHand = (hand == InteractionHand.MAIN_HAND)
                ? InteractionHand.OFF_HAND
                : InteractionHand.MAIN_HAND;
        boolean otherHandEmpty = player.getItemInHand(otherHand).isEmpty();

        try {
            if (otherHandEmpty && (cfg.isRanged() || WeaponArmRetargeter.hasThirdPersonArmMotion(weaponModel))) {
                return TWO_HANDED_ENUM_PARAMS.getValue();
            }
            return ONE_HANDED_ENUM_PARAMS.getValue();
        } catch (IllegalStateException ignored) {
            return null;
        }
    }

    /**
     * {@link IArmPoseTransformer} callback invoked inside {@code HumanoidModel.setupAnim}
     * to pose vanilla Steve/Alex arm(s) from the active Source weapon animation.
     */
    private static void applyArmTransform(
            HumanoidModel<?> model,
            LivingEntity entity,
            HumanoidArm arm
    ) {
        if (model == null || !(entity instanceof Player player) || arm == null) {
            return;
        }

        InteractionHand hand = (arm == player.getMainArm())
                ? InteractionHand.MAIN_HAND
                : InteractionHand.OFF_HAND;
        ItemStack stack = player.getItemInHand(hand);
        if (stack.isEmpty() || !(stack.getItem() instanceof GModWeaponItem)) {
            return;
        }
        GModWeaponConfig cfg = GModWeaponItem.getConfig(stack);
        if (!cfg.isConfigured()) {
            return;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return;
        }
        LoadedSourceModel weaponModel = manager.getOrLoad(cfg.modelId());
        if (weaponModel == null) {
            return;
        }

        ClientWeaponAnimController.WeaponFramePose framePose =
                ClientWeaponAnimController.getInstance().advanceAndGetSourcePose(
                        player,
                        hand,
                        weaponModel,
                        cfg,
                        IrisCompat.isRenderingShadowPass()
                );
        if (framePose == null || framePose.sourcePose() == null) {
            return;
        }

        InteractionHand otherHand = (hand == InteractionHand.MAIN_HAND)
                ? InteractionHand.OFF_HAND
                : InteractionHand.MAIN_HAND;
        boolean allowOffArm = player.getItemInHand(otherHand).isEmpty();
        boolean rightArm = (arm == HumanoidArm.RIGHT);

        float headPitchDeg = (float) Math.toDegrees(model.head.xRot);
        if (!Float.isFinite(headPitchDeg)) {
            headPitchDeg = player.getXRot();
        }

        WeaponArmRetargeter.VanillaArmsPose armsPose = WeaponArmRetargeter.computeVanillaArmsPose(
                weaponModel,
                framePose.sourcePose(),
                rightArm,
                allowOffArm,
                headPitchDeg,
                cfg.isRanged()
        );

        // Zero vanilla swing attackTime so vanilla punch animation does not fight weapon swings
        model.attackTime = 0.0f;

        // Cancel HumanoidModel.setupAnim's post-pose +0.4f crouch arm pitch addition
        float crouchCompensation = model.crouching ? CROUCH_ARM_PITCH_COMPENSATION : 0.0f;

        if (armsPose.primaryArm().valid()) {
            ModelPart primaryPart = rightArm ? model.rightArm : model.leftArm;
            applyArmAngles(primaryPart, armsPose.primaryArm(), crouchCompensation);
        }
        if (allowOffArm && armsPose.secondaryArm().valid()) {
            ModelPart secondaryPart = rightArm ? model.leftArm : model.rightArm;
            applyArmAngles(secondaryPart, armsPose.secondaryArm(), crouchCompensation);
        }
    }

    private static void applyArmAngles(
            ModelPart part,
            WeaponArmRetargeter.VanillaArmAngles angles,
            float crouchCompensation
    ) {
        if (part == null || angles == null || !angles.valid()) {
            return;
        }
        if (Float.isFinite(angles.xRot())) {
            part.xRot = angles.xRot() - crouchCompensation;
        }
        if (Float.isFinite(angles.yRot())) {
            part.yRot = angles.yRot();
        }
        if (Float.isFinite(angles.zRot())) {
            part.zRot = angles.zRot();
        }
    }

    public static void beginVanillaPlayerRender(@Nullable Player player) {
        if (player == null) {
            return;
        }
        if (ACTIVE_VANILLA_PLAYERS.size() >= 8) {
            ACTIVE_VANILLA_PLAYERS.clear();
        }
        ACTIVE_VANILLA_PLAYERS.push(player);
    }

    public static void endVanillaPlayerRender() {
        if (!ACTIVE_VANILLA_PLAYERS.isEmpty()) {
            ACTIVE_VANILLA_PLAYERS.pop();
        }
    }

    public static void endVanillaPlayerRender(@Nullable Player player) {
        if (player == null || ACTIVE_VANILLA_PLAYERS.isEmpty()) {
            return;
        }
        if (ACTIVE_VANILLA_PLAYERS.peek() == player) {
            ACTIVE_VANILLA_PLAYERS.pop();
        } else {
            ACTIVE_VANILLA_PLAYERS.removeFirstOccurrence(player);
        }
    }

    public static @Nullable Player getActiveVanillaPlayer() {
        return ACTIVE_VANILLA_PLAYERS.peek();
    }
}
