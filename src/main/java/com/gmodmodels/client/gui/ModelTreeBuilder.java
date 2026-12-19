package com.gmodmodels.client.gui;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.config.CustomFoldersStore;
import com.gmodmodels.config.CustomFoldersStore.CustomFolder;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import com.gmodmodels.config.CustomFoldersStore.FolderEntry;
import com.gmodmodels.config.WeaponSettingsStore;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java helper that classifies catalog items (Models, Weapons, Emotes), manages user-created
 * custom folders, and builds collapsible tree rows for the model selector screen.
 */
public final class ModelTreeBuilder {
    public enum CatalogFilter {
        ALL,
        MODELS,
        WEAPONS,
        EMOTES
    }

    /**
     * Unified item metadata used by the G-menu catalog browser.
     */
    public record CatalogItem(
            EntryKind kind,
            String id,
            String displayName,
            String groupKey,
            @Nullable SourceModelDescriptor modelDescriptor,
            @Nullable EmoteDefinition emoteDefinition,
            boolean hiddenInBrowser
    ) {
        public CatalogItem(EntryKind kind, String id, String displayName, String groupKey,
                           SourceModelDescriptor modelDescriptor, EmoteDefinition emoteDefinition) {
            this(kind, id, displayName, groupKey, modelDescriptor, emoteDefinition, false);
        }

        public CatalogItem {
            kind = kind != null ? kind : EntryKind.MODEL;
            id = id != null ? id : "";
            displayName = displayName != null ? displayName : "";
            groupKey = groupKey != null ? groupKey : "";
        }

        public String normalizedKey() {
            return kind.serializedName() + ":" + id.trim().toLowerCase(Locale.ROOT);
        }
    }

    public sealed interface Row permits FolderRow, ModelRow, CatalogFolderRow, WeaponRow, EmoteRow, CustomFolderRow, CustomEntryRow {
    }

    public record FolderRow(String groupKey, int modelCount, boolean expanded, boolean containsSelected) implements Row {
    }

    public record ModelRow(SourceModelDescriptor descriptor, String groupKey) implements Row {
    }

    public record CatalogFolderRow(
            EntryKind sectionKind,
            String groupKey,
            String displayTitle,
            int itemCount,
            boolean expanded,
            boolean containsSelected
    ) implements Row {
    }

    public record WeaponRow(SourceModelDescriptor descriptor, String groupKey) implements Row {
    }

    public record EmoteRow(EmoteDefinition emote, String groupKey) implements Row {
    }

    public record CustomFolderRow(
            String folderName,
            int totalCount,
            int visibleCount,
            boolean expanded,
            boolean containsSelected
    ) implements Row {
    }

    public record CustomEntryRow(
            EntryKind kind,
            String id,
            String displayName,
            String subtitle,
            String folderName,
            @Nullable SourceModelDescriptor modelDescriptor,
            @Nullable EmoteDefinition emoteDefinition
    ) implements Row {
    }

    private static final Pattern WEAPON_FILE_KEYWORD = Pattern.compile(
            "(sword|blade|knife|crowbar|axe|katana|dagger|machete|hammer|bat|club|spear|scythe|"
                    + "wrench|saber|lightsaber|pistol|rifle|smg|shotgun|sniper|revolver|gun|weapon|"
                    + "glock|deagle|usp|mp5|mp7|ar2|rpg|crossbow|carbine|lmg|minigun|launcher|blaster|bow)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Comparator<SourceModelDescriptor> MODEL_ORDER = (a, b) -> {
        String nameA = a.displayName().isBlank() ? a.modelId() : a.displayName();
        String nameB = b.displayName().isBlank() ? b.modelId() : b.displayName();
        int cmp = String.CASE_INSENSITIVE_ORDER.compare(nameA, nameB);
        if (cmp != 0) {
            return cmp;
        }
        int idCmp = String.CASE_INSENSITIVE_ORDER.compare(a.modelId(), b.modelId());
        return idCmp != 0 ? idCmp : a.modelId().compareTo(b.modelId());
    };

    private ModelTreeBuilder() {
    }

    /**
     * Builds the ordered flat list of visible {@link FolderRow} and {@link ModelRow} entries
     * according to the current search query, expanded/collapsed group sets, and selected model ID.
     */
    public static List<Row> buildVisibleRows(
            List<SourceModelDescriptor> allModels,
            String searchQuery,
            Set<String> expandedGroups,
            Set<String> collapsedDuringSearch,
            @Nullable String selectedModelId
    ) {
        if (allModels == null || allModels.isEmpty()) {
            return List.of();
        }

        String q = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.ROOT) : "";
        boolean searching = !q.isEmpty();

