package com.gmodmodels.client.render;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class NextbotBillboardMathTest {
    private static final float EPS = 1.0e-4f;

    @Test
    void cardinalDirectionsFaceCameraStraightOn() {
        // South (+Z) -> 0 deg
        assertEquals(0.0f, NextbotBillboardMath.computeYawDegrees(0.0, 10.0, 0.0, 0.0), EPS);
        // East (+X) -> +90 deg
        assertEquals(90.0f, NextbotBillboardMath.computeYawDegrees(10.0, 0.0, 0.0, 0.0), EPS);
        // North (-Z) -> 180 deg
        assertEquals(180.0f, Math.abs(NextbotBillboardMath.computeYawDegrees(0.0, -10.0, 0.0, 0.0)), EPS);
        // West (-X) -> -90 deg
        assertEquals(-90.0f, NextbotBillboardMath.computeYawDegrees(-10.0, 0.0, 0.0, 0.0), EPS);

        // Verify JOML Axis.YP rotation matches computed normal for all cardinals and a diagonal
        double[][] cases = {
                {0.0, 10.0},
                {10.0, 0.0},
                {0.0, -10.0},
                {-10.0, 0.0},
                {7.0, 7.0},
                {-3.0, -9.0}
        };
        for (double[] cam : cases) {
            float yaw = NextbotBillboardMath.computeYawDegrees(cam[0], cam[1], 0.0, 0.0);
            Vector3f expected = new Vector3f((float) cam[0], 0.0f, (float) cam[1]).normalize();
            Vector3f rotated = new Quaternionf()
                    .rotationY((float) Math.toRadians(yaw))
                    .transform(new Vector3f(0.0f, 0.0f, 1.0f));
            assertEquals(expected.x, rotated.x, EPS);
            assertEquals(0.0f, rotated.y, EPS);
            assertEquals(expected.z, rotated.z, EPS);

            float[] helperNormal = NextbotBillboardMath.computeForwardNormal(yaw);
            assertEquals(expected.x, helperNormal[0], EPS);
            assertEquals(0.0f, helperNormal[1], EPS);
            assertEquals(expected.z, helperNormal[2], EPS);
        }
    }

    @Test
    void degenerateAndNonFiniteCameraOffsetsReturnZero() {
        assertEquals(0.0f, NextbotBillboardMath.computeYawDegrees(5.0, -3.0, 5.0, -3.0), EPS);
        assertEquals(0.0f, NextbotBillboardMath.computeYawDegrees(5.0 + 1.0e-7, -3.0, 5.0, -3.0), EPS);
        assertEquals(0.0f, NextbotBillboardMath.computeYawDegrees(Double.NaN, 5.0, 0.0, 0.0), EPS);
        assertEquals(0.0f, NextbotBillboardMath.computeYawDegrees(0.0, Double.POSITIVE_INFINITY, 0.0, 0.0), EPS);
    }

    @Test
    void quadVerticesAndUvsAreUprightAndUnmirrored() {
        NextbotBillboardMath.BillboardQuad quad = NextbotBillboardMath.buildLocalQuad(2.0f, 3.0f);
        // BL, BR, TR, TL
        assertEquals(-1.0f, quad.x()[0], EPS);
        assertEquals(0.0f, quad.y()[0], EPS);
        assertEquals(0.0f, quad.u()[0], EPS);
        assertEquals(1.0f, quad.v()[0], EPS);

        assertEquals(1.0f, quad.x()[1], EPS);
        assertEquals(0.0f, quad.y()[1], EPS);
        assertEquals(1.0f, quad.u()[1], EPS);
        assertEquals(1.0f, quad.v()[1], EPS);

        assertEquals(1.0f, quad.x()[2], EPS);
        assertEquals(3.0f, quad.y()[2], EPS);
        assertEquals(1.0f, quad.u()[2], EPS);
        assertEquals(0.0f, quad.v()[2], EPS);

        assertEquals(-1.0f, quad.x()[3], EPS);
        assertEquals(3.0f, quad.y()[3], EPS);
        assertEquals(0.0f, quad.u()[3], EPS);
        assertEquals(0.0f, quad.v()[3], EPS);

        // Pre-rotated East quad faces +X
        NextbotBillboardMath.BillboardQuad east = NextbotBillboardMath.buildBillboardQuad(2.0f, 2.0f, 90.0f);
        assertEquals(1.0f, east.normalX(), EPS);
        assertEquals(0.0f, east.normalZ(), EPS);
        assertEquals(0.0f, east.x()[0], EPS);
        assertEquals(1.0f, east.z()[0], EPS);
        assertEquals(-1.0f, east.z()[1], EPS);
    }

    @Test
    void selectsBestAudioCandidateByVolumeWeightedGain() {
        assertNull(NextbotBillboardMath.selectBestAudioCandidate(List.of()));

        // All out of range or muted -> null
        assertNull(NextbotBillboardMath.selectBestAudioCandidate(List.of(
                new NextbotBillboardMath.AudioCandidate(1, 0, 0, 0, 1.0f, 32.0f, 32.0),
                new NextbotBillboardMath.AudioCandidate(2, 0, 0, 0, 0.0f, 64.0f, 2.0)
        )));

        // Farther but much louder + larger range wins over quiet close instance
        // cand 1: vol 0.4 * (1 - 10/32) = 0.275
        // cand 2: vol 2.0 * (1 - 16/64) = 1.500
        NextbotBillboardMath.AudioCandidate quietClose =
                new NextbotBillboardMath.AudioCandidate(1, 1, 0, 0, 0.4f, 32.0f, 10.0);
        NextbotBillboardMath.AudioCandidate loudWide =
                new NextbotBillboardMath.AudioCandidate(2, 2, 0, 0, 2.0f, 64.0f, 16.0);
        NextbotBillboardMath.AudioCandidate picked =
                NextbotBillboardMath.selectBestAudioCandidate(List.of(quietClose, loudWide));
        assertNotNull(picked);
        assertEquals(2, picked.entityId());

        // Tie breaks by shorter distance, then lowest entity ID
        NextbotBillboardMath.AudioCandidate tieFar =
                new NextbotBillboardMath.AudioCandidate(10, 0, 0, 0, 1.0f, 64.0f, 32.0); // gain 0.5
        NextbotBillboardMath.AudioCandidate tieClose =
                new NextbotBillboardMath.AudioCandidate(20, 0, 0, 0, 1.0f, 32.0f, 16.0); // gain 0.5
        picked = NextbotBillboardMath.selectBestAudioCandidate(List.of(tieFar, tieClose));
        assertNotNull(picked);
        assertEquals(20, picked.entityId());

        NextbotBillboardMath.AudioCandidate sameHighId =
                new NextbotBillboardMath.AudioCandidate(9, 0, 0, 0, 1.0f, 32.0f, 8.0);
        NextbotBillboardMath.AudioCandidate sameLowId =
                new NextbotBillboardMath.AudioCandidate(3, 0, 0, 0, 1.0f, 32.0f, 8.0);
        picked = NextbotBillboardMath.selectBestAudioCandidate(List.of(sameHighId, sameLowId));
        assertNotNull(picked);
        assertEquals(3, picked.entityId());
    }

    @Test
    void effectiveGainClampsVolumeAndAttenuation() {
        assertEquals(0.0f, NextbotBillboardMath.computeEffectiveGain(1.0f, 40.0, 32.0f), EPS);
        assertEquals(0.0f, NextbotBillboardMath.computeEffectiveGain(-0.5f, 5.0, 32.0f), EPS);
        assertEquals(2.0f, NextbotBillboardMath.computeEffectiveGain(5.0f, 0.0, 32.0f), EPS);
        assertEquals(0.5f, NextbotBillboardMath.computeEffectiveGain(1.0f, 16.0, 32.0f), EPS);
        assertEquals(0.0f, NextbotBillboardMath.computeEffectiveGain(1.0f, Double.NaN, 32.0f), EPS);
    }
}
