package com.gmodmodels.client.render;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.animation.RagdollLimbPhysics;
import com.gmodmodels.client.ragdoll.ClientMobRagdollController;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-mixin client renderer for ragdolled Minecraft {@link LivingEntity} mobs.
 *
 * <p>Applies the authoritative 3D rigid-body orientation around the mob's center of mass, drives
 * articulated floppy limbs ({@link RagdollLimbPhysics}) across {@link HumanoidModel},
 * {@link HierarchicalModel}, {@code QuadrupedModel}, and generic {@link EntityModel}s, preserves all
 * vanilla {@link RenderLayer}s (armor, wool, villager robes, saddles, held items, glowing eyes),
 * and cleanly restores shared {@link ModelPart} poses after every draw call.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class MobRagdollRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(MobRagdollRenderer.class);

    private enum LimbRole {
        HEAD,
        RIGHT_ARM,
        LEFT_ARM,
        JOINED_ARMS,
        RIGHT_LEG,
        LEFT_LEG,
        RIGHT_FRONT_LEG,
        LEFT_FRONT_LEG,
        TAIL
    }

    private record FieldLimbBinding(Field field, LimbRole role) {
    }

    private record BoundPart(ModelPart part, LimbRole role, PartPose savedPose) {
    }

    private static final Map<Class<?>, List<FieldLimbBinding>> FIELD_CACHE = new ConcurrentHashMap<>();

    private static final String[] HIERARCHICAL_CANDIDATE_NAMES = {
            "head", "neck", "hat", "headwear",
            "right_arm", "left_arm", "arms", "right_wing", "left_wing",
            "right_leg", "left_leg",
            "right_hind_leg", "left_hind_leg", "right_front_leg", "left_front_leg",
            "right_middle_hind_leg", "left_middle_hind_leg",
            "right_middle_front_leg", "left_middle_front_leg",
            "leg0", "leg1", "leg2", "leg3", "leg4", "leg5", "leg6", "leg7",
            "tail", "tail1", "tail2"
    };

    private static final @Nullable Field LAYERS_FIELD;
    private static final @Nullable Method SCALE_METHOD;
    private static final @Nullable Method GET_RENDER_TYPE_METHOD;
    private static final @Nullable Method GET_WHITE_OVERLAY_METHOD;
    private static final @Nullable Method GET_BOB_METHOD;
    private static final @Nullable Method IS_BODY_VISIBLE_METHOD;

    static {
        Field layersF = null;
        Method scaleM = null;
        Method renderTypeM = null;
        Method whiteOverlayM = null;
        Method bobM = null;
        Method visibleM = null;
        try {
            layersF = LivingEntityRenderer.class.getDeclaredField("layers");
            layersF.setAccessible(true);
        } catch (Throwable t) {
            LOGGER.debug("Could not access LivingEntityRenderer.layers: {}", t.getMessage());
        }
        try {
            scaleM = LivingEntityRenderer.class.getDeclaredMethod("scale", LivingEntity.class, PoseStack.class, float.class);
            scaleM.setAccessible(true);
        } catch (Throwable t) {
            LOGGER.debug("Could not access LivingEntityRenderer.scale: {}", t.getMessage());
        }
        try {
            renderTypeM = LivingEntityRenderer.class.getDeclaredMethod(
                    "getRenderType", LivingEntity.class, boolean.class, boolean.class, boolean.class);
            renderTypeM.setAccessible(true);
        } catch (Throwable t) {
            LOGGER.debug("Could not access LivingEntityRenderer.getRenderType: {}", t.getMessage());
        }
        try {
            whiteOverlayM = LivingEntityRenderer.class.getDeclaredMethod(
                    "getWhiteOverlayProgress", LivingEntity.class, float.class);
            whiteOverlayM.setAccessible(true);
        } catch (Throwable t) {
            LOGGER.debug("Could not access LivingEntityRenderer.getWhiteOverlayProgress: {}", t.getMessage());
        }
        try {
            bobM = LivingEntityRenderer.class.getDeclaredMethod("getBob", LivingEntity.class, float.class);
            bobM.setAccessible(true);
        } catch (Throwable t) {
            LOGGER.debug("Could not access LivingEntityRenderer.getBob: {}", t.getMessage());
        }
        try {
            visibleM = LivingEntityRenderer.class.getDeclaredMethod("isBodyVisible", LivingEntity.class);
            visibleM.setAccessible(true);
        } catch (Throwable t) {
            LOGGER.debug("Could not access LivingEntityRenderer.isBodyVisible: {}", t.getMessage());
        }
        LAYERS_FIELD = layersF;
        SCALE_METHOD = scaleM;
        GET_RENDER_TYPE_METHOD = renderTypeM;
        GET_WHITE_OVERLAY_METHOD = whiteOverlayM;
        GET_BOB_METHOD = bobM;
        IS_BODY_VISIBLE_METHOD = visibleM;
    }

    private MobRagdollRenderer() {
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @SubscribeEvent
    public static void onRenderLivingPre(RenderLivingEvent.Pre event) {
        LivingEntity entity = event.getEntity();
        ClientMobRagdollController controller = ClientMobRagdollController.getInstance();
        ClientMobRagdollController.ClientRagdollState state = controller.getState(entity);
        if (state == null) {
            return;
        }

        event.setCanceled(true);
        if (!SourceModelRenderer.shouldRenderCurrentPass()) {
            return;
        }

        boolean inShadowPass = IrisCompat.isRenderingShadowPass();
        float partialTick = event.getPartialTick();
        controller.stepLimbsForRender(entity, state, partialTick, inShadowPass);

        LivingEntityRenderer renderer = event.getRenderer();
        EntityModel model = renderer.getModel();
        if (model == null) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        boolean bodyVisible = invokeIsBodyVisible(renderer, entity);
        boolean translucent = !bodyVisible && (mc.player == null || !entity.isInvisibleTo(mc.player));
        boolean glowing = mc.shouldEntityAppearGlowing(entity);

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource bufferSource = event.getMultiBufferSource();
        int packedLight = event.getPackedLight();

        List<BoundPart> modifiedParts = new ArrayList<>(12);
        poseStack.pushPose();
        try {
            model.attackTime = 0.0f;
            model.riding = false;
            model.young = entity.isBaby();

            float bob = invokeGetBob(renderer, entity, partialTick);

            // 1. Apply 3D rigid-body orientation around COM (identical basis to GModEntityRenderer)
            Quaternionf qRender = state.getInterpolatedOrientation(partialTick);
            float comHeight = state.getInterpolatedSupportDownY(partialTick);
            float localComY = state.localComY;

            poseStack.translate(0.0f, comHeight, 0.0f);
            poseStack.mulPose(qRender);
            poseStack.translate(0.0f, -localComY, 0.0f);

            // 2. Enter Minecraft EntityModel space (model -Z is front -> Ry(180) aligns with local +Z)
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
            float entityScale = entity.getScale();
            poseStack.scale(entityScale, entityScale, entityScale);
            poseStack.scale(-1.0f, -1.0f, 1.0f);
            invokeScale(renderer, entity, poseStack, partialTick);
            poseStack.translate(0.0f, -1.501f, 0.0f);

            // 3. Reset model to clean base pose, then apply articulated ragdoll limb rotations
            model.prepareMobModel(entity, 0.0f, 0.0f, partialTick);
            model.setupAnim(entity, 0.0f, 0.0f, bob, 0.0f, 0.0f);
            applyRagdollLimbs(model, state.limbs, modifiedParts);

            // 4. Render base mob geometry
            RenderType renderType = invokeGetRenderType(renderer, entity, bodyVisible, translucent, glowing);
            if (renderType != null) {
                VertexConsumer vc = bufferSource.getBuffer(renderType);
                float whiteOverlay = invokeGetWhiteOverlay(renderer, entity, partialTick);
                int overlay = LivingEntityRenderer.getOverlayCoords(entity, whiteOverlay);
                int color = translucent ? 0x26FFFFFF : 0xFFFFFFFF;
                model.renderToBuffer(poseStack, vc, packedLight, overlay, color);
            }

            // 5. Render all vanilla RenderLayers (armor, sheep wool, villager outfit, held items, glowing eyes)
            if (!entity.isSpectator()) {
                List<RenderLayer> layers = getLayers(renderer);
                if (layers != null) {
                    for (RenderLayer layer : layers) {
                        try {
                            layer.render(poseStack, bufferSource, packedLight, entity, 0.0f, 0.0f, partialTick, bob, 0.0f, 0.0f);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } finally {
            for (int i = modifiedParts.size() - 1; i >= 0; i--) {
                BoundPart bp = modifiedParts.get(i);
                bp.part().loadPose(bp.savedPose());
            }
            poseStack.popPose();
        }
    }

    private static void applyRagdollLimbs(
            EntityModel<?> model,
            RagdollLimbPhysics.LimbState limbs,
            List<BoundPart> modifiedOut
    ) {
        Map<ModelPart, Boolean> seen = new IdentityHashMap<>();

        if (model instanceof HumanoidModel<?> humanoid) {
            bindAndApply(humanoid.head, LimbRole.HEAD, limbs, seen, modifiedOut);
            bindAndApply(humanoid.rightArm, LimbRole.RIGHT_ARM, limbs, seen, modifiedOut);
            bindAndApply(humanoid.leftArm, LimbRole.LEFT_ARM, limbs, seen, modifiedOut);
            bindAndApply(humanoid.rightLeg, LimbRole.RIGHT_LEG, limbs, seen, modifiedOut);
            bindAndApply(humanoid.leftLeg, LimbRole.LEFT_LEG, limbs, seen, modifiedOut);
            if (humanoid.hat != null && seen.put(humanoid.hat, Boolean.TRUE) == null) {
                modifiedOut.add(new BoundPart(humanoid.hat, LimbRole.HEAD, humanoid.hat.storePose()));
                humanoid.hat.copyFrom(humanoid.head);
            }
        }

        if (model instanceof HierarchicalModel<?> hierarchical) {
            for (String partName : HIERARCHICAL_CANDIDATE_NAMES) {
                Optional<ModelPart> found = hierarchical.getAnyDescendantWithName(partName);
                if (found.isPresent()) {
                    LimbRole role = classifyPartName(partName);
                    if (role != null) {
                        bindAndApply(found.get(), role, limbs, seen, modifiedOut);
                    }
                }
            }
        }

        // Generic field-based discovery for QuadrupedModel (Cow/Pig/Sheep), Wolf, Cat, Horse, Chicken, etc.
        List<FieldLimbBinding> bindings = FIELD_CACHE.computeIfAbsent(model.getClass(), MobRagdollRenderer::discoverFieldBindings);
        for (FieldLimbBinding binding : bindings) {
            try {
                Object val = binding.field().get(model);
                if (val instanceof ModelPart part) {
                    bindAndApply(part, binding.role(), limbs, seen, modifiedOut);
                }
            } catch (IllegalAccessException ignored) {
            }
        }
    }

    private static void bindAndApply(
            @Nullable ModelPart part,
            LimbRole role,
            RagdollLimbPhysics.LimbState limbs,
            Map<ModelPart, Boolean> seen,
            List<BoundPart> modifiedOut
    ) {
        if (part == null || seen.put(part, Boolean.TRUE) != null) {
            return;
        }
        modifiedOut.add(new BoundPart(part, role, part.storePose()));
        switch (role) {
            case HEAD -> {
                part.xRot += limbs.headPitch;
                part.yRot += limbs.headYaw;
                part.zRot += limbs.headRoll;
            }
            case RIGHT_ARM -> {
                part.xRot = limbs.rightArmPitch;
                part.zRot = limbs.rightArmRoll;
            }
            case LEFT_ARM -> {
                part.xRot = limbs.leftArmPitch;
                part.zRot = limbs.leftArmRoll;
            }
            case JOINED_ARMS -> {
                part.xRot += (limbs.rightArmPitch + limbs.leftArmPitch) * 0.35f;
                part.zRot += (limbs.rightArmRoll + limbs.leftArmRoll) * 0.25f;
            }
            case RIGHT_LEG -> {
                part.xRot = limbs.rightLegPitch;
                part.zRot = limbs.rightLegRoll;
            }
            case LEFT_LEG -> {
                part.xRot = limbs.leftLegPitch;
                part.zRot = limbs.leftLegRoll;
            }
            case RIGHT_FRONT_LEG -> {
                part.xRot = limbs.rightArmPitch * 0.72f;
                part.zRot = limbs.rightArmRoll * 0.55f;
            }
            case LEFT_FRONT_LEG -> {
                part.xRot = limbs.leftArmPitch * 0.72f;
                part.zRot = limbs.leftArmRoll * 0.55f;
            }
            case TAIL -> {
                part.xRot += limbs.tailPitch;
                part.yRot += limbs.tailYaw;
            }
        }
    }

    private static List<FieldLimbBinding> discoverFieldBindings(Class<?> modelClass) {
        List<FieldLimbBinding> out = new ArrayList<>();
        Class<?> cur = modelClass;
        while (cur != null && cur != Object.class && EntityModel.class.isAssignableFrom(cur)) {
            for (Field f : cur.getDeclaredFields()) {
                if (f.getType() != ModelPart.class) {
                    continue;
                }
                LimbRole role = classifyPartName(f.getName());
                if (role != null) {
                    try {
                        f.setAccessible(true);
                        out.add(new FieldLimbBinding(f, role));
                    } catch (Throwable ignored) {
                    }
                }
            }
            cur = cur.getSuperclass();
        }
        return List.copyOf(out);
    }

    private static @Nullable LimbRole classifyPartName(String rawName) {
        if (rawName == null || rawName.isEmpty()) {
            return null;
        }
        String lower = rawName.toLowerCase(Locale.ROOT);
        if (lower.equals("body") || lower.equals("root") || lower.equals("torso")) {
            return null;
        }
        if (lower.contains("tail")) {
            return LimbRole.TAIL;
        }
        if (lower.contains("head") || lower.equals("neck") || lower.equals("hat")) {
            return LimbRole.HEAD;
        }
        if (lower.equals("arms")) {
            return LimbRole.JOINED_ARMS;
        }
        boolean isRight = lower.contains("right") || lower.endsWith("_r");
        boolean isLeft = lower.contains("left") || lower.endsWith("_l");
        if (lower.contains("arm") || lower.contains("wing") || lower.contains("sleeve")) {
            if (isRight) {
                return LimbRole.RIGHT_ARM;
            }
            if (isLeft) {
                return LimbRole.LEFT_ARM;
            }
        }
        if (lower.contains("front") && lower.contains("leg")) {
            if (isRight) {
                return LimbRole.RIGHT_FRONT_LEG;
            }
            if (isLeft) {
                return LimbRole.LEFT_FRONT_LEG;
            }
        }
        if (lower.contains("leg") || lower.contains("pants") || lower.contains("foot")) {
            if (isRight || lower.endsWith("0") || lower.endsWith("2") || lower.endsWith("4") || lower.endsWith("6")) {
                return LimbRole.RIGHT_LEG;
            }
            if (isLeft || lower.endsWith("1") || lower.endsWith("3") || lower.endsWith("5") || lower.endsWith("7")) {
                return LimbRole.LEFT_LEG;
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static @Nullable List<RenderLayer> getLayers(LivingEntityRenderer renderer) {
        if (LAYERS_FIELD == null) {
            return null;
        }
        try {
            return (List<RenderLayer>) LAYERS_FIELD.get(renderer);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void invokeScale(LivingEntityRenderer<?, ?> renderer, LivingEntity entity, PoseStack poseStack, float partialTick) {
        if (SCALE_METHOD == null) {
            return;
        }
        try {
            SCALE_METHOD.invoke(renderer, entity, poseStack, partialTick);
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static @Nullable RenderType invokeGetRenderType(
            LivingEntityRenderer renderer,
            LivingEntity entity,
            boolean bodyVisible,
            boolean translucent,
            boolean glowing
    ) {
        if (GET_RENDER_TYPE_METHOD != null) {
            try {
                return (RenderType) GET_RENDER_TYPE_METHOD.invoke(renderer, entity, bodyVisible, translucent, glowing);
            } catch (Throwable ignored) {
            }
        }
        if (!bodyVisible && !translucent) {
            return null;
        }
        ResourceLocation tex = renderer.getTextureLocation(entity);
        return translucent ? RenderType.itemEntityTranslucentCull(tex) : RenderType.entityCutoutNoCull(tex);
    }

    private static float invokeGetWhiteOverlay(LivingEntityRenderer<?, ?> renderer, LivingEntity entity, float partialTick) {
        if (GET_WHITE_OVERLAY_METHOD != null) {
            try {
                Object res = GET_WHITE_OVERLAY_METHOD.invoke(renderer, entity, partialTick);
                if (res instanceof Float f && Float.isFinite(f)) {
                    return f;
                }
            } catch (Throwable ignored) {
            }
        }
        return 0.0f;
    }

    private static float invokeGetBob(LivingEntityRenderer<?, ?> renderer, LivingEntity entity, float partialTick) {
        if (GET_BOB_METHOD != null) {
            try {
                Object res = GET_BOB_METHOD.invoke(renderer, entity, partialTick);
                if (res instanceof Float f && Float.isFinite(f)) {
                    return f;
                }
            } catch (Throwable ignored) {
            }
        }
        return entity.tickCount + partialTick;
    }

    private static boolean invokeIsBodyVisible(LivingEntityRenderer<?, ?> renderer, LivingEntity entity) {
        if (IS_BODY_VISIBLE_METHOD != null) {
            try {
                Object res = IS_BODY_VISIBLE_METHOD.invoke(renderer, entity);
                if (res instanceof Boolean b) {
                    return b;
                }
            } catch (Throwable ignored) {
            }
        }
        return !entity.isInvisible();
    }
}
