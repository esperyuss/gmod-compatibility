package com.gmodmodels.source.model;

import java.util.List;

/**
 * Immutable Source Engine animation sequence parsed from MDL {@code mstudioseqdesc_t} / {@code mstudioanimdesc_t}.
 *
 * @param name   Sequence name (e.g. {@code idle_all_01}, {@code walk_all}).
 * @param fps    Playback rate in frames per second.
 * @param flags  Sequence flags bitmask (e.g. looping {@code STUDIO_LOOPING}).
 * @param frames Immutable list of animation keyframes.
 */
public record SourceSequence(
        String name,
        float fps,
        int flags,
        List<SourceBoneKeyframe> frames
) {
    /** Source {@code STUDIO_LOOPING} sequence flag. */
    public static final int STUDIO_LOOPING = 0x0001;

    public SourceSequence {
        name = name != null ? name : "";
        fps = fps > 0.0f && Float.isFinite(fps) ? fps : 30.0f;
        frames = frames != null ? List.copyOf(frames) : List.of();
    }

    public boolean isLooping() {
        return (flags & STUDIO_LOOPING) != 0;
    }

    public float durationSeconds() {
        if (frames.size() <= 1) {
            return 0.0f;
        }
        return (frames.size() - 1) / fps;
    }
}
