package com.gmodmodels.api;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Capability interface implemented by entities that carry a configurable Source Engine model appearance.
 */
public interface IGModModelEntity {
    ModelAppearanceConfig getAppearance();

    void setAppearance(ModelAppearanceConfig config);

    float getModelYaw();

    void setModelYaw(float yaw);

    default Quaternionf getInterpolatedOrientation(float partialTick) {
        return new Quaternionf().rotateY((float) Math.toRadians(-getModelYaw()));
    }

    default Vector3f getLocalCenterOfMass() {
        return new Vector3f(0.0f, 0.9f * getAppearance().scale(), 0.0f);
    }

    default float getComHeightOffset(float partialTick) {
        return getLocalCenterOfMass().y;
    }

    default float getVisualShadowRadius() {
        return 0.4f * getAppearance().scale();
    }
}
