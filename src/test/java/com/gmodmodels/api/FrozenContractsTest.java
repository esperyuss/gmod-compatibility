package com.gmodmodels.api;

import com.gmodmodels.source.model.JiggleBoneParams;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.model.SourceSubModel;
import com.mojang.serialization.JsonOps;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FrozenContractsTest {
    @Test
    void modelAppearanceConfigClampsAndCopiesImmutably() {
        ModelAppearanceConfig config = ModelAppearanceConfig.DEFAULT
                .withModelId("builtin:alyx")
                .withSkin(2)
                .withScale(10.0f)
                .withFlexWeight("blink", 2.5f)
                .withFlexWeight("smile", -1.0f)
                .withBodygroup("hat", 1)
                .withPlayerColorRgb(0xFF112233)
                .withPoseMode("SEQUENCE")
                .withSequenceName("idle_all_01")
                .withLookAtPlayer(false)
                .withFrozen(true);

        assertTrue(config.isActive());
        assertEquals("builtin:alyx", config.modelId());
        assertEquals(2, config.skin());
        assertEquals(5.0f, config.scale(), 1e-6f);
        assertEquals(1.0f, config.flexWeights().get("blink"), 1e-6f);
        assertEquals(0.0f, config.flexWeights().get("smile"), 1e-6f);
        assertEquals(1, config.bodygroups().get("hat"));
        assertEquals(0x112233, config.playerColorRgb());
        assertEquals("SEQUENCE", config.poseMode());
        assertEquals("idle_all_01", config.sequenceName());
        assertFalse(config.lookAtPlayer());
        assertTrue(config.frozen());
        assertThrows(UnsupportedOperationException.class, () -> config.bodygroups().put("x", 0));
        assertThrows(UnsupportedOperationException.class, () -> config.flexWeights().put("x", 0.5f));

        ModelAppearanceConfig decoded = ModelAppearanceConfig.CODEC
                .decode(JsonOps.INSTANCE, ModelAppearanceConfig.CODEC.encodeStart(JsonOps.INSTANCE, config).getOrThrow())
                .getOrThrow()
                .getFirst();
        assertEquals(config, decoded);
    }

    @Test
    void loadedModelHelpersAndAttachmentMatrixWork() {
        SourceMesh meshDefault = new SourceMesh(0, new float[]{0, 0, 0}, null, null, null, null, null, new int[]{0}, List.of());
        SourceMesh meshAlt = new SourceMesh(1, new float[]{1, 1, 1}, null, null, null, null, null, new int[]{0}, List.of());
        SourceBodyPart part = new SourceBodyPart("hat", 1, List.of(
                new SourceSubModel("none", List.of()),
                new SourceSubModel("cap", List.of(meshAlt)),
                new SourceSubModel("base", List.of(meshDefault))
        ));

        SourceBone bone = new SourceBone(0, "ValveBiped.Bip01_Head", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        SourceAttachment attachment = new SourceAttachment("eyes", 0, new Matrix4f().translation(0.0f, 0.1f, 0.2f));
        SourceSequence seq = new SourceSequence("idle_all_01", 30.0f, SourceSequence.STUDIO_LOOPING, List.of());

        LoadedSourceModel model = new LoadedSourceModel(
                "builtin:test",
                "Test",
                List.of(bone),
                List.of(part),
                List.of(SourceMaterial.builder("mat0").build(), SourceMaterial.builder("mat1").build()),
                new int[][]{{0, 1}, {1, 0}},
                List.of(attachment),
                List.of(seq),
                List.of("blink"),
                1.0f,
                0.0f,
                new Vector3f(0.0f, 1.6f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );

        assertEquals(0, model.resolveMaterialIndex(0, 0));
        assertEquals(1, model.resolveMaterialIndex(1, 0));
        assertEquals(List.of(), model.collectActiveMeshes(Map.of()));
        assertEquals(List.of(meshAlt), model.collectActiveMeshes(Map.of("hat", 1)));
        assertNotNull(model.findAttachment("EYES"));
        assertNotNull(model.findSequence("IDLE_ALL_01"));
        assertTrue(seq.isLooping());

        ModelPoseResult pose = new ModelPoseResult(
                new Matrix4f[]{new Matrix4f()},
                new Matrix4f[]{new Matrix4f().translation(1.0f, 2.0f, 3.0f)},
                Map.of("blink", 0.5f)
        );
        Matrix4f worldAttach = pose.getAttachmentMatrix(model, "eyes");
        assertNotNull(worldAttach);
        Vector3f pos = worldAttach.getTranslation(new Vector3f());
        assertEquals(1.0f, pos.x, 1e-5f);
        assertEquals(2.1f, pos.y, 1e-5f);
        assertEquals(3.2f, pos.z, 1e-5f);
        assertEquals(0x01, JiggleBoneParams.IS_FLEXIBLE);
    }
}
