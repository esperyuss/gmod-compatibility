package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.common.physics.VoxelCollider;
import com.gmodmodels.source.model.SourceBone;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-JOML, dedicated-server-safe multi-joint Position-Based Dynamics (Verlet) ragdoll solver for
 * Source Engine skeletons with anatomical joint limits (spine, neck/head, shoulders, elbows, hips,
 * knees, and dynamic tail chains) and per-limb/segment Minecraft voxel block collision.
 *
 * <p>Operates directly in world space and writes hierarchical rigid deltas onto {@link ModelPoseResult}
 * ({@code worldBoneMatrices} &amp; {@code skinningMatrices}) so both GLSL 330 and Blaze3D/Iris
 * render backends receive identical articulated ragdoll poses.
 */
public final class SourceRagdollSolver {
    public static final int NODE_PELVIS = 0;
    public static final int NODE_CHEST = 1;
    public static final int NODE_HEAD = 2;
    public static final int NODE_L_SHOULDER = 3;
    public static final int NODE_L_ELBOW = 4;
    public static final int NODE_L_HAND = 5;
    public static final int NODE_R_SHOULDER = 6;
    public static final int NODE_R_ELBOW = 7;
    public static final int NODE_R_HAND = 8;
    public static final int NODE_L_HIP = 9;
    public static final int NODE_L_KNEE = 10;
    public static final int NODE_L_FOOT = 11;
    public static final int NODE_R_HIP = 12;
    public static final int NODE_R_KNEE = 13;
    public static final int NODE_R_FOOT = 14;
    private static final int FIXED_NODE_COUNT = 15;
    private static final int MAX_TAIL_BONES = 6;

    private static final float GRAVITY_MPS2 = -20.0f;
    private static final float MAX_STEP_DT = 0.05f;
    private static final float TARGET_SUBSTEP_DT = 1.0f / 120.0f;
    private static final int MAX_SUBSTEPS = 6;
    private static final int SOLVER_ITERATIONS = 6;
    private static final float MAX_NODE_SPEED_MPS = 32.0f;
    private static final float TELEPORT_RESET_DIST_SQ = 12.25f;

    private final int boneCount;
    private final int[][] descendants;
    private final int[] allBones;

    private final int pelvisBone;
    private final int[] spineBones;
    private final int chestBone;
    private final int neckBone;
    private final int headBone;
    private final int lUpperArmBone;
    private final int lForearmBone;
    private final int lHandBone;
    private final int rUpperArmBone;
    private final int rForearmBone;
    private final int rHandBone;
    private final int lThighBone;
    private final int lCalfBone;
    private final int lFootBone;
    private final int rThighBone;
    private final int rCalfBone;
    private final int rFootBone;
    private final int[] tailBones;
    private final boolean tailAttachedToChest;

    private final boolean supported;
    private final int totalNodes;
    private final boolean[] active;
    private final Vector3f[] pos;
    private final Vector3f[] prevPos;
    private final float[] radii;
    private final boolean[] nodeGrounded;
    private final boolean[] prevNodeGrounded;

    // Rest geometry in model space (at entity's current scale and yawOffsetDeg)
    private final Vector3f modelLeft = new Vector3f(1.0f, 0.0f, 0.0f);
    private final Vector3f modelUp = new Vector3f(0.0f, 1.0f, 0.0f);
    private final Vector3f modelForward = new Vector3f(0.0f, 0.0f, 1.0f);
    private final Vector3f pelvisRest = new Vector3f();
    private final Vector3f chestRest = new Vector3f();
    private final Vector3f headRest = new Vector3f();
    private final Vector3f lShoulderOffsetBasis = new Vector3f();
    private final Vector3f rShoulderOffsetBasis = new Vector3f();
    private final Vector3f lHipOffsetBasis = new Vector3f();
    private final Vector3f rHipOffsetBasis = new Vector3f();
    private final Vector3f tailRootOffsetBasis = new Vector3f();
    private final Vector3f tailRestDirBasis = new Vector3f(0.0f, 0.0f, -1.0f);
    private final float[] tailSegLen;

    private final float bodyHeight;
    private final float spineLen;
    private final float neckLen;
    private final float lUpperArmLen;
    private final float lForearmLen;
    private final float rUpperArmLen;
    private final float rForearmLen;
    private final float lThighLen;
    private final float lCalfLen;
    private final float rThighLen;
    private final float rCalfLen;
    private final float hipSpacing;
    private final float torsoRadius;

    private final List<AABB> scratchBoxes = new ArrayList<>(16);
    private final Vector3f lastTargetPelvis = new Vector3f();
    private final Vector3f lastTargetChest = new Vector3f();
    private final Quaternionf lastBodyOrientation = new Quaternionf();
    private final float asymSeed;
    private boolean initialized;

    // Solved torso basis cached for applyToPose
    private final Vector3f solvedPelvisLeft = new Vector3f(1.0f, 0.0f, 0.0f);
    private final Vector3f solvedPelvisUp = new Vector3f(0.0f, 1.0f, 0.0f);
    private final Vector3f solvedPelvisFwd = new Vector3f(0.0f, 0.0f, 1.0f);
    private final Vector3f solvedChestLeft = new Vector3f(1.0f, 0.0f, 0.0f);
    private final Vector3f solvedChestUp = new Vector3f(0.0f, 1.0f, 0.0f);
    private final Vector3f solvedChestFwd = new Vector3f(0.0f, 0.0f, 1.0f);

    public SourceRagdollSolver(
            List<SourceBone> bones,
            Matrix4f[] bindWorldMatrices,
            float torsoHalfThickness,
            int entitySeed
    ) {
        this.boneCount = bones != null ? bones.size() : 0;
        this.asymSeed = (entitySeed & 0xFF) * 0.137f;
        this.allBones = new int[boneCount];
        for (int i = 0; i < boneCount; i++) {
            this.allBones[i] = i;
        }
        this.descendants = boneCount > 0 ? buildDescendantTable(bones) : new int[0][0];

        MappedSkeleton rig = boneCount > 0 ? ValveBipedMapper.mapSkeleton(bones) : ValveBipedMapper.mapSkeleton(List.of());
        this.pelvisBone = rig.indexOf(ValveBipedBone.PELVIS);
        this.neckBone = rig.indexOf(ValveBipedBone.NECK);
        this.headBone = rig.indexOf(ValveBipedBone.HEAD);
        this.lUpperArmBone = rig.indexOf(ValveBipedBone.L_UPPERARM);
        this.lForearmBone = rig.indexOf(ValveBipedBone.L_FOREARM);
        this.lHandBone = rig.indexOf(ValveBipedBone.L_HAND);
        this.rUpperArmBone = rig.indexOf(ValveBipedBone.R_UPPERARM);
        this.rForearmBone = rig.indexOf(ValveBipedBone.R_FOREARM);
        this.rHandBone = rig.indexOf(ValveBipedBone.R_HAND);
        this.lThighBone = rig.indexOf(ValveBipedBone.L_THIGH);
        this.lCalfBone = rig.indexOf(ValveBipedBone.L_CALF);
        this.lFootBone = rig.indexOf(ValveBipedBone.L_FOOT);
        this.rThighBone = rig.indexOf(ValveBipedBone.R_THIGH);
        this.rCalfBone = rig.indexOf(ValveBipedBone.R_CALF);
        this.rFootBone = rig.indexOf(ValveBipedBone.R_FOOT);

        List<Integer> spines = new ArrayList<>(4);
        for (ValveBipedBone slot : List.of(ValveBipedBone.SPINE, ValveBipedBone.SPINE1, ValveBipedBone.SPINE2, ValveBipedBone.SPINE4)) {
            int idx = rig.indexOf(slot);
            if (idx >= 0 && !spines.contains(idx)) {
                spines.add(idx);
            }
        }
        if (bones != null && spines.size() > 1) {
            spines.sort(Comparator.comparingInt(idx -> hierarchyDepth(bones, idx)));
        }
        this.spineBones = spines.stream().mapToInt(Integer::intValue).toArray();
        this.chestBone = spineBones.length > 0 ? spineBones[spineBones.length - 1] : pelvisBone;

        int[] discoveredTail = discoverTailChain(bones, rig);
        this.tailBones = discoveredTail;
        this.tailAttachedToChest = discoveredTail.length > 0 && bones != null
                && isDescendantOf(bones, discoveredTail[0], chestBone) && chestBone != pelvisBone;

        int tailNodeCount = tailBones.length > 0 ? tailBones.length + 1 : 0;
        this.totalNodes = FIXED_NODE_COUNT + tailNodeCount;
        this.active = new boolean[totalNodes];
        this.pos = new Vector3f[totalNodes];
        this.prevPos = new Vector3f[totalNodes];
        this.radii = new float[totalNodes];
        this.nodeGrounded = new boolean[totalNodes];
        this.prevNodeGrounded = new boolean[totalNodes];
        for (int i = 0; i < totalNodes; i++) {
            this.pos[i] = new Vector3f();
            this.prevPos[i] = new Vector3f();
        }
        this.tailSegLen = new float[tailBones.length];

        boolean validBind = bindWorldMatrices != null && bindWorldMatrices.length == boneCount && boneCount > 0;
        boolean hasCore = pelvisBone >= 0 && (headBone >= 0
                || lUpperArmBone >= 0 || rUpperArmBone >= 0
                || lThighBone >= 0 || rThighBone >= 0);
        this.supported = validBind && (hasCore || tailBones.length > 0);

        if (!supported) {
            this.bodyHeight = 1.8f;
            this.spineLen = 0.45f;
            this.neckLen = 0.25f;
            this.lUpperArmLen = this.lForearmLen = this.rUpperArmLen = this.rForearmLen = 0.28f;
            this.lThighLen = this.lCalfLen = this.rThighLen = this.rCalfLen = 0.40f;
            this.hipSpacing = 0.20f;
            this.torsoRadius = 0.12f;
            return;
        }

        Vector3f[] bindPos = new Vector3f[boneCount];
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < boneCount; i++) {
            bindPos[i] = bindWorldMatrices[i].getTranslation(new Vector3f());
            if (Float.isFinite(bindPos[i].y)) {
                minY = Math.min(minY, bindPos[i].y);
                maxY = Math.max(maxY, bindPos[i].y);
            }
        }
        float rawSpan = (Float.isFinite(minY) && Float.isFinite(maxY)) ? (maxY - minY) : 1.6f;
        this.bodyHeight = clamp(Math.max(rawSpan * 1.12f, 0.35f), 0.35f, 8.0f);
        float scaleFactor = clamp(bodyHeight / 1.8f, 0.25f, 4.0f);

        // Derive model character basis (Left, Up, Forward) from actual shoulder/hip geometry
        deriveCharacterBasis(bindPos);

