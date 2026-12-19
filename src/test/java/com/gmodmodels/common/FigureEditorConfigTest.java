package com.gmodmodels.common;

import com.gmodmodels.animation.EmoteRetargeter;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 tests for figure editor backend helpers, emote loop overrides,
 * emote ID/speed sanitization, and {@link ModNetworking.ConfigureFigurePayload} serialization.
 */
class FigureEditorConfigTest {

    @Test
    void withLoopOverrideHandlesNullAndIdentityCases() {
        assertNull(EmoteRetargeter.withLoopOverride(null, true));
        assertNull(EmoteRetargeter.withLoopOverride(null, false));

        EmoteDefinition loopingDef = makeEmote("actmod:dance", true, 2.0f, 4.0f, 0.25f, false);
        assertSame(loopingDef, EmoteRetargeter.withLoopOverride(loopingDef, true));

        EmoteDefinition oneShotDef = makeEmote("actmod:wave", false, 0.0f, 0.0f, 0.0f, false);
        assertSame(oneShotDef, EmoteRetargeter.withLoopOverride(oneShotDef, false));
    }

    @Test
    void withLoopOverrideForcesOneShotOnLoopingIntroEmote() {
        // 301 frames @ 30fps -> 10.0s duration, STUDIO_LOOPING flag set on sequence
        SourceSequence seq10s = buildDurationSequence(301, 30.0f, SourceSequence.STUDIO_LOOPING);
        EmoteDefinition introLoopDef = makeEmote("actmod:groove", true, 2.0f, 4.0f, 0.25f, false);

        EmoteDefinition forcedOneShot = EmoteRetargeter.withLoopOverride(introLoopDef, false);
        assertNotNull(forcedOneShot);
        assertFalse(forcedOneShot.looping());
        assertEquals(0.0f, forcedOneShot.introTimeSec(), 1.0e-6f);
        assertEquals(0.0f, forcedOneShot.loopResetTimeSec(), 1.0e-6f);
        assertEquals(0.0f, forcedOneShot.loopStartCycle(), 1.0e-6f);
        assertEquals(introLoopDef.id(), forcedOneShot.id());
        assertEquals(introLoopDef.displayName(), forcedOneShot.displayName());
        assertEquals(introLoopDef.mdlPath(), forcedOneShot.mdlPath());
        assertEquals(introLoopDef.sequenceName(), forcedOneShot.sequenceName());

        // Mid-clip sample time progresses linearly without intro-loop jumping
        assertEquals(3.5f, EmoteRetargeter.computeEmoteSampleTime(forcedOneShot, seq10s, 3.5f), 1.0e-5f);
        assertFalse(EmoteRetargeter.isOneShotFinished(forcedOneShot, seq10s, 9.9f));

        // Past duration clamps cleanly to 10.0s and marks finished
        assertEquals(10.0f, EmoteRetargeter.computeEmoteSampleTime(forcedOneShot, seq10s, 14.5f), 1.0e-5f);
        assertTrue(EmoteRetargeter.isOneShotFinished(forcedOneShot, seq10s, 10.0f));
        assertTrue(EmoteRetargeter.isOneShotFinished(forcedOneShot, seq10s, 14.5f));
    }

    @Test
    void withLoopOverrideForcesLoopOnOneShotSequenceAndProceduralEmote() {
        // 151 frames @ 30fps -> 5.0s duration, non-looping sequence
        SourceSequence seq5s = buildDurationSequence(151, 30.0f, 0);
        EmoteDefinition oneShotDef = makeEmote("actmod:salute", false, 0.0f, 0.0f, 0.0f, false);

        EmoteDefinition forcedLoop = EmoteRetargeter.withLoopOverride(oneShotDef, true);
        assertNotNull(forcedLoop);
        assertTrue(forcedLoop.looping());

        // Wraps modulo 5.0s and never finishes
        assertEquals(2.25f, EmoteRetargeter.computeEmoteSampleTime(forcedLoop, seq5s, 7.25f), 1.0e-5f);
        assertEquals(0.5f, EmoteRetargeter.computeEmoteSampleTime(forcedLoop, seq5s, 15.5f), 1.0e-5f);
        assertFalse(EmoteRetargeter.isOneShotFinished(forcedLoop, seq5s, 0.0f));
        assertFalse(EmoteRetargeter.isOneShotFinished(forcedLoop, seq5s, 5.0f));
        assertFalse(EmoteRetargeter.isOneShotFinished(forcedLoop, seq5s, 25.0f));

        // Built-in procedural emote (default 3.0s duration) forced one-shot vs forced loop
        EmoteDefinition procLoop = makeEmote("builtin:wave", true, 0.0f, 0.0f, 0.0f, true);
        EmoteDefinition procOneShot = EmoteRetargeter.withLoopOverride(procLoop, false);
        assertNotNull(procOneShot);
        assertFalse(procOneShot.looping());
        assertEquals(3.0f, EmoteRetargeter.computeEmoteSampleTime(procOneShot, null, 7.5f), 1.0e-5f);
        assertFalse(EmoteRetargeter.isOneShotFinished(procOneShot, null, 2.9f));
        assertTrue(EmoteRetargeter.isOneShotFinished(procOneShot, null, 3.0f));

        EmoteDefinition procReloop = EmoteRetargeter.withLoopOverride(procOneShot, true);
        assertNotNull(procReloop);
        assertTrue(procReloop.looping());
        assertEquals(1.5f, EmoteRetargeter.computeEmoteSampleTime(procReloop, null, 7.5f), 1.0e-5f);
        assertFalse(EmoteRetargeter.isOneShotFinished(procReloop, null, 100.0f));
    }

