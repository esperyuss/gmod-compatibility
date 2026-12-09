package com.gmodmodels.client.api;

import com.gmodmodels.api.ModelAppearanceConfig;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Client-side bridge between common gameplay/network code and client UI/attachment state.
 */
public interface IGModClientBridge {
    void openModelSelectorScreen(@Nullable Integer entityId, ModelAppearanceConfig initialConfig);

    ModelAppearanceConfig getPlayerAppearance(Player player);

    void sendUpdatePlayerAppearance(ModelAppearanceConfig config);

    void sendSpawnFigure(ModelAppearanceConfig config);

    void sendUpdateFigure(int entityId, ModelAppearanceConfig config, float yaw);

    void sendDeleteFigure(int entityId);
}
