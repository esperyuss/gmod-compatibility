package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;

/**
 * Samples {@link SourceSequence} keyframes using LERP for bone positions and shortest-arc SLERP for rotations.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class MdlSequencePlayer {

    private MdlSequencePlayer() {
    }

    /**
     * Samples {@code sequence} at {@code ageSeconds} using {@link SourceSequence#isLooping()}.
     *
     * @return {@code true} if the sequence had frames and was applied; {@code false} if missing/empty.
     */
    public static boolean sample(
            LoadedSourceModel model,
            SourceSequence sequence,
            float ageSeconds,
            Vector3f[] outPositions,
            Quaternionf[] outRotations
    ) {
        if (sequence == null) {
            return false;
        }
        return sample(model, sequence, ageSeconds, sequence.isLooping(), outPositions, outRotations);
    }

    /**
     * Samples {@code sequence} at {@code ageSeconds} with explicit loop control.
     *
     * @return {@code true} if the sequence had frames and was applied; {@code false} if missing/empty.
     */
    public static boolean sample(
            LoadedSourceModel model,
            SourceSequence sequence,
            float ageSeconds,
            boolean loop,
            Vector3f[] outPositions,
            Quaternionf[] outRotations
    ) {
        if (model == null || sequence == null || sequence.frames().isEmpty()) {
            return false;
        }
        List<SourceBone> bones = model.bones();
        int boneCount = bones.size();
        if (boneCount == 0 || outPositions == null || outRotations == null) {
            return false;
        }

        List<SourceBoneKeyframe> frames = sequence.frames();
        int frameCount = frames.size();
        float safeAge = Float.isFinite(ageSeconds) ? ageSeconds : 0.0f;

        if (frameCount == 1) {
            SourceBoneKeyframe frame = frames.get(0);
            for (int i = 0; i < boneCount; i++) {
                SourceBone bone = bones.get(i);
                Vector3f pos = frame.positions().get(i);
                Quaternionf rot = frame.rotations().get(i);
                outPositions[i].set(pos != null ? pos : bone.restPos());
                outRotations[i].set(rot != null ? rot : bone.restQuat()).normalize();
            }
            return true;
        }

        float frameCursor = safeAge * sequence.fps();
        int idx0;
        int idx1;
        float alpha;

        if (loop) {
            int span = Math.max(1, frameCount - 1);
            float wrapped = positiveMod(frameCursor, span);
            idx0 = Math.min(span - 1, (int) Math.floor(wrapped));
            idx1 = Math.min(frameCount - 1, idx0 + 1);
            alpha = wrapped - idx0;
        } else {
            float clamped = Math.max(0.0f, Math.min(frameCount - 1.0f, frameCursor));
            idx0 = Math.min(frameCount - 1, (int) Math.floor(clamped));
            idx1 = Math.min(frameCount - 1, idx0 + 1);
            alpha = clamped - idx0;
        }

        SourceBoneKeyframe kf0 = frames.get(idx0);
        SourceBoneKeyframe kf1 = frames.get(idx1);
        Map<Integer, Vector3f> pos0Map = kf0.positions();
        Map<Integer, Vector3f> pos1Map = kf1.positions();
        Map<Integer, Quaternionf> rot0Map = kf0.rotations();
        Map<Integer, Quaternionf> rot1Map = kf1.rotations();

        Quaternionf q0 = new Quaternionf();
        Quaternionf q1 = new Quaternionf();

        for (int i = 0; i < boneCount; i++) {
            SourceBone bone = bones.get(i);
            Vector3f p0 = pos0Map.getOrDefault(i, bone.restPos());
            Vector3f p1 = pos1Map.getOrDefault(i, bone.restPos());
            p0.lerp(p1, alpha, outPositions[i]);

            q0.set(rot0Map.getOrDefault(i, bone.restQuat())).normalize();
            q1.set(rot1Map.getOrDefault(i, bone.restQuat())).normalize();
            q0.slerp(q1, alpha, outRotations[i]);
        }

        return true;
    }

    /**
     * Evaluates a named sequence on {@code model} and returns {@code true} if found and sampled.
     */
    public static boolean sampleByName(
            LoadedSourceModel model,
            String sequenceName,
            float ageSeconds,
            boolean forceLoop,
            Vector3f[] outPositions,
            Quaternionf[] outRotations
    ) {
        if (model == null || sequenceName == null || sequenceName.isBlank()) {
            return false;
        }
        SourceSequence seq = model.findSequence(sequenceName);
        if (seq == null || seq.frames().isEmpty()) {
            return false;
        }
        return sample(model, seq, ageSeconds, forceLoop || seq.isLooping(), outPositions, outRotations);
    }

    /**
     * Evaluates {@code sequence} directly into bone-local {@code (outPositions, outRotations)} without
     * invoking {@link ProceduralValveBipedAnimator}. When {@code sequence} is missing or empty, fills
     * the arrays with bind pose ({@link SourceBone#restPos()}, {@link SourceBone#restQuat()}).
     *
     * @return {@code true} if a non-empty sequence was sampled; {@code false} if bind pose fallback was used.
     */
    public static boolean sampleLocalPose(
            LoadedSourceModel model,
            SourceSequence sequence,
            float ageSeconds,
            boolean loop,
            Vector3f[] outPositions,
            Quaternionf[] outRotations
    ) {
        if (model == null || outPositions == null || outRotations == null) {
            return false;
        }
        if (sequence != null && !sequence.frames().isEmpty()) {
            return sample(model, sequence, ageSeconds, loop, outPositions, outRotations);
        }
        copyBindPose(model, outPositions, outRotations);
        return false;
    }

    /**
     * Allocates a per-bone local position array initialized to {@link SourceBone#restPos()}.
     */
    public static Vector3f[] allocateBindPositions(LoadedSourceModel model) {
        if (model == null || model.bones().isEmpty()) {
            return new Vector3f[0];
        }
        List<SourceBone> bones = model.bones();
        Vector3f[] out = new Vector3f[bones.size()];
        for (int i = 0; i < bones.size(); i++) {
            out[i] = new Vector3f(bones.get(i).restPos());
        }
        return out;
    }

    /**
     * Allocates a per-bone local rotation array initialized to normalized {@link SourceBone#restQuat()}.
     */
    public static Quaternionf[] allocateBindRotations(LoadedSourceModel model) {
        if (model == null || model.bones().isEmpty()) {
            return new Quaternionf[0];
        }
        List<SourceBone> bones = model.bones();
        Quaternionf[] out = new Quaternionf[bones.size()];
        for (int i = 0; i < bones.size(); i++) {
            out[i] = new Quaternionf(bones.get(i).restQuat()).normalize();
        }
        return out;
    }

    /**
     * Copies bind-pose bone-local transforms into {@code outPositions} and {@code outRotations}.
     */
    public static void copyBindPose(LoadedSourceModel model, Vector3f[] outPositions, Quaternionf[] outRotations) {
        if (model == null || outPositions == null || outRotations == null) {
            return;
        }
        List<SourceBone> bones = model.bones();
        int count = Math.min(bones.size(), Math.min(outPositions.length, outRotations.length));
        for (int i = 0; i < count; i++) {
            SourceBone bone = bones.get(i);
            outPositions[i].set(bone.restPos());
            outRotations[i].set(bone.restQuat()).normalize();
        }
    }

    /**
     * Blends two local-space poses with LERP for positions and shortest-arc SLERP for rotations.
     */
    public static void blendLocalPoses(
            Vector3f[] fromPos,
            Quaternionf[] fromRot,
            Vector3f[] toPos,
            Quaternionf[] toRot,
            float alpha,
            Vector3f[] outPos,
            Quaternionf[] outRot
    ) {
        int count = Math.min(
                Math.min(fromPos.length, fromRot.length),
                Math.min(Math.min(toPos.length, toRot.length), Math.min(outPos.length, outRot.length))
        );
        float t = Float.isFinite(alpha) ? Math.max(0.0f, Math.min(1.0f, alpha)) : 1.0f;
        Quaternionf qa = new Quaternionf();
        Quaternionf qb = new Quaternionf();
        for (int i = 0; i < count; i++) {
            fromPos[i].lerp(toPos[i], t, outPos[i]);
            qa.set(fromRot[i]).normalize();
            qb.set(toRot[i]).normalize();
            qa.slerp(qb, t, outRot[i]).normalize();
        }
    }

    private static float positiveMod(float value, int modulus) {
        float mod = value % modulus;
        if (mod < 0.0f) {
            mod += modulus;
        }
        if (mod >= modulus) {
            mod = 0.0f;
        }
        return mod;
    }
}
