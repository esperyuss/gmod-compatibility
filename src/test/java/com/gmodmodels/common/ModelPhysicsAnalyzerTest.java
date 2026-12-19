package com.gmodmodels.common;

import com.gmodmodels.common.physics.ModelPhysicsAnalyzer;
import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.common.physics.PhysicsShapeType;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSubModel;
import net.minecraft.nbt.CompoundTag;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelPhysicsAnalyzerTest {

    @Test
    void classifiesSyntheticPrimitivesAccurately() {
        // 1. UV Sphere -> SPHERE
        List<Vector3f> sphereVerts = makeSphereVerts(0.45f, 14, 24);
        PhysicsShapeProfile sphere = classify("sphere_prop", sphereVerts);
        assertEquals(PhysicsShapeType.SPHERE, sphere.shapeType());
        assertEquals(0.45f, sphere.radius(), 0.03f);

        // 2. Bouncy ball hint boosts restitution
        PhysicsShapeProfile soccer = classify("models/props/soccer_ball", sphereVerts);
        assertEquals(PhysicsShapeType.SPHERE, soccer.shapeType());
        assertTrue(soccer.restitution() > sphere.restitution());

        // 3. Cube / Beveled Die -> BOX
        List<Vector3f> cubeVerts = makeBoxVerts(0.4f, 0.4f, 0.4f);
        PhysicsShapeProfile cube = classify("wooden_cube", cubeVerts);
        assertEquals(PhysicsShapeType.BOX, cube.shapeType());
        assertEquals(8, cube.contactVertices().size());

        // 4. Upright Cylinder -> CYLINDER along Y
        List<Vector3f> uprightCyl = makeCylinderVerts(0.32f, 0.55f, 1, 24);
        PhysicsShapeProfile barrel = classify("oil_drum", uprightCyl);
        assertEquals(PhysicsShapeType.CYLINDER, barrel.shapeType());
        assertTrue(Math.abs(barrel.principalAxis().y) > 0.9f);
        assertEquals(24, barrel.contactVertices().size());

        // 5. Horizontal Wheel Cylinder -> CYLINDER along X
        List<Vector3f> wheelCyl = makeCylinderVerts(0.42f, 0.14f, 0, 24);
        PhysicsShapeProfile wheel = classify("car_wheel", wheelCyl);
        assertEquals(PhysicsShapeType.CYLINDER, wheel.shapeType());
        assertTrue(Math.abs(wheel.principalAxis().x) > 0.9f);

        // 6. Elongated Capsule -> CAPSULE
        List<Vector3f> capsuleVerts = makeCapsuleVerts(0.26f, 0.45f, 14, 20);
        PhysicsShapeProfile capsule = classify("capsule_pill", capsuleVerts);
        assertEquals(PhysicsShapeType.CAPSULE, capsule.shapeType());

        // 7. Asymmetric Square Pyramid -> CONVEX_POLYHEDRON
        List<Vector3f> pyramidVerts = List.of(
                new Vector3f(-0.45f, -0.45f, -0.45f),
                new Vector3f(0.45f, -0.45f, -0.45f),
                new Vector3f(0.45f, -0.45f, 0.45f),
                new Vector3f(-0.45f, -0.45f, 0.45f),
                new Vector3f(0.0f, 0.55f, 0.0f)
        );
        PhysicsShapeProfile pyramid = classify("stone_pyramid", pyramidVerts);
        assertEquals(PhysicsShapeType.CONVEX_POLYHEDRON, pyramid.shapeType());
    }

    @Test
    void classifiesValveBipedSkeletonAsHumanoid() {
        List<SourceBone> bones = List.of(
                bone(0, "ValveBiped.Bip01_Pelvis", -1),
                bone(1, "ValveBiped.Bip01_Spine2", 0),
                bone(2, "ValveBiped.Bip01_Head1", 1),
                bone(3, "ValveBiped.Bip01_L_UpperArm", 1),
                bone(4, "ValveBiped.Bip01_R_UpperArm", 1),
                bone(5, "ValveBiped.Bip01_L_Thigh", 0),
                bone(6, "ValveBiped.Bip01_R_Thigh", 0)
        );
        LoadedSourceModel model = new LoadedSourceModel(
                "test:humanoid", "Humanoid", bones, List.of(), List.of(),
                new int[0][], List.of(), List.of(), List.of(), 1.0f, 0.0f,
                new Vector3f(0.0f, 1.6f, 0.0f),
                new Vector3f(-0.3f, 0.0f, -0.3f),
                new Vector3f(0.3f, 1.8f, 0.3f)
        );
        PhysicsShapeProfile profile = ModelPhysicsAnalyzer.analyze(model, Map.of(), 0.0f);
        assertEquals(PhysicsShapeType.HUMANOID, profile.shapeType());
    }

    @Test
    void humanoidColliderExcludesTPoseArmsAndLongTailSoProneBodyDoesNotFloat() {
        List<SourceBone> bones = List.of(
                bone(0, "ValveBiped.Bip01_Pelvis", -1),
                bone(1, "ValveBiped.Bip01_Spine2", 0),
                bone(2, "ValveBiped.Bip01_Head1", 1),
                bone(3, "ValveBiped.Bip01_L_UpperArm", 1),
                bone(4, "ValveBiped.Bip01_R_UpperArm", 1),
                bone(5, "ValveBiped.Bip01_L_Thigh", 0),
                bone(6, "ValveBiped.Bip01_R_Thigh", 0),
                bone(7, "Cat_Tail_01", 0),
                bone(8, "Bone_Extra_Unnamed_Tail", 7)
        );

        // Build Source Z-up vertices (recommendedScale = 1.0, rootYawOffsetDeg = 0 -> rotX(-90): mcX=srcX, mcY=srcZ, mcZ=-srcY)
        List<float[]> verts = new ArrayList<>();
        List<Integer> vertBones = new ArrayList<>();
        // Core torso + legs: X in [-0.14, 0.14], Y(mc) in [0.0, 1.35], Z(mc) in [-0.11, 0.12]
        for (int ix = -1; ix <= 1; ix += 2) {
            for (int iz = -1; iz <= 1; iz += 2) {
                for (int iy = 0; iy <= 10; iy++) {
                    float mcX = ix * 0.14f;
                    float mcY = iy * 0.135f;
                    float mcZ = iz < 0 ? -0.11f : 0.12f;
                    // Invert rotX(-90): srcX = mcX, srcY = -mcZ, srcZ = mcY
                    verts.add(new float[]{mcX, -mcZ, mcY});
                    vertBones.add(iy < 4 ? (ix > 0 ? 5 : 6) : (iy < 8 ? 1 : 2));
                }
            }
        }
        // T-pose outstretched arms sticking far out to X = +/- 0.78m!
        for (int k = 0; k < 12; k++) {
            float armX = 0.25f + k * 0.048f;
            verts.add(new float[]{armX, 0.0f, 1.05f});
            vertBones.add(3);
            verts.add(new float[]{-armX, 0.0f, 1.05f});
            vertBones.add(4);
        }
        // Long protruding tail sticking far backward to mcZ = -0.68m (srcY = +0.68m)!
        for (int k = 0; k < 12; k++) {
            float tailMcZ = -0.18f - k * 0.045f;
            verts.add(new float[]{0.0f, -tailMcZ, 0.70f});
            vertBones.add(k < 6 ? 7 : 8);
        }

        int vc = verts.size();
        float[] pos = new float[vc * 3];
        float[] norm = new float[vc * 3];
        float[] uvs = new float[vc * 2];
        int[] boneIds = new int[vc * 4];
        float[] boneWeights = new float[vc * 4];
        for (int i = 0; i < vc; i++) {
            pos[i * 3] = verts.get(i)[0];
            pos[i * 3 + 1] = verts.get(i)[1];
            pos[i * 3 + 2] = verts.get(i)[2];
            norm[i * 3 + 2] = 1.0f;
            boneIds[i * 4] = vertBones.get(i);
            boneWeights[i * 4] = 1.0f;
        }
        float[] tangents = new float[vc * 4];
        SourceMesh mesh = new SourceMesh(0, pos, norm, tangents, uvs, boneIds, boneWeights, new int[]{0, 1, 2}, List.of());
        SourceBodyPart bp = new SourceBodyPart("body", 1, List.of(new SourceSubModel("main", List.of(mesh))));
        LoadedSourceModel catModel = new LoadedSourceModel(
                "test:tpose_tailed_cat", "T-Pose Cat", bones, List.of(bp), List.of(),
                new int[0][], List.of(), List.of(), List.of(), 1.0f, 0.0f,
                new Vector3f(0.0f, 1.2f, 0.0f),
                new Vector3f(-0.78f, 0.0f, -0.68f),
                new Vector3f(0.78f, 1.35f, 0.12f)
        );

        ModelPhysicsAnalyzer.clearCache();
        PhysicsShapeProfile profile = ModelPhysicsAnalyzer.analyze(catModel, Map.of(), 0.0f);
        assertEquals(PhysicsShapeType.HUMANOID, profile.shapeType());
        assertTrue(profile.halfExtents().x < 0.22f,
                "Humanoid width must ignore T-pose arms (expected < 0.22, got " + profile.halfExtents().x + ")");
        assertTrue(profile.halfExtents().z < 0.18f,
                "Humanoid depth must ignore protruding tail (expected < 0.18, got " + profile.halfExtents().z + ")");
        assertTrue(Math.abs(profile.localCenter().z) < 0.05f,
                "Humanoid center Z must stay inside torso instead of shifting into tail, got " + profile.localCenter().z);

        // Standing feet touch y = 0, prone belly/side rests flush on floor without floating
        float standDown = profile.supportDownY(new Quaternionf());
        assertEquals(0.675f, standDown, 0.03f, "Standing supportDownY should match half standing height");
        float bellyDown = profile.supportDownY(new Quaternionf().rotateX((float) (Math.PI / 2.0)));
        assertTrue(bellyDown < 0.16f, "Prone belly supportDownY must hug torso without floating, got " + bellyDown);
        float sideDown = profile.supportDownY(new Quaternionf().rotateZ((float) (Math.PI / 2.0)));
        assertTrue(sideDown < 0.20f, "Side-lying supportDownY must hug torso without floating, got " + sideDown);
    }

    @Test
    void scalingAndTagRoundTripSanitizeValues() {
        PhysicsShapeProfile unit = PhysicsShapeProfile.createCylinder(
                new Vector3f(0.0f, 0.5f, 0.0f),
                new Vector3f(0.0f, 1.0f, 0.0f),
                0.35f,
                0.5f,
                0.0f
        );
        PhysicsShapeProfile doubled = unit.scaled(2.0f);
        assertEquals(0.70f, doubled.radius(), 1e-4f);
        assertEquals(1.0f, doubled.halfLength(), 1e-4f);
        assertTrue(doubled.mass() > unit.mass());

        CompoundTag tag = doubled.toTag();
        PhysicsShapeProfile restored = PhysicsShapeProfile.fromTag(tag);
        assertNotNull(restored);
        assertEquals(PhysicsShapeType.CYLINDER, restored.shapeType());
        assertEquals(doubled.radius(), restored.radius(), 1e-4f);
        assertEquals(doubled.halfLength(), restored.halfLength(), 1e-4f);
        assertEquals(doubled.mass(), restored.mass(), 1e-4f);

        // Adversarial huge / NaN tag gets clamped safely
        tag.putFloat("Radius", 999.0f);
        tag.putFloat("Mass", -50.0f);
        PhysicsShapeProfile sanitized = PhysicsShapeProfile.fromTag(tag);
        assertNotNull(sanitized);
        assertEquals(PhysicsShapeProfile.MAX_EXTENT, sanitized.radius(), 1e-4f);
        assertEquals(PhysicsShapeProfile.MIN_MASS, sanitized.mass(), 1e-4f);
    }

    private static SourceBone bone(int idx, String name, int parent) {
        return new SourceBone(idx, name, parent, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
    }

    private static PhysicsShapeProfile classify(String hint, List<Vector3f> verts) {
        Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
        Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);
        for (Vector3f v : verts) {
            min.min(v);
            max.max(v);
        }
        Vector3f center = new Vector3f(min).add(max).mul(0.5f);
        Vector3f he = new Vector3f(max).sub(min).mul(0.5f);
        List<Vector3f> centered = new ArrayList<>(verts.size());
        for (Vector3f v : verts) {
            centered.add(new Vector3f(v).sub(center));
        }
        return ModelPhysicsAnalyzer.classifyPropGeometry(center, he, centered, hint);
    }

    private static List<Vector3f> makeSphereVerts(float r, int stacks, int slices) {
        List<Vector3f> out = new ArrayList<>();
        for (int i = 0; i <= stacks; i++) {
            double phi = Math.PI * i / stacks;
            for (int j = 0; j < slices; j++) {
                double theta = 2.0 * Math.PI * j / slices;
                out.add(new Vector3f(
                        (float) (r * Math.sin(phi) * Math.cos(theta)),
                        (float) (r * Math.cos(phi)),
                        (float) (r * Math.sin(phi) * Math.sin(theta))
                ));
            }
        }
        return out;
    }

    private static List<Vector3f> makeBoxVerts(float hx, float hy, float hz) {
        List<Vector3f> out = new ArrayList<>(8);
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    out.add(new Vector3f(sx * hx, sy * hy, sz * hz));
                }
            }
        }
        return out;
    }

    private static List<Vector3f> makeCylinderVerts(float r, float hl, int axis, int segs) {
        List<Vector3f> out = new ArrayList<>();
        for (int end = -1; end <= 1; end += 2) {
            float axial = end * hl;
            for (int s = 0; s < segs; s++) {
                double ang = 2.0 * Math.PI * s / segs;
                float a = (float) (r * Math.cos(ang));
                float b = (float) (r * Math.sin(ang));
                if (axis == 0) out.add(new Vector3f(axial, a, b));
                else if (axis == 1) out.add(new Vector3f(a, axial, b));
                else out.add(new Vector3f(a, b, axial));
            }
        }
        return out;
    }

    private static List<Vector3f> makeCapsuleVerts(float r, float hs, int hemiStacks, int slices) {
        List<Vector3f> out = new ArrayList<>();
        for (int i = 0; i <= hemiStacks; i++) {
            double phi = (Math.PI * 0.5) * i / hemiStacks;
            for (int j = 0; j < slices; j++) {
                double theta = 2.0 * Math.PI * j / slices;
                float x = (float) (r * Math.sin(phi) * Math.cos(theta));
                float z = (float) (r * Math.sin(phi) * Math.sin(theta));
                float dy = (float) (r * Math.cos(phi));
                out.add(new Vector3f(x, hs + dy, z));
                out.add(new Vector3f(x, -hs - dy, z));
            }
        }
        return out;
    }
}
