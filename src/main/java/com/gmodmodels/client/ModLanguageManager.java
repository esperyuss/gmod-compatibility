package com.gmodmodels.client;

import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.config.ModLanguage;
import com.gmodmodels.config.ModTranslations;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Client-only localization override for GMod Models.
 *
 * <p>Wraps Minecraft's active {@link Language} and resolves keys belonging to the mod from the
 * configured {@link ModLanguage} translation map, keeping the vanilla language untouched for all
 * other keys. A fresh wrapper instance is injected on language changes so cached
 * {@code TranslatableContents} decompositions are invalidated automatically.
 */
public final class ModLanguageManager {
    private static volatile ModLanguage appliedLanguage = ModLanguage.DEFAULT;
    private static volatile Map<String, String> appliedMap = Map.of();
    private static volatile long generation;
    private static volatile String lastObservedGameLanguage = "";
    private static volatile boolean gameLanguageSyncedOnce;

    private ModLanguageManager() {
    }

    /**
     * Registers our reload listener so the override is reapplied after every resource reload.
     */
    public static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(new ResourceManagerReloadListener() {
            @Override
            public void onResourceManagerReload(ResourceManager resourceManager) {
                syncWithGameLanguage(false);
                installWrapper();
            }
        });
    }

    /**
     * Reapplies the configured language when the client config finishes loading.
     */
    public static void onConfigLoading(net.neoforged.fml.event.config.ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == ModClientConfig.SPEC) {
            scheduleReapplyIfChanged();
        }
    }

    /**
     * Reapplies the configured language when the client config is saved or edited.
     */
    public static void onConfigReloading(net.neoforged.fml.event.config.ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == ModClientConfig.SPEC) {
            scheduleReapplyIfChanged();
        }
    }

    private static void scheduleReapplyIfChanged() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        if (mc == null) {
            installWrapper();
            return;
        }
        mc.execute(() -> {
            if (ModClientConfig.getLanguage() != appliedLanguage) {
                installWrapper();
                refreshCurrentScreen();
            }
        });
    }

    /**
     * Returns the currently configured mod language.
     */
    public static ModLanguage currentLanguage() {
        return ModClientConfig.getLanguage();
    }

    /**
     * Returns a monotonically increasing counter bumped whenever the override is reinstalled.
     */
    public static long generation() {
        return generation;
    }

    /**
     * Persists a new language selection and applies it immediately, scheduling a safe screen refresh.
     */
    public static void setLanguage(ModLanguage language) {
        ModLanguage safe = language != null ? language : ModLanguage.DEFAULT;
        ModClientConfig.setLanguage(safe);
        ModClientConfig.saveSafe();
        installWrapper();
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        if (mc != null) {
            mc.execute(ModLanguageManager::refreshCurrentScreen);
        }
    }

    /**
     * Ensures the mod language tracks Minecraft's selected language and that our override stays
     * installed after resource reloads (which may replace the injected {@link Language} instance
     * regardless of listener ordering).
     */
    public static void ensureInstalled() {
        syncWithGameLanguage(false);
        ModLanguage configured = ModClientConfig.getLanguage();
        Language current = Language.getInstance();
        if (current instanceof ModAwareLanguage wrapper
                && appliedLanguage == configured
                && wrapper.language() == configured
                && !appliedMap.isEmpty()) {
            return;
        }
        installWrapper();
    }

    /**
     * Reads Minecraft's selected language code when available, or returns {@code null}.
     */
    private static @Nullable String observeGameLanguage(@Nullable Minecraft mc) {
        if (mc == null) {
            return null;
        }
        String code = null;
        try {
            var manager = mc.getLanguageManager();
            if (manager != null) {
                code = manager.getSelected();
            }
        } catch (Throwable ignored) {
        }
        if (code == null || code.isBlank()) {
            try {
                code = mc.options != null ? mc.options.languageCode : null;
            } catch (Throwable ignored) {
            }
        }
        return (code == null || code.isBlank()) ? null : code;
    }

    /**
     * Synchronizes the mod language with Minecraft's current language. On the first observation
     * (startup) the mod language is initialized from the game language (English -> EN_US,
     * Spanish -> ES_ES); afterwards it is re-synced whenever the game language changes.
     *
     * @param force when {@code true}, re-applies the mapping even if the game language did not change
     * @return {@code true} if the mod language was updated
     */
    public static boolean syncWithGameLanguage(boolean force) {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        String gameLanguage = observeGameLanguage(mc);
        if (gameLanguage == null) {
            return false;
        }
        boolean firstSync = !gameLanguageSyncedOnce;
        if (!force && !firstSync && gameLanguage.equals(lastObservedGameLanguage)) {
            return false;
        }
        gameLanguageSyncedOnce = true;
        lastObservedGameLanguage = gameLanguage;
        ModLanguage mapped = ModLanguage.fromMinecraftLanguageCode(gameLanguage);
        boolean changed = ModClientConfig.getLanguage() != mapped;
        if (changed) {
            ModClientConfig.setLanguage(mapped);
            ModClientConfig.saveSafe();
            installWrapper();
            if (!firstSync) {
                refreshCurrentScreen();
            }
        }
        return changed;
    }

    /**
     * Returns the last Minecraft language code observed by the mod (for diagnostics/tests).
     */
    public static String lastObservedGameLanguage() {
        return lastObservedGameLanguage;
    }

    /**
     * Resets the game-language observation state (intended for tests only).
     */
    static void resetSyncStateForTests() {
        lastObservedGameLanguage = "";
        gameLanguageSyncedOnce = false;
    }

    /**
     * Installs a new {@link Language} wrapper around the current base language using the
     * configured mod language map.
     */
    public static void installWrapper() {
        ModLanguage language = ModClientConfig.getLanguage();
        if (language != appliedLanguage || appliedMap.isEmpty()) {
            appliedMap = ModTranslations.effectiveMap(language);
            appliedLanguage = language;
        }
        Language base = Language.getInstance();
        if (base instanceof ModAwareLanguage wrapper) {
            base = wrapper.delegate();
        }
        Language.inject(new ModAwareLanguage(base, appliedMap, language));
        generation++;
    }

    /**
     * Rebuilds the currently open screen when it supports localized refresh.
     */
    public static void refreshCurrentScreen() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        if (mc == null) {
            return;
        }
        Screen screen = mc.screen;
        if (screen instanceof LanguageRefreshable refreshable) {
            refreshable.onModLanguageChanged();
        }
    }

    /**
     * Implemented by mod screens that rebuild cached localized strings when the language changes.
     */
    public interface LanguageRefreshable {
        void onModLanguageChanged();
    }

    private static final class ModAwareLanguage extends Language {
        private final Language delegate;
        private final Map<String, String> modMap;
        private final ModLanguage language;

        ModAwareLanguage(Language delegate, Map<String, String> modMap, ModLanguage language) {
            this.delegate = delegate;
            this.modMap = modMap;
            this.language = language;
        }

        Language delegate() {
            return delegate;
        }

        ModLanguage language() {
            return language;
        }

        @Override
        public String getOrDefault(String key) {
            if (ModTranslations.isModKey(key)) {
                String value = modMap.get(key);
                if (value != null) {
                    return value;
                }
            }
            return delegate.getOrDefault(key);
        }

        @Override
        public String getOrDefault(String key, String defaultValue) {
            if (ModTranslations.isModKey(key)) {
                String value = modMap.get(key);
                if (value != null) {
                    return value;
                }
            }
            return delegate.getOrDefault(key, defaultValue);
        }

        @Override
        public boolean has(String id) {
            if (ModTranslations.isModKey(id) && modMap.containsKey(id)) {
                return true;
            }
            return delegate.has(id);
        }

        @Override
        public boolean isDefaultRightToLeft() {
            return delegate.isDefaultRightToLeft();
        }

        @Override
        public FormattedCharSequence getVisualOrder(FormattedText text) {
            return delegate.getVisualOrder(text);
        }

        @Override
        public Map<String, String> getLanguageData() {
            return delegate.getLanguageData();
        }

        @Override
        public @Nullable Component getComponent(String key) {
            // Our translation JSONs only contain plain string values; returning a literal Component here
            // would bypass TranslatableContents argument substitution for %s placeholders.
            if (ModTranslations.isModKey(key)) {
                return null;
            }
            return delegate.getComponent(key);
        }
    }
}
