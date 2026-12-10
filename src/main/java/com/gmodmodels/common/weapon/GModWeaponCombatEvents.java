package com.gmodmodels.common.weapon;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.network.ModNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side combat mechanics for {@link GModWeaponItem}:
 * <ul>
 *     <li>Rapid-fire arrow i-frame reset and anti-click-spam rate limiter</li>
 *     <li>Melee right-click blocking (70% damage reduction + block-hit animation/sound)</li>
 *     <li>Charged melee lunge dash &amp; strike (1.5x melee damage, 20-tick cooldown)</li>
 * </ul>
 *
 * <p>100% dedicated-server safe (no client, LWJGL, or Blaze3D imports).
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class GModWeaponCombatEvents {
    public static final float BLOCK_DAMAGE_MULTIPLIER = 0.30f;
    public static final float LUNGE_DAMAGE_MULTIPLIER = 1.5f;
    public static final int LUNGE_COOLDOWN_TICKS = 20;
    public static final double LUNGE_RANGE_BLOCKS = 4.25;
    public static final double LUNGE_DASH_SPEED = 0.95;
    public static final double LUNGE_VERTICAL_BOOST = 0.22;

    private static final double CADENCE_EPSILON = 1.0e-6;
    private static final double TICKS_PER_SECOND = 20.0;

    private static final ConcurrentHashMap<UUID, Double> NEXT_RAPID_FIRE_TICK = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> LAST_LUNGE_TICK = new ConcurrentHashMap<>();

    private GModWeaponCombatEvents() {
    }

    /**
     * Computes how many rapid-fire arrows should be spawned at {@code elapsedTicks} of continuous hold
     * using exact fractional cadence {@code total(t) = 1 + floor(t * rps / 20.0)}.
     */
    public static int computeRapidArrowShotsAtTick(int elapsedTicks, float fireRateRps) {
        if (elapsedTicks < 0) {
            return 0;
        }
        double rps = GModWeaponConfig.clampFireRateRps(fireRateRps);
        long totalNow = 1L + (long) Math.floor((elapsedTicks * rps) / TICKS_PER_SECOND + 1.0e-9);
        long totalPrev = elapsedTicks == 0
                ? 0L
                : 1L + (long) Math.floor(((elapsedTicks - 1) * rps) / TICKS_PER_SECOND + 1.0e-9);
        return (int) Math.max(0L, totalNow - totalPrev);
    }

    /**
     * Computes the {@link net.minecraft.world.entity.projectile.AbstractArrow#setBaseDamage(double)} value
     * so an arrow launched at {@link GModWeaponItem#RAPID_ARROW_SPEED} deals {@code rangedDamage}.
     */
    public static double computeArrowBaseDamage(float rangedDamage) {
        return computeArrowBaseDamage(rangedDamage, GModWeaponItem.RAPID_ARROW_SPEED);
    }

    /**
     * Computes the arrow {@code baseDamage} value so an arrow launched at {@code arrowSpeed} deals {@code rangedDamage}.
     */
    public static double computeArrowBaseDamage(float rangedDamage, float arrowSpeed) {
        double clampedDamage = GModWeaponConfig.clampRangedDamage(rangedDamage);
        double safeSpeed = Float.isFinite(arrowSpeed) && arrowSpeed > 0.05f ? arrowSpeed : GModWeaponItem.RAPID_ARROW_SPEED;
        return clampedDamage / safeSpeed;
    }

    /**
     * Applies the 70% melee block damage reduction ({@code incomingDamage * 0.30f}).
     */
    public static float computeBlockedDamage(float incomingDamage) {
        if (!Float.isFinite(incomingDamage) || incomingDamage <= 0.0f) {
            return 0.0f;
        }
        return incomingDamage * BLOCK_DAMAGE_MULTIPLIER;
    }

    /**
     * Computes melee lunge strike damage ({@code 1.5f * meleeDamage}).
     */
    public static float computeLungeDamage(float meleeDamage) {
        return GModWeaponConfig.clampMeleeDamage(meleeDamage) * LUNGE_DAMAGE_MULTIPLIER;
    }

    /**
     * Enforces per-player rapid-fire cadence using a fractional tick accumulator so click-spam cannot exceed
     * {@code fireRateRps} while continuous holds never drop fractional-interval shots.
     */
    public static boolean tryConsumeRapidFireSlot(@Nullable UUID playerId, long currentGameTick, float fireRateRps) {
        if (playerId == null) {
            return false;
        }
        double intervalTicks = TICKS_PER_SECOND / GModWeaponConfig.clampFireRateRps(fireRateRps);
        final boolean[] allowed = {false};

        NEXT_RAPID_FIRE_TICK.compute(playerId, (id, nextAllowed) -> {
            if (nextAllowed == null) {
                allowed[0] = true;
                return currentGameTick + intervalTicks;
            }
            if (currentGameTick + CADENCE_EPSILON < nextAllowed) {
                return nextAllowed;
            }
            allowed[0] = true;
            if (currentGameTick >= nextAllowed + intervalTicks) {
                return currentGameTick + intervalTicks;
            }
            return nextAllowed + intervalTicks;
        });

        return allowed[0];
    }

    /**
     * Enforces the {@value #LUNGE_COOLDOWN_TICKS}-tick per-player melee lunge cooldown.
     */
    public static boolean tryConsumeLungeCooldown(@Nullable UUID playerId, long currentGameTick) {
        if (playerId == null) {
            return false;
        }
        final boolean[] allowed = {false};
        LAST_LUNGE_TICK.compute(playerId, (id, lastTick) -> {
            if (lastTick != null && (currentGameTick - lastTick) < LUNGE_COOLDOWN_TICKS) {
                return lastTick;
            }
            allowed[0] = true;
            return currentGameTick;
        });
        return allowed[0];
    }

    /**
     * Clears tracked cooldown state for a single player (called on logout and tests).
     */
    public static void clearPlayerState(@Nullable UUID playerId) {
        if (playerId == null) {
            return;
        }
        NEXT_RAPID_FIRE_TICK.remove(playerId);
        LAST_LUNGE_TICK.remove(playerId);
    }

    /**
     * Clears all tracked per-player cooldown state (intended for unit tests).
     */
    public static void resetAllStateForTests() {
        NEXT_RAPID_FIRE_TICK.clear();
        LAST_LUNGE_TICK.clear();
    }

    @SubscribeEvent
    public static void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        LivingEntity target = event.getEntity();
        if (target.level().isClientSide()) {
            return;
        }

        DamageSource source = event.getSource();
        Entity direct = source.getDirectEntity();
        if (direct != null && direct.getTags().contains(GModWeaponItem.RAPID_ARROW_TAG)) {
            target.invulnerableTime = 0;
            event.setInvulnerabilityTicks(0);
        }

        if (target instanceof Player player
                && GModWeaponItem.isWeaponBlocking(player)
                && canWeaponBlockDamage(source)) {
            event.setAmount(computeBlockedDamage(event.getAmount()));
            InteractionHand blockingHand = player.getUsedItemHand();
            ModNetworking.broadcastWeaponAnim(player, blockingHand, WeaponAnimSlot.BLOCK_HIT, "");
            player.level().playSound(
                    null,
                    player.getX(),
                    player.getY(),
                    player.getZ(),
                    SoundEvents.SHIELD_BLOCK,
                    SoundSource.PLAYERS,
                    0.9f,
                    0.95f + player.getRandom().nextFloat() * 0.15f
            );
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() != null) {
            clearPlayerState(event.getEntity().getUUID());
        }
    }

    /**
     * Performs a server-authoritative charged melee lunge: 20-tick cooldown guard, forward dash impulse,
     * forward ray/AABB melee strike dealing {@code 1.5x} melee damage, and {@link WeaponAnimSlot#LUNGE} sync.
     */
    public static boolean performMeleeLunge(
            @Nullable ServerPlayer player,
            @Nullable InteractionHand hand,
            @Nullable GModWeaponConfig config
    ) {
        if (player == null
                || !player.isAlive()
                || player.isSpectator()
                || config == null
                || !config.isConfigured()
                || !config.isMelee()) {
            return false;
        }

        long gameTick = player.serverLevel().getGameTime();
        if (!tryConsumeLungeCooldown(player.getUUID(), gameTick)) {
            return false;
        }

        Vec3 look = player.getLookAngle();
        Vec3 horizontal = new Vec3(look.x, 0.0, look.z);
        if (horizontal.lengthSqr() < 1.0E-4) {
            horizontal = Vec3.directionFromRotation(0.0f, player.getYRot());
        } else {
            horizontal = horizontal.normalize();
        }

        Vec3 currentVel = player.getDeltaMovement();
        player.setDeltaMovement(
                horizontal.x * LUNGE_DASH_SPEED,
                Math.max(currentVel.y, LUNGE_VERTICAL_BOOST),
                horizontal.z * LUNGE_DASH_SPEED
        );
        player.hurtMarked = true;

        LivingEntity hitTarget = findLungeTarget(player, look);
        if (hitTarget != null) {
            float damage = computeLungeDamage(config.meleeDamage());
            if (hitTarget.hurt(player.damageSources().playerAttack(player), damage)) {
                hitTarget.knockback(0.6, -horizontal.x, -horizontal.z);
            }
            player.serverLevel().playSound(
                    null,
                    player.getX(),
                    player.getY(),
                    player.getZ(),
                    SoundEvents.PLAYER_ATTACK_STRONG,
                    SoundSource.PLAYERS,
                    1.0f,
                    0.92f
            );
        } else {
            player.serverLevel().playSound(
                    null,
                    player.getX(),
                    player.getY(),
                    player.getZ(),
                    SoundEvents.PLAYER_ATTACK_SWEEP,
                    SoundSource.PLAYERS,
                    0.85f,
                    1.05f
            );
        }

        InteractionHand resolvedHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        ModNetworking.broadcastWeaponAnim(player, resolvedHand, WeaponAnimSlot.LUNGE, "");
        return true;
    }

    private static @Nullable LivingEntity findLungeTarget(ServerPlayer player, Vec3 lookDir) {
        Vec3 eyePos = player.getEyePosition();
        Vec3 endPos = eyePos.add(lookDir.scale(LUNGE_RANGE_BLOCKS));
        AABB searchBox = player.getBoundingBox().expandTowards(lookDir.scale(LUNGE_RANGE_BLOCKS)).inflate(1.25);

        List<LivingEntity> candidates = player.serverLevel().getEntitiesOfClass(
                LivingEntity.class,
                searchBox,
                entity -> entity != player && entity.isAlive() && !entity.isSpectator() && entity.isAttackable()
        );

        LivingEntity bestTarget = null;
        double bestDistSqr = LUNGE_RANGE_BLOCKS * LUNGE_RANGE_BLOCKS + 1.0;

        for (LivingEntity candidate : candidates) {
            AABB expanded = candidate.getBoundingBox().inflate(0.55);
            Optional<Vec3> clip = expanded.clip(eyePos, endPos);
            double distSqr;
            if (expanded.contains(eyePos)) {
                distSqr = 0.0;
            } else if (clip.isPresent()) {
                distSqr = eyePos.distanceToSqr(clip.get());
            } else {
                Vec3 toCenter = candidate.getBoundingBox().getCenter().subtract(eyePos);
                double lenSqr = toCenter.lengthSqr();
                if (lenSqr > LUNGE_RANGE_BLOCKS * LUNGE_RANGE_BLOCKS || lenSqr < 1.0E-6) {
                    continue;
                }
                double dot = toCenter.normalize().dot(lookDir);
                if (dot < 0.65) {
                    continue;
                }
                distSqr = lenSqr;
            }

            if (distSqr < bestDistSqr && player.hasLineOfSight(candidate)) {
                bestDistSqr = distSqr;
                bestTarget = candidate;
            }
        }

        return bestTarget;
    }

    private static boolean canWeaponBlockDamage(@Nullable DamageSource source) {
        if (source == null) {
            return false;
        }
        return !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                && !source.is(DamageTypeTags.WITCH_RESISTANT_TO)
                && !source.is(DamageTypeTags.IS_FALL)
                && !source.is(DamageTypeTags.IS_DROWNING);
    }
}
