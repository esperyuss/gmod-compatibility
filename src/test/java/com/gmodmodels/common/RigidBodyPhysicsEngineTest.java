package com.gmodmodels.common;

import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.common.physics.RigidBodyPhysicsEngine;
import com.gmodmodels.common.physics.RigidBodyState;
import com.gmodmodels.common.physics.VoxelCollider;
import com.gmodmodels.common.ragdoll.MobRagdollManager;
import com.gmodmodels.common.ragdoll.RagdollRestTimer;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RigidBodyPhysicsEngineTest {

    private static final VoxelCollider TILED_FLAT_FLOOR = (queryBox, outBoxes) -> {
        if (queryBox.minY <= 0.0 && queryBox.maxY >= -1.0) {
            int x0 = (int) Math.floor(queryBox.minX);
            int x1 = (int) Math.floor(queryBox.maxX);
            int z0 = (int) Math.floor(queryBox.minZ);
            int z1 = (int) Math.floor(queryBox.maxZ);
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    outBoxes.add(new AABB(x, -1.0, z, x + 1.0, 0.0, z + 1.0));
                }
            }
        }
    };

    @Test
    void thrownFigureCanSettleAndStandOnTiledFloor() {
        PhysicsShapeProfile profile = PhysicsShapeProfile.defaultHumanoid();
        RigidBodyState state = new RigidBodyState();
        state.comPosition.set(0, 3, 0);
        state.linearVelocity.set(12, 4, 2);
        state.angularVelocity.set(6, 2, 1);
        RagdollRestTimer timer = new RagdollRestTimer();
        boolean asleep = false;
        for (int tick = 0; tick < 300; tick++) {
            asleep = asleep || RigidBodyPhysicsEngine.stepTick(state, profile, TILED_FLAT_FLOOR);
            if (timer.tick(state, asleep, RagdollRestTimer.FIGURE_TICKS)) {
                assertTrue(tick >= 60);
                assertTrue(state.comPosition.y - profile.supportDownY(state.orientation) > -0.01,
                        "A floor contact must not block the standing clearance check");
                var upright = MobRagdollManager.computeUprightTargetOrientation(state.orientation);
                assertEquals(1, upright.transform(new Vector3f(0, 1, 0)).y, 1e-5);
                return;
            }
        }
        fail("Thrown figure never became eligible for recovery");
    }

    @Test
    void ragdolledHumanoidDropsFlatOntoFloorInsteadOfBalancingUprightOrFloating() {
        PhysicsShapeProfile profile = PhysicsShapeProfile.createHumanoid(
                new Vector3f(0.0f, 0.68f, 0.0f),
                new Vector3f(0.15f, 0.68f, 0.12f)
        );
        RigidBodyState state = new RigidBodyState();
        state.ragdolled = true;
        state.comPosition.set(0.5, 1.5, 0.5);
        state.orientation.rotateX((float) Math.toRadians(6.0)); // gentle release nearly upright
        state.angularVelocity.set(0.5f, 0.0f, 0.2f);

        boolean settled = false;
        for (int t = 0; t < 240; t++) {
            if (RigidBodyPhysicsEngine.stepTick(state, profile, TILED_FLAT_FLOOR)) {
                settled = true;
                break;
            }
        }
        assertTrue(settled, "Ragdolled humanoid should topple and settle cleanly on flat floor");
        Vector3f upW = state.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        assertTrue(Math.abs(upW.y) < 0.25f,
                "Ragdolled humanoid must collapse flat onto floor instead of staying upright, upY=" + upW.y);
        float supportDown = profile.supportDownY(state.orientation);
        assertTrue(state.comPosition.y <= 0.20 && Math.abs(state.comPosition.y - supportDown) < 0.02,
                "Settled prone humanoid COM must rest flush on floor: comY=" + state.comPosition.y
                        + ", supportDown=" + supportDown);
    }

    @Test
    void sphereRollsFurtherThanCubeAndBouncesOnDrop() {
        PhysicsShapeProfile sphereProf = PhysicsShapeProfile.createSphere(new Vector3f(0.0f, 0.4f, 0.0f), 0.4f, 0.1f);
        PhysicsShapeProfile boxProf = PhysicsShapeProfile.createBox(new Vector3f(0.0f, 0.4f, 0.0f), new Vector3f(0.4f, 0.4f, 0.4f), 0.0f);

        RigidBodyState sphere = new RigidBodyState();
        sphere.comPosition.set(0.5, 0.4, 0.5);
        sphere.linearVelocity.set(6.0, 0.0, 0.0);

        RigidBodyState box = new RigidBodyState();
        box.comPosition.set(0.5, 0.4, 0.5);
        box.linearVelocity.set(6.0, 0.0, 0.0);

        for (int t = 0; t < 80; t++) {
            RigidBodyPhysicsEngine.stepTick(sphere, sphereProf, TILED_FLAT_FLOOR);
            RigidBodyPhysicsEngine.stepTick(box, boxProf, TILED_FLAT_FLOOR);
        }

        assertTrue(sphere.comPosition.x > box.comPosition.x + 1.5,
                "Sphere should roll noticeably further than sliding cube: sphereX="
                        + sphere.comPosition.x + ", boxX=" + box.comPosition.x);

        // Rolling spin coupling check during initial roll
        RigidBodyState rolling = new RigidBodyState();
        rolling.comPosition.set(0.5, 0.4, 0.5);
        rolling.linearVelocity.set(5.0, 0.0, 0.0);
        for (int t = 0; t < 8; t++) {
            RigidBodyPhysicsEngine.stepTick(rolling, sphereProf, TILED_FLAT_FLOOR);
        }
        assertTrue(rolling.angularVelocity.z < -3.0f,
                "Forward +X roll must induce negative Z angular spin, got " + rolling.angularVelocity.z);

        // Bounce test from height
        RigidBodyState dropped = new RigidBodyState();
        dropped.comPosition.set(0.5, 3.0, 0.5);
        boolean bouncedUp = false;
        for (int t = 0; t < 25; t++) {
            RigidBodyPhysicsEngine.stepTick(dropped, sphereProf, TILED_FLAT_FLOOR);
            if (dropped.grounded && dropped.linearVelocity.y > 0.5) {
                bouncedUp = true;
                break;
            }
        }
        assertTrue(bouncedUp, "Dropped sphere should bounce upward after hitting the floor");
    }

    @Test
    void sphereRollsSmoothlyAcrossAdjacentVoxelSeamsWithoutPopping() {
        PhysicsShapeProfile sphereProf = PhysicsShapeProfile.createSphere(new Vector3f(0.0f, 0.4f, 0.0f), 0.4f, 0.0f);
        RigidBodyState sphere = new RigidBodyState();
        sphere.comPosition.set(0.2, 0.4, 0.5);
        sphere.linearVelocity.set(8.0, 0.0, 0.0);
        sphere.angularVelocity.set(0.0f, 0.0f, -20.0f);

        for (int t = 0; t < 30; t++) {
            RigidBodyPhysicsEngine.stepTick(sphere, sphereProf, TILED_FLAT_FLOOR);
            assertTrue(sphere.linearVelocity.x > 0.0,
                    "Sphere must not bounce backward off internal block seams at tick " + t);
            assertTrue(sphere.comPosition.y < 0.46,
                    "Sphere must not pop upward off internal block seams at tick " + t + ", y=" + sphere.comPosition.y);
        }
        assertTrue(sphere.comPosition.x > 6.0, "Sphere should cross multiple block boundaries smoothly");
    }

    @Test
    void tiltedDieTumblesAndSettlesFlatOnOneFace() {
        PhysicsShapeProfile dieProf = PhysicsShapeProfile.createBox(
                new Vector3f(0.0f, 0.375f, 0.0f), new Vector3f(0.375f, 0.375f, 0.375f), 0.0f);
        RigidBodyState die = new RigidBodyState();
        die.comPosition.set(0.5, 1.5, 0.5);
        die.orientation.rotateXYZ((float) Math.toRadians(35.0), 0.3f, (float) Math.toRadians(28.0));
        die.linearVelocity.set(2.0, 0.0, 0.5);

        boolean slept = false;
        for (int t = 0; t < 160; t++) {
            if (RigidBodyPhysicsEngine.stepTick(die, dieProf, TILED_FLAT_FLOOR)) {
                slept = true;
                break;
            }
        }
        assertTrue(slept, "Tilted die should tumble and settle to sleep within 160 ticks");

        Vector3f rx = die.orientation.transform(new Vector3f(1.0f, 0.0f, 0.0f));
        Vector3f ry = die.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        Vector3f rz = die.orientation.transform(new Vector3f(0.0f, 0.0f, 1.0f));
        float maxAlign = Math.max(Math.abs(rx.y), Math.max(Math.abs(ry.y), Math.abs(rz.y)));
        assertTrue(maxAlign > 0.995f, "Settled die must rest flat on one of its 6 faces, maxAlign=" + maxAlign);
    }

    @Test
    void cylinderStandsWhenSlightlyTiltedAndRollsWhenTippedOver() {
        PhysicsShapeProfile barrelProf = PhysicsShapeProfile.createCylinder(
                new Vector3f(0.0f, 0.525f, 0.0f),
                new Vector3f(0.0f, 1.0f, 0.0f),
                0.325f,
                0.525f,
                0.0f
        );

        // Slightly tilted (8 deg) -> rights itself upright
        RigidBodyState upright = new RigidBodyState();
        upright.comPosition.set(0.5, 0.55, 0.5);
        upright.orientation.rotateZ((float) Math.toRadians(8.0));
        for (int t = 0; t < 120; t++) {
            if (RigidBodyPhysicsEngine.stepTick(upright, barrelProf, TILED_FLAT_FLOOR)) {
                break;
            }
        }
        Vector3f uprightAxis = upright.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        assertTrue(Math.abs(uprightAxis.y) > 0.96f,
                "Slightly tilted barrel should stand upright on cap, ay=" + uprightAxis.y);

        // Heavily tilted (70 deg) -> falls onto its side and rolls perpendicular to its axis
        RigidBodyState tipped = new RigidBodyState();
        tipped.comPosition.set(0.5, 0.85, 0.5);
        tipped.orientation.rotateZ((float) Math.toRadians(70.0)); // axis leans into -X/+X
        for (int t = 0; t < 120; t++) {
            if (RigidBodyPhysicsEngine.stepTick(tipped, barrelProf, TILED_FLAT_FLOOR)) {
                break;
            }
        }
        Vector3f sideAxis = tipped.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        assertTrue(Math.abs(sideAxis.y) < 0.12f,
                "Heavily tilted barrel should tip onto its side, ay=" + sideAxis.y);

        // Push perpendicular to barrel axis -> should roll smoothly
        double startZ = tipped.comPosition.z;
        tipped.linearVelocity.set(0.0, 0.0, 4.5);
        for (int t = 0; t < 20; t++) {
            RigidBodyPhysicsEngine.stepTick(tipped, barrelProf, TILED_FLAT_FLOOR);
        }
        assertTrue(tipped.comPosition.z > startZ + 1.5,
                "Sideways barrel should roll smoothly perpendicular to its axis");
    }

    @Test
    void capsuleTipsOntoItsSideInsteadOfBalancingUpright() {
        PhysicsShapeProfile capProf = PhysicsShapeProfile.createCapsule(
                new Vector3f(0.0f, 0.65f, 0.0f),
                new Vector3f(0.0f, 1.0f, 0.0f),
                0.25f,
                0.40f,
                0.0f
        );
        RigidBodyState cap = new RigidBodyState();
        cap.comPosition.set(0.5, 0.66, 0.5);
        cap.orientation.rotateZ((float) Math.toRadians(12.0));

        for (int t = 0; t < 140; t++) {
            if (RigidBodyPhysicsEngine.stepTick(cap, capProf, TILED_FLAT_FLOOR)) {
                break;
            }
        }
        Vector3f axis = cap.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        assertTrue(Math.abs(axis.y) < 0.12f,
                "Capsule should tip onto its side rather than balance on rounded end, ay=" + axis.y);
    }

    @Test
    void propToPropCollisionTransfersMomentumAndSpin() {
        PhysicsShapeProfile ballProf = PhysicsShapeProfile.createSphere(new Vector3f(0.0f, 0.4f, 0.0f), 0.4f, 0.1f);
        PhysicsShapeProfile cubeProf = PhysicsShapeProfile.createBox(new Vector3f(0.0f, 0.375f, 0.0f), new Vector3f(0.375f, 0.375f, 0.375f), 0.0f);

        RigidBodyState ball = new RigidBodyState();
        ball.comPosition.set(0.0, 0.4, 0.0);
        ball.linearVelocity.set(10.0, 0.0, 0.0);

        RigidBodyState cube = new RigidBodyState();
        cube.comPosition.set(0.65, 0.375, 0.12); // slightly off-center hit

        boolean collided = RigidBodyPhysicsEngine.resolveEntityPairCollision(ball, ballProf, cube, cubeProf, true);
        assertTrue(collided);
        assertTrue(cube.linearVelocity.x > 2.0, "Cube should gain forward linear velocity");
        assertTrue(cube.angularVelocity.length() > 0.1f, "Off-center impact should impart spin to cube");
        assertTrue(ball.linearVelocity.x < 10.0, "Ball should lose velocity on impact");
    }
}
