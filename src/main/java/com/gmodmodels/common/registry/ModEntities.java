package com.gmodmodels.common.registry;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.entity.GModNextbotEntity;
import com.gmodmodels.common.entity.GModProjectileEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Entity type registrations for GMod Models.
 */
public final class ModEntities {
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(Registries.ENTITY_TYPE, GModModelsMod.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<GModFigureEntity>> GMOD_FIGURE =
            ENTITIES.register("gmod_figure", () -> EntityType.Builder.<GModFigureEntity>of(GModFigureEntity::new, MobCategory.MISC)
                    .sized(0.6f, 1.8f)
                    .clientTrackingRange(10)
                    .updateInterval(1)
                    .setShouldReceiveVelocityUpdates(true)
                    .build("gmod_figure"));

    public static final DeferredHolder<EntityType<?>, EntityType<GModProjectileEntity>> GMOD_PROJECTILE =
            ENTITIES.register("gmod_projectile", () -> EntityType.Builder.<GModProjectileEntity>of(GModProjectileEntity::new, MobCategory.MISC)
                    .sized(0.25f, 0.25f)
                    .clientTrackingRange(8)
                    .updateInterval(1)
                    .setShouldReceiveVelocityUpdates(true)
                    .build("gmod_projectile"));

    public static final DeferredHolder<EntityType<?>, EntityType<GModNextbotEntity>> GMOD_NEXTBOT =
            ENTITIES.register("gmod_nextbot", () -> EntityType.Builder.<GModNextbotEntity>of(GModNextbotEntity::new, MobCategory.MISC)
                    .sized(0.9f, 2.2f)
                    .clientTrackingRange(50)
                    .updateInterval(1)
                    .setShouldReceiveVelocityUpdates(true)
                    .build("gmod_nextbot"));

    private ModEntities() {
    }

    public static void register(IEventBus modBus) {
        ENTITIES.register(modBus);
    }
}
