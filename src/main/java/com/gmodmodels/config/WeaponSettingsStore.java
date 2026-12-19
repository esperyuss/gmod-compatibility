package com.gmodmodels.config;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.WeaponCategory;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, server-safe JSON persistence store for per-model weapon customization settings
 * ({@code config/gmodmodels-weapons.json}).
 */
public final class WeaponSettingsStore {
    public static final int MAX_ENTRIES = 1024;

    private static final Logger LOGGER = LoggerFactory.getLogger(WeaponSettingsStore.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String DEFAULT_FILE_NAME = "gmodmodels-weapons.json";

    private static volatile WeaponSettingsStore instance;

    /**
     * Per-model persisted weapon overrides.
     */
    public record StoredWeaponSettings(
            boolean manualCategory,
            WeaponCategory category,
            float meleeDamage,
            float meleeAttackSpeed,
            float rangedDamage,
            float fireRateRps,
            float viewmodelScale,
            float worldmodelScale
    ) {
        public StoredWeaponSettings {
            category = category != null ? category : WeaponCategory.MELEE;
            meleeDamage = GModWeaponConfig.clampMeleeDamage(meleeDamage);
            meleeAttackSpeed = GModWeaponConfig.clampMeleeAttackSpeed(meleeAttackSpeed);
            rangedDamage = GModWeaponConfig.clampRangedDamage(rangedDamage);
            fireRateRps = GModWeaponConfig.clampFireRateRps(fireRateRps);
            viewmodelScale = GModWeaponConfig.clampScale(viewmodelScale);
            worldmodelScale = GModWeaponConfig.clampScale(worldmodelScale);
        }

        public static StoredWeaponSettings fromConfig(GModWeaponConfig config) {
            GModWeaponConfig cfg = config != null ? config : GModWeaponConfig.DEFAULT;
            return new StoredWeaponSettings(
                    cfg.manualCategory(),
                    cfg.category(),
                    cfg.meleeDamage(),
                    cfg.meleeAttackSpeed(),
                    cfg.rangedDamage(),
                    cfg.fireRateRps(),
                    cfg.viewmodelScale(),
                    cfg.worldmodelScale()
            );
        }

        public GModWeaponConfig applyTo(GModWeaponConfig base) {
            GModWeaponConfig cfg = base != null ? base : GModWeaponConfig.DEFAULT;
            WeaponCategory resolvedCategory = manualCategory ? category : cfg.category();
            return new GModWeaponConfig(
                    cfg.modelId(),
                    cfg.worldModelId(),
                    resolvedCategory,
                    manualCategory,
                    meleeDamage,
                    meleeAttackSpeed,
                    rangedDamage,
                    fireRateRps,
                    cfg.skin(),
                    cfg.bodygroups(),
                    viewmodelScale,
                    worldmodelScale
            );
        }
    }

    private final Path storageFile;
    private final ConcurrentHashMap<String, StoredWeaponSettings> entries = new ConcurrentHashMap<>();
    private volatile boolean dirty;

    public WeaponSettingsStore(Path storageFile) {
        this.storageFile = Objects.requireNonNull(storageFile, "storageFile");
        reload();
    }

    public static WeaponSettingsStore getInstance() {
        WeaponSettingsStore current = instance;
        if (current != null) {
            return current;
        }
        synchronized (WeaponSettingsStore.class) {
            if (instance == null) {
                instance = new WeaponSettingsStore(resolveDefaultStorePath());
            }
            return instance;
        }
    }

    public static String normalizeKey(@Nullable String modelId) {
        return modelId == null ? "" : modelId.trim().toLowerCase(Locale.ROOT);
    }

    public @Nullable StoredWeaponSettings get(@Nullable String modelId) {
        String key = normalizeKey(modelId);
        return key.isEmpty() ? null : entries.get(key);
    }

    public boolean has(@Nullable String modelId) {
        String key = normalizeKey(modelId);
        return !key.isEmpty() && entries.containsKey(key);
    }

    /**
     * Returns {@code true} only when the user explicitly overrode the model's weapon category,
     * so merely previewing a playermodel or prop on the Weapon tab never reclassifies it as a weapon.
     */
    public boolean hasManualCategory(@Nullable String modelId) {
        StoredWeaponSettings settings = get(modelId);
        return settings != null && settings.manualCategory();
    }

    public void put(@Nullable String modelId, @Nullable StoredWeaponSettings settings) {
        String key = normalizeKey(modelId);
        if (key.isEmpty()) {
            return;
        }
        if (settings == null) {
            if (entries.remove(key) != null) {
                dirty = true;
            }
            return;
        }
        if (!entries.containsKey(key) && entries.size() >= MAX_ENTRIES) {
            return;
        }
        StoredWeaponSettings previous = entries.put(key, settings);
        if (!Objects.equals(previous, settings)) {
            dirty = true;
        }
    }

    public void saveFromConfig(@Nullable GModWeaponConfig config) {
        if (config == null || !config.isConfigured()) {
            return;
        }
        put(config.modelId(), StoredWeaponSettings.fromConfig(config));
        saveIfDirty();
    }

    public GModWeaponConfig applyOverrides(@Nullable GModWeaponConfig base) {
        if (base == null || !base.isConfigured()) {
            return base != null ? base : GModWeaponConfig.DEFAULT;
        }
        StoredWeaponSettings stored = get(base.modelId());
        return stored != null ? stored.applyTo(base) : base;
    }

    public void remove(@Nullable String modelId) {
        String key = normalizeKey(modelId);
        if (!key.isEmpty() && entries.remove(key) != null) {
            dirty = true;
        }
    }

    public Map<String, StoredWeaponSettings> snapshot() {
        TreeMap<String, StoredWeaponSettings> sorted = new TreeMap<>(entries);
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    public void saveIfDirty() {
        if (dirty) {
            save();
        }
    }

    public synchronized void save() {
        Map<String, StoredWeaponSettings> toWrite = snapshot();
        try {
            Path parent = storageFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tempFile = parent != null
                    ? parent.resolve(storageFile.getFileName().toString() + ".tmp")
                    : Path.of(storageFile.toString() + ".tmp");

            JsonObject root = new JsonObject();
            for (Map.Entry<String, StoredWeaponSettings> entry : toWrite.entrySet()) {
                StoredWeaponSettings val = entry.getValue();
                JsonObject obj = new JsonObject();
                obj.addProperty("manualCategory", val.manualCategory());
                obj.addProperty("category", val.category().serializedName());
                obj.addProperty("meleeDamage", val.meleeDamage());
                obj.addProperty("meleeAttackSpeed", val.meleeAttackSpeed());
                obj.addProperty("rangedDamage", val.rangedDamage());
                obj.addProperty("fireRateRps", val.fireRateRps());
                obj.addProperty("viewmodelScale", val.viewmodelScale());
                obj.addProperty("worldmodelScale", val.worldmodelScale());
                root.add(entry.getKey(), obj);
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
            LOGGER.warn("Failed to save per-model weapon settings to {}: {}", storageFile, ex.getMessage());
        }
    }

    public synchronized void reload() {
        entries.clear();
        dirty = false;
        if (!Files.isRegularFile(storageFile)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(storageFile, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (parsed == null || !parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();
            int loaded = 0;
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                if (loaded >= MAX_ENTRIES) {
                    break;
                }
                String key = normalizeKey(entry.getKey());
                JsonElement valEl = entry.getValue();
                if (key.isEmpty() || valEl == null || !valEl.isJsonObject()) {
                    continue;
                }
                JsonObject obj = valEl.getAsJsonObject();
                boolean manualCategory = readBool(obj, "manualCategory", false);
                WeaponCategory category = WeaponCategory.fromName(readString(obj, "category", "melee"));
                float meleeDamage = readFloat(obj, "meleeDamage", GModWeaponConfig.DEFAULT_MELEE_DAMAGE);
                float meleeAttackSpeed = readFloat(obj, "meleeAttackSpeed", GModWeaponConfig.DEFAULT_MELEE_ATTACK_SPEED);
                float rangedDamage = readFloat(obj, "rangedDamage", GModWeaponConfig.DEFAULT_RANGED_DAMAGE);
                float fireRateRps = readFloat(obj, "fireRateRps", GModWeaponConfig.DEFAULT_FIRE_RATE_RPS);
                float viewmodelScale = readFloat(obj, "viewmodelScale", GModWeaponConfig.DEFAULT_SCALE);
                float worldmodelScale = readFloat(obj, "worldmodelScale", GModWeaponConfig.DEFAULT_SCALE);

                entries.put(key, new StoredWeaponSettings(
                        manualCategory,
                        category,
                        meleeDamage,
                        meleeAttackSpeed,
                        rangedDamage,
                        fireRateRps,
                        viewmodelScale,
                        worldmodelScale
                ));
                loaded++;
            }
        } catch (IOException | JsonSyntaxException | IllegalStateException | NumberFormatException ex) {
            LOGGER.warn("Failed to load per-model weapon settings from {}: {}", storageFile, ex.getMessage());
        }
    }

    private static boolean readBool(JsonObject obj, String field, boolean fallback) {
        JsonElement el = obj.get(field);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()) {
            return el.getAsBoolean();
        }
        return fallback;
    }

    private static String readString(JsonObject obj, String field, String fallback) {
        JsonElement el = obj.get(field);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return el.getAsString();
        }
        return fallback;
    }

    private static float readFloat(JsonObject obj, String field, float fallback) {
        JsonElement el = obj.get(field);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            float raw = el.getAsFloat();
            return Float.isFinite(raw) ? raw : fallback;
        }
        return fallback;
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
