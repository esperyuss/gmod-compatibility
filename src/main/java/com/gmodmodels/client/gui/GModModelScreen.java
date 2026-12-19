package com.gmodmodels.client.gui;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.api.WeaponCategory;
import com.gmodmodels.client.ModLanguageManager;
import com.gmodmodels.client.api.ClientRendererRegistry;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IClientModelRenderer;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.client.emote.ClientEmoteController;
import com.gmodmodels.client.gui.ModelTreeBuilder.CatalogFilter;
import com.gmodmodels.client.gui.ModelTreeBuilder.CatalogItem;
import com.gmodmodels.client.render.SourceModelRenderer;
import com.gmodmodels.client.weapon.ClientWeaponAnimController;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.weapon.WeaponAnimationMap;
import com.gmodmodels.common.weapon.WeaponClassifier;
import com.gmodmodels.config.CustomFoldersStore;
import com.gmodmodels.config.CustomFoldersStore.CustomFolder;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import com.gmodmodels.config.CustomFoldersStore.FolderEntry;
import com.gmodmodels.config.EmotePreferencesStore;
import com.gmodmodels.config.ModClientConfig;
import com.gmodmodels.config.ModelRotationStore;
import com.gmodmodels.config.WeaponSettingsStore;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.model.SourceSubModel;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

/**
 * Garry's Mod-styled translucent model selector and customization screen for playermodels and world figures.
 */
public class GModModelScreen extends Screen implements ModLanguageManager.LanguageRefreshable {
    private static final int MARGIN = 10;
    private static final int HEADER_HEIGHT = 24;
    private static final int FOOTER_HEIGHT = 30;
    private static final int PANEL_GAP = 8;
    private static final int FOLDER_ROW_HEIGHT = 20;
    private static final int MODEL_ROW_HEIGHT = 24;
    private static final int TAB_ROW_HEIGHT = 22;

    private static final int BG_BACKDROP_TOP = 0xC80B1016;
    private static final int BG_BACKDROP_BOTTOM = 0xDC111822;
    private static final int BG_PANEL = 0xCC141B24;
    private static final int BG_PANEL_INNER = 0xAA0F151C;
    private static final int BORDER_SUBTLE = 0xFF2B3A4E;
    private static final int ACCENT_BLUE = 0xFF3B9AE1;
    private static final int ACCENT_BLUE_DIM = 0x443B9AE1;
    private static final int ACCENT_MELEE = 0xFFE2A83B;
    private static final int ACCENT_RANGED = ACCENT_BLUE;
    private static final int ACCENT_EMOTE = 0xFF38A169;
    private static final int ACCENT_FOLDER = 0xFFE2B714;
    private static final int TEXT_PRIMARY = 0xFFF0F4F8;
    private static final int TEXT_MUTED = 0xFF9FB0C4;
    private static final int PICKER_ROW_H = 18;

    private static final int WEAPON_INFO_HEADER_H = 32;
    private static final int WEAPON_CONTROLS_H = 22 + 20 + 20 + 22 + 26;
    private static final int WEAPON_ANIM_HEADER_H = 14;

    private static final List<String> POSE_MODES = List.of(
            "AUTO", "IDLE", "WAVE", "SIT", "T_POSE", "A_POSE", "SEQUENCE"
    );

    private static final int[] COLOR_PRESETS = new int[]{
            0x3B9AE1, // GMod Blue
            0x4D7EA8, // Combine Steel
            0xD97724, // HEV Orange
            0xC93B3B, // Crimson
            0x38A169, // Rebel Green
            0xE2B714, // Gold
            0xFFFFFF, // Pure White
            0x2D3748  // Charcoal
    };

    private enum RightTab {
        BODYGROUPS("gui.gmodmodels.tab.bodygroups", "Bodygroups"),
        SKINS("gui.gmodmodels.tab.skins", "Skins"),
        COLOR("gui.gmodmodels.tab.color", "Color"),
        FLEXES("gui.gmodmodels.tab.flexes", "Flexes"),
        POSE_SCALE("gui.gmodmodels.tab.pose_scale", "Pose & Scale"),
        TRANSITIONS("gui.gmodmodels.tab.transitions", "Transitions"),
        WEAPON("gui.gmodmodels.tab.weapon", "Weapon");

        final String translationKey;
        final String fallbackLabel;

        RightTab(String translationKey, String fallbackLabel) {
            this.translationKey = translationKey;
            this.fallbackLabel = fallbackLabel;
        }
    }

    private final @Nullable Integer editingEntityId;
    private final boolean openedForWeaponShortcut;
    private ModelAppearanceConfig workingConfig;
    private float workingYaw;

    private RightTab activeTab = RightTab.POSE_SCALE;
    private CatalogFilter catalogFilter = CatalogFilter.ALL;
    private String searchQuery = "";
    private final PreviewViewState preview = new PreviewViewState();
    private boolean draggingPreview;
    private boolean panningPreview;

    private int modelScrollOffset;
    private int rightScrollOffset;
    private int rightMaxScroll;
    private final VerticalScrollbar modelScrollbar = new VerticalScrollbar();
    private final VerticalScrollbar rightScrollbar = new VerticalScrollbar();

    private final List<SourceModelDescriptor> allModels = new ArrayList<>();
    private final List<CatalogItem> catalogItems = new ArrayList<>();
    private final List<ModelTreeBuilder.Row> visibleRows = new ArrayList<>();
    private final Set<String> expandedGroups = new LinkedHashSet<>();
    private final Set<String> expandedCustomFolders = new LinkedHashSet<>();
    private final Set<String> collapsedDuringSearch = new HashSet<>();
    private final Set<String> modifiedRotationModels = new LinkedHashSet<>();
    private boolean initializedAutoExpand;
    private boolean layoutInitialized;
    private @Nullable LoadedSourceModel loadedModel;
    private GModWeaponConfig workingWeaponConfig = GModWeaponConfig.DEFAULT;
    private @Nullable WeaponClassifier.ClassificationResult weaponClassification;
    private WeaponAnimationMap weaponAnimMap = WeaponAnimationMap.EMPTY;
    private @Nullable EmoteDefinition selectedEmote;
    private long emotePreviewStartNanos;

    // Custom folder inline creation/rename bar & floating popovers
    private boolean folderInputOpen;
    private @Nullable String renamingFolderName;
    private String folderNameDraft = "";
    private @Nullable FolderEntry pendingAddAfterCreate;
    private @Nullable EditBox folderNameBox;

    private @Nullable FolderEntry pickerTargetEntry;
    private String pickerTargetLabel = "";
    private int pickerX, pickerY, pickerW, pickerH;

    private @Nullable String folderMenuName;
    private int folderMenuX, folderMenuY, folderMenuW, folderMenuH;

    private @Nullable EditBox searchBox;
    private final Map<CatalogFilter, Button> filterButtons = new EnumMap<>(CatalogFilter.class);
    private final Map<RightTab, Button> tabButtons = new EnumMap<>(RightTab.class);
    private final List<AbstractWidget> tabWidgets = new ArrayList<>();
    private String statusBanner = "";
    private long statusBannerExpiresAtMs;

    // Cached layout rectangles
    private int leftX, leftY, leftW, leftH;
    private int listX, listY, listW, listH;
    private int centerX, centerY, centerW, centerH;
    private int rightX, rightY, rightW, rightH;
    private int rightContentY, rightContentBottom;
    private int footerY;

    public GModModelScreen(@Nullable Integer editingEntityId, ModelAppearanceConfig initialConfig, float initialYaw) {
        this(editingEntityId, initialConfig, initialYaw, RightTab.POSE_SCALE, false);
    }

    private GModModelScreen(
            @Nullable Integer editingEntityId,
            ModelAppearanceConfig initialConfig,
            float initialYaw,
            RightTab initialTab,
            boolean openedForWeaponShortcut
    ) {
        super(Component.translatable(editingEntityId != null
                ? "gui.gmodmodels.title.entity"
                : "gui.gmodmodels.title.playermodel"));
        this.editingEntityId = editingEntityId;
        this.openedForWeaponShortcut = openedForWeaponShortcut;
        this.activeTab = initialTab != null ? initialTab : RightTab.POSE_SCALE;
        CustomFoldersStore folderStore = CustomFoldersStore.getInstance();
        this.catalogFilter = openedForWeaponShortcut
                ? CatalogFilter.WEAPONS
                : parseCatalogFilter(folderStore.getLastCatalogFilter());
        this.modelScrollOffset = folderStore.getModelScrollOffset(this.catalogFilter.name());
        this.workingConfig = initialConfig != null ? initialConfig : ModelAppearanceConfig.DEFAULT;
        if (editingEntityId == null) {
            if (!this.workingConfig.isActive()) {
                this.workingConfig = this.workingConfig.withYawOffsetDeg(0.0f);
            } else {
                this.workingConfig = this.workingConfig.withYawOffsetDeg(
                        ModelRotationStore.getInstance().getRotation(this.workingConfig.modelId()));
            }
        }
        this.workingYaw = initialYaw;
        refreshAvailableModels();
    }

