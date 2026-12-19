package com.gmodmodels.client.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PreviewViewStateTest {
    @Test
    void defaultCameraMatchesHistoricalPreviewAngles() {
        PreviewViewState state = new PreviewViewState();
        assertEquals(25.0f, state.yawDeg(), 1e-5f);
        assertEquals(-8.0f, state.pitchDeg(), 1e-5f);
        assertEquals(1.0f, state.zoom(), 1e-5f);
        assertEquals(0.0f, state.panX(), 1e-5f);
        assertEquals(0.0f, state.panY(), 1e-5f);
        assertEquals(0.0f, state.panZ(), 1e-5f);
    }

    @Test
    void rotationWrapsYawAndClampsPitch() {
        PreviewViewState state = new PreviewViewState();
        state.rotate(400.0f, 500.0f);
        assertEquals(25.0f, state.yawDeg(), 1e-3f);
        assertEquals(PreviewViewState.MAX_PITCH, state.pitchDeg(), 1e-4f);
        state.rotate(0.0f, -10000.0f);
        assertEquals(PreviewViewState.MIN_PITCH, state.pitchDeg(), 1e-4f);
    }

    @Test
    void screenPanMovesAlongXAndYAndClamps() {
        PreviewViewState state = new PreviewViewState();
        state.panScreen(10.0f, -5.0f, 0.02f);
        assertEquals(-0.2f, state.panX(), 1e-4f);
        assertEquals(-0.1f, state.panY(), 1e-4f);
        state.panScreen(100000.0f, 100000.0f, 1.0f);
        assertEquals(-PreviewViewState.MAX_PAN, state.panX(), 1e-4f);
        assertEquals(PreviewViewState.MAX_PAN, state.panY(), 1e-4f);
    }

    @Test
    void depthPanAndZoomClampAndResetWorks() {
        PreviewViewState state = new PreviewViewState();
        state.panDepth(0.75f);
        assertEquals(0.75f, state.panZ(), 1e-4f);
        state.panDepth(100.0f);
        assertEquals(PreviewViewState.MAX_PAN, state.panZ(), 1e-4f);
        state.zoomBy(100.0f);
        assertEquals(PreviewViewState.MAX_ZOOM, state.zoom(), 1e-4f);
        state.zoomBy(-1000.0f);
        assertEquals(PreviewViewState.MIN_ZOOM, state.zoom(), 1e-4f);

        state.resetPan();
        assertEquals(0.0f, state.panX(), 1e-5f);
        assertEquals(0.0f, state.panY(), 1e-5f);
        assertEquals(0.0f, state.panZ(), 1e-5f);

        state.reset();
        assertEquals(PreviewViewState.DEFAULT_YAW, state.yawDeg(), 1e-5f);
        assertEquals(PreviewViewState.DEFAULT_PITCH, state.pitchDeg(), 1e-5f);
        assertEquals(PreviewViewState.DEFAULT_ZOOM, state.zoom(), 1e-5f);
    }
}
