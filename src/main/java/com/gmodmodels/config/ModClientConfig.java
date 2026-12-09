package com.gmodmodels.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client configuration specification for GMod Models rendering and animation behavior.
 */
public final class ModClientConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.EnumValue<MissingModelFallback> missingModelFallback;
    public static final ModConfigSpec.BooleanValue forceVanillaShaderFallback;
    public static final ModConfigSpec.BooleanValue enableJiggleBones;
    public static final ModConfigSpec.BooleanValue enableFacialFlexes;
    public static final ModConfigSpec.BooleanValue enableFirstPersonArms;
    public static final ModConfigSpec.BooleanValue autoBlinkEnabled;

    public static final ModConfigSpec SPEC;

    static {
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
        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    private ModClientConfig() {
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
