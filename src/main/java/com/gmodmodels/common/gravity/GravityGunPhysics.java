package com.gmodmodels.common.gravity;

import com.gmodmodels.common.physics.RigidBodyPhysicsEngine;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * Shared client/server-safe spring kinematics, catapult momentum tracker, and block-collision
 * clamping for Gravity Gun dragging and timed sling releases.
 */
public final class GravityGunPhysics {
    public static final double HOLD_SPRING_FACTOR = 0.58;
    public static final double MAX_HOLD_SPEED = 2.4;

    public static final double SPRING_OMEGA = 13.5;
    public static final double SPRING_DAMPING_RATIO = 0.68;
    public static final int SPRING_SUBSTEPS = 4;
    public static final double MAX_HELD_SPEED = 2.8;
    public static final double MAX_CATAPULT_SPEED = 3.1;
    public static final double CATAPULT_WHIP_BONUS = 0.24;
    public static final double GENTLE_RELEASE_THRESHOLD = 0.18;
    public static final double CATAPULT_EFFECT_SPEED = 0.60;

    private GravityGunPhysics() {
    }

    /**
     * Computes the desired feet position for a held {@code target} along {@code holder}'s gaze,
     * pulling back from solid walls and preventing floor clipping.
     */
    public static Vec3 computeHoldTargetFeet(
            Level level,
            Player holder,
            Entity target,
            float holdDistance,
            float partialTick
    ) {
        Vec3 eye = holder.getEyePosition(partialTick);
        Vec3 look = holder.getViewVector(partialTick).normalize();
        Vec3 desiredCenter = eye.add(look.scale(holdDistance));

        BlockHitResult wallHit = level.clip(new ClipContext(
                eye, desiredCenter, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, target));
        if (wallHit.getType() != HitResult.Type.MISS) {
            double pullback = Math.max(0.45, Math.min(0.85, target.getBbWidth() * 0.5 + 0.15));
            double hitDist = Math.max(0.8, eye.distanceTo(wallHit.getLocation()) - pullback);
            desiredCenter = eye.add(look.scale(hitDist));
        }

        Vec3 desiredFeet = desiredCenter.subtract(0.0, target.getBbHeight() * 0.5, 0.0);
        BlockHitResult floorHit = level.clip(new ClipContext(
                desiredCenter, desiredFeet, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, target));
        if (floorHit.getType() != HitResult.Type.MISS) {
            desiredFeet = new Vec3(desiredFeet.x, Math.max(desiredFeet.y, floorHit.getLocation().y), desiredFeet.z);
        }
        return desiredFeet;
    }

    /**
     * Computes a damped spring velocity step from {@code currentFeetPos} toward {@code desiredFeetPos},
     * capped at {@code maxSpeed}.
     */
    public static Vec3 computeSmoothStep(
            Vec3 currentFeetPos,
            Vec3 desiredFeetPos,
            double springFactor,
            double maxSpeed
    ) {
        if (currentFeetPos == null || desiredFeetPos == null) {
            return Vec3.ZERO;
        }
        Vec3 delta = desiredFeetPos.subtract(currentFeetPos);
        if (delta.lengthSqr() < 1.0E-6) {
            return Vec3.ZERO;
        }
        Vec3 step = delta.scale(springFactor);
        if (maxSpeed > 0.0) {
            double maxSpeedSqr = maxSpeed * maxSpeed;
            if (step.lengthSqr() > maxSpeedSqr) {
                step = step.normalize().scale(maxSpeed);
            }
        }
        return step;
    }

