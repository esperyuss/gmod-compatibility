package com.gmodmodels.common.weapon;

import com.gmodmodels.animation.WeaponArmRetargeter;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponCategory;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.gma.WorkshopGmaImporter;
import com.gmodmodels.source.mdl.MdlParser;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WeaponClassifierTest {
    @TempDir
    Path tempDir;

    @Test
    void luaParserHandlesCommentsSoundScriptsAndMeleeFireBulletsTrap() {
        String lua = """
                -- Comment with fake SWEP.HoldType = "ar2"
                --[[ Block comment
                SWEP.Primary.ClipSize = 30
                ]]
                SWEP.PrintName = "DH2 Folding Blade"
                SWEP.ViewModel = "models/weapons/dh2_sword.mdl"
                SWEP.WorldModel = "models/weapons/w_dh2_sword.mdl"
                SWEP.ViewModelFOV = 80
                SWEP.UseHands = true
                SWEP.Primary.ClipSize = -1
                SWEP.Primary.Ammo = "none"
                SWEP.HitDistance = 100
                function SWEP:Initialize()
                    self:SetHoldType("knife")
                end
                function SWEP:DealDamage()
                    tr = util.TraceHull({})
                    bullet.DamageType = DMG_CLUB
                    self.Owner:FireBullets(bullet, false)
                    self.Owner:EmitSound("dh2_swing1.wav")
                end
                sound.Add({
                    name = "DH2_Blade.Equip",
                    pitch = {95, 105},
                    sound = {
                        "dh2_draw_1.wav",
                        "dh2_draw_2.wav"
                    }
                })
                """;
        WeaponLuaHints hints = WeaponLuaHints.parse("lua/weapons/dishonored2_sword.lua", lua);
        assertTrue(hints.isPresent());
        assertEquals("DH2 Folding Blade", hints.printName());
        assertEquals("models/weapons/dh2_sword.mdl", hints.viewModel());
        assertEquals("models/weapons/w_dh2_sword.mdl", hints.worldModel());
        assertEquals(80.0f, hints.viewModelFov(), 1e-4f);
        assertTrue(hints.useHands());
        assertEquals("knife", hints.holdType());
        assertEquals(-1, hints.primaryClipSize());
        assertEquals("none", hints.primaryAmmo());
        assertEquals(100.0f, hints.hitDistance(), 1e-4f);
        assertTrue(hints.usesMeleeDamageType());
        assertTrue(hints.usesTraceHull());
        assertTrue(hints.usesFireBullets());
        assertEquals(List.of("dh2_draw_1.wav", "dh2_draw_2.wav"), hints.resolveSoundScript("dh2_blade.equip"));
        assertTrue(hints.emittedSounds().contains("dh2_swing1.wav"));

        // Must classify MELEE despite FireBullets!
        LoadedSourceModel sword = modelWith(
                "addon/weapons/dh2_sword",
                List.of(bone(0, "ValveBiped.Bip01_R_Hand"), bone(1, "rotBlade_jnt"), bone(2, "blade2_1_jnt")),
                List.of(),
                List.of(new SourceSequence("dh2_attack1", 60f, 0, List.of()), new SourceSequence("dh2_block_loop", 30f, 1, List.of()))
        );
        SourceModelMetadata meta = SourceModelMetadata.create(
                "crowbar", "", "models/weapons/dh2_sword.mdl", new Vector3f(-1, -1, -6), new Vector3f(1, 1, 22),
                List.of(new SourceSequenceMeta("dh2_attack1", "ACT_VM_MISSCENTER", -1, 1, 0x02, 0f, 0.2f, true, false, List.of()))
        );
        WeaponClassifier.ClassificationResult result = WeaponClassifier.classify(sword, meta, hints, null);
        assertEquals(WeaponCategory.MELEE, result.category());
        assertTrue(result.meleeScore() > result.rangedScore());
        assertTrue(result.reasons().stream().noneMatch(r -> r.contains("fireBullets")));
    }

    @Test
    void classifiesRangedWeaponsAndDefaultsTiesToMelee() {
        LoadedSourceModel rifle = modelWith(
                "addon/weapons/c_ak47",
                List.of(bone(0, "ValveBiped.Bip01_R_Hand"), bone(1, "v_weapon.ak47_bolt"), bone(2, "v_weapon.ak47_mag"), bone(3, "trigger")),
                List.of(new SourceAttachment("muzzle", 1, new Matrix4f()), new SourceAttachment("eject", 1, new Matrix4f())),
                List.of(
                        new SourceSequence("idle", 30f, 1, List.of()),
                        new SourceSequence("fire1", 30f, 0, List.of()),
                        new SourceSequence("reload", 30f, 0, List.of())
                )
        );
        SourceModelMetadata meta = SourceModelMetadata.create(
                "weapon", "", "models/weapons/c_ak47.mdl", new Vector3f(), new Vector3f(),
                List.of(
                        new SourceSequenceMeta("fire1", "ACT_VM_PRIMARYATTACK", -1, 1, 0, 0f, 0.2f, false, false,
                                List.of(new SourceSequenceEvent(0, 0f, SourceSequenceEvent.EVENT_MUZZLEFLASH0, 0, "1"))),
                        new SourceSequenceMeta("reload", "ACT_VM_RELOAD", -1, 1, 0, 0.2f, 0.2f, false, false, List.of())
                )
        );
        WeaponClassifier.ClassificationResult ranged = WeaponClassifier.classify(rifle, meta, null, null);
        assertEquals(WeaponCategory.RANGED, ranged.category());
        assertTrue(ranged.rangedScore() > ranged.meleeScore());

        // Pure tie (no signals) defaults cleanly to MELEE
        LoadedSourceModel generic = modelWith("addon/props/box", List.of(bone(0, "root")), List.of(), List.of());
        WeaponClassifier.ClassificationResult tie = WeaponClassifier.classify(generic, SourceModelMetadata.EMPTY, null, null);
        assertEquals(WeaponCategory.MELEE, tie.category());
    }

    @Test
    void workshopImporterHandlesDirectGmaFileAndSingleAddonFolder() throws IOException {
        Path addonDir = tempDir.resolve("4000").resolve("3787118085");
        Path targetDir = tempDir.resolve("gmod_models");
        Files.createDirectories(addonDir);
        Path gmaFile = addonDir.resolve("3787118085_via_crowbar.gma");
        byte[] payload = "GMAD_TEST_BYTES".getBytes(StandardCharsets.UTF_8);
        Files.write(gmaFile, payload);

        // 1. Direct .gma file path
        List<WorkshopGmaImporter.DiscoveredWorkshopGma> directScan = WorkshopGmaImporter.scanWorkshop(gmaFile, targetDir);
        assertEquals(1, directScan.size());
        assertEquals("3787118085_via_crowbar.gma", directScan.get(0).targetFileName());
        assertEquals("3787118085", directScan.get(0).subfolderName());

        WorkshopGmaImporter.ImportResult directImport = WorkshopGmaImporter.importSingleGma(gmaFile, targetDir);
        assertNull(directImport.errorMessage());
        assertEquals(1, directImport.copiedCount());
        assertTrue(Files.isRegularFile(targetDir.resolve("3787118085_via_crowbar.gma")));
        assertTrue(Files.isRegularFile(gmaFile), "Original file must remain untouched");

        // 2. Single Workshop addon directory containing .gma directly
        Path targetDir2 = tempDir.resolve("gmod_models_2");
        List<WorkshopGmaImporter.DiscoveredWorkshopGma> singleDirScan = WorkshopGmaImporter.scanWorkshop(addonDir, targetDir2);
        assertEquals(1, singleDirScan.size());
        assertEquals("3787118085.gma", singleDirScan.get(0).targetFileName());

        WorkshopGmaImporter.ImportResult singleDirImport = WorkshopGmaImporter.importFromWorkshop(addonDir, targetDir2);
        assertNull(singleDirImport.errorMessage());
        assertEquals(1, singleDirImport.copiedCount());
        assertArrayEquals(payload, Files.readAllBytes(targetDir2.resolve("3787118085.gma")));
    }

    @Test
    void mdlParserDecodesFrameAnimWithCorrectPosRotBitflags() throws IOException {
        // Build a minimal v49 MDL with 1 bone and 1 STUDIO_FRAMEANIM sequence using:
        // boneFlags = STUDIO_FRAME_RAWROT (0x02) | STUDIO_FRAME_FULLANIMPOS (0x10)
        // Constants: 1x Quaternion48 (6B) for identity (0, 0, 0, +1 -> rawX=32768, rawY=32768, rawZ=16384)
        // Frame 0: Vector3 (12B) = (1.5, -2.25, 4.0)
        // Frame 1: Vector3 (12B) = (3.5, 0.75, 8.0)
        byte[] bytes = new byte[2048];
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, MdlParser.MDL_MAGIC);
        buf.putInt(4, 49);
        buf.putInt(76, bytes.length);

        int boneOff = 416;
        buf.putInt(156, 1); // numBones
        buf.putInt(160, boneOff);
        int boneNameOff = boneOff + 216;
        writeCString(bytes, boneNameOff, "weapon_root");
        buf.putInt(boneOff, boneNameOff - boneOff);
        buf.putInt(boneOff + 4, -1);
        buf.putFloat(boneOff + 56, 1.0f); // restQuat.w = 1

        int animDescOff = 700;
        buf.putInt(180, 1); // numLocalAnim
        buf.putInt(184, animDescOff);
        int animNameOff = animDescOff + 100;
        writeCString(bytes, animNameOff, "@frame_test");
        buf.putInt(animDescOff + 4, animNameOff - animDescOff);
        buf.putFloat(animDescOff + 8, 30.0f);
        buf.putInt(animDescOff + 12, 0x0040); // STUDIO_FRAMEANIM
        buf.putInt(animDescOff + 16, 2); // numFrames = 2
        buf.putInt(animDescOff + 52, 0); // animBlock = 0
        int frameAnimOff = 840;
        buf.putInt(animDescOff + 56, frameAnimOff - animDescOff);

        // mstudio_frame_anim_t at frameAnimOff (24 bytes header + 1 byte boneFlags)
        int constsOff = 32; // relative to frameAnimOff
        int framesOff = 48; // relative to frameAnimOff
        buf.putInt(frameAnimOff, constsOff);
        buf.putInt(frameAnimOff + 4, framesOff);
        buf.putInt(frameAnimOff + 8, 12); // frameLength = 12 bytes (1x Vec3)
        bytes[frameAnimOff + 24] = (byte) (0x02 | 0x10); // RAWROT | FULLANIMPOS

        // Constants: Quaternion48 identity (0, 0, 0, +1)
        int cAbs = frameAnimOff + constsOff;
        buf.putShort(cAbs, (short) 32768);
        buf.putShort(cAbs + 2, (short) 32768);
        buf.putShort(cAbs + 4, (short) 16384);

        // Frame 0 & Frame 1 full positions
        int fAbs = frameAnimOff + framesOff;
        buf.putFloat(fAbs, 1.5f);
        buf.putFloat(fAbs + 4, -2.25f);
        buf.putFloat(fAbs + 8, 4.0f);
        buf.putFloat(fAbs + 12, 3.5f);
        buf.putFloat(fAbs + 16, 0.75f);
        buf.putFloat(fAbs + 20, 8.0f);

        // SeqDesc at 1000
        int seqOff = 1000;
        buf.putInt(188, 1);
        buf.putInt(192, seqOff);
        int seqNameOff = 1240;
        int actNameOff = 1260;
        writeCString(bytes, seqNameOff, "fire_frameanim");
        writeCString(bytes, actNameOff, "ACT_VM_PRIMARYATTACK");
        buf.putInt(seqOff + 4, seqNameOff - seqOff);
        buf.putInt(seqOff + 8, actNameOff - seqOff);
        buf.putInt(seqOff + 12, 0x0002); // STUDIO_SNAP
        buf.putInt(seqOff + 24, 1); // numEvents
        int evOff = 1300;
        buf.putInt(seqOff + 28, evOff - seqOff);
        int blendOff = 1400;
        buf.putInt(seqOff + 60, blendOff - seqOff);
        buf.putInt(seqOff + 68, 1);
        buf.putInt(seqOff + 72, 1);
        buf.putShort(blendOff, (short) 0);

        // Event: cycle=0.5, eventId=5004, options="Test.Fire"
        buf.putFloat(evOff, 0.5f);
        buf.putInt(evOff + 4, 5004);
        buf.putInt(evOff + 8, 0);
        writeCString(bytes, evOff + 12, "Test.Fire");

        // Surfaceprop
        int spOff = 1500;
        writeCString(bytes, spOff, "crowbar");
        buf.putInt(308, spOff);

        MdlParser.ParsedMdl parsed = MdlParser.parse(bytes);
        assertEquals("crowbar", parsed.metadata().surfaceProp());
        assertEquals(1, parsed.sequences().size());
        SourceSequence seq = parsed.sequences().get(0);
        assertEquals(2, seq.frames().size());

        Vector3f p0 = seq.frames().get(0).positions().get(0);
        Vector3f p1 = seq.frames().get(1).positions().get(0);
        Quaternionf q0 = seq.frames().get(0).rotations().get(0);
        assertNotNull(p0);
        assertNotNull(p1);
        assertNotNull(q0);
        assertEquals(1.5f, p0.x, 1e-4f);
        assertEquals(-2.25f, p0.y, 1e-4f);
        assertEquals(4.0f, p0.z, 1e-4f);
        assertEquals(3.5f, p1.x, 1e-4f);
        assertEquals(0.75f, p1.y, 1e-4f);
        assertEquals(8.0f, p1.z, 1e-4f);
        assertEquals(1.0f, Math.abs(q0.w), 1e-3f);

        SourceSequenceMeta meta = parsed.metadata().findSequenceMeta("fire_frameanim");
        assertNotNull(meta);
        assertEquals("ACT_VM_PRIMARYATTACK", meta.activityName());
        assertTrue(meta.snap());
        assertEquals(1, meta.events().size());
        assertEquals(5004, meta.events().get(0).eventId());
        assertEquals("Test.Fire", meta.events().get(0).options());
    }

    @Test
    void luaParserHandlesModelWrapperForViewAndWorldModel() {
        String lua = """
                SWEP.PrintName = "Petition"
                SWEP.ViewModel = Model("models/postal/c_petition.mdl")
                SWEP.UseHands = true
                SWEP.WorldModel = Model("models/postal/clipboard.mdl")
                """;
        WeaponLuaHints hints = WeaponLuaHints.parse("lua/weapons/weapon_postalpetition/shared.lua", lua);
        assertTrue(hints.isPresent());
        assertEquals("Petition", hints.printName());
        assertEquals("models/postal/c_petition.mdl", hints.viewModel());
        assertEquals("models/postal/clipboard.mdl", hints.worldModel());
        assertTrue(hints.useHands());
    }

    @Test
    void loadsRealPostalPetitionAddonWithoutCheckerboardDummyArms() throws IOException {
        Path realGma = resolveOptionalPostalPetitionGma();
        Assumptions.assumeTrue(realGma != null, "Postal 2 Petition GMA path not provided via property/env var");

        Path stageDir = tempDir.resolve("postal_petition");
        Files.createDirectories(stageDir);
        Files.copy(realGma, stageDir.resolve(realGma.getFileName()));

        for (boolean autoMountSteam : new boolean[]{false, true}) {
            SourceVfs vfs = new SourceVfs(stageDir, autoMountSteam);
            SourceModelManager manager = new SourceModelManager(vfs);

            SourceModelDescriptor vmDesc = manager.listModels().stream()
                    .filter(d -> d.modelId().contains("c_petition"))
                    .findFirst()
                    .orElse(null);
            assertNotNull(vmDesc, "Expected c_petition in Postal 2 Petition GMA (autoMount=" + autoMountSteam + ")");

            LoadedSourceModel vm = manager.getOrLoad(vmDesc.modelId());
            assertNotNull(vm);
            assertTrue(vm.materials().size() >= 2);

            SourceMaterial dummyArmMat = vm.materials().get(0);
            SourceMaterial clipboardMat = vm.materials().get(1);
            assertTrue(dummyArmMat.isInvisible(),
                    "warp1_warp dummy arm material must be invisible (autoMount=" + autoMountSteam + ")");
            assertNotNull(clipboardMat.baseTexture(),
                    "clipboard_timb material must resolve its 1024x1024 texture");
            assertFalse(clipboardMat.isInvisible(),
                    "clipboard_timb material must remain visible");

            assertFalse(WeaponArmRetargeter.hasBakedArmMeshes(vm),
                    "Invisible dummy HEV arms must not count as baked arms");
            assertTrue(WeaponArmRetargeter.hasRetargetableArms(vm),
                    "c_petition skeleton must still retarget onto playermodel arms");

            WeaponLuaHints hints = manager.getWeaponLuaHints(vm.modelId());
            assertNotNull(hints, "WeaponLuaHints must resolve SWEP.ViewModel = Model(...)");
            assertEquals("Petition", hints.printName());
            assertEquals("models/postal/c_petition.mdl", hints.viewModel());
            assertEquals("models/postal/clipboard.mdl", hints.worldModel());
            assertTrue(hints.useHands());
        }
    }

    private static Path resolveOptionalPostalPetitionGma() {
        for (String raw : new String[]{
                System.getProperty("gmodmodels.test.postalPetitionGma"),
                System.getenv("GMODMODELS_TEST_POSTAL_PETITION_GMA")
        }) {
            if (raw != null && !raw.isBlank()) {
                Path p = Path.of(raw.trim());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    private static void writeCString(byte[] bytes, int off, String text) {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(raw, 0, bytes, off, raw.length);
        bytes[off + raw.length] = 0;
    }

    private static SourceBone bone(int idx, String name) {
        return new SourceBone(idx, name, -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
    }

    private static LoadedSourceModel modelWith(
            String id,
            List<SourceBone> bones,
            List<SourceAttachment> attachments,
            List<SourceSequence> sequences
    ) {
        return new LoadedSourceModel(
                id, id, bones, List.of(), List.of(), new int[0][],
                attachments, sequences, List.of(), 0.025f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
    }
}
