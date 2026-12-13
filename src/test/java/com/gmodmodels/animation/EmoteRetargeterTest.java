package com.gmodmodels.animation;

import com.gmodmodels.animation.EmoteRetargeter.VanillaEmotePose;
import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.config.EmotePreferencesStore;
import com.gmodmodels.config.EmotePreferencesStore.EmoteCameraMode;
import com.gmodmodels.source.model.CanonicalValveBipedBind;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EmoteRetargeterTest {

    @TempDir
    Path tempDir;

    @Test
    void fullBodyRetargetPreservesExactLimbLengthsProperRotationsAndAccessoryOffset() {
        LoadedSourceModel standardPlayer = buildSyntheticHumanoid("test/standard_player", 18.0f, 17.0f, 12.0f, 10.0f, false);
        LoadedSourceModel shortLeggedPlayer = buildSyntheticHumanoid("test/tung_tung_sahur", 8.5f, 7.5f, 9.0f, 7.5f, true);
        LoadedSourceModel emoteRig = buildSyntheticHumanoid("test/actmod_rig", 18.0f, 17.0f, 12.0f, 10.0f, false);
        SourceSequence danceSeq = buildSyntheticDanceSequence(emoteRig, false);
        EmoteDefinition def = makeSequenceEmote("actmod:dance_test", "Dance Test", true, 0.0f, 0.0f, 0.0f);

        for (LoadedSourceModel player : List.of(standardPlayer, shortLeggedPlayer)) {
            ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
            ModelPoseResult bindPose = evaluateBindPose(player, cfg);
            ModelPoseResult retargeted = EmoteRetargeter.retargetFullBody(
                    player, cfg, emoteRig, danceSeq, 0.45f, def
            );

            assertEquals(player.bones().size(), retargeted.worldBoneMatrices().length);
            assertEquals(player.bones().size(), retargeted.skinningMatrices().length);
            assertAllMatricesFiniteAndProper(retargeted.worldBoneMatrices());
            assertAllMatricesFiniteAndProper(retargeted.skinningMatrices());

            // Exact limb length preservation (<= 1e-4 drift) on every parent-child bone pair
            assertAllBoneLengthsPreserved(player, bindPose, retargeted, 1.0e-4f);

            // Unmapped child hair/tail accessory rigidly inherits parent with zero stretch
            int headIdx = ValveBipedMapper.mapSkeleton(player.bones()).indexOf(ValveBipedBone.HEAD);
            int hairIdx = findBoneIndex(player, "hair_ponytail_jiggle");
            assertTrue(hairIdx >= 0);
            float bindHairDist = boneDistance(bindPose.worldBoneMatrices(), headIdx, hairIdx);
            float animHairDist = boneDistance(retargeted.worldBoneMatrices(), headIdx, hairIdx);
            assertEquals(bindHairDist, animHairDist, 1.0e-4f, "Unmapped hair bone must keep rigid offset");

            // Confirm animation moved arms/legs away from bind pose
            MappedSkeleton rig = ValveBipedMapper.mapSkeleton(player.bones());
            int rHand = rig.indexOf(ValveBipedBone.R_HAND);
            Vector3f bindHand = bindPose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
            Vector3f animHand = retargeted.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
            assertTrue(bindHand.distance(animHand) > 0.05f,
                    "Retargeted hand should animate away from bind pose on " + player.modelId());
        }
    }

    @Test
    void floorGroundingAndSafetyClampPreventUndergroundClippingOnStandardAndShortLeggedRigs() {
        LoadedSourceModel standardPlayer = buildSyntheticHumanoid("test/standard_ground", 18.0f, 17.0f, 12.0f, 10.0f, false);
        LoadedSourceModel shortLeggedPlayer = buildSyntheticHumanoid("test/short_ground", 7.0f, 6.0f, 8.5f, 7.0f, true);
        LoadedSourceModel emoteRig = buildSyntheticHumanoid("test/actmod_ground", 18.0f, 17.0f, 12.0f, 10.0f, false);
        SourceSequence deepDropSeq = buildSyntheticDanceSequence(emoteRig, true);
        EmoteDefinition def = makeSequenceEmote("actmod:breakdance_test", "Breakdance Test", true, 0.0f, 0.0f, 0.0f);

        for (LoadedSourceModel player : List.of(standardPlayer, shortLeggedPlayer)) {
            ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
            MappedSkeleton rig = ValveBipedMapper.mapSkeleton(player.bones());

            for (float t : new float[]{0.0f, 0.35f, 0.70f, 1.05f, 1.40f}) {
                ModelPoseResult pose = EmoteRetargeter.retargetFullBody(player, cfg, emoteRig, deepDropSeq, t, def);
                assertAllMatricesFiniteAndProper(pose.worldBoneMatrices());
                assertAllMatricesFiniteAndProper(pose.skinningMatrices());

                float minFootY = minYOfSlots(rig, pose.worldBoneMatrices(),
                        ValveBipedBone.L_FOOT, ValveBipedBone.R_FOOT, ValveBipedBone.L_TOE, ValveBipedBone.R_TOE);
                float minAllMappedY = minYOfAllMapped(rig, pose.worldBoneMatrices());

                assertTrue(minFootY >= -0.01f,
                        "Feet must stay grounded (>= -0.01) on " + player.modelId() + " at t=" + t + ", got " + minFootY);
                assertTrue(minAllMappedY >= 0.02f - 1.0e-4f,
                        "Floor safety clamp (>= 0.02) must prevent sinking on " + player.modelId() + " at t=" + t + ", got " + minAllMappedY);
            }
        }
    }

    @Test
    void actModIntroLoopCycleAndOneShotTimingMath() {
        // 301 frames @ 30fps -> duration = 10.0s exactly
        SourceSequence seq10s = buildDurationOnlySequence(301, 30.0f, 0);
        assertEquals(10.0f, seq10s.durationSeconds(), 1.0e-5f);

        // ActMod intro + loop: plays [0..2.0s] intro, then loops [2.0s..10.0s] every 8.0s (cycle = 0.2)
        EmoteDefinition introLoopDef = makeSequenceEmote("actmod:hips_dont_lie", "Hips Don't Lie", true, 2.0f, 8.0f, 0.2f);
        assertEquals(0.0f, EmoteRetargeter.computeEmoteSampleTime(introLoopDef, seq10s, 0.0f), 1.0e-4f);
        assertEquals(1.25f, EmoteRetargeter.computeEmoteSampleTime(introLoopDef, seq10s, 1.25f), 1.0e-4f);
        assertEquals(2.0f, EmoteRetargeter.computeEmoteSampleTime(introLoopDef, seq10s, 2.0f), 1.0e-4f);
        assertEquals(6.5f, EmoteRetargeter.computeEmoteSampleTime(introLoopDef, seq10s, 6.5f), 1.0e-4f);
        assertEquals(2.0f, EmoteRetargeter.computeEmoteSampleTime(introLoopDef, seq10s, 10.0f), 1.0e-4f);
        assertEquals(4.5f, EmoteRetargeter.computeEmoteSampleTime(introLoopDef, seq10s, 12.5f), 1.0e-4f);
        assertEquals(2.0f, EmoteRetargeter.computeEmoteSampleTime(introLoopDef, seq10s, 18.0f), 1.0e-4f);
        assertFalse(EmoteRetargeter.isOneShotFinished(introLoopDef, seq10s, 999.0f));

        // ActMod full-play-then-reset variant: Time1 = 10.0s, Time2 = 9.5s, Cycle = 0.05 (loopStart = 0.5s)
        EmoteDefinition fullThenResetDef = makeSequenceEmote("actmod:big_guy", "Big Guy", true, 10.0f, 9.5f, 0.05f);
        assertEquals(7.0f, EmoteRetargeter.computeEmoteSampleTime(fullThenResetDef, seq10s, 7.0f), 1.0e-4f);
        assertEquals(0.5f, EmoteRetargeter.computeEmoteSampleTime(fullThenResetDef, seq10s, 10.0f), 1.0e-4f);
        assertEquals(3.5f, EmoteRetargeter.computeEmoteSampleTime(fullThenResetDef, seq10s, 13.0f), 1.0e-4f);
        assertEquals(0.5f, EmoteRetargeter.computeEmoteSampleTime(fullThenResetDef, seq10s, 19.5f), 1.0e-4f);

        // Standard looping modulo duration
        EmoteDefinition stdLoop = makeSequenceEmote("actmod:loop", "Loop", true, 0.0f, 0.0f, 0.0f);
        assertEquals(2.5f, EmoteRetargeter.computeEmoteSampleTime(stdLoop, seq10s, 22.5f), 1.0e-4f);
        assertFalse(EmoteRetargeter.isOneShotFinished(stdLoop, seq10s, 50.0f));

        // One-shot clamping & completion
        EmoteDefinition oneShot = makeSequenceEmote("actmod:oneshot", "OneShot", false, 0.0f, 0.0f, 0.0f);
        assertEquals(4.0f, EmoteRetargeter.computeEmoteSampleTime(oneShot, seq10s, 4.0f), 1.0e-4f);
        assertEquals(10.0f, EmoteRetargeter.computeEmoteSampleTime(oneShot, seq10s, 18.0f), 1.0e-4f);
        assertFalse(EmoteRetargeter.isOneShotFinished(oneShot, seq10s, 9.9f));
        assertTrue(EmoteRetargeter.isOneShotFinished(oneShot, seq10s, 10.0f));

        // Procedural one-shot fallback duration = 3.0s
        EmoteDefinition procOneShot = makeProceduralEmote("builtin:wave", "Wave", false);
        assertFalse(EmoteRetargeter.isOneShotFinished(procOneShot, null, 2.5f));
        assertTrue(EmoteRetargeter.isOneShotFinished(procOneShot, null, 3.0f));
        assertEquals(3.0f, EmoteRetargeter.computeEmoteSampleTime(procOneShot, null, 5.0f), 1.0e-4f);
    }

    @Test
    void builtinProceduralEmotesProduceValidDistinctGroundedPoses() {
        LoadedSourceModel player = buildSyntheticHumanoid("test/proc_player", 18.0f, 17.0f, 12.0f, 10.0f, false);
        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
        ModelPoseResult bindPose = evaluateBindPose(player, cfg);
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(player.bones());
        int rHandIdx = rig.indexOf(ValveBipedBone.R_HAND);

        String[] ids = {"builtin:wave", "builtin:dance", "builtin:sit", "builtin:cheer"};
        Vector3f[] handPositionsAtMid = new Vector3f[ids.length];

        for (int idx = 0; idx < ids.length; idx++) {
            EmoteDefinition def = makeProceduralEmote(ids[idx], ids[idx], true);
            ModelPoseResult poseA = EmoteRetargeter.retargetFullBody(player, cfg, null, null, 0.35f, def);
            ModelPoseResult poseB = EmoteRetargeter.retargetFullBody(player, cfg, null, null, 0.85f, def);

            assertAllMatricesFiniteAndProper(poseA.worldBoneMatrices());
            assertAllMatricesFiniteAndProper(poseA.skinningMatrices());
            assertAllBoneLengthsPreserved(player, bindPose, poseA, 1.0e-4f);

            float minFootY = minYOfSlots(rig, poseA.worldBoneMatrices(),
                    ValveBipedBone.L_FOOT, ValveBipedBone.R_FOOT, ValveBipedBone.L_TOE, ValveBipedBone.R_TOE);
            assertTrue(minFootY >= -0.01f, "Procedural emote " + ids[idx] + " must stay grounded");

            handPositionsAtMid[idx] = poseA.worldBoneMatrices()[rHandIdx].getTranslation(new Vector3f());
            // Verify pose is finite at second timestamp too
            assertAllMatricesFiniteAndProper(poseB.worldBoneMatrices());
        }

        // Verify distinct archetypes produce clearly different poses (wave vs sit, dance vs cheer)
        assertTrue(handPositionsAtMid[0].distance(handPositionsAtMid[2]) > 0.20f, "Wave and Sit should differ significantly");
        assertTrue(handPositionsAtMid[1].distance(handPositionsAtMid[3]) > 0.10f, "Dance and Cheer should differ significantly");
    }

    @Test
    void vanillaPlayerPoseIsFiniteAndValidForSequenceAndProceduralEmotes() {
        LoadedSourceModel emoteRig = buildSyntheticHumanoid("test/vanilla_emote_rig", 18.0f, 17.0f, 12.0f, 10.0f, false);
        SourceSequence danceSeq = buildSyntheticDanceSequence(emoteRig, false);
        EmoteDefinition seqDef = makeSequenceEmote("actmod:vanilla_dance", "Vanilla Dance", true, 0.0f, 0.0f, 0.0f);

        VanillaEmotePose seqPose0 = EmoteRetargeter.computeVanillaPlayerPose(emoteRig, danceSeq, 0.1f, seqDef);
        VanillaEmotePose seqPose1 = EmoteRetargeter.computeVanillaPlayerPose(emoteRig, danceSeq, 0.6f, seqDef);
        assertVanillaPoseValidAndFinite(seqPose0);
        assertVanillaPoseValidAndFinite(seqPose1);
        assertTrue(seqPose0.rightArmEulerRad().distance(seqPose1.rightArmEulerRad()) > 0.05f,
                "Vanilla right arm Euler should animate over sequence time");

        for (String id : List.of("builtin:wave", "builtin:dance", "builtin:sit", "builtin:cheer")) {
            EmoteDefinition procDef = makeProceduralEmote(id, id, true);
            VanillaEmotePose procPose = EmoteRetargeter.computeVanillaPlayerPose(null, null, 0.55f, procDef);
            assertVanillaPoseValidAndFinite(procPose);
        }
    }

    @Test
    void crossfadePosesInterpolatesContinuouslyWithProperRotations() {
        LoadedSourceModel player = buildSyntheticHumanoid("test/crossfade_player", 18.0f, 17.0f, 12.0f, 10.0f, false);
        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
        ModelPoseResult fromPose = EmoteRetargeter.retargetFullBody(
                player, cfg, null, null, 0.4f, makeProceduralEmote("builtin:sit", "Sit", true)
        );
        ModelPoseResult toPose = EmoteRetargeter.retargetFullBody(
                player, cfg, null, null, 0.4f, makeProceduralEmote("builtin:cheer", "Cheer", true)
        );

        ModelPoseResult atZero = EmoteRetargeter.crossfadePoses(fromPose, toPose, 0.0f, player);
        ModelPoseResult atQuarter = EmoteRetargeter.crossfadePoses(fromPose, toPose, 0.25f, player);
        ModelPoseResult atHalf = EmoteRetargeter.crossfadePoses(fromPose, toPose, 0.5f, player);
        ModelPoseResult atOne = EmoteRetargeter.crossfadePoses(fromPose, toPose, 1.0f, player);

        assertAllMatricesFiniteAndProper(atZero.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(atQuarter.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(atHalf.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(atOne.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(atHalf.skinningMatrices());

        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(player.bones());
        int rHand = rig.indexOf(ValveBipedBone.R_HAND);
        Vector3f pFrom = fromPose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f pTo = toPose.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f p0 = atZero.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f pMid = atHalf.worldBoneMatrices()[rHand].getTranslation(new Vector3f());
        Vector3f p1 = atOne.worldBoneMatrices()[rHand].getTranslation(new Vector3f());

        assertEquals(0.0f, pFrom.distance(p0), 1.0e-5f);
        assertEquals(0.0f, pTo.distance(p1), 1.0e-5f);
        // smoothstep(0.5) == 0.5 exactly -> midpoint translation equals average of endpoints
        Vector3f expectedMid = new Vector3f(pFrom).lerp(pTo, 0.5f);
        assertEquals(0.0f, expectedMid.distance(pMid), 1.0e-4f);
    }

    @Test
    void emotePreferencesStorePersistsFavoritesCameraModeAndVolume() {
        Path storePath = tempDir.resolve("gmodmodels_emotes.json");
        EmotePreferencesStore store = new EmotePreferencesStore(storePath);

        assertTrue(store.getFavorites().isEmpty());
        assertEquals(EmoteCameraMode.ORBIT_3P, store.getCameraMode());
        assertEquals(1.0f, store.getEmoteVolume(), 1.0e-6f);
        assertEquals("", store.getLastCategory());

        for (int i = 0; i < 10; i++) {
            store.toggleFavorite("emote_" + i);
        }
        // Capped at 8 wheel slots
        assertEquals(8, store.getFavorites().size());
        assertTrue(store.isFavorite("EMOTE_0"));
        assertFalse(store.isFavorite("emote_9"));

        // Toggle off and set specific slot
        store.toggleFavorite("emote_1");
        assertEquals(7, store.getFavorites().size());
        assertFalse(store.isFavorite("emote_1"));

        store.setFavoriteSlot(0, "builtin:dance");
        assertEquals("builtin:dance", store.getFavorites().get(0));
        assertEquals(7, store.getFavorites().size());

        // Camera mode toggle & volume clamping
        assertEquals(EmoteCameraMode.FIRST_PERSON, store.toggleCameraMode());
        store.setEmoteVolume(2.8f);
        assertEquals(1.5f, store.getEmoteVolume(), 1.0e-6f);
        store.setEmoteVolume(-0.4f);
        assertEquals(0.0f, store.getEmoteVolume(), 1.0e-6f);
        store.setEmoteVolume(0.75f);
        store.setLastCategory("  tiktok'Emotes Pack  ");
        assertEquals("tiktok'Emotes Pack", store.getLastCategory());
        store.save();

        // Reload from disk into fresh instance
        EmotePreferencesStore reloaded = new EmotePreferencesStore(storePath);
        assertEquals(store.getFavorites(), reloaded.getFavorites());
        assertEquals(EmoteCameraMode.FIRST_PERSON, reloaded.getCameraMode());
        assertEquals(0.75f, reloaded.getEmoteVolume(), 1.0e-6f);
        assertEquals("tiktok'Emotes Pack", reloaded.getLastCategory());

        reloaded.setLastCategory(null);
        assertEquals("", reloaded.getLastCategory());
        EmotePreferencesStore cleared = new EmotePreferencesStore(storePath);
        assertEquals("", cleared.getLastCategory());
    }

    @Test
    void emoteNetworkPayloadsRoundTripViaStreamCodecs() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);

        // 1. StartEmotePayload (including >128 char truncation & NaN safety)
        ModNetworking.StartEmotePayload startIn = new ModNetworking.StartEmotePayload("actmod:never_gonna", -137.5f);
        ModNetworking.StartEmotePayload.STREAM_CODEC.encode(buf, startIn);
        ModNetworking.StartEmotePayload startOut = ModNetworking.StartEmotePayload.STREAM_CODEC.decode(buf);
        assertEquals(startIn, startOut);
        assertEquals(0, buf.readableBytes());

        String longId = "x".repeat(200);
        ModNetworking.StartEmotePayload sanitizedStart = new ModNetworking.StartEmotePayload(longId, Float.NaN);
        assertEquals(128, sanitizedStart.emoteId().length());
        assertEquals(0.0f, sanitizedStart.facingYaw(), 1.0e-6f);

        // 2. StopEmotePayload
        ModNetworking.StopEmotePayload stopIn = new ModNetworking.StopEmotePayload();
        ModNetworking.StopEmotePayload.STREAM_CODEC.encode(buf, stopIn);
        ModNetworking.StopEmotePayload stopOut = ModNetworking.StopEmotePayload.STREAM_CODEC.decode(buf);
        assertEquals(stopIn, stopOut);
        assertEquals(0, buf.readableBytes());

        // 3. UpdateEmoteFacingPayload
        ModNetworking.UpdateEmoteFacingPayload facingIn = new ModNetworking.UpdateEmoteFacingPayload(42.25f);
        ModNetworking.UpdateEmoteFacingPayload.STREAM_CODEC.encode(buf, facingIn);
        ModNetworking.UpdateEmoteFacingPayload facingOut = ModNetworking.UpdateEmoteFacingPayload.STREAM_CODEC.decode(buf);
        assertEquals(facingIn, facingOut);
        assertEquals(0, buf.readableBytes());

        // 4. EmoteStateSyncPayload
        ModNetworking.EmoteStateSyncPayload syncIn = new ModNetworking.EmoteStateSyncPayload(
                77, "hdl_HipsDontLie", 180.0f, 6.42f, true
        );
        ModNetworking.EmoteStateSyncPayload.STREAM_CODEC.encode(buf, syncIn);
        ModNetworking.EmoteStateSyncPayload syncOut = ModNetworking.EmoteStateSyncPayload.STREAM_CODEC.decode(buf);
        assertEquals(syncIn, syncOut);
        assertEquals(0, buf.readableBytes());

        ModNetworking.EmoteStateSyncPayload syncStopIn = new ModNetworking.EmoteStateSyncPayload(
                77, "", 0.0f, -5.0f, false
        );
        assertEquals(0.0f, syncStopIn.elapsedSeconds(), 1.0e-6f);
        ModNetworking.EmoteStateSyncPayload.STREAM_CODEC.encode(buf, syncStopIn);
        ModNetworking.EmoteStateSyncPayload syncStopOut = ModNetworking.EmoteStateSyncPayload.STREAM_CODEC.decode(buf);
        assertEquals(syncStopIn, syncStopOut);
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void sourceNegYBindWithPosXEntitySpaceAnimFacesForwardWithoutSidewaysRotation() {
        // Real HL2/GMod m_anm/f_anm/ActMod skeletons have bind pose facing -Y_src (L at +X_src, R at -X_src)
        // while compiled animations rotate Pelvis +90 deg around +Z_src so the character faces +X_src (entity forward).
        LoadedSourceModel negYEmoteRig = buildNegYBindHumanoid("test/m_anm_like_rig");
        MappedSkeleton eRig = ValveBipedMapper.mapSkeleton(negYEmoteRig.bones());
        int ePelvis = eRig.indexOf(ValveBipedBone.PELVIS);
        SourceBone pelvisBone = negYEmoteRig.bones().get(ePelvis);

        // Animated pose: Pelvis rotated +90 deg around +Z_src so animated character faces Source +X (entity forward),
        // stepping slightly forward along +X_src (+4 units).
        Quaternionf animPelvisRot = new Quaternionf().rotateZ((float) (Math.PI / 2.0)).mul(pelvisBone.restQuat()).normalize();
        Vector3f animPelvisPos = new Vector3f(4.0f, 0.0f, pelvisBone.restPos().z);
        SourceBoneKeyframe kf = new SourceBoneKeyframe(
                Map.of(ePelvis, animPelvisPos),
                Map.of(ePelvis, animPelvisRot)
        );
        SourceSequence forwardSeq = new SourceSequence("forward_stand", 30.0f, SourceSequence.STUDIO_LOOPING, List.of(kf, kf));
        EmoteDefinition def = makeSequenceEmote("actmod:forward_stand", "Forward Stand", true, 0.0f, 0.0f, 0.0f);

        LoadedSourceModel standardPlayer = buildSyntheticHumanoid("test/player_std_dir", 18.0f, 17.0f, 12.0f, 10.0f, false);
        LoadedSourceModel shortPlayer = buildSyntheticHumanoid("test/player_short_dir", 8.5f, 7.5f, 9.0f, 7.5f, true);

        for (LoadedSourceModel player : List.of(standardPlayer, shortPlayer)) {
            ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
            ModelPoseResult pose = EmoteRetargeter.retargetFullBody(player, cfg, negYEmoteRig, forwardSeq, 0.0f, def);
            assertAllMatricesFiniteAndProper(pose.worldBoneMatrices());

            MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(player.bones());
            Vector3f left = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.L_UPPERARM)].getTranslation(new Vector3f());
            Vector3f right = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.R_UPPERARM)].getTranslation(new Vector3f());
            Vector3f lr = new Vector3f(left).sub(right);
            lr.y = 0.0f;
            lr.normalize();
            // Character Space: Left = +X_char, Forward = Left x Up = +Z_char
            Vector3f forward = new Vector3f(lr).cross(0.0f, 1.0f, 0.0f).normalize();
            assertTrue(forward.z > 0.98f,
                    "Retargeted player must face +Z_char (forward), got forward=" + forward + " on " + player.modelId());
            assertTrue(Math.abs(forward.x) < 0.10f,
                    "Retargeted player must not be rotated sideways, got forward=" + forward + " on " + player.modelId());

            Vector3f footPos = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.L_FOOT)].getTranslation(new Vector3f());
            Vector3f toePos = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.L_TOE)].getTranslation(new Vector3f());
            Vector3f footFwd = new Vector3f(toePos).sub(footPos);
            footFwd.y = 0.0f;
            footFwd.normalize();
            assertTrue(footFwd.z > 0.95f,
                    "Feet/toes must point +Z_char (forward), got " + footFwd + " on " + player.modelId());
        }

        // Vanilla Steve/Alex pose must also have ~0 spurious pelvis yaw and forward (+Z) root translation
        VanillaEmotePose vanillaPose = EmoteRetargeter.computeVanillaPlayerPose(negYEmoteRig, forwardSeq, 0.0f, def);
        assertVanillaPoseValidAndFinite(vanillaPose);
        assertEquals(0.0f, vanillaPose.pelvisEulerRad().y, 0.05f,
                "Vanilla pelvis yaw must be ~0 rad (no 90 deg sideways rotation)");
        assertTrue(vanillaPose.rootOffsetBlocks().z > 0.02f,
                "Forward +X_src pelvis displacement must map to +Z_char forward, got " + vanillaPose.rootOffsetBlocks());

        // Delta / unkeyed-pelvis sequence must keep bind-space orientation (no spurious -90 deg twist)
        SourceSequence unkeyedSeq = new SourceSequence("unkeyed_ref", 30.0f, 0,
                List.of(new SourceBoneKeyframe(Map.of(), Map.of())));
        VanillaEmotePose unkeyedVanilla = EmoteRetargeter.computeVanillaPlayerPose(negYEmoteRig, unkeyedSeq, 0.0f, def);
        assertVanillaPoseValidAndFinite(unkeyedVanilla);
        assertEquals(0.0f, unkeyedVanilla.pelvisEulerRad().y, 0.05f,
                "Unkeyed-pelvis sequence must remain facing forward");
    }

    @Test
    void realActModAndExtraEmotesFaceForwardAfterRetargeting() throws Exception {
        Path motorGma = resolveOptionalAsset("gmodmodels.test.motorEmotesGma", "GMODMODELS_TEST_MOTOR_EMOTES_GMA");
        Path extraGma = resolveOptionalAsset("gmodmodels.test.emotesExtraGma", "GMODMODELS_TEST_EMOTES_EXTRA_GMA");
        Assumptions.assumeTrue(motorGma != null && extraGma != null, "Real emote GMAs not present locally");

        SourceVfs vfs = new SourceVfs(tempDir, false);
        vfs.mountGma(motorGma);
        vfs.mountGma(extraGma);
        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfs);

        LoadedSourceModel player = buildSyntheticHumanoid("test/real_emote_player", 18.0f, 17.0f, 12.0f, 10.0f, false);
        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
        MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(player.bones());
        int lUpper = pRig.indexOf(ValveBipedBone.L_UPPERARM);
        int rUpper = pRig.indexOf(ValveBipedBone.R_UPPERARM);

        List<String> emotesToCheck = List.of(
                "fortnite_griddle",
                "fortnite_congaline",
                "hdl_redcarpet",
                "hdl_hipsdontlie"
        );
        for (String id : emotesToCheck) {
            EmoteDefinition def = catalog.findById(id);
            assertNotNull(def, "Expected emote " + id);
            EmoteCatalog.DecodedEmoteClip clip = catalog.loadClip(id, def.hasWalkVariant());
            assertNotNull(clip, "Expected decoded clip for " + id);

            // Average character forward vector across 5 sample points in the clip
            Vector3f avgFwd = new Vector3f();
            float dur = Math.max(0.5f, clip.sequence().durationSeconds());
            for (int k = 0; k < 5; k++) {
                float t = dur * (k / 5.0f);
                ModelPoseResult pose = EmoteRetargeter.retargetFullBody(
                        player, cfg, clip.emoteRig(), clip.sequence(), t, def);
                assertAllMatricesFiniteAndProper(pose.worldBoneMatrices());
                Vector3f lr = pose.worldBoneMatrices()[lUpper].getTranslation(new Vector3f())
                        .sub(pose.worldBoneMatrices()[rUpper].getTranslation(new Vector3f()));
                lr.y = 0.0f;
                if (lr.lengthSquared() > 1.0e-5f) {
                    lr.normalize();
                    avgFwd.add(new Vector3f(lr).cross(0.0f, 1.0f, 0.0f).normalize());
                }
            }
            avgFwd.normalize();
            assertTrue(avgFwd.z > 0.70f,
                    "Real emote " + id + " must face predominantly +Z_char (forward), got avgFwd=" + avgFwd);
        }
    }

    @Test
    void zeroedBindPoseValveBipedEmoteRigRetargetsUprightGroundedAndBounded() {
        LoadedSourceModel standardPlayer = buildSyntheticHumanoid("test/zero_player_std", 18.0f, 17.0f, 12.0f, 10.0f, false);
        LoadedSourceModel shortLeggedPlayer = buildSyntheticHumanoid("test/zero_player_short", 8.5f, 7.5f, 9.0f, 7.5f, true);
        LoadedSourceModel negYRig = buildNegYBindHumanoid("test/non_zero_negy");

        // Build a 23-bone ValveBiped emote rig with completely zeroed/identity mstudiobone_t headers (like wOS UAP MDLs)
        LoadedSourceModel zeroRig = buildZeroedBindValveBipedRig("test/zero_wos_uap_rig");
        assertTrue(CanonicalValveBipedBind.isDegenerateZeroBindPose(zeroRig.bones()));
        assertFalse(CanonicalValveBipedBind.isDegenerateZeroBindPose(standardPlayer.bones()));
        assertFalse(CanonicalValveBipedBind.isDegenerateZeroBindPose(negYRig.bones()));

        // Verify repaired inverse binds satisfy worldBind * poseToBone == I
        List<SourceBone> repairedBones = CanonicalValveBipedBind.repairBonesIfDegenerate(zeroRig.bones());
        assertFalse(CanonicalValveBipedBind.isDegenerateZeroBindPose(repairedBones));
        Matrix4f[] repairedWorld = new Matrix4f[repairedBones.size()];
        for (int i = 0; i < repairedBones.size(); i++) {
            SourceBone b = repairedBones.get(i);
            Matrix4f local = new Matrix4f().translationRotate(b.restPos(), b.restQuat());
            repairedWorld[i] = b.parentIndex() >= 0 ? new Matrix4f(repairedWorld[b.parentIndex()]).mul(local) : local;
            Matrix4f prod = new Matrix4f(repairedWorld[i]).mul(b.poseToBone());
            assertTrue(prod.equals(new Matrix4f(), 1.0e-4f),
                    "Repaired poseToBone must be exact inverse bind for " + b.name());
        }

        // Build keyframes using canonical HL2 bone-local rest transforms, with Pelvis rotated +90 deg Z into entity +X forward
        Map<Integer, Vector3f> posMap = new HashMap<>();
        Map<Integer, Quaternionf> rotMap = new HashMap<>();
        for (SourceBone rb : repairedBones) {
            posMap.put(rb.index(), new Vector3f(rb.restPos()));
            rotMap.put(rb.index(), new Quaternionf(rb.restQuat()));
        }
        SourceBone pelvisCanon = repairedBones.get(0);
        posMap.put(0, new Vector3f(2.0f, pelvisCanon.restPos().y, pelvisCanon.restPos().z));
        rotMap.put(0, new Quaternionf().rotateZ(1.5707964f).mul(pelvisCanon.restQuat()).normalize());

        SourceSequence seq = new SourceSequence(
                "wos_zero_bind_stand",
                30.0f,
                SourceSequence.STUDIO_LOOPING,
                List.of(new SourceBoneKeyframe(posMap, rotMap), new SourceBoneKeyframe(posMap, rotMap))
        );
        EmoteDefinition def = makeSequenceEmote("wos:zero_bind_test", "Zero Bind Test", true, 0.0f, 0.0f, 0.0f);

        for (LoadedSourceModel player : List.of(standardPlayer, shortLeggedPlayer)) {
            ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
            ModelPoseResult bindPose = evaluateBindPose(player, cfg);
            ModelPoseResult pose = EmoteRetargeter.retargetFullBody(player, cfg, zeroRig, seq, 0.25f, def);

            assertAllMatricesFiniteAndProper(pose.worldBoneMatrices());
            assertAllMatricesFiniteAndProper(pose.skinningMatrices());
            assertAllBoneLengthsPreserved(player, bindPose, pose, 1.0e-4f);

            MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(player.bones());
            Vector3f pelv = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.PELVIS)].getTranslation(new Vector3f());
            Vector3f head = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.HEAD)].getTranslation(new Vector3f());
            Vector3f torsoDir = new Vector3f(head).sub(pelv).normalize();
            assertTrue(torsoDir.y > 0.85f, "Zero-bind emote must stand upright, got torsoDir=" + torsoDir);

            double pelvXZ = Math.hypot(pelv.x, pelv.z);
            assertTrue(pelvXZ < 0.35, "Zero-bind pelvis horizontal travel must be proportional, got " + pelvXZ);

            Vector3f left = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.L_UPPERARM)].getTranslation(new Vector3f());
            Vector3f right = pose.worldBoneMatrices()[pRig.indexOf(ValveBipedBone.R_UPPERARM)].getTranslation(new Vector3f());
            Vector3f lr = new Vector3f(left).sub(right);
            lr.y = 0.0f;
            lr.normalize();
            Vector3f fwd = new Vector3f(lr).cross(0.0f, 1.0f, 0.0f).normalize();
            assertTrue(fwd.z > 0.90f, "Zero-bind emote must face +Z_char, got fwd=" + fwd);

            float minFootY = minYOfSlots(pRig, pose.worldBoneMatrices(),
                    ValveBipedBone.L_FOOT, ValveBipedBone.R_FOOT, ValveBipedBone.L_TOE, ValveBipedBone.R_TOE);
            float minAllY = minYOfAllMapped(pRig, pose.worldBoneMatrices());
            assertTrue(minFootY >= -0.01f, "Feet must stay grounded, got " + minFootY);
            assertTrue(minAllY >= 0.02f - 1.0e-4f, "Safety floor clamp must hold, got " + minAllY);
        }

        VanillaEmotePose vp = EmoteRetargeter.computeVanillaPlayerPose(zeroRig, seq, 0.25f, def);
        assertVanillaPoseValidAndFinite(vp);
        assertTrue(Math.abs(vp.pelvisEulerRad().x) < 0.35f, "Vanilla pelvis must be upright, got pitch=" + vp.pelvisEulerRad().x);
        assertTrue(Math.abs(vp.pelvisEulerRad().y) < 0.25f, "Vanilla pelvis must face forward, got yaw=" + vp.pelvisEulerRad().y);
        assertTrue(Math.hypot(vp.rootOffsetBlocks().x, vp.rootOffsetBlocks().z) < 0.35f,
                "Vanilla rootXZ must stay proportional, got " + vp.rootOffsetBlocks());
        assertTrue(vp.rootOffsetBlocks().y >= -0.35f, "Vanilla rootY must not sink, got " + vp.rootOffsetBlocks().y);
    }

    @Test
    void realUltimateAnimationPackWosAndActModRetargetUprightAndMatchParity() throws Exception {
        Path actModUap = resolveOptionalAsset("gmodmodels.test.actModUapGma", "GMODMODELS_TEST_ACTMOD_UAP_GMA");
        Path wosUap = resolveOptionalAsset("gmodmodels.test.wosUapGma", "GMODMODELS_TEST_WOS_UAP_GMA");
        Assumptions.assumeTrue(actModUap != null && wosUap != null, "Ultimate Animation Pack GMAs not present locally");

        SourceVfs vfs = new SourceVfs(tempDir.resolve("uap_retarget"), false);
        vfs.mountGma(actModUap);
        vfs.mountGma(wosUap);
        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfs);

        LoadedSourceModel standardPlayer = buildSyntheticHumanoid("test/uap_player_std", 18.0f, 17.0f, 12.0f, 10.0f, false);
        LoadedSourceModel shortPlayer = buildSyntheticHumanoid("test/uap_player_short", 8.5f, 7.5f, 9.0f, 7.5f, true);

        List<String> standingDances = List.of(
                "wos_uap_fortnite_crackdown",
                "wos_uap_fortnite_advanced_math",
                "wos_uap_tf2_all_aerobic",
                "wos_uap_tf2_demoman_conga",
                "arona_dance",
                "kakalupa_shuffle_1",
                "tf2_all_aerobic"
        );

        for (String id : standingDances) {
            EmoteDefinition def = catalog.findById(id);
            assertNotNull(def, "Expected emote " + id);
            EmoteCatalog.DecodedEmoteClip clip = catalog.loadClip(id, false);
            assertNotNull(clip, "Expected clip " + id);
            assertFalse(CanonicalValveBipedBind.isDegenerateZeroBindPose(clip.emoteRig().bones()),
                    "Loaded emoteRig for " + id + " must already have canonical bind pose repaired");

            float dur = Math.max(0.5f, clip.sequence().durationSeconds());
            for (LoadedSourceModel player : List.of(standardPlayer, shortPlayer)) {
                ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId(player.modelId());
                ModelPoseResult bindPose = evaluateBindPose(player, cfg);
                MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(player.bones());
                int pPelvis = pRig.indexOf(ValveBipedBone.PELVIS);
                int pHead = pRig.indexOf(ValveBipedBone.HEAD);

                float avgUpY = 0.0f;
                for (int k = 0; k < 5; k++) {
                    float t = dur * (k / 5.0f);
                    ModelPoseResult pose = EmoteRetargeter.retargetFullBody(
                            player, cfg, clip.emoteRig(), clip.sequence(), t, def);
                    assertAllMatricesFiniteAndProper(pose.worldBoneMatrices());
                    assertAllMatricesFiniteAndProper(pose.skinningMatrices());
                    assertAllBoneLengthsPreserved(player, bindPose, pose, 1.0e-4f);

                    Vector3f pelv = pose.worldBoneMatrices()[pPelvis].getTranslation(new Vector3f());
                    Vector3f head = pose.worldBoneMatrices()[pHead].getTranslation(new Vector3f());
                    Vector3f torsoDir = new Vector3f(head).sub(pelv).normalize();
                    avgUpY += torsoDir.y;

                    assertTrue(Math.hypot(pelv.x, pelv.z) < 0.85f,
                            "Bounded pelvis XZ on " + id + " / " + player.modelId() + " at t=" + t + ": " + pelv);
                    float minFootY = minYOfSlots(pRig, pose.worldBoneMatrices(),
                            ValveBipedBone.L_FOOT, ValveBipedBone.R_FOOT, ValveBipedBone.L_TOE, ValveBipedBone.R_TOE);
                    float minAllY = minYOfAllMapped(pRig, pose.worldBoneMatrices());
                    assertTrue(minFootY >= -0.01f, "Grounded feet failed on " + id + ": " + minFootY);
                    assertTrue(minAllY >= 0.02f - 1.0e-4f, "Safety clamp failed on " + id + ": " + minAllY);
                }
                avgUpY /= 5.0f;
                assertTrue(avgUpY > 0.70f, "Standing dance " + id + " must average upright on "
                        + player.modelId() + ", got avgUpY=" + avgUpY);
            }
        }

        // Exact parity between native ActMod tf2_all_aerobic and repaired wos_uap_tf2_all_aerobic
        EmoteCatalog.DecodedEmoteClip actAerobic = catalog.loadClip("tf2_all_aerobic", false);
        EmoteCatalog.DecodedEmoteClip wosAerobic = catalog.loadClip("wos_uap_tf2_all_aerobic", false);
        assertNotNull(actAerobic);
        assertNotNull(wosAerobic);
        ModelAppearanceConfig stdCfg = ModelAppearanceConfig.DEFAULT.withModelId(standardPlayer.modelId());
        MappedSkeleton stdRig = ValveBipedMapper.mapSkeleton(standardPlayer.bones());
        float parityDur = Math.min(actAerobic.sequence().durationSeconds(), wosAerobic.sequence().durationSeconds());

        for (int k = 0; k < 5; k++) {
            float t = parityDur * (k / 5.0f);
            VanillaEmotePose vpAct = EmoteRetargeter.computeVanillaPlayerPose(
                    actAerobic.emoteRig(), actAerobic.sequence(), t, actAerobic.definition());
            VanillaEmotePose vpWos = EmoteRetargeter.computeVanillaPlayerPose(
                    wosAerobic.emoteRig(), wosAerobic.sequence(), t, wosAerobic.definition());
            assertVanillaPoseValidAndFinite(vpAct);
            assertVanillaPoseValidAndFinite(vpWos);
            assertTrue(vpAct.rootOffsetBlocks().distance(vpWos.rootOffsetBlocks()) < 0.01f);
            assertTrue(vpAct.pelvisEulerRad().distance(vpWos.pelvisEulerRad()) < 0.01f);
            assertTrue(vpAct.rightArmEulerRad().distance(vpWos.rightArmEulerRad()) < 0.01f);
            assertTrue(vpAct.rightLegEulerRad().distance(vpWos.rightLegEulerRad()) < 0.01f);

            ModelPoseResult fbAct = EmoteRetargeter.retargetFullBody(
                    standardPlayer, stdCfg, actAerobic.emoteRig(), actAerobic.sequence(), t, actAerobic.definition());
            ModelPoseResult fbWos = EmoteRetargeter.retargetFullBody(
                    standardPlayer, stdCfg, wosAerobic.emoteRig(), wosAerobic.sequence(), t, wosAerobic.definition());
            for (ValveBipedBone slot : List.of(ValveBipedBone.PELVIS, ValveBipedBone.HEAD, ValveBipedBone.R_HAND, ValveBipedBone.L_FOOT)) {
                int idx = stdRig.indexOf(slot);
                Vector3f pA = fbAct.worldBoneMatrices()[idx].getTranslation(new Vector3f());
                Vector3f pW = fbWos.worldBoneMatrices()[idx].getTranslation(new Vector3f());
                assertTrue(pA.distance(pW) < 0.02f, "Parity mismatch for " + slot + " at t=" + t + ": " + pA.distance(pW));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Synthetic Model, Sequence & Assertion Helpers
    // -------------------------------------------------------------------------

    private static EmoteDefinition makeSequenceEmote(
            String id, String name, boolean looping,
            float introTimeSec, float loopResetTimeSec, float loopStartCycle
    ) {
        return new EmoteDefinition(
                id, name, "Dance", "models/player/test.mdl", "dance_seq",
                looping, introTimeSec, loopResetTimeSec, loopStartCycle,
                false, 0.0f, "", "", "", "", 0.0f, "", false
        );
    }

    private static EmoteDefinition makeProceduralEmote(String id, String name, boolean looping) {
        return new EmoteDefinition(
                id, name, "Built-in", "", "",
                looping, 0.0f, 0.0f, 0.0f,
                false, 0.0f, "", "", "", "", 0.0f, "", true
        );
    }

    private static LoadedSourceModel buildSyntheticHumanoid(
            String modelId,
            float thighLen,
            float calfLen,
            float upperArmLen,
            float forearmLen,
            boolean aPoseArms
    ) {
        // Source Z-up rig facing +X_src (Left = +Y_src, Up = +Z_src)
        float footZ = 3.0f;
        float pelvisZ = footZ + calfLen + thighLen;
        List<SourceBone> raw = new ArrayList<>();

        int pelvis = addBone(raw, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0.0f, 0.0f, pelvisZ), new Quaternionf());
        int spine = addBone(raw, "ValveBiped.Bip01_Spine", pelvis, new Vector3f(0.0f, 0.0f, 5.0f), new Quaternionf());
        int spine1 = addBone(raw, "ValveBiped.Bip01_Spine1", spine, new Vector3f(0.0f, 0.0f, 5.0f), new Quaternionf());
        int spine2 = addBone(raw, "ValveBiped.Bip01_Spine2", spine1, new Vector3f(0.0f, 0.0f, 5.0f), new Quaternionf());
        int spine4 = addBone(raw, "ValveBiped.Bip01_Spine4", spine2, new Vector3f(0.0f, 0.0f, 5.0f), new Quaternionf());
        int neck = addBone(raw, "ValveBiped.Bip01_Neck1", spine4, new Vector3f(0.0f, 0.0f, 4.0f), new Quaternionf());
        int head = addBone(raw, "ValveBiped.Bip01_Head1", neck, new Vector3f(0.0f, 0.0f, 4.0f), new Quaternionf());
        addBone(raw, "hair_ponytail_jiggle", head, new Vector3f(-4.5f, 0.0f, -3.0f), new Quaternionf());

        float armDropZ = aPoseArms ? -upperArmLen * 0.55f : 0.0f;
        float armOutY = aPoseArms ? upperArmLen * 0.83f : upperArmLen;
        float foreDropZ = aPoseArms ? -forearmLen * 0.55f : 0.0f;
        float foreOutY = aPoseArms ? forearmLen * 0.83f : forearmLen;

        // Left arm (+Y_src)
        int lClav = addBone(raw, "ValveBiped.Bip01_L_Clavicle", spine4, new Vector3f(0.0f, 3.0f, 2.0f), new Quaternionf());
        int lUpper = addBone(raw, "ValveBiped.Bip01_L_UpperArm", lClav, new Vector3f(0.0f, 4.0f, 0.0f), new Quaternionf());
        int lFore = addBone(raw, "ValveBiped.Bip01_L_Forearm", lUpper, new Vector3f(0.0f, armOutY, armDropZ), new Quaternionf());
        int lHand = addBone(raw, "ValveBiped.Bip01_L_Hand", lFore, new Vector3f(0.0f, foreOutY, foreDropZ), new Quaternionf());
        int lF1 = addBone(raw, "ValveBiped.Bip01_L_Finger1", lHand, new Vector3f(0.5f, 3.0f, 0.0f), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_L_Finger11", lF1, new Vector3f(0.0f, 1.5f, 0.0f), new Quaternionf());

        // Right arm (-Y_src)
        int rClav = addBone(raw, "ValveBiped.Bip01_R_Clavicle", spine4, new Vector3f(0.0f, -3.0f, 2.0f), new Quaternionf());
        int rUpper = addBone(raw, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(0.0f, -4.0f, 0.0f), new Quaternionf());
        int rFore = addBone(raw, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(0.0f, -armOutY, armDropZ), new Quaternionf());
        int rHand = addBone(raw, "ValveBiped.Bip01_R_Hand", rFore, new Vector3f(0.0f, -foreOutY, foreDropZ), new Quaternionf());
        int rF1 = addBone(raw, "ValveBiped.Bip01_R_Finger1", rHand, new Vector3f(0.5f, -3.0f, 0.0f), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_R_Finger11", rF1, new Vector3f(0.0f, -1.5f, 0.0f), new Quaternionf());

        // Left leg (+Y_src)
        int lThigh = addBone(raw, "ValveBiped.Bip01_L_Thigh", pelvis, new Vector3f(0.0f, 4.0f, 0.0f), new Quaternionf());
        int lCalf = addBone(raw, "ValveBiped.Bip01_L_Calf", lThigh, new Vector3f(0.0f, 0.0f, -thighLen), new Quaternionf());
        int lFoot = addBone(raw, "ValveBiped.Bip01_L_Foot", lCalf, new Vector3f(0.0f, 0.0f, -calfLen), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_L_Toe0", lFoot, new Vector3f(5.0f, 0.0f, -footZ), new Quaternionf());

        // Right leg (-Y_src)
        int rThigh = addBone(raw, "ValveBiped.Bip01_R_Thigh", pelvis, new Vector3f(0.0f, -4.0f, 0.0f), new Quaternionf());
        int rCalf = addBone(raw, "ValveBiped.Bip01_R_Calf", rThigh, new Vector3f(0.0f, 0.0f, -thighLen), new Quaternionf());
        int rFoot = addBone(raw, "ValveBiped.Bip01_R_Foot", rCalf, new Vector3f(0.0f, 0.0f, -calfLen), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_R_Toe0", rFoot, new Vector3f(5.0f, 0.0f, -footZ), new Quaternionf());

        List<SourceBone> withInvBind = computeInverseBinds(raw);
        return new LoadedSourceModel(
                modelId, modelId, withInvBind, List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(),
                0.0254f, -90.0f,
                new Vector3f(0.0f, 1.62f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );
    }

    private static LoadedSourceModel buildZeroedBindValveBipedRig(String modelId) {
        List<SourceBone> raw = new ArrayList<>();
        Vector3f zero = new Vector3f();
        Quaternionf idQ = new Quaternionf();
        int pelvis = addBone(raw, "ValveBiped.Bip01_Pelvis", -1, zero, idQ);
        int spine = addBone(raw, "ValveBiped.Bip01_Spine", pelvis, zero, idQ);
        int spine1 = addBone(raw, "ValveBiped.Bip01_Spine1", spine, zero, idQ);
        int spine2 = addBone(raw, "ValveBiped.Bip01_Spine2", spine1, zero, idQ);
        int spine4 = addBone(raw, "ValveBiped.Bip01_Spine4", spine2, zero, idQ);
        int neck = addBone(raw, "ValveBiped.Bip01_Neck1", spine4, zero, idQ);
        addBone(raw, "ValveBiped.Bip01_Head1", neck, zero, idQ);

        int rClav = addBone(raw, "ValveBiped.Bip01_R_Clavicle", spine4, zero, idQ);
        int rUpper = addBone(raw, "ValveBiped.Bip01_R_UpperArm", rClav, zero, idQ);
        int rFore = addBone(raw, "ValveBiped.Bip01_R_Forearm", rUpper, zero, idQ);
        addBone(raw, "ValveBiped.Bip01_R_Hand", rFore, zero, idQ);

        int lClav = addBone(raw, "ValveBiped.Bip01_L_Clavicle", spine4, zero, idQ);
        int lUpper = addBone(raw, "ValveBiped.Bip01_L_UpperArm", lClav, zero, idQ);
        int lFore = addBone(raw, "ValveBiped.Bip01_L_Forearm", lUpper, zero, idQ);
        addBone(raw, "ValveBiped.Bip01_L_Hand", lFore, zero, idQ);

        int rThigh = addBone(raw, "ValveBiped.Bip01_R_Thigh", pelvis, zero, idQ);
        int rCalf = addBone(raw, "ValveBiped.Bip01_R_Calf", rThigh, zero, idQ);
        int rFoot = addBone(raw, "ValveBiped.Bip01_R_Foot", rCalf, zero, idQ);
        addBone(raw, "ValveBiped.Bip01_R_Toe0", rFoot, zero, idQ);

        int lThigh = addBone(raw, "ValveBiped.Bip01_L_Thigh", pelvis, zero, idQ);
        int lCalf = addBone(raw, "ValveBiped.Bip01_L_Calf", lThigh, zero, idQ);
        int lFoot = addBone(raw, "ValveBiped.Bip01_L_Foot", lCalf, zero, idQ);
        addBone(raw, "ValveBiped.Bip01_L_Toe0", lFoot, zero, idQ);

        return new LoadedSourceModel(
                modelId, modelId, raw, List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(),
                0.025f, -90.0f,
                new Vector3f(0.0f, 1.62f, 0.0f),
                new Vector3f(-0.35f, 0.0f, -0.35f),
                new Vector3f(0.35f, 1.80f, 0.35f)
        );
    }

    private static LoadedSourceModel buildNegYBindHumanoid(String modelId) {
        // Mirrors real HL2/GMod m_anm/f_anm skeletons: bind pose faces -Y_src (Left = +X_src, Up = +Z_src),
        // with Pelvis restQuat = Rx(+90 deg) so pelvis local axes are (+X=Left, +Y=Up, +Z=Back).
        Quaternionf rx90 = new Quaternionf().rotateX((float) (Math.PI / 2.0)).normalize();
        List<SourceBone> raw = new ArrayList<>();
        int pelvis = addBone(raw, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0.0f, 0.0f, 38.0f), rx90);
        int spine = addBone(raw, "ValveBiped.Bip01_Spine", pelvis, new Vector3f(0.0f, 5.0f, 0.0f), new Quaternionf());
        int spine2 = addBone(raw, "ValveBiped.Bip01_Spine2", spine, new Vector3f(0.0f, 10.0f, 0.0f), new Quaternionf());
        int spine4 = addBone(raw, "ValveBiped.Bip01_Spine4", spine2, new Vector3f(0.0f, 5.0f, 0.0f), new Quaternionf());
        int neck = addBone(raw, "ValveBiped.Bip01_Neck1", spine4, new Vector3f(0.0f, 4.0f, 0.0f), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_Head1", neck, new Vector3f(0.0f, 4.0f, 0.0f), new Quaternionf());

        // Left arm (+X in pelvis local = +X_src)
        int lUpper = addBone(raw, "ValveBiped.Bip01_L_UpperArm", spine4, new Vector3f(7.0f, 2.0f, 0.0f), new Quaternionf());
        int lFore = addBone(raw, "ValveBiped.Bip01_L_Forearm", lUpper, new Vector3f(12.0f, 0.0f, 0.0f), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_L_Hand", lFore, new Vector3f(10.0f, 0.0f, 0.0f), new Quaternionf());

        // Right arm (-X in pelvis local = -X_src)
        int rUpper = addBone(raw, "ValveBiped.Bip01_R_UpperArm", spine4, new Vector3f(-7.0f, 2.0f, 0.0f), new Quaternionf());
        int rFore = addBone(raw, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(-12.0f, 0.0f, 0.0f), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_R_Hand", rFore, new Vector3f(-10.0f, 0.0f, 0.0f), new Quaternionf());

        // Legs (-Y in pelvis local = -Z_src; +Z in pelvis local = -Y_src forward under Rx(+90 deg))
        int lThigh = addBone(raw, "ValveBiped.Bip01_L_Thigh", pelvis, new Vector3f(4.0f, 0.0f, 0.0f), new Quaternionf());
        int lCalf = addBone(raw, "ValveBiped.Bip01_L_Calf", lThigh, new Vector3f(0.0f, -18.0f, 0.0f), new Quaternionf());
        int lFoot = addBone(raw, "ValveBiped.Bip01_L_Foot", lCalf, new Vector3f(0.0f, -17.0f, 0.0f), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_L_Toe0", lFoot, new Vector3f(0.0f, -3.0f, 5.0f), new Quaternionf());

        int rThigh = addBone(raw, "ValveBiped.Bip01_R_Thigh", pelvis, new Vector3f(-4.0f, 0.0f, 0.0f), new Quaternionf());
        int rCalf = addBone(raw, "ValveBiped.Bip01_R_Calf", rThigh, new Vector3f(0.0f, -18.0f, 0.0f), new Quaternionf());
        int rFoot = addBone(raw, "ValveBiped.Bip01_R_Foot", rCalf, new Vector3f(0.0f, -17.0f, 0.0f), new Quaternionf());
        addBone(raw, "ValveBiped.Bip01_R_Toe0", rFoot, new Vector3f(0.0f, -3.0f, 5.0f), new Quaternionf());

        List<SourceBone> withInvBind = computeInverseBinds(raw);
        return new LoadedSourceModel(
                modelId, modelId, withInvBind, List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(),
                0.0254f, 0.0f,
                new Vector3f(0.0f, 1.62f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );
    }

    private static SourceSequence buildSyntheticDanceSequence(LoadedSourceModel rig, boolean deepDrop) {
        MappedSkeleton map = ValveBipedMapper.mapSkeleton(rig.bones());
        List<SourceBoneKeyframe> frames = new ArrayList<>();
        int frameCount = 46; // 1.5s @ 30fps

        int pelvis = map.indexOf(ValveBipedBone.PELVIS);
        int spine2 = map.indexOf(ValveBipedBone.SPINE2);
        int head = map.indexOf(ValveBipedBone.HEAD);
        int rUpper = map.indexOf(ValveBipedBone.R_UPPERARM);
        int rFore = map.indexOf(ValveBipedBone.R_FOREARM);
        int lUpper = map.indexOf(ValveBipedBone.L_UPPERARM);
        int lFore = map.indexOf(ValveBipedBone.L_FOREARM);
        int rThigh = map.indexOf(ValveBipedBone.R_THIGH);
        int rCalf = map.indexOf(ValveBipedBone.R_CALF);
        int lThigh = map.indexOf(ValveBipedBone.L_THIGH);
        int lCalf = map.indexOf(ValveBipedBone.L_CALF);

        Vector3f pelvisRest = rig.bones().get(pelvis).restPos();

        for (int f = 0; f < frameCount; f++) {
            float u = (float) f / (frameCount - 1);
            float ang = (float) (u * Math.PI * 2.0);
            Map<Integer, Vector3f> pos = new HashMap<>();
            Map<Integer, Quaternionf> rot = new HashMap<>();

            float dz = deepDrop ? (-24.0f * (float) Math.abs(Math.sin(ang))) : (-5.0f * (float) Math.sin(ang) + 6.0f * Math.max(0.0f, (float) Math.cos(ang)));
            pos.put(pelvis, new Vector3f(pelvisRest.x, pelvisRest.y + (float) Math.sin(ang) * 4.0f, pelvisRest.z + dz));

            rot.put(pelvis, new Quaternionf().rotateZ(0.35f * (float) Math.sin(ang)).rotateY(deepDrop ? 0.85f * (float) Math.sin(ang) : 0.15f));
            rot.put(spine2, new Quaternionf().rotateY(0.25f * (float) Math.cos(ang)));
            rot.put(head, new Quaternionf().rotateZ(-0.20f * (float) Math.sin(ang)));

            rot.put(rUpper, new Quaternionf().rotateX(0.95f * (float) Math.sin(ang) + 0.55f).rotateZ(0.45f));
            rot.put(rFore, new Quaternionf().rotateZ(0.85f * (float) Math.cos(ang)));
            rot.put(lUpper, new Quaternionf().rotateX(-0.95f * (float) Math.sin(ang) - 0.55f).rotateZ(-0.45f));
            rot.put(lFore, new Quaternionf().rotateZ(-0.75f * (float) Math.cos(ang)));

            rot.put(rThigh, new Quaternionf().rotateY(-0.65f * (float) Math.abs(Math.sin(ang))));
            rot.put(rCalf, new Quaternionf().rotateY(0.95f * (float) Math.abs(Math.sin(ang))));
            rot.put(lThigh, new Quaternionf().rotateY(-0.55f * (float) Math.abs(Math.cos(ang))));
            rot.put(lCalf, new Quaternionf().rotateY(0.85f * (float) Math.abs(Math.cos(ang))));

            frames.add(new SourceBoneKeyframe(pos, rot));
        }
        return new SourceSequence("dance_seq", 30.0f, SourceSequence.STUDIO_LOOPING, frames);
    }

    private static SourceSequence buildDurationOnlySequence(int frameCount, float fps, int flags) {
        List<SourceBoneKeyframe> frames = new ArrayList<>(frameCount);
        for (int i = 0; i < frameCount; i++) {
            frames.add(new SourceBoneKeyframe(Map.of(), Map.of()));
        }
        return new SourceSequence("timing_seq", fps, flags, frames);
    }

    private static int addBone(List<SourceBone> list, String name, int parent, Vector3f restPos, Quaternionf restQuat) {
        int idx = list.size();
        list.add(new SourceBone(idx, name, parent, restPos, restQuat, new Matrix4f(), 0, null));
        return idx;
    }

    private static List<SourceBone> computeInverseBinds(List<SourceBone> raw) {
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

    private static ModelPoseResult evaluateBindPose(LoadedSourceModel model, ModelAppearanceConfig cfg) {
        EntityAnimInput input = new EntityAnimInput(
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0.0f, cfg
        );
        SkeletonSolver.SolvedSkeleton solved = SkeletonSolver.solve(model, input, null, null);
        return new ModelPoseResult(solved.skinningMatrices(), solved.worldBoneMatrices(), Map.of());
    }

    private static void assertAllBoneLengthsPreserved(
            LoadedSourceModel model,
            ModelPoseResult bindPose,
            ModelPoseResult animPose,
            float tolerance
    ) {
        List<SourceBone> bones = model.bones();
        for (int i = 0; i < bones.size(); i++) {
            int parent = bones.get(i).parentIndex();
            if (parent < 0 || parent >= bones.size()) {
                continue;
            }
            float bindDist = boneDistance(bindPose.worldBoneMatrices(), parent, i);
            float animDist = boneDistance(animPose.worldBoneMatrices(), parent, i);
            assertEquals(bindDist, animDist, tolerance,
                    "Bone length drift exceeded tolerance for " + bones.get(i).name() + " on " + model.modelId());
        }
    }

    private static float boneDistance(Matrix4f[] matrices, int a, int b) {
        Vector3f pa = matrices[a].getTranslation(new Vector3f());
        Vector3f pb = matrices[b].getTranslation(new Vector3f());
        return pa.distance(pb);
    }

    private static int findBoneIndex(LoadedSourceModel model, String name) {
        for (SourceBone b : model.bones()) {
            if (b.name().equalsIgnoreCase(name)) {
                return b.index();
            }
        }
        return -1;
    }

    private static float minYOfSlots(MappedSkeleton rig, Matrix4f[] matrices, ValveBipedBone... slots) {
        float minY = Float.POSITIVE_INFINITY;
        for (ValveBipedBone slot : slots) {
            int idx = rig.indexOf(slot);
            if (idx >= 0) {
                minY = Math.min(minY, matrices[idx].m31());
            }
        }
        return minY;
    }

    private static float minYOfAllMapped(MappedSkeleton rig, Matrix4f[] matrices) {
        float minY = Float.POSITIVE_INFINITY;
        for (ValveBipedBone slot : ValveBipedBone.values()) {
            int idx = rig.indexOf(slot);
            if (idx >= 0) {
                minY = Math.min(minY, matrices[idx].m31());
            }
        }
        return minY;
    }

    private static void assertAllMatricesFiniteAndProper(Matrix4f[] matrices) {
        assertNotNull(matrices);
        assertTrue(matrices.length > 0);
        for (int i = 0; i < matrices.length; i++) {
            Matrix4f m = matrices[i];
            assertNotNull(m, "Matrix " + i + " must not be null");
            assertTrue(Float.isFinite(m.m00()) && Float.isFinite(m.m01()) && Float.isFinite(m.m02()) && Float.isFinite(m.m03())
                            && Float.isFinite(m.m10()) && Float.isFinite(m.m11()) && Float.isFinite(m.m12()) && Float.isFinite(m.m13())
                            && Float.isFinite(m.m20()) && Float.isFinite(m.m21()) && Float.isFinite(m.m22()) && Float.isFinite(m.m23())
                            && Float.isFinite(m.m30()) && Float.isFinite(m.m31()) && Float.isFinite(m.m32()) && Float.isFinite(m.m33()),
                    "Matrix " + i + " contains non-finite values");
            float det3 = new Matrix3f(m).determinant();
            assertTrue(Float.isFinite(det3) && det3 > 0.0f,
                    "Matrix " + i + " upper-3x3 determinant must be strictly positive, got " + det3);
        }
    }

    private static void assertVanillaPoseValidAndFinite(VanillaEmotePose pose) {
        assertNotNull(pose);
        assertTrue(pose.valid());
        assertFiniteVec(pose.rootOffsetBlocks(), "rootOffsetBlocks");
        assertFiniteVec(pose.pelvisEulerRad(), "pelvisEulerRad");
        assertFiniteVec(pose.bodyEulerRad(), "bodyEulerRad");
        assertFiniteVec(pose.headEulerRad(), "headEulerRad");
        assertFiniteVec(pose.rightArmEulerRad(), "rightArmEulerRad");
        assertFiniteVec(pose.leftArmEulerRad(), "leftArmEulerRad");
        assertFiniteVec(pose.rightLegEulerRad(), "rightLegEulerRad");
        assertFiniteVec(pose.leftLegEulerRad(), "leftLegEulerRad");
        assertTrue(pose.rootOffsetBlocks().y >= -0.60f, "Vanilla pelvis offset must not sink underground");
    }

    private static void assertFiniteVec(Vector3f v, String label) {
        assertNotNull(v, label + " must not be null");
        assertTrue(Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z),
                label + " must be finite: " + v);
    }

    private static Path resolveOptionalAsset(String sysProp, String envVar) {
        for (String raw : new String[]{System.getProperty(sysProp), System.getenv(envVar)}) {
            if (raw != null && !raw.isBlank()) {
                Path p = Path.of(raw.trim());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }
}
