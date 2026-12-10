package com.gmodmodels.client.emote;

import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.client.emote.ClientEmoteController.CrossfadeTracker;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link ClientEmoteController.CrossfadeTracker}, verifying that the
 * 0.18s emote entry crossfade runs once and never re-captures the standing base pose
 * in an infinite restart loop.
 */
class EmoteCrossfadeStateTest {
    private static final long NANOS_PER_SEC = 1_000_000_000L;

    private static long secToNanos(double seconds) {
        return Math.round(seconds * NANOS_PER_SEC);
    }

    private static ModelPoseResult poseAtY(float yOffset) {
        Matrix4f m = new Matrix4f().translation(0.0f, yOffset, 0.0f);
        return new ModelPoseResult(new Matrix4f[]{new Matrix4f(m)}, new Matrix4f[]{new Matrix4f(m)}, Map.of());
    }

    private static ModelPoseResult linearBlendPose(ModelPoseResult from, ModelPoseResult to, float alpha) {
        float y0 = from.worldBoneMatrices()[0].m31();
        float y1 = to.worldBoneMatrices()[0].m31();
        return poseAtY(y0 + (y1 - y0) * alpha);
    }

    @Test
    void freshStartFromStandingCrossfadesOnceAndNeverRestarts() {
        long t0 = 10_000_000_000L;
        CrossfadeTracker tracker = new CrossfadeTracker(null, t0);
        assertFalse(tracker.isInitialized());
        assertNull(tracker.getBlendFromPose());

        ModelPoseResult standingPose = poseAtY(0.0f);
        ModelPoseResult emotePose = poseAtY(1.0f);

        List<Float> observedAlphas = new ArrayList<>();
        ClientEmoteController.PoseBlender recordingBlender = (from, to, alpha) -> {
            assertSame(standingPose, from, "Must blend from initial standing pose");
            observedAlphas.add(alpha);
            return linearBlendPose(from, to, alpha);
        };

        // Frame 0 (t = 0.00s): initializes blendFromPose once, alpha in [0, 1)
        ModelPoseResult frame0 = tracker.resolve(standingPose, emotePose, t0, false, recordingBlender);
        assertTrue(tracker.isInitialized());
        assertSame(standingPose, tracker.getBlendFromPose());
        assertEquals(1, observedAlphas.size());
        assertTrue(observedAlphas.get(0) >= 0.0f && observedAlphas.get(0) < 1.0f);
        assertEquals(0.0f, observedAlphas.get(0), 1.0e-5f);
        assertEquals(0.0f, frame0.worldBoneMatrices()[0].m31(), 1.0e-5f);

        // Frame at t = 0.09s (halfway through 0.18s): blends smoothly (0 < alpha < 1)
        ModelPoseResult frameMid = tracker.resolve(standingPose, emotePose, t0 + secToNanos(0.09), false, recordingBlender);
        assertTrue(tracker.isInitialized());
        assertSame(standingPose, tracker.getBlendFromPose());
        assertEquals(2, observedAlphas.size());
        assertTrue(observedAlphas.get(1) > 0.0f && observedAlphas.get(1) < 1.0f);
        assertEquals(0.5f, observedAlphas.get(1), 1.0e-4f);
        assertEquals(0.5f, frameMid.worldBoneMatrices()[0].m31(), 1.0e-4f);

        // Frame at t = 0.20s (>= 0.18s): finishes crossfade, clears blendFromPose, returns pure emote pose
        ModelPoseResult frameDone = tracker.resolve(standingPose, emotePose, t0 + secToNanos(0.20), false, recordingBlender);
        assertTrue(tracker.isInitialized(), "crossfadeInitialized must remain true after completion");
        assertNull(tracker.getBlendFromPose(), "blendFromPose must be cleared after completion");
        assertSame(emotePose, frameDone);
        assertEquals(2, observedAlphas.size(), "Blender must not be called once crossfade finishes");

        // Subsequent frames (0.25s, 0.50s, 1.00s, 5.00s): NEVER re-capture basePose or restart crossfade
        for (double sec : new double[]{0.25, 0.50, 1.00, 5.00}) {
            ModelPoseResult nextEmotePose = poseAtY((float) (1.0 + sec));
            ModelPoseResult result = tracker.resolve(
                    standingPose,
                    nextEmotePose,
                    t0 + secToNanos(sec),
                    false,
                    (from, to, alpha) -> fail("Crossfade must never restart at t=" + sec + "s")
            );
            assertTrue(tracker.isInitialized());
            assertNull(tracker.getBlendFromPose(), "blendFromPose must stay null at t=" + sec + "s");
            assertSame(nextEmotePose, result, "Must return pure emote pose at t=" + sec + "s");
        }
    }

