package com.gmodmodels.client.render;

import org.jetbrains.annotations.Nullable;

import java.util.Collection;

/**
 * Pure-Java headless-testable math helpers for cylindrical Y-axis 2D Nextbot billboards
 * and deduplicated spatial chase-audio candidate selection.
 */
public final class NextbotBillboardMath {
    private static final double MIN_DISTANCE_SQR = 1.0e-10;
    private static final float ZERO_EPSILON = 1.0e-5f;
    private static final float MAX_SOUND_VOLUME = 2.0f;

    private NextbotBillboardMath() {
    }

    /**
     * Four corners of an upright billboard quad ordered CCW when facing the viewer
     * (bottom-left, bottom-right, top-right, top-left), with top-down VTF UV orientation
     * ({@code v = 0} at top, {@code v = 1} at bottom).
     */
    public record BillboardQuad(
            float[] x,
            float[] y,
            float[] z,
            float[] u,
            float[] v,
            float normalX,
            float normalY,
            float normalZ
    ) {
    }

    /**
     * Spatial audio candidate representing a single Nextbot instance sharing a chase sound track.
     */
    public record AudioCandidate(
            int entityId,
            double x,
            double y,
            double z,
            float soundVolume,
            float soundRange,
            double distance
    ) {
    }

    /**
     * Computes the upright Y-axis yaw angle in degrees in {@code [-180, 180]} that rotates a local
     * quad facing {@code +Z} (normal {@code (0, 0, 1)}) so it faces the active camera position
     * on the XZ plane.
     *
     * <ul>
     *   <li>Camera South ({@code +Z}): {@code 0°}</li>
     *   <li>Camera East ({@code +X}): {@code +90°}</li>
     *   <li>Camera North ({@code -Z}): {@code 180°}</li>
     *   <li>Camera West ({@code -X}): {@code -90°}</li>
     * </ul>
     *
     * <p>Returns {@code 0.0f} when the horizontal camera offset is zero or non-finite.</p>
     */
    public static float computeYawDegrees(double camX, double camZ, double entX, double entZ) {
        double dx = camX - entX;
        double dz = camZ - entZ;
        if (!Double.isFinite(dx) || !Double.isFinite(dz)) {
            return 0.0f;
        }
        double distSqr = dx * dx + dz * dz;
        if (!Double.isFinite(distSqr) || distSqr < MIN_DISTANCE_SQR) {
            return 0.0f;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(dx, dz));
        if (!Float.isFinite(yaw) || Math.abs(yaw) < ZERO_EPSILON) {
            return 0.0f;
        }
        if (yaw <= -180.0f + ZERO_EPSILON) {
            return 180.0f;
        }
        return yaw;
    }

    /**
     * Computes the unit XZ forward normal after rotating {@code (0, 0, 1)} around {@code +Y}
     * by {@code yawDegrees}.
     */
    public static float[] computeForwardNormal(float yawDegrees) {
        double rad = Math.toRadians(Float.isFinite(yawDegrees) ? yawDegrees : 0.0f);
        float nx = (float) Math.sin(rad);
        float nz = (float) Math.cos(rad);
        return new float[]{
                Math.abs(nx) < ZERO_EPSILON ? 0.0f : nx,
                0.0f,
                Math.abs(nz) < ZERO_EPSILON ? 0.0f : nz
        };
    }

    /**
     * Builds a local upright billboard quad resting on {@code y = 0} and extending to
     * {@code y = height}, centered horizontally on {@code x = 0}, facing {@code +Z}.
     *
     * <p>UVs map full {@code [0, 1] x [0, 1]} upright so VTF row 0 is at the top of the sprite
     * and the viewer's left ({@code -X}) maps to {@code u = 0} (no horizontal mirroring).</p>
     */
    public static BillboardQuad buildLocalQuad(float width, float height) {
        float safeW = (Float.isFinite(width) && width > 0.0f) ? width : 1.0f;
        float safeH = (Float.isFinite(height) && height > 0.0f) ? height : 1.0f;
        float halfW = safeW * 0.5f;

        // CCW when viewed from +Z: BL -> BR -> TR -> TL
        float[] xs = {-halfW, halfW, halfW, -halfW};
        float[] ys = {0.0f, 0.0f, safeH, safeH};
        float[] zs = {0.0f, 0.0f, 0.0f, 0.0f};
        float[] us = {0.0f, 1.0f, 1.0f, 0.0f};
        float[] vs = {1.0f, 1.0f, 0.0f, 0.0f};
        return new BillboardQuad(xs, ys, zs, us, vs, 0.0f, 0.0f, 1.0f);
    }

