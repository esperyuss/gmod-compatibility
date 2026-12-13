#version 330 core

in vec3 vViewPos;
in vec3 vNormal;
in vec3 vTangent;
in vec3 vBitangent;
in vec2 vUV;
in vec2 vIrisUV;
in float vIrisFront;
in float vFogDist;

uniform sampler2D uBaseTex;
uniform sampler2D uBumpTex;
uniform sampler2D uPhongExpTex;
uniform sampler2D uLightwarpTex;
uniform sampler2D uSelfIllumMaskTex;
uniform sampler2D uIrisTex;

uniform int uEyeMode;
uniform int uHasBumpMap;
uniform int uHasPhong;
uniform int uHasPhongExpTex;
uniform int uHasLightwarp;
uniform int uHasSelfIllumMask;
uniform int uHalfLambert;
uniform int uAlphaTest;
uniform float uAlphaTestRef;
uniform int uSelfIllum;
uniform int uBlendTintByBaseAlpha;
uniform int uUnlit;

uniform float uPhongExponent;
uniform float uPhongBoost;
uniform vec3 uPhongFresnelRanges;
uniform int uPhongAlbedoTint;
uniform vec3 uPhongTint;
uniform int uBaseMapAlphaPhongMask;

uniform int uRimLight;
uniform float uRimExponent;
uniform float uRimBoost;
uniform int uRimMask;

uniform vec3 uColor2;
uniform vec3 uPlayerColor;
uniform vec3 uSelfIllumTint;
uniform float uAlpha;

uniform vec3 uBlockLightColor;
uniform vec3 uSkyLightColor;
uniform vec3 uLightDir0;
uniform vec3 uLightDir1;
uniform float uHurtOverlay;

uniform float uFogStart;
uniform float uFogEnd;
uniform vec4 uFogColor;
uniform int uUseFog;

out vec4 fragColor;

float computeFresnel3Point(float nDotV, vec3 ranges) {
    float f = clamp(1.0 - nDotV, 0.0, 1.0);
    if (f < 0.5) {
        return mix(ranges.x, ranges.y, f * 2.0);
    }
    return mix(ranges.y, ranges.z, (f - 0.5) * 2.0);
}

