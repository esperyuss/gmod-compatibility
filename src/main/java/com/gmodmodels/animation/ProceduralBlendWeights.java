package com.gmodmodels.animation;

import com.gmodmodels.api.EntityAnimInput;

/**
 * Continuous procedural animation blend weights passed to {@link ProceduralValveBipedAnimator}.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public record ProceduralBlendWeights(
        float airborneWeight,
        float walkAmount,
        float sprintWeight,
        float crouchWeight,
        float holdRightWeight,
        float holdLeftWeight
) {
    public ProceduralBlendWeights {
        airborneWeight = clamp(airborneWeight, 0.0f, 1.0f);
        walkAmount = clamp(walkAmount, 0.0f, 1.5f);
        sprintWeight = clamp(sprintWeight, 0.0f, 1.0f);
        crouchWeight = clamp(crouchWeight, 0.0f, 1.0f);
        holdRightWeight = clamp(holdRightWeight, 0.0f, 1.0f);
        holdLeftWeight = clamp(holdLeftWeight, 0.0f, 1.0f);
    }

    /**
     * Builds unsmoothed raw weights directly from {@link EntityAnimInput}.
     */
    public static ProceduralBlendWeights fromRawInput(EntityAnimInput input) {
        if (input == null) {
            return new ProceduralBlendWeights(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
        }
        return new ProceduralBlendWeights(
                input.onGround() ? 0.0f : 1.0f,
                clamp(input.limbSwingAmount(), 0.0f, 1.5f),
                input.sprinting() ? 1.0f : 0.0f,
                input.crouching() ? 1.0f : 0.0f,
                input.holdingRightItem() ? 1.0f : 0.0f,
                input.holdingLeftItem() ? 1.0f : 0.0f
        );
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
