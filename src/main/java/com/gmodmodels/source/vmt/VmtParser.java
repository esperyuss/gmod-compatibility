package com.gmodmodels.source.vmt;

import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceTextureData;
import com.gmodmodels.source.vfs.SourceVfs;
import com.gmodmodels.source.vtf.SourceStockTextures;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Source Engine Valve Material Type ({@code .vmt}) KeyValues parser.
 *
 * <p>Supports {@code // } comments, quoted/unquoted tokens, nested blocks, {@code patch} inheritance
 * ({@code include}, {@code insert}, {@code replace}), {@code proxies { PlayerColor ... }}, and
 * {@code VertexLitGeneric} shader parameters.
 */
public final class VmtParser {
    private static final int MAX_PATCH_DEPTH = 8;
    private static final List<String> DX9_FALLBACK_BLOCKS = List.of(
            "vertexlitgeneric_dx9",
            "unlitgeneric_dx9",
            "eyerefract_dx9",
            "eyes_dx9",
            ">=dx90"
    );

    @FunctionalInterface
    public interface TextureResolver {
        @Nullable SourceTextureData resolve(String texturePath);
    }

    @FunctionalInterface
    public interface VmtTextResolver {
        @Nullable String resolveVmt(String vmtPath);
    }

    public record ParsedKeyValues(
            String shaderName,
            Map<String, String> params,
            boolean hasPlayerColorProxy
    ) {
    }

    private VmtParser() {
    }

    public static ParsedKeyValues parseKeyValues(String vmtText, @Nullable VmtTextResolver includeResolver) {
        return parseKeyValuesInternal(vmtText, includeResolver, new HashSet<>(), 0);
    }

    public static SourceMaterial parseMaterial(
            String materialName,
            String vmtText,
            @Nullable VmtTextResolver includeResolver,
            @Nullable TextureResolver textureResolver
    ) {
        ParsedKeyValues kv = parseKeyValues(vmtText, includeResolver);
        SourceMaterial.Builder builder = SourceMaterial.builder(materialName)
                .shaderName(kv.shaderName())
                .hasPlayerColorProxy(kv.hasPlayerColorProxy());

        Map<String, String> p = kv.params();
        boolean refractShader = isRefractShader(kv.shaderName());
        boolean eyeRefractShader = isEyeRefractShader(kv.shaderName());
        boolean eyesShader = isEyesShader(kv.shaderName());

        String baseTex;
        if (eyeRefractShader) {
            baseTex = firstNonBlank(p, "$iris", "$basetexture", "$basetexture2", "$texture");
        } else if (eyesShader) {
            baseTex = firstNonBlank(p, "$basetexture", "$basetexture2", "$texture");
        } else {
            baseTex = firstNonBlank(p, "$basetexture", "$iris", "$basetexture2", "$texture");
        }
        if (baseTex == null && refractShader) {
            baseTex = p.get("$refracttinttexture");
        }
        SourceTextureData resolvedBaseTex = (textureResolver != null && baseTex != null)
                ? textureResolver.resolve(baseTex)
                : null;
        builder.baseTexture(resolvedBaseTex);

        if (eyeRefractShader || eyesShader) {
            String irisTex = p.get("$iris");
            if (irisTex != null && !irisTex.isBlank()) {
                if (irisTex.equals(baseTex)) {
                    builder.irisTexture(resolvedBaseTex);
                } else if (textureResolver != null) {
                    builder.irisTexture(textureResolver.resolve(irisTex));
                }
            }
        }

        if (refractShader) {
            if (resolvedBaseTex == null) {
                // Pure distortion/refraction materials (e.g. particle/warp1_warp) are often applied
                // to dummy placeholder arm meshes in c_models to hide them in favor of player c_arms.
                builder.noDraw(true);
            } else {
                if (!p.containsKey("$translucent")) {
                    builder.translucent(true);
                }
                if (!p.containsKey("$color2") && !p.containsKey("$color") && p.containsKey("$refracttint")) {
                    builder.color2(parseVec3(p.get("$refracttint"), new Vector3f(1.0f, 1.0f, 1.0f), true));
                }
            }
        }
        if (SourceStockTextures.isTransparentStock(resolvedBaseTex)) {
            builder.noDraw(true);
        }

        if (textureResolver != null) {
            String bumpMap = p.get("$bumpmap");
            if (bumpMap != null && !bumpMap.isBlank()) {
                builder.bumpMap(textureResolver.resolve(bumpMap));
            }
            String phongExpTex = p.get("$phongexponenttexture");
            if (phongExpTex != null && !phongExpTex.isBlank()) {
                builder.phongExponentTexture(textureResolver.resolve(phongExpTex));
            }
            String lightwarp = p.get("$lightwarptexture");
            if (lightwarp != null && !lightwarp.isBlank()) {
                builder.lightwarpTexture(textureResolver.resolve(lightwarp));
            }
            String selfIllumMask = p.get("$selfillummask");
            if (selfIllumMask != null && !selfIllumMask.isBlank()) {
                builder.selfIllumMask(textureResolver.resolve(selfIllumMask));
            }
        }

        if (p.containsKey("$halflambert")) {
            builder.halfLambert(parseBool(p.get("$halflambert")));
        }
        if (p.containsKey("$phong")) {
            builder.phong(parseBool(p.get("$phong")));
        }
        if (p.containsKey("$phongexponent")) {
            builder.phongExponent(parseFloat(p.get("$phongexponent"), 5.0f));
        }
        if (p.containsKey("$phongboost")) {
            builder.phongBoost(parseFloat(p.get("$phongboost"), 1.0f));
        }
        if (p.containsKey("$phongfresnelranges")) {
            builder.phongFresnelRanges(parseVec3(p.get("$phongfresnelranges"), new Vector3f(0.0f, 0.5f, 1.0f), false));
        }
        if (p.containsKey("$phongalbedotint")) {
            builder.phongAlbedoTint(parseBool(p.get("$phongalbedotint")));
        }
        if (p.containsKey("$phongtint")) {
            builder.phongTint(parseVec3(p.get("$phongtint"), new Vector3f(1.0f, 1.0f, 1.0f), true));
        }
        if (p.containsKey("$basemapalphaphongmask")) {
            builder.baseMapAlphaPhongMask(parseBool(p.get("$basemapalphaphongmask")));
        }
        if (p.containsKey("$rimlight")) {
            builder.rimLight(parseBool(p.get("$rimlight")));
        }
        if (p.containsKey("$rimlightexponent")) {
            builder.rimExponent(parseFloat(p.get("$rimlightexponent"), 4.0f));
        } else if (p.containsKey("$rimexponent")) {
            builder.rimExponent(parseFloat(p.get("$rimexponent"), 4.0f));
        }
        if (p.containsKey("$rimlightboost")) {
            builder.rimBoost(parseFloat(p.get("$rimlightboost"), 1.0f));
        } else if (p.containsKey("$rimboost")) {
            builder.rimBoost(parseFloat(p.get("$rimboost"), 1.0f));
        }
        if (p.containsKey("$rimmask")) {
            builder.rimMask(parseBool(p.get("$rimmask")));
        }
        if (p.containsKey("$selfillum")) {
            builder.selfIllum(parseBool(p.get("$selfillum")));
        }
        if (p.containsKey("$selfillumtint")) {
            builder.selfIllumTint(parseVec3(p.get("$selfillumtint"), new Vector3f(1.0f, 1.0f, 1.0f), true));
        }
        if (p.containsKey("$translucent")) {
            builder.translucent(parseBool(p.get("$translucent")));
        }
        if (p.containsKey("$alphatest")) {
            builder.alphaTest(parseBool(p.get("$alphatest")));
        }
        if (p.containsKey("$alphatestreference")) {
            builder.alphaTestRef(parseFloat(p.get("$alphatestreference"), 0.5f));
        }
        if (p.containsKey("$nocull")) {
            builder.nocull(parseBool(p.get("$nocull")));
        }
        if (p.containsKey("$additive")) {
            builder.additive(parseBool(p.get("$additive")));
        }
        if (p.containsKey("$color2")) {
            builder.color2(parseVec3(p.get("$color2"), new Vector3f(1.0f, 1.0f, 1.0f), true));
        } else if (p.containsKey("$color")) {
            builder.color2(parseVec3(p.get("$color"), new Vector3f(1.0f, 1.0f, 1.0f), true));
        }
        if (p.containsKey("$blendtintbybasealpha")) {
            builder.blendTintByBaseAlpha(parseBool(p.get("$blendtintbybasealpha")));
        }
        if (p.containsKey("$alpha")) {
            float alpha = parseFloat(p.get("$alpha"), 1.0f);
            builder.alpha(alpha);
            if (alpha <= 0.001f) {
                builder.noDraw(true);
            }
        }
        if ((p.containsKey("$no_draw") && parseBool(p.get("$no_draw")))
                || (p.containsKey("$nodraw") && parseBool(p.get("$nodraw")))) {
            builder.noDraw(true);
        }

        return builder.build();
    }

    public static VmtTextResolver vfsVmtResolver(SourceVfs vfs, @Nullable SourceVfs.Mount preferredMount) {
        return rawPath -> {
            String norm = normalizeMaterialPath(rawPath, ".vmt");
            byte[] data = vfs.readBytes(norm, preferredMount);
            return data != null ? new String(data, StandardCharsets.UTF_8) : null;
        };
    }

    public static String normalizeMaterialPath(String rawPath, String extension) {
        String s = SourceVfs.normalize(rawPath);
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        if (extension.equals(".vtf")) {
            if (s.endsWith(".tga") || s.endsWith(".png") || s.endsWith(".bmp")) {
                s = s.substring(0, s.length() - 4);
            }
        } else if (extension.equals(".vmt")) {
            if (s.endsWith(".vtf")) {
                s = s.substring(0, s.length() - 4);
            }
        }
        if (!s.startsWith("materials/")) {
            s = "materials/" + s;
        }
        if (!s.endsWith(extension)) {
            s = s + extension;
        }
        return s;
    }

    private static boolean isRefractShader(@Nullable String shaderName) {
        if (shaderName == null) {
            return false;
        }
        String lower = shaderName.trim().toLowerCase(Locale.ROOT);
        return lower.equals("refract") || lower.startsWith("refract_dx");
    }

    private static boolean isEyesShader(@Nullable String shaderName) {
        if (shaderName == null) {
            return false;
        }
        String lower = shaderName.trim().toLowerCase(Locale.ROOT);
        return lower.equals("eyes") || lower.startsWith("eyes_");
    }

    private static boolean isEyeRefractShader(@Nullable String shaderName) {
        if (shaderName == null) {
            return false;
        }
        String lower = shaderName.trim().toLowerCase(Locale.ROOT);
        return lower.equals("eyerefract") || lower.startsWith("eyerefract_");
    }

    private static @Nullable String firstNonBlank(Map<String, String> params, String... keys) {
        for (String key : keys) {
            String val = params.get(key);
            if (val != null && !val.isBlank()) {
                return val;
            }
        }
        return null;
    }

    private static ParsedKeyValues parseKeyValuesInternal(
            String text,
            @Nullable VmtTextResolver includeResolver,
            Set<String> visitedIncludes,
            int depth
    ) {
        if (text == null || text.isBlank() || depth > MAX_PATCH_DEPTH) {
            return new ParsedKeyValues("VertexLitGeneric", Map.of(), false);
        }
        List<Token> tokens = tokenize(text);
        if (tokens.isEmpty()) {
            return new ParsedKeyValues("VertexLitGeneric", Map.of(), false);
        }

        Cursor cursor = new Cursor(tokens);
        String rootName = cursor.nextValue();
        if (rootName == null) {
            return new ParsedKeyValues("VertexLitGeneric", Map.of(), false);
        }
        BlockNode rootBlock = cursor.hasNext("{") ? parseBlock(cursor) : new BlockNode();

        if (rootName.equalsIgnoreCase("patch")) {
            String includePath = rootBlock.scalars.get("include");
            ParsedKeyValues base = new ParsedKeyValues("VertexLitGeneric", Map.of(), false);
            if (includePath != null && includeResolver != null) {
                String normInc = SourceVfs.normalize(includePath);
                if (visitedIncludes.add(normInc)) {
                    String incText = includeResolver.resolveVmt(includePath);
                    if (incText != null) {
                        base = parseKeyValuesInternal(incText, includeResolver, visitedIncludes, depth + 1);
                    }
                }
            }

            Map<String, String> merged = new LinkedHashMap<>(base.params());
            boolean hasPlayerColor = base.hasPlayerColorProxy();

            BlockNode insertBlock = rootBlock.children.get("insert");
            if (insertBlock != null) {
                merged.putAll(insertBlock.scalars);
                if (hasPlayerColorProxy(insertBlock)) {
                    hasPlayerColor = true;
                }
            }
            BlockNode replaceBlock = rootBlock.children.get("replace");
            if (replaceBlock != null) {
                merged.putAll(replaceBlock.scalars);
                if (hasPlayerColorProxy(replaceBlock)) {
                    hasPlayerColor = true;
                }
            }
            if (hasPlayerColorProxy(rootBlock)) {
                hasPlayerColor = true;
            }
            return new ParsedKeyValues(base.shaderName(), merged, hasPlayerColor);
        }

        boolean dx9PlayerColor = mergeDx9Fallback(rootBlock);
        boolean playerColor = hasPlayerColorProxy(rootBlock) || dx9PlayerColor;
        return new ParsedKeyValues(rootName, rootBlock.scalars, playerColor);
    }

    private static boolean mergeDx9Fallback(BlockNode rootBlock) {
        boolean needParams = !rootBlock.scalars.containsKey("$basetexture")
                && !rootBlock.scalars.containsKey("$iris");
        boolean foundPlayerColor = false;
        for (String blockName : DX9_FALLBACK_BLOCKS) {
            BlockNode dx9 = rootBlock.children.get(blockName);
            if (dx9 == null) {
                continue;
            }
            if (needParams) {
                for (Map.Entry<String, String> entry : dx9.scalars.entrySet()) {
                    if (entry.getKey().startsWith("$")) {
                        rootBlock.scalars.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
            } else if (!rootBlock.scalars.containsKey("$iris") && dx9.scalars.containsKey("$iris")) {
                rootBlock.scalars.put("$iris", dx9.scalars.get("$iris"));
            }
            if (hasPlayerColorProxy(dx9)) {
                foundPlayerColor = true;
            }
        }
        return foundPlayerColor;
    }

    private static boolean hasPlayerColorProxy(BlockNode node) {
        BlockNode proxies = node.children.get("proxies");
        if (proxies == null) {
            return false;
        }
        for (String key : proxies.children.keySet()) {
            if (isPlayerColorProxyKey(key)) {
                return true;
            }
        }
        for (String key : proxies.scalars.keySet()) {
            if (isPlayerColorProxyKey(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPlayerColorProxyKey(String key) {
        if (key.equalsIgnoreCase("playercolor")) {
            return true;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.contains("player") && lower.contains("dark");
    }

    private static BlockNode parseBlock(Cursor cursor) {
        BlockNode node = new BlockNode();
        if (!cursor.consume("{")) {
            return node;
        }
        while (cursor.hasMore()) {
            if (cursor.consume("}")) {
                break;
            }
            String key = cursor.nextValue();
            if (key == null) {
                break;
            }
            if (key.equals("}")) {
                break;
            }
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (cursor.hasNext("{")) {
                BlockNode child = parseBlock(cursor);
                node.children.put(lowerKey, child);
            } else if (!cursor.hasNext("}")) {
                String value = cursor.nextValue();
                if (value != null) {
                    // Source Engine KeyValues::FindKey() resolves the first matching entry in document
                    // order when a VMT accidentally repeats a key (e.g. duplicate $basetexture).
                    node.scalars.putIfAbsent(lowerKey, value);
                }
            }
        }
        return node;
    }

    private static List<Token> tokenize(String text) {
        List<Token> tokens = new ArrayList<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '\uFEFF') {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (c == '{' || c == '}') {
                tokens.add(new Token(String.valueOf(c), true));
                i++;
                continue;
            }
            if (c == '[') {
                StringBuilder sb = new StringBuilder();
                while (i < n) {
                    char ch = text.charAt(i++);
                    sb.append(ch);
                    if (ch == ']') {
                        break;
                    }
                }
                tokens.add(new Token(sb.toString(), false));
                continue;
            }
            if (c == '"') {
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < n) {
                    char ch = text.charAt(i++);
                    if (ch == '"') {
                        break;
                    }
                    sb.append(ch);
                }
                tokens.add(new Token(sb.toString(), false));
                continue;
            }
            StringBuilder sb = new StringBuilder();
            while (i < n) {
                char ch = text.charAt(i);
                if (Character.isWhitespace(ch) || ch == '\uFEFF' || ch == '{' || ch == '}' || ch == '"'
                        || (ch == '/' && i + 1 < n && text.charAt(i + 1) == '/')) {
                    break;
                }
                sb.append(ch);
                i++;
            }
            tokens.add(new Token(sb.toString(), false));
        }
        return tokens;
    }

    private static boolean parseBool(@Nullable String value) {
        if (value == null) {
            return false;
        }
        String s = value.trim();
        if (s.equalsIgnoreCase("true") || s.equals("1")) {
            return true;
        }
        try {
            return Float.parseFloat(s) != 0.0f;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static float parseFloat(@Nullable String value, float fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Float.parseFloat(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Vector3f parseVec3(@Nullable String raw, Vector3f fallback, boolean allowColorBytes) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        boolean isBraces = trimmed.startsWith("{") && trimmed.endsWith("}");
        String cleaned = trimmed.replaceAll("[\\[\\]{},]", " ").trim();
        if (cleaned.isEmpty()) {
            return fallback;
        }
        String[] parts = cleaned.split("\\s+");
        try {
            float x = Float.parseFloat(parts[0]);
            float y = parts.length > 1 ? Float.parseFloat(parts[1]) : x;
            float z = parts.length > 2 ? Float.parseFloat(parts[2]) : y;
            if (isBraces && allowColorBytes) {
                return new Vector3f(x / 255.0f, y / 255.0f, z / 255.0f);
            }
            return new Vector3f(x, y, z);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private record Token(String text, boolean structural) {
    }

    private static final class BlockNode {
        final Map<String, String> scalars = new LinkedHashMap<>();
        final Map<String, BlockNode> children = new LinkedHashMap<>();
    }

    private static final class Cursor {
        private final List<Token> tokens;
        private int index;

        Cursor(List<Token> tokens) {
            this.tokens = tokens;
        }

        boolean hasMore() {
            return index < tokens.size();
        }

        boolean hasNext(String structuralText) {
            return hasMore() && tokens.get(index).structural() && tokens.get(index).text().equals(structuralText);
        }

        boolean consume(String structuralText) {
            if (hasNext(structuralText)) {
                index++;
                return true;
            }
            return false;
        }

        @Nullable String nextValue() {
            if (!hasMore()) {
                return null;
            }
            return tokens.get(index++).text();
        }
    }
}
