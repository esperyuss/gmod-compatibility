package com.gmodmodels.source.model;

import org.joml.Matrix4f;

/**
 * Named attachment point bound to a skeleton bone.
 *
 * @param name           Attachment name (e.g. {@code anim_attachment_RH}, {@code eyes}).
 * @param boneIndex      Target bone index in {@link LoadedSourceModel#bones()}.
 * @param localTransform Transform from the owning bone's space to the attachment point.
 */
public record SourceAttachment(
        String name,
        int boneIndex,
        Matrix4f localTransform
) {
    public SourceAttachment {
        name = name != null ? name : "";
        localTransform = localTransform != null ? new Matrix4f(localTransform) : new Matrix4f();
    }
}
