package com.gmodmodels.source.builtin;

import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generates genuine spec-compliant binary Source Engine prop bundles
 * ({@code .mdl} v48, {@code .vvd} v4, {@code .dx90.vtx} v7, {@code .vmt}, {@code .vtf} v7.3)
 * for built-in rigid-body physics props: {@code physics_ball}, {@code physics_dice}, and {@code physics_barrel}.
 */
public final class BuiltinPhysicsPropsGenerator {
    private static final int CHECKSUM = 0x50524F50; // "PROP"
    private static volatile Map<String, byte[]> cachedBundle;

    private BuiltinPhysicsPropsGenerator() {
    }

    public static Map<String, byte[]> generateBundle() {
        Map<String, byte[]> existing = cachedBundle;
        if (existing != null) {
            return existing;
        }
        synchronized (BuiltinPhysicsPropsGenerator.class) {
            if (cachedBundle != null) {
                return cachedBundle;
            }
            Map<String, byte[]> bundle = buildBundleInternal();
            cachedBundle = Map.copyOf(bundle);
            return cachedBundle;
        }
    }

    private static Map<String, byte[]> buildBundleInternal() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        addBallBundle(files);
        addDiceBundle(files);
        addBarrelBundle(files);
        return files;
    }

    private static void addBallBundle(Map<String, byte[]> files) {
        MeshData mesh = new MeshData();
        mesh.addUvSphere(0.0f, 0.0f, 16.0f, 16.0f, 16.0f, 16.0f, 14, 24);
        writeSinglePropFiles(
                files,
                "builtin/physics_ball",
                "physics_ball",
                "models/builtin/physics_props/",
                new Vector3f(-16.0f, -16.0f, 0.0f),
                new Vector3f(16.0f, 16.0f, 32.0f),
                mesh
        );
        files.put("materials/models/builtin/physics_props/physics_ball.vmt", """
                "VertexLitGeneric"
                {
                    "$basetexture" "models/builtin/physics_props/physics_ball"
                    "$halflambert" "1"
                    "$phong" "1"
                    "$phongexponent" "24"
                    "$phongboost" "1.2"
                    "$phongfresnelranges" "[0.15 0.55 1.0]"
                }
                """.getBytes(StandardCharsets.UTF_8));
        files.put("materials/models/builtin/physics_props/physics_ball.vtf",
                BuiltinTestModelGenerator.encodeVtfRgba8888(64, 64, generateBallAlbedo()));
    }

    private static void addDiceBundle(Map<String, byte[]> files) {
        MeshData mesh = new MeshData();
        // 6 faces with dedicated UV tiles (3x2 atlas) so pips 1-6 are crisp and opposite faces sum to 7
        mesh.addBoxWithTileUvs(0.0f, 0.0f, 15.0f, 15.0f, 15.0f, 15.0f);
        writeSinglePropFiles(
                files,
                "builtin/physics_dice",
                "physics_dice",
                "models/builtin/physics_props/",
                new Vector3f(-15.0f, -15.0f, 0.0f),
                new Vector3f(15.0f, 15.0f, 30.0f),
                mesh
        );
        files.put("materials/models/builtin/physics_props/physics_dice.vmt", """
                "VertexLitGeneric"
                {
                    "$basetexture" "models/builtin/physics_props/physics_dice"
                    "$halflambert" "1"
                    "$phong" "1"
                    "$phongexponent" "18"
                    "$phongboost" "0.9"
                    "$phongfresnelranges" "[0.1 0.45 0.9]"
                }
                """.getBytes(StandardCharsets.UTF_8));
        files.put("materials/models/builtin/physics_props/physics_dice.vtf",
                BuiltinTestModelGenerator.encodeVtfRgba8888(96, 64, generateDiceAlbedo()));
    }

    private static void addBarrelBundle(Map<String, byte[]> files) {
        MeshData mesh = new MeshData();
        mesh.addCylinderZ(0.0f, 0.0f, 0.0f, 42.0f, 13.0f, 20);
        writeSinglePropFiles(
                files,
                "builtin/physics_barrel",
                "physics_barrel",
                "models/builtin/physics_props/",
                new Vector3f(-13.0f, -13.0f, 0.0f),
                new Vector3f(13.0f, 13.0f, 42.0f),
                mesh
        );
        files.put("materials/models/builtin/physics_props/physics_barrel.vmt", """
                "VertexLitGeneric"
                {
                    "$basetexture" "models/builtin/physics_props/physics_barrel"
                    "$halflambert" "1"
                    "$phong" "1"
                    "$phongexponent" "20"
                    "$phongboost" "1.3"
                    "$phongfresnelranges" "[0.2 0.6 1.0]"
                }
                """.getBytes(StandardCharsets.UTF_8));
        files.put("materials/models/builtin/physics_props/physics_barrel.vtf",
                BuiltinTestModelGenerator.encodeVtfRgba8888(64, 64, generateBarrelAlbedo()));
    }

    private record Vertex(
            float x, float y, float z,
            float nx, float ny, float nz,
            float u, float v,
            float tx, float ty, float tz, float tw
    ) {
    }

    private static final class MeshData {
        final List<Vertex> vertices = new ArrayList<>();
        final List<Integer> cwTriangles = new ArrayList<>();

        void addUvSphere(
                float cx, float cy, float cz,
                float rx, float ry, float rz,
                int stacks, int slices
        ) {
            int base = vertices.size();
            for (int i = 0; i <= stacks; i++) {
                float v = (float) i / stacks;
                double phi = Math.PI * v;
                double sinP = Math.sin(phi);
                double cosP = Math.cos(phi);
                for (int j = 0; j <= slices; j++) {
                    float u = (float) j / slices;
                    double theta = 2.0 * Math.PI * u;
                    float nx = (float) (sinP * Math.cos(theta));
                    float ny = (float) (sinP * Math.sin(theta));
                    float nz = (float) cosP;
                    float px = cx + rx * nx;
                    float py = cy + ry * ny;
                    float pz = cz + rz * nz;
                    Vector3f n = new Vector3f(nx, ny, nz).normalize();
                    Vector3f tan = new Vector3f(-ny, nx, 0.0f);
                    if (tan.lengthSquared() < 1.0e-4f) {
                        tan.set(1.0f, 0.0f, 0.0f);
                    } else {
                        tan.normalize();
                    }
                    vertices.add(new Vertex(px, py, pz, n.x, n.y, n.z, u, v, tan.x, tan.y, tan.z, 1.0f));
                }
            }
            int stride = slices + 1;
            for (int i = 0; i < stacks; i++) {
                for (int j = 0; j < slices; j++) {
                    int a = base + i * stride + j;
                    int b = base + (i + 1) * stride + j;
                    int c = base + (i + 1) * stride + (j + 1);
                    int d = base + i * stride + (j + 1);
                    if (i > 0) {
                        Vertex va = vertices.get(a);
                        addOutwardCwTri(a, b, d, new Vector3f(va.nx, va.ny, va.nz));
                    }
                    if (i < stacks - 1) {
                        Vertex vb = vertices.get(b);
                        addOutwardCwTri(b, c, d, new Vector3f(vb.nx, vb.ny, vb.nz));
                    }
                }
            }
        }

        void addBoxWithTileUvs(float cx, float cy, float cz, float hx, float hy, float hz) {
            // 6 faces mapped to 3x2 tiles: face 0..5 -> pips 1..6 (opposite faces sum to 7)
            float[][] faces = {
                    {0, 0, -1, 1, 0, 0, 0, -1, 0, 0, 0},  // -Z (1) -> tile (0,0)
                    {-1, 0, 0, 0, -1, 0, 0, 0, 1, 1, 0},  // -X (2) -> tile (1,0)
                    {0, -1, 0, 1, 0, 0, 0, 0, 1, 2, 0},   // -Y (3) -> tile (2,0)
                    {0, 1, 0, -1, 0, 0, 0, 0, 1, 0, 1},   // +Y (4) -> tile (0,1)
                    {1, 0, 0, 0, 1, 0, 0, 0, 1, 1, 1},    // +X (5) -> tile (1,1)
                    {0, 0, 1, 1, 0, 0, 0, 1, 0, 2, 1}     // +Z (6) -> tile (2,1)
            };
            float tileW = 1.0f / 3.0f;
            float tileH = 0.5f;
            for (float[] f : faces) {
                Vector3f n = new Vector3f(f[0], f[1], f[2]);
                Vector3f uAxis = new Vector3f(f[3], f[4], f[5]);
                Vector3f vAxis = new Vector3f(f[6], f[7], f[8]);
                float u0 = f[9] * tileW;
                float v0 = f[10] * tileH;
                int base = vertices.size();
                float[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
                for (float[] uv : corners) {
                    float su = uv[0] * 2.0f - 1.0f;
                    float sv = uv[1] * 2.0f - 1.0f;
                    float px = cx + n.x * hx + uAxis.x * su * hx + vAxis.x * sv * hx;
                    float py = cy + n.y * hy + uAxis.y * su * hy + vAxis.y * sv * hy;
                    float pz = cz + n.z * hz + uAxis.z * su * hz + vAxis.z * sv * hz;
                    float u = u0 + (0.04f + uv[0] * 0.92f) * tileW;
                    float v = v0 + (0.04f + uv[1] * 0.92f) * tileH;
                    vertices.add(new Vertex(px, py, pz, n.x, n.y, n.z, u, v, uAxis.x, uAxis.y, uAxis.z, 1.0f));
                }
                addOutwardCwTri(base, base + 1, base + 2, n);
                addOutwardCwTri(base, base + 2, base + 3, n);
            }
        }

        void addCylinderZ(float cx, float cy, float z0, float z1, float r, int segments) {
            int sideBase = vertices.size();
            for (int ring = 0; ring <= 1; ring++) {
                float z = ring == 0 ? z0 : z1;
                float v = ring == 0 ? 0.15f : 0.85f;
                for (int s = 0; s <= segments; s++) {
                    float u = (float) s / segments;
                    double ang = 2.0 * Math.PI * u;
                    float ca = (float) Math.cos(ang);
                    float sa = (float) Math.sin(ang);
                    vertices.add(new Vertex(
                            cx + r * ca, cy + r * sa, z,
                            ca, sa, 0.0f,
                            u, v,
                            -sa, ca, 0.0f, 1.0f
                    ));
                }
            }
            int stride = segments + 1;
            for (int s = 0; s < segments; s++) {
                int a = sideBase + s;
                int b = sideBase + stride + s;
                int c = sideBase + stride + s + 1;
                int d = sideBase + s + 1;
                Vertex va = vertices.get(a);
                Vector3f outN = new Vector3f(va.nx, va.ny, 0.0f);
                addOutwardCwTri(a, b, c, outN);
                addOutwardCwTri(a, c, d, outN);
            }

            // Bottom cap (z = z0, normal -Z)
            int botCenter = vertices.size();
            vertices.add(new Vertex(cx, cy, z0, 0.0f, 0.0f, -1.0f, 0.5f, 0.07f, 1.0f, 0.0f, 0.0f, 1.0f));
            int botRing = vertices.size();
            for (int s = 0; s <= segments; s++) {
                double ang = 2.0 * Math.PI * ((float) s / segments);
                float ca = (float) Math.cos(ang);
                float sa = (float) Math.sin(ang);
                vertices.add(new Vertex(cx + r * ca, cy + r * sa, z0, 0.0f, 0.0f, -1.0f,
                        0.5f + 0.4f * ca, 0.07f, 1.0f, 0.0f, 0.0f, 1.0f));
            }
            Vector3f downN = new Vector3f(0.0f, 0.0f, -1.0f);
            for (int s = 0; s < segments; s++) {
                addOutwardCwTri(botCenter, botRing + s + 1, botRing + s, downN);
            }

            // Top cap (z = z1, normal +Z)
            int topCenter = vertices.size();
            vertices.add(new Vertex(cx, cy, z1, 0.0f, 0.0f, 1.0f, 0.5f, 0.93f, 1.0f, 0.0f, 0.0f, 1.0f));
            int topRing = vertices.size();
            for (int s = 0; s <= segments; s++) {
                double ang = 2.0 * Math.PI * ((float) s / segments);
                float ca = (float) Math.cos(ang);
                float sa = (float) Math.sin(ang);
                vertices.add(new Vertex(cx + r * ca, cy + r * sa, z1, 0.0f, 0.0f, 1.0f,
                        0.5f + 0.4f * ca, 0.93f, 1.0f, 0.0f, 0.0f, 1.0f));
            }
            Vector3f upN = new Vector3f(0.0f, 0.0f, 1.0f);
            for (int s = 0; s < segments; s++) {
                addOutwardCwTri(topCenter, topRing + s, topRing + s + 1, upN);
            }
        }

        private void addOutwardCwTri(int i0, int i1, int i2, Vector3f expectedOutwardNormal) {
            Vertex v0 = vertices.get(i0);
            Vertex v1 = vertices.get(i1);
            Vertex v2 = vertices.get(i2);
            Vector3f e1 = new Vector3f(v1.x - v0.x, v1.y - v0.y, v1.z - v0.z);
            Vector3f e2 = new Vector3f(v2.x - v0.x, v2.y - v0.y, v2.z - v0.z);
            Vector3f ccwN = e1.cross(e2);
            if (ccwN.dot(expectedOutwardNormal) >= 0.0f) {
                cwTriangles.add(i0);
                cwTriangles.add(i2);
                cwTriangles.add(i1);
            } else {
                cwTriangles.add(i0);
                cwTriangles.add(i1);
                cwTriangles.add(i2);
            }
        }
    }

    private static void writeSinglePropFiles(
            Map<String, byte[]> files,
            String modelStem,
            String texName,
            String texDir,
            Vector3f hullMin,
            Vector3f hullMax,
            MeshData mesh
    ) {
        files.put("models/" + modelStem + ".mdl", buildPropMdl(modelStem + ".mdl", texName, texDir, hullMin, hullMax, mesh));
        files.put("models/" + modelStem + ".vvd", buildPropVvd(mesh));
        files.put("models/" + modelStem + ".dx90.vtx", buildPropVtx(mesh));
    }

    private static byte[] buildPropVvd(MeshData mesh) {
        int n = mesh.vertices.size();
        int vertexDataStart = 64;
        int tangentDataStart = vertexDataStart + n * 48;
        int totalSize = tangentDataStart + n * 16;

        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, 0x56534449); // "IDSV"
        buf.putInt(4, 4);
        buf.putInt(8, CHECKSUM);
        buf.putInt(12, 1);
        buf.putInt(16, n);
        buf.putInt(48, 0);
        buf.putInt(52, 64);
        buf.putInt(56, vertexDataStart);
        buf.putInt(60, tangentDataStart);

        for (int i = 0; i < n; i++) {
            Vertex v = mesh.vertices.get(i);
            int vOff = vertexDataStart + i * 48;
            buf.putFloat(vOff, 1.0f);
            buf.put(vOff + 12, (byte) 0);
            buf.put(vOff + 15, (byte) 1);

            buf.putFloat(vOff + 16, v.x);
            buf.putFloat(vOff + 20, v.y);
            buf.putFloat(vOff + 24, v.z);

            buf.putFloat(vOff + 28, v.nx);
            buf.putFloat(vOff + 32, v.ny);
            buf.putFloat(vOff + 36, v.nz);

            buf.putFloat(vOff + 40, v.u);
            buf.putFloat(vOff + 44, v.v);

            int tOff = tangentDataStart + i * 16;
            buf.putFloat(tOff, v.tx);
            buf.putFloat(tOff + 4, v.ty);
            buf.putFloat(tOff + 8, v.tz);
            buf.putFloat(tOff + 12, v.tw);
        }
        return buf.array();
    }

    private static byte[] buildPropVtx(MeshData mesh) {
        ByteWriter w = new ByteWriter();
        int numVerts = mesh.vertices.size();
        int numIndices = mesh.cwTriangles.size();

        // FileHeader_t (36)
        w.writeInt(7);
        w.writeInt(0);
        w.writeShort((short) 0);
        w.writeShort((short) 0);
        w.writeInt(1);
        w.writeInt(CHECKSUM);
        w.writeInt(1);
        w.writeInt(0);
        w.writeInt(1); // numBodyParts
        w.writeInt(36); // bodyPartOffset

        // BodyPartHeader_t (8) at 36 -> offset to models = 8
        w.writeInt(1);
        w.writeInt(8);

        // ModelHeader_t (8) at 44 -> offset to lods = 8
        w.writeInt(1);
        w.writeInt(8);

        // ModelLODHeader_t (12) at 52 -> offset to meshes = 12
        w.writeInt(1);
        w.writeInt(12);
        w.writeFloat(0.0f);

        // MeshHeader_t (9) at 64 -> offset to stripgroups = 9
        w.writeInt(1);
        w.writeInt(9);
        w.writeByte((byte) 0);

        // StripGroupHeader_t (25) at 73
        int vertOff = 25;
        int indexOff = vertOff + numVerts * 9;
        int stripOff = indexOff + numIndices * 2;
        w.writeInt(numVerts);
        w.writeInt(vertOff);
        w.writeInt(numIndices);
        w.writeInt(indexOff);
        w.writeInt(1);
        w.writeInt(stripOff);
        w.writeByte((byte) 0);

        for (int v = 0; v < numVerts; v++) {
            w.writeByte((byte) 0);
            w.writeByte((byte) 0);
            w.writeByte((byte) 0);
            w.writeByte((byte) 1);
            w.writeShort((short) v);
            w.writeByte((byte) 0);
            w.writeByte((byte) 0);
            w.writeByte((byte) 0);
        }

        for (int idx : mesh.cwTriangles) {
            w.writeShort((short) idx);
        }

        // StripHeader_t (27)
        w.writeInt(numIndices);
        w.writeInt(0);
        w.writeInt(numVerts);
        w.writeInt(0);
        w.writeShort((short) 1);
        w.writeByte((byte) 0x01); // STRIP_IS_TRILIST
        w.writeInt(0);
        w.writeInt(27);

        return w.toByteArray();
    }

    private static byte[] buildPropMdl(
            String internalName,
            String texName,
            String texDir,
            Vector3f hullMin,
            Vector3f hullMax,
            MeshData mesh
    ) {
        ByteWriter w = new ByteWriter();
        w.writeZeroBytes(408);

        // 1. Single root bone (216 bytes)
        int boneIndex = w.position();
        int boneNamePatch = w.position();
        w.writeInt(0);
        w.writeInt(-1);
        for (int c = 0; c < 6; c++) w.writeInt(-1);
        w.writeFloat(0.0f); w.writeFloat(0.0f); w.writeFloat(0.0f);
        w.writeFloat(0.0f); w.writeFloat(0.0f); w.writeFloat(0.0f); w.writeFloat(1.0f);
        w.writeFloat(0.0f); w.writeFloat(0.0f); w.writeFloat(0.0f);
        w.writeFloat(1.0f); w.writeFloat(1.0f); w.writeFloat(1.0f);
        w.writeFloat(0.01f); w.writeFloat(0.01f); w.writeFloat(0.01f);
        // poseToBone = Identity 3x4
        w.writeFloat(1); w.writeFloat(0); w.writeFloat(0); w.writeFloat(0);
        w.writeFloat(0); w.writeFloat(1); w.writeFloat(0); w.writeFloat(0);
        w.writeFloat(0); w.writeFloat(0); w.writeFloat(1); w.writeFloat(0);
        // qAlignment
        w.writeFloat(0); w.writeFloat(0); w.writeFloat(0); w.writeFloat(1);
        w.writeInt(0x10);
        w.writeInt(0);
        w.writeInt(0);
        w.writeInt(0);
        w.writeInt(0);
        w.writeInt(0);
        w.writeZeroBytes(32);

        int boneNamePos = w.writeCString("root");
        w.patchInt(boneNamePatch, boneNamePos - boneIndex);

        // 2. Bodypart (16) -> Model (148) -> Mesh (116)
        int bodyPartIndex = w.position();
        w.writeZeroBytes(16);
        int bpNamePos = w.writeCString("body");
        w.patchInt(bodyPartIndex, bpNamePos - bodyPartIndex);
        w.patchInt(bodyPartIndex + 4, 1);
        w.patchInt(bodyPartIndex + 8, 1);

        int mOff = w.position();
        w.patchInt(bodyPartIndex + 12, mOff - bodyPartIndex);
        w.writeZeroBytes(148);
        w.patchFixedString(mOff, "reference", 64);
        w.patchInt(mOff + 72, 1);
        w.patchInt(mOff + 80, mesh.vertices.size());
        w.patchInt(mOff + 84, 0);
        w.patchInt(mOff + 88, 0);

        int meshOff = w.position();
        w.patchInt(mOff + 76, meshOff - mOff);
        w.writeZeroBytes(116);
        w.patchInt(meshOff, 0);
        w.patchInt(meshOff + 4, mOff - meshOff);
        w.patchInt(meshOff + 8, mesh.vertices.size());
        w.patchInt(meshOff + 12, 0);
        w.patchInt(meshOff + 16, 0);

        // 3. Texture (64), cdTexture (4), skin (2)
        int textureIndex = w.position();
        w.writeZeroBytes(64);
        int texStrPos = w.writeCString(texName);
        w.patchInt(textureIndex, texStrPos - textureIndex);

        int cdTextureIndex = w.position();
        w.writeZeroBytes(4);
        int dirPos = w.writeCString(texDir);
        w.patchInt(cdTextureIndex, dirPos);

        int skinIndex = w.position();
        w.writeShort((short) 0);

        // 4. Patch studiohdr_t (408)
        int totalLength = w.position();
        w.patchInt(0, 0x54534449); // "IDST"
        w.patchInt(4, 48);
        w.patchInt(8, CHECKSUM);
        w.patchFixedString(12, internalName, 64);
        w.patchInt(76, totalLength);
        w.patchFloat(80, 0.0f);
        w.patchFloat(84, 0.0f);
        w.patchFloat(88, hullMax.z * 0.5f);
        w.patchFloat(104, hullMin.x); w.patchFloat(108, hullMin.y); w.patchFloat(112, hullMin.z);
        w.patchFloat(116, hullMax.x); w.patchFloat(120, hullMax.y); w.patchFloat(124, hullMax.z);
        w.patchInt(156, 1);
        w.patchInt(160, boneIndex);
        w.patchInt(204, 1);
        w.patchInt(208, textureIndex);
        w.patchInt(212, 1);
        w.patchInt(216, cdTextureIndex);
        w.patchInt(220, 1);
        w.patchInt(224, 1);
        w.patchInt(228, skinIndex);
        w.patchInt(232, 1);
        w.patchInt(236, bodyPartIndex);

        return w.toByteArray();
    }

    private static byte[] generateBallAlbedo() {
        int w = 64, h = 64;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                boolean equator = Math.abs(y - 32) <= 2;
                int sector = (x / 16) % 4;
                int r, g, b;
                if (equator) {
                    r = 35; g = 38; b = 45;
                } else if (sector == 0) {
                    r = 230; g = 60; b = 55;
                } else if (sector == 2) {
                    r = 45; g = 135; b = 235;
                } else {
                    r = 245; g = 245; b = 242;
                }
                rgba[i] = (byte) r;
                rgba[i + 1] = (byte) g;
                rgba[i + 2] = (byte) b;
                rgba[i + 3] = (byte) 255;
            }
        }
        return rgba;
    }

    private static byte[] generateDiceAlbedo() {
        int w = 96, h = 64;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int tx = Math.min(2, x / 32);
                int ty = Math.min(1, y / 32);
                int lx = x % 32;
                int ly = y % 32;
                int faceNumber = ty * 3 + tx + 1;

                boolean border = lx < 2 || lx >= 30 || ly < 2 || ly >= 30;
                int r = border ? 210 : 246;
                int g = border ? 205 : 242;
                int b = border ? 192 : 228;

                if (isDicePip(faceNumber, lx, ly)) {
                    r = faceNumber == 1 ? 185 : 28;
                    g = faceNumber == 1 ? 35 : 30;
                    b = faceNumber == 1 ? 35 : 34;
                }
                int i = (y * w + x) * 4;
                rgba[i] = (byte) r;
                rgba[i + 1] = (byte) g;
                rgba[i + 2] = (byte) b;
                rgba[i + 3] = (byte) 255;
            }
        }
        return rgba;
    }

    private static boolean isDicePip(int face, int lx, int ly) {
        int[][] pips = switch (face) {
            case 1 -> new int[][]{{16, 16}};
            case 2 -> new int[][]{{9, 9}, {23, 23}};
            case 3 -> new int[][]{{9, 9}, {16, 16}, {23, 23}};
            case 4 -> new int[][]{{9, 9}, {23, 9}, {9, 23}, {23, 23}};
            case 5 -> new int[][]{{9, 9}, {23, 9}, {16, 16}, {9, 23}, {23, 23}};
            default -> new int[][]{{9, 8}, {23, 8}, {9, 16}, {23, 16}, {9, 24}, {23, 24}};
        };
        for (int[] p : pips) {
            int dx = lx - p[0];
            int dy = ly - p[1];
            if (dx * dx + dy * dy <= 7) {
                return true;
            }
        }
        return false;
    }

    private static byte[] generateBarrelAlbedo() {
        int w = 64, h = 64;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                boolean cap = y < 8 || y >= 56;
                boolean rib = (y >= 18 && y <= 21) || (y >= 42 && y <= 45);
                boolean hazardStripe = y >= 28 && y <= 35 && ((x / 6) % 2 == 0);
                int r, g, b;
                if (cap || rib) {
                    r = 68; g = 74; b = 82;
                } else if (hazardStripe) {
                    r = 235; g = 185; b = 40;
                } else {
                    r = 185; g = 42; b = 38;
                }
                rgba[i] = (byte) r;
                rgba[i + 1] = (byte) g;
                rgba[i + 2] = (byte) b;
                rgba[i + 3] = (byte) 255;
            }
        }
        return rgba;
    }

    private static final class ByteWriter {
        private byte[] buf = new byte[2048];
        private int pos = 0;

        int position() {
            return pos;
        }

        private void ensure(int extra) {
            if (pos + extra > buf.length) {
                byte[] next = new byte[Math.max(buf.length * 2, pos + extra + 1024)];
                System.arraycopy(buf, 0, next, 0, pos);
                buf = next;
            }
        }

        void writeZeroBytes(int count) {
            ensure(count);
            pos += count;
        }

        void writeByte(byte b) {
            ensure(1);
            buf[pos++] = b;
        }

        void writeShort(short v) {
            ensure(2);
            buf[pos++] = (byte) (v & 0xFF);
            buf[pos++] = (byte) ((v >>> 8) & 0xFF);
        }

        void writeInt(int v) {
            ensure(4);
            buf[pos++] = (byte) (v & 0xFF);
            buf[pos++] = (byte) ((v >>> 8) & 0xFF);
            buf[pos++] = (byte) ((v >>> 16) & 0xFF);
            buf[pos++] = (byte) ((v >>> 24) & 0xFF);
        }

        void writeFloat(float v) {
            writeInt(Float.floatToRawIntBits(v));
        }

        int writeCString(String s) {
            int start = pos;
            byte[] utf = s.getBytes(StandardCharsets.UTF_8);
            ensure(utf.length + 1);
            System.arraycopy(utf, 0, buf, pos, utf.length);
            pos += utf.length;
            buf[pos++] = 0;
            return start;
        }

        void patchInt(int at, int v) {
            buf[at] = (byte) (v & 0xFF);
            buf[at + 1] = (byte) ((v >>> 8) & 0xFF);
            buf[at + 2] = (byte) ((v >>> 16) & 0xFF);
            buf[at + 3] = (byte) ((v >>> 24) & 0xFF);
        }

        void patchFloat(int at, float v) {
            patchInt(at, Float.floatToRawIntBits(v));
        }

        void patchFixedString(int at, String s, int maxLen) {
            byte[] utf = s.getBytes(StandardCharsets.UTF_8);
            int len = Math.min(utf.length, maxLen - 1);
            System.arraycopy(utf, 0, buf, at, len);
            buf[at + len] = 0;
        }

        byte[] toByteArray() {
            byte[] out = new byte[pos];
            System.arraycopy(buf, 0, out, 0, pos);
            return out;
        }
    }
}
