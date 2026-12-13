package com.gmodmodels.common.weapon;

import com.gmodmodels.animation.SkeletonSolver;
import com.gmodmodels.animation.ValveBipedMapper;
import com.gmodmodels.animation.WeaponAnimPlaybackState;
import com.gmodmodels.animation.WeaponArmRetargeter;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.api.WeaponCategory;
import com.gmodmodels.client.gui.ModelTreeBuilder;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.builtin.BuiltinTestModelGenerator;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class TfaBaseSupportTest {

    @TempDir
    Path tempDir;

    @Test
    void parsesTfaMeleeInheritanceBoneModsVElementsOffsetAndAutorunSounds() throws IOException {
        Path modelsRoot = tempDir.resolve("gmod_models");
        Path addonDir = modelsRoot.resolve("tfa_bat_pack");
        copyBuiltInDummyMdl(addonDir, "models/weapons/c_bat");
        copyBuiltInDummyMdl(addonDir, "models/weapons/w_bat");
        copyBuiltInDummyMdl(addonDir, "models/weapons/w_bat_metal");

        writeLua(addonDir, "lua/autorun/weaponsound_bat.lua", """
                sound.Add({
                    ["name"] = "BattleBat_HitBody",
                    ["channel"] = CHAN_STATIC,
                    ["sound"] = {"weapons/bat/hit_body1.wav", "weapons/bat/hit_body2.wav"},
                    ["pitch"] = {95, 105}
                })
                sound.Add({
                    ["name"] = "BattleBat_Whoosh_Alt",
                    ["channel"] = CHAN_WEAPON,
                    ["sound"] = {"weapons/matelbat/swing_heavy.wav"}
                })
                sound.Add({
                    ["name"] = "BattleBat_Equip",
                    ["channel"] = CHAN_WEAPON,
                    ["sound"] = "weapons/bat/equip.wav"
                })
                """);

        // Dummy WAV headers so VFS exists() + readBytes() pass
        writeBytes(addonDir.resolve("sound/weapons/bat/hit_body1.wav"), new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0});
        writeBytes(addonDir.resolve("sound/weapons/bat/hit_body2.wav"), new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0});
        writeBytes(addonDir.resolve("sound/weapons/matelbat/swing_heavy.wav"), new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0});
        writeBytes(addonDir.resolve("sound/weapons/bat/equip.wav"), new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0});

        writeLua(addonDir, "lua/weapons/tfa_custom_meleebase/shared.lua", """
                DEFINE_BASECLASS("tfa_bash_base")
                SWEP.IsMelee = true
                SWEP.CanBlock = false
                """);

        writeLua(addonDir, "lua/weapons/bat_wood/shared.lua", """
                SWEP.Base = "tfa_custom_meleebase"
                SWEP.Spawnable = true
                SWEP.UseHands = true
                SWEP.PrintName = "Baseball Bat"
                SWEP.ViewModel = "models/weapons/c_bat.mdl"
                SWEP.WorldModel = "models/weapons/w_bat.mdl"
                SWEP.VMPos = Vector(-2, -12, -12)
                SWEP.HoldType = "melee2"
                SWEP.BatAttack = {}
                SWEP.BatAttack.Attacks = {
                    {
                        ["act"] = ACT_VM_SECONDARYATTACK,
                        ["len"] = 100,
                        ["dmg"] = 55,
                        ["dmgtype"] = DMG_CRUSH,
                        ["snd"] = "BattleBat_Whoosh_Alt",
                        ["hitflesh"] = "BattleBat_HitBody"
                    }
                }
                SWEP.SequenceLengthOverride = {
                    [ACT_VM_DRAW] = 10/30
                }
                """);

        writeLua(addonDir, "lua/weapons/bat_metal/shared.lua", """
                SWEP.Base = "tfa_custom_meleebase"
                SWEP.Spawnable = true
                SWEP.UseHands = true
                SWEP.PrintName = "Metal Baseball Bat"
                SWEP.ViewModel = "models/weapons/c_bat.mdl"
                SWEP.WorldModel = "models/weapons/w_bat_metal.mdl"
                SWEP.VMPos = Vector(-2, -12, -12)
                SWEP.ViewModelBoneMods = {
                    ["melee"] = { scale = Vector(0.009, 0.009, 0.009), pos = Vector(0, 0, 0), angle = Angle(0, 0, 0) }
                }
                SWEP.VElements = {
                    ["weapon"] = { type = "Model", model = "models/weapons/w_bat_metal.mdl", bone = "melee", rel = "", pos = Vector(0, 0, 5), angle = Angle(0, -52.598, 0), size = Vector(1.3, 1.3, 1.3), color = Color(255, 255, 255, 255), skin = 0, bodygroup = {} }
                }
                SWEP.HoldType = "melee2"
                SWEP.Offset = {
                    Pos = { Up = -3, Right = 1, Forward = 3 },
                    Ang = { Up = 0, Right = 0, Forward = 180 },
                    Scale = 1.3
                }
                SWEP.BatAttack = {}
                SWEP.BatAttack.Attacks = {
                    {
                        ["act"] = ACT_VM_SECONDARYATTACK,
                        ["len"] = 100,
                        ["dmg"] = 65,
                        ["dmgtype"] = DMG_CRUSH,
                        ["snd"] = "BattleBat_Whoosh_Alt",
                        ["hitflesh"] = "BattleBat_HitBody"
                    }
                }
                """);

        SourceVfs vfs = new SourceVfs(modelsRoot, false);
        SourceModelManager manager = new SourceModelManager(vfs);

        SourceVfs.ModelEntry cBat = vfs.findModel("models/weapons/c_bat.mdl");
        SourceVfs.ModelEntry wWood = vfs.findModel("models/weapons/w_bat.mdl");
        SourceVfs.ModelEntry wMetal = vfs.findModel("models/weapons/w_bat_metal.mdl");
        assertNotNull(cBat);
        assertNotNull(wWood);
        assertNotNull(wMetal);

        String vmId = cBat.descriptor().modelId();
        String woodWmId = wWood.descriptor().modelId();
        String metalWmId = wMetal.descriptor().modelId();

        WeaponLuaHints woodHints = manager.getWeaponLuaHints(vmId, woodWmId);
        WeaponLuaHints metalHints = manager.getWeaponLuaHints(vmId, metalWmId);
        assertNotNull(woodHints);
        assertNotNull(metalHints);

        assertEquals("Baseball Bat", woodHints.printName());
        assertEquals("Metal Baseball Bat", metalHints.printName());
        assertTrue(woodHints.tfa().isTfa());
        assertTrue(woodHints.tfa().isMeleeFlag());
        assertEquals(-1, woodHints.primaryClipSize());
        assertEquals("none", woodHints.primaryAmmo());
        assertEquals(-2.0f, woodHints.tfa().vmPos().x, 1e-4f);
        assertEquals(-12.0f, woodHints.tfa().vmPos().y, 1e-4f);
        assertEquals(-12.0f, woodHints.tfa().vmPos().z, 1e-4f);
        assertEquals(10.0f / 30.0f, woodHints.tfa().sequenceLengthOverrides().get("act_vm_draw"), 1e-4f);

        // Metal Bat inherits melee flag + has bone mods, VElements, and Offset
        assertTrue(metalHints.tfa().isTfa());
        assertTrue(metalHints.tfa().isMeleeFlag());
        TfaSwepData.BoneMod meleeMod = metalHints.tfa().findBoneMod("melee");
        assertNotNull(meleeMod);
        assertEquals(0.009f, meleeMod.scale().x, 1e-5f);
        assertEquals(1, metalHints.tfa().renderableVElements().size());
        TfaSwepData.AttachedElement velem = metalHints.tfa().renderableVElements().get(0);
        assertEquals("models/weapons/w_bat_metal.mdl", velem.modelPath());
        assertEquals("melee", velem.bone());
        assertEquals(5.0f, velem.pos().z, 1e-4f);
        assertEquals(-52.598f, velem.angleDeg().y, 1e-3f);
        assertEquals(1.3f, velem.size().x, 1e-4f);

        TfaSwepData.WorldModelOffset off = metalHints.tfa().worldOffset();
        assertNotNull(off);
        assertEquals(3.0f, off.posForward(), 1e-4f);
        assertEquals(1.0f, off.posRight(), 1e-4f);
        assertEquals(-3.0f, off.posUp(), 1e-4f);
        assertEquals(180.0f, off.angForward(), 1e-4f);
        assertEquals(1.3f, off.scale(), 1e-4f);

        // Autorun bracketed sound.Add soundscripts resolve through WeaponClassifier
        assertEquals(
                List.of("sound/weapons/matelbat/swing_heavy.wav"),
                WeaponClassifier.resolveSoundPaths(manager, vmId, metalWmId, "BattleBat_Whoosh_Alt")
        );
        assertEquals(
                List.of("sound/weapons/bat/hit_body1.wav", "sound/weapons/bat/hit_body2.wav"),
                WeaponClassifier.resolveSoundPaths(manager, vmId, metalWmId, "BattleBat_HitBody")
        );
        assertEquals(
                List.of("sound/weapons/bat/equip.wav"),
                WeaponClassifier.resolveSoundPaths(manager, vmId, metalWmId, "BattleBat_Equip")
        );

        // Selecting w_bat_metal resolves directly to Metal Baseball Bat config & MELEE classification
        GModWeaponConfig metalCfg = WeaponClassifier.buildDefaultConfig(manager, metalWmId, null);
        assertEquals(vmId, metalCfg.modelId());
        assertEquals(metalWmId, metalCfg.worldModelId());
        assertEquals(WeaponCategory.MELEE, metalCfg.category());
    }

    @Test
    void parsesTfaRangedRifleEventTableAndRateOverridesAndFiresSyntheticEvents() {
        String rifleLua = """
                SWEP.Base = "tfa_gun_base"
                SWEP.PrintName = "TFA Carbine"
                SWEP.ViewModel = "models/weapons/c_rif_carbine.mdl"
                SWEP.WorldModel = "models/weapons/w_rif_carbine.mdl"
                SWEP.HoldType = "ar2"
                SWEP.Primary.ClipSize = 30
                SWEP.Primary.Ammo = "ar2"
                SWEP.Primary.Damage = 34
                SWEP.Primary.RPM = 600
                SWEP.Primary.Sound = Sound("TFA_Carbine.Fire")
                SWEP.ViewModelFlip = true
                SWEP.VMAng = Vector(1.5, -2.0, 0.5)
                SWEP.SequenceRateOverride = {
                    [ACT_VM_DRAW] = 2.0
                }
                SWEP.EventTable = {
                    [ACT_VM_DRAW] = {
                        { time = 0.25, type = "sound", value = Sound("TFA_Carbine.Deploy") }
                    },
                    ["reload"] = {
                        { time = 0.50, type = "sound", value = "weapons/carbine/magout.wav" }
                    }
                }
                """;
        WeaponLuaHints hints = WeaponLuaHints.parse("lua/weapons/tfa_carbine/shared.lua", rifleLua);
        assertTrue(hints.isPresent());
        assertTrue(hints.tfa().isTfa());
        assertTrue(hints.tfa().isRangedBase());
        assertFalse(hints.tfa().isMeleeFlag());
        assertTrue(hints.tfa().viewModelFlip());
        assertEquals(1.5f, hints.tfa().vmAng().x, 1e-4f);
        assertEquals("TFA_Carbine.Fire", hints.tfa().primarySound());
        assertEquals(WeaponCategory.RANGED, WeaponClassifier.classify(null, SourceModelMetadata.EMPTY, hints, null).category());
        assertTrue(hints.emittedSounds().contains("weapons/carbine/magout.wav"));

        // Verify EventTable timed event & SequenceRateOverride (2.0x speed!) inside WeaponAnimPlaybackState
        SourceBone root = new SourceBone(0, "root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        List<SourceBoneKeyframe> frames1Sec = new ArrayList<>();
        for (int f = 0; f < 31; f++) {
            frames1Sec.add(new SourceBoneKeyframe(Map.of(), Map.of()));
        }
        SourceSequence drawSeq = new SourceSequence("draw", 30.0f, 0, frames1Sec);
        LoadedSourceModel rifleModel = new LoadedSourceModel(
                "addon/c_rif_carbine", "Carbine",
                List.of(root), List.of(), List.of(), new int[0][], List.of(),
                List.of(drawSeq, new SourceSequence("idle", 30.0f, SourceSequence.STUDIO_LOOPING, List.of())),
                List.of(), 1.0f, 0.0f, new Vector3f(), new Vector3f(-1, -1, -1), new Vector3f(1, 1, 1)
        );
        SourceModelMetadata meta = SourceModelMetadata.create(
                "weapon", "", "models/weapons/c_rif_carbine.mdl", new Vector3f(), new Vector3f(),
                List.of(
                        new SourceSequenceMeta("draw", "ACT_VM_DRAW", -1, 1, 0, 0f, 0.2f, false, false, List.of()),
                        new SourceSequenceMeta("idle", "ACT_VM_IDLE", -1, 1, SourceSequence.STUDIO_LOOPING, 0f, 0.2f, false, false, List.of())
                )
        );

        assertEquals(2.0f, hints.tfa().resolveSpeedMultiplier("draw", "ACT_VM_DRAW", 1.0f), 1e-4f);
        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(rifleModel, meta, hints.tfa());
        assertTrue(playback.triggerDraw(false));
        // 0.05s * 2.0 = 0.10s (before time=0.25s)
        List<SourceSequenceEvent> early = playback.advance(rifleModel, meta, 0.05f, false, false, false, true, false);
        assertTrue(early.isEmpty());
        // +0.10s * 2.0 = 0.30s -> crosses time=0.25s!
        List<SourceSequenceEvent> fired = playback.advance(rifleModel, meta, 0.10f, false, false, false, true, false);
        assertTrue(fired.stream().anyMatch(ev -> ev.isSoundEvent() && "TFA_Carbine.Deploy".equals(ev.options())));
    }

    @Test
    void mapsTfaMeleeChargeAndSprintSequencesAndAppliesBoneModScalesNonDestructively() {
        assertEquals(WeaponAnimSlot.RUN_LOOP, WeaponAnimationMap.classifySequence(
                "sprintidle", new SourceSequenceMeta("sprintidle", "ACT_VM_SPRINT_IDLE", -1, 1, 1, 0, 0, false, false, List.of())));
        assertEquals(WeaponAnimSlot.LUNGE_START, WeaponAnimationMap.classifySequence(
                "swing_left_charge", new SourceSequenceMeta("swing_left_charge", "ACT_VM_MISSLEFT", -1, 1, 0, 0, 0, false, false, List.of())));
        assertEquals(WeaponAnimSlot.LUNGE_START, WeaponAnimationMap.classifySequence(
                "swing_right_charge_idle", new SourceSequenceMeta("swing_right_charge_idle", "ACT_VM_MISSLEFT", -1, 1, 1, 0, 0, false, false, List.of())));
        assertEquals(WeaponAnimSlot.LUNGE, WeaponAnimationMap.classifySequence(
                "swing_left_charge_release", new SourceSequenceMeta("swing_left_charge_release", "ACT_VM_MISSLEFT", -1, 1, 0, 0, 0, false, false, List.of())));
        assertEquals(WeaponAnimSlot.PRIMARY_ATTACK, WeaponAnimationMap.classifySequence(
                "swing1", new SourceSequenceMeta("swing1", "ACT_VM_MISSLEFT", -1, 1, 0, 0, 0, false, false, List.of())));
        assertEquals(WeaponAnimSlot.SECONDARY_ATTACK, WeaponAnimationMap.classifySequence(
                "bash", new SourceSequenceMeta("bash", "ACT_VM_HITCENTER", -1, 1, 0, 0, 0, false, false, List.of())));

        // Verify applyBoneModScales collapses melee skinning while keeping worldBoneMatrices unscaled for VElements
        SourceBone hand = new SourceBone(0, "ValveBiped.Bip01_R_Hand", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        SourceBone melee = new SourceBone(1, "melee", 0, new Vector3f(1, 2, 3), new Quaternionf(), new Matrix4f(), 0, null);
        LoadedSourceModel model = new LoadedSourceModel(
                "pack/c_bat", "Bat", List.of(hand, melee), List.of(), List.of(),
                new int[0][], List.of(), List.of(), List.of(),
                1.0f, 0.0f, new Vector3f(), new Vector3f(-1, -1, -1), new Vector3f(1, 1, 1)
        );
        Matrix4f[] world = new Matrix4f[]{new Matrix4f(), new Matrix4f().translation(1, 2, 3)};
        Matrix4f[] skin = new Matrix4f[]{new Matrix4f(world[0]), new Matrix4f(world[1])};
        ModelPoseResult basePose = new ModelPoseResult(skin, world, Map.of());

        TfaSwepData tfa = new TfaSwepData(
                true, true, false, true, "tfa_custom_meleebase",
                new Vector3f(), new Vector3f(), false, false, false, true, true, 0,
                Map.of(), Map.of(), null,
                Map.of("melee", new TfaSwepData.BoneMod(new Vector3f(0.009f), new Vector3f(), new Vector3f())),
                List.of(new TfaSwepData.AttachedElement(
                        "weapon", "Model", "models/weapons/w_me_bat_metal.mdl", "melee", "",
                        new Vector3f(0, 0, 5), new Vector3f(0, -52.598f, 0), new Vector3f(1.3f),
                        0, true, false, false, Map.of())),
                List.of(), "", "", List.of(), List.of(), Map.of(), Map.of()
        );

        ModelPoseResult scaledPose = WeaponAnimPlaybackState.applyBoneModScales(model, basePose, tfa);
        // World bone 1 stays unscaled (det == 1) so VElement inherits normal size * 1.3
        assertEquals(1.0f, scaledPose.worldBoneMatrices()[1].determinant(), 1e-4f);
        // Skinning matrix 1 scales by 0.009^3 (~7.29e-7) hiding the wooden bat mesh
        assertEquals(0.009f * 0.009f * 0.009f, scaledPose.skinningMatrices()[1].determinant(), 1e-9f);

        Matrix4f elemMat = WeaponAnimPlaybackState.computeTfaElementMatrix(
                scaledPose.worldBoneMatrices()[1], tfa.renderableVElements().get(0));
        Vector3f elemPos = elemMat.getTranslation(new Vector3f());
        assertEquals(1.0f, elemPos.x, 1e-4f);
        assertEquals(2.0f, elemPos.y, 1e-4f);
        assertEquals(8.0f, elemPos.z, 1e-4f);
        assertEquals(1.3f * 1.3f * 1.3f, elemMat.determinant(), 1e-4f);

        // Verify ModelTreeBuilder keeps TFA Base attachments in Models while keeping weapon MDLs in Weapons
        SourceModelDescriptor scopeProp = new SourceModelDescriptor("tfa base/acog", "acog", "TFA Base", false);
        assertEquals(EntryKind.MODEL, ModelTreeBuilder.classifyDescriptorKind(
                scopeProp, "models/wystan/attachments/acog.mdl", null, true, false));
        SourceModelDescriptor batWeapon = new SourceModelDescriptor("bat/c_battlebat", "c_battlebat", "[TFA]Baseball Bat", false);
        assertEquals(EntryKind.WEAPON, ModelTreeBuilder.classifyDescriptorKind(
                batWeapon, "models/weapons/c_battlebat.mdl", null, true, false));
    }

    @Test
    void loadsRealTfaBaseballBatAddonWithBothWoodAndMetalVariants() throws IOException {
        Path directGma = resolveOptionalAsset("gmodmodels.test.tfaBatGma", "GMODMODELS_TEST_TFA_BAT_GMA");
        Path batZip = resolveOptionalAsset("gmodmodels.test.tfaBatZip", "GMODMODELS_TEST_TFA_BAT_ZIP");
        Path tfaZip = resolveOptionalAsset("gmodmodels.test.tfaBaseZip", "GMODMODELS_TEST_TFA_BASE_ZIP");
        Assumptions.assumeTrue(directGma != null || batZip != null,
                "Real [TFA]Baseball Bat addon not present locally");

        Path modelsDir = tempDir.resolve("real_tfa");
        Files.createDirectories(modelsDir);
        if (directGma != null) {
            Files.copy(directGma, modelsDir.resolve("[TFA]Baseball Bat.gma"), StandardCopyOption.REPLACE_EXISTING);
        } else {
            extractSingleGmaFromZip(batZip, modelsDir.resolve("[TFA]Baseball Bat.gma"));
        }
        if (tfaZip != null) {
            extractSingleGmaFromZip(tfaZip, modelsDir.resolve("TFA Base.gma"));
        }

        SourceVfs vfs = new SourceVfs(modelsDir, false);
        SourceModelManager manager = new SourceModelManager(vfs);

        SourceVfs.ModelEntry cBat = vfs.findModel("models/weapons/c_battlebat.mdl");
        SourceVfs.ModelEntry wWood = vfs.findModel("models/weapons/tfa_nmrih/w_bat.mdl");
        SourceVfs.ModelEntry wMetal = vfs.findModel("models/weapons/tfa_nmrih/w_me_bat_metal.mdl");
        assertNotNull(cBat);
        assertNotNull(wWood);
        assertNotNull(wMetal);

        LoadedSourceModel vm = manager.getOrLoad(cBat.descriptor().modelId());
        LoadedSourceModel wmWood = manager.getOrLoad(wWood.descriptor().modelId());
        LoadedSourceModel wmMetal = manager.getOrLoad(wMetal.descriptor().modelId());
        assertNotNull(vm);
        assertNotNull(wmWood);
        assertNotNull(wmMetal);
        assertFalse(vm.bones().isEmpty());
        assertEquals(17, vm.sequences().size());

        // Metal Bat variant
        GModWeaponConfig metalCfg = WeaponClassifier.buildDefaultConfig(manager, wMetal.descriptor().modelId(), null);
        assertEquals(cBat.descriptor().modelId(), metalCfg.modelId());
        assertEquals(wMetal.descriptor().modelId(), metalCfg.worldModelId());
        assertEquals(WeaponCategory.MELEE, metalCfg.category());

        WeaponLuaHints metalHints = manager.getWeaponLuaHints(metalCfg.modelId(), metalCfg.worldModelId());
        assertNotNull(metalHints);
        assertEquals("Metal Baseball Bat", metalHints.printName());
        assertTrue(metalHints.tfa().isTfa());
        assertTrue(metalHints.tfa().isMeleeFlag());
        assertNotNull(metalHints.tfa().findBoneMod("melee"));
        assertEquals(1, metalHints.tfa().renderableVElements().size());

        // Wood Bat variant
        GModWeaponConfig woodCfg = WeaponClassifier.buildDefaultConfig(manager, wWood.descriptor().modelId(), null);
        assertEquals(cBat.descriptor().modelId(), woodCfg.modelId());
        assertEquals(wWood.descriptor().modelId(), woodCfg.worldModelId());
        assertEquals(WeaponCategory.MELEE, woodCfg.category());

        WeaponLuaHints woodHints = manager.getWeaponLuaHints(woodCfg.modelId(), woodCfg.worldModelId());
        assertNotNull(woodHints);
        assertEquals("Baseball Bat", woodHints.printName());
        assertTrue(woodHints.tfa().renderableVElements().isEmpty());

        // Soundscripts & WAV readability
        List<String> equip = WeaponClassifier.resolveSoundPaths(manager, metalCfg.modelId(), metalCfg.worldModelId(), "BattleBat_Equip");
        assertEquals(List.of("sound/weapons/bat/sfx_bat_equip.wav"), equip);
        assertNotNull(manager.readAssetBytes(metalCfg.modelId(), equip.get(0)));

        List<String> whooshAlt = WeaponClassifier.resolveSoundPaths(manager, metalCfg.modelId(), metalCfg.worldModelId(), "BattleBat_Whoosh_Alt");
        assertFalse(whooshAlt.isEmpty());
        assertNotNull(manager.readAssetBytes(metalCfg.modelId(), whooshAlt.get(0)));

        // Animation map assigns all 17 c_battlebat sequences cleanly
        WeaponAnimationMap animMap = manager.getWeaponAnimationMap(metalCfg.modelId());
        assertNotNull(animMap);
        assertEquals(17, animMap.sequenceCount());
        assertTrue(animMap.hasSlot(WeaponAnimSlot.IDLE));
        assertTrue(animMap.hasSlot(WeaponAnimSlot.DRAW));
        assertTrue(animMap.hasSlot(WeaponAnimSlot.HOLSTER));
        assertTrue(animMap.hasSlot(WeaponAnimSlot.PRIMARY_ATTACK));
        assertTrue(animMap.hasSlot(WeaponAnimSlot.SECONDARY_ATTACK));
        assertTrue(animMap.hasSlot(WeaponAnimSlot.LUNGE_START));
        assertTrue(animMap.hasSlot(WeaponAnimSlot.LUNGE));
        assertTrue(animMap.hasSlot(WeaponAnimSlot.RUN_LOOP));

        // TFA Base attachments stay out of WEAPON filter in catalog when TFA Base is mounted
        if (vfs.findModel("models/wystan/attachments/acog.mdl") != null) {
            List<ModelTreeBuilder.CatalogItem> items = ModelTreeBuilder.buildCatalogItems(
                    manager, manager.listModels(), List.of());
            boolean acogAsModel = items.stream()
                    .filter(it -> it.id().toLowerCase().contains("acog"))
                    .allMatch(it -> it.kind() == EntryKind.MODEL);
            assertTrue(acogAsModel, "TFA Base attachments must classify as MODEL, not WEAPON");
        }

        // Third-person c_arms leaf-proxy retargeting: c_battlebat must dynamically move BOTH hands & bat
        assertTrue(WeaponArmRetargeter.hasRetargetableArms(vm),
                "c_battlebat leaf-proxy c_arms rig must be retargetable");
        assertFalse(WeaponArmRetargeter.hasBakedArmMeshes(vm));

        LoadedSourceModel player = manager.getOrLoad("builtin:gmod_test_dummy");
        assertNotNull(player);
        EntityAnimInput dummyInput = new EntityAnimInput(
                0f, 0f, 0f, 0f, 0f, 0f, 0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0f,
                ModelAppearanceConfig.DEFAULT.withModelId(player.modelId())
        );
        SkeletonSolver.SolvedSkeleton solved = SkeletonSolver.solve(player, dummyInput, null, null);
        ModelPoseResult basePose = new ModelPoseResult(solved.skinningMatrices(), solved.worldBoneMatrices(), java.util.Map.of());

        WeaponAnimPlaybackState pb = new WeaponAnimPlaybackState();
        pb.bind(vm, manager.getMetadata(vm.modelId()), metalHints.tfa());
        pb.playSequence("idle", false);
        for (int i = 0; i < 6; i++) {
            pb.advance(vm, manager.getMetadata(vm.modelId()), 0.05f, false, false, false, true, false);
        }
        WeaponAnimPlaybackState.SourcePose idleSrc = pb.evaluateSourcePose(vm);

        pb.playSequence("swing1", false);
        for (int i = 0; i < 10; i++) {
            pb.advance(vm, manager.getMetadata(vm.modelId()), 0.05f, false, false, false, true, false);
        }
        WeaponAnimPlaybackState.SourcePose swingSrc = pb.evaluateSourcePose(vm);

        ModelPoseResult idlePose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, vm, idleSrc, true, true, 0f, 0f, player.recommendedScale());
        ModelPoseResult swingPose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, vm, swingSrc, true, true, 0f, 0f, player.recommendedScale());

        ValveBipedMapper.MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(player.bones());
        int rHand = pRig.indexOf(ValveBipedMapper.ValveBipedBone.R_HAND);
        int lHand = pRig.indexOf(ValveBipedMapper.ValveBipedBone.L_HAND);
        float rDist = idlePose.worldBoneMatrices()[rHand].getTranslation(new Vector3f())
                .distance(swingPose.worldBoneMatrices()[rHand].getTranslation(new Vector3f()));
        float lDist = idlePose.worldBoneMatrices()[lHand].getTranslation(new Vector3f())
                .distance(swingPose.worldBoneMatrices()[lHand].getTranslation(new Vector3f()));
        assertTrue(rDist > 0.05f, "c_battlebat swing1 must visibly move right hand in 3rd person: " + rDist);
        assertTrue(lDist > 0.05f, "c_battlebat swing1 must visibly move left hand in 3rd person: " + lDist);

        ModelPoseResult wpIdle = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                vm, idleSrc, player, idlePose, true, 0f, 0f, 1.0f, player.recommendedScale());
        ModelPoseResult wpSwing = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                vm, swingSrc, player, swingPose, true, 0f, 0f, 1.0f, player.recommendedScale());
        assertNotNull(wpIdle);
        assertNotNull(wpSwing);
    }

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

    private static void extractSingleGmaFromZip(Path zipPath, Path destGma) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            ZipEntry entry = zip.entries().nextElement();
            try (InputStream in = zip.getInputStream(entry)) {
                Files.copy(in, destGma, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void copyBuiltInDummyMdl(Path addonDir, String virtualStem) throws IOException {
        Map<String, byte[]> files = BuiltinTestModelGenerator.generateBundle();
        for (String ext : new String[]{".mdl", ".vvd", ".dx90.vtx"}) {
            byte[] data = files.get("models/builtin/gmod_test_dummy" + ext);
            assertNotNull(data, "Missing builtin test file ext " + ext);
            writeBytes(addonDir.resolve(virtualStem + ext), data);
        }
    }

    private static void writeLua(Path addonDir, String relPath, String content) throws IOException {
        writeBytes(addonDir.resolve(relPath), content.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(Path dest, byte[] bytes) throws IOException {
        Files.createDirectories(dest.getParent());
        Files.write(dest, bytes);
    }
}
