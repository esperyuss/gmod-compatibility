package com.gmodmodels.client;

import com.gmodmodels.GModModelsMod;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Client-only mod entrypoint registering NeoForge's built-in configuration screen.
 */
@Mod(value = GModModelsMod.MOD_ID, dist = Dist.CLIENT)
public final class GModModelsClientMod {
    public GModModelsClientMod(ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
    }
}
