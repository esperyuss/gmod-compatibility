package com.gmodmodels.common.registry;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.item.GModGravityGunItem;
import com.gmodmodels.common.item.GModModelEditorItem;
import com.gmodmodels.common.item.GModNextbotSpawnerItem;
import com.gmodmodels.common.item.GModToolgunItem;
import com.gmodmodels.common.item.GModWeaponItem;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Item registrations for GMod Models.
 */
public final class ModItems {
    public static final DeferredRegister.Items ITEMS =
            DeferredRegister.createItems(GModModelsMod.MOD_ID);

    public static final DeferredItem<GModToolgunItem> GMOD_TOOLGUN =
            ITEMS.register("gmod_toolgun", () -> new GModToolgunItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<GModGravityGunItem> GMOD_GRAVITY_GUN =
            ITEMS.register("gmod_gravity_gun", () -> new GModGravityGunItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<GModWeaponItem> GMOD_WEAPON =
            ITEMS.register("gmod_weapon", () -> new GModWeaponItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<GModModelEditorItem> GMOD_MODEL_EDITOR =
            ITEMS.register("gmod_model_editor", () -> new GModModelEditorItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<GModNextbotSpawnerItem> GMOD_NEXTBOT_SPAWNER =
            ITEMS.register("gmod_nextbot_spawner", () -> new GModNextbotSpawnerItem(new Item.Properties().stacksTo(1)));

    private ModItems() {
    }

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
    }
}
