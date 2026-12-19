package com.gmodmodels.common.physics;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Sequential-impulse (PGS) 3D rigid-body physics engine with substepping, internal voxel-seam
 * occlusion filtering, rolling/tumbling dynamics, and split-impulse positional projection.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class RigidBodyPhysicsEngine {
    public static final float TICK_DT = 0.05f;
    public static final int SUBSTEPS = 4;
    public static final float SUB_DT = TICK_DT / SUBSTEPS;
    public static final int SOLVER_ITERATIONS = 5;
    public static final float GRAVITY = -22.0f;
    public static final float WATER_BUOYANCY = 28.0f;
    public static final float MAX_LINEAR_SPEED = 72.0f;
    public static final float MAX_ANGULAR_SPEED = 24.0f;
    public static final float RESTITUTION_VELOCITY_THRESHOLD = 1.6f;

    private static final float SLEEP_LINEAR_SPEED_SQ = 0.16f * 0.16f;
    private static final float SLEEP_ANGULAR_SPEED_SQ = 0.20f * 0.20f;
    private static final int SLEEP_TICKS_REQUIRED = 8;

    private RigidBodyPhysicsEngine() {
    }

    private static final class Contact {
        final Vector3f r = new Vector3f();
        final Vector3f normal = new Vector3f();
        final Vector3f t1 = new Vector3f();
        final Vector3f t2 = new Vector3f();
        float penetration;
        float normalMass;
        float tangentMass1;
        float tangentMass2;
        float targetBounceVel;
        float accNormal;
        float accTangent1;
        float accTangent2;
        float frictionMu;
    }

    /**
     * Advances {@code state} by 1 Minecraft tick (0.05s) across {@link #SUBSTEPS} substeps.
     *
     * @return {@code true} if the rigid body has settled statically and can go to sleep.
     */
    public static boolean stepTick(RigidBodyState state, PhysicsShapeProfile profile, VoxelCollider collider) {
        if (state == null || profile == null) {
            return true;
        }
        state.maxImpactSpeed = 0.0f;
        state.grounded = false;

        double maxR = profile.maxBoundingRadius();
        double speed = state.linearVelocity.length();
        double pad = maxR + speed * TICK_DT + 0.35;
        AABB broadphase = new AABB(
                state.comPosition.x - pad,
                state.comPosition.y - pad,
                state.comPosition.z - pad,
                state.comPosition.x + pad,
                state.comPosition.y + pad,
                state.comPosition.z + pad
        );
        List<AABB> boxes = new ArrayList<>(16);
        if (collider != null) {
            collider.collectSolidBoxes(broadphase, boxes);
        }

        List<Contact> contacts = new ArrayList<>(24);
        Matrix3f rotMat = new Matrix3f();
        Matrix3f invInertiaWorld = new Matrix3f();

        for (int sub = 0; sub < SUBSTEPS; sub++) {
            // 1. External forces (gravity, buoyancy, drag)
            double accelY = GRAVITY;
            if (state.inWater) {
                accelY += WATER_BUOYANCY;
            }
            state.linearVelocity.y += accelY * SUB_DT;

            double linDamp = Math.exp(-(profile.linearDamping() + (state.inWater ? 3.5f : 0.0f)) * SUB_DT);
            double angDamp = Math.exp(-(profile.angularDamping() + (state.inWater ? 3.5f : 0.0f)) * SUB_DT);
            state.linearVelocity.mul(linDamp);
            state.angularVelocity.mul((float) angDamp);

            clampVelocities(state);

            // 2. Tentative position & exponential-map orientation integration
            state.comPosition.add(
                    state.linearVelocity.x * SUB_DT,
                    state.linearVelocity.y * SUB_DT,
                    state.linearVelocity.z * SUB_DT
            );
            integrateOrientation(state.orientation, state.angularVelocity, SUB_DT);

            // 3. World-space inverse inertia tensor I^-1 = R * diag(invI_local) * R^T
            computeWorldInvInertia(state.orientation, profile.invInertiaLocal(), rotMat, invInertiaWorld);

            // 4. Generate contacts against world voxel AABBs
            contacts.clear();
            if (!boxes.isEmpty()) {
                generateContacts(state, profile, boxes, contacts);
            }

            if (!contacts.isEmpty()) {
                float invMass = 1.0f / profile.mass();
                prepareContacts(state, profile, invMass, invInertiaWorld, contacts);

                // 5. PGS sequential impulse solver
                for (int iter = 0; iter < SOLVER_ITERATIONS; iter++) {
                    solveContactIteration(state, invMass, invInertiaWorld, contacts);
                }

                // 6. Split-impulse positional projection (no artificial bounce injection)
                applyPositionalProjection(state, contacts);
            }

            // 7. Grounded shape-specific rolling/settling behaviors
            if (state.grounded) {
                applyGroundedShapeDynamics(state, profile, SUB_DT);
            }
            clampVelocities(state);
        }

        // 8. Static stability check & sleep evaluation
        if (state.grounded
                && !state.inWater
                && state.linearVelocity.lengthSquared() < SLEEP_LINEAR_SPEED_SQ
                && state.angularVelocity.lengthSquared() < SLEEP_ANGULAR_SPEED_SQ) {
            if (applyInstabilityNudgeIfNeeded(state, profile)) {
                state.sleepTicks = 0;
                return false;
            }
            state.sleepTicks++;
            if (state.sleepTicks >= SLEEP_TICKS_REQUIRED) {
                state.resetVelocity();
                if (profile.shapeType() == PhysicsShapeType.BOX) {
                    snapBoxFlatIfNearlyLevel(state.orientation);
                }
                return true;
            }
            return false;
        } else {
            state.sleepTicks = 0;
            return false;
        }
    }

    /**
     * Resolves rigid-body collision between two dynamic or dynamic/kinematic prop states.
     */
    public static boolean resolveEntityPairCollision(
            RigidBodyState a,
            PhysicsShapeProfile profA,
            RigidBodyState b,
            PhysicsShapeProfile profB,
            boolean bMovable
    ) {
        Vector3d delta = new Vector3d(b.comPosition).sub(a.comPosition);
        double distSq = delta.lengthSquared();
        if (distSq < 1.0e-8) {
            delta.set(1.0, 0.0, 0.0);
            distSq = 1.0;
        }
        double dist = Math.sqrt(distSq);
        Vector3f dirAB = new Vector3f((float) (delta.x / dist), (float) (delta.y / dist), (float) (delta.z / dist));
        Vector3f dirBA = new Vector3f(dirAB).negate();

        float extA = profA.supportExtent(a.orientation, dirAB);
        float extB = profB.supportExtent(b.orientation, dirBA);
        double pen = (extA + extB) - dist;
        if (pen <= 0.0) {
            return false;
        }

        double invMassA = 1.0 / profA.mass();
        double invMassB = bMovable ? (1.0 / profB.mass()) : 0.0;
        double totalInvMass = invMassA + invMassB;
        if (totalInvMass <= 0.0) {
            return false;
        }

        // Separate overlap
        double push = Math.max(0.0, pen - 0.002) * 0.65;
        a.comPosition.add(-dirAB.x * push * (invMassA / totalInvMass),
                -dirAB.y * push * (invMassA / totalInvMass),
                -dirAB.z * push * (invMassA / totalInvMass));
        if (bMovable) {
            b.comPosition.add(dirAB.x * push * (invMassB / totalInvMass),
                    dirAB.y * push * (invMassB / totalInvMass),
                    dirAB.z * push * (invMassB / totalInvMass));
        }

        Vector3d relVel = new Vector3d(b.linearVelocity).sub(a.linearVelocity);
        double vn = relVel.x * dirAB.x + relVel.y * dirAB.y + relVel.z * dirAB.z;
        if (vn >= 0.0) {
            return true;
        }

        double e = Math.min(profA.restitution(), profB.restitution());
        if (vn > -RESTITUTION_VELOCITY_THRESHOLD) {
            e = 0.0;
        }
        double jn = -(1.0 + e) * vn / totalInvMass;

        Vector3d impulse = new Vector3d(dirAB.x * jn, dirAB.y * jn, dirAB.z * jn);
        a.linearVelocity.sub(impulse.x * invMassA, impulse.y * invMassA, impulse.z * invMassA);
        if (bMovable) {
            b.linearVelocity.add(impulse.x * invMassB, impulse.y * invMassB, impulse.z * invMassB);
        }

        // Tangential & offset spin transfer
        Vector3f contactWorld = new Vector3f(
                (float) (a.comPosition.x + dirAB.x * extA),
                (float) (a.comPosition.y + dirAB.y * extA),
                (float) (a.comPosition.z + dirAB.z * extA)
        );
        Vector3f rA = new Vector3f(contactWorld).sub((float) a.comPosition.x, (float) a.comPosition.y, (float) a.comPosition.z);
        Vector3f rB = new Vector3f(contactWorld).sub((float) b.comPosition.x, (float) b.comPosition.y, (float) b.comPosition.z);

        Vector3f tangentImpulse = new Vector3f(
                (float) (relVel.x - vn * dirAB.x),
                (float) (relVel.y - vn * dirAB.y),
                (float) (relVel.z - vn * dirAB.z)
        );
        float tLen = tangentImpulse.length();
        if (tLen > 1.0e-4f) {
            tangentImpulse.div(tLen);
            float jt = Math.min((float) (jn * 0.45), tLen * 0.35f / (float) totalInvMass);
            Vector3f jVec = new Vector3f(tangentImpulse).mul(jt);

            Matrix3f rot = new Matrix3f();
            Matrix3f invIA = new Matrix3f();
            computeWorldInvInertia(a.orientation, profA.invInertiaLocal(), rot, invIA);
            Vector3f tauA = new Vector3f(rA).cross(jVec);
            invIA.transform(tauA);
            a.angularVelocity.add(tauA);

            if (bMovable) {
                Matrix3f invIB = new Matrix3f();
                computeWorldInvInertia(b.orientation, profB.invInertiaLocal(), rot, invIB);
                Vector3f tauB = new Vector3f(rB).cross(new Vector3f(jVec).negate());
                invIB.transform(tauB);
                b.angularVelocity.add(tauB);
            }
        } else {
            // Impart subtle spin from contact direction vs rolling axis
            float spinScale = (float) Math.min(4.0, Math.abs(vn) * 0.45);
            Vector3f rollAxis = new Vector3f(0.0f, 1.0f, 0.0f).cross(dirAB);
            if (rollAxis.lengthSquared() > 1.0e-5f) {
                rollAxis.normalize();
                a.angularVelocity.add(new Vector3f(rollAxis).mul(-spinScale));
                if (bMovable) {
                    b.angularVelocity.add(new Vector3f(rollAxis).mul(spinScale));
                }
            }
        }

        a.sleepTicks = 0;
        b.sleepTicks = 0;
        clampVelocities(a);
        if (bMovable) {
            clampVelocities(b);
        }
        return true;
    }

    /**
     * Applies a linear push and rolling/tumbling torque (e.g., player bump, kick, or melee hit).
     */
    public static void applyBumpImpulse(
            RigidBodyState state,
            PhysicsShapeProfile profile,
            Vec3 impulseDir,
            double bumpSpeed,
            double contactRelY
    ) {
        if (state == null || profile == null || impulseDir == null || impulseDir.lengthSqr() < 1.0e-8) {
            return;
        }
        Vec3 dir = impulseDir.normalize();
        float massFactor = 4.0f / Math.max(1.2f, profile.mass());
        double scaledSpeed = bumpSpeed * Math.max(0.35, Math.min(1.6, massFactor));

        state.linearVelocity.add(dir.x * scaledSpeed, dir.y * scaledSpeed, dir.z * scaledSpeed);

        Vector3f spinAxis = new Vector3f(0.0f, 1.0f, 0.0f).cross((float) dir.x, (float) dir.y, (float) dir.z);
        if (spinAxis.lengthSquared() > 1.0e-5f) {
            spinAxis.normalize();
            float invRadius = 1.0f / Math.max(0.20f, profile.radius());
            float torqueSign = (profile.shapeType() == PhysicsShapeType.SPHERE
                    || profile.shapeType() == PhysicsShapeType.CYLINDER
                    || profile.shapeType() == PhysicsShapeType.CAPSULE)
                    ? 1.0f
                    : (float) (contactRelY < 0.0 ? 0.9 : -0.9);
            float angMag = (float) (scaledSpeed * invRadius * 0.75) * torqueSign;
            state.angularVelocity.add(spinAxis.mul(angMag));
        }

        state.sleepTicks = 0;
        clampVelocities(state);
    }

    private static void generateContacts(
            RigidBodyState state,
            PhysicsShapeProfile profile,
            List<AABB> boxes,
            List<Contact> outContacts
    ) {
        float cx = (float) state.comPosition.x;
        float cy = (float) state.comPosition.y;
        float cz = (float) state.comPosition.z;

        switch (profile.shapeType()) {
            case SPHERE -> generateSphereContacts(cx, cy, cz, profile.radius(), boxes, outContacts);
            case BOX, HUMANOID, CONVEX_POLYHEDRON -> {
                generateVertexContacts(cx, cy, cz, state.orientation, profile.contactVertices(), boxes, outContacts);
                if (profile.shapeType() == PhysicsShapeType.BOX) {
                    generateBoxReverseContacts(cx, cy, cz, state.orientation, profile.halfExtents(), boxes, outContacts);
                } else if (profile.shapeType() == PhysicsShapeType.HUMANOID) {
                    Vector3f he = profile.halfExtents();
                    generateBoxReverseContacts(cx, cy, cz, state.orientation,
                            new Vector3f(he.x * 0.90f, he.y * 0.90f, he.z * 0.90f), boxes, outContacts);
                }
            }
            case CYLINDER -> {
                generateVertexContacts(cx, cy, cz, state.orientation, profile.contactVertices(), boxes, outContacts);
                generateSegmentContacts(cx, cy, cz, state.orientation, profile.principalAxis(),
                        profile.halfLength(), profile.radius(), false, boxes, outContacts);
            }
            case CAPSULE -> generateSegmentContacts(cx, cy, cz, state.orientation, profile.principalAxis(),
                    profile.halfLength(), profile.radius(), true, boxes, outContacts);
        }
    }

    private static void generateSphereContacts(
            float cx, float cy, float cz,
            float radius,
            List<AABB> boxes,
            List<Contact> outContacts
    ) {
        for (int bIdx = 0; bIdx < boxes.size(); bIdx++) {
            AABB box = boxes.get(bIdx);
            double qx = clamp(cx, box.minX, box.maxX);
            double qy = clamp(cy, box.minY, box.maxY);
            double qz = clamp(cz, box.minZ, box.maxZ);

            double dx = cx - qx;
            double dy = cy - qy;
            double dz = cz - qz;
            double distSq = dx * dx + dy * dy + dz * dz;

            if (distSq > radius * radius) {
                continue;
            }

            Vector3f normal = new Vector3f();
            float penetration;
            if (distSq > 1.0e-8) {
                double dist = Math.sqrt(distSq);
                normal.set((float) (dx / dist), (float) (dy / dist), (float) (dz / dist));
                penetration = (float) (radius - dist);
            } else {
                // Center inside AABB: pick nearest unoccluded face
                if (!pickNearestUnoccludedFace(cx, cy, cz, cx, cy, cz, box, boxes, bIdx, normal)) {
                    continue;
                }
                penetration = radius + faceDepth(cx, cy, cz, box, normal);
            }

            if (isHorizontalFloorSeamGhost(normal, qy, cy, box)) {
                continue;
            }
            if (isFaceOccluded(qx, qy, qz, normal, boxes, bIdx)) {
                continue;
            }

            Contact c = new Contact();
            c.normal.set(normal);
            c.r.set(-normal.x * radius, -normal.y * radius, -normal.z * radius);
            c.penetration = penetration;
            outContacts.add(c);
        }
    }

    private static void generateVertexContacts(
            float cx, float cy, float cz,
            Quaternionf orientation,
            List<Vector3f> localVerts,
            List<AABB> boxes,
            List<Contact> outContacts
    ) {
        Vector3f worldOffset = new Vector3f();
        Vector3f normal = new Vector3f();

        for (Vector3f lv : localVerts) {
            orientation.transform(lv, worldOffset);
            float wx = cx + worldOffset.x;
            float wy = cy + worldOffset.y;
            float wz = cz + worldOffset.z;

            for (int bIdx = 0; bIdx < boxes.size(); bIdx++) {
                AABB box = boxes.get(bIdx);
                if (wx <= box.minX || wx >= box.maxX
                        || wy <= box.minY || wy >= box.maxY
                        || wz <= box.minZ || wz >= box.maxZ) {
                    continue;
                }
                if (!pickNearestUnoccludedFace(wx, wy, wz, cx, cy, cz, box, boxes, bIdx, normal)) {
                    continue;
                }
                float pen = faceDepth(wx, wy, wz, box, normal);
                if (pen <= 0.0f) {
                    continue;
                }
                Contact c = new Contact();
                c.normal.set(normal);
                c.r.set(worldOffset);
                c.penetration = pen;
                outContacts.add(c);
            }
        }
    }

    /**
     * Tests AABB top/bottom corners in OBB local space so wide boxes don't clip through small block pillars.
     */
    private static void generateBoxReverseContacts(
            float cx, float cy, float cz,
            Quaternionf orientation,
            Vector3f he,
            List<AABB> boxes,
            List<Contact> outContacts
    ) {
        Quaternionf invQ = new Quaternionf(orientation).conjugate();
        Vector3f rel = new Vector3f();
        Vector3f localPt = new Vector3f();
        Vector3f worldOffset = new Vector3f();

        for (int bIdx = 0; bIdx < boxes.size(); bIdx++) {
            AABB box = boxes.get(bIdx);
            // Quick broadphase AABB overlap reject
            float maxR = he.length();
            if (box.maxX < cx - maxR || box.minX > cx + maxR
                    || box.maxY < cy - maxR || box.minY > cy + maxR
                    || box.maxZ < cz - maxR || box.minZ > cz + maxR) {
                continue;
            }
            for (int mask = 0; mask < 8; mask++) {
                double bx = (mask & 1) == 0 ? box.minX : box.maxX;
                double by = (mask & 2) == 0 ? box.minY : box.maxY;
                double bz = (mask & 4) == 0 ? box.minZ : box.maxZ;
                rel.set((float) (bx - cx), (float) (by - cy), (float) (bz - cz));
                invQ.transform(rel, localPt);
                if (Math.abs(localPt.x) >= he.x || Math.abs(localPt.y) >= he.y || Math.abs(localPt.z) >= he.z) {
                    continue;
                }
                float dx = he.x - Math.abs(localPt.x);
                float dy = he.y - Math.abs(localPt.y);
                float dz = he.z - Math.abs(localPt.z);

                Vector3f localNormal = new Vector3f();
                float pen;
                if (dy <= dx && dy <= dz) {
                    pen = dy;
                    localNormal.set(0.0f, localPt.y >= 0.0f ? -1.0f : 1.0f, 0.0f);
                } else if (dx <= dz) {
                    pen = dx;
                    localNormal.set(localPt.x >= 0.0f ? -1.0f : 1.0f, 0.0f, 0.0f);
                } else {
                    pen = dz;
                    localNormal.set(0.0f, 0.0f, localPt.z >= 0.0f ? -1.0f : 1.0f);
                }
                Vector3f normal = orientation.transform(localNormal, new Vector3f()).normalize();
                if (isHorizontalFloorSeamGhost(normal, by, cy, box)) {
                    continue;
                }
                if (isFaceOccluded(bx, by, bz, normal, boxes, bIdx)) {
                    continue;
                }

                orientation.transform(localPt, worldOffset);
                Contact c = new Contact();
                c.normal.set(normal);
                c.r.set(worldOffset);
                c.penetration = pen;
                outContacts.add(c);
            }
        }
    }

    private static void generateSegmentContacts(
            float cx, float cy, float cz,
            Quaternionf orientation,
            Vector3f localAxis,
            float halfLen,
            float radius,
            boolean includeEndpoints,
            List<AABB> boxes,
            List<Contact> outContacts
    ) {
        Vector3f axisW = orientation.transform(new Vector3f(localAxis)).normalize();
        float[] sampleT = includeEndpoints ? new float[]{-1.0f, 0.0f, 1.0f} : new float[]{-0.55f, 0.0f, 0.55f};

        for (int bIdx = 0; bIdx < boxes.size(); bIdx++) {
            AABB box = boxes.get(bIdx);
            for (float t : sampleT) {
                float sx = cx + axisW.x * (halfLen * t);
                float sy = cy + axisW.y * (halfLen * t);
                float sz = cz + axisW.z * (halfLen * t);

                double qx = clamp(sx, box.minX, box.maxX);
                double qy = clamp(sy, box.minY, box.maxY);
                double qz = clamp(sz, box.minZ, box.maxZ);

                double dx = sx - qx;
                double dy = sy - qy;
                double dz = sz - qz;
                double distSq = dx * dx + dy * dy + dz * dz;
                if (distSq > radius * radius) {
                    continue;
                }

                Vector3f normal = new Vector3f();
                float pen;
                if (distSq > 1.0e-8) {
                    double dist = Math.sqrt(distSq);
                    normal.set((float) (dx / dist), (float) (dy / dist), (float) (dz / dist));
                    pen = (float) (radius - dist);
                } else {
                    if (!pickNearestUnoccludedFace(sx, sy, sz, cx, cy, cz, box, boxes, bIdx, normal)) {
                        continue;
                    }
                    pen = radius + faceDepth(sx, sy, sz, box, normal);
                }

                if (!includeEndpoints && Math.abs(normal.dot(axisW)) > 0.75f) {
                    // End-cap hits for cylinders are already handled accurately by the 24 rim vertices
                    continue;
                }
                if (isHorizontalFloorSeamGhost(normal, qy, cy, box)) {
                    continue;
                }
                if (isFaceOccluded(qx, qy, qz, normal, boxes, bIdx)) {
                    continue;
                }

                Contact c = new Contact();
                c.normal.set(normal);
                c.r.set((sx - normal.x * radius) - cx,
                        (sy - normal.y * radius) - cy,
                        (sz - normal.z * radius) - cz);
                c.penetration = pen;
                outContacts.add(c);
            }
        }
    }

    private static boolean pickNearestUnoccludedFace(
            double wx, double wy, double wz,
            float comX, float comY, float comZ,
            AABB box,
            List<AABB> boxes,
            int selfIdx,
            Vector3f outNormal
    ) {
        double[] depths = {
                wx - box.minX,
                box.maxX - wx,
                wy - box.minY,
                box.maxY - wy,
                wz - box.minZ,
                box.maxZ - wz
        };
        float[][] normals = {
                {-1.0f, 0.0f, 0.0f},
                {1.0f, 0.0f, 0.0f},
                {0.0f, -1.0f, 0.0f},
                {0.0f, 1.0f, 0.0f},
                {0.0f, 0.0f, -1.0f},
                {0.0f, 0.0f, 1.0f}
        };

        int bestFace = -1;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int f = 0; f < 6; f++) {
            if (depths[f] < 0.0) {
                continue;
            }
            Vector3f candidateN = new Vector3f(normals[f][0], normals[f][1], normals[f][2]);
            if (isHorizontalFloorSeamGhost(candidateN, wy, comY, box)) {
                continue;
            }
            if (isFaceOccluded(wx, wy, wz, candidateN, boxes, selfIdx)) {
                continue;
            }
            if (depths[f] < bestScore) {
                bestScore = depths[f];
                bestFace = f;
            }
        }
        if (bestFace < 0) {
            return false;
        }
        outNormal.set(normals[bestFace][0], normals[bestFace][1], normals[bestFace][2]);
        return true;
    }

    private static float faceDepth(double wx, double wy, double wz, AABB box, Vector3f normal) {
        if (normal.x < -0.5f) return (float) (wx - box.minX);
        if (normal.x > 0.5f) return (float) (box.maxX - wx);
        if (normal.y < -0.5f) return (float) (wy - box.minY);
        if (normal.y > 0.5f) return (float) (box.maxY - wy);
        if (normal.z < -0.5f) return (float) (wz - box.minZ);
        return (float) (box.maxZ - wz);
    }

    private static boolean isHorizontalFloorSeamGhost(Vector3f normal, double contactY, double comY, AABB box) {
        return Math.abs(normal.y) < 0.25f
                && (box.maxY - contactY) < 0.065
                && comY > box.maxY;
    }

    private static boolean isFaceOccluded(
            double px, double py, double pz,
            Vector3f normal,
            List<AABB> boxes,
            int selfIdx
    ) {
        double probeX = px + normal.x * 0.04;
        double probeY = py + normal.y * 0.04;
        double probeZ = pz + normal.z * 0.04;
        for (int i = 0; i < boxes.size(); i++) {
            if (i == selfIdx) {
                continue;
            }
            AABB other = boxes.get(i);
            if (probeX > other.minX && probeX < other.maxX
                    && probeY > other.minY && probeY < other.maxY
                    && probeZ > other.minZ && probeZ < other.maxZ) {
                return true;
            }
        }
        return false;
    }

    private static void prepareContacts(
            RigidBodyState state,
            PhysicsShapeProfile profile,
            float invMass,
            Matrix3f invInertiaWorld,
            List<Contact> contacts
    ) {
        Vector3f tmpCross = new Vector3f();
        Vector3f tmpAng = new Vector3f();
        Vector3f ptVel = new Vector3f();

        for (Contact c : contacts) {
            if (c.normal.y > 0.45f) {
                state.grounded = true;
            }
            buildOrthonormalBasis(c.normal, c.t1, c.t2);

            c.normalMass = effectiveMass(c.r, c.normal, invMass, invInertiaWorld, tmpCross, tmpAng);
            c.tangentMass1 = effectiveMass(c.r, c.t1, invMass, invInertiaWorld, tmpCross, tmpAng);
            c.tangentMass2 = effectiveMass(c.r, c.t2, invMass, invInertiaWorld, tmpCross, tmpAng);

            pointVelocity(state, c.r, ptVel);
            float vn = ptVel.dot(c.normal);
            if (vn < 0.0f) {
                state.maxImpactSpeed = Math.max(state.maxImpactSpeed, -vn);
            }
            c.targetBounceVel = (vn < -RESTITUTION_VELOCITY_THRESHOLD)
                    ? (-profile.restitution() * vn)
                    : 0.0f;

            float vt1 = ptVel.dot(c.t1);
            float vt2 = ptVel.dot(c.t2);
            float vt = (float) Math.hypot(vt1, vt2);
            c.frictionMu = vt < 0.35f ? profile.staticFriction() : profile.dynamicFriction();
        }
    }

    private static void solveContactIteration(
            RigidBodyState state,
            float invMass,
            Matrix3f invInertiaWorld,
            List<Contact> contacts
    ) {
        Vector3f ptVel = new Vector3f();
        Vector3f impulse = new Vector3f();
        Vector3f torque = new Vector3f();

        for (Contact c : contacts) {
            // Normal impulse
            pointVelocity(state, c.r, ptVel);
            float vn = ptVel.dot(c.normal);
            float djn = (c.targetBounceVel - vn) * c.normalMass;
            float nextJn = Math.max(0.0f, c.accNormal + djn);
            float appliedJn = nextJn - c.accNormal;
            c.accNormal = nextJn;

            if (appliedJn != 0.0f) {
                impulse.set(c.normal).mul(appliedJn);
                applyImpulse(state, invMass, invInertiaWorld, c.r, impulse, torque);
            }

            // Isotropic 2D Coulomb friction cone
            pointVelocity(state, c.r, ptVel);
            float vt1 = ptVel.dot(c.t1);
            float vt2 = ptVel.dot(c.t2);
            float djt1 = -vt1 * c.tangentMass1;
            float djt2 = -vt2 * c.tangentMass2;

            float nextT1 = c.accTangent1 + djt1;
            float nextT2 = c.accTangent2 + djt2;
            float maxFriction = c.frictionMu * c.accNormal;
            float tMagSq = nextT1 * nextT1 + nextT2 * nextT2;
            if (tMagSq > maxFriction * maxFriction && tMagSq > 1.0e-12f) {
                float scale = maxFriction / (float) Math.sqrt(tMagSq);
                nextT1 *= scale;
                nextT2 *= scale;
            }
            float appliedT1 = nextT1 - c.accTangent1;
            float appliedT2 = nextT2 - c.accTangent2;
            c.accTangent1 = nextT1;
            c.accTangent2 = nextT2;

            if (appliedT1 != 0.0f || appliedT2 != 0.0f) {
                impulse.set(c.t1).mul(appliedT1).fma(appliedT2, c.t2);
                applyImpulse(state, invMass, invInertiaWorld, c.r, impulse, torque);
            }
        }
    }

    private static void applyPositionalProjection(RigidBodyState state, List<Contact> contacts) {
        double maxPosX = 0.0;
        double maxNegX = 0.0;
        double maxPosY = 0.0;
        double maxNegY = 0.0;
        double maxPosZ = 0.0;
        double maxNegZ = 0.0;

        for (Contact c : contacts) {
            float corr = Math.max(0.0f, c.penetration - 0.001f) * 0.70f;
            if (corr <= 0.0f) {
                continue;
            }
            double cx = c.normal.x * corr;
            double cy = c.normal.y * corr;
            double cz = c.normal.z * corr;
            if (cx > maxPosX) maxPosX = cx;
            if (-cx > maxNegX) maxNegX = -cx;
            if (cy > maxPosY) maxPosY = cy;
            if (-cy > maxNegY) maxNegY = -cy;
            if (cz > maxPosZ) maxPosZ = cz;
            if (-cz > maxNegZ) maxNegZ = -cz;
        }
        state.comPosition.add(maxPosX - maxNegX, maxPosY - maxNegY, maxPosZ - maxNegZ);
    }

    private static void applyGroundedShapeDynamics(
            RigidBodyState state,
            PhysicsShapeProfile profile,
            float dt
    ) {
        switch (profile.shapeType()) {
            case SPHERE -> {
                // Gentle rolling resistance only (zero artificial linear sliding brake on pure roll)
                double rollDecay = Math.exp(-profile.rollingFriction() * 20.0 * dt);
                state.angularVelocity.mul((float) rollDecay);
                if (Math.abs(state.linearVelocity.y) < 0.08) {
                    state.linearVelocity.x *= rollDecay;
                    state.linearVelocity.z *= rollDecay;
                }
            }
            case CYLINDER -> {
                Vector3f axisW = state.orientation.transform(profile.principalAxis());
                float axialComponent = state.angularVelocity.dot(axisW);
                Vector3f axialOmega = new Vector3f(axisW).mul(axialComponent);
                Vector3f perpOmega = new Vector3f(state.angularVelocity).sub(axialOmega);
                if (Math.abs(axisW.y) < 0.4f) {
                    // Lying on side: allow smooth axial rolling, damp wobble
                    float rollDecay = (float) Math.exp(-profile.rollingFriction() * 20.0 * dt);
                    float perpDecay = (float) Math.exp(-4.5 * dt);
                    axialOmega.mul(rollDecay);
                    perpOmega.mul(perpDecay);
                    state.angularVelocity.set(axialOmega).add(perpOmega);
                } else {
                    float spinDecay = (float) Math.exp(-3.0 * dt);
                    state.angularVelocity.mul(spinDecay);
                }
            }
            case CAPSULE -> {
                Vector3f axisW = state.orientation.transform(profile.principalAxis());
                if (Math.abs(axisW.y) < 0.4f) {
                    float rollDecay = (float) Math.exp(-profile.rollingFriction() * 20.0 * dt);
                    state.angularVelocity.mul(rollDecay);
                }
            }
            case BOX, CONVEX_POLYHEDRON -> {
                if (profile.shapeType() == PhysicsShapeType.BOX && maxLocalAxisVerticalAlignment(state.orientation) > 0.96f
                        && state.angularVelocity.lengthSquared() < 2.25f) {
                    float settle = (float) Math.exp(-3.0 * dt);
                    state.angularVelocity.mul(settle);
                }
            }
            case HUMANOID -> {
                Vector3f upLocal = state.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
                double speedSq = state.linearVelocity.lengthSquared();
                if (state.ragdolled) {
                    if (Math.abs(upLocal.y) < 0.28f && state.angularVelocity.lengthSquared() < 4.5f) {
                        // Settle prone/side-lying ragdoll cleanly against the ground without wobble
                        state.angularVelocity.mul((float) Math.exp(-4.5 * dt));
                    }
                } else if (upLocal.y > 0.92f && speedSq < 20.0 && state.angularVelocity.lengthSquared() < 6.25f) {
                    // Gently keep standing figures upright when bumped softly; flung figures still tumble freely
                    Vector3f restoreAxis = new Vector3f(upLocal).cross(0.0f, 1.0f, 0.0f);
                    state.angularVelocity.fma(8.5f * dt, restoreAxis);
                    state.angularVelocity.mul((float) Math.exp(-4.0 * dt));
                }
            }
        }
    }

    /**
     * Breaks precarious corner/edge equilibrium on boxes, cylinders, and capsules so they tip onto stable faces.
     */
    private static boolean applyInstabilityNudgeIfNeeded(RigidBodyState state, PhysicsShapeProfile profile) {
        switch (profile.shapeType()) {
            case BOX -> {
                float maxAlign = maxLocalAxisVerticalAlignment(state.orientation);
                if (maxAlign > 0.96f) {
                    return false;
                }
                Vector3f rx = state.orientation.transform(new Vector3f(1.0f, 0.0f, 0.0f));
                Vector3f ry = state.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
                Vector3f rz = state.orientation.transform(new Vector3f(0.0f, 0.0f, 1.0f));
                Vector3f dominant = Math.abs(rx.y) >= Math.abs(ry.y)
                        ? (Math.abs(rx.y) >= Math.abs(rz.y) ? rx : rz)
                        : (Math.abs(ry.y) >= Math.abs(rz.y) ? ry : rz);
                if (dominant.y < 0.0f) {
                    dominant.negate();
                }
                Vector3f tipTorqueAxis = new Vector3f(0.0f, 1.0f, 0.0f).cross(dominant);
                if (tipTorqueAxis.lengthSquared() < 1.0e-5f) {
                    tipTorqueAxis.set(1.0f, 0.0f, 0.0f);
                } else {
                    tipTorqueAxis.normalize();
                }
                state.angularVelocity.add(tipTorqueAxis.mul(0.25f));
                return true;
            }
            case CYLINDER -> {
                Vector3f axisW = state.orientation.transform(profile.principalAxis());
                float ay = Math.abs(axisW.y);
                if (ay > 0.95f || ay < 0.12f) {
                    return false;
                }
                if (axisW.y < 0.0f) {
                    axisW.negate();
                }
                Vector3f tipDir = new Vector3f(axisW).cross(0.0f, 1.0f, 0.0f);
                if (tipDir.lengthSquared() < 1.0e-5f) {
                    tipDir.set(1.0f, 0.0f, 0.0f);
                } else {
                    tipDir.normalize();
                }
                state.angularVelocity.add(tipDir.mul(ay > 0.55f ? -0.22f : 0.22f));
                return true;
            }
            case CAPSULE -> {
                Vector3f axisW = state.orientation.transform(profile.principalAxis());
                float ay = Math.abs(axisW.y);
                if (ay < 0.12f) {
                    return false;
                }
                if (axisW.y < 0.0f) {
                    axisW.negate();
                }
                Vector3f tipAxis = new Vector3f(0.0f, 1.0f, 0.0f).cross(axisW);
                if (tipAxis.lengthSquared() < 1.0e-5f) {
                    tipAxis.set(1.0f, 0.0f, 0.0f);
                } else {
                    tipAxis.normalize();
                }
                state.angularVelocity.add(tipAxis.mul(0.28f));
                return true;
            }
            case HUMANOID -> {
                if (!state.ragdolled) {
                    return false;
                }
                Vector3f upW = state.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
                if (Math.abs(upW.y) > 0.25f) {
                    // A limp ragdoll must topple flat onto the ground instead of balancing upright or diagonally
                    Vector3f dir = upW.y >= 0.0f ? upW : new Vector3f(upW).negate();
                    Vector3f tipAxis = new Vector3f(0.0f, 1.0f, 0.0f).cross(dir);
                    if (tipAxis.lengthSquared() < 1.0e-5f) {
                        tipAxis.set(1.0f, 0.0f, 0.0f);
                    } else {
                        tipAxis.normalize();
                    }
                    state.angularVelocity.add(tipAxis.mul(0.55f));
                    return true;
                }
                Vector3f rx = state.orientation.transform(new Vector3f(1.0f, 0.0f, 0.0f));
                Vector3f rz = state.orientation.transform(new Vector3f(0.0f, 0.0f, 1.0f));
                if (Math.abs(rx.y) > 0.25f && Math.abs(rz.y) > 0.25f) {
                    // Tip off a precarious 45-degree belly/side edge onto a flat resting face
                    Vector3f dominant = Math.abs(rz.y) >= Math.abs(rx.y) ? rz : rx;
                    if (dominant.y < 0.0f) {
                        dominant.negate();
                    }
                    Vector3f rollAxis = new Vector3f(dominant).cross(0.0f, 1.0f, 0.0f);
                    if (rollAxis.lengthSquared() > 1.0e-5f) {
                        rollAxis.normalize();
                        state.angularVelocity.add(rollAxis.mul(0.32f));
                        return true;
                    }
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    private static float maxLocalAxisVerticalAlignment(Quaternionf q) {
        Vector3f rx = q.transform(new Vector3f(1.0f, 0.0f, 0.0f));
        Vector3f ry = q.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        Vector3f rz = q.transform(new Vector3f(0.0f, 0.0f, 1.0f));
        return Math.max(Math.abs(rx.y), Math.max(Math.abs(ry.y), Math.abs(rz.y)));
    }

    private static void snapBoxFlatIfNearlyLevel(Quaternionf q) {
        Vector3f[] axes = {
                q.transform(new Vector3f(1.0f, 0.0f, 0.0f)),
                q.transform(new Vector3f(0.0f, 1.0f, 0.0f)),
                q.transform(new Vector3f(0.0f, 0.0f, 1.0f))
        };
        int best = 0;
        float bestAbs = 0.0f;
        for (int i = 0; i < 3; i++) {
            float ay = Math.abs(axes[i].y);
            if (ay > bestAbs) {
                bestAbs = ay;
                best = i;
            }
        }
        if (bestAbs <= 0.97f) {
            return;
        }
        Vector3f chosen = axes[best];
        Vector3f targetUp = new Vector3f(0.0f, chosen.y >= 0.0f ? 1.0f : -1.0f, 0.0f);
        Quaternionf align = new Quaternionf().rotationTo(chosen, targetUp);
        q.premul(align).normalize();
    }

    private static void integrateOrientation(Quaternionf q, Vector3f omega, float dt) {
        float speed = omega.length();
        if (speed * dt < 1.0e-6f || !Float.isFinite(speed)) {
            return;
        }
        float angle = speed * dt;
        Vector3f axis = new Vector3f(omega).div(speed);
        Quaternionf dq = new Quaternionf().fromAxisAngleRad(axis, angle);
        q.premul(dq).normalize();
    }

    private static void computeWorldInvInertia(
            Quaternionf q,
            Vector3f invILocal,
            Matrix3f rotMat,
            Matrix3f outInvWorld
    ) {
        q.get(rotMat);
        // R * diag(invILocal) * R^T
        float m00 = rotMat.m00 * invILocal.x;
        float m01 = rotMat.m01 * invILocal.x;
        float m02 = rotMat.m02 * invILocal.x;
        float m10 = rotMat.m10 * invILocal.y;
        float m11 = rotMat.m11 * invILocal.y;
        float m12 = rotMat.m12 * invILocal.y;
        float m20 = rotMat.m20 * invILocal.z;
        float m21 = rotMat.m21 * invILocal.z;
        float m22 = rotMat.m22 * invILocal.z;

        outInvWorld.set(
                m00 * rotMat.m00 + m10 * rotMat.m10 + m20 * rotMat.m20,
                m00 * rotMat.m01 + m10 * rotMat.m11 + m20 * rotMat.m21,
                m00 * rotMat.m02 + m10 * rotMat.m12 + m20 * rotMat.m22,

                m01 * rotMat.m00 + m11 * rotMat.m10 + m21 * rotMat.m20,
                m01 * rotMat.m01 + m11 * rotMat.m11 + m21 * rotMat.m21,
                m01 * rotMat.m02 + m11 * rotMat.m12 + m21 * rotMat.m22,

                m02 * rotMat.m00 + m12 * rotMat.m10 + m22 * rotMat.m20,
                m02 * rotMat.m01 + m12 * rotMat.m11 + m22 * rotMat.m21,
                m02 * rotMat.m02 + m12 * rotMat.m12 + m22 * rotMat.m22
        );
    }

    private static float effectiveMass(
            Vector3f r,
            Vector3f dir,
            float invMass,
            Matrix3f invInertiaWorld,
            Vector3f tmpCross,
            Vector3f tmpAng
    ) {
        tmpCross.set(r).cross(dir);
        invInertiaWorld.transform(tmpCross, tmpAng);
        tmpAng.cross(r);
        float denom = invMass + tmpAng.dot(dir);
        return denom > 1.0e-6f ? 1.0f / denom : 0.0f;
    }

    private static void pointVelocity(RigidBodyState state, Vector3f r, Vector3f outVel) {
        outVel.set(state.angularVelocity).cross(r);
        outVel.add((float) state.linearVelocity.x, (float) state.linearVelocity.y, (float) state.linearVelocity.z);
    }

    private static void applyImpulse(
            RigidBodyState state,
            float invMass,
            Matrix3f invInertiaWorld,
            Vector3f r,
            Vector3f impulse,
            Vector3f tmpTorque
    ) {
        state.linearVelocity.add(impulse.x * invMass, impulse.y * invMass, impulse.z * invMass);
        tmpTorque.set(r).cross(impulse);
        invInertiaWorld.transform(tmpTorque);
        state.angularVelocity.add(tmpTorque);
    }

    private static void buildOrthonormalBasis(Vector3f n, Vector3f t1, Vector3f t2) {
        if (Math.abs(n.y) < 0.9f) {
            t1.set(0.0f, 1.0f, 0.0f).cross(n).normalize();
        } else {
            t1.set(1.0f, 0.0f, 0.0f).cross(n).normalize();
        }
        t2.set(n).cross(t1).normalize();
    }

    private static void clampVelocities(RigidBodyState state) {
        double linSq = state.linearVelocity.lengthSquared();
        if (!Double.isFinite(linSq)) {
            state.linearVelocity.set(0.0, 0.0, 0.0);
        } else if (linSq > (double) MAX_LINEAR_SPEED * MAX_LINEAR_SPEED) {
            state.linearVelocity.normalize().mul(MAX_LINEAR_SPEED);
        }
        float angSq = state.angularVelocity.lengthSquared();
        if (!Float.isFinite(angSq)) {
            state.angularVelocity.set(0.0f, 0.0f, 0.0f);
        } else if (angSq > MAX_ANGULAR_SPEED * MAX_ANGULAR_SPEED) {
            state.angularVelocity.normalize().mul(MAX_ANGULAR_SPEED);
        }
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
