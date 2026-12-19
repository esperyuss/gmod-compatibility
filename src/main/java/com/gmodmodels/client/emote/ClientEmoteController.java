package com.gmodmodels.client.emote;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.animation.EmoteRetargeter;
import com.gmodmodels.animation.JiggleBoneSimulator;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.client.sound.ClientSourceAudioPlayer;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.config.EmotePreferencesStore;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceSequence;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPauseChangeEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side emote runtime controller for all players in the active level (local + remote).
 *
 * <p>Manages emote playback state, {@code 0.18s} smoothstep crossfading, post-retarget
 * {@link JiggleBoneSimulator} physics, ActMod intro/extra/loop OpenAL audio lifecycle,
 * move-to-cancel &amp; traversal steering, and multiplayer sync reconciliation.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class ClientEmoteController {
    private static final ClientEmoteController INSTANCE = new ClientEmoteController();

    static final float CROSSFADE_DURATION_SEC = 0.18f;
    private static final float MOVE_CANCEL_GRACE_SEC = 0.25f;
    private static final float TRAVERSAL_MAX_IMPULSE = 0.45f;
    private static final float TRAVERSAL_TURN_RATE = 0.22f;
    private static final long FACING_SYNC_INTERVAL_MS = 100L;
    private static final float FACING_SYNC_MIN_DELTA_DEG = 2.0f;
    private static final double FIGURE_AUDIO_START_DIST = ClientSourceAudioPlayer.EMOTE_SPATIAL_MAX_DISTANCE + 2.0;
    private static final double FIGURE_AUDIO_STOP_DIST = ClientSourceAudioPlayer.EMOTE_SPATIAL_MAX_DISTANCE + 4.0;

    private final Map<Integer, ActiveEmoteEntry> activeEmotes = new ConcurrentHashMap<>();
    private final Map<Integer, FigureAudioEntry> figureAudioEntries = new ConcurrentHashMap<>();
    private final Map<SyncedAudioGroupKey, SyncedGroupAudioEntry> syncedGroupAudioEntries = new ConcurrentHashMap<>();
    private final JiggleBoneSimulator jiggleSimulator = new JiggleBoneSimulator();

    private long lastTickedGameTime = Long.MIN_VALUE;
    private int nextSyncedAudioSourceId = -1000;
    private volatile boolean gamePaused;
    private long gamePauseStartNanos;

    private ClientEmoteController() {
    }

    public static ClientEmoteController getInstance() {
        return INSTANCE;
    }

    @FunctionalInterface
    interface PoseBlender {
        ModelPoseResult blend(ModelPoseResult fromPose, ModelPoseResult toPose, float alpha);
    }

    /**
     * One-shot crossfade state machine for a single active emote entry.
     *
     * <p>Guarantees that crossfading from the initial standing pose (or previous emote pose)
     * into the active emote runs at most once per entry, never re-captures {@code basePose}
     * after completion, and never mutates crossfade lifecycle state during shadow passes.
     */
    static final class CrossfadeTracker {
        private @Nullable ModelPoseResult blendFromPose;
        private long blendStartNanos;
        private boolean crossfadeInitialized;

        CrossfadeTracker(@Nullable ModelPoseResult initialBlendFrom, long initialStartNanos) {
            this.blendFromPose = hasBones(initialBlendFrom) ? initialBlendFrom : null;
            this.blendStartNanos = initialStartNanos;
            this.crossfadeInitialized = (this.blendFromPose != null);
        }

        boolean isInitialized() {
            return crossfadeInitialized;
        }

        @Nullable ModelPoseResult getBlendFromPose() {
            return blendFromPose;
        }

        long getBlendStartNanos() {
            return blendStartNanos;
        }

        void shiftTime(long durationNanos) {
            if (durationNanos > 0L && crossfadeInitialized) {
                this.blendStartNanos += durationNanos;
            }
        }

        ModelPoseResult resolve(
                @Nullable ModelPoseResult basePose,
                ModelPoseResult targetPose,
                long nowNanos,
                boolean inShadowPass,
                PoseBlender blender
        ) {
            if (!crossfadeInitialized && !inShadowPass && hasBones(basePose)) {
                this.blendFromPose = basePose;
                this.blendStartNanos = nowNanos;
                this.crossfadeInitialized = true;
            }

            ModelPoseResult fromPose = this.blendFromPose;
            if (fromPose == null) {
                return targetPose;
            }

            long deltaNanos = nowNanos - this.blendStartNanos;
            float blendAge = deltaNanos > 0L ? (deltaNanos * 1.0e-9f) : 0.0f;
            if (blendAge < CROSSFADE_DURATION_SEC) {
                float alpha = Math.max(0.0f, Math.min(1.0f, blendAge / CROSSFADE_DURATION_SEC));
                return blender.blend(fromPose, targetPose, alpha);
            }

            if (!inShadowPass) {
                this.blendFromPose = null;
            }
            return targetPose;
        }

        private static boolean hasBones(@Nullable ModelPoseResult pose) {
            return pose != null && pose.worldBoneMatrices() != null && pose.worldBoneMatrices().length > 0;
        }
    }

    static final class ActiveEmoteEntry {
        final int entityId;
        final String emoteId;
        final EmoteDefinition definition;
        long startTimeNanos;
        long localAddedTimeNanos;

        float facingYaw;
        boolean usingWalkVariant;

        boolean startSoundAttempted;
        boolean extraSoundFired;
        boolean loopSoundStarted;

        long lastFacingSyncMs;
        float lastSentFacingYaw;

        final CrossfadeTracker crossfade;
        @Nullable ModelPoseResult lastEvaluatedPose;

        ActiveEmoteEntry(
                int entityId,
                EmoteDefinition definition,
                float facingYaw,
                float initialElapsedSeconds,
                @Nullable ModelPoseResult initialBlendFrom,
                long nowNanos
        ) {
            long elapsedNanos = (long) (Math.max(0.0f, Float.isFinite(initialElapsedSeconds) ? initialElapsedSeconds : 0.0f) * 1.0e9);
            this.entityId = entityId;
            this.emoteId = definition.id();
            this.definition = definition;
            this.startTimeNanos = nowNanos - elapsedNanos;
            this.localAddedTimeNanos = nowNanos;
            this.facingYaw = Float.isFinite(facingYaw) ? Mth.wrapDegrees(facingYaw) : 0.0f;
            this.lastSentFacingYaw = this.facingYaw;
            this.crossfade = new CrossfadeTracker(initialBlendFrom, nowNanos);
        }

        float elapsedSeconds(long nowNanos) {
            return Math.max(0.0f, (nowNanos - startTimeNanos) * 1.0e-9f);
        }

        float localElapsedSeconds(long nowNanos) {
            return Math.max(0.0f, (nowNanos - localAddedTimeNanos) * 1.0e-9f);
        }

        void shiftTime(long durationNanos) {
            if (durationNanos <= 0L) {
                return;
            }
            startTimeNanos += durationNanos;
            localAddedTimeNanos += durationNanos;
            crossfade.shiftTime(durationNanos);
        }
    }

    private static final class FigureAudioEntry {
        final int entityId;
        final String emoteId;
        final int emoteNonce;
        final boolean emoteLoop;
        final EmoteDefinition definition;

        float elapsedSec;
        boolean oneShotFinished;
        boolean audioPlaying;
        boolean startSoundAttempted;
        boolean extraSoundFired;
        boolean loopSoundStarted;

        FigureAudioEntry(
                int entityId,
                String emoteId,
                int emoteNonce,
                boolean emoteLoop,
                EmoteDefinition definition
        ) {
            this.entityId = entityId;
            this.emoteId = emoteId;
            this.emoteNonce = emoteNonce;
            this.emoteLoop = emoteLoop;
            this.definition = definition;
        }
    }

    record SyncedAudioGroupKey(String emoteId, long startTick, boolean loop, int speedBucket) {
    }

    static SyncedAudioGroupKey syncedGroupKey(String emoteId, long startTick, boolean loop, float speed) {
        String safeId = GModFigureEntity.sanitizeEmoteId(emoteId);
        int bucket = Math.round(GModFigureEntity.sanitizeEmoteSpeed(speed) * 100.0f);
        return new SyncedAudioGroupKey(safeId, startTick, loop, bucket);
    }

    private static final class SyncedGroupCandidate {
        final EmoteDefinition rawDef;
        final float speed;
        double nearestDist = Double.POSITIVE_INFINITY;
        Vec3 nearestSoundPos;

        SyncedGroupCandidate(EmoteDefinition rawDef, float speed) {
            this.rawDef = rawDef;
            this.speed = speed;
        }

        void consider(double dist, Vec3 soundPos) {
            if (dist < nearestDist) {
                nearestDist = dist;
                nearestSoundPos = soundPos;
            }
        }
    }

    private static final class SyncedGroupAudioEntry {
        final int sourceKey;
        final EmoteDefinition definition;
        boolean oneShotFinished;
        boolean audioPlaying;
        boolean startSoundAttempted;
        boolean extraSoundFired;
        boolean loopSoundStarted;

        SyncedGroupAudioEntry(int sourceKey, EmoteDefinition definition) {
            this.sourceKey = sourceKey;
            this.definition = definition;
        }
    }

    record InitialAudioTrack(
            String path,
            boolean looping,
            float seekSeconds,
            boolean markExtraFired,
            boolean markLoopStarted
    ) {
    }

    record TickAudioAction(
            @Nullable String startPath,
            boolean startLooping,
            boolean markExtraFired,
            boolean markLoopStarted
    ) {
        static final TickAudioAction NONE = new TickAudioAction(null, false, false, false);
    }

    /**
     * Pure audio track selector shared between player and world figure emotes.
     */
    static @Nullable InitialAudioTrack resolveInitialAudioTrack(
            @Nullable EmoteDefinition def,
            float initialElapsedSeconds
    ) {
        if (def == null || !def.hasAudio()) {
            return null;
        }
        float safeElapsed = Float.isFinite(initialElapsedSeconds) ? Math.max(0.0f, initialElapsedSeconds) : 0.0f;
        String startPath = def.soundStartPath();
        String loopPath = def.soundLoopPath();
        String extraPath = def.soundStartExtraPath();
        float extraDelay = def.soundStartExtraDelaySec();
        boolean looping = def.looping();

        // Case 1: Single looping track (start == loop and looping)
        if (!startPath.isEmpty() && startPath.equals(loopPath) && looping) {
            return new InitialAudioTrack(startPath, true, safeElapsed, false, true);
        }

        // Case 2: Late joiner / re-entry past intro/extra delay when loop track exists
        if (!loopPath.isEmpty() && looping) {
            float loopSwitchSec = extraDelay > 0.0f ? extraDelay : def.introTimeSec();
            if (loopSwitchSec > 0.0f && safeElapsed >= loopSwitchSec) {
                float loopSeek = Math.max(0.0f, safeElapsed - loopSwitchSec);
                return new InitialAudioTrack(loopPath, true, loopSeek, true, true);
            }
        }

        // Case 3: Start track (intro, one-shot, or forced loop when no dedicated loop track exists)
        if (!startPath.isEmpty()) {
            boolean loopStartDirect = looping && loopPath.isEmpty() && extraPath.isEmpty();
            return new InitialAudioTrack(startPath, loopStartDirect, safeElapsed, false, loopStartDirect);
        }

        // Case 4: Only loop track specified
        if (!loopPath.isEmpty()) {
            return new InitialAudioTrack(loopPath, looping, safeElapsed, false, looping);
        }

        // Case 5: Only extra sound with zero delay
        if (!extraPath.isEmpty() && extraDelay <= 0.0f) {
            boolean extraIsLoop = looping && (extraPath.equals(loopPath) || loopPath.isEmpty());
            return new InitialAudioTrack(extraPath, looping, safeElapsed, true, extraIsLoop);
        }

        return null;
    }

    /**
     * Pure tick transition planner for delayed extra sounds and intro-to-loop handoffs.
     */
    static TickAudioAction resolveTickAudioAction(
            @Nullable EmoteDefinition def,
            boolean extraSoundFired,
            boolean loopSoundStarted,
            float elapsedSeconds,
            boolean isAudioPlaying
    ) {
        if (def == null || !def.hasAudio()) {
            return TickAudioAction.NONE;
        }
        float safeElapsed = Float.isFinite(elapsedSeconds) ? Math.max(0.0f, elapsedSeconds) : 0.0f;
        String extraPath = def.soundStartExtraPath();
        float extraDelay = def.soundStartExtraDelaySec();
        if (!extraSoundFired && !extraPath.isEmpty() && safeElapsed >= extraDelay) {
            boolean extraIsLoop = def.looping()
                    && (extraPath.equals(def.soundLoopPath()) || def.soundLoopPath().isEmpty());
            return new TickAudioAction(extraPath, extraIsLoop, true, extraIsLoop);
        }

        String loopPath = def.soundLoopPath();
        if (!loopSoundStarted && !loopPath.isEmpty() && def.looping() && !isAudioPlaying) {
            return new TickAudioAction(loopPath, true, extraSoundFired, true);
        }

        return TickAudioAction.NONE;
    }

    /**
     * Starts an emote for the local player, notifies the server, switches camera, and triggers audio.
     */
    public void startLocalEmote(@Nullable String emoteId) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || emoteId == null || emoteId.isBlank()) {
            return;
        }
        LocalPlayer player = mc.player;
        if (!canPlayerEmote(player)) {
            return;
        }

        EmoteDefinition def = EmoteCatalog.getInstance().findById(emoteId);
        if (def == null) {
            return;
        }

        int entityId = player.getId();
        ActiveEmoteEntry existing = activeEmotes.get(entityId);
        float facingYaw = existing != null
                ? existing.facingYaw
                : Mth.wrapDegrees(player.getYRot());
        ModelPoseResult previousPose = existing != null ? existing.lastEvaluatedPose : null;

        ActiveEmoteEntry entry = new ActiveEmoteEntry(entityId, def, facingYaw, 0.0f, previousPose, currentClockNanos());
        activeEmotes.put(entityId, entry);

        startEntryAudio(entry, player.position(), true, 0.0f);
        EmoteCameraController.getInstance().onEmoteStarted(player, facingYaw);
        ModNetworking.sendStartEmote(def.id(), facingYaw);
    }

    /**
     * Immediately stops the local player's active emote, restores camera, stops audio, and notifies the server.
     */
    public void stopLocalEmote() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc != null ? mc.player : null;
        boolean wasEmoting = false;

        if (player != null) {
            int entityId = player.getId();
            ActiveEmoteEntry removed = activeEmotes.remove(entityId);
            wasEmoting = removed != null;
            ClientSourceAudioPlayer.getInstance().stopEmoteAudio(entityId);
        }

        EmoteCameraController.getInstance().onEmoteStopped(player);
        if (wasEmoting && mc != null && mc.getConnection() != null) {
            ModNetworking.sendStopEmote();
        }
    }

    /**
     * Applies an authoritative S2C emote state sync for either a remote player or the local player
     * (e.g. from {@code /gmodmodel emote}, late join replay, or another player starting/stopping).
     */
    public void onRemoteEmoteSync(
            int entityId,
            @Nullable String emoteId,
            float facingYaw,
            float elapsedSeconds,
            boolean active
    ) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer localPlayer = mc != null ? mc.player : null;
        boolean isLocal = localPlayer != null && localPlayer.getId() == entityId;

        if (!active || emoteId == null || emoteId.isBlank()) {
            activeEmotes.remove(entityId);
            ClientSourceAudioPlayer.getInstance().stopEmoteAudio(entityId);
            if (isLocal) {
                EmoteCameraController.getInstance().onEmoteStopped(localPlayer);
            }
            return;
        }

        EmoteDefinition def = EmoteCatalog.getInstance().findById(emoteId);
        if (def == null) {
            // Emote pack not installed on this client; stop any prior emote cleanly
            activeEmotes.remove(entityId);
            ClientSourceAudioPlayer.getInstance().stopEmoteAudio(entityId);
            if (isLocal) {
                EmoteCameraController.getInstance().onEmoteStopped(localPlayer);
            }
            return;
        }

        float safeYaw = Float.isFinite(facingYaw) ? Mth.wrapDegrees(facingYaw) : 0.0f;
        float safeElapsed = Float.isFinite(elapsedSeconds) ? Math.max(0.0f, elapsedSeconds) : 0.0f;

        ActiveEmoteEntry existing = activeEmotes.get(entityId);
        if (existing != null && existing.emoteId.equals(def.id())) {
            // Same emote already active (e.g., server echo of local start or traversal facing update)
            if (!isLocal) {
                existing.facingYaw = safeYaw;
            }
            return;
        }

        ModelPoseResult previousPose = existing != null ? existing.lastEvaluatedPose : null;
        ActiveEmoteEntry entry = new ActiveEmoteEntry(entityId, def, safeYaw, safeElapsed, previousPose, currentClockNanos());
        activeEmotes.put(entityId, entry);

        Vec3 worldPos = resolveEntityPosition(mc, entityId, isLocal ? localPlayer : null);
        startEntryAudio(entry, worldPos, isLocal, safeElapsed);

        if (isLocal) {
            EmoteCameraController.getInstance().onEmoteStarted(localPlayer, safeYaw);
        }
    }

    /**
     * Advances active emote lifecycles, audio transitions, spatial sound positions, and cancel guards.
     * Safe to invoke from both our own {@link ClientTickEvent.Post} and external client tick hooks.
     */
    public void tick(@Nullable Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) {
            if (!activeEmotes.isEmpty()
                    || !figureAudioEntries.isEmpty()
                    || !syncedGroupAudioEntries.isEmpty()
                    || EmoteCameraController.getInstance().isActive()) {
                clearAll();
            }
            return;
        }

        setGamePaused(mc.isPaused());
        if (this.gamePaused) {
            return;
        }

        long gameTime = mc.level.getGameTime();
        if (gameTime == lastTickedGameTime) {
            return;
        }
        lastTickedGameTime = gameTime;

        long nowNanos = currentClockNanos();

        LocalPlayer localPlayer = mc.player;
        int localId = localPlayer.getId();
        float volumeMultiplier = EmotePreferencesStore.getInstance().getEmoteVolume();

        Iterator<Map.Entry<Integer, ActiveEmoteEntry>> it = activeEmotes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, ActiveEmoteEntry> mapEntry = it.next();
            int entityId = mapEntry.getKey();
            ActiveEmoteEntry entry = mapEntry.getValue();
            boolean isLocal = (entityId == localId);

            Entity entity = isLocal ? localPlayer : mc.level.getEntity(entityId);
            if (!(entity instanceof Player player) || !canPlayerEmote(player)) {
                it.remove();
                ClientSourceAudioPlayer.getInstance().stopEmoteAudio(entityId);
                if (isLocal) {
                    EmoteCameraController.getInstance().onEmoteStopped(localPlayer);
                    if (mc.getConnection() != null) {
                        ModNetworking.sendStopEmote();
                    }
                }
                continue;
            }

            float elapsed = entry.elapsedSeconds(nowNanos);
            EmoteCatalog.DecodedEmoteClip clip = EmoteCatalog.getInstance()
                    .loadClip(entry.emoteId, entry.usingWalkVariant);
            SourceSequence seq = clip != null ? clip.sequence() : null;

            if (EmoteRetargeter.isOneShotFinished(entry.definition, seq, elapsed)) {
                it.remove();
                ClientSourceAudioPlayer.getInstance().stopEmoteAudio(entityId);
                if (isLocal) {
                    EmoteCameraController.getInstance().onEmoteStopped(localPlayer);
                    if (mc.getConnection() != null) {
                        ModNetworking.sendStopEmote();
                    }
                }
                continue;
            }

            tickEntryAudio(entry, player.position(), isLocal, elapsed, volumeMultiplier);
        }

        if (!activeEmotes.containsKey(localId) && EmoteCameraController.getInstance().isActive()) {
            EmoteCameraController.getInstance().onEmoteStopped(localPlayer);
        }

        tickFigureEmoteAudio(mc, volumeMultiplier);
    }

    public boolean isLocalPlayerEmoting() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null && activeEmotes.containsKey(mc.player.getId());
    }

    public @Nullable String getLocalEmoteId() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return null;
        }
        ActiveEmoteEntry entry = activeEmotes.get(mc.player.getId());
        return entry != null ? entry.emoteId : null;
    }

    public boolean isEmoting(@Nullable Player player) {
        return player != null && activeEmotes.containsKey(player.getId());
    }

    public float getFacingYaw(@Nullable Player player) {
        if (player == null) {
            return 0.0f;
        }
        ActiveEmoteEntry entry = activeEmotes.get(player.getId());
        return entry != null ? entry.facingYaw : player.yBodyRot;
    }

    /**
     * Evaluates the full-body emote pose for a Source Engine playermodel, applying {@code 0.18s}
     * smoothstep crossfading and post-retarget {@link JiggleBoneSimulator} physics.
     */
    public ModelPoseResult evaluateSourcePlayerPose(
            Player player,
            LoadedSourceModel model,
            ModelAppearanceConfig config,
            EntityAnimInput animInput,
            @Nullable ModelPoseResult basePose,
            float dtSeconds,
            boolean inShadowPass
    ) {
        ActiveEmoteEntry entry = player != null ? activeEmotes.get(player.getId()) : null;
        if (entry == null || model == null) {
            return basePose != null ? basePose : new ModelPoseResult(new org.joml.Matrix4f[0], new org.joml.Matrix4f[0], Map.of());
        }

        EmoteCatalog.DecodedEmoteClip clip = EmoteCatalog.getInstance()
                .loadClip(entry.emoteId, entry.usingWalkVariant);
        LoadedSourceModel emoteRig = clip != null ? clip.emoteRig() : null;
        SourceSequence emoteSeq = clip != null ? clip.sequence() : null;

        long nowNanos = currentClockNanos();
        float elapsed = entry.elapsedSeconds(nowNanos);
        ModelPoseResult targetPose = EmoteRetargeter.retargetFullBody(
                model,
                config,
                emoteRig,
                emoteSeq,
                elapsed,
                entry.definition
        );

        ModelPoseResult pose = entry.crossfade.resolve(
                basePose,
                targetPose,
                nowNanos,
                inShadowPass,
                (fromPose, toPose, alpha) -> EmoteRetargeter.crossfadePoses(fromPose, toPose, alpha, model)
        );

        if (!inShadowPass
                && !gamePaused
                && dtSeconds > 0.0f
                && animInput != null
                && pose.worldBoneMatrices().length == model.bones().size()
                && pose.skinningMatrices().length == model.bones().size()) {
            jiggleSimulator.simulate(
                    "emote:" + player.getUUID(),
                    model,
                    animInput,
                    dtSeconds,
                    pose.worldBoneMatrices(),
                    pose.skinningMatrices()
            );
        }

        if (!inShadowPass) {
            entry.lastEvaluatedPose = pose;
        }
        return pose;
    }

    /**
     * Evaluates the full 6-DOF vanilla Steve/Alex emote pose for {@code player}, or returns {@code null}
     * if {@code player} is not currently emoting.
     */
    public @Nullable EmoteRetargeter.VanillaEmotePose evaluateVanillaPlayerPose(@Nullable Player player) {
        if (player == null) {
            return null;
        }
        ActiveEmoteEntry entry = activeEmotes.get(player.getId());
        if (entry == null) {
            return null;
        }
        EmoteCatalog.DecodedEmoteClip clip = EmoteCatalog.getInstance()
                .loadClip(entry.emoteId, entry.usingWalkVariant);
        LoadedSourceModel emoteRig = clip != null ? clip.emoteRig() : null;
        SourceSequence emoteSeq = clip != null ? clip.sequence() : null;

        return EmoteRetargeter.computeVanillaPlayerPose(
                emoteRig,
                emoteSeq,
                entry.elapsedSeconds(currentClockNanos()),
                entry.definition
        );
    }

    /**
     * Applies the pause state when the singleplayer game is paused; freezes local emote timers
     * while paused and resumes them seamlessly when the game unpauses.
     */
    public void setGamePaused(boolean paused) {
        setGamePaused(paused, System.nanoTime());
    }

    void setGamePaused(boolean paused, long nowNanos) {
        if (paused == this.gamePaused) {
            return;
        }
        if (paused) {
            this.gamePauseStartNanos = nowNanos;
            this.gamePaused = true;
            ClientSourceAudioPlayer.getInstance().pauseAllEmoteAudio();
            return;
        }

        long pausedDurationNanos = Math.max(0L, nowNanos - this.gamePauseStartNanos);
        this.gamePaused = false;
        this.gamePauseStartNanos = 0L;
        if (pausedDurationNanos > 0L) {
            for (ActiveEmoteEntry entry : activeEmotes.values()) {
                entry.shiftTime(pausedDurationNanos);
            }
        }
        ClientSourceAudioPlayer.getInstance().resumeAllEmoteAudio();
    }

    public boolean isGamePaused() {
        return gamePaused;
    }

    /**
     * Synchronizes pause state with {@link Minecraft#isPaused()} when a live client is present
     * (true only during singleplayer pause) and returns whether the game is currently paused.
     */
    public boolean syncAndGetGamePaused() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                setGamePaused(mc.isPaused());
            }
        } catch (Throwable ignored) {
            // Headless unit test environment
        }
        return gamePaused;
    }

    long currentClockNanos() {
        return currentClockNanos(System.nanoTime());
    }

    long currentClockNanos(long liveNowNanos) {
        return gamePaused ? gamePauseStartNanos : liveNowNanos;
    }

    /**
     * Clears all active emote state, stops all emote audio, resets jiggle simulation, and restores camera.
     */
    public void clearAll() {
        activeEmotes.clear();
        figureAudioEntries.clear();
        syncedGroupAudioEntries.clear();
        jiggleSimulator.clearAll();
        lastTickedGameTime = Long.MIN_VALUE;
        nextSyncedAudioSourceId = -1000;
        gamePaused = false;
        gamePauseStartNanos = 0L;
        ClientSourceAudioPlayer.getInstance().stopAllEmoteAudio();
        Minecraft mc = Minecraft.getInstance();
        EmoteCameraController.getInstance().onEmoteStopped(mc != null ? mc.player : null);
    }

    @SubscribeEvent
    public static void onClientPauseChange(ClientPauseChangeEvent.Post event) {
        INSTANCE.setGamePaused(event.isPaused());
    }

    @SubscribeEvent
    public static void onClientTickPost(ClientTickEvent.Post event) {
        INSTANCE.tick(Minecraft.getInstance());
    }

    @SubscribeEvent
    public static void onMovementInputUpdate(MovementInputUpdateEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || event.getEntity() != mc.player) {
            return;
        }
        LocalPlayer player = mc.player;
        ActiveEmoteEntry entry = INSTANCE.activeEmotes.get(player.getId());
        if (entry == null) {
            return;
        }

        Input input = event.getInput();
        float localElapsed = entry.localElapsedSeconds(INSTANCE.currentClockNanos());
        boolean pastGrace = localElapsed >= MOVE_CANCEL_GRACE_SEC;

        boolean hasMoveKeys = input.up || input.down || input.left || input.right
                || Math.abs(input.forwardImpulse) > 0.05f
                || Math.abs(input.leftImpulse) > 0.05f;

        if (!entry.definition.traversal()) {
            // Stationary emote: cancel on WASD/Jump after 0.25s grace period
            if (pastGrace && (hasMoveKeys || input.jumping)) {
                INSTANCE.stopLocalEmote();
                return;
            }
            input.forwardImpulse = 0.0f;
            input.leftImpulse = 0.0f;
            input.up = false;
            input.down = false;
            input.left = false;
            input.right = false;
            input.jumping = false;
            player.setSprinting(false);
            return;
        }

        // Traversal emote: cancel only on jump after grace period
        if (pastGrace && input.jumping) {
            INSTANCE.stopLocalEmote();
            return;
        }
        input.jumping = false;
        player.setSprinting(false);

        float rawForward = input.forwardImpulse;
        float rawLeft = input.leftImpulse;
        float mag = (float) Math.hypot(rawForward, rawLeft);
        boolean moving = mag > 0.05f;
        entry.usingWalkVariant = entry.definition.hasWalkVariant() && moving;

        if (!moving) {
            input.forwardImpulse = 0.0f;
            input.leftImpulse = 0.0f;
            return;
        }

        // Convert camera-relative input into player-yaw impulse when in 360° orbit camera
        float referenceYaw = EmoteCameraController.getInstance().isOrbitThirdPersonActive()
                ? EmoteCameraController.getInstance().getOrbitYaw()
                : player.getYRot();
        float deltaRad = (float) Math.toRadians(Mth.wrapDegrees(referenceYaw - player.getYRot()));
        float cosD = Mth.cos(deltaRad);
        float sinD = Mth.sin(deltaRad);

        float worldForward = rawForward * cosD + rawLeft * sinD;
        float worldLeft = rawLeft * cosD - rawForward * sinD;

        float scale = Math.min(1.0f, TRAVERSAL_MAX_IMPULSE / mag);
        input.forwardImpulse = worldForward * scale;
        input.leftImpulse = worldLeft * scale;

        // Smoothly steer facingYaw toward actual movement direction
        float refRad = (float) Math.toRadians(referenceYaw);
        float vx = rawLeft * Mth.cos(refRad) - rawForward * Mth.sin(refRad);
        float vz = rawLeft * Mth.sin(refRad) + rawForward * Mth.cos(refRad);
        if (vx * vx + vz * vz > 1.0e-5f) {
            float targetYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-vx, vz)));
            float diff = Mth.wrapDegrees(targetYaw - entry.facingYaw);
            entry.facingYaw = Mth.wrapDegrees(entry.facingYaw + diff * TRAVERSAL_TURN_RATE);
            EmoteCameraController.getInstance().updateLockedFacingYaw(entry.facingYaw);

            long nowMs = System.currentTimeMillis();
            if (nowMs - entry.lastFacingSyncMs >= FACING_SYNC_INTERVAL_MS
                    && Math.abs(Mth.wrapDegrees(entry.facingYaw - entry.lastSentFacingYaw)) >= FACING_SYNC_MIN_DELTA_DEG) {
                entry.lastFacingSyncMs = nowMs;
                entry.lastSentFacingYaw = entry.facingYaw;
                ModNetworking.sendUpdateEmoteFacing(entry.facingYaw);
            }
        }
    }

    @SubscribeEvent
    public static void onInteractionTriggered(InputEvent.InteractionKeyMappingTriggered event) {
        if (!INSTANCE.isLocalPlayerEmoting()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.screen != null) {
            return;
        }
        if (event.isAttack() || event.isUseItem()) {
            INSTANCE.stopLocalEmote();
        }
    }

    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        INSTANCE.clearAll();
        EmoteIconCache.getInstance().invalidate();
    }

    private static void startEntryAudio(
            ActiveEmoteEntry entry,
            @Nullable Vec3 worldPos,
            boolean isLocalPlayer,
            float initialElapsedSeconds
    ) {
        InitialAudioTrack track = resolveInitialAudioTrack(entry.definition, initialElapsedSeconds);
        entry.startSoundAttempted = true;
        if (track == null) {
            return;
        }
        if (track.markExtraFired()) {
            entry.extraSoundFired = true;
        }
        if (track.markLoopStarted()) {
            entry.loopSoundStarted = true;
        }
        float volumeMultiplier = EmotePreferencesStore.getInstance().getEmoteVolume();
        ClientSourceAudioPlayer.getInstance().startEmoteAudio(
                entry.entityId,
                track.path(),
                track.looping(),
                track.seekSeconds(),
                worldPos,
                isLocalPlayer,
                volumeMultiplier,
                1.0f
        );
    }

    private static void tickEntryAudio(
            ActiveEmoteEntry entry,
            Vec3 worldPos,
            boolean isLocalPlayer,
            float elapsedSeconds,
            float volumeMultiplier
    ) {
        EmoteDefinition def = entry.definition;
        if (!def.hasAudio()) {
            return;
        }
        ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
        TickAudioAction action = resolveTickAudioAction(
                def,
                entry.extraSoundFired,
                entry.loopSoundStarted,
                elapsedSeconds,
                audio.isEmoteAudioPlaying(entry.entityId)
        );
        if (action.startPath() != null) {
            entry.extraSoundFired = action.markExtraFired();
            entry.loopSoundStarted = action.markLoopStarted();
            audio.startEmoteAudio(
                    entry.entityId,
                    action.startPath(),
                    action.startLooping(),
                    0.0f,
                    worldPos,
                    isLocalPlayer,
                    volumeMultiplier,
                    1.0f
            );
            return;
        }

        audio.updateEmoteAudio(entry.entityId, worldPos, isLocalPlayer, volumeMultiplier, 1.0f);
    }

    private void tickFigureEmoteAudio(Minecraft mc, float volumeMultiplier) {
        Vec3 listenerPos = (mc.gameRenderer != null
                && mc.gameRenderer.getMainCamera() != null
                && mc.gameRenderer.getMainCamera().isInitialized())
                ? mc.gameRenderer.getMainCamera().getPosition()
                : mc.player.getEyePosition();

        Set<Integer> seenEligibleIds = new HashSet<>();
        Map<SyncedAudioGroupKey, SyncedGroupCandidate> syncedCandidates = new java.util.HashMap<>();
        EmoteCatalog catalog = EmoteCatalog.getInstance();
        ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GModFigureEntity figure)) {
                continue;
            }
            if (figure.isRemoved()
                    || !figure.hasActiveEmote()
                    || figure.isRagdolled()
                    || figure.getAppearance().frozen()) {
                continue;
            }

            EmoteDefinition rawDef = catalog.findById(figure.getEmoteId());
            if (rawDef == null || !rawDef.hasAudio()) {
                continue;
            }

            boolean loop = figure.isEmoteLoop();
            float speed = figure.getEmoteSpeed();
            Vec3 soundPos = figure.position().add(0.0, Math.max(0.5, figure.getBbHeight() * 0.5), 0.0);
            double dist = listenerPos.distanceTo(soundPos);

            if (figure.isEmoteSynced()) {
                SyncedAudioGroupKey key = syncedGroupKey(rawDef.id(), figure.getEmoteStartTick(), loop, speed);
                SyncedGroupCandidate candidate = syncedCandidates.computeIfAbsent(
                        key, k -> new SyncedGroupCandidate(rawDef, speed));
                candidate.consider(dist, soundPos);
                continue;
            }

            int entityId = figure.getId();
            seenEligibleIds.add(entityId);
            int nonce = figure.getEmoteNonce();

            FigureAudioEntry entry = figureAudioEntries.get(entityId);
            if (entry == null
                    || !rawDef.id().equals(entry.emoteId)
                    || entry.emoteNonce != nonce
                    || entry.emoteLoop != loop) {
                audio.stopEmoteAudio(entityId);
                EmoteDefinition effectiveDef = EmoteRetargeter.withLoopOverride(rawDef, loop);
                entry = new FigureAudioEntry(entityId, rawDef.id(), nonce, loop, effectiveDef);
                figureAudioEntries.put(entityId, entry);
            } else if (!entry.oneShotFinished) {
                entry.elapsedSec += 0.05f * speed;
            }

            EmoteCatalog.DecodedEmoteClip clip = catalog.loadClip(rawDef.id(), false);
            SourceSequence seq = clip != null ? clip.sequence() : null;
            if (!entry.emoteLoop && EmoteRetargeter.isOneShotFinished(entry.definition, seq, entry.elapsedSec)) {
                if (!entry.oneShotFinished) {
                    entry.oneShotFinished = true;
                    entry.audioPlaying = false;
                    audio.stopEmoteAudio(entityId);
                }
                continue;
            }

            if (dist > FIGURE_AUDIO_STOP_DIST) {
                if (entry.audioPlaying) {
                    audio.stopEmoteAudio(entityId);
                    entry.audioPlaying = false;
                    if (entry.emoteLoop) {
                        entry.startSoundAttempted = false;
                        entry.extraSoundFired = false;
                        entry.loopSoundStarted = false;
                    }
                }
            } else if (!entry.audioPlaying) {
                if (dist <= FIGURE_AUDIO_START_DIST && (entry.emoteLoop || !entry.startSoundAttempted)) {
                    startFigureEntryAudio(entry, soundPos, volumeMultiplier, speed);
                    entry.audioPlaying = true;
                }
            } else {
                tickFigureEntryAudio(entry, soundPos, volumeMultiplier, speed);
            }
        }

        Iterator<Map.Entry<Integer, FigureAudioEntry>> it = figureAudioEntries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, FigureAudioEntry> mapEntry = it.next();
            if (!seenEligibleIds.contains(mapEntry.getKey())) {
                it.remove();
                audio.stopEmoteAudio(mapEntry.getKey());
            }
        }

        long gameTime = mc.level.getGameTime();
        for (Map.Entry<SyncedAudioGroupKey, SyncedGroupCandidate> mapEntry : syncedCandidates.entrySet()) {
            SyncedAudioGroupKey key = mapEntry.getKey();
            SyncedGroupCandidate cand = mapEntry.getValue();

            SyncedGroupAudioEntry groupEntry = syncedGroupAudioEntries.computeIfAbsent(key, k -> {
                if (nextSyncedAudioSourceId > -1000 || nextSyncedAudioSourceId < -100_000_000) {
                    nextSyncedAudioSourceId = -1000;
                }
                int allocatedKey = nextSyncedAudioSourceId--;
                EmoteDefinition effectiveDef = EmoteRetargeter.withLoopOverride(cand.rawDef, key.loop());
                return new SyncedGroupAudioEntry(allocatedKey, effectiveDef);
            });

            float elapsedSec = GModFigureEntity.computeSyncedEmoteElapsedSeconds(
                    gameTime, key.startTick(), 0.0f, cand.speed);
            EmoteCatalog.DecodedEmoteClip clip = catalog.loadClip(cand.rawDef.id(), false);
            SourceSequence seq = clip != null ? clip.sequence() : null;
            if (!key.loop() && EmoteRetargeter.isOneShotFinished(groupEntry.definition, seq, elapsedSec)) {
                if (!groupEntry.oneShotFinished) {
                    groupEntry.oneShotFinished = true;
                    groupEntry.audioPlaying = false;
                    audio.stopEmoteAudio(groupEntry.sourceKey);
                }
                continue;
            }

            if (cand.nearestDist > FIGURE_AUDIO_STOP_DIST) {
                if (groupEntry.audioPlaying) {
                    audio.stopEmoteAudio(groupEntry.sourceKey);
                    groupEntry.audioPlaying = false;
                    if (key.loop()) {
                        groupEntry.startSoundAttempted = false;
                        groupEntry.extraSoundFired = false;
                        groupEntry.loopSoundStarted = false;
                    }
                }
            } else if (!groupEntry.audioPlaying) {
                if (cand.nearestDist <= FIGURE_AUDIO_START_DIST && (key.loop() || !groupEntry.startSoundAttempted)) {
                    InitialAudioTrack track = resolveInitialAudioTrack(groupEntry.definition, elapsedSec);
                    groupEntry.startSoundAttempted = true;
                    if (track != null) {
                        if (track.markExtraFired()) {
                            groupEntry.extraSoundFired = true;
                        }
                        if (track.markLoopStarted()) {
                            groupEntry.loopSoundStarted = true;
                        }
                        audio.startEmoteAudio(
                                groupEntry.sourceKey,
                                track.path(),
                                track.looping(),
                                track.seekSeconds(),
                                cand.nearestSoundPos,
                                false,
                                volumeMultiplier,
                                cand.speed
                        );
                    }
                    groupEntry.audioPlaying = true;
                }
            } else {
                TickAudioAction action = resolveTickAudioAction(
                        groupEntry.definition,
                        groupEntry.extraSoundFired,
                        groupEntry.loopSoundStarted,
                        elapsedSec,
                        audio.isEmoteAudioPlaying(groupEntry.sourceKey)
                );
                if (action.startPath() != null) {
                    groupEntry.extraSoundFired = action.markExtraFired();
                    groupEntry.loopSoundStarted = action.markLoopStarted();
                    audio.startEmoteAudio(
                            groupEntry.sourceKey,
                            action.startPath(),
                            action.startLooping(),
                            0.0f,
                            cand.nearestSoundPos,
                            false,
                            volumeMultiplier,
                            cand.speed
                    );
                } else {
                    audio.updateEmoteAudio(
                            groupEntry.sourceKey,
                            cand.nearestSoundPos,
                            false,
                            volumeMultiplier,
                            cand.speed
                    );
                }
            }
        }

        Iterator<Map.Entry<SyncedAudioGroupKey, SyncedGroupAudioEntry>> syncedIt =
                syncedGroupAudioEntries.entrySet().iterator();
        while (syncedIt.hasNext()) {
            Map.Entry<SyncedAudioGroupKey, SyncedGroupAudioEntry> mapEntry = syncedIt.next();
            if (!syncedCandidates.containsKey(mapEntry.getKey())) {
                syncedIt.remove();
                audio.stopEmoteAudio(mapEntry.getValue().sourceKey);
            }
        }
    }

    private static void startFigureEntryAudio(
            FigureAudioEntry entry,
            Vec3 soundPos,
            float volumeMultiplier,
            float speed
    ) {
        InitialAudioTrack track = resolveInitialAudioTrack(entry.definition, entry.elapsedSec);
        entry.startSoundAttempted = true;
        if (track == null) {
            return;
        }
        if (track.markExtraFired()) {
            entry.extraSoundFired = true;
        }
        if (track.markLoopStarted()) {
            entry.loopSoundStarted = true;
        }
        // Always pass isLocalPlayer = false so OpenAL downmixes to mono and spatializes in 3D.
        ClientSourceAudioPlayer.getInstance().startEmoteAudio(
                entry.entityId,
                track.path(),
                track.looping(),
                track.seekSeconds(),
                soundPos,
                false,
                volumeMultiplier,
                speed
        );
    }

    private static void tickFigureEntryAudio(
            FigureAudioEntry entry,
            Vec3 soundPos,
            float volumeMultiplier,
            float speed
    ) {
        ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
        TickAudioAction action = resolveTickAudioAction(
                entry.definition,
                entry.extraSoundFired,
                entry.loopSoundStarted,
                entry.elapsedSec,
                audio.isEmoteAudioPlaying(entry.entityId)
        );
        if (action.startPath() != null) {
            entry.extraSoundFired = action.markExtraFired();
            entry.loopSoundStarted = action.markLoopStarted();
            audio.startEmoteAudio(
                    entry.entityId,
                    action.startPath(),
                    action.startLooping(),
                    0.0f,
                    soundPos,
                    false,
                    volumeMultiplier,
                    speed
            );
            return;
        }

        audio.updateEmoteAudio(entry.entityId, soundPos, false, volumeMultiplier, speed);
    }

    private static boolean canPlayerEmote(Player player) {
        return player.isAlive()
                && !player.isRemoved()
                && !player.isSleeping()
                && !player.isPassenger()
                && !player.isSpectator();
    }

    private static @Nullable Vec3 resolveEntityPosition(
            @Nullable Minecraft mc,
            int entityId,
            @Nullable Player fallbackPlayer
    ) {
        if (fallbackPlayer != null) {
            return fallbackPlayer.position();
        }
        if (mc != null && mc.level != null) {
            Entity entity = mc.level.getEntity(entityId);
            if (entity != null) {
                return entity.position();
            }
        }
        return null;
    }
}
