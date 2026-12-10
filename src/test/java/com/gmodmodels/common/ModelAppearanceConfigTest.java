package com.gmodmodels.common;

import com.gmodmodels.api.ModelAppearanceConfig;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelAppearanceConfigTest {
    @Test
    void defaultsAreValidAndInactive() {
        ModelAppearanceConfig def = ModelAppearanceConfig.DEFAULT;
        assertFalse(def.isActive());
        assertEquals("", def.modelId());
        assertEquals(0, def.skin());
        assertTrue(def.bodygroups().isEmpty());
        assertEquals(ModelAppearanceConfig.DEFAULT_PLAYER_COLOR_RGB, def.playerColorRgb());
        assertTrue(def.flexWeights().isEmpty());
        assertEquals(1.0f, def.scale(), 1e-6f);
        assertEquals("AUTO", def.poseMode());
        assertEquals("", def.sequenceName());
        assertTrue(def.lookAtPlayer());
        assertFalse(def.frozen());
        assertEquals(0.0f, def.yawOffsetDeg(), 1e-6f);
    }

    @Test
    void codecNbtRoundTripPreservesAllFields() {
        ModelAppearanceConfig original = ModelAppearanceConfig.DEFAULT
                .withModelId("custom/hl2/alyx")
                .withSkin(3)
                .withBodygroup("head", 2)
                .withBodygroup("glasses", 1)
                .withPlayerColorRgb(0xFF42A5F5)
                .withFlexWeight("smile", 0.75f)
                .withFlexWeight("blink", 0.25f)
                .withScale(1.85f)
                .withPoseMode("SEQUENCE")
                .withSequenceName("wave_01")
                .withLookAtPlayer(false)
                .withFrozen(true)
                .withYawOffsetDeg(90.0f);

        Tag encoded = ModelAppearanceConfig.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow();
        ModelAppearanceConfig decoded = ModelAppearanceConfig.CODEC.parse(NbtOps.INSTANCE, encoded)
                .getOrThrow();

        assertEquals(original, decoded);
        assertTrue(decoded.isActive());
        assertEquals(0x42A5F5, decoded.playerColorRgb());
        assertEquals(2, decoded.bodygroups().get("head"));
        assertEquals(1, decoded.bodygroups().get("glasses"));
        assertEquals(0.75f, decoded.flexWeights().get("smile"), 1e-6f);
        assertEquals(0.25f, decoded.flexWeights().get("blink"), 1e-6f);
        assertEquals(1.85f, decoded.scale(), 1e-6f);
        assertEquals("SEQUENCE", decoded.poseMode());
        assertEquals("wave_01", decoded.sequenceName());
        assertFalse(decoded.lookAtPlayer());
        assertTrue(decoded.frozen());
        assertEquals(90.0f, decoded.yawOffsetDeg(), 1e-6f);
    }

    @Test
    void clampingSanitizesScaleSkinColorAndFlexWeights() {
        ModelAppearanceConfig tooSmall = ModelAppearanceConfig.DEFAULT
                .withSkin(-5)
                .withScale(0.001f)
                .withFlexWeight("brow", -2.0f)
                .withBodygroup("hat", -3);

        assertEquals(0, tooSmall.skin());
        assertEquals(ModelAppearanceConfig.MIN_SCALE, tooSmall.scale(), 1e-6f);
        assertEquals(0.0f, tooSmall.flexWeights().get("brow"), 1e-6f);
        assertEquals(0, tooSmall.bodygroups().get("hat"));

        ModelAppearanceConfig tooLarge = ModelAppearanceConfig.DEFAULT
                .withScale(99.0f)
                .withFlexWeight("smile", 4.5f)
                .withPlayerColorRgb(0xAB123456);

        assertEquals(ModelAppearanceConfig.MAX_SCALE, tooLarge.scale(), 1e-6f);
        assertEquals(1.0f, tooLarge.flexWeights().get("smile"), 1e-6f);
        assertEquals(0x123456, tooLarge.playerColorRgb());

        ModelAppearanceConfig nonFinite = new ModelAppearanceConfig(
                null,
                -1,
                null,
                0xFFFFFF,
                Map.of("blink", Float.NaN),
                Float.NaN,
                "   ",
                null,
                true,
                false
        );
        assertEquals("", nonFinite.modelId());
        assertEquals(0, nonFinite.skin());
        assertEquals(1.0f, nonFinite.scale(), 1e-6f);
        assertEquals(0.0f, nonFinite.flexWeights().get("blink"), 1e-6f);
        assertEquals("AUTO", nonFinite.poseMode());
        assertEquals("", nonFinite.sequenceName());
        assertEquals(0.0f, nonFinite.yawOffsetDeg(), 1e-6f);

        assertEquals(-90.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(270.0f).yawOffsetDeg(), 1e-6f);
        assertEquals(90.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(-270.0f).yawOffsetDeg(), 1e-6f);
        assertEquals(0.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(Float.NaN).yawOffsetDeg(), 1e-6f);
        assertEquals(0.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(-0.0f).yawOffsetDeg(), 1e-6f);
        assertEquals(180.0f, ModelAppearanceConfig.DEFAULT.withYawOffsetDeg(180.0f).yawOffsetDeg(), 1e-6f);
    }

    @Test
    void mapsAreDefensivelyCopiedAndImmutable() {
        Map<String, Integer> mutableBg = new HashMap<>();
        mutableBg.put("torso", 1);
        Map<String, Float> mutableFlex = new HashMap<>();
        mutableFlex.put("jaw_drop", 0.5f);

        ModelAppearanceConfig config = new ModelAppearanceConfig(
                "builtin:kleiner",
                0,
                mutableBg,
                0x3B9AE1,
                mutableFlex,
                1.0f,
                "AUTO",
                "",
                true,
                false
        );

        mutableBg.put("torso", 99);
        mutableFlex.put("jaw_drop", 0.0f);

        assertEquals(1, config.bodygroups().get("torso"));
        assertEquals(0.5f, config.flexWeights().get("jaw_drop"), 1e-6f);
        assertThrows(UnsupportedOperationException.class, () -> config.bodygroups().put("extra", 2));
        assertThrows(UnsupportedOperationException.class, () -> config.flexWeights().put("extra", 0.2f));
    }

    @Test
    void withModelIdResetsYawOffsetForDifferentOrBlankModelAndKeepsForSameModel() {
        ModelAppearanceConfig rotated = ModelAppearanceConfig.DEFAULT
                .withModelId("pack/model_a")
                .withYawOffsetDeg(90.0f);
        assertEquals(90.0f, rotated.yawOffsetDeg(), 1e-6f);

        ModelAppearanceConfig sameModel = rotated.withModelId("PACK/MODEL_A");
        assertEquals(90.0f, sameModel.yawOffsetDeg(), 1e-6f);

        ModelAppearanceConfig otherModel = rotated.withModelId("pack/model_b");
        assertEquals("pack/model_b", otherModel.modelId());
        assertEquals(0.0f, otherModel.yawOffsetDeg(), 1e-6f);

        ModelAppearanceConfig cleared = rotated.withModelId("");
        assertFalse(cleared.isActive());
        assertEquals(0.0f, cleared.yawOffsetDeg(), 1e-6f);
    }
}
