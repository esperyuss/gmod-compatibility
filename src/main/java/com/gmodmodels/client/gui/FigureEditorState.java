package com.gmodmodels.client.gui;

import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceSubModel;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java, headless-testable state and formatting helper for {@link FigureEditorScreen}.
 *
 * <p>Contains zero Minecraft UI / LWJGL dependencies so all preset tables, color math,
 * wrap-around cycling, emote filtering, and label cleanup can be verified in headless JUnit tests.
 */
public final class FigureEditorState {
    public static final float MIN_EMOTE_SPEED = 0.25f;
    public static final float MAX_EMOTE_SPEED = 2.50f;
    public static final float DEFAULT_EMOTE_SPEED = 1.0f;

    /**
     * Curated 12 color swatches (2x6 grid) shown in the simple Style tab.
     */
    public record ColorPreset(String id, String fallbackName, int rgb) {
        public ColorPreset {
            id = id != null ? id.trim().toLowerCase(Locale.ROOT) : "";
            fallbackName = (fallbackName != null && !fallbackName.isBlank()) ? fallbackName : formatHexRgb(rgb);
            rgb = rgb & 0x00FFFFFF;
        }

        public String translationKey() {
            return "screen.gmodmodels.figure_editor.color_preset." + id;
        }
    }

    /**
     * Quick size chips displayed above the scale slider in the Style tab.
     */
    public record ScalePreset(String label, float scale) {
    }

    /**
     * Immutable snapshot of all editable figure properties used for the Undo/Revert action.
     */
    public record EditorSnapshot(
            ModelAppearanceConfig appearance,
            float yaw,
            String emoteId,
            boolean emoteLoop,
            float emoteSpeed,
            boolean physicsActive,
            boolean ragdolled
    ) {
        public EditorSnapshot {
            appearance = appearance != null ? appearance : ModelAppearanceConfig.DEFAULT;
            yaw = wrapDegrees(yaw);
            emoteId = emoteId != null ? emoteId.trim().toLowerCase(Locale.ROOT) : "";
            emoteSpeed = clampEmoteSpeed(emoteSpeed);
        }
    }

    public static final List<ColorPreset> COLOR_PRESETS = List.of(
            new ColorPreset("amber", "Studio Gold", 0xF5A623),
            new ColorPreset("sky", "Sky Blue", 0x3B9AE1),
            new ColorPreset("teal", "Teal", 0x2DD4BF),
            new ColorPreset("emerald", "Emerald", 0x34D399),
            new ColorPreset("crimson", "Crimson", 0xE53E3E),
            new ColorPreset("coral", "HEV Orange", 0xF97316),
            new ColorPreset("violet", "Violet", 0x8B5CF6),
            new ColorPreset("rose", "Rose", 0xEC4899),
            new ColorPreset("cream", "Snow White", 0xF8FAFC),
            new ColorPreset("silver", "Steel", 0x94A3B8),
            new ColorPreset("slate", "Charcoal", 0x334155),
            new ColorPreset("obsidian", "Obsidian", 0x111827)
    );

    public static final List<ScalePreset> SCALE_PRESETS = List.of(
            new ScalePreset("0.5x", 0.5f),
            new ScalePreset("1.0x", 1.0f),
            new ScalePreset("1.5x", 1.5f),
            new ScalePreset("2.0x", 2.0f)
    );

    public static final List<String> POSE_MODES = List.of(
            "AUTO", "IDLE", "T_POSE", "SEQUENCE"
    );

    private FigureEditorState() {
    }

    /**
     * Wraps an index within {@code [0, count)} when stepping by {@code delta}.
     * Returns {@code 0} when {@code count <= 0}.
     */
    public static int stepIndex(int current, int delta, int count) {
        if (count <= 0) {
            return 0;
        }
        int clampedCurrent = ((current % count) + count) % count;
        return ((clampedCurrent + delta) % count + count) % count;
    }

