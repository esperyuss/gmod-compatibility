package com.gmodmodels.api;

import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GModWeaponConfigTest {

    @Test
    void clampsFieldsAndRoundTripsCodecAndStreamCodec() {
        GModWeaponConfig config = GModWeaponConfig.DEFAULT
                .withModelId("dh2/weapons/dh2_sword")
                .withWorldModelId("dh2/weapons/w_dh2_sword")
                .withCategoryOverride(WeaponCategory.RANGED)
                .withMeleeDamage(999.0f)
                .withMeleeAttackSpeed(0.1f)
                .withRangedDamage(-5.0f)
                .withFireRateRps(100.0f)
                .withSkin(-3)
                .withBodygroup("scope", 2)
                .withViewmodelScale(5.0f)
                .withWorldmodelScale(0.05f);

        assertTrue(config.isConfigured());
        assertTrue(config.isRanged());
        assertFalse(config.isMelee());
        assertTrue(config.manualCategory());
        assertEquals("dh2/weapons/w_dh2_sword", config.effectiveWorldModelId());
        assertEquals(GModWeaponConfig.MAX_MELEE_DAMAGE, config.meleeDamage(), 1e-6f);
        assertEquals(GModWeaponConfig.MIN_MELEE_ATTACK_SPEED, config.meleeAttackSpeed(), 1e-6f);
        assertEquals(GModWeaponConfig.MIN_RANGED_DAMAGE, config.rangedDamage(), 1e-6f);
        assertEquals(GModWeaponConfig.MAX_FIRE_RATE_RPS, config.fireRateRps(), 1e-6f);
        assertEquals(0, config.skin());
        assertEquals(2, config.bodygroups().get("scope"));
        assertEquals(GModWeaponConfig.MAX_SCALE, config.viewmodelScale(), 1e-6f);
        assertEquals(GModWeaponConfig.MIN_SCALE, config.worldmodelScale(), 1e-6f);
        assertEquals(1, config.fireIntervalTicks());
        assertThrows(UnsupportedOperationException.class, () -> config.bodygroups().put("x", 1));

        // JSON CODEC round-trip
        var encoded = GModWeaponConfig.CODEC.encodeStart(JsonOps.INSTANCE, config).getOrThrow();
        GModWeaponConfig decodedJson = GModWeaponConfig.CODEC.decode(JsonOps.INSTANCE, encoded).getOrThrow().getFirst();
        assertEquals(config, decodedJson);

        // StreamCodec round-trip
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        GModWeaponConfig.STREAM_CODEC.encode(buf, config);
        GModWeaponConfig decodedBuf = GModWeaponConfig.STREAM_CODEC.decode(buf);
        assertEquals(config, decodedBuf);
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void rejectsOversizedBodygroupMapOnStreamDecode() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        buf.writeUtf("m");
        buf.writeUtf("");
        WeaponCategory.STREAM_CODEC.encode(buf, WeaponCategory.MELEE);
        buf.writeBoolean(false);
        buf.writeFloat(7.0f);
        buf.writeFloat(1.6f);
        buf.writeFloat(4.0f);
        buf.writeFloat(8.0f);
        buf.writeVarInt(0);
        buf.writeVarInt(GModWeaponConfig.MAX_MAP_ENTRIES + 1);

        assertThrows(DecoderException.class, () -> GModWeaponConfig.STREAM_CODEC.decode(buf));
    }

    @Test
    void enumsParseAndFallbackSafely() {
        assertEquals(WeaponCategory.MELEE, WeaponCategory.fromName("melee"));
        assertEquals(WeaponCategory.RANGED, WeaponCategory.fromName("RANGED"));
        assertEquals(WeaponCategory.RANGED, WeaponCategory.fromName("gun"));
        assertEquals(WeaponCategory.MELEE, WeaponCategory.fromName("unknown"));
        assertEquals(WeaponCategory.RANGED, WeaponCategory.MELEE.next());
        assertEquals(WeaponCategory.MELEE, WeaponCategory.RANGED.next());

        assertEquals(WeaponAnimSlot.PRIMARY_ATTACK, WeaponAnimSlot.fromName("primary_attack"));
        assertEquals(WeaponAnimSlot.BLOCK_CROUCH_START, WeaponAnimSlot.fromName("BLOCK_CROUCH_START"));
        assertEquals(WeaponAnimSlot.CUSTOM, WeaponAnimSlot.fromName("not_a_slot"));
        assertTrue(WeaponAnimSlot.IDLE.isLoopingByDefault());
        assertFalse(WeaponAnimSlot.PRIMARY_ATTACK.isLoopingByDefault());

        // Caps bodygroup entries at MAX_MAP_ENTRIES
        Map<String, Integer> huge = new LinkedHashMap<>();
        for (int i = 0; i < GModWeaponConfig.MAX_MAP_ENTRIES + 20; i++) {
            huge.put("bg_" + i, i);
        }
        GModWeaponConfig capped = GModWeaponConfig.DEFAULT.withBodygroups(huge);
        assertEquals(GModWeaponConfig.MAX_MAP_ENTRIES, capped.bodygroups().size());
    }
}
