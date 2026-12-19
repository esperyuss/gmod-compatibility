package com.gmodmodels.client.nextbot;

import com.gmodmodels.client.render.NextbotBillboardMath;
import com.gmodmodels.client.sound.ClientSourceAudioPlayer;
import com.gmodmodels.common.entity.GModNextbotEntity;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.source.vfs.SourceVfs;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Client-tick-driven 3D spatial audio controller for {@link GModNextbotEntity}.
 *
 * <p>Always ticked from {@code ClientTickEvent.Post} over {@code mc.level.entitiesForRendering()}
 * (never from {@code render()}) so frustum culling never freezes attenuation or leaks OpenAL
 * sources. Multiple Nextbots sharing the exact same chase music track deduplicate to a single
 * negative-key OpenAL source positioned at whichever instance maximizes effective gain
 * ({@code soundVolume * distanceAttenuation}), always downmixed to mono ({@code isLocalPlayer = false}).</p>
 */
public final class ClientNextbotAudioController {
    private static final ClientNextbotAudioController INSTANCE = new ClientNextbotAudioController();

    // Disjoint negative key range from ClientEmoteController (-1000..-100_000_000).
    private static final int FIRST_SOURCE_KEY = -200_000_000;
    private static final int MIN_SOURCE_KEY = -1_000_000_000;
    private static final int MISSING_RETRY_COOLDOWN_TICKS = 20;
    private static final float HIGH_JUMP_POWER_THRESHOLD = 0.8f;

    private static final class GroupAudioEntry {
        final int sourceKey;
        int retryCooldownTicks;

        GroupAudioEntry(int sourceKey) {
            this.sourceKey = sourceKey;
        }
    }

    private static final class EntityEventState {
        boolean initialized;
        int lastJumpNonce;
        int lastTauntNonce;
    }

    private final Map<String, GroupAudioEntry> groupAudioEntries = new HashMap<>();
    private final Map<Integer, EntityEventState> entityEventStates = new HashMap<>();

    private int nextSourceKey = FIRST_SOURCE_KEY;
    private long lastTickedGameTime = Long.MIN_VALUE;

    private ClientNextbotAudioController() {
    }

    public static ClientNextbotAudioController getInstance() {
        return INSTANCE;
    }

    /**
     * Advances Nextbot chase music deduplication, distance attenuation, and optional jump/taunt
     * one-shot sounds. Safe to call every {@code ClientTickEvent.Post}.
     */
    public void tick(@Nullable Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) {
            if (!groupAudioEntries.isEmpty() || !entityEventStates.isEmpty()) {
                clearAll();
            }
            return;
        }
        // Singleplayer pause/resume is handled globally by ClientSourceAudioPlayer.pauseAllEmoteAudio/resumeAllEmoteAudio.
        if (mc.isPaused()) {
            return;
        }

        long gameTime = mc.level.getGameTime();
        if (gameTime == lastTickedGameTime) {
            return;
        }
        lastTickedGameTime = gameTime;

        Vec3 listenerPos = (mc.gameRenderer != null
                && mc.gameRenderer.getMainCamera() != null
                && mc.gameRenderer.getMainCamera().isInitialized())
                ? mc.gameRenderer.getMainCamera().getPosition()
                : mc.player.getEyePosition();

        NextbotCatalog catalog = NextbotCatalog.getInstance();
        ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();

