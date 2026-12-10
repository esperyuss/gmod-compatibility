package com.gmodmodels.common.emote;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.source.mdl.MdlParser;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-safe catalog of playable emotes with lazy on-demand {@code .ani} sequence decoding
 * and a bounded LRU cache so hundreds of ActMod animations consume near-zero idle memory.
 */
public final class EmoteCatalog {
    private static final Logger LOGGER = LoggerFactory.getLogger(EmoteCatalog.class);
    public static final int CLIP_CACHE_CAPACITY = 12;

    private static final EmoteCatalog INSTANCE = new EmoteCatalog();

    private static final LoadedSourceModel EMPTY_PROCEDURAL_RIG = new LoadedSourceModel(
            "builtin:procedural_emote_rig",
            "Built-in Procedural Emote Rig",
            List.of(),
            List.of(),
            List.of(),
            new int[0][],
            List.of(),
            List.of(),
            List.of(),
            0.025f,
            -90.0f,
            new Vector3f(0.0f, 1.62f, 0.0f),
            new Vector3f(-0.3f, 0.0f, -0.3f),
            new Vector3f(0.3f, 1.8f, 0.3f)
    );

    public record DecodedEmoteClip(
            EmoteDefinition definition,
            LoadedSourceModel emoteRig,
            SourceSequence sequence
    ) {
    }

    private final Object stateLock = new Object();
    private final Object cacheLock = new Object();

    private volatile @Nullable SourceVfs activeVfs;
    private volatile boolean initialized = false;
    private volatile List<EmoteDefinition> allEmotes = List.of();
    private volatile List<String> categories = List.of();
    private volatile Map<String, List<EmoteDefinition>> emotesByCategoryLower = Map.of();
    private volatile Map<String, EmoteDefinition> emotesByIdLower = Map.of();
    private volatile Map<String, EmoteDefinition> emotesByAliasLower = Map.of();
    private volatile Map<String, MdlParser.AnimationMdlIndex> animIndicesByMdlPath = Map.of();
    private final Map<String, LoadedSourceModel> animRigCache = new ConcurrentHashMap<>();

