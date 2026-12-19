package com.gmodmodels.common.nextbot;

import com.gmodmodels.source.vfs.SourceVfs;
import com.gmodmodels.source.vmt.VmtParser;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java, server-safe parser for Garry's Mod Nextbot entity Lua scripts (e.g. Sanic clones,
 * {@code base_nextbot} / {@code drgbase_nextbot} entities) and their backing {@code .vmt} materials.
 */
public final class NextbotLuaParser {
    private static final Pattern ENT_BASE_PATTERN = Pattern.compile(
            "\\bENT\\.Base\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LIST_SET_NPC_PATTERN = Pattern.compile(
            "list\\.Set\\s*\\(\\s*[\"']NPC[\"']\\s*,\\s*[\"']([^\"']+)[\"']\\s*,\\s*\\{([^}]*)\\}\\s*\\)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern TABLE_NAME_PATTERN = Pattern.compile(
            "\\bName\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TABLE_CLASS_PATTERN = Pattern.compile(
            "\\bClass\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TABLE_CATEGORY_NEXTBOT_PATTERN = Pattern.compile(
            "\\bCategory\\s*=\\s*[\"'][^\"']*nextbot[^\"']*[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LANGUAGE_ADD_PATTERN = Pattern.compile(
            "language\\.Add\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*,\\s*[\"']([^\"']+)[\"']\\s*\\)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PRINT_NAME_PATTERN = Pattern.compile(
            "\\bENT\\.PrintName\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern MATERIAL_CALL_PATTERN = Pattern.compile(
            "\\bMaterial\\s*\\(\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SPRITE_SIZE_PATTERN = Pattern.compile(
            "\\bSPRITE_SIZE\\s*=\\s*([0-9]+(?:\\.[0-9]+)?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern DESIRED_SPEED_CALL_PATTERN = Pattern.compile(
            "SetDesiredSpeed\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SINGLEPLAYER_SPEED_PATTERN = Pattern.compile(
            "game\\.SinglePlayer\\s*\\(\\s*\\)\\s*and\\s*([0-9]+(?:\\.[0-9]+)?)\\s*or\\s*([0-9]+(?:\\.[0-9]+)?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern NUMBER_PATTERN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern JUMP_HEIGHT_PATTERN = Pattern.compile(
            "SetJumpHeight\\s*\\(\\s*([0-9]+(?:\\.[0-9]+)?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern ATTACK_DISTANCE_CVAR_PATTERN = Pattern.compile(
            "CreateConVar\\s*\\(\\s*[\"'][^\"']*attack_distance[\"']\\s*,\\s*([0-9]+(?:\\.[0-9]+)?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern ATTACK_DISTANCE_FIELD_PATTERN = Pattern.compile(
            "\\bENT\\.AttackDistance\\s*=\\s*([0-9]+(?:\\.[0-9]+)?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CHASE_MUSIC_LOCAL_PATTERN = Pattern.compile(
            "\\b(?:chaseMusic|CHASE_MUSIC|panicMusicPath|chase_music)\\s*=\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CHASE_SOUND_FIELD_PATTERN = Pattern.compile(
            "\\bENT\\.ChaseSound\\s*=\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CREATE_SOUND_LITERAL_PATTERN = Pattern.compile(
            "\\bCreateSound\\s*\\([^,\\r\\n]+,\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern JUMP_SOUND_PATTERN = Pattern.compile(
            "\\bENT\\.JumpSound\\s*=\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern JUMP_HIGH_SOUND_PATTERN = Pattern.compile(
            "\\bENT\\.JumpHighSound\\s*=\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TAUNT_SOUNDS_BLOCK_PATTERN = Pattern.compile(
            "\\bENT\\.TauntSounds\\s*=\\s*\\{([^}]*)\\}",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern QUOTED_STRING_PATTERN = Pattern.compile("[\"']([^\"']+)[\"']");
    private static final Pattern MUSIC_CUTOFF_PATTERN = Pattern.compile(
            "\\bMUSIC_CUTOFF_DISTANCE\\s*=\\s*([0-9]+(?:\\.[0-9]+)?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern MUSIC_PANIC_PATTERN = Pattern.compile(
            "\\bMUSIC_PANIC_DISTANCE\\s*=\\s*([0-9]+(?:\\.[0-9]+)?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern DRAW_QUAD_EASY_PATTERN = Pattern.compile(
            "\\bDrawQuadEasy\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CREATE_SOUND_PATTERN = Pattern.compile(
            "\\bCreateSound\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LOCO_DESIRED_SPEED_PATTERN = Pattern.compile(
            "\\bloco\\s*:\\s*SetDesiredSpeed\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );

    private NextbotLuaParser() {
    }

    /**
     * Returns {@code true} if {@code luaText} (ignoring Lua comments) clearly defines a GMod Nextbot entity.
     */
    public static boolean isNextbotLua(@Nullable String luaText) {
        if (luaText == null || luaText.isBlank()) {
            return false;
        }
        String code = stripLuaComments(luaText);

        Matcher baseMatcher = ENT_BASE_PATTERN.matcher(code);
        while (baseMatcher.find()) {
            String base = baseMatcher.group(1).trim().toLowerCase(Locale.ROOT);
            if (isNextbotBaseClass(base)) {
                return true;
            }
        }

        Matcher npcMatcher = LIST_SET_NPC_PATTERN.matcher(code);
        while (npcMatcher.find()) {
            String tableBody = npcMatcher.group(2);
            if (TABLE_CATEGORY_NEXTBOT_PATTERN.matcher(tableBody).find()) {
                return true;
            }
        }

        if (LOCO_DESIRED_SPEED_PATTERN.matcher(code).find()) {
            return true;
        }

        boolean hasQuad = DRAW_QUAD_EASY_PATTERN.matcher(code).find();
        boolean hasChaseAudio = CREATE_SOUND_PATTERN.matcher(code).find()
                || CHASE_MUSIC_LOCAL_PATTERN.matcher(code).find();
        return hasQuad && hasChaseAudio;
    }

    /**
     * Parses a Nextbot Lua file and its referenced {@code .vmt} material into a {@link NextbotDefinition}.
     * Returns {@code null} if the script is not a Nextbot or has no usable entity identifier.
     */
    public static @Nullable NextbotDefinition parse(
            @Nullable String luaPath,
            @Nullable String luaText,
            @Nullable Function<String, String> vmtTextReader,
            @Nullable Predicate<String> assetExists,
            @Nullable String sourceAddonName
    ) {
        if (!isNextbotLua(luaText)) {
            return null;
        }
        String code = stripLuaComments(luaText);

        String listNpcKey = null;
        String listNpcName = null;
        String listNpcClass = null;
        Matcher npcMatcher = LIST_SET_NPC_PATTERN.matcher(code);
        if (npcMatcher.find()) {
            listNpcKey = npcMatcher.group(1).trim();
            String body = npcMatcher.group(2);
            listNpcName = firstGroup(TABLE_NAME_PATTERN, body);
            listNpcClass = firstGroup(TABLE_CLASS_PATTERN, body);
        }

        String id = deriveId(luaPath, listNpcClass, listNpcKey);
        if (id.isEmpty()) {
            return null;
        }

        String displayName = deriveDisplayName(id, listNpcName, code);

        // Material & VMT resolution
        String materialPath = resolveMaterialPath(id, code, assetExists);
        String baseTexturePath = "";
        boolean alphaTest = false;
        boolean translucent = false;

        if (!materialPath.isEmpty()) {
            String vmtText = null;
            if (vmtTextReader != null) {
                try {
                    vmtText = vmtTextReader.apply(materialPath);
                } catch (Exception ignored) {
                    vmtText = null;
                }
            }
            if (vmtText != null && !vmtText.isBlank()) {
                VmtParser.VmtTextResolver includeResolver = vmtTextReader != null
                        ? raw -> {
                            String norm = VmtParser.normalizeMaterialPath(raw, ".vmt");
                            try {
                                return vmtTextReader.apply(norm);
                            } catch (Exception ignored) {
                                return null;
                            }
                        }
                        : null;
                VmtParser.ParsedKeyValues kv = VmtParser.parseKeyValues(vmtText, includeResolver);
                Map<String, String> params = kv.params();
                String rawBase = params.get("$basetexture");
                if (rawBase == null || rawBase.isBlank()) {
                    rawBase = params.get("$texture");
                }
                if (rawBase != null && !rawBase.isBlank()) {
                    baseTexturePath = VmtParser.normalizeMaterialPath(rawBase, ".vtf");
                }
                alphaTest = parseVmtBool(params.get("$alphatest"));
                translucent = parseVmtBool(params.get("$translucent"));
            }
            if (baseTexturePath.isEmpty() && materialPath.endsWith(".vmt")) {
                String siblingVtf = materialPath.substring(0, materialPath.length() - 4) + ".vtf";
                if (exists(assetExists, siblingVtf)) {
                    baseTexturePath = siblingVtf;
                }
            }
        }

        // Spawn icon fallback
        String spawnIconPath = resolveSpawnIconPath(id, assetExists);

        float spriteSizeUnits = parseFloatGroup(SPRITE_SIZE_PATTERN, code, 128.0f);
        if (spriteSizeUnits <= 0.0f) {
            spriteSizeUnits = 128.0f;
        }
        float defaultSpeed = mapSourceSpeedToBlocksPerTick(extractDesiredSpeedUnits(code));
        float defaultJumpHeight = parseFloatGroup(JUMP_HEIGHT_PATTERN, code, 300.0f);
        float defaultAttackDistance = parseFloatGroup(ATTACK_DISTANCE_CVAR_PATTERN, code,
                parseFloatGroup(ATTACK_DISTANCE_FIELD_PATTERN, code, 80.0f));

        String chaseSoundPath = resolveExistingSound(extractChaseSoundRaw(code), assetExists);
        String jumpSoundPath = resolveExistingSound(firstGroup(JUMP_SOUND_PATTERN, code), assetExists);
        String jumpHighSoundPath = resolveExistingSound(firstGroup(JUMP_HIGH_SOUND_PATTERN, code), assetExists);
        List<String> tauntSounds = extractExistingTauntSounds(code, assetExists);

        float musicCutoff = parseFloatGroup(MUSIC_CUTOFF_PATTERN, code, 1000.0f);
        float musicPanic = parseFloatGroup(MUSIC_PANIC_PATTERN, code, 200.0f);

        return new NextbotDefinition(
                id,
                displayName,
                materialPath,
                baseTexturePath,
                spawnIconPath,
                alphaTest,
                translucent,
                spriteSizeUnits,
                defaultSpeed,
                defaultJumpHeight,
                defaultAttackDistance,
                chaseSoundPath,
                jumpSoundPath,
                jumpHighSoundPath,
                tauntSounds,
                musicCutoff,
                musicPanic,
                sourceAddonName != null ? sourceAddonName : ""
        );
    }

    /**
     * Converts Source Locomotion desired speed (units/sec) to Minecraft blocks/tick:
     * {@code 650 -> 0.34}, {@code 500 -> 0.28}, clamped to {@code [0.05, 1.5]}.
     */
    public static float mapSourceSpeedToBlocksPerTick(float sourceSpeedUnits) {
        if (!Float.isFinite(sourceSpeedUnits) || sourceSpeedUnits <= 0.0f) {
            return 0.34f;
        }
        float mapped = sourceSpeedUnits <= 500.0f
                ? sourceSpeedUnits * (0.28f / 500.0f)
                : 0.28f + (sourceSpeedUnits - 500.0f) * 0.0004f;
        return Math.max(NextbotConfig.MIN_SPEED, Math.min(NextbotConfig.MAX_SPEED, mapped));
    }

    /**
     * Normalizes a Garry's Mod {@code Sound("...")} path into a VFS {@code sound/...} path.
     */
    public static String normalizeSoundPath(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String norm = SourceVfs.normalize(rawPath);
        while (norm.startsWith("./")) {
            norm = norm.substring(2);
        }
        // Strip Source sound prefix flags (*, #, @, ^, >, <, !)
        while (!norm.isEmpty() && "*#@^><!~".indexOf(norm.charAt(0)) >= 0) {
            norm = norm.substring(1);
        }
        if (norm.isEmpty()) {
            return "";
        }
        if (!norm.startsWith("sound/")) {
            norm = "sound/" + norm;
        }
        return norm;
    }

    static boolean isNextbotBaseClass(String lowerBase) {
        return lowerBase.equals("base_nextbot")
                || lowerBase.equals("drgbase_nextbot")
                || lowerBase.startsWith("nb_")
                || lowerBase.contains("nextbot");
    }

    static String stripLuaComments(String lua) {
        StringBuilder out = new StringBuilder(lua.length());
        int n = lua.length();
        int i = 0;
        while (i < n) {
            char c = lua.charAt(i);
            // String literals: preserve verbatim so "--" inside URLs/paths isn't stripped
            if (c == '"' || c == '\'') {
                char quote = c;
                out.append(c);
                i++;
                while (i < n) {
                    char ch = lua.charAt(i++);
                    out.append(ch);
                    if (ch == '\\' && i < n) {
                        out.append(lua.charAt(i++));
                    } else if (ch == quote) {
                        break;
                    }
                }
                continue;
            }
            // Comments: -- or --[=[ ... ]=]
            if (c == '-' && i + 1 < n && lua.charAt(i + 1) == '-') {
                i += 2;
                int eqCount = matchLongBracketOpen(lua, i);
                if (eqCount >= 0) {
                    int closeStart = findLongBracketClose(lua, i + 2 + eqCount, eqCount);
                    if (closeStart < 0) {
                        break;
                    }
                    // Preserve newlines so line-anchored patterns stay clean
                    for (int k = i; k < closeStart; k++) {
                        if (lua.charAt(k) == '\n') {
                            out.append('\n');
                        }
                    }
                    i = closeStart + 2 + eqCount;
                } else {
                    while (i < n && lua.charAt(i) != '\n' && lua.charAt(i) != '\r') {
                        i++;
                    }
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int matchLongBracketOpen(String s, int pos) {
        if (pos >= s.length() || s.charAt(pos) != '[') {
            return -1;
        }
        int eq = 0;
        int i = pos + 1;
        while (i < s.length() && s.charAt(i) == '=') {
            eq++;
            i++;
        }
        return (i < s.length() && s.charAt(i) == '[') ? eq : -1;
    }

    private static int findLongBracketClose(String s, int start, int eqCount) {
        int n = s.length();
        for (int i = start; i + 1 + eqCount < n; i++) {
            if (s.charAt(i) != ']') {
                continue;
            }
            boolean match = true;
            for (int k = 1; k <= eqCount; k++) {
                if (s.charAt(i + k) != '=') {
                    match = false;
                    break;
                }
            }
            if (match && s.charAt(i + 1 + eqCount) == ']') {
                return i;
            }
        }
        return -1;
    }

    private static String deriveId(@Nullable String luaPath, @Nullable String listNpcClass, @Nullable String listNpcKey) {
        String candidate = null;
        if (luaPath != null && !luaPath.isBlank()) {
            String norm = SourceVfs.normalize(luaPath);
            if (norm.startsWith("lua/entities/")) {
                String rest = norm.substring("lua/entities/".length());
                int slash = rest.indexOf('/');
                if (slash > 0) {
                    candidate = rest.substring(0, slash);
                } else if (rest.endsWith(".lua")) {
                    candidate = rest.substring(0, rest.length() - 4);
                } else {
                    candidate = rest;
                }
            } else {
                int slash = norm.lastIndexOf('/');
                String file = slash >= 0 ? norm.substring(slash + 1) : norm;
                if (file.endsWith(".lua")) {
                    file = file.substring(0, file.length() - 4);
                }
                if (!file.equals("shared") && !file.equals("init") && !file.equals("cl_init")) {
                    candidate = file;
                }
            }
        }
        if ((candidate == null || candidate.isBlank()) && listNpcClass != null && !listNpcClass.isBlank()) {
            candidate = listNpcClass;
        }
        if ((candidate == null || candidate.isBlank()) && listNpcKey != null && !listNpcKey.isBlank()) {
            candidate = listNpcKey;
        }
        return NextbotConfig.sanitizeId(candidate);
    }

    private static String deriveDisplayName(String id, @Nullable String listNpcName, String code) {
        String raw = listNpcName;
        if (raw == null || raw.isBlank()) {
            Matcher langMatcher = LANGUAGE_ADD_PATTERN.matcher(code);
            while (langMatcher.find()) {
                String key = NextbotConfig.sanitizeId(langMatcher.group(1));
                if (key.equals(id)) {
                    raw = langMatcher.group(2);
                    break;
                }
            }
        }
        if (raw == null || raw.isBlank()) {
            raw = firstGroup(PRINT_NAME_PATTERN, code);
        }

        if (raw != null && !raw.isBlank()) {
            String trimmed = raw.trim();
            String strippedId = stripNpcPrefix(id);
            String trimmedLower = trimmed.toLowerCase(Locale.ROOT);
            if (trimmedLower.equals(id) || trimmedLower.equals(strippedId)) {
                return prettifyIdentifier(strippedId);
            }
            if (trimmed.indexOf('_') >= 0) {
                return prettifyIdentifier(trimmed);
            }
            return trimmed;
        }
        return prettifyIdentifier(stripNpcPrefix(id));
    }

    private static String stripNpcPrefix(String id) {
        if (id.startsWith("npc_") && id.length() > 4) {
            return id.substring(4);
        }
        if (id.startsWith("nb_") && id.length() > 3) {
            return id.substring(3);
        }
        return id;
    }

    private static String prettifyIdentifier(String raw) {
        String[] parts = raw.split("[_\\-\\s]+");
        StringBuilder sb = new StringBuilder(raw.length());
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
        return sb.isEmpty() ? raw : sb.toString();
    }

    private static String resolveMaterialPath(String id, String code, @Nullable Predicate<String> assetExists) {
        Matcher m = MATERIAL_CALL_PATTERN.matcher(code);
        String firstFallback = "";
        while (m.find()) {
            String raw = m.group(1).trim();
            if (raw.isEmpty() || raw.toLowerCase(Locale.ROOT).contains("killicon")) {
                continue;
            }
            String normVmt = VmtParser.normalizeMaterialPath(raw, ".vmt");
            if (assetExists == null || assetExists.test(normVmt)) {
                return normVmt;
            }
            if (firstFallback.isEmpty()) {
                firstFallback = normVmt;
            }
        }
        if (!firstFallback.isEmpty()) {
            return firstFallback;
        }
        String stripped = stripNpcPrefix(id);
        List<String> candidates = List.of(
                "materials/" + id + "/" + stripped + ".vmt",
                "materials/" + id + "/" + id + ".vmt",
                "materials/" + stripped + "/" + stripped + ".vmt"
        );
        for (String candidate : candidates) {
            if (exists(assetExists, candidate)) {
                return candidate;
            }
        }
        return "";
    }

    private static String resolveSpawnIconPath(String id, @Nullable Predicate<String> assetExists) {
        if (assetExists == null) {
            return "";
        }
        List<String> candidates = List.of(
                "materials/entities/" + id + ".png",
                "materials/entities/" + id + ".jpg"
        );
        for (String candidate : candidates) {
            if (exists(assetExists, candidate)) {
                return candidate;
            }
        }
        return "";
    }

    private static float extractDesiredSpeedUnits(String code) {
        Matcher m = DESIRED_SPEED_CALL_PATTERN.matcher(code);
        if (!m.find()) {
            return 650.0f;
        }
        String expr = readBalancedParensContent(code, m.end());
        if (expr.isEmpty()) {
            return 650.0f;
        }
        Matcher sp = SINGLEPLAYER_SPEED_PATTERN.matcher(expr);
        if (sp.find()) {
            return parseFloatSafe(sp.group(1), 650.0f);
        }
        Matcher num = NUMBER_PATTERN.matcher(expr);
        if (num.find()) {
            return parseFloatSafe(num.group(1), 650.0f);
        }
        return 650.0f;
    }

    private static String readBalancedParensContent(String s, int startAfterOpen) {
        int depth = 1;
        int n = s.length();
        for (int i = startAfterOpen; i < n; i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return s.substring(startAfterOpen, i).trim();
                }
            } else if (c == '\n' && depth == 1 && i - startAfterOpen > 160) {
                break;
            }
        }
        return "";
    }

    private static @Nullable String extractChaseSoundRaw(String code) {
        String local = firstGroup(CHASE_MUSIC_LOCAL_PATTERN, code);
        if (local != null && !local.isBlank()) {
            return local;
        }
        String field = firstGroup(CHASE_SOUND_FIELD_PATTERN, code);
        if (field != null && !field.isBlank()) {
            return field;
        }
        return firstGroup(CREATE_SOUND_LITERAL_PATTERN, code);
    }

    private static String resolveExistingSound(@Nullable String rawPath, @Nullable Predicate<String> assetExists) {
        String norm = normalizeSoundPath(rawPath);
        if (norm.isEmpty()) {
            return "";
        }
        if (assetExists == null || assetExists.test(norm)) {
            return norm;
        }
        return "";
    }

    private static List<String> extractExistingTauntSounds(String code, @Nullable Predicate<String> assetExists) {
        Matcher blockMatcher = TAUNT_SOUNDS_BLOCK_PATTERN.matcher(code);
        if (!blockMatcher.find()) {
            return List.of();
        }
        String body = blockMatcher.group(1);
        Set<String> unique = new LinkedHashSet<>();
        Matcher q = QUOTED_STRING_PATTERN.matcher(body);
        while (q.find()) {
            String resolved = resolveExistingSound(q.group(1), assetExists);
            if (!resolved.isEmpty()) {
                unique.add(resolved);
            }
        }
        return unique.isEmpty() ? List.of() : new ArrayList<>(unique);
    }

    private static boolean exists(@Nullable Predicate<String> assetExists, String path) {
        if (assetExists == null || path == null || path.isEmpty()) {
            return false;
        }
        try {
            return assetExists.test(path);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean parseVmtBool(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String s = value.trim();
        if (s.equalsIgnoreCase("true") || s.equals("1")) {
            return true;
        }
        try {
            return Float.parseFloat(s) != 0.0f;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static @Nullable String firstGroup(Pattern pattern, String input) {
        Matcher m = pattern.matcher(input);
        return m.find() ? m.group(1) : null;
    }

    private static float parseFloatGroup(Pattern pattern, String input, float fallback) {
        String g = firstGroup(pattern, input);
        return g != null ? parseFloatSafe(g, fallback) : fallback;
    }

    private static float parseFloatSafe(String raw, float fallback) {
        try {
            float v = Float.parseFloat(raw.trim());
            return Float.isFinite(v) ? v : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
