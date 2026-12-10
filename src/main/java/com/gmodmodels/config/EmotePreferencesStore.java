package com.gmodmodels.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Thread-safe, server-safe JSON persistence store for user emote preferences
 * ({@code config/gmodmodels_emotes.json}): up to 8 radial wheel favorites,
 * emote camera mode, last selected library category, and emote audio volume.
 */
public final class EmotePreferencesStore {
    public static final int MAX_FAVORITES = 8;
    public static final float MIN_VOLUME = 0.0f;
    public static final float MAX_VOLUME = 1.5f;
    public static final float DEFAULT_VOLUME = 1.0f;

    private static final Logger LOGGER = LoggerFactory.getLogger(EmotePreferencesStore.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String DEFAULT_FILE_NAME = "gmodmodels_emotes.json";

    private static volatile EmotePreferencesStore instance;

    /**
     * Camera mode used while playing an emote.
     */
    public enum EmoteCameraMode {
        ORBIT_3P,
        FIRST_PERSON;

        public static EmoteCameraMode fromName(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return ORBIT_3P;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT);
            if ("FIRST_PERSON".equals(norm) || "1P".equals(norm) || "FIRST".equals(norm)) {
                return FIRST_PERSON;
            }
            return ORBIT_3P;
        }
    }

    private final Path storageFile;
    private final List<String> favorites = new ArrayList<>(MAX_FAVORITES);
    private EmoteCameraMode cameraMode = EmoteCameraMode.ORBIT_3P;
    private float emoteVolume = DEFAULT_VOLUME;
    private String lastCategory = "";

    public EmotePreferencesStore(Path storageFile) {
        this.storageFile = Objects.requireNonNull(storageFile, "storageFile");
        reload();
    }

    public static EmotePreferencesStore getInstance() {
        EmotePreferencesStore current = instance;
        if (current != null) {
            return current;
        }
        synchronized (EmotePreferencesStore.class) {
            if (instance == null) {
                instance = new EmotePreferencesStore(resolveDefaultStorePath());
            }
            return instance;
        }
    }

    public synchronized List<String> getFavorites() {
        return List.copyOf(favorites);
    }

    public synchronized boolean isFavorite(@Nullable String emoteId) {
        String key = normalizeId(emoteId);
        if (key.isEmpty()) {
            return false;
        }
        return findFavoriteIndex(key) >= 0;
    }

    public synchronized void toggleFavorite(@Nullable String emoteId) {
        String trimmed = sanitizeId(emoteId);
        if (trimmed.isEmpty()) {
            return;
        }
        int existing = findFavoriteIndex(trimmed.toLowerCase(Locale.ROOT));
        if (existing >= 0) {
            favorites.remove(existing);
            save();
            return;
        }
        if (favorites.size() >= MAX_FAVORITES) {
            return;
        }
        favorites.add(trimmed);
        save();
    }

    public synchronized void setFavoriteSlot(int slotIndex, @Nullable String emoteId) {
        if (slotIndex < 0 || slotIndex >= MAX_FAVORITES) {
            return;
        }
        String trimmed = sanitizeId(emoteId);
        if (trimmed.isEmpty()) {
            if (slotIndex < favorites.size()) {
                favorites.remove(slotIndex);
                save();
            }
            return;
        }

        int existing = findFavoriteIndex(trimmed.toLowerCase(Locale.ROOT));
        if (existing == slotIndex) {
            if (!favorites.get(existing).equals(trimmed)) {
                favorites.set(existing, trimmed);
                save();
            }
            return;
        }
        if (existing >= 0) {
            favorites.remove(existing);
            int insertIdx = Math.min(slotIndex, favorites.size());
            favorites.add(insertIdx, trimmed);
        } else if (slotIndex < favorites.size()) {
            favorites.set(slotIndex, trimmed);
        } else if (favorites.size() >= MAX_FAVORITES) {
            favorites.set(MAX_FAVORITES - 1, trimmed);
        } else {
            favorites.add(trimmed);
        }
        save();
    }

    public synchronized EmoteCameraMode getCameraMode() {
        return cameraMode;
    }

    public synchronized void setCameraMode(@Nullable EmoteCameraMode mode) {
        EmoteCameraMode resolved = mode != null ? mode : EmoteCameraMode.ORBIT_3P;
        if (this.cameraMode != resolved) {
            this.cameraMode = resolved;
            save();
        }
    }

    public synchronized EmoteCameraMode toggleCameraMode() {
        this.cameraMode = (this.cameraMode == EmoteCameraMode.ORBIT_3P)
                ? EmoteCameraMode.FIRST_PERSON
                : EmoteCameraMode.ORBIT_3P;
        save();
        return this.cameraMode;
    }

