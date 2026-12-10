package com.gmodmodels.client.emote;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Asynchronous low-resolution thumbnail decoder and persistent LRU GPU texture cache
 * for emote library and radial wheel icons.
 *
 * <p>Decodes and box-downscales large source PNG/JPG icons off the render thread to at most
 * {@value #MAX_THUMBNAIL_DIM}x{@value #MAX_THUMBNAIL_DIM} pixels so browsing large emote
 * packs stays responsive and uses minimal VRAM across menu opens.</p>
 */
public final class EmoteIconCache {
    private static final Logger LOGGER = LoggerFactory.getLogger(EmoteIconCache.class);

    public static final int MAX_THUMBNAIL_DIM = 32;
    public static final int MAX_CACHED_TEXTURES = 256;
    public static final int MAX_UPLOADS_PER_FRAME = 4;

    private static final int MAX_PENDING_LOADS = 48;
    private static final int MAX_READY_QUEUE = 64;

    private static final EmoteIconCache INSTANCE = new EmoteIconCache();

    public record IconTexture(ResourceLocation location, int width, int height) {
    }

    public record DecodedThumbnail(int width, int height, int[] abgrPixels) {
    }

    private record ReadyThumbnail(long generation, String iconPath, @Nullable DecodedThumbnail thumbnail) {
    }

    private final AtomicInteger nextTextureId = new AtomicInteger(1);
    private final AtomicLong generation = new AtomicLong(1L);
    private final AtomicInteger pendingCount = new AtomicInteger(0);
    private final ConcurrentHashMap<String, Long> inFlightGeneration = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<ReadyThumbnail> readyQueue = new ConcurrentLinkedQueue<>();

    private final ExecutorService loaderExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "GModModels-EmoteIconLoader");
        thread.setDaemon(true);
        return thread;
    });

    // Render-thread-only state
    private final LinkedHashMap<String, IconTexture> iconCache =
            new LinkedHashMap<>(MAX_CACHED_TEXTURES + 16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, IconTexture> eldest) {
                    if (size() > MAX_CACHED_TEXTURES) {
                        releaseTexture(eldest.getValue());
                        return true;
                    }
                    return false;
                }
            };
    private final Set<String> failedPaths = new HashSet<>();

    private EmoteIconCache() {
    }

    public static EmoteIconCache getInstance() {
        return INSTANCE;
    }

    /**
     * Decodes raw PNG/JPG image bytes and downscales them to fit within
     * {@code maxDim x maxDim} while preserving aspect ratio (without upscaling smaller icons).
     * Pure Java / AWT implementation safe to call from background threads and headless tests.
     */
    public static @Nullable DecodedThumbnail decodeThumbnail(byte @Nullable [] rawBytes, int maxDim) {
        if (rawBytes == null || rawBytes.length == 0 || maxDim <= 0) {
            return null;
        }

        BufferedImage source;
        try {
            source = ImageIO.read(new ByteArrayInputStream(rawBytes));
        } catch (IOException | RuntimeException ex) {
            return null;
        }
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
            return null;
        }

        try {
            int srcW = source.getWidth();
            int srcH = source.getHeight();

            int dstW;
            int dstH;
            if (srcW <= maxDim && srcH <= maxDim) {
                dstW = srcW;
                dstH = srcH;
            } else {
                double scale = (double) maxDim / Math.max(srcW, srcH);
                dstW = Math.max(1, (int) Math.round(srcW * scale));
                dstH = Math.max(1, (int) Math.round(srcH * scale));
            }

            BufferedImage current = source;
            BufferedImage intermediate = null;
            if (Math.max(srcW, srcH) > maxDim * 4) {
                int midW = Math.max(dstW * 2, 1);
                int midH = Math.max(dstH * 2, 1);
                intermediate = drawScaledArgb(current, midW, midH);
                current = intermediate;
            }

            BufferedImage scaled = drawScaledArgb(current, dstW, dstH);
            if (intermediate != null) {
                intermediate.flush();
            }

            int[] argb = ((DataBufferInt) scaled.getRaster().getDataBuffer()).getData();
            int pixelCount = dstW * dstH;
            int[] abgr = new int[pixelCount];
            for (int i = 0; i < pixelCount; i++) {
                int px = argb[i];
                int a = (px >>> 24) & 0xFF;
                int r = (px >>> 16) & 0xFF;
                int g = (px >>> 8) & 0xFF;
                int b = px & 0xFF;
                abgr[i] = (a << 24) | (b << 16) | (g << 8) | r;
            }
            scaled.flush();
            return new DecodedThumbnail(dstW, dstH, abgr);
        } catch (RuntimeException ex) {
            return null;
        } finally {
            source.flush();
        }
    }

    private static BufferedImage drawScaledArgb(BufferedImage src, int dstW, int dstH) {
        BufferedImage dst = new BufferedImage(dstW, dstH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2d = dst.createGraphics();
        try {
            g2d.setComposite(AlphaComposite.Src);
            g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED);
            g2d.drawImage(src, 0, 0, dstW, dstH, null);
        } finally {
            g2d.dispose();
        }
        return dst;
    }

    /**
     * Uploads up to {@code maxUploads} completed background thumbnails onto the GPU.
     * Must be called on the render thread once per frame.
     */
    public void pumpUploads(int maxUploads) {
        if (maxUploads <= 0 || readyQueue.isEmpty()) {
            return;
        }
        long currentGen = generation.get();
        int uploaded = 0;
        while (uploaded < maxUploads) {
            ReadyThumbnail ready = readyQueue.poll();
            if (ready == null) {
                break;
            }
            if (ready.generation() != currentGen) {
                continue;
            }
            String iconPath = ready.iconPath();
            if (iconCache.containsKey(iconPath) || failedPaths.contains(iconPath)) {
                continue;
            }
            DecodedThumbnail thumb = ready.thumbnail();
            if (thumb == null) {
                failedPaths.add(iconPath);
                continue;
            }

            if (uploadThumbnail(iconPath, thumb)) {
                uploaded++;
            } else {
                failedPaths.add(iconPath);
            }
        }
    }

    /**
     * Returns the cached GPU texture for {@code iconPath}, or {@code null} while scheduling an
     * asynchronous background load if not yet cached or failed. Must be called on the render thread.
     */
    public @Nullable IconTexture getOrRequest(@Nullable String iconPath) {
        if (iconPath == null || iconPath.isBlank()) {
            return null;
        }
        IconTexture cached = iconCache.get(iconPath);
        if (cached != null) {
            return cached;
        }
        if (failedPaths.contains(iconPath)) {
            return null;
        }

        if (pendingCount.get() >= MAX_PENDING_LOADS || readyQueue.size() >= MAX_READY_QUEUE) {
            return null;
        }
        long gen = generation.get();
        if (inFlightGeneration.putIfAbsent(iconPath, gen) != null) {
            return null;
        }

        pendingCount.incrementAndGet();
        try {
            loaderExecutor.execute(() -> {
                try {
                    if (generation.get() != gen) {
                        return;
                    }
                    byte[] raw = EmoteCatalog.getInstance().readAssetBytes(iconPath);
                    if (generation.get() != gen) {
                        return;
                    }
                    DecodedThumbnail thumb = decodeThumbnail(raw, MAX_THUMBNAIL_DIM);
                    if (generation.get() == gen) {
                        readyQueue.offer(new ReadyThumbnail(gen, iconPath, thumb));
                    }
                } catch (RuntimeException ex) {
                    LOGGER.debug("Failed decoding emote icon '{}': {}", iconPath, ex.getMessage());
                    if (generation.get() == gen) {
                        readyQueue.offer(new ReadyThumbnail(gen, iconPath, null));
                    }
                } finally {
                    inFlightGeneration.remove(iconPath, gen);
                    pendingCount.decrementAndGet();
                }
            });
        } catch (RuntimeException ex) {
            inFlightGeneration.remove(iconPath, gen);
            pendingCount.decrementAndGet();
        }
        return null;
    }

    /**
     * Discards pending async decodes and releases all cached GPU emote icon textures.
     * Safe to invoke from any thread; GPU release runs immediately if on the render thread
     * or is scheduled on {@link Minecraft#execute(Runnable)}.
     */
    public void invalidate() {
        long invalidatedGen = generation.incrementAndGet();
        inFlightGeneration.clear();
        readyQueue.clear();

        if (RenderSystem.isOnRenderThread()) {
            clearGpuCacheOnRenderThread();
        } else {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> {
                    if (generation.get() >= invalidatedGen) {
                        clearGpuCacheOnRenderThread();
                    }
                });
            }
        }
    }

    private void clearGpuCacheOnRenderThread() {
        if (!iconCache.isEmpty()) {
            for (IconTexture tex : iconCache.values()) {
                releaseTexture(tex);
            }
            iconCache.clear();
        }
        failedPaths.clear();
    }

    private boolean uploadThumbnail(String iconPath, DecodedThumbnail thumb) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return false;
        }
        TextureManager textureManager = mc.getTextureManager();
        if (textureManager == null) {
            return false;
        }

        int width = thumb.width();
        int height = thumb.height();
        int[] abgr = thumb.abgrPixels();
        NativeImage nativeImage = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        try {
            for (int y = 0; y < height; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    nativeImage.setPixelRGBA(x, y, abgr[rowOffset + x]);
                }
            }
            DynamicTexture dynamicTexture = new DynamicTexture(nativeImage);
            ResourceLocation loc = ResourceLocation.fromNamespaceAndPath(
                    GModModelsMod.MOD_ID,
                    "dynamic/emote_icon_" + nextTextureId.getAndIncrement()
            );
            textureManager.register(loc, dynamicTexture);
            dynamicTexture.setFilter(true, false);
            iconCache.put(iconPath, new IconTexture(loc, width, height));
            return true;
        } catch (RuntimeException ex) {
            LOGGER.debug("Failed uploading emote icon '{}': {}", iconPath, ex.getMessage());
            nativeImage.close();
            return false;
        }
    }

    private static void releaseTexture(@Nullable IconTexture tex) {
        if (tex == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            TextureManager mgr = mc.getTextureManager();
            if (mgr != null) {
                mgr.release(tex.location());
            }
        }
    }
}
