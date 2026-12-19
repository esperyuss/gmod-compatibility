package com.gmodmodels.config;

import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.common.TranslatableEnum;

import java.util.Locale;

/**
 * Selectable interface language for GMod Models, independent from Minecraft's global language.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public enum ModLanguage implements TranslatableEnum {
    EN_US("en_us"),
    ES_ES("es_es");

    public static final ModLanguage DEFAULT = EN_US;

    private final String code;

    ModLanguage(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public String translationKey() {
        return "gmodmodels.configuration.language." + code;
    }

    @Override
    public Component getTranslatedName() {
        return Component.translatable(translationKey());
    }

    public static ModLanguage fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        for (ModLanguage language : values()) {
            if (language.code.equals(normalized) || language.name().equalsIgnoreCase(normalized)) {
                return language;
            }
        }
        return DEFAULT;
    }

    /**
     * Maps a Minecraft language code (for example {@code en_us}, {@code es_es}, {@code es_mx}) to the
     * matching mod language. Spanish variants resolve to {@link #ES_ES}; everything else falls back to
     * {@link #EN_US} (the default).
     */
    public static ModLanguage fromMinecraftLanguageCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (normalized.equals("es") || normalized.startsWith("es_")) {
            return ES_ES;
        }
        return EN_US;
    }
}
