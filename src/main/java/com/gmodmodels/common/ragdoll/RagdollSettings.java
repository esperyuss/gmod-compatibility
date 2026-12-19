package com.gmodmodels.common.ragdoll;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/** One policy per save, shared by every dimension. */
public final class RagdollSettings extends SavedData {
    private static final Factory<RagdollSettings> FACTORY =
            new Factory<>(RagdollSettings::new, (tag, registries) -> new RagdollSettings(tag), null);
    private boolean mobs = true;
    private boolean models = true;

    public RagdollSettings() {}

    RagdollSettings(CompoundTag tag) {
        mobs = !tag.contains("Mobs") || tag.getBoolean("Mobs");
        models = !tag.contains("Models") || tag.getBoolean("Models");
    }

    public static RagdollSettings get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, "gmodmodels_ragdoll");
    }

    public boolean mobs() { return mobs; }
    public boolean models() { return models; }

    public void set(boolean mobs, boolean models) {
        this.mobs = mobs;
        this.models = models;
        setDirty();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putBoolean("Mobs", mobs);
        tag.putBoolean("Models", models);
        return tag;
    }
}
