package com.gmodmodels.client.gui;

import com.gmodmodels.client.gui.NextbotEditorState.ConfigSnapshot;
import com.gmodmodels.common.nextbot.NextbotConfig;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.source.gma.AddonAssetDetector.AddonKind;
import com.gmodmodels.source.gma.AddonAssetDetector.DetectionResult;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NextbotEditorStateTest {
    private static NextbotDefinition def(String id, String name, String sound, String addon) {
        return new NextbotDefinition(
                id,
                name,
                "materials/" + id + "/sprite.vmt",
                "materials/" + id + "/sprite.vtf",
                "materials/entities/" + id + ".png",
                true,
                false,
                128.0f,
                0.34f,
                100.0f,
                60.0f,
                sound,
                "",
                "",
                List.of(),
                900.0f,
                300.0f,
                addon
        );
    }

    @Test
    void filterNextbotsMatchesNameIdAndAddonCaseInsensitively() {
        NextbotDefinition pablo = def("npc_pablo_motos", "Pablo Motos", "sound/pablo/panic.mp3", "pablo_addon.gma");
        NextbotDefinition sanic = def("npc_sanic", "Sanic Hegehog", "", "sanic_pack.gma");
        NextbotDefinition obunga = def("npc_obunga", "Obunga", "sound/obunga/chase.mp3", "horror_nextbots.gma");
        List<NextbotDefinition> all = List.of(pablo, sanic, obunga);

        assertEquals(3, NextbotEditorState.filterNextbots(all, "").size());
        assertEquals(3, NextbotEditorState.filterNextbots(all, null).size());
        assertEquals(List.of(pablo), NextbotEditorState.filterNextbots(all, "MOTO"));
        assertEquals(List.of(sanic), NextbotEditorState.filterNextbots(all, "npc_sanic"));
        assertEquals(List.of(obunga), NextbotEditorState.filterNextbots(all, "horror"));
        assertTrue(NextbotEditorState.filterNextbots(all, "nonexistent").isEmpty());
        assertTrue(NextbotEditorState.filterNextbots(List.of(), "pablo").isEmpty());
    }

    @Test
    void stepIndexAndStepNextbotWrapCleanly() {
        NextbotDefinition a = def("npc_a", "A", "", "a.gma");
        NextbotDefinition b = def("npc_b", "B", "", "b.gma");
        NextbotDefinition c = def("npc_c", "C", "", "c.gma");
        List<NextbotDefinition> all = List.of(a, b, c);

        assertEquals(0, NextbotEditorState.stepIndex(2, 1, 3));
        assertEquals(2, NextbotEditorState.stepIndex(0, -1, 3));
        assertEquals(0, NextbotEditorState.stepIndex(1, 1, 0));

        assertEquals(a, NextbotEditorState.stepNextbot(all, "npc_c", 1));
        assertEquals(c, NextbotEditorState.stepNextbot(all, "npc_a", -1));
        assertEquals(b, NextbotEditorState.stepNextbot(all, "npc_a", 1));
        assertEquals(a, NextbotEditorState.stepNextbot(all, "missing", 1));
        assertEquals(c, NextbotEditorState.stepNextbot(all, "missing", -1));
        assertNull(NextbotEditorState.stepNextbot(List.of(), "npc_a", 1));
    }

    @Test
    void addonKindBadgesColorsAndTranslationKeysAreDistinctAndValid() {
        for (AddonKind kind : AddonKind.values()) {
            String tag = NextbotEditorState.kindTag(kind);
            assertTrue(tag.startsWith("[") && tag.endsWith("]"), "Expected bracketed tag for " + kind);
            assertEquals(0xFF000000, NextbotEditorState.kindColor(kind) & 0xFF000000, "Opaque ARGB for " + kind);
            assertTrue(NextbotEditorState.kindTranslationKey(kind).startsWith("screen.gmodmodels.nextbot_browser.kind."));
        }
        assertEquals("[NEXTBOT]", NextbotEditorState.kindTag(AddonKind.NEXTBOT));
        assertEquals("[WEAPON]", NextbotEditorState.kindTag(AddonKind.WEAPON));
        assertEquals("[MODEL]", NextbotEditorState.kindTag(AddonKind.MODEL));
        assertEquals("[EMOTE]", NextbotEditorState.kindTag(AddonKind.EMOTE));
        assertEquals("[NPC]", NextbotEditorState.kindTag(AddonKind.NPC));
        assertEquals("[OTHER]", NextbotEditorState.kindTag(null));
        assertNotEquals(NextbotEditorState.kindColor(AddonKind.NEXTBOT), NextbotEditorState.kindColor(AddonKind.WEAPON));
        assertNotEquals(NextbotEditorState.kindColor(AddonKind.MODEL), NextbotEditorState.kindColor(AddonKind.EMOTE));
        assertEquals("[AUDIO]", NextbotEditorState.badgeAudioTag(true));
        assertEquals("[SILENT]", NextbotEditorState.badgeAudioTag(false));
    }

    @Test
    void formatDetectedKindsAndFilterDetectedAddonsWork() {
        DetectionResult r1 = new DetectionResult(
                AddonKind.NEXTBOT,
                EnumSet.of(AddonKind.NEXTBOT, AddonKind.SOUND_PACK),
                0.95f,
                List.of("Uses base_nextbot"),
                List.of("npc_pablo_motos"),
                "pablo_motos.gma"
        );
        DetectionResult r2 = new DetectionResult(
                AddonKind.WEAPON,
                EnumSet.of(AddonKind.WEAPON),
                0.88f,
                List.of("Contains lua/weapons"),
                List.of(),
                "tfa_pack.gma"
        );
        String formatted = NextbotEditorState.formatDetectedKinds(r1.detectedKinds());
        assertTrue(formatted.contains("[NEXTBOT]"));
        assertEquals(List.of(r1), NextbotEditorState.filterDetectedAddons(List.of(r1, r2), "pablo"));
        assertEquals(List.of(r2), NextbotEditorState.filterDetectedAddons(List.of(r1, r2), "weapon"));
        assertEquals(List.of(r1), NextbotEditorState.filterDetectedAddons(List.of(r1, r2), "base_nextbot"));
        assertEquals("[OTHER]", NextbotEditorState.formatDetectedKinds(EnumSet.noneOf(AddonKind.class)));
    }

    @Test
    void snapshotDirtyAndUndoDetectChangesAndIgnoreTinyFloatNoise() {
        NextbotConfig base = new NextbotConfig(
                "npc_pablo_motos", true, 0.34f, 1.0f, 64.0f,
                true, 20.0f, true, 0.55f, true, 1.0f, 32.0f
        );
        ConfigSnapshot snap = NextbotEditorState.captureSnapshot(base);
        assertFalse(NextbotEditorState.isDirty(snap, base));

        NextbotConfig microJitter = new NextbotConfig(
                "npc_pablo_motos", true, 0.34005f, 1.0f, 64.0f,
                true, 20.0f, true, 0.55f, true, 1.0f, 32.0f
        );
        assertFalse(NextbotEditorState.isDirty(snap, microJitter));

        NextbotConfig modified = new NextbotConfig(
                "npc_pablo_motos", false, 0.70f, 2.0f, 128.0f,
                true, 35.0f, true, 0.80f, false, 0.50f, 48.0f
        );
        assertTrue(NextbotEditorState.isDirty(snap, modified));

        NextbotConfig restored = NextbotEditorState.restore(snap);
        assertEquals(base, restored);
        assertFalse(NextbotEditorState.isDirty(snap, restored));
        assertNotNull(NextbotEditorState.restore(null));
    }

    @Test
    void sliderNormalizationAndFormattingStayClamped() {
        assertEquals(0.0, NextbotEditorState.toNormalized(0.01f, 0.05f, 1.50f), 1e-6);
        assertEquals(1.0, NextbotEditorState.toNormalized(9.0f, 0.05f, 1.50f), 1e-6);
        assertEquals(0.5, NextbotEditorState.toNormalized(1.0f, 0.0f, 2.0f), 1e-6);

        assertEquals(0.35f, NextbotEditorState.fromNormalizedRounded(0.5, 0.20f, 0.50f, 0.05f), 1e-4f);
        assertEquals(800.0f, NextbotEditorState.MAX_CHASE_RANGE, 1e-4f);
        assertEquals(0.0, NextbotEditorState.toNormalized(
                1.0f, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE), 1e-6);
        assertEquals(1.0, NextbotEditorState.toNormalized(
                800.0f, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE), 1e-6);
        assertEquals(1.0, NextbotEditorState.toNormalized(
                1200.0f, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE), 1e-6);
        assertEquals(0.5, NextbotEditorState.toNormalized(
                402.0f, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE), 1e-6);
        assertEquals(4.0f, NextbotEditorState.fromNormalizedRounded(
                0.0, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE, 4.0f), 1e-4f);
        assertEquals(800.0f, NextbotEditorState.fromNormalizedRounded(
                1.0, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE, 4.0f), 1e-4f);
        assertEquals(64.0f, NextbotEditorState.fromNormalizedRounded(
                NextbotEditorState.toNormalized(64.0f, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE),
                NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE, 4.0f), 1e-4f);

        assertEquals("0.34 b/t", NextbotEditorState.formatSpeed(0.34f));
        assertEquals("1.50x", NextbotEditorState.formatScale(1.5f));
        assertEquals("64m", NextbotEditorState.formatBlocks(64.2f));
        assertEquals("4m", NextbotEditorState.formatChaseRange(4.0f));
        assertEquals("24m (1.5 ch)", NextbotEditorState.formatChaseRange(24.0f));
        assertEquals("64m (4 ch)", NextbotEditorState.formatChaseRange(64.0f));
        assertEquals("800m (50 ch)", NextbotEditorState.formatChaseRange(800.0f));
        assertEquals("800m (50 ch)", NextbotEditorState.formatChaseRange(1200.0f));
        assertEquals("4m", NextbotEditorState.formatChaseRange(Float.NaN));
        assertEquals("20", NextbotEditorState.formatDamage(20.0f));
        assertEquals("12.5", NextbotEditorState.formatDamage(12.5f));
        assertEquals("150%", NextbotEditorState.formatVolumePercent(1.5f));
        assertEquals("92%", NextbotEditorState.formatConfidencePercent(0.924f));
        assertEquals("C:\\addons\\test.gma", NextbotEditorState.stripQuotesAndTrim("  \"C:\\addons\\test.gma\"  "));
    }

    @Test
    void resetToDefinitionAndWithNextbotIdPreserveContracts() {
        NextbotDefinition pablo = def("npc_pablo_motos", "Pablo Motos", "sound/pablo/panic.mp3", "pablo.gma");
        NextbotConfig reset = NextbotEditorState.resetToDefinition(pablo, "fallback");
        assertEquals("npc_pablo_motos", reset.nextbotId());

        NextbotConfig changed = NextbotEditorState.withNextbotId(reset, "npc_sanic");
        assertEquals("npc_sanic", changed.nextbotId());
        assertEquals(reset.speed(), changed.speed(), 1e-4f);
        assertEquals(reset.chaseEnabled(), changed.chaseEnabled());
    }
}
