package com.gmodmodels.client.render;

import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** One transform for the projectile and its tracer. Never modifies the simulated position. */
record ProjectileLaunchVisual(Vec3 offset, Vec3 direction, float travel) {
    /**
     * Frozen at launch, in world coordinates. Moving the camera or firing the next round must not
     * move earlier rounds. Spread and drop remain part of the actual interpolated position.
     */
    record FirstPersonPath(Vec3 spawn, Vec3 muzzle, double aimDistance) {
        static @Nullable FirstPersonPath create(Vec3 spawn, @Nullable Vec3 muzzle, double aimDistance) {
            if (muzzle == null || !Double.isFinite(aimDistance) || aimDistance <= 0.0
                    || muzzle.distanceToSqr(spawn) > 16.0) {
                return null;
            }
            return new FirstPersonPath(spawn, muzzle, aimDistance);
        }

        /** Use LevelRenderer's endpoints for interpolation, keeping the original spawn as the reference. */
        ProjectileLaunchVisual interpolate(Vec3 previous, Vec3 current, Vec3 velocity, float partialTick) {
            Vec3 step = current.subtract(previous);
            return sample(previous.lerp(current, partialTick), step.lengthSqr() > 1.0e-8 ? step : velocity);
        }

        ProjectileLaunchVisual sample(Vec3 position, Vec3 motion) {
            Vec3 shift = muzzle.subtract(spawn);
            double progress = Math.min(1.0, position.distanceTo(spawn) / aimDistance);
            Vec3 offset = shift.scale(1.0 - progress);
            Vec3 direction = motion.normalize();
            if (progress < 1.0) {
                // The tracer follows the same line as the bullet, including the change in offset.
                direction = direction.subtract(shift.scale(1.0 / aimDistance)).normalize();
            }
            return new ProjectileLaunchVisual(offset, direction, (float) position.add(offset).distanceTo(muzzle));
        }
    }

    /** World models only need to compensate for animation during the first segment. */
    static ProjectileLaunchVisual sample(Vec3 start, Vec3 end, Vec3 velocity,
                                         @Nullable Vec3 muzzle, float progress) {
        Vec3 correction = muzzle != null ? muzzle.subtract(start) : Vec3.ZERO;
        Vec3 segment = end.subtract(start);
        if (segment.lengthSqr() < 1.0e-8) {
            segment = velocity;
        }
        // An entity already in flight can enter tracking range with a client age of zero.
        if (correction.lengthSqr() > 16.0 || segment.subtract(correction).dot(segment) <= 0.0) {
            correction = Vec3.ZERO;
        }
        Vec3 path = segment.subtract(correction);
        return new ProjectileLaunchVisual(correction.scale(1.0 - progress), path.normalize(),
                (float) (path.length() * progress));
    }
}
