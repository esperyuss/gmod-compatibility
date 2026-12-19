package com.gmodmodels.animation;

import com.gmodmodels.animation.FirstPersonWeaponArms.BakedArmMask;
import com.gmodmodels.animation.FirstPersonWeaponArms.GeometricArmPoseResult;
import com.gmodmodels.animation.FirstPersonWeaponArms.WeaponArmRig;
import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.client.render.GpuMeshCache;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.model.SourceSubModel;
import com.gmodmodels.source.vfs.SourceVfs;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FirstPersonWeaponArmsTest {

    @TempDir
    Path tempDir;

    private static @org.jetbrains.annotations.Nullable Path resolveOptionalPath(String sysProp, String envVar) {
        for (String raw : new String[]{System.getProperty(sysProp), System.getenv(envVar)}) {
            if (raw != null && !raw.isBlank()) {
                Path p = Path.of(raw.trim());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    @Test
    void materialNameClassifierStripsArmsAndProtectsWeaponParts() {
        assertTrue(FirstPersonWeaponArms.isArmMaterialName("materials/models/tak/farcry/weapons/hands_hero.vmt"));
        assertTrue(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/v_hand/v_hand_sheet.vmt"));
        assertTrue(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/c_arms_hev/hev_suit.vmt"));
        assertTrue(FirstPersonWeaponArms.isArmMaterialName("models/weapons/v_models/gloves_tactical.vmt"));
        assertTrue(FirstPersonWeaponArms.isArmMaterialName("models/custom/sleeves_02.vmt"));

        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/tak/farcry/weapons/w_m4.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/tak/farcry/weapons/w_ag36scope.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/handguard.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/charging_handle.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/handgun_01.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/firearm.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/armor.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/weapons/bat/skins/m_baseball_bat.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/petition/postal/weapons/clipboard_timb.vmt"));
        assertFalse(FirstPersonWeaponArms.isArmMaterialName("materials/models/css_knife_crowbar/knife_t.vmt"));

        assertTrue(FirstPersonWeaponArms.isHandsElementModelPath("models/weapons/c_arms_citizen.mdl"));
        assertTrue(FirstPersonWeaponArms.isHandsElementModelPath("models/weapons/v_hands.mdl"));
        assertFalse(FirstPersonWeaponArms.isHandsElementModelPath("models/weapons/w_scope_acog.mdl"));
    }

    @Test
    void boneBasedMaskStripsBakedArmsPreservesHandSkinnedWeaponAndSingleMeshSafety() {
        // Case A: Separate arm mesh vs gun mesh + Case B: Weapon mesh rigidly skinned to Bip01_R_Hand only
        List<SourceBone> bones = new ArrayList<>();
        int spine = addBone(bones, "ValveBiped.Bip01_Spine4", -1, new Vector3f(), new Quaternionf());
        int rClav = addBone(bones, "ValveBiped.Bip01_R_Clavicle", spine, new Vector3f(0, -4, 0), new Quaternionf());
        int rUpper = addBone(bones, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(4, 0, 0), new Quaternionf());
        int rForearm = addBone(bones, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(10, 0, 0), new Quaternionf());
        int rHand = addBone(bones, "ValveBiped.Bip01_R_Hand", rForearm, new Vector3f(10, 0, 0), new Quaternionf());
        int wRoot = addBone(bones, "weapon_root", rHand, new Vector3f(2, 0, 0), new Quaternionf());
        List<SourceBone> finalized = finalizePoseToBone(bones);

        SourceMesh bakedArmMesh = makeUniformSkinnedMesh(0, rForearm, 18); // 6 tris >= 12 verts on Forearm
        SourceMesh rigidGunMesh = makeUniformSkinnedMesh(1, wRoot, 12);
        SourceMesh handSkinnedGunMesh = makeUniformSkinnedMesh(2, rHand, 15); // 100% on R_Hand, 0 forearm/upperarm verts

        List<SourceMaterial> mats = List.of(
                SourceMaterial.builder("models/test/dummy_mat_a").build(),
                SourceMaterial.builder("models/test/w_gun").build(),
                SourceMaterial.builder("models/test/clipboard_prop").build()
        );
        SourceBodyPart bp = new SourceBodyPart("body", 1, List.of(
                new SourceSubModel("ref", List.of(bakedArmMesh, rigidGunMesh, handSkinnedGunMesh))
        ));
        LoadedSourceModel multiMeshModel = new LoadedSourceModel(
                "test/baked_and_hand_prop", "Test", finalized, List.of(bp), mats,
                new int[0][], List.of(), List.of(), List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );

        BakedArmMask mask = FirstPersonWeaponArms.analyzeBakedArms(multiMeshModel, 0, Map.of());
        assertTrue(mask.hasAnyBakedArms());
        assertTrue(mask.isMeshFullyExcluded(bakedArmMesh), "Baked forearm mesh must be stripped");
        assertFalse(mask.isMeshFullyExcluded(rigidGunMesh), "Weapon mesh on weapon_root must be preserved");
        assertNull(mask.excludedBonesFor(rigidGunMesh));
        assertFalse(mask.isMeshFullyExcluded(handSkinnedGunMesh),
                "Weapon rigidly skinned to R_Hand (with 0 forearm/upperarm verts) must be preserved");
        assertNull(mask.excludedBonesFor(handSkinnedGunMesh));

        // Case C: Single combined mesh with both baked arms (15 verts on Forearm) + gun body (15 verts on weapon_root)
        SourceMesh combinedMesh = makeCombinedMesh(rForearm, 15, wRoot, 15);
        SourceBodyPart combinedBp = new SourceBodyPart("body", 1, List.of(new SourceSubModel("ref", List.of(combinedMesh))));
        LoadedSourceModel combinedModel = new LoadedSourceModel(
                "test/combined_single_mesh", "Combined", finalized, List.of(combinedBp),
                List.of(SourceMaterial.builder("models/test/combined_sheet").build()),
                new int[0][], List.of(), List.of(), List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
        BakedArmMask combinedMask = FirstPersonWeaponArms.analyzeBakedArms(combinedModel, 0, Map.of());
        assertTrue(combinedMask.hasAnyBakedArms());
        assertFalse(combinedMask.isMeshFullyExcluded(combinedMesh), "Mixed mesh must use per-triangle filter, not full exclusion");
        BitSet exclBones = combinedMask.excludedBonesFor(combinedMesh);
        assertNotNull(exclBones);
        int[] keptIndices = GpuMeshCache.buildBoneExcludedIndices(combinedMesh, exclBones);
        // 15 arm verts = 5 tris excluded, 15 gun verts = 5 tris kept => 15 indices kept
        assertEquals(15, keptIndices.length);

        // Case D: Single-mesh model with arm-like material -> safety guard returns EMPTY so weapon never disappears completely
        SourceBodyPart singleArmMatBp = new SourceBodyPart("body", 1, List.of(
                new SourceSubModel("ref", List.of(makeUniformSkinnedMesh(0, wRoot, 6)))
        ));
        LoadedSourceModel singleArmMatModel = new LoadedSourceModel(
                "test/all_arm_mat_guard", "Guard", finalized, List.of(singleArmMatBp),
                List.of(SourceMaterial.builder("models/test/hands_only").build()),
                new int[0][], List.of(), List.of(), List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
        assertFalse(FirstPersonWeaponArms.analyzeBakedArms(singleArmMatModel, 0, Map.of()).hasAnyBakedArms(),
                "Safety guard must not strip 100% of visible geometry");
    }

    @Test
    void anonymousBoneViewmodelAndRigidHandClusterRetargetCleanlyOntoEquippedPlayermodels() {
        LoadedSourceModel standardPlayer = buildPlayerModel("test/puro_style_standard", 11.0f, 10.0f, true);
        LoadedSourceModel shortPlayer = buildPlayerModel("test/puro_style_short", 8.0f, 6.8f, true);
        LoadedSourceModel dummyStylePlayer = buildPlayerModel("test/dummy_style", 10.0f, 9.0f, false);

        LoadedSourceModel cryStyleRifle = buildAnonymousFarCryStyleViewmodel("test/v_fc_rifle", false);
        LoadedSourceModel rigidClusterSmg = buildAnonymousFarCryStyleViewmodel("test/v_fc_smg_rigid", true);

        for (LoadedSourceModel vm : List.of(cryStyleRifle, rigidClusterSmg)) {
            BakedArmMask mask = FirstPersonWeaponArms.analyzeBakedArms(vm, 0, Map.of());
            assertTrue(mask.hasAnyBakedArms(), "Expected baked hands_hero mask on " + vm.modelId());

            WeaponArmRig rig = FirstPersonWeaponArms.extractWeaponArmRig(vm, 0, Map.of(), mask);
            assertNotNull(rig.leftArm(), "Expected left arm chain discovered on " + vm.modelId());
            assertNotNull(rig.rightArm(), "Expected right arm chain discovered on " + vm.modelId());

            WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
            playback.bind(vm, null);
            ModelPoseResult idleVmPose = playback.evaluatePose(vm, 1.0f, true);
            assertTrue(playback.playSequence("fire", false));
            playback.advance(vm, null, 0.25f, false, false, false, true, false);
            assertEquals("fire", playback.currentSequence(), "One-shot fire sequence must still be active mid-swing");
            ModelPoseResult fireVmPose = playback.evaluatePose(vm, 1.0f, true);

            for (LoadedSourceModel player : List.of(standardPlayer, shortPlayer, dummyStylePlayer)) {
                GeometricArmPoseResult idleArms = FirstPersonWeaponArms.buildGeometricFirstPersonArmPose(
                        player, vm, idleVmPose, 0, Map.of(), mask, 1.0f);
                GeometricArmPoseResult fireArms = FirstPersonWeaponArms.buildGeometricFirstPersonArmPose(
                        player, vm, fireVmPose, 0, Map.of(), mask, 1.0f);

                assertNotNull(idleArms);
                assertNotNull(fireArms);
                assertTrue(idleArms.hasLeftArm() && idleArms.hasRightArm());
                assertAllMatricesFiniteAndProper(idleArms.pose().worldBoneMatrices());
                assertAllMatricesFiniteAndProper(idleArms.pose().skinningMatrices());
                assertAllMatricesFiniteAndProper(fireArms.pose().worldBoneMatrices());

                MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(player.bones());
                int rUpper = pRig.indexOf(ValveBipedBone.R_UPPERARM);
                int rForearm = pRig.indexOf(ValveBipedBone.R_FOREARM);
                int rHand = pRig.indexOf(ValveBipedBone.R_HAND);
                int lUpper = pRig.indexOf(ValveBipedBone.L_UPPERARM);
                int lForearm = pRig.indexOf(ValveBipedBone.L_FOREARM);
                int lHand = pRig.indexOf(ValveBipedBone.L_HAND);

                // Check exact player limb bone lengths scaled by solved bone scale (0 elbow gap)
                assertScaledLimbLength(player, idleArms.pose().worldBoneMatrices(), rUpper, rForearm, 1.0e-4f);
                assertScaledLimbLength(player, idleArms.pose().worldBoneMatrices(), rForearm, rHand, 1.0e-4f);
                assertScaledLimbLength(player, idleArms.pose().worldBoneMatrices(), lUpper, lForearm, 1.0e-4f);
                assertScaledLimbLength(player, idleArms.pose().worldBoneMatrices(), lForearm, lHand, 1.0e-4f);

                // Check hand moves when firing animation advances
                Vector3f rPosIdle = idleArms.pose().worldBoneMatrices()[rHand].getTranslation(new Vector3f());
                Vector3f rPosFire = fireArms.pose().worldBoneMatrices()[rHand].getTranslation(new Vector3f());
                assertTrue(rPosIdle.distance(rPosFire) > 0.02f,
                        "Expected animated weapon fire motion to move player arm for " + vm.modelId());
            }
        }
    }

    @Test
    void realFarCryAndStandardWeaponsStripBakedArmsAndRetargetCleanly() throws Exception {
        Path farCryGma = resolveOptionalPath("gmodmodels.test.farCryGma", "GMODMODELS_TEST_FARCRY_GMA");
        Assumptions.assumeTrue(farCryGma != null, "Far Cry Weapons Pack.gma not supplied");

        SourceVfs fcVfs = new SourceVfs(tempDir.resolve("fc_real"), false);
        fcVfs.mountGma(farCryGma);
        SourceModelManager fcMgr = new SourceModelManager(fcVfs);

        LoadedSourceModel dummyPlayer = fcMgr.getOrLoad("builtin:gmod_test_dummy");
        assertNotNull(dummyPlayer);

        List<LoadedSourceModel> testPlayers = new ArrayList<>();
        testPlayers.add(dummyPlayer);

        Path playerGma = resolveOptionalPath("gmodmodels.test.playerGma", "GMODMODELS_TEST_PLAYER_GMA");
        if (playerGma != null) {
            SourceVfs pmVfs = new SourceVfs(tempDir.resolve("pm_real"), false);
            pmVfs.mountGma(playerGma);
            SourceModelManager pmMgr = new SourceModelManager(pmVfs);
            for (var desc : pmMgr.listModels()) {
                if (!desc.modelId().startsWith("builtin:")) {
                    LoadedSourceModel realPm = pmMgr.getOrLoad(desc.modelId());
                    if (realPm != null && !realPm.bones().isEmpty()) {
                        testPlayers.add(realPm);
                        break;
                    }
                }
            }
        }

        String[] farCryViewmodels = {
                "v_m4", "v_ag36", "v_aw50", "v_deagle", "v_jackhammer", "v_m249",
                "v_machete", "v_mp5", "v_oicw", "v_p90", "v_rlx9157", "v_shocker"
        };
        for (String name : farCryViewmodels) {
            String id = "far_cry_weapons_pack/tak/farcry/" + name;
            LoadedSourceModel vm = fcMgr.getOrLoad(id);
            assertNotNull(vm, "Missing Far Cry viewmodel " + id);

            BakedArmMask mask = FirstPersonWeaponArms.analyzeBakedArms(vm, 0, Map.of());
            assertTrue(mask.hasAnyBakedArms(), name + " must detect baked hands_hero arms");

            int visibleWeaponMeshes = 0;
            for (SourceMesh mesh : vm.collectActiveMeshes(Map.of())) {
                int mi = vm.resolveMaterialIndex(0, mesh.materialIndex());
                String matName = (mi >= 0 && mi < vm.materials().size())
                        ? vm.materials().get(mi).name().toLowerCase(Locale.ROOT)
                        : "";
                if (matName.contains("hands_hero")) {
                    assertTrue(mask.isMeshFullyExcluded(mesh), name + ": hands_hero mesh must be excluded");
                } else {
                    assertFalse(mask.isMeshFullyExcluded(mesh), name + ": weapon mesh " + matName + " must NOT be excluded");
                    visibleWeaponMeshes++;
                }
            }
            assertTrue(visibleWeaponMeshes >= 1, name + " must retain >= 1 gun/blade mesh");

            WeaponArmRig rig = FirstPersonWeaponArms.extractWeaponArmRig(vm, 0, Map.of(), mask);
            assertTrue(rig.hasAnyArm(), name + " must discover at least one arm");
            if (!"v_rlx9157".equals(name)) {
                assertNotNull(rig.leftArm(), name + " expected left arm discovered");
                assertNotNull(rig.rightArm(), name + " expected right arm discovered");
            }

            WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
            playback.bind(vm, fcMgr.getMetadata(id));
            ModelPoseResult vmPose = playback.evaluatePose(vm, 1.0f, true);

            for (LoadedSourceModel player : testPlayers) {
                GeometricArmPoseResult solved = FirstPersonWeaponArms.buildGeometricFirstPersonArmPose(
                        player, vm, vmPose, 0, Map.of(), mask, 1.0f);
                assertNotNull(solved, name + " geometric pose null for " + player.modelId());
                assertAllMatricesFiniteAndProper(solved.pose().worldBoneMatrices());
                assertAllMatricesFiniteAndProper(solved.pose().skinningMatrices());
            }
        }

        // Standard c_arms / non-baked weapons must preserve 100% of visible meshes
        checkStandardWeaponPreservesGeometry("gmodmodels.test.dh2Gma", "GMODMODELS_TEST_DH2_GMA", "dh2_real", 0);
        checkStandardWeaponPreservesGeometry("gmodmodels.test.batGma", "GMODMODELS_TEST_BAT_GMA", "bat_real", 0);
        checkStandardWeaponPreservesGeometry("gmodmodels.test.crowbarGma", "GMODMODELS_TEST_CROWBAR_GMA", "crowbar_real", 0);
        checkStandardWeaponPreservesGeometry("gmodmodels.test.petitionGma", "GMODMODELS_TEST_PETITION_GMA", "petition_real", 0);
    }

    private void checkStandardWeaponPreservesGeometry(String prop, String env, String subdir, int skin) throws Exception {
        Path gma = resolveOptionalPath(prop, env);
        if (gma == null) {
            return;
        }
        SourceVfs vfs = new SourceVfs(tempDir.resolve(subdir), false);
        vfs.mountGma(gma);
        SourceModelManager mgr = new SourceModelManager(vfs);
        for (var desc : mgr.listModels()) {
            if (desc.modelId().startsWith("builtin:")) {
                continue;
            }
            LoadedSourceModel m = mgr.getOrLoad(desc.modelId());
            if (m == null) {
                continue;
            }
            BakedArmMask mask = FirstPersonWeaponArms.analyzeBakedArms(m, skin, Map.of());
            assertTrue(mask.excludedMeshes().isEmpty() && mask.excludedBonesByMesh().isEmpty(),
                    "Standard c_arms weapon " + desc.modelId() + " must not exclude any visible weapon mesh");
        }
    }

    // -------------------------------------------------------------------------
    // Synthetic Model Builders & Assertions
    // -------------------------------------------------------------------------

    private static void assertScaledLimbLength(
            LoadedSourceModel player,
            Matrix4f[] world,
            int parentIdx,
            int childIdx,
            float tol
    ) {
        Vector3f pParent = world[parentIdx].getTranslation(new Vector3f());
        Vector3f pChild = world[childIdx].getTranslation(new Vector3f());
        float actualDist = pParent.distance(pChild);
        float scale = new Vector3f(world[parentIdx].m00(), world[parentIdx].m01(), world[parentIdx].m02()).length();
        float bindDist = player.bones().get(childIdx).restPos().length() * scale;
        assertEquals(bindDist, actualDist, tol,
                "Expected zero gap/stretch between " + player.bones().get(parentIdx).name()
                        + " and " + player.bones().get(childIdx).name());
    }

    private static void assertAllMatricesFiniteAndProper(Matrix4f[] matrices) {
        assertTrue(matrices.length > 0);
        for (int i = 0; i < matrices.length; i++) {
            Matrix4f m = matrices[i];
            assertNotNull(m, "Null matrix at bone " + i);
            float det = m.determinant3x3();
            assertTrue(Float.isFinite(det) && det > 0.0f,
                    "Expected finite positive determinant3x3 at bone " + i + ", got " + det);
            Vector3f t = m.getTranslation(new Vector3f());
            assertTrue(Float.isFinite(t.x) && Float.isFinite(t.y) && Float.isFinite(t.z),
                    "Non-finite translation at bone " + i);
        }
    }

    private static LoadedSourceModel buildPlayerModel(
            String id,
            float upperLen,
            float forearmLen,
            boolean negativeYFacing
    ) {
        List<SourceBone> bones = new ArrayList<>();
        int pelvis = addBone(bones, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, 0, 38), new Quaternionf());
        int spine4 = addBone(bones, "ValveBiped.Bip01_Spine4", pelvis, new Vector3f(0, 0, 18), new Quaternionf());

        if (negativeYFacing) {
            // Source -Y forward, +X left, +Z up (like real Puro / Niko / ValveBiped playermodels)
            Quaternionf lDown = new Quaternionf().rotateZ((float) (-Math.PI / 4.0));
            Quaternionf rDown = new Quaternionf().rotateZ((float) (Math.PI / 4.0));
            int lClav = addBone(bones, "ValveBiped.Bip01_L_Clavicle", spine4, new Vector3f(2, 0, 0), new Quaternionf());
            int lUpper = addBone(bones, "ValveBiped.Bip01_L_UpperArm", lClav, new Vector3f(4, 0, 0), lDown);
            int lForearm = addBone(bones, "ValveBiped.Bip01_L_Forearm", lUpper, new Vector3f(upperLen, 0, 0), new Quaternionf());
            int lHand = addBone(bones, "ValveBiped.Bip01_L_Hand", lForearm, new Vector3f(forearmLen, 0, 0), new Quaternionf());
            int lF0 = addBone(bones, "ValveBiped.Bip01_L_Finger0", lHand, new Vector3f(0.5f, -1.2f, 0), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_Finger01", lF0, new Vector3f(1.2f, -0.5f, 0), new Quaternionf());
            int lF2 = addBone(bones, "ValveBiped.Bip01_L_Finger2", lHand, new Vector3f(2.5f, 0, 0), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_Finger21", lF2, new Vector3f(1.5f, 0, 0), new Quaternionf());

            int rClav = addBone(bones, "ValveBiped.Bip01_R_Clavicle", spine4, new Vector3f(-2, 0, 0), new Quaternionf());
            int rUpper = addBone(bones, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(-4, 0, 0), rDown);
            int rForearm = addBone(bones, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(-upperLen, 0, 0), new Quaternionf());
            int rHand = addBone(bones, "ValveBiped.Bip01_R_Hand", rForearm, new Vector3f(-forearmLen, 0, 0), new Quaternionf());
            int rF0 = addBone(bones, "ValveBiped.Bip01_R_Finger0", rHand, new Vector3f(-0.5f, -1.2f, 0), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_Finger01", rF0, new Vector3f(-1.2f, -0.5f, 0), new Quaternionf());
            int rF2 = addBone(bones, "ValveBiped.Bip01_R_Finger2", rHand, new Vector3f(-2.5f, 0, 0), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_Finger21", rF2, new Vector3f(-1.5f, 0, 0), new Quaternionf());
        } else {
            // +X forward, +Y left, +Z up (like gmod_test_dummy)
            int lClav = addBone(bones, "ValveBiped.Bip01_L_Clavicle", spine4, new Vector3f(0, 2, 0), new Quaternionf());
            int lUpper = addBone(bones, "ValveBiped.Bip01_L_UpperArm", lClav, new Vector3f(0, 4, 0), new Quaternionf());
            int lForearm = addBone(bones, "ValveBiped.Bip01_L_Forearm", lUpper, new Vector3f(0, 0, -upperLen), new Quaternionf());
            int lHand = addBone(bones, "ValveBiped.Bip01_L_Hand", lForearm, new Vector3f(0, 0, -forearmLen), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_L_Finger2", lHand, new Vector3f(0, 0, -2.5f), new Quaternionf());

            int rClav = addBone(bones, "ValveBiped.Bip01_R_Clavicle", spine4, new Vector3f(0, -2, 0), new Quaternionf());
            int rUpper = addBone(bones, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(0, -4, 0), new Quaternionf());
            int rForearm = addBone(bones, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(0, 0, -upperLen), new Quaternionf());
            int rHand = addBone(bones, "ValveBiped.Bip01_R_Hand", rForearm, new Vector3f(0, 0, -forearmLen), new Quaternionf());
            addBone(bones, "ValveBiped.Bip01_R_Finger2", rHand, new Vector3f(0, 0, -2.5f), new Quaternionf());
        }

        List<SourceBone> finalized = finalizePoseToBone(bones);
        return new LoadedSourceModel(
                id, id, finalized, List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
    }

    private static LoadedSourceModel buildAnonymousFarCryStyleViewmodel(String id, boolean rightRigidCluster) {
        List<SourceBone> bones = new ArrayList<>();
        int root = addBone(bones, "root", -1, new Vector3f(), new Quaternionf());

        // Left anonymous arm chain (+Y side in Source)
        int lUpper = addBone(bones, "Bone25", root, new Vector3f(10, 5, -5), new Quaternionf());
        int lFore = addBone(bones, "Bone18", lUpper, new Vector3f(5, -2, -2), new Quaternionf());
        int lHand = addBone(bones, "Bone19", lFore, new Vector3f(7, -3, 1), new Quaternionf());
        int lF1 = addBone(bones, "Bone57", lHand, new Vector3f(3, -1, 1), new Quaternionf());
        int lF1Tip = addBone(bones, "Bone58", lF1, new Vector3f(1, 1, 1), new Quaternionf());
        int lF2 = addBone(bones, "Bone43", lHand, new Vector3f(3, -1, -1), new Quaternionf());
        int lF2Tip = addBone(bones, "Bone44", lF2, new Vector3f(1, 1, -1), new Quaternionf());

        int rUpper = -1, rFore = -1, rHand = -1, rF1 = -1, rF1Tip = -1, rF2 = -1, rF2Tip = -1;
        if (!rightRigidCluster) {
            // Right anonymous arm chain (-Y side in Source)
            rUpper = addBone(bones, "Bone01", root, new Vector3f(4, -5, -6), new Quaternionf());
            rFore = addBone(bones, "Bone02", rUpper, new Vector3f(5, 1, -2), new Quaternionf());
            rHand = addBone(bones, "Bone03", rFore, new Vector3f(7, 1, 2), new Quaternionf());
            rF1 = addBone(bones, "Bone04", rHand, new Vector3f(3, 1, 1), new Quaternionf());
            rF1Tip = addBone(bones, "Bone05", rF1, new Vector3f(1, 0, -1), new Quaternionf());
            rF2 = addBone(bones, "Bone08", rHand, new Vector3f(3, 1, -1), new Quaternionf());
            rF2Tip = addBone(bones, "Bone09", rF2, new Vector3f(1, 0, 1), new Quaternionf());
        }

        int weapon = addBone(bones, "weapon", root, new Vector3f(14, -4, -6), new Quaternionf());
        List<SourceBone> finalized = finalizePoseToBone(bones);

        // Build baked arm mesh using hands_hero.vmt and gun mesh using w_rifle.vmt
        List<SourceMesh> armMeshes = new ArrayList<>();
        List<Integer> armBonesToPopulate = rightRigidCluster
                ? List.of(lUpper, lFore, lHand, lF1, lF1Tip, lF2, lF2Tip)
                : List.of(lUpper, lFore, lHand, lF1, lF1Tip, lF2, lF2Tip, rUpper, rFore, rHand, rF1, rF1Tip, rF2, rF2Tip);
        SourceMesh articulatedHands = makeMultiBoneArmMesh(0, finalized, armBonesToPopulate, 12);
        if (rightRigidCluster) {
            SourceMesh rigidRightHand = makeWeaponRigidClusterArmMesh(0, finalized, weapon);
            armMeshes.add(articulatedHands);
            armMeshes.add(rigidRightHand);
        } else {
            armMeshes.add(articulatedHands);
        }
        SourceMesh gunMesh = makeUniformSkinnedMesh(1, weapon, 24);
        List<SourceMesh> allMeshes = new ArrayList<>();
        allMeshes.add(gunMesh);
        allMeshes.addAll(armMeshes);

        List<SourceMaterial> mats = List.of(
                SourceMaterial.builder("models/tak/farcry/weapons/hands_hero").build(),
                SourceMaterial.builder("models/tak/farcry/weapons/w_rifle").build()
        );

        SourceBoneKeyframe idleKf = new SourceBoneKeyframe(Map.of(), Map.of());
        Map<Integer, Vector3f> firePos = new HashMap<>();
        firePos.put(weapon, new Vector3f(11, -4, -5));
        firePos.put(lHand, new Vector3f(7, -3, 3));
        if (rHand >= 0) {
            firePos.put(rHand, new Vector3f(7, 1, 4));
        }
        SourceBoneKeyframe fireKf = new SourceBoneKeyframe(firePos, Map.of());

        List<SourceSequence> seqs = List.of(
                new SourceSequence("idle", 30.0f, SourceSequence.STUDIO_LOOPING, List.of(idleKf)),
                new SourceSequence("fire", 3.0f, 0, List.of(idleKf, fireKf, fireKf))
        );

        SourceBodyPart bp = new SourceBodyPart("rifle", 1, List.of(new SourceSubModel("ref", allMeshes)));
        return new LoadedSourceModel(
                id, id, finalized, List.of(bp), mats, new int[0][],
                List.of(), seqs, List.of(), 0.0254f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
    }

    private static SourceMesh makeUniformSkinnedMesh(int matIdx, int boneId, int triVertCount) {
        int verts = triVertCount;
        float[] pos = new float[verts * 3];
        float[] norm = new float[verts * 3];
        float[] tang = new float[verts * 4];
        float[] uv = new float[verts * 2];
        int[] bids = new int[verts * 4];
        float[] bw = new float[verts * 4];
        int[] indices = new int[verts];
        for (int v = 0; v < verts; v++) {
            pos[v * 3] = (v % 3) * 0.5f;
            pos[v * 3 + 1] = ((v + 1) % 3) * 0.5f;
            norm[v * 3 + 2] = 1.0f;
            tang[v * 4] = 1.0f;
            tang[v * 4 + 3] = 1.0f;
            bids[v * 4] = boneId;
            bw[v * 4] = 1.0f;
            indices[v] = v;
        }
        return new SourceMesh(matIdx, pos, norm, tang, uv, bids, bw, indices, List.of());
    }

    @Test
    void anchorUnmatchedTorsoAncestorsKeepsFullSpineAndDummySpine4AttachedToShoulders() {
        List<SourceBone> raw = new ArrayList<>();
        int pelvis = addBone(raw, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, -0.5f, 38.5f), new Quaternionf());
        int spine = addBone(raw, "ValveBiped.Bip01_Spine", pelvis, new Vector3f(0, 3.3f, -3.0f), new Quaternionf());
        int spine1 = addBone(raw, "ValveBiped.Bip01_Spine1", spine, new Vector3f(4.0f, 0, 0), new Quaternionf());
        int spine2 = addBone(raw, "ValveBiped.Bip01_Spine2", spine1, new Vector3f(3.5f, 0, 0), new Quaternionf());
        int spine4 = addBone(raw, "ValveBiped.Bip01_Spine4", spine2, new Vector3f(8.9f, 0, 0), new Quaternionf());
        int rClav = addBone(raw, "ValveBiped.Bip01_R_Clavicle", spine4, new Vector3f(2.0f, 1.0f, -1.9f), new Quaternionf());
        int rUpper = addBone(raw, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(6.0f, 0, 0), new Quaternionf());
        int lClav = addBone(raw, "ValveBiped.Bip01_L_Clavicle", spine4, new Vector3f(2.0f, 1.0f, 1.9f), new Quaternionf());
        int lUpper = addBone(raw, "ValveBiped.Bip01_L_UpperArm", lClav, new Vector3f(6.0f, 0, 0), new Quaternionf());
        List<SourceBone> bones = finalizePoseToBone(raw);

        float s = WeaponAnimPlaybackState.SOURCE_UNITS_TO_METERS;
        Quaternionf vmRot = new Quaternionf().rotateY((float) Math.toRadians(20.0));

        // Case 1: Only UpperArm..Hand matched (like MW22 vm_iw9_la700), Clavicle and entire Spine chain missing
        Matrix4f[] worldUpperOnly = new Matrix4f[bones.size()];
        BitSet includedArms = new BitSet();
        includedArms.set(rUpper);
        includedArms.set(lUpper);
        worldUpperOnly[rUpper] = new Matrix4f().translationRotateScale(new Vector3f(0.18f, -0.20f, -0.10f), vmRot, s);
        worldUpperOnly[lUpper] = new Matrix4f().translationRotateScale(new Vector3f(-0.18f, -0.20f, -0.10f), vmRot, s);

        FirstPersonWeaponArms.anchorUnmatchedTorsoAncestors(bones, includedArms, worldUpperOnly, null, s);
        for (int b : new int[]{rClav, lClav, spine4, spine2, spine1, spine, pelvis}) {
            assertNotNull(worldUpperOnly[b], "Expected bone anchored: " + bones.get(b).name());
        }
        float expectedUpperToSpine2 = new Matrix4f(bones.get(rUpper).poseToBone()).invert().getTranslation(new Vector3f())
                .distance(new Matrix4f(bones.get(spine2).poseToBone()).invert().getTranslation(new Vector3f())) * s;
        float actualUpperToSpine2 = worldUpperOnly[rUpper].getTranslation(new Vector3f())
                .distance(worldUpperOnly[spine2].getTranslation(new Vector3f()));
        assertTrue(actualUpperToSpine2 < expectedUpperToSpine2 + 0.25f,
                "Spine2 drifted too far from UpperArm: " + actualUpperToSpine2 + " vs bind " + expectedUpperToSpine2);

        // Case 2: Dummy zeroed Spine4 far from clavicles (like c_battlebat) must be re-anchored behind shoulders
        Matrix4f[] worldDummySpine = new Matrix4f[bones.size()];
        worldDummySpine[spine4] = new Matrix4f().translationRotateScale(new Vector3f(0.0f, 1.5f, 0.0f), new Quaternionf(), s);
        worldDummySpine[rClav] = new Matrix4f().translationRotateScale(new Vector3f(0.05f, -0.20f, -0.10f), vmRot, s);
        worldDummySpine[lClav] = new Matrix4f().translationRotateScale(new Vector3f(-0.05f, -0.20f, -0.10f), vmRot, s);
        worldDummySpine[rUpper] = new Matrix4f().translationRotateScale(new Vector3f(0.18f, -0.20f, -0.10f), vmRot, s);
        worldDummySpine[lUpper] = new Matrix4f().translationRotateScale(new Vector3f(-0.18f, -0.20f, -0.10f), vmRot, s);

        FirstPersonWeaponArms.anchorUnmatchedTorsoAncestors(bones, includedArms, worldDummySpine, null, s);
        float spine4ToRClav = worldDummySpine[spine4].getTranslation(new Vector3f())
                .distance(worldDummySpine[rClav].getTranslation(new Vector3f()));
        assertTrue(spine4ToRClav < 0.20f,
                "Dummy Spine4 should be re-anchored near shoulders, got dist=" + spine4ToRClav);
        assertNotNull(worldDummySpine[spine2]);
        assertNotNull(worldDummySpine[spine1]);
        assertTrue(worldDummySpine[spine2].getTranslation(new Vector3f()).y < 0.30f,
                "Spine2 must stay near shoulders instead of above camera, got y="
                        + worldDummySpine[spine2].getTranslation(new Vector3f()).y);
    }

    private static SourceMesh makeCombinedMesh(int boneA, int vertsA, int boneB, int vertsB) {
        int total = vertsA + vertsB;
        float[] pos = new float[total * 3];
        float[] norm = new float[total * 3];
        float[] tang = new float[total * 4];
        float[] uv = new float[total * 2];
        int[] bids = new int[total * 4];
        float[] bw = new float[total * 4];
        int[] indices = new int[total];
        for (int v = 0; v < total; v++) {
            norm[v * 3 + 2] = 1.0f;
            tang[v * 4] = 1.0f;
            tang[v * 4 + 3] = 1.0f;
            bids[v * 4] = (v < vertsA) ? boneA : boneB;
            bw[v * 4] = 1.0f;
            indices[v] = v;
        }
        return new SourceMesh(0, pos, norm, tang, uv, bids, bw, indices, List.of());
    }

    private static SourceMesh makeMultiBoneArmMesh(int matIdx, List<SourceBone> bones, List<Integer> boneList, int vertsPerBone) {
        int total = boneList.size() * vertsPerBone;
        float[] pos = new float[total * 3];
        float[] norm = new float[total * 3];
        float[] tang = new float[total * 4];
        float[] uv = new float[total * 2];
        int[] bids = new int[total * 4];
        float[] bw = new float[total * 4];
        int[] indices = new int[total];
        int cursor = 0;
        for (int b : boneList) {
            Matrix4f bindWorld = new Matrix4f(bones.get(b).poseToBone()).invert();
            Vector3f bp = bindWorld.getTranslation(new Vector3f());
            for (int i = 0; i < vertsPerBone; i++) {
                pos[cursor * 3] = bp.x + (i % 3) * 0.2f;
                pos[cursor * 3 + 1] = bp.y;
                pos[cursor * 3 + 2] = bp.z;
                norm[cursor * 3 + 2] = 1.0f;
                tang[cursor * 4] = 1.0f;
                tang[cursor * 4 + 3] = 1.0f;
                bids[cursor * 4] = b;
                bw[cursor * 4] = 1.0f;
                indices[cursor] = cursor;
                cursor++;
            }
        }
        return new SourceMesh(matIdx, pos, norm, tang, uv, bids, bw, indices, List.of());
    }

    private static SourceMesh makeWeaponRigidClusterArmMesh(int matIdx, List<SourceBone> bones, int weaponBone) {
        int verts = 30;
        float[] pos = new float[verts * 3];
        float[] norm = new float[verts * 3];
        float[] tang = new float[verts * 4];
        float[] uv = new float[verts * 2];
        int[] bids = new int[verts * 4];
        float[] bw = new float[verts * 4];
        int[] indices = new int[verts];
        Matrix4f bindWorld = new Matrix4f(bones.get(weaponBone).poseToBone()).invert();
        Vector3f wp = bindWorld.getTranslation(new Vector3f());
        // Spread points from x=-2 (back forearm) to x=+12 (front fingers) on right (-Y) side
        for (int v = 0; v < verts; v++) {
            pos[v * 3] = wp.x - 2.0f + v * 0.5f;
            pos[v * 3 + 1] = wp.y;
            pos[v * 3 + 2] = wp.z;
            norm[v * 3 + 2] = 1.0f;
            tang[v * 4] = 1.0f;
            tang[v * 4 + 3] = 1.0f;
            bids[v * 4] = weaponBone;
            bw[v * 4] = 1.0f;
            indices[v] = v;
        }
        return new SourceMesh(matIdx, pos, norm, tang, uv, bids, bw, indices, List.of());
    }

    private static int addBone(List<SourceBone> list, String name, int parent, Vector3f restPos, Quaternionf restQuat) {
        int idx = list.size();
        list.add(new SourceBone(idx, name, parent, restPos, new Quaternionf(restQuat).normalize(), new Matrix4f(), 0, null));
        return idx;
    }

    private static List<SourceBone> finalizePoseToBone(List<SourceBone> raw) {
        int n = raw.size();
        Matrix4f[] world = new Matrix4f[n];
        for (int i = 0; i < n; i++) {
            SourceBone b = raw.get(i);
            Matrix4f local = new Matrix4f().translationRotate(b.restPos(), new Quaternionf(b.restQuat()).normalize());
            world[i] = b.parentIndex() >= 0 ? new Matrix4f(world[b.parentIndex()]).mul(local) : local;
        }
        List<SourceBone> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            SourceBone b = raw.get(i);
            Matrix4f invBind = new Matrix4f(world[i]).invert();
            out.add(new SourceBone(b.index(), b.name(), b.parentIndex(), b.restPos(), b.restQuat(), invBind, b.flags(), b.jiggleParams()));
        }
        return out;
    }
}