        if (pelvisBone >= 0) {
            pelvisRest.set(bindPos[pelvisBone]);
        } else if (tailBones.length > 0) {
            pelvisRest.set(bindPos[tailBones[0]]);
        }
        if (chestBone >= 0 && chestBone != pelvisBone && bindPos[chestBone].distance(pelvisRest) > 0.03f) {
            chestRest.set(bindPos[chestBone]);
        } else {
            chestRest.set(pelvisRest).fma(bodyHeight * 0.26f, modelUp);
        }
        this.spineLen = Math.max(0.05f, pelvisRest.distance(chestRest));

        active[NODE_PELVIS] = true;
        active[NODE_CHEST] = true;

        if (headBone >= 0) {
            headRest.set(bindPos[headBone]);
            float rawNeck = chestRest.distance(headRest);
            this.neckLen = Math.max(0.04f, rawNeck > 0.03f ? rawNeck : bodyHeight * 0.14f);
            active[NODE_HEAD] = true;
        } else {
            headRest.set(chestRest).fma(bodyHeight * 0.15f, modelUp);
            this.neckLen = bodyHeight * 0.15f;
        }

        // Shoulders & Arms
        if (lUpperArmBone >= 0) {
            Vector3f s = bindPos[lUpperArmBone];
            toCharacterBasis(new Vector3f(s).sub(chestRest), lShoulderOffsetBasis);
            active[NODE_L_SHOULDER] = true;
            active[NODE_L_ELBOW] = true;
            float uLen = (lForearmBone >= 0) ? s.distance(bindPos[lForearmBone]) : bodyHeight * 0.16f;
            this.lUpperArmLen = clamp(uLen > 0.02f ? uLen : bodyHeight * 0.16f, 0.04f, bodyHeight * 0.55f);
            if (lForearmBone >= 0) {
                float fLen = (lHandBone >= 0) ? bindPos[lForearmBone].distance(bindPos[lHandBone]) : uLen * 0.92f;
                this.lForearmLen = clamp(fLen > 0.02f ? fLen : uLen * 0.92f, 0.04f, bodyHeight * 0.55f);
                active[NODE_L_HAND] = true;
            } else {
                this.lForearmLen = this.lUpperArmLen * 0.9f;
            }
        } else {
            this.lUpperArmLen = this.lForearmLen = bodyHeight * 0.16f;
        }

        if (rUpperArmBone >= 0) {
            Vector3f s = bindPos[rUpperArmBone];
            toCharacterBasis(new Vector3f(s).sub(chestRest), rShoulderOffsetBasis);
            active[NODE_R_SHOULDER] = true;
            active[NODE_R_ELBOW] = true;
            float uLen = (rForearmBone >= 0) ? s.distance(bindPos[rForearmBone]) : bodyHeight * 0.16f;
            this.rUpperArmLen = clamp(uLen > 0.02f ? uLen : bodyHeight * 0.16f, 0.04f, bodyHeight * 0.55f);
            if (rForearmBone >= 0) {
                float fLen = (rHandBone >= 0) ? bindPos[rForearmBone].distance(bindPos[rHandBone]) : uLen * 0.92f;
                this.rForearmLen = clamp(fLen > 0.02f ? fLen : uLen * 0.92f, 0.04f, bodyHeight * 0.55f);
                active[NODE_R_HAND] = true;
            } else {
                this.rForearmLen = this.rUpperArmLen * 0.9f;
            }
        } else {
            this.rUpperArmLen = this.rForearmLen = bodyHeight * 0.16f;
        }

        // Hips & Legs
        if (lThighBone >= 0) {
            Vector3f h = bindPos[lThighBone];
            toCharacterBasis(new Vector3f(h).sub(pelvisRest), lHipOffsetBasis);
            active[NODE_L_HIP] = true;
            active[NODE_L_KNEE] = true;
            float tLen = (lCalfBone >= 0) ? h.distance(bindPos[lCalfBone]) : bodyHeight * 0.23f;
            this.lThighLen = clamp(tLen > 0.02f ? tLen : bodyHeight * 0.23f, 0.04f, bodyHeight * 0.65f);
            if (lCalfBone >= 0) {
                float cLen = (lFootBone >= 0) ? bindPos[lCalfBone].distance(bindPos[lFootBone]) : tLen * 0.95f;
                this.lCalfLen = clamp(cLen > 0.02f ? cLen : tLen * 0.95f, 0.04f, bodyHeight * 0.65f);
                active[NODE_L_FOOT] = true;
            } else {
                this.lCalfLen = this.lThighLen * 0.95f;
            }
        } else {
            this.lThighLen = this.lCalfLen = bodyHeight * 0.23f;
        }

        if (rThighBone >= 0) {
            Vector3f h = bindPos[rThighBone];
            toCharacterBasis(new Vector3f(h).sub(pelvisRest), rHipOffsetBasis);
            active[NODE_R_HIP] = true;
            active[NODE_R_KNEE] = true;
            float tLen = (rCalfBone >= 0) ? h.distance(bindPos[rCalfBone]) : bodyHeight * 0.23f;
            this.rThighLen = clamp(tLen > 0.02f ? tLen : bodyHeight * 0.23f, 0.04f, bodyHeight * 0.65f);
            if (rCalfBone >= 0) {
                float cLen = (rFootBone >= 0) ? bindPos[rCalfBone].distance(bindPos[rFootBone]) : tLen * 0.95f;
                this.rCalfLen = clamp(cLen > 0.02f ? cLen : tLen * 0.95f, 0.04f, bodyHeight * 0.65f);
                active[NODE_R_FOOT] = true;
            } else {
                this.rCalfLen = this.rThighLen * 0.95f;
            }
        } else {
            this.rThighLen = this.rCalfLen = bodyHeight * 0.23f;
        }

        if (lThighBone >= 0 && rThighBone >= 0) {
            this.hipSpacing = clamp(bindPos[lThighBone].distance(bindPos[rThighBone]), 0.06f * scaleFactor, 0.45f * scaleFactor);
        } else {
            this.hipSpacing = 0.16f * scaleFactor;
        }

        // Tail chain rest geometry
        if (tailBones.length > 0) {
            Vector3f anchor = tailAttachedToChest ? chestRest : pelvisRest;
            toCharacterBasis(new Vector3f(bindPos[tailBones[0]]).sub(anchor), tailRootOffsetBasis);
            if (tailBones.length >= 2) {
                Vector3f dir = new Vector3f(bindPos[tailBones[1]]).sub(bindPos[tailBones[0]]);
                if (dir.lengthSquared() > 1.0e-5f) {
                    dir.normalize();
                    toCharacterBasis(dir, tailRestDirBasis);
                }
            }
            for (int k = 0; k < tailBones.length; k++) {
                active[FIXED_NODE_COUNT + k] = true;
                if (k + 1 < tailBones.length) {
                    float d = bindPos[tailBones[k]].distance(bindPos[tailBones[k + 1]]);
                    tailSegLen[k] = clamp(d > 0.015f ? d : 0.09f * scaleFactor, 0.02f, bodyHeight * 0.45f);
                } else {
                    float prevLen = k > 0 ? tailSegLen[k - 1] * 0.85f : 0.12f * scaleFactor;
                    tailSegLen[k] = clamp(prevLen, 0.03f, bodyHeight * 0.35f);
                }
            }
            active[FIXED_NODE_COUNT + tailBones.length] = true;
        }

