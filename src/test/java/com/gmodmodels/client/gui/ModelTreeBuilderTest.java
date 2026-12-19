package com.gmodmodels.client.gui;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.client.gui.ModelTreeBuilder.CatalogFilter;
import com.gmodmodels.client.gui.ModelTreeBuilder.CatalogItem;
import com.gmodmodels.config.CustomFoldersStore.CustomFolder;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import com.gmodmodels.config.CustomFoldersStore.FolderEntry;
import com.gmodmodels.source.vfs.SourceVfs;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModelTreeBuilderTest {
    private static List<SourceModelDescriptor> sampleModels() {
        return List.of(
                new SourceModelDescriptor("pack_z/zeta", "Zeta", "Zebra Pack", false),
                new SourceModelDescriptor("pack_z/alpha", "Alpha", "Zebra Pack", false),
                new SourceModelDescriptor("builtin:gmod_test_dummy", "GMod Test Dummy", "Builtin", true),
                new SourceModelDescriptor("pack_a/skipper", "Skipper", "Alpha Penguins", false),
                new SourceModelDescriptor("pack_a/kowalski", "Kowalski", "Alpha Penguins", false),
                new SourceModelDescriptor("loose/mystery", "Mystery", "", false)
        );
    }

    @Test
    void groupsBySourceOriginWithBuiltinFirstAndAlphabeticalOrder() {
        Set<String> expanded = Set.of("Builtin", "Alpha Penguins", "Other", "Zebra Pack");
        List<ModelTreeBuilder.Row> rows = ModelTreeBuilder.buildVisibleRows(
                sampleModels(), "", expanded, Set.of(), null
        );

        List<String> folderOrder = rows.stream()
                .filter(ModelTreeBuilder.FolderRow.class::isInstance)
                .map(r -> ((ModelTreeBuilder.FolderRow) r).groupKey())
                .toList();
        assertEquals(List.of("Builtin", "Alpha Penguins", "Other", "Zebra Pack"), folderOrder);

        // Verify models inside Zebra Pack are sorted alphabetically (Alpha before Zeta)
        int zebraIdx = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i) instanceof ModelTreeBuilder.FolderRow f && "Zebra Pack".equals(f.groupKey())) {
                zebraIdx = i;
                break;
            }
        }
        assertTrue(zebraIdx >= 0);
        assertEquals("Alpha", ((ModelTreeBuilder.ModelRow) rows.get(zebraIdx + 1)).descriptor().displayName());
        assertEquals("Zeta", ((ModelTreeBuilder.ModelRow) rows.get(zebraIdx + 2)).descriptor().displayName());
    }

    @Test
    void collapsedGroupsShowOnlyFoldersWithExactCountsAndExpandRevealsChildren() {
        List<SourceModelDescriptor> models = sampleModels();
        List<ModelTreeBuilder.Row> collapsed = ModelTreeBuilder.buildVisibleRows(
                models, "", Set.of(), Set.of(), null
        );

        assertEquals(4, collapsed.size());
        assertTrue(collapsed.stream().allMatch(ModelTreeBuilder.FolderRow.class::isInstance));
        ModelTreeBuilder.FolderRow penguins = (ModelTreeBuilder.FolderRow) collapsed.get(1);
        assertEquals("Alpha Penguins", penguins.groupKey());
        assertEquals(2, penguins.modelCount());
        assertFalse(penguins.expanded());

        Set<String> expanded = new LinkedHashSet<>();
        expanded.add("Alpha Penguins");
        List<ModelTreeBuilder.Row> withExpanded = ModelTreeBuilder.buildVisibleRows(
                models, "", expanded, Set.of(), null
        );

        assertEquals(6, withExpanded.size());
        ModelTreeBuilder.FolderRow expandedPenguins = (ModelTreeBuilder.FolderRow) withExpanded.get(1);
        assertTrue(expandedPenguins.expanded());
        assertInstanceOf(ModelTreeBuilder.ModelRow.class, withExpanded.get(2));
        assertEquals("Kowalski", ((ModelTreeBuilder.ModelRow) withExpanded.get(2)).descriptor().displayName());
        assertInstanceOf(ModelTreeBuilder.ModelRow.class, withExpanded.get(3));
        assertEquals("Skipper", ((ModelTreeBuilder.ModelRow) withExpanded.get(3)).descriptor().displayName());
    }

    @Test
    void containsSelectedAndFindGroupForModelMatchCorrectFolder() {
        List<SourceModelDescriptor> models = sampleModels();
        assertEquals(Optional.of("Zebra Pack"), ModelTreeBuilder.findGroupForModel(models, "pack_z/zeta"));
        assertEquals(Optional.of("Other"), ModelTreeBuilder.findGroupForModel(models, "loose/mystery"));
        assertEquals(Optional.empty(), ModelTreeBuilder.findGroupForModel(models, "missing:id"));

        List<ModelTreeBuilder.Row> rows = ModelTreeBuilder.buildVisibleRows(
                models, "", Set.of(), Set.of(), "pack_z/zeta"
        );
        for (ModelTreeBuilder.Row row : rows) {
            ModelTreeBuilder.FolderRow folder = (ModelTreeBuilder.FolderRow) row;
            assertEquals("Zebra Pack".equals(folder.groupKey()), folder.containsSelected());
        }
    }

    @Test
    void searchAutoExpandsMatchingGroupsWithoutMutatingExpandedSetAndRespectsCollapseOverrides() {
        List<SourceModelDescriptor> models = sampleModels();
        Set<String> expandedGroups = new HashSet<>();
        Set<String> collapsedDuringSearch = new HashSet<>();

        List<ModelTreeBuilder.Row> searchRows = ModelTreeBuilder.buildVisibleRows(
                models, "kowalski", expandedGroups, collapsedDuringSearch, null
        );

        assertTrue(expandedGroups.isEmpty(), "expandedGroups must not be mutated during search");
        assertEquals(2, searchRows.size());
        ModelTreeBuilder.FolderRow folder = (ModelTreeBuilder.FolderRow) searchRows.get(0);
        assertEquals("Alpha Penguins", folder.groupKey());
        assertEquals(1, folder.modelCount());
        assertTrue(folder.expanded());
        ModelTreeBuilder.ModelRow model = (ModelTreeBuilder.ModelRow) searchRows.get(1);
        assertEquals("pack_a/kowalski", model.descriptor().modelId());

        // Collapsing during search hides children while keeping folder visible
        collapsedDuringSearch.add("Alpha Penguins");
        List<ModelTreeBuilder.Row> overriddenRows = ModelTreeBuilder.buildVisibleRows(
                models, "kowalski", expandedGroups, collapsedDuringSearch, null
        );
        assertEquals(1, overriddenRows.size());
        assertFalse(((ModelTreeBuilder.FolderRow) overriddenRows.get(0)).expanded());
    }

    @Test
    void classifiesWeaponsVsModelsAndFiltersCatalogWithMixedCustomFolders() {
        SourceModelDescriptor playerDesc = new SourceModelDescriptor("pack/player/ralsei", "Ralsei", "Deltarune", false);
        SourceModelDescriptor weaponDesc = new SourceModelDescriptor("pack/weapons/dh2_sword", "DH2 Sword", "Dishonored 2", false);
        SourceModelDescriptor worldWeaponDesc = new SourceModelDescriptor("pack/w_dh2_sword", "W DH2 Sword", "Dishonored 2", false);
        SourceVfs.GmaHeaderInfo weaponGma = new SourceVfs.GmaHeaderInfo("Dishonored 2", "", "Reffi", 1, "weapon", List.of());

        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                playerDesc, "models/player/ralsei.mdl", weaponGma, false, false));
        assertEquals(EntryKind.WEAPON, ModelTreeBuilder.classifyDescriptorKind(
                weaponDesc, "models/weapons/dh2_sword.mdl", weaponGma, true, false));
        assertEquals(EntryKind.WEAPON, ModelTreeBuilder.classifyDescriptorKind(
                worldWeaponDesc, "models/weapons/w_dh2_sword.mdl", null, false, false));

        EmoteDefinition emote = new EmoteDefinition(
                "hdl_hipsdontlie", "Hips Don't Lie", "h4lix Fortnite",
                "models/player/hdl.mdl", "hdl_HipsDontLie", true, 0f, 0f, 0f, false, 0f, "", "", "", "", 0f, "", false
        );

        List<CatalogItem> items = List.of(
                new CatalogItem(EntryKind.MODEL, playerDesc.modelId(), playerDesc.displayName(), "Deltarune", playerDesc, null),
                new CatalogItem(EntryKind.WEAPON, weaponDesc.modelId(), weaponDesc.displayName(), "Dishonored 2", weaponDesc, null),
                new CatalogItem(EntryKind.EMOTE, emote.id(), emote.displayName(), emote.category(), null, emote)
        );
        List<CustomFolder> folders = List.of(
                new CustomFolder("Favorites", List.of(
                        new FolderEntry(EntryKind.MODEL, playerDesc.modelId()),
                        new FolderEntry(EntryKind.WEAPON, weaponDesc.modelId()),
                        new FolderEntry(EntryKind.EMOTE, emote.id())
                )),
                new CustomFolder("Empty Folder", List.of())
        );

        Set<String> expandedCustom = Set.of("favorites", "empty folder");
        Set<String> expandedGroups = Set.of("Deltarune", "weapon:Dishonored 2", "emote:h4lix Fortnite");

        List<ModelTreeBuilder.Row> allRows = ModelTreeBuilder.buildCatalogRows(
                items, folders, CatalogFilter.ALL, "", expandedGroups, expandedCustom, Set.of(), EntryKind.EMOTE, emote.id());
        assertInstanceOf(ModelTreeBuilder.CustomFolderRow.class, allRows.get(0));
        ModelTreeBuilder.CustomFolderRow favFolder = (ModelTreeBuilder.CustomFolderRow) allRows.get(0);
        assertEquals(3, favFolder.totalCount());
        assertEquals(3, favFolder.visibleCount());
        assertTrue(favFolder.containsSelected());
        assertTrue(allRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.CustomFolderRow f && "Empty Folder".equals(f.folderName())));
        assertTrue(allRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.ModelRow));
        assertTrue(allRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.WeaponRow));
        assertTrue(allRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.EmoteRow));

        List<ModelTreeBuilder.Row> modelOnlyRows = ModelTreeBuilder.buildCatalogRows(
                items, folders, CatalogFilter.MODELS, "", expandedGroups, expandedCustom, Set.of(), null, null);
        assertTrue(modelOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.ModelRow));
        assertFalse(modelOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.WeaponRow));
        assertFalse(modelOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.EmoteRow));

        List<ModelTreeBuilder.Row> weaponOnlyRows = ModelTreeBuilder.buildCatalogRows(
                items, folders, CatalogFilter.WEAPONS, "", expandedGroups, expandedCustom, Set.of(), null, null);
        assertFalse(weaponOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.ModelRow));
        assertFalse(weaponOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.EmoteRow));
        assertTrue(weaponOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.WeaponRow));
        long customEntriesInWeapons = weaponOnlyRows.stream().filter(ModelTreeBuilder.CustomEntryRow.class::isInstance).count();
        assertEquals(1, customEntriesInWeapons);

        List<ModelTreeBuilder.Row> emoteOnlyRows = ModelTreeBuilder.buildCatalogRows(
                items, folders, CatalogFilter.EMOTES, "", expandedGroups, expandedCustom, Set.of(), null, null);
        assertFalse(emoteOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.ModelRow));
        assertFalse(emoteOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.WeaponRow));
        assertTrue(emoteOnlyRows.stream().anyMatch(r -> r instanceof ModelTreeBuilder.EmoteRow));
    }

    @Test
    void excludesPlayermodelsViewArmsToolgunStoolsAndActModFromWeapons() {
        SourceModelDescriptor nikoArms = new SourceModelDescriptor("niko/c_arms_niko", "Niko Arms", "Niko", false);
        SourceModelDescriptor skelArms = new SourceModelDescriptor("skel/skeleton_minecraft_c_arms_citizen", "Skel Arms", "Skeleton", false);
        SourceModelDescriptor puroArm = new SourceModelDescriptor("puro/puro_arm", "Puro Arm", "Puro", false);
        SourceModelDescriptor fnafPm = new SourceModelDescriptor("fnaf/freddy_player", "Freddy", "FNAF", false);
        SourceModelDescriptor fnafArms = new SourceModelDescriptor("fnaf/freddy_playervarms", "Freddy Arms", "FNAF", false);
        SourceModelDescriptor actProp = new SourceModelDescriptor("actmod/guitar_metal", "Guitar", "ActMod", false);
        SourceModelDescriptor realKnife = new SourceModelDescriptor("knife/c_crowbar", "Knife", "CafeRev", false);
        SourceModelDescriptor kfcBucket = new SourceModelDescriptor("kfc/kfcbucket", "KFC Bucket", "KFC", false);
        SourceModelDescriptor dryBones = new SourceModelDescriptor("drybones/dry_bones", "Dry Bones", "Dry Bones", false);

        SourceVfs.GmaHeaderInfo weaponGma = new SourceVfs.GmaHeaderInfo("Test", "", "Author", 1, "weapon", List.of());

        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                nikoArms, "models/weapons/c_arms_niko.mdl", weaponGma, true, false));
        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                skelArms, "models/weapons/skeleton_minecraft_c_arms_citizen.mdl", null, false, false));
        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                puroArm, "models/remodel/puroviewmodel/puro_arm.mdl", null, false, false));
        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                fnafPm, "models/i6nis/freddy_player.mdl", null, false, false));
        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                fnafArms, "models/i6nis/freddy_playervarms.mdl", null, false, false));
        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                actProp, "models/actmod/guitar_metal.mdl", null, true, false));

        // Real weapons and explicit manual overrides still stay WEAPON
        assertEquals(EntryKind.WEAPON, ModelTreeBuilder.classifyDescriptorKind(
                realKnife, "models/weapons/c_crowbar.mdl", weaponGma, false, false));
        assertEquals(EntryKind.WEAPON, ModelTreeBuilder.classifyDescriptorKind(
                kfcBucket, "models/fr3ddy45/kfcbucket.mdl", null, true, false));
        assertEquals(EntryKind.WEAPON, ModelTreeBuilder.classifyDescriptorKind(
                dryBones, "models/a_thing/supermario/dry_bones.mdl", null, false, true));

        // Non-weapon Lua scripts under lua/weapons/ must be rejected
        assertFalse(ModelTreeBuilder.isWeaponSwepLuaPath("lua/weapons/gmod_tool/stools/joint.lua"));
        assertFalse(ModelTreeBuilder.isWeaponSwepLuaPath("lua/weapons/aact_weapact.lua"));
        assertFalse(ModelTreeBuilder.isWeaponSwepLuaPath("lua/weapons/tfa_custom_meleebase/shared.lua"));
        assertTrue(ModelTreeBuilder.isWeaponSwepLuaPath("lua/weapons/weapon_cat.lua"));
        assertTrue(ModelTreeBuilder.isWeaponSwepLuaPath("lua/weapons/weapon_chicken_bucket/shared.lua"));
        assertTrue(ModelTreeBuilder.isWeaponSwepLuaPath("lua/weapons/mg_base/shared.lua"));
    }
}
