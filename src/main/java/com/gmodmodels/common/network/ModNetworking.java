package com.gmodmodels.common.network;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.entity.GModNextbotEntity;
import com.gmodmodels.common.gravity.GravityBeamTracker;
import com.gmodmodels.common.gravity.GravityGunManager;
import com.gmodmodels.common.item.GModGravityGunItem;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotConfig;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.common.ragdoll.MobRagdollManager;
import com.gmodmodels.common.registry.ModAttachments;
import com.gmodmodels.common.registry.ModEntities;
import com.gmodmodels.common.weapon.GModWeaponCombatEvents;
import com.gmodmodels.config.ModelRotationStore;
import com.gmodmodels.config.WeaponSettingsStore;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jetbrains.annotations.Nullable;

/**
 * Network payload registration and synchronization handlers (100% dedicated-server safe).
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class ModNetworking {
    private static final String PROTOCOL_VERSION = "1.0";
    private static final double MAX_SPAWN_RAYCAST_BLOCKS = 6.0;
    private static final double MAX_EDIT_DISTANCE_SQR = 32.0 * 32.0;
    private static final long RECENT_WEAPON_ONESHOT_WINDOW_MS = 1_200L;
    private static final int MAX_EMOTE_ID_LENGTH = 128;
    private static final int MAX_DUPLICATE_RINGS = 64;

    /**
     * Lightweight server-side record of each player's last per-hand weapon animation state
     * so late-joining and newly-tracking players receive persistent states ({@link WeaponAnimSlot#HOLSTER},
     * explicit {@link WeaponAnimSlot#CUSTOM} sequences) and in-flight one-shots (within 1.2s).
     */
    private static final ConcurrentHashMap<UUID, PlayerWeaponAnimHistory> SERVER_WEAPON_ANIM_STATES =
            new ConcurrentHashMap<>();

    /**
     * Server-side active emote tracker keyed by player UUID. Does not require {@code .gma} files on
     * a dedicated server; relays any valid non-blank emote ID with live elapsed-time replay.
     */
    private static final ConcurrentHashMap<UUID, ServerEmoteRecord> SERVER_EMOTE_STATES =
            new ConcurrentHashMap<>();

    private record ServerEmoteRecord(String emoteId, float facingYaw, long startTimeMs) {
    }

    public enum GravityGunAction {
        PUNT,
        FREEZE_RELEASE,
        ADJUST_DISTANCE,
        ROTATE_YAW,
        DESPAWN_TARGET_OR_HELD
    }

    public enum DespawnMode {
        UNDO_LAST,
        MINE,
        ALL,
        TARGETED,
        RADIUS
    }

    private ModNetworking() {
    }

    @SubscribeEvent
    public static void onRegisterPayloadHandlers(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION);

        registrar.playToClient(
                SyncPlayerAppearancePayload.TYPE,
                SyncPlayerAppearancePayload.STREAM_CODEC,
                ModNetworking::handleSyncPlayerAppearance
        );

        registrar.playToServer(
                SetPlayerAppearancePayload.TYPE,
                SetPlayerAppearancePayload.STREAM_CODEC,
                ModNetworking::handleSetPlayerAppearance
        );

        registrar.playToServer(
                SpawnFigurePayload.TYPE,
                SpawnFigurePayload.STREAM_CODEC,
                ModNetworking::handleSpawnFigure
        );

        registrar.playToServer(
                UpdateFigurePayload.TYPE,
                UpdateFigurePayload.STREAM_CODEC,
                ModNetworking::handleUpdateFigure
        );

        registrar.playToServer(
                ConfigureFigurePayload.TYPE,
                ConfigureFigurePayload.STREAM_CODEC,
                ModNetworking::handleConfigureFigure
        );

        registrar.playToServer(
                DuplicateFigurePayload.TYPE,
                DuplicateFigurePayload.STREAM_CODEC,
                ModNetworking::handleDuplicateFigure
        );

        registrar.playToServer(
                SyncAllFiguresEmotePayload.TYPE,
                SyncAllFiguresEmotePayload.STREAM_CODEC,
                ModNetworking::handleSyncAllFiguresEmote
        );

        registrar.playToServer(
                DeleteFigurePayload.TYPE,
                DeleteFigurePayload.STREAM_CODEC,
                ModNetworking::handleDeleteFigure
        );

        registrar.playToServer(
                ConfigureNextbotPayload.TYPE,
                ConfigureNextbotPayload.STREAM_CODEC,
                ModNetworking::handleConfigureNextbot
        );

        registrar.playToServer(
                SpawnNextbotPayload.TYPE,
                SpawnNextbotPayload.STREAM_CODEC,
                ModNetworking::handleSpawnNextbot
        );

        registrar.playToServer(
                DeleteNextbotPayload.TYPE,
                DeleteNextbotPayload.STREAM_CODEC,
                ModNetworking::handleDeleteNextbot
        );

        registrar.playToServer(
                GravityGunActionPayload.TYPE,
                GravityGunActionPayload.STREAM_CODEC,
                ModNetworking::handleGravityGunAction
        );

        registrar.playToServer(
                DespawnFiguresPayload.TYPE,
                DespawnFiguresPayload.STREAM_CODEC,
                ModNetworking::handleDespawnFigures
        );

        registrar.playToClient(
                SyncGravityBeamPayload.TYPE,
                SyncGravityBeamPayload.STREAM_CODEC,
                ModNetworking::handleSyncGravityBeam
        );

        registrar.playToServer(
                SyncModelRotationsC2SPayload.TYPE,
                SyncModelRotationsC2SPayload.STREAM_CODEC,
                ModNetworking::handleSyncModelRotationsC2S
        );

        registrar.playToClient(
                SyncModelRotationS2CPayload.TYPE,
                SyncModelRotationS2CPayload.STREAM_CODEC,
                ModNetworking::handleSyncModelRotationS2C
        );

        registrar.playToServer(
                SyncFigurePhysicsHintPayload.TYPE,
                SyncFigurePhysicsHintPayload.STREAM_CODEC,
                ModNetworking::handleSyncFigurePhysicsHint
        );

        registrar.playToServer(
                GiveOrUpdateWeaponPayload.TYPE,
                GiveOrUpdateWeaponPayload.STREAM_CODEC,
                ModNetworking::handleGiveOrUpdateWeapon
        );

        registrar.playToServer(
                WeaponActionPayload.TYPE,
                WeaponActionPayload.STREAM_CODEC,
                ModNetworking::handleWeaponAction
        );

        registrar.playToClient(
                WeaponAnimSyncPayload.TYPE,
                WeaponAnimSyncPayload.STREAM_CODEC,
                ModNetworking::handleWeaponAnimSync
        );

        registrar.playToServer(
                StartEmotePayload.TYPE,
                StartEmotePayload.STREAM_CODEC,
                ModNetworking::handleStartEmote
        );

        registrar.playToServer(
                StopEmotePayload.TYPE,
                StopEmotePayload.STREAM_CODEC,
                ModNetworking::handleStopEmote
        );

        registrar.playToServer(
                UpdateEmoteFacingPayload.TYPE,
                UpdateEmoteFacingPayload.STREAM_CODEC,
                ModNetworking::handleUpdateEmoteFacing
        );

        registrar.playToClient(
                EmoteStateSyncPayload.TYPE,
                EmoteStateSyncPayload.STREAM_CODEC,
                ModNetworking::handleEmoteStateSync
        );

        registrar.playToClient(
                MobRagdollSyncPayload.TYPE,
                MobRagdollSyncPayload.STREAM_CODEC,
                ModNetworking::handleMobRagdollSync
        );
    }

    /**
     * Broadcasts a player's current appearance to themselves and all tracking players.
     */
    public static void syncPlayerAppearance(ServerPlayer player) {
        if (player == null) {
            return;
        }
        ModelAppearanceConfig config = ModAttachments.getPlayerAppearance(player);
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                player,
                new SyncPlayerAppearancePayload(player.getUUID(), config)
        );
    }

    /**
     * Broadcasts a Gravity Gun beam state (or removal when {@code targetEntityId < 0}) to holder and tracking players.
     */
    public static void broadcastGravityBeam(ServerPlayer holder, int targetEntityId, float holdDistance) {
        if (holder == null) {
            return;
        }
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                holder,
                new SyncGravityBeamPayload(holder.getUUID(), targetEntityId, holdDistance)
        );
    }

    /**
     * Syncs a single per-model rotation change back to {@code player}'s client store.
     */
    public static void syncModelRotationToPlayer(ServerPlayer player, String modelId, float yawOffsetDeg) {
        if (player == null || modelId == null || modelId.isBlank()) {
            return;
        }
        PacketDistributor.sendToPlayer(
                player,
                new SyncModelRotationS2CPayload(modelId, ModelAppearanceConfig.wrapYawOffset(yawOffsetDeg))
        );
    }

    /**
     * Sends a full figure configuration update (appearance, optional yaw, emote playback state,
     * physics, and ragdoll action) from the Figure Editor screen to the server.
     */
    public static void sendConfigureFigure(
            int entityId,
            ModelAppearanceConfig config,
            float yaw,
            boolean applyYaw,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean restartEmote,
            boolean physicsActive,
            byte ragdollAction
    ) {
        PacketDistributor.sendToServer(new ConfigureFigurePayload(
                entityId,
                config != null ? config : ModelAppearanceConfig.DEFAULT,
                yaw,
                applyYaw,
                emoteId,
                emoteLoop,
                emoteSpeed,
                restartEmote,
                physicsActive,
                ragdollAction
        ));
    }

    /**
     * Requests the server to spawn a duplicate {@link GModFigureEntity} beside {@code sourceEntityId}
     * carrying the exact editor configuration (appearance, yaw, emote state, physics, and ragdoll).
     */
    public static void sendDuplicateFigure(
            int sourceEntityId,
            ModelAppearanceConfig config,
            float yaw,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean physicsActive,
            boolean ragdolled
    ) {
        PacketDistributor.sendToServer(new DuplicateFigurePayload(
                sourceEntityId,
                config != null ? config : ModelAppearanceConfig.DEFAULT,
                yaw,
                emoteId,
                emoteLoop,
                emoteSpeed,
                physicsActive,
                ragdolled
        ));
    }

    /**
     * Requests the server to apply the given emote state in synchronized lockstep across all
     * loaded {@link GModFigureEntity} instances in the level.
     */
    public static void sendSyncAllFiguresEmote(
            int sourceEntityId,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean restartEmote
    ) {
        PacketDistributor.sendToServer(new SyncAllFiguresEmotePayload(
                sourceEntityId,
                emoteId,
                emoteLoop,
                emoteSpeed,
                restartEmote
        ));
    }

    /**
     * Sends an updated {@link NextbotConfig} for a spawned {@link GModNextbotEntity} to the server.
     */
    public static void sendConfigureNextbot(int entityId, NextbotConfig config) {
        NextbotConfig safe = (config != null ? config : NextbotConfig.DEFAULT).sanitized();
        PacketDistributor.sendToServer(new ConfigureNextbotPayload(entityId, safe));
    }

    /**
     * Requests the server to spawn a {@link GModNextbotEntity} at world position {@code (x, y, z)}.
     */
    public static void sendSpawnNextbot(String nextbotId, double x, double y, double z) {
        PacketDistributor.sendToServer(new SpawnNextbotPayload(NextbotConfig.sanitizeId(nextbotId), x, y, z));
    }

    /**
     * Requests the server to delete a spawned {@link GModNextbotEntity}.
     */
    public static void sendDeleteNextbot(int entityId) {
        PacketDistributor.sendToServer(new DeleteNextbotPayload(entityId));
    }

    /**
     * Spawns a {@link GModNextbotEntity} at {@code (x, y, z)} using defaults from {@link NextbotCatalog}
     * (still allowing spawning by explicit ID when a dedicated server does not mount the addon).
     */
    public static @Nullable GModNextbotEntity spawnNextbotAt(
            ServerLevel level,
            @Nullable ServerPlayer owner,
            @Nullable String nextbotId,
            double x,
            double y,
            double z
    ) {
        if (level == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        String resolvedId = NextbotConfig.sanitizeId(nextbotId);
        if (resolvedId.isEmpty()) {
            List<NextbotDefinition> loaded = NextbotCatalog.getInstance().listAll();
            if (!loaded.isEmpty()) {
                resolvedId = loaded.get(0).id();
            }
        }
        if (resolvedId.isEmpty()) {
            if (owner != null) {
                owner.displayClientMessage(Component.translatable("message.gmodmodels.nextbot.none_loaded"), true);
            }
            return null;
        }
        NextbotDefinition def = NextbotCatalog.getInstance().findById(resolvedId);
        NextbotConfig baseCfg = NextbotConfig.defaultFor(def);
        NextbotConfig cfg = new NextbotConfig(
                resolvedId,
                baseCfg.chaseEnabled(),
                baseCfg.speed(),
                baseCfg.scale(),
                baseCfg.chaseRange(),
                baseCfg.attackEnabled(),
                baseCfg.attackDamage(),
                baseCfg.canJump(),
                baseCfg.jumpPower(),
                baseCfg.soundEnabled(),
                baseCfg.soundVolume(),
                baseCfg.soundRange()
        ).sanitized();

        GModNextbotEntity nextbot = new GModNextbotEntity(ModEntities.GMOD_NEXTBOT.get(), level);
        nextbot.setNextbotConfig(cfg);
        nextbot.setPos(x, y, z);
        if (owner != null) {
            nextbot.setYRot(GModFigureEntity.computeYawFacingPlayer(x, z, owner));
            nextbot.setOwnerUuid(owner.getUUID());
        }
        level.addFreshEntity(nextbot);
        level.playSound(null, x, y, z, SoundEvents.AMETHYST_BLOCK_PLACE, SoundSource.PLAYERS, 0.85f, 0.72f);
        if (owner != null) {
            String label = (def != null && !def.displayName().isBlank()) ? def.displayName() : resolvedId;
            owner.displayClientMessage(Component.translatable("message.gmodmodels.nextbot.spawned", label), true);
        }
        return nextbot;
    }

    /**
     * Sends a client-computed physics shape hint for custom models missing on a dedicated server.
     */
    public static void sendFigurePhysicsHint(int entityId, CompoundTag shapeTag) {
        if (shapeTag == null || shapeTag.isEmpty()) {
            return;
        }
        PacketDistributor.sendToServer(new SyncFigurePhysicsHintPayload(entityId, shapeTag));
    }

    /**
     * Requests the server to update the player's held {@link GModWeaponItem} (or give a new one if requested).
     */
    public static void sendGiveOrUpdateWeapon(GModWeaponConfig config, boolean giveNewIfNotHolding) {
        GModWeaponConfig normalized = config != null ? config : GModWeaponConfig.DEFAULT;
        PacketDistributor.sendToServer(new GiveOrUpdateWeaponPayload(normalized, giveNewIfNotHolding));
    }

    /**
     * Sends a client weapon action/animation request (e.g. air swing, reload, inspect, cycle anim, or melee lunge).
     */
    public static void sendWeaponAction(
            InteractionHand hand,
            WeaponAnimSlot slot,
            String explicitSequence,
            boolean triggerGameplay
    ) {
        boolean mainHand = hand == null || hand == InteractionHand.MAIN_HAND;
        WeaponAnimSlot resolvedSlot = slot != null ? slot : WeaponAnimSlot.CUSTOM;
        String safeSeq = explicitSequence != null ? explicitSequence : "";
        PacketDistributor.sendToServer(new WeaponActionPayload(mainHand, resolvedSlot, safeSeq, triggerGameplay));
    }

    /**
     * Requests the server to start playing an emote for the local player at {@code facingYaw}.
     */
    public static void sendStartEmote(String emoteId, float facingYaw) {
        String safeId = sanitizeEmoteId(emoteId);
        if (safeId.isEmpty()) {
            return;
        }
        PacketDistributor.sendToServer(new StartEmotePayload(safeId, sanitizeYaw(facingYaw)));
    }

    /**
     * Requests the server to stop any currently playing emote for the local player.
     */
    public static void sendStopEmote() {
        PacketDistributor.sendToServer(new StopEmotePayload());
    }

    /**
     * Sends an updated facing yaw for a currently active traversal emote.
     */
    public static void sendUpdateEmoteFacing(float facingYaw) {
        PacketDistributor.sendToServer(new UpdateEmoteFacingPayload(sanitizeYaw(facingYaw)));
    }

    /**
     * Starts an emote for {@code player} on the server and broadcasts to tracking players and self.
     */
    public static void startServerEmote(ServerPlayer player, String emoteId, float facingYaw) {
        if (player == null) {
            return;
        }
        String safeId = sanitizeEmoteId(emoteId);
        if (safeId.isEmpty()) {
            return;
        }
        float safeYaw = sanitizeYaw(facingYaw);
        SERVER_EMOTE_STATES.put(player.getUUID(), new ServerEmoteRecord(safeId, safeYaw, System.currentTimeMillis()));
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                player,
                new EmoteStateSyncPayload(player.getId(), safeId, safeYaw, 0.0f, true)
        );
    }

    /**
     * Stops {@code player}'s active emote on the server and broadcasts {@code active = false} to tracking players and self.
     */
    public static void stopServerEmote(ServerPlayer player) {
        if (player == null) {
            return;
        }
        SERVER_EMOTE_STATES.remove(player.getUUID());
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                player,
                new EmoteStateSyncPayload(player.getId(), "", sanitizeYaw(player.getYRot()), 0.0f, false)
        );
    }

    private static void clearServerEmoteIfActive(ServerPlayer player, boolean includeSelf) {
        if (player == null) {
            return;
        }
        ServerEmoteRecord removed = SERVER_EMOTE_STATES.remove(player.getUUID());
        if (removed == null) {
            return;
        }
        EmoteStateSyncPayload stopPayload = new EmoteStateSyncPayload(
                player.getId(), "", removed.facingYaw(), 0.0f, false
        );
        if (includeSelf) {
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(player, stopPayload);
        } else {
            PacketDistributor.sendToPlayersTrackingEntity(player, stopPayload);
        }
    }

    private static void replayEmoteState(ServerPlayer target, ServerPlayer watcher) {
        if (target == null || watcher == null || target == watcher) {
            return;
        }
        ServerEmoteRecord record = SERVER_EMOTE_STATES.get(target.getUUID());
        if (record == null) {
            return;
        }
        float elapsedSeconds = Math.max(0.0f, (System.currentTimeMillis() - record.startTimeMs()) / 1000.0f);
        PacketDistributor.sendToPlayer(
                watcher,
                new EmoteStateSyncPayload(target.getId(), record.emoteId(), record.facingYaw(), elapsedSeconds, true)
        );
    }

    /**
     * Broadcasts a weapon animation trigger for {@code entity} to tracking players and {@code entity} itself.
     */
    public static void broadcastWeaponAnim(
            LivingEntity entity,
            InteractionHand hand,
            WeaponAnimSlot slot,
            String explicitSequence
    ) {
        if (entity == null || entity.level().isClientSide()) {
            return;
        }
        InteractionHand safeHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        boolean mainHand = safeHand == InteractionHand.MAIN_HAND;
        WeaponAnimSlot resolvedSlot = slot != null ? slot : WeaponAnimSlot.CUSTOM;
        String safeSeq = sanitizeSequence(explicitSequence);
        if (entity instanceof Player player) {
            recordServerWeaponAnimState(player, safeHand, resolvedSlot, safeSeq);
        }
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                entity,
                new WeaponAnimSyncPayload(entity.getId(), mainHand, resolvedSlot, safeSeq)
        );
    }

    private static void recordServerWeaponAnimState(
            Player player,
            InteractionHand hand,
            WeaponAnimSlot slot,
            String explicitSequence
    ) {
        if (slot == WeaponAnimSlot.CUSTOM && explicitSequence.isBlank()) {
            return;
        }
        ItemStack held = player.getItemInHand(hand);
        if (!(held.getItem() instanceof GModWeaponItem)) {
            return;
        }
        GModWeaponConfig config = GModWeaponItem.getConfig(held);
        if (!config.isConfigured()) {
            return;
        }
        boolean persistent = slot == WeaponAnimSlot.HOLSTER
                || (slot == WeaponAnimSlot.CUSTOM && !explicitSequence.isBlank());
        ServerWeaponAnimState state = new ServerWeaponAnimState(
                slot,
                explicitSequence,
                config.modelId(),
                persistent,
                System.currentTimeMillis()
        );
        PlayerWeaponAnimHistory history = SERVER_WEAPON_ANIM_STATES.computeIfAbsent(
                player.getUUID(), id -> new PlayerWeaponAnimHistory());
        history.set(hand, state);
    }

    private static void replayWeaponAnimStates(ServerPlayer target, ServerPlayer watcher) {
        if (target == null || watcher == null || target == watcher) {
            return;
        }
        PlayerWeaponAnimHistory history = SERVER_WEAPON_ANIM_STATES.get(target.getUUID());
        if (history == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        replayWeaponAnimHand(target, watcher, InteractionHand.MAIN_HAND, history.get(InteractionHand.MAIN_HAND), nowMs);
        replayWeaponAnimHand(target, watcher, InteractionHand.OFF_HAND, history.get(InteractionHand.OFF_HAND), nowMs);
    }

    private static void replayWeaponAnimHand(
            ServerPlayer target,
            ServerPlayer watcher,
            InteractionHand hand,
            @Nullable ServerWeaponAnimState state,
            long nowMs
    ) {
        if (state == null) {
            return;
        }
        ItemStack held = target.getItemInHand(hand);
        if (!(held.getItem() instanceof GModWeaponItem)) {
            return;
        }
        GModWeaponConfig config = GModWeaponItem.getConfig(held);
        if (!config.isConfigured() || !state.isReplayable(nowMs, config.modelId())) {
            return;
        }
        PacketDistributor.sendToPlayer(
                watcher,
                new WeaponAnimSyncPayload(
                        target.getId(),
                        hand == InteractionHand.MAIN_HAND,
                        state.slot(),
                        state.explicitSequence()
                )
        );
    }

    private record ServerWeaponAnimState(
            WeaponAnimSlot slot,
            String explicitSequence,
            String modelId,
            boolean persistent,
            long timestampMs
    ) {
        boolean isReplayable(long nowMs, String currentModelId) {
            if (currentModelId == null || currentModelId.isBlank() || !modelId.equalsIgnoreCase(currentModelId)) {
                return false;
            }
            if (persistent) {
                return true;
            }
            long ageMs = nowMs - timestampMs;
            return ageMs >= 0L && ageMs <= RECENT_WEAPON_ONESHOT_WINDOW_MS;
        }
    }

    private static final class PlayerWeaponAnimHistory {
        private volatile @Nullable ServerWeaponAnimState mainHand;
        private volatile @Nullable ServerWeaponAnimState offHand;

        void set(InteractionHand hand, ServerWeaponAnimState state) {
            if (hand == InteractionHand.OFF_HAND) {
                offHand = state;
            } else {
                mainHand = state;
            }
        }

        @Nullable ServerWeaponAnimState get(InteractionHand hand) {
            return hand == InteractionHand.OFF_HAND ? offHand : mainHand;
        }
    }

    private static void handleSyncPlayerAppearance(SyncPlayerAppearancePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player receivingPlayer = context.player();
            if (receivingPlayer == null) {
                return;
            }
            Player target = receivingPlayer.level().getPlayerByUUID(payload.playerId());
            if (target == null && receivingPlayer.getUUID().equals(payload.playerId())) {
                target = receivingPlayer;
            }
            if (target != null) {
                ModAttachments.setPlayerAppearance(target, payload.config());
            }
        });
    }

    private static void handleSetPlayerAppearance(SetPlayerAppearancePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            ModelAppearanceConfig config = payload.config();
            ModAttachments.setPlayerAppearance(serverPlayer, config);
            if (config != null && config.isActive()) {
                ModAttachments.setPlayerModelRotation(serverPlayer, config.modelId(), config.yawOffsetDeg());
            }
            syncPlayerAppearance(serverPlayer);
        });
    }

    private static void handleSpawnFigure(SpawnFigurePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            ModelAppearanceConfig config = payload.config();
            if (config != null && config.isActive()) {
                ModAttachments.setPlayerModelRotation(serverPlayer, config.modelId(), config.yawOffsetDeg());
            }
            spawnFigureInFrontOf(serverPlayer, config);
        });
    }

    /**
     * Spawns a {@link GModFigureEntity} in front of {@code player} (raycast up to 6 blocks, or 2 blocks ahead).
     */
    public static GModFigureEntity spawnFigureInFrontOf(ServerPlayer player, ModelAppearanceConfig config) {
        ModelAppearanceConfig normalized = config != null ? config : ModelAppearanceConfig.DEFAULT;
        HitResult hit = player.pick(MAX_SPAWN_RAYCAST_BLOCKS, 0.0f, false);

        GModFigureEntity figure = new GModFigureEntity(ModEntities.GMOD_FIGURE.get(), player.serverLevel());
        figure.setAppearance(normalized);
        float horizPad = figure.getHorizontalRadius() + 0.05f;
        float bbHeight = figure.getBbHeight();

        double spawnX;
        double spawnY;
        double spawnZ;
        if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            Vec3 loc = blockHit.getLocation();
            Direction face = blockHit.getDirection();
            spawnX = loc.x + face.getStepX() * horizPad;
            spawnY = face == Direction.DOWN ? loc.y - bbHeight : loc.y;
            spawnZ = loc.z + face.getStepZ() * horizPad;
        } else {
            Vec3 look = player.getLookAngle();
            Vec3 horizontal = new Vec3(look.x, 0.0, look.z);
            if (horizontal.lengthSqr() < 1.0E-4) {
                horizontal = Vec3.directionFromRotation(0.0f, player.getYRot());
            } else {
                horizontal = horizontal.normalize();
            }
            Vec3 ahead = player.position().add(horizontal.scale(2.0));
            spawnX = ahead.x;
            spawnY = player.getY();
            spawnZ = ahead.z;
        }

        figure.setPos(spawnX, spawnY, spawnZ);
        figure.setModelYaw(GModFigureEntity.computeYawFacingPlayer(spawnX, spawnZ, player));
        if (!normalized.frozen()) {
            figure.setPhysicsActive(true);
        }
        GravityGunManager.recordSpawn(player, figure);
        player.serverLevel().addFreshEntity(figure);
        return figure;
    }

    private static void handleUpdateFigure(UpdateFigurePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            Entity target = serverPlayer.serverLevel().getEntity(payload.entityId());
            if (target instanceof GModFigureEntity figure
                    && !figure.isRemoved()
                    && figure.distanceToSqr(serverPlayer) <= MAX_EDIT_DISTANCE_SQR) {
                ModelAppearanceConfig config = payload.config();
                figure.setAppearance(config);
                figure.setModelYaw(payload.yaw());
                if (config != null && config.isActive()) {
                    ModAttachments.setPlayerModelRotation(serverPlayer, config.modelId(), config.yawOffsetDeg());
                }
            }
        });
    }

    private static void handleConfigureFigure(ConfigureFigurePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            Entity target = serverPlayer.serverLevel().getEntity(payload.entityId());
            if (target instanceof GModFigureEntity figure
                    && !figure.isRemoved()
                    && figure.distanceToSqr(serverPlayer) <= MAX_EDIT_DISTANCE_SQR) {
                ModelAppearanceConfig config = payload.config() != null
                        ? payload.config()
                        : ModelAppearanceConfig.DEFAULT;
                figure.setAppearance(config);
                if (payload.applyYaw()) {
                    figure.setModelYaw(payload.yaw());
                }
                if (config.frozen()) {
                    figure.stopMotion();
                    figure.setPhysicsActive(false);
                } else {
                    figure.setPhysicsActive(payload.physicsActive());
                }
                figure.setEmoteState(
                        payload.emoteId(),
                        payload.emoteLoop(),
                        payload.emoteSpeed(),
                        payload.restartEmote()
                );
                if (payload.ragdollAction() == 1) {
                    figure.setRagdollFromEditor(true);
                } else if (payload.ragdollAction() == -1) {
                    figure.setRagdollFromEditor(false);
                }
                if (config.isActive()) {
                    ModAttachments.setPlayerModelRotation(serverPlayer, config.modelId(), config.yawOffsetDeg());
                }
            }
        });
    }

    /**
     * Computes ordered horizontal {@code (dx, dz)} placement candidates across rings {@code 1..3}
     * beside {@code source} from the viewer's perspective.
     */
    public static List<double[]> computeDuplicateOffsets(
            double sourceX,
            double sourceZ,
            double playerX,
            double playerZ,
            float spacing
    ) {
        return computeDuplicateOffsets(sourceX, sourceZ, playerX, playerZ, spacing, 3);
    }

    /**
     * Computes ordered horizontal {@code (dx, dz)} placement candidates across rings {@code 1..maxRings}
     * beside {@code source} from the viewer's perspective.
     */
    public static List<double[]> computeDuplicateOffsets(
            double sourceX,
            double sourceZ,
            double playerX,
            double playerZ,
            float spacing,
            int maxRings
    ) {
        if (maxRings <= 0) {
            return List.of();
        }
        List<double[]> all = new ArrayList<>();
        for (int ring = 1; ring <= maxRings; ring++) {
            all.addAll(computeDuplicateRingOffsets(sourceX, sourceZ, playerX, playerZ, spacing, ring));
        }
        return all;
    }

    /**
     * Computes all {@code 8 * ring} ordered horizontal {@code (dx, dz)} grid slots on Chebyshev
     * {@code ring} around {@code source} from the viewer's perspective (side wings center-outward,
     * then back row center-outward, then front row center-outward).
     */
    public static List<double[]> computeDuplicateRingOffsets(
            double sourceX,
            double sourceZ,
            double playerX,
            double playerZ,
            float spacing,
            int ring
    ) {
        if (ring <= 0) {
            return List.of();
        }
        double fx = sourceX - playerX;
        double fz = sourceZ - playerZ;
        double lenSq = fx * fx + fz * fz;
        if (!Double.isFinite(lenSq) || lenSq < 1.0e-6) {
            fx = 0.0;
            fz = 1.0;
        } else {
            double len = Math.sqrt(lenSq);
            fx /= len;
            fz /= len;
        }
        double rx = -fz;
        double rz = fx;
        double s = Math.max(0.75, Float.isFinite(spacing) ? spacing : 1.0f);

        List<double[]> offsets = new ArrayList<>(8 * ring);

        // 1. Side wings (col = +ring, then col = -ring) expanding symmetrically from center row
        offsets.add(new double[]{(rx * ring) * s, (rz * ring) * s});
        offsets.add(new double[]{(-rx * ring) * s, (-rz * ring) * s});
        for (int d = 1; d < ring; d++) {
            offsets.add(new double[]{(rx * ring + fx * d) * s, (rz * ring + fz * d) * s});
            offsets.add(new double[]{(-rx * ring + fx * d) * s, (-rz * ring + fz * d) * s});
            offsets.add(new double[]{(rx * ring - fx * d) * s, (rz * ring - fz * d) * s});
            offsets.add(new double[]{(-rx * ring - fx * d) * s, (-rz * ring - fz * d) * s});
        }

        // 2. Back row (row = +ring) expanding symmetrically from center column
        offsets.add(new double[]{(fx * ring) * s, (fz * ring) * s});
        for (int c = 1; c <= ring; c++) {
            offsets.add(new double[]{(rx * c + fx * ring) * s, (rz * c + fz * ring) * s});
            offsets.add(new double[]{(-rx * c + fx * ring) * s, (-rz * c + fz * ring) * s});
        }

        // 3. Front row (row = -ring) expanding symmetrically from center column
        offsets.add(new double[]{(-fx * ring) * s, (-fz * ring) * s});
        for (int c = 1; c <= ring; c++) {
            offsets.add(new double[]{(rx * c - fx * ring) * s, (rz * c - fz * ring) * s});
            offsets.add(new double[]{(-rx * c - fx * ring) * s, (-rz * c - fz * ring) * s});
        }

        return offsets;
    }

    private static void handleDuplicateFigure(DuplicateFigurePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            ServerLevel level = serverPlayer.serverLevel();
            Entity target = level.getEntity(payload.sourceEntityId());
            if (!(target instanceof GModFigureEntity source)
                    || source.isRemoved()
                    || source.distanceToSqr(serverPlayer) > MAX_EDIT_DISTANCE_SQR) {
                return;
            }

            ModelAppearanceConfig config = payload.config() != null
                    ? payload.config()
                    : ModelAppearanceConfig.DEFAULT;

            GModFigureEntity clone = new GModFigureEntity(ModEntities.GMOD_FIGURE.get(), level);
            clone.setAppearance(config);
            if (config.modelId().equalsIgnoreCase(source.getAppearance().modelId())) {
                PhysicsShapeProfile override = source.getShapeOverrideProfile();
                if (override != null) {
                    clone.applyServerShapeOverride(override);
                }
            }
            clone.setModelYaw(payload.yaw());

            float spacing = Math.max(1.0f, Math.max(source.getHorizontalRadius(), clone.getHorizontalRadius()) * 2.25f + 0.25f);
            List<GModFigureEntity> existingFigures = new ArrayList<>();
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof GModFigureEntity fig && !fig.isRemoved()) {
                    existingFigures.add(fig);
                }
            }

            List<double[]> firstRing = computeDuplicateRingOffsets(
                    source.getX(),
                    source.getZ(),
                    serverPlayer.getX(),
                    serverPlayer.getZ(),
                    spacing,
                    1
            );
            double spawnX = source.getX() + firstRing.get(0)[0];
            double spawnY = source.getY();
            double spawnZ = source.getZ() + firstRing.get(0)[1];
            double minClearanceSq = (spacing * 0.72) * (spacing * 0.72);
            double[] yCandidates = {source.getY(), source.getY() + 0.5, source.getY() + 1.0};

            outer:
            for (int ring = 1; ring <= MAX_DUPLICATE_RINGS; ring++) {
                List<double[]> ringOffsets = ring == 1
                        ? firstRing
                        : computeDuplicateRingOffsets(
                                source.getX(),
                                source.getZ(),
                                serverPlayer.getX(),
                                serverPlayer.getZ(),
                                spacing,
                                ring
                        );
                for (double[] off : ringOffsets) {
                    double cx = source.getX() + off[0];
                    double cz = source.getZ() + off[1];
                    boolean blockedByFigure = false;
                    for (GModFigureEntity other : existingFigures) {
                        double dx = other.getX() - cx;
                        double dz = other.getZ() - cz;
                        if (dx * dx + dz * dz < minClearanceSq) {
                            blockedByFigure = true;
                            break;
                        }
                    }
                    if (blockedByFigure) {
                        continue;
                    }
                    for (double cy : yCandidates) {
                        if (level.isLoaded(BlockPos.containing(cx, cy, cz))
                                && level.noCollision(clone, clone.getDimensions(Pose.STANDING).makeBoundingBox(cx, cy, cz))) {
                            spawnX = cx;
                            spawnY = cy;
                            spawnZ = cz;
                            break outer;
                        }
                    }
                }
            }

            clone.setPos(spawnX, spawnY, spawnZ);
            clone.setModelYaw(payload.yaw());
            if (config.frozen()) {
                clone.stopMotion();
                clone.setPhysicsActive(false);
            } else {
                clone.setPhysicsActive(payload.physicsActive());
            }
            if (source.isEmoteSynced() && payload.emoteId().equals(source.getEmoteId())) {
                clone.setEmoteState(
                        payload.emoteId(),
                        payload.emoteLoop(),
                        payload.emoteSpeed(),
                        false,
                        source.getEmoteStartTick()
                );
            } else {
                clone.setEmoteState(
                        payload.emoteId(),
                        payload.emoteLoop(),
                        payload.emoteSpeed(),
                        !payload.emoteId().isEmpty()
                );
            }
            if (payload.ragdolled() && !config.frozen() && clone.supportsRagdoll()) {
                clone.setRagdollFromEditor(true);
            }
            clone.setOwnerUuid(serverPlayer.getUUID());
            if (config.isActive()) {
                ModAttachments.setPlayerModelRotation(serverPlayer, config.modelId(), config.yawOffsetDeg());
            }
            GravityGunManager.recordSpawn(serverPlayer, clone);
            level.addFreshEntity(clone);

            level.playSound(null, spawnX, spawnY, spawnZ,
                    SoundEvents.AMETHYST_BLOCK_PLACE, SoundSource.PLAYERS, 0.75f, 1.25f);
            level.sendParticles(
                    ParticleTypes.END_ROD,
                    spawnX,
                    spawnY + Math.max(0.4, clone.getBbHeight() * 0.5),
                    spawnZ,
                    8,
                    0.22,
                    0.35,
                    0.22,
                    0.02
            );
        });
    }

    private static void handleSyncAllFiguresEmote(SyncAllFiguresEmotePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            ServerLevel level = serverPlayer.serverLevel();
            Entity target = level.getEntity(payload.sourceEntityId());
            if (!(target instanceof GModFigureEntity source)
                    || source.isRemoved()
                    || source.distanceToSqr(serverPlayer) > MAX_EDIT_DISTANCE_SQR) {
                return;
            }

            long gameTime = level.getGameTime();
            String emoteId = payload.emoteId();

            if (emoteId.isEmpty()) {
                for (Entity entity : level.getAllEntities()) {
                    if (entity instanceof GModFigureEntity fig && !fig.isRemoved()) {
                        fig.setEmoteState(
                                "",
                                payload.emoteLoop(),
                                payload.emoteSpeed(),
                                false,
                                GModFigureEntity.UNSYNCED_EMOTE_START_TICK
                        );
                    }
                }
                return;
            }

            long targetStartTick;
            if (payload.restartEmote()
                    || !emoteId.equals(source.getEmoteId())
                    || !source.isEmoteSynced()) {
                targetStartTick = gameTime;
            } else if (Math.abs(payload.emoteSpeed() - source.getEmoteSpeed()) > 1.0e-4f) {
                targetStartTick = GModFigureEntity.rebaseSyncedStartTickForSpeedChange(
                        gameTime,
                        source.getEmoteStartTick(),
                        source.getEmoteSpeed(),
                        payload.emoteSpeed()
                );
            } else {
                targetStartTick = source.getEmoteStartTick();
            }

            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof GModFigureEntity fig && !fig.isRemoved()) {
                    fig.setEmoteState(
                            emoteId,
                            payload.emoteLoop(),
                            payload.emoteSpeed(),
                            payload.restartEmote(),
                            targetStartTick
                    );
                }
            }
        });
    }

    private static void handleDeleteFigure(DeleteFigurePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            Entity target = serverPlayer.serverLevel().getEntity(payload.entityId());
            if (target instanceof GModFigureEntity figure
                    && !figure.isRemoved()
                    && figure.distanceToSqr(serverPlayer) <= MAX_EDIT_DISTANCE_SQR) {
                figure.despawnWithEffect();
            }
        });
    }

    private static void handleConfigureNextbot(ConfigureNextbotPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            Entity target = serverPlayer.serverLevel().getEntity(payload.entityId());
            if (target instanceof GModNextbotEntity nextbot
                    && !nextbot.isRemoved()
                    && nextbot.distanceToSqr(serverPlayer) <= MAX_EDIT_DISTANCE_SQR) {
                nextbot.setNextbotConfig(payload.config());
            }
        });
    }

    private static void handleSpawnNextbot(SpawnNextbotPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            if (!Double.isFinite(payload.x()) || !Double.isFinite(payload.y()) || !Double.isFinite(payload.z())) {
                return;
            }
            if (serverPlayer.distanceToSqr(payload.x(), payload.y(), payload.z()) > MAX_EDIT_DISTANCE_SQR) {
                return;
            }
            ServerLevel level = serverPlayer.serverLevel();
            if (!level.isLoaded(BlockPos.containing(payload.x(), payload.y(), payload.z()))) {
                return;
            }
            spawnNextbotAt(level, serverPlayer, payload.nextbotId(), payload.x(), payload.y(), payload.z());
        });
    }

    private static void handleDeleteNextbot(DeleteNextbotPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            Entity target = serverPlayer.serverLevel().getEntity(payload.entityId());
            if (target instanceof GModNextbotEntity nextbot
                    && !nextbot.isRemoved()
                    && nextbot.distanceToSqr(serverPlayer) <= MAX_EDIT_DISTANCE_SQR) {
                nextbot.despawnWithEffect();
                serverPlayer.displayClientMessage(Component.translatable("message.gmodmodels.nextbot.deleted"), true);
            }
        });
    }

    private static void handleGravityGunAction(GravityGunActionPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            GravityGunAction[] values = GravityGunAction.values();
            if (payload.actionOrdinal() < 0 || payload.actionOrdinal() >= values.length) {
                return;
            }
            GravityGunAction action = values[payload.actionOrdinal()];
            if (action == GravityGunAction.DESPAWN_TARGET_OR_HELD) {
                GravityGunManager.despawnTargetedOrHeld(serverPlayer);
                return;
            }
            if (!(serverPlayer.getMainHandItem().getItem() instanceof GModGravityGunItem)) {
                return;
            }
            switch (action) {
                case PUNT -> GravityGunManager.punt(serverPlayer);
                case FREEZE_RELEASE -> GravityGunManager.freezeAndRelease(serverPlayer);
                case ADJUST_DISTANCE -> GravityGunManager.adjustDistance(serverPlayer, payload.value());
                case ROTATE_YAW -> GravityGunManager.rotateHeldYaw(serverPlayer, payload.value());
                case DESPAWN_TARGET_OR_HELD -> GravityGunManager.despawnTargetedOrHeld(serverPlayer);
            }
        });
    }

    private static void handleDespawnFigures(DespawnFiguresPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            DespawnMode[] modes = DespawnMode.values();
            if (payload.modeOrdinal() < 0 || payload.modeOrdinal() >= modes.length) {
                return;
            }
            switch (modes[payload.modeOrdinal()]) {
                case UNDO_LAST -> GravityGunManager.undoLastSpawn(serverPlayer);
                case MINE -> GravityGunManager.despawnFigures(serverPlayer, false, 0.0);
                case ALL -> GravityGunManager.despawnFigures(serverPlayer, true, 0.0);
                case TARGETED -> GravityGunManager.despawnTargetedOrHeld(serverPlayer);
                case RADIUS -> GravityGunManager.despawnFigures(
                        serverPlayer, false, Math.max(1.0, Math.min(256.0, payload.radius())));
            }
        });
    }

    private static void handleSyncGravityBeam(SyncGravityBeamPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> GravityBeamTracker.update(
                payload.holderId(), payload.targetEntityId(), payload.holdDistance()));
    }

    private static void handleSyncModelRotationsC2S(SyncModelRotationsC2SPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            ModAttachments.mergePlayerModelRotations(serverPlayer, payload.rotations());
        });
    }

    private static void handleSyncModelRotationS2C(SyncModelRotationS2CPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player != null && player.level().isClientSide()) {
                ModelRotationStore store = ModelRotationStore.getInstance();
                store.setRotation(payload.modelId(), payload.yawOffsetDeg());
                store.saveIfDirty();
            }
        });
    }

    private static void handleSyncFigurePhysicsHint(SyncFigurePhysicsHintPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            Entity target = serverPlayer.serverLevel().getEntity(payload.entityId());
            if (target instanceof GModFigureEntity figure
                    && !figure.isRemoved()
                    && figure.distanceToSqr(serverPlayer) <= MAX_EDIT_DISTANCE_SQR) {
                PhysicsShapeProfile sanitized = PhysicsShapeProfile.fromTag(payload.shapeTag());
                if (sanitized != null) {
                    figure.applyServerShapeOverride(sanitized);
                }
            }
        });
    }

    private static void handleGiveOrUpdateWeapon(GiveOrUpdateWeaponPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            GModWeaponConfig config = payload.config() != null ? payload.config() : GModWeaponConfig.DEFAULT;
            if (!config.isConfigured()) {
                return;
            }

            InteractionHand targetHand = null;
            ItemStack mainStack = serverPlayer.getMainHandItem();
            ItemStack offStack = serverPlayer.getOffhandItem();
            if (mainStack.getItem() instanceof GModWeaponItem) {
                GModWeaponItem.applyConfig(mainStack, config);
                targetHand = InteractionHand.MAIN_HAND;
            } else if (offStack.getItem() instanceof GModWeaponItem) {
                GModWeaponItem.applyConfig(offStack, config);
                targetHand = InteractionHand.OFF_HAND;
            } else if (payload.giveNewIfNotHolding()) {
                ItemStack created = GModWeaponItem.createStack(config);
                if (mainStack.isEmpty()) {
                    serverPlayer.setItemInHand(InteractionHand.MAIN_HAND, created);
                } else if (!serverPlayer.getInventory().add(created)) {
                    serverPlayer.drop(created, false);
                }
                targetHand = InteractionHand.MAIN_HAND;
            }

            if (targetHand != null) {
                WeaponSettingsStore.getInstance().saveFromConfig(config);
                serverPlayer.inventoryMenu.broadcastChanges();
                broadcastWeaponAnim(serverPlayer, targetHand, WeaponAnimSlot.DRAW, "");
            }
        });
    }

    private static void handleWeaponAction(WeaponActionPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            InteractionHand hand = payload.mainHand() ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
            ItemStack held = serverPlayer.getItemInHand(hand);
            if (!(held.getItem() instanceof GModWeaponItem)) {
                return;
            }
            GModWeaponConfig config = GModWeaponItem.getConfig(held);
            if (!config.isConfigured()) {
                return;
            }
            if (payload.triggerGameplay() && payload.slot() == WeaponAnimSlot.LUNGE) {
                GModWeaponCombatEvents.performMeleeLunge(serverPlayer, hand, config);
                return;
            }
            broadcastWeaponAnim(serverPlayer, hand, payload.slot(), payload.explicitSequence());
        });
    }

    private static void handleWeaponAnimSync(WeaponAnimSyncPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                InteractionHand hand = payload.mainHand() ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
                bridge.onWeaponAnimSync(payload.entityId(), hand, payload.slot(), payload.explicitSequence());
            }
        });
    }

    private static void handleStartEmote(StartEmotePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            if (payload.emoteId().isEmpty()) {
                return;
            }
            startServerEmote(serverPlayer, payload.emoteId(), payload.facingYaw());
        });
    }

    private static void handleStopEmote(StopEmotePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            stopServerEmote(serverPlayer);
        });
    }

    private static void handleUpdateEmoteFacing(UpdateEmoteFacingPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) {
                return;
            }
            ServerEmoteRecord current = SERVER_EMOTE_STATES.get(serverPlayer.getUUID());
            if (current == null) {
                return;
            }
            float safeYaw = sanitizeYaw(payload.facingYaw());
            ServerEmoteRecord updated = new ServerEmoteRecord(current.emoteId(), safeYaw, current.startTimeMs());
            SERVER_EMOTE_STATES.put(serverPlayer.getUUID(), updated);
            float elapsedSeconds = Math.max(0.0f, (System.currentTimeMillis() - updated.startTimeMs()) / 1000.0f);
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                    serverPlayer,
                    new EmoteStateSyncPayload(serverPlayer.getId(), updated.emoteId(), safeYaw, elapsedSeconds, true)
            );
        });
    }

    private static void handleEmoteStateSync(EmoteStateSyncPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                bridge.onEmoteStateSync(
                        payload.entityId(),
                        payload.emoteId(),
                        payload.facingYaw(),
                        payload.elapsedSeconds(),
                        payload.active()
                );
            }
        });
    }

    public static void broadcastMobRagdoll(Entity entity, MobRagdollSyncPayload payload) {
        if (entity == null || payload == null || entity.level().isClientSide()) {
            return;
        }
        PacketDistributor.sendToPlayersTrackingEntity(entity, payload);
    }

    public static void sendMobRagdollToPlayer(ServerPlayer player, MobRagdollSyncPayload payload) {
        if (player == null || payload == null) {
            return;
        }
        PacketDistributor.sendToPlayer(player, payload);
    }

    private static void handleMobRagdollSync(MobRagdollSyncPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                bridge.onMobRagdollSync(
                        payload.entityId(),
                        payload.active(),
                        payload.held(),
                        payload.qx(), payload.qy(), payload.qz(), payload.qw(),
                        payload.velX(), payload.velY(), payload.velZ(),
                        payload.angVelX(), payload.angVelY(), payload.angVelZ(),
                        payload.supportDownY(),
                        payload.localComY(),
                        payload.recoveryProgress()
                );
            }
        });
    }

    /**
     * Game-bus listener keeping client player appearance and beam state synchronized.
     */
    @EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
    public static final class PlayerSyncEvents {
        private PlayerSyncEvents() {
        }

        @SubscribeEvent
        public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
            if (event.getEntity() instanceof ServerPlayer serverPlayer) {
                syncPlayerAppearance(serverPlayer);
                for (ServerPlayer other : serverPlayer.serverLevel().getServer().getPlayerList().getPlayers()) {
                    if (other != serverPlayer) {
                        PacketDistributor.sendToPlayer(
                                serverPlayer,
                                new SyncPlayerAppearancePayload(other.getUUID(), ModAttachments.getPlayerAppearance(other))
                        );
                        if (other.level() == serverPlayer.level()) {
                            replayWeaponAnimStates(other, serverPlayer);
                            replayEmoteState(other, serverPlayer);
                        }
                    }
                }
            }
        }

        @SubscribeEvent
        public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
            if (event.getEntity() instanceof ServerPlayer serverPlayer) {
                SERVER_WEAPON_ANIM_STATES.remove(serverPlayer.getUUID());
                clearServerEmoteIfActive(serverPlayer, false);
            } else if (event.getEntity() != null) {
                SERVER_WEAPON_ANIM_STATES.remove(event.getEntity().getUUID());
                SERVER_EMOTE_STATES.remove(event.getEntity().getUUID());
            }
        }

        @SubscribeEvent
        public static void onStartTracking(PlayerEvent.StartTracking event) {
            if (event.getEntity() instanceof ServerPlayer tracker && event.getTarget() instanceof ServerPlayer tracked) {
                PacketDistributor.sendToPlayer(
                        tracker,
                        new SyncPlayerAppearancePayload(tracked.getUUID(), ModAttachments.getPlayerAppearance(tracked))
                );
                Integer heldEntityId = GravityGunManager.getHeldEntityId(tracked);
                if (heldEntityId != null) {
                    PacketDistributor.sendToPlayer(
                            tracker,
                            new SyncGravityBeamPayload(
                                    tracked.getUUID(),
                                    heldEntityId,
                                    GravityGunManager.getHeldDistance(tracked)
                            )
                    );
                }
                replayWeaponAnimStates(tracked, tracker);
                replayEmoteState(tracked, tracker);
            } else if (event.getEntity() instanceof ServerPlayer tracker && event.getTarget() != null) {
                MobRagdollManager.replayToTracker(event.getTarget(), tracker);
            }
        }

        @SubscribeEvent
        public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
            if (event.getEntity() instanceof ServerPlayer serverPlayer) {
                SERVER_WEAPON_ANIM_STATES.remove(serverPlayer.getUUID());
                clearServerEmoteIfActive(serverPlayer, true);
                syncPlayerAppearance(serverPlayer);
            }
        }

        @SubscribeEvent
        public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
            if (event.getEntity() instanceof ServerPlayer serverPlayer) {
                clearServerEmoteIfActive(serverPlayer, true);
                syncPlayerAppearance(serverPlayer);
            }
        }

        @SubscribeEvent
        public static void onLivingDeath(LivingDeathEvent event) {
            if (event.getEntity() instanceof ServerPlayer serverPlayer) {
                clearServerEmoteIfActive(serverPlayer, true);
            }
        }
    }

    public record SyncPlayerAppearancePayload(UUID playerId, ModelAppearanceConfig config)
            implements CustomPacketPayload {
        public static final Type<SyncPlayerAppearancePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "sync_player_appearance"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncPlayerAppearancePayload> STREAM_CODEC =
                StreamCodec.composite(
                        UUIDUtil.STREAM_CODEC, SyncPlayerAppearancePayload::playerId,
                        ModelAppearanceConfig.STREAM_CODEC, SyncPlayerAppearancePayload::config,
                        SyncPlayerAppearancePayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SetPlayerAppearancePayload(ModelAppearanceConfig config)
            implements CustomPacketPayload {
        public static final Type<SetPlayerAppearancePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "set_player_appearance"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SetPlayerAppearancePayload> STREAM_CODEC =
                StreamCodec.composite(
                        ModelAppearanceConfig.STREAM_CODEC, SetPlayerAppearancePayload::config,
                        SetPlayerAppearancePayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SpawnFigurePayload(ModelAppearanceConfig config)
            implements CustomPacketPayload {
        public static final Type<SpawnFigurePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "spawn_figure"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SpawnFigurePayload> STREAM_CODEC =
                StreamCodec.composite(
                        ModelAppearanceConfig.STREAM_CODEC, SpawnFigurePayload::config,
                        SpawnFigurePayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UpdateFigurePayload(int entityId, ModelAppearanceConfig config, float yaw)
            implements CustomPacketPayload {
        public static final Type<UpdateFigurePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "update_figure"));

        public static final StreamCodec<RegistryFriendlyByteBuf, UpdateFigurePayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, UpdateFigurePayload::entityId,
                        ModelAppearanceConfig.STREAM_CODEC, UpdateFigurePayload::config,
                        ByteBufCodecs.FLOAT, UpdateFigurePayload::yaw,
                        UpdateFigurePayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ConfigureFigurePayload(
            int entityId,
            ModelAppearanceConfig config,
            float yaw,
            boolean applyYaw,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean restartEmote,
            boolean physicsActive,
            byte ragdollAction
    ) implements CustomPacketPayload {
        public static final Type<ConfigureFigurePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "configure_figure"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ConfigureFigurePayload> STREAM_CODEC =
                StreamCodec.of(ConfigureFigurePayload::encode, ConfigureFigurePayload::decode);

        public ConfigureFigurePayload {
            config = config != null ? config : ModelAppearanceConfig.DEFAULT;
            yaw = sanitizeYaw(yaw);
            emoteId = GModFigureEntity.sanitizeEmoteId(emoteId);
            emoteSpeed = GModFigureEntity.sanitizeEmoteSpeed(emoteSpeed);
            ragdollAction = ragdollAction > 0 ? (byte) 1 : (ragdollAction < 0 ? (byte) -1 : (byte) 0);
        }

        private static void encode(RegistryFriendlyByteBuf buf, ConfigureFigurePayload payload) {
            buf.writeVarInt(payload.entityId());
            ModelAppearanceConfig.STREAM_CODEC.encode(buf, payload.config());
            buf.writeFloat(payload.yaw());
            buf.writeBoolean(payload.applyYaw());
            buf.writeUtf(payload.emoteId(), MAX_EMOTE_ID_LENGTH);
            buf.writeBoolean(payload.emoteLoop());
            buf.writeFloat(payload.emoteSpeed());
            buf.writeBoolean(payload.restartEmote());
            buf.writeBoolean(payload.physicsActive());
            buf.writeByte(payload.ragdollAction());
        }

        private static ConfigureFigurePayload decode(RegistryFriendlyByteBuf buf) {
            int entityId = buf.readVarInt();
            ModelAppearanceConfig config = ModelAppearanceConfig.STREAM_CODEC.decode(buf);
            float yaw = buf.readFloat();
            boolean applyYaw = buf.readBoolean();
            String emoteId = buf.readUtf(MAX_EMOTE_ID_LENGTH);
            boolean emoteLoop = buf.readBoolean();
            float emoteSpeed = buf.readFloat();
            boolean restartEmote = buf.readBoolean();
            boolean physicsActive = buf.readBoolean();
            byte ragdollAction = buf.readByte();
            return new ConfigureFigurePayload(
                    entityId, config, yaw, applyYaw,
                    emoteId, emoteLoop, emoteSpeed, restartEmote,
                    physicsActive, ragdollAction
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record DuplicateFigurePayload(
            int sourceEntityId,
            ModelAppearanceConfig config,
            float yaw,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean physicsActive,
            boolean ragdolled
    ) implements CustomPacketPayload {
        public static final Type<DuplicateFigurePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "duplicate_figure"));

        public static final StreamCodec<RegistryFriendlyByteBuf, DuplicateFigurePayload> STREAM_CODEC =
                StreamCodec.of(DuplicateFigurePayload::encode, DuplicateFigurePayload::decode);

        public DuplicateFigurePayload {
            config = config != null ? config : ModelAppearanceConfig.DEFAULT;
            yaw = sanitizeYaw(yaw);
            emoteId = GModFigureEntity.sanitizeEmoteId(emoteId);
            emoteSpeed = GModFigureEntity.sanitizeEmoteSpeed(emoteSpeed);
        }

        private static void encode(RegistryFriendlyByteBuf buf, DuplicateFigurePayload payload) {
            buf.writeVarInt(payload.sourceEntityId());
            ModelAppearanceConfig.STREAM_CODEC.encode(buf, payload.config());
            buf.writeFloat(payload.yaw());
            buf.writeUtf(payload.emoteId(), MAX_EMOTE_ID_LENGTH);
            buf.writeBoolean(payload.emoteLoop());
            buf.writeFloat(payload.emoteSpeed());
            buf.writeBoolean(payload.physicsActive());
            buf.writeBoolean(payload.ragdolled());
        }

        private static DuplicateFigurePayload decode(RegistryFriendlyByteBuf buf) {
            int sourceEntityId = buf.readVarInt();
            ModelAppearanceConfig config = ModelAppearanceConfig.STREAM_CODEC.decode(buf);
            float yaw = buf.readFloat();
            String emoteId = buf.readUtf(MAX_EMOTE_ID_LENGTH);
            boolean emoteLoop = buf.readBoolean();
            float emoteSpeed = buf.readFloat();
            boolean physicsActive = buf.readBoolean();
            boolean ragdolled = buf.readBoolean();
            return new DuplicateFigurePayload(
                    sourceEntityId, config, yaw,
                    emoteId, emoteLoop, emoteSpeed,
                    physicsActive, ragdolled
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SyncAllFiguresEmotePayload(
            int sourceEntityId,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean restartEmote
    ) implements CustomPacketPayload {
        public static final Type<SyncAllFiguresEmotePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "sync_all_figures_emote"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncAllFiguresEmotePayload> STREAM_CODEC =
                StreamCodec.of(SyncAllFiguresEmotePayload::encode, SyncAllFiguresEmotePayload::decode);

        public SyncAllFiguresEmotePayload {
            emoteId = GModFigureEntity.sanitizeEmoteId(emoteId);
            emoteSpeed = GModFigureEntity.sanitizeEmoteSpeed(emoteSpeed);
        }

        private static void encode(RegistryFriendlyByteBuf buf, SyncAllFiguresEmotePayload payload) {
            buf.writeVarInt(payload.sourceEntityId());
            buf.writeUtf(payload.emoteId(), MAX_EMOTE_ID_LENGTH);
            buf.writeBoolean(payload.emoteLoop());
            buf.writeFloat(payload.emoteSpeed());
            buf.writeBoolean(payload.restartEmote());
        }

        private static SyncAllFiguresEmotePayload decode(RegistryFriendlyByteBuf buf) {
            int sourceEntityId = buf.readVarInt();
            String emoteId = buf.readUtf(MAX_EMOTE_ID_LENGTH);
            boolean emoteLoop = buf.readBoolean();
            float emoteSpeed = buf.readFloat();
            boolean restartEmote = buf.readBoolean();
            return new SyncAllFiguresEmotePayload(
                    sourceEntityId, emoteId, emoteLoop, emoteSpeed, restartEmote
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record DeleteFigurePayload(int entityId)
            implements CustomPacketPayload {
        public static final Type<DeleteFigurePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "delete_figure"));

        public static final StreamCodec<RegistryFriendlyByteBuf, DeleteFigurePayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, DeleteFigurePayload::entityId,
                        DeleteFigurePayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ConfigureNextbotPayload(int entityId, NextbotConfig config)
            implements CustomPacketPayload {
        public static final Type<ConfigureNextbotPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "configure_nextbot"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ConfigureNextbotPayload> STREAM_CODEC =
                StreamCodec.of(ConfigureNextbotPayload::encode, ConfigureNextbotPayload::decode);

        public ConfigureNextbotPayload {
            config = (config != null ? config : NextbotConfig.DEFAULT).sanitized();
        }

        private static void encode(RegistryFriendlyByteBuf buf, ConfigureNextbotPayload payload) {
            NextbotConfig cfg = payload.config();
            buf.writeVarInt(payload.entityId());
            buf.writeUtf(cfg.nextbotId(), MAX_EMOTE_ID_LENGTH);
            buf.writeBoolean(cfg.chaseEnabled());
            buf.writeFloat(cfg.speed());
            buf.writeFloat(cfg.scale());
            buf.writeFloat(cfg.chaseRange());
            buf.writeBoolean(cfg.attackEnabled());
            buf.writeFloat(cfg.attackDamage());
            buf.writeBoolean(cfg.canJump());
            buf.writeFloat(cfg.jumpPower());
            buf.writeBoolean(cfg.soundEnabled());
            buf.writeFloat(cfg.soundVolume());
            buf.writeFloat(cfg.soundRange());
        }

        private static ConfigureNextbotPayload decode(RegistryFriendlyByteBuf buf) {
            int entityId = buf.readVarInt();
            String id = buf.readUtf(MAX_EMOTE_ID_LENGTH);
            boolean chaseEnabled = buf.readBoolean();
            float speed = buf.readFloat();
            float scale = buf.readFloat();
            float chaseRange = buf.readFloat();
            boolean attackEnabled = buf.readBoolean();
            float attackDamage = buf.readFloat();
            boolean canJump = buf.readBoolean();
            float jumpPower = buf.readFloat();
            boolean soundEnabled = buf.readBoolean();
            float soundVolume = buf.readFloat();
            float soundRange = buf.readFloat();
            NextbotConfig cfg = new NextbotConfig(
                    id, chaseEnabled, speed, scale, chaseRange,
                    attackEnabled, attackDamage, canJump, jumpPower,
                    soundEnabled, soundVolume, soundRange
            ).sanitized();
            return new ConfigureNextbotPayload(entityId, cfg);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SpawnNextbotPayload(String nextbotId, double x, double y, double z)
            implements CustomPacketPayload {
        public static final Type<SpawnNextbotPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "spawn_nextbot"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SpawnNextbotPayload> STREAM_CODEC =
                StreamCodec.of(SpawnNextbotPayload::encode, SpawnNextbotPayload::decode);

        public SpawnNextbotPayload {
            nextbotId = NextbotConfig.sanitizeId(nextbotId);
            x = Double.isFinite(x) ? x : 0.0;
            y = Double.isFinite(y) ? y : 0.0;
            z = Double.isFinite(z) ? z : 0.0;
        }

        private static void encode(RegistryFriendlyByteBuf buf, SpawnNextbotPayload payload) {
            buf.writeUtf(payload.nextbotId(), MAX_EMOTE_ID_LENGTH);
            buf.writeDouble(payload.x());
            buf.writeDouble(payload.y());
            buf.writeDouble(payload.z());
        }

        private static SpawnNextbotPayload decode(RegistryFriendlyByteBuf buf) {
            return new SpawnNextbotPayload(
                    buf.readUtf(MAX_EMOTE_ID_LENGTH),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readDouble()
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record DeleteNextbotPayload(int entityId)
            implements CustomPacketPayload {
        public static final Type<DeleteNextbotPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "delete_nextbot"));

        public static final StreamCodec<RegistryFriendlyByteBuf, DeleteNextbotPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, DeleteNextbotPayload::entityId,
                        DeleteNextbotPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record GravityGunActionPayload(int actionOrdinal, float value)
            implements CustomPacketPayload {
        public static final Type<GravityGunActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "gravity_gun_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, GravityGunActionPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, GravityGunActionPayload::actionOrdinal,
                        ByteBufCodecs.FLOAT, GravityGunActionPayload::value,
                        GravityGunActionPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record DespawnFiguresPayload(int modeOrdinal, float radius)
            implements CustomPacketPayload {
        public static final Type<DespawnFiguresPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "despawn_figures"));

        public static final StreamCodec<RegistryFriendlyByteBuf, DespawnFiguresPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, DespawnFiguresPayload::modeOrdinal,
                        ByteBufCodecs.FLOAT, DespawnFiguresPayload::radius,
                        DespawnFiguresPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SyncGravityBeamPayload(UUID holderId, int targetEntityId, float holdDistance)
            implements CustomPacketPayload {
        public static final Type<SyncGravityBeamPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "sync_gravity_beam"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncGravityBeamPayload> STREAM_CODEC =
                StreamCodec.composite(
                        UUIDUtil.STREAM_CODEC, SyncGravityBeamPayload::holderId,
                        ByteBufCodecs.VAR_INT, SyncGravityBeamPayload::targetEntityId,
                        ByteBufCodecs.FLOAT, SyncGravityBeamPayload::holdDistance,
                        SyncGravityBeamPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SyncModelRotationsC2SPayload(Map<String, Float> rotations)
            implements CustomPacketPayload {
        public static final Type<SyncModelRotationsC2SPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "sync_model_rotations_c2s"));

        private static final int MAX_KEY_LENGTH = 256;

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncModelRotationsC2SPayload> STREAM_CODEC =
                StreamCodec.of(SyncModelRotationsC2SPayload::encode, SyncModelRotationsC2SPayload::decode);

        public SyncModelRotationsC2SPayload {
            if (rotations == null || rotations.isEmpty()) {
                rotations = Map.of();
            } else {
                Map<String, Float> copy = new LinkedHashMap<>(Math.min(rotations.size(), ModelRotationStore.MAX_ENTRIES));
                for (Map.Entry<String, Float> entry : rotations.entrySet()) {
                    if (copy.size() >= ModelRotationStore.MAX_ENTRIES) {
                        break;
                    }
                    if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                        copy.put(entry.getKey(), ModelAppearanceConfig.wrapYawOffset(entry.getValue()));
                    }
                }
                rotations = copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
            }
        }

        private static void encode(RegistryFriendlyByteBuf buf, SyncModelRotationsC2SPayload payload) {
            Map<String, Float> map = payload != null && payload.rotations() != null ? payload.rotations() : Map.of();
            int count = Math.min(map.size(), ModelRotationStore.MAX_ENTRIES);
            buf.writeVarInt(count);
            int written = 0;
            for (Map.Entry<String, Float> entry : map.entrySet()) {
                if (written++ >= count) {
                    break;
                }
                buf.writeUtf(entry.getKey(), MAX_KEY_LENGTH);
                buf.writeFloat(entry.getValue());
            }
        }

        private static SyncModelRotationsC2SPayload decode(RegistryFriendlyByteBuf buf) {
            int count = buf.readVarInt();
            if (count < 0 || count > ModelRotationStore.MAX_ENTRIES) {
                throw new DecoderException("Model rotation map exceeds max entries: " + count);
            }
            Map<String, Float> map = new LinkedHashMap<>(count);
            for (int i = 0; i < count; i++) {
                String key = buf.readUtf(MAX_KEY_LENGTH);
                float val = buf.readFloat();
                map.put(key, val);
            }
            return new SyncModelRotationsC2SPayload(map);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SyncModelRotationS2CPayload(String modelId, float yawOffsetDeg)
            implements CustomPacketPayload {
        public static final Type<SyncModelRotationS2CPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "sync_model_rotation_s2c"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncModelRotationS2CPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(256), SyncModelRotationS2CPayload::modelId,
                        ByteBufCodecs.FLOAT, SyncModelRotationS2CPayload::yawOffsetDeg,
                        SyncModelRotationS2CPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SyncFigurePhysicsHintPayload(int entityId, CompoundTag shapeTag)
            implements CustomPacketPayload {
        public static final Type<SyncFigurePhysicsHintPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "sync_figure_physics_hint"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncFigurePhysicsHintPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, SyncFigurePhysicsHintPayload::entityId,
                        ByteBufCodecs.COMPOUND_TAG, SyncFigurePhysicsHintPayload::shapeTag,
                        SyncFigurePhysicsHintPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record GiveOrUpdateWeaponPayload(GModWeaponConfig config, boolean giveNewIfNotHolding)
            implements CustomPacketPayload {
        public static final Type<GiveOrUpdateWeaponPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "give_or_update_weapon"));

        public static final StreamCodec<RegistryFriendlyByteBuf, GiveOrUpdateWeaponPayload> STREAM_CODEC =
                StreamCodec.composite(
                        GModWeaponConfig.STREAM_CODEC, GiveOrUpdateWeaponPayload::config,
                        ByteBufCodecs.BOOL, GiveOrUpdateWeaponPayload::giveNewIfNotHolding,
                        GiveOrUpdateWeaponPayload::new
                );

        public GiveOrUpdateWeaponPayload {
            config = config != null ? config : GModWeaponConfig.DEFAULT;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record WeaponActionPayload(
            boolean mainHand,
            WeaponAnimSlot slot,
            String explicitSequence,
            boolean triggerGameplay
    ) implements CustomPacketPayload {
        public static final Type<WeaponActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "weapon_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, WeaponActionPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.BOOL, WeaponActionPayload::mainHand,
                        WeaponAnimSlot.STREAM_CODEC, WeaponActionPayload::slot,
                        ByteBufCodecs.stringUtf8(256), WeaponActionPayload::explicitSequence,
                        ByteBufCodecs.BOOL, WeaponActionPayload::triggerGameplay,
                        WeaponActionPayload::new
                );

        public WeaponActionPayload {
            slot = slot != null ? slot : WeaponAnimSlot.CUSTOM;
            explicitSequence = sanitizeSequence(explicitSequence);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record WeaponAnimSyncPayload(
            int entityId,
            boolean mainHand,
            WeaponAnimSlot slot,
            String explicitSequence
    ) implements CustomPacketPayload {
        public static final Type<WeaponAnimSyncPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "weapon_anim_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, WeaponAnimSyncPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, WeaponAnimSyncPayload::entityId,
                        ByteBufCodecs.BOOL, WeaponAnimSyncPayload::mainHand,
                        WeaponAnimSlot.STREAM_CODEC, WeaponAnimSyncPayload::slot,
                        ByteBufCodecs.stringUtf8(256), WeaponAnimSyncPayload::explicitSequence,
                        WeaponAnimSyncPayload::new
                );

        public WeaponAnimSyncPayload {
            slot = slot != null ? slot : WeaponAnimSlot.CUSTOM;
            explicitSequence = sanitizeSequence(explicitSequence);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record StartEmotePayload(String emoteId, float facingYaw)
            implements CustomPacketPayload {
        public static final Type<StartEmotePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "start_emote"));

        public static final StreamCodec<RegistryFriendlyByteBuf, StartEmotePayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(MAX_EMOTE_ID_LENGTH), StartEmotePayload::emoteId,
                        ByteBufCodecs.FLOAT, StartEmotePayload::facingYaw,
                        StartEmotePayload::new
                );

        public StartEmotePayload {
            emoteId = sanitizeEmoteId(emoteId);
            facingYaw = sanitizeYaw(facingYaw);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record StopEmotePayload()
            implements CustomPacketPayload {
        public static final Type<StopEmotePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "stop_emote"));

        public static final StreamCodec<RegistryFriendlyByteBuf, StopEmotePayload> STREAM_CODEC =
                StreamCodec.unit(new StopEmotePayload());

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UpdateEmoteFacingPayload(float facingYaw)
            implements CustomPacketPayload {
        public static final Type<UpdateEmoteFacingPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "update_emote_facing"));

        public static final StreamCodec<RegistryFriendlyByteBuf, UpdateEmoteFacingPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.FLOAT, UpdateEmoteFacingPayload::facingYaw,
                        UpdateEmoteFacingPayload::new
                );

        public UpdateEmoteFacingPayload {
            facingYaw = sanitizeYaw(facingYaw);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record EmoteStateSyncPayload(
            int entityId,
            String emoteId,
            float facingYaw,
            float elapsedSeconds,
            boolean active
    ) implements CustomPacketPayload {
        public static final Type<EmoteStateSyncPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "emote_state_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, EmoteStateSyncPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, EmoteStateSyncPayload::entityId,
                        ByteBufCodecs.stringUtf8(MAX_EMOTE_ID_LENGTH), EmoteStateSyncPayload::emoteId,
                        ByteBufCodecs.FLOAT, EmoteStateSyncPayload::facingYaw,
                        ByteBufCodecs.FLOAT, EmoteStateSyncPayload::elapsedSeconds,
                        ByteBufCodecs.BOOL, EmoteStateSyncPayload::active,
                        EmoteStateSyncPayload::new
                );

        public EmoteStateSyncPayload {
            emoteId = sanitizeEmoteId(emoteId);
            facingYaw = sanitizeYaw(facingYaw);
            elapsedSeconds = Float.isFinite(elapsedSeconds) && elapsedSeconds > 0.0f ? elapsedSeconds : 0.0f;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record MobRagdollSyncPayload(
            int entityId,
            boolean active,
            boolean held,
            float qx, float qy, float qz, float qw,
            float velX, float velY, float velZ,
            float angVelX, float angVelY, float angVelZ,
            float supportDownY,
            float localComY,
            float recoveryProgress
    ) implements CustomPacketPayload {
        public static final Type<MobRagdollSyncPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(GModModelsMod.MOD_ID, "mob_ragdoll_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, MobRagdollSyncPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeVarInt(p.entityId);
                            buf.writeBoolean(p.active);
                            buf.writeBoolean(p.held);
                            buf.writeFloat(p.qx);
                            buf.writeFloat(p.qy);
                            buf.writeFloat(p.qz);
                            buf.writeFloat(p.qw);
                            buf.writeFloat(p.velX);
                            buf.writeFloat(p.velY);
                            buf.writeFloat(p.velZ);
                            buf.writeFloat(p.angVelX);
                            buf.writeFloat(p.angVelY);
                            buf.writeFloat(p.angVelZ);
                            buf.writeFloat(p.supportDownY);
                            buf.writeFloat(p.localComY);
                            buf.writeFloat(p.recoveryProgress);
                        },
                        buf -> new MobRagdollSyncPayload(
                                buf.readVarInt(),
                                buf.readBoolean(),
                                buf.readBoolean(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readFloat()
                        )
                );

        public MobRagdollSyncPayload {
            qx = Float.isFinite(qx) ? qx : 0.0f;
            qy = Float.isFinite(qy) ? qy : 0.0f;
            qz = Float.isFinite(qz) ? qz : 0.0f;
            qw = Float.isFinite(qw) ? qw : 1.0f;
            velX = Float.isFinite(velX) ? velX : 0.0f;
            velY = Float.isFinite(velY) ? velY : 0.0f;
            velZ = Float.isFinite(velZ) ? velZ : 0.0f;
            angVelX = Float.isFinite(angVelX) ? angVelX : 0.0f;
            angVelY = Float.isFinite(angVelY) ? angVelY : 0.0f;
            angVelZ = Float.isFinite(angVelZ) ? angVelZ : 0.0f;
            supportDownY = Float.isFinite(supportDownY) && supportDownY >= 0.0f ? supportDownY : 0.5f;
            localComY = Float.isFinite(localComY) && localComY >= 0.0f ? localComY : 0.5f;
            recoveryProgress = Float.isFinite(recoveryProgress) ? Math.max(0.0f, Math.min(1.0f, recoveryProgress)) : 0.0f;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static String sanitizeSequence(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.length() > 256 ? trimmed.substring(0, 256) : trimmed;
    }

    private static String sanitizeEmoteId(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.length() > MAX_EMOTE_ID_LENGTH ? trimmed.substring(0, MAX_EMOTE_ID_LENGTH) : trimmed;
    }

    private static float sanitizeYaw(float yaw) {
        return Float.isFinite(yaw) ? yaw : 0.0f;
    }
}
