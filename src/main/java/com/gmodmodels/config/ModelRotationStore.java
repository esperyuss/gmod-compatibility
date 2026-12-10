package com.gmodmodels.config;

import com.gmodmodels.api.ModelAppearanceConfig;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, server-safe JSON persistence store for per-model yaw rotation offsets.
 */
public final class ModelRotationStore {
    public static final int MAX_ENTRIES = 1024;

    private static final Logger LOGGER = LoggerFactory.getLogger(ModelRotationStore.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String DEFAULT_FILE_NAME = "gmodmodels-rotations.json";

    private static volatile ModelRotationStore instance;

    private final Path storageFile;
    private final ConcurrentHashMap<String, Float> rotations = new ConcurrentHashMap<>();
    private volatile boolean dirty;

    public ModelRotationStore(Path storageFile) {
        this.storageFile = Objects.requireNonNull(storageFile, "storageFile");
        reload();
    }

    public static ModelRotationStore getInstance() {
        ModelRotationStore current = instance;
        if (current != null) {
            return current;
        }
        synchronized (ModelRotationStore.class) {
            if (instance == null) {
                instance = new ModelRotationStore(resolveDefaultStorePath());
            }
            return instance;
        }
    }

    public static String normalizeKey(String modelId) {
        return modelId == null ? "" : modelId.trim().toLowerCase(Locale.ROOT);
    }

    public float getRotation(String modelId) {
        String key = normalizeKey(modelId);
        if (key.isEmpty()) {
            return 0.0f;
        }
        Float value = rotations.get(key);
        return value != null ? value : 0.0f;
    }

    public boolean hasRotation(String modelId) {
        String key = normalizeKey(modelId);
        return !key.isEmpty() && rotations.containsKey(key);
    }

    public void setRotation(String modelId, float yawOffsetDeg) {
        String key = normalizeKey(modelId);
        if (key.isEmpty()) {
            return;
        }
        float wrapped = ModelAppearanceConfig.wrapYawOffset(yawOffsetDeg);
        if (Math.abs(wrapped) < 0.01f) {
            if (rotations.remove(key) != null) {
                dirty = true;
            }
            return;
        }
        if (!rotations.containsKey(key) && rotations.size() >= MAX_ENTRIES) {
            return;
        }
        Float previous = rotations.put(key, wrapped);
        if (previous == null || Math.abs(previous - wrapped) > 1.0e-5f) {
            dirty = true;
        }
    }

    public Map<String, Float> snapshot() {
        TreeMap<String, Float> sorted = new TreeMap<>(rotations);
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    public void saveIfDirty() {
        if (dirty) {
            save();
        }
    }

    public synchronized void save() {
        Map<String, Float> toWrite = snapshot();
        try {
            Path parent = storageFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tempFile = parent != null
                    ? parent.resolve(storageFile.getFileName().toString() + ".tmp")
                    : Path.of(storageFile.toString() + ".tmp");

            JsonObject root = new JsonObject();
            for (Map.Entry<String, Float> entry : toWrite.entrySet()) {
                root.addProperty(entry.getKey(), entry.getValue());
            }

            try (Writer writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                GSON.toJson(root, writer);
            }

            try {
                Files.move(tempFile, storageFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, storageFile, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException ex) {
            LOGGER.warn("Failed to save per-model rotations to {}: {}", storageFile, ex.getMessage());
        }
    }

    public synchronized void reload() {
        rotations.clear();
        dirty = false;
        if (!Files.isRegularFile(storageFile)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(storageFile, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (parsed == null || !parsed.isJsonObject()) {
                return;
            }
            JsonObject obj = parsed.getAsJsonObject();
            int loaded = 0;
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (loaded >= MAX_ENTRIES) {
                    break;
                }
                String key = normalizeKey(entry.getKey());
                JsonElement val = entry.getValue();
                if (key.isEmpty() || val == null || !val.isJsonPrimitive() || !val.getAsJsonPrimitive().isNumber()) {
                    continue;
                }
                float raw = val.getAsFloat();
                if (!Float.isFinite(raw)) {
                    continue;
                }
                float wrapped = ModelAppearanceConfig.wrapYawOffset(raw);
                if (Math.abs(wrapped) >= 0.01f) {
                    rotations.put(key, wrapped);
                    loaded++;
                }
            }
        } catch (IOException | JsonSyntaxException | IllegalStateException | NumberFormatException ex) {
            LOGGER.warn("Failed to load per-model rotations from {}: {}", storageFile, ex.getMessage());
        }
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
