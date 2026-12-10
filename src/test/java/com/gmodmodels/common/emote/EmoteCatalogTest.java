package com.gmodmodels.common.emote;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EmoteCatalogTest {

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
    void parsesAddonPackLuaAndCoreLuaAccurately() {
        String addonLua = """
                -- Sample ActMod addon pack
                return {
                    ["hdl_hipsdontlie"] = {
                        Config = { Anim = "hdl_hipsdontlie", Name = "Hips Don't Lie", CList = { Title = "FortniteHelixEmotes" } },
                        Custom = { Anim = { Time1 = 19.7000, Time2 = 19.1667, Cycle = 0.027073 } },
                        Sounds = {
                            Start = { Sound = "hdl_hipsdontlie/hdl_hipsdontlie_intro.ogg" },
                            StartExtra = { Sound = "hdl_hipsdontlie/hdl_hipsdontlie_loop.ogg", Delay = 0.367 },
                            Repeat = { Sound = "hdl_hipsdontlie/hdl_hipsdontlie_loop.ogg" }
                        }
                    },
                    ["hdl_redcarpet"] = {
                        Config = { Anim = "hdl_redcarpet", Name = "Red Carpet", CList = { Title = "FortniteHelixEmotes" } },
                        Custom = { Anim = { Time1 = 15.7333, Time2 = 15.1667, Cycle = 0.036 } },
                        Movement = { Type = 3, Speed = 50 },
                        Sounds = {
                            Start = { Sound = "hdl_redcarpet/hdl_redcarpet_intro.ogg" },
                            Repeat = { Sound = "hdl_redcarpet/hdl_redcarpet_loop.ogg" }
                        }
                    },
                    ["hdl_oneshot"] = {
                        Config = { Anim = "hdl_oneshot", Name = "One Shot", CList = { Title = "FortniteHelixEmotes" } },
                        Sounds = { Start = { Sound = "hdl_oneshot/music.ogg" } }
                    }
                }
                """;

        List<ActModLuaParser.AddonEmoteSpec> specs = ActModLuaParser.parseAddonPackLua(addonLua, "Fallback");
        assertEquals(3, specs.size());

        ActModLuaParser.AddonEmoteSpec hips = specs.get(0);
        assertEquals("hdl_hipsdontlie", hips.keyLower());
        assertEquals("Hips Don't Lie", hips.displayName());
        assertEquals("FortniteHelixEmotes", hips.category());
        assertTrue(hips.looping());
        assertFalse(hips.traversal());
        assertEquals(19.7000f, hips.introTimeSec(), 1e-3f);
        assertEquals(19.1667f, hips.loopResetTimeSec(), 1e-3f);
        assertEquals(0.027073f, hips.loopStartCycle(), 1e-4f);
        assertEquals("sound/hdl_hipsdontlie/hdl_hipsdontlie_intro.ogg", hips.sound().startPath());
        assertEquals("sound/hdl_hipsdontlie/hdl_hipsdontlie_loop.ogg", hips.sound().startExtraPath());
        assertEquals(0.367f, hips.sound().startExtraDelaySec(), 1e-3f);
        assertEquals("sound/hdl_hipsdontlie/hdl_hipsdontlie_loop.ogg", hips.sound().loopPath());

        ActModLuaParser.AddonEmoteSpec carpet = specs.get(1);
        assertTrue(carpet.traversal());
        assertEquals(50.0f, carpet.moveSpeed(), 1e-3f);

        ActModLuaParser.AddonEmoteSpec oneShot = specs.get(2);
        assertFalse(oneShot.looping());
        assertEquals("sound/hdl_oneshot/music.ogg", oneShot.sound().startPath());
        assertEquals("", oneShot.sound().loopPath());

        String coreBaseLua = """
                local f, s = "amod_fortnite_", "actmod/i_act/am4/"
                local aRA, cY, tCA, nS, MS, mD, C_a, T1, T2 = "AutoReAnim", "Cycle", "tC_TReA", "NoStop", "MoveSpeed", "MoveDir", "C_Anim", "Time1", "Time2"
                A_AM.ActMod.GTabSd_AM4_F = {
                    [f.."nevergonna"] = { {s.."fortnite/amod_fortnite_nevergonna_s1.mp3"}, nil, {s.."fortnite/amod_fortnite_nevergonna_s2.mp3"} }
                    ,[f.."boogie_down"] = { {s.."fortnite/emote_boogiedown_2.mp3"}, 0.7, {s.."fortnite/emote_boogiedown_2.mp3"}, nil, {s.."fortnite/emote_boogiedown_1.mp3"}, 0.25 }
                }
                A_AM.ActMod.GTabActO = {
                    [f.."nevergonna"] = { [nS] = 9, ["C_"] = { [C_a] = { [T2] = 8.4, [cY] = 0.16 } } }
                    ,[f.."griddle"] = { [nS] = 9, [tCA] = { ["T"] = 0.1, [mD] = 5, [MS] = 100 } }
                    ,[f.."ohana"] = {}
                }
                A_AM.ActMod.GTabActWlk = {
                    [f.."griddle"] = { static = f.."griddle", walk = f.."griddle_walk" }
                }
                """;
        ActModLuaParser.ActModCoreData core = ActModLuaParser.parseBaseLua(coreBaseLua);
        ActModLuaParser.SoundSpec neverSnd = core.soundsByKeyLower().get("amod_fortnite_nevergonna");
        assertNotNull(neverSnd);
        assertEquals("sound/actmod/i_act/am4/fortnite/amod_fortnite_nevergonna_s1.mp3", neverSnd.startPath());
        assertEquals("sound/actmod/i_act/am4/fortnite/amod_fortnite_nevergonna_s2.mp3", neverSnd.loopPath());

        ActModLuaParser.SoundSpec boogieSnd = core.soundsByKeyLower().get("amod_fortnite_boogie_down");
        assertNotNull(boogieSnd);
        assertEquals("sound/actmod/i_act/am4/fortnite/emote_boogiedown_1.mp3", boogieSnd.startPath());
        assertEquals("sound/actmod/i_act/am4/fortnite/emote_boogiedown_2.mp3", boogieSnd.startExtraPath());
        assertEquals(0.7f, boogieSnd.startExtraDelaySec(), 1e-3f);
        assertEquals("sound/actmod/i_act/am4/fortnite/emote_boogiedown_2.mp3", boogieSnd.loopPath());

        ActModLuaParser.CoreActMeta neverMeta = core.actsByKeyLower().get("amod_fortnite_nevergonna");
        assertNotNull(neverMeta);
        assertTrue(neverMeta.looping());
        assertEquals(8.4f, neverMeta.loopResetTimeSec(), 1e-3f);
        assertEquals(0.16f, neverMeta.loopStartCycle(), 1e-3f);

        ActModLuaParser.CoreActMeta griddleMeta = core.actsByKeyLower().get("amod_fortnite_griddle");
        assertNotNull(griddleMeta);
        assertTrue(griddleMeta.traversal());
        assertEquals(100.0f, griddleMeta.moveSpeed(), 1e-3f);
        assertEquals("amod_fortnite_griddle_walk", core.staticToWalkLower().get("amod_fortnite_griddle"));

        ActModLuaParser.CoreActMeta ohanaMeta = core.actsByKeyLower().get("amod_fortnite_ohana");
        assertNotNull(ohanaMeta);
        assertFalse(ohanaMeta.looping());
    }

    @Test
    void registersBuiltinProceduralEmotesWhenNoGmaMounted(@TempDir Path tempDir) {
        SourceVfs vfs = new SourceVfs(tempDir, false);
        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfs);

        assertTrue(catalog.listAll().size() >= 4);
        for (String builtinId : List.of("builtin:wave", "builtin:dance", "builtin:sit", "builtin:cheer")) {
            EmoteDefinition def = catalog.findById(builtinId);
            assertNotNull(def, "Expected built-in emote " + builtinId);
            assertTrue(def.builtinProcedural());
            assertEquals("Built-in", def.category());

            EmoteCatalog.DecodedEmoteClip clip = catalog.loadClip(builtinId, false);
            assertNotNull(clip, "Expected procedural clip for " + builtinId);
            assertEquals(def, clip.definition());
            assertTrue(clip.emoteRig().bones().isEmpty());
            assertTrue(clip.sequence().frames().isEmpty());
        }
    }

    @Test
    void realActModAndExtraGmasDiscoverDecodeAndRespectLruCache(@TempDir Path tempDir) throws Exception {
        Path motorEmotesGma = resolveOptionalAsset("gmodmodels.test.motorEmotesGma", "GMODMODELS_TEST_MOTOR_EMOTES_GMA");
        Path emotesExtraGma = resolveOptionalAsset("gmodmodels.test.emotesExtraGma", "GMODMODELS_TEST_EMOTES_EXTRA_GMA");
        Assumptions.assumeTrue(motorEmotesGma != null, "Motor emotes.gma not present locally");
        Assumptions.assumeTrue(emotesExtraGma != null, "Emotes extra.gma not present locally");

        SourceVfs vfs = new SourceVfs(tempDir, false);
        vfs.mountGma(motorEmotesGma);
        vfs.mountGma(emotesExtraGma);

        // Verify animation-only emote MDLs are excluded from Playermodel/Prop picker
        boolean anyAnimMdlLeaked = vfs.listModels().stream()
                .anyMatch(d -> {
                    String id = d.modelId().toLowerCase(Locale.ROOT);
                    return id.contains("ani_am4") || id.contains("hdl_anim_") || id.contains("d1anim_");
                });
        assertFalse(anyAnimMdlLeaked, "Meshless ActMod animation MDLs must NOT clutter Playermodel/Prop picker");

        EmoteCatalog catalog = EmoteCatalog.getInstance();
        catalog.reload(vfs);

        // 1. Verify ALL 10 emotes from Emotes extra.gma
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
            assertNotNull(def, "Missing h4lix emote: " + id);
            assertTrue(def.hasAudio(), "Expected OGG audio for " + id);
            assertTrue(def.soundStartPath().endsWith(".ogg"), "Expected .ogg start audio for " + id + ", got " + def.soundStartPath());
            assertNotNull(catalog.readAssetBytes(def.soundStartPath()), "Audio bytes unreadable for " + id);
            assertTrue(def.hasIcon(), "Expected PNG icon for " + id);
            assertTrue(def.iconPath().endsWith(".png"), "Expected .png icon for " + id);
            assertNotNull(catalog.readAssetBytes(def.iconPath()), "Icon bytes unreadable for " + id);
        }

        EmoteDefinition redCarpet = catalog.findById("hdl_redcarpet");
        assertNotNull(redCarpet);
        assertTrue(redCarpet.traversal(), "hdl_redcarpet should be traversal");
        assertEquals(50.0f, redCarpet.moveSpeed(), 1e-2f);

        EmoteDefinition enticingPie = catalog.findById("hdl_enticingpie");
        assertNotNull(enticingPie);
        assertTrue(enticingPie.traversal(), "hdl_enticingpie should be traversal");
        assertEquals(40.0f, enticingPie.moveSpeed(), 1e-2f);

        EmoteDefinition king = catalog.findById("hdl_youthinkyouretheking");
        assertNotNull(king);
        assertFalse(king.looping(), "hdl_youthinkyouretheking should be one-shot");

        // 2. Verify >= 350 emotes in Motor emotes.gma with MP3 audio and core categories
        long nonBuiltinCount = catalog.listAll().stream().filter(e -> !e.builtinProcedural()).count();
        assertTrue(nonBuiltinCount >= 350, "Expected >= 350 emotes across mounted GMAs, got " + nonBuiltinCount);

        Set<String> cats = new HashSet<>(catalog.listCategories());
        assertTrue(cats.contains("Fortnite"), "Missing Fortnite category; found " + cats);
        assertTrue(cats.contains("MMD"), "Missing MMD category; found " + cats);
        assertTrue(cats.contains("PUBG"), "Missing PUBG category; found " + cats);

        long mp3Count = catalog.listAll().stream()
                .filter(e -> e.soundStartPath().endsWith(".mp3"))
                .count();
        assertTrue(mp3Count >= 200, "Expected >= 200 MP3-backed ActMod emotes, got " + mp3Count);

        // 3. Decode real sequences from BOTH GMAs and assert >= 40 moving ValveBiped bones, 0 NaNs, non-zero motion
        EmoteDefinition neverGonna = catalog.findById("Amod_Fortnite_NeverGonna");
        assertNotNull(neverGonna, "Expected Amod_Fortnite_NeverGonna in catalog");
        EmoteDefinition mmdEmote = catalog.findById("amod_mmd_dance_specialist");
        if (mmdEmote == null) {
            mmdEmote = catalog.listByCategory("MMD").stream()
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No MMD emote discovered"));
        }

        List<String> toDecode = List.of(
                "hdl_HipsDontLie",
                "hdl_RedCarpet",
                neverGonna.id(),
                mmdEmote.id()
        );
        for (String emoteKey : toDecode) {
            EmoteCatalog.DecodedEmoteClip clip = catalog.loadClip(emoteKey, false);
            assertNotNull(clip, "Failed to decode clip for " + emoteKey);
            assertValidDecodedMotion(emoteKey, clip);
        }

        // 4. Verify bounded LRU eviction (cap = 12) across 16 distinct real emote clips
        List<EmoteDefinition> nonBuiltins = catalog.listAll().stream()
                .filter(e -> !e.builtinProcedural())
                .limit(16)
                .toList();
        assertEquals(16, nonBuiltins.size());
        for (EmoteDefinition def : nonBuiltins) {
            EmoteCatalog.DecodedEmoteClip clip = catalog.loadClip(def.id(), false);
            assertNotNull(clip, "Failed decoding " + def.id());
            assertTrue(catalog.getClipCacheSize() <= EmoteCatalog.CLIP_CACHE_CAPACITY,
                    "LRU cache exceeded capacity " + EmoteCatalog.CLIP_CACHE_CAPACITY);
        }
        assertEquals(EmoteCatalog.CLIP_CACHE_CAPACITY, catalog.getClipCacheSize(),
                "LRU cache should be saturated at exact capacity");
    }

    private static void assertValidDecodedMotion(String label, EmoteCatalog.DecodedEmoteClip clip) {
        SourceSequence seq = clip.sequence();
        List<SourceBone> bones = clip.emoteRig().bones();
        assertTrue(bones.size() >= 50, label + ": expected >= 50 skeleton bones, got " + bones.size());
        assertTrue(seq.frames().size() >= 20, label + ": expected >= 20 decoded frames, got " + seq.frames().size());

        Set<Integer> movingValveBipedBones = new HashSet<>();
        int pelvisIdx = -1;
        for (SourceBone b : bones) {
            if (b.name().toLowerCase(Locale.ROOT).contains("pelvis")) {
                pelvisIdx = b.index();
                break;
            }
        }
        assertTrue(pelvisIdx >= 0, label + ": missing pelvis bone");

        SourceBoneKeyframe first = seq.frames().get(0);
        float maxPelvisDelta = 0.0f;
        Vector3f firstPelvisPos = first.positions().get(pelvisIdx);

        int sampleStep = Math.max(1, seq.frames().size() / 60);
        for (int f = 0; f < seq.frames().size(); f += sampleStep) {
            SourceBoneKeyframe kf = seq.frames().get(f);
            for (var e : kf.positions().entrySet()) {
                Vector3f v = e.getValue();
                assertTrue(Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z),
                        label + ": NaN/Inf position at frame " + f);
                if (e.getKey() == pelvisIdx && firstPelvisPos != null) {
                    maxPelvisDelta = Math.max(maxPelvisDelta, v.distance(firstPelvisPos));
                }
            }
            for (var e : kf.rotations().entrySet()) {
                Quaternionf q = e.getValue();
                assertTrue(Float.isFinite(q.x) && Float.isFinite(q.y) && Float.isFinite(q.z) && Float.isFinite(q.w),
                        label + ": NaN/Inf rotation at frame " + f);
                int bIdx = e.getKey();
                if (bIdx >= 0 && bIdx < bones.size()
                        && bones.get(bIdx).name().toLowerCase(Locale.ROOT).contains("valvebiped")) {
                    Quaternionf q0 = first.rotations().get(bIdx);
                    if (q0 != null && Math.abs(q0.dot(q)) < 0.9999f) {
                        movingValveBipedBones.add(bIdx);
                    }
                }
            }
        }

        assertTrue(movingValveBipedBones.size() >= 40,
                label + ": expected >= 40 moving ValveBiped bones, got " + movingValveBipedBones.size());
        assertTrue(maxPelvisDelta > 0.1f,
                label + ": expected non-zero pelvis motion, got maxPelvisDelta=" + maxPelvisDelta);
    }
}
