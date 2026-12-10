package com.gmodmodels.common.registry;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.config.ModelRotationStore;
import com.mojang.serialization.Codec;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent NeoForge entity attachments for player Source model appearances and per-model rotation offsets.
 */
public final class ModAttachments {
    private static final int MAX_ROTATION_ENTRIES = ModelRotationStore.MAX_ENTRIES;

    public static final DeferredRegister<AttachmentType<?>> ATTACHMENT_TYPES =
            DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, GModModelsMod.MOD_ID);

    public static final DeferredHolder<AttachmentType<?>, AttachmentType<ModelAppearanceConfig>> PLAYER_APPEARANCE =
            ATTACHMENT_TYPES.register("player_appearance", () ->
                    AttachmentType.builder(() -> ModelAppearanceConfig.DEFAULT)
                            .serialize(ModelAppearanceConfig.CODEC)
                            .copyOnDeath()
                            .build());

    public static final DeferredHolder<AttachmentType<?>, AttachmentType<Map<String, Float>>> PLAYER_MODEL_ROTATIONS =
            ATTACHMENT_TYPES.register("player_model_rotations", () ->
                    AttachmentType.<Map<String, Float>>builder(Map::of)
                            .serialize(Codec.unboundedMap(Codec.STRING, Codec.FLOAT)
                                    .xmap(ModAttachments::sanitizeRotationMap, map -> map))
                            .copyOnDeath()
                            .build());

    private ModAttachments() {
    }

    public static void register(IEventBus modBus) {
        ATTACHMENT_TYPES.register(modBus);
    }

    /**
     * Returns the player's current {@link ModelAppearanceConfig}, or {@link ModelAppearanceConfig#DEFAULT} if unset.
     */
    public static ModelAppearanceConfig getPlayerAppearance(Player player) {
        if (player == null) {
            return ModelAppearanceConfig.DEFAULT;
        }
        ModelAppearanceConfig config = player.getData(PLAYER_APPEARANCE);
        return config != null ? config : ModelAppearanceConfig.DEFAULT;
    }

    /**
     * Updates the player's {@link ModelAppearanceConfig} attachment.
     */
    public static void setPlayerAppearance(Player player, ModelAppearanceConfig config) {
        if (player == null) {
            return;
        }
        player.setData(PLAYER_APPEARANCE, config != null ? config : ModelAppearanceConfig.DEFAULT);
    }

    /**
     * Returns the player's stored per-model yaw rotation offset, or {@code 0.0f} if unset.
     */
    public static float getPlayerModelRotation(Player player, String modelId) {
        if (player == null) {
            return 0.0f;
        }
        String key = ModelRotationStore.normalizeKey(modelId);
        if (key.isEmpty()) {
            return 0.0f;
        }
        Map<String, Float> map = player.getData(PLAYER_MODEL_ROTATIONS);
        if (map == null || map.isEmpty()) {
            return 0.0f;
        }
        Float value = map.get(key);
        return value != null ? value : 0.0f;
    }

    /**
     * Updates or removes the player's per-model yaw rotation offset.
     */
    public static void setPlayerModelRotation(Player player, String modelId, float yawOffsetDeg) {
        if (player == null) {
            return;
        }
        String key = ModelRotationStore.normalizeKey(modelId);
        if (key.isEmpty()) {
            return;
        }
        Map<String, Float> existing = player.getData(PLAYER_MODEL_ROTATIONS);
        Map<String, Float> copy = existing != null ? new LinkedHashMap<>(existing) : new LinkedHashMap<>();
        float wrapped = ModelAppearanceConfig.wrapYawOffset(yawOffsetDeg);
        if (Math.abs(wrapped) < 0.01f) {
            copy.remove(key);
        } else if (copy.containsKey(key) || copy.size() < MAX_ROTATION_ENTRIES) {
            copy.put(key, wrapped);
        }
        player.setData(PLAYER_MODEL_ROTATIONS, copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy));
    }

    /**
     * Merges a batch of per-model rotations into the player's attachment (clearing keys set to {@code 0°}).
     */
    public static void mergePlayerModelRotations(Player player, Map<String, Float> rotations) {
        if (player == null || rotations == null || rotations.isEmpty()) {
            return;
        }
        Map<String, Float> existing = player.getData(PLAYER_MODEL_ROTATIONS);
        Map<String, Float> copy = existing != null ? new LinkedHashMap<>(existing) : new LinkedHashMap<>();
        for (Map.Entry<String, Float> entry : rotations.entrySet()) {
            String key = ModelRotationStore.normalizeKey(entry.getKey());
            Float raw = entry.getValue();
            if (key.isEmpty() || raw == null || !Float.isFinite(raw)) {
                continue;
            }
            float wrapped = ModelAppearanceConfig.wrapYawOffset(raw);
            if (Math.abs(wrapped) < 0.01f) {
                copy.remove(key);
            } else if (copy.containsKey(key) || copy.size() < MAX_ROTATION_ENTRIES) {
                copy.put(key, wrapped);
            }
        }
        player.setData(PLAYER_MODEL_ROTATIONS, copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy));
    }

    private static Map<String, Float> sanitizeRotationMap(Map<String, Float> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, Float> copy = new LinkedHashMap<>(Math.min(input.size(), MAX_ROTATION_ENTRIES));
        for (Map.Entry<String, Float> entry : input.entrySet()) {
            if (copy.size() >= MAX_ROTATION_ENTRIES) {
                break;
            }
            String key = ModelRotationStore.normalizeKey(entry.getKey());
            Float raw = entry.getValue();
            if (key.isEmpty() || raw == null || !Float.isFinite(raw)) {
                continue;
            }
            float wrapped = ModelAppearanceConfig.wrapYawOffset(raw);
            if (Math.abs(wrapped) >= 0.01f) {
                copy.put(key, wrapped);
            }
        }
        return copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
    }
}