        Map<String, List<SourceModelDescriptor>> grouped = new LinkedHashMap<>();
        for (SourceModelDescriptor desc : allModels) {
            if (desc == null) {
                continue;
            }
            if (searching
                    && !desc.displayName().toLowerCase(Locale.ROOT).contains(q)
                    && !desc.modelId().toLowerCase(Locale.ROOT).contains(q)
                    && !desc.sourceOrigin().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            String groupKey = groupKeyFor(desc);
            grouped.computeIfAbsent(groupKey, k -> new ArrayList<>()).add(desc);
        }

        if (grouped.isEmpty()) {
            return List.of();
        }

        List<String> sortedKeys = new ArrayList<>(grouped.keySet());
        sortedKeys.sort((a, b) -> {
            boolean aBuiltin = "Builtin".equalsIgnoreCase(a);
            boolean bBuiltin = "Builtin".equalsIgnoreCase(b);
            if (aBuiltin != bBuiltin) {
                return aBuiltin ? -1 : 1;
            }
            int cmp = String.CASE_INSENSITIVE_ORDER.compare(a, b);
            return cmp != 0 ? cmp : a.compareTo(b);
        });

        boolean hasSelected = selectedModelId != null && !selectedModelId.isBlank();
        List<Row> rows = new ArrayList<>();
        for (String groupKey : sortedKeys) {
            List<SourceModelDescriptor> groupModels = grouped.get(groupKey);
            groupModels.sort(MODEL_ORDER);

            boolean expanded = searching
                    ? (collapsedDuringSearch == null || !collapsedDuringSearch.contains(groupKey))
                    : (expandedGroups != null && expandedGroups.contains(groupKey));
            boolean containsSelected = hasSelected
                    && groupModels.stream().anyMatch(m -> selectedModelId.equals(m.modelId()));

            rows.add(new FolderRow(groupKey, groupModels.size(), expanded, containsSelected));
            if (expanded) {
                for (SourceModelDescriptor desc : groupModels) {
                    rows.add(new ModelRow(desc, groupKey));
                }
            }
        }
        return List.copyOf(rows);
    }

    /**
     * Locates the folder group key owning {@code modelId}, if present in {@code allModels}.
     */
    public static Optional<String> findGroupForModel(
            List<SourceModelDescriptor> allModels,
            @Nullable String modelId
    ) {
        if (allModels == null || modelId == null || modelId.isBlank()) {
            return Optional.empty();
        }
        for (SourceModelDescriptor desc : allModels) {
            if (desc != null && modelId.equals(desc.modelId())) {
                return Optional.of(groupKeyFor(desc));
            }
        }
        return Optional.empty();
    }

    /**
     * Fast, zero-mesh-load heuristic deciding whether a discovered {@link SourceModelDescriptor}
     * belongs in the Weapons bucket vs Models/Props bucket.
     */
    public static EntryKind classifyDescriptorKind(
            @Nullable SourceModelDescriptor desc,
            @Nullable String mdlVirtualPath,
            @Nullable SourceVfs.GmaHeaderInfo gmaHeader,
            boolean hasWeaponLuaHint,
            boolean hasSavedWeaponSettings
    ) {
        if (desc == null) {
            return EntryKind.MODEL;
        }
        String normPath = mdlVirtualPath != null
                ? mdlVirtualPath.replace('\\', '/').toLowerCase(Locale.ROOT)
                : "";
        String candidate = !normPath.isEmpty()
                ? normPath
                : desc.modelId().replace('\\', '/').toLowerCase(Locale.ROOT);
        int slash = candidate.lastIndexOf('/');
        String file = slash >= 0 ? candidate.substring(slash + 1) : candidate;

        // Playermodels, first-person view-arms (even inside models/weapons/), and ActMod emote props
        // must never be auto-categorized as weapons. Only an explicit manual category override wins.
        if (hasSavedWeaponSettings) {
            return EntryKind.WEAPON;
        }
        boolean explicitPlayermodelOrArms = isPlayermodelOrArmsPath(normPath, file);
        if (explicitPlayermodelOrArms) {
            return EntryKind.MODEL;
        }
        if (!normPath.isEmpty()
                && (normPath.startsWith("models/weapons/")
                || normPath.startsWith("models/swep/")
                || normPath.contains("/weapons/")
                || normPath.startsWith("weapons/"))) {
            return EntryKind.WEAPON;
        }
        boolean explicitUtilityProp = normPath.startsWith("models/bullets/")
                || normPath.startsWith("models/items/")
                || normPath.startsWith("models/tfa/")
                || normPath.contains("/attachments")
                || normPath.endsWith("/rtcircle.mdl");
        if (hasWeaponLuaHint && !explicitUtilityProp) {
            return EntryKind.WEAPON;
        }
        if (!explicitUtilityProp
                && gmaHeader != null
                && "weapon".equalsIgnoreCase(gmaHeader.addonType())) {
            return EntryKind.WEAPON;
        }
        if (!desc.builtin()) {
            if ((file.startsWith("v_") || file.startsWith("w_") || file.startsWith("c_"))
                    && WEAPON_FILE_KEYWORD.matcher(file).find()) {
                return EntryKind.WEAPON;
            }
        }
        return EntryKind.MODEL;
    }

