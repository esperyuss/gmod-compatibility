package com.gmodmodels.api;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable weapon configuration stored on a {@code GModWeaponItem} stack and synchronized over the network.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public record GModWeaponConfig(
        String modelId,
        String worldModelId,
        WeaponCategory category,
        boolean manualCategory,
        float meleeDamage,
        float meleeAttackSpeed,
        float rangedDamage,
        float fireRateRps,
        int skin,
        Map<String, Integer> bodygroups,
        float viewmodelScale,
        float worldmodelScale
) {
    public static final float DEFAULT_MELEE_DAMAGE = 7.0f;
    public static final float MIN_MELEE_DAMAGE = 1.0f;
    public static final float MAX_MELEE_DAMAGE = 200.0f;

    public static final float DEFAULT_MELEE_ATTACK_SPEED = 1.6f;
    public static final float MIN_MELEE_ATTACK_SPEED = 0.5f;
    public static final float MAX_MELEE_ATTACK_SPEED = 10.0f;

    public static final float DEFAULT_RANGED_DAMAGE = 4.0f;
    public static final float MIN_RANGED_DAMAGE = 0.5f;
    public static final float MAX_RANGED_DAMAGE = 200.0f;

    public static final float DEFAULT_FIRE_RATE_RPS = 8.0f;
    public static final float MIN_FIRE_RATE_RPS = 0.5f;
    public static final float MAX_FIRE_RATE_RPS = 20.0f;

    public static final float DEFAULT_SCALE = 1.0f;
    public static final float MIN_SCALE = 0.25f;
    public static final float MAX_SCALE = 3.0f;

    public static final int MAX_MAP_ENTRIES = 128;
    private static final int MAX_STRING_LENGTH = 256;

    public static final GModWeaponConfig DEFAULT = new GModWeaponConfig(
            "",
            "",
            WeaponCategory.MELEE,
            false,
            DEFAULT_MELEE_DAMAGE,
            DEFAULT_MELEE_ATTACK_SPEED,
            DEFAULT_RANGED_DAMAGE,
            DEFAULT_FIRE_RATE_RPS,
            0,
            Map.of(),
            DEFAULT_SCALE,
            DEFAULT_SCALE
    );

    public static final Codec<GModWeaponConfig> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("modelId", "").forGetter(GModWeaponConfig::modelId),
            Codec.STRING.optionalFieldOf("worldModelId", "").forGetter(GModWeaponConfig::worldModelId),
            WeaponCategory.CODEC.optionalFieldOf("category", WeaponCategory.MELEE).forGetter(GModWeaponConfig::category),
            Codec.BOOL.optionalFieldOf("manualCategory", false).forGetter(GModWeaponConfig::manualCategory),
            Codec.FLOAT.optionalFieldOf("meleeDamage", DEFAULT_MELEE_DAMAGE).forGetter(GModWeaponConfig::meleeDamage),
            Codec.FLOAT.optionalFieldOf("meleeAttackSpeed", DEFAULT_MELEE_ATTACK_SPEED).forGetter(GModWeaponConfig::meleeAttackSpeed),
            Codec.FLOAT.optionalFieldOf("rangedDamage", DEFAULT_RANGED_DAMAGE).forGetter(GModWeaponConfig::rangedDamage),
            Codec.FLOAT.optionalFieldOf("fireRateRps", DEFAULT_FIRE_RATE_RPS).forGetter(GModWeaponConfig::fireRateRps),
            Codec.INT.optionalFieldOf("skin", 0).forGetter(GModWeaponConfig::skin),
            Codec.unboundedMap(Codec.STRING, Codec.INT).optionalFieldOf("bodygroups", Map.of()).forGetter(GModWeaponConfig::bodygroups),
            Codec.FLOAT.optionalFieldOf("viewmodelScale", DEFAULT_SCALE).forGetter(GModWeaponConfig::viewmodelScale),
            Codec.FLOAT.optionalFieldOf("worldmodelScale", DEFAULT_SCALE).forGetter(GModWeaponConfig::worldmodelScale)
    ).apply(instance, GModWeaponConfig::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, GModWeaponConfig> STREAM_CODEC =
            StreamCodec.of(GModWeaponConfig::encode, GModWeaponConfig::decode);

    public GModWeaponConfig {
        modelId = sanitizeString(modelId);
        worldModelId = sanitizeString(worldModelId);
        category = category != null ? category : WeaponCategory.MELEE;
        meleeDamage = clampMeleeDamage(meleeDamage);
        meleeAttackSpeed = clampMeleeAttackSpeed(meleeAttackSpeed);
        rangedDamage = clampRangedDamage(rangedDamage);
        fireRateRps = clampFireRateRps(fireRateRps);
        skin = Math.max(0, skin);
        bodygroups = copyBodygroups(bodygroups);
        viewmodelScale = clampScale(viewmodelScale);
        worldmodelScale = clampScale(worldmodelScale);
    }

    public boolean isConfigured() {
        return !modelId.isBlank();
    }

    public boolean isMelee() {
        return category == WeaponCategory.MELEE;
    }

    public boolean isRanged() {
        return category == WeaponCategory.RANGED;
    }

    public String effectiveWorldModelId() {
        return !worldModelId.isBlank() ? worldModelId : modelId;
    }

    public float fireIntervalSeconds() {
        return 1.0f / fireRateRps;
    }

    public int fireIntervalTicks() {
        return Math.max(1, Math.round(20.0f / fireRateRps));
    }

    public GModWeaponConfig withModelId(@Nullable String modelId) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withWorldModelId(@Nullable String worldModelId) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withCategory(@Nullable WeaponCategory category) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withManualCategory(boolean manualCategory) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withCategoryOverride(@Nullable WeaponCategory category) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, true,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withAutoCategory(@Nullable WeaponCategory detectedCategory) {
        return new GModWeaponConfig(
                modelId, worldModelId, detectedCategory, false,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withMeleeDamage(float meleeDamage) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withMeleeAttackSpeed(float meleeAttackSpeed) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withRangedDamage(float rangedDamage) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withFireRateRps(float fireRateRps) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withSkin(int skin) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withBodygroup(@Nullable String name, int subModelIndex) {
        if (name == null || name.isBlank()) {
            return this;
        }
        Map<String, Integer> updated = new LinkedHashMap<>(bodygroups);
        updated.put(name, Math.max(0, subModelIndex));
        return withBodygroups(updated);
    }

    public GModWeaponConfig withBodygroups(@Nullable Map<String, Integer> bodygroups) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withViewmodelScale(float viewmodelScale) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public GModWeaponConfig withWorldmodelScale(float worldmodelScale) {
        return new GModWeaponConfig(
                modelId, worldModelId, category, manualCategory,
                meleeDamage, meleeAttackSpeed, rangedDamage, fireRateRps,
                skin, bodygroups, viewmodelScale, worldmodelScale
        );
    }

    public static float clampMeleeDamage(float value) {
        return clamp(value, MIN_MELEE_DAMAGE, MAX_MELEE_DAMAGE, DEFAULT_MELEE_DAMAGE);
    }

    public static float clampMeleeAttackSpeed(float value) {
        return clamp(value, MIN_MELEE_ATTACK_SPEED, MAX_MELEE_ATTACK_SPEED, DEFAULT_MELEE_ATTACK_SPEED);
    }

    public static float clampRangedDamage(float value) {
        return clamp(value, MIN_RANGED_DAMAGE, MAX_RANGED_DAMAGE, DEFAULT_RANGED_DAMAGE);
    }

    public static float clampFireRateRps(float value) {
        return clamp(value, MIN_FIRE_RATE_RPS, MAX_FIRE_RATE_RPS, DEFAULT_FIRE_RATE_RPS);
    }

    public static float clampScale(float value) {
        return clamp(value, MIN_SCALE, MAX_SCALE, DEFAULT_SCALE);
    }

    private static float clamp(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static String sanitizeString(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.length() > MAX_STRING_LENGTH ? trimmed.substring(0, MAX_STRING_LENGTH) : trimmed;
    }

    private static Map<String, Integer> copyBodygroups(@Nullable Map<String, Integer> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> copy = new LinkedHashMap<>(Math.min(input.size(), MAX_MAP_ENTRIES));
        for (Map.Entry<String, Integer> entry : input.entrySet()) {
            if (copy.size() >= MAX_MAP_ENTRIES) {
                break;
            }
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                copy.put(sanitizeString(entry.getKey()), Math.max(0, entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void encode(RegistryFriendlyByteBuf buf, GModWeaponConfig value) {
        GModWeaponConfig cfg = value != null ? value : DEFAULT;
        buf.writeUtf(cfg.modelId, MAX_STRING_LENGTH);
        buf.writeUtf(cfg.worldModelId, MAX_STRING_LENGTH);
        WeaponCategory.STREAM_CODEC.encode(buf, cfg.category);
        buf.writeBoolean(cfg.manualCategory);
        buf.writeFloat(cfg.meleeDamage);
        buf.writeFloat(cfg.meleeAttackSpeed);
        buf.writeFloat(cfg.rangedDamage);
        buf.writeFloat(cfg.fireRateRps);
        buf.writeVarInt(cfg.skin);

        int bgCount = Math.min(cfg.bodygroups.size(), MAX_MAP_ENTRIES);
        buf.writeVarInt(bgCount);
        int written = 0;
        for (Map.Entry<String, Integer> entry : cfg.bodygroups.entrySet()) {
            if (written++ >= bgCount) {
                break;
            }
            buf.writeUtf(entry.getKey(), MAX_STRING_LENGTH);
            buf.writeVarInt(entry.getValue());
        }

        buf.writeFloat(cfg.viewmodelScale);
        buf.writeFloat(cfg.worldmodelScale);
    }

    private static GModWeaponConfig decode(RegistryFriendlyByteBuf buf) {
        String modelId = buf.readUtf(MAX_STRING_LENGTH);
        String worldModelId = buf.readUtf(MAX_STRING_LENGTH);
        WeaponCategory category = WeaponCategory.STREAM_CODEC.decode(buf);
        boolean manualCategory = buf.readBoolean();
        float meleeDamage = buf.readFloat();
        float meleeAttackSpeed = buf.readFloat();
        float rangedDamage = buf.readFloat();
        float fireRateRps = buf.readFloat();
        int skin = buf.readVarInt();

        int bgCount = buf.readVarInt();
        if (bgCount < 0 || bgCount > MAX_MAP_ENTRIES) {
            throw new DecoderException("Weapon bodygroup map exceeds max entries: " + bgCount);
        }
        Map<String, Integer> bodygroups = new LinkedHashMap<>(bgCount);
        for (int i = 0; i < bgCount; i++) {
            String key = buf.readUtf(MAX_STRING_LENGTH);
            int val = buf.readVarInt();
            bodygroups.put(key, val);
        }

        float viewmodelScale = buf.readFloat();
        float worldmodelScale = buf.readFloat();

        return new GModWeaponConfig(
                modelId,
                worldModelId,
                category,
                manualCategory,
                meleeDamage,
                meleeAttackSpeed,
                rangedDamage,
                fireRateRps,
                skin,
                bodygroups,
                viewmodelScale,
                worldmodelScale
        );
    }
}
