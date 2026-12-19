package com.gmodmodels.client.emote;

import com.gmodmodels.animation.EmoteRetargeter;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.client.emote.ClientEmoteController.InitialAudioTrack;
import com.gmodmodels.client.emote.ClientEmoteController.TickAudioAction;
import com.gmodmodels.client.sound.ClientSourceAudioPlayer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 tests for world-figure emote audio selection, loop-override transitions,
 * pitch sanitization, and 24-block distance attenuation.
 */
class FigureEmoteAudioTest {

    @Test
    void forcedLoopOnStartOnlyEmoteLoopsStartTrackDirectly() {
        EmoteDefinition oneShotAudio = makeAudioEmote(
                "actmod:cheer",
                false,
                0.0f,
                "sound/emotes/cheer.wav",
                "",
                "",
                0.0f
        );

        InitialAudioTrack natural = ClientEmoteController.resolveInitialAudioTrack(oneShotAudio, 0.0f);
        assertNotNull(natural);
        assertEquals("sound/emotes/cheer.wav", natural.path());
        assertFalse(natural.looping());
        assertFalse(natural.markLoopStarted());

        EmoteDefinition forcedLoop = EmoteRetargeter.withLoopOverride(oneShotAudio, true);
        InitialAudioTrack looped = ClientEmoteController.resolveInitialAudioTrack(forcedLoop, 1.25f);
        assertNotNull(looped);
        assertEquals("sound/emotes/cheer.wav", looped.path());
        assertTrue(looped.looping(), "Forcing loop on start-only audio must set loop=true");
        assertTrue(looped.markLoopStarted());
        assertEquals(1.25f, looped.seekSeconds(), 1.0e-5f);
    }

    @Test
    void forcedOneShotOnIntroLoopEmoteDoesNotTransitionIntoLoopTrack() {
        EmoteDefinition introLoop = makeAudioEmote(
                "actmod:boogie",
                true,
                1.5f,
                "sound/emotes/boogie_start.mp3",
                "sound/emotes/boogie_loop.mp3",
                "sound/emotes/boogie_extra.wav",
                0.8f
        );

        // Normal looping: intro -> extra at 0.8s -> loop once intro finishes
        InitialAudioTrack initLoop = ClientEmoteController.resolveInitialAudioTrack(introLoop, 0.0f);
        assertNotNull(initLoop);
        assertEquals("sound/emotes/boogie_start.mp3", initLoop.path());
        assertFalse(initLoop.looping());

        // Re-entering audible range past intro delay seeks directly into loop track
        InitialAudioTrack reenterLoop = ClientEmoteController.resolveInitialAudioTrack(introLoop, 3.3f);
        assertNotNull(reenterLoop);
        assertEquals("sound/emotes/boogie_loop.mp3", reenterLoop.path());
        assertTrue(reenterLoop.looping());
        assertTrue(reenterLoop.markExtraFired());
        assertTrue(reenterLoop.markLoopStarted());
        assertEquals(2.5f, reenterLoop.seekSeconds(), 1.0e-5f);

        // Forced one-shot: plays start, fires extra as one-shot, NEVER transitions to loop track
        EmoteDefinition forcedOnce = EmoteRetargeter.withLoopOverride(introLoop, false);
        InitialAudioTrack initOnce = ClientEmoteController.resolveInitialAudioTrack(forcedOnce, 3.3f);
        assertNotNull(initOnce);
        assertEquals("sound/emotes/boogie_start.mp3", initOnce.path());
        assertFalse(initOnce.looping());

        TickAudioAction extraAction = ClientEmoteController.resolveTickAudioAction(
                forcedOnce, false, false, 1.0f, true);
        assertEquals("sound/emotes/boogie_extra.wav", extraAction.startPath());
        assertFalse(extraAction.startLooping());
        assertTrue(extraAction.markExtraFired());
        assertFalse(extraAction.markLoopStarted());

        TickAudioAction afterIntroStops = ClientEmoteController.resolveTickAudioAction(
                forcedOnce, true, false, 2.0f, false);
        assertNull(afterIntroStops.startPath(), "Forced one-shot must never trigger soundLoopPath");

        // Compare with normal looping once intro finishes
        TickAudioAction normalLoopTransition = ClientEmoteController.resolveTickAudioAction(
                introLoop, true, false, 2.0f, false);
        assertEquals("sound/emotes/boogie_loop.mp3", normalLoopTransition.startPath());
        assertTrue(normalLoopTransition.startLooping());
        assertTrue(normalLoopTransition.markLoopStarted());
    }

    @Test
    void sanitizeEmotePitchClampsSafelyForOpenAl() {
        assertEquals(1.0f, ClientSourceAudioPlayer.sanitizeEmotePitch(Float.NaN), 1.0e-6f);
        assertEquals(1.0f, ClientSourceAudioPlayer.sanitizeEmotePitch(Float.POSITIVE_INFINITY), 1.0e-6f);
        assertEquals(1.0f, ClientSourceAudioPlayer.sanitizeEmotePitch(Float.NEGATIVE_INFINITY), 1.0e-6f);
        assertEquals(0.5f, ClientSourceAudioPlayer.sanitizeEmotePitch(0.1f), 1.0e-6f);
        assertEquals(0.5f, ClientSourceAudioPlayer.sanitizeEmotePitch(-2.0f), 1.0e-6f);
        assertEquals(0.75f, ClientSourceAudioPlayer.sanitizeEmotePitch(0.75f), 1.0e-6f);
        assertEquals(1.5f, ClientSourceAudioPlayer.sanitizeEmotePitch(1.5f), 1.0e-6f);
        assertEquals(2.0f, ClientSourceAudioPlayer.sanitizeEmotePitch(3.0f), 1.0e-6f);
    }

