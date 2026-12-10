package com.gmodmodels.config;

import com.gmodmodels.config.CustomFoldersStore.CustomFolder;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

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
}
