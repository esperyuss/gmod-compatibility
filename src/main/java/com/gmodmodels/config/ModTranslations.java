package com.gmodmodels.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-Java loader/catalog for the mod's generated translation maps
 * ({@code assets/gmodmodels/lang/en_us.json} and {@code es_es.json}).
 *
 * <p>Uses only classpath resources and Gson so it can be unit-tested headlessly and shared safely
 * with client code without any LWJGL/Blaze3D dependencies.
 */
public final class ModTranslations {
    private static final String MOD_PREFIX = "gmodmodels";
    private static final Map<ModLanguage, Map<String, String>> CACHE = new EnumMap<>(ModLanguage.class);

    private ModTranslations() {
    }

    /**
     * Loads the mod-only translation keys for {@code language}, cached and unmodifiable.
     */
    public static Map<String, String> forLanguage(ModLanguage language) {
        ModLanguage safe = language != null ? language : ModLanguage.DEFAULT;
        synchronized (CACHE) {
            Map<String, String> cached = CACHE.get(safe);
            if (cached != null) {
                return cached;
            }
            Map<String, String> loaded = loadFromClasspath(safe, "/assets/gmodmodels/lang/" + safe.code() + ".json");
            if (loaded == null && safe != ModLanguage.EN_US) {
                // Never expose raw keys if a language file is missing: fall back to English.
                loaded = forLanguage(ModLanguage.EN_US);
            }
            Map<String, String> immutable = loaded != null ? loaded : Map.of();
            CACHE.put(safe, immutable);
            return immutable;
        }
    }

    /**
     * Returns the effective translation map for {@code selected} with English fallback for any key
     * that might be missing from the selected locale.
     */
    public static Map<String, String> effectiveMap(ModLanguage selected) {
        ModLanguage safe = selected != null ? selected : ModLanguage.DEFAULT;
        if (safe == ModLanguage.EN_US) {
            return forLanguage(ModLanguage.EN_US);
        }
        Map<String, String> english = forLanguage(ModLanguage.EN_US);
        Map<String, String> localized = forLanguage(safe);
        if (english.isEmpty()) {
            return localized;
        }
        if (localized.isEmpty()) {
            return english;
        }
        Map<String, String> merged = new LinkedHashMap<>(english.size() + localized.size());
        merged.putAll(english);
        merged.putAll(localized);
        return Collections.unmodifiableMap(merged);
    }

    public static boolean isModKey(String key) {
        return key != null && key.contains(MOD_PREFIX);
    }

    /**
     * Loads all mod translation keys from the given classpath resource, returning {@code null} if not found.
     */
    public static Map<String, String> loadFromClasspath(ModLanguage language, String resourcePath) {
        try (InputStream stream = ModTranslations.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                return null;
            }
            JsonElement root = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) {
                return Map.of();
            }
            JsonObject obj = root.getAsJsonObject();
            Map<String, String> out = new LinkedHashMap<>(obj.size());
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                String key = entry.getKey();
                if (!isModKey(key) || entry.getValue() == null || entry.getValue().isJsonNull()) {
                    continue;
                }
                out.put(key, entry.getValue().getAsString());
            }
            return Collections.unmodifiableMap(out);
        } catch (IOException | JsonParseException | IllegalStateException ex) {
            return null;
        }
    }

    /**
     * Clears the in-memory cache (intended for tests only).
     */
    static void clearCacheForTests() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }
}
