package com.gmodmodels.source.builtin;

import com.gmodmodels.source.model.JiggleBoneParams;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vtf.VtfParser;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Programmatically generates a genuine, spec-compliant binary Source Engine asset bundle
 * ({@code .mdl} v48, {@code .vvd} v4, {@code .dx90.vtx} v7, {@code .vmt}, and {@code .vtf} v7.3)
 * for {@code builtin:gmod_test_dummy}.
 *
 * <p>Includes:
 * <ul>
 *   <li>24-bone {@code ValveBiped.Bip01_*} skeleton + 1 spring jigglebone ({@code jiggle_antenna})</li>
 *   <li>Attachments {@code anim_attachment_RH}, {@code anim_attachment_LH}, and {@code eyes}</li>
 *   <li>Smooth-shaded humanoid geometry with 2 optional bodygroups ({@code headgear}, {@code backpack})</li>
 *   <li>3 skins ({@code Classic}, {@code Stealth}, {@code PlayerColor Tintable})</li>
 *   <li>3 facial flexes ({@code blink}, {@code smile}, {@code brow_angry}) with IEEE-754 float16 deltas</li>
 *   <li>2 embedded {@code .mdl} sequences ({@code idle}, {@code wave}) with RLE bone tracks</li>
 *   <li>DXT5 and RGBA8888 VTF textures (albedo, normal, phong exponent, lightwarp, selfillum mask)</li>
 * </ul>
 */
public final class BuiltinTestModelGenerator {
    private static final int CHECKSUM = 0x474D4F44; // "GMOD"
    private static volatile Map<String, byte[]> cachedBundle;

    private BuiltinTestModelGenerator() {
    }

