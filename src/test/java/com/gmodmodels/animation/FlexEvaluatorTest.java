package com.gmodmodels.animation;

import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceFlex;
import com.gmodmodels.source.model.SourceFlexVertAnim;
import com.gmodmodels.source.model.SourceMesh;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FlexEvaluatorTest {

    @Test
    void evaluatesUserFlexWeightsAndPeriodicAutoBlink() {
        LoadedSourceModel model = new LoadedSourceModel(
                "test:flex",
                "Flex",
                List.of(),
                List.of(),
                List.of(),
                new int[0][],
                List.of(),
                List.of(),
                List.of("blink", "eyes_closed", "smile"),
                1.0f,
                0.0f,
                new Vector3f(),
                new Vector3f(),
                new Vector3f()
        );

        ModelAppearanceConfig cfg = ModelAppearanceConfig.DEFAULT
                .withFlexWeight("smile", 0.75f);

        // Scan 0.0s .. 6.0s at 0.02s increments: auto-blink must fire at least once between 3.3s and 5.6s
        float maxBlinkSeen = 0.0f;
        float firstBlinkTime = -1.0f;
        for (float t = 0.0f; t <= 6.0f; t += 0.02f) {
            EntityAnimInput input = inputAt(t, cfg);
            Map<String, Float> weights = FlexEvaluator.evaluate("npc-1", model, input, true, true);
            assertEquals(0.75f, weights.get("smile"), 1e-5f);
            float blink = weights.getOrDefault("blink", 0.0f);
            float eyesClosed = weights.getOrDefault("eyes_closed", 0.0f);
            assertEquals(blink, eyesClosed, 1e-5f);
            if (blink > 0.05f && firstBlinkTime < 0.0f) {
                firstBlinkTime = t;
            }
            maxBlinkSeen = Math.max(maxBlinkSeen, blink);
        }

        assertTrue(maxBlinkSeen > 0.7f, "Auto-blink should peak near 1.0 during a 6s window");
        assertTrue(firstBlinkTime >= 3.3f && firstBlinkTime <= 5.6f, "First blink expected in ~3.5-5.5s, got " + firstBlinkTime);

        // When autoBlinkEnabled is false, blink should remain absent unless explicitly set by user
        Map<String, Float> noBlink = FlexEvaluator.evaluate("npc-1", model, inputAt(firstBlinkTime, cfg), true, false);
        assertFalse(noBlink.containsKey("blink"));
        assertEquals(0.75f, noBlink.get("smile"), 1e-5f);

        // When enableFacialFlexes is false, result must be empty
        assertTrue(FlexEvaluator.evaluate("npc-1", model, inputAt(firstBlinkTime, cfg), false, true).isEmpty());
    }

    @Test
    void configSafeReadDoesNotThrowOutsideNeoForgeBus() {
        LoadedSourceModel model = new LoadedSourceModel(
                "test:safe", "Safe", List.of(), List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of("blink"), 1.0f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
        Map<String, Float> weights = assertDoesNotThrow(
                () -> FlexEvaluator.evaluate("safe", model, inputAt(0.0f, ModelAppearanceConfig.DEFAULT.withFlexWeight("smile", 0.5f)))
        );
        assertEquals(0.5f, weights.get("smile"), 1e-5f);
    }

    @Test
    void applyFlexMorphsAccumulatesSparseDeltasAndRenormalizesNormals() {
        float[] positions = new float[]{
                0.0f, 0.0f, 0.0f,
                1.0f, 2.0f, 3.0f
        };
        float[] normals = new float[]{
                0.0f, 1.0f, 0.0f,
                0.0f, 0.0f, 1.0f
        };

        SourceFlex smile = new SourceFlex("smile", List.of(
                new SourceFlexVertAnim(0, 0.2f, 0.4f, -0.2f, 1.0f, 0.0f, 0.0f)
        ));
        SourceFlex blink = new SourceFlex("blink", List.of(
                new SourceFlexVertAnim(0, 0.0f, -0.1f, 0.0f, 0.0f, 0.0f, 0.0f)
        ));

        SourceMesh mesh = new SourceMesh(
                0,
                positions,
                normals,
                null,
                null,
                null,
                null,
                new int[]{0, 1, 0},
                List.of(smile, blink)
        );

        float[] outPos = new float[positions.length];
        float[] outNorm = new float[normals.length];
        FlexEvaluator.applyFlexMorphs(mesh, Map.of("smile", 0.5f, "blink", 1.0f), outPos, outNorm);

        // Vertex 0 position: (0.2*0.5, 0.4*0.5 - 0.1*1.0, -0.2*0.5) = (0.1, 0.1, -0.1)
        assertEquals(0.1f, outPos[0], 1e-5f);
        assertEquals(0.1f, outPos[1], 1e-5f);
        assertEquals(-0.1f, outPos[2], 1e-5f);

        // Vertex 1 untouched
        assertEquals(1.0f, outPos[3], 1e-5f);
        assertEquals(2.0f, outPos[4], 1e-5f);
        assertEquals(3.0f, outPos[5], 1e-5f);

        // Vertex 0 normal: (0,1,0) + (0.5,0,0) = (0.5, 1.0, 0.0), normalized
        float expectedLen = (float) Math.sqrt(0.25f + 1.0f);
        assertEquals(0.5f / expectedLen, outNorm[0], 1e-5f);
        assertEquals(1.0f / expectedLen, outNorm[1], 1e-5f);
        assertEquals(0.0f, outNorm[2], 1e-5f);
    }

    private static EntityAnimInput inputAt(float ageSeconds, ModelAppearanceConfig cfg) {
        return new EntityAnimInput(
                ageSeconds, 0.02f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                false, false, true, false, false, false, false, false,
                new Vector3f(), 0.0f, cfg
        );
    }
}
