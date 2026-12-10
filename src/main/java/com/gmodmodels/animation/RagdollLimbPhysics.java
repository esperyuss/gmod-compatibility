package com.gmodmodels.animation;

import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Pure JOML, 100% server-safe second-order damped pendulum physics for articulated ragdoll limbs
 * (head, arms, legs, tail) driven by linear acceleration (e.g. Gravity Gun up/down shaking),
 * body-local gravity direction, and rigid-body angular velocity.
 */
public final class RagdollLimbPhysics {
    private static final float GRAVITY_MPS2 = 9.81f;
    private static final float MAX_ACCEL_MPS2 = 65.0f;
    private static final float ACCEL_RESPONSE_GAIN = 1.25f;
    private static final float MAX_STEP_DT = 0.05f;
    private static final float MIN_STEP_DT = 1.0e-4f;

    /**
     * Mutable per-entity articulated limb state in Minecraft {@code ModelPart} radians
     * ({@code xRot} = pitch, {@code yRot} = yaw, {@code zRot} = roll).
     */
    public static final class LimbState {
        public float headPitch;
        public float headRoll;
        public float headYaw;
        public float headPitchVel;
        public float headRollVel;
        public float headYawVel;

        public float rightArmPitch;
        public float rightArmRoll;
        public float rightArmPitchVel;
        public float rightArmRollVel;

        public float leftArmPitch;
        public float leftArmRoll;
        public float leftArmPitchVel;
        public float leftArmRollVel;

        public float rightLegPitch;
        public float rightLegRoll;
        public float rightLegPitchVel;
        public float rightLegRollVel;

        public float leftLegPitch;
        public float leftLegRoll;
        public float leftLegPitchVel;
        public float leftLegRollVel;

        public float tailPitch;
        public float tailYaw;
        public float tailPitchVel;
        public float tailYawVel;

        public final Vector3f prevWorldVel = new Vector3f();
        public final Vector3f smoothedWorldVel = new Vector3f();
        public boolean hasPrevVel = false;
        public float phaseSeed = 0.0f;

        public LimbState() {
        }

        public LimbState(int entitySeed) {
            this.phaseSeed = (entitySeed & 0xFF) * 0.137f;
        }

        public void reset() {
            headPitch = headRoll = headYaw = 0.0f;
            headPitchVel = headRollVel = headYawVel = 0.0f;
            rightArmPitch = rightArmRoll = rightArmPitchVel = rightArmRollVel = 0.0f;
            leftArmPitch = leftArmRoll = leftArmPitchVel = leftArmRollVel = 0.0f;
            rightLegPitch = rightLegRoll = rightLegPitchVel = rightLegRollVel = 0.0f;
            leftLegPitch = leftLegRoll = leftLegPitchVel = leftLegRollVel = 0.0f;
            tailPitch = tailYaw = tailPitchVel = tailYawVel = 0.0f;
            prevWorldVel.zero();
            smoothedWorldVel.zero();
            hasPrevVel = false;
        }
    }

    private RagdollLimbPhysics() {
    }

