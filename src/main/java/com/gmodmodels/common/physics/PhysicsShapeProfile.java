package com.gmodmodels.common.physics;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable geometric & physical properties for a classified 3D rigid body in Minecraft meters.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class PhysicsShapeProfile {
    public static final float MIN_EXTENT = 0.05f;
    public static final float MAX_EXTENT = 6.0f;
    public static final float MIN_MASS = 0.35f;
    public static final float MAX_MASS = 80.0f;
    public static final int MAX_CONTACT_VERTICES = 28;
    private static final int CYLINDER_RIM_SAMPLES = 12;

    private final PhysicsShapeType shapeType;
    private final Vector3f localCenter;
    private final Vector3f halfExtents;
    private final float radius;
    private final float halfLength;
    private final Vector3f principalAxis;
    private final List<Vector3f> contactVertices;
    private final float mass;
    private final Vector3f invInertiaLocal;
    private final float restitution;
    private final float staticFriction;
    private final float dynamicFriction;
    private final float rollingFriction;
    private final float linearDamping;
    private final float angularDamping;

    private PhysicsShapeProfile(
            PhysicsShapeType shapeType,
            Vector3f localCenter,
            Vector3f halfExtents,
            float radius,
            float halfLength,
            Vector3f principalAxis,
            List<Vector3f> contactVertices,
            float mass,
            float restitution,
            float staticFriction,
            float dynamicFriction,
            float rollingFriction,
            float linearDamping,
            float angularDamping
    ) {
        this.shapeType = shapeType != null ? shapeType : PhysicsShapeType.BOX;
        this.localCenter = sanitizeCenter(localCenter);
        this.halfExtents = sanitizeHalfExtents(halfExtents);
        this.radius = clampExtent(radius);
        this.halfLength = clampNonNegative(halfLength, MAX_EXTENT);
        this.principalAxis = sanitizeAxis(principalAxis);
        this.contactVertices = copyContactVertices(contactVertices);
        this.mass = clampMass(mass);
        this.restitution = clampUnit(restitution, 0.90f);
        this.staticFriction = clampUnit(staticFriction, 1.5f);
        this.dynamicFriction = clampUnit(dynamicFriction, 1.5f);
        this.rollingFriction = clampUnit(rollingFriction, 0.5f);
        this.linearDamping = clampNonNegative(linearDamping, 5.0f);
        this.angularDamping = clampNonNegative(angularDamping, 5.0f);
        this.invInertiaLocal = computeInvInertiaLocal(
                this.shapeType, this.halfExtents, this.radius, this.halfLength, this.principalAxis, this.mass
        );
    }

    public static PhysicsShapeProfile createSphere(Vector3f center, float radius, float bounceBoost) {
        float r = clampExtent(radius);
        float vol = (float) ((4.0 / 3.0) * Math.PI * r * r * r);
        float mass = clampMass(Math.max(1.2f, vol * 10.0f));
        float rest = Math.min(0.78f, 0.58f + Math.max(0.0f, bounceBoost));
        return new PhysicsShapeProfile(
                PhysicsShapeType.SPHERE,
                center,
                new Vector3f(r, r, r),
                r,
                0.0f,
                new Vector3f(0.0f, 1.0f, 0.0f),
                List.of(),
                mass,
                rest,
                0.50f,
                0.42f,
                0.008f,
                0.12f,
                0.10f
        );
    }

    public static PhysicsShapeProfile createBox(Vector3f center, Vector3f halfExtents, float bounceBoost) {
        Vector3f he = sanitizeHalfExtents(halfExtents);
        float vol = 8.0f * he.x * he.y * he.z;
        float mass = clampMass(Math.max(1.5f, vol * 14.0f));
        float rest = Math.min(0.65f, 0.30f + Math.max(0.0f, bounceBoost) * 0.5f);
        return new PhysicsShapeProfile(
                PhysicsShapeType.BOX,
                center,
                he,
                he.length(),
                he.y,
                new Vector3f(0.0f, 1.0f, 0.0f),
                buildBoxCorners(he),
                mass,
                rest,
                0.72f,
                0.58f,
                0.05f,
                0.16f,
                0.22f
        );
    }

    public static PhysicsShapeProfile createCylinder(
            Vector3f center,
            Vector3f axis,
            float radius,
            float halfLength,
            float bounceBoost
    ) {
        Vector3f ax = sanitizeAxis(axis);
        float r = clampExtent(radius);
        float hl = clampExtent(halfLength);
        Vector3f he = axisAlignedHalfExtents(ax, r, hl);
        float vol = (float) (Math.PI * r * r * 2.0 * hl);
        float mass = clampMass(Math.max(1.6f, vol * 14.0f));
        float rest = Math.min(0.65f, 0.32f + Math.max(0.0f, bounceBoost) * 0.5f);
        return new PhysicsShapeProfile(
                PhysicsShapeType.CYLINDER,
                center,
                he,
                r,
                hl,
                ax,
                buildCylinderRimVertices(ax, r, hl),
                mass,
                rest,
                0.65f,
                0.52f,
                0.012f,
                0.15f,
                0.16f
        );
    }

    public static PhysicsShapeProfile createCapsule(
            Vector3f center,
            Vector3f axis,
            float radius,
            float halfSegment,
            float bounceBoost
    ) {
        Vector3f ax = sanitizeAxis(axis);
        float r = clampExtent(radius);
        float hs = clampNonNegative(halfSegment, MAX_EXTENT);
        Vector3f he = axisAlignedHalfExtents(ax, r, r + hs);
        float vol = (float) (Math.PI * r * r * (2.0 * hs + (4.0 / 3.0) * r));
        float mass = clampMass(Math.max(1.4f, vol * 13.0f));
        float rest = Math.min(0.68f, 0.38f + Math.max(0.0f, bounceBoost) * 0.5f);
        return new PhysicsShapeProfile(
                PhysicsShapeType.CAPSULE,
                center,
                he,
                r,
                hs,
                ax,
                List.of(),
                mass,
                rest,
                0.58f,
                0.46f,
                0.014f,
                0.15f,
                0.18f
        );
    }

    public static PhysicsShapeProfile createConvexPolyhedron(
            Vector3f center,
            Vector3f halfExtents,
            List<Vector3f> extremalVerts,
            float bounceBoost
    ) {
        Vector3f he = sanitizeHalfExtents(halfExtents);
        List<Vector3f> verts = copyContactVertices(extremalVerts);
        if (verts.isEmpty()) {
            verts = buildBoxCorners(he);
        }
        float vol = 8.0f * he.x * he.y * he.z * 0.65f;
        float mass = clampMass(Math.max(1.5f, vol * 14.0f));
        float rest = Math.min(0.65f, 0.30f + Math.max(0.0f, bounceBoost) * 0.5f);
        return new PhysicsShapeProfile(
                PhysicsShapeType.CONVEX_POLYHEDRON,
                center,
                he,
                he.length(),
                he.y,
                new Vector3f(0.0f, 1.0f, 0.0f),
                verts,
                mass,
                rest,
                0.68f,
                0.55f,
                0.035f,
                0.16f,
                0.22f
        );
    }

    public static PhysicsShapeProfile createHumanoid(Vector3f center, Vector3f halfExtents) {
        Vector3f he = sanitizeHalfExtents(halfExtents);
        float vol = 8.0f * he.x * he.y * he.z;
        float mass = clampMass(Math.max(6.0f, Math.min(24.0f, vol * 14.0f)));
        return new PhysicsShapeProfile(
                PhysicsShapeType.HUMANOID,
                center,
                he,
                he.length(),
                he.y,
                new Vector3f(0.0f, 1.0f, 0.0f),
                buildHumanoidContactVertices(he),
                mass,
                0.16f,
                0.82f,
                0.68f,
                0.06f,
                0.18f,
                0.36f
        );
    }

    public static PhysicsShapeProfile defaultHumanoid() {
        return createHumanoid(new Vector3f(0.0f, 0.9f, 0.0f), new Vector3f(0.3f, 0.9f, 0.3f));
    }

    public PhysicsShapeProfile scaled(float scale) {
        float s = Float.isFinite(scale) ? Math.max(0.1f, Math.min(5.0f, scale)) : 1.0f;
        if (Math.abs(s - 1.0f) < 1.0e-5f) {
            return this;
        }
        Vector3f scaledCenter = new Vector3f(localCenter).mul(s);
        Vector3f scaledHe = new Vector3f(halfExtents).mul(s);
        float scaledRadius = radius * s;
        float scaledHalfLen = halfLength * s;
        List<Vector3f> scaledVerts = new ArrayList<>(contactVertices.size());
        for (Vector3f v : contactVertices) {
            scaledVerts.add(new Vector3f(v).mul(s));
        }
        float scaledMass = clampMass(mass * (float) Math.pow(s, 2.2));
        return new PhysicsShapeProfile(
                shapeType,
                scaledCenter,
                scaledHe,
                scaledRadius,
                scaledHalfLen,
                principalAxis,
                scaledVerts,
                scaledMass,
                restitution,
                staticFriction,
                dynamicFriction,
                rollingFriction,
                linearDamping,
                angularDamping
        );
    }

    public PhysicsShapeType shapeType() {
        return shapeType;
    }

    public Vector3f localCenter() {
        return new Vector3f(localCenter);
    }

    public Vector3f halfExtents() {
        return new Vector3f(halfExtents);
    }

    public float radius() {
        return radius;
    }

    public float halfLength() {
        return halfLength;
    }

    public Vector3f principalAxis() {
        return new Vector3f(principalAxis);
    }

    public List<Vector3f> contactVertices() {
        return contactVertices;
    }

    public float mass() {
        return mass;
    }

    public Vector3f invInertiaLocal() {
        return new Vector3f(invInertiaLocal);
    }

    public float restitution() {
        return restitution;
    }

    public float staticFriction() {
        return staticFriction;
    }

    public float dynamicFriction() {
        return dynamicFriction;
    }

    public float rollingFriction() {
        return rollingFriction;
    }

    public float linearDamping() {
        return linearDamping;
    }

    public float angularDamping() {
        return angularDamping;
    }

    /**
     * Support function distance from center of mass along unit {@code worldDir}.
     */
    public float supportExtent(Quaternionf q, Vector3f worldDir) {
        Vector3f dLocal = new Quaternionf(q).conjugate().transform(new Vector3f(worldDir));
        float len = dLocal.length();
        if (len > 1.0e-6f) {
            dLocal.div(len);
        } else {
            return radius;
        }
        return switch (shapeType) {
            case SPHERE -> radius;
            case BOX -> Math.abs(dLocal.x) * halfExtents.x
                    + Math.abs(dLocal.y) * halfExtents.y
                    + Math.abs(dLocal.z) * halfExtents.z;
            case CYLINDER -> {
                float p = Math.min(1.0f, Math.abs(dLocal.dot(principalAxis)));
                float perp = (float) Math.sqrt(Math.max(0.0f, 1.0f - p * p));
                yield halfLength * p + radius * perp;
            }
            case CAPSULE -> halfLength * Math.abs(dLocal.dot(principalAxis)) + radius;
            case HUMANOID, CONVEX_POLYHEDRON -> {
                if (contactVertices.isEmpty()) {
                    yield Math.abs(dLocal.x) * halfExtents.x
                            + Math.abs(dLocal.y) * halfExtents.y
                            + Math.abs(dLocal.z) * halfExtents.z;
                }
                float maxDot = 0.0f;
                for (Vector3f v : contactVertices) {
                    maxDot = Math.max(maxDot, v.dot(dLocal));
                }
                yield Math.max(MIN_EXTENT, maxDot);
            }
        };
    }

    public float supportDownY(Quaternionf q) {
        return supportExtent(q, new Vector3f(0.0f, -1.0f, 0.0f));
    }

    public float supportUpY(Quaternionf q) {
        return supportExtent(q, new Vector3f(0.0f, 1.0f, 0.0f));
    }

    public float horizontalRadius(Quaternionf q) {
        float ex = supportExtent(q, new Vector3f(1.0f, 0.0f, 0.0f));
        float ez = supportExtent(q, new Vector3f(0.0f, 0.0f, 1.0f));
        return Math.max(ex, ez);
    }

    public float maxBoundingRadius() {
        return switch (shapeType) {
            case SPHERE -> radius;
            case CYLINDER -> (float) Math.sqrt(radius * radius + halfLength * halfLength);
            case CAPSULE -> radius + halfLength;
            case BOX, HUMANOID, CONVEX_POLYHEDRON -> halfExtents.length();
        };
    }

    public CompoundTag toTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("ShapeType", shapeType.name());
        tag.putFloat("Cx", localCenter.x);
        tag.putFloat("Cy", localCenter.y);
        tag.putFloat("Cz", localCenter.z);
        tag.putFloat("Hx", halfExtents.x);
        tag.putFloat("Hy", halfExtents.y);
        tag.putFloat("Hz", halfExtents.z);
        tag.putFloat("Radius", radius);
        tag.putFloat("HalfLength", halfLength);
        tag.putFloat("Ax", principalAxis.x);
        tag.putFloat("Ay", principalAxis.y);
        tag.putFloat("Az", principalAxis.z);
        tag.putFloat("Mass", mass);
        tag.putFloat("Restitution", restitution);
        tag.putFloat("StaticFriction", staticFriction);
        tag.putFloat("DynamicFriction", dynamicFriction);
        tag.putFloat("RollingFriction", rollingFriction);
        tag.putFloat("LinearDamping", linearDamping);
        tag.putFloat("AngularDamping", angularDamping);

        if (shapeType == PhysicsShapeType.CONVEX_POLYHEDRON && !contactVertices.isEmpty()) {
            ListTag vertsTag = new ListTag();
            int limit = Math.min(MAX_CONTACT_VERTICES, contactVertices.size());
            for (int i = 0; i < limit; i++) {
                Vector3f v = contactVertices.get(i);
                vertsTag.add(FloatTag.valueOf(v.x));
                vertsTag.add(FloatTag.valueOf(v.y));
                vertsTag.add(FloatTag.valueOf(v.z));
            }
            tag.put("ContactVerts", vertsTag);
        }
        return tag;
    }

    public static @Nullable PhysicsShapeProfile fromTag(@Nullable CompoundTag tag) {
        if (tag == null || !tag.contains("ShapeType", Tag.TAG_STRING)) {
            return null;
        }
        PhysicsShapeType type = PhysicsShapeType.fromName(tag.getString("ShapeType"));
        Vector3f center = new Vector3f(
                tag.getFloat("Cx"),
                tag.getFloat("Cy"),
                tag.getFloat("Cz")
        );
        Vector3f he = new Vector3f(
                tag.getFloat("Hx"),
                tag.getFloat("Hy"),
                tag.getFloat("Hz")
        );
        float radius = tag.contains("Radius", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("Radius") : he.length();
        float halfLen = tag.contains("HalfLength", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("HalfLength") : he.y;
        Vector3f axis = tag.contains("Ay", Tag.TAG_ANY_NUMERIC)
                ? new Vector3f(tag.getFloat("Ax"), tag.getFloat("Ay"), tag.getFloat("Az"))
                : new Vector3f(0.0f, 1.0f, 0.0f);
        float mass = tag.contains("Mass", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("Mass") : 4.0f;
        float rest = tag.contains("Restitution", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("Restitution") : 0.30f;
        float sFric = tag.contains("StaticFriction", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("StaticFriction") : 0.68f;
        float dFric = tag.contains("DynamicFriction", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("DynamicFriction") : 0.55f;
        float rFric = tag.contains("RollingFriction", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("RollingFriction") : 0.03f;
        float lDamp = tag.contains("LinearDamping", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("LinearDamping") : 0.16f;
        float aDamp = tag.contains("AngularDamping", Tag.TAG_ANY_NUMERIC) ? tag.getFloat("AngularDamping") : 0.22f;

        List<Vector3f> verts;
        Vector3f sanitizedHe = sanitizeHalfExtents(he);
        Vector3f sanitizedAxis = sanitizeAxis(axis);
        float sanitizedR = clampExtent(radius);
        float sanitizedHl = clampNonNegative(halfLen, MAX_EXTENT);

        if (type == PhysicsShapeType.BOX) {
            verts = buildBoxCorners(sanitizedHe);
        } else if (type == PhysicsShapeType.HUMANOID) {
            verts = buildHumanoidContactVertices(sanitizedHe);
        } else if (type == PhysicsShapeType.CYLINDER) {
            verts = buildCylinderRimVertices(sanitizedAxis, sanitizedR, Math.max(MIN_EXTENT, sanitizedHl));
        } else if (type == PhysicsShapeType.CONVEX_POLYHEDRON && tag.contains("ContactVerts", Tag.TAG_LIST)) {
            ListTag list = tag.getList("ContactVerts", Tag.TAG_FLOAT);
            int count = Math.min(MAX_CONTACT_VERTICES, list.size() / 3);
            List<Vector3f> parsed = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                float vx = clampSignedExtent(list.getFloat(i * 3));
                float vy = clampSignedExtent(list.getFloat(i * 3 + 1));
                float vz = clampSignedExtent(list.getFloat(i * 3 + 2));
                parsed.add(new Vector3f(vx, vy, vz));
            }
            verts = parsed.isEmpty() ? buildBoxCorners(sanitizedHe) : parsed;
        } else {
            verts = List.of();
        }

        return new PhysicsShapeProfile(
                type,
                center,
                sanitizedHe,
                sanitizedR,
                sanitizedHl,
                sanitizedAxis,
                verts,
                mass,
                rest,
                sFric,
                dFric,
                rFric,
                lDamp,
                aDamp
        );
    }

    private static List<Vector3f> buildBoxCorners(Vector3f he) {
        List<Vector3f> corners = new ArrayList<>(8);
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    corners.add(new Vector3f(sx * he.x, sy * he.y, sz * he.z));
                }
            }
        }
        return List.copyOf(corners);
    }

    /**
     * 16-point tapered anatomical contact hull (feet, hips/pelvis, chest/shoulders, head crown)
     * matching real standing and prone silhouettes without empty box corners lifting the body.
     */
    private static List<Vector3f> buildHumanoidContactVertices(Vector3f he) {
        List<Vector3f> verts = new ArrayList<>(16);
        float footX = he.x * 0.58f;
        float footZ = he.z * 0.65f;
        float headX = he.x * 0.52f;
        float headZ = he.z * 0.62f;
        float hipY = -he.y * 0.08f;
        float chestY = he.y * 0.44f;

        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                verts.add(new Vector3f(sx * footX, -he.y, sz * footZ));
                verts.add(new Vector3f(sx * he.x, hipY, sz * he.z));
                verts.add(new Vector3f(sx * he.x, chestY, sz * he.z));
                verts.add(new Vector3f(sx * headX, he.y, sz * headZ));
            }
        }
        return List.copyOf(verts);
    }

    private static List<Vector3f> buildCylinderRimVertices(Vector3f axis, float r, float hl) {
        Vector3f ref = Math.abs(axis.y) < 0.9f ? new Vector3f(0.0f, 1.0f, 0.0f) : new Vector3f(1.0f, 0.0f, 0.0f);
        Vector3f u = new Vector3f(axis).cross(ref).normalize();
        Vector3f v = new Vector3f(axis).cross(u).normalize();

        List<Vector3f> verts = new ArrayList<>(CYLINDER_RIM_SAMPLES * 2);
        for (int end = -1; end <= 1; end += 2) {
            Vector3f capCenter = new Vector3f(axis).mul(end * hl);
            for (int i = 0; i < CYLINDER_RIM_SAMPLES; i++) {
                double ang = (2.0 * Math.PI * i) / CYLINDER_RIM_SAMPLES;
                float ca = (float) Math.cos(ang);
                float sa = (float) Math.sin(ang);
                verts.add(new Vector3f(capCenter).fma(r * ca, u).fma(r * sa, v));
            }
        }
        return List.copyOf(verts);
    }

    private static Vector3f axisAlignedHalfExtents(Vector3f axis, float radius, float axialHalfLen) {
        float ax = Math.abs(axis.x);
        float ay = Math.abs(axis.y);
        float az = Math.abs(axis.z);
        if (ax >= ay && ax >= az) {
            return new Vector3f(axialHalfLen, radius, radius);
        }
        if (az >= ax && az >= ay) {
            return new Vector3f(radius, radius, axialHalfLen);
        }
        return new Vector3f(radius, axialHalfLen, radius);
    }

    private static Vector3f computeInvInertiaLocal(
            PhysicsShapeType type,
            Vector3f he,
            float r,
            float hl,
            Vector3f axis,
            float mass
    ) {
        float ix = 1.0f;
        float iy = 1.0f;
        float iz = 1.0f;
        switch (type) {
            case SPHERE -> {
                float i = Math.max(1.0e-4f, 0.4f * mass * r * r);
                ix = i;
                iy = i;
                iz = i;
            }
            case CYLINDER -> {
                float iAxis = Math.max(1.0e-4f, 0.5f * mass * r * r);
                float iPerp = Math.max(1.0e-4f, (1.0f / 12.0f) * mass * (3.0f * r * r + 4.0f * hl * hl));
                if (Math.abs(axis.x) >= Math.abs(axis.y) && Math.abs(axis.x) >= Math.abs(axis.z)) {
                    ix = iAxis;
                    iy = iPerp;
                    iz = iPerp;
                } else if (Math.abs(axis.z) >= Math.abs(axis.x) && Math.abs(axis.z) >= Math.abs(axis.y)) {
                    ix = iPerp;
                    iy = iPerp;
                    iz = iAxis;
                } else {
                    ix = iPerp;
                    iy = iAxis;
                    iz = iPerp;
                }
            }
            case CAPSULE -> {
                float vc = (float) (Math.PI * r * r * 2.0 * hl);
                float vs = (float) ((4.0 / 3.0) * Math.PI * r * r * r);
                float denom = Math.max(1.0e-5f, vc + vs);
                float mc = mass * (vc / denom);
                float ms = mass - mc;
                float iAxis = Math.max(1.0e-4f, 0.5f * mc * r * r + 0.4f * ms * r * r);
                float iPerp = Math.max(1.0e-4f,
                        mc * (0.25f * r * r + (1.0f / 3.0f) * hl * hl)
                                + ms * (0.4f * r * r + hl * hl + 0.75f * r * hl));
                if (Math.abs(axis.x) >= Math.abs(axis.y) && Math.abs(axis.x) >= Math.abs(axis.z)) {
                    ix = iAxis;
                    iy = iPerp;
                    iz = iPerp;
                } else if (Math.abs(axis.z) >= Math.abs(axis.x) && Math.abs(axis.z) >= Math.abs(axis.y)) {
                    ix = iPerp;
                    iy = iPerp;
                    iz = iAxis;
                } else {
                    ix = iPerp;
                    iy = iAxis;
                    iz = iPerp;
                }
            }
            case CONVEX_POLYHEDRON -> {
                float scaleFactor = 0.75f;
                ix = Math.max(1.0e-4f, scaleFactor * (1.0f / 3.0f) * mass * (he.y * he.y + he.z * he.z));
                iy = Math.max(1.0e-4f, scaleFactor * (1.0f / 3.0f) * mass * (he.x * he.x + he.z * he.z));
                iz = Math.max(1.0e-4f, scaleFactor * (1.0f / 3.0f) * mass * (he.x * he.x + he.y * he.y));
            }
            case BOX, HUMANOID -> {
                ix = Math.max(1.0e-4f, (1.0f / 3.0f) * mass * (he.y * he.y + he.z * he.z));
                iy = Math.max(1.0e-4f, (1.0f / 3.0f) * mass * (he.x * he.x + he.z * he.z));
                iz = Math.max(1.0e-4f, (1.0f / 3.0f) * mass * (he.x * he.x + he.y * he.y));
            }
        }
        return new Vector3f(1.0f / ix, 1.0f / iy, 1.0f / iz);
    }

    private static Vector3f sanitizeCenter(@Nullable Vector3f c) {
        if (c == null) {
            return new Vector3f();
        }
        return new Vector3f(
                clampSignedExtent(c.x),
                clampSignedExtent(c.y),
                clampSignedExtent(c.z)
        );
    }

    private static Vector3f sanitizeHalfExtents(@Nullable Vector3f he) {
        if (he == null) {
            return new Vector3f(0.3f, 0.3f, 0.3f);
        }
        return new Vector3f(
                clampExtent(he.x),
                clampExtent(he.y),
                clampExtent(he.z)
        );
    }

    private static Vector3f sanitizeAxis(@Nullable Vector3f axis) {
        if (axis == null || !Float.isFinite(axis.x) || !Float.isFinite(axis.y) || !Float.isFinite(axis.z)) {
            return new Vector3f(0.0f, 1.0f, 0.0f);
        }
        float len = axis.length();
        if (len < 1.0e-5f) {
            return new Vector3f(0.0f, 1.0f, 0.0f);
        }
        return new Vector3f(axis).div(len);
    }

    private static List<Vector3f> copyContactVertices(@Nullable List<Vector3f> verts) {
        if (verts == null || verts.isEmpty()) {
            return List.of();
        }
        int count = Math.min(MAX_CONTACT_VERTICES, verts.size());
        List<Vector3f> copy = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Vector3f v = verts.get(i);
            if (v != null && Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z)) {
                copy.add(new Vector3f(
                        clampSignedExtent(v.x),
                        clampSignedExtent(v.y),
                        clampSignedExtent(v.z)
                ));
            }
        }
        return List.copyOf(copy);
    }

    private static float clampExtent(float v) {
        if (!Float.isFinite(v)) {
            return 0.3f;
        }
        return Math.max(MIN_EXTENT, Math.min(MAX_EXTENT, Math.abs(v)));
    }

    private static float clampSignedExtent(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(-MAX_EXTENT, Math.min(MAX_EXTENT, v));
    }

    private static float clampNonNegative(float v, float max) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(max, v));
    }

    private static float clampMass(float v) {
        if (!Float.isFinite(v)) {
            return 4.0f;
        }
        return Math.max(MIN_MASS, Math.min(MAX_MASS, v));
    }

    private static float clampUnit(float v, float max) {
        if (!Float.isFinite(v)) {
            return 0.3f;
        }
        return Math.max(0.0f, Math.min(max, v));
    }
}
