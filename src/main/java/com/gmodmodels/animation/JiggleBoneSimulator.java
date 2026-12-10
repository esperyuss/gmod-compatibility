package com.gmodmodels.animation;

import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.source.model.JiggleBoneParams;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stateful per-{@code instanceKey} physics solver for Source {@code mstudiojigglebone_t} chains.
 *
 * <p>Supports {@link JiggleBoneParams#IS_FLEXIBLE}, {@link JiggleBoneParams#IS_RIGID},
 * {@link JiggleBoneParams#HAS_BASE_SPRING}, yaw/pitch/angle/length constraints, clamped sub-stepped
 * integration ({@code dt <= 0.05f}), and a {@code > 3.0} block teleport snap guard.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class JiggleBoneSimulator {

    public static final float MAX_DT_SECONDS = 0.05f;
    public static final float TELEPORT_DISTANCE_BLOCKS = 3.0f;
    private static final float SUBSTEP_DT = 1.0f / 120.0f;
    private static final int DEFAULT_MAX_INSTANCES = 512;

    private final int maxInstances;
    private final Map<String, InstanceState> instances;

    public JiggleBoneSimulator() {
        this(DEFAULT_MAX_INSTANCES);
    }

    public JiggleBoneSimulator(int maxInstances) {
        this.maxInstances = Math.max(16, maxInstances);
        this.instances = new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, InstanceState> eldest) {
                return size() > JiggleBoneSimulator.this.maxInstances;
            }
        };
    }

    private static final class BoneState {
        final Vector3f basePos = new Vector3f();
        final Vector3f baseVel = new Vector3f();
        final Vector3f tipPos = new Vector3f();
        final Vector3f tipVel = new Vector3f();
        boolean initialized;
    }

    private static final class InstanceState {
        final Vector3f lastRootWorldPos = new Vector3f();
        final Map<Integer, BoneState> bones = new HashMap<>();
        boolean hasRootPos;
    }

    /**
     * Simulates all jiggle bones on {@code model} for {@code instanceKey}, updating {@code worldBoneMatrices}
     * and {@code skinningMatrices} in place.
     */
    public synchronized void simulate(
            String instanceKey,
            LoadedSourceModel model,
            EntityAnimInput input,
            float dtSeconds,
            Matrix4f[] worldBoneMatrices,
            Matrix4f[] skinningMatrices
    ) {
        if (model == null || input == null || worldBoneMatrices == null || skinningMatrices == null) {
            return;
        }
        List<SourceBone> bones = model.bones();
        int boneCount = bones.size();
        if (boneCount == 0 || worldBoneMatrices.length < boneCount || skinningMatrices.length < boneCount) {
            return;
        }

        boolean hasAnyJiggle = false;
        for (int i = 0; i < boneCount; i++) {
            if (bones.get(i).jiggleParams() != null) {
                hasAnyJiggle = true;
                break;
            }
        }
        if (!hasAnyJiggle) {
            return;
        }

        String key = (instanceKey != null && !instanceKey.isBlank()) ? instanceKey : "__default__";
        InstanceState inst = instances.computeIfAbsent(key, k -> new InstanceState());

        Vector3f rootWorldPos = input.worldPosition();
        boolean teleported = inst.hasRootPos
                && rootWorldPos.distance(inst.lastRootWorldPos) > TELEPORT_DISTANCE_BLOCKS;
        inst.lastRootWorldPos.set(rootWorldPos);
        inst.hasRootPos = true;

        float dt = Float.isFinite(dtSeconds) && dtSeconds > 0.0f
                ? Math.min(dtSeconds, MAX_DT_SECONDS)
                : 0.0f;

        float bodyYawRad = (float) Math.toRadians(Float.isFinite(input.bodyYawDeg()) ? -input.bodyYawDeg() : 0.0f);
        Matrix4f entityWorld = new Matrix4f().translation(rootWorldPos).rotateY(bodyYawRad);
        Matrix4f entityWorldInv = new Matrix4f(entityWorld).invert();
        float totalScale = Math.max(1e-4f, model.recommendedScale() * input.config().scale());

        // Track cumulative parent delta in model space so children of a jigglebone follow it
        Matrix4f[] childPropagation = new Matrix4f[boneCount];

        Matrix4f restWorld = new Matrix4f();
        Vector4f tmpCol = new Vector4f();
        Vector3f goalBasePos = new Vector3f();
        Vector3f goalLeft = new Vector3f();
        Vector3f goalUp = new Vector3f();
        Vector3f goalForward = new Vector3f();

        for (int i = 0; i < boneCount; i++) {
            SourceBone bone = bones.get(i);
            int parentIdx = bone.parentIndex();

            // Propagate parent jiggle offset to children first
            Matrix4f originalModelBone = new Matrix4f(worldBoneMatrices[i]);
            if (parentIdx >= 0 && parentIdx < i && childPropagation[parentIdx] != null) {
                worldBoneMatrices[i] = new Matrix4f(childPropagation[parentIdx]).mul(originalModelBone);
                skinningMatrices[i] = new Matrix4f(worldBoneMatrices[i]).mul(bone.poseToBone());
            }

            JiggleBoneParams params = bone.jiggleParams();
            if (params == null) {
                if (parentIdx >= 0 && parentIdx < i && childPropagation[parentIdx] != null) {
                    childPropagation[i] = childPropagation[parentIdx];
                }
                continue;
            }

            restWorld.set(entityWorld).mul(worldBoneMatrices[i]);
            restWorld.getTranslation(goalBasePos);
            restWorld.getColumn(0, tmpCol);
            goalLeft.set(tmpCol.x, tmpCol.y, tmpCol.z).normalize();
            restWorld.getColumn(1, tmpCol);
            goalUp.set(tmpCol.x, tmpCol.y, tmpCol.z).normalize();
            restWorld.getColumn(2, tmpCol);
            goalForward.set(tmpCol.x, tmpCol.y, tmpCol.z).normalize();

            if (!isFiniteVec(goalBasePos) || !isFiniteVec(goalForward) || goalForward.lengthSquared() < 1e-6f) {
                continue;
            }

            float effectiveLength = Math.max(1e-4f, (params.length() > 1e-4f ? params.length() : 0.1f) * totalScale);
            BoneState bs = inst.bones.computeIfAbsent(i, k -> new BoneState());

            if (!bs.initialized || teleported) {
                snapToRest(bs, goalBasePos, goalForward, effectiveLength);
                continue;
            }

            if (dt > 0.0f) {
                integrateBone(bs, params, goalBasePos, goalLeft, goalUp, goalForward, effectiveLength, totalScale, dt);
            }

            // Reconstruct bone transform from simulated (basePos, tipPos)
            Vector3f dir = new Vector3f(bs.tipPos).sub(bs.basePos);
            if (dir.lengthSquared() < 1e-10f) {
                dir.set(goalForward);
            } else {
                dir.normalize();
            }

            Quaternionf worldRotDelta = new Quaternionf().rotationTo(goalForward, dir);
            Matrix4f simWorld = new Matrix4f(restWorld);
            // Apply worldRotDelta around goalBasePos, then shift translation to bs.basePos
            Vector3f c0 = new Vector3f();
            Vector3f c1 = new Vector3f();
            Vector3f c2 = new Vector3f();
            restWorld.getColumn(0, tmpCol);
            c0.set(tmpCol.x, tmpCol.y, tmpCol.z);
            restWorld.getColumn(1, tmpCol);
            c1.set(tmpCol.x, tmpCol.y, tmpCol.z);
            restWorld.getColumn(2, tmpCol);
            c2.set(tmpCol.x, tmpCol.y, tmpCol.z);
            worldRotDelta.transform(c0);
            worldRotDelta.transform(c1);
            worldRotDelta.transform(c2);
            simWorld.setColumn(0, new Vector4f(c0, 0.0f));
            simWorld.setColumn(1, new Vector4f(c1, 0.0f));
            simWorld.setColumn(2, new Vector4f(c2, 0.0f));
            simWorld.setTranslation(bs.basePos);

            Matrix4f newModelBone = new Matrix4f(entityWorldInv).mul(simWorld);
            Matrix4f invOld = new Matrix4f(originalModelBone).invert();
            childPropagation[i] = new Matrix4f(newModelBone).mul(invOld);

            worldBoneMatrices[i] = newModelBone;
            skinningMatrices[i] = new Matrix4f(newModelBone).mul(bone.poseToBone());
        }
    }

    public synchronized void evictInstance(String instanceKey) {
        if (instanceKey != null) {
            instances.remove(instanceKey);
        }
    }

    public synchronized void clearAll() {
        instances.clear();
    }

    public synchronized int trackedInstanceCount() {
        return instances.size();
    }

    private static void snapToRest(BoneState bs, Vector3f goalBasePos, Vector3f goalForward, float effectiveLength) {
        bs.basePos.set(goalBasePos);
        bs.baseVel.zero();
        bs.tipPos.set(goalBasePos).fma(effectiveLength, goalForward);
        bs.tipVel.zero();
        bs.initialized = true;
    }

    private static void integrateBone(
            BoneState bs,
            JiggleBoneParams params,
            Vector3f goalBasePos,
            Vector3f goalLeft,
            Vector3f goalUp,
            Vector3f goalForward,
            float effectiveLength,
            float totalScale,
            float dt
    ) {
        int substeps = Math.max(1, (int) Math.ceil(dt / SUBSTEP_DT));
        float subDt = dt / substeps;

        Vector3f baseOffset = new Vector3f();
        Vector3f tipOffset = new Vector3f();
        Vector3f goalTip = new Vector3f();
        Vector3f accel = new Vector3f();

        for (int step = 0; step < substeps; step++) {
            // 1. Base spring
            if (params.hasFlag(JiggleBoneParams.HAS_BASE_SPRING)) {
                baseOffset.set(bs.basePos).sub(goalBasePos);
                float mass = params.baseMass() > 1e-4f ? params.baseMass() : 1.0f;
                float stiffness = Math.max(0.0f, params.baseStiffness());
                float damping = Math.max(0.0f, params.baseDamping());

                accel.set(baseOffset).mul(-stiffness).fma(-damping, bs.baseVel).div(mass);
                if (params.baseMass() > 0.0f) {
                    accel.y -= 9.81f * 0.08f;
                }
                bs.baseVel.fma(subDt, accel);
                bs.basePos.fma(subDt, bs.baseVel);

                clampBaseSpring(bs, params, goalBasePos, goalLeft, goalUp, goalForward, totalScale);
            } else {
                bs.basePos.set(goalBasePos);
                bs.baseVel.zero();
            }

            // 2. Tip pendulum
            goalTip.set(bs.basePos).fma(effectiveLength, goalForward);
            boolean isFlexible = params.hasFlag(JiggleBoneParams.IS_FLEXIBLE);
            boolean isRigid = params.hasFlag(JiggleBoneParams.IS_RIGID);

            if (isFlexible || isRigid) {
                tipOffset.set(bs.tipPos).sub(goalTip);
                float ox = tipOffset.dot(goalLeft);
                float oy = tipOffset.dot(goalUp);
                float oz = tipOffset.dot(goalForward);

                float vx = bs.tipVel.dot(goalLeft);
                float vy = bs.tipVel.dot(goalUp);
                float vz = bs.tipVel.dot(goalForward);

                float ax = -Math.max(0.0f, params.yawStiffness()) * ox - Math.max(0.0f, params.yawDamping()) * vx;
                float ay = -Math.max(0.0f, params.pitchStiffness()) * oy - Math.max(0.0f, params.pitchDamping()) * vy;
                float az = isFlexible
                        ? -Math.max(0.0f, params.alongStiffness()) * oz - Math.max(0.0f, params.alongDamping()) * vz
                        : 0.0f;

                float tipMass = params.tipMass() > 1e-4f ? params.tipMass() : 1.0f;
                accel.set(0.0f, 0.0f, 0.0f)
                        .fma(ax / tipMass, goalLeft)
                        .fma(ay / tipMass, goalUp)
                        .fma(az / tipMass, goalForward);
                if (params.tipMass() > 0.0f) {
                    accel.y -= 9.81f * 0.08f * params.tipMass();
                }

                bs.tipVel.fma(subDt, accel);
                bs.tipPos.fma(subDt, bs.tipVel);

                if (isRigid || params.hasFlag(JiggleBoneParams.HAS_LENGTH_CONSTRAINT)) {
                    enforceRigidLength(bs, goalForward, effectiveLength);
                }
            } else {
                // Only base spring active; keep tip rigidly aligned with rest direction
                bs.tipPos.set(goalTip);
                bs.tipVel.set(bs.baseVel);
            }

            // 3. Angular constraints (yaw, pitch, cone angle)
            applyAngularConstraints(bs, params, goalLeft, goalUp, goalForward, effectiveLength, isRigid || params.hasFlag(JiggleBoneParams.HAS_LENGTH_CONSTRAINT));
        }

        if (!isFiniteVec(bs.basePos) || !isFiniteVec(bs.tipPos)) {
            snapToRest(bs, goalBasePos, goalForward, effectiveLength);
        }
    }

    private static void clampBaseSpring(
            BoneState bs,
            JiggleBoneParams params,
            Vector3f goalBasePos,
            Vector3f goalLeft,
            Vector3f goalUp,
            Vector3f goalForward,
            float totalScale
    ) {
        Vector3f rel = new Vector3f(bs.basePos).sub(goalBasePos);
        float l = rel.dot(goalLeft);
        float u = rel.dot(goalUp);
        float f = rel.dot(goalForward);

        float vl = bs.baseVel.dot(goalLeft);
        float vu = bs.baseVel.dot(goalUp);
        float vf = bs.baseVel.dot(goalForward);

        float minL = Math.min(params.baseMinLeft(), params.baseMaxLeft()) * totalScale;
        float maxL = Math.max(params.baseMinLeft(), params.baseMaxLeft()) * totalScale;
        if (l < minL) {
            l = minL;
            if (vl < 0.0f) vl = 0.0f;
            vu *= Math.max(0.0f, 1.0f - params.baseLeftFriction());
            vf *= Math.max(0.0f, 1.0f - params.baseLeftFriction());
        } else if (l > maxL) {
            l = maxL;
            if (vl > 0.0f) vl = 0.0f;
            vu *= Math.max(0.0f, 1.0f - params.baseLeftFriction());
            vf *= Math.max(0.0f, 1.0f - params.baseLeftFriction());
        }

        float minU = Math.min(params.baseMinUp(), params.baseMaxUp()) * totalScale;
        float maxU = Math.max(params.baseMinUp(), params.baseMaxUp()) * totalScale;
        if (u < minU) {
            u = minU;
            if (vu < 0.0f) vu = 0.0f;
            vl *= Math.max(0.0f, 1.0f - params.baseUpFriction());
            vf *= Math.max(0.0f, 1.0f - params.baseUpFriction());
        } else if (u > maxU) {
            u = maxU;
            if (vu > 0.0f) vu = 0.0f;
            vl *= Math.max(0.0f, 1.0f - params.baseUpFriction());
            vf *= Math.max(0.0f, 1.0f - params.baseUpFriction());
        }

        float minF = Math.min(params.baseMinForward(), params.baseMaxForward()) * totalScale;
        float maxF = Math.max(params.baseMinForward(), params.baseMaxForward()) * totalScale;
        if (f < minF) {
            f = minF;
            if (vf < 0.0f) vf = 0.0f;
            vl *= Math.max(0.0f, 1.0f - params.baseForwardFriction());
            vu *= Math.max(0.0f, 1.0f - params.baseForwardFriction());
        } else if (f > maxF) {
            f = maxF;
            if (vf > 0.0f) vf = 0.0f;
            vl *= Math.max(0.0f, 1.0f - params.baseForwardFriction());
            vu *= Math.max(0.0f, 1.0f - params.baseForwardFriction());
        }

        bs.basePos.set(goalBasePos).fma(l, goalLeft).fma(u, goalUp).fma(f, goalForward);
        bs.baseVel.set(0.0f, 0.0f, 0.0f).fma(vl, goalLeft).fma(vu, goalUp).fma(vf, goalForward);
    }

    private static void enforceRigidLength(BoneState bs, Vector3f goalForward, float effectiveLength) {
        Vector3f dir = new Vector3f(bs.tipPos).sub(bs.basePos);
        float len = dir.length();
        if (len < 1e-6f) {
            dir.set(goalForward);
        } else {
            dir.div(len);
        }
        bs.tipPos.set(bs.basePos).fma(effectiveLength, dir);
        float radialVel = bs.tipVel.dot(dir);
        bs.tipVel.fma(-radialVel, dir);
    }

    private static void applyAngularConstraints(
            BoneState bs,
            JiggleBoneParams params,
            Vector3f goalLeft,
            Vector3f goalUp,
            Vector3f goalForward,
            float effectiveLength,
            boolean fixedLength
    ) {
        Vector3f vec = new Vector3f(bs.tipPos).sub(bs.basePos);
        float len = vec.length();
        if (len < 1e-6f) {
            return;
        }
        float targetLen = fixedLength ? effectiveLength : len;
        Vector3f dir = new Vector3f(vec).div(len);

        boolean modified = false;

        if (params.hasFlag(JiggleBoneParams.HAS_YAW_CONSTRAINT)) {
            float lx = dir.dot(goalLeft);
            float ly = dir.dot(goalUp);
            float lz = dir.dot(goalForward);
            float yaw = (float) Math.atan2(lx, lz);
            float minY = Math.min(params.minYaw(), params.maxYaw());
            float maxY = Math.max(params.minYaw(), params.maxYaw());
            if (yaw < minY || yaw > maxY) {
                float clampedYaw = Math.max(minY, Math.min(maxY, yaw));
                float horiz = (float) Math.hypot(lx, lz);
                if (horiz > 1e-6f) {
                    lx = horiz * (float) Math.sin(clampedYaw);
                    lz = horiz * (float) Math.cos(clampedYaw);
                    dir.set(0.0f, 0.0f, 0.0f).fma(lx, goalLeft).fma(ly, goalUp).fma(lz, goalForward).normalize();
                    modified = true;

                    float vl = bs.tipVel.dot(goalLeft);
                    if ((yaw < minY && vl < 0.0f) || (yaw > maxY && vl > 0.0f)) {
                        float bounce = clamp01(params.yawBounce());
                        bs.tipVel.fma(-(1.0f + bounce) * vl, goalLeft);
                    }
                    float friction = clamp01(params.yawFriction());
                    if (friction > 0.0f) {
                        bs.tipVel.mul(1.0f - friction);
                    }
                }
            }
        }

        if (params.hasFlag(JiggleBoneParams.HAS_PITCH_CONSTRAINT)) {
            float lx = dir.dot(goalLeft);
            float ly = dir.dot(goalUp);
            float lz = dir.dot(goalForward);
            float pitch = (float) Math.atan2(ly, lz);
            float minP = Math.min(params.minPitch(), params.maxPitch());
            float maxP = Math.max(params.minPitch(), params.maxPitch());
            if (pitch < minP || pitch > maxP) {
                float clampedPitch = Math.max(minP, Math.min(maxP, pitch));
                float vertFwd = (float) Math.hypot(ly, lz);
                if (vertFwd > 1e-6f) {
                    ly = vertFwd * (float) Math.sin(clampedPitch);
                    lz = vertFwd * (float) Math.cos(clampedPitch);
                    dir.set(0.0f, 0.0f, 0.0f).fma(lx, goalLeft).fma(ly, goalUp).fma(lz, goalForward).normalize();
                    modified = true;

                    float vu = bs.tipVel.dot(goalUp);
                    if ((pitch < minP && vu < 0.0f) || (pitch > maxP && vu > 0.0f)) {
                        float bounce = clamp01(params.pitchBounce());
                        bs.tipVel.fma(-(1.0f + bounce) * vu, goalUp);
                    }
                    float friction = clamp01(params.pitchFriction());
                    if (friction > 0.0f) {
                        bs.tipVel.mul(1.0f - friction);
                    }
                }
            }
        }

        if (params.hasFlag(JiggleBoneParams.HAS_ANGLE_CONSTRAINT)) {
            float limit = Math.max(0.0f, params.angleLimit());
            float dot = Math.max(-1.0f, Math.min(1.0f, dir.dot(goalForward)));
            float angle = (float) Math.acos(dot);
            if (angle > limit) {
                Vector3f tangent = new Vector3f(dir).fma(-dot, goalForward);
                if (tangent.lengthSquared() < 1e-8f) {
                    tangent.set(goalLeft);
                } else {
                    tangent.normalize();
                }
                dir.set(goalForward).mul((float) Math.cos(limit)).fma((float) Math.sin(limit), tangent).normalize();
                modified = true;

                float outwardVel = bs.tipVel.dot(tangent);
                if (outwardVel > 0.0f) {
                    bs.tipVel.fma(-outwardVel, tangent);
                }
            }
        }

        if (modified) {
            bs.tipPos.set(bs.basePos).fma(targetLen, dir);
            if (fixedLength) {
                float radial = bs.tipVel.dot(dir);
                bs.tipVel.fma(-radial, dir);
            }
        }
    }

    private static boolean isFiniteVec(Vector3f v) {
        return Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, v));
    }
}