    /**
     * Computes catapult spin angular velocity (rad/s) from swing velocity and lever arm.
     */
    public static Vector3f computeReleaseAngularVelocity(
            Vec3 holderEyePos,
            Vec3 entityCenter,
            Vec3 launchVelPerTick,
            float radius
    ) {
        if (holderEyePos == null || entityCenter == null || launchVelPerTick == null) {
            return new Vector3f();
        }
        Vec3 r = entityCenter.subtract(holderEyePos);
        if (r.lengthSqr() < 1.0e-6) {
            return new Vector3f();
        }
        Vec3 rHat = r.normalize();
        Vec3 velPerSec = launchVelPerTick.scale(20.0);
        Vec3 cross = rHat.cross(velPerSec);
        float safeRadius = Math.max(0.35f, Math.min(1.8f, Float.isFinite(radius) ? radius : 0.5f));
        float scale = 0.38f / safeRadius;
        Vector3f omega = new Vector3f(
                (float) (cross.x * scale),
                (float) (cross.y * scale),
                (float) (cross.z * scale)
        );
        float lenSq = omega.lengthSquared();
        float maxW = RigidBodyPhysicsEngine.MAX_ANGULAR_SPEED;
        if (lenSq > maxW * maxW) {
            omega.normalize().mul(maxW);
        }
        return omega;
    }

    /**
     * Second-order underdamped spring-damper tracker preserving camera-swing inertia and elastic
     * whip tension for timed catapult releases.
     */
    public static final class CatapultTracker {
        private static final int HISTORY_CAP = 4;

        private Vec3 velocity = Vec3.ZERO;
        private Vec3 lastDesiredPos;
        private Vec3 lastSpringStretch = Vec3.ZERO;
        private final Vec3[] recentVelocities = {Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO};
        private final Vec3[] recentTargetDeltas = {Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO};
        private int head;
        private int count;

        public CatapultTracker(Vec3 initialPos, Vec3 initialDesiredPos) {
            this.lastDesiredPos = initialDesiredPos != null ? initialDesiredPos : (initialPos != null ? initialPos : Vec3.ZERO);
        }

        public Vec3 getVelocity() {
            return velocity;
        }

        public Vec3 getLastSpringStretch() {
            return lastSpringStretch;
        }

        public float getBeamTension() {
            double len = lastSpringStretch.length();
            if (!Double.isFinite(len)) {
                return 0.0f;
            }
            return (float) Math.max(0.0, Math.min(1.0, len / 2.2));
        }

        public Vec3 stepSpring(Vec3 currentPos, Vec3 desiredPos, float massKg) {
            if (currentPos == null || desiredPos == null) {
                return Vec3.ZERO;
            }
            double omega = computeMassAdjustedOmega(massKg);
            double k = omega * omega;
            double c = 2.0 * SPRING_DAMPING_RATIO * omega;
            double subDt = 0.05 / SPRING_SUBSTEPS;

            Vec3 pos = currentPos;
            Vec3 velPerSec = velocity.scale(20.0);
            for (int s = 0; s < SPRING_SUBSTEPS; s++) {
                Vec3 disp = desiredPos.subtract(pos);
                Vec3 accel = disp.scale(k).subtract(velPerSec.scale(c));
                velPerSec = velPerSec.add(accel.scale(subDt));
                pos = pos.add(velPerSec.scale(subDt));
            }

            Vec3 nextVel = velPerSec.scale(0.05);
            if (nextVel.lengthSqr() > MAX_HELD_SPEED * MAX_HELD_SPEED) {
                nextVel = nextVel.normalize().scale(MAX_HELD_SPEED);
                pos = currentPos.add(nextVel);
            }

            this.velocity = nextVel;
            this.lastSpringStretch = desiredPos.subtract(pos);
            return pos.subtract(currentPos);
        }

        public void recordAchievedStep(Vec3 actualDisplacement, Vec3 desiredPos) {
            Vec3 actual = actualDisplacement != null ? actualDisplacement : Vec3.ZERO;
            Vec3 desired = desiredPos != null ? desiredPos : lastDesiredPos;
            Vec3 desiredDelta = desired.subtract(lastDesiredPos);
            lastDesiredPos = desired;

            double vLenSq = velocity.lengthSqr();
            if (vLenSq > 1.0e-6 && actual.lengthSqr() < vLenSq * 0.25) {
                velocity = velocity.lerp(actual, 0.90);
                lastSpringStretch = lastSpringStretch.scale(0.15);
            }

            recentVelocities[head] = actual;
            recentTargetDeltas[head] = desiredDelta;
            head = (head + 1) % HISTORY_CAP;
            if (count < HISTORY_CAP) {
                count++;
            }
        }

