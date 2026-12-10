package com.gmodmodels.api;

import com.mojang.serialization.Codec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Semantic animation slots covering all standard GMod/Source melee and ranged weapon sequences.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public enum WeaponAnimSlot {
    DRAW("draw", false),
    CROUCH_DRAW("crouch_draw", false),
    HOLSTER("holster", false),
    IDLE("idle", true),
    WALK("walk", true),
    CROUCH_START("crouch_start", false),
    CROUCH_IDLE("crouch_idle", true),
    CROUCH_WALK("crouch_walk", true),
    CROUCH_END("crouch_end", false),
    RUN_START("run_start", false),
    RUN_LOOP("run_loop", true),
    RUN_END("run_end", false),
    JUMP("jump", false),
    CROUCH_JUMP("crouch_jump", false),
    PRIMARY_ATTACK("primary_attack", false),
    CROUCH_ATTACK("crouch_attack", false),
    PRIMARY_HIT("primary_hit", false),
    SECONDARY_ATTACK("secondary_attack", false),
    LUNGE_START("lunge_start", false),
    LUNGE("lunge", false),
    BLOCK_START("block_start", false),
    BLOCK_LOOP("block_loop", true),
    BLOCK_END("block_end", false),
    BLOCK_CROUCH_START("block_crouch_start", false),
    BLOCK_HIT("block_hit", false),
    BLOCK_CROUCH_END("block_crouch_end", false),
    RELOAD("reload", false),
    INSPECT("inspect", false),
    CUSTOM("custom", false);

    public static final Codec<WeaponAnimSlot> CODEC =
            Codec.STRING.xmap(WeaponAnimSlot::fromName, WeaponAnimSlot::serializedName);

    public static final StreamCodec<RegistryFriendlyByteBuf, WeaponAnimSlot> STREAM_CODEC =
            StreamCodec.of(
                    (buf, value) -> buf.writeVarInt((value != null ? value : CUSTOM).ordinal()),
                    buf -> {
                        int ordinal = buf.readVarInt();
                        WeaponAnimSlot[] values = values();
                        return (ordinal >= 0 && ordinal < values.length) ? values[ordinal] : CUSTOM;
                    }
            );

    private final String serializedName;
    private final boolean loopingByDefault;

    WeaponAnimSlot(String serializedName, boolean loopingByDefault) {
        this.serializedName = serializedName;
        this.loopingByDefault = loopingByDefault;
    }

    public String serializedName() {
        return serializedName;
    }

    public boolean isLoopingByDefault() {
        return loopingByDefault;
    }

    public static WeaponAnimSlot fromName(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return CUSTOM;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (WeaponAnimSlot slot : values()) {
            if (slot.serializedName.equals(norm) || slot.name().equalsIgnoreCase(norm)) {
                return slot;
            }
        }
        return CUSTOM;
    }
}
