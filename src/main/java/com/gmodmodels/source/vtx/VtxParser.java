package com.gmodmodels.source.vtx;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parser for Source Engine Optimized Model ({@code .dx90.vtx} / {@code .dx80.vtx} / {@code .vtx}) v7 files.
 *
 * <p>Handles packed ({@code pragma pack(1)}) structs, auto-detects 25-byte vs 33-byte {@code StripGroupHeader_t}
 * and 27-byte vs 35-byte {@code StripHeader_t}, converts triangle strips ({@code flags & 0x02}) to
 * triangle lists, flips triangle winding {@code (i0, i2, i1)} from Source CW to OpenGL CCW, and
 * compacts each mesh's referenced {@code origMeshVertID} values into dense {@code [0, N)} mesh-local indices.
 */
public final class VtxParser {
    public static final int VTX_VERSION = 7;
    private static final int STRIP_IS_TRILIST = 0x01;
    private static final int STRIP_IS_TRISTRIP = 0x02;

    public record VtxMeshTopology(
            int[] origMeshVertIds,
            int[] indices,
            Map<Integer, Integer> origToCompact
    ) {
    }

    public record VtxModelData(List<VtxMeshTopology> meshes) {
    }

    public record VtxBodyPartData(List<VtxModelData> models) {
    }

    public record VtxData(
            int checksum,
            List<VtxBodyPartData> bodyParts
    ) {
    }

    private VtxParser() {
    }

    public static VtxData parse(byte[] bytes) throws IOException {
        return parse(bytes, 48);
    }

    public static VtxData parse(byte[] bytes, int mdlVersion) throws IOException {
        if (bytes == null || bytes.length < 36) {
            throw new IOException("VTX file too small");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);

        int version = buf.getInt(0);
        if (version != VTX_VERSION) {
            throw new IOException("Unsupported VTX version: " + version);
        }
        int checkSum = buf.getInt(16);
        int numBodyParts = buf.getInt(28);
        int bodyPartOffset = buf.getInt(32);

        List<VtxBodyPartData> bodyParts = new ArrayList<>(Math.max(0, numBodyParts));
        for (int bpIdx = 0; bpIdx < numBodyParts; bpIdx++) {
            int bpOff = bodyPartOffset + bpIdx * 8;
            if (bpOff < 0 || bpOff + 8 > bytes.length) {
                break;
            }
            int numModels = buf.getInt(bpOff);
            int modelOffset = buf.getInt(bpOff + 4);
            List<VtxModelData> models = new ArrayList<>(Math.max(0, numModels));

            for (int mIdx = 0; mIdx < numModels; mIdx++) {
                int mOff = bpOff + modelOffset + mIdx * 8;
                if (mOff < 0 || mOff + 8 > bytes.length) {
                    models.add(new VtxModelData(List.of()));
                    continue;
                }
                int numLODs = buf.getInt(mOff);
                int lodOffset = buf.getInt(mOff + 4);
                if (numLODs <= 0) {
                    models.add(new VtxModelData(List.of()));
                    continue;
                }

                // LOD 0
                int lod0Off = mOff + lodOffset;
                if (lod0Off < 0 || lod0Off + 12 > bytes.length) {
                    models.add(new VtxModelData(List.of()));
                    continue;
                }
                int numMeshes = buf.getInt(lod0Off);
                int meshOffset = buf.getInt(lod0Off + 4);
                List<VtxMeshTopology> meshes = new ArrayList<>(Math.max(0, numMeshes));

                for (int meshIdx = 0; meshIdx < numMeshes; meshIdx++) {
                    int meshOff = lod0Off + meshOffset + meshIdx * 9;
                    if (meshOff < 0 || meshOff + 9 > bytes.length) {
                        meshes.add(new VtxMeshTopology(new int[0], new int[0], Map.of()));
                        continue;
                    }
                    meshes.add(parseMesh(buf, bytes.length, meshOff, mdlVersion));
                }
                models.add(new VtxModelData(meshes));
            }
            bodyParts.add(new VtxBodyPartData(models));
        }

        return new VtxData(checkSum, bodyParts);
    }

