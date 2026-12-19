package com.gmodmodels.client.gui;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.client.gui.FigureEditorState.ColorPreset;
import com.gmodmodels.client.gui.FigureEditorState.EditorSnapshot;
import com.gmodmodels.client.gui.FigureEditorState.ScalePreset;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.model.SourceSubModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

/**
 * Right-docked floating Studio Inspector for editing a spawned {@link GModFigureEntity} in real time.
 *
 * <p>Leaves the left viewport transparent and unblurred so the player watches the world figure update
 * live as they change colors, outfits, scale, emotes, or advanced pose/flex/physics properties.
 */
public class FigureEditorScreen extends Screen implements ModLanguageManager.LanguageRefreshable {
    // Warm matte charcoal & studio amber/teal palette (visually distinct from GModModelScreen)
    private static final int BG_PANEL = 0xEB17161B;
    private static final int BG_HEADER = 0xF51D1B22;
    private static final int BG_CARD = 0xF0211F28;
    private static final int BG_INSET = 0xE0131217;
    private static final int BG_BUTTON = 0xE8282530;
    private static final int BG_BUTTON_HOVER = 0xF234303F;
    private static final int BG_BUTTON_DISABLED = 0x881B1921;

    private static final int ACCENT_AMBER = 0xFFF5A623;
    private static final int ACCENT_AMBER_FILL = 0x3DF5A623;
    private static final int ACCENT_AMBER_HOVER = 0x58F5A623;

    private static final int ACCENT_TEAL = 0xFF2DD4BF;
    private static final int ACCENT_TEAL_FILL = 0x362DD4BF;
    private static final int ACCENT_TEAL_HOVER = 0x502DD4BF;

    private static final int ACCENT_DANGER = 0xFFEF5350;
    private static final int ACCENT_DANGER_FILL = 0x45EF5350;
    private static final int ACCENT_DANGER_HOVER = 0x66EF5350;

    private static final int BORDER_SUBTLE = 0x36FFFFFF;
    private static final int BORDER_CARD = 0x26FFFFFF;
    private static final int BORDER_HOVER = 0x72F5A623;

    private static final int TEXT_PRIMARY = 0xFFF6F4F0;
    private static final int TEXT_SECONDARY = 0xFFB8B2C0;
    private static final int TEXT_DIM = 0xFF7E7888;

    private static final int PANEL_MARGIN = 10;
    private static final int INNER_PAD = 10;
    private static final int HEADER_H = 44;
    private static final int TAB_BAR_H = 28;
    private static final int FOOTER_H = 36;
    private static final int SCROLLBAR_W = 3;

    private static final long SYNC_THROTTLE_MS = 60L;
    private static final long DELETE_CONFIRM_MS = 4000L;
    private static final long DUPLICATE_FEEDBACK_MS = 1200L;

    private enum EditorMode {
        STYLE("screen.gmodmodels.figure_editor.tab.style"),
        EMOTE("screen.gmodmodels.figure_editor.tab.emote"),
        ADVANCED("screen.gmodmodels.figure_editor.tab.advanced");

        final String translationKey;

        EditorMode(String translationKey) {
            this.translationKey = translationKey;
        }
    }

    private enum ButtonTone {
        NEUTRAL,
        AMBER,
        TEAL,
        DANGER
    }

    private record ScrollItem(AbstractWidget widget, int contentY) {
    }

    @FunctionalInterface
    private interface ScrollPainter {
        void paint(GuiGraphics graphics, int x, int y, int width);
    }

    private record ScrollDecoration(int contentY, int height, ScrollPainter painter) {
    }

    private final int entityId;
    private EditorMode activeMode = EditorMode.STYLE;

    private @Nullable EditorSnapshot initialSnapshot;
    private ModelAppearanceConfig workingConfig = ModelAppearanceConfig.DEFAULT;
    private float workingYaw = 0.0f;
    private String workingEmoteId = "";
    private String lastSelectedEmoteId = "";
    private boolean workingEmoteLoop = true;
    private boolean workingSyncAllEmotes = false;
    private boolean initialSyncAllEmotes = false;
    private float workingEmoteSpeed = FigureEditorState.DEFAULT_EMOTE_SPEED;
    private boolean workingPhysicsActive = false;
    private boolean workingRagdolled = false;
    private boolean supportsRagdoll = false;

    private @Nullable LoadedSourceModel loadedModel;
    private List<EmoteDefinition> allEmotes = List.of();
    private List<String> emoteCategories = List.of();
    private String selectedEmoteCategory = "";
    private String emoteSearchQuery = "";
    private int categoryPageOffset = 0;

    // Live sync throttling
    private boolean pendingLiveSync = false;
    private boolean pendingApplyYaw = false;
    private boolean pendingSyncAllEmotes = false;
    private long lastLiveSyncMs = 0L;

    // Delete 2-click safety confirmation & duplicate visual feedback
    private long deleteConfirmUntilMs = 0L;
    private long duplicateFeedbackUntilMs = 0L;

    // Layout geometry
    private int panelX, panelY, panelW, panelH;
    private int innerX, innerW;
    private int contentTop, scrollTop, scrollBottom;
    private int footerY;

    // Per-mode scroll offsets so switching tabs preserves place nicely
    private final Map<EditorMode, Integer> modeScrollOffsets = new EnumMap<>(EditorMode.class);
    private int scrollOffset = 0;
    private int maxScroll = 0;
    private final VerticalScrollbar scrollbar = new VerticalScrollbar();

    // Fixed widgets & clipped scrollable widgets
    private final Map<EditorMode, StudioButton> modeButtons = new EnumMap<>(EditorMode.class);
    private final List<AbstractWidget> emoteHeaderWidgets = new ArrayList<>();
    private final List<ScrollItem> scrollItems = new ArrayList<>();
    private final List<ScrollDecoration> scrollDecorations = new ArrayList<>();
    private @Nullable EditBox emoteSearchBox;
    private @Nullable StudioButton undoButton;
    private @Nullable StudioButton duplicateButton;
    private @Nullable StudioButton doneButton;
    private @Nullable StudioButton ragdollButton;
    private @Nullable StudioButton deleteButton;
    private @Nullable AbstractWidget draggingScrollWidget;
    private boolean initializedFromEntity = false;

    public FigureEditorScreen(int entityId) {
        super(Component.translatable("screen.gmodmodels.figure_editor.title"));
        this.entityId = entityId;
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
        GModFigureEntity entity = resolveEntity();
        if (entity == null) {
            onClose();
            return;
        }
        if (!initializedFromEntity) {
            captureInitialState(entity);
            initializedFromEntity = true;
        } else {
            refreshEntityMeta(entity);
        }

        computeLayout();
        buildFixedChrome();
        rebuildModeContent(false);
    }

    private void captureInitialState(GModFigureEntity entity) {
        this.workingConfig = entity.getAppearance();
        this.workingYaw = FigureEditorState.wrapDegrees(entity.getModelYaw());
        this.workingEmoteId = entity.getEmoteId() != null ? entity.getEmoteId().trim().toLowerCase(Locale.ROOT) : "";
        this.lastSelectedEmoteId = this.workingEmoteId;
        this.workingEmoteLoop = entity.isEmoteLoop();
        this.workingSyncAllEmotes = entity.isEmoteSynced();
        this.initialSyncAllEmotes = this.workingSyncAllEmotes;
        this.workingEmoteSpeed = FigureEditorState.clampEmoteSpeed(entity.getEmoteSpeed());
        this.workingPhysicsActive = entity.isPhysicsActive();
        this.workingRagdolled = entity.isRagdolled();
        this.supportsRagdoll = entity.supportsRagdoll();

        this.initialSnapshot = new EditorSnapshot(
                workingConfig,
                workingYaw,
                workingEmoteId,
                workingEmoteLoop,
                workingEmoteSpeed,
                workingPhysicsActive,
                workingRagdolled
        );

        refreshEntityMeta(entity);
    }

    private void refreshEntityMeta(GModFigureEntity entity) {
        this.workingRagdolled = entity.isRagdolled();
        this.supportsRagdoll = entity.supportsRagdoll();

        ISourceModelManager mgr = SourceModelRegistry.get();
        this.loadedModel = (mgr != null && workingConfig.isActive()) ? mgr.getOrLoad(workingConfig.modelId()) : null;
        this.allEmotes = EmoteCatalog.getInstance().listAll();
        this.emoteCategories = FigureEditorState.extractEmoteCategories(this.allEmotes);
    }

    private void computeLayout() {
        panelW = Mth.clamp(Math.min(284, this.width - PANEL_MARGIN * 2), 220, 290);
        panelX = this.width - panelW - PANEL_MARGIN;
        panelY = PANEL_MARGIN;
        panelH = Math.max(200, this.height - PANEL_MARGIN * 2);

        innerX = panelX + INNER_PAD;
        innerW = panelW - INNER_PAD * 2 - SCROLLBAR_W - 2;
        contentTop = panelY + HEADER_H + TAB_BAR_H + 4;
        footerY = panelY + panelH - FOOTER_H;
        scrollTop = contentTop;
        scrollBottom = footerY - 6;
    }

    private void buildFixedChrome() {
        clearWidgets();
        modeButtons.clear();
        emoteHeaderWidgets.clear();
        emoteSearchBox = null;

        // Close button in header top-right (aligned with title row, above subtitle/status row)
        addRenderableWidget(new StudioButton(
                panelX + panelW - 26,
                panelY + 6,
                16,
                16,
                Component.literal("\u00D7"),
                ButtonTone.NEUTRAL,
                false,
                () -> onClose()
        ));

        // 3 top mode pills
        int pillY = panelY + HEADER_H + 3;
        int pillGap = 4;
        int totalW = panelW - INNER_PAD * 2;
        int pillW = (totalW - pillGap * 2) / 3;
        EditorMode[] modes = EditorMode.values();
        for (int i = 0; i < modes.length; i++) {
            EditorMode mode = modes[i];
            int bx = innerX + i * (pillW + pillGap);
            int bw = (i == modes.length - 1) ? (innerX + totalW - bx) : pillW;
            StudioButton btn = new StudioButton(
                    bx,
                    pillY,
                    bw,
                    22,
                    Component.translatable(mode.translationKey),
                    ButtonTone.AMBER,
                    mode == activeMode,
                    () -> switchMode(mode)
            );
            modeButtons.put(mode, btn);
            addRenderableWidget(btn);
        }

        // Sticky footer buttons: Undo, Duplicate & Done
        int btnY = footerY + 8;
        int gap = 4;
        int undoW = (totalW - gap * 2) * 34 / 100;
        int dupW = (totalW - gap * 2) * 35 / 100;
        int doneW = totalW - gap * 2 - undoW - dupW;

        undoButton = new StudioButton(
                innerX,
                btnY,
                undoW,
                22,
                Component.translatable("screen.gmodmodels.figure_editor.undo"),
                ButtonTone.NEUTRAL,
                false,
                this::undoAllChanges
        );
        addRenderableWidget(undoButton);

        duplicateButton = new StudioButton(
                innerX + undoW + gap,
                btnY,
                dupW,
                22,
                Component.translatable("screen.gmodmodels.figure_editor.duplicate"),
                ButtonTone.TEAL,
                false,
                this::duplicateCurrentFigure
        );
        addRenderableWidget(duplicateButton);

        doneButton = new StudioButton(
                innerX + undoW + gap + dupW + gap,
                btnY,
                doneW,
                22,
                Component.translatable("screen.gmodmodels.figure_editor.done"),
                ButtonTone.AMBER,
                true,
                this::onClose
        );
        addRenderableWidget(doneButton);

        updateUndoButtonState();
        refreshDuplicateButtonVisual();
    }