    /**
     * Returns {@code true} for playermodel, first-person view-arms, and ActMod emote prop paths
     * that frequently live inside {@code models/weapons/} or alongside helper Lua scripts.
     */
    public static boolean isPlayermodelOrArmsPath(String normPath, String fileName) {
        return normPath.startsWith("models/player/")
                || normPath.contains("/players/")
                || normPath.contains("/playermodel")
                || normPath.startsWith("models/actmod/")
                || normPath.contains("/actmod/")
                || fileName.contains("c_arms")
                || fileName.contains("c_hands")
                || fileName.endsWith("_arms.mdl")
                || fileName.endsWith("_hands.mdl")
                || fileName.endsWith("_arm.mdl")
                || fileName.endsWith("_player.mdl")
                || fileName.endsWith("_playervarms.mdl")
                || fileName.endsWith("_pm.mdl");
    }

    /**
     * Returns {@code true} when a Lua file under {@code lua/weapons/} represents an actual equippable
     * SWEP rather than a Toolgun STool, ActMod emote selector, or TFA base script.
     */
    public static boolean isWeaponSwepLuaPath(@Nullable String luaPath) {
        if (luaPath == null || luaPath.isBlank()) {
            return false;
        }
        String norm = luaPath.replace('\\', '/').toLowerCase(Locale.ROOT);
        if (!norm.startsWith("lua/weapons/")) {
            return false;
        }
        String rel = norm.substring("lua/weapons/".length());
        if (rel.startsWith("gmod_tool/") || rel.startsWith("aact_") || rel.contains("actmod")) {
            return false;
        }
        int slash = rel.indexOf('/');
        String stem = slash > 0 ? rel.substring(0, slash) : rel;
        return !(stem.startsWith("tfa_") && stem.contains("base"));
    }

