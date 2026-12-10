package com.gmodmodels.common.physics;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Minecraft {@link Level} implementation of {@link VoxelCollider}.
 */
public final class MinecraftVoxelCollider implements VoxelCollider {
    private final Level level;
    private final @Nullable Entity entity;

    public MinecraftVoxelCollider(Level level, @Nullable Entity entity) {
        this.level = level;
        this.entity = entity;
    }

    @Override
    public void collectSolidBoxes(AABB queryBox, List<AABB> outBoxes) {
        if (level == null || queryBox == null || outBoxes == null) {
            return;
        }
        Iterable<VoxelShape> collisions = level.getBlockCollisions(entity, queryBox);
        for (VoxelShape shape : collisions) {
            if (shape.isEmpty()) {
                continue;
            }
            shape.forAllBoxes((x0, y0, z0, x1, y1, z1) ->
                    outBoxes.add(new AABB(x0, y0, z0, x1, y1, z1)));
        }
    }
}
