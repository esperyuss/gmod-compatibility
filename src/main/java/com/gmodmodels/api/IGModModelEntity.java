package com.gmodmodels.api;

/**
 * Capability interface implemented by entities that carry a configurable Source Engine model appearance.
 */
public interface IGModModelEntity {
    ModelAppearanceConfig getAppearance();

    void setAppearance(ModelAppearanceConfig config);

    float getModelYaw();

    void setModelYaw(float yaw);
}
