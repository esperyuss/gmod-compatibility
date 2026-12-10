package com.gmodmodels.client.render;

/**
 * Pure-Java rendering pass and fallback selection policies for world rendering,
 * shader shadow passes, and 3D GUI previews.
 */
public final class RenderPassPolicy {
    private RenderPassPolicy() {
    }

    /**
     * Returns {@code true} if Source models should be drawn in the current render pass.
     * Skips shader shadow passes when {@code modelShadowsEnabled} is {@code false}.
     */
    public static boolean shouldRenderCurrentPass(boolean modelShadowsEnabled, boolean renderingShadowPass) {
        return modelShadowsEnabled || !renderingShadowPass;
    }

    /**
     * Returns {@code true} if the 3D GUI preview should fall back to Blaze3D instead of the custom
     * GLSL 330 shader. Iris world shaderpacks do not render GUI screens into G-buffers, so GUI
     * previews remain on the custom shader unless forced or shader compilation failed.
     */
    public static boolean shouldUseGuiVanillaFallback(boolean forceVanillaShaderFallback, boolean customShaderReady) {
        return forceVanillaShaderFallback || !customShaderReady;
    }

    /**
     * Returns {@code true} if world rendering should use the CPU-skinned Blaze3D fallback
     * (required when an Iris shaderpack is active, forced by config, or custom shader init failed).
     */
    public static boolean shouldUseWorldVanillaFallback(
            boolean shaderPackInUse,
            boolean forceVanillaShaderFallback,
            boolean customShaderReady
    ) {
        return shaderPackInUse || forceVanillaShaderFallback || !customShaderReady;
    }
}
