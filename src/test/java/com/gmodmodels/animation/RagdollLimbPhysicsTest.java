package com.gmodmodels.animation;

import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.common.physics.PhysicsShapeType;
import com.gmodmodels.common.physics.RigidBodyPhysicsEngine;
import com.gmodmodels.common.physics.RigidBodyState;
import com.gmodmodels.common.ragdoll.MobRagdollManager;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.phys.AABB;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RagdollLimbPhysicsTest {

    @Test
    void shakingUpAndDownWithGravityGunDrivesOppositeArmLegAndHeadSwing() {
        RagdollLimbPhysics.LimbState state = new RagdollLimbPhysics.LimbState(7);
        Quaternionf upright = new Quaternionf();
        Vector3f zeroW = new Vector3f();

        // Prime stationary state
        for (int i = 0; i < 10; i++) {
            RagdollLimbPhysics.step(state, 0.02f, upright, new Vector3f(), zeroW, true, false, 0.0f);
        }

        // Slam mob rapidly DOWNWARD (v_y: 0 -> -18 m/s) -> arms should fling UP overhead (strongly negative pitch!)
        for (int i = 0; i < 12; i++) {
            float vy = -18.0f * Math.min(1.0f, (i + 1) / 4.0f);
            RagdollLimbPhysics.step(state, 0.02f, upright, new Vector3f(0.0f, vy, 0.0f), zeroW, true, false, 0.0f);
        }
        float armPitchAfterSlamDown = state.rightArmPitch;
        float headPitchAfterSlamDown = state.headPitch;

        // Yank mob rapidly UPWARD (v_y: -18 -> +18 m/s) -> arms should whip back DOWN (significantly higher/less negative pitch)
        for (int i = 0; i < 14; i++) {
            float vy = -18.0f + 36.0f * Math.min(1.0f, (i + 1) / 5.0f);
            RagdollLimbPhysics.step(state, 0.02f, upright, new Vector3f(0.0f, vy, 0.0f), zeroW, true, false, 0.0f);
        }
        float armPitchAfterYankUp = state.rightArmPitch;
        float headPitchAfterYankUp = state.headPitch;

        assertFiniteLimbs(state);
        assertTrue(armPitchAfterSlamDown < -0.6f,
                "Slamming down should fling arms upward overhead (negative xRot), got " + armPitchAfterSlamDown);
        assertTrue(armPitchAfterYankUp - armPitchAfterSlamDown > 0.7f,
                "Yanking back up must swing arms strongly downward relative to slam-down pose: slam="
                        + armPitchAfterSlamDown + ", yank=" + armPitchAfterYankUp);
        assertTrue(Math.abs(headPitchAfterSlamDown - headPitchAfterYankUp) > 0.25f,
                "Head must nod visibly during up/down shake: slam=" + headPitchAfterSlamDown + ", yank=" + headPitchAfterYankUp);
    }

    @Test
    void upsideDownBodyDanglesLimbsAndRecoverySmoothlyZerosAngles() {
        RagdollLimbPhysics.LimbState state = new RagdollLimbPhysics.LimbState(3);
        Quaternionf upsideDown = new Quaternionf().rotateX((float) Math.PI).normalize();

        for (int i = 0; i < 40; i++) {
            RagdollLimbPhysics.step(state, 0.025f, upsideDown, new Vector3f(), new Vector3f(), true, false, 0.0f);
        }
        assertFiniteLimbs(state);
        assertTrue(Math.abs(state.rightArmPitch) > 1.2f,
                "Hanging upside-down should dangle arms toward gravity, got " + state.rightArmPitch);

        // Stand-up recovery smoothly returns limbs toward neutral zero
        Quaternionf upright = new Quaternionf();
        for (int i = 1; i <= 30; i++) {
            float rec = Math.min(1.0f, i / 15.0f);
            RagdollLimbPhysics.step(state, 0.025f, upright, new Vector3f(), new Vector3f(), false, true, rec);
        }
        assertFiniteLimbs(state);
        assertTrue(Math.abs(state.rightArmPitch) < 0.20f, "Right arm should settle back near 0 on recovery, got " + state.rightArmPitch);
        assertTrue(Math.abs(state.leftArmPitch) < 0.20f, "Left arm should settle back near 0 on recovery, got " + state.leftArmPitch);
        assertTrue(Math.abs(state.headPitch) < 0.15f, "Head should settle back near 0 on recovery, got " + state.headPitch);
    }

    @Test
    void mobRagdollProfilesSimulateDropTumbleSettleAndRoundTripSyncPayload() {
        PhysicsShapeProfile villager = MobRagdollManager.buildProfileForEntity(0.6f, 1.95f, false);
        PhysicsShapeProfile cow = MobRagdollManager.buildProfileForEntity(0.9f, 1.4f, false);
        PhysicsShapeProfile slime = MobRagdollManager.buildProfileForEntity(1.0f, 1.0f, true);

        assertEquals(PhysicsShapeType.HUMANOID, villager.shapeType());
        assertEquals(PhysicsShapeType.BOX, cow.shapeType());
        assertEquals(PhysicsShapeType.BOX, slime.shapeType());
        assertTrue(slime.restitution() > cow.restitution(), "Slime profile should be bouncier than cow");

        // Drop a tumbling villager ragdoll onto a flat floor at y = 0 and verify it lands & sleeps cleanly
        RigidBodyState body = new RigidBodyState();
        body.comPosition.set(0.0, 5.0, 0.0);
        body.linearVelocity.set(3.0, 1.0, 0.0);
        body.angularVelocity.set(3.5f, 1.0f, -2.5f);
        AABB floor = new AABB(-50.0, -1.0, -50.0, 50.0, 0.0, 50.0);

        boolean settled = false;
        for (int t = 0; t < 240; t++) {
            if (RigidBodyPhysicsEngine.stepTick(body, villager, (box, out) -> {
                if (box.intersects(floor)) {
                    out.add(floor);
                }
            })) {
                settled = true;
                break;
            }
        }
        assertTrue(settled, "Tumbling mob ragdoll should settle cleanly on the floor");
        assertTrue(body.comPosition.y >= 0.10, "Settled ragdoll COM must remain above ground plane");

        // Upright recovery target preserves horizontal facing and aligns local up to +Y
        Quaternionf uprightTarget = MobRagdollManager.computeUprightTargetOrientation(body.orientation);
        Vector3f up = uprightTarget.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        assertEquals(1.0f, up.y, 1.0e-4f, "Recovery target orientation must be upright");

        // MobRagdollSyncPayload StreamCodec round-trip
        ModNetworking.MobRagdollSyncPayload in = new ModNetworking.MobRagdollSyncPayload(
                42, true, true,
                0.1f, 0.2f, 0.3f, 0.9f,
                1.5f, -4.2f, 0.8f,
                0.4f, -1.1f, 2.3f,
                0.35f, 0.975f, 0.25f
        );
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        ModNetworking.MobRagdollSyncPayload.STREAM_CODEC.encode(buf, in);
        ModNetworking.MobRagdollSyncPayload out = ModNetworking.MobRagdollSyncPayload.STREAM_CODEC.decode(buf);
        assertEquals(in, out);
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void resolveSafeStandingYLiftsOutOfFloorSlopSlabsAndLedgesWithoutClippingCeiling() {
        AABB floorBlock = new AABB(0.0, 63.0, 0.0, 1.0, 64.0, 1.0);
        AABB slabBlock = new AABB(0.0, 64.0, 0.0, 1.0, 64.5, 1.0);
        AABB ceilingBlock = new AABB(0.0, 65.0, 0.0, 1.0, 66.0, 1.0);

        // 1. 2mm rigid-body penetration slop on flat ground -> lifts cleanly above 64.0
        AABB slopBox = new AABB(0.1, 63.998, 0.1, 0.9, 65.298, 0.9);
        double safeSlop = MobRagdollManager.resolveSafeStandingY(slopBox, List.of(floorBlock), 0.15);
        assertEquals(64.001, safeSlop, 1.0e-5, "Must clear 2mm floor penetration slop above block top 64.0");

        // 2. Slab penetration -> lifts cleanly above slab top 64.5
        AABB slabMob = new AABB(0.1, 64.48, 0.1, 0.9, 65.78, 0.9);
        double safeSlab = MobRagdollManager.resolveSafeStandingY(slabMob, List.of(slabBlock), 0.15);
        assertEquals(64.501, safeSlab, 1.0e-5, "Must clear slab penetration above 64.5");

        // 3. Deeper grass ledge overlap with maxStepUp = 1.05 -> lifts cleanly above 64.0
        AABB ledgeMob = new AABB(0.1, 63.55, 0.1, 0.9, 64.85, 0.9);
        double safeLedge = MobRagdollManager.resolveSafeStandingY(ledgeMob, List.of(floorBlock), 1.05);
        assertEquals(64.001, safeLedge, 1.0e-5, "Must lift mob out of ledge overlap up to 1.05 blocks");

        // 4. Already cleanly above floor -> unchanged
        AABB cleanBox = new AABB(0.1, 64.01, 0.1, 0.9, 65.31, 0.9);
        double safeClean = MobRagdollManager.resolveSafeStandingY(cleanBox, List.of(floorBlock), 1.05);
        assertEquals(64.01, safeClean, 1.0e-6, "Clean position above floor must not shift");

        // 5. Low ceiling guard -> must NOT lift into solid ceiling
        double safeCeiling = MobRagdollManager.resolveSafeStandingY(
                ledgeMob, List.of(floorBlock, ceilingBlock), 1.05);
        assertEquals(63.55, safeCeiling, 1.0e-6, "Low ceiling must prevent lifting mob's head into ceiling");
    }

    private static void assertFiniteLimbs(RagdollLimbPhysics.LimbState s) {
        assertTrue(Float.isFinite(s.headPitch) && Float.isFinite(s.headRoll) && Float.isFinite(s.headYaw));
        assertTrue(Float.isFinite(s.rightArmPitch) && Float.isFinite(s.rightArmRoll));
        assertTrue(Float.isFinite(s.leftArmPitch) && Float.isFinite(s.leftArmRoll));
        assertTrue(Float.isFinite(s.rightLegPitch) && Float.isFinite(s.rightLegRoll));
        assertTrue(Float.isFinite(s.leftLegPitch) && Float.isFinite(s.leftLegRoll));
        assertTrue(Float.isFinite(s.tailPitch) && Float.isFinite(s.tailYaw));
    }
}