    private void switchMode(EditorMode next) {
        if (next == activeMode) {
            return;
        }
        modeScrollOffsets.put(activeMode, scrollOffset);
        activeMode = next;
        deleteConfirmUntilMs = 0L;
        for (Map.Entry<EditorMode, StudioButton> entry : modeButtons.entrySet()) {
            entry.getValue().setHighlighted(entry.getKey() == activeMode);
        }
        scrollOffset = modeScrollOffsets.getOrDefault(activeMode, 0);
        scrollbar.reset();
        rebuildModeContent(true);
    }

    private void rebuildModeContent(boolean rebuildEmoteFixedHeader) {
        draggingScrollWidget = null;
        ragdollButton = null;
        deleteButton = null;

        if (rebuildEmoteFixedHeader || activeMode != EditorMode.EMOTE) {
            for (AbstractWidget w : emoteHeaderWidgets) {
                removeWidget(w);
            }
            emoteHeaderWidgets.clear();
            if (emoteSearchBox != null) {
                removeWidget(emoteSearchBox);
                emoteSearchBox = null;
            }
        }

        scrollItems.clear();
        scrollDecorations.clear();
        scrollTop = contentTop;
        scrollBottom = footerY - 6;

        switch (activeMode) {
            case STYLE -> buildStyleContent();
            case EMOTE -> buildEmoteContent(rebuildEmoteFixedHeader || emoteHeaderWidgets.isEmpty());
            case ADVANCED -> buildAdvancedContent();
        }

        updateUndoButtonState();
    }

    // -------------------------------------------------------------------------
    // Tab 1: Style (Simple default view)
    // -------------------------------------------------------------------------

