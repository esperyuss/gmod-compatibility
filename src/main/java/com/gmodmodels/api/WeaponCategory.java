package com.gmodmodels.api;

import com.mojang.serialization.Codec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * High-level combat category for a Source/GMod weapon model.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public enum WeaponCategory {
    MELEE("melee"),
    RANGED("ranged");

    public static final Codec<WeaponCategory> CODEC =
            Codec.STRING.xmap(WeaponCategory::fromName, WeaponCategory::serializedName);

    public static final StreamCodec<RegistryFriendlyByteBuf, WeaponCategory> STREAM_CODEC =
            StreamCodec.of(
                    (buf, value) -> buf.writeVarInt((value != null ? value : MELEE).ordinal()),
                    buf -> {
                        int ordinal = buf.readVarInt();
                        WeaponCategory[] values = values();
                        return (ordinal >= 0 && ordinal < values.length) ? values[ordinal] : MELEE;
                    }
            );

    private final String serializedName;

    WeaponCategory(String serializedName) {
        this.serializedName = serializedName;
    }

    public String serializedName() {
        return serializedName;
    }

    public WeaponCategory next() {
        return this == MELEE ? RANGED : MELEE;
    }

    public static WeaponCategory fromName(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return MELEE;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "ranged", "gun", "firearm", "long", "long_range", "long-range" -> RANGED;
            default -> MELEE;
        };
    }
}
