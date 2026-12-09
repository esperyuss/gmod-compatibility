package com.gmodmodels;

import com.gmodmodels.animation.AnimationModuleBootstrap;
import com.gmodmodels.common.CommonModuleBootstrap;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.source.SourceModuleBootstrap;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;

/**
 * Main mod entrypoint for GMod Models.
 *
 * <p>Strictly free of client-only imports so dedicated servers can load safely.
 */
@Mod(GModModelsMod.MOD_ID)
public final class GModModelsMod {
    public static final String MOD_ID = "gmodmodels";

    public GModModelsMod(IEventBus modBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.CLIENT, ModClientConfig.SPEC);
        SourceModuleBootstrap.init();
        AnimationModuleBootstrap.init();
        CommonModuleBootstrap.init(modBus);
    }
}
