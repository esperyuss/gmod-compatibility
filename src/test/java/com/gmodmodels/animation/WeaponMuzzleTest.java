package com.gmodmodels.animation;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSubModel;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WeaponMuzzleTest {
    private static final GModWeaponConfig CONFIG = GModWeaponConfig.DEFAULT.withModelId("test/gun");

    @Test
    void prioritizesMuzzleOverShellAndFlashAndUsesAnimatedBoneSpace() {
        LoadedSourceModel model = gun(List.of(
                new SourceAttachment("shell", 0, new Matrix4f().translation(1, 0, 0)),
                new SourceAttachment("muzzle_flash", 0, new Matrix4f().translation(2, 0, 0)),
                new SourceAttachment("MuZzLe", 1, new Matrix4f().translation(10, 0, 1))
        ), "moving", List.of());
        Matrix4f moving = new Matrix4f().translation(0.25f, 1.2f, 0.4f)
                .rotateY((float) (-Math.PI / 2.0)).scale(0.05f);
        ModelPoseResult pose = new ModelPoseResult(new Matrix4f[]{new Matrix4f(), new Matrix4f()},
                new Matrix4f[]{new Matrix4f(), moving}, Map.of());
        Vector3f point = WeaponMuzzle.resolve(model, pose, CONFIG);
        assertNotNull(point);
        assertTrue(point.equals(new Vector3f(0.2f, 1.2f, 0.9f), 1.0e-5f), point.toString());
        moving.translate(2, 0, 0);
        assertEquals(1.0f, WeaponMuzzle.resolve(model, pose, CONFIG).z, 1.0e-5f);
    }

    @Test
    void invalidAttachmentsFallThroughToNamedBoneOrNoEstimate() {
        LoadedSourceModel model = gun(List.of(
                new SourceAttachment("muzzle", 99, new Matrix4f()),
                new SourceAttachment("muzzle_1", 1, new Matrix4f().translation(Float.NaN, 0, 0))
        ), "tag_flash", List.of());
        var pose = WeaponAnimPlaybackState.evaluateWorldBindPose(model, 1.0f);
        assertNull(WeaponMuzzle.resolve(model, pose, CONFIG));
        pose.worldBoneMatrices()[1].translate(12, 0, 0);
        assertEquals(12 * 0.0254f, WeaponMuzzle.resolve(model, pose, CONFIG).x, 1.0e-5f);
    }

    @Test
    void collapsedFlashAtGripUsesFrontRimOfActiveBodygroupAndFollowsSkinning() {
        var group = new SourceBodyPart("variant", 1, List.of(rim(10), rim(32)));
        var model = gun(List.of(new SourceAttachment("muzzle", 1, new Matrix4f())),
                "ValveBiped.flash", List.of(group));
        ModelPoseResult pose = WeaponAnimPlaybackState.evaluateWorldBindPose(model, 2.0f);
        Vector3f point = WeaponMuzzle.resolve(model, pose, CONFIG);
        assertNotNull(point);
        assertTrue(point.equals(new Vector3f(10, 3, 0).mul(0.0508f), 1.0e-5f), point.toString());
        var longer = CONFIG.withBodygroup("variant", 1);
        assertEquals(32 * 0.0508f, WeaponMuzzle.resolve(model, pose, longer).x, 1.0e-5f);
        pose.skinningMatrices()[1].translate(0, 0, 4);
        assertEquals(7 * 0.0508f, WeaponMuzzle.resolve(model, pose, longer).y, 1.0e-5f);
    }

    private static SourceSubModel rim(float front) {
        // The last vertex belongs to no rendered triangle.
        SourceMesh mesh = new SourceMesh(0, new float[]{0, 0, 0, front, 1, 3, front, -1, 3, 80, 0, 0},
                null, null, null, new int[]{0,0,0,0, 1,0,0,0, 1,0,0,0},
                new float[]{1,0,0,0, 1,0,0,0, 1,0,0,0}, new int[]{0,1,2}, List.of());
        return new SourceSubModel("rim", List.of(mesh));
    }

    private static LoadedSourceModel gun(List<SourceAttachment> attachments, String name, List<SourceBodyPart> groups) {
        List<SourceBone> bones = List.of(
                new SourceBone(0, "root", -1, null, null, null, 0, null),
                new SourceBone(1, name, 0, null, null, null, 0, null));
        return new LoadedSourceModel(CONFIG.modelId(), "test", bones, groups, List.of(), null, attachments,
                List.of(), List.of(), 0.0254f, 0, null, null, null);
    }
}
