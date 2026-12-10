package com.gmodmodels.animation;

import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.BitSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SourceHandAttachmentResolverTest {
    @TempDir
    Path tempDir;

    @Test
    void builtinDummyResolvesExplicitMdlAttachmentsAndScaleFreeThirdPersonMatrix() {
        SourceModelManager manager = new SourceModelManager(new SourceVfs(tempDir.resolve("gmod_models")));
        LoadedSourceModel dummy = manager.getOrLoad(SourceVfs.BUILTIN_MODEL_ID);
        assertNotNull(dummy);

        GModAnimationService anim = new GModAnimationService(16, () -> AnimationTransitionSettings.DEFAULT);
        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT
                .withModelId(SourceVfs.BUILTIN_MODEL_ID)
                .withPoseMode("A_POSE");
        EntityAnimInput input = new EntityAnimInput(
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, true, true,
                new Vector3f(), 0.0f, cfg
        );
        ModelPoseResult pose = anim.evaluate("test_dummy_fp", dummy, input);

        SourceHandAttachmentResolver.ResolvedHandGrip rightGrip =
                SourceHandAttachmentResolver.resolveHandGrip(dummy, pose, true);
        SourceHandAttachmentResolver.ResolvedHandGrip leftGrip =
                SourceHandAttachmentResolver.resolveHandGrip(dummy, pose, false);

        assertNotNull(rightGrip);
        assertNotNull(leftGrip);
        assertTrue(rightGrip.fromMdlAttachment());
        assertTrue(leftGrip.fromMdlAttachment());
        assertEquals("anim_attachment_RH", rightGrip.sourceName());
        assertEquals("anim_attachment_LH", leftGrip.sourceName());
        assertEquals(1.0f, rightGrip.orientation().lengthSquared(), 1e-4f);
        assertEquals(1.0f, leftGrip.orientation().lengthSquared(), 1e-4f);

        // Verify scale-free third-person item matrix (no 40x recommendedScale shrink)
        Matrix4f itemMat1x = SourceHandAttachmentResolver.computeThirdPersonItemMatrix(rightGrip, 1.0f);
        Matrix4f itemMat2x = SourceHandAttachmentResolver.computeThirdPersonItemMatrix(rightGrip, 2.0f);
        assertEquals(1.0f, itemMat1x.determinant(), 1e-3f);
        assertEquals(8.0f, itemMat2x.determinant(), 1e-2f);
    }

    @Test
    void customAliasAttachmentAppliesScaledOffsetAndRemainsScaleFree() {
        List<SourceBone> bones = List.of(
                bone(0, "ValveBiped.Bip01_R_Forearm", -1, new Vector3f(0.0f, -10.0f, 46.0f)),
                bone(1, "ValveBiped.Bip01_R_Hand", 0, new Vector3f(0.0f, -10.0f, 0.0f))
        );
        Matrix4f localAtt = new Matrix4f().translation(4.0f, 0.0f, 2.0f);
        SourceAttachment aliasAtt = new SourceAttachment("righthand", 1, localAtt);

        LoadedSourceModel model = new LoadedSourceModel(
                "test:alias_hand", "Alias Hand", bones, List.of(), List.of(),
                new int[0][], List.of(aliasAtt), List.of(), List.of(),
                0.025f, -90.0f,
                new Vector3f(0.0f, 1.6f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );
        ModelPoseResult pose = new ModelPoseResult(
                new Matrix4f[0],
                SkeletonSolver.solveBindWorldMatrices(model, new EntityAnimInput(
                        0, 0, 0, 0, 0, 0, 0, false, false, true, false, false, false, false, false,
                        new Vector3f(), 0, ModelAppearanceConfig.DEFAULT
                )),
                Map.of()
        );

        SourceHandAttachmentResolver.ResolvedHandGrip grip =
                SourceHandAttachmentResolver.resolveHandGrip(model, pose, true);
        assertNotNull(grip);
        assertTrue(grip.fromMdlAttachment());
        assertEquals("righthand", grip.sourceName());
        assertTrue(grip.position().distance(grip.handPosition()) > 0.05f,
                "Attachment local offset must shift grip position from hand bone");

        Matrix4f itemMat = SourceHandAttachmentResolver.computeThirdPersonItemMatrix(grip, 1.0f);
        assertEquals(1.0f, itemMat.determinant(), 1e-3f);
    }

    @Test
    void boneFallbackAndArmDescendantCollectionWorkWithoutAttachments() {
        List<SourceBone> bones = List.of(
                bone(0, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0.0f, 0.0f, 38.0f)),
                bone(1, "ValveBiped.Bip01_Spine2", 0, new Vector3f(0.0f, 0.0f, 16.0f)),
                bone(2, "ValveBiped.Bip01_R_Clavicle", 1, new Vector3f(0.0f, -3.0f, 2.0f)),
                bone(3, "ValveBiped.Bip01_R_UpperArm", 2, new Vector3f(0.0f, -5.0f, 0.0f)),
                bone(4, "ValveBiped.Bip01_R_Forearm", 3, new Vector3f(0.0f, -10.0f, 0.0f)),
                bone(5, "sleeve_cuff_custom", 4, new Vector3f(0.0f, -6.0f, 0.0f)),
                bone(6, "ValveBiped.Bip01_R_Hand", 4, new Vector3f(0.0f, -9.0f, 0.0f)),
                bone(7, "finger_index_1", 6, new Vector3f(1.5f, -3.5f, 0.0f)),
                bone(8, "finger_thumb_1", 6, new Vector3f(2.0f, -2.0f, 1.5f))
        );
        LoadedSourceModel model = new LoadedSourceModel(
                "test:no_att", "No Attachments", bones, List.of(), List.of(),
                new int[0][], List.of(), List.of(), List.of(),
                0.025f, -90.0f,
                new Vector3f(0.0f, 1.6f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );
        ModelPoseResult pose = new ModelPoseResult(
                new Matrix4f[0],
                SkeletonSolver.solveBindWorldMatrices(model, new EntityAnimInput(
                        0, 0, 0, 0, 0, 0, 0, false, false, true, false, false, false, false, false,
                        new Vector3f(), 0, ModelAppearanceConfig.DEFAULT
                )),
                Map.of()
        );

        SourceHandAttachmentResolver.ResolvedHandGrip grip =
                SourceHandAttachmentResolver.resolveHandGrip(model, pose, true);
        assertNotNull(grip);
        assertFalse(grip.fromMdlAttachment());
        assertEquals(6, grip.handBoneIndex());
        assertTrue(grip.position().distance(grip.handPosition()) > 0.01f,
                "Fallback grip should move toward child finger bones");

        BitSet armBones = SourceHandAttachmentResolver.collectArmBoneIndices(model, true);
        assertFalse(armBones.get(0));
        assertFalse(armBones.get(1));
        assertFalse(armBones.get(2));
        assertTrue(armBones.get(3));
        assertTrue(armBones.get(4));
        assertTrue(armBones.get(5), "Descendant sleeve bone must be included");
        assertTrue(armBones.get(6));
        assertTrue(armBones.get(7));
        assertTrue(armBones.get(8));

        BitSet fingerBones = SourceHandAttachmentResolver.collectFingerBoneIndices(model, true);
        assertFalse(fingerBones.get(6));
        assertTrue(fingerBones.get(7));
        assertTrue(fingerBones.get(8));
    }

    @Test
    void firstPersonArmMatrixAlignsGripWithPositiveDeterminantAndBackwardForearm() {
        SourceModelManager manager = new SourceModelManager(new SourceVfs(tempDir.resolve("gmod_models_fp")));
        LoadedSourceModel dummy = manager.getOrLoad(SourceVfs.BUILTIN_MODEL_ID);
        assertNotNull(dummy);

        GModAnimationService anim = new GModAnimationService(16, () -> AnimationTransitionSettings.DEFAULT);
        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT
                .withModelId(SourceVfs.BUILTIN_MODEL_ID)
                .withPoseMode("A_POSE");
        EntityAnimInput input = new EntityAnimInput(
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, true, true,
                new Vector3f(), 0.0f, cfg
        );
        ModelPoseResult pose = anim.evaluate("test_fp_align", dummy, input);

        for (boolean rightArm : new boolean[]{true, false}) {
            SourceHandAttachmentResolver.ResolvedHandGrip grip =
                    SourceHandAttachmentResolver.resolveHandGrip(dummy, pose, rightArm);
            assertNotNull(grip);

            for (boolean isBlock : new boolean[]{false, true}) {
                Matrix4f heldMat = SourceHandAttachmentResolver.computeFirstPersonArmMatrix(
                        grip, rightArm, true, isBlock);
                assertTrue(heldMat.determinant() > 0.0f, "Viewmodel arm matrix must preserve handedness");

                Vector3f alignedGrip = heldMat.transformPosition(new Vector3f(grip.position()));
                Vector3f expected = SourceHandAttachmentResolver.computeHeldGripTargetOffset(rightArm, isBlock);
                assertEquals(expected.x, alignedGrip.x, 1e-4f);
                assertEquals(expected.y, alignedGrip.y, 1e-4f);
                assertEquals(expected.z, alignedGrip.z, 1e-4f);

                Vector3f alignedForearm = heldMat.transformPosition(new Vector3f(grip.forearmPosition()));
                assertTrue(alignedForearm.z > alignedGrip.z + 0.1f,
                        "Forearm must extend toward +Z (shoulder/camera) behind the held item");
            }

            Matrix4f emptyMat = SourceHandAttachmentResolver.computeFirstPersonArmMatrix(
                    grip, rightArm, false, false);
            assertTrue(emptyMat.determinant() > 0.0f);
            Vector3f emptyGrip = emptyMat.transformPosition(new Vector3f(grip.position()));
            assertEquals(0.0f, emptyGrip.x, 1e-4f);
            assertEquals(-0.52f, emptyGrip.y, 1e-4f);
            assertEquals(0.0f, emptyGrip.z, 1e-4f);
        }
    }

    @Test
    void propWithoutArmsReturnsNullGripAndEmptyArmBones() {
        SourceModelManager manager = new SourceModelManager(new SourceVfs(tempDir.resolve("gmod_models_prop_fp")));
        LoadedSourceModel ball = manager.getOrLoad(SourceVfs.BUILTIN_BALL_ID);
        assertNotNull(ball);

        GModAnimationService anim = new GModAnimationService(16, () -> AnimationTransitionSettings.DEFAULT);
        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(SourceVfs.BUILTIN_BALL_ID);
        ModelPoseResult pose = anim.evaluate("ball_fp", ball, new EntityAnimInput(
                0, 0, 0, 0, 0, 0, 0, false, false, true, false, false, false, false, false,
                new Vector3f(), 0, cfg
        ));

        assertNull(SourceHandAttachmentResolver.resolveHandGrip(ball, pose, true));
        assertTrue(SourceHandAttachmentResolver.collectArmBoneIndices(ball, true).isEmpty());
        assertTrue(SourceHandAttachmentResolver.collectArmBoneIndices(ball, false).isEmpty());
    }

    private static SourceBone bone(int idx, String name, int parent, Vector3f restPos) {
        return new SourceBone(idx, name, parent, restPos, new Quaternionf(), new Matrix4f(), 0, null);
    }
}
