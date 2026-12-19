package com.gmodmodels.animation;

import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.source.model.SourceBone;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FigureRagdollPoseTest {
    @Test
    void armRotatesAboutShoulderAndCarriesHandAndSkinWithIt() {
        var rig = new FigureRagdollPose(List.of(
                bone(0, "ValveBiped.Bip01_Spine", -1),
                bone(1, "ValveBiped.Bip01_R_UpperArm", 0),
                bone(2, "ValveBiped.Bip01_R_Forearm", 1),
                bone(3, "ValveBiped.Bip01_R_Hand", 2)));
        Matrix4f[] world = new Matrix4f[4];
        Matrix4f[] skin = new Matrix4f[4];
        for (int i = 0; i < 4; i++) {
            world[i] = new Matrix4f().translation(i, 2, 0);
            skin[i] = new Matrix4f(world[i]);
        }
        var pose = new ModelPoseResult(skin, world, Map.of());
        var limbs = new RagdollLimbPhysics.LimbState();
        rig.apply(pose, limbs, 0, null);
        assertEquals(3, world[3].m30());
        rig.apply(pose, limbs, 1, null);
        assertEquals(0, world[0].m30());
        assertEquals(1, world[1].m30(), 1e-5);
        assertEquals(2, world[1].m31(), 1e-5);
        assertEquals(1, world[3].m30(), 1e-5);
        assertEquals(0, world[3].m31(), 1e-5);
        assertEquals(world[3], skin[3]);
    }

    private static SourceBone bone(int index, String name, int parent) {
        return new SourceBone(index, name, parent, null, null, null, 0, null);
    }
}