        public Vec3 computeReleaseVelocity(Vec3 currentPos, Vec3 latestDesiredPos, float massKg) {
            if (currentPos == null || latestDesiredPos == null) {
                return velocity;
            }
            double omega = computeMassAdjustedOmega(massKg);
            double k = omega * omega;
            double c = 2.0 * SPRING_DAMPING_RATIO * omega;
            double subDt = 0.05 / SPRING_SUBSTEPS;

            // Evaluate 0.5-tick fractional spring pull to capture click-instant camera whip
            Vec3 pos = currentPos;
            Vec3 velPerSec = velocity.scale(20.0);
            for (int s = 0; s < 2; s++) {
                Vec3 disp = latestDesiredPos.subtract(pos);
                Vec3 accel = disp.scale(k).subtract(velPerSec.scale(c));
                velPerSec = velPerSec.add(accel.scale(subDt));
                pos = pos.add(velPerSec.scale(subDt));
            }

            Vec3 instVel = velPerSec.scale(0.05);
            Vec3 instStretch = latestDesiredPos.subtract(pos);
            Vec3 latestTargetDelta = latestDesiredPos.subtract(lastDesiredPos);

            double prevSpeed = 0.0;
            boolean cameraPaused = count >= 2 && latestTargetDelta.lengthSqr() < 0.001;
            if (count > 0) {
                int prevIdx = (head - 1 + HISTORY_CAP) % HISTORY_CAP;
                prevSpeed = recentVelocities[prevIdx].length();
                if (cameraPaused) {
                    int prev2Idx = (head - 2 + HISTORY_CAP) % HISTORY_CAP;
                    cameraPaused = recentTargetDeltas[prevIdx].lengthSqr() < 0.001
                            && recentTargetDeltas[prev2Idx].lengthSqr() < 0.001;
                }
            }

            if (cameraPaused) {
                Vec3 settled = instVel.scale(0.25);
                return settled.length() < 0.04 ? Vec3.ZERO : settled;
            }
            if (instVel.length() < 0.08 && latestTargetDelta.length() < 0.08 && prevSpeed < 0.12) {
                return instVel.length() < 0.04 ? Vec3.ZERO : instVel;
            }

            Vec3 swingDir = Vec3.ZERO;
            if (instVel.lengthSqr() > 1.0e-5) {
                swingDir = instVel.normalize();
            } else if (latestTargetDelta.lengthSqr() > 1.0e-5) {
                swingDir = latestTargetDelta.normalize();
            }

            Vec3 bestSample = instVel;
            double bestSpeed = instVel.length();
            int window = Math.min(2, count);
            for (int i = 1; i <= window; i++) {
                int idx = (head - i + HISTORY_CAP) % HISTORY_CAP;
                Vec3 sample = recentVelocities[idx];
                double sampleSpeed = sample.length();
                if (sampleSpeed > bestSpeed) {
                    if (swingDir.lengthSqr() < 1.0e-5 || sample.dot(swingDir) > 0.25 * sampleSpeed) {
                        bestSpeed = sampleSpeed;
                        bestSample = sample;
                    }
                }
            }

            Vec3 launch = instVel;
            if (bestSpeed > instVel.length()) {
                launch = instVel.lerp(bestSample, 0.55);
            }

            if (launch.lengthSqr() > 1.0e-6) {
                Vec3 launchDir = launch.normalize();
                double stretchAlong = instStretch.dot(launchDir);
                if (stretchAlong > 0.0) {
                    launch = launch.add(launchDir.scale(stretchAlong * CATAPULT_WHIP_BONUS));
                }
            }

            if (launch.lengthSqr() > MAX_CATAPULT_SPEED * MAX_CATAPULT_SPEED) {
                launch = launch.normalize().scale(MAX_CATAPULT_SPEED);
            }
            return launch;
        }

        private static double computeMassAdjustedOmega(float massKg) {
            double safeMass = Math.max(0.35, Float.isFinite(massKg) ? massKg : 4.0f);
            double factor = Math.pow(safeMass / 4.0, 0.14);
            factor = Math.max(0.78, Math.min(1.38, factor));
            return SPRING_OMEGA / factor;
        }
    }
}
