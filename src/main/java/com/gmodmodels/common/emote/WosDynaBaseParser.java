package com.gmodmodels.common.emote;

import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java, server-safe native emulation of Garry's Mod {@code [wOS] DynaBase}
 * (Steam Workshop {@code 2916561591}) Lua animation registration APIs.
 *
 * <p>Supports both standard DynaBase registration contracts used by external animation/emote packs:
 * <ol>
 *   <li>{@code hook.Add("PreLoadAnimations", ..., function(gender) IncludeModel("models/...") end)}</li>
 *   <li>{@code wOS.DynaBase:RegisterSource({ Name = "...", Type = ..., Core = ..., Male = "...", Female = "...", Zombie = "...", Shared = "..." })}</li>
 * </ol>
 *
 * <p>Automatically filters out {@code Core = true} base packs, {@code WOS_DYNABASE.REANIMATION}
 * stock locomotion replacers, DynaBase binary-patch template stubs ({@code models/{m,f,z}_anm.mdl},
 * {@code models/player/wiltos/anim_dynamic_*}, {@code data/wos/dynabase/*}), and relocated GMod stock locomotion
 * archives ({@code models/{m,f,z}_wos.mdl}).
 */
public final class WosDynaBaseParser {

    public enum GenderHint {
        MALE(4),
        SHARED(3),
        FEMALE(2),
        ZOMBIE(1),
        UNKNOWN(0);

        private final int mergePriority;

        GenderHint(int mergePriority) {
            this.mergePriority = mergePriority;
        }

        /**
         * Merges two gender hints for the same MDL path, preferring {@code MALE}/{@code SHARED}
         * over {@code FEMALE}/{@code ZOMBIE}/{@code UNKNOWN} so shared male+zombie MDLs retain
         * their primary skeleton preference.
         */
        public static GenderHint prefer(@Nullable GenderHint existing, @Nullable GenderHint incoming) {
            GenderHint a = existing != null ? existing : UNKNOWN;
            GenderHint b = incoming != null ? incoming : UNKNOWN;
            return b.mergePriority > a.mergePriority ? b : a;
        }
    }

    public record DynaBaseRegistry(
            Set<String> registeredMdlPaths,
            Map<String, String> sourceNameByMdlPath,
            Map<String, GenderHint> genderByMdlPath
    ) {
        public static final DynaBaseRegistry EMPTY = new DynaBaseRegistry(Set.of(), Map.of(), Map.of());

        public DynaBaseRegistry {
            registeredMdlPaths = registeredMdlPaths != null
                    ? Collections.unmodifiableSet(new LinkedHashSet<>(registeredMdlPaths))
                    : Set.of();
            sourceNameByMdlPath = sourceNameByMdlPath != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(sourceNameByMdlPath))
                    : Map.of();
            genderByMdlPath = genderByMdlPath != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(genderByMdlPath))
                    : Map.of();
        }
    }

    private static final Set<String> DYNA_BASE_STUB_OR_STOCK_MDLS = Set.of(
            "models/m_anm.mdl",
            "models/f_anm.mdl",
            "models/z_anm.mdl",
            "models/m_wos.mdl",
            "models/f_wos.mdl",
            "models/z_wos.mdl"
    );

    private static final Pattern REGISTER_SOURCE_CALL = Pattern.compile(
            "wOS\\s*\\.\\s*DynaBase\\s*[:.]\\s*RegisterSource\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LOCAL_TABLE_DECL = Pattern.compile(
            "\\blocal\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*\\{"
    );

    private static final Pattern PRELOAD_HOOK_CALL = Pattern.compile(
            "hook\\s*\\.\\s*Add\\s*\\(\\s*(['\"])PreLoadAnimations\\1\\s*,\\s*(?:(['\"])([^'\"]*)\\2|[^,]+)\\s*,",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern INCLUDE_MODEL_CALL = Pattern.compile(
            "\\bIncludeModel\\s*\\(\\s*(['\"])([^'\"]+)\\1\\s*\\)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TABLE_FIELD_ASSIGN = Pattern.compile(
            "(?:\\[\\s*(['\"])([A-Za-z_][A-Za-z0-9_]*)\\1\\s*]|\\b([A-Za-z_][A-Za-z0-9_]*)\\b)\\s*=\\s*"
    );

    private static final Pattern QUOTED_STRING = Pattern.compile("(['\"])((?:\\\\.|(?!\\1).)*)\\1");

    private static final Pattern GENDER_BRANCH_PATTERN = Pattern.compile(
            "WOS_DYNABASE\\s*\\.\\s*(MALE|FEMALE|ZOMBIE|SHARED)\\b|\\bgender\\s*==\\s*(?:([1-4])\\b|(['\"])(male|female|zombie|shared)\\3)",
            Pattern.CASE_INSENSITIVE
    );

    private WosDynaBaseParser() {
    }

    /**
     * Returns {@code true} if {@code path} is a wOS DynaBase stub pointer MDL, relocated GMod stock
     * locomotion MDL, or runtime {@code data/wos/dynabase/*} binary-patch file that must never be
     * indexed as a playable emote pack or renderable playermodel/prop.
     */
    public static boolean isDynaBaseStubOrStockMdl(@Nullable String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String norm = SourceVfs.normalize(path);
        if (norm.isEmpty()) {
            return false;
        }
        if (norm.startsWith("data/wos/dynabase/")
                || norm.startsWith("wos/dynabase/")
                || norm.startsWith("models/player/wiltos/anim_dynamic_")) {
            return true;
        }
        if (DYNA_BASE_STUB_OR_STOCK_MDLS.contains(norm)) {
            return true;
        }
        // Also catch unprefixed variants like "m_anm.mdl" or "player/wiltos/anim_dynamic_..."
        if (!norm.startsWith("models/")) {
            String withModels = "models/" + norm;
            if (withModels.startsWith("models/player/wiltos/anim_dynamic_")
                    || DYNA_BASE_STUB_OR_STOCK_MDLS.contains(withModels)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Normalizes an MDL path referenced from Lua or {@code $includemodel} to a lowercase,
     * forward-slash VFS path prefixed with {@code models/} (unless it is a {@code data/} path).
     */
    public static String normalizeMdlPath(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String norm = SourceVfs.normalize(rawPath);
        if (norm.isEmpty()) {
            return "";
        }
        if (!norm.startsWith("models/") && !norm.startsWith("data/")) {
            norm = "models/" + norm;
        }
        return norm;
    }

    /**
     * Scans all {@code .lua} files in {@code vfs} (including {@code lua/autorun/**} and
     * {@code lua/wos/dynabase/registers/**}) for wOS DynaBase animation source registrations.
     */
    public static DynaBaseRegistry discover(@Nullable SourceVfs vfs) {
        if (vfs == null) {
            return DynaBaseRegistry.EMPTY;
        }
        List<String> luaPaths = vfs.listAllPathsWithSuffix(".lua");
        if (luaPaths.isEmpty()) {
            return DynaBaseRegistry.EMPTY;
        }

        Set<String> registeredMdls = new LinkedHashSet<>();
        Map<String, String> sourceNames = new LinkedHashMap<>();
        Map<String, GenderHint> genders = new LinkedHashMap<>();

        for (String luaPath : luaPaths) {
            if (isDynaBaseCoreLua(luaPath)) {
                continue;
            }
            byte[] bytes = vfs.readBytesByVirtualPath(luaPath);
            if (bytes == null || bytes.length == 0) {
                continue;
            }
            String luaText = new String(bytes, StandardCharsets.UTF_8);
            if (!mightContainDynaBaseApi(luaText)) {
                continue;
            }
            parseLuaInto(luaText, luaPath, registeredMdls, sourceNames, genders);
        }

        if (registeredMdls.isEmpty()) {
            return DynaBaseRegistry.EMPTY;
        }
        return new DynaBaseRegistry(registeredMdls, sourceNames, genders);
    }

    /**
     * Parses a single Lua script for wOS DynaBase {@code PreLoadAnimations}/{@code IncludeModel}
     * and {@code wOS.DynaBase:RegisterSource} registrations.
     */
    public static DynaBaseRegistry parseLua(@Nullable String luaText, @Nullable String luaVirtualPath) {
        if (luaText == null || luaText.isBlank()) {
            return DynaBaseRegistry.EMPTY;
        }
        if (luaVirtualPath != null && isDynaBaseCoreLua(SourceVfs.normalize(luaVirtualPath))) {
            return DynaBaseRegistry.EMPTY;
        }
        Set<String> registeredMdls = new LinkedHashSet<>();
        Map<String, String> sourceNames = new LinkedHashMap<>();
        Map<String, GenderHint> genders = new LinkedHashMap<>();
        parseLuaInto(luaText, luaVirtualPath != null ? luaVirtualPath : "", registeredMdls, sourceNames, genders);
        if (registeredMdls.isEmpty()) {
            return DynaBaseRegistry.EMPTY;
        }
        return new DynaBaseRegistry(registeredMdls, sourceNames, genders);
    }

    private static boolean isDynaBaseCoreLua(String normalizedLuaPath) {
        return normalizedLuaPath.startsWith("lua/wos/dynabase/core/")
                || normalizedLuaPath.startsWith("lua/wos/dynabase/loader/")
                || normalizedLuaPath.equals("lua/autorun/wiltos_dynabase_loader.lua");
    }

    private static boolean mightContainDynaBaseApi(String luaText) {
        return luaText.contains("IncludeModel")
                || luaText.contains("RegisterSource")
                || luaText.contains("PreLoadAnimations")
                || luaText.contains("includemodel")
                || luaText.contains("registersource");
    }

    private static void parseLuaInto(
            String rawLua,
            String luaPath,
            Set<String> registeredMdls,
            Map<String, String> sourceNames,
            Map<String, GenderHint> genders
    ) {
        String code = stripCommentsPreservingStrings(rawLua);

        // 1. Parse wOS.DynaBase:RegisterSource({ ... }) and RegisterSource(localTableVar)
        Map<String, String> localTableBodies = collectLocalTableBodies(code);
        parseRegisterSourceCalls(code, localTableBodies, registeredMdls, sourceNames, genders);

        // 2. Parse hook.Add("PreLoadAnimations", ...) and any IncludeModel("models/...") calls
        parsePreLoadAndIncludeModelCalls(code, luaPath, registeredMdls, sourceNames, genders);
    }

    private static Map<String, String> collectLocalTableBodies(String code) {
        Map<String, String> tables = new LinkedHashMap<>();
        Matcher m = LOCAL_TABLE_DECL.matcher(code);
        while (m.find()) {
            String varName = m.group(1);
            int braceOpen = m.end() - 1;
            int braceClose = findMatchingDelimiter(code, braceOpen, '{', '}');
            if (braceClose > braceOpen) {
                tables.put(varName, code.substring(braceOpen + 1, braceClose));
            }
        }
        return tables;
    }

    private static void parseRegisterSourceCalls(
            String code,
            Map<String, String> localTableBodies,
            Set<String> registeredMdls,
            Map<String, String> sourceNames,
            Map<String, GenderHint> genders
    ) {
        Matcher m = REGISTER_SOURCE_CALL.matcher(code);
        while (m.find()) {
            int argStart = skipWhitespace(code, m.end());
            if (argStart >= code.length()) {
                continue;
            }
            String tableBody = null;
            if (code.charAt(argStart) == '{') {
                int braceClose = findMatchingDelimiter(code, argStart, '{', '}');
                if (braceClose > argStart) {
                    tableBody = code.substring(argStart + 1, braceClose);
                }
            } else if (Character.isJavaIdentifierStart(code.charAt(argStart))) {
                int idEnd = argStart;
                while (idEnd < code.length() && (Character.isLetterOrDigit(code.charAt(idEnd)) || code.charAt(idEnd) == '_')) {
                    idEnd++;
                }
                String varName = code.substring(argStart, idEnd);
                tableBody = localTableBodies.get(varName);
            }
            if (tableBody == null || tableBody.isBlank()) {
                continue;
            }
            parseRegisterSourceTableBody(tableBody, registeredMdls, sourceNames, genders);
        }
    }

    private static void parseRegisterSourceTableBody(
            String body,
            Set<String> registeredMdls,
            Map<String, String> sourceNames,
            Map<String, GenderHint> genders
    ) {
        String sourceName = "";
        boolean isCore = false;
        boolean isReanimation = false;
        Map<GenderHint, List<String>> modelsByGender = new LinkedHashMap<>();

        int pos = 0;
        int len = body.length();
        while (pos < len) {
            // Skip separators and whitespace
            while (pos < len && (Character.isWhitespace(body.charAt(pos)) || body.charAt(pos) == ',' || body.charAt(pos) == ';')) {
                pos++;
            }
            if (pos >= len) {
                break;
            }

            Matcher fieldMatcher = TABLE_FIELD_ASSIGN.matcher(body);
            fieldMatcher.region(pos, len);
            if (!fieldMatcher.lookingAt()) {
                // Skip to next comma/semicolon at top level
                pos = skipToNextFieldSeparator(body, pos);
                continue;
            }

            String key = fieldMatcher.group(2) != null ? fieldMatcher.group(2) : fieldMatcher.group(3);
            String keyLower = key != null ? key.toLowerCase(Locale.ROOT) : "";
            int valStart = fieldMatcher.end();
            int valEnd = findValueEnd(body, valStart);
            String rawValue = body.substring(valStart, valEnd).trim();
            pos = valEnd;

            switch (keyLower) {
                case "name" -> {
                    String s = extractFirstQuotedString(rawValue);
                    if (!s.isBlank()) {
                        sourceName = s.trim();
                    }
                }
                case "core" -> {
                    if (rawValue.equalsIgnoreCase("true")) {
                        isCore = true;
                    }
                }
                case "type" -> {
                    String upper = rawValue.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
                    if (upper.contains("REANIMATION") || upper.equals("2")) {
                        isReanimation = true;
                    }
                }
                case "male" -> collectMdlPathsFromValue(rawValue, GenderHint.MALE, modelsByGender);
                case "female" -> collectMdlPathsFromValue(rawValue, GenderHint.FEMALE, modelsByGender);
                case "zombie" -> collectMdlPathsFromValue(rawValue, GenderHint.ZOMBIE, modelsByGender);
                case "shared" -> collectMdlPathsFromValue(rawValue, GenderHint.SHARED, modelsByGender);
                default -> {
                    // Ignore Icon, WorkshopID, ServerValid, etc.
                }
            }
        }

        if (isCore || isReanimation) {
            return;
        }

        for (Map.Entry<GenderHint, List<String>> entry : modelsByGender.entrySet()) {
            GenderHint gender = entry.getKey();
            for (String mdl : entry.getValue()) {
                registeredMdls.add(mdl);
                genders.merge(mdl, gender, GenderHint::prefer);
                if (!sourceName.isBlank()) {
                    // RegisterSource Name is authoritative over filename/hook fallbacks
                    sourceNames.put(mdl, sourceName);
                }
            }
        }
    }

    private static void collectMdlPathsFromValue(
            String rawValue,
            GenderHint gender,
            Map<GenderHint, List<String>> out
    ) {
        List<String> strings = extractAllQuotedStrings(rawValue);
        for (String raw : strings) {
            String norm = normalizeMdlPath(raw);
            if (!norm.endsWith(".mdl") || isDynaBaseStubOrStockMdl(norm)) {
                continue;
            }
            out.computeIfAbsent(gender, k -> new ArrayList<>()).add(norm);
        }
    }

    private static void parsePreLoadAndIncludeModelCalls(
            String code,
            String luaPath,
            Set<String> registeredMdls,
            Map<String, String> sourceNames,
            Map<String, GenderHint> genders
    ) {
        // First collect any explicit PreLoadAnimations hook name (for fallback category naming)
        String hookFallbackName = "";
        Matcher hookMatcher = PRELOAD_HOOK_CALL.matcher(code);
        if (hookMatcher.find()) {
            String hookId = hookMatcher.group(3);
            if (hookId != null && !hookId.isBlank()) {
                hookFallbackName = cleanFallbackSourceName(hookId);
            }
        }
        if (hookFallbackName.isBlank() && luaPath != null && !luaPath.isBlank()) {
            hookFallbackName = deriveSourceNameFromLuaPath(luaPath);
        }

        // Quick scan check
        if (!INCLUDE_MODEL_CALL.matcher(code).find()) {
            return;
        }

        // Line-by-line branch tracking handles if / elseif / else / end gender guards cleanly
        String[] lines = code.split("\\r?\\n");
        GenderHint currentBranchGender = GenderHint.UNKNOWN;
        boolean insideGenderIf = false;
        boolean inPreLoadHook = false;
        int nestedBlocksInGenderIf = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.contains("PreLoadAnimations")) {
                inPreLoadHook = true;
            }

            // Detect gender conditions on if / elseif lines
            Matcher genderMatcher = GENDER_BRANCH_PATTERN.matcher(trimmed);
            boolean hasIf = containsKeyword(trimmed, "if");
            boolean hasElseIf = containsKeyword(trimmed, "elseif");
            boolean hasElse = !hasElseIf && containsKeyword(trimmed, "else");

            if ((hasIf || hasElseIf) && genderMatcher.find()) {
                GenderHint parsedGender = parseGenderMatch(genderMatcher);
                // If multiple genders appear on the same condition (e.g. MALE or FEMALE), treat as SHARED
                if (genderMatcher.find()) {
                    GenderHint second = parseGenderMatch(genderMatcher);
                    if (second != parsedGender) {
                        parsedGender = GenderHint.SHARED;
                    }
                }
                currentBranchGender = parsedGender;
                insideGenderIf = true;
                if (hasIf) {
                    nestedBlocksInGenderIf = 0;
                }
            } else if (hasElse && insideGenderIf && nestedBlocksInGenderIf == 0) {
                currentBranchGender = GenderHint.UNKNOWN;
            } else if (hasIf && insideGenderIf) {
                nestedBlocksInGenderIf++;
            }

            // Extract any IncludeModel("...") calls on this line
            Matcher incMatcher = INCLUDE_MODEL_CALL.matcher(trimmed);
            while (incMatcher.find()) {
                String rawMdl = incMatcher.group(2);
                String norm = normalizeMdlPath(rawMdl);
                if (!norm.endsWith(".mdl") || isDynaBaseStubOrStockMdl(norm)) {
                    continue;
                }
                GenderHint hint = insideGenderIf
                        ? currentBranchGender
                        : (inPreLoadHook ? GenderHint.SHARED : GenderHint.UNKNOWN);
                registeredMdls.add(norm);
                genders.merge(norm, hint, GenderHint::prefer);
                if (!hookFallbackName.isBlank()) {
                    sourceNames.putIfAbsent(norm, hookFallbackName);
                }
            }

            // Handle single-line `if ... then IncludeModel(...) end` or block-closing `end`
            if (containsKeyword(trimmed, "end")) {
                if (insideGenderIf) {
                    if (nestedBlocksInGenderIf > 0) {
                        nestedBlocksInGenderIf--;
                    } else {
                        insideGenderIf = false;
                        currentBranchGender = GenderHint.UNKNOWN;
                    }
                }
            }
        }
    }

    private static GenderHint parseGenderMatch(Matcher m) {
        String constName = m.group(1);
        if (constName != null) {
            return switch (constName.toUpperCase(Locale.ROOT)) {
                case "MALE" -> GenderHint.MALE;
                case "FEMALE" -> GenderHint.FEMALE;
                case "ZOMBIE" -> GenderHint.ZOMBIE;
                case "SHARED" -> GenderHint.SHARED;
                default -> GenderHint.UNKNOWN;
            };
        }
        String num = m.group(2);
        if (num != null) {
            return switch (num) {
                case "1" -> GenderHint.SHARED;
                case "2" -> GenderHint.MALE;
                case "3" -> GenderHint.FEMALE;
                case "4" -> GenderHint.ZOMBIE;
                default -> GenderHint.UNKNOWN;
            };
        }
        String str = m.group(4);
        if (str != null) {
            return switch (str.toLowerCase(Locale.ROOT)) {
                case "male" -> GenderHint.MALE;
                case "female" -> GenderHint.FEMALE;
                case "zombie" -> GenderHint.ZOMBIE;
                case "shared" -> GenderHint.SHARED;
                default -> GenderHint.UNKNOWN;
            };
        }
        return GenderHint.UNKNOWN;
    }

    private static boolean containsKeyword(String text, String keyword) {
        int idx = 0;
        int kLen = keyword.length();
        while ((idx = text.indexOf(keyword, idx)) >= 0) {
            boolean leftOk = idx == 0 || !isIdentChar(text.charAt(idx - 1));
            int right = idx + kLen;
            boolean rightOk = right >= text.length() || !isIdentChar(text.charAt(right));
            if (leftOk && rightOk) {
                return true;
            }
            idx += kLen;
        }
        return false;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static String extractFirstQuotedString(String text) {
        Matcher m = QUOTED_STRING.matcher(text);
        if (m.find()) {
            return unescapeSimple(m.group(2));
        }
        return "";
    }

    private static List<String> extractAllQuotedStrings(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = QUOTED_STRING.matcher(text);
        while (m.find()) {
            String val = unescapeSimple(m.group(2));
            if (!val.isBlank()) {
                out.add(val);
            }
        }
        return out;
    }

    private static String unescapeSimple(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(i + 1);
                if (next == '"' || next == '\'' || next == '\\') {
                    sb.append(next);
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static int skipWhitespace(String s, int idx) {
        while (idx < s.length() && Character.isWhitespace(s.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static int findMatchingDelimiter(String s, int openIdx, char openChar, char closeChar) {
        int depth = 0;
        boolean inQuote = false;
        char quoteChar = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuote) {
                if (c == '\\' && i + 1 < s.length()) {
                    i++;
                } else if (c == quoteChar) {
                    inQuote = false;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                inQuote = true;
                quoteChar = c;
            } else if (c == openChar) {
                depth++;
            } else if (c == closeChar) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findValueEnd(String s, int start) {
        int braceDepth = 0;
        int parenDepth = 0;
        int bracketDepth = 0;
        boolean inQuote = false;
        char quoteChar = 0;
        int i = start;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (inQuote) {
                if (c == '\\' && i + 1 < s.length()) {
                    i += 2;
                    continue;
                }
                if (c == quoteChar) {
                    inQuote = false;
                }
                i++;
                continue;
            }
            if (c == '"' || c == '\'') {
                inQuote = true;
                quoteChar = c;
            } else if (c == '{') {
                braceDepth++;
            } else if (c == '}') {
                if (braceDepth == 0) {
                    return i;
                }
                braceDepth--;
            } else if (c == '(') {
                parenDepth++;
            } else if (c == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
            } else if (c == '[') {
                bracketDepth++;
            } else if (c == ']') {
                if (bracketDepth > 0) {
                    bracketDepth--;
                }
            } else if ((c == ',' || c == ';') && braceDepth == 0 && parenDepth == 0 && bracketDepth == 0) {
                return i;
            }
            i++;
        }
        return i;
    }

    private static int skipToNextFieldSeparator(String s, int start) {
        int end = findValueEnd(s, start);
        return end < s.length() ? end + 1 : end;
    }

    /**
     * Strips Lua ({@code --}, {@code --[[...]]}) and GLua ({@code //}, {@code /*...*&#47;}) comments
     * while preserving line breaks and string literals.
     */
    public static String stripCommentsPreservingStrings(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            // Quoted string literal
            if (c == '"' || c == '\'') {
                char quote = c;
                out.append(c);
                i++;
                while (i < n) {
                    char sc = src.charAt(i);
                    out.append(sc);
                    if (sc == '\\' && i + 1 < n) {
                        i++;
                        out.append(src.charAt(i));
                    } else if (sc == quote) {
                        i++;
                        break;
                    }
                    i++;
                }
                continue;
            }
            // Lua comment -- or --[[ ... ]]
            if (c == '-' && i + 1 < n && src.charAt(i + 1) == '-') {
                if (i + 3 < n && src.charAt(i + 2) == '[' && src.charAt(i + 3) == '[') {
                    int close = src.indexOf("]]", i + 4);
                    int end = close >= 0 ? close + 2 : n;
                    appendNewlinesOnly(src, i, end, out);
                    i = end;
                } else {
                    while (i < n && src.charAt(i) != '\n') {
                        i++;
                    }
                }
                continue;
            }
            // GLua C++ line comment //
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            // GLua C block comment /* ... */
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                int close = src.indexOf("*/", i + 2);
                int end = close >= 0 ? close + 2 : n;
                appendNewlinesOnly(src, i, end, out);
                i = end;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static void appendNewlinesOnly(String src, int from, int to, StringBuilder out) {
        for (int k = from; k < to; k++) {
            if (src.charAt(k) == '\n') {
                out.append('\n');
            }
        }
    }

    private static String deriveSourceNameFromLuaPath(String luaPath) {
        String norm = SourceVfs.normalize(luaPath);
        int slash = norm.lastIndexOf('/');
        String file = slash >= 0 ? norm.substring(slash + 1) : norm;
        int dot = file.lastIndexOf('.');
        String stem = dot > 0 ? file.substring(0, dot) : file;
        return cleanFallbackSourceName(stem);
    }

    private static String cleanFallbackSourceName(String raw) {
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        // Strip common wOS / DynaBase technical prefixes for nicer category display
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("wos.dynabase.")) {
            s = s.substring("wos.dynabase.".length());
        } else if (lower.startsWith("wos_dynabase_")) {
            s = s.substring("wos_dynabase_".length());
        } else if (lower.startsWith("wos_")) {
            s = s.substring("wos_".length());
        }
        if (s.isBlank()) {
            return "";
        }
        // If already human-formatted with spaces, keep as-is
        if (s.contains(" ")) {
            return s.trim();
        }
        String[] parts = s.split("[_\\-.]+");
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
        return sb.toString();
    }
}
