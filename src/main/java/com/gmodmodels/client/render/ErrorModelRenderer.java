package com.gmodmodels.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Procedural 3D red blocky {@code "ERROR"} placeholder mesh rendered when a referenced
 * {@code modelId} cannot be resolved and {@code missingModelFallback == ERROR_3D}.
 */
public final class ErrorModelRenderer {
    private static final float[] POSITIONS;
    private static final float[] NORMALS;

    private static final int COLOR_R = 232;
    private static final int COLOR_G = 28;
    private static final int COLOR_B = 28;
    private static final int COLOR_A = 255;

    static {
        List<Float> posList = new ArrayList<>();
        List<Float> normList = new ArrayList<>();
        buildErrorWordGeometry(posList, normList);

        POSITIONS = new float[posList.size()];
        for (int i = 0; i < posList.size(); i++) {
            POSITIONS[i] = posList.get(i);
        }
        NORMALS = new float[normList.size()];
        for (int i = 0; i < normList.size(); i++) {
            NORMALS[i] = normList.get(i);
        }
    }

    private ErrorModelRenderer() {
    }

    public static void render(
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            ResourceLocation whiteTexture,
            int packedLight,
            float scale
    ) {
        poseStack.pushPose();
        poseStack.scale(scale, scale, scale);

        RenderType renderType = RenderType.entitySolid(whiteTexture);
        VertexConsumer consumer = bufferSource.getBuffer(renderType);

        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Vector3f tmpNormal = new Vector3f();

        int vertexCount = POSITIONS.length / 3;
        for (int v = 0; v < vertexCount; v++) {
            int base = v * 3;
            pose.transformNormal(NORMALS[base], NORMALS[base + 1], NORMALS[base + 2], tmpNormal);
            consumer.addVertex(mat, POSITIONS[base], POSITIONS[base + 1], POSITIONS[base + 2])
                    .setColor(COLOR_R, COLOR_G, COLOR_B, COLOR_A)
                    .setUv(0.5f, 0.5f)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(packedLight)
                    .setNormal(tmpNormal.x, tmpNormal.y, tmpNormal.z);
        }

        poseStack.popPose();
    }

    private static void buildErrorWordGeometry(List<Float> pos, List<Float> norm) {
        // 5 letters ("E R R O R") on a 4x5 cell grid per letter, 1 cell gap between letters
        // Total width = 5*4 + 4*1 = 24 cells. Cell size = 0.06m -> ~1.44m wide, 0.30m tall.
        float cell = 0.06f;
        float halfDepth = 0.08f;
        float totalWidth = 24.0f * cell;
        float originX = -totalWidth * 0.5f;
        float originY = 0.90f;

        char[] letters = {'E', 'R', 'R', 'O', 'R'};
        for (int i = 0; i < letters.length; i++) {
            float lx = originX + i * 5.0f * cell;
            addLetter(pos, norm, letters[i], lx, originY, cell, halfDepth);
        }
    }

    private static void addLetter(
            List<Float> pos,
            List<Float> norm,
            char ch,
            float lx,
            float ly,
            float c,
            float halfDepth
    ) {
        switch (ch) {
            case 'E' -> {
                addBox(pos, norm, lx, ly, -halfDepth, lx + c, ly + 5 * c, halfDepth);
                addBox(pos, norm, lx + c, ly + 4 * c, -halfDepth, lx + 4 * c, ly + 5 * c, halfDepth);
                addBox(pos, norm, lx + c, ly + 2 * c, -halfDepth, lx + 3.4f * c, ly + 3 * c, halfDepth);
                addBox(pos, norm, lx + c, ly, -halfDepth, lx + 4 * c, ly + c, halfDepth);
            }
            case 'R' -> {
                addBox(pos, norm, lx, ly, -halfDepth, lx + c, ly + 5 * c, halfDepth);
                addBox(pos, norm, lx + c, ly + 4 * c, -halfDepth, lx + 3.5f * c, ly + 5 * c, halfDepth);
                addBox(pos, norm, lx + 3 * c, ly + 2.6f * c, -halfDepth, lx + 4 * c, ly + 4.4f * c, halfDepth);
                addBox(pos, norm, lx + c, ly + 2 * c, -halfDepth, lx + 3.5f * c, ly + 3 * c, halfDepth);
                // Diagonal-style stepped leg
                addBox(pos, norm, lx + 2 * c, ly + c, -halfDepth, lx + 3 * c, ly + 2 * c, halfDepth);
                addBox(pos, norm, lx + 2.8f * c, ly, -halfDepth, lx + 4 * c, ly + 1.2f * c, halfDepth);
            }
            case 'O' -> {
                addBox(pos, norm, lx, ly, -halfDepth, lx + c, ly + 5 * c, halfDepth);
                addBox(pos, norm, lx + 3 * c, ly, -halfDepth, lx + 4 * c, ly + 5 * c, halfDepth);
                addBox(pos, norm, lx + c, ly + 4 * c, -halfDepth, lx + 3 * c, ly + 5 * c, halfDepth);
                addBox(pos, norm, lx + c, ly, -halfDepth, lx + 3 * c, ly + c, halfDepth);
            }
            default -> {
            }
        }
    }

    private static void addBox(
            List<Float> pos,
            List<Float> norm,
            float x0, float y0, float z0,
            float x1, float y1, float z1
    ) {
        // +Z front
        addQuad(pos, norm, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0, 0, 1);
        // -Z back
        addQuad(pos, norm, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0, 0, -1);
        // +X right
        addQuad(pos, norm, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1, 0, 0);
        // -X left
        addQuad(pos, norm, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1, 0, 0);
        // +Y top
        addQuad(pos, norm, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0, 1, 0);
        // -Y bottom
        addQuad(pos, norm, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0, -1, 0);
    }

    private static void addQuad(
            List<Float> pos, List<Float> norm,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float nx, float ny, float nz
    ) {
        // RenderType.entitySolid uses VertexFormat.Mode.QUADS (4 CCW vertices per face)
        addVertex(pos, norm, x0, y0, z0, nx, ny, nz);
        addVertex(pos, norm, x1, y1, z1, nx, ny, nz);
        addVertex(pos, norm, x2, y2, z2, nx, ny, nz);
        addVertex(pos, norm, x3, y3, z3, nx, ny, nz);
    }

    private static void addVertex(
            List<Float> pos, List<Float> norm,
            float x, float y, float z,
            float nx, float ny, float nz
    ) {
        pos.add(x);
        pos.add(y);
        pos.add(z);
        norm.add(nx);
        norm.add(ny);
        norm.add(nz);
    }
}
