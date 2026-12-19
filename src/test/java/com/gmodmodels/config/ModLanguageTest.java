package com.gmodmodels.config;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModLanguageTest {
    @Test
    void languageEnumDefaultsToEnglishAndParsesCodesCaseInsensitively() {
        assertEquals(ModLanguage.EN_US, ModLanguage.DEFAULT);
        assertEquals(ModLanguage.EN_US, ModLanguage.fromCode("en_us"));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromCode("EN-US"));
        assertEquals(ModLanguage.ES_ES, ModLanguage.fromCode("es_es"));
        assertEquals(ModLanguage.ES_ES, ModLanguage.fromCode("ES-ES"));
        assertEquals(ModLanguage.ES_ES, ModLanguage.fromCode(" es_es "));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromCode(null));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromCode(""));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromCode("fr_fr"));
        assertEquals("en_us", ModLanguage.EN_US.code());
        assertEquals("es_es", ModLanguage.ES_ES.code());
        assertEquals("gmodmodels.configuration.language.en_us", ModLanguage.EN_US.translationKey());
        assertEquals("gmodmodels.configuration.language.es_es", ModLanguage.ES_ES.translationKey());
    }

    @Test
    void minecraftLanguageCodesMapToModLanguages() {
        assertEquals(ModLanguage.EN_US, ModLanguage.fromMinecraftLanguageCode("en_us"));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromMinecraftLanguageCode("en_gb"));
        assertEquals(ModLanguage.ES_ES, ModLanguage.fromMinecraftLanguageCode("es_es"));
        assertEquals(ModLanguage.ES_ES, ModLanguage.fromMinecraftLanguageCode("es_mx"));
        assertEquals(ModLanguage.ES_ES, ModLanguage.fromMinecraftLanguageCode("es_ar"));
        assertEquals(ModLanguage.ES_ES, ModLanguage.fromMinecraftLanguageCode("ES-ES"));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromMinecraftLanguageCode("fr_fr"));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromMinecraftLanguageCode(null));
        assertEquals(ModLanguage.EN_US, ModLanguage.fromMinecraftLanguageCode(""));
    }

    @Test
    void generatedLanguageFilesLoadEveryKeyForBothLocales() {
        Map<String, String> en = ModTranslations.forLanguage(ModLanguage.EN_US);
        Map<String, String> es = ModTranslations.forLanguage(ModLanguage.ES_ES);

        assertFalse(en.isEmpty());
        assertFalse(es.isEmpty());
        assertEquals(en.keySet(), es.keySet(), "Every English key must have a Spanish translation");

        assertTrue(en.containsKey("gui.gmodmodels.settings"));
        assertEquals("Settings", en.get("gui.gmodmodels.settings"));
        assertEquals("Configuración", es.get("gui.gmodmodels.settings"));
        assertEquals("Mod Language", en.get("gmodmodels.configuration.language"));
        assertEquals("Idioma del mod", es.get("gmodmodels.configuration.language"));
        assertEquals("Español", es.get("gmodmodels.configuration.language.es_es"));
        assertEquals("English", es.get("gmodmodels.configuration.language.en_us"));
        assertEquals("Idioma del mod", es.get("gmodmodels.configuration.language"));
        assertEquals("¡Aplicado al Playermodel!", es.get("gui.gmodmodels.status.applied_playermodel"));
        assertEquals("Idioma cambiado a %s", es.get("gui.gmodmodels.settings.language.changed"));
        assertEquals("Reloaded %s model(s)", en.get("gui.gmodmodels.status.reloaded_models"));
        assertEquals("Se recargaron %s modelo(s)", es.get("gui.gmodmodels.status.reloaded_models"));
    }

    @Test
    void languageNamesAndUiKeysArePresentInBothLocales() {
        Map<String, String> en = ModTranslations.forLanguage(ModLanguage.EN_US);
        Map<String, String> es = ModTranslations.forLanguage(ModLanguage.ES_ES);
        for (ModLanguage language : ModLanguage.values()) {
            assertTrue(en.containsKey(language.translationKey()), "Missing English key " + language.translationKey());
            assertTrue(es.containsKey(language.translationKey()), "Missing Spanish key " + language.translationKey());
        }
        String[] requiredKeys = {
                "gui.gmodmodels.settings.title",
                "gui.gmodmodels.settings.language",
                "gui.gmodmodels.settings.language.hint",
                "gui.gmodmodels.settings.language.en_us",
                "gui.gmodmodels.settings.language.es_es",
                "gui.gmodmodels.settings.language.current",
                "gui.gmodmodels.settings.back",
                "gui.gmodmodels.status.undo_last",
                "gui.gmodmodels.status.despawn_all",
                "gui.gmodmodels.status.applied_playermodel",
                "gui.gmodmodels.status.reloaded_models",
                "gui.gmodmodels.status.open_folder_failed",
                "gui.gmodmodels.status.missing_gma",
                "gui.gmodmodels.status.missing_model",
                "gui.gmodmodels.skins.prev",
                "gui.gmodmodels.skins.next",
                "gui.gmodmodels.skins.label",
                "gui.gmodmodels.skins.label_selected",
                "gui.gmodmodels.bodygroup.entry",
                "gui.gmodmodels.color.red",
                "gui.gmodmodels.color.green",
                "gui.gmodmodels.color.blue",
                "gui.gmodmodels.pose_scale.scale",
                "gui.gmodmodels.look",
                "gui.gmodmodels.frozen",
                "gui.gmodmodels.sequence.label",
                "gui.gmodmodels.sequence.label_selected",
                "gui.gmodmodels.entity.tag",
                "gui.gmodmodels.preview.unavailable",
                "gui.gmodmodels.preview.vanilla",
                "gui.gmodmodels.bodygroups.none",
                "gui.gmodmodels.flexes.none",
                "gui.gmodmodels.weapon.slot_label",
                "gui.gmodmodels.weapon.slot_label_selected",
                "gui.gmodmodels.configuration.unit_ms",
                "gui.gmodmodels.weapon.mode_auto_set",
                "gui.gmodmodels.weapon.mode_melee_short",
                "gui.gmodmodels.weapon.mode_ranged_short",
                "gui.gmodmodels.weapon.info.manual",
                "gui.gmodmodels.weapon.info.auto",
                "gui.gmodmodels.weapon.info.same_model",
                "gui.gmodmodels.origin.builtin",
                "gui.gmodmodels.origin.other",
                "gui.gmodmodels.emote.category.fortnite",
                "gui.gmodmodels.emote.category.mmd",
                "gui.gmodmodels.emote.category.pubg",
                "gui.gmodmodels.emote.category.mixamo",
                "gui.gmodmodels.emote.category.gmod",
                "gui.gmodmodels.emote.category.tf2",
                "gui.gmodmodels.emote.category.label",
                "gui.gmodmodels.emote.import.gma_missing",
                "gui.gmodmodels.emote.import.not_archive",
                "gui.gmodmodels.emote.import.invalid_bin",
                "gui.gmodmodels.emote.import.folder_missing",
                "gui.gmodmodels.emote.import.target_null",
                "gui.gmodmodels.emote.import.target_create_failed",
                "tooltip.gmodmodels.weapon.projectile.bullet",
                "tooltip.gmodmodels.weapon.projectile.heavy_bullet",
                "tooltip.gmodmodels.weapon.projectile.shotgun_pellet",
                "tooltip.gmodmodels.weapon.projectile.rocket",
                "tooltip.gmodmodels.weapon.projectile.grenade",
                "tooltip.gmodmodels.weapon.projectile.bolt",
                "tooltip.gmodmodels.weapon.projectile.energy",
                "command.gmodmodels.emote.list_item",
                "command.gmodmodels.emote.list_more",
                "command.gmodmodels.emote.list_category_general",
                "screen.gmodmodels.figure_editor.model.default",
                "screen.gmodmodels.figure_editor.skin.selector.left",
                "screen.gmodmodels.figure_editor.skin.selector.right",
                "screen.gmodmodels.figure_editor.emote.right_tag.active",
                "tooltip.gmodmodels.weapon.mode.ranged"
        };
        for (String key : requiredKeys) {
            assertTrue(en.containsKey(key), "Missing English key " + key);
            assertTrue(es.containsKey(key), "Missing Spanish key " + key);
        }
    }

    @Test
    void effectiveMapMergesEnglishFallbackAndOnlyContainsModKeys() {
        Map<String, String> effective = ModTranslations.effectiveMap(ModLanguage.ES_ES);
        assertEquals("Idioma del mod", effective.get("gmodmodels.configuration.language"));
        assertEquals("Configuración", effective.get("gui.gmodmodels.settings"));
        for (String key : effective.keySet()) {
            assertTrue(ModTranslations.isModKey(key), "Unexpected non-mod key: " + key);
        }
        assertTrue(ModTranslations.effectiveMap(ModLanguage.EN_US).containsKey("gui.gmodmodels.close"));
        assertTrue(effective.containsKey("gui.gmodmodels.close"));
    }

    @Test
    void isModKeyOnlyMatchesModNamespaces() {
        assertTrue(ModTranslations.isModKey("gui.gmodmodels.close"));
        assertTrue(ModTranslations.isModKey("gmodmodels.configuration.language"));
        assertTrue(ModTranslations.isModKey("key.gmodmodels.open_selector"));
        assertTrue(ModTranslations.isModKey("itemGroup.gmodmodels"));
        assertFalse(ModTranslations.isModKey("menu.singleplayer"));
        assertFalse(ModTranslations.isModKey(null));
    }
}
