package com.gmodmodels.client.gui;

import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.client.gui.NextbotEditorState.ConfigSnapshot;
import com.gmodmodels.common.entity.GModNextbotEntity;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotConfig;
import com.gmodmodels.common.nextbot.NextbotDefinition;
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
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

/**
 * Right-docked translucent Studio Inspector for live-configuring a spawned {@link GModNextbotEntity}.
 *
 * <p>Uses a warm charcoal + crimson/amber palette distinct from {@link FigureEditorScreen} while
 * leaving the left viewport unobstructed so the player watches the Nextbot update in real time.
 */
public class NextbotConfigScreen extends Screen implements ModLanguageManager.LanguageRefreshable {
    private static final int BG_PANEL = 0xEB181519;
    private static final int BG_HEADER = 0xF5211920;
    private static final int BG_CARD = 0xF0241D24;
    private static final int BG_INSET = 0xE0141015;
    private static final int BG_BUTTON = 0xE82D242D;
    private static final int BG_BUTTON_HOVER = 0xF23C2F3C;
    private static final int BG_BUTTON_DISABLED = 0x881D171E;

    private static final int ACCENT_CRIMSON = 0xFFEF4444;
    private static final int ACCENT_CRIMSON_FILL = 0x3DEF4444;
    private static final int ACCENT_CRIMSON_HOVER = 0x58EF4444;

    private static final int ACCENT_AMBER = 0xFFF59E0B;
    private static final int ACCENT_AMBER_FILL = 0x38F59E0B;
    private static final int ACCENT_AMBER_HOVER = 0x52F59E0B;

    private static final int ACCENT_EMERALD = 0xFF34D399;
    private static final int ACCENT_EMERALD_FILL = 0x3434D399;
    private static final int ACCENT_EMERALD_HOVER = 0x4E34D399;

    private static final int BORDER_SUBTLE = 0x38FFFFFF;
    private static final int BORDER_CARD = 0x26FFFFFF;
    private static final int BORDER_HOVER = 0x7CF59E0B;

    private static final int TEXT_PRIMARY = 0xFFF8F4F2;
    private static final int TEXT_SECONDARY = 0xFFC4B8BC;
    private static final int TEXT_DIM = 0xFF887A82;

    private static final int PANEL_MARGIN = 10;
    private static final int INNER_PAD = 10;
    private static final int HEADER_H = 44;
    private static final int FOOTER_H = 38;
    private static final int SCROLLBAR_W = 3;

    private static final long SYNC_THROTTLE_MS = 60L;
    private static final long DELETE_CONFIRM_MS = 4000L;

    private enum Tone {
        NEUTRAL,
        CRIMSON,
        AMBER,
        EMERALD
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
    private boolean initializedFromEntity = false;
    private @Nullable ConfigSnapshot initialSnapshot;
    private NextbotConfig workingConfig = NextbotConfig.DEFAULT;
    private List<NextbotDefinition> catalogNextbots = List.of();

    private boolean pendingLiveSync = false;
    private long lastLiveSyncMs = 0L;
    private long deleteConfirmUntilMs = 0L;

    private int panelX, panelY, panelW, panelH;
    private int innerX, innerW;
    private int scrollTop, scrollBottom, footerY;

    private int scrollOffset = 0;
    private int maxScroll = 0;
    private final VerticalScrollbar scrollbar = new VerticalScrollbar();

    private final List<ScrollItem> scrollItems = new ArrayList<>();
    private final List<ScrollDecoration> scrollDecorations = new ArrayList<>();
    private @Nullable AbstractWidget draggingScrollWidget;

    private @Nullable ActionButton undoButton;
    private @Nullable ActionButton resetButton;
    private @Nullable ActionButton deleteButton;

    public NextbotConfigScreen(int entityId) {
        super(Component.translatable("screen.gmodmodels.nextbot_config.title"));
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
        GModNextbotEntity entity = resolveEntity();
        if (entity == null || entity.isRemoved()) {
            super.onClose();
            return;
        }
        if (!initializedFromEntity) {
            NextbotConfig current = entity.getNextbotConfig();
            this.workingConfig = current != null ? current.sanitized() : NextbotConfig.DEFAULT;
            this.initialSnapshot = NextbotEditorState.captureSnapshot(this.workingConfig);
            this.initializedFromEntity = true;
        }
        this.catalogNextbots = NextbotCatalog.getInstance().listAll();

        computeLayout();
        buildFixedChrome();
        buildScrollableBody();
    }

