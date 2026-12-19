package com.gmodmodels.common.nextbot;

import com.gmodmodels.source.gma.AddonAssetDetector;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Server-safe catalog of Garry's Mod 2D Nextbots and detected addon classifications
 * scanned from {@link SourceVfs} mounts.
 */
public final class NextbotCatalog {
    private static final Logger LOGGER = LoggerFactory.getLogger(NextbotCatalog.class);
    private static final long MAX_LUA_BYTES = 2L * 1024L * 1024L;
    private static final NextbotCatalog INSTANCE = new NextbotCatalog();

    private volatile @Nullable SourceVfs activeVfs;
    private volatile List<NextbotDefinition> allNextbots = List.of();
    private volatile Map<String, NextbotDefinition> byIdLower = Map.of();
    private volatile List<AddonAssetDetector.DetectionResult> detectedAddons = List.of();

    private NextbotCatalog() {
    }

    public static NextbotCatalog getInstance() {
        return INSTANCE;
    }

    public boolean hasActiveVfs() {
        return activeVfs != null;
    }

    /**
     * Rebuilds the Nextbot catalog and cached addon classifications from all active mounts in {@code vfs}.
     */
    public synchronized void reload(@Nullable SourceVfs vfs) {
        this.activeVfs = vfs;
        if (vfs == null) {
            this.allNextbots = List.of();
            this.byIdLower = Map.of();
            this.detectedAddons = List.of();
            return;
        }

        List<AddonAssetDetector.DetectionResult> detected = new ArrayList<>();
        Map<String, NextbotDefinition> discovered = new LinkedHashMap<>();

        for (SourceVfs.Mount mount : vfs.listMounts()) {
            if (mount instanceof SourceVfs.VirtualMapMount && "Builtin".equals(mount.label())) {
                continue;
            }
            AddonAssetDetector.DetectionResult detection = AddonAssetDetector.detectMount(mount);
            detected.add(detection);

            Map<String, List<String>> entityGroups = groupEntityLuaFiles(mount);
            if (entityGroups.isEmpty()) {
                continue;
            }

            Function<String, String> vmtReader = rawPath -> {
                String norm = SourceVfs.normalize(rawPath);
                byte[] bytes = vfs.readBytesFromMountOnly(mount, norm);
                if (bytes == null) {
                    bytes = vfs.readBytesByVirtualPath(norm);
                }
                return bytes != null ? new String(bytes, StandardCharsets.UTF_8) : null;
            };
            Predicate<String> assetExists = rawPath -> {
                String norm = SourceVfs.normalize(rawPath);
                return !norm.isEmpty() && vfs.exists(norm, mount);
            };
            String sourceName = !detection.addonName().isBlank() ? detection.addonName() : mount.label();

            for (Map.Entry<String, List<String>> group : entityGroups.entrySet()) {
                List<String> files = orderEntityLuaFiles(group.getValue());
                StringBuilder combined = new StringBuilder();
                for (String luaPath : files) {
                    String content = readLuaFromMount(mount, luaPath);
                    if (content != null && !content.isBlank()) {
                        if (!combined.isEmpty()) {
                            combined.append('\n');
                        }
                        combined.append(content);
                    }
                }
                if (combined.isEmpty()) {
                    continue;
                }
                String representativePath = files.size() == 1
                        ? files.get(0)
                        : "lua/entities/" + group.getKey() + ".lua";
                NextbotDefinition def = NextbotLuaParser.parse(
                        representativePath,
                        combined.toString(),
                        vmtReader,
                        assetExists,
                        sourceName
                );
                if (def != null) {
                    discovered.putIfAbsent(def.id().toLowerCase(Locale.ROOT), def);
                }
            }
        }

        List<NextbotDefinition> sorted = new ArrayList<>(discovered.values());
        sorted.sort(Comparator.comparing(NextbotDefinition::displayName, String.CASE_INSENSITIVE_ORDER));

        this.allNextbots = List.copyOf(sorted);
        this.byIdLower = Collections.unmodifiableMap(discovered);
        this.detectedAddons = List.copyOf(detected);

        LOGGER.info("Loaded {} Nextbot(s) across {} scanned mount(s)", sorted.size(), detected.size());
    }

    public List<NextbotDefinition> listAll() {
        return allNextbots;
    }

    public @Nullable NextbotDefinition findById(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String sanitized = NextbotConfig.sanitizeId(id);
        if (sanitized.isEmpty()) {
            return null;
        }
        NextbotDefinition exact = byIdLower.get(sanitized);
        if (exact != null) {
            return exact;
        }
        return byIdLower.get(id.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Reads raw bytes for a Nextbot texture/icon/audio asset from the active {@link SourceVfs}.
     */
    public byte @Nullable [] readAssetBytes(@Nullable String virtualPath) {
        SourceVfs vfs = this.activeVfs;
        if (vfs == null || virtualPath == null || virtualPath.isBlank()) {
            return null;
        }
        return vfs.readBytesByVirtualPath(virtualPath);
    }

    public List<AddonAssetDetector.DetectionResult> listDetectedAddons() {
        return detectedAddons;
    }

    private static Map<String, List<String>> groupEntityLuaFiles(SourceVfs.Mount mount) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (String path : mount.listPathsWithSuffix(".lua")) {
            if (!path.startsWith("lua/entities/")) {
                continue;
            }
            String rest = path.substring("lua/entities/".length());
            int slash = rest.indexOf('/');
            String key;
            if (slash > 0) {
                key = rest.substring(0, slash);
            } else if (rest.endsWith(".lua")) {
                key = rest.substring(0, rest.length() - 4);
            } else {
                continue;
            }
            if (!key.isEmpty()) {
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(path);
            }
        }
        return groups;
    }

    private static List<String> orderEntityLuaFiles(List<String> files) {
        if (files.size() <= 1) {
            return files;
        }
        List<String> ordered = new ArrayList<>(files);
        ordered.sort(Comparator.comparingInt(NextbotCatalog::luaLoadOrder)
                .thenComparing(String.CASE_INSENSITIVE_ORDER));
        return ordered;
    }

    private static int luaLoadOrder(String path) {
        if (path.endsWith("/shared.lua")) {
            return 0;
        }
        if (path.endsWith("/init.lua")) {
            return 1;
        }
        if (path.endsWith("/cl_init.lua")) {
            return 2;
        }
        return 3;
    }

    private static @Nullable String readLuaFromMount(SourceVfs.Mount mount, String path) {
        try {
            byte[] bytes = mount.read(path);
            if (bytes == null || bytes.length == 0 || bytes.length > MAX_LUA_BYTES) {
                return null;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.debug("Skipping unreadable Lua '{}' in '{}': {}", path, mount.label(), e.getMessage());
            return null;
        }
    }
}
