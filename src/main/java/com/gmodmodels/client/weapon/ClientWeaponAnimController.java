package com.gmodmodels.client.weapon;

import com.gmodmodels.animation.WeaponAnimPlaybackState;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.client.render.IrisCompat;
import com.gmodmodels.client.sound.ClientSourceAudioPlayer;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.weapon.TfaSwepData;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.source.model.LoadedSourceModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side controller managing per-{@code (player, hand)} {@link WeaponAnimPlaybackState}
 * instances, hotbar/model-switch auto-draw detection, network animation sync deduplication,
 * and Source VFS sound event dispatch.
 */
public final class ClientWeaponAnimController {
    private static final ClientWeaponAnimController INSTANCE = new ClientWeaponAnimController();

    private static final float MAX_DT_SECONDS = 0.05f;
    private static final long FRAME_COHERENCE_NANOS = 2_000_000L; // 2ms multi-pass guard
    private static final long LOCAL_DEDUP_WINDOW_NANOS = 120_000_000L; // 120ms
    private static final double AUDIBLE_RANGE_SQR = 256.0; // 16 blocks
    private static final int MAX_TRACKED_HANDS = 128;

    private final Map<HandKey, HandEntry> entries = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerTickState> playerTickStates = new ConcurrentHashMap<>();

    /**
     * Frame-coherent evaluated weapon pose in Source bone space shared across 1st-person, 3rd-person
     * arm retargeting, 3rd-person weapon attachment, vanilla arm pose hooks, and shadow passes.
     */
    public record WeaponFramePose(
            LoadedSourceModel model,
            WeaponAnimPlaybackState.SourcePose sourcePose,
            WeaponAnimSlot slot,
            @Nullable String sequenceName
    ) {
    }

    private ClientWeaponAnimController() {
    }

    public static ClientWeaponAnimController getInstance() {
        return INSTANCE;
    }

    /**
     * Handles an S2C {@code WeaponAnimSyncPayload} for any player (local or remote).
     */
    public void onAnimSync(int entityId, InteractionHand hand, WeaponAnimSlot slot, String explicitSequence) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        Entity entity = mc.level.getEntity(entityId);
        if (!(entity instanceof Player player)) {
            return;
        }
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        WeaponAnimSlot safeSlot = slot != null ? slot : WeaponAnimSlot.CUSTOM;
        String safeExplicit = explicitSequence != null ? explicitSequence.trim() : "";

        // Suppress echoing back our own local trigger within the dedup window while always
        // honoring remote players and distinct explicit CUSTOM sequences.
        if (player == mc.player) {
            HandEntry existing = entries.get(new HandKey(player.getUUID(), safeHand));
            if (existing != null) {
                long elapsed = System.nanoTime() - existing.lastLocalTriggerNanos;
                if (elapsed >= 0L && elapsed < LOCAL_DEDUP_WINDOW_NANOS
                        && existing.lastLocalTriggerSlot == safeSlot
                        && (safeSlot != WeaponAnimSlot.CUSTOM
                        || safeExplicit.equalsIgnoreCase(existing.lastLocalTriggerSeq))) {
                    return;
                }
            }
        }

