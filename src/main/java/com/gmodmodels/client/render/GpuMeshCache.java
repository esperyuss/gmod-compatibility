package com.gmodmodels.client.render;

import com.gmodmodels.source.model.SourceFlex;
import com.gmodmodels.source.model.SourceFlexVertAnim;
import com.gmodmodels.source.model.SourceMesh;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Caches GPU VAOs, VBOs, and EBOs per {@link SourceMesh}, performing dynamic
 * position/normal VBO updates only when facial flex morphs are active.
 */
public final class GpuMeshCache {
    private static final float FLEX_EPSILON = 1e-4f;

    private final Map<SourceMesh, GpuMesh> cache = new IdentityHashMap<>();
    private float[] scratchPositions = new float[0];
    private float[] scratchNormals = new float[0];
    private FloatBuffer scratchFloatBuf = MemoryUtil.memAllocFloat(1024);

    public void draw(SourceMesh mesh, Map<String, Float> resolvedFlexWeights) {
        if (mesh == null || mesh.vertexCount() == 0 || mesh.indices().length == 0) {
            return;
        }
        GpuMesh gpu = getOrCreate(mesh);
        updateFlexMorphsIfNeeded(mesh, gpu, resolvedFlexWeights);

        GL30.glBindVertexArray(gpu.vao);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, gpu.ebo);
        GL11.glDrawElements(GL11.GL_TRIANGLES, gpu.indexCount, GL11.GL_UNSIGNED_INT, 0L);
        GL30.glBindVertexArray(0);
    }

    public void drawArmSubset(
            SourceMesh mesh,
            Map<String, Float> resolvedFlexWeights,
            BitSet armBoneIndices,
            boolean rightArm
    ) {
        if (mesh == null || mesh.vertexCount() == 0 || mesh.indices().length == 0 || armBoneIndices.isEmpty()) {
            return;
        }
        GpuMesh gpu = getOrCreate(mesh);
        int subsetCount = ensureArmSubsetEbo(mesh, gpu, armBoneIndices, rightArm);
        if (subsetCount <= 0) {
            return;
        }

        updateFlexMorphsIfNeeded(mesh, gpu, resolvedFlexWeights);

        int targetEbo = rightArm ? gpu.rightArmEbo : gpu.leftArmEbo;
        GL30.glBindVertexArray(gpu.vao);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, targetEbo);
        GL11.glDrawElements(GL11.GL_TRIANGLES, subsetCount, GL11.GL_UNSIGNED_INT, 0L);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, gpu.ebo);
        GL30.glBindVertexArray(0);
    }

    public void drawExcludingBones(
            SourceMesh mesh,
            Map<String, Float> resolvedFlexWeights,
            BitSet excludedBones
    ) {
        if (mesh == null || mesh.vertexCount() == 0 || mesh.indices().length == 0) {
            return;
        }
        if (excludedBones == null || excludedBones.isEmpty()) {
            draw(mesh, resolvedFlexWeights);
            return;
        }
        GpuMesh gpu = getOrCreate(mesh);
        int subsetCount = ensureExcludedArmSubsetEbo(mesh, gpu, excludedBones);
        if (subsetCount <= 0) {
            return;
        }

        updateFlexMorphsIfNeeded(mesh, gpu, resolvedFlexWeights);

        GL30.glBindVertexArray(gpu.vao);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, gpu.excludedArmEbo);
        GL11.glDrawElements(GL11.GL_TRIANGLES, subsetCount, GL11.GL_UNSIGNED_INT, 0L);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, gpu.ebo);
        GL30.glBindVertexArray(0);
    }

    public void invalidate() {
        for (GpuMesh gpu : cache.values()) {
            gpu.dispose();
        }
        cache.clear();
    }

    public void freeNativeBuffers() {
        invalidate();
        if (scratchFloatBuf != null) {
            MemoryUtil.memFree(scratchFloatBuf);
            scratchFloatBuf = null;
        }
    }

    private GpuMesh getOrCreate(SourceMesh mesh) {
        GpuMesh existing = cache.get(mesh);
        if (existing != null) {
            return existing;
        }

        int vertCount = mesh.vertexCount();
        boolean hasFlexes = !mesh.flexes().isEmpty();
        int dynamicUsage = hasFlexes ? GL15.GL_DYNAMIC_DRAW : GL15.GL_STATIC_DRAW;

        int vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);

        int posVbo = createFloatVbo(0, 3, padFloats(mesh.positions(), vertCount * 3), dynamicUsage);
        int normalVbo = createFloatVbo(1, 3, padFloats(mesh.normals(), vertCount * 3), dynamicUsage);
        int tangentVbo = createFloatVbo(2, 4, padTangents(mesh.tangents(), vertCount), GL15.GL_STATIC_DRAW);
        int uvVbo = createFloatVbo(3, 2, padFloats(mesh.uvs(), vertCount * 2), GL15.GL_STATIC_DRAW);
        int boneIdVbo = createIntVbo(4, 4, padInts(mesh.boneIds(), vertCount * 4));
        int boneWeightVbo = createFloatVbo(5, 4, padFloats(mesh.boneWeights(), vertCount * 4), GL15.GL_STATIC_DRAW);

        int ebo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
        int[] indices = mesh.indices();
        IntBuffer idxBuf = MemoryUtil.memAllocInt(indices.length);
        try {
            idxBuf.put(indices).flip();
            GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, idxBuf, GL15.GL_STATIC_DRAW);
        } finally {
            MemoryUtil.memFree(idxBuf);
        }

        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);

        GpuMesh gpu = new GpuMesh(
                vao,
                posVbo,
                normalVbo,
                tangentVbo,
                uvVbo,
                boneIdVbo,
                boneWeightVbo,
                ebo,
                indices.length,
                vertCount,
                hasFlexes
        );
        cache.put(mesh, gpu);
        return gpu;
    }

    private void updateFlexMorphsIfNeeded(
            SourceMesh mesh,
            GpuMesh gpu,
            Map<String, Float> resolvedFlexWeights
    ) {
        if (!gpu.hasFlexes) {
            return;
        }

        boolean anyActive = false;
        if (resolvedFlexWeights != null && !resolvedFlexWeights.isEmpty()) {
            for (SourceFlex flex : mesh.flexes()) {
                Float w = resolvedFlexWeights.get(flex.name());
                if (w != null && w > FLEX_EPSILON && !flex.vertAnims().isEmpty()) {
                    anyActive = true;
                    break;
                }
            }
        }

        if (!anyActive) {
            if (gpu.morphedLastFrame) {
                uploadFloatSubData(gpu.posVbo, mesh.positions(), gpu.vertexCount * 3);
                uploadFloatSubData(gpu.normalVbo, mesh.normals(), gpu.vertexCount * 3);
                gpu.morphedLastFrame = false;
            }
            return;
        }

        int needed = gpu.vertexCount * 3;
        if (scratchPositions.length < needed) {
            scratchPositions = new float[needed];
            scratchNormals = new float[needed];
        }

        float[] basePos = mesh.positions();
        float[] baseNorm = mesh.normals();
        System.arraycopy(basePos, 0, scratchPositions, 0, Math.min(basePos.length, needed));
        if (baseNorm.length >= needed) {
            System.arraycopy(baseNorm, 0, scratchNormals, 0, needed);
        } else {
            Arrays.fill(scratchNormals, 0, needed, 0.0f);
        }

        for (SourceFlex flex : mesh.flexes()) {
            Float weightObj = resolvedFlexWeights.get(flex.name());
            if (weightObj == null || weightObj <= FLEX_EPSILON) {
                continue;
            }
            float w = weightObj;
            for (SourceFlexVertAnim anim : flex.vertAnims()) {
                int vIdx = anim.vertexIndex();
                if (vIdx < 0 || vIdx >= gpu.vertexCount) {
                    continue;
                }
                int base = vIdx * 3;
                scratchPositions[base] += anim.deltaX() * w;
                scratchPositions[base + 1] += anim.deltaY() * w;
                scratchPositions[base + 2] += anim.deltaZ() * w;

                scratchNormals[base] += anim.normalDeltaX() * w;
                scratchNormals[base + 1] += anim.normalDeltaY() * w;
                scratchNormals[base + 2] += anim.normalDeltaZ() * w;
            }
        }

        for (int v = 0; v < gpu.vertexCount; v++) {
            int base = v * 3;
            float nx = scratchNormals[base];
            float ny = scratchNormals[base + 1];
            float nz = scratchNormals[base + 2];
            float lenSq = nx * nx + ny * ny + nz * nz;
            if (lenSq > 1e-8f) {
                float invLen = (float) (1.0 / Math.sqrt(lenSq));
                scratchNormals[base] = nx * invLen;
                scratchNormals[base + 1] = ny * invLen;
                scratchNormals[base + 2] = nz * invLen;
            }
        }

        uploadFloatSubData(gpu.posVbo, scratchPositions, needed);
        uploadFloatSubData(gpu.normalVbo, scratchNormals, needed);
        gpu.morphedLastFrame = true;
    }

    private int ensureArmSubsetEbo(SourceMesh mesh, GpuMesh gpu, BitSet armBoneIndices, boolean rightArm) {
        if (rightArm && gpu.rightArmChecked) {
            return gpu.rightArmIndexCount;
        }
        if (!rightArm && gpu.leftArmChecked) {
            return gpu.leftArmIndexCount;
        }

        int[] filtered = buildArmFilteredIndices(mesh, armBoneIndices);
        int ebo = 0;
        if (filtered.length > 0) {
            GL30.glBindVertexArray(0);
            ebo = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
            IntBuffer buf = MemoryUtil.memAllocInt(filtered.length);
            try {
                buf.put(filtered).flip();
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW);
            } finally {
                MemoryUtil.memFree(buf);
            }
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
        }

        if (rightArm) {
            gpu.rightArmEbo = ebo;
            gpu.rightArmIndexCount = filtered.length;
            gpu.rightArmChecked = true;
        } else {
            gpu.leftArmEbo = ebo;
            gpu.leftArmIndexCount = filtered.length;
            gpu.leftArmChecked = true;
        }
        return filtered.length;
    }

    private int ensureExcludedArmSubsetEbo(SourceMesh mesh, GpuMesh gpu, BitSet excludedBones) {
        int bitHash = excludedBones.hashCode();
        if (gpu.excludedArmChecked && gpu.excludedArmBitSetHash == bitHash) {
            return gpu.excludedArmIndexCount;
        }
        if (gpu.excludedArmEbo != 0) {
            GL15.glDeleteBuffers(gpu.excludedArmEbo);
            gpu.excludedArmEbo = 0;
        }
        int[] filtered = buildBoneExcludedIndices(mesh, excludedBones);
        int ebo = 0;
        if (filtered.length > 0) {
            GL30.glBindVertexArray(0);
            ebo = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
            IntBuffer buf = MemoryUtil.memAllocInt(filtered.length);
            try {
                buf.put(filtered).flip();
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW);
            } finally {
                MemoryUtil.memFree(buf);
            }
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
        }
        gpu.excludedArmEbo = ebo;
        gpu.excludedArmIndexCount = filtered.length;
        gpu.excludedArmBitSetHash = bitHash;
        gpu.excludedArmChecked = true;
        return filtered.length;
    }

    public static int[] buildBoneExcludedIndices(SourceMesh mesh, BitSet excludedBones) {
        int[] indices = mesh.indices();
        if (excludedBones == null || excludedBones.isEmpty()) {
            return indices;
        }
        int[] boneIds = mesh.boneIds();
        float[] boneWeights = mesh.boneWeights();
        int vertCount = mesh.vertexCount();

        int[] tmp = new int[indices.length];
        int outCount = 0;

        for (int i = 0; i + 2 < indices.length; i += 3) {
            int i0 = indices[i];
            int i1 = indices[i + 1];
            int i2 = indices[i + 2];
            if (!isArmVertex(i0, vertCount, boneIds, boneWeights, excludedBones)
                    && !isArmVertex(i1, vertCount, boneIds, boneWeights, excludedBones)
                    && !isArmVertex(i2, vertCount, boneIds, boneWeights, excludedBones)) {
                tmp[outCount++] = i0;
                tmp[outCount++] = i1;
                tmp[outCount++] = i2;
            }
        }
        return Arrays.copyOf(tmp, outCount);
    }

    public static int[] buildArmFilteredIndices(SourceMesh mesh, BitSet armBoneIndices) {
        int[] indices = mesh.indices();
        int[] boneIds = mesh.boneIds();
        float[] boneWeights = mesh.boneWeights();
        int vertCount = mesh.vertexCount();

        int[] tmp = new int[indices.length];
        int outCount = 0;

        for (int i = 0; i + 2 < indices.length; i += 3) {
            int i0 = indices[i];
            int i1 = indices[i + 1];
            int i2 = indices[i + 2];
            if (isArmVertex(i0, vertCount, boneIds, boneWeights, armBoneIndices)
                    && isArmVertex(i1, vertCount, boneIds, boneWeights, armBoneIndices)
                    && isArmVertex(i2, vertCount, boneIds, boneWeights, armBoneIndices)) {
                tmp[outCount++] = i0;
                tmp[outCount++] = i1;
                tmp[outCount++] = i2;
            }
        }
        return Arrays.copyOf(tmp, outCount);
    }

    private static boolean isArmVertex(
            int vertIdx,
            int vertCount,
            int[] boneIds,
            float[] boneWeights,
            BitSet armBoneIndices
    ) {
        if (vertIdx < 0 || vertIdx >= vertCount) {
            return false;
        }
        int base = vertIdx * 4;
        if (base + 3 >= boneIds.length || base + 3 >= boneWeights.length) {
            return false;
        }
        float armWeight = 0.0f;
        float totalWeight = 0.0f;
        for (int k = 0; k < 4; k++) {
            float w = boneWeights[base + k];
            if (w <= 0.0f) {
                continue;
            }
            totalWeight += w;
            int id = boneIds[base + k];
            if (id >= 0 && armBoneIndices.get(id)) {
                armWeight += w;
            }
        }
        return totalWeight > 0.0f && armWeight >= totalWeight * 0.45f;
    }

    private void uploadFloatSubData(int vbo, float[] data, int count) {
        if (scratchFloatBuf == null || scratchFloatBuf.capacity() < count) {
            if (scratchFloatBuf != null) {
                MemoryUtil.memFree(scratchFloatBuf);
            }
            scratchFloatBuf = MemoryUtil.memAllocFloat(Math.max(count, 1024));
        }
        scratchFloatBuf.clear();
        scratchFloatBuf.put(data, 0, Math.min(data.length, count));
        while (scratchFloatBuf.position() < count) {
            scratchFloatBuf.put(0.0f);
        }
        scratchFloatBuf.flip();

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, scratchFloatBuf);
    }

    private static int createFloatVbo(int attribIndex, int size, float[] data, int usage) {
        int vbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        FloatBuffer buf = MemoryUtil.memAllocFloat(data.length);
        try {
            buf.put(data).flip();
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buf, usage);
        } finally {
            MemoryUtil.memFree(buf);
        }
        GL20.glEnableVertexAttribArray(attribIndex);
        GL20.glVertexAttribPointer(attribIndex, size, GL11.GL_FLOAT, false, 0, 0L);
        return vbo;
    }

    private static int createIntVbo(int attribIndex, int size, int[] data) {
        int vbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        IntBuffer buf = MemoryUtil.memAllocInt(data.length);
        try {
            buf.put(data).flip();
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW);
        } finally {
            MemoryUtil.memFree(buf);
        }
        GL20.glEnableVertexAttribArray(attribIndex);
        GL30.glVertexAttribIPointer(attribIndex, size, GL11.GL_INT, 0, 0L);
        return vbo;
    }

    private static float[] padFloats(float[] src, int targetLen) {
        if (src.length == targetLen) {
            return src;
        }
        return Arrays.copyOf(src, targetLen);
    }

    private static float[] padTangents(float[] src, int vertCount) {
        int targetLen = vertCount * 4;
        if (src.length == targetLen) {
            return src;
        }
        float[] padded = Arrays.copyOf(src, targetLen);
        for (int v = src.length / 4; v < vertCount; v++) {
            int base = v * 4;
            padded[base] = 1.0f;
            padded[base + 1] = 0.0f;
            padded[base + 2] = 0.0f;
            padded[base + 3] = 1.0f;
        }
        return padded;
    }

    private static int[] padInts(int[] src, int targetLen) {
        if (src.length == targetLen) {
            return src;
        }
        return Arrays.copyOf(src, targetLen);
    }

    private static final class GpuMesh {
        final int vao;
        final int posVbo;
        final int normalVbo;
        final int tangentVbo;
        final int uvVbo;
        final int boneIdVbo;
        final int boneWeightVbo;
        final int ebo;
        final int indexCount;
        final int vertexCount;
        final boolean hasFlexes;
        boolean morphedLastFrame;

        boolean rightArmChecked;
        int rightArmEbo;
        int rightArmIndexCount;

        boolean leftArmChecked;
        int leftArmEbo;
        int leftArmIndexCount;

        boolean excludedArmChecked;
        int excludedArmEbo;
        int excludedArmIndexCount;
        int excludedArmBitSetHash;

        GpuMesh(
                int vao,
                int posVbo,
                int normalVbo,
                int tangentVbo,
                int uvVbo,
                int boneIdVbo,
                int boneWeightVbo,
                int ebo,
                int indexCount,
                int vertexCount,
                boolean hasFlexes
        ) {
            this.vao = vao;
            this.posVbo = posVbo;
            this.normalVbo = normalVbo;
            this.tangentVbo = tangentVbo;
            this.uvVbo = uvVbo;
            this.boneIdVbo = boneIdVbo;
            this.boneWeightVbo = boneWeightVbo;
            this.ebo = ebo;
            this.indexCount = indexCount;
            this.vertexCount = vertexCount;
            this.hasFlexes = hasFlexes;
        }

        void dispose() {
            GL30.glDeleteVertexArrays(vao);
            GL15.glDeleteBuffers(posVbo);
            GL15.glDeleteBuffers(normalVbo);
            GL15.glDeleteBuffers(tangentVbo);
            GL15.glDeleteBuffers(uvVbo);
            GL15.glDeleteBuffers(boneIdVbo);
            GL15.glDeleteBuffers(boneWeightVbo);
            GL15.glDeleteBuffers(ebo);
            if (rightArmEbo != 0) {
                GL15.glDeleteBuffers(rightArmEbo);
            }
            if (leftArmEbo != 0) {
                GL15.glDeleteBuffers(leftArmEbo);
            }
            if (excludedArmEbo != 0) {
                GL15.glDeleteBuffers(excludedArmEbo);
            }
        }
    }
}
