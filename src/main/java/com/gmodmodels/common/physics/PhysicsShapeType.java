package com.gmodmodels.common.physics;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Geometric rigid-body classification derived from a Source model's vertices and skeleton.
 */
public enum PhysicsShapeType {
    SPHERE,
    BOX,
    CYLINDER,
    CAPSULE,
    CONVEX_POLYHEDRON,
    HUMANOID;

    public static PhysicsShapeType fromName(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return BOX;
        }
        String normalized = name.trim().toUpperCase(Locale.ROOT);
        for (PhysicsShapeType type : values()) {
            if (type.name().equals(normalized)) {
                return type;
            }
        }
        return BOX;
    }
}
