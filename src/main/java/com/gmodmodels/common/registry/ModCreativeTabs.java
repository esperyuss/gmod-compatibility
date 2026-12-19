package com.gmodmodels.common.registry;

import com.gmodmodels.GModModelsMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Creative mode tab registration for GMod Models.
 */
public final class ModCreativeTabs {
    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, GModModelsMod.MOD_ID);

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> GMOD_MODELS_TAB =
            CREATIVE_MODE_TABS.register("gmod_models", () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup." + GModModelsMod.MOD_ID))
                    .icon(() -> new ItemStack(ModItems.GMOD_TOOLGUN.get()))
                    .displayItems((parameters, output) -> {
                        output.accept(ModItems.GMOD_TOOLGUN.get());
                        output.accept(ModItems.GMOD_GRAVITY_GUN.get());
                        output.accept(ModItems.GMOD_WEAPON.get());
                        output.accept(ModItems.GMOD_MODEL_EDITOR.get());
                        output.accept(ModItems.GMOD_NEXTBOT_SPAWNER.get());
                    })
                    .build());

    private ModCreativeTabs() {
    }

    public static void register(IEventBus modBus) {
        CREATIVE_MODE_TABS.register(modBus);
    }
}
