package com.gmodmodels.common.item;

import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.gravity.GravityGunManager;
import com.gmodmodels.common.registry.ModAttachments;
import com.gmodmodels.common.registry.ModDataComponents;
import com.gmodmodels.common.registry.ModEntities;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Garry's Mod-inspired Toolgun item for spawning and configuring {@link GModFigureEntity} instances.
 */
public class GModToolgunItem extends Item {
    public GModToolgunItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Player player = context.getPlayer();
        if (player == null) {
            return InteractionResult.PASS;
        }
        Level level = context.getLevel();
        ItemStack stack = context.getItemInHand();

        if (!level.isClientSide()) {
            ModelAppearanceConfig config = resolveEffectiveConfig(stack, player);
            Direction face = context.getClickedFace();
            Vec3 hit = context.getClickLocation();

            GModFigureEntity figure = new GModFigureEntity(ModEntities.GMOD_FIGURE.get(), level);
            figure.setAppearance(config);
            float horizPad = figure.getHorizontalRadius() + 0.05f;
            float bbHeight = figure.getBbHeight();

            double spawnX = hit.x + face.getStepX() * horizPad;
            double spawnY = face == Direction.DOWN ? hit.y - bbHeight : hit.y;
            double spawnZ = hit.z + face.getStepZ() * horizPad;

            figure.setPos(spawnX, spawnY, spawnZ);
            figure.setModelYaw(GModFigureEntity.computeYawFacingPlayer(spawnX, spawnZ, player));
            if (!config.frozen()) {
                figure.setPhysicsActive(true);
            }
            if (player instanceof ServerPlayer serverPlayer) {
                GravityGunManager.recordSpawn(serverPlayer, figure);
            }
            level.addFreshEntity(figure);
            level.playSound(null, spawnX, spawnY, spawnZ, SoundEvents.AMETHYST_BLOCK_PLACE, SoundSource.PLAYERS, 0.75f, 1.15f);
        }

        return InteractionResult.sidedSuccess(level.isClientSide());
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                ModelAppearanceConfig stored = stack.get(ModDataComponents.MODEL_CONFIG.get());
                ModelAppearanceConfig initial = (stored != null && stored.isActive())
                        ? stored
                        : bridge.getPlayerAppearance(player);
                bridge.openModelSelectorScreen(null, initial);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        ModelAppearanceConfig stored = stack.get(ModDataComponents.MODEL_CONFIG.get());
        if (stored != null && stored.isActive()) {
            tooltip.add(Component.translatable("tooltip.gmodmodels.toolgun.model", stored.modelId())
                    .withStyle(ChatFormatting.AQUA));
        } else {
            tooltip.add(Component.translatable("tooltip.gmodmodels.toolgun.default")
                    .withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.translatable("tooltip.gmodmodels.toolgun.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    private static ModelAppearanceConfig resolveEffectiveConfig(ItemStack stack, Player player) {
        ModelAppearanceConfig stored = stack.get(ModDataComponents.MODEL_CONFIG.get());
        if (stored != null && stored.isActive()) {
            return stored;
        }
        return ModAttachments.getPlayerAppearance(player);
    }
}
