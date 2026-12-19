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

    default void openFigureEditorScreen(int entityId) {
    }

    default void openNextbotConfigScreen(int entityId) {
    }

    default void openNextbotBrowserScreen() {
    }

    default String getSelectedNextbotId() {
        return "";
    }

    default void setSelectedNextbotId(String id) {
    }

    default void sendConfigureFigure(
            int entityId,
            ModelAppearanceConfig config,
            float yaw,
            boolean applyYaw,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean restartEmote,
            boolean physicsActive,
            byte ragdollAction
    ) {
    }

    default void sendDuplicateFigure(
            int sourceEntityId,
            ModelAppearanceConfig config,
            float yaw,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean physicsActive,
            boolean ragdolled
    ) {
    }

    default void sendSyncAllFiguresEmote(
            int sourceEntityId,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean restartEmote
    ) {
    }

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
