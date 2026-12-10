package com.gmodmodels.config;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.WeaponCategory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WeaponSettingsStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void persistsAndAppliesPerModelWeaponOverrides() {
        Path storePath = tempDir.resolve("gmodmodels-weapons.json");
        WeaponSettingsStore store = new WeaponSettingsStore(storePath);

        GModWeaponConfig meleeCustomized = GModWeaponConfig.DEFAULT
                .withModelId("Pack/Weapons/DH2_Sword")
                .withAutoCategory(WeaponCategory.MELEE)
                .withMeleeDamage(18.5f)
                .withMeleeAttackSpeed(2.4f)
                .withViewmodelScale(1.15f);
        store.saveFromConfig(meleeCustomized);

        GModWeaponConfig rangedForced = GModWeaponConfig.DEFAULT
                .withModelId("Pack/Weapons/Custom_Rifle")
                .withCategoryOverride(WeaponCategory.RANGED)
                .withRangedDamage(11.0f)
                .withFireRateRps(14.5f)
                .withWorldmodelScale(0.9f);
        store.saveFromConfig(rangedForced);

        // Reload from disk into a fresh store instance
        WeaponSettingsStore reloaded = new WeaponSettingsStore(storePath);
        assertTrue(reloaded.has("pack/weapons/dh2_sword"));
        assertTrue(reloaded.has("PACK/WEAPONS/CUSTOM_RIFLE"));

        // Auto-category entry preserves newly detected category while applying numeric overrides
        GModWeaponConfig baseDetectedRanged = GModWeaponConfig.DEFAULT
                .withModelId("pack/weapons/dh2_sword")
                .withAutoCategory(WeaponCategory.RANGED);
        GModWeaponConfig appliedAuto = reloaded.applyOverrides(baseDetectedRanged);
        assertFalse(appliedAuto.manualCategory());
        assertEquals(WeaponCategory.RANGED, appliedAuto.category());
        assertEquals(18.5f, appliedAuto.meleeDamage(), 1e-5f);
        assertEquals(2.4f, appliedAuto.meleeAttackSpeed(), 1e-5f);
        assertEquals(1.15f, appliedAuto.viewmodelScale(), 1e-5f);

        // Manual-category entry overrides detected category
        GModWeaponConfig baseDetectedMelee = GModWeaponConfig.DEFAULT
                .withModelId("pack/weapons/custom_rifle")
                .withAutoCategory(WeaponCategory.MELEE);
        GModWeaponConfig appliedManual = reloaded.applyOverrides(baseDetectedMelee);
        assertTrue(appliedManual.manualCategory());
        assertEquals(WeaponCategory.RANGED, appliedManual.category());
        assertEquals(11.0f, appliedManual.rangedDamage(), 1e-5f);
        assertEquals(14.5f, appliedManual.fireRateRps(), 1e-5f);
        assertEquals(0.9f, appliedManual.worldmodelScale(), 1e-5f);

        // Remove entry and persist
        reloaded.remove("pack/weapons/dh2_sword");
        reloaded.saveIfDirty();
        WeaponSettingsStore afterRemove = new WeaponSettingsStore(storePath);
        assertFalse(afterRemove.has("pack/weapons/dh2_sword"));
        assertTrue(afterRemove.has("pack/weapons/custom_rifle"));
    }
}
