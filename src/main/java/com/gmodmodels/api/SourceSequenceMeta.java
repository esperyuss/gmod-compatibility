package com.gmodmodels.api;

import com.gmodmodels.source.model.SourceSequence;

import java.util.List;

/**
 * Companion metadata for a parsed {@link SourceSequence}, preserving {@code SourceSequence}'s frozen
 * 4-argument constructor while exposing activity names, blend times, flags, and MDL animation events.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public record SourceSequenceMeta(
        String name,
        String activityName,
        int activityId,
        int actWeight,
        int flags,
        float fadeInTime,
        float fadeOutTime,
        boolean snap,
        boolean delta,
        List<SourceSequenceEvent> events
) {
    public static final int STUDIO_LOOPING = SourceSequence.STUDIO_LOOPING;
    public static final int STUDIO_SNAP = 0x0002;
    public static final int STUDIO_DELTA = 0x0004;
    public static final int STUDIO_AUTOPLAY = 0x0008;

    public SourceSequenceMeta {
        name = name != null ? name : "";
        activityName = activityName != null ? activityName : "";
        fadeInTime = Float.isFinite(fadeInTime) && fadeInTime >= 0.0f ? fadeInTime : 0.2f;
        fadeOutTime = Float.isFinite(fadeOutTime) && fadeOutTime >= 0.0f ? fadeOutTime : 0.2f;
        events = events != null ? List.copyOf(events) : List.of();
    }

    public boolean isLooping() {
        return (flags & STUDIO_LOOPING) != 0;
    }

    public boolean hasEvents() {
        return !events.isEmpty();
    }
}
