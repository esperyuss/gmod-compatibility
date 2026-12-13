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
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Thread-safe, server-safe JSON persistence store for user-created catalog folders inside the
 * model selector menu ({@code config/gmodmodels-folders.json}).
 *
 * <p>Each custom folder can freely mix models, weapons, and emotes.
 */
public final class CustomFoldersStore {
    public static final int MAX_FOLDERS = 64;
    public static final int MAX_ENTRIES_PER_FOLDER = 512;
    public static final int MAX_FOLDER_NAME_LENGTH = 48;
    private static final int MAX_SAVED_EXPANDED_GROUPS = 1024;

    private static final Logger LOGGER = LoggerFactory.getLogger(CustomFoldersStore.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String DEFAULT_FILE_NAME = "gmodmodels-folders.json";

    private static volatile CustomFoldersStore instance;

    /**
     * Kind of item stored in a user folder or shown in the unified G-menu catalog.
     */
    public enum EntryKind {
        MODEL("model"),
        WEAPON("weapon"),
        EMOTE("emote");

        private final String serializedName;

        EntryKind(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return serializedName;
        }

        public static EntryKind fromName(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return MODEL;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            return switch (norm) {
                case "weapon", "weapons", "arma", "armas" -> WEAPON;
                case "emote", "emotes" -> EMOTE;
                default -> MODEL;
            };
        }
    }

    /**
     * Reference to one item pinned inside a user-created folder.
     */
    public record FolderEntry(EntryKind kind, String id) {
        public FolderEntry {
            kind = kind != null ? kind : EntryKind.MODEL;
            id = id != null ? id.trim() : "";
        }

        public boolean matches(EntryKind otherKind, @Nullable String otherId) {
            return this.kind == otherKind
                    && otherId != null
                    && !otherId.isBlank()
                    && this.id.equalsIgnoreCase(otherId.trim());
        }

        public String normalizedKey() {
            return kind.serializedName() + ":" + id.toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Immutable snapshot of one user-created folder.
     */
    public record CustomFolder(String name, List<FolderEntry> entries) {
        public CustomFolder {
            name = sanitizeFolderName(name);
            entries = entries != null ? List.copyOf(entries) : List.of();
        }
    }

    private final Path storageFile;
    private final Map<String, MutableFolder> foldersByLower = new LinkedHashMap<>();
    private final Map<String, Integer> modelScrollOffsetsByFilter = new LinkedHashMap<>();
    private final Set<String> expandedGroups = new LinkedHashSet<>();
    private final Set<String> collapsedCustomFolders = new LinkedHashSet<>();
    private String lastCatalogFilter = "ALL";
    private boolean hasSavedExpandedGroups;
    private volatile boolean dirty;

    private static final class MutableFolder {
        String displayName;
        final List<FolderEntry> entries = new ArrayList<>();

        MutableFolder(String displayName) {
            this.displayName = displayName;
        }

        CustomFolder toImmutable() {
            return new CustomFolder(displayName, entries);
        }
    }

    public CustomFoldersStore(Path storageFile) {
        this.storageFile = Objects.requireNonNull(storageFile, "storageFile");
        reload();
    }

    public static CustomFoldersStore getInstance() {
        CustomFoldersStore current = instance;
        if (current != null) {
            return current;
        }
        synchronized (CustomFoldersStore.class) {
            if (instance == null) {
                instance = new CustomFoldersStore(resolveDefaultStorePath());
            }
            return instance;
        }
    }

    public static String sanitizeFolderName(@Nullable String rawName) {
        if (rawName == null) {
            return "";
        }
        String collapsed = rawName.trim().replaceAll("\\s+", " ");
        if (collapsed.length() > MAX_FOLDER_NAME_LENGTH) {
            collapsed = collapsed.substring(0, MAX_FOLDER_NAME_LENGTH).trim();
        }
        return collapsed;
    }

    private static String normalizeFolderKey(@Nullable String name) {
        return sanitizeFolderName(name).toLowerCase(Locale.ROOT);
    }

    private static String normalizeFilterKey(@Nullable String filterName) {
        if (filterName == null || filterName.isBlank()) {
            return "ALL";
        }
        return filterName.trim().toUpperCase(Locale.ROOT);
    }

    public synchronized String getLastCatalogFilter() {
        return lastCatalogFilter;
    }

    public synchronized void setLastCatalogFilter(@Nullable String filterName) {
        String normalized = normalizeFilterKey(filterName);
        if (!this.lastCatalogFilter.equals(normalized)) {
            this.lastCatalogFilter = normalized;
            this.dirty = true;
        }
    }

    public synchronized int getModelScrollOffset(@Nullable String filterName) {
        String key = normalizeFilterKey(filterName);
        return Math.max(0, modelScrollOffsetsByFilter.getOrDefault(key, 0));
    }

    public synchronized void setModelScrollOffset(@Nullable String filterName, int scrollOffset) {
        String key = normalizeFilterKey(filterName);
        int clamped = Math.max(0, scrollOffset);
        Integer prev = modelScrollOffsetsByFilter.get(key);
        if (prev == null || prev != clamped) {
            modelScrollOffsetsByFilter.put(key, clamped);
            this.dirty = true;
        }
    }

    public synchronized boolean hasSavedExpandedGroups() {
        return hasSavedExpandedGroups;
    }

    public synchronized Set<String> getExpandedGroups() {
        return Set.copyOf(expandedGroups);
    }

    public synchronized void setExpandedGroups(@Nullable Collection<String> groups) {
        Set<String> sanitized = new LinkedHashSet<>();
        if (groups != null) {
            for (String g : groups) {
                if (g != null && !g.isBlank()) {
                    sanitized.add(g.trim());
                    if (sanitized.size() >= MAX_SAVED_EXPANDED_GROUPS) {
                        break;
                    }
                }
            }
        }
        if (!this.hasSavedExpandedGroups || !this.expandedGroups.equals(sanitized)) {
            this.expandedGroups.clear();
            this.expandedGroups.addAll(sanitized);
            this.hasSavedExpandedGroups = true;
            this.dirty = true;
        }
    }

    public synchronized Set<String> getCollapsedCustomFolders() {
        return Set.copyOf(collapsedCustomFolders);
    }

    public synchronized void setCollapsedCustomFolders(@Nullable Collection<String> folderKeys) {
        Set<String> sanitized = new LinkedHashSet<>();
        if (folderKeys != null) {
            for (String raw : folderKeys) {
                String key = normalizeFolderKey(raw);
                if (!key.isEmpty()) {
                    sanitized.add(key);
                    if (sanitized.size() >= MAX_FOLDERS) {
                        break;
                    }
                }
            }
        }
        if (!this.collapsedCustomFolders.equals(sanitized)) {
            this.collapsedCustomFolders.clear();
            this.collapsedCustomFolders.addAll(sanitized);
            this.dirty = true;
        }
    }

    public synchronized List<CustomFolder> listFolders() {
        if (foldersByLower.isEmpty()) {
            return List.of();
        }
        List<CustomFolder> out = new ArrayList<>(foldersByLower.size());
        for (MutableFolder folder : foldersByLower.values()) {
            out.add(folder.toImmutable());
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized boolean hasFolder(@Nullable String name) {
        String key = normalizeFolderKey(name);
        return !key.isEmpty() && foldersByLower.containsKey(key);
    }

    public synchronized @Nullable CustomFolder findFolder(@Nullable String name) {
        String key = normalizeFolderKey(name);
        MutableFolder folder = key.isEmpty() ? null : foldersByLower.get(key);
        return folder != null ? folder.toImmutable() : null;
    }

    /**
     * Creates a new empty folder with {@code name}. Returns {@code false} if blank, duplicate, or limit reached.
     */
    public synchronized boolean createFolder(@Nullable String name) {
        String clean = sanitizeFolderName(name);
        String key = clean.toLowerCase(Locale.ROOT);
        if (key.isEmpty() || foldersByLower.containsKey(key) || foldersByLower.size() >= MAX_FOLDERS) {
            return false;
        }
        foldersByLower.put(key, new MutableFolder(clean));
        dirty = true;
        save();
        return true;
    }

    /**
     * Renames an existing folder while preserving its order and contents.
     */
    public synchronized boolean renameFolder(@Nullable String oldName, @Nullable String newName) {
        String oldKey = normalizeFolderKey(oldName);
        String cleanNew = sanitizeFolderName(newName);
        String newKey = cleanNew.toLowerCase(Locale.ROOT);
        if (oldKey.isEmpty() || newKey.isEmpty() || !foldersByLower.containsKey(oldKey)) {
            return false;
        }
        if (!oldKey.equals(newKey) && foldersByLower.containsKey(newKey)) {
            return false;
        }
        if (oldKey.equals(newKey)) {
            MutableFolder existing = foldersByLower.get(oldKey);
            if (!existing.displayName.equals(cleanNew)) {
                existing.displayName = cleanNew;
                dirty = true;
                save();
            }
            return true;
        }

        // Preserve insertion order when changing map key
        Map<String, MutableFolder> rebuilt = new LinkedHashMap<>(foldersByLower.size());
        for (Map.Entry<String, MutableFolder> entry : foldersByLower.entrySet()) {
            if (entry.getKey().equals(oldKey)) {
                MutableFolder moved = entry.getValue();
                moved.displayName = cleanNew;
                rebuilt.put(newKey, moved);
            } else {
                rebuilt.put(entry.getKey(), entry.getValue());
            }
        }
        foldersByLower.clear();
        foldersByLower.putAll(rebuilt);
        if (collapsedCustomFolders.remove(oldKey)) {
            collapsedCustomFolders.add(newKey);
        }
        dirty = true;
        save();
        return true;
    }

    public synchronized boolean deleteFolder(@Nullable String name) {
        String key = normalizeFolderKey(name);
        if (key.isEmpty() || foldersByLower.remove(key) == null) {
            return false;
        }
        collapsedCustomFolders.remove(key);
        dirty = true;
        save();
        return true;
    }

    public synchronized boolean addItem(@Nullable String folderName, EntryKind kind, @Nullable String id) {
        String key = normalizeFolderKey(folderName);
        String cleanId = id != null ? id.trim() : "";
        if (key.isEmpty() || kind == null || cleanId.isEmpty()) {
            return false;
        }
        MutableFolder folder = foldersByLower.get(key);
        if (folder == null || folder.entries.size() >= MAX_ENTRIES_PER_FOLDER) {
            return false;
        }
        for (FolderEntry existing : folder.entries) {
            if (existing.matches(kind, cleanId)) {
                return false;
            }
        }
        folder.entries.add(new FolderEntry(kind, cleanId));
        dirty = true;
        save();
        return true;
    }

    public synchronized boolean removeItem(@Nullable String folderName, EntryKind kind, @Nullable String id) {
        String key = normalizeFolderKey(folderName);
        String cleanId = id != null ? id.trim() : "";
        if (key.isEmpty() || kind == null || cleanId.isEmpty()) {
            return false;
        }
        MutableFolder folder = foldersByLower.get(key);
        if (folder == null) {
            return false;
        }
        boolean removed = folder.entries.removeIf(e -> e.matches(kind, cleanId));
        if (removed) {
            dirty = true;
            save();
        }
        return removed;
    }

    /**
     * Adds {@code (kind, id)} if absent or removes it if already present.
     *
     * @return {@code true} if the item is now in the folder, {@code false} if it was removed (or folder missing).
     */
    public synchronized boolean toggleItem(@Nullable String folderName, EntryKind kind, @Nullable String id) {
        if (containsItem(folderName, kind, id)) {
            removeItem(folderName, kind, id);
            return false;
        }
        return addItem(folderName, kind, id);
    }

    public synchronized boolean containsItem(@Nullable String folderName, EntryKind kind, @Nullable String id) {
        String key = normalizeFolderKey(folderName);
        if (key.isEmpty() || kind == null || id == null || id.isBlank()) {
            return false;
        }
        MutableFolder folder = foldersByLower.get(key);
        if (folder == null) {
            return false;
        }
        for (FolderEntry entry : folder.entries) {
            if (entry.matches(kind, id)) {
                return true;
            }
        }
        return false;
    }

    public synchronized int countFoldersContaining(EntryKind kind, @Nullable String id) {
        if (kind == null || id == null || id.isBlank()) {
            return 0;
        }
        int count = 0;
        for (MutableFolder folder : foldersByLower.values()) {
            for (FolderEntry entry : folder.entries) {
                if (entry.matches(kind, id)) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    public void saveIfDirty() {
        if (dirty) {
            save();
        }
    }

    public synchronized void save() {
        List<CustomFolder> snapshot = listFolders();
        try {
            Path parent = storageFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tempFile = parent != null
                    ? parent.resolve(storageFile.getFileName().toString() + ".tmp")
                    : Path.of(storageFile.toString() + ".tmp");

            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            JsonArray arr = new JsonArray();
            for (CustomFolder folder : snapshot) {
                JsonObject obj = new JsonObject();
                obj.addProperty("name", folder.name());
                JsonArray itemsArr = new JsonArray();
                for (FolderEntry entry : folder.entries()) {
                    JsonObject itemObj = new JsonObject();
                    itemObj.addProperty("kind", entry.kind().serializedName());
                    itemObj.addProperty("id", entry.id());
                    itemsArr.add(itemObj);
                }
                obj.add("items", itemsArr);
                arr.add(obj);
            }
            root.add("folders", arr);

            JsonObject browserState = new JsonObject();
            browserState.addProperty("lastFilter", lastCatalogFilter);
            JsonObject scrollObj = new JsonObject();
            for (Map.Entry<String, Integer> entry : modelScrollOffsetsByFilter.entrySet()) {
                scrollObj.addProperty(entry.getKey(), Math.max(0, entry.getValue()));
            }
            browserState.add("scrollByFilter", scrollObj);
            browserState.addProperty("hasSavedExpandedGroups", hasSavedExpandedGroups);
            JsonArray expArr = new JsonArray();
            for (String g : expandedGroups) {
                expArr.add(g);
            }
            browserState.add("expandedGroups", expArr);
            JsonArray colCustomArr = new JsonArray();
            for (String c : collapsedCustomFolders) {
                colCustomArr.add(c);
            }
            browserState.add("collapsedCustomFolders", colCustomArr);
            root.add("browserState", browserState);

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
            LOGGER.warn("Failed to save custom folders to {}: {}", storageFile, ex.getMessage());
        }
    }

    public synchronized void reload() {
        foldersByLower.clear();
        modelScrollOffsetsByFilter.clear();
        expandedGroups.clear();
        collapsedCustomFolders.clear();
        lastCatalogFilter = "ALL";
        hasSavedExpandedGroups = false;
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
            JsonElement foldersEl = root.get("folders");
            if (foldersEl != null && foldersEl.isJsonArray()) {
                for (JsonElement el : foldersEl.getAsJsonArray()) {
                    if (foldersByLower.size() >= MAX_FOLDERS) {
                        break;
                    }
                    if (el == null || !el.isJsonObject()) {
                        continue;
                    }
                    JsonObject obj = el.getAsJsonObject();
                    String name = sanitizeFolderName(readString(obj, "name", ""));
                    String key = name.toLowerCase(Locale.ROOT);
                    if (key.isEmpty() || foldersByLower.containsKey(key)) {
                        continue;
                    }
                    MutableFolder folder = new MutableFolder(name);
                    JsonElement itemsEl = obj.get("items");
                    if (itemsEl != null && itemsEl.isJsonArray()) {
                        Map<String, FolderEntry> dedup = new LinkedHashMap<>();
                        for (JsonElement itemEl : itemsEl.getAsJsonArray()) {
                            if (dedup.size() >= MAX_ENTRIES_PER_FOLDER) {
                                break;
                            }
                            if (itemEl == null || !itemEl.isJsonObject()) {
                                continue;
                            }
                            JsonObject itemObj = itemEl.getAsJsonObject();
                            EntryKind kind = EntryKind.fromName(readString(itemObj, "kind", "model"));
                            String id = readString(itemObj, "id", "").trim();
                            if (id.isEmpty()) {
                                continue;
                            }
                            FolderEntry entry = new FolderEntry(kind, id);
                            dedup.putIfAbsent(entry.normalizedKey(), entry);
                        }
                        folder.entries.addAll(dedup.values());
                    }
                    foldersByLower.put(key, folder);
                }
            }

            JsonElement browserEl = root.get("browserState");
            if (browserEl != null && browserEl.isJsonObject()) {
                JsonObject browser = browserEl.getAsJsonObject();
                lastCatalogFilter = normalizeFilterKey(readString(browser, "lastFilter", "ALL"));

                JsonElement scrollEl = browser.get("scrollByFilter");
                if (scrollEl != null && scrollEl.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : scrollEl.getAsJsonObject().entrySet()) {
                        JsonElement val = e.getValue();
                        if (val != null && val.isJsonPrimitive() && val.getAsJsonPrimitive().isNumber()) {
                            int offset = Math.max(0, val.getAsInt());
                            modelScrollOffsetsByFilter.put(normalizeFilterKey(e.getKey()), offset);
                        }
                    }
                }

                JsonElement hasSavedEl = browser.get("hasSavedExpandedGroups");
                if (hasSavedEl != null && hasSavedEl.isJsonPrimitive() && hasSavedEl.getAsJsonPrimitive().isBoolean()) {
                    hasSavedExpandedGroups = hasSavedEl.getAsBoolean();
                }

                JsonElement expEl = browser.get("expandedGroups");
                if (expEl != null && expEl.isJsonArray()) {
                    for (JsonElement item : expEl.getAsJsonArray()) {
                        if (expandedGroups.size() >= MAX_SAVED_EXPANDED_GROUPS) {
                            break;
                        }
                        if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                            String g = item.getAsString().trim();
                            if (!g.isEmpty()) {
                                expandedGroups.add(g);
                            }
                        }
                    }
                }

                JsonElement colEl = browser.get("collapsedCustomFolders");
                if (colEl != null && colEl.isJsonArray()) {
                    for (JsonElement item : colEl.getAsJsonArray()) {
                        if (collapsedCustomFolders.size() >= MAX_FOLDERS) {
                            break;
                        }
                        if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                            String key = normalizeFolderKey(item.getAsString());
                            if (!key.isEmpty()) {
                                collapsedCustomFolders.add(key);
                            }
                        }
                    }
                }
            }
        } catch (IOException | JsonSyntaxException | IllegalStateException ex) {
            LOGGER.warn("Failed to load custom folders from {}: {}", storageFile, ex.getMessage());
        }
    }

    private static String readString(JsonObject obj, String field, String fallback) {
        JsonElement el = obj.get(field);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return el.getAsString();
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
