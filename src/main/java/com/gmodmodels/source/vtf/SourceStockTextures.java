package com.gmodmodels.source.vtf;

import com.gmodmodels.source.model.SourceTextureData;
import com.gmodmodels.source.vmt.VmtParser;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Provides reusable 1x1 procedural fallback {@link SourceTextureData} instances for standard
 * Source Engine utility textures that addons reference without bundling.
 */
public final class SourceStockTextures {
    public static final String TRANSPARENT_STOCK_NAME = "stock/transparent";
    private static final Map<String, SourceTextureData> STOCK_TEXTURES;

    static {
        Map<String, SourceTextureData> map = new HashMap<>();

        SourceTextureData solidWhite = solidPixel("stock/white", 255, 255, 255, 255);
        register(map, solidWhite,
                "materials/models/debug/debugwhite.vtf",
                "materials/debug/debugwhite.vtf",
                "materials/vgui/white.vtf",
                "materials/color/white.vtf",
                "materials/lights/white.vtf",
                "materials/lights/white001.vtf",
                "materials/models/shiny.vtf"
        );

        SourceTextureData solidBlack = solidPixel("stock/black", 0, 0, 0, 255);
        register(map, solidBlack,
                "materials/tools/toolsblack.vtf",
                "materials/vgui/black.vtf",
                "materials/black.vtf",
                "materials/debug/debugempty.vtf"
        );

        SourceTextureData flatNormal = solidPixel("stock/flat_normal", 128, 128, 255, 255);
        register(map, flatNormal,
                "materials/dev/flat_normal.vtf",
                "materials/models/effects/flat_normal.vtf",
                "materials/models/shared/flat_normal.vtf",
                "materials/null.vtf"
        );

        SourceTextureData neutralGray = solidPixel("stock/reflectivity_50", 128, 128, 128, 255);
        register(map, neutralGray,
                "materials/dev/reflectivity_50b.vtf",
                "materials/dev/reflectivity_50.vtf"
        );

        SourceTextureData transparent = solidPixel(TRANSPARENT_STOCK_NAME, 0, 0, 0, 0);
        register(map, transparent,
                "materials/tools/toolsnodraw.vtf",
                "materials/tools/toolsinvisible.vtf",
                "materials/engine/invisible.vtf",
                "materials/particle/warp1_warp.vtf",
                "materials/particle/warp2_warp.vtf",
                "materials/particle/warp3_warp.vtf",
                "materials/particle/warp4_warp.vtf",
                "materials/particle/warp5_warp.vtf",
                "materials/models/shadertest/predator.vtf",
                "materials/models/weapons/v_models/hands/nodraw.vtf"
        );

        STOCK_TEXTURES = Collections.unmodifiableMap(map);
    }

    private SourceStockTextures() {
    }

    public static boolean isTransparentStock(@Nullable SourceTextureData data) {
        return data != null && TRANSPARENT_STOCK_NAME.equals(data.name());
    }

    public static @Nullable SourceTextureData resolve(@Nullable String normalizedMaterialPath) {
        if (normalizedMaterialPath == null || normalizedMaterialPath.isBlank()) {
            return null;
        }
        String key = VmtParser.normalizeMaterialPath(normalizedMaterialPath, ".vtf");
        return STOCK_TEXTURES.get(key);
    }

    private static SourceTextureData solidPixel(String name, int r, int g, int b, int a) {
        return new SourceTextureData(
                name,
                1,
                1,
                new byte[]{(byte) r, (byte) g, (byte) b, (byte) a},
                false,
                false
        );
    }

    private static void register(Map<String, SourceTextureData> map, SourceTextureData tex, String... paths) {
        for (String path : paths) {
            map.put(path, tex);
        }
    }
}
