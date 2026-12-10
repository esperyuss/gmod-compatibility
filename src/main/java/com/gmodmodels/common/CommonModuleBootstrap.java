package com.gmodmodels.common;

import com.gmodmodels.common.registry.ModAttachments;
import com.gmodmodels.common.registry.ModCreativeTabs;
import com.gmodmodels.common.registry.ModDataComponents;
import com.gmodmodels.common.registry.ModEntities;
import com.gmodmodels.common.registry.ModItems;
import net.neoforged.bus.api.IEventBus;

/**
 * Bootstrap hook for common registries, entities, items, attachments, and data components.
 */
public final class CommonModuleBootstrap {
    private CommonModuleBootstrap() {
    }

    public static void init(IEventBus modBus) {
        ModDataComponents.register(modBus);
        ModAttachments.register(modBus);
        ModEntities.register(modBus);
        ModItems.register(modBus);
        ModCreativeTabs.register(modBus);
    }
}
