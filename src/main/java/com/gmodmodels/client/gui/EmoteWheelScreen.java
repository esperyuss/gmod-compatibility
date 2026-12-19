package com.gmodmodels.client.gui;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.client.api.ClientRendererRegistry;
import com.gmodmodels.client.api.IClientModelRenderer;
import com.gmodmodels.client.emote.ClientEmoteController;
import com.gmodmodels.client.emote.EmoteCameraController;
import com.gmodmodels.client.emote.EmoteIconCache;
import com.gmodmodels.client.input.GModClientInputEvents;
import com.gmodmodels.client.render.GModRenderEvents;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.config.EmotePreferencesStore;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Garry's Mod ActMod-inspired translucent Emote Wheel (8 radial favorite slots + stop hub)
 * paired with a full searchable and categorized Emote Library panel.
 */
public class EmoteWheelScreen extends Screen implements ModLanguageManager.LanguageRefreshable {
    private static final int WHEEL_SLOTS = EmotePreferencesStore.MAX_FAVORITES;

    private static final int MARGIN = 10;
    private static final int HEADER_HEIGHT = 24;
    private static final int FOOTER_HEIGHT = 28;
    private static final int PANEL_GAP = 8;
    private static final int ROW_HEIGHT = 28;
    private static final int CHIP_HEIGHT = 15;
    private static final int CHIP_GAP = 4;

    // Matching GModModelScreen dark-slate / GMod accent-blue palette
    private static final int BG_BACKDROP_TOP = 0xB40B1016;
    private static final int BG_BACKDROP_BOTTOM = 0xCC111822;
    private static final int BG_PANEL = 0xCC141B24;
    private static final int BG_PANEL_INNER = 0xAA0F151C;
    private static final int BORDER_SUBTLE = 0xFF2B3A4E;
    private static final int ACCENT_BLUE = 0xFF3B9AE1;
    private static final int ACCENT_BLUE_DIM = 0x553B9AE1;
    private static final int ACCENT_GOLD = 0xFFE2B714;
    private static final int ACCENT_STOP = 0xFFC93B3B;
    private static final int ACCENT_STOP_HOVER = 0xFFE04B4B;
    private static final int ACCENT_WALK = 0xFF38A169;
    private static final int ACCENT_AUDIO = 0xFF9F7AEA;
    private static final int TEXT_PRIMARY = 0xFFF0F4F8;
    private static final int TEXT_MUTED = 0xFF9FB0C4;

    private static final int[] MONOGRAM_COLORS = new int[]{
            0xFF2B6CB0, // Steel Blue
            0xFF2F855A, // Emerald
            0xFFB7791F, // Amber
            0xFF9B2C2C, // Crimson
            0xFF6B46C1, // Violet
            0xFF2C7A7B, // Teal
            0xFFC05621, // Burnt Orange
            0xFF4A5568  // Slate
    };

