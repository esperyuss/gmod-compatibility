package com.gmodmodels.client.gui;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.client.gui.FigureEditorState.ColorPreset;
import com.gmodmodels.client.gui.FigureEditorState.EditorSnapshot;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSubModel;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FigureEditorStateTest {

    @Test
    void curatedColorPresetsAreTwelveDistinctValidColors() {
        assertEquals(12, FigureEditorState.COLOR_PRESETS.size());
        Set<String> ids = new HashSet<>();
        Set<Integer> rgbs = new HashSet<>();
        for (ColorPreset preset : FigureEditorState.COLOR_PRESETS) {
            assertFalse(preset.id().isBlank(), "Preset id should not be blank");
            assertFalse(preset.fallbackName().isBlank(), "Preset fallbackName should not be blank");
            assertTrue(ids.add(preset.id()), "Duplicate preset id: " + preset.id());
            assertTrue(rgbs.add(preset.rgb()), "Duplicate preset RGB: " + FigureEditorState.formatHexRgb(preset.rgb()));
            assertEquals(preset.rgb() & 0x00FFFFFF, preset.rgb());
            assertTrue(preset.translationKey().startsWith("screen.gmodmodels.figure_editor.color_preset."));
            assertEquals(preset, FigureEditorState.findColorPreset(preset.rgb()));
        }
        assertNull(FigureEditorState.findColorPreset(0x123456));
    }

    @Test
    void rgbFormattingParsingAndChannelMutationWork() {
        assertEquals("#F5A623", FigureEditorState.formatHexRgb(0xF5A623));
        assertEquals("#000000", FigureEditorState.formatHexRgb(0));
        assertEquals("#3B9AE1", FigureEditorState.formatHexRgb(0xFF3B9AE1));

        assertEquals(0xF5A623, FigureEditorState.parseHexRgb("#f5a623"));
        assertEquals(0x2DD4BF, FigureEditorState.parseHexRgb("2DD4BF"));
        assertNull(FigureEditorState.parseHexRgb(null));
        assertNull(FigureEditorState.parseHexRgb("#12345"));
        assertNull(FigureEditorState.parseHexRgb("GGGGGG"));

        int base = 0x102030;
        assertEquals(0x10, FigureEditorState.redOf(base));
        assertEquals(0x20, FigureEditorState.greenOf(base));
        assertEquals(0x30, FigureEditorState.blueOf(base));
        assertEquals(0xAA2030, FigureEditorState.withRed(base, 0xAA));
        assertEquals(0x10BB30, FigureEditorState.withGreen(base, 0xBB));
        assertEquals(0x1020CC, FigureEditorState.withBlue(base, 0xCC));
        assertEquals(0xFF007F, FigureEditorState.packRgb(300, -10, 0x7F));

        assertTrue(FigureEditorState.isLightColor(0xF8FAFC));
        assertFalse(FigureEditorState.isLightColor(0x111827));
    }

    @Test
    void scalePresetsAndSliderConversionsRoundTripCleanly() {
        assertEquals(4, FigureEditorState.SCALE_PRESETS.size());
        assertEquals(0.5f, FigureEditorState.SCALE_PRESETS.get(0).scale(), 1e-5f);
        assertEquals(1.0f, FigureEditorState.SCALE_PRESETS.get(1).scale(), 1e-5f);
        assertEquals(1.5f, FigureEditorState.SCALE_PRESETS.get(2).scale(), 1e-5f);
        assertEquals(2.0f, FigureEditorState.SCALE_PRESETS.get(3).scale(), 1e-5f);

        assertTrue(FigureEditorState.isScalePresetActive(1.0f, 1.0f));
        assertTrue(FigureEditorState.isScalePresetActive(1.02f, 1.0f));
        assertFalse(FigureEditorState.isScalePresetActive(1.25f, 1.0f));

        double sliderOne = FigureEditorState.scaleToSlider(1.0f);
        assertEquals(1.0f, FigureEditorState.sliderToScale(sliderOne, 0.05f), 0.01f);
        assertEquals(ModelAppearanceConfig.MIN_SCALE, FigureEditorState.sliderToScale(-0.5, 0.05f), 1e-5f);
        assertEquals(ModelAppearanceConfig.MAX_SCALE, FigureEditorState.sliderToScale(1.5, 0.05f), 1e-5f);

        assertEquals(1.0f, FigureEditorState.sliderToEmoteSpeed(FigureEditorState.emoteSpeedToSlider(1.0f)), 0.01f);
        assertEquals(FigureEditorState.MIN_EMOTE_SPEED, FigureEditorState.clampEmoteSpeed(0.01f), 1e-5f);
        assertEquals(FigureEditorState.MAX_EMOTE_SPEED, FigureEditorState.clampEmoteSpeed(99.0f), 1e-5f);
        assertEquals(FigureEditorState.DEFAULT_EMOTE_SPEED, FigureEditorState.clampEmoteSpeed(Float.NaN), 1e-5f);
    }

    @Test
    void yawWrappingAndSliderMappingWork() {
        assertEquals(0.0f, FigureEditorState.wrapDegrees(360.0f), 1e-4f);
        assertEquals(-180.0f, FigureEditorState.wrapDegrees(180.0f), 1e-4f);
        assertEquals(90.0f, FigureEditorState.wrapDegrees(-270.0f), 1e-4f);
        assertEquals(0.5, FigureEditorState.yawToSlider(0.0f), 1e-5);
        assertEquals(0.0f, FigureEditorState.sliderToYaw(0.5), 1e-4f);
        assertEquals(-180.0f, FigureEditorState.sliderToYaw(0.0), 1e-4f);
    }

    @Test
    void skinBodygroupAndPoseModeWrapAroundProperly() {
        assertEquals(0, FigureEditorState.stepIndex(0, 1, 0));
        assertEquals(2, FigureEditorState.stepIndex(0, -1, 3));
        assertEquals(0, FigureEditorState.stepIndex(2, 1, 3));

        SourceBodyPart singleChoice = new SourceBodyPart("torso", 1, List.of(new SourceSubModel("base.smd", List.of())));
        SourceBodyPart hats = new SourceBodyPart("headgear", 1, List.of(
                new SourceSubModel("blank", List.of()),
                new SourceSubModel("beanie_red.smd", List.of()),
                new SourceSubModel("helmet_hev.smd", List.of())
        ));
        LoadedSourceModel model = new LoadedSourceModel(
                "custom/test_char", "Test Character",
                List.of(),
                List.of(singleChoice, hats),
                List.of(),
                new int[][]{{0}, {1}, {2}},
                List.of(), List.of(), List.of(),
                0.025f, 0.0f,
                new Vector3f(0, 1.6f, 0), new Vector3f(-0.3f, 0, -0.3f), new Vector3f(0.3f, 1.8f, 0.3f)
        );

        assertEquals(3, FigureEditorState.getSkinCount(model));
        assertEquals(1, FigureEditorState.getSkinCount(null));
        List<SourceBodyPart> editable = FigureEditorState.getEditableBodyParts(model);
        assertEquals(1, editable.size());
        assertEquals("headgear", editable.get(0).name());

        LoadedSourceModel singleOptionModel = new LoadedSourceModel(
                "custom/single_option", "Single Option",
                List.of(),
                List.of(singleChoice),
                List.of(),
                new int[][]{{0}},
                List.of(), List.of(), List.of(),
                0.025f, 0.0f,
                new Vector3f(0, 1.6f, 0), new Vector3f(-0.3f, 0, -0.3f), new Vector3f(0.3f, 1.8f, 0.3f)
        );
        assertEquals(1, FigureEditorState.getSkinCount(singleOptionModel));
        assertTrue(FigureEditorState.getEditableBodyParts(singleOptionModel).isEmpty());
        assertTrue(FigureEditorState.getEditableBodyParts(null).isEmpty());

        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT.withModelId("custom/test_char");
        cfg = FigureEditorState.stepSkin(cfg, -1, 3);
        assertEquals(2, cfg.skin());
        cfg = FigureEditorState.stepSkin(cfg, 1, 3);
        assertEquals(0, cfg.skin());

        cfg = FigureEditorState.stepBodygroup(cfg, hats, -1);
        assertEquals(2, cfg.bodygroups().get("headgear"));
        cfg = FigureEditorState.stepBodygroup(cfg, hats, 1);
        assertEquals(0, cfg.bodygroups().get("headgear"));
        // Single-choice part should remain untouched
        assertEquals(cfg, FigureEditorState.stepBodygroup(cfg, singleChoice, 1));

        assertEquals("IDLE", FigureEditorState.stepPoseMode("AUTO", 1));
        assertEquals("SEQUENCE", FigureEditorState.stepPoseMode("AUTO", -1));
        assertEquals("AUTO", FigureEditorState.stepPoseMode("SEQUENCE", 1));
    }

    @Test
    void emoteCategoryExtractionAndFilteringMatchIdNameAndCategory() {
        List<EmoteDefinition> emotes = List.of(
                emote("dance_floss", "Floss Dance", "Dance"),
                emote("wave_hi", "Friendly Wave", "Social"),
                emote("dance_robot", "Robot Groove", "dance"),
                emote("sit_chill", "Relaxed Sit", "Pose")
        );

        List<String> cats = FigureEditorState.extractEmoteCategories(emotes);
        assertEquals(List.of("Dance", "Social", "Pose"), cats);

        assertEquals(4, FigureEditorState.filterEmotes(emotes, null, null).size());
        assertEquals(2, FigureEditorState.filterEmotes(emotes, "Dance", "").size());
        assertEquals(1, FigureEditorState.filterEmotes(emotes, "Dance", "robot").size());
        assertEquals("dance_robot", FigureEditorState.filterEmotes(emotes, "Dance", "robot").get(0).id());
        // Query matches id even if displayName differs
        assertEquals(1, FigureEditorState.filterEmotes(emotes, "", "wave_hi").size());
        // Query matches category when category filter is All
        assertEquals(1, FigureEditorState.filterEmotes(emotes, "", "social").size());
        // Non-matching query returns empty list
        assertTrue(FigureEditorState.filterEmotes(emotes, "", "nonexistent_xyz").isEmpty());
    }

    @Test
    void labelFormattingAndSubModelFallbackAreHumanReadable() {
        assertEquals("Helmet Hev", FigureEditorState.formatLabel("models/props/helmet_hev.smd"));
        assertEquals("Left Eye Blink", FigureEditorState.formatLabel("leftEyeBlink"));
        assertEquals("Backpack V2", FigureEditorState.formatLabel("backpack-v2.dmx"));
        assertEquals("HUD Visor", FigureEditorState.formatLabel("HUD_visor"));
        assertEquals("", FigureEditorState.formatLabel("   "));

        SourceSubModel emptyBlank = new SourceSubModel("blank", List.of());
        assertEquals("None", FigureEditorState.formatSubModelLabel(emptyBlank, 1, "None", "Default"));

        SourceMesh dummyMesh = new SourceMesh(
                0,
                new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0},
                new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1},
                new float[]{1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1},
                new float[]{0, 0, 1, 0, 0, 1},
                new int[]{0, 0, 0, 0, 0, 0, 0, 0, 0},
                new float[]{1, 0, 0, 1, 0, 0, 1, 0, 0},
                new int[]{0, 1, 2},
                List.of()
        );
        SourceSubModel unnamedDefault = new SourceSubModel("", List.of(dummyMesh));
        assertEquals("Default", FigureEditorState.formatSubModelLabel(unnamedDefault, 0, "None", "Default"));
        assertEquals("#2", FigureEditorState.formatSubModelLabel(unnamedDefault, 1, "None", "Default"));

        SourceSubModel named = new SourceSubModel("cyber_jacket.smd", List.of(dummyMesh));
        assertEquals("Cyber Jacket", FigureEditorState.formatSubModelLabel(named, 1, "None", "Default"));
    }

    @Test
    void dirtyDetectionAndResetHelpersWorkCorrectly() {
        ModelAppearanceConfig initial = ModelAppearanceConfig.DEFAULT
                .withModelId("custom/alyx")
                .withSkin(1)
                .withFlexWeight("smile", 0.7f);

        EditorSnapshot snap = new EditorSnapshot(initial, 45.0f, "wave", true, 1.0f, false, false);
        assertFalse(FigureEditorState.isDirty(snap, initial, 45.0f, "wave", true, 1.0f, false, false));
        assertTrue(FigureEditorState.isDirty(snap, initial.withSkin(2), 45.0f, "wave", true, 1.0f, false, false));
        assertTrue(FigureEditorState.isDirty(snap, initial, 90.0f, "wave", true, 1.0f, false, false));
        assertTrue(FigureEditorState.isDirty(snap, initial, 45.0f, "dance", true, 1.0f, false, false));
        assertTrue(FigureEditorState.isDirty(snap, initial, 45.0f, "wave", false, 1.0f, false, false));
        assertTrue(FigureEditorState.isDirty(snap, initial, 45.0f, "wave", true, 1.5f, false, false));
        assertTrue(FigureEditorState.isDirty(snap, initial, 45.0f, "wave", true, 1.0f, true, false));
        assertTrue(FigureEditorState.isDirty(snap, initial, 45.0f, "wave", true, 1.0f, false, true));

        ModelAppearanceConfig clearedFlex = FigureEditorState.clearFlexWeights(initial);
        assertTrue(clearedFlex.flexWeights().isEmpty());
        assertEquals(1, clearedFlex.skin());
        assertEquals("custom/alyx", clearedFlex.modelId());

        ModelAppearanceConfig reset = FigureEditorState.resetAppearanceKeepingModel(initial);
        assertEquals("custom/alyx", reset.modelId());
        assertEquals(0, reset.skin());
        assertEquals(1.0f, reset.scale(), 1e-5f);
        assertTrue(reset.flexWeights().isEmpty());
    }

    private static EmoteDefinition emote(String id, String displayName, String category) {
        return new EmoteDefinition(
                id, displayName, category,
                "", "", true, 0f, 0f, 0f,
                false, 0f, "", "", "", "", 0f, "", true
        );
    }
}
