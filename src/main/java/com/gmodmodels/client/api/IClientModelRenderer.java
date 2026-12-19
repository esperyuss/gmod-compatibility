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

    /**
     * Renders the GUI 3D preview with an additional camera-space translation (pan) in the X, Y and
     * Z axes. Default implementation ignores the pan and delegates to the legacy overload for
     * compatibility.
     */
    default void renderGuiPreview(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            float yawDeg,
            float pitchDeg,
            float zoom,
            float panX,
            float panY,
            float panZ,
            ModelAppearanceConfig config,
            float partialTick
    ) {
        renderGuiPreview(graphics, x, y, width, height, yawDeg, pitchDeg, zoom, config, partialTick);
    }

    void invalidateGpuCaches();

    EntityRenderer<Entity> createFigureRenderer(EntityRendererProvider.Context context);

    EntityRenderer<GModProjectileEntity> createProjectileRenderer(EntityRendererProvider.Context context);
}
