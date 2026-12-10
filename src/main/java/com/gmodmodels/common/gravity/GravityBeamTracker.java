package com.gmodmodels.common.gravity;

import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared client/server-safe tracker of active Gravity / Physics Gun beams keyed by holder UUID.
 *
 * <p>100% free of client-only or LWJGL imports.
 */
public final class GravityBeamTracker {
    public record BeamState(int targetEntityId, float holdDistance) {
    }

    private static final ConcurrentHashMap<UUID, BeamState> ACTIVE_BEAMS = new ConcurrentHashMap<>();

    private GravityBeamTracker() {
    }

    /**
     * Updates or removes the beam entry for {@code playerId}.
     * Entries with {@code targetEntityId < 0} are removed.
     */
    public static void update(UUID playerId, int targetEntityId, float holdDistance) {
        if (playerId == null) {
            return;
        }
        if (targetEntityId < 0) {
            ACTIVE_BEAMS.remove(playerId);
        } else {
            float clampedDist = Float.isFinite(holdDistance) ? Math.max(0.0f, holdDistance) : 2.0f;
            ACTIVE_BEAMS.put(playerId, new BeamState(targetEntityId, clampedDist));
        }
    }

    /**
     * Returns an immutable point-in-time snapshot of all active beams.
     */
    public static Map<UUID, BeamState> snapshot() {
        return Map.copyOf(ACTIVE_BEAMS);
    }

    /**
     * Returns {@code true} if {@code playerId} currently has an active tracked beam.
     */
    public static boolean isPlayerHolding(UUID playerId) {
        return playerId != null && ACTIVE_BEAMS.containsKey(playerId);
    }

    /**
     * Returns {@code true} if any player currently holds {@code entityId}.
     */
    public static boolean isEntityHeld(int entityId) {
        if (entityId < 0) {
            return false;
        }
        for (BeamState state : ACTIVE_BEAMS.values()) {
            if (state.targetEntityId() == entityId) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the UUID of the player holding {@code entityId}, or {@code null} if not held.
     */
    public static @Nullable UUID getHolderOf(int entityId) {
        if (entityId < 0) {
            return null;
        }
        for (Map.Entry<UUID, BeamState> entry : ACTIVE_BEAMS.entrySet()) {
            if (entry.getValue().targetEntityId() == entityId) {
                return entry.getKey();
            }
        }
        return null;
    }

    /**
     * Clears all tracked beams (e.g. on client disconnect).
     */
    public static void clear() {
        ACTIVE_BEAMS.clear();
    }
}
