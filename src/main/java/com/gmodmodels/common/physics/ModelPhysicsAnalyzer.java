package com.gmodmodels.common.physics;

import com.gmodmodels.animation.SkeletonSolver;
import com.gmodmodels.animation.ValveBipedMapper;
import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Classifies a loaded Source Engine model into a 3D {@link PhysicsShapeProfile} by inspecting its
 * skeleton rig and evaluating a 64-direction support function against its active mesh geometry.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class ModelPhysicsAnalyzer {
    private static final int MAX_SAMPLED_VERTICES = 2048;
    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Vector3f[] DIRECTIONS = buildSampleDirections();
    private static final Pattern BOUNCY_NAME_PATTERN = Pattern.compile(
            ".*(ball|soccer|basketball|football|tennis|rubber|bouncy|beach|melon).*",
            Pattern.CASE_INSENSITIVE
    );

    private record CacheKey(String modelId, String bodygroupsKey, int quantizedYaw) {
    }

    private static final ConcurrentHashMap<CacheKey, PhysicsShapeProfile> PROFILE_CACHE = new ConcurrentHashMap<>();

    private ModelPhysicsAnalyzer() {
    }

    public static void clearCache() {
        PROFILE_CACHE.clear();
    }

    /**
     * Analyzes {@code model} at unit {@code config.scale() = 1.0} and caches the resulting profile.
     * Call {@link PhysicsShapeProfile#scaled(float)} afterward to apply per-entity scale.
     */
    public static PhysicsShapeProfile analyze(
            @Nullable LoadedSourceModel model,
            @Nullable Map<String, Integer> bodygroups,
            float yawOffsetDeg
    ) {
        if (model == null) {
            return PhysicsShapeProfile.defaultHumanoid();
        }
        int quantizedYaw = Math.round(yawOffsetDeg * 10.0f);
        String bgKey = buildBodygroupsKey(bodygroups);
        CacheKey key = new CacheKey(model.modelId(), bgKey, quantizedYaw);
        PhysicsShapeProfile cached = PROFILE_CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        PhysicsShapeProfile computed = computeUnitProfile(model, bodygroups, yawOffsetDeg);
        if (PROFILE_CACHE.size() >= MAX_CACHE_ENTRIES) {
            PROFILE_CACHE.clear();
        }
        PROFILE_CACHE.putIfAbsent(key, computed);
        return computed;
    }

    private static PhysicsShapeProfile computeUnitProfile(
            LoadedSourceModel model,
            @Nullable Map<String, Integer> bodygroups,
            float yawOffsetDeg
    ) {
        Matrix4f rootBasis = SkeletonSolver.computeRootBasis(
                model.rootYawOffsetDeg() - yawOffsetDeg,
                model.recommendedScale()
        );

        List<SourceMesh> activeMeshes = model.collectActiveMeshes(bodygroups);
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(model.bones());
        boolean humanoid = isHumanoidSkeleton(rig);
        boolean[] coreMappedBones = humanoid ? buildCoreMappedBoneMask(model.bones(), rig) : null;
        boolean[] excludedHumanoidBones = humanoid ? buildExcludedHumanoidBoneMask(model.bones(), rig, coreMappedBones) : null;

        int totalVerts = 0;
        for (SourceMesh mesh : activeMeshes) {
            totalVerts += mesh.vertexCount();
        }

        List<Vector3f> transformed = new ArrayList<>(Math.min(MAX_SAMPLED_VERTICES, Math.max(8, totalVerts)));
        List<Vector3f> strictCoreTransformed = humanoid
                ? new ArrayList<>(Math.min(MAX_SAMPLED_VERTICES, Math.max(8, totalVerts)))
                : null;
        List<Vector3f> coreTransformed = humanoid
                ? new ArrayList<>(Math.min(MAX_SAMPLED_VERTICES, Math.max(8, totalVerts)))
                : null;
        if (totalVerts > 0) {
            int stride = Math.max(1, totalVerts / MAX_SAMPLED_VERTICES);
            int globalIdx = 0;
            Vector3f tmp = new Vector3f();
            int boneCount = model.bones().size();
            for (SourceMesh mesh : activeMeshes) {
                float[] pos = mesh.positions();
                int[] boneIds = mesh.boneIds();
                float[] boneWeights = mesh.boneWeights();
                int vc = mesh.vertexCount();
                boolean hasSkinning = boneIds != null && boneWeights != null
                        && boneIds.length >= vc * 4 && boneWeights.length >= vc * 4 && boneCount > 0;
                for (int i = 0; i < vc; i++) {
                    if (globalIdx++ % stride != 0) {
                        continue;
                    }
                    float x = pos[i * 3];
                    float y = pos[i * 3 + 1];
                    float z = pos[i * 3 + 2];
                    if (Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z)) {
                        tmp.set(x, y, z);
                        rootBasis.transformPosition(tmp);
                        Vector3f v = new Vector3f(tmp);
                        transformed.add(v);
                        if (humanoid) {
                            if (isStrictCoreHumanoidVertex(i, hasSkinning, boneIds, boneWeights, coreMappedBones)) {
                                strictCoreTransformed.add(v);
                            }
                            if (isCoreHumanoidVertex(i, hasSkinning, boneIds, boneWeights, excludedHumanoidBones)) {
                                coreTransformed.add(v);
                            }
                        }
                    }
                }
            }
        }

        if (transformed.isEmpty()) {
            Quaternionf yawRot = new Quaternionf().rotateY((float) Math.toRadians(-yawOffsetDeg));
            Vector3f hMin = model.hullMin();
            Vector3f hMax = model.hullMax();
            for (int mask = 0; mask < 8; mask++) {
                Vector3f corner = new Vector3f(
                        (mask & 1) == 0 ? hMin.x : hMax.x,
                        (mask & 2) == 0 ? hMin.y : hMax.y,
                        (mask & 4) == 0 ? hMin.z : hMax.z
                );
                yawRot.transform(corner);
                transformed.add(corner);
            }
        }

        Vector3f min = new Vector3f(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        for (Vector3f v : transformed) {
            min.min(v);
            max.max(v);
        }

        Vector3f localCenter = new Vector3f(min).add(max).mul(0.5f);
        Vector3f halfExtents = new Vector3f(max).sub(min).mul(0.5f);
        halfExtents.x = Math.max(PhysicsShapeProfile.MIN_EXTENT, halfExtents.x);
        halfExtents.y = Math.max(PhysicsShapeProfile.MIN_EXTENT, halfExtents.y);
        halfExtents.z = Math.max(PhysicsShapeProfile.MIN_EXTENT, halfExtents.z);

        if (humanoid) {
            List<Vector3f> coreSource;
            if (strictCoreTransformed != null && strictCoreTransformed.size() >= Math.max(16, transformed.size() / 6)) {
                coreSource = strictCoreTransformed;
            } else if (coreTransformed != null && coreTransformed.size() >= 8) {
                coreSource = coreTransformed;
            } else {
                coreSource = transformed;
            }
            return buildTightHumanoidProfile(coreSource, localCenter, halfExtents, totalVerts > 0);
        }

        List<Vector3f> centered = new ArrayList<>(transformed.size());
        for (Vector3f v : transformed) {
            centered.add(new Vector3f(v).sub(localCenter));
        }
        String hint = model.modelId() + " " + model.displayName();
        return classifyPropGeometry(localCenter, halfExtents, centered, hint);
    }

    /**
     * Pure geometric prop classifier (public for direct unit testing with synthetic shapes).
     */
    public static PhysicsShapeProfile classifyPropGeometry(
            Vector3f localCenter,
            Vector3f halfExtents,
            List<Vector3f> centeredVerts,
            @Nullable String modelNameHint
    ) {
        if (centeredVerts == null || centeredVerts.isEmpty()) {
            return PhysicsShapeProfile.createBox(localCenter, halfExtents, 0.0f);
        }

        float bounceBoost = (modelNameHint != null && BOUNCY_NAME_PATTERN.matcher(modelNameHint).matches())
                ? 0.12f
                : 0.0f;

        float[] sMesh = new float[DIRECTIONS.length];
        Vector3f[] extVerts = new Vector3f[DIRECTIONS.length];
        double sumS = 0.0;

        for (int j = 0; j < DIRECTIONS.length; j++) {
            Vector3f d = DIRECTIONS[j];
            float maxDot = Float.NEGATIVE_INFINITY;
            Vector3f bestV = centeredVerts.get(0);
            for (Vector3f v : centeredVerts) {
                float dot = v.dot(d);
                if (dot > maxDot) {
                    maxDot = dot;
                    bestV = v;
                }
            }
            float clamped = Math.max(0.0f, maxDot);
            sMesh[j] = clamped;
            extVerts[j] = bestV;
            sumS += clamped;
        }

        float meanS = (float) (sumS / DIRECTIONS.length);
        if (meanS < 1.0e-4f) {
            return PhysicsShapeProfile.createBox(localCenter, halfExtents, bounceBoost);
        }

        float maxAntipodalDiff = 0.0f;
        for (int p = 0; p < DIRECTIONS.length; p += 2) {
            maxAntipodalDiff = Math.max(maxAntipodalDiff, Math.abs(sMesh[p] - sMesh[p + 1]));
        }
        float asymmetry = maxAntipodalDiff / meanS;

        float hx = halfExtents.x;
        float hy = halfExtents.y;
        float hz = halfExtents.z;
        float minH = Math.min(hx, Math.min(hy, hz));
        float maxH = Math.max(hx, Math.max(hy, hz));

        float errSphere = Float.POSITIVE_INFINITY;
        if (minH / maxH >= 0.72f && asymmetry < 0.18f) {
            errSphere = relativeRmsErrorSphere(sMesh, meanS);
        }

        float errBox = Float.POSITIVE_INFINITY;
        if (asymmetry < 0.22f) {
            errBox = relativeRmsErrorBox(sMesh, meanS, hx, hy, hz);
        }

        float bestCylErr = Float.POSITIVE_INFINITY;
        int bestCylAxis = -1;
        float bestCylRadius = 0.0f;
        float bestCylHalfLen = 0.0f;

        float bestCapErr = Float.POSITIVE_INFINITY;
        int bestCapAxis = -1;
        float bestCapRadius = 0.0f;
        float bestCapHalfSeg = 0.0f;

        if (asymmetry < 0.20f) {
            float[] ext = {hx, hy, hz};
            for (int axis = 0; axis < 3; axis++) {
                float ha = ext[(axis + 1) % 3];
                float hb = ext[(axis + 2) % 3];
                float perpRatio = Math.min(ha, hb) / Math.max(ha, hb);
                if (perpRatio < 0.72f) {
                    continue;
                }
                float r = 0.5f * (ha + hb);
                float hl = ext[axis];

                float cErr = relativeRmsErrorCylinder(sMesh, meanS, axis, r, hl);
                if (cErr < bestCylErr) {
                    bestCylErr = cErr;
                    bestCylAxis = axis;
                    bestCylRadius = r;
                    bestCylHalfLen = hl;
                }

                if (hl > Math.max(ha, hb) * 1.15f) {
                    float hs = Math.max(0.0f, hl - r);
                    float capErr = relativeRmsErrorCapsule(sMesh, meanS, axis, r, hs);
                    if (capErr < bestCapErr) {
                        bestCapErr = capErr;
                        bestCapAxis = axis;
                        bestCapRadius = r;
                        bestCapHalfSeg = hs;
                    }
                }
            }
        }

        float bestOther = Math.min(errBox, Math.min(bestCylErr, bestCapErr));
        if (errSphere <= 0.085f && errSphere <= bestOther + 0.02f) {
            return PhysicsShapeProfile.createSphere(localCenter, meanS, bounceBoost);
        }

        float bestErr = Math.min(errSphere, bestOther);
        if (bestErr <= 0.13f) {
            if (errSphere <= bestErr + 1.0e-5f) {
                return PhysicsShapeProfile.createSphere(localCenter, meanS, bounceBoost);
            }
            if (bestCapErr <= bestErr + 1.0e-5f && bestCapAxis >= 0) {
                return PhysicsShapeProfile.createCapsule(
                        localCenter, cardinalAxis(bestCapAxis), bestCapRadius, bestCapHalfSeg, bounceBoost);
            }
            if (bestCylErr <= bestErr + 1.0e-5f && bestCylAxis >= 0) {
                return PhysicsShapeProfile.createCylinder(
                        localCenter, cardinalAxis(bestCylAxis), bestCylRadius, bestCylHalfLen, bounceBoost);
            }
            if (errBox <= bestErr + 1.0e-5f) {
                return PhysicsShapeProfile.createBox(localCenter, halfExtents, bounceBoost);
            }
        }

        List<Vector3f> dedupVerts = deduplicateExtremalVertices(extVerts, maxH);
        return PhysicsShapeProfile.createConvexPolyhedron(localCenter, halfExtents, dedupVerts, bounceBoost);
    }

    private static boolean isHumanoidSkeleton(MappedSkeleton rig) {
        return rig.mappedCount() >= 6
                && rig.has(ValveBipedBone.PELVIS)
                && (rig.has(ValveBipedBone.HEAD) || rig.has(ValveBipedBone.SPINE) || rig.has(ValveBipedBone.SPINE2))
                && (rig.has(ValveBipedBone.L_THIGH)
                || rig.has(ValveBipedBone.R_THIGH)
                || rig.has(ValveBipedBone.L_CALF)
                || rig.has(ValveBipedBone.R_CALF));
    }

    private static boolean[] buildCoreMappedBoneMask(List<SourceBone> bones, MappedSkeleton rig) {
        int count = bones.size();
        boolean[] coreMapped = new boolean[count];
        for (ValveBipedBone slot : List.of(
                ValveBipedBone.PELVIS, ValveBipedBone.SPINE, ValveBipedBone.SPINE1,
                ValveBipedBone.SPINE2, ValveBipedBone.SPINE4, ValveBipedBone.NECK, ValveBipedBone.HEAD,
                ValveBipedBone.L_CLAVICLE, ValveBipedBone.R_CLAVICLE,
                ValveBipedBone.L_THIGH, ValveBipedBone.L_CALF, ValveBipedBone.L_FOOT, ValveBipedBone.L_TOE,
                ValveBipedBone.R_THIGH, ValveBipedBone.R_CALF, ValveBipedBone.R_FOOT, ValveBipedBone.R_TOE
        )) {
            int idx = rig.indexOf(slot);
            if (idx >= 0 && idx < count) {
                coreMapped[idx] = true;
            }
        }
        return coreMapped;
    }

    /**
     * Marks arm subtrees (T-pose/A-pose outstretched hands) and protruding appendages (tails, capes,
     * wings, weapons, hair) so they do not inflate the humanoid torso collider and cause floating
     * when the ragdoll lies horizontally on the ground.
     */
    private static boolean[] buildExcludedHumanoidBoneMask(List<SourceBone> bones, MappedSkeleton rig, boolean[] coreMapped) {
        int count = bones.size();
        boolean[] excluded = new boolean[count];
        int lArm = rig.indexOf(ValveBipedBone.L_UPPERARM);
        int rArm = rig.indexOf(ValveBipedBone.R_UPPERARM);
        if (lArm >= 0 && lArm < count) {
            excluded[lArm] = true;
        }
        if (rArm >= 0 && rArm < count) {
            excluded[rArm] = true;
        }

        for (int i = 0; i < count; i++) {
            if (coreMapped[i]) {
                continue;
            }
            String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
            if (isAppendageBoneName(lower)) {
                excluded[i] = true;
            }
        }

        // Propagate exclusion to descendants (bounded for malformed out-of-order skeletons)
        for (int i = 0; i < count; i++) {
            if (excluded[i] || coreMapped[i]) {
                continue;
            }
            int parent = bones.get(i).parentIndex();
            for (int depth = 0; depth < count && parent >= 0 && parent < count; depth++) {
                if (excluded[parent]) {
                    excluded[i] = true;
                    break;
                }
                parent = bones.get(parent).parentIndex();
            }
        }
        return excluded;
    }

    private static boolean isStrictCoreHumanoidVertex(
            int vertexIdx,
            boolean hasSkinning,
            int[] boneIds,
            float[] boneWeights,
            boolean[] coreMappedBones
    ) {
        if (!hasSkinning || coreMappedBones == null || coreMappedBones.length == 0) {
            return false;
        }
        int base = vertexIdx * 4;
        float coreWeight = 0.0f;
        float otherWeight = 0.0f;
        for (int k = 0; k < 4; k++) {
            float w = boneWeights[base + k];
            if (!Float.isFinite(w) || w <= 1.0e-4f) {
                continue;
            }
            int boneId = boneIds[base + k];
            if (boneId >= 0 && boneId < coreMappedBones.length && coreMappedBones[boneId]) {
                coreWeight += w;
            } else {
                otherWeight += w;
            }
        }
        return coreWeight > 0.0f && coreWeight >= otherWeight;
    }

    private static boolean isAppendageBoneName(String lower) {
        return lower.contains("tail")
                || lower.contains("wing")
                || lower.contains("cape")
                || lower.contains("cloak")
                || lower.contains("scarf")
                || lower.contains("ribbon")
                || lower.contains("ponytail")
                || lower.contains("hair")
                || lower.contains("weapon")
                || lower.contains("sword")
                || lower.contains("gun")
                || lower.contains("backpack")
                || lower.contains("skirt")
                || lower.contains("dress")
                || lower.contains("prop")
                || lower.contains("attach");
    }

    private static boolean isCoreHumanoidVertex(
            int vertexIdx,
            boolean hasSkinning,
            int[] boneIds,
            float[] boneWeights,
            boolean[] excludedBones
    ) {
        if (!hasSkinning || excludedBones == null || excludedBones.length == 0) {
            return true;
        }
        int base = vertexIdx * 4;
        float coreWeight = 0.0f;
        float excludedWeight = 0.0f;
        for (int k = 0; k < 4; k++) {
            float w = boneWeights[base + k];
            if (!Float.isFinite(w) || w <= 1.0e-4f) {
                continue;
            }
            int boneId = boneIds[base + k];
            if (boneId >= 0 && boneId < excludedBones.length && excludedBones[boneId]) {
                excludedWeight += w;
            } else {
                coreWeight += w;
            }
        }
        if (coreWeight + excludedWeight <= 1.0e-4f) {
            return true;
        }
        return coreWeight >= excludedWeight;
    }

    /**
     * Computes tight, floor-accurate core torso/body bounds for a humanoid character from core
     * (non-arm, non-appendage) vertices using torso-band percentiles so lying flat never hovers.
     */
    private static PhysicsShapeProfile buildTightHumanoidProfile(
            List<Vector3f> coreVerts,
            Vector3f fallbackCenter,
            Vector3f fallbackHalfExtents,
            boolean hasMeshVertices
    ) {
        if (!hasMeshVertices || coreVerts.size() < 8) {
            return PhysicsShapeProfile.createHumanoid(fallbackCenter, fallbackHalfExtents);
        }

        int n = coreVerts.size();
        float[] ys = new float[n];
        float minY = Float.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            float y = coreVerts.get(i).y;
            ys[i] = y;
            if (y < minY) {
                minY = y;
            }
        }
        Arrays.sort(ys);
        float maxY = percentileSorted(ys, 0.99f);
        float height = Math.max(0.20f, maxY - minY);
        float hy = Math.max(PhysicsShapeProfile.MIN_EXTENT, height * 0.5f);
        float cy = minY + hy;

        // Collect torso-band vertices (excluding feet/toes & tall ears/horns) for true chest/belly/side thickness
        float bandMinY = minY + height * 0.14f;
        float bandMaxY = minY + height * 0.86f;
        float[] xs = new float[n];
        float[] zs = new float[n];
        int bandCount = 0;
        for (int i = 0; i < n; i++) {
            Vector3f v = coreVerts.get(i);
            if (v.y >= bandMinY && v.y <= bandMaxY) {
                xs[bandCount] = v.x;
                zs[bandCount] = v.z;
                bandCount++;
            }
        }
        if (bandCount < 6) {
            bandCount = n;
            for (int i = 0; i < n; i++) {
                Vector3f v = coreVerts.get(i);
                xs[i] = v.x;
                zs[i] = v.z;
            }
        }

        Arrays.sort(xs, 0, bandCount);
        Arrays.sort(zs, 0, bandCount);
        float xLo = percentileSorted(xs, bandCount, 0.06f);
        float xHi = percentileSorted(xs, bandCount, 0.94f);
        float zLo = percentileSorted(zs, bandCount, 0.06f);
        float zHi = percentileSorted(zs, bandCount, 0.94f);

        float cx = 0.5f * (xLo + xHi);
        float cz = 0.5f * (zLo + zHi);
        float minHoriz = Math.max(PhysicsShapeProfile.MIN_EXTENT, height * 0.075f);
        float hx = clamp(0.5f * (xHi - xLo), minHoriz, Math.max(minHoriz, height * 0.34f));
        float hz = clamp(0.5f * (zHi - zLo), minHoriz, Math.max(minHoriz, height * 0.28f));

        return PhysicsShapeProfile.createHumanoid(
                new Vector3f(cx, cy, cz),
                new Vector3f(hx, hy, hz)
        );
    }

    private static float percentileSorted(float[] sorted, float q) {
        return percentileSorted(sorted, sorted.length, q);
    }

    private static float percentileSorted(float[] sorted, int length, float q) {
        if (length <= 0) {
            return 0.0f;
        }
        float pos = clamp(q, 0.0f, 1.0f) * (length - 1);
        int lo = (int) Math.floor(pos);
        int hi = Math.min(length - 1, lo + 1);
        float frac = pos - lo;
        return sorted[lo] + (sorted[hi] - sorted[lo]) * frac;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float relativeRmsErrorSphere(float[] sMesh, float radius) {
        double sq = 0.0;
        for (float v : sMesh) {
            double diff = v - radius;
            sq += diff * diff;
        }
        return (float) (Math.sqrt(sq / sMesh.length) / radius);
    }

    private static float relativeRmsErrorBox(float[] sMesh, float meanS, float hx, float hy, float hz) {
        double sq = 0.0;
        for (int i = 0; i < DIRECTIONS.length; i++) {
            Vector3f d = DIRECTIONS[i];
            double pred = Math.abs(d.x) * hx + Math.abs(d.y) * hy + Math.abs(d.z) * hz;
            double diff = sMesh[i] - pred;
            sq += diff * diff;
        }
        return (float) (Math.sqrt(sq / DIRECTIONS.length) / meanS);
    }

    private static float relativeRmsErrorCylinder(float[] sMesh, float meanS, int axis, float r, float hl) {
        double sq = 0.0;
        for (int i = 0; i < DIRECTIONS.length; i++) {
            Vector3f d = DIRECTIONS[i];
            float da = axisComponent(d, axis);
            double p = Math.min(1.0, Math.abs(da));
            double perp = Math.sqrt(Math.max(0.0, 1.0 - p * p));
            double pred = hl * p + r * perp;
            double diff = sMesh[i] - pred;
            sq += diff * diff;
        }
        return (float) (Math.sqrt(sq / DIRECTIONS.length) / meanS);
    }

    private static float relativeRmsErrorCapsule(float[] sMesh, float meanS, int axis, float r, float hs) {
        double sq = 0.0;
        for (int i = 0; i < DIRECTIONS.length; i++) {
            Vector3f d = DIRECTIONS[i];
            float da = axisComponent(d, axis);
            double pred = hs * Math.abs(da) + r;
            double diff = sMesh[i] - pred;
            sq += diff * diff;
        }
        return (float) (Math.sqrt(sq / DIRECTIONS.length) / meanS);
    }

    private static float axisComponent(Vector3f v, int axis) {
        return switch (axis) {
            case 0 -> v.x;
            case 1 -> v.y;
            default -> v.z;
        };
    }

    private static Vector3f cardinalAxis(int axis) {
        return switch (axis) {
            case 0 -> new Vector3f(1.0f, 0.0f, 0.0f);
            case 1 -> new Vector3f(0.0f, 1.0f, 0.0f);
            default -> new Vector3f(0.0f, 0.0f, 1.0f);
        };
    }

    private static List<Vector3f> deduplicateExtremalVertices(Vector3f[] extVerts, float maxExtent) {
        float mergeDistSq = (0.05f * maxExtent) * (0.05f * maxExtent);
        List<Vector3f> unique = new ArrayList<>(PhysicsShapeProfile.MAX_CONTACT_VERTICES);
        for (Vector3f candidate : extVerts) {
            if (candidate == null) {
                continue;
            }
            boolean duplicate = false;
            for (Vector3f existing : unique) {
                if (existing.distanceSquared(candidate) <= mergeDistSq) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                unique.add(new Vector3f(candidate));
                if (unique.size() >= PhysicsShapeProfile.MAX_CONTACT_VERTICES) {
                    break;
                }
            }
        }
        return unique;
    }

    private static String buildBodygroupsKey(@Nullable Map<String, Integer> bodygroups) {
        if (bodygroups == null || bodygroups.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        bodygroups.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.naturalOrder()))
                .forEach(e -> sb.append(e.getKey().toLowerCase(Locale.ROOT))
                        .append('=')
                        .append(e.getValue())
                        .append(';'));
        return sb.toString();
    }

    private static Vector3f[] buildSampleDirections() {
        List<Vector3f> dirs = new ArrayList<>(64);
        // 3 cardinal antipodal pairs (6)
        addAntipodalPair(dirs, new Vector3f(1.0f, 0.0f, 0.0f));
        addAntipodalPair(dirs, new Vector3f(0.0f, 1.0f, 0.0f));
        addAntipodalPair(dirs, new Vector3f(0.0f, 0.0f, 1.0f));

        // 6 edge diagonal antipodal pairs (12)
        float invSqrt2 = (float) (1.0 / Math.sqrt(2.0));
        addAntipodalPair(dirs, new Vector3f(invSqrt2, invSqrt2, 0.0f));
        addAntipodalPair(dirs, new Vector3f(invSqrt2, -invSqrt2, 0.0f));
        addAntipodalPair(dirs, new Vector3f(invSqrt2, 0.0f, invSqrt2));
        addAntipodalPair(dirs, new Vector3f(invSqrt2, 0.0f, -invSqrt2));
        addAntipodalPair(dirs, new Vector3f(0.0f, invSqrt2, invSqrt2));
        addAntipodalPair(dirs, new Vector3f(0.0f, invSqrt2, -invSqrt2));

        // 4 corner diagonal antipodal pairs (8)
        float invSqrt3 = (float) (1.0 / Math.sqrt(3.0));
        addAntipodalPair(dirs, new Vector3f(invSqrt3, invSqrt3, invSqrt3));
        addAntipodalPair(dirs, new Vector3f(invSqrt3, invSqrt3, -invSqrt3));
        addAntipodalPair(dirs, new Vector3f(invSqrt3, -invSqrt3, invSqrt3));
        addAntipodalPair(dirs, new Vector3f(invSqrt3, -invSqrt3, -invSqrt3));

        // 19 Fibonacci upper-hemisphere antipodal pairs (38) -> 64 total
        double goldenAngle = Math.PI * (3.0 - Math.sqrt(5.0));
        int fibPairs = 19;
        for (int i = 0; i < fibPairs; i++) {
            double y = (i + 0.5) / fibPairs; // strictly in (0, 1)
            double r = Math.sqrt(Math.max(0.0, 1.0 - y * y));
            double theta = goldenAngle * (i + 1);
            Vector3f v = new Vector3f(
                    (float) (Math.cos(theta) * r),
                    (float) y,
                    (float) (Math.sin(theta) * r)
            ).normalize();
            addAntipodalPair(dirs, v);
        }
        return dirs.toArray(new Vector3f[0]);
    }

    private static void addAntipodalPair(List<Vector3f> dirs, Vector3f unitDir) {
        dirs.add(new Vector3f(unitDir).normalize());
        dirs.add(new Vector3f(unitDir).negate().normalize());
    }
}
