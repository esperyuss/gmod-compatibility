package com.gmodmodels.common.nextbot;

import com.gmodmodels.common.entity.GModNextbotEntity;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GModNextbotConfigTest {
    @Test
    void sanitizedClampsAllRangesAndHandlesNonFiniteValues() {
        NextbotConfig dirty = new NextbotConfig(
                "  NPC_Pablo_Motos  ",
                true,
                Float.NaN,
                99.0f,
                -5.0f,
                true,
                999.0f,
                true,
                Float.POSITIVE_INFINITY,
                true,
                -1.0f,
                500.0f
        ).sanitized();

        assertEquals("npc_pablo_motos", dirty.nextbotId());
        assertTrue(Float.isFinite(dirty.speed()) && dirty.speed() >= 0.05f && dirty.speed() <= 1.5f);
        assertEquals(4.0f, dirty.scale(), 1.0e-5f);
        assertEquals(4.0f, dirty.chaseRange(), 1.0e-5f);
        assertEquals(100.0f, dirty.attackDamage(), 1.0e-5f);
        assertTrue(Float.isFinite(dirty.jumpPower()) && dirty.jumpPower() >= 0.2f && dirty.jumpPower() <= 1.5f);
        assertEquals(0.0f, dirty.soundVolume(), 1.0e-5f);
        assertEquals(96.0f, dirty.soundRange(), 1.0e-5f);
    }

    @Test
    void nbtRoundTripPreservesEveryField() {
        NextbotConfig original = new NextbotConfig(
                "npc_sanic",
                false,
                0.72f,
                1.85f,
                96.0f,
                true,
                35.5f,
                false,
                0.95f,
                true,
                1.35f,
                48.0f
        );

        CompoundTag tag = original.toTag();
        NextbotConfig restored = NextbotConfig.fromTag(tag);

        assertEquals(original, restored);
    }

    @Test
    void defaultForDefinitionMapsSpeedAndId() {
        NextbotDefinition def = new NextbotDefinition(
                "npc_test",
                "Test Bot",
                "materials/npc_test/test.vmt",
                "materials/npc_test/test.vtf",
                "materials/entities/npc_test.png",
                true,
                false,
                128.0f,
                0.42f,
                250.0f,
                80.0f,
                "sound/npc_test/chase.mp3",
                "",
                "",
                List.of(),
                2000.0f,
                600.0f,
                "Test Addon"
        );
        NextbotConfig cfg = NextbotConfig.defaultFor(def);
        assertEquals("npc_test", cfg.nextbotId());
        assertEquals(0.42f, cfg.speed(), 1.0e-5f);
        assertTrue(cfg.chaseEnabled());
        assertTrue(cfg.soundEnabled());
    }

    @Test
    void isSurvivalTargetableStrictlyRequiresLivingNonRemovedSurvival() {
        assertTrue(GModNextbotEntity.isSurvivalTargetable(true, false, true));
        assertFalse(GModNextbotEntity.isSurvivalTargetable(false, false, true));
        assertFalse(GModNextbotEntity.isSurvivalTargetable(true, true, true));
        // Creative, Spectator, Adventure all pass isSurvivalGameMode = false
        assertFalse(GModNextbotEntity.isSurvivalTargetable(true, false, false));
    }

    @Test
    void horizontalSteeringNormalizesAndBlendsSmoothly() {
        double[] full = GModNextbotEntity.computeHorizontalSteering(0.0, 0.0, 3.0, 4.0, 0.0, 0.0, 0.5, 1.0);
        assertEquals(0.3, full[0], 1.0e-6);
        assertEquals(0.4, full[1], 1.0e-6);

        double[] blended = GModNextbotEntity.computeHorizontalSteering(0.0, 0.0, 10.0, 0.0, 0.2, -0.4, 1.0, 0.25);
        assertEquals(0.4, blended[0], 1.0e-6);
        assertEquals(-0.3, blended[1], 1.0e-6);

        double[] zeroDist = GModNextbotEntity.computeHorizontalSteering(5.0, 5.0, 5.0, 5.0, 0.4, 0.2, 0.5, 0.5);
        assertEquals(0.2, zeroDist[0], 1.0e-6);
        assertEquals(0.1, zeroDist[1], 1.0e-6);

        double[] nanSafe = GModNextbotEntity.computeHorizontalSteering(Double.NaN, 0.0, 1.0, 1.0, 0.2, 0.2, 0.5, 0.5);
        assertEquals(0.0, nanSafe[0], 1.0e-6);
        assertEquals(0.0, nanSafe[1], 1.0e-6);
    }

    @Test
    void shouldJumpTowardHandlesCollisionAndElevatedTarget() {
        assertTrue(GModNextbotEntity.shouldJumpToward(true, true, true, 64.0, 64.0, 16.0, 0));
        assertTrue(GModNextbotEntity.shouldJumpToward(true, true, false, 64.0, 66.0, 16.0, 0));
        assertFalse(GModNextbotEntity.shouldJumpToward(false, true, true, 64.0, 66.0, 4.0, 0));
        assertFalse(GModNextbotEntity.shouldJumpToward(true, false, true, 64.0, 66.0, 4.0, 0));
        assertFalse(GModNextbotEntity.shouldJumpToward(true, true, true, 64.0, 66.0, 4.0, 5));
        assertFalse(GModNextbotEntity.shouldJumpToward(true, true, false, 64.0, 64.5, 4.0, 0));
        assertFalse(GModNextbotEntity.shouldJumpToward(true, true, false, 64.0, 67.0, 100.0, 0));
    }

    @Test
    void chaseRangeClampsAtFiftyChunks() {
        assertEquals(800.0f, NextbotConfig.MAX_CHASE_RANGE, 1.0e-5f);
        NextbotConfig over = NextbotConfig.sanitized("npc_far", true, 0.34f, 1.0f, 999.0f, true, 20.0f, true, 0.55f, true, 1.0f, 32.0f);
        NextbotConfig exact = NextbotConfig.sanitized("npc_far", true, 0.34f, 1.0f, 800.0f, true, 20.0f, true, 0.55f, true, 1.0f, 32.0f);
        assertEquals(800.0f, over.chaseRange(), 1.0e-5f);
        assertEquals(800.0f, exact.chaseRange(), 1.0e-5f);
    }

    @Test
    void gmodIceMomentumDriftsGraduallyAndTurnsSmoothly() {
        assertEquals(0.11, GModNextbotEntity.GROUND_ACCEL_FACTOR, 1.0e-6);
        assertEquals(0.05, GModNextbotEntity.AIR_ACCEL_FACTOR, 1.0e-6);
        assertEquals(0.89, GModNextbotEntity.GROUND_FRICTION, 1.0e-6);
        assertEquals(0.97, GModNextbotEntity.AIR_DRAG, 1.0e-6);

        double speed = 0.4;
        double vx = 0.0;
        double vz = 0.0;
        double[] after1 = GModNextbotEntity.computeHorizontalSteering(0.0, 0.0, 20.0, 0.0, vx, vz, speed, GModNextbotEntity.GROUND_ACCEL_FACTOR);
        vx = after1[0];
        vz = after1[1];
        assertTrue(vx > 0.0 && vx < speed * 0.20, "After 1 tick velocity should be <20% of full speed, got " + vx);

        for (int i = 1; i < 5; i++) {
            double[] next = GModNextbotEntity.computeHorizontalSteering(0.0, 0.0, 20.0, 0.0, vx, vz, speed, GModNextbotEntity.GROUND_ACCEL_FACTOR);
            vx = next[0];
            vz = next[1];
        }
        assertTrue(vx > speed * 0.35 && vx < speed * 0.70, "After 5 ticks velocity should still be building, got " + vx);

        // 180-degree reversal keeps sliding opposite direction briefly before turning around.
        double[] rev1 = GModNextbotEntity.computeHorizontalSteering(0.0, 0.0, -20.0, 0.0, speed, 0.0, speed, GModNextbotEntity.GROUND_ACCEL_FACTOR);
        assertTrue(rev1[0] > 0.0, "Reversal should overshoot smoothly instead of snapping, got " + rev1[0]);
        double rv = rev1[0];
        for (int i = 1; i < 10; i++) {
            rv = GModNextbotEntity.computeHorizontalSteering(0.0, 0.0, -20.0, 0.0, rv, 0.0, speed, GModNextbotEntity.GROUND_ACCEL_FACTOR)[0];
        }
        assertTrue(rv < 0.0 && rv > -speed, "Reversal should smoothly steer negative after several ticks, got " + rv);
    }

    @Test
    void shouldJumpTowardSuppressesCloseAndMinorJumps() {
        double closeSq = 1.81 * 1.81;
        // Player jumped mid-air right in front of the Nextbot
        assertFalse(GModNextbotEntity.shouldJumpToward(true, true, false, false, 64.0, 65.35, false, 2.5, closeSq, 0));
        // Minor corner grazing collision should never trigger a jump
        assertFalse(GModNextbotEntity.shouldJumpToward(true, true, true, true, 64.0, 64.0, true, 9.0, closeSq, 0));
        // Real wall collision at point-blank same level should skip wall-jump
        assertFalse(GModNextbotEntity.shouldJumpToward(true, true, true, false, 64.0, 64.5, true, 2.0, closeSq, 0));
        // Real non-minor wall collision while approaching should jump
        assertTrue(GModNextbotEntity.shouldJumpToward(true, true, true, false, 64.0, 64.0, true, 16.0, closeSq, 0));
        // Grounded target on elevated ledge should trigger jump
        assertTrue(GModNextbotEntity.shouldJumpToward(true, true, false, false, 64.0, 65.5, true, 16.0, closeSq, 0));
        // Grounded target on 2-block pillar even horizontally close should jump
        assertTrue(GModNextbotEntity.shouldJumpToward(true, true, false, false, 64.0, 66.0, true, 1.5, closeSq, 0));
        assertEquals(20, GModNextbotEntity.JUMP_COOLDOWN_TICKS);
    }

    @Test
    void chunkTicketRefcountTrackerHandlesMoveShareReleaseCapAndClear() {
        NextbotChunkTickets.RefcountTracker<String, String> tracker = new NextbotChunkTickets.RefcountTracker<>(2);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();

        var aEnter = tracker.update(a, "overworld", "0,0", true);
        assertNotNull(aEnter.toAdd());
        assertEquals("0,0", aEnter.toAdd().chunk());
        assertNull(aEnter.toRemove());
        assertEquals(1, tracker.forcedChunkCount());

        // Second Nextbot sharing the same chunk reuses the single ticket.
        var bEnter = tracker.update(b, "overworld", "0,0", true);
        assertNull(bEnter.toAdd());
        assertNull(bEnter.toRemove());
        assertEquals(1, tracker.forcedChunkCount());
        assertEquals(2, tracker.refCount("overworld", "0,0"));

        // Moving A to a new chunk keeps 0,0 ticket for B and adds 1,0.
        var aMove = tracker.update(a, "overworld", "1,0", true);
        assertNotNull(aMove.toAdd());
        assertEquals("1,0", aMove.toAdd().chunk());
        assertNull(aMove.toRemove());
        assertEquals(2, tracker.forcedChunkCount());

        // Cap of 2 blocks a third distinct chunk for C.
        var cBlocked = tracker.update(c, "overworld", "2,0", true);
        assertNull(cBlocked.toAdd());
        assertNull(cBlocked.toRemove());
        assertEquals(2, tracker.forcedChunkCount());

        // Moving unshared A from 1,0 -> 2,0 swaps within the cap.
        var aSwap = tracker.update(a, "overworld", "2,0", true);
        assertNotNull(aSwap.toAdd());
        assertEquals("2,0", aSwap.toAdd().chunk());
        assertNotNull(aSwap.toRemove());
        assertEquals("1,0", aSwap.toRemove().chunk());
        assertEquals(2, tracker.forcedChunkCount());

        // Releasing B removes 0,0; adding C to 2,0 shares it with A.
        assertEquals("0,0", tracker.release(b).chunk());
        var cShare = tracker.update(c, "overworld", "2,0", true);
        assertNull(cShare.toAdd());
        assertNull(cShare.toRemove());
        assertEquals(2, tracker.refCount("overworld", "2,0"));

        // Releasing A keeps 2,0 for C; releasing C removes 2,0.
        assertNull(tracker.release(a));
        assertEquals(1, tracker.forcedChunkCount());
        var cRemoved = tracker.release(c);
        assertNotNull(cRemoved);
        assertEquals("2,0", cRemoved.chunk());
        assertEquals(0, tracker.forcedChunkCount());

        // clear() empties all state.
        tracker.update(a, "overworld", "3,3", true);
        tracker.clear();
        assertEquals(0, tracker.forcedChunkCount());
        assertEquals(0, tracker.trackedEntityCount());
    }

    @Test
    void resolveDisplayNamePrefersCatalogAndFormatsFallbackId() {
        NextbotDefinition def = new NextbotDefinition(
                "npc_pablo_motos",
                "Pablo Motos",
                "", "", "",
                true, false,
                128.0f, 0.34f, 300.0f, 80.0f,
                "", "", "", List.of(),
                1000.0f, 200.0f,
                "Pablo Motos (Nextbot)"
        );
        assertEquals("Pablo Motos", GModNextbotEntity.resolveDisplayName("npc_pablo_motos", def));
        assertEquals("Pablo Motos", GModNextbotEntity.resolveDisplayName("npc_pablo_motos", null));
        assertEquals("Obunga", GModNextbotEntity.resolveDisplayName("nextbot_obunga", null));
        assertEquals("Sanic Fast", GModNextbotEntity.resolveDisplayName("nb_sanic-fast", null));
        assertNull(GModNextbotEntity.resolveDisplayName("   ", null));
    }

    @Test
    void preserveUnblockedHorizontalVelocityNeutralizesBlockSlowdowns() {
        // Both axes moved cleanly -> full speed preserved even if Slime/Honey/SoulSand damped deltaMovement
        var clean = GModNextbotEntity.preserveUnblockedHorizontalVelocity(0.45, -0.30, 0.45, -0.30, -0.08);
        assertEquals(0.45, clean.x, 1.0e-6);
        assertEquals(-0.08, clean.y, 1.0e-6);
        assertEquals(-0.30, clean.z, 1.0e-6);

        // X hit a wall (moved only 0.10 of 0.45), Z remained free -> X zeroed, Z preserved
        var xBlocked = GModNextbotEntity.preserveUnblockedHorizontalVelocity(0.45, -0.30, 0.10, -0.30, 0.0);
        assertEquals(0.0, xBlocked.x, 1.0e-6);
        assertEquals(-0.30, xBlocked.z, 1.0e-6);
    }
}
