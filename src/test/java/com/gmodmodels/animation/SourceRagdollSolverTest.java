package com.gmodmodels.animation;

import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.common.physics.VoxelCollider;
import com.gmodmodels.source.model.SourceBone;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SourceRagdollSolverTest {

    private static final VoxelCollider FLAT_FLOOR_Y0 = (queryBox, outBoxes) -> {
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

    private static final class TestRig {
        final List<SourceBone> bones;
        final Matrix4f[] bindWorld;

        TestRig(List<SourceBone> bones, Matrix4f[] bindWorld) {
            this.bones = bones;
            this.bindWorld = bindWorld;
        }

        ModelPoseResult freshPose() {
            Matrix4f[] world = new Matrix4f[bones.size()];
            Matrix4f[] skin = new Matrix4f[bones.size()];
            for (int i = 0; i < bones.size(); i++) {
                world[i] = new Matrix4f(bindWorld[i]);
                skin[i] = new Matrix4f(bindWorld[i]);
            }
            return new ModelPoseResult(skin, world, Map.of());
        }
    }

    /**
     * Builds a realistic ValveBiped humanoid + 3-segment cat tail rig (1.40m tall, facing +Z, +X left).
     */
    private static TestRig buildHumanoidWithTailRig() {
        List<SourceBone> bones = new ArrayList<>();
        List<Vector3f> positions = new ArrayList<>();

        addBone(bones, positions, "ValveBiped.Bip01_Pelvis", -1, 0.0f, 0.72f, 0.0f);      // 0
        addBone(bones, positions, "ValveBiped.Bip01_Spine", 0, 0.0f, 0.84f, 0.0f);        // 1
        addBone(bones, positions, "ValveBiped.Bip01_Spine2", 1, 0.0f, 1.04f, 0.0f);       // 2
        addBone(bones, positions, "ValveBiped.Bip01_Neck1", 2, 0.0f, 1.16f, 0.0f);        // 3
        addBone(bones, positions, "ValveBiped.Bip01_Head1", 3, 0.0f, 1.26f, 0.02f);       // 4

        // Left arm (+X)
        addBone(bones, positions, "ValveBiped.Bip01_L_UpperArm", 2, 0.16f, 1.08f, 0.0f);  // 5
        addBone(bones, positions, "ValveBiped.Bip01_L_Forearm", 5, 0.22f, 0.84f, 0.02f);  // 6
        addBone(bones, positions, "ValveBiped.Bip01_L_Hand", 6, 0.20f, 0.62f, 0.06f);     // 7

        // Right arm (-X)
        addBone(bones, positions, "ValveBiped.Bip01_R_UpperArm", 2, -0.16f, 1.08f, 0.0f); // 8
        addBone(bones, positions, "ValveBiped.Bip01_R_Forearm", 8, -0.22f, 0.84f, 0.02f); // 9
        addBone(bones, positions, "ValveBiped.Bip01_R_Hand", 9, -0.20f, 0.62f, 0.06f);    // 10

        // Left leg (+X)
        addBone(bones, positions, "ValveBiped.Bip01_L_Thigh", 0, 0.09f, 0.68f, 0.0f);     // 11
        addBone(bones, positions, "ValveBiped.Bip01_L_Calf", 11, 0.09f, 0.36f, -0.02f);   // 12
        addBone(bones, positions, "ValveBiped.Bip01_L_Foot", 12, 0.09f, 0.04f, 0.02f);    // 13

        // Right leg (-X)
        addBone(bones, positions, "ValveBiped.Bip01_R_Thigh", 0, -0.09f, 0.68f, 0.0f);    // 14
        addBone(bones, positions, "ValveBiped.Bip01_R_Calf", 14, -0.09f, 0.36f, -0.02f);  // 15
        addBone(bones, positions, "ValveBiped.Bip01_R_Foot", 15, -0.09f, 0.04f, 0.02f);   // 16

        // 3-segment tail sticking backward (-Z)
        addBone(bones, positions, "Cat_Tail_01", 0, 0.0f, 0.70f, -0.10f);                 // 17
        addBone(bones, positions, "Cat_Tail_02", 17, 0.0f, 0.72f, -0.28f);                // 18
        addBone(bones, positions, "Cat_Tail_03", 18, 0.0f, 0.78f, -0.46f);                // 19

        Matrix4f[] bindWorld = new Matrix4f[bones.size()];
        for (int i = 0; i < bones.size(); i++) {
            bindWorld[i] = new Matrix4f().translation(positions.get(i));
        }
        return new TestRig(bones, bindWorld);
    }

    private static void addBone(List<SourceBone> bones, List<Vector3f> pos, String name, int parent, float x, float y, float z) {
        bones.add(new SourceBone(bones.size(), name, parent, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null));
        pos.add(new Vector3f(x, y, z));
    }

    @Test
    void proneRagdollCollidesEveryBodyPartAndTailAgainstFloorWithoutFloatingOrClipping() {
        TestRig rig = buildHumanoidWithTailRig();
        SourceRagdollSolver solver = new SourceRagdollSolver(rig.bones, rig.bindWorld, 0.12f, 42);
        assertTrue(solver.isSupported());
        assertEquals(3, solver.getTailBoneCount());

        // Lie flat belly-down (+Z local rotated to -Y world -> +90 deg around X) at y = 0
        Quaternionf prone = new Quaternionf().rotateX((float) (Math.PI / 2.0)).normalize();
        Vector3f entityPos = new Vector3f(0.0f, 0.0f, 0.0f);
        Vector3f localCom = new Vector3f(0.0f, 0.70f, 0.0f);
        float comHeight = 0.12f;

        ModelPoseResult pose = rig.freshPose();
        for (int frame = 0; frame < 90; frame++) {
            solver.step(
                    1.0f / 60.0f,
                    entityPos, comHeight, localCom, prone,
                    new Vector3f(), new Vector3f(),
                    false, true, 0.0f,
                    pose, FLAT_FLOOR_Y0
            );
        }

        // Every active node must stay on or above floor (no clipping through stone!)
        for (int n = 0; n < 15 + 4; n++) {
            if (!solver.isNodeActive(n)) {
                continue;
            }
            Vector3f p = solver.getNodePosition(n);
            float r = solver.getNodeRadius(n);
            assertTrue(Float.isFinite(p.x) && Float.isFinite(p.y) && Float.isFinite(p.z), "Node " + n + " must be finite");
            assertTrue(p.y >= r - 0.015f,
                    "Node " + n + " penetrated floor: y=" + p.y + ", radius=" + r);
        }

        // Arms, legs, head, and tail must settle close to the floor (not hovering high in mid-air!)
        assertTrue(solver.getNodePosition(SourceRagdollSolver.NODE_HEAD).y < 0.22f,
                "Head must rest near floor, y=" + solver.getNodePosition(SourceRagdollSolver.NODE_HEAD).y);
        assertTrue(solver.getNodePosition(SourceRagdollSolver.NODE_L_HAND).y < 0.18f,
                "Left hand must rest on floor, y=" + solver.getNodePosition(SourceRagdollSolver.NODE_L_HAND).y);
        assertTrue(solver.getNodePosition(SourceRagdollSolver.NODE_R_HAND).y < 0.18f,
                "Right hand must rest on floor, y=" + solver.getNodePosition(SourceRagdollSolver.NODE_R_HAND).y);
        assertTrue(solver.getNodePosition(SourceRagdollSolver.NODE_L_FOOT).y < 0.18f,
                "Left foot must rest on floor, y=" + solver.getNodePosition(SourceRagdollSolver.NODE_L_FOOT).y);
        assertTrue(solver.getNodePosition(SourceRagdollSolver.NODE_R_FOOT).y < 0.18f,
                "Right foot must rest on floor, y=" + solver.getNodePosition(SourceRagdollSolver.NODE_R_FOOT).y);

        // Tail tip must droop down toward the floor instead of sticking straight up at +0.60m!
        Vector3f tailTip = solver.getNodePosition(15 + 3);
        assertTrue(tailTip.y < 0.30f, "Tail tip must droop toward floor instead of sticking up rigidly, y=" + tailTip.y);

        // Apply pose and verify skinning matrix invariant and zero NaN
        ModelPoseResult outPose = rig.freshPose();
        solver.applyToPose(outPose, entityPos, comHeight, localCom, prone, 1.0f);
        for (int i = 0; i < rig.bones.size(); i++) {
            Matrix4f w = outPose.worldBoneMatrices()[i];
            Matrix4f s = outPose.skinningMatrices()[i];
            assertEquals(w, s, "Skinning matrix must track world matrix delta for bone " + i);
            assertTrue(Float.isFinite(w.m30()) && Float.isFinite(w.m31()) && Float.isFinite(w.m32()));
        }
    }

    @Test
    void overhangingLimbsDrapeDownIntoHoleWhileSupportedBodyStaysOnLedge() {
        TestRig rig = buildHumanoidWithTailRig();
        SourceRagdollSolver solver = new SourceRagdollSolver(rig.bones, rig.bindWorld, 0.12f, 7);

        // Floor only exists for z >= -0.15; z < -0.15 is a drop/hole down to y = -3!
        VoxelCollider ledgeWithHole = (queryBox, outBoxes) -> {
            AABB ledge = new AABB(-5.0, -1.0, -0.15, 5.0, 0.0, 5.0);
            if (queryBox.intersects(ledge)) {
                outBoxes.add(ledge);
            }
        };

        // Prone body (+Y spine points toward +Z, feet point toward -Z over the hole!)
        Quaternionf prone = new Quaternionf().rotateX((float) (Math.PI / 2.0)).normalize();
        Vector3f entityPos = new Vector3f(0.0f, 0.0f, 0.0f);
        Vector3f localCom = new Vector3f(0.0f, 0.70f, 0.0f);
        float comHeight = 0.12f;

        ModelPoseResult pose = rig.freshPose();
        for (int frame = 0; frame < 75; frame++) {
            solver.step(
                    1.0f / 60.0f,
                    entityPos, comHeight, localCom, prone,
                    new Vector3f(), new Vector3f(),
                    false, true, 0.0f,
                    pose, ledgeWithHole
            );
        }

        // Chest & head are over solid stone (z > 0) -> stay above y = 0
        assertTrue(solver.getNodePosition(SourceRagdollSolver.NODE_CHEST).y > 0.05f,
                "Supported chest must stay above ledge floor");
        assertTrue(solver.getNodePosition(SourceRagdollSolver.NODE_HEAD).y > 0.05f,
                "Supported head must stay above ledge floor");

        // Feet overhang the hole (z < -0.15) -> must droop down below y = 0 into the hole!
        float lFootY = solver.getNodePosition(SourceRagdollSolver.NODE_L_FOOT).y;
        float rFootY = solver.getNodePosition(SourceRagdollSolver.NODE_R_FOOT).y;
        assertTrue(lFootY < -0.05f && rFootY < -0.05f,
                "Overhanging feet should droop down into the hole, got lFootY=" + lFootY + ", rFootY=" + rFootY);
    }

    @Test
    void heldGravityGunShakeWhipsLimbsInWorldSpaceAndStopsAtWalls() {
        TestRig rig = buildHumanoidWithTailRig();
        SourceRagdollSolver solver = new SourceRagdollSolver(rig.bones, rig.bindWorld, 0.12f, 11);

        Quaternionf upright = new Quaternionf();
        Vector3f localCom = new Vector3f(0.0f, 0.70f, 0.0f);
        float comHeight = 0.70f;
        ModelPoseResult pose = rig.freshPose();

        // Prime stationary hold at y = 3.0
        for (int i = 0; i < 15; i++) {
            solver.step(1.0f / 60.0f, new Vector3f(0.0f, 3.0f, 0.0f), comHeight, localCom, upright,
                    new Vector3f(), new Vector3f(), true, false, 0.0f, pose, null);
        }

        // Accelerate rapidly downward (a_y ~ -110 m/s^2, faster than freefall) -> hands fling UP relative to shoulders!
        float y = 3.0f;
        float vy = 0.0f;
        float dt = 1.0f / 60.0f;
        for (int i = 0; i < 12; i++) {
            vy -= 110.0f * dt;
            y += vy * dt;
            solver.step(dt, new Vector3f(0.0f, y, 0.0f), comHeight, localCom, upright,
                    new Vector3f(0.0f, vy, 0.0f), new Vector3f(), true, false, 0.0f, pose, null);
        }
        float handRelShoulderAfterSlam = solver.getNodePosition(SourceRagdollSolver.NODE_L_HAND).y
                - solver.getNodePosition(SourceRagdollSolver.NODE_L_SHOULDER).y;

        // Accelerate rapidly upward (a_y ~ +140 m/s^2) -> hands whip DOWN below shoulders!
        for (int i = 0; i < 12; i++) {
            vy += 140.0f * dt;
            y += vy * dt;
            solver.step(dt, new Vector3f(0.0f, y, 0.0f), comHeight, localCom, upright,
                    new Vector3f(0.0f, vy, 0.0f), new Vector3f(), true, false, 0.0f, pose, null);
        }
        float handRelShoulderAfterYank = solver.getNodePosition(SourceRagdollSolver.NODE_L_HAND).y
                - solver.getNodePosition(SourceRagdollSolver.NODE_L_SHOULDER).y;

        assertTrue(handRelShoulderAfterSlam > handRelShoulderAfterYank + 0.25f,
                "Slamming down should lift hands relative to shoulders compared to yanking up: slam="
                        + handRelShoulderAfterSlam + ", yank=" + handRelShoulderAfterYank);

        // Wall collision check: wall at x >= 0.30 blocks limbs from penetrating
        VoxelCollider rightWall = (queryBox, outBoxes) -> {
            AABB wall = new AABB(0.30, -5.0, -5.0, 1.30, 10.0, 5.0);
            if (queryBox.intersects(wall)) {
                outBoxes.add(wall);
            }
        };
        for (int i = 0; i < 20; i++) {
            solver.step(1.0f / 60.0f, new Vector3f(0.10f, 2.0f, 0.0f), comHeight, localCom, upright,
                    new Vector3f(4.0f, 0.0f, 0.0f), new Vector3f(), true, false, 0.0f, pose, rightWall);
        }
        float handX = solver.getNodePosition(SourceRagdollSolver.NODE_L_HAND).x;
        float handR = solver.getNodeRadius(SourceRagdollSolver.NODE_L_HAND);
        assertTrue(handX <= 0.30f - handR + 0.02f,
                "Wall must prevent hand from clipping through x=0.30: handX=" + handX + ", r=" + handR);

        // Zero weight recovery leaves original pose completely untouched
        ModelPoseResult pristine = rig.freshPose();
        Matrix4f handBefore = new Matrix4f(pristine.worldBoneMatrices()[7]);
        solver.applyToPose(pristine, new Vector3f(0.10f, 2.0f, 0.0f), comHeight, localCom, upright, 0.0f);
        assertEquals(handBefore, pristine.worldBoneMatrices()[7]);
    }
}