    private static VtxMeshTopology parseMesh(ByteBuffer buf, int fileLen, int meshOff, int mdlVersion) throws IOException {
        int numStripGroups = buf.getInt(meshOff);
        int stripGroupHeaderOffset = buf.getInt(meshOff + 4);
        if (numStripGroups <= 0) {
            return new VtxMeshTopology(new int[0], new int[0], Map.of());
        }

        int sgBase = meshOff + stripGroupHeaderOffset;
        int sgStride = detectStripGroupStride(buf, fileLen, sgBase, numStripGroups, mdlVersion);

        IntList indexList = new IntList();
        IntList origVertIdList = new IntList();
        Map<Integer, Integer> origToCompact = new LinkedHashMap<>();

        for (int sgIdx = 0; sgIdx < numStripGroups; sgIdx++) {
            int sgOff = sgBase + sgIdx * sgStride;
            if (sgOff < 0 || sgOff + sgStride > fileLen) {
                break;
            }
            int numVerts = buf.getInt(sgOff);
            int vertOffset = buf.getInt(sgOff + 4);
            int numIndices = buf.getInt(sgOff + 8);
            int indexOffset = buf.getInt(sgOff + 12);
            int numStrips = buf.getInt(sgOff + 16);
            int stripOffset = buf.getInt(sgOff + 20);

            if (numVerts <= 0 || numIndices <= 0 || numStrips <= 0) {
                continue;
            }

            int vertsBase = sgOff + vertOffset;
            int indicesBase = sgOff + indexOffset;
            int stripsBase = sgOff + stripOffset;

            if (vertsBase < 0 || vertsBase + numVerts * 9 > fileLen) {
                throw new IOException("VTX StripGroup vertices out of bounds");
            }
            if (indicesBase < 0 || indicesBase + numIndices * 2 > fileLen) {
                throw new IOException("VTX StripGroup indices out of bounds");
            }

            // Read origMeshVertID for every Vertex_t (9 bytes, origMeshVertID at +4)
            int[] sgCompactVerts = new int[numVerts];
            for (int v = 0; v < numVerts; v++) {
                int origVertId = buf.getShort(vertsBase + v * 9 + 4) & 0xFFFF;
                Integer existing = origToCompact.get(origVertId);
                if (existing != null) {
                    sgCompactVerts[v] = existing;
                } else {
                    int compactIdx = origVertIdList.size();
                    origVertIdList.add(origVertId);
                    origToCompact.put(origVertId, compactIdx);
                    sgCompactVerts[v] = compactIdx;
                }
            }

            int stripStride = detectStripStride(buf, fileLen, stripsBase, numStrips, numIndices, numVerts, mdlVersion);

            for (int sIdx = 0; sIdx < numStrips; sIdx++) {
                int sOff = stripsBase + sIdx * stripStride;
                if (sOff < 0 || sOff + stripStride > fileLen) {
                    break;
                }
                int sNumIndices = buf.getInt(sOff);
                int sIndexOffset = buf.getInt(sOff + 4);
                int sFlags = buf.get(sOff + 18) & 0xFF;

                if (sNumIndices < 3 || sIndexOffset < 0 || sIndexOffset + sNumIndices > numIndices) {
                    continue;
                }

                if ((sFlags & STRIP_IS_TRISTRIP) != 0) {
                    for (int k = 0; k <= sNumIndices - 3; k++) {
                        int v0 = buf.getShort(indicesBase + (sIndexOffset + k) * 2) & 0xFFFF;
                        int v1 = buf.getShort(indicesBase + (sIndexOffset + k + 1) * 2) & 0xFFFF;
                        int v2 = buf.getShort(indicesBase + (sIndexOffset + k + 2) * 2) & 0xFFFF;
                        if (v0 >= numVerts || v1 >= numVerts || v2 >= numVerts) {
                            continue;
                        }
                        int i0 = sgCompactVerts[v0];
                        int i1 = sgCompactVerts[v1];
                        int i2 = sgCompactVerts[v2];
                        if ((k & 1) == 0) {
                            emitCcwTriangle(indexList, i0, i1, i2);
                        } else {
                            emitCcwTriangle(indexList, i1, i0, i2);
                        }
                    }
                } else if ((sFlags & STRIP_IS_TRILIST) != 0 || sFlags == 0) {
                    for (int k = 0; k + 2 < sNumIndices; k += 3) {
                        int v0 = buf.getShort(indicesBase + (sIndexOffset + k) * 2) & 0xFFFF;
                        int v1 = buf.getShort(indicesBase + (sIndexOffset + k + 1) * 2) & 0xFFFF;
                        int v2 = buf.getShort(indicesBase + (sIndexOffset + k + 2) * 2) & 0xFFFF;
                        if (v0 >= numVerts || v1 >= numVerts || v2 >= numVerts) {
                            continue;
                        }
                        emitCcwTriangle(indexList, sgCompactVerts[v0], sgCompactVerts[v1], sgCompactVerts[v2]);
                    }
                }
            }
        }

        return new VtxMeshTopology(origVertIdList.toArray(), indexList.toArray(), Map.copyOf(origToCompact));
    }

    /**
     * Source Engine uses CW front-face winding; OpenGL uses CCW. Flip (i0, i1, i2) -> (i0, i2, i1).
     */
    private static void emitCcwTriangle(IntList out, int i0, int i1, int i2) {
        if (i0 == i1 || i1 == i2 || i0 == i2) {
            return;
        }
        out.add(i0);
        out.add(i2);
        out.add(i1);
    }

