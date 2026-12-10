package com.gmodmodels.client;

import com.gmodmodels.client.render.RenderPassPolicy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RenderPassPolicyTest {

    @Test
    void guiPreviewUsesCustomShaderUnderIrisUnlessForcedOrUnavailable() {
        // Iris shaderpack active in world -> world uses Blaze3D fallback, GUI stays on custom GL33 shader
        assertTrue(RenderPassPolicy.shouldUseWorldVanillaFallback(true, false, true));
        assertFalse(RenderPassPolicy.shouldUseGuiVanillaFallback(false, true));

        // Forced vanilla fallback or failed custom shader -> both use fallback
        assertTrue(RenderPassPolicy.shouldUseGuiVanillaFallback(true, true));
        assertTrue(RenderPassPolicy.shouldUseGuiVanillaFallback(false, false));
        assertTrue(RenderPassPolicy.shouldUseWorldVanillaFallback(false, true, true));
        assertTrue(RenderPassPolicy.shouldUseWorldVanillaFallback(false, false, false));

        // Vanilla without shaderpack and custom shader ready -> neither uses fallback
        assertFalse(RenderPassPolicy.shouldUseWorldVanillaFallback(false, false, true));
    }

    @Test
    void shadowPassSkippedOnlyWhenModelShadowsDisabled() {
        // Model shadows disabled: skip shadow pass, still render main pass
        assertFalse(RenderPassPolicy.shouldRenderCurrentPass(false, true));
        assertTrue(RenderPassPolicy.shouldRenderCurrentPass(false, false));

        // Model shadows enabled: render both main pass and shadow pass
        assertTrue(RenderPassPolicy.shouldRenderCurrentPass(true, true));
        assertTrue(RenderPassPolicy.shouldRenderCurrentPass(true, false));
    }
}
