package com.gmodmodels.animation;

import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.source.model.JiggleBoneParams;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JiggleBoneSimulatorTest {

    @Test
    void rigidJiggleBoneDeflectsAndRespectsLengthAndAngleConstraints() {
        JiggleBoneParams params = new JiggleBoneParams(
                JiggleBoneParams.IS_RIGID | JiggleBoneParams.HAS_ANGLE_CONSTRAINT,
                0.5f, 1.0f,
                30.0f, 2.0f,
                30.0f, 2.0f,
                0.0f, 0.0f,
                0.35f, // ~20 deg cone limit
                0, 0, 0, 0,
                0, 0, 0, 0,
                0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0
        );
        LoadedSourceModel model = createSingleJiggleModel(params);
        JiggleBoneSimulator sim = new JiggleBoneSimulator();

        // Frame 0: initialize at origin
        EntityAnimInput input0 = inputAt(new Vector3f(0.0f, 0.0f, 0.0f), 0.05f);
        SkeletonSolver.SolvedSkeleton s0 = SkeletonSolver.solve(model, input0, null, null);
        sim.simulate("ent-1", model, input0, 0.05f, s0.worldBoneMatrices(), s0.skinningMatrices());

        // Frame 1..5: move entity laterally within teleport threshold (1.5 blocks/tick) with large dt clamped
        EntityAnimInput input1 = inputAt(new Vector3f(1.5f, 0.0f, 0.0f), 2.0f);
        SkeletonSolver.SolvedSkeleton s1 = SkeletonSolver.solve(model, input1, null, null);
        Matrix4f restMat = new Matrix4f(s1.worldBoneMatrices()[1]);
        sim.simulate("ent-1", model, input1, 2.0f, s1.worldBoneMatrices(), s1.skinningMatrices());

        Vector3f restFwd = colVec(restMat, 2);
        Vector3f simFwd = colVec(s1.worldBoneMatrices()[1], 2);
        float angle = (float) Math.acos(Math.max(-1.0f, Math.min(1.0f, restFwd.dot(simFwd))));
        assertTrue(angle > 1e-3f, "Jiggle bone should deflect behind lateral movement");
        assertTrue(angle <= 0.35f + 1e-3f, "Angle constraint must clamp deflection within angleLimit");
    }

    @Test
    void teleportGuardSnapsTipToRestWhenMovingMoreThanThreeBlocks() {
        JiggleBoneParams params = new JiggleBoneParams(
                JiggleBoneParams.IS_FLEXIBLE | JiggleBoneParams.HAS_BASE_SPRING,
                0.5f, 1.0f,
                40.0f, 1.0f,
                40.0f, 1.0f,
                40.0f, 1.0f,
                1.0f,
                0, 0, 0, 0,
                0, 0, 0, 0,
                1.0f, 80.0f, 2.0f,
                -0.2f, 0.2f, 0.0f,
                -0.2f, 0.2f, 0.0f,
                -0.2f, 0.2f, 0.0f
        );
        LoadedSourceModel model = createSingleJiggleModel(params);
        JiggleBoneSimulator sim = new JiggleBoneSimulator();

        EntityAnimInput i0 = inputAt(new Vector3f(0, 0, 0), 0.05f);
        SkeletonSolver.SolvedSkeleton s0 = SkeletonSolver.solve(model, i0, null, null);
        sim.simulate("tp-ent", model, i0, 0.05f, s0.worldBoneMatrices(), s0.skinningMatrices());

        // Move 1.0 block to induce deflection
        EntityAnimInput i1 = inputAt(new Vector3f(1.0f, 0, 0), 0.05f);
        SkeletonSolver.SolvedSkeleton s1 = SkeletonSolver.solve(model, i1, null, null);
        sim.simulate("tp-ent", model, i1, 0.05f, s1.worldBoneMatrices(), s1.skinningMatrices());

        // Now teleport +20 blocks (> 3.0 blocks threshold)
        EntityAnimInput i2 = inputAt(new Vector3f(21.0f, 0, 0), 0.05f);
        SkeletonSolver.SolvedSkeleton s2 = SkeletonSolver.solve(model, i2, null, null);
        Matrix4f expectedRest = new Matrix4f(s2.worldBoneMatrices()[1]);
        sim.simulate("tp-ent", model, i2, 0.05f, s2.worldBoneMatrices(), s2.skinningMatrices());

        Vector3f expectedPos = expectedRest.getTranslation(new Vector3f());
        Vector3f actualPos = s2.worldBoneMatrices()[1].getTranslation(new Vector3f());
        assertEquals(expectedPos.x, actualPos.x, 1e-4f);
        assertEquals(expectedPos.y, actualPos.y, 1e-4f);
        assertEquals(expectedPos.z, actualPos.z, 1e-4f);
        assertEquals(colVec(expectedRest, 2).dot(colVec(s2.worldBoneMatrices()[1], 2)), 1.0f, 1e-4f);
    }

    @Test
    void yawAndPitchConstraintsStayWithinBounds() {
        JiggleBoneParams params = new JiggleBoneParams(
                JiggleBoneParams.IS_RIGID | JiggleBoneParams.HAS_YAW_CONSTRAINT | JiggleBoneParams.HAS_PITCH_CONSTRAINT,
                0.5f, 2.0f,
                10.0f, 0.5f,
                10.0f, 0.5f,
                0.0f, 0.0f,
                0.0f,
                -0.2f, 0.2f, 0.1f, 0.2f,
                -0.15f, 0.15f, 0.1f, 0.2f,
                0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0
        );
        LoadedSourceModel model = createSingleJiggleModel(params);
        JiggleBoneSimulator sim = new JiggleBoneSimulator();

        Vector3f pos = new Vector3f();
        for (int step = 0; step < 10; step++) {
            pos.add(0.4f, 0.2f, 0.0f);
            EntityAnimInput input = inputAt(pos, 0.05f);
            SkeletonSolver.SolvedSkeleton s = SkeletonSolver.solve(model, input, null, null);
            Matrix4f rest = new Matrix4f(s.worldBoneMatrices()[1]);
            sim.simulate("clamp-ent", model, input, 0.05f, s.worldBoneMatrices(), s.skinningMatrices());

            Vector3f dir = colVec(s.worldBoneMatrices()[1], 2);
            float yaw = (float) Math.atan2(dir.dot(colVec(rest, 0)), dir.dot(colVec(rest, 2)));
            float pitch = (float) Math.atan2(dir.dot(colVec(rest, 1)), dir.dot(colVec(rest, 2)));
            assertTrue(yaw >= -0.21f && yaw <= 0.21f, "Yaw out of bounds: " + yaw);
            assertTrue(pitch >= -0.16f && pitch <= 0.16f, "Pitch out of bounds: " + pitch);
        }
    }

    private static LoadedSourceModel createSingleJiggleModel(JiggleBoneParams params) {
        SourceBone root = new SourceBone(0, "root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        Vector3f jPos = new Vector3f(0.0f, 0.0f, 1.5f);
        Matrix4f jBind = new Matrix4f().translation(jPos);
        SourceBone jiggle = new SourceBone(1, "jiggle_antenna", 0, jPos, new Quaternionf(), jBind.invert(), 0, params);

        return new LoadedSourceModel(
                "test:jiggle", "Jiggle", List.of(root, jiggle),
                List.of(), List.of(), new int[0][], List.of(), List.of(), List.of(),
                1.0f, 0.0f, new Vector3f(), new Vector3f(), new Vector3f()
        );
    }

    private static EntityAnimInput inputAt(Vector3f worldPos, float dt) {
        return new EntityAnimInput(
                1.0f, dt, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, false, false,
                worldPos, 0.0f, ModelAppearanceConfig.DEFAULT
        );
    }

    private static Vector3f colVec(Matrix4f mat, int col) {
        Vector4f v = mat.getColumn(col, new Vector4f());
        return new Vector3f(v.x, v.y, v.z).normalize();
    }
}
