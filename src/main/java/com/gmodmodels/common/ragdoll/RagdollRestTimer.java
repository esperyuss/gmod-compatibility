package com.gmodmodels.common.ragdoll;

import com.gmodmodels.common.physics.RigidBodyState;

/** Counts consecutive quiet simulation ticks, including ticks after the rigid body goes to sleep. */
public final class RagdollRestTimer {
    public static final int FIGURE_TICKS = 60;
    private int stillTicks;
    private int calmWaterTicks;

    public void reset() {
        stillTicks = calmWaterTicks = 0;
    }

    public boolean tick(RigidBodyState state, boolean sleeping, int groundTicks) {
        double linear = state.linearVelocity.lengthSquared();
        double angular = state.angularVelocity.lengthSquared();
        boolean still = sleeping || (linear < 0.08 && angular < 0.12);
        boolean calmWater = state.inWater && linear < 0.8 && angular < 0.5;
        stillTicks = still ? Math.min(stillTicks + 1, MobRagdollManager.WEDGED_STILL_TICKS_TO_RECOVER) : 0;
        calmWaterTicks = calmWater ? Math.min(calmWaterTicks + 1, MobRagdollManager.CALM_WATER_TICKS_TO_RECOVER) : 0;
        return ((sleeping || state.grounded) && stillTicks >= groundTicks)
                || calmWaterTicks >= MobRagdollManager.CALM_WATER_TICKS_TO_RECOVER
                || stillTicks >= MobRagdollManager.WEDGED_STILL_TICKS_TO_RECOVER;
    }
}
