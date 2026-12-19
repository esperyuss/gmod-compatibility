package com.gmodmodels.common.nextbot;

import java.util.List;

/**
 * Immutable metadata extracted from a Garry's Mod 2D billboard Nextbot addon
 * (e.g. Sanic-clone {@code base_nextbot} entities with sprite materials and chase music).
 *
 * <p>100% dedicated-server safe (pure Java).
 */
public record NextbotDefinition(
        String id,
        String displayName,
        String materialPath,
        String baseTexturePath,
        String spawnIconPath,
        boolean alphaTest,
        boolean translucent,
        float spriteSizeUnits,
        float defaultSpeedBlocksPerTick,
        float defaultJumpHeightUnits,
        float defaultAttackDistanceUnits,
        String chaseSoundPath,
        String jumpSoundPath,
        String jumpHighSoundPath,
        List<String> tauntSoundPaths,
        float musicCutoffDistanceUnits,
        float musicPanicDistanceUnits,
        String sourceAddonName
) {
    private static final float MIN_SPEED = 0.05f;
    private static final float MAX_SPEED = 1.5f;
    private static final float DEFAULT_SPEED = 0.34f;
    private static final float DEFAULT_SPRITE_UNITS = 128.0f;
    private static final float DEFAULT_HEIGHT_BLOCKS_FOR_128 = 2.2f;
    private static final float MIN_HEIGHT_BLOCKS = 0.8f;
    private static final float MAX_HEIGHT_BLOCKS = 5.0f;

    public NextbotDefinition {
        id = id != null ? id : "";
        displayName = (displayName != null && !displayName.isBlank()) ? displayName : id;
        materialPath = materialPath != null ? materialPath : "";
        baseTexturePath = baseTexturePath != null ? baseTexturePath : "";
        spawnIconPath = spawnIconPath != null ? spawnIconPath : "";
        spriteSizeUnits = (Float.isFinite(spriteSizeUnits) && spriteSizeUnits > 0.0f)
                ? spriteSizeUnits : DEFAULT_SPRITE_UNITS;
        defaultSpeedBlocksPerTick = clampOrDefault(defaultSpeedBlocksPerTick, MIN_SPEED, MAX_SPEED, DEFAULT_SPEED);
        defaultJumpHeightUnits = (Float.isFinite(defaultJumpHeightUnits) && defaultJumpHeightUnits >= 0.0f)
                ? defaultJumpHeightUnits : 300.0f;
        defaultAttackDistanceUnits = (Float.isFinite(defaultAttackDistanceUnits) && defaultAttackDistanceUnits >= 0.0f)
                ? defaultAttackDistanceUnits : 80.0f;
        chaseSoundPath = chaseSoundPath != null ? chaseSoundPath : "";
        jumpSoundPath = jumpSoundPath != null ? jumpSoundPath : "";
        jumpHighSoundPath = jumpHighSoundPath != null ? jumpHighSoundPath : "";
        tauntSoundPaths = tauntSoundPaths != null ? List.copyOf(tauntSoundPaths) : List.of();
        musicCutoffDistanceUnits = (Float.isFinite(musicCutoffDistanceUnits) && musicCutoffDistanceUnits > 0.0f)
                ? musicCutoffDistanceUnits : 1000.0f;
        musicPanicDistanceUnits = (Float.isFinite(musicPanicDistanceUnits) && musicPanicDistanceUnits >= 0.0f)
                ? musicPanicDistanceUnits : 200.0f;
        sourceAddonName = sourceAddonName != null ? sourceAddonName : "";
    }

    public boolean hasChaseSound() {
        return chaseSoundPath != null && !chaseSoundPath.isBlank();
    }

    /**
     * Converts Source {@code SPRITE_SIZE} units to Minecraft billboard height in blocks
     * (128 units maps to ~2.2 blocks, clamped to {@code [0.8, 5.0]}).
     */
    public float defaultHeightBlocks() {
        float raw = spriteSizeUnits * (DEFAULT_HEIGHT_BLOCKS_FOR_128 / DEFAULT_SPRITE_UNITS);
        if (!Float.isFinite(raw)) {
            return DEFAULT_HEIGHT_BLOCKS_FOR_128;
        }
        return Math.max(MIN_HEIGHT_BLOCKS, Math.min(MAX_HEIGHT_BLOCKS, raw));
    }

    private static float clampOrDefault(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }
}
