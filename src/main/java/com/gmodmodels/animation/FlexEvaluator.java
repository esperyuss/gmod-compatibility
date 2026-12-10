package com.gmodmodels.animation;

import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceFlex;
import com.gmodmodels.source.model.SourceFlexVertAnim;
import com.gmodmodels.source.model.SourceMesh;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Evaluates facial flex controller weights (combining user overrides and periodic auto-blink)
 * and provides sparse CPU vertex morphing for {@link SourceMesh}.
 *
 * <p>100% server-safe (guards {@link ModClientConfig} reads safely for dedicated servers and unit tests).
 */
public final class FlexEvaluator {

    private static final float BLINK_DURATION_SECONDS = 0.16f;
    private static final float MIN_BLINK_INTERVAL = 3.5f;
    private static final float MAX_BLINK_INTERVAL = 5.5f;
    private static final Set<String> BLINK_FLEX_NAMES = Set.of(
            "blink",
            "eyes_closed",
            "eye_blink",
            "blink_left",
            "blink_right"
    );

    private FlexEvaluator() {
    }

    /**
     * Computes effective facial flex weights using {@link ModClientConfig} flags (safe when config is unbound).
     */
    public static Map<String, Float> evaluate(String instanceKey, LoadedSourceModel model, EntityAnimInput input) {
        return evaluate(instanceKey, model, input, isFacialFlexesEnabled(), isAutoBlinkEnabled());
    }

    /**
     * Computes effective facial flex weights with explicit feature flags.
     */
    public static Map<String, Float> evaluate(
            String instanceKey,
            LoadedSourceModel model,
            EntityAnimInput input,
            boolean enableFacialFlexes,
            boolean autoBlinkEnabled
    ) {
        if (!enableFacialFlexes || model == null || input == null) {
            return Map.of();
        }

        Map<String, Float> userWeights = input.config().flexWeights();
        Map<String, Float> resolved = new LinkedHashMap<>();

        if (userWeights != null) {
            for (Map.Entry<String, Float> entry : userWeights.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                    float w = clamp01(entry.getValue());
                    if (w > 0.0f) {
                        resolved.put(entry.getKey(), w);
                    }
                }
            }
        }

        if (autoBlinkEnabled && !input.config().frozen()) {
            float blinkWeight = computeAutoBlinkWeight(instanceKey, input.ageSeconds());
            if (blinkWeight > 0.0f) {
                List<String> modelFlexes = model.flexNames();
                for (String flexName : modelFlexes) {
                    if (isBlinkFlexName(flexName)) {
                        float existing = resolved.getOrDefault(flexName, 0.0f);
                        resolved.put(flexName, Math.max(existing, blinkWeight));
                    }
                }
            }
        }

