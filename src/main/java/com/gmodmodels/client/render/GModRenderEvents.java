package com.gmodmodels.client.render;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.animation.EmoteRetargeter;
import com.gmodmodels.animation.SourceHandAttachmentResolver;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.api.ClientRendererRegistry;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.client.emote.ClientEmoteController;
import com.gmodmodels.client.emote.EmoteCameraController;
import com.gmodmodels.client.weapon.ClientWeaponAnimController;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.UseAnim;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RenderArmEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Client-side render event hooks replacing vanilla player and first-person arm rendering
 * when an active Source Engine playermodel is configured.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class GModRenderEvents {
    private static final SourceModelRenderer RENDERER = new SourceModelRenderer();

    private GModRenderEvents() {
    }

    public static SourceModelRenderer getRenderer() {
        return RENDERER;
    }

    @SubscribeEvent
    public static void onRenderPlayerPre(RenderPlayerEvent.Pre event) {
        Player player = event.getEntity();
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        ModelAppearanceConfig config = bridge != null ? bridge.getPlayerAppearance(player) : null;
        ISourceModelManager manager = SourceModelRegistry.get();
        LoadedSourceModel model = (config != null && config.isActive() && manager != null)
                ? manager.getOrLoad(config.modelId())
                : null;

        boolean useSourcePlayerModel = config != null && config.isActive()
                && (model != null || SourceModelRenderer.isMissingModelError3DEnabled());
        ClientEmoteController emoteController = ClientEmoteController.getInstance();
        boolean gamePaused = emoteController.syncAndGetGamePaused();
        boolean emoting = emoteController.isEmoting(player);

        if (!useSourcePlayerModel) {
            if (emoting) {
                EmoteRetargeter.VanillaEmotePose vanillaPose = emoteController.evaluateVanillaPlayerPose(player);
                if (vanillaPose != null && vanillaPose.valid()) {
                    event.setCanceled(true);
                    if (!SourceModelRenderer.shouldRenderCurrentPass()) {
                        return;
                    }
                    boolean inShadowPass = IrisCompat.isRenderingShadowPass();
                    float facingYaw = emoteController.getFacingYaw(player);
                    VanillaEmotePlayerRenderer.render(
                            player,
                            event.getRenderer(),
                            vanillaPose,
                            facingYaw,
                            event.getPartialTick(),
                            event.getPoseStack(),
                            event.getMultiBufferSource(),
                            event.getPackedLight()
                    );
                    if (!inShadowPass) {
                        renderPlayerNameTag(
                                player,
                                event.getRenderer(),
                                event.getPoseStack(),
                                event.getMultiBufferSource(),
                                event.getPackedLight(),
                                event.getPartialTick(),
                                player.getBbHeight() + 0.5f
                        );
                    }
                    return;
                }
            }
            // Fall back cleanly to vanilla player rendering and prepare live weapon pose tracking
            prepareVanillaPlayerWeaponRender(player, manager);
            return;
        }

        event.setCanceled(true);
        if (!SourceModelRenderer.shouldRenderCurrentPass()) {
            return;
        }
        boolean inShadowPass = IrisCompat.isRenderingShadowPass();

        float partialTick = event.getPartialTick();
        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource bufferSource = event.getMultiBufferSource();
        int packedLight = event.getPackedLight();

        float bodyYaw = emoting
                ? emoteController.getFacingYaw(player)
                : Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
        float headYaw = Mth.rotLerp(partialTick, player.yHeadRotO, player.yHeadRot);
        float headYawDeg = Mth.wrapDegrees(headYaw - bodyYaw);
        float headPitchDeg = Mth.lerp(partialTick, player.xRotO, player.getXRot());

        ItemStack rightItem = player.getMainArm() == HumanoidArm.RIGHT
                ? player.getMainHandItem()
                : player.getOffhandItem();
        ItemStack leftItem = player.getMainArm() == HumanoidArm.RIGHT
                ? player.getOffhandItem()
                : player.getMainHandItem();

        poseStack.pushPose();
        // Counter vanilla PlayerRenderer.getRenderOffset (-2/16 * scale on Y while crouching)
        // because both ProceduralValveBipedAnimator and EmoteRetargeter ground feet at Y=0.
        if (player.isCrouching()) {
            poseStack.translate(0.0, (double) (player.getScale() * 2.0f) / 16.0, 0.0);
        }
        poseStack.mulPose(Axis.YP.rotationDegrees(-bodyYaw));

        float labelHeight = player.getBbHeight() + 0.5f;

        if (model == null) {
            ErrorModelRenderer.render(
                    poseStack,
                    bufferSource,
                    RENDERER.getTextureManager().getWhiteMcLocation(),
                    packedLight,
                    config.scale()
            );
            labelHeight = Math.max(1.5f, 1.8f * config.scale() + 0.4f);
        } else {
            String instanceKey = "player:" + player.getUUID();
            boolean animationPaused = config.frozen() || gamePaused;
            float dt = inShadowPass ? 0.0f : RENDERER.computeDeltaSeconds(instanceKey, animationPaused);
            float ageSeconds = config.frozen() ? 0.0f : (player.tickCount + partialTick) / 20.0f;

            Vector3f worldPos = new Vector3f(
                    (float) Mth.lerp(partialTick, player.xo, player.getX()),
                    (float) Mth.lerp(partialTick, player.yo, player.getY()),
                    (float) Mth.lerp(partialTick, player.zo, player.getZ())
            );

            EntityAnimInput input = new EntityAnimInput(
                    ageSeconds,
                    dt,
                    player.walkAnimation.position(partialTick),
                    player.walkAnimation.speed(partialTick),
                    headYawDeg,
                    headPitchDeg,
                    player.getAttackAnim(partialTick),
                    player.isCrouching(),
                    player.isSprinting(),
                    player.onGround(),
                    player.isSwimming() || player.isVisuallySwimming(),
                    player.isFallFlying(),
                    player.isPassenger(),
                    !rightItem.isEmpty(),
                    !leftItem.isEmpty(),
                    worldPos,
                    bodyYaw,
                    config
            );

            float hurtOverlay = computeHurtOverlay(player, partialTick);
            int overlayCoords = LivingEntityRenderer.getOverlayCoords(player, 0.0f);

            ModelPoseResult basePose = SourceModelRenderer.evaluatePose(instanceKey, model, input);
            ModelPoseResult pose;
            if (emoting) {
                pose = emoteController.evaluateSourcePlayerPose(
                        player,
                        model,
                        config,
                        input,
                        basePose,
                        dt,
                        inShadowPass
                );
            } else {
                pose = GModWeaponRenderer.applyThirdPersonWeaponArms(
                        player,
                        model,
                        config,
                        basePose,
                        rightItem,
                        leftItem,
                        headYawDeg,
                        headPitchDeg,
                        inShadowPass
                );
            }
            RENDERER.renderPreEvaluatedWorldModel(
                    model,
                    config,
                    pose,
                    poseStack,
                    bufferSource,
                    packedLight,
                    overlayCoords,
                    hurtOverlay,
                    partialTick
            );

            if (!emoting) {
                renderHeldItem(player, rightItem, true, model, pose, headYawDeg, headPitchDeg, inShadowPass, poseStack, bufferSource, packedLight, partialTick);
                renderHeldItem(player, leftItem, false, model, pose, headYawDeg, headPitchDeg, inShadowPass, poseStack, bufferSource, packedLight, partialTick);
            }

            float hullHeight = (model.hullMax().y - model.hullMin().y) * config.scale();
            if (Float.isFinite(hullHeight) && hullHeight > 0.2f) {
                labelHeight = hullHeight + 0.45f;
            }
        }

        poseStack.popPose();

        if (!inShadowPass) {
            renderPlayerNameTag(player, event.getRenderer(), poseStack, bufferSource, packedLight, partialTick, labelHeight);
        }
    }

    @SubscribeEvent
    public static void onRenderPlayerPost(RenderPlayerEvent.Post event) {
        GModVanillaArmPose.endVanillaPlayerRender(event.getEntity());
    }

    private static void prepareVanillaPlayerWeaponRender(Player player, @Nullable ISourceModelManager manager) {
        boolean hasWeapon = false;
        boolean inShadowPass = IrisCompat.isRenderingShadowPass();
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack stack = player.getItemInHand(hand);
            if (stack.isEmpty() || !(stack.getItem() instanceof GModWeaponItem)) {
                continue;
            }
            GModWeaponConfig weaponConfig = GModWeaponItem.getConfig(stack);
            if (!weaponConfig.isConfigured()) {
                continue;
            }
            hasWeapon = true;
            if (manager != null) {
                LoadedSourceModel weaponModel = manager.getOrLoad(weaponConfig.modelId());
                if (weaponModel != null) {
                    ClientWeaponAnimController.getInstance().advanceAndGetSourcePose(
                            player,
                            hand,
                            weaponModel,
                            weaponConfig,
                            inShadowPass
                    );
                }
            }
        }
        if (hasWeapon) {
            GModVanillaArmPose.beginVanillaPlayerRender(player);
        }
    }

    @SubscribeEvent
    public static void onRenderArm(RenderArmEvent event) {
        if (ClientEmoteController.getInstance().isLocalPlayerEmoting()
                && EmoteCameraController.getInstance().isOrbitThirdPersonActive()) {
            event.setCanceled(true);
            return;
        }
        ClientWeaponAnimController.getInstance().notifyEmptyArm(event.getPlayer(), event.getArm());
        if (!isFirstPersonArmsEnabled() || !SourceModelRenderer.shouldRenderCurrentPass()) {
            return;
        }
        Player player = event.getPlayer();
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge == null) {
            return;
        }
        ModelAppearanceConfig config = bridge.getPlayerAppearance(player);
        if (config == null || !config.isActive()) {
            return;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        LoadedSourceModel model = manager != null ? manager.getOrLoad(config.modelId()) : null;
        if (model == null) {
            return;
        }

        float partialTick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(true);
        boolean rendered = RENDERER.renderFirstPersonArm(
                model,
                config,
                event.getArm(),
                event.getPoseStack(),
                event.getMultiBufferSource(),
                event.getPackedLight(),
                partialTick
        );
        if (rendered) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent event) {
        if (!SourceModelRenderer.shouldRenderCurrentPass()) {
            return;
        }
        if (ClientEmoteController.getInstance().isLocalPlayerEmoting()
                && EmoteCameraController.getInstance().isOrbitThirdPersonActive()) {
            event.setCanceled(true);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || player.isScoping()) {
            return;
        }
        ItemStack stack = event.getItemStack();
        InteractionHand hand = event.getHand();
        HumanoidArm arm = (hand == InteractionHand.MAIN_HAND)
                ? player.getMainArm()
                : player.getMainArm().getOpposite();

        if (!stack.isEmpty() && stack.getItem() instanceof GModWeaponItem) {
            GModWeaponConfig weaponConfig = GModWeaponItem.getConfig(stack);
            if (weaponConfig.isConfigured()) {
                boolean rendered = GModWeaponRenderer.renderFirstPersonWeapon(
                        RENDERER,
                        player,
                        hand,
                        arm,
                        stack,
                        weaponConfig,
                        event.getEquipProgress(),
                        event.getSwingProgress(),
                        event.getPartialTick(),
                        event.getPoseStack(),
                        event.getMultiBufferSource(),
                        event.getPackedLight(),
                        isFirstPersonArmsEnabled()
                );
                if (rendered) {
                    event.setCanceled(true);
                    return;
                }
            }
        }
        ClientWeaponAnimController.getInstance().notifyNonWeaponHand(player, hand);

        if (!isFirstPersonArmsEnabled()) {
            return;
        }
        if (stack.isEmpty() || stack.is(Items.FILLED_MAP)) {
            return;
        }

        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge == null) {
            return;
        }
        ModelAppearanceConfig config = bridge.getPlayerAppearance(player);
        if (config == null || !config.isActive()) {
            return;
        }
        ISourceModelManager manager = SourceModelRegistry.get();
        LoadedSourceModel model = manager != null ? manager.getOrLoad(config.modelId()) : null;
        if (model == null) {
            return;
        }

        if (!RENDERER.canRenderFirstPersonArm(model, config, arm)) {
            return;
        }

        event.setCanceled(true);

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource bufferSource = event.getMultiBufferSource();
        int packedLight = event.getPackedLight();
        float partialTick = event.getPartialTick();
        boolean isBlockItem = stack.getItem() instanceof BlockItem;

        poseStack.pushPose();
        applyFirstPersonItemTransform(
                poseStack, player, hand, arm, stack,
                event.getEquipProgress(), event.getSwingProgress(), partialTick
        );

        RENDERER.renderFirstPersonHeldArm(
                model, config, arm, isBlockItem, poseStack, bufferSource, packedLight, partialTick
        );

        ItemInHandRenderer itemInHandRenderer = mc.getEntityRenderDispatcher().getItemInHandRenderer();
        itemInHandRenderer.renderItem(
                player,
                stack,
                arm == HumanoidArm.RIGHT
                        ? ItemDisplayContext.FIRST_PERSON_RIGHT_HAND
                        : ItemDisplayContext.FIRST_PERSON_LEFT_HAND,
                arm == HumanoidArm.LEFT,
                poseStack,
                bufferSource,
                packedLight
        );
        poseStack.popPose();
    }

    private static void applyFirstPersonItemTransform(
            PoseStack poseStack,
            LocalPlayer player,
            InteractionHand hand,
            HumanoidArm arm,
            ItemStack stack,
            float equipProgress,
            float swingProgress,
            float partialTick
    ) {
        int side = (arm == HumanoidArm.RIGHT) ? 1 : -1;
        boolean usingThisHand = player.isUsingItem()
                && player.getUseItemRemainingTicks() > 0
                && player.getUsedItemHand() == hand;

        if (usingThisHand) {
            UseAnim anim = stack.getUseAnimation();
            switch (anim) {
                case EAT, DRINK -> {
                    float remaining = (float) player.getUseItemRemainingTicks() - partialTick + 1.0f;
                    float frac = remaining / (float) Math.max(1, stack.getUseDuration(player));
                    if (frac < 0.8f) {
                        float bob = Mth.abs(Mth.cos(remaining / 4.0f * (float) Math.PI) * 0.1f);
                        poseStack.translate(0.0f, bob, 0.0f);
                    }
                    float ease = 1.0f - (float) Math.pow(frac, 27.0);
                    poseStack.translate(ease * 0.6f * side, ease * -0.5f, 0.0f);
                    poseStack.mulPose(Axis.YP.rotationDegrees(side * ease * 90.0f));
                    poseStack.mulPose(Axis.XP.rotationDegrees(ease * 10.0f));
                    poseStack.mulPose(Axis.ZP.rotationDegrees(side * ease * 30.0f));
                    applyItemArmTransform(poseStack, side, equipProgress);
                }
                case BLOCK -> {
                    applyItemArmTransform(poseStack, side, equipProgress);
                }
                case BOW -> {
                    applyItemArmTransform(poseStack, side, equipProgress);
                    poseStack.translate(side * -0.2785682f, 0.18344387f, 0.15731531f);
                    poseStack.mulPose(Axis.XP.rotationDegrees(-13.935f));
                    poseStack.mulPose(Axis.YP.rotationDegrees(side * 35.3f));
                    poseStack.mulPose(Axis.ZP.rotationDegrees(side * -9.785f));
                    float pull = (float) stack.getUseDuration(player) - ((float) player.getUseItemRemainingTicks() - partialTick + 1.0f);
                    float charge = Math.min(1.0f, pull / 20.0f);
                    charge = (charge * charge + charge * 2.0f) / 3.0f;
                    if (charge > 0.1f) {
                        float shake = Mth.sin((pull - 0.1f) * 1.3f) * (charge - 0.1f) * 0.004f;
                        poseStack.translate(shake, shake, shake);
                    }
                    poseStack.translate(0.0f, 0.0f, charge * 0.04f);
                    poseStack.scale(1.0f, 1.0f, 1.0f + charge * 0.2f);
                    poseStack.mulPose(Axis.YN.rotationDegrees(side * 45.0f));
                }
                case SPEAR -> {
                    applyItemArmTransform(poseStack, side, equipProgress);
                    poseStack.translate(side * -0.5f, 0.7f, 0.1f);
                    poseStack.mulPose(Axis.XP.rotationDegrees(-55.0f));
                    poseStack.mulPose(Axis.YP.rotationDegrees(side * 35.3f));
                    poseStack.mulPose(Axis.ZP.rotationDegrees(side * -9.785f));
                    float pull = (float) stack.getUseDuration(player) - ((float) player.getUseItemRemainingTicks() - partialTick + 1.0f);
                    float charge = Math.min(1.0f, pull / 10.0f);
                    if (charge > 0.1f) {
                        float shake = Mth.sin((pull - 0.1f) * 1.3f) * (charge - 0.1f) * 0.004f;
                        poseStack.translate(shake, shake, shake);
                    }
                    poseStack.translate(0.0f, 0.0f, charge * 0.2f);
                    poseStack.scale(1.0f, 1.0f, 1.0f + charge * 0.2f);
                    poseStack.mulPose(Axis.YN.rotationDegrees(side * 45.0f));
                }
                case BRUSH -> {
                    float remaining = (float) (player.getUseItemRemainingTicks() % 10);
                    float brushCycle = remaining - partialTick + 1.0f;
                    float angle = -90.0f + 75.0f * Mth.cos(1.0f - brushCycle / 10.0f * (float) Math.PI * 2.0f);
                    if (arm == HumanoidArm.RIGHT) {
                        poseStack.translate(-0.25f, 0.22f, 0.35f);
                        poseStack.mulPose(Axis.XP.rotationDegrees(angle));
                    } else {
                        poseStack.translate(0.25f, 0.22f, 0.35f);
                        poseStack.mulPose(Axis.XP.rotationDegrees(angle));
                    }
                    applyItemArmTransform(poseStack, side, equipProgress);
                }
                default -> {
                    applyItemArmTransform(poseStack, side, equipProgress);
                }
            }
        } else if (player.isAutoSpinAttack()) {
            applyItemArmTransform(poseStack, side, equipProgress);
            poseStack.translate(side * -0.4f, 0.8f, 0.3f);
            poseStack.mulPose(Axis.YP.rotationDegrees(side * 65.0f));
            poseStack.mulPose(Axis.ZP.rotationDegrees(side * -85.0f));
        } else {
            boolean crossbowCharged = stack.is(Items.CROSSBOW) && CrossbowItem.isCharged(stack);
            float swingX = -0.4f * Mth.sin(Mth.sqrt(swingProgress) * (float) Math.PI);
            float swingY = 0.2f * Mth.sin(Mth.sqrt(swingProgress) * ((float) Math.PI * 2.0f));
            float swingZ = -0.2f * Mth.sin(swingProgress * (float) Math.PI);
            poseStack.translate(side * swingX, swingY, swingZ);
            applyItemArmTransform(poseStack, side, equipProgress);
            applyItemArmAttackTransform(poseStack, side, swingProgress);
            if (crossbowCharged && swingProgress < 0.001f && hand == InteractionHand.MAIN_HAND) {
                poseStack.translate(side * -0.641864f, 0.0f, 0.0f);
                poseStack.mulPose(Axis.YP.rotationDegrees(side * 10.0f));
            }
        }
    }

    private static void applyItemArmTransform(PoseStack poseStack, int side, float equipProgress) {
        poseStack.translate(side * 0.56f, -0.52f + equipProgress * -0.6f, -0.72f);
    }

    private static void applyItemArmAttackTransform(PoseStack poseStack, int side, float swingProgress) {
        float sqSin = Mth.sin(swingProgress * swingProgress * (float) Math.PI);
        poseStack.mulPose(Axis.YP.rotationDegrees(side * (45.0f + sqSin * -20.0f)));
        float sqrtSin = Mth.sin(Mth.sqrt(swingProgress) * (float) Math.PI);
        poseStack.mulPose(Axis.ZP.rotationDegrees(side * sqrtSin * -20.0f));
        poseStack.mulPose(Axis.XP.rotationDegrees(sqrtSin * -80.0f));
        poseStack.mulPose(Axis.YP.rotationDegrees(side * -45.0f));
    }

    private static void renderHeldItem(
            Player player,
            ItemStack stack,
            boolean rightHand,
            LoadedSourceModel model,
            ModelPoseResult pose,
            float headYawDeg,
            float headPitchDeg,
            boolean inShadowPass,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        if (stack.isEmpty()) {
            return;
        }

        float scale = 1.0f;
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge != null) {
            ModelAppearanceConfig cfg = bridge.getPlayerAppearance(player);
            if (cfg != null) {
                scale = cfg.scale();
            }
        }

        if (stack.getItem() instanceof GModWeaponItem) {
            GModWeaponConfig weaponConfig = GModWeaponItem.getConfig(stack);
            if (weaponConfig.isConfigured()
                    && GModWeaponRenderer.renderThirdPersonOnSourcePlayer(
                            RENDERER,
                            player,
                            rightHand,
                            weaponConfig,
                            model,
                            pose,
                            scale,
                            headYawDeg,
                            headPitchDeg,
                            inShadowPass,
                            poseStack,
                            bufferSource,
                            packedLight,
                            partialTick
                    )) {
                return;
            }
        }

        SourceHandAttachmentResolver.ResolvedHandGrip grip =
                SourceHandAttachmentResolver.resolveHandGrip(model, pose, rightHand);
        if (grip == null) {
            return;
        }

        ItemInHandRenderer itemInHandRenderer = Minecraft.getInstance()
                .getEntityRenderDispatcher()
                .getItemInHandRenderer();

        poseStack.pushPose();
        poseStack.mulPose(SourceHandAttachmentResolver.computeThirdPersonItemMatrix(grip, scale));
        // Align Minecraft held-item grip orientation to Source hand/attachment space
        poseStack.mulPose(Axis.XP.rotationDegrees(-90.0f));
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
        poseStack.translate(0.0f, 0.04f, -0.06f);

        itemInHandRenderer.renderItem(
                player,
                stack,
                rightHand ? ItemDisplayContext.THIRD_PERSON_RIGHT_HAND : ItemDisplayContext.THIRD_PERSON_LEFT_HAND,
                !rightHand,
                poseStack,
                bufferSource,
                packedLight
        );
        poseStack.popPose();
    }

    private static void renderPlayerNameTag(
            Player player,
            PlayerRenderer playerRenderer,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick,
            float labelHeight
    ) {
        Minecraft mc = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        if (!Minecraft.renderNames() || player == mc.cameraEntity || player.isInvisibleTo(mc.player)) {
            return;
        }
        double distSq = dispatcher.distanceToSqr(player);
        float maxDist = player.isDiscrete() ? 32.0f : 64.0f;
        if (distSq > maxDist * maxDist) {
            return;
        }

        RenderNameTagEvent nameTagEvent = new RenderNameTagEvent(
                player,
                player.getDisplayName(),
                playerRenderer,
                poseStack,
                bufferSource,
                packedLight,
                partialTick
        );
        NeoForge.EVENT_BUS.post(nameTagEvent);
        TriState canRender = nameTagEvent.canRender();
        boolean defaultShow = player.shouldShowName() || (player.hasCustomName() && player == dispatcher.crosshairPickEntity);
        if (canRender.isFalse() || (canRender.isDefault() && !defaultShow)) {
            return;
        }

        Component displayName = nameTagEvent.getContent();
        boolean notSneaking = !player.isDiscrete();
        Font font = mc.font;

        poseStack.pushPose();
        poseStack.translate(0.0, labelHeight, 0.0);
        poseStack.mulPose(dispatcher.cameraOrientation());
        poseStack.scale(0.025f, -0.025f, 0.025f);

        Matrix4f matrix = poseStack.last().pose();
        float bgOpacity = mc.options.getBackgroundOpacity(0.25f);
        int bgColor = (int) (bgOpacity * 255.0f) << 24;
        float textX = -font.width(displayName) * 0.5f;

        font.drawInBatch(
                displayName,
                textX,
                0.0f,
                notSneaking ? 0x20FFFFFF : 0x20FFFFFF,
                false,
                matrix,
                bufferSource,
                notSneaking ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.NORMAL,
                bgColor,
                packedLight
        );
        if (notSneaking) {
            font.drawInBatch(
                    displayName,
                    textX,
                    0.0f,
                    0xFFFFFFFF,
                    false,
                    matrix,
                    bufferSource,
                    Font.DisplayMode.NORMAL,
                    0,
                    packedLight
            );
        }
        poseStack.popPose();
    }

    private static float computeHurtOverlay(Player player, float partialTick) {
        if (player.deathTime > 0) {
            return 1.0f;
        }
        if (player.hurtTime > 0) {
            float remaining = Math.max(0.0f, player.hurtTime - partialTick);
            float duration = Math.max(1.0f, player.hurtDuration);
            return Mth.clamp(remaining / duration, 0.25f, 1.0f);
        }
        return 0.0f;
    }

    private static boolean isFirstPersonArmsEnabled() {
        try {
            return ModClientConfig.enableFirstPersonArms.get();
        } catch (IllegalStateException ignored) {
            return true;
        }
    }

    @EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class GModRenderModEvents {
        private GModRenderModEvents() {
        }

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            ClientRendererRegistry.register(RENDERER);
        }
    }
}
