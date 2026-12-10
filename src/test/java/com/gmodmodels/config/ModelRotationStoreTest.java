package com.gmodmodels.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelRotationStoreTest {
    @Test
    void storesIndependentPerModelRotationsAndPersistsAcrossReload(@TempDir Path tempDir) {
        Path file = tempDir.resolve("config").resolve("gmodmodels-rotations.json");
        ModelRotationStore store = new ModelRotationStore(file);

        store.setRotation("pack/model_a", 90.0f);
        store.setRotation("pack/model_b", -90.0f);
        store.setRotation("pack/model_c", 0.0f);

        assertEquals(90.0f, store.getRotation("pack/model_a"), 1e-6f);
        assertEquals(-90.0f, store.getRotation("pack/model_b"), 1e-6f);
        assertEquals(0.0f, store.getRotation("pack/model_c"), 1e-6f);
        assertTrue(store.hasRotation("pack/model_a"));
        assertTrue(store.hasRotation("pack/model_b"));
        assertFalse(store.hasRotation("pack/model_c"));

        store.saveIfDirty();
        assertTrue(Files.isRegularFile(file));

        ModelRotationStore reloaded = new ModelRotationStore(file);
        assertEquals(90.0f, reloaded.getRotation("PACK/MODEL_A"), 1e-6f);
        assertEquals(-90.0f, reloaded.getRotation("pack/model_b"), 1e-6f);
        assertEquals(0.0f, reloaded.getRotation("pack/model_c"), 1e-6f);
        assertEquals(Map.of("pack/model_a", 90.0f, "pack/model_b", -90.0f), reloaded.snapshot());
    }

    @Test
    void wrapsNormalizesCaseClearsOnZeroAndIgnoresBlankKeys(@TempDir Path tempDir) {
        Path file = tempDir.resolve("rotations.json");
        ModelRotationStore store = new ModelRotationStore(file);

        store.setRotation("", 90.0f);
        store.setRotation("   ", 45.0f);
        store.setRotation(null, 180.0f);
        assertTrue(store.snapshot().isEmpty());

        store.setRotation("Custom/Hero", 270.0f);
        assertEquals(-90.0f, store.getRotation("custom/hero"), 1e-6f);
        assertTrue(store.hasRotation("CUSTOM/HERO"));

        store.setRotation("custom/hero", 360.0f);
        assertFalse(store.hasRotation("custom/hero"));
        assertEquals(0.0f, store.getRotation("custom/hero"), 1e-6f);

        store.setRotation("custom/hero", 180.0f);
        assertEquals(180.0f, store.getRotation("custom/hero"), 1e-6f);

        store.setRotation("custom/hero", -0.0f);
        assertFalse(store.hasRotation("custom/hero"));

        store.setRotation("custom/hero", 45.0f);
        store.setRotation("custom/hero", 0.0f);
        assertFalse(store.hasRotation("custom/hero"));
        assertTrue(store.snapshot().isEmpty());
    }
}
