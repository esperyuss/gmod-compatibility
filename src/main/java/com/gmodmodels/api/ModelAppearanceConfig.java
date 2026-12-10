package com.gmodmodels.api;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable appearance configuration applied to a Source-rendered entity or player.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public record ModelAppearanceConfig(
        String modelId,
        int skin,
        Map<String, Integer> bodygroups,
        int playerColorRgb,
        Map<String, Float> flexWeights,
        float scale,
        String poseMode,
        String sequenceName,
        boolean lookAtPlayer,
        boolean frozen,
        float yawOffsetDeg
) {
    public static final int DEFAULT_PLAYER_COLOR_RGB = 0x3B9AE1;
    public static final float MIN_SCALE = 0.1f;
    public static final float MAX_SCALE = 5.0f;
    public static final int MAX_MAP_ENTRIES = 128;
    private static final int MAX_STRING_LENGTH = 256;

    public static final ModelAppearanceConfig DEFAULT = new ModelAppearanceConfig(
            "",
            0,
            Map.of(),
            DEFAULT_PLAYER_COLOR_RGB,
            Map.of(),
            1.0f,
            "AUTO",
            "",
            true,
            false,
            0.0f
    );

    public static final Codec<ModelAppearanceConfig> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("modelId", "").forGetter(ModelAppearanceConfig::modelId),
            Codec.INT.optionalFieldOf("skin", 0).forGetter(ModelAppearanceConfig::skin),
            Codec.unboundedMap(Codec.STRING, Codec.INT).optionalFieldOf("bodygroups", Map.of()).forGetter(ModelAppearanceConfig::bodygroups),
            Codec.INT.optionalFieldOf("playerColorRgb", DEFAULT_PLAYER_COLOR_RGB).forGetter(ModelAppearanceConfig::playerColorRgb),
            Codec.unboundedMap(Codec.STRING, Codec.FLOAT).optionalFieldOf("flexWeights", Map.of()).forGetter(ModelAppearanceConfig::flexWeights),
            Codec.FLOAT.optionalFieldOf("scale", 1.0f).forGetter(ModelAppearanceConfig::scale),
            Codec.STRING.optionalFieldOf("poseMode", "AUTO").forGetter(ModelAppearanceConfig::poseMode),
            Codec.STRING.optionalFieldOf("sequenceName", "").forGetter(ModelAppearanceConfig::sequenceName),
            Codec.BOOL.optionalFieldOf("lookAtPlayer", true).forGetter(ModelAppearanceConfig::lookAtPlayer),
            Codec.BOOL.optionalFieldOf("frozen", false).forGetter(ModelAppearanceConfig::frozen),
            Codec.FLOAT.optionalFieldOf("yawOffsetDeg", 0.0f).forGetter(ModelAppearanceConfig::yawOffsetDeg)
    ).apply(instance, ModelAppearanceConfig::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, ModelAppearanceConfig> STREAM_CODEC =
            StreamCodec.of(ModelAppearanceConfig::encode, ModelAppearanceConfig::decode);

    public ModelAppearanceConfig {
        modelId = modelId != null ? modelId : "";
        skin = Math.max(0, skin);
        bodygroups = copyBodygroups(bodygroups);
        playerColorRgb = playerColorRgb & 0x00FFFFFF;
        flexWeights = copyFlexWeights(flexWeights);
        scale = clampScale(scale);
        poseMode = (poseMode != null && !poseMode.isBlank()) ? poseMode : "AUTO";
        sequenceName = sequenceName != null ? sequenceName : "";
        yawOffsetDeg = wrapYawOffset(yawOffsetDeg);
    }

    /**
     * Backwards-compatible 10-argument constructor defaulting {@code yawOffsetDeg} to {@code 0.0f}.
     */
    public ModelAppearanceConfig(
            String modelId,
            int skin,
            Map<String, Integer> bodygroups,
            int playerColorRgb,
            Map<String, Float> flexWeights,
            float scale,
            String poseMode,
            String sequenceName,
            boolean lookAtPlayer,
            boolean frozen
    ) {
        this(modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, 0.0f);
    }

    public boolean isActive() {
        return !modelId.isBlank();
    }

    public ModelAppearanceConfig withModelId(String modelId) {
        String normalized = modelId != null ? modelId : "";
        boolean sameModel = !normalized.isBlank() && normalized.equalsIgnoreCase(this.modelId);
        float nextYawOffset = sameModel ? this.yawOffsetDeg : 0.0f;
        return new ModelAppearanceConfig(
                normalized, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, nextYawOffset
        );
    }

    public ModelAppearanceConfig withSkin(int skin) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withBodygroup(String bodygroupName, int subModelIndex) {
        if (bodygroupName == null || bodygroupName.isBlank()) {
            return this;
        }
        Map<String, Integer> updated = new LinkedHashMap<>(bodygroups);
        updated.put(bodygroupName, Math.max(0, subModelIndex));
        return new ModelAppearanceConfig(
                modelId, skin, updated, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withPlayerColorRgb(int playerColorRgb) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withFlexWeight(String flexName, float weight) {
        if (flexName == null || flexName.isBlank()) {
            return this;
        }
        Map<String, Float> updated = new LinkedHashMap<>(flexWeights);
        updated.put(flexName, clampWeight(weight));
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, updated, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withScale(float scale) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withPoseMode(String poseMode) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withSequenceName(String sequenceName) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withLookAtPlayer(boolean lookAtPlayer) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withFrozen(boolean frozen) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    public ModelAppearanceConfig withYawOffsetDeg(float yawOffsetDeg) {
        return new ModelAppearanceConfig(
                modelId, skin, bodygroups, playerColorRgb, flexWeights, scale, poseMode, sequenceName, lookAtPlayer, frozen, yawOffsetDeg
        );
    }

    private static Map<String, Integer> copyBodygroups(Map<String, Integer> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> copy = new LinkedHashMap<>(Math.min(input.size(), MAX_MAP_ENTRIES));
        for (Map.Entry<String, Integer> entry : input.entrySet()) {
            if (copy.size() >= MAX_MAP_ENTRIES) {
                break;
            }
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                copy.put(entry.getKey(), Math.max(0, entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Float> copyFlexWeights(Map<String, Float> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, Float> copy = new LinkedHashMap<>(Math.min(input.size(), MAX_MAP_ENTRIES));
        for (Map.Entry<String, Float> entry : input.entrySet()) {
            if (copy.size() >= MAX_MAP_ENTRIES) {
                break;
            }
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                copy.put(entry.getKey(), clampWeight(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static float clampScale(float value) {
        if (!Float.isFinite(value)) {
            return 1.0f;
        }
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, value));
    }

    private static float clampWeight(float value) {
        if (!Float.isFinite(value)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    public static float wrapYawOffset(float value) {
        if (!Float.isFinite(value)) {
            return 0.0f;
        }
        float wrapped = ((value % 360.0f) + 540.0f) % 360.0f - 180.0f;
        if (wrapped <= -180.0f + 1.0e-5f) {
            return 180.0f;
        }
        return Math.abs(wrapped) < 1.0e-6f ? 0.0f : wrapped;
    }

    private static void encode(RegistryFriendlyByteBuf buf, ModelAppearanceConfig value) {
        ModelAppearanceConfig cfg = value != null ? value : DEFAULT;
        buf.writeUtf(cfg.modelId, MAX_STRING_LENGTH);
        buf.writeVarInt(cfg.skin);

        int bgCount = Math.min(cfg.bodygroups.size(), MAX_MAP_ENTRIES);
        buf.writeVarInt(bgCount);
        int writtenBg = 0;
        for (Map.Entry<String, Integer> entry : cfg.bodygroups.entrySet()) {
            if (writtenBg++ >= bgCount) {
                break;
            }
            buf.writeUtf(entry.getKey(), MAX_STRING_LENGTH);
            buf.writeVarInt(entry.getValue());
        }

        buf.writeInt(cfg.playerColorRgb);

        int flexCount = Math.min(cfg.flexWeights.size(), MAX_MAP_ENTRIES);
        buf.writeVarInt(flexCount);
        int writtenFlex = 0;
        for (Map.Entry<String, Float> entry : cfg.flexWeights.entrySet()) {
            if (writtenFlex++ >= flexCount) {
                break;
            }
            buf.writeUtf(entry.getKey(), MAX_STRING_LENGTH);
            buf.writeFloat(entry.getValue());
        }

        buf.writeFloat(cfg.scale);
        buf.writeUtf(cfg.poseMode, MAX_STRING_LENGTH);
        buf.writeUtf(cfg.sequenceName, MAX_STRING_LENGTH);
        buf.writeBoolean(cfg.lookAtPlayer);
        buf.writeBoolean(cfg.frozen);
        buf.writeFloat(cfg.yawOffsetDeg);
    }

    private static ModelAppearanceConfig decode(RegistryFriendlyByteBuf buf) {
        String modelId = buf.readUtf(MAX_STRING_LENGTH);
        int skin = buf.readVarInt();

        int bgCount = buf.readVarInt();
        if (bgCount < 0 || bgCount > MAX_MAP_ENTRIES) {
            throw new DecoderException("Bodygroup map exceeds max entries: " + bgCount);
        }
        Map<String, Integer> bodygroups = new LinkedHashMap<>(bgCount);
        for (int i = 0; i < bgCount; i++) {
            String key = buf.readUtf(MAX_STRING_LENGTH);
            int val = buf.readVarInt();
            bodygroups.put(key, val);
        }

        int playerColorRgb = buf.readInt();

        int flexCount = buf.readVarInt();
        if (flexCount < 0 || flexCount > MAX_MAP_ENTRIES) {
            throw new DecoderException("Flex weight map exceeds max entries: " + flexCount);
        }
        Map<String, Float> flexWeights = new LinkedHashMap<>(flexCount);
        for (int i = 0; i < flexCount; i++) {
            String key = buf.readUtf(MAX_STRING_LENGTH);
            float val = buf.readFloat();
            flexWeights.put(key, val);
        }

        float scale = buf.readFloat();
        String poseMode = buf.readUtf(MAX_STRING_LENGTH);
        String sequenceName = buf.readUtf(MAX_STRING_LENGTH);
        boolean lookAtPlayer = buf.readBoolean();
        boolean frozen = buf.readBoolean();
        float yawOffsetDeg = buf.readFloat();

        return new ModelAppearanceConfig(
                modelId,
                skin,
                bodygroups,
                playerColorRgb,
                flexWeights,
                scale,
                poseMode,
                sequenceName,
                lookAtPlayer,
                frozen,
                yawOffsetDeg
        );
    }
}
