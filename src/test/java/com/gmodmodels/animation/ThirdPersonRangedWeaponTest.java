package com.gmodmodels.animation;

import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.EntityAnimInput;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.ModelPoseResult;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.common.entity.GModProjectileEntity;
import com.gmodmodels.common.weapon.TfaSwepData;
import com.gmodmodels.source.SourceModelManager;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ThirdPersonRangedWeaponTest {

    @TempDir
    Path tempDir;

    private static @Nullable Path resolveOptionalPath(String sysProp, String envVar) {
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
    void projectileMuzzleHeightTracksPlayermodelShoulderCrouchAndScale() {
        // Standard human Source playermodel (~1.42m shoulder height)
        float humanStand = GModProjectileEntity.computeGunPivotHeight(1.42f, 1.8f, 1.62f, 1.0f, false, true);
        float humanCrouch = GModProjectileEntity.computeGunPivotHeight(1.42f, 1.5f, 1.27f, 1.0f, true, true);
        assertEquals(1.42f * 0.96f, humanStand, 0.02f);
        assertEquals(1.42f * 0.78f, humanCrouch, 0.02f);
        assertTrue(humanStand < 1.50f && humanStand > 1.20f);

        // Short-torso playermodel (e.g. ~1.023m shoulder height) must NOT spawn at 1.55m eye height
        float shortStand = GModProjectileEntity.computeGunPivotHeight(1.023f, 1.8f, 1.62f, 1.0f, false, true);
        float shortCrouch = GModProjectileEntity.computeGunPivotHeight(1.023f, 1.5f, 1.27f, 1.0f, true, true);
        assertEquals(1.023f * 0.96f, shortStand, 0.02f);
        assertEquals(1.023f * 0.78f, shortCrouch, 0.02f);
        assertTrue(shortStand < 1.05f, "Short playermodel muzzle should match shoulder (~0.98m), got " + shortStand);

        // Model appearance scale linearly scales gun pivot height
        float tiny = GModProjectileEntity.computeGunPivotHeight(1.42f, 1.8f, 1.62f, 0.5f, false, true);
        float giant = GModProjectileEntity.computeGunPivotHeight(1.42f, 1.8f, 1.62f, 1.8f, false, true);
        assertEquals(1.42f * 0.5f * 0.96f, tiny, 0.02f);
        assertEquals(1.42f * 1.8f * 0.96f, giant, 0.02f);

        // Headless dedicated server fallback (no loaded MDL -> NaN shoulder height)
        float serverStand = GModProjectileEntity.computeGunPivotHeight(Float.NaN, 1.8f, 1.62f, 1.0f, false, true);
        float serverCrouch = GModProjectileEntity.computeGunPivotHeight(Float.NaN, 1.5f, 1.27f, 1.0f, true, true);
        assertTrue(serverStand > 1.10f && serverStand < 1.35f);
        assertTrue(serverCrouch > 0.75f && serverCrouch < 0.95f);

        // Vanilla player (no active Source playermodel)
        float vanillaStand = GModProjectileEntity.computeGunPivotHeight(Float.NaN, 1.8f, 1.62f, 1.0f, false, false);
        float vanillaCrouch = GModProjectileEntity.computeGunPivotHeight(Float.NaN, 1.5f, 1.27f, 1.0f, true, false);
        assertEquals(1.34f, vanillaStand, 0.02f);
        assertEquals(1.05f, vanillaCrouch, 0.02f);
    }

    @Test
    void rangedProceduralFallbackAimsUprightRecoilsUpwardAndAnimatesReloadWithoutMeleeSlash() {
        LoadedSourceModel player = buildValveBipedSyntheticPlayer("test/vb_player");
        ModelPoseResult basePose = evaluateBindPlayerPose(player);
        int rHand = ValveBipedMapper.mapSkeleton(player.bones()).indexOf(ValveBipedBone.R_HAND);
        int lHand = ValveBipedMapper.mapSkeleton(player.bones()).indexOf(ValveBipedBone.L_HAND);
        assertTrue(rHand >= 0 && lHand >= 0);

        // Single-bone ranged gun (no c_arms and no baked v_ arms)
        SourceBone root = new SourceBone(0, "gun_root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        LoadedSourceModel singleBoneGun = new LoadedSourceModel(
                "test/w_single_gun", "Single Gun", List.of(root), List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(), 0.0254f, 0.0f, new Vector3f(), new Vector3f(), new Vector3f()
        );

        WeaponAnimPlaybackState.SourcePose idleSrc = new WeaponAnimPlaybackState.SourcePose(
                new Matrix4f[]{new Matrix4f()}, new Vector3f[]{new Vector3f()}, new Quaternionf[]{new Quaternionf()},
                "idle", WeaponAnimSlot.IDLE, 0.0f, false
        );
        WeaponAnimPlaybackState.SourcePose fireSrc = new WeaponAnimPlaybackState.SourcePose(
                new Matrix4f[]{new Matrix4f()}, new Vector3f[]{new Vector3f()}, new Quaternionf[]{new Quaternionf()},
                "fire", WeaponAnimSlot.PRIMARY_ATTACK, 0.16f, true
        );
        WeaponAnimPlaybackState.SourcePose reloadSrc = new WeaponAnimPlaybackState.SourcePose(
                new Matrix4f[]{new Matrix4f()}, new Vector3f[]{new Vector3f()}, new Quaternionf[]{new Quaternionf()},
                "reload", WeaponAnimSlot.RELOAD, 0.50f, true
        );

        ModelPoseResult idlePose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, singleBoneGun, idleSrc, true, true, 0f, 0f, player.recommendedScale(), 0f, true
        );
        ModelPoseResult firePose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, singleBoneGun, fireSrc, true, true, 0f, 0f, player.recommendedScale(), 0f, true
        );
        ModelPoseResult reloadPose = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, singleBoneGun, reloadSrc, true, true, 0f, 0f, player.recommendedScale(), 0f, true
        );

        assertAllMatricesFiniteAndProper(idlePose.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(firePose.worldBoneMatrices());
        assertAllMatricesFiniteAndProper(reloadPose.worldBoneMatrices());
        assertLimbLengthsPreserved(player, basePose, idlePose, 1.0e-4f);
        assertLimbLengthsPreserved(player, basePose, firePose, 1.0e-4f);
        assertLimbLengthsPreserved(player, basePose, reloadPose, 1.0e-4f);

        // Idle: R_HAND +X (barrel) points straight forward (+Z), -Z_hand (gun top) points upright (+Y)
        Vector3f idleBarrel = transformLocalAxis(idlePose.worldBoneMatrices()[rHand], 1f, 0f, 0f);
        Vector3f idleGunTop = transformLocalAxis(idlePose.worldBoneMatrices()[rHand], 0f, 0f, -1f);
        assertTrue(idleBarrel.z > 0.90f, "Ranged idle barrel must point forward (+Z), got " + idleBarrel);
        assertTrue(idleGunTop.y > 0.90f, "Ranged idle gun top (-Z_hand) must point UP (+Y), got " + idleGunTop);

        // Primary fire at peak recoil: barrel pitches UP (y > idleBarrel.y + 0.12), never down into grass
        Vector3f fireBarrel = transformLocalAxis(firePose.worldBoneMatrices()[rHand], 1f, 0f, 0f);
        assertTrue(fireBarrel.z > 0.85f, "Fire barrel must keep aiming forward, got " + fireBarrel);
        assertTrue(fireBarrel.y > idleBarrel.y + 0.12f && fireBarrel.y > 0.10f,
                "Ranged recoil must kick barrel UP, idle=" + idleBarrel + " fire=" + fireBarrel);

        // Reload: off-hand drops substantially toward magazine pouch
        Vector3f idleOff = idlePose.worldBoneMatrices()[lHand].getTranslation(new Vector3f());
        Vector3f reloadOff = reloadPose.worldBoneMatrices()[lHand].getTranslation(new Vector3f());
        assertTrue(idleOff.y - reloadOff.y > 0.12f,
                "Ranged reload must lower off-hand for magazine swap, deltaY=" + (idleOff.y - reloadOff.y));

        // yawOffsetDeg = 180 produces distinct finite pose with preserved limb lengths
        ModelPoseResult rotated180 = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                player, basePose, singleBoneGun, idleSrc, true, true, 0f, 0f, player.recommendedScale(), 180f, true
        );
        assertAllMatricesFiniteAndProper(rotated180.worldBoneMatrices());
        assertLimbLengthsPreserved(player, basePose, rotated180, 1.0e-4f);

        // Vanilla Steve/Alex ranged angles: idle vs fire distinct & left-hand mirrors symmetrically
        WeaponArmRetargeter.VanillaArmsPose vIdleRight = WeaponArmRetargeter.computeVanillaArmsPose(
                singleBoneGun, idleSrc, true, true, 0f, true);
        WeaponArmRetargeter.VanillaArmsPose vFireRight = WeaponArmRetargeter.computeVanillaArmsPose(
                singleBoneGun, fireSrc, true, true, 0f, true);
        WeaponArmRetargeter.VanillaArmsPose vIdleLeft = WeaponArmRetargeter.computeVanillaArmsPose(
                singleBoneGun, idleSrc, false, true, 0f, true);

        assertTrue(vIdleRight.primaryArm().valid() && vIdleRight.secondaryArm().valid());
        assertTrue(vFireRight.primaryArm().valid());
        assertTrue(Math.abs(vFireRight.primaryArm().xRot() - vIdleRight.primaryArm().xRot()) > 0.10f,
                "Vanilla ranged fire must pitch UP with recoil relative to idle");
        assertEquals(vIdleRight.primaryArm().xRot(), vIdleLeft.primaryArm().xRot(), 1.0e-4f);
        assertEquals(-vIdleRight.primaryArm().yRot(), vIdleLeft.primaryArm().yRot(), 1.0e-4f);
        assertEquals(-vIdleRight.primaryArm().zRot(), vIdleLeft.primaryArm().zRot(), 1.0e-4f);
    }

    @Test
    void realFarCryWeaponsRetargetUprightWithRecoilBoltCycleAndReloadOnPlayermodel() throws Exception {
        Path farCryGma = resolveOptionalPath("gmodmodels.test.farCryGma", "GMODMODELS_TEST_FARCRY_GMA");
        Path playerGma = resolveOptionalPath("gmodmodels.test.playerGma", "GMODMODELS_TEST_PLAYER_GMA");
        Assumptions.assumeTrue(farCryGma != null && playerGma != null,
                "Skipping real Far Cry GMA third-person test unless gmodmodels.test.farCryGma & gmodmodels.test.playerGma are set");

        SourceVfs vfs = new SourceVfs(tempDir.resolve("game_ranged"), false);
        vfs.mountGma(farCryGma);
        vfs.mountGma(playerGma);
        SourceModelManager manager = new SourceModelManager(vfs);
        List<String> loaded = new ArrayList<>();
        for (var desc : manager.listModels()) {
            if (!desc.modelId().startsWith("builtin:")) {
                loaded.add(desc.modelId());
            }
        }
        assertFalse(loaded.isEmpty());

        String playerModelId = loaded.stream()
                .filter(id -> id.contains("tung") || id.contains("player") || id.contains("pm"))
                .filter(id -> !id.contains("weapons/"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No playermodel found in " + loaded));
        LoadedSourceModel playerModel = manager.getOrLoad(playerModelId);
        assertNotNull(playerModel);

        // Shoulder height resolved from playermodel skeleton is roughly 0.90m..1.55m (well below eye height on short PMs)
        float shoulderY = GModProjectileEntity.resolveModelShoulderHeight(playerModel);
        assertTrue(Float.isFinite(shoulderY) && shoulderY > 0.80f && shoulderY < 1.60f,
                "Unexpected shoulder height for " + playerModelId + ": " + shoulderY);

        ModelPoseResult basePose = evaluateBindPlayerPose(playerModel);
        MappedSkeleton pRig = ValveBipedMapper.mapSkeleton(playerModel.bones());
        int pRHand = pRig.indexOf(ValveBipedBone.R_HAND);
        int pRForearm = pRig.indexOf(ValveBipedBone.R_FOREARM);
        int pLHand = pRig.indexOf(ValveBipedBone.L_HAND);
        assertTrue(pRHand >= 0 && pRForearm >= 0 && pLHand >= 0);

        List<String> expectedWeapons = List.of(
                "v_m249", "v_aw50", "v_m4", "v_ag36", "v_deagle", "v_mp5", "v_jackhammer", "v_rlx9157"
        );
        for (String shortName : expectedWeapons) {
            String weaponId = loaded.stream()
                    .filter(id -> id.endsWith("/" + shortName + ".mdl") || id.endsWith("/" + shortName))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Missing weapon " + shortName + " in " + loaded));
            LoadedSourceModel weapon = manager.getOrLoad(weaponId);
            assertNotNull(weapon, "Failed to load " + weaponId);
            assertTrue(WeaponArmRetargeter.hasThirdPersonArmMotion(weapon),
                    weaponId + " must report hasThirdPersonArmMotion() == true");

            WeaponAnimPlaybackState playback = new WeaponAnimPlaybackState();
            playback.bind(weapon, manager.getMetadata(weaponId));

            // 1. IDLE pose: upright, gun barrel forward, proper finite matrices
            advanceSeconds(playback, weapon, 0.20f);
            WeaponAnimPlaybackState.SourcePose idleSrc = playback.evaluateSourcePose(weapon);
            ModelPoseResult idleTp = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                    playerModel, basePose, weapon, idleSrc,
                    true, true, 0f, 0f, playerModel.recommendedScale(), 0f, true
            );
            assertAllMatricesFiniteAndProper(idleTp.worldBoneMatrices());
            assertLimbLengthsPreserved(playerModel, basePose, idleTp, 1.0e-4f);

            Vector3f idleBarrel = transformLocalAxis(idleTp.worldBoneMatrices()[pRHand], 1f, 0f, 0f);
            Vector3f idleGunTop = transformLocalAxis(idleTp.worldBoneMatrices()[pRHand], 0f, 0f, -1f);
            assertTrue(idleBarrel.z > 0.85f && Math.abs(idleBarrel.y) < 0.35f,
                    shortName + " idle barrel should point forward & level, got " + idleBarrel);
            assertTrue(idleGunTop.y > 0.85f,
                    shortName + " idle gun top (-Z_hand) should point UP (no sideways roll), got " + idleGunTop);

            // These w_ files place the flash bone directly at the hand. The visible front
            // rim is different for each model, even though all their attachments read (0,0,0).
            String worldName = switch (shortName) {
                case "v_deagle" -> "w_falcon357";
                case "v_rlx9157" -> "w_rlx";
                default -> "w_" + shortName.substring(2);
            };
            var config = GModWeaponConfig.DEFAULT.withModelId(weaponId)
                    .withWorldModelId(weaponId.replace(shortName, worldName));
            var held = ThirdPersonWeaponPose.onSourcePlayer(manager, config, TfaSwepData.EMPTY,
                    weapon, idleSrc, playerModel, idleTp, true, 1, 0, 0);
            assertNotNull(held);
            assertEquals(config.worldModelId(), held.model().modelId());
            Vector3f muzzle = WeaponMuzzle.resolve(held.model(), held.pose(), config);
            assertNotNull(muzzle, shortName);
            Vector3f hand = idleTp.worldBoneMatrices()[pRHand].getTranslation(new Vector3f());
            float forward = held.transform().transformPosition(muzzle).sub(hand).dot(idleBarrel);
            assertTrue(forward > 0.25f && forward < 1.10f, shortName + " muzzle distance " + forward);
            if ("v_aw50".equals(shortName)) {
                assertEquals(39.3f * 0.0254f, forward, 0.01f);
            } else if ("v_deagle".equals(shortName)) {
                assertEquals(12.12f * 0.0254f, forward, 0.01f);
            }
            ModelPoseResult firstPerson = playback.evaluatePose(weapon, 1.0f, true);
            Vector3f firstMuzzle = WeaponMuzzle.resolve(weapon, firstPerson, config);
            assertNotNull(firstMuzzle, shortName);
            assertTrue(firstMuzzle.z < -0.1f, shortName + " camera muzzle " + firstMuzzle);
            assertTrue(firstMuzzle.equals(firstPerson.getAttachmentMatrix(weapon, "muzzle")
                    .getTranslation(new Vector3f()), 1.0e-4f), shortName);

            // 2. PRIMARY_ATTACK peak recoil (near start of firing clip)
            assertTrue(playback.triggerPrimaryAttack(false), shortName + " must play primary attack");
            WeaponAnimPlaybackState.SourcePose peakFireSrc = playback.evaluateSourcePose(weapon);
            ModelPoseResult peakFireTp = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                    playerModel, basePose, weapon, peakFireSrc,
                    true, true, 0f, 0f, playerModel.recommendedScale(), 0f, true
            );
            assertAllMatricesFiniteAndProper(peakFireTp.worldBoneMatrices());
            assertLimbLengthsPreserved(playerModel, basePose, peakFireTp, 1.0e-4f);

            Vector3f peakBarrel = transformLocalAxis(peakFireTp.worldBoneMatrices()[pRHand], 1f, 0f, 0f);
            assertTrue(peakBarrel.z > 0.70f, shortName + " fire barrel must keep pointing forward, got " + peakBarrel);
            assertTrue(peakBarrel.y > idleBarrel.y + 0.08f,
                    shortName + " firing must recoil UP instead of pitching nose-down! idle=" + idleBarrel + " fire=" + peakBarrel);

            // Check AW50 mid-bolt-cycle right arm motion
            if ("v_aw50".equals(shortName)) {
                SourceSequence fireSeq = weapon.findSequence(peakFireSrc.sequenceName());
                assertNotNull(fireSeq);
                advanceSeconds(playback, weapon, fireSeq.durationSeconds() * 0.45f);
                WeaponAnimPlaybackState.SourcePose boltSrc = playback.evaluateSourcePose(weapon);
                ModelPoseResult boltTp = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                        playerModel, basePose, weapon, boltSrc,
                        true, true, 0f, 0f, playerModel.recommendedScale(), 0f, true
                );
                assertAllMatricesFiniteAndProper(boltTp.worldBoneMatrices());
                float forearmMove = boneDistance(
                        new Matrix4f[]{idleTp.worldBoneMatrices()[pRHand], boltTp.worldBoneMatrices()[pRHand]}, 0, 1
                );
                assertTrue(forearmMove > 0.06f,
                        "AW50 bolt cycle should visibly animate right hand/arm in third person, moved " + forearmMove);
            }

            // 3. RELOAD motion across weapons that have reload sequences
            if (playback.triggerReload()) {
                SourceSequence relSeq = weapon.findSequence(playback.currentSequence());
                if (relSeq != null && relSeq.durationSeconds() > 0.05f) {
                    advanceSeconds(playback, weapon, relSeq.durationSeconds() * 0.45f);
                    WeaponAnimPlaybackState.SourcePose relSrc = playback.evaluateSourcePose(weapon);
                    ModelPoseResult relTp = WeaponArmRetargeter.applyThirdPersonWeaponArms(
                            playerModel, basePose, weapon, relSrc,
                            true, true, 0f, 0f, playerModel.recommendedScale(), 0f, true
                    );
                    assertAllMatricesFiniteAndProper(relTp.worldBoneMatrices());
                    assertLimbLengthsPreserved(playerModel, basePose, relTp, 1.0e-4f);

                    float rMove = boneDistance(new Matrix4f[]{idleTp.worldBoneMatrices()[pRHand], relTp.worldBoneMatrices()[pRHand]}, 0, 1);
                    float lMove = boneDistance(new Matrix4f[]{idleTp.worldBoneMatrices()[pLHand], relTp.worldBoneMatrices()[pLHand]}, 0, 1);
                    assertTrue(Math.max(rMove, lMove) > 0.06f,
                            shortName + " reload should visibly animate arms in 3rd person (rMove=" + rMove + ", lMove=" + lMove + ")");
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Local Test Helpers
    // -------------------------------------------------------------------------

    private static LoadedSourceModel buildValveBipedSyntheticPlayer(String id) {
        // Real ValveBiped convention: local +X points distally (Upper -> Forearm -> Hand -> Finger2),
        // local -Z points toward thumb/up on right hand.
        List<SourceBone> bones = new ArrayList<>();
        Quaternionf rArmRot = new Quaternionf().rotateY((float) Math.PI); // +X -> -X (Right)
        Quaternionf lArmRot = new Quaternionf();                           // +X -> +X (Left)

        int pelvis = addBone(bones, "ValveBiped.Bip01_Pelvis", -1, new Vector3f(0, 0, 38), new Quaternionf());
        int spine4 = addBone(bones, "ValveBiped.Bip01_Spine4", pelvis, new Vector3f(0, 0, 18), new Quaternionf());

        int rClav = addBone(bones, "ValveBiped.Bip01_R_Clavicle", spine4, new Vector3f(-3, 0, 0), rArmRot);
        int rUpper = addBone(bones, "ValveBiped.Bip01_R_UpperArm", rClav, new Vector3f(4, 0, 0), new Quaternionf());
        int rFore = addBone(bones, "ValveBiped.Bip01_R_Forearm", rUpper, new Vector3f(11, 0, 0), new Quaternionf());
        int rHand = addBone(bones, "ValveBiped.Bip01_R_Hand", rFore, new Vector3f(9.5f, 0, 0), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_R_Finger2", rHand, new Vector3f(3, 0, 0), new Quaternionf());

        int lClav = addBone(bones, "ValveBiped.Bip01_L_Clavicle", spine4, new Vector3f(3, 0, 0), lArmRot);
        int lUpper = addBone(bones, "ValveBiped.Bip01_L_UpperArm", lClav, new Vector3f(4, 0, 0), new Quaternionf());
        int lFore = addBone(bones, "ValveBiped.Bip01_L_Forearm", lUpper, new Vector3f(11, 0, 0), new Quaternionf());
        int lHand = addBone(bones, "ValveBiped.Bip01_L_Hand", lFore, new Vector3f(9.5f, 0, 0), new Quaternionf());
        addBone(bones, "ValveBiped.Bip01_L_Finger2", lHand, new Vector3f(3, 0, 0), new Quaternionf());

        return new LoadedSourceModel(
                id, id, finalizePoseToBone(bones), List.of(), List.of(), new int[0][],
                List.of(), List.of(), List.of(), 0.0254f, 0.0f,
                new Vector3f(0, 1.6f, 0), new Vector3f(-0.3f, 0, -0.3f), new Vector3f(0.3f, 1.8f, 0.3f)
        );
    }

    private static int addBone(List<SourceBone> list, String name, int parent, Vector3f pos, Quaternionf rot) {
        int idx = list.size();
        list.add(new SourceBone(idx, name, parent, pos, rot, new Matrix4f(), 0, null));
        return idx;
    }

    private static List<SourceBone> finalizePoseToBone(List<SourceBone> raw) {
        int n = raw.size();
        Matrix4f[] world = new Matrix4f[n];
        List<SourceBone> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            SourceBone b = raw.get(i);
            Matrix4f local = new Matrix4f().translationRotate(b.restPos(), b.restQuat());
            world[i] = b.parentIndex() >= 0 ? new Matrix4f(world[b.parentIndex()]).mul(local) : local;
            out.add(new SourceBone(i, b.name(), b.parentIndex(), b.restPos(), b.restQuat(), new Matrix4f(world[i]).invert(), 0, null));
        }
        return out;
    }

    private static ModelPoseResult evaluateBindPlayerPose(LoadedSourceModel player) {
        EntityAnimInput input = new EntityAnimInput(
                0f, 0f, 0f, 0f, 0f, 0f, 0f,
                false, false, true, false, false, false, true, false,
                new Vector3f(), 0f,
                ModelAppearanceConfig.DEFAULT.withModelId(player.modelId())
        );
        SkeletonSolver.SolvedSkeleton solved = SkeletonSolver.solve(player, input, null, null);
        return new ModelPoseResult(solved.skinningMatrices(), solved.worldBoneMatrices(), Map.of());
    }

    private static void advanceSeconds(WeaponAnimPlaybackState playback, LoadedSourceModel weapon, float seconds) {
        int steps = Math.max(1, (int) Math.ceil(seconds / 0.02f));
        float stepDt = seconds / steps;
        for (int i = 0; i < steps; i++) {
            playback.advance(weapon, null, stepDt, false, false, false, true, false);
        }
    }

    private static Vector3f transformLocalAxis(Matrix4f mat, float lx, float ly, float lz) {
        return new Matrix3f(mat).transform(new Vector3f(lx, ly, lz)).normalize();
    }

    private static float boneDistance(Matrix4f[] mats, int a, int b) {
        return mats[a].getTranslation(new Vector3f()).distance(mats[b].getTranslation(new Vector3f()));
    }

    private static void assertAllMatricesFiniteAndProper(Matrix4f[] matrices) {
        for (int i = 0; i < matrices.length; i++) {
            Matrix4f m = matrices[i];
            assertNotNull(m, "Matrix " + i + " null");
            float[] vals = m.get(new float[16]);
            for (float v : vals) {
                assertTrue(Float.isFinite(v), "Non-finite value in matrix " + i);
            }
            float det = new Matrix3f(m).determinant();
            assertTrue(Float.isFinite(det) && det > 0.0f, "Matrix " + i + " must have det > 0, got " + det);
        }
    }

    private static void assertLimbLengthsPreserved(
            LoadedSourceModel model,
            ModelPoseResult basePose,
            ModelPoseResult pose,
            float eps
    ) {
        MappedSkeleton rig = ValveBipedMapper.mapSkeleton(model.bones());
        ValveBipedBone[][] segments = {
                {ValveBipedBone.R_UPPERARM, ValveBipedBone.R_FOREARM},
                {ValveBipedBone.R_FOREARM, ValveBipedBone.R_HAND},
                {ValveBipedBone.L_UPPERARM, ValveBipedBone.L_FOREARM},
                {ValveBipedBone.L_FOREARM, ValveBipedBone.L_HAND}
        };
        for (ValveBipedBone[] seg : segments) {
            int a = rig.indexOf(seg[0]);
            int b = rig.indexOf(seg[1]);
            if (a >= 0 && b >= 0) {
                float baseLen = boneDistance(basePose.worldBoneMatrices(), a, b);
                float curLen = boneDistance(pose.worldBoneMatrices(), a, b);
                assertEquals(baseLen, curLen, eps, "Limb length drift on " + seg[0] + "->" + seg[1]);
            }
        }
    }
}