    @Test
    void emoteIdAndSpeedSanitizationHandlesEdgeCases() {
        assertEquals("", GModFigureEntity.sanitizeEmoteId(null));
        assertEquals("", GModFigureEntity.sanitizeEmoteId("   "));
        assertEquals("actmod:dance_01", GModFigureEntity.sanitizeEmoteId("  ActMod:Dance_01 \t "));

        String oversized = "A".repeat(200);
        String sanitizedOversized = GModFigureEntity.sanitizeEmoteId(oversized);
        assertEquals(GModFigureEntity.MAX_EMOTE_ID_LENGTH, sanitizedOversized.length());
        assertEquals("a".repeat(GModFigureEntity.MAX_EMOTE_ID_LENGTH), sanitizedOversized);

        assertEquals(1.0f, GModFigureEntity.sanitizeEmoteSpeed(Float.NaN), 1.0e-6f);
        assertEquals(1.0f, GModFigureEntity.sanitizeEmoteSpeed(Float.POSITIVE_INFINITY), 1.0e-6f);
        assertEquals(1.0f, GModFigureEntity.sanitizeEmoteSpeed(Float.NEGATIVE_INFINITY), 1.0e-6f);
        assertEquals(0.1f, GModFigureEntity.sanitizeEmoteSpeed(-5.0f), 1.0e-6f);
        assertEquals(0.1f, GModFigureEntity.sanitizeEmoteSpeed(0.0f), 1.0e-6f);
        assertEquals(3.0f, GModFigureEntity.sanitizeEmoteSpeed(99.0f), 1.0e-6f);
        assertEquals(1.75f, GModFigureEntity.sanitizeEmoteSpeed(1.75f), 1.0e-6f);
    }

    @Test
    void configureFigurePayloadRoundTripsAndSanitizesOverWire() {
        ModelAppearanceConfig appearance = new ModelAppearanceConfig(
                "models/player/kleiner.mdl",
                2,
                Map.of("glasses", 1, "hat", 0),
                0xF5A623,
                Map.of("smile", 0.75f),
                1.35f,
                "IDLE",
                "idle_all_01",
                false,
                true,
                45.0f
        );
        ModNetworking.ConfigureFigurePayload original = new ModNetworking.ConfigureFigurePayload(
                42,
                appearance,
                -135.5f,
                true,
                "  ActMod:Default_Dance  ",
                false,
                2.25f,
                true,
                false,
                (byte) 1
        );

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            ModNetworking.ConfigureFigurePayload.STREAM_CODEC.encode(buf, original);
            ModNetworking.ConfigureFigurePayload decoded = ModNetworking.ConfigureFigurePayload.STREAM_CODEC.decode(buf);

            assertEquals(42, decoded.entityId());
            assertEquals(appearance, decoded.config());
            assertEquals(-135.5f, decoded.yaw(), 1.0e-5f);
            assertTrue(decoded.applyYaw());
            assertEquals("actmod:default_dance", decoded.emoteId());
            assertFalse(decoded.emoteLoop());
            assertEquals(2.25f, decoded.emoteSpeed(), 1.0e-5f);
            assertTrue(decoded.restartEmote());
            assertFalse(decoded.physicsActive());
            assertEquals((byte) 1, decoded.ragdollAction());
        } finally {
            buf.release();
        }

