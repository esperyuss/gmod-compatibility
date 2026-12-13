package com.gmodmodels.client.render;

import com.gmodmodels.animation.FirstPersonWeaponArms;
import com.gmodmodels.animation.SourceHandAttachmentResolver;
import com.gmodmodels.animation.WeaponAnimPlaybackState;
import com.gmodmodels.animation.WeaponArmRetargeter;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.client.weapon.ClientWeaponAnimController;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.weapon.TfaSwepData;
import com.gmodmodels.common.weapon.WeaponClassifier;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSequence;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * First-person viewmodel renderer (with perspective-invariant depth safety and {@code c_arms}
 * playermodel bone-merging) and third-person Source playermodel weapon attachment renderer.
 */
public final class GModWeaponRenderer {
    /**
     * Uniform scale around camera origin keeping viewmodel perspective projection identical while
     * pulling weapon geometry closer to the camera (preventing wall clipping while staying well
     * behind Minecraft's 0.05m near clip plane even for close c_arms forearms).
     */
    private static final float VIEWMODEL_DEPTH_SCALE = 0.45f;

    private GModWeaponRenderer() {
    }

    /**
     * Renders a configured {@code GModWeaponItem} in first person for BOTH Source playermodels
     * (with automatic {@code c_arms} bone-merging) and vanilla Steve/Alex players.
     *
     * @return {@code true} if the weapon was rendered and the caller should cancel vanilla hand rendering.
     */
    public static boolean renderFirstPersonWeapon(
            SourceModelRenderer renderer,
            Player player,
            InteractionHand hand,
            HumanoidArm arm,
            ItemStack stack,
            GModWeaponConfig weaponConfig,
            float equipProgress,
            float swingProgress,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            boolean allowFirstPersonArms
    ) {
        if (renderer == null || player == null || weaponConfig == null || !weaponConfig.isConfigured()) {
            return false;
        }
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return false;
        }
        LoadedSourceModel weaponModel = manager.getOrLoad(weaponConfig.modelId());
        if (weaponModel == null) {
            return false;
        }

        SourceModelMetadata metadata = manager.getMetadata(weaponModel.modelId());
        String mdlPath = metadata != null ? metadata.mdlVirtualPath() : "";
        ModelAppearanceConfig weaponAppearance = buildWeaponAppearance(weaponModel.modelId(), weaponConfig);

        if (isViewmodelCapable(weaponModel, mdlPath)) {
            return renderAnimatedFirstPersonViewmodel(
                    renderer,
                    manager,
                    player,
                    hand,
                    arm,
                    weaponModel,
                    weaponConfig,
                    weaponAppearance,
                    partialTick,
                    poseStack,
                    bufferSource,
                    packedLight,
                    allowFirstPersonArms
            );
        }

