package com.gmodmodels.common.entity;

import com.gmodmodels.api.IGModModelEntity;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.gravity.GravityBeamTracker;
import com.gmodmodels.common.item.GModGravityGunItem;
import com.gmodmodels.common.item.GModModelEditorItem;
import com.gmodmodels.common.item.GModToolgunItem;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.physics.MinecraftVoxelCollider;
import com.gmodmodels.common.physics.ModelPhysicsAnalyzer;
import com.gmodmodels.common.physics.PhysicsShapeProfile;
import com.gmodmodels.common.physics.PhysicsShapeType;
import com.gmodmodels.common.physics.RigidBodyPhysicsEngine;
import com.gmodmodels.common.physics.RigidBodyState;
import com.gmodmodels.common.ragdoll.MobRagdollManager;
import com.gmodmodels.common.ragdoll.RagdollRestTimer;
import com.gmodmodels.common.ragdoll.RagdollSettings;
import com.gmodmodels.common.weapon.WeaponClassifier;
import com.gmodmodels.source.model.LoadedSourceModel;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * World-placed Source Engine figure/prop entity with model-dependent 3D rigid-body physics,
 * configurable appearance, scale, orientation, and ownership.
 */
public class GModFigureEntity extends Entity implements IGModModelEntity {
    private static final EntityDataAccessor<CompoundTag> DATA_APPEARANCE =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Float> DATA_MODEL_YAW =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_PHYSICS_ACTIVE =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DATA_GRABBED =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.BOOLEAN);
    // -1 is the normal pose, 0 is limp, positive values count the stand-up animation.
    private static final EntityDataAccessor<Integer> DATA_RAGDOLL =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Quaternionf> DATA_ORIENTATION =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.QUATERNION);
    private static final EntityDataAccessor<Vector3f> DATA_ANGULAR_VELOCITY =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.VECTOR3);
    private static final EntityDataAccessor<CompoundTag> DATA_SHAPE_OVERRIDE =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<String> DATA_EMOTE_ID =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> DATA_EMOTE_LOOP =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_EMOTE_SPEED =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_EMOTE_NONCE =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Long> DATA_EMOTE_START_TICK =
            SynchedEntityData.defineId(GModFigureEntity.class, EntityDataSerializers.LONG);

    public static final int MAX_EMOTE_ID_LENGTH = 128;
    public static final float MIN_EMOTE_SPEED = 0.1f;
    public static final float MAX_EMOTE_SPEED = 3.0f;
    public static final float DEFAULT_EMOTE_SPEED = 1.0f;
    public static final long UNSYNCED_EMOTE_START_TICK = -1L;

    private static final String TAG_APPEARANCE = "Appearance";
    private static final String TAG_MODEL_YAW = "ModelYaw";
    private static final String TAG_PHYSICS_ACTIVE = "PhysicsActive";
    private static final String TAG_RAGDOLL = "Ragdoll";
    private static final String TAG_OWNER_UUID = "OwnerUuid";
    private static final String TAG_ORIENTATION = "Orientation";
    private static final String TAG_ANG_VEL = "AngVel";
    private static final String TAG_SHAPE_OVERRIDE = "ShapeOverride";
    private static final String TAG_EMOTE_ID = "EmoteId";
    private static final String TAG_EMOTE_LOOP = "EmoteLoop";
    private static final String TAG_EMOTE_SPEED = "EmoteSpeed";
    private static final String TAG_EMOTE_START_TICK = "EmoteStartTick";
    private static final String KEY_NEEDS_HINT = "NeedsHint";

    private ModelAppearanceConfig cachedAppearance = ModelAppearanceConfig.DEFAULT;
    private @Nullable PhysicsShapeProfile cachedScaledProfile;
    private @Nullable UUID ownerUuid;
    private int lerpSteps;
    private double lerpX;
    private double lerpY;
    private double lerpZ;
    private float targetModelYaw;

    private final RigidBodyState bodyState = new RigidBodyState();
    private final RagdollRestTimer rest = new RagdollRestTimer();
    private final Quaternionf recoveryStart = new Quaternionf();
    private final Quaternionf recoveryTarget = new Quaternionf();
    private final Quaternionf prevClientOrientation = new Quaternionf();
    private final Quaternionf clientOrientation = new Quaternionf();
    private final Quaternionf targetOrientation = new Quaternionf();
    private final Vector3f clientAngularVelocity = new Vector3f();

    private float lastDimWidth = 0.6f;
    private float lastDimHeight = 1.8f;
    private int impactSoundCooldown;
    private int bumpSoundCooldown;
    private boolean requestedClientHint;

    public GModFigureEntity(EntityType<? extends GModFigureEntity> entityType, Level level) {
        super(entityType, level);
        this.blocksBuilding = true;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(DATA_APPEARANCE, encodeConfig(ModelAppearanceConfig.DEFAULT));
        builder.define(DATA_MODEL_YAW, 0.0f);
        builder.define(DATA_PHYSICS_ACTIVE, false);
        builder.define(DATA_GRABBED, false);
        builder.define(DATA_RAGDOLL, -1);
        builder.define(DATA_ORIENTATION, new Quaternionf());
        builder.define(DATA_ANGULAR_VELOCITY, new Vector3f());
        builder.define(DATA_SHAPE_OVERRIDE, new CompoundTag());
        builder.define(DATA_EMOTE_ID, "");
        builder.define(DATA_EMOTE_LOOP, true);
        builder.define(DATA_EMOTE_SPEED, DEFAULT_EMOTE_SPEED);
        builder.define(DATA_EMOTE_NONCE, 0);
        builder.define(DATA_EMOTE_START_TICK, UNSYNCED_EMOTE_START_TICK);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_APPEARANCE.equals(key)) {
            this.cachedAppearance = decodeConfig(this.entityData.get(DATA_APPEARANCE));
            this.cachedScaledProfile = null;
            this.requestedClientHint = false;
            this.refreshDimensions();
        } else if (DATA_MODEL_YAW.equals(key)) {
            float yaw = this.entityData.get(DATA_MODEL_YAW);
            this.targetModelYaw = yaw;
            if (this.tickCount <= 1) {
                this.setYRot(yaw);
                this.yRotO = yaw;
            }
        } else if (DATA_ORIENTATION.equals(key)) {
            Quaternionf synced = sanitizeQuat(this.entityData.get(DATA_ORIENTATION));
            this.targetOrientation.set(synced);
            if (this.tickCount <= 1) {
                this.clientOrientation.set(synced);
                this.prevClientOrientation.set(synced);
            }
            this.refreshDimensionsIfNeeded();
        } else if (DATA_ANGULAR_VELOCITY.equals(key)) {
            this.clientAngularVelocity.set(this.entityData.get(DATA_ANGULAR_VELOCITY));
        } else if (DATA_SHAPE_OVERRIDE.equals(key)) {
            this.cachedScaledProfile = null;
            this.refreshDimensionsIfNeeded();
        }
    }

    @Override
    public ModelAppearanceConfig getAppearance() {
        return this.cachedAppearance;
    }

    @Override
    public void setAppearance(ModelAppearanceConfig config) {
        ModelAppearanceConfig normalized = config != null ? config : ModelAppearanceConfig.DEFAULT;
        if (!this.level().isClientSide() && !normalized.modelId().equals(this.cachedAppearance.modelId())) {
            this.entityData.set(DATA_RAGDOLL, -1);
            rest.reset();
            if (hasActiveEmote()) {
                this.entityData.set(DATA_EMOTE_NONCE, getEmoteNonce() + 1);
            }
        }
        this.cachedAppearance = normalized;
        this.cachedScaledProfile = null;
        this.requestedClientHint = false;
        this.entityData.set(DATA_APPEARANCE, encodeConfig(normalized));

        if (!this.level().isClientSide()) {
            ISourceModelManager mgr = SourceModelRegistry.get();
            LoadedSourceModel model = (mgr != null && normalized.isActive())
                    ? mgr.getOrLoad(normalized.modelId())
                    : null;
            if (normalized.isActive() && model == null) {
                CompoundTag marker = new CompoundTag();
                marker.putBoolean(KEY_NEEDS_HINT, true);
                this.entityData.set(DATA_SHAPE_OVERRIDE, marker);
            } else if (!this.entityData.get(DATA_SHAPE_OVERRIDE).isEmpty()) {
                this.entityData.set(DATA_SHAPE_OVERRIDE, new CompoundTag());
            }
        }
        this.refreshDimensions();
    }

    @Override
    public float getModelYaw() {
        return this.entityData.get(DATA_MODEL_YAW);
    }

    @Override
    public void setModelYaw(float yaw) {
        float normalized = Float.isFinite(yaw) ? Mth.wrapDegrees(yaw) : 0.0f;
        this.targetModelYaw = normalized;
        this.entityData.set(DATA_MODEL_YAW, normalized);
        this.setYRot(normalized);
        this.yRotO = normalized;

        Quaternionf upright = new Quaternionf().rotateY((float) Math.toRadians(-normalized));
        this.bodyState.orientation.set(upright);
        this.bodyState.angularVelocity.set(0.0f, 0.0f, 0.0f);
        this.clientOrientation.set(upright);
        this.prevClientOrientation.set(upright);
        this.targetOrientation.set(upright);
        this.entityData.set(DATA_ORIENTATION, new Quaternionf(upright));
        this.entityData.set(DATA_ANGULAR_VELOCITY, new Vector3f());
        this.refreshDimensionsIfNeeded();
    }

    /**
     * Rotates the figure around the world vertical axis while preserving any current pitch/roll.
     */
    public void rotateAroundWorldY(float deltaRad) {
        if (!Float.isFinite(deltaRad) || Math.abs(deltaRad) < 1.0e-6f) {
            return;
        }
        this.bodyState.orientation.premul(new Quaternionf().rotateY(deltaRad)).normalize();
        syncOrientationToClients();
        this.refreshDimensionsIfNeeded();
    }

    /**
     * Returns {@code true} if this figure's model supports articulated ragdoll physics
     * (humanoid or multi-bone character/creature models, excluding weapons and single-bone rigid props).
     */
    public boolean supportsRagdoll() {
        ModelAppearanceConfig cfg = getAppearance();
        if (!cfg.isActive()) {
            return false;
        }
        ISourceModelManager mgr = SourceModelRegistry.get();
        if (WeaponClassifier.isWeaponAsset(mgr, cfg.modelId())) {
            return false;
        }
        LoadedSourceModel model = mgr != null ? mgr.getOrLoad(cfg.modelId()) : null;
        if (model != null) {
            return getPhysicsProfile().shapeType() == PhysicsShapeType.HUMANOID
                    || model.bones().size() >= 4;
        }
        return getPhysicsProfile().shapeType() == PhysicsShapeType.HUMANOID;
    }

    /**
     * Transitions this figure into active limp ragdoll mode immediately (e.g. on Gravity Gun grab).
     */
    public void enterRagdollIfEligible() {
        if (this.level().isClientSide() || !supportsRagdoll()) {
            return;
        }
        this.entityData.set(DATA_RAGDOLL, 0);
        this.bodyState.ragdolled = true;
        this.rest.reset();
    }

    /**
     * Sets linear (blocks/tick) and angular (rad/s) rigid-body velocities on catapult or punt launch.
     */
    public void launchWithRigidBodyVelocity(Vec3 velPerTick, Vector3f angVelRadPerSec) {
        Vec3 v = velPerTick != null ? velPerTick : Vec3.ZERO;
        Vector3f w = angVelRadPerSec != null ? new Vector3f(angVelRadPerSec) : new Vector3f();
        boolean ragdoll = supportsRagdoll();
        this.entityData.set(DATA_RAGDOLL, ragdoll ? 0 : -1);
        this.bodyState.ragdolled = ragdoll;
        rest.reset();
        if (ragdoll) {
            MobRagdollManager.applyLaunchTilt(bodyState.orientation, w, getId());
        }
        this.bodyState.linearVelocity.set(v.x * 20.0, v.y * 20.0, v.z * 20.0);
        this.bodyState.angularVelocity.set(w);
        this.bodyState.sleepTicks = 0;
        this.setDeltaMovement(v);
        this.entityData.set(DATA_ANGULAR_VELOCITY, new Vector3f(w));
        this.hurtMarked = true;
        this.hasImpulse = true;
    }

    /**
     * Applies responsive pendulum tilt, vertical shake pitch, and dangling damping to a held figure.
     */
    public void applyHeldSwingResponse(Vec3 step, Vec3 springStretch) {
        if (this.level().isClientSide() || this.getAppearance().frozen()) {
            return;
        }
        double sx = (step != null ? step.x * 0.52 : 0.0) + (springStretch != null ? springStretch.x * 0.38 : 0.0);
        double sy = (step != null ? step.y * 0.45 : 0.0) + (springStretch != null ? springStretch.y * 0.32 : 0.0);
        double sz = (step != null ? step.z * 0.52 : 0.0) + (springStretch != null ? springStretch.z * 0.38 : 0.0);

        Vector3f targetTiltAxis = new Vector3f((float) sz, 0.0f, (float) (-sx));
        if (Math.abs(sy) > 1.0e-4) {
            Vector3f localRight = this.bodyState.orientation.transform(new Vector3f(1.0f, 0.0f, 0.0f));
            localRight.y = 0.0f;
            if (localRight.lengthSquared() > 1.0e-4f) {
                localRight.normalize();
                targetTiltAxis.fma((float) (sy * 0.45), localRight);
            }
        }
        this.bodyState.angularVelocity.mul(0.84f);
        this.bodyState.angularVelocity.add(targetTiltAxis.mul(2.4f));

        // Gentle dangling righting torque when held steady as a ragdoll so it hangs organically
        if (isRagdolled()) {
            Vector3f upLocal = this.bodyState.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
            Vector3f righting = new Vector3f(upLocal).cross(0.0f, 1.0f, 0.0f);
            this.bodyState.angularVelocity.fma(0.22f, righting);
        }

        float maxHeldSpin = 11.0f;
        if (this.bodyState.angularVelocity.lengthSquared() > maxHeldSpin * maxHeldSpin) {
            this.bodyState.angularVelocity.normalize().mul(maxHeldSpin);
        }
        float speed = this.bodyState.angularVelocity.length();
        if (speed > 1.0e-4f) {
            float dt = 0.05f;
            Vector3f axis = new Vector3f(this.bodyState.angularVelocity).div(speed);
            this.bodyState.orientation.premul(new Quaternionf().fromAxisAngleRad(axis, speed * dt)).normalize();
        }
        syncOrientationToClients();
    }

    /**
     * Stops linear and angular motion immediately (used when freezing in place).
     */
    public void stopMotion() {
        this.bodyState.resetVelocity();
        this.bodyState.sleepTicks = 0;
        this.setDeltaMovement(Vec3.ZERO);
        this.entityData.set(DATA_ANGULAR_VELOCITY, new Vector3f());
    }

    /**
     * Returns the synced client-provided shape override when present, or {@code null} otherwise.
     */
    public @Nullable PhysicsShapeProfile getShapeOverrideProfile() {
        CompoundTag overrideTag = this.entityData.get(DATA_SHAPE_OVERRIDE);
        if (overrideTag.isEmpty() || overrideTag.getBoolean(KEY_NEEDS_HINT)) {
            return null;
        }
        return PhysicsShapeProfile.fromTag(overrideTag);
    }

    /**
     * Applies a client-provided physics shape hint on a dedicated server lacking custom model files.
     */
    public void applyServerShapeOverride(PhysicsShapeProfile profile) {
        if (this.level().isClientSide() || profile == null) {
            return;
        }
        this.entityData.set(DATA_SHAPE_OVERRIDE, profile.toTag());
        this.cachedScaledProfile = profile;
        this.refreshDimensionsIfNeeded();
    }

    public PhysicsShapeProfile getPhysicsProfile() {
        PhysicsShapeProfile cached = this.cachedScaledProfile;
        if (cached != null) {
            return cached;
        }
        ModelAppearanceConfig cfg = getAppearance();
        ISourceModelManager mgr = SourceModelRegistry.get();
        LoadedSourceModel model = (mgr != null && cfg.isActive()) ? mgr.getOrLoad(cfg.modelId()) : null;

        PhysicsShapeProfile resolved;
        if (model != null) {
            resolved = ModelPhysicsAnalyzer.analyze(model, cfg.bodygroups(), cfg.yawOffsetDeg()).scaled(cfg.scale());
        } else {
            PhysicsShapeProfile override = PhysicsShapeProfile.fromTag(this.entityData.get(DATA_SHAPE_OVERRIDE));
            if (override != null) {
                resolved = override;
            } else {
                resolved = PhysicsShapeProfile.defaultHumanoid().scaled(cfg.scale());
            }
        }
        this.cachedScaledProfile = resolved;
        return resolved;
    }

    public float getHorizontalRadius() {
        PhysicsShapeProfile profile = getPhysicsProfile();
        Quaternionf q = this.level().isClientSide() ? this.clientOrientation : this.bodyState.orientation;
        return Mth.clamp(profile.horizontalRadius(q), 0.15f, 2.25f);
    }

    @Override
    public Quaternionf getInterpolatedOrientation(float partialTick) {
        Quaternionf from = new Quaternionf(this.prevClientOrientation);
        Quaternionf to = this.clientOrientation;
        if (from.dot(to) < 0.0f) {
            from.set(-from.x, -from.y, -from.z, -from.w);
        }
        return from.slerp(to, Mth.clamp(partialTick, 0.0f, 1.0f)).normalize();
    }

    @Override
    public Vector3f getLocalCenterOfMass() {
        return getPhysicsProfile().localCenter();
    }

    @Override
    public float getComHeightOffset(float partialTick) {
        return getPhysicsProfile().supportDownY(getInterpolatedOrientation(partialTick));
    }

    @Override
    public float getVisualShadowRadius() {
        PhysicsShapeProfile profile = getPhysicsProfile();
        return Mth.clamp(profile.horizontalRadius(this.clientOrientation), 0.22f, 2.5f);
    }

    public boolean isPhysicsActive() {
        return this.entityData.get(DATA_PHYSICS_ACTIVE);
    }

    public void setPhysicsActive(boolean physicsActive) {
        if (physicsActive && !isPhysicsActive() && isRagdolled()) {
            interruptRecovery();
        }
        this.entityData.set(DATA_PHYSICS_ACTIVE, physicsActive);
    }

    public boolean isGrabbed() {
        return this.entityData.get(DATA_GRABBED);
    }

    public void setGrabbed(boolean grabbed) {
        this.entityData.set(DATA_GRABBED, grabbed);
        if (grabbed && !this.level().isClientSide()) {
            if (isRagdolled()) {
                interruptRecovery();
            } else {
                enterRagdollIfEligible();
            }
        }
    }

    public boolean isRagdolled() {
        return this.entityData.get(DATA_RAGDOLL) >= 0;
    }

    public String getEmoteId() {
        return this.entityData.get(DATA_EMOTE_ID);
    }

    public boolean isEmoteLoop() {
        return this.entityData.get(DATA_EMOTE_LOOP);
    }

    public float getEmoteSpeed() {
        return this.entityData.get(DATA_EMOTE_SPEED);
    }

    public int getEmoteNonce() {
        return this.entityData.get(DATA_EMOTE_NONCE);
    }

    public long getEmoteStartTick() {
        return this.entityData.get(DATA_EMOTE_START_TICK);
    }

    public boolean isEmoteSynced() {
        return getEmoteStartTick() >= 0L && hasActiveEmote();
    }

    public boolean hasActiveEmote() {
        return !getEmoteId().isBlank();
    }

    public void setEmoteState(@Nullable String emoteId, boolean looping, float speed, boolean restart) {
        String sanitizedId = sanitizeEmoteId(emoteId);
        float sanitizedSpeed = sanitizeEmoteSpeed(speed);
        long preservedStartTick = (!restart
                && sanitizedId.equals(getEmoteId())
                && !sanitizedId.isEmpty()
                && Math.abs(sanitizedSpeed - getEmoteSpeed()) <= 1.0e-4f)
                ? getEmoteStartTick()
                : UNSYNCED_EMOTE_START_TICK;
        setEmoteState(sanitizedId, looping, sanitizedSpeed, restart, preservedStartTick);
    }

    public void setEmoteState(
            @Nullable String emoteId,
            boolean looping,
            float speed,
            boolean restart,
            long syncedStartTick
    ) {
        String sanitizedId = sanitizeEmoteId(emoteId);
        float sanitizedSpeed = sanitizeEmoteSpeed(speed);
        long normalizedStartTick = sanitizedId.isEmpty()
                ? UNSYNCED_EMOTE_START_TICK
                : (syncedStartTick >= 0L ? syncedStartTick : UNSYNCED_EMOTE_START_TICK);

        String currentId = getEmoteId();
        boolean changedId = !sanitizedId.equals(currentId);
        boolean changedStartTick = normalizedStartTick != getEmoteStartTick();

        this.entityData.set(DATA_EMOTE_ID, sanitizedId);
        this.entityData.set(DATA_EMOTE_LOOP, looping);
        this.entityData.set(DATA_EMOTE_SPEED, sanitizedSpeed);
        this.entityData.set(DATA_EMOTE_START_TICK, normalizedStartTick);
        if (changedId || restart || changedStartTick) {
            this.entityData.set(DATA_EMOTE_NONCE, getEmoteNonce() + 1);
        }
    }

    public void clearEmote() {
        setEmoteState("", isEmoteLoop(), getEmoteSpeed(), false, UNSYNCED_EMOTE_START_TICK);
    }

    public void setRagdollFromEditor(boolean ragdoll) {
        if (this.level().isClientSide()) {
            return;
        }
        if (ragdoll) {
            if (!supportsRagdoll()) {
                return;
            }
            enterRagdollIfEligible();
            if (this.bodyState.angularVelocity.lengthSquared() < 0.05f) {
                this.bodyState.angularVelocity.set(0.35f, 0.0f, 0.25f);
                this.entityData.set(DATA_ANGULAR_VELOCITY, new Vector3f(this.bodyState.angularVelocity));
            }
            this.bodyState.sleepTicks = 0;
            setPhysicsActive(true);
        } else if (isRagdolled()) {
            this.entityData.set(DATA_RAGDOLL, -1);
            this.bodyState.ragdolled = false;
            this.rest.reset();
            this.stopMotion();
            float currentYaw = getModelYaw();
            setModelYaw(currentYaw);
            this.refreshDimensions();
            ensureMinimalFloorClearance(getPhysicsProfile());
            setPhysicsActive(false);
        }
    }

    public static String sanitizeEmoteId(@Nullable String emoteId) {
        if (emoteId == null) {
            return "";
        }
        String trimmed = emoteId.trim().toLowerCase(Locale.ROOT);
        return trimmed.length() > MAX_EMOTE_ID_LENGTH ? trimmed.substring(0, MAX_EMOTE_ID_LENGTH) : trimmed;
    }

    public static float sanitizeEmoteSpeed(float speed) {
        if (!Float.isFinite(speed)) {
            return DEFAULT_EMOTE_SPEED;
        }
        return Mth.clamp(speed, MIN_EMOTE_SPEED, MAX_EMOTE_SPEED);
    }

    /**
     * Computes deterministic elapsed emote seconds locked to the world tick clock.
     */
    public static float computeSyncedEmoteElapsedSeconds(
            long gameTime,
            long startTick,
            float partialTick,
            float speed
    ) {
        if (startTick < 0L) {
            return 0.0f;
        }
        float safePartial = Float.isFinite(partialTick) ? Mth.clamp(partialTick, 0.0f, 1.0f) : 0.0f;
        float safeSpeed = sanitizeEmoteSpeed(speed);
        double tickDelta = Math.max(0.0, (double) (gameTime - startTick) + safePartial);
        return (float) ((tickDelta / 20.0) * safeSpeed);
    }

    /**
     * Rebases {@code oldStartTick} when changing speed on a synced emote so all synced figures
     * keep their exact current animation phase without jumping backward or forward.
     */
    public static long rebaseSyncedStartTickForSpeedChange(
            long gameTime,
            long oldStartTick,
            float oldSpeed,
            float newSpeed
    ) {
        if (oldStartTick < 0L || gameTime < 0L) {
            return Math.max(0L, gameTime);
        }
        double oldElapsedSec = computeSyncedEmoteElapsedSeconds(gameTime, oldStartTick, 0.0f, oldSpeed);
        double newElapsedTicks = (oldElapsedSec / sanitizeEmoteSpeed(newSpeed)) * 20.0;
        return Math.max(0L, gameTime - Math.round(newElapsedTicks));
    }

    public float recoveryProgress() {
        return Math.max(0, this.entityData.get(DATA_RAGDOLL)) / (float) MobRagdollManager.RECOVERY_DURATION_TICKS;
    }

    public Vector3f getClientAngularVelocity() {
        return new Vector3f(clientAngularVelocity);
    }

    public @Nullable UUID getOwnerUuid() {
        return this.ownerUuid;
    }

    public void setOwnerUuid(@Nullable UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        if (this.level().isClientSide() && GravityBeamTracker.isEntityHeld(this.getId())) {
            if (this.position().distanceToSqr(x, y, z) < 6.25) {
                return;
            }
        }
        this.lerpX = x;
        this.lerpY = y;
        this.lerpZ = z;
        this.lerpSteps = Math.min(2, Math.max(1, steps));
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide()) {
            tickClient();
            return;
        }
        tickServer();
    }

    private void tickClient() {
        float diff = Mth.wrapDegrees(this.targetModelYaw - this.getYRot());
        if (Math.abs(diff) > 0.05f) {
            this.setYRot(Mth.rotLerp(0.5f, this.getYRot(), this.targetModelYaw));
        } else {
            this.setYRot(this.targetModelYaw);
        }

        this.prevClientOrientation.set(this.clientOrientation);
        Quaternionf from = new Quaternionf(this.clientOrientation);
        if (from.dot(this.targetOrientation) < 0.0f) {
            from.set(-from.x, -from.y, -from.z, -from.w);
        }
        float alpha = (this.isPhysicsActive() || this.isGrabbed()) ? 0.85f : 0.5f;
        from.slerp(this.targetOrientation, alpha, this.clientOrientation).normalize();

        if (!GravityBeamTracker.isEntityHeld(this.getId()) && this.lerpSteps > 0) {
            double nx = this.getX() + (this.lerpX - this.getX()) / this.lerpSteps;
            double ny = this.getY() + (this.lerpY - this.getY()) / this.lerpSteps;
            double nz = this.getZ() + (this.lerpZ - this.getZ()) / this.lerpSteps;
            this.lerpSteps--;
            this.setPos(nx, ny, nz);
        }

        if (!this.requestedClientHint && this.tickCount >= 2) {
            CompoundTag overrideTag = this.entityData.get(DATA_SHAPE_OVERRIDE);
            if (overrideTag.getBoolean(KEY_NEEDS_HINT)) {
                ModelAppearanceConfig cfg = getAppearance();
                ISourceModelManager mgr = SourceModelRegistry.get();
                LoadedSourceModel model = (mgr != null && cfg.isActive()) ? mgr.getOrLoad(cfg.modelId()) : null;
                if (model != null) {
                    this.requestedClientHint = true;
                    PhysicsShapeProfile scaled = ModelPhysicsAnalyzer
                            .analyze(model, cfg.bodygroups(), cfg.yawOffsetDeg())
                            .scaled(cfg.scale());
                    ModNetworking.sendFigurePhysicsHint(this.getId(), scaled.toTag());
                }
            }
        }
    }

    private void tickServer() {
        if (this.impactSoundCooldown > 0) {
            this.impactSoundCooldown--;
        }
        if (this.bumpSoundCooldown > 0) {
            this.bumpSoundCooldown--;
        }

        PhysicsShapeProfile profile = getPhysicsProfile();
        float supportDown = profile.supportDownY(this.bodyState.orientation);
        this.bodyState.comPosition.set(this.getX(), this.getY() + supportDown, this.getZ());
        this.bodyState.ragdolled = this.isRagdolled();
        Vec3 delta = this.getDeltaMovement();
        this.bodyState.linearVelocity.set(delta.x * 20.0, delta.y * 20.0, delta.z * 20.0);

        boolean wasInWater = this.bodyState.inWater;
        this.bodyState.inWater = this.isInWater();
        if (!wasInWater && this.bodyState.inWater && this.bodyState.linearVelocity.y < -2.0) {
            this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.GENERIC_SPLASH, SoundSource.NEUTRAL, 0.55f, 1.0f);
        }

        if (this.isGrabbed() || this.getAppearance().frozen()) {
            rest.reset();
            return;
        }

        // Player walk-in bump / kick interaction
        applyPlayerBumpInteraction(profile);

        if (!this.isPhysicsActive()) {
            // Wake sleeping entity if supporting block underneath was broken or removed
            if (this.tickCount % 4 == 0
                    && this.level().noCollision(this, this.getBoundingBox().move(0.0, -0.06, 0.0))) {
                this.bodyState.sleepTicks = 0;
                this.setPhysicsActive(true);
            } else if (isRagdolled()) {
                tickRecovery(profile, true);
            }
            return;
        }

        boolean shouldSleep = RigidBodyPhysicsEngine.stepTick(
                this.bodyState,
                profile,
                new MinecraftVoxelCollider(this.level(), this)
        );

        resolveNearbyFigureCollisions(profile);
        writeStateToEntity(profile);
        playImpactSoundIfNeeded(profile);

        if (shouldSleep) {
            this.stopMotion();
            this.setPhysicsActive(false);
        }
        if (isRagdolled()) {
            tickRecovery(profile, shouldSleep);
        }
    }

    private void interruptRecovery() {
        rest.reset();
        if (isRagdolled()) {
            this.entityData.set(DATA_RAGDOLL, 0);
        }
    }

    private void tickRecovery(PhysicsShapeProfile profile, boolean sleeping) {
        int elapsed = this.entityData.get(DATA_RAGDOLL);
        if (elapsed == 0 && !rest.tick(bodyState, sleeping, RagdollRestTimer.FIGURE_TICKS)) {
            return;
        }
        if (!RagdollSettings.get(((ServerLevel) level()).getServer()).models()) {
            if (elapsed > 0) {
                setPhysicsActive(true);
            }
            return;
        }
        if (elapsed == 0) {
            ensureMinimalFloorClearance(profile);
            recoveryStart.set(bodyState.orientation).normalize();
            recoveryTarget.set(MobRagdollManager.computeUprightTargetOrientation(recoveryStart));
            if (recoveryStart.dot(recoveryTarget) < 0.0f) {
                recoveryStart.set(-recoveryStart.x, -recoveryStart.y, -recoveryStart.z, -recoveryStart.w);
            }
        }
        float width = Mth.clamp(profile.horizontalRadius(recoveryTarget) * 2.0f, 0.30f, 4.5f);
        float height = Mth.clamp(profile.supportDownY(recoveryTarget) + profile.supportUpY(recoveryTarget), 0.25f, 5.0f);
        var uprightBox = EntityDimensions.scalable(width, height).makeBoundingBox(position()).deflate(0.01);
        if (level().getBlockCollisions(this, uprightBox).iterator().hasNext()) {
            interruptRecovery();
            if (elapsed > 0) {
                setPhysicsActive(true);
            }
            return;
        }
        if (elapsed == 0) {
            stopMotion();
            setPhysicsActive(false);
        }
        elapsed++;
        float progress = (float) elapsed / MobRagdollManager.RECOVERY_DURATION_TICKS;
        float eased = progress * progress * (3.0f - 2.0f * progress);
        recoveryStart.slerp(recoveryTarget, eased, bodyState.orientation).normalize();
        syncOrientationToClients();
        refreshDimensionsIfNeeded();
        boolean complete = elapsed >= MobRagdollManager.RECOVERY_DURATION_TICKS;
        this.entityData.set(DATA_RAGDOLL, complete ? -1 : elapsed);
        if (complete) {
            this.bodyState.ragdolled = false;
            rest.reset();
        }
    }

    private void ensureMinimalFloorClearance(PhysicsShapeProfile profile) {
        AABB box = this.getBoundingBox();
        List<AABB> solidBoxes = new ArrayList<>(8);
        new MinecraftVoxelCollider(this.level(), this).collectSolidBoxes(box.inflate(0.15, 0.12, 0.15), solidBoxes);
        double safeY = MobRagdollManager.resolveSafeStandingY(box, solidBoxes, 0.08);
        if (safeY > this.getY() + 1.0e-5) {
            this.setPos(this.getX(), safeY, this.getZ());
            float supportDown = profile.supportDownY(this.bodyState.orientation);
            this.bodyState.comPosition.set(this.getX(), safeY + supportDown, this.getZ());
        }
    }

    private void applyPlayerBumpInteraction(PhysicsShapeProfile profile) {
        List<Player> players = this.level().getEntitiesOfClass(
                Player.class,
                this.getBoundingBox().inflate(0.18),
                p -> !p.isSpectator() && p.isAlive()
        );
        if (players.isEmpty()) {
            return;
        }
        for (Player player : players) {
            Vec3 moveDelta = new Vec3(player.getX() - player.xo, 0.0, player.getZ() - player.zo);
            double walkSpeed = Math.max(moveDelta.length(), player.getDeltaMovement().horizontalDistance());
            if (walkSpeed < 0.035) {
                continue;
            }
            Vec3 away = new Vec3(
                    this.bodyState.comPosition.x - player.getX(),
                    0.0,
                    this.bodyState.comPosition.z - player.getZ()
            );
            Vec3 dir = away.lengthSqr() > 1.0e-5 ? away.normalize() : moveDelta.normalize();
            if (moveDelta.lengthSqr() > 1.0e-5) {
                dir = dir.add(moveDelta.normalize().scale(0.85)).normalize();
            }
            double bumpSpeed = Math.min(6.5, walkSpeed * 18.0 + 1.2);
            double relY = (player.getY() + player.getBbHeight() * 0.45) - this.bodyState.comPosition.y;
            RigidBodyPhysicsEngine.applyBumpImpulse(this.bodyState, profile, dir, bumpSpeed, relY);

            this.setDeltaMovement(
                    this.bodyState.linearVelocity.x * 0.05,
                    this.bodyState.linearVelocity.y * 0.05,
                    this.bodyState.linearVelocity.z * 0.05
            );
            this.setPhysicsActive(true);
            if (this.bumpSoundCooldown == 0) {
                this.bumpSoundCooldown = 8;
                this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                        resolveImpactSound(profile.shapeType()), SoundSource.NEUTRAL, 0.35f, 1.05f);
            }
        }
    }

    private void resolveNearbyFigureCollisions(PhysicsShapeProfile selfProfile) {
        List<GModFigureEntity> neighbors = this.level().getEntitiesOfClass(
                GModFigureEntity.class,
                this.getBoundingBox().inflate(0.14),
                other -> other != this && !other.isRemoved() && !other.isGrabbed()
        );
        if (neighbors.isEmpty()) {
            return;
        }
        for (GModFigureEntity other : neighbors) {
            if (other.isPhysicsActive() && other.getId() < this.getId()) {
                continue;
            }
            PhysicsShapeProfile otherProfile = other.getPhysicsProfile();
            float otherSupportDown = otherProfile.supportDownY(other.bodyState.orientation);
            other.bodyState.comPosition.set(other.getX(), other.getY() + otherSupportDown, other.getZ());
            Vec3 otherVel = other.getDeltaMovement();
            other.bodyState.linearVelocity.set(otherVel.x * 20.0, otherVel.y * 20.0, otherVel.z * 20.0);

            boolean otherMovable = !other.getAppearance().frozen();
            if (RigidBodyPhysicsEngine.resolveEntityPairCollision(
                    this.bodyState, selfProfile, other.bodyState, otherProfile, otherMovable)) {
                if (otherMovable) {
                    other.setPhysicsActive(true);
                    other.writeStateToEntity(otherProfile);
                }
            }
        }
    }

    private void writeStateToEntity(PhysicsShapeProfile profile) {
        float newSupportDown = profile.supportDownY(this.bodyState.orientation);
        this.setPos(
                this.bodyState.comPosition.x,
                this.bodyState.comPosition.y - newSupportDown,
                this.bodyState.comPosition.z
        );
        this.setDeltaMovement(
                this.bodyState.linearVelocity.x * 0.05,
                this.bodyState.linearVelocity.y * 0.05,
                this.bodyState.linearVelocity.z * 0.05
        );
        this.setOnGround(this.bodyState.grounded);
        syncOrientationToClients();
        this.refreshDimensionsIfNeeded();
    }

    private void syncOrientationToClients() {
        this.entityData.set(DATA_ORIENTATION, new Quaternionf(this.bodyState.orientation));
        this.entityData.set(DATA_ANGULAR_VELOCITY, new Vector3f(this.bodyState.angularVelocity));
        float derivedYaw = deriveYawFromOrientation(this.bodyState.orientation);
        this.targetModelYaw = derivedYaw;
        this.entityData.set(DATA_MODEL_YAW, derivedYaw);
        this.setYRot(derivedYaw);
    }

    private void playImpactSoundIfNeeded(PhysicsShapeProfile profile) {
        if (this.impactSoundCooldown > 0 || this.bodyState.maxImpactSpeed <= 2.2f) {
            return;
        }
        this.impactSoundCooldown = 3;
        float speedFactor = Mth.clamp((this.bodyState.maxImpactSpeed - 2.0f) / 14.0f, 0.12f, 1.0f);
        float volume = 0.25f + 0.65f * speedFactor;
        float pitch = 0.85f + 0.35f * (1.0f - speedFactor * 0.4f);
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                resolveImpactSound(profile.shapeType()), SoundSource.NEUTRAL, volume, pitch);
    }

    private static SoundEvent resolveImpactSound(PhysicsShapeType type) {
        return switch (type) {
            case SPHERE -> SoundEvents.WOOL_FALL;
            case CYLINDER -> SoundEvents.COPPER_HIT;
            case CAPSULE, CONVEX_POLYHEDRON -> SoundEvents.STONE_HIT;
            case HUMANOID -> SoundEvents.WOOL_FALL;
            case BOX -> SoundEvents.WOOD_HIT;
        };
    }

    private void refreshDimensionsIfNeeded() {
        PhysicsShapeProfile profile = getPhysicsProfile();
        Quaternionf q = this.level().isClientSide() ? this.clientOrientation : this.bodyState.orientation;
        float width = Mth.clamp(profile.horizontalRadius(q) * 2.0f, 0.30f, 4.5f);
        float height = Mth.clamp(profile.supportDownY(q) + profile.supportUpY(q), 0.25f, 5.0f);
        if (Math.abs(width - this.lastDimWidth) > 0.04f || Math.abs(height - this.lastDimHeight) > 0.04f) {
            this.lastDimWidth = width;
            this.lastDimHeight = height;
            this.refreshDimensions();
        }
    }

    /**
     * Spawns brief poof/smoke particles and sound, then discards this figure entity.
     */
    public void despawnWithEffect() {
        if (this.level() instanceof ServerLevel serverLevel) {
            double cy = this.getY() + this.getBbHeight() * 0.5;
            serverLevel.sendParticles(ParticleTypes.POOF, this.getX(), cy, this.getZ(), 12, 0.25, 0.4, 0.25, 0.04);
            serverLevel.playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.ITEM_FRAME_REMOVE_ITEM, SoundSource.NEUTRAL, 0.85f, 1.15f);
        }
        this.discard();
    }

    /**
     * Computes horizontal yaw (in Minecraft degrees) from a world position facing toward {@code player}.
     */
    public static float computeYawFacingPlayer(double fromX, double fromZ, Player player) {
        if (player == null) {
            return 0.0f;
        }
        double dx = player.getX() - fromX;
        double dz = player.getZ() - fromZ;
        if (dx * dx + dz * dz < 1.0E-6) {
            return Mth.wrapDegrees(player.getYRot() + 180.0f);
        }
        return Mth.wrapDegrees((float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f);
    }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        PhysicsShapeProfile profile = getPhysicsProfile();
        Quaternionf q = this.level().isClientSide() ? this.clientOrientation : this.bodyState.orientation;
        float width = Mth.clamp(profile.horizontalRadius(q) * 2.0f, 0.30f, 4.5f);
        float height = Mth.clamp(profile.supportDownY(q) + profile.supportUpY(q), 0.25f, 5.0f);
        this.lastDimWidth = width;
        this.lastDimHeight = height;
        return EntityDimensions.scalable(width, height);
    }

    @Override
    public boolean isPickable() {
        return !this.isRemoved();
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (player.getItemInHand(hand).getItem() instanceof GModGravityGunItem) {
            return InteractionResult.PASS;
        }
        if (player.getItemInHand(hand).getItem() instanceof GModModelEditorItem) {
            if (this.level().isClientSide()) {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.openFigureEditorScreen(this.getId());
                }
            }
            return InteractionResult.sidedSuccess(this.level().isClientSide());
        }
        if (hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        if (player.isShiftKeyDown() && player.getItemInHand(hand).getItem() instanceof GModToolgunItem) {
            if (!this.level().isClientSide()) {
                despawnWithEffect();
            }
            return InteractionResult.sidedSuccess(this.level().isClientSide());
        }
        if (this.level().isClientSide()) {
            IGModClientBridge bridge = GModClientBridgeRegistry.get();
            if (bridge != null) {
                bridge.openModelSelectorScreen(this.getId(), this.getAppearance());
            }
        }
        return InteractionResult.sidedSuccess(this.level().isClientSide());
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide() || this.isRemoved()) {
            return false;
        }
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            this.discard();
            return true;
        }
        if (source.getEntity() instanceof Player player) {
            if (player.getMainHandItem().getItem() instanceof GModGravityGunItem) {
                return false;
            }
            boolean toolgunSneakRemove = player.isShiftKeyDown()
                    && (player.getMainHandItem().getItem() instanceof GModToolgunItem
                    || player.getOffhandItem().getItem() instanceof GModToolgunItem);
            if (toolgunSneakRemove || player.getAbilities().instabuild) {
                despawnWithEffect();
                return true;
            }
            if (!this.getAppearance().frozen()) {
                PhysicsShapeProfile profile = getPhysicsProfile();
                Vec3 dir = player.getLookAngle().add(0.0, 0.25, 0.0);
                double relY = (player.getEyeY()) - this.bodyState.comPosition.y;
                RigidBodyPhysicsEngine.applyBumpImpulse(
                        this.bodyState, profile, dir, Math.min(14.0, 6.0 + amount * 1.4), relY);
                this.setDeltaMovement(
                        this.bodyState.linearVelocity.x * 0.05,
                        this.bodyState.linearVelocity.y * 0.05,
                        this.bodyState.linearVelocity.z * 0.05
                );
                this.setPhysicsActive(true);
                this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                        resolveImpactSound(profile.shapeType()), SoundSource.NEUTRAL, 0.65f, 1.0f);
                return true;
            }
        } else if (!this.getAppearance().frozen() && source.getSourcePosition() != null) {
            Vec3 srcPos = source.getSourcePosition();
            Vec3 push = this.position().add(0.0, this.getBbHeight() * 0.5, 0.0)
                    .subtract(srcPos)
                    .add(0.0, 0.35, 0.0);
            if (push.lengthSqr() > 1.0e-5) {
                PhysicsShapeProfile profile = getPhysicsProfile();
                RigidBodyPhysicsEngine.applyBumpImpulse(
                        this.bodyState, profile, push, Math.min(18.0, 5.0 + amount * 1.5), 0.0);
                this.setDeltaMovement(
                        this.bodyState.linearVelocity.x * 0.05,
                        this.bodyState.linearVelocity.y * 0.05,
                        this.bodyState.linearVelocity.z * 0.05
                );
                this.setPhysicsActive(true);
                return true;
            }
        }
        return false;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains(TAG_APPEARANCE, Tag.TAG_COMPOUND)) {
            setAppearance(decodeConfig(tag.getCompound(TAG_APPEARANCE)));
        } else {
            setAppearance(ModelAppearanceConfig.DEFAULT);
        }
        if (tag.contains(TAG_MODEL_YAW, Tag.TAG_ANY_NUMERIC)) {
            setModelYaw(tag.getFloat(TAG_MODEL_YAW));
        }
        if (tag.contains(TAG_ORIENTATION, Tag.TAG_COMPOUND)) {
            CompoundTag qTag = tag.getCompound(TAG_ORIENTATION);
            Quaternionf q = sanitizeQuat(new Quaternionf(
                    qTag.getFloat("Qx"), qTag.getFloat("Qy"), qTag.getFloat("Qz"), qTag.getFloat("Qw")));
            this.bodyState.orientation.set(q);
            this.clientOrientation.set(q);
            this.prevClientOrientation.set(q);
            this.targetOrientation.set(q);
            this.entityData.set(DATA_ORIENTATION, new Quaternionf(q));
        }
        if (tag.contains(TAG_ANG_VEL, Tag.TAG_COMPOUND)) {
            CompoundTag wTag = tag.getCompound(TAG_ANG_VEL);
            Vector3f w = sanitizeVec3(new Vector3f(
                    wTag.getFloat("Wx"), wTag.getFloat("Wy"), wTag.getFloat("Wz")));
            this.bodyState.angularVelocity.set(w);
            this.entityData.set(DATA_ANGULAR_VELOCITY, new Vector3f(w));
        }
        if (tag.contains(TAG_SHAPE_OVERRIDE, Tag.TAG_COMPOUND)) {
            PhysicsShapeProfile parsed = PhysicsShapeProfile.fromTag(tag.getCompound(TAG_SHAPE_OVERRIDE));
            if (parsed != null) {
                this.entityData.set(DATA_SHAPE_OVERRIDE, parsed.toTag());
                this.cachedScaledProfile = parsed;
            }
        }
        setPhysicsActive(tag.getBoolean(TAG_PHYSICS_ACTIVE));
        this.entityData.set(DATA_RAGDOLL, tag.getBoolean(TAG_RAGDOLL) ? 0 : -1);
        setGrabbed(false);
        this.ownerUuid = tag.hasUUID(TAG_OWNER_UUID) ? tag.getUUID(TAG_OWNER_UUID) : null;
        String savedEmoteId = tag.contains(TAG_EMOTE_ID, Tag.TAG_STRING) ? tag.getString(TAG_EMOTE_ID) : "";
        boolean savedEmoteLoop = !tag.contains(TAG_EMOTE_LOOP, Tag.TAG_ANY_NUMERIC) || tag.getBoolean(TAG_EMOTE_LOOP);
        float savedEmoteSpeed = tag.contains(TAG_EMOTE_SPEED, Tag.TAG_ANY_NUMERIC)
                ? tag.getFloat(TAG_EMOTE_SPEED)
                : DEFAULT_EMOTE_SPEED;
        long savedEmoteStartTick = tag.contains(TAG_EMOTE_START_TICK, Tag.TAG_ANY_NUMERIC)
                ? tag.getLong(TAG_EMOTE_START_TICK)
                : UNSYNCED_EMOTE_START_TICK;
        setEmoteState(savedEmoteId, savedEmoteLoop, savedEmoteSpeed, false, savedEmoteStartTick);
        this.refreshDimensions();
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put(TAG_APPEARANCE, encodeConfig(getAppearance()));
        tag.putFloat(TAG_MODEL_YAW, getModelYaw());
        tag.putBoolean(TAG_PHYSICS_ACTIVE, isPhysicsActive());
        tag.putBoolean(TAG_RAGDOLL, isRagdolled());
        tag.putString(TAG_EMOTE_ID, getEmoteId());
        tag.putBoolean(TAG_EMOTE_LOOP, isEmoteLoop());
        tag.putFloat(TAG_EMOTE_SPEED, getEmoteSpeed());
        tag.putLong(TAG_EMOTE_START_TICK, getEmoteStartTick());

        CompoundTag qTag = new CompoundTag();
        qTag.putFloat("Qx", this.bodyState.orientation.x);
        qTag.putFloat("Qy", this.bodyState.orientation.y);
        qTag.putFloat("Qz", this.bodyState.orientation.z);
        qTag.putFloat("Qw", this.bodyState.orientation.w);
        tag.put(TAG_ORIENTATION, qTag);

        CompoundTag wTag = new CompoundTag();
        wTag.putFloat("Wx", this.bodyState.angularVelocity.x);
        wTag.putFloat("Wy", this.bodyState.angularVelocity.y);
        wTag.putFloat("Wz", this.bodyState.angularVelocity.z);
        tag.put(TAG_ANG_VEL, wTag);

        CompoundTag overrideTag = this.entityData.get(DATA_SHAPE_OVERRIDE);
        if (!overrideTag.isEmpty() && !overrideTag.getBoolean(KEY_NEEDS_HINT)) {
            tag.put(TAG_SHAPE_OVERRIDE, overrideTag.copy());
        }
        if (this.ownerUuid != null) {
            tag.putUUID(TAG_OWNER_UUID, this.ownerUuid);
        }
    }

    private static float deriveYawFromOrientation(Quaternionf q) {
        Vector3f fwd = q.transform(new Vector3f(0.0f, 0.0f, 1.0f));
        if (fwd.x * fwd.x + fwd.z * fwd.z < 1.0e-4f) {
            return 0.0f;
        }
        float angleRad = (float) Math.atan2(-fwd.x, fwd.z);
        return Mth.wrapDegrees((float) Math.toDegrees(angleRad));
    }

    private static Quaternionf sanitizeQuat(@Nullable Quaternionf q) {
        if (q == null || !Float.isFinite(q.x) || !Float.isFinite(q.y)
                || !Float.isFinite(q.z) || !Float.isFinite(q.w)) {
            return new Quaternionf();
        }
        float lenSq = q.lengthSquared();
        if (lenSq < 1.0e-6f) {
            return new Quaternionf();
        }
        return new Quaternionf(q).normalize();
    }

    private static Vector3f sanitizeVec3(@Nullable Vector3f v) {
        if (v == null || !Float.isFinite(v.x) || !Float.isFinite(v.y) || !Float.isFinite(v.z)) {
            return new Vector3f();
        }
        float maxW = RigidBodyPhysicsEngine.MAX_ANGULAR_SPEED;
        if (v.lengthSquared() > maxW * maxW) {
            return new Vector3f(v).normalize().mul(maxW);
        }
        return new Vector3f(v);
    }

    private static CompoundTag encodeConfig(ModelAppearanceConfig config) {
        return ModelAppearanceConfig.CODEC.encodeStart(NbtOps.INSTANCE, config != null ? config : ModelAppearanceConfig.DEFAULT)
                .result()
                .filter(CompoundTag.class::isInstance)
                .map(CompoundTag.class::cast)
                .orElseGet(CompoundTag::new);
    }

    private static ModelAppearanceConfig decodeConfig(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return ModelAppearanceConfig.DEFAULT;
        }
        return ModelAppearanceConfig.CODEC.parse(NbtOps.INSTANCE, tag)
                .result()
                .orElse(ModelAppearanceConfig.DEFAULT);
    }
}
