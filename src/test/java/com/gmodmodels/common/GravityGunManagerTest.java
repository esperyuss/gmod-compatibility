package com.gmodmodels.common;

import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.common.gravity.GravityBeamTracker;
import com.gmodmodels.common.gravity.GravityGunManager;
import com.gmodmodels.common.gravity.GravityGunPhysics;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GravityGunManagerTest {
    @AfterEach
    void tearDown() {
        GravityBeamTracker.clear();
        GravityGunManager.clearHistory();
    }

    @Test
    void gravityBeamTrackerUpdatesSnapshotsAndRemovesNegativeIds() {
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();

        GravityBeamTracker.update(playerA, 42, 6.5f);
        GravityBeamTracker.update(playerB, 99, 3.0f);

        assertTrue(GravityBeamTracker.isPlayerHolding(playerA));
        assertTrue(GravityBeamTracker.isPlayerHolding(playerB));

        Map<UUID, GravityBeamTracker.BeamState> snap = GravityBeamTracker.snapshot();
        assertEquals(2, snap.size());
        assertEquals(new GravityBeamTracker.BeamState(42, 6.5f), snap.get(playerA));
        assertThrows(UnsupportedOperationException.class, () -> snap.remove(playerA));

        GravityBeamTracker.update(playerA, -1, 0.0f);
        assertFalse(GravityBeamTracker.isPlayerHolding(playerA));
        assertTrue(GravityBeamTracker.isPlayerHolding(playerB));

        GravityBeamTracker.clear();
        assertTrue(GravityBeamTracker.snapshot().isEmpty());
    }

    @Test
    void holdDistanceClampsSafely() {
        assertEquals(GravityGunManager.MIN_HOLD_DIST, GravityGunManager.clampHoldDistance(0.1f), 1e-6f);
        assertEquals(GravityGunManager.MIN_HOLD_DIST, GravityGunManager.clampHoldDistance(-10.0f), 1e-6f);
        assertEquals(GravityGunManager.MIN_HOLD_DIST, GravityGunManager.clampHoldDistance(Float.NaN), 1e-6f);
        assertEquals(GravityGunManager.MAX_HOLD_DIST, GravityGunManager.clampHoldDistance(100.0f), 1e-6f);
        assertEquals(7.25f, GravityGunManager.clampHoldDistance(7.25f), 1e-6f);
    }

    @Test
    void spawnUndoStackIsLifoAndCappedAtSixtyFour() {
        UUID playerId = UUID.randomUUID();
        List<UUID> pushed = new ArrayList<>();
        int total = GravityGunManager.MAX_UNDO_HISTORY + 10;

        for (int i = 0; i < total; i++) {
            UUID entityUuid = UUID.randomUUID();
            pushed.add(entityUuid);
            GravityGunManager.recordSpawnUuid(playerId, entityUuid);
        }

        List<UUID> popped = new ArrayList<>();
        UUID next;
        while ((next = GravityGunManager.popLastSpawnUuid(playerId)) != null) {
            popped.add(next);
        }

        assertEquals(GravityGunManager.MAX_UNDO_HISTORY, popped.size());
        for (int i = 0; i < GravityGunManager.MAX_UNDO_HISTORY; i++) {
            assertEquals(pushed.get(total - 1 - i), popped.get(i));
        }
        assertNull(GravityGunManager.popLastSpawnUuid(playerId));
    }

    @Test
    void freezeToggleUpdatesImmutableAppearanceConfig() {
        ModelAppearanceConfig base = ModelAppearanceConfig.DEFAULT.withModelId("builtin:gmod_test_dummy");
        assertFalse(base.frozen());

        ModelAppearanceConfig frozen = base.withFrozen(true);
        assertTrue(frozen.frozen());
        assertFalse(base.frozen());

        ModelAppearanceConfig unfrozen = frozen.withFrozen(false);
        assertFalse(unfrozen.frozen());
        assertEquals(base, unfrozen);
    }

    @Test
    void gravityBeamTrackerReportsEntityHoldAndHolder() {
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();

        GravityBeamTracker.update(playerA, 101, 4.5f);
        GravityBeamTracker.update(playerB, 202, 7.0f);

        assertTrue(GravityBeamTracker.isEntityHeld(101));
        assertTrue(GravityBeamTracker.isEntityHeld(202));
        assertFalse(GravityBeamTracker.isEntityHeld(303));
        assertFalse(GravityBeamTracker.isEntityHeld(-1));

        assertEquals(playerA, GravityBeamTracker.getHolderOf(101));
        assertEquals(playerB, GravityBeamTracker.getHolderOf(202));
        assertNull(GravityBeamTracker.getHolderOf(303));

        GravityBeamTracker.update(playerA, -1, 0.0f);
        assertFalse(GravityBeamTracker.isEntityHeld(101));
        assertNull(GravityBeamTracker.getHolderOf(101));
    }

    @Test
    void smoothStepConvergesWithoutOvershootAndClampsMaxSpeed() {
        Vec3 start = new Vec3(0.0, 0.0, 0.0);
        Vec3 target = new Vec3(1.0, 0.0, 0.0);
        Vec3 pos = start;
        for (int tick = 0; tick < 30; tick++) {
            Vec3 step = GravityGunPhysics.computeSmoothStep(
                    pos, target, GravityGunPhysics.HOLD_SPRING_FACTOR, GravityGunPhysics.MAX_HOLD_SPEED);
            pos = pos.add(step);
            assertTrue(pos.x <= target.x + 1e-6, "Must not overshoot target");
        }
        assertTrue(pos.distanceTo(target) < 1e-3, "Must converge smoothly to target");

        Vec3 farTarget = new Vec3(100.0, 0.0, 0.0);
        Vec3 clamped = GravityGunPhysics.computeSmoothStep(
                start, farTarget, GravityGunPhysics.HOLD_SPRING_FACTOR, GravityGunPhysics.MAX_HOLD_SPEED);
        assertEquals(GravityGunPhysics.MAX_HOLD_SPEED, clamped.length(), 1e-6);

        assertEquals(Vec3.ZERO, GravityGunPhysics.computeSmoothStep(
                target, target, GravityGunPhysics.HOLD_SPRING_FACTOR, GravityGunPhysics.MAX_HOLD_SPEED));
    }

    @Test
    void catapultTrackerConvergesWhenStationaryAndSlingsOnCameraSwing() {
        Vec3 initialDesired = new Vec3(0.0, 2.0, 4.0);
        GravityGunPhysics.CatapultTracker stationary =
                new GravityGunPhysics.CatapultTracker(initialDesired, initialDesired);
        Vec3 pos = new Vec3(1.5, 2.0, 4.0);
        for (int t = 0; t < 40; t++) {
            Vec3 step = stationary.stepSpring(pos, initialDesired, 4.0f);
            pos = pos.add(step);
            stationary.recordAchievedStep(step, initialDesired);
        }
        assertTrue(pos.distanceTo(initialDesired) < 0.02, "Second-order spring must converge");
        assertTrue(stationary.computeReleaseVelocity(pos, initialDesired, 4.0f).length() < 0.08);

        // Timed camera swing: sweep desired position across a fast arc and release near peak
        double holdDist = 6.0;
        GravityGunPhysics.CatapultTracker swing =
                new GravityGunPhysics.CatapultTracker(new Vec3(0.0, 2.0, holdDist), new Vec3(0.0, 2.0, holdDist));
        Vec3 swingPos = new Vec3(0.0, 2.0, holdDist);
        Vec3 desired = swingPos;
        for (int t = 1; t <= 5; t++) {
            double yaw = t * 0.28; // rapid camera whip
            desired = new Vec3(Math.sin(yaw) * holdDist, 2.0 + t * 0.25, Math.cos(yaw) * holdDist);
            Vec3 step = swing.stepSpring(swingPos, desired, 4.0f);
            swingPos = swingPos.add(step);
            swing.recordAchievedStep(step, desired);
        }
        Vec3 nextDesired = new Vec3(Math.sin(6 * 0.28) * holdDist, 2.0 + 6 * 0.25, Math.cos(6 * 0.28) * holdDist);
        Vec3 launch = swing.computeReleaseVelocity(swingPos, nextDesired, 4.0f);
        assertTrue(launch.length() > 0.95, "Catapult release must exceed legacy 0.75 cap, got " + launch.length());
        assertTrue(launch.x > 0.5, "Catapult release must follow camera swing arc");

        Vector3f spin = GravityGunPhysics.computeReleaseAngularVelocity(
                new Vec3(0.0, 2.0, 0.0), swingPos, launch, 0.4f);
        assertTrue(spin.length() > 1.0f, "Catapult swing should impart angular momentum");

        // Longer holdDistance produces larger arc speed than shorter holdDistance
        double shortDist = 2.5;
        GravityGunPhysics.CatapultTracker shortSwing =
                new GravityGunPhysics.CatapultTracker(new Vec3(0.0, 2.0, shortDist), new Vec3(0.0, 2.0, shortDist));
        Vec3 shortPos = new Vec3(0.0, 2.0, shortDist);
        for (int t = 1; t <= 5; t++) {
            double yaw = t * 0.28;
            Vec3 d = new Vec3(Math.sin(yaw) * shortDist, 2.0 + t * 0.25, Math.cos(yaw) * shortDist);
            Vec3 step = shortSwing.stepSpring(shortPos, d, 4.0f);
            shortPos = shortPos.add(step);
            shortSwing.recordAchievedStep(step, d);
        }
        Vec3 shortNext = new Vec3(Math.sin(6 * 0.28) * shortDist, 2.0 + 6 * 0.25, Math.cos(6 * 0.28) * shortDist);
        Vec3 shortLaunch = shortSwing.computeReleaseVelocity(shortPos, shortNext, 4.0f);
        assertTrue(launch.length() > shortLaunch.length(), "Longer lever arm must generate higher catapult velocity");

        // Pausing for several ticks clears stored fling momentum (clean gentle placement)
        for (int t = 0; t < 4; t++) {
            Vec3 step = swing.stepSpring(swingPos, nextDesired, 4.0f);
            swingPos = swingPos.add(step);
            swing.recordAchievedStep(step, nextDesired);
        }
        Vec3 pausedLaunch = swing.computeReleaseVelocity(swingPos, nextDesired, 4.0f);
        assertTrue(pausedLaunch.length() < 0.20, "Pausing before release should drop gently, got " + pausedLaunch.length());

        // Wall block prevents phantom velocity buildup
        GravityGunPhysics.CatapultTracker blocked =
                new GravityGunPhysics.CatapultTracker(new Vec3(0.0, 2.0, 4.0), new Vec3(0.0, 2.0, 4.0));
        Vec3 wallTarget = new Vec3(5.0, 2.0, 4.0);
        for (int t = 0; t < 4; t++) {
            blocked.stepSpring(new Vec3(0.0, 2.0, 4.0), wallTarget, 4.0f);
            blocked.recordAchievedStep(Vec3.ZERO, wallTarget);
        }
        assertTrue(blocked.getVelocity().length() < 0.35, "Wall obstruction must damp stored spring speed");
    }
}
