package com.gmodmodels.client.api;

import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.common.entity.GModProjectileEntity;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.world.entity.Entity;

/**
 * Client-only rendering contract for Source Engine GUI previews, GPU cache invalidation, and entity renderers.
 */
public interface IClientModelRenderer {
    void renderGuiPreview(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            float yawDeg,
            float pitchDeg,
            float zoom,
            ModelAppearanceConfig config,
            float partialTick
    );

    void invalidateGpuCaches();

    EntityRenderer<Entity> createFigureRenderer(EntityRendererProvider.Context context);

    EntityRenderer<GModProjectileEntity> createProjectileRenderer(EntityRendererProvider.Context context);
}
