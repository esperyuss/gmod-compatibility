package com.gmodmodels.common.item;

import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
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
 * Spawner and browser item for Garry's Mod-style 2D billboard Nextbots.
 *
 * <p>100% dedicated-server safe (client UI calls route through {@link GModClientBridgeRegistry}).
 */
public class GModNextbotSpawnerItem extends Item {
    public GModNextbotSpawnerItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Player player = context.getPlayer();
        if (player == null) {
            return InteractionResult.PASS;
        }
        Level level = context.getLevel();
        if (player.isShiftKeyDown()) {
            if (level.isClientSide()) {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.openNextbotBrowserScreen();
                }
            }
            return InteractionResult.sidedSuccess(level.isClientSide());
        }

        if (level.isClientSide()) {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            String selectedId = bridge != null ? bridge.getSelectedNextbotId() : "";
            if (selectedId == null || selectedId.isBlank()) {
                List<NextbotDefinition> loaded = NextbotCatalog.getInstance().listAll();
                if (!loaded.isEmpty()) {
                    selectedId = loaded.get(0).id();
                }
            }
            if (selectedId == null || selectedId.isBlank()) {
                player.displayClientMessage(Component.translatable("message.gmodmodels.nextbot.none_loaded"), true);
                return InteractionResult.SUCCESS;
            }
            Direction face = context.getClickedFace();
            Vec3 hit = context.getClickLocation();
            double spawnX = hit.x + face.getStepX() * 0.55;
            double spawnY = face == Direction.DOWN ? hit.y - 2.2 : hit.y;
            double spawnZ = hit.z + face.getStepZ() * 0.55;
            ModNetworking.sendSpawnNextbot(selectedId, spawnX, spawnY, spawnZ);
        }
        return InteractionResult.sidedSuccess(level.isClientSide());
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                bridge.openNextbotBrowserScreen();
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("tooltip.gmodmodels.nextbot_spawner.desc")
                .withStyle(ChatFormatting.RED));
        tooltip.add(Component.translatable("tooltip.gmodmodels.nextbot_spawner.hint")
                .withStyle(ChatFormatting.GRAY));
    }
}