    /**
     * Returns the number of selectable skins for {@code model} (at least 1 when model is non-null).
     */
    public static int getSkinCount(@Nullable LoadedSourceModel model) {
        if (model == null) {
            return 1;
        }
        return Math.max(1, model.skinFamilies().length);
    }

    /**
     * Returns all bodyparts on {@code model} that actually offer more than one selectable sub-model.
     */
    public static List<SourceBodyPart> getEditableBodyParts(@Nullable LoadedSourceModel model) {
        if (model == null || model.bodyParts().isEmpty()) {
            return List.of();
        }
        List<SourceBodyPart> editable = new ArrayList<>();
        for (SourceBodyPart part : model.bodyParts()) {
            if (part.subModels().size() > 1) {
                editable.add(part);
            }
        }
        return List.copyOf(editable);
    }

    /**
     * Steps the skin index on {@code config} with wrap-around across {@code [0, skinCount)}.
     */
    public static ModelAppearanceConfig stepSkin(ModelAppearanceConfig config, int delta, int skinCount) {
        if (config == null) {
            return ModelAppearanceConfig.DEFAULT;
        }
        int safeCount = Math.max(1, skinCount);
        int next = stepIndex(config.skin(), delta, safeCount);
        return config.withSkin(next);
    }

    /**
     * Steps a bodygroup selection on {@code config} with wrap-around across {@code part.subModels().size()}.
     */
    public static ModelAppearanceConfig stepBodygroup(ModelAppearanceConfig config, SourceBodyPart part, int delta) {
        if (config == null) {
            return ModelAppearanceConfig.DEFAULT;
        }
        if (part == null || part.subModels().size() <= 1) {
            return config;
        }
        int current = config.bodygroups().getOrDefault(part.name(), 0);
        int next = stepIndex(current, delta, part.subModels().size());
        return config.withBodygroup(part.name(), next);
    }

    /**
     * Steps the pose mode across {@link #POSE_MODES} with wrap-around.
     */
    public static String stepPoseMode(@Nullable String currentMode, int delta) {
        int idx = 0;
        if (currentMode != null && !currentMode.isBlank()) {
            for (int i = 0; i < POSE_MODES.size(); i++) {
                if (POSE_MODES.get(i).equalsIgnoreCase(currentMode.trim())) {
                    idx = i;
                    break;
                }
            }
        }
        return POSE_MODES.get(stepIndex(idx, delta, POSE_MODES.size()));
    }

    /**
     * Finds the matching curated {@link ColorPreset} for an RGB integer, or {@code null} for custom colors.
     */
    public static @Nullable ColorPreset findColorPreset(int rgb) {
        int masked = rgb & 0x00FFFFFF;
        for (ColorPreset preset : COLOR_PRESETS) {
            if (preset.rgb() == masked) {
                return preset;
            }
        }
        return null;
    }

    /**
     * Formats an RGB integer as uppercase {@code #RRGGBB}.
     */
    public static String formatHexRgb(int rgb) {
        return String.format(Locale.ROOT, "#%06X", rgb & 0x00FFFFFF);
    }

