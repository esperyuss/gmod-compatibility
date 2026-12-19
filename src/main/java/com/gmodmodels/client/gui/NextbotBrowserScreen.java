package com.gmodmodels.client.gui;

import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.source.gma.AddonAssetDetector;
import com.gmodmodels.source.gma.AddonAssetDetector.AddonKind;
import com.gmodmodels.source.gma.AddonAssetDetector.DetectionResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;

/**
 * 2-tab modal browser for loaded 2D GMod Nextbots and the {@link AddonAssetDetector} inspector.
 *
 * <p>Tab 1 ({@code Nextbots}) lets players search, select, and quick-spawn any loaded Nextbot.
 * Tab 2 ({@code Addon Detector}) lets players scan any {@code .gma}, {@code .bin}, or folder
 * path and click-inspect every currently mounted addon's classification verdict.
 */
public class NextbotBrowserScreen extends Screen implements ModLanguageManager.LanguageRefreshable {
    private static final int BG_BACKDROP_TOP = 0xC80E0B0E;
    private static final int BG_BACKDROP_BOTTOM = 0xDE161015;
    private static final int BG_PANEL = 0xEE181519;
    private static final int BG_HEADER = 0xF5211920;
    private static final int BG_CARD = 0xF0231C23;
    private static final int BG_CARD_HOVER = 0xF5302630;
    private static final int BG_INSET = 0xE6120F13;
    private static final int BG_BUTTON = 0xE82D242D;
    private static final int BG_BUTTON_HOVER = 0xF23C2F3C;
    private static final int BG_BUTTON_DISABLED = 0x881D171E;

    private static final int ACCENT_CRIMSON = 0xFFEF4444;
    private static final int ACCENT_CRIMSON_FILL = 0x3DEF4444;
    private static final int ACCENT_CRIMSON_HOVER = 0x58EF4444;
    private static final int ACCENT_AMBER = 0xFFF59E0B;
    private static final int ACCENT_EMERALD = 0xFF34D399;
    private static final int ACCENT_EMERALD_FILL = 0x3234D399;

    private static final int BORDER_SUBTLE = 0x38FFFFFF;
    private static final int BORDER_CARD = 0x26FFFFFF;

    private static final int TEXT_PRIMARY = 0xFFF8F4F2;
    private static final int TEXT_SECONDARY = 0xFFC4B8BC;
    private static final int TEXT_DIM = 0xFF887A82;

    private static final int HEADER_H = 34;
    private static final int TAB_BAR_H = 26;
    private static final int FOOTER_H = 36;
    private static final int PAD = 12;
    private static final int NEXTBOT_ROW_H = 34;
    private static final int NEXTBOT_ROW_GAP = 4;
    private static final int ADDON_ROW_H = 22;
    private static final int ADDON_ROW_GAP = 3;
    private static final int VERDICT_H = 92;

    private enum Tab {
        NEXTBOTS("screen.gmodmodels.nextbot_browser.tab_nextbots"),
        DETECTOR("screen.gmodmodels.nextbot_browser.tab_detector");

        final String translationKey;

        Tab(String translationKey) {
            this.translationKey = translationKey;
        }
    }

    private Tab activeTab = Tab.NEXTBOTS;
    private String searchQuery = "";
    private String detectorPathText = "";
    private String selectedNextbotId = "";

    private List<NextbotDefinition> allNextbots = List.of();
    private List<NextbotDefinition> filteredNextbots = List.of();
    private List<DetectionResult> mountedAddons = List.of();
    private @Nullable DetectionResult inspectedResult;
    private @Nullable String detectorErrorMessage;

    private int nextbotScrollOffset = 0;
    private int addonScrollOffset = 0;
    private final VerticalScrollbar nextbotScrollbar = new VerticalScrollbar();
    private final VerticalScrollbar addonScrollbar = new VerticalScrollbar();

    private @Nullable EditBox searchBox;
    private @Nullable EditBox pathBox;
    private @Nullable ModalButton spawnButton;
    private @Nullable ModalButton tabNextbotsBtn;
    private @Nullable ModalButton tabDetectorBtn;

    private int panelX, panelY, panelW, panelH;
    private int innerX, innerW, contentTop, footerY;
    private int listTop, listBottom;
    private int verdictY;

