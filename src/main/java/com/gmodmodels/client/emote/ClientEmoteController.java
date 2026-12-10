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
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.Map;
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

    private final Map<Integer, ActiveEmoteEntry> activeEmotes = new ConcurrentHashMap<>();
    private final JiggleBoneSimulator jiggleSimulator = new JiggleBoneSimulator();

    private long lastTickedGameTime = Long.MIN_VALUE;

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

    private static final class ActiveEmoteEntry {
        final int entityId;
        final String emoteId;
        final EmoteDefinition definition;
        final long startTimeNanos;
        final long localAddedTimeNanos;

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
                @Nullable ModelPoseResult initialBlendFrom
        ) {
            long now = System.nanoTime();
            long elapsedNanos = (long) (Math.max(0.0f, Float.isFinite(initialElapsedSeconds) ? initialElapsedSeconds : 0.0f) * 1.0e9);
            this.entityId = entityId;
            this.emoteId = definition.id();
            this.definition = definition;
            this.startTimeNanos = now - elapsedNanos;
            this.localAddedTimeNanos = now;
            this.facingYaw = Float.isFinite(facingYaw) ? Mth.wrapDegrees(facingYaw) : 0.0f;
            this.lastSentFacingYaw = this.facingYaw;
            this.crossfade = new CrossfadeTracker(initialBlendFrom, now);
        }

        float elapsedSeconds() {
            return Math.max(0.0f, (System.nanoTime() - startTimeNanos) * 1.0e-9f);
        }

        float localElapsedSeconds() {
            return Math.max(0.0f, (System.nanoTime() - localAddedTimeNanos) * 1.0e-9f);
        }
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

        ActiveEmoteEntry entry = new ActiveEmoteEntry(entityId, def, facingYaw, 0.0f, previousPose);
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
        ActiveEmoteEntry entry = new ActiveEmoteEntry(entityId, def, safeYaw, safeElapsed, previousPose);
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
            if (!activeEmotes.isEmpty() || EmoteCameraController.getInstance().isActive()) {
                clearAll();
            }
            return;
        }

        long gameTime = mc.level.getGameTime();
        if (gameTime == lastTickedGameTime) {
            return;
        }
        lastTickedGameTime = gameTime;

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

            float elapsed = entry.elapsedSeconds();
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

        float elapsed = entry.elapsedSeconds();
        ModelPoseResult targetPose = EmoteRetargeter.retargetFullBody(
                model,
                config,
                emoteRig,
                emoteSeq,
                elapsed,
                entry.definition
        );

        long nowNanos = System.nanoTime();
        ModelPoseResult pose = entry.crossfade.resolve(
                basePose,
                targetPose,
                nowNanos,
                inShadowPass,
                (fromPose, toPose, alpha) -> EmoteRetargeter.crossfadePoses(fromPose, toPose, alpha, model)
        );

        if (!inShadowPass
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
                entry.elapsedSeconds(),
                entry.definition
        );
    }

    /**
     * Clears all active emote state, stops all emote audio, resets jiggle simulation, and restores camera.
     */
    public void clearAll() {
        activeEmotes.clear();
        jiggleSimulator.clearAll();
        lastTickedGameTime = Long.MIN_VALUE;
        ClientSourceAudioPlayer.getInstance().stopAllEmoteAudio();
        Minecraft mc = Minecraft.getInstance();
        EmoteCameraController.getInstance().onEmoteStopped(mc != null ? mc.player : null);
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
        float localElapsed = entry.localElapsedSeconds();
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
        EmoteDefinition def = entry.definition;
        if (!def.hasAudio()) {
            return;
        }

        float volumeMultiplier = EmotePreferencesStore.getInstance().getEmoteVolume();
        ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
        String startPath = def.soundStartPath();
        String loopPath = def.soundLoopPath();
        String extraPath = def.soundStartExtraPath();
        float extraDelay = def.soundStartExtraDelaySec();

        entry.startSoundAttempted = true;

        // Case 1: Single looping track (start == loop and looping)
        if (!startPath.isEmpty() && startPath.equals(loopPath) && def.looping()) {
            entry.loopSoundStarted = true;
            audio.startEmoteAudio(entry.entityId, startPath, true, initialElapsedSeconds, worldPos, isLocalPlayer, volumeMultiplier);
            return;
        }

        // Case 2: Late joiner past intro/extra delay when loop track exists
        if (!loopPath.isEmpty() && def.looping()) {
            float loopSwitchSec = extraDelay > 0.0f ? extraDelay : def.introTimeSec();
            if (loopSwitchSec > 0.0f && initialElapsedSeconds >= loopSwitchSec) {
                entry.extraSoundFired = true;
                entry.loopSoundStarted = true;
                float loopSeek = Math.max(0.0f, initialElapsedSeconds - loopSwitchSec);
                audio.startEmoteAudio(entry.entityId, loopPath, true, loopSeek, worldPos, isLocalPlayer, volumeMultiplier);
                return;
            }
        }

        // Case 3: Start track (intro or one-shot)
        if (!startPath.isEmpty()) {
            audio.startEmoteAudio(entry.entityId, startPath, false, initialElapsedSeconds, worldPos, isLocalPlayer, volumeMultiplier);
            return;
        }

        // Case 4: Only loop track specified
        if (!loopPath.isEmpty()) {
            entry.loopSoundStarted = true;
            audio.startEmoteAudio(entry.entityId, loopPath, def.looping(), initialElapsedSeconds, worldPos, isLocalPlayer, volumeMultiplier);
            return;
        }

        // Case 5: Only extra sound with zero delay
        if (!extraPath.isEmpty() && extraDelay <= 0.0f) {
            entry.extraSoundFired = true;
            audio.startEmoteAudio(entry.entityId, extraPath, def.looping(), initialElapsedSeconds, worldPos, isLocalPlayer, volumeMultiplier);
        }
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

        String extraPath = def.soundStartExtraPath();
        float extraDelay = def.soundStartExtraDelaySec();
        if (!entry.extraSoundFired && !extraPath.isEmpty() && elapsedSeconds >= extraDelay) {
            entry.extraSoundFired = true;
            boolean extraIsLoop = def.looping()
                    && (extraPath.equals(def.soundLoopPath()) || def.soundLoopPath().isEmpty());
            if (extraIsLoop) {
                entry.loopSoundStarted = true;
            }
            audio.startEmoteAudio(entry.entityId, extraPath, extraIsLoop, 0.0f, worldPos, isLocalPlayer, volumeMultiplier);
            return;
        }

        String loopPath = def.soundLoopPath();
        if (!entry.loopSoundStarted && !loopPath.isEmpty() && def.looping()) {
            if (!audio.isEmoteAudioPlaying(entry.entityId)) {
                entry.loopSoundStarted = true;
                audio.startEmoteAudio(entry.entityId, loopPath, true, 0.0f, worldPos, isLocalPlayer, volumeMultiplier);
                return;
            }
        }

        audio.updateEmoteAudio(entry.entityId, worldPos, isLocalPlayer, volumeMultiplier);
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
