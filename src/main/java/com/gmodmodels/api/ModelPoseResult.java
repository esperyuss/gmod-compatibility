package com.gmodmodels.api;

import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.Map;

/**
 * Evaluated skeletal pose and facial flex weights for a single model instance.
 *
 * @param skinningMatrices    Final skinning matrices ({@code worldBoneMatrix * poseToBone}) per bone.
 * @param worldBoneMatrices   Model-space bone transforms per bone.
 * @param resolvedFlexWeights Effective facial flex weights in {@code [0.0, 1.0]} keyed by flex name.
 */
public record ModelPoseResult(
        Matrix4f[] skinningMatrices,
        Matrix4f[] worldBoneMatrices,
        Map<String, Float> resolvedFlexWeights
) {
    private static final Matrix4f[] EMPTY_MATRICES = new Matrix4f[0];

    public ModelPoseResult {
        skinningMatrices = skinningMatrices != null ? skinningMatrices : EMPTY_MATRICES;
        worldBoneMatrices = worldBoneMatrices != null ? worldBoneMatrices : EMPTY_MATRICES;
        resolvedFlexWeights = resolvedFlexWeights != null ? Map.copyOf(resolvedFlexWeights) : Map.of();
    }

    /**
     * Computes the model-space transform matrix for a named attachment point.
     *
     * @return A newly allocated transform matrix ({@code worldBoneMatrix[boneIndex] * attachment.localTransform()}),
     * or {@code null} if the attachment or its target bone is missing.
     */
    public @Nullable Matrix4f getAttachmentMatrix(LoadedSourceModel model, String attachmentName) {
        if (model == null || attachmentName == null || attachmentName.isBlank()) {
            return null;
        }
        SourceAttachment attachment = model.findAttachment(attachmentName);
        if (attachment == null) {
            return null;
        }
        int boneIndex = attachment.boneIndex();
        if (boneIndex < 0 || boneIndex >= worldBoneMatrices.length) {
            return null;
        }
        Matrix4f boneMatrix = worldBoneMatrices[boneIndex];
        if (boneMatrix == null) {
            return null;
        }
        return new Matrix4f(boneMatrix).mul(attachment.localTransform());
    }
}
