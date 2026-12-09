package com.gmodmodels.api;

import org.jetbrains.annotations.Nullable;

/**
 * Thread-safe volatile singleton holder for {@link ISourceModelManager}.
 */
public final class SourceModelRegistry {
    private static volatile @Nullable ISourceModelManager instance;

    private SourceModelRegistry() {
    }

    public static void register(ISourceModelManager manager) {
        instance = manager;
    }

    public static @Nullable ISourceModelManager get() {
        return instance;
    }
}