        // Anatomical per-node collision radii
        float safeTorso = (Float.isFinite(torsoHalfThickness) && torsoHalfThickness > 0.03f)
                ? torsoHalfThickness
                : 0.12f * scaleFactor;
        this.torsoRadius = clamp(safeTorso * 0.88f, 0.05f * scaleFactor, 0.24f * scaleFactor);
        radii[NODE_PELVIS] = this.torsoRadius;
        radii[NODE_CHEST] = clamp(safeTorso * 0.92f, 0.055f * scaleFactor, 0.25f * scaleFactor);
        radii[NODE_HEAD] = clamp(Math.max(safeTorso * 0.90f, 0.095f * scaleFactor), 0.055f * scaleFactor, 0.28f * scaleFactor);
        radii[NODE_L_SHOULDER] = radii[NODE_R_SHOULDER] = clamp(0.060f * scaleFactor, 0.03f, 0.16f);
        radii[NODE_L_ELBOW] = radii[NODE_R_ELBOW] = clamp(0.050f * scaleFactor, 0.025f, 0.14f);
        radii[NODE_L_HAND] = radii[NODE_R_HAND] = clamp(0.042f * scaleFactor, 0.022f, 0.12f);
        radii[NODE_L_HIP] = radii[NODE_R_HIP] = clamp(0.065f * scaleFactor, 0.035f, 0.16f);
        radii[NODE_L_KNEE] = radii[NODE_R_KNEE] = clamp(0.058f * scaleFactor, 0.030f, 0.16f);
        radii[NODE_L_FOOT] = radii[NODE_R_FOOT] = clamp(0.050f * scaleFactor, 0.025f, 0.15f);
        float tailR = clamp(0.032f * scaleFactor, 0.018f, 0.08f);
        for (int k = FIXED_NODE_COUNT; k < totalNodes; k++) {
            radii[k] = tailR;
        }
    }

    public boolean isSupported() {
        return supported;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public int getTailBoneCount() {
        return tailBones.length;
    }

    public Vector3f getNodePosition(int nodeIdx) {
        return new Vector3f(pos[nodeIdx]);
    }

    public float getNodeRadius(int nodeIdx) {
        return radii[nodeIdx];
    }

    public boolean isNodeActive(int nodeIdx) {
        return nodeIdx >= 0 && nodeIdx < totalNodes && active[nodeIdx];
    }

    public void reset() {
        initialized = false;
        Arrays.fill(nodeGrounded, false);
        Arrays.fill(prevNodeGrounded, false);
    }

    /**
     * Advances the world-space articulated Verlet/PBD ragdoll simulation by {@code dtSeconds},
     * colliding every body part against {@code voxelCollider}.
     */
    public void step(
            float dtSeconds,
            Vector3f entityWorldPos,
            float comHeight,
            Vector3f localCom,
            Quaternionf bodyOrientation,
            @Nullable Vector3f worldLinearVel,
            @Nullable Vector3f worldAngularVel,
            boolean heldByGravityGun,
            boolean grounded,
            float recoveryProgress,
            @Nullable ModelPoseResult currentPose,
            @Nullable VoxelCollider voxelCollider
    ) {
        if (!supported || entityWorldPos == null || localCom == null || bodyOrientation == null) {
            return;
        }

        Quaternionf qBody = sanitizeQuat(bodyOrientation);
        Vector3f comWorld = new Vector3f(entityWorldPos.x, entityWorldPos.y + comHeight, entityWorldPos.z);
        Matrix4f entityMatrix = new Matrix4f()
                .translation(comWorld)
                .rotate(qBody)
                .translate(-localCom.x, -localCom.y, -localCom.z);

        Vector3f targetPelvis = entityMatrix.transformPosition(new Vector3f(pelvisRest));
        Vector3f targetChest = entityMatrix.transformPosition(new Vector3f(chestRest));

        if (!initialized) {
            initializeNodes(entityMatrix, currentPose, worldLinearVel);
            lastTargetPelvis.set(targetPelvis);
            lastTargetChest.set(targetChest);
            lastBodyOrientation.set(qBody);
            if (!Float.isFinite(dtSeconds) || dtSeconds <= 1.0e-5f) {
                // Static reload (e.g. frozen ragdoll loaded from disk): run one quiet settle pass
                collectCollisionBoxes(comWorld, voxelCollider);
                solveConstraintsIteration(
                        targetPelvis, targetChest, qBody, false, grounded, recoveryProgress, 1.0f, true);
                return;
            }
        }

        if (!Float.isFinite(dtSeconds) || dtSeconds <= 1.0e-5f) {
            return;
        }
        float totalDt = Math.min(dtSeconds, MAX_STEP_DT);

        // Guard against teleports / chunk reloads blowing up Verlet velocities
        if (lastTargetPelvis.distanceSquared(targetPelvis) > TELEPORT_RESET_DIST_SQ) {
            Vector3f shift = new Vector3f(targetPelvis).sub(lastTargetPelvis);
            for (int i = 0; i < totalNodes; i++) {
                if (active[i]) {
                    pos[i].add(shift);
                    prevPos[i].set(pos[i]);
                }
            }
            lastTargetPelvis.set(targetPelvis);
            lastTargetChest.set(targetChest);
            lastBodyOrientation.set(qBody);
        }

        Vector3f startTargetPelvis = new Vector3f(lastTargetPelvis);
        Vector3f startTargetChest = new Vector3f(lastTargetChest);
        Quaternionf startBodyQuat = new Quaternionf(lastBodyOrientation);
        if (startBodyQuat.dot(qBody) < 0.0f) {
            startBodyQuat.set(-startBodyQuat.x, -startBodyQuat.y, -startBodyQuat.z, -startBodyQuat.w);
        }
        lastTargetPelvis.set(targetPelvis);
        lastTargetChest.set(targetChest);
        lastBodyOrientation.set(qBody);

        // Query nearby Minecraft solid block AABBs once per frame
        collectCollisionBoxes(comWorld, voxelCollider);

        int substeps = Math.max(1, Math.min(MAX_SUBSTEPS, (int) Math.ceil(totalDt / TARGET_SUBSTEP_DT)));
        float subDt = totalDt / substeps;
        float rec = clamp(Float.isFinite(recoveryProgress) ? recoveryProgress : 0.0f, 0.0f, 1.0f);

        Vector3f bodyUpWorld = qBody.transform(new Vector3f(modelUp)).normalize();
        boolean lyingGrounded = grounded && !heldByGravityGun && Math.abs(bodyUpWorld.y) < 0.55f && rec <= 0.01f;

        float airDamping = (float) Math.exp(-0.85f * subDt);
        float groundDamping = (float) Math.exp(-5.0f * subDt);
        float maxStepDisp = MAX_NODE_SPEED_MPS * subDt;
        float maxStepDispSq = maxStepDisp * maxStepDisp;

        Vector3f targetNodeWorld = new Vector3f();
        Vector3f v = new Vector3f();
        Vector3f subTargetPelvis = new Vector3f();
        Vector3f subTargetChest = new Vector3f();
        Quaternionf subQBody = new Quaternionf();

        for (int s = 0; s < substeps; s++) {
            float subAlpha = (s + 1.0f) / substeps;
            startTargetPelvis.lerp(targetPelvis, subAlpha, subTargetPelvis);
            startTargetChest.lerp(targetChest, subAlpha, subTargetChest);
            startBodyQuat.slerp(qBody, subAlpha, subQBody).normalize();
            System.arraycopy(nodeGrounded, 0, prevNodeGrounded, 0, totalNodes);
            Arrays.fill(nodeGrounded, false);

            // 1. Verlet integration (gravity + inertial lag + per-node ground vs air damping)
            for (int i = 0; i < totalNodes; i++) {
                if (!active[i] || isSocketNode(i)) {
                    continue;
                }
                v.set(pos[i]).sub(prevPos[i]);
                float lenSq = v.lengthSquared();
                if (!Float.isFinite(lenSq)) {
                    v.zero();
                    prevPos[i].set(pos[i]);
                } else if (lenSq > maxStepDispSq) {
                    v.mul(maxStepDisp / (float) Math.sqrt(lenSq));
                }
                float damp = (!heldByGravityGun && prevNodeGrounded[i]) ? groundDamping : airDamping;
                v.mul(damp);
                prevPos[i].set(pos[i]);
                pos[i].add(v);
                pos[i].y += GRAVITY_MPS2 * subDt * subDt;
            }

            // Subtle centrifugal/asymmetry nudge when held or spinning fast so limbs don't overlap flatly
            if (heldByGravityGun && worldAngularVel != null && worldAngularVel.lengthSquared() > 0.5f) {
                float splay = Math.min(0.6f, worldAngularVel.length() * 0.06f) * subDt * subDt * 18.0f;
                Vector3f leftW = subQBody.transform(new Vector3f(modelLeft));
                if (active[NODE_L_HAND]) pos[NODE_L_HAND].fma(splay, leftW);
                if (active[NODE_R_HAND]) pos[NODE_R_HAND].fma(-splay, leftW);
                if (active[NODE_L_FOOT]) pos[NODE_L_FOOT].fma(splay * 0.5f, leftW);
                if (active[NODE_R_FOOT]) pos[NODE_R_FOOT].fma(-splay * 0.5f, leftW);
            }

            // During stand-up recovery, smoothly guide all dynamic nodes back toward the standing pose
            if (rec > 0.0f && currentPose != null && currentPose.worldBoneMatrices().length == boneCount) {
                float pull = clamp(rec * rec * 0.55f + 0.06f, 0.0f, 0.85f);
                guideNodesTowardPose(entityMatrix, currentPose.worldBoneMatrices(), pull, targetNodeWorld);
            }

            // 2. PBD Constraint Projection + World Voxel Collisions
            for (int iter = 0; iter < SOLVER_ITERATIONS; iter++) {
                boolean applyFriction = (iter == SOLVER_ITERATIONS - 1);
                solveConstraintsIteration(
                        subTargetPelvis, subTargetChest, subQBody,
                        heldByGravityGun, lyingGrounded, rec,
                        1.0f, applyFriction
                );
            }
        }
    }

    /**
     * Writes the solved world-space articulated ragdoll pose back into {@code pose}'s
     * {@code worldBoneMatrices} and {@code skinningMatrices}, smoothly blended by {@code weight}.
     */
    public void applyToPose(
            ModelPoseResult pose,
            Vector3f entityWorldPos,
            float comHeight,
            Vector3f localCom,
            Quaternionf bodyOrientation,
            float weight
    ) {
        if (!supported || !initialized || pose == null || weight <= 1.0e-4f) {
            return;
        }
        Matrix4f[] world = pose.worldBoneMatrices();
        Matrix4f[] skin = pose.skinningMatrices();
        if (world == null || skin == null || world.length != boneCount || skin.length != boneCount) {
            return;
        }

        float w = clamp(weight, 0.0f, 1.0f);
        Quaternionf qBody = sanitizeQuat(bodyOrientation);
        Vector3f comWorld = new Vector3f(entityWorldPos.x, entityWorldPos.y + comHeight, entityWorldPos.z);
        Matrix4f invEntity = new Matrix4f()
                .translation(comWorld)
                .rotate(qBody)
                .translate(-localCom.x, -localCom.y, -localCom.z)
                .invert();

        Vector3f[] mPos = new Vector3f[totalNodes];
        for (int i = 0; i < totalNodes; i++) {
            mPos[i] = active[i] ? invEntity.transformPosition(new Vector3f(pos[i])) : new Vector3f();
        }

        Quaternionf invBody = new Quaternionf(qBody).conjugate();
        Vector3f mPelvisFwd = invBody.transform(new Vector3f(solvedPelvisFwd)).normalize();
        Vector3f mChestFwd = invBody.transform(new Vector3f(solvedChestFwd)).normalize();
        Vector3f mChestLeft = invBody.transform(new Vector3f(solvedChestLeft)).normalize();
        Vector3f mFloorUp = invBody.transform(new Vector3f(0.0f, 1.0f, 0.0f)).normalize();

        // 1. Root / Pelvis translation (seats torso flush on floor/ledges)
        if (pelvisBone >= 0) {
            Vector3f curPelvis = world[pelvisBone].getTranslation(new Vector3f());
            Vector3f shift = new Vector3f(mPos[NODE_PELVIS]).sub(curPelvis).mul(w);
            if (Float.isFinite(shift.lengthSquared()) && shift.lengthSquared() > 1.0e-8f) {
                Matrix4f trans = new Matrix4f().translation(shift);
                applyDeltaToBones(allBones, trans, world, skin);
            }
        }

        // 2. Smooth spine bend distributed across spine chain toward solved CHEST position
        if (pelvisBone >= 0 && chestBone >= 0 && chestBone != pelvisBone && spineBones.length > 0) {
            Vector3f pPelvis = world[pelvisBone].getTranslation(new Vector3f());
            Vector3f curChest = world[chestBone].getTranslation(new Vector3f());
            Vector3f curSpineDir = new Vector3f(curChest).sub(pPelvis);
            Vector3f tgtSpineDir = new Vector3f(mPos[NODE_CHEST]).sub(pPelvis);
            if (curSpineDir.lengthSquared() > 1.0e-6f && tgtSpineDir.lengthSquared() > 1.0e-6f) {
                Quaternionf fullSpineRot = safeRotationTo(curSpineDir, tgtSpineDir);
                // Clamp max spine bend angle to keep torso anatomy clean
                fullSpineRot = clampQuaternionAngle(fullSpineRot, (float) Math.toRadians(36.0));
                int nSpine = spineBones.length;
                for (int k = 0; k < nSpine; k++) {
                    int sb = spineBones[k];
                    float share = (1.0f / nSpine) * w;
                    Quaternionf stepRot = new Quaternionf().slerp(fullSpineRot, share).normalize();
                    pivotBone(sb, world[sb].getTranslation(new Vector3f()), stepRot, world, skin);
                }
            }
        }

        // 3. Neck & Head orientation toward solved HEAD node (measured from chest anchor to match neckLen)
        if (active[NODE_HEAD] && headBone >= 0 && chestBone >= 0) {
            Vector3f pChest = world[chestBone].getTranslation(new Vector3f());
            Vector3f curHead = world[headBone].getTranslation(new Vector3f());
            Vector3f curHeadDir = new Vector3f(curHead).sub(pChest);
            Vector3f tgtHeadDir = new Vector3f(mPos[NODE_HEAD]).sub(pChest);
            if (curHeadDir.lengthSquared() > 1.0e-6f && tgtHeadDir.lengthSquared() > 1.0e-6f) {
                Quaternionf qHead = clampQuaternionAngle(safeRotationTo(curHeadDir, tgtHeadDir), (float) Math.toRadians(58.0));
                if (neckBone >= 0 && neckBone != headBone) {
                    pivotBone(neckBone, world[neckBone].getTranslation(new Vector3f()),
                            new Quaternionf().slerp(qHead, 0.50f * w), world, skin);
                    pivotBone(headBone, world[headBone].getTranslation(new Vector3f()),
                            new Quaternionf().slerp(qHead, 0.50f * w), world, skin);
                } else {
                    pivotBone(headBone, world[headBone].getTranslation(new Vector3f()),
                            new Quaternionf().slerp(qHead, w), world, skin);
                }
            }
        }

        // 4. Left & Right Arms (2-segment shoulder -> elbow -> hand with twist alignment)
        applyTwoBoneLimb(
                lUpperArmBone, lForearmBone, lHandBone,
                mPos[NODE_L_ELBOW], mPos[NODE_L_HAND],
                active[NODE_L_ELBOW], active[NODE_L_HAND],
                new Vector3f(mChestFwd).fma(-0.35f, mChestLeft).normalize(),
                true, w, world, skin
        );
        applyTwoBoneLimb(
                rUpperArmBone, rForearmBone, rHandBone,
                mPos[NODE_R_ELBOW], mPos[NODE_R_HAND],
                active[NODE_R_ELBOW], active[NODE_R_HAND],
                new Vector3f(mChestFwd).fma(0.35f, mChestLeft).normalize(),
                true, w, world, skin
        );

        // 5. Left & Right Legs (2-segment hip -> knee -> foot with backward knee twist alignment)
        applyTwoBoneLimb(
                lThighBone, lCalfBone, lFootBone,
                mPos[NODE_L_KNEE], mPos[NODE_L_FOOT],
                active[NODE_L_KNEE], active[NODE_L_FOOT],
                new Vector3f(mPelvisFwd).negate(),
                false, w, world, skin
        );
        applyTwoBoneLimb(
                rThighBone, rCalfBone, rFootBone,
                mPos[NODE_R_KNEE], mPos[NODE_R_FOOT],
                active[NODE_R_KNEE], active[NODE_R_FOOT],
                new Vector3f(mPelvisFwd).negate(),
                false, w, world, skin
        );

        // Relax ankles slightly when grounded so toes conform to floor instead of stabbing straight down
        relaxFootIfPresent(lFootBone, lCalfBone, mFloorUp, nodeGrounded[NODE_L_FOOT], w, world, skin);
        relaxFootIfPresent(rFootBone, rCalfBone, mFloorUp, nodeGrounded[NODE_R_FOOT], w, world, skin);

        // 6. Articulated Tail chain (cat / animal / creature tails!)
        for (int k = 0; k < tailBones.length; k++) {
            int tb = tailBones[k];
            Vector3f curOrigin = world[tb].getTranslation(new Vector3f());
            Vector3f curDir;
            if (k + 1 < tailBones.length) {
                curDir = world[tailBones[k + 1]].getTranslation(new Vector3f()).sub(curOrigin);
            } else if (k > 0) {
                curDir = new Vector3f(curOrigin).sub(world[tailBones[k - 1]].getTranslation(new Vector3f()));
            } else {
                curDir = fromCharacterBasis(tailRestDirBasis, modelLeft, modelUp, modelForward);
            }
            Vector3f tgtDir = new Vector3f(mPos[FIXED_NODE_COUNT + k + 1]).sub(curOrigin);
            if (curDir.lengthSquared() > 1.0e-7f && tgtDir.lengthSquared() > 1.0e-7f) {
                Quaternionf qTail = safeRotationTo(curDir, tgtDir);
                pivotBone(tb, curOrigin, new Quaternionf().slerp(qTail, w), world, skin);
            }
        }
    }

    private void initializeNodes(
            Matrix4f entityMatrix,
            @Nullable ModelPoseResult currentPose,
            @Nullable Vector3f worldLinearVel
    ) {
        Matrix4f[] src = (currentPose != null && currentPose.worldBoneMatrices().length == boneCount)
                ? currentPose.worldBoneMatrices()
                : null;

        setInitNode(NODE_PELVIS, pelvisBone, pelvisRest, entityMatrix, src);
        setInitNode(NODE_CHEST, chestBone, chestRest, entityMatrix, src);
        if (active[NODE_HEAD]) {
            setInitNode(NODE_HEAD, headBone, headRest, entityMatrix, src);
        }

        // Arms
        if (active[NODE_L_SHOULDER]) {
            setInitNode(NODE_L_SHOULDER, lUpperArmBone, null, entityMatrix, src);
            setInitLimbNode(NODE_L_ELBOW, lForearmBone, NODE_L_SHOULDER, lUpperArmLen, entityMatrix, src);
            if (active[NODE_L_HAND]) {
                setInitLimbNode(NODE_L_HAND, lHandBone, NODE_L_ELBOW, lForearmLen, entityMatrix, src);
            }
        }
        if (active[NODE_R_SHOULDER]) {
            setInitNode(NODE_R_SHOULDER, rUpperArmBone, null, entityMatrix, src);
            setInitLimbNode(NODE_R_ELBOW, rForearmBone, NODE_R_SHOULDER, rUpperArmLen, entityMatrix, src);
            if (active[NODE_R_HAND]) {
                setInitLimbNode(NODE_R_HAND, rHandBone, NODE_R_ELBOW, rForearmLen, entityMatrix, src);
            }
        }

        // Legs
        if (active[NODE_L_HIP]) {
            setInitNode(NODE_L_HIP, lThighBone, null, entityMatrix, src);
            setInitLimbNode(NODE_L_KNEE, lCalfBone, NODE_L_HIP, lThighLen, entityMatrix, src);
            if (active[NODE_L_FOOT]) {
                setInitLimbNode(NODE_L_FOOT, lFootBone, NODE_L_KNEE, lCalfLen, entityMatrix, src);
            }
        }
        if (active[NODE_R_HIP]) {
            setInitNode(NODE_R_HIP, rThighBone, null, entityMatrix, src);
            setInitLimbNode(NODE_R_KNEE, rCalfBone, NODE_R_HIP, rThighLen, entityMatrix, src);
            if (active[NODE_R_FOOT]) {
                setInitLimbNode(NODE_R_FOOT, rFootBone, NODE_R_KNEE, rCalfLen, entityMatrix, src);
            }
        }

        // Tail chain
        for (int k = 0; k < tailBones.length; k++) {
            setInitNode(FIXED_NODE_COUNT + k, tailBones[k], null, entityMatrix, src);
        }
        if (tailBones.length > 0) {
            int lastIdx = FIXED_NODE_COUNT + tailBones.length - 1;
            int tipIdx = FIXED_NODE_COUNT + tailBones.length;
            Vector3f dir;
            if (tailBones.length >= 2) {
                dir = new Vector3f(pos[lastIdx]).sub(pos[lastIdx - 1]);
            } else {
                dir = entityMatrix.transformDirection(fromCharacterBasis(tailRestDirBasis, modelLeft, modelUp, modelForward));
            }
            if (dir.lengthSquared() < 1.0e-6f) {
                dir.set(0.0f, 0.0f, -1.0f);
            } else {
                dir.normalize();
            }
            pos[tipIdx].set(pos[lastIdx]).fma(tailSegLen[tailBones.length - 1], dir);
        }

        // Initialize prevPos from initial velocity so newly thrown ragdolls immediately whip naturally
        Vector3f initStep = new Vector3f();
        if (worldLinearVel != null && Float.isFinite(worldLinearVel.lengthSquared())) {
            initStep.set(worldLinearVel).mul(TARGET_SUBSTEP_DT);
        }
        for (int i = 0; i < totalNodes; i++) {
            if (active[i]) {
                prevPos[i].set(pos[i]).sub(initStep);
            }
        }
        initialized = true;
    }

    private void setInitNode(
            int nodeIdx,
            int boneIdx,
            @Nullable Vector3f fallbackModelPos,
            Matrix4f entityMatrix,
            @Nullable Matrix4f[] poseWorld
    ) {
        Vector3f local = new Vector3f();
        if (poseWorld != null && boneIdx >= 0 && boneIdx < poseWorld.length) {
            poseWorld[boneIdx].getTranslation(local);
        } else if (fallbackModelPos != null) {
            local.set(fallbackModelPos);
        }
        entityMatrix.transformPosition(local, pos[nodeIdx]);
    }

    private void setInitLimbNode(
            int nodeIdx,
            int boneIdx,
            int parentNodeIdx,
            float segLen,
            Matrix4f entityMatrix,
            @Nullable Matrix4f[] poseWorld
    ) {
        if (poseWorld != null && boneIdx >= 0 && boneIdx < poseWorld.length) {
            Vector3f local = poseWorld[boneIdx].getTranslation(new Vector3f());
            entityMatrix.transformPosition(local, pos[nodeIdx]);
        } else {
            pos[nodeIdx].set(pos[parentNodeIdx]).add(0.0f, -segLen, 0.0f);
        }
    }

    private void guideNodesTowardPose(
            Matrix4f entityMatrix,
            Matrix4f[] poseWorld,
            float pull,
            Vector3f tmp
    ) {
        pullBoneNode(NODE_PELVIS, pelvisBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_CHEST, chestBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_HEAD, headBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_L_ELBOW, lForearmBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_L_HAND, lHandBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_R_ELBOW, rForearmBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_R_HAND, rHandBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_L_KNEE, lCalfBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_L_FOOT, lFootBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_R_KNEE, rCalfBone, entityMatrix, poseWorld, pull, tmp);
        pullBoneNode(NODE_R_FOOT, rFootBone, entityMatrix, poseWorld, pull, tmp);
        for (int k = 0; k < tailBones.length; k++) {
            pullBoneNode(FIXED_NODE_COUNT + k, tailBones[k], entityMatrix, poseWorld, pull, tmp);
        }
    }

    private void pullBoneNode(
            int nodeIdx,
            int boneIdx,
            Matrix4f entityMatrix,
            Matrix4f[] poseWorld,
            float pull,
            Vector3f tmp
    ) {
        if (!active[nodeIdx] || boneIdx < 0 || boneIdx >= poseWorld.length) {
            return;
        }
        poseWorld[boneIdx].getTranslation(tmp);
        entityMatrix.transformPosition(tmp);
        pos[nodeIdx].lerp(tmp, pull);
    }

    private void solveConstraintsIteration(
            Vector3f targetPelvis,
            Vector3f targetChest,
            Quaternionf qBody,
            boolean heldByGravityGun,
            boolean lyingGrounded,
            float recoveryProgress,
            float complianceScale,
            boolean applyFriction
    ) {
        // 1. Anchor PELVIS & CHEST to authoritative rigid-body torso (tightly synced to floor-accurate COM)
        float pelvisHorizPull = recoveryProgress > 0.0f ? 0.90f : 0.86f;
        float pelvisVertPull = recoveryProgress > 0.0f ? 0.90f : (lyingGrounded ? 0.72f : 0.80f);
        pos[NODE_PELVIS].x += (targetPelvis.x - pos[NODE_PELVIS].x) * pelvisHorizPull;
        pos[NODE_PELVIS].z += (targetPelvis.z - pos[NODE_PELVIS].z) * pelvisHorizPull;
        pos[NODE_PELVIS].y += (targetPelvis.y - pos[NODE_PELVIS].y) * pelvisVertPull;
        float maxPelvisDrop = 0.08f * bodyHeight;
        float maxPelvisLift = 0.14f * bodyHeight;
        pos[NODE_PELVIS].y = clamp(pos[NODE_PELVIS].y, targetPelvis.y - maxPelvisDrop, targetPelvis.y + maxPelvisLift);

        float chestPull = recoveryProgress > 0.0f
                ? (0.45f + 0.50f * recoveryProgress)
                : (heldByGravityGun ? 0.42f : (lyingGrounded ? 0.22f : 0.48f));
        pos[NODE_CHEST].lerp(targetChest, chestPull * complianceScale);

        // Enforce exact spine length and max spine bend cone (<= 34 deg)
        solveDistanceConstraint(NODE_PELVIS, NODE_CHEST, spineLen, 0.20f, 0.80f);

        Vector3f bodyLeftW = qBody.transform(new Vector3f(modelLeft)).normalize();
        Vector3f bodyUpW = qBody.transform(new Vector3f(modelUp)).normalize();
        Vector3f bodyFwdW = qBody.transform(new Vector3f(modelForward)).normalize();

        constrainCone(NODE_PELVIS, NODE_CHEST, bodyUpW, spineLen, (float) Math.toRadians(34.0), 0.15f, 0.85f);

        // Compute solved pelvis & chest orthonormal frames
        solvedPelvisLeft.set(bodyLeftW);
        solvedPelvisUp.set(bodyUpW);
        solvedPelvisFwd.set(bodyFwdW);

        Vector3f spineDir = new Vector3f(pos[NODE_CHEST]).sub(pos[NODE_PELVIS]);
        Quaternionf spineSwing = spineDir.lengthSquared() > 1.0e-6f
                ? safeRotationTo(bodyUpW, spineDir)
                : new Quaternionf();
        solvedChestLeft.set(bodyLeftW).rotate(spineSwing).normalize();
        solvedChestUp.set(bodyUpW).rotate(spineSwing).normalize();
        solvedChestFwd.set(bodyFwdW).rotate(spineSwing).normalize();

        // Update rigidly attached shoulder & hip sockets
        if (active[NODE_L_SHOULDER]) {
            pos[NODE_L_SHOULDER].set(pos[NODE_CHEST])
                    .add(fromCharacterBasis(lShoulderOffsetBasis, solvedChestLeft, solvedChestUp, solvedChestFwd));
            prevPos[NODE_L_SHOULDER].set(pos[NODE_L_SHOULDER]);
        }
        if (active[NODE_R_SHOULDER]) {
            pos[NODE_R_SHOULDER].set(pos[NODE_CHEST])
                    .add(fromCharacterBasis(rShoulderOffsetBasis, solvedChestLeft, solvedChestUp, solvedChestFwd));
            prevPos[NODE_R_SHOULDER].set(pos[NODE_R_SHOULDER]);
        }
        if (active[NODE_L_HIP]) {
            pos[NODE_L_HIP].set(pos[NODE_PELVIS])
                    .add(fromCharacterBasis(lHipOffsetBasis, solvedPelvisLeft, solvedPelvisUp, solvedPelvisFwd));
            prevPos[NODE_L_HIP].set(pos[NODE_L_HIP]);
        }
        if (active[NODE_R_HIP]) {
            pos[NODE_R_HIP].set(pos[NODE_PELVIS])
                    .add(fromCharacterBasis(rHipOffsetBasis, solvedPelvisLeft, solvedPelvisUp, solvedPelvisFwd));
            prevPos[NODE_R_HIP].set(pos[NODE_R_HIP]);
        }

        // 2. Head & Neck distance + cone limit
        if (active[NODE_HEAD]) {
            solveDistanceConstraint(NODE_CHEST, NODE_HEAD, neckLen, 0.10f, 0.90f);
            constrainCone(NODE_CHEST, NODE_HEAD, solvedChestUp, neckLen, (float) Math.toRadians(54.0), 0.08f, 0.92f);
        }

        // 3. Arms: distance + shoulder cone + realistic elbow hinge
        if (active[NODE_L_ELBOW]) {
            solveDistanceConstraint(NODE_L_SHOULDER, NODE_L_ELBOW, lUpperArmLen, 0.0f, 1.0f);
            Vector3f lShoulderCone = new Vector3f(solvedChestLeft).mul(0.45f)
                    .fma(0.38f, solvedChestFwd)
                    .fma(-0.55f, solvedChestUp)
                    .normalize();
            constrainCone(NODE_L_SHOULDER, NODE_L_ELBOW, lShoulderCone, lUpperArmLen, (float) Math.toRadians(112.0), 0.0f, 1.0f);
            if (active[NODE_L_HAND]) {
                solveDistanceConstraint(NODE_L_ELBOW, NODE_L_HAND, lForearmLen, 0.42f, 0.58f);
                constrainElbowHinge(NODE_L_SHOULDER, NODE_L_ELBOW, NODE_L_HAND, lForearmLen,
                        new Vector3f(solvedChestFwd).fma(-0.35f, solvedChestLeft).normalize());
                solveDistanceConstraint(NODE_L_SHOULDER, NODE_L_ELBOW, lUpperArmLen, 0.0f, 1.0f);
            }
        }
        if (active[NODE_R_ELBOW]) {
            solveDistanceConstraint(NODE_R_SHOULDER, NODE_R_ELBOW, rUpperArmLen, 0.0f, 1.0f);
            Vector3f rShoulderCone = new Vector3f(solvedChestLeft).mul(-0.45f)
                    .fma(0.38f, solvedChestFwd)
                    .fma(-0.55f, solvedChestUp)
                    .normalize();
            constrainCone(NODE_R_SHOULDER, NODE_R_ELBOW, rShoulderCone, rUpperArmLen, (float) Math.toRadians(112.0), 0.0f, 1.0f);
            if (active[NODE_R_HAND]) {
                solveDistanceConstraint(NODE_R_ELBOW, NODE_R_HAND, rForearmLen, 0.42f, 0.58f);
                constrainElbowHinge(NODE_R_SHOULDER, NODE_R_ELBOW, NODE_R_HAND, rForearmLen,
                        new Vector3f(solvedChestFwd).fma(0.35f, solvedChestLeft).normalize());
                solveDistanceConstraint(NODE_R_SHOULDER, NODE_R_ELBOW, rUpperArmLen, 0.0f, 1.0f);
            }
        }

        // 4. Legs: distance + hip cone + backward-only knee hinge
        if (active[NODE_L_KNEE]) {
            solveDistanceConstraint(NODE_L_HIP, NODE_L_KNEE, lThighLen, 0.0f, 1.0f);
            Vector3f lHipCone = new Vector3f(solvedPelvisUp).mul(-0.82f)
                    .fma(0.45f, solvedPelvisFwd)
                    .fma(0.24f, solvedPelvisLeft)
                    .normalize();
            constrainCone(NODE_L_HIP, NODE_L_KNEE, lHipCone, lThighLen, (float) Math.toRadians(78.0), 0.0f, 1.0f);
            if (active[NODE_L_FOOT]) {
                solveDistanceConstraint(NODE_L_KNEE, NODE_L_FOOT, lCalfLen, 0.42f, 0.58f);
                constrainKneeHinge(NODE_L_HIP, NODE_L_KNEE, NODE_L_FOOT, lCalfLen, solvedPelvisFwd);
                solveDistanceConstraint(NODE_L_HIP, NODE_L_KNEE, lThighLen, 0.0f, 1.0f);
            }
        }
        if (active[NODE_R_KNEE]) {
            solveDistanceConstraint(NODE_R_HIP, NODE_R_KNEE, rThighLen, 0.0f, 1.0f);
            Vector3f rHipCone = new Vector3f(solvedPelvisUp).mul(-0.82f)
                    .fma(0.45f, solvedPelvisFwd)
                    .fma(-0.24f, solvedPelvisLeft)
                    .normalize();
            constrainCone(NODE_R_HIP, NODE_R_KNEE, rHipCone, rThighLen, (float) Math.toRadians(78.0), 0.0f, 1.0f);
            if (active[NODE_R_FOOT]) {
                solveDistanceConstraint(NODE_R_KNEE, NODE_R_FOOT, rCalfLen, 0.42f, 0.58f);
                constrainKneeHinge(NODE_R_HIP, NODE_R_KNEE, NODE_R_FOOT, rCalfLen, solvedPelvisFwd);
                solveDistanceConstraint(NODE_R_HIP, NODE_R_KNEE, rThighLen, 0.0f, 1.0f);
            }
        }

        // 5. Tail chain: anchor root to pelvis/chest + segment distances + smooth curvature limits
        if (tailBones.length > 0) {
            int rootIdx = FIXED_NODE_COUNT;
            Vector3f base = tailAttachedToChest ? pos[NODE_CHEST] : pos[NODE_PELVIS];
            Vector3f bL = tailAttachedToChest ? solvedChestLeft : solvedPelvisLeft;
            Vector3f bU = tailAttachedToChest ? solvedChestUp : solvedPelvisUp;
            Vector3f bF = tailAttachedToChest ? solvedChestFwd : solvedPelvisFwd;
            pos[rootIdx].set(base).add(fromCharacterBasis(tailRootOffsetBasis, bL, bU, bF));
            prevPos[rootIdx].set(pos[rootIdx]);

            Vector3f tailRootRef = fromCharacterBasis(tailRestDirBasis, bL, bU, bF).normalize();
            for (int k = 0; k < tailBones.length; k++) {
                int a = FIXED_NODE_COUNT + k;
                int b = FIXED_NODE_COUNT + k + 1;
                float wA = (k == 0) ? 0.0f : 0.30f;
                float wB = (k == 0) ? 1.0f : 0.70f;
                solveDistanceConstraint(a, b, tailSegLen[k], wA, wB);
                Vector3f prevDir = (k == 0)
                        ? tailRootRef
                        : new Vector3f(pos[a]).sub(pos[a - 1]).normalize();
                float maxBend = (k == 0) ? (float) Math.toRadians(85.0) : (float) Math.toRadians(48.0);
                constrainCone(a, b, prevDir, tailSegLen[k], maxBend, wA * 0.5f, 1.0f - wA * 0.5f);
            }
        }

        // 6. Soft self-separation (legs don't collapse into a single stick; hands don't bury inside chest)
        if (active[NODE_L_KNEE] && active[NODE_R_KNEE]) {
            pushApart(NODE_L_KNEE, NODE_R_KNEE, hipSpacing * 0.85f, 0.5f);
        }
        if (active[NODE_L_FOOT] && active[NODE_R_FOOT]) {
            pushApart(NODE_L_FOOT, NODE_R_FOOT, hipSpacing * 0.75f, 0.5f);
        }
        if (active[NODE_L_HAND]) {
            pushOutsideSphere(NODE_L_HAND, NODE_CHEST, torsoRadius + radii[NODE_L_HAND], 0.65f);
            pushOutsideSphere(NODE_L_HAND, NODE_PELVIS, torsoRadius + radii[NODE_L_HAND], 0.65f);
        }
        if (active[NODE_R_HAND]) {
            pushOutsideSphere(NODE_R_HAND, NODE_CHEST, torsoRadius + radii[NODE_R_HAND], 0.65f);
            pushOutsideSphere(NODE_R_HAND, NODE_PELVIS, torsoRadius + radii[NODE_R_HAND], 0.65f);
        }

        // 7. Real Minecraft voxel block collisions for EVERY dynamic node + limb midpoints!
        if (!scratchBoxes.isEmpty()) {
            float friction = applyFriction ? 0.42f : 0.0f;
            float restitution = applyFriction ? 0.06f : 0.0f;
            for (int i = 0; i < totalNodes; i++) {
                if (!active[i] || isSocketNode(i)) {
                    continue;
                }
                collideNodeWithBoxes(i, friction, restitution);
            }

            // Midpoint collisions prevent forearms, calves, and spine from clipping across stair edges/ledges
            collideSegmentMidpoint(NODE_PELVIS, NODE_CHEST, 0.5f, 0.5f);
            if (active[NODE_L_ELBOW]) collideSegmentMidpoint(NODE_L_SHOULDER, NODE_L_ELBOW, 0.0f, 1.0f);
            if (active[NODE_L_HAND]) collideSegmentMidpoint(NODE_L_ELBOW, NODE_L_HAND, 0.5f, 0.5f);
            if (active[NODE_R_ELBOW]) collideSegmentMidpoint(NODE_R_SHOULDER, NODE_R_ELBOW, 0.0f, 1.0f);
            if (active[NODE_R_HAND]) collideSegmentMidpoint(NODE_R_ELBOW, NODE_R_HAND, 0.5f, 0.5f);
            if (active[NODE_L_KNEE]) collideSegmentMidpoint(NODE_L_HIP, NODE_L_KNEE, 0.0f, 1.0f);
            if (active[NODE_L_FOOT]) collideSegmentMidpoint(NODE_L_KNEE, NODE_L_FOOT, 0.5f, 0.5f);
            if (active[NODE_R_KNEE]) collideSegmentMidpoint(NODE_R_HIP, NODE_R_KNEE, 0.0f, 1.0f);
            if (active[NODE_R_FOOT]) collideSegmentMidpoint(NODE_R_KNEE, NODE_R_FOOT, 0.5f, 0.5f);
        }
    }

    private void collectCollisionBoxes(Vector3f comWorld, @Nullable VoxelCollider collider) {
        scratchBoxes.clear();
        if (collider == null) {
            return;
        }
        double minX = comWorld.x;
        double minY = comWorld.y;
        double minZ = comWorld.z;
        double maxX = comWorld.x;
        double maxY = comWorld.y;
        double maxZ = comWorld.z;
        for (int i = 0; i < totalNodes; i++) {
            if (!active[i]) {
                continue;
            }
            Vector3f p = pos[i];
            if (p.x < minX) minX = p.x;
            if (p.y < minY) minY = p.y;
            if (p.z < minZ) minZ = p.z;
            if (p.x > maxX) maxX = p.x;
            if (p.y > maxY) maxY = p.y;
            if (p.z > maxZ) maxZ = p.z;
        }
        double pad = Math.max(0.65, bodyHeight * 0.45);
        collider.collectSolidBoxes(
                new AABB(minX - pad, minY - pad, minZ - pad, maxX + pad, maxY + pad, maxZ + pad),
                scratchBoxes
        );
    }

    private void collideNodeWithBoxes(int nodeIdx, float friction, float restitution) {
        Vector3f p = pos[nodeIdx];
        Vector3f prev = prevPos[nodeIdx];
        float r = radii[nodeIdx];
        float rSq = r * r;

        Vector3f normal = new Vector3f();
        for (int bIdx = 0; bIdx < scratchBoxes.size(); bIdx++) {
            AABB box = scratchBoxes.get(bIdx);
            double qx = clamp(p.x, box.minX, box.maxX);
            double qy = clamp(p.y, box.minY, box.maxY);
            double qz = clamp(p.z, box.minZ, box.maxZ);

            double dx = p.x - qx;
            double dy = p.y - qy;
            double dz = p.z - qz;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq >= rSq) {
                continue;
            }

            float pen;
            if (distSq > 1.0e-8) {
                double dist = Math.sqrt(distSq);
                normal.set((float) (dx / dist), (float) (dy / dist), (float) (dz / dist));
                pen = (float) (r - dist);
            } else {
                if (!pickNearestUnoccludedFace(p.x, p.y, p.z, box, scratchBoxes, bIdx, normal)) {
                    continue;
                }
                pen = r + faceDepth(p.x, p.y, p.z, box, normal);
            }

            if (isHorizontalFloorSeamGhost(normal, qy, p.y, box)) {
                continue;
            }
            if (isFaceOccluded(qx, qy, qz, normal, scratchBoxes, bIdx)) {
                continue;
            }

            // Record velocity before push so positional projection never injects artificial bounce
            float vx = p.x - prev.x;
            float vy = p.y - prev.y;
            float vz = p.z - prev.z;

            p.fma(pen, normal);
            if (normal.y > 0.45f) {
                nodeGrounded[nodeIdx] = true;
            }

            if (friction > 0.0f) {
                float vn = vx * normal.x + vy * normal.y + vz * normal.z;
                if (vn < 0.0f) {
                    float tx = vx - vn * normal.x;
                    float ty = vy - vn * normal.y;
                    float tz = vz - vn * normal.z;
                    float keepT = 1.0f - friction;
                    float bounceN = (-vn > 0.012f) ? (-vn * restitution) : 0.0f;
                    float nvx = tx * keepT + normal.x * bounceN;
                    float nvy = ty * keepT + normal.y * bounceN;
                    float nvz = tz * keepT + normal.z * bounceN;
                    prev.set(p.x - nvx, p.y - nvy, p.z - nvz);
                } else if (normal.y > 0.45f) {
                    // Resting friction along floor even when vn == 0
                    float tx = vx - vn * normal.x;
                    float ty = vy - vn * normal.y;
                    float tz = vz - vn * normal.z;
                    float keepT = 1.0f - friction * 0.75f;
                    prev.set(
                            p.x - (tx * keepT + normal.x * vn),
                            p.y - (ty * keepT + normal.y * vn),
                            p.z - (tz * keepT + normal.z * vn)
                    );
                }
            }
        }
    }

    private void collideSegmentMidpoint(int idxA, int idxB, float wA, float wB) {
        if (!active[idxA] || !active[idxB]) {
            return;
        }
        float mx = 0.5f * (pos[idxA].x + pos[idxB].x);
        float my = 0.5f * (pos[idxA].y + pos[idxB].y);
        float mz = 0.5f * (pos[idxA].z + pos[idxB].z);
        float r = Math.min(radii[idxA], radii[idxB]) * 0.85f;
        float rSq = r * r;
        Vector3f normal = new Vector3f();

        for (int bIdx = 0; bIdx < scratchBoxes.size(); bIdx++) {
            AABB box = scratchBoxes.get(bIdx);
            double qx = clamp(mx, box.minX, box.maxX);
            double qy = clamp(my, box.minY, box.maxY);
            double qz = clamp(mz, box.minZ, box.maxZ);
            double dx = mx - qx;
            double dy = my - qy;
            double dz = mz - qz;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq >= rSq) {
                continue;
            }
            float pen;
            if (distSq > 1.0e-8) {
                double dist = Math.sqrt(distSq);
                normal.set((float) (dx / dist), (float) (dy / dist), (float) (dz / dist));
                pen = (float) (r - dist);
            } else {
                if (!pickNearestUnoccludedFace(mx, my, mz, box, scratchBoxes, bIdx, normal)) {
                    continue;
                }
                pen = r + faceDepth(mx, my, mz, box, normal);
            }
            if (isHorizontalFloorSeamGhost(normal, qy, my, box)
                    || isFaceOccluded(qx, qy, qz, normal, scratchBoxes, bIdx)) {
                continue;
            }
            float corr = pen * 0.75f;
            if (wA > 0.0f) {
                pos[idxA].fma(corr * wA, normal);
            }
            if (wB > 0.0f) {
                pos[idxB].fma(corr * wB, normal);
            }
            mx = 0.5f * (pos[idxA].x + pos[idxB].x);
            my = 0.5f * (pos[idxA].y + pos[idxB].y);
            mz = 0.5f * (pos[idxA].z + pos[idxB].z);
        }
    }

    private void solveDistanceConstraint(int idxA, int idxB, float restLen, float wA, float wB) {
        Vector3f a = pos[idxA];
        Vector3f b = pos[idxB];
        float dx = b.x - a.x;
        float dy = b.y - a.y;
        float dz = b.z - a.z;
        float distSq = dx * dx + dy * dy + dz * dz;
        if (distSq < 1.0e-10f) {
            b.y -= restLen;
            return;
        }
        float dist = (float) Math.sqrt(distSq);
        float diff = (dist - restLen) / dist;
        if (wA > 0.0f) {
            a.x += dx * diff * wA;
            a.y += dy * diff * wA;
            a.z += dz * diff * wA;
        }
        if (wB > 0.0f) {
            b.x -= dx * diff * wB;
            b.y -= dy * diff * wB;
            b.z -= dz * diff * wB;
        }
    }

    private void constrainCone(
            int rootIdx,
            int childIdx,
            Vector3f coneAxisUnit,
            float segLen,
            float maxAngleRad,
            float wRoot,
            float wChild
    ) {
        Vector3f delta = new Vector3f(pos[childIdx]).sub(pos[rootIdx]);
        float len = delta.length();
        if (len < 1.0e-5f) {
            return;
        }
        Vector3f dir = new Vector3f(delta).div(len);
        float cosMax = (float) Math.cos(maxAngleRad);
        float dot = dir.dot(coneAxisUnit);
        if (dot >= cosMax) {
            return;
        }

        // Project dir onto the cone boundary around coneAxisUnit
        Vector3f perp = new Vector3f(dir).fma(-dot, coneAxisUnit);
        float perpLen = perp.length();
        if (perpLen < 1.0e-5f) {
            // Exactly opposite cone axis: pick deterministic fallback perpendicular
            perp.set(coneAxisUnit.y, -coneAxisUnit.x, 0.0f);
            if (perp.lengthSquared() < 1.0e-5f) {
                perp.set(0.0f, -coneAxisUnit.z, coneAxisUnit.y);
            }
            perp.normalize();
        } else {
            perp.div(perpLen);
        }
        float sinMax = (float) Math.sin(maxAngleRad);
        Vector3f clampedDir = new Vector3f(coneAxisUnit).mul(cosMax).fma(sinMax, perp).normalize();
        Vector3f targetChild = new Vector3f(pos[rootIdx]).fma(segLen, clampedDir);
        Vector3f corr = targetChild.sub(pos[childIdx]);
        if (wRoot > 0.0f) {
            pos[rootIdx].fma(-wRoot, corr);
            prevPos[rootIdx].fma(-wRoot * 0.85f, corr);
        }
        if (wChild > 0.0f) {
            pos[childIdx].fma(wChild, corr);
            prevPos[childIdx].fma(wChild * 0.85f, corr);
        }
    }

    private void constrainElbowHinge(
            int shoulderIdx,
            int elbowIdx,
            int handIdx,
            float forearmLen,
            Vector3f preferredBendDir
    ) {
        Vector3f upper = new Vector3f(pos[elbowIdx]).sub(pos[shoulderIdx]);
        Vector3f lower = new Vector3f(pos[handIdx]).sub(pos[elbowIdx]);
        float uLen = upper.length();
        float lLen = lower.length();
        if (uLen < 1.0e-5f || lLen < 1.0e-5f) {
            return;
        }
        upper.div(uLen);
        lower.div(lLen);

        // Compute anatomical forward/inward bend axis orthogonal to upper arm
        Vector3f bendAxis = new Vector3f(preferredBendDir).fma(-preferredBendDir.dot(upper), upper);
        if (bendAxis.lengthSquared() < 1.0e-5f) {
            // Fallback orthogonal when arm points straight along preferredBendDir
            bendAxis.set(solvedChestUp).fma(-solvedChestUp.dot(upper), upper);
        }
        if (bendAxis.lengthSquared() < 1.0e-5f) {
            return;
        }
        bendAxis.normalize();

        float alongUpper = lower.dot(upper);
        float alongBend = lower.dot(bendAxis);
        Vector3f lateral = new Vector3f(lower).fma(-alongUpper, upper).fma(-alongBend, bendAxis);

        boolean changed = false;
        // Prevent extreme hyperextension backward past -0.18 along bendAxis
        if (alongBend < -0.18f) {
            alongBend = -0.18f;
            changed = true;
        }
        // Prevent forearm folding back inside upper arm (> 138 deg bend)
        float minAlongUpper = (float) Math.cos(Math.toRadians(138.0));
        if (alongUpper < minAlongUpper) {
            alongUpper = minAlongUpper;
            alongBend = Math.max(alongBend, 0.35f);
            changed = true;
        }
        // Softly keep forearm near anatomical hinge plane
        if (lateral.lengthSquared() > 0.20f) {
            lateral.mul(0.75f);
            changed = true;
        }
        if (changed) {
            Vector3f clamped = new Vector3f(upper).mul(alongUpper).fma(alongBend, bendAxis).add(lateral);
            if (clamped.lengthSquared() > 1.0e-6f) {
                clamped.normalize();
                Vector3f target = new Vector3f(pos[elbowIdx]).fma(forearmLen, clamped);
                Vector3f corr = target.sub(pos[handIdx]);
                pos[handIdx].add(corr);
                prevPos[handIdx].fma(0.85f, corr);
            }
        }
    }

    private void constrainKneeHinge(
            int hipIdx,
            int kneeIdx,
            int footIdx,
            float calfLen,
            Vector3f pelvisFwd
    ) {
        Vector3f thigh = new Vector3f(pos[kneeIdx]).sub(pos[hipIdx]);
        Vector3f calf = new Vector3f(pos[footIdx]).sub(pos[kneeIdx]);
        float tLen = thigh.length();
        float cLen = calf.length();
        if (tLen < 1.0e-5f || cLen < 1.0e-5f) {
            return;
        }
        thigh.div(tLen);
        calf.div(cLen);

        // Knees bend BACKWARD (-pelvisFwd projected perpendicular to thigh)
        Vector3f backDir = new Vector3f(pelvisFwd).negate();
        backDir.fma(-backDir.dot(thigh), thigh);
        if (backDir.lengthSquared() < 1.0e-5f) {
            backDir.set(solvedPelvisUp).negate().fma(solvedPelvisUp.dot(thigh), thigh);
        }
        if (backDir.lengthSquared() < 1.0e-5f) {
            return;
        }
        backDir.normalize();

        float alongThigh = calf.dot(thigh);
        float alongBack = calf.dot(backDir);
        Vector3f lateral = new Vector3f(calf).fma(-alongThigh, thigh).fma(-alongBack, backDir);

        boolean changed = false;
        // Block forward flamingo hyperextension
        if (alongBack < -0.06f) {
            alongBack = -0.06f;
            changed = true;
        }
        // Limit knee flexion to <= 135 degrees
        float minAlongThigh = (float) Math.cos(Math.toRadians(135.0));
        if (alongThigh < minAlongThigh) {
            alongThigh = minAlongThigh;
            alongBack = Math.max(alongBack, 0.40f);
            changed = true;
        }
        // Keep calf close to true hinge plane
        if (lateral.lengthSquared() > 0.12f) {
            lateral.mul(0.65f);
            changed = true;
        }
        if (changed) {
            Vector3f clamped = new Vector3f(thigh).mul(alongThigh).fma(alongBack, backDir).add(lateral);
            if (clamped.lengthSquared() > 1.0e-6f) {
                clamped.normalize();
                Vector3f target = new Vector3f(pos[kneeIdx]).fma(calfLen, clamped);
                Vector3f corr = target.sub(pos[footIdx]);
                pos[footIdx].add(corr);
                prevPos[footIdx].fma(0.85f, corr);
            }
        }
    }

    private void pushApart(int idxA, int idxB, float minDist, float stiffness) {
        Vector3f diff = new Vector3f(pos[idxB]).sub(pos[idxA]);
        float distSq = diff.lengthSquared();
        if (distSq >= minDist * minDist) {
            return;
        }
        if (distSq < 1.0e-8f) {
            diff.set(solvedPelvisLeft);
        } else {
            diff.div((float) Math.sqrt(distSq));
        }
        float push = 0.5f * (minDist - (float) Math.sqrt(distSq)) * stiffness;
        pos[idxA].fma(-push, diff);
        pos[idxB].fma(push, diff);
    }

    private void pushOutsideSphere(int freeIdx, int centerIdx, float minDist, float stiffness) {
        Vector3f diff = new Vector3f(pos[freeIdx]).sub(pos[centerIdx]);
        float distSq = diff.lengthSquared();
        if (distSq >= minDist * minDist || distSq < 1.0e-8f) {
            return;
        }
        float dist = (float) Math.sqrt(distSq);
        float push = (minDist - dist) * stiffness;
        pos[freeIdx].fma(push / dist, diff);
    }

    private void applyTwoBoneLimb(
            int upperBone,
            int lowerBone,
            int endBone,
            Vector3f targetMid,
            Vector3f targetEnd,
            boolean hasMid,
            boolean hasEnd,
            Vector3f anatomicalBendHint,
            boolean isArm,
            float weight,
            Matrix4f[] world,
            Matrix4f[] skin
    ) {
        if (upperBone < 0 || !hasMid) {
            return;
        }
        Vector3f pRoot = world[upperBone].getTranslation(new Vector3f());
        Vector3f curUpperDir;
        if (lowerBone >= 0) {
            curUpperDir = world[lowerBone].getTranslation(new Vector3f()).sub(pRoot);
        } else {
            curUpperDir = new Vector3f(0.0f, -1.0f, 0.0f);
        }
        Vector3f tgtUpperDir = new Vector3f(targetMid).sub(pRoot);
        if (curUpperDir.lengthSquared() > 1.0e-7f && tgtUpperDir.lengthSquared() > 1.0e-7f) {
            Quaternionf qUpper = safeRotationTo(curUpperDir, tgtUpperDir);

            // Twist alignment so elbow/knee bends along its natural anatomical hinge plane
            if (lowerBone >= 0 && endBone >= 0 && hasEnd) {
                Vector3f uHat = new Vector3f(tgtUpperDir).normalize();
                Vector3f desiredBend = new Vector3f(targetEnd).sub(targetMid);
                if (desiredBend.lengthSquared() > 1.0e-6f) {
                    desiredBend.normalize();
                    desiredBend.fma(-desiredBend.dot(uHat), uHat);
                    if (desiredBend.lengthSquared() > 0.04f) {
                        desiredBend.normalize();
                        Vector3f curBend = new Vector3f(anatomicalBendHint);
                        qUpper.transform(curBend);
                        curBend.fma(-curBend.dot(uHat), uHat);
                        if (curBend.lengthSquared() > 0.04f) {
                            curBend.normalize();
                            float sinTwist = new Vector3f(curBend).cross(desiredBend).dot(uHat);
                            float cosTwist = clamp(curBend.dot(desiredBend), -1.0f, 1.0f);
                            float maxTwist = (float) Math.toRadians(isArm ? 70.0 : 55.0);
                            float twistAngle = clamp((float) Math.atan2(sinTwist, cosTwist), -maxTwist, maxTwist);
                            Quaternionf qTwist = new Quaternionf().fromAxisAngleRad(uHat, twistAngle);
                            qUpper.premul(qTwist).normalize();
                        }
                    }
                }
            }
            pivotBone(upperBone, pRoot, new Quaternionf().slerp(qUpper, weight), world, skin);
        }

        if (lowerBone >= 0 && endBone >= 0 && hasEnd) {
            Vector3f pMid = world[lowerBone].getTranslation(new Vector3f());
            Vector3f curLowerDir = world[endBone].getTranslation(new Vector3f()).sub(pMid);
            Vector3f tgtLowerDir = new Vector3f(targetEnd).sub(pMid);
            if (curLowerDir.lengthSquared() > 1.0e-7f && tgtLowerDir.lengthSquared() > 1.0e-7f) {
                Quaternionf qLower = safeRotationTo(curLowerDir, tgtLowerDir);
                pivotBone(lowerBone, pMid, new Quaternionf().slerp(qLower, weight), world, skin);
            }
        }
    }

    private void relaxFootIfPresent(
            int footBone,
            int calfBone,
            Vector3f floorUpModel,
            boolean footGrounded,
            float weight,
            Matrix4f[] world,
            Matrix4f[] skin
    ) {
        if (footBone < 0 || calfBone < 0 || !footGrounded) {
            return;
        }
        // Subtle natural ankle alignment when resting on floor
        Vector3f footOrigin = world[footBone].getTranslation(new Vector3f());
        Vector3f calfDir = new Vector3f(footOrigin).sub(world[calfBone].getTranslation(new Vector3f()));
        if (calfDir.lengthSquared() < 1.0e-6f) {
            return;
        }
        calfDir.normalize();
        Vector3f sideAxis = new Vector3f(calfDir).cross(floorUpModel);
        if (sideAxis.lengthSquared() < 1.0e-5f) {
            return;
        }
        sideAxis.normalize();
        float droop = clamp(calfDir.dot(floorUpModel) * -0.25f, -0.35f, 0.35f) * weight;
        if (Math.abs(droop) > 0.02f) {
            pivotBone(footBone, footOrigin, new Quaternionf().fromAxisAngleRad(sideAxis, droop), world, skin);
        }
    }

    private void pivotBone(int rootBone, Vector3f origin, Quaternionf rotation, Matrix4f[] world, Matrix4f[] skin) {
        if (rootBone < 0 || rootBone >= boneCount) {
            return;
        }
        Matrix4f delta = new Matrix4f()
                .translation(origin)
                .rotate(rotation)
                .translate(-origin.x, -origin.y, -origin.z);
        applyDeltaToBones(descendants[rootBone], delta, world, skin);
    }

    private static void applyDeltaToBones(int[] boneIndices, Matrix4f delta, Matrix4f[] world, Matrix4f[] skin) {
        for (int idx : boneIndices) {
            world[idx].mulLocal(delta);
            skin[idx].mulLocal(delta);
        }
    }

    private void deriveCharacterBasis(Vector3f[] bindPos) {
        modelUp.set(0.0f, 1.0f, 0.0f);
        Vector3f left = null;
        if (lUpperArmBone >= 0 && rUpperArmBone >= 0) {
            Vector3f d = new Vector3f(bindPos[lUpperArmBone]).sub(bindPos[rUpperArmBone]);
            d.y = 0.0f;
            if (d.lengthSquared() > 1.0e-6f) {
                left = d.normalize();
            }
        }
        if (left == null && lThighBone >= 0 && rThighBone >= 0) {
            Vector3f d = new Vector3f(bindPos[lThighBone]).sub(bindPos[rThighBone]);
            d.y = 0.0f;
            if (d.lengthSquared() > 1.0e-6f) {
                left = d.normalize();
            }
        }
        if (left == null) {
            left = new Vector3f(1.0f, 0.0f, 0.0f);
        }
        modelLeft.set(left);
        modelForward.set(modelLeft).cross(modelUp);
        if (modelForward.lengthSquared() < 1.0e-6f) {
            modelForward.set(0.0f, 0.0f, 1.0f);
        } else {
            modelForward.normalize();
        }
    }

    private void toCharacterBasis(Vector3f modelVec, Vector3f outBasisCoords) {
        outBasisCoords.set(
                modelVec.dot(modelLeft),
                modelVec.dot(modelUp),
                modelVec.dot(modelForward)
        );
    }

    private static Vector3f fromCharacterBasis(Vector3f coords, Vector3f left, Vector3f up, Vector3f fwd) {
        return new Vector3f()
                .fma(coords.x, left)
                .fma(coords.y, up)
                .fma(coords.z, fwd);
    }

    private static boolean isSocketNode(int idx) {
        return idx == NODE_L_SHOULDER || idx == NODE_R_SHOULDER
                || idx == NODE_L_HIP || idx == NODE_R_HIP;
    }

    private static int[][] buildDescendantTable(List<SourceBone> bones) {
        int n = bones.size();
        @SuppressWarnings("unchecked")
        List<Integer>[] lists = new List[n];
        for (int i = 0; i < n; i++) {
            lists[i] = new ArrayList<>();
        }
        for (int i = 0; i < n; i++) {
            int cur = i;
            for (int depth = 0; depth < n && cur >= 0 && cur < n; depth++) {
                lists[cur].add(i);
                int parent = bones.get(cur).parentIndex();
                if (parent == cur) {
                    break;
                }
                cur = parent;
            }
        }
        int[][] table = new int[n][];
        for (int i = 0; i < n; i++) {
            List<Integer> l = lists[i];
            int[] arr = new int[l.size()];
            for (int k = 0; k < l.size(); k++) {
                arr[k] = l.get(k);
            }
            table[i] = arr;
        }
        return table;
    }

    private static int hierarchyDepth(List<SourceBone> bones, int idx) {
        int depth = 0;
        int cur = idx;
        for (int step = 0; step < bones.size() && cur >= 0 && cur < bones.size(); step++) {
            int p = bones.get(cur).parentIndex();
            if (p < 0 || p >= bones.size() || p == cur) {
                break;
            }
            depth++;
            cur = p;
        }
        return depth;
    }

    private static boolean isDescendantOf(List<SourceBone> bones, int childIdx, int ancestorIdx) {
        if (ancestorIdx < 0 || childIdx < 0 || childIdx >= bones.size()) {
            return false;
        }
        int cur = childIdx;
        for (int step = 0; step < bones.size() && cur >= 0 && cur < bones.size(); step++) {
            if (cur == ancestorIdx) {
                return true;
            }
            int p = bones.get(cur).parentIndex();
            if (p == cur) {
                break;
            }
            cur = p;
        }
        return false;
    }

    private static int[] discoverTailChain(@Nullable List<SourceBone> bones, MappedSkeleton rig) {
        if (bones == null || bones.isEmpty()) {
            return new int[0];
        }
        Set<Integer> mappedCore = new HashSet<>();
        for (ValveBipedBone slot : ValveBipedBone.values()) {
            int idx = rig.indexOf(slot);
            if (idx >= 0) {
                mappedCore.add(idx);
            }
        }
        Set<Integer> tailSet = new HashSet<>();
        for (int i = 0; i < bones.size(); i++) {
            if (mappedCore.contains(i)) {
                continue;
            }
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if (lower.contains("tail") && !lower.contains("ponytail") && !lower.contains("pigtail") && !lower.contains("coattail")) {
                tailSet.add(i);
            }
        }
        if (tailSet.isEmpty()) {
            return new int[0];
        }

        // Find root tail bones and pick the longest parent-to-child chain
        List<Integer> bestChain = List.of();
        for (int candidateRoot : tailSet) {
            int parent = bones.get(candidateRoot).parentIndex();
            if (tailSet.contains(parent)) {
                continue;
            }
            List<Integer> chain = new ArrayList<>();
            int cur = candidateRoot;
            Set<Integer> visited = new HashSet<>();
            while (cur >= 0 && chain.size() < MAX_TAIL_BONES && visited.add(cur)) {
                chain.add(cur);
                int nextChild = -1;
                for (int t : tailSet) {
                    if (bones.get(t).parentIndex() == cur && !visited.contains(t)) {
                        nextChild = t;
                        break;
                    }
                }
                cur = nextChild;
            }
            if (chain.size() > bestChain.size()) {
                bestChain = chain;
            }
        }
        return bestChain.stream().mapToInt(Integer::intValue).toArray();
    }

    private static boolean pickNearestUnoccludedFace(
            double wx, double wy, double wz,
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
            Vector3f cand = new Vector3f(normals[f][0], normals[f][1], normals[f][2]);
            if (isFaceOccluded(wx, wy, wz, cand, boxes, selfIdx)) {
                continue;
            }
            // Slight bias toward pushing UP out of floors when penetration is shallow
            double score = (f == 3) ? depths[f] * 0.85 : depths[f];
            if (score < bestScore) {
                bestScore = score;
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

    private static boolean isHorizontalFloorSeamGhost(Vector3f normal, double contactY, double centerY, AABB box) {
        return Math.abs(normal.y) < 0.25f
                && (box.maxY - contactY) < 0.065
                && centerY > box.maxY;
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

    private static Quaternionf safeRotationTo(Vector3f from, Vector3f to) {
        Vector3f a = new Vector3f(from).normalize();
        Vector3f b = new Vector3f(to).normalize();
        float dot = clamp(a.dot(b), -1.0f, 1.0f);
        if (dot > 0.99999f) {
            return new Quaternionf();
        }
        if (dot < -0.99999f) {
            Vector3f ortho = new Vector3f(1.0f, 0.0f, 0.0f).cross(a);
            if (ortho.lengthSquared() < 1.0e-5f) {
                ortho.set(0.0f, 0.0f, 1.0f).cross(a);
            }
            return new Quaternionf().fromAxisAngleRad(ortho.normalize(), (float) Math.PI);
        }
        return new Quaternionf().rotationTo(a, b).normalize();
    }

    private static Quaternionf clampQuaternionAngle(Quaternionf q, float maxAngleRad) {
        Quaternionf norm = new Quaternionf(q).normalize();
        if (norm.w < 0.0f) {
            norm.set(-norm.x, -norm.y, -norm.z, -norm.w);
        }
        float angle = 2.0f * (float) Math.acos(clamp(norm.w, -1.0f, 1.0f));
        if (angle <= maxAngleRad || angle < 1.0e-5f) {
            return norm;
        }
        float sinHalf = (float) Math.sqrt(Math.max(0.0f, 1.0f - norm.w * norm.w));
        if (sinHalf < 1.0e-5f) {
            return new Quaternionf();
        }
        Vector3f axis = new Vector3f(norm.x / sinHalf, norm.y / sinHalf, norm.z / sinHalf).normalize();
        return new Quaternionf().fromAxisAngleRad(axis, maxAngleRad);
    }

    private static Quaternionf sanitizeQuat(Quaternionf q) {
        if (!Float.isFinite(q.x) || !Float.isFinite(q.y) || !Float.isFinite(q.z) || !Float.isFinite(q.w)) {
            return new Quaternionf();
        }
        float lenSq = q.lengthSquared();
        if (lenSq < 1.0e-8f) {
            return new Quaternionf();
        }
        return new Quaternionf(q).normalize();
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