    public synchronized float getEmoteVolume() {
        return emoteVolume;
    }

    public synchronized void setEmoteVolume(float volume) {
        float clamped = clampVolume(volume);
        if (Float.compare(this.emoteVolume, clamped) != 0) {
            this.emoteVolume = clamped;
            save();
        }
    }

    public synchronized String getLastCategory() {
        return lastCategory;
    }

    public synchronized void setLastCategory(@Nullable String categoryKey) {
        String resolved = sanitizeId(categoryKey);
        if (!this.lastCategory.equals(resolved)) {
            this.lastCategory = resolved;
            save();
        }
    }

    public synchronized void save() {
        try {
            Path parent = storageFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tempFile = parent != null
                    ? parent.resolve(storageFile.getFileName().toString() + ".tmp")
                    : Path.of(storageFile.toString() + ".tmp");

            JsonObject root = new JsonObject();
            JsonArray favArr = new JsonArray();
            for (String fav : favorites) {
                favArr.add(fav);
            }
            root.add("favorites", favArr);
            root.addProperty("cameraMode", cameraMode.name());
            root.addProperty("emoteVolume", emoteVolume);
            root.addProperty("lastCategory", lastCategory);

            try (Writer writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                GSON.toJson(root, writer);
            }

            try {
                Files.move(tempFile, storageFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, storageFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            LOGGER.warn("Failed to save emote preferences to {}: {}", storageFile, ex.getMessage());
        }
    }

    public synchronized void reload() {
        favorites.clear();
        cameraMode = EmoteCameraMode.ORBIT_3P;
        emoteVolume = DEFAULT_VOLUME;
        lastCategory = "";

        if (!Files.isRegularFile(storageFile)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(storageFile, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (parsed == null || !parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();

            JsonElement favEl = root.get("favorites");
            if (favEl != null && favEl.isJsonArray()) {
                for (JsonElement item : favEl.getAsJsonArray()) {
                    if (favorites.size() >= MAX_FAVORITES) {
                        break;
                    }
                    if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                        String id = sanitizeId(item.getAsString());
                        if (!id.isEmpty() && findFavoriteIndex(id.toLowerCase(Locale.ROOT)) < 0) {
                            favorites.add(id);
                        }
                    }
                }
            }

            JsonElement modeEl = root.get("cameraMode");
            if (modeEl != null && modeEl.isJsonPrimitive() && modeEl.getAsJsonPrimitive().isString()) {
                cameraMode = EmoteCameraMode.fromName(modeEl.getAsString());
            }

            JsonElement volEl = root.get("emoteVolume");
            if (volEl != null && volEl.isJsonPrimitive() && volEl.getAsJsonPrimitive().isNumber()) {
                emoteVolume = clampVolume(volEl.getAsFloat());
            }

            JsonElement lastCatEl = root.get("lastCategory");
            if (lastCatEl != null && lastCatEl.isJsonPrimitive() && lastCatEl.getAsJsonPrimitive().isString()) {
                lastCategory = sanitizeId(lastCatEl.getAsString());
            }
        } catch (IOException | JsonSyntaxException | IllegalStateException | NumberFormatException ex) {
            LOGGER.warn("Failed to load emote preferences from {}: {}", storageFile, ex.getMessage());
        }
    }

    private int findFavoriteIndex(String lowerKey) {
        for (int i = 0; i < favorites.size(); i++) {
            if (favorites.get(i).toLowerCase(Locale.ROOT).equals(lowerKey)) {
                return i;
            }
        }
        return -1;
    }

    private static String sanitizeId(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.length() > 128 ? trimmed.substring(0, 128) : trimmed;
    }

    private static String normalizeId(@Nullable String raw) {
        return sanitizeId(raw).toLowerCase(Locale.ROOT);
    }

    private static float clampVolume(float raw) {
        if (!Float.isFinite(raw)) {
            return DEFAULT_VOLUME;
        }
        return Math.max(MIN_VOLUME, Math.min(MAX_VOLUME, raw));
    }

    private static Path resolveDefaultStorePath() {
        Path gameDir = resolveDefaultGamePath();
        return gameDir.resolve("config").resolve(DEFAULT_FILE_NAME);
    }

    private static Path resolveDefaultGamePath() {
        try {
            Class<?> fmlLoader = Class.forName("net.neoforged.fml.loading.FMLLoader");
            Method getGamePath = fmlLoader.getMethod("getGamePath");
            Object result = getGamePath.invoke(null);
            if (result instanceof Path path) {
                return path;
            }
        } catch (Throwable ignored) {
            // Running outside FML (e.g. JUnit tests)
        }
        return Path.of(".");
    }
}
