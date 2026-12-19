package com.gmodmodels.client.render;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileLaunchVisualTest {
    @Test
    void firstPersonBurstKeepsOneLineFromMuzzleToTargetAcrossTickBoundaries() {
        // A turned player body puts the world barrel left of the crosshair and the hand model right.
        Vec3 spawn = new Vec3(-1.35, -0.55, 0.8);
        Vec3 muzzle = new Vec3(0.10, -0.09, 0.42);
        Vec3 target = new Vec3(0, 0, 21);
        Vec3 step = target.subtract(spawn).normalize().scale(4.2);
        var path = ProjectileLaunchVisual.FirstPersonPath.create(spawn, muzzle, target.distanceTo(spawn));
        assertNotNull(path);
        for (double ticks : new double[]{0, 0.25, 0.99, 1, 1.01, 2, 3.5, 4}) {
            Vec3 position = spawn.add(step.scale(ticks));
            var sample = path.sample(position, step);
            Vec3 displayed = position.add(sample.offset());
            Vec3 expected = muzzle.lerp(target, step.length() * ticks / target.distanceTo(spawn));
            assertEquals(0.0, displayed.distanceTo(expected), 1.0e-6);
            assertTrue(displayed.x > 0, "A world-space tracer appeared left of the sight at tick " + ticks);
            assertEquals(0.0, displayed.subtract(sample.direction().scale(sample.travel())).distanceTo(muzzle), 1.0e-5);
        }
        assertEquals(0, path.sample(target, step).offset().lengthSqr(), 1.0e-12);
        assertEquals(0, path.sample(target.add(step), step).offset().lengthSqr(), 1.0e-12);
    }

    @Test
    void firstFrameAfterMovementPacketUsesOriginalSpawnInsteadOfPreviousTick() {
        Vec3 spawn = new Vec3(30000, 104, -40100);
        Vec3 muzzle = spawn.add(1.3, 0.25, -0.5);
        Vec3 step = new Vec3(0, 0, 5);
        Vec3 target = spawn.add(step.scale(4));
        var path = ProjectileLaunchVisual.FirstPersonPath.create(spawn, muzzle, 20);
        Vec3 previous = spawn.add(step);
        Vec3 current = previous.add(step);
        var sample = path.interpolate(previous, current, step, 0.5f);
        Vec3 displayed = previous.lerp(current, 0.5).add(sample.offset());
        assertEquals(0.0, displayed.distanceTo(muzzle.lerp(target, 1.5 / 4)), 1.0e-6);
        assertEquals(0.0, sample.direction().distanceTo(target.subtract(muzzle).normalize()), 1e-6);
        assertEquals(0.0, path.interpolate(spawn, spawn, step, 0.5f).travel(), 1e-6);
    }

    @Test
    void laterShotsDoNotDragEarlierTracersAndPelletSpreadRemainsVisible() {
        Vec3 muzzle = new Vec3(0.15, -0.12, 0.42);
        Vec3 spawn = new Vec3(-0.9, -0.4, 1.0);
        Vec3 center = new Vec3(0, 0, 10);
        var first = ProjectileLaunchVisual.FirstPersonPath.create(spawn, muzzle, 20);
        var next = ProjectileLaunchVisual.FirstPersonPath.create(spawn, muzzle.add(0.4, 0, 0), 20);
        Vec3 position = spawn.add(center);
        assertEquals(0.2, next.sample(position, center).offset().x - first.sample(position, center).offset().x, 1e-6);
        Vec3 left = position.add(-1, -0.1, 0);
        Vec3 right = position.add(1, -0.1, 0);
        Vec3 displayedLeft = left.add(first.sample(left, center).offset());
        Vec3 displayedRight = right.add(first.sample(right, center).offset());
        assertEquals(2.0, displayedRight.x - displayedLeft.x, 1e-6);
        assertNull(ProjectileLaunchVisual.FirstPersonPath.create(spawn, null, 20));
        assertNull(ProjectileLaunchVisual.FirstPersonPath.create(spawn, muzzle, 0));
        assertNull(ProjectileLaunchVisual.FirstPersonPath.create(spawn, muzzle, Float.NaN));
        assertNull(ProjectileLaunchVisual.FirstPersonPath.create(position, muzzle, 20));
    }

    @Test
    void startsAtRenderedMuzzleThenRejoinsActualPathWithoutExtendingTracerBackwards() {
        Vec3 start = new Vec3(4, 1, 0);
        Vec3 velocity = new Vec3(0, 0, 4);
        Vec3 end = start.add(velocity);
        Vec3 muzzle = new Vec3(4.25, 1.5, 0.5);
        var first = ProjectileLaunchVisual.sample(start, start, velocity, muzzle, 0);
        assertEquals(muzzle, start.add(first.offset()));
        assertEquals(0, first.travel());
        var mid = ProjectileLaunchVisual.sample(start, end, velocity, muzzle, 0.25f);
        Vec3 displayed = start.lerp(end, 0.25).add(mid.offset());
        assertEquals(muzzle.lerp(end, 0.25), displayed);
        assertEquals(0.0, displayed.subtract(mid.direction().scale(mid.travel())).distanceTo(muzzle), 1.0e-6);
        var last = ProjectileLaunchVisual.sample(start, end, velocity, muzzle, 1);
        assertEquals(0.0, last.offset().lengthSqr());
    }

    @Test
    void skipsBlockedMissingDistantAndBackwardCorrections() {
        Vec3 motion = new Vec3(0, 0, 2);
        for (Vec3 point : new Vec3[]{null, new Vec3(0, 0, -8), new Vec3(0, 0, 3)}) {
            var sample = ProjectileLaunchVisual.sample(Vec3.ZERO, motion, motion, point, 0.25f);
            assertEquals(Vec3.ZERO, sample.offset());
            assertEquals(0.5f, sample.travel());
        }
    }
}