    private record CategoryChip(String categoryKey, Component label, int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private final List<EmoteDefinition> allEmotes = new ArrayList<>();
    private final List<EmoteDefinition> filteredEmotes = new ArrayList<>();
    private final EmoteDefinition[] wheelSlots = new EmoteDefinition[WHEEL_SLOTS];
    private final List<CategoryChip> categoryChips = new ArrayList<>();

    private String searchQuery = "";
    private String selectedCategory = ""; // "" = All
    private int listScrollOffset;
    private final VerticalScrollbar listScrollbar = new VerticalScrollbar();
    private final VerticalScrollbar chipsScrollbar = new VerticalScrollbar();

    private @Nullable EditBox searchBox;
    private @Nullable Button cameraModeButton;
    private String statusBanner = "";
    private boolean statusBannerIsError;
    private long statusBannerExpiresAtMs;

    // Layout geometry
    private int leftX, leftY, leftW, leftH;
    private int wheelCx, wheelCy, wheelOuterR, wheelInnerR;
    private int rightX, rightY, rightW, rightH;
    private int chipsAreaX, chipsAreaY, chipsAreaW, chipsAreaH;
    private int chipsScrollOffset;
    private int chipsMaxScroll;
    private int listX, listY, listW, listH;
    private int footerY;

    public EmoteWheelScreen() {
        super(Component.translatable("gui.gmodmodels.emote.title"));
        this.selectedCategory = EmotePreferencesStore.getInstance().getLastCategory();
    }

    public static void open() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            mc.setScreen(new EmoteWheelScreen());
        }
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
        clearWidgets();
        listScrollbar.reset();
        chipsScrollbar.reset();

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null && manager.reloadIfDirectoryChanged()) {
            invalidateGpuCaches();
            EmoteIconCache.getInstance().invalidate();
            setStatusBanner(Component.translatable(
                    "gui.gmodmodels.emote.reloaded_banner",
                    EmoteCatalog.getInstance().listAll().size()
            ).getString(), false);
        }

        refreshCatalogAndWheel();
        ensureSelectedCategoryValid();

        int contentTop = MARGIN + HEADER_HEIGHT + 4;
        int contentBottom = this.height - MARGIN - FOOTER_HEIGHT - 4;
        int contentH = Math.max(120, contentBottom - contentTop);
        int usableW = Math.max(320, this.width - MARGIN * 2 - PANEL_GAP);

        leftW = Mth.clamp((int) (usableW * 0.46f), 156, 360);
        rightW = Math.max(164, usableW - leftW);

        leftX = MARGIN;
        leftY = contentTop;
        leftH = contentH;

        rightX = leftX + leftW + PANEL_GAP;
        rightY = contentTop;
        rightH = contentH;

        // Radial wheel center & radii inside left panel
        wheelCx = leftX + leftW / 2;
        wheelCy = leftY + (leftH - 14) / 2;
        int maxRadius = Math.min(leftW - 20, leftH - 36) / 2;
        wheelOuterR = Mth.clamp(maxRadius, 56, 138);
        wheelInnerR = Math.max(22, (int) (wheelOuterR * 0.34f));

        // Right panel: search box, category chips, scrollable list
        int pad = 6;
        searchBox = new EditBox(
                this.font,
                rightX + pad,
                rightY + pad,
                rightW - pad * 2,
                18,
                Component.translatable("gui.gmodmodels.search")
        );
        searchBox.setHint(Component.translatable("gui.gmodmodels.emote.search_hint"));
        searchBox.setMaxLength(128);
        searchBox.setValue(searchQuery);
        searchBox.setResponder(text -> {
            this.searchQuery = text != null ? text : "";
            this.listScrollOffset = 0;
            rebuildFilteredList();
        });
        addRenderableWidget(searchBox);

        int chipsTop = rightY + pad + 22;
        int chipsBottom = layoutCategoryChips(rightX + pad, chipsTop, rightW - pad * 2);

        listX = rightX + pad;
        listY = chipsBottom + 4;
        listW = rightW - pad * 2;
        listH = Math.max(36, (rightY + rightH - pad) - listY);

        rebuildFilteredList();

        // Bottom utility bar
        footerY = this.height - MARGIN - 22;
        initFooterButtons();
    }

    private void initFooterButtons() {
        int btnH = 20;
        int gap = 4;
        int totalW = Math.max(240, this.width - MARGIN * 2);
        int availW = Math.max(200, totalW - gap * 3);
        int closeW = Mth.clamp((int) (availW * 0.14f), 48, 72);
        int reloadW = Mth.clamp((int) (availW * 0.17f), 58, 88);
        int leftAvail = Math.max(120, availW - closeW - reloadW);
        int camW = Mth.clamp((int) (leftAvail * 0.54f), 88, 180);
        int importW = Mth.clamp(leftAvail - camW, 76, 156);

        int closeX = this.width - MARGIN - closeW;
        int maxLeftEnd = closeX - gap;
        int leftEnd = MARGIN + camW + gap + importW + gap + reloadW;
        if (leftEnd > maxLeftEnd) {
            int overflow = leftEnd - maxLeftEnd;
            int trimImport = Math.min(overflow, Math.max(0, importW - 60));
            importW -= trimImport;
            overflow -= trimImport;
            if (overflow > 0) {
                camW = Math.max(60, camW - overflow);
            }
        }

        int x = MARGIN;
        cameraModeButton = addRenderableWidget(Button.builder(
                        cameraModeLabel(EmoteCameraController.getInstance().getMode()),
                        btn -> {
                            EmotePreferencesStore.EmoteCameraMode next =
                                    EmoteCameraController.getInstance().toggleMode();
                            btn.setMessage(cameraModeLabel(next));
                        })
                .bounds(x, footerY, camW, btnH)
                .build());
        x += camW + gap;

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.emote.import_gma"),
                        btn -> openWorkshopImporter())
                .bounds(x, footerY, importW, btnH)
                .build());
        x += importW + gap;

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.emote.reload"),
                        btn -> reloadEmotesAndCaches())
                .bounds(x, footerY, reloadW, btnH)
                .build());

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.close"),
                        btn -> onClose())
                .bounds(closeX, footerY, closeW, btnH)
                .build());
    }

    private void openWorkshopImporter() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.setScreen(new WorkshopImportScreen(this));
        }
    }

    private void reloadEmotesAndCaches() {
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null) {
            manager.reloadAll();
        }
        invalidateGpuCaches();
        EmoteIconCache.getInstance().invalidate();
        refreshCatalogAndWheel();
        ensureSelectedCategoryValid();

        int pad = 6;
        int chipsTop = rightY + pad + 22;
        int chipsBottom = layoutCategoryChips(rightX + pad, chipsTop, rightW - pad * 2);
        listY = chipsBottom + 4;
        listH = Math.max(36, (rightY + rightH - pad) - listY);
        listScrollOffset = 0;
        rebuildFilteredList();

        setStatusBanner(Component.translatable(
                "gui.gmodmodels.emote.reloaded_banner",
                allEmotes.size()
        ).getString(), false);
    }

    private static void invalidateGpuCaches() {
        IClientModelRenderer renderer = ClientRendererRegistry.get();
        if (renderer != null) {
            renderer.invalidateGpuCaches();
        } else {
            GModRenderEvents.getRenderer().invalidateGpuCaches();
        }
    }

    private void ensureSelectedCategoryValid() {
        if (selectedCategory == null || selectedCategory.isBlank()) {
            selectedCategory = "";
            return;
        }
        List<String> categories = EmoteCatalog.getInstance().listCategories();
        if (categories != null) {
            for (String cat : categories) {
                if (cat != null && cat.equalsIgnoreCase(selectedCategory)) {
                    selectedCategory = cat;
                    return;
                }
            }
        }
        selectedCategory = "";
        EmotePreferencesStore.getInstance().setLastCategory("");
    }

    private void refreshCatalogAndWheel() {
        allEmotes.clear();
        List<EmoteDefinition> catalogList = EmoteCatalog.getInstance().listAll();
        if (catalogList != null) {
            allEmotes.addAll(catalogList);
        }
        rebuildWheelSlots();
    }

    private void rebuildWheelSlots() {
        for (int i = 0; i < WHEEL_SLOTS; i++) {
            wheelSlots[i] = null;
        }
        EmoteCatalog catalog = EmoteCatalog.getInstance();
        List<String> favorites = EmotePreferencesStore.getInstance().getFavorites();

        if (!favorites.isEmpty()) {
            int slot = 0;
            for (String favId : favorites) {
                if (slot >= WHEEL_SLOTS) {
                    break;
                }
                EmoteDefinition def = catalog.findById(favId);
                if (def != null) {
                    wheelSlots[slot++] = def;
                }
            }
            if (slot > 0) {
                return;
            }
        }

        // Auto-populate wheel with top loaded emotes when favorites are empty
        List<EmoteDefinition> ranked = new ArrayList<>(allEmotes);
        ranked.sort(Comparator.comparingInt(EmoteWheelScreen::autoWheelPriority)
                .thenComparing(EmoteDefinition::displayName, String.CASE_INSENSITIVE_ORDER));

        int count = Math.min(WHEEL_SLOTS, ranked.size());
        for (int i = 0; i < count; i++) {
            wheelSlots[i] = ranked.get(i);
        }
    }

    private static int autoWheelPriority(EmoteDefinition def) {
        String id = def.id().toLowerCase(Locale.ROOT);
        String cat = def.category().toLowerCase(Locale.ROOT);
        if (id.startsWith("hdl_")) {
            return 0;
        }
        if (cat.contains("fortnite")) {
            return (def.hasIcon() && def.hasAudio()) ? 1 : 2;
        }
        if (!def.builtinProcedural() && def.hasIcon() && def.hasAudio()) {
            return 3;
        }
        if (!def.builtinProcedural() && def.hasIcon()) {
            return 4;
        }
        if (!def.builtinProcedural()) {
            return 5;
        }
        return 6;
    }

    private int layoutCategoryChips(int startX, int startY, int maxWidth) {
        categoryChips.clear();
        List<String> cats = EmoteCatalog.getInstance().listCategories();

        List<String> orderedKeys = new ArrayList<>();
        orderedKeys.add(""); // All
        if (cats != null) {
            for (String cat : cats) {
                if (cat != null && !cat.isBlank()) {
                    orderedKeys.add(cat);
                }
            }
        }

        int availW = Math.max(40, maxWidth - 5);
        int curX = startX;
        int curY = startY;

        for (String key : orderedKeys) {
            Component label = categoryLabel(key);
            int chipW = Math.min(availW, this.font.width(label) + 10);
            if (curX > startX && curX + chipW > startX + availW) {
                curX = startX;
                curY += CHIP_HEIGHT + CHIP_GAP;
            }
            categoryChips.add(new CategoryChip(key, label, curX, curY, chipW, CHIP_HEIGHT));
            curX += chipW + CHIP_GAP;
        }

        int totalContentH = (curY + CHIP_HEIGHT) - startY;
        int maxViewportH = 3 * CHIP_HEIGHT + 2 * CHIP_GAP;
        chipsAreaX = startX;
        chipsAreaY = startY;
        chipsAreaW = maxWidth;
        chipsAreaH = Math.min(totalContentH, maxViewportH);
        chipsMaxScroll = Math.max(0, totalContentH - chipsAreaH);
        chipsScrollOffset = Mth.clamp(chipsScrollOffset, 0, chipsMaxScroll);
        ensureSelectedChipVisible();

        return chipsAreaY + chipsAreaH;
    }

    private void ensureSelectedChipVisible() {
        if (chipsMaxScroll <= 0 || chipsAreaH <= 0) {
            return;
        }
        for (CategoryChip chip : categoryChips) {
            if (chip.categoryKey().equalsIgnoreCase(selectedCategory)) {
                int relTop = chip.y() - chipsAreaY;
                int relBottom = relTop + chip.h();
                if (relTop < chipsScrollOffset) {
                    chipsScrollOffset = relTop;
                } else if (relBottom > chipsScrollOffset + chipsAreaH) {
                    chipsScrollOffset = relBottom - chipsAreaH;
                }
                chipsScrollOffset = Mth.clamp(chipsScrollOffset, 0, chipsMaxScroll);
                return;
            }
        }
    }

    private void rebuildFilteredList() {
        filteredEmotes.clear();
        String query = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.ROOT) : "";
        String catFilter = selectedCategory != null ? selectedCategory.trim().toLowerCase(Locale.ROOT) : "";

        for (EmoteDefinition def : allEmotes) {
            if (!catFilter.isEmpty() && !def.category().toLowerCase(Locale.ROOT).equals(catFilter)) {
                continue;
            }
            if (!query.isEmpty()) {
                boolean matchName = def.displayName().toLowerCase(Locale.ROOT).contains(query);
                boolean matchId = def.id().toLowerCase(Locale.ROOT).contains(query);
                boolean matchCat = def.category().toLowerCase(Locale.ROOT).contains(query);
                if (!matchName && !matchId && !matchCat) {
                    continue;
                }
            }
            filteredEmotes.add(def);
        }

        int maxScroll = computeListMaxScroll();
        listScrollOffset = Mth.clamp(listScrollOffset, 0, maxScroll);
    }

    private int computeListMaxScroll() {
        int totalH = filteredEmotes.size() * ROW_HEIGHT;
        return Math.max(0, totalH - listH);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, BG_BACKDROP_TOP, BG_BACKDROP_BOTTOM);

        // Header bar
        graphics.fill(MARGIN, MARGIN, this.width - MARGIN, MARGIN + HEADER_HEIGHT, BG_PANEL);
        drawBorder(graphics, MARGIN, MARGIN, this.width - MARGIN * 2, HEADER_HEIGHT, BORDER_SUBTLE);
        graphics.fill(MARGIN, MARGIN, this.width - MARGIN, MARGIN + 2, ACCENT_BLUE);

        // Left wheel panel
        graphics.fill(leftX, leftY, leftX + leftW, leftY + leftH, BG_PANEL);
        drawBorder(graphics, leftX, leftY, leftW, leftH, BORDER_SUBTLE);

        // Right library panel
        graphics.fill(rightX, rightY, rightX + rightW, rightY + rightH, BG_PANEL);
        drawBorder(graphics, rightX, rightY, rightW, rightH, BORDER_SUBTLE);

        // Inner list frame
        graphics.fill(listX, listY, listX + listW, listY + listH, BG_PANEL_INNER);
        drawBorder(graphics, listX, listY, listW, listH, BORDER_SUBTLE);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        EmoteIconCache.getInstance().pumpUploads(EmoteIconCache.MAX_UPLOADS_PER_FRAME);

        // Keep camera button synchronized if toggled externally (e.g. F5)
        if (cameraModeButton != null) {
            Component expected = cameraModeLabel(EmoteCameraController.getInstance().getMode());
            if (!cameraModeButton.getMessage().equals(expected)) {
                cameraModeButton.setMessage(expected);
            }
        }

        super.render(graphics, mouseX, mouseY, partialTick);

        renderHeader(graphics);
        renderRadialWheel(graphics, mouseX, mouseY);
        renderCategoryChips(graphics, mouseX, mouseY);
        renderLibraryList(graphics, mouseX, mouseY);
    }

    private void renderHeader(GuiGraphics graphics) {
        int titleX = MARGIN + 8;
        int titleY = MARGIN + 8;
        graphics.drawString(this.font, this.title, titleX, titleY, TEXT_PRIMARY, true);

        Component countComp = Component.translatable("gui.gmodmodels.emote.count", allEmotes.size());
        int countW = this.font.width(countComp) + 10;
        int countX = titleX + this.font.width(this.title) + 8;
        if (countX + countW < this.width - MARGIN - 10) {
            graphics.fill(countX, MARGIN + 5, countX + countW, MARGIN + 19, 0xCC1E2C3D);
            drawBorder(graphics, countX, MARGIN + 5, countW, 14, BORDER_SUBTLE);
            graphics.drawString(this.font, countComp, countX + 5, MARGIN + 8, ACCENT_BLUE, false);
        }

        // Transient status banner or currently playing emote pill on right side of header
        if (!statusBanner.isEmpty() && System.currentTimeMillis() < statusBannerExpiresAtMs) {
            int maxBannerW = Math.max(60, (this.width - MARGIN - 6) - (countX + countW + 6));
            String clippedBanner = this.font.plainSubstrByWidth(statusBanner, Math.max(24, maxBannerW - 12));
            int bw = this.font.width(clippedBanner) + 12;
            int bx = Math.max(countX + countW + 6, this.width - MARGIN - bw - 6);
            int fillColor = statusBannerIsError ? 0xDD4A2525 : 0xDD1A3248;
            int borderColor = statusBannerIsError ? ACCENT_STOP : ACCENT_BLUE;
            graphics.fill(bx, MARGIN + 4, bx + bw, MARGIN + 20, fillColor);
            drawBorder(graphics, bx, MARGIN + 4, bw, 16, borderColor);
            graphics.drawString(this.font, clippedBanner, bx + 6, MARGIN + 8, TEXT_PRIMARY, false);
        } else {
            ClientEmoteController controller = ClientEmoteController.getInstance();
            if (controller.isLocalPlayerEmoting()) {
                String activeId = controller.getLocalEmoteId();
                EmoteDefinition activeDef = activeId != null ? EmoteCatalog.getInstance().findById(activeId) : null;
                String activeName = activeDef != null ? activeDef.displayName() : (activeId != null ? activeId : "");
                Component playingComp = Component.translatable("gui.gmodmodels.emote.active", activeName);
                int maxRightW = Math.max(60, (this.width - MARGIN - 8) - (countX + countW + 8));
                String clipped = this.font.plainSubstrByWidth(playingComp.getString(), maxRightW);
                int rx = this.width - MARGIN - 8 - this.font.width(clipped);
                graphics.drawString(this.font, clipped, rx, titleY, ACCENT_BLUE, true);
            }
        }
    }

    private void renderRadialWheel(GuiGraphics graphics, int mouseX, int mouseY) {
        int hovered = hitTestWheel(mouseX, mouseY);
        ClientEmoteController controller = ClientEmoteController.getInstance();
        boolean isEmoting = controller.isLocalPlayerEmoting();
        String activeId = controller.getLocalEmoteId();

        // Draw smooth radial wedges via RenderType.gui() quads
        Matrix4f pose = graphics.pose().last().pose();
        VertexConsumer consumer = graphics.bufferSource().getBuffer(RenderType.gui());

        float sliceRad = (float) (Math.PI * 2.0 / WHEEL_SLOTS);
        float gapRad = 0.032f;

        for (int i = 0; i < WHEEL_SLOTS; i++) {
            EmoteDefinition def = wheelSlots[i];
            boolean isHovered = (hovered == i);
            boolean isActive = def != null && activeId != null && def.id().equalsIgnoreCase(activeId);

            float centerAngle = (float) (-Math.PI / 2.0 + i * sliceRad);
            float startAngle = centerAngle - sliceRad * 0.5f + gapRad * 0.5f;
            float endAngle = centerAngle + sliceRad * 0.5f - gapRad * 0.5f;

            int fillColor;
            int rimColor;
            if (isActive) {
                fillColor = isHovered ? 0xDD265B88 : 0xCC1E486B;
                rimColor = ACCENT_BLUE;
            } else if (isHovered && def != null) {
                fillColor = 0xDD24384E;
                rimColor = ACCENT_BLUE;
            } else if (def != null) {
                fillColor = 0xBB16202C;
                rimColor = BORDER_SUBTLE;
            } else {
                fillColor = 0x88101720;
                rimColor = 0xFF1F2B3A;
            }

            float outer = isHovered && def != null ? wheelOuterR + 3.0f : wheelOuterR;
            drawAnnularSector(consumer, pose, wheelCx, wheelCy, wheelInnerR + 2.0f, outer, startAngle, endAngle, 8, fillColor);
            drawAnnularSector(consumer, pose, wheelCx, wheelCy, outer - 2.5f, outer, startAngle, endAngle, 8, rimColor);
        }

        // Center hub circle
        boolean hubHovered = (hovered == -1);
        int hubFill;
        int hubRim;
        if (isEmoting) {
            hubFill = hubHovered ? ACCENT_STOP_HOVER : ACCENT_STOP;
            hubRim = 0xFFFF8888;
        } else {
            hubFill = hubHovered ? 0xDD1E2A38 : 0xDD141D28;
            hubRim = ACCENT_BLUE;
        }
        drawFilledCircle(consumer, pose, wheelCx, wheelCy, wheelInnerR - 1.5f, 28, hubFill);
        drawAnnularSector(consumer, pose, wheelCx, wheelCy, wheelInnerR - 3.5f, wheelInnerR - 1.5f, 0.0f, (float) (Math.PI * 2.0), 28, hubRim);

        graphics.flush();

        // Draw icons and labels inside each radial wedge
        int iconSize = wheelOuterR >= 105 ? 24 : (wheelOuterR >= 80 ? 20 : 16);
        float contentRadius = wheelInnerR + (wheelOuterR - wheelInnerR) * 0.52f;
        int labelMaxW = Math.max(30, (int) (wheelOuterR * 0.56f));

        for (int i = 0; i < WHEEL_SLOTS; i++) {
            EmoteDefinition def = wheelSlots[i];
            float angle = (float) (-Math.PI / 2.0 + i * sliceRad);
            int cx = wheelCx + Math.round(Mth.cos(angle) * contentRadius);
            int cy = wheelCy + Math.round(Mth.sin(angle) * contentRadius);

            if (def != null) {
                int iconX = cx - iconSize / 2;
                int iconY = cy - iconSize / 2 - 5;
                renderEmoteIcon(graphics, def, iconX, iconY, iconSize);

                String shortName = this.font.plainSubstrByWidth(def.displayName(), labelMaxW);
                graphics.drawCenteredString(this.font, shortName, cx, iconY + iconSize + 2,
                        (hovered == i) ? 0xFFFFFFFF : TEXT_PRIMARY);

                // Subtle slot index (1-8) near inner corner
                float numR = wheelInnerR + 10.0f;
                int nx = wheelCx + Math.round(Mth.cos(angle) * numR);
                int ny = wheelCy + Math.round(Mth.sin(angle) * numR) - 4;
                graphics.drawCenteredString(this.font, String.valueOf(i + 1), nx, ny, 0xAA9FB0C4);
            } else {
                Component emptyLabel = Component.translatable("gui.gmodmodels.emote.empty_slot");
                graphics.drawCenteredString(this.font, emptyLabel, cx, cy - 4, 0x8864748B);
            }
        }

        // Center hub text
        int hubTextMaxW = Math.max(34, (wheelInnerR - 6) * 2);
        if (isEmoting) {
            Component stopLabel = Component.translatable("gui.gmodmodels.emote.stop");
            String stopStr = this.font.plainSubstrByWidth(stopLabel.getString(), hubTextMaxW);
            EmoteDefinition activeDef = activeId != null ? EmoteCatalog.getInstance().findById(activeId) : null;
            if (activeDef != null && wheelInnerR >= 34) {
                graphics.drawCenteredString(this.font, stopStr, wheelCx, wheelCy - 9, 0xFFFFFFFF);
                String activeSub = this.font.plainSubstrByWidth(activeDef.displayName(), hubTextMaxW);
                graphics.drawCenteredString(this.font, activeSub, wheelCx, wheelCy + 2, 0xFFFFDCDC);
            } else {
                graphics.drawCenteredString(this.font, stopStr, wheelCx, wheelCy - 4, 0xFFFFFFFF);
            }
        } else if (hovered >= 0 && hovered < WHEEL_SLOTS && wheelSlots[hovered] != null) {
            EmoteDefinition hovDef = wheelSlots[hovered];
            String titleStr = this.font.plainSubstrByWidth(hovDef.displayName(), hubTextMaxW);
            String catStr = this.font.plainSubstrByWidth(categoryLabel(hovDef.category()).getString(), hubTextMaxW);
            graphics.drawCenteredString(this.font, titleStr, wheelCx, wheelCy - 9, TEXT_PRIMARY);
            graphics.drawCenteredString(this.font, catStr, wheelCx, wheelCy + 2, ACCENT_BLUE);
        } else {
            String countStr = String.valueOf(allEmotes.size());
            graphics.drawCenteredString(this.font, Component.translatable("gui.gmodmodels.emote.category.label"), wheelCx, wheelCy - 9, ACCENT_BLUE);
            graphics.drawCenteredString(this.font, countStr, wheelCx, wheelCy + 2, TEXT_MUTED);
        }

        // Subtle hint at bottom of left panel
        Component hint = Component.translatable("gui.gmodmodels.emote.wheel_hint");
        String clippedHint = this.font.plainSubstrByWidth(hint.getString(), leftW - 12);
        graphics.drawCenteredString(this.font, clippedHint, leftX + leftW / 2, leftY + leftH - 13, TEXT_MUTED);
    }

    private void renderCategoryChips(GuiGraphics graphics, int mouseX, int mouseY) {
        if (chipsAreaW <= 0 || chipsAreaH <= 0) {
            return;
        }
        boolean chipsBarHovered = chipsMaxScroll > 0
                && VerticalScrollbar.isInHitbox(mouseX, mouseY, chipsAreaX + chipsAreaW - 5, chipsAreaX + chipsAreaW + 2, chipsAreaY, chipsAreaY + chipsAreaH);
        boolean mouseInViewport = !chipsBarHovered && !chipsScrollbar.isDragging()
                && mouseX >= chipsAreaX && mouseX <= chipsAreaX + chipsAreaW
                && mouseY >= chipsAreaY && mouseY <= chipsAreaY + chipsAreaH;

        graphics.enableScissor(chipsAreaX, chipsAreaY, chipsAreaX + chipsAreaW, chipsAreaY + chipsAreaH);
        for (CategoryChip chip : categoryChips) {
            int drawY = chip.y() - chipsScrollOffset;
            if (drawY + chip.h() < chipsAreaY || drawY > chipsAreaY + chipsAreaH) {
                continue;
            }
            boolean selected = chip.categoryKey().equalsIgnoreCase(selectedCategory);
            boolean hovered = mouseInViewport && chip.contains(mouseX, mouseY + chipsScrollOffset);
            int fill = selected ? ACCENT_BLUE_DIM : (hovered ? 0xCC243447 : 0xCC18222F);
            int border = selected ? ACCENT_BLUE : BORDER_SUBTLE;
            graphics.fill(chip.x(), drawY, chip.x() + chip.w(), drawY + chip.h(), fill);
            drawBorder(graphics, chip.x(), drawY, chip.w(), chip.h(), border);
            String clippedLabel = this.font.plainSubstrByWidth(chip.label().getString(), Math.max(8, chip.w() - 6));
            graphics.drawCenteredString(this.font, clippedLabel, chip.x() + chip.w() / 2, drawY + 4,
                    selected ? 0xFFFFFFFF : TEXT_PRIMARY);
        }
        graphics.disableScissor();

        if (chipsMaxScroll > 0) {
            int barX = chipsAreaX + chipsAreaW - 3;
            int barW = 2;
            VerticalScrollbar.Thumb thumb = VerticalScrollbar.computeThumb(
                    chipsAreaY, chipsAreaH, chipsMaxScroll, 10, chipsScrollOffset);
            int thumbColor = chipsScrollbar.isDragging() ? 0xFFFFFFFF : (chipsBarHovered ? 0xFF63B8F5 : ACCENT_BLUE);
            graphics.fill(barX, chipsAreaY, barX + barW, chipsAreaY + chipsAreaH, 0x661E2936);
            graphics.fill(barX, thumb.y(), barX + barW, thumb.y() + thumb.height(), thumbColor);
        }
    }

    private void renderLibraryList(GuiGraphics graphics, int mouseX, int mouseY) {
        if (filteredEmotes.isEmpty()) {
            graphics.drawCenteredString(
                    this.font,
                    Component.translatable("gui.gmodmodels.emote.no_results"),
                    listX + listW / 2,
                    listY + listH / 2 - 4,
                    TEXT_MUTED
            );
            return;
        }

        ClientEmoteController controller = ClientEmoteController.getInstance();
        String activeId = controller.isLocalPlayerEmoting() ? controller.getLocalEmoteId() : null;
        EmotePreferencesStore prefs = EmotePreferencesStore.getInstance();

        String loopTag = "[" + Component.translatable("gui.gmodmodels.emote.badge.loop").getString() + "]";
        String walkTag = "[" + Component.translatable("gui.gmodmodels.emote.badge.walk").getString() + "]";
        String audioTag = "[" + Component.translatable("gui.gmodmodels.emote.badge.audio").getString() + "]";

        graphics.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);

        int maxScroll = computeListMaxScroll();
        int rowRight = listX + listW - (maxScroll > 0 ? 7 : 3);
        int startIndex = Math.max(0, listScrollOffset / ROW_HEIGHT);
        int endIndex = Math.min(filteredEmotes.size(), (listScrollOffset + listH) / ROW_HEIGHT + 2);

        for (int i = startIndex; i < endIndex; i++) {
            EmoteDefinition def = filteredEmotes.get(i);
            int y = listY + i * ROW_HEIGHT - listScrollOffset;
            int rowTop = y + 1;
            int rowBottom = y + ROW_HEIGHT - 1;
            if (rowBottom < listY || rowTop > listY + listH) {
                continue;
            }

            boolean isActive = activeId != null && def.id().equalsIgnoreCase(activeId);
            boolean hovered = mouseX >= listX + 2 && mouseX <= rowRight
                    && mouseY >= Math.max(rowTop, listY) && mouseY <= Math.min(rowBottom, listY + listH);

            int starX = rowRight - 20;
            boolean starHovered = hovered && mouseX >= starX;

            if (isActive) {
                graphics.fill(listX + 2, rowTop, rowRight, rowBottom, ACCENT_BLUE_DIM);
                drawBorder(graphics, listX + 2, rowTop, rowRight - (listX + 2), rowBottom - rowTop, ACCENT_BLUE);
            } else if (hovered) {
                graphics.fill(listX + 2, rowTop, rowRight, rowBottom, 0x33FFFFFF);
            } else if ((i & 1) == 1) {
                graphics.fill(listX + 2, rowTop, rowRight, rowBottom, 0x18FFFFFF);
            }

            // Icon thumbnail (22x22)
            int iconX = listX + 5;
            int iconY = rowTop + 2;
            renderEmoteIcon(graphics, def, iconX, iconY, 22);

            // Name & metadata line
            int textX = iconX + 26;
            int textMaxW = Math.max(24, starX - textX - 4);
            String name = this.font.plainSubstrByWidth(def.displayName(), textMaxW);
            graphics.drawString(this.font, name, textX, rowTop + 3, isActive ? 0xFFFFFFFF : TEXT_PRIMARY, false);

            // Second line: category + badges
            int bx = textX;
            int by = rowTop + 14;
            int maxBadgeRight = starX - 4;

            String catText = categoryLabel(def.category()).getString();
            String clippedCat = this.font.plainSubstrByWidth(catText, Math.max(24, maxBadgeRight - bx));
            graphics.drawString(this.font, clippedCat, bx, by, TEXT_MUTED, false);
            bx += this.font.width(clippedCat) + 5;

            if (def.looping()) {
                bx = drawInlineBadge(graphics, loopTag, bx, by, maxBadgeRight, ACCENT_BLUE);
            }
            if (def.traversal() || def.hasWalkVariant()) {
                bx = drawInlineBadge(graphics, walkTag, bx, by, maxBadgeRight, ACCENT_WALK);
            }
            if (def.hasAudio()) {
                drawInlineBadge(graphics, audioTag, bx, by, maxBadgeRight, ACCENT_AUDIO);
            }

            // Favorite star button
            boolean isFav = prefs.isFavorite(def.id());
            String starGlyph = isFav ? "★" : "☆";
            int starColor = isFav ? ACCENT_GOLD : (starHovered ? TEXT_PRIMARY : TEXT_MUTED);
            if (starHovered) {
                graphics.fill(starX, rowTop + 2, rowRight - 1, rowBottom - 2, 0x33FFFFFF);
            }
            graphics.drawCenteredString(this.font, starGlyph, starX + 10, rowTop + 9, starColor);
        }

        graphics.disableScissor();

        // Scrollbar
        if (maxScroll > 0) {
            int trackX = listX + listW - 5;
            int trackTop = listY + 1;
            int trackH = Math.max(1, listH - 2);
            boolean barHovered = VerticalScrollbar.isInHitbox(mouseX, mouseY, listX + listW - 7, listX + listW, listY, listY + listH);
            VerticalScrollbar.Thumb thumb = VerticalScrollbar.computeThumb(trackTop, trackH, maxScroll, 16, listScrollOffset);
            int thumbColor = listScrollbar.isDragging() ? 0xFFFFFFFF : (barHovered ? 0xFF63B8F5 : ACCENT_BLUE);
            graphics.fill(trackX, trackTop, trackX + 3, listY + listH - 1, 0x44000000);
            graphics.fill(trackX, thumb.y(), trackX + 3, thumb.y() + thumb.height(), thumbColor);
        }
    }

    private int drawInlineBadge(GuiGraphics graphics, String text, int x, int y, int maxRight, int color) {
        int w = this.font.width(text);
        if (x + w > maxRight) {
            return x;
        }
        graphics.drawString(this.font, text, x, y, color, false);
        return x + w + 4;
    }

    private void renderEmoteIcon(GuiGraphics graphics, EmoteDefinition def, int x, int y, int size) {
        EmoteIconCache.IconTexture tex = def.hasIcon()
                ? EmoteIconCache.getInstance().getOrRequest(def.iconPath())
                : null;
        if (tex != null) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
            graphics.blit(tex.location(), x, y, size, size, 0.0f, 0.0f, tex.width(), tex.height(), tex.width(), tex.height());
            drawBorder(graphics, x, y, size, size, 0x883B9AE1);
            return;
        }

        // Graceful colored monogram fallback while async thumbnail loads or when no PNG/JPG icon exists
        int color = MONOGRAM_COLORS[Math.floorMod(def.id().hashCode(), MONOGRAM_COLORS.length)];
        graphics.fill(x, y, x + size, y + size, color);
        drawBorder(graphics, x, y, size, size, 0x66FFFFFF);
        String mono = extractMonogram(def.displayName());
        graphics.drawCenteredString(this.font, mono, x + size / 2, y + (size - 8) / 2, 0xFFFFFFFF);
    }

    private static String extractMonogram(String name) {
        if (name == null || name.isBlank()) {
            return "EM";
        }
        String[] parts = name.trim().split("[\\s_\\-]+");
        if (parts.length >= 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
            return ("" + Character.toUpperCase(parts[0].charAt(0)) + Character.toUpperCase(parts[1].charAt(0)));
        }
        String trimmed = name.trim();
        if (trimmed.length() >= 2) {
            return trimmed.substring(0, 2).toUpperCase(Locale.ROOT);
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }

        // 1. Check radial wheel hit (center hub or wedge)
        int wheelHit = hitTestWheel(mouseX, mouseY);
        if (wheelHit == -1) {
            if (ClientEmoteController.getInstance().isLocalPlayerEmoting()) {
                ClientEmoteController.getInstance().stopLocalEmote();
                onClose();
                return true;
            }
            return true;
        }
        if (wheelHit >= 0 && wheelHit < WHEEL_SLOTS) {
            EmoteDefinition def = wheelSlots[wheelHit];
            if (def != null) {
                playAndClose(def);
                return true;
            }
            return true;
        }

        // 2. Check category chips scrollbar & filter chips
        if (chipsMaxScroll > 0
                && VerticalScrollbar.isInHitbox(mouseX, mouseY, chipsAreaX + chipsAreaW - 5, chipsAreaX + chipsAreaW + 2, chipsAreaY, chipsAreaY + chipsAreaH)) {
            chipsScrollOffset = chipsScrollbar.beginDrag(mouseY, chipsAreaY, chipsAreaH, chipsMaxScroll, 10, chipsScrollOffset);
            return true;
        }
        if (mouseX >= chipsAreaX && mouseX <= chipsAreaX + chipsAreaW
                && mouseY >= chipsAreaY && mouseY <= chipsAreaY + chipsAreaH) {
            double virtualMouseY = mouseY + chipsScrollOffset;
            for (CategoryChip chip : categoryChips) {
                if (chip.contains(mouseX, virtualMouseY)) {
                    if (!selectedCategory.equalsIgnoreCase(chip.categoryKey())) {
                        selectedCategory = chip.categoryKey();
                        EmotePreferencesStore.getInstance().setLastCategory(selectedCategory);
                        listScrollOffset = 0;
                        rebuildFilteredList();
                    }
                    return true;
                }
            }
        }

        // 3. Check scrollbar drag
        int maxScroll = computeListMaxScroll();
        if (maxScroll > 0
                && VerticalScrollbar.isInHitbox(mouseX, mouseY, listX + listW - 7, listX + listW, listY, listY + listH)) {
            int trackTop = listY + 1;
            int trackH = Math.max(1, listH - 2);
            listScrollOffset = listScrollbar.beginDrag(mouseY, trackTop, trackH, maxScroll, 16, listScrollOffset);
            return true;
        }

        // 4. Check scrollable library rows (star pin vs play)
        if (mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listY + listH) {
            int rowRight = listX + listW - (maxScroll > 0 ? 7 : 3);
            int index = (int) ((mouseY - listY + listScrollOffset) / ROW_HEIGHT);
            if (index >= 0 && index < filteredEmotes.size()) {
                EmoteDefinition def = filteredEmotes.get(index);
                int starX = rowRight - 20;
                if (mouseX >= starX && mouseX <= rowRight) {
                    toggleFavoriteEmote(def);
                } else {
                    playAndClose(def);
                }
                return true;
            }
        }

        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && chipsScrollbar.isDragging()) {
            if (chipsMaxScroll > 0) {
                chipsScrollOffset = chipsScrollbar.dragTo(mouseY, chipsAreaY, chipsAreaH, chipsMaxScroll, 10);
            }
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && listScrollbar.isDragging()) {
            int maxScroll = computeListMaxScroll();
            if (maxScroll > 0) {
                int trackTop = listY + 1;
                int trackH = Math.max(1, listH - 2);
                listScrollOffset = listScrollbar.dragTo(mouseY, trackTop, trackH, maxScroll, 16);
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && (chipsScrollbar.endDrag() || listScrollbar.endDrag())) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (chipsMaxScroll > 0
                && mouseX >= chipsAreaX && mouseX <= chipsAreaX + chipsAreaW
                && mouseY >= chipsAreaY && mouseY <= chipsAreaY + chipsAreaH) {
            chipsScrollOffset = Mth.clamp(
                    chipsScrollOffset - (int) (scrollY * (CHIP_HEIGHT + CHIP_GAP)),
                    0,
                    chipsMaxScroll
            );
            return true;
        }
        if (mouseX >= rightX && mouseX <= rightX + rightW
                && mouseY >= rightY && mouseY <= rightY + rightH) {
            int maxScroll = computeListMaxScroll();
            if (maxScroll > 0) {
                listScrollOffset = Mth.clamp(listScrollOffset - (int) (scrollY * ROW_HEIGHT * 1.5), 0, maxScroll);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        boolean typing = searchBox != null && searchBox.isFocused();
        if (!typing) {
            if (GModClientInputEvents.KEY_EMOTE_WHEEL.matches(keyCode, scanCode)) {
                onClose();
                return true;
            }
            if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_8) {
                int slot = keyCode - GLFW.GLFW_KEY_1;
                if (slot < WHEEL_SLOTS && wheelSlots[slot] != null) {
                    playAndClose(wheelSlots[slot]);
                    return true;
                }
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void toggleFavoriteEmote(EmoteDefinition def) {
        EmotePreferencesStore prefs = EmotePreferencesStore.getInstance();
        if (!prefs.isFavorite(def.id()) && prefs.getFavorites().size() >= EmotePreferencesStore.MAX_FAVORITES) {
            setStatusBanner(Component.translatable("gui.gmodmodels.emote.favorites_full").getString(), true);
            return;
        }
        prefs.toggleFavorite(def.id());
        rebuildWheelSlots();
    }

    private void playAndClose(EmoteDefinition def) {
        ClientEmoteController.getInstance().startLocalEmote(def.id());
        onClose();
    }

    public EmoteWheelScreen withInitialStatusBanner(@Nullable String message) {
        if (message != null && !message.isBlank()) {
            setStatusBanner(message, false);
        }
        return this;
    }

    private void setStatusBanner(String message, boolean isError) {
        this.statusBanner = message != null ? message : "";
        this.statusBannerIsError = isError;
        this.statusBannerExpiresAtMs = System.currentTimeMillis() + 3000L;
    }

    /**
     * Returns {@code -1} if inside the center hub, {@code 0..7} for a radial wheel wedge,
     * or {@code -2} if outside the wheel.
     */
    private int hitTestWheel(double mouseX, double mouseY) {
        double dx = mouseX - wheelCx;
        double dy = mouseY - wheelCy;
        double dist = Math.hypot(dx, dy);
        if (dist <= wheelInnerR) {
            return -1;
        }
        if (dist > wheelOuterR + 6.0) {
            return -2;
        }
        double sliceRad = (Math.PI * 2.0) / WHEEL_SLOTS;
        double angle = Math.atan2(dy, dx) + Math.PI / 2.0 + sliceRad * 0.5;
        double wrapped = ((angle % (Math.PI * 2.0)) + Math.PI * 2.0) % (Math.PI * 2.0);
        int idx = (int) Math.floor(wrapped / sliceRad);
        return Mth.clamp(idx, 0, WHEEL_SLOTS - 1);
    }

    private static Component cameraModeLabel(EmotePreferencesStore.EmoteCameraMode mode) {
        if (mode == EmotePreferencesStore.EmoteCameraMode.FIRST_PERSON) {
            return Component.translatable("gui.gmodmodels.emote.camera.first_person");
        }
        return Component.translatable("gui.gmodmodels.emote.camera.orbit_3p");
    }

    private static Component categoryLabel(String categoryKey) {
        return GuiText.emoteCategory(categoryKey);
    }

    private static void drawAnnularSector(
            VertexConsumer consumer,
            Matrix4f pose,
            float cx,
            float cy,
            float innerR,
            float outerR,
            float startAngle,
            float endAngle,
            int segments,
            int argb
    ) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        float step = (endAngle - startAngle) / segments;
        for (int i = 0; i < segments; i++) {
            float a0 = startAngle + i * step;
            float a1 = a0 + step;
            float c0 = Mth.cos(a0);
            float s0 = Mth.sin(a0);
            float c1 = Mth.cos(a1);
            float s1 = Mth.sin(a1);

            consumer.addVertex(pose, cx + c0 * innerR, cy + s0 * innerR, 0.0f).setColor(r, g, b, a);
            consumer.addVertex(pose, cx + c0 * outerR, cy + s0 * outerR, 0.0f).setColor(r, g, b, a);
            consumer.addVertex(pose, cx + c1 * outerR, cy + s1 * outerR, 0.0f).setColor(r, g, b, a);
            consumer.addVertex(pose, cx + c1 * innerR, cy + s1 * innerR, 0.0f).setColor(r, g, b, a);
        }
    }

    private static void drawFilledCircle(
            VertexConsumer consumer,
            Matrix4f pose,
            float cx,
            float cy,
            float radius,
            int segments,
            int argb
    ) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        float step = (float) (Math.PI * 2.0 / segments);
        for (int i = 0; i < segments; i++) {
            float a0 = i * step;
            float a1 = a0 + step;
            float x0 = cx + Mth.cos(a0) * radius;
            float y0 = cy + Mth.sin(a0) * radius;
            float x1 = cx + Mth.cos(a1) * radius;
            float y1 = cy + Mth.sin(a1) * radius;

            consumer.addVertex(pose, cx, cy, 0.0f).setColor(r, g, b, a);
            consumer.addVertex(pose, x0, y0, 0.0f).setColor(r, g, b, a);
            consumer.addVertex(pose, x1, y1, 0.0f).setColor(r, g, b, a);
            consumer.addVertex(pose, cx, cy, 0.0f).setColor(r, g, b, a);
        }
    }

    private static void drawBorder(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        graphics.fill(x, y, x + w, y + 1, color);
        graphics.fill(x, y + h - 1, x + w, y + h, color);
        graphics.fill(x, y, x + 1, y + h, color);
        graphics.fill(x + w - 1, y, x + w, y + h, color);
    }
}
