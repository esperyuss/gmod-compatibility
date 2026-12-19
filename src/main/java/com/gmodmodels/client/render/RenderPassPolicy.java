package com.gmodmodels.client.render;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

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

    /**
     * Returns {@code true} when triangle front-face winding must be flipped ({@code GL_CW} / swapped
     * vertex order) so backface culling keeps outward faces visible for the combined
     * {@code projection * modelView} transform.
     *
     * <p>Checking {@code modelView.determinant3x3() < 0} alone breaks in Minecraft's
     * {@code InventoryScreen}, which pairs a negative-Z {@code modelView} ({@code scale(s, s, -s)})
     * with a Y-flipped GUI orthographic projection ({@code det3(P) > 0}); together they cancel back
     * to standard CCW screen-space winding.</p>
     */
    public static boolean shouldFlipFrontFace(@Nullable Matrix4f projection, @Nullable Matrix4f modelView) {
        if (projection == null || modelView == null) {
            return false;
        }
        double projDet = determinant3x3Double(projection);
        double mvDet = determinant3x3Double(modelView);
        if (projDet == 0.0 || mvDet == 0.0 || !Double.isFinite(projDet) || !Double.isFinite(mvDet)) {
            return false;
        }
        return (projDet < 0.0) == (mvDet < 0.0);
    }

    private static double determinant3x3Double(Matrix4f m) {
        double m00 = m.m00();
        double m01 = m.m01();
        double m02 = m.m02();
        double m10 = m.m10();
        double m11 = m.m11();
        double m12 = m.m12();
        double m20 = m.m20();
        double m21 = m.m21();
        double m22 = m.m22();
        return m00 * (m11 * m22 - m12 * m21)
                - m10 * (m01 * m22 - m02 * m21)
                + m20 * (m01 * m12 - m02 * m11);
    }
}
