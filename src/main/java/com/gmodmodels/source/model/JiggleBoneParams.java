package com.gmodmodels.source.model;

/**
 * Immutable Source Engine jiggle bone physics parameters parsed from MDL {@code mstudiojigglebone_t}.
 *
 * <p>Flag bitmasks mirror Valve's {@code JIGGLE_*} constants.
 */
public record JiggleBoneParams(
        int flags,
        float length,
        float tipMass,
        float yawStiffness,
        float yawDamping,
        float pitchStiffness,
        float pitchDamping,
        float alongStiffness,
        float alongDamping,
        float angleLimit,
        float minYaw,
        float maxYaw,
        float yawFriction,
        float yawBounce,
        float minPitch,
        float maxPitch,
        float pitchFriction,
        float pitchBounce,
        float baseMass,
        float baseStiffness,
        float baseDamping,
        float baseMinLeft,
        float baseMaxLeft,
        float baseLeftFriction,
        float baseMinUp,
        float baseMaxUp,
        float baseUpFriction,
        float baseMinForward,
        float baseMaxForward,
        float baseForwardFriction
) {
    /** Flexible pendulum jiggle bone ({@code JIGGLE_IS_FLEXIBLE}). */
    public static final int IS_FLEXIBLE = 0x01;
    /** Rigid pendulum jiggle bone ({@code JIGGLE_IS_RIGID}). */
    public static final int IS_RIGID = 0x02;
    /** Constrain yaw rotation between {@code minYaw} and {@code maxYaw}. */
    public static final int HAS_YAW_CONSTRAINT = 0x04;
    /** Constrain pitch rotation between {@code minPitch} and {@code maxPitch}. */
    public static final int HAS_PITCH_CONSTRAINT = 0x08;
    /** Constrain total angular deflection to {@code angleLimit}. */
    public static final int HAS_ANGLE_CONSTRAINT = 0x10;
    /** Maintain rigid bone length ({@code JIGGLE_HAS_LENGTH_CONSTRAINT}). */
    public static final int HAS_LENGTH_CONSTRAINT = 0x20;
    /** Enable translational base spring simulation ({@code JIGGLE_HAS_BASE_SPRING}). */
    public static final int HAS_BASE_SPRING = 0x40;

    public boolean hasFlag(int mask) {
        return (flags & mask) != 0;
    }
}
