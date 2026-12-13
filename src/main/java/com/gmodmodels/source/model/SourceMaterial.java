package com.gmodmodels.source.model;

import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.Locale;

/**
 * Immutable Source Engine VMT material definition and resolved texture data.
 */
public record SourceMaterial(
        String name,
        String shaderName,
        @Nullable SourceTextureData baseTexture,
        @Nullable SourceTextureData irisTexture,
        @Nullable SourceTextureData bumpMap,
        @Nullable SourceTextureData phongExponentTexture,
        @Nullable SourceTextureData lightwarpTexture,
        @Nullable SourceTextureData selfIllumMask,
        boolean halfLambert,
        boolean phong,
        float phongExponent,
        float phongBoost,
        Vector3f phongFresnelRanges,
        boolean phongAlbedoTint,
        Vector3f phongTint,
        boolean baseMapAlphaPhongMask,
        boolean rimLight,
        float rimExponent,
        float rimBoost,
        boolean rimMask,
        boolean selfIllum,
        Vector3f selfIllumTint,
        boolean translucent,
        boolean alphaTest,
        float alphaTestRef,
        boolean nocull,
        boolean additive,
        Vector3f color2,
        boolean blendTintByBaseAlpha,
        boolean hasPlayerColorProxy,
        float alpha,
        boolean noDraw
) {
    public SourceMaterial {
        name = name != null ? name : "";
        shaderName = (shaderName != null && !shaderName.isBlank()) ? shaderName : "VertexLitGeneric";
        phongFresnelRanges = phongFresnelRanges != null ? new Vector3f(phongFresnelRanges) : new Vector3f(0.0f, 0.5f, 1.0f);
        phongTint = phongTint != null ? new Vector3f(phongTint) : new Vector3f(1.0f, 1.0f, 1.0f);
        selfIllumTint = selfIllumTint != null ? new Vector3f(selfIllumTint) : new Vector3f(1.0f, 1.0f, 1.0f);
        color2 = color2 != null ? new Vector3f(color2) : new Vector3f(1.0f, 1.0f, 1.0f);
    }

    public boolean isUnlit() {
        return shaderName.equalsIgnoreCase("UnlitGeneric")
                || shaderName.equalsIgnoreCase("UnlitTwoTexture");
    }

    public boolean isEyesShader() {
        String lower = shaderName.trim().toLowerCase(Locale.ROOT);
        return lower.equals("eyes") || lower.startsWith("eyes_");
    }

    public boolean isEyeRefractShader() {
        String lower = shaderName.trim().toLowerCase(Locale.ROOT);
        return lower.equals("eyerefract") || lower.startsWith("eyerefract_");
    }

    public boolean isEyeShader() {
        return isEyesShader() || isEyeRefractShader();
    }

    public boolean isInvisible() {
        return noDraw || alpha <= 0.001f;
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    /**
     * Mutable builder for {@link SourceMaterial} populated with Source {@code VertexLitGeneric} defaults.
     */
    public static final class Builder {
        private final String name;
        private String shaderName = "VertexLitGeneric";
        private @Nullable SourceTextureData baseTexture;
        private @Nullable SourceTextureData irisTexture;
        private @Nullable SourceTextureData bumpMap;
        private @Nullable SourceTextureData phongExponentTexture;
        private @Nullable SourceTextureData lightwarpTexture;
        private @Nullable SourceTextureData selfIllumMask;
        private boolean halfLambert;
        private boolean phong;
        private float phongExponent = 5.0f;
        private float phongBoost = 1.0f;
        private Vector3f phongFresnelRanges = new Vector3f(0.0f, 0.5f, 1.0f);
        private boolean phongAlbedoTint;
        private Vector3f phongTint = new Vector3f(1.0f, 1.0f, 1.0f);
        private boolean baseMapAlphaPhongMask;
        private boolean rimLight;
        private float rimExponent = 4.0f;
        private float rimBoost = 1.0f;
        private boolean rimMask;
        private boolean selfIllum;
        private Vector3f selfIllumTint = new Vector3f(1.0f, 1.0f, 1.0f);
        private boolean translucent;
        private boolean alphaTest;
        private float alphaTestRef = 0.5f;
        private boolean nocull;
        private boolean additive;
        private Vector3f color2 = new Vector3f(1.0f, 1.0f, 1.0f);
        private boolean blendTintByBaseAlpha;
        private boolean hasPlayerColorProxy;
        private float alpha = 1.0f;
        private boolean noDraw;

        private Builder(String name) {
            this.name = name != null ? name : "";
        }

        public Builder shaderName(String shaderName) {
            this.shaderName = shaderName;
            return this;
        }

        public Builder baseTexture(@Nullable SourceTextureData baseTexture) {
            this.baseTexture = baseTexture;
            return this;
        }

        public Builder irisTexture(@Nullable SourceTextureData irisTexture) {
            this.irisTexture = irisTexture;
            return this;
        }

        public Builder bumpMap(@Nullable SourceTextureData bumpMap) {
            this.bumpMap = bumpMap;
            return this;
        }

        public Builder phongExponentTexture(@Nullable SourceTextureData phongExponentTexture) {
            this.phongExponentTexture = phongExponentTexture;
            return this;
        }

        public Builder lightwarpTexture(@Nullable SourceTextureData lightwarpTexture) {
            this.lightwarpTexture = lightwarpTexture;
            return this;
        }

        public Builder selfIllumMask(@Nullable SourceTextureData selfIllumMask) {
            this.selfIllumMask = selfIllumMask;
            return this;
        }

        public Builder halfLambert(boolean halfLambert) {
            this.halfLambert = halfLambert;
            return this;
        }

        public Builder phong(boolean phong) {
            this.phong = phong;
            return this;
        }

        public Builder phongExponent(float phongExponent) {
            this.phongExponent = phongExponent;
            return this;
        }

        public Builder phongBoost(float phongBoost) {
            this.phongBoost = phongBoost;
            return this;
        }

        public Builder phongFresnelRanges(Vector3f phongFresnelRanges) {
            this.phongFresnelRanges = phongFresnelRanges != null ? new Vector3f(phongFresnelRanges) : new Vector3f(0.0f, 0.5f, 1.0f);
            return this;
        }

        public Builder phongAlbedoTint(boolean phongAlbedoTint) {
            this.phongAlbedoTint = phongAlbedoTint;
            return this;
        }

        public Builder phongTint(Vector3f phongTint) {
            this.phongTint = phongTint != null ? new Vector3f(phongTint) : new Vector3f(1.0f, 1.0f, 1.0f);
            return this;
        }

        public Builder baseMapAlphaPhongMask(boolean baseMapAlphaPhongMask) {
            this.baseMapAlphaPhongMask = baseMapAlphaPhongMask;
            return this;
        }

        public Builder rimLight(boolean rimLight) {
            this.rimLight = rimLight;
            return this;
        }

        public Builder rimExponent(float rimExponent) {
            this.rimExponent = rimExponent;
            return this;
        }

        public Builder rimBoost(float rimBoost) {
            this.rimBoost = rimBoost;
            return this;
        }

        public Builder rimMask(boolean rimMask) {
            this.rimMask = rimMask;
            return this;
        }

        public Builder selfIllum(boolean selfIllum) {
            this.selfIllum = selfIllum;
            return this;
        }

        public Builder selfIllumTint(Vector3f selfIllumTint) {
            this.selfIllumTint = selfIllumTint != null ? new Vector3f(selfIllumTint) : new Vector3f(1.0f, 1.0f, 1.0f);
            return this;
        }

        public Builder translucent(boolean translucent) {
            this.translucent = translucent;
            return this;
        }

        public Builder alphaTest(boolean alphaTest) {
            this.alphaTest = alphaTest;
            return this;
        }

        public Builder alphaTestRef(float alphaTestRef) {
            this.alphaTestRef = alphaTestRef;
            return this;
        }

        public Builder nocull(boolean nocull) {
            this.nocull = nocull;
            return this;
        }

        public Builder additive(boolean additive) {
            this.additive = additive;
            return this;
        }

        public Builder color2(Vector3f color2) {
            this.color2 = color2 != null ? new Vector3f(color2) : new Vector3f(1.0f, 1.0f, 1.0f);
            return this;
        }

        public Builder blendTintByBaseAlpha(boolean blendTintByBaseAlpha) {
            this.blendTintByBaseAlpha = blendTintByBaseAlpha;
            return this;
        }

        public Builder hasPlayerColorProxy(boolean hasPlayerColorProxy) {
            this.hasPlayerColorProxy = hasPlayerColorProxy;
            return this;
        }

        public Builder alpha(float alpha) {
            this.alpha = alpha;
            return this;
        }

        public Builder noDraw(boolean noDraw) {
            this.noDraw = noDraw;
            return this;
        }

        public SourceMaterial build() {
            return new SourceMaterial(
                    name,
                    shaderName,
                    baseTexture,
                    irisTexture,
                    bumpMap,
                    phongExponentTexture,
                    lightwarpTexture,
                    selfIllumMask,
                    halfLambert,
                    phong,
                    phongExponent,
                    phongBoost,
                    phongFresnelRanges,
                    phongAlbedoTint,
                    phongTint,
                    baseMapAlphaPhongMask,
                    rimLight,
                    rimExponent,
                    rimBoost,
                    rimMask,
                    selfIllum,
                    selfIllumTint,
                    translucent,
                    alphaTest,
                    alphaTestRef,
                    nocull,
                    additive,
                    color2,
                    blendTintByBaseAlpha,
                    hasPlayerColorProxy,
                    alpha,
                    noDraw
            );
        }
    }
}
