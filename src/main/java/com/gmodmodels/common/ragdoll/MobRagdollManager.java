package com.gmodmodels.common.ragdoll;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.physics.MinecraftVoxelCollider;
import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.common.physics.PhysicsShapeType;
import com.gmodmodels.common.physics.RigidBodyPhysicsEngine;
import com.gmodmodels.common.physics.RigidBodyState;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side 3D rigid-body ragdoll physics manager for Minecraft {@link Mob} entities grabbed or
 * punted by the Gravity Gun.
 *
 * <p>Lifecycle:
 * <ol>
 *   <li><b>HELD</b>: AI and vanilla gravity suspended; mob swings dynamically with Gravity Gun motion.</li>
 *   <li><b>TUMBLING</b>: Full 3D {@link RigidBodyPhysicsEngine} simulation (bouncing, rolling, voxel collisions,
 *       zero fall damage, walk-in bumps).</li>
 *   <li><b>RECOVERING</b>: After resting still on the ground for {@value #STILL_GROUND_TICKS_TO_RECOVER} ticks (2.5s),
 *       smoothly rights itself back to upright over {@value #RECOVERY_DURATION_TICKS} ticks (0.5s), then restores
 *       normal Minecraft AI and physics with a brief fall-immunity grace period.</li>
 * </ol>
 *
 * <p>100% dedicated-server safe (zero client or LWJGL dependencies).
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class MobRagdollManager {
    private static final String PERSISTED_STATE = "gmodmodels:ragdoll";
    /** Resting still on ground for 2.5s (50 ticks) before standing back up. */
    public static final int STILL_GROUND_TICKS_TO_RECOVER = 50;
    /** Smooth stand-up animation duration (0.5s = 10 ticks). */
    public static final int RECOVERY_DURATION_TICKS = 10;
    /** Post-stand-up fall damage immunity grace ticks. */
    public static final int FALL_IMMUNITY_GRACE_TICKS = 15;
    /** Calm-in-water recovery threshold (3.0s = 60 ticks). */
    public static final int CALM_WATER_TICKS_TO_RECOVER = 60;
    /** Safety fallback if wedged in a non-grounded corner with near-zero velocity (4.0s = 80 ticks). */
    public static final int WEDGED_STILL_TICKS_TO_RECOVER = 80;

    public enum Phase {
        HELD,
        TUMBLING,
        RECOVERING
    }

    private static final class RagdollEntry {
        final UUID entityUuid;
        final int entityId;
        final ResourceKey<Level> dimension;
        final PhysicsShapeProfile profile;
        final RigidBodyState bodyState = new RigidBodyState();
        final boolean previousNoAi;
        final boolean previousNoGravity;

        Phase phase = Phase.HELD;
        final RagdollRestTimer rest = new RagdollRestTimer();
        int recoveryTicks;
        int impactSoundCooldown;
        int bumpSoundCooldown;
        boolean restingSynced;

        final Quaternionf recoveryStartOrientation = new Quaternionf();
        final Quaternionf recoveryTargetOrientation = new Quaternionf();
        float recoveryTargetYaw;
        double recoveryStartX;
        double recoveryStartY;
        double recoveryStartZ;
        double recoveryTargetX;
        double recoveryTargetY;
        double recoveryTargetZ;

        RagdollEntry(
                Mob mob,
                ResourceKey<Level> dimension,
                PhysicsShapeProfile profile,
                boolean previousNoAi,
                boolean previousNoGravity
        ) {
            this.entityUuid = mob.getUUID();
            this.entityId = mob.getId();
            this.dimension = dimension;
            this.profile = profile;
            this.previousNoAi = previousNoAi;
            this.previousNoGravity = previousNoGravity;

            float yaw = Float.isFinite(mob.yBodyRot) ? mob.yBodyRot : mob.getYRot();
            this.bodyState.orientation.set(new Quaternionf().rotateY((float) Math.toRadians(-yaw))).normalize();
            float supportDown = profile.supportDownY(this.bodyState.orientation);
            this.bodyState.comPosition.set(mob.getX(), mob.getY() + supportDown, mob.getZ());
        }
    }

    private static final ConcurrentHashMap<UUID, RagdollEntry> ACTIVE_RAGDOLLS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> FALL_IMMUNITY_UNTIL_TICK = new ConcurrentHashMap<>();
    private static volatile long serverTickCounter = 0L;

    private MobRagdollManager() {
    }

    // Vanilla saves NoAI and NoGravity even when a chunk unloads in the middle of a throw.
    // Keep the original flags with the mob so a later recovery can always restore them.
    private static void rememberMob(Mob mob, RagdollEntry entry) {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("NoAI", entry.previousNoAi);
        tag.putBoolean("NoGravity", entry.previousNoGravity);
        Quaternionf q = entry.bodyState.orientation;
        tag.putFloat("X", q.x);
        tag.putFloat("Y", q.y);
        tag.putFloat("Z", q.z);
        tag.putFloat("W", q.w);
        mob.getPersistentData().put(PERSISTED_STATE, tag);
    }

    @SubscribeEvent
    public static void onMobLoaded(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getEntity() instanceof Mob mob)
                || (!event.loadedFromDisk() && !mob.isNoAi()) || !isRagdollSupported(mob)
                || !mob.getPersistentData().contains(PERSISTED_STATE, Tag.TAG_COMPOUND)) {
            return;
        }
        CompoundTag tag = mob.getPersistentData().getCompound(PERSISTED_STATE);
        RagdollEntry entry = new RagdollEntry(mob, level.dimension(), buildProfileForMob(mob),
                tag.getBoolean("NoAI"), tag.getBoolean("NoGravity"));
        Quaternionf q = new Quaternionf(tag.getFloat("X"), tag.getFloat("Y"), tag.getFloat("Z"), tag.getFloat("W"));
        if (Float.isFinite(q.lengthSquared()) && q.lengthSquared() > 1e-8f) {
            entry.bodyState.orientation.set(q).normalize();
        }
        Vec3 v = mob.getDeltaMovement();
        entry.bodyState.linearVelocity.set(v.x * 20, v.y * 20, v.z * 20);
        entry.phase = Phase.TUMBLING;
        mob.setNoGravity(true);
        mob.setNoAi(true);
        ACTIVE_RAGDOLLS.put(mob.getUUID(), entry);
    }

    /**
     * Returns {@code true} if {@code entity} should enter 3D ragdoll physics when grabbed/punted.
     */
    public static boolean isRagdollSupported(@Nullable Entity entity) {
        return entity instanceof Mob
                && !(entity instanceof EnderDragon)
                && !(entity instanceof WitherBoss);
    }

    public static boolean isRagdolled(@Nullable Entity entity) {
        return entity != null && ACTIVE_RAGDOLLS.containsKey(entity.getUUID());
    }

    public static boolean isFallImmune(@Nullable Entity entity) {
        if (entity == null) {
            return false;
        }
        UUID uuid = entity.getUUID();
        if (ACTIVE_RAGDOLLS.containsKey(uuid)) {
            return true;
        }
        Long until = FALL_IMMUNITY_UNTIL_TICK.get(uuid);
        return until != null && serverTickCounter <= until;
    }

    /**
     * Builds a physically proportioned 3D rigid-body shape profile for a Minecraft mob from its
     * hitbox dimensions.
     */
    public static PhysicsShapeProfile buildProfileForEntity(float bbWidth, float bbHeight, boolean isSlimeLike) {
        float w = Float.isFinite(bbWidth) ? Mth.clamp(bbWidth, 0.30f, 3.5f) : 0.6f;
        float h = Float.isFinite(bbHeight) ? Mth.clamp(bbHeight, 0.30f, 4.0f) : 1.8f;
        Vector3f center = new Vector3f(0.0f, h * 0.5f, 0.0f);

        if (isSlimeLike) {
            float half = Math.max(w, h) * 0.48f;
            return PhysicsShapeProfile.createBox(center, new Vector3f(half, half, half), 0.35f);
        }
        if (h >= w * 1.75f) {
            // Bipeds / tall mobs (Villager, Zombie, Skeleton, Creeper, Iron Golem, Enderman, etc.)
            return PhysicsShapeProfile.createHumanoid(center, new Vector3f(w * 0.46f, h * 0.5f, w * 0.38f));
        }
        // Quadrupeds / compact mobs (Cow, Pig, Sheep, Wolf, Horse, Chicken, Spider, etc.)
        float hx = w * 0.46f;
        float hy = h * 0.48f;
        float hz = Math.max(w * 0.50f, h * 0.42f);
        return PhysicsShapeProfile.createBox(center, new Vector3f(hx, hy, hz), 0.0f);
    }

    public static PhysicsShapeProfile buildProfileForMob(Mob mob) {
        return buildProfileForEntity(mob.getBbWidth(), mob.getBbHeight(), mob instanceof Slime);
    }

    public static float estimateMass(@Nullable Entity entity) {
        if (entity instanceof Mob mob) {
            RagdollEntry existing = ACTIVE_RAGDOLLS.get(mob.getUUID());
            if (existing != null) {
                return existing.profile.mass();
            }
            return buildProfileForMob(mob).mass();
        }
        return 4.0f;
    }

    /**
     * Puts {@code mob} into {@link Phase#HELD} ragdoll state when grabbed by the Gravity Gun.
     */
    public static void onGrabbed(Mob mob, @Nullable ServerPlayer holder) {
        if (mob == null || mob.level().isClientSide() || !isRagdollSupported(mob)) {
            return;
        }
        ResourceKey<Level> dim = mob.level().dimension();
        RagdollEntry entry = ACTIVE_RAGDOLLS.get(mob.getUUID());
        if (entry == null) {
            PhysicsShapeProfile profile = buildProfileForMob(mob);
            entry = new RagdollEntry(mob, dim, profile, mob.isNoAi(), mob.isNoGravity());
            ACTIVE_RAGDOLLS.put(mob.getUUID(), entry);
        }

        entry.phase = Phase.HELD;
        entry.rest.reset();
        entry.recoveryTicks = 0;
        entry.restingSynced = false;
        entry.bodyState.sleepTicks = 0;
        entry.bodyState.resetVelocity();

        rememberMob(mob, entry);
        mob.setNoAi(true);
        mob.setNoGravity(true);
        mob.fallDistance = 0.0f;
        mob.getNavigation().stop();
        mob.setDeltaMovement(Vec3.ZERO);

        syncEntryToTrackers(mob, entry, true);
    }

    /**
     * Updates held ragdoll orientation & syncs state while suspended by the Gravity Gun.
     */
    public static void onHeldTick(Mob mob, Vec3 step, Vec3 springStretch) {
        if (mob == null || mob.level().isClientSide()) {
            return;
        }
        RagdollEntry entry = ACTIVE_RAGDOLLS.get(mob.getUUID());
        if (entry == null) {
            return;
        }
        entry.phase = Phase.HELD;
        mob.fallDistance = 0.0f;

        // Pendulum tilt & lively swing response when shaken/dragged (matches GModFigureEntity feel + vertical pitch!)
        double sx = (step != null ? step.x * 0.55 : 0.0) + (springStretch != null ? springStretch.x * 0.40 : 0.0);
        double sy = (step != null ? step.y * 0.45 : 0.0) + (springStretch != null ? springStretch.y * 0.35 : 0.0);
        double sz = (step != null ? step.z * 0.55 : 0.0) + (springStretch != null ? springStretch.z * 0.40 : 0.0);

        Vector3f tiltAxis = new Vector3f((float) (sz + sy * 0.35), 0.0f, (float) (-sx));
        entry.bodyState.angularVelocity.mul(0.84f);
        entry.bodyState.angularVelocity.add(tiltAxis.mul(2.4f));
        float maxHeldSpin = 11.0f;
        if (entry.bodyState.angularVelocity.lengthSquared() > maxHeldSpin * maxHeldSpin) {
            entry.bodyState.angularVelocity.normalize().mul(maxHeldSpin);
        }
        float spinSpeed = entry.bodyState.angularVelocity.length();
        if (spinSpeed > 1.0e-4f) {
            Vector3f axis = new Vector3f(entry.bodyState.angularVelocity).div(spinSpeed);
            entry.bodyState.orientation.premul(new Quaternionf().fromAxisAngleRad(axis, spinSpeed * 0.05f)).normalize();
        }

        float supportDown = entry.profile.supportDownY(entry.bodyState.orientation);
        entry.bodyState.comPosition.set(mob.getX(), mob.getY() + supportDown, mob.getZ());
        if (step != null) {
            entry.bodyState.linearVelocity.set(step.x * 20.0, step.y * 20.0, step.z * 20.0);
        }

        float derivedYaw = deriveYawFromOrientation(entry.bodyState.orientation);
        mob.setYRot(derivedYaw);
        mob.yBodyRot = derivedYaw;
        mob.yHeadRot = derivedYaw;

        syncEntryToTrackers(mob, entry, true);
    }

    /**
     * Rotates a held ragdolled mob around the world vertical axis (Shift + Scroll).
     */
    public static void rotateHeldAroundWorldY(Mob mob, float deltaRad) {
        if (mob == null || !Float.isFinite(deltaRad) || Math.abs(deltaRad) < 1.0e-6f) {
            return;
        }
        RagdollEntry entry = ACTIVE_RAGDOLLS.get(mob.getUUID());
        if (entry == null) {
            return;
        }
        entry.bodyState.orientation.premul(new Quaternionf().rotateY(deltaRad)).normalize();
        float derivedYaw = deriveYawFromOrientation(entry.bodyState.orientation);
        mob.setYRot(derivedYaw);
        mob.yBodyRot = derivedYaw;
        mob.yHeadRot = derivedYaw;
        syncEntryToTrackers(mob, entry, true);
    }

    /**
     * Releases a held ragdolled mob into free 3D tumbling rigid-body physics with catapult velocity & spin.
     */
    public static void onReleased(Mob mob, Vec3 launchVelPerTick, Vector3f angVelRadPerSec) {
        if (mob == null || mob.level().isClientSide() || !isRagdollSupported(mob)) {
            return;
        }
        RagdollEntry entry = ACTIVE_RAGDOLLS.get(mob.getUUID());
        if (entry == null) {
            onGrabbed(mob, null);
            entry = ACTIVE_RAGDOLLS.get(mob.getUUID());
            if (entry == null) {
                return;
            }
        }
        launchIntoTumbling(mob, entry, launchVelPerTick, angVelRadPerSec);
    }

    /**
     * Punts any supported mob (held or freshly aimed) into tumbling 3D ragdoll physics.
     */
    public static void onPunted(Mob mob, Vec3 launchVelPerTick, Vector3f angVelRadPerSec) {
        if (mob == null || mob.level().isClientSide() || !isRagdollSupported(mob)) {
            return;
        }
        RagdollEntry entry = ACTIVE_RAGDOLLS.get(mob.getUUID());
        if (entry == null) {
            PhysicsShapeProfile profile = buildProfileForMob(mob);
            entry = new RagdollEntry(mob, mob.level().dimension(), profile, mob.isNoAi(), mob.isNoGravity());
            ACTIVE_RAGDOLLS.put(mob.getUUID(), entry);
            mob.setNoAi(true);
            mob.setNoGravity(true);
            mob.getNavigation().stop();
        }
        launchIntoTumbling(mob, entry, launchVelPerTick, angVelRadPerSec);
    }

    /**
     * Replays active ragdoll state to a newly tracking player (multiplayer sync).
     */
    public static void replayToTracker(Entity target, ServerPlayer tracker) {
        if (target == null || tracker == null) {
            return;
        }
        RagdollEntry entry = ACTIVE_RAGDOLLS.get(target.getUUID());
        if (entry == null) {
            return;
        }
        ModNetworking.sendMobRagdollToPlayer(tracker, buildSyncPayload(entry, true));
    }

    /**
     * Computes upright target orientation preserving the mob's current horizontal facing direction.
     */
    public static Quaternionf computeUprightTargetOrientation(Quaternionf currentOrientation) {
        float yawDeg = deriveYawFromOrientation(currentOrientation);
        return new Quaternionf().rotateY((float) Math.toRadians(-yawDeg)).normalize();
    }

    /**
     * Derives Minecraft yaw (degrees) from a world-space rigid-body orientation quaternion.
     */
    public static float deriveYawFromOrientation(@Nullable Quaternionf orientation) {
        if (orientation == null) {
            return 0.0f;
        }
        Vector3f fwd = orientation.transform(new Vector3f(0.0f, 0.0f, 1.0f));
        float horizSq = fwd.x * fwd.x + fwd.z * fwd.z;
        if (horizSq < 1.0e-4f) {
            // Lying face-up/face-down -> fall back to local up projected horizontally
            Vector3f up = orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
            if (up.x * up.x + up.z * up.z > 1.0e-4f) {
                return Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-up.x, up.z)));
            }
            return 0.0f;
        }
        return Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-fwd.x, fwd.z)));
    }

    /**
     * Clears all state (for tests / server shutdown).
     */
    public static void clearAll() {
        ACTIVE_RAGDOLLS.clear();
        FALL_IMMUNITY_UNTIL_TICK.clear();
    }

    private static void launchIntoTumbling(Mob mob, RagdollEntry entry, Vec3 launchVelPerTick, Vector3f angVelRadPerSec) {
        Vec3 v = launchVelPerTick != null ? launchVelPerTick : Vec3.ZERO;
        Vector3f w = angVelRadPerSec != null ? new Vector3f(angVelRadPerSec) : new Vector3f();

        applyLaunchTilt(entry.bodyState.orientation, w, mob.getId());
        entry.phase = Phase.TUMBLING;
        entry.rest.reset();
        entry.recoveryTicks = 0;
        entry.restingSynced = false;
        entry.bodyState.sleepTicks = 0;
        entry.bodyState.linearVelocity.set(v.x * 20.0, v.y * 20.0, v.z * 20.0);
        entry.bodyState.angularVelocity.set(w);

        float supportDown = entry.profile.supportDownY(entry.bodyState.orientation);
        entry.bodyState.comPosition.set(mob.getX(), mob.getY() + supportDown, mob.getZ());

        rememberMob(mob, entry);
        mob.setNoAi(true);
        mob.setNoGravity(true);
        mob.setDeltaMovement(v);
        mob.fallDistance = 0.0f;
        mob.hurtMarked = true;
        mob.hasImpulse = true;

        syncEntryToTrackers(mob, entry, true);
    }

    /** A gentle release should also tip an upright body. */
    public static void applyLaunchTilt(Quaternionf orientation, Vector3f w, int entityId) {
        Vector3f localUp = orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        if (w.lengthSquared() < 0.35f && localUp.y > 0.75f) {
            float sign = ((entityId & 1) == 0) ? 1.0f : -1.0f;
            w.add(1.6f * sign, 0.25f * sign, 1.1f * sign);
        }
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        serverTickCounter++;
        if (serverTickCounter % 100L == 0L && !FALL_IMMUNITY_UNTIL_TICK.isEmpty()) {
            long now = serverTickCounter;
            FALL_IMMUNITY_UNTIL_TICK.entrySet().removeIf(e -> e.getValue() < now);
        }
        if (ACTIVE_RAGDOLLS.isEmpty()) {
            return;
        }

        MinecraftServer server = event.getServer();
        for (Map.Entry<UUID, RagdollEntry> mapEntry : List.copyOf(ACTIVE_RAGDOLLS.entrySet())) {
            UUID uuid = mapEntry.getKey();
            RagdollEntry entry = mapEntry.getValue();

            ServerLevel level = server.getLevel(entry.dimension);
            Entity found = level != null ? level.getEntity(uuid) : null;
            if (!(found instanceof Mob mob) || mob.isRemoved() || !mob.isAlive()) {
                ACTIVE_RAGDOLLS.remove(uuid);
                continue;
            }

            if (entry.impactSoundCooldown > 0) {
                entry.impactSoundCooldown--;
            }
            if (entry.bumpSoundCooldown > 0) {
                entry.bumpSoundCooldown--;
            }

            mob.fallDistance = 0.0f;
            mob.xxa = 0.0f;
            mob.zza = 0.0f;
            mob.yya = 0.0f;

            switch (entry.phase) {
                case HELD -> {
                    // Driven directly by GravityGunManager.onServerTick -> onHeldTick
                }
                case TUMBLING -> tickTumbling(level, mob, entry);
                case RECOVERING -> {
                    if (RagdollSettings.get(server).mobs()) {
                        tickRecovering(level, mob, entry);
                    } else {
                        launchIntoTumbling(mob, entry, Vec3.ZERO, new Vector3f());
                    }
                }
            }
        }
    }

    private static void tickTumbling(ServerLevel level, Mob mob, RagdollEntry entry) {
        RigidBodyState state = entry.bodyState;
        PhysicsShapeProfile profile = entry.profile;

        // Player walk-in nudge on a ragdolled mob
        applyPlayerBump(level, mob, entry);

        // A disabled recovery can keep many mobs asleep indefinitely. Wake on a bump or loss of support.
        if (entry.restingSynced && !mob.isInWater() && !RagdollSettings.get(level.getServer()).mobs()
                && (mob.tickCount % 4 != 0 || !level.noCollision(mob, mob.getBoundingBox().move(0, -0.06, 0)))) {
            entry.rest.tick(state, true, STILL_GROUND_TICKS_TO_RECOVER);
            return;
        }

        boolean wasInWater = state.inWater;
        state.inWater = mob.isInWater();
        if (!wasInWater && state.inWater && state.linearVelocity.y < -2.0) {
            level.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
                    SoundEvents.GENERIC_SPLASH, SoundSource.NEUTRAL, 0.55f, 1.0f);
        }

        // Sync COM position with current entity feet before stepping
        float supportDown = profile.supportDownY(state.orientation);
        state.comPosition.set(mob.getX(), mob.getY() + supportDown, mob.getZ());
        state.ragdolled = true;

        boolean settled = RigidBodyPhysicsEngine.stepTick(
                state,
                profile,
                new MinecraftVoxelCollider(level, mob)
        );

        float newSupportDown = profile.supportDownY(state.orientation);
        mob.setPos(
                state.comPosition.x,
                state.comPosition.y - newSupportDown,
                state.comPosition.z
        );
        if ((state.grounded || settled) && ensureSafeFloorClearance(level, mob, 0.12)) {
            state.comPosition.set(mob.getX(), mob.getY() + newSupportDown, mob.getZ());
        }
        mob.setDeltaMovement(
                state.linearVelocity.x * 0.05,
                state.linearVelocity.y * 0.05,
                state.linearVelocity.z * 0.05
        );
        mob.setOnGround(state.grounded);
        mob.fallDistance = 0.0f;

        float derivedYaw = deriveYawFromOrientation(state.orientation);
        mob.setYRot(derivedYaw);
        mob.yBodyRot = derivedYaw;
        mob.yHeadRot = derivedYaw;

        if (entry.impactSoundCooldown == 0 && state.maxImpactSpeed > 2.4f) {
            entry.impactSoundCooldown = 4;
            float speedFactor = Mth.clamp((state.maxImpactSpeed - 2.0f) / 14.0f, 0.12f, 1.0f);
            float volume = 0.25f + 0.55f * speedFactor;
            float pitch = 0.85f + 0.30f * (1.0f - speedFactor * 0.4f);
            level.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
                    profile.shapeType() == PhysicsShapeType.HUMANOID ? SoundEvents.WOOL_FALL : SoundEvents.GENERIC_SMALL_FALL,
                    SoundSource.NEUTRAL, volume, pitch);
        }

        if (entry.rest.tick(state, settled, STILL_GROUND_TICKS_TO_RECOVER)
                && RagdollSettings.get(level.getServer()).mobs()) {
            beginRecovery(level, mob, entry);
            return;
        }

        if (!settled) {
            entry.restingSynced = false;
            syncEntryToTrackers(mob, entry, true);
        } else if (!entry.restingSynced) {
            entry.restingSynced = true;
            rememberMob(mob, entry);
            syncEntryToTrackers(mob, entry, true);
        }
    }

    private static void applyPlayerBump(ServerLevel level, Mob mob, RagdollEntry entry) {
        if (entry.bumpSoundCooldown > 0) {
            return;
        }
        List<Player> players = level.getEntitiesOfClass(
                Player.class,
                mob.getBoundingBox().inflate(0.18),
                p -> !p.isSpectator() && p.isAlive()
        );
        for (Player player : players) {
            Vec3 moveDelta = new Vec3(player.getX() - player.xo, 0.0, player.getZ() - player.zo);
            double walkSpeed = Math.max(moveDelta.length(), player.getDeltaMovement().horizontalDistance());
            if (walkSpeed < 0.04) {
                continue;
            }
            Vec3 away = new Vec3(
                    entry.bodyState.comPosition.x - player.getX(),
                    0.0,
                    entry.bodyState.comPosition.z - player.getZ()
            );
            Vec3 dir = away.lengthSqr() > 1.0e-5 ? away.normalize() : moveDelta.normalize();
            double bumpSpeed = Math.min(5.0, walkSpeed * 14.0 + 1.0);
            double relY = (player.getY() + player.getBbHeight() * 0.45) - entry.bodyState.comPosition.y;
            RigidBodyPhysicsEngine.applyBumpImpulse(entry.bodyState, entry.profile, dir, bumpSpeed, relY);
            entry.rest.reset();
            entry.restingSynced = false;
            entry.bumpSoundCooldown = 10;
            level.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
                    SoundEvents.WOOL_FALL, SoundSource.NEUTRAL, 0.30f, 1.05f);
            break;
        }
    }

    /**
     * Resolves a safe standing {@code minY} for {@code mobBox} above overlapping floor/slab/ledge
     * collision boxes (clearing sub-millimeter rigid-body penetration slop so Minecraft's
     * {@code Shapes.collide} never drops the entity through top blocks), while guarding against
     * pushing the mob's head into a low ceiling.
     */
    public static double resolveSafeStandingY(
            @Nullable AABB mobBox,
            @Nullable Iterable<AABB> solidBoxes,
            double maxStepUp
    ) {
        if (mobBox == null || solidBoxes == null) {
            return mobBox != null ? mobBox.minY : 0.0;
        }
        double safeStep = Double.isFinite(maxStepUp) && maxStepUp > 0.0 ? maxStepUp : 0.0;
        double mobHeight = Math.max(0.01, mobBox.maxY - mobBox.minY);
        double bestY = mobBox.minY;

        for (AABB box : solidBoxes) {
            if (box == null) {
                continue;
            }
            if (box.maxX <= mobBox.minX + 1.0e-5 || box.minX >= mobBox.maxX - 1.0e-5
                    || box.maxZ <= mobBox.minZ + 1.0e-5 || box.minZ >= mobBox.maxZ - 1.0e-5) {
                continue;
            }
            if (box.maxY <= mobBox.minY - 1.0e-4 || box.minY >= mobBox.maxY - 1.0e-4) {
                continue;
            }
            if (box.maxY <= mobBox.minY + safeStep) {
                bestY = Math.max(bestY, box.maxY + 0.001);
            }
        }

        if (bestY <= mobBox.minY) {
            return mobBox.minY;
        }

        AABB lifted = mobBox.move(0.0, bestY - mobBox.minY, 0.0);
        if (!hasCeilingCollision(lifted, bestY, solidBoxes)) {
            return bestY;
        }

        // Ceiling blocked full step-up: fall back to floor-slop boxes only (<= 0.15) and clamp below ceiling
        double slopStep = Math.min(safeStep, 0.15);
        double slopY = mobBox.minY;
        for (AABB box : solidBoxes) {
            if (box == null) {
                continue;
            }
            if (box.maxX <= mobBox.minX + 1.0e-5 || box.minX >= mobBox.maxX - 1.0e-5
                    || box.maxZ <= mobBox.minZ + 1.0e-5 || box.minZ >= mobBox.maxZ - 1.0e-5) {
                continue;
            }
            if (box.maxY <= mobBox.minY - 1.0e-4 || box.minY >= mobBox.maxY - 1.0e-4) {
                continue;
            }
            if (box.maxY <= mobBox.minY + slopStep) {
                slopY = Math.max(slopY, box.maxY + 0.001);
            }
        }
        if (slopY <= mobBox.minY) {
            return mobBox.minY;
        }

        AABB liftedSlop = mobBox.move(0.0, slopY - mobBox.minY, 0.0);
        double maxAllowedMinY = findCeilingClampMinY(liftedSlop, slopY, mobHeight, solidBoxes);
        double clampedSlopY = Math.min(slopY, maxAllowedMinY);
        if (clampedSlopY <= mobBox.minY) {
            return mobBox.minY;
        }
        return clampedSlopY;
    }

    private static boolean hasCeilingCollision(AABB liftedBox, double liftedFeetY, Iterable<AABB> solidBoxes) {
        AABB shrunk = liftedBox.deflate(1.0e-5);
        for (AABB box : solidBoxes) {
            if (box == null || box.maxY <= liftedFeetY + 1.0e-4) {
                continue;
            }
            if (box.intersects(shrunk)) {
                return true;
            }
        }
        return false;
    }

    private static double findCeilingClampMinY(
            AABB liftedBox,
            double liftedFeetY,
            double mobHeight,
            Iterable<AABB> solidBoxes
    ) {
        double limit = Double.POSITIVE_INFINITY;
        AABB shrunk = liftedBox.deflate(1.0e-5);
        for (AABB box : solidBoxes) {
            if (box == null || box.maxY <= liftedFeetY + 1.0e-4) {
                continue;
            }
            if (box.intersects(shrunk)) {
                limit = Math.min(limit, box.minY - mobHeight - 0.001);
            }
        }
        return limit;
    }

    private static Vec3 resolveSafeStandingPosition(ServerLevel level, Mob mob, double maxStepUp) {
        AABB mobBox = mob.getBoundingBox();
        double queryPadY = Math.max(0.15, maxStepUp);
        List<AABB> boxes = new ArrayList<>(16);
        new MinecraftVoxelCollider(level, mob).collectSolidBoxes(mobBox.inflate(0.45, queryPadY, 0.45), boxes);

        // Prefer minimal floor-slop lift first so grazing a 1-block neighbor step doesn't snap onto it
        double slopY = resolveSafeStandingY(mobBox, boxes, Math.min(maxStepUp, 0.15));
        if (slopY > mob.getY() + 1.0e-5) {
            if (level.noCollision(mob, mobBox.move(0.0, slopY - mob.getY(), 0.0))) {
                return new Vec3(mob.getX(), slopY, mob.getZ());
            }
            Vec3 nudgedSlop = findHorizontalClearance(level, mob, mobBox, slopY - mob.getY());
            if (nudgedSlop != null) {
                return nudgedSlop;
            }
        }

        double safeY = resolveSafeStandingY(mobBox, boxes, maxStepUp);
        if (safeY > mob.getY() + 1.0e-5) {
            double dy = safeY - mob.getY();
            if (level.noCollision(mob, mobBox.move(0.0, dy, 0.0))) {
                return new Vec3(mob.getX(), safeY, mob.getZ());
            }
            Vec3 nudged = findHorizontalClearance(level, mob, mobBox, dy);
            if (nudged != null) {
                return nudged;
            }
        }

        return new Vec3(mob.getX(), mob.getY(), mob.getZ());
    }

    private static @Nullable Vec3 findHorizontalClearance(ServerLevel level, Mob mob, AABB mobBox, double dy) {
        double[] radii = {0.15, 0.30, 0.45};
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        for (double r : radii) {
            for (int[] d : dirs) {
                double dx = d[0] * r;
                double dz = d[1] * r;
                if (level.noCollision(mob, mobBox.move(dx, dy, dz))) {
                    return new Vec3(mob.getX() + dx, mob.getY() + dy, mob.getZ() + dz);
                }
            }
        }
        return null;
    }

    private static boolean ensureSafeFloorClearance(ServerLevel level, Mob mob, double maxStepUp) {
        Vec3 safePos = resolveSafeStandingPosition(level, mob, maxStepUp);
        if (safePos.y > mob.getY() + 1.0e-5
                || Math.abs(safePos.x - mob.getX()) > 1.0e-5
                || Math.abs(safePos.z - mob.getZ()) > 1.0e-5) {
            mob.setPos(safePos.x, safePos.y, safePos.z);
            return true;
        }
        return false;
    }

    private static void beginRecovery(ServerLevel level, Mob mob, RagdollEntry entry) {
        entry.phase = Phase.RECOVERING;
        entry.recoveryTicks = 0;
        entry.bodyState.resetVelocity();
        entry.recoveryStartOrientation.set(entry.bodyState.orientation).normalize();
        entry.recoveryTargetYaw = deriveYawFromOrientation(entry.bodyState.orientation);
        entry.recoveryTargetOrientation.set(computeUprightTargetOrientation(entry.bodyState.orientation));
        if (entry.recoveryStartOrientation.dot(entry.recoveryTargetOrientation) < 0.0f) {
            entry.recoveryStartOrientation.set(
                    -entry.recoveryStartOrientation.x,
                    -entry.recoveryStartOrientation.y,
                    -entry.recoveryStartOrientation.z,
                    -entry.recoveryStartOrientation.w
            );
        }
        entry.recoveryStartX = mob.getX();
        entry.recoveryStartY = mob.getY();
        entry.recoveryStartZ = mob.getZ();
        Vec3 targetPos = resolveSafeStandingPosition(level, mob, 1.05);
        entry.recoveryTargetX = targetPos.x;
        entry.recoveryTargetY = targetPos.y;
        entry.recoveryTargetZ = targetPos.z;
        syncEntryToTrackers(mob, entry, true);
    }

    private static void tickRecovering(ServerLevel level, Mob mob, RagdollEntry entry) {
        entry.recoveryTicks++;
        float alpha = Mth.clamp((float) entry.recoveryTicks / RECOVERY_DURATION_TICKS, 0.0f, 1.0f);
        float eased = alpha * alpha * (3.0f - 2.0f * alpha);

        entry.recoveryStartOrientation.slerp(entry.recoveryTargetOrientation, eased, entry.bodyState.orientation).normalize();
        double nx = Mth.lerp(eased, entry.recoveryStartX, entry.recoveryTargetX);
        double ny = Mth.lerp(eased, entry.recoveryStartY, entry.recoveryTargetY);
        double nz = Mth.lerp(eased, entry.recoveryStartZ, entry.recoveryTargetZ);
        mob.setPos(nx, ny, nz);
        float supportDown = entry.profile.supportDownY(entry.bodyState.orientation);
        entry.bodyState.comPosition.set(nx, ny + supportDown, nz);

        mob.setDeltaMovement(Vec3.ZERO);
        mob.fallDistance = 0.0f;
        mob.setYRot(entry.recoveryTargetYaw);
        mob.yBodyRot = entry.recoveryTargetYaw;
        mob.yHeadRot = entry.recoveryTargetYaw;
        mob.setXRot(0.0f);

        if (entry.recoveryTicks >= RECOVERY_DURATION_TICKS) {
            finishAndRestoreMob(level, mob, entry, true);
        } else {
            syncEntryToTrackers(mob, entry, true);
        }
    }

    private static void finishAndRestoreMob(ServerLevel level, Mob mob, RagdollEntry entry, boolean broadcastDeactivate) {
        ensureSafeFloorClearance(level, mob, 1.05);
        boolean onGroundNow = !level.noCollision(mob, mob.getBoundingBox().move(0.0, -0.05, 0.0));

        ACTIVE_RAGDOLLS.remove(entry.entityUuid);
        FALL_IMMUNITY_UNTIL_TICK.put(entry.entityUuid, serverTickCounter + FALL_IMMUNITY_GRACE_TICKS);

        mob.setDeltaMovement(Vec3.ZERO);
        mob.fallDistance = 0.0f;
        mob.setOnGround(onGroundNow);
        mob.getPersistentData().remove(PERSISTED_STATE);
        mob.setNoAi(entry.previousNoAi);
        mob.setNoGravity(entry.previousNoGravity);
        mob.teleportTo(mob.getX(), mob.getY(), mob.getZ());
        mob.hurtMarked = true;
        mob.hasImpulse = true;

        if (broadcastDeactivate) {
            ModNetworking.broadcastMobRagdoll(mob, buildSyncPayload(entry, false));
        }
    }

    private static void syncEntryToTrackers(Mob mob, RagdollEntry entry, boolean active) {
        ModNetworking.broadcastMobRagdoll(mob, buildSyncPayload(entry, active));
    }

    private static ModNetworking.MobRagdollSyncPayload buildSyncPayload(RagdollEntry entry, boolean active) {
        RigidBodyState st = entry.bodyState;
        float supportDown = entry.profile.supportDownY(st.orientation);
        float localComY = entry.profile.localCenter().y;
        float recoveryProgress = entry.phase == Phase.RECOVERING
                ? Mth.clamp((float) entry.recoveryTicks / RECOVERY_DURATION_TICKS, 0.0f, 1.0f)
                : 0.0f;
        return new ModNetworking.MobRagdollSyncPayload(
                entry.entityId,
                active,
                entry.phase == Phase.HELD,
                st.orientation.x,
                st.orientation.y,
                st.orientation.z,
                st.orientation.w,
                (float) st.linearVelocity.x,
                (float) st.linearVelocity.y,
                (float) st.linearVelocity.z,
                st.angularVelocity.x,
                st.angularVelocity.y,
                st.angularVelocity.z,
                supportDown,
                localComY,
                recoveryProgress
        );
    }

    @SubscribeEvent
    public static void onLivingFall(LivingFallEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity != null && !entity.level().isClientSide() && isFallImmune(entity)) {
            event.setDistance(0.0f);
            event.setDamageMultiplier(0.0f);
            event.setCanceled(true);
            entity.fallDistance = 0.0f;
        }
    }

    @SubscribeEvent
    public static void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity != null && !entity.level().isClientSide()
                && event.getSource().is(DamageTypes.FALL)
                && isFallImmune(entity)) {
            event.setCanceled(true);
            entity.fallDistance = 0.0f;
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity == null || entity.level().isClientSide()) {
            return;
        }
        RagdollEntry removed = ACTIVE_RAGDOLLS.remove(entity.getUUID());
        FALL_IMMUNITY_UNTIL_TICK.remove(entity.getUUID());
        if (removed != null) {
            entity.getPersistentData().remove(PERSISTED_STATE);
            if (entity instanceof Mob mob) {
                mob.setNoAi(removed.previousNoAi);
                mob.setNoGravity(removed.previousNoGravity);
            }
            ModNetworking.broadcastMobRagdoll(entity, buildSyncPayload(removed, false));
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        MinecraftServer server = event.getServer();
        for (RagdollEntry entry : List.copyOf(ACTIVE_RAGDOLLS.values())) {
            ServerLevel level = server.getLevel(entry.dimension);
            Entity found = level != null ? level.getEntity(entry.entityUuid) : null;
            if (found instanceof Mob mob && !mob.isRemoved()) {
                rememberMob(mob, entry);
                mob.setNoAi(entry.previousNoAi);
                mob.setNoGravity(entry.previousNoGravity);
                mob.fallDistance = 0.0f;
            }
        }
        clearAll();
    }
}
