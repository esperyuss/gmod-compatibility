package com.gmodmodels.common.registry;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelAppearanceConfig;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Custom item data components for storing Source model and weapon configurations on mod items.
 */
public final class ModDataComponents {
    public static final DeferredRegister.DataComponents DATA_COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, GModModelsMod.MOD_ID);

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<ModelAppearanceConfig>> MODEL_CONFIG =
            DATA_COMPONENTS.registerComponentType("model_config", builder -> builder
                    .persistent(ModelAppearanceConfig.CODEC)
                    .networkSynchronized(ModelAppearanceConfig.STREAM_CODEC));

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<GModWeaponConfig>> WEAPON_CONFIG =
            DATA_COMPONENTS.registerComponentType("weapon_config", builder -> builder
                    .persistent(GModWeaponConfig.CODEC)
                    .networkSynchronized(GModWeaponConfig.STREAM_CODEC));

    private ModDataComponents() {
    }

    public static void register(IEventBus modBus) {
        DATA_COMPONENTS.register(modBus);
    }
}