    private void buildStyleContent() {
        int y = 2;

        // 1. Color Card (12 curated swatches in 2x6 grid)
        int colorCardY = y;
        int colorHeaderH = 18;
        int swatchGap = 4;
        int cols = 6;
        int cardPad = 8;
        int swatchAreaW = innerW - cardPad * 2;
        int swatchW = (swatchAreaW - swatchGap * (cols - 1)) / cols;
        int swatchH = 20;
        int swatchRows = (FigureEditorState.COLOR_PRESETS.size() + cols - 1) / cols;
        int colorCardH = cardPad + colorHeaderH + swatchRows * swatchH + (swatchRows - 1) * swatchGap + cardPad;

        addScrollDecoration(colorCardY, colorCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, colorCardH, false);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.color"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);

            int rgb = workingConfig.playerColorRgb();
            ColorPreset activePreset = FigureEditorState.findColorPreset(rgb);
            String colorLabel = activePreset != null
                    ? Component.translatable(activePreset.translationKey()).getString()
                    : FigureEditorState.formatHexRgb(rgb);
            int labelW = this.font.width(colorLabel);
            int dotX = x + w - cardPad - labelW - 12;
            g.fill(dotX, py + 7, dotX + 8, py + 15, 0xFF000000 | rgb);
            drawBorder(g, dotX, py + 7, 8, 8, 0x80FFFFFF);
            g.drawString(this.font, colorLabel, x + w - cardPad - labelW, py + 7, TEXT_SECONDARY, false);
        });

        int swYStart = colorCardY + cardPad + colorHeaderH;
        for (int i = 0; i < FigureEditorState.COLOR_PRESETS.size(); i++) {
            ColorPreset preset = FigureEditorState.COLOR_PRESETS.get(i);
            int col = i % cols;
            int row = i / cols;
            int sx = innerX + cardPad + col * (swatchW + swatchGap);
            int sw = (col == cols - 1) ? (innerX + innerW - cardPad - sx) : swatchW;
            int sy = swYStart + row * (swatchH + swatchGap);
            addScrollWidget(new ColorSwatchButton(sx, sy, sw, swatchH, preset, () -> {
                workingConfig = workingConfig.withPlayerColorRgb(preset.rgb());
                sendImmediateUpdate(false, false, (byte) 0);
                updateUndoButtonState();
            }), sy);
        }
        y = colorCardY + colorCardH + 8;

        // 2. Outfit & Skin Card
        int skinCount = FigureEditorState.getSkinCount(loadedModel);
        List<SourceBodyPart> editableParts = FigureEditorState.getEditableBodyParts(loadedModel);
        boolean hasSkins = skinCount > 1;
        boolean hasBodygroups = !editableParts.isEmpty();

        int outfitCardY = y;
        int curY = outfitCardY + cardPad + 16;

        if (!hasSkins && !hasBodygroups) {
            int emptyH = 26;
            int cardH = (curY - outfitCardY) + emptyH + cardPad;
            addScrollDecoration(outfitCardY, cardH, (g, x, py, w) -> {
                drawCard(g, x, py, w, cardH, false);
                g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.outfit"),
                        x + cardPad, py + 7, ACCENT_AMBER, false);
                drawWrappedMuted(g, Component.translatable("screen.gmodmodels.figure_editor.outfit.none"),
                        x + cardPad, py + 24, w - cardPad * 2);
            });
            y = outfitCardY + cardH + 8;
        } else {
            // Measure height dynamically so card wraps all controls cleanly
            int rowsStartY = curY;
            int tempY = rowsStartY;
            if (hasSkins) {
                tempY += 24;
            } else {
                tempY += 15; // single skin subtle info line
            }
            if (hasBodygroups) {
                tempY += editableParts.size() * 34;
            } else {
                tempY += 16;
            }
            int outfitCardH = (tempY - outfitCardY) + cardPad;

            addScrollDecoration(outfitCardY, outfitCardH, (g, x, py, w) -> {
                drawCard(g, x, py, w, outfitCardH, false);
                g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.outfit"),
                        x + cardPad, py + 7, ACCENT_AMBER, false);
            });

            int rx = innerX + cardPad;
            int rw = innerW - cardPad * 2;
            if (hasSkins) {
                int skinRowY = curY;
                int btnW = 20;
                addScrollWidget(new StudioButton(rx, skinRowY, btnW, 20, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.left"),
                        ButtonTone.NEUTRAL, false, () -> {
                    workingConfig = FigureEditorState.stepSkin(workingConfig, -1, skinCount);
                    sendImmediateUpdate(false, false, (byte) 0);
                    updateUndoButtonState();
                }), skinRowY);

                addScrollDecoration(skinRowY, 20, (g, x, py, w) -> {
                    int midX = x + cardPad + btnW + 3;
                    int midW = w - cardPad * 2 - (btnW + 3) * 2;
                    g.fill(midX, py, midX + midW, py + 20, BG_INSET);
                    drawBorder(g, midX, py, midW, 20, BORDER_CARD);
                    int shownIdx = FigureEditorState.stepIndex(workingConfig.skin(), 0, skinCount) + 1;
                    Component text = Component.translatable("screen.gmodmodels.figure_editor.skin.value", shownIdx, skinCount);
                    g.drawCenteredString(this.font, truncate(text.getString(), midW - 8), midX + midW / 2, py + 6, TEXT_PRIMARY);
                });

                addScrollWidget(new StudioButton(rx + rw - btnW, skinRowY, btnW, 20, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.right"),
                        ButtonTone.NEUTRAL, false, () -> {
                    workingConfig = FigureEditorState.stepSkin(workingConfig, 1, skinCount);
                    sendImmediateUpdate(false, false, (byte) 0);
                    updateUndoButtonState();
                }), skinRowY);
                curY += 24;
            } else {
                int infoY = curY;
                addScrollDecoration(infoY, 14, (g, x, py, w) ->
                        g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.skin.single"),
                                x + cardPad, py + 1, TEXT_DIM, false));
                curY += 15;
            }

            if (hasBodygroups) {
                String noneLabel = Component.translatable("screen.gmodmodels.figure_editor.submodel.none").getString();
                String defLabel = Component.translatable("screen.gmodmodels.figure_editor.submodel.default").getString();
                for (SourceBodyPart part : editableParts) {
                    int rowY = curY;
                    int count = part.subModels().size();
                    String partLabel = FigureEditorState.formatLabel(part.name());
                    if (partLabel.isEmpty()) {
                        partLabel = part.name();
                    }
                    String finalPartLabel = partLabel;

                    addScrollDecoration(rowY, 32, (g, x, py, w) -> {
                        int sel = FigureEditorState.stepIndex(workingConfig.bodygroups().getOrDefault(part.name(), 0), 0, count);
                        String counter = (sel + 1) + "/" + count;
                        int cw = this.font.width(counter);
                        g.drawString(this.font, truncate(finalPartLabel, w - cardPad * 2 - cw - 6),
                                x + cardPad, py + 1, TEXT_SECONDARY, false);
                        g.drawString(this.font, counter, x + w - cardPad - cw, py + 1, TEXT_DIM, false);

                        int midX = x + cardPad + 23;
                        int midW = w - cardPad * 2 - 46;
                        int barY = py + 12;
                        g.fill(midX, barY, midX + midW, barY + 18, BG_INSET);
                        drawBorder(g, midX, barY, midW, 18, BORDER_CARD);
                        SourceSubModel sub = part.subModels().get(sel);
                        String subName = FigureEditorState.formatSubModelLabel(sub, sel, noneLabel, defLabel);
                        g.drawCenteredString(this.font, truncate(subName, midW - 8), midX + midW / 2, barY + 5, TEXT_PRIMARY);
                    });

                    int stepperY = rowY + 12;
                    addScrollWidget(new StudioButton(rx, stepperY, 20, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.left"),
                            ButtonTone.NEUTRAL, false, () -> {
                        workingConfig = FigureEditorState.stepBodygroup(workingConfig, part, -1);
                        sendImmediateUpdate(false, false, (byte) 0);
                        updateUndoButtonState();
                    }), stepperY);

                    addScrollWidget(new StudioButton(rx + rw - 20, stepperY, 20, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.right"),
                            ButtonTone.NEUTRAL, false, () -> {
                        workingConfig = FigureEditorState.stepBodygroup(workingConfig, part, 1);
                        sendImmediateUpdate(false, false, (byte) 0);
                        updateUndoButtonState();
                    }), stepperY);

                    curY += 34;
                }
            } else {
                int infoY = curY;
                addScrollDecoration(infoY, 14, (g, x, py, w) ->
                        g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.bodygroups.none"),
                                x + cardPad, py + 2, TEXT_DIM, false));
                curY += 16;
            }
            y = outfitCardY + outfitCardH + 8;
        }

        // 3. Scale Card (4 quick presets + clean slider)
        int scaleCardY = y;
        int scaleCardH = cardPad + 16 + 20 + 6 + 20 + cardPad;
        addScrollDecoration(scaleCardY, scaleCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, scaleCardH, false);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.scale"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);
            String curScale = String.format(Locale.ROOT, "%.2fx", workingConfig.scale());
            g.drawString(this.font, curScale, x + w - cardPad - this.font.width(curScale), py + 7, TEXT_PRIMARY, false);
        });

        int chipY = scaleCardY + cardPad + 16;
        int rx = innerX + cardPad;
        int rw = innerW - cardPad * 2;
        int chipGap = 4;
        int chipCount = FigureEditorState.SCALE_PRESETS.size();
        int chipW = (rw - chipGap * (chipCount - 1)) / chipCount;
        for (int i = 0; i < chipCount; i++) {
            ScalePreset preset = FigureEditorState.SCALE_PRESETS.get(i);
            int cx = rx + i * (chipW + chipGap);
            int cw = (i == chipCount - 1) ? (rx + rw - cx) : chipW;
            boolean active = FigureEditorState.isScalePresetActive(workingConfig.scale(), preset.scale());
            addScrollWidget(new StudioButton(cx, chipY, cw, 20, Component.literal(preset.label()),
                    ButtonTone.AMBER, active, () -> {
                workingConfig = workingConfig.withScale(preset.scale());
                sendImmediateUpdate(false, false, (byte) 0);
                rebuildModeContent(false);
            }), chipY);
        }

        int sliderY = chipY + 26;
        String scalePrefix = Component.translatable("screen.gmodmodels.figure_editor.scale").getString();
        addScrollWidget(new StudioSlider(
                rx, sliderY, rw, 20,
                scalePrefix,
                FigureEditorState.scaleToSlider(workingConfig.scale()),
                ACCENT_AMBER,
                val -> String.format(Locale.ROOT, "%.2fx", FigureEditorState.sliderToScale(val, 0.05f)),
                val -> {
                    workingConfig = workingConfig.withScale(FigureEditorState.sliderToScale(val, 0.05f));
                    queueThrottledUpdate(false);
                    updateUndoButtonState();
                }
        ), sliderY);

        y = scaleCardY + scaleCardH + 6;
        finalizeScrollBounds(y);
    }

    // -------------------------------------------------------------------------
    // Tab 2: Emote (Fixed controls + search + scrollable list)
    // -------------------------------------------------------------------------

    private int getEmoteSearchY() {
        return contentTop + 56 + 5 + 23 + 23;
    }

    private void buildEmoteContent(boolean rebuildHeader) {
        int totalW = panelW - INNER_PAD * 2;
        int cardH = 56;
        int loopY = contentTop + cardH + 5;
        int syncY = loopY + 23;
        int searchY = getEmoteSearchY();
        int catY = searchY + 23;
        int listTop = catY + 22;

        scrollTop = listTop;
        scrollBottom = footerY - 6;

        if (rebuildHeader) {
            for (AbstractWidget w : emoteHeaderWidgets) {
                removeWidget(w);
            }
            emoteHeaderWidgets.clear();

            // Play / Stop buttons inside Active Emote Card
            int btnY = contentTop + 31;
            int btnGap = 5;
            int btnW = (totalW - 16 - btnGap) / 2;

            StudioButton playBtn = new StudioButton(
                    innerX + 8, btnY, btnW, 19,
                    Component.translatable("screen.gmodmodels.figure_editor.emote.play"),
                    ButtonTone.TEAL,
                    false,
                    this::replayCurrentEmote
            );
            playBtn.active = !workingEmoteId.isEmpty() || !lastSelectedEmoteId.isEmpty();
            addEmoteHeaderWidget(playBtn);

            StudioButton stopBtn = new StudioButton(
                    innerX + 8 + btnW + btnGap, btnY, totalW - 16 - btnW - btnGap, 19,
                    Component.translatable("screen.gmodmodels.figure_editor.emote.stop"),
                    ButtonTone.DANGER,
                    false,
                    this::stopCurrentEmote
            );
            stopBtn.active = !workingEmoteId.isEmpty();
            addEmoteHeaderWidget(stopBtn);

            // Prominent Loop Toggle
            Component loopLabel = Component.translatable(workingEmoteLoop
                    ? "screen.gmodmodels.figure_editor.emote.loop_on"
                    : "screen.gmodmodels.figure_editor.emote.loop_off");
            StudioButton loopBtn = new StudioButton(
                    innerX, loopY, totalW, 20,
                    loopLabel,
                    workingEmoteLoop ? ButtonTone.TEAL : ButtonTone.AMBER,
                    workingEmoteLoop,
                    () -> {
                        workingEmoteLoop = !workingEmoteLoop;
                        if (workingSyncAllEmotes) {
                            sendSyncAllEmotes(false);
                        } else {
                            sendImmediateUpdate(false, false, (byte) 0);
                        }
                        rebuildModeContent(true);
                    }
            );
            addEmoteHeaderWidget(loopBtn);

            // Sync-All Checkbox Row ("Todos los modelos a la par")
            int loadedCount = countLoadedFigures();
            addEmoteHeaderWidget(new StudioCheckbox(
                    innerX, syncY, totalW, 20,
                    Component.translatable("screen.gmodmodels.figure_editor.emote.sync_all"),
                    workingSyncAllEmotes,
                    loadedCount,
                    () -> {
                        workingSyncAllEmotes = !workingSyncAllEmotes;
                        if (workingSyncAllEmotes && !workingEmoteId.isEmpty()) {
                            sendSyncAllEmotes(true);
                        }
                        rebuildModeContent(true);
                    }
            ));

            // Search EditBox (create once or preserve existing text/focus cleanly)
            if (emoteSearchBox == null) {
                emoteSearchBox = new EditBox(
                        this.font,
                        innerX + 6,
                        searchY + 6,
                        totalW - 12,
                        12,
                        Component.translatable("screen.gmodmodels.figure_editor.emote.search_hint")
                );
                emoteSearchBox.setBordered(false);
                emoteSearchBox.setMaxLength(64);
                emoteSearchBox.setTextColor(TEXT_PRIMARY);
                emoteSearchBox.setTextColorUneditable(TEXT_DIM);
                emoteSearchBox.setHint(Component.translatable("screen.gmodmodels.figure_editor.emote.search_hint"));
                emoteSearchBox.setValue(emoteSearchQuery);
                emoteSearchBox.setResponder(text -> {
                    String next = text != null ? text : "";
                    if (!next.equals(emoteSearchQuery)) {
                        emoteSearchQuery = next;
                        scrollOffset = 0;
                        rebuildEmoteListOnly();
                    }
                });
                addRenderableWidget(emoteSearchBox);
            } else {
                emoteSearchBox.setPosition(innerX + 6, searchY + 6);
                emoteSearchBox.setWidth(totalW - 12);
            }

            // Category filter chips row (with < / > paging if many categories)
            buildEmoteCategoryRow(innerX, catY, totalW);
        }

        rebuildEmoteListOnly();
    }

    private void buildEmoteCategoryRow(int x, int y, int totalW) {
        List<String> labels = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        labels.add(Component.translatable("screen.gmodmodels.figure_editor.emote.cat_all").getString());
        keys.add("");
        for (String cat : emoteCategories) {
            String normalized = (cat == null || cat.isBlank()) ? null : cat;
            labels.add(normalized == null
                    ? Component.translatable("gui.gmodmodels.emote.category.all").getString()
                    : GuiText.emoteCategory(normalized).getString());
            keys.add(normalized == null ? "" : normalized);
        }

        // Measure widths
        int chipGap = 3;
        int totalNeeded = 0;
        int[] widths = new int[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            int w = Math.min(84, Math.max(32, this.font.width(labels.get(i)) + 12));
            widths[i] = w;
            totalNeeded += w + (i > 0 ? chipGap : 0);
        }

        boolean needsPaging = totalNeeded > totalW;
        int arrowW = needsPaging ? 16 : 0;
        int availW = totalW - (needsPaging ? (arrowW * 2 + 6) : 0);

        categoryPageOffset = Mth.clamp(categoryPageOffset, 0, Math.max(0, labels.size() - 1));

        if (needsPaging) {
            StudioButton prev = new StudioButton(x, y, arrowW, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.left"),
                    ButtonTone.NEUTRAL, false, () -> {
                categoryPageOffset = Math.max(0, categoryPageOffset - 1);
                rebuildModeContent(true);
            });
            prev.active = categoryPageOffset > 0;
            addEmoteHeaderWidget(prev);
        }

        int cx = x + (needsPaging ? arrowW + 3 : 0);
        int endX = cx + availW;
        int lastShown = categoryPageOffset;
        for (int i = categoryPageOffset; i < labels.size(); i++) {
            int cw = widths[i];
            if (cx + cw > endX && i > categoryPageOffset) {
                break;
            }
            int clampedW = Math.min(cw, endX - cx);
            String key = keys.get(i);
            String label = truncate(labels.get(i), clampedW - 6);
            boolean active = key.equalsIgnoreCase(selectedEmoteCategory);
            StudioButton chip = new StudioButton(cx, y, clampedW, 18, Component.literal(label),
                    ButtonTone.AMBER, active, () -> {
                selectedEmoteCategory = key;
                scrollOffset = 0;
                rebuildModeContent(true);
            });
            addEmoteHeaderWidget(chip);
            cx += clampedW + chipGap;
            lastShown = i;
        }

        if (needsPaging) {
            StudioButton next = new StudioButton(x + totalW - arrowW, y, arrowW, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.right"),
                    ButtonTone.NEUTRAL, false, () -> {
                categoryPageOffset = Math.min(labels.size() - 1, categoryPageOffset + 1);
                rebuildModeContent(true);
            });
            next.active = lastShown < labels.size() - 1;
            addEmoteHeaderWidget(next);
        }
    }

    private void rebuildEmoteListOnly() {
        scrollItems.clear();
        scrollDecorations.clear();
        draggingScrollWidget = null;

        List<EmoteDefinition> filtered = FigureEditorState.filterEmotes(allEmotes, selectedEmoteCategory, emoteSearchQuery);
        if (filtered.isEmpty()) {
            String key = allEmotes.isEmpty()
                    ? "screen.gmodmodels.figure_editor.emote.empty_catalog"
                    : "screen.gmodmodels.figure_editor.emote.empty_search";
            addScrollDecoration(16, 36, (g, x, py, w) -> {
                drawCard(g, x, py, w, 34, false);
                g.drawCenteredString(this.font, Component.translatable(key), x + w / 2, py + 13, TEXT_DIM);
            });
            finalizeScrollBounds(56);
            return;
        }

        int y = 0;
        int rowH = 22;
        int rowGap = 3;
        boolean showCategoryBadge = selectedEmoteCategory.isEmpty();
        for (EmoteDefinition emote : filtered) {
            boolean active = !workingEmoteId.isEmpty() && workingEmoteId.equalsIgnoreCase(emote.id());
            addScrollWidget(new EmoteRowButton(
                    innerX, y, innerW, rowH,
                    emote,
                    showCategoryBadge,
                    active,
                    () -> selectAndPlayEmote(emote)
            ), y);
            y += rowH + rowGap;
        }
        finalizeScrollBounds(y + 4);
    }

    private void selectAndPlayEmote(EmoteDefinition emote) {
        workingEmoteId = emote.id();
        lastSelectedEmoteId = emote.id();
        if (workingSyncAllEmotes) {
            sendSyncAllEmotes(true);
        } else {
            sendImmediateUpdate(false, true, (byte) 0);
        }
        rebuildModeContent(true);
    }

    private void replayCurrentEmote() {
        String idToPlay = !workingEmoteId.isEmpty() ? workingEmoteId : lastSelectedEmoteId;
        if (idToPlay.isEmpty()) {
            return;
        }
        workingEmoteId = idToPlay;
        if (workingSyncAllEmotes) {
            sendSyncAllEmotes(true);
        } else {
            sendImmediateUpdate(false, true, (byte) 0);
        }
        rebuildModeContent(true);
    }

    private void stopCurrentEmote() {
        if (workingEmoteId.isEmpty()) {
            return;
        }
        workingEmoteId = "";
        if (workingSyncAllEmotes) {
            sendSyncAllEmotes(false);
        } else {
            sendImmediateUpdate(false, false, (byte) 0);
        }
        rebuildModeContent(true);
    }

    private void addEmoteHeaderWidget(AbstractWidget widget) {
        emoteHeaderWidgets.add(widget);
        addRenderableWidget(widget);
    }

    // -------------------------------------------------------------------------
    // Tab 3: Advanced (Power-user scrollable inspector)
    // -------------------------------------------------------------------------

    private void buildAdvancedContent() {
        int cardPad = 8;
        int rx = innerX + cardPad;
        int rw = innerW - cardPad * 2;
        int y = 2;

        // 1. Position & Behavior Card
        int posCardY = y;
        int posCardH = cardPad + 16 + 22 + 22 + 22 + 22 + 22 + 22 + cardPad;
        addScrollDecoration(posCardY, posCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, posCardH, false);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.position"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);
        });

        int cy = posCardY + cardPad + 16;

        // Precise scale slider (0.10x .. 5.00x)
        String scaleLabel = Component.translatable("screen.gmodmodels.figure_editor.scale").getString();
        addScrollWidget(new StudioSlider(
                rx, cy, rw, 19,
                scaleLabel,
                FigureEditorState.scaleToSlider(workingConfig.scale()),
                ACCENT_AMBER,
                val -> String.format(Locale.ROOT, "%.2fx", FigureEditorState.sliderToScale(val, 0.01f)),
                val -> {
                    workingConfig = workingConfig.withScale(FigureEditorState.sliderToScale(val, 0.01f));
                    queueThrottledUpdate(false);
                    updateUndoButtonState();
                }
        ), cy);
        cy += 22;

        // World Yaw slider (-180..180)
        String yawLabel = Component.translatable("screen.gmodmodels.figure_editor.world_yaw").getString();
        addScrollWidget(new StudioSlider(
                rx, cy, rw, 19,
                yawLabel,
                FigureEditorState.yawToSlider(workingYaw),
                ACCENT_AMBER,
                val -> String.format(Locale.ROOT, "%.0f\u00B0", FigureEditorState.sliderToYaw(val)),
                val -> {
                    workingYaw = FigureEditorState.sliderToYaw(val);
                    queueThrottledUpdate(true);
                    updateUndoButtonState();
                }
        ), cy);
        cy += 22;

        // Quick Yaw buttons: -45°, +45°, Face Me
        int qGap = 4;
        int turnW = 46;
        int faceW = rw - turnW * 2 - qGap * 2;
        addScrollWidget(new StudioButton(rx, cy, turnW, 19, Component.literal("-45\u00B0"),
                ButtonTone.NEUTRAL, false, () -> {
            workingYaw = FigureEditorState.wrapDegrees(workingYaw - 45.0f);
            sendImmediateUpdate(true, false, (byte) 0);
            rebuildModeContent(false);
        }), cy);
        addScrollWidget(new StudioButton(rx + turnW + qGap, cy, turnW, 19, Component.literal("+45\u00B0"),
                ButtonTone.NEUTRAL, false, () -> {
            workingYaw = FigureEditorState.wrapDegrees(workingYaw + 45.0f);
            sendImmediateUpdate(true, false, (byte) 0);
            rebuildModeContent(false);
        }), cy);
        addScrollWidget(new StudioButton(rx + (turnW + qGap) * 2, cy, faceW, 19,
                Component.translatable("screen.gmodmodels.figure_editor.face_me"),
                ButtonTone.AMBER, false, () -> {
            GModFigureEntity entity = resolveEntity();
            Player player = Minecraft.getInstance().player;
            if (entity != null && player != null) {
                workingYaw = GModFigureEntity.computeYawFacingPlayer(entity.getX(), entity.getZ(), player);
                sendImmediateUpdate(true, false, (byte) 0);
                rebuildModeContent(false);
            }
        }), cy);
        cy += 22;

        // Model Yaw Offset slider + 0° reset button
        int resetW = 28;
        String offsetLabel = Component.translatable("screen.gmodmodels.figure_editor.model_yaw_offset").getString();
        addScrollWidget(new StudioSlider(
                rx, cy, rw - resetW - 4, 19,
                offsetLabel,
                FigureEditorState.yawToSlider(workingConfig.yawOffsetDeg()),
                ACCENT_AMBER,
                val -> String.format(Locale.ROOT, "%.0f\u00B0", FigureEditorState.sliderToYaw(val)),
                val -> {
                    workingConfig = workingConfig.withYawOffsetDeg(FigureEditorState.sliderToYaw(val));
                    queueThrottledUpdate(false);
                    updateUndoButtonState();
                }
        ), cy);
        addScrollWidget(new StudioButton(rx + rw - resetW, cy, resetW, 19, Component.literal("0\u00B0"),
                ButtonTone.NEUTRAL, false, () -> {
            workingConfig = workingConfig.withYawOffsetDeg(0.0f);
            sendImmediateUpdate(false, false, (byte) 0);
            rebuildModeContent(false);
        }), cy);
        cy += 22;

        // Look at player toggle (full width)
        addScrollWidget(new StudioButton(
                rx, cy, rw, 19,
                toggleLabel("screen.gmodmodels.figure_editor.look_at_player", workingConfig.lookAtPlayer()),
                ButtonTone.TEAL,
                workingConfig.lookAtPlayer(),
                () -> {
                    workingConfig = workingConfig.withLookAtPlayer(!workingConfig.lookAtPlayer());
                    sendImmediateUpdate(false, false, (byte) 0);
                    rebuildModeContent(false);
                }
        ), cy);
        cy += 22;

        // Freeze + Physics toggles (side by side)
        int halfW = (rw - 4) / 2;
        addScrollWidget(new StudioButton(
                rx, cy, halfW, 19,
                toggleLabel("screen.gmodmodels.figure_editor.freeze", workingConfig.frozen()),
                ButtonTone.TEAL,
                workingConfig.frozen(),
                () -> {
                    boolean nextFrozen = !workingConfig.frozen();
                    workingConfig = workingConfig.withFrozen(nextFrozen);
                    if (nextFrozen) {
                        workingPhysicsActive = false;
                    }
                    sendImmediateUpdate(false, false, (byte) 0);
                    rebuildModeContent(false);
                }
        ), cy);
        addScrollWidget(new StudioButton(
                rx + halfW + 4, cy, rw - halfW - 4, 19,
                toggleLabel("screen.gmodmodels.figure_editor.physics", workingPhysicsActive),
                ButtonTone.TEAL,
                workingPhysicsActive,
                () -> {
                    workingPhysicsActive = !workingPhysicsActive;
                    if (workingPhysicsActive && workingConfig.frozen()) {
                        workingConfig = workingConfig.withFrozen(false);
                    }
                    sendImmediateUpdate(false, false, (byte) 0);
                    rebuildModeContent(false);
                }
        ), cy);

        y = posCardY + posCardH + 8;

        // 2. Exact RGB Color Card
        int rgbCardY = y;
        int rgbCardH = cardPad + 16 + 18 + 21 + 21 + 19 + cardPad;
        addScrollDecoration(rgbCardY, rgbCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, rgbCardH, false);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.rgb"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);

            int rgb = workingConfig.playerColorRgb();
            int barX = x + cardPad;
            int barY = py + cardPad + 16;
            int barW = w - cardPad * 2;
            g.fill(barX, barY, barX + barW, barY + 14, 0xFF000000 | rgb);
            drawBorder(g, barX, barY, barW, 14, BORDER_SUBTLE);
            String hex = FigureEditorState.formatHexRgb(rgb);
            int hexColor = FigureEditorState.isLightColor(rgb) ? 0xFF141318 : 0xFFF6F4F0;
            g.drawCenteredString(this.font, hex, barX + barW / 2, barY + 3, hexColor);
        });

        int rgbY = rgbCardY + cardPad + 16 + 18;
        int rgb = workingConfig.playerColorRgb();
        addScrollWidget(new StudioSlider(
                rx, rgbY, rw, 18,
                Component.translatable("screen.gmodmodels.figure_editor.color.red").getString(),
                FigureEditorState.redOf(rgb) / 255.0,
                0xFFEF5350,
                val -> String.valueOf(Mth.clamp((int) Math.round(val * 255.0), 0, 255)),
                val -> {
                    int nr = Mth.clamp((int) Math.round(val * 255.0), 0, 255);
                    workingConfig = workingConfig.withPlayerColorRgb(FigureEditorState.withRed(workingConfig.playerColorRgb(), nr));
                    queueThrottledUpdate(false);
                    updateUndoButtonState();
                }
        ), rgbY);
        rgbY += 21;

        addScrollWidget(new StudioSlider(
                rx, rgbY, rw, 18,
                Component.translatable("screen.gmodmodels.figure_editor.color.green").getString(),
                FigureEditorState.greenOf(rgb) / 255.0,
                0xFF34D399,
                val -> String.valueOf(Mth.clamp((int) Math.round(val * 255.0), 0, 255)),
                val -> {
                    int ng = Mth.clamp((int) Math.round(val * 255.0), 0, 255);
                    workingConfig = workingConfig.withPlayerColorRgb(FigureEditorState.withGreen(workingConfig.playerColorRgb(), ng));
                    queueThrottledUpdate(false);
                    updateUndoButtonState();
                }
        ), rgbY);
        rgbY += 21;

        addScrollWidget(new StudioSlider(
                rx, rgbY, rw, 18,
                Component.translatable("screen.gmodmodels.figure_editor.color.blue").getString(),
                FigureEditorState.blueOf(rgb) / 255.0,
                0xFF3B9AE1,
                val -> String.valueOf(Mth.clamp((int) Math.round(val * 255.0), 0, 255)),
                val -> {
                    int nb = Mth.clamp((int) Math.round(val * 255.0), 0, 255);
                    workingConfig = workingConfig.withPlayerColorRgb(FigureEditorState.withBlue(workingConfig.playerColorRgb(), nb));
                    queueThrottledUpdate(false);
                    updateUndoButtonState();
                }
        ), rgbY);

        y = rgbCardY + rgbCardH + 8;

        // 3. Animation & Emote Advanced Card
        List<SourceSequence> sequences = loadedModel != null ? loadedModel.sequences() : List.of();
        int animCardY = y;
        int animCardH = cardPad + 16 + 22 + 32 + (sequences.isEmpty() ? 18 : 34) + cardPad;
        addScrollDecoration(animCardY, animCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, animCardH, false);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.animation"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);
        });

        int ay = animCardY + cardPad + 16;
        // Emote speed slider (0.25x..2.50x) + 1.0x reset
        String speedLabel = Component.translatable("screen.gmodmodels.figure_editor.emote_speed").getString();
        addScrollWidget(new StudioSlider(
                rx, ay, rw - 32, 19,
                speedLabel,
                FigureEditorState.emoteSpeedToSlider(workingEmoteSpeed),
                ACCENT_TEAL,
                val -> String.format(Locale.ROOT, "%.2fx", FigureEditorState.sliderToEmoteSpeed(val)),
                val -> {
                    workingEmoteSpeed = FigureEditorState.sliderToEmoteSpeed(val);
                    queueThrottledUpdate(false, true);
                    updateUndoButtonState();
                }
        ), ay);
        addScrollWidget(new StudioButton(rx + rw - 28, ay, 28, 19, Component.literal("1\u00D7"),
                ButtonTone.NEUTRAL, false, () -> {
            workingEmoteSpeed = FigureEditorState.DEFAULT_EMOTE_SPEED;
            if (workingSyncAllEmotes) {
                sendSyncAllEmotes(false);
            } else {
                sendImmediateUpdate(false, false, (byte) 0);
            }
            rebuildModeContent(false);
        }), ay);
        ay += 22;

        // Pose mode stepper (AUTO, IDLE, T_POSE, SEQUENCE)
        int poseRowY = ay;
        addScrollDecoration(poseRowY, 30, (g, x, py, w) -> {
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.pose_mode"),
                    x + cardPad, py + 1, TEXT_SECONDARY, false);
            int midX = x + cardPad + 23;
            int midW = w - cardPad * 2 - 46;
            int boxY = py + 11;
            g.fill(midX, boxY, midX + midW, boxY + 18, BG_INSET);
            drawBorder(g, midX, boxY, midW, 18, BORDER_CARD);
            String poseDisplay = Component.translatable(
                    "gui.gmodmodels.pose_mode." + workingConfig.poseMode().toLowerCase(Locale.ROOT)).getString();
            g.drawCenteredString(this.font, poseDisplay, midX + midW / 2, boxY + 5, TEXT_PRIMARY);
        });
        addScrollWidget(new StudioButton(rx, poseRowY + 11, 20, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.left"),
                ButtonTone.NEUTRAL, false, () -> {
            String nextMode = FigureEditorState.stepPoseMode(workingConfig.poseMode(), -1);
            workingConfig = workingConfig.withPoseMode(nextMode);
            sendImmediateUpdate(false, false, (byte) 0);
            updateUndoButtonState();
        }), poseRowY + 11);
        addScrollWidget(new StudioButton(rx + rw - 20, poseRowY + 11, 20, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.right"),
                ButtonTone.NEUTRAL, false, () -> {
            String nextMode = FigureEditorState.stepPoseMode(workingConfig.poseMode(), 1);
            workingConfig = workingConfig.withPoseMode(nextMode);
            sendImmediateUpdate(false, false, (byte) 0);
            updateUndoButtonState();
        }), poseRowY + 11);
        ay += 32;

        // MDL Sequence stepper
        if (!sequences.isEmpty()) {
            int seqRowY = ay;
            addScrollDecoration(seqRowY, 32, (g, x, py, w) -> {
                int idx = findCurrentSequenceIndex(sequences);
                String counter = (idx >= 0 ? (idx + 1) : 1) + "/" + sequences.size();
                int cw = this.font.width(counter);
                g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.sequence"),
                        x + cardPad, py + 1, TEXT_SECONDARY, false);
                g.drawString(this.font, counter, x + w - cardPad - cw, py + 1, TEXT_DIM, false);

                int midX = x + cardPad + 23;
                int midW = w - cardPad * 2 - 46;
                int boxY = py + 12;
                g.fill(midX, boxY, midX + midW, boxY + 18, BG_INSET);
                drawBorder(g, midX, boxY, midW, 18, BORDER_CARD);
                String shownName = idx >= 0 ? sequences.get(idx).name() : sequences.get(0).name();
                boolean seqActive = "SEQUENCE".equalsIgnoreCase(workingConfig.poseMode());
                g.drawCenteredString(this.font, truncate(shownName, midW - 8), midX + midW / 2, boxY + 5,
                        seqActive ? ACCENT_AMBER : TEXT_SECONDARY);
            });
            addScrollWidget(new StudioButton(rx, seqRowY + 12, 20, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.left"),
                    ButtonTone.NEUTRAL, false, () -> stepSequence(sequences, -1)), seqRowY + 12);
            addScrollWidget(new StudioButton(rx + rw - 20, seqRowY + 12, 20, 18, Component.translatable("screen.gmodmodels.figure_editor.skin.selector.right"),
                    ButtonTone.NEUTRAL, false, () -> stepSequence(sequences, 1)), seqRowY + 12);
        } else {
            int emptySeqY = ay;
            addScrollDecoration(emptySeqY, 16, (g, x, py, w) ->
                    g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.sequence.none"),
                            x + cardPad, py + 3, TEXT_DIM, false));
        }

        y = animCardY + animCardH + 8;

        // 4. Facial Expressions (Flexes) Card
        List<String> flexNames = loadedModel != null ? loadedModel.flexNames() : List.of();
        int flexCardY = y;
        int flexBodyH = flexNames.isEmpty() ? 18 : (flexNames.size() * 21);
        int flexCardH = cardPad + 20 + flexBodyH + cardPad;
        addScrollDecoration(flexCardY, flexCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, flexCardH, false);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.flexes"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);
        });

        if (!flexNames.isEmpty()) {
            int resetFlexW = 68;
            addScrollWidget(new StudioButton(
                    rx + rw - resetFlexW, flexCardY + 4, resetFlexW, 16,
                    Component.translatable("screen.gmodmodels.figure_editor.flexes.reset"),
                    ButtonTone.NEUTRAL, false, () -> {
                workingConfig = FigureEditorState.clearFlexWeights(workingConfig);
                sendImmediateUpdate(false, false, (byte) 0);
                rebuildModeContent(false);
            }), flexCardY + 4);

            int fy = flexCardY + cardPad + 20;
            for (String flexName : flexNames) {
                float curVal = workingConfig.flexWeights().getOrDefault(flexName, 0.0f);
                String niceName = FigureEditorState.formatLabel(flexName);
                if (niceName.isEmpty()) {
                    niceName = flexName;
                }
                addScrollWidget(new StudioSlider(
                        rx, fy, rw, 18,
                        niceName,
                        Mth.clamp(curVal, 0.0f, 1.0f),
                        ACCENT_AMBER,
                        val -> String.format(Locale.ROOT, "%.2f", val),
                        val -> {
                            workingConfig = workingConfig.withFlexWeight(flexName, (float) val);
                            queueThrottledUpdate(false);
                            updateUndoButtonState();
                        }
                ), fy);
                fy += 21;
            }
        } else {
            int emptyFlexY = flexCardY + cardPad + 18;
            addScrollDecoration(emptyFlexY, 16, (g, x, py, w) ->
                    g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.flexes.none"),
                            x + cardPad, py + 2, TEXT_DIM, false));
        }

        y = flexCardY + flexCardH + 8;

        // 5. Actions Card (Ragdoll/Stand Up, Reset, 2-click Delete)
        int actCardY = y;
        int actCardH = cardPad + 16 + 22 + 22 + cardPad;
        addScrollDecoration(actCardY, actCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, actCardH, false);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.section.actions"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);
        });

        int actY = actCardY + cardPad + 16;
        Component ragdollLabel = !supportsRagdoll
                ? Component.translatable("screen.gmodmodels.figure_editor.action.ragdoll_unsupported")
                : Component.translatable(workingRagdolled
                        ? "screen.gmodmodels.figure_editor.action.stand_up"
                        : "screen.gmodmodels.figure_editor.action.ragdoll");
        ragdollButton = new StudioButton(
                rx, actY, halfW, 20,
                ragdollLabel,
                workingRagdolled ? ButtonTone.TEAL : ButtonTone.NEUTRAL,
                workingRagdolled,
                this::toggleRagdoll
        );
        ragdollButton.active = supportsRagdoll;
        addScrollWidget(ragdollButton, actY);

        addScrollWidget(new StudioButton(
                rx + halfW + 4, actY, rw - halfW - 4, 20,
                Component.translatable("screen.gmodmodels.figure_editor.action.reset"),
                ButtonTone.NEUTRAL,
                false,
                this::resetToCleanDefaults
        ), actY);

        int delY = actY + 23;
        boolean confirmingDelete = isDeleteConfirmActive();
        deleteButton = new StudioButton(
                rx, delY, rw, 20,
                Component.translatable(confirmingDelete
                        ? "screen.gmodmodels.figure_editor.action.delete_confirm"
                        : "screen.gmodmodels.figure_editor.action.delete"),
                ButtonTone.DANGER,
                confirmingDelete,
                this::handleDeleteClick
        );
        addScrollWidget(deleteButton, delY);

        y = actCardY + actCardH + 8;
        finalizeScrollBounds(y);
    }

    private int findCurrentSequenceIndex(List<SourceSequence> sequences) {
        String current = workingConfig.sequenceName();
        if (current != null && !current.isBlank()) {
            for (int i = 0; i < sequences.size(); i++) {
                if (sequences.get(i).name().equalsIgnoreCase(current)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private void stepSequence(List<SourceSequence> sequences, int delta) {
        if (sequences.isEmpty()) {
            return;
        }
        int cur = findCurrentSequenceIndex(sequences);
        int next = cur < 0
                ? (delta >= 0 ? 0 : sequences.size() - 1)
                : FigureEditorState.stepIndex(cur, delta, sequences.size());
        workingConfig = workingConfig.withPoseMode("SEQUENCE").withSequenceName(sequences.get(next).name());
        sendImmediateUpdate(false, false, (byte) 0);
        updateUndoButtonState();
    }

    private void toggleRagdoll() {
        if (!supportsRagdoll) {
            return;
        }
        boolean nextRagdoll = !workingRagdolled;
        workingRagdolled = nextRagdoll;
        if (nextRagdoll) {
            workingConfig = workingConfig.withFrozen(false);
            workingPhysicsActive = true;
        }
        sendImmediateUpdate(false, false, nextRagdoll ? (byte) 1 : (byte) -1);
        rebuildModeContent(false);
    }

    private void resetToCleanDefaults() {
        workingConfig = FigureEditorState.resetAppearanceKeepingModel(workingConfig);
        workingEmoteId = "";
        workingEmoteLoop = true;
        workingEmoteSpeed = FigureEditorState.DEFAULT_EMOTE_SPEED;
        workingPhysicsActive = false;
        byte ragdollAction = workingRagdolled ? (byte) -1 : (byte) 0;
        workingRagdolled = false;
        sendImmediateUpdate(false, false, ragdollAction);
        rebuildModeContent(true);
    }

    private void handleDeleteClick() {
        long now = System.currentTimeMillis();
        if (now < deleteConfirmUntilMs) {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                bridge.sendDeleteFigure(entityId);
            }
            pendingLiveSync = false;
            super.onClose();
            return;
        }
        deleteConfirmUntilMs = now + DELETE_CONFIRM_MS;
        refreshDeleteButtonVisual();
    }

    private boolean isDeleteConfirmActive() {
        return System.currentTimeMillis() < deleteConfirmUntilMs;
    }

    private void refreshDeleteButtonVisual() {
        if (deleteButton == null) {
            return;
        }
        boolean confirming = isDeleteConfirmActive();
        deleteButton.setMessage(Component.translatable(confirming
                ? "screen.gmodmodels.figure_editor.action.delete_confirm"
                : "screen.gmodmodels.figure_editor.action.delete"));
        deleteButton.setHighlighted(confirming);
    }

    private void duplicateCurrentFigure() {
        flushPendingSync();
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge != null) {
            bridge.sendDuplicateFigure(
                    entityId,
                    workingConfig,
                    workingYaw,
                    workingEmoteId,
                    workingEmoteLoop,
                    workingEmoteSpeed,
                    workingPhysicsActive,
                    workingRagdolled
            );
        }
        duplicateFeedbackUntilMs = System.currentTimeMillis() + DUPLICATE_FEEDBACK_MS;
        refreshDuplicateButtonVisual();
    }

    private boolean isDuplicateFeedbackActive() {
        return System.currentTimeMillis() < duplicateFeedbackUntilMs;
    }

    private void refreshDuplicateButtonVisual() {
        if (duplicateButton == null) {
            return;
        }
        boolean feedback = isDuplicateFeedbackActive();
        duplicateButton.setMessage(Component.translatable(feedback
                ? "screen.gmodmodels.figure_editor.duplicated"
                : "screen.gmodmodels.figure_editor.duplicate"));
        duplicateButton.setHighlighted(feedback);
    }

    private void undoAllChanges() {
        if (initialSnapshot == null) {
            return;
        }
        boolean restartEmote = !initialSnapshot.emoteId().isEmpty()
                && !initialSnapshot.emoteId().equalsIgnoreCase(workingEmoteId);
        byte ragdollAction = 0;
        if (initialSnapshot.ragdolled() != workingRagdolled) {
            ragdollAction = initialSnapshot.ragdolled() ? (byte) 1 : (byte) -1;
        }

        workingConfig = initialSnapshot.appearance();
        workingYaw = initialSnapshot.yaw();
        workingEmoteId = initialSnapshot.emoteId();
        workingEmoteLoop = initialSnapshot.emoteLoop();
        workingSyncAllEmotes = initialSyncAllEmotes;
        workingEmoteSpeed = initialSnapshot.emoteSpeed();
        workingPhysicsActive = initialSnapshot.physicsActive();
        workingRagdolled = initialSnapshot.ragdolled();
        deleteConfirmUntilMs = 0L;

        sendImmediateUpdate(true, restartEmote, ragdollAction);
        rebuildModeContent(true);
    }

    // -------------------------------------------------------------------------
    // Live Sync & Tick
    // -------------------------------------------------------------------------

    private void sendImmediateUpdate(boolean applyYaw, boolean restartEmote, byte ragdollAction) {
        pendingLiveSync = false;
        pendingApplyYaw = false;
        lastLiveSyncMs = System.currentTimeMillis();
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge != null) {
            bridge.sendConfigureFigure(
                    entityId,
                    workingConfig,
                    workingYaw,
                    applyYaw,
                    workingEmoteId,
                    workingEmoteLoop,
                    workingEmoteSpeed,
                    restartEmote,
                    workingPhysicsActive,
                    ragdollAction
            );
        }
    }

    private void sendSyncAllEmotes(boolean restartEmote) {
        pendingSyncAllEmotes = false;
        lastLiveSyncMs = System.currentTimeMillis();
        IGModClientBridge bridge = GModClientBridgeRegistry.get();
        if (bridge != null) {
            bridge.sendSyncAllFiguresEmote(
                    entityId,
                    workingEmoteId,
                    workingEmoteLoop,
                    workingEmoteSpeed,
                    restartEmote
            );
        }
    }

    private void queueThrottledUpdate(boolean applyYaw) {
        queueThrottledUpdate(applyYaw, false);
    }

    private void queueThrottledUpdate(boolean applyYaw, boolean syncAllEmote) {
        pendingApplyYaw = pendingApplyYaw || applyYaw;
        pendingSyncAllEmotes = pendingSyncAllEmotes || (syncAllEmote && workingSyncAllEmotes);
        long now = System.currentTimeMillis();
        if (now - lastLiveSyncMs >= SYNC_THROTTLE_MS) {
            pendingLiveSync = true;
            flushPendingSync();
        } else {
            pendingLiveSync = true;
        }
    }

    private void flushPendingSync() {
        boolean sendConfig = pendingLiveSync;
        boolean sendSyncAll = pendingSyncAllEmotes;
        if (!sendConfig && !sendSyncAll) {
            return;
        }
        if (sendConfig) {
            sendImmediateUpdate(pendingApplyYaw, false, (byte) 0);
        }
        if (sendSyncAll) {
            sendSyncAllEmotes(false);
        }
    }

    private void updateUndoButtonState() {
        if (undoButton == null || initialSnapshot == null) {
            return;
        }
        undoButton.active = FigureEditorState.isDirty(
                initialSnapshot,
                workingConfig,
                workingYaw,
                workingEmoteId,
                workingEmoteLoop,
                workingEmoteSpeed,
                workingPhysicsActive,
                workingRagdolled
        );
    }

    @Override
    public void tick() {
        super.tick();
        GModFigureEntity entity = resolveEntity();
        if (entity == null || entity.isRemoved()) {
            pendingLiveSync = false;
            super.onClose();
            return;
        }

        // Sync live ragdoll status in case ragdoll auto-recovers while inspector is open
        if (entity.isRagdolled() != workingRagdolled) {
            workingRagdolled = entity.isRagdolled();
            if (ragdollButton != null && supportsRagdoll) {
                ragdollButton.setMessage(Component.translatable(workingRagdolled
                        ? "screen.gmodmodels.figure_editor.action.stand_up"
                        : "screen.gmodmodels.figure_editor.action.ragdoll"));
                ragdollButton.setTone(workingRagdolled ? ButtonTone.TEAL : ButtonTone.NEUTRAL);
                ragdollButton.setHighlighted(workingRagdolled);
            }
            updateUndoButtonState();
        }

        if ((pendingLiveSync || pendingSyncAllEmotes) && System.currentTimeMillis() - lastLiveSyncMs >= SYNC_THROTTLE_MS) {
            flushPendingSync();
        }
        if (deleteConfirmUntilMs > 0L && System.currentTimeMillis() >= deleteConfirmUntilMs) {
            deleteConfirmUntilMs = 0L;
            refreshDeleteButtonVisual();
        }
        if (duplicateFeedbackUntilMs > 0L && System.currentTimeMillis() >= duplicateFeedbackUntilMs) {
            duplicateFeedbackUntilMs = 0L;
            refreshDuplicateButtonVisual();
        }
    }

    @Override
    public void onClose() {
        flushPendingSync();
        super.onClose();
    }

    // -------------------------------------------------------------------------
    // Rendering (Transparent left viewport + warm Studio right dock)
    // -------------------------------------------------------------------------

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Intentionally do NOT draw the full-screen dim/blur backdrop so the live spawned figure
        // remains completely unobstructed and sharp on the left side of the screen.

        // Subtle soft left drop-shadow beside the docked studio panel
        graphics.fill(panelX - 6, panelY + 4, panelX, panelY + panelH - 4, 0x26000000);
        graphics.fill(panelX - 2, panelY + 2, panelX, panelY + panelH - 2, 0x42000000);

        // Main right-docked panel surface
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, BG_PANEL);
        // Header surface
        graphics.fill(panelX, panelY, panelX + panelW, panelY + HEADER_H, BG_HEADER);
        // Warm amber top studio stripe (2px)
        graphics.fill(panelX, panelY, panelX + panelW, panelY + 2, ACCENT_AMBER);
        // Header divider
        graphics.fill(panelX + 1, panelY + HEADER_H, panelX + panelW - 1, panelY + HEADER_H + 1, BORDER_CARD);
        // Footer divider
        graphics.fill(panelX + 1, footerY, panelX + panelW - 1, footerY + 1, BORDER_SUBTLE);
        // Crisp 1px panel frame
        drawBorder(graphics, panelX, panelY, panelW, panelH, BORDER_SUBTLE);

        // Draw Emote fixed card & search frame BEFORE super.render() paints play/stop/search widgets
        if (activeMode == EditorMode.EMOTE) {
            renderEmoteFixedHeader(graphics);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        renderHeaderText(graphics);

        // Clipped scrollable body
        graphics.enableScissor(panelX + 1, scrollTop, panelX + panelW - 1, scrollBottom);
        for (ScrollDecoration dec : scrollDecorations) {
            int drawY = scrollTop + dec.contentY() - scrollOffset;
            if (drawY + dec.height() < scrollTop - 4 || drawY > scrollBottom + 4) {
                continue;
            }
            dec.painter().paint(graphics, innerX, drawY, innerW);
        }

        boolean mouseInViewport = !scrollbar.isDragging()
                && mouseX >= panelX && mouseX <= panelX + panelW
                && mouseY >= scrollTop && mouseY <= scrollBottom;
        int wMouseX = mouseInViewport ? mouseX : -1;
        int wMouseY = mouseInViewport ? mouseY : -1;

        for (ScrollItem item : scrollItems) {
            AbstractWidget widget = item.widget();
            int drawY = scrollTop + item.contentY() - scrollOffset;
            widget.setY(drawY);
            if (drawY + widget.getHeight() < scrollTop - 2 || drawY > scrollBottom + 2) {
                continue;
            }
            widget.render(graphics, wMouseX, wMouseY, partialTick);
        }
        graphics.disableScissor();

        renderScrollbar(graphics, mouseX, mouseY);
    }

    private void renderHeaderText(GuiGraphics graphics) {
        // Warm amber studio badge dot + title
        int titleX = innerX;
        int titleY = panelY + 9;
        graphics.fill(titleX, titleY + 1, titleX + 3, titleY + 9, ACCENT_AMBER);
        graphics.drawString(this.font, this.title, titleX + 7, titleY, ACCENT_AMBER, false);

        // Model short name + compact status pill (cleanly below the top-right close button)
        String modelTitle = (loadedModel == null
                && (workingConfig.modelId() == null || workingConfig.modelId().isBlank()))
                ? Component.translatable("screen.gmodmodels.figure_editor.model.default").getString()
                : FigureEditorState.shortModelTitle(loadedModel, workingConfig.modelId());
        String statusText = resolveHeaderStatus();
        int statusW = statusText.isEmpty() ? 0 : (this.font.width(statusText) + 10);
        int maxNameW = (panelW - INNER_PAD * 2) - statusW - (statusW > 0 ? 6 : 0);
        graphics.drawString(this.font, truncate(modelTitle, Math.max(40, maxNameW)),
                titleX, panelY + 27, TEXT_PRIMARY, false);

        if (!statusText.isEmpty()) {
            boolean emoteActive = !workingEmoteId.isEmpty();
            int chipX = panelX + panelW - INNER_PAD - statusW;
            int chipY = panelY + 25;
            graphics.fill(chipX, chipY, chipX + statusW, chipY + 13, emoteActive ? ACCENT_TEAL_FILL : 0x26FFFFFF);
            drawBorder(graphics, chipX, chipY, statusW, 13, emoteActive ? ACCENT_TEAL : BORDER_CARD);
            graphics.drawCenteredString(this.font, statusText, chipX + statusW / 2, chipY + 3,
                    emoteActive ? ACCENT_TEAL : TEXT_SECONDARY);
        }
    }

    private String resolveHeaderStatus() {
        if (!workingEmoteId.isEmpty()) {
            EmoteDefinition def = EmoteCatalog.getInstance().findById(workingEmoteId);
            String name = def != null ? def.displayName() : workingEmoteId;
            return truncate(name, 78);
        }
        int skins = FigureEditorState.getSkinCount(loadedModel);
        if (skins > 1) {
            return Component.translatable("screen.gmodmodels.figure_editor.status.skins", skins).getString();
        }
        return "";
    }

    private void renderEmoteFixedHeader(GuiGraphics graphics) {
        int totalW = panelW - INNER_PAD * 2;
        int cardY = contentTop;
        int cardH = 56;
        boolean hasActive = !workingEmoteId.isEmpty();

        drawCard(graphics, innerX, cardY, totalW, cardH, hasActive);
        if (hasActive) {
            graphics.fill(innerX, cardY + 1, innerX + 3, cardY + cardH - 1, ACCENT_TEAL);
        }

        graphics.drawString(this.font, Component.translatable("screen.gmodmodels.figure_editor.emote.active"),
                innerX + 8, cardY + 6, TEXT_DIM, false);

        String activeName;
        if (hasActive) {
            EmoteDefinition def = EmoteCatalog.getInstance().findById(workingEmoteId);
            activeName = def != null ? def.displayName() : workingEmoteId;
        } else {
            activeName = Component.translatable("screen.gmodmodels.figure_editor.emote.none").getString();
        }
        graphics.drawString(this.font, truncate(activeName, totalW - 18),
                innerX + 8, cardY + 17, hasActive ? ACCENT_TEAL : TEXT_SECONDARY, false);

        // Search box sleek studio container
        int searchY = getEmoteSearchY();
        boolean searchFocused = emoteSearchBox != null && emoteSearchBox.isFocused();
        graphics.fill(innerX, searchY, innerX + totalW, searchY + 20, BG_INSET);
        drawBorder(graphics, innerX, searchY, totalW, 20, searchFocused ? ACCENT_AMBER : BORDER_SUBTLE);
    }

    private void renderScrollbar(GuiGraphics graphics, int mouseX, int mouseY) {
        if (maxScroll <= 0) {
            return;
        }
        int viewH = Math.max(1, scrollBottom - scrollTop);
        int barX = panelX + panelW - INNER_PAD - SCROLLBAR_W + 2;
        int hitLeft = barX - 3;
        int hitRight = Math.min(panelX + panelW, barX + SCROLLBAR_W + 4);
        boolean hovered = VerticalScrollbar.isInHitbox(mouseX, mouseY, hitLeft, hitRight, scrollTop, scrollBottom);
        boolean active = scrollbar.isDragging();
        VerticalScrollbar.Thumb thumb = VerticalScrollbar.computeThumb(scrollTop, viewH, maxScroll, 20, scrollOffset);

        graphics.fill(barX, scrollTop, barX + SCROLLBAR_W, scrollBottom, (hovered || active) ? 0x38FFFFFF : 0x22FFFFFF);
        int thumbLeft = (hovered || active) ? barX - 1 : barX;
        int thumbColor = active ? 0xFFFFFFFF : (hovered ? 0xFFFFD07A : ACCENT_AMBER);
        graphics.fill(thumbLeft, thumb.y(), barX + SCROLLBAR_W, thumb.y() + thumb.height(), thumbColor);
    }

    // -------------------------------------------------------------------------
    // Input Routing (Mouse, Scroll, Keyboard)
    // -------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // Click inside search box focuses it cleanly
        if (emoteSearchBox != null && activeMode == EditorMode.EMOTE) {
            int searchY = getEmoteSearchY();
            int totalW = panelW - INNER_PAD * 2;
            boolean inSearch = mouseX >= innerX && mouseX <= innerX + totalW
                    && mouseY >= searchY && mouseY <= searchY + 20;
            if (inSearch) {
                setFocused(emoteSearchBox);
                emoteSearchBox.setFocused(true);
                emoteSearchBox.mouseClicked(mouseX, mouseY, button);
                return true;
            } else if (emoteSearchBox.isFocused()) {
                emoteSearchBox.setFocused(false);
            }
        }

        // Fixed widgets first (close, tabs, emote header buttons, footer)
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }

        // Draggable vertical scrollbar
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && maxScroll > 0) {
            int barX = panelX + panelW - INNER_PAD - SCROLLBAR_W + 2;
            int hitLeft = barX - 3;
            int hitRight = Math.min(panelX + panelW, barX + SCROLLBAR_W + 4);
            if (VerticalScrollbar.isInHitbox(mouseX, mouseY, hitLeft, hitRight, scrollTop, scrollBottom)) {
                int viewH = Math.max(1, scrollBottom - scrollTop);
                scrollOffset = scrollbar.beginDrag(mouseY, scrollTop, viewH, maxScroll, 20, scrollOffset);
                modeScrollOffsets.put(activeMode, scrollOffset);
                return true;
            }
        }

        // Scrollable viewport widgets
        if (mouseX >= panelX && mouseX <= panelX + panelW
                && mouseY >= scrollTop && mouseY <= scrollBottom) {
            for (ScrollItem item : scrollItems) {
                AbstractWidget widget = item.widget();
                int drawY = scrollTop + item.contentY() - scrollOffset;
                widget.setY(drawY);
                if (drawY + widget.getHeight() < scrollTop || drawY > scrollBottom) {
                    continue;
                }
                if (widget.mouseClicked(mouseX, mouseY, button)) {
                    draggingScrollWidget = widget;
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && scrollbar.isDragging()) {
            if (maxScroll > 0) {
                int viewH = Math.max(1, scrollBottom - scrollTop);
                scrollOffset = scrollbar.dragTo(mouseY, scrollTop, viewH, maxScroll, 20);
                modeScrollOffsets.put(activeMode, scrollOffset);
            }
            return true;
        }
        if (draggingScrollWidget != null) {
            return draggingScrollWidget.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && scrollbar.endDrag()) {
            return true;
        }
        if (draggingScrollWidget != null) {
            boolean handled = draggingScrollWidget.mouseReleased(mouseX, mouseY, button);
            draggingScrollWidget = null;
            flushPendingSync();
            return handled;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= panelX && mouseX <= panelX + panelW
                && mouseY >= panelY && mouseY <= panelY + panelH
                && maxScroll > 0) {
            scrollOffset = Mth.clamp(scrollOffset - (int) Math.round(scrollY * 22.0), 0, maxScroll);
            modeScrollOffsets.put(activeMode, scrollOffset);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (emoteSearchBox != null && activeMode == EditorMode.EMOTE && emoteSearchBox.isFocused()) {
            if (emoteSearchBox.keyPressed(keyCode, scanCode, modifiers)) {
                return true;
            }
            // Prevent inventory / mod hotkeys from closing or firing while typing in search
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
        if (emoteSearchBox != null && activeMode == EditorMode.EMOTE && emoteSearchBox.isFocused()) {
            return emoteSearchBox.charTyped(codePoint, modifiers);
        }
        return super.charTyped(codePoint, modifiers);
    }

    // -------------------------------------------------------------------------
    // Scroll & Visual Helpers
    // -------------------------------------------------------------------------

    private void addScrollWidget(AbstractWidget widget, int contentY) {
        scrollItems.add(new ScrollItem(widget, contentY));
    }

    private void addScrollDecoration(int contentY, int height, ScrollPainter painter) {
        scrollDecorations.add(new ScrollDecoration(contentY, height, painter));
    }

    private void finalizeScrollBounds(int totalContentHeight) {
        int viewH = Math.max(40, scrollBottom - scrollTop);
        maxScroll = Math.max(0, totalContentHeight - viewH);
        scrollOffset = Mth.clamp(scrollOffset, 0, maxScroll);
        modeScrollOffsets.put(activeMode, scrollOffset);
    }

    private @Nullable GModFigureEntity resolveEntity() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        Entity entity = mc.level.getEntity(entityId);
        return (entity instanceof GModFigureEntity figure) ? figure : null;
    }

    private int countLoadedFigures() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return 1;
        }
        int count = 0;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof GModFigureEntity fig && !fig.isRemoved()) {
                count++;
            }
        }
        return Math.max(1, count);
    }

    private Component toggleLabel(String labelKey, boolean enabled) {
        String label = Component.translatable(labelKey).getString();
        String state = Component.translatable(enabled
                ? "screen.gmodmodels.figure_editor.state.on"
                : "screen.gmodmodels.figure_editor.state.off").getString();
        return Component.literal(label + ": " + state);
    }

    private String truncate(String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 6) {
            return "";
        }
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "\u2026";
        int ellW = this.font.width(ellipsis);
        return this.font.plainSubstrByWidth(text, Math.max(0, maxWidth - ellW)) + ellipsis;
    }

    private void drawWrappedMuted(GuiGraphics g, Component text, int x, int y, int maxW) {
        var lines = this.font.split(text, Math.max(40, maxW));
        int ly = y;
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            g.drawString(this.font, lines.get(i), x, ly, TEXT_DIM, false);
            ly += 10;
        }
    }

    private static void drawCard(GuiGraphics g, int x, int y, int w, int h, boolean accentTeal) {
        g.fill(x, y, x + w, y + h, BG_CARD);
        drawBorder(g, x, y, w, h, accentTeal ? ACCENT_TEAL : BORDER_CARD);
    }

    private static void drawBorder(GuiGraphics g, int x, int y, int w, int h, int color) {
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y, x + 1, y + h, color);
        g.fill(x + w - 1, y, x + w, y + h, color);
    }

    // -------------------------------------------------------------------------
    // Custom Studio Widgets (Warm Charcoal / Amber / Teal look)
    // -------------------------------------------------------------------------

    private final class StudioCheckbox extends AbstractButton {
        private final boolean checked;
        private final int badgeCount;
        private final Runnable onToggle;

        StudioCheckbox(
                int x, int y, int w, int h,
                Component message,
                boolean checked,
                int badgeCount,
                Runnable onToggle
        ) {
            super(x, y, w, h, message);
            this.checked = checked;
            this.badgeCount = badgeCount;
            this.onToggle = onToggle;
        }

        @Override
        public void onPress() {
            onToggle.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            boolean hovered = this.active && this.isHovered();

            int bg = checked
                    ? (hovered ? ACCENT_TEAL_HOVER : ACCENT_TEAL_FILL)
                    : (hovered ? BG_BUTTON_HOVER : BG_INSET);
            int border = checked ? ACCENT_TEAL : (hovered ? BORDER_HOVER : BORDER_CARD);

            g.fill(x, y, x + w, y + h, bg);
            drawBorder(g, x, y, w, h, border);

            int boxSize = 12;
            int boxX = x + 5;
            int boxY = y + (h - boxSize) / 2;
            g.fill(boxX, boxY, boxX + boxSize, boxY + boxSize, checked ? ACCENT_TEAL : BG_PANEL);
            drawBorder(g, boxX, boxY, boxSize, boxSize, checked ? 0xFFFFFFFF : (hovered ? ACCENT_AMBER : BORDER_SUBTLE));
            if (checked) {
                g.drawCenteredString(FigureEditorScreen.this.font, "\u2713", boxX + boxSize / 2, boxY + 2, 0xFF121318);
            }

            Font f = FigureEditorScreen.this.font;
            String countTag = badgeCount > 1 ? ("\u00D7" + badgeCount) : "";
            int tagW = countTag.isEmpty() ? 0 : (f.width(countTag) + 8);
            int labelX = boxX + boxSize + 6;
            int maxLabelW = Math.max(24, w - (labelX - x) - tagW - 6);
            int textColor = checked ? TEXT_PRIMARY : (hovered ? TEXT_PRIMARY : TEXT_SECONDARY);
            g.drawString(f, truncate(getMessage().getString(), maxLabelW), labelX, y + (h - 8) / 2, textColor, false);

            if (!countTag.isEmpty()) {
                int tagX = x + w - f.width(countTag) - 6;
                g.drawString(f, countTag, tagX, y + (h - 8) / 2, checked ? ACCENT_TEAL : TEXT_DIM, false);
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class StudioButton extends AbstractButton {
        private ButtonTone tone;
        private boolean highlighted;
        private final Runnable onPressAction;

        StudioButton(
                int x, int y, int w, int h,
                Component message,
                ButtonTone tone,
                boolean highlighted,
                Runnable onPressAction
        ) {
            super(x, y, w, h, message);
            this.tone = tone;
            this.highlighted = highlighted;
            this.onPressAction = onPressAction;
        }

        void setHighlighted(boolean highlighted) {
            this.highlighted = highlighted;
        }

        void setTone(ButtonTone tone) {
            this.tone = tone;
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
                switch (tone) {
                    case AMBER -> {
                        bg = hovered ? ACCENT_AMBER_HOVER : ACCENT_AMBER_FILL;
                        border = ACCENT_AMBER;
                        textColor = TEXT_PRIMARY;
                    }
                    case TEAL -> {
                        bg = hovered ? ACCENT_TEAL_HOVER : ACCENT_TEAL_FILL;
                        border = ACCENT_TEAL;
                        textColor = TEXT_PRIMARY;
                    }
                    case DANGER -> {
                        bg = hovered ? ACCENT_DANGER_HOVER : ACCENT_DANGER_FILL;
                        border = ACCENT_DANGER;
                        textColor = TEXT_PRIMARY;
                    }
                    default -> {
                        bg = hovered ? BG_BUTTON_HOVER : BG_BUTTON;
                        border = BORDER_HOVER;
                        textColor = TEXT_PRIMARY;
                    }
                }
            } else {
                bg = hovered ? BG_BUTTON_HOVER : BG_BUTTON;
                border = switch (tone) {
                    case DANGER -> hovered ? ACCENT_DANGER : 0x55EF5350;
                    case TEAL -> hovered ? ACCENT_TEAL : BORDER_SUBTLE;
                    case AMBER -> hovered ? ACCENT_AMBER : BORDER_SUBTLE;
                    default -> hovered ? BORDER_HOVER : BORDER_SUBTLE;
                };
                textColor = (tone == ButtonTone.DANGER) ? 0xFFFFB4B2 : (hovered ? TEXT_PRIMARY : TEXT_SECONDARY);
            }

            g.fill(x, y, x + w, y + h, bg);
            drawBorder(g, x, y, w, h, border);
            if (highlighted && this.active && h >= 20) {
                int barColor = switch (tone) {
                    case AMBER -> ACCENT_AMBER;
                    case TEAL -> ACCENT_TEAL;
                    case DANGER -> ACCENT_DANGER;
                    default -> ACCENT_AMBER;
                };
                g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, barColor);
            }

            Font f = FigureEditorScreen.this.font;
            String label = truncate(getMessage().getString(), w - 6);
            g.drawCenteredString(f, label, x + w / 2, y + (h - 8) / 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class ColorSwatchButton extends AbstractButton {
        private final ColorPreset preset;
        private final Runnable onSelect;

        ColorSwatchButton(int x, int y, int w, int h, ColorPreset preset, Runnable onSelect) {
            super(x, y, w, h, Component.translatable(preset.translationKey()));
            this.preset = preset;
            this.onSelect = onSelect;
        }

        @Override
        public void onPress() {
            onSelect.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            boolean selected = (workingConfig.playerColorRgb() & 0x00FFFFFF) == preset.rgb();
            boolean hovered = isHovered();

            g.fill(x, y, x + w, y + h, 0xFF000000 | preset.rgb());

            if (selected) {
                drawBorder(g, x, y, w, h, 0xFFFFFFFF);
                drawBorder(g, x + 1, y + 1, w - 2, h - 2, 0xCC17161B);
                int checkColor = FigureEditorState.isLightColor(preset.rgb()) ? 0xFF17161B : 0xFFFFFFFF;
                g.drawCenteredString(FigureEditorScreen.this.font, "\u2713", x + w / 2, y + (h - 8) / 2, checkColor);
            } else if (hovered) {
                drawBorder(g, x, y, w, h, ACCENT_AMBER);
            } else {
                drawBorder(g, x, y, w, h, 0x44000000);
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class EmoteRowButton extends AbstractButton {
        private final EmoteDefinition emote;
        private final boolean showCategory;
        private final boolean activeEmote;
        private final Runnable onPlay;

        EmoteRowButton(
                int x, int y, int w, int h,
                EmoteDefinition emote,
                boolean showCategory,
                boolean activeEmote,
                Runnable onPlay
        ) {
            super(x, y, w, h, Component.literal(emote.displayName()));
            this.emote = emote;
            this.showCategory = showCategory;
            this.activeEmote = activeEmote;
            this.onPlay = onPlay;
        }

        @Override
        public void onPress() {
            onPlay.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            boolean hovered = isHovered();

            int bg = activeEmote
                    ? (hovered ? ACCENT_TEAL_HOVER : ACCENT_TEAL_FILL)
                    : (hovered ? BG_BUTTON_HOVER : BG_CARD);
            int border = activeEmote ? ACCENT_TEAL : (hovered ? BORDER_HOVER : BORDER_CARD);

            g.fill(x, y, x + w, y + h, bg);
            drawBorder(g, x, y, w, h, border);
            if (activeEmote) {
                g.fill(x, y + 1, x + 3, y + h - 1, ACCENT_TEAL);
            }

            Font f = FigureEditorScreen.this.font;
            String rightTag = activeEmote
                    ? Component.translatable("screen.gmodmodels.figure_editor.emote.right_tag.active").getString()
                    : (showCategory ? GuiText.emoteCategory(emote.category()).getString() : "");
            int rightW = rightTag.isEmpty() ? 0 : (f.width(rightTag) + 8);
            int nameX = x + (activeEmote ? 8 : 6);
            int maxNameW = Math.max(30, w - (nameX - x) - rightW - 4);
            g.drawString(f, truncate(emote.displayName(), maxNameW), nameX, y + (h - 8) / 2,
                    activeEmote ? TEXT_PRIMARY : (hovered ? TEXT_PRIMARY : TEXT_SECONDARY), false);

            if (!rightTag.isEmpty()) {
                int rx = x + w - f.width(rightTag) - 6;
                g.drawString(f, rightTag, rx, y + (h - 8) / 2, activeEmote ? ACCENT_TEAL : TEXT_DIM, false);
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class StudioSlider extends AbstractSliderButton {
        private final String label;
        private final int fillColor;
        private final DoubleFunction<String> formatter;
        private final DoubleConsumer onChanged;

        StudioSlider(
                int x, int y, int w, int h,
                String label,
                double initialValue,
                int fillColor,
                DoubleFunction<String> formatter,
                DoubleConsumer onChanged
        ) {
            super(x, y, w, h, Component.empty(), Mth.clamp(initialValue, 0.0, 1.0));
            this.label = label;
            this.fillColor = fillColor;
            this.formatter = formatter;
            this.onChanged = onChanged;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(label + ": " + formatter.apply(this.value)));
        }

        @Override
        protected void applyValue() {
            onChanged.accept(this.value);
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            boolean hovered = isHovered();

            g.fill(x, y, x + w, y + h, BG_INSET);
            int fillW = Math.max(0, Math.min(w - 2, (int) Math.round((w - 2) * this.value)));
            if (fillW > 0) {
                int softFill = (0x46 << 24) | (fillColor & 0x00FFFFFF);
                g.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, softFill);
                g.fill(x + 1, y + h - 2, x + 1 + fillW, y + h - 1, fillColor);
            }
            // Crisp thumb bar
            int thumbX = x + 1 + Math.max(0, Math.min(w - 5, (int) Math.round((w - 5) * this.value)));
            g.fill(thumbX, y + 2, thumbX + 3, y + h - 2, hovered ? 0xFFFFFFFF : fillColor);

            drawBorder(g, x, y, w, h, hovered ? BORDER_HOVER : BORDER_SUBTLE);

            Font f = FigureEditorScreen.this.font;
            String valText = formatter.apply(this.value);
            int valW = f.width(valText);
            int maxLabelW = Math.max(24, w - valW - 14);
            int textY = y + (h - 8) / 2;
            g.drawString(f, truncate(label, maxLabelW), x + 6, textY, TEXT_SECONDARY, false);
            g.drawString(f, valText, x + w - valW - 6, textY, TEXT_PRIMARY, false);
        }
    }
}
