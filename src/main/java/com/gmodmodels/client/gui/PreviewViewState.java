package com.gmodmodels.client.gui;

/**
 * Pure-Java camera state for the G-menu 3D model preview.
 *
 * <p>Supports orbit rotation, zoom and translation (pan) along the three camera-space axes
 * (X horizontal, Y vertical, Z depth). Contains zero Minecraft/OpenGL dependencies so the
 * clamping and input math can be unit-tested headlessly.
 */
public final class PreviewViewState {
    public static final float DEFAULT_YAW = 25.0f;
    public static final float DEFAULT_PITCH = -8.0f;
    public static final float DEFAULT_ZOOM = 1.0f;
    public static final float MIN_ZOOM = 0.45f;
    public static final float MAX_ZOOM = 3.0f;
    public static final float MIN_PITCH = -75.0f;
    public static final float MAX_PITCH = 75.0f;
    public static final float MAX_PAN = 2.5f;

    private float yawDeg = DEFAULT_YAW;
    private float pitchDeg = DEFAULT_PITCH;
    private float zoom = DEFAULT_ZOOM;
    private float panX;
    private float panY;
    private float panZ;

    public float yawDeg() {
        return yawDeg;
    }

    public float pitchDeg() {
        return pitchDeg;
    }

    public float zoom() {
        return zoom;
    }

    public float panX() {
        return panX;
    }

    public float panY() {
        return panY;
    }

    public float panZ() {
        return panZ;
    }

    public void rotate(float deltaYawDeg, float deltaPitchDeg) {
        yawDeg = wrapDegrees(yawDeg + deltaYawDeg * 0.9f);
        pitchDeg = clamp(pitchDeg + deltaPitchDeg * 0.6f, MIN_PITCH, MAX_PITCH);
    }

    /**
     * Pans in the screen plane using mouse drag deltas. A drag moves the model with the cursor.
     */
    public void panScreen(float dragX, float dragY, float worldUnitsPerPixel) {
        float step = worldUnitsPerPixel > 0.0f ? worldUnitsPerPixel : 0.01f;
        panX = clamp(panX - dragX * step, -MAX_PAN, MAX_PAN);
        panY = clamp(panY + dragY * step, -MAX_PAN, MAX_PAN);
    }

    public void panDepth(float deltaZ) {
        panZ = clamp(panZ + deltaZ, -MAX_PAN, MAX_PAN);
    }

    public void zoomBy(float scrollY) {
        zoom = clamp(zoom + scrollY * 0.12f, MIN_ZOOM, MAX_ZOOM);
    }

    public void resetPan() {
        panX = 0.0f;
        panY = 0.0f;
        panZ = 0.0f;
    }

    public void reset() {
        yawDeg = DEFAULT_YAW;
        pitchDeg = DEFAULT_PITCH;
        zoom = DEFAULT_ZOOM;
        panX = 0.0f;
        panY = 0.0f;
        panZ = 0.0f;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float wrapDegrees(float deg) {
        if (!Float.isFinite(deg)) {
            return 0.0f;
        }
        float wrapped = deg % 360.0f;
        if (wrapped >= 180.0f) {
            wrapped -= 360.0f;
        }
        if (wrapped < -180.0f) {
            wrapped += 360.0f;
        }
        return wrapped;
    }
}