    /**
     * Advances the articulated limb spring-damper simulation by {@code dtSeconds}.
     *
     * @param state             Mutable limb state to update.
     * @param dtSeconds         Elapsed frame/tick seconds.
     * @param bodyOrientation   World-space rigid-body orientation ({@code +X} Left, {@code +Y} Up, {@code +Z} Forward).
     * @param worldLinearVel    World-space linear velocity in meters/second.
     * @param worldAngularVel   World-space angular velocity in radians/second.
     * @param heldByGravityGun  {@code true} while suspended/shaken by the Gravity Gun.
     * @param grounded          {@code true} while resting on the ground.
     * @param recoveryProgress  Stand-up blend progress in {@code [0, 1]} ({@code 0} = full ragdoll, {@code 1} = upright).
     */
    public static void step(
            @Nullable LimbState state,
            float dtSeconds,
            @Nullable Quaternionf bodyOrientation,
            @Nullable Vector3f worldLinearVel,
            @Nullable Vector3f worldAngularVel,
            boolean heldByGravityGun,
            boolean grounded,
            float recoveryProgress
    ) {
        if (state == null || !Float.isFinite(dtSeconds) || dtSeconds < MIN_STEP_DT) {
            return;
        }
        float dt = Math.min(dtSeconds, MAX_STEP_DT);
        Quaternionf qBody = (bodyOrientation != null && isFinite(bodyOrientation) && bodyOrientation.lengthSquared() > 1.0e-8f)
                ? new Quaternionf(bodyOrientation).normalize()
                : new Quaternionf();
        Quaternionf invBody = new Quaternionf(qBody).conjugate();

        Vector3f vNow = sanitizeVec(worldLinearVel);
        Vector3f wWorld = sanitizeVec(worldAngularVel);

        // 1. Frame-rate-independent smoothed linear acceleration (captures 20Hz-240Hz Gravity Gun shaking!)
        Vector3f accelWorld = new Vector3f();
        if (state.hasPrevVel) {
            Vector3f prevSmooth = new Vector3f(state.smoothedWorldVel);
            float velAlpha = 1.0f - (float) Math.exp(-dt / 0.045f);
            state.smoothedWorldVel.lerp(vNow, velAlpha);
            accelWorld.set(state.smoothedWorldVel).sub(prevSmooth).div(dt);
            float aLenSq = accelWorld.lengthSquared();
            if (aLenSq > MAX_ACCEL_MPS2 * MAX_ACCEL_MPS2) {
                accelWorld.normalize().mul(MAX_ACCEL_MPS2);
            }
        } else {
            state.smoothedWorldVel.set(vNow);
        }
        state.prevWorldVel.set(vNow);
        state.hasPrevVel = true;

        // 2. Effective apparent force in body-local space: f_world = g - gain * a_world
        //    Yanking UP (a_y > 0) -> strong downward force -> limbs whip DOWN.
        //    Slamming DOWN (a_y < 0) -> upward apparent force -> limbs fling UP OVERHEAD!
        Vector3f forceWorld = new Vector3f(
                -accelWorld.x * ACCEL_RESPONSE_GAIN,
                -GRAVITY_MPS2 - accelWorld.y * ACCEL_RESPONSE_GAIN,
                -accelWorld.z * ACCEL_RESPONSE_GAIN
        );
        Vector3f fLocal = invBody.transform(forceWorld, new Vector3f());
        Vector3f wLocal = invBody.transform(new Vector3f(wWorld), new Vector3f());
        Vector3f vLocal = invBody.transform(new Vector3f(vNow), new Vector3f());

        float fMag = fLocal.length();
        Vector3f fDir = fMag > 1.0e-3f ? new Vector3f(fLocal).div(fMag) : new Vector3f(0.0f, -1.0f, 0.0f);

        // Vertical inertial impulse in body-local space: positive when body accelerates DOWNWARD relative to its up axis
        Vector3f accelLocal = invBody.transform(new Vector3f(accelWorld), new Vector3f());
        float verticalWhip = clamp(-accelLocal.y / 14.0f, -2.4f, 2.4f);
        float forwardWhip = clamp(-accelLocal.z / 14.0f, -1.8f, 1.8f);
        float lateralWhip = clamp(-accelLocal.x / 14.0f, -1.8f, 1.8f);

        // 3. Target hang pitch & roll in Minecraft ModelPart space:
        //    In MC ModelPart space (after scale(-1,-1,1) and Ry(180)):
        //    - Default limb hangs straight DOWN (-Y_body) at xRot=0, zRot=0.
        //    - Negative xRot swings limb FORWARD (+Z_body) and UP toward overhead (-PI = straight UP!).
        //    - Positive xRot swings limb BACKWARD (-Z_body).
        //    - Positive zRot abducts RIGHT arm/leg OUTWARD (-X_body) and moves LEFT arm/leg INWARD.
        //    - Negative zRot abducts LEFT arm/leg OUTWARD (+X_body).
        float baseHangPitch = (float) Math.atan2(-fDir.z, -fDir.y);
        float horizMag = (float) Math.hypot(fDir.z, fDir.y);
        float baseHangRoll = (float) Math.atan2(fDir.x, Math.max(0.18f, horizMag));

        // Centrifugal & drag splay when tumbling or shaken
        float spinMag = clamp(wLocal.length() * 0.12f, 0.0f, 0.95f);
        float speedSplay = clamp(vLocal.length() * 0.06f, 0.0f, 0.55f);
        float asym = (float) Math.sin(state.phaseSeed) * 0.14f;
        float heldFlop = heldByGravityGun ? 1.25f : 1.0f;

        // Right arm & Left arm targets (wide range so shaking up/down flings arms overhead & back down)
        float armUpSwing = verticalWhip * 0.95f * heldFlop;
        float rArmTargetPitch = clamp(
                baseHangPitch - Math.max(0.0f, armUpSwing) * 1.15f - Math.min(0.0f, armUpSwing) * 0.45f
                        + forwardWhip * 0.55f - wLocal.x * 0.18f + asym,
                -2.95f, 2.45f
        );
        float lArmTargetPitch = clamp(
                baseHangPitch - Math.max(0.0f, armUpSwing) * 1.10f - Math.min(0.0f, armUpSwing) * 0.40f
                        + forwardWhip * 0.50f - wLocal.x * 0.18f - asym,
                -2.95f, 2.45f
        );

        float armOutSplay = 0.24f + spinMag * 0.75f + speedSplay * 0.45f + Math.abs(verticalWhip) * 0.42f;
        float rArmTargetRoll = clamp(armOutSplay - baseHangRoll * 0.85f + lateralWhip * 0.50f + wLocal.z * 0.14f, -0.45f, 2.45f);
        float lArmTargetRoll = clamp(-armOutSplay - baseHangRoll * 0.85f + lateralWhip * 0.50f + wLocal.z * 0.14f, -2.45f, 0.45f);

        // Right leg & Left leg targets (dangling scissor motion when held/shaken/tumbling)
        float legSwing = verticalWhip * 0.62f * heldFlop;
        float rLegTargetPitch = clamp(
                baseHangPitch * 0.78f - legSwing * 0.65f + forwardWhip * 0.48f - wLocal.x * 0.16f + 0.14f + asym,
                -1.65f, 1.55f
        );
        float lLegTargetPitch = clamp(
                baseHangPitch * 0.78f + legSwing * 0.42f + forwardWhip * 0.44f - wLocal.x * 0.16f - 0.14f - asym,
                -1.65f, 1.55f
        );
        float legSplay = 0.14f + spinMag * 0.40f + Math.abs(verticalWhip) * 0.22f;
        float rLegTargetRoll = clamp(legSplay - baseHangRoll * 0.55f + lateralWhip * 0.35f, -0.75f, 0.95f);
        float lLegTargetRoll = clamp(-legSplay - baseHangRoll * 0.55f + lateralWhip * 0.35f, -0.95f, 0.75f);

        // Head targets (nods & lolls on neck when shaken up/down or lying sideways)
        float headTargetPitch = clamp(
                -fDir.z * 0.65f + verticalWhip * 0.52f * heldFlop + forwardWhip * 0.35f - wLocal.x * 0.12f,
                -0.95f, 0.95f
        );
        float headTargetRoll = clamp(
                -fDir.x * 0.68f + lateralWhip * 0.42f + wLocal.z * 0.12f,
                -0.78f, 0.78f
        );
        float headTargetYaw = clamp(-wLocal.y * 0.18f + lateralWhip * 0.25f + asym, -0.85f, 0.85f);

        // Tail targets (loose trailing whip)
        float tailTargetPitch = clamp(baseHangPitch * 0.55f - verticalWhip * 0.60f, -1.25f, 1.25f);
        float tailTargetYaw = clamp(-lateralWhip * 0.55f - wLocal.y * 0.22f, -1.05f, 1.05f);

        // 4. Blend targets toward neutral zero during stand-up recovery
        float rec = clamp(Float.isFinite(recoveryProgress) ? recoveryProgress : 0.0f, 0.0f, 1.0f);
        float ragdollWeight = 1.0f - (rec * rec * (3.0f - 2.0f * rec));
        if (ragdollWeight < 1.0f) {
            rArmTargetPitch *= ragdollWeight;
            rArmTargetRoll *= ragdollWeight;
            lArmTargetPitch *= ragdollWeight;
            lArmTargetRoll *= ragdollWeight;
            rLegTargetPitch *= ragdollWeight;
            rLegTargetRoll *= ragdollWeight;
            lLegTargetPitch *= ragdollWeight;
            lLegTargetRoll *= ragdollWeight;
            headTargetPitch *= ragdollWeight;
            headTargetRoll *= ragdollWeight;
            headTargetYaw *= ragdollWeight;
            tailTargetPitch *= ragdollWeight;
            tailTargetYaw *= ragdollWeight;
        }

        // 5. Semi-implicit Euler spring-damper integration (underdamped in air/held, calmer when grounded)
        float dampMult = (grounded && !heldByGravityGun) ? 1.65f : 1.0f;
        float stiffMult = rec > 0.0f ? (1.0f + rec * 1.4f) : 1.0f;

        // Arms (lively & floppy)
        float armK = 36.0f * stiffMult;
        float armC = 5.2f * dampMult;
        state.rightArmPitchVel = stepVelocity(state.rightArmPitch, state.rightArmPitchVel, rArmTargetPitch, armK, armC, dt);
        state.rightArmPitch = clamp(state.rightArmPitch + state.rightArmPitchVel * dt, -3.05f, 2.55f);
        state.rightArmRollVel = stepVelocity(state.rightArmRoll, state.rightArmRollVel, rArmTargetRoll, armK, armC, dt);
        state.rightArmRoll = clamp(state.rightArmRoll + state.rightArmRollVel * dt, -0.55f, 2.55f);

        state.leftArmPitchVel = stepVelocity(state.leftArmPitch, state.leftArmPitchVel, lArmTargetPitch, armK, armC, dt);
        state.leftArmPitch = clamp(state.leftArmPitch + state.leftArmPitchVel * dt, -3.05f, 2.55f);
        state.leftArmRollVel = stepVelocity(state.leftArmRoll, state.leftArmRollVel, lArmTargetRoll, armK, armC, dt);
        state.leftArmRoll = clamp(state.leftArmRoll + state.leftArmRollVel * dt, -2.55f, 0.55f);

        // Legs
        float legK = 32.0f * stiffMult;
        float legC = 5.6f * dampMult;
        state.rightLegPitchVel = stepVelocity(state.rightLegPitch, state.rightLegPitchVel, rLegTargetPitch, legK, legC, dt);
        state.rightLegPitch = clamp(state.rightLegPitch + state.rightLegPitchVel * dt, -1.75f, 1.65f);
        state.rightLegRollVel = stepVelocity(state.rightLegRoll, state.rightLegRollVel, rLegTargetRoll, legK, legC, dt);
        state.rightLegRoll = clamp(state.rightLegRoll + state.rightLegRollVel * dt, -0.85f, 1.05f);

        state.leftLegPitchVel = stepVelocity(state.leftLegPitch, state.leftLegPitchVel, lLegTargetPitch, legK, legC, dt);
        state.leftLegPitch = clamp(state.leftLegPitch + state.leftLegPitchVel * dt, -1.75f, 1.65f);
        state.leftLegRollVel = stepVelocity(state.leftLegRoll, state.leftLegRollVel, lLegTargetRoll, legK, legC, dt);
        state.leftLegRoll = clamp(state.leftLegRoll + state.leftLegRollVel * dt, -1.05f, 0.85f);

        // Head
        float headK = 46.0f * stiffMult;
        float headC = 6.2f * dampMult;
        state.headPitchVel = stepVelocity(state.headPitch, state.headPitchVel, headTargetPitch, headK, headC, dt);
        state.headPitch = clamp(state.headPitch + state.headPitchVel * dt, -1.05f, 1.05f);
        state.headRollVel = stepVelocity(state.headRoll, state.headRollVel, headTargetRoll, headK, headC, dt);
        state.headRoll = clamp(state.headRoll + state.headRollVel * dt, -0.85f, 0.85f);
        state.headYawVel = stepVelocity(state.headYaw, state.headYawVel, headTargetYaw, headK, headC, dt);
        state.headYaw = clamp(state.headYaw + state.headYawVel * dt, -0.95f, 0.95f);

        // Tail
        float tailK = 24.0f * stiffMult;
        float tailC = 4.0f * dampMult;
        state.tailPitchVel = stepVelocity(state.tailPitch, state.tailPitchVel, tailTargetPitch, tailK, tailC, dt);
        state.tailPitch = clamp(state.tailPitch + state.tailPitchVel * dt, -1.35f, 1.35f);
        state.tailYawVel = stepVelocity(state.tailYaw, state.tailYawVel, tailTargetYaw, tailK, tailC, dt);
        state.tailYaw = clamp(state.tailYaw + state.tailYawVel * dt, -1.15f, 1.15f);
    }

    private static float stepVelocity(float angle, float vel, float target, float k, float c, float dt) {
        float acc = (target - angle) * k - vel * c;
        float next = vel + acc * dt;
        return Float.isFinite(next) ? clamp(next, -28.0f, 28.0f) : 0.0f;
    }

    private static Vector3f sanitizeVec(@Nullable Vector3f v) {
        if (v == null || !Float.isFinite(v.x) || !Float.isFinite(v.y) || !Float.isFinite(v.z)) {
            return new Vector3f();
        }
        return new Vector3f(v);
    }

    private static boolean isFinite(Quaternionf q) {
        return Float.isFinite(q.x) && Float.isFinite(q.y) && Float.isFinite(q.z) && Float.isFinite(q.w);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