    /**
     * Parses a hex RGB string ({@code #RRGGBB} or {@code RRGGBB}), returning {@code null} if invalid.
     */
    public static @Nullable Integer parseHexRgb(@Nullable String hex) {
        if (hex == null) {
            return null;
        }
        String trimmed = hex.trim();
        if (trimmed.startsWith("#")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.length() != 6) {
            return null;
        }
        try {
            return Integer.parseInt(trimmed, 16) & 0x00FFFFFF;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public static int redOf(int rgb) {
        return (rgb >> 16) & 0xFF;
    }

    public static int greenOf(int rgb) {
        return (rgb >> 8) & 0xFF;
    }

    public static int blueOf(int rgb) {
        return rgb & 0xFF;
    }

    public static int packRgb(int r, int g, int b) {
        int cr = clampInt(r, 0, 255);
        int cg = clampInt(g, 0, 255);
        int cb = clampInt(b, 0, 255);
        return (cr << 16) | (cg << 8) | cb;
    }

    public static int withRed(int rgb, int r) {
        return packRgb(r, greenOf(rgb), blueOf(rgb));
    }

    public static int withGreen(int rgb, int g) {
        return packRgb(redOf(rgb), g, blueOf(rgb));
    }

    public static int withBlue(int rgb, int b) {
        return packRgb(redOf(rgb), greenOf(rgb), b);
    }

    /**
     * Returns whether an RGB color is perceptually bright (used to pick dark vs light checkmarks on swatches).
     */
    public static boolean isLightColor(int rgb) {
        double lum = 0.299 * redOf(rgb) + 0.587 * greenOf(rgb) + 0.114 * blueOf(rgb);
        return lum >= 160.0;
    }

    /**
     * Checks if {@code scale} closely matches {@code presetScale}.
     */
    public static boolean isScalePresetActive(float scale, float presetScale) {
        return Float.isFinite(scale) && Math.abs(scale - presetScale) <= 0.03f;
    }

    /**
     * Normalizes a scale value in {@code [MIN_SCALE, MAX_SCALE]} to {@code [0, 1]} for a slider.
     */
    public static double scaleToSlider(float scale) {
        float clamped = clampFloat(scale, ModelAppearanceConfig.MIN_SCALE, ModelAppearanceConfig.MAX_SCALE);
        return (clamped - ModelAppearanceConfig.MIN_SCALE)
                / (double) (ModelAppearanceConfig.MAX_SCALE - ModelAppearanceConfig.MIN_SCALE);
    }

    /**
     * Converts a {@code [0, 1]} slider position into a scale value snapped to {@code step}.
     */
    public static float sliderToScale(double sliderValue, float step) {
        double t = clampDouble(sliderValue, 0.0, 1.0);
        double raw = ModelAppearanceConfig.MIN_SCALE
                + t * (ModelAppearanceConfig.MAX_SCALE - ModelAppearanceConfig.MIN_SCALE);
        if (step > 0.0f) {
            raw = Math.round(raw / step) * step;
        }
        return clampFloat((float) raw, ModelAppearanceConfig.MIN_SCALE, ModelAppearanceConfig.MAX_SCALE);
    }

    public static float clampEmoteSpeed(float speed) {
        if (!Float.isFinite(speed)) {
            return DEFAULT_EMOTE_SPEED;
        }
        return clampFloat(speed, MIN_EMOTE_SPEED, MAX_EMOTE_SPEED);
    }

    public static double emoteSpeedToSlider(float speed) {
        float clamped = clampEmoteSpeed(speed);
        return (clamped - MIN_EMOTE_SPEED) / (double) (MAX_EMOTE_SPEED - MIN_EMOTE_SPEED);
    }

    public static float sliderToEmoteSpeed(double sliderValue) {
        double t = clampDouble(sliderValue, 0.0, 1.0);
        double raw = MIN_EMOTE_SPEED + t * (MAX_EMOTE_SPEED - MIN_EMOTE_SPEED);
        double snapped = Math.round(raw / 0.05) * 0.05;
        return clampEmoteSpeed((float) snapped);
    }

    public static float wrapDegrees(float deg) {
        if (!Float.isFinite(deg)) {
            return 0.0f;
        }
        float wrapped = deg % 360.0f;
        if (wrapped >= 180.0f) {
            wrapped -= 360.0f;
        }
        if (wrapped < -180.0f) {
            wrapped += 360.0f;
        }
        return wrapped;
    }

    public static double yawToSlider(float yawDeg) {
        return clampDouble((wrapDegrees(yawDeg) + 180.0) / 360.0, 0.0, 1.0);
    }

    public static float sliderToYaw(double sliderValue) {
        double t = clampDouble(sliderValue, 0.0, 1.0);
        return wrapDegrees((float) Math.round(t * 360.0 - 180.0));
    }

    /**
     * Collects distinct emote categories in encounter order from {@code emotes}.
     */
    public static List<String> extractEmoteCategories(@Nullable List<EmoteDefinition> emotes) {
        if (emotes == null || emotes.isEmpty()) {
            return List.of();
        }
        Set<String> seenLower = new LinkedHashSet<>();
        List<String> result = new ArrayList<>();
        for (EmoteDefinition emote : emotes) {
            if (emote == null) {
                continue;
            }
            String cat = emote.category().trim();
            if (cat.isEmpty()) {
                continue;
            }
            String key = cat.toLowerCase(Locale.ROOT);
            if (seenLower.add(key)) {
                result.add(cat);
            }
        }
        return List.copyOf(result);
    }

    /**
     * Filters {@code emotes} by optional {@code category} (null/blank = All) and optional
     * case-insensitive {@code query} matching {@code displayName}, {@code id}, or {@code category}.
     */
    public static List<EmoteDefinition> filterEmotes(
            @Nullable List<EmoteDefinition> emotes,
            @Nullable String category,
            @Nullable String query
    ) {
        if (emotes == null || emotes.isEmpty()) {
            return List.of();
        }
        String catFilter = (category != null && !category.isBlank()) ? category.trim().toLowerCase(Locale.ROOT) : "";
        String q = (query != null && !query.isBlank()) ? query.trim().toLowerCase(Locale.ROOT) : "";
        if (catFilter.isEmpty() && q.isEmpty()) {
            return List.copyOf(emotes);
        }
        List<EmoteDefinition> filtered = new ArrayList<>();
        for (EmoteDefinition emote : emotes) {
            if (emote == null) {
                continue;
            }
            if (!catFilter.isEmpty() && !emote.category().trim().toLowerCase(Locale.ROOT).equals(catFilter)) {
                continue;
            }
            if (!q.isEmpty()) {
                String name = emote.displayName().toLowerCase(Locale.ROOT);
                String id = emote.id().toLowerCase(Locale.ROOT);
                String cat = emote.category().toLowerCase(Locale.ROOT);
                if (!name.contains(q) && !id.contains(q) && !cat.contains(q)) {
                    continue;
                }
            }
            filtered.add(emote);
        }
        return List.copyOf(filtered);
    }

    /**
     * Cleans a raw Source Engine identifier (bodygroup, submodel, flex, or model filename) into a
     * friendly title-cased human label: strips directory prefix, removes {@code .smd}/{@code .dmx}/{@code .mdl},
     * turns underscores/hyphens/camelCase into spaces, and applies Title Case.
     */
    public static String formatLabel(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = raw.trim().replace('\\', '/');
        int slash = s.lastIndexOf('/');
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".smd") || lower.endsWith(".dmx") || lower.endsWith(".mdl") || lower.endsWith(".vta")) {
            s = s.substring(0, s.length() - 4);
        }
        // Insert space on camelCase boundaries (e.g. "leftEye" -> "left Eye")
        StringBuilder spaced = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_' || c == '-' || c == '.') {
                spaced.append(' ');
                continue;
            }
            if (i > 0 && Character.isUpperCase(c)) {
                char prev = s.charAt(i - 1);
                if (Character.isLowerCase(prev) || Character.isDigit(prev)) {
                    spaced.append(' ');
                }
            }
            spaced.append(c);
        }
        String[] tokens = spaced.toString().trim().split("\\s+");
        StringBuilder out = new StringBuilder();
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append(' ');
            }
            if (token.length() == 1) {
                out.append(token.toUpperCase(Locale.ROOT));
            } else if (isAllUpperOrDigits(token) && token.length() <= 4) {
                out.append(token);
            } else {
                out.append(Character.toUpperCase(token.charAt(0)))
                        .append(token.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return out.toString();
    }

    /**
     * Formats a {@link SourceSubModel} choice name cleanly, falling back to {@code emptyLabel} when
     * the submodel has no meshes and no meaningful name, or {@code defaultLabel} when index 0 is unnamed.
     */
    public static String formatSubModelLabel(
            @Nullable SourceSubModel subModel,
            int index,
            String emptyLabel,
            String defaultLabel
    ) {
        if (subModel == null) {
            return index == 0 ? defaultLabel : emptyLabel;
        }
        String cleaned = formatLabel(subModel.name());
        if (cleaned.isEmpty() || cleaned.equalsIgnoreCase("blank") || cleaned.equalsIgnoreCase("empty") || cleaned.equalsIgnoreCase("none")) {
            if (subModel.meshes().isEmpty()) {
                return emptyLabel;
            }
            return index == 0 ? defaultLabel : ("#" + (index + 1));
        }
        return cleaned;
    }

    /**
     * Extracts a short readable model name from a {@link LoadedSourceModel} or raw {@code modelId}.
     */
    public static String shortModelTitle(@Nullable LoadedSourceModel model, @Nullable String modelId) {
        if (model != null && !model.displayName().isBlank()) {
            return model.displayName().trim();
        }
        String formatted = formatLabel(modelId);
        return formatted.isEmpty() ? "Source Model" : formatted;
    }

    /**
     * Creates a clean reset {@link ModelAppearanceConfig} preserving only {@code modelId}.
     */
    public static ModelAppearanceConfig resetAppearanceKeepingModel(@Nullable ModelAppearanceConfig current) {
        String modelId = current != null ? current.modelId() : "";
        return ModelAppearanceConfig.DEFAULT.withModelId(modelId);
    }

    /**
     * Returns a copy of {@code config} with all flex weights cleared.
     */
    public static ModelAppearanceConfig clearFlexWeights(ModelAppearanceConfig config) {
        if (config == null) {
            return ModelAppearanceConfig.DEFAULT;
        }
        if (config.flexWeights().isEmpty()) {
            return config;
        }
        return new ModelAppearanceConfig(
                config.modelId(),
                config.skin(),
                config.bodygroups(),
                config.playerColorRgb(),
                Map.of(),
                config.scale(),
                config.poseMode(),
                config.sequenceName(),
                config.lookAtPlayer(),
                config.frozen(),
                config.yawOffsetDeg()
        );
    }

    /**
     * Returns {@code true} if the working editor state differs from the captured initial snapshot.
     */
    public static boolean isDirty(
            EditorSnapshot snapshot,
            ModelAppearanceConfig currentConfig,
            float currentYaw,
            String currentEmoteId,
            boolean currentEmoteLoop,
            float currentEmoteSpeed,
            boolean currentPhysicsActive,
            boolean currentRagdolled
    ) {
        if (snapshot == null) {
            return false;
        }
        if (!snapshot.appearance().equals(currentConfig)) {
            return true;
        }
        if (Math.abs(wrapDegrees(snapshot.yaw() - currentYaw)) > 0.25f) {
            return true;
        }
        String normEmote = currentEmoteId != null ? currentEmoteId.trim().toLowerCase(Locale.ROOT) : "";
        if (!snapshot.emoteId().equals(normEmote)) {
            return true;
        }
        if (snapshot.emoteLoop() != currentEmoteLoop) {
            return true;
        }
        if (Math.abs(snapshot.emoteSpeed() - clampEmoteSpeed(currentEmoteSpeed)) > 0.01f) {
            return true;
        }
        if (snapshot.physicsActive() != currentPhysicsActive) {
            return true;
        }
        return snapshot.ragdolled() != currentRagdolled;
    }

    private static boolean isAllUpperOrDigits(String token) {
        boolean hasLetter = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (Character.isLetter(c)) {
                hasLetter = true;
                if (!Character.isUpperCase(c)) {
                    return false;
                }
            } else if (!Character.isDigit(c)) {
                return false;
            }
        }
        return hasLetter;
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clampFloat(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clampDouble(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
