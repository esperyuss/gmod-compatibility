package com.gmodmodels.source.model;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Single animation frame storing sparse bone-local translations and orientations keyed by bone index.
 *
 * @param positions Bone index to local translation delta/value.
 * @param rotations Bone index to local orientation quaternion.
 */
public record SourceBoneKeyframe(
        Map<Integer, Vector3f> positions,
        Map<Integer, Quaternionf> rotations
) {
    public SourceBoneKeyframe {
        positions = copyVectorMap(positions);
        rotations = copyQuaternionMap(rotations);
    }

    private static Map<Integer, Vector3f> copyVectorMap(Map<Integer, Vector3f> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<Integer, Vector3f> copy = new HashMap<>(input.size());
        for (Map.Entry<Integer, Vector3f> entry : input.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), new Vector3f(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<Integer, Quaternionf> copyQuaternionMap(Map<Integer, Quaternionf> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<Integer, Quaternionf> copy = new HashMap<>(input.size());
        for (Map.Entry<Integer, Quaternionf> entry : input.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), new Quaternionf(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
