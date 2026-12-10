package com.gmodmodels.common.gravity;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.item.GModGravityGunItem;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.ragdoll.MobRagdollManager;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side Gravity / Physics Gun controller and per-player spawn undo / figure despawn manager.
 *
 * <p>100% dedicated-server safe (no client or LWJGL imports).
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class GravityGunManager {
    public static final double MAX_GRAB_RANGE = 16.0;
    public static final float MIN_HOLD_DIST = 2.0f;
    public static final float MAX_HOLD_DIST = 14.0f;
    public static final double PUNT_SPEED = 1.85;
    public static final double SHORT_PUNT_RANGE = 6.5;
    public static final int MAX_UNDO_HISTORY = 64;

    private record HeldEntry(
            UUID entityUuid,
            int entityId,
            float holdDistance,
            ResourceKey<Level> dimension,
            boolean previousNoGravity,
            GravityGunPhysics.CatapultTracker tracker,
            float mass
    ) {
    }

    private static final ConcurrentHashMap<UUID, HeldEntry> HELD_ENTITIES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Deque<UUID>> SPAWN_HISTORY = new ConcurrentHashMap<>();

    private GravityGunManager() {
    }

    /**
     * Clamps a Gravity Gun hold distance to {@code [MIN_HOLD_DIST, MAX_HOLD_DIST]}.
     */
    public static float clampHoldDistance(float distance) {
        if (!Float.isFinite(distance)) {
            return MIN_HOLD_DIST;
        }
        return Mth.clamp(distance, MIN_HOLD_DIST, MAX_HOLD_DIST);
    }

    public static boolean isHolding(Player player) {
        return player != null && HELD_ENTITIES.containsKey(player.getUUID());
    }

    public static @Nullable Integer getHeldEntityId(Player player) {
        if (player == null) {
            return null;
        }
        HeldEntry entry = HELD_ENTITIES.get(player.getUUID());
        return entry != null ? entry.entityId() : null;
    }

    public static float getHeldDistance(Player player) {
        if (player == null) {
            return MIN_HOLD_DIST;
        }
        HeldEntry entry = HELD_ENTITIES.get(player.getUUID());
        return entry != null ? entry.holdDistance() : MIN_HOLD_DIST;
    }

    /**
     * Returns {@code true} if {@code entity} can be picked up by {@code holder}.
     */
    public static boolean isGrabbable(@Nullable Entity entity, @Nullable Player holder) {
        if (entity == null || entity.isRemoved() || !entity.isAlive() || entity == holder) {
            return false;
        }
        if (entity instanceof Player || entity instanceof EnderDragon || entity instanceof WitherBoss) {
            return false;
        }
        return entity instanceof GModFigureEntity
                || entity instanceof ItemEntity
                || entity instanceof LivingEntity
                || entity instanceof Boat
                || entity instanceof AbstractMinecart
                || entity instanceof ArmorStand
                || entity instanceof FallingBlockEntity;
    }

    /**
     * Raycasts along {@code player}'s look vector up to {@code maxRange}, clipped against solid blocks.
     */
    public static @Nullable Entity findTargetEntity(ServerPlayer player, double maxRange) {
        return findTargetEntity(player, maxRange, false);
    }

    private static @Nullable Entity findTargetEntity(ServerPlayer player, double maxRange, boolean figuresOnly) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 maxEnd = eye.add(look.scale(maxRange));
        BlockHitResult blockHit = player.level().clip(new ClipContext(
                eye, maxEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        double effectiveRange = blockHit.getType() != HitResult.Type.MISS
                ? eye.distanceTo(blockHit.getLocation())
                : maxRange;

        Vec3 clippedEnd = eye.add(look.scale(effectiveRange));
        AABB searchBox = player.getBoundingBox().expandTowards(look.scale(effectiveRange)).inflate(1.25);
        List<Entity> candidates = player.level().getEntities(player, searchBox,
                e -> figuresOnly ? (e instanceof GModFigureEntity && !e.isRemoved()) : isGrabbable(e, player));

        Entity best = null;
        double bestDistSqr = effectiveRange * effectiveRange;
        for (Entity candidate : candidates) {
            AABB box = candidate.getBoundingBox().inflate(0.25);
            if (box.contains(eye)) {
                return candidate;
            }
            Optional<Vec3> hit = box.clip(eye, clippedEnd);
            if (hit.isPresent()) {
                double distSqr = eye.distanceToSqr(hit.get());
                if (distSqr <= bestDistSqr) {
                    bestDistSqr = distSqr;
                    best = candidate;
                }
            }
        }
        return best;
    }

    /**
     * Toggles grabbing the aimed entity or releasing the currently held entity.
     */
    public static void toggleGrabOrRelease(ServerPlayer player) {
        if (player == null) {
            return;
        }
        if (HELD_ENTITIES.containsKey(player.getUUID())) {
            release(player, true);
            return;
        }
        Entity target = findTargetEntity(player, MAX_GRAB_RANGE);
        if (target == null) {
            return;
        }
        releaseEntityIfHeldByAny(target.getUUID(), player.server);

        Vec3 center = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
        float holdDist = clampHoldDistance((float) player.getEyePosition().distanceTo(center));
        boolean prevNoGravity = target.isNoGravity();
        float mass = 4.0f;

        if (target instanceof GModFigureEntity figure) {
            figure.setGrabbed(true);
            figure.setPhysicsActive(false);
            if (figure.getAppearance().frozen()) {
                figure.setAppearance(figure.getAppearance().withFrozen(false));
            }
            mass = figure.getPhysicsProfile().mass();
        } else if (MobRagdollManager.isRagdollSupported(target) && target instanceof Mob mob) {
            MobRagdollManager.onGrabbed(mob, player);
            mass = MobRagdollManager.estimateMass(mob);
        } else {
            if (target instanceof ItemEntity) {
                mass = 1.5f;
            }
            target.setNoGravity(true);
            target.fallDistance = 0.0f;
        }

        Vec3 initialDesired = GravityGunPhysics.computeHoldTargetFeet(
                player.level(), player, target, holdDist, 1.0f);
        GravityGunPhysics.CatapultTracker tracker =
                new GravityGunPhysics.CatapultTracker(target.position(), initialDesired);

        HELD_ENTITIES.put(
                player.getUUID(),
                new HeldEntry(target.getUUID(), target.getId(), holdDist, player.serverLevel().dimension(), prevNoGravity, tracker, mass)
        );
        ModNetworking.broadcastGravityBeam(player, target.getId(), holdDist);
        player.serverLevel().playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 0.45f, 1.55f);
    }

    /**
     * Releases the currently held entity cleanly.
     */
    public static void release(ServerPlayer player, boolean playSound) {
        if (player == null) {
            return;
        }
        HeldEntry entry = HELD_ENTITIES.remove(player.getUUID());
        ModNetworking.broadcastGravityBeam(player, -1, 0.0f);
        if (entry == null) {
            return;
        }
        Entity target = resolveEntity(player.server, entry);
        if (target != null && !target.isRemoved()) {
            Vec3 latestDesired = GravityGunPhysics.computeHoldTargetFeet(
                    player.level(), player, target, entry.holdDistance(), 1.0f);
            Vec3 launchVel = entry.tracker().computeReleaseVelocity(
                    target.position(), latestDesired, entry.mass());
            Vec3 entityCenter = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);

            if (target instanceof GModFigureEntity figure) {
                figure.setGrabbed(false);
                if (!figure.getAppearance().frozen()) {
                    figure.setPhysicsActive(true);
                }
                float radius = Math.max(0.35f, figure.getPhysicsProfile().radius());
                Vector3f angVel = GravityGunPhysics.computeReleaseAngularVelocity(
                        player.getEyePosition(), entityCenter, launchVel, radius);
                figure.launchWithRigidBodyVelocity(launchVel, angVel);
            } else if (MobRagdollManager.isRagdollSupported(target) && target instanceof Mob mob) {
                float radius = Math.max(0.35f, Math.max(mob.getBbWidth(), mob.getBbHeight()) * 0.5f);
                Vector3f angVel = GravityGunPhysics.computeReleaseAngularVelocity(
                        player.getEyePosition(), entityCenter, launchVel, radius);
                MobRagdollManager.onReleased(mob, launchVel, angVel);
            } else {
                target.setNoGravity(entry.previousNoGravity());
                target.setDeltaMovement(launchVel);
                target.hurtMarked = true;
            }

            double launchSpeed = launchVel.length();
            if (launchSpeed >= GravityGunPhysics.CATAPULT_EFFECT_SPEED) {
                ServerLevel level = player.serverLevel();
                float pitch = 0.85f + 0.35f * Mth.clamp((float) (launchSpeed / 3.0), 0.0f, 1.0f);
                level.playSound(null, entityCenter.x, entityCenter.y, entityCenter.z,
                        SoundEvents.WIND_CHARGE_THROW, SoundSource.PLAYERS, 0.65f, pitch);
                level.sendParticles(ParticleTypes.CLOUD, entityCenter.x, entityCenter.y, entityCenter.z,
                        8, 0.18, 0.18, 0.18, 0.06);
                level.sendParticles(ParticleTypes.ELECTRIC_SPARK, entityCenter.x, entityCenter.y, entityCenter.z,
                        6, 0.15, 0.15, 0.15, 0.12);
                playSound = false;
            }
        }
        if (playSound) {
            player.serverLevel().playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.BEACON_DEACTIVATE, SoundSource.PLAYERS, 0.4f, 1.35f);
        }
    }

    /**
     * Launches the currently held entity (or short-range aimed entity) forward with velocity.
     */
    public static void punt(ServerPlayer player) {
        if (player == null) {
            return;
        }
        Entity target = null;
        HeldEntry held = HELD_ENTITIES.remove(player.getUUID());
        if (held != null) {
            ModNetworking.broadcastGravityBeam(player, -1, 0.0f);
            target = resolveEntity(player.server, held);
        } else {
            target = findTargetEntity(player, SHORT_PUNT_RANGE);
            if (target != null) {
                releaseEntityIfHeldByAny(target.getUUID(), player.server);
            }
        }
        if (target == null || target.isRemoved()) {
            return;
        }

        Vec3 launch = player.getLookAngle().normalize().scale(PUNT_SPEED).add(0.0, 0.22, 0.0);
        if (target instanceof GModFigureEntity figure) {
            figure.setGrabbed(false);
            if (figure.getAppearance().frozen()) {
                figure.setAppearance(figure.getAppearance().withFrozen(false));
            }
            figure.setPhysicsActive(true);
            Vec3 entityCenter = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
            float radius = Math.max(0.35f, figure.getPhysicsProfile().radius());
            Vector3f puntSpin = GravityGunPhysics.computeReleaseAngularVelocity(
                    player.getEyePosition(), entityCenter, launch, radius);
            Vec3 right = player.getLookAngle().cross(new Vec3(0.0, 1.0, 0.0));
            if (right.lengthSqr() > 1.0e-5) {
                right = right.normalize();
                puntSpin.add((float) (right.x * 5.0), (float) (right.y * 5.0), (float) (right.z * 5.0));
            }
            figure.launchWithRigidBodyVelocity(launch, puntSpin);
        } else if (MobRagdollManager.isRagdollSupported(target) && target instanceof Mob mob) {
            Vec3 entityCenter = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
            float radius = Math.max(0.35f, Math.max(mob.getBbWidth(), mob.getBbHeight()) * 0.5f);
            Vector3f puntSpin = GravityGunPhysics.computeReleaseAngularVelocity(
                    player.getEyePosition(), entityCenter, launch, radius);
            Vec3 right = player.getLookAngle().cross(new Vec3(0.0, 1.0, 0.0));
            if (right.lengthSqr() > 1.0e-5) {
                right = right.normalize();
                puntSpin.add((float) (right.x * 5.0), (float) (right.y * 5.0), (float) (right.z * 5.0));
            }
            MobRagdollManager.onPunted(mob, launch, puntSpin);
        } else {
            target.setNoGravity(false);
            target.setDeltaMovement(launch);
            target.hurtMarked = true;
            target.fallDistance = 0.0f;
        }

        ServerLevel level = player.serverLevel();
        double cy = target.getY() + target.getBbHeight() * 0.5;
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, target.getX(), cy, target.getZ(),
                12, 0.2, 0.25, 0.2, 0.15);
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.TRIDENT_THROW.value(), SoundSource.PLAYERS, 0.75f, 0.85f);
    }

    /**
     * Freezes the currently held entity in place (setting {@code frozen = true} on {@link GModFigureEntity}) and releases it.
     */
    public static void freezeAndRelease(ServerPlayer player) {
        if (player == null) {
            return;
        }
        HeldEntry entry = HELD_ENTITIES.remove(player.getUUID());
        ModNetworking.broadcastGravityBeam(player, -1, 0.0f);
        if (entry == null) {
            return;
        }
        Entity target = resolveEntity(player.server, entry);
        if (target != null && !target.isRemoved()) {
            target.setDeltaMovement(Vec3.ZERO);
            target.hurtMarked = true;
            if (target instanceof GModFigureEntity figure) {
                figure.setGrabbed(false);
                figure.setPhysicsActive(false);
                figure.stopMotion();
                figure.setAppearance(figure.getAppearance().withFrozen(true));
            } else if (MobRagdollManager.isRagdollSupported(target) && target instanceof Mob mob) {
                MobRagdollManager.onReleased(mob, Vec3.ZERO, new Vector3f());
            } else {
                target.setNoGravity(entry.previousNoGravity());
            }
            ServerLevel level = player.serverLevel();
            double cy = target.getY() + target.getBbHeight() * 0.5;
            level.sendParticles(ParticleTypes.SNOWFLAKE, target.getX(), cy, target.getZ(),
                    10, 0.2, 0.3, 0.2, 0.02);
            level.playSound(null, target.getX(), cy, target.getZ(),
                    SoundEvents.GLASS_PLACE, SoundSource.PLAYERS, 0.7f, 1.45f);
        }
    }

    /**
     * Adjusts the held entity's distance along the player's gaze and broadcasts updated beam distance.
     */
    public static void adjustDistance(ServerPlayer player, float scrollDelta) {
        if (player == null || !Float.isFinite(scrollDelta) || scrollDelta == 0.0f) {
            return;
        }
        HeldEntry updated = HELD_ENTITIES.computeIfPresent(player.getUUID(), (uuid, entry) -> {
            float nextDist = clampHoldDistance(entry.holdDistance() + scrollDelta * 0.75f);
            return new HeldEntry(entry.entityUuid(), entry.entityId(), nextDist, entry.dimension(),
                    entry.previousNoGravity(), entry.tracker(), entry.mass());
        });
        if (updated != null) {
            ModNetworking.broadcastGravityBeam(player, updated.entityId(), updated.holdDistance());
        }
    }

    /**
     * Rotates the currently held entity's yaw.
     */
    public static void rotateHeldYaw(ServerPlayer player, float scrollDelta) {
        if (player == null || !Float.isFinite(scrollDelta) || scrollDelta == 0.0f) {
            return;
        }
        HeldEntry entry = HELD_ENTITIES.get(player.getUUID());
        if (entry == null) {
            return;
        }
        Entity target = resolveEntity(player.server, entry);
        if (target == null || target.isRemoved()) {
            return;
        }
        float deltaDeg = scrollDelta * 15.0f;
        if (target instanceof GModFigureEntity figure) {
            figure.rotateAroundWorldY((float) Math.toRadians(-deltaDeg));
        } else if (MobRagdollManager.isRagdollSupported(target) && target instanceof Mob mob) {
            MobRagdollManager.rotateHeldAroundWorldY(mob, (float) Math.toRadians(-deltaDeg));
        } else {
            float nextYaw = Mth.wrapDegrees(target.getYRot() + deltaDeg);
            target.setYRot(nextYaw);
            target.setYHeadRot(nextYaw);
        }
    }

    /**
     * Records a spawned {@link GModFigureEntity} in the player's LIFO undo stack (capped at {@link #MAX_UNDO_HISTORY}).
     */
    public static void recordSpawn(ServerPlayer player, GModFigureEntity figure) {
        if (player == null || figure == null) {
            return;
        }
        if (figure.getOwnerUuid() == null) {
            figure.setOwnerUuid(player.getUUID());
        }
        recordSpawnUuid(player.getUUID(), figure.getUUID());
    }

    /**
     * Pure UUID-level spawn recording helper (unit-testable without a server instance).
     */
    public static void recordSpawnUuid(UUID playerId, UUID entityUuid) {
        if (playerId == null || entityUuid == null) {
            return;
        }
        Deque<UUID> deque = SPAWN_HISTORY.computeIfAbsent(playerId, k -> new ArrayDeque<>());
        synchronized (deque) {
            deque.addFirst(entityUuid);
            while (deque.size() > MAX_UNDO_HISTORY) {
                deque.removeLast();
            }
        }
    }

    /**
     * Pops the most recently recorded entity UUID for {@code playerId}, or {@code null} if empty.
     */
    public static @Nullable UUID popLastSpawnUuid(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        Deque<UUID> deque = SPAWN_HISTORY.get(playerId);
        if (deque == null) {
            return null;
        }
        synchronized (deque) {
            return deque.pollFirst();
        }
    }

    /**
     * Clears all per-player undo history (useful for tests/cleanup).
     */
    public static void clearHistory() {
        SPAWN_HISTORY.clear();
        HELD_ENTITIES.clear();
    }

    /**
     * Undoes the most recently spawned {@link GModFigureEntity} for {@code player} that is still alive.
     */
    public static boolean undoLastSpawn(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        while (true) {
            UUID candidateUuid = popLastSpawnUuid(player.getUUID());
            if (candidateUuid == null) {
                player.displayClientMessage(Component.translatable("command.gmodmodels.undo.empty"), true);
                return false;
            }
            Entity found = findEntityAcrossLevels(player.server, candidateUuid);
            if (found instanceof GModFigureEntity figure && !figure.isRemoved()) {
                releaseEntityIfHeldByAny(figure.getUUID(), player.server);
                figure.despawnWithEffect();
                player.displayClientMessage(Component.translatable("command.gmodmodels.undo.success"), true);
                return true;
            }
        }
    }

    /**
     * Despawns either the currently held {@link GModFigureEntity} or the aimed {@link GModFigureEntity}.
     */
    public static boolean despawnTargetedOrHeld(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        GModFigureEntity targetFigure = null;
        HeldEntry held = HELD_ENTITIES.get(player.getUUID());
        if (held != null) {
            Entity heldEntity = resolveEntity(player.server, held);
            if (heldEntity instanceof GModFigureEntity figure && !figure.isRemoved()) {
                targetFigure = figure;
            }
        }
        if (targetFigure == null) {
            Entity aimed = findTargetEntity(player, MAX_GRAB_RANGE, true);
            if (aimed instanceof GModFigureEntity figure && !figure.isRemoved()) {
                targetFigure = figure;
            }
        }
        if (targetFigure == null) {
            player.displayClientMessage(Component.translatable("command.gmodmodels.despawn.none"), true);
            return false;
        }
        releaseEntityIfHeldByAny(targetFigure.getUUID(), player.server);
        targetFigure.despawnWithEffect();
        player.displayClientMessage(Component.translatable("command.gmodmodels.despawn.target"), true);
        return true;
    }

    /**
     * Despawns matching {@link GModFigureEntity} instances in {@code player}'s current dimension.
     *
     * @param allInDimension if {@code true} (and {@code radius <= 0}), removes all figures in the dimension;
     *                       otherwise removes only figures owned by {@code player}.
     * @param radius         if {@code > 0}, removes all figures within {@code radius} blocks of {@code player}.
     * @return number of figures removed.
     */
    public static int despawnFigures(ServerPlayer player, boolean allInDimension, double radius) {
        if (player == null) {
            return 0;
        }
        ServerLevel level = player.serverLevel();
        List<GModFigureEntity> toRemove = new ArrayList<>();
        double radiusSqr = radius > 0.0 ? radius * radius : -1.0;

        for (Entity entity : level.getAllEntities()) {
            if (!(entity instanceof GModFigureEntity figure) || figure.isRemoved()) {
                continue;
            }
            if (radiusSqr > 0.0) {
                if (figure.distanceToSqr(player) <= radiusSqr) {
                    toRemove.add(figure);
                }
            } else if (allInDimension || player.getUUID().equals(figure.getOwnerUuid())) {
                toRemove.add(figure);
            }
        }

        for (GModFigureEntity figure : toRemove) {
            releaseEntityIfHeldByAny(figure.getUUID(), player.server);
            figure.despawnWithEffect();
        }

        player.displayClientMessage(
                Component.translatable("command.gmodmodels.despawn.count", toRemove.size()),
                true
        );
        return toRemove.size();
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (HELD_ENTITIES.isEmpty()) {
            return;
        }
        MinecraftServer server = event.getServer();
        for (Map.Entry<UUID, HeldEntry> mapEntry : List.copyOf(HELD_ENTITIES.entrySet())) {
            UUID holderUuid = mapEntry.getKey();
            HeldEntry entry = mapEntry.getValue();
            ServerPlayer holder = server.getPlayerList().getPlayer(holderUuid);
            if (holder == null || !holder.isAlive()
                    || !(holder.getMainHandItem().getItem() instanceof GModGravityGunItem)
                    || !holder.serverLevel().dimension().equals(entry.dimension())) {
                if (holder != null) {
                    release(holder, false);
                } else {
                    HELD_ENTITIES.remove(holderUuid);
                    Entity target = findEntityAcrossLevels(server, entry.entityUuid());
                    restoreReleasedState(target, entry.previousNoGravity());
                }
                continue;
            }

            Entity target = holder.serverLevel().getEntity(entry.entityId());
            if (target == null || !target.isAlive() || target.isRemoved()) {
                HELD_ENTITIES.remove(holderUuid);
                ModNetworking.broadcastGravityBeam(holder, -1, 0.0f);
                continue;
            }

            Vec3 before = target.position();
            Vec3 desiredFeet = GravityGunPhysics.computeHoldTargetFeet(
                    holder.level(), holder, target, entry.holdDistance(), 1.0f);
            float mass = (target instanceof GModFigureEntity fig) ? fig.getPhysicsProfile().mass() : entry.mass();
            Vec3 step = entry.tracker().stepSpring(before, desiredFeet, mass);

            target.setDeltaMovement(step);
            target.move(MoverType.SELF, step);
            Vec3 actual = target.position().subtract(before);
            entry.tracker().recordAchievedStep(actual, desiredFeet);
            target.fallDistance = 0.0f;

            if (target instanceof GModFigureEntity figure) {
                figure.applyHeldSwingResponse(step, entry.tracker().getLastSpringStretch());
            } else if (MobRagdollManager.isRagdollSupported(target) && target instanceof Mob mob) {
                MobRagdollManager.onHeldTick(mob, step, entry.tracker().getLastSpringStretch());
            }
            if (step.subtract(actual).length() > 0.45 && before.distanceToSqr(target.position()) < 0.04) {
                holder.serverLevel().playSound(null, target.getX(), target.getY(), target.getZ(),
                        SoundEvents.WOOD_HIT, SoundSource.PLAYERS, 0.35f, 0.9f);
            }
            if (target instanceof LivingEntity living) {
                living.xxa = 0.0f;
                living.zza = 0.0f;
                living.yya = 0.0f;
            }
        }
    }

    @SubscribeEvent
    public static void onAttackEntity(AttackEntityEvent event) {
        if (event.getEntity() instanceof ServerPlayer player
                && player.getMainHandItem().getItem() instanceof GModGravityGunItem) {
            event.setCanceled(true);
            punt(player);
        }
    }

    @SubscribeEvent
    public static void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        if (!event.getLevel().isClientSide()
                && event.getAction() == PlayerInteractEvent.LeftClickBlock.Action.START
                && event.getEntity() instanceof ServerPlayer player
                && player.getMainHandItem().getItem() instanceof GModGravityGunItem
                && isHolding(player)) {
            event.setCanceled(true);
            punt(player);
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            release(player, false);
            SPAWN_HISTORY.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            release(player, false);
        } else if (event.getEntity().level() instanceof ServerLevel serverLevel) {
            releaseEntityIfHeldByAny(event.getEntity().getUUID(), serverLevel.getServer());
        }
    }

    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            release(player, false);
        }
    }

    private static void releaseEntityIfHeldByAny(UUID entityUuid, MinecraftServer server) {
        for (Map.Entry<UUID, HeldEntry> entry : List.copyOf(HELD_ENTITIES.entrySet())) {
            if (entry.getValue().entityUuid().equals(entityUuid)) {
                ServerPlayer holder = server.getPlayerList().getPlayer(entry.getKey());
                if (holder != null) {
                    release(holder, false);
                } else {
                    HELD_ENTITIES.remove(entry.getKey());
                    Entity target = findEntityAcrossLevels(server, entityUuid);
                    restoreReleasedState(target, entry.getValue().previousNoGravity());
                }
            }
        }
    }

    private static void restoreReleasedState(@Nullable Entity target, boolean previousNoGravity) {
        if (target == null || target.isRemoved()) {
            return;
        }
        if (target instanceof GModFigureEntity figure) {
            figure.setGrabbed(false);
            if (!figure.getAppearance().frozen()) {
                figure.setPhysicsActive(true);
            }
        } else if (MobRagdollManager.isRagdollSupported(target) && target instanceof Mob mob) {
            MobRagdollManager.onReleased(mob, Vec3.ZERO, new Vector3f());
        } else {
            target.setNoGravity(previousNoGravity);
        }
    }

    private static @Nullable Entity resolveEntity(MinecraftServer server, HeldEntry entry) {
        ServerLevel level = server.getLevel(entry.dimension());
        if (level != null) {
            Entity byId = level.getEntity(entry.entityId());
            if (byId != null && byId.getUUID().equals(entry.entityUuid())) {
                return byId;
            }
        }
        return findEntityAcrossLevels(server, entry.entityUuid());
    }

    private static @Nullable Entity findEntityAcrossLevels(MinecraftServer server, UUID entityUuid) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(entityUuid);
            if (entity != null) {
                return entity;
            }
        }
        return null;
    }
}
