package com.gmodmodels.client.gui;

import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Shared helper translating dynamic display labels (emote categories, source origins) used across
 * mod screens while keeping the underlying persisted identifiers untouched.
 */
public final class GuiText {
    private GuiText() {
    }

    public static Component emoteCategory(@Nullable String category) {
        if (category == null || category.isBlank()) {
            return Component.translatable("gui.gmodmodels.emote.category.all");
        }
        String trimmed = category.trim();
        return switch (trimmed.toLowerCase(Locale.ROOT)) {
            case "all" -> Component.translatable("gui.gmodmodels.emote.category.all");
            case "built-in", "builtin", "built in" -> Component.translatable("gui.gmodmodels.emote.category.builtin");
            case "general" -> Component.translatable("gui.gmodmodels.emote.category.general");
            case "custom" -> Component.translatable("gui.gmodmodels.emote.category.custom");
            case "fortnite" -> Component.translatable("gui.gmodmodels.emote.category.fortnite");
            case "mmd" -> Component.translatable("gui.gmodmodels.emote.category.mmd");
            case "pubg" -> Component.translatable("gui.gmodmodels.emote.category.pubg");
            case "mixamo" -> Component.translatable("gui.gmodmodels.emote.category.mixamo");
            case "gmod" -> Component.translatable("gui.gmodmodels.emote.category.gmod");
            case "tf2" -> Component.translatable("gui.gmodmodels.emote.category.tf2");
            default -> Component.literal(trimmed);
        };
    }

    public static String originTitle(@Nullable String origin) {
        if (origin == null || origin.isBlank()) {
            return Component.translatable("gui.gmodmodels.origin.other").getString();
        }
        String trimmed = origin.trim();
        if ("Builtin".equalsIgnoreCase(trimmed) || "Built-in".equalsIgnoreCase(trimmed)) {
            return Component.translatable("gui.gmodmodels.origin.builtin").getString();
        }
        if ("Other".equalsIgnoreCase(trimmed)) {
            return Component.translatable("gui.gmodmodels.origin.other").getString();
        }
        return trimmed;
    }
}
