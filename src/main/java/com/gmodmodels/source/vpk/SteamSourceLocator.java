package com.gmodmodels.source.vpk;

import com.gmodmodels.config.ModClientConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Discovers local Steam Garry's Mod and Source Engine base {@code *_dir.vpk} archives for shared
 * materials and textures without exposing their models in the user model browser.
 *
 * <p>100% server-safe (reads only {@link ModClientConfig} safely and standard filesystem paths).
 */
public final class SteamSourceLocator {
    private static final Logger LOGGER = LoggerFactory.getLogger(SteamSourceLocator.class);
    private static final Pattern VDF_PATH_PATTERN = Pattern.compile("\"path\"\\s+\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBERED_VPK_CHUNK = Pattern.compile(".*_\\d{3}\\.vpk$", Pattern.CASE_INSENSITIVE);
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT)
            .contains("win");

    private static final List<String> GMOD_PRIORITIZED_VPKS = List.of(
            "garrysmod/garrysmod_dir.vpk",
            "sourceengine/content_hl2_dir.vpk",
            "sourceengine/content_cstrike_dir.vpk",
            "sourceengine/hl2_textures_dir.vpk",
            "sourceengine/hl2_misc_dir.vpk",
            "garrysmod/fallbacks_dir.vpk",
            "platform/platform_misc_dir.vpk"
    );

    private static final List<String> GMOD_SCAN_SUBDIRS = List.of(
            "garrysmod",
            "sourceengine",
            "ep2",
            "episodic",
            "hl2",
            "cstrike",
            "tf"
    );

    private static final List<String> OTHER_SOURCE_GAMES = List.of(
            "Half-Life 2",
            "Counter-Strike Source",
            "Team Fortress 2",
            "Portal",
            "Portal 2",
            "Left 4 Dead 2"
    );

    private SteamSourceLocator() {
    }

    public static boolean isAutoMountEnabled() {
        try {
            return Boolean.TRUE.equals(ModClientConfig.autoMountGarrysModVpks.get());
        } catch (IllegalStateException | NullPointerException ignored) {
            return true;
        }
    }

    public static String getCustomGarrysModPath() {
        try {
            String value = ModClientConfig.customGarrysModPath.get();
            return value != null ? value.trim() : "";
        } catch (IllegalStateException | NullPointerException ignored) {
            return "";
        }
    }

    public static List<Path> discoverBaseVpks() {
        if (!isAutoMountEnabled()) {
            return List.of();
        }

        Map<String, Path> ordered = new LinkedHashMap<>();

        // 1. Custom path from client config (highest priority)
        String customPathStr = getCustomGarrysModPath();
        if (!customPathStr.isBlank()) {
            try {
                Path customPath = Path.of(customPathStr);
                if (Files.isRegularFile(customPath)) {
                    addIfValidVpk(customPath, ordered, true);
                } else if (Files.isDirectory(customPath)) {
                    scanDirectoryForVpks(customPath, 2, ordered, true);
                }
            } catch (Exception e) {
                LOGGER.debug("Ignoring invalid customGarrysModPath '{}': {}", customPathStr, e.getMessage());
            }
        }

        // 2. Discover Steam libraries
        Set<Path> libraries = discoverSteamLibraries();

        // 3. Garry's Mod prioritized VPKs first, then remaining game subdirs
        for (Path lib : libraries) {
            Path gmodRoot = lib.resolve("steamapps").resolve("common").resolve("GarrysMod");
            if (!Files.isDirectory(gmodRoot)) {
                continue;
            }
            for (String rel : GMOD_PRIORITIZED_VPKS) {
                Path candidate = gmodRoot.resolve(rel);
                if (Files.isRegularFile(candidate)) {
                    addIfValidVpk(candidate, ordered, false);
                }
            }
            for (String sub : GMOD_SCAN_SUBDIRS) {
                Path subDir = gmodRoot.resolve(sub);
                if (Files.isDirectory(subDir)) {
                    scanDirectoryForVpks(subDir, 1, ordered, false);
                }
            }
        }

        // 4. Other installed Source games
        for (Path lib : libraries) {
            Path common = lib.resolve("steamapps").resolve("common");
            if (!Files.isDirectory(common)) {
                continue;
            }
            for (String game : OTHER_SOURCE_GAMES) {
                Path gameDir = common.resolve(game);
                if (Files.isDirectory(gameDir)) {
                    scanDirectoryForVpks(gameDir, 2, ordered, false);
                }
            }
        }

        return List.copyOf(ordered.values());
    }