    /**
     * Classifies all models from {@code manager} plus {@code emotes} into a unified catalog list
     * using cached per-mount path scans. Only possible duplicates need geometry comparisons.
     */
    public static List<CatalogItem> buildCatalogItems(
            @Nullable ISourceModelManager manager,
            List<SourceModelDescriptor> descriptors,
            List<EmoteDefinition> emotes
    ) {
        List<CatalogItem> out = new ArrayList<>((descriptors != null ? descriptors.size() : 0) + (emotes != null ? emotes.size() : 0));
        SourceVfs vfs = manager != null ? manager.getVfs() : null;
        WeaponSettingsStore weaponStore = WeaponSettingsStore.getInstance();
        Map<SourceVfs.Mount, Boolean> mountHasWeaponLuaCache = new HashMap<>();

        if (descriptors != null) {
            for (SourceModelDescriptor desc : descriptors) {
                if (desc == null) {
                    continue;
                }
                String mdlPath = vfs != null ? vfs.findMdlVirtualPath(desc.modelId()) : null;
                SourceVfs.GmaHeaderInfo gmaHeader = vfs != null ? vfs.getGmaHeaderForPath(desc.modelId()) : null;
                boolean hasWeaponLua = false;
                if (vfs != null && !desc.builtin()) {
                    SourceVfs.Mount mount = vfs.findMountForPath(desc.modelId());
                    if (mount != null) {
                        hasWeaponLua = mountHasWeaponLuaCache.computeIfAbsent(mount,
                                m -> {
                                    List<String> luaPaths = m.listPathsWithSuffix(".lua");
                                    return !luaPaths.isEmpty() && luaPaths.stream().anyMatch(ModelTreeBuilder::isWeaponSwepLuaPath);
                                });
                    }
                }
                boolean hasManualWeaponOverride = weaponStore.hasManualCategory(desc.modelId());
                EntryKind kind = classifyDescriptorKind(desc, mdlPath, gmaHeader, hasWeaponLua, hasManualWeaponOverride);
                String origin = groupKeyFor(desc);
                String name = desc.displayName().isBlank() ? desc.modelId() : desc.displayName();
                out.add(new CatalogItem(kind, desc.modelId(), name, origin, desc, null));
            }
        }

        if (vfs != null) {
            Set<String> hidden = ModelVariantFilter.hiddenModels(vfs, out);
            // Keep the original descriptor available for saved custom folders and active selections.
            out.replaceAll(item -> hidden.contains(item.id())
                    ? new CatalogItem(item.kind(), item.id(), item.displayName(), item.groupKey(),
                            item.modelDescriptor(), item.emoteDefinition(), true)
                    : item);
        }

        if (emotes != null) {
            for (EmoteDefinition emote : emotes) {
                if (emote == null) {
                    continue;
                }
                String cat = (emote.category() == null || emote.category().isBlank()) ? "General" : emote.category();
                String name = (emote.displayName() == null || emote.displayName().isBlank()) ? emote.id() : emote.displayName();
                out.add(new CatalogItem(EntryKind.EMOTE, emote.id(), name, cat, null, emote));
            }
        }
        return List.copyOf(out);
    }

    /**
     * Builds visible tree rows combining user-created custom folders at the top, followed by
     * Models, Weapons, and/or Emotes depending on {@code filter} and {@code searchQuery}.
     */
    public static List<Row> buildCatalogRows(
            List<CatalogItem> catalogItems,
            List<CustomFolder> customFolders,
            CatalogFilter filter,
            String searchQuery,
            Set<String> expandedGroups,
            Set<String> expandedCustomFolders,
            Set<String> collapsedDuringSearch,
            @Nullable EntryKind selectedKind,
            @Nullable String selectedId
    ) {
        CatalogFilter activeFilter = filter != null ? filter : CatalogFilter.ALL;
        String q = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.ROOT) : "";
        boolean searching = !q.isEmpty();

        Map<String, CatalogItem> byNormalizedKey = new HashMap<>();
        if (catalogItems != null) {
            for (CatalogItem item : catalogItems) {
                if (item != null) {
                    byNormalizedKey.putIfAbsent(item.normalizedKey(), item);
                }
            }
        }

        List<Row> rows = new ArrayList<>();
        boolean hasSelected = selectedKind != null && selectedId != null && !selectedId.isBlank();

        // 1. User-created custom folders (shown at top so newly created folders are immediately visible)
        if (customFolders != null) {
            for (CustomFolder folder : customFolders) {
                if (folder == null || folder.name().isEmpty()) {
                    continue;
                }
                List<CustomEntryRow> matchingEntries = new ArrayList<>();
                boolean containsSel = false;
                boolean folderNameMatchesQuery = searching && folder.name().toLowerCase(Locale.ROOT).contains(q);

                for (FolderEntry entry : folder.entries()) {
                    if (activeFilter == CatalogFilter.MODELS && entry.kind() != EntryKind.MODEL) {
                        continue;
                    }
                    if (activeFilter == CatalogFilter.WEAPONS && entry.kind() != EntryKind.WEAPON) {
                        continue;
                    }
                    if (activeFilter == CatalogFilter.EMOTES && entry.kind() != EntryKind.EMOTE) {
                        continue;
                    }
                    CatalogItem resolved = byNormalizedKey.get(entry.normalizedKey());
                    String dispName = resolved != null && !resolved.displayName().isBlank()
                            ? resolved.displayName()
                            : shortenEntryId(entry.id());
                    String subtitle = resolved != null ? resolved.groupKey() : entry.id();
                    if (searching && !folderNameMatchesQuery
                            && !dispName.toLowerCase(Locale.ROOT).contains(q)
                            && !entry.id().toLowerCase(Locale.ROOT).contains(q)
                            && !subtitle.toLowerCase(Locale.ROOT).contains(q)) {
                        continue;
                    }
                    if (hasSelected && entry.matches(selectedKind, selectedId)) {
                        containsSel = true;
                    }
                    matchingEntries.add(new CustomEntryRow(
                            entry.kind(),
                            entry.id(),
                            dispName,
                            subtitle,
                            folder.name(),
                            resolved != null ? resolved.modelDescriptor() : null,
                            resolved != null ? resolved.emoteDefinition() : null
                    ));
                }

                // During search, hide custom folders that don't match query; otherwise show empty folders too
                if (searching && matchingEntries.isEmpty() && !folderNameMatchesQuery) {
                    continue;
                }

                String folderKeyLower = folder.name().toLowerCase(Locale.ROOT);
                String searchCollapseKey = "custom:" + folderKeyLower;
                boolean expanded = searching
                        ? (collapsedDuringSearch == null || !collapsedDuringSearch.contains(searchCollapseKey))
                        : (expandedCustomFolders != null && expandedCustomFolders.contains(folderKeyLower));

                rows.add(new CustomFolderRow(
                        folder.name(),
                        folder.entries().size(),
                        matchingEntries.size(),
                        expanded,
                        containsSel
                ));
                if (expanded) {
                    rows.addAll(matchingEntries);
                }
            }
        }

