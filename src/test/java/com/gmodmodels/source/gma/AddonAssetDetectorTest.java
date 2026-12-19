package com.gmodmodels.source.gma;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AddonAssetDetectorTest {
    private static final Path PABLO_MOTOS_GMA = Path.of(
            "e:\\Juegos Steam\\steamapps\\workshop\\content\\4000\\3156152763\\gmpublisher.gma"
    );

    @Test
    void detectsNextbotEvenWhenDescTypeIsNpc() {
        String lua = """
                ENT.Base = "base_nextbot"
                local chaseMusic = Sound("npc_sanic/panic.mp3")
                local MAT = Material("npc_sanic/sanic")
                function ENT:Initialize()
                    self.loco:SetDesiredSpeed(game.SinglePlayer() and 650 or 500)
                end
                function ENT:DrawTranslucent()
                    render.DrawQuadEasy(self:GetPos(), Vector(1,0,0), 128, 128, color_white, 180)
                end
                list.Set("NPC", "npc_sanic", {
                    Name = "Sanic",
                    Class = "npc_sanic",
                    Category = "Nextbot"
                })
                """;
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "Sanic (Nextbot)",
                "npc",
                List.of(
                        "lua/entities/npc_sanic.lua",
                        "materials/npc_sanic/sanic.vmt",
                        "materials/npc_sanic/sanic.vtf",
                        "sound/npc_sanic/panic.mp3",
                        "materials/entities/npc_sanic.png"
                ),
                Map.of("lua/entities/npc_sanic.lua", lua)::get
        );

        assertEquals(AddonAssetDetector.AddonKind.NEXTBOT, result.primaryKind());
        assertTrue(result.isNextbot());
        assertFalse(result.detectedKinds().contains(AddonAssetDetector.AddonKind.MODEL));
        assertFalse(result.detectedKinds().contains(AddonAssetDetector.AddonKind.WEAPON));
        assertFalse(result.detectedKinds().contains(AddonAssetDetector.AddonKind.NPC));
        assertEquals(List.of("npc_sanic"), result.nextbotIds());
        assertTrue(result.confidence() >= 0.9f);
    }

    @Test
    void detectsWeaponAddon() {
        String lua = """
                SWEP.PrintName = "AK-47"
                SWEP.Base = "weapon_base"
                SWEP.Primary.Damage = 30
                """;
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "AK-47 SWEP",
                "weapon",
                List.of(
                        "lua/weapons/weapon_ak47.lua",
                        "models/weapons/c_rif_ak47.mdl",
                        "models/weapons/c_rif_ak47.vvd",
                        "models/weapons/c_rif_ak47.dx90.vtx"
                ),
                Map.of("lua/weapons/weapon_ak47.lua", lua)::get
        );

        assertEquals(AddonAssetDetector.AddonKind.WEAPON, result.primaryKind());
        assertFalse(result.isNextbot());
    }

    @Test
    void detectsPlayerModelAddon() {
        String lua = """
                player_manager.AddValidModel("Freeman", "models/player/freeman.mdl")
                """;
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "Freeman PM",
                "model",
                List.of(
                        "lua/autorun/freeman_pm.lua",
                        "models/player/freeman.mdl",
                        "models/player/freeman.vvd",
                        "models/player/freeman.dx90.vtx"
                ),
                Map.of("lua/autorun/freeman_pm.lua", lua)::get
        );

        assertEquals(AddonAssetDetector.AddonKind.PLAYER_MODEL, result.primaryKind());
        assertFalse(result.isNextbot());
    }

    @Test
    void detectsGenericModelAddon() {
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "Office Props",
                "model",
                List.of(
                        "models/props/chair.mdl",
                        "models/props/chair.vvd",
                        "models/props/chair.dx90.vtx",
                        "materials/models/props/chair.vmt"
                ),
                path -> null
        );

        assertEquals(AddonAssetDetector.AddonKind.MODEL, result.primaryKind());
        assertFalse(result.isNextbot());
    }

    @Test
    void detectsEmoteAddon() {
        String lua = """
                ActMod.RegisterPack("Cool Dances")
                """;
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "ActMod Dance Pack",
                "effects",
                List.of(
                        "lua/actmod/am_animc/cool_dances.lua",
                        "models/player/ani_am4/cool_dances.mdl",
                        "models/player/ani_am4/cool_dances.ani"
                ),
                Map.of("lua/actmod/am_animc/cool_dances.lua", lua)::get
        );

        assertEquals(AddonAssetDetector.AddonKind.EMOTE, result.primaryKind());
        assertFalse(result.isNextbot());
    }

    @Test
    void detectsRegularNpcWithoutNextbotBase() {
        String lua = """
                ENT.Type = "ai"
                ENT.Base = "base_ai"
                ENT.PrintName = "Friendly Guard"
                list.Set("NPC", "npc_guard", { Name = "Guard", Class = "npc_guard", Category = "Humans" })
                """;
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "Friendly Guard NPC",
                "npc",
                List.of("lua/entities/npc_guard.lua"),
                Map.of("lua/entities/npc_guard.lua", lua)::get
        );

        assertEquals(AddonAssetDetector.AddonKind.NPC, result.primaryKind());
        assertFalse(result.isNextbot());
    }

    @Test
    void detectsSoundPack() {
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "SFX Pack",
                "effects",
                List.of(
                        "sound/custom/boom1.wav",
                        "sound/custom/boom2.mp3",
                        "sound/custom/click.ogg"
                ),
                path -> null
        );

        assertEquals(AddonAssetDetector.AddonKind.SOUND_PACK, result.primaryKind());
    }

    @Test
    void detectsMaterialPack() {
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "HD Brick Textures",
                "effects",
                List.of(
                        "materials/custom/brick.vmt",
                        "materials/custom/brick.vtf",
                        "materials/custom/brick_n.vtf"
                ),
                path -> null
        );

        assertEquals(AddonAssetDetector.AddonKind.MATERIAL_PACK, result.primaryKind());
    }

    @Test
    void detectsMapAddon() {
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "gm_example",
                "map",
                List.of(
                        "maps/gm_example.bsp",
                        "maps/thumb/gm_example.png"
                ),
                path -> null
        );

        assertEquals(AddonAssetDetector.AddonKind.MAP, result.primaryKind());
    }

    @Test
    void detectsOtherForUnknownEntries() {
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectEntries(
                "Misc Stuff",
                "",
                List.of("data/notes.txt", "readme.md"),
                path -> null
        );

        assertEquals(AddonAssetDetector.AddonKind.OTHER, result.primaryKind());
        assertFalse(result.isNextbot());
    }

    @Test
    void detectsDirectoryNextbotViaDetectPath(@TempDir Path tempDir) throws Exception {
        Path entDir = tempDir.resolve("lua/entities");
        Files.createDirectories(entDir);
        Files.writeString(tempDir.resolve("addon.json"), "{\"title\":\"DirBot\",\"type\":\"npc\"}", StandardCharsets.UTF_8);
        Files.writeString(entDir.resolve("npc_dirbot.lua"), """
                ENT.Base = "base_nextbot"
                local MAT = Material("npc_dirbot/dirbot")
                local chaseMusic = Sound("npc_dirbot/chase.mp3")
                """, StandardCharsets.UTF_8);
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectPath(tempDir);
        assertEquals(AddonAssetDetector.AddonKind.NEXTBOT, result.primaryKind());
        assertEquals("DirBot", result.addonName());
        assertEquals(List.of("npc_dirbot"), result.nextbotIds());
    }

    @Test
    void detectsRealPabloMotosWorkshopGma() {
        Assumptions.assumeTrue(Files.exists(PABLO_MOTOS_GMA), "Local Pablo Motos GMA not installed");
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectPath(PABLO_MOTOS_GMA);
        assertEquals(AddonAssetDetector.AddonKind.NEXTBOT, result.primaryKind());
        assertTrue(result.isNextbot());
        assertTrue(result.nextbotIds().contains("npc_pablo_motos"));
        assertFalse(result.detectedKinds().contains(AddonAssetDetector.AddonKind.MODEL));
        assertFalse(result.detectedKinds().contains(AddonAssetDetector.AddonKind.WEAPON));
        assertFalse(result.detectedKinds().contains(AddonAssetDetector.AddonKind.NPC));
    }
}
