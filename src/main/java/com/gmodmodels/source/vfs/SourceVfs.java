package com.gmodmodels.source.vfs;

import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.common.emote.WosDynaBaseParser;
import com.gmodmodels.source.builtin.BuiltinPhysicsPropsGenerator;
import com.gmodmodels.source.builtin.BuiltinTestModelGenerator;
import com.gmodmodels.source.gma.GmaArchive;
import com.gmodmodels.source.gma.WorkshopBinExtractor;
import com.gmodmodels.source.vpk.SteamSourceLocator;
import com.gmodmodels.source.vpk.VpkArchive;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Case-insensitive, {@code /}-normalized Virtual File System for Source Engine assets.
 *
 * <p>Mounts:
 * <ul>
 *   <li>Built-in virtual addon ({@code builtin:gmod_test_dummy})</li>
 *   <li>Loose {@code models/} and {@code materials/} directly inside {@code <gameDir>/gmod_models/}</li>
 *   <li>Extracted addon subfolders ({@code <gameDir>/gmod_models/<addon>/models/...})</li>
 *   <li>GMAD {@code .gma} archives discovered anywhere under {@code <gameDir>/gmod_models/}</li>
 * </ul>
 */
public final class SourceVfs {
    private static final Logger LOGGER = LoggerFactory.getLogger(SourceVfs.class);
    public static final String BUILTIN_MODEL_ID = "builtin:gmod_test_dummy";
    public static final String BUILTIN_MDL_PATH = "models/builtin/gmod_test_dummy.mdl";
    public static final String BUILTIN_BALL_ID = "builtin:physics_ball";
    public static final String BUILTIN_BALL_MDL_PATH = "models/builtin/physics_ball.mdl";
    public static final String BUILTIN_DICE_ID = "builtin:physics_dice";
    public static final String BUILTIN_DICE_MDL_PATH = "models/builtin/physics_dice.mdl";
    public static final String BUILTIN_BARREL_ID = "builtin:physics_barrel";
    public static final String BUILTIN_BARREL_MDL_PATH = "models/builtin/physics_barrel.mdl";
    public static final int BUILTIN_MODEL_COUNT = 4;
    private static final String FOLDER_NAME = "gmod_models";
    private static final Pattern NUMBERED_VPK_CHUNK = Pattern.compile(".*_\\d{3}\\.vpk$", Pattern.CASE_INSENSITIVE);
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT)
            .contains("win");

    private static final String README_TEXT = """
            GMod Models - Source Engine Asset Folder
            ========================================

            Place your Garry's Mod Source Engine models here using any of these layouts:

            1. Extracted Addon Folder (Recommended):
               gmod_models/<addon_name>/models/...
               gmod_models/<addon_name>/materials/...

            2. Loose Files:
               gmod_models/models/...
               gmod_models/materials/...

            3. Garry's Mod Addon Archives (.gma):
               gmod_models/<addon_name>.gma

            Supported formats:
              - StudioMDL v44-v49 (.mdl, .vvd, .dx90.vtx / .dx80.vtx / .vtx)
              - Valve Materials (.vmt) and Valve Textures (.vtf v7.1-v7.5)
              - GMAD Addon Archives (.gma v1-v3)

            After adding files, click "Reload Models" in the GMod Models screen (default key: G)
            or run /gmodmodel reload in-game.
            """;

    /**
     * A resolved model entry associating a canonical {@link SourceModelDescriptor} with the
     * {@link Mount} where its {@code .mdl} resides and its normalized virtual path.
     */
    public record ModelEntry(
            SourceModelDescriptor descriptor,
            Mount primaryMount,
            String mdlVirtualPath
    ) {
    }

    /**
     * Parsed metadata from a {@link GmaArchive} header (including optional JSON {@code type}/{@code tags}).
     */
    public record GmaHeaderInfo(
            String name,
            String description,
            String author,
            int addonVersion,
            String addonType,
            List<String> tags
    ) {
        public GmaHeaderInfo {
            name = name != null ? name : "";
            description = description != null ? description : "";
            author = author != null ? author : "";
            addonType = addonType != null ? addonType : "";
            tags = tags != null ? List.copyOf(tags) : List.of();
        }
    }

    public sealed interface Mount permits VirtualMapMount, DirectoryMount, GmaMount, VpkMount {
        String label();

        boolean exists(String normalizedLowerPath);

        byte @Nullable [] read(String normalizedLowerPath) throws IOException;

        List<String> listMdlPaths();

        List<String> listPaths();

        default List<String> listPathsWithSuffix(String suffix) {
            if (suffix == null || suffix.isEmpty()) {
                return listPaths();
            }
            String lowerSuffix = suffix.toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String path : listPaths()) {
                if (path.endsWith(lowerSuffix)) {
                    out.add(path);
                }
            }
            return List.copyOf(out);
        }
    }

    public record VirtualMapMount(
            String label,
            Map<String, byte[]> filesLower
    ) implements Mount {
        @Override
        public boolean exists(String normalizedLowerPath) {
            return filesLower.containsKey(normalizedLowerPath);
        }

        @Override
        public byte @Nullable [] read(String normalizedLowerPath) {
            return filesLower.get(normalizedLowerPath);
        }

        @Override
        public List<String> listMdlPaths() {
            List<String> result = new ArrayList<>();
            for (String key : filesLower.keySet()) {
                if (key.endsWith(".mdl")) {
                    result.add(key);
                }
            }
            return result;
        }

        @Override
        public List<String> listPaths() {
            return List.copyOf(filesLower.keySet());
        }
    }

    public record DirectoryMount(
            String label,
            Path rootDir,
            Map<String, Path> filesLower
    ) implements Mount {
        @Override
        public boolean exists(String normalizedLowerPath) {
            return filesLower.containsKey(normalizedLowerPath);
        }

        @Override
        public byte @Nullable [] read(String normalizedLowerPath) throws IOException {
            Path target = filesLower.get(normalizedLowerPath);
            if (target == null || !Files.isRegularFile(target)) {
                return null;
            }
            return Files.readAllBytes(target);
        }

        @Override
        public List<String> listMdlPaths() {
            List<String> result = new ArrayList<>();
            for (String key : filesLower.keySet()) {
                if (key.endsWith(".mdl")) {
                    result.add(key);
                }
            }
            return result;
        }

        @Override
        public List<String> listPaths() {
            return List.copyOf(filesLower.keySet());
        }
    }

    public record GmaMount(
            String label,
            GmaArchive archive
    ) implements Mount {
        @Override
        public boolean exists(String normalizedLowerPath) {
            return archive.contains(normalizedLowerPath);
        }

        @Override
        public byte @Nullable [] read(String normalizedLowerPath) throws IOException {
            GmaArchive.Entry entry = archive.findEntry(normalizedLowerPath);
            return entry != null ? archive.readEntry(entry) : null;
        }

        @Override
        public List<String> listMdlPaths() {
            List<String> result = new ArrayList<>();
            for (GmaArchive.Entry entry : archive.entries()) {
                String lower = entry.path().toLowerCase(Locale.ROOT);
                if (lower.endsWith(".mdl")) {
                    result.add(lower);
                }
            }
            return result;
        }

        @Override
        public List<String> listPaths() {
            List<String> result = new ArrayList<>(archive.entries().size());
            for (GmaArchive.Entry entry : archive.entries()) {
                String lower = normalize(entry.path());
                if (!lower.isEmpty()) {
                    result.add(lower);
                }
            }
            return List.copyOf(result);
        }
    }

    public record VpkMount(
            String label,
            VpkArchive archive,
            boolean exposeModels
    ) implements Mount {
        @Override
        public boolean exists(String normalizedLowerPath) {
            return archive.contains(normalizedLowerPath);
        }

        @Override
        public byte @Nullable [] read(String normalizedLowerPath) throws IOException {
            VpkArchive.Entry entry = archive.findEntry(normalizedLowerPath);
            return entry != null ? archive.readEntry(entry) : null;
        }

        @Override
        public List<String> listMdlPaths() {
            return exposeModels ? archive.listMdlPaths() : List.of();
        }

        @Override
        public List<String> listPaths() {
            return exposeModels ? List.copyOf(archive.listMdlPaths()) : List.of();
        }
    }

    private final Path modelsDirectory;
    private final boolean autoMountSteam;
    private final List<Path> extraAssetVpks;
    private volatile List<Mount> mounts = List.of();
    private volatile Map<String, ModelEntry> modelsById = Map.of();
    private volatile Map<String, ModelEntry> modelsByPath = Map.of();
    private volatile List<SourceModelDescriptor> descriptors = List.of();

    public SourceVfs() {
        this(resolveDefaultGamePath().resolve(FOLDER_NAME), true, List.of());
    }

    public SourceVfs(Path modelsDirectory) {
        this(modelsDirectory, false, List.of());
    }

    public SourceVfs(Path modelsDirectory, boolean autoMountSteam) {
        this(modelsDirectory, autoMountSteam, List.of());
    }

    public SourceVfs(Path modelsDirectory, boolean autoMountSteam, @Nullable List<Path> extraAssetVpks) {
        this.modelsDirectory = modelsDirectory.toAbsolutePath().normalize();
        this.autoMountSteam = autoMountSteam;
        this.extraAssetVpks = extraAssetVpks != null ? List.copyOf(extraAssetVpks) : List.of();
        rescan();
    }

    public static Path resolveDefaultGamePath() {
        try {
            Class<?> fmlLoader = Class.forName("net.neoforged.fml.loading.FMLLoader");
            Object pathObj = fmlLoader.getMethod("getGamePath").invoke(null);
            if (pathObj instanceof Path gamePath) {
                return gamePath;
            }
        } catch (Throwable ignored) {
            // Unit tests or standalone execution without FML bootstrap fall back to "."
        }
        return Path.of(".");
    }

    public Path getModelsDirectory() {
        return modelsDirectory;
    }

    /**
     * Computes a fast, deterministic fingerprint of entries in {@link #getModelsDirectory()}
     * ({@code name:size:mtime} for top-level {@code .gma}/{@code .vpk} files and folders, plus
     * direct {@code .gma}/{@code .vpk} archives inside immediate subfolders) using metadata only
     * (zero file content reads).
     */
    public String computeModelsDirectoryFingerprint() {
        if (!Files.isDirectory(modelsDirectory)) {
            return "missing";
        }
        List<Path> directEntries;
        try (Stream<Path> stream = Files.list(modelsDirectory)) {
            directEntries = stream
                    .sorted(Comparator.comparing(
                            p -> p.getFileName() != null ? p.getFileName().toString() : "",
                            String.CASE_INSENSITIVE_ORDER
                    ))
                    .toList();
        } catch (IOException e) {
            return "error:" + e.getClass().getSimpleName();
        }

        StringBuilder sb = new StringBuilder(256);
        for (Path child : directEntries) {
            Path fileNamePath = child.getFileName();
            if (fileNamePath == null) {
                continue;
            }
            String name = fileNamePath.toString();
            if (name.equalsIgnoreCase("README.txt")) {
                continue;
            }
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(child, BasicFileAttributes.class);
            } catch (IOException e) {
                continue;
            }
            long mtime = attrs.lastModifiedTime().toMillis();
            if (attrs.isDirectory()) {
                sb.append("D|").append(name).append('|').append(mtime).append('\n');
                try (Stream<Path> sub = Files.list(child)) {
                    List<Path> subArchives = sub
                            .filter(p -> {
                                Path fn = p.getFileName();
                                if (fn == null) {
                                    return false;
                                }
                                String lower = fn.toString().toLowerCase(Locale.ROOT);
                                return lower.endsWith(".gma") || lower.endsWith(".bin") || lower.endsWith(".vpk");
                            })
                            .sorted(Comparator.comparing(
                                    p -> p.getFileName().toString(),
                                    String.CASE_INSENSITIVE_ORDER
                            ))
                            .toList();
                    for (Path archive : subArchives) {
                        try {
                            BasicFileAttributes subAttrs = Files.readAttributes(archive, BasicFileAttributes.class);
                            if (subAttrs.isRegularFile()) {
                                sb.append("F|")
                                        .append(name).append('/').append(archive.getFileName().toString())
                                        .append('|').append(subAttrs.size())
                                        .append('|').append(subAttrs.lastModifiedTime().toMillis())
                                        .append('\n');
                            }
                        } catch (IOException ignored) {
                        }
                    }
                } catch (IOException ignored) {
                }
            } else if (attrs.isRegularFile()) {
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".gma") || lower.endsWith(".bin") || lower.endsWith(".vpk")) {
                    sb.append("F|").append(name).append('|').append(attrs.size()).append('|').append(mtime).append('\n');
                }
            }
        }
        return sb.toString();
    }

    public synchronized void rescan() {
        ensureModelsDirectory();

        List<Mount> newMounts = new ArrayList<>();
        // 1. Built-in virtual addon mount
        Map<String, byte[]> builtinFiles = BuiltinTestModelGenerator.generateBundle();
        Map<String, byte[]> propFiles = BuiltinPhysicsPropsGenerator.generateBundle();
        Map<String, byte[]> lowerBuiltin = new LinkedHashMap<>(builtinFiles.size() + propFiles.size());
        for (Map.Entry<String, byte[]> e : builtinFiles.entrySet()) {
            lowerBuiltin.put(normalize(e.getKey()), e.getValue());
        }
        for (Map.Entry<String, byte[]> e : propFiles.entrySet()) {
            lowerBuiltin.put(normalize(e.getKey()), e.getValue());
        }
        VirtualMapMount builtinMount = new VirtualMapMount("Builtin", lowerBuiltin);
        newMounts.add(builtinMount);

        // 2. Loose models/ & materials/ directly under gmod_models/
        Mount looseMount = scanLooseDirectory(modelsDirectory);
        if (looseMount != null) {
            newMounts.add(looseMount);
        }

        // 3. Extracted addon subfolders, .gma archives, and user .vpk archives
        scanExternalDirectory(modelsDirectory, newMounts);

        // 4. Asset-only VPKs (explicit extra VPKs + optional local Steam Garry's Mod / Source VPKs)
        mountAssetVpks(newMounts);

        // Build model index
        Map<String, ModelEntry> byId = new LinkedHashMap<>();
        Map<String, ModelEntry> byPath = new LinkedHashMap<>();
        List<SourceModelDescriptor> descList = new ArrayList<>();

        // Always list built-in model first
        SourceModelDescriptor builtinDesc = new SourceModelDescriptor(
                BUILTIN_MODEL_ID,
                "GMod Test Dummy",
                "Builtin",
                true
        );
        ModelEntry builtinEntry = new ModelEntry(builtinDesc, builtinMount, BUILTIN_MDL_PATH);
        byId.put(BUILTIN_MODEL_ID.toLowerCase(Locale.ROOT), builtinEntry);
        byPath.put(BUILTIN_MDL_PATH, builtinEntry);
        descList.add(builtinDesc);

        List<ModelEntry> externalEntries = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        seenIds.add(BUILTIN_MODEL_ID.toLowerCase(Locale.ROOT));
        registerBuiltinProp(byId, byPath, descList, seenIds, builtinMount,
                BUILTIN_BALL_ID, "Physics Ball", BUILTIN_BALL_MDL_PATH);
        registerBuiltinProp(byId, byPath, descList, seenIds, builtinMount,
                BUILTIN_DICE_ID, "Physics Dice", BUILTIN_DICE_MDL_PATH);
        registerBuiltinProp(byId, byPath, descList, seenIds, builtinMount,
                BUILTIN_BARREL_ID, "Physics Barrel", BUILTIN_BARREL_MDL_PATH);

        for (Mount mount : newMounts) {
            if (mount == builtinMount) {
                continue;
            }
            for (String mdlPath : mount.listMdlPaths()) {
                if (!isRenderableMdl(mount, mdlPath)) {
                    continue;
                }
                String baseId = buildCanonicalModelId(mount.label(), mdlPath);
                String uniqueId = baseId;
                int suffix = 2;
                while (seenIds.contains(uniqueId.toLowerCase(Locale.ROOT))) {
                    uniqueId = baseId + "_" + suffix++;
                }
                seenIds.add(uniqueId.toLowerCase(Locale.ROOT));

                String displayName = deriveDisplayName(mdlPath);
                SourceModelDescriptor desc = new SourceModelDescriptor(
                        uniqueId,
                        displayName,
                        mount.label(),
                        false
                );
                ModelEntry entry = new ModelEntry(desc, mount, mdlPath);
                externalEntries.add(entry);
                byId.put(uniqueId.toLowerCase(Locale.ROOT), entry);
                byPath.putIfAbsent(mdlPath, entry);
            }
        }

        externalEntries.sort(Comparator.comparing(e -> e.descriptor().displayName(), String.CASE_INSENSITIVE_ORDER));
        for (ModelEntry entry : externalEntries) {
            descList.add(entry.descriptor());
        }

        this.mounts = List.copyOf(newMounts);
        this.modelsById = Collections.unmodifiableMap(byId);
        this.modelsByPath = Collections.unmodifiableMap(byPath);
        this.descriptors = List.copyOf(descList);
    }

    public List<SourceModelDescriptor> listModels() {
        return descriptors;
    }

    /**
     * Returns an unmodifiable snapshot of all currently active mounts.
     */
    public List<Mount> listMounts() {
        return mounts;
    }

    /**
     * Lists all normalized virtual paths across all active mounts ending with {@code suffix}
     * (case-insensitive). Unlike {@link #listModels()}, this includes non-renderable assets
     * such as animation-only emote {@code .mdl}/{@code .ani} files, {@code .lua}, {@code .png}, and audio.
     */
    public List<String> listAllPathsWithSuffix(@Nullable String suffix) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Mount mount : mounts) {
            result.addAll(mount.listPathsWithSuffix(suffix));
        }
        return List.copyOf(result);
    }

    /**
     * Reads raw bytes for a virtual path across active mounts (case-insensitive, {@code /}-normalized,
     * stripping any leading slashes).
     */
    public byte @Nullable [] readBytesByVirtualPath(@Nullable String virtualPath) {
        if (virtualPath == null || virtualPath.isBlank()) {
            return null;
        }
        return readBytes(virtualPath, null);
    }

    /**
     * Dynamically mounts a {@code .gma} archive directly into this VFS (useful for integration tests
     * and dynamic external mounts) without requiring it to be copied into {@link #getModelsDirectory()}.
     */
    public synchronized GmaMount mountGma(Path gmaPath) throws IOException {
        GmaArchive archive = GmaArchive.open(gmaPath);
        Set<String> usedLabelsLower = new HashSet<>();
        for (Mount m : mounts) {
            usedLabelsLower.add(m.label().toLowerCase(Locale.ROOT));
        }
        String fileStem = stripExtension(gmaPath.getFileName().toString());
        String label = disambiguateLabel(archive.name(), fileStem, usedLabelsLower);
        GmaMount gmaMount = new GmaMount(label, archive);

        List<Mount> updatedMounts = new ArrayList<>(mounts.size() + 1);
        updatedMounts.addAll(mounts);
        updatedMounts.add(gmaMount);

        Map<String, ModelEntry> byId = new LinkedHashMap<>(modelsById);
        Map<String, ModelEntry> byPath = new LinkedHashMap<>(modelsByPath);
        List<SourceModelDescriptor> descList = new ArrayList<>(descriptors);
        Set<String> seenIds = new LinkedHashSet<>(byId.keySet());

        List<ModelEntry> addedEntries = new ArrayList<>();
        for (String mdlPath : gmaMount.listMdlPaths()) {
            if (!isRenderableMdl(gmaMount, mdlPath)) {
                continue;
            }
            String baseId = buildCanonicalModelId(gmaMount.label(), mdlPath);
            String uniqueId = baseId;
            int suffix = 2;
            while (seenIds.contains(uniqueId.toLowerCase(Locale.ROOT))) {
                uniqueId = baseId + "_" + suffix++;
            }
            seenIds.add(uniqueId.toLowerCase(Locale.ROOT));

            String displayName = deriveDisplayName(mdlPath);
            SourceModelDescriptor desc = new SourceModelDescriptor(
                    uniqueId,
                    displayName,
                    gmaMount.label(),
                    false
            );
            ModelEntry entry = new ModelEntry(desc, gmaMount, mdlPath);
            addedEntries.add(entry);
            byId.put(uniqueId.toLowerCase(Locale.ROOT), entry);
            byPath.putIfAbsent(mdlPath, entry);
        }

        addedEntries.sort(Comparator.comparing(e -> e.descriptor().displayName(), String.CASE_INSENSITIVE_ORDER));
        for (ModelEntry entry : addedEntries) {
            descList.add(entry.descriptor());
        }

        this.mounts = List.copyOf(updatedMounts);
        this.modelsById = Collections.unmodifiableMap(byId);
        this.modelsByPath = Collections.unmodifiableMap(byPath);
        this.descriptors = List.copyOf(descList);
        return gmaMount;
    }

    public @Nullable ModelEntry findModel(String modelIdOrPath) {
        if (modelIdOrPath == null || modelIdOrPath.isBlank()) {
            return null;
        }
        String trimmed = modelIdOrPath.trim();
        String lowerId = trimmed.toLowerCase(Locale.ROOT);
        ModelEntry direct = modelsById.get(lowerId);
        if (direct != null) {
            return direct;
        }
        if (lowerId.equals("builtin/gmod_test_dummy") || lowerId.equals("builtin/gmod_test_dummy.mdl")) {
            return modelsById.get(BUILTIN_MODEL_ID);
        }
        String normPath = normalize(trimmed);
        if (!normPath.endsWith(".mdl")) {
            ModelEntry withExt = modelsByPath.get(normPath + ".mdl");
            if (withExt != null) {
                return withExt;
            }
            if (!normPath.startsWith("models/")) {
                withExt = modelsByPath.get("models/" + normPath + ".mdl");
                if (withExt != null) {
                    return withExt;
                }
            }
        } else {
            ModelEntry exactPath = modelsByPath.get(normPath);
            if (exactPath != null) {
                return exactPath;
            }
            if (!normPath.startsWith("models/")) {
                exactPath = modelsByPath.get("models/" + normPath);
                if (exactPath != null) {
                    return exactPath;
                }
            }
        }
        return null;
    }

    public boolean exists(String virtualPath, @Nullable Mount preferredMount) {
        String norm = normalize(virtualPath);
        if (norm.isEmpty()) {
            return false;
        }
        if (preferredMount != null && preferredMount.exists(norm)) {
            return true;
        }
        for (Mount mount : mounts) {
            if (mount != preferredMount && mount.exists(norm)) {
                return true;
            }
        }
        return false;
    }

    public byte @Nullable [] readBytes(String virtualPath, @Nullable Mount preferredMount) {
        String norm = normalize(virtualPath);
        if (norm.isEmpty()) {
            return null;
        }
        if (preferredMount != null && preferredMount.exists(norm)) {
            try {
                byte[] bytes = preferredMount.read(norm);
                if (bytes != null) {
                    return bytes;
                }
            } catch (IOException e) {
                LOGGER.warn("Failed reading '{}' from mount '{}': {}", norm, preferredMount.label(), e.getMessage());
            }
        }
        for (Mount mount : mounts) {
            if (mount == preferredMount) {
                continue;
            }
            if (mount.exists(norm)) {
                try {
                    byte[] bytes = mount.read(norm);
                    if (bytes != null) {
                        return bytes;
                    }
                } catch (IOException e) {
                    LOGGER.warn("Failed reading '{}' from mount '{}': {}", norm, mount.label(), e.getMessage());
                }
            }
        }
        return null;
    }

    /**
     * Resolves the primary {@link Mount} owning {@code modelIdOrPath}, falling back to the first
     * mount containing {@code modelIdOrPath} as a virtual file path.
     */
    public @Nullable Mount findMountForPath(@Nullable String modelIdOrPath) {
        if (modelIdOrPath == null || modelIdOrPath.isBlank()) {
            return null;
        }
        ModelEntry entry = findModel(modelIdOrPath);
        if (entry != null) {
            return entry.primaryMount();
        }
        String norm = normalize(modelIdOrPath);
        if (norm.isEmpty()) {
            return null;
        }
        for (Mount mount : mounts) {
            if (mount.exists(norm)) {
                return mount;
            }
        }
        return null;
    }

    /**
     * Returns the normalized virtual {@code .mdl} path for {@code modelIdOrPath}, or {@code null}.
     */
    public @Nullable String findMdlVirtualPath(@Nullable String modelIdOrPath) {
        ModelEntry entry = findModel(modelIdOrPath);
        return entry != null ? entry.mdlVirtualPath() : null;
    }

    /**
     * Lists all discovered models that belong to the same {@link Mount} as {@code modelIdOrPath}.
     */
    public List<SourceModelDescriptor> listModelsInSameMount(@Nullable String modelIdOrPath) {
        Mount mount = findMountForPath(modelIdOrPath);
        if (mount == null) {
            return List.of();
        }
        List<SourceModelDescriptor> out = new ArrayList<>();
        for (ModelEntry entry : modelsById.values()) {
            if (entry.primaryMount() == mount) {
                out.add(entry.descriptor());
            }
        }
        return List.copyOf(out);
    }

    /**
     * Lists all normalized virtual paths in the same {@link Mount} as {@code modelIdOrPath}.
     */
    public List<String> listPathsInSameMount(@Nullable String modelIdOrPath) {
        Mount mount = findMountForPath(modelIdOrPath);
        return mount != null ? mount.listPaths() : List.of();
    }

    /**
     * Lists all normalized virtual paths ending with {@code suffix} in the same {@link Mount} as {@code modelIdOrPath}.
     */
    public List<String> listPathsInSameMount(@Nullable String modelIdOrPath, @Nullable String suffix) {
        Mount mount = findMountForPath(modelIdOrPath);
        return mount != null ? mount.listPathsWithSuffix(suffix) : List.of();
    }

    /**
     * Reads {@code virtualPath} preferring the mount that owns {@code modelIdOrPath}, with VFS fallback.
     */
    public byte @Nullable [] readBytesInSameMount(@Nullable String modelIdOrPath, @Nullable String virtualPath) {
        if (virtualPath == null || virtualPath.isBlank()) {
            return null;
        }
        Mount mount = findMountForPath(modelIdOrPath);
        return readBytes(virtualPath, mount);
    }

    /**
     * Reads {@code virtualPath} strictly from {@code mount} without falling back to other mounts.
     */
    public byte @Nullable [] readBytesFromMountOnly(@Nullable Mount mount, @Nullable String virtualPath) {
        if (mount == null || virtualPath == null || virtualPath.isBlank()) {
            return null;
        }
        String norm = normalize(virtualPath);
        if (norm.isEmpty() || !mount.exists(norm)) {
            return null;
        }
        try {
            return mount.read(norm);
        } catch (IOException e) {
            LOGGER.warn("Failed reading '{}' from mount '{}': {}", norm, mount.label(), e.getMessage());
            return null;
        }
    }

    /**
     * Returns parsed GMA archive header info if {@code modelIdOrPath} resides inside a {@link GmaMount}.
     */
    public @Nullable GmaHeaderInfo getGmaHeaderForPath(@Nullable String modelIdOrPath) {
        Mount mount = findMountForPath(modelIdOrPath);
        if (!(mount instanceof GmaMount gmaMount)) {
            return null;
        }
        GmaArchive archive = gmaMount.archive();
        String addonType = "";
        List<String> tags = new ArrayList<>();
        String rawDesc = archive.description();
        if (rawDesc != null && rawDesc.trim().startsWith("{")) {
            try {
                JsonElement el = JsonParser.parseString(rawDesc);
                if (el != null && el.isJsonObject()) {
                    JsonObject obj = el.getAsJsonObject();
                    if (obj.has("type") && obj.get("type").isJsonPrimitive()) {
                        addonType = obj.get("type").getAsString();
                    }
                    if (obj.has("tags") && obj.get("tags").isJsonArray()) {
                        JsonArray arr = obj.getAsJsonArray("tags");
                        for (JsonElement tagEl : arr) {
                            if (tagEl != null && tagEl.isJsonPrimitive()) {
                                String t = tagEl.getAsString();
                                if (!t.isBlank()) {
                                    tags.add(t);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
                // Plain-text GMA description — not JSON
            }
        }
        return new GmaHeaderInfo(
                archive.name(),
                rawDesc,
                archive.author(),
                archive.addonVersion(),
                addonType,
                tags
        );
    }

    public static String normalize(String path) {
        if (path == null) {
            return "";
        }
        String s = path.replace('\\', '/').trim().toLowerCase(Locale.ROOT);
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        while (s.contains("//")) {
            s = s.replace("//", "/");
        }
        return s;
    }

    private void ensureModelsDirectory() {
        try {
            Files.createDirectories(modelsDirectory);
            Path readme = modelsDirectory.resolve("README.txt");
            if (!Files.exists(readme)) {
                Files.writeString(readme, README_TEXT, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not initialize gmod_models directory {}: {}", modelsDirectory, e.getMessage());
        }
    }

    private @Nullable Mount scanLooseDirectory(Path baseDir) {
        Map<String, Path> files = new LinkedHashMap<>();
        for (String rootSub : List.of("models", "materials", "sound", "lua", "data_static")) {
            Path subPath = baseDir.resolve(rootSub);
            if (Files.isDirectory(subPath)) {
                collectFilesIntoMap(baseDir, subPath, files);
            }
        }
        if (files.isEmpty()) {
            return null;
        }
        return new DirectoryMount("gmod_models/", baseDir, Collections.unmodifiableMap(files));
    }

    private void scanExternalDirectory(Path baseDir, List<Mount> outMounts) {
        if (!Files.isDirectory(baseDir)) {
            return;
        }
        List<Path> directEntries;
        try (Stream<Path> stream = Files.list(baseDir)) {
            directEntries = stream.sorted().toList();
        } catch (IOException e) {
            LOGGER.warn("Failed listing {}: {}", baseDir, e.getMessage());
            return;
        }

        Set<String> usedLabelsLower = new HashSet<>();
        usedLabelsLower.add("builtin");
        usedLabelsLower.add("gmod_models/");

        // Extracted addon subfolders directly under gmod_models/<addon> (excluding loose models/ and materials/)
        for (Path child : directEntries) {
            if (Files.isDirectory(child)) {
                String dirName = child.getFileName().toString();
                if (dirName.equalsIgnoreCase("models")
                        || dirName.equalsIgnoreCase("materials")
                        || dirName.equalsIgnoreCase("sound")
                        || dirName.equalsIgnoreCase("lua")
                        || dirName.equalsIgnoreCase("data_static")) {
                    continue;
                }
                Map<String, Path> files = new LinkedHashMap<>();
                collectFilesIntoMap(child, child, files);
                if (!files.isEmpty()) {
                    String label = disambiguateLabel(dirName, dirName, usedLabelsLower);
                    outMounts.add(new DirectoryMount(label, child, Collections.unmodifiableMap(files)));
                }
            }
        }

        // Auto-extract any legacy Workshop .bin archives placed directly under gmod_models/ into sibling .gma files
        extractLegacyBinArchivesInPlace(baseDir);

        // GMA files anywhere under gmod_models/
        List<Path> gmaFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(baseDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gma"))
                    .sorted()
                    .forEach(gmaFiles::add);
        } catch (IOException e) {
            LOGGER.warn("Failed walking {} for .gma files: {}", baseDir, e.getMessage());
        }

        // Rename .gma files inside gmod_models/ to their human-readable GMAD addon names
        gmaFiles = renameGmaFilesToAddonNames(gmaFiles);

        for (Path gmaPath : gmaFiles) {
            try {
                GmaArchive archive = GmaArchive.open(gmaPath);
                String fileStem = stripExtension(gmaPath.getFileName().toString());
                String label = disambiguateLabel(archive.name(), fileStem, usedLabelsLower);
                outMounts.add(new GmaMount(label, archive));
            } catch (IOException e) {
                LOGGER.warn("Failed opening GMA archive {}: {}", gmaPath, e.getMessage());
            }
        }

        // User VPK files anywhere under gmod_models/ (skip numbered chunk files like *_000.vpk)
        List<Path> vpkFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(baseDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> {
                        String lower = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return lower.endsWith(".vpk") && !NUMBERED_VPK_CHUNK.matcher(lower).matches();
                    })
                    .sorted()
                    .forEach(vpkFiles::add);
        } catch (IOException e) {
            LOGGER.warn("Failed walking {} for .vpk files: {}", baseDir, e.getMessage());
        }

        for (Path vpkPath : vpkFiles) {
            try {
                VpkArchive archive = VpkArchive.open(vpkPath, false);
                String fileStem = stripVpkLabel(vpkPath.getFileName().toString());
                String label = disambiguateLabel(fileStem, fileStem, usedLabelsLower);
                outMounts.add(new VpkMount(label, archive, true));
            } catch (IOException e) {
                LOGGER.warn("Failed opening VPK archive {}: {}", vpkPath, e.getMessage());
            }
        }
    }

    private static String disambiguateLabel(
            @Nullable String candidate,
            @Nullable String fallbackFileStem,
            Set<String> usedLabelsLower
    ) {
        String stem = fallbackFileStem != null ? fallbackFileStem.trim() : "";
        String base = (candidate != null && !candidate.isBlank()) ? candidate.trim() : stem;
        if (base.isEmpty()) {
            base = "Addon";
        }
        if (usedLabelsLower.add(base.toLowerCase(Locale.ROOT))) {
            return base;
        }
        if (!stem.isEmpty() && !base.equalsIgnoreCase(stem)) {
            String sanitizedBase = GmaArchive.sanitizeAddonFileName(base);
            String withFile;
            if (isAlreadyDisambiguatedFileName(stem, base)) {
                withFile = stem;
            } else if (sanitizedBase != null && isAlreadyDisambiguatedFileName(stem, sanitizedBase)) {
                String suffixPart = stem.substring(sanitizedBase.length());
                withFile = base + suffixPart;
            } else {
                withFile = base + " (" + stem + ")";
            }
            if (usedLabelsLower.add(withFile.toLowerCase(Locale.ROOT))) {
                return withFile;
            }
            base = withFile;
        }
        int suffix = 2;
        while (true) {
            String numbered = base + " #" + suffix++;
            if (usedLabelsLower.add(numbered.toLowerCase(Locale.ROOT))) {
                return numbered;
            }
        }
    }

    private void mountAssetVpks(List<Mount> outMounts) {
        List<Path> candidates = new ArrayList<>(extraAssetVpks);
        if (autoMountSteam && SteamSourceLocator.isAutoMountEnabled()) {
            candidates.addAll(SteamSourceLocator.discoverBaseVpks());
        }
        if (candidates.isEmpty()) {
            return;
        }

        Set<String> seenKeys = new LinkedHashSet<>();
        int mountedCount = 0;
        for (Path vpkPath : candidates) {
            if (vpkPath == null || !Files.isRegularFile(vpkPath)) {
                continue;
            }
            String key = dedupePathKey(vpkPath);
            if (!seenKeys.add(key)) {
                continue;
            }
            try {
                VpkArchive archive = VpkArchive.open(vpkPath, true);
                String label = "vpk:" + stripVpkLabel(vpkPath.getFileName().toString());
                outMounts.add(new VpkMount(label, archive, false));
                mountedCount++;
            } catch (IOException e) {
                LOGGER.warn("Failed opening asset VPK {}: {}", vpkPath, e.getMessage());
            }
        }
        if (mountedCount > 0) {
            LOGGER.info("Mounted {} asset-only Source VPK archive(s) for shared materials/textures", mountedCount);
        }
    }

    private static String dedupePathKey(Path path) {
        Path norm;
        try {
            norm = path.toRealPath();
        } catch (IOException e) {
            norm = path.toAbsolutePath().normalize();
        }
        return IS_WINDOWS ? norm.toString().toLowerCase(Locale.ROOT) : norm.toString();
    }

    private static void extractLegacyBinArchivesInPlace(Path baseDir) {
        List<Path> binFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(baseDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(WorkshopBinExtractor::isBinFileName)
                    .sorted()
                    .forEach(binFiles::add);
        } catch (IOException e) {
            LOGGER.warn("Failed walking {} for .bin archives: {}", baseDir, e.getMessage());
            return;
        }
        for (Path binPath : binFiles) {
            WorkshopBinExtractor.ProbeResult probe = WorkshopBinExtractor.probeGmaBin(binPath);
            if (probe == null) {
                continue;
            }
            Path fileNamePath = binPath.getFileName();
            if (fileNamePath == null) {
                continue;
            }
            String cleanAddon = GmaArchive.sanitizeAddonFileName(probe.addonName());
            String stem = (cleanAddon != null && !cleanAddon.isBlank())
                    ? cleanAddon
                    : stripExtension(fileNamePath.toString());
            Path siblingGma = binPath.resolveSibling(stem + ".gma");
            boolean alreadyExtracted = false;
            try {
                if (Files.isRegularFile(siblingGma)) {
                    long gmaSize = Files.size(siblingGma);
                    if (probe.uncompressedSizeBytes() > 0L) {
                        alreadyExtracted = (gmaSize == probe.uncompressedSizeBytes());
                    } else {
                        alreadyExtracted = (gmaSize >= 4L
                                && Files.getLastModifiedTime(siblingGma).toMillis() >= Files.getLastModifiedTime(binPath).toMillis());
                    }
                }
            } catch (IOException ignored) {
            }
            if (alreadyExtracted) {
                continue;
            }
            if (Files.exists(siblingGma)) {
                String fallbackStem = stripExtension(fileNamePath.toString());
                if (!fallbackStem.equalsIgnoreCase(stem)) {
                    siblingGma = binPath.resolveSibling(fallbackStem + ".gma");
                    if (Files.isRegularFile(siblingGma)) {
                        try {
                            long gmaSize = Files.size(siblingGma);
                            if ((probe.uncompressedSizeBytes() > 0L && gmaSize == probe.uncompressedSizeBytes())
                                    || (probe.uncompressedSizeBytes() <= 0L && gmaSize >= 4L
                                    && Files.getLastModifiedTime(siblingGma).toMillis() >= Files.getLastModifiedTime(binPath).toMillis())) {
                                continue;
                            }
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            try {
                WorkshopBinExtractor.extractGmaFromBin(binPath, siblingGma);
                LOGGER.info("Extracted GMA from Workshop .bin '{}' -> '{}'", binPath.getFileName(), siblingGma.getFileName());
            } catch (IOException e) {
                LOGGER.warn("Failed extracting GMA from .bin '{}': {}", binPath, e.getMessage());
            }
        }
    }

    /**
     * Renames {@code .gma} files inside {@code gmod_models/} so their filename matches the human-readable
     * GMAD addon display name (with collision disambiguation like {@code AddonName (oldstem).gma}).
     * Idempotent across repeated rescans and strictly non-clobbering.
     */
    private static List<Path> renameGmaFilesToAddonNames(List<Path> gmaFiles) {
        if (gmaFiles.isEmpty()) {
            return gmaFiles;
        }
        Map<Path, Set<String>> occupiedByDir = new LinkedHashMap<>();
        List<String> cleanAddonNames = new ArrayList<>(gmaFiles.size());
        boolean[] keepAsIs = new boolean[gmaFiles.size()];

        // Pass 1: inspect directory entries and mark files already properly named/disambiguated
        for (int i = 0; i < gmaFiles.size(); i++) {
            Path gmaPath = gmaFiles.get(i);
            Path parent = gmaPath.getParent();
            Path fn = gmaPath.getFileName();
            if (parent == null || fn == null) {
                cleanAddonNames.add(null);
                keepAsIs[i] = true;
                continue;
            }
            Set<String> occupied = occupiedByDir.computeIfAbsent(parent, SourceVfs::listDirFileNamesLower);
            String cleanName = GmaArchive.sanitizeAddonFileName(GmaArchive.readAddonName(gmaPath));
            cleanAddonNames.add(cleanName);
            if (cleanName == null) {
                keepAsIs[i] = true;
                continue;
            }
            String curStem = stripExtension(fn.toString());
            if (curStem.equalsIgnoreCase(cleanName)) {
                keepAsIs[i] = true;
            } else if (isAlreadyDisambiguatedFileName(curStem, cleanName)
                    && occupied.contains((cleanName + ".gma").toLowerCase(Locale.ROOT))) {
                keepAsIs[i] = true;
            }
        }

        // Pass 2: rename remaining files without overwriting any existing file
        List<Path> resolved = new ArrayList<>(gmaFiles.size());
        for (int i = 0; i < gmaFiles.size(); i++) {
            Path gmaPath = gmaFiles.get(i);
            String cleanName = cleanAddonNames.get(i);
            if (keepAsIs[i] || cleanName == null) {
                resolved.add(gmaPath);
                continue;
            }
            Path parent = gmaPath.getParent();
            Path fn = gmaPath.getFileName();
            if (parent == null || fn == null) {
                resolved.add(gmaPath);
                continue;
            }
            Set<String> occupied = occupiedByDir.computeIfAbsent(parent, SourceVfs::listDirFileNamesLower);
            String curFileName = fn.toString();
            String curStem = stripExtension(curFileName);

            // Re-check in case an earlier rename claimed cleanName.gma
            if (isAlreadyDisambiguatedFileName(curStem, cleanName)
                    && occupied.contains((cleanName + ".gma").toLowerCase(Locale.ROOT))) {
                resolved.add(gmaPath);
                continue;
            }

            String targetName = allocateAddonGmaFileName(cleanName, curStem, occupied);
            if (targetName.equalsIgnoreCase(curFileName)) {
                resolved.add(gmaPath);
                continue;
            }

            Path targetPath = parent.resolve(targetName);
            if (Files.exists(targetPath)) {
                occupied.add(targetName.toLowerCase(Locale.ROOT));
                resolved.add(gmaPath);
                continue;
            }

            try {
                Files.move(gmaPath, targetPath);
                occupied.remove(curFileName.toLowerCase(Locale.ROOT));
                occupied.add(targetName.toLowerCase(Locale.ROOT));
                LOGGER.info("Renamed GMA '{}' -> '{}'", curFileName, targetName);
                resolved.add(targetPath);
            } catch (IOException e) {
                LOGGER.warn("Could not rename GMA '{}' to '{}': {}", curFileName, targetName, e.getMessage());
                resolved.add(gmaPath);
            }
        }
        resolved.sort(Comparator
                .comparing((Path p) -> p.getParent() != null ? p.getParent().toString() : "", String.CASE_INSENSITIVE_ORDER)
                .thenComparing(p -> p.getFileName() != null ? stripExtension(p.getFileName().toString()) : "", String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Comparator.naturalOrder()));
        return resolved;
    }

    private static Set<String> listDirFileNamesLower(Path dir) {
        Set<String> names = new HashSet<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.forEach(p -> {
                Path fn = p.getFileName();
                if (fn != null) {
                    names.add(fn.toString().toLowerCase(Locale.ROOT));
                }
            });
        } catch (IOException ignored) {
        }
        return names;
    }

    private static boolean isAlreadyDisambiguatedFileName(String curStem, String cleanAddonName) {
        String prefix = cleanAddonName + " (";
        return curStem.length() > prefix.length() + 1
                && curStem.regionMatches(true, 0, prefix, 0, prefix.length())
                && curStem.endsWith(")");
    }

    private static String allocateAddonGmaFileName(String cleanAddonName, String curStem, Set<String> occupiedLower) {
        String primary = cleanAddonName + ".gma";
        if (!occupiedLower.contains(primary.toLowerCase(Locale.ROOT))) {
            return primary;
        }
        String cleanStem = GmaArchive.sanitizeAddonFileName(curStem);
        if (cleanStem != null
                && !cleanStem.isEmpty()
                && !cleanStem.equalsIgnoreCase(cleanAddonName)
                && !isAlreadyDisambiguatedFileName(cleanStem, cleanAddonName)) {
            String withStem = cleanAddonName + " (" + cleanStem + ").gma";
            if (withStem.length() <= 155 && !occupiedLower.contains(withStem.toLowerCase(Locale.ROOT))) {
                return withStem;
            }
        }
        int suffix = 2;
        while (true) {
            String candidate = cleanAddonName + " (" + suffix++ + ").gma";
            if (!occupiedLower.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
    }

    private static String stripVpkLabel(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith("_dir.vpk")) {
            return fileName.substring(0, fileName.length() - "_dir.vpk".length());
        }
        return stripExtension(fileName);
    }

    private void collectFilesIntoMap(Path rootForRelative, Path walkRoot, Map<String, Path> out) {
        try (Stream<Path> walk = Files.walk(walkRoot)) {
            walk.filter(Files::isRegularFile).forEach(file -> {
                String rel = normalize(rootForRelative.relativize(file).toString());
                if (!rel.isEmpty() && !rel.endsWith(".gma") && !rel.endsWith(".bin") && !rel.endsWith(".vpk")) {
                    out.putIfAbsent(rel, file);
                }
            });
        } catch (IOException e) {
            LOGGER.warn("Failed scanning {}: {}", walkRoot, e.getMessage());
        }
    }

    private static boolean isRenderableMdl(Mount mount, String mdlPath) {
        String lower = mdlPath.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".mdl")) {
            return false;
        }
        // Exclude wOS DynaBase pointer stubs and relocated stock locomotion MDLs (2916561591)
        if (WosDynaBaseParser.isDynaBaseStubOrStockMdl(lower)) {
            return false;
        }
        // Exclude known animation-only player emote packs & ActMod dummy ragdolls from Playermodel/Prop pickers
        if (lower.startsWith("models/player/ani_am4/")
                || lower.startsWith("models/player/hdl_fortnitehelixemotes/")) {
            return false;
        }
        String fileName = lower.substring(lower.lastIndexOf('/') + 1);
        if (fileName.equals("d1anim_f.mdl")
                || fileName.equals("d1anim_m.mdl")
                || fileName.endsWith("_anm.mdl")
                || fileName.endsWith("_anims.mdl")
                || fileName.endsWith("_animations.mdl")
                || fileName.endsWith("_gestures.mdl")
                || fileName.endsWith("_postures.mdl")
                || fileName.endsWith("_physics.mdl")
                || fileName.endsWith("_shared.mdl")
                || fileName.contains("c_arms")
                || fileName.startsWith("v_hands")) {
            return false;
        }

        String base = lower.substring(0, lower.length() - 4);
        if (!mount.exists(base + ".vvd")) {
            return false;
        }

        // Verify the MDL header actually has bodyparts (> 0) and is IDST v44-v49
        try {
            byte[] data = mount.read(lower);
            if (data == null || data.length < 248) {
                return false;
            }
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int id = buf.getInt(0);
            int version = buf.getInt(4);
            int numBodyparts = buf.getInt(232);
            return id == 0x54534449 && version >= 44 && version <= 49 && numBodyparts > 0;
        } catch (IOException e) {
            return false;
        }
    }

    private static String buildCanonicalModelId(String mountLabel, String mdlPath) {
        String cleanLabel = mountLabel.replace('\\', '/')
                .replaceAll("[^a-zA-Z0-9_.-]+", "_")
                .replaceAll("^_+|_+$", "")
                .toLowerCase(Locale.ROOT);
        if (cleanLabel.isEmpty()) {
            cleanLabel = "addon";
        }
        String stripped = mdlPath;
        if (stripped.startsWith("models/")) {
            stripped = stripped.substring("models/".length());
        }
        if (stripped.endsWith(".mdl")) {
            stripped = stripped.substring(0, stripped.length() - 4);
        }
        if (cleanLabel.equals("gmod_models")) {
            return "custom/" + stripped;
        }
        return cleanLabel + "/" + stripped;
    }

    private static String deriveDisplayName(String mdlPath) {
        String file = mdlPath;
        int slash = file.lastIndexOf('/');
        if (slash >= 0) {
            file = file.substring(slash + 1);
        }
        if (file.endsWith(".mdl")) {
            file = file.substring(0, file.length() - 4);
        }
        String[] parts = file.split("[_\\-]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1));
            }
        }
        return sb.isEmpty() ? file : sb.toString();
    }

    private static void registerBuiltinProp(
            Map<String, ModelEntry> byId,
            Map<String, ModelEntry> byPath,
            List<SourceModelDescriptor> descList,
            Set<String> seenIds,
            VirtualMapMount builtinMount,
            String id,
            String displayName,
            String mdlPath
    ) {
        SourceModelDescriptor desc = new SourceModelDescriptor(id, displayName, "Builtin", true);
        ModelEntry entry = new ModelEntry(desc, builtinMount, mdlPath);
        byId.put(id.toLowerCase(Locale.ROOT), entry);
        byPath.put(mdlPath, entry);
        descList.add(desc);
        seenIds.add(id.toLowerCase(Locale.ROOT));
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
