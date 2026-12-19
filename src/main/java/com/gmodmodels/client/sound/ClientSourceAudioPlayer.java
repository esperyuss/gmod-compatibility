package com.gmodmodels.client.sound;

import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.weapon.TfaSwepData;
import com.gmodmodels.common.weapon.WeaponClassifier;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.source.vfs.SourceVfs;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALC10;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.libc.LibCStdlib;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Client-side PCM {@code .wav} decoder and safe pooled OpenAL audio player for Source VFS weapon sounds.
 *
 * <p>Reads uncompressed 8-bit/16-bit mono/stereo PCM {@code .wav} assets at any sample rate
 * (including 22050 Hz and 48000 Hz) via {@link ISourceModelManager#readAssetBytes(String, String)},
 * caches OpenAL buffers, and guards every AL call against missing or reloaded audio contexts.
 */
public final class ClientSourceAudioPlayer {
    private static final ClientSourceAudioPlayer INSTANCE = new ClientSourceAudioPlayer();

    private static final int MAX_SOURCES = 16;
    private static final int MAX_CACHED_BUFFERS = 256;
    private static final int MAX_EMOTE_CACHED_BUFFERS = 16;
    private static final int MAX_DECODED_AUDIO_BYTES = 64 * 1024 * 1024;
    private static final int BUFFER_MISSING = -1;
    private static final float DEFAULT_EVENT_VOLUME = 0.85f;
    public static final float SPATIAL_MAX_DISTANCE = 16.0f;
    public static final float SPATIAL_REFERENCE_DISTANCE = 2.0f;
    public static final float SPATIAL_ROLLOFF_FACTOR = 1.0f;
    public static final float EMOTE_SPATIAL_MAX_DISTANCE = 24.0f;
    public static final float EMOTE_SPATIAL_REFERENCE_DISTANCE = 3.0f;

    private record CachedEmoteBuffer(int bufferId, float durationSeconds) {
        static final CachedEmoteBuffer MISSING = new CachedEmoteBuffer(BUFFER_MISSING, 0.0f);
    }

    private record ActiveEmoteAudio(
            int sourceId,
            int bufferId,
            String virtualPath,
            boolean looping,
            boolean spatial,
            float maxDistance,
            boolean useOpenAlRolloff
    ) {
    }

    private final List<Integer> sourcePool = new ArrayList<>(MAX_SOURCES);
    private final Map<String, Integer> bufferCache = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<String, List<String>> actionSoundCache = new LinkedHashMap<>();
    private final Map<String, CachedEmoteBuffer> emoteBufferCache = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<Integer, ActiveEmoteAudio> activeEmoteSources = new HashMap<>();

    private long activeContextHandle = 0L;
    private int roundRobinCursor = 0;
    private boolean emoteAudioPaused;

    private ClientSourceAudioPlayer() {
    }

    public static ClientSourceAudioPlayer getInstance() {
        return INSTANCE;
    }

    /**
     * Decoded PCM payload extracted from a RIFF/WAVE file.
     */
    public record DecodedWav(
            int alFormat,
            int channels,
            int sampleRate,
            int bitsPerSample,
            byte[] sourceBytes,
            int dataOffset,
            int dataLength
    ) {
    }

    /**
     * Plays a {@code .wav} sound located in the Source VFS for {@code modelId} as a crisp
     * local-player (relative stereo) sound.
     *
     * @return {@code true} if playback started on an OpenAL source, {@code false} otherwise.
     */
    public synchronized boolean playVfsSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String soundVfsPath,
            float volume,
            float pitch
    ) {
        return playVfsSound(manager, modelId, soundVfsPath, volume, pitch, null, true);
    }

    /**
     * Plays a {@code .wav} sound located in the Source VFS for {@code modelId}.
     *
     * <p>For the local player (or when {@code worldPos == null}), plays crisp source-relative stereo audio.
     * For remote players with a world position, downmixes stereo PCM to mono (OpenAL ignores 3D spatialization
     * on stereo buffers), applies linear distance attenuation up to {@value #SPATIAL_MAX_DISTANCE} blocks,
     * and configures world-space OpenAL positioning.
     *
     * @return {@code true} if playback started on an OpenAL source, {@code false} otherwise.
     */
    public synchronized boolean playVfsSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String soundVfsPath,
            float volume,
            float pitch,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer
    ) {
        if (manager == null || modelId == null || modelId.isBlank()
                || soundVfsPath == null || soundVfsPath.isBlank()) {
            return false;
        }
        if (!ensureValidOpenAlContext()) {
            return false;
        }

        boolean spatial = !isLocalPlayer && worldPos != null;
        float distanceFactor = 1.0f;
        if (spatial) {
            double dist = computeListenerDistance(worldPos);
            if (!Double.isFinite(dist) || dist > SPATIAL_MAX_DISTANCE) {
                return false;
            }
            distanceFactor = computeDistanceAttenuation(dist, SPATIAL_MAX_DISTANCE);
            if (distanceFactor <= 0.001f) {
                return false;
            }
        }

        float effectiveGain = computeEffectiveGain(volume) * distanceFactor;
        if (effectiveGain <= 0.001f) {
            return false;
        }

        String normalizedPath = normalizeSoundVfsPath(soundVfsPath);
        if (normalizedPath.isEmpty()) {
            return false;
        }

        int bufferId = getOrLoadBuffer(manager, modelId, normalizedPath, spatial);
        if (bufferId <= 0) {
            return false;
        }

        int sourceId = acquireSource();
        if (sourceId <= 0) {
            return false;
        }

        float safePitch = Float.isFinite(pitch) ? Math.max(0.5f, Math.min(2.0f, pitch)) : 1.0f;
        try {
            clearAlErrors();
            AL10.alSourceStop(sourceId);
            AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
            AL10.alSourcei(sourceId, AL10.AL_BUFFER, bufferId);
            if (spatial) {
                AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
                AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) worldPos.x, (float) worldPos.y, (float) worldPos.z);
                AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, SPATIAL_REFERENCE_DISTANCE);
                AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, SPATIAL_MAX_DISTANCE);
                AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, SPATIAL_ROLLOFF_FACTOR);
            } else {
                AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
                AL10.alSource3f(sourceId, AL10.AL_POSITION, 0.0f, 0.0f, 0.0f);
                AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, 1.0f);
                AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, SPATIAL_MAX_DISTANCE);
                AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, 0.0f);
            }
            AL10.alSourcef(sourceId, AL10.AL_GAIN, effectiveGain);
            AL10.alSourcef(sourceId, AL10.AL_PITCH, safePitch);
            AL10.alSourcePlay(sourceId);
            return AL10.alGetError() == AL10.AL_NO_ERROR;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Plays a Source MDL animation sound event (e.g. {@code ev=5004} soundscript or direct WAV),
     * picking randomly among variant WAV files resolved by {@link WeaponClassifier#resolveSoundPaths}.
     */
    public boolean playEventSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable SourceSequenceEvent event
    ) {
        return playEventSound(manager, modelId, event, null, true);
    }

    /**
     * Plays a Source MDL animation sound event with optional 3D world positioning for remote players.
     */
    public boolean playEventSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable SourceSequenceEvent event,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer
    ) {
        return playEventSound(manager, modelId, null, event, worldPos, isLocalPlayer);
    }

    /**
     * Plays a Source MDL or TFA EventTable animation sound event using {@code (modelId, worldModelId)}
     * for soundscript disambiguation and optional 3D world positioning.
     */
    public boolean playEventSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String worldModelId,
            @Nullable SourceSequenceEvent event,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer
    ) {
        if (manager == null || modelId == null || modelId.isBlank()
                || event == null || !event.isSoundEvent() || event.options().isBlank()) {
            return false;
        }
        List<String> resolved = WeaponClassifier.resolveSoundPaths(manager, modelId, worldModelId, event.options());
        if (resolved.isEmpty()) {
            return false;
        }
        String chosen = resolved.size() == 1
                ? resolved.get(0)
                : resolved.get(ThreadLocalRandom.current().nextInt(resolved.size()));
        float pitch = 0.96f + ThreadLocalRandom.current().nextFloat() * 0.08f;
        return playVfsSound(manager, modelId, chosen, DEFAULT_EVENT_VOLUME, pitch, worldPos, isLocalPlayer);
    }

    /**
     * Plays direct Lua/mount action WAV sounds for actions that typically emit sounds from Lua
     * rather than MDL {@code ev=5004} events (such as {@code dh2_swing1..4.wav} on attacks,
     * {@code dh2_lunge1..5.wav} on lunge, and {@code dh2_parry1..2.wav} on block hit).
     */
    public boolean playLuaActionSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable WeaponAnimSlot slot
    ) {
        return playLuaActionSound(manager, modelId, null, slot, null, true);
    }

    /**
     * Plays direct Lua/mount action sounds with optional 3D world positioning for remote players.
     */
    public boolean playLuaActionSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable WeaponAnimSlot slot,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer
    ) {
        return playLuaActionSound(manager, modelId, null, slot, worldPos, isLocalPlayer);
    }

    /**
     * Plays direct Lua/TFA/mount action sounds with {@code (modelId, worldModelId)} variant
     * disambiguation and optional 3D world positioning.
     */
    public boolean playLuaActionSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String worldModelId,
            @Nullable WeaponAnimSlot slot,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer
    ) {
        if (manager == null || modelId == null || modelId.isBlank() || slot == null) {
            return false;
        }
        if (!isLuaActionSoundSlot(slot)) {
            return false;
        }
        List<String> candidates = resolveActionSounds(manager, modelId, worldModelId, slot);
        if (candidates.isEmpty()) {
            return false;
        }
        String chosen = candidates.size() == 1
                ? candidates.get(0)
                : candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        float pitch = 0.95f + ThreadLocalRandom.current().nextFloat() * 0.10f;
        float volume = (slot == WeaponAnimSlot.LUNGE || slot == WeaponAnimSlot.BLOCK_HIT) ? 0.95f : 0.85f;
        return playVfsSound(manager, modelId, chosen, volume, pitch, worldPos, isLocalPlayer);
    }

    /**
     * Clamps an emote playback speed into a safe OpenAL pitch multiplier in {@code [0.5, 2.0]}.
     */
    public static float sanitizeEmotePitch(float pitch) {
        if (!Float.isFinite(pitch)) {
            return 1.0f;
        }
        return Math.max(0.5f, Math.min(2.0f, pitch));
    }

    /**
     * Sanitizes a spatial audio max-distance range in blocks, falling back to
     * {@value #EMOTE_SPATIAL_MAX_DISTANCE} for invalid or non-finite inputs.
     */
    public static float sanitizeMaxDistance(float maxDistance) {
        if (!Float.isFinite(maxDistance) || maxDistance <= 0.0f) {
            return EMOTE_SPATIAL_MAX_DISTANCE;
        }
        return Math.max(1.0f, Math.min(256.0f, maxDistance));
    }

    /**
     * Computes a clamped linear distance attenuation factor in {@code [0, 1]}:
     * {@code 1.0} at {@code distance <= 0}, {@code 0.5} at {@code maxDistance / 2}, and {@code 0.0}
     * at {@code distance >= maxDistance} or for non-finite / invalid inputs.
     */
    public static float computeDistanceAttenuation(double distance, float maxDistance) {
        if (!Double.isFinite(distance) || !Float.isFinite(maxDistance) || maxDistance <= 0.0f) {
            return 0.0f;
        }
        if (distance <= 0.0) {
            return 1.0f;
        }
        if (distance >= maxDistance) {
            return 0.0f;
        }
        float factor = (float) (1.0 - (distance / maxDistance));
        return Math.max(0.0f, Math.min(1.0f, factor));
    }

    /**
     * Downmixes an 8-bit or 16-bit stereo PCM {@link DecodedWav} to mono by exact channel averaging
     * so OpenAL 3D spatial positioning and rolloff take effect. Mono inputs pass through unchanged.
     */
    public static @Nullable DecodedWav downmixPcmToMono(@Nullable DecodedWav wav) {
        if (wav == null) {
            return null;
        }
        if (wav.channels() == 1) {
            return wav;
        }
        if (wav.channels() != 2 || wav.sourceBytes() == null
                || wav.dataOffset() < 0 || wav.dataLength() <= 0
                || wav.dataOffset() + wav.dataLength() > wav.sourceBytes().length) {
            return null;
        }

        byte[] src = wav.sourceBytes();
        int offset = wav.dataOffset();
        int length = wav.dataLength();

        if (wav.bitsPerSample() == 16) {
            int frameCount = length / 4;
            if (frameCount <= 0) {
                return null;
            }
            byte[] mono = new byte[frameCount * 2];
            for (int i = 0; i < frameCount; i++) {
                int srcIdx = offset + i * 4;
                int left = (short) ((src[srcIdx] & 0xFF) | ((src[srcIdx + 1] & 0xFF) << 8));
                int right = (short) ((src[srcIdx + 2] & 0xFF) | ((src[srcIdx + 3] & 0xFF) << 8));
                int avg = (left + right) / 2;
                int dstIdx = i * 2;
                mono[dstIdx] = (byte) (avg & 0xFF);
                mono[dstIdx + 1] = (byte) ((avg >> 8) & 0xFF);
            }
            return new DecodedWav(AL10.AL_FORMAT_MONO16, 1, wav.sampleRate(), 16, mono, 0, mono.length);
        }

        if (wav.bitsPerSample() == 8) {
            int frameCount = length / 2;
            if (frameCount <= 0) {
                return null;
            }
            byte[] mono = new byte[frameCount];
            for (int i = 0; i < frameCount; i++) {
                int srcIdx = offset + i * 2;
                int left = src[srcIdx] & 0xFF;
                int right = src[srcIdx + 1] & 0xFF;
                int avg = (left + right) / 2;
                mono[i] = (byte) (avg & 0xFF);
            }
            return new DecodedWav(AL10.AL_FORMAT_MONO8, 1, wav.sampleRate(), 8, mono, 0, mono.length);
        }

        return null;
    }

    /**
     * Starts (or replaces) dedicated emote audio playback for {@code entityId}.
     *
     * <p>Uses a separate OpenAL source per emoting player and a bounded {@value #MAX_EMOTE_CACHED_BUFFERS}-entry
     * LRU buffer cache so large MP3/OGG dance tracks never contend with the 16-source weapon SFX pool
     * and never leak native audio memory.
     */
    public synchronized void startEmoteAudio(
            int entityId,
            @Nullable String virtualPath,
            boolean loop,
            float seekSeconds,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier
    ) {
        startEmoteAudio(entityId, virtualPath, loop, seekSeconds, worldPos, isLocalPlayer, volumeMultiplier, 1.0f);
    }

    /**
     * Starts an emote audio track ({@code .wav}, {@code .ogg}, or {@code .mp3}) on a dedicated OpenAL source,
     * with custom pitch multiplier, seeking to {@code seekSeconds} and configuring 3D spatialization for
     * remote entities.
     */
    public synchronized void startEmoteAudio(
            int entityId,
            @Nullable String virtualPath,
            boolean loop,
            float seekSeconds,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier,
            float pitch
    ) {
        startEmoteAudioInternal(
                entityId,
                virtualPath,
                loop,
                seekSeconds,
                worldPos,
                isLocalPlayer,
                volumeMultiplier,
                pitch,
                EMOTE_SPATIAL_MAX_DISTANCE,
                true
        );
    }

    /**
     * Starts a looping or one-shot audio track ({@code .wav}, {@code .ogg}, or {@code .mp3}) on a
     * dedicated OpenAL source with a custom linear spatial attenuation {@code maxDistance}.
     * Uses {@code AL_ROLLOFF_FACTOR = 0} with manual linear gain attenuation so 3D directional
     * panning remains intact without double-attenuating long-range tracks (e.g. Nextbot chase audio).
     */
    public synchronized void startEmoteAudio(
            int entityId,
            @Nullable String virtualPath,
            boolean loop,
            float seekSeconds,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier,
            float pitch,
            float maxDistance
    ) {
        startEmoteAudioInternal(
                entityId,
                virtualPath,
                loop,
                seekSeconds,
                worldPos,
                isLocalPlayer,
                volumeMultiplier,
                pitch,
                maxDistance,
                false
        );
    }

    private void startEmoteAudioInternal(
            int entityId,
            @Nullable String virtualPath,
            boolean loop,
            float seekSeconds,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier,
            float pitch,
            float maxDistance,
            boolean useOpenAlRolloff
    ) {
        stopEmoteAudio(entityId);
        if (virtualPath == null || virtualPath.isBlank()) {
            return;
        }
        if (!ensureValidOpenAlContext()) {
            return;
        }

        String normalizedPath = normalizeSoundVfsPath(virtualPath);
        if (normalizedPath.isEmpty()) {
            return;
        }

        boolean spatial = !isLocalPlayer && worldPos != null;
        CachedEmoteBuffer cached = getOrLoadEmoteBuffer(normalizedPath, spatial);
        if (cached == null || cached.bufferId() <= 0) {
            return;
        }

        float effectiveMaxDistance = sanitizeMaxDistance(maxDistance);
        float effectiveSeek = 0.0f;
        if (Float.isFinite(seekSeconds) && seekSeconds > 0.05f) {
            float dur = cached.durationSeconds();
            if (dur > 0.05f) {
                if (loop) {
                    effectiveSeek = seekSeconds % dur;
                    if (effectiveSeek < 0.0f) {
                        effectiveSeek += dur;
                    }
                } else {
                    if (seekSeconds >= dur - 0.05f) {
                        // One-shot sound already elapsed for late joiner
                        return;
                    }
                    effectiveSeek = seekSeconds;
                }
            } else {
                effectiveSeek = seekSeconds;
            }
        }

        float distanceFactor = 1.0f;
        if (spatial) {
            double dist = computeListenerDistance(worldPos);
            distanceFactor = computeDistanceAttenuation(dist, effectiveMaxDistance);
        }
        float effectiveGain = computeEmoteEffectiveGain(volumeMultiplier) * distanceFactor;

        int sourceId = 0;
        try {
            clearAlErrors();
            sourceId = AL10.alGenSources();
            if (sourceId <= 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                return;
            }
            AL10.alSourcei(sourceId, AL10.AL_BUFFER, cached.bufferId());
            AL10.alSourcei(sourceId, AL10.AL_LOOPING, loop ? AL10.AL_TRUE : AL10.AL_FALSE);
            if (spatial) {
                AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
                AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) worldPos.x, (float) worldPos.y, (float) worldPos.z);
                AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, EMOTE_SPATIAL_REFERENCE_DISTANCE);
                AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, effectiveMaxDistance);
                AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, useOpenAlRolloff ? SPATIAL_ROLLOFF_FACTOR : 0.0f);
            } else {
                AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
                AL10.alSource3f(sourceId, AL10.AL_POSITION, 0.0f, 0.0f, 0.0f);
                AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, 1.0f);
                AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, effectiveMaxDistance);
                AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, 0.0f);
            }
            AL10.alSourcef(sourceId, AL10.AL_PITCH, sanitizeEmotePitch(pitch));
            AL10.alSourcef(sourceId, AL10.AL_GAIN, effectiveGain);
            if (effectiveSeek > 0.05f) {
                AL10.alSourcef(sourceId, AL11.AL_SEC_OFFSET, effectiveSeek);
                clearAlErrors();
            }
            AL10.alSourcePlay(sourceId);
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                deleteSourceSafe(sourceId);
                return;
            }
            if (emoteAudioPaused) {
                AL10.alSourcePause(sourceId);
            }
            activeEmoteSources.put(
                    entityId,
                    new ActiveEmoteAudio(sourceId, cached.bufferId(), normalizedPath, loop, spatial, effectiveMaxDistance, useOpenAlRolloff)
            );
        } catch (Throwable ignored) {
            if (sourceId > 0) {
                deleteSourceSafe(sourceId);
            }
        }
    }

    /**
     * Plays a one-shot 3D spatialized Nextbot sound (jump/taunt) on the bounded pooled OpenAL
     * source pool, downmixing stereo buffers to mono and attenuating linearly over {@code maxDistance}.
     * Silently returns {@code false} if paused, muted, out of range, or the asset is missing.
     */
    public synchronized boolean playNextbotOneShot(
            @Nullable String virtualPath,
            @Nullable Vec3 worldPos,
            float volumeMultiplier,
            float maxDistance,
            float pitch
    ) {
        if (emoteAudioPaused || virtualPath == null || virtualPath.isBlank() || worldPos == null) {
            return false;
        }
        if (!ensureValidOpenAlContext()) {
            return false;
        }
        String normalizedPath = normalizeSoundVfsPath(virtualPath);
        if (normalizedPath.isEmpty()) {
            return false;
        }
        float effectiveMaxDistance = sanitizeMaxDistance(maxDistance);
        double dist = computeListenerDistance(worldPos);
        if (!Double.isFinite(dist) || dist > effectiveMaxDistance) {
            return false;
        }
        float distanceFactor = computeDistanceAttenuation(dist, effectiveMaxDistance);
        float effectiveGain = computeEmoteEffectiveGain(volumeMultiplier) * distanceFactor;
        if (effectiveGain <= 0.001f) {
            return false;
        }
        CachedEmoteBuffer cached = getOrLoadEmoteBuffer(normalizedPath, true);
        if (cached == null || cached.bufferId() <= 0) {
            return false;
        }
        int sourceId = acquireSource();
        if (sourceId <= 0) {
            return false;
        }
        try {
            clearAlErrors();
            AL10.alSourceStop(sourceId);
            AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
            AL10.alSourcei(sourceId, AL10.AL_BUFFER, cached.bufferId());
            AL10.alSourcei(sourceId, AL10.AL_LOOPING, AL10.AL_FALSE);
            AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
            AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) worldPos.x, (float) worldPos.y, (float) worldPos.z);
            AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, EMOTE_SPATIAL_REFERENCE_DISTANCE);
            AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, effectiveMaxDistance);
            AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, 0.0f);
            AL10.alSourcef(sourceId, AL10.AL_GAIN, effectiveGain);
            AL10.alSourcef(sourceId, AL10.AL_PITCH, sanitizeEmotePitch(pitch));
            AL10.alSourcePlay(sourceId);
            return AL10.alGetError() == AL10.AL_NO_ERROR;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Updates 3D position, 24-block distance attenuation, and live Minecraft/preferences volume
     * for an active emote audio source.
     */
    public synchronized void updateEmoteAudio(
            int entityId,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier
    ) {
        updateEmoteAudio(entityId, worldPos, isLocalPlayer, volumeMultiplier, 1.0f);
    }

    /**
     * Updates 3D position, 24-block distance attenuation, pitch multiplier, and live Minecraft/preferences
     * volume for an active emote audio source.
     */
    public synchronized void updateEmoteAudio(
            int entityId,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier,
            float pitch
    ) {
        updateEmoteAudioInternal(entityId, worldPos, isLocalPlayer, volumeMultiplier, pitch, null);
    }

    /**
     * Updates 3D position, custom linear attenuation {@code maxDistance}, pitch multiplier, and live
     * Minecraft/preferences volume for an active emote or Nextbot audio source.
     */
    public synchronized void updateEmoteAudio(
            int entityId,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier,
            float pitch,
            float maxDistance
    ) {
        updateEmoteAudioInternal(entityId, worldPos, isLocalPlayer, volumeMultiplier, pitch, maxDistance);
    }

    private void updateEmoteAudioInternal(
            int entityId,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float volumeMultiplier,
            float pitch,
            @Nullable Float maxDistanceOverride
    ) {
        ActiveEmoteAudio active = activeEmoteSources.get(entityId);
        if (active == null) {
            return;
        }
        if (!ensureValidOpenAlContext()) {
            return;
        }
        try {
            int state = AL10.alGetSourcei(active.sourceId(), AL10.AL_SOURCE_STATE);
            if (!active.looping() && state == AL10.AL_STOPPED) {
                activeEmoteSources.remove(entityId);
                deleteSourceSafe(active.sourceId());
                return;
            }
            float effectiveMaxDistance = maxDistanceOverride != null
                    ? sanitizeMaxDistance(maxDistanceOverride)
                    : active.maxDistance();
            if (maxDistanceOverride != null && Float.compare(effectiveMaxDistance, active.maxDistance()) != 0) {
                AL10.alSourcef(active.sourceId(), AL10.AL_MAX_DISTANCE, effectiveMaxDistance);
                AL10.alSourcef(active.sourceId(), AL10.AL_ROLLOFF_FACTOR, 0.0f);
                active = new ActiveEmoteAudio(
                        active.sourceId(),
                        active.bufferId(),
                        active.virtualPath(),
                        active.looping(),
                        active.spatial(),
                        effectiveMaxDistance,
                        false
                );
                activeEmoteSources.put(entityId, active);
            }
            boolean spatial = active.spatial() && !isLocalPlayer && worldPos != null;
            float distanceFactor = 1.0f;
            if (spatial) {
                AL10.alSource3f(active.sourceId(), AL10.AL_POSITION, (float) worldPos.x, (float) worldPos.y, (float) worldPos.z);
                double dist = computeListenerDistance(worldPos);
                distanceFactor = computeDistanceAttenuation(dist, effectiveMaxDistance);
            }
            float effectiveGain = computeEmoteEffectiveGain(volumeMultiplier) * distanceFactor;
            AL10.alSourcef(active.sourceId(), AL10.AL_GAIN, effectiveGain);
            AL10.alSourcef(active.sourceId(), AL10.AL_PITCH, sanitizeEmotePitch(pitch));
        } catch (Throwable ignored) {
            // Best-effort live update
        }
    }

    /**
     * Returns {@code true} if {@code entityId} currently has an actively playing emote OpenAL source.
     */
    public synchronized boolean isEmoteAudioPlaying(int entityId) {
        ActiveEmoteAudio active = activeEmoteSources.get(entityId);
        if (active == null) {
            return false;
        }
        long currentContext = getCurrentOpenAlContextSafe();
        if (currentContext == 0L || currentContext != activeContextHandle) {
            return false;
        }
        try {
            int state = AL10.alGetSourcei(active.sourceId(), AL10.AL_SOURCE_STATE);
            return state == AL10.AL_PLAYING || state == AL10.AL_PAUSED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns whether the custom emote audio subsystem is currently paused because the singleplayer
     * game is paused.
     */
    public synchronized boolean isEmoteAudioPaused() {
        return emoteAudioPaused;
    }

    /**
     * Pauses all currently active emote audio sources and remembers the paused state so newly
     * started emote sources also begin paused. Mirrors Minecraft's own sound pausing in singleplayer.
     */
    public synchronized void pauseAllEmoteAudio() {
        emoteAudioPaused = true;
        long currentContext = getCurrentOpenAlContextSafe();
        if (currentContext == 0L || currentContext != activeContextHandle) {
            return;
        }
        for (ActiveEmoteAudio active : activeEmoteSources.values()) {
            if (active == null || active.sourceId() <= 0) {
                continue;
            }
            try {
                if (AL10.alGetSourcei(active.sourceId(), AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING) {
                    AL10.alSourcePause(active.sourceId());
                }
            } catch (Throwable ignored) {
                // Best-effort pause
            }
        }
    }

    /**
     * Resumes emote audio sources previously paused by {@link #pauseAllEmoteAudio()}.
     */
    public synchronized void resumeAllEmoteAudio() {
        if (!emoteAudioPaused) {
            return;
        }
        emoteAudioPaused = false;
        long currentContext = getCurrentOpenAlContextSafe();
        if (currentContext == 0L || currentContext != activeContextHandle) {
            return;
        }
        for (ActiveEmoteAudio active : activeEmoteSources.values()) {
            if (active == null || active.sourceId() <= 0) {
                continue;
            }
            try {
                if (AL10.alGetSourcei(active.sourceId(), AL10.AL_SOURCE_STATE) == AL10.AL_PAUSED) {
                    AL10.alSourcePlay(active.sourceId());
                }
            } catch (Throwable ignored) {
                // Best-effort resume
            }
        }
    }

    /**
     * Immediately stops and releases the emote OpenAL source for {@code entityId}.
     */
    public synchronized void stopEmoteAudio(int entityId) {
        ActiveEmoteAudio removed = activeEmoteSources.remove(entityId);
        if (removed == null) {
            return;
        }
        long currentContext = getCurrentOpenAlContextSafe();
        if (currentContext != 0L && currentContext == activeContextHandle) {
            deleteSourceSafe(removed.sourceId());
        }
    }

    /**
     * Immediately stops all active emote audio sources and frees all cached emote PCM OpenAL buffers.
     */
    public synchronized void stopAllEmoteAudio() {
        long currentContext = getCurrentOpenAlContextSafe();
        boolean validContext = (currentContext != 0L && currentContext == activeContextHandle);
        if (validContext) {
            for (ActiveEmoteAudio active : activeEmoteSources.values()) {
                if (active != null && active.sourceId() > 0) {
                    deleteSourceSafe(active.sourceId());
                }
            }
            for (CachedEmoteBuffer cached : emoteBufferCache.values()) {
                if (cached != null && cached.bufferId() > 0) {
                    try {
                        for (int sourceId : sourcePool) {
                            if (sourceId > 0 && AL10.alGetSourcei(sourceId, AL10.AL_BUFFER) == cached.bufferId()) {
                                AL10.alSourceStop(sourceId);
                                AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
                            }
                        }
                        AL10.alDeleteBuffers(cached.bufferId());
                    } catch (Throwable ignored) {
                        // Best-effort cleanup
                    }
                }
            }
        }
        activeEmoteSources.clear();
        emoteBufferCache.clear();
        emoteAudioPaused = false;
    }

    /**
     * Releases all cached OpenAL buffers, sources, and resolved sound lists.
     * Safe to invoke even when no OpenAL context is active.
     */
    public synchronized void dispose() {
        stopAllEmoteAudio();
        long currentContext = getCurrentOpenAlContextSafe();
        if (currentContext != 0L && currentContext == activeContextHandle) {
            for (int sourceId : sourcePool) {
                if (sourceId > 0) {
                    try {
                        AL10.alSourceStop(sourceId);
                        AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
                        AL10.alDeleteSources(sourceId);
                    } catch (Throwable ignored) {
                        // Best-effort cleanup
                    }
                }
            }
            for (Integer bufferId : bufferCache.values()) {
                if (bufferId != null && bufferId > 0) {
                    try {
                        AL10.alDeleteBuffers(bufferId);
                    } catch (Throwable ignored) {
                        // Best-effort cleanup
                    }
                }
            }
        }
        sourcePool.clear();
        bufferCache.clear();
        actionSoundCache.clear();
        activeContextHandle = 0L;
        roundRobinCursor = 0;
    }

    /**
     * Decodes an audio file byte array into 8-bit/16-bit PCM based on file extension
     * ({@code .wav}, {@code .ogg}, {@code .mp3}), with magic-header sniffing fallback.
     * Pure JVM / LWJGL STB decoder — safe to invoke without an OpenAL context.
     */
    public static @Nullable DecodedWav decodeAudioBytes(@Nullable String virtualPath, byte @Nullable [] bytes) {
        if (bytes == null || bytes.length < 4) {
            return null;
        }
        String lower = virtualPath != null ? virtualPath.trim().toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".wav")) {
            return parseWavPcm(bytes);
        }
        if (lower.endsWith(".ogg")) {
            return decodeOggVorbis(bytes);
        }
        if (lower.endsWith(".mp3")) {
            return decodeMp3(bytes);
        }
        // Magic-byte fallback
        if (bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'A' && bytes[10] == 'V' && bytes[11] == 'E') {
            return parseWavPcm(bytes);
        }
        if (bytes[0] == 'O' && bytes[1] == 'g' && bytes[2] == 'g' && bytes[3] == 'S') {
            return decodeOggVorbis(bytes);
        }
        if ((bytes[0] == 'I' && bytes[1] == 'D' && bytes[2] == '3')
                || (bytes[0] == (byte) 0xFF && (bytes[1] & 0xE0) == 0xE0)) {
            return decodeMp3(bytes);
        }
        return null;
    }

    /**
     * Decodes an Ogg Vorbis stream into little-endian 16-bit PCM using LWJGL {@link STBVorbis}.
     * Pure decoder (no OpenAL context required); caps output at {@value #MAX_DECODED_AUDIO_BYTES} bytes
     * and always frees native buffers cleanly.
     */
    public static @Nullable DecodedWav decodeOggVorbis(byte @Nullable [] oggBytes) {
        if (oggBytes == null || oggBytes.length < 4) {
            return null;
        }
        ByteBuffer nativeOgg = null;
        ShortBuffer pcm = null;
        try {
            nativeOgg = MemoryUtil.memAlloc(oggBytes.length);
            nativeOgg.put(oggBytes).flip();

            int channels;
            int sampleRate;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer channelsBuf = stack.mallocInt(1);
                IntBuffer sampleRateBuf = stack.mallocInt(1);
                pcm = STBVorbis.stb_vorbis_decode_memory(nativeOgg, channelsBuf, sampleRateBuf);
                if (pcm == null) {
                    return null;
                }
                channels = channelsBuf.get(0);
                sampleRate = sampleRateBuf.get(0);
            }

            if (sampleRate <= 0 || channels <= 0) {
                return null;
            }

            int totalShorts = pcm.remaining();
            int srcFrames = totalShorts / channels;
            if (srcFrames <= 0) {
                return null;
            }

            int outChannels = (channels == 1) ? 1 : 2;
            int maxOutFrames = MAX_DECODED_AUDIO_BYTES / (outChannels * 2);
            int frames = Math.min(srcFrames, maxOutFrames);
            if (frames <= 0) {
                return null;
            }

            byte[] pcmBytes = new byte[frames * outChannels * 2];
            int dst = 0;
            if (channels == 1 || channels == 2) {
                int shortCount = frames * channels;
                for (int i = 0; i < shortCount; i++) {
                    short s = pcm.get(i);
                    pcmBytes[dst++] = (byte) (s & 0xFF);
                    pcmBytes[dst++] = (byte) ((s >> 8) & 0xFF);
                }
            } else {
                // Multi-channel fallback: take front left/right channels cleanly
                for (int f = 0; f < frames; f++) {
                    int base = f * channels;
                    short left = pcm.get(base);
                    short right = pcm.get(base + 1);
                    pcmBytes[dst++] = (byte) (left & 0xFF);
                    pcmBytes[dst++] = (byte) ((left >> 8) & 0xFF);
                    pcmBytes[dst++] = (byte) (right & 0xFF);
                    pcmBytes[dst++] = (byte) ((right >> 8) & 0xFF);
                }
            }

            int alFormat = (outChannels == 1) ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
            return new DecodedWav(alFormat, outChannels, sampleRate, 16, pcmBytes, 0, pcmBytes.length);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (pcm != null) {
                LibCStdlib.free(pcm);
            }
            if (nativeOgg != null) {
                MemoryUtil.memFree(nativeOgg);
            }
        }
    }

    /**
     * Decodes an MPEG Audio Layer III ({@code .mp3}) stream into little-endian 16-bit PCM using JLayer.
     * Pure JVM decoder (no OpenAL context required); caps output at {@value #MAX_DECODED_AUDIO_BYTES} bytes
     * so corrupted or oversized streams never OOM.
     */
    public static @Nullable DecodedWav decodeMp3(byte @Nullable [] mp3Bytes) {
        if (mp3Bytes == null || mp3Bytes.length < 4) {
            return null;
        }
        Bitstream bitstream = null;
        try {
            bitstream = new Bitstream(new ByteArrayInputStream(mp3Bytes));
            Decoder decoder = new Decoder();
            int initialCap = Math.min(Math.max(mp3Bytes.length * 6, 32768), 2 * 1024 * 1024);
            ByteArrayOutputStream out = new ByteArrayOutputStream(initialCap);
            byte[] chunkBuf = new byte[8192];

            int sampleRate = 0;
            int channels = 0;

            while (out.size() < MAX_DECODED_AUDIO_BYTES) {
                Header frameHeader;
                try {
                    frameHeader = bitstream.readFrame();
                } catch (Throwable ignored) {
                    break;
                }
                if (frameHeader == null) {
                    break;
                }
                try {
                    SampleBuffer sampleBuffer = (SampleBuffer) decoder.decodeFrame(frameHeader, bitstream);
                    if (sampleBuffer == null) {
                        continue;
                    }
                    int frameRate = sampleBuffer.getSampleFrequency();
                    int frameChannels = sampleBuffer.getChannelCount();
                    int len = sampleBuffer.getBufferLength();
                    short[] samples = sampleBuffer.getBuffer();
                    if (samples == null || len <= 0 || frameRate <= 0 || (frameChannels != 1 && frameChannels != 2)) {
                        continue;
                    }
                    if (sampleRate == 0) {
                        sampleRate = frameRate;
                        channels = frameChannels;
                    }

                    int safeLen = Math.min(len, samples.length);
                    int remainingBytes = MAX_DECODED_AUDIO_BYTES - out.size();
                    if (remainingBytes < channels * 2) {
                        break;
                    }

                    if (frameChannels == channels) {
                        int maxShorts = remainingBytes / 2;
                        int shortsToWrite = (Math.min(safeLen, maxShorts) / channels) * channels;
                        if (shortsToWrite <= 0) {
                            break;
                        }
                        int byteCount = shortsToWrite * 2;
                        if (chunkBuf.length < byteCount) {
                            chunkBuf = new byte[byteCount];
                        }
                        for (int i = 0; i < shortsToWrite; i++) {
                            short s = samples[i];
                            chunkBuf[i * 2] = (byte) (s & 0xFF);
                            chunkBuf[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                        }
                        out.write(chunkBuf, 0, byteCount);
                    } else if (frameChannels == 1 && channels == 2) {
                        int framesToWrite = Math.min(safeLen, remainingBytes / 4);
                        if (framesToWrite <= 0) {
                            break;
                        }
                        int byteCount = framesToWrite * 4;
                        if (chunkBuf.length < byteCount) {
                            chunkBuf = new byte[byteCount];
                        }
                        for (int i = 0; i < framesToWrite; i++) {
                            short s = samples[i];
                            byte lo = (byte) (s & 0xFF);
                            byte hi = (byte) ((s >> 8) & 0xFF);
                            int dst = i * 4;
                            chunkBuf[dst] = lo;
                            chunkBuf[dst + 1] = hi;
                            chunkBuf[dst + 2] = lo;
                            chunkBuf[dst + 3] = hi;
                        }
                        out.write(chunkBuf, 0, byteCount);
                    } else if (frameChannels == 2 && channels == 1) {
                        int framesToWrite = Math.min(safeLen / 2, remainingBytes / 2);
                        if (framesToWrite <= 0) {
                            break;
                        }
                        int byteCount = framesToWrite * 2;
                        if (chunkBuf.length < byteCount) {
                            chunkBuf = new byte[byteCount];
                        }
                        for (int i = 0; i < framesToWrite; i++) {
                            int avg = ((int) samples[i * 2] + (int) samples[i * 2 + 1]) / 2;
                            chunkBuf[i * 2] = (byte) (avg & 0xFF);
                            chunkBuf[i * 2 + 1] = (byte) ((avg >> 8) & 0xFF);
                        }
                        out.write(chunkBuf, 0, byteCount);
                    }
                } catch (Throwable ignored) {
                    // Skip malformed frame without discarding already-decoded audio
                } finally {
                    try {
                        bitstream.closeFrame();
                    } catch (Throwable ignored) {
                        // Ignore closeFrame error
                    }
                }
            }

            if (sampleRate <= 0 || (channels != 1 && channels != 2) || out.size() <= 0) {
                return null;
            }
            byte[] pcmBytes = out.toByteArray();
            int frameBytes = channels * 2;
            int alignedLength = (pcmBytes.length / frameBytes) * frameBytes;
            if (alignedLength <= 0) {
                return null;
            }
            int alFormat = (channels == 1) ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
            return new DecodedWav(alFormat, channels, sampleRate, 16, pcmBytes, 0, alignedLength);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (bitstream != null) {
                try {
                    bitstream.close();
                } catch (Throwable ignored) {
                    // Best-effort close
                }
            }
        }
    }

    /**
     * Parses a standard RIFF/WAVE PCM byte array, skipping non-essential chunks
     * ({@code LIST}, {@code fact}, {@code cue}, {@code JUNK}, etc.) to extract {@code fmt } and {@code data}.
     * Supports 8-bit and 16-bit PCM, mono and stereo, at any positive sample rate.
     */
    public static @Nullable DecodedWav parseWavPcm(byte @Nullable [] raw) {
        if (raw == null || raw.length < 44) {
            return null;
        }
        if (raw[0] != 'R' || raw[1] != 'I' || raw[2] != 'F' || raw[3] != 'F'
                || raw[8] != 'W' || raw[9] != 'A' || raw[10] != 'V' || raw[11] != 'E') {
            return null;
        }

        boolean foundFmt = false;
        boolean foundData = false;
        int channels = 0;
        int sampleRate = 0;
        int bitsPerSample = 0;
        int dataOffset = 0;
        int dataLength = 0;

        int offset = 12;
        while (offset + 8 <= raw.length) {
            String chunkId = new String(raw, offset, 4, StandardCharsets.ISO_8859_1);
            long chunkSizeUnsigned = Integer.toUnsignedLong(readInt32LE(raw, offset + 4));
            int chunkDataStart = offset + 8;
            long rawEnd = chunkDataStart + chunkSizeUnsigned;
            int chunkDataEnd = (rawEnd > raw.length || rawEnd < chunkDataStart)
                    ? raw.length
                    : (int) rawEnd;
            int available = Math.max(0, chunkDataEnd - chunkDataStart);

            if ("fmt ".equals(chunkId) && available >= 16) {
                int audioFormat = readUInt16LE(raw, chunkDataStart);
                boolean isPcm = (audioFormat == 1);
                if (!isPcm && audioFormat == 0xFFFE && available >= 26) {
                    // WAVE_FORMAT_EXTENSIBLE with PCM SubFormat GUID (first uint16 == 1)
                    isPcm = (readUInt16LE(raw, chunkDataStart + 24) == 1);
                }
                if (!isPcm) {
                    return null;
                }
                channels = readUInt16LE(raw, chunkDataStart + 2);
                sampleRate = readInt32LE(raw, chunkDataStart + 4);
                bitsPerSample = readUInt16LE(raw, chunkDataStart + 14);
                foundFmt = true;
            } else if ("data".equals(chunkId) && available > 0) {
                dataOffset = chunkDataStart;
                dataLength = available;
                foundData = true;
            }

            if (foundFmt && foundData) {
                break;
            }

            long paddedSize = chunkSizeUnsigned + (chunkSizeUnsigned & 1L);
            long nextOffset = chunkDataStart + paddedSize;
            if (nextOffset <= offset || nextOffset > raw.length) {
                break;
            }
            offset = (int) nextOffset;
        }

        if (!foundFmt || !foundData || sampleRate <= 0 || dataLength <= 0) {
            return null;
        }

        int alFormat;
        if (channels == 1 && bitsPerSample == 8) {
            alFormat = AL10.AL_FORMAT_MONO8;
        } else if (channels == 1 && bitsPerSample == 16) {
            alFormat = AL10.AL_FORMAT_MONO16;
        } else if (channels == 2 && bitsPerSample == 8) {
            alFormat = AL10.AL_FORMAT_STEREO8;
        } else if (channels == 2 && bitsPerSample == 16) {
            alFormat = AL10.AL_FORMAT_STEREO16;
        } else {
            return null;
        }

        int frameBytes = channels * (bitsPerSample / 8);
        int alignedLength = (dataLength / frameBytes) * frameBytes;
        if (alignedLength <= 0 || dataOffset + alignedLength > raw.length) {
            return null;
        }

        return new DecodedWav(alFormat, channels, sampleRate, bitsPerSample, raw, dataOffset, alignedLength);
    }

    private boolean ensureValidOpenAlContext() {
        long currentContext = getCurrentOpenAlContextSafe();
        if (currentContext == 0L) {
            return false;
        }
        if (activeContextHandle != currentContext) {
            // OpenAL context was recreated (e.g. sound reload/device switch); discard stale handles
            sourcePool.clear();
            bufferCache.clear();
            activeEmoteSources.clear();
            emoteBufferCache.clear();
            roundRobinCursor = 0;
            activeContextHandle = currentContext;
        }
        return true;
    }

    private static long getCurrentOpenAlContextSafe() {
        try {
            return ALC10.alcGetCurrentContext();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private int getOrLoadBuffer(
            ISourceModelManager manager,
            String modelId,
            String normalizedPath,
            boolean forceMono
    ) {
        String baseKey = modelId.toLowerCase(Locale.ROOT) + "|" + normalizedPath.toLowerCase(Locale.ROOT);
        String key = forceMono ? (baseKey + "|mono") : baseKey;
        Integer cached = bufferCache.get(key);
        if (cached != null) {
            return cached;
        }

        byte[] raw = manager.readAssetBytes(modelId, normalizedPath);
        if ((raw == null || raw.length == 0) && normalizedPath.startsWith("sound/")) {
            raw = manager.readAssetBytes(modelId, normalizedPath.substring("sound/".length()));
        }
        DecodedWav wav = decodeAudioBytes(normalizedPath, raw);
        if (wav != null && forceMono && wav.channels() == 2) {
            wav = downmixPcmToMono(wav);
        }
        if (wav == null) {
            putCachedBuffer(key, BUFFER_MISSING);
            return BUFFER_MISSING;
        }

        int bufferId = 0;
        ByteBuffer nativeBuf = null;
        try {
            clearAlErrors();
            bufferId = AL10.alGenBuffers();
            if (bufferId <= 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                putCachedBuffer(key, BUFFER_MISSING);
                return BUFFER_MISSING;
            }
            nativeBuf = MemoryUtil.memAlloc(wav.dataLength());
            nativeBuf.put(wav.sourceBytes(), wav.dataOffset(), wav.dataLength()).flip();
            AL10.alBufferData(bufferId, wav.alFormat(), nativeBuf, wav.sampleRate());
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                AL10.alDeleteBuffers(bufferId);
                putCachedBuffer(key, BUFFER_MISSING);
                return BUFFER_MISSING;
            }
            putCachedBuffer(key, bufferId);
            return bufferId;
        } catch (Throwable ignored) {
            if (bufferId > 0) {
                try {
                    AL10.alDeleteBuffers(bufferId);
                } catch (Throwable ignored2) {
                    // Best-effort cleanup
                }
            }
            putCachedBuffer(key, BUFFER_MISSING);
            return BUFFER_MISSING;
        } finally {
            if (nativeBuf != null) {
                MemoryUtil.memFree(nativeBuf);
            }
        }
    }

    private void putCachedBuffer(String key, int bufferId) {
        if (bufferCache.size() >= MAX_CACHED_BUFFERS) {
            Iterator<Map.Entry<String, Integer>> it = bufferCache.entrySet().iterator();
            if (it.hasNext()) {
                Map.Entry<String, Integer> eldest = it.next();
                int oldId = eldest.getValue() != null ? eldest.getValue() : BUFFER_MISSING;
                it.remove();
                if (oldId > 0) {
                    detachAndDeleteBuffer(oldId);
                }
            }
        }
        bufferCache.put(key, bufferId);
    }

    private void detachAndDeleteBuffer(int bufferId) {
        try {
            for (int sourceId : sourcePool) {
                if (sourceId > 0 && AL10.alGetSourcei(sourceId, AL10.AL_BUFFER) == bufferId) {
                    AL10.alSourceStop(sourceId);
                    AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
                }
            }
            AL10.alDeleteBuffers(bufferId);
        } catch (Throwable ignored) {
            // Best-effort cleanup
        }
    }

    private int acquireSource() {
        try {
            for (int sourceId : sourcePool) {
                int state = AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE);
                if (state != AL10.AL_PLAYING && state != AL10.AL_PAUSED) {
                    return sourceId;
                }
            }
            if (sourcePool.size() < MAX_SOURCES) {
                clearAlErrors();
                int created = AL10.alGenSources();
                if (created > 0 && AL10.alGetError() == AL10.AL_NO_ERROR) {
                    sourcePool.add(created);
                    return created;
                }
            }
            if (!sourcePool.isEmpty()) {
                int idx = Math.floorMod(roundRobinCursor++, sourcePool.size());
                return sourcePool.get(idx);
            }
        } catch (Throwable ignored) {
            return 0;
        }
        return 0;
    }

    private synchronized List<String> resolveActionSounds(
            ISourceModelManager manager,
            String modelId,
            @Nullable String worldModelId,
            WeaponAnimSlot slot
    ) {
        String wmKey = worldModelId != null ? worldModelId.trim().toLowerCase(Locale.ROOT) : "";
        String key = modelId.toLowerCase(Locale.ROOT) + "|" + wmKey + "|" + slot.name();
        List<String> cached = actionSoundCache.get(key);
        if (cached != null) {
            return cached;
        }

        WeaponLuaHints hints = manager.getWeaponLuaHints(modelId, worldModelId);
        List<String> explicit = resolveExplicitTfaOrLuaActionSounds(manager, modelId, worldModelId, hints, slot);
        if (!explicit.isEmpty()) {
            List<String> immutableExplicit = List.copyOf(explicit);
            if (actionSoundCache.size() >= MAX_CACHED_BUFFERS) {
                actionSoundCache.clear();
            }
            actionSoundCache.put(key, immutableExplicit);
            return immutableExplicit;
        }

        // Fallback: gather all WAV/MP3/OGG files in the model's mount
        Set<String> allAudioPaths = new LinkedHashSet<>();
        for (String ext : new String[]{".wav", ".mp3", ".ogg"}) {
            List<String> mountPaths = manager.listMountPaths(modelId, ext);
            if (mountPaths != null) {
                for (String path : mountPaths) {
                    String norm = normalizeSoundVfsPath(path);
                    if (!norm.isEmpty()) {
                        allAudioPaths.add(norm);
                    }
                }
            }
        }
        if (hints != null && !hints.emittedSounds().isEmpty()) {
            for (String emitted : hints.emittedSounds()) {
                String low = emitted.toLowerCase(Locale.ROOT);
                if (low.endsWith(".wav") || low.endsWith(".mp3") || low.endsWith(".ogg")) {
                    allAudioPaths.addAll(WeaponClassifier.resolveSoundPaths(manager, modelId, worldModelId, emitted));
                }
            }
        }

        List<String> matched = filterActionSoundsForSlot(allAudioPaths, slot);
        List<String> immutable = matched.isEmpty() ? List.of() : List.copyOf(matched);
        if (actionSoundCache.size() >= MAX_CACHED_BUFFERS) {
            actionSoundCache.clear();
        }
        actionSoundCache.put(key, immutable);
        return immutable;
    }

    private static List<String> resolveExplicitTfaOrLuaActionSounds(
            ISourceModelManager manager,
            String modelId,
            @Nullable String worldModelId,
            @Nullable WeaponLuaHints hints,
            WeaponAnimSlot slot
    ) {
        if (hints == null) {
            return List.of();
        }
        TfaSwepData tfa = hints.tfa();
        Set<String> rawCandidates = new LinkedHashSet<>();
        switch (slot) {
            case PRIMARY_ATTACK, CROUCH_ATTACK -> {
                for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
                    if (!atk.sound().isBlank()) {
                        rawCandidates.add(atk.sound());
                    }
                }
                if (rawCandidates.isEmpty() && !tfa.primarySound().isBlank()) {
                    rawCandidates.add(tfa.primarySound());
                }
            }
            case PRIMARY_HIT -> {
                for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
                    if (!atk.hitFleshSound().isBlank()) {
                        rawCandidates.add(atk.hitFleshSound());
                    }
                }
            }
            case SECONDARY_ATTACK, LUNGE -> {
                if (!tfa.secondarySound().isBlank()) {
                    rawCandidates.add(tfa.secondarySound());
                }
                if (rawCandidates.isEmpty()) {
                    for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
                        if (!atk.sound().isBlank()) {
                            rawCandidates.add(atk.sound());
                        }
                    }
                }
            }
            case BLOCK_HIT -> {
                for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
                    if (!atk.hitWorldSound().isBlank()) {
                        rawCandidates.add(atk.hitWorldSound());
                    }
                }
            }
            case DRAW, CROUCH_DRAW -> {
                for (String scriptKey : hints.soundScripts().keySet()) {
                    if (scriptKey.contains("equip") || scriptKey.contains("draw") || scriptKey.contains("deploy")) {
                        rawCandidates.add(scriptKey);
                    }
                }
            }
            default -> {
                return List.of();
            }
        }

        if (rawCandidates.isEmpty()) {
            return List.of();
        }
        Set<String> resolved = new LinkedHashSet<>();
        for (String cand : rawCandidates) {
            resolved.addAll(WeaponClassifier.resolveSoundPaths(manager, modelId, worldModelId, cand));
        }
        return resolved.isEmpty() ? List.of() : List.copyOf(resolved);
    }

    private static List<String> filterActionSoundsForSlot(Set<String> wavPaths, WeaponAnimSlot slot) {
        if (wavPaths.isEmpty()) {
            return List.of();
        }
        List<String> primary = new ArrayList<>();
        List<String> secondary = new ArrayList<>();

        for (String path : wavPaths) {
            String base = extractFileStem(path);
            switch (slot) {
                case PRIMARY_ATTACK, CROUCH_ATTACK -> {
                    if (isExcludedFromPrimaryAttack(base)) {
                        continue;
                    }
                    if (containsAny(base, "swing", "slash", "whoosh", "swish", "whiff")) {
                        primary.add(path);
                    } else if (containsAny(base, "fire", "shoot", "shot", "gunshot", "blast")) {
                        secondary.add(path);
                    }
                }
                case LUNGE -> {
                    if (base.contains("lunge") && !base.contains("start")) {
                        primary.add(path);
                    }
                }
                case BLOCK_HIT -> {
                    if (containsAny(base, "parry", "blockhit", "block_hit", "deflect", "clang")) {
                        primary.add(path);
                    } else if (containsAny(base, "impact", "hit") && !containsAny(base, "gore", "flesh", "body")) {
                        secondary.add(path);
                    }
                }
                case PRIMARY_HIT -> {
                    if (!containsAny(base, "wall", "world", "block", "parry", "miss")
                            && containsAny(base, "hit", "impact", "flesh", "stab")) {
                        primary.add(path);
                    }
                }
                case SECONDARY_ATTACK -> {
                    if (containsAny(base, "heavy", "secondary", "alt_fire", "altfire")) {
                        primary.add(path);
                    } else if ((base.contains("lunge") && !base.contains("start"))
                            || containsAny(base, "swing", "slash")) {
                        secondary.add(path);
                    }
                }
                case DRAW, CROUCH_DRAW -> {
                    if (containsAny(base, "equip", "draw", "deploy")) {
                        primary.add(path);
                    }
                }
                default -> {
                    // Other slots are driven by MDL ev=5004 events
                }
            }
        }
        return !primary.isEmpty() ? primary : secondary;
    }

    private static boolean isLuaActionSoundSlot(WeaponAnimSlot slot) {
        return switch (slot) {
            case PRIMARY_ATTACK, CROUCH_ATTACK, PRIMARY_HIT, SECONDARY_ATTACK, LUNGE, BLOCK_HIT, DRAW, CROUCH_DRAW -> true;
            default -> false;
        };
    }

    private static boolean isExcludedFromPrimaryAttack(String stem) {
        return containsAny(
                stem,
                "hit", "wall", "block", "parry", "lunge", "draw", "holster",
                "equip", "reload", "dry", "empty", "jump", "crouch", "shell"
        );
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String extractFileStem(String normalizedPath) {
        int slash = normalizedPath.lastIndexOf('/');
        String file = slash >= 0 ? normalizedPath.substring(slash + 1) : normalizedPath;
        int dot = file.lastIndexOf('.');
        String stem = dot > 0 ? file.substring(0, dot) : file;
        return stem.toLowerCase(Locale.ROOT);
    }

    private static String normalizeSoundVfsPath(String rawPath) {
        String norm = SourceVfs.normalize(rawPath);
        if (norm.isEmpty()) {
            return "";
        }
        return norm.startsWith("sound/") ? norm : "sound/" + norm;
    }

    private static double computeListenerDistance(Vec3 worldPos) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                if (mc.gameRenderer != null
                        && mc.gameRenderer.getMainCamera() != null
                        && mc.gameRenderer.getMainCamera().isInitialized()) {
                    return mc.gameRenderer.getMainCamera().getPosition().distanceTo(worldPos);
                }
                if (mc.player != null) {
                    return mc.player.getEyePosition().distanceTo(worldPos);
                }
            }
        } catch (Throwable ignored) {
            // Headless or early init fallback
        }
        return Double.POSITIVE_INFINITY;
    }

    private static float computeEffectiveGain(float volume) {
        if (!Float.isFinite(volume) || volume <= 0.0f) {
            return 0.0f;
        }
        float master = 1.0f;
        float players = 1.0f;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.options != null) {
                master = mc.options.getSoundSourceVolume(SoundSource.MASTER);
                players = mc.options.getSoundSourceVolume(SoundSource.PLAYERS);
            }
        } catch (Throwable ignored) {
            // Headless or early init fallback
        }
        float gain = volume * master * players;
        return Float.isFinite(gain) ? Math.max(0.0f, Math.min(2.0f, gain)) : 0.0f;
    }

    private static float computeEmoteEffectiveGain(float volumeMultiplier) {
        if (!Float.isFinite(volumeMultiplier) || volumeMultiplier <= 0.0f) {
            return 0.0f;
        }
        float master = 1.0f;
        float channel = 1.0f;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.options != null) {
                master = mc.options.getSoundSourceVolume(SoundSource.MASTER);
                float records = mc.options.getSoundSourceVolume(SoundSource.RECORDS);
                float players = mc.options.getSoundSourceVolume(SoundSource.PLAYERS);
                channel = Math.max(records, players);
            }
        } catch (Throwable ignored) {
            // Headless or early init fallback
        }
        float gain = master * channel * volumeMultiplier;
        return Float.isFinite(gain) ? Math.max(0.0f, Math.min(2.0f, gain)) : 0.0f;
    }

    private CachedEmoteBuffer getOrLoadEmoteBuffer(String normalizedPath, boolean forceMono) {
        String key = forceMono
                ? (normalizedPath.toLowerCase(Locale.ROOT) + "|mono")
                : normalizedPath.toLowerCase(Locale.ROOT);
        CachedEmoteBuffer cached = emoteBufferCache.get(key);
        if (cached != null) {
            return cached;
        }

        byte[] raw = EmoteCatalog.getInstance().readAssetBytes(normalizedPath);
        if ((raw == null || raw.length == 0) && normalizedPath.startsWith("sound/")) {
            raw = EmoteCatalog.getInstance().readAssetBytes(normalizedPath.substring("sound/".length()));
        }
        if (raw == null || raw.length == 0) {
            raw = NextbotCatalog.getInstance().readAssetBytes(normalizedPath);
            if ((raw == null || raw.length == 0) && normalizedPath.startsWith("sound/")) {
                raw = NextbotCatalog.getInstance().readAssetBytes(normalizedPath.substring("sound/".length()));
            }
        }
        DecodedWav decoded = decodeAudioBytes(normalizedPath, raw);
        if (decoded != null && forceMono && decoded.channels() == 2) {
            decoded = downmixPcmToMono(decoded);
        }
        if (decoded == null) {
            putCachedEmoteBuffer(key, CachedEmoteBuffer.MISSING);
            return CachedEmoteBuffer.MISSING;
        }

        float bytesPerSecond = (float) decoded.sampleRate() * decoded.channels() * (decoded.bitsPerSample() / 8.0f);
        float durationSeconds = bytesPerSecond > 0.0f ? (decoded.dataLength() / bytesPerSecond) : 0.0f;

        int bufferId = 0;
        ByteBuffer nativeBuf = null;
        try {
            clearAlErrors();
            bufferId = AL10.alGenBuffers();
            if (bufferId <= 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                putCachedEmoteBuffer(key, CachedEmoteBuffer.MISSING);
                return CachedEmoteBuffer.MISSING;
            }
            nativeBuf = MemoryUtil.memAlloc(decoded.dataLength());
            nativeBuf.put(decoded.sourceBytes(), decoded.dataOffset(), decoded.dataLength()).flip();
            AL10.alBufferData(bufferId, decoded.alFormat(), nativeBuf, decoded.sampleRate());
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                AL10.alDeleteBuffers(bufferId);
                putCachedEmoteBuffer(key, CachedEmoteBuffer.MISSING);
                return CachedEmoteBuffer.MISSING;
            }
            CachedEmoteBuffer entry = new CachedEmoteBuffer(bufferId, durationSeconds);
            putCachedEmoteBuffer(key, entry);
            return entry;
        } catch (Throwable ignored) {
            if (bufferId > 0) {
                try {
                    AL10.alDeleteBuffers(bufferId);
                } catch (Throwable ignored2) {
                    // Best-effort cleanup
                }
            }
            putCachedEmoteBuffer(key, CachedEmoteBuffer.MISSING);
            return CachedEmoteBuffer.MISSING;
        } finally {
            if (nativeBuf != null) {
                MemoryUtil.memFree(nativeBuf);
            }
        }
    }

    private void putCachedEmoteBuffer(String key, CachedEmoteBuffer entry) {
        if (emoteBufferCache.size() >= MAX_EMOTE_CACHED_BUFFERS) {
            Iterator<Map.Entry<String, CachedEmoteBuffer>> it = emoteBufferCache.entrySet().iterator();
            if (it.hasNext()) {
                Map.Entry<String, CachedEmoteBuffer> eldest = it.next();
                CachedEmoteBuffer old = eldest.getValue();
                it.remove();
                if (old != null && old.bufferId() > 0) {
                    detachAndDeleteEmoteBuffer(old.bufferId());
                }
            }
        }
        emoteBufferCache.put(key, entry);
    }

    private void detachAndDeleteEmoteBuffer(int bufferId) {
        try {
            Iterator<Map.Entry<Integer, ActiveEmoteAudio>> it = activeEmoteSources.entrySet().iterator();
            while (it.hasNext()) {
                ActiveEmoteAudio active = it.next().getValue();
                if (active != null && active.bufferId() == bufferId) {
                    deleteSourceSafe(active.sourceId());
                    it.remove();
                }
            }
            for (int sourceId : sourcePool) {
                if (sourceId > 0 && AL10.alGetSourcei(sourceId, AL10.AL_BUFFER) == bufferId) {
                    AL10.alSourceStop(sourceId);
                    AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
                }
            }
            AL10.alDeleteBuffers(bufferId);
        } catch (Throwable ignored) {
            // Best-effort cleanup
        }
    }

    private static void deleteSourceSafe(int sourceId) {
        if (sourceId <= 0) {
            return;
        }
        try {
            AL10.alSourceStop(sourceId);
            AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
            AL10.alDeleteSources(sourceId);
        } catch (Throwable ignored) {
            // Best-effort cleanup
        }
    }

    private static void clearAlErrors() {
        try {
            AL10.alGetError();
        } catch (Throwable ignored) {
            // Ignore
        }
    }

    private static int readUInt16LE(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static int readInt32LE(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }
}