    /**
     * Discovers the local Steam Garry's Mod Workshop content directory ({@code steamapps/workshop/content/4000}).
     */
    public static Optional<Path> discoverWorkshopContentPath() {
        String customPathStr = getCustomGarrysModPath();
        if (!customPathStr.isBlank()) {
            try {
                Path cur = Path.of(customPathStr).toAbsolutePath().normalize();
                while (cur != null) {
                    Path name = cur.getFileName();
                    if (name != null && name.toString().equalsIgnoreCase("steamapps")) {
                        Path candidate = cur.resolve("workshop").resolve("content").resolve("4000");
                        if (Files.isDirectory(candidate)) {
                            return Optional.of(candidate);
                        }
                        break;
                    }
                    cur = cur.getParent();
                }
            } catch (Exception e) {
                LOGGER.debug("Ignoring malformed customGarrysModPath during workshop lookup: {}", e.getMessage());
            }
        }

        for (Path lib : discoverSteamLibraries()) {
            try {
                Path candidate = lib.resolve("steamapps").resolve("workshop").resolve("content").resolve("4000");
                if (Files.isDirectory(candidate)) {
                    return Optional.of(candidate);
                }
            } catch (Exception ignored) {
                // Ignore unreadable library roots
            }
        }
        return Optional.empty();
    }

    private static Set<Path> discoverSteamLibraries() {
        Map<String, Path> libraries = new LinkedHashMap<>();
        List<Path> candidateVdfs = new ArrayList<>();

        String userHome = System.getProperty("user.home", "");
        if (IS_WINDOWS) {
            candidateVdfs.add(Path.of("C:\\Program Files (x86)\\Steam\\steamapps\\libraryfolders.vdf"));
            candidateVdfs.add(Path.of("C:\\Program Files\\Steam\\steamapps\\libraryfolders.vdf"));
            candidateVdfs.add(Path.of("D:\\Steam\\steamapps\\libraryfolders.vdf"));
            candidateVdfs.add(Path.of("E:\\Steam\\steamapps\\libraryfolders.vdf"));
            candidateVdfs.add(Path.of("D:\\SteamLibrary\\steamapps\\libraryfolders.vdf"));
            candidateVdfs.add(Path.of("E:\\SteamLibrary\\steamapps\\libraryfolders.vdf"));
        } else {
            if (!userHome.isBlank()) {
                Path home = Path.of(userHome);
                candidateVdfs.add(home.resolve(".local/share/Steam/steamapps/libraryfolders.vdf"));
                candidateVdfs.add(home.resolve(".steam/steam/steamapps/libraryfolders.vdf"));
                candidateVdfs.add(home.resolve("Library/Application Support/Steam/steamapps/libraryfolders.vdf"));
            }
        }

        for (Path vdfPath : candidateVdfs) {
            if (!Files.isRegularFile(vdfPath)) {
                continue;
            }
            Path steamApps = vdfPath.getParent();
            if (steamApps != null && steamApps.getParent() != null) {
                addUniquePath(steamApps.getParent(), libraries);
            }
            try {
                String content = Files.readString(vdfPath, StandardCharsets.UTF_8);
                Matcher matcher = VDF_PATH_PATTERN.matcher(content);
                while (matcher.find()) {
                    String rawDir = matcher.group(1).replace("\\\\", "\\").trim();
                    if (!rawDir.isEmpty()) {
                        try {
                            Path libPath = Path.of(rawDir);
                            if (Files.isDirectory(libPath)) {
                                addUniquePath(libPath, libraries);
                            }
                        } catch (Exception ignored) {
                            // Ignore malformed library path entries
                        }
                    }
                }
            } catch (IOException e) {
                LOGGER.debug("Failed reading Steam libraryfolders.vdf at {}: {}", vdfPath, e.getMessage());
            }
        }

        return new LinkedHashSet<>(libraries.values());
    }

    private static void scanDirectoryForVpks(Path root, int maxDepth, Map<String, Path> out, boolean allowStandalone) {
        try (Stream<Path> walk = Files.walk(root, maxDepth)) {
            walk.filter(Files::isRegularFile)
                    .sorted()
                    .forEach(p -> addIfValidVpk(p, out, allowStandalone));
        } catch (IOException | SecurityException e) {
            LOGGER.debug("Could not scan VPK directory {}: {}", root, e.getMessage());
        }
    }

    private static void addIfValidVpk(Path candidate, Map<String, Path> out, boolean allowStandalone) {
        Path fileNamePath = candidate.getFileName();
        if (fileNamePath == null) {
            return;
        }
        String lower = fileNamePath.toString().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".vpk")) {
            return;
        }
        if (lower.contains("_sound_") || lower.contains("_vo_")) {
            return;
        }
        if (NUMBERED_VPK_CHUNK.matcher(lower).matches()) {
            return;
        }
        if (!allowStandalone && !lower.endsWith("_dir.vpk")) {
            return;
        }
        addUniquePath(candidate, out);
    }

    private static void addUniquePath(Path path, Map<String, Path> out) {
        Path normalized;
        try {
            normalized = path.toRealPath();
        } catch (IOException e) {
            normalized = path.toAbsolutePath().normalize();
        }
        String key = IS_WINDOWS
                ? normalized.toString().toLowerCase(Locale.ROOT)
                : normalized.toString();
        out.putIfAbsent(key, normalized);
    }
}