    public NextbotBrowserScreen() {
        super(Component.translatable("screen.gmodmodels.nextbot_browser.title"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onModLanguageChanged() {
        if (this.minecraft != null) {
            this.rebuildWidgets();
        }
    }

    @Override
    protected void init() {
        NextbotCatalog catalog = NextbotCatalog.getInstance();
        allNextbots = catalog.listAll();
        mountedAddons = catalog.listDetectedAddons();
        filteredNextbots = NextbotEditorState.filterNextbots(allNextbots, searchQuery);

        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (selectedNextbotId.isEmpty() && bridge != null) {
            String fromBridge = bridge.getSelectedNextbotId();
            if (fromBridge != null && !fromBridge.isBlank()) {
                selectedNextbotId = fromBridge;
            }
        }
        if (selectedNextbotId.isEmpty() && !allNextbots.isEmpty()) {
            selectedNextbotId = allNextbots.get(0).id();
            if (bridge != null) {
                bridge.setSelectedNextbotId(selectedNextbotId);
            }
        }

        computeLayout();
        buildWidgets();
    }

    private void computeLayout() {
        panelW = Math.min(520, Math.max(300, this.width - 28));
        panelH = Math.min(340, Math.max(230, this.height - 28));
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        innerX = panelX + PAD;
        innerW = panelW - PAD * 2;
        contentTop = panelY + HEADER_H + TAB_BAR_H + 8;
        footerY = panelY + panelH - FOOTER_H;
        if (activeTab == Tab.NEXTBOTS) {
            listTop = contentTop + 26;
            listBottom = footerY - 8;
        } else {
            verdictY = contentTop + 26;
            listTop = verdictY + VERDICT_H + 20;
            listBottom = footerY - 8;
        }
    }

    private void buildWidgets() {
        clearWidgets();
        searchBox = null;
        pathBox = null;
        spawnButton = null;

        // Close button top-right
        addRenderableWidget(new ModalButton(
                panelX + panelW - 26, panelY + 9, 16, 16,
                Component.literal("\u00D7"), ACCENT_AMBER, false,
                this::onClose
        ));

        // 2 top tabs
        int tabY = panelY + HEADER_H + 2;
        int tabGap = 6;
        int tabW = (innerW - tabGap) / 2;
        tabNextbotsBtn = addRenderableWidget(new ModalButton(
                innerX, tabY, tabW, 22,
                Component.translatable(Tab.NEXTBOTS.translationKey),
                ACCENT_CRIMSON, activeTab == Tab.NEXTBOTS,
                () -> switchTab(Tab.NEXTBOTS)
        ));
        tabDetectorBtn = addRenderableWidget(new ModalButton(
                innerX + tabW + tabGap, tabY, innerW - tabW - tabGap, 22,
                Component.translatable(Tab.DETECTOR.translationKey),
                ACCENT_AMBER, activeTab == Tab.DETECTOR,
                () -> switchTab(Tab.DETECTOR)
        ));

        if (activeTab == Tab.NEXTBOTS) {
            searchBox = new EditBox(
                    this.font, innerX, contentTop, innerW - 62, 18,
                    Component.translatable("screen.gmodmodels.nextbot_browser.tab_nextbots")
            );
            searchBox.setMaxLength(96);
            searchBox.setValue(searchQuery);
            searchBox.setHint(Component.literal("Search..."));
            searchBox.setResponder(q -> {
                searchQuery = q != null ? q : "";
                filteredNextbots = NextbotEditorState.filterNextbots(allNextbots, searchQuery);
                nextbotScrollOffset = Mth.clamp(nextbotScrollOffset, 0, computeNextbotMaxScroll());
            });
            addRenderableWidget(searchBox);
        } else {
            int scanW = 92;
            pathBox = new EditBox(
                    this.font, innerX, contentTop, innerW - scanW - 6, 18,
                    Component.translatable("screen.gmodmodels.nextbot_browser.path_hint")
            );
            pathBox.setMaxLength(512);
            pathBox.setValue(detectorPathText);
            pathBox.setHint(Component.translatable("screen.gmodmodels.nextbot_browser.path_hint"));
            pathBox.setResponder(text -> detectorPathText = text != null ? text : "");
            addRenderableWidget(pathBox);

            addRenderableWidget(new ModalButton(
                    innerX + innerW - scanW, contentTop - 1, scanW, 20,
                    Component.translatable("screen.gmodmodels.nextbot_browser.scan_btn"),
                    ACCENT_EMERALD, true,
                    this::runDetectorScan
            ));
        }

        // Footer buttons
        int btnY = footerY + 7;
        int closeW = 68;
        int selectW = 68;
        int spawnW = 96;
        int rx = panelX + panelW - PAD;

        rx -= closeW;
        addRenderableWidget(new ModalButton(
                rx, btnY, closeW, 22,
                Component.translatable("screen.gmodmodels.nextbot_browser.close"),
                ACCENT_AMBER, false,
                this::onClose
        ));

        if (activeTab == Tab.NEXTBOTS) {
            rx -= (selectW + 6);
            ModalButton selectBtn = addRenderableWidget(new ModalButton(
                    rx, btnY, selectW, 22,
                    Component.translatable("screen.gmodmodels.nextbot_browser.select_btn"),
                    ACCENT_EMERALD, false,
                    this::confirmSelectionAndClose
            ));
            selectBtn.active = !selectedNextbotId.isEmpty();

            rx -= (spawnW + 6);
            spawnButton = addRenderableWidget(new ModalButton(
                    rx, btnY, spawnW, 22,
                    Component.translatable("screen.gmodmodels.nextbot_browser.spawn_selected"),
                    ACCENT_CRIMSON, true,
                    this::spawnSelectedAhead
            ));
            updateSpawnButtonState();
        }
    }

    private void switchTab(Tab next) {
        if (next == activeTab) {
            return;
        }
        activeTab = next;
        nextbotScrollbar.reset();
        addonScrollbar.reset();
        computeLayout();
        buildWidgets();
    }

    private void selectNextbot(NextbotDefinition def) {
        selectedNextbotId = def.id();
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge != null) {
            bridge.setSelectedNextbotId(def.id());
        }
        updateSpawnButtonState();
    }

    private void confirmSelectionAndClose() {
        if (!selectedNextbotId.isEmpty()) {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                bridge.setSelectedNextbotId(selectedNextbotId);
            }
        }
        onClose();
    }

    private void spawnSelectedAhead() {
        if (selectedNextbotId.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge != null) {
            bridge.setSelectedNextbotId(selectedNextbotId);
        }
        Vec3 look = mc.player.getLookAngle();
        double hx = look.x;
        double hz = look.z;
        double len = Math.sqrt(hx * hx + hz * hz);
        if (len < 1.0e-4) {
            hx = 0.0;
            hz = 1.0;
        } else {
            hx /= len;
            hz /= len;
        }
        double sx = mc.player.getX() + hx * 3.0;
        double sy = mc.player.getY();
        double sz = mc.player.getZ() + hz * 3.0;
        ModNetworking.sendSpawnNextbot(selectedNextbotId, sx, sy, sz);
        onClose();
    }

    private void updateSpawnButtonState() {
        if (spawnButton != null) {
            Minecraft mc = Minecraft.getInstance();
            spawnButton.active = !selectedNextbotId.isEmpty() && mc != null && mc.player != null;
        }
    }

    private void runDetectorScan() {
        String cleaned = NextbotEditorState.stripQuotesAndTrim(detectorPathText);
        if (cleaned.isEmpty()) {
            inspectedResult = null;
            detectorErrorMessage = Component.translatable("screen.gmodmodels.nextbot_browser.detector_hint").getString();
            return;
        }
        try {
            Path path = Path.of(cleaned);
            if (!Files.exists(path)) {
                inspectedResult = null;
                detectorErrorMessage = "Path does not exist: " + cleaned;
                return;
            }
            DetectionResult result = AddonAssetDetector.detectPath(path);
            inspectedResult = result;
            detectorErrorMessage = null;
        } catch (InvalidPathException e) {
            inspectedResult = null;
            detectorErrorMessage = "Invalid path: " + cleaned;
        } catch (Exception e) {
            inspectedResult = null;
            detectorErrorMessage = "Scan failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    // -------------------------------------------------------------------------
    // Rendering
    // -------------------------------------------------------------------------

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, BG_BACKDROP_TOP, BG_BACKDROP_BOTTOM);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, BG_PANEL);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + HEADER_H, BG_HEADER);
        int midX = panelX + panelW / 2;
        graphics.fill(panelX, panelY, midX, panelY + 2, ACCENT_CRIMSON);
        graphics.fill(midX, panelY, panelX + panelW, panelY + 2, ACCENT_AMBER);
        graphics.fill(panelX + 1, panelY + HEADER_H, panelX + panelW - 1, panelY + HEADER_H + 1, BORDER_CARD);
        graphics.fill(panelX + 1, footerY, panelX + panelW - 1, footerY + 1, BORDER_SUBTLE);
        drawBorder(graphics, panelX, panelY, panelW, panelH, BORDER_SUBTLE);

