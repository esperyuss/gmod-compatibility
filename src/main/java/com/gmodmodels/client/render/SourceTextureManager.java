package com.gmodmodels.client.render;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceTextureData;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Caches GPU OpenGL 2D textures (for the GL33 {@code VertexLitGeneric} shader) and
 * Minecraft {@link DynamicTexture}/{@link ResourceLocation} handles (for the Blaze3D/Iris fallback),
 * alongside Source-standard fallback textures.
 */
public final class SourceTextureManager {
    private static final AtomicInteger NEXT_DYNAMIC_ID = new AtomicInteger(1);

    private final Map<SourceTextureData, Integer> glTextureCache = new IdentityHashMap<>();
    private final Map<SourceTextureData, Integer> glClampedTextureCache = new IdentityHashMap<>();
    private final Map<SourceTextureData, ResourceLocation> mcTextureCache = new IdentityHashMap<>();
    private final Map<SourceTextureData, ResourceLocation> mcOpaqueTextureCache = new IdentityHashMap<>();
    private final Map<SourceMaterial, ResourceLocation> mcEyeTextureCache = new IdentityHashMap<>();
    private final List<ResourceLocation> registeredDynamicLocations = new ArrayList<>();

    private int whiteGlId;
    private int flatNormalGlId;
    private int blackMaskGlId;
    private int missingCheckerGlId;

    private @Nullable ResourceLocation whiteMcLoc;
    private @Nullable ResourceLocation missingCheckerMcLoc;

    public int getOrUploadBaseTexture(@Nullable SourceTextureData data) {
        if (isInvalid(data)) {
            return getMissingCheckerGlId();
        }
        return getOrUploadGlTexture(data, true, false);
    }

    public int getOrUploadNormalTexture(@Nullable SourceTextureData data) {
        if (isInvalid(data)) {
            return getFlatNormalGlId();
        }
        return getOrUploadGlTexture(data, true, false);
    }

    public int getOrUploadMaskTexture(@Nullable SourceTextureData data) {
        if (isInvalid(data)) {
            return getBlackMaskGlId();
        }
        return getOrUploadGlTexture(data, true, false);
    }

    public int getOrUploadLightwarpTexture(@Nullable SourceTextureData data) {
        if (isInvalid(data)) {
            return getWhiteGlId();
        }
        return getOrUploadGlTexture(data, false, true);
    }

    public int getOrUploadIrisTexture(@Nullable SourceTextureData data) {
        if (isInvalid(data)) {
            return getMissingCheckerGlId();
        }
        return getOrUploadGlTexture(data, true, true);
    }

    public ResourceLocation getOrUploadMinecraftBaseTexture(@Nullable SourceTextureData data) {
        return getOrUploadMinecraftBaseTexture(data, false);
    }

    public ResourceLocation getOrUploadMinecraftBaseTexture(@Nullable SourceTextureData data, boolean forceOpaqueAlpha) {
        if (isInvalid(data)) {
            return getMissingCheckerMcLoc();
        }
        Map<SourceTextureData, ResourceLocation> cache = forceOpaqueAlpha ? mcOpaqueTextureCache : mcTextureCache;
        ResourceLocation cached = cache.get(data);
        if (cached != null) {
            return cached;
        }
        ResourceLocation loc = uploadDynamicTexture(data, forceOpaqueAlpha ? "tex_opaque" : "tex", forceOpaqueAlpha, false);
        cache.put(data, loc);
        return loc;
    }

    public ResourceLocation getOrUploadMinecraftEyeTexture(SourceMaterial mat) {
        ResourceLocation cached = mcEyeTextureCache.get(mat);
        if (cached != null) {
            return cached;
        }
        SourceTextureData iris = mat.irisTexture();
        if (isInvalid(iris)) {
            return getOrUploadMinecraftBaseTexture(mat.baseTexture(), true);
        }
        ResourceLocation loc;
        if (mat.isEyeRefractShader() || isInvalid(mat.baseTexture())) {
            loc = uploadDynamicTexture(iris, "eye_iris", true, true);
        } else {
            SourceTextureData composited = Blaze3DMeshUtil.compositeEyesTexture(mat.baseTexture(), iris);
            loc = uploadDynamicTexture(composited, "eye_comp", true, true);
        }
        mcEyeTextureCache.put(mat, loc);
        return loc;
    }

