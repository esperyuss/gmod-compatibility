package com.gmodmodels.source.model;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Bind-pose Source-space planar projection planes derived from a Source Engine {@code mstudioeyeball_t}
 * entry for computing dynamic iris UVs in {@code Eyes} and {@code EyeRefract} shaders.
 *
 * <p>For any bind-pose vertex {@code p = (x, y, z, 1)}:
 * <ul>
 *   <li>{@code irisU = dot(p, projU)}</li>
 *   <li>{@code irisV = dot(p, projV)}</li>
 *   <li>{@code irisFront = dot(p, projFwd)} (positive on the front hemisphere of the eyeball)</li>
 * </ul>
 *
 * <p>Because eyeball vertices are rigidly skinned to the eyeball's owning bone (typically the head),
 * evaluating the dot product in bind-pose space (after facial flex morphs, before skeletal skinning)
 * is invariant under rigid bone animations.
 */
public record SourceEyeballProjection(
        Vector4f projU,
        Vector4f projV,
        Vector4f projFwd
) {
    public SourceEyeballProjection {
        projU = projU != null ? new Vector4f(projU) : new Vector4f(0.0f, 0.0f, 0.0f, 0.5f);
        projV = projV != null ? new Vector4f(projV) : new Vector4f(0.0f, 0.0f, 0.0f, 0.5f);
        projFwd = projFwd != null ? new Vector4f(projFwd) : new Vector4f(0.0f, 0.0f, 0.0f, 1.0f);
    }

    public float projectU(float x, float y, float z) {
        return projU.x * x + projU.y * y + projU.z * z + projU.w;
    }

    public float projectV(float x, float y, float z) {
        return projV.x * x + projV.y * y + projV.z * z + projV.w;
    }

    public float projectForward(float x, float y, float z) {
        return projFwd.x * x + projFwd.y * y + projFwd.z * z + projFwd.w;
    }

    /**
     * Builds bind-pose Source-space iris projection planes from bone-local {@code mstudioeyeball_t} data.
     *
     * @param boneToModel      Transform from the eyeball's owning bone space to Source bind-pose model space.
     * @param boneLocalOrigin  Eyeball center in bone-local space ({@code mstudioeyeball_t.org}).
     * @param zOffset          Eyeball convergence bias ({@code mstudioeyeball_t.zoffset}, {@code tan(angle)}).
     * @param boneLocalUp      Eyeball up axis in bone-local space ({@code mstudioeyeball_t.up}).
     * @param boneLocalForward Eyeball forward gaze axis in bone-local space ({@code mstudioeyeball_t.forward}).
     * @param irisScale        Inverse iris diameter ({@code mstudioeyeball_t.iris_scale}).
     * @param bindPositions    Optional bind-pose vertex positions ({@code 3*N}) used to validate front hemisphere sign.
     * @return Projection planes, or {@code null} if inputs are degenerate.
     */
    public static @Nullable SourceEyeballProjection fromBoneLocal(
            Matrix4f boneToModel,
            Vector3f boneLocalOrigin,
            float zOffset,
            Vector3f boneLocalUp,
            Vector3f boneLocalForward,
            float irisScale,
            float @Nullable [] bindPositions
    ) {
        if (boneToModel == null
                || boneLocalOrigin == null
                || boneLocalUp == null
                || boneLocalForward == null
                || !Float.isFinite(irisScale)
                || irisScale <= 1.0e-6f) {
            return null;
        }

        Vector3f org = boneToModel.transformPosition(new Vector3f(boneLocalOrigin));
        Vector3f up = boneToModel.transformDirection(new Vector3f(boneLocalUp));
        Vector3f fwd = boneToModel.transformDirection(new Vector3f(boneLocalForward));
        if (!org.isFinite() || !up.isFinite() || !fwd.isFinite()) {
            return null;
        }
        if (up.lengthSquared() <= 1.0e-8f || fwd.lengthSquared() <= 1.0e-8f) {
            return null;
        }
        up.normalize();
        fwd.normalize();

        // Character's right vector: forward x up (outward for right eye with +zoffset, left eye with -zoffset)
        Vector3f charRight = new Vector3f(fwd).cross(up);
        if (charRight.lengthSquared() <= 1.0e-8f) {
            return null;
        }
        charRight.normalize();

        float safeZOffset = Float.isFinite(zOffset) ? zOffset : 0.0f;
        Vector3f eyeFwd = new Vector3f(fwd).fma(safeZOffset, charRight);
        if (eyeFwd.lengthSquared() <= 1.0e-8f) {
            eyeFwd.set(fwd);
        } else {
            eyeFwd.normalize();
        }

        // +U points to the viewer's right (character's left); +V points downward (VTF row 0 = top)
        Vector3f eyeU = new Vector3f(up).cross(eyeFwd);
        if (eyeU.lengthSquared() <= 1.0e-8f) {
            return null;
        }
        eyeU.normalize();
        Vector3f eyeUp = new Vector3f(eyeFwd).cross(eyeU);
        if (eyeUp.lengthSquared() <= 1.0e-8f) {
            return null;
        }
        eyeUp.normalize();
        Vector3f eyeV = new Vector3f(eyeUp).negate();

        Vector3f uAxis = new Vector3f(eyeU).mul(irisScale);
        Vector3f vAxis = new Vector3f(eyeV).mul(irisScale);
        Vector4f projU = new Vector4f(uAxis.x, uAxis.y, uAxis.z, -org.dot(uAxis) + 0.5f);
        Vector4f projV = new Vector4f(vAxis.x, vAxis.y, vAxis.z, -org.dot(vAxis) + 0.5f);

        boolean hasFrontVertex = (bindPositions == null || bindPositions.length < 3);
        if (!hasFrontVertex) {
            for (int i = 0; i + 2 < bindPositions.length; i += 3) {
                float dx = bindPositions[i] - org.x;
                float dy = bindPositions[i + 1] - org.y;
                float dz = bindPositions[i + 2] - org.z;
                if (dx * eyeFwd.x + dy * eyeFwd.y + dz * eyeFwd.z > 1.0e-4f) {
                    hasFrontVertex = true;
                    break;
                }
            }
        }
        Vector4f projFwd = hasFrontVertex
                ? new Vector4f(eyeFwd.x, eyeFwd.y, eyeFwd.z, -org.dot(eyeFwd))
                : new Vector4f(0.0f, 0.0f, 0.0f, 1.0f);

        return new SourceEyeballProjection(projU, projV, projFwd);
    }
}
