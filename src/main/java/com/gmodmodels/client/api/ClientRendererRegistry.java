package com.gmodmodels.client.api;

import org.jetbrains.annotations.Nullable;

/**
 * Thread-safe volatile singleton holder for {@link IClientModelRenderer}.
 */
public final class ClientRendererRegistry {
    private static volatile @Nullable IClientModelRenderer instance;

    private ClientRendererRegistry() {
    }

    public static void register(IClientModelRenderer renderer) {
        instance = renderer;
    }

    public static @Nullable IClientModelRenderer get() {
        return instance;
    }
}
