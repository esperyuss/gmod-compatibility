package com.gmodmodels.client.api;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.WeaponAnimSlot;
import net.minecraft.world.InteractionHand;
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

    default void openWeaponConfigScreen(String modelId) {
    }

    default void onWeaponAnimSync(int entityId, InteractionHand hand, WeaponAnimSlot slot, String explicitSequence) {
    }

    default void sendGiveOrUpdateWeapon(GModWeaponConfig config, boolean giveNewIfNotHolding) {
    }

    default void sendWeaponAction(InteractionHand hand, WeaponAnimSlot slot, String explicitSequence, boolean triggerGameplay) {
    }

    default void onEmoteStateSync(int entityId, String emoteId, float facingYaw, float elapsedSeconds, boolean active) {
    }

    default void openEmoteWheelScreen() {
    }

    default void onMobRagdollSync(
            int entityId,
            boolean active,
            boolean held,
            float qx, float qy, float qz, float qw,
            float velX, float velY, float velZ,
            float angVelX, float angVelY, float angVelZ,
            float supportDownY,
            float localComY,
            float recoveryProgress
    ) {
    }
}
