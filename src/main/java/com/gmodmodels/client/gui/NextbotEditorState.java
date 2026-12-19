package com.gmodmodels.client.gui;

import com.gmodmodels.common.nextbot.NextbotConfig;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.source.gma.AddonAssetDetector;
import com.gmodmodels.source.gma.AddonAssetDetector.AddonKind;
import com.gmodmodels.source.gma.AddonAssetDetector.DetectionResult;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Pure-Java, headless-testable state, filtering, stepper, badge, and formatting helper
 * for {@link NextbotConfigScreen}, {@link NextbotBrowserScreen}, and {@link WorkshopImportScreen}.
 *
 * <p>Contains zero Minecraft UI / LWJGL dependencies so all logic can be verified in headless JUnit tests.
 */
public final class NextbotEditorState {
    public static final float MIN_SPEED = 0.05f;
    public static final float MAX_SPEED = 1.50f;
    public static final float MIN_SCALE = 0.25f;
    public static final float MAX_SCALE = 4.00f;
    public static final float MIN_CHASE_RANGE = 4.0f;
    public static final float MAX_CHASE_RANGE = 800.0f;
    public static final float MIN_ATTACK_DAMAGE = 0.0f;
    public static final float MAX_ATTACK_DAMAGE = 100.0f;
    public static final float MIN_JUMP_POWER = 0.20f;
    public static final float MAX_JUMP_POWER = 1.50f;
    public static final float MIN_SOUND_VOLUME = 0.0f;
    public static final float MAX_SOUND_VOLUME = 2.00f;
    public static final float MIN_SOUND_RANGE = 4.0f;
    public static final float MAX_SOUND_RANGE = 96.0f;

    private static final float FLOAT_EPSILON = 1.0e-4f;

    /**
     * Immutable snapshot of a {@link NextbotConfig} used for Undo and dirty-state tracking.
     */
    public record ConfigSnapshot(NextbotConfig config) {
        public ConfigSnapshot {
            config = config != null ? config.sanitized() : NextbotConfig.DEFAULT;
        }
    }

    private NextbotEditorState() {
    }

    // -------------------------------------------------------------------------
    // Snapshot & Undo
    // -------------------------------------------------------------------------

    public static ConfigSnapshot captureSnapshot(@Nullable NextbotConfig config) {
        return new ConfigSnapshot(config);
    }

    public static NextbotConfig restore(@Nullable ConfigSnapshot snapshot) {
        return snapshot != null ? snapshot.config() : NextbotConfig.DEFAULT;
    }

    public static boolean isDirty(@Nullable ConfigSnapshot snapshot, @Nullable NextbotConfig current) {
        NextbotConfig base = snapshot != null ? snapshot.config() : NextbotConfig.DEFAULT;
        NextbotConfig now = current != null ? current.sanitized() : NextbotConfig.DEFAULT;
        return !base.nextbotId().equals(now.nextbotId())
                || base.chaseEnabled() != now.chaseEnabled()
                || !approxEqual(base.speed(), now.speed())
                || !approxEqual(base.scale(), now.scale())
                || !approxEqual(base.chaseRange(), now.chaseRange())
                || base.attackEnabled() != now.attackEnabled()
                || !approxEqual(base.attackDamage(), now.attackDamage())
                || base.canJump() != now.canJump()
                || !approxEqual(base.jumpPower(), now.jumpPower())
                || base.soundEnabled() != now.soundEnabled()
                || !approxEqual(base.soundVolume(), now.soundVolume())
                || !approxEqual(base.soundRange(), now.soundRange());
    }

    public static NextbotConfig withNextbotId(@Nullable NextbotConfig current, @Nullable String nextbotId) {
        NextbotConfig base = current != null ? current : NextbotConfig.DEFAULT;
        return new NextbotConfig(
                NextbotConfig.sanitizeId(nextbotId),
                base.chaseEnabled(),
                base.speed(),
                base.scale(),
                base.chaseRange(),
                base.attackEnabled(),
                base.attackDamage(),
                base.canJump(),
                base.jumpPower(),
                base.soundEnabled(),
                base.soundVolume(),
                base.soundRange()
        ).sanitized();
    }

    public static NextbotConfig resetToDefinition(@Nullable NextbotDefinition def, @Nullable String fallbackId) {
        if (def != null) {
            return NextbotConfig.defaultFor(def).sanitized();
        }
        return withNextbotId(NextbotConfig.DEFAULT, fallbackId);
    }

    private static boolean approxEqual(float a, float b) {
        return Math.abs(a - b) <= FLOAT_EPSILON;
    }

    // -------------------------------------------------------------------------
    // Stepper & Filtering
    // -------------------------------------------------------------------------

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

