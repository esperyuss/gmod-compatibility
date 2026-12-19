package com.gmodmodels.animation;

import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.SourceBone;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

import static com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone.*;

/** Maps the mob pendulums to Source joints without assuming a particular bone-local basis. */
public final class FigureRagdollPose {
    private final ValveBipedMapper.MappedSkeleton rig;
    private final int[] joint;
    private final Matrix4f[] transforms;

    public FigureRagdollPose(List<SourceBone> bones) {
        rig = ValveBipedMapper.mapSkeleton(bones);
        joint = new int[bones.size()];
        transforms = new Matrix4f[bones.size()];
        for (var slot : List.of(HEAD, R_UPPERARM, L_UPPERARM, R_THIGH, L_THIGH)) {
            if (rig.has(slot)) {
                transforms[rig.indexOf(slot)] = new Matrix4f();
            }
        }
        // Parents can appear after children in imported skeletons. Bound traversal for malformed files.
        for (int i = 0; i < bones.size(); i++) {
            joint[i] = -1;
            int parent = i;
            for (int depth = 0; depth < bones.size() && parent >= 0 && parent < bones.size(); depth++) {
                if (transforms[parent] != null) {
                    joint[i] = parent;
                    break;
                }
                parent = bones.get(parent).parentIndex();
            }
        }
    }

    /** Changes only the current frame's evaluated matrices, before either rendering backend uses them. */
    public void apply(ModelPoseResult pose, RagdollLimbPhysics.LimbState limbs, float weight, Vector3f floorNormal) {
        Matrix4f[] world = pose.worldBoneMatrices();
        Matrix4f[] skin = pose.skinningMatrices();
        if (weight <= 0 || world.length != joint.length || skin.length != joint.length) {
            return;
        }
        if (rig.has(HEAD)) {
            int head = rig.indexOf(HEAD);
            pivot(world, head, new Quaternionf().rotationYXZ(-limbs.headYaw, limbs.headPitch, -limbs.headRoll), weight);
        }
        swing(world, rig.indexOf(R_UPPERARM), rig.indexOf(R_FOREARM), limbs.rightArmPitch, limbs.rightArmRoll, weight, floorNormal);
        swing(world, rig.indexOf(L_UPPERARM), rig.indexOf(L_FOREARM), limbs.leftArmPitch, limbs.leftArmRoll, weight, floorNormal);
        swing(world, rig.indexOf(R_THIGH), rig.indexOf(R_CALF), limbs.rightLegPitch, limbs.rightLegRoll, weight, floorNormal);
        swing(world, rig.indexOf(L_THIGH), rig.indexOf(L_CALF), limbs.leftLegPitch, limbs.leftLegRoll, weight, floorNormal);
        for (int i = 0; i < joint.length; i++) {
            if (joint[i] >= 0) {
                Matrix4f delta = transforms[joint[i]];
                world[i].mulLocal(delta);
                skin[i].mulLocal(delta);
            }
        }
    }

    private void swing(Matrix4f[] world, int root, int end, float pitch, float roll, float weight, Vector3f normal) {
        if (root < 0) {
            return;
        }
        Vector3f down = new Vector3f(0, -1, 0);
        Vector3f target = new Vector3f(down).rotateX(pitch).rotateZ(-roll);
        if (normal != null && target.dot(normal) < 0 && Math.abs(normal.y) < 0.8f) {
            // A prone limb should slide along the floor instead of hanging through it.
            target.fma(-target.dot(normal), normal).fma(0.35f, down);
        }
        Vector3f axis = end < 0 ? down : world[end].getTranslation(new Vector3f())
                .sub(world[root].getTranslation(new Vector3f()));
        if (axis.lengthSquared() < 1e-8f || target.lengthSquared() < 1e-8f) {
            transforms[root].identity();
            return;
        }
        pivot(world, root, new Quaternionf().rotationTo(axis, target), weight);
    }

    private void pivot(Matrix4f[] world, int root, Quaternionf rotation, float weight) {
        Vector3f origin = world[root].getTranslation(new Vector3f());
        transforms[root].translation(origin).rotate(new Quaternionf().slerp(rotation, weight))
                .translate(-origin.x, -origin.y, -origin.z);
    }
}