    private final LinkedHashMap<String, DecodedEmoteClip> clipLruCache =
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, DecodedEmoteClip> eldest) {
                    return size() > CLIP_CACHE_CAPACITY;
                }
            };

    private EmoteCatalog() {
        reload(null);
    }

    public static EmoteCatalog getInstance() {
        return INSTANCE;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public boolean hasActiveVfs() {
        return activeVfs != null;
    }

    /**
     * Rebuilds the emote catalog from built-in procedural fallbacks plus all ActMod / ValveBiped
     * animation packs discovered in {@code vfs}. Clears the lazy {@code .ani} LRU clip cache.
     */
    public void reload(@Nullable SourceVfs vfs) {
        synchronized (stateLock) {
            synchronized (cacheLock) {
                clipLruCache.clear();
            }
            animRigCache.clear();
            this.activeVfs = vfs;

            List<EmoteDefinition> builtins = buildBuiltinProceduralEmotes();
            Map<String, MdlParser.AnimationMdlIndex> animIndices = new LinkedHashMap<>();
            List<EmoteDefinition> discovered = List.of();

            if (vfs != null) {
                WosDynaBaseParser.DynaBaseRegistry rawDynaBase = WosDynaBaseParser.discover(vfs);
                Map<String, String> propagatedSourceNames = new LinkedHashMap<>(rawDynaBase.sourceNameByMdlPath());
                Map<String, WosDynaBaseParser.GenderHint> propagatedGenders = new LinkedHashMap<>(rawDynaBase.genderByMdlPath());
                animIndices = scanAnimationMdlIndices(vfs, rawDynaBase, propagatedSourceNames, propagatedGenders);
                WosDynaBaseParser.DynaBaseRegistry effectiveDynaBase = new WosDynaBaseParser.DynaBaseRegistry(
                        rawDynaBase.registeredMdlPaths(),
                        propagatedSourceNames,
                        propagatedGenders
                );
                discovered = ActModLuaParser.discoverEmotes(vfs, animIndices, effectiveDynaBase);
            }

            List<EmoteDefinition> combined = new ArrayList<>(builtins.size() + discovered.size());
            Map<String, EmoteDefinition> byId = new LinkedHashMap<>();
            Map<String, EmoteDefinition> byAlias = new LinkedHashMap<>();
            Map<String, List<EmoteDefinition>> byCatLower = new LinkedHashMap<>();
            Map<String, String> catDisplayByLower = new LinkedHashMap<>();

            for (EmoteDefinition def : builtins) {
                addEmoteEntry(def, combined, byId, byAlias, byCatLower, catDisplayByLower);
            }
            for (EmoteDefinition def : discovered) {
                if (byId.containsKey(def.id().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                addEmoteEntry(def, combined, byId, byAlias, byCatLower, catDisplayByLower);
            }

            Map<String, List<EmoteDefinition>> frozenByCat = new LinkedHashMap<>(byCatLower.size());
            for (Map.Entry<String, List<EmoteDefinition>> e : byCatLower.entrySet()) {
                frozenByCat.put(e.getKey(), List.copyOf(e.getValue()));
            }

            List<String> catList = new ArrayList<>(catDisplayByLower.values());
            this.animIndicesByMdlPath = Collections.unmodifiableMap(animIndices);
            this.allEmotes = List.copyOf(combined);
            this.categories = List.copyOf(catList);
            this.emotesByCategoryLower = Collections.unmodifiableMap(frozenByCat);
            this.emotesByIdLower = Collections.unmodifiableMap(byId);
            this.emotesByAliasLower = Collections.unmodifiableMap(byAlias);
            this.initialized = true;

            if (vfs != null) {
                LOGGER.info("Loaded {} emote(s) across {} categories ({} animation MDL indices)",
                        combined.size(), catList.size(), animIndices.size());
            }
        }
    }

    public List<EmoteDefinition> listAll() {
        return allEmotes;
    }

    public List<String> listCategories() {
        return categories;
    }

    public List<EmoteDefinition> listByCategory(@Nullable String category) {
        if (category == null || category.isBlank()) {
            return allEmotes;
        }
        return emotesByCategoryLower.getOrDefault(category.trim().toLowerCase(Locale.ROOT), List.of());
    }

    public @Nullable EmoteDefinition findById(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String key = id.trim().toLowerCase(Locale.ROOT);
        EmoteDefinition direct = emotesByIdLower.get(key);
        if (direct != null) {
            return direct;
        }
        EmoteDefinition alias = emotesByAliasLower.get(key);
        if (alias != null) {
            return alias;
        }
        if (key.startsWith("amod_") && key.length() > 5) {
            return emotesByIdLower.get(key.substring(5));
        }
        return null;
    }

    /**
     * Lazily decodes a single emote clip (including external {@code .ani} frames if present)
     * using a bounded {@value #CLIP_CACHE_CAPACITY}-entry LRU cache.
     */
    public @Nullable DecodedEmoteClip loadClip(@Nullable String emoteId, boolean useWalkVariant) {
        EmoteDefinition def = findById(emoteId);
        if (def == null) {
            return null;
        }
        if (def.builtinProcedural()) {
            int flags = def.looping() ? SourceSequence.STUDIO_LOOPING : 0;
            SourceSequence emptySeq = new SourceSequence(def.sequenceName(), 30.0f, flags, List.of());
            return new DecodedEmoteClip(def, EMPTY_PROCEDURAL_RIG, emptySeq);
        }

        boolean wantWalk = useWalkVariant && def.hasWalkVariant();
        String cacheKey = def.id() + (wantWalk ? "#walk" : "");

        synchronized (cacheLock) {
            DecodedEmoteClip cached = clipLruCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }

        SourceVfs vfs = this.activeVfs;
        if (vfs == null || def.mdlPath().isEmpty()) {
            return null;
        }

        MdlParser.AnimationMdlIndex index = animIndicesByMdlPath.get(def.mdlPath());
        if (index == null) {
            return null;
        }

        byte[] mdlBytes = vfs.readBytesByVirtualPath(def.mdlPath());
        if (mdlBytes == null || mdlBytes.length == 0) {
            return null;
        }

        byte[] aniBytes = null;
        if (index.hasExternalAnimBlocks()) {
            aniBytes = readExternalAniBytes(vfs, def.mdlPath(), index.animBlockPath());
        }

        String targetSeqName = wantWalk ? def.walkSequenceName() : def.sequenceName();
        SourceSequence decoded = MdlParser.decodeSingleSequence(mdlBytes, aniBytes, index, targetSeqName);
        if (decoded == null && wantWalk) {
            decoded = MdlParser.decodeSingleSequence(mdlBytes, aniBytes, index, def.sequenceName());
        }
        if (decoded == null || decoded.frames().isEmpty()) {
            LOGGER.warn("Failed decoding emote clip '{}' (mdl={}, seq={})", def.id(), def.mdlPath(), targetSeqName);
            return null;
        }

        LoadedSourceModel rig = animRigCache.computeIfAbsent(
                def.mdlPath(),
                path -> MdlParser.buildAnimationOnlyRig("emote_rig:" + path, index)
        );
        DecodedEmoteClip clip = new DecodedEmoteClip(def, rig, decoded);

        synchronized (cacheLock) {
            clipLruCache.put(cacheKey, clip);
        }
        return clip;
    }

    /**
     * Reads raw bytes for a PNG/JPG emote icon or MP3/OGG/WAV emote audio file from the active VFS.
     */
    public byte @Nullable [] readAssetBytes(@Nullable String virtualPath) {
        SourceVfs vfs = this.activeVfs;
        if (vfs == null || virtualPath == null || virtualPath.isBlank()) {
            return null;
        }
        return vfs.readBytesByVirtualPath(virtualPath);
    }

    /**
     * Returns the current number of cached decoded clips (bounded by {@value #CLIP_CACHE_CAPACITY}).
     */
    public int getClipCacheSize() {
        synchronized (cacheLock) {
            return clipLruCache.size();
        }
    }

    /**
     * Returns a snapshot of the cached clip keys in LRU order (oldest first).
     */
    public List<String> getCachedClipKeys() {
        synchronized (cacheLock) {
            return List.copyOf(clipLruCache.keySet());
        }
    }

    private static List<EmoteDefinition> buildBuiltinProceduralEmotes() {
        return List.of(
                new EmoteDefinition(
                        "builtin:wave",
                        "Wave",
                        "Built-in",
                        "",
                        "builtin:wave",
                        false,
                        0.0f,
                        0.0f,
                        0.0f,
                        false,
                        0.0f,
                        "",
                        "",
                        "",
                        "",
                        0.0f,
                        "",
                        true
                ),
                new EmoteDefinition(
                        "builtin:dance",
                        "Dance",
                        "Built-in",
                        "",
                        "builtin:dance",
                        true,
                        0.0f,
                        0.0f,
                        0.0f,
                        false,
                        0.0f,
                        "",
                        "",
                        "",
                        "",
                        0.0f,
                        "",
                        true
                ),
                new EmoteDefinition(
                        "builtin:sit",
                        "Sit",
                        "Built-in",
                        "",
                        "builtin:sit",
                        true,
                        0.0f,
                        0.0f,
                        0.0f,
                        false,
                        0.0f,
                        "",
                        "",
                        "",
                        "",
                        0.0f,
                        "",
                        true
                ),
                new EmoteDefinition(
                        "builtin:cheer",
                        "Cheer",
                        "Built-in",
                        "",
                        "builtin:cheer",
                        false,
                        0.0f,
                        0.0f,
                        0.0f,
                        false,
                        0.0f,
                        "",
                        "",
                        "",
                        "",
                        0.0f,
                        "",
                        true
                )
        );
    }

    private static Map<String, MdlParser.AnimationMdlIndex> scanAnimationMdlIndices(
            SourceVfs vfs,
            WosDynaBaseParser.DynaBaseRegistry dynaBase,
            Map<String, String> propagatedSourceNames,
            Map<String, WosDynaBaseParser.GenderHint> propagatedGenders
    ) {
        Set<String> allPaths = new LinkedHashSet<>();
        for (SourceVfs.Mount mount : vfs.listMounts()) {
            allPaths.addAll(mount.listPaths());
        }

        Deque<String> queue = new ArrayDeque<>();
        Set<String> enqueued = new HashSet<>();

        for (String path : allPaths) {
            if (!path.endsWith(".mdl") || WosDynaBaseParser.isDynaBaseStubOrStockMdl(path)) {
                continue;
            }
            String base = path.substring(0, path.length() - 4);
            boolean hasAni = allPaths.contains(base + ".ani");
            boolean hasVvd = allPaths.contains(base + ".vvd");
            boolean isDynaRegistered = dynaBase.registeredMdlPaths().contains(path);
            boolean isPlayerAnimCandidate = hasAni
                    || (!hasVvd && path.startsWith("models/player/"))
                    || isDynaRegistered;
            if (isPlayerAnimCandidate && enqueued.add(path)) {
                queue.add(path);
            }
        }

        // Also seed any DynaBase-registered MDLs directly (in case they resolve via VFS fallback mounts)
        for (String regPath : dynaBase.registeredMdlPaths()) {
            String norm = WosDynaBaseParser.normalizeMdlPath(regPath);
            if (norm.endsWith(".mdl")
                    && !WosDynaBaseParser.isDynaBaseStubOrStockMdl(norm)
                    && enqueued.add(norm)) {
                queue.add(norm);
            }
        }

        Map<String, MdlParser.AnimationMdlIndex> indices = new LinkedHashMap<>();
        Set<String> visited = new HashSet<>();

        while (!queue.isEmpty()) {
            String path = queue.poll();
            if (!visited.add(path) || WosDynaBaseParser.isDynaBaseStubOrStockMdl(path)) {
                continue;
            }
            byte[] mdlBytes = vfs.readBytesByVirtualPath(path);
            if (mdlBytes == null || mdlBytes.length < 408) {
                continue;
            }
            try {
                MdlParser.AnimationMdlIndex index = MdlParser.parseAnimationIndex(mdlBytes);
                String parentSourceName = propagatedSourceNames.get(path);
                WosDynaBaseParser.GenderHint parentGender = propagatedGenders.get(path);

                // Recursively follow $includemodel chains (cycle-guarded via visited/enqueued)
                for (String inc : index.includeModels()) {
                    String normInc = WosDynaBaseParser.normalizeMdlPath(inc);
                    if (!normInc.endsWith(".mdl") || WosDynaBaseParser.isDynaBaseStubOrStockMdl(normInc)) {
                        continue;
                    }
                    if (parentSourceName != null && !parentSourceName.isBlank()) {
                        propagatedSourceNames.putIfAbsent(normInc, parentSourceName);
                    }
                    if (parentGender != null && parentGender != WosDynaBaseParser.GenderHint.UNKNOWN) {
                        propagatedGenders.merge(normInc, parentGender, WosDynaBaseParser.GenderHint::prefer);
                    }
                    if (!visited.contains(normInc) && enqueued.add(normInc)) {
                        queue.add(normInc);
                    }
                }

                if (ActModLuaParser.isValveBipedAnimationMdl(index)) {
                    indices.put(path, index);
                }
            } catch (IOException e) {
                LOGGER.debug("Skipping non-indexable animation MDL '{}': {}", path, e.getMessage());
            }
        }
        return indices;
    }

    private static byte @Nullable [] readExternalAniBytes(SourceVfs vfs, String mdlPath, String animBlockPath) {
        if (animBlockPath != null && !animBlockPath.isBlank()) {
            String norm = SourceVfs.normalize(animBlockPath);
            byte[] bytes = vfs.readBytesByVirtualPath(norm);
            if (bytes != null) {
                return bytes;
            }
            if (!norm.startsWith("models/")) {
                bytes = vfs.readBytesByVirtualPath("models/" + norm);
                if (bytes != null) {
                    return bytes;
                }
            }
        }
        if (mdlPath.endsWith(".mdl")) {
            return vfs.readBytesByVirtualPath(mdlPath.substring(0, mdlPath.length() - 4) + ".ani");
        }
        return null;
    }

    private static void addEmoteEntry(
            EmoteDefinition def,
            List<EmoteDefinition> combined,
            Map<String, EmoteDefinition> byId,
            Map<String, EmoteDefinition> byAlias,
            Map<String, List<EmoteDefinition>> byCatLower,
            Map<String, String> catDisplayByLower
    ) {
        combined.add(def);
        String idLower = def.id().toLowerCase(Locale.ROOT);
        byId.put(idLower, def);
        if (!def.sequenceName().isEmpty()) {
            byAlias.putIfAbsent(def.sequenceName().toLowerCase(Locale.ROOT), def);
        }
        if (def.hasWalkVariant()) {
            byAlias.putIfAbsent(def.walkSequenceName().toLowerCase(Locale.ROOT), def);
        }
        String catLower = def.category().toLowerCase(Locale.ROOT);
        catDisplayByLower.putIfAbsent(catLower, def.category());
        byCatLower.computeIfAbsent(catLower, k -> new ArrayList<>()).add(def);
    }
}