        // Sanitization of malformed/extreme inputs
        ModNetworking.ConfigureFigurePayload malformed = new ModNetworking.ConfigureFigurePayload(
                7,
                null,
                Float.NaN,
                false,
                "X".repeat(250),
                true,
                Float.POSITIVE_INFINITY,
                false,
                true,
                (byte) -42
        );
        assertEquals(ModelAppearanceConfig.DEFAULT, malformed.config());
        assertEquals(0.0f, malformed.yaw(), 1.0e-6f);
        assertEquals(GModFigureEntity.MAX_EMOTE_ID_LENGTH, malformed.emoteId().length());
        assertEquals(1.0f, malformed.emoteSpeed(), 1.0e-6f);
        assertEquals((byte) -1, malformed.ragdollAction());
    }

    @Test
    void duplicateFigurePayloadRoundTripsAndSanitizesOverWire() {
        ModelAppearanceConfig appearance = new ModelAppearanceConfig(
                "models/player/alyx.mdl",
                1,
                Map.of("holster", 1),
                0x2DD4BF,
                Map.of("blink", 0.5f),
                1.25f,
                "SEQUENCE",
                "pose_standing",
                false,
                true,
                -90.0f
        );
        ModNetworking.DuplicateFigurePayload original = new ModNetworking.DuplicateFigurePayload(
                99,
                appearance,
                72.5f,
                "  ActMod:Dance_Moves  ",
                true,
                1.65f,
                false,
                true
        );

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            ModNetworking.DuplicateFigurePayload.STREAM_CODEC.encode(buf, original);
            ModNetworking.DuplicateFigurePayload decoded = ModNetworking.DuplicateFigurePayload.STREAM_CODEC.decode(buf);

            assertEquals(99, decoded.sourceEntityId());
            assertEquals(appearance, decoded.config());
            assertEquals(72.5f, decoded.yaw(), 1.0e-5f);
            assertEquals("actmod:dance_moves", decoded.emoteId());
            assertTrue(decoded.emoteLoop());
            assertEquals(1.65f, decoded.emoteSpeed(), 1.0e-5f);
            assertFalse(decoded.physicsActive());
            assertTrue(decoded.ragdolled());
        } finally {
            buf.release();
        }

        ModNetworking.DuplicateFigurePayload malformed = new ModNetworking.DuplicateFigurePayload(
                5,
                null,
                Float.POSITIVE_INFINITY,
                "Z".repeat(200),
                false,
                Float.NaN,
                true,
                false
        );
        assertEquals(ModelAppearanceConfig.DEFAULT, malformed.config());
        assertEquals(0.0f, malformed.yaw(), 1.0e-6f);
        assertEquals(GModFigureEntity.MAX_EMOTE_ID_LENGTH, malformed.emoteId().length());
        assertEquals(1.0f, malformed.emoteSpeed(), 1.0e-6f);
    }

    @Test
    void duplicateOffsetsStartViewerRightAndExpandInNonOverlappingGridRings() {
        // Player at (0, -5), source figure at (0, 0) -> forward is +Z (0, 1), viewer right is (-1, 0)
        List<double[]> ring1 = ModNetworking.computeDuplicateRingOffsets(0.0, 0.0, 0.0, -5.0, 1.5f, 1);
        assertEquals(8, ring1.size());
        assertEquals(-1.5, ring1.get(0)[0], 1.0e-6);
        assertEquals(0.0, ring1.get(0)[1], 1.0e-6);
        assertEquals(1.5, ring1.get(1)[0], 1.0e-6);
        assertEquals(0.0, ring1.get(1)[1], 1.0e-6);

        // Verify rings 1..6 cover all (2*6 + 1)^2 - 1 = 168 unique grid cells with zero overlaps or stacking
        int maxRings = 6;
        List<double[]> allRings = ModNetworking.computeDuplicateOffsets(0.0, 0.0, 0.0, -5.0, 1.5f, maxRings);
        assertEquals(168, allRings.size());

        for (int r = 1; r <= maxRings; r++) {
            assertEquals(8 * r, ModNetworking.computeDuplicateRingOffsets(0.0, 0.0, 0.0, -5.0, 1.5f, r).size());
        }

        // No point overlaps origin (0, 0) and every pair is separated by at least 1.5 blocks
        for (int i = 0; i < allRings.size(); i++) {
            double[] a = allRings.get(i);
            assertTrue(Math.hypot(a[0], a[1]) >= 1.5 - 1.0e-5, "Point too close to source origin at index " + i);
            for (int j = i + 1; j < allRings.size(); j++) {
                double[] b = allRings.get(j);
                double dist = Math.hypot(a[0] - b[0], a[1] - b[1]);
                assertTrue(dist >= 1.5 - 1.0e-5, "Duplicate grid overlap between " + i + " and " + j + ": " + dist);
            }
        }

        // Zero-distance player/source still produces finite, clamped >= 0.75 spacing offsets
        List<double[]> fallback = ModNetworking.computeDuplicateOffsets(10.0, 10.0, 10.0, 10.0, 0.1f);
        assertFalse(fallback.isEmpty());
        assertEquals(-0.75, fallback.get(0)[0], 1.0e-6);
        assertEquals(0.0, fallback.get(0)[1], 1.0e-6);
    }

    @Test
    void syncedEmoteClockAndSpeedRebasePreserveExactPhase() {
        assertEquals(0.0f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(1000L, -1L, 0.5f, 1.0f), 1.0e-6f);
        assertEquals(2.5f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(150L, 100L, 0.0f, 1.0f), 1.0e-6f);
        assertEquals(2.525f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(150L, 100L, 0.5f, 1.0f), 1.0e-6f);
        assertEquals(5.0f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(150L, 100L, 0.0f, 2.0f), 1.0e-6f);
        // Non-finite / out-of-bounds partialTick clamps cleanly
        assertEquals(2.55f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(150L, 100L, 3.0f, 1.0f), 1.0e-5f);
        assertEquals(2.5f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(150L, 100L, Float.NaN, 1.0f), 1.0e-5f);

        // At tick 200 after starting at tick 100 at 1.0x (elapsed = 5.0s), doubling speed to 2.0x
        // rebases startTick to 150 so elapsed remains 5.0s ((200 - 150) / 20 * 2.0 = 5.0s).
        long rebasedFaster = GModFigureEntity.rebaseSyncedStartTickForSpeedChange(200L, 100L, 1.0f, 2.0f);
        assertEquals(150L, rebasedFaster);
        assertEquals(5.0f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(200L, rebasedFaster, 0.0f, 2.0f), 1.0e-5f);

        // Halving speed from 1.0x (elapsed 2.0s from tick 160..200) to 0.5x rebases startTick to 120.
        long rebasedSlower = GModFigureEntity.rebaseSyncedStartTickForSpeedChange(200L, 160L, 1.0f, 0.5f);
        assertEquals(120L, rebasedSlower);
        assertEquals(2.0f, GModFigureEntity.computeSyncedEmoteElapsedSeconds(200L, rebasedSlower, 0.0f, 0.5f), 1.0e-5f);
    }

    @Test
    void syncAllFiguresEmotePayloadRoundTripsAndSanitizesOverWire() {
        ModNetworking.SyncAllFiguresEmotePayload original = new ModNetworking.SyncAllFiguresEmotePayload(
                17,
                "  ActMod:Default_Dance  ",
                false,
                1.75f,
                true
        );

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            ModNetworking.SyncAllFiguresEmotePayload.STREAM_CODEC.encode(buf, original);
            ModNetworking.SyncAllFiguresEmotePayload decoded = ModNetworking.SyncAllFiguresEmotePayload.STREAM_CODEC.decode(buf);

            assertEquals(17, decoded.sourceEntityId());
            assertEquals("actmod:default_dance", decoded.emoteId());
            assertFalse(decoded.emoteLoop());
            assertEquals(1.75f, decoded.emoteSpeed(), 1.0e-5f);
            assertTrue(decoded.restartEmote());
        } finally {
            buf.release();
        }

        ModNetworking.SyncAllFiguresEmotePayload malformed = new ModNetworking.SyncAllFiguresEmotePayload(
                3,
                "Y".repeat(250),
                true,
                Float.NaN,
                false
        );
        assertEquals(GModFigureEntity.MAX_EMOTE_ID_LENGTH, malformed.emoteId().length());
        assertEquals(1.0f, malformed.emoteSpeed(), 1.0e-6f);
    }

    private static EmoteDefinition makeEmote(
            String id,
            boolean looping,
            float introTimeSec,
            float loopResetTimeSec,
            float loopStartCycle,
            boolean procedural
    ) {
        return new EmoteDefinition(
                id,
                "Test Emote",
                "Dance",
                procedural ? "" : "models/emotes/test.mdl",
                procedural ? "" : "seq_test",
                looping,
                introTimeSec,
                loopResetTimeSec,
                loopStartCycle,
                false,
                0.0f,
                "",
                "",
                "",
                "",
                0.0f,
                "",
                procedural
        );
    }

    private static SourceSequence buildDurationSequence(int frameCount, float fps, int flags) {
        List<SourceBoneKeyframe> frames = new ArrayList<>(frameCount);
        for (int i = 0; i < frameCount; i++) {
            frames.add(new SourceBoneKeyframe(Map.of(), Map.of()));
        }
        return new SourceSequence("seq_test", fps, flags, frames);
    }
}