        // 2. Built-in categorized tree sections (Models -> Weapons -> Emotes)
        if (catalogItems != null && !catalogItems.isEmpty()) {
            if (activeFilter == CatalogFilter.ALL || activeFilter == CatalogFilter.MODELS) {
                appendModelOrWeaponSection(
                        rows, catalogItems, EntryKind.MODEL, searching, q,
                        expandedGroups, collapsedDuringSearch, selectedKind, selectedId, hasSelected
                );
            }
            if (activeFilter == CatalogFilter.ALL || activeFilter == CatalogFilter.WEAPONS) {
                appendModelOrWeaponSection(
                        rows, catalogItems, EntryKind.WEAPON, searching, q,
                        expandedGroups, collapsedDuringSearch, selectedKind, selectedId, hasSelected
                );
            }
            if (activeFilter == CatalogFilter.ALL || activeFilter == CatalogFilter.EMOTES) {
                appendEmoteSection(
                        rows, catalogItems, searching, q,
                        expandedGroups, collapsedDuringSearch, selectedKind, selectedId, hasSelected
                );
            }
        }

        return List.copyOf(rows);
    }

    private static void appendModelOrWeaponSection(
            List<Row> rows,
            List<CatalogItem> catalogItems,
            EntryKind sectionKind,
            boolean searching,
            String queryLower,
            Set<String> expandedGroups,
            Set<String> collapsedDuringSearch,
            @Nullable EntryKind selectedKind,
            @Nullable String selectedId,
            boolean hasSelected
    ) {
        Map<String, List<SourceModelDescriptor>> grouped = new LinkedHashMap<>();
        for (CatalogItem item : catalogItems) {
            if (item == null || item.hiddenInBrowser() || item.kind() != sectionKind || item.modelDescriptor() == null) {
                continue;
            }
            SourceModelDescriptor desc = item.modelDescriptor();
            if (searching
                    && !desc.displayName().toLowerCase(Locale.ROOT).contains(queryLower)
                    && !desc.modelId().toLowerCase(Locale.ROOT).contains(queryLower)
                    && !desc.sourceOrigin().toLowerCase(Locale.ROOT).contains(queryLower)) {
                continue;
            }
            grouped.computeIfAbsent(groupKeyFor(desc), k -> new ArrayList<>()).add(desc);
        }
        if (grouped.isEmpty()) {
            return;
        }

        List<String> sortedKeys = new ArrayList<>(grouped.keySet());
        sortedKeys.sort((a, b) -> {
            boolean aBuiltin = "Builtin".equalsIgnoreCase(a);
            boolean bBuiltin = "Builtin".equalsIgnoreCase(b);
            if (aBuiltin != bBuiltin) {
                return aBuiltin ? -1 : 1;
            }
            int cmp = String.CASE_INSENSITIVE_ORDER.compare(a, b);
            return cmp != 0 ? cmp : a.compareTo(b);
        });

        for (String originKey : sortedKeys) {
            List<SourceModelDescriptor> groupModels = grouped.get(originKey);
            groupModels.sort(MODEL_ORDER);
            String stateKey = sectionKind == EntryKind.MODEL ? originKey : ("weapon:" + originKey);
            boolean expanded = searching
                    ? (collapsedDuringSearch == null || !collapsedDuringSearch.contains(stateKey))
                    : (expandedGroups != null && expandedGroups.contains(stateKey));
            boolean containsSelected = hasSelected
                    && selectedKind == sectionKind
                    && groupModels.stream().anyMatch(m -> selectedId.equals(m.modelId()));

            if (sectionKind == EntryKind.MODEL) {
                rows.add(new FolderRow(originKey, groupModels.size(), expanded, containsSelected));
                if (expanded) {
                    for (SourceModelDescriptor desc : groupModels) {
                        rows.add(new ModelRow(desc, originKey));
                    }
                }
            } else {
                rows.add(new CatalogFolderRow(
                        EntryKind.WEAPON, stateKey, originKey, groupModels.size(), expanded, containsSelected));
                if (expanded) {
                    for (SourceModelDescriptor desc : groupModels) {
                        rows.add(new WeaponRow(desc, stateKey));
                    }
                }
            }
        }
    }

    private static void appendEmoteSection(
            List<Row> rows,
            List<CatalogItem> catalogItems,
            boolean searching,
            String queryLower,
            Set<String> expandedGroups,
            Set<String> collapsedDuringSearch,
            @Nullable EntryKind selectedKind,
            @Nullable String selectedId,
            boolean hasSelected
    ) {
        Map<String, List<EmoteDefinition>> grouped = new LinkedHashMap<>();
        for (CatalogItem item : catalogItems) {
            if (item == null || item.kind() != EntryKind.EMOTE || item.emoteDefinition() == null) {
                continue;
            }
            EmoteDefinition emote = item.emoteDefinition();
            if (searching
                    && !emote.displayName().toLowerCase(Locale.ROOT).contains(queryLower)
                    && !emote.id().toLowerCase(Locale.ROOT).contains(queryLower)
                    && !emote.category().toLowerCase(Locale.ROOT).contains(queryLower)) {
                continue;
            }
            String cat = (emote.category() == null || emote.category().isBlank()) ? "General" : emote.category();
            grouped.computeIfAbsent(cat, k -> new ArrayList<>()).add(emote);
        }
        if (grouped.isEmpty()) {
            return;
        }

        List<String> sortedCats = new ArrayList<>(grouped.keySet());
        sortedCats.sort((a, b) -> {
            boolean aBuiltin = "Built-in".equalsIgnoreCase(a);
            boolean bBuiltin = "Built-in".equalsIgnoreCase(b);
            if (aBuiltin != bBuiltin) {
                return aBuiltin ? -1 : 1;
            }
            int cmp = String.CASE_INSENSITIVE_ORDER.compare(a, b);
            return cmp != 0 ? cmp : a.compareTo(b);
        });

        Comparator<EmoteDefinition> emoteOrder = (a, b) -> {
            String na = a.displayName().isBlank() ? a.id() : a.displayName();
            String nb = b.displayName().isBlank() ? b.id() : b.displayName();
            int cmp = String.CASE_INSENSITIVE_ORDER.compare(na, nb);
            return cmp != 0 ? cmp : a.id().compareToIgnoreCase(b.id());
        };

        for (String cat : sortedCats) {
            List<EmoteDefinition> catEmotes = grouped.get(cat);
            catEmotes.sort(emoteOrder);
            String stateKey = "emote:" + cat;
            boolean expanded = searching
                    ? (collapsedDuringSearch == null || !collapsedDuringSearch.contains(stateKey))
                    : (expandedGroups != null && expandedGroups.contains(stateKey));
            boolean containsSelected = hasSelected
                    && selectedKind == EntryKind.EMOTE
                    && catEmotes.stream().anyMatch(e -> selectedId.equalsIgnoreCase(e.id()));

            rows.add(new CatalogFolderRow(
                    EntryKind.EMOTE, stateKey, cat, catEmotes.size(), expanded, containsSelected));
            if (expanded) {
                for (EmoteDefinition emote : catEmotes) {
                    rows.add(new EmoteRow(emote, stateKey));
                }
            }
        }
    }

    private static String shortenEntryId(String id) {
        String norm = id.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash >= 0 && slash + 1 < norm.length() ? norm.substring(slash + 1) : norm;
    }

    private static String groupKeyFor(SourceModelDescriptor desc) {
        return desc.sourceOrigin().isBlank() ? "Other" : desc.sourceOrigin();
    }
}
