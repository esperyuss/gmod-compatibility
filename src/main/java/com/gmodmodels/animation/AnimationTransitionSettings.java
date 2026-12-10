package com.gmodmodels.animation;

import com.gmodmodels.config.ModClientConfig;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Immutable per-category transition smoothing settings for {@link GModAnimationService}.
 *
 * <p>100% server-safe (guards {@link ModClientConfig} reads safely for dedicated servers and unit tests).
 */
public record AnimationTransitionSettings(
        boolean jumpWalk,
        boolean walkIdle,
        boolean walkSprint,
        boolean crouch,
        boolean swim,
        boolean elytra,
        boolean sit,
        boolean heldItem,
        boolean poseChange,
        float transitionDurationSec
) {
    public static final float MIN_DURATION_SEC = 0.05f;
    public static final float MAX_DURATION_SEC = 0.60f;
    public static final float DEFAULT_DURATION_SEC = 0.18f;

    public static final AnimationTransitionSettings DEFAULT = new AnimationTransitionSettings(
            true,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            DEFAULT_DURATION_SEC
    );

    public static final AnimationTransitionSettings ALL_ENABLED = new AnimationTransitionSettings(
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            DEFAULT_DURATION_SEC
    );

    public static final AnimationTransitionSettings NONE = new AnimationTransitionSettings(
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            DEFAULT_DURATION_SEC
    );

    public AnimationTransitionSettings {
        if (!Float.isFinite(transitionDurationSec)) {
            transitionDurationSec = DEFAULT_DURATION_SEC;
        } else {
            transitionDurationSec = Math.max(MIN_DURATION_SEC, Math.min(MAX_DURATION_SEC, transitionDurationSec));
        }
    }

    /**
     * Reads transition settings from {@link ModClientConfig}, safely falling back to {@link #DEFAULT}
     * values when running on a dedicated server or outside a bound NeoForge config bus.
     */
    public static AnimationTransitionSettings fromClientConfig() {
        return new AnimationTransitionSettings(
                readBool(ModClientConfig.smoothJumpWalkTransition, DEFAULT.jumpWalk),
                readBool(ModClientConfig.smoothWalkIdleTransition, DEFAULT.walkIdle),
                readBool(ModClientConfig.smoothWalkSprintTransition, DEFAULT.walkSprint),
                readBool(ModClientConfig.smoothCrouchTransition, DEFAULT.crouch),
                readBool(ModClientConfig.smoothSwimTransition, DEFAULT.swim),
                readBool(ModClientConfig.smoothElytraTransition, DEFAULT.elytra),
                readBool(ModClientConfig.smoothSitTransition, DEFAULT.sit),
                readBool(ModClientConfig.smoothHeldItemTransition, DEFAULT.heldItem),
                readBool(ModClientConfig.smoothPoseModeTransition, DEFAULT.poseChange),
                readFloat(ModClientConfig.transitionDurationSeconds, DEFAULT.transitionDurationSec)
        );
    }

    private static boolean readBool(ModConfigSpec.BooleanValue value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return value.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return fallback;
        }
    }

    private static float readFloat(ModConfigSpec.DoubleValue value, float fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            double raw = value.get();
            return Double.isFinite(raw) ? (float) raw : fallback;
        } catch (IllegalStateException | NullPointerException ignored) {
            return fallback;
        }
    }
}
