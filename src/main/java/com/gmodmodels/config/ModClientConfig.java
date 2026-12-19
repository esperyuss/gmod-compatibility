package com.gmodmodels.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client configuration specification for GMod Models rendering and animation behavior.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class ModClientConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.EnumValue<MissingModelFallback> missingModelFallback;
    public static final ModConfigSpec.EnumValue<ModLanguage> language;
    public static final ModConfigSpec.BooleanValue forceVanillaShaderFallback;
    public static final ModConfigSpec.BooleanValue enableJiggleBones;
    public static final ModConfigSpec.BooleanValue enableFacialFlexes;
    public static final ModConfigSpec.BooleanValue enableFirstPersonArms;
    public static final ModConfigSpec.BooleanValue renderModelShadows;
    public static final ModConfigSpec.BooleanValue autoBlinkEnabled;

    public static final ModConfigSpec.DoubleValue transitionDurationSeconds;
    public static final ModConfigSpec.BooleanValue smoothJumpWalkTransition;
    public static final ModConfigSpec.BooleanValue smoothWalkIdleTransition;
    public static final ModConfigSpec.BooleanValue smoothWalkSprintTransition;
    public static final ModConfigSpec.BooleanValue smoothCrouchTransition;
    public static final ModConfigSpec.BooleanValue smoothSwimTransition;
    public static final ModConfigSpec.BooleanValue smoothElytraTransition;
    public static final ModConfigSpec.BooleanValue smoothSitTransition;
    public static final ModConfigSpec.BooleanValue smoothHeldItemTransition;
    public static final ModConfigSpec.BooleanValue smoothPoseModeTransition;

    public static final ModConfigSpec.BooleanValue autoMountGarrysModVpks;
    public static final ModConfigSpec.ConfigValue<String> customGarrysModPath;
    public static final ModConfigSpec.BooleanValue workshopSetupCompleted;
    public static final ModConfigSpec.ConfigValue<String> workshopContentPath;

    public static final ModConfigSpec SPEC;

    static {
        language = BUILDER
                .comment("Interface language used by GMod Models (independent of Minecraft's global language).")
                .translation("gmodmodels.configuration.language")
                .defineEnum("language", ModLanguage.EN_US);

        BUILDER.push("rendering");
        missingModelFallback = BUILDER
                .comment("Fallback rendering behavior when a configured Source model ID cannot be resolved.")
                .defineEnum("missingModelFallback", MissingModelFallback.ERROR_3D);
        forceVanillaShaderFallback = BUILDER
                .comment("Force vanilla entity shader fallback instead of custom VertexLitGeneric rendering.")
                .define("forceVanillaShaderFallback", false);
        enableFirstPersonArms = BUILDER
                .comment("Render active Source playermodel arms in first-person view.")
                .define("enableFirstPersonArms", true);
        renderModelShadows = BUILDER
                .comment("Render Source models in shader shadow passes and cast entity ground shadows. Disable for better FPS on complex models with shaders.")
                .define("renderModelShadows", true);
        BUILDER.pop();

        BUILDER.push("animation");
        enableJiggleBones = BUILDER
                .comment("Enable spring/pendulum jiggle bone physics simulation.")
                .define("enableJiggleBones", true);
        enableFacialFlexes = BUILDER
                .comment("Enable facial flex morph target evaluation.")
                .define("enableFacialFlexes", true);
        autoBlinkEnabled = BUILDER
                .comment("Enable automatic blinking when the model provides blink flexes.")
                .define("autoBlinkEnabled", true);

        BUILDER.push("transitions");
        transitionDurationSeconds = BUILDER
                .comment("Duration in seconds for smooth procedural and crossfade animation transitions.")
                .defineInRange("transitionDurationSeconds", 0.18, 0.05, 0.60);
        smoothJumpWalkTransition = BUILDER
                .comment("Smoothly blend between jumping/falling and walking/standing.")
                .define("smoothJumpWalkTransition", true);
        smoothWalkIdleTransition = BUILDER
                .comment("Smoothly damp locomotion amplitude when starting or stopping walking.")
                .define("smoothWalkIdleTransition", false);
        smoothWalkSprintTransition = BUILDER
                .comment("Smoothly blend between walking and sprinting posture and stride.")
                .define("smoothWalkSprintTransition", false);
        smoothCrouchTransition = BUILDER
                .comment("Smoothly blend between standing and sneaking/crouching.")
                .define("smoothCrouchTransition", false);
        smoothSwimTransition = BUILDER
                .comment("Smoothly crossfade when entering or exiting swimming animations.")
                .define("smoothSwimTransition", false);
        smoothElytraTransition = BUILDER
                .comment("Smoothly crossfade when entering or exiting Elytra flight.")
                .define("smoothElytraTransition", false);
        smoothSitTransition = BUILDER
                .comment("Smoothly crossfade when mounting or dismounting seats and vehicles.")
                .define("smoothSitTransition", false);
        smoothHeldItemTransition = BUILDER
                .comment("Smoothly blend arm posture when equipping or unequipping held items.")
                .define("smoothHeldItemTransition", false);
        smoothPoseModeTransition = BUILDER
                .comment("Smoothly crossfade when switching pose presets or MDL animation sequences.")
                .define("smoothPoseModeTransition", false);
        BUILDER.pop();

        BUILDER.pop();

        BUILDER.push("source_assets");
        autoMountGarrysModVpks = BUILDER
                .comment("Automatically mount base Garry's Mod / Source Engine .vpk archives from local Steam libraries for shared materials and textures.")
                .define("autoMountGarrysModVpks", true);
        customGarrysModPath = BUILDER
                .comment("Optional custom path to a Garry's Mod or Source game directory containing .vpk archives.")
                .define("customGarrysModPath", "");
        workshopSetupCompleted = BUILDER
                .comment("Whether the first-time Garry's Mod Workshop import prompt has been shown.")
                .define("workshopSetupCompleted", false);
        workshopContentPath = BUILDER
                .comment("Path to the Garry's Mod Steam Workshop folder (e.g. steamapps/workshop/content/4000).")
                .define("workshopContentPath", "");
        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    private ModClientConfig() {
    }

    /**
     * Persists config changes to disk when the spec is loaded, ignoring unbound states in tests.
     */
    public static void saveSafe() {
        try {
            SPEC.save();
        } catch (IllegalStateException | NullPointerException ignored) {
        }
    }

    /**
     * Reads the configured mod language, falling back to English when the config is not bound yet.
     */
    public static ModLanguage getLanguage() {
        try {
            ModLanguage value = language.get();
            return value != null ? value : ModLanguage.DEFAULT;
        } catch (IllegalStateException | NullPointerException ignored) {
            return ModLanguage.DEFAULT;
        }
    }

    /**
     * Writes the mod language into the config spec without saving to disk.
     */
    public static void setLanguage(ModLanguage value) {
        try {
            language.set(value != null ? value : ModLanguage.DEFAULT);
        } catch (IllegalStateException | NullPointerException ignored) {
        }
    }

    /**
     * Fallback visual used when a requested Source model is unavailable.
     */
    public enum MissingModelFallback {
        /** Render the classic Source 3D ERROR model placeholder. */
        ERROR_3D,
        /** Fall back to the vanilla entity/player model renderer. */
        VANILLA
    }
}
