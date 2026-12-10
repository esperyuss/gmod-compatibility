package com.gmodmodels.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import net.neoforged.neoforge.client.GlStateBackup;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/**
 * RAII guard that captures raw OpenGL state and Blaze3D {@link GlStateManager} state
 * before custom GL33 rendering and restores both on {@link #close()}.
 */
public final class GlStateGuard implements AutoCloseable {
    public static final int TRACKED_TEXTURE_UNITS = 6; // units 0..5

    private final GlStateBackup blazeBackup = new GlStateBackup();

    private final int prevProgram;
    private final int prevVao;
    private final int prevArrayBuffer;
    private final int prevElementBuffer;
    private final int prevActiveTexture;
    private final int[] prevTextures = new int[TRACKED_TEXTURE_UNITS];

    private final boolean prevBlendEnabled;
    private final int prevBlendSrcRgb;
    private final int prevBlendDstRgb;
    private final int prevBlendSrcAlpha;
    private final int prevBlendDstAlpha;
    private final int prevBlendEqRgb;
    private final int prevBlendEqAlpha;

    private final boolean prevCullEnabled;
    private final int prevCullMode;
    private final int prevFrontFace;

    private final boolean prevDepthTestEnabled;
    private final boolean prevDepthWriteMask;
    private final int prevDepthFunc;

    private boolean closed;

    public GlStateGuard() {
        GlStateManager._backupGlState(blazeBackup);

        this.prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        this.prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        this.prevArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        this.prevElementBuffer = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        this.prevActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);

        for (int unit = 0; unit < TRACKED_TEXTURE_UNITS; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            this.prevTextures[unit] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        }
        GL13.glActiveTexture(this.prevActiveTexture);

        this.prevBlendEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
        this.prevBlendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        this.prevBlendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        this.prevBlendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        this.prevBlendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        this.prevBlendEqRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
        this.prevBlendEqAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);

        this.prevCullEnabled = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        this.prevCullMode = GL11.glGetInteger(GL11.GL_CULL_FACE_MODE);
        this.prevFrontFace = GL11.glGetInteger(GL11.GL_FRONT_FACE);

        this.prevDepthTestEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        this.prevDepthWriteMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        this.prevDepthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;

        // Restore Blaze3D tracked state first, then enforce exact raw GL state
        GlStateManager._restoreGlState(blazeBackup);

        GlStateManager._glUseProgram(prevProgram);
        GL20.glUseProgram(prevProgram);
        GL30.glBindVertexArray(prevVao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevElementBuffer);

        for (int unit = 0; unit < TRACKED_TEXTURE_UNITS; unit++) {
            int target = GL13.GL_TEXTURE0 + unit;
            GlStateManager._activeTexture(target);
            GL13.glActiveTexture(target);
            GlStateManager._bindTexture(prevTextures[unit]);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTextures[unit]);
        }
        GlStateManager._activeTexture(prevActiveTexture);
        GL13.glActiveTexture(prevActiveTexture);

        if (prevBlendEnabled) {
            GL11.glEnable(GL11.GL_BLEND);
        } else {
            GL11.glDisable(GL11.GL_BLEND);
        }
        GL14.glBlendFuncSeparate(prevBlendSrcRgb, prevBlendDstRgb, prevBlendSrcAlpha, prevBlendDstAlpha);
        GL20.glBlendEquationSeparate(prevBlendEqRgb, prevBlendEqAlpha);

        if (prevCullEnabled) {
            GL11.glEnable(GL11.GL_CULL_FACE);
        } else {
            GL11.glDisable(GL11.GL_CULL_FACE);
        }
        GL11.glCullFace(prevCullMode);
        GL11.glFrontFace(prevFrontFace);

        if (prevDepthTestEnabled) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
        } else {
            GL11.glDisable(GL11.GL_DEPTH_TEST);
        }
        GL11.glDepthMask(prevDepthWriteMask);
        GL11.glDepthFunc(prevDepthFunc);
    }
}