        // List container background
        graphics.fill(innerX, listTop, innerX + innerW, listBottom, BG_INSET);
        drawBorder(graphics, innerX, listTop, innerW, listBottom - listTop, BORDER_CARD);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        // Header title
        graphics.fill(innerX, panelY + 13, innerX + 3, panelY + 21, ACCENT_CRIMSON);
        graphics.drawString(this.font, this.title, innerX + 8, panelY + 13, TEXT_PRIMARY, true);

        if (activeTab == Tab.NEXTBOTS) {
            renderNextbotsTab(graphics, mouseX, mouseY);
        } else {
            renderDetectorTab(graphics, mouseX, mouseY);
        }

        renderFooterSummary(graphics);
    }

    private void renderNextbotsTab(GuiGraphics graphics, int mouseX, int mouseY) {
        String countText = filteredNextbots.size() + " / " + allNextbots.size();
        int cw = this.font.width(countText);
        graphics.drawString(this.font, countText, innerX + innerW - cw, contentTop + 5, TEXT_SECONDARY, false);

        int maxScroll = computeNextbotMaxScroll();
        nextbotScrollOffset = Mth.clamp(nextbotScrollOffset, 0, maxScroll);
        int contentW = maxScroll > 0 ? (innerW - 12) : (innerW - 8);

        if (filteredNextbots.isEmpty()) {
            Component empty = Component.translatable("screen.gmodmodels.nextbot_browser.no_nextbots");
            graphics.drawCenteredString(this.font, truncate(empty.getString(), innerW - 20),
                    innerX + innerW / 2, listTop + Math.max(12, (listBottom - listTop) / 2 - 4), TEXT_DIM);
            return;
        }

        graphics.enableScissor(innerX + 1, listTop + 1, innerX + innerW - 1, listBottom - 1);
        int y = listTop + 4 - nextbotScrollOffset;
        for (NextbotDefinition def : filteredNextbots) {
            if (y + NEXTBOT_ROW_H >= listTop && y <= listBottom) {
                boolean selected = def.id().equalsIgnoreCase(selectedNextbotId);
                boolean hovered = mouseX >= innerX + 4 && mouseX <= innerX + 4 + contentW
                        && mouseY >= Math.max(listTop, y) && mouseY <= Math.min(listBottom, y + NEXTBOT_ROW_H);

                int bg = selected ? ACCENT_CRIMSON_FILL : (hovered ? BG_CARD_HOVER : BG_CARD);
                int border = selected ? ACCENT_CRIMSON : (hovered ? ACCENT_AMBER : BORDER_CARD);
                int rx = innerX + 4;
                graphics.fill(rx, y, rx + contentW, y + NEXTBOT_ROW_H, bg);
                drawBorder(graphics, rx, y, contentW, NEXTBOT_ROW_H, border);
                if (selected) {
                    graphics.fill(rx, y + 1, rx + 3, y + NEXTBOT_ROW_H - 1, ACCENT_CRIMSON);
                }

                // Right audio badge
                boolean hasAudio = def.hasChaseSound();
                String badgeLabel = "[" + Component.translatable(hasAudio
                        ? "screen.gmodmodels.nextbot_browser.badge_has_sound"
                        : "screen.gmodmodels.nextbot_browser.badge_no_sound").getString() + "]";
                int bw = this.font.width(badgeLabel) + 8;
                int bx = rx + contentW - bw - 6;
                graphics.fill(bx, y + 5, bx + bw, y + 17, hasAudio ? ACCENT_EMERALD_FILL : 0x22FFFFFF);
                drawBorder(graphics, bx, y + 5, bw, 12, hasAudio ? ACCENT_EMERALD : BORDER_CARD);
                graphics.drawCenteredString(this.font, badgeLabel, bx + bw / 2, y + 7, hasAudio ? ACCENT_EMERALD : TEXT_DIM);

                int textX = rx + (selected ? 8 : 6);
                int maxNameW = Math.max(40, bx - textX - 6);
                graphics.drawString(this.font, truncate(NextbotEditorState.displayNameFor(def, def.id()), maxNameW),
                        textX, y + 6, TEXT_PRIMARY, false);

                String meta = def.id() + "  \u00B7  " + NextbotEditorState.formatSpriteSummary(def);
                if (def.sourceAddonName() != null && !def.sourceAddonName().isBlank()) {
                    meta += "  \u00B7  " + def.sourceAddonName();
                }
                graphics.drawString(this.font, truncate(meta, contentW - (textX - rx) - 6),
                        textX, y + 20, TEXT_DIM, false);
            }
            y += NEXTBOT_ROW_H + NEXTBOT_ROW_GAP;
        }
        graphics.disableScissor();

        renderScrollbar(graphics, mouseX, mouseY, maxScroll, nextbotScrollOffset, nextbotScrollbar, ACCENT_CRIMSON);
    }

    private void renderDetectorTab(GuiGraphics graphics, int mouseX, int mouseY) {
        // Verdict card
        int cardH = VERDICT_H;
        graphics.fill(innerX, verdictY, innerX + innerW, verdictY + cardH, BG_CARD);
        AddonKind verdictKind = inspectedResult != null ? inspectedResult.primaryKind() : null;
        int cardBorder = inspectedResult != null ? NextbotEditorState.kindColor(verdictKind) : BORDER_CARD;
        drawBorder(graphics, innerX, verdictY, innerW, cardH, cardBorder);

        if (inspectedResult == null) {
            String msg = detectorErrorMessage != null
                    ? detectorErrorMessage
                    : Component.translatable("screen.gmodmodels.nextbot_browser.detector_hint").getString();
            int color = detectorErrorMessage != null ? ACCENT_CRIMSON : TEXT_SECONDARY;
            List<FormattedCharSequence> lines = this.font.split(Component.literal(msg), innerW - 16);
            int ly = verdictY + 14;
            for (int i = 0; i < Math.min(4, lines.size()); i++) {
                graphics.drawString(this.font, lines.get(i), innerX + 8, ly, color, false);
                ly += 11;
            }
        } else {
            DetectionResult r = inspectedResult;
            int badgeColor = NextbotEditorState.kindColor(r.primaryKind());
            int badgeFill = NextbotEditorState.kindFillColor(r.primaryKind());
            String tag = NextbotEditorState.kindTag(r.primaryKind());
            int tagW = this.font.width(tag) + 8;
            graphics.fill(innerX + 8, verdictY + 7, innerX + 8 + tagW, verdictY + 20, badgeFill);
            drawBorder(graphics, innerX + 8, verdictY + 7, tagW, 13, badgeColor);
            graphics.drawCenteredString(this.font, tag, innerX + 8 + tagW / 2, verdictY + 10, badgeColor);

            String kindName = Component.translatable(NextbotEditorState.kindTranslationKey(r.primaryKind())).getString();
            int confidencePct = Math.round(Mth.clamp(r.confidence(), 0.0f, 1.0f) * 100.0f);
            String confText = Component.translatable("screen.gmodmodels.nextbot_browser.confidence", confidencePct).getString();
            int confW = this.font.width(confText);
            graphics.drawString(this.font, confText, innerX + innerW - confW - 8, verdictY + 10, badgeColor, false);

            int titleX = innerX + 8 + tagW + 6;
            int maxTitleW = Math.max(30, innerX + innerW - confW - 14 - titleX);
            String titleStr = kindName + (r.addonName() != null && !r.addonName().isBlank() ? "  \u2014  " + r.addonName() : "");
            graphics.drawString(this.font, truncate(titleStr, maxTitleW), titleX, verdictY + 10, TEXT_PRIMARY, false);

            // Confidence bar
            int barX = innerX + 8;
            int barY = verdictY + 23;
            int barW = innerW - 16;
            graphics.fill(barX, barY, barX + barW, barY + 3, 0x33FFFFFF);
            int filledW = Math.max(0, Math.min(barW, Math.round(barW * Mth.clamp(r.confidence(), 0.0f, 1.0f))));
            graphics.fill(barX, barY, barX + filledW, barY + 3, badgeColor);

            // Detected kinds + nextbot IDs
            String detectedLine = Component.translatable("screen.gmodmodels.nextbot_browser.detected_label").getString()
                    + ": " + NextbotEditorState.formatDetectedKinds(r.detectedKinds());
            graphics.drawString(this.font, truncate(detectedLine, innerW - 16), innerX + 8, verdictY + 30, TEXT_SECONDARY, false);

            int reasonStartY = verdictY + 42;
            if (r.nextbotIds() != null && !r.nextbotIds().isEmpty()) {
                String idsLine = "IDs: " + String.join(", ", r.nextbotIds());
                graphics.drawString(this.font, truncate(idsLine, innerW - 16), innerX + 8, reasonStartY, ACCENT_EMERALD, false);
                reasonStartY += 11;
            }

            // Reasons
            String reasonPrefix = Component.translatable("screen.gmodmodels.nextbot_browser.reasons").getString() + ": ";
            String joinedReasons = (r.reasons() != null && !r.reasons().isEmpty())
                    ? String.join(" \u00B7 ", r.reasons())
                    : "-";
            List<FormattedCharSequence> lines = this.font.split(
                    Component.literal(reasonPrefix + joinedReasons), innerW - 16);
            int maxReasonLines = Math.max(1, (verdictY + cardH - 6 - reasonStartY) / 10);
            for (int i = 0; i < Math.min(maxReasonLines, lines.size()); i++) {
                graphics.drawString(this.font, lines.get(i), innerX + 8, reasonStartY + i * 10, TEXT_DIM, false);
            }
        }

        // Mounted addons header
        String header = Component.translatable("screen.gmodmodels.nextbot_browser.mounted_addons").getString()
                + " (" + mountedAddons.size() + ")";
        graphics.drawString(this.font, header, innerX, listTop - 12, ACCENT_AMBER, false);

        int maxScroll = computeAddonMaxScroll();
        addonScrollOffset = Mth.clamp(addonScrollOffset, 0, maxScroll);
        int contentW = maxScroll > 0 ? (innerW - 12) : (innerW - 8);

        if (mountedAddons.isEmpty()) {
            graphics.drawCenteredString(this.font, "-",
                    innerX + innerW / 2, listTop + Math.max(10, (listBottom - listTop) / 2 - 4), TEXT_DIM);
            return;
        }

        graphics.enableScissor(innerX + 1, listTop + 1, innerX + innerW - 1, listBottom - 1);
        int y = listTop + 3 - addonScrollOffset;
        for (DetectionResult addon : mountedAddons) {
            if (y + ADDON_ROW_H >= listTop && y <= listBottom) {
                boolean selected = inspectedResult != null && addon.equals(inspectedResult);
                boolean hovered = mouseX >= innerX + 4 && mouseX <= innerX + 4 + contentW
                        && mouseY >= Math.max(listTop, y) && mouseY <= Math.min(listBottom, y + ADDON_ROW_H);
                int kindColor = NextbotEditorState.kindColor(addon.primaryKind());
                int rx = innerX + 4;
                graphics.fill(rx, y, rx + contentW, y + ADDON_ROW_H,
                        selected ? NextbotEditorState.kindFillColor(addon.primaryKind()) : (hovered ? BG_CARD_HOVER : BG_CARD));
                drawBorder(graphics, rx, y, contentW, ADDON_ROW_H, selected ? kindColor : (hovered ? BORDER_SUBTLE : BORDER_CARD));

                String tag = NextbotEditorState.kindTag(addon.primaryKind());
                int tagW = this.font.width(tag) + 6;
                graphics.fill(rx + 4, y + 4, rx + 4 + tagW, y + ADDON_ROW_H - 4,
                        NextbotEditorState.kindFillColor(addon.primaryKind()));
                graphics.drawCenteredString(this.font, tag, rx + 4 + tagW / 2, y + 7, kindColor);

                String conf = NextbotEditorState.formatConfidencePercent(addon.confidence());
                int confW = this.font.width(conf);
                graphics.drawString(this.font, conf, rx + contentW - confW - 6, y + 7, kindColor, false);

                int nameX = rx + 10 + tagW;
                int maxNameW = Math.max(24, rx + contentW - confW - 12 - nameX);
                String name = (addon.addonName() != null && !addon.addonName().isBlank()) ? addon.addonName() : "addon";
                graphics.drawString(this.font, truncate(name, maxNameW), nameX, y + 7, TEXT_PRIMARY, false);
            }
            y += ADDON_ROW_H + ADDON_ROW_GAP;
        }
        graphics.disableScissor();

        renderScrollbar(graphics, mouseX, mouseY, maxScroll, addonScrollOffset, addonScrollbar, ACCENT_AMBER);
    }

    private void renderFooterSummary(GuiGraphics graphics) {
        String text;
        int color;
        if (!selectedNextbotId.isEmpty()) {
            NextbotDefinition def = NextbotCatalog.getInstance().findById(selectedNextbotId);
            text = NextbotEditorState.displayNameFor(def, selectedNextbotId);
            color = ACCENT_EMERALD;
        } else {
            text = Component.translatable("screen.gmodmodels.nextbot_browser.no_nextbots").getString();
            color = TEXT_DIM;
        }
        int maxW = activeTab == Tab.NEXTBOTS ? (innerW - 252) : (innerW - 84);
        if (maxW > 18) {
            graphics.drawString(this.font, truncate(text, maxW), innerX, footerY + 14, color, false);
        }
    }

    private void renderScrollbar(GuiGraphics graphics, int mouseX, int mouseY, int maxScroll,
                                 int scrollOffset, VerticalScrollbar sb, int accentColor) {
        if (maxScroll <= 0) {
            return;
        }
        int trackTop = listTop + 2;
        int trackBottom = listBottom - 2;
        int trackH = Math.max(12, trackBottom - trackTop);
        int barX = innerX + innerW - 5;
        boolean hovered = VerticalScrollbar.isInHitbox(mouseX, mouseY, barX - 3, innerX + innerW, trackTop, trackBottom);
        VerticalScrollbar.Thumb thumb = VerticalScrollbar.computeThumb(trackTop, trackH, maxScroll, 16, scrollOffset);
        int thumbColor = sb.isDragging() ? 0xFFFFFFFF : (hovered ? 0xFFFFD07A : accentColor);
        graphics.fill(barX, trackTop, barX + 3, trackBottom, 0x33FFFFFF);
        graphics.fill(barX, thumb.y(), barX + 3, thumb.y() + thumb.height(), thumbColor);
    }

    // -------------------------------------------------------------------------
    // Input Routing
    // -------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }

        // Scrollbar drag start
        int maxScroll = activeTab == Tab.NEXTBOTS ? computeNextbotMaxScroll() : computeAddonMaxScroll();
        VerticalScrollbar sb = activeTab == Tab.NEXTBOTS ? nextbotScrollbar : addonScrollbar;
        int trackTop = listTop + 2;
        int trackBottom = listBottom - 2;
        int trackH = Math.max(12, trackBottom - trackTop);
        int barX = innerX + innerW - 5;
        if (maxScroll > 0 && VerticalScrollbar.isInHitbox(mouseX, mouseY, barX - 3, innerX + innerW, trackTop, trackBottom)) {
            if (activeTab == Tab.NEXTBOTS) {
                nextbotScrollOffset = sb.beginDrag(mouseY, trackTop, trackH, maxScroll, 16, nextbotScrollOffset);
            } else {
                addonScrollOffset = sb.beginDrag(mouseY, trackTop, trackH, maxScroll, 16, addonScrollOffset);
            }
            return true;
        }

        // Row click inside clipped list area
        if (mouseX >= innerX + 2 && mouseX <= innerX + innerW - 6 && mouseY >= listTop && mouseY <= listBottom) {
            EditBox activeBox = activeTab == Tab.NEXTBOTS ? searchBox : pathBox;
            if (activeBox != null && activeBox.isFocused()) {
                activeBox.setFocused(false);
                setFocused(null);
            }
            if (activeTab == Tab.NEXTBOTS) {
                int y = listTop + 4 - nextbotScrollOffset;
                for (NextbotDefinition def : filteredNextbots) {
                    if (mouseY >= y && mouseY <= y + NEXTBOT_ROW_H) {
                        selectNextbot(def);
                        return true;
                    }
                    y += NEXTBOT_ROW_H + NEXTBOT_ROW_GAP;
                }
            } else {
                int y = listTop + 3 - addonScrollOffset;
                for (DetectionResult addon : mountedAddons) {
                    if (mouseY >= y && mouseY <= y + ADDON_ROW_H) {
                        inspectedResult = addon;
                        detectorErrorMessage = null;
                        return true;
                    }
                    y += ADDON_ROW_H + ADDON_ROW_GAP;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int trackTop = listTop + 2;
            int trackH = Math.max(12, (listBottom - 2) - trackTop);
            if (activeTab == Tab.NEXTBOTS && nextbotScrollbar.isDragging()) {
                nextbotScrollOffset = nextbotScrollbar.dragTo(mouseY, trackTop, trackH, computeNextbotMaxScroll(), 16);
                return true;
            }
            if (activeTab == Tab.DETECTOR && addonScrollbar.isDragging()) {
                addonScrollOffset = addonScrollbar.dragTo(mouseY, trackTop, trackH, computeAddonMaxScroll(), 16);
                return true;
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            boolean released = nextbotScrollbar.endDrag() | addonScrollbar.endDrag();
            if (released) {
                return true;
            }
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= innerX && mouseX <= innerX + innerW && mouseY >= listTop && mouseY <= listBottom) {
            if (activeTab == Tab.NEXTBOTS) {
                int maxScroll = computeNextbotMaxScroll();
                if (maxScroll > 0) {
                    nextbotScrollOffset = Mth.clamp(nextbotScrollOffset - (int) Math.round(scrollY * 24.0), 0, maxScroll);
                    return true;
                }
            } else {
                int maxScroll = computeAddonMaxScroll();
                if (maxScroll > 0) {
                    addonScrollOffset = Mth.clamp(addonScrollOffset - (int) Math.round(scrollY * 20.0), 0, maxScroll);
                    return true;
                }
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        EditBox activeBox = activeTab == Tab.NEXTBOTS ? searchBox : pathBox;
        if (activeBox != null && activeBox.isFocused()) {
            if (activeTab == Tab.DETECTOR && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
                runDetectorScan();
                return true;
            }
            if (activeBox.keyPressed(keyCode, scanCode, modifiers)) {
                return true;
            }
            // Swallow E / inventory / hotkeys while typing inside EditBox
            return true;
        }
        if ((this.minecraft != null && this.minecraft.options != null
                && this.minecraft.options.keyInventory.matches(keyCode, scanCode))
                || keyCode == GLFW.GLFW_KEY_E) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        EditBox activeBox = activeTab == Tab.NEXTBOTS ? searchBox : pathBox;
        if (activeBox != null && activeBox.isFocused()) {
            return activeBox.charTyped(codePoint, modifiers);
        }
        return super.charTyped(codePoint, modifiers);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private int computeNextbotMaxScroll() {
        int visibleH = Math.max(0, listBottom - listTop - 8);
        int totalH = filteredNextbots.isEmpty()
                ? 0
                : filteredNextbots.size() * NEXTBOT_ROW_H + (filteredNextbots.size() - 1) * NEXTBOT_ROW_GAP;
        return Math.max(0, totalH - visibleH);
    }

    private int computeAddonMaxScroll() {
        int visibleH = Math.max(0, listBottom - listTop - 6);
        int totalH = mountedAddons.isEmpty()
                ? 0
                : mountedAddons.size() * ADDON_ROW_H + (mountedAddons.size() - 1) * ADDON_ROW_GAP;
        return Math.max(0, totalH - visibleH);
    }

    private String truncate(String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 6) {
            return "";
        }
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "\u2026";
        return this.font.plainSubstrByWidth(text, Math.max(0, maxWidth - this.font.width(ellipsis))) + ellipsis;
    }

    private static void drawBorder(GuiGraphics g, int x, int y, int w, int h, int color) {
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y, x + 1, y + h, color);
        g.fill(x + w - 1, y, x + w, y + h, color);
    }

    private final class ModalButton extends AbstractButton {
        private final int accentColor;
        private final boolean highlighted;
        private final Runnable onPressAction;

        ModalButton(int x, int y, int w, int h, Component message, int accentColor, boolean highlighted, Runnable onPressAction) {
            super(x, y, w, h, message);
            this.accentColor = accentColor;
            this.highlighted = highlighted;
            this.onPressAction = onPressAction;
        }

        @Override
        public void onPress() {
            onPressAction.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            boolean hovered = this.active && this.isHovered();

            int bg;
            int border;
            int textColor;
            if (!this.active) {
                bg = BG_BUTTON_DISABLED;
                border = BORDER_CARD;
                textColor = TEXT_DIM;
            } else if (highlighted) {
                bg = ((hovered ? 0x56 : 0x38) << 24) | (accentColor & 0x00FFFFFF);
                border = accentColor;
                textColor = TEXT_PRIMARY;
            } else {
                bg = hovered ? BG_BUTTON_HOVER : BG_BUTTON;
                border = hovered ? accentColor : BORDER_SUBTLE;
                textColor = hovered ? TEXT_PRIMARY : TEXT_SECONDARY;
            }
            g.fill(x, y, x + w, y + h, bg);
            drawBorder(g, x, y, w, h, border);
            if (highlighted && this.active && h >= 20) {
                g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, accentColor);
            }
            g.drawCenteredString(NextbotBrowserScreen.this.font,
                    truncate(getMessage().getString(), w - 6), x + w / 2, y + (h - 8) / 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }
}