    @Test
    void shadowPassNeverMutatesCrossfadeLifecycleState() {
        long t0 = 50_000_000_000L;
        CrossfadeTracker tracker = new CrossfadeTracker(null, t0);
        ModelPoseResult standingPose = poseAtY(0.0f);
        ModelPoseResult emotePose = poseAtY(2.0f);

        // Shadow pass before first main frame must NOT initialize crossfadeInitialized or blendFromPose
        ModelPoseResult preShadow = tracker.resolve(
                standingPose,
                emotePose,
                t0,
                true,
                (from, to, alpha) -> fail("Shadow pass before initialization should not start crossfade")
        );
        assertFalse(tracker.isInitialized());
        assertNull(tracker.getBlendFromPose());
        assertSame(emotePose, preShadow);

        // First main pass at t = 0.00s initializes crossfade
        tracker.resolve(standingPose, emotePose, t0, false, EmoteCrossfadeStateTest::linearBlendPose);
        assertTrue(tracker.isInitialized());
        assertSame(standingPose, tracker.getBlendFromPose());

        // Shadow pass at t = 0.05s blends cleanly without altering state
        List<Float> shadowAlphas = new ArrayList<>();
        ModelPoseResult midShadow = tracker.resolve(
                standingPose,
                emotePose,
                t0 + secToNanos(0.05),
                true,
                (from, to, alpha) -> {
                    shadowAlphas.add(alpha);
                    return linearBlendPose(from, to, alpha);
                }
        );
        assertEquals(1, shadowAlphas.size());
        assertEquals(0.05f / ClientEmoteController.CROSSFADE_DURATION_SEC, shadowAlphas.get(0), 1.0e-4f);
        assertSame(standingPose, tracker.getBlendFromPose());
        assertTrue(midShadow.worldBoneMatrices()[0].m31() > 0.0f && midShadow.worldBoneMatrices()[0].m31() < 2.0f);

        // Shadow pass at t = 0.20s (>= 0.18s) returns pure targetPose but does NOT prematurely clear blendFromPose
        ModelPoseResult endShadow = tracker.resolve(
                standingPose,
                emotePose,
                t0 + secToNanos(0.20),
                true,
                (from, to, alpha) -> fail("Past-duration shadow pass should not invoke blender")
        );
        assertSame(emotePose, endShadow);
        assertSame(standingPose, tracker.getBlendFromPose(), "Shadow pass must not mutate blendFromPose");

        // Next main pass at t = 0.20s clears blendFromPose cleanly
        ModelPoseResult endMain = tracker.resolve(
                standingPose,
                emotePose,
                t0 + secToNanos(0.20),
                false,
                (from, to, alpha) -> fail("Past-duration main pass should not invoke blender")
        );
        assertSame(emotePose, endMain);
        assertTrue(tracker.isInitialized());
        assertNull(tracker.getBlendFromPose());
    }

    @Test
    void emoteSwitchFromAToBCrossfadesFromAPoseOnceAndNeverRestarts() {
        long tSwitch = 100_000_000_000L;
        ModelPoseResult standingPose = poseAtY(0.0f);
        ModelPoseResult emoteALastPose = poseAtY(1.5f);
        ModelPoseResult emoteBPose = poseAtY(3.0f);

        // Switching from Emote A -> Emote B supplies A's last evaluated pose as initialBlendFrom
        CrossfadeTracker trackerB = new CrossfadeTracker(emoteALastPose, tSwitch);
        assertTrue(trackerB.isInitialized());
        assertSame(emoteALastPose, trackerB.getBlendFromPose());

        // Frame 0 of B: must blend from emoteALastPose (NOT standingPose)
        List<Float> alphas = new ArrayList<>();
        ModelPoseResult f0 = trackerB.resolve(standingPose, emoteBPose, tSwitch, false, (from, to, alpha) -> {
            assertSame(emoteALastPose, from, "Emote switch must blend from previous emote pose, not standing pose");
            alphas.add(alpha);
            return linearBlendPose(from, to, alpha);
        });
        assertEquals(1, alphas.size());
        assertEquals(0.0f, alphas.get(0), 1.0e-5f);
        assertEquals(1.5f, f0.worldBoneMatrices()[0].m31(), 1.0e-5f);

        // Mid crossfade at t = 0.09s: halfway between 1.5 and 3.0 (= 2.25)
        ModelPoseResult fMid = trackerB.resolve(standingPose, emoteBPose, tSwitch + secToNanos(0.09), false, (from, to, alpha) -> {
            assertSame(emoteALastPose, from);
            alphas.add(alpha);
            return linearBlendPose(from, to, alpha);
        });
        assertEquals(2, alphas.size());
        assertEquals(0.5f, alphas.get(1), 1.0e-4f);
        assertEquals(2.25f, fMid.worldBoneMatrices()[0].m31(), 1.0e-4f);

        // Complete at t = 0.20s
        ModelPoseResult fDone = trackerB.resolve(
                standingPose,
                emoteBPose,
                tSwitch + secToNanos(0.20),
                false,
                (from, to, alpha) -> fail("Switch crossfade should be done at 0.20s")
        );
        assertSame(emoteBPose, fDone);
        assertNull(trackerB.getBlendFromPose());
        assertTrue(trackerB.isInitialized());

        // Subsequent frames never restart back to standingPose or emoteALastPose
        for (double sec : new double[]{0.25, 0.50, 1.00, 5.00}) {
            ModelPoseResult bFrame = poseAtY((float) (3.0 + sec));
            ModelPoseResult out = trackerB.resolve(
                    standingPose,
                    bFrame,
                    tSwitch + secToNanos(sec),
                    false,
                    (from, to, alpha) -> fail("Switch crossfade must never restart at t=" + sec + "s")
            );
            assertSame(bFrame, out);
            assertNull(trackerB.getBlendFromPose());
        }
    }

    @Test
    void negativeBlendAgeIsClampedSafelyToZero() {
        long tStart = 200_000_000_000L;
        ModelPoseResult fromPose = poseAtY(1.0f);
        ModelPoseResult toPose = poseAtY(2.0f);
        CrossfadeTracker tracker = new CrossfadeTracker(fromPose, tStart);

        List<Float> alphas = new ArrayList<>();
        ModelPoseResult out = tracker.resolve(
                poseAtY(0.0f),
                toPose,
                tStart - secToNanos(0.05),
                false,
                (from, to, alpha) -> {
                    alphas.add(alpha);
                    return linearBlendPose(from, to, alpha);
                }
        );

        assertEquals(1, alphas.size());
        assertEquals(0.0f, alphas.get(0), 1.0e-6f);
        assertEquals(1.0f, out.worldBoneMatrices()[0].m31(), 1.0e-6f);
        assertSame(fromPose, tracker.getBlendFromPose());
    }
}
