package com.gmodmodels.client.render;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;

/**
 * RAII guard that captures all OpenGL pixel unpack state and resets it to clean defaults
 * before {@code glTexImage2D} / {@code glTexSubImage2D} uploads, then restores the prior state.
 *
 * <p>Prevents driver crashes (e.g. Intel OpenGL ICD) when Blaze3D's {@code NativeImage._upload}
 * leaves {@code GL_UNPACK_SKIP_ROWS} or {@code GL_UNPACK_SKIP_PIXELS} non-zero.
 */
public final class PixelUnpackGuard implements AutoCloseable {
    private final int prevPixelUnpackBuffer;
    private final int prevAlignment;
    private final int prevRowLength;
    private final int prevSkipRows;
    private final int prevSkipPixels;
    private final int prevImageHeight;
    private final int prevSkipImages;
    private final int prevSwapBytes;
    private final int prevLsbFirst;

    private boolean closed;

    public PixelUnpackGuard(int alignment) {
        this.prevPixelUnpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        this.prevAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        this.prevRowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        this.prevSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        this.prevSkipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        this.prevImageHeight = GL11.glGetInteger(GL12.GL_UNPACK_IMAGE_HEIGHT);
        this.prevSkipImages = GL11.glGetInteger(GL12.GL_UNPACK_SKIP_IMAGES);
        this.prevSwapBytes = GL11.glGetInteger(GL11.GL_UNPACK_SWAP_BYTES);
        this.prevLsbFirst = GL11.glGetInteger(GL11.GL_UNPACK_LSB_FIRST);

        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SWAP_BYTES, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_LSB_FIRST, 0);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;

        GL11.glPixelStorei(GL11.GL_UNPACK_LSB_FIRST, prevLsbFirst);
        GL11.glPixelStorei(GL11.GL_UNPACK_SWAP_BYTES, prevSwapBytes);
        GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, prevSkipImages);
        GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, prevImageHeight);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, prevSkipRows);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, prevRowLength);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevAlignment);
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, prevPixelUnpackBuffer);
    }
}
