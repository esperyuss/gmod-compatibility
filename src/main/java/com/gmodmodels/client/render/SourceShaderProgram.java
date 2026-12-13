package com.gmodmodels.client.render;

import com.gmodmodels.source.model.SourceEyeballProjection;
import com.mojang.blaze3d.platform.GlStateManager;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Manages the GLSL 330 {@code VertexLitGeneric} shader program, cached uniform locations,
 * and the {@code 512 x 4} {@code GL_RGBA32F} GPU skinning bone palette texture.
 */
public final class SourceShaderProgram {
    public static final int MAX_BONES = 512;
    public static final int BONE_TEXTURE_UNIT = 5;
    public static final int IRIS_TEXTURE_UNIT = 6;

    private static final Logger LOGGER = LoggerFactory.getLogger(SourceShaderProgram.class);
    private static final String VERT_RESOURCE = "/assets/gmodmodels/shaders/gmod_source.vsh";
    private static final String FRAG_RESOURCE = "/assets/gmodmodels/shaders/gmod_source.fsh";

    private int programId;
    private int boneTextureId;
    private boolean initialized;
    private boolean valid;

    private final FloatBuffer boneUploadBuffer = MemoryUtil.memAllocFloat(MAX_BONES * 16);
    private final FloatBuffer mat4Buffer = MemoryUtil.memAllocFloat(16);
    private final FloatBuffer mat3Buffer = MemoryUtil.memAllocFloat(9);
    private final float[] tmpMatrix = new float[16];

    // Vertex uniforms
    private int uModelView = -1;
    private int uProjection = -1;
    private int uNormalMatrix = -1;
    private int uBoneTex = -1;
    private int uBoneCount = -1;
    private int uUseIrisProj = -1;
    private int uIrisProjU = -1;
    private int uIrisProjV = -1;
    private int uIrisProjFwd = -1;

    // Fragment samplers
    private int uBaseTex = -1;
    private int uBumpTex = -1;
    private int uPhongExpTex = -1;
    private int uLightwarpTex = -1;
    private int uSelfIllumMaskTex = -1;
    private int uIrisTex = -1;

    // Material flags & parameters
    private int uEyeMode = -1;
    private int uHasBumpMap = -1;
    private int uHasPhong = -1;
    private int uHasPhongExpTex = -1;
    private int uHasLightwarp = -1;
    private int uHasSelfIllumMask = -1;
    private int uHalfLambert = -1;
    private int uAlphaTest = -1;
    private int uAlphaTestRef = -1;
    private int uSelfIllum = -1;
    private int uBlendTintByBaseAlpha = -1;
    private int uUnlit = -1;

    private int uPhongExponent = -1;
    private int uPhongBoost = -1;
    private int uPhongFresnelRanges = -1;
    private int uPhongAlbedoTint = -1;
    private int uPhongTint = -1;
    private int uBaseMapAlphaPhongMask = -1;

    private int uRimLight = -1;
    private int uRimExponent = -1;
    private int uRimBoost = -1;
    private int uRimMask = -1;

    private int uColor2 = -1;
    private int uPlayerColor = -1;
    private int uSelfIllumTint = -1;
    private int uAlpha = -1;

    private int uBlockLightColor = -1;
    private int uSkyLightColor = -1;
    private int uLightDir0 = -1;
    private int uLightDir1 = -1;
    private int uHurtOverlay = -1;

    private int uFogStart = -1;
    private int uFogEnd = -1;
    private int uFogColor = -1;
    private int uUseFog = -1;

    public boolean ensureInitialized() {
        if (initialized) {
            return valid;
        }
        initialized = true;

        int vertShader = 0;
        int fragShader = 0;
        try {
            String vertSrc = readResource(VERT_RESOURCE);
            String fragSrc = readResource(FRAG_RESOURCE);

            vertShader = compileShader(GL20.GL_VERTEX_SHADER, vertSrc, VERT_RESOURCE);
            fragShader = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc, FRAG_RESOURCE);

            int prog = GL20.glCreateProgram();
            GL20.glAttachShader(prog, vertShader);
            GL20.glAttachShader(prog, fragShader);
            GL20.glLinkProgram(prog);

            if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetProgramInfoLog(prog, 4096);
                GL20.glDeleteProgram(prog);
                LOGGER.error("Failed to link Source VertexLitGeneric shader: {}", log);
                valid = false;
                return false;
            }

