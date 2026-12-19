package com.gmodmodels.common.weapon;

import com.gmodmodels.animation.GModAnimationService;
import com.gmodmodels.animation.ThirdPersonWeaponPose;
import com.gmodmodels.animation.WeaponAnimPlaybackState;
import com.gmodmodels.animation.WeaponArmRetargeter;
import com.gmodmodels.animation.WeaponMuzzle;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Reconstructs the held pose before recoil on the server. No client coordinates are accepted. */
public final class WeaponShotOrigin {
    private record ReferencePose(TfaSwepData tfa, WeaponAnimPlaybackState.SourcePose pose) {
    }

    private static final Map<LoadedSourceModel, ReferencePose> REFERENCE_POSES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private WeaponShotOrigin() {
    }

    public static @Nullable Vec3 resolve(
            LivingEntity shooter, boolean rightHand, GModWeaponConfig config,
            ISourceModelManager manager, ModelAppearanceConfig appearance, @Nullable LoadedSourceModel player
    ) {
        LoadedSourceModel view = manager.getOrLoad(config.modelId());
        WeaponLuaHints hints = manager.getWeaponLuaHints(config.modelId(), config.worldModelId());
        TfaSwepData tfa = hints != null ? hints.tfa() : TfaSwepData.EMPTY;
        var sourcePose = view != null ? referencePose(manager, view, tfa) : null;

        boolean mainRight = shooter.getMainArm() == HumanoidArm.RIGHT;
        boolean holdingRight = !(mainRight ? shooter.getMainHandItem() : shooter.getOffhandItem()).isEmpty();
        boolean holdingLeft = !(mainRight ? shooter.getOffhandItem() : shooter.getMainHandItem()).isEmpty();
        boolean allowOffArm = rightHand ? !holdingLeft : !holdingRight;
        float pitch = shooter.getXRot();
        float yaw = shooter.yBodyRot;
        Matrix4f basis = new Matrix4f().rotationY((float) Math.toRadians(-yaw));
        ThirdPersonWeaponPose held;
        if (player != null) {
            float headYaw = Mth.wrapDegrees(shooter.yHeadRot - yaw);
            EntityAnimInput input = new EntityAnimInput(
                    appearance.frozen() ? 0.0f : shooter.tickCount / 20.0f, 0.0f,
                    shooter.walkAnimation.position(1.0f), shooter.walkAnimation.speed(1.0f),
                    headYaw, pitch, shooter.getAttackAnim(1.0f), shooter.isCrouching(), shooter.isSprinting(),
                    shooter.onGround(), shooter.isSwimming() || shooter.isVisuallySwimming(),
                    shooter.isFallFlying(), shooter.isPassenger(), holdingRight, holdingLeft,
                    shooter.position().toVector3f(), yaw, appearance);
            ModelPoseResult body = GModAnimationService.sampleBodyPose(player, input);
            if (!appearance.frozen() && "AUTO".equalsIgnoreCase(appearance.poseMode())) {
                body = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                        player, body, view, sourcePose, rightHand, allowOffArm, headYaw, pitch,
                        player.recommendedScale() * appearance.scale(), appearance.yawOffsetDeg(), true);
            }
            held = ThirdPersonWeaponPose.onSourcePlayer(manager, config, tfa, view, sourcePose, player,
                    body, rightHand, appearance.scale(), headYaw, pitch);
        } else {
            var arm = WeaponArmRetargeter.computeVanillaArmsPose(
                    view, sourcePose, rightHand, allowOffArm, pitch, true).primaryArm();
            if (!arm.valid()) {
                return null;
            }
            basis.mul(vanillaHand(arm, rightHand, shooter.isCrouching(), shooter.getScale(), shooter.tickCount));
            held = ThirdPersonWeaponPose.inVanillaHand(manager, config, tfa, view, sourcePose, rightHand);
        }
        if (held == null) {
            return null;
        }
        Vector3f point = WeaponMuzzle.resolve(held.model(), held.pose(), config);
        if (point == null) {
            return null;
        }
        basis.mul(held.transform()).transformPosition(point);
        // Reject corrupt palettes and implausibly distant offsets before doing a world clip.
        float scale = player != null ? appearance.scale() : shooter.getScale();
        float reach = Math.min(8.0f, Math.max(1.0f, scale) * (2.5f + 1.5f * config.worldmodelScale()));
        if (!point.isFinite() || point.lengthSquared() > reach * reach || point.lengthSquared() < 1.0e-6f) {
            return null;
        }
        return shooter.position().add(point.x, point.y, point.z);
    }

    // The animation starts after launch. Reuse its pre-recoil sample while the player pose
    // and both hand transforms are evaluated from the current tick on every shot.
    private static WeaponAnimPlaybackState.SourcePose referencePose(
            ISourceModelManager manager, LoadedSourceModel view, TfaSwepData tfa
    ) {
        ReferencePose cached = REFERENCE_POSES.get(view);
        if (cached == null || cached.tfa != tfa) {
            WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
            playback.bind(view, manager.getMetadata(view.modelId()), tfa);
            cached = new ReferencePose(tfa, playback.evaluateSourcePose(view));
            REFERENCE_POSES.put(view, cached);
        }
        return cached.pose;
    }

    /** PlayerRenderer, HumanoidModel arm pivot and ItemInHandLayer, in character space. */
    static Matrix4f vanillaHand(WeaponArmRetargeter.VanillaArmAngles arm, boolean rightHand,
                                boolean crouching, float scale, float age) {
        float side = rightHand ? 1.0f : -1.0f;
        float bobZ = side * (Mth.cos(age * 0.09f) + 1.0f) * 0.05f;
        float bobX = side * Mth.sin(age * 0.067f) * 0.05f;
        return new Matrix4f().scale(scale)
                .translate(0.0f, crouching ? -2.0f / 16.0f : 0.0f, 0.0f)
                .rotateY((float) Math.PI).scale(-0.9375f, -0.9375f, 0.9375f)
                .translate(0.0f, -1.501f, 0.0f)
                .translate(-side * 5.0f / 16.0f, (crouching ? 5.2f : 2.0f) / 16.0f, 0.0f)
                .rotateZYX(arm.zRot() + bobZ, arm.yRot(), arm.xRot() + bobX)
                .rotateX((float) (-Math.PI / 2.0)).rotateY((float) Math.PI)
                .translate(side / 16.0f, 0.125f, -0.625f);
    }
}
