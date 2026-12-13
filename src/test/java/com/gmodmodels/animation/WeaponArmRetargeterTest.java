package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.gma.WorkshopGmaImporter;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.model.SourceSubModel;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WeaponArmRetargeterTest {
    private static Path resolveRealDh2Gma() {
        for (String raw : new String[]{
                System.getProperty("gmodmodels.test.dh2Gma"),
                System.getenv("GMODMODELS_TEST_DH2_GMA")
        }) {
            if (raw != null && !raw.isBlank()) {
                Path p = Path.of(raw.trim());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    @TempDir
    Path tempDir;

    @Test
    void bindNormalizedRetargetPreservesExactLimbLengthsAndProperRotationsAcrossStandardAndShortRigs() {
        LoadedSourceModel standardPlayer = buildSyntheticPlayerModel("test/standard_player", 12.0f, 10.0f, false);
        LoadedSourceModel shortArmedPlayer = buildSyntheticPlayerModel("test/short_player", 8.48f, 6.64f, false);
        LoadedSourceModel weapon = buildSyntheticViewmodel("test/c_sword", false);

        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(weapon, null);
        assertTrue(playback.playSequence("attack1", false));
        playback.advance(weapon, null, 0.15f, false, false, false, true, false);
        WeaponAnimPlaybackState.SourcePose sourcePose = playback.evaluateSourcePose(weapon);

        assertEquals(weapon.bones().size(), sourcePose.sourceBoneMatrices().length);
        assertEquals("attack1", sourcePose.sequenceName());
        assertEquals(WeaponAnimSlot.PRIMARY_ATTACK, sourcePose.slot());
        assertAllMatricesFiniteAndProper(sourcePose.sourceBoneMatrices());

        assertTrue(WeaponArmRetargeter.hasRetargetableArms(weapon));
        assertFalse(WeaponArmRetargeter.hasBakedArmMeshes(weapon));

        for (LoadedSourceModel player : List.of(standardPlayer, shortArmedPlayer)) {
            ModelPoseResult basePose = evaluateBindPlayerPose(player);
            ModelPoseResult retargeted = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                    player, basePose, weapon, sourcePose,
                    true, true, 18.0f, -22.0f, player.recommendedScale()
            );

            assertNotSame(basePose, retargeted);
            assertAllMatricesFiniteAndProper(retargeted.worldBoneMatrices());
            assertAllMatricesFiniteAndProper(retargeted.skinningMatrices());

            // Exact limb bone lengths (<= 1e-4 drift) on both arms and finger chain
            assertLimbLengthsPreserved(player, basePose, retargeted, 1.0e-4f);

            // Verify right arm actually moved away from T-pose bind into animated pose
            MappedSkeleton rig = ValveBipedMapper.mapSkeleton(player.bones());
            int rHand = rig.indexOf(ValveBipedBone.R_HAND);
            Vector3f baseHand = basePose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
            Vector3f animHand = retargeted.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
            assertTrue(baseHand.distance(animHand) > 0.08f,
                    "Retargeted hand should move significantly from bind pose on " + player.modelId());

            // Unmatched child sleeve bone under R_Forearm must move rigidly with R_Forearm (0 length drift)
            int rForearm = rig.indexOf(ValveBipedBone.R_FOREARM);
            int sleeveIdx = findBoneIndex(player, "r_sleeve_accessory");
            assertTrue(sleeveIdx >= 0);
            float baseSleeveDist = boneDistance(basePose.worldBoneMatrices(), rForearm, sleeveIdx);
            float animSleeveDist = boneDistance(retargeted.worldBoneMatrices(), rForearm, sleeveIdx);
            assertEquals(baseSleeveDist, animSleeveDist, 1.0e-4f, "Unmatched child bone must preserve rigid offset");

            // Animated 3rd-person weapon pose locks to player hand with det > 0
            ModelPoseResult tpWeapon = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                    weapon, sourcePose, player, retargeted, true, 18.0f, -22.0f, 1.0f, 1.0f
            );
            assertNotNull(tpWeapon);
            assertAllMatricesFiniteAndProper(tpWeapon.worldBoneMatrices());
            int wHandIdx = ValveBipedMapper.mapSkeleton(weapon.bones()).indexOf(ValveBipedBone.R_HAND);
            Vector3f wpHandPos = tpWeapon.worldBoneMatrices()[wHandIdx].getTranslation(new Vector3f());
            assertEquals(animHand.x, wpHandPos.x, 1.0e-4f);
            assertEquals(animHand.y, wpHandPos.y, 1.0e-4f);
            assertEquals(animHand.z, wpHandPos.z, 1.0e-4f);
        }
    }

    @Test
    void leftHandSagittalMirroringPreservesPositiveDeterminantAndSymmetry() {
        LoadedSourceModel player = buildSyntheticPlayerModel("test/mirror_player", 11.0f, 9.5f, false);
        LoadedSourceModel weapon = buildSyntheticViewmodel("test/c_mirror_sword", false);

        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(weapon, null);
        assertTrue(playback.playSequence("attack1", false));
        playback.advance(weapon, null, 0.20f, false, false, false, true, false);
        WeaponAnimPlaybackState.SourcePose sourcePose = playback.evaluateSourcePose(weapon);

        ModelPoseResult basePose = evaluateBindPlayerPose(player);
        ModelPoseResult rightPose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, weapon, sourcePose, true, false, 0.0f, 0.0f, player.recommendedScale()
        );
        ModelPoseResult leftPose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, weapon, sourcePose, false, false, 0.0f, 0.0f, player.recommendedScale()
        );

        assertAllMatricesFiniteAndProper(rightPose.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(leftPose.worldBoneMatrices());
        assertLimbLengthsPreserved(player, basePose, leftPose, 1.0e-4f);

        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(player.bones());
        int rHand = rig.indexOf(ValveBipedBone.R_HAND);
        int lHand = rig.indexOf(ValveBipedBone.L_HAND);

        // When allowOffArm == false and rightHand == false, player's RIGHT arm remains untouched
        Vector3f baseRHand = basePose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f leftModeRHand = leftPose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        assertEquals(baseRHand.x, leftModeRHand.x, 1.0e-5f);
        assertEquals(baseRHand.y, leftModeRHand.y, 1.0e-5f);
        assertEquals(baseRHand.z, leftModeRHand.z, 1.0e-5f);

        // Left hand position mirrors right hand position across YZ plane (x -> -x, y -> y, z -> z)
        Vector3f rightModeRHand = rightPose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f leftModeLHand = leftPose.worldBoneMatrices()[lHand].getTranslation(new Vector3f());
        assertEquals(-rightModeRHand.x, leftModeLHand.x, 1.0e-3f);
        assertEquals(rightModeRHand.y, leftModeLHand.y, 1.0e-3f);
        assertEquals(rightModeRHand.z, leftModeLHand.z, 1.0e-3f);

        // Third-person weapon pose for rightHand == false keeps det > 0 around (-hx, hy, hz) for PoseStack.scale(-1,1,1)
        ModelPoseResult leftTpWeapon = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                weapon, sourcePose, player, leftPose, false, 15.0f, 20.0f, 1.0f, 1.0f
        );
        assertNotNull(leftTpWeapon);
        assertAllMatricesFiniteAndProper(leftTpWeapon.worldBoneMatrices());
        int wHandIdx = ValveBipedMapper.mapSkeleton(weapon.bones()).indexOf(ValveBipedBone.R_HAND);
        Vector3f leftWeaponAnchor = leftTpWeapon.worldBoneMatrices()[wHandIdx].getTranslation(new Vector3f());
        assertEquals(-leftModeLHand.x, leftWeaponAnchor.x, 1.0e-4f);
        assertEquals(leftModeLHand.y, leftWeaponAnchor.y, 1.0e-4f);
        assertEquals(leftModeLHand.z, leftWeaponAnchor.z, 1.0e-4f);
    }

    @Test
    void disconnectedArmChainIsSkippedCleanlyWithoutCorruption() {
        LoadedSourceModel brokenPlayer = buildSyntheticPlayerModel("test/broken_rig", 11.0f, 9.5f, true);
        LoadedSourceModel weapon = buildSyntheticViewmodel("test/c_sword", false);

        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(weapon, null);
        WeaponAnimPlaybackState.SourcePose sourcePose = playback.evaluateSourcePose(weapon);

        ModelPoseResult basePose = evaluateBindPlayerPose(brokenPlayer);
        ModelPoseResult result = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                brokenPlayer, basePose, weapon, sourcePose,
                true, true, 0.0f, 0.0f, brokenPlayer.recommendedScale()
        );

        assertAllMatricesFiniteAndProper(result.worldBoneMatrices());
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(brokenPlayer.bones());
        int rHand = rig.indexOf(ValveBipedBone.R_HAND);
        int lHand = rig.indexOf(ValveBipedBone.L_HAND);

        // Broken right arm must stay untouched; connected left arm still retargets cleanly
        Vector3f baseR = basePose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f resR = result.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        assertEquals(baseR.x, resR.x, 1.0e-5f);
        assertEquals(baseR.y, resR.y, 1.0e-5f);
        assertEquals(baseR.z, resR.z, 1.0e-5f);

        Vector3f baseL = basePose.worldBoneMatrices()[lHand].getTranslation(new Vector3f());
        Vector3f resL = result.worldBoneMatrices()[lHand].getTranslation(new Vector3f());
        assertTrue(baseL.distance(resL) > 0.02f, "Connected off-arm should still retarget cleanly");
    }

    @Test
    void bakedArmMeshesDetectedAndProceduralFallbackAnimatesWeaponsWithoutCArms() {
        LoadedSourceModel legacyVModel = buildSyntheticViewmodel("test/v_legacy_arms", true);
        assertTrue(WeaponArmRetargeter.hasBakedArmMeshes(legacyVModel));

        WeaponAnimPlaybackState vState = new WeaponAnimPlaybackState();
        vState.bind(legacyVModel, null);
        WeaponAnimPlaybackState.SourcePose vPose = vState.evaluateSourcePose(legacyVModel);

        LoadedSourceModel player = buildSyntheticPlayerModel("test/player", 11.0f, 9.5f, false);
        ModelPoseResult basePose = evaluateBindPlayerPose(player);
        assertNull(WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                legacyVModel, vPose, player, basePose, true, 0f, 0f, 1f, 1f
        ));
        assertNull(WeaponArmRetargeter.buildVanillaHandLocalWeaponPose(legacyVModel, vPose, true, 1f));

        // Weapon with NO c_arms bones (single root bone)
        SourceBone singleBone = new SourceBone(0, "weapon_root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        LoadedSourceModel noArmsWeapon = new LoadedSourceModel(
                "test/prop_blade", "Prop Blade", List.of(singleBone), List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(), 0.0254f, 0.0f, new Vector3f(), new Vector3f(), new Vector3f()
        );
        assertFalse(WeaponArmRetargeter.hasRetargetableArms(noArmsWeapon));
        assertFalse(WeaponArmRetargeter.hasBakedArmMeshes(noArmsWeapon));

        WeaponAnimPlaybackState.SourcePose blockPose = new WeaponAnimPlaybackState.SourcePose(
                new Matrix4f[]{new Matrix4f()}, new Vector3f[]{new Vector3f()}, new Quaternionf[]{new Quaternionf()},
                "block_loop", WeaponAnimSlot.BLOCK_LOOP
        );
        WeaponAnimPlaybackState.SourcePose holsterPose = new WeaponAnimPlaybackState.SourcePose(
                new Matrix4f[]{new Matrix4f()}, new Vector3f[]{new Vector3f()}, new Quaternionf[]{new Quaternionf()},
                "holster", WeaponAnimSlot.HOLSTER
        );

        ModelPoseResult blockResult = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, noArmsWeapon, blockPose, true, true, 0f, 0f, player.recommendedScale()
        );
        ModelPoseResult holsterResult = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, noArmsWeapon, holsterPose, true, true, 0f, 0f, player.recommendedScale()
        );
        assertLimbLengthsPreserved(player, basePose, blockResult, 1.0e-4f);
        assertLimbLengthsPreserved(player, basePose, holsterResult, 1.0e-4f);

        int rHand = ValveBipedMapper.mapSkeleton(player.bones()).indexOf(ValveBipedBone.R_HAND);
        Vector3f blockHand = blockResult.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f holsterHand = holsterResult.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        assertTrue(blockHand.distance(holsterHand) > 0.15f,
                "Procedural fallback must visibly distinguish block guard from holster");

        WeaponArmRetargeter.VanillaArmsPose vanillaBlock = WeaponArmRetargeter.computeVanillaArmsPose(
                noArmsWeapon, blockPose, true, true, 0f
        );
        WeaponArmRetargeter.VanillaArmsPose vanillaHolster = WeaponArmRetargeter.computeVanillaArmsPose(
                noArmsWeapon, holsterPose, true, true, 0f
        );
        assertTrue(vanillaBlock.primaryArm().valid());
        assertTrue(vanillaBlock.secondaryArm().valid());
        assertTrue(vanillaHolster.primaryArm().valid());
        assertFalse(vanillaHolster.secondaryArm().valid());
        assertTrue(Math.abs(vanillaBlock.primaryArm().xRot() - vanillaHolster.primaryArm().xRot()) > 0.4f);
    }

    @Test
    void vanillaSteveAlexZyxArmAnglesMatchModelPartDirectionAndMirrorSymmetrically() {
        LoadedSourceModel weapon = buildSyntheticViewmodel("test/c_vanilla_check", false);
        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(weapon, null);
        assertTrue(playback.playSequence("idle", true));
        WeaponAnimPlaybackState.SourcePose sourcePose = playback.evaluateSourcePose(weapon);

        WeaponArmRetargeter.VanillaArmsPose rightAngles = WeaponArmRetargeter.computeVanillaArmsPose(
                weapon, sourcePose, true, true, 0.0f
        );
        WeaponArmRetargeter.VanillaArmsPose leftAngles = WeaponArmRetargeter.computeVanillaArmsPose(
                weapon, sourcePose, false, true, 0.0f
        );
        WeaponArmRetargeter.VanillaArmsPose pitchedDown = WeaponArmRetargeter.computeVanillaArmsPose(
                weapon, sourcePose, true, false, 45.0f
        );

        assertTrue(rightAngles.primaryArm().valid());
        assertTrue(rightAngles.secondaryArm().valid());
        assertTrue(leftAngles.primaryArm().valid());
        assertTrue(pitchedDown.primaryArm().valid());
        assertFalse(pitchedDown.secondaryArm().valid());

        // Left-hand mirroring preserves xRot and negates yRot/zRot
        assertEquals(rightAngles.primaryArm().xRot(), leftAngles.primaryArm().xRot(), 1.0e-4f);
        assertEquals(-rightAngles.primaryArm().yRot(), leftAngles.primaryArm().yRot(), 1.0e-4f);
        assertEquals(-rightAngles.primaryArm().zRot(), leftAngles.primaryArm().zRot(), 1.0e-4f);

        // Reconstructing ModelPart Rz*Ry*Rx * (0,1,0) produces a valid unit vector pointing forward (-Z_mp)
        Vector3f dirIdle = evaluateModelPartArmDir(rightAngles.primaryArm());
        Vector3f dirDown = evaluateModelPartArmDir(pitchedDown.primaryArm());
        assertEquals(1.0f, dirIdle.length(), 1.0e-4f);
        assertTrue(dirIdle.z < -0.2f, "Idle weapon arm must point forward (-Z in ModelPart space), got " + dirIdle);
        // Looking down (+headPitchDeg) pitches ModelPart +Y (downward) component higher
        assertTrue(dirDown.y > dirIdle.y + 0.15f, "Looking down must pitch arm downward in ModelPart space");
    }

    @Test
    void triggerJumpRespectsCombatPriorityAndCrouchVariant() {
        SourceBone root = new SourceBone(0, "root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        List<SourceSequence> seqs = List.of(
                makeConstantSeq("idle", 30f, 10, true),
                makeConstantSeq("jump", 30f, 10, false),
                makeConstantSeq("crouch_jump", 30f, 10, false),
                makeConstantSeq("attack1", 30f, 15, false),
                makeConstantSeq("holster", 30f, 10, false)
        );
        LoadedSourceModel model = new LoadedSourceModel(
                "test/jump_weapon", "JumpWeapon", List.of(root), List.of(), List.of(), new int[0][],
                List.of(), seqs, List.of(), 0.0254f, 0.0f, new Vector3f(), new Vector3f(), new Vector3f()
        );

        WeaponAnimPlaybackState state = new WeaponAnimPlaybackState();
        state.bind(model, null);
        assertEquals("idle", state.currentSequence());

        state.triggerJump(false);
        assertEquals("jump", state.currentSequence());
        assertEquals(WeaponAnimSlot.JUMP, state.currentSlot());

        // Crouch jump overrides idle/non-combat jump
        state.triggerJump(true);
        assertEquals("crouch_jump", state.currentSequence());
        assertEquals(WeaponAnimSlot.CROUCH_JUMP, state.currentSlot());

        // Attack one-shot must NOT be interrupted by triggerJump
        assertTrue(state.triggerPrimaryAttack(false));
        assertEquals("attack1", state.currentSequence());
        state.triggerJump(false);
        assertEquals("attack1", state.currentSequence());

        // Holster (hold final frame) must NOT be interrupted by triggerJump
        assertTrue(state.triggerHolster());
        assertEquals("holster", state.currentSequence());
        state.triggerJump(true);
        assertEquals("holster", state.currentSequence());
    }

    @Test
    void realDishonored2SwordThirdPersonRetargetAndFoldingBladeIntegration() throws IOException {
        Path realDh2Gma = resolveRealDh2Gma();
        Assumptions.assumeTrue(realDh2Gma != null && Files.isRegularFile(realDh2Gma),
                "Skipping real GMA integration test (local Workshop GMA not present)");

        Path modelsDir = tempDir.resolve("gmod_models");
        WorkshopGmaImporter.ImportResult imp = WorkshopGmaImporter.importSingleGma(realDh2Gma, modelsDir);
        assertNull(imp.errorMessage());

        SourceVfs vfs = new SourceVfs(modelsDir, false);
        SourceModelManager manager = new SourceModelManager(vfs);

        String vmId = manager.listModels().stream()
                .filter(d -> !d.builtin() && d.modelId().endsWith("/dh2_sword"))
                .map(d -> d.modelId())
                .findFirst()
                .orElse(null);
        assertNotNull(vmId, "dh2_sword must be discovered in real GMA");

        LoadedSourceModel dh2 = manager.getOrLoad(vmId);
        SourceModelMetadata dh2Meta = manager.getMetadata(vmId);
        LoadedSourceModel dummyPlayer = manager.getOrLoad("builtin:gmod_test_dummy");
        LoadedSourceModel shortPlayer = buildSyntheticPlayerModel("test/pomni_short", 8.48f, 6.64f, false);
        assertNotNull(dh2);
        assertNotNull(dummyPlayer);

        // dh2_sword has [0..40] ValveBiped c_arms with 0 baked arm verts and [41..52] blade bones
        assertTrue(WeaponArmRetargeter.hasRetargetableArms(dh2));
        assertFalse(WeaponArmRetargeter.hasBakedArmMeshes(dh2));

        ModelPoseResult dummyBase = evaluateBindPlayerPose(dummyPlayer);
        ModelPoseResult shortBase = evaluateBindPlayerPose(shortPlayer);

        Map<String, Vector3f> dummyHandPosBySeq = new HashMap<>();
        Map<String, WeaponArmRetargeter.VanillaArmAngles> vanillaArmBySeq = new HashMap<>();

        String[] sequences = {"dh2_draw", "dh2_idle", "dh2_attack1", "dh2_block_loop", "dh2_lunge", "dh2_holster"};
        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(dh2, dh2Meta);

        for (String seqName : sequences) {
            SourceSequence seq = dh2.findSequence(seqName);
            assertNotNull(seq, "Expected sequence " + seqName);
            assertTrue(playback.playSequence(seqName, false));
            float sampleTime = seq.durationSeconds() * 0.45f;
            advanceInSteps(playback, dh2, dh2Meta, sampleTime);
            WeaponAnimPlaybackState.SourcePose sourcePose = playback.evaluateSourcePose(dh2);
            assertAllMatricesFiniteAndProper(sourcePose.sourceBoneMatrices());

            // Retarget onto builtin:gmod_test_dummy AND short-armed rig with 0.0000 length drift
            ModelPoseResult retDummy = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                    dummyPlayer, dummyBase, dh2, sourcePose, true, true, 0.0f, 0.0f, dummyPlayer.recommendedScale()
            );
            ModelPoseResult retShort = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                    shortPlayer, shortBase, dh2, sourcePose, true, true, 0.0f, 0.0f, shortPlayer.recommendedScale()
            );
            assertAllMatricesFiniteAndProper(retDummy.worldBoneMatrices());
            assertAllMatricesFiniteAndProper(retShort.worldBoneMatrices());
            assertLimbLengthsPreserved(dummyPlayer, dummyBase, retDummy, 1.0e-4f);
            assertLimbLengthsPreserved(shortPlayer, shortBase, retShort, 1.0e-4f);

            int dummyRHand = ValveBipedMapper.mapSkeleton(dummyPlayer.bones()).indexOf(ValveBipedBone.R_HAND);
            Vector3f handPos = retDummy.worldBoneMatrices()[dummyRHand].getTranslation(new Vector3f());
            dummyHandPosBySeq.put(seqName, handPos);

            // Animated 3rd-person blade attachment must anchor tightly to player's hand
            ModelPoseResult tpBlade = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                    dh2, sourcePose, dummyPlayer, retDummy, true, 0.0f, 0.0f, 1.0f, 1.0f
            );
            assertNotNull(tpBlade);
            assertAllMatricesFiniteAndProper(tpBlade.worldBoneMatrices());
            int wRHand = ValveBipedMapper.mapSkeleton(dh2.bones()).indexOf(ValveBipedBone.R_HAND);
            Vector3f bladeAnchorPos = tpBlade.worldBoneMatrices()[wRHand].getTranslation(new Vector3f());
            assertEquals(handPos.x, bladeAnchorPos.x, 1.0e-4f, "Weapon hand anchor mismatch on " + seqName);
            assertEquals(handPos.y, bladeAnchorPos.y, 1.0e-4f, "Weapon hand anchor mismatch on " + seqName);
            assertEquals(handPos.z, bladeAnchorPos.z, 1.0e-4f, "Weapon hand anchor mismatch on " + seqName);

            // Vanilla Steve/Alex ZYX arm angles must be valid and avoid ±180° yRot gimbal flips
            WeaponArmRetargeter.VanillaArmsPose vanillaPose = WeaponArmRetargeter.computeVanillaArmsPose(
                    dh2, sourcePose, true, true, 0.0f
            );
            assertTrue(vanillaPose.primaryArm().valid(), "Primary vanilla arm invalid on " + seqName);
            assertTrue(Math.abs(vanillaPose.primaryArm().yRot()) < (float) Math.toRadians(150.0),
                    "Unexpected yRot gimbal flip on " + seqName + ": " + vanillaPose.primaryArm());
            vanillaArmBySeq.put(seqName, vanillaPose.primaryArm());
        }

        // Verify arms change visibly between idle, attack, block, and holster
        assertTrue(dummyHandPosBySeq.get("dh2_idle").distance(dummyHandPosBySeq.get("dh2_attack1")) > 0.05f,
                "Hand must visibly move between dh2_idle and dh2_attack1");
        assertTrue(dummyHandPosBySeq.get("dh2_idle").distance(dummyHandPosBySeq.get("dh2_block_loop")) > 0.05f,
                "Hand must visibly move between dh2_idle and dh2_block_loop");
        assertTrue(dummyHandPosBySeq.get("dh2_idle").distance(dummyHandPosBySeq.get("dh2_holster")) > 0.05f,
                "Hand must visibly move between dh2_idle and dh2_holster");

        Vector3f vIdle = evaluateModelPartArmDir(vanillaArmBySeq.get("dh2_idle"));
        Vector3f vAttack = evaluateModelPartArmDir(vanillaArmBySeq.get("dh2_attack1"));
        Vector3f vBlock = evaluateModelPartArmDir(vanillaArmBySeq.get("dh2_block_loop"));
        Vector3f vHolster = evaluateModelPartArmDir(vanillaArmBySeq.get("dh2_holster"));
        assertTrue(vIdle.distance(vAttack) > 0.10f);
        assertTrue(vIdle.distance(vBlock) > 0.10f);
        assertTrue(vIdle.distance(vHolster) > 0.10f);

        // Verify 3rd-person blade unfolds during dh2_draw and folds back during dh2_holster (both Source & Vanilla hand-local)
        float drawStartLen = measureBladeExtension(dh2, dh2Meta, dummyPlayer, dummyBase, "dh2_draw", 0.02f, false);
        float drawEndLen = measureBladeExtension(dh2, dh2Meta, dummyPlayer, dummyBase, "dh2_draw", 0.90f, false);
        float holsterStartLen = measureBladeExtension(dh2, dh2Meta, dummyPlayer, dummyBase, "dh2_holster", 0.02f, false);
        float holsterEndLen = measureBladeExtension(dh2, dh2Meta, dummyPlayer, dummyBase, "dh2_holster", 0.95f, false);

        assertTrue(drawEndLen > drawStartLen + 0.20f,
                "dh2_draw must unfold 3rd-person blade: start=" + drawStartLen + " end=" + drawEndLen);
        assertTrue(holsterStartLen > holsterEndLen + 0.20f,
                "dh2_holster must fold 3rd-person blade: start=" + holsterStartLen + " end=" + holsterEndLen);

        float vanillaDrawStart = measureBladeExtension(dh2, dh2Meta, dummyPlayer, dummyBase, "dh2_draw", 0.02f, true);
        float vanillaDrawEnd = measureBladeExtension(dh2, dh2Meta, dummyPlayer, dummyBase, "dh2_draw", 0.90f, true);
        assertTrue(vanillaDrawEnd > vanillaDrawStart + 0.20f,
                "Vanilla hand-local blade must unfold during dh2_draw: start=" + vanillaDrawStart + " end=" + vanillaDrawEnd);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static float measureBladeExtension(
            LoadedSourceModel dh2,
            SourceModelMetadata meta,
            LoadedSourceModel player,
            ModelPoseResult basePose,
            String seqName,
            float normalizedTime,
            boolean vanillaHandLocal
    ) {
        SourceSequence seq = dh2.findSequence(seqName);
        assertNotNull(seq);
        WeaponAnimPlaybackState state = new WeaponAnimPlaybackState();
        state.bind(dh2, meta);
        assertTrue(state.playSequence(seqName, false));
        advanceInSteps(state, dh2, meta, seq.durationSeconds() * normalizedTime);
        WeaponAnimPlaybackState.SourcePose sourcePose = state.evaluateSourcePose(dh2);

        ModelPoseResult bladePose;
        if (vanillaHandLocal) {
            bladePose = WeaponArmRetargeter.buildVanillaHandLocalWeaponPose(dh2, sourcePose, true, 1.0f);
        } else {
            ModelPoseResult retPlayer = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                    player, basePose, dh2, sourcePose, true, true, 0.0f, 0.0f, player.recommendedScale()
            );
            bladePose = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                    dh2, sourcePose, player, retPlayer, true, 0.0f, 0.0f, 1.0f, 1.0f
            );
        }
        assertNotNull(bladePose);
        // Root_Attachment_jnt is bone 41, blade tip is bone 52 in dh2_sword.mdl
        return boneDistance(bladePose.worldBoneMatrices(), 41, 52);
    }

    private static void advanceInSteps(
            WeaponAnimPlaybackState state,
            LoadedSourceModel model,
            SourceModelMetadata meta,
            float totalSeconds
    ) {
        float remaining = Math.max(0.0f, totalSeconds);
        while (remaining > 1.0e-5f) {
            float step = Math.min(0.05f, remaining);
            state.advance(model, meta, step, false, false, false, true, false);
            remaining -= step;
        }
    }

    private static Vector3f evaluateModelPartArmDir(WeaponArmRetargeter.VanillaArmAngles angles) {
        return new Matrix3f()
                .rotationZYX(angles.zRot(), angles.yRot(), angles.xRot())
                .transform(new Vector3f(0.0f, 1.0f, 0.0f));
    }

    private static ModelPoseResult evaluateBindPlayerPose(LoadedSourceModel player) {
        EntityAnimInput input = new EntityAnimInput(
                0f, 0f, 0f, 0f, 0f, 0f, 0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0f,
                ModelAppearanceConfig.DEFAULT.withModelId(player.modelId())
        );
        SkeletonSolver.SolvedSkeleton solved = SkeletonSolver.solve(player, input, null, null);
        return new ModelPoseResult(solved.skinningMatrices(), solved.worldBoneMatrices(), Map.of());
    }

    private static void assertLimbLengthsPreserved(
            LoadedSourceModel player,
            ModelPoseResult basePose,
            ModelPoseResult retargeted,
            float tol
    ) {
        List<SourceBone> bones = player.bones();
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(bones);
        ValveBipedBone[][] pairs = {
                {ValveBipedBone.R_CLAVICLE, ValveBipedBone.R_UPPERARM},
                {ValveBipedBone.R_UPPERARM, ValveBipedBone.R_FOREARM},
                {ValveBipedBone.R_FOREARM, ValveBipedBone.R_HAND},
                {ValveBipedBone.L_CLAVICLE, ValveBipedBone.L_UPPERARM},
                {ValveBipedBone.L_UPPERARM, ValveBipedBone.L_FOREARM},
                {ValveBipedBone.L_FOREARM, ValveBipedBone.L_HAND}
        };
        for (ValveBipedBone[] pair : pairs) {
            int a = rig.indexOf(pair[0]);
            int b = rig.indexOf(pair[1]);
            if (a >= 0 && b >= 0) {
                float baseLen = boneDistance(basePose.worldBoneMatrices(), a, b);
                float animLen = boneDistance(retargeted.worldBoneMatrices(), a, b);
                assertEquals(baseLen, animLen, tol,
                        "Limb length drift between " + pair[0] + " and " + pair[1] + " on " + player.modelId());
            }
        }
    }

    private static float boneDistance(Matrix4f[] world, int a, int b) {
        Vector3f pa = world[a].getTranslation(new Vector3f());
        Vector3f pb = world[b].getTranslation(new Vector3f());
        return pa.distance(pb);
    }

    private static void assertAllMatricesFiniteAndProper(Matrix4f[] matrices) {
        assertTrue(matrices.length > 0);
        for (int i = 0; i < matrices.length; i++) {
            Matrix4f m = matrices[i];
            assertNotNull(m, "Null matrix at bone " + i);
            float det = m.determinant3x3();
            assertTrue(Float.isFinite(det) && det > 0.0f,
                    "Expected finite positive 3x3 determinant at bone " + i + ", got " + det);
            Vector3f t = m.getTranslation(new Vector3f());
            assertTrue(Float.isFinite(t.x) && Float.isFinite(t.y) && Float.isFinite(t.z),
                    "Non-finite translation at bone " + i);
        }
    }

    private static int findBoneIndex(LoadedSourceModel model, String name) {
        for (int i = 0; i < model.bones().size(); i++) {
            if (model.bones().get(i).name().equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Builds a synthetic ValveBiped playermodel in Source Z-up facing -Y (+X Left, +Z Up, rootYawOffsetDeg = 0),
     * including fingers and an unmatched sleeve accessory bone.
     */
    private static LoadedSourceModel buildSyntheticPlayerModel(
            String id,
            float upperArmLen,
            float forearmLen,
            boolean breakRightHandParent
    ) {
        List<SourceBone> bones = new ArrayList<>();
        addBone(bones, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, 0, 38), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_Spine4", 0, new Vector3f(0, 0, 18), new Quaternionf());

        // Right arm (T-pose along -X)
        int rClav = addBone(bones, "ValveBiped.Bip01_R_Clavicle", 1, new Vector3f(-3, 0, 0), new Quaternionf());
        int rUpper = addBone(bones, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(-4, 0, 0), new Quaternionf());
        int rForearm = addBone(bones, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(-upperArmLen, 0, 0), new Quaternionf());
        int rHandParent = breakRightHandParent ? 0 : rForearm;
        int rHand = addBone(bones, "ValveBiped.Bip01_R_Hand", rHandParent, new Vector3f(-forearmLen, 0, 0), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_Finger2", rHand, new Vector3f(-3, 0, 0), new Quaternionf());
        addBone(bones, "r_sleeve_accessory", rForearm, new Vector3f(-forearmLen * 0.5f, 0, -1.5f), new Quaternionf());

        // Left arm (T-pose along +X)
        int lClav = addBone(bones, "ValveBiped.Bip01_L_Clavicle", 1, new Vector3f(3, 0, 0), new Quaternionf());
        int lUpper = addBone(bones, "ValveBiped.Bip01_L_UpperArm", lClav, new Vector3f(4, 0, 0), new Quaternionf());
        int lForearm = addBone(bones, "ValveBiped.Bip01_L_Forearm", lUpper, new Vector3f(upperArmLen, 0, 0), new Quaternionf());
        int lHand = addBone(bones, "ValveBiped.Bip01_L_Hand", lForearm, new Vector3f(forearmLen, 0, 0), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Finger2", lHand, new Vector3f(3, 0, 0), new Quaternionf());

        return new LoadedSourceModel(
                id, id, finalizePoseToBone(bones), List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(), 0.0254f, 0.0f,
                new Vector3f(0, 1.6f, 0), new Vector3f(-0.3f, 0, -0.3f), new Vector3f(0.3f, 1.8f, 0.3f)
        );
    }

    /**
     * Builds a synthetic Source c_arms viewmodel whose bind pose faces -Y (+X Left, +Z Up) and whose
     * animated frames rotate Spine4 by +90° Z into Source viewmodel space (+X Forward, +Y Left, +Z Up),
     * matching real dh2_sword.mdl conventions.
     */
    private static LoadedSourceModel buildSyntheticViewmodel(String id, boolean bakedArmMesh) {
        List<SourceBone> bones = new ArrayList<>();
        // A-pose bind (arms angled 35 deg down from horizontal)
        Quaternionf rBindA = new Quaternionf().rotateY((float) Math.toRadians(-35.0));
        Quaternionf lBindA = new Quaternionf().rotateY((float) Math.toRadians(35.0));

        int spine4 = addBone(bones, "ValveBiped.Bip01_Spine4", -1, new Vector3f(0, 0, 0), new Quaternionf());
        int rClav = addBone(bones, "ValveBiped.Bip01_R_Clavicle", spine4, new Vector3f(-3, 0, 0), new Quaternionf());
        int rUpper = addBone(bones, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(-4, 0, 0), rBindA);
        int rForearm = addBone(bones, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(-11, 0, 0), new Quaternionf());
        int rHand = addBone(bones, "ValveBiped.Bip01_R_Hand", rForearm, new Vector3f(-10, 0, 0), new Quaternionf());
        int rFinger2 = addBone(bones, "ValveBiped.Bip01_R_Finger2", rHand, new Vector3f(-3, 0, 0), new Quaternionf());

        int lClav = addBone(bones, "ValveBiped.Bip01_L_Clavicle", spine4, new Vector3f(3, 0, 0), new Quaternionf());
        int lUpper = addBone(bones, "ValveBiped.Bip01_L_UpperArm", lClav, new Vector3f(4, 0, 0), lBindA);
        int lForearm = addBone(bones, "ValveBiped.Bip01_L_Forearm", lUpper, new Vector3f(11, 0, 0), new Quaternionf());
        int lHand = addBone(bones, "ValveBiped.Bip01_L_Hand", lForearm, new Vector3f(10, 0, 0), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Finger2", lHand, new Vector3f(3, 0, 0), new Quaternionf());

        int weaponRoot = addBone(bones, "Root_Attachment_jnt", -1, new Vector3f(0, 0, 0), new Quaternionf());

        List<SourceBone> finalized = finalizePoseToBone(bones);

        // Spine4 rotates +90° Z in animation frames so viewmodel faces Source +X Forward, +Y Left, +Z Up
        Quaternionf vmSpineRot = new Quaternionf().rotateZ((float) (Math.PI / 2.0));
        Quaternionf rUpperIdle = new Quaternionf().rotateZ((float) Math.toRadians(65.0)).rotateY((float) Math.toRadians(-20.0));
        Quaternionf rForearmIdle = new Quaternionf().rotateZ((float) Math.toRadians(25.0));
        Quaternionf lUpperIdle = new Quaternionf().rotateZ((float) Math.toRadians(-55.0)).rotateY((float) Math.toRadians(15.0));

        SourceBoneKeyframe idleKf = new SourceBoneKeyframe(
                Map.of(weaponRoot, new Vector3f(16, -6, -4)),
                Map.of(
                        spine4, vmSpineRot,
                        rUpper, rUpperIdle,
                        rForearm, rForearmIdle,
                        rFinger2, new Quaternionf().rotateY((float) Math.toRadians(45.0)),
                        lUpper, lUpperIdle
                )
        );

        Quaternionf rUpperSwingStart = new Quaternionf().rotateZ((float) Math.toRadians(30.0)).rotateY((float) Math.toRadians(35.0));
        Quaternionf rUpperSwingEnd = new Quaternionf().rotateZ((float) Math.toRadians(115.0)).rotateY((float) Math.toRadians(-40.0));
        List<SourceBoneKeyframe> attackFrames = List.of(
                new SourceBoneKeyframe(
                        Map.of(weaponRoot, new Vector3f(14, -10, 4)),
                        Map.of(spine4, vmSpineRot, rUpper, rUpperSwingStart, rForearm, rForearmIdle, lUpper, lUpperIdle)
                ),
                new SourceBoneKeyframe(
                        Map.of(weaponRoot, new Vector3f(18, 4, -6)),
                        Map.of(spine4, vmSpineRot, rUpper, rUpperSwingEnd, rForearm, new Quaternionf().rotateZ((float) Math.toRadians(40.0)), lUpper, lUpperIdle)
                )
        );

        List<SourceSequence> seqs = List.of(
                new SourceSequence("idle", 30.0f, SourceSequence.STUDIO_LOOPING, List.of(idleKf)),
                new SourceSequence("attack1", 3.0f, 0, attackFrames)
        );

        int skinnedBoneId = bakedArmMesh ? rForearm : weaponRoot;
        SourceMesh mesh = new SourceMesh(
                0,
                new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0},
                new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1},
                new float[]{1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1},
                new float[]{0, 0, 1, 0, 0, 1},
                new int[]{skinnedBoneId, 0, 0, 0, skinnedBoneId, 0, 0, 0, skinnedBoneId, 0, 0, 0},
                new float[]{1f, 0, 0, 0, 1f, 0, 0, 0, 1f, 0, 0, 0},
                new int[]{0, 1, 2},
                List.of()
        );
        SourceBodyPart part = new SourceBodyPart("body", 1, List.of(new SourceSubModel("ref", List.of(mesh))));

        return new LoadedSourceModel(
                id, id, finalized, List.of(part), List.of(), new int[0][],
                List.of(), seqs, List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
    }

    @Test
    void leafProxyUe4StyleViewmodelRetargetsBothArmsAndFingersInThirdPerson() {
        LoadedSourceModel player = buildSyntheticPlayerModel("test/puro_like", 11.0f, 9.5f, false);
        LoadedSourceModel vm = buildSyntheticUe4Viewmodel("test/c_battlebat_like", true);

        assertTrue(WeaponArmRetargeter.hasRetargetableArms(vm),
                "Leaf-proxy ValveBiped c_arms viewmodel must be recognized as retargetable");
        assertFalse(WeaponArmRetargeter.hasBakedArmMeshes(vm));

        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(vm, null);

        playback.playSequence("idle", false);
        advanceInSteps(playback, vm, null, 0.2f);
        WeaponAnimPlaybackState.SourcePose idleSrc = playback.evaluateSourcePose(vm);

        playback.playSequence("swing1", false);
        advanceInSteps(playback, vm, null, 0.25f);
        WeaponAnimPlaybackState.SourcePose swingSrc = playback.evaluateSourcePose(vm);

        ModelPoseResult basePose = evaluateBindPlayerPose(player);
        ModelPoseResult idlePose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, vm, idleSrc, true, true, 0.0f, 0.0f, player.recommendedScale());
        ModelPoseResult swingPose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, vm, swingSrc, true, true, 0.0f, 0.0f, player.recommendedScale());

        assertAllMatricesFiniteAndProper(idlePose.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(swingPose.worldBoneMatrices());
        assertLimbLengthsPreserved(player, basePose, idlePose, 1.0e-3f);
        assertLimbLengthsPreserved(player, basePose, swingPose, 1.0e-3f);

        MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(player.bones());
        int rHand = pRig.indexOf(ValveBipedBone.R_HAND);
        int lHand = pRig.indexOf(ValveBipedBone.L_HAND);
        int rFinger2 = findBoneIndex(player, "ValveBiped.Bip01_R_Finger2");
        int lFinger2 = findBoneIndex(player, "ValveBiped.Bip01_L_Finger2");
        assertTrue(rHand >= 0 && lHand >= 0 && rFinger2 >= 0 && lFinger2 >= 0);

        float rHandMove = boneDistance(new Matrix4f[]{idlePose.worldBoneMatrices()[rHand], swingPose.worldBoneMatrices()[rHand]}, 0, 1);
        float lHandMove = boneDistance(new Matrix4f[]{idlePose.worldBoneMatrices()[lHand], swingPose.worldBoneMatrices()[lHand]}, 0, 1);
        assertTrue(rHandMove > 0.05f, "Right hand must follow live swing1 c_arms motion, moved " + rHandMove);
        assertTrue(lHandMove > 0.05f, "Left hand must follow live swing1 c_arms motion, moved " + lHandMove);

        // Compare finger orientation relative to parent hand across idle vs swing1
        Quaternionf rIdleFingerRel = new Matrix3f(idlePose.worldBoneMatrices()[rHand]).invert()
                .mul(new Matrix3f(idlePose.worldBoneMatrices()[rFinger2])).getNormalizedRotation(new Quaternionf());
        Quaternionf rSwingFingerRel = new Matrix3f(swingPose.worldBoneMatrices()[rHand]).invert()
                .mul(new Matrix3f(swingPose.worldBoneMatrices()[rFinger2])).getNormalizedRotation(new Quaternionf());
        float fingerDot = Math.abs(rIdleFingerRel.dot(rSwingFingerRel));
        assertTrue(fingerDot < 0.99f, "Finger proxy curling must retarget onto player fingers (dot=" + fingerDot + ")");

        ModelPoseResult wpIdle = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                vm, idleSrc, player, idlePose, true, 0.0f, 0.0f, 1.0f, player.recommendedScale());
        ModelPoseResult wpSwing = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                vm, swingSrc, player, swingPose, true, 0.0f, 0.0f, 1.0f, player.recommendedScale());
        assertNotNull(wpIdle);
        assertNotNull(wpSwing);
        assertAllMatricesFiniteAndProper(wpIdle.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(wpSwing.worldBoneMatrices());

        // Vanilla Steve/Alex arm retargeting must also animate both arms dynamically
        WeaponArmRetargeter.VanillaArmsPose vanillaIdle = WeaponArmRetargeter.computeVanillaArmsPose(
                vm, idleSrc, true, true, 0.0f);
        WeaponArmRetargeter.VanillaArmsPose vanillaSwing = WeaponArmRetargeter.computeVanillaArmsPose(
                vm, swingSrc, true, true, 0.0f);
        assertTrue(vanillaIdle.primaryArm().valid() && vanillaIdle.secondaryArm().valid());
        assertTrue(vanillaSwing.primaryArm().valid() && vanillaSwing.secondaryArm().valid());
        assertTrue(evaluateModelPartArmDir(vanillaIdle.primaryArm()).distance(evaluateModelPartArmDir(vanillaSwing.primaryArm())) > 0.05f);
        assertTrue(evaluateModelPartArmDir(vanillaIdle.secondaryArm()).distance(evaluateModelPartArmDir(vanillaSwing.secondaryArm())) > 0.05f);
    }

    @Test
    void siblingLeafProxiesUnderSharedRootAreRejected() {
        List<SourceBone> bones = new ArrayList<>();
        int root = addBone(bones, "root", -1, new Vector3f(), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_UpperArm", root, new Vector3f(), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Forearm", root, new Vector3f(), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Hand", root, new Vector3f(), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_UpperArm", root, new Vector3f(), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_Forearm", root, new Vector3f(), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_Hand", root, new Vector3f(), new Quaternionf());

        LoadedSourceModel broken = new LoadedSourceModel(
                "test/broken_sibling_proxies", "Broken", finalizePoseToBone(bones), List.of(), List.of(),
                new int[0][], List.of(), List.of(), List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
        assertFalse(WeaponArmRetargeter.hasRetargetableArms(broken));
    }

    @Test
    void pureUe4ArmViewmodelWithoutValveBipedProxiesRetargetsCleanly() {
        LoadedSourceModel player = buildSyntheticPlayerModel("test/player_ue4", 11.0f, 9.5f, false);
        LoadedSourceModel vm = buildSyntheticUe4Viewmodel("test/ue4_only", false);

        assertTrue(WeaponArmRetargeter.hasRetargetableArms(vm),
                "UE4 Mannequin arm rig without ValveBiped proxies must still retarget");
        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(vm, null);
        playback.playSequence("swing1", false);
        advanceInSteps(playback, vm, null, 0.5f);

        ModelPoseResult base = evaluateBindPlayerPose(player);
        ModelPoseResult retargeted = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, base, vm, playback.evaluateSourcePose(vm),
                true, true, 0.0f, 0.0f, player.recommendedScale());
        assertAllMatricesFiniteAndProper(retargeted.worldBoneMatrices());
        assertLimbLengthsPreserved(player, base, retargeted, 1.0e-3f);
    }

    @Test
    void invisibleNoDrawArmMeshDoesNotCountAsBakedArms() {
        LoadedSourceModel player = buildSyntheticPlayerModel("test/player_c_arms", 11.0f, 9.5f, false);
        ModelPoseResult playerBase = evaluateBindPlayerPose(player);

        List<SourceBone> bones = new ArrayList<>();
        int spine = addBone(bones, "ValveBiped.Bip01_Spine4", -1, new Vector3f(0, 0, 56), new Quaternionf());
        int rUpper = addBone(bones, "ValveBiped.Bip01_R_UpperArm", spine, new Vector3f(-6, 0, 0), new Quaternionf());
        int rForearm = addBone(bones, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(-10, 0, 0), new Quaternionf());
        int rHand = addBone(bones, "ValveBiped.Bip01_R_Hand", rForearm, new Vector3f(-9, 0, 0), new Quaternionf());
        int petition = addBone(bones, "Petition", rHand, new Vector3f(2, 1, 0), new Quaternionf());
        List<SourceBone> finalized = finalizePoseToBone(bones);

        SourceMesh dummyArmMesh = new SourceMesh(
                0,
                new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0},
                new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1},
                new float[]{1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1},
                new float[]{0, 0, 1, 0, 0, 1},
                new int[]{rHand, 0, 0, 0, rHand, 0, 0, 0, rHand, 0, 0, 0},
                new float[]{1f, 0, 0, 0, 1f, 0, 0, 0, 1f, 0, 0, 0},
                new int[]{0, 1, 2},
                List.of()
        );
        SourceMesh clipboardMesh = new SourceMesh(
                1,
                new float[]{0, 0, 0, 2, 0, 0, 0, 2, 0},
                new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1},
                new float[]{1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1},
                new float[]{0, 0, 1, 0, 0, 1},
                new int[]{petition, 0, 0, 0, petition, 0, 0, 0, petition, 0, 0, 0},
                new float[]{1f, 0, 0, 0, 1f, 0, 0, 0, 1f, 0, 0, 0},
                new int[]{0, 1, 2},
                List.of()
        );
        SourceBodyPart part = new SourceBodyPart("body", 1,
                List.of(new SourceSubModel("c_arms_hev", List.of(dummyArmMesh, clipboardMesh))));
        List<SourceSequence> seqs = List.of(makeConstantSeq("idle", 24.0f, 4, true));

        LoadedSourceModel noDrawWeapon = new LoadedSourceModel(
                "test/c_petition_nodraw", "Petition", finalized, List.of(part),
                List.of(
                        SourceMaterial.builder("warp1_warp").noDraw(true).build(),
                        SourceMaterial.builder("clipboard").build()
                ),
                new int[][]{{0, 1}}, List.of(), seqs, List.of(), 0.025f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );

        assertFalse(WeaponArmRetargeter.hasBakedArmMeshes(noDrawWeapon),
                "Dummy arm mesh with noDraw material must NOT count as baked visible arms");
        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(noDrawWeapon, null);
        WeaponAnimPlaybackState.SourcePose sourcePose = playback.evaluateSourcePose(noDrawWeapon);
        assertNotNull(WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                noDrawWeapon, sourcePose, player, playerBase, true, 0.0f, 0.0f, 1.0f, 1.0f));

        LoadedSourceModel visibleArmWeapon = new LoadedSourceModel(
                "test/v_petition_baked", "Baked", finalized, List.of(part),
                List.of(
                        SourceMaterial.builder("v_hands").noDraw(false).build(),
                        SourceMaterial.builder("clipboard").build()
                ),
                new int[][]{{0, 1}}, List.of(), seqs, List.of(), 0.025f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
        assertTrue(WeaponArmRetargeter.hasBakedArmMeshes(visibleArmWeapon),
                "Visible arm mesh with noDraw=false must still count as baked arms");
    }

    private static LoadedSourceModel buildSyntheticUe4Viewmodel(String id, boolean includeValveBipedProxies) {
        List<SourceBone> bones = new ArrayList<>();
        Quaternionf rBindA = new Quaternionf().rotateY((float) Math.toRadians(-30.0));
        Quaternionf lBindA = new Quaternionf().rotateY((float) Math.toRadians(30.0));

        int root = addBone(bones, "root", -1, new Vector3f(0, 0, 0), new Quaternionf());
        int spine03 = addBone(bones, "spine_03", root, new Vector3f(0, 0, 56), new Quaternionf());

        int lClav = addBone(bones, "clavicle_l", spine03, new Vector3f(3, 0, 2), new Quaternionf());
        int lUpper = addBone(bones, "upperarm_l", lClav, new Vector3f(4, 0, 0), lBindA);
        int lLower = addBone(bones, "lowerarm_l", lUpper, new Vector3f(10.5f, 0, 0), new Quaternionf());
        int lHand = addBone(bones, "hand_l", lLower, new Vector3f(10.5f, 0, 0), new Quaternionf());
        int lIdxMeta = addBone(bones, "index_metacarpal_l", lHand, new Vector3f(1.0f, 0, -0.5f), new Quaternionf());
        addBone(bones, "index_01_l", lIdxMeta, new Vector3f(2.5f, 0, 0), new Quaternionf());
        int lMid = addBone(bones, "middle_01_l", lHand, new Vector3f(3.0f, 0, 0), new Quaternionf());

        int rClav = addBone(bones, "clavicle_r", spine03, new Vector3f(-3, 0, 2), new Quaternionf());
        int rUpper = addBone(bones, "upperarm_r", rClav, new Vector3f(-4, 0, 0), rBindA);
        int rLower = addBone(bones, "lowerarm_r", rUpper, new Vector3f(-10.5f, 0, 0), new Quaternionf());
        int rHand = addBone(bones, "hand_r", rLower, new Vector3f(-10.5f, 0, 0), new Quaternionf());
        int rIdxMeta = addBone(bones, "index_metacarpal_r", rHand, new Vector3f(-1.0f, 0, 0.5f), new Quaternionf());
        addBone(bones, "index_01_r", rIdxMeta, new Vector3f(-2.5f, 0, 0), new Quaternionf());
        int rMid = addBone(bones, "middle_01_r", rHand, new Vector3f(-3.0f, 0, 0), new Quaternionf());

        int melee = addBone(bones, "melee", -1, new Vector3f(-1, 0, -6), new Quaternionf());

        int spine4Proxy = -1;
        if (includeValveBipedProxies) {
            spine4Proxy = addBone(bones, "ValveBiped.Bip01_Spine4", root, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_Clavicle", lClav, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_UpperArm", lUpper, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_Forearm", lLower, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_Hand", lHand, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_Finger2", lMid, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_Clavicle", rClav, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_UpperArm", rUpper, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_Forearm", rLower, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_Hand", rHand, new Vector3f(), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_Finger2", rMid, new Vector3f(), new Quaternionf());
        }

        List<SourceBone> finalized = finalizePoseToBone(bones);
        Quaternionf vmRot = new Quaternionf().rotateZ((float) (Math.PI / 2.0));

        Map<Integer, Quaternionf> idleRots = new HashMap<>();
        if (spine4Proxy >= 0) {
            idleRots.put(spine4Proxy, vmRot);
        } else {
            idleRots.put(spine03, vmRot);
        }
        idleRots.put(rUpper, new Quaternionf().rotateZ((float) Math.toRadians(55.0)).rotateY((float) Math.toRadians(-20.0)));
        idleRots.put(rLower, new Quaternionf().rotateZ((float) Math.toRadians(30.0)));
        idleRots.put(lUpper, new Quaternionf().rotateZ((float) Math.toRadians(-45.0)).rotateY((float) Math.toRadians(15.0)));
        idleRots.put(lLower, new Quaternionf().rotateZ((float) Math.toRadians(-25.0)));
        idleRots.put(rMid, new Quaternionf().rotateY((float) Math.toRadians(15.0)));
        idleRots.put(lMid, new Quaternionf().rotateY((float) Math.toRadians(-15.0)));

        Map<Integer, Quaternionf> swingRots = new HashMap<>();
        if (spine4Proxy >= 0) {
            swingRots.put(spine4Proxy, vmRot);
        } else {
            swingRots.put(spine03, vmRot);
        }
        swingRots.put(rUpper, new Quaternionf().rotateZ((float) Math.toRadians(115.0)).rotateY((float) Math.toRadians(-45.0)));
        swingRots.put(rLower, new Quaternionf().rotateZ((float) Math.toRadians(55.0)));
        swingRots.put(lUpper, new Quaternionf().rotateZ((float) Math.toRadians(-95.0)).rotateY((float) Math.toRadians(40.0)));
        swingRots.put(lLower, new Quaternionf().rotateZ((float) Math.toRadians(-50.0)));
        swingRots.put(rMid, new Quaternionf().rotateY((float) Math.toRadians(65.0)));
        swingRots.put(lMid, new Quaternionf().rotateY((float) Math.toRadians(-65.0)));

        List<SourceSequence> seqs = List.of(
                new SourceSequence("idle", 30.0f, SourceSequence.STUDIO_LOOPING,
                        List.of(new SourceBoneKeyframe(Map.of(melee, new Vector3f(14, -4, -3)), idleRots))),
                new SourceSequence("swing1", 3.0f, 0, List.of(
                        new SourceBoneKeyframe(Map.of(melee, new Vector3f(18, 6, -5)), swingRots),
                        new SourceBoneKeyframe(Map.of(melee, new Vector3f(18, 6, -5)), swingRots),
                        new SourceBoneKeyframe(Map.of(melee, new Vector3f(18, 6, -5)), swingRots)
                ))
        );

        SourceMesh mesh = new SourceMesh(
                0,
                new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0},
                new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1},
                new float[]{1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1},
                new float[]{0, 0, 1, 0, 0, 1},
                new int[]{melee, 0, 0, 0, melee, 0, 0, 0, melee, 0, 0, 0},
                new float[]{1f, 0, 0, 0, 1f, 0, 0, 0, 1f, 0, 0, 0},
                new int[]{0, 1, 2},
                List.of()
        );
        SourceBodyPart part = new SourceBodyPart("body", 1, List.of(new SourceSubModel("ref", List.of(mesh))));

        return new LoadedSourceModel(
                id, id, finalized, List.of(part), List.of(), new int[0][],
                List.of(), seqs, List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
    }

    private static int addBone(List<SourceBone> list, String name, int parent, Vector3f restPos, Quaternionf restQuat) {
        int idx = list.size();
        list.add(new SourceBone(idx, name, parent, restPos, new Quaternionf(restQuat).normalize(), new Matrix4f(), 0, null));
        return idx;
    }

    private static List<SourceBone> finalizePoseToBone(List<SourceBone> raw) {
        int n = raw.size();
        Matrix4f[] world = new Matrix4f[n];
        for (int i = 0; i < n; i++) {
            SourceBone b = raw.get(i);
            Matrix4f local = new Matrix4f().translationRotate(b.restPos(), new Quaternionf(b.restQuat()).normalize());
            world[i] = b.parentIndex() >= 0 ? new Matrix4f(world[b.parentIndex()]).mul(local) : local;
        }
        List<SourceBone> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            SourceBone b = raw.get(i);
            Matrix4f invBind = new Matrix4f(world[i]).invert();
            out.add(new SourceBone(b.index(), b.name(), b.parentIndex(), b.restPos(), b.restQuat(), invBind, b.flags(), b.jiggleParams()));
        }
        return out;
    }

    private static SourceSequence makeConstantSeq(String name, float fps, int numFrames, boolean loop) {
        List<SourceBoneKeyframe> frames = new ArrayList<>(numFrames);
        for (int i = 0; i < numFrames; i++) {
            frames.add(new SourceBoneKeyframe(Map.of(0, new Vector3f()), Map.of(0, new Quaternionf())));
        }
        return new SourceSequence(name, fps, loop ? SourceSequence.STUDIO_LOOPING : 0, frames);
    }
}
