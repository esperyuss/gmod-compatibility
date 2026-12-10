package com.gmodmodels.source;

import com.gmodmodels.api.SourceModelRegistry;

/**
 * Bootstrap hook for the Source Engine asset loader module.
 */
public final class SourceModuleBootstrap {
    private SourceModuleBootstrap() {
    }

    public static void init() {
        SourceModelRegistry.register(new SourceModelManager());
    }
}
