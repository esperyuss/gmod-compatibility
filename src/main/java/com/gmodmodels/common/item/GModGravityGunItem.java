package com.gmodmodels.common.item;

import com.gmodmodels.common.gravity.GravityGunManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Garry's Mod-inspired Gravity / Physics Gun for grabbing, moving, rotating, freezing, and punting entities.
 */
public class GModGravityGunItem extends Item {
    public GModGravityGunItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player instanceof ServerPlayer serverPlayer) {
            if (serverPlayer.isShiftKeyDown() && GravityGunManager.isHolding(serverPlayer)) {
                GravityGunManager.freezeAndRelease(serverPlayer);
            } else {
                GravityGunManager.toggleGrabOrRelease(serverPlayer);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target, InteractionHand hand) {
        if (player instanceof ServerPlayer serverPlayer) {
            if (serverPlayer.isShiftKeyDown() && GravityGunManager.isHolding(serverPlayer)) {
                GravityGunManager.freezeAndRelease(serverPlayer);
            } else {
                GravityGunManager.toggleGrabOrRelease(serverPlayer);
            }
        }
        return InteractionResult.sidedSuccess(player.level().isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("tooltip.gmodmodels.gravity_gun.grab")
                .withStyle(ChatFormatting.AQUA));
        tooltip.add(Component.translatable("tooltip.gmodmodels.gravity_gun.punt")
                .withStyle(ChatFormatting.GOLD));
        tooltip.add(Component.translatable("tooltip.gmodmodels.gravity_gun.scroll")
                .withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("tooltip.gmodmodels.gravity_gun.freeze")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