    /**
     * Builds a cylindrical Y-axis billboard quad pre-rotated by {@code yawDegrees} around {@code +Y}
     * so its vertices and unit normal directly face the viewer on the XZ plane.
     */
    public static BillboardQuad buildBillboardQuad(float width, float height, float yawDegrees) {
        BillboardQuad local = buildLocalQuad(width, height);
        double rad = Math.toRadians(Float.isFinite(yawDegrees) ? yawDegrees : 0.0f);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);

        float[] xs = new float[4];
        float[] zs = new float[4];
        for (int i = 0; i < 4; i++) {
            float lx = local.x()[i];
            float lz = local.z()[i];
            xs[i] = lx * cos + lz * sin;
            zs[i] = -lx * sin + lz * cos;
        }
        float nx = Math.abs(sin) < ZERO_EPSILON ? 0.0f : sin;
        float nz = Math.abs(cos) < ZERO_EPSILON ? 0.0f : cos;
        return new BillboardQuad(xs, local.y(), zs, local.u(), local.v(), nx, 0.0f, nz);
    }

    /**
     * Computes linear distance-attenuated effective gain ({@code clampedVolume * linearAttenuation}).
     * Returns {@code 0.0f} when muted, out of range, or given non-finite inputs.
     */
    public static float computeEffectiveGain(float soundVolume, double distance, float soundRange) {
        if (!Float.isFinite(soundVolume) || soundVolume <= 0.0f
                || !Double.isFinite(distance)
                || !Float.isFinite(soundRange) || soundRange <= 0.0f) {
            return 0.0f;
        }
        if (distance >= soundRange) {
            return 0.0f;
        }
        float clampedVol = Math.min(MAX_SOUND_VOLUME, soundVolume);
        float attenuation;
        if (distance <= 0.0) {
            attenuation = 1.0f;
        } else {
            attenuation = (float) Math.max(0.0, Math.min(1.0, 1.0 - (distance / soundRange)));
        }
        return clampedVol * attenuation;
    }

    /**
     * Picks the single candidate with the highest effective gain ({@code soundVolume * attenuation})
     * so multiple Nextbots sharing the same chase sound deduplicate cleanly without clipping.
     *
     * <p>Ties break deterministically by shortest distance, then lowest {@code entityId}.
     * Returns {@code null} if no candidate has positive effective gain.</p>
     */
    public static @Nullable AudioCandidate selectBestAudioCandidate(@Nullable Collection<AudioCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        AudioCandidate best = null;
        float bestGain = 0.0f;
        for (AudioCandidate cand : candidates) {
            if (cand == null) {
                continue;
            }
            float gain = computeEffectiveGain(cand.soundVolume(), cand.distance(), cand.soundRange());
            if (gain <= 0.0f) {
                continue;
            }
            if (best == null
                    || gain > bestGain + ZERO_EPSILON
                    || (Math.abs(gain - bestGain) <= ZERO_EPSILON && isPreferredTieBreak(cand, best))) {
                best = cand;
                bestGain = gain;
            }
        }
        return best;
    }

    private static boolean isPreferredTieBreak(AudioCandidate cand, AudioCandidate current) {
        if (Math.abs(cand.distance() - current.distance()) > 1.0e-6) {
            return cand.distance() < current.distance();
        }
        return cand.entityId() < current.entityId();
    }
}
