package com.gmodmodels.client.render;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.entity.GModNextbotEntity;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.source.model.SourceTextureData;
import com.gmodmodels.source.vtf.VtfParser;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Blaze3D/Iris-compatible cylindrical Y-axis 2D billboard renderer for {@link GModNextbotEntity}.
 *
 * <p>Uses only standard Minecraft {@link RenderType} pipelines ({@code entityCutoutNoCull} /
 * {@code entityTranslucent}) so Nextbots render cleanly in both vanilla Minecraft and Iris
 * shaderpacks without leaking OpenGL state. Every viewer independently sees the upright sprite
 * facing their active camera on the XZ plane.</p>
 */
public final class GModNextbotRenderer extends EntityRenderer<GModNextbotEntity> {
    private static final Logger LOGGER = LoggerFactory.getLogger(GModNextbotRenderer.class);
    private static final AtomicInteger NEXT_TEXTURE_ID = new AtomicInteger(1);

    private static final Map<String, ResourceLocation> TEXTURE_CACHE = new HashMap<>();
    private static final List<ResourceLocation> DYNAMIC_LOCATIONS = new ArrayList<>();
    private static @Nullable ResourceLocation missingCheckerLocation;

    public GModNextbotRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.45f;
    }

    @Override
    public boolean shouldRender(GModNextbotEntity entity, Frustum camera, double camX, double camY, double camZ) {
        return entity.shouldRender(camX, camY, camZ);
    }

    @Override
    protected float getShadowRadius(GModNextbotEntity entity) {
        return Mth.clamp(entity.getSpriteWidthBlocks() * 0.20f, 0.20f, 1.75f);
    }

    @Override
    public void render(
            GModNextbotEntity entity,
            float entityYaw,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight
    ) {
        NextbotDefinition def = NextbotCatalog.getInstance().findById(entity.getNextbotId());
        ResourceLocation texture = getOrLoadTexture(entity.getNextbotId(), def);

        Camera camera = this.entityRenderDispatcher.camera;
        double entX = Mth.lerp(partialTick, entity.xo, entity.getX());
        double entZ = Mth.lerp(partialTick, entity.zo, entity.getZ());
        float yawDeg = camera != null
                ? NextbotBillboardMath.computeYawDegrees(camera.getPosition().x, camera.getPosition().z, entX, entZ)
                : entity.getYRot();

        float width = Math.max(0.1f, entity.getSpriteWidthBlocks());
        float height = Math.max(0.1f, entity.getSpriteHeightBlocks());
        NextbotBillboardMath.BillboardQuad quad = NextbotBillboardMath.buildLocalQuad(width, height);

        poseStack.pushPose();
        poseStack.mulPose(Axis.YP.rotationDegrees(yawDeg));

        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Vector3f normal = new Vector3f();
        pose.transformNormal(0.0f, 0.0f, 1.0f, normal);

        boolean translucent = def != null && def.translucent() && !def.alphaTest();
        RenderType renderType = translucent
                ? RenderType.entityTranslucent(texture)
                : RenderType.entityCutoutNoCull(texture);
        VertexConsumer consumer = bufferSource.getBuffer(renderType);

        for (int i = 0; i < 4; i++) {
            consumer.addVertex(mat, quad.x()[i], quad.y()[i], quad.z()[i])
                    .setColor(255, 255, 255, 255)
                    .setUv(quad.u()[i], quad.v()[i])
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(packedLight)
                    .setNormal(normal.x, normal.y, normal.z);
        }

        poseStack.popPose();
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
    }

    @Override
    public ResourceLocation getTextureLocation(GModNextbotEntity entity) {
        NextbotDefinition def = NextbotCatalog.getInstance().findById(entity.getNextbotId());
        return getOrLoadTexture(entity.getNextbotId(), def);
    }

    /**
     * Releases all cached Nextbot dynamic textures. Safe to call from any thread (e.g. logout
     * or resource reload listener); GPU cleanup runs on the render thread.
     */
    public static void invalidateTextures() {
        if (RenderSystem.isOnRenderThread()) {
            clearCachesOnRenderThread();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(GModNextbotRenderer::clearCachesOnRenderThread);
        }
    }

    private static void clearCachesOnRenderThread() {
        Minecraft mc = Minecraft.getInstance();
        TextureManager texMgr = mc != null ? mc.getTextureManager() : null;
        if (texMgr != null) {
            for (ResourceLocation loc : DYNAMIC_LOCATIONS) {
                texMgr.release(loc);
            }
        }
        DYNAMIC_LOCATIONS.clear();
        TEXTURE_CACHE.clear();
        missingCheckerLocation = null;
    }

    private static ResourceLocation getOrLoadTexture(@Nullable String nextbotId, @Nullable NextbotDefinition def) {
        String safeId = nextbotId != null ? nextbotId.trim().toLowerCase(Locale.ROOT) : "";
        String cacheKey = safeId + "|"
                + (def != null ? def.baseTexturePath() + "|" + def.spawnIconPath() : "missing");

        ResourceLocation cached = TEXTURE_CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        ResourceLocation loaded = null;
        if (def != null) {
            if (def.baseTexturePath() != null && !def.baseTexturePath().isBlank()) {
                loaded = loadVtfTexture(safeId, def.baseTexturePath());
            }
            if (loaded == null && def.spawnIconPath() != null && !def.spawnIconPath().isBlank()) {
                loaded = loadIconTexture(safeId, def.spawnIconPath());
            }
        }
        if (loaded == null) {
            loaded = getOrCreateMissingChecker();
        }
        TEXTURE_CACHE.put(cacheKey, loaded);
        return loaded;
    }

    private static @Nullable ResourceLocation loadVtfTexture(String safeId, String vtfPath) {
        byte[] raw = NextbotCatalog.getInstance().readAssetBytes(vtfPath);
        if (raw == null || raw.length == 0) {
            return null;
        }
        SourceTextureData tex;
        try {
            tex = VtfParser.parse(vtfPath, raw);
        } catch (IOException | RuntimeException ex) {
            LOGGER.debug("Failed decoding Nextbot VTF '{}' for '{}': {}", vtfPath, safeId, ex.getMessage());
            return null;
        }
        if (tex == null || tex.width() <= 0 || tex.height() <= 0
                || tex.rgbaBytes().length < tex.width() * tex.height() * 4) {
            return null;
        }

        int width = tex.width();
        int height = tex.height();
        byte[] rgba = tex.rgbaBytes();
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int idx = (y * width + x) * 4;
                int r = rgba[idx] & 0xFF;
                int g = rgba[idx + 1] & 0xFF;
                int b = rgba[idx + 2] & 0xFF;
                int a = rgba[idx + 3] & 0xFF;
                image.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
            }
        }
        // Always clamp billboard edges so bilinear filtering never bleeds opposite sides of a cutout sprite.
        return registerDynamicTexture(image, "nextbot_vtf", true, true);
    }

    private static @Nullable ResourceLocation loadIconTexture(String safeId, String iconPath) {
        byte[] raw = NextbotCatalog.getInstance().readAssetBytes(iconPath);
        if (raw == null || raw.length == 0) {
            return null;
        }
        NativeImage image = null;
        try {
            image = NativeImage.read(new ByteArrayInputStream(raw));
        } catch (IOException | RuntimeException ignored) {
            // Non-PNG format (e.g. JPEG) — fall back to ImageIO
        }
        if (image == null) {
            try {
                BufferedImage buffered = ImageIO.read(new ByteArrayInputStream(raw));
                if (buffered == null || buffered.getWidth() <= 0 || buffered.getHeight() <= 0) {
                    return null;
                }
                int width = buffered.getWidth();
                int height = buffered.getHeight();
                image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int argb = buffered.getRGB(x, y);
                        int a = (argb >>> 24) & 0xFF;
                        int r = (argb >>> 16) & 0xFF;
                        int g = (argb >>> 8) & 0xFF;
                        int b = argb & 0xFF;
                        image.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
                    }
                }
                buffered.flush();
            } catch (IOException | RuntimeException ex) {
                LOGGER.debug("Failed decoding Nextbot icon '{}' for '{}': {}", iconPath, safeId, ex.getMessage());
                if (image != null) {
                    image.close();
                }
                return null;
            }
        }
        return registerDynamicTexture(image, "nextbot_icon", true, true);
    }

    private static ResourceLocation getOrCreateMissingChecker() {
        if (missingCheckerLocation != null) {
            return missingCheckerLocation;
        }
        int size = 16;
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, size, size, false);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean magenta = ((x / 4) + (y / 4)) % 2 == 0;
                int abgr = magenta ? 0xFFFF00FF : 0xFF000000;
                image.setPixelRGBA(x, y, abgr);
            }
        }
        missingCheckerLocation = registerDynamicTexture(image, "nextbot_missing", false, false);
        return missingCheckerLocation;
    }

    private static ResourceLocation registerDynamicTexture(
            NativeImage image,
            String prefix,
            boolean linearFilter,
            boolean clampEdges
    ) {
        Minecraft mc = Minecraft.getInstance();
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                GModModelsMod.MOD_ID,
                "dynamic/" + prefix + "_" + NEXT_TEXTURE_ID.getAndIncrement()
        );
        try {
            DynamicTexture dynamicTexture = new DynamicTexture(image);
            mc.getTextureManager().register(location, dynamicTexture);
            dynamicTexture.setFilter(linearFilter, false);

            if (clampEdges) {
                try (GlStateGuard ignored = new GlStateGuard()) {
                    GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                    int texId = dynamicTexture.getId();
                    GlStateManager._bindTexture(texId);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
                }
            }
            DYNAMIC_LOCATIONS.add(location);
            return location;
        } catch (RuntimeException ex) {
            image.close();
            throw ex;
        }
    }
}