        // Fallback for static w_/prop models without a viewmodel skeleton
        return renderStaticFallbackFirstPerson(
                renderer,
                arm,
                weaponModel,
                weaponConfig,
                weaponAppearance,
                equipProgress,
                swingProgress,
                partialTick,
                poseStack,
                bufferSource,
                packedLight
        );
    }

    /**
     * Retargets third-person weapon arm animations onto an evaluated Source playermodel pose
     * according to held {@link GModWeaponItem} stacks.
     *
     * <p>Off-arm rule:
     * <ul>
     *     <li>Main hand holds configured weapon &amp; offhand empty -&gt; retarget with {@code allowOffArm = true}.</li>
     *     <li>Both hands hold configured weapons -&gt; retarget each arm independently with {@code allowOffArm = false}.</li>
     *     <li>One hand holds configured weapon &amp; other holds a vanilla item -&gt; retarget only weapon arm with {@code allowOffArm = false}.</li>
     * </ul>
     */
    public static ModelPoseResult applyThirdPersonWeaponArms(
            Player player,
            LoadedSourceModel playerModel,
            ModelAppearanceConfig playerConfig,
            ModelPoseResult basePlayerPose,
            ItemStack rightItem,
            ItemStack leftItem,
            float headYawDeg,
            float headPitchDeg,
            boolean inShadowPass
    ) {
        if (player == null || playerModel == null || playerConfig == null || basePlayerPose == null) {
            return basePlayerPose;
        }
        if (playerConfig.frozen() || !"AUTO".equalsIgnoreCase(playerConfig.poseMode())) {
            return basePlayerPose;
        }

        GModWeaponConfig rightCfg = extractConfiguredWeapon(rightItem);
        GModWeaponConfig leftCfg = extractConfiguredWeapon(leftItem);
        if (rightCfg == null && leftCfg == null) {
            return basePlayerPose;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return basePlayerPose;
        }

        boolean mainIsRight = (player.getMainArm() == HumanoidArm.RIGHT);
        InteractionHand rightHandType = mainIsRight ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        InteractionHand leftHandType = mainIsRight ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;

        float playerTotalScale = playerModel.recommendedScale() * playerConfig.scale();
        if (!Float.isFinite(playerTotalScale) || playerTotalScale <= 0.0f) {
            playerTotalScale = Float.isFinite(playerConfig.scale()) && playerConfig.scale() > 0.0f
                    ? playerConfig.scale()
                    : 1.0f;
        }

        ModelPoseResult currentPose = basePlayerPose;
        float playerYawOffsetDeg = playerConfig.yawOffsetDeg();
        if (rightCfg != null && leftCfg != null) {
            currentPose = retargetSingleWeaponHand(
                    manager, player, rightHandType, true, false,
                    rightCfg, playerModel, currentPose, headYawDeg, headPitchDeg, playerTotalScale, playerYawOffsetDeg, inShadowPass
            );
            currentPose = retargetSingleWeaponHand(
                    manager, player, leftHandType, false, false,
                    leftCfg, playerModel, currentPose, headYawDeg, headPitchDeg, playerTotalScale, playerYawOffsetDeg, inShadowPass
            );
        } else if (rightCfg != null) {
            boolean allowOffArm = (leftItem == null || leftItem.isEmpty());
            currentPose = retargetSingleWeaponHand(
                    manager, player, rightHandType, true, allowOffArm,
                    rightCfg, playerModel, currentPose, headYawDeg, headPitchDeg, playerTotalScale, playerYawOffsetDeg, inShadowPass
            );
        } else {
            boolean allowOffArm = (rightItem == null || rightItem.isEmpty());
            currentPose = retargetSingleWeaponHand(
                    manager, player, leftHandType, false, allowOffArm,
                    leftCfg, playerModel, currentPose, headYawDeg, headPitchDeg, playerTotalScale, playerYawOffsetDeg, inShadowPass
            );
        }
        return currentPose;
    }

    private static ModelPoseResult retargetSingleWeaponHand(
            ISourceModelManager manager,
            Player player,
            InteractionHand hand,
            boolean rightHand,
            boolean allowOffArm,
            GModWeaponConfig weaponConfig,
            LoadedSourceModel playerModel,
            ModelPoseResult currentPose,
            float headYawDeg,
            float headPitchDeg,
            float playerTotalScale,
            float playerYawOffsetDeg,
            boolean inShadowPass
    ) {
        LoadedSourceModel weaponModel = manager.getOrLoad(weaponConfig.modelId());
        if (weaponModel == null) {
            return currentPose;
        }
        ClientWeaponAnimController.WeaponFramePose framePose =
                ClientWeaponAnimController.getInstance().advanceAndGetSourcePose(
                        player,
                        hand,
                        weaponModel,
                        weaponConfig,
                        inShadowPass
                );
        if (framePose == null || framePose.sourcePose() == null) {
            return currentPose;
        }
        return WeaponArmRetargeter.applyThirdPersonWeaponArms(
                playerModel,
                currentPose,
                weaponModel,
                framePose.sourcePose(),
                rightHand,
                allowOffArm,
                headYawDeg,
                headPitchDeg,
                playerTotalScale,
                playerYawOffsetDeg,
                weaponConfig.isRanged()
        );
    }

    private static @Nullable GModWeaponConfig extractConfiguredWeapon(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof GModWeaponItem)) {
            return null;
        }
        GModWeaponConfig cfg = GModWeaponItem.getConfig(stack);
        return cfg.isConfigured() ? cfg : null;
    }

    /**
     * Renders a configured {@code GModWeaponItem} held in third person on a Source playermodel,
     * preferring live animated folding weapons (from {@code config.modelId()} when free of baked
     * arms), then paired {@code w_} worldmodels with direct hand-bone merging, and falling back to
     * {@link SourceHandAttachmentResolver}.
     *
     * @return {@code true} if rendered, {@code false} to allow vanilla fallback.
     */
    public static boolean renderThirdPersonOnSourcePlayer(
            SourceModelRenderer renderer,
            Player player,
            boolean rightHand,
            GModWeaponConfig weaponConfig,
            LoadedSourceModel playerModel,
            ModelPoseResult playerPose,
            float playerScale,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        if (player == null) {
            return false;
        }
        float bodyYaw = Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
        float headYaw = Mth.rotLerp(partialTick, player.yHeadRotO, player.yHeadRot);
        float headYawDeg = Mth.wrapDegrees(headYaw - bodyYaw);
        float headPitchDeg = Mth.lerp(partialTick, player.xRotO, player.getXRot());
        return renderThirdPersonOnSourcePlayer(
                renderer,
                player,
                rightHand,
                weaponConfig,
                playerModel,
                playerPose,
                playerScale,
                headYawDeg,
                headPitchDeg,
                IrisCompat.isRenderingShadowPass(),
                poseStack,
                bufferSource,
                packedLight,
                partialTick
        );
    }

    /**
     * Renders a configured {@code GModWeaponItem} held in third person on a Source playermodel
     * using precomputed aim angles and shadow-pass flag.
     *
     * @return {@code true} if rendered, {@code false} to allow vanilla fallback.
     */
    public static boolean renderThirdPersonOnSourcePlayer(
            SourceModelRenderer renderer,
            Player player,
            boolean rightHand,
            GModWeaponConfig weaponConfig,
            LoadedSourceModel playerModel,
            ModelPoseResult playerPose,
            float playerScale,
            float headYawDeg,
            float headPitchDeg,
            boolean inShadowPass,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        if (renderer == null || player == null || weaponConfig == null || !weaponConfig.isConfigured()
                || playerModel == null || playerPose == null) {
            return false;
        }
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return false;
        }

        float safePlayerScale = Float.isFinite(playerScale) && playerScale > 0.0f ? playerScale : 1.0f;
        WeaponLuaHints tfaHints = manager.getWeaponLuaHints(weaponConfig.modelId(), weaponConfig.worldModelId());
        TfaSwepData tfa = tfaHints != null ? tfaHints.tfa() : TfaSwepData.EMPTY;

        // Path 0: Live animated weapon mesh (e.g. dh2_sword.mdl or TFA weapons with VElements & bone mods)
        InteractionHand hand = (rightHand == (player.getMainArm() == HumanoidArm.RIGHT))
                ? InteractionHand.MAIN_HAND
                : InteractionHand.OFF_HAND;
        LoadedSourceModel viewModel = manager.getOrLoad(weaponConfig.modelId());
        if (viewModel != null) {
            ClientWeaponAnimController.WeaponFramePose framePose =
                    ClientWeaponAnimController.getInstance().advanceAndGetSourcePose(
                            player,
                            hand,
                            viewModel,
                            weaponConfig,
                            inShadowPass
                    );
            if (framePose != null && framePose.sourcePose() != null) {
                ModelPoseResult animatedPose = WeaponArmRetargeter.buildThirdPersonAnimatedWeaponPose(
                        viewModel,
                        framePose.sourcePose(),
                        playerModel,
                        playerPose,
                        rightHand,
                        headYawDeg,
                        headPitchDeg,
                        weaponConfig.worldmodelScale(),
                        safePlayerScale
                );
                if (animatedPose != null) {
                    animatedPose = WeaponAnimPlaybackState.applyBoneModScales(viewModel, animatedPose, tfa);
                    ModelAppearanceConfig animatedAppearance = buildWeaponAppearance(viewModel.modelId(), weaponConfig);
                    List<TfaSwepData.AttachedElement> vElems = tfa.renderableVElements();
                    if (!rightHand) {
                        // SourceModelRenderer flips GL_FRONT_FACE/Blaze3D winding when poseStack has det < 0
                        poseStack.pushPose();
                        poseStack.scale(-1.0f, 1.0f, 1.0f);
                        try {
                            if (tfa.showViewModel()) {
                                renderer.renderPreEvaluatedWorldModel(
                                        viewModel,
                                        animatedAppearance,
                                        animatedPose,
                                        poseStack,
                                        bufferSource,
                                        packedLight,
                                        OverlayTexture.NO_OVERLAY,
                                        0.0f,
                                        partialTick
                                );
                            }
                            if (!vElems.isEmpty()) {
                                renderTfaAttachedElements(
                                        renderer, manager, viewModel, animatedPose.worldBoneMatrices(),
                                        vElems, animatedAppearance, false,
                                        poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY, partialTick
                                );
                            }
                        } finally {
                            poseStack.popPose();
                        }
                    } else {
                        if (tfa.showViewModel()) {
                            renderer.renderPreEvaluatedWorldModel(
                                    viewModel,
                                    animatedAppearance,
                                    animatedPose,
                                    poseStack,
                                    bufferSource,
                                    packedLight,
                                    OverlayTexture.NO_OVERLAY,
                                    0.0f,
                                    partialTick
                            );
                        }
                        if (!vElems.isEmpty()) {
                            renderTfaAttachedElements(
                                    renderer, manager, viewModel, animatedPose.worldBoneMatrices(),
                                    vElems, animatedAppearance, false,
                                    poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY, partialTick
                            );
                        }
                    }
                    return true;
                }
            }
        }

        String targetModelId = weaponConfig.effectiveWorldModelId();
        LoadedSourceModel worldModel = manager.getOrLoad(targetModelId);
        if (worldModel == null && !targetModelId.equals(weaponConfig.modelId())) {
            worldModel = manager.getOrLoad(weaponConfig.modelId());
        }
        if (worldModel == null) {
            return false;
        }

        ModelAppearanceConfig weaponAppearance = buildWeaponAppearance(worldModel.modelId(), weaponConfig);
        List<TfaSwepData.AttachedElement> wElems = tfa.renderableWElements();

        // Path 1: Direct bone-merge when the worldmodel's root bone matches a bone on the player skeleton
        // (e.g., ValveBiped.Bip01_R_Hand on w_dh2_sword.mdl) and drives mesh geometry.
        ModelPoseResult boneMergedPose = tryBuildThirdPersonBoneMergedPose(
                worldModel,
                weaponConfig,
                playerModel,
                playerPose,
                rightHand,
                safePlayerScale
        );
        if (boneMergedPose != null) {
            if (tfa.showWorldModel()) {
                renderer.renderPreEvaluatedWorldModel(
                        worldModel,
                        weaponAppearance,
                        boneMergedPose,
                        poseStack,
                        bufferSource,
                        packedLight,
                        OverlayTexture.NO_OVERLAY,
                        0.0f,
                        partialTick
                );
            }
            if (!wElems.isEmpty()) {
                renderTfaAttachedElements(
                        renderer, manager, worldModel, boneMergedPose.worldBoneMatrices(),
                        wElems, weaponAppearance, false,
                        poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY, partialTick
                );
            }
            return true;
        }

        // Path 2: TFA SWEP.Offset worldmodel grip relative to ValveBiped.Bip01_R_Hand / L_Hand
        if (tfa.worldOffset() != null) {
            int pHandIdx = findPlayerHandBoneIndex(playerModel, playerPose, rightHand);
            if (pHandIdx >= 0) {
                Matrix4f pHandMat = playerPose.worldBoneMatrices()[pHandIdx];
                Matrix4f offsetBasis = WeaponAnimPlaybackState.computeTfaWorldOffsetBasis(
                        pHandMat, tfa.worldOffset(), weaponConfig.worldmodelScale(), safePlayerScale);
                ModelPoseResult offsetPose = WeaponAnimPlaybackState.evaluateBindPoseWithBasis(worldModel, offsetBasis);
                if (tfa.showWorldModel()) {
                    renderer.renderPreEvaluatedWorldModel(
                            worldModel,
                            weaponAppearance,
                            offsetPose,
                            poseStack,
                            bufferSource,
                            packedLight,
                            OverlayTexture.NO_OVERLAY,
                            0.0f,
                            partialTick
                    );
                }
                if (!wElems.isEmpty()) {
                    renderTfaAttachedElements(
                            renderer, manager, worldModel, offsetPose.worldBoneMatrices(),
                            wElems, weaponAppearance, false,
                            poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY, partialTick
                    );
                }
                return true;
            }
        }

        // Path 3: General SourceHandAttachmentResolver grip fallback
        SourceHandAttachmentResolver.ResolvedHandGrip grip =
                SourceHandAttachmentResolver.resolveHandGrip(playerModel, playerPose, rightHand);
        if (grip == null) {
            return false;
        }

        ModelPoseResult bindPose = WeaponAnimPlaybackState.evaluateWorldBindPose(
                worldModel, weaponConfig.worldmodelScale());

        poseStack.pushPose();
        poseStack.mulPose(SourceHandAttachmentResolver.computeThirdPersonItemMatrix(grip, safePlayerScale));
        // Align Source +X forward from evaluateWorldBindPose onto grip -Z forward
        poseStack.mulPose(Axis.YP.rotationDegrees(90.0f));

        if (tfa.showWorldModel()) {
            FirstPersonWeaponArms.BakedArmMask thirdPersonArmMask =
                    (weaponConfig.worldModelId().isBlank() || worldModel.modelId().equals(weaponConfig.modelId()))
                            ? FirstPersonWeaponArms.analyzeBakedArms(worldModel, weaponConfig.skin(), weaponConfig.bodygroups())
                            : null;
            renderer.renderPreEvaluatedWorldModel(
                    worldModel,
                    weaponAppearance,
                    bindPose,
                    thirdPersonArmMask,
                    poseStack,
                    bufferSource,
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    0.0f,
                    partialTick
            );
        }
        if (!wElems.isEmpty()) {
            renderTfaAttachedElements(
                    renderer, manager, worldModel, bindPose.worldBoneMatrices(),
                    wElems, weaponAppearance, false,
                    poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY, partialTick
            );
        }
        poseStack.popPose();
        return true;
    }

    private static boolean renderAnimatedFirstPersonViewmodel(
            SourceModelRenderer renderer,
            ISourceModelManager manager,
            Player player,
            InteractionHand hand,
            HumanoidArm arm,
            LoadedSourceModel weaponModel,
            GModWeaponConfig weaponConfig,
            ModelAppearanceConfig weaponAppearance,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            boolean allowFirstPersonArms
    ) {
        WeaponLuaHints hints = manager.getWeaponLuaHints(weaponModel.modelId(), weaponConfig.worldModelId());
        TfaSwepData tfa = hints != null ? hints.tfa() : TfaSwepData.EMPTY;

        ModelPoseResult weaponPose = ClientWeaponAnimController.getInstance().advanceAndEvaluate(
                player,
                hand,
                weaponModel,
                weaponConfig,
                true
        );

        poseStack.pushPose();
        poseStack.scale(VIEWMODEL_DEPTH_SCALE, VIEWMODEL_DEPTH_SCALE, VIEWMODEL_DEPTH_SCALE);
        boolean mirrorX = (arm == HumanoidArm.LEFT) ^ tfa.viewModelFlip();
        if (mirrorX) {
            poseStack.scale(-1.0f, 1.0f, 1.0f);
        }

        // Apply TFA SWEP.VMAng and SWEP.VMPos viewmodel offsets in camera space (+X Right, +Y Up, -Z Forward)
        if (tfa.hasExplicitVmAng()) {
            Vector3f va = tfa.vmAng();
            if (Math.abs(va.x) > 1e-4f) {
                poseStack.mulPose(Axis.XN.rotationDegrees(va.x));
            }
            if (Math.abs(va.y) > 1e-4f) {
                poseStack.mulPose(Axis.YP.rotationDegrees(va.y));
            }
            if (Math.abs(va.z) > 1e-4f) {
                poseStack.mulPose(Axis.ZN.rotationDegrees(va.z));
            }
        }
        if (tfa.hasExplicitVmPos()) {
            float s = WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS * weaponConfig.viewmodelScale();
            Vector3f vp = tfa.vmPos();
            poseStack.translate(vp.x * s, vp.z * s, -vp.y * s);
        }

        if (bufferSource instanceof MultiBufferSource.BufferSource batchSource) {
            batchSource.endBatch();
        }

        ModelAppearanceConfig equippedPlayerConfig = null;
        LoadedSourceModel equippedPlayerModel = null;
        FirstPersonWeaponArms.BakedArmMask bakedArmMask = null;
        if (allowFirstPersonArms) {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                ModelAppearanceConfig candidateConfig = bridge.getPlayerAppearance(player);
                if (candidateConfig != null && candidateConfig.isActive()) {
                    LoadedSourceModel candidateModel = manager.getOrLoad(candidateConfig.modelId());
                    if (candidateModel != null && !candidateModel.bones().isEmpty()) {
                        equippedPlayerConfig = candidateConfig;
                        equippedPlayerModel = candidateModel;
                        bakedArmMask = FirstPersonWeaponArms.analyzeBakedArms(
                                weaponModel, weaponConfig.skin(), weaponConfig.bodygroups()
                        );
                    }
                }
            }
        }

        if (tfa.showViewModel()) {
            renderer.renderPreEvaluatedWorldModel(
                    weaponModel,
                    weaponAppearance,
                    weaponPose,
                    bakedArmMask,
                    poseStack,
                    bufferSource,
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    0.0f,
                    partialTick
            );
        }

        List<TfaSwepData.AttachedElement> vElems = tfa.renderableVElements();
        if (!vElems.isEmpty()) {
            List<TfaSwepData.AttachedElement> filteredElems = vElems;
            if (equippedPlayerModel != null) {
                filteredElems = new ArrayList<>(vElems.size());
                for (TfaSwepData.AttachedElement el : vElems) {
                    if (!FirstPersonWeaponArms.isHandsElementModelPath(el.modelPath())) {
                        filteredElems.add(el);
                    }
                }
            }
            if (!filteredElems.isEmpty()) {
                renderTfaAttachedElements(
                        renderer,
                        manager,
                        weaponModel,
                        weaponPose.worldBoneMatrices(),
                        filteredElems,
                        weaponAppearance,
                        false,
                        poseStack,
                        bufferSource,
                        packedLight,
                        OverlayTexture.NO_OVERLAY,
                        partialTick
                );
            }
        }

        if (allowFirstPersonArms && equippedPlayerModel != null) {
            renderEquippedPlayerArmsForViewmodel(
                    renderer,
                    arm,
                    equippedPlayerModel,
                    equippedPlayerConfig,
                    weaponModel,
                    weaponConfig,
                    weaponPose,
                    bakedArmMask,
                    poseStack,
                    bufferSource,
                    packedLight,
                    partialTick
            );
        }

        poseStack.popPose();
        return true;
    }

    private static boolean renderStaticFallbackFirstPerson(
            SourceModelRenderer renderer,
            HumanoidArm arm,
            LoadedSourceModel weaponModel,
            GModWeaponConfig weaponConfig,
            ModelAppearanceConfig weaponAppearance,
            float equipProgress,
            float swingProgress,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight
    ) {
        int side = (arm == HumanoidArm.RIGHT) ? 1 : -1;
        float equipOffset = equipProgress * -0.6f;
        float swingSin = Mth.sin(Mth.sqrt(Mth.clamp(swingProgress, 0.0f, 1.0f)) * (float) Math.PI);

        poseStack.pushPose();
        poseStack.scale(VIEWMODEL_DEPTH_SCALE, VIEWMODEL_DEPTH_SCALE, VIEWMODEL_DEPTH_SCALE);
        poseStack.translate(
                side * (0.48f - 0.16f * swingSin),
                -0.44f + equipOffset + 0.12f * swingSin,
                -0.68f - 0.14f * swingSin
        );
        poseStack.mulPose(Axis.XP.rotationDegrees(-60.0f * swingSin));
        poseStack.mulPose(Axis.YP.rotationDegrees(side * 90.0f));
        if (arm == HumanoidArm.LEFT) {
            poseStack.scale(-1.0f, 1.0f, 1.0f);
        }

        if (bufferSource instanceof MultiBufferSource.BufferSource batchSource) {
            batchSource.endBatch();
        }

        ModelPoseResult bindPose = WeaponAnimPlaybackState.evaluateWorldBindPose(
                weaponModel, weaponConfig.worldmodelScale());
        renderer.renderPreEvaluatedWorldModel(
                weaponModel,
                weaponAppearance,
                bindPose,
                poseStack,
                bufferSource,
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0.0f,
                partialTick
        );
        poseStack.popPose();
        return true;
    }

    private static void renderEquippedPlayerArmsForViewmodel(
            SourceModelRenderer renderer,
            HumanoidArm activeArm,
            LoadedSourceModel playerModel,
            ModelAppearanceConfig playerConfig,
            LoadedSourceModel weaponModel,
            GModWeaponConfig weaponConfig,
            ModelPoseResult weaponPose,
            @Nullable FirstPersonWeaponArms.BakedArmMask bakedArmMask,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            float partialTick
    ) {
        Matrix4f[] weaponWorldBones = weaponPose.worldBoneMatrices();
        if (weaponWorldBones.length == 0 || weaponModel.bones().isEmpty()) {
            return;
        }

        // Tier 1: Exact ValveBiped / Bip01 bone-merging (c_arms & ValveBiped-rigged viewmodels)
        Map<String, Integer> weaponExactLookup = new HashMap<>(weaponModel.bones().size() * 2);
        Map<String, Integer> weaponShortLookup = new HashMap<>(weaponModel.bones().size() * 2);
        for (int i = 0; i < weaponModel.bones().size() && i < weaponWorldBones.length; i++) {
            if (weaponWorldBones[i] == null) {
                continue;
            }
            String lower = weaponModel.bones().get(i).name().toLowerCase(Locale.ROOT);
            if (lower.startsWith("valvebiped.") || lower.startsWith("bip01_")) {
                weaponExactLookup.putIfAbsent(lower, i);
                weaponShortLookup.putIfAbsent(stripValveBipedPrefix(lower), i);
            }
        }

        BitSet playerRightArm = SourceHandAttachmentResolver.collectArmBoneIndices(playerModel, true);
        BitSet playerLeftArm = SourceHandAttachmentResolver.collectArmBoneIndices(playerModel, false);

        boolean matchedRight = hasMatchedHandOrForearm(playerModel, playerRightArm, weaponExactLookup, weaponShortLookup);
        boolean matchedLeft = hasMatchedHandOrForearm(playerModel, playerLeftArm, weaponExactLookup, weaponShortLookup);
        if (matchedRight || matchedLeft) {
            BitSet includedBones = new BitSet();
            if (matchedRight) {
                includedBones.or(playerRightArm);
            }
            if (matchedLeft) {
                includedBones.or(playerLeftArm);
            }
            if (!includedBones.isEmpty()) {
                Matrix4f viewmodelBasis = WeaponAnimPlaybackState.computeViewmodelBasis(weaponConfig.viewmodelScale());
                ModelPoseResult mergedPose = buildBoneMergedPose(
                        playerModel,
                        weaponWorldBones,
                        weaponExactLookup,
                        weaponShortLookup,
                        viewmodelBasis
                );
                renderer.renderPreEvaluatedArmSubset(
                        playerModel,
                        playerConfig,
                        mergedPose,
                        includedBones,
                        poseStack,
                        bufferSource,
                        packedLight,
                        partialTick
                );
                return;
            }
        }

        // Tier 2: Geometric first-person arm retargeting (legacy v_ weapons such as Far Cry, CS:S, UE4, etc.)
        FirstPersonWeaponArms.GeometricArmPoseResult geoPose = FirstPersonWeaponArms.buildGeometricFirstPersonArmPose(
                playerModel,
                weaponModel,
                weaponPose,
                weaponConfig.skin(),
                weaponConfig.bodygroups(),
                bakedArmMask,
                weaponConfig.viewmodelScale()
        );
        if (geoPose != null && !geoPose.includedBones().isEmpty()) {
            renderer.renderPreEvaluatedArmSubset(
                    playerModel,
                    playerConfig,
                    geoPose.pose(),
                    geoPose.includedBones(),
                    poseStack,
                    bufferSource,
                    packedLight,
                    partialTick
            );
        }
    }

    private static ModelPoseResult buildBoneMergedPose(
            LoadedSourceModel playerModel,
            Matrix4f[] weaponWorldBones,
            Map<String, Integer> weaponExactLookup,
            Map<String, Integer> weaponShortLookup,
            Matrix4f fallbackRootBasis
    ) {
        List<SourceBone> playerBones = playerModel.bones();
        int count = playerBones.size();
        Matrix4f[] mergedWorld = new Matrix4f[count];
        byte[] state = new byte[count];

        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveMergedPlayerBone(
                        i,
                        playerBones,
                        weaponWorldBones,
                        weaponExactLookup,
                        weaponShortLookup,
                        fallbackRootBasis,
                        mergedWorld,
                        state
                );
            }
        }

        Matrix4f[] skinning = new Matrix4f[count];
        for (int i = 0; i < count; i++) {
            skinning[i] = new Matrix4f(mergedWorld[i]).mul(playerBones.get(i).poseToBone());
        }
        return new ModelPoseResult(skinning, mergedWorld, Map.of());
    }

    private static void resolveMergedPlayerBone(
            int idx,
            List<SourceBone> playerBones,
            Matrix4f[] weaponWorldBones,
            Map<String, Integer> weaponExactLookup,
            Map<String, Integer> weaponShortLookup,
            Matrix4f fallbackRootBasis,
            Matrix4f[] mergedWorld,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = playerBones.get(idx);
        Integer weaponIdx = findWeaponBoneIndex(bone.name(), weaponExactLookup, weaponShortLookup);
        if (weaponIdx != null && weaponIdx >= 0 && weaponIdx < weaponWorldBones.length
                && weaponWorldBones[weaponIdx] != null) {
            mergedWorld[idx] = new Matrix4f(weaponWorldBones[weaponIdx]);
            state[idx] = 2;
            return;
        }

        Matrix4f local = new Matrix4f().translationRotate(
                bone.restPos(),
                new Quaternionf(bone.restQuat()).normalize()
        );
        int parent = bone.parentIndex();
        if (parent >= 0 && parent < playerBones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveMergedPlayerBone(
                        parent,
                        playerBones,
                        weaponWorldBones,
                        weaponExactLookup,
                        weaponShortLookup,
                        fallbackRootBasis,
                        mergedWorld,
                        state
                );
            }
            mergedWorld[idx] = new Matrix4f(mergedWorld[parent]).mul(local);
        } else {
            mergedWorld[idx] = new Matrix4f(fallbackRootBasis).mul(local);
        }
        state[idx] = 2;
    }

    private static @Nullable ModelPoseResult tryBuildThirdPersonBoneMergedPose(
            LoadedSourceModel worldModel,
            GModWeaponConfig weaponConfig,
            LoadedSourceModel playerModel,
            ModelPoseResult playerPose,
            boolean rightHand,
            float playerScale
    ) {
        List<SourceBone> wBones = worldModel.bones();
        List<SourceBone> pBones = playerModel.bones();
        Matrix4f[] pWorld = playerPose.worldBoneMatrices();
        if (wBones.isEmpty() || pBones.isEmpty() || pWorld.length == 0) {
            return null;
        }

        // Index player bones by exact lowercase and stripped ValveBiped name
        Map<String, Integer> playerExact = new HashMap<>(pBones.size() * 2);
        Map<String, Integer> playerShort = new HashMap<>(pBones.size() * 2);
        for (int i = 0; i < pBones.size() && i < pWorld.length; i++) {
            if (pWorld[i] == null) {
                continue;
            }
            String lower = pBones.get(i).name().toLowerCase(Locale.ROOT);
            playerExact.putIfAbsent(lower, i);
            playerShort.putIfAbsent(stripValveBipedPrefix(lower), i);
        }

        // Find a root bone on worldModel matching a player bone that actually drives worldModel vertices
        int matchedWorldRoot = -1;
        int matchedPlayerBone = -1;
        List<SourceMesh> activeMeshes = worldModel.collectActiveMeshes(weaponConfig.bodygroups());

        for (int wi = 0; wi < wBones.size(); wi++) {
            SourceBone wb = wBones.get(wi);
            if (wb.parentIndex() >= 0 && wb.parentIndex() < wBones.size() && wb.parentIndex() != wi) {
                continue;
            }
            int pIdx = findMatchingPlayerHandBone(wb.name(), rightHand, playerExact, playerShort);
            if (pIdx < 0) {
                continue;
            }
            BitSet subtree = collectBoneSubtree(wBones, wi);
            if (countSkinnedVertices(activeMeshes, subtree) > 0) {
                matchedWorldRoot = wi;
                matchedPlayerBone = pIdx;
                break;
            }
        }

        if (matchedWorldRoot < 0 || matchedPlayerBone < 0) {
            return null;
        }

        // Strip player model's root scale factor and apply exact Source-to-meters * worldmodelScale * playerScale
        Matrix4f playerHandMat = pWorld[matchedPlayerBone];
        float targetScale = WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS
                * weaponConfig.worldmodelScale()
                * playerScale;
        Matrix4f attachMat = buildRescaledBoneTransform(playerHandMat, targetScale);

        int count = wBones.size();
        Matrix4f[] worldOut = new Matrix4f[count];
        byte[] state = new byte[count];
        worldOut[matchedWorldRoot] = attachMat;
        state[matchedWorldRoot] = 2;

        for (int i = 0; i < count; i++) {
            if (state[i] == 0) {
                resolveWorldBindHierarchy(i, wBones, attachMat, worldOut, state);
            }
        }

        Matrix4f[] skinning = new Matrix4f[count];
        for (int i = 0; i < count; i++) {
            skinning[i] = new Matrix4f(worldOut[i]).mul(wBones.get(i).poseToBone());
        }
        return new ModelPoseResult(skinning, worldOut, Map.of());
    }

    private static void resolveWorldBindHierarchy(
            int idx,
            List<SourceBone> bones,
            Matrix4f rootAttach,
            Matrix4f[] worldOut,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = bones.get(idx);
        Matrix4f local = new Matrix4f().translationRotate(
                bone.restPos(),
                new Quaternionf(bone.restQuat()).normalize()
        );
        int parent = bone.parentIndex();
        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveWorldBindHierarchy(parent, bones, rootAttach, worldOut, state);
            }
            worldOut[idx] = new Matrix4f(worldOut[parent]).mul(local);
        } else {
            worldOut[idx] = new Matrix4f(rootAttach).mul(local);
        }
        state[idx] = 2;
    }

    private static Matrix4f buildRescaledBoneTransform(Matrix4f sourceMat, float uniformScale) {
        Vector3f pos = sourceMat.getTranslation(new Vector3f());
        Vector3f colX = new Vector3f(sourceMat.m00(), sourceMat.m01(), sourceMat.m02());
        Vector3f colY = new Vector3f(sourceMat.m10(), sourceMat.m11(), sourceMat.m12());
        Vector3f colZ = new Vector3f(sourceMat.m20(), sourceMat.m21(), sourceMat.m22());

        float lx = colX.length();
        float ly = colY.length();
        float lz = colZ.length();
        if (Float.isFinite(lx) && lx > 1.0e-6f) {
            colX.div(lx);
        } else {
            colX.set(1.0f, 0.0f, 0.0f);
        }
        if (Float.isFinite(ly) && ly > 1.0e-6f) {
            colY.div(ly);
        } else {
            colY.set(0.0f, 1.0f, 0.0f);
        }
        if (Float.isFinite(lz) && lz > 1.0e-6f) {
            colZ.div(lz);
        } else {
            colZ.set(0.0f, 0.0f, 1.0f);
        }

        float s = Float.isFinite(uniformScale) && uniformScale > 0.0f
                ? uniformScale
                : WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
        return new Matrix4f(
                colX.x * s, colX.y * s, colX.z * s, 0.0f,
                colY.x * s, colY.y * s, colY.z * s, 0.0f,
                colZ.x * s, colZ.y * s, colZ.z * s, 0.0f,
                pos.x, pos.y, pos.z, 1.0f
        );
    }

    private static int findMatchingPlayerHandBone(
            String worldBoneName,
            boolean rightHand,
            Map<String, Integer> playerExact,
            Map<String, Integer> playerShort
    ) {
        String lower = worldBoneName.toLowerCase(Locale.ROOT);
        if (!rightHand) {
            // If a right-hand-authored w_ model (e.g. ValveBiped.Bip01_R_Hand) is held in the left hand,
            // remap it to the player's matching left-hand bone.
            String remapped = swapRightToLeftBoneName(lower);
            if (!remapped.equals(lower)) {
                Integer idx = playerExact.get(remapped);
                if (idx != null) {
                    return idx;
                }
                idx = playerShort.get(stripValveBipedPrefix(remapped));
                if (idx != null) {
                    return idx;
                }
            }
        }
        Integer idx = playerExact.get(lower);
        if (idx != null) {
            return idx;
        }
        idx = playerShort.get(stripValveBipedPrefix(lower));
        return idx != null ? idx : -1;
    }

    private static String swapRightToLeftBoneName(String lower) {
        if (lower.contains("_r_")) {
            return lower.replace("_r_", "_l_");
        }
        if (lower.endsWith("_r")) {
            return lower.substring(0, lower.length() - 2) + "_l";
        }
        if (lower.contains("right")) {
            return lower.replace("right", "left");
        }
        return lower;
    }

    private static boolean hasMatchedHandOrForearm(
            LoadedSourceModel playerModel,
            BitSet armBones,
            Map<String, Integer> weaponExactLookup,
            Map<String, Integer> weaponShortLookup
    ) {
        List<SourceBone> bones = playerModel.bones();
        for (int i = armBones.nextSetBit(0); i >= 0 && i < bones.size(); i = armBones.nextSetBit(i + 1)) {
            String name = bones.get(i).name();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("hand") || lower.contains("forearm") || lower.contains("wrist")) {
                if (findWeaponBoneIndex(name, weaponExactLookup, weaponShortLookup) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private static @Nullable Integer findWeaponBoneIndex(
            String boneName,
            Map<String, Integer> exactLookup,
            Map<String, Integer> shortLookup
    ) {
        String lower = boneName.toLowerCase(Locale.ROOT);
        Integer exact = exactLookup.get(lower);
        if (exact != null) {
            return exact;
        }
        return shortLookup.get(stripValveBipedPrefix(lower));
    }

    private static String stripValveBipedPrefix(String lowerName) {
        if (lowerName.startsWith("valvebiped.")) {
            return lowerName.substring("valvebiped.".length());
        }
        return lowerName;
    }

    private static boolean isViewmodelCapable(LoadedSourceModel model, String mdlPath) {
        boolean multiFrame = hasMultiFrameAnimation(model);
        if (WeaponClassifier.isLikelyWorldModel(model.modelId(), mdlPath) && !multiFrame) {
            return false;
        }
        if (multiFrame) {
            return true;
        }
        for (SourceBone bone : model.bones()) {
            String lower = bone.name().toLowerCase(Locale.ROOT);
            if (lower.contains("bip01_r_hand") || lower.contains("bip01_l_hand")
                    || lower.contains("bip01_r_forearm") || lower.contains("bip01_l_forearm")
                    || lower.contains("v_weapon")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMultiFrameAnimation(LoadedSourceModel model) {
        if (model.sequences().size() > 1) {
            return true;
        }
        for (SourceSequence seq : model.sequences()) {
            if (seq.frames().size() > 1) {
                return true;
            }
        }
        return false;
    }

    private static BitSet collectBoneSubtree(List<SourceBone> bones, int rootIdx) {
        BitSet bits = new BitSet();
        if (rootIdx < 0 || rootIdx >= bones.size()) {
            return bits;
        }
        bits.set(rootIdx);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < bones.size(); i++) {
                if (bits.get(i)) {
                    continue;
                }
                int parent = bones.get(i).parentIndex();
                if (parent >= 0 && parent < bones.size() && bits.get(parent)) {
                    bits.set(i);
                    changed = true;
                }
            }
        }
        return bits;
    }

    private static int countSkinnedVertices(List<SourceMesh> meshes, BitSet boneSet) {
        int count = 0;
        for (SourceMesh mesh : meshes) {
            int vertCount = mesh.vertexCount();
            int[] boneIds = mesh.boneIds();
            float[] weights = mesh.boneWeights();
            for (int v = 0; v < vertCount; v++) {
                int base = v * 4;
                if (base + 3 >= boneIds.length || base + 3 >= weights.length) {
                    break;
                }
                float matchedW = 0.0f;
                float totalW = 0.0f;
                for (int k = 0; k < 4; k++) {
                    float w = weights[base + k];
                    if (w <= 0.0f) {
                        continue;
                    }
                    totalW += w;
                    int id = boneIds[base + k];
                    if (id >= 0 && boneSet.get(id)) {
                        matchedW += w;
                    }
                }
                if (totalW > 0.0f && matchedW >= totalW * 0.45f) {
                    count++;
                }
            }
        }
        return count;
    }

    public static ModelAppearanceConfig buildWeaponAppearance(String modelId, GModWeaponConfig config) {
        return new ModelAppearanceConfig(
                modelId,
                config.skin(),
                config.bodygroups(),
                ModelAppearanceConfig.DEFAULT_PLAYER_COLOR_RGB,
                Map.of(),
                1.0f,
                "AUTO",
                "",
                false,
                false,
                0.0f
        );
    }

    /**
     * Renders TFA / SWEP Construction Kit {@code VElements} or {@code WElements} attached sub-models
     * onto their resolved bone (or {@code rel} element) world transform matrices.
     */
    public static void renderTfaAttachedElements(
            SourceModelRenderer renderer,
            ISourceModelManager manager,
            LoadedSourceModel parentModel,
            Matrix4f[] parentWorldBones,
            List<TfaSwepData.AttachedElement> elements,
            ModelAppearanceConfig baseAppearance,
            boolean useBlaze3D,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay,
            float partialTick
    ) {
        if (renderer == null || manager == null || parentModel == null
                || parentWorldBones == null || parentWorldBones.length == 0
                || elements == null || elements.isEmpty()) {
            return;
        }

        Map<String, Integer> boneExact = new HashMap<>(parentModel.bones().size() * 2);
        Map<String, Integer> boneShort = new HashMap<>(parentModel.bones().size() * 2);
        for (int i = 0; i < parentModel.bones().size() && i < parentWorldBones.length; i++) {
            if (parentWorldBones[i] == null) {
                continue;
            }
            String lower = parentModel.bones().get(i).name().toLowerCase(Locale.ROOT);
            boneExact.putIfAbsent(lower, i);
            boneShort.putIfAbsent(stripValveBipedPrefix(lower), i);
        }

        Map<String, TfaSwepData.AttachedElement> byLowerName = new HashMap<>(elements.size() * 2);
        for (TfaSwepData.AttachedElement el : elements) {
            if (!el.name().isBlank()) {
                byLowerName.putIfAbsent(el.name().toLowerCase(Locale.ROOT), el);
            }
        }
        Map<String, Matrix4f> resolvedElementMats = new HashMap<>(elements.size() * 2);

        for (TfaSwepData.AttachedElement el : elements) {
            if (!el.isRenderableModel()) {
                continue;
            }
            Matrix4f elemMat = resolveTfaElementWorldMatrix(
                    el, byLowerName, resolvedElementMats, parentWorldBones, boneExact, boneShort, new HashSet<>()
            );
            if (elemMat == null) {
                continue;
            }
            LoadedSourceModel elemModel = manager.getOrLoad(el.modelPath());
            if (elemModel == null) {
                continue;
            }

            ModelPoseResult elemPose = WeaponAnimPlaybackState.evaluateBindPoseWithBasis(elemModel, elemMat);
            Map<String, Integer> bgByName = resolveElementBodygroups(elemModel, el.bodygroups());
            int effectiveSkin = el.skin() > 0 ? el.skin() : baseAppearance.skin();
            ModelAppearanceConfig elemAppearance = new ModelAppearanceConfig(
                    elemModel.modelId(),
                    effectiveSkin,
                    bgByName,
                    ModelAppearanceConfig.DEFAULT_PLAYER_COLOR_RGB,
                    Map.of(),
                    1.0f,
                    "AUTO",
                    "",
                    false,
                    false,
                    0.0f
            );

            if (useBlaze3D) {
                renderer.renderPreEvaluatedBlaze3D(
                        elemModel,
                        elemAppearance,
                        elemPose,
                        poseStack,
                        bufferSource,
                        packedLight,
                        packedOverlay
                );
            } else {
                renderer.renderPreEvaluatedWorldModel(
                        elemModel,
                        elemAppearance,
                        elemPose,
                        poseStack,
                        bufferSource,
                        packedLight,
                        packedOverlay,
                        0.0f,
                        partialTick
                );
            }
        }
    }

    private static @Nullable Matrix4f resolveTfaElementWorldMatrix(
            TfaSwepData.AttachedElement el,
            Map<String, TfaSwepData.AttachedElement> byLowerName,
            Map<String, Matrix4f> cache,
            Matrix4f[] parentWorldBones,
            Map<String, Integer> boneExact,
            Map<String, Integer> boneShort,
            Set<String> visiting
    ) {
        String key = el.name().toLowerCase(Locale.ROOT);
        Matrix4f existing = cache.get(key);
        if (existing != null) {
            return existing;
        }
        if (!visiting.add(key)) {
            return null;
        }
        try {
            Matrix4f parentMat = null;
            if (!el.rel().isBlank()) {
                TfaSwepData.AttachedElement relEl = byLowerName.get(el.rel().toLowerCase(Locale.ROOT));
                if (relEl != null) {
                    parentMat = resolveTfaElementWorldMatrix(
                            relEl, byLowerName, cache, parentWorldBones, boneExact, boneShort, visiting
                    );
                }
            }
            if (parentMat == null) {
                Integer bIdx = null;
                if (!el.bone().isBlank()) {
                    bIdx = findWeaponBoneIndex(el.bone(), boneExact, boneShort);
                }
                if (bIdx == null) {
                    bIdx = findWeaponBoneIndex("ValveBiped.Bip01_R_Hand", boneExact, boneShort);
                }
                int safeIdx = (bIdx != null && bIdx >= 0 && bIdx < parentWorldBones.length) ? bIdx : 0;
                parentMat = parentWorldBones[safeIdx];
            }
            if (parentMat == null) {
                return null;
            }
            Matrix4f result = el.bonemerge()
                    ? new Matrix4f(parentMat)
                    : WeaponAnimPlaybackState.computeTfaElementMatrix(parentMat, el);
            cache.put(key, result);
            return result;
        } finally {
            visiting.remove(key);
        }
    }

    private static Map<String, Integer> resolveElementBodygroups(
            LoadedSourceModel elemModel,
            Map<Integer, Integer> indexMap
    ) {
        if (indexMap.isEmpty() || elemModel.bodyParts().isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> out = new HashMap<>(indexMap.size() * 2);
        List<SourceBodyPart> parts = elemModel.bodyParts();
        for (Map.Entry<Integer, Integer> e : indexMap.entrySet()) {
            int idx = e.getKey();
            if (idx >= 0 && idx < parts.size()) {
                out.put(parts.get(idx).name(), e.getValue());
            }
        }
        return out;
    }

    private static int findPlayerHandBoneIndex(
            LoadedSourceModel playerModel,
            ModelPoseResult playerPose,
            boolean rightHand
    ) {
        Matrix4f[] pWorld = playerPose.worldBoneMatrices();
        List<SourceBone> pBones = playerModel.bones();
        if (pWorld.length == 0 || pBones.isEmpty()) {
            return -1;
        }
        Map<String, Integer> playerExact = new HashMap<>(pBones.size() * 2);
        Map<String, Integer> playerShort = new HashMap<>(pBones.size() * 2);
        for (int i = 0; i < pBones.size() && i < pWorld.length; i++) {
            if (pWorld[i] == null) {
                continue;
            }
            String lower = pBones.get(i).name().toLowerCase(Locale.ROOT);
            playerExact.putIfAbsent(lower, i);
            playerShort.putIfAbsent(stripValveBipedPrefix(lower), i);
        }
        return findMatchingPlayerHandBone("ValveBiped.Bip01_R_Hand", rightHand, playerExact, playerShort);
    }
}
