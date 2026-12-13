package com.gmodmodels.common.emote;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.source.mdl.MdlParser;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java, server-safe parser for Garry's Mod ActMod v4 emote Lua definitions:
 * <ul>
 *   <li>ActMod v4 core ({@code lua/actmod/am_actmod_act_base.lua} + {@code lua/actmod/am_actmod_lan.lua})</li>
 *   <li>External ActMod addon packs ({@code lua/actmod/am_animc/*.lua})</li>
 *   <li>Fallback discovery of standalone animation-only ValveBiped {@code .mdl}+{@code .ani} packs without Lua</li>
 * </ul>
 */
public final class ActModLuaParser {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActModLuaParser.class);

    private static final String CORE_BASE_LUA = "lua/actmod/am_actmod_act_base.lua";
    private static final String CORE_LAN_LUA = "lua/actmod/am_actmod_lan.lua";
    private static final String ADDON_PACK_DIR = "lua/actmod/am_animc/";

    private static final Set<String> IGNORED_FALLBACK_SEQUENCES = Set.of(
            "ragdoll",
            "reference",
            "bindpose",
            "tpose",
            "a_pose",
            "hdl_gender_f",
            "hdl_gender_m",
            "_dynamic_wiltos_enabled_",
            "_base_wiltos_enabled_"
    );

    public record SoundSpec(
            String startPath,
            String loopPath,
            String startExtraPath,
            float startExtraDelaySec
    ) {
        public static final SoundSpec EMPTY = new SoundSpec("", "", "", 0.0f);
    }

    public record CoreActMeta(
            String keyLower,
            String rnAnimLower,
            boolean looping,
            float introTimeSec,
            float loopResetTimeSec,
            float loopStartCycle,
            boolean traversal,
            float moveSpeed,
            String explicitName
    ) {
    }

    public record ActModCoreData(
            Map<String, SoundSpec> soundsByKeyLower,
            Map<String, CoreActMeta> actsByKeyLower,
            Map<String, String> staticToWalkLower,
            Set<String> walkOnlyKeysLower
    ) {
        public static final ActModCoreData EMPTY = new ActModCoreData(Map.of(), Map.of(), Map.of(), Set.of());
    }

    public record ActModLanData(
            Map<String, Map<String, String>> namesByCategoryLower,
            Map<String, String> overridesByKeyLower
    ) {
        public static final ActModLanData EMPTY = new ActModLanData(Map.of(), Map.of());

        public @Nullable String lookupName(String keyLower) {
            if (keyLower == null || keyLower.isEmpty()) {
                return null;
            }
            String direct = overridesByKeyLower.get(keyLower);
            if (direct != null && !direct.isBlank()) {
                return direct;
            }
            String group = inferLanGroup(keyLower);
            String stripped = stripActModPrefix(keyLower);
            if (group != null) {
                Map<String, String> groupMap = namesByCategoryLower.get(group);
                if (groupMap != null) {
                    String found = groupMap.get(stripped);
                    if (found != null && !found.isBlank()) {
                        return found;
                    }
                }
            }
            for (Map<String, String> groupMap : namesByCategoryLower.values()) {
                String found = groupMap.get(stripped);
                if (found != null && !found.isBlank()) {
                    return found;
                }
            }
            return null;
        }
    }

    public record AddonEmoteSpec(
            String keyLower,
            String animLower,
            String displayName,
            String category,
            boolean looping,
            float introTimeSec,
            float loopResetTimeSec,
            float loopStartCycle,
            boolean traversal,
            float moveSpeed,
            SoundSpec sound,
            String iconHint
    ) {
    }

    public record ResolvedSequence(
            String mdlPath,
            String exactSequenceName,
            int numFrames,
            boolean mdlLooping
    ) {
    }

    private ActModLuaParser() {
    }

    /**
     * Discovers all emotes across the active {@link SourceVfs} mounts using both Lua metadata
     * (ActMod core + addon packs) and indexed animation-only {@code .mdl} skeletons.
     */
    public static List<EmoteDefinition> discoverEmotes(
            SourceVfs vfs,
            Map<String, MdlParser.AnimationMdlIndex> animIndicesByMdlPath
    ) {
        return discoverEmotes(vfs, animIndicesByMdlPath, WosDynaBaseParser.DynaBaseRegistry.EMPTY);
    }

    /**
     * Discovers all emotes across the active {@link SourceVfs} mounts using ActMod Lua metadata,
     * native wOS DynaBase Lua registrations, and indexed animation-only {@code .mdl} skeletons.
     */
    public static List<EmoteDefinition> discoverEmotes(
            SourceVfs vfs,
            Map<String, MdlParser.AnimationMdlIndex> animIndicesByMdlPath,
            @Nullable WosDynaBaseParser.DynaBaseRegistry dynaBaseRegistry
    ) {
        if (vfs == null || animIndicesByMdlPath == null || animIndicesByMdlPath.isEmpty()) {
            return List.of();
        }
        WosDynaBaseParser.DynaBaseRegistry dynaBase = dynaBaseRegistry != null
                ? dynaBaseRegistry
                : WosDynaBaseParser.DynaBaseRegistry.EMPTY;

        // Build preferred sequence -> MDL lookup (male/shared anim MDLs preferred over female/zombie)
        Map<String, ResolvedSequence> seqByLower = buildSequenceLookup(animIndicesByMdlPath, dynaBase);
        if (seqByLower.isEmpty()) {
            return List.of();
        }

        // Index all VFS paths once for O(1) icon & sound verification
        Set<String> allVfsPaths = new HashSet<>();
        for (SourceVfs.Mount mount : vfs.listMounts()) {
            allVfsPaths.addAll(mount.listPaths());
        }

        // 1. Parse ActMod v4 core Lua if present
        ActModCoreData coreData = ActModCoreData.EMPTY;
        byte[] baseBytes = vfs.readBytesByVirtualPath(CORE_BASE_LUA);
        if (baseBytes != null && baseBytes.length > 0) {
            coreData = parseBaseLua(new String(baseBytes, StandardCharsets.UTF_8));
        }

        ActModLanData lanData = ActModLanData.EMPTY;
        byte[] lanBytes = vfs.readBytesByVirtualPath(CORE_LAN_LUA);
        if (lanBytes != null && lanBytes.length > 0) {
            lanData = parseLanLua(new String(lanBytes, StandardCharsets.UTF_8));
        }

        // 2. Parse external ActMod addon packs (lua/actmod/am_animc/*.lua)
        List<AddonEmoteSpec> addonSpecs = new ArrayList<>();
        for (String path : vfs.listAllPathsWithSuffix(".lua")) {
            if (path.startsWith(ADDON_PACK_DIR)) {
                byte[] luaBytes = vfs.readBytesByVirtualPath(path);
                if (luaBytes != null && luaBytes.length > 0) {
                    String rawStem = stripExtension(fileNameOf(path)).toLowerCase(Locale.ROOT);
                    String fallbackCat = formatAddonFallbackCategory(stripActModPrefix(rawStem));
                    addonSpecs.addAll(parseAddonPackLua(new String(luaBytes, StandardCharsets.UTF_8), fallbackCat));
                }
            }
        }

        Map<String, EmoteDefinition> emotesById = new LinkedHashMap<>();
        Set<String> claimedSeqLower = new HashSet<>();

        // 2a. Register external ActMod addon pack emotes first (they carry explicit names/categories/timings)
        for (AddonEmoteSpec spec : addonSpecs) {
            ResolvedSequence resolved = seqByLower.get(spec.animLower());
            if (resolved == null) {
                resolved = seqByLower.get(spec.keyLower());
            }
            if (resolved == null) {
                continue;
            }
            String seqLower = resolved.exactSequenceName().toLowerCase(Locale.ROOT);
            claimedSeqLower.add(seqLower);

            String id = allocateUniqueId(normalizeEmoteId(spec.keyLower()), emotesById);
            String displayName = !spec.displayName().isBlank()
                    ? spec.displayName()
                    : humanizeStem(spec.keyLower());
            String category = !spec.category().isBlank() ? spec.category() : "Custom";

            SoundSpec snd = spec.sound();
            String startSnd = resolveExistingSound(snd.startPath(), allVfsPaths);
            String extraSnd = resolveExistingSound(snd.startExtraPath(), allVfsPaths);
            String loopSnd = resolveExistingSound(snd.loopPath(), allVfsPaths);
            boolean looping = spec.looping() || resolved.mdlLooping();
            if (looping && loopSnd.isEmpty() && !startSnd.isEmpty()) {
                loopSnd = startSnd;
            }

            String icon = resolveIconPath(spec.iconHint(), spec.keyLower(), seqLower, allVfsPaths);

            emotesById.put(id, new EmoteDefinition(
                    id,
                    displayName,
                    category,
                    resolved.mdlPath(),
                    resolved.exactSequenceName(),
                    looping,
                    spec.introTimeSec(),
                    spec.loopResetTimeSec(),
                    spec.loopStartCycle(),
                    spec.traversal(),
                    spec.moveSpeed(),
                    "",
                    startSnd,
                    loopSnd,
                    extraSnd,
                    snd.startExtraDelaySec(),
                    icon,
                    false
            ));
        }

        // 2b. Register ActMod core Lua entries (GTabActO)
        for (CoreActMeta act : coreData.actsByKeyLower().values()) {
            String keyLower = act.keyLower();
            if (coreData.walkOnlyKeysLower().contains(keyLower)) {
                continue;
            }
            String targetSeqLower = !act.rnAnimLower().isEmpty() ? act.rnAnimLower() : keyLower;
            ResolvedSequence resolved = seqByLower.get(targetSeqLower);
            if (resolved == null) {
                resolved = seqByLower.get(keyLower);
            }
            if (resolved == null) {
                continue;
            }
            String seqLower = resolved.exactSequenceName().toLowerCase(Locale.ROOT);
            if (claimedSeqLower.contains(seqLower)) {
                continue;
            }
            claimedSeqLower.add(seqLower);

            // Resolve optional paired walk sequence from GTabActWlk
            String walkSeqName = "";
            String walkKeyLower = coreData.staticToWalkLower().get(keyLower);
            if (walkKeyLower == null) {
                walkKeyLower = coreData.staticToWalkLower().get(seqLower);
            }
            if (walkKeyLower != null && !walkKeyLower.equals(keyLower) && !walkKeyLower.equals(seqLower)) {
                ResolvedSequence walkRes = seqByLower.get(walkKeyLower);
                if (walkRes != null) {
                    walkSeqName = walkRes.exactSequenceName();
                    claimedSeqLower.add(walkRes.exactSequenceName().toLowerCase(Locale.ROOT));
                }
            }

            boolean traversal = act.traversal() || !walkSeqName.isEmpty();
            float moveSpeed = act.moveSpeed();
            if (traversal && moveSpeed <= 0.0f) {
                moveSpeed = 50.0f;
            }

            boolean looping = act.looping() || resolved.mdlLooping();

            SoundSpec snd = coreData.soundsByKeyLower().get(keyLower);
            if (snd == null) {
                snd = coreData.soundsByKeyLower().get(seqLower);
            }
            if (snd == null) {
                snd = SoundSpec.EMPTY;
            }
            String startSnd = resolveExistingSound(snd.startPath(), allVfsPaths);
            String extraSnd = resolveExistingSound(snd.startExtraPath(), allVfsPaths);
            String loopSnd = resolveExistingSound(snd.loopPath(), allVfsPaths);
            if (looping && loopSnd.isEmpty() && !startSnd.isEmpty()) {
                loopSnd = startSnd;
            }

            String displayName = lanData.lookupName(keyLower);
            if (displayName == null || displayName.isBlank()) {
                displayName = lanData.lookupName(seqLower);
            }
            if ((displayName == null || displayName.isBlank()) && !act.explicitName().isBlank()) {
                displayName = act.explicitName();
            }
            if (displayName == null || displayName.isBlank()) {
                displayName = humanizeStem(stripActModPrefix(keyLower));
            }

            String category = deriveCoreCategory(keyLower, resolved.mdlPath(), lanData, dynaBase);
            String icon = resolveIconPath("", keyLower, seqLower, allVfsPaths);
            String id = allocateUniqueId(normalizeEmoteId(keyLower), emotesById);

            emotesById.put(id, new EmoteDefinition(
                    id,
                    displayName,
                    category,
                    resolved.mdlPath(),
                    resolved.exactSequenceName(),
                    looping,
                    act.introTimeSec(),
                    act.loopResetTimeSec(),
                    act.loopStartCycle(),
                    traversal,
                    moveSpeed,
                    walkSeqName,
                    startSnd,
                    loopSnd,
                    extraSnd,
                    snd.startExtraDelaySec(),
                    icon,
                    false
            ));
        }

        // 3. Fallback: expose any remaining ValveBiped sequences from indexed anim MDLs not covered by Lua
        List<Map.Entry<String, ResolvedSequence>> remaining = new ArrayList<>(seqByLower.entrySet());
        remaining.sort(Comparator.comparing(Map.Entry::getKey));
        for (Map.Entry<String, ResolvedSequence> entry : remaining) {
            String seqLower = entry.getKey();
            ResolvedSequence resolved = entry.getValue();
            if (claimedSeqLower.contains(seqLower)) {
                continue;
            }
            if (IGNORED_FALLBACK_SEQUENCES.contains(seqLower) || resolved.numFrames() <= 1) {
                continue;
            }
            if (coreData.walkOnlyKeysLower().contains(seqLower)) {
                continue;
            }
            claimedSeqLower.add(seqLower);

            SoundSpec snd = coreData.soundsByKeyLower().getOrDefault(seqLower, SoundSpec.EMPTY);
            boolean looping = resolved.mdlLooping() || snd != SoundSpec.EMPTY;
            String startSnd = resolveExistingSound(snd.startPath(), allVfsPaths);
            String extraSnd = resolveExistingSound(snd.startExtraPath(), allVfsPaths);
            String loopSnd = resolveExistingSound(snd.loopPath(), allVfsPaths);
            if (looping && loopSnd.isEmpty() && !startSnd.isEmpty()) {
                loopSnd = startSnd;
            }

            String displayName = lanData.lookupName(seqLower);
            if (displayName == null || displayName.isBlank()) {
                displayName = humanizeStem(stripEmoteDisplayPrefix(seqLower));
            }

            String category = deriveCoreCategory(seqLower, resolved.mdlPath(), lanData, dynaBase);
            String icon = resolveIconPath("", seqLower, seqLower, allVfsPaths);
            String id = allocateUniqueId(normalizeEmoteId(seqLower), emotesById);

            emotesById.put(id, new EmoteDefinition(
                    id,
                    displayName,
                    category,
                    resolved.mdlPath(),
                    resolved.exactSequenceName(),
                    looping,
                    0.0f,
                    0.0f,
                    0.0f,
                    false,
                    0.0f,
                    "",
                    startSnd,
                    loopSnd,
                    extraSnd,
                    snd.startExtraDelaySec(),
                    icon,
                    false
            ));
        }

        List<EmoteDefinition> sorted = new ArrayList<>(emotesById.values());
        sorted.sort(Comparator
                .comparing(EmoteDefinition::category, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(EmoteDefinition::displayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(EmoteDefinition::id, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(sorted);
    }

    /**
     * Parses ActMod v4 core {@code lua/actmod/am_actmod_act_base.lua}.
     */
    public static ActModCoreData parseBaseLua(String luaText) {
        if (luaText == null || luaText.isBlank()) {
            return ActModCoreData.EMPTY;
        }
        LuaParser parser = new LuaParser(luaText);
        parser.parseTopLevelAssignments();

        Map<String, SoundSpec> sounds = new LinkedHashMap<>();
        for (Map.Entry<String, LuaValue> e : parser.assignments.entrySet()) {
            String varName = e.getKey();
            if (varName.contains("GTabSd_AM4_") && e.getValue() instanceof LuaTable tbl) {
                for (Map.Entry<String, LuaValue> row : tbl.entries.entrySet()) {
                    String keyLower = row.getKey().toLowerCase(Locale.ROOT);
                    if (row.getValue() instanceof LuaTable soundArr) {
                        SoundSpec spec = extractCoreSoundSpec(soundArr);
                        if (!spec.startPath().isEmpty() || !spec.loopPath().isEmpty() || !spec.startExtraPath().isEmpty()) {
                            sounds.put(keyLower, spec);
                        }
                    }
                }
            }
        }

        Map<String, CoreActMeta> acts = new LinkedHashMap<>();
        LuaValue gtabActVal = findAssignmentEndingWith(parser.assignments, "GTabActO");
        if (gtabActVal instanceof LuaTable gtabAct) {
            for (Map.Entry<String, LuaValue> row : gtabAct.entries.entrySet()) {
                String keyLower = row.getKey().toLowerCase(Locale.ROOT);
                if (row.getValue() instanceof LuaTable metaTbl) {
                    acts.put(keyLower, extractCoreActMeta(keyLower, metaTbl));
                }
            }
        }

        Map<String, String> staticToWalk = new LinkedHashMap<>();
        Set<String> walkOnlyKeys = new LinkedHashSet<>();
        LuaValue gtabWlkVal = findAssignmentEndingWith(parser.assignments, "GTabActWlk");
        if (gtabWlkVal instanceof LuaTable gtabWlk) {
            for (Map.Entry<String, LuaValue> row : gtabWlk.entries.entrySet()) {
                if (row.getValue() instanceof LuaTable pairTbl) {
                    String st = pairTbl.getString("static").toLowerCase(Locale.ROOT);
                    String wk = pairTbl.getString("walk").toLowerCase(Locale.ROOT);
                    if (!st.isEmpty() && !wk.isEmpty()) {
                        staticToWalk.put(st, wk);
                        if (!wk.equals(st)) {
                            walkOnlyKeys.add(wk);
                        }
                    }
                }
            }
        }

        return new ActModCoreData(sounds, acts, staticToWalk, walkOnlyKeys);
    }

    /**
     * Parses ActMod v4 language/name table {@code lua/actmod/am_actmod_lan.lua}.
     */
    public static ActModLanData parseLanLua(String luaText) {
        if (luaText == null || luaText.isBlank()) {
            return ActModLanData.EMPTY;
        }
        LuaParser parser = new LuaParser(luaText);
        parser.parseTopLevelAssignments();

        Map<String, Map<String, String>> byCat = new LinkedHashMap<>();
        LuaValue tNamsVal = findAssignmentEndingWith(parser.assignments, "tNamsAct");
        if (tNamsVal instanceof LuaTable tNams) {
            for (Map.Entry<String, LuaValue> catEntry : tNams.entries.entrySet()) {
                if (catEntry.getValue() instanceof LuaTable catTbl) {
                    Map<String, String> map = new LinkedHashMap<>();
                    for (Map.Entry<String, LuaValue> item : catTbl.entries.entrySet()) {
                        String val = item.getValue().asString();
                        if (!val.isBlank()) {
                            map.put(item.getKey().toLowerCase(Locale.ROOT), val.trim());
                        }
                    }
                    byCat.put(catEntry.getKey().toLowerCase(Locale.ROOT), map);
                }
            }
        }

        Map<String, String> overrides = new LinkedHashMap<>();
        LuaValue tmpEVal = findAssignmentEndingWith(parser.assignments, "tmpE");
        if (tmpEVal instanceof LuaTable tmpE) {
            for (Map.Entry<String, LuaValue> entry : tmpE.entries.entrySet()) {
                if (entry.getValue() instanceof LuaTable pair) {
                    String display = pair.getArrayString(2);
                    if (!display.isBlank()) {
                        overrides.put(entry.getKey().toLowerCase(Locale.ROOT), display.trim());
                    }
                }
            }
        }

        return new ActModLanData(byCat, overrides);
    }

    /**
     * Parses an external ActMod addon pack table ({@code lua/actmod/am_animc/*.lua}).
     */
    public static List<AddonEmoteSpec> parseAddonPackLua(String luaText, String fallbackCategory) {
        if (luaText == null || luaText.isBlank()) {
            return List.of();
        }
        LuaParser parser = new LuaParser(luaText);
        LuaValue returned = parser.parseReturnTable();
        if (!(returned instanceof LuaTable root)) {
            return List.of();
        }

        List<AddonEmoteSpec> out = new ArrayList<>();
        for (Map.Entry<String, LuaValue> entry : root.entries.entrySet()) {
            if (!(entry.getValue() instanceof LuaTable tbl)) {
                continue;
            }
            String keyLower = entry.getKey().trim().toLowerCase(Locale.ROOT);
            if (keyLower.isEmpty()) {
                continue;
            }

            LuaTable config = tbl.getTable("Config");
            LuaTable about = tbl.getTable("About");
            LuaTable custom = tbl.getTable("Custom");
            LuaTable movement = tbl.getTable("Movement");
            LuaTable sounds = tbl.getTable("Sounds");

            String animLower = config != null && !config.getString("Anim").isBlank()
                    ? config.getString("Anim").trim().toLowerCase(Locale.ROOT)
                    : keyLower;
            String displayName = config != null && !config.getString("Name").isBlank()
                    ? config.getString("Name").trim()
                    : humanizeStem(keyLower);

            String category = "";
            if (config != null) {
                LuaTable clist = config.getTable("CList");
                if (clist != null) {
                    category = clist.getString("Title").trim();
                }
            }
            if (category.isEmpty() && about != null) {
                category = about.getString("Author").trim();
            }
            if (category.isEmpty()) {
                category = fallbackCategory;
            }

            float introTimeSec = 0.0f;
            float loopResetTimeSec = 0.0f;
            float loopStartCycle = 0.0f;
            boolean hasCustomAnim = false;
            if (custom != null) {
                LuaTable customAnim = custom.getTable("Anim");
                if (customAnim != null) {
                    introTimeSec = customAnim.getFloat("Time1", 0.0f);
                    loopResetTimeSec = customAnim.getFloat("Time2", 0.0f);
                    loopStartCycle = customAnim.getFloat("Cycle", 0.0f);
                    hasCustomAnim = introTimeSec > 0.0f || loopResetTimeSec > 0.0f || loopStartCycle > 0.0f;
                }
            }

            boolean autoReAnim = config != null && config.getBoolean("AutoReAnim", false);
            Float noStopVal = config != null ? config.getNullableFloat("NoStop") : null;
            boolean noStopLoop = noStopVal != null && Math.round(noStopVal) != 63;
            boolean looping = hasCustomAnim || autoReAnim || noStopLoop;

            boolean traversal = false;
            float moveSpeed = 0.0f;
            if (movement != null) {
                moveSpeed = movement.getFloat("Speed", 0.0f);
                float moveType = movement.getFloat("Type", 0.0f);
                traversal = moveSpeed > 0.0f || moveType > 0.0f;
            }

            SoundSpec soundSpec = extractAddonSoundSpec(sounds);
            String iconHint = "";
            if (config != null) {
                iconHint = config.getString("Icon");
                if (iconHint.isEmpty()) {
                    iconHint = config.getString("Img");
                }
            }

            out.add(new AddonEmoteSpec(
                    keyLower,
                    animLower,
                    displayName,
                    category,
                    looping,
                    introTimeSec,
                    loopResetTimeSec,
                    loopStartCycle,
                    traversal,
                    moveSpeed,
                    soundSpec,
                    iconHint
            ));
        }
        return List.copyOf(out);
    }

    /**
     * Checks whether an indexed MDL represents a humanoid ValveBiped skeleton suitable for emote retargeting.
     */
    public static boolean isValveBipedAnimationMdl(MdlParser.AnimationMdlIndex index) {
        if (index == null || index.bones().size() < 8 || index.sequences().isEmpty()) {
            return false;
        }
        boolean hasPelvis = false;
        boolean hasSpine = false;
        boolean hasLimb = false;
        for (SourceBone bone : index.bones()) {
            String lower = bone.name().toLowerCase(Locale.ROOT);
            if (lower.contains("pelvis") || lower.contains("hips")) {
                hasPelvis = true;
            } else if (lower.contains("spine")) {
                hasSpine = true;
            } else if (lower.contains("upperarm") || lower.contains("thigh")) {
                hasLimb = true;
            }
        }
        return hasPelvis && hasSpine && hasLimb;
    }

    private static Map<String, ResolvedSequence> buildSequenceLookup(
            Map<String, MdlParser.AnimationMdlIndex> animIndicesByMdlPath,
            WosDynaBaseParser.DynaBaseRegistry dynaBase
    ) {
        List<Map.Entry<String, MdlParser.AnimationMdlIndex>> ordered = new ArrayList<>(animIndicesByMdlPath.entrySet());
        ordered.sort(Comparator
                .comparingInt((Map.Entry<String, MdlParser.AnimationMdlIndex> e) -> mdlPreferenceRank(e.getKey(), dynaBase))
                .thenComparing(Map.Entry::getKey));

        Map<String, ResolvedSequence> seqMap = new LinkedHashMap<>();
        for (Map.Entry<String, MdlParser.AnimationMdlIndex> entry : ordered) {
            String mdlPath = entry.getKey();
            MdlParser.AnimationMdlIndex index = entry.getValue();
            if (WosDynaBaseParser.isDynaBaseStubOrStockMdl(mdlPath) || !isValveBipedAnimationMdl(index)) {
                continue;
            }
            for (MdlParser.SequenceIndexEntry seq : index.sequences()) {
                if (seq.name().isBlank() || seq.numFrames() <= 0) {
                    continue;
                }
                String lower = seq.name().toLowerCase(Locale.ROOT);
                boolean mdlLoop = (seq.flags() & SourceSequence.STUDIO_LOOPING) != 0;
                seqMap.putIfAbsent(lower, new ResolvedSequence(mdlPath, seq.name(), seq.numFrames(), mdlLoop));
            }
        }
        return seqMap;
    }

    private static int mdlPreferenceRank(String mdlPath, WosDynaBaseParser.DynaBaseRegistry dynaBase) {
        String lower = SourceVfs.normalize(mdlPath);
        boolean inPlayerDir = lower.startsWith("models/player/");
        WosDynaBaseParser.GenderHint hint = dynaBase.genderByMdlPath()
                .getOrDefault(lower, WosDynaBaseParser.GenderHint.UNKNOWN);
        if (hint != WosDynaBaseParser.GenderHint.UNKNOWN) {
            return switch (hint) {
                case MALE -> inPlayerDir ? 0 : 1;
                case SHARED -> inPlayerDir ? 2 : 3;
                case FEMALE -> inPlayerDir ? 6 : 7;
                case ZOMBIE -> inPlayerDir ? 8 : 9;
                case UNKNOWN -> inPlayerDir ? 4 : 5;
            };
        }
        String file = fileNameOf(lower);
        boolean isMale = file.contains("_m_") || file.endsWith("_m.mdl") || file.contains("anim_m");
        boolean isFemale = file.contains("_f_") || file.endsWith("_f.mdl") || file.contains("anim_f");
        if (inPlayerDir) {
            if (isMale) {
                return 0;
            }
            if (!isFemale) {
                return 2;
            }
            return 6;
        }
        if (isMale) {
            return 4;
        }
        return isFemale ? 7 : 5;
    }

    private static SoundSpec extractCoreSoundSpec(LuaTable arr) {
        // Matches am_actmod_act.lua lines 46-52:
        // 3-sound: { extra, extraDelay, loop, loopDelay, start, startDelay }
        // 2-sound: { start, startDelay, loop, loopDelay }
        // 1-sound: { start, startDelay }
        String s1 = extractFirstSoundPath(arr.getArrayValue(1));
        float d1 = arr.getArrayFloat(2, 0.0f);
        String s3 = extractFirstSoundPath(arr.getArrayValue(3));
        String s5 = extractFirstSoundPath(arr.getArrayValue(5));

        if (!s5.isEmpty()) {
            return new SoundSpec(normalizeSoundPath(s5), normalizeSoundPath(s3), normalizeSoundPath(s1), d1);
        }
        if (!s3.isEmpty()) {
            return new SoundSpec(normalizeSoundPath(s1), normalizeSoundPath(s3), "", 0.0f);
        }
        if (!s1.isEmpty()) {
            return new SoundSpec(normalizeSoundPath(s1), "", "", 0.0f);
        }
        return SoundSpec.EMPTY;
    }

    private static SoundSpec extractAddonSoundSpec(@Nullable LuaTable soundsTbl) {
        if (soundsTbl == null) {
            return SoundSpec.EMPTY;
        }
        // ActMod addon packs can specify either Sounds = { Start = ..., StartExtra = ..., Repeat = ... }
        // or Sounds = { [1] = { Start = ..., ... } }
        LuaTable target = soundsTbl;
        if (soundsTbl.getTable("Start") == null && soundsTbl.getArrayValue(1) instanceof LuaTable first) {
            target = first;
        }
        LuaTable startTbl = target.getTable("Start");
        LuaTable extraTbl = target.getTable("StartExtra");
        LuaTable repeatTbl = target.getTable("Repeat");

        String startPath = startTbl != null ? normalizeSoundPath(extractFirstSoundPath(startTbl.get("Sound"))) : "";
        String extraPath = extraTbl != null ? normalizeSoundPath(extractFirstSoundPath(extraTbl.get("Sound"))) : "";
        float extraDelay = extraTbl != null ? extraTbl.getFloat("Delay", 0.0f) : 0.0f;
        String loopPath = repeatTbl != null ? normalizeSoundPath(extractFirstSoundPath(repeatTbl.get("Sound"))) : "";

        return new SoundSpec(startPath, loopPath, extraPath, extraDelay);
    }

    private static String extractFirstSoundPath(@Nullable LuaValue val) {
        if (val == null || val == LuaNil.INSTANCE) {
            return "";
        }
        if (val instanceof LuaString ls) {
            return ls.value.trim();
        }
        if (val instanceof LuaTable tbl) {
            String first = tbl.getArrayString(1);
            if (!first.isEmpty()) {
                return first.trim();
            }
            for (LuaValue v : tbl.entries.values()) {
                if (v instanceof LuaString ls && !ls.value.isBlank()) {
                    return ls.value.trim();
                }
            }
        }
        return "";
    }

    private static CoreActMeta extractCoreActMeta(String keyLower, LuaTable tbl) {
        String rnAnim = tbl.getString("RNAnim").trim().toLowerCase(Locale.ROOT);
        boolean autoReAnim = tbl.getBoolean("AutoReAnim", false);
        Float noStop = tbl.getNullableFloat("NoStop");
        boolean noStopLoop = noStop != null && Math.round(noStop) != 63;

        float introTimeSec = 0.0f;
        float loopResetTimeSec = 0.0f;
        float loopStartCycle = 0.0f;
        boolean hasCustomAnimLoop = false;

        LuaTable cTable = tbl.getTable("C_");
        if (cTable != null) {
            LuaTable cAnim = cTable.getTable("C_Anim");
            if (cAnim != null) {
                introTimeSec = cAnim.getFloat("Time1", 0.0f);
                loopResetTimeSec = cAnim.getFloat("Time2", 0.0f);
                loopStartCycle = cAnim.getFloat("Cycle", 0.0f);
                hasCustomAnimLoop = !cAnim.entries.isEmpty();
            }
        }

        LuaTable rres = tbl.getTable("rres");
        if (rres != null) {
            float t = rres.getFloat("time", 0.0f);
            float cy = rres.getFloat("Cycle", 0.0f);
            if (t > 0.0f && loopResetTimeSec <= 0.0f) {
                loopResetTimeSec = t;
            }
            if (cy > 0.0f && loopStartCycle <= 0.0f) {
                loopStartCycle = cy;
            }
            hasCustomAnimLoop = true;
        }

        float moveSpeed = tbl.getFloat("MoveSpeed", 0.0f);
        float moveDir = tbl.getFloat("MoveDir", 0.0f);
        LuaTable tca = tbl.getTable("tC_TReA");
        if (tca != null) {
            if (moveSpeed <= 0.0f) {
                moveSpeed = tca.getFloat("MoveSpeed", 0.0f);
            }
            if (moveDir <= 0.0f) {
                moveDir = tca.getFloat("MoveDir", 0.0f);
            }
        }

        boolean traversal = moveSpeed > 0.0f || moveDir > 0.0f;
        boolean looping = autoReAnim || noStopLoop || hasCustomAnimLoop;
        String explicitName = tbl.getString("GetName").trim();

        return new CoreActMeta(
                keyLower,
                rnAnim,
                looping,
                introTimeSec,
                loopResetTimeSec,
                loopStartCycle,
                traversal,
                moveSpeed,
                explicitName
        );
    }

    private static String resolveExistingSound(String normalizedSoundPath, Set<String> allVfsPaths) {
        if (normalizedSoundPath == null || normalizedSoundPath.isEmpty()) {
            return "";
        }
        String norm = SourceVfs.normalize(normalizedSoundPath);
        if (allVfsPaths.contains(norm)) {
            return norm;
        }
        if (!norm.startsWith("sound/") && allVfsPaths.contains("sound/" + norm)) {
            return "sound/" + norm;
        }
        return norm;
    }

    private static String resolveIconPath(
            String iconHint,
            String keyLower,
            String seqLower,
            Set<String> allVfsPaths
    ) {
        List<String> candidates = new ArrayList<>();
        if (iconHint != null && !iconHint.isBlank()) {
            String norm = SourceVfs.normalize(iconHint);
            candidates.add(norm);
            if (!norm.startsWith("materials/")) {
                candidates.add("materials/" + norm);
            }
        }
        for (String stem : List.of(keyLower, seqLower)) {
            if (stem == null || stem.isBlank()) {
                continue;
            }
            candidates.add("materials/actmod/cumact/" + stem + ".png");
            candidates.add("materials/actmod/iacto/" + stem + ".png");
            candidates.add("materials/actmod/cumact/" + stem + ".jpg");
            candidates.add("materials/actmod/iacto/" + stem + ".jpg");
        }
        for (String c : candidates) {
            if (allVfsPaths.contains(c)) {
                return c;
            }
        }
        return "";
    }

    private static String deriveCoreCategory(
            String keyLower,
            String mdlPath,
            ActModLanData lanData,
            WosDynaBaseParser.DynaBaseRegistry dynaBase
    ) {
        String lowerMdl = SourceVfs.normalize(mdlPath);
        if (keyLower.startsWith("amod_fortnite_") || lowerMdl.contains("/add_fortnite/")) {
            return "Fortnite";
        }
        if (keyLower.startsWith("amod_mmd_") || lowerMdl.contains("/add_mmd/")) {
            return "MMD";
        }
        if (keyLower.startsWith("amod_pubg_") || lowerMdl.contains("/add_pubg/")) {
            return "PUBG";
        }
        if (keyLower.startsWith("amod_mixamo_")) {
            return "Mixamo";
        }
        Map<String, String> mixamoNames = lanData.namesByCategoryLower().get("mixamo");
        if (mixamoNames != null && mixamoNames.containsKey(stripActModPrefix(keyLower))) {
            return "Mixamo";
        }
        if (keyLower.startsWith("amod_am4_")
                || keyLower.startsWith("amod_dance_")
                || keyLower.startsWith("amod_taunt_")
                || keyLower.startsWith("amod_angry_")
                || keyLower.startsWith("amod_drip_")
                || keyLower.startsWith("taunt_")
                || keyLower.startsWith("gmod_")
                || lowerMdl.contains("/add_taunt/")) {
            return "GMod";
        }
        // Pure-DynaBase emote pack fallback category from RegisterSource({ Name = ... }) or PreLoadAnimations
        String dynaSourceName = dynaBase.sourceNameByMdlPath().get(lowerMdl);
        if (dynaSourceName != null && !dynaSourceName.isBlank()) {
            return normalizeMultiPartCategoryName(dynaSourceName);
        }
        // Fallback category from parent folder name
        int lastSlash = lowerMdl.lastIndexOf('/');
        if (lastSlash > 0) {
            String dir = lowerMdl.substring(0, lastSlash);
            int prevSlash = dir.lastIndexOf('/');
            String folder = prevSlash >= 0 ? dir.substring(prevSlash + 1) : dir;
            if (!folder.isEmpty() && !folder.equals("player") && !folder.equals("models")) {
                return humanizeStem(folder);
            }
        }
        return "Custom";
    }

    private static @Nullable String inferLanGroup(String keyLower) {
        if (keyLower.startsWith("amod_fortnite_")) {
            return "fortnite";
        }
        if (keyLower.startsWith("amod_mmd_")) {
            return "mmd";
        }
        if (keyLower.startsWith("amod_pubg_")) {
            return "pubg";
        }
        if (keyLower.startsWith("amod_mixamo_")) {
            return "mixamo";
        }
        if (keyLower.startsWith("amod_am4_")) {
            return "am4";
        }
        return null;
    }

    static String stripActModPrefix(String keyLower) {
        if (keyLower == null) {
            return "";
        }
        for (String prefix : List.of("amod_fortnite_", "amod_mmd_", "amod_pubg_", "amod_mixamo_", "amod_am4_", "amod_")) {
            if (keyLower.startsWith(prefix) && keyLower.length() > prefix.length()) {
                return keyLower.substring(prefix.length());
            }
        }
        return keyLower;
    }

    private static String stripEmoteDisplayPrefix(String keyLower) {
        String stripped = stripActModPrefix(keyLower);
        for (String prefix : List.of(
                "wos_uap_fortnite_",
                "wos_uap_mocap_",
                "wos_uap_other_",
                "wos_uap_tf2_",
                "wos_uap_"
        )) {
            if (stripped.startsWith(prefix) && stripped.length() > prefix.length()) {
                return stripped.substring(prefix.length());
            }
        }
        return stripped;
    }

    private static String formatAddonFallbackCategory(String stem) {
        String label = humanizeStem(stem);
        if (label.equalsIgnoreCase("tf2")) {
            return "TF2";
        }
        return label;
    }

    private static String normalizeMultiPartCategoryName(String name) {
        String trimmed = name.trim();
        String merged = trimmed
                .replaceAll("(?i)\\s*(?:\\(\\s*part\\s+\\d+\\s*\\)|-\\s*part\\s+\\d+|\\bpart\\s+\\d+)\\s*$", "")
                .trim();
        return merged.isEmpty() ? trimmed : merged;
    }

    static String normalizeEmoteId(String rawKey) {
        String lower = rawKey != null ? rawKey.trim().toLowerCase(Locale.ROOT) : "";
        if (lower.startsWith("amod_") && lower.length() > 5) {
            lower = lower.substring(5);
        }
        lower = lower.replaceAll("[^a-z0-9_:\\-]+", "_").replaceAll("^_+|_+$", "");
        return lower.isEmpty() ? "emote" : lower;
    }

    private static String allocateUniqueId(String baseId, Map<String, EmoteDefinition> existing) {
        if (!existing.containsKey(baseId)) {
            return baseId;
        }
        int suffix = 2;
        while (existing.containsKey(baseId + "_" + suffix)) {
            suffix++;
        }
        return baseId + "_" + suffix;
    }

    static String normalizeSoundPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String norm = SourceVfs.normalize(rawPath);
        if (norm.isEmpty()) {
            return "";
        }
        return norm.startsWith("sound/") ? norm : "sound/" + norm;
    }

    static String humanizeStem(String stem) {
        if (stem == null || stem.isBlank()) {
            return "Emote";
        }
        String cleaned = stem.replaceAll("([a-z])([A-Z])", "$1 $2");
        String[] parts = cleaned.split("[_\\-\\s]+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(p.charAt(0)));
            if (p.length() > 1) {
                sb.append(p.substring(1));
            }
        }
        return sb.isEmpty() ? stem : sb.toString();
    }

    private static String fileNameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static @Nullable LuaValue findAssignmentEndingWith(Map<String, LuaValue> assignments, String suffix) {
        for (Map.Entry<String, LuaValue> entry : assignments.entrySet()) {
            String key = entry.getKey();
            if (key.equals(suffix) || key.endsWith("." + suffix)) {
                return entry.getValue();
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Minimal Recursive-Descent GLua Table / Expression Parser
    // -------------------------------------------------------------------------

    private sealed interface LuaValue permits LuaNil, LuaBool, LuaNumber, LuaString, LuaTable {
        default String asString() {
            return "";
        }
    }

    private enum LuaNil implements LuaValue {
        INSTANCE
    }

    private record LuaBool(boolean value) implements LuaValue {
        @Override
        public String asString() {
            return Boolean.toString(value);
        }
    }

    private record LuaNumber(double value) implements LuaValue {
        @Override
        public String asString() {
            return Double.toString(value);
        }
    }

    private record LuaString(String value) implements LuaValue {
        @Override
        public String asString() {
            return value;
        }
    }

    private static final class LuaTable implements LuaValue {
        final Map<String, LuaValue> entries = new LinkedHashMap<>();
        final Map<Integer, LuaValue> arrayEntries = new LinkedHashMap<>();

        @Nullable LuaValue get(String key) {
            return entries.get(key);
        }

        @Nullable LuaTable getTable(String key) {
            LuaValue v = entries.get(key);
            return v instanceof LuaTable t ? t : null;
        }

        String getString(String key) {
            LuaValue v = entries.get(key);
            return v instanceof LuaString s ? s.value : "";
        }

        boolean getBoolean(String key, boolean fallback) {
            LuaValue v = entries.get(key);
            return v instanceof LuaBool b ? b.value : fallback;
        }

        float getFloat(String key, float fallback) {
            LuaValue v = entries.get(key);
            return v instanceof LuaNumber n && Double.isFinite(n.value) ? (float) n.value : fallback;
        }

        @Nullable Float getNullableFloat(String key) {
            LuaValue v = entries.get(key);
            return v instanceof LuaNumber n && Double.isFinite(n.value) ? (float) n.value : null;
        }

        @Nullable LuaValue getArrayValue(int oneBasedIdx) {
            LuaValue v = arrayEntries.get(oneBasedIdx);
            if (v != null) {
                return v;
            }
            return entries.get(Integer.toString(oneBasedIdx));
        }

        String getArrayString(int oneBasedIdx) {
            LuaValue v = getArrayValue(oneBasedIdx);
            return v instanceof LuaString s ? s.value : "";
        }

        float getArrayFloat(int oneBasedIdx, float fallback) {
            LuaValue v = getArrayValue(oneBasedIdx);
            return v instanceof LuaNumber n && Double.isFinite(n.value) ? (float) n.value : fallback;
        }
    }

    private enum TokenType {
        IDENT, STRING, NUMBER, CONCAT,
        LBRACE, RBRACE, LBRACKET, RBRACKET, LPAREN, RPAREN,
        EQ, COMMA, SEMI, DOT, PLUS, MINUS, STAR, SLASH, EOF
    }

    private record Token(TokenType type, String text) {
    }

    private static final class LuaParser {
        private final List<Token> tokens;
        private int pos = 0;
        final Map<String, LuaValue> localVars = new HashMap<>();
        final Map<String, LuaValue> assignments = new LinkedHashMap<>();

        LuaParser(String src) {
            this.tokens = tokenize(src);
        }

        void parseTopLevelAssignments() {
            int safety = 0;
            while (!atEnd() && safety++ < 2_000_000) {
                Token t = peek();
                if (t.type == TokenType.IDENT && t.text.equals("local")) {
                    parseLocalDeclaration();
                    continue;
                }
                if (t.type == TokenType.IDENT) {
                    int save = pos;
                    String lhs = parseDottedName();
                    if (lhs != null && match(TokenType.EQ)) {
                        // Handle `X = X or { ... }` pattern used in am_actmod_lan.lua
                        if (peek().type == TokenType.IDENT) {
                            int exprStart = pos;
                            String maybeSame = parseDottedName();
                            if (maybeSame != null && peek().type == TokenType.IDENT && peek().text.equals("or")) {
                                pos++; // consume 'or'
                                if (peek().type == TokenType.LBRACE) {
                                    LuaValue val = parseExpression();
                                    assignments.put(lhs, val);
                                    continue;
                                }
                            }
                            pos = exprStart;
                        }
                        if (peek().type == TokenType.LBRACE) {
                            LuaValue val = parseExpression();
                            assignments.put(lhs, val);
                            continue;
                        }
                    }
                    pos = save + 1;
                    continue;
                }
                pos++;
            }
        }

        @Nullable LuaValue parseReturnTable() {
            int safety = 0;
            while (!atEnd() && safety++ < 2_000_000) {
                Token t = peek();
                if (t.type == TokenType.IDENT && t.text.equals("local")) {
                    parseLocalDeclaration();
                    continue;
                }
                if (t.type == TokenType.IDENT && t.text.equals("return")) {
                    pos++;
                    if (peek().type == TokenType.LBRACE) {
                        return parseTable();
                    }
                    return parseExpression();
                }
                pos++;
            }
            return null;
        }

        private void parseLocalDeclaration() {
            pos++; // consume 'local'
            if (peek().type == TokenType.IDENT && peek().text.equals("function")) {
                pos++;
                return;
            }
            List<String> names = new ArrayList<>();
            if (peek().type != TokenType.IDENT) {
                return;
            }
            names.add(next().text);
            while (match(TokenType.COMMA)) {
                if (peek().type == TokenType.IDENT) {
                    names.add(next().text);
                } else {
                    break;
                }
            }
            if (!match(TokenType.EQ)) {
                return;
            }
            List<LuaValue> values = new ArrayList<>();
            values.add(parseExpression());
            while (match(TokenType.COMMA)) {
                values.add(parseExpression());
            }
            for (int i = 0; i < names.size() && i < values.size(); i++) {
                localVars.put(names.get(i), values.get(i));
            }
        }

        private @Nullable String parseDottedName() {
            if (peek().type != TokenType.IDENT) {
                return null;
            }
            StringBuilder sb = new StringBuilder(next().text);
            while (match(TokenType.DOT)) {
                if (peek().type == TokenType.IDENT) {
                    sb.append('.').append(next().text);
                } else {
                    return null;
                }
            }
            return sb.toString();
        }

        private LuaValue parseExpression() {
            LuaValue left = parseAddSub();
            while (match(TokenType.CONCAT)) {
                LuaValue right = parseAddSub();
                left = new LuaString(left.asString() + right.asString());
            }
            return left;
        }

        private LuaValue parseAddSub() {
            LuaValue left = parseMulDiv();
            while (peek().type == TokenType.PLUS || peek().type == TokenType.MINUS) {
                TokenType op = next().type;
                LuaValue right = parseMulDiv();
                if (left instanceof LuaNumber l && right instanceof LuaNumber r) {
                    left = new LuaNumber(op == TokenType.PLUS ? l.value + r.value : l.value - r.value);
                }
            }
            return left;
        }

        private LuaValue parseMulDiv() {
            LuaValue left = parseUnary();
            while (peek().type == TokenType.STAR || peek().type == TokenType.SLASH) {
                TokenType op = next().type;
                LuaValue right = parseUnary();
                if (left instanceof LuaNumber l && right instanceof LuaNumber r) {
                    double res = op == TokenType.STAR ? (l.value * r.value) : (r.value != 0.0 ? l.value / r.value : 0.0);
                    left = new LuaNumber(res);
                }
            }
            return left;
        }

        private LuaValue parseUnary() {
            if (match(TokenType.MINUS)) {
                LuaValue v = parseUnary();
                if (v instanceof LuaNumber n) {
                    return new LuaNumber(-n.value);
                }
                return LuaNil.INSTANCE;
            }
            return parsePrimary();
        }

        private LuaValue parsePrimary() {
            Token t = peek();
            switch (t.type) {
                case STRING -> {
                    pos++;
                    return new LuaString(t.text);
                }
                case NUMBER -> {
                    pos++;
                    try {
                        return new LuaNumber(Double.parseDouble(t.text));
                    } catch (NumberFormatException e) {
                        return new LuaNumber(0.0);
                    }
                }
                case LBRACE -> {
                    return parseTable();
                }
                case LPAREN -> {
                    pos++;
                    LuaValue inner = parseExpression();
                    match(TokenType.RPAREN);
                    return inner;
                }
                case IDENT -> {
                    pos++;
                    if (t.text.equals("true")) {
                        return new LuaBool(true);
                    }
                    if (t.text.equals("false")) {
                        return new LuaBool(false);
                    }
                    if (t.text.equals("nil")) {
                        return LuaNil.INSTANCE;
                    }
                    if (t.text.equals("function")) {
                        skipFunctionLiteral();
                        return LuaNil.INSTANCE;
                    }
                    LuaValue resolved = localVars.get(t.text);
                    // Consume any trailing .field / [idx] / (args) on unknown identifier expressions
                    while (peek().type == TokenType.DOT || peek().type == TokenType.LBRACKET || peek().type == TokenType.LPAREN) {
                        if (match(TokenType.DOT)) {
                            if (peek().type == TokenType.IDENT) {
                                pos++;
                            }
                        } else if (match(TokenType.LBRACKET)) {
                            parseExpression();
                            match(TokenType.RBRACKET);
                        } else if (match(TokenType.LPAREN)) {
                            skipBalanced(TokenType.LPAREN, TokenType.RPAREN);
                        }
                        resolved = null;
                    }
                    return resolved != null ? resolved : LuaNil.INSTANCE;
                }
                default -> {
                    return LuaNil.INSTANCE;
                }
            }
        }

        private LuaTable parseTable() {
            LuaTable table = new LuaTable();
            if (!match(TokenType.LBRACE)) {
                return table;
            }
            int nextArrayIdx = 1;
            int guard = 0;
            while (!atEnd() && peek().type != TokenType.RBRACE && guard++ < 500_000) {
                if (match(TokenType.COMMA) || match(TokenType.SEMI)) {
                    continue;
                }
                if (peek().type == TokenType.LBRACKET) {
                    pos++;
                    LuaValue keyVal = parseExpression();
                    match(TokenType.RBRACKET);
                    match(TokenType.EQ);
                    LuaValue val = parseExpression();
                    if (keyVal instanceof LuaNumber num) {
                        int idx = (int) Math.round(num.value);
                        table.arrayEntries.put(idx, val);
                        table.entries.put(Integer.toString(idx), val);
                    } else {
                        String keyStr = keyVal.asString();
                        if (!keyStr.isEmpty()) {
                            table.entries.put(keyStr, val);
                        }
                    }
                } else if (peek().type == TokenType.IDENT && peekAt(1).type == TokenType.EQ) {
                    String key = next().text;
                    pos++; // consume '='
                    LuaValue val = parseExpression();
                    table.entries.put(key, val);
                } else {
                    int before = pos;
                    LuaValue val = parseExpression();
                    table.arrayEntries.put(nextArrayIdx, val);
                    table.entries.put(Integer.toString(nextArrayIdx), val);
                    nextArrayIdx++;
                    if (pos == before) {
                        pos++; // prevent infinite loop on unexpected token
                    }
                }
                match(TokenType.COMMA);
                match(TokenType.SEMI);
            }
            match(TokenType.RBRACE);
            return table;
        }

        private void skipFunctionLiteral() {
            int depth = 1;
            while (!atEnd() && depth > 0) {
                Token t = next();
                if (t.type == TokenType.IDENT) {
                    if (t.text.equals("function") || t.text.equals("if") || t.text.equals("for")
                            || t.text.equals("while") || t.text.equals("do")) {
                        depth++;
                    } else if (t.text.equals("end")) {
                        depth--;
                    }
                }
            }
        }

        private void skipBalanced(TokenType open, TokenType close) {
            int depth = 1;
            while (!atEnd() && depth > 0) {
                TokenType tt = next().type;
                if (tt == open) {
                    depth++;
                } else if (tt == close) {
                    depth--;
                }
            }
        }

        private boolean atEnd() {
            return pos >= tokens.size() || tokens.get(pos).type == TokenType.EOF;
        }

        private Token peek() {
            return pos < tokens.size() ? tokens.get(pos) : new Token(TokenType.EOF, "");
        }

        private Token peekAt(int delta) {
            int idx = pos + delta;
            return idx < tokens.size() ? tokens.get(idx) : new Token(TokenType.EOF, "");
        }

        private Token next() {
            return pos < tokens.size() ? tokens.get(pos++) : new Token(TokenType.EOF, "");
        }

        private boolean match(TokenType expected) {
            if (peek().type == expected) {
                pos++;
                return true;
            }
            return false;
        }

        private static List<Token> tokenize(String src) {
            List<Token> out = new ArrayList<>();
            int n = src.length();
            int i = 0;
            // Strip UTF-8 BOM if present
            if (n > 0 && src.charAt(0) == '\uFEFF') {
                i = 1;
            }
            while (i < n) {
                char c = src.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                    continue;
                }
                // Lua comments: --[[ ... ]] or -- ...
                if (c == '-' && i + 1 < n && src.charAt(i + 1) == '-') {
                    if (i + 3 < n && src.charAt(i + 2) == '[' && src.charAt(i + 3) == '[') {
                        int end = src.indexOf("]]", i + 4);
                        i = end >= 0 ? end + 2 : n;
                    } else {
                        while (i < n && src.charAt(i) != '\n') {
                            i++;
                        }
                    }
                    continue;
                }
                // GLua C-style comments: // ... and /* ... */
                if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                    while (i < n && src.charAt(i) != '\n') {
                        i++;
                    }
                    continue;
                }
                if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                    int end = src.indexOf("*/", i + 2);
                    i = end >= 0 ? end + 2 : n;
                    continue;
                }
                // Strings
                if (c == '"' || c == '\'') {
                    char quote = c;
                    i++;
                    StringBuilder sb = new StringBuilder();
                    while (i < n) {
                        char sc = src.charAt(i++);
                        if (sc == '\\' && i < n) {
                            char esc = src.charAt(i++);
                            switch (esc) {
                                case 'n' -> sb.append('\n');
                                case 'r' -> sb.append('\r');
                                case 't' -> sb.append('\t');
                                default -> sb.append(esc);
                            }
                        } else if (sc == quote) {
                            break;
                        } else {
                            sb.append(sc);
                        }
                    }
                    out.add(new Token(TokenType.STRING, sb.toString()));
                    continue;
                }
                // Numbers
                if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(src.charAt(i + 1)))) {
                    int start = i;
                    while (i < n && (Character.isDigit(src.charAt(i)) || src.charAt(i) == '.')) {
                        if (src.charAt(i) == '.' && i + 1 < n && src.charAt(i + 1) == '.') {
                            break;
                        }
                        i++;
                    }
                    if (i < n && (src.charAt(i) == 'e' || src.charAt(i) == 'E')) {
                        i++;
                        if (i < n && (src.charAt(i) == '+' || src.charAt(i) == '-')) {
                            i++;
                        }
                        while (i < n && Character.isDigit(src.charAt(i))) {
                            i++;
                        }
                    }
                    out.add(new Token(TokenType.NUMBER, src.substring(start, i)));
                    continue;
                }
                // Identifiers
                if (Character.isLetter(c) || c == '_') {
                    int start = i;
                    while (i < n && (Character.isLetterOrDigit(src.charAt(i)) || src.charAt(i) == '_')) {
                        i++;
                    }
                    out.add(new Token(TokenType.IDENT, src.substring(start, i)));
                    continue;
                }
                // Concat '..'
                if (c == '.' && i + 1 < n && src.charAt(i + 1) == '.') {
                    out.add(new Token(TokenType.CONCAT, ".."));
                    i += 2;
                    continue;
                }
                switch (c) {
                    case '{' -> out.add(new Token(TokenType.LBRACE, "{"));
                    case '}' -> out.add(new Token(TokenType.RBRACE, "}"));
                    case '[' -> out.add(new Token(TokenType.LBRACKET, "["));
                    case ']' -> out.add(new Token(TokenType.RBRACKET, "]"));
                    case '(' -> out.add(new Token(TokenType.LPAREN, "("));
                    case ')' -> out.add(new Token(TokenType.RPAREN, ")"));
                    case '=' -> {
                        if (i + 1 < n && src.charAt(i + 1) == '=') {
                            i++; // skip '=='
                        } else {
                            out.add(new Token(TokenType.EQ, "="));
                        }
                    }
                    case ',' -> out.add(new Token(TokenType.COMMA, ","));
                    case ';' -> out.add(new Token(TokenType.SEMI, ";"));
                    case '.' -> out.add(new Token(TokenType.DOT, "."));
                    case '+' -> out.add(new Token(TokenType.PLUS, "+"));
                    case '-' -> out.add(new Token(TokenType.MINUS, "-"));
                    case '*' -> out.add(new Token(TokenType.STAR, "*"));
                    case '/' -> out.add(new Token(TokenType.SLASH, "/"));
                    default -> {
                        // Ignore other Lua punctuation (:, ~, <, >, etc.)
                    }
                }
                i++;
            }
            out.add(new Token(TokenType.EOF, ""));
            return out;
        }
    }
}
