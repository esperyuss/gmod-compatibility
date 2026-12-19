package com.gmodmodels.client.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Headless JUnit 5 tests verifying that spawned world-figure emote timers freeze cleanly
 * when the singleplayer game is paused and resume without desyncing from emote audio.
 */
class FigureEmotePauseTest {

    @Test
    void unsyncedFigureEmoteFreezesWhileGamePausedAndResumesFromExactTime() {
        GModEntityRenderer.LookState state = new GModEntityRenderer.LookState();

        // Advance 1.0s at 1.25x speed while unpaused
        GModEntityRenderer.advanceUnsyncedFigureEmoteTimers(state, false, 0.5f, 1.25f);
        GModEntityRenderer.advanceUnsyncedFigureEmoteTimers(state, false, 0.5f, 1.25f);
        assertEquals(1.25f, state.emoteElapsedSec, 1.0e-5f);
        assertEquals(1.0f, state.emoteBlendElapsedSec, 1.0e-5f);

        // While paused (Esc in singleplayer), timers must stay frozen even if dt > 0 is passed
        GModEntityRenderer.advanceUnsyncedFigureEmoteTimers(state, true, 0.05f, 1.25f);
        GModEntityRenderer.advanceUnsyncedFigureEmoteTimers(state, true, 2.0f, 1.25f);
        assertEquals(1.25f, state.emoteElapsedSec, 1.0e-5f);
        assertEquals(1.0f, state.emoteBlendElapsedSec, 1.0e-5f);

        // On unpause, advancement resumes cleanly from 1.25s with zero jump
        GModEntityRenderer.advanceUnsyncedFigureEmoteTimers(state, false, 0.2f, 1.25f);
        assertEquals(1.50f, state.emoteElapsedSec, 1.0e-5f);
        assertEquals(1.20f, state.emoteBlendElapsedSec, 1.0e-5f);
    }

    @Test
    void syncedFigureEmoteTimersFreezeWhileGamePausedAndTrackWorldClockWhenRunning() {
        GModEntityRenderer.LookState state = new GModEntityRenderer.LookState();

        GModEntityRenderer.updateSyncedFigureEmoteTimers(state, false, 3.25f, 0.05f);
        assertEquals(3.25f, state.emoteElapsedSec, 1.0e-5f);
        assertEquals(0.05f, state.emoteBlendElapsedSec, 1.0e-5f);

        // Frozen while paused
        GModEntityRenderer.updateSyncedFigureEmoteTimers(state, true, 9.99f, 0.05f);
        assertEquals(3.25f, state.emoteElapsedSec, 1.0e-5f);
        assertEquals(0.05f, state.emoteBlendElapsedSec, 1.0e-5f);

        // Resumes tracking synced world clock after unpause
        GModEntityRenderer.updateSyncedFigureEmoteTimers(state, false, 3.30f, 0.05f);
        assertEquals(3.30f, state.emoteElapsedSec, 1.0e-5f);
        assertEquals(0.10f, state.emoteBlendElapsedSec, 1.0e-5f);
    }
}
