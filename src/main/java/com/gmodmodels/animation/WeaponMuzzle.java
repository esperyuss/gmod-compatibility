package com.gmodmodels.animation;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Pattern;

/** Locates the muzzle in the same model space as the evaluated mesh. */
public final class WeaponMuzzle {
    private static final Pattern NUMBERED = Pattern.compile("(muzzle(flash)?|spitfire)[0-9]+");
    private static final Map<LoadedSourceModel, MeshTip> TIPS = Collections.synchronizedMap(new WeakHashMap<>());

    private WeaponMuzzle() {
    }

    public static @Nullable Vector3f resolve(LoadedSourceModel model, ModelPoseResult pose, GModWeaponConfig config) {
        Matrix4f[] bones = pose.worldBoneMatrices();
        Matrix4f[] skin = pose.skinningMatrices();
        Vector3f point = new Vector3f();
        int best = 0;
        Vector3f result = null;
        for (SourceAttachment attachment : model.attachments()) {
            int rank = priority(attachment.name());
            int bone = attachment.boneIndex();
            if (rank <= best || bone < 0 || bone >= bones.length || bones[bone] == null) {
                continue;
            }
            bones[bone].transformPosition(attachment.localTransform().getTranslation(point));
            if (validMarker(point, skin)) {
                if (rank == 3) {
                    return point;
                }
                best = rank;
                result = new Vector3f(point);
            }
        }
        if (result != null) {
            return result;
        }
        for (int i = 0; i < model.bones().size() && i < bones.length; i++) {
            int rank = priority(model.bones().get(i).name());
            if (rank > best && bones[i] != null && validMarker(bones[i].getTranslation(point), skin)) {
                best = rank;
                result = new Vector3f(point);
            }
        }
        if (result != null) {
            return result;
        }

        MeshTip tip = TIPS.get(model);
        if (tip == null || tip.skin != config.skin() || !tip.groups.equals(config.bodygroups())) {
            tip = findTip(model, config);
            TIPS.put(model, tip);
        }
        if (tip.bone < 0 || tip.bone >= skin.length || skin[tip.bone] == null) {
            return null;
        }
        skin[tip.bone].transformPosition(tip.position, point);
        return point.isFinite() ? point : null;
    }

    private static int priority(String name) {
        String key = name.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        if (key.equals("muzzle")) {
            return 3;
        }
        if (key.equals("muzzleflash") || key.equals("tagflash") || key.equals("valvebiped.flash")
                || key.equals("spitfire") || key.equals("flash") || key.equals("barrelend")
                || key.equals("muzzletip") || key.equals("attachmentmuzzle") || key.endsWith(".muzzle")
                || key.equals("tagmuzzle") || key.equals("muzzlepoint") || key.equals("firingpoint")) {
            return 2;
        }
        return NUMBERED.matcher(key).matches() ? 1 : 0;
    }

    private static boolean validMarker(Vector3f point, Matrix4f[] skin) {
        if (!point.isFinite()) {
            return false;
        }
        if (skin.length == 0 || skin[0] == null) {
            return true;
        }
        // Some w_ MDLs have an all-zero flash bone and attachment at the hand origin.
        Matrix4f root = skin[0];
        float distance = point.distanceSquared(root.m30(), root.m31(), root.m32());
        float unit = root.m00() * root.m00() + root.m01() * root.m01() + root.m02() * root.m02();
        return distance > 1.0e-8f && distance < unit * 256.0f * 256.0f;
    }

    private record MeshTip(int skin, Map<String, Integer> groups, int bone, Vector3f position) {
    }

    // Source weapon meshes face +X. Average the front rim in bind space, then follow its
    // dominant bone so animation, hand mirroring and scale are applied exactly once.
    private static MeshTip findTip(LoadedSourceModel model, GModWeaponConfig config) {
        var arms = FirstPersonWeaponArms.analyzeBakedArms(model, config.skin(), config.bodygroups());
        List<SourceMesh> meshes = model.collectActiveMeshes(config.bodygroups());
        BitSet visible = new BitSet();
        float front = Float.NEGATIVE_INFINITY;
        int offset = 0;
        for (SourceMesh mesh : meshes) {
            int material = model.resolveMaterialIndex(config.skin(), mesh.materialIndex());
            if (!arms.isMeshFullyExcluded(mesh) && (material < 0 || !model.materials().get(material).isInvisible())) {
                BitSet excluded = arms.excludedBonesFor(mesh);
                float[] positions = mesh.positions();
                for (int v : mesh.indices()) {
                    if (v < 0 || v >= mesh.vertexCount() || visible.get(offset + v)
                            || (excluded != null && FirstPersonWeaponArms.isVertexDominatedBy(
                                    v, mesh.vertexCount(), mesh.boneIds(), mesh.boneWeights(), excluded))) {
                        continue;
                    }
                    int i = v * 3;
                    if (Float.isFinite(positions[i]) && Float.isFinite(positions[i + 1]) && Float.isFinite(positions[i + 2])) {
                        front = Math.max(front, positions[i]);
                        visible.set(offset + v);
                    }
                }
            }
            offset += mesh.vertexCount();
        }
        float[] weights = new float[model.bones().size()];
        Vector3f center = new Vector3f();
        int count = 0;
        offset = 0;
        for (SourceMesh mesh : meshes) {
            float[] positions = mesh.positions();
            for (int v = 0; v < mesh.vertexCount(); v++) {
                int i = v * 3;
                if (!visible.get(offset + v) || positions[i] < front - 0.25f) {
                    continue;
                }
                center.add(front, positions[i + 1], positions[i + 2]);
                count++;
                for (int j = v * 4; j < v * 4 + 4 && j < mesh.boneIds().length && j < mesh.boneWeights().length; j++) {
                    int bone = mesh.boneIds()[j];
                    if (bone >= 0 && bone < weights.length) {
                        weights[bone] += mesh.boneWeights()[j];
                    }
                }
            }
            offset += mesh.vertexCount();
        }
        int bone = -1;
        if (count > 0) {
            center.div(count);
            for (int i = 0; i < weights.length; i++) {
                if (bone < 0 || weights[i] > weights[bone]) {
                    bone = i;
                }
            }
        }
        return new MeshTip(config.skin(), config.bodygroups(), bone, center);
    }
}
