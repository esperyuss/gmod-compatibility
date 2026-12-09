package com.gmodmodels.api;

import org.joml.Vector3f;

/**
 * Per-frame entity state input passed into {@link IAnimationService#evaluate}.
 */
public record EntityAnimInput(
        float ageSeconds,
        float deltaSeconds,
        float limbSwing,
        float limbSwingAmount,
        float headYawDeg,
        float headPitchDeg,
        float attackAnim,
        boolean crouching,
        boolean sprinting,
        boolean onGround,
        boolean swimming,
        boolean fallFlying,
        boolean passenger,
        boolean holdingRightItem,
        boolean holdingLeftItem,
        Vector3f worldPosition,
        float bodyYawDeg,
        ModelAppearanceConfig config
) {
    public EntityAnimInput {
        worldPosition = worldPosition != null ? new Vector3f(worldPosition) : new Vector3f();
        config = config != null ? config : ModelAppearanceConfig.DEFAULT;
    }
}
