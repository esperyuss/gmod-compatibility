package com.gmodmodels.client.gui;

import com.gmodmodels.client.gui.ModelTreeBuilder.CatalogFilter;
import com.gmodmodels.client.gui.ModelTreeBuilder.CatalogItem;
import com.gmodmodels.config.CustomFoldersStore.CustomFolder;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import com.gmodmodels.config.CustomFoldersStore.FolderEntry;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.builtin.BuiltinTestModelGenerator;
import com.gmodmodels.source.vfs.SourceVfs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ModelVariantFilterTest {
    @TempDir Path root;

    @Test
    void hidesOnlyEquivalentRolesAndKeepsSavedLinksAndSearchCounts() throws IOException {
        for (String name : List.of("hero_pm", "npc/hero_friend", "npc/hero_enemy", "hero_arms",
                "hero_rebel", "hero_combine", "hero_hostile", "hero_ally", "hero_npc", "hero_suit")) {
            copyModel(name);
        }
        // A recompile changes the checksum even when the vertex and index data are identical.
        changeByte("npc/hero_enemy.vvd", 8);
        changeByte("npc/hero_enemy.dx90.vtx", 16);
        // Same family and role naming, but different skin, vertex position, material or missing topology.
        changeByte("hero_rebel.mdl", offset("hero_rebel.mdl", 228));
        changeByte("hero_combine.vvd", 64 + 16);
        int texture = offset("hero_hostile.mdl", 208);
        changeByte("hero_hostile.mdl", texture + offset("hero_hostile.mdl", texture));
        int body = offset("hero_ally.mdl", 236);
        int model = body + offset("hero_ally.mdl", body + 12);
        changeByte("hero_ally.mdl", model + offset("hero_ally.mdl", model + 76));
        Files.delete(root.resolve("models/hero_npc.dx90.vtx"));

        var vfs = new SourceVfs(root);
        var items = catalog(vfs);
        assertEquals(Set.of("custom/npc/hero_friend", "custom/npc/hero_enemy", "custom/hero_arms"), hidden(items));
        String id = "custom/npc/hero_enemy";
        assertNotNull(vfs.findModel(id));
        var folder = new CustomFolder("Favorites", List.of(new FolderEntry(EntryKind.MODEL, id)));
        var rows = ModelTreeBuilder.buildCatalogRows(items, List.of(folder), CatalogFilter.MODELS,
                "hero", Set.of(), Set.of(), Set.of(), null, null);
        assertTrue(rows.stream().anyMatch(row -> row instanceof ModelTreeBuilder.CustomEntryRow c
                && c.id().equals(id) && c.modelDescriptor() != null));
        assertTrue(rows.stream().anyMatch(row -> row instanceof ModelTreeBuilder.FolderRow f && f.modelCount() == 7));
        assertEquals(7, rows.stream().filter(ModelTreeBuilder.ModelRow.class::isInstance).count());
        assertTrue(ModelTreeBuilder.buildCatalogRows(items, List.of(), CatalogFilter.ALL, "hero_enemy",
                Set.of(), Set.of(), Set.of(), null, null).isEmpty());

        changeByte("npc/hero_enemy.vvd", 64 + 40);
        vfs.rescan();
        assertFalse(hidden(catalog(vfs)).contains(id), "Reload must notice a change in UVs");
    }

    @Test
    void usesHandRegistrationsWithoutHidingPlayableVariantsOrUnrelatedProps() throws IOException {
        for (String name : List.of("fox", "foxarms", "fox_head", "fox_hands", "custompiece", "armschair",
                "fox_hat2", "fox_blue", "fox_legs", "fox_with_robot_arms", "red_farms", "lone_npc", "weapons/fox_arms")) {
            copyModel(name);
        }
        Files.createDirectories(root.resolve("lua/autorun"));
        Files.writeString(root.resolve("lua/autorun/fox.lua"), """
                player_manager.AddValidModel("Fox", "models/fox.mdl")
                player_manager.AddValidModel("Fox in gloves", "models/fox_hands.mdl")
                player_manager.AddValidHands( 'Fox', 'Models/CustomPiece.mdl', 0, '0')
                -- player_manager.AddValidHands("Fox", "models/fox_blue.mdl")
                """);
        var items = catalog(new SourceVfs(root));
        assertEquals(Set.of("custom/foxarms", "custom/fox_head", "custom/fox_legs", "custom/custompiece"), hidden(items));
    }

    @Test
    void realAddonsKeepPlayableModelsAndClothingChoices() throws IOException {
        String directory = System.getenv("GMODMODELS_TEST_VARIANTS");
        assumeTrue(directory != null && !directory.isBlank());
        var vfs = new SourceVfs(root);
        for (String name : List.of("Syobon Playermodel & Npc (Syobon action)", "ROBLOX 2007 Player Model",
                "N64 Mario Pack (PM_NPC_Ragdoll)", "Funny Rat Playermodel", "[Breaking Bad] Gustavo Fring")) {
            Path file = Path.of(directory, name + ".gma");
            assumeTrue(Files.isRegularFile(file), name);
            vfs.mountGma(file);
        }
        var items = catalog(vfs);
        var visible = items.stream().filter(i -> !i.hiddenInBrowser() && !i.modelDescriptor().builtin())
                .map(i -> vfs.findMdlVirtualPath(i.id())).toList();
        assertEquals(1, visible.stream().filter(p -> p.contains("/syobon/")).count(), visible.toString());
        assertTrue(visible.stream().anyMatch(p -> p.endsWith("/syobon_pm.mdl")));
        assertEquals(9, visible.stream().filter(p -> p.contains("hatset")).count());
        assertEquals(3, visible.stream().filter(p -> p.contains("/gustavo_fring/")).count());
        assertEquals(6, visible.stream().filter(p -> p.contains("/n64/") && !p.contains("/ragdoll/")).count(),
                visible.toString());
        assertFalse(visible.stream().anyMatch(p -> p.endsWith("/funnyrat_npc.mdl") || p.contains("carms")));
    }

    private List<CatalogItem> catalog(SourceVfs vfs) {
        return ModelTreeBuilder.buildCatalogItems(new SourceModelManager(vfs), vfs.listModels(), List.of());
    }

    private Set<String> hidden(List<CatalogItem> items) {
        return items.stream().filter(CatalogItem::hiddenInBrowser).map(CatalogItem::id).collect(Collectors.toSet());
    }

    private void copyModel(String stem) throws IOException {
        for (String ext : List.of(".mdl", ".vvd", ".dx90.vtx")) {
            Path file = root.resolve("models/" + stem + ext);
            Files.createDirectories(file.getParent());
            Files.write(file, BuiltinTestModelGenerator.generateBundle().get("models/builtin/gmod_test_dummy" + ext));
        }
    }

    private int offset(String name, int at) throws IOException {
        return ByteBuffer.wrap(Files.readAllBytes(root.resolve("models/" + name))).order(ByteOrder.LITTLE_ENDIAN).getInt(at);
    }

    private void changeByte(String name, int index) throws IOException {
        Path file = root.resolve("models/" + name);
        byte[] bytes = Files.readAllBytes(file);
        bytes[index] ^= 1;
        Files.write(file, bytes);
    }
}