    private static int detectStripGroupStride(
            ByteBuffer buf,
            int fileLen,
            int sgBase,
            int numStripGroups,
            int mdlVersion
    ) {
        if (sgBase < 0 || sgBase + 33 > fileLen) {
            return 25;
        }
        boolean valid25 = false;
        boolean valid33 = false;
        if (numStripGroups > 1 && sgBase + 33 + 25 <= fileLen) {
            valid25 = isPlausibleStripGroup(buf, fileLen, sgBase + 25);
            valid33 = isPlausibleStripGroup(buf, fileLen, sgBase + 33);
        }

        if (mdlVersion >= 49) {
            int vertOffset0 = buf.getInt(sgBase + 4);
            int indexOffset0 = buf.getInt(sgBase + 12);
            int stripOffset0 = buf.getInt(sgBase + 20);
            int minOffset0 = Math.min(vertOffset0, Math.min(indexOffset0, stripOffset0));
            if (minOffset0 == numStripGroups * 33) {
                return 33;
            }
            if (minOffset0 == numStripGroups * 25) {
                return 25;
            }
            if (valid33 && !valid25) {
                return 33;
            }
            if (valid25 && !valid33) {
                return 25;
            }
        } else if (valid33 && !valid25) {
            return 33;
        }
        return 25;
    }

    private static boolean isPlausibleStripGroup(ByteBuffer buf, int fileLen, int sgOff) {
        if (sgOff < 0 || sgOff + 25 > fileLen) {
            return false;
        }
        int nv = buf.getInt(sgOff);
        int vo = buf.getInt(sgOff + 4);
        int ni = buf.getInt(sgOff + 8);
        int io = buf.getInt(sgOff + 12);
        int ns = buf.getInt(sgOff + 16);
        int so = buf.getInt(sgOff + 20);
        return nv > 0 && nv < 1_000_000 && ni > 0 && ni < 4_000_000 && ns > 0 && ns < 100_000
                && vo >= 25 && io >= 25 && so >= 25
                && sgOff + vo + nv * 9L <= fileLen
                && sgOff + io + ni * 2L <= fileLen
                && sgOff + so + ns * 27L <= fileLen;
    }

    private static int detectStripStride(
            ByteBuffer buf,
            int fileLen,
            int stripsBase,
            int numStrips,
            int sgNumIndices,
            int sgNumVerts,
            int mdlVersion
    ) {
        if (stripsBase < 0 || stripsBase + 35 > fileLen) {
            return 27;
        }
        boolean valid27 = false;
        boolean valid35 = false;
        if (numStrips > 1 && stripsBase + 35 + 27 <= fileLen) {
            valid27 = isPlausibleStrip(buf, fileLen, stripsBase + 27, sgNumIndices, sgNumVerts);
            valid35 = isPlausibleStrip(buf, fileLen, stripsBase + 35, sgNumIndices, sgNumVerts);
        }

        if (mdlVersion >= 49) {
            int bscOffset0 = buf.getInt(stripsBase + 23);
            if (bscOffset0 == numStrips * 35) {
                return 35;
            }
            if (bscOffset0 == numStrips * 27) {
                return 27;
            }
            if (valid35 && !valid27) {
                return 35;
            }
            if (valid27 && !valid35) {
                return 27;
            }
        } else if (valid35 && !valid27) {
            return 35;
        }
        return 27;
    }

    private static boolean isPlausibleStrip(
            ByteBuffer buf,
            int fileLen,
            int sOff,
            int sgNumIndices,
            int sgNumVerts
    ) {
        if (sOff < 0 || sOff + 27 > fileLen) {
            return false;
        }
        int ni = buf.getInt(sOff);
        int io = buf.getInt(sOff + 4);
        int nv = buf.getInt(sOff + 8);
        int vo = buf.getInt(sOff + 12);
        int flags = buf.get(sOff + 18) & 0xFF;
        return ni >= 3 && io >= 0 && io + ni <= sgNumIndices
                && nv >= 0 && vo >= 0 && vo + nv <= sgNumVerts
                && (flags & (STRIP_IS_TRILIST | STRIP_IS_TRISTRIP)) != 0;
    }

    private static final class IntList {
        private int[] data = new int[64];
        private int size = 0;

        void add(int val) {
            if (size == data.length) {
                int[] next = new int[data.length * 2];
                System.arraycopy(data, 0, next, 0, size);
                data = next;
            }
            data[size++] = val;
        }

        int size() {
            return size;
        }

        int[] toArray() {
            int[] out = new int[size];
            System.arraycopy(data, 0, out, 0, size);
            return out;
        }
    }
}