        triggerActionInternal(player, safeHand, safeSlot, safeExplicit, false);
    }

    /**
     * Immediately triggers a weapon animation and corresponding Lua action sound on the local client.
     */
    public void triggerLocalAction(Player player, InteractionHand hand, WeaponAnimSlot slot, String explicitSequence) {
        if (player == null) {
            return;
        }
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        WeaponAnimSlot safeSlot = slot != null ? slot : WeaponAnimSlot.CUSTOM;
        String safeExplicit = explicitSequence != null ? explicitSequence.trim() : "";
        triggerActionInternal(player, safeHand, safeSlot, safeExplicit, true);
    }

    /**
     * Cycles through ALL sequences on the player's currently held configured weapon model,
     * plays any initial sound for that sequence, and returns the activated sequence name
     * (or {@code null} if not holding a configured weapon).
     */
    public @Nullable String cycleLocalSequence(Player player, InteractionHand hand) {
        if (player == null) {
            return null;
        }
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        ItemStack stack = player.getItemInHand(safeHand);
        if (!(stack.getItem() instanceof GModWeaponItem)) {
            return null;
        }
        GModWeaponConfig config = GModWeaponItem.getConfig(stack);
        if (!config.isConfigured()) {
            return null;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return null;
        }
        LoadedSourceModel model = manager.getOrLoad(config.modelId());
        if (model == null || model.sequences().isEmpty()) {
            return null;
        }
        SourceModelMetadata metadata = manager.getMetadata(model.modelId());

        HandEntry entry = getOrCreateEntry(player.getUUID(), safeHand);
        entry.state.bind(model, metadata, resolveTfaData(manager, model.modelId(), config.worldModelId()));
        entry.lastModelId = model.modelId();
        entry.lastWorldModelId = safeWmId(config.worldModelId());
        if (safeHand == InteractionHand.MAIN_HAND) {
            entry.lastSelectedSlot = player.getInventory().selected;
        }

        String triggered = entry.state.cycleNextSequence();
        if (triggered == null || triggered.isBlank()) {
            return null;
        }

        entry.lastLocalTriggerSlot = WeaponAnimSlot.CUSTOM;
        entry.lastLocalTriggerSeq = triggered;
        entry.lastLocalTriggerNanos = System.nanoTime();
        entry.cachedFramePose = null;

        // Advance with dt=0 so t=0 MDL sound events fire immediately without double-firing next frame
        List<SourceSequenceEvent> initialEvents = entry.state.advance(
                model,
                metadata,
                0.0f,
                false,
                player.isSprinting(),
                player.isCrouching(),
                player.onGround(),
                GModWeaponItem.isWeaponBlocking(player)
        );
        boolean playedSound = false;
        boolean isLocalPlayer = isLocalMinecraftPlayer(player);
        if (isAudibleToLocalPlayer(player)) {
            ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
            Vec3 soundPos = player.getEyePosition();
            for (SourceSequenceEvent ev : initialEvents) {
                if (ev.isSoundEvent() && audio.playEventSound(
                        manager, model.modelId(), config.worldModelId(), ev, soundPos, isLocalPlayer)) {
                    playedSound = true;
                }
            }
            if (!playedSound) {
                WeaponAnimSlot seqSlot = entry.state.animationMap().slotOf(triggered);
                audio.playLuaActionSound(manager, model.modelId(), config.worldModelId(), seqSlot, soundPos, isLocalPlayer);
            }
        }
        return triggered;
    }

    /**
     * Returns the currently playing sequence name for the player's hand, or {@code null} if none.
     */
    public @Nullable String getCurrentSequence(Player player, InteractionHand hand) {
        if (player == null) {
            return null;
        }
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        HandEntry entry = entries.get(new HandKey(player.getUUID(), safeHand));
        if (entry == null) {
            return null;
        }
        String seq = entry.state.currentSequence();
        return (seq == null || seq.isBlank()) ? null : seq;
    }

    /**
     * Frame-coherently advances animation timing (once per frame per {@code (player, hand)}),
     * dispatches positional MDL sound events, and returns the evaluated Source-space {@link WeaponFramePose}.
     *
     * <p>During shadow passes or repeated queries within 2ms for the same model, returns the cached
     * {@link WeaponFramePose} without re-advancing {@code dt} or re-firing sound events.
     */
    public @Nullable WeaponFramePose advanceAndGetSourcePose(
            Player player,
            InteractionHand hand,
            LoadedSourceModel model,
            GModWeaponConfig config,
            boolean inShadowPass
    ) {
        if (player == null || model == null || config == null) {
            return null;
        }
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        ISourceModelManager manager = SourceModelRegistry.get();
        SourceModelMetadata metadata = manager != null ? manager.getMetadata(model.modelId()) : null;

        HandEntry entry = getOrCreateEntry(player.getUUID(), safeHand);
        entry.state.bind(model, metadata, resolveTfaData(manager, model.modelId(), config.worldModelId()));

        boolean shadowPass = inShadowPass || IrisCompat.isRenderingShadowPass();
        boolean isLocal = isLocalMinecraftPlayer(player);
        int currentSlotIndex = (isLocal && safeHand == InteractionHand.MAIN_HAND)
                ? player.getInventory().selected
                : -2;
        String currentWm = safeWmId(config.worldModelId());
        boolean sameModel = model.modelId().equals(entry.lastModelId) && currentWm.equals(entry.lastWorldModelId);
        boolean slotSwitched = isLocal
                && safeHand == InteractionHand.MAIN_HAND
                && entry.lastSelectedSlot != currentSlotIndex;

        if (shadowPass) {
            if (sameModel && entry.cachedFramePose != null) {
                return entry.cachedFramePose;
            }
            WeaponAnimPlaybackState.SourcePose lazyPose = entry.state.evaluateSourcePose(model);
            return lazyPose != null
                    ? new WeaponFramePose(model, lazyPose, lazyPose.slot(), lazyPose.sequenceName())
                    : null;
        }

        long now = System.nanoTime();
        boolean withinFrameWindow = entry.lastFrameNanos != 0L
                && (now - entry.lastFrameNanos) >= 0L
                && (now - entry.lastFrameNanos) < FRAME_COHERENCE_NANOS;
        if (withinFrameWindow && sameModel && !slotSwitched && entry.cachedFramePose != null) {
            return entry.cachedFramePose;
        }

        if (!sameModel || slotSwitched) {
            entry.lastModelId = model.modelId();
            entry.lastWorldModelId = currentWm;
            if (isLocal && safeHand == InteractionHand.MAIN_HAND) {
                entry.lastSelectedSlot = currentSlotIndex;
            }
            entry.state.triggerDraw(player.isCrouching());
        }

        float dt = 0.0f;
        if (entry.lastFrameNanos != 0L) {
            float rawDt = (now - entry.lastFrameNanos) * 1.0e-9f;
            if (Float.isFinite(rawDt) && rawDt > 0.0f) {
                dt = Math.min(rawDt, MAX_DT_SECONDS);
            }
        }
        entry.lastFrameNanos = now;

        PlayerTickState tickState = getOrCreateTickState(player.getUUID());
        updateTickPosition(tickState, player);
        boolean hasLastPos = tickState.hasPrevTickPos;
        double lastX = tickState.prevTickX;
        double lastY = tickState.prevTickY;
        double lastZ = tickState.prevTickZ;

        boolean moving = player.walkAnimation.speed() > 0.05f
                || (hasLastPos && Math.hypot(player.getX() - lastX, player.getZ() - lastZ) > 0.01)
                || player.getDeltaMovement().horizontalDistanceSqr() > 1.0e-4;
        boolean sprinting = player.isSprinting();
        boolean crouching = player.isCrouching();
        boolean onGround = player.onGround()
                && !(hasLastPos && (player.getY() - lastY) > 0.08 && !player.onClimbable() && !player.isInWater());
        boolean blocking = GModWeaponItem.isWeaponBlocking(player);

        List<SourceSequenceEvent> fired = entry.state.advance(
                model,
                metadata,
                dt,
                moving,
                sprinting,
                crouching,
                onGround,
                blocking
        );
        if (!fired.isEmpty() && manager != null && isAudibleToLocalPlayer(player)) {
            ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
            Vec3 soundPos = player.getEyePosition();
            for (SourceSequenceEvent ev : fired) {
                if (ev.isSoundEvent()) {
                    audio.playEventSound(manager, model.modelId(), config.worldModelId(), ev, soundPos, isLocal);
                }
            }
        }

        WeaponAnimPlaybackState.SourcePose sourcePose = entry.state.evaluateSourcePose(model);
        if (sourcePose == null) {
            entry.cachedFramePose = null;
            return null;
        }
        WeaponFramePose framePose = new WeaponFramePose(
                model,
                sourcePose,
                sourcePose.slot(),
                sourcePose.sequenceName()
        );
        entry.cachedFramePose = framePose;
        return framePose;
    }

    /**
     * Returns the cached {@link WeaponFramePose} for {@code (player, hand)} matching {@code expectedModelId},
     * or lazily evaluates the current Source pose without advancing {@code dt} or firing sounds.
     */
    public @Nullable WeaponFramePose getCachedSourcePose(
            Player player,
            InteractionHand hand,
            @Nullable String expectedModelId
    ) {
        if (player == null) {
            return null;
        }
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        HandEntry entry = entries.get(new HandKey(player.getUUID(), safeHand));
        if (entry != null && entry.cachedFramePose != null) {
            if (expectedModelId == null || expectedModelId.isBlank()
                    || expectedModelId.equals(entry.cachedFramePose.model().modelId())) {
                return entry.cachedFramePose;
            }
        }

        String resolvedModelId = expectedModelId;
        String resolvedWorldId = null;
        ItemStack held = player.getItemInHand(safeHand);
        if (held.getItem() instanceof GModWeaponItem) {
            GModWeaponConfig heldCfg = GModWeaponItem.getConfig(held);
            if (heldCfg.isConfigured()) {
                if (resolvedModelId == null || resolvedModelId.isBlank()) {
                    resolvedModelId = heldCfg.modelId();
                }
                resolvedWorldId = heldCfg.worldModelId();
            }
        }
        if (resolvedModelId == null || resolvedModelId.isBlank()) {
            return null;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return null;
        }
        LoadedSourceModel model = manager.getOrLoad(resolvedModelId);
        if (model == null) {
            return null;
        }
        SourceModelMetadata metadata = manager.getMetadata(model.modelId());
        HandEntry resolvedEntry = getOrCreateEntry(player.getUUID(), safeHand);
        resolvedEntry.state.bind(model, metadata, resolveTfaData(manager, model.modelId(), resolvedWorldId));
        WeaponAnimPlaybackState.SourcePose sourcePose = resolvedEntry.state.evaluateSourcePose(model);
        if (sourcePose == null) {
            return null;
        }
        return new WeaponFramePose(model, sourcePose, sourcePose.slot(), sourcePose.sequenceName());
    }

    /**
     * Advances animation timing, fires any elapsed MDL sound events, and evaluates the skeletal pose
     * for rendering in either first-person viewmodel space or third-person world space.
     *
     * <p>Shares the exact frame-coherent timeline and cache with {@link #advanceAndGetSourcePose}.
     */
    public ModelPoseResult advanceAndEvaluate(
            Player player,
            InteractionHand hand,
            LoadedSourceModel model,
            GModWeaponConfig config,
            boolean viewmodelBasis
    ) {
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        boolean inShadowPass = IrisCompat.isRenderingShadowPass();
        advanceAndGetSourcePose(player, safeHand, model, config, inShadowPass);
        HandEntry entry = getOrCreateEntry(player.getUUID(), safeHand);
        float scale = viewmodelBasis ? config.viewmodelScale() : config.worldmodelScale();
        return entry.state.evaluatePose(model, scale, viewmodelBasis);
    }

    /**
     * Per-tick multiplayer synchronization and equip/unequip tracker for all players in {@code level}.
     *
     * <p>Called once per {@code ClientTickEvent.Post}:
     * <ul>
     *     <li>Detects weapon equip/unequip/model changes for both local and remote players in both hands.</li>
     *     <li>Sends C2S {@code DRAW}/{@code CROUCH_DRAW} on local hotbar slot switch to a configured weapon
     *         (including swapping between two identical weapons).</li>
     *     <li>Sends C2S {@code JUMP}/{@code CROUCH_JUMP} on local jump rising edge.</li>
     *     <li>Evicts tracked entries for players who have left the level.</li>
     * </ul>
     */
    public void tickLevelPlayers(@Nullable ClientLevel level) {
        if (level == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player localPlayer = mc != null ? mc.player : null;
        boolean canSendNetwork = mc != null && mc.getConnection() != null;
        ISourceModelManager manager = SourceModelRegistry.get();

        Set<UUID> presentPlayers = new HashSet<>();
        for (Player player : level.players()) {
            if (player == null) {
                continue;
            }
            UUID uuid = player.getUUID();
            presentPlayers.add(uuid);
            boolean isLocal = (player == localPlayer);

            PlayerTickState tickState = getOrCreateTickState(uuid);
            updateTickPosition(tickState, player);
            boolean onGround = player.onGround();
            double deltaY = tickState.hasPrevTickPos ? (player.getY() - tickState.prevTickY) : 0.0;
            boolean localJumpEdge = isLocal
                    && tickState.hasGroundHistory
                    && tickState.wasOnGround
                    && !onGround
                    && deltaY > 0.1
                    && !player.onClimbable()
                    && !player.isInWater();
            tickState.wasOnGround = onGround;
            tickState.hasGroundHistory = true;

            for (InteractionHand hand : InteractionHand.values()) {
                ItemStack stack = player.getItemInHand(hand);
                GModWeaponConfig config = (stack.getItem() instanceof GModWeaponItem)
                        ? GModWeaponItem.getConfig(stack)
                        : GModWeaponConfig.DEFAULT;
                if (!config.isConfigured()) {
                    notifyNonWeaponHand(player, hand);
                    continue;
                }

                String modelId = config.modelId();
                String worldModelId = safeWmId(config.worldModelId());
                HandEntry entry = getOrCreateEntry(uuid, hand);
                if (isLocal) {
                    int currentSlot = (hand == InteractionHand.MAIN_HAND) ? player.getInventory().selected : -2;
                    boolean modelChanged = !modelId.equals(entry.lastModelId)
                            || !worldModelId.equals(entry.lastWorldModelId);
                    boolean slotSwitched = (hand == InteractionHand.MAIN_HAND) && entry.lastSelectedSlot != currentSlot;
                    if (modelChanged || slotSwitched) {
                        entry.lastModelId = modelId;
                        entry.lastWorldModelId = worldModelId;
                        if (hand == InteractionHand.MAIN_HAND) {
                            entry.lastSelectedSlot = currentSlot;
                        }
                        entry.cachedFramePose = null;
                        if (manager != null) {
                            LoadedSourceModel model = manager.getOrLoad(modelId);
                            if (model != null) {
                                SourceModelMetadata meta = manager.getMetadata(model.modelId());
                                entry.state.bind(model, meta, resolveTfaData(manager, model.modelId(), worldModelId));
                                entry.state.triggerDraw(player.isCrouching());
                                List<SourceSequenceEvent> drawEvents = entry.state.advance(
                                        model, meta, 0.0f, false,
                                        player.isSprinting(), player.isCrouching(), player.onGround(),
                                        GModWeaponItem.isWeaponBlocking(player)
                                );
                                boolean playedDrawSound = false;
                                if (isAudibleToLocalPlayer(player)) {
                                    ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
                                    Vec3 soundPos = player.getEyePosition();
                                    for (SourceSequenceEvent ev : drawEvents) {
                                        if (ev.isSoundEvent() && audio.playEventSound(
                                                manager, model.modelId(), worldModelId, ev, soundPos, true)) {
                                            playedDrawSound = true;
                                        }
                                    }
                                    if (!playedDrawSound) {
                                        WeaponAnimSlot drawSlot = player.isCrouching()
                                                ? WeaponAnimSlot.CROUCH_DRAW
                                                : WeaponAnimSlot.DRAW;
                                        audio.playLuaActionSound(manager, model.modelId(), worldModelId, drawSlot, soundPos, true);
                                    }
                                }
                            }
                        }
                    }

                    boolean needsDrawSync = !modelId.equals(entry.lastSyncedModelId)
                            || !worldModelId.equals(entry.lastSyncedWorldModelId)
                            || (hand == InteractionHand.MAIN_HAND && entry.lastSyncedSelectedSlot != currentSlot);
                    if (needsDrawSync) {
                        entry.lastSyncedModelId = modelId;
                        entry.lastSyncedWorldModelId = worldModelId;
                        if (hand == InteractionHand.MAIN_HAND) {
                            entry.lastSyncedSelectedSlot = currentSlot;
                        }
                        if (hand == InteractionHand.MAIN_HAND && canSendNetwork) {
                            WeaponAnimSlot drawSlot = player.isCrouching()
                                    ? WeaponAnimSlot.CROUCH_DRAW
                                    : WeaponAnimSlot.DRAW;
                            entry.lastLocalTriggerSlot = drawSlot;
                            entry.lastLocalTriggerSeq = "";
                            entry.lastLocalTriggerNanos = System.nanoTime();
                            ModNetworking.sendWeaponAction(InteractionHand.MAIN_HAND, drawSlot, "", false);
                        }
                    }

                    if (localJumpEdge && !GModWeaponItem.isWeaponBlocking(player) && !entry.state.isOneShotActive()) {
                        WeaponAnimSlot jumpSlot = player.isCrouching()
                                ? WeaponAnimSlot.CROUCH_JUMP
                                : WeaponAnimSlot.JUMP;
                        entry.lastLocalTriggerSlot = jumpSlot;
                        entry.lastLocalTriggerSeq = "";
                        entry.lastLocalTriggerNanos = System.nanoTime();
                        if (canSendNetwork) {
                            ModNetworking.sendWeaponAction(hand, jumpSlot, "", false);
                        }
                    }
                } else {
                    if (!modelId.equals(entry.lastModelId) || !worldModelId.equals(entry.lastWorldModelId)) {
                        entry.lastModelId = modelId;
                        entry.lastWorldModelId = worldModelId;
                        entry.cachedFramePose = null;
                        if (manager != null) {
                            LoadedSourceModel model = manager.getOrLoad(modelId);
                            if (model != null) {
                                entry.state.bind(model, manager.getMetadata(model.modelId()),
                                        resolveTfaData(manager, model.modelId(), worldModelId));
                                entry.state.triggerDraw(player.isCrouching());
                            }
                        }
                    }
                }
            }
        }

        entries.keySet().removeIf(key -> !presentPlayers.contains(key.playerUuid()));
        playerTickStates.keySet().removeIf(uuid -> !presentPlayers.contains(uuid));
    }

    /**
     * Marks a hand as no longer holding a configured weapon so re-equipping the same hotbar slot
     * cleanly triggers {@code triggerDraw} again.
     */
    public void notifyNonWeaponHand(@Nullable Player player, @Nullable InteractionHand hand) {
        if (player == null || hand == null) {
            return;
        }
        HandEntry entry = entries.get(new HandKey(player.getUUID(), hand));
        if (entry != null) {
            entry.lastModelId = "";
            entry.lastWorldModelId = "";
            entry.lastSelectedSlot = -1;
            entry.lastSyncedModelId = "";
            entry.lastSyncedWorldModelId = "";
            entry.lastSyncedSelectedSlot = -1;
            entry.lastFrameNanos = 0L;
            entry.cachedFramePose = null;
        }
    }

    /**
     * Marks an arm rendering empty in first-person as not holding a weapon so re-equipping triggers draw.
     */
    public void notifyEmptyArm(@Nullable Player player, @Nullable HumanoidArm arm) {
        if (player == null || arm == null) {
            return;
        }
        InteractionHand hand = (arm == player.getMainArm())
                ? InteractionHand.MAIN_HAND
                : InteractionHand.OFF_HAND;
        notifyNonWeaponHand(player, hand);
    }

    /**
     * Clears all tracked per-player weapon animation states.
     */
    public void clearAll() {
        entries.clear();
        playerTickStates.clear();
    }

    private void triggerActionInternal(
            Player player,
            InteractionHand hand,
            WeaponAnimSlot slot,
            String explicitSequence,
            boolean isLocal
    ) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(stack.getItem() instanceof GModWeaponItem)) {
            return;
        }
        GModWeaponConfig config = GModWeaponItem.getConfig(stack);
        if (!config.isConfigured()) {
            return;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return;
        }
        LoadedSourceModel model = manager.getOrLoad(config.modelId());
        if (model == null) {
            return;
        }
        SourceModelMetadata metadata = manager.getMetadata(model.modelId());

        HandEntry entry = getOrCreateEntry(player.getUUID(), hand);
        entry.state.bind(model, metadata, resolveTfaData(manager, model.modelId(), config.worldModelId()));
        entry.lastModelId = model.modelId();
        entry.lastWorldModelId = safeWmId(config.worldModelId());
        boolean isLocalPlayer = isLocal || isLocalMinecraftPlayer(player);
        if (isLocalPlayer && hand == InteractionHand.MAIN_HAND) {
            entry.lastSelectedSlot = player.getInventory().selected;
        }
        if (isLocal) {
            entry.lastLocalTriggerSlot = slot;
            entry.lastLocalTriggerSeq = explicitSequence;
            entry.lastLocalTriggerNanos = System.nanoTime();
        }
        entry.cachedFramePose = null;

        WeaponAnimSlot effectiveSlot = slot;
        if (!explicitSequence.isBlank()) {
            if (entry.state.playSequence(explicitSequence)) {
                effectiveSlot = entry.state.animationMap().slotOf(entry.state.currentSequence());
            }
        } else {
            switch (slot) {
                case DRAW -> entry.state.triggerDraw(false);
                case CROUCH_DRAW -> entry.state.triggerDraw(true);
                case HOLSTER -> entry.state.triggerHolster();
                case JUMP -> entry.state.triggerJump(false);
                case CROUCH_JUMP -> entry.state.triggerJump(true);
                case PRIMARY_ATTACK -> entry.state.triggerPrimaryAttack(player.isCrouching());
                case CROUCH_ATTACK -> entry.state.triggerPrimaryAttack(true);
                case PRIMARY_HIT -> entry.state.triggerPrimaryHit();
                case SECONDARY_ATTACK -> entry.state.triggerSecondaryAttack();
                case LUNGE_START -> entry.state.triggerLungeStart();
                case LUNGE -> entry.state.triggerLunge();
                case BLOCK_HIT -> entry.state.triggerBlockHit();
                case RELOAD -> {
                    if (!entry.state.triggerReload()) {
                        entry.state.triggerInspect();
                    }
                }
                case INSPECT -> {
                    if (!entry.state.triggerInspect()) {
                        entry.state.triggerDraw(player.isCrouching());
                    }
                }
                case CUSTOM -> {
                    // Blank explicit sequence on CUSTOM is a no-op
                }
                default -> {
                    String seq = entry.state.animationMap().firstOf(slot);
                    if (seq != null) {
                        entry.state.playSequence(seq);
                    }
                }
            }
        }

        if (isAudibleToLocalPlayer(player)) {
            ClientSourceAudioPlayer audio = ClientSourceAudioPlayer.getInstance();
            Vec3 soundPos = player.getEyePosition();
            boolean played = audio.playLuaActionSound(
                    manager, model.modelId(), config.worldModelId(), effectiveSlot, soundPos, isLocalPlayer);
            if (!played && effectiveSlot == WeaponAnimSlot.PRIMARY_HIT) {
                audio.playLuaActionSound(
                        manager, model.modelId(), config.worldModelId(), WeaponAnimSlot.PRIMARY_ATTACK, soundPos, isLocalPlayer);
            }
        }
    }

    private HandEntry getOrCreateEntry(UUID playerUuid, InteractionHand hand) {
        if (entries.size() >= MAX_TRACKED_HANDS) {
            entries.clear();
        }
        return entries.computeIfAbsent(new HandKey(playerUuid, hand), k -> new HandEntry());
    }

    private PlayerTickState getOrCreateTickState(UUID playerUuid) {
        if (playerTickStates.size() >= MAX_TRACKED_HANDS) {
            playerTickStates.clear();
        }
        return playerTickStates.computeIfAbsent(playerUuid, k -> new PlayerTickState());
    }

    private static void updateTickPosition(PlayerTickState tickState, Player player) {
        int tick = player.tickCount;
        if (!tickState.hasTickPos) {
            tickState.prevTickX = player.xo;
            tickState.prevTickY = player.yo;
            tickState.prevTickZ = player.zo;
            tickState.hasPrevTickPos = true;
            tickState.tickX = player.getX();
            tickState.tickY = player.getY();
            tickState.tickZ = player.getZ();
            tickState.hasTickPos = true;
            tickState.lastPosTickCount = tick;
        } else if (tick != tickState.lastPosTickCount) {
            tickState.prevTickX = tickState.tickX;
            tickState.prevTickY = tickState.tickY;
            tickState.prevTickZ = tickState.tickZ;
            tickState.hasPrevTickPos = true;
            tickState.tickX = player.getX();
            tickState.tickY = player.getY();
            tickState.tickZ = player.getZ();
            tickState.lastPosTickCount = tick;
        }
    }

    private static boolean isLocalMinecraftPlayer(Player player) {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && player == mc.player;
    }

    private static boolean isAudibleToLocalPlayer(Player sourcePlayer) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return true;
        }
        if (sourcePlayer == mc.player) {
            return true;
        }
        Vec3 listenerPos = (mc.gameRenderer != null
                && mc.gameRenderer.getMainCamera() != null
                && mc.gameRenderer.getMainCamera().isInitialized())
                ? mc.gameRenderer.getMainCamera().getPosition()
                : mc.player.getEyePosition();
        return sourcePlayer.getEyePosition().distanceToSqr(listenerPos) <= AUDIBLE_RANGE_SQR;
    }

    private static TfaSwepData resolveTfaData(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String worldModelId
    ) {
        if (manager == null || modelId == null || modelId.isBlank()) {
            return TfaSwepData.EMPTY;
        }
        WeaponLuaHints hints = manager.getWeaponLuaHints(modelId, worldModelId);
        return hints != null ? hints.tfa() : TfaSwepData.EMPTY;
    }

    private static String safeWmId(@Nullable String worldModelId) {
        return worldModelId != null ? worldModelId.trim() : "";
    }

    private record HandKey(UUID playerUuid, InteractionHand hand) {
    }

    private static final class PlayerTickState {
        double prevTickX;
        double prevTickY;
        double prevTickZ;
        boolean hasPrevTickPos;
        double tickX;
        double tickY;
        double tickZ;
        boolean hasTickPos;
        int lastPosTickCount = Integer.MIN_VALUE;
        boolean wasOnGround = true;
        boolean hasGroundHistory;
    }

    private static final class HandEntry {
        final WeaponAnimPlaybackState state = new WeaponAnimPlaybackState();
        String lastModelId = "";
        String lastWorldModelId = "";
        int lastSelectedSlot = -1;
        String lastSyncedModelId = "";
        String lastSyncedWorldModelId = "";
        int lastSyncedSelectedSlot = -1;
        long lastFrameNanos = 0L;
        @Nullable WeaponFramePose cachedFramePose;
        @Nullable WeaponAnimSlot lastLocalTriggerSlot;
        String lastLocalTriggerSeq = "";
        long lastLocalTriggerNanos = 0L;
    }
}
