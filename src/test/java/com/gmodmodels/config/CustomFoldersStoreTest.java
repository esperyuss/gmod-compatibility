package com.gmodmodels.config;

import com.gmodmodels.config.CustomFoldersStore.CustomFolder;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CustomFoldersStoreTest {

    @Test
    void createRenameDeleteAndMixModelsWeaponsEmotesPersistCleanly(@TempDir Path tempDir) {
        Path file = tempDir.resolve("gmodmodels-folders.json");
        CustomFoldersStore store = new CustomFoldersStore(file);

        assertTrue(store.listFolders().isEmpty());
        assertFalse(store.createFolder("   "));
        assertTrue(store.createFolder("Favoritos"));
        assertFalse(store.createFolder("favoritos"));
        assertTrue(store.createFolder("Combo PvP"));

        assertTrue(store.addItem("Favoritos", EntryKind.MODEL, "builtin:gmod_test_dummy"));
        assertTrue(store.addItem("Favoritos", EntryKind.WEAPON, "addon/weapons/dh2_sword"));
        assertTrue(store.addItem("Favoritos", EntryKind.EMOTE, "hdl_hipsdontlie"));
        assertFalse(store.addItem("Favoritos", EntryKind.EMOTE, "HDL_HipsDontLie"));

        assertTrue(store.containsItem("Favoritos", EntryKind.WEAPON, "addon/weapons/dh2_sword"));
        assertEquals(1, store.countFoldersContaining(EntryKind.EMOTE, "hdl_hipsdontlie"));

        assertTrue(store.toggleItem("Combo PvP", EntryKind.EMOTE, "hdl_hipsdontlie"));
        assertEquals(2, store.countFoldersContaining(EntryKind.EMOTE, "hdl_hipsdontlie"));
        assertFalse(store.toggleItem("Combo PvP", EntryKind.EMOTE, "hdl_hipsdontlie"));
        assertEquals(1, store.countFoldersContaining(EntryKind.EMOTE, "hdl_hipsdontlie"));

        assertTrue(store.renameFolder("Favoritos", "Mis Favoritos"));
        assertFalse(store.hasFolder("Favoritos"));
        assertTrue(store.hasFolder("mis favoritos"));

        CustomFoldersStore reloaded = new CustomFoldersStore(file);
        List<CustomFolder> folders = reloaded.listFolders();
        assertEquals(2, folders.size());
        assertEquals("Mis Favoritos", folders.get(0).name());
        assertEquals("Combo PvP", folders.get(1).name());
        assertEquals(3, folders.get(0).entries().size());
        assertTrue(reloaded.containsItem("Mis Favoritos", EntryKind.MODEL, "builtin:gmod_test_dummy"));
        assertTrue(reloaded.containsItem("Mis Favoritos", EntryKind.WEAPON, "addon/weapons/dh2_sword"));
        assertTrue(reloaded.containsItem("Mis Favoritos", EntryKind.EMOTE, "hdl_hipsdontlie"));

        assertTrue(reloaded.removeItem("Mis Favoritos", EntryKind.WEAPON, "addon/weapons/dh2_sword"));
        assertFalse(reloaded.containsItem("Mis Favoritos", EntryKind.WEAPON, "addon/weapons/dh2_sword"));
        assertTrue(reloaded.deleteFolder("Combo PvP"));
        assertEquals(1, reloaded.listFolders().size());
    }

    @Test
    void browserScrollFilterAndExpandedStatePersistAcrossReloadAndHandleLegacyJson(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("gmodmodels-folders.json");
        CustomFoldersStore store = new CustomFoldersStore(file);

        // Verify defaults before any saved state
        assertEquals("ALL", store.getLastCatalogFilter());
        assertEquals(0, store.getModelScrollOffset("ALL"));
        assertEquals(0, store.getModelScrollOffset("MODELS"));
        assertFalse(store.hasSavedExpandedGroups());
        assertTrue(store.getExpandedGroups().isEmpty());
        assertTrue(store.getCollapsedCustomFolders().isEmpty());

        assertTrue(store.createFolder("Favoritos"));
        assertTrue(store.createFolder("Bailes"));

        store.setLastCatalogFilter("models");
        store.setModelScrollOffset("ALL", 240);
        store.setModelScrollOffset("MODELS", 412);
        store.setModelScrollOffset("WEAPONS", -25); // clamped to 0
        store.setExpandedGroups(List.of("Half-Life 2", "weapon:Half-Life 2", "  "));
        store.setCollapsedCustomFolders(List.of("Bailes"));
        store.saveIfDirty();

        CustomFoldersStore reloaded = new CustomFoldersStore(file);
        assertEquals("MODELS", reloaded.getLastCatalogFilter());
        assertEquals(240, reloaded.getModelScrollOffset("ALL"));
        assertEquals(412, reloaded.getModelScrollOffset("MODELS"));
        assertEquals(0, reloaded.getModelScrollOffset("WEAPONS"));
        assertTrue(reloaded.hasSavedExpandedGroups());
        assertEquals(Set.of("Half-Life 2", "weapon:Half-Life 2"), reloaded.getExpandedGroups());
        assertEquals(Set.of("bailes"), reloaded.getCollapsedCustomFolders());

        // Rename & delete keep collapsedCustomFolders synchronized
        assertTrue(reloaded.renameFolder("Bailes", "Danzas"));
        assertEquals(Set.of("danzas"), reloaded.getCollapsedCustomFolders());
        assertTrue(reloaded.deleteFolder("Danzas"));
        assertTrue(reloaded.getCollapsedCustomFolders().isEmpty());

        // Explicitly saving empty expanded groups preserves hasSavedExpandedGroups = true across reload
        reloaded.setExpandedGroups(List.of());
        reloaded.saveIfDirty();
        CustomFoldersStore reloadedEmpty = new CustomFoldersStore(file);
        assertTrue(reloadedEmpty.hasSavedExpandedGroups());
        assertTrue(reloadedEmpty.getExpandedGroups().isEmpty());

        // Legacy JSON without browserState still loads folders cleanly with default browser state
        Path legacyFile = tempDir.resolve("legacy-folders.json");
        Files.writeString(legacyFile, """
                {
                  "version": 1,
                  "folders": [
                    {
                      "name": "Legacy",
                      "items": [
                        { "kind": "model", "id": "builtin:alyx" }
                      ]
                    }
                  ]
                }
                """);
        CustomFoldersStore legacyStore = new CustomFoldersStore(legacyFile);
        assertEquals(1, legacyStore.listFolders().size());
        assertTrue(legacyStore.containsItem("Legacy", EntryKind.MODEL, "builtin:alyx"));
        assertEquals("ALL", legacyStore.getLastCatalogFilter());
        assertEquals(0, legacyStore.getModelScrollOffset("ALL"));
        assertFalse(legacyStore.hasSavedExpandedGroups());
    }
}
