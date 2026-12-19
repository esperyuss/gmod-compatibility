package com.gmodmodels.common.nextbot;

import com.gmodmodels.source.gma.GmaArchive;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NextbotLuaParserTest {
    private static final Path PABLO_MOTOS_GMA = Path.of(
            "e:\\Juegos Steam\\steamapps\\workshop\\content\\4000\\3156152763\\gmpublisher.gma"
    );

    @Test
    void parsesSyntheticSanicCloneAndFiltersMissingSounds() {
        String lua = """
                AddCSLuaFile()
                -- ENT.Base = "ignored_comment"
                ENT.Base = "base_nextbot"
                ENT.JumpSound = Sound("npc_sanic/jump.mp3")
                ENT.JumpHighSound = Sound("npc_sanic/missing_spring.mp3")
                ENT.TauntSounds = {
                    Sound("npc_sanic/taunt_ok.mp3"),
                    Sound("npc_sanic/taunt_missing.mp3"),
                }
                local chaseMusic = Sound("npc_sanic/panic.mp3")
                local npc_sanic_attack_distance = CreateConVar("npc_sanic_attack_distance", 95, FCVAR_NONE, "reach")
                function ENT:Initialize()
                    self.loco:SetDesiredSpeed(game.SinglePlayer() and 650 or 500)
                    self.loco:SetJumpHeight(320)
                end
                local MAT_sanic = Material("npc_sanic/sanic")
                local MUSIC_CUTOFF_DISTANCE = 1200
                local MUSIC_PANIC_DISTANCE = 250
                local SPRITE_SIZE = 128
                function ENT:DrawTranslucent()
                    render.DrawQuadEasy(pos, normal, SPRITE_SIZE, SPRITE_SIZE, color_white, 180)
                end
                list.Set("NPC", "npc_sanic", {
                    Name = "Sanic Hegehog",
                    Class = "npc_sanic",
                    Category = "Nextbot"
                })
                """;
        String vmt = """
                "UnlitGeneric"
                {
                    "$basetexture" "npc_sanic/sanic"
                    "$alphatest" 1
                    "$translucent" 0
                }
                """;
        Set<String> existing = Set.of(
                "materials/npc_sanic/sanic.vmt",
                "materials/npc_sanic/sanic.vtf",
                "materials/entities/npc_sanic.png",
                "sound/npc_sanic/panic.mp3",
                "sound/npc_sanic/jump.mp3",
                "sound/npc_sanic/taunt_ok.mp3"
        );

        assertTrue(NextbotLuaParser.isNextbotLua(lua));
        NextbotDefinition def = NextbotLuaParser.parse(
                "lua/entities/npc_sanic.lua",
                lua,
                path -> "materials/npc_sanic/sanic.vmt".equals(path) ? vmt : null,
                existing::contains,
                "Sanic Addon"
        );

        assertNotNull(def);
        assertEquals("npc_sanic", def.id());
        assertEquals("Sanic Hegehog", def.displayName());
        assertEquals("materials/npc_sanic/sanic.vmt", def.materialPath());
        assertEquals("materials/npc_sanic/sanic.vtf", def.baseTexturePath());
        assertEquals("materials/entities/npc_sanic.png", def.spawnIconPath());
        assertTrue(def.alphaTest());
        assertFalse(def.translucent());
        assertEquals(128.0f, def.spriteSizeUnits(), 0.01f);
        assertEquals(2.2f, def.defaultHeightBlocks(), 0.01f);
        assertEquals(0.34f, def.defaultSpeedBlocksPerTick(), 0.005f);
        assertEquals(320.0f, def.defaultJumpHeightUnits(), 0.01f);
        assertEquals(95.0f, def.defaultAttackDistanceUnits(), 0.01f);
        assertEquals("sound/npc_sanic/panic.mp3", def.chaseSoundPath());
        assertEquals("sound/npc_sanic/jump.mp3", def.jumpSoundPath());
        assertEquals("", def.jumpHighSoundPath());
        assertEquals(List.of("sound/npc_sanic/taunt_ok.mp3"), def.tauntSoundPaths());
        assertEquals(1200.0f, def.musicCutoffDistanceUnits(), 0.01f);
        assertEquals(250.0f, def.musicPanicDistanceUnits(), 0.01f);
        assertEquals("Sanic Addon", def.sourceAddonName());
        assertTrue(def.hasChaseSound());
    }

    @Test
    void mapsSpeedCleanlyAndIgnoresCommentedOutNextbotCode() {
        assertEquals(0.34f, NextbotLuaParser.mapSourceSpeedToBlocksPerTick(650.0f), 0.005f);
        assertEquals(0.28f, NextbotLuaParser.mapSourceSpeedToBlocksPerTick(500.0f), 0.005f);
        assertEquals(0.05f, NextbotLuaParser.mapSourceSpeedToBlocksPerTick(1.0f), 0.001f);
        assertEquals(1.5f, NextbotLuaParser.mapSourceSpeedToBlocksPerTick(99999.0f), 0.001f);

        String fastLua = """
                ENT.Base = "base_nextbot"
                function ENT:Initialize()
                    self.loco:SetDesiredSpeed(game.SinglePlayer() and 800 or 400)
                end
                """;
        NextbotDefinition fastDef = NextbotLuaParser.parse(
                "lua/entities/npc_fast.lua", fastLua, p -> null, p -> false, "Fast"
        );
        assertNotNull(fastDef);
        assertEquals(0.40f, fastDef.defaultSpeedBlocksPerTick(), 0.005f);

        String commented = """
                -- ENT.Base = "base_nextbot"
                --[[
                    self.loco:SetDesiredSpeed(650)
                    render.DrawQuadEasy(pos, norm, 128, 128, color_white, 180)
                    CreateSound(ply, "panic.mp3")
                ]]
                ENT.Type = "anim"
                ENT.Base = "base_anim"
                """;
        assertFalse(NextbotLuaParser.isNextbotLua(commented));
        assertNull(NextbotLuaParser.parse("lua/entities/not_a_bot.lua", commented, p -> null, p -> false, "Test"));
    }

    @Test
    void parsesRealPabloMotosWorkshopGma() throws Exception {
        Assumptions.assumeTrue(Files.exists(PABLO_MOTOS_GMA), "Local Pablo Motos GMA not installed");
        GmaArchive archive = GmaArchive.open(PABLO_MOTOS_GMA);
        String lua = new String(archive.readEntry("lua/entities/npc_pablo_motos.lua"), StandardCharsets.UTF_8);

        NextbotDefinition def = NextbotLuaParser.parse(
                "lua/entities/npc_pablo_motos.lua",
                lua,
                path -> {
                    GmaArchive.Entry entry = archive.findEntry(path);
                    if (entry == null) {
                        return null;
                    }
                    try {
                        return new String(archive.readEntry(entry), StandardCharsets.UTF_8);
                    } catch (Exception e) {
                        return null;
                    }
                },
                archive::contains,
                archive.name()
        );

        assertNotNull(def);
        assertEquals("npc_pablo_motos", def.id());
        assertEquals("Pablo Motos", def.displayName());
        assertEquals("materials/npc_pablo_motos/pablo_motos.vmt", def.materialPath());
        assertEquals("materials/npc_pablo_motos/pablo_motos.vtf", def.baseTexturePath());
        assertEquals("materials/entities/npc_pablo_motos.png", def.spawnIconPath());
        assertTrue(def.alphaTest());
        assertFalse(def.translucent());
        assertEquals(128.0f, def.spriteSizeUnits(), 0.01f);
        assertEquals(2.2f, def.defaultHeightBlocks(), 0.01f);
        assertEquals(0.34f, def.defaultSpeedBlocksPerTick(), 0.005f);
        assertEquals("sound/npc_pablo_motos/panic.mp3", def.chaseSoundPath());
        assertTrue(def.hasChaseSound());
        // Template leftover jump/spring/taunt sounds are absent from the GMA, so they filter out cleanly
        assertEquals("", def.jumpSoundPath());
        assertEquals("", def.jumpHighSoundPath());
        assertTrue(def.tauntSoundPaths().isEmpty());
        assertEquals(1000.0f, def.musicCutoffDistanceUnits(), 0.01f);
        assertEquals(200.0f, def.musicPanicDistanceUnits(), 0.01f);
    }
}
