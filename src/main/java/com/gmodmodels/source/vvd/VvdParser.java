package com.gmodmodels.source.vvd;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Parser for Source Engine Valve Vertex Data ({@code .vvd}) v4 files ({@code "IDSV"}).
 *
 * <p>Resolves the {@code vertexFileFixup_t} table for LOD 0 ({@code entry.lod >= 0}) and extracts
 * 48-byte {@code mstudiovertex_t} records plus 16-byte {@code vec4} tangents in Source-space.
 */
public final class VvdParser {
    public static final int VVD_MAGIC = 0x56534449; // "IDSV"
    public static final int VVD_VERSION = 4;
    public static final int VERTEX_STRIDE_BYTES = 48;
    public static final int TANGENT_STRIDE_BYTES = 16;

    public record VvdData(
            int checksum,
            int vertexCount,
            float[] positions,
            float[] normals,
            float[] uvs,
            int[] boneIds,
            float[] boneWeights,
            float[] tangents
    ) {
    }

    private VvdParser() {
    }

    public static VvdData parse(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 64) {
            throw new IOException("VVD file too small");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int id = buf.getInt(0);
        if (id != VVD_MAGIC) {
            throw new IOException("Invalid VVD magic: 0x" + Integer.toHexString(id));
        }
        int version = buf.getInt(4);
        if (version != VVD_VERSION) {
            throw new IOException("Unsupported VVD version: " + version);
        }

        int checksum = buf.getInt(8);
        int numLODs = buf.getInt(12);
        int lod0VertCount = numLODs > 0 ? buf.getInt(16) : 0;
        int numFixups = buf.getInt(48);
        int fixupTableStart = buf.getInt(52);
        int vertexDataStart = buf.getInt(56);
        int tangentDataStart = buf.getInt(60);

        if (lod0VertCount < 0) {
            throw new IOException("Negative VVD LOD0 vertex count: " + lod0VertCount);
        }

        int[] sourceVertexIndices;
        if (numFixups > 0) {
            if (fixupTableStart < 0 || fixupTableStart + numFixups * 12 > bytes.length) {
                throw new IOException("VVD fixup table out of bounds");
            }
            int totalLod0 = 0;
            for (int f = 0; f < numFixups; f++) {
                int fOff = fixupTableStart + f * 12;
                int lod = buf.getInt(fOff);
                int count = buf.getInt(fOff + 8);
                if (lod >= 0 && count > 0) {
                    totalLod0 += count;
                }
            }
            int countToAlloc = Math.max(totalLod0, lod0VertCount);
            sourceVertexIndices = new int[totalLod0 > 0 ? totalLod0 : countToAlloc];
            int writeIdx = 0;
            for (int f = 0; f < numFixups; f++) {
                int fOff = fixupTableStart + f * 12;
                int lod = buf.getInt(fOff);
                int srcVertId = buf.getInt(fOff + 4);
                int count = buf.getInt(fOff + 8);
                if (lod >= 0 && count > 0) {
                    for (int k = 0; k < count && writeIdx < sourceVertexIndices.length; k++) {
                        sourceVertexIndices[writeIdx++] = srcVertId + k;
                    }
                }
            }
        } else {
            sourceVertexIndices = new int[lod0VertCount];
            for (int i = 0; i < lod0VertCount; i++) {
                sourceVertexIndices[i] = i;
            }
        }

        int vertCount = sourceVertexIndices.length;
        float[] positions = new float[vertCount * 3];
        float[] normals = new float[vertCount * 3];
        float[] uvs = new float[vertCount * 2];
        int[] boneIds = new int[vertCount * 4];
        float[] boneWeights = new float[vertCount * 4];
        float[] tangents = new float[vertCount * 4];

        boolean hasTangents = tangentDataStart > 0 && tangentDataStart < bytes.length;

        for (int i = 0; i < vertCount; i++) {
            int srcIdx = sourceVertexIndices[i];
            long vOffLong = (long) vertexDataStart + (long) srcIdx * VERTEX_STRIDE_BYTES;
            if (vOffLong < 0 || vOffLong + VERTEX_STRIDE_BYTES > bytes.length) {
                throw new IOException("VVD vertex offset out of bounds: " + vOffLong);
            }
            int vOff = (int) vOffLong;

            // mstudioboneweight_t: float weight[3], byte bone[3], byte numbones
            float w0 = buf.getFloat(vOff);
            float w1 = buf.getFloat(vOff + 4);
            float w2 = buf.getFloat(vOff + 8);
            int b0 = buf.get(vOff + 12) & 0xFF;
            int b1 = buf.get(vOff + 13) & 0xFF;
            int b2 = buf.get(vOff + 14) & 0xFF;
            int numBones = Math.min(3, Math.max(0, buf.get(vOff + 15) & 0xFF));

            int bBase = i * 4;
            float[] rawW = {w0, w1, w2};
            int[] rawB = {b0, b1, b2};
            float weightSum = 0.0f;
            for (int k = 0; k < numBones; k++) {
                boneIds[bBase + k] = rawB[k];
                float wk = Float.isFinite(rawW[k]) && rawW[k] > 0.0f ? rawW[k] : 0.0f;
                boneWeights[bBase + k] = wk;
                weightSum += wk;
            }
            if (weightSum > 1e-6f) {
                float inv = 1.0f / weightSum;
                for (int k = 0; k < numBones; k++) {
                    boneWeights[bBase + k] *= inv;
                }
            } else {
                boneIds[bBase] = numBones > 0 ? rawB[0] : 0;
                boneWeights[bBase] = 1.0f;
            }

            // position (12 bytes), normal (12 bytes), texcoord (8 bytes)
            int pBase = i * 3;
            positions[pBase] = buf.getFloat(vOff + 16);
            positions[pBase + 1] = buf.getFloat(vOff + 20);
            positions[pBase + 2] = buf.getFloat(vOff + 24);

            normals[pBase] = buf.getFloat(vOff + 28);
            normals[pBase + 1] = buf.getFloat(vOff + 32);
            normals[pBase + 2] = buf.getFloat(vOff + 36);

            int uvBase = i * 2;
            uvs[uvBase] = buf.getFloat(vOff + 40);
            uvs[uvBase + 1] = buf.getFloat(vOff + 44);

            int tBase = i * 4;
            if (hasTangents) {
                long tOffLong = (long) tangentDataStart + (long) srcIdx * TANGENT_STRIDE_BYTES;
                if (tOffLong >= 0 && tOffLong + TANGENT_STRIDE_BYTES <= bytes.length) {
                    int tOff = (int) tOffLong;
                    tangents[tBase] = buf.getFloat(tOff);
                    tangents[tBase + 1] = buf.getFloat(tOff + 4);
                    tangents[tBase + 2] = buf.getFloat(tOff + 8);
                    tangents[tBase + 3] = buf.getFloat(tOff + 12);
                } else {
                    tangents[tBase] = 1.0f;
                    tangents[tBase + 3] = 1.0f;
                }
            } else {
                tangents[tBase] = 1.0f;
                tangents[tBase + 3] = 1.0f;
            }
        }

        return new VvdData(checksum, vertCount, positions, normals, uvs, boneIds, boneWeights, tangents);
    }
}
