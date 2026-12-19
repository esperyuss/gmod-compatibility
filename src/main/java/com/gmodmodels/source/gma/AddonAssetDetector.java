package com.gmodmodels.source.gma;

import com.gmodmodels.common.nextbot.NextbotConfig;
import com.gmodmodels.common.nextbot.NextbotLuaParser;
import com.gmodmodels.source.vfs.SourceVfs;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Pure-Java, server-safe heuristic classifier that inspects Garry's Mod addons
 * ({@code .gma}, Workshop {@code .bin}, extracted folders, or mounted {@link SourceVfs.Mount}s)
 * and distinguishes Nextbots, Weapons, Playermodels, Models, Emotes, NPCs, Maps,
 * Sound Packs, Material Packs, and Other content.
 */
public final class AddonAssetDetector {
    private static final long MAX_LUA_READ_BYTES = 2L * 1024L * 1024L;

    private static final Pattern SWEP_PATTERN = Pattern.compile(
            "\\bSWEP\\s*\\.",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PLAYER_MANAGER_ADD_MODEL_PATTERN = Pattern.compile(
            "\\bplayer_manager\\.AddValidModel\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern EMOTE_LUA_PATTERN = Pattern.compile(
            "\\b(?:ActMod|wOS\\.DynaBase|am_animc|RegisterSource)\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern ENT_TYPE_AI_PATTERN = Pattern.compile(
            "\\bENT\\.Type\\s*=\\s*[\"']ai[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern ENT_TYPE_ANIM_PATTERN = Pattern.compile(
            "\\bENT\\.Type\\s*=\\s*[\"']anim[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LIST_SET_NPC_PATTERN = Pattern.compile(
            "\\blist\\.Set\\s*\\(\\s*[\"']NPC[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LIST_SET_NPC_NEXTBOT_CAT_PATTERN = Pattern.compile(
            "list\\.Set\\s*\\(\\s*[\"']NPC[\"']\\s*,\\s*[\"']([^\"']+)[\"']\\s*,\\s*\\{[^}]*Category\\s*=\\s*[\"'][^\"']*nextbot[^\"']*[\"']",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern DRAW_QUAD_EASY_PATTERN = Pattern.compile(
            "\\bDrawQuadEasy\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CREATE_SOUND_PATTERN = Pattern.compile(
            "\\bCreateSound\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern NEXTBOT_WORD_PATTERN = Pattern.compile(
            "\\bnextbot\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final List<AddonKind> PRIORITY_ORDER = List.of(
            AddonKind.NEXTBOT,
            AddonKind.EMOTE,
            AddonKind.WEAPON,
            AddonKind.PLAYER_MODEL,
            AddonKind.MODEL,
            AddonKind.NPC,
            AddonKind.MAP,
            AddonKind.SOUND_PACK,
            AddonKind.MATERIAL_PACK,
            AddonKind.OTHER
    );

    public enum AddonKind {
        NEXTBOT,
        WEAPON,
        PLAYER_MODEL,
        MODEL,
        EMOTE,
        NPC,
        SOUND_PACK,
        MATERIAL_PACK,
        MAP,
        OTHER
    }

    public record DetectionResult(
            AddonKind primaryKind,
            Set<AddonKind> detectedKinds,
            float confidence,
            List<String> reasons,
            List<String> nextbotIds,
            String addonName
    ) {
        public DetectionResult {
            primaryKind = primaryKind != null ? primaryKind : AddonKind.OTHER;
            if (detectedKinds == null || detectedKinds.isEmpty()) {
                detectedKinds = Set.of(primaryKind);
            } else {
                EnumSet<AddonKind> copy = EnumSet.copyOf(detectedKinds);
                detectedKinds = Collections.unmodifiableSet(copy);
            }
            if (!Float.isFinite(confidence)) {
                confidence = 0.0f;
            } else {
                confidence = Math.max(0.0f, Math.min(1.0f, confidence));
            }
            reasons = reasons != null ? List.copyOf(reasons) : List.of();
            nextbotIds = nextbotIds != null ? List.copyOf(nextbotIds) : List.of();
            addonName = addonName != null ? addonName : "";
        }

        public boolean isNextbot() {
            return primaryKind == AddonKind.NEXTBOT || detectedKinds.contains(AddonKind.NEXTBOT);
        }
    }

    private AddonAssetDetector() {
    }

    public static DetectionResult detectPath(@Nullable Path path) {
        if (path == null || !Files.exists(path)) {
            return new DetectionResult(
                    AddonKind.OTHER,
                    EnumSet.of(AddonKind.OTHER),
                    0.0f,
                    List.of("Path does not exist"),
                    List.of(),
                    path != null && path.getFileName() != null ? path.getFileName().toString() : ""
            );
        }

        String fileName = path.getFileName() != null ? path.getFileName().toString() : path.toString();
        if (Files.isDirectory(path)) {
            return detectDirectory(path, fileName);
        }

        if (WorkshopBinExtractor.isGmaFileName(path)) {
            try {
                GmaArchive archive = GmaArchive.open(path);
                return detectArchive(archive);
            } catch (IOException e) {
                return errorResult(fileName, "Failed to open GMA: " + e.getMessage());
            }
        }

        if (WorkshopBinExtractor.isBinFileName(path)) {
            WorkshopBinExtractor.ProbeResult probe = WorkshopBinExtractor.probeGmaBin(path);
            if (probe == null) {
                return errorResult(fileName, "Not a valid Workshop GMAD .bin archive");
            }
            if (probe.format() == WorkshopBinExtractor.ContainerFormat.RAW_GMAD) {
                try {
                    return detectArchive(GmaArchive.open(path));
                } catch (IOException e) {
                    return errorResult(fileName, "Failed to open raw GMAD .bin: " + e.getMessage());
                }
            }
            Path tempGma = null;
            try {
                tempGma = Files.createTempFile("gmod_detect_", ".gma");
                WorkshopBinExtractor.extractGmaFromBin(path, tempGma);
                GmaArchive archive = GmaArchive.open(tempGma);
                DetectionResult res = detectArchive(archive);
                if (res.addonName().isBlank()) {
                    String fallbackName = probe.addonName() != null && !probe.addonName().isBlank()
                            ? probe.addonName() : stripExtension(fileName);
                    return new DetectionResult(res.primaryKind(), res.detectedKinds(), res.confidence(),
                            res.reasons(), res.nextbotIds(), fallbackName);
                }
                return res;
            } catch (IOException e) {
                return errorResult(fileName, "Failed to inspect .bin archive: " + e.getMessage());
            } finally {
                if (tempGma != null) {
                    try {
                        Files.deleteIfExists(tempGma);
                    } catch (IOException ignored) {
                    }
                }
            }
        }

        return errorResult(fileName, "Unsupported file type (expected .gma, .bin, or addon directory)");
    }

    public static DetectionResult detectArchive(GmaArchive archive) {
        if (archive == null) {
            return errorResult("", "Null GMA archive");
        }
        DescMeta descMeta = parseDescJson(archive.description());
        String addonName = archive.name() != null && !archive.name().isBlank()
                ? archive.name().trim()
                : (!descMeta.title().isBlank() ? descMeta.title() : stripExtension(
                        archive.archivePath().getFileName() != null
                                ? archive.archivePath().getFileName().toString()
                                : ""
                ));

        List<String> paths = new ArrayList<>(archive.entries().size());
        Map<String, GmaArchive.Entry> byNorm = new LinkedHashMap<>(archive.entries().size());
        for (GmaArchive.Entry entry : archive.entries()) {
            String norm = SourceVfs.normalize(entry.path());
            if (!norm.isEmpty()) {
                paths.add(norm);
                byNorm.putIfAbsent(norm, entry);
            }
        }

        Function<String, String> luaReader = normPath -> {
            GmaArchive.Entry entry = byNorm.get(SourceVfs.normalize(normPath));
            if (entry == null || entry.size() > MAX_LUA_READ_BYTES) {
                return null;
            }
            try {
                byte[] data = archive.readEntry(entry);
                return new String(data, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                return null;
            }
        };

        return detectEntries(addonName, descMeta.type(), paths, luaReader);
    }

    public static DetectionResult detectMount(SourceVfs.Mount mount) {
        if (mount == null) {
            return errorResult("", "Null VFS mount");
        }
        if (mount instanceof SourceVfs.GmaMount gmaMount) {
            DetectionResult res = detectArchive(gmaMount.archive());
            if (res.addonName().isBlank() && mount.label() != null && !mount.label().isBlank()) {
                return new DetectionResult(res.primaryKind(), res.detectedKinds(), res.confidence(),
                        res.reasons(), res.nextbotIds(), mount.label());
            }
            return res;
        }
        List<String> paths = mount.listPaths();
        Function<String, String> luaReader = normPath -> {
            String norm = SourceVfs.normalize(normPath);
            if (!mount.exists(norm)) {
                return null;
            }
            try {
                byte[] data = mount.read(norm);
                if (data == null || data.length > MAX_LUA_READ_BYTES) {
                    return null;
                }
                return new String(data, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                return null;
            }
        };
        return detectEntries(mount.label(), null, paths, luaReader);
    }

    public static DetectionResult detectEntries(
            @Nullable String addonName,
            @Nullable String descJsonType,
            @Nullable List<String> entryPaths,
            @Nullable Function<String, String> luaTextReader
    ) {
        String safeName = addonName != null ? addonName.trim() : "";
        String normDescType = descJsonType != null ? descJsonType.trim().toLowerCase(Locale.ROOT) : "";

        if (entryPaths == null || entryPaths.isEmpty()) {
            return new DetectionResult(
                    AddonKind.OTHER,
                    EnumSet.of(AddonKind.OTHER),
                    0.0f,
                    List.of("No entries found"),
                    List.of(),
                    safeName
            );
        }

        List<String> normPaths = new ArrayList<>(entryPaths.size());
        Set<String> pathSet = new LinkedHashSet<>(entryPaths.size());
        for (String raw : entryPaths) {
            String norm = SourceVfs.normalize(raw);
            if (!norm.isEmpty() && pathSet.add(norm)) {
                normPaths.add(norm);
            }
        }

        if (normPaths.isEmpty()) {
            return new DetectionResult(
                    AddonKind.OTHER,
                    EnumSet.of(AddonKind.OTHER),
                    0.0f,
                    List.of("No valid entry paths"),
                    List.of(),
                    safeName
            );
        }

        // Group paths by type
        Map<String, List<String>> entityLuaGroups = new LinkedHashMap<>();
        List<String> weaponLuaFiles = new ArrayList<>();
        List<String> autorunOrMiscLua = new ArrayList<>();
        List<String> emoteLuaFiles = new ArrayList<>();
        List<String> allMdlPaths = new ArrayList<>();
        Set<String> vvdBases = new LinkedHashSet<>();
        Set<String> vtxBases = new LinkedHashSet<>();
        boolean hasNpcSpriteMat = false;
        boolean hasPlayerMdl = false;
        boolean hasWeaponMdl = false;
        boolean hasNonWeaponMdl = false;
        boolean hasEmoteMdlFolder = false;
        int bspCount = 0;
        int soundCount = 0;
        int materialCount = 0;
        int luaCount = 0;

        for (String p : normPaths) {
            if (p.endsWith(".lua")) {
                luaCount++;
                if (p.startsWith("lua/entities/")) {
                    String rest = p.substring("lua/entities/".length());
                    int slash = rest.indexOf('/');
                    String groupKey = slash > 0 ? rest.substring(0, slash) : stripExtension(rest);
                    entityLuaGroups.computeIfAbsent(groupKey, k -> new ArrayList<>()).add(p);
                } else if (p.startsWith("lua/weapons/")) {
                    weaponLuaFiles.add(p);
                } else if (p.startsWith("lua/actmod/") || p.startsWith("lua/wos/")) {
                    emoteLuaFiles.add(p);
                } else if (p.startsWith("lua/autorun/") || p.startsWith("lua/")) {
                    autorunOrMiscLua.add(p);
                }
            } else if (p.endsWith(".mdl")) {
                allMdlPaths.add(p);
                String fileName = fileNameOf(p);
                boolean isEmotePath = p.startsWith("models/player/ani_am4/")
                        || p.startsWith("models/player/hdl_fortnitehelixemotes/");
                if (isEmotePath) {
                    hasEmoteMdlFolder = true;
                } else if (fileName.startsWith("v_") || fileName.startsWith("c_") || fileName.startsWith("w_")) {
                    hasWeaponMdl = true;
                } else {
                    hasNonWeaponMdl = true;
                }
                if (p.startsWith("models/player/") && !isEmotePath) {
                    hasPlayerMdl = true;
                }
            } else if (p.endsWith(".vvd")) {
                vvdBases.add(p.substring(0, p.length() - 4));
            } else if (p.endsWith(".vtx")) {
                String base = stripVtxSuffix(p);
                vtxBases.add(base);
            } else if (p.endsWith(".bsp") && p.startsWith("maps/")) {
                bspCount++;
            } else if (p.startsWith("sound/") && isSoundFile(p)) {
                soundCount++;
            } else if (p.startsWith("materials/") && isMaterialFile(p)) {
                materialCount++;
                if (p.startsWith("materials/npc_") && (p.endsWith(".vmt") || p.endsWith(".vtf"))) {
                    hasNpcSpriteMat = true;
                }
            }
        }

        // Re-check player MDL cleanly (in case an emote folder appeared after a player model or vice versa)
        boolean hasActualPlayerMdl = false;
        boolean hasRenderableModelPair = false;
        boolean hasNonWeaponRenderableModel = false;
        for (String mdl : allMdlPaths) {
            boolean isEmotePath = mdl.startsWith("models/player/ani_am4/")
                    || mdl.startsWith("models/player/hdl_fortnitehelixemotes/");
            if (isEmotePath) {
                continue;
            }
            String base = mdl.substring(0, mdl.length() - 4);
            boolean hasMeshPair = vvdBases.contains(base) && vtxBases.contains(base);
            boolean hasVvd = vvdBases.contains(base);
            if (hasMeshPair || hasVvd) {
                hasRenderableModelPair = true;
            }
            String fileName = fileNameOf(mdl);
            boolean isWepMdl = fileName.startsWith("v_") || fileName.startsWith("c_") || fileName.startsWith("w_");
            if (!isWepMdl && (hasMeshPair || hasVvd)) {
                hasNonWeaponRenderableModel = true;
            }
            if (mdl.startsWith("models/player/") && (hasVvd || hasMeshPair)) {
                hasActualPlayerMdl = true;
            }
        }

        EnumMap<AddonKind, Float> scores = new EnumMap<>(AddonKind.class);
        List<String> reasons = new ArrayList<>();
        Set<String> nextbotIds = new LinkedHashSet<>();

        boolean anyNextbotEntityLua = false;
        boolean anyPlainNpcLua = false;
        boolean anySpriteChaseLua = false;
        boolean anySwepLua = false;
        boolean anyPlayerManagerLua = false;
        boolean anyEmoteLuaMarker = false;

        // 1. Inspect lua/entities/ scripts (grouped by entity class for multi-file addons)
        for (Map.Entry<String, List<String>> group : entityLuaGroups.entrySet()) {
            StringBuilder combined = new StringBuilder();
            for (String luaPath : group.getValue()) {
                String txt = safeReadLua(luaTextReader, luaPath);
                if (txt != null && !txt.isBlank()) {
                    if (!combined.isEmpty()) {
                        combined.append('\n');
                    }
                    combined.append(txt);
                }
            }
            if (combined.isEmpty()) {
                continue;
            }
            String code = combined.toString();
            if (NextbotLuaParser.isNextbotLua(code)) {
                anyNextbotEntityLua = true;
                String id = NextbotConfig.sanitizeId(group.getKey());
                if (!id.isEmpty()) {
                    nextbotIds.add(id);
                }
            } else {
                boolean hasDrawQuad = DRAW_QUAD_EASY_PATTERN.matcher(code).find();
                boolean hasCreateSound = CREATE_SOUND_PATTERN.matcher(code).find();
                boolean hasNextbotCat = LIST_SET_NPC_NEXTBOT_CAT_PATTERN.matcher(code).find();
                if (hasNextbotCat || (hasNpcSpriteMat && (hasDrawQuad || hasCreateSound))) {
                    anyNextbotEntityLua = true;
                    anySpriteChaseLua = true;
                    String id = NextbotConfig.sanitizeId(group.getKey());
                    if (!id.isEmpty()) {
                        nextbotIds.add(id);
                    }
                } else {
                    if (hasDrawQuad && hasCreateSound) {
                        anySpriteChaseLua = true;
                    }
                    boolean hasAiType = ENT_TYPE_AI_PATTERN.matcher(code).find();
                    boolean hasAnimType = ENT_TYPE_ANIM_PATTERN.matcher(code).find();
                    boolean hasListNpc = LIST_SET_NPC_PATTERN.matcher(code).find();
                    if (hasAiType || (hasAnimType && hasListNpc)) {
                        anyPlainNpcLua = true;
                    }
                }
            }
        }

        // 2. Inspect lua/weapons/
        if (!weaponLuaFiles.isEmpty()) {
            boolean foundSwep = false;
            for (String wepPath : weaponLuaFiles) {
                String txt = safeReadLua(luaTextReader, wepPath);
                if (txt != null && SWEP_PATTERN.matcher(txt).find()) {
                    foundSwep = true;
                    break;
                }
            }
            if (foundSwep) {
                anySwepLua = true;
            }
        }

        // 3. Inspect lua/autorun/ and misc Lua (capped scan for performance)
        int scannedMisc = 0;
        for (String miscPath : autorunOrMiscLua) {
            if (scannedMisc++ >= 64) {
                break;
            }
            String txt = safeReadLua(luaTextReader, miscPath);
            if (txt == null || txt.isBlank()) {
                continue;
            }
            if (!anyPlayerManagerLua && PLAYER_MANAGER_ADD_MODEL_PATTERN.matcher(txt).find()) {
                anyPlayerManagerLua = true;
            }
            if (!anyEmoteLuaMarker && EMOTE_LUA_PATTERN.matcher(txt).find()) {
                anyEmoteLuaMarker = true;
            }
            if (!anySwepLua && SWEP_PATTERN.matcher(txt).find()) {
                anySwepLua = true;
            }
        }

        // 4. Score NEXTBOT
        float nextbotScore = 0.0f;
        if (anyNextbotEntityLua) {
            nextbotScore += 0.78f;
            reasons.add("Nextbot entity Lua detected (" + String.join(", ", nextbotIds) + ")");
        }
        if (hasNpcSpriteMat && (anyNextbotEntityLua || anySpriteChaseLua)) {
            nextbotScore += 0.14f;
            reasons.add("materials/npc_* billboard sprite paired with Nextbot/chase Lua");
        }
        if (!safeName.isEmpty() && NEXTBOT_WORD_PATTERN.matcher(safeName).find()
                && (anyNextbotEntityLua || hasNpcSpriteMat || !entityLuaGroups.isEmpty())) {
            nextbotScore += 0.08f;
            reasons.add("Addon name mentions Nextbot");
        }
        if (nextbotScore >= 0.50f) {
            scores.put(AddonKind.NEXTBOT, Math.min(0.99f, nextbotScore));
        }

        // 5. Score WEAPON
        float weaponScore = 0.0f;
        if (anySwepLua) {
            weaponScore += 0.72f;
            reasons.add("SWEP Lua definition found");
        } else if (!weaponLuaFiles.isEmpty()) {
            weaponScore += 0.55f;
            reasons.add("lua/weapons/ scripts found");
        }
        if (hasWeaponMdl) {
            weaponScore += 0.25f;
            reasons.add("Weapon model files (v_/c_/w_*.mdl) found");
        }
        if ("weapon".equals(normDescType)) {
            weaponScore += 0.20f;
            reasons.add("GMA descriptor type is 'weapon'");
        }
        if (weaponScore >= 0.45f) {
            scores.put(AddonKind.WEAPON, Math.min(0.98f, weaponScore));
        }

        // 6. Score EMOTE
        float emoteScore = 0.0f;
        if (!emoteLuaFiles.isEmpty()) {
            emoteScore += 0.65f;
            reasons.add("ActMod / wOS DynaBase Lua directory found");
        }
        if (anyEmoteLuaMarker) {
            emoteScore += 0.35f;
            reasons.add("ActMod / wOS.DynaBase Lua markers found");
        }
        if (hasEmoteMdlFolder) {
            emoteScore += 0.55f;
            reasons.add("Animation-only emote model folder found");
        }
        if (emoteScore >= 0.50f) {
            scores.put(AddonKind.EMOTE, Math.min(0.98f, emoteScore));
        }

        // 7. Score PLAYER_MODEL (requires .mdl or player_manager.AddValidModel)
        float playerModelScore = 0.0f;
        if (anyPlayerManagerLua) {
            playerModelScore += 0.58f;
            reasons.add("player_manager.AddValidModel found");
        }
        if (hasActualPlayerMdl || hasPlayerMdl) {
            playerModelScore += hasActualPlayerMdl ? 0.50f : 0.35f;
            reasons.add("models/player/*.mdl found");
        }
        if (playerModelScore >= 0.50f && (!allMdlPaths.isEmpty() || anyPlayerManagerLua)) {
            scores.put(AddonKind.PLAYER_MODEL, Math.min(0.97f, playerModelScore));
        }

        // 8. Score MODEL (STRICT: never without .mdl!)
        if (!allMdlPaths.isEmpty() && !hasEmoteMdlFolder) {
            float modelScore = 0.0f;
            if (hasNonWeaponRenderableModel) {
                modelScore += 0.65f;
                reasons.add("Renderable Source model (.mdl + .vvd/.vtx) found");
            } else if (hasNonWeaponMdl && !hasRenderableModelPair) {
                modelScore += 0.42f;
                reasons.add("Model (.mdl) file found");
            }
            if ("model".equals(normDescType) && modelScore > 0.0f) {
                modelScore += 0.20f;
                reasons.add("GMA descriptor type is 'model'");
            }
            if (modelScore >= 0.40f && !scores.containsKey(AddonKind.PLAYER_MODEL)) {
                scores.put(AddonKind.MODEL, Math.min(0.95f, modelScore));
            } else if (modelScore >= 0.60f) {
                scores.put(AddonKind.MODEL, Math.min(0.80f, modelScore));
            }
        }

        // 9. Score NPC (ONLY non-Nextbot AI/NPC entities!)
        if (anyPlainNpcLua && !scores.containsKey(AddonKind.NEXTBOT)) {
            float npcScore = 0.68f;
            reasons.add("Standard NPC entity Lua (ENT.Type ai/anim) without Nextbot base");
            if ("npc".equals(normDescType)) {
                npcScore += 0.18f;
                reasons.add("GMA descriptor type is 'npc'");
            }
            scores.put(AddonKind.NPC, Math.min(0.95f, npcScore));
        } else if ("npc".equals(normDescType) && !scores.containsKey(AddonKind.NEXTBOT)
                && !scores.containsKey(AddonKind.WEAPON)
                && !scores.containsKey(AddonKind.PLAYER_MODEL)
                && !scores.containsKey(AddonKind.MODEL)
                && !scores.containsKey(AddonKind.EMOTE)) {
            scores.put(AddonKind.NPC, 0.45f);
            reasons.add("GMA descriptor type is 'npc'");
        }

        // 10. Score MAP
        if (bspCount > 0) {
            float mapScore = 0.85f + ("map".equals(normDescType) ? 0.10f : 0.0f);
            scores.put(AddonKind.MAP, Math.min(0.99f, mapScore));
            reasons.add("Compiled Source map (maps/*.bsp) found (" + bspCount + ")");
        }

        // 11. Score SOUND_PACK / MATERIAL_PACK (only if predominantly asset files without stronger code/models)
        int totalFiles = normPaths.size();
        float soundRatio = (float) soundCount / totalFiles;
        float matRatio = (float) materialCount / totalFiles;
        if (soundCount > 0 && allMdlPaths.isEmpty() && bspCount == 0 && luaCount == 0
                && soundRatio >= 0.55f) {
            scores.put(AddonKind.SOUND_PACK, Math.min(0.92f, 0.55f + soundRatio * 0.35f));
            reasons.add("Predominantly audio files under sound/ (" + soundCount + "/" + totalFiles + ")");
        }
        if (materialCount > 0 && allMdlPaths.isEmpty() && bspCount == 0 && luaCount == 0
                && matRatio >= 0.55f) {
            scores.put(AddonKind.MATERIAL_PACK, Math.min(0.92f, 0.55f + matRatio * 0.35f));
            reasons.add("Predominantly texture/material files under materials/ (" + materialCount + "/" + totalFiles + ")");
        }

        if (scores.isEmpty()) {
            reasons.add("No strong addon-kind signatures matched");
            return new DetectionResult(
                    AddonKind.OTHER,
                    EnumSet.of(AddonKind.OTHER),
                    0.20f,
                    reasons,
                    List.copyOf(nextbotIds),
                    safeName
            );
        }

        AddonKind primary = AddonKind.OTHER;
        float bestScore = -1.0f;
        for (AddonKind kind : PRIORITY_ORDER) {
            Float score = scores.get(kind);
            if (score != null && score > bestScore + 1e-4f) {
                bestScore = score;
                primary = kind;
            }
        }

        EnumSet<AddonKind> detectedKinds = EnumSet.copyOf(scores.keySet());
        return new DetectionResult(
                primary,
                detectedKinds,
                bestScore,
                reasons,
                List.copyOf(nextbotIds),
                safeName
        );
    }

    private static DetectionResult detectDirectory(Path dir, String fallbackName) {
        String addonName = fallbackName;
        String descType = null;
        Path addonJson = dir.resolve("addon.json");
        if (Files.isRegularFile(addonJson)) {
            try {
                DescMeta meta = parseDescJson(Files.readString(addonJson, StandardCharsets.UTF_8));
                descType = meta.type();
                if (!meta.title().isBlank()) {
                    addonName = meta.title();
                }
            } catch (IOException ignored) {
            }
        }

        List<String> paths = new ArrayList<>();
        Map<String, Path> fileByNorm = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile).forEach(file -> {
                String rel = SourceVfs.normalize(dir.relativize(file).toString());
                if (!rel.isEmpty()) {
                    paths.add(rel);
                    fileByNorm.putIfAbsent(rel, file);
                }
            });
        } catch (IOException e) {
            return errorResult(addonName, "Failed to scan directory: " + e.getMessage());
        }

        Function<String, String> luaReader = normPath -> {
            Path target = fileByNorm.get(SourceVfs.normalize(normPath));
            if (target == null || !Files.isRegularFile(target)) {
                return null;
            }
            try {
                if (Files.size(target) > MAX_LUA_READ_BYTES) {
                    return null;
                }
                return Files.readString(target, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                return null;
            }
        };

        return detectEntries(addonName, descType, paths, luaReader);
    }

    private static DetectionResult errorResult(String name, String reason) {
        return new DetectionResult(
                AddonKind.OTHER,
                EnumSet.of(AddonKind.OTHER),
                0.0f,
                List.of(reason),
                List.of(),
                name != null ? name : ""
        );
    }

    private static @Nullable String safeReadLua(@Nullable Function<String, String> reader, String path) {
        if (reader == null || path == null || path.isEmpty()) {
            return null;
        }
        try {
            return reader.apply(path);
        } catch (Exception ignored) {
            return null;
        }
    }

    private record DescMeta(String title, String type) {
    }

    private static DescMeta parseDescJson(@Nullable String rawDesc) {
        if (rawDesc == null || !rawDesc.trim().startsWith("{")) {
            return new DescMeta("", "");
        }
        try {
            JsonElement el = JsonParser.parseString(rawDesc);
            if (el == null || !el.isJsonObject()) {
                return new DescMeta("", "");
            }
            JsonObject obj = el.getAsJsonObject();
            String title = obj.has("title") && obj.get("title").isJsonPrimitive()
                    ? obj.get("title").getAsString().trim() : "";
            String type = obj.has("type") && obj.get("type").isJsonPrimitive()
                    ? obj.get("type").getAsString().trim() : "";
            return new DescMeta(title, type);
        } catch (Exception ignored) {
            return new DescMeta("", "");
        }
    }

    private static String fileNameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String stripVtxSuffix(String path) {
        for (String suffix : new String[]{".dx90.vtx", ".dx80.vtx", ".sw.vtx", ".vtx"}) {
            if (path.endsWith(suffix)) {
                return path.substring(0, path.length() - suffix.length());
            }
        }
        return path;
    }

    private static boolean isSoundFile(String path) {
        return path.endsWith(".mp3") || path.endsWith(".wav") || path.endsWith(".ogg") || path.endsWith(".flac");
    }

    private static boolean isMaterialFile(String path) {
        return path.endsWith(".vmt") || path.endsWith(".vtf") || path.endsWith(".png") || path.endsWith(".jpg");
    }
}
