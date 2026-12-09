package com.gmodmodels.api;

import org.jetbrains.annotations.Nullable;

/**
 * Thread-safe volatile singleton holder for {@link IAnimationService}.
 */
public final class AnimationServiceRegistry {
    private static volatile @Nullable IAnimationService instance;

    private AnimationServiceRegistry() {
    }

    public static void register(IAnimationService service) {
        instance = service;
    }

    public static @Nullable IAnimationService get() {
        return instance;
    }
}
