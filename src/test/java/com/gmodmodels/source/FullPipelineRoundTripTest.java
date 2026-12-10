package com.gmodmodels.source;

import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.common.physics.ModelPhysicsAnalyzer;
import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.common.physics.PhysicsShapeType;
import com.gmodmodels.source.builtin.BuiltinTestModelGenerator;
import com.gmodmodels.source.model.JiggleBoneParams;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceFlex;
import com.gmodmodels.source.model.SourceFlexVertAnim;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FullPipelineRoundTripTest {
    @TempDir
    Path tempDir;

    @Test
    void builtinModelRoundTripsAllSubsystems() {
        SourceVfs vfs = new SourceVfs(tempDir.resolve("gmod_models"));
        assertTrue(Files.isDirectory(tempDir.resolve("gmod_models")));
        assertTrue(Files.isRegularFile(tempDir.resolve("gmod_models/README.txt")));

        SourceModelManager manager = new SourceModelManager(vfs);
        List<SourceModelDescriptor> descriptors = manager.listModels();
        assertFalse(descriptors.isEmpty());
        assertEquals(SourceVfs.BUILTIN_MODEL_ID, descriptors.get(0).modelId());
        assertTrue(descriptors.get(0).builtin());

        LoadedSourceModel model = manager.getOrLoad(SourceVfs.BUILTIN_MODEL_ID);
        assertNotNull(model);
        assertEquals(24, model.bones().size());
        assertEquals(-90.0f, model.rootYawOffsetDeg(), 1e-4f);
        assertTrue(model.recommendedScale() > 0.02f && model.recommendedScale() < 0.03f);

        // Verify bind-pose identity invariant: worldBone[i] * poseToBone[i] == I
        List<Matrix4f> worldBones = new ArrayList<>(model.bones().size());
        for (int i = 0; i < model.bones().size(); i++) {
            SourceBone bone = model.bones().get(i);
            Matrix4f local = new Matrix4f().translation(bone.restPos()).rotate(bone.restQuat());
            Matrix4f world = bone.parentIndex() >= 0
                    ? new Matrix4f(worldBones.get(bone.parentIndex())).mul(local)
                    : local;
            worldBones.add(world);

            Matrix4f skinBind = new Matrix4f(world).mul(bone.poseToBone());
            assertMatrixEqualsIdentity(skinBind, bone.name());
        }

        // Verify jigglebone
        SourceBone jiggle = model.bones().stream()
                .filter(b -> b.name().equals("jiggle_antenna"))
                .findFirst()
                .orElse(null);
        assertNotNull(jiggle);
        assertNotNull(jiggle.jiggleParams());
        assertTrue(jiggle.jiggleParams().hasFlag(JiggleBoneParams.IS_FLEXIBLE));
        assertTrue(jiggle.jiggleParams().hasFlag(JiggleBoneParams.HAS_ANGLE_CONSTRAINT));
        assertTrue(jiggle.jiggleParams().hasFlag(JiggleBoneParams.HAS_LENGTH_CONSTRAINT));

        // Verify attachments
        assertNotNull(model.findAttachment("anim_attachment_RH"));
        assertNotNull(model.findAttachment("anim_attachment_LH"));
        assertNotNull(model.findAttachment("eyes"));

        // Verify bodygroups
        assertEquals(3, model.bodyParts().size());
        List<SourceMesh> defaultMeshes = model.collectActiveMeshes(Map.of());
        assertEquals(2, defaultMeshes.size());
        List<SourceMesh> fullGearMeshes = model.collectActiveMeshes(Map.of("headgear", 1, "backpack", 1));
        assertEquals(6, fullGearMeshes.size());

        // Verify skins & materials
        assertEquals(4, model.materials().size());
        assertEquals(3, model.skinFamilies().length);
        assertEquals(0, model.resolveMaterialIndex(0, 0));
        assertEquals(1, model.resolveMaterialIndex(1, 0));
        assertEquals(2, model.resolveMaterialIndex(2, 0));
        SourceMaterial playerColorMat = model.materials().get(2);
        assertTrue(playerColorMat.blendTintByBaseAlpha());
        assertTrue(playerColorMat.hasPlayerColorProxy());
        assertNotNull(playerColorMat.baseTexture());
        assertNotNull(playerColorMat.bumpMap());
        assertNotNull(playerColorMat.phongExponentTexture());
        assertNotNull(playerColorMat.lightwarpTexture());
        assertNotNull(model.materials().get(3).selfIllumMask());

        // Verify flexes & remapped mesh-local vertex indices
        assertTrue(model.flexNames().containsAll(List.of("blink", "smile", "brow_angry")));
        int totalFlexAnims = 0;
        for (SourceMesh mesh : fullGearMeshes) {
            assertTrue(mesh.vertexCount() > 0);
            assertTrue(mesh.triangleCount() > 0);
            for (SourceFlex flex : mesh.flexes()) {
                for (SourceFlexVertAnim va : flex.vertAnims()) {
                    assertTrue(va.vertexIndex() >= 0 && va.vertexIndex() < mesh.vertexCount());
                    totalFlexAnims++;
                }
            }
            // Verify CCW outward winding against vertex normals
            verifyOutwardCcwWinding(mesh);
        }
        assertTrue(totalFlexAnims > 0);

        // Verify embedded sequences
        SourceSequence idle = model.findSequence("idle");
        SourceSequence wave = model.findSequence("wave");
        assertNotNull(idle);
        assertNotNull(wave);
        assertTrue(idle.isLooping());
        assertTrue(wave.isLooping());
        assertEquals(30, idle.frames().size());
        assertEquals(30, wave.frames().size());
        assertFalse(wave.frames().get(5).rotations().isEmpty());
    }

    @Test
    void vfsScansLooseSubfolderAndGmaWhileFilteringHelperMdls() throws IOException {
        Path modelsDir = tempDir.resolve("gmod_models");
        Map<String, byte[]> bundle = BuiltinTestModelGenerator.generateBundle();

        // 1. Loose layout + helper MDLs that must be filtered out
        Path looseModels = modelsDir.resolve("models/loose_char");
        Files.createDirectories(looseModels);
        Files.write(looseModels.resolve("hero.mdl"), bundle.get("models/builtin/gmod_test_dummy.mdl"));
        Files.write(looseModels.resolve("hero.vvd"), bundle.get("models/builtin/gmod_test_dummy.vvd"));
        Files.write(looseModels.resolve("hero.dx90.vtx"), bundle.get("models/builtin/gmod_test_dummy.dx90.vtx"));
        Files.write(looseModels.resolve("hero_anm.mdl"), bundle.get("models/builtin/gmod_test_dummy.mdl"));
        Files.write(looseModels.resolve("c_arms_hero.mdl"), bundle.get("models/builtin/gmod_test_dummy.mdl"));

        // 2. Extracted addon subfolder
        Path addonModels = modelsDir.resolve("my_addon/models/custom");
        Files.createDirectories(addonModels);
        Files.write(addonModels.resolve("soldier.mdl"), bundle.get("models/builtin/gmod_test_dummy.mdl"));
        Files.write(addonModels.resolve("soldier.vvd"), bundle.get("models/builtin/gmod_test_dummy.vvd"));
        Files.write(addonModels.resolve("soldier.dx90.vtx"), bundle.get("models/builtin/gmod_test_dummy.dx90.vtx"));

        // 3. GMA archive
        Path gmaPath = modelsDir.resolve("pack_addon.gma");
        byte[] gmaBytes = GmaArchiveTest.buildGmaV3(
                1L, 2L, List.of(), "Pack Addon", "desc", "author", 1,
                Map.of(
                        "models/pack/gma_unit.mdl", bundle.get("models/builtin/gmod_test_dummy.mdl"),
                        "models/pack/gma_unit.vvd", bundle.get("models/builtin/gmod_test_dummy.vvd"),
                        "models/pack/gma_unit.dx90.vtx", bundle.get("models/builtin/gmod_test_dummy.dx90.vtx"),
                        "models/pack/helper_no_vvd.mdl", bundle.get("models/builtin/gmod_test_dummy.mdl")
                )
        );
        Files.write(gmaPath, gmaBytes);

        SourceModelManager manager = new SourceModelManager(new SourceVfs(modelsDir));
        List<SourceModelDescriptor> list = manager.listModels();

        // Expect: 4 builtins + hero + soldier + gma_unit (7 total; _anm, c_arms, and helper_no_vvd filtered out!)
        assertEquals(SourceVfs.BUILTIN_MODEL_COUNT + 3, list.size());
        assertEquals(SourceVfs.BUILTIN_MODEL_ID, list.get(0).modelId());

        for (SourceModelDescriptor desc : list) {
            assertFalse(desc.modelId().contains("_anm"));
            assertFalse(desc.modelId().contains("c_arms"));
            assertFalse(desc.modelId().contains("helper_no_vvd"));
            LoadedSourceModel loaded = manager.getOrLoad(desc.modelId());
            assertNotNull(loaded, "Failed loading " + desc.modelId());
        }

        manager.reloadAll();
        assertEquals(SourceVfs.BUILTIN_MODEL_COUNT + 3, manager.listModels().size());
    }

    @Test
    void builtinPhysicsPropsLoadWithValidWindingAndClassifyShapes() {
        SourceModelManager manager = new SourceModelManager(new SourceVfs(tempDir.resolve("gmod_models_props")));

        LoadedSourceModel dummy = manager.getOrLoad(SourceVfs.BUILTIN_MODEL_ID);
        LoadedSourceModel ball = manager.getOrLoad(SourceVfs.BUILTIN_BALL_ID);
        LoadedSourceModel dice = manager.getOrLoad(SourceVfs.BUILTIN_DICE_ID);
        LoadedSourceModel barrel = manager.getOrLoad(SourceVfs.BUILTIN_BARREL_ID);

        assertNotNull(dummy);
        assertNotNull(ball);
        assertNotNull(dice);
        assertNotNull(barrel);

        for (LoadedSourceModel prop : List.of(ball, dice, barrel)) {
            List<SourceMesh> meshes = prop.collectActiveMeshes(Map.of());
            assertFalse(meshes.isEmpty(), "Missing meshes on " + prop.modelId());
            for (SourceMesh mesh : meshes) {
                assertTrue(mesh.vertexCount() > 0);
                assertTrue(mesh.triangleCount() > 0);
                verifyOutwardCcwWinding(mesh);
            }
            assertFalse(prop.materials().isEmpty());
            assertNotNull(prop.materials().get(0).baseTexture(), "Missing texture on " + prop.modelId());
        }

        ModelPhysicsAnalyzer.clearCache();
        PhysicsShapeProfile dummyProf = ModelPhysicsAnalyzer.analyze(dummy, Map.of(), 0.0f);
        PhysicsShapeProfile ballProf = ModelPhysicsAnalyzer.analyze(ball, Map.of(), 0.0f);
        PhysicsShapeProfile diceProf = ModelPhysicsAnalyzer.analyze(dice, Map.of(), 0.0f);
        PhysicsShapeProfile barrelProf = ModelPhysicsAnalyzer.analyze(barrel, Map.of(), 0.0f);

        assertEquals(PhysicsShapeType.HUMANOID, dummyProf.shapeType());
        assertEquals(PhysicsShapeType.SPHERE, ballProf.shapeType());
        assertEquals(PhysicsShapeType.BOX, diceProf.shapeType());
        assertEquals(PhysicsShapeType.CYLINDER, barrelProf.shapeType());
    }

    @Test
    void derivesEyePositionFromHeadBoneWhenMdlEyePositionIsZero() throws IOException {
        Path modelsDir = tempDir.resolve("gmod_models_zero_eye");
        Map<String, byte[]> bundle = BuiltinTestModelGenerator.generateBundle();

        byte[] mdlZeroEye = bundle.get("models/builtin/gmod_test_dummy.mdl").clone();
        ByteBuffer buf = ByteBuffer.wrap(mdlZeroEye).order(ByteOrder.LITTLE_ENDIAN);
        buf.putFloat(80, 0.0f);
        buf.putFloat(84, 0.0f);
        buf.putFloat(88, 0.0f);

        Path targetDir = modelsDir.resolve("models/test");
        Files.createDirectories(targetDir);
        Files.write(targetDir.resolve("zero_eye.mdl"), mdlZeroEye);
        Files.write(targetDir.resolve("zero_eye.vvd"), bundle.get("models/builtin/gmod_test_dummy.vvd"));
        Files.write(targetDir.resolve("zero_eye.dx90.vtx"), bundle.get("models/builtin/gmod_test_dummy.dx90.vtx"));

        SourceModelManager manager = new SourceModelManager(new SourceVfs(modelsDir));
        LoadedSourceModel loaded = manager.getOrLoad("custom/test/zero_eye");
        assertNotNull(loaded);
        assertTrue(loaded.eyePosition().y > 1.0f, "Expected derived eyePosition.y > 1.0f, got " + loaded.eyePosition().y);
    }

    @Test
    void detectsRootYawOffsetForSfmAndValveBipedRigs() {
        // SFM/TF2 rig facing -Y in Source space (bip_hip_l at +X, bip_hip_r at -X -> rootYawOffsetDeg == 0)
        List<SourceBone> sfmMinusY = List.of(
                new SourceBone(0, "bip_pelvis", -1, new Vector3f(0.0f, 0.0f, 40.0f), new Quaternionf(), new Matrix4f(), 0, null),
                new SourceBone(1, "bip_hip_l_twist", 0, new Vector3f(0.0f, 5.0f, -1.0f), new Quaternionf(), new Matrix4f(), 0, null),
                new SourceBone(2, "bip_hip_l", 0, new Vector3f(6.0f, 0.0f, -2.0f), new Quaternionf(), new Matrix4f(), 0, null),
                new SourceBone(3, "bip_hip_r", 0, new Vector3f(-6.0f, 0.0f, -2.0f), new Quaternionf(), new Matrix4f(), 0, null)
        );
        assertEquals(0.0f, SourceModelManager.detectRootYawOffsetDeg(sfmMinusY), 0.5f);

        // Standard ValveBiped rig facing +X in Source space (L_Thigh at +Y, R_Thigh at -Y -> rootYawOffsetDeg == -90)
        List<SourceBone> valveBipedPlusX = List.of(
                new SourceBone(0, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0.0f, 0.0f, 38.0f), new Quaternionf(), new Matrix4f(), 0, null),
                new SourceBone(1, "ValveBiped.Bip01_L_Thigh", 0, new Vector3f(0.0f, 4.0f, -2.0f), new Quaternionf(), new Matrix4f(), 0, null),
                new SourceBone(2, "ValveBiped.Bip01_R_Thigh", 0, new Vector3f(0.0f, -4.0f, -2.0f), new Quaternionf(), new Matrix4f(), 0, null)
        );
        assertEquals(-90.0f, SourceModelManager.detectRootYawOffsetDeg(valveBipedPlusX), 0.5f);
    }

    @Test
    void disambiguatesDuplicateGmaMountLabels() throws IOException {
        Path modelsDir = tempDir.resolve("gmod_models_dup_labels");
        Files.createDirectories(modelsDir);
        Map<String, byte[]> bundle = BuiltinTestModelGenerator.generateBundle();
        Map<String, byte[]> gmaEntries = Map.of(
                "models/pack/unit.mdl", bundle.get("models/builtin/gmod_test_dummy.mdl"),
                "models/pack/unit.vvd", bundle.get("models/builtin/gmod_test_dummy.vvd"),
                "models/pack/unit.dx90.vtx", bundle.get("models/builtin/gmod_test_dummy.dx90.vtx")
        );

        Files.write(modelsDir.resolve("pack_a.gma"),
                GmaArchiveTest.buildGmaV3(1L, 1L, List.of(), "Shared Name", "desc", "auth", 1, gmaEntries));
        Files.write(modelsDir.resolve("pack_b.gma"),
                GmaArchiveTest.buildGmaV3(2L, 1L, List.of(), "Shared Name", "desc", "auth", 1, gmaEntries));

        SourceVfs vfs = new SourceVfs(modelsDir);
        List<String> origins = vfs.listModels().stream()
                .filter(d -> !d.builtin())
                .map(SourceModelDescriptor::sourceOrigin)
                .toList();
        assertEquals(2, origins.size());
        assertTrue(origins.contains("Shared Name"));
        assertTrue(origins.contains("Shared Name (pack_b)"));
    }

    private static void assertMatrixEqualsIdentity(Matrix4f m, String label) {
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                float expected = (c == r) ? 1.0f : 0.0f;
                assertEquals(expected, m.get(c, r), 1e-4f, "Bind matrix mismatch on bone " + label);
            }
        }
    }

    private static void verifyOutwardCcwWinding(SourceMesh mesh) {
        float[] p = mesh.positions();
        float[] n = mesh.normals();
        int[] idx = mesh.indices();
        int outwardCount = 0;
        for (int t = 0; t + 2 < idx.length; t += 3) {
            int i0 = idx[t];
            int i1 = idx[t + 1];
            int i2 = idx[t + 2];
            Vector3f v0 = new Vector3f(p[i0 * 3], p[i0 * 3 + 1], p[i0 * 3 + 2]);
            Vector3f v1 = new Vector3f(p[i1 * 3], p[i1 * 3 + 1], p[i1 * 3 + 2]);
            Vector3f v2 = new Vector3f(p[i2 * 3], p[i2 * 3 + 1], p[i2 * 3 + 2]);
            Vector3f faceN = v1.sub(v0).cross(v2.sub(v0));
            Vector3f avgN = new Vector3f(
                    n[i0 * 3] + n[i1 * 3] + n[i2 * 3],
                    n[i0 * 3 + 1] + n[i1 * 3 + 1] + n[i2 * 3 + 1],
                    n[i0 * 3 + 2] + n[i1 * 3 + 2] + n[i2 * 3 + 2]
            );
            if (faceN.dot(avgN) > 0.0f) {
                outwardCount++;
            }
        }
        assertEquals(mesh.triangleCount(), outwardCount, "All triangles must be CCW outward facing");
    }
}
