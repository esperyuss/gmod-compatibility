package com.gmodmodels.source;

import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceEyeballProjection;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceTextureData;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SourceEyeballProjectionTest {

    @Test
    void projectsFrontAndBackHemispheresWithCorrectSourceAxes() {
        // Bone at world (0, -10, 60) with identity rotation; eyeball faces -Y, up is +Z
        Matrix4f boneToModel = new Matrix4f().translation(0.0f, -10.0f, 60.0f);
        Vector3f boneLocalOrg = new Vector3f(2.0f, 0.0f, 0.0f); // model org = (2, -10, 60)
        Vector3f up = new Vector3f(0.0f, 0.0f, 1.0f);
        Vector3f fwd = new Vector3f(0.0f, -1.0f, 0.0f);
        float irisScale = 0.25f; // iris diameter = 4 units

        float[] sphereVerts = {
                2.0f, -11.0f, 60.0f, // front center
                2.0f, -9.0f, 60.0f,  // back center
                4.0f, -11.0f, 60.0f, // viewer's right (+X)
                2.0f, -11.0f, 62.0f  // top (+Z)
        };

        SourceEyeballProjection proj = SourceEyeballProjection.fromBoneLocal(
                boneToModel, boneLocalOrg, 0.0f, up, fwd, irisScale, sphereVerts
        );
        assertNotNull(proj);

        // Front center maps to (0.5, 0.5) with positive forward distance
        assertEquals(0.5f, proj.projectU(2.0f, -11.0f, 60.0f), 1e-5f);
        assertEquals(0.5f, proj.projectV(2.0f, -11.0f, 60.0f), 1e-5f);
        assertTrue(proj.projectForward(2.0f, -11.0f, 60.0f) > 0.5f);

        // Back center has negative forward distance so back-hemisphere suppression triggers
        assertTrue(proj.projectForward(2.0f, -9.0f, 60.0f) < -0.5f);

        // +X (viewer's right / character's left) increases U: +2 * 0.25 = +0.5 -> 1.0
        assertEquals(1.0f, proj.projectU(4.0f, -11.0f, 60.0f), 1e-5f);
        assertEquals(0.5f, proj.projectV(4.0f, -11.0f, 60.0f), 1e-5f);

        // +Z (up) decreases V (VTF row 0 = top): +2 * (-0.25) = -0.5 -> 0.0
        assertEquals(0.5f, proj.projectU(2.0f, -11.0f, 62.0f), 1e-5f);
        assertEquals(0.0f, proj.projectV(2.0f, -11.0f, 62.0f), 1e-5f);

        // Degenerate zero iris scale returns null
        assertNull(SourceEyeballProjection.fromBoneLocal(
                boneToModel, boneLocalOrg, 0.0f, up, fwd, 0.0f, sphereVerts
        ));
    }

    @Test
    void verifiesRealReportedGmaModelsProjectDarkPupilsOntoWhiteEyes() {
        Path prismGmaDir = Path.of(
                "C:\\Users\\nachi\\AppData\\Roaming\\PrismLauncher\\instances\\1.21.1 NeoForge\\minecraft\\gmod_models"
        );
        Path penguinsGma = prismGmaDir.resolve("COMM_ The Penguins of Madagascar [PM_NPC_Ragdoll].gma");
        Path sonicGma = prismGmaDir.resolve("Sonic Redux Pack- PM_RAGDOLL (ADVENTURE UPDATE!).gma");
        Path peterGma = prismGmaDir.resolve("Peter Griffin (Family Guy BTTM) Playermodel & NPC.gma");
        Assumptions.assumeTrue(
                Files.isRegularFile(penguinsGma) && Files.isRegularFile(sonicGma) && Files.isRegularFile(peterGma),
                "Reported local PrismLauncher GMA files not present"
        );

        SourceModelManager manager = new SourceModelManager(new SourceVfs(prismGmaDir, false));
        manager.reloadAll();

        // 1. Penguins of Madagascar (EyeRefract)
        LoadedSourceModel skipper = findModelEndingWith(manager, "skipper_pm");
        assertNotNull(skipper, "skipper_pm should load from Penguins GMA");
        verifyModelEyesHitDarkPupil(skipper, 0, true, false);

        // 2. Sonic Redux Pack (Eyes: white sclera + transparent-border green/black pupil)
        LoadedSourceModel sonic = findModelEndingWith(manager, "sonic_redux/sonic");
        assertNotNull(sonic, "sonic should load from Sonic Redux GMA");
        verifyModelEyesHitDarkPupil(sonic, 0, false, true);
        // Dark Sonic skin swaps eyes to non-eye VertexLitGeneric
        int darkSkinIdx = findNonEyeSkinIndex(sonic);
        assertTrue(darkSkinIdx > 0, "Sonic should have a non-eye VertexLitGeneric skin (Dark Sonic)");

        // 3. Peter Griffin (Eyes: white sclera + opaque sclera+pupil iris)
        LoadedSourceModel peter = findModelEndingWith(manager, "peter_pm");
        assertNotNull(peter, "peter_pm should load from Peter Griffin GMA");
        verifyModelEyesHitDarkPupil(peter, 0, false, true);
    }

    private static LoadedSourceModel findModelEndingWith(SourceModelManager manager, String suffix) {
        return manager.listModels().stream()
                .filter(d -> d.modelId().toLowerCase().endsWith(suffix))
                .findFirst()
                .map(d -> manager.getOrLoad(d.modelId()))
                .orElse(null);
    }

    private static int findNonEyeSkinIndex(LoadedSourceModel model) {
        List<SourceMesh> meshes = model.collectActiveMeshes(Map.of());
        SourceMesh eyeMesh = meshes.stream()
                .filter(m -> m.eyeballProjection() != null)
                .findFirst()
                .orElse(null);
        assertNotNull(eyeMesh);
        for (int skin = 1; skin < model.skinFamilies().length; skin++) {
            int matIdx = model.resolveMaterialIndex(skin, eyeMesh.materialIndex());
            SourceMaterial mat = model.materials().get(matIdx);
            if (!mat.isEyeShader()) {
                return skin;
            }
        }
        return -1;
    }

    private static void verifyModelEyesHitDarkPupil(
            LoadedSourceModel model,
            int skin,
            boolean expectEyeRefract,
            boolean expectSeparateBaseAndIris
    ) {
        List<SourceMesh> active = model.collectActiveMeshes(Map.of());
        int eyeMeshCount = 0;
        for (SourceMesh mesh : active) {
            int matIdx = model.resolveMaterialIndex(skin, mesh.materialIndex());
            if (matIdx < 0 || matIdx >= model.materials().size()) {
                continue;
            }
            SourceMaterial mat = model.materials().get(matIdx);
            if (!mat.isEyeShader()) {
                continue;
            }
            eyeMeshCount++;
            assertEquals(expectEyeRefract, mat.isEyeRefractShader(), "Shader type mismatch on " + mat.name());
            assertNotNull(mat.irisTexture(), "Missing $iris texture on " + mat.name());
            if (expectSeparateBaseAndIris) {
                assertNotNull(mat.baseTexture(), "Missing $basetexture on " + mat.name());
                assertNotSame(mat.baseTexture(), mat.irisTexture(), "Expected distinct sclera & iris on " + mat.name());
            }
            SourceEyeballProjection proj = mesh.eyeballProjection();
            assertNotNull(proj, "Expected MDL eyeball projection on eye mesh " + mat.name());

            // Verify projected UV bounding box on front vertices covers the iris center (0.5, 0.5)
            // and that the iris texture actually has dark pupil pixels at (0.5, 0.5).
            float[] pos = mesh.positions();
            float minU = Float.POSITIVE_INFINITY;
            float maxU = Float.NEGATIVE_INFINITY;
            float minV = Float.POSITIVE_INFINITY;
            float maxV = Float.NEGATIVE_INFINITY;
            int frontVerts = 0;
            for (int v = 0; v < mesh.vertexCount(); v++) {
                float x = pos[v * 3];
                float y = pos[v * 3 + 1];
                float z = pos[v * 3 + 2];
                if (proj.projectForward(x, y, z) >= 0.0f) {
                    frontVerts++;
                    float u = proj.projectU(x, y, z);
                    float vv = proj.projectV(x, y, z);
                    minU = Math.min(minU, u);
                    maxU = Math.max(maxU, u);
                    minV = Math.min(minV, vv);
                    maxV = Math.max(maxV, vv);
                }
            }
            assertTrue(frontVerts > 0, "Expected front-hemisphere vertices on " + mat.name());
            assertTrue(minU < 0.5f && maxU > 0.5f,
                    "Projected U range [" + minU + ", " + maxU + "] must span iris center 0.5 on " + mat.name());
            assertTrue(minV < 0.5f && maxV > 0.5f,
                    "Projected V range [" + minV + ", " + maxV + "] must span iris center 0.5 on " + mat.name());

            SourceTextureData iris = mat.irisTexture();
            int cx = iris.width() / 2;
            int cy = iris.height() / 2;
            int idx = (cy * iris.width() + cx) * 4;
            int r = iris.rgbaBytes()[idx] & 0xFF;
            int g = iris.rgbaBytes()[idx + 1] & 0xFF;
            int b = iris.rgbaBytes()[idx + 2] & 0xFF;
            int a = iris.rgbaBytes()[idx + 3] & 0xFF;
            int lum = (r + g + b) / 3;
            assertTrue(lum < 50, "Expected dark pupil at iris center (0.5,0.5) on " + mat.name() + " but got RGB=(" + r + "," + g + "," + b + ")");
            if (!expectEyeRefract) {
                assertTrue(a > 200, "Expected opaque pupil alpha at center for Eyes shader on " + mat.name() + " but got a=" + a);
            }
        }
        assertEquals(2, eyeMeshCount, "Expected left & right eyeball meshes on " + model.modelId());
    }
}
