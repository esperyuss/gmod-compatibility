package com.gmodmodels.source;

import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceTextureData;
import com.gmodmodels.source.vmt.VmtParser;
import com.gmodmodels.source.vtf.SourceStockTextures;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VmtParserTest {
    @Test
    void parsesVertexLitGenericAndPlayerColorProxy() {
        String vmt = """
                // Comment line
                "VertexLitGeneric"
                {
                    "$basetexture" "models/alyx/alyx_sheet"
                    "$bumpmap" "models/alyx/alyx_normal"
                    "$phongexponenttexture" "models/alyx/alyx_exp"
                    "$lightwarptexture" "models/alyx/lightwarp"
                    "$selfillummask" "models/alyx/glow_mask"
                    "$halflambert" 1
                    "$phong" "1"
                    "$phongexponent" "18.5"
                    "$phongboost" "2.25"
                    "$phongfresnelranges" "[0.1 0.6 1.0]"
                    "$phongalbedotint" "1"
                    "$phongtint" "{255 128 0}"
                    "$basemapalphaphongmask" "1"
                    "$rimlight" "1"
                    "$rimlightexponent" "6.0"
                    "$rimlightboost" "1.5"
                    "$rimmask" "1"
                    "$selfillum" "1"
                    "$selfillumtint" "[0.5 0.8 1.0]"
                    "$alphatest" "1"
                    "$alphatestreference" "0.35"
                    "$nocull" "1"
                    "$blendtintbybasealpha" "1"
                    "$alpha" "0.9"
                    "Proxies"
                    {
                        "PlayerColor"
                        {
                            "resultVar" "$color2"
                        }
                    }
                }
                """;

        SourceMaterial mat = VmtParser.parseMaterial(
                "alyx_sheet",
                vmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{1, 2, 3, 4}, false, false)
        );

        assertEquals("VertexLitGeneric", mat.shaderName());
        assertNotNull(mat.baseTexture());
        assertEquals("models/alyx/alyx_sheet", mat.baseTexture().name());
        assertNotNull(mat.bumpMap());
        assertNotNull(mat.phongExponentTexture());
        assertNotNull(mat.lightwarpTexture());
        assertNotNull(mat.selfIllumMask());
        assertTrue(mat.halfLambert());
        assertTrue(mat.phong());
        assertEquals(18.5f, mat.phongExponent(), 1e-5f);
        assertEquals(2.25f, mat.phongBoost(), 1e-5f);
        assertEquals(0.1f, mat.phongFresnelRanges().x, 1e-5f);
        assertEquals(0.6f, mat.phongFresnelRanges().y, 1e-5f);
        assertEquals(1.0f, mat.phongFresnelRanges().z, 1e-5f);
        assertTrue(mat.phongAlbedoTint());
        assertEquals(1.0f, mat.phongTint().x, 1e-3f);
        assertEquals(128.0f / 255.0f, mat.phongTint().y, 1e-3f);
        assertTrue(mat.baseMapAlphaPhongMask());
        assertTrue(mat.rimLight());
        assertEquals(6.0f, mat.rimExponent(), 1e-5f);
        assertEquals(1.5f, mat.rimBoost(), 1e-5f);
        assertTrue(mat.rimMask());
        assertTrue(mat.selfIllum());
        assertEquals(0.8f, mat.selfIllumTint().y, 1e-5f);
        assertTrue(mat.alphaTest());
        assertEquals(0.35f, mat.alphaTestRef(), 1e-5f);
        assertTrue(mat.nocull());
        assertTrue(mat.blendTintByBaseAlpha());
        assertTrue(mat.hasPlayerColorProxy());
        assertEquals(0.9f, mat.alpha(), 1e-5f);
    }

    @Test
    void resolvesPatchIncludeInsertAndReplace() {
        Map<String, String> repo = Map.of(
                "materials/models/base.vmt", """
                        "VertexLitGeneric"
                        {
                            "$basetexture" "models/base_tex"
                            "$phong" "1"
                            "$phongboost" "1.0"
                        }
                        """
        );

        String patchVmt = """
                "Patch"
                {
                    "include" "materials/models/base.vmt"
                    "insert"
                    {
                        "$translucent" "1"
                    }
                    "replace"
                    {
                        "$phongboost" "3.5"
                    }
                }
                """;

        SourceMaterial mat = VmtParser.parseMaterial(
                "patched",
                patchVmt,
                p -> repo.get(p.replace('\\', '/').toLowerCase()),
                path -> new SourceTextureData(path, 1, 1, new byte[]{0, 0, 0, -1}, false, false)
        );

        assertEquals("VertexLitGeneric", mat.shaderName());
        assertNotNull(mat.baseTexture());
        assertEquals("models/base_tex", mat.baseTexture().name());
        assertTrue(mat.phong());
        assertEquals(3.5f, mat.phongBoost(), 1e-5f);
        assertTrue(mat.translucent());
    }

    @Test
    void parsesEyeRefractUnlitBomUnquotedVectorCustomProxyDx9AndStockTextures() {
        // 1. EyeRefract ($iris fallback)
        String eyeVmt = """
                "EyeRefract"
                {
                    "$iris" "models/char/eye_iris"
                }
                """;
        SourceMaterial eyeMat = VmtParser.parseMaterial(
                "eye",
                eyeVmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{1, 1, 1, -1}, false, false)
        );
        assertFalse(eyeMat.isUnlit());
        assertNotNull(eyeMat.baseTexture());
        assertEquals("models/char/eye_iris", eyeMat.baseTexture().name());

        // 2. UnlitGeneric with UTF-8 BOM, unquoted [0.5 0.25 1.0], and custom PictogramPlayerDark proxy
        String unlitVmt = "\uFEFF\"UnlitGeneric\"\n"
                + "{\n"
                + "    \"$basetexture\" \"./models/pictogram/body.tga\"\n"
                + "    $color2 [0.5 0.25 1.0]\n"
                + "    \"Proxies\"\n"
                + "    {\n"
                + "        \"PictogramPlayerDark\"\n"
                + "        {\n"
                + "            \"resultVar\" \"$color2\"\n"
                + "        }\n"
                + "    }\n"
                + "}\n";
        SourceMaterial unlitMat = VmtParser.parseMaterial(
                "body_player",
                unlitVmt,
                null,
                path -> new SourceTextureData(VmtParser.normalizeMaterialPath(path, ".vtf"), 1, 1, new byte[]{-1, -1, -1, -1}, false, false)
        );
        assertTrue(unlitMat.isUnlit());
        assertTrue(unlitMat.hasPlayerColorProxy());
        assertEquals(0.5f, unlitMat.color2().x, 1e-5f);
        assertEquals(0.25f, unlitMat.color2().y, 1e-5f);
        assertEquals(1.0f, unlitMat.color2().z, 1e-5f);
        assertNotNull(unlitMat.baseTexture());
        assertEquals("materials/models/pictogram/body.vtf", unlitMat.baseTexture().name());

        // 3. Path normalization (.tga -> .vtf, .vtf -> .vmt, leading ./)
        assertEquals("materials/models/foo/bar.vtf", VmtParser.normalizeMaterialPath("./models/foo/bar.tga", ".vtf"));
        assertEquals("materials/models/foo/bar.vmt", VmtParser.normalizeMaterialPath("./models/foo/bar.vtf", ".vmt"));

        // 4. DX9 sub-block fallback
        String dx9Vmt = """
                "VertexLitGeneric"
                {
                    "VertexLitGeneric_DX9"
                    {
                        "$basetexture" "models/dx9/diffuse"
                        "$phong" "1"
                    }
                }
                """;
        SourceMaterial dx9Mat = VmtParser.parseMaterial(
                "dx9_mat",
                dx9Vmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{1, 2, 3, -1}, false, false)
        );
        assertNotNull(dx9Mat.baseTexture());
        assertEquals("models/dx9/diffuse", dx9Mat.baseTexture().name());
        assertTrue(dx9Mat.phong());

        // 5. SourceStockTextures
        SourceTextureData debugWhite = SourceStockTextures.resolve("materials/models/debug/debugwhite.vtf");
        assertNotNull(debugWhite);
        assertEquals(1, debugWhite.width());
        assertEquals(1, debugWhite.height());
        assertArrayEquals(new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255}, debugWhite.rgbaBytes());
    }

    @Test
    void duplicateShaderKeysKeepFirstOccurrenceLikeSourceKeyValues() {
        String vmtWithDuplicateBaseTexture = """
                "VertexlitGeneric"
                {
                 "$basetexture" "models/peturbed_cat/kitty/Canny"
                 "$basetexture" "models/peturbed_cat/kitty/normal"
                 "$phong" "1"
                }
                """;

        SourceMaterial mat = VmtParser.parseMaterial(
                "texture",
                vmtWithDuplicateBaseTexture,
                null,
                path -> new SourceTextureData(
                        VmtParser.normalizeMaterialPath(path, ".vtf"),
                        1,
                        1,
                        new byte[]{-1, -1, -1, -1},
                        false,
                        false
                )
        );

        assertNotNull(mat.baseTexture());
        assertEquals("materials/models/peturbed_cat/kitty/canny.vtf", mat.baseTexture().name());
        assertTrue(mat.phong());
    }

    @Test
    void parsesRefractNoDrawAlphaZeroAndTransparentStockAsInvisible() {
        // 1. Pure HL2 Refract shader (particle/warp1_warp.vmt: normal/dudv distortion, no $basetexture)
        String refractWarpVmt = """
                "Refract"
                {
                    "<dx90"
                    {
                        "$fallbackmaterial" "particle\\warp1_dx8"
                    }
                    "$normalmap" "particle/warp1_normal"
                    "$dudvmap" "particle/warp1_dudv"
                    "$refractamount" "-.03"
                    "$vertexalpha" "1"
                    "$vertexcolor" "1"
                    "$translucent" "1"
                }
                """;
        SourceMaterial warpMat = VmtParser.parseMaterial(
                "materials/particle/warp1_warp.vmt",
                refractWarpVmt,
                null,
                path -> path.contains("warp1_normal") || path.contains("warp1_dudv")
                        ? new SourceTextureData(path, 1, 1, new byte[]{(byte) 128, (byte) 128, -1, -1}, false, false)
                        : null
        );
        assertTrue(warpMat.noDraw(), "Pure distortion Refract without $basetexture/$refracttinttexture must be marked noDraw");
        assertTrue(warpMat.isInvisible());

        // 2. Refract with $refracttinttexture remains visible and translucent
        String tintedRefractVmt = """
                "Refract"
                {
                    "$refracttinttexture" "models/glass/tint"
                    "$refracttint" "{128 255 200}"
                }
                """;
        SourceMaterial tintedMat = VmtParser.parseMaterial(
                "tinted_refract",
                tintedRefractVmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{-1, -1, -1, -1}, false, false)
        );
        assertFalse(tintedMat.noDraw());
        assertFalse(tintedMat.isInvisible());
        assertTrue(tintedMat.translucent());
        assertNotNull(tintedMat.baseTexture());
        assertEquals("models/glass/tint", tintedMat.baseTexture().name());
        assertEquals(128.0f / 255.0f, tintedMat.color2().x, 1e-3f);

        // 3. EyeRefract must NEVER match Refract invisible rule
        String eyeVmt = """
                "EyeRefract"
                {
                    "$iris" "models/char/eye"
                }
                """;
        SourceMaterial eyeMat = VmtParser.parseMaterial("eye", eyeVmt, null, path -> null);
        assertFalse(eyeMat.noDraw());
        assertFalse(eyeMat.isInvisible());

        // 4. Explicit $no_draw, $nodraw, $alpha 0, and stock/transparent paths
        SourceMaterial noDrawMat = VmtParser.parseMaterial("nodraw1", "\"VertexLitGeneric\" { \"$no_draw\" 1 }", null, null);
        assertTrue(noDrawMat.noDraw());
        assertTrue(noDrawMat.isInvisible());

        SourceMaterial nodrawMat2 = VmtParser.parseMaterial("nodraw2", "\"VertexLitGeneric\" { \"$nodraw\" 1 }", null, null);
        assertTrue(nodrawMat2.noDraw());
        assertTrue(nodrawMat2.isInvisible());

        SourceMaterial zeroAlphaMat = VmtParser.parseMaterial(
                "zero_alpha",
                "\"VertexLitGeneric\" { \"$basetexture\" \"models/foo/bar\" \"$alpha\" \"0\" }",
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{-1, -1, -1, -1}, false, false)
        );
        assertTrue(zeroAlphaMat.noDraw());
        assertTrue(zeroAlphaMat.isInvisible());

        SourceMaterial stockWarpMat = VmtParser.parseMaterial(
                "stock_warp",
                "\"VertexLitGeneric\" { \"$basetexture\" \"particle/warp1_warp\" }",
                null,
                SourceStockTextures::resolve
        );
        assertTrue(stockWarpMat.noDraw());
        assertTrue(stockWarpMat.isInvisible());

        // 5. Genuine missing non-stock texture must still show missing-texture checkerboard (not invisible)
        SourceMaterial missingTexMat = VmtParser.parseMaterial(
                "missing",
                "\"VertexLitGeneric\" { \"$basetexture\" \"models/missing/tex\" }",
                null,
                path -> null
        );
        assertFalse(missingTexMat.noDraw());
        assertFalse(missingTexMat.isInvisible());
    }

    @Test
    void parsesEyesAndEyeRefractWithSeparateIrisTexture() {
        String eyesVmt = """
                "Eyes"
                {
                    "$basetexture" "models/sonic_redux/shared/eye"
                    "$iris" "models/sonic_redux/shared/green_pupil"
                    "$halflambert" "1"
                }
                """;
        SourceMaterial eyesMat = VmtParser.parseMaterial(
                "sonic_eye_l",
                eyesVmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{-1, -1, -1, -1}, false, false)
        );
        assertTrue(eyesMat.isEyesShader());
        assertFalse(eyesMat.isEyeRefractShader());
        assertTrue(eyesMat.isEyeShader());
        assertNotNull(eyesMat.baseTexture());
        assertNotNull(eyesMat.irisTexture());
        assertEquals("models/sonic_redux/shared/eye", eyesMat.baseTexture().name());
        assertEquals("models/sonic_redux/shared/green_pupil", eyesMat.irisTexture().name());

        String eyesIrisOnlyVmt = """
                "Eyes"
                {
                    "$iris" "models/custom/iris_only"
                }
                """;
        SourceMaterial irisOnlyMat = VmtParser.parseMaterial(
                "iris_only",
                eyesIrisOnlyVmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{-1, -1, -1, -1}, false, false)
        );
        assertTrue(irisOnlyMat.isEyesShader());
        assertNull(irisOnlyMat.baseTexture());
        assertNotNull(irisOnlyMat.irisTexture());
        assertEquals("models/custom/iris_only", irisOnlyMat.irisTexture().name());

        String eyeRefractVmt = """
                "EyeRefract"
                {
                    "$Iris" "models/MadagascarPenguins/eye"
                    "$halflambert" "1"
                }
                """;
        SourceMaterial eyeRefractMat = VmtParser.parseMaterial(
                "eyeball_l",
                eyeRefractVmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{-1, -1, -1, 3}, true, true)
        );
        assertFalse(eyeRefractMat.isEyesShader());
        assertTrue(eyeRefractMat.isEyeRefractShader());
        assertTrue(eyeRefractMat.isEyeShader());
        assertNotNull(eyeRefractMat.baseTexture());
        assertNotNull(eyeRefractMat.irisTexture());
        assertSame(eyeRefractMat.baseTexture(), eyeRefractMat.irisTexture());

        String eyesDx9Vmt = """
                "Eyes"
                {
                    "$basetexture" "models/char/sclera"
                    "Eyes_DX9"
                    {
                        "$iris" "models/char/iris_dx9"
                    }
                }
                """;
        SourceMaterial eyesDx9Mat = VmtParser.parseMaterial(
                "eyes_dx9",
                eyesDx9Vmt,
                null,
                path -> new SourceTextureData(path, 1, 1, new byte[]{-1, -1, -1, -1}, false, false)
        );
        assertNotNull(eyesDx9Mat.baseTexture());
        assertNotNull(eyesDx9Mat.irisTexture());
        assertEquals("models/char/iris_dx9", eyesDx9Mat.irisTexture().name());
    }
}
