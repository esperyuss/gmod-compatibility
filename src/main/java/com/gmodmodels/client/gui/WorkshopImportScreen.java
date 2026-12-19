package com.gmodmodels.client.gui;

import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.client.api.ClientRendererRegistry;
import com.gmodmodels.client.api.IClientModelRenderer;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.source.gma.AddonAssetDetector;
import com.gmodmodels.source.gma.WorkshopBinExtractor;
import com.gmodmodels.source.gma.WorkshopGmaImporter;
import com.gmodmodels.source.vpk.SteamSourceLocator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * First-time and on-demand Garry's Mod Steam Workshop non-destructive {@code .gma} importer screen.
 */
public class WorkshopImportScreen extends Screen implements ModLanguageManager.LanguageRefreshable {
    private static final int BG_BACKDROP_TOP = 0xC80B1016;
    private static final int BG_BACKDROP_BOTTOM = 0xDC111822;
    private static final int BG_PANEL = 0xDD141B24;
    private static final int BG_PANEL_INNER = 0xBB0F151C;
    private static final int BORDER_SUBTLE = 0xFF2B3A4E;
    private static final int ACCENT_BLUE = 0xFF3B9AE1;
    private static final int TEXT_PRIMARY = 0xFFF0F4F8;
    private static final int TEXT_MUTED = 0xFF9FB0C4;
    private static final int TEXT_OK = 0xFF68D391;
    private static final int ENTRY_ROW_HEIGHT = 14;

    private final ModelAppearanceConfig initialConfig;
    private final @Nullable Integer editingEntityId;
    private final float initialYaw;
    private final boolean openedManually;
    private final @Nullable Screen returnScreen;

    private boolean pathInitialized;
    private String currentPathText = "";
    private boolean currentPathInModelsDir;
    private @Nullable EditBox pathBox;
    private @Nullable Button importButton;

    private final List<WorkshopGmaImporter.DiscoveredWorkshopGma> discovered = new ArrayList<>();
    private final Map<Path, AddonAssetDetector.DetectionResult> detectionCache = new HashMap<>();
    private Component statusMessage = Component.translatable("gui.gmodmodels.workshop.status_invalid");
    private int previewScrollOffset;
    private final VerticalScrollbar previewScrollbar = new VerticalScrollbar();

    private int panelX, panelY, panelW, panelH;
    private int innerX, innerW;
    private int descY;
    private int previewX, previewY, previewW, previewH;
    private int listTopY, listBottomY;

    public WorkshopImportScreen() {
        this(null);
    }

    public WorkshopImportScreen(@Nullable Screen returnScreen) {
        this(ModelAppearanceConfig.DEFAULT, null, 0.0f, true, returnScreen);
    }

    public WorkshopImportScreen(
            ModelAppearanceConfig initialConfig,
            @Nullable Integer editingEntityId,
            float initialYaw,
            boolean openedManually
    ) {
        this(initialConfig, editingEntityId, initialYaw, openedManually, null);
    }

