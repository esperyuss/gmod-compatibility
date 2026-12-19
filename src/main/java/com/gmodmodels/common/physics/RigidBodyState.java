package com.gmodmodels.common.physics;

import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Mutable per-entity 3D rigid-body simulation state (world-space double precision position).
 */
public final class RigidBodyState {
    public final Vector3d comPosition = new Vector3d();
    public final Vector3d linearVelocity = new Vector3d();
    public final Quaternionf orientation = new Quaternionf();
    public final Vector3f angularVelocity = new Vector3f();

    public boolean grounded;
    public boolean inWater;
    public boolean ragdolled;
    public int sleepTicks;
    public float maxImpactSpeed;

    public RigidBodyState() {
    }

    public void resetVelocity() {
        linearVelocity.set(0.0, 0.0, 0.0);
        angularVelocity.set(0.0f, 0.0f, 0.0f);
    }
}
