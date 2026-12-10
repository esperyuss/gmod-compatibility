package com.gmodmodels.api;

import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Companion MDL metadata for a {@link com.gmodmodels.source.model.LoadedSourceModel}, preserving
 * the frozen 14-argument {@code LoadedSourceModel} contract while exposing {@code surfaceProp},
 * {@code keyValues}, virtual path, raw Source-space bounds, and per-sequence metadata/events.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public record SourceModelMetadata(
        String surfaceProp,
        String keyValues,
        String mdlVirtualPath,
        Vector3f sourceHullMin,
        Vector3f sourceHullMax,
        List<SourceSequenceMeta> sequences,
        Map<String, SourceSequenceMeta> sequencesByLowerName
) {
    public static final SourceModelMetadata EMPTY = create("", "", "", new Vector3f(), new Vector3f(), List.of());

    public SourceModelMetadata {
        surfaceProp = surfaceProp != null ? surfaceProp : "";
        keyValues = keyValues != null ? keyValues : "";
        mdlVirtualPath = mdlVirtualPath != null ? mdlVirtualPath : "";
        sourceHullMin = sourceHullMin != null ? new Vector3f(sourceHullMin) : new Vector3f();
        sourceHullMax = sourceHullMax != null ? new Vector3f(sourceHullMax) : new Vector3f();
        sequences = sequences != null ? List.copyOf(sequences) : List.of();
        if (sequencesByLowerName == null || sequencesByLowerName.isEmpty()) {
            Map<String, SourceSequenceMeta> indexed = new LinkedHashMap<>(sequences.size());
            for (SourceSequenceMeta meta : sequences) {
                if (meta != null && !meta.name().isBlank()) {
                    indexed.putIfAbsent(meta.name().toLowerCase(Locale.ROOT), meta);
                }
            }
            sequencesByLowerName = Collections.unmodifiableMap(indexed);
        } else {
            sequencesByLowerName = Collections.unmodifiableMap(new LinkedHashMap<>(sequencesByLowerName));
        }
    }

    public static SourceModelMetadata create(
            String surfaceProp,
            String keyValues,
            String mdlVirtualPath,
            @Nullable Vector3f sourceHullMin,
            @Nullable Vector3f sourceHullMax,
            List<SourceSequenceMeta> sequences
    ) {
        return new SourceModelMetadata(
                surfaceProp,
                keyValues,
                mdlVirtualPath,
                sourceHullMin,
                sourceHullMax,
                sequences,
                Map.of()
        );
    }

    public SourceModelMetadata withVirtualPathAndBounds(
            String mdlVirtualPath,
            @Nullable Vector3f sourceHullMin,
            @Nullable Vector3f sourceHullMax,
            List<SourceSequenceMeta> mergedSequences
    ) {
        return create(surfaceProp, keyValues, mdlVirtualPath, sourceHullMin, sourceHullMax, mergedSequences);
    }

    public @Nullable SourceSequenceMeta findSequenceMeta(@Nullable String sequenceName) {
        if (sequenceName == null || sequenceName.isBlank()) {
            return null;
        }
        return sequencesByLowerName.get(sequenceName.toLowerCase(Locale.ROOT));
    }

    public List<SourceSequenceEvent> eventsFor(@Nullable String sequenceName) {
        SourceSequenceMeta meta = findSequenceMeta(sequenceName);
        return meta != null ? meta.events() : List.of();
    }

    public boolean isSnap(@Nullable String sequenceName) {
        SourceSequenceMeta meta = findSequenceMeta(sequenceName);
        return meta != null && meta.snap();
    }

    public float fadeInTime(@Nullable String sequenceName, float fallback) {
        SourceSequenceMeta meta = findSequenceMeta(sequenceName);
        return meta != null ? meta.fadeInTime() : fallback;
    }
}
