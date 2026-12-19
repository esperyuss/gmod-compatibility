package com.gmodmodels.client.gui;

import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.config.ModLanguage;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

/**
 * Mod settings screen opened from the G menu: lets the player choose the mod interface language
 * between English (default) and Spanish, independently from Minecraft's global language.
 */
public class GModSettingsScreen extends Screen implements ModLanguageManager.LanguageRefreshable {
    private static final int BG_BACKDROP_TOP = 0xE00B1016;
    private static final int BG_BACKDROP_BOTTOM = 0xE8111822;
    private static final int BG_PANEL = 0xF0141B24;
    private static final int BG_ROW = 0xCC0F151C;
    private static final int BORDER_SUBTLE = 0xFF2B3A4E;
    private static final int ACCENT_BLUE = 0xFF3B9AE1;
    private static final int ACCENT_SELECTED = 0xFF38A169;
    private static final int TEXT_PRIMARY = 0xFFF0F4F8;
    private static final int TEXT_MUTED = 0xFF9FB0C4;

    private final @Nullable Screen parentScreen;

    private int panelX, panelY, panelW, panelH;
    private int rowX, rowY, rowW, rowH, rowGap;

    public GModSettingsScreen(@Nullable Screen parentScreen) {
        super(Component.translatable("gui.gmodmodels.settings.title"));
        this.parentScreen = parentScreen;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();

        panelW = Mth.clamp(this.width - 40, 240, 360);
        panelH = Mth.clamp(this.height - 60, 170, 220);
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;

        int pad = 14;
        rowX = panelX + pad;
        rowW = panelW - pad * 2;
        rowH = 22;
        rowGap = 4;
        rowY = panelY + 58;

        ModLanguage current = ModLanguageManager.currentLanguage();
        ModLanguage[] options = ModLanguage.values();
        for (int i = 0; i < options.length; i++) {
            ModLanguage option = options[i];
            boolean selected = option == current;
            Component label = Component.literal(selected ? "✓ " : "   ")
                    .append(Component.translatable("gui.gmodmodels.settings.language." + option.code()));
            int y = rowY + i * (rowH + rowGap);
            addRenderableWidget(Button.builder(label, btn -> ModLanguageManager.setLanguage(option))
                    .bounds(rowX, y, rowW, rowH)
                    .build());
        }

        int backW = Math.min(120, rowW);
        int backY = panelY + panelH - 30;
        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.settings.back"),
                        btn -> onClose())
                .bounds(rowX + (rowW - backW) / 2, backY, backW, 20)
                .build());
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, BG_BACKDROP_TOP, BG_BACKDROP_BOTTOM);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, BG_PANEL);
        drawBorder(graphics, panelX, panelY, panelW, panelH, BORDER_SUBTLE);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + 2, ACCENT_BLUE);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawCenteredString(this.font, this.title, panelX + panelW / 2, panelY + 12, TEXT_PRIMARY);
        graphics.drawCenteredString(this.font, Component.translatable("gui.gmodmodels.settings.language"),
                panelX + panelW / 2, panelY + 30, ACCENT_BLUE);

        int pad = 14;
        int hintY = rowY + 2 * (rowH + rowGap) + 8;
        var lines = this.font.split(
                Component.translatable("gui.gmodmodels.settings.language.hint"),
                panelW - pad * 2
        );
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            graphics.drawCenteredString(this.font, lines.get(i), panelX + panelW / 2, hintY + i * 10, TEXT_MUTED);
        }

        ModLanguage current = ModLanguageManager.currentLanguage();
        Component currentLabel = Component.translatable("gui.gmodmodels.settings.language.current",
                current.getTranslatedName());
        graphics.drawCenteredString(this.font, currentLabel, panelX + panelW / 2,
                panelY + panelH - 44, ACCENT_SELECTED);
    }

    @Override
    public void onModLanguageChanged() {
        rebuildWidgets();
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parentScreen);
        }
    }

    private static void drawBorder(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        graphics.fill(x, y, x + w, y + 1, color);
        graphics.fill(x, y + h - 1, x + w, y + h, color);
        graphics.fill(x, y, x + 1, y + h, color);
        graphics.fill(x + w - 1, y, x + w, y + h, color);
    }
}
