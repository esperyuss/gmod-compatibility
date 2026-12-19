package com.gmodmodels.common.ragdoll;

import com.gmodmodels.common.physics.RigidBodyState;
import com.gmodmodels.common.weapon.WeaponClassifier;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RagdollRecoveryTest {
    @Test
    void figureNeedsSixtyConsecutiveStillTicksIncludingSleep() {
        RagdollRestTimer timer = new RagdollRestTimer();
        RigidBodyState state = new RigidBodyState();
        state.grounded = true;
        for (int i = 0; i < 59; i++) {
            assertFalse(timer.tick(state, false, RagdollRestTimer.FIGURE_TICKS));
        }
        state.angularVelocity.z = 2;
        assertFalse(timer.tick(state, false, RagdollRestTimer.FIGURE_TICKS));
        state.resetVelocity();
        for (int i = 0; i < 59; i++) {
            assertFalse(timer.tick(state, i >= 8, RagdollRestTimer.FIGURE_TICKS));
        }
        assertTrue(timer.tick(state, true, RagdollRestTimer.FIGURE_TICKS));
        timer.reset();
        assertFalse(timer.tick(state, true, RagdollRestTimer.FIGURE_TICKS));
    }

    @Test
    void policyDefaultsOnAndSurvivesSavingIndependently() {
        RagdollSettings settings = new RagdollSettings(new CompoundTag());
        assertTrue(settings.mobs());
        assertTrue(settings.models());
        for (boolean mobs : new boolean[]{true, false}) {
            for (boolean models : new boolean[]{true, false}) {
                settings.set(mobs, models);
                RagdollSettings loaded = new RagdollSettings(settings.save(new CompoundTag(), null));
                assertEquals(mobs, loaded.mobs());
                assertEquals(models, loaded.models());
            }
        }
    }

    @Test
    void weaponPathsAreExcludedEvenWithoutServerAssets() {
        for (String id : new String[]{"custom/models/weapons/fc/other", "models/W_tool.mdl",
                "custom/v_tfa_item", "models/c_arms.mdl", "custom/knife.mdl"}) {
            assertTrue(WeaponClassifier.isWeaponAsset(null, id), id);
        }
        assertFalse(WeaponClassifier.isWeaponAsset(null, "models/player/scout.mdl"));
        assertFalse(WeaponClassifier.isWeaponAsset(null, "builtin:alyx"));
        assertFalse(WeaponClassifier.isWeaponAsset(null, "custom/props/crate"));
    }
}