    public static Map<String, byte[]> generateBundle() {
        Map<String, byte[]> existing = cachedBundle;
        if (existing != null) {
            return existing;
        }
        synchronized (BuiltinTestModelGenerator.class) {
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

        List<BoneDef> bones = buildSkeleton();
        BuiltGeometry geo = buildGeometry();

        byte[] vvd = buildVvd(geo);
        byte[] vtx = buildVtx(geo);
        byte[] mdl = buildMdl(bones, geo);

        files.put("models/builtin/gmod_test_dummy.mdl", mdl);
        files.put("models/builtin/gmod_test_dummy.vvd", vvd);
        files.put("models/builtin/gmod_test_dummy.dx90.vtx", vtx);

        // Materials (.vmt)
        files.put("materials/models/builtin/gmod_test_dummy/suit_classic.vmt", """
                "VertexLitGeneric"
                {
                    "$basetexture" "models/builtin/gmod_test_dummy/suit_albedo"
                    "$bumpmap" "models/builtin/gmod_test_dummy/suit_normal"
                    "$phongexponenttexture" "models/builtin/gmod_test_dummy/suit_phongexp"
                    "$lightwarptexture" "models/builtin/gmod_test_dummy/lightwarp"
                    "$halflambert" "1"
                    "$phong" "1"
                    "$phongboost" "1.4"
                    "$phongfresnelranges" "[0.15 0.55 1.0]"
                    "$rimlight" "1"
                    "$rimlightexponent" "4.0"
                    "$rimlightboost" "0.8"
                }
                """.getBytes(StandardCharsets.UTF_8));

        files.put("materials/models/builtin/gmod_test_dummy/suit_stealth.vmt", """
                "VertexLitGeneric"
                {
                    "$basetexture" "models/builtin/gmod_test_dummy/suit_stealth"
                    "$bumpmap" "models/builtin/gmod_test_dummy/suit_normal"
                    "$phongexponenttexture" "models/builtin/gmod_test_dummy/suit_phongexp"
                    "$lightwarptexture" "models/builtin/gmod_test_dummy/lightwarp"
                    "$halflambert" "1"
                    "$phong" "1"
                    "$phongboost" "1.8"
                    "$phongfresnelranges" "[0.2 0.6 1.0]"
                    "$rimlight" "1"
                    "$rimlightexponent" "5.0"
                    "$rimlightboost" "1.1"
                }
                """.getBytes(StandardCharsets.UTF_8));

        files.put("materials/models/builtin/gmod_test_dummy/suit_playercolor.vmt", """
                "VertexLitGeneric"
                {
                    "$basetexture" "models/builtin/gmod_test_dummy/suit_albedo"
                    "$bumpmap" "models/builtin/gmod_test_dummy/suit_normal"
                    "$phongexponenttexture" "models/builtin/gmod_test_dummy/suit_phongexp"
                    "$lightwarptexture" "models/builtin/gmod_test_dummy/lightwarp"
                    "$halflambert" "1"
                    "$phong" "1"
                    "$phongboost" "1.5"
                    "$phongfresnelranges" "[0.15 0.55 1.0]"
                    "$blendtintbybasealpha" "1"
                    "$color2" "{255 255 255}"
                    "Proxies"
                    {
                        "PlayerColor"
                        {
                            "resultVar" "$color2"
                        }
                    }
                }
                """.getBytes(StandardCharsets.UTF_8));

        files.put("materials/models/builtin/gmod_test_dummy/visor.vmt", """
                "VertexLitGeneric"
                {
                    "$basetexture" "models/builtin/gmod_test_dummy/visor_albedo"
                    "$selfillum" "1"
                    "$selfillummask" "models/builtin/gmod_test_dummy/visor_selfillum"
                    "$selfillumtint" "[0.8 1.0 1.2]"
                    "$phong" "1"
                    "$phongexponent" "32"
                    "$phongboost" "2.5"
                    "$phongfresnelranges" "[0.2 0.7 1.0]"
                }
                """.getBytes(StandardCharsets.UTF_8));

        // Textures (.vtf)
        files.put("materials/models/builtin/gmod_test_dummy/suit_albedo.vtf",
                encodeVtfDxt5(64, 64, generateSuitAlbedo(false)));
        files.put("materials/models/builtin/gmod_test_dummy/suit_stealth.vtf",
                encodeVtfDxt5(64, 64, generateSuitAlbedo(true)));
        files.put("materials/models/builtin/gmod_test_dummy/suit_normal.vtf",
                encodeVtfRgba8888(64, 64, generateSuitNormalMap()));
        files.put("materials/models/builtin/gmod_test_dummy/suit_phongexp.vtf",
                encodeVtfRgba8888(64, 64, generatePhongExponentMap()));
        files.put("materials/models/builtin/gmod_test_dummy/lightwarp.vtf",
                encodeVtfRgba8888(64, 4, generateLightwarp()));
        files.put("materials/models/builtin/gmod_test_dummy/visor_albedo.vtf",
                encodeVtfRgba8888(32, 32, generateVisorAlbedo()));
        files.put("materials/models/builtin/gmod_test_dummy/visor_selfillum.vtf",
                encodeVtfRgba8888(32, 32, generateVisorMask()));

        return files;
    }

    // -------------------------------------------------------------------------
    // Skeleton definition (24 bones, Source Z-up, facing +X)
    // -------------------------------------------------------------------------

    private record BoneDef(
            String name,
            int parent,
            float px, float py, float pz,
            float wx, float wy, float wz,
            boolean isJiggle
    ) {
    }

    private static List<BoneDef> buildSkeleton() {
        List<BoneDef> list = new ArrayList<>(24);
        addBone(list, "ValveBiped.Bip01_Pelvis", -1, 0, 0, 38, false);
        addBone(list, "ValveBiped.Bip01_Spine", 0, 0, 0, 5, false);
        addBone(list, "ValveBiped.Bip01_Spine1", 1, 0, 0, 5, false);
        addBone(list, "ValveBiped.Bip01_Spine2", 2, 0, 0, 6, false);
        addBone(list, "ValveBiped.Bip01_Spine4", 3, 0, 0, 6, false);
        addBone(list, "ValveBiped.Bip01_Neck1", 4, 0, 0, 4, false);
        addBone(list, "ValveBiped.Bip01_Head1", 5, 0, 0, 4, false);
        addBone(list, "jiggle_antenna", 6, -2, 0, 9, true);

        addBone(list, "ValveBiped.Bip01_L_Clavicle", 4, 0, 3, -1, false);
        addBone(list, "ValveBiped.Bip01_L_UpperArm", 8, 0, 5, 0, false);
        addBone(list, "ValveBiped.Bip01_L_Forearm", 9, 0, 10, 0, false);
        addBone(list, "ValveBiped.Bip01_L_Hand", 10, 0, 9, 0, false);

        addBone(list, "ValveBiped.Bip01_R_Clavicle", 4, 0, -3, -1, false);
        addBone(list, "ValveBiped.Bip01_R_UpperArm", 12, 0, -5, 0, false);
        addBone(list, "ValveBiped.Bip01_R_Forearm", 13, 0, -10, 0, false);
        addBone(list, "ValveBiped.Bip01_R_Hand", 14, 0, -9, 0, false);

        addBone(list, "ValveBiped.Bip01_L_Thigh", 0, 0, 4, -2, false);
        addBone(list, "ValveBiped.Bip01_L_Calf", 16, 0, 0, -17, false);
        addBone(list, "ValveBiped.Bip01_L_Foot", 17, 0, 0, -17, false);
        addBone(list, "ValveBiped.Bip01_L_Toe0", 18, 4, 0, -2, false);

        addBone(list, "ValveBiped.Bip01_R_Thigh", 0, 0, -4, -2, false);
        addBone(list, "ValveBiped.Bip01_R_Calf", 20, 0, 0, -17, false);
        addBone(list, "ValveBiped.Bip01_R_Foot", 21, 0, 0, -17, false);
        addBone(list, "ValveBiped.Bip01_R_Toe0", 22, 4, 0, -2, false);
        return list;
    }

    private static void addBone(List<BoneDef> list, String name, int parent, float px, float py, float pz, boolean jiggle) {
        float wx = px;
        float wy = py;
        float wz = pz;
        if (parent >= 0) {
            BoneDef p = list.get(parent);
            wx += p.wx;
            wy += p.wy;
            wz += p.wz;
        }
        list.add(new BoneDef(name, parent, px, py, pz, wx, wy, wz, jiggle));
    }

    // -------------------------------------------------------------------------
    // Procedural smooth-shaded humanoid geometry
    // -------------------------------------------------------------------------

    private record Vertex(
            float x, float y, float z,
            float nx, float ny, float nz,
            float u, float v,
            float tx, float ty, float tz, float tw,
            int bone0, int bone1, float w0, float w1,
            int flexTag // 0=none, 1=eye, 2=cheek, 3=brow
    ) {
    }

    private record FlexDeltaDef(
            int origMeshVertId,
            float dx, float dy, float dz,
            float ndx, float ndy, float ndz
    ) {
    }

    private record FlexDef(String name, List<FlexDeltaDef> deltas) {
    }

    private static final class MeshBuilder {
        final int materialIndex;
        final List<Vertex> vertices = new ArrayList<>();
        final List<Integer> cwTriangles = new ArrayList<>();
        final List<FlexDef> flexes = new ArrayList<>();
        int vertexOffsetInModel;

        MeshBuilder(int materialIndex) {
            this.materialIndex = materialIndex;
        }

        void addUvSphere(
                float cx, float cy, float cz,
                float rx, float ry, float rz,
                int stacks, int slices,
                int bone0, int bone1, float w0, float w1,
                boolean tagFacialFeatures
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
                    Vector3f n = new Vector3f(nx / Math.max(rx, 0.1f), ny / Math.max(ry, 0.1f), nz / Math.max(rz, 0.1f)).normalize();
                    Vector3f tan = new Vector3f(-ny, nx, 0.0f);
                    if (tan.lengthSquared() < 1e-4f) {
                        tan.set(1.0f, 0.0f, 0.0f);
                    } else {
                        tan.normalize();
                    }
                    int tag = 0;
                    if (tagFacialFeatures && n.x > 0.35f) {
                        if (pz > cz + rz * 0.28f) {
                            tag = 3; // brow
                        } else if (pz < cz - rz * 0.12f) {
                            tag = 2; // smile/cheek
                        } else {
                            tag = 1; // eye area
                        }
                    }
                    vertices.add(new Vertex(px, py, pz, n.x, n.y, n.z, u, v, tan.x, tan.y, tan.z, 1.0f, bone0, bone1, w0, w1, tag));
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

        void addTaperedLimb(
                float x0, float y0, float z0, float r0x, float r0y,
                float x1, float y1, float z1, float r1x, float r1y,
                int segments, int rings,
                int bone0, int bone1, float baseWeight0,
                int flexTag
        ) {
            Vector3f axis = new Vector3f(x1 - x0, y1 - y0, z1 - z0);
            float len = axis.length();
            if (len < 1e-4f) {
                return;
            }
            Vector3f dir = new Vector3f(axis).div(len);
            Vector3f ref = Math.abs(dir.z) < 0.9f ? new Vector3f(0, 0, 1) : new Vector3f(1, 0, 0);
            Vector3f sideA = new Vector3f(dir).cross(ref).normalize();
            Vector3f sideB = new Vector3f(dir).cross(sideA).normalize();

            int base = vertices.size();
            for (int r = 0; r <= rings; r++) {
                float t = (float) r / rings;
                float cx = x0 + axis.x * t;
                float cy = y0 + axis.y * t;
                float cz = z0 + axis.z * t;
                float rx = r0x + (r1x - r0x) * t;
                float ry = r0y + (r1y - r0y) * t;
                float w0 = bone1 == bone0 ? 1.0f : (1.0f - t) * baseWeight0 + t * (1.0f - baseWeight0);
                float w1 = 1.0f - w0;

                for (int s = 0; s <= segments; s++) {
                    float u = (float) s / segments;
                    double ang = 2.0 * Math.PI * u;
                    float ca = (float) Math.cos(ang);
                    float sa = (float) Math.sin(ang);

                    Vector3f offset = new Vector3f(sideA).mul(ca * rx).fma(sa * ry, sideB);
                    Vector3f n = new Vector3f(sideA).mul(ca / Math.max(rx, 0.1f))
                            .fma(sa / Math.max(ry, 0.1f), sideB)
                            .normalize();
                    Vector3f tan = new Vector3f(dir);
                    vertices.add(new Vertex(
                            cx + offset.x, cy + offset.y, cz + offset.z,
                            n.x, n.y, n.z,
                            u, t,
                            tan.x, tan.y, tan.z, 1.0f,
                            bone0, bone1, w0, w1,
                            flexTag
                    ));
                }
            }

            int stride = segments + 1;
            for (int r = 0; r < rings; r++) {
                for (int s = 0; s < segments; s++) {
                    int a = base + r * stride + s;
                    int b = base + (r + 1) * stride + s;
                    int c = base + (r + 1) * stride + (s + 1);
                    int d = base + r * stride + (s + 1);
                    // Determine outward winding from actual normal of first triangle
                    addOutwardCwQuad(a, b, c, d);
                }
            }

            // Cap start & end
            int capStartCenter = vertices.size();
            vertices.add(new Vertex(x0, y0, z0, -dir.x, -dir.y, -dir.z, 0.5f, 0.0f, sideA.x, sideA.y, sideA.z, 1.0f, bone0, bone1, 1.0f, 0.0f, flexTag));
            for (int s = 0; s < segments; s++) {
                addOutwardCwTri(capStartCenter, base + s + 1, base + s, new Vector3f(-dir.x, -dir.y, -dir.z));
            }
            int topRingBase = base + rings * stride;
            int capEndCenter = vertices.size();
            vertices.add(new Vertex(x1, y1, z1, dir.x, dir.y, dir.z, 0.5f, 1.0f, sideA.x, sideA.y, sideA.z, 1.0f, bone1, bone0, 1.0f, 0.0f, flexTag));
            for (int s = 0; s < segments; s++) {
                addOutwardCwTri(capEndCenter, topRingBase + s, topRingBase + s + 1, dir);
            }
        }

        void addRoundedBox(
                float cx, float cy, float cz,
                float hx, float hy, float hz,
                int bone,
                int flexTag
        ) {
            float[][] faces = {
                    {1, 0, 0, 0, 1, 0, 0, 0, 1},   // +X
                    {-1, 0, 0, 0, -1, 0, 0, 0, 1}, // -X
                    {0, 1, 0, -1, 0, 0, 0, 0, 1},  // +Y
                    {0, -1, 0, 1, 0, 0, 0, 0, 1},  // -Y
                    {0, 0, 1, 1, 0, 0, 0, 1, 0},   // +Z
                    {0, 0, -1, 1, 0, 0, 0, -1, 0}  // -Z
            };
            for (float[] f : faces) {
                Vector3f n = new Vector3f(f[0], f[1], f[2]);
                Vector3f uAxis = new Vector3f(f[3], f[4], f[5]);
                Vector3f vAxis = new Vector3f(f[6], f[7], f[8]);
                int base = vertices.size();
                float[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
                for (float[] uv : corners) {
                    float su = uv[0] * 2.0f - 1.0f;
                    float sv = uv[1] * 2.0f - 1.0f;
                    float px = cx + n.x * hx + uAxis.x * su * hx + vAxis.x * sv * hx;
                    float py = cy + n.y * hy + uAxis.y * su * hy + vAxis.y * sv * hy;
                    float pz = cz + n.z * hz + uAxis.z * su * hz + vAxis.z * sv * hz;
                    vertices.add(new Vertex(px, py, pz, n.x, n.y, n.z, uv[0], uv[1],
                            uAxis.x, uAxis.y, uAxis.z, 1.0f, bone, bone, 1.0f, 0.0f, flexTag));
                }
                addOutwardCwTri(base, base + 1, base + 2, n);
                addOutwardCwTri(base, base + 2, base + 3, n);
            }
        }

        private void addOutwardCwQuad(int a, int b, int c, int d) {
            Vertex va = vertices.get(a);
            Vector3f avgN = new Vector3f(va.nx, va.ny, va.nz);
            addOutwardCwTri(a, b, c, avgN);
            addOutwardCwTri(a, c, d, avgN);
        }

        private void addOutwardCwTri(int i0, int i1, int i2, Vector3f expectedOutwardNormal) {
            Vertex v0 = vertices.get(i0);
            Vertex v1 = vertices.get(i1);
            Vertex v2 = vertices.get(i2);
            Vector3f e1 = new Vector3f(v1.x - v0.x, v1.y - v0.y, v1.z - v0.z);
            Vector3f e2 = new Vector3f(v2.x - v0.x, v2.y - v0.y, v2.z - v0.z);
            Vector3f ccwN = e1.cross(e2);
            // Remember: VtxParser flips (a, b, c) -> (a, c, b) to produce OpenGL CCW!
            // So we emit CW in VTX so after VtxParser's flip, CCW normal aligns with expectedOutwardNormal.
            if (ccwN.dot(expectedOutwardNormal) >= 0.0f) {
                addCwTri(i0, i2, i1);
            } else {
                addCwTri(i0, i1, i2);
            }
        }

        private void addCwTri(int i0, int i1, int i2) {
            cwTriangles.add(i0);
            cwTriangles.add(i1);
            cwTriangles.add(i2);
        }

        void buildHeadFlexes() {
            List<FlexDeltaDef> blink = new ArrayList<>();
            List<FlexDeltaDef> smile = new ArrayList<>();
            List<FlexDeltaDef> browAngry = new ArrayList<>();
            for (int i = 0; i < vertices.size(); i++) {
                Vertex v = vertices.get(i);
                if (v.flexTag == 1) {
                    blink.add(new FlexDeltaDef(i, 0.2f, 0.0f, -0.9f, 0.0f, 0.0f, -0.25f));
                } else if (v.flexTag == 2) {
                    float sideSign = v.y >= 0 ? 1.0f : -1.0f;
                    smile.add(new FlexDeltaDef(i, 0.25f, sideSign * 0.45f, 0.55f, 0.0f, sideSign * 0.15f, 0.15f));
                } else if (v.flexTag == 3) {
                    float inward = v.y >= 0 ? -0.35f : 0.35f;
                    browAngry.add(new FlexDeltaDef(i, 0.2f, inward, -0.65f, 0.0f, 0.0f, -0.2f));
                }
            }
            if (!blink.isEmpty()) {
                flexes.add(new FlexDef("blink", blink));
            }
            if (!smile.isEmpty()) {
                flexes.add(new FlexDef("smile", smile));
            }
            if (!browAngry.isEmpty()) {
                flexes.add(new FlexDef("brow_angry", browAngry));
            }
        }
    }

    private static final class SubModelBuilder {
        final String name;
        final List<MeshBuilder> meshes = new ArrayList<>();
        int vertexBaseInVvd;
        int totalVertices;

        SubModelBuilder(String name) {
            this.name = name;
        }
    }

    private static final class BodyPartBuilder {
        final String name;
        final int base;
        final List<SubModelBuilder> subModels = new ArrayList<>();

        BodyPartBuilder(String name, int base) {
            this.name = name;
            this.base = base;
        }
    }

    private record BuiltGeometry(
            List<BodyPartBuilder> bodyParts,
            List<Vertex> allVertices,
            List<String> flexDescNames
    ) {
    }

    private static BuiltGeometry buildGeometry() {
        List<BodyPartBuilder> bodyParts = new ArrayList<>();

        // Bodypart 0: body (reference humanoid)
        BodyPartBuilder bodyBp = new BodyPartBuilder("body", 1);
        SubModelBuilder bodySub = new SubModelBuilder("reference");
        MeshBuilder suitMesh = new MeshBuilder(0);
        MeshBuilder visorEyeMesh = new MeshBuilder(3);

        // Torso & Pelvis
        suitMesh.addTaperedLimb(0, 0, 36, 4.8f, 6.2f, 0, 0, 58, 5.4f, 7.6f, 12, 4, 0, 3, 0.85f, 0);
        // Neck & Head
        suitMesh.addTaperedLimb(0, 0, 58, 2.5f, 2.5f, 0, 0, 64, 2.4f, 2.4f, 8, 1, 5, 6, 0.6f, 0);
        suitMesh.addUvSphere(0, 0, 68.5f, 5.0f, 4.6f, 5.4f, 10, 14, 6, 6, 1.0f, 0.0f, true);
        // Jiggle antenna on head
        suitMesh.addTaperedLimb(-2, 0, 73, 0.7f, 0.7f, -2.5f, 0, 82, 0.35f, 0.35f, 6, 3, 6, 7, 0.8f, 0);
        suitMesh.addUvSphere(-2.5f, 0, 82.5f, 0.9f, 0.9f, 0.9f, 6, 8, 7, 7, 1.0f, 0.0f, false);

        // Left Arm (Clavicle -> UpperArm -> Forearm -> Hand)
        suitMesh.addTaperedLimb(0, 5.5f, 56, 2.5f, 2.5f, 0, 15.5f, 56, 2.1f, 2.1f, 8, 2, 9, 10, 0.85f, 0);
        suitMesh.addTaperedLimb(0, 15.5f, 56, 2.0f, 2.0f, 0, 26.5f, 56, 1.7f, 1.7f, 8, 2, 10, 11, 0.85f, 0);
        suitMesh.addRoundedBox(0, 28.5f, 56, 1.5f, 2.2f, 1.2f, 11, 0);

        // Right Arm
        suitMesh.addTaperedLimb(0, -5.5f, 56, 2.5f, 2.5f, 0, -15.5f, 56, 2.1f, 2.1f, 8, 2, 13, 14, 0.85f, 0);
        suitMesh.addTaperedLimb(0, -15.5f, 56, 2.0f, 2.0f, 0, -26.5f, 56, 1.7f, 1.7f, 8, 2, 14, 15, 0.85f, 0);
        suitMesh.addRoundedBox(0, -28.5f, 56, 1.5f, 2.2f, 1.2f, 15, 0);

        // Left Leg
        suitMesh.addTaperedLimb(0, 4.0f, 36, 3.1f, 3.1f, 0, 4.0f, 19, 2.5f, 2.5f, 8, 2, 16, 17, 0.85f, 0);
        suitMesh.addTaperedLimb(0, 4.0f, 19, 2.4f, 2.4f, 0, 4.0f, 2.5f, 2.1f, 2.1f, 8, 2, 17, 18, 0.85f, 0);
        suitMesh.addRoundedBox(2.2f, 4.0f, 1.4f, 4.0f, 2.2f, 1.4f, 19, 0);

        // Right Leg
        suitMesh.addTaperedLimb(0, -4.0f, 36, 3.1f, 3.1f, 0, -4.0f, 19, 2.5f, 2.5f, 8, 2, 20, 21, 0.85f, 0);
        suitMesh.addTaperedLimb(0, -4.0f, 19, 2.4f, 2.4f, 0, -4.0f, 2.5f, 2.1f, 2.1f, 8, 2, 21, 22, 0.85f, 0);
        suitMesh.addRoundedBox(2.2f, -4.0f, 1.4f, 4.0f, 2.2f, 1.4f, 23, 0);

        // Facial flexes on head mesh + eyes
        suitMesh.buildHeadFlexes();

        // Glowing eyes strip (material 3)
        visorEyeMesh.addRoundedBox(4.7f, 1.6f, 69.2f, 0.6f, 1.1f, 0.7f, 6, 1);
        visorEyeMesh.addRoundedBox(4.7f, -1.6f, 69.2f, 0.6f, 1.1f, 0.7f, 6, 1);
        visorEyeMesh.buildHeadFlexes();

        bodySub.meshes.add(suitMesh);
        bodySub.meshes.add(visorEyeMesh);
        bodyBp.subModels.add(bodySub);
        bodyParts.add(bodyBp);

        // Bodypart 1: headgear (None / Visor Helmet)
        BodyPartBuilder headgearBp = new BodyPartBuilder("headgear", 1);
        headgearBp.subModels.add(new SubModelBuilder("none"));
        SubModelBuilder helmetSub = new SubModelBuilder("visor_helmet");
        MeshBuilder helmetShell = new MeshBuilder(0);
        helmetShell.addRoundedBox(-0.6f, 0, 72.8f, 5.4f, 5.1f, 2.2f, 6, 0);
        helmetShell.addRoundedBox(0.5f, 4.8f, 68.5f, 2.2f, 0.8f, 2.4f, 6, 0);
        helmetShell.addRoundedBox(0.5f, -4.8f, 68.5f, 2.2f, 0.8f, 2.4f, 6, 0);
        MeshBuilder helmetVisor = new MeshBuilder(3);
        helmetVisor.addRoundedBox(4.8f, 0, 69.2f, 0.8f, 4.3f, 1.7f, 6, 0);
        helmetSub.meshes.add(helmetShell);
        helmetSub.meshes.add(helmetVisor);
        headgearBp.subModels.add(helmetSub);
        bodyParts.add(headgearBp);

        // Bodypart 2: backpack (None / Tech Pack)
        BodyPartBuilder packBp = new BodyPartBuilder("backpack", 1);
        packBp.subModels.add(new SubModelBuilder("none"));
        SubModelBuilder techPackSub = new SubModelBuilder("tech_pack");
        MeshBuilder packBody = new MeshBuilder(0);
        packBody.addRoundedBox(-6.5f, 0, 48, 2.6f, 4.6f, 6.2f, 3, 0);
        MeshBuilder packCore = new MeshBuilder(3);
        packCore.addRoundedBox(-9.1f, 0, 48.5f, 0.5f, 1.5f, 3.2f, 3, 0);
        techPackSub.meshes.add(packBody);
        techPackSub.meshes.add(packCore);
        packBp.subModels.add(techPackSub);
        bodyParts.add(packBp);

        // Assign VVD vertex indices
        List<Vertex> allVerts = new ArrayList<>();
        for (BodyPartBuilder bp : bodyParts) {
            for (SubModelBuilder sub : bp.subModels) {
                sub.vertexBaseInVvd = allVerts.size();
                int subCount = 0;
                for (MeshBuilder mesh : sub.meshes) {
                    mesh.vertexOffsetInModel = subCount;
                    allVerts.addAll(mesh.vertices);
                    subCount += mesh.vertices.size();
                }
                sub.totalVertices = subCount;
            }
        }

        return new BuiltGeometry(bodyParts, allVerts, List.of("blink", "smile", "brow_angry"));
    }

    // -------------------------------------------------------------------------
    // VVD v4 writer
    // -------------------------------------------------------------------------

    private static byte[] buildVvd(BuiltGeometry geo) {
        int n = geo.allVertices().size();
        int vertexDataStart = 64;
        int tangentDataStart = vertexDataStart + n * 48;
        int totalSize = tangentDataStart + n * 16;

        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, 0x56534449); // "IDSV"
        buf.putInt(4, 4);
        buf.putInt(8, CHECKSUM);
        buf.putInt(12, 1); // numLODs
        buf.putInt(16, n); // numLODVertexes[0]
        buf.putInt(48, 0); // numFixups
        buf.putInt(52, 64);
        buf.putInt(56, vertexDataStart);
        buf.putInt(60, tangentDataStart);

        for (int i = 0; i < n; i++) {
            Vertex v = geo.allVertices().get(i);
            int vOff = vertexDataStart + i * 48;
            buf.putFloat(vOff, v.w0);
            buf.putFloat(vOff + 4, v.w1);
            buf.putFloat(vOff + 8, 0.0f);
            buf.put(vOff + 12, (byte) v.bone0);
            buf.put(vOff + 13, (byte) v.bone1);
            buf.put(vOff + 14, (byte) 0);
            buf.put(vOff + 15, (byte) (v.w1 > 0.0f ? 2 : 1));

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

    // -------------------------------------------------------------------------
    // VTX v7 writer (.dx90.vtx, packed structs)
    // -------------------------------------------------------------------------

    private static byte[] buildVtx(BuiltGeometry geo) {
        ByteWriter w = new ByteWriter();
        // FileHeader_t (36 bytes)
        w.writeInt(7);         // version
        w.writeInt(0);         // vertCacheSize
        w.writeShort((short) 0);
        w.writeShort((short) 0);
        w.writeInt(2);         // maxBonesPerVertex
        w.writeInt(CHECKSUM);  // checkSum
        w.writeInt(1);         // numLODs
        w.writeInt(0);         // materialReplacementListOffset
        w.writeInt(geo.bodyParts().size());
        int bodyPartOffsetPos = w.position();
        w.writeInt(36);        // bodyPartOffset

        int bpStart = w.position();
        w.patchInt(bodyPartOffsetPos, bpStart);

        int[] bpModelOffPatch = new int[geo.bodyParts().size()];
        for (int bpIdx = 0; bpIdx < geo.bodyParts().size(); bpIdx++) {
            BodyPartBuilder bp = geo.bodyParts().get(bpIdx);
            w.writeInt(bp.subModels.size());
            bpModelOffPatch[bpIdx] = w.position();
            w.writeInt(0);
        }

        for (int bpIdx = 0; bpIdx < geo.bodyParts().size(); bpIdx++) {
            BodyPartBuilder bp = geo.bodyParts().get(bpIdx);
            int bpHeaderPos = bpStart + bpIdx * 8;
            int modelsStart = w.position();
            w.patchInt(bpModelOffPatch[bpIdx], modelsStart - bpHeaderPos);

            int[] modelLodOffPatch = new int[bp.subModels.size()];
            for (int mIdx = 0; mIdx < bp.subModels.size(); mIdx++) {
                w.writeInt(1); // numLODs
                modelLodOffPatch[mIdx] = w.position();
                w.writeInt(0);
            }

            for (int mIdx = 0; mIdx < bp.subModels.size(); mIdx++) {
                SubModelBuilder sub = bp.subModels.get(mIdx);
                int mHeaderPos = modelsStart + mIdx * 8;
                int lodStart = w.position();
                w.patchInt(modelLodOffPatch[mIdx], lodStart - mHeaderPos);

                // ModelLODHeader_t (12 bytes)
                w.writeInt(sub.meshes.size());
                int lodMeshOffPatch = w.position();
                w.writeInt(0);
                w.writeFloat(0.0f);

                if (sub.meshes.isEmpty()) {
                    continue;
                }
                int meshesStart = w.position();
                w.patchInt(lodMeshOffPatch, meshesStart - lodStart);

                int[] meshSgOffPatch = new int[sub.meshes.size()];
                for (int meshIdx = 0; meshIdx < sub.meshes.size(); meshIdx++) {
                    w.writeInt(1); // numStripGroups
                    meshSgOffPatch[meshIdx] = w.position();
                    w.writeInt(0);
                    w.writeByte((byte) 0);
                }

                for (int meshIdx = 0; meshIdx < sub.meshes.size(); meshIdx++) {
                    MeshBuilder mesh = sub.meshes.get(meshIdx);
                    int meshHeaderPos = meshesStart + meshIdx * 9;
                    int sgPos = w.position();
                    w.patchInt(meshSgOffPatch[meshIdx], sgPos - meshHeaderPos);

                    int numVerts = mesh.vertices.size();
                    int numIndices = mesh.cwTriangles.size();
                    int numStrips = 1;

                    // StripGroupHeader_t (25 bytes)
                    int vertOff = 25;
                    int indexOff = vertOff + numVerts * 9;
                    int stripOff = indexOff + numIndices * 2;
                    w.writeInt(numVerts);
                    w.writeInt(vertOff);
                    w.writeInt(numIndices);
                    w.writeInt(indexOff);
                    w.writeInt(numStrips);
                    w.writeInt(stripOff);
                    w.writeByte((byte) 0);

                    // Vertex_t (9 bytes each)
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

                    // Indices
                    for (int idx : mesh.cwTriangles) {
                        w.writeShort((short) idx);
                    }

                    // StripHeader_t (27 bytes)
                    w.writeInt(numIndices);
                    w.writeInt(0);
                    w.writeInt(numVerts);
                    w.writeInt(0);
                    w.writeShort((short) 1);
                    w.writeByte((byte) 0x01); // STRIP_IS_TRILIST
                    w.writeInt(0);
                    w.writeInt(27);
                }
            }
        }
        return w.toByteArray();
    }

    // -------------------------------------------------------------------------
    // MDL v48 writer
    // -------------------------------------------------------------------------

    private static byte[] buildMdl(List<BoneDef> bones, BuiltGeometry geo) {
        ByteWriter w = new ByteWriter();
        // Reserve 408 bytes for studiohdr_t
        w.writeZeroBytes(408);

        // 1. Bones (216 bytes each)
        int boneIndex = w.position();
        int[] boneNamePatch = new int[bones.size()];
        int[] boneProcPatch = new int[bones.size()];
        for (int i = 0; i < bones.size(); i++) {
            BoneDef b = bones.get(i);
            int bStart = w.position();
            boneNamePatch[i] = bStart;
            w.writeInt(0); // sznameindex
            w.writeInt(b.parent);
            for (int c = 0; c < 6; c++) {
                w.writeInt(-1);
            }
            w.writeFloat(b.px);
            w.writeFloat(b.py);
            w.writeFloat(b.pz);
            w.writeFloat(0.0f);
            w.writeFloat(0.0f);
            w.writeFloat(0.0f);
            w.writeFloat(1.0f); // identity quat
            w.writeFloat(0.0f);
            w.writeFloat(0.0f);
            w.writeFloat(0.0f); // rot
            w.writeFloat(1.0f);
            w.writeFloat(1.0f);
            w.writeFloat(1.0f); // posscale
            w.writeFloat(0.01f);
            w.writeFloat(0.01f);
            w.writeFloat(0.01f); // rotscale (used for RLE animations!)

            // poseToBone (row-major 3x4 = inverse of world translation)
            w.writeFloat(1); w.writeFloat(0); w.writeFloat(0); w.writeFloat(-b.wx);
            w.writeFloat(0); w.writeFloat(1); w.writeFloat(0); w.writeFloat(-b.wy);
            w.writeFloat(0); w.writeFloat(0); w.writeFloat(1); w.writeFloat(-b.wz);

            // qAlignment
            w.writeFloat(0); w.writeFloat(0); w.writeFloat(0); w.writeFloat(1);
            w.writeInt(0x10); // flags (BONE_USED_BY_VERTEX_LOD0)
            w.writeInt(b.isJiggle ? 5 : 0); // proctype
            boneProcPatch[i] = w.position();
            w.writeInt(0); // procindex
            w.writeInt(0); // physicsbone
            w.writeInt(0); // surfacepropidx
            w.writeInt(0); // contents
            w.writeZeroBytes(32); // unused[8]
        }
        for (int i = 0; i < bones.size(); i++) {
            BoneDef b = bones.get(i);
            int bStart = boneIndex + i * 216;
            int namePos = w.writeCString(b.name);
            w.patchInt(boneNamePatch[i], namePos - bStart);
            if (b.isJiggle) {
                int jPos = w.position();
                w.patchInt(boneProcPatch[i], jPos - bStart);
                writeJiggleParams(w);
            }
        }

        // 2. Flex descriptors
        int flexDescCount = geo.flexDescNames().size();
        int flexDescIndex = w.position();
        w.writeZeroBytes(flexDescCount * 4);
        for (int i = 0; i < flexDescCount; i++) {
            int entryPos = flexDescIndex + i * 4;
            int strPos = w.writeCString(geo.flexDescNames().get(i));
            w.patchInt(entryPos, strPos - entryPos);
        }

        // 3. Bodyparts -> Models -> Meshes -> Flexes
        int bodyPartIndex = w.position();
        int bpCount = geo.bodyParts().size();
        w.writeZeroBytes(bpCount * 16);
        for (int bpIdx = 0; bpIdx < bpCount; bpIdx++) {
            BodyPartBuilder bp = geo.bodyParts().get(bpIdx);
            int bpOff = bodyPartIndex + bpIdx * 16;
            int bpNamePos = w.writeCString(bp.name);
            w.patchInt(bpOff, bpNamePos - bpOff);
            w.patchInt(bpOff + 4, bp.subModels.size());
            w.patchInt(bpOff + 8, bp.base);

            int modelsStart = w.position();
            w.patchInt(bpOff + 12, modelsStart - bpOff);
            w.writeZeroBytes(bp.subModels.size() * 148);

            for (int mIdx = 0; mIdx < bp.subModels.size(); mIdx++) {
                SubModelBuilder sub = bp.subModels.get(mIdx);
                int mOff = modelsStart + mIdx * 148;
                w.patchFixedString(mOff, sub.name, 64);
                w.patchInt(mOff + 72, sub.meshes.size());
                w.patchInt(mOff + 80, sub.totalVertices);
                w.patchInt(mOff + 84, sub.vertexBaseInVvd * 48);
                w.patchInt(mOff + 88, sub.vertexBaseInVvd * 16);

                if (sub.meshes.isEmpty()) {
                    continue;
                }
                int meshesStart = w.position();
                w.patchInt(mOff + 76, meshesStart - mOff);
                w.writeZeroBytes(sub.meshes.size() * 116);

                for (int meshIdx = 0; meshIdx < sub.meshes.size(); meshIdx++) {
                    MeshBuilder mesh = sub.meshes.get(meshIdx);
                    int meshOff = meshesStart + meshIdx * 116;
                    w.patchInt(meshOff, mesh.materialIndex);
                    w.patchInt(meshOff + 4, mOff - meshOff);
                    w.patchInt(meshOff + 8, mesh.vertices.size());
                    w.patchInt(meshOff + 12, mesh.vertexOffsetInModel);
                    w.patchInt(meshOff + 16, mesh.flexes.size());

                    if (!mesh.flexes.isEmpty()) {
                        int flexesStart = w.position();
                        w.patchInt(meshOff + 20, flexesStart - meshOff);
                        w.writeZeroBytes(mesh.flexes.size() * 60);

                        for (int fIdx = 0; fIdx < mesh.flexes.size(); fIdx++) {
                            FlexDef fd = mesh.flexes.get(fIdx);
                            int fOff = flexesStart + fIdx * 60;
                            int descIdx = geo.flexDescNames().indexOf(fd.name());
                            w.patchInt(fOff, Math.max(0, descIdx));
                            w.patchFloat(fOff + 12, 1.0f);
                            w.patchFloat(fOff + 16, 1.0f);
                            w.patchInt(fOff + 20, fd.deltas().size());
                            int vertStart = w.position();
                            w.patchInt(fOff + 24, vertStart - fOff);

                            for (FlexDeltaDef d : fd.deltas()) {
                                w.writeShort((short) d.origMeshVertId);
                                w.writeByte((byte) 1);
                                w.writeByte((byte) 0);
                                w.writeShort(floatToFloat16(d.dx));
                                w.writeShort(floatToFloat16(d.dy));
                                w.writeShort(floatToFloat16(d.dz));
                                w.writeShort(floatToFloat16(d.ndx));
                                w.writeShort(floatToFloat16(d.ndy));
                                w.writeShort(floatToFloat16(d.ndz));
                            }
                        }
                    }
                }
            }
        }

        // 4. Textures (4 materials) & TextureDirs & Skins (3 families)
        List<String> texNames = List.of("suit_classic", "suit_stealth", "suit_playercolor", "visor");
        int textureIndex = w.position();
        w.writeZeroBytes(texNames.size() * 64);
        for (int i = 0; i < texNames.size(); i++) {
            int tOff = textureIndex + i * 64;
            int strPos = w.writeCString(texNames.get(i));
            w.patchInt(tOff, strPos - tOff);
        }

        int cdTextureIndex = w.position();
        w.writeZeroBytes(4);
        int dirPos = w.writeCString("models/builtin/gmod_test_dummy/");
        w.patchInt(cdTextureIndex, dirPos);

        int numSkinRef = 4;
        int numSkinFamilies = 3;
        int skinIndex = w.position();
        // Skin 0: Classic [0, 1, 2, 3]
        w.writeShort((short) 0); w.writeShort((short) 1); w.writeShort((short) 2); w.writeShort((short) 3);
        // Skin 1: Stealth [1, 1, 2, 3]
        w.writeShort((short) 1); w.writeShort((short) 1); w.writeShort((short) 2); w.writeShort((short) 3);
        // Skin 2: PlayerColor [2, 1, 2, 3]
        w.writeShort((short) 2); w.writeShort((short) 1); w.writeShort((short) 2); w.writeShort((short) 3);

        // 5. Attachments (3)
        int attachmentIndex = w.position();
        w.writeZeroBytes(3 * 92);
        writeAttachment(w, attachmentIndex, "anim_attachment_RH", 15, 0.0f, 0.0f, 0.0f);
        writeAttachment(w, attachmentIndex + 92, "anim_attachment_LH", 11, 0.0f, 0.0f, 0.0f);
        writeAttachment(w, attachmentIndex + 184, "eyes", 6, 4.5f, 0.0f, 0.5f);

        // 6. Local Animations (2) & Sequences (2)
        int localAnimIndex = w.position();
        w.writeZeroBytes(2 * 100);
        writeIdleAnimDesc(w, localAnimIndex, bones);
        writeWaveAnimDesc(w, localAnimIndex + 100, bones);

        int localSeqIndex = w.position();
        w.writeZeroBytes(2 * 212);
        writeSeqDesc(w, localSeqIndex, "idle", 0, SourceSequence.STUDIO_LOOPING);
        writeSeqDesc(w, localSeqIndex + 212, "wave", 1, SourceSequence.STUDIO_LOOPING);

        // Patch studiohdr_t (408 bytes)
        int totalLength = w.position();
        w.patchInt(0, 0x54534449); // "IDST"
        w.patchInt(4, 48);         // v48
        w.patchInt(8, CHECKSUM);
        w.patchFixedString(12, "builtin/gmod_test_dummy.mdl", 64);
        w.patchInt(76, totalLength);
        // eyeposition (5, 0, 69)
        w.patchFloat(80, 5.0f); w.patchFloat(84, 0.0f); w.patchFloat(88, 69.0f);
        // hull_min (-14, -14, 0), hull_max (14, 14, 74)
        w.patchFloat(104, -14.0f); w.patchFloat(108, -14.0f); w.patchFloat(112, 0.0f);
        w.patchFloat(116, 14.0f); w.patchFloat(120, 14.0f); w.patchFloat(124, 74.0f);

        w.patchInt(156, bones.size());
        w.patchInt(160, boneIndex);
        w.patchInt(180, 2);
        w.patchInt(184, localAnimIndex);
        w.patchInt(188, 2);
        w.patchInt(192, localSeqIndex);
        w.patchInt(204, texNames.size());
        w.patchInt(208, textureIndex);
        w.patchInt(212, 1);
        w.patchInt(216, cdTextureIndex);
        w.patchInt(220, numSkinRef);
        w.patchInt(224, numSkinFamilies);
        w.patchInt(228, skinIndex);
        w.patchInt(232, bpCount);
        w.patchInt(236, bodyPartIndex);
        w.patchInt(240, 3);
        w.patchInt(244, attachmentIndex);
        w.patchInt(260, flexDescCount);
        w.patchInt(264, flexDescIndex);

        return w.toByteArray();
    }

    private static void writeJiggleParams(ByteWriter w) {
        int flags = JiggleBoneParams.IS_FLEXIBLE
                | JiggleBoneParams.HAS_ANGLE_CONSTRAINT
                | JiggleBoneParams.HAS_LENGTH_CONSTRAINT;
        w.writeInt(flags);
        w.writeFloat(8.0f);   // length
        w.writeFloat(1.0f);   // tipMass
        w.writeFloat(300.0f); // yawStiffness
        w.writeFloat(8.0f);   // yawDamping
        w.writeFloat(300.0f); // pitchStiffness
        w.writeFloat(8.0f);   // pitchDamping
        w.writeFloat(100.0f); // alongStiffness
        w.writeFloat(5.0f);   // alongDamping
        w.writeFloat((float) Math.toRadians(35.0)); // angleLimit
        w.writeFloat(-0.5f); w.writeFloat(0.5f); w.writeFloat(0.0f); w.writeFloat(0.0f); // yaw
        w.writeFloat(-0.5f); w.writeFloat(0.5f); w.writeFloat(0.0f); w.writeFloat(0.0f); // pitch
        w.writeFloat(1.0f); w.writeFloat(100.0f); w.writeFloat(5.0f); // base mass/stiff/damp
        w.writeFloat(-1.0f); w.writeFloat(1.0f); w.writeFloat(0.0f); // left
        w.writeFloat(-1.0f); w.writeFloat(1.0f); w.writeFloat(0.0f); // up
        w.writeFloat(-1.0f); w.writeFloat(1.0f); w.writeFloat(0.0f); // forward
    }

    private static void writeAttachment(ByteWriter w, int attOff, String name, int boneIdx, float tx, float ty, float tz) {
        int namePos = w.writeCString(name);
        w.patchInt(attOff, namePos - attOff);
        w.patchInt(attOff + 8, boneIdx);
        w.patchFloat(attOff + 12, 1.0f); w.patchFloat(attOff + 24, tx);
        w.patchFloat(attOff + 32, 1.0f); w.patchFloat(attOff + 40, ty);
        w.patchFloat(attOff + 52, 1.0f); w.patchFloat(attOff + 56, tz);
    }

    private static void writeIdleAnimDesc(ByteWriter w, int animOff, List<BoneDef> bones) {
        int numFrames = 30;
        int namePos = w.writeCString("idle");
        w.patchInt(animOff + 4, namePos - animOff);
        w.patchFloat(animOff + 8, 30.0f);
        w.patchInt(animOff + 12, SourceSequence.STUDIO_LOOPING);
        w.patchInt(animOff + 16, numFrames);

        int dataStart = w.position();
        w.patchInt(animOff + 56, dataStart - animOff);

        // Subtle breathing on Spine2 (bone 3, pitch around Y)
        short[] spinePitch = new short[numFrames];
        for (int f = 0; f < numFrames; f++) {
            float rad = 0.04f * (float) Math.sin(2.0 * Math.PI * f / numFrames);
            spinePitch[f] = (short) Math.round(rad / 0.01f);
        }
        writeRleBoneTrack(w, 3, 1, spinePitch, false);
        // Terminator bone 255
        w.writeByte((byte) 255);
        w.writeByte((byte) 0);
        w.writeShort((short) 0);
    }

    private static void writeWaveAnimDesc(ByteWriter w, int animOff, List<BoneDef> bones) {
        int numFrames = 30;
        int namePos = w.writeCString("wave");
        w.patchInt(animOff + 4, namePos - animOff);
        w.patchFloat(animOff + 8, 30.0f);
        w.patchInt(animOff + 12, SourceSequence.STUDIO_LOOPING);
        w.patchInt(animOff + 16, numFrames);

        int dataStart = w.position();
        w.patchInt(animOff + 56, dataStart - animOff);

        // Raise right upper arm (bone 13, roll around X = -1.6 rad)
        short[] upperArmRoll = new short[numFrames];
        for (int f = 0; f < numFrames; f++) {
            float rad = -1.55f + 0.1f * (float) Math.sin(2.0 * Math.PI * f / numFrames);
            upperArmRoll[f] = (short) Math.round(rad / 0.01f);
        }
        writeRleBoneTrack(w, 13, 0, upperArmRoll, true);

        // Wave right forearm (bone 14, roll around X oscillating)
        short[] forearmWave = new short[numFrames];
        for (int f = 0; f < numFrames; f++) {
            float rad = -0.8f + 0.45f * (float) Math.sin(4.0 * Math.PI * f / numFrames);
            forearmWave[f] = (short) Math.round(rad / 0.01f);
        }
        writeRleBoneTrack(w, 14, 0, forearmWave, false);

        w.writeByte((byte) 255);
        w.writeByte((byte) 0);
        w.writeShort((short) 0);
    }

    private static void writeRleBoneTrack(ByteWriter w, int boneIdx, int axis, short[] samples, boolean hasNext) {
        int trackStart = w.position();
        w.writeByte((byte) boneIdx);
        w.writeByte((byte) 0x08); // STUDIO_ANIM_ANIMROT
        int nextPatch = w.position();
        w.writeShort((short) 0);

        int valPtrStart = w.position();
        w.writeShort((short) 0);
        w.writeShort((short) 0);
        w.writeShort((short) 0);

        int rleStart = w.position();
        w.patchShort(valPtrStart + axis * 2, (short) (rleStart - valPtrStart));
        w.writeByte((byte) samples.length); // valid
        w.writeByte((byte) samples.length); // total
        for (short s : samples) {
            w.writeShort(s);
        }
        if (hasNext) {
            int end = w.position();
            w.patchShort(nextPatch, (short) (end - trackStart));
        }
    }

    private static void writeSeqDesc(ByteWriter w, int seqOff, String name, int animIndex, int flags) {
        int namePos = w.writeCString(name);
        w.patchInt(seqOff + 4, namePos - seqOff);
        w.patchInt(seqOff + 12, flags);
        w.patchInt(seqOff + 56, 1); // numblends
        w.patchInt(seqOff + 68, 1); // groupsize[0]
        w.patchInt(seqOff + 72, 1); // groupsize[1]
        int blendPos = w.position();
        w.patchInt(seqOff + 60, blendPos - seqOff);
        w.writeShort((short) animIndex);
    }

    // -------------------------------------------------------------------------
    // Procedural VTF textures (DXT5 & RGBA8888, VTF v7.3)
    // -------------------------------------------------------------------------

    private static byte[] generateSuitAlbedo(boolean stealth) {
        int w = 64, h = 64;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                boolean border = (x % 16 == 0) || (y % 16 == 0);
                boolean accent = (x >= 16 && x < 48 && y >= 16 && y < 48);
                int r, g, b, a;
                if (stealth) {
                    r = border ? 28 : (accent ? 48 : 38);
                    g = border ? 32 : (accent ? 54 : 42);
                    b = border ? 38 : (accent ? 68 : 50);
                    a = 255;
                } else if (accent) {
                    // Bright tintable panel region (alpha = 110 -> ~57% tintable with $blendtintbybasealpha)
                    r = border ? 45 : 70;
                    g = border ? 110 : 155;
                    b = border ? 175 : 225;
                    a = border ? 255 : 110;
                } else {
                    // Orange/slate trim (alpha = 255 -> preserved)
                    boolean stripe = ((x + y) / 8) % 2 == 0;
                    r = border ? 42 : (stripe ? 215 : 64);
                    g = border ? 46 : (stripe ? 125 : 72);
                    b = border ? 54 : (stripe ? 45 : 85);
                    a = 255;
                }
                rgba[i] = (byte) r;
                rgba[i + 1] = (byte) g;
                rgba[i + 2] = (byte) b;
                rgba[i + 3] = (byte) a;
            }
        }
        return rgba;
    }

    private static byte[] generateSuitNormalMap() {
        int w = 64, h = 64;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                int lx = x % 16;
                int ly = y % 16;
                float nx = 0.0f;
                float ny = 0.0f;
                if (lx == 1) nx = 0.35f;
                else if (lx == 15) nx = -0.35f;
                if (ly == 1) ny = 0.35f;
                else if (ly == 15) ny = -0.35f;
                float nz = (float) Math.sqrt(Math.max(0.1f, 1.0f - nx * nx - ny * ny));
                rgba[i] = (byte) Math.round((nx * 0.5f + 0.5f) * 255.0f);
                rgba[i + 1] = (byte) Math.round((ny * 0.5f + 0.5f) * 255.0f);
                rgba[i + 2] = (byte) Math.round((nz * 0.5f + 0.5f) * 255.0f);
                rgba[i + 3] = (byte) 255;
            }
        }
        return rgba;
    }