    /**
     * Opens the model selector directly on the {@link RightTab#WEAPON} tab, optionally pre-selecting
     * {@code initialModelId} (or the currently held {@link GModWeaponItem}'s model if empty).
     */
    public static GModModelScreen openForWeapon(@Nullable String initialModelId) {
        Minecraft mc = Minecraft.getInstance();
        String targetModelId = initialModelId != null ? initialModelId.trim() : "";
        GModWeaponConfig heldCfg = null;
        if (mc != null && mc.player != null) {
            InteractionHand heldHand = findHeldWeaponHand(mc.player);
            if (heldHand != null) {
                heldCfg = GModWeaponItem.getConfig(mc.player.getItemInHand(heldHand));
                if (targetModelId.isEmpty() && heldCfg.isConfigured()) {
                    targetModelId = heldCfg.modelId();
                }
            }
        }
        ModelAppearanceConfig starting = ModelAppearanceConfig.DEFAULT;
        if (!targetModelId.isEmpty()) {
            starting = starting.withModelId(targetModelId)
                    .withYawOffsetDeg(ModelRotationStore.getInstance().getRotation(targetModelId));
            if (heldCfg != null && heldCfg.modelId().equalsIgnoreCase(targetModelId)) {
                starting = starting.withSkin(heldCfg.skin());
                for (Map.Entry<String, Integer> bg : heldCfg.bodygroups().entrySet()) {
                    starting = starting.withBodygroup(bg.getKey(), bg.getValue());
                }
            }
        }
        return new GModModelScreen(null, starting, 0.0f, RightTab.WEAPON, true);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onModLanguageChanged() {
        this.rebuildWidgets();
    }

    @Override
    public void onClose() {
        persistBrowserState();
        flushPerModelRotations();
        WeaponSettingsStore.getInstance().saveIfDirty();
        CustomFoldersStore.getInstance().saveIfDirty();
        ModClientConfig.saveSafe();
        super.onClose();
    }

    @Override
    public void removed() {
        persistBrowserState();
        flushPerModelRotations();
        WeaponSettingsStore.getInstance().saveIfDirty();
        CustomFoldersStore.getInstance().saveIfDirty();
        super.removed();
    }

    @Override
    protected void init() {
        clearWidgets();
        tabButtons.clear();
        filterButtons.clear();
        tabWidgets.clear();
        folderNameBox = null;
        modelScrollbar.reset();
        rightScrollbar.reset();

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null && manager.reloadIfDirectoryChanged()) {
            IClientModelRenderer renderer = ClientRendererRegistry.get();
            if (renderer != null) {
                renderer.invalidateGpuCaches();
            }
            refreshAvailableModels();
        }

        int contentTop = MARGIN + HEADER_HEIGHT + 4;
        int contentBottom = this.height - MARGIN - FOOTER_HEIGHT - 4;
        int contentHeight = Math.max(120, contentBottom - contentTop);
        int usableWidth = Math.max(360, this.width - MARGIN * 2 - PANEL_GAP * 2);

        leftW = Mth.clamp((int) (usableWidth * 0.28f), 152, 240);
        rightW = Mth.clamp((int) (usableWidth * 0.34f), 175, 290);
        centerW = Math.max(120, usableWidth - leftW - rightW);

        leftX = MARGIN;
        leftY = contentTop;
        leftH = contentHeight;

        centerX = leftX + leftW + PANEL_GAP;
        centerY = contentTop;
        centerH = contentHeight;

        rightX = centerX + centerW + PANEL_GAP;
        rightY = contentTop;
        rightH = contentHeight;

        footerY = this.height - MARGIN - 24;

        // Left column: search box + (+ Folder) button, optional inline folder name bar,
        // 2x2 category filter (All / Models / Weapons / Emotes), tree list, and footer utility buttons.
        int innerPad = 6;
        int fullLeftW = leftW - innerPad * 2;
        int newFolderBtnW = Math.min(62, Math.max(46, fullLeftW / 3));
        int searchW = Math.max(50, fullLeftW - newFolderBtnW - 3);
        int topRowY = leftY + innerPad;

        searchBox = new EditBox(
                this.font,
                leftX + innerPad,
                topRowY,
                searchW,
                18,
                Component.translatable("gui.gmodmodels.search")
        );
        searchBox.setHint(Component.translatable("gui.gmodmodels.search.hint"));
        searchBox.setMaxLength(128);
        searchBox.setValue(searchQuery);
        searchBox.setResponder(text -> {
            String nextQuery = text != null ? text : "";
            CustomFoldersStore store = CustomFoldersStore.getInstance();
            if (this.searchQuery.isBlank() && !nextQuery.isBlank() && this.layoutInitialized) {
                store.setModelScrollOffset(this.catalogFilter.name(), this.modelScrollOffset);
            }
            this.searchQuery = nextQuery;
            this.collapsedDuringSearch.clear();
            this.modelScrollOffset = nextQuery.isBlank()
                    ? store.getModelScrollOffset(this.catalogFilter.name())
                    : 0;
            closePopovers();
            rebuildVisibleRows();
        });
        addRenderableWidget(searchBox);

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.folders.new_btn"),
                        btn -> beginCreateFolder(null))
                .bounds(leftX + innerPad + searchW + 3, topRowY, fullLeftW - searchW - 3, 18)
                .build());

        int nextLeftY = topRowY + 21;
        if (folderInputOpen) {
            int actBtnW = 18;
            int boxW = Math.max(48, fullLeftW - actBtnW * 2 - 6);
            folderNameBox = new EditBox(
                    this.font,
                    leftX + innerPad,
                    nextLeftY,
                    boxW,
                    16,
                    Component.translatable("gui.gmodmodels.folders.name_hint")
            );
            folderNameBox.setHint(Component.translatable("gui.gmodmodels.folders.name_hint"));
            folderNameBox.setMaxLength(CustomFoldersStore.MAX_FOLDER_NAME_LENGTH);
            folderNameBox.setValue(folderNameDraft);
            folderNameBox.setResponder(text -> this.folderNameDraft = text != null ? text : "");
            addRenderableWidget(folderNameBox);

            addRenderableWidget(Button.builder(Component.literal("✓"), btn -> commitFolderInput())
                    .bounds(leftX + innerPad + boxW + 3, nextLeftY, actBtnW, 16)
                    .build());
            addRenderableWidget(Button.builder(Component.literal("✕"), btn -> cancelFolderInput())
                    .bounds(leftX + innerPad + boxW + 3 + actBtnW + 3, nextLeftY, fullLeftW - boxW - actBtnW - 6, 16)
                    .build());

            setFocused(folderNameBox);
            folderNameBox.setFocused(true);
            nextLeftY += 19;
        }

        // 2x2 Category Filter bar: All / Models / Weapons / Emotes
        int filterHalfW = (fullLeftW - 3) / 2;
        CatalogFilter[] filterOrder = {
                CatalogFilter.ALL, CatalogFilter.MODELS,
                CatalogFilter.WEAPONS, CatalogFilter.EMOTES
        };
        for (int i = 0; i < filterOrder.length; i++) {
            CatalogFilter filter = filterOrder[i];
            int row = i / 2;
            int col = i % 2;
            int fx = leftX + innerPad + col * (filterHalfW + 3);
            int fy = nextLeftY + row * 18;
            int fw = col == 1 ? (fullLeftW - filterHalfW - 3) : filterHalfW;
            Button fBtn = Button.builder(filterButtonLabel(filter), btn -> {
                        CustomFoldersStore store = CustomFoldersStore.getInstance();
                        if (this.searchQuery.isBlank() && this.layoutInitialized) {
                            store.setModelScrollOffset(this.catalogFilter.name(), this.modelScrollOffset);
                        }
                        this.catalogFilter = filter;
                        if (!this.openedForWeaponShortcut) {
                            store.setLastCatalogFilter(filter.name());
                        }
                        this.modelScrollOffset = this.searchQuery.isBlank()
                                ? store.getModelScrollOffset(filter.name())
                                : 0;
                        closePopovers();
                        rebuildVisibleRows();
                    })
                    .bounds(fx, fy, fw, 16)
                    .build();
            filterButtons.put(filter, fBtn);
            addRenderableWidget(fBtn);
        }
        nextLeftY += 37;

        int bottomButtonsHeight = 65;
        listX = leftX + innerPad;
        listY = nextLeftY;
        listW = fullLeftW;
        listH = Math.max(40, leftY + leftH - innerPad - bottomButtonsHeight - 4 - listY);

        int leftBtnY = leftY + leftH - innerPad - 60;
        int fullLeftBtnW = leftW - innerPad * 2;
        int halfLeftBtnW = (fullLeftBtnW - 4) / 2;
        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.reload"),
                        btn -> reloadModelsAndCaches())
                .bounds(leftX + innerPad, leftBtnY, halfLeftBtnW, 18)
                .build());

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.import_workshop"),
                        btn -> {
                            flushPerModelRotations();
                            Minecraft.getInstance().setScreen(
                                    new WorkshopImportScreen(workingConfig, editingEntityId, workingYaw, true));
                        })
                .bounds(leftX + innerPad + halfLeftBtnW + 4, leftBtnY, fullLeftBtnW - halfLeftBtnW - 4, 18)
                .build());

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.open_folder"),
                        btn -> openModelsFolder())
                .bounds(leftX + innerPad, leftBtnY + 21, fullLeftBtnW, 18)
                .build());

        addRenderableWidget(Button.builder(
                        Component.translatable("gui.gmodmodels.settings"),
                        btn -> {
                            flushPerModelRotations();
                            WeaponSettingsStore.getInstance().saveIfDirty();
                            CustomFoldersStore.getInstance().saveIfDirty();
                            Minecraft.getInstance().setScreen(new GModSettingsScreen(this));
                        })
                .bounds(leftX + innerPad, leftBtnY + 42, fullLeftBtnW, 18)
                .build());

        // Right column: 2 compact rows of tab buttons (4 on row 1, 3 on row 2; 18px high, 2px gap = 38px)
        RightTab[] tabs = RightTab.values();
        int row0Cols = 4;
        int row1Cols = Math.max(1, tabs.length - row0Cols);
        int tabRowH = 18;
        int tabGapX = 2;
        int tabGapY = 2;
        int tabAreaW = rightW - innerPad * 2;
        for (int i = 0; i < tabs.length; i++) {
            RightTab tab = tabs[i];
            int row = i < row0Cols ? 0 : 1;
            int colsInRow = row == 0 ? row0Cols : row1Cols;
            int col = row == 0 ? i : (i - row0Cols);
            int tabBtnW = Math.max(24, (tabAreaW - (colsInRow - 1) * tabGapX) / colsInRow);
            int bx = rightX + innerPad + col * (tabBtnW + tabGapX);
            int by = rightY + innerPad + row * (tabRowH + tabGapY);
            int bw = (col == colsInRow - 1) ? (rightX + rightW - innerPad - bx) : tabBtnW;
            Button tabBtn = Button.builder(
                            Component.translatable(tab.translationKey),
                            btn -> {
                                if (!isTabEnabled(tab)) {
                                    return;
                                }
                                this.selectedEmote = null;
                                this.activeTab = tab;
                                this.rightScrollOffset = 0;
                                rebuildTabWidgets();
                            })
                    .bounds(bx, by, bw, tabRowH)
                    .build();
            tabButtons.put(tab, tabBtn);
            addRenderableWidget(tabBtn);
        }

        rightContentY = rightY + innerPad + 38 + 6;
        rightContentBottom = rightY + rightH - innerPad;

        // Bottom action bar
        initFooterButtons();

        // Populate active tab controls and clamp model list scroll
        rebuildVisibleRows();
        this.layoutInitialized = true;
        rebuildTabWidgets();
    }

    private void initFooterButtons() {
        int btnH = 20;
        if (editingEntityId == null) {
            int gap = 4;
            int totalAvail = Math.max(240, this.width - MARGIN * 2 - gap * 5);
            int[] weights = new int[]{24, 21, 21, 11, 17, 11};
            int[] maxWidths = new int[]{132, 120, 120, 64, 102, 72};
            int weightSum = 105;
            int[] widths = new int[weights.length];
            for (int i = 0; i < weights.length; i++) {
                widths[i] = Math.min(maxWidths[i], Math.max(36, (totalAvail * weights[i]) / weightSum));
            }

            int x = MARGIN;
            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.apply_playermodel"), btn -> {
                recordActiveModelRotationAndFlush();
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.sendUpdatePlayerAppearance(workingConfig);
                }
                onClose();
            }).bounds(x, footerY, widths[0], btnH).build());
            x += widths[0] + gap;

            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.reset_vanilla"), btn -> {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.sendUpdatePlayerAppearance(ModelAppearanceConfig.DEFAULT);
                }
                onClose();
            }).bounds(x, footerY, widths[1], btnH).build());
            x += widths[1] + gap;

            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.spawn_world"), btn -> {
                recordActiveModelRotationAndFlush();
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.sendSpawnFigure(workingConfig);
                }
                onClose();
            }).bounds(x, footerY, widths[2], btnH).build());
            x += widths[2] + gap;

            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.undo_last"), btn -> {
                PacketDistributor.sendToServer(new ModNetworking.DespawnFiguresPayload(
                        ModNetworking.DespawnMode.UNDO_LAST.ordinal(), 0.0f));
                setStatusBanner(Component.translatable("gui.gmodmodels.status.undo_last").getString());
            }).bounds(x, footerY, widths[3], btnH).build());
            x += widths[3] + gap;

            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.despawn_all"), btn -> {
                PacketDistributor.sendToServer(new ModNetworking.DespawnFiguresPayload(
                        ModNetworking.DespawnMode.ALL.ordinal(), 0.0f));
                setStatusBanner(Component.translatable("gui.gmodmodels.status.despawn_all").getString());
            }).bounds(x, footerY, widths[4], btnH).build());

            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.close"), btn -> onClose())
                    .bounds(this.width - MARGIN - widths[5], footerY, widths[5], btnH)
                    .build());
        } else {
            int btnW = Mth.clamp((this.width - MARGIN * 2 - 24) / 4, 85, 145);
            int x = MARGIN;
            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.save_entity"), btn -> {
                recordActiveModelRotationAndFlush();
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.sendUpdateFigure(editingEntityId, workingConfig, workingYaw);
                }
                onClose();
            }).bounds(x, footerY, btnW, btnH).build());
            x += btnW + 6;

            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.copy_playermodel"), btn -> {
                recordActiveModelRotationAndFlush();
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.sendUpdatePlayerAppearance(workingConfig);
                    setStatusBanner(Component.translatable("gui.gmodmodels.status.applied_playermodel").getString());
                }
            }).bounds(x, footerY, btnW, btnH).build());
            x += btnW + 6;

            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.delete_entity"), btn -> {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.sendDeleteFigure(editingEntityId);
                }
                onClose();
            }).bounds(x, footerY, btnW, btnH).build());

            int closeW = 72;
            addRenderableWidget(Button.builder(Component.translatable("gui.gmodmodels.close"), btn -> onClose())
                    .bounds(this.width - MARGIN - closeW, footerY, closeW, btnH)
                    .build());
        }
    }

    private boolean isTabEnabled(RightTab tab) {
        return switch (tab) {
            case BODYGROUPS -> !FigureEditorState.getEditableBodyParts(loadedModel).isEmpty();
            case SKINS -> FigureEditorState.getSkinCount(loadedModel) > 1;
            default -> true;
        };
    }

    private void rebuildTabWidgets() {
        for (AbstractWidget widget : tabWidgets) {
            removeWidget(widget);
        }
        tabWidgets.clear();

        boolean emoteInspector = (selectedEmote != null);
        if (!emoteInspector && !isTabEnabled(activeTab)) {
            activeTab = RightTab.POSE_SCALE;
        }
        for (Map.Entry<RightTab, Button> entry : tabButtons.entrySet()) {
            Button btn = entry.getValue();
            btn.visible = !emoteInspector;
            btn.active = isTabEnabled(entry.getKey());
        }

        int x = rightX + 8;
        int w = Math.max(80, rightW - 16);
        int availH = Math.max(40, rightContentBottom - rightContentY);

        if (emoteInspector) {
            buildEmoteInspectorWidgets(x, w);
            return;
        }

        switch (activeTab) {
            case BODYGROUPS -> buildBodygroupWidgets(x, w, availH);
            case SKINS -> buildSkinWidgets(x, w, availH);
            case COLOR -> buildColorWidgets(x, w);
            case FLEXES -> buildFlexWidgets(x, w, availH);
            case POSE_SCALE -> buildPoseScaleWidgets(x, w, availH);
            case TRANSITIONS -> buildTransitionWidgets(x, w, availH);
            case WEAPON -> buildWeaponWidgets(x, w, availH);
        }
    }

    private void buildBodygroupWidgets(int x, int w, int availH) {
        if (loadedModel == null || loadedModel.bodyParts().isEmpty()) {
            rightMaxScroll = 0;
            return;
        }
        List<SourceBodyPart> parts = loadedModel.bodyParts();
        int rowH = 22;
        int totalH = parts.size() * rowH;
        rightMaxScroll = Math.max(0, totalH - availH);
        rightScrollOffset = Mth.clamp(rightScrollOffset, 0, rightMaxScroll);

        for (int i = 0; i < parts.size(); i++) {
            int y = rightContentY + i * rowH - rightScrollOffset;
            if (y < rightContentY || y + 20 > rightContentBottom) {
                continue;
            }
            SourceBodyPart part = parts.get(i);
            List<SourceSubModel> subModels = part.subModels();
            int count = Math.max(1, subModels.size());
            int current = workingConfig.bodygroups().getOrDefault(part.name(), 0);
            if (current >= count) {
                current = 0;
            }
            String subName = (!subModels.isEmpty() && !subModels.get(current).name().isBlank())
                    ? subModels.get(current).name()
                    : String.valueOf(current);
            String label = Component.translatable("gui.gmodmodels.bodygroup.entry",
                    part.name(), subName, current + 1, count).getString();

            int finalCurrent = current;
            addTabWidget(Button.builder(Component.literal(label), btn -> {
                int next = (finalCurrent + 1) % count;
                workingConfig = workingConfig.withBodygroup(part.name(), next);
                rebuildTabWidgets();
            }).bounds(x, y, w, 20).build());
        }
    }

    private void buildSkinWidgets(int x, int w, int availH) {
        int skinCount = loadedModel != null ? Math.max(1, loadedModel.skinFamilies().length) : 1;
        int currentSkin = Mth.clamp(workingConfig.skin(), 0, Math.max(0, skinCount - 1));
        int halfW = (w - 4) / 2;

        addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.skins.prev"), btn -> {
            int next = (currentSkin - 1 + skinCount) % skinCount;
            workingConfig = workingConfig.withSkin(next);
            rebuildTabWidgets();
        }).bounds(x, rightContentY, halfW, 20).build());

        addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.skins.next"), btn -> {
            int next = (currentSkin + 1) % skinCount;
            workingConfig = workingConfig.withSkin(next);
            rebuildTabWidgets();
        }).bounds(x + halfW + 4, rightContentY, w - halfW - 4, 20).build());

        int gridTop = rightContentY + 28;
        int cols = Math.max(2, w / 52);
        int cellW = (w - (cols - 1) * 4) / cols;
        int rows = (skinCount + cols - 1) / cols;
        int totalH = rows * 22;
        rightMaxScroll = Math.max(0, totalH - Math.max(24, availH - 28));
        rightScrollOffset = Mth.clamp(rightScrollOffset, 0, rightMaxScroll);

        for (int s = 0; s < skinCount; s++) {
            int row = s / cols;
            int col = s % cols;
            int bx = x + col * (cellW + 4);
            int by = gridTop + row * 22 - rightScrollOffset;
            if (by < gridTop || by + 18 > rightContentBottom) {
                continue;
            }
            int skinIdx = s;
            boolean selectedSkin = skinIdx == workingConfig.skin();
            addTabWidget(Button.builder(Component.translatable(
                            selectedSkin ? "gui.gmodmodels.skins.label_selected" : "gui.gmodmodels.skins.label", skinIdx),
                    btn -> {
                workingConfig = workingConfig.withSkin(skinIdx);
                rebuildTabWidgets();
            }).bounds(bx, by, cellW, 18).build());
        }
    }

    private void buildColorWidgets(int x, int w) {
        rightMaxScroll = 0;
        rightScrollOffset = 0;

        int rgb = workingConfig.playerColorRgb();
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;

        int y = rightContentY + 26;
        addTabWidget(new ValueSlider(x, y, w, 18,
                Component.translatable("gui.gmodmodels.color.red").getString(), r / 255.0,
                val -> String.valueOf((int) Math.round(val * 255.0)),
                val -> {
                    int nr = Mth.clamp((int) Math.round(val * 255.0), 0, 255);
                    int cur = workingConfig.playerColorRgb();
                    workingConfig = workingConfig.withPlayerColorRgb((nr << 16) | (cur & 0x00FFFF));
                }));
        y += 22;

        addTabWidget(new ValueSlider(x, y, w, 18,
                Component.translatable("gui.gmodmodels.color.green").getString(), g / 255.0,
                val -> String.valueOf((int) Math.round(val * 255.0)),
                val -> {
                    int ng = Mth.clamp((int) Math.round(val * 255.0), 0, 255);
                    int cur = workingConfig.playerColorRgb();
                    workingConfig = workingConfig.withPlayerColorRgb((cur & 0xFF00FF) | (ng << 8));
                }));
        y += 22;

        addTabWidget(new ValueSlider(x, y, w, 18,
                Component.translatable("gui.gmodmodels.color.blue").getString(), b / 255.0,
                val -> String.valueOf((int) Math.round(val * 255.0)),
                val -> {
                    int nb = Mth.clamp((int) Math.round(val * 255.0), 0, 255);
                    int cur = workingConfig.playerColorRgb();
                    workingConfig = workingConfig.withPlayerColorRgb((cur & 0xFFFF00) | nb);
                }));
        y += 28;

        int cols = 4;
        int presetW = (w - (cols - 1) * 4) / cols;
        for (int i = 0; i < COLOR_PRESETS.length; i++) {
            int presetRgb = COLOR_PRESETS[i];
            int px = x + (i % cols) * (presetW + 4);
            int py = y + (i / cols) * 20;
            if (py + 18 > rightContentBottom) {
                break;
            }
            addTabWidget(Button.builder(
                    Component.literal(String.format(Locale.ROOT, "#%06X", presetRgb)),
                    btn -> {
                        workingConfig = workingConfig.withPlayerColorRgb(presetRgb);
                        rebuildTabWidgets();
                    }).bounds(px, py, presetW, 18).build());
        }
    }

    private void buildFlexWidgets(int x, int w, int availH) {
        addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.flex.reset"), btn -> {
            workingConfig = new ModelAppearanceConfig(
                    workingConfig.modelId(),
                    workingConfig.skin(),
                    workingConfig.bodygroups(),
                    workingConfig.playerColorRgb(),
                    Map.of(),
                    workingConfig.scale(),
                    workingConfig.poseMode(),
                    workingConfig.sequenceName(),
                    workingConfig.lookAtPlayer(),
                    workingConfig.frozen(),
                    workingConfig.yawOffsetDeg()
            );
            rebuildTabWidgets();
        }).bounds(x, rightContentY, w, 18).build());

        if (loadedModel == null || loadedModel.flexNames().isEmpty()) {
            rightMaxScroll = 0;
            return;
        }

        List<String> flexes = loadedModel.flexNames();
        int listTop = rightContentY + 24;
        int rowH = 22;
        int totalH = flexes.size() * rowH;
        rightMaxScroll = Math.max(0, totalH - Math.max(24, availH - 24));
        rightScrollOffset = Mth.clamp(rightScrollOffset, 0, rightMaxScroll);

        for (int i = 0; i < flexes.size(); i++) {
            int y = listTop + i * rowH - rightScrollOffset;
            if (y < listTop || y + 18 > rightContentBottom) {
                continue;
            }
            String flexName = flexes.get(i);
            float initial = workingConfig.flexWeights().getOrDefault(flexName, 0.0f);
            addTabWidget(new ValueSlider(x, y, w, 18, flexName, initial,
                    val -> String.format(Locale.ROOT, "%.2f", val),
                    val -> workingConfig = workingConfig.withFlexWeight(flexName, (float) val)));
        }
    }

    private void buildPoseScaleWidgets(int x, int w, int availH) {
        List<SourceSequence> sequences = loadedModel != null ? loadedModel.sequences() : List.of();
        int modeRows = (POSE_MODES.size() + 2) / 3;
        int totalEstimatedH = 22 + 22 + 22 + (editingEntityId != null ? 22 : 0) + 24 + 22 + modeRows * 20 + 6 + sequences.size() * 20;
        rightMaxScroll = Math.max(0, totalEstimatedH - availH);
        rightScrollOffset = Mth.clamp(rightScrollOffset, 0, rightMaxScroll);

        int y = rightContentY - rightScrollOffset;

        // Row 0: Scale slider
        double normalizedScale = (workingConfig.scale() - ModelAppearanceConfig.MIN_SCALE)
                / (ModelAppearanceConfig.MAX_SCALE - ModelAppearanceConfig.MIN_SCALE);
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            addTabWidget(new ValueSlider(x, y, w, 18,
                    Component.translatable("gui.gmodmodels.pose_scale.scale").getString(), normalizedScale,
                    val -> String.format(Locale.ROOT, "%.2fx",
                            ModelAppearanceConfig.MIN_SCALE + val * (ModelAppearanceConfig.MAX_SCALE - ModelAppearanceConfig.MIN_SCALE)),
                    val -> {
                        float scaled = (float) (ModelAppearanceConfig.MIN_SCALE
                                + val * (ModelAppearanceConfig.MAX_SCALE - ModelAppearanceConfig.MIN_SCALE));
                        workingConfig = workingConfig.withScale(scaled);
                    }));
        }
        y += 22;

        // Row 1: Model Rotation Offset slider (Playermodels and World Figures, per-model)
        boolean modelActive = workingConfig.isActive();
        double normalizedModelRot = Mth.clamp((workingConfig.yawOffsetDeg() + 180.0) / 360.0, 0.0, 1.0);
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            String rotPrefix = Component.translatable("gui.gmodmodels.model_rotation").getString();
            ValueSlider rotSlider = new ValueSlider(x, y, w, 18, rotPrefix, normalizedModelRot,
                    val -> String.format(Locale.ROOT, "%.0f°", val * 360.0 - 180.0),
                    val -> {
                        if (!workingConfig.isActive()) {
                            return;
                        }
                        float rotDeg = ModelAppearanceConfig.wrapYawOffset((float) (val * 360.0 - 180.0));
                        workingConfig = workingConfig.withYawOffsetDeg(rotDeg);
                        ModelRotationStore.getInstance().setRotation(workingConfig.modelId(), workingConfig.yawOffsetDeg());
                        modifiedRotationModels.add(workingConfig.modelId());
                    });
            rotSlider.active = modelActive;
            addTabWidget(rotSlider);
        }
        y += 22;

        // Row 2: Model Rotation quick presets (-90°, 0°, +90°, 180°)
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            float[] rotPresets = new float[]{-90.0f, 0.0f, 90.0f, 180.0f};
            String[] rotLabels = new String[]{"-90°", "0°", "+90°", "180°"};
            int gap = 3;
            int presetW = (w - gap * (rotPresets.length - 1)) / rotPresets.length;
            for (int i = 0; i < rotPresets.length; i++) {
                float preset = rotPresets[i];
                int bx = x + i * (presetW + gap);
                int bw = (i == rotPresets.length - 1) ? (x + w - bx) : presetW;
                boolean active = modelActive && Math.abs(Mth.wrapDegrees(workingConfig.yawOffsetDeg() - preset)) < 1.0f;
                String label = active ? "[" + rotLabels[i] + "]" : rotLabels[i];
                Button presetBtn = Button.builder(Component.literal(label), btn -> {
                    if (!workingConfig.isActive()) {
                        return;
                    }
                    workingConfig = workingConfig.withYawOffsetDeg(preset);
                    ModelRotationStore.getInstance().setRotation(workingConfig.modelId(), workingConfig.yawOffsetDeg());
                    modifiedRotationModels.add(workingConfig.modelId());
                    flushPerModelRotations();
                    rebuildTabWidgets();
                }).bounds(bx, y, bw, 18).build();
                presetBtn.active = modelActive;
                addTabWidget(presetBtn);
            }
        }
        y += 22;

        // Row 3 (Entity edit mode only): World Entity Yaw slider
        if (editingEntityId != null) {
            double normalizedYaw = Mth.clamp((Mth.wrapDegrees(workingYaw) + 180.0) / 360.0, 0.0, 1.0);
            if (y >= rightContentY && y + 18 <= rightContentBottom) {
                String entityYawPrefix = Component.translatable("gui.gmodmodels.entity_yaw").getString();
                addTabWidget(new ValueSlider(x, y, w, 18, entityYawPrefix, normalizedYaw,
                        val -> String.format(Locale.ROOT, "%.0f°", val * 360.0 - 180.0),
                        val -> workingYaw = Mth.wrapDegrees((float) (val * 360.0 - 180.0))));
            }
            y += 22;
        }

        // Look at player & Frozen toggles
        int halfW = (w - 4) / 2;
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            String lookPrefix = Component.translatable("gui.gmodmodels.look").getString();
            String lookState = Component.translatable(workingConfig.lookAtPlayer()
                    ? "gui.gmodmodels.state.on" : "gui.gmodmodels.state.off").getString();
            addTabWidget(Button.builder(
                    Component.literal(lookPrefix + ": " + lookState),
                    btn -> {
                        workingConfig = workingConfig.withLookAtPlayer(!workingConfig.lookAtPlayer());
                        rebuildTabWidgets();
                    }).bounds(x, y, halfW, 18).build());

            String frozenPrefix = Component.translatable("gui.gmodmodels.frozen").getString();
            String frozenState = Component.translatable(workingConfig.frozen()
                    ? "gui.gmodmodels.state.on" : "gui.gmodmodels.state.off").getString();
            addTabWidget(Button.builder(
                    Component.literal(frozenPrefix + ": " + frozenState),
                    btn -> {
                        workingConfig = workingConfig.withFrozen(!workingConfig.frozen());
                        rebuildTabWidgets();
                    }).bounds(x + halfW + 4, y, w - halfW - 4, 18).build());
        }
        y += 24;

        // Model Shadows toggle (client rendering optimization for complex models with shaders)
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            boolean shadowsOn = readBoolConfig(ModClientConfig.renderModelShadows, true);
            String stateText = Component.translatable(shadowsOn ? "gui.gmodmodels.state.on" : "gui.gmodmodels.state.off").getString();
            String labelText = Component.translatable("gui.gmodmodels.render_shadows").getString();
            addTabWidget(Button.builder(Component.literal(labelText + ": " + stateText), btn -> {
                writeBoolConfig(ModClientConfig.renderModelShadows, !shadowsOn);
                ModClientConfig.saveSafe();
                rebuildTabWidgets();
            }).bounds(x, y, w, 18).build());
        }
        y += 22;

        // Pose mode grid
        int cols = 3;
        int modeW = (w - (cols - 1) * 4) / cols;
        for (int i = 0; i < POSE_MODES.size(); i++) {
            String mode = POSE_MODES.get(i);
            int bx = x + (i % cols) * (modeW + 4);
            int by = y + (i / cols) * 20;
            if (by >= rightContentY && by + 18 <= rightContentBottom) {
                boolean selected = mode.equalsIgnoreCase(workingConfig.poseMode());
                String modeLabel = Component.translatable(
                        "gui.gmodmodels.pose_mode." + mode.toLowerCase(Locale.ROOT)).getString();
                String label = selected ? "[" + modeLabel + "]" : modeLabel;
                addTabWidget(Button.builder(Component.literal(label), btn -> {
                    workingConfig = workingConfig.withPoseMode(mode);
                    rebuildTabWidgets();
                }).bounds(bx, by, modeW, 18).build());
            }
        }
        modeRows = (POSE_MODES.size() + cols - 1) / cols;
        y += modeRows * 20 + 6;

        // MDL sequences
        if (!sequences.isEmpty()) {
            for (SourceSequence seq : sequences) {
                if (y >= rightContentY && y + 18 <= rightContentBottom) {
                    boolean active = "SEQUENCE".equalsIgnoreCase(workingConfig.poseMode())
                            && seq.name().equalsIgnoreCase(workingConfig.sequenceName());
                    String label = (active
                            ? Component.translatable("gui.gmodmodels.sequence.label_selected", seq.name())
                            : Component.translatable("gui.gmodmodels.sequence.label", seq.name())).getString();
                    addTabWidget(Button.builder(Component.literal(label), btn -> {
                        workingConfig = workingConfig.withPoseMode("SEQUENCE").withSequenceName(seq.name());
                        rebuildTabWidgets();
                    }).bounds(x, y, w, 18).build());
                }
                y += 20;
            }
        }
    }

    private void buildTransitionWidgets(int x, int w, int availH) {
        int rowStep = 20;
        int totalRows = 11;
        rightMaxScroll = Math.max(0, totalRows * rowStep - availH);
        rightScrollOffset = Mth.clamp(rightScrollOffset, 0, rightMaxScroll);

        int y = rightContentY - rightScrollOffset;

        // Row 0: transition duration slider (0.05s .. 0.50s)
        double currentSec = readDoubleConfig(ModClientConfig.transitionDurationSeconds, 0.18);
        double normalizedDur = Mth.clamp((currentSec - 0.05) / 0.45, 0.0, 1.0);
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            String prefix = Component.translatable("gui.gmodmodels.transitions.duration").getString();
            addTabWidget(new ValueSlider(x, y, w, 18, prefix, normalizedDur,
                    val -> Component.translatable("gui.gmodmodels.configuration.unit_ms",
                            Math.round((0.05 + val * 0.45) * 1000.0)).getString(),
                    val -> writeDoubleConfig(ModClientConfig.transitionDurationSeconds, 0.05 + val * 0.45)));
        }
        y += rowStep;

        // Row 1: Enable All / Defaults buttons
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            int halfW = (w - 4) / 2;
            addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.transitions.enable_all"), btn -> {
                writeBoolConfig(ModClientConfig.smoothJumpWalkTransition, true);
                writeBoolConfig(ModClientConfig.smoothWalkIdleTransition, true);
                writeBoolConfig(ModClientConfig.smoothWalkSprintTransition, true);
                writeBoolConfig(ModClientConfig.smoothCrouchTransition, true);
                writeBoolConfig(ModClientConfig.smoothSwimTransition, true);
                writeBoolConfig(ModClientConfig.smoothElytraTransition, true);
                writeBoolConfig(ModClientConfig.smoothSitTransition, true);
                writeBoolConfig(ModClientConfig.smoothHeldItemTransition, true);
                writeBoolConfig(ModClientConfig.smoothPoseModeTransition, true);
                ModClientConfig.saveSafe();
                rebuildTabWidgets();
            }).bounds(x, y, halfW, 18).build());

            addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.transitions.defaults"), btn -> {
                writeBoolConfig(ModClientConfig.smoothJumpWalkTransition, true);
                writeBoolConfig(ModClientConfig.smoothWalkIdleTransition, false);
                writeBoolConfig(ModClientConfig.smoothWalkSprintTransition, false);
                writeBoolConfig(ModClientConfig.smoothCrouchTransition, false);
                writeBoolConfig(ModClientConfig.smoothSwimTransition, false);
                writeBoolConfig(ModClientConfig.smoothElytraTransition, false);
                writeBoolConfig(ModClientConfig.smoothSitTransition, false);
                writeBoolConfig(ModClientConfig.smoothHeldItemTransition, false);
                writeBoolConfig(ModClientConfig.smoothPoseModeTransition, false);
                writeDoubleConfig(ModClientConfig.transitionDurationSeconds, 0.18);
                ModClientConfig.saveSafe();
                rebuildTabWidgets();
            }).bounds(x + halfW + 4, y, w - halfW - 4, 18).build());
        }
        y += rowStep;

        // Rows 2-10: 9 individual transition category toggles
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.jump_walk", ModClientConfig.smoothJumpWalkTransition, true);
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.walk_sprint", ModClientConfig.smoothWalkSprintTransition, false);
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.walk_idle", ModClientConfig.smoothWalkIdleTransition, false);
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.crouch", ModClientConfig.smoothCrouchTransition, false);
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.swim", ModClientConfig.smoothSwimTransition, false);
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.elytra", ModClientConfig.smoothElytraTransition, false);
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.sit", ModClientConfig.smoothSitTransition, false);
        y = addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.held_item", ModClientConfig.smoothHeldItemTransition, false);
        addTransitionToggle(x, y, w, rowStep, "gui.gmodmodels.transitions.pose_mode", ModClientConfig.smoothPoseModeTransition, false);
    }

    private void buildWeaponWidgets(int x, int w, int availH) {
        if (!workingConfig.isActive() || !workingWeaponConfig.isConfigured()) {
            rightMaxScroll = 0;
            rightScrollOffset = 0;
            return;
        }

        List<String> sequences = getWeaponSequences();
        int totalH = WEAPON_INFO_HEADER_H + WEAPON_CONTROLS_H + WEAPON_ANIM_HEADER_H + sequences.size() * 20;
        rightMaxScroll = Math.max(0, totalH - availH);
        rightScrollOffset = Mth.clamp(rightScrollOffset, 0, rightMaxScroll);

        int y = rightContentY - rightScrollOffset + WEAPON_INFO_HEADER_H;

        // Category selector button: Auto -> Melee -> Ranged
        if (y >= rightContentY && y + 20 <= rightContentBottom) {
            Component modeLabel;
            if (!workingWeaponConfig.manualCategory()) {
                Component detectedLabel = Component.translatable(workingWeaponConfig.isRanged()
                        ? "gui.gmodmodels.weapon.category.ranged"
                        : "gui.gmodmodels.weapon.category.melee");
                modeLabel = Component.translatable("gui.gmodmodels.weapon.mode_auto", detectedLabel);
            } else if (workingWeaponConfig.isMelee()) {
                modeLabel = Component.translatable("gui.gmodmodels.weapon.mode_melee");
            } else {
                modeLabel = Component.translatable("gui.gmodmodels.weapon.mode_ranged");
            }
            addTabWidget(Button.builder(modeLabel, btn -> {
                WeaponCategory detected = weaponClassification != null
                        ? weaponClassification.category()
                        : WeaponCategory.MELEE;
                if (!workingWeaponConfig.manualCategory()) {
                    workingWeaponConfig = workingWeaponConfig.withCategoryOverride(WeaponCategory.MELEE);
                } else if (workingWeaponConfig.isMelee()) {
                    workingWeaponConfig = workingWeaponConfig.withCategoryOverride(WeaponCategory.RANGED);
                } else {
                    workingWeaponConfig = workingWeaponConfig.withAutoCategory(detected);
                }
                WeaponSettingsStore.getInstance().saveFromConfig(workingWeaponConfig);
                rebuildTabWidgets();
            }).bounds(x, y, w, 20).build());
        }
        y += 22;

        // Dynamic sliders based on effective category (MELEE vs RANGED)
        if (workingWeaponConfig.isMelee()) {
            // Melee Damage: 1.0 .. 100.0 (default 7.0)
            double normDmg = Mth.clamp((workingWeaponConfig.meleeDamage() - 1.0) / 99.0, 0.0, 1.0);
            if (y >= rightContentY && y + 18 <= rightContentBottom) {
                String dmgPrefix = Component.translatable("gui.gmodmodels.weapon.melee_damage").getString();
                addTabWidget(new ValueSlider(x, y, w, 18, dmgPrefix, normDmg,
                        val -> String.format(Locale.ROOT, "%.1f", snapStep(1.0 + val * 99.0, 0.5, 1.0, 100.0)),
                        val -> {
                            float dmg = (float) snapStep(1.0 + val * 99.0, 0.5, 1.0, 100.0);
                            workingWeaponConfig = workingWeaponConfig.withMeleeDamage(dmg);
                            persistWeaponSettingsInMemory();
                        }));
            }
            y += 20;

            // Attack Speed: 0.5 .. 6.0 (default 1.6)
            double normSpd = Mth.clamp((workingWeaponConfig.meleeAttackSpeed() - 0.5) / 5.5, 0.0, 1.0);
            if (y >= rightContentY && y + 18 <= rightContentBottom) {
                String spdPrefix = Component.translatable("gui.gmodmodels.weapon.attack_speed").getString();
                addTabWidget(new ValueSlider(x, y, w, 18, spdPrefix, normSpd,
                        val -> String.format(Locale.ROOT, "%.2f/s", snapStep(0.5 + val * 5.5, 0.05, 0.5, 6.0)),
                        val -> {
                            float spd = (float) snapStep(0.5 + val * 5.5, 0.05, 0.5, 6.0);
                            workingWeaponConfig = workingWeaponConfig.withMeleeAttackSpeed(spd);
                            persistWeaponSettingsInMemory();
                        }));
            }
            y += 20;
        } else {
            // Ranged Damage: 0.5 .. 100.0 (default 4.0)
            double normDmg = Mth.clamp((workingWeaponConfig.rangedDamage() - 0.5) / 99.5, 0.0, 1.0);
            if (y >= rightContentY && y + 18 <= rightContentBottom) {
                String dmgPrefix = Component.translatable("gui.gmodmodels.weapon.ranged_damage").getString();
                addTabWidget(new ValueSlider(x, y, w, 18, dmgPrefix, normDmg,
                        val -> String.format(Locale.ROOT, "%.1f", snapStep(0.5 + val * 99.5, 0.5, 0.5, 100.0)),
                        val -> {
                            float dmg = (float) snapStep(0.5 + val * 99.5, 0.5, 0.5, 100.0);
                            workingWeaponConfig = workingWeaponConfig.withRangedDamage(dmg);
                            persistWeaponSettingsInMemory();
                        }));
            }
            y += 20;

            // Fire Rate / Cadencia: 0.5 .. 20.0 arrows/s (default 8.0)
            double normRate = Mth.clamp((workingWeaponConfig.fireRateRps() - 0.5) / 19.5, 0.0, 1.0);
            if (y >= rightContentY && y + 18 <= rightContentBottom) {
                String ratePrefix = Component.translatable("gui.gmodmodels.weapon.fire_rate").getString();
                addTabWidget(new ValueSlider(x, y, w, 18, ratePrefix, normRate,
                        val -> String.format(Locale.ROOT, "%.1f/s", snapStep(0.5 + val * 19.5, 0.5, 0.5, 20.0)),
                        val -> {
                            float rps = (float) snapStep(0.5 + val * 19.5, 0.5, 0.5, 20.0);
                            workingWeaponConfig = workingWeaponConfig.withFireRateRps(rps);
                            persistWeaponSettingsInMemory();
                        }));
            }
            y += 20;
        }

        // Weapon Scale: 0.5 .. 2.0 (default 1.0)
        double normScale = Mth.clamp((workingWeaponConfig.viewmodelScale() - 0.5) / 1.5, 0.0, 1.0);
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            String scalePrefix = Component.translatable("gui.gmodmodels.weapon.scale").getString();
            addTabWidget(new ValueSlider(x, y, w, 18, scalePrefix, normScale,
                    val -> String.format(Locale.ROOT, "%.2fx", snapStep(0.5 + val * 1.5, 0.05, 0.5, 2.0)),
                    val -> {
                        float sc = (float) snapStep(0.5 + val * 1.5, 0.05, 0.5, 2.0);
                        workingWeaponConfig = workingWeaponConfig
                                .withViewmodelScale(sc)
                                .withWorldmodelScale(sc);
                        persistWeaponSettingsInMemory();
                    }));
        }
        y += 22;

        // Give Weapon / Update Held Weapon button
        if (y >= rightContentY && y + 20 <= rightContentBottom) {
            Minecraft mc = Minecraft.getInstance();
            boolean holdingWeapon = mc != null && mc.player != null && findHeldWeaponHand(mc.player) != null;
            Component actionLabel = Component.translatable(holdingWeapon
                    ? "gui.gmodmodels.weapon.update_held"
                    : "gui.gmodmodels.weapon.give");
            addTabWidget(Button.builder(actionLabel, btn -> {
                GModWeaponConfig toSend = workingWeaponConfig
                        .withSkin(workingConfig.skin())
                        .withBodygroups(workingConfig.bodygroups());
                workingWeaponConfig = toSend;
                WeaponSettingsStore.getInstance().saveFromConfig(toSend);
                ModNetworking.sendGiveOrUpdateWeapon(toSend, true);
                setStatusBanner(Component.translatable(holdingWeapon
                        ? "gui.gmodmodels.weapon.updated_banner"
                        : "gui.gmodmodels.weapon.given_banner").getString());
            }).bounds(x, y, w, 20).build());
        }
        y += 26;

        // Space for Animation Browser section header (drawn in renderRightTabExtras)
        y += WEAPON_ANIM_HEADER_H;

        // Scrollable clickable list of ALL sequences on the selected weapon model
        for (String seqName : sequences) {
            if (y >= rightContentY && y + 18 <= rightContentBottom) {
                WeaponAnimSlot slot = weaponAnimMap.slotOf(seqName);
                boolean active = "SEQUENCE".equalsIgnoreCase(workingConfig.poseMode())
                        && seqName.equalsIgnoreCase(workingConfig.sequenceName());
                String label = (active
                        ? Component.translatable("gui.gmodmodels.weapon.slot_label_selected", seqName, slot.name())
                        : Component.translatable("gui.gmodmodels.weapon.slot_label", seqName, slot.name())).getString();
                addTabWidget(Button.builder(Component.literal(label), btn -> previewWeaponSequence(seqName))
                        .bounds(x, y, w, 18)
                        .build());
            }
            y += 20;
        }
    }

    private int addTransitionToggle(
            int x,
            int y,
            int w,
            int rowStep,
            String labelKey,
            ModConfigSpec.BooleanValue configValue,
            boolean defaultFallback
    ) {
        if (y >= rightContentY && y + 18 <= rightContentBottom) {
            boolean enabled = readBoolConfig(configValue, defaultFallback);
            String stateText = Component.translatable(enabled ? "gui.gmodmodels.state.on" : "gui.gmodmodels.state.off").getString();
            String labelText = Component.translatable(labelKey).getString();
            addTabWidget(Button.builder(Component.literal(labelText + ": " + stateText), btn -> {
                writeBoolConfig(configValue, !enabled);
                ModClientConfig.saveSafe();
                rebuildTabWidgets();
            }).bounds(x, y, w, 18).build());
        }
        return y + rowStep;
    }

    private static boolean readBoolConfig(ModConfigSpec.BooleanValue value, boolean fallback) {
        try {
            return value.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return fallback;
        }
    }

    private static void writeBoolConfig(ModConfigSpec.BooleanValue value, boolean newValue) {
        try {
            value.set(newValue);
        } catch (IllegalStateException | NullPointerException ignored) {
        }
    }

    private static double readDoubleConfig(ModConfigSpec.DoubleValue value, double fallback) {
        try {
            return value.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return fallback;
        }
    }

    private static void writeDoubleConfig(ModConfigSpec.DoubleValue value, double newValue) {
        try {
            value.set(newValue);
        } catch (IllegalStateException | NullPointerException ignored) {
        }
    }

    private <T extends AbstractWidget> void addTabWidget(T widget) {
        tabWidgets.add(widget);
        addRenderableWidget(widget);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, BG_BACKDROP_TOP, BG_BACKDROP_BOTTOM);

        // Header bar
        graphics.fill(MARGIN, MARGIN, this.width - MARGIN, MARGIN + HEADER_HEIGHT, BG_PANEL);
        drawBorder(graphics, MARGIN, MARGIN, this.width - MARGIN * 2, HEADER_HEIGHT, BORDER_SUBTLE);

        // Left, Center, Right panels
        drawPanel(graphics, leftX, leftY, leftW, leftH);
        drawPanel(graphics, centerX, centerY, centerW, centerH);
        drawPanel(graphics, rightX, rightY, rightW, rightH);

        // Model list inner frame
        graphics.fill(listX, listY, listX + listW, listY + listH, BG_PANEL_INNER);
        drawBorder(graphics, listX, listY, listW, listH, BORDER_SUBTLE);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        // Header title + status
        graphics.drawString(this.font, this.title, MARGIN + 8, MARGIN + 8, TEXT_PRIMARY, true);
        if (editingEntityId != null) {
            String entityTag = Component.translatable("gui.gmodmodels.entity.tag", editingEntityId).getString();
            graphics.drawString(this.font, entityTag, this.width - MARGIN - this.font.width(entityTag) - 8, MARGIN + 8, ACCENT_BLUE, true);
        }

        if (!statusBanner.isEmpty() && System.currentTimeMillis() < statusBannerExpiresAtMs) {
            int bw = this.font.width(statusBanner) + 12;
            int bx = (this.width - bw) / 2;
            graphics.fill(bx, MARGIN + 4, bx + bw, MARGIN + 20, 0xCC1E3A5F);
            graphics.drawCenteredString(this.font, statusBanner, this.width / 2, MARGIN + 8, TEXT_PRIMARY);
        }

        renderModelList(graphics, mouseX, mouseY);
        renderCenterPreview(graphics, partialTick);
        renderRightTabExtras(graphics, mouseX, mouseY);

        Button activeFilterBtn = filterButtons.get(catalogFilter);
        if (activeFilterBtn != null) {
            graphics.fill(
                    activeFilterBtn.getX() + 1,
                    activeFilterBtn.getY() + activeFilterBtn.getHeight() - 2,
                    activeFilterBtn.getX() + activeFilterBtn.getWidth() - 1,
                    activeFilterBtn.getY() + activeFilterBtn.getHeight(),
                    ACCENT_BLUE
            );
        }

        if (selectedEmote == null) {
            Button activeTabBtn = tabButtons.get(activeTab);
            if (activeTabBtn != null && activeTabBtn.active) {
                graphics.fill(
                        activeTabBtn.getX() + 1,
                        activeTabBtn.getY() + activeTabBtn.getHeight() - 2,
                        activeTabBtn.getX() + activeTabBtn.getWidth() - 1,
                        activeTabBtn.getY() + activeTabBtn.getHeight(),
                        ACCENT_BLUE
                );
            }
        }

        renderPopovers(graphics, mouseX, mouseY);
    }

    private void renderModelList(GuiGraphics graphics, int mouseX, int mouseY) {
        if (visibleRows.isEmpty()) {
            graphics.drawCenteredString(
                    this.font,
                    Component.translatable("gui.gmodmodels.no_models"),
                    listX + listW / 2,
                    listY + listH / 2 - 4,
                    TEXT_MUTED
            );
            return;
        }

        CustomFoldersStore foldersStore = CustomFoldersStore.getInstance();
        boolean popupOpen = hasOpenPopover();
        int totalH = computeModelListTotalHeight();
        int maxScroll = Math.max(0, totalH - listH);
        boolean inModelScrollbar = !popupOpen && maxScroll > 0
                && VerticalScrollbar.isInHitbox(mouseX, mouseY, listX + listW - 6, listX + listW, listY, listY + listH);
        graphics.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);
        int y = listY + 2 - modelScrollOffset;
        for (ModelTreeBuilder.Row row : visibleRows) {
            int h = rowHeight(row);
            if (y + h >= listY && y <= listY + listH) {
                boolean hovered = !popupOpen && !inModelScrollbar && !modelScrollbar.isDragging()
                        && mouseX >= listX + 2 && mouseX <= listX + listW - 6
                        && mouseY >= Math.max(y, listY) && mouseY <= Math.min(y + h - 2, listY + listH);

                if (row instanceof ModelTreeBuilder.CustomFolderRow customFolder) {
                    graphics.fill(listX + 2, y, listX + listW - 6, y + h - 2, hovered ? 0xCC2C2E1E : 0xCC20232C);
                    drawBorder(graphics, listX + 2, y, listW - 8, h - 2,
                            customFolder.containsSelected() ? ACCENT_FOLDER : 0xFF5A4E2A);
                    if (customFolder.containsSelected()) {
                        graphics.fill(listX + 2, y, listX + 4, y + h - 2, ACCENT_FOLDER);
                    }
                    graphics.drawString(this.font, customFolder.expanded() ? "v" : ">", listX + 6, y + 5, ACCENT_FOLDER, false);

                    int actionW = 16;
                    int actionX = listX + listW - 23;
                    boolean showMenuBtn = hovered || customFolder.folderName().equalsIgnoreCase(folderMenuName);
                    if (showMenuBtn) {
                        boolean menuHover = mouseX >= actionX && mouseX <= actionX + actionW && hovered;
                        graphics.fill(actionX, y + 2, actionX + actionW, y + h - 4, menuHover ? 0xFF364962 : 0xFF222E3E);
                        drawBorder(graphics, actionX, y + 2, actionW, h - 6, BORDER_SUBTLE);
                        graphics.drawCenteredString(this.font, "...", actionX + actionW / 2, y + 4, TEXT_PRIMARY);
                    }

                    String countStr = customFolder.visibleCount() == customFolder.totalCount()
                            ? "(" + customFolder.totalCount() + ")"
                            : "(" + customFolder.visibleCount() + "/" + customFolder.totalCount() + ")";
                    int badgeW = this.font.width(countStr);
                    int badgeRight = showMenuBtn ? (actionX - 3) : (listX + listW - 10);
                    graphics.drawString(this.font, countStr, badgeRight - badgeW, y + 5, ACCENT_FOLDER, false);
                    int nameMaxW = Math.max(16, badgeRight - badgeW - (listX + 20) - 3);
                    String folderName = this.font.plainSubstrByWidth("★ " + customFolder.folderName(), nameMaxW);
                    graphics.drawString(this.font, folderName, listX + 15, y + 5, TEXT_PRIMARY, false);
                } else if (row instanceof ModelTreeBuilder.FolderRow folder) {
                    renderStandardFolderRow(graphics, y, h, hovered, folder.expanded(), folder.containsSelected(),
                            GuiText.originTitle(folder.groupKey()), folder.modelCount(),
                            catalogFilter == CatalogFilter.ALL ? EntryKind.MODEL : null);
                } else if (row instanceof ModelTreeBuilder.CatalogFolderRow catFolder) {
                    String folderTitle = catFolder.sectionKind() == EntryKind.EMOTE
                            ? GuiText.emoteCategory(catFolder.displayTitle()).getString()
                            : GuiText.originTitle(catFolder.displayTitle());
                    renderStandardFolderRow(graphics, y, h, hovered, catFolder.expanded(), catFolder.containsSelected(),
                            folderTitle, catFolder.itemCount(),
                            catalogFilter == CatalogFilter.ALL ? catFolder.sectionKind() : null);
                } else if (row instanceof ModelTreeBuilder.ModelRow modelRow) {
                    SourceModelDescriptor desc = modelRow.descriptor();
                    boolean selected = selectedEmote == null && desc.modelId().equals(workingConfig.modelId());
                    String name = desc.displayName().isBlank() ? desc.modelId() : desc.displayName();
                    renderItemRow(graphics, y, h, hovered, selected, EntryKind.MODEL, name, desc.modelId(),
                            catalogFilter == CatalogFilter.ALL,
                            foldersStore.countFoldersContaining(EntryKind.MODEL, desc.modelId()) > 0,
                            false, mouseX);
                } else if (row instanceof ModelTreeBuilder.WeaponRow weaponRow) {
                    SourceModelDescriptor desc = weaponRow.descriptor();
                    boolean selected = selectedEmote == null && desc.modelId().equals(workingConfig.modelId());
                    String name = desc.displayName().isBlank() ? desc.modelId() : desc.displayName();
                    renderItemRow(graphics, y, h, hovered, selected, EntryKind.WEAPON, name, desc.modelId(),
                            catalogFilter == CatalogFilter.ALL,
                            foldersStore.countFoldersContaining(EntryKind.WEAPON, desc.modelId()) > 0,
                            false, mouseX);
                } else if (row instanceof ModelTreeBuilder.EmoteRow emoteRow) {
                    EmoteDefinition emote = emoteRow.emote();
                    boolean selected = selectedEmote != null && emote.id().equalsIgnoreCase(selectedEmote.id());
                    String name = emote.displayName().isBlank() ? emote.id() : emote.displayName();
                    renderItemRow(graphics, y, h, hovered, selected, EntryKind.EMOTE, name, emote.id(),
                            catalogFilter == CatalogFilter.ALL,
                            foldersStore.countFoldersContaining(EntryKind.EMOTE, emote.id()) > 0,
                            false, mouseX);
                } else if (row instanceof ModelTreeBuilder.CustomEntryRow customEntry) {
                    boolean selected = isCustomEntrySelected(customEntry);
                    renderItemRow(graphics, y, h, hovered, selected, customEntry.kind(),
                            customEntry.displayName(), customEntry.subtitle(),
                            true,
                            foldersStore.countFoldersContaining(customEntry.kind(), customEntry.id()) > 0,
                            true, mouseX);
                }
            }
            y += h;
        }
        graphics.disableScissor();

        // Scrollbar track & draggable thumb
        if (maxScroll > 0) {
            VerticalScrollbar.Thumb thumb = VerticalScrollbar.computeThumb(listY, listH, maxScroll, 16, modelScrollOffset);
            int thumbColor = modelScrollbar.isDragging() ? 0xFFFFFFFF : (inModelScrollbar ? 0xFF63B8F5 : ACCENT_BLUE);
            graphics.fill(listX + listW - 4, listY, listX + listW - 1, listY + listH, 0x44000000);
            graphics.fill(listX + listW - 4, thumb.y(), listX + listW - 1, thumb.y() + thumb.height(), thumbColor);
        }
    }

    private void renderStandardFolderRow(
            GuiGraphics graphics,
            int y,
            int h,
            boolean hovered,
            boolean expanded,
            boolean containsSelected,
            String title,
            int count,
            @Nullable EntryKind sectionTag
    ) {
        int tagColor = kindColor(sectionTag != null ? sectionTag : EntryKind.MODEL);
        graphics.fill(listX + 2, y, listX + listW - 6, y + h - 2, hovered ? 0xCC243447 : 0xCC1A2431);
        drawBorder(graphics, listX + 2, y, listW - 8, h - 2, BORDER_SUBTLE);
        if (containsSelected) {
            graphics.fill(listX + 2, y, listX + 4, y + h - 2, tagColor);
        }
        graphics.drawString(this.font, expanded ? "v" : ">", listX + 6, y + 5, ACCENT_BLUE, false);
        String badge = "(" + count + ")";
        int badgeW = this.font.width(badge);
        graphics.drawString(this.font, badge, listX + listW - 10 - badgeW, y + 5, TEXT_MUTED, false);

        int textStartX = listX + 16;
        if (sectionTag != null) {
            String tag = "[" + kindShortTag(sectionTag) + "]";
            graphics.drawString(this.font, tag, textStartX, y + 5, tagColor, false);
            textStartX += this.font.width(tag) + 3;
        }
        int maxW = Math.max(14, (listX + listW - 12 - badgeW) - textStartX);
        String folderName = this.font.plainSubstrByWidth(title, maxW);
        graphics.drawString(this.font, folderName, textStartX, y + 5, TEXT_PRIMARY, false);
    }

    private void renderItemRow(
            GuiGraphics graphics,
            int y,
            int h,
            boolean hovered,
            boolean selected,
            EntryKind kind,
            String name,
            String sub,
            boolean showKindTag,
            boolean inAnyFolder,
            boolean inCustomFolder,
            int mouseX
    ) {
        int accent = kindColor(kind);
        graphics.fill(listX + 6, y, listX + 7, y + h, selected ? accent : BORDER_SUBTLE);
        if (selected) {
            graphics.fill(listX + 10, y, listX + listW - 6, y + h - 2, ACCENT_BLUE_DIM);
            drawBorder(graphics, listX + 10, y, listW - 16, h - 2, accent);
        } else if (hovered) {
            graphics.fill(listX + 10, y, listX + listW - 6, y + h - 2, 0x33FFFFFF);
        }

        int reservedRight = 8;
        boolean showActions = hovered || selected;
        if (showActions) {
            int addX = inCustomFolder ? (listX + listW - 37) : (listX + listW - 22);
            int addY = y + 4;
            boolean addHover = hovered && mouseX >= addX && mouseX <= addX + 14;
            graphics.fill(addX, addY, addX + 14, addY + 14, addHover ? 0xFF2E4766 : 0xFF1A2534);
            drawBorder(graphics, addX, addY, 14, 14, inAnyFolder ? ACCENT_FOLDER : BORDER_SUBTLE);
            graphics.drawCenteredString(this.font, "+", addX + 7, addY + 3, inAnyFolder ? ACCENT_FOLDER : TEXT_PRIMARY);

            if (inCustomFolder) {
                int remX = listX + listW - 21;
                boolean remHover = hovered && mouseX >= remX && mouseX <= remX + 13;
                graphics.fill(remX, addY, remX + 13, addY + 14, remHover ? 0xFF6B2828 : 0xFF28181A);
                drawBorder(graphics, remX, addY, 13, 14, 0xFF8C3B3B);
                graphics.drawCenteredString(this.font, "×", remX + 7, addY + 3, 0xFFFFB4B4);
                reservedRight = 40;
            } else {
                reservedRight = 25;
            }
        } else if (inAnyFolder) {
            graphics.drawString(this.font, "★", listX + listW - 16, y + 6, ACCENT_FOLDER, false);
            reservedRight = 18;
        }

        int textX = listX + 14;
        if (showKindTag) {
            String tag = "[" + kindShortTag(kind) + "]";
            graphics.drawString(this.font, tag, textX, y + 3, accent, false);
            textX += this.font.width(tag) + 3;
        }
        int line1MaxW = Math.max(12, (listX + listW - reservedRight) - textX);
        int line2MaxW = Math.max(12, (listX + listW - reservedRight) - (listX + 14));
        graphics.drawString(this.font, this.font.plainSubstrByWidth(name, line1MaxW), textX, y + 3,
                selected ? TEXT_PRIMARY : 0xFFD9E2EC, false);
        graphics.drawString(this.font, this.font.plainSubstrByWidth(sub, line2MaxW), listX + 14, y + 13,
                TEXT_MUTED, false);
    }

    private void renderCenterPreview(GuiGraphics graphics, float partialTick) {
        int pad = 8;
        int px = centerX + pad;
        int py = centerY + pad;
        int pw = Math.max(32, centerW - pad * 2);
        int ph = Math.max(32, centerH - pad * 2 - 22);

        graphics.fill(px, py, px + pw, py + ph, BG_PANEL_INNER);
        drawBorder(graphics, px, py, pw, ph, BORDER_SUBTLE);

        IClientModelRenderer renderer = ClientRendererRegistry.get();
        if (renderer instanceof SourceModelRenderer sourceRenderer && selectedEmote != null) {
            float elapsedSec = Math.max(0.0f, (System.nanoTime() - emotePreviewStartNanos) * 1.0e-9f);
            sourceRenderer.renderGuiPreviewWithEmote(
                    graphics,
                    px + 2,
                    py + 2,
                    pw - 4,
                    ph - 4,
                    preview.yawDeg(),
                    preview.pitchDeg(),
                    preview.zoom(),
                    preview.panX(),
                    preview.panY(),
                    preview.panZ(),
                    workingConfig,
                    selectedEmote,
                    elapsedSec,
                    partialTick
            );
        } else if (renderer != null) {
            renderer.renderGuiPreview(
                    graphics,
                    px + 2,
                    py + 2,
                    pw - 4,
                    ph - 4,
                    preview.yawDeg(),
                    preview.pitchDeg(),
                    preview.zoom(),
                    preview.panX(),
                    preview.panY(),
                    preview.panZ(),
                    workingConfig,
                    partialTick
            );
        } else {
            graphics.drawCenteredString(this.font,
                    Component.translatable("gui.gmodmodels.preview.unavailable"),
                    px + pw / 2, py + ph / 2, TEXT_MUTED);
        }

        String modelLabel;
        if (selectedEmote != null) {
            modelLabel = selectedEmote.displayName() + " (" + GuiText.emoteCategory(selectedEmote.category()).getString() + ")";
        } else {
            modelLabel = workingConfig.isActive()
                    ? workingConfig.modelId()
                    : Component.translatable("gui.gmodmodels.preview.vanilla").getString();
        }
        graphics.drawCenteredString(
                this.font,
                this.font.plainSubstrByWidth(modelLabel, pw),
                centerX + centerW / 2,
                py + ph + 4,
                TEXT_PRIMARY
        );
        String hintText = this.font.plainSubstrByWidth(
                Component.translatable("gui.gmodmodels.preview_hint").getString(), pw);
        graphics.drawCenteredString(
                this.font,
                hintText,
                centerX + centerW / 2,
                py + ph + 14,
                TEXT_MUTED
        );
    }

    private void renderRightTabExtras(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = rightX + 8;
        int w = Math.max(80, rightW - 16);

        if (selectedEmote != null) {
            renderEmoteInspectorExtras(graphics, x, w);
            return;
        }

        if (activeTab == RightTab.BODYGROUPS && (loadedModel == null || loadedModel.bodyParts().isEmpty())) {
            graphics.drawCenteredString(this.font, Component.translatable("gui.gmodmodels.bodygroups.none"), rightX + rightW / 2, rightContentY + 12, TEXT_MUTED);
        } else if (activeTab == RightTab.FLEXES && (loadedModel == null || loadedModel.flexNames().isEmpty())) {
            graphics.drawCenteredString(this.font, Component.translatable("gui.gmodmodels.flexes.none"), rightX + rightW / 2, rightContentY + 36, TEXT_MUTED);
        } else if (activeTab == RightTab.COLOR) {
            int swatchColor = 0xFF000000 | workingConfig.playerColorRgb();
            graphics.fill(x, rightContentY, x + w, rightContentY + 20, swatchColor);
            drawBorder(graphics, x, rightContentY, w, 20, BORDER_SUBTLE);
            String hex = String.format(Locale.ROOT, "#%06X", workingConfig.playerColorRgb());
            int lum = (((workingConfig.playerColorRgb() >> 16) & 0xFF) * 299
                    + ((workingConfig.playerColorRgb() >> 8) & 0xFF) * 587
                    + (workingConfig.playerColorRgb() & 0xFF) * 114) / 1000;
            graphics.drawCenteredString(this.font, hex, x + w / 2, rightContentY + 6, lum > 140 ? 0xFF101418 : TEXT_PRIMARY);
        } else if (activeTab == RightTab.WEAPON) {
            if (!workingConfig.isActive() || !workingWeaponConfig.isConfigured()) {
                graphics.drawCenteredString(
                        this.font,
                        Component.translatable("gui.gmodmodels.weapon.select_model"),
                        rightX + rightW / 2,
                        rightContentY + 24,
                        TEXT_MUTED
                );
            } else {
                graphics.enableScissor(rightX + 4, rightContentY, rightX + rightW - 6, rightContentBottom);
                int cardY = rightContentY - rightScrollOffset;
                int cardH = 28;
                WeaponCategory detected = weaponClassification != null
                        ? weaponClassification.category()
                        : workingWeaponConfig.category();
                int badgeColor = detected == WeaponCategory.RANGED ? ACCENT_RANGED : ACCENT_MELEE;

                graphics.fill(x, cardY, x + w, cardY + cardH, BG_PANEL_INNER);
                drawBorder(graphics, x, cardY, w, cardH, BORDER_SUBTLE);
                graphics.fill(x, cardY, x + 3, cardY + cardH, badgeColor);

                int textMaxW = Math.max(24, w - 12);
                Component detectedText = Component.translatable(detected == WeaponCategory.RANGED
                        ? "gui.gmodmodels.weapon.auto_ranged"
                        : "gui.gmodmodels.weapon.auto_melee");
                graphics.drawString(
                        this.font,
                        this.font.plainSubstrByWidth(detectedText.getString(), textMaxW),
                        x + 7,
                        cardY + 4,
                        badgeColor,
                        false
                );

                Component pairLine;
                String worldId = workingWeaponConfig.worldModelId();
                String viewId = workingWeaponConfig.modelId();
                if (!worldId.isBlank() && !worldId.equalsIgnoreCase(viewId)) {
                    if (workingConfig.modelId().equalsIgnoreCase(worldId)) {
                        pairLine = Component.translatable("gui.gmodmodels.weapon.view_model", shortModelName(viewId));
                    } else {
                        pairLine = Component.translatable("gui.gmodmodels.weapon.world_model", shortModelName(worldId));
                    }
                } else {
                    pairLine = Component.translatable("gui.gmodmodels.weapon.single_model", shortModelName(viewId));
                }
                graphics.drawString(
                        this.font,
                        this.font.plainSubstrByWidth(pairLine.getString(), textMaxW),
                        x + 7,
                        cardY + 15,
                        TEXT_MUTED,
                        false
                );

                int animHeaderY = cardY + WEAPON_INFO_HEADER_H + WEAPON_CONTROLS_H;
                Component animHeader = Component.translatable(
                        "gui.gmodmodels.weapon.animations", getWeaponSequences().size());
                graphics.drawString(
                        this.font,
                        this.font.plainSubstrByWidth(animHeader.getString(), w),
                        x,
                        animHeaderY + 2,
                        TEXT_PRIMARY,
                        false
                );
                graphics.disableScissor();
            }
        }

        if (rightMaxScroll > 0) {
            int trackH = Math.max(16, rightContentBottom - rightContentY);
            VerticalScrollbar.Thumb thumb = VerticalScrollbar.computeThumb(
                    rightContentY, trackH, rightMaxScroll, 16, rightScrollOffset);
            boolean barHovered = !hasOpenPopover()
                    && VerticalScrollbar.isInHitbox(mouseX, mouseY, rightX + rightW - 7, rightX + rightW, rightContentY, rightContentBottom);
            int thumbColor = rightScrollbar.isDragging() ? 0xFFFFFFFF : (barHovered ? 0xFF63B8F5 : ACCENT_BLUE);
            graphics.fill(rightX + rightW - 4, rightContentY, rightX + rightW - 1, rightContentBottom, 0x44000000);
            graphics.fill(rightX + rightW - 4, thumb.y(), rightX + rightW - 1, thumb.y() + thumb.height(), thumbColor);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (folderInputOpen && folderNameBox != null && folderNameBox.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                commitFolderInput();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                cancelFolderInput();
                return true;
            }
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && hasOpenPopover()) {
            closePopovers();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_R && hasShiftDown() && !(folderInputOpen && folderNameBox != null && folderNameBox.isFocused())) {
            preview.reset();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (handlePopoverClick(mouseX, mouseY, button)) {
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int modelMaxScroll = Math.max(0, computeModelListTotalHeight() - listH);
            if (modelMaxScroll > 0
                    && VerticalScrollbar.isInHitbox(mouseX, mouseY, listX + listW - 6, listX + listW, listY, listY + listH)) {
                modelScrollOffset = modelScrollbar.beginDrag(mouseY, listY, listH, modelMaxScroll, 16, modelScrollOffset);
                return true;
            }
            if (rightMaxScroll > 0
                    && VerticalScrollbar.isInHitbox(mouseX, mouseY, rightX + rightW - 7, rightX + rightW, rightContentY, rightContentBottom)) {
                int trackH = Math.max(16, rightContentBottom - rightContentY);
                int nextOffset = rightScrollbar.beginDrag(mouseY, rightContentY, trackH, rightMaxScroll, 16, rightScrollOffset);
                if (nextOffset != rightScrollOffset) {
                    rightScrollOffset = nextOffset;
                    rebuildTabWidgets();
                }
                return true;
            }
        }
        if ((button == 0 || button == 1) && isInside(mouseX, mouseY, listX, listY, listW, listH)) {
            double clickY = mouseY - listY - 2 + modelScrollOffset;
            int rowTop = 0;
            for (ModelTreeBuilder.Row row : visibleRows) {
                int h = rowHeight(row);
                if (clickY >= rowTop && clickY < rowTop + h) {
                    int rowScreenY = listY + 2 + rowTop - modelScrollOffset;
                    if (handleTreeRowClick(row, mouseX, rowScreenY, button)) {
                        return true;
                    }
                }
                rowTop += h;
            }
        }
        if (button == 0 && isInside(mouseX, mouseY, centerX + 8, centerY + 8, centerW - 16, centerH - 38)) {
            draggingPreview = true;
            panningPreview = false;
            return true;
        }
        if (button == 1 && isInside(mouseX, mouseY, centerX + 8, centerY + 8, centerW - 16, centerH - 38)) {
            draggingPreview = false;
            panningPreview = true;
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && modelScrollbar.isDragging()) {
            int maxScroll = Math.max(0, computeModelListTotalHeight() - listH);
            if (maxScroll > 0) {
                modelScrollOffset = modelScrollbar.dragTo(mouseY, listY, listH, maxScroll, 16);
            }
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && rightScrollbar.isDragging()) {
            if (rightMaxScroll > 0) {
                int trackH = Math.max(16, rightContentBottom - rightContentY);
                int nextOffset = rightScrollbar.dragTo(mouseY, rightContentY, trackH, rightMaxScroll, 16);
                if (nextOffset != rightScrollOffset) {
                    rightScrollOffset = nextOffset;
                    rebuildTabWidgets();
                }
            }
            return true;
        }
        if (button == 0 && draggingPreview) {
            preview.rotate((float) dragX, (float) dragY);
            return true;
        }
        if (button == 1 && panningPreview) {
            preview.panScreen((float) dragX, (float) dragY, 0.01f);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        WeaponSettingsStore.getInstance().saveIfDirty();
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && modelScrollbar.endDrag()) {
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && rightScrollbar.endDrag()) {
            return true;
        }
        if (button == 0 && draggingPreview) {
            draggingPreview = false;
            return true;
        }
        if (button == 1 && panningPreview) {
            panningPreview = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (isInside(mouseX, mouseY, listX, listY, listW, listH)) {
            int maxScroll = Math.max(0, computeModelListTotalHeight() - listH);
            modelScrollOffset = Mth.clamp(modelScrollOffset - (int) (scrollY * 18), 0, maxScroll);
            return true;
        }
        if (isInside(mouseX, mouseY, centerX + 8, centerY + 8, centerW - 16, centerH - 38)) {
            if (hasShiftDown()) {
                preview.panDepth((float) scrollY * 0.05f);
            } else {
                preview.zoomBy((float) scrollY);
            }
            return true;
        }
        if (isInside(mouseX, mouseY, rightX, rightContentY, rightW, rightContentBottom - rightContentY) && rightMaxScroll > 0) {
            rightScrollOffset = Mth.clamp(rightScrollOffset - (int) (scrollY * 18), 0, rightMaxScroll);
            rebuildTabWidgets();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void selectModel(SourceModelDescriptor desc) {
        this.selectedEmote = null;
        if (desc.modelId().equalsIgnoreCase(workingConfig.modelId())) {
            rebuildTabWidgets();
            return;
        }
        flushPerModelRotations();
        WeaponSettingsStore.getInstance().saveIfDirty();
        workingConfig = workingConfig.withModelId(desc.modelId());
        workingConfig = workingConfig.withYawOffsetDeg(ModelRotationStore.getInstance().getRotation(desc.modelId()));
        loadActiveModelDetails();
        rightScrollOffset = 0;
        rebuildTabWidgets();
    }

    private void recordActiveModelRotationAndFlush() {
        if (workingConfig.isActive()) {
            ModelRotationStore.getInstance().setRotation(workingConfig.modelId(), workingConfig.yawOffsetDeg());
            modifiedRotationModels.add(workingConfig.modelId());
        }
        flushPerModelRotations();
    }

    private void flushPerModelRotations() {
        ModelRotationStore store = ModelRotationStore.getInstance();
        store.saveIfDirty();
        if (!modifiedRotationModels.isEmpty() && Minecraft.getInstance().getConnection() != null) {
            Map<String, Float> delta = new LinkedHashMap<>();
            for (String modelId : modifiedRotationModels) {
                String key = ModelRotationStore.normalizeKey(modelId);
                if (!key.isEmpty()) {
                    delta.put(key, store.getRotation(key));
                }
            }
            if (!delta.isEmpty()) {
                PacketDistributor.sendToServer(new ModNetworking.SyncModelRotationsC2SPayload(delta));
            }
        }
        modifiedRotationModels.clear();
    }

    private void reloadModelsAndCaches() {
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null) {
            manager.reloadAll();
        }
        IClientModelRenderer renderer = ClientRendererRegistry.get();
        if (renderer != null) {
            renderer.invalidateGpuCaches();
        }
        refreshAvailableModels();
        rebuildTabWidgets();
        setStatusBanner(Component.translatable("gui.gmodmodels.status.reloaded_models", allModels.size()).getString());
    }

    private void openModelsFolder() {
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return;
        }
        Path dir = manager.getModelsDirectory();
        try {
            Files.createDirectories(dir);
            Util.getPlatform().openPath(dir);
        } catch (IOException ex) {
            setStatusBanner(Component.translatable("gui.gmodmodels.status.open_folder_failed").getString());
        }
    }

    private void refreshAvailableModels() {
        allModels.clear();
        catalogItems.clear();
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null) {
            allModels.addAll(manager.listModels());
        }
        catalogItems.addAll(ModelTreeBuilder.buildCatalogItems(
                manager, allModels, EmoteCatalog.getInstance().listAll()));
        if (workingConfig.isActive()) {
            for (SourceModelDescriptor desc : allModels) {
                if (desc.modelId().equalsIgnoreCase(workingConfig.modelId())
                        && !desc.modelId().equals(workingConfig.modelId())) {
                    workingConfig = workingConfig.withModelId(desc.modelId());
                    break;
                }
            }
        }
        if (!initializedAutoExpand) {
            initializedAutoExpand = true;
            CustomFoldersStore store = CustomFoldersStore.getInstance();
            if (store.hasSavedExpandedGroups()) {
                expandedGroups.addAll(store.getExpandedGroups());
                if (openedForWeaponShortcut) {
                    ModelTreeBuilder.findGroupForModel(allModels, workingConfig.modelId()).ifPresent(group ->
                            expandedGroups.add("weapon:" + group));
                }
            } else {
                ModelTreeBuilder.findGroupForModel(allModels, workingConfig.modelId()).ifPresent(group -> {
                    expandedGroups.add(group);
                    expandedGroups.add("weapon:" + group);
                });
            }
            Set<String> collapsedCustom = store.getCollapsedCustomFolders();
            for (CustomFolder folder : store.listFolders()) {
                String key = folder.name().toLowerCase(Locale.ROOT);
                if (!collapsedCustom.contains(key)) {
                    expandedCustomFolders.add(key);
                }
            }
        }
        rebuildVisibleRows();
        loadActiveModelDetails();
    }

    private static CatalogFilter parseCatalogFilter(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return CatalogFilter.ALL;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "MODELS" -> CatalogFilter.MODELS;
            case "WEAPONS" -> CatalogFilter.WEAPONS;
            case "EMOTES" -> CatalogFilter.EMOTES;
            default -> CatalogFilter.ALL;
        };
    }

    private void persistBrowserState() {
        if (!layoutInitialized) {
            return;
        }
        CustomFoldersStore store = CustomFoldersStore.getInstance();
        if (!openedForWeaponShortcut) {
            store.setLastCatalogFilter(catalogFilter.name());
        }
        if (searchQuery.isBlank()) {
            store.setModelScrollOffset(catalogFilter.name(), modelScrollOffset);
            store.setExpandedGroups(expandedGroups);
            Set<String> collapsedCustom = new LinkedHashSet<>();
            for (CustomFolder folder : store.listFolders()) {
                String key = folder.name().toLowerCase(Locale.ROOT);
                if (!expandedCustomFolders.contains(key)) {
                    collapsedCustom.add(key);
                }
            }
            store.setCollapsedCustomFolders(collapsedCustom);
        }
    }

    private void rebuildVisibleRows() {
        visibleRows.clear();
        EntryKind selectedKind = selectedEmote != null
                ? EntryKind.EMOTE
                : (catalogFilter == CatalogFilter.WEAPONS ? EntryKind.WEAPON : EntryKind.MODEL);
        String selectedId = selectedEmote != null ? selectedEmote.id() : workingConfig.modelId();
        visibleRows.addAll(ModelTreeBuilder.buildCatalogRows(
                catalogItems,
                CustomFoldersStore.getInstance().listFolders(),
                catalogFilter,
                searchQuery,
                expandedGroups,
                expandedCustomFolders,
                collapsedDuringSearch,
                selectedKind,
                selectedId
        ));
        if (listH > 0) {
            modelScrollOffset = Mth.clamp(modelScrollOffset, 0, Math.max(0, computeModelListTotalHeight() - listH));
        }
    }

    private static int rowHeight(ModelTreeBuilder.Row row) {
        if (row instanceof ModelTreeBuilder.FolderRow
                || row instanceof ModelTreeBuilder.CatalogFolderRow
                || row instanceof ModelTreeBuilder.CustomFolderRow) {
            return FOLDER_ROW_HEIGHT;
        }
        return MODEL_ROW_HEIGHT;
    }

    private Component filterButtonLabel(CatalogFilter filter) {
        return switch (filter) {
            case ALL -> Component.translatable("gui.gmodmodels.filter.all");
            case MODELS -> Component.translatable("gui.gmodmodels.filter.models");
            case WEAPONS -> Component.translatable("gui.gmodmodels.filter.weapons");
            case EMOTES -> Component.translatable("gui.gmodmodels.filter.emotes");
        };
    }

    private static int kindColor(EntryKind kind) {
        return switch (kind) {
            case MODEL -> ACCENT_BLUE;
            case WEAPON -> ACCENT_MELEE;
            case EMOTE -> ACCENT_EMOTE;
        };
    }

    private static String kindShortTag(EntryKind kind) {
        return switch (kind) {
            case MODEL -> Component.translatable("gui.gmodmodels.tag.model").getString();
            case WEAPON -> Component.translatable("gui.gmodmodels.tag.weapon").getString();
            case EMOTE -> Component.translatable("gui.gmodmodels.tag.emote").getString();
        };
    }

    private boolean isCustomEntrySelected(ModelTreeBuilder.CustomEntryRow entry) {
        if (entry.kind() == EntryKind.EMOTE) {
            return selectedEmote != null && entry.id().equalsIgnoreCase(selectedEmote.id());
        }
        return selectedEmote == null && entry.id().equalsIgnoreCase(workingConfig.modelId());
    }

    private void buildEmoteInspectorWidgets(int x, int w) {
        rightMaxScroll = 0;
        rightScrollOffset = 0;
        EmoteDefinition emote = this.selectedEmote;
        if (emote == null) {
            return;
        }

        int y = rightY + 10;
        addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.emote.play_now"), btn -> {
            ClientEmoteController.getInstance().startLocalEmote(emote.id());
            onClose();
        }).bounds(x, y, w, 20).build());
        y += 24;

        EmotePreferencesStore prefs = EmotePreferencesStore.getInstance();
        boolean fav = prefs.isFavorite(emote.id());
        addTabWidget(Button.builder(Component.translatable(fav
                        ? "gui.gmodmodels.emote.fav_remove"
                        : "gui.gmodmodels.emote.fav_add"), btn -> {
            prefs.toggleFavorite(emote.id());
            rebuildTabWidgets();
        }).bounds(x, y, w, 20).build());
        y += 24;

        int folderBtnY = y;
        int folderCount = CustomFoldersStore.getInstance().countFoldersContaining(EntryKind.EMOTE, emote.id());
        addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.folders.manage", folderCount), btn -> {
            openFolderPicker(new FolderEntry(EntryKind.EMOTE, emote.id()), emote.displayName(), x, folderBtnY + 20);
        }).bounds(x, y, w, 20).build());
        y += 24;

        addTabWidget(Button.builder(Component.translatable("gui.gmodmodels.emote.open_wheel"), btn -> {
            flushPerModelRotations();
            WeaponSettingsStore.getInstance().saveIfDirty();
            CustomFoldersStore.getInstance().saveIfDirty();
            EmoteWheelScreen.open();
        }).bounds(x, y, w, 20).build());
    }

    private void renderEmoteInspectorExtras(GuiGraphics graphics, int x, int w) {
        EmoteDefinition emote = this.selectedEmote;
        if (emote == null) {
            return;
        }
        int cardY = rightY + 114;
        int cardH = Math.max(54, rightContentBottom - cardY);
        graphics.fill(x, cardY, x + w, cardY + cardH, BG_PANEL_INNER);
        drawBorder(graphics, x, cardY, w, cardH, BORDER_SUBTLE);
        graphics.fill(x, cardY, x + 3, cardY + cardH, ACCENT_EMOTE);

        int maxW = Math.max(24, w - 12);
        int ty = cardY + 6;
        graphics.drawString(this.font, Component.translatable("gui.gmodmodels.emote.panel_title"), x + 7, ty, ACCENT_EMOTE, false);
        ty += 12;
        graphics.drawString(this.font, this.font.plainSubstrByWidth(emote.displayName(), maxW), x + 7, ty, TEXT_PRIMARY, false);
        ty += 11;
        graphics.drawString(this.font, this.font.plainSubstrByWidth(
                GuiText.emoteCategory(emote.category()).getString() + " | " + emote.id(), maxW), x + 7, ty, TEXT_MUTED, false);
        ty += 13;

        List<String> flags = new ArrayList<>();
        if (emote.looping()) {
            flags.add(Component.translatable("gui.gmodmodels.emote.badge.loop").getString());
        }
        if (emote.traversal()) {
            flags.add(Component.translatable("gui.gmodmodels.emote.badge.walk").getString());
        }
        if (emote.hasAudio()) {
            flags.add(Component.translatable("gui.gmodmodels.emote.badge.audio").getString());
        }
        if (!flags.isEmpty() && ty + 10 < cardY + cardH) {
            graphics.drawString(this.font, this.font.plainSubstrByWidth(String.join(" • ", flags), maxW), x + 7, ty, ACCENT_BLUE, false);
            ty += 12;
        }
        if (ty + 10 < cardY + cardH) {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(Component.translatable("gui.gmodmodels.emote.preview_note").getString(), maxW),
                    x + 7, ty, TEXT_MUTED, false);
        }
    }

    private void beginCreateFolder(@Nullable FolderEntry autoAddEntry) {
        closePopovers();
        this.folderInputOpen = true;
        this.renamingFolderName = null;
        this.folderNameDraft = "";
        this.pendingAddAfterCreate = autoAddEntry;
        this.init();
    }

    private void beginRenameFolder(String existingName) {
        closePopovers();
        this.folderInputOpen = true;
        this.renamingFolderName = existingName;
        this.folderNameDraft = existingName;
        this.pendingAddAfterCreate = null;
        this.init();
    }

    private void commitFolderInput() {
        String clean = CustomFoldersStore.sanitizeFolderName(folderNameBox != null ? folderNameBox.getValue() : folderNameDraft);
        CustomFoldersStore store = CustomFoldersStore.getInstance();
        if (renamingFolderName != null) {
            String oldName = renamingFolderName;
            if (store.renameFolder(oldName, clean)) {
                expandedCustomFolders.remove(oldName.toLowerCase(Locale.ROOT));
                expandedCustomFolders.add(clean.toLowerCase(Locale.ROOT));
                folderInputOpen = false;
                renamingFolderName = null;
                folderNameDraft = "";
                setStatusBanner(Component.translatable("gui.gmodmodels.folders.renamed", clean).getString());
                this.init();
            } else {
                setStatusBanner(Component.translatable("gui.gmodmodels.folders.duplicate").getString());
            }
        } else {
            if (store.createFolder(clean)) {
                expandedCustomFolders.add(clean.toLowerCase(Locale.ROOT));
                FolderEntry pending = this.pendingAddAfterCreate;
                this.pendingAddAfterCreate = null;
                if (pending != null) {
                    store.addItem(clean, pending.kind(), pending.id());
                }
                folderInputOpen = false;
                folderNameDraft = "";
                modelScrollOffset = 0;
                setStatusBanner(Component.translatable("gui.gmodmodels.folders.created", clean).getString());
                this.init();
            } else {
                setStatusBanner(Component.translatable("gui.gmodmodels.folders.duplicate").getString());
            }
        }
    }

    private void cancelFolderInput() {
        folderInputOpen = false;
        renamingFolderName = null;
        folderNameDraft = "";
        pendingAddAfterCreate = null;
        this.init();
    }

    private boolean hasOpenPopover() {
        return pickerTargetEntry != null || folderMenuName != null;
    }

    private void closePopovers() {
        pickerTargetEntry = null;
        pickerTargetLabel = "";
        folderMenuName = null;
    }

    private void openFolderPicker(FolderEntry entry, String label, int anchorX, int anchorY) {
        this.folderMenuName = null;
        this.pickerTargetEntry = entry;
        this.pickerTargetLabel = label != null ? label : entry.id();
        recomputePickerBounds(anchorX, anchorY);
    }

    private void recomputePickerBounds(int anchorX, int anchorY) {
        List<CustomFolder> folders = CustomFoldersStore.getInstance().listFolders();
        int rowCount = Math.max(1, folders.size()) + 1; // +1 for "+ Create Folder" row
        pickerW = 158;
        pickerH = 20 + rowCount * PICKER_ROW_H + 4;
        pickerX = Mth.clamp(anchorX, MARGIN + 4, Math.max(MARGIN + 4, this.width - pickerW - MARGIN - 4));
        pickerY = Mth.clamp(anchorY, MARGIN + HEADER_HEIGHT + 2, Math.max(MARGIN + HEADER_HEIGHT + 2, this.height - pickerH - MARGIN - 4));
    }

    private void openFolderContextMenu(String folderName, int anchorX, int anchorY) {
        this.pickerTargetEntry = null;
        this.folderMenuName = folderName;
        this.folderMenuW = 126;
        this.folderMenuH = 20 + 2 * PICKER_ROW_H + 4;
        this.folderMenuX = Mth.clamp(anchorX, MARGIN + 4, Math.max(MARGIN + 4, this.width - folderMenuW - MARGIN - 4));
        this.folderMenuY = Mth.clamp(anchorY, MARGIN + HEADER_HEIGHT + 2, Math.max(MARGIN + HEADER_HEIGHT + 2, this.height - folderMenuH - MARGIN - 4));
    }

    private boolean handleTreeRowClick(ModelTreeBuilder.Row row, double mouseX, int rowScreenY, int button) {
        if (row instanceof ModelTreeBuilder.CustomFolderRow customFolder) {
            int actionX = listX + listW - 23;
            if (button == 1 || (button == 0 && mouseX >= actionX && mouseX <= actionX + 16)) {
                openFolderContextMenu(customFolder.folderName(), (int) mouseX + 4, rowScreenY + 14);
                return true;
            }
            if (!searchQuery.trim().isEmpty()) {
                String collapseKey = "custom:" + customFolder.folderName().toLowerCase(Locale.ROOT);
                if (!collapsedDuringSearch.remove(collapseKey)) {
                    collapsedDuringSearch.add(collapseKey);
                }
            } else {
                String key = customFolder.folderName().toLowerCase(Locale.ROOT);
                if (!expandedCustomFolders.remove(key)) {
                    expandedCustomFolders.add(key);
                }
            }
            rebuildVisibleRows();
            return true;
        }
        if (row instanceof ModelTreeBuilder.FolderRow folder) {
            Set<String> targetSet = !searchQuery.trim().isEmpty() ? collapsedDuringSearch : expandedGroups;
            if (!targetSet.remove(folder.groupKey())) {
                targetSet.add(folder.groupKey());
            }
            rebuildVisibleRows();
            return true;
        }
        if (row instanceof ModelTreeBuilder.CatalogFolderRow catFolder) {
            Set<String> targetSet = !searchQuery.trim().isEmpty() ? collapsedDuringSearch : expandedGroups;
            if (!targetSet.remove(catFolder.groupKey())) {
                targetSet.add(catFolder.groupKey());
            }
            rebuildVisibleRows();
            return true;
        }
        if (row instanceof ModelTreeBuilder.ModelRow modelRow) {
            SourceModelDescriptor desc = modelRow.descriptor();
            int addX = listX + listW - 22;
            if (button == 1 || (mouseX >= addX && mouseX <= addX + 14)) {
                openFolderPicker(new FolderEntry(EntryKind.MODEL, desc.modelId()), desc.displayName(),
                        listX + listW + 4, rowScreenY);
                return true;
            }
            if (activeTab == RightTab.WEAPON) {
                activeTab = RightTab.POSE_SCALE;
            }
            selectModel(desc);
            rebuildVisibleRows();
            return true;
        }
        if (row instanceof ModelTreeBuilder.WeaponRow weaponRow) {
            SourceModelDescriptor desc = weaponRow.descriptor();
            int addX = listX + listW - 22;
            if (button == 1 || (mouseX >= addX && mouseX <= addX + 14)) {
                openFolderPicker(new FolderEntry(EntryKind.WEAPON, desc.modelId()), desc.displayName(),
                        listX + listW + 4, rowScreenY);
                return true;
            }
            activeTab = RightTab.WEAPON;
            selectModel(desc);
            rebuildVisibleRows();
            return true;
        }
        if (row instanceof ModelTreeBuilder.EmoteRow emoteRow) {
            EmoteDefinition emote = emoteRow.emote();
            int addX = listX + listW - 22;
            if (button == 1 || (mouseX >= addX && mouseX <= addX + 14)) {
                openFolderPicker(new FolderEntry(EntryKind.EMOTE, emote.id()), emote.displayName(),
                        listX + listW + 4, rowScreenY);
                return true;
            }
            selectEmote(emote);
            rebuildVisibleRows();
            return true;
        }
        if (row instanceof ModelTreeBuilder.CustomEntryRow customEntry) {
            int remX = listX + listW - 21;
            int addX = listX + listW - 37;
            if (button == 0 && mouseX >= remX && mouseX <= remX + 13) {
                CustomFoldersStore.getInstance().removeItem(customEntry.folderName(), customEntry.kind(), customEntry.id());
                setStatusBanner(Component.translatable("gui.gmodmodels.folders.removed", customEntry.folderName()).getString());
                rebuildVisibleRows();
                return true;
            }
            if (button == 1 || (mouseX >= addX && mouseX <= addX + 14)) {
                openFolderPicker(new FolderEntry(customEntry.kind(), customEntry.id()),
                        customEntry.displayName(), listX + listW + 4, rowScreenY);
                return true;
            }
            if (customEntry.kind() == EntryKind.EMOTE) {
                EmoteDefinition resolved = customEntry.emoteDefinition() != null
                        ? customEntry.emoteDefinition()
                        : EmoteCatalog.getInstance().findById(customEntry.id());
                if (resolved != null) {
                    selectEmote(resolved);
                } else {
                    setStatusBanner(Component.translatable("gui.gmodmodels.status.missing_gma", customEntry.id()).getString());
                }
            } else {
                SourceModelDescriptor resolvedDesc = customEntry.modelDescriptor();
                if (resolvedDesc == null) {
                    ISourceModelManager manager = SourceModelRegistry.get();
                    if (manager != null) {
                        for (SourceModelDescriptor cand : allModels) {
                            if (cand.modelId().equalsIgnoreCase(customEntry.id())) {
                                resolvedDesc = cand;
                                break;
                            }
                        }
                    }
                }
                if (resolvedDesc != null) {
                    if (customEntry.kind() == EntryKind.WEAPON) {
                        activeTab = RightTab.WEAPON;
                    } else if (activeTab == RightTab.WEAPON) {
                        activeTab = RightTab.POSE_SCALE;
                    }
                    selectModel(resolvedDesc);
                } else {
                    setStatusBanner(Component.translatable("gui.gmodmodels.status.missing_model", customEntry.id()).getString());
                }
            }
            rebuildVisibleRows();
            return true;
        }
        return false;
    }

    private void selectEmote(EmoteDefinition emote) {
        this.selectedEmote = emote;
        this.emotePreviewStartNanos = System.nanoTime();
        rebuildTabWidgets();
    }

    private boolean handlePopoverClick(double mouseX, double mouseY, int button) {
        if (pickerTargetEntry != null) {
            if (isInside(mouseX, mouseY, pickerX, pickerY, pickerW, pickerH)) {
                if (button == 0) {
                    List<CustomFolder> folders = CustomFoldersStore.getInstance().listFolders();
                    int listStartY = pickerY + 20;
                    int idx = (int) ((mouseY - listStartY) / PICKER_ROW_H);
                    if (mouseY >= listStartY) {
                        if (!folders.isEmpty() && idx >= 0 && idx < folders.size()) {
                            String fname = folders.get(idx).name();
                            boolean added = CustomFoldersStore.getInstance().toggleItem(
                                    fname, pickerTargetEntry.kind(), pickerTargetEntry.id());
                            setStatusBanner(Component.translatable(
                                    added ? "gui.gmodmodels.folders.added" : "gui.gmodmodels.folders.removed", fname).getString());
                            rebuildVisibleRows();
                            if (selectedEmote != null) {
                                rebuildTabWidgets();
                            }
                            return true;
                        }
                        int createIdx = folders.isEmpty() ? 1 : folders.size();
                        if (idx == createIdx) {
                            beginCreateFolder(pickerTargetEntry);
                            return true;
                        }
                    }
                }
                return true;
            }
            closePopovers();
            return true;
        }
        if (folderMenuName != null) {
            if (isInside(mouseX, mouseY, folderMenuX, folderMenuY, folderMenuW, folderMenuH)) {
                if (button == 0 && mouseY >= folderMenuY + 20) {
                    int idx = (int) ((mouseY - (folderMenuY + 20)) / PICKER_ROW_H);
                    String target = folderMenuName;
                    if (idx == 0) {
                        beginRenameFolder(target);
                    } else if (idx == 1) {
                        CustomFoldersStore.getInstance().deleteFolder(target);
                        expandedCustomFolders.remove(target.toLowerCase(Locale.ROOT));
                        closePopovers();
                        setStatusBanner(Component.translatable("gui.gmodmodels.folders.deleted", target).getString());
                        rebuildVisibleRows();
                    }
                }
                return true;
            }
            closePopovers();
            return true;
        }
        return false;
    }

    private void renderPopovers(GuiGraphics graphics, int mouseX, int mouseY) {
        if (pickerTargetEntry != null) {
            graphics.pose().pushPose();
            graphics.pose().translate(0.0f, 0.0f, 200.0f);
            graphics.fill(pickerX, pickerY, pickerX + pickerW, pickerY + pickerH, 0xF2121922);
            drawBorder(graphics, pickerX, pickerY, pickerW, pickerH, ACCENT_BLUE);
            graphics.fill(pickerX, pickerY, pickerX + pickerW, pickerY + 18, 0xFF1A2534);
            String title = Component.translatable("gui.gmodmodels.folders.picker_title").getString()
                    + ": " + pickerTargetLabel;
            graphics.drawString(this.font, this.font.plainSubstrByWidth(title, pickerW - 10),
                    pickerX + 5, pickerY + 5, TEXT_PRIMARY, false);

            CustomFoldersStore store = CustomFoldersStore.getInstance();
            List<CustomFolder> folders = store.listFolders();
            int y = pickerY + 20;
            if (folders.isEmpty()) {
                graphics.drawString(this.font,
                        this.font.plainSubstrByWidth(Component.translatable("gui.gmodmodels.folders.none").getString(), pickerW - 10),
                        pickerX + 6, y + 5, TEXT_MUTED, false);
                y += PICKER_ROW_H;
            } else {
                for (CustomFolder folder : folders) {
                    boolean rowHover = isInside(mouseX, mouseY, pickerX + 2, y, pickerW - 4, PICKER_ROW_H - 1);
                    boolean checked = store.containsItem(folder.name(), pickerTargetEntry.kind(), pickerTargetEntry.id());
                    if (rowHover) {
                        graphics.fill(pickerX + 2, y, pickerX + pickerW - 2, y + PICKER_ROW_H - 1, 0x33FFFFFF);
                    }
                    String mark = checked ? "[✓] " : "[ ] ";
                    graphics.drawString(this.font, mark, pickerX + 6, y + 5, checked ? ACCENT_FOLDER : TEXT_MUTED, false);
                    int markW = this.font.width(mark);
                    graphics.drawString(this.font,
                            this.font.plainSubstrByWidth(folder.name(), pickerW - 14 - markW),
                            pickerX + 6 + markW, y + 5, TEXT_PRIMARY, false);
                    y += PICKER_ROW_H;
                }
            }
            boolean createHover = isInside(mouseX, mouseY, pickerX + 2, y, pickerW - 4, PICKER_ROW_H - 1);
            graphics.fill(pickerX + 2, y, pickerX + pickerW - 2, y + PICKER_ROW_H - 1, createHover ? 0xFF284664 : 0xFF192838);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(Component.translatable("gui.gmodmodels.folders.new_btn").getString(), pickerW - 10),
                    pickerX + 6, y + 5, ACCENT_BLUE, false);
            graphics.pose().popPose();
        } else if (folderMenuName != null) {
            graphics.pose().pushPose();
            graphics.pose().translate(0.0f, 0.0f, 200.0f);
            graphics.fill(folderMenuX, folderMenuY, folderMenuX + folderMenuW, folderMenuY + folderMenuH, 0xF2121922);
            drawBorder(graphics, folderMenuX, folderMenuY, folderMenuW, folderMenuH, ACCENT_FOLDER);
            graphics.fill(folderMenuX, folderMenuY, folderMenuX + folderMenuW, folderMenuY + 18, 0xFF1E222E);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(folderMenuName, folderMenuW - 10),
                    folderMenuX + 5, folderMenuY + 5, ACCENT_FOLDER, false);

            int y = folderMenuY + 20;
            boolean renameHover = isInside(mouseX, mouseY, folderMenuX + 2, y, folderMenuW - 4, PICKER_ROW_H - 1);
            if (renameHover) {
                graphics.fill(folderMenuX + 2, y, folderMenuX + folderMenuW - 2, y + PICKER_ROW_H - 1, 0x33FFFFFF);
            }
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(Component.translatable("gui.gmodmodels.folders.rename").getString(), folderMenuW - 10),
                    folderMenuX + 6, y + 5, TEXT_PRIMARY, false);
            y += PICKER_ROW_H;

            boolean deleteHover = isInside(mouseX, mouseY, folderMenuX + 2, y, folderMenuW - 4, PICKER_ROW_H - 1);
            if (deleteHover) {
                graphics.fill(folderMenuX + 2, y, folderMenuX + folderMenuW - 2, y + PICKER_ROW_H - 1, 0x44C93B3B);
            }
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(Component.translatable("gui.gmodmodels.folders.delete").getString(), folderMenuW - 10),
                    folderMenuX + 6, y + 5, 0xFFFF9E9E, false);
            graphics.pose().popPose();
        }
    }

    private int computeModelListTotalHeight() {
        int total = 4;
        for (ModelTreeBuilder.Row row : visibleRows) {
            total += rowHeight(row);
        }
        return total;
    }

    private void loadActiveModelDetails() {
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null && workingConfig.isActive()) {
            loadedModel = manager.getOrLoad(workingConfig.modelId());
        } else {
            loadedModel = null;
        }
        refreshWeaponDetails();
    }

    private void refreshWeaponDetails() {
        if (!workingConfig.isActive()) {
            workingWeaponConfig = GModWeaponConfig.DEFAULT;
            weaponClassification = null;
            weaponAnimMap = WeaponAnimationMap.EMPTY;
            return;
        }
        ISourceModelManager manager = SourceModelRegistry.get();
        GModWeaponConfig built = WeaponClassifier.buildDefaultConfig(
                manager, workingConfig.modelId(), WeaponSettingsStore.getInstance());

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null && !WeaponSettingsStore.getInstance().has(built.modelId())) {
            InteractionHand matchingHand = findHeldWeaponHandMatching(mc.player, built.modelId());
            if (matchingHand != null) {
                GModWeaponConfig held = GModWeaponItem.getConfig(mc.player.getItemInHand(matchingHand));
                if (held.isConfigured()) {
                    built = held.withWorldModelId(
                            held.worldModelId().isBlank() ? built.worldModelId() : held.worldModelId());
                }
            }
        }

        workingWeaponConfig = built
                .withSkin(workingConfig.skin())
                .withBodygroups(workingConfig.bodygroups());

        String primaryId = workingWeaponConfig.isConfigured()
                ? workingWeaponConfig.modelId()
                : workingConfig.modelId();
        String pairedWorldId = workingWeaponConfig.worldModelId();
        var primaryModel = manager != null ? manager.getOrLoad(primaryId) : null;
        var primaryMeta = manager != null ? manager.getMetadata(primaryId) : null;
        var hints = manager != null ? manager.getWeaponLuaHints(primaryId, pairedWorldId) : null;
        var vfs = manager != null ? manager.getVfs() : null;
        var gmaHeader = vfs != null ? vfs.getGmaHeaderForPath(primaryId) : null;
        weaponClassification = WeaponClassifier.classify(primaryModel, primaryMeta, hints, gmaHeader);

        WeaponAnimationMap map = manager != null ? manager.getWeaponAnimationMap(primaryId) : null;
        if ((map == null || map.sequenceCount() == 0) && loadedModel != null) {
            map = WeaponAnimationMap.analyze(
                    loadedModel, manager != null ? manager.getMetadata(workingConfig.modelId()) : null);
        }
        weaponAnimMap = map != null ? map : WeaponAnimationMap.EMPTY;
    }

    private List<String> getWeaponSequences() {
        if (!weaponAnimMap.allSequences().isEmpty()) {
            return weaponAnimMap.allSequences();
        }
        if (loadedModel != null && !loadedModel.sequences().isEmpty()) {
            List<String> names = new ArrayList<>(loadedModel.sequences().size());
            for (SourceSequence seq : loadedModel.sequences()) {
                if (seq.name() != null && !seq.name().isBlank()) {
                    names.add(seq.name());
                }
            }
            return names;
        }
        return List.of();
    }

    private void previewWeaponSequence(String seqName) {
        if (workingWeaponConfig.isConfigured()
                && !workingWeaponConfig.modelId().equalsIgnoreCase(workingConfig.modelId())
                && !modelHasSequence(loadedModel, seqName)) {
            workingConfig = workingConfig.withModelId(workingWeaponConfig.modelId())
                    .withYawOffsetDeg(ModelRotationStore.getInstance().getRotation(workingWeaponConfig.modelId()));
            ISourceModelManager manager = SourceModelRegistry.get();
            if (manager != null) {
                loadedModel = manager.getOrLoad(workingConfig.modelId());
            }
        }
        workingConfig = workingConfig.withPoseMode("SEQUENCE").withSequenceName(seqName);

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null && workingWeaponConfig.isConfigured()) {
            InteractionHand matchingHand = findHeldWeaponHandMatching(mc.player, workingWeaponConfig.modelId());
            if (matchingHand != null) {
                ClientWeaponAnimController.getInstance()
                        .triggerLocalAction(mc.player, matchingHand, WeaponAnimSlot.CUSTOM, seqName);
                ModNetworking.sendWeaponAction(matchingHand, WeaponAnimSlot.CUSTOM, seqName, false);
            }
        }
        rebuildTabWidgets();
    }

    private void persistWeaponSettingsInMemory() {
        if (!workingWeaponConfig.isConfigured()) {
            return;
        }
        WeaponSettingsStore.getInstance().put(
                workingWeaponConfig.modelId(),
                WeaponSettingsStore.StoredWeaponSettings.fromConfig(workingWeaponConfig)
        );
    }

    private static boolean modelHasSequence(@Nullable LoadedSourceModel model, String seqName) {
        if (model == null || seqName == null || seqName.isBlank()) {
            return false;
        }
        for (SourceSequence seq : model.sequences()) {
            if (seqName.equalsIgnoreCase(seq.name())) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable InteractionHand findHeldWeaponHand(Player player) {
        if (player.getMainHandItem().getItem() instanceof GModWeaponItem) {
            return InteractionHand.MAIN_HAND;
        }
        if (player.getOffhandItem().getItem() instanceof GModWeaponItem) {
            return InteractionHand.OFF_HAND;
        }
        return null;
    }

    private static @Nullable InteractionHand findHeldWeaponHandMatching(Player player, String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        ItemStack main = player.getMainHandItem();
        if (main.getItem() instanceof GModWeaponItem
                && GModWeaponItem.getConfig(main).modelId().equalsIgnoreCase(modelId)) {
            return InteractionHand.MAIN_HAND;
        }
        ItemStack off = player.getOffhandItem();
        if (off.getItem() instanceof GModWeaponItem
                && GModWeaponItem.getConfig(off).modelId().equalsIgnoreCase(modelId)) {
            return InteractionHand.OFF_HAND;
        }
        return null;
    }

    private static String shortModelName(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return "";
        }
        String norm = modelId.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        String name = slash >= 0 ? norm.substring(slash + 1) : norm;
        if (name.toLowerCase(Locale.ROOT).endsWith(".mdl")) {
            name = name.substring(0, name.length() - 4);
        }
        return name;
    }

    private static double snapStep(double raw, double step, double min, double max) {
        double snapped = Math.round(raw / step) * step;
        return Mth.clamp(snapped, min, max);
    }

    public GModModelScreen withInitialStatusBanner(String banner) {
        if (banner != null && !banner.isBlank()) {
            setStatusBanner(banner);
        }
        return this;
    }

    private void setStatusBanner(String msg) {
        this.statusBanner = msg;
        this.statusBannerExpiresAtMs = System.currentTimeMillis() + 3000L;
    }

    private static boolean isInside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    private static void drawPanel(GuiGraphics graphics, int x, int y, int w, int h) {
        graphics.fill(x, y, x + w, y + h, BG_PANEL);
        drawBorder(graphics, x, y, w, h, BORDER_SUBTLE);
    }

    private static void drawBorder(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        graphics.fill(x, y, x + w, y + 1, color);
        graphics.fill(x, y + h - 1, x + w, y + h, color);
        graphics.fill(x, y, x + 1, y + h, color);
        graphics.fill(x + w - 1, y, x + w, y + h, color);
    }

    private static final class ValueSlider extends AbstractSliderButton {
        private final String prefix;
        private final DoubleFunction<String> formatter;
        private final DoubleConsumer onChanged;

        ValueSlider(
                int x,
                int y,
                int width,
                int height,
                String prefix,
                double initialValue,
                DoubleFunction<String> formatter,
                DoubleConsumer onChanged
        ) {
            super(x, y, width, height, Component.empty(), Mth.clamp(initialValue, 0.0, 1.0));
            this.prefix = prefix;
            this.formatter = formatter;
            this.onChanged = onChanged;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(prefix + ": " + formatter.apply(this.value)));
        }

        @Override
        protected void applyValue() {
            onChanged.accept(this.value);
        }
    }
}
