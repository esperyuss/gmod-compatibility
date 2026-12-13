package com.gmodmodels.client.render;

import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceTextureData;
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

        SourceMaterial eyeRefract = SourceMaterial.builder("eye_r").shaderName("EyeRefract").alphaTest(true).build();
        assertTrue(Blaze3DMeshUtil.shouldForceOpaqueAlpha(eyeRefract));

        SourceMaterial eyes = SourceMaterial.builder("eye_l").shaderName("Eyes").translucent(true).build();
        assertTrue(Blaze3DMeshUtil.shouldForceOpaqueAlpha(eyes));
    }

    @Test
    void compositeEyesTextureBlendsTransparentBorderOverScleraAndPreservesOpaqueIris() {
        SourceTextureData whiteSclera = new SourceTextureData(
                "white", 1, 1, new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255}, false, false);
        SourceTextureData blackSclera = new SourceTextureData(
                "black", 1, 1, new byte[]{0, 0, 0, (byte) 255}, false, false);
        // 2x1 iris: pixel 0 is transparent border (0,0,0,0), pixel 1 is opaque green pupil (20, 200, 40, 255)
        SourceTextureData sonicStyleIris = new SourceTextureData(
                "pupil", 2, 1,
                new byte[]{0, 0, 0, 0, 20, (byte) 200, 40, (byte) 255},
                false, false
        );

        SourceTextureData sonicComp = Blaze3DMeshUtil.compositeEyesTexture(whiteSclera, sonicStyleIris);
        assertTrue(sonicComp.clampS());
        assertTrue(sonicComp.clampT());
        // Pixel 0 -> white sclera, opaque
        assertEquals(255, sonicComp.rgbaBytes()[0] & 0xFF);
        assertEquals(255, sonicComp.rgbaBytes()[1] & 0xFF);
        assertEquals(255, sonicComp.rgbaBytes()[2] & 0xFF);
        assertEquals(255, sonicComp.rgbaBytes()[3] & 0xFF);
        // Pixel 1 -> green pupil, opaque
        assertEquals(20, sonicComp.rgbaBytes()[4] & 0xFF);
        assertEquals(200, sonicComp.rgbaBytes()[5] & 0xFF);
        assertEquals(40, sonicComp.rgbaBytes()[6] & 0xFF);
        assertEquals(255, sonicComp.rgbaBytes()[7] & 0xFF);

        SourceTextureData metalComp = Blaze3DMeshUtil.compositeEyesTexture(blackSclera, sonicStyleIris);
        // Pixel 0 -> black sclera, opaque
        assertEquals(0, metalComp.rgbaBytes()[0] & 0xFF);
        assertEquals(0, metalComp.rgbaBytes()[1] & 0xFF);
        assertEquals(0, metalComp.rgbaBytes()[2] & 0xFF);
        assertEquals(255, metalComp.rgbaBytes()[3] & 0xFF);
        // Pixel 1 -> green pupil, opaque
        assertEquals(20, metalComp.rgbaBytes()[4] & 0xFF);
        assertEquals(200, metalComp.rgbaBytes()[5] & 0xFF);
        assertEquals(40, metalComp.rgbaBytes()[6] & 0xFF);

        // Opaque iris (Peter Griffin style): pixel 0 off-white (234,232,234,255), pixel 1 black pupil (30,31,30,255)
        SourceTextureData peterStyleIris = new SourceTextureData(
                "eyeball_l", 2, 1,
                new byte[]{(byte) 234, (byte) 232, (byte) 234, (byte) 255, 30, 31, 30, (byte) 255},
                false, false
        );
        SourceTextureData peterComp = Blaze3DMeshUtil.compositeEyesTexture(whiteSclera, peterStyleIris);
        assertEquals(234, peterComp.rgbaBytes()[0] & 0xFF);
        assertEquals(30, peterComp.rgbaBytes()[4] & 0xFF);
        assertEquals(255, peterComp.rgbaBytes()[7] & 0xFF);
    }
}
