package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProceduralAnimatorTest {

    @Test
    void mapperSupportsValveBipedBip01BipAndMixamoCaseInsensitively() {
        assertEquals(ValveBipedBone.PELVIS, ValveBipedMapper.resolve("valvebiped.bip01_pelvis"));
        assertEquals(ValveBipedBone.HEAD, ValveBipedMapper.resolve("VALVEBIPED.BIP01_HEAD1"));
        assertEquals(ValveBipedBone.L_UPPERARM, ValveBipedMapper.resolve("Bip01_L_UpperArm"));
        assertEquals(ValveBipedBone.R_FOREARM, ValveBipedMapper.resolve("bip_lowerarm_r"));
        assertEquals(ValveBipedBone.L_THIGH, ValveBipedMapper.resolve("mixamorig:LeftUpLeg"));
        assertEquals(ValveBipedBone.R_FOOT, ValveBipedMapper.resolve("MixamoRig:RightFoot"));
        assertNull(ValveBipedMapper.resolve("jiggle_cape"));
    }

    @Test
    void walkCrouchSitHeadLookAttackAndPresetsProduceExpectedPoses() {
        LoadedSourceModel aPoseModel = buildValveBipedTestModel(false);
        LoadedSourceModel tPoseModel = buildValveBipedTestModel(true);
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(aPoseModel.bones());
        assertEquals(23, rig.mappedCount());

        GModAnimationService service = new GModAnimationService();

        // 1. Bind & preset poses on both A-pose and pure horizontal T-pose models
        for (LoadedSourceModel model : List.of(aPoseModel, tPoseModel)) {
            ModelPoseResult tPose = service.evaluate("p-t", model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "T_POSE"));
            Vector3f lUpperPosT = tPose.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_UPPERARM)].getTranslation(new Vector3f());
            Vector3f lForePosT = tPose.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_FOREARM)].getTranslation(new Vector3f());
            assertEquals(lUpperPosT.y, lForePosT.y, 0.05f, "T-pose arm should be horizontal");

            ModelPoseResult aPose = service.evaluate("p-a", model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "A_POSE"));
            Vector3f lUpperPosA = aPose.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_UPPERARM)].getTranslation(new Vector3f());
            Vector3f lForePosA = aPose.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_FOREARM)].getTranslation(new Vector3f());
            assertTrue(lForePosA.y < lUpperPosA.y - 0.1f, "A-pose forearm should be noticeably below shoulder");

            // In AUTO standing and IDLE, arms must drop naturally (< -60 deg) even on pure T-pose models
            for (String mode : List.of("AUTO", "IDLE")) {
                ModelPoseResult rest = service.evaluate("p-rest-" + mode, model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, mode));
                Vector3f lUpper = rest.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_UPPERARM)].getTranslation(new Vector3f());
                Vector3f lFore = rest.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_FOREARM)].getTranslation(new Vector3f());
                Vector3f lHand = rest.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_HAND)].getTranslation(new Vector3f());
                assertTrue(lHand.y < lUpper.y - 0.35f, mode + " hand should drop naturally below shoulder");
                float elevDeg = (float) Math.toDegrees(Math.atan2(lFore.y - lUpper.y, Math.hypot(lFore.x - lUpper.x, lFore.z - lUpper.z)));
                assertTrue(elevDeg < -60.0f, mode + " upper arm elevation expected < -60 deg, got " + elevDeg);
            }

            // In AUTO walking, left & right hands swing in opposite Z directions and elbows bend forward
            ModelPoseResult walkArm = service.evaluate("p-walk-arm", model, inputWith(0.5f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "AUTO"));
            Vector3f lHandWalk = walkArm.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_HAND)].getTranslation(new Vector3f());
            Vector3f rHandWalk = walkArm.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_HAND)].getTranslation(new Vector3f());
            Vector3f rForeWalk = walkArm.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_FOREARM)].getTranslation(new Vector3f());
            Vector3f rUpperWalk = walkArm.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_UPPERARM)].getTranslation(new Vector3f());
            assertTrue(lHandWalk.z * rHandWalk.z < 0.0f, "Left and right hands should swing to opposite Z sides");
            assertTrue(Math.abs(lHandWalk.z - rHandWalk.z) > 0.15f, "Walk arm swing amplitude too small");
            assertTrue(rHandWalk.z - rForeWalk.z > rForeWalk.z - rUpperWalk.z, "Forward-swinging elbow should bend forward");
        }

        LoadedSourceModel model = aPoseModel;

        // 2. Idle breathing changes spine/clavicle over time
        ModelPoseResult idle0 = service.evaluate("p-idle", model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "IDLE"));
        ModelPoseResult idle1 = service.evaluate("p-idle", model, inputWith(0.7f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "IDLE"));
        assertNotEquals(
                idle0.worldBoneMatrices()[rig.indexOf(ValveBipedBone.SPINE2)],
                idle1.worldBoneMatrices()[rig.indexOf(ValveBipedBone.SPINE2)]
        );

        // 3. Walk cycle swings left & right feet in opposite Z directions
        ModelPoseResult walk = service.evaluate("p-walk", model, inputWith(1.0f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "AUTO"));
        Vector3f lFootWalk = walk.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_FOOT)].getTranslation(new Vector3f());
        Vector3f rFootWalk = walk.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_FOOT)].getTranslation(new Vector3f());
        assertTrue(lFootWalk.z * rFootWalk.z < 0.0f, "Left and right legs should swing to opposite forward/back sides");

        // 4. Crouch drops pelvis height while keeping feet planted on the ground (zero ground sinking)
        ModelPoseResult stand = service.evaluate("p-stand", model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "AUTO"));
        ModelPoseResult crouch = service.evaluate("p-crouch", model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, true, false, true, false, false, false, false, false, "AUTO"));
        float standPelvisY = stand.worldBoneMatrices()[rig.indexOf(ValveBipedBone.PELVIS)].getTranslation(new Vector3f()).y;
        float crouchPelvisY = crouch.worldBoneMatrices()[rig.indexOf(ValveBipedBone.PELVIS)].getTranslation(new Vector3f()).y;
        assertTrue(crouchPelvisY < standPelvisY - 0.1f, "Crouching should lower pelvis");
        float standLFootY = stand.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_FOOT)].getTranslation(new Vector3f()).y;
        float crouchLFootY = crouch.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_FOOT)].getTranslation(new Vector3f()).y;
        float standRFootY = stand.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_FOOT)].getTranslation(new Vector3f()).y;
        float crouchRFootY = crouch.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_FOOT)].getTranslation(new Vector3f()).y;
        assertEquals(standLFootY, crouchLFootY, 0.005f, "Left foot must remain planted at ground height when crouching");
        assertEquals(standRFootY, crouchRFootY, 0.005f, "Right foot must remain planted at ground height when crouching");

        // 5. Sitting raises feet forward relative to thighs
        ModelPoseResult sit = service.evaluate("p-sit", model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, true, false, false, "AUTO"));
        Vector3f sitPelvis = sit.worldBoneMatrices()[rig.indexOf(ValveBipedBone.PELVIS)].getTranslation(new Vector3f());
        Vector3f sitCalf = sit.worldBoneMatrices()[rig.indexOf(ValveBipedBone.L_CALF)].getTranslation(new Vector3f());
        assertTrue(sitCalf.z > sitPelvis.z + 0.15f, "Sitting should pitch thighs forward so knees move +Z");

        // 6. Swim / Elytra pitch head/spine forward horizontally
        ModelPoseResult swim = service.evaluate("p-swim", model, inputWith(0.5f, 2.0f, 0.8f, 0.0f, 0.0f, 0.0f, false, false, false, true, false, false, false, false, "AUTO"));
        Vector3f swimHead = swim.worldBoneMatrices()[rig.indexOf(ValveBipedBone.HEAD)].getTranslation(new Vector3f());
        Vector3f swimPelvis = swim.worldBoneMatrices()[rig.indexOf(ValveBipedBone.PELVIS)].getTranslation(new Vector3f());
        assertTrue(swimHead.z > swimPelvis.z + 0.3f, "Swimming should pitch body horizontally forward");

        // 7. Head look rotates head smoothly across positive/negative yaw & pitch with zero roll
        ModelPoseResult lookA = service.evaluate("p-lookA", model, inputWith(0.0f, 0.0f, 0.0f, 60.0f, 25.0f, 0.0f, false, false, true, false, false, false, false, false, "AUTO"));
        ModelPoseResult lookClamped = service.evaluate("p-lookB", model, inputWith(0.0f, 0.0f, 0.0f, 180.0f, 25.0f, 0.0f, false, false, true, false, false, false, false, false, "AUTO"));
        assertNotEquals(stand.worldBoneMatrices()[rig.indexOf(ValveBipedBone.HEAD)], lookA.worldBoneMatrices()[rig.indexOf(ValveBipedBone.HEAD)]);
        assertNotNull(lookClamped);

        int headIdx = rig.indexOf(ValveBipedBone.HEAD);
        for (float[] angles : new float[][]{{60.0f, 35.0f}, {-60.0f, -35.0f}, {45.0f, -25.0f}, {-45.0f, 25.0f}}) {
            float yaw = angles[0];
            float pitch = angles[1];
            ModelPoseResult lookPose = service.evaluate("p-look-roll", model, inputWith(0.0f, 0.0f, 0.0f, yaw, pitch, 0.0f, false, false, true, false, false, false, false, false, "AUTO"));
            Matrix4f headMat = lookPose.worldBoneMatrices()[headIdx];
            // In buildValveBipedTestModel(false) (rootYaw=-90), column 0 is head forward (+Z at rest) and column 1 is head left (+X at rest)
            org.joml.Vector4f fwdCol = headMat.getColumn(0, new org.joml.Vector4f());
            org.joml.Vector4f leftCol = headMat.getColumn(1, new org.joml.Vector4f());
            Vector3f headForward = new Vector3f(fwdCol.x, fwdCol.y, fwdCol.z).normalize();
            Vector3f headLeft = new Vector3f(leftCol.x, leftCol.y, leftCol.z).normalize();
            assertEquals(0.0f, headLeft.y, 1e-4f, "Head left/right axis must stay horizontal (zero roll) for yaw=" + yaw + ", pitch=" + pitch);
            if (pitch > 0.0f) {
                assertTrue(headForward.y < -0.2f, "Positive headPitchDeg should look down");
            } else {
                assertTrue(headForward.y > 0.2f, "Negative headPitchDeg should look up");
            }
            if (yaw > 0.0f) {
                assertTrue(headForward.x < -0.2f, "Positive headYawDeg should look right (-X)");
            } else {
                assertTrue(headForward.x > 0.2f, "Negative headYawDeg should look left (+X)");
            }
        }

        // 8. Attack swing & Wave (on both A-pose and T-pose models)
        ModelPoseResult attack = service.evaluate("p-atk", model, inputWith(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.5f, false, false, true, false, false, false, true, false, "AUTO"));
        Vector3f rHandStand = stand.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_HAND)].getTranslation(new Vector3f());
        Vector3f rHandAtk = attack.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_HAND)].getTranslation(new Vector3f());
        assertTrue(rHandAtk.z > rHandStand.z + 0.1f, "Attack swing should extend right hand forward");

        for (LoadedSourceModel waveModel : List.of(aPoseModel, tPoseModel)) {
            ModelPoseResult wave = service.evaluate("p-wave", waveModel, inputWith(0.3f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, false, true, false, false, false, false, false, "WAVE"));
            Vector3f rHandWave = wave.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_HAND)].getTranslation(new Vector3f());
            Vector3f rUpperWave = wave.worldBoneMatrices()[rig.indexOf(ValveBipedBone.R_UPPERARM)].getTranslation(new Vector3f());
            assertTrue(rHandWave.y > rUpperWave.y + 0.15f, "Wave preset should raise right hand overhead");
        }
    }

    @Test
    void jumpWalkTransitionSmoothByDefaultAndSnapsWhenDisabled() {
        assertTrue(AnimationTransitionSettings.DEFAULT.jumpWalk());
        assertFalse(AnimationTransitionSettings.DEFAULT.walkIdle());
        assertFalse(AnimationTransitionSettings.DEFAULT.walkSprint());
        assertFalse(AnimationTransitionSettings.DEFAULT.crouch());
        assertFalse(AnimationTransitionSettings.DEFAULT.swim());
        assertFalse(AnimationTransitionSettings.DEFAULT.elytra());
        assertFalse(AnimationTransitionSettings.DEFAULT.sit());
        assertFalse(AnimationTransitionSettings.DEFAULT.heldItem());
        assertFalse(AnimationTransitionSettings.DEFAULT.poseChange());
        assertEquals(0.18f, AnimationTransitionSettings.DEFAULT.transitionDurationSec(), 1e-6f);
        assertEquals(AnimationTransitionSettings.DEFAULT, AnimationTransitionSettings.fromClientConfig());

        LoadedSourceModel model = buildValveBipedTestModel(false);
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(model.bones());
        int lHandIdx = rig.indexOf(ValveBipedBone.L_HAND);
        int lFootIdx = rig.indexOf(ValveBipedBone.L_FOOT);

        EntityAnimInput walkIn = inputWithDt(0.0f, 0.06f, 0.0f, 1.0f, false, false, true, false, false, false, false, "AUTO");
        EntityAnimInput jumpIn = inputWithDt(0.0f, 0.06f, 0.0f, 1.0f, false, false, false, false, false, false, false, "AUTO");
        EntityAnimInput jumpSettleIn = inputWithDt(0.0f, 0.25f, 0.0f, 1.0f, false, false, false, false, false, false, false, "AUTO");
        EntityAnimInput landSettleIn = inputWithDt(0.0f, 0.25f, 0.0f, 1.0f, false, false, true, false, false, false, false, "AUTO");

        // Reference settled poses
        GModAnimationService refSvc = new GModAnimationService(16, () -> AnimationTransitionSettings.NONE);
        ModelPoseResult settledWalk = refSvc.evaluate("ref-walk", model, walkIn);
        ModelPoseResult settledJump = refSvc.evaluate("ref-jump", model, jumpIn);
        float walkHandX = bonePos(settledWalk, lHandIdx).x;
        float jumpHandX = bonePos(settledJump, lHandIdx).x;
        float walkFootZ = bonePos(settledWalk, lFootIdx).z;
        float jumpFootZ = bonePos(settledJump, lFootIdx).z;

        // With DEFAULT settings: walk -> jump is strictly intermediate at dt=0.06f, converges by 0.25s, and lands smoothly
        GModAnimationService defaultSvc = new GModAnimationService(64, () -> AnimationTransitionSettings.DEFAULT);
        defaultSvc.evaluate("p-jw", model, walkIn);
        ModelPoseResult midJump = defaultSvc.evaluate("p-jw", model, jumpIn);
        assertStrictlyBetween(bonePos(midJump, lHandIdx).x, walkHandX, jumpHandX, "Jump arm should blend smoothly");
        assertStrictlyBetween(bonePos(midJump, lFootIdx).z, walkFootZ, jumpFootZ, "Jump leg should blend smoothly");

        ModelPoseResult doneJump = defaultSvc.evaluate("p-jw", model, jumpSettleIn);
        assertEquals(jumpHandX, bonePos(doneJump, lHandIdx).x, 1e-4f, "Jump arm should converge by 0.25s");
        assertEquals(jumpFootZ, bonePos(doneJump, lFootIdx).z, 1e-4f, "Jump leg should converge by 0.25s");

        ModelPoseResult midLand = defaultSvc.evaluate("p-jw", model, walkIn);
        assertStrictlyBetween(bonePos(midLand, lHandIdx).x, jumpHandX, walkHandX, "Landing arm should blend smoothly back");
        assertStrictlyBetween(bonePos(midLand, lFootIdx).z, jumpFootZ, walkFootZ, "Landing leg should blend smoothly back");

        ModelPoseResult doneLand = defaultSvc.evaluate("p-jw", model, landSettleIn);
        assertEquals(walkHandX, bonePos(doneLand, lHandIdx).x, 1e-4f, "Landing arm should converge");
        assertEquals(walkFootZ, bonePos(doneLand, lFootIdx).z, 1e-4f, "Landing leg should converge");

        // With NONE settings: walk -> jump snaps immediately on frame 1
        GModAnimationService noneSvc = new GModAnimationService(64, () -> AnimationTransitionSettings.NONE);
        noneSvc.evaluate("p-jw-none", model, walkIn);
        ModelPoseResult snappedJump = noneSvc.evaluate("p-jw-none", model, jumpIn);
        assertEquals(jumpHandX, bonePos(snappedJump, lHandIdx).x, 1e-4f, "NONE should snap jump arm on frame 1");
        assertEquals(jumpFootZ, bonePos(snappedJump, lFootIdx).z, 1e-4f, "NONE should snap jump leg on frame 1");
    }

    @Test
    void additionalTransitionOptionsControlIndividualCategories() {
        LoadedSourceModel model = buildValveBipedTestModel(false);
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(model.bones());
        float dur = 0.20f;
        float midDt = dur * 0.4f;
        float settleDt = dur * 1.5f;

        // 1. walkSprint
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.L_FOOT), v -> v.z,
                inputWithDt(0.0f, midDt, 0.0f, 1.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 1.0f, false, true, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, settleDt, 0.0f, 1.0f, false, true, true, false, false, false, false, "AUTO"),
                new AnimationTransitionSettings(false, false, true, false, false, false, false, false, false, dur),
                "walkSprint"
        );

        // 2. walkIdle (exponential damping settles cleanly by 3.5 * dur)
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.L_FOOT), v -> v.z,
                inputWithDt(0.0f, midDt, 0.0f, 1.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, dur * 3.5f, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                new AnimationTransitionSettings(false, true, false, false, false, false, false, false, false, dur),
                "walkIdle"
        );

        // 3. crouch
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.PELVIS), v -> v.y,
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, true, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, settleDt, 0.0f, 0.0f, true, false, true, false, false, false, false, "AUTO"),
                new AnimationTransitionSettings(false, false, false, true, false, false, false, false, false, dur),
                "crouch"
        );

        // 4. swim
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.HEAD), v -> v.z,
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, false, true, false, false, false, "AUTO"),
                inputWithDt(0.0f, settleDt, 0.0f, 0.0f, false, false, false, true, false, false, false, "AUTO"),
                new AnimationTransitionSettings(false, false, false, false, true, false, false, false, false, dur),
                "swim"
        );

        // 5. elytra
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.HEAD), v -> v.z,
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, false, false, true, false, false, "AUTO"),
                inputWithDt(0.0f, settleDt, 0.0f, 0.0f, false, false, false, false, true, false, false, "AUTO"),
                new AnimationTransitionSettings(false, false, false, false, false, true, false, false, false, dur),
                "elytra"
        );

        // 6. sit
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.PELVIS), v -> v.y,
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, true, false, "AUTO"),
                inputWithDt(0.0f, settleDt, 0.0f, 0.0f, false, false, true, false, false, true, false, "AUTO"),
                new AnimationTransitionSettings(false, false, false, false, false, false, true, false, false, dur),
                "sit"
        );

        // 7. heldItem
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.R_HAND), v -> v.z,
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, true, "AUTO"),
                inputWithDt(0.0f, settleDt, 0.0f, 0.0f, false, false, true, false, false, false, true, "AUTO"),
                new AnimationTransitionSettings(false, false, false, false, false, false, false, true, false, dur),
                "heldItem"
        );

        // 8. poseChange (IDLE -> WAVE and AUTO -> T_POSE)
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.R_HAND), v -> v.y,
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "IDLE"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "WAVE"),
                inputWithDt(0.0f, settleDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "WAVE"),
                new AnimationTransitionSettings(false, false, false, false, false, false, false, false, true, dur),
                "poseChange(IDLE->WAVE)"
        );
        verifyCategoryTransition(
                model, rig.indexOf(ValveBipedBone.L_HAND), v -> v.y,
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"),
                inputWithDt(0.0f, midDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "T_POSE"),
                inputWithDt(0.0f, settleDt, 0.0f, 0.0f, false, false, true, false, false, false, false, "T_POSE"),
                new AnimationTransitionSettings(false, false, false, false, false, false, false, false, true, dur),
                "poseChange(AUTO->T_POSE)"
        );
    }

    @Test
    void midTransitionReversalAndModelSwitchRemainFiniteAndSafe() {
        LoadedSourceModel model = buildValveBipedTestModel(false);
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(model.bones());
        int lHandIdx = rig.indexOf(ValveBipedBone.L_HAND);
        int headIdx = rig.indexOf(ValveBipedBone.HEAD);

        GModAnimationService svc = new GModAnimationService(64, () -> AnimationTransitionSettings.ALL_ENABLED);

        EntityAnimInput walk = inputWithDt(0.0f, 0.06f, 0.0f, 1.0f, false, false, true, false, false, false, false, "AUTO");
        EntityAnimInput jump = inputWithDt(0.0f, 0.06f, 0.0f, 1.0f, false, false, false, false, false, false, false, "AUTO");
        EntityAnimInput walkStepBack = inputWithDt(0.0f, 0.03f, 0.0f, 1.0f, false, false, true, false, false, false, false, "AUTO");

        ModelPoseResult pWalk = svc.evaluate("rev-1", model, walk);
        ModelPoseResult pJumpMid = svc.evaluate("rev-1", model, jump);
        ModelPoseResult pReverse = svc.evaluate("rev-1", model, walkStepBack);
        assertAllMatricesFinite(pWalk);
        assertAllMatricesFinite(pJumpMid);
        assertAllMatricesFinite(pReverse);

        float walkX = bonePos(pWalk, lHandIdx).x;
        float midJumpX = bonePos(pJumpMid, lHandIdx).x;
        float revX = bonePos(pReverse, lHandIdx).x;
        assertStrictlyBetween(revX, walkX, midJumpX, "Mid-blend WALK->JUMP->WALK reversal should step smoothly back");

        // Mid-crossfade reversal STAND -> SWIM -> STAND
        EntityAnimInput stand = inputWithDt(0.0f, 0.07f, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO");
        EntityAnimInput swim = inputWithDt(0.0f, 0.07f, 0.0f, 0.0f, false, false, false, true, false, false, false, "AUTO");
        ModelPoseResult s0 = svc.evaluate("rev-2", model, stand);
        ModelPoseResult s1 = svc.evaluate("rev-2", model, swim);
        ModelPoseResult s2 = svc.evaluate("rev-2", model, stand);
        assertAllMatricesFinite(s0);
        assertAllMatricesFinite(s1);
        assertAllMatricesFinite(s2);
        assertStrictlyBetween(bonePos(s2, headIdx).z, bonePos(s0, headIdx).z, bonePos(s1, headIdx).z,
                "Mid-crossfade STAND->SWIM->STAND reversal should remain continuous");

        // Switch to a different model ID and different bone count on the same instanceKey mid-transition
        List<SourceBone> miniBones = new ArrayList<>();
        addBone(miniBones, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, 0, 20), new Quaternionf());
        addBone(miniBones, "ValveBiped.Bip01_Head1", 0, new Vector3f(0, 0, 20), new Quaternionf());
        LoadedSourceModel miniModel = new LoadedSourceModel(
                "test:mini_2bone", "Mini", miniBones, List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(), 0.025f, -90.0f,
                new Vector3f(0, 1.0f, 0), new Vector3f(-0.3f, 0, -0.3f), new Vector3f(0.3f, 1.0f, 0.3f)
        );
        ModelPoseResult switched = svc.evaluate("rev-2", miniModel, stand);
        assertEquals(2, switched.worldBoneMatrices().length);
        assertEquals(2, switched.skinningMatrices().length);
        assertAllMatricesFinite(switched);
    }

    @Test
    void crouchKeepsFeetAndToesPlantedAcrossShortLeggedAndAngledBindRigs() {
        List<LoadedSourceModel> models = List.of(
                buildValveBipedTestModel(false),
                buildCustomLegTestModel("test:short_legs", 22.0f, 0.0f, -9.0f, 0.0f, -9.0f),
                buildCustomLegTestModel("test:knees_forward_bind", 38.0f, 2.5f, -17.0f, -2.5f, -17.0f),
                buildCustomLegTestModel("test:knees_back_bind", 38.0f, -2.0f, -17.0f, 2.0f, -17.0f)
        );

        GModAnimationService svc = new GModAnimationService(32, () -> new AnimationTransitionSettings(
                false, false, false, true, false, false, false, false, false, 0.20f
        ));

        for (LoadedSourceModel model : models) {
            MappedSkeleton rig = ValveBipedMapper.mapSkeleton(model.bones());
            int pelvisIdx = rig.indexOf(ValveBipedBone.PELVIS);
            int lFootIdx = rig.indexOf(ValveBipedBone.L_FOOT);
            int rFootIdx = rig.indexOf(ValveBipedBone.R_FOOT);
            int lToeIdx = rig.indexOf(ValveBipedBone.L_TOE);
            int rToeIdx = rig.indexOf(ValveBipedBone.R_TOE);

            String key = "crouch-plant-" + model.modelId();
            ModelPoseResult stand = svc.evaluate(key, model,
                    inputWithDt(0.0f, 0.05f, 0.0f, 0.0f, false, false, true, false, false, false, false, "AUTO"));
            ModelPoseResult midCrouch = svc.evaluate(key, model,
                    inputWithDt(0.10f, 0.10f, 0.0f, 0.0f, true, false, true, false, false, false, false, "AUTO"));
            ModelPoseResult fullCrouch = svc.evaluate(key, model,
                    inputWithDt(0.40f, 0.30f, 0.0f, 0.0f, true, false, true, false, false, false, false, "AUTO"));

            float standPelvisY = bonePos(stand, pelvisIdx).y;
            assertTrue(bonePos(midCrouch, pelvisIdx).y < standPelvisY - 0.001f, model.modelId() + " mid-crouch lowers pelvis");
            assertTrue(bonePos(fullCrouch, pelvisIdx).y < bonePos(midCrouch, pelvisIdx).y - 0.02f, model.modelId() + " full crouch lowers pelvis further");
            assertTrue(bonePos(fullCrouch, pelvisIdx).y < standPelvisY - 0.05f, model.modelId() + " full crouch drops pelvis meaningfully");

            float standLFootY = bonePos(stand, lFootIdx).y;
            float standRFootY = bonePos(stand, rFootIdx).y;
            float standLToeY = bonePos(stand, lToeIdx).y;
            float standRToeY = bonePos(stand, rToeIdx).y;

            for (ModelPoseResult pose : List.of(midCrouch, fullCrouch)) {
                assertEquals(standLFootY, bonePos(pose, lFootIdx).y, 1e-4f, model.modelId() + " L_FOOT planted");
                assertEquals(standRFootY, bonePos(pose, rFootIdx).y, 1e-4f, model.modelId() + " R_FOOT planted");
                assertEquals(standLToeY, bonePos(pose, lToeIdx).y, 1e-4f, model.modelId() + " L_TOE planted");
                assertEquals(standRToeY, bonePos(pose, rToeIdx).y, 1e-4f, model.modelId() + " R_TOE planted");
            }
        }
    }

    private static LoadedSourceModel buildCustomLegTestModel(
            String modelId,
            float pelvisZ,
            float thighFwdX,
            float thighDz,
            float calfFwdX,
            float calfDz
    ) {
        List<SourceBone> bones = new ArrayList<>();
        addBone(bones, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, 0, pelvisZ), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_Spine", 0, new Vector3f(0, 0, 8), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_Spine1", 1, new Vector3f(0, 0, 8), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_Head1", 2, new Vector3f(0, 0, 12), new Quaternionf());

        addBone(bones, "ValveBiped.Bip01_L_Thigh", 0, new Vector3f(0, 4, -2), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Calf", 4, new Vector3f(thighFwdX, 0, thighDz), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Foot", 5, new Vector3f(calfFwdX, 0, calfDz), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Toe0", 6, new Vector3f(5, 0, -2), new Quaternionf());

        addBone(bones, "ValveBiped.Bip01_R_Thigh", 0, new Vector3f(0, -4, -2), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_Calf", 8, new Vector3f(thighFwdX, 0, thighDz), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_Foot", 9, new Vector3f(calfFwdX, 0, calfDz), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_Toe0", 10, new Vector3f(5, 0, -2), new Quaternionf());

        return new LoadedSourceModel(
                modelId,
                modelId,
                bones,
                List.of(),
                List.of(),
                new int[0][],
                List.of(),
                List.of(),
                List.of(),
                0.025f,
                -90.0f,
                new Vector3f(0.0f, 1.5f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );
    }

    private static void verifyCategoryTransition(
            LoadedSourceModel model,
            int boneIdx,
            java.util.function.ToDoubleFunction<Vector3f> extractor,
            EntityAnimInput fromInput,
            EntityAnimInput toMidInput,
            EntityAnimInput toSettleInput,
            AnimationTransitionSettings enabledSettings,
            String label
    ) {
        GModAnimationService disabledSvc = new GModAnimationService(64, () -> AnimationTransitionSettings.NONE);
        ModelPoseResult startDisabled = disabledSvc.evaluate("dis-" + label, model, fromInput);
        ModelPoseResult afterDisabled = disabledSvc.evaluate("dis-" + label, model, toMidInput);

        GModAnimationService refSvc = new GModAnimationService(16, () -> AnimationTransitionSettings.NONE);
        ModelPoseResult settledRef = refSvc.evaluate("ref-" + label, model, toMidInput);

        float startVal = (float) extractor.applyAsDouble(bonePos(startDisabled, boneIdx));
        float settledVal = (float) extractor.applyAsDouble(bonePos(settledRef, boneIdx));
        float disabledVal = (float) extractor.applyAsDouble(bonePos(afterDisabled, boneIdx));
        assertEquals(settledVal, disabledVal, 1e-4f, label + " should snap immediately when disabled");

        GModAnimationService enabledSvc = new GModAnimationService(64, () -> enabledSettings);
        enabledSvc.evaluate("en-" + label, model, fromInput);
        ModelPoseResult midResult = enabledSvc.evaluate("en-" + label, model, toMidInput);
        ModelPoseResult settledResult = enabledSvc.evaluate("en-" + label, model, toSettleInput);
        assertAllMatricesFinite(midResult);
        assertAllMatricesFinite(settledResult);

        float midVal = (float) extractor.applyAsDouble(bonePos(midResult, boneIdx));
        float endVal = (float) extractor.applyAsDouble(bonePos(settledResult, boneIdx));
        assertStrictlyBetween(midVal, startVal, settledVal, label + " should be strictly intermediate when enabled");
        assertEquals(settledVal, endVal, 2e-3f, label + " should settle to target after transition duration");
    }

    private static Vector3f bonePos(ModelPoseResult pose, int boneIdx) {
        return pose.worldBoneMatrices()[boneIdx].getTranslation(new Vector3f());
    }

    private static void assertStrictlyBetween(float value, float a, float b, String message) {
        float lo = Math.min(a, b);
        float hi = Math.max(a, b);
        assertTrue(value > lo + 1e-4f && value < hi - 1e-4f,
                message + " (expected strictly between " + lo + " and " + hi + ", got " + value + ")");
    }

    private static void assertAllMatricesFinite(ModelPoseResult pose) {
        for (Matrix4f m : pose.worldBoneMatrices()) {
            assertMatrixFinite(m);
        }
        for (Matrix4f m : pose.skinningMatrices()) {
            assertMatrixFinite(m);
        }
    }

    private static void assertMatrixFinite(Matrix4f m) {
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                assertTrue(Float.isFinite(m.get(c, r)), "Non-finite matrix entry at (" + c + "," + r + ")");
            }
        }
    }

    private static EntityAnimInput inputWithDt(
            float age, float dt, float limbSwing, float limbSwingAmt,
            boolean crouch, boolean sprint, boolean onGround, boolean swim, boolean elytra, boolean passenger,
            boolean holdR, String poseMode
    ) {
        return new EntityAnimInput(
                age, dt, limbSwing, limbSwingAmt, 0.0f, 0.0f, 0.0f,
                crouch, sprint, onGround, swim, elytra, passenger, holdR, false,
                new Vector3f(), 0.0f, ModelAppearanceConfig.DEFAULT.withPoseMode(poseMode)
        );
    }

    private static EntityAnimInput inputWith(
            float age, float limbSwing, float limbSwingAmt, float headYaw, float headPitch, float attackAnim,
            boolean crouch, boolean sprint, boolean onGround, boolean swim, boolean elytra, boolean passenger,
            boolean holdR, boolean holdL, String poseMode
    ) {
        return new EntityAnimInput(
                age, 0.05f, limbSwing, limbSwingAmt, headYaw, headPitch, attackAnim,
                crouch, sprint, onGround, swim, elytra, passenger, holdR, holdL,
                new Vector3f(), 0.0f, ModelAppearanceConfig.DEFAULT.withPoseMode(poseMode)
        );
    }

    /**
     * Builds a complete 23-bone ValveBiped skeleton in Source Z-up coordinates (+X forward, +Y left, +Z up)
     * with rootYawOffsetDeg = -90 so character faces +Z in Minecraft space.
     */
    private static LoadedSourceModel buildValveBipedTestModel(boolean horizontalTPose) {
        List<SourceBone> bones = new ArrayList<>();
        // Use simple local translations in Source Z-up space (scale = 0.025 -> ~1.8m tall)
        addBone(bones, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, 0, 38), new Quaternionf());                  // 0
        addBone(bones, "ValveBiped.Bip01_Spine", 0, new Vector3f(0, 0, 5), new Quaternionf());                    // 1
        addBone(bones, "ValveBiped.Bip01_Spine1", 1, new Vector3f(0, 0, 5), new Quaternionf());                   // 2
        addBone(bones, "ValveBiped.Bip01_Spine2", 2, new Vector3f(0, 0, 5), new Quaternionf());                   // 3
        addBone(bones, "ValveBiped.Bip01_Spine4", 3, new Vector3f(0, 0, 5), new Quaternionf());                   // 4
        addBone(bones, "ValveBiped.Bip01_Neck1", 4, new Vector3f(0, 0, 4), new Quaternionf());                    // 5
        addBone(bones, "ValveBiped.Bip01_Head1", 5, new Vector3f(0, 0, 5), new Quaternionf());                    // 6

        float armZ = horizontalTPose ? 0.0f : -8.0f;
        float foreZ = horizontalTPose ? 0.0f : -7.0f;
        float armY = horizontalTPose ? 11.0f : 8.0f;
        float foreY = horizontalTPose ? 10.0f : 7.0f;

        // Left arm
        addBone(bones, "ValveBiped.Bip01_L_Clavicle", 4, new Vector3f(0, 3, 2), new Quaternionf());               // 7
        addBone(bones, "ValveBiped.Bip01_L_UpperArm", 7, new Vector3f(0, 4, 0), new Quaternionf());               // 8
        addBone(bones, "ValveBiped.Bip01_L_Forearm", 8, new Vector3f(0, armY, armZ), new Quaternionf());          // 9
        addBone(bones, "ValveBiped.Bip01_L_Hand", 9, new Vector3f(0, foreY, foreZ), new Quaternionf());           // 10

        // Right arm
        addBone(bones, "ValveBiped.Bip01_R_Clavicle", 4, new Vector3f(0, -3, 2), new Quaternionf());              // 11
        addBone(bones, "ValveBiped.Bip01_R_UpperArm", 11, new Vector3f(0, -4, 0), new Quaternionf());             // 12
        addBone(bones, "ValveBiped.Bip01_R_Forearm", 12, new Vector3f(0, -armY, armZ), new Quaternionf());        // 13
        addBone(bones, "ValveBiped.Bip01_R_Hand", 13, new Vector3f(0, -foreY, foreZ), new Quaternionf());         // 14

        // Left leg
        addBone(bones, "ValveBiped.Bip01_L_Thigh", 0, new Vector3f(0, 4, -2), new Quaternionf());                 // 15
        addBone(bones, "ValveBiped.Bip01_L_Calf", 15, new Vector3f(0, 0, -17), new Quaternionf());                // 16
        addBone(bones, "ValveBiped.Bip01_L_Foot", 16, new Vector3f(0, 0, -17), new Quaternionf());                // 17
        addBone(bones, "ValveBiped.Bip01_L_Toe0", 17, new Vector3f(5, 0, -2), new Quaternionf());                 // 18

        // Right leg
        addBone(bones, "ValveBiped.Bip01_R_Thigh", 0, new Vector3f(0, -4, -2), new Quaternionf());                // 19
        addBone(bones, "ValveBiped.Bip01_R_Calf", 19, new Vector3f(0, 0, -17), new Quaternionf());                // 20
        addBone(bones, "ValveBiped.Bip01_R_Foot", 20, new Vector3f(0, 0, -17), new Quaternionf());                // 21
        addBone(bones, "ValveBiped.Bip01_R_Toe0", 21, new Vector3f(5, 0, -2), new Quaternionf());                 // 22

        return new LoadedSourceModel(
                "test:valvebiped",
                "Test ValveBiped",
                bones,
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
    }

    private static void addBone(List<SourceBone> bones, String name, int parent, Vector3f pos, Quaternionf rot) {
        int idx = bones.size();
        Matrix4f bind = new Matrix4f().translationRotate(pos, rot);
        if (parent >= 0) {
            Matrix4f parentBindInv = new Matrix4f(bones.get(parent).poseToBone()).invert();
            bind = parentBindInv.mul(bind);
        }
        bones.add(new SourceBone(idx, name, parent, pos, rot, bind.invert(), 0, null));
    }
}