    public WorkshopImportScreen(
            ModelAppearanceConfig initialConfig,
            @Nullable Integer editingEntityId,
            float initialYaw,
            boolean openedManually,
            @Nullable Screen returnScreen
    ) {
        super(Component.translatable("gui.gmodmodels.workshop.title"));
        this.initialConfig = initialConfig != null ? initialConfig : ModelAppearanceConfig.DEFAULT;
        this.editingEntityId = editingEntityId;
        this.initialYaw = initialYaw;
        this.openedManually = openedManually;
        this.returnScreen = returnScreen;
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
        previewScrollbar.reset();

        panelW = Math.min(440, Math.max(280, this.width - 24));
        panelH = Math.min(264, Math.max(210, this.height - 24));
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;

        int pad = 12;
        innerX = panelX + pad;
        innerW = panelW - pad * 2;
        descY = panelY + 26;

        int editY = descY + 34;
        if (!pathInitialized) {
            pathInitialized = true;
            String saved = readSavedWorkshopPath();
            if (!saved.isBlank()) {
                currentPathText = saved;
            } else {
                Optional<Path> detected = SteamSourceLocator.discoverWorkshopContentPath();
                currentPathText = detected.map(Path::toString).orElse("");
            }
        }

        pathBox = new EditBox(
                this.font,
                innerX,
                editY,
                innerW,
                18,
                Component.translatable("gui.gmodmodels.workshop.title")
        );
        pathBox.setMaxLength(512);
        pathBox.setHint(Component.translatable("gui.gmodmodels.workshop.path_hint"));
        pathBox.setValue(currentPathText);
        pathBox.setResponder(text -> currentPathText = text != null ? text : "");
        addRenderableWidget(pathBox);

        int actionY = editY + 22;
        int halfW = (innerW - 6) / 2;
        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.workshop.scan"),
                        btn -> scanCurrentPath())
                .bounds(innerX, actionY, halfW, 18)
                .build());

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.workshop.autodetect"),
                        btn -> autoDetectWorkshopPath())
                .bounds(innerX + halfW + 6, actionY, innerW - halfW - 6, 18)
                .build());

        int footerBtnY = panelY + panelH - pad - 20;
        previewX = innerX;
        previewY = actionY + 24;
        previewW = innerW;
        previewH = Math.max(52, footerBtnY - 8 - previewY);
        listTopY = previewY + 18;
        listBottomY = previewY + previewH - 4;

        int importW = (innerW - 6) * 3 / 5;
        int skipW = innerW - 6 - importW;
        importButton = addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.workshop.import_continue"),
                        btn -> importAndContinue())
                .bounds(innerX, footerBtnY, importW, 20)
                .build());

        Component secondaryLabel = Component.translatable(openedManually
                ? "gui.gmodmodels.workshop.back"
                : "gui.gmodmodels.workshop.skip");
        addRenderableWidget(Button.builder(secondaryLabel, btn -> skipOrBack())
                .bounds(innerX + importW + 6, footerBtnY, skipW, 20)
                .build());

        scanCurrentPath();
    }

    @Override
    public void onClose() {
        if (!openedManually) {
            markSetupCompletedAndSave(false);
        }
        openReturnScreen(null);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                && pathBox != null && pathBox.isFocused()) {
            scanCurrentPath();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int maxScroll = computePreviewMaxScroll();
            if (maxScroll > 0
                    && VerticalScrollbar.isInHitbox(mouseX, mouseY, previewX + previewW - 8, previewX + previewW, listTopY, listBottomY)) {
                int trackH = Math.max(12, listBottomY - listTopY);
                previewScrollOffset = previewScrollbar.beginDrag(mouseY, listTopY, trackH, maxScroll, 12, previewScrollOffset);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && previewScrollbar.isDragging()) {
            int maxScroll = computePreviewMaxScroll();
            if (maxScroll > 0) {
                int trackH = Math.max(12, listBottomY - listTopY);
                previewScrollOffset = previewScrollbar.dragTo(mouseY, listTopY, trackH, maxScroll, 12);
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && previewScrollbar.endDrag()) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= previewX && mouseX <= previewX + previewW
                && mouseY >= previewY && mouseY <= previewY + previewH) {
            int maxScroll = computePreviewMaxScroll();
            if (maxScroll > 0) {
                previewScrollOffset = Mth.clamp(previewScrollOffset - (int) (scrollY * 14), 0, maxScroll);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, BG_BACKDROP_TOP, BG_BACKDROP_BOTTOM);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, BG_PANEL);
        drawBorder(graphics, panelX, panelY, panelW, panelH, BORDER_SUBTLE);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + 2, ACCENT_BLUE);

        graphics.fill(previewX, previewY, previewX + previewW, previewY + previewH, BG_PANEL_INNER);
        drawBorder(graphics, previewX, previewY, previewW, previewH, BORDER_SUBTLE);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawString(this.font, this.title, innerX, panelY + 10, TEXT_PRIMARY, true);

        List<FormattedCharSequence> descLines = this.font.split(
                Component.translatable("gui.gmodmodels.workshop.desc"), innerW);
        int maxLines = Math.min(3, descLines.size());
        for (int i = 0; i < maxLines; i++) {
            graphics.drawString(this.font, descLines.get(i), innerX, descY + i * 10, TEXT_MUTED, false);
        }

        // Status line inside preview box
        String statusStr = this.font.plainSubstrByWidth(statusMessage.getString(), previewW - 12);
        int statusColor = discovered.isEmpty() ? TEXT_MUTED : ACCENT_BLUE;
        graphics.drawString(this.font, statusStr, previewX + 6, previewY + 5, statusColor, false);

        // Scrollable preview rows
        if (!discovered.isEmpty() && listBottomY > listTopY + 4) {
            graphics.enableScissor(previewX + 2, listTopY, previewX + previewW - 2, listBottomY);
            int y = listTopY - previewScrollOffset;
            int maxTextW = Math.max(32, previewW - 16);
            for (WorkshopGmaImporter.DiscoveredWorkshopGma item : discovered) {
                if (y + ENTRY_ROW_HEIGHT >= listTopY && y <= listBottomY) {
                    String srcName = item.sourceFile().getFileName() != null
                            ? item.sourceFile().getFileName().toString()
                            : "addon.gma";
                    String tag = item.alreadyUpToDate()
                            ? " [OK]"
                            : (WorkshopBinExtractor.isBinFileName(item.sourceFile()) ? " [BIN]" : "");
                    String line = item.subfolderName() + "/" + srcName + " -> " + item.targetFileName() + tag;
                    AddonAssetDetector.DetectionResult det = detectionCache.get(item.sourceFile());
                    int rowX = previewX + 6;
                    int availW = maxTextW;
                    if (det != null) {
                        String kindBadge = NextbotEditorState.kindTag(det.primaryKind());
                        int badgeColor = NextbotEditorState.kindColor(det.primaryKind());
                        int badgeW = this.font.width(kindBadge);
                        graphics.drawString(this.font, kindBadge, rowX, y + 2, badgeColor, false);
                        rowX += badgeW + 4;
                        availW = Math.max(24, maxTextW - badgeW - 4);
                    }
                    String clipped = this.font.plainSubstrByWidth(line, availW);
                    graphics.drawString(this.font, clipped, rowX, y + 2,
                            item.alreadyUpToDate() ? TEXT_OK : TEXT_PRIMARY, false);
                }
                y += ENTRY_ROW_HEIGHT;
            }
            graphics.disableScissor();

            int maxScroll = computePreviewMaxScroll();
            if (maxScroll > 0) {
                int trackH = Math.max(12, listBottomY - listTopY);
                boolean barHovered = VerticalScrollbar.isInHitbox(
                        mouseX, mouseY, previewX + previewW - 8, previewX + previewW, listTopY, listBottomY);
                VerticalScrollbar.Thumb thumb = VerticalScrollbar.computeThumb(
                        listTopY, trackH, maxScroll, 12, previewScrollOffset);
                int thumbColor = previewScrollbar.isDragging() ? 0xFFFFFFFF : (barHovered ? 0xFF63B8F5 : ACCENT_BLUE);
                graphics.fill(previewX + previewW - 4, listTopY, previewX + previewW - 1, listBottomY, 0x44000000);
                graphics.fill(previewX + previewW - 4, thumb.y(), previewX + previewW - 1, thumb.y() + thumb.height(), thumbColor);
            }
        }
    }

    private void autoDetectWorkshopPath() {
        Optional<Path> detected = SteamSourceLocator.discoverWorkshopContentPath();
        if (detected.isPresent()) {
            currentPathText = detected.get().toString();
            if (pathBox != null) {
                pathBox.setValue(currentPathText);
            }
            scanCurrentPath();
        } else {
            discovered.clear();
            detectionCache.clear();
            previewScrollOffset = 0;
            previewScrollbar.reset();
            currentPathInModelsDir = false;
            statusMessage = Component.translatable("gui.gmodmodels.workshop.not_found_steam");
            updateImportButtonState();
        }
    }

    private void scanCurrentPath() {
        discovered.clear();
        detectionCache.clear();
        previewScrollOffset = 0;
        previewScrollbar.reset();
        currentPathInModelsDir = false;

        Optional<Path> parsed = WorkshopGmaImporter.parseUserPath(currentPathText);
        if (parsed.isEmpty() || !isValidWorkshopInputPath(parsed.get())) {
            statusMessage = Component.translatable("gui.gmodmodels.workshop.status_invalid");
            updateImportButtonState();
            return;
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        Path targetDir = manager != null ? manager.getModelsDirectory() : null;
        currentPathInModelsDir = isPathInsideModelsDir(parsed.get(), targetDir);
        List<WorkshopGmaImporter.DiscoveredWorkshopGma> scanned =
                WorkshopGmaImporter.scanWorkshop(parsed.get(), targetDir);
        discovered.addAll(scanned);
        for (WorkshopGmaImporter.DiscoveredWorkshopGma item : scanned) {
            Path src = item.sourceFile();
            if (src != null && !detectionCache.containsKey(src)) {
                try {
                    AddonAssetDetector.DetectionResult det = AddonAssetDetector.detectPath(src);
                    if (det != null) {
                        detectionCache.put(src, det);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        if (discovered.isEmpty()) {
            statusMessage = Component.translatable("gui.gmodmodels.workshop.status_empty");
        } else {
            long newCount = discovered.stream().filter(item -> !item.alreadyUpToDate()).count();
            if (currentPathInModelsDir && newCount == 0) {
                statusMessage = Component.translatable(
                        "gui.gmodmodels.workshop.status_in_folder", discovered.size());
            } else {
                statusMessage = Component.translatable(
                        "gui.gmodmodels.workshop.status_found", discovered.size(), newCount);
            }
        }
        updateImportButtonState();
    }

    private void importAndContinue() {
        Optional<Path> parsed = WorkshopGmaImporter.parseUserPath(currentPathText);
        if (parsed.isEmpty() || !isValidWorkshopInputPath(parsed.get())) {
            statusMessage = Component.translatable("gui.gmodmodels.workshop.status_invalid");
            updateImportButtonState();
            return;
        }
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            openReturnScreen(null);
            return;
        }

        Path workshopSource = parsed.get();
        Path modelsDir = manager.getModelsDirectory();
        boolean inModelsDir = isPathInsideModelsDir(workshopSource, modelsDir);
        WorkshopGmaImporter.ImportResult result =
                WorkshopGmaImporter.importFromWorkshop(workshopSource, modelsDir);
        if (result.errorMessage() != null && !result.errorMessage().isBlank()) {
            statusMessage = translateImportError(result.errorMessage());
            return;
        }

        writeWorkshopConfig(inModelsDir ? null : workshopSource.toString(), true);
        ModClientConfig.saveSafe();

        manager.reloadAll();
        IClientModelRenderer renderer = ClientRendererRegistry.get();
        if (renderer != null) {
            renderer.invalidateGpuCaches();
        }

        Component bannerComponent = (inModelsDir && result.copiedCount() == 0)
                ? Component.translatable("gui.gmodmodels.workshop.reloaded_from_folder")
                : Component.translatable(
                        "gui.gmodmodels.workshop.imported_banner",
                        result.copiedCount(),
                        result.skippedCount());
        statusMessage = bannerComponent;
        openReturnScreen(bannerComponent.getString());
    }

    private void skipOrBack() {
        markSetupCompletedAndSave(true);
        openReturnScreen(null);
    }

    private void markSetupCompletedAndSave(boolean saveValidPath) {
        String validPath = null;
        if (saveValidPath) {
            Optional<Path> parsed = WorkshopGmaImporter.parseUserPath(currentPathText);
            ISourceModelManager manager = SourceModelRegistry.get();
            Path modelsDir = manager != null ? manager.getModelsDirectory() : null;
            if (parsed.isPresent()
                    && isValidWorkshopInputPath(parsed.get())
                    && !isPathInsideModelsDir(parsed.get(), modelsDir)) {
                validPath = parsed.get().toString();
            }
        }
        writeWorkshopConfig(validPath, true);
        ModClientConfig.saveSafe();
    }

    private void openReturnScreen(@Nullable String statusBanner) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (returnScreen != null) {
            if (statusBanner != null && !statusBanner.isBlank()) {
                if (returnScreen instanceof EmoteWheelScreen emoteScreen) {
                    emoteScreen.withInitialStatusBanner(statusBanner);
                } else if (returnScreen instanceof GModModelScreen modelScreen) {
                    modelScreen.withInitialStatusBanner(statusBanner);
                }
            }
            mc.setScreen(returnScreen);
            return;
        }
        GModModelScreen screen = new GModModelScreen(editingEntityId, initialConfig, initialYaw);
        if (statusBanner != null && !statusBanner.isBlank()) {
            screen.withInitialStatusBanner(statusBanner);
        }
        mc.setScreen(screen);
    }

    private static Component translateImportError(String message) {
        if (message == null || message.isBlank()) {
            return Component.empty();
        }
        if (message.contains("does not exist")) {
            if (message.startsWith("Workshop folder or GMA")) {
                return Component.translatable("gui.gmodmodels.emote.import.gma_missing");
            }
            if (message.startsWith("Workshop folder")) {
                return Component.translatable("gui.gmodmodels.emote.import.folder_missing");
            }
        }
        if (message.startsWith("Selected file is not")) {
            return Component.translatable("gui.gmodmodels.emote.import.not_archive");
        }
        if (message.startsWith("Selected .bin file")) {
            return Component.translatable("gui.gmodmodels.emote.import.invalid_bin");
        }
        if (message.startsWith("Target gmod_models directory is null")) {
            return Component.translatable("gui.gmodmodels.emote.import.target_null");
        }
        if (message.startsWith("Failed to create gmod_models directory:")) {
            String detail = message.substring("Failed to create gmod_models directory:".length()).trim();
            return Component.translatable("gui.gmodmodels.emote.import.target_create_failed", detail);
        }
        return Component.literal(message);
    }

    private void updateImportButtonState() {
        if (importButton != null) {
            importButton.active = !discovered.isEmpty();
            boolean hasPending = discovered.stream().anyMatch(item -> !item.alreadyUpToDate());
            importButton.setMessage(Component.translatable(
                    currentPathInModelsDir && !discovered.isEmpty() && !hasPending
                            ? "gui.gmodmodels.workshop.reload_continue"
                            : "gui.gmodmodels.workshop.import_continue"
            ));
        }
    }

    private int computePreviewMaxScroll() {
        int visibleH = Math.max(0, listBottomY - listTopY);
        int totalH = discovered.size() * ENTRY_ROW_HEIGHT;
        return Math.max(0, totalH - visibleH);
    }

    private static boolean isPathInsideModelsDir(@Nullable Path path, @Nullable Path modelsDir) {
        if (path == null || modelsDir == null) {
            return false;
        }
        Path candidateDir = Files.isRegularFile(path) ? path.getParent() : path;
        if (candidateDir == null) {
            return false;
        }
        try {
            if (Files.exists(candidateDir) && Files.exists(modelsDir) && Files.isSameFile(candidateDir, modelsDir)) {
                return true;
            }
        } catch (Exception ignored) {
        }
        return candidateDir.toAbsolutePath().normalize().toString()
                .equalsIgnoreCase(modelsDir.toAbsolutePath().normalize().toString());
    }

    private static boolean isValidWorkshopInputPath(@Nullable Path path) {
        if (path == null || !Files.exists(path)) {
            return false;
        }
        if (Files.isDirectory(path)) {
            return true;
        }
        return Files.isRegularFile(path) && WorkshopBinExtractor.isGmaOrBinFileName(path);
    }

    private static String readSavedWorkshopPath() {
        try {
            String value = ModClientConfig.workshopContentPath.get();
            return value != null ? value.trim() : "";
        } catch (IllegalStateException | NullPointerException ignored) {
            return "";
        }
    }

    private static void writeWorkshopConfig(@Nullable String path, boolean completed) {
        try {
            if (path != null) {
                ModClientConfig.workshopContentPath.set(path);
            }
            ModClientConfig.workshopSetupCompleted.set(completed);
        } catch (IllegalStateException | NullPointerException ignored) {
        }
    }

    private static void drawBorder(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        graphics.fill(x, y, x + w, y + 1, color);
        graphics.fill(x, y + h - 1, x + w, y + h, color);
        graphics.fill(x, y, x + 1, y + h, color);
        graphics.fill(x + w - 1, y, x + w, y + h, color);
    }
}
