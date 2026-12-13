package com.gmodmodels.common.emote;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.gma.WorkshopGmaImporter;
import com.gmodmodels.source.mdl.MdlParser;
import com.gmodmodels.source.vfs.SourceVfs;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit and real-archive integration tests for native wOS DynaBase emulation ({@link WosDynaBaseParser}),
 * MDL {@code $includemodel} resolution, {@link WorkshopGmaImporter} same-directory in-place handling,
 * and {@link SourceModelManager#reloadIfDirectoryChanged()}.
 */
class WosDynaBaseIntegrationTest {

    private static Path resolveOptionalAsset(String sysProp, String envVar) {
        for (String raw : new String[]{System.getProperty(sysProp), System.getenv(envVar)}) {
            if (raw != null && !raw.isBlank()) {
                Path p = Path.of(raw.trim());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    @Test
    void parsesPreLoadAnimationsIncludeModelAndPreservesMaleOverZombieHint() {
        String lua = """
                -- Real-world wOS DynaBase PreLoadAnimations pattern (matching Emotes extra.gma)
                -- IncludeModel("models/commented_out/should_ignore.mdl")
                /* IncludeModel("models/block_commented/should_ignore.mdl") */
                hook.Add( "PreLoadAnimations", "hdl_fortnitehelixemotes", function( gender )
                    if gender == WOS_DYNABASE.MALE then
                        IncludeModel( "models/player/hdl_fortnitehelixemotes/hdl_anim_m.mdl" )
                    elseif gender == WOS_DYNABASE.FEMALE then
                        IncludeModel( "models/player/hdl_fortnitehelixemotes/hdl_anim_f.mdl" )
                    elseif gender == WOS_DYNABASE.ZOMBIE then
                        IncludeModel( "models/player/hdl_fortnitehelixemotes/hdl_anim_m.mdl" )
                    elseif gender == WOS_DYNABASE.SHARED then
                        IncludeModel( "models/wos/shared_pack/emotes_shared.mdl" )
                    end
                    -- Stock/stub models must always be ignored even if referenced
                    IncludeModel( "models/m_anm.mdl" )
                    IncludeModel( "models/m_wos.mdl" )
                    IncludeModel( "models/player/wiltos/anim_dynamic_pointer.mdl" )
                    IncludeModel( "data/wos/dynabase/anim_dynamic_male.dat" )
                end )
                """;

        WosDynaBaseParser.DynaBaseRegistry reg =
                WosDynaBaseParser.parseLua(lua, "lua/autorun/hdl_fortnitehelixemotes.lua");

        assertEquals(Set.of(
                "models/player/hdl_fortnitehelixemotes/hdl_anim_m.mdl",
                "models/player/hdl_fortnitehelixemotes/hdl_anim_f.mdl",
                "models/wos/shared_pack/emotes_shared.mdl"
        ), reg.registeredMdlPaths());

        // hdl_anim_m.mdl is in both MALE and ZOMBIE branches; MALE priority must win
        assertEquals(WosDynaBaseParser.GenderHint.MALE,
                reg.genderByMdlPath().get("models/player/hdl_fortnitehelixemotes/hdl_anim_m.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.FEMALE,
                reg.genderByMdlPath().get("models/player/hdl_fortnitehelixemotes/hdl_anim_f.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.SHARED,
                reg.genderByMdlPath().get("models/wos/shared_pack/emotes_shared.mdl"));
    }

    @Test
    void parsesRegisterSourceAndFiltersCoreAndReanimationPacks() {
        String lua = """
                wOS.DynaBase:RegisterSource({
                    Name = "Custom Dance Extension",
                    Type = WOS_DYNABASE.EXTENSION,
                    Male = "models/wos/custom_dances/dance_m.mdl",
                    Female = "models/wos/custom_dances/dance_f.mdl",
                    Shared = "models/wos/custom_dances/dance_shared.mdl",
                    Zombie = "models/wos/custom_dances/dance_z.mdl"
                })

                local localPack = {
                    Name = "Local Variable Pack",
                    Type = 1,
                    Shared = "models/fortnite/extra_pack/pack.mdl"
                }
                wOS.DynaBase:RegisterSource( localPack )

                -- Core = true must be ignored
                wOS.DynaBase:RegisterSource({
                    Name = "Garry's Mod Base",
                    Core = true,
                    Type = WOS_DYNABASE.EXTENSION,
                    Male = "models/wos/core_should_ignore.mdl"
                })

                -- Type = REANIMATION (or 2) must be ignored
                wOS.DynaBase:RegisterSource({
                    Name = "Tactical Walk Reanimation",
                    Type = WOS_DYNABASE.REANIMATION,
                    Male = "models/wos/reanim_walk_m.mdl",
                    Female = "models/wos/reanim_walk_f.mdl"
                })

                wOS.DynaBase:RegisterSource({
                    Name = "Numeric Reanimation",
                    Type = 2,
                    Shared = "models/wos/reanim_num.mdl"
                })
                """;

        WosDynaBaseParser.DynaBaseRegistry reg =
                WosDynaBaseParser.parseLua(lua, "lua/wos/dynabase/registers/wos_custom_dances.lua");

        assertEquals(Set.of(
                "models/wos/custom_dances/dance_m.mdl",
                "models/wos/custom_dances/dance_f.mdl",
                "models/wos/custom_dances/dance_shared.mdl",
                "models/wos/custom_dances/dance_z.mdl",
                "models/fortnite/extra_pack/pack.mdl"
        ), reg.registeredMdlPaths());

        assertEquals("Custom Dance Extension",
                reg.sourceNameByMdlPath().get("models/wos/custom_dances/dance_m.mdl"));
        assertEquals("Local Variable Pack",
                reg.sourceNameByMdlPath().get("models/fortnite/extra_pack/pack.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.MALE,
                reg.genderByMdlPath().get("models/wos/custom_dances/dance_m.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.FEMALE,
                reg.genderByMdlPath().get("models/wos/custom_dances/dance_f.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.SHARED,
                reg.genderByMdlPath().get("models/wos/custom_dances/dance_shared.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.ZOMBIE,
                reg.genderByMdlPath().get("models/wos/custom_dances/dance_z.mdl"));

        // Stub/stock helper assertions
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/m_anm.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/f_anm.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/z_anm.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/m_wos.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/f_wos.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/z_wos.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/player/wiltos/anim_dynamic_maleptr.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/player/wiltos/anim_dynamic_femaler.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/player/wiltos/anim_dynamic_zombier.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/player/wiltos/anim_dynamic_pointer.mdl"));
        assertTrue(WosDynaBaseParser.isDynaBaseStubOrStockMdl("data/wos/dynabase/anim_dynamic_male.dat"));
        assertFalse(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/player/wiltos/amod_wos_pack.mdl"));
        assertFalse(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/player/wiltos/wos_uap_fortnite_1.mdl"));
        assertFalse(WosDynaBaseParser.isDynaBaseStubOrStockMdl("models/wos/custom_dances/dance_m.mdl"));
    }

    @Test
    void parsesIncludeModelsRecursivelyWithCycleGuardAndPureDynaBaseCategoryFallback(@TempDir Path tempDir) throws Exception {
        // Pure DynaBase pack outside models/player/ with NO .ani and NO ActMod Lua,
        // using a wrapper MDL -> $includemodel -> child MDL (plus a cycle back to wrapper + stub reference)
        Path addonDir = tempDir.resolve("pure_dynabase_pack");
        Files.createDirectories(addonDir.resolve("lua/wos/dynabase/registers"));
        Files.createDirectories(addonDir.resolve("models/wos/pure_pack"));

        Files.writeString(addonDir.resolve("lua/wos/dynabase/registers/pure_pack.lua"), """
                wOS.DynaBase:RegisterSource({
                    Name = "Galactic Moves",
                    Type = WOS_DYNABASE.EXTENSION,
                    Male = "models/wos/pure_pack/wrapper_m.mdl",
                    Female = "models/wos/pure_pack/child_f.mdl"
                })
                """);

        // Wrapper has 0 sequences, includes child_m.mdl + ignored DynaBase stub
        byte[] wrapperBytes = buildSyntheticAnimMdl(
                "wos/pure_pack/wrapper_m.mdl",
                List.of(),
                List.of("wos\\pure_pack\\child_m.mdl", "data/wos/dynabase/anim_dynamic_male.dat", "models/m_wos.mdl")
        );
        // Child M has cycle back to wrapper_m.mdl, dummy wiltos seqs (must be ignored), and real dance seq
        byte[] childMBytes = buildSyntheticAnimMdl(
                "wos/pure_pack/child_m.mdl",
                List.of("_dynamic_wiltos_enabled_", "_base_wiltos_enabled_", "galactic_shuffle"),
                List.of("models/wos/pure_pack/wrapper_m.mdl")
        );
        // Child F has the same sequence (MALE wrapper->child should win over FEMALE!)
        byte[] childFBytes = buildSyntheticAnimMdl(
                "wos/pure_pack/child_f.mdl",
                List.of("galactic_shuffle"),
                List.of()
        );

        Files.write(addonDir.resolve("models/wos/pure_pack/wrapper_m.mdl"), wrapperBytes);
        Files.write(addonDir.resolve("models/wos/pure_pack/child_m.mdl"), childMBytes);
        Files.write(addonDir.resolve("models/wos/pure_pack/child_f.mdl"), childFBytes);

        // Verify MdlParser.parseAnimationIndex parses $includemodel directly
        MdlParser.AnimationMdlIndex wrapperIdx = MdlParser.parseAnimationIndex(wrapperBytes);
        assertEquals(List.of(
                "models/wos/pure_pack/child_m.mdl",
                "data/wos/dynabase/anim_dynamic_male.dat",
                "models/m_wos.mdl"
        ), wrapperIdx.includeModels());

        SourceVfs vfs = new SourceVfs(tempDir, false);
        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfs);

        EmoteDefinition shuffle = catalog.findById("galactic_shuffle");
        assertNotNull(shuffle, "Expected pure-DynaBase $includemodel sequence outside models/player/ to be discovered");
        assertEquals("Galactic Moves", shuffle.category(), "Pure-DynaBase pack should use RegisterSource Name as category");
        assertEquals("models/wos/pure_pack/child_m.mdl", shuffle.mdlPath(), "MALE hint should be preferred over FEMALE");
        assertNull(catalog.findById("_dynamic_wiltos_enabled_"), "Dummy wiltos sequence must be filtered out");
        assertNull(catalog.findById("_base_wiltos_enabled_"), "Base wiltos sequence must be filtered out");
    }

    @Test
    void workshopImporterHandlesInPlaceGmaAndManagerReloadsOnDirectoryChange(@TempDir Path tempDir) throws Exception {
        Path modelsDir = tempDir.resolve("gmod_models");
        SourceVfs vfs = new SourceVfs(modelsDir, false);
        SourceModelManager manager = new SourceModelManager(vfs);

        // No changes yet -> reloadIfDirectoryChanged must return false
        assertFalse(manager.reloadIfDirectoryChanged(), "Expected false when directory has not changed");

        // Drop a .gma file directly inside gmod_models/
        Path inPlaceGma = modelsDir.resolve("Emotes extra.gma");
        Files.writeString(inPlaceGma, "GMAD_PLACEHOLDER_V1");

        // WorkshopGmaImporter must list and accept it cleanly without error or duplicate copy
        List<WorkshopGmaImporter.DiscoveredWorkshopGma> scannedFile =
                WorkshopGmaImporter.scanWorkshop(inPlaceGma, modelsDir);
        assertEquals(1, scannedFile.size());
        assertTrue(scannedFile.get(0).alreadyUpToDate());
        assertEquals("Emotes extra.gma", scannedFile.get(0).targetFileName());

        WorkshopGmaImporter.ImportResult importRes = WorkshopGmaImporter.importFromWorkshop(inPlaceGma, modelsDir);
        assertNull(importRes.errorMessage());
        assertEquals(0, importRes.copiedCount());
        assertEquals(1, importRes.skippedCount());
        assertEquals(0, importRes.failedCount());

        // Directory changed -> reloadIfDirectoryChanged must detect it and return true ONCE
        assertTrue(manager.reloadIfDirectoryChanged(), "Expected true after adding new .gma to gmod_models/");
        assertFalse(manager.reloadIfDirectoryChanged(), "Expected false immediately after reload updated fingerprint");

        // Modifying size triggers reload again
        Files.writeString(inPlaceGma, "GMAD_PLACEHOLDER_V2_LONGER_PAYLOAD");
        assertTrue(manager.reloadIfDirectoryChanged(), "Expected true after .gma size changed");
        assertFalse(manager.reloadIfDirectoryChanged(), "Expected false after second reload");

        // Deleting triggers reload again
        Files.delete(inPlaceGma);
        assertTrue(manager.reloadIfDirectoryChanged(), "Expected true after deleting .gma");
        assertFalse(manager.reloadIfDirectoryChanged(), "Expected false when steady again");
    }

    @Test
    void realEmotesExtraStandaloneAndCoexistenceWithDynaBase2916561591(@TempDir Path tempDir) throws Exception {
        Path emotesExtra = resolveOptionalAsset("gmodmodels.test.emotesExtraGma", "GMODMODELS_TEST_EMOTES_EXTRA_GMA");
        Assumptions.assumeTrue(emotesExtra != null, "Emotes extra.gma not present locally");

        // 1. Mount Emotes extra.gma ALONE (without Motor emotes.gma or 2916561591)
        SourceVfs vfsAlone = new SourceVfs(tempDir.resolve("alone"), false);
        vfsAlone.mountGma(emotesExtra);

        WosDynaBaseParser.DynaBaseRegistry dynaAlone = WosDynaBaseParser.discover(vfsAlone);
        assertTrue(dynaAlone.registeredMdlPaths().contains("models/player/hdl_fortnitehelixemotes/hdl_anim_m.mdl"));
        assertTrue(dynaAlone.registeredMdlPaths().contains("models/player/hdl_fortnitehelixemotes/hdl_anim_f.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.MALE,
                dynaAlone.genderByMdlPath().get("models/player/hdl_fortnitehelixemotes/hdl_anim_m.mdl"));
        assertEquals(WosDynaBaseParser.GenderHint.FEMALE,
                dynaAlone.genderByMdlPath().get("models/player/hdl_fortnitehelixemotes/hdl_anim_f.mdl"));

        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfsAlone);

        List<String> expectedExtraIds = List.of(
                "hdl_hipsdontlie",
                "hdl_bigguy",
                "hdl_hautcouture",
                "hdl_shakeit",
                "hdl_shebuggin",
                "hdl_shediditagain",
                "hdl_redcarpet",
                "hdl_texasprimadonna",
                "hdl_enticingpie",
                "hdl_youthinkyouretheking"
        );
        for (String id : expectedExtraIds) {
            EmoteDefinition def = catalog.findById(id);
            assertNotNull(def, "Missing h4lix emote when mounting Emotes extra.gma alone: " + id);
            assertEquals("models/player/hdl_fortnitehelixemotes/hdl_anim_m.mdl", def.mdlPath());
            assertTrue(def.hasAudio());
            assertNotNull(catalog.readAssetBytes(def.soundStartPath()));
            assertTrue(def.hasIcon());
            assertNotNull(catalog.readAssetBytes(def.iconPath()));
        }

        Set<String> aloneEmoteIds = catalog.listAll().stream()
                .map(EmoteDefinition::id)
                .collect(Collectors.toSet());
        assertEquals(14, aloneEmoteIds.size(), "Expected 4 built-in + 10 h4lix emotes when mounted alone");

        // 2. Mount real workshop-2916561591.zip (gmpublisher.gma) alongside Emotes extra.gma
        Path dynaBaseZip = resolveOptionalAsset("gmodmodels.test.dynaBaseZip", "GMODMODELS_TEST_DYNABASE_ZIP");
        Assumptions.assumeTrue(dynaBaseZip != null && Files.isRegularFile(dynaBaseZip),
                "workshop-2916561591.zip not present locally");
        Path extractedDynaBaseGma = tempDir.resolve("dynabase_2916561591.gma");
        try (ZipFile zip = new ZipFile(dynaBaseZip.toFile())) {
            ZipEntry entry = zip.getEntry("gmpublisher.gma");
            assertNotNull(entry, "Expected gmpublisher.gma inside workshop-2916561591.zip");
            try (InputStream in = zip.getInputStream(entry)) {
                Files.copy(in, extractedDynaBaseGma);
            }
        }

        SourceVfs vfsWithDynaBase = new SourceVfs(tempDir.resolve("with_dynabase"), false);
        vfsWithDynaBase.mountGma(emotesExtra);
        vfsWithDynaBase.mountGma(extractedDynaBaseGma);

        // Verify real models/m_anm.mdl $includemodel parsing works on actual binary MDL
        byte[] mAnmBytes = vfsWithDynaBase.readBytesByVirtualPath("models/m_anm.mdl");
        assertNotNull(mAnmBytes, "Expected models/m_anm.mdl inside 2916561591 GMA");
        MdlParser.AnimationMdlIndex mAnmIdx = MdlParser.parseAnimationIndex(mAnmBytes);
        assertFalse(mAnmIdx.includeModels().isEmpty(), "Expected $includemodel pointers on models/m_anm.mdl");

        // Verify 0 DynaBase stub/stock models leak into Playermodel/Prop picker (listModels)
        boolean anyDynaBaseLeakedInModels = vfsWithDynaBase.listModels().stream().anyMatch(d -> {
            String id = d.modelId().toLowerCase(Locale.ROOT);
            return id.endsWith("/m_anm") || id.endsWith("/f_anm") || id.endsWith("/z_anm")
                    || id.endsWith("/m_wos") || id.endsWith("/f_wos") || id.endsWith("/z_wos")
                    || id.contains("player/wiltos/");
        });
        assertFalse(anyDynaBaseLeakedInModels,
                "2916561591 stub/stock MDLs must NOT clutter SourceVfs.listModels()");

        // Verify 0 dummy wiltos or stock walk/idle sequences leak into EmoteCatalog
        catalog.reload(vfsWithDynaBase);
        Set<String> withDynaBaseEmoteIds = catalog.listAll().stream()
                .map(EmoteDefinition::id)
                .collect(Collectors.toSet());
        assertEquals(aloneEmoteIds, withDynaBaseEmoteIds,
                "Mounting 2916561591 alongside Emotes extra.gma must add 0 dummy or stock walk sequences");
        assertNull(catalog.findById("_dynamic_wiltos_enabled_"));
        assertNull(catalog.findById("_base_wiltos_enabled_"));
        assertFalse(catalog.listAll().stream().anyMatch(e -> WosDynaBaseParser.isDynaBaseStubOrStockMdl(e.mdlPath())));
    }

    @Test
    void discoversRealWiltosAnimationPacksAndMergesMultipartCategories(@TempDir Path tempDir) throws Exception {
        Path addonDir = tempDir.resolve("wiltos_uap_synthetic");
        Files.createDirectories(addonDir.resolve("lua/wos/dynabase/registers"));
        Files.createDirectories(addonDir.resolve("lua/actmod/am_animc"));
        Files.createDirectories(addonDir.resolve("models/player/wiltos"));

        Files.writeString(addonDir.resolve("lua/wos/dynabase/registers/test_uap.lua"), """
                wOS.DynaBase:RegisterSource({
                    Name = "Ultimate Animation Pack - Fortnite (Part 1)",
                    Type = WOS_DYNABASE.EXTENSION,
                    Shared = "models/player/wiltos/wos_uap_fortnite_1.mdl"
                })
                wOS.DynaBase:RegisterSource({
                    Name = "Ultimate Animation Pack - Fortnite (Part 2)",
                    Type = WOS_DYNABASE.EXTENSION,
                    Shared = "models/player/wiltos/wos_uap_fortnite_2.mdl"
                })
                """);

        Files.writeString(addonDir.resolve("lua/actmod/am_animc/amod_tf2.lua"), """
                return {
                    ["tf2_all_aerobic"] = {
                        Config = {
                            Anim = "amod_all_aerobic",
                            Name = "TF2 - All Aerobic"
                        },
                        Custom = { Anim = { Time1 = 7.5, Cycle = 0 } }
                    }
                }
                """);

        Files.write(addonDir.resolve("models/player/wiltos/wos_uap_fortnite_1.mdl"),
                buildSyntheticAnimMdl("player/wiltos/wos_uap_fortnite_1.mdl",
                        List.of("wOS_UAP_Fortnite_advanced_math"), List.of()));
        Files.write(addonDir.resolve("models/player/wiltos/wos_uap_fortnite_2.mdl"),
                buildSyntheticAnimMdl("player/wiltos/wos_uap_fortnite_2.mdl",
                        List.of("wOS_UAP_Fortnite_groove_jam"), List.of()));
        Files.write(addonDir.resolve("models/player/wiltos/amod_wos_pack.mdl"),
                buildSyntheticAnimMdl("player/wiltos/amod_wos_pack.mdl",
                        List.of("amod_all_aerobic"), List.of()));
        Files.write(addonDir.resolve("models/player/wiltos/anim_dynamic_maleptr.mdl"),
                buildSyntheticAnimMdl("player/wiltos/anim_dynamic_maleptr.mdl",
                        List.of("should_never_load"), List.of()));

        SourceVfs vfs = new SourceVfs(tempDir, false);
        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfs);

        EmoteDefinition math = catalog.findById("wos_uap_fortnite_advanced_math");
        EmoteDefinition groove = catalog.findById("wos_uap_fortnite_groove_jam");
        EmoteDefinition aerobic = catalog.findById("tf2_all_aerobic");
        assertNotNull(math, "Real UAP pack under models/player/wiltos/ must be discovered");
        assertNotNull(groove, "Real UAP Part 2 under models/player/wiltos/ must be discovered");
        assertNotNull(aerobic, "ActMod amod_wos_pack under models/player/wiltos/ must be discovered");

        assertEquals("Ultimate Animation Pack - Fortnite", math.category());
        assertEquals("Ultimate Animation Pack - Fortnite", groove.category());
        assertEquals("Advanced Math", math.displayName());
        assertEquals("Groove Jam", groove.displayName());
        assertEquals("TF2", aerobic.category());
        assertNull(catalog.findById("should_never_load"),
                "DynaBase anim_dynamic_maleptr.mdl stub must still be ignored");
        assertFalse(vfs.listModels().stream().anyMatch(d -> d.modelId().toLowerCase(Locale.ROOT).contains("wiltos")),
                "Animation-only wiltos packs must not appear in the model/prop picker");
    }

    @Test
    void loadsRealUltimateAnimationPackActModAndWosWithoutLeakingStubs(@TempDir Path tempDir) throws Exception {
        Path actModUap = resolveOptionalAsset("gmodmodels.test.actModUapGma", "GMODMODELS_TEST_ACTMOD_UAP_GMA");
        Path wosUap = resolveOptionalAsset("gmodmodels.test.wosUapGma", "GMODMODELS_TEST_WOS_UAP_GMA");
        Assumptions.assumeTrue(actModUap != null && wosUap != null,
                "Ultimate Animation Pack GMAs not present locally");

        SourceVfs vfs = new SourceVfs(tempDir.resolve("uap_real"), false);
        vfs.mountGma(actModUap);
        vfs.mountGma(wosUap);

        Path dynaBaseZip = resolveOptionalAsset("gmodmodels.test.dynaBaseZip", "GMODMODELS_TEST_DYNABASE_ZIP");
        if (dynaBaseZip != null && Files.isRegularFile(dynaBaseZip)) {
            Path extractedDynaBaseGma = tempDir.resolve("dynabase_2916561591.gma");
            try (ZipFile zip = new ZipFile(dynaBaseZip.toFile())) {
                ZipEntry entry = zip.getEntry("gmpublisher.gma");
                if (entry != null) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        Files.copy(in, extractedDynaBaseGma);
                    }
                    vfs.mountGma(extractedDynaBaseGma);
                }
            }
        }

        assertFalse(vfs.listModels().stream().anyMatch(d -> d.modelId().toLowerCase(Locale.ROOT).contains("wiltos")),
                "wiltos animation packs must NOT leak into Playermodel/Prop picker");

        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfs);

        long nonBuiltin = catalog.listAll().stream().filter(e -> !e.builtinProcedural()).count();
        assertTrue(nonBuiltin >= 597, "Expected >= 597 emotes (126 ActMod + 471 wOS UAP), got " + nonBuiltin);

        for (String id : List.of(
                "arona_dance",
                "kakalupa_shuffle_1",
                "tf2_all_aerobic",
                "wos_uap_fortnite_advanced_math",
                "wos_uap_mocap_breaking",
                "wos_uap_other_0_to_100",
                "wos_uap_tf2_demoman_conga"
        )) {
            assertNotNull(catalog.findById(id), "Missing expected UAP emote: " + id);
        }

        EmoteCatalog.DecodedEmoteClip aronaClip = catalog.loadClip("arona_dance", false);
        assertNotNull(aronaClip, "Expected arona_dance .ani sequence to decode");
        assertFalse(aronaClip.sequence().frames().isEmpty());

        EmoteCatalog.DecodedEmoteClip uapClip = catalog.loadClip("wos_uap_fortnite_advanced_math", false);
        assertNotNull(uapClip, "Expected wos_uap_fortnite_advanced_math inline sequence to decode");
        assertFalse(uapClip.sequence().frames().isEmpty());

        EmoteDefinition arona = catalog.findById("arona_dance");
        assertNotNull(arona);
        assertTrue(arona.hasIcon());
        assertNotNull(catalog.readAssetBytes(arona.iconPath()));
        assertTrue(arona.hasAudio());
        assertNotNull(catalog.readAssetBytes(arona.soundStartPath()));

        Set<String> cats = Set.copyOf(catalog.listCategories());
        for (String expectedCat : List.of(
                "Kakalupa Mocap",
                "Random",
                "TF2",
                "Ultimate Animation Pack - Fortnite",
                "Ultimate Animation Pack - MoCap",
                "Ultimate Animation Pack - Other",
                "Ultimate Animation Pack - TF2"
        )) {
            assertTrue(cats.contains(expectedCat), "Missing category '" + expectedCat + "' in " + cats);
        }
    }

    /**
     * Builds a minimal valid StudioMDL v48 binary header with a ValveBiped skeleton, named sequences
     * (with {@code numFrames = 30}), and {@code $includemodel} entries for unit testing.
     */
    private static byte[] buildSyntheticAnimMdl(
            String modelName,
            List<String> sequenceNames,
            List<String> includeModels
    ) {
        List<String> boneNames = List.of(
                "ValveBiped.Bip01_Pelvis",
                "ValveBiped.Bip01_Spine",
                "ValveBiped.Bip01_Spine1",
                "ValveBiped.Bip01_Spine2",
                "ValveBiped.Bip01_Head1",
                "ValveBiped.Bip01_L_UpperArm",
                "ValveBiped.Bip01_R_UpperArm",
                "ValveBiped.Bip01_L_Thigh",
                "ValveBiped.Bip01_R_Thigh"
        );

        int headerSize = 408;
        int boneOffset = headerSize;
        int boneBlockSize = boneNames.size() * 216;
        int animOffset = boneOffset + boneBlockSize;
        int animBlockSize = sequenceNames.size() * 100;
        int seqOffset = animOffset + animBlockSize;
        int seqBlockSize = sequenceNames.size() * 212;
        int blendOffset = seqOffset + seqBlockSize;
        int blendBlockSize = sequenceNames.size() * 4;
        int includeOffset = blendOffset + blendBlockSize;
        int includeBlockSize = includeModels.size() * 8;
        int stringTableStart = includeOffset + includeBlockSize;

        ByteArrayOutputStream strings = new ByteArrayOutputStream();
        int[] boneNameOffsets = new int[boneNames.size()];
        for (int i = 0; i < boneNames.size(); i++) {
            boneNameOffsets[i] = stringTableStart + strings.size();
            writeCString(strings, boneNames.get(i));
        }
        int[] seqNameOffsets = new int[sequenceNames.size()];
        for (int i = 0; i < sequenceNames.size(); i++) {
            seqNameOffsets[i] = stringTableStart + strings.size();
            writeCString(strings, sequenceNames.get(i));
        }
        int[] incNameOffsets = new int[includeModels.size()];
        for (int i = 0; i < includeModels.size(); i++) {
            incNameOffsets[i] = stringTableStart + strings.size();
            writeCString(strings, includeModels.get(i));
        }
        int emptyStrOffset = stringTableStart + strings.size();
        writeCString(strings, "");

        int totalSize = stringTableStart + strings.size();
        byte[] out = new byte[totalSize];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);

        buf.putInt(0, MdlParser.MDL_MAGIC);
        buf.putInt(4, 48);
        buf.putInt(8, 0x12345678);
        byte[] nameBytes = modelName.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, out, 12, Math.min(nameBytes.length, 63));

        buf.putInt(156, boneNames.size());
        buf.putInt(160, boneOffset);
        buf.putInt(180, sequenceNames.size());
        buf.putInt(184, sequenceNames.isEmpty() ? 0 : animOffset);
        buf.putInt(188, sequenceNames.size());
        buf.putInt(192, sequenceNames.isEmpty() ? 0 : seqOffset);
        buf.putInt(336, includeModels.size());
        buf.putInt(340, includeModels.isEmpty() ? 0 : includeOffset);

        for (int i = 0; i < boneNames.size(); i++) {
            int off = boneOffset + i * 216;
            buf.putInt(off, boneNameOffsets[i] - off);
            buf.putInt(off + 4, i == 0 ? -1 : 0);
            // Identity quat (0,0,0,1)
            buf.putFloat(off + 56, 1.0f);
            // Identity poseToBone 3x4
            buf.putFloat(off + 96, 1.0f);
            buf.putFloat(off + 116, 1.0f);
            buf.putFloat(off + 136, 1.0f);
        }

        for (int i = 0; i < sequenceNames.size(); i++) {
            int animOff = animOffset + i * 100;
            buf.putInt(animOff + 4, seqNameOffsets[i] - animOff);
            buf.putFloat(animOff + 8, 30.0f);
            buf.putInt(animOff + 12, 0);
            buf.putInt(animOff + 16, 30);

            int seqOff = seqOffset + i * 212;
            int myBlendOff = blendOffset + i * 4;
            buf.putInt(seqOff + 4, seqNameOffsets[i] - seqOff);
            buf.putInt(seqOff + 8, emptyStrOffset - seqOff);
            buf.putInt(seqOff + 12, 0);
            buf.putInt(seqOff + 60, myBlendOff - seqOff);
            buf.putInt(seqOff + 68, 1);
            buf.putInt(seqOff + 72, 1);
            buf.putShort(myBlendOff, (short) i);
        }

        for (int i = 0; i < includeModels.size(); i++) {
            int off = includeOffset + i * 8;
            buf.putInt(off, emptyStrOffset - off);
            buf.putInt(off + 4, incNameOffsets[i] - off);
        }

        byte[] strBytes = strings.toByteArray();
        System.arraycopy(strBytes, 0, out, stringTableStart, strBytes.length);
        return out;
    }

    private static void writeCString(ByteArrayOutputStream out, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.write(bytes, 0, bytes.length);
        out.write(0);
    }
}