    private void computeLayout() {
        panelW = Mth.clamp(Math.min(288, this.width - PANEL_MARGIN * 2), 224, 294);
        panelX = this.width - panelW - PANEL_MARGIN;
        panelY = PANEL_MARGIN;
        panelH = Math.max(200, this.height - PANEL_MARGIN * 2);

        innerX = panelX + INNER_PAD;
        innerW = panelW - INNER_PAD * 2 - SCROLLBAR_W - 2;
        scrollTop = panelY + HEADER_H + 6;
        footerY = panelY + panelH - FOOTER_H;
        scrollBottom = footerY - 6;
    }

    private void buildFixedChrome() {
        clearWidgets();

        // Top-right close X button (above subtitle/status row)
        addRenderableWidget(new ActionButton(
                panelX + panelW - 26,
                panelY + 6,
                16,
                16,
                Component.literal("\u00D7"),
                Tone.NEUTRAL,
                false,
                this::onClose
        ));

        // Sticky footer: Undo | Reset | Delete (2-click) | Done
        int totalW = panelW - INNER_PAD * 2;
        int gap = 4;
        int btnY = footerY + 8;
        int undoW = (totalW - gap * 3) * 23 / 100;
        int resetW = (totalW - gap * 3) * 23 / 100;
        int deleteW = (totalW - gap * 3) * 30 / 100;
        int doneW = totalW - gap * 3 - undoW - resetW - deleteW;

        int x = innerX;
        undoButton = addRenderableWidget(new ActionButton(
                x, btnY, undoW, 22,
                Component.translatable("screen.gmodmodels.nextbot_config.undo"),
                Tone.NEUTRAL, false,
                this::undoChanges
        ));
        x += undoW + gap;

        resetButton = addRenderableWidget(new ActionButton(
                x, btnY, resetW, 22,
                Component.translatable("screen.gmodmodels.nextbot_config.reset"),
                Tone.AMBER, false,
                this::resetToDefaults
        ));
        x += resetW + gap;

        deleteButton = addRenderableWidget(new ActionButton(
                x, btnY, deleteW, 22,
                Component.translatable("screen.gmodmodels.nextbot_config.delete"),
                Tone.CRIMSON, false,
                this::handleDeleteClick
        ));
        x += deleteW + gap;

        addRenderableWidget(new ActionButton(
                x, btnY, doneW, 22,
                Component.translatable("screen.gmodmodels.nextbot_config.done"),
                Tone.CRIMSON, true,
                this::onClose
        ));

        updateUndoState();
        refreshDeleteButtonVisual();
    }

