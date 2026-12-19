package com.gmodmodels.client.emote;

/**
 * Pure-Java transition state for smoothly zooming and orbiting the camera into emote 3rd-person view.
 *
 * <p>Uses {@code easeOutCubic} for distance so the camera pulls clear of the player's head quickly
 * and decelerates smoothly to the target distance, paired with {@code smoothstep} for yaw/pitch so
 * the camera arcs cleanly around the character instead of snapping 180 degrees in a single frame.
 */
final class EmoteCameraTransition {
    static final float DEFAULT_DURATION_SEC = 0.45f;
    static final float MAX_STEP_DT_SEC = 0.05f;
    static final float VANILLA_THIRD_PERSON_DISTANCE = 4.0f;

    record Sample(float yaw, float pitch, float distance, boolean transitioning) {
    }

    private boolean active;
    private float startYaw;
    private float startPitch;
    private float startDistance;
    private float elapsedSec;
    private float durationSec = DEFAULT_DURATION_SEC;

    void start(float fromYaw, float fromPitch, float fromDistance, float durationSec) {
        this.startYaw = Float.isFinite(fromYaw) ? wrapDegrees(fromYaw) : 0.0f;
        this.startPitch = Float.isFinite(fromPitch) ? clamp(fromPitch, -90.0f, 90.0f) : 0.0f;
        this.startDistance = Float.isFinite(fromDistance) ? Math.max(0.0f, fromDistance) : 0.0f;
        this.durationSec = (Float.isFinite(durationSec) && durationSec > 0.0f)
                ? durationSec
                : DEFAULT_DURATION_SEC;
        this.elapsedSec = 0.0f;
        this.active = true;
    }

    void reset() {
        this.active = false;
        this.elapsedSec = 0.0f;
    }

    boolean isActive() {
        return active;
    }

    float progress() {
        if (!active) {
            return 1.0f;
        }
        return clamp(elapsedSec / durationSec, 0.0f, 1.0f);
    }

    void advance(float dtSeconds) {
        if (!active || !Float.isFinite(dtSeconds) || dtSeconds <= 0.0f) {
            return;
        }
        float safeDt = Math.min(dtSeconds, MAX_STEP_DT_SEC);
        elapsedSec += safeDt;
        if (elapsedSec >= durationSec) {
            elapsedSec = durationSec;
            active = false;
        }
    }

    Sample sample(float targetYaw, float targetPitch, float targetDistance) {
        float safeTargetYaw = Float.isFinite(targetYaw) ? wrapDegrees(targetYaw) : 0.0f;
        float safeTargetPitch = Float.isFinite(targetPitch) ? clamp(targetPitch, -90.0f, 90.0f) : 0.0f;
        float safeTargetDist = Float.isFinite(targetDistance) ? Math.max(0.0f, targetDistance) : 0.0f;

        if (!active) {
            return new Sample(safeTargetYaw, safeTargetPitch, safeTargetDist, false);
        }

        float t = clamp(elapsedSec / durationSec, 0.0f, 1.0f);
        float distEase = easeOutCubic(t);
        float angleEase = smoothstep(t);

        float deltaYaw = wrapDegrees(safeTargetYaw - startYaw);
        float yaw = wrapDegrees(startYaw + deltaYaw * angleEase);
        float pitch = startPitch + (safeTargetPitch - startPitch) * angleEase;
        float distance = startDistance + (safeTargetDist - startDistance) * distEase;
        return new Sample(yaw, pitch, Math.max(0.0f, distance), true);
    }

    static float easeOutCubic(float t) {
        float c = clamp(t, 0.0f, 1.0f);
        float inv = 1.0f - c;
        return 1.0f - inv * inv * inv;
    }

    static float smoothstep(float t) {
        float c = clamp(t, 0.0f, 1.0f);
        return c * c * (3.0f - 2.0f * c);
    }

    static float wrapDegrees(float deg) {
        float wrapped = deg % 360.0f;
        if (wrapped >= 180.0f) {
            wrapped -= 360.0f;
        }
        if (wrapped < -180.0f) {
            wrapped += 360.0f;
        }
        return wrapped;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
