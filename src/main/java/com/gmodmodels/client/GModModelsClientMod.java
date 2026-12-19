package com.gmodmodels.client;

import com.gmodmodels.GModModelsMod;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Client-only mod entrypoint registering the mod language override and config screen.
 */
@Mod(value = GModModelsMod.MOD_ID, dist = Dist.CLIENT)
public final class GModModelsClientMod {
    public GModModelsClientMod(IEventBus modBus, ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modBus.addListener(RegisterClientReloadListenersEvent.class, ModLanguageManager::onRegisterReloadListeners);
        modBus.addListener(ModConfigEvent.Loading.class, ModLanguageManager::onConfigLoading);
        modBus.addListener(ModConfigEvent.Reloading.class, ModLanguageManager::onConfigReloading);
    }
}
