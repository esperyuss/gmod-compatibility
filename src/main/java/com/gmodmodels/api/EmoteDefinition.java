package com.gmodmodels.api;

import java.util.Locale;

/**
 * Immutable, server-safe descriptor for a playable emote (sourced from ActMod v4 Lua/MDL/ANI packs,
 * standalone animation-only ValveBiped packs, or built-in procedural fallback emotes).
 */
public record EmoteDefinition(
        String id,
        String displayName,
        String category,
        String mdlPath,
        String sequenceName,
        boolean looping,
        float introTimeSec,
        float loopResetTimeSec,
        float loopStartCycle,
        boolean traversal,
        float moveSpeed,
        String walkSequenceName,
        String soundStartPath,
        String soundLoopPath,
        String soundStartExtraPath,
        float soundStartExtraDelaySec,
        String iconPath,
        boolean builtinProcedural
) {
    public EmoteDefinition {
        id = id != null ? id.trim().toLowerCase(Locale.ROOT) : "";
        displayName = (displayName != null && !displayName.isBlank()) ? displayName.trim() : id;
        category = (category != null && !category.isBlank()) ? category.trim() : "General";
        mdlPath = mdlPath != null ? mdlPath.trim() : "";
        sequenceName = sequenceName != null ? sequenceName.trim() : "";
        introTimeSec = (Float.isFinite(introTimeSec) && introTimeSec > 0.0f) ? introTimeSec : 0.0f;
        loopResetTimeSec = (Float.isFinite(loopResetTimeSec) && loopResetTimeSec > 0.0f) ? loopResetTimeSec : 0.0f;
        loopStartCycle = Float.isFinite(loopStartCycle)
                ? Math.max(0.0f, Math.min(1.0f, loopStartCycle))
                : 0.0f;
        moveSpeed = (Float.isFinite(moveSpeed) && moveSpeed > 0.0f) ? moveSpeed : 0.0f;
        walkSequenceName = walkSequenceName != null ? walkSequenceName.trim() : "";
        soundStartPath = soundStartPath != null ? soundStartPath.trim() : "";
        soundLoopPath = soundLoopPath != null ? soundLoopPath.trim() : "";
        soundStartExtraPath = soundStartExtraPath != null ? soundStartExtraPath.trim() : "";
        soundStartExtraDelaySec = (Float.isFinite(soundStartExtraDelaySec) && soundStartExtraDelaySec > 0.0f)
                ? soundStartExtraDelaySec
                : 0.0f;
        iconPath = iconPath != null ? iconPath.trim() : "";
    }

    public boolean hasAudio() {
        return !soundStartPath.isEmpty() || !soundLoopPath.isEmpty() || !soundStartExtraPath.isEmpty();
    }

    public boolean hasIcon() {
        return !iconPath.isEmpty();
    }

    public boolean hasWalkVariant() {
        return !walkSequenceName.isEmpty();
    }
}
