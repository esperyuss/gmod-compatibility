package com.gmodmodels.client.api;

import org.jetbrains.annotations.Nullable;

/**
 * Thread-safe volatile singleton holder for {@link IGModClientBridge}.
 */
public final class GModClientBridgeRegistry {
    private static volatile @Nullable IGModClientBridge instance;

    private GModClientBridgeRegistry() {
    }

    public static void register(IGModClientBridge bridge) {
        instance = bridge;
    }

    public static @Nullable IGModClientBridge get() {
        return instance;
    }
}