    public ResourceLocation getWhiteMcLocation() {
        if (whiteMcLoc == null) {
            SourceTextureData white = new SourceTextureData(
                    "fallback_white",
                    1,
                    1,
                    new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF},
                    true,
                    true
            );
            whiteMcLoc = uploadDynamicTexture(white, "fallback_white", true, true);
        }
        return whiteMcLoc;
    }

    public ResourceLocation getMissingCheckerMcLoc() {
        if (missingCheckerMcLoc == null) {
            missingCheckerMcLoc = uploadDynamicTexture(createMissingCheckerData(), "fallback_missing", true, false);
        }
        return missingCheckerMcLoc;
    }

    public int getWhiteGlId() {
        if (whiteGlId == 0) {
            whiteGlId = uploadRawRgba(
                    1, 1,
                    new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF},
                    true, true, false, false
            );
        }
        return whiteGlId;
    }

    public int getFlatNormalGlId() {
        if (flatNormalGlId == 0) {
            flatNormalGlId = uploadRawRgba(
                    1, 1,
                    new byte[]{(byte) 128, (byte) 128, (byte) 255, (byte) 255},
                    true, true, false, false
            );
        }
        return flatNormalGlId;
    }

    public int getBlackMaskGlId() {
        if (blackMaskGlId == 0) {
            blackMaskGlId = uploadRawRgba(
                    1, 1,
                    new byte[]{0, 0, 0, (byte) 255},
                    true, true, false, false
            );
        }
        return blackMaskGlId;
    }

    public int getMissingCheckerGlId() {
        if (missingCheckerGlId == 0) {
            SourceTextureData checker = createMissingCheckerData();
            missingCheckerGlId = uploadRawRgba(
                    checker.width(), checker.height(), checker.rgbaBytes(),
                    false, false, false, true
            );
        }
        return missingCheckerGlId;
    }

    public void invalidate() {
        for (int texId : glTextureCache.values()) {
            if (texId != 0) {
                GL11.glDeleteTextures(texId);
            }
        }
        glTextureCache.clear();
        for (int texId : glClampedTextureCache.values()) {
            if (texId != 0) {
                GL11.glDeleteTextures(texId);
            }
        }
        glClampedTextureCache.clear();

        deleteIfValid(whiteGlId);
        whiteGlId = 0;
        deleteIfValid(flatNormalGlId);
        flatNormalGlId = 0;
        deleteIfValid(blackMaskGlId);
        blackMaskGlId = 0;
        deleteIfValid(missingCheckerGlId);
        missingCheckerGlId = 0;

        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            TextureManager texMgr = mc.getTextureManager();
            for (ResourceLocation loc : registeredDynamicLocations) {
                texMgr.release(loc);
            }
        }
        registeredDynamicLocations.clear();
        mcTextureCache.clear();
        mcOpaqueTextureCache.clear();
        mcEyeTextureCache.clear();
        whiteMcLoc = null;
        missingCheckerMcLoc = null;
    }

    private int getOrUploadGlTexture(SourceTextureData data, boolean mipmap, boolean forceClamp) {
        Map<SourceTextureData, Integer> targetCache = forceClamp ? glClampedTextureCache : glTextureCache;
        Integer existing = targetCache.get(data);
        if (existing != null && existing != 0) {
            return existing;
        }
        boolean clampS = forceClamp || data.clampS();
        boolean clampT = forceClamp || data.clampT();
        int id = uploadRawRgba(data.width(), data.height(), data.rgbaBytes(), clampS, clampT, mipmap, false);
        targetCache.put(data, id);
        return id;
    }

    private int uploadRawRgba(
            int width,
            int height,
            byte[] rgbaBytes,
            boolean clampS,
            boolean clampT,
            boolean mipmap,
            boolean nearest
    ) {
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        int texId = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(texId);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);

        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, clampS ? GL12.GL_CLAMP_TO_EDGE : GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, clampT ? GL12.GL_CLAMP_TO_EDGE : GL11.GL_REPEAT);

        if (nearest) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        } else if (mipmap && width > 1 && height > 1) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        } else {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        }

        int expectedBytes = width * height * 4;
        ByteBuffer buf = MemoryUtil.memAlloc(expectedBytes);
        try (PixelUnpackGuard ignored = new PixelUnpackGuard(1)) {
            buf.put(rgbaBytes, 0, Math.min(rgbaBytes.length, expectedBytes));
            while (buf.hasRemaining()) {
                buf.put((byte) 0xFF);
            }
            buf.flip();
            GL11.glTexImage2D(
                    GL11.GL_TEXTURE_2D,
                    0,
                    GL11.GL_RGBA8,
                    width,
                    height,
                    0,
                    GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE,
                    buf
            );
        } finally {
            MemoryUtil.memFree(buf);
        }

        if (mipmap && !nearest && width > 1 && height > 1) {
            GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        }

        GlStateManager._bindTexture(prevTex);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GlStateManager._activeTexture(prevActive);
        GL13.glActiveTexture(prevActive);

        return texId;
    }

    private ResourceLocation uploadDynamicTexture(
            SourceTextureData data,
            String prefix,
            boolean forceOpaqueAlpha,
            boolean forceClamp
    ) {
        int width = data.width();
        int height = data.height();
        byte[] rgba = data.rgbaBytes();

        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int idx = (y * width + x) * 4;
                int r = rgba[idx] & 0xFF;
                int g = rgba[idx + 1] & 0xFF;
                int b = rgba[idx + 2] & 0xFF;
                int a = forceOpaqueAlpha ? 255 : (rgba[idx + 3] & 0xFF);
                int abgr = (a << 24) | (b << 16) | (g << 8) | r;
                image.setPixelRGBA(x, y, abgr);
            }
        }

        DynamicTexture dynamicTexture = new DynamicTexture(image);
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                GModModelsMod.MOD_ID,
                "dynamic/" + prefix + "_" + NEXT_DYNAMIC_ID.getAndIncrement()
        );
        Minecraft.getInstance().getTextureManager().register(location, dynamicTexture);
        dynamicTexture.setFilter(true, false);

        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        int texId = dynamicTexture.getId();
        GlStateManager._bindTexture(texId);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
        boolean clampS = forceClamp || data.clampS();
        boolean clampT = forceClamp || data.clampT();
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, clampS ? GL12.GL_CLAMP_TO_EDGE : GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, clampT ? GL12.GL_CLAMP_TO_EDGE : GL11.GL_REPEAT);

        GlStateManager._bindTexture(prevTex);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GlStateManager._activeTexture(prevActive);
        GL13.glActiveTexture(prevActive);

        registeredDynamicLocations.add(location);
        return location;
    }

    private static boolean isInvalid(@Nullable SourceTextureData data) {
        return data == null
                || data.width() <= 0
                || data.height() <= 0
                || data.rgbaBytes().length < data.width() * data.height() * 4;
    }

    private static void deleteIfValid(int texId) {
        if (texId != 0) {
            GL11.glDeleteTextures(texId);
        }
    }

    private static SourceTextureData createMissingCheckerData() {
        int size = 16;
        byte[] rgba = new byte[size * size * 4];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean magenta = ((x / 4) + (y / 4)) % 2 == 0;
                int idx = (y * size + x) * 4;
                rgba[idx] = magenta ? (byte) 0xFF : 0x00;
                rgba[idx + 1] = 0x00;
                rgba[idx + 2] = magenta ? (byte) 0xFF : 0x00;
                rgba[idx + 3] = (byte) 0xFF;
            }
        }
        return new SourceTextureData("missing_checkerboard", size, size, rgba, false, false);
    }
}