    private void buildScrollableBody() {
        draggingScrollWidget = null;
        scrollItems.clear();
        scrollDecorations.clear();

        int cardPad = 8;
        int ctrlW = innerW - cardPad * 2;
        int ctrlX = innerX + cardPad;
        int y = 2;

        // 1. Nextbot Identity / Stepper Card
        int idCardY = y;
        int idCardH = 62;
        addScrollDecoration(idCardY, idCardH, (g, x, py, w) -> {
            drawCard(g, x, py, w, idCardH, ACCENT_CRIMSON);
            g.drawString(this.font, Component.translatable("screen.gmodmodels.nextbot_config.nextbot_id"),
                    x + cardPad, py + 7, ACCENT_AMBER, false);

            NextbotDefinition def = currentDefinition();
            String display = NextbotEditorState.displayNameFor(def, workingConfig.nextbotId());
            int nameBoxX = x + cardPad + 22;
            int nameBoxW = Math.max(40, w - cardPad * 2 - 44);
            int nameBoxY = py + 19;
            g.fill(nameBoxX, nameBoxY, nameBoxX + nameBoxW, nameBoxY + 20, BG_INSET);
            drawBorder(g, nameBoxX, nameBoxY, nameBoxW, 20, BORDER_CARD);
            g.drawCenteredString(this.font, truncate(display, nameBoxW - 8),
                    nameBoxX + nameBoxW / 2, nameBoxY + 6, TEXT_PRIMARY);

            // Metadata line
            String audioTag = NextbotEditorState.badgeAudioTag(def != null && def.hasChaseSound());
            int audioColor = (def != null && def.hasChaseSound()) ? ACCENT_EMERALD : TEXT_DIM;
            int metaY = py + 45;
            g.drawString(this.font, audioTag, x + cardPad, metaY, audioColor, false);
            int tagW = this.font.width(audioTag) + 6;
            String meta = def != null
                    ? NextbotEditorState.formatSpriteSummary(def)
                    : workingConfig.nextbotId();
            g.drawString(this.font, truncate(meta, w - cardPad * 2 - tagW),
                    x + cardPad + tagW, metaY, TEXT_SECONDARY, false);
        });

        boolean canStep = catalogNextbots.size() > 1;
        ActionButton prevBtn = new ActionButton(
                ctrlX, idCardY + 19, 19, 20,
                Component.literal("<"), Tone.AMBER, false,
                () -> stepSelectedNextbot(-1)
        );
        prevBtn.active = canStep;
        addScrollWidget(prevBtn, idCardY + 19);

        ActionButton nextBtn = new ActionButton(
                ctrlX + ctrlW - 19, idCardY + 19, 19, 20,
                Component.literal(">"), Tone.AMBER, false,
                () -> stepSelectedNextbot(1)
        );
        nextBtn.active = canStep;
        addScrollWidget(nextBtn, idCardY + 19);
        y = idCardY + idCardH + 8;

        // 2. Chase & Movement Card
        int moveCardY = y;
        int moveCardH = 104;
        addScrollDecoration(moveCardY, moveCardH, (g, x, py, w) ->
                drawCard(g, x, py, w, moveCardH, workingConfig.chaseEnabled() ? ACCENT_CRIMSON : BORDER_CARD));
        int ry = moveCardY + 6;
        addScrollWidget(new ToggleRowButton(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.chase"),
                Tone.CRIMSON,
                () -> workingConfig.chaseEnabled(),
                () -> {
                    workingConfig = withChase(!workingConfig.chaseEnabled());
                    sendImmediateUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new NextbotSlider(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.speed").getString(),
                NextbotEditorState.toNormalized(workingConfig.speed(), NextbotEditorState.MIN_SPEED, NextbotEditorState.MAX_SPEED),
                () -> workingConfig.chaseEnabled() ? ACCENT_CRIMSON : TEXT_DIM,
                n -> NextbotEditorState.formatSpeed(NextbotEditorState.fromNormalizedRounded(
                        n, NextbotEditorState.MIN_SPEED, NextbotEditorState.MAX_SPEED, 0.01f)),
                n -> {
                    float val = NextbotEditorState.fromNormalizedRounded(
                            n, NextbotEditorState.MIN_SPEED, NextbotEditorState.MAX_SPEED, 0.01f);
                    workingConfig = withSpeed(val);
                    queueThrottledUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new NextbotSlider(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.scale").getString(),
                NextbotEditorState.toNormalized(workingConfig.scale(), NextbotEditorState.MIN_SCALE, NextbotEditorState.MAX_SCALE),
                () -> ACCENT_AMBER,
                n -> NextbotEditorState.formatScale(NextbotEditorState.fromNormalizedRounded(
                        n, NextbotEditorState.MIN_SCALE, NextbotEditorState.MAX_SCALE, 0.05f)),
                n -> {
                    float val = NextbotEditorState.fromNormalizedRounded(
                            n, NextbotEditorState.MIN_SCALE, NextbotEditorState.MAX_SCALE, 0.05f);
                    workingConfig = withScale(val);
                    queueThrottledUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new NextbotSlider(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.chase_range").getString(),
                NextbotEditorState.toNormalized(workingConfig.chaseRange(), NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE),
                () -> workingConfig.chaseEnabled() ? ACCENT_CRIMSON : TEXT_DIM,
                n -> NextbotEditorState.formatChaseRange(NextbotEditorState.fromNormalizedRounded(
                        n, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE, 4.0f)),
                n -> {
                    float val = NextbotEditorState.fromNormalizedRounded(
                            n, NextbotEditorState.MIN_CHASE_RANGE, NextbotEditorState.MAX_CHASE_RANGE, 4.0f);
                    workingConfig = withChaseRange(val);
                    queueThrottledUpdate();
                }
        ), ry);
        y = moveCardY + moveCardH + 8;

        // 3. Combat & Jump Card
        int combatCardY = y;
        int combatCardH = 104;
        addScrollDecoration(combatCardY, combatCardH, (g, x, py, w) ->
                drawCard(g, x, py, w, combatCardH, workingConfig.attackEnabled() ? ACCENT_AMBER : BORDER_CARD));
        ry = combatCardY + 6;
        addScrollWidget(new ToggleRowButton(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.attack"),
                Tone.CRIMSON,
                () -> workingConfig.attackEnabled(),
                () -> {
                    workingConfig = withAttack(!workingConfig.attackEnabled());
                    sendImmediateUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new NextbotSlider(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.damage").getString(),
                NextbotEditorState.toNormalized(workingConfig.attackDamage(), NextbotEditorState.MIN_ATTACK_DAMAGE, NextbotEditorState.MAX_ATTACK_DAMAGE),
                () -> workingConfig.attackEnabled() ? ACCENT_CRIMSON : TEXT_DIM,
                n -> NextbotEditorState.formatDamage(NextbotEditorState.fromNormalizedRounded(
                        n, NextbotEditorState.MIN_ATTACK_DAMAGE, NextbotEditorState.MAX_ATTACK_DAMAGE, 1.0f)),
                n -> {
                    float val = NextbotEditorState.fromNormalizedRounded(
                            n, NextbotEditorState.MIN_ATTACK_DAMAGE, NextbotEditorState.MAX_ATTACK_DAMAGE, 1.0f);
                    workingConfig = withAttackDamage(val);
                    queueThrottledUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new ToggleRowButton(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.can_jump"),
                Tone.AMBER,
                () -> workingConfig.canJump(),
                () -> {
                    workingConfig = withCanJump(!workingConfig.canJump());
                    sendImmediateUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new NextbotSlider(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.jump_power").getString(),
                NextbotEditorState.toNormalized(workingConfig.jumpPower(), NextbotEditorState.MIN_JUMP_POWER, NextbotEditorState.MAX_JUMP_POWER),
                () -> workingConfig.canJump() ? ACCENT_AMBER : TEXT_DIM,
                n -> NextbotEditorState.formatJumpPower(NextbotEditorState.fromNormalizedRounded(
                        n, NextbotEditorState.MIN_JUMP_POWER, NextbotEditorState.MAX_JUMP_POWER, 0.01f)),
                n -> {
                    float val = NextbotEditorState.fromNormalizedRounded(
                            n, NextbotEditorState.MIN_JUMP_POWER, NextbotEditorState.MAX_JUMP_POWER, 0.01f);
                    workingConfig = withJumpPower(val);
                    queueThrottledUpdate();
                }
        ), ry);
        y = combatCardY + combatCardH + 8;

        // 4. Chase Music / Sound Card
        int soundCardY = y;
        int soundCardH = 80;
        addScrollDecoration(soundCardY, soundCardH, (g, x, py, w) ->
                drawCard(g, x, py, w, soundCardH, workingConfig.soundEnabled() ? ACCENT_EMERALD : BORDER_CARD));
        ry = soundCardY + 6;
        addScrollWidget(new ToggleRowButton(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.sound"),
                Tone.EMERALD,
                () -> workingConfig.soundEnabled(),
                () -> {
                    workingConfig = withSoundEnabled(!workingConfig.soundEnabled());
                    sendImmediateUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new NextbotSlider(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.sound_volume").getString(),
                NextbotEditorState.toNormalized(workingConfig.soundVolume(), NextbotEditorState.MIN_SOUND_VOLUME, NextbotEditorState.MAX_SOUND_VOLUME),
                () -> workingConfig.soundEnabled() ? ACCENT_EMERALD : TEXT_DIM,
                n -> NextbotEditorState.formatVolumePercent(NextbotEditorState.fromNormalizedRounded(
                        n, NextbotEditorState.MIN_SOUND_VOLUME, NextbotEditorState.MAX_SOUND_VOLUME, 0.05f)),
                n -> {
                    float val = NextbotEditorState.fromNormalizedRounded(
                            n, NextbotEditorState.MIN_SOUND_VOLUME, NextbotEditorState.MAX_SOUND_VOLUME, 0.05f);
                    workingConfig = withSoundVolume(val);
                    queueThrottledUpdate();
                }
        ), ry);
        ry += 24;

        addScrollWidget(new NextbotSlider(
                ctrlX, ry, ctrlW, 20,
                Component.translatable("screen.gmodmodels.nextbot_config.sound_range").getString(),
                NextbotEditorState.toNormalized(workingConfig.soundRange(), NextbotEditorState.MIN_SOUND_RANGE, NextbotEditorState.MAX_SOUND_RANGE),
                () -> workingConfig.soundEnabled() ? ACCENT_EMERALD : TEXT_DIM,
                n -> NextbotEditorState.formatBlocks(NextbotEditorState.fromNormalizedRounded(
                        n, NextbotEditorState.MIN_SOUND_RANGE, NextbotEditorState.MAX_SOUND_RANGE, 1.0f)),
                n -> {
                    float val = NextbotEditorState.fromNormalizedRounded(
                            n, NextbotEditorState.MIN_SOUND_RANGE, NextbotEditorState.MAX_SOUND_RANGE, 1.0f);
                    workingConfig = withSoundRange(val);
                    queueThrottledUpdate();
                }
        ), ry);
        y = soundCardY + soundCardH + 6;

        finalizeScrollBounds(y);
    }

    // -------------------------------------------------------------------------
    // Actions & Live Sync
    // -------------------------------------------------------------------------

    private void stepSelectedNextbot(int delta) {
        NextbotDefinition next = NextbotEditorState.stepNextbot(catalogNextbots, workingConfig.nextbotId(), delta);
        if (next == null) {
            return;
        }
        workingConfig = NextbotEditorState.withNextbotId(workingConfig, next.id());
        sendImmediateUpdate();
        buildScrollableBody();
    }

    private void undoChanges() {
        if (initialSnapshot == null) {
            return;
        }
        workingConfig = NextbotEditorState.restore(initialSnapshot);
        deleteConfirmUntilMs = 0L;
        refreshDeleteButtonVisual();
        sendImmediateUpdate();
        buildScrollableBody();
    }

    private void resetToDefaults() {
        workingConfig = NextbotEditorState.resetToDefinition(currentDefinition(), workingConfig.nextbotId());
        deleteConfirmUntilMs = 0L;
        refreshDeleteButtonVisual();
        sendImmediateUpdate();
        buildScrollableBody();
    }

    private void handleDeleteClick() {
        long now = System.currentTimeMillis();
        if (now < deleteConfirmUntilMs) {
            pendingLiveSync = false;
            deleteConfirmUntilMs = 0L;
            ModNetworking.sendDeleteNextbot(entityId);
            super.onClose();
            return;
        }
        deleteConfirmUntilMs = now + DELETE_CONFIRM_MS;
        refreshDeleteButtonVisual();
    }

    private void refreshDeleteButtonVisual() {
        if (deleteButton == null) {
            return;
        }
        boolean confirming = System.currentTimeMillis() < deleteConfirmUntilMs;
        deleteButton.setMessage(Component.translatable(confirming
                ? "screen.gmodmodels.nextbot_config.delete_confirm"
                : "screen.gmodmodels.nextbot_config.delete"));
        deleteButton.setHighlighted(confirming);
    }

    private void queueThrottledUpdate() {
        updateUndoState();
        long now = System.currentTimeMillis();
        if (now - lastLiveSyncMs >= SYNC_THROTTLE_MS) {
            pendingLiveSync = true;
            flushPendingSync();
        } else {
            pendingLiveSync = true;
        }
    }

    private void sendImmediateUpdate() {
        workingConfig = workingConfig.sanitized();
        pendingLiveSync = false;
        lastLiveSyncMs = System.currentTimeMillis();
        updateUndoState();
        ModNetworking.sendConfigureNextbot(entityId, workingConfig);
    }

    private void flushPendingSync() {
        if (!pendingLiveSync) {
            return;
        }
        sendImmediateUpdate();
    }

    private void updateUndoState() {
        if (undoButton != null) {
            undoButton.active = NextbotEditorState.isDirty(initialSnapshot, workingConfig);
        }
    }

    @Override
    public void tick() {
        super.tick();
        GModNextbotEntity entity = resolveEntity();
        if (entity == null || entity.isRemoved()) {
            pendingLiveSync = false;
            super.onClose();
            return;
        }
        if (pendingLiveSync && System.currentTimeMillis() - lastLiveSyncMs >= SYNC_THROTTLE_MS) {
            flushPendingSync();
        }
        if (deleteConfirmUntilMs > 0L && System.currentTimeMillis() >= deleteConfirmUntilMs) {
            deleteConfirmUntilMs = 0L;
            refreshDeleteButtonVisual();
        }
    }

    @Override
    public void onClose() {
        flushPendingSync();
        super.onClose();
    }

    // -------------------------------------------------------------------------
    // Rendering
    // -------------------------------------------------------------------------

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Keep the left viewport transparent so the live world Nextbot stays visible
        graphics.fill(panelX - 6, panelY + 4, panelX, panelY + panelH - 4, 0x26000000);
        graphics.fill(panelX - 2, panelY + 2, panelX, panelY + panelH - 2, 0x44000000);

        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, BG_PANEL);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + HEADER_H, BG_HEADER);
        int midX = panelX + panelW / 2;
        graphics.fill(panelX, panelY, midX, panelY + 2, ACCENT_CRIMSON);
        graphics.fill(midX, panelY, panelX + panelW, panelY + 2, ACCENT_AMBER);
        graphics.fill(panelX + 1, panelY + HEADER_H, panelX + panelW - 1, panelY + HEADER_H + 1, BORDER_CARD);
        graphics.fill(panelX + 1, footerY, panelX + panelW - 1, footerY + 1, BORDER_SUBTLE);
        drawBorder(graphics, panelX, panelY, panelW, panelH, BORDER_SUBTLE);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        renderHeaderText(graphics);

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
        int titleX = innerX;
        int titleY = panelY + 9;
        graphics.fill(titleX, titleY + 1, titleX + 3, titleY + 9, ACCENT_CRIMSON);
        graphics.drawString(this.font, this.title, titleX + 7, titleY, ACCENT_CRIMSON, false);

        NextbotDefinition def = currentDefinition();
        String name = NextbotEditorState.displayNameFor(def, workingConfig.nextbotId());
        boolean chasing = workingConfig.chaseEnabled();
        String statusText = Component.translatable(chasing
                ? "screen.gmodmodels.nextbot_config.status_chasing"
                : "screen.gmodmodels.nextbot_config.status_idle").getString();
        int statusW = this.font.width(statusText) + 10;
        int maxNameW = Math.max(40, (panelW - INNER_PAD * 2) - statusW - 6);
        graphics.drawString(this.font, truncate(name, maxNameW), titleX, panelY + 27, TEXT_PRIMARY, false);

        int chipX = panelX + panelW - INNER_PAD - statusW;
        int chipY = panelY + 25;
        graphics.fill(chipX, chipY, chipX + statusW, chipY + 13, chasing ? ACCENT_CRIMSON_FILL : 0x26FFFFFF);
        drawBorder(graphics, chipX, chipY, statusW, 13, chasing ? ACCENT_CRIMSON : BORDER_CARD);
        graphics.drawCenteredString(this.font, statusText, chipX + statusW / 2, chipY + 3,
                chasing ? ACCENT_CRIMSON : TEXT_SECONDARY);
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
        int thumbColor = active ? 0xFFFFFFFF : (hovered ? 0xFFFFB454 : ACCENT_CRIMSON);
        graphics.fill(thumbLeft, thumb.y(), barX + SCROLLBAR_W, thumb.y() + thumb.height(), thumbColor);
    }

    // -------------------------------------------------------------------------
    // Input Routing
    // -------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && maxScroll > 0) {
            int barX = panelX + panelW - INNER_PAD - SCROLLBAR_W + 2;
            int hitLeft = barX - 3;
            int hitRight = Math.min(panelX + panelW, barX + SCROLLBAR_W + 4);
            if (VerticalScrollbar.isInHitbox(mouseX, mouseY, hitLeft, hitRight, scrollTop, scrollBottom)) {
                int viewH = Math.max(1, scrollBottom - scrollTop);
                scrollOffset = scrollbar.beginDrag(mouseY, scrollTop, viewH, maxScroll, 20, scrollOffset);
                return true;
            }
        }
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
                    if (widget instanceof AbstractSliderButton) {
                        draggingScrollWidget = widget;
                    }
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
        if (getFocused() instanceof EditBox edit && edit.isFocused()) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if ((this.minecraft != null && this.minecraft.options != null
                && this.minecraft.options.keyInventory.matches(keyCode, scanCode))
                || keyCode == GLFW.GLFW_KEY_E) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // -------------------------------------------------------------------------
    // Config Copy Helpers
    // -------------------------------------------------------------------------

    private NextbotConfig withChase(boolean v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), v, c.speed(), c.scale(), c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), c.canJump(), c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withSpeed(float v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), v, c.scale(), c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), c.canJump(), c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withScale(float v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), v, c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), c.canJump(), c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withChaseRange(float v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), v,
                c.attackEnabled(), c.attackDamage(), c.canJump(), c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withAttack(boolean v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), c.chaseRange(),
                v, c.attackDamage(), c.canJump(), c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withAttackDamage(float v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), c.chaseRange(),
                c.attackEnabled(), v, c.canJump(), c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withCanJump(boolean v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), v, c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withJumpPower(float v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), c.canJump(), v,
                c.soundEnabled(), c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withSoundEnabled(boolean v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), c.canJump(), c.jumpPower(),
                v, c.soundVolume(), c.soundRange()).sanitized();
    }

    private NextbotConfig withSoundVolume(float v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), c.canJump(), c.jumpPower(),
                c.soundEnabled(), v, c.soundRange()).sanitized();
    }

    private NextbotConfig withSoundRange(float v) {
        NextbotConfig c = workingConfig;
        return new NextbotConfig(c.nextbotId(), c.chaseEnabled(), c.speed(), c.scale(), c.chaseRange(),
                c.attackEnabled(), c.attackDamage(), c.canJump(), c.jumpPower(),
                c.soundEnabled(), c.soundVolume(), v).sanitized();
    }

    // -------------------------------------------------------------------------
    // Helpers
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
    }

    private @Nullable GModNextbotEntity resolveEntity() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        Entity entity = mc.level.getEntity(entityId);
        return (entity instanceof GModNextbotEntity nextbot) ? nextbot : null;
    }

    private @Nullable NextbotDefinition currentDefinition() {
        return NextbotCatalog.getInstance().findById(workingConfig.nextbotId());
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

    private static void drawCard(GuiGraphics g, int x, int y, int w, int h, int borderColor) {
        g.fill(x, y, x + w, y + h, BG_CARD);
        drawBorder(g, x, y, w, h, borderColor == BORDER_CARD ? BORDER_CARD : ((0x66 << 24) | (borderColor & 0x00FFFFFF)));
    }

    private static void drawBorder(GuiGraphics g, int x, int y, int w, int h, int color) {
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y, x + 1, y + h, color);
        g.fill(x + w - 1, y, x + w, y + h, color);
    }

    // -------------------------------------------------------------------------
    // Custom Widgets
    // -------------------------------------------------------------------------

    private final class ActionButton extends AbstractButton {
        private final Tone tone;
        private boolean highlighted;
        private final Runnable onPressAction;

        ActionButton(int x, int y, int w, int h, Component message, Tone tone, boolean highlighted, Runnable onPressAction) {
            super(x, y, w, h, message);
            this.tone = tone;
            this.highlighted = highlighted;
            this.onPressAction = onPressAction;
        }

        void setHighlighted(boolean highlighted) {
            this.highlighted = highlighted;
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

            int accent = switch (tone) {
                case CRIMSON -> ACCENT_CRIMSON;
                case AMBER -> ACCENT_AMBER;
                case EMERALD -> ACCENT_EMERALD;
                default -> ACCENT_AMBER;
            };
            int bg;
            int border;
            int textColor;
            if (!this.active) {
                bg = BG_BUTTON_DISABLED;
                border = BORDER_CARD;
                textColor = TEXT_DIM;
            } else if (highlighted) {
                bg = switch (tone) {
                    case CRIMSON -> hovered ? ACCENT_CRIMSON_HOVER : ACCENT_CRIMSON_FILL;
                    case EMERALD -> hovered ? ACCENT_EMERALD_HOVER : ACCENT_EMERALD_FILL;
                    default -> hovered ? ACCENT_AMBER_HOVER : ACCENT_AMBER_FILL;
                };
                border = accent;
                textColor = TEXT_PRIMARY;
            } else {
                bg = hovered ? BG_BUTTON_HOVER : BG_BUTTON;
                border = hovered ? accent : (tone == Tone.CRIMSON ? 0x55EF4444 : BORDER_SUBTLE);
                textColor = hovered ? TEXT_PRIMARY : (tone == Tone.CRIMSON ? 0xFFFFB4B4 : TEXT_SECONDARY);
            }

            g.fill(x, y, x + w, y + h, bg);
            drawBorder(g, x, y, w, h, border);
            if (highlighted && this.active && h >= 20) {
                g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, accent);
            }
            String label = truncate(getMessage().getString(), w - 6);
            g.drawCenteredString(NextbotConfigScreen.this.font, label, x + w / 2, y + (h - 8) / 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class ToggleRowButton extends AbstractButton {
        private final Tone tone;
        private final BooleanSupplier stateSupplier;
        private final Runnable onToggle;

        ToggleRowButton(int x, int y, int w, int h, Component label, Tone tone,
                        BooleanSupplier stateSupplier, Runnable onToggle) {
            super(x, y, w, h, label);
            this.tone = tone;
            this.stateSupplier = stateSupplier;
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
            boolean checked = stateSupplier.getAsBoolean();
            boolean hovered = this.active && this.isHovered();

            int accent = switch (tone) {
                case CRIMSON -> ACCENT_CRIMSON;
                case EMERALD -> ACCENT_EMERALD;
                default -> ACCENT_AMBER;
            };
            int fill = switch (tone) {
                case CRIMSON -> hovered ? ACCENT_CRIMSON_HOVER : ACCENT_CRIMSON_FILL;
                case EMERALD -> hovered ? ACCENT_EMERALD_HOVER : ACCENT_EMERALD_FILL;
                default -> hovered ? ACCENT_AMBER_HOVER : ACCENT_AMBER_FILL;
            };

            g.fill(x, y, x + w, y + h, checked ? fill : (hovered ? BG_BUTTON_HOVER : BG_INSET));
            drawBorder(g, x, y, w, h, checked ? accent : (hovered ? BORDER_HOVER : BORDER_CARD));

            int boxSize = 12;
            int boxX = x + 5;
            int boxY = y + (h - boxSize) / 2;
            g.fill(boxX, boxY, boxX + boxSize, boxY + boxSize, checked ? accent : BG_PANEL);
            drawBorder(g, boxX, boxY, boxSize, boxSize, checked ? 0xFFFFFFFF : BORDER_SUBTLE);
            if (checked) {
                g.drawCenteredString(NextbotConfigScreen.this.font, "\u2713", boxX + boxSize / 2, boxY + 2, 0xFF141015);
            }

            Font f = NextbotConfigScreen.this.font;
            String stateText = Component.translatable(checked
                    ? "screen.gmodmodels.figure_editor.state.on"
                    : "screen.gmodmodels.figure_editor.state.off").getString();
            int stateW = f.width(stateText);
            int labelX = boxX + boxSize + 6;
            int maxLabelW = Math.max(24, w - (labelX - x) - stateW - 12);
            g.drawString(f, truncate(getMessage().getString(), maxLabelW), labelX, y + (h - 8) / 2,
                    checked ? TEXT_PRIMARY : TEXT_SECONDARY, false);
            g.drawString(f, stateText, x + w - stateW - 6, y + (h - 8) / 2,
                    checked ? accent : TEXT_DIM, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class NextbotSlider extends AbstractSliderButton {
        private final String label;
        private final java.util.function.IntSupplier colorSupplier;
        private final DoubleFunction<String> formatter;
        private final DoubleConsumer onChanged;

        NextbotSlider(int x, int y, int w, int h, String label, double initialValue,
                      java.util.function.IntSupplier colorSupplier,
                      DoubleFunction<String> formatter, DoubleConsumer onChanged) {
            super(x, y, w, h, Component.empty(), Mth.clamp(initialValue, 0.0, 1.0));
            this.label = label;
            this.colorSupplier = colorSupplier;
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
            int fillColor = colorSupplier.getAsInt();

            g.fill(x, y, x + w, y + h, BG_INSET);
            int fillW = Math.max(0, Math.min(w - 2, (int) Math.round((w - 2) * this.value)));
            if (fillW > 0) {
                g.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, (0x44 << 24) | (fillColor & 0x00FFFFFF));
                g.fill(x + 1, y + h - 2, x + 1 + fillW, y + h - 1, fillColor);
            }
            int thumbX = x + 1 + Math.max(0, Math.min(w - 5, (int) Math.round((w - 5) * this.value)));
            g.fill(thumbX, y + 2, thumbX + 3, y + h - 2, hovered ? 0xFFFFFFFF : fillColor);
            drawBorder(g, x, y, w, h, hovered ? BORDER_HOVER : BORDER_SUBTLE);

            Font f = NextbotConfigScreen.this.font;
            String valText = formatter.apply(this.value);
            int valW = f.width(valText);
            int maxLabelW = Math.max(24, w - valW - 14);
            int textY = y + (h - 8) / 2;
            g.drawString(f, truncate(label, maxLabelW), x + 6, textY, TEXT_SECONDARY, false);
            g.drawString(f, valText, x + w - valW - 6, textY, TEXT_PRIMARY, false);
        }
    }
}
