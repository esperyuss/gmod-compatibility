package com.gmodmodels.client.emote;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 tests for {@link EmoteCameraTransition}.
 */
class EmoteCameraTransitionTest {

    @Test
    void zoomOutFromFirstPersonStartsAtEyesAndSettlesAtOrbitTarget() {
        EmoteCameraTransition transition = new EmoteCameraTransition();
        transition.start(0.0f, -10.0f, 0.0f, 0.45f);
        assertTrue(transition.isActive());

        // t = 0: matches exact first-person view (zero abrupt snap)
        EmoteCameraTransition.Sample start = transition.sample(180.0f, 15.0f, 3.5f);
        assertTrue(start.transitioning());
        assertEquals(0.0f, start.yaw(), 1.0e-4f);
        assertEquals(-10.0f, start.pitch(), 1.0e-4f);
        assertEquals(0.0f, start.distance(), 1.0e-4f);

        // First frame (50ms clamped): pulls smoothly outward while starting gentle turn
        transition.advance(0.25f); // clamped to 0.05s so frame hitches never skip the zoom-out
        assertEquals(0.05f / 0.45f, transition.progress(), 1.0e-4f);
        EmoteCameraTransition.Sample early = transition.sample(180.0f, 15.0f, 3.5f);
        assertTrue(early.distance() > 0.9f && early.distance() < 1.2f);
        assertTrue(Math.abs(early.yaw()) < 10.0f);

        // Midpoint (~0.225s): distance leads ahead of rotation for a clean arc out of the head
        transition.advance(0.05f);
        transition.advance(0.05f);
        transition.advance(0.05f);
        transition.advance(0.025f);
        EmoteCameraTransition.Sample mid = transition.sample(180.0f, 15.0f, 3.5f);
        assertTrue(mid.distance() > 2.9f && mid.distance() < 3.2f);
        assertEquals(-90.0f, mid.yaw(), 1.0f);
        assertEquals(2.5f, mid.pitch(), 0.2f);

        // Advance to completion
        for (int i = 0; i < 6; i++) {
            transition.advance(0.05f);
        }
        assertFalse(transition.isActive());
        EmoteCameraTransition.Sample end = transition.sample(180.0f, 15.0f, 3.5f);
        assertFalse(end.transitioning());
        assertEquals(-180.0f, end.yaw(), 1.0e-4f);
        assertEquals(15.0f, end.pitch(), 1.0e-4f);
        assertEquals(3.5f, end.distance(), 1.0e-4f);
    }

    @Test
    void advancingRespectsResetAndIgnoresInvalidDeltaTimes() {
        EmoteCameraTransition transition = new EmoteCameraTransition();
        transition.start(10.0f, 0.0f, 0.0f, 0.4f);

        transition.advance(0.0f);
        transition.advance(-1.0f);
        transition.advance(Float.NaN);
        transition.advance(Float.POSITIVE_INFINITY);
        assertEquals(0.0f, transition.progress(), 1.0e-6f);

        transition.reset();
        assertFalse(transition.isActive());
        assertEquals(1.0f, transition.progress(), 1.0e-6f);
        EmoteCameraTransition.Sample settled = transition.sample(90.0f, 20.0f, 4.0f);
        assertFalse(settled.transitioning());
        assertEquals(90.0f, settled.yaw(), 1.0e-4f);
        assertEquals(20.0f, settled.pitch(), 1.0e-4f);
        assertEquals(4.0f, settled.distance(), 1.0e-4f);
    }

    @Test
    void liveTargetDistanceAndYawChangesAreTrackedDuringTransition() {
        EmoteCameraTransition transition = new EmoteCameraTransition();
        transition.start(170.0f, 0.0f, 0.0f, 0.4f);
        transition.advance(0.05f);
        transition.advance(0.05f);
        transition.advance(0.05f);
        transition.advance(0.05f); // halfway (t = 0.5)

        // Shortest-angle wrap across -180/180 boundary to -170 (+20 deg total)
        EmoteCameraTransition.Sample wrapSample = transition.sample(-170.0f, 0.0f, 6.0f);
        assertEquals(-180.0f, wrapSample.yaw(), 1.0e-3f);
        // easeOutCubic(0.5) = 0.875 => 0.875 * 6.0 = 5.25
        assertEquals(5.25f, wrapSample.distance(), 1.0e-4f);
    }
}
