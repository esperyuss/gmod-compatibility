package com.gmodmodels.common.physics;

import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * World solid-block collision abstraction for unit-testable rigid-body simulation.
 */
@FunctionalInterface
public interface VoxelCollider {
    void collectSolidBoxes(AABB queryBox, List<AABB> outBoxes);
}
