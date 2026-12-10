package com.gmodmodels.api;

import java.util.Locale;

/**
 * Parsed Source StudioMDL {@code mstudioevent_t} animation event attached to a sequence.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 *
 * @param frame     Resolved frame index ({@code round(cycle * (numFrames - 1))}).
 * @param cycle     Normalized event trigger position in {@code [0.0, 1.0]}.
 * @param eventId   Numeric Source event ID (e.g. {@code 5004} client sound, {@code 5001}/{@code 6001} muzzleflash).
 * @param type      Event flags bitmask ({@code AE_TYPE_*}).
 * @param options   Fixed 64-byte event options payload (e.g. soundscript name {@code "DH2_Blade.Equip"}).
 * @param eventName Optional string event name ({@code szeventindex}, e.g. {@code "AE_CL_PLAYSOUND"}).
 */
public record SourceSequenceEvent(
        int frame,
        float cycle,
        int eventId,
        int type,
        String options,
        String eventName
) {
    /** Source client sound script playback event ({@code CL_EVENT_SOUND}). */
    public static final int EVENT_CLIENT_SOUND = 5004;
    /** Source muzzleflash events (attachments 0..3 and generic). */
    public static final int EVENT_MUZZLEFLASH0 = 5001;
    public static final int EVENT_MUZZLEFLASH1 = 5011;
    public static final int EVENT_MUZZLEFLASH2 = 5021;
    public static final int EVENT_MUZZLEFLASH3 = 5031;
    public static final int EVENT_MUZZLEFLASH_GENERIC = 6001;
    /** Source shell eject events. */
    public static final int EVENT_EJECT_BRASS = 6002;
    public static final int EVENT_SHELL_EJECT_OLD = 20;

    public SourceSequenceEvent {
        frame = Math.max(0, frame);
        cycle = Float.isFinite(cycle) ? Math.max(0.0f, Math.min(1.0f, cycle)) : 0.0f;
        options = options != null ? options : "";
        eventName = eventName != null ? eventName : "";
    }

    /**
     * Convenience 5-argument constructor defaulting {@code eventName} to empty string.
     */
    public SourceSequenceEvent(int frame, float cycle, int eventId, int type, String options) {
        this(frame, cycle, eventId, type, options, "");
    }

    public boolean isSoundEvent() {
        if (eventId == EVENT_CLIENT_SOUND || eventId == 5014) {
            return true;
        }
        String lower = eventName.toLowerCase(Locale.ROOT);
        return lower.equals("ae_cl_playsound") || lower.equals("ae_sv_playsound");
    }

    public boolean isMuzzleFlashEvent() {
        if (eventId == EVENT_MUZZLEFLASH0
                || eventId == EVENT_MUZZLEFLASH1
                || eventId == EVENT_MUZZLEFLASH2
                || eventId == EVENT_MUZZLEFLASH3
                || eventId == EVENT_MUZZLEFLASH_GENERIC) {
            return true;
        }
        return eventName.toLowerCase(Locale.ROOT).contains("muzzle");
    }

    public boolean isShellEjectEvent() {
        if (eventId == EVENT_EJECT_BRASS || eventId == EVENT_SHELL_EJECT_OLD) {
            return true;
        }
        String lower = eventName.toLowerCase(Locale.ROOT);
        return lower.contains("eject") || lower.contains("brass") || lower.contains("shell");
    }
}