    public static int findNextbotIndex(@Nullable List<NextbotDefinition> list, @Nullable String id) {
        if (list == null || list.isEmpty() || id == null || id.isBlank()) {
            return -1;
        }
        String needle = NextbotConfig.sanitizeId(id);
        for (int i = 0; i < list.size(); i++) {
            NextbotDefinition def = list.get(i);
            if (def != null && def.id().equalsIgnoreCase(needle)) {
                return i;
            }
        }
        return -1;
    }

    public static @Nullable NextbotDefinition stepNextbot(
            @Nullable List<NextbotDefinition> list,
            @Nullable String currentId,
            int delta
    ) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        int idx = findNextbotIndex(list, currentId);
        if (idx < 0) {
            return delta < 0 ? list.get(list.size() - 1) : list.get(0);
        }
        return list.get(stepIndex(idx, delta, list.size()));
    }

    public static List<NextbotDefinition> filterNextbots(
            @Nullable List<NextbotDefinition> all,
            @Nullable String query
    ) {
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        if (q.isEmpty()) {
            return List.copyOf(all);
        }
        List<NextbotDefinition> out = new ArrayList<>();
        for (NextbotDefinition def : all) {
            if (def == null) {
                continue;
            }
            if (containsIgnoreCase(def.displayName(), q)
                    || containsIgnoreCase(def.id(), q)
                    || containsIgnoreCase(def.sourceAddonName(), q)) {
                out.add(def);
            }
        }
        return List.copyOf(out);
    }

    public static List<DetectionResult> filterDetectedAddons(
            @Nullable List<DetectionResult> all,
            @Nullable String query
    ) {
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        if (q.isEmpty()) {
            return List.copyOf(all);
        }
        List<DetectionResult> out = new ArrayList<>();
        for (DetectionResult result : all) {
            if (result == null) {
                continue;
            }
            boolean match = containsIgnoreCase(result.addonName(), q)
                    || (result.primaryKind() != null && containsIgnoreCase(result.primaryKind().name(), q));
            if (!match && result.nextbotIds() != null) {
                for (String id : result.nextbotIds()) {
                    if (containsIgnoreCase(id, q)) {
                        match = true;
                        break;
                    }
                }
            }
            if (!match && result.reasons() != null) {
                for (String reason : result.reasons()) {
                    if (containsIgnoreCase(reason, q)) {
                        match = true;
                        break;
                    }
                }
            }
            if (match) {
                out.add(result);
            }
        }
        return List.copyOf(out);
    }

    private static boolean containsIgnoreCase(@Nullable String haystack, String lowerNeedle) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    // -------------------------------------------------------------------------
    // Addon Kind Badges & Colors
    // -------------------------------------------------------------------------

    public static String kindTag(@Nullable AddonKind kind) {
        if (kind == null) {
            return "[OTHER]";
        }
        return switch (kind) {
            case NEXTBOT -> "[NEXTBOT]";
            case WEAPON -> "[WEAPON]";
            case PLAYER_MODEL -> "[PLAYER]";
            case MODEL -> "[MODEL]";
            case EMOTE -> "[EMOTE]";
            case NPC -> "[NPC]";
            case SOUND_PACK -> "[SOUND]";
            case MATERIAL_PACK -> "[MAT]";
            case MAP -> "[MAP]";
            case OTHER -> "[OTHER]";
        };
    }

    public static int kindColor(@Nullable AddonKind kind) {
        if (kind == null) {
            return 0xFF94A3B8;
        }
        return switch (kind) {
            case NEXTBOT -> 0xFF34D399;       // Emerald green
            case WEAPON -> 0xFFF97316;        // Orange
            case PLAYER_MODEL -> 0xFF38BDF8;  // Sky blue
            case MODEL -> 0xFF60A5FA;         // Blue
            case EMOTE -> 0xFFA78BFA;         // Purple
            case NPC -> 0xFFFACC15;           // Yellow
            case SOUND_PACK -> 0xFF2DD4BF;    // Teal
            case MATERIAL_PACK -> 0xFFF472B6; // Pink
            case MAP -> 0xFFA3E635;           // Lime
            case OTHER -> 0xFF94A3B8;         // Slate gray
        };
    }

    public static int kindFillColor(@Nullable AddonKind kind) {
        return (0x30 << 24) | (kindColor(kind) & 0x00FFFFFF);
    }

    public static String kindTranslationKey(@Nullable AddonKind kind) {
        AddonKind effective = kind != null ? kind : AddonKind.OTHER;
        return "screen.gmodmodels.nextbot_browser.kind." + effective.name().toLowerCase(Locale.ROOT);
    }

    public static String formatDetectedKinds(@Nullable Set<AddonKind> kinds) {
        if (kinds == null || kinds.isEmpty()) {
            return kindTag(AddonKind.OTHER);
        }
        StringJoiner joiner = new StringJoiner("  ");
        for (AddonKind kind : kinds) {
            if (kind != null) {
                joiner.add(kindTag(kind));
            }
        }
        return joiner.length() > 0 ? joiner.toString() : kindTag(AddonKind.OTHER);
    }

    public static String badgeAudioTag(boolean hasChaseSound) {
        return hasChaseSound ? "[AUDIO]" : "[SILENT]";
    }

    // -------------------------------------------------------------------------
    // Slider Normalization & Formatting
    // -------------------------------------------------------------------------

    public static double toNormalized(float value, float min, float max) {
        if (!(max > min)) {
            return 0.0;
        }
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return 0.0;
        }
        double n = (value - min) / (double) (max - min);
        return Math.max(0.0, Math.min(1.0, n));
    }

    public static float fromNormalized(double norm, float min, float max) {
        if (!(max > min)) {
            return min;
        }
        double clamped = Double.isFinite(norm) ? Math.max(0.0, Math.min(1.0, norm)) : 0.0;
        return (float) (min + clamped * (max - min));
    }

    public static float fromNormalizedRounded(double norm, float min, float max, float step) {
        float raw = fromNormalized(norm, min, max);
        if (!(step > 0.0f)) {
            return raw;
        }
        float snapped = Math.round(raw / step) * step;
        return Math.max(min, Math.min(max, snapped));
    }

    public static String formatSpeed(float speed) {
        return String.format(Locale.ROOT, "%.2f b/t", clampFinite(speed, MIN_SPEED, MAX_SPEED));
    }

    public static String formatScale(float scale) {
        return String.format(Locale.ROOT, "%.2fx", clampFinite(scale, MIN_SCALE, MAX_SCALE));
    }

    public static String formatBlocks(float blocks) {
        int rounded = Math.round(Float.isFinite(blocks) ? Math.max(0.0f, blocks) : 0.0f);
        return rounded + "m";
    }

    public static String formatChaseRange(float blocks) {
        int rounded = Math.round(clampFinite(blocks, MIN_CHASE_RANGE, MAX_CHASE_RANGE));
        if (rounded < 16) {
            return rounded + "m";
        }
        if (rounded % 16 == 0) {
            return rounded + "m (" + (rounded / 16) + " ch)";
        }
        return String.format(Locale.ROOT, "%dm (%.1f ch)", rounded, rounded / 16.0f);
    }

    public static String formatDamage(float damage) {
        float clamped = clampFinite(damage, MIN_ATTACK_DAMAGE, MAX_ATTACK_DAMAGE);
        if (Math.abs(clamped - Math.round(clamped)) < 0.05f) {
            return String.valueOf(Math.round(clamped));
        }
        return String.format(Locale.ROOT, "%.1f", clamped);
    }

    public static String formatJumpPower(float jumpPower) {
        return String.format(Locale.ROOT, "%.2f", clampFinite(jumpPower, MIN_JUMP_POWER, MAX_JUMP_POWER));
    }

    public static String formatVolumePercent(float volume) {
        int pct = Math.round(clampFinite(volume, MIN_SOUND_VOLUME, MAX_SOUND_VOLUME) * 100.0f);
        return pct + "%";
    }

    public static String formatConfidencePercent(float confidence) {
        float c = Float.isFinite(confidence) ? Math.max(0.0f, Math.min(1.0f, confidence)) : 0.0f;
        return Math.round(c * 100.0f) + "%";
    }

    public static String formatSpriteSummary(NextbotDefinition def) {
        if (def == null) {
            return "";
        }
        int units = Math.round(Math.max(0.0f, def.spriteSizeUnits()));
        return units + "u \u00B7 " + formatSpeed(def.defaultSpeedBlocksPerTick());
    }

    public static String stripQuotesAndTrim(@Nullable String rawPath) {
        if (rawPath == null) {
            return "";
        }
        String cleaned = rawPath.trim();
        if (cleaned.length() >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        return cleaned;
    }

    public static String displayNameFor(@Nullable NextbotDefinition def, @Nullable String fallbackId) {
        if (def != null) {
            if (def.displayName() != null && !def.displayName().isBlank()) {
                return def.displayName();
            }
            if (def.id() != null && !def.id().isBlank()) {
                return def.id();
            }
        }
        return (fallbackId != null && !fallbackId.isBlank()) ? fallbackId : "nextbot";
    }

    private static float clampFinite(float v, float min, float max) {
        if (!Float.isFinite(v)) {
            return min;
        }
        return Math.max(min, Math.min(max, v));
    }
}
