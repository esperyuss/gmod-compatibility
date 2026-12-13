package com.gmodmodels.common.weapon;

import com.gmodmodels.common.weapon.WeaponProjectileSpec.ProjectileKind;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.mdl.MdlParser;
import com.gmodmodels.source.vfs.SourceVfs;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WeaponProjectileSpecTest {

    @TempDir
    Path tempDir;

    @Test
    void parsesFarCryProjectileBasedAndEntityInheritanceCleanly() throws Exception {
        Path addonDir = tempDir.resolve("farcry_syn");
        writeMinimalRenderableMdl(addonDir, "models/tak/farcry/v_rlx9157.mdl");
        writeMinimalRenderableMdl(addonDir, "models/tak/farcry/projectiles/rocket_rlx.mdl");
        writeMinimalRenderableMdl(addonDir, "models/tak/farcry/v_ag36.mdl");
        writeMinimalRenderableMdl(addonDir, "models/tak/farcry/projectiles/grenade_ag36.mdl");

        Files.createDirectories(addonDir.resolve("lua/entities/entity_fc_launcher_base"));
        Files.writeString(addonDir.resolve("lua/entities/entity_fc_launcher_base/shared.lua"), """
                ENT.Base = "base_anim"
                ENT.ProjectileModel = "models/Items/AR2_Grenade.mdl"
                ENT.AffectedByGravity = true
                """);
        Files.writeString(addonDir.resolve("lua/entities/proj_fc_rocket.lua"), """
                ENT.Base = "entity_fc_launcher_base"
                ENT.ProjectileModel = "models/tak/farcry/projectiles/rocket_rlx.mdl"
                ENT.AffectedByGravity = false
                """);
        Files.createDirectories(addonDir.resolve("lua/weapons"));
        Files.writeString(addonDir.resolve("lua/weapons/weapon_fc_rlx.lua"), """
                SWEP.WorldModel = "models/tak/farcry/w_rlx.mdl"
                SWEP.ViewModel = "models/tak/farcry/v_rlx9157.mdl"
                SWEP.Primary.Ammo = "RPG_Round"
                SWEP.Primary.AmmoCustom = "fc_rocket"
                SWEP.Primary.ProjectileBased = 1
                SWEP.ProjectileName = "proj_fc_rocket"
                SWEP.Primary.ProjectileRadius = 8
                """);
        Files.writeString(addonDir.resolve("lua/weapons/weapon_fc_ag36.lua"), """
                SWEP.WorldModel = "models/tak/farcry/w_ag36.mdl"
                SWEP.ViewModel = "models/tak/farcry/v_ag36.mdl"
                SWEP.Primary.Ammo = "ar2"
                SWEP.Primary.AmmoCustom = "fc_assault"
                SWEP.Primary.ProjectileBased = 0
                SWEP.ProjectileName = "proj_fc_ag36grenade"
                SWEP.Primary.Spread = 0.06
                """);

        SourceVfs vfs = new SourceVfs(tempDir, false);
        SourceModelManager mgr = new SourceModelManager(vfs);

        WeaponProjectileSpec rlxSpec = WeaponProjectileSpec.resolve(mgr, "farcry_syn/tak/farcry/v_rlx9157", "");
        assertEquals(ProjectileKind.ROCKET, rlxSpec.kind());
        assertTrue(rlxSpec.explosive());
        assertEquals(0.0f, rlxSpec.gravity(), 1.0e-5f);
        assertTrue(rlxSpec.hasCustomModel(), "Expected rocket_rlx.mdl to resolve");
        assertTrue(rlxSpec.projectileModelId().endsWith("/projectiles/rocket_rlx"),
                "Got unexpected modelId: " + rlxSpec.projectileModelId());

        WeaponProjectileSpec ag36Spec = WeaponProjectileSpec.resolve(mgr, "farcry_syn/tak/farcry/v_ag36", "");
        assertEquals(ProjectileKind.BULLET, ag36Spec.kind());
        assertFalse(ag36Spec.explosive());
        assertFalse(ag36Spec.hasCustomModel(),
                "Primary.ProjectileBased = 0 must ignore secondary grenade ProjectileName");
        assertEquals(1, ag36Spec.pelletCount());
    }

    @Test
    void parsesTfaDirectProjectileModelMissingModelFallbackAndShotgunPellets() throws Exception {
        Path addonDir = tempDir.resolve("tfa_syn");
        writeMinimalRenderableMdl(addonDir, "models/weapons/v_grenade_custom.mdl");
        writeMinimalRenderableMdl(addonDir, "models/weapons/proj_40mm.mdl");
        writeMinimalRenderableMdl(addonDir, "models/weapons/v_missing_proj.mdl");
        writeMinimalRenderableMdl(addonDir, "models/weapons/v_shotty.mdl");

        Files.createDirectories(addonDir.resolve("lua/weapons"));
        Files.writeString(addonDir.resolve("lua/weapons/weapon_tfa_gl.lua"), """
                SWEP.Base = "tfa_gun_base"
                SWEP.ViewModel = Model("models/weapons/v_grenade_custom.mdl")
                SWEP.Primary.Ammo = "SMG1_Grenade"
                SWEP.Primary.ProjectileModel = Model("models/weapons/proj_40mm.mdl")
                SWEP.Primary.ProjectileRadius = 5
                """);
        Files.writeString(addonDir.resolve("lua/weapons/weapon_tfa_missing.lua"), """
                SWEP.Base = "tfa_gun_base"
                SWEP.ViewModel = "models/weapons/v_missing_proj.mdl"
                SWEP.Primary.Ammo = "RPG_Round"
                SWEP.Primary.ProjectileModel = "models/Items/AR2_Grenade_missing.mdl"
                """);
        Files.writeString(addonDir.resolve("lua/weapons/weapon_tfa_shotty.lua"), """
                SWEP.Base = "tfa_shotty_base"
                SWEP.ViewModel = "models/weapons/v_shotty.mdl"
                SWEP.Primary.Ammo = "buckshot"
                SWEP.Primary.NumberofShots = 11
                SWEP.Primary.Spread = 0.0675
                """);

        SourceVfs vfs = new SourceVfs(tempDir, false);
        SourceModelManager mgr = new SourceModelManager(vfs);

        WeaponProjectileSpec glSpec = WeaponProjectileSpec.resolve(mgr, "tfa_syn/weapons/v_grenade_custom", "");
        assertEquals(ProjectileKind.GRENADE, glSpec.kind());
        assertTrue(glSpec.explosive());
        assertTrue(glSpec.hasCustomModel());
        assertTrue(glSpec.projectileModelId().endsWith("/proj_40mm"));

        WeaponProjectileSpec missingSpec = WeaponProjectileSpec.resolve(mgr, "tfa_syn/weapons/v_missing_proj", "");
        assertEquals(ProjectileKind.ROCKET, missingSpec.kind());
        assertFalse(missingSpec.hasCustomModel(),
                "Missing VFS projectile MDL must fall back to empty (default 3D rocket), never ERROR");
        assertTrue(missingSpec.explosive());

        WeaponProjectileSpec shottySpec = WeaponProjectileSpec.resolve(mgr, "tfa_syn/weapons/v_shotty", "");
        assertEquals(ProjectileKind.SHOTGUN_PELLET, shottySpec.kind());
        assertEquals(11, shottySpec.pelletCount());
        assertFalse(shottySpec.explosive());
        assertEquals(1.0f, shottySpec.perProjectileDamage(11.0f), 1.0e-5f);
        assertEquals(4.0f / 11.0f, shottySpec.perProjectileDamage(4.0f), 1.0e-5f);

        // Standalone Lua hint classification coverage for sniper, bolt, energy
        WeaponLuaHints sniperHints = WeaponLuaHints.parse("lua/weapons/awp.lua",
                "SWEP.ViewModel = \"models/v_awp.mdl\"\nSWEP.Primary.Ammo = \"SniperRound\"");
        assertEquals(ProjectileKind.HEAVY_BULLET,
                WeaponProjectileSpec.resolve(null, "custom/v_awp", "", sniperHints).kind());

        WeaponLuaHints boltHints = WeaponLuaHints.parse("lua/weapons/xbow.lua",
                "SWEP.ViewModel = \"models/v_crossbow.mdl\"\nSWEP.Primary.Ammo = \"XBowBolt\"");
        assertEquals(ProjectileKind.BOLT,
                WeaponProjectileSpec.resolve(null, "custom/v_crossbow", "", boltHints).kind());

        WeaponLuaHints energyHints = WeaponLuaHints.parse("lua/weapons/plasma.lua",
                "SWEP.ViewModel = \"models/v_plasma.mdl\"\nSWEP.Primary.Ammo = \"AR2AltFire\"");
        WeaponProjectileSpec energySpec = WeaponProjectileSpec.resolve(null, "custom/v_plasma", "", energyHints);
        assertEquals(ProjectileKind.ENERGY, energySpec.kind());
        assertEquals(0.0f, energySpec.gravity(), 1.0e-5f);
    }

    @Test
    void mountFallbackDiscoversProjectileMdlWithoutLua() throws Exception {
        Path addonDir = tempDir.resolve("nolua_rpg");
        writeMinimalRenderableMdl(addonDir, "models/weapons/v_rpg.mdl");
        writeMinimalRenderableMdl(addonDir, "models/weapons/projectiles/rpg_rocket.mdl");

        SourceVfs vfs = new SourceVfs(tempDir, false);
        SourceModelManager mgr = new SourceModelManager(vfs);

        WeaponProjectileSpec rpgSpec = WeaponProjectileSpec.resolve(mgr, "nolua_rpg/weapons/v_rpg", "");
        assertEquals(ProjectileKind.ROCKET, rpgSpec.kind());
        assertTrue(rpgSpec.hasCustomModel(), "Mount fallback must discover projectiles/rpg_rocket.mdl without Lua");
        assertTrue(rpgSpec.projectileModelId().endsWith("/projectiles/rpg_rocket"));
    }

    @Test
    void resolvesRealFarCryWeaponsPackProjectilesAndDefaults() throws Exception {
        Path farCryGma = resolveOptionalAsset("gmodmodels.test.farCryGma", "GMODMODELS_TEST_FARCRY_GMA");
        Assumptions.assumeTrue(farCryGma != null, "Far Cry Weapons Pack.gma not present locally");

        SourceVfs vfs = new SourceVfs(tempDir.resolve("fc_real"), false);
        vfs.mountGma(farCryGma);
        SourceModelManager mgr = new SourceModelManager(vfs);

        WeaponProjectileSpec rlxSpec = WeaponProjectileSpec.resolve(
                mgr, "far_cry_weapons_pack/tak/farcry/v_rlx9157", "");
        assertEquals(ProjectileKind.ROCKET, rlxSpec.kind());
        assertTrue(rlxSpec.explosive());
        assertEquals(0.0f, rlxSpec.gravity(), 1.0e-5f);
        assertTrue(rlxSpec.hasCustomModel());
        assertTrue(rlxSpec.projectileModelId().endsWith("/rocket_rlx"),
                "Expected rocket_rlx modelId, got " + rlxSpec.projectileModelId());
        assertNotNull(mgr.getOrLoad(rlxSpec.projectileModelId()),
                "Addon projectile model must load cleanly via SourceModelManager");

        WeaponProjectileSpec jackSpec = WeaponProjectileSpec.resolve(
                mgr, "far_cry_weapons_pack/tak/farcry/v_jackhammer", "");
        assertEquals(ProjectileKind.SHOTGUN_PELLET, jackSpec.kind());
        assertEquals(11, jackSpec.pelletCount());
        assertFalse(jackSpec.hasCustomModel());

        for (String rifleId : new String[]{
                "far_cry_weapons_pack/tak/farcry/v_m4",
                "far_cry_weapons_pack/tak/farcry/v_ag36",
                "far_cry_weapons_pack/tak/farcry/v_oicw",
                "far_cry_weapons_pack/tak/farcry/v_mp5"
        }) {
            WeaponProjectileSpec rifleSpec = WeaponProjectileSpec.resolve(mgr, rifleId, "");
            assertEquals(ProjectileKind.BULLET, rifleSpec.kind(), "Expected BULLET for " + rifleId);
            assertEquals(1, rifleSpec.pelletCount());
            assertFalse(rifleSpec.explosive());
            assertFalse(rifleSpec.hasCustomModel());
        }

        for (String heavyId : new String[]{
                "far_cry_weapons_pack/tak/farcry/v_aw50",
                "far_cry_weapons_pack/tak/farcry/v_deagle"
        }) {
            WeaponProjectileSpec heavySpec = WeaponProjectileSpec.resolve(mgr, heavyId, "");
            assertEquals(ProjectileKind.HEAVY_BULLET, heavySpec.kind(), "Expected HEAVY_BULLET for " + heavyId);
            assertEquals(1, heavySpec.pelletCount());
            assertFalse(heavySpec.hasCustomModel());
        }
    }

    private static void writeMinimalRenderableMdl(Path addonDir, String mdlRelPath) throws IOException {
        Path mdlPath = addonDir.resolve(mdlRelPath);
        Files.createDirectories(mdlPath.getParent());

        byte[] mdlBytes = new byte[512];
        ByteBuffer buf = ByteBuffer.wrap(mdlBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, MdlParser.MDL_MAGIC);
        buf.putInt(4, 48);
        buf.putInt(76, mdlBytes.length);
        buf.putInt(232, 1); // numBodyparts > 0 so SourceVfs treats it as a renderable model
        Files.write(mdlPath, mdlBytes);

        String base = mdlRelPath.substring(0, mdlRelPath.length() - 4);
        Files.write(addonDir.resolve(base + ".vvd"), new byte[64]);
    }

    private static Path resolveOptionalAsset(String sysProp, String envVar) {
        for (String raw : new String[]{System.getProperty(sysProp), System.getenv(envVar)}) {
            if (raw != null && !raw.isBlank()) {
                Path p = Path.of(raw.trim());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }
}
