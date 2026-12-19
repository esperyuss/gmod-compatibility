package com.gmodmodels.common.nextbot;

import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Runtime behavior and audio configuration for a spawned {@code GModNextbotEntity}.
 *
 * <p>100% dedicated-server safe and serializable via {@link CompoundTag}.
 */
public record NextbotConfig(
        String nextbotId,
        boolean chaseEnabled,
        float speed,
        float scale,
        float chaseRange,
        boolean attackEnabled,
        float attackDamage,
        boolean canJump,
        float jumpPower,
        boolean soundEnabled,
        float soundVolume,
        float soundRange
) {
    public static final float MIN_SPEED = 0.05f;
    public static final float MAX_SPEED = 1.5f;
    public static final float MIN_SCALE = 0.25f;
    public static final float MAX_SCALE = 4.0f;
    public static final float MIN_CHASE_RANGE = 4.0f;
    public static final float MAX_CHASE_RANGE = 800.0f;
    public static final float MIN_ATTACK_DAMAGE = 0.0f;
    public static final float MAX_ATTACK_DAMAGE = 100.0f;
    public static final float MIN_JUMP_POWER = 0.2f;
    public static final float MAX_JUMP_POWER = 1.5f;
    public static final float MIN_SOUND_VOLUME = 0.0f;
    public static final float MAX_SOUND_VOLUME = 2.0f;
    public static final float MIN_SOUND_RANGE = 4.0f;
    public static final float MAX_SOUND_RANGE = 96.0f;
    private static final int MAX_ID_LENGTH = 96;

    public static final NextbotConfig DEFAULT = new NextbotConfig(
            "",
            true,
            0.34f,
            1.0f,
            256.0f,
            true,
            20.0f,
            true,
            0.55f,
            true,
            1.0f,
            32.0f
    );

    public NextbotConfig {
        nextbotId = nextbotId != null ? nextbotId : "";
    }

    public static NextbotConfig sanitized(
            @Nullable String nextbotId,
            boolean chaseEnabled,
            float speed,
            float scale,
            float chaseRange,
            boolean attackEnabled,
            float attackDamage,
            boolean canJump,
            float jumpPower,
            boolean soundEnabled,
            float soundVolume,
            float soundRange
    ) {
        return new NextbotConfig(
                sanitizeId(nextbotId),
                chaseEnabled,
                clamp(speed, MIN_SPEED, MAX_SPEED, DEFAULT.speed),
                clamp(scale, MIN_SCALE, MAX_SCALE, DEFAULT.scale),
                clamp(chaseRange, MIN_CHASE_RANGE, MAX_CHASE_RANGE, DEFAULT.chaseRange),
                attackEnabled,
                clamp(attackDamage, MIN_ATTACK_DAMAGE, MAX_ATTACK_DAMAGE, DEFAULT.attackDamage),
                canJump,
                clamp(jumpPower, MIN_JUMP_POWER, MAX_JUMP_POWER, DEFAULT.jumpPower),
                soundEnabled,
                clamp(soundVolume, MIN_SOUND_VOLUME, MAX_SOUND_VOLUME, DEFAULT.soundVolume),
                clamp(soundRange, MIN_SOUND_RANGE, MAX_SOUND_RANGE, DEFAULT.soundRange)
        );
    }

    public NextbotConfig sanitized() {
        return sanitized(
                nextbotId,
                chaseEnabled,
                speed,
                scale,
                chaseRange,
                attackEnabled,
                attackDamage,
                canJump,
                jumpPower,
                soundEnabled,
                soundVolume,
                soundRange
        );
    }

    public CompoundTag toTag() {
        NextbotConfig safe = sanitized();
        CompoundTag tag = new CompoundTag();
        tag.putString("NextbotId", safe.nextbotId);
        tag.putBoolean("ChaseEnabled", safe.chaseEnabled);
        tag.putFloat("Speed", safe.speed);
        tag.putFloat("Scale", safe.scale);
        tag.putFloat("ChaseRange", safe.chaseRange);
        tag.putBoolean("AttackEnabled", safe.attackEnabled);
        tag.putFloat("AttackDamage", safe.attackDamage);
        tag.putBoolean("CanJump", safe.canJump);
        tag.putFloat("JumpPower", safe.jumpPower);
        tag.putBoolean("SoundEnabled", safe.soundEnabled);
        tag.putFloat("SoundVolume", safe.soundVolume);
        tag.putFloat("SoundRange", safe.soundRange);
        return tag;
    }

    public static NextbotConfig fromTag(@Nullable CompoundTag tag) {
        if (tag == null) {
            return DEFAULT;
        }
        return sanitized(
                tag.contains("NextbotId") ? tag.getString("NextbotId") : DEFAULT.nextbotId,
                tag.contains("ChaseEnabled") ? tag.getBoolean("ChaseEnabled") : DEFAULT.chaseEnabled,
                tag.contains("Speed") ? tag.getFloat("Speed") : DEFAULT.speed,
                tag.contains("Scale") ? tag.getFloat("Scale") : DEFAULT.scale,
                tag.contains("ChaseRange") ? tag.getFloat("ChaseRange") : DEFAULT.chaseRange,
                tag.contains("AttackEnabled") ? tag.getBoolean("AttackEnabled") : DEFAULT.attackEnabled,
                tag.contains("AttackDamage") ? tag.getFloat("AttackDamage") : DEFAULT.attackDamage,
                tag.contains("CanJump") ? tag.getBoolean("CanJump") : DEFAULT.canJump,
                tag.contains("JumpPower") ? tag.getFloat("JumpPower") : DEFAULT.jumpPower,
                tag.contains("SoundEnabled") ? tag.getBoolean("SoundEnabled") : DEFAULT.soundEnabled,
                tag.contains("SoundVolume") ? tag.getFloat("SoundVolume") : DEFAULT.soundVolume,
                tag.contains("SoundRange") ? tag.getFloat("SoundRange") : DEFAULT.soundRange
        );
    }

    public static String sanitizeId(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return "";
        }
        String lower = id.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(Math.min(lower.length(), MAX_ID_LENGTH));
        for (int i = 0; i < lower.length() && sb.length() < MAX_ID_LENGTH; i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            } else if (c == '.' && sb.length() > 0 && sb.charAt(sb.length() - 1) != '.') {
                sb.append(c);
            } else if (c == ' ' || c == '/' || c == '\\' || c == ':') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') {
                    sb.append('_');
                }
            }
        }
        String cleaned = sb.toString();
        while (cleaned.startsWith("_") || cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1);
        }
        while (cleaned.endsWith("_") || cleaned.endsWith(".")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        return cleaned;
    }

    public static NextbotConfig defaultFor(@Nullable NextbotDefinition def) {
        if (def == null) {
            return DEFAULT;
        }
        float mappedSoundRange = clamp(def.musicCutoffDistanceUnits() * 0.032f, MIN_SOUND_RANGE, MAX_SOUND_RANGE, DEFAULT.soundRange);
        float mappedJumpPower = DEFAULT.jumpPower;
        if (def.defaultJumpHeightUnits() > 0.0f) {
            mappedJumpPower = clamp(0.55f * (def.defaultJumpHeightUnits() / 300.0f), MIN_JUMP_POWER, MAX_JUMP_POWER, DEFAULT.jumpPower);
        }
        return sanitized(
                def.id(),
                DEFAULT.chaseEnabled,
                def.defaultSpeedBlocksPerTick(),
                DEFAULT.scale,
                DEFAULT.chaseRange,
                DEFAULT.attackEnabled,
                DEFAULT.attackDamage,
                DEFAULT.canJump,
                mappedJumpPower,
                DEFAULT.soundEnabled,
                DEFAULT.soundVolume,
                mappedSoundRange
        );
    }

    private static float clamp(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }
}
