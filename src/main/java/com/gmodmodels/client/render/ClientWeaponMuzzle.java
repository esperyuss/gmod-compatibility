package com.gmodmodels.client.render;

import com.gmodmodels.animation.WeaponMuzzle;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.common.entity.GModProjectileEntity;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.EnumMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Render-thread only. The hand pass follows the world pass, so keep its most recent projected muzzle. */
final class ClientWeaponMuzzle {
    private record Sample(GModWeaponConfig config, int tick, Vector3f point) {
    }

    private static final Map<Player, EnumMap<InteractionHand, Sample>> HAND_SAMPLES = new WeakHashMap<>();
    private static final Map<Player, EnumMap<InteractionHand, Sample>> WORLD_SAMPLES = new WeakHashMap<>();

    private ClientWeaponMuzzle() {
    }

    static void capture(Player player, InteractionHand hand, GModWeaponConfig config, LoadedSourceModel model,
                        ModelPoseResult pose, PoseStack stack, boolean firstPerson, float partialTick) {
        if (!config.isRanged()) {
            return;
        }
        Vector3f point = WeaponMuzzle.resolve(model, pose, config);
        if (point == null) {
            return;
        }
        stack.last().pose().transformPosition(point);
        if (firstPerson) {
            // The hand has its own FOV, depth scale, bobbing, TFA offsets and mirror.
            RenderSystem.getModelViewMatrix().transformPosition(point);
            if (point.z >= -0.05f) {
                return;
            }
            RenderSystem.getProjectionMatrix().transformProject(point);
        } else {
            // LevelRenderer supplies camera-relative world coordinates. Store a player-relative offset.
            Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            point.add(camera.subtract(player.getPosition(partialTick)).toVector3f());
            if (point.lengthSquared() > 64.0f) {
                return;
            }
        }
        if (point.isFinite()) {
            var samples = firstPerson ? HAND_SAMPLES : WORLD_SAMPLES;
            samples.computeIfAbsent(player, p -> new EnumMap<>(InteractionHand.class))
                    .put(hand, new Sample(config, player.tickCount, point));
        }
    }

    static boolean isLocalFirstPerson(GModProjectileEntity projectile) {
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.options.getCameraType().isFirstPerson()
                && mc.getCameraEntity() == mc.player && projectile.getOwner() == mc.player
                && !IrisCompat.isRenderingShadowPass();
    }

    static @Nullable Vec3 renderedOrigin(GModProjectileEntity projectile, float partialTick, boolean firstPerson) {
        InteractionHand hand = projectile.visibleLaunchHand();
        if (hand == null || !(projectile.getOwner() instanceof Player player)) {
            return null;
        }
        var hands = (firstPerson ? HAND_SAMPLES : WORLD_SAMPLES).get(player);
        Sample sample = hands != null ? hands.get(hand) : null;
        if (sample == null || player.tickCount - sample.tick > 2
                || !sample.config.equals(GModWeaponItem.getConfig(player.getItemInHand(hand)))) {
            return null;
        }
        Vector3f point = new Vector3f(sample.point);
        if (firstPerson) {
            new Matrix4f(RenderSystem.getProjectionMatrix()).mul(RenderSystem.getModelViewMatrix())
                    .invert().transformProject(point);
            if (!point.isFinite() || point.lengthSquared() > 16.0f) {
                return null;
            }
            return Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().add(point.x, point.y, point.z);
        }
        return player.getPosition(partialTick).add(point.x, point.y, point.z);
    }
}
