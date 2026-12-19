package com.gmodmodels.common.weapon;

import com.gmodmodels.animation.WeaponArmRetargeter;
import com.gmodmodels.animation.WeaponModelBounds;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WeaponShotOriginTest {
    @Test
    void vanillaHandsMirrorAndFollowCrouchPitchAndScale() {
        Vector3f right = tip(true, false, 0, 1);
        Vector3f left = tip(false, false, 0, 1);
        assertTrue(right.x < 0 && right.z > 0.8f, right.toString());
        assertTrue(left.equals(new Vector3f(right).mul(-1, 1, 1), 1.0e-4f));
        assertTrue(tip(true, true, 0, 1).y < right.y - 0.25f);
        assertTrue(tip(true, false, 45, 1).y < right.y);
        assertTrue(tip(true, false, -45, 1).y > right.y);
        assertTrue(tip(true, false, 0, 2).z > right.z + 0.35f);
    }

    private static Vector3f tip(boolean right, boolean crouch, float pitch, float scale) {
        var arm = WeaponArmRetargeter.computeVanillaArmsPose(null, null, right, true, pitch, true);
        Matrix4f hand = WeaponShotOrigin.vanillaHand(arm.primaryArm(), right, crouch, 1.0f, 0.0f);
        Matrix4f item = new WeaponModelBounds(0, 0, 0, 0.7f).inHand(right, scale);
        return hand.mul(item).transformPosition(new Vector3f(0.5f, 0.05f, 0.0f));
    }

    @Test
    void vanillaIdleMotionPitchesOppositeHandsInOppositeDirections() {
        var arm = new WeaponArmRetargeter.VanillaArmAngles((float) (-Math.PI / 2.0), 0, 0, true);
        Matrix4f right = WeaponShotOrigin.vanillaHand(arm, true, false, 1, 20);
        Matrix4f left = WeaponShotOrigin.vanillaHand(arm, false, false, 1, 20);
        assertTrue(right.transformDirection(new Vector3f(0, 0, -1)).y < 0);
        assertTrue(left.transformDirection(new Vector3f(0, 0, -1)).y > 0);
    }
}
