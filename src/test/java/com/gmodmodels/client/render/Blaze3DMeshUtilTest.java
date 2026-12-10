package com.gmodmodels.client.render;

import com.gmodmodels.source.model.SourceMaterial;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Blaze3DMeshUtilTest {

    @Test
    void expandTrianglesToQuadIndicesEmitsDegenerateQuadsAndKeepsFirstThreeDistinct() {
        int[] triIndices = {0, 1, 2, 2, 3, 4};
        int[] quads = Blaze3DMeshUtil.expandTrianglesToQuadIndices(triIndices, 5);

        assertArrayEquals(new int[]{0, 1, 2, 2, 2, 3, 4, 4}, quads);
        assertEquals(0, quads.length % 4);
        for (int q = 0; q < quads.length; q += 4) {
            assertNotEquals(quads[q], quads[q + 1]);
            assertNotEquals(quads[q + 1], quads[q + 2]);
            assertNotEquals(quads[q], quads[q + 2]);
            assertEquals(quads[q + 2], quads[q + 3]);
        }
    }

    @Test
    void expandTrianglesToQuadIndicesDropsIncompleteAndOutOfRangeWithoutShifting() {
        // Tri 0 valid (0,1,2), Tri 1 invalid negative (-1,2,3), Tri 2 invalid OOB (1,5,2),
        // Tri 3 valid (2,3,4), plus 2 trailing stray indices (0,1)
        int[] triIndices = {0, 1, 2, -1, 2, 3, 1, 5, 2, 2, 3, 4, 0, 1};
        int[] quads = Blaze3DMeshUtil.expandTrianglesToQuadIndices(triIndices, 5);

        assertArrayEquals(new int[]{0, 1, 2, 2, 2, 3, 4, 4}, quads);
    }

    @Test
    void expandTrianglesToQuadIndicesHandlesNullEmptyAndNonPositiveVertexCount() {
        assertArrayEquals(new int[0], Blaze3DMeshUtil.expandTrianglesToQuadIndices(null, 10));
        assertArrayEquals(new int[0], Blaze3DMeshUtil.expandTrianglesToQuadIndices(new int[0], 10));
        assertArrayEquals(new int[0], Blaze3DMeshUtil.expandTrianglesToQuadIndices(new int[]{0, 1}, 10));
        assertArrayEquals(new int[0], Blaze3DMeshUtil.expandTrianglesToQuadIndices(new int[]{0, 1, 2}, 0));
        assertArrayEquals(new int[0], Blaze3DMeshUtil.expandTrianglesToQuadIndices(new int[]{0, 1, 2}, -3));
    }

    @Test
    void shouldForceOpaqueAlphaHandlesAllSourceMaterialModes() {
        assertTrue(Blaze3DMeshUtil.shouldForceOpaqueAlpha(null));

        SourceMaterial opaque = SourceMaterial.builder("opaque").build();
        assertTrue(Blaze3DMeshUtil.shouldForceOpaqueAlpha(opaque));

        SourceMaterial alphaTest = SourceMaterial.builder("alphatest").alphaTest(true).build();
        assertFalse(Blaze3DMeshUtil.shouldForceOpaqueAlpha(alphaTest));

        SourceMaterial translucent = SourceMaterial.builder("translucent").translucent(true).build();
        assertFalse(Blaze3DMeshUtil.shouldForceOpaqueAlpha(translucent));

        SourceMaterial additive = SourceMaterial.builder("additive").additive(true).build();
        assertFalse(Blaze3DMeshUtil.shouldForceOpaqueAlpha(additive));

        SourceMaterial selfIllum = SourceMaterial.builder("selfillum").translucent(true).selfIllum(true).build();
        assertTrue(Blaze3DMeshUtil.shouldForceOpaqueAlpha(selfIllum));

        SourceMaterial blendTint = SourceMaterial.builder("blendtint").alphaTest(true).blendTintByBaseAlpha(true).build();
        assertTrue(Blaze3DMeshUtil.shouldForceOpaqueAlpha(blendTint));
    }
}