    private static byte[] generatePhongExponentMap() {
        int w = 64, h = 64;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                boolean glossy = (x >= 16 && x < 48 && y >= 16 && y < 48);
                rgba[i] = (byte) (glossy ? 96 : 28);
                rgba[i + 1] = (byte) 200; // albedo tint mask
                rgba[i + 2] = (byte) 0;
                rgba[i + 3] = (byte) (glossy ? 220 : 120); // rim mask
            }
        }
        return rgba;
    }

    private static byte[] generateLightwarp() {
        int w = 64, h = 4;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float t = x / (float) (w - 1);
                // Smooth Source-style warm-cool ramp
                float ramp = (float) Math.pow(Math.min(1.0f, Math.max(0.0f, t * 0.9f + 0.12f)), 0.85);
                int r = Math.min(255, Math.round(ramp * 255.0f));
                int g = Math.min(255, Math.round((ramp * 0.97f + 0.02f) * 255.0f));
                int b = Math.min(255, Math.round((ramp * 0.92f + 0.08f) * 255.0f));
                int i = (y * w + x) * 4;
                rgba[i] = (byte) r;
                rgba[i + 1] = (byte) g;
                rgba[i + 2] = (byte) b;
                rgba[i + 3] = (byte) 255;
            }
        }
        return rgba;
    }

    private static byte[] generateVisorAlbedo() {
        int w = 32, h = 32;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                float u = x / (float) (w - 1);
                float v = y / (float) (h - 1);
                rgba[i] = (byte) Math.round(40 + 40 * u);
                rgba[i + 1] = (byte) Math.round(210 + 45 * (1.0f - Math.abs(v - 0.5f) * 2.0f));
                rgba[i + 2] = (byte) 255;
                rgba[i + 3] = (byte) 255;
            }
        }
        return rgba;
    }

    private static byte[] generateVisorMask() {
        int w = 32, h = 32;
        byte[] rgba = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                boolean edge = x < 2 || x >= w - 2 || y < 2 || y >= h - 2;
                int v = edge ? 120 : 255;
                rgba[i] = (byte) v;
                rgba[i + 1] = (byte) v;
                rgba[i + 2] = (byte) v;
                rgba[i + 3] = (byte) 255;
            }
        }
        return rgba;
    }

    public static byte[] encodeVtfRgba8888(int width, int height, byte[] rgba) {
        return encodeVtf(width, height, VtfParser.IMAGE_FORMAT_RGBA8888, rgba);
    }

    public static byte[] encodeVtfDxt5(int width, int height, byte[] rgba) {
        byte[] compressed = compressDxt5(width, height, rgba);
        return encodeVtf(width, height, VtfParser.IMAGE_FORMAT_DXT5, compressed);
    }

    private static byte[] encodeVtf(int width, int height, int format, byte[] mip0Data) {
        int headerSize = 96; // 80 + 1 resource entry (8 bytes) + padding
        int dataOffset = headerSize;
        ByteBuffer buf = ByteBuffer.allocate(dataOffset + mip0Data.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, 0x00465456); // "VTF\0"
        buf.putInt(4, 7);
        buf.putInt(8, 3); // v7.3
        buf.putInt(12, headerSize);
        buf.putShort(16, (short) width);
        buf.putShort(18, (short) height);
        buf.putInt(20, 0); // flags
        buf.putShort(24, (short) 1); // frames
        buf.putShort(26, (short) 0); // firstFrame
        buf.putInt(52, format);
        buf.put(56, (byte) 1); // mipmapCount = 1
        buf.putInt(57, VtfParser.IMAGE_FORMAT_NONE);
        buf.putShort(63, (short) 1); // depth
        buf.putInt(68, 1); // numResources
        // Resource entry at 80: tag 0x30 0x00 0x00
        buf.put(80, (byte) 0x30);
        buf.put(81, (byte) 0x00);
        buf.put(82, (byte) 0x00);
        buf.put(83, (byte) 0x00);
        buf.putInt(84, dataOffset);

        System.arraycopy(mip0Data, 0, buf.array(), dataOffset, mip0Data.length);
        return buf.array();
    }

    public static byte[] compressDxt5(int width, int height, byte[] rgba) {
        int bw = Math.max(1, (width + 3) / 4);
        int bh = Math.max(1, (height + 3) / 4);
        byte[] out = new byte[bw * bh * 16];
        int ptr = 0;

        for (int by = 0; by < bh; by++) {
            for (int bx = 0; bx < bw; bx++) {
                int minA = 255, maxA = 0;
                int minLum = Integer.MAX_VALUE, maxLum = Integer.MIN_VALUE;
                int minR = 0, minG = 0, minB = 0;
                int maxR = 255, maxG = 255, maxB = 255;

                int[] blockR = new int[16];
                int[] blockG = new int[16];
                int[] blockB = new int[16];
                int[] blockA = new int[16];

                for (int py = 0; py < 4; py++) {
                    int y = Math.min(height - 1, by * 4 + py);
                    for (int px = 0; px < 4; px++) {
                        int x = Math.min(width - 1, bx * 4 + px);
                        int src = (y * width + x) * 4;
                        int idx = py * 4 + px;
                        int r = rgba[src] & 0xFF;
                        int g = rgba[src + 1] & 0xFF;
                        int b = rgba[src + 2] & 0xFF;
                        int a = rgba[src + 3] & 0xFF;
                        blockR[idx] = r;
                        blockG[idx] = g;
                        blockB[idx] = b;
                        blockA[idx] = a;

                        if (a < minA) minA = a;
                        if (a > maxA) maxA = a;
                        int lum = r * 3 + g * 6 + b;
                        if (lum < minLum) {
                            minLum = lum;
                            minR = r; minG = g; minB = b;
                        }
                        if (lum > maxLum) {
                            maxLum = lum;
                            maxR = r; maxG = g; maxB = b;
                        }
                    }
                }

                // Alpha block: a0 = maxA, a1 = minA (7-step interpolation)
                int a0 = maxA;
                int a1 = minA;
                if (a0 == a1) {
                    if (a0 < 255) a0++; else a1--;
                }
                out[ptr] = (byte) a0;
                out[ptr + 1] = (byte) a1;
                int[] aPalette = {
                        a0, a1,
                        (6 * a0 + 1 * a1) / 7, (5 * a0 + 2 * a1) / 7,
                        (4 * a0 + 3 * a1) / 7, (3 * a0 + 4 * a1) / 7,
                        (2 * a0 + 5 * a1) / 7, (1 * a0 + 6 * a1) / 7
                };
                long alphaIndices = 0L;
                for (int i = 0; i < 16; i++) {
                    int bestCode = 0;
                    int bestDiff = Integer.MAX_VALUE;
                    for (int k = 0; k < 8; k++) {
                        int diff = Math.abs(blockA[i] - aPalette[k]);
                        if (diff < bestDiff) {
                            bestDiff = diff;
                            bestCode = k;
                        }
                    }
                    alphaIndices |= ((long) bestCode) << (3 * i);
                }
                for (int k = 0; k < 6; k++) {
                    out[ptr + 2 + k] = (byte) ((alphaIndices >>> (8 * k)) & 0xFF);
                }

                // Color block
                int c0 = toRgb565(maxR, maxG, maxB);
                int c1 = toRgb565(minR, minG, minB);
                if (c0 <= c1) {
                    if (c0 == c1) {
                        c0 = Math.min(0xFFFF, c0 + 1);
                        if (c0 == c1) c1 = Math.max(0, c1 - 1);
                    } else {
                        int tmp = c0; c0 = c1; c1 = tmp;
                    }
                }
                out[ptr + 8] = (byte) (c0 & 0xFF);
                out[ptr + 9] = (byte) ((c0 >>> 8) & 0xFF);
                out[ptr + 10] = (byte) (c1 & 0xFF);
                out[ptr + 11] = (byte) ((c1 >>> 8) & 0xFF);

                int[] palR = new int[4];
                int[] palG = new int[4];
                int[] palB = new int[4];
                fromRgb565(c0, palR, palG, palB, 0);
                fromRgb565(c1, palR, palG, palB, 1);
                palR[2] = (2 * palR[0] + palR[1]) / 3;
                palG[2] = (2 * palG[0] + palG[1]) / 3;
                palB[2] = (2 * palB[0] + palB[1]) / 3;
                palR[3] = (palR[0] + 2 * palR[1]) / 3;
                palG[3] = (palG[0] + 2 * palG[1]) / 3;
                palB[3] = (palB[0] + 2 * palB[1]) / 3;

                int colorIndices = 0;
                for (int i = 0; i < 16; i++) {
                    int bestCode = 0;
                    int bestDist = Integer.MAX_VALUE;
                    for (int k = 0; k < 4; k++) {
                        int dr = blockR[i] - palR[k];
                        int dg = blockG[i] - palG[k];
                        int db = blockB[i] - palB[k];
                        int d = dr * dr + dg * dg + db * db;
                        if (d < bestDist) {
                            bestDist = d;
                            bestCode = k;
                        }
                    }
                    colorIndices |= (bestCode << (2 * i));
                }
                out[ptr + 12] = (byte) (colorIndices & 0xFF);
                out[ptr + 13] = (byte) ((colorIndices >>> 8) & 0xFF);
                out[ptr + 14] = (byte) ((colorIndices >>> 16) & 0xFF);
                out[ptr + 15] = (byte) ((colorIndices >>> 24) & 0xFF);

                ptr += 16;
            }
        }
        return out;
    }

    private static int toRgb565(int r, int g, int b) {
        return ((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3);
    }

    private static void fromRgb565(int c, int[] r, int[] g, int[] b, int idx) {
        int r5 = (c >>> 11) & 0x1F;
        int g6 = (c >>> 5) & 0x3F;
        int b5 = c & 0x1F;
        r[idx] = (r5 << 3) | (r5 >>> 2);
        g[idx] = (g6 << 2) | (g6 >>> 4);
        b[idx] = (b5 << 3) | (b5 >>> 2);
    }

    public static short floatToFloat16(float value) {
        int fbits = Float.floatToIntBits(value);
        int sign = (fbits >>> 16) & 0x8000;
        int val = (fbits & 0x7FFFFFFF) + 0x1000;
        if (val >= 0x47800000) {
            if ((fbits & 0x7FFFFFFF) >= 0x47800000) {
                if (val < 0x7F800000) {
                    return (short) (sign | 0x7C00);
                }
                return (short) (sign | 0x7C00 | ((fbits & 0x007FFFFF) >>> 13));
            }
            return (short) (sign | 0x7BFF);
        }
        if (val >= 0x38800000) {
            return (short) (sign | ((val - 0x38000000) >>> 13));
        }
        if (val < 0x33000000) {
            return (short) sign;
        }
        val = (fbits & 0x7FFFFFFF) >>> 23;
        return (short) (sign | (((fbits & 0x7FFFFF) | 0x800000) + (0x800000 >>> (val - 102))) >>> (126 - val));
    }

    // -------------------------------------------------------------------------
    // Dynamic little-endian ByteWriter with in-place patching
    // -------------------------------------------------------------------------

    private static final class ByteWriter {
        private byte[] buf = new byte[4096];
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

        void patchShort(int at, short v) {
            buf[at] = (byte) (v & 0xFF);
            buf[at + 1] = (byte) ((v >>> 8) & 0xFF);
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
