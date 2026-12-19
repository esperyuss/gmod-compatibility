package com.gmodmodels.animation;

import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** World bind-pose extents in blocks, used for item fitting and the vanilla hand transform. */
public record WeaponModelBounds(float cx, float cy, float cz, float maxExtent) {
    private static final Map<LoadedSourceModel, WeaponModelBounds> BOUNDS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    public Matrix4f inHand(boolean rightHand, float scale) {
        Matrix4f result = new Matrix4f().scaling(rightHand ? 1.0f : -1.0f, 1.0f, 1.0f)
                .rotateY((float) (Math.PI / 2.0));
        float scaledExtent = maxExtent * scale;
        if (scaledExtent > 2.2f) {
            scale = 2.2f / maxExtent;
        } else if (scaledExtent < 0.25f) {
            scale = 0.25f / maxExtent;
        }
        result.scale(scale);
        // Keep authored grips, recenter props whose origin is far outside their mesh.
        if (Math.sqrt(cx * cx + cy * cy + cz * cz) > maxExtent * 0.85f) {
            result.translate(-cx, -cy, -cz);
        }
        return result;
    }

    public static WeaponModelBounds of(LoadedSourceModel model, ModelPoseResult pose) {
        WeaponModelBounds cached = BOUNDS_CACHE.get(model);
        if (cached != null) {
            return cached;
        }
        WeaponModelBounds computed = computeBounds(model, pose);
        BOUNDS_CACHE.put(model, computed);
        return computed;
    }

    private static WeaponModelBounds computeBounds(LoadedSourceModel model, ModelPoseResult pose) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;

        Matrix4f[] skin = pose.skinningMatrices();
        List<SourceMesh> activeMeshes = model.collectActiveMeshes(Map.of());
        List<SourceMaterial> materials = model.materials();
        List<SourceMesh> visibleMeshes = new ArrayList<>(activeMeshes.size());
        for (SourceMesh mesh : activeMeshes) {
            int matIdx = model.resolveMaterialIndex(0, mesh.materialIndex());
            if (matIdx >= 0 && matIdx < materials.size() && materials.get(matIdx).isInvisible()) {
                continue;
            }
            visibleMeshes.add(mesh);
        }
        List<SourceMesh> meshes = !visibleMeshes.isEmpty() ? visibleMeshes : activeMeshes;
        boolean anyVertex = false;

        for (SourceMesh mesh : meshes) {
            int vertCount = mesh.vertexCount();
            float[] pos = mesh.positions();
            int[] boneIds = mesh.boneIds();
            float[] weights = mesh.boneWeights();

            for (int v = 0; v < vertCount; v++) {
                int p3 = v * 3;
                if (p3 + 2 >= pos.length) {
                    break;
                }
                float px = pos[p3];
                float py = pos[p3 + 1];
                float pz = pos[p3 + 2];

                float sx = 0.0f;
                float sy = 0.0f;
                float sz = 0.0f;
                float totalW = 0.0f;
                int b4 = v * 4;
                if (skin.length > 0 && b4 + 3 < boneIds.length && b4 + 3 < weights.length) {
                    for (int k = 0; k < 4; k++) {
                        float w = Math.max(0.0f, weights[b4 + k]);
                        int id = boneIds[b4 + k];
                        if (w > 0.0f && id >= 0 && id < skin.length && skin[id] != null) {
                            totalW += w;
                        }
                    }
                    if (totalW > 1.0e-5f) {
                        float invW = 1.0f / totalW;
                        for (int k = 0; k < 4; k++) {
                            float w = Math.max(0.0f, weights[b4 + k]);
                            int id = boneIds[b4 + k];
                            if (w > 0.0f && id >= 0 && id < skin.length && skin[id] != null) {
                                Matrix4f m = skin[id];
                                float nw = w * invW;
                                sx += (m.m00() * px + m.m10() * py + m.m20() * pz + m.m30()) * nw;
                                sy += (m.m01() * px + m.m11() * py + m.m21() * pz + m.m31()) * nw;
                                sz += (m.m02() * px + m.m12() * py + m.m22() * pz + m.m32()) * nw;
                            }
                        }
                    }
                }
                if (totalW <= 1.0e-5f) {
                    sx = px * WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
                    sy = pz * WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
                    sz = -py * WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
                }
                if (!Float.isFinite(sx) || !Float.isFinite(sy) || !Float.isFinite(sz)) {
                    continue;
                }
                minX = Math.min(minX, sx);
                minY = Math.min(minY, sy);
                minZ = Math.min(minZ, sz);
                maxX = Math.max(maxX, sx);
                maxY = Math.max(maxY, sy);
                maxZ = Math.max(maxZ, sz);
                anyVertex = true;
            }
        }

        if (!anyVertex) {
            return new WeaponModelBounds(0.0f, 0.0f, 0.0f, 1.0f);
        }

        float cx = (minX + maxX) * 0.5f;
        float cy = (minY + maxY) * 0.5f;
        float cz = (minZ + maxZ) * 0.5f;
        float extent = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        if (!Float.isFinite(extent) || extent < 0.05f) {
            extent = 0.5f;
        }
        return new WeaponModelBounds(cx, cy, cz, extent);
    }
}