        Map<String, List<NextbotBillboardMath.AudioCandidate>> chaseGroups = new HashMap<>();
        Set<Integer> seenEntityIds = new HashSet<>();

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GModNextbotEntity nextbot) || nextbot.isRemoved()) {
                continue;
            }
            int entityId = nextbot.getId();
            seenEntityIds.add(entityId);

            NextbotDefinition def = catalog.findById(nextbot.getNextbotId());
            Vec3 soundPos = nextbot.position().add(0.0, Math.max(0.5, nextbot.getSpriteHeightBlocks() * 0.5), 0.0);
            double dist = listenerPos.distanceTo(soundPos);
            boolean soundEnabled = nextbot.isSoundEnabled();
            float soundVolume = nextbot.getSoundVolume();
            float soundRange = nextbot.getSoundRange();

            handleOneShotEvents(nextbot, def, soundPos, dist, soundEnabled, soundVolume, soundRange, audio);

            if (!soundEnabled || def == null || !def.hasChaseSound()
                    || soundVolume <= 0.001f || soundRange <= 0.0f) {
                continue;
            }

            String groupKey = normalizeAudioKey(def.chaseSoundPath());
            if (groupKey.isEmpty()) {
                continue;
            }
            chaseGroups.computeIfAbsent(groupKey, k -> new ArrayList<>())
                    .add(new NextbotBillboardMath.AudioCandidate(
                            entityId,
                            soundPos.x,
                            soundPos.y,
                            soundPos.z,
                            soundVolume,
                            soundRange,
                            dist
                    ));
        }

        // Prune event trackers for removed/unloaded Nextbots
        entityEventStates.keySet().retainAll(seenEntityIds);

        Set<String> activeGroupKeys = new HashSet<>();
        for (Map.Entry<String, List<NextbotBillboardMath.AudioCandidate>> mapEntry : chaseGroups.entrySet()) {
            String soundKey = mapEntry.getKey();
            NextbotBillboardMath.AudioCandidate winner =
                    NextbotBillboardMath.selectBestAudioCandidate(mapEntry.getValue());
            if (winner == null) {
                continue;
            }
            activeGroupKeys.add(soundKey);

            GroupAudioEntry groupEntry = groupAudioEntries.computeIfAbsent(soundKey, k -> new GroupAudioEntry(allocateSourceKey()));
            Vec3 winPos = new Vec3(winner.x(), winner.y(), winner.z());

            if (!audio.isEmoteAudioPlaying(groupEntry.sourceKey)) {
                if (groupEntry.retryCooldownTicks > 0) {
                    groupEntry.retryCooldownTicks--;
                    continue;
                }
                // Always pass isLocalPlayer = false so stereo music downmixes to mono for OpenAL 3D panning.
                audio.startEmoteAudio(
                        groupEntry.sourceKey,
                        soundKey,
                        true,
                        0.0f,
                        winPos,
                        false,
                        winner.soundVolume(),
                        1.0f,
                        winner.soundRange()
                );
                if (!audio.isEmoteAudioPlaying(groupEntry.sourceKey)) {
                    groupEntry.retryCooldownTicks = MISSING_RETRY_COOLDOWN_TICKS;
                }
            } else {
                groupEntry.retryCooldownTicks = 0;
                audio.updateEmoteAudio(
                        groupEntry.sourceKey,
                        winPos,
                        false,
                        winner.soundVolume(),
                        1.0f,
                        winner.soundRange()
                );
            }
        }

        Iterator<Map.Entry<String, GroupAudioEntry>> it = groupAudioEntries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, GroupAudioEntry> entry = it.next();
            if (!activeGroupKeys.contains(entry.getKey())) {
                audio.stopEmoteAudio(entry.getValue().sourceKey);
                it.remove();
            }
        }
    }

    /**
     * Immediately stops all active Nextbot chase audio sources and clears tracked entity states.
     */
    public void clearAll() {
        ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
        for (GroupAudioEntry entry : groupAudioEntries.values()) {
            audio.stopEmoteAudio(entry.sourceKey);
        }
        groupAudioEntries.clear();
        entityEventStates.clear();
        nextSourceKey = FIRST_SOURCE_KEY;
        lastTickedGameTime = Long.MIN_VALUE;
    }

    private void handleOneShotEvents(
            GModNextbotEntity nextbot,
            @Nullable NextbotDefinition def,
            Vec3 soundPos,
            double dist,
            boolean soundEnabled,
            float soundVolume,
            float soundRange,
            ClientSourceAudioPlayer audio
    ) {
        int entityId = nextbot.getId();
        EntityEventState state = entityEventStates.computeIfAbsent(entityId, id -> new EntityEventState());
        int jumpNonce = nextbot.getJumpEventNonce();
        int tauntNonce = nextbot.getTauntEventNonce();

        if (!state.initialized) {
            state.initialized = true;
            state.lastJumpNonce = jumpNonce;
            state.lastTauntNonce = tauntNonce;
            return;
        }

        boolean canPlay = soundEnabled && def != null && soundVolume > 0.001f
                && soundRange > 0.0f && dist <= soundRange;

        if (jumpNonce != state.lastJumpNonce) {
            state.lastJumpNonce = jumpNonce;
            if (canPlay) {
                String jumpPath = resolveJumpSoundPath(def, nextbot.getJumpPower());
                if (!jumpPath.isEmpty()) {
                    audio.playNextbotOneShot(jumpPath, soundPos, soundVolume, soundRange, 1.0f);
                }
            }
        }

        if (tauntNonce != state.lastTauntNonce) {
            state.lastTauntNonce = tauntNonce;
            if (canPlay && !def.tauntSoundPaths().isEmpty()) {
                List<String> taunts = def.tauntSoundPaths();
                String chosen = taunts.size() == 1
                        ? taunts.get(0)
                        : taunts.get(ThreadLocalRandom.current().nextInt(taunts.size()));
                if (chosen != null && !chosen.isBlank()) {
                    audio.playNextbotOneShot(chosen, soundPos, soundVolume, soundRange, 1.0f);
                }
            }
        }
    }

    private static String resolveJumpSoundPath(NextbotDefinition def, float jumpPower) {
        if (jumpPower >= HIGH_JUMP_POWER_THRESHOLD
                && def.jumpHighSoundPath() != null && !def.jumpHighSoundPath().isBlank()) {
            return def.jumpHighSoundPath();
        }
        return def.jumpSoundPath() != null ? def.jumpSoundPath() : "";
    }

    private int allocateSourceKey() {
        if (nextSourceKey > FIRST_SOURCE_KEY || nextSourceKey < MIN_SOURCE_KEY) {
            nextSourceKey = FIRST_SOURCE_KEY;
        }
        return nextSourceKey--;
    }

    private static String normalizeAudioKey(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String norm = SourceVfs.normalize(rawPath).toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            return "";
        }
        return norm.startsWith("sound/") ? norm : "sound/" + norm;
    }
}
