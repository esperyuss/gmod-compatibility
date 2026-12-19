package com.gmodmodels.client.render;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless JUnit 5 tests for {@link RenderPassPolicy#shouldFlipFrontFace(Matrix4f, Matrix4f)}.
 */
class RenderPassPolicyTest {

    @Test
    void worldPerspectiveOnlyFlipsWhenModelViewMirrors() {
        Matrix4f persp = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1000.0f);
        Matrix4f normalMv = new Matrix4f().translation(0.0f, 0.0f, -5.0f);
        Matrix4f mirroredMv = new Matrix4f().translation(0.0f, 0.0f, -5.0f).scale(-1.0f, 1.0f, 1.0f);

        assertFalse(RenderPassPolicy.shouldFlipFrontFace(persp, normalMv));
        assertTrue(RenderPassPolicy.shouldFlipFrontFace(persp, mirroredMv));
    }

    @Test
    void inventoryScreenOrthoAndNegativeZKeepStandardCcwWinding() {
        // Matches Minecraft GameRenderer GUI ortho projection (Y flipped down, det3 > 0)
        Matrix4f guiOrtho = new Matrix4f().setOrtho(0.0f, 800.0f, 450.0f, 0.0f, 1000.0f, 21000.0f);

        // Matches InventoryScreen.renderEntityInInventory: scale(s, s, -s) * rotateZ(PI) * rotateY(-PI)
        Matrix4f inventoryMv = new Matrix4f()
                .translation(0.0f, 0.0f, -11000.0f)
                .translate(100.0f, 100.0f, 50.0f)
                .scale(30.0f, 30.0f, -30.0f)
                .rotateZ((float) Math.PI)
                .rotateY((float) -Math.PI);

        // Matches vanilla GUI item rendering: scale(16, -16, 16)
        Matrix4f guiItemMv = new Matrix4f()
                .translation(0.0f, 0.0f, -11000.0f)
                .translate(100.0f, 100.0f, 50.0f)
                .scale(16.0f, -16.0f, 16.0f);

        // Unflipped modelView under Y-flipped GUI ortho truly mirrors screen winding
        Matrix4f unflippedMv = new Matrix4f()
                .translation(0.0f, 0.0f, -11000.0f)
                .scale(16.0f, 16.0f, 16.0f);

        assertFalse(RenderPassPolicy.shouldFlipFrontFace(guiOrtho, inventoryMv));
        assertFalse(RenderPassPolicy.shouldFlipFrontFace(guiOrtho, guiItemMv));
        assertTrue(RenderPassPolicy.shouldFlipFrontFace(guiOrtho, unflippedMv));
    }

    @Test
    void shadowOrthoAndDegenerateMatricesAreHandledSafely() {
        Matrix4f shadowOrtho = new Matrix4f().setOrtho(-32.0f, 32.0f, -32.0f, 32.0f, 0.0f, 256.0f);
        assertFalse(RenderPassPolicy.shouldFlipFrontFace(shadowOrtho, new Matrix4f()));
        assertTrue(RenderPassPolicy.shouldFlipFrontFace(shadowOrtho, new Matrix4f().scale(-1.0f, 1.0f, 1.0f)));
        assertFalse(RenderPassPolicy.shouldFlipFrontFace(null, new Matrix4f()));
        assertFalse(RenderPassPolicy.shouldFlipFrontFace(shadowOrtho, new Matrix4f().zero()));
    }
}
