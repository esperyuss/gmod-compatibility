package com.gmodmodels.animation;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.api.WeaponCategory;
import com.gmodmodels.common.weapon.WeaponAnimationMap;
import com.gmodmodels.common.weapon.WeaponClassifier;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.gma.WorkshopGmaImporter;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WeaponAnimPlaybackStateTest {
    private static Path resolveRealDh2Gma() {
        for (String raw : new String[]{
                System.getProperty("gmodmodels.test.dh2Gma"),
                System.getenv("GMODMODELS_TEST_DH2_GMA")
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

    @TempDir
    Path tempDir;

    @Test
    void drivesTransitionsVariantCyclingEventsAndViewmodelBasis() {
        List<SourceSequence> seqs = List.of(
                makeSeq("draw", 30f, 16, false, 0f, 5f),
                makeSeq("idle", 30f, 31, true, 5f, 5f),
                makeSeq("walk", 30f, 21, true, 6f, 6f),
                makeSeq("attack1", 60f, 31, false, 10f, 20f),
                makeSeq("attack2", 60f, 31, false, 12f, 22f),
                makeSeq("block_start", 60f, 16, false, 7f, 8f),
                makeSeq("block_loop", 30f, 31, true, 8f, 8f),
                makeSeq("block1", 30f, 11, false, 8.5f, 8f),
                makeSeq("block_end", 60f, 16, false, 8f, 5f)
        );
        List<SourceSequenceMeta> metas = List.of(
                new SourceSequenceMeta("draw", "ACT_VM_DRAW", -1, 1, 0, 0.2f, 0.2f, false, false,
                        List.of(new SourceSequenceEvent(1, 0.05f, 5004, 0, "Blade.Draw"))),
                new SourceSequenceMeta("attack1", "ACT_VM_MISSCENTER", -1, 1, 0x02, 0f, 0.2f, true, false, List.of()),
                new SourceSequenceMeta("attack2", "ACT_VM_MISSCENTER", -1, 1, 0x02, 0f, 0.2f, true, false, List.of()),
                new SourceSequenceMeta("block_start", "", -1, 0, 0, 0.2f, 0.2f, false, false,
                        List.of(new SourceSequenceEvent(1, 0.1f, 5004, 0, "Blade.BlockStart")))
        );
        SourceBone root = new SourceBone(0, "root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        LoadedSourceModel model = new LoadedSourceModel(
                "test/sword", "Sword", List.of(root), List.of(), List.of(), new int[0][],
                List.of(), seqs, List.of(), 0.025f, 0.0f, new Vector3f(), new Vector3f(), new Vector3f()
        );
        SourceModelMetadata meta = SourceModelMetadata.create("crowbar", "", "models/weapons/sword.mdl", new Vector3f(), new Vector3f(), metas);

        WeaponAnimPlaybackState state = new WeaponAnimPlaybackState();
        state.bind(model, meta);
        assertEquals("idle", state.currentSequence());

        // Trigger draw and verify event fires during playback, then settles into idle
        assertTrue(state.triggerDraw(false));
        assertEquals("draw", state.currentSequence());
        List<SourceSequenceEvent> drawEvents = state.advance(model, meta, 0.10f, false, false, false, true, false);
        assertEquals(1, drawEvents.size());
        assertEquals("Blade.Draw", drawEvents.get(0).options());

        // Finish draw (0.50s total)
        state.advance(model, meta, 0.45f, false, false, false, true, false);
        assertEquals("idle", state.currentSequence());

        // Variant round-robin cycling across attack1 -> attack2 -> attack1
        assertTrue(state.triggerPrimaryAttack(false));
        assertEquals("attack1", state.currentSequence());
        assertTrue(state.triggerPrimaryAttack(false));
        assertEquals("attack2", state.currentSequence());
        assertTrue(state.triggerPrimaryAttack(false));
        assertEquals("attack1", state.currentSequence());
        // Complete attack1 (0.50s)
        state.advance(model, meta, 0.55f, false, false, false, true, false);
        assertEquals("idle", state.currentSequence());

        // Block start -> block loop -> block hit -> block loop -> block end -> idle
        List<SourceSequenceEvent> blkEv = state.advance(model, meta, 0.05f, false, false, false, true, true);
        assertEquals("block_start", state.currentSequence());
        assertEquals(1, blkEv.size());
        assertEquals("Blade.BlockStart", blkEv.get(0).options());

        state.advance(model, meta, 0.30f, false, false, false, true, true);
        assertEquals("block_loop", state.currentSequence());

        assertTrue(state.triggerBlockHit());
        assertEquals("block1", state.currentSequence());
        state.advance(model, meta, 0.40f, false, false, false, true, true);
        assertEquals("block_loop", state.currentSequence());

        state.advance(model, meta, 0.05f, false, false, false, true, false);
        assertEquals("block_end", state.currentSequence());
        state.advance(model, meta, 0.30f, false, false, false, true, false);
        assertEquals("idle", state.currentSequence());

        // Cycle through ALL 9 sequences
        Set<String> visited = new LinkedHashSet<>();
        for (int i = 0; i < seqs.size(); i++) {
            visited.add(state.cycleNextSequence());
        }
        assertEquals(seqs.size(), visited.size());

        // Verify explicit viewmodel Source->Camera basis: Source (+10, 0, 0) -> MC camera (0, 0, -0.254)
        Matrix4f vmBasis = WeaponAnimPlaybackState.computeViewmodelBasis(1.0f);
        Vector3f camFwd = vmBasis.transformPosition(new Vector3f(10.0f, 0.0f, 0.0f));
        assertEquals(0.0f, camFwd.x, 1e-4f);
        assertEquals(0.0f, camFwd.y, 1e-4f);
        assertEquals(-0.254f, camFwd.z, 1e-4f);

        ModelPoseResult pose = state.evaluatePose(model, 1.0f, true);
        assertEquals(1, pose.worldBoneMatrices().length);
        assertEquals(1, pose.skinningMatrices().length);
    }

    @Test
    void loopingSequenceWrapsSeamlesslyAtFrameCountMinusOne() {
        // 5-frame Source-style looping sequence where frame[4] == frame[0] (duration = 4 / 10fps = 0.4s)
        SourceBone root = new SourceBone(0, "root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        List<SourceBoneKeyframe> frames = List.of(
                new SourceBoneKeyframe(Map.of(0, new Vector3f(0, 0, 0)), Map.of(0, new Quaternionf())),
                new SourceBoneKeyframe(Map.of(0, new Vector3f(10, 0, 0)), Map.of(0, new Quaternionf())),
                new SourceBoneKeyframe(Map.of(0, new Vector3f(20, 0, 0)), Map.of(0, new Quaternionf())),
                new SourceBoneKeyframe(Map.of(0, new Vector3f(10, 0, 0)), Map.of(0, new Quaternionf())),
                new SourceBoneKeyframe(Map.of(0, new Vector3f(0, 0, 0)), Map.of(0, new Quaternionf()))
        );
        SourceSequence seq = new SourceSequence("loop_seam", 10.0f, SourceSequence.STUDIO_LOOPING, frames);
        LoadedSourceModel model = new LoadedSourceModel(
                "test/seam", "Seam", List.of(root), List.of(), List.of(), new int[0][],
                List.of(), List.of(seq), List.of(), 1.0f, 0.0f, new Vector3f(), new Vector3f(), new Vector3f()
        );
        Vector3f[] pos = MdlSequencePlayer.allocateBindPositions(model);
        Quaternionf[] rot = MdlSequencePlayer.allocateBindRotations(model);

        // At t = 0.45s (1 full period 0.4s + 0.05s = frame 0.5) -> must be x=5.0, NOT stuck at x=0!
        assertTrue(MdlSequencePlayer.sample(model, seq, 0.45f, pos, rot));
        assertEquals(5.0f, pos[0].x, 1e-4f);
    }

    @Test
    void realDishonored2GmaEndToEndIntegration() throws IOException {
        Path realDh2Gma = resolveRealDh2Gma();
        Assumptions.assumeTrue(realDh2Gma != null && Files.isRegularFile(realDh2Gma),
                "Skipping real GMA integration test (local Workshop GMA not present)");

        Path modelsDir = tempDir.resolve("gmod_models");

        // 1. Scan & import directly from single .gma file AND verify directory scan works too
        assertEquals(1, WorkshopGmaImporter.scanWorkshop(realDh2Gma, modelsDir).size());
        assertTrue(WorkshopGmaImporter.scanWorkshop(realDh2Gma.getParent(), modelsDir).size() >= 1);
        WorkshopGmaImporter.ImportResult imp = WorkshopGmaImporter.importSingleGma(realDh2Gma, modelsDir);
        assertNull(imp.errorMessage());
        assertEquals(1, imp.copiedCount());

        // 2. Load via SourceVfs + SourceModelManager
        SourceVfs vfs = new SourceVfs(modelsDir, false);
        SourceModelManager manager = new SourceModelManager(vfs);

        String vmId = manager.listModels().stream()
                .filter(d -> !d.builtin() && d.modelId().endsWith("/dh2_sword"))
                .map(d -> d.modelId())
                .findFirst()
                .orElse(null);
        String wmId = manager.listModels().stream()
                .filter(d -> !d.builtin() && d.modelId().endsWith("/w_dh2_sword"))
                .map(d -> d.modelId())
                .findFirst()
                .orElse(null);
        assertNotNull(vmId, "Viewmodel dh2_sword must be discovered");
        assertNotNull(wmId, "Worldmodel w_dh2_sword must be discovered");

        LoadedSourceModel vm = manager.getOrLoad(vmId);
        LoadedSourceModel wm = manager.getOrLoad(wmId);
        assertNotNull(vm);
        assertNotNull(wm);
        assertEquals(29, vm.sequences().size());
        assertEquals(53, vm.bones().size());
        assertEquals(1, wm.bones().size());

        // 3. Verify GMA header + Lua hints + MDL metadata
        SourceVfs.GmaHeaderInfo gmaHeader = vfs.getGmaHeaderForPath(vmId);
        assertNotNull(gmaHeader);
        assertEquals("weapon", gmaHeader.addonType());

        WeaponLuaHints luaHints = manager.getWeaponLuaHints(vmId);
        assertNotNull(luaHints);
        assertEquals("DH2 Folding Blade", luaHints.printName());
        assertEquals("knife", luaHints.holdType());
        assertEquals(9, luaHints.soundScripts().size());

        SourceModelMetadata vmMeta = manager.getMetadata(vmId);
        SourceModelMetadata wmMeta = manager.getMetadata(wmId);
        assertNotNull(vmMeta);
        assertNotNull(wmMeta);
        assertEquals("crowbar", wmMeta.surfaceProp());
        assertEquals(29, vmMeta.sequences().size());
        assertTrue(vmMeta.isSnap("dh2_attack1"));
        assertEquals("ACT_VM_MISSCENTER", vmMeta.findSequenceMeta("dh2_attack1").activityName());
        assertEquals("ACT_VM_HOLSTER", vmMeta.findSequenceMeta("dh2_holster").activityName());

        // 4. Verify classification, pairing, and default config
        assertEquals(WeaponCategory.MELEE, WeaponClassifier.classify(manager, vmId).category());
        assertEquals(WeaponCategory.MELEE, WeaponClassifier.classify(manager, wmId).category());
        assertEquals(wmId, WeaponClassifier.pairWorldModel(manager, vmId));
        assertEquals(vmId, WeaponClassifier.pairViewModel(manager, wmId));

        GModWeaponConfig defaultCfg = WeaponClassifier.buildDefaultConfig(manager, wmId, null);
        assertEquals(vmId, defaultCfg.modelId());
        assertEquals(wmId, defaultCfg.worldModelId());
        assertEquals(WeaponCategory.MELEE, defaultCfg.category());

        // 5. Verify ALL 29 sequences map cleanly, advance cleanly, and every ev=5004 resolves to real WAV bytes!
        WeaponAnimationMap animMap = manager.getWeaponAnimationMap(vmId);
        assertNotNull(animMap);
        assertEquals(29, animMap.sequenceCount());
        assertTrue(animMap.getVariants(WeaponAnimSlot.CUSTOM).isEmpty());
        assertEquals(4, animMap.getVariants(WeaponAnimSlot.PRIMARY_ATTACK).size());
        assertEquals(2, animMap.getVariants(WeaponAnimSlot.CROUCH_ATTACK).size());
        assertEquals(2, animMap.getVariants(WeaponAnimSlot.BLOCK_HIT).size());

        int totalSoundEventsResolved = 0;
        WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
        playback.bind(vm, vmMeta);
        for (String seqName : animMap.allSequences()) {
            assertTrue(playback.playSequence(seqName, false));
            SourceSequence seq = vm.findSequence(seqName);
            assertNotNull(seq);
            float dur = Math.max(0.05f, seq.durationSeconds());
            List<SourceSequenceEvent> fired = new ArrayList<>();
            int steps = 10;
            for (int s = 0; s < steps; s++) {
                fired.addAll(playback.advance(vm, vmMeta, dur / steps, false, false, false, true, false));
                ModelPoseResult pose = playback.evaluatePose(vm, 1.0f, true);
                assertEquals(53, pose.skinningMatrices().length);
                Vector3f tip = pose.worldBoneMatrices()[52].getTranslation(new Vector3f());
                assertTrue(Float.isFinite(tip.x) && Float.isFinite(tip.y) && Float.isFinite(tip.z));
            }
            for (SourceSequenceEvent ev : fired) {
                if (ev.isSoundEvent()) {
                    List<String> wavs = WeaponClassifier.resolveSoundPaths(manager, vmId, ev.options());
                    assertFalse(wavs.isEmpty(), "Expected sound paths for event " + ev.options() + " in " + seqName);
                    for (String wav : wavs) {
                        byte[] wavBytes = manager.readAssetBytes(vmId, wav);
                        assertNotNull(wavBytes, "Missing WAV bytes for " + wav);
                        assertTrue(wavBytes.length > 44 && wavBytes[0] == 'R' && wavBytes[1] == 'I');
                    }
                    totalSoundEventsResolved++;
                }
            }
        }
        assertEquals(10, totalSoundEventsResolved, "All 10 ev=5004 sound events in dh2_sword.mdl must fire & resolve");

        // 6. Verify loop continuity on dh2_idle (t=0 vs t=durationSeconds vs t=durationSeconds+0.05)
        SourceSequence idle = vm.findSequence("dh2_idle");
        assertNotNull(idle);
        Vector3f[] pStart = MdlSequencePlayer.allocateBindPositions(vm);
        Quaternionf[] rStart = MdlSequencePlayer.allocateBindRotations(vm);
        Vector3f[] pWrap = MdlSequencePlayer.allocateBindPositions(vm);
        Quaternionf[] rWrap = MdlSequencePlayer.allocateBindRotations(vm);
        MdlSequencePlayer.sample(vm, idle, 0.05f, true, pStart, rStart);
        MdlSequencePlayer.sample(vm, idle, idle.durationSeconds() + 0.05f, true, pWrap, rWrap);
        for (int b = 0; b < vm.bones().size(); b++) {
            assertEquals(pStart[b].x, pWrap[b].x, 1e-4f);
            assertEquals(pStart[b].y, pWrap[b].y, 1e-4f);
            assertEquals(pStart[b].z, pWrap[b].z, 1e-4f);
        }

        // 7. Verify worldmodel bind pose helper
        ModelPoseResult wmPose = WeaponAnimPlaybackState.evaluateWorldBindPose(wm, 1.0f);
        assertEquals(1, wmPose.skinningMatrices().length);
    }

    private static SourceSequence makeSeq(String name, float fps, int numFrames, boolean loop, float xStart, float xEnd) {
        List<SourceBoneKeyframe> frames = new ArrayList<>(numFrames);
        for (int i = 0; i < numFrames; i++) {
            float t = numFrames > 1 ? (float) i / (numFrames - 1) : 0.0f;
            float x = xStart + (xEnd - xStart) * t;
            frames.add(new SourceBoneKeyframe(Map.of(0, new Vector3f(x, 0f, 0f)), Map.of(0, new Quaternionf())));
        }
        return new SourceSequence(name, fps, loop ? SourceSequence.STUDIO_LOOPING : 0, frames);
    }
}
