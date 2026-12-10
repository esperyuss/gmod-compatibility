package com.gmodmodels.common;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.api.WeaponCategory;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.weapon.GModWeaponCombatEvents;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GModWeaponCombatTest {

    @BeforeEach
    void resetState() {
        GModWeaponCombatEvents.resetAllStateForTests();
    }

    @Test
    void rapidArrowCadenceMatchesExactFractionalRate() {
        assertEquals(0, GModWeaponCombatEvents.computeRapidArrowShotsAtTick(-1, 8.0f));
        assertEquals(1, GModWeaponCombatEvents.computeRapidArrowShotsAtTick(0, 8.0f));

        // 8.0 arrows/sec = 8 shots per 20 ticks, 40 shots per 100 ticks
        int shotsIn1s = sumShots(20, 8.0f);
        int shotsIn5s = sumShots(100, 8.0f);
        assertEquals(8, shotsIn1s);
        assertEquals(40, shotsIn5s);

        // 20.0 arrows/sec = 1 arrow every single tick
        assertEquals(20, sumShots(20, 20.0f));
        for (int t = 0; t < 20; t++) {
            assertEquals(1, GModWeaponCombatEvents.computeRapidArrowShotsAtTick(t, 20.0f));
        }

        // 0.5 arrows/sec = 1 arrow at tick 0, next at tick 40 (2 seconds later)
        assertEquals(1, GModWeaponCombatEvents.computeRapidArrowShotsAtTick(0, 0.5f));
        assertEquals(1, sumShots(40, 0.5f));
        assertEquals(1, GModWeaponCombatEvents.computeRapidArrowShotsAtTick(40, 0.5f));
        assertEquals(2, sumShots(41, 0.5f));

        // 3.0 arrows/sec (non-integer interval 6.6667 ticks) -> 3 shots in 20 ticks, 15 in 100 ticks
        assertEquals(3, sumShots(20, 3.0f));
        assertEquals(15, sumShots(100, 3.0f));

        // Clamps extreme rates safely
        assertEquals(20, sumShots(20, 999.0f));
        assertEquals(1, sumShots(40, 0.01f));
    }

    @Test
    void rapidFireCooldownBlocksClickSpamWhilePreservingContinuousCadence() {
        UUID spammer = UUID.randomUUID();
        float rps = 8.0f;

        // Click-spamming every tick for 100 ticks (5s) cannot exceed 40 shots (8.0 rps)
        int allowedSpamShots = 0;
        for (long tick = 100; tick < 200; tick++) {
            if (GModWeaponCombatEvents.tryConsumeRapidFireSlot(spammer, tick, rps)) {
                allowedSpamShots++;
            }
        }
        assertEquals(40, allowedSpamShots);

        // Continuous hold using computeRapidArrowShotsAtTick must NEVER be dropped by cooldown
        UUID holder = UUID.randomUUID();
        for (float rate : new float[]{0.5f, 3.0f, 8.0f, 13.5f, 20.0f}) {
            GModWeaponCombatEvents.clearPlayerState(holder);
            int expected = 0;
            int actual = 0;
            for (int elapsed = 0; elapsed < 100; elapsed++) {
                int scheduled = GModWeaponCombatEvents.computeRapidArrowShotsAtTick(elapsed, rate);
                expected += scheduled;
                for (int i = 0; i < scheduled; i++) {
                    if (GModWeaponCombatEvents.tryConsumeRapidFireSlot(holder, 500L + elapsed, rate)) {
                        actual++;
                    }
                }
            }
            assertEquals(expected, actual, "Cooldown dropped a legitimate continuous shot at rps=" + rate);
        }
    }

    @Test
    void arrowBaseDamageScalesExactConfiguredDamage() {
        assertEquals(4.0 / 3.0, GModWeaponCombatEvents.computeArrowBaseDamage(4.0f), 1e-6);
        assertEquals(4.0, GModWeaponCombatEvents.computeArrowBaseDamage(4.0f) * GModWeaponItem.RAPID_ARROW_SPEED, 1e-6);
        assertEquals(12.5, GModWeaponCombatEvents.computeArrowBaseDamage(12.5f) * 3.0, 1e-6);
        assertEquals(GModWeaponConfig.MIN_RANGED_DAMAGE / 3.0, GModWeaponCombatEvents.computeArrowBaseDamage(-10.0f), 1e-6);
        assertEquals(GModWeaponConfig.MAX_RANGED_DAMAGE / 3.0, GModWeaponCombatEvents.computeArrowBaseDamage(999.0f), 1e-6);
        assertEquals(GModWeaponConfig.DEFAULT_RANGED_DAMAGE / 3.0, GModWeaponCombatEvents.computeArrowBaseDamage(Float.NaN), 1e-6);
        assertEquals(5.0, GModWeaponCombatEvents.computeArrowBaseDamage(10.0f, 2.0f), 1e-6);
    }

    @Test
    void blockedDamageAppliesSeventyPercentReduction() {
        assertEquals(3.0f, GModWeaponCombatEvents.computeBlockedDamage(10.0f), 1e-5f);
        assertEquals(0.3f, GModWeaponCombatEvents.computeBlockedDamage(1.0f), 1e-5f);
        assertEquals(0.0f, GModWeaponCombatEvents.computeBlockedDamage(0.0f), 1e-5f);
        assertEquals(0.0f, GModWeaponCombatEvents.computeBlockedDamage(-5.0f), 1e-5f);
        assertEquals(0.0f, GModWeaponCombatEvents.computeBlockedDamage(Float.NaN), 1e-5f);
        assertEquals(0.0f, GModWeaponCombatEvents.computeBlockedDamage(Float.POSITIVE_INFINITY), 1e-5f);
    }

    @Test
    void lungeDamageAndCooldownGuardWorkProperly() {
        assertEquals(10.5f, GModWeaponCombatEvents.computeLungeDamage(7.0f), 1e-5f);
        assertEquals(15.0f, GModWeaponCombatEvents.computeLungeDamage(10.0f), 1e-5f);

        UUID player = UUID.randomUUID();
        assertTrue(GModWeaponCombatEvents.tryConsumeLungeCooldown(player, 100L));
        assertFalse(GModWeaponCombatEvents.tryConsumeLungeCooldown(player, 100L));
        assertFalse(GModWeaponCombatEvents.tryConsumeLungeCooldown(player, 119L));
        assertTrue(GModWeaponCombatEvents.tryConsumeLungeCooldown(player, 120L));

        // Independent per-player cooldowns
        UUID other = UUID.randomUUID();
        assertTrue(GModWeaponCombatEvents.tryConsumeLungeCooldown(other, 105L));
        GModWeaponCombatEvents.clearPlayerState(player);
        assertTrue(GModWeaponCombatEvents.tryConsumeLungeCooldown(player, 121L));
    }

    @Test
    void weaponNetworkPayloadsRoundTripCleanly() {
        GModWeaponConfig config = GModWeaponConfig.DEFAULT
                .withModelId("dh2/weapons/dh2_sword")
                .withWorldModelId("dh2/weapons/w_dh2_sword")
                .withCategoryOverride(WeaponCategory.MELEE)
                .withMeleeDamage(12.0f)
                .withMeleeAttackSpeed(2.0f);

        RegistryFriendlyByteBuf buf1 = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        ModNetworking.GiveOrUpdateWeaponPayload givePayload = new ModNetworking.GiveOrUpdateWeaponPayload(config, true);
        ModNetworking.GiveOrUpdateWeaponPayload.STREAM_CODEC.encode(buf1, givePayload);
        assertEquals(givePayload, ModNetworking.GiveOrUpdateWeaponPayload.STREAM_CODEC.decode(buf1));
        assertEquals(0, buf1.readableBytes());

        RegistryFriendlyByteBuf buf2 = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        ModNetworking.WeaponActionPayload actionPayload =
                new ModNetworking.WeaponActionPayload(true, WeaponAnimSlot.LUNGE, "dh2_lunge", true);
        ModNetworking.WeaponActionPayload.STREAM_CODEC.encode(buf2, actionPayload);
        assertEquals(actionPayload, ModNetworking.WeaponActionPayload.STREAM_CODEC.decode(buf2));
        assertEquals(0, buf2.readableBytes());

        RegistryFriendlyByteBuf buf3 = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        ModNetworking.WeaponAnimSyncPayload syncPayload =
                new ModNetworking.WeaponAnimSyncPayload(42, false, WeaponAnimSlot.BLOCK_HIT, "dh2_block1");
        ModNetworking.WeaponAnimSyncPayload.STREAM_CODEC.encode(buf3, syncPayload);
        assertEquals(syncPayload, ModNetworking.WeaponAnimSyncPayload.STREAM_CODEC.decode(buf3));
        assertEquals(0, buf3.readableBytes());
    }

    private static int sumShots(int ticks, float rps) {
        int total = 0;
        for (int t = 0; t < ticks; t++) {
            total += GModWeaponCombatEvents.computeRapidArrowShotsAtTick(t, rps);
        }
        return total;
    }
}
