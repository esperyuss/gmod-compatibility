package com.gmodmodels.common.item;

import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.entity.GModNextbotEntity;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * Dedicated world-model configurator item for editing spawned {@link GModFigureEntity} instances
 * in real time (style, outfits, emotes, physics, and advanced pose controls).
 *
 * <p>100% dedicated-server safe (routes client UI opening through {@link GModClientBridgeRegistry}).
 */
public class GModModelEditorItem extends Item {
    public static final double MAX_PICK_RANGE = 10.0;
    public static final double PICK_AABB_INFLATE = 0.25;

    public GModModelEditorItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            Entity target = pickLookedAtTarget(level, player, MAX_PICK_RANGE);
            if (target instanceof GModNextbotEntity nextbot) {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.openNextbotConfigScreen(nextbot.getId());
                }
            } else if (target instanceof GModFigureEntity figure) {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.openFigureEditorScreen(figure.getId());
                }
            } else {
                player.displayClientMessage(Component.translatable("message.gmodmodels.editor.no_target"), true);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("tooltip.gmodmodels.model_editor.desc")
                .withStyle(ChatFormatting.GOLD));
        tooltip.add(Component.translatable("tooltip.gmodmodels.model_editor.hint")
                .withStyle(ChatFormatting.GRAY));
    }

    private static @Nullable Entity pickLookedAtTarget(Level level, Player player, double maxRange) {
        Vec3 start = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 rawEnd = start.add(look.scale(maxRange));

        BlockHitResult blockHit = level.clip(new ClipContext(
                start,
                rawEnd,
                ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE,
                player
        ));
        Vec3 end = blockHit.getType() != HitResult.Type.MISS ? blockHit.getLocation() : rawEnd;
        double bestDistSq = start.distanceToSqr(end);

        AABB searchBox = new AABB(start, end).inflate(PICK_AABB_INFLATE + 1.0);
        List<Entity> candidates = level.getEntities(
                player,
                searchBox,
                entity -> !entity.isRemoved()
                        && (entity instanceof GModFigureEntity || entity instanceof GModNextbotEntity)
        );

        Entity bestTarget = null;
        for (Entity candidate : candidates) {
            AABB inflated = candidate.getBoundingBox().inflate(PICK_AABB_INFLATE);
            if (inflated.contains(start)) {
                return candidate;
            }
            Optional<Vec3> hit = inflated.clip(start, end);
            if (hit.isPresent()) {
                double distSq = start.distanceToSqr(hit.get());
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    bestTarget = candidate;
                }
            }
        }
        return bestTarget;
    }
}
