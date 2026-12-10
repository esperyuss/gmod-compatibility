package com.gmodmodels.animation;

import com.gmodmodels.api.AnimationServiceRegistry;

/**
 * Bootstrap hook for the skeletal, IK, flex, and jiggle-bone animation module.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class AnimationModuleBootstrap {
    private AnimationModuleBootstrap() {
    }

    public static void init() {
        AnimationServiceRegistry.register(new GModAnimationService());
    }
}
