package com.gmodmodels.client.input;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.IGModModelEntity;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.client.api.ClientRendererRegistry;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IClientModelRenderer;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.client.emote.ClientEmoteController;
import com.gmodmodels.client.gui.EmoteWheelScreen;
import com.gmodmodels.client.gui.FigureEditorScreen;
import com.gmodmodels.client.gui.GModModelScreen;
import com.gmodmodels.client.gui.NextbotBrowserScreen;
import com.gmodmodels.client.gui.NextbotConfigScreen;
import com.gmodmodels.client.gui.WorkshopImportScreen;
import com.gmodmodels.client.nextbot.ClientNextbotAudioController;
import com.gmodmodels.client.ragdoll.ClientMobRagdollController;
import com.gmodmodels.client.render.GModNextbotRenderer;
import com.gmodmodels.client.weapon.ClientWeaponAnimController;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.entity.GModNextbotEntity;
import com.gmodmodels.common.gravity.GravityBeamTracker;
import com.gmodmodels.common.item.GModGravityGunItem;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.registry.ModAttachments;
import com.gmodmodels.common.registry.ModEntities;
import com.gmodmodels.common.weapon.WeaponAnimationMap;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.config.ModelRotationStore;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;

/**
 * Client-side input, keybindings, mouse scroll/click hooks, entity renderer binding, and bridge registration.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class GModClientInputEvents {
    public static final String KEY_CATEGORY = "key.categories.gmodmodels";
    public static final KeyMapping OPEN_SELECTOR_KEY = new KeyMapping(
            "key.gmodmodels.open_selector",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_G,
            KEY_CATEGORY
    );
    public static final KeyMapping UNDO_SPAWN_KEY = new KeyMapping(
            "key.gmodmodels.undo_spawn",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_Z,
            KEY_CATEGORY
    );
    public static final KeyMapping DESPAWN_TARGET_KEY = new KeyMapping(
            "key.gmodmodels.despawn_target",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_X,
            KEY_CATEGORY
    );
    public static final KeyMapping KEY_WEAPON_RELOAD = new KeyMapping(
            "key.gmodmodels.weapon_reload",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_R,
            KEY_CATEGORY
    );
    public static final KeyMapping KEY_WEAPON_INSPECT = new KeyMapping(
            "key.gmodmodels.weapon_inspect",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_V,
            KEY_CATEGORY
    );
    public static final KeyMapping KEY_WEAPON_CYCLE_ANIM = new KeyMapping(
            "key.gmodmodels.weapon_cycle_anim",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_B,
            KEY_CATEGORY
    );
    public static final KeyMapping KEY_WEAPON_HOLSTER = new KeyMapping(
            "key.gmodmodels.weapon_holster",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_H,
            KEY_CATEGORY
    );
    public static final KeyMapping KEY_WEAPON_LUNGE = new KeyMapping(
            "key.gmodmodels.weapon_lunge",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_N,
            KEY_CATEGORY
    );
    public static final KeyMapping KEY_EMOTE_WHEEL = new KeyMapping(
            "key.gmodmodels.emote_wheel",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_K,
            KEY_CATEGORY
    );

    private static boolean pendingModelRotationSync;
    private static volatile String selectedNextbotId = "";

    private GModClientInputEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        ModLanguageManager.ensureInstalled();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.getConnection() != null && pendingModelRotationSync) {
            pendingModelRotationSync = false;
            var snapshot = ModelRotationStore.getInstance().snapshot();
            if (!snapshot.isEmpty()) {
                PacketDistributor.sendToServer(new ModNetworking.SyncModelRotationsC2SPayload(snapshot));
            }
        }
        if (mc.level != null) {
            ClientWeaponAnimController.getInstance().tickLevelPlayers(mc.level);
        }
        ClientEmoteController.getInstance().tick(mc);
        ClientNextbotAudioController.getInstance().tick(mc);
        if (mc.player == null || mc.screen != null) {
            return;
        }
        while (KEY_EMOTE_WHEEL.consumeClick()) {
            EmoteWheelScreen.open();
        }
        while (OPEN_SELECTOR_KEY.consumeClick()) {
            InteractionHand heldWeaponHand = findHeldWeaponHand(mc.player);
            if (heldWeaponHand != null) {
                GModWeaponConfig heldConfig = GModWeaponItem.getConfig(mc.player.getItemInHand(heldWeaponHand));
                mc.setScreen(GModModelScreen.openForWeapon(heldConfig.modelId()));
                continue;
            }
            ModelAppearanceConfig current = ModAttachments.getPlayerAppearance(mc.player);
            if (!isWorkshopSetupCompleted()) {
                mc.setScreen(new WorkshopImportScreen(current, null, 0.0f, false));
            } else {
                mc.setScreen(new GModModelScreen(null, current, 0.0f));
            }
        }
        while (UNDO_SPAWN_KEY.consumeClick()) {
            PacketDistributor.sendToServer(
                    new ModNetworking.DespawnFiguresPayload(ModNetworking.DespawnMode.UNDO_LAST.ordinal(), 0.0f));
        }
        while (DESPAWN_TARGET_KEY.consumeClick()) {
            PacketDistributor.sendToServer(
                    new ModNetworking.GravityGunActionPayload(
                            ModNetworking.GravityGunAction.DESPAWN_TARGET_OR_HELD.ordinal(), 0.0f));
        }
        while (KEY_WEAPON_RELOAD.consumeClick()) {
            InteractionHand hand = findHeldWeaponHand(mc.player);
            if (hand == null) {
                continue;
            }
            GModWeaponConfig cfg = GModWeaponItem.getConfig(mc.player.getItemInHand(hand));
            if (!cfg.isConfigured()) {
                continue;
            }
            WeaponAnimSlot slot = resolveReloadSlot(cfg);
            ClientWeaponAnimController.getInstance().triggerLocalAction(mc.player, hand, slot, "");
            ModNetworking.sendWeaponAction(hand, slot, "", false);
        }
        while (KEY_WEAPON_INSPECT.consumeClick()) {
            InteractionHand hand = findHeldWeaponHand(mc.player);
            if (hand == null) {
                continue;
            }
            GModWeaponConfig cfg = GModWeaponItem.getConfig(mc.player.getItemInHand(hand));
            if (!cfg.isConfigured()) {
                continue;
            }
            WeaponAnimSlot slot = resolveInspectSlot(cfg);
            ClientWeaponAnimController.getInstance().triggerLocalAction(mc.player, hand, slot, "");
            ModNetworking.sendWeaponAction(hand, slot, "", false);
        }
        while (KEY_WEAPON_CYCLE_ANIM.consumeClick()) {
            InteractionHand hand = findHeldWeaponHand(mc.player);
            if (hand == null) {
                continue;
            }
            GModWeaponConfig cfg = GModWeaponItem.getConfig(mc.player.getItemInHand(hand));
            if (!cfg.isConfigured()) {
                continue;
            }
            String seq = ClientWeaponAnimController.getInstance().cycleLocalSequence(mc.player, hand);
            if (seq != null && !seq.isBlank()) {
                ModNetworking.sendWeaponAction(hand, WeaponAnimSlot.CUSTOM, seq, false);
                mc.player.displayClientMessage(
                        Component.translatable("actionbar.gmodmodels.weapon.anim", seq), true);
            }
        }
        while (KEY_WEAPON_HOLSTER.consumeClick()) {
            InteractionHand hand = findHeldWeaponHand(mc.player);
            if (hand == null) {
                continue;
            }
            GModWeaponConfig cfg = GModWeaponItem.getConfig(mc.player.getItemInHand(hand));
            if (!cfg.isConfigured()) {
                continue;
            }
            ClientWeaponAnimController.getInstance().triggerLocalAction(mc.player, hand, WeaponAnimSlot.HOLSTER, "");
            ModNetworking.sendWeaponAction(hand, WeaponAnimSlot.HOLSTER, "", false);
        }
        while (KEY_WEAPON_LUNGE.consumeClick()) {
            InteractionHand hand = findHeldWeaponHand(mc.player);
            if (hand == null) {
                continue;
            }
            GModWeaponConfig cfg = GModWeaponItem.getConfig(mc.player.getItemInHand(hand));
            if (!cfg.isConfigured() || !cfg.isMelee()) {
                continue;
            }
            ClientWeaponAnimController.getInstance().triggerLocalAction(mc.player, hand, WeaponAnimSlot.LUNGE, "");
            ModNetworking.sendWeaponAction(hand, WeaponAnimSlot.LUNGE, "", true);
        }
    }

    @SubscribeEvent
    public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) {
            return;
        }
        if (!(mc.player.getMainHandItem().getItem() instanceof GModGravityGunItem)) {
            return;
        }
        if (!GravityBeamTracker.isPlayerHolding(mc.player.getUUID())) {
            return;
        }
        double delta = event.getScrollDeltaY();
        if (delta == 0.0) {
            return;
        }
        event.setCanceled(true);
        ModNetworking.GravityGunAction action = mc.player.isShiftKeyDown()
                ? ModNetworking.GravityGunAction.ROTATE_YAW
                : ModNetworking.GravityGunAction.ADJUST_DISTANCE;
        PacketDistributor.sendToServer(new ModNetworking.GravityGunActionPayload(action.ordinal(), (float) delta));
    }

    @SubscribeEvent
    public static void onLeftClickEmpty(PlayerInteractEvent.LeftClickEmpty event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || event.getEntity() != mc.player || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        ItemStack mainHand = mc.player.getMainHandItem();
        if (mainHand.getItem() instanceof GModGravityGunItem) {
            PacketDistributor.sendToServer(new ModNetworking.GravityGunActionPayload(
                    ModNetworking.GravityGunAction.PUNT.ordinal(), 0.0f));
        } else if (mainHand.getItem() instanceof GModWeaponItem) {
            GModWeaponConfig config = GModWeaponItem.getConfig(mainHand);
            if (config.isConfigured() && config.isMelee()) {
                WeaponAnimSlot slot = mc.player.isCrouching()
                        ? WeaponAnimSlot.CROUCH_ATTACK
                        : WeaponAnimSlot.PRIMARY_ATTACK;
                ClientWeaponAnimController.getInstance()
                        .triggerLocalAction(mc.player, InteractionHand.MAIN_HAND, slot, "");
                ModNetworking.sendWeaponAction(InteractionHand.MAIN_HAND, slot, "", false);
            }
        }
    }

    @SubscribeEvent
    public static void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        if (!event.getLevel().isClientSide()
                || event.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || event.getEntity() != mc.player || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        ItemStack mainHand = mc.player.getMainHandItem();
        if (mainHand.getItem() instanceof GModWeaponItem) {
            GModWeaponConfig config = GModWeaponItem.getConfig(mainHand);
            if (config.isConfigured() && config.isMelee()) {
                WeaponAnimSlot slot = mc.player.isCrouching()
                        ? WeaponAnimSlot.CROUCH_ATTACK
                        : WeaponAnimSlot.PRIMARY_ATTACK;
                ClientWeaponAnimController.getInstance()
                        .triggerLocalAction(mc.player, InteractionHand.MAIN_HAND, slot, "");
                ModNetworking.sendWeaponAction(InteractionHand.MAIN_HAND, slot, "", false);
            }
        }
    }

    @SubscribeEvent
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        pendingModelRotationSync = true;
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        pendingModelRotationSync = false;
        GravityBeamTracker.clear();
        ClientWeaponAnimController.getInstance().clearAll();
        ClientEmoteController.getInstance().clearAll();
        ClientNextbotAudioController.getInstance().clearAll();
        GModNextbotRenderer.invalidateTextures();
    }

    private static @Nullable InteractionHand findHeldWeaponHand(Player player) {
        if (player.getMainHandItem().getItem() instanceof GModWeaponItem) {
            return InteractionHand.MAIN_HAND;
        }
        if (player.getOffhandItem().getItem() instanceof GModWeaponItem) {
            return InteractionHand.OFF_HAND;
        }
        return null;
    }

    private static @Nullable WeaponAnimationMap getWeaponAnimMap(String modelId) {
        ISourceModelManager manager = SourceModelRegistry.get();
        return manager != null && modelId != null && !modelId.isBlank()
                ? manager.getWeaponAnimationMap(modelId)
                : null;
    }

    private static WeaponAnimSlot resolveReloadSlot(GModWeaponConfig config) {
        WeaponAnimationMap animMap = getWeaponAnimMap(config.modelId());
        if (animMap != null && animMap.hasSlot(WeaponAnimSlot.RELOAD)) {
            return WeaponAnimSlot.RELOAD;
        }
        if (config.isMelee()) {
            if (animMap != null && animMap.hasSlot(WeaponAnimSlot.INSPECT)) {
                return WeaponAnimSlot.INSPECT;
            }
            if (animMap != null && animMap.hasSlot(WeaponAnimSlot.DRAW)) {
                return WeaponAnimSlot.DRAW;
            }
            return WeaponAnimSlot.INSPECT;
        }
        return WeaponAnimSlot.RELOAD;
    }

    private static WeaponAnimSlot resolveInspectSlot(GModWeaponConfig config) {
        WeaponAnimationMap animMap = getWeaponAnimMap(config.modelId());
        if (animMap == null || animMap.hasSlot(WeaponAnimSlot.INSPECT)) {
            return WeaponAnimSlot.INSPECT;
        }
        return WeaponAnimSlot.DRAW;
    }

    private static boolean isWorkshopSetupCompleted() {
        try {
            return ModClientConfig.workshopSetupCompleted.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return true;
        }
    }

    @EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModBusEvents {
        private ModBusEvents() {
        }

        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(OPEN_SELECTOR_KEY);
            event.register(UNDO_SPAWN_KEY);
            event.register(DESPAWN_TARGET_KEY);
            event.register(KEY_WEAPON_RELOAD);
            event.register(KEY_WEAPON_INSPECT);
            event.register(KEY_WEAPON_CYCLE_ANIM);
            event.register(KEY_WEAPON_HOLSTER);
            event.register(KEY_WEAPON_LUNGE);
            event.register(KEY_EMOTE_WHEEL);
        }

        @SubscribeEvent
        public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
            event.<Entity>registerEntityRenderer(ModEntities.GMOD_FIGURE.get(), ctx -> {
                IClientModelRenderer renderer = ClientRendererRegistry.get();
                if (renderer == null) {
                    throw new IllegalStateException("ClientRendererRegistry has not been initialized");
                }
                return renderer.createFigureRenderer(ctx);
            });
            event.registerEntityRenderer(ModEntities.GMOD_PROJECTILE.get(), ctx -> {
                IClientModelRenderer renderer = ClientRendererRegistry.get();
                if (renderer == null) {
                    throw new IllegalStateException("ClientRendererRegistry has not been initialized");
                }
                return renderer.createProjectileRenderer(ctx);
            });
            event.registerEntityRenderer(ModEntities.GMOD_NEXTBOT.get(), GModNextbotRenderer::new);
        }

        @SubscribeEvent
        public static void onRegisterClientReloadListeners(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) rm -> GModNextbotRenderer.invalidateTextures());
        }

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            GModClientBridgeRegistry.register(new ClientBridgeImpl());
        }
    }

    private static final class ClientBridgeImpl implements IGModClientBridge {
        @Override
        public void openModelSelectorScreen(@Nullable Integer entityId, ModelAppearanceConfig initialConfig) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) {
                return;
            }
            float yaw = 0.0f;
            if (entityId != null && mc.level != null) {
                Entity target = mc.level.getEntity(entityId);
                if (target instanceof IGModModelEntity modelEntity) {
                    yaw = modelEntity.getModelYaw();
                }
            }
            mc.setScreen(new GModModelScreen(entityId, initialConfig, yaw));
        }

        @Override
        public ModelAppearanceConfig getPlayerAppearance(Player player) {
            return ModAttachments.getPlayerAppearance(player);
        }

        @Override
        public void sendUpdatePlayerAppearance(ModelAppearanceConfig config) {
            PacketDistributor.sendToServer(new ModNetworking.SetPlayerAppearancePayload(config));
        }

        @Override
        public void sendSpawnFigure(ModelAppearanceConfig config) {
            PacketDistributor.sendToServer(new ModNetworking.SpawnFigurePayload(config));
        }

        @Override
        public void openFigureEditorScreen(int entityId) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                return;
            }
            if (mc.level.getEntity(entityId) instanceof GModFigureEntity) {
                mc.setScreen(new FigureEditorScreen(entityId));
            }
        }

        @Override
        public void openNextbotConfigScreen(int entityId) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                return;
            }
            if (mc.level.getEntity(entityId) instanceof GModNextbotEntity) {
                mc.setScreen(new NextbotConfigScreen(entityId));
            }
        }

        @Override
        public void openNextbotBrowserScreen() {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) {
                return;
            }
            mc.setScreen(new NextbotBrowserScreen());
        }

        @Override
        public String getSelectedNextbotId() {
            return selectedNextbotId;
        }

        @Override
        public void setSelectedNextbotId(String id) {
            selectedNextbotId = id != null ? id.trim().toLowerCase(Locale.ROOT) : "";
        }

        @Override
        public void sendUpdateFigure(int entityId, ModelAppearanceConfig config, float yaw) {
            PacketDistributor.sendToServer(new ModNetworking.UpdateFigurePayload(entityId, config, yaw));
        }

        @Override
        public void sendConfigureFigure(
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
            ModNetworking.sendConfigureFigure(
                    entityId,
                    config,
                    yaw,
                    applyYaw,
                    emoteId,
                    emoteLoop,
                    emoteSpeed,
                    restartEmote,
                    physicsActive,
                    ragdollAction
            );
        }

        @Override
        public void sendDuplicateFigure(
                int sourceEntityId,
                ModelAppearanceConfig config,
                float yaw,
                String emoteId,
                boolean emoteLoop,
                float emoteSpeed,
                boolean physicsActive,
                boolean ragdolled
        ) {
            ModNetworking.sendDuplicateFigure(
                    sourceEntityId,
                    config,
                    yaw,
                    emoteId,
                    emoteLoop,
                    emoteSpeed,
                    physicsActive,
                    ragdolled
            );
        }

        @Override
        public void sendSyncAllFiguresEmote(
                int sourceEntityId,
                String emoteId,
                boolean emoteLoop,
                float emoteSpeed,
                boolean restartEmote
        ) {
            ModNetworking.sendSyncAllFiguresEmote(
                    sourceEntityId,
                    emoteId,
                    emoteLoop,
                    emoteSpeed,
                    restartEmote
            );
        }

        @Override
        public void sendDeleteFigure(int entityId) {
            PacketDistributor.sendToServer(new ModNetworking.DeleteFigurePayload(entityId));
        }

        @Override
        public void openWeaponConfigScreen(String modelId) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) {
                return;
            }
            mc.setScreen(GModModelScreen.openForWeapon(modelId));
        }

        @Override
        public void onWeaponAnimSync(int entityId, InteractionHand hand, WeaponAnimSlot slot, String explicitSequence) {
            ClientWeaponAnimController.getInstance().onAnimSync(entityId, hand, slot, explicitSequence);
        }

        @Override
        public void sendGiveOrUpdateWeapon(GModWeaponConfig config, boolean giveNewIfNotHolding) {
            ModNetworking.sendGiveOrUpdateWeapon(config, giveNewIfNotHolding);
        }

        @Override
        public void sendWeaponAction(InteractionHand hand, WeaponAnimSlot slot, String explicitSequence, boolean triggerGameplay) {
            ModNetworking.sendWeaponAction(hand, slot, explicitSequence, triggerGameplay);
        }

        @Override
        public void onEmoteStateSync(int entityId, String emoteId, float facingYaw, float elapsedSeconds, boolean active) {
            ClientEmoteController.getInstance().onRemoteEmoteSync(entityId, emoteId, facingYaw, elapsedSeconds, active);
        }

        @Override
        public void openEmoteWheelScreen() {
            EmoteWheelScreen.open();
        }

        @Override
        public void onMobRagdollSync(
                int entityId,
                boolean active,
                boolean held,
                float qx, float qy, float qz, float qw,
                float velX, float velY, float velZ,
                float angVelX, float angVelY, float angVelZ,
                float supportDownY,
                float localComY,
                float recoveryProgress
        ) {
            ClientMobRagdollController.getInstance().onSync(
                    entityId, active, held,
                    qx, qy, qz, qw,
                    velX, velY, velZ,
                    angVelX, angVelY, angVelZ,
                    supportDownY, localComY, recoveryProgress
            );
        }
    }
}