        return resolved.isEmpty() ? Map.of() : Collections.unmodifiableMap(resolved);
    }

    /**
     * Computes a deterministic periodic blink weight in {@code [0, 1]} occurring every ~3.5-5.5 seconds.
     */
    public static float computeAutoBlinkWeight(String instanceKey, float ageSeconds) {
        if (!Float.isFinite(ageSeconds) || ageSeconds < 0.0f) {
            return 0.0f;
        }
        int seed = instanceKey != null ? instanceKey.hashCode() : 0;
        // Walk deterministic pseudo-random blink intervals of 3.5..5.5s so blinks look organic
        float cursor = 0.0f;
        int cycle = 0;
        while (true) {
            float interval = blinkIntervalForCycle(seed, cycle);
            float nextCursor = cursor + interval;
            if (ageSeconds < nextCursor) {
                float timeUntilBlink = nextCursor - ageSeconds;
                if (timeUntilBlink <= BLINK_DURATION_SECONDS) {
                    // Raised cosine pulse 0 -> 1 -> 0 over BLINK_DURATION_SECONDS
                    float phase = 1.0f - (timeUntilBlink / BLINK_DURATION_SECONDS);
                    return (float) (0.5 * (1.0 - Math.cos(2.0 * Math.PI * phase)));
                }
                return 0.0f;
            }
            cursor = nextCursor;
            cycle++;
            if (cycle > 100_000) {
                // Prevent long loop for extreme ageSeconds by folding into a representative 4.5s window
                float avgPeriod = 0.5f * (MIN_BLINK_INTERVAL + MAX_BLINK_INTERVAL);
                float mod = ageSeconds % avgPeriod;
                if (mod >= avgPeriod - BLINK_DURATION_SECONDS) {
                    float phase = (mod - (avgPeriod - BLINK_DURATION_SECONDS)) / BLINK_DURATION_SECONDS;
                    return (float) (0.5 * (1.0 - Math.cos(2.0 * Math.PI * phase)));
                }
                return 0.0f;
            }
        }
    }

    /**
     * Applies sparse CPU facial flex morphs from {@code mesh.flexes()} into {@code outPositions}
     * and {@code outNormals} (starting from {@code mesh.positions()} and {@code mesh.normals()}).
     */
    public static void applyFlexMorphs(
            SourceMesh mesh,
            Map<String, Float> weights,
            float[] outPositions,
            float[] outNormals
    ) {
        if (mesh == null || outPositions == null) {
            return;
        }
        float[] basePos = mesh.positions();
        int posCopyLen = Math.min(basePos.length, outPositions.length);
        System.arraycopy(basePos, 0, outPositions, 0, posCopyLen);

        float[] baseNorm = mesh.normals();
        int normCopyLen = outNormals != null ? Math.min(baseNorm.length, outNormals.length) : 0;
        if (outNormals != null && normCopyLen > 0) {
            System.arraycopy(baseNorm, 0, outNormals, 0, normCopyLen);
        }

        if (weights == null || weights.isEmpty() || mesh.flexes().isEmpty()) {
            return;
        }

        boolean normalsModified = false;
        for (SourceFlex flex : mesh.flexes()) {
            float w = lookupWeight(weights, flex.name());
            if (w <= 1e-5f) {
                continue;
            }
            for (SourceFlexVertAnim anim : flex.vertAnims()) {
                int vi = anim.vertexIndex();
                int pIdx = vi * 3;
                if (vi < 0 || pIdx + 2 >= outPositions.length) {
                    continue;
                }
                outPositions[pIdx] += anim.deltaX() * w;
                outPositions[pIdx + 1] += anim.deltaY() * w;
                outPositions[pIdx + 2] += anim.deltaZ() * w;

                if (outNormals != null && pIdx + 2 < outNormals.length) {
                    float nx = anim.normalDeltaX();
                    float ny = anim.normalDeltaY();
                    float nz = anim.normalDeltaZ();
                    if (nx != 0.0f || ny != 0.0f || nz != 0.0f) {
                        outNormals[pIdx] += nx * w;
                        outNormals[pIdx + 1] += ny * w;
                        outNormals[pIdx + 2] += nz * w;
                        normalsModified = true;
                    }
                }
            }
        }

        if (normalsModified && outNormals != null) {
            int vertCount = normCopyLen / 3;
            for (int v = 0; v < vertCount; v++) {
                int i = v * 3;
                float nx = outNormals[i];
                float ny = outNormals[i + 1];
                float nz = outNormals[i + 2];
                float lenSq = nx * nx + ny * ny + nz * nz;
                if (lenSq > 1e-12f && Math.abs(lenSq - 1.0f) > 1e-4f) {
                    float invLen = (float) (1.0 / Math.sqrt(lenSq));
                    outNormals[i] = nx * invLen;
                    outNormals[i + 1] = ny * invLen;
                    outNormals[i + 2] = nz * invLen;
                }
            }
        }
    }

    private static float lookupWeight(Map<String, Float> weights, String flexName) {
        Float exact = weights.get(flexName);
        if (exact != null) {
            return clamp01(exact);
        }
        for (Map.Entry<String, Float> entry : weights.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(flexName) && entry.getValue() != null) {
                return clamp01(entry.getValue());
            }
        }
        return 0.0f;
    }

    private static boolean isBlinkFlexName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        return BLINK_FLEX_NAMES.contains(name.trim().toLowerCase(Locale.ROOT));
    }

    private static float blinkIntervalForCycle(int seed, int cycle) {
        int hash = seed * 0x9E3779B9 ^ (cycle * 0x85EBCA6B);
        hash ^= (hash >>> 13);
        hash *= 0xC2B2AE35;
        hash ^= (hash >>> 16);
        float unit = (hash & 0xFFFF) / 65535.0f;
        return MIN_BLINK_INTERVAL + unit * (MAX_BLINK_INTERVAL - MIN_BLINK_INTERVAL);
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    private static boolean isFacialFlexesEnabled() {
        try {
            return ModClientConfig.enableFacialFlexes.get();
        } catch (IllegalStateException ignored) {
            return true;
        }
    }

    private static boolean isAutoBlinkEnabled() {
        try {
            return ModClientConfig.autoBlinkEnabled.get();
        } catch (IllegalStateException ignored) {
            return true;
        }
    }
}