void main() {
    vec4 baseSample;
    if (uEyeMode != 0) {
        vec4 irisSample = texture(uIrisTex, clamp(vIrisUV, 0.0, 1.0));
        if (vIrisFront < 0.0) {
            irisSample = textureLod(uIrisTex, vec2(0.0, 0.0), 0.0);
        }
        if (uEyeMode == 2) {
            baseSample = vec4(irisSample.rgb, 1.0);
        } else {
            vec4 scleraSample = texture(uBaseTex, vUV);
            baseSample = vec4(mix(scleraSample.rgb, irisSample.rgb, irisSample.a), 1.0);
        }
    } else {
        baseSample = texture(uBaseTex, vUV);
    }

    if (uEyeMode == 0 && uAlphaTest != 0 && baseSample.a < uAlphaTestRef) {
        discard;
    }

    vec3 albedo = baseSample.rgb;
    if (uBlendTintByBaseAlpha != 0) {
        vec3 tint = uColor2 * uPlayerColor;
        albedo = mix(albedo, albedo * tint, baseSample.a);
    } else {
        albedo *= uColor2 * uPlayerColor;
    }

    float outAlpha = (uEyeMode != 0 || uBlendTintByBaseAlpha != 0 || uSelfIllum != 0)
            ? uAlpha
            : (baseSample.a * uAlpha);

    vec3 N = normalize(vNormal);
    if (!gl_FrontFacing) {
        N = -N;
    }

    vec4 bumpSample = vec4(0.5, 0.5, 1.0, 1.0);
    if (uHasBumpMap != 0) {
        bumpSample = texture(uBumpTex, vUV);
        vec3 tsNormal = bumpSample.xyz * 2.0 - 1.0;
        // DirectX tangent-space normal maps used by Source Engine have inverted Y
        tsNormal.y = -tsNormal.y;
        vec3 T = dot(vTangent, vTangent) > 1e-6 ? normalize(vTangent) : vec3(1.0, 0.0, 0.0);
        vec3 B = dot(vBitangent, vBitangent) > 1e-6 ? normalize(vBitangent) : vec3(0.0, 1.0, 0.0);
        mat3 TBN = mat3(T, B, N);
        vec3 perturbed = TBN * tsNormal;
        if (dot(perturbed, perturbed) > 1e-6) {
            N = normalize(perturbed);
        }
    }

    vec3 V = dot(vViewPos, vViewPos) > 1e-6 ? normalize(-vViewPos) : vec3(0.0, 0.0, 1.0);
    vec3 L0 = dot(uLightDir0, uLightDir0) > 1e-6 ? normalize(uLightDir0) : vec3(0.0, 1.0, 0.0);
    vec3 L1 = dot(uLightDir1, uLightDir1) > 1e-6 ? normalize(uLightDir1) : vec3(0.0, -1.0, 0.0);

    float nDotL0 = dot(N, L0);
    float nDotL1 = dot(N, L1);

    float wrap0 = clamp(nDotL0 * 0.5 + 0.5, 0.0, 1.0);
    float wrap1 = clamp(nDotL1 * 0.5 + 0.5, 0.0, 1.0);

    vec3 lightTerm0;
    vec3 lightTerm1;
    if (uHasLightwarp != 0) {
        lightTerm0 = texture(uLightwarpTex, vec2(clamp(wrap0, 0.005, 0.995), 0.5)).rgb;
        lightTerm1 = texture(uLightwarpTex, vec2(clamp(wrap1, 0.005, 0.995), 0.5)).rgb;
    } else if (uHalfLambert != 0) {
        lightTerm0 = vec3(pow(wrap0, 2.0));
        lightTerm1 = vec3(pow(wrap1, 2.0));
    } else {
        lightTerm0 = vec3(max(nDotL0, 0.0));
        lightTerm1 = vec3(max(nDotL1, 0.0));
    }

    vec3 ambientLight = (uSkyLightColor + uBlockLightColor) * 0.40;
    vec3 keyLightColor = uSkyLightColor * 0.72 + uBlockLightColor * 0.55 + vec3(0.08);
    vec3 fillLightColor = uSkyLightColor * 0.28 + uBlockLightColor * 0.22;
    vec3 diffuseLight = ambientLight + keyLightColor * lightTerm0 + fillLightColor * lightTerm1;

    float nDotV = clamp(dot(N, V), 0.0, 1.0);

    vec4 expTexSample = vec4(0.0, 0.0, 0.0, 1.0);
    if (uHasPhongExpTex != 0) {
        expTexSample = texture(uPhongExpTex, vUV);
    }

    vec3 specular = vec3(0.0);
    if (uHasPhong != 0) {
        float phongMask = 1.0;
        if (uBaseMapAlphaPhongMask != 0) {
            phongMask = baseSample.a;
        } else if (uHasBumpMap != 0) {
            phongMask = bumpSample.a;
        }

        float phongExp = max(uPhongExponent, 1.0);
        if (uHasPhongExpTex != 0 && expTexSample.r > 0.001) {
            phongExp = max(expTexSample.r * 150.0, 1.0);
        }

        float fresnel = computeFresnel3Point(nDotV, uPhongFresnelRanges);

        vec3 H0 = normalize(L0 + V);
        vec3 H1 = normalize(L1 + V);
        float spec0 = pow(max(dot(N, H0), 0.0), phongExp) * max(nDotL0, 0.0);
        float spec1 = pow(max(dot(N, H1), 0.0), phongExp) * max(nDotL1, 0.0);

        vec3 specTint = uPhongTint;
        if (uPhongAlbedoTint != 0) {
            float albedoTintWeight = (uHasPhongExpTex != 0) ? clamp(expTexSample.g, 0.0, 1.0) : 1.0;
            specTint = mix(uPhongTint, albedo, albedoTintWeight);
        }

        specular = (keyLightColor * spec0 + fillLightColor * spec1 * 0.4)
                * phongMask * fresnel * uPhongBoost * specTint;
    }

    vec3 rimColor = vec3(0.0);
    if (uRimLight != 0) {
        float rimFresnel = pow(clamp(1.0 - nDotV, 0.0, 1.0), max(uRimExponent, 0.5));
        float rimMask = (uRimMask != 0 && uHasPhongExpTex != 0) ? expTexSample.a : 1.0;
        float rimDirectional = clamp(nDotL0 * 0.5 + 0.5, 0.25, 1.0);
        vec3 rimLightBase = uSkyLightColor * 0.6 + uBlockLightColor * 0.4 + vec3(0.15);
        rimColor = rimLightBase * rimFresnel * rimMask * uRimBoost * rimDirectional;
    }

    vec3 litColor;
    if (uUnlit != 0) {
        litColor = albedo;
    } else {
        litColor = albedo * diffuseLight + specular + rimColor;

        if (uSelfIllum != 0) {
            float illumMask = (uHasSelfIllumMask != 0)
                    ? texture(uSelfIllumMaskTex, vUV).r
                    : baseSample.a;
            vec3 selfIllumColor = albedo * uSelfIllumTint;
            litColor = mix(litColor, selfIllumColor, clamp(illumMask, 0.0, 1.0));
        }
    }

    if (uHurtOverlay > 0.001) {
        litColor = mix(litColor, vec3(0.85, 0.12, 0.12), clamp(uHurtOverlay * 0.45, 0.0, 0.6));
    }

    if (uUseFog != 0) {
        float fogSpan = max(uFogEnd - uFogStart, 0.0001);
        float fogFactor = clamp((uFogEnd - vFogDist) / fogSpan, 0.0, 1.0);
        litColor = mix(uFogColor.rgb, litColor, fogFactor);
    }

    fragColor = vec4(litColor, clamp(outAlpha, 0.0, 1.0));
}