    @Test
    void pauseStatePausesAndResumesEmoteAudioWithoutOpenAlContext() {
        ClientEmoteController controller = ClientEmoteController.getInstance();
        ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
        try {
            controller.setGamePaused(true);
            assertTrue(controller.isGamePaused());
            assertTrue(audio.isEmoteAudioPaused());

            // Idempotent while already paused
            controller.setGamePaused(true);
            assertTrue(audio.isEmoteAudioPaused());

            controller.setGamePaused(false);
            assertFalse(controller.isGamePaused());
            assertFalse(audio.isEmoteAudioPaused());

            // Resuming while already running is a no-op
            controller.setGamePaused(false);
            assertFalse(audio.isEmoteAudioPaused());
        } finally {
            controller.setGamePaused(false);
        }
    }

    @Test
    void pauseClockFreezesPlayerEmoteTimerAndCrossfadeAndResumesWithoutJump() {
        ClientEmoteController controller = ClientEmoteController.getInstance();
        EmoteDefinition emote = makeAudioEmote(
                "actmod:pause_test",
                true,
                0.0f,
                "sound/emotes/pause.mp3",
                "sound/emotes/pause.mp3",
                "",
                0.0f
        );
        try {
            long t0 = 1_000_000_000L;
            ClientEmoteController.ActiveEmoteEntry entry =
                    new ClientEmoteController.ActiveEmoteEntry(42, emote, 0.0f, 0.0f, null, t0);

            // Advance 1.5s before pause
            long tPause = t0 + 1_500_000_000L;
            assertEquals(1.5f, entry.elapsedSeconds(controller.currentClockNanos(tPause)), 1.0e-5f);

            // Pause at tPause: clock must stay frozen even 10s later
            controller.setGamePaused(true, tPause);
            long tDuringPause = tPause + 10_000_000_000L;
            assertEquals(tPause, controller.currentClockNanos(tDuringPause));
            assertEquals(1.5f, entry.elapsedSeconds(controller.currentClockNanos(tDuringPause)), 1.0e-5f);

            // Unpause at tDuringPause (after 10s paused): shifting keeps elapsed right at 1.5s
            entry.shiftTime(tDuringPause - tPause);
            controller.setGamePaused(false, tDuringPause);
            assertEquals(1.5f, entry.elapsedSeconds(controller.currentClockNanos(tDuringPause)), 1.0e-5f);

            // Advance 0.5s after unpause -> 2.0s total (never 12.0s)
            long tAfterResume = tDuringPause + 500_000_000L;
            assertEquals(2.0f, entry.elapsedSeconds(controller.currentClockNanos(tAfterResume)), 1.0e-5f);
        } finally {
            controller.setGamePaused(false);
        }
    }

    @Test
    void figureEmoteDistanceAttenuationDropsMonotonicallyAcross24Blocks() {
        float maxDist = ClientSourceAudioPlayer.EMOTE_SPATIAL_MAX_DISTANCE;
        assertEquals(24.0f, maxDist, 1.0e-6f);

        float at0 = ClientSourceAudioPlayer.computeDistanceAttenuation(0.0, maxDist);
        float at6 = ClientSourceAudioPlayer.computeDistanceAttenuation(6.0, maxDist);
        float at12 = ClientSourceAudioPlayer.computeDistanceAttenuation(12.0, maxDist);
        float at18 = ClientSourceAudioPlayer.computeDistanceAttenuation(18.0, maxDist);
        float at24 = ClientSourceAudioPlayer.computeDistanceAttenuation(24.0, maxDist);
        float at32 = ClientSourceAudioPlayer.computeDistanceAttenuation(32.0, maxDist);

        assertEquals(1.0f, at0, 1.0e-6f);
        assertEquals(0.75f, at6, 1.0e-6f);
        assertEquals(0.50f, at12, 1.0e-6f);
        assertEquals(0.25f, at18, 1.0e-6f);
        assertEquals(0.0f, at24, 1.0e-6f);
        assertEquals(0.0f, at32, 1.0e-6f);

        assertTrue(at0 > at6 && at6 > at12 && at12 > at18 && at18 > at24);
    }

    @Test
    void syncedAudioGroupKeyDeduplicatesMatchingCohortAndSeparatesMismatches() {
        ClientEmoteController.SyncedAudioGroupKey a =
                ClientEmoteController.syncedGroupKey("  ActMod:Boogie ", 500L, true, 1.25f);
        ClientEmoteController.SyncedAudioGroupKey b =
                ClientEmoteController.syncedGroupKey("actmod:boogie", 500L, true, 1.25f);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());

        assertNotEquals(a, ClientEmoteController.syncedGroupKey("actmod:boogie", 501L, true, 1.25f));
        assertNotEquals(a, ClientEmoteController.syncedGroupKey("actmod:boogie", 500L, false, 1.25f));
        assertNotEquals(a, ClientEmoteController.syncedGroupKey("actmod:boogie", 500L, true, 1.50f));
        assertNotEquals(a, ClientEmoteController.syncedGroupKey("actmod:other", 500L, true, 1.25f));
    }

    private static EmoteDefinition makeAudioEmote(
            String id,
            boolean looping,
            float introTimeSec,
            String startPath,
            String loopPath,
            String extraPath,
            float extraDelaySec
    ) {
        return new EmoteDefinition(
                id,
                "Audio Emote",
                "Dance",
                "",
                "",
                looping,
                introTimeSec,
                looping && introTimeSec > 0.0f ? 2.0f : 0.0f,
                looping && introTimeSec > 0.0f ? 0.25f : 0.0f,
                false,
                0.0f,
                "",
                startPath,
                loopPath,
                extraPath,
                extraDelaySec,
                "",
                true
        );
    }
}
