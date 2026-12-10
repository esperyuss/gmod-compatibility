package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.BitSet;
import java.util.List;
import java.util.Locale;

/**
 * Procedural ValveBiped character animator driving idle breathing, locomotion, crouching, jumping,
 * swimming, elytra gliding, sitting, head/neck look tracking, attack swings, held items, and preset poses.
 *
 * <p>All procedural rotations are defined in character Y-up space ({@code Left, Up, Forward}) derived
 * from the model's own bind pose and transformed cleanly into each bone's local frame so animations
 * behave consistently across ValveBiped, Bip01, and Mixamo rigs regardless of rest quaternion orientation.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class ProceduralValveBipedAnimator {

    private static final float MAX_HEAD_YAW_RAD = (float) Math.toRadians(75.0);
    private static final float MAX_HEAD_PITCH_RAD = (float) Math.toRadians(55.0);
    private static final float REST_ARM_ELEV_RAD = (float) Math.toRadians(-77.0);

    private ProceduralValveBipedAnimator() {
    }

    /**
     * Applies procedural animation onto {@code localPositions} and {@code localRotations}
     * (expected initialized to bind pose).
     */
    public static void animate(
            LoadedSourceModel model,
            EntityAnimInput input,
            Vector3f[] localPositions,
            Quaternionf[] localRotations
    ) {
        animate(model, ValveBipedMapper.mapSkeleton(model != null ? model.bones() : List.of()), input, localPositions, localRotations);
    }

    /**
     * Applies procedural animation using a pre-mapped {@link MappedSkeleton} and raw input weights.
     */
    public static void animate(
            LoadedSourceModel model,
            MappedSkeleton rig,
            EntityAnimInput input,
            Vector3f[] localPositions,
            Quaternionf[] localRotations
    ) {
        animate(model, rig, input, ProceduralBlendWeights.fromRawInput(input), localPositions, localRotations);
    }

    /**
     * Applies procedural animation using a pre-mapped {@link MappedSkeleton} and continuous {@link ProceduralBlendWeights}.
     */
    public static void animate(
            LoadedSourceModel model,
            MappedSkeleton rig,
            EntityAnimInput input,
            ProceduralBlendWeights weights,
            Vector3f[] localPositions,
            Quaternionf[] localRotations
    ) {
        if (model == null || input == null || model.bones().isEmpty() || rig == null) {
            return;
        }
        ProceduralBlendWeights effectiveWeights = weights != null ? weights : ProceduralBlendWeights.fromRawInput(input);
        List<SourceBone> bones = model.bones();
        int boneCount = bones.size();

        // Compute character-space bind pose orientations & positions (unit scale, with root basis rotation)
        float effectiveRootYawDeg = model.rootYawOffsetDeg() - input.config().yawOffsetDeg();
        Quaternionf rootRot = new Quaternionf()
                .rotateY((float) Math.toRadians(effectiveRootYawDeg))
                .rotateX((float) (-Math.PI / 2.0));

        Quaternionf[] bindWorldRot = new Quaternionf[boneCount];
        Vector3f[] bindWorldPos = new Vector3f[boneCount];
        computeBindWorldTransforms(bones, rootRot, bindWorldPos, bindWorldRot);

        // Derive character frame (Up = +Y, Left, Forward = Left x Up)
        Vector3f axisUp = new Vector3f(0.0f, 1.0f, 0.0f);
        Vector3f axisLeft = deriveLeftAxis(rig, bindWorldPos, rootRot);
        Vector3f axisForward = new Vector3f(axisLeft).cross(axisUp).normalize();

        float legLength = deriveLegLength(model, rig, bindWorldPos);
        String poseMode = normalizePoseMode(input.config().poseMode());

        // Accumulate character-space rotation deltas per bone slot (null = no change)
        Quaternionf[] charDeltas = new Quaternionf[boneCount];

        switch (poseMode) {
            case "T_POSE" -> applyTPose(rig, bindWorldPos, axisLeft, axisUp, axisForward, charDeltas);
            case "A_POSE" -> applyAPose(model, rig, input, bindWorldPos, axisLeft, axisUp, axisForward, charDeltas);
            case "SIT" -> applySitPose(rig, input, bindWorldPos, axisLeft, axisUp, axisForward, legLength, bindWorldRot, rootRot, bones, localPositions, charDeltas);
            case "WAVE" -> applyWavePose(rig, input, bindWorldPos, axisLeft, axisUp, axisForward, charDeltas);
            case "IDLE" -> applyIdlePose(rig, input, bindWorldPos, axisLeft, axisUp, axisForward, charDeltas);
            default -> applyAutoPose(model, rig, input, effectiveWeights, bindWorldPos, axisLeft, axisUp, axisForward, legLength, bindWorldRot, rootRot, bones, localPositions, charDeltas);
        }

        // Convert character-space deltas to bone-local deltas top-down using animated parent world rotations
        Quaternionf[] animWorldRot = new Quaternionf[boneCount];
        byte[] animState = new byte[boneCount];
        for (int i = 0; i < boneCount; i++) {
            if (animState[i] == 0) {
                resolveAnimatedWorldRot(i, bones, rootRot, localRotations, charDeltas, animWorldRot, animState);
            }
        }
    }

    private static void resolveAnimatedWorldRot(
            int idx,
            List<SourceBone> bones,
            Quaternionf rootRot,
            Quaternionf[] localRotations,
            Quaternionf[] charDeltas,
            Quaternionf[] animWorldRot,
            byte[] animState
    ) {
        animState[idx] = 1;
        int parentIdx = bones.get(idx).parentIndex();
        Quaternionf parentAnimRot;
        if (parentIdx >= 0 && parentIdx < bones.size() && parentIdx != idx && animState[parentIdx] != 1) {
            if (animState[parentIdx] == 0) {
                resolveAnimatedWorldRot(parentIdx, bones, rootRot, localRotations, charDeltas, animWorldRot, animState);
            }
            parentAnimRot = animWorldRot[parentIdx];
        } else {
            parentAnimRot = rootRot;
        }

        Quaternionf delta = charDeltas[idx];
        if (delta != null) {
            Quaternionf parentWorldInv = new Quaternionf(parentAnimRot).conjugate();
            Quaternionf localDelta = new Quaternionf(parentWorldInv).mul(delta).mul(parentAnimRot);
            localRotations[idx].premul(localDelta).normalize();
        }
        animWorldRot[idx] = new Quaternionf(parentAnimRot).mul(localRotations[idx]).normalize();
        animState[idx] = 2;
    }

    private static void applyTPose(
            MappedSkeleton rig,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        setArmElevation(rig, bindWorldPos, axisLeft, axisUp, axisForward, 0.0f, charDeltas);
        // Relax forearms slightly straight
        setCharRotation(rig, ValveBipedBone.L_FOREARM, new Quaternionf(), charDeltas);
        setCharRotation(rig, ValveBipedBone.R_FOREARM, new Quaternionf(), charDeltas);
    }

    private static void applyAPose(
            LoadedSourceModel model,
            MappedSkeleton rig,
            EntityAnimInput input,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        float targetElev = (float) (-Math.PI / 4.0); // 45 degrees down from horizontal
        setArmElevation(rig, bindWorldPos, axisLeft, axisUp, axisForward, targetElev, charDeltas);
        if (input.holdingRightItem()) {
            applyFingerGripCurl(model, true, 1.0f, axisLeft, axisForward, charDeltas);
        }
        if (input.holdingLeftItem()) {
            applyFingerGripCurl(model, false, 1.0f, axisLeft, axisForward, charDeltas);
        }
    }

    private static void applyIdlePose(
            MappedSkeleton rig,
            EntityAnimInput input,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        applyNaturalArmRest(rig, bindWorldPos, axisLeft, axisUp, axisForward, REST_ARM_ELEV_RAD, true, true, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, -0.18f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.18f, charDeltas);

        float sway = (float) Math.sin(input.ageSeconds() * 1.8f) * 0.03f;
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, sway, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, -sway, charDeltas);

        applyBreathing(rig, input.ageSeconds(), 1.0f, axisLeft, axisForward, charDeltas);
        applyHeadNeckLook(rig, input.headYawDeg(), input.headPitchDeg(), axisLeft, axisUp, charDeltas);
    }

    private static void applyWavePose(
            MappedSkeleton rig,
            EntityAnimInput input,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        // Lower left arm to natural rest; raise right arm overhead relative to its bind elevation
        applyNaturalArmRest(rig, bindWorldPos, axisLeft, axisUp, axisForward, REST_ARM_ELEV_RAD, true, false, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, -0.18f, charDeltas);

        applyBreathing(rig, input.ageSeconds(), 1.0f, axisLeft, axisForward, charDeltas);
        applyHeadNeckLook(rig, input.headYawDeg(), input.headPitchDeg(), axisLeft, axisUp, charDeltas);

        float bindElevR = measureArmElevation(rig, bindWorldPos, ValveBipedBone.R_UPPERARM, ValveBipedBone.R_FOREARM, axisLeft, axisUp);
        float raiseR = (float) Math.toRadians(55.0) - bindElevR;
        float clavRaise = rig.has(ValveBipedBone.R_CLAVICLE) ? Math.min(0.28f, Math.max(0.0f, raiseR * 0.22f)) : 0.0f;

        float t = input.ageSeconds();
        float waveOsc = (float) Math.sin(t * 6.5f) * 0.35f;
        addAxisRotation(rig, ValveBipedBone.R_CLAVICLE, axisForward, -clavRaise, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -(raiseR - clavRaise), charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, -0.25f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.85f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisForward, -0.30f + waveOsc, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_HAND, axisForward, waveOsc * 0.45f, charDeltas);
    }

    private static void applySitPose(
            MappedSkeleton rig,
            EntityAnimInput input,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            float legLength,
            Quaternionf[] bindWorldRot,
            Quaternionf rootRot,
            List<SourceBone> bones,
            Vector3f[] localPositions,
            Quaternionf[] charDeltas
    ) {
        applyNaturalArmRest(rig, bindWorldPos, axisLeft, axisUp, axisForward, REST_ARM_ELEV_RAD, true, true, charDeltas);
        applyBreathing(rig, input.ageSeconds(), 0.8f, axisLeft, axisForward, charDeltas);
        applyHeadNeckLook(rig, input.headYawDeg(), input.headPitchDeg(), axisLeft, axisUp, charDeltas);

        // Drop pelvis for seated height
        shiftPelvisWorld(rig, new Vector3f(axisUp).mul(-0.30f * legLength), bindWorldRot, rootRot, bones, localPositions);

        // Bend hips forward (~80 deg) and knees downward (~80 deg)
        float hipPitch = -1.38f;
        float kneePitch = 1.38f;
        addAxisRotation(rig, ValveBipedBone.L_THIGH, axisLeft, hipPitch, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_THIGH, axisUp, 0.14f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_THIGH, axisLeft, hipPitch, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_THIGH, axisUp, -0.14f, charDeltas);

        addAxisRotation(rig, ValveBipedBone.L_CALF, axisLeft, kneePitch, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_CALF, axisLeft, kneePitch, charDeltas);

        // Relaxed arms resting forward toward lap
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, -0.35f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, -0.45f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, -0.35f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.45f, charDeltas);
    }

    private static void applyAutoPose(
            LoadedSourceModel model,
            MappedSkeleton rig,
            EntityAnimInput input,
            ProceduralBlendWeights weights,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            float legLength,
            Quaternionf[] bindWorldRot,
            Quaternionf rootRot,
            List<SourceBone> bones,
            Vector3f[] localPositions,
            Quaternionf[] charDeltas
    ) {
        if (input.passenger()) {
            applySitPose(rig, input, bindWorldPos, axisLeft, axisUp, axisForward, legLength, bindWorldRot, rootRot, bones, localPositions, charDeltas);
            applyHeldItemAndAttack(model, rig, input, weights, axisLeft, axisUp, axisForward, charDeltas);
            return;
        }

        if (input.fallFlying()) {
            applyElytraPose(rig, input, bindWorldPos, axisLeft, axisUp, axisForward, charDeltas);
            applyHeldItemAndAttack(model, rig, input, weights, axisLeft, axisUp, axisForward, charDeltas);
            return;
        }

        if (input.swimming()) {
            applySwimPose(rig, input, bindWorldPos, axisLeft, axisUp, axisForward, charDeltas);
            applyHeldItemAndAttack(model, rig, input, weights, axisLeft, axisUp, axisForward, charDeltas);
            return;
        }

        applyNaturalArmRest(rig, bindWorldPos, axisLeft, axisUp, axisForward, REST_ARM_ELEV_RAD, true, true, charDeltas);

        float airborne = clamp(weights.airborneWeight(), 0.0f, 1.0f);
        float crouch = clamp(weights.crouchWeight(), 0.0f, 1.0f);
        float sprint = clamp(weights.sprintWeight(), 0.0f, 1.0f);
        float rawSwing = clamp(weights.walkAmount(), 0.0f, 1.5f);
        float swingAmt = rawSwing * (1.0f - 0.65f * airborne);
        float phase = input.limbSwing() * 0.6662f;

        // 1. Subtle idle breathing (attenuated slightly when moving fast)
        float breathStrength = Math.max(0.25f, 1.0f - swingAmt * 0.6f);
        applyBreathing(rig, input.ageSeconds(), breathStrength, axisLeft, axisForward, charDeltas);

        float idleFactor = 1.0f - clamp(swingAmt, 0.0f, 1.0f);
        float idleSway = idleFactor * (float) Math.sin(input.ageSeconds() * 1.8f) * 0.03f;

        // 2. Walk / sprint locomotion vs relaxed standing
        if (swingAmt > 1e-4f) {
            float sprintBoost = 1.0f + 0.25f * sprint;
            float strideAngle = 0.72f * swingAmt * sprintBoost;
            float leftLegSwing = (float) Math.cos(phase) * strideAngle;
            float rightLegSwing = (float) Math.cos(phase + (float) Math.PI) * strideAngle;

            // Thighs swing opposite to each other around axisLeft (-angle swings forward)
            addAxisRotation(rig, ValveBipedBone.L_THIGH, axisLeft, -leftLegSwing, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_THIGH, axisLeft, -rightLegSwing, charDeltas);

            // Knees lift during forward swing and never hyperextend forward
            float leftKnee = Math.max(0.0f, (float) -Math.sin(phase) * 0.85f * swingAmt * sprintBoost) + 0.08f * swingAmt;
            float rightKnee = Math.max(0.0f, (float) Math.sin(phase) * 0.85f * swingAmt * sprintBoost) + 0.08f * swingAmt;
            addAxisRotation(rig, ValveBipedBone.L_CALF, axisLeft, leftKnee, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_CALF, axisLeft, rightKnee, charDeltas);

            // Subtle ankle pitch compensation
            addAxisRotation(rig, ValveBipedBone.L_FOOT, axisLeft, -leftKnee * 0.35f, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_FOOT, axisLeft, -rightKnee * 0.35f, charDeltas);

            // Opposing arm swing (C0 continuous into idle sway as swingAmt -> 0)
            float leftArmSwing = -leftLegSwing * 0.78f;
            float rightArmSwing = -rightLegSwing * 0.78f;
            addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, -leftArmSwing + idleSway, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, -rightArmSwing - idleSway, charDeltas);

            // Seamless relaxed-to-active elbow bend (exact C0 continuity at swingAmt -> 0)
            float baseElbow = -0.18f - (0.16f + 0.29f * sprint) * swingAmt;
            addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, baseElbow - Math.max(0.0f, leftArmSwing) * 0.48f, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, baseElbow - Math.max(0.0f, rightArmSwing) * 0.48f, charDeltas);

            // Pelvis bounce peaking at mid-stance and counter-twist
            float bob = Math.abs((float) Math.sin(phase)) * 0.035f * legLength * swingAmt;
            shiftPelvisWorld(rig, new Vector3f(axisUp).mul(bob), bindWorldRot, rootRot, bones, localPositions);

            float twist = (float) Math.sin(phase) * 0.09f * swingAmt;
            addAxisRotation(rig, ValveBipedBone.PELVIS, axisUp, twist, charDeltas);
            addAxisRotation(rig, ValveBipedBone.SPINE, axisUp, -twist * 0.6f, charDeltas);
            addAxisRotation(rig, ValveBipedBone.SPINE2, axisUp, -twist * 0.6f, charDeltas);

            // Forward lean when walking/sprinting
            float forwardLean = (0.07f + 0.15f * sprint) * swingAmt;
            addAxisRotation(rig, ValveBipedBone.SPINE, axisLeft, forwardLean * 0.5f, charDeltas);
            addAxisRotation(rig, ValveBipedBone.SPINE1, axisLeft, forwardLean * 0.5f, charDeltas);
        } else {
            addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, idleSway, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, -idleSway, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, -0.18f, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.18f, charDeltas);
        }

        // 3. Crouch / sneak — lower pelvis by the exact vertical shortening of the bent legs so feet stay planted
        if (crouch > 1e-4f) {
            float thighBend = 0.62f * crouch;
            float kneeBend = 1.12f * crouch;
            float calfTilt = kneeBend - thighBend; // 0.50f * crouch
            float crouchDrop = computeCrouchPelvisDrop(rig, bindWorldPos, axisLeft, legLength, thighBend, calfTilt);

            shiftPelvisWorld(rig, new Vector3f(axisUp).mul(-crouchDrop), bindWorldRot, rootRot, bones, localPositions);
            addAxisRotation(rig, ValveBipedBone.SPINE, axisLeft, 0.22f * crouch, charDeltas);
            addAxisRotation(rig, ValveBipedBone.SPINE1, axisLeft, 0.22f * crouch, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_THIGH, axisLeft, -thighBend, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_THIGH, axisLeft, -thighBend, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_CALF, axisLeft, kneeBend, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_CALF, axisLeft, kneeBend, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_FOOT, axisLeft, -calfTilt, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_FOOT, axisLeft, -calfTilt, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, 0.12f * crouch, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, 0.12f * crouch, charDeltas);
        }

        // 4. Jump / fall airborne pose
        if (airborne > 1e-4f) {
            addAxisRotation(rig, ValveBipedBone.L_THIGH, axisLeft, -0.42f * airborne, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_THIGH, axisLeft, -0.18f * airborne, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_CALF, axisLeft, 0.65f * airborne, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_CALF, axisLeft, 0.35f * airborne, charDeltas);

            // Raise arms outward slightly for airborne balance
            addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisForward, 0.38f * airborne, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -0.38f * airborne, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, -0.35f * airborne, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.35f * airborne, charDeltas);
        }

        // 5. Head & neck look tracking
        applyHeadNeckLook(rig, input.headYawDeg(), input.headPitchDeg(), axisLeft, axisUp, charDeltas);

        // 6. Held items and attack swing
        applyHeldItemAndAttack(model, rig, input, weights, axisLeft, axisUp, axisForward, charDeltas);
    }

    private static void applySwimPose(
            MappedSkeleton rig,
            EntityAnimInput input,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        applyNaturalArmRest(rig, bindWorldPos, axisLeft, axisUp, axisForward, REST_ARM_ELEV_RAD, true, true, charDeltas);

        // Horizontal pitch forward
        addAxisRotation(rig, ValveBipedBone.PELVIS, axisLeft, 1.32f, charDeltas);

        // Head tilts back to look forward while horizontal
        float headYawRad = clamp((float) Math.toRadians(-input.headYawDeg()), -MAX_HEAD_YAW_RAD, MAX_HEAD_YAW_RAD);
        float headPitchRad = clamp((float) Math.toRadians(input.headPitchDeg()), -MAX_HEAD_PITCH_RAD, MAX_HEAD_PITCH_RAD);
        addAxisRotation(rig, ValveBipedBone.NECK, axisLeft, -0.45f + headPitchRad * 0.3f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.HEAD, axisLeft, -0.55f + headPitchRad * 0.7f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.HEAD, axisUp, headYawRad * 0.7f, charDeltas);

        // Swimming arm stroke cycle
        float stroke = input.ageSeconds() * 5.0f + input.limbSwing() * 0.6f;
        float leftArmPitch = -1.6f + (float) Math.sin(stroke) * 0.75f;
        float rightArmPitch = -1.6f + (float) Math.sin(stroke + Math.PI) * 0.75f;
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, leftArmPitch, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, rightArmPitch, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisForward, 0.35f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -0.35f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, -0.40f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.40f, charDeltas);

        // Flutter kick legs
        float kick = (float) Math.sin(stroke * 1.4f) * 0.35f;
        addAxisRotation(rig, ValveBipedBone.L_THIGH, axisLeft, kick, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_THIGH, axisLeft, -kick, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_CALF, axisLeft, Math.max(0.05f, kick * 0.5f + 0.15f), charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_CALF, axisLeft, Math.max(0.05f, -kick * 0.5f + 0.15f), charDeltas);
    }

    private static void applyElytraPose(
            MappedSkeleton rig,
            EntityAnimInput input,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        applyNaturalArmRest(rig, bindWorldPos, axisLeft, axisUp, axisForward, REST_ARM_ELEV_RAD, true, true, charDeltas);

        // Horizontal aerodynamic glide
        addAxisRotation(rig, ValveBipedBone.PELVIS, axisLeft, 1.42f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.NECK, axisLeft, -0.45f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.HEAD, axisLeft, -0.55f, charDeltas);

        float headYawRad = clamp((float) Math.toRadians(-input.headYawDeg()), -MAX_HEAD_YAW_RAD, MAX_HEAD_YAW_RAD);
        addAxisRotation(rig, ValveBipedBone.HEAD, axisUp, headYawRad * 0.6f, charDeltas);

        // Arms swept outward and back like glider wings
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisForward, 0.55f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -0.55f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, 0.35f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, 0.35f, charDeltas);

        // Legs straight and slightly together
        addAxisRotation(rig, ValveBipedBone.L_THIGH, axisLeft, 0.12f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_THIGH, axisLeft, 0.12f, charDeltas);
    }

    private static void applyBreathing(
            MappedSkeleton rig,
            float ageSeconds,
            float strength,
            Vector3f axisLeft,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        float safeAge = Float.isFinite(ageSeconds) ? ageSeconds : 0.0f;
        float breath = (float) Math.sin(safeAge * 2.2f) * 0.028f * strength;
        addAxisRotation(rig, ValveBipedBone.SPINE, axisLeft, breath * 0.5f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.SPINE2, axisLeft, -breath, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_CLAVICLE, axisForward, breath * 0.8f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_CLAVICLE, axisForward, -breath * 0.8f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisForward, breath * 0.6f, charDeltas);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -breath * 0.6f, charDeltas);
    }

    private static void applyHeadNeckLook(
            MappedSkeleton rig,
            float headYawDeg,
            float headPitchDeg,
            Vector3f axisLeft,
            Vector3f axisUp,
            Quaternionf[] charDeltas
    ) {
        float yawRad = clamp((float) Math.toRadians(-headYawDeg), -MAX_HEAD_YAW_RAD, MAX_HEAD_YAW_RAD);
        float pitchRad = clamp((float) Math.toRadians(headPitchDeg), -MAX_HEAD_PITCH_RAD, MAX_HEAD_PITCH_RAD);

        boolean hasNeck = rig.has(ValveBipedBone.NECK);
        if (hasNeck) {
            float neckYaw = yawRad * 0.35f;
            float neckPitch = pitchRad * 0.35f;
            addAxisRotation(rig, ValveBipedBone.NECK, axisLeft, neckPitch, charDeltas);
            addAxisRotation(rig, ValveBipedBone.NECK, axisUp, neckYaw, charDeltas);

            // Pitch head around the neck's yawed left axis before applying head yaw so combined
            // neck+head rotations compose as R_yaw(yawRad) * R_pitch(pitchRad) with zero roll.
            Vector3f neckYawLeft = new Quaternionf()
                    .fromAxisAngleRad(axisUp, neckYaw)
                    .transform(new Vector3f(axisLeft));
            addAxisRotation(rig, ValveBipedBone.HEAD, neckYawLeft, pitchRad * 0.65f, charDeltas);
            addAxisRotation(rig, ValveBipedBone.HEAD, axisUp, yawRad * 0.65f, charDeltas);
        } else {
            addAxisRotation(rig, ValveBipedBone.HEAD, axisLeft, pitchRad, charDeltas);
            addAxisRotation(rig, ValveBipedBone.HEAD, axisUp, yawRad, charDeltas);
        }
    }

    private static void applyHeldItemAndAttack(
            LoadedSourceModel model,
            MappedSkeleton rig,
            EntityAnimInput input,
            ProceduralBlendWeights weights,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        float holdR = clamp(weights.holdRightWeight(), 0.0f, 1.0f);
        if (holdR > 1e-4f) {
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, -0.50f * holdR, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.35f * holdR, charDeltas);
            applyFingerGripCurl(model, true, holdR, axisLeft, axisForward, charDeltas);
        }
        float holdL = clamp(weights.holdLeftWeight(), 0.0f, 1.0f);
        if (holdL > 1e-4f) {
            addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisLeft, -0.50f * holdL, charDeltas);
            addAxisRotation(rig, ValveBipedBone.L_FOREARM, axisLeft, -0.35f * holdL, charDeltas);
            applyFingerGripCurl(model, false, holdL, axisLeft, axisForward, charDeltas);
        }

        float attack = clamp(input.attackAnim(), 0.0f, 1.0f);
        if (attack > 1e-4f) {
            float swingSin = (float) Math.sin(attack * Math.PI);
            float swingPhase = (float) Math.sin((1.0f - (1.0f - attack) * (1.0f - attack)) * Math.PI);
            // Right arm punches/swings forward and across torso
            addAxisRotation(rig, ValveBipedBone.SPINE2, axisUp, swingSin * 0.25f, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisLeft, -1.35f * swingPhase, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisUp, 0.35f * swingSin, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -0.25f * swingSin, charDeltas);
            addAxisRotation(rig, ValveBipedBone.R_FOREARM, axisLeft, -0.45f * swingSin, charDeltas);
        }
    }

    private static void applyFingerGripCurl(
            LoadedSourceModel model,
            boolean rightHand,
            float holdWeight,
            Vector3f axisLeft,
            Vector3f axisForward,
            Quaternionf[] charDeltas
    ) {
        if (holdWeight <= 1.0e-4f) {
            return;
        }
        BitSet fingerBones = SourceHandAttachmentResolver.collectFingerBoneIndices(model, rightHand);
        if (fingerBones.isEmpty()) {
            return;
        }
        List<SourceBone> bones = model.bones();
        float sideSign = rightHand ? 1.0f : -1.0f;
        for (int idx = fingerBones.nextSetBit(0); idx >= 0; idx = fingerBones.nextSetBit(idx + 1)) {
            if (idx >= charDeltas.length) {
                continue;
            }
            String lower = bones.get(idx).name().toLowerCase(Locale.ROOT);
            boolean isThumb = lower.contains("thumb") || lower.contains("finger0");
            boolean isBase = lower.endsWith("0") || lower.endsWith("1") || lower.contains("proximal");
            float curlAngle = (isThumb ? 0.24f : (isBase ? 0.48f : 0.42f)) * holdWeight;

            Quaternionf delta = charDeltas[idx];
            if (delta == null) {
                delta = new Quaternionf();
                charDeltas[idx] = delta;
            }
            delta.premul(new Quaternionf().fromAxisAngleRad(axisForward, sideSign * curlAngle));
            delta.premul(new Quaternionf().fromAxisAngleRad(axisLeft, -0.25f * curlAngle));
        }
    }

    private static void applyNaturalArmRest(
            MappedSkeleton rig,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            float targetElevRad,
            boolean applyLeft,
            boolean applyRight,
            Quaternionf[] charDeltas
    ) {
        if (applyLeft) {
            float bindElevL = measureArmElevation(rig, bindWorldPos, ValveBipedBone.L_UPPERARM, ValveBipedBone.L_FOREARM, axisLeft, axisUp);
            float deltaL = Math.min(0.0f, targetElevRad - bindElevL);
            if (deltaL < -1e-5f) {
                if (rig.has(ValveBipedBone.L_CLAVICLE)) {
                    float clavDelta = Math.max(-0.16f, deltaL * 0.14f);
                    addAxisRotation(rig, ValveBipedBone.L_CLAVICLE, axisForward, clavDelta, charDeltas);
                    addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisForward, deltaL - clavDelta, charDeltas);
                } else {
                    addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisForward, deltaL, charDeltas);
                }
            }
        }
        if (applyRight) {
            float bindElevR = measureArmElevation(rig, bindWorldPos, ValveBipedBone.R_UPPERARM, ValveBipedBone.R_FOREARM, axisLeft, axisUp);
            float deltaR = Math.min(0.0f, targetElevRad - bindElevR);
            if (deltaR < -1e-5f) {
                if (rig.has(ValveBipedBone.R_CLAVICLE)) {
                    float clavDelta = Math.max(-0.16f, deltaR * 0.14f);
                    addAxisRotation(rig, ValveBipedBone.R_CLAVICLE, axisForward, -clavDelta, charDeltas);
                    addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -(deltaR - clavDelta), charDeltas);
                } else {
                    addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -deltaR, charDeltas);
                }
            }
        }
    }

    private static float measureArmElevation(
            MappedSkeleton rig,
            Vector3f[] bindWorldPos,
            ValveBipedBone upperSlot,
            ValveBipedBone foreSlot,
            Vector3f axisLeft,
            Vector3f axisUp
    ) {
        int upperIdx = rig.indexOf(upperSlot);
        int foreIdx = rig.indexOf(foreSlot);
        if (upperIdx >= 0 && foreIdx >= 0) {
            Vector3f v = new Vector3f(bindWorldPos[foreIdx]).sub(bindWorldPos[upperIdx]);
            if (v.lengthSquared() > 1e-6f) {
                float horiz = Math.max(1e-4f, Math.abs(v.dot(axisLeft)));
                float vert = v.dot(axisUp);
                return (float) Math.atan2(vert, horiz);
            }
        }
        return -0.75f; // Typical ValveBiped A-pose ~43 deg down
    }

    private static void setArmElevation(
            MappedSkeleton rig,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            Vector3f axisUp,
            Vector3f axisForward,
            float targetElevRad,
            Quaternionf[] charDeltas
    ) {
        float bindElevL = measureArmElevation(rig, bindWorldPos, ValveBipedBone.L_UPPERARM, ValveBipedBone.L_FOREARM, axisLeft, axisUp);
        addAxisRotation(rig, ValveBipedBone.L_UPPERARM, axisForward, targetElevRad - bindElevL, charDeltas);

        float bindElevR = measureArmElevation(rig, bindWorldPos, ValveBipedBone.R_UPPERARM, ValveBipedBone.R_FOREARM, axisLeft, axisUp);
        addAxisRotation(rig, ValveBipedBone.R_UPPERARM, axisForward, -(targetElevRad - bindElevR), charDeltas);
    }

    private static void computeBindWorldTransforms(
            List<SourceBone> bones,
            Quaternionf rootRot,
            Vector3f[] outPos,
            Quaternionf[] outRot
    ) {
        int n = bones.size();
        byte[] state = new byte[n];
        for (int i = 0; i < n; i++) {
            if (state[i] == 0) {
                resolveBindTransform(i, bones, rootRot, outPos, outRot, state);
            }
        }
    }

    private static void resolveBindTransform(
            int idx,
            List<SourceBone> bones,
            Quaternionf rootRot,
            Vector3f[] outPos,
            Quaternionf[] outRot,
            byte[] state
    ) {
        state[idx] = 1;
        SourceBone bone = bones.get(idx);
        int parent = bone.parentIndex();
        Quaternionf localRot = new Quaternionf(bone.restQuat()).normalize();

        if (parent >= 0 && parent < bones.size() && parent != idx && state[parent] != 1) {
            if (state[parent] == 0) {
                resolveBindTransform(parent, bones, rootRot, outPos, outRot, state);
            }
            outPos[idx] = outRot[parent].transform(new Vector3f(bone.restPos())).add(outPos[parent]);
            outRot[idx] = new Quaternionf(outRot[parent]).mul(localRot).normalize();
        } else {
            outPos[idx] = rootRot.transform(new Vector3f(bone.restPos()));
            outRot[idx] = new Quaternionf(rootRot).mul(localRot).normalize();
        }
        state[idx] = 2;
    }

    private static Vector3f deriveLeftAxis(MappedSkeleton rig, Vector3f[] bindWorldPos, Quaternionf rootRot) {
        Vector3f candidate = tryHorizAxis(rig, ValveBipedBone.L_THIGH, ValveBipedBone.R_THIGH, bindWorldPos);
        if (candidate != null) {
            return candidate;
        }
        candidate = tryHorizAxis(rig, ValveBipedBone.L_UPPERARM, ValveBipedBone.R_UPPERARM, bindWorldPos);
        if (candidate != null) {
            return candidate;
        }
        // Fallback: Source +Y (character left) transformed by rootRot
        Vector3f fallback = rootRot.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        fallback.y = 0.0f;
        if (fallback.lengthSquared() > 1e-6f) {
            return fallback.normalize();
        }
        return new Vector3f(1.0f, 0.0f, 0.0f);
    }

    private static Vector3f tryHorizAxis(
            MappedSkeleton rig,
            ValveBipedBone leftSlot,
            ValveBipedBone rightSlot,
            Vector3f[] bindWorldPos
    ) {
        int lIdx = rig.indexOf(leftSlot);
        int rIdx = rig.indexOf(rightSlot);
        if (lIdx < 0 || rIdx < 0) {
            return null;
        }
        Vector3f diff = new Vector3f(bindWorldPos[lIdx]).sub(bindWorldPos[rIdx]);
        diff.y = 0.0f;
        if (diff.lengthSquared() < 1e-6f) {
            return null;
        }
        return diff.normalize();
    }

    private static float deriveLegLength(LoadedSourceModel model, MappedSkeleton rig, Vector3f[] bindWorldPos) {
        int pelvis = rig.indexOf(ValveBipedBone.PELVIS);
        int lFoot = rig.indexOf(ValveBipedBone.L_FOOT);
        int rFoot = rig.indexOf(ValveBipedBone.R_FOOT);
        if (pelvis >= 0 && (lFoot >= 0 || rFoot >= 0)) {
            float footY = Float.POSITIVE_INFINITY;
            if (lFoot >= 0) {
                footY = Math.min(footY, bindWorldPos[lFoot].y);
            }
            if (rFoot >= 0) {
                footY = Math.min(footY, bindWorldPos[rFoot].y);
            }
            float span = bindWorldPos[pelvis].y - footY;
            if (span > 0.05f) {
                return span;
            }
        }
        // Fallback: use hull height scaled to Source units
        float hullHeight = model.hullMax().y - model.hullMin().y;
        float recScale = model.recommendedScale();
        if (hullHeight > 0.1f && recScale > 1e-4f) {
            return (hullHeight / recScale) * 0.5f;
        }
        return 36.0f;
    }

    private static float computeCrouchPelvisDrop(
            MappedSkeleton rig,
            Vector3f[] bindWorldPos,
            Vector3f axisLeft,
            float legLength,
            float thighBendRad,
            float calfTiltRad
    ) {
        Quaternionf thighRot = new Quaternionf().fromAxisAngleRad(axisLeft, -thighBendRad);
        Quaternionf calfRot = new Quaternionf().fromAxisAngleRad(axisLeft, calfTiltRad);

        float leftDrop = computeExactLegCrouchDrop(
                rig.indexOf(ValveBipedBone.L_THIGH),
                rig.indexOf(ValveBipedBone.L_CALF),
                rig.indexOf(ValveBipedBone.L_FOOT),
                bindWorldPos,
                thighRot,
                calfRot
        );
        float rightDrop = computeExactLegCrouchDrop(
                rig.indexOf(ValveBipedBone.R_THIGH),
                rig.indexOf(ValveBipedBone.R_CALF),
                rig.indexOf(ValveBipedBone.R_FOOT),
                bindWorldPos,
                thighRot,
                calfRot
        );

        boolean hasLeft = Float.isFinite(leftDrop);
        boolean hasRight = Float.isFinite(rightDrop);
        if (hasLeft && hasRight) {
            return Math.min(leftDrop, rightDrop);
        }
        if (hasLeft) {
            return leftDrop;
        }
        if (hasRight) {
            return rightDrop;
        }

        // Fallback when the thigh/calf/foot bone chain is incomplete
        float halfLeg = legLength * 0.5f;
        return Math.max(0.0f, halfLeg * (1.0f - (float) Math.cos(thighBendRad))
                + halfLeg * (1.0f - (float) Math.cos(calfTiltRad)));
    }

    private static float computeExactLegCrouchDrop(
            int thighIdx,
            int calfIdx,
            int footIdx,
            Vector3f[] bindWorldPos,
            Quaternionf thighRot,
            Quaternionf calfRot
    ) {
        if (thighIdx < 0 || calfIdx < 0 || footIdx < 0) {
            return Float.NaN;
        }
        Vector3f thighVec = new Vector3f(bindWorldPos[calfIdx]).sub(bindWorldPos[thighIdx]);
        Vector3f calfVec = new Vector3f(bindWorldPos[footIdx]).sub(bindWorldPos[calfIdx]);
        float bindSpanY = thighVec.y + calfVec.y;
        if (bindSpanY >= -0.05f) {
            return Float.NaN;
        }
        Vector3f bentThigh = thighRot.transform(new Vector3f(thighVec));
        Vector3f bentCalf = calfRot.transform(new Vector3f(calfVec));
        float bentSpanY = bentThigh.y + bentCalf.y;
        return bentSpanY - bindSpanY;
    }

    private static void shiftPelvisWorld(
            MappedSkeleton rig,
            Vector3f worldOffset,
            Quaternionf[] bindWorldRot,
            Quaternionf rootRot,
            List<SourceBone> bones,
            Vector3f[] localPositions
    ) {
        int pelvisIdx = rig.indexOf(ValveBipedBone.PELVIS);
        if (pelvisIdx < 0 || pelvisIdx >= localPositions.length) {
            return;
        }
        int parentIdx = bones.get(pelvisIdx).parentIndex();
        Quaternionf parentRot = (parentIdx >= 0 && parentIdx < bones.size()) ? bindWorldRot[parentIdx] : rootRot;
        Vector3f localOffset = new Quaternionf(parentRot).conjugate().transform(new Vector3f(worldOffset));
        localPositions[pelvisIdx].add(localOffset);
    }

    private static void setCharRotation(
            MappedSkeleton rig,
            ValveBipedBone slot,
            Quaternionf rotation,
            Quaternionf[] charDeltas
    ) {
        int idx = rig.indexOf(slot);
        if (idx >= 0 && idx < charDeltas.length) {
            charDeltas[idx] = new Quaternionf(rotation);
        }
    }

    private static void addAxisRotation(
            MappedSkeleton rig,
            ValveBipedBone slot,
            Vector3f axis,
            float angleRad,
            Quaternionf[] charDeltas
    ) {
        if (Math.abs(angleRad) < 1e-6f || !Float.isFinite(angleRad)) {
            return;
        }
        int idx = rig.indexOf(slot);
        if (idx < 0 || idx >= charDeltas.length) {
            return;
        }
        Quaternionf delta = charDeltas[idx];
        if (delta == null) {
            delta = new Quaternionf();
            charDeltas[idx] = delta;
        }
        delta.premul(new Quaternionf().fromAxisAngleRad(axis, angleRad));
    }

    private static String normalizePoseMode(String poseMode) {
        if (poseMode == null || poseMode.isBlank()) {
            return "AUTO";
        }
        return poseMode.trim().toUpperCase(Locale.ROOT);
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
