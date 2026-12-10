package com.gmodmodels.animation;

import com.gmodmodels.animation.SkeletonSolver.SolvedSkeleton;
import com.gmodmodels.api.AnimationServiceRegistry;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SkeletonSolverTest {

    @Test
    void bindPoseIdentityInvariantHoldsAcrossHierarchy() {
        Vector3f rootPos = new Vector3f(0.0f, 0.0f, 36.0f);
        Quaternionf rootRot = new Quaternionf().rotateZ((float) Math.toRadians(30.0));
        Matrix4f rootBind = new Matrix4f().translationRotate(rootPos, rootRot);
        Matrix4f rootPoseToBone = new Matrix4f(rootBind).invert();

        Vector3f childPos = new Vector3f(4.0f, -2.0f, 12.0f);
        Quaternionf childRot = new Quaternionf().rotateX((float) Math.toRadians(20.0)).rotateY((float) Math.toRadians(-15.0));
        Matrix4f childBind = new Matrix4f(rootBind).mul(new Matrix4f().translationRotate(childPos, childRot));
        Matrix4f childPoseToBone = new Matrix4f(childBind).invert();

        SourceBone b0 = new SourceBone(0, "root", -1, rootPos, rootRot, rootPoseToBone, 0, null);
        SourceBone b1 = new SourceBone(1, "child", 0, childPos, childRot, childPoseToBone, 0, null);

        LoadedSourceModel model = new LoadedSourceModel(
                "test:hierarchy",
                "Hierarchy",
                List.of(b0, b1),
                List.of(),
                List.of(),
                new int[0][],
                List.of(),
                List.of(),
                List.of(),
                0.025f,
                -90.0f,
                new Vector3f(0.0f, 1.6f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );

        EntityAnimInput input = new EntityAnimInput(
                0.0f, 0.05f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0.0f,
                ModelAppearanceConfig.DEFAULT.withScale(2.0f)
        );

        SolvedSkeleton solved = SkeletonSolver.solve(model, input, null, null);
        Matrix4f expectedRootBasis = SkeletonSolver.computeRootBasis(model, input);

        assertEquals(2, solved.worldBoneMatrices().length);
        assertEquals(2, solved.skinningMatrices().length);
        assertMatrixEquals(expectedRootBasis, solved.skinningMatrices()[0], 1e-4f);
        assertMatrixEquals(expectedRootBasis, solved.skinningMatrices()[1], 1e-4f);

        // Source Z-up vertex (0, 0, 20) transformed by skinning matrix -> MC Y-up (0, 20 * 0.025 * 2.0, 0) = (0, 1.0, 0)
        Vector3f transformed = solved.skinningMatrices()[1].transformPosition(new Vector3f(0.0f, 0.0f, 20.0f));
        assertEquals(0.0f, transformed.x, 1e-4f);
        assertEquals(1.0f, transformed.y, 1e-4f);
        assertEquals(0.0f, transformed.z, 1e-4f);
    }

    @Test
    void sequencePlayerInterpolatesLoopingAndFallsBackCleanly() {
        SourceBone root = new SourceBone(0, "root", -1, new Vector3f(0, 0, 0), new Quaternionf(), new Matrix4f(), 0, null);
        SourceBoneKeyframe kf0 = new SourceBoneKeyframe(
                Map.of(0, new Vector3f(0.0f, 0.0f, 0.0f)),
                Map.of(0, new Quaternionf())
        );
        SourceBoneKeyframe kf1 = new SourceBoneKeyframe(
                Map.of(0, new Vector3f(10.0f, 0.0f, 0.0f)),
                Map.of(0, new Quaternionf().rotateY((float) Math.toRadians(90.0)))
        );
        SourceSequence seq = new SourceSequence("spin", 10.0f, SourceSequence.STUDIO_LOOPING, List.of(kf0, kf1));

        LoadedSourceModel model = new LoadedSourceModel(
                "test:seq",
                "Seq",
                List.of(root),
                List.of(),
                List.of(),
                new int[0][],
                List.of(),
                List.of(seq),
                List.of(),
                1.0f,
                0.0f,
                new Vector3f(),
                new Vector3f(),
                new Vector3f()
        );

        Vector3f[] pos = new Vector3f[]{new Vector3f()};
        Quaternionf[] rot = new Quaternionf[]{new Quaternionf()};

        // At 0.05s with 10fps -> frame 0.5 -> halfway between kf0 and kf1
        assertTrue(MdlSequencePlayer.sample(model, seq, 0.05f, pos, rot));
        assertEquals(5.0f, pos[0].x, 1e-4f);
        float expectedAngle = (float) Math.toRadians(45.0);
        assertEquals((float) Math.sin(expectedAngle / 2.0), rot[0].y, 1e-4f);

        // Seamless loop wrap from kf1 back toward kf0 at 0.15s (frame 1.5)
        assertTrue(MdlSequencePlayer.sample(model, seq, 0.15f, pos, rot));
        assertEquals(5.0f, pos[0].x, 1e-4f);

        // Missing sequence returns false
        assertFalse(MdlSequencePlayer.sampleByName(model, "missing_seq", 0.1f, true, pos, rot));
    }

    @Test
    void bootstrapAndServiceLruEvictionWork() {
        AnimationModuleBootstrap.init();
        assertNotNull(AnimationServiceRegistry.get());
        assertInstanceOf(GModAnimationService.class, AnimationServiceRegistry.get());

        GModAnimationService service = new GModAnimationService(16);
        SourceBone root = new SourceBone(0, "root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        LoadedSourceModel model = new LoadedSourceModel(
                "test:lru", "LRU", List.of(root), List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(), 1.0f, 0.0f, new Vector3f(), new Vector3f(), new Vector3f()
        );
        EntityAnimInput input = new EntityAnimInput(
                1.0f, 0.05f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0.0f, ModelAppearanceConfig.DEFAULT
        );

        for (int i = 0; i < 30; i++) {
            ModelPoseResult result = service.evaluate("inst-" + i, model, input);
            assertEquals(1, result.skinningMatrices().length);
        }
        assertEquals(16, service.trackedInstanceCount());

        service.evictInstance("inst-29");
        assertEquals(15, service.trackedInstanceCount());
        service.clearAll();
        assertEquals(0, service.trackedInstanceCount());
    }

    @Test
    void yawOffsetDegRotatesRootBasisAndKeepsProceduralAnimationAligned() {
        // Minimal ValveBiped leg rig in Source Z-up (+X forward, +Y left, +Z up), rootYawOffsetDeg = -90 -> MC +Z forward
        SourceBone pelvis = makeBone(0, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, 0, 38), new Matrix4f());
        Matrix4f pelvisBind = new Matrix4f(pelvis.poseToBone()).invert();
        SourceBone lThigh = makeBone(1, "ValveBiped.Bip01_L_Thigh", 0, new Vector3f(0, 4, -2), pelvisBind);
        Matrix4f lThighBind = new Matrix4f(lThigh.poseToBone()).invert();
        SourceBone lCalf = makeBone(2, "ValveBiped.Bip01_L_Calf", 1, new Vector3f(0, 0, -17), lThighBind);
        Matrix4f lCalfBind = new Matrix4f(lCalf.poseToBone()).invert();
        SourceBone lFoot = makeBone(3, "ValveBiped.Bip01_L_Foot", 2, new Vector3f(0, 0, -17), lCalfBind);

        SourceBone rThigh = makeBone(4, "ValveBiped.Bip01_R_Thigh", 0, new Vector3f(0, -4, -2), pelvisBind);
        Matrix4f rThighBind = new Matrix4f(rThigh.poseToBone()).invert();
        SourceBone rCalf = makeBone(5, "ValveBiped.Bip01_R_Calf", 4, new Vector3f(0, 0, -17), rThighBind);
        Matrix4f rCalfBind = new Matrix4f(rCalf.poseToBone()).invert();
        SourceBone rFoot = makeBone(6, "ValveBiped.Bip01_R_Foot", 5, new Vector3f(0, 0, -17), rCalfBind);

        LoadedSourceModel model = new LoadedSourceModel(
                "test:yaw_offset", "YawOffset",
                List.of(pelvis, lThigh, lCalf, lFoot, rThigh, rCalf, rFoot),
                List.of(), List.of(), new int[0][], List.of(), List.of(), List.of(),
                0.025f, -90.0f,
                new Vector3f(0.0f, 1.6f, 0.0f), new Vector3f(-0.3f, 0.0f, -0.3f), new Vector3f(0.3f, 1.8f, 0.3f)
        );

        // 1. Check exact root basis rotation for 0 deg, +90 deg (-90 around Y), and -90 deg (+90 around Y)
        // Source +X (40, 0, 0) * 0.025 = 1.0 block along character forward
        EntityAnimInput inZero = animInput(0.0f, 0.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(0.0f));
        EntityAnimInput inPlus90 = animInput(0.0f, 0.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(90.0f));
        EntityAnimInput inMinus90 = animInput(0.0f, 0.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(-90.0f));

        Vector3f fwdZero = SkeletonSolver.computeRootBasis(model, inZero).transformPosition(new Vector3f(40.0f, 0.0f, 0.0f));
        Vector3f fwdPlus90 = SkeletonSolver.computeRootBasis(model, inPlus90).transformPosition(new Vector3f(40.0f, 0.0f, 0.0f));
        Vector3f fwdMinus90 = SkeletonSolver.computeRootBasis(model, inMinus90).transformPosition(new Vector3f(40.0f, 0.0f, 0.0f));

        assertEquals(0.0f, fwdZero.x, 1e-4f);
        assertEquals(0.0f, fwdZero.y, 1e-4f);
        assertEquals(1.0f, fwdZero.z, 1e-4f);

        assertEquals(-1.0f, fwdPlus90.x, 1e-4f);
        assertEquals(0.0f, fwdPlus90.y, 1e-4f);
        assertEquals(0.0f, fwdPlus90.z, 1e-4f);

        assertEquals(1.0f, fwdMinus90.x, 1e-4f);
        assertEquals(0.0f, fwdMinus90.y, 1e-4f);
        assertEquals(0.0f, fwdMinus90.z, 1e-4f);

        // 2. Verify ProceduralValveBipedAnimator + GModAnimationService swings legs along the rotated forward axis
        GModAnimationService service = new GModAnimationService(16, () -> AnimationTransitionSettings.NONE);

        ModelPoseResult walkPlus90 = service.evaluate("yaw-p90", model,
                animInput(0.0f, 1.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(90.0f)));
        Vector3f lFootP90 = walkPlus90.worldBoneMatrices()[3].getTranslation(new Vector3f());
        Vector3f rFootP90 = walkPlus90.worldBoneMatrices()[6].getTranslation(new Vector3f());
        // With +90 yawOffsetDeg, forward is -X: left leg swings forward (-X), right leg swings back (+X)
        assertTrue(lFootP90.x < -0.15f, "Expected left foot to swing forward along -X, got " + lFootP90.x);
        assertTrue(rFootP90.x > 0.15f, "Expected right foot to swing backward along +X, got " + rFootP90.x);

        ModelPoseResult walkMinus90 = service.evaluate("yaw-m90", model,
                animInput(0.0f, 1.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(-90.0f)));
        Vector3f lFootM90 = walkMinus90.worldBoneMatrices()[3].getTranslation(new Vector3f());
        Vector3f rFootM90 = walkMinus90.worldBoneMatrices()[6].getTranslation(new Vector3f());
        // With -90 yawOffsetDeg, forward is +X: left leg swings forward (+X), right leg swings back (-X)
        assertTrue(lFootM90.x > 0.15f, "Expected left foot to swing forward along +X, got " + lFootM90.x);
        assertTrue(rFootM90.x < -0.15f, "Expected right foot to swing backward along -X, got " + rFootM90.x);
    }

    private static SourceBone makeBone(int idx, String name, int parent, Vector3f localPos, Matrix4f parentBind) {
        Matrix4f bind = new Matrix4f(parentBind).mul(new Matrix4f().translation(localPos));
        return new SourceBone(idx, name, parent, localPos, new Quaternionf(), new Matrix4f(bind).invert(), 0, null);
    }

    private static EntityAnimInput animInput(float limbSwing, float limbSwingAmt, ModelAppearanceConfig cfg) {
        return new EntityAnimInput(
                0.0f, 0.05f, limbSwing, limbSwingAmt, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0.0f, cfg
        );
    }

    private static void assertMatrixEquals(Matrix4f expected, Matrix4f actual, float eps) {
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                assertEquals(expected.get(col, row), actual.get(col, row), eps,
                        "Mismatch at (" + col + "," + row + ")");
            }
        }
    }
}