            this.programId = prog;
            cacheUniformLocations();
            createBoneTexture();
            bindSamplerDefaults();
            valid = true;
            return true;
        } catch (Throwable t) {
            LOGGER.error("Failed to initialize Source VertexLitGeneric shader program", t);
            disposeGlObjects();
            valid = false;
            return false;
        } finally {
            if (vertShader != 0) {
                GL20.glDeleteShader(vertShader);
            }
            if (fragShader != 0) {
                GL20.glDeleteShader(fragShader);
            }
        }
    }

    public boolean isValid() {
        return valid && programId != 0 && boneTextureId != 0;
    }

    public void use() {
        GlStateManager._glUseProgram(programId);
        GL20.glUseProgram(programId);
    }

    public void uploadBoneMatrices(Matrix4f[] matrices) {
        int count = matrices != null ? Math.min(matrices.length, MAX_BONES) : 0;
        GL20.glUniform1i(uBoneCount, count);

        int targetUnit = GL13.GL_TEXTURE0 + BONE_TEXTURE_UNIT;
        GlStateManager._activeTexture(targetUnit);
        GL13.glActiveTexture(targetUnit);
        GlStateManager._bindTexture(boneTextureId);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, boneTextureId);

        if (count <= 0) {
            return;
        }

        int rowStride = count * 4;
        boneUploadBuffer.clear();
        for (int b = 0; b < count; b++) {
            Matrix4f m = matrices[b];
            if (m == null) {
                putIdentityIntoBoneBuffer(b, rowStride);
            } else {
                m.get(tmpMatrix);
                int base = b * 4;
                // Column 0..3 -> rows 0..3 of the 512x4 RGBA32F bone texture
                for (int c = 0; c < 4; c++) {
                    int rowOffset = c * rowStride + base;
                    int srcOffset = c * 4;
                    boneUploadBuffer.put(rowOffset, tmpMatrix[srcOffset]);
                    boneUploadBuffer.put(rowOffset + 1, tmpMatrix[srcOffset + 1]);
                    boneUploadBuffer.put(rowOffset + 2, tmpMatrix[srcOffset + 2]);
                    boneUploadBuffer.put(rowOffset + 3, tmpMatrix[srcOffset + 3]);
                }
            }
        }
        boneUploadBuffer.position(0);
        boneUploadBuffer.limit(4 * rowStride);

        try (PixelUnpackGuard ignored = new PixelUnpackGuard(4)) {
            GL11.glTexSubImage2D(
                    GL11.GL_TEXTURE_2D,
                    0,
                    0,
                    0,
                    count,
                    4,
                    GL11.GL_RGBA,
                    GL11.GL_FLOAT,
                    boneUploadBuffer
            );
        }
    }

    private void putIdentityIntoBoneBuffer(int boneIdx, int rowStride) {
        int base = boneIdx * 4;
        for (int c = 0; c < 4; c++) {
            int rowOffset = c * rowStride + base;
            boneUploadBuffer.put(rowOffset, c == 0 ? 1.0f : 0.0f);
            boneUploadBuffer.put(rowOffset + 1, c == 1 ? 1.0f : 0.0f);
            boneUploadBuffer.put(rowOffset + 2, c == 2 ? 1.0f : 0.0f);
            boneUploadBuffer.put(rowOffset + 3, c == 3 ? 1.0f : 0.0f);
        }
    }

    public void setTransformUniforms(Matrix4f modelView, Matrix4f projection, Matrix3f normalMatrix) {
        mat4Buffer.clear();
        modelView.get(mat4Buffer);
        GL20.glUniformMatrix4fv(uModelView, false, mat4Buffer);

        mat4Buffer.clear();
        projection.get(mat4Buffer);
        GL20.glUniformMatrix4fv(uProjection, false, mat4Buffer);

        mat3Buffer.clear();
        normalMatrix.get(mat3Buffer);
        GL20.glUniformMatrix3fv(uNormalMatrix, false, mat3Buffer);
    }

    public void setLightingUniforms(
            Vector3f blockLightColor,
            Vector3f skyLightColor,
            Vector3f lightDir0,
            Vector3f lightDir1,
            float hurtOverlay
    ) {
        GL20.glUniform3f(uBlockLightColor, blockLightColor.x, blockLightColor.y, blockLightColor.z);
        GL20.glUniform3f(uSkyLightColor, skyLightColor.x, skyLightColor.y, skyLightColor.z);
        GL20.glUniform3f(uLightDir0, lightDir0.x, lightDir0.y, lightDir0.z);
        GL20.glUniform3f(uLightDir1, lightDir1.x, lightDir1.y, lightDir1.z);
        GL20.glUniform1f(uHurtOverlay, hurtOverlay);
    }

    public void setFogUniforms(boolean useFog, float fogStart, float fogEnd, float r, float g, float b, float a) {
        GL20.glUniform1i(uUseFog, useFog ? 1 : 0);
        GL20.glUniform1f(uFogStart, fogStart);
        GL20.glUniform1f(uFogEnd, fogEnd);
        GL20.glUniform4f(uFogColor, r, g, b, a);
    }

    public void setMaterialUniforms(
            boolean hasBumpMap,
            boolean hasPhong,
            boolean hasPhongExpTex,
            boolean hasLightwarp,
            boolean hasSelfIllumMask,
            boolean halfLambert,
            boolean alphaTest,
            float alphaTestRef,
            boolean selfIllum,
            boolean blendTintByBaseAlpha,
            boolean unlit,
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
            Vector3f color2,
            Vector3f playerColor,
            Vector3f selfIllumTint,
            float alpha
    ) {
        GL20.glUniform1i(uHasBumpMap, hasBumpMap ? 1 : 0);
        GL20.glUniform1i(uHasPhong, hasPhong ? 1 : 0);
        GL20.glUniform1i(uHasPhongExpTex, hasPhongExpTex ? 1 : 0);
        GL20.glUniform1i(uHasLightwarp, hasLightwarp ? 1 : 0);
        GL20.glUniform1i(uHasSelfIllumMask, hasSelfIllumMask ? 1 : 0);
        GL20.glUniform1i(uHalfLambert, halfLambert ? 1 : 0);
        GL20.glUniform1i(uAlphaTest, alphaTest ? 1 : 0);
        GL20.glUniform1f(uAlphaTestRef, alphaTestRef);
        GL20.glUniform1i(uSelfIllum, selfIllum ? 1 : 0);
        GL20.glUniform1i(uBlendTintByBaseAlpha, blendTintByBaseAlpha ? 1 : 0);
        GL20.glUniform1i(uUnlit, unlit ? 1 : 0);

        GL20.glUniform1f(uPhongExponent, phongExponent);
        GL20.glUniform1f(uPhongBoost, phongBoost);
        GL20.glUniform3f(uPhongFresnelRanges, phongFresnelRanges.x, phongFresnelRanges.y, phongFresnelRanges.z);
        GL20.glUniform1i(uPhongAlbedoTint, phongAlbedoTint ? 1 : 0);
        GL20.glUniform3f(uPhongTint, phongTint.x, phongTint.y, phongTint.z);
        GL20.glUniform1i(uBaseMapAlphaPhongMask, baseMapAlphaPhongMask ? 1 : 0);

        GL20.glUniform1i(uRimLight, rimLight ? 1 : 0);
        GL20.glUniform1f(uRimExponent, rimExponent);
        GL20.glUniform1f(uRimBoost, rimBoost);
        GL20.glUniform1i(uRimMask, rimMask ? 1 : 0);

        GL20.glUniform3f(uColor2, color2.x, color2.y, color2.z);
        GL20.glUniform3f(uPlayerColor, playerColor.x, playerColor.y, playerColor.z);
        GL20.glUniform3f(uSelfIllumTint, selfIllumTint.x, selfIllumTint.y, selfIllumTint.z);
        GL20.glUniform1f(uAlpha, alpha);
    }

    public void setEyeUniforms(int eyeMode, @Nullable SourceEyeballProjection eyeProjection) {
        GL20.glUniform1i(uEyeMode, eyeMode);
        if (eyeMode != 0 && eyeProjection != null) {
            GL20.glUniform1i(uUseIrisProj, 1);
            Vector4f pu = eyeProjection.projU();
            Vector4f pv = eyeProjection.projV();
            Vector4f pf = eyeProjection.projFwd();
            GL20.glUniform4f(uIrisProjU, pu.x, pu.y, pu.z, pu.w);
            GL20.glUniform4f(uIrisProjV, pv.x, pv.y, pv.z, pv.w);
            GL20.glUniform4f(uIrisProjFwd, pf.x, pf.y, pf.z, pf.w);
        } else {
            GL20.glUniform1i(uUseIrisProj, 0);
            GL20.glUniform4f(uIrisProjU, 0.0f, 0.0f, 0.0f, 0.5f);
            GL20.glUniform4f(uIrisProjV, 0.0f, 0.0f, 0.0f, 0.5f);
            GL20.glUniform4f(uIrisProjFwd, 0.0f, 0.0f, 0.0f, 1.0f);
        }
    }

    public void dispose() {
        disposeGlObjects();
        initialized = false;
        valid = false;
    }

    public void freeNativeBuffers() {
        dispose();
        MemoryUtil.memFree(boneUploadBuffer);
        MemoryUtil.memFree(mat4Buffer);
        MemoryUtil.memFree(mat3Buffer);
    }

    private void disposeGlObjects() {
        if (programId != 0) {
            GL20.glDeleteProgram(programId);
            programId = 0;
        }
        if (boneTextureId != 0) {
            GL11.glDeleteTextures(boneTextureId);
            boneTextureId = 0;
        }
    }

    private void cacheUniformLocations() {
        uModelView = GL20.glGetUniformLocation(programId, "uModelView");
        uProjection = GL20.glGetUniformLocation(programId, "uProjection");
        uNormalMatrix = GL20.glGetUniformLocation(programId, "uNormalMatrix");
        uBoneTex = GL20.glGetUniformLocation(programId, "uBoneTex");
        uBoneCount = GL20.glGetUniformLocation(programId, "uBoneCount");
        uUseIrisProj = GL20.glGetUniformLocation(programId, "uUseIrisProj");
        uIrisProjU = GL20.glGetUniformLocation(programId, "uIrisProjU");
        uIrisProjV = GL20.glGetUniformLocation(programId, "uIrisProjV");
        uIrisProjFwd = GL20.glGetUniformLocation(programId, "uIrisProjFwd");

        uBaseTex = GL20.glGetUniformLocation(programId, "uBaseTex");
        uBumpTex = GL20.glGetUniformLocation(programId, "uBumpTex");
        uPhongExpTex = GL20.glGetUniformLocation(programId, "uPhongExpTex");
        uLightwarpTex = GL20.glGetUniformLocation(programId, "uLightwarpTex");
        uSelfIllumMaskTex = GL20.glGetUniformLocation(programId, "uSelfIllumMaskTex");
        uIrisTex = GL20.glGetUniformLocation(programId, "uIrisTex");

        uEyeMode = GL20.glGetUniformLocation(programId, "uEyeMode");

        uHasBumpMap = GL20.glGetUniformLocation(programId, "uHasBumpMap");
        uHasPhong = GL20.glGetUniformLocation(programId, "uHasPhong");
        uHasPhongExpTex = GL20.glGetUniformLocation(programId, "uHasPhongExpTex");
        uHasLightwarp = GL20.glGetUniformLocation(programId, "uHasLightwarp");
        uHasSelfIllumMask = GL20.glGetUniformLocation(programId, "uHasSelfIllumMask");
        uHalfLambert = GL20.glGetUniformLocation(programId, "uHalfLambert");
        uAlphaTest = GL20.glGetUniformLocation(programId, "uAlphaTest");
        uAlphaTestRef = GL20.glGetUniformLocation(programId, "uAlphaTestRef");
        uSelfIllum = GL20.glGetUniformLocation(programId, "uSelfIllum");
        uBlendTintByBaseAlpha = GL20.glGetUniformLocation(programId, "uBlendTintByBaseAlpha");
        uUnlit = GL20.glGetUniformLocation(programId, "uUnlit");

        uPhongExponent = GL20.glGetUniformLocation(programId, "uPhongExponent");
        uPhongBoost = GL20.glGetUniformLocation(programId, "uPhongBoost");
        uPhongFresnelRanges = GL20.glGetUniformLocation(programId, "uPhongFresnelRanges");
        uPhongAlbedoTint = GL20.glGetUniformLocation(programId, "uPhongAlbedoTint");
        uPhongTint = GL20.glGetUniformLocation(programId, "uPhongTint");
        uBaseMapAlphaPhongMask = GL20.glGetUniformLocation(programId, "uBaseMapAlphaPhongMask");

        uRimLight = GL20.glGetUniformLocation(programId, "uRimLight");
        uRimExponent = GL20.glGetUniformLocation(programId, "uRimExponent");
        uRimBoost = GL20.glGetUniformLocation(programId, "uRimBoost");
        uRimMask = GL20.glGetUniformLocation(programId, "uRimMask");

        uColor2 = GL20.glGetUniformLocation(programId, "uColor2");
        uPlayerColor = GL20.glGetUniformLocation(programId, "uPlayerColor");
        uSelfIllumTint = GL20.glGetUniformLocation(programId, "uSelfIllumTint");
        uAlpha = GL20.glGetUniformLocation(programId, "uAlpha");

        uBlockLightColor = GL20.glGetUniformLocation(programId, "uBlockLightColor");
        uSkyLightColor = GL20.glGetUniformLocation(programId, "uSkyLightColor");
        uLightDir0 = GL20.glGetUniformLocation(programId, "uLightDir0");
        uLightDir1 = GL20.glGetUniformLocation(programId, "uLightDir1");
        uHurtOverlay = GL20.glGetUniformLocation(programId, "uHurtOverlay");

        uFogStart = GL20.glGetUniformLocation(programId, "uFogStart");
        uFogEnd = GL20.glGetUniformLocation(programId, "uFogEnd");
        uFogColor = GL20.glGetUniformLocation(programId, "uFogColor");
        uUseFog = GL20.glGetUniformLocation(programId, "uUseFog");
    }

    private void createBoneTexture() {
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int boneUnit = GL13.GL_TEXTURE0 + BONE_TEXTURE_UNIT;
        GlStateManager._activeTexture(boneUnit);
        GL13.glActiveTexture(boneUnit);
        int prevBoneTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        boneTextureId = GL11.glGenTextures();
        GlStateManager._bindTexture(boneTextureId);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, boneTextureId);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        try (PixelUnpackGuard ignored = new PixelUnpackGuard(4)) {
            GL11.glTexImage2D(
                    GL11.GL_TEXTURE_2D,
                    0,
                    GL30.GL_RGBA32F,
                    MAX_BONES,
                    4,
                    0,
                    GL11.GL_RGBA,
                    GL11.GL_FLOAT,
                    (FloatBuffer) null
            );
        }

        GlStateManager._bindTexture(prevBoneTex);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevBoneTex);
        GlStateManager._activeTexture(prevActive);
        GL13.glActiveTexture(prevActive);
    }

    private void bindSamplerDefaults() {
        int prevProg = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GL20.glUseProgram(programId);
        GL20.glUniform1i(uBaseTex, 0);
        GL20.glUniform1i(uBumpTex, 1);
        GL20.glUniform1i(uPhongExpTex, 2);
        GL20.glUniform1i(uLightwarpTex, 3);
        GL20.glUniform1i(uSelfIllumMaskTex, 4);
        GL20.glUniform1i(uBoneTex, BONE_TEXTURE_UNIT);
        GL20.glUniform1i(uIrisTex, IRIS_TEXTURE_UNIT);
        GL20.glUseProgram(prevProg);
    }

    private static int compileShader(int type, String source, String resourcePath) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader, 4096);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("Shader compile failed (" + resourcePath + "): " + log);
        }
        return shader;
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = SourceShaderProgram.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("Missing shader resource: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
