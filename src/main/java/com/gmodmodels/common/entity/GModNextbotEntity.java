package com.gmodmodels.common.entity;

import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.item.GModModelEditorItem;
import com.gmodmodels.common.item.GModNextbotSpawnerItem;
import com.gmodmodels.common.item.GModToolgunItem;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotChunkTickets;
import com.gmodmodels.common.nextbot.NextbotConfig;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.common.nextbot.NextbotPathfinder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;

/**
 * 2D billboard Garry's Mod-style Nextbot chaser entity.
 *
 * <p>Strictly targets {@link GameType#SURVIVAL} players only (ignoring Creative, Spectator, and Adventure).
 * 100% dedicated-server safe (zero client, LWJGL, or Blaze3D imports).
 */
public class GModNextbotEntity extends Entity {
    public static final float DEFAULT_BASE_HEIGHT_BLOCKS = 2.2f;
    public static final float MIN_BBOX_WIDTH = 0.45f;
    public static final float MAX_BBOX_WIDTH = 3.5f;
    public static final float MIN_BBOX_HEIGHT = 0.8f;
    public static final float MAX_BBOX_HEIGHT = 5.5f;
    public static final float MAX_UP_STEP = 1.05f;
    public static final int ATTACK_COOLDOWN_TICKS = 12;
    public static final int JUMP_COOLDOWN_TICKS = 20;
    public static final double GROUND_ACCEL_FACTOR = 0.11;
    public static final double AIR_ACCEL_FACTOR = 0.05;
    public static final double GROUND_FRICTION = 0.89;
    public static final double AIR_DRAG = 0.97;
    public static final double LERP_SNAP_DIST_SQ = 64.0;
    public static final double MAX_RENDER_DIST = 816.0;
    private static final double GRAVITY_PER_TICK = 0.08;
    private static final double VERTICAL_DRAG = 0.98;
    private static final double TERMINAL_FALL_SPEED = 3.92;

    private static final EntityDataAccessor<String> DATA_NEXTBOT_ID =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> DATA_CHASE_ENABLED =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_SPEED =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_SCALE =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_CHASE_RANGE =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_ATTACK_ENABLED =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_ATTACK_DAMAGE =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_CAN_JUMP =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_JUMP_POWER =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_SOUND_ENABLED =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_SOUND_VOLUME =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_SOUND_RANGE =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_JUMP_NONCE =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_TAUNT_NONCE =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_CHASING =
            SynchedEntityData.defineId(GModNextbotEntity.class, EntityDataSerializers.BOOLEAN);

    private static final String TAG_CONFIG = "NextbotConfig";
    private static final String TAG_OWNER_UUID = "OwnerUuid";

    private @Nullable UUID ownerUuid;
    private int attackCooldown;
    private int jumpCooldown;
    private int tauntCooldown = 80;
    private float lastDimWidth = 0.75f;
    private float lastDimHeight = 1.89f;

    private @Nullable NextbotPathfinder.PathResult currentPath;
    private int pathNodeIndex;
    private int repathCooldown;
    private double lastPathTargetX;
    private double lastPathTargetY;
    private double lastPathTargetZ;
    private double lastProgressX;
    private double lastProgressY;
    private double lastProgressZ;
    private int stuckTicks;

    private int lerpSteps;
    private double lerpX;
    private double lerpY;
    private double lerpZ;
    private double lerpYRot;

    public GModNextbotEntity(EntityType<? extends GModNextbotEntity> entityType, Level level) {
        super(entityType, level);
        this.blocksBuilding = true;
        this.noCulling = true;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        NextbotConfig defaults = NextbotConfig.DEFAULT;
        builder.define(DATA_NEXTBOT_ID, defaults.nextbotId());
        builder.define(DATA_CHASE_ENABLED, defaults.chaseEnabled());
        builder.define(DATA_SPEED, defaults.speed());
        builder.define(DATA_SCALE, defaults.scale());
        builder.define(DATA_CHASE_RANGE, defaults.chaseRange());
        builder.define(DATA_ATTACK_ENABLED, defaults.attackEnabled());
        builder.define(DATA_ATTACK_DAMAGE, defaults.attackDamage());
        builder.define(DATA_CAN_JUMP, defaults.canJump());
        builder.define(DATA_JUMP_POWER, defaults.jumpPower());
        builder.define(DATA_SOUND_ENABLED, defaults.soundEnabled());
        builder.define(DATA_SOUND_VOLUME, defaults.soundVolume());
        builder.define(DATA_SOUND_RANGE, defaults.soundRange());
        builder.define(DATA_JUMP_NONCE, 0);
        builder.define(DATA_TAUNT_NONCE, 0);
        builder.define(DATA_CHASING, false);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_SCALE.equals(key) || DATA_NEXTBOT_ID.equals(key)) {
            this.refreshDimensions();
        }
    }

    /**
     * Pure static predicate verifying whether a player can be targeted by a Nextbot.
     * Only living, non-removed Survival players may ever be targeted (Creative, Spectator, and Adventure are ignored).
     */
    public static boolean isSurvivalTargetable(boolean isAlive, boolean isRemoved, boolean isSurvivalGameMode) {
        return isAlive && !isRemoved && isSurvivalGameMode;
    }

    /**
     * Pure horizontal steering helper blending current velocity toward the target direction at {@code speed} blocks/tick.
     */
    public static double[] computeHorizontalSteering(
            double entityX,
            double entityZ,
            double targetX,
            double targetZ,
            double currentVx,
            double currentVz,
            double speed,
            double accelFactor
    ) {
        double safeVx = Double.isFinite(currentVx) ? currentVx : 0.0;
        double safeVz = Double.isFinite(currentVz) ? currentVz : 0.0;
        if (!Double.isFinite(entityX) || !Double.isFinite(entityZ)
                || !Double.isFinite(targetX) || !Double.isFinite(targetZ)
                || !Double.isFinite(speed) || speed <= 0.0) {
            return new double[]{0.0, 0.0};
        }
        double dx = targetX - entityX;
        double dz = targetZ - entityZ;
        double distSq = dx * dx + dz * dz;
        if (!Double.isFinite(distSq) || distSq < 1.0e-6) {
            return new double[]{safeVx * 0.5, safeVz * 0.5};
        }
        double dist = Math.sqrt(distSq);
        double desiredVx = (dx / dist) * speed;
        double desiredVz = (dz / dist) * speed;
        double blend = Double.isFinite(accelFactor) ? Math.max(0.0, Math.min(1.0, accelFactor)) : 1.0;
        return new double[]{
                safeVx + (desiredVx - safeVx) * blend,
                safeVz + (desiredVz - safeVz) * blend
        };
    }

    /**
     * Backward-compatible overload assuming a grounded target and a real (non-minor) horizontal collision.
     */
    public static boolean shouldJumpToward(
            boolean canJump,
            boolean onGround,
            boolean horizontalCollision,
            double entityY,
            double targetY,
            double horizontalDistSq,
            int jumpCooldown
    ) {
        return shouldJumpToward(
                canJump,
                onGround,
                horizontalCollision,
                false,
                entityY,
                targetY,
                true,
                horizontalDistSq,
                0.0,
                jumpCooldown
        );
    }

    /**
     * Pure jump decision helper used during chase steering.
     * Ignores minor corner grazing, mid-air target jumps, and point-blank same-level wall collisions.
     */
    public static boolean shouldJumpToward(
            boolean canJump,
            boolean onGround,
            boolean horizontalCollision,
            boolean minorHorizontalCollision,
            double entityY,
            double targetY,
            boolean targetOnGround,
            double horizontalDistSq,
            double closeNoJumpDistSq,
            int jumpCooldown
    ) {
        if (!canJump || !onGround || jumpCooldown > 0) {
            return false;
        }
        boolean realWallCollision = horizontalCollision && !minorHorizontalCollision;
        if (realWallCollision) {
            boolean closeSameLevel = horizontalDistSq <= closeNoJumpDistSq && targetY <= entityY + 1.2;
            if (!closeSameLevel) {
                return true;
            }
        }
        return targetOnGround
                && targetY > entityY + 1.25
                && horizontalDistSq <= 36.0
                && (horizontalDistSq > closeNoJumpDistSq || targetY > entityY + 1.5);
    }

    public NextbotConfig getNextbotConfig() {
        return new NextbotConfig(
                this.entityData.get(DATA_NEXTBOT_ID),
                this.entityData.get(DATA_CHASE_ENABLED),
                this.entityData.get(DATA_SPEED),
                this.entityData.get(DATA_SCALE),
                this.entityData.get(DATA_CHASE_RANGE),
                this.entityData.get(DATA_ATTACK_ENABLED),
                this.entityData.get(DATA_ATTACK_DAMAGE),
                this.entityData.get(DATA_CAN_JUMP),
                this.entityData.get(DATA_JUMP_POWER),
                this.entityData.get(DATA_SOUND_ENABLED),
                this.entityData.get(DATA_SOUND_VOLUME),
                this.entityData.get(DATA_SOUND_RANGE)
        ).sanitized();
    }

    public void setNextbotConfig(@Nullable NextbotConfig config) {
        NextbotConfig safe = (config != null ? config : NextbotConfig.DEFAULT).sanitized();
        this.entityData.set(DATA_NEXTBOT_ID, safe.nextbotId());
        this.entityData.set(DATA_CHASE_ENABLED, safe.chaseEnabled());
        this.entityData.set(DATA_SPEED, safe.speed());
        this.entityData.set(DATA_SCALE, safe.scale());
        this.entityData.set(DATA_CHASE_RANGE, safe.chaseRange());
        this.entityData.set(DATA_ATTACK_ENABLED, safe.attackEnabled());
        this.entityData.set(DATA_ATTACK_DAMAGE, safe.attackDamage());
        this.entityData.set(DATA_CAN_JUMP, safe.canJump());
        this.entityData.set(DATA_JUMP_POWER, safe.jumpPower());
        this.entityData.set(DATA_SOUND_ENABLED, safe.soundEnabled());
        this.entityData.set(DATA_SOUND_VOLUME, safe.soundVolume());
        this.entityData.set(DATA_SOUND_RANGE, safe.soundRange());
        if (!safe.chaseEnabled()) {
            if (isChasing()) {
                this.entityData.set(DATA_CHASING, false);
            }
            if (this.level() instanceof ServerLevel serverLevel) {
                NextbotChunkTickets.release(serverLevel, this.getUUID());
            }
        }
        this.refreshDimensions();
    }

    public String getNextbotId() {
        return this.entityData.get(DATA_NEXTBOT_ID);
    }

    public boolean isChaseEnabled() {
        return this.entityData.get(DATA_CHASE_ENABLED);
    }

    public float getSpeed() {
        return this.entityData.get(DATA_SPEED);
    }

    public float getScale() {
        return this.entityData.get(DATA_SCALE);
    }

    public float getChaseRange() {
        return this.entityData.get(DATA_CHASE_RANGE);
    }

    public boolean isAttackEnabled() {
        return this.entityData.get(DATA_ATTACK_ENABLED);
    }

    public float getAttackDamage() {
        return this.entityData.get(DATA_ATTACK_DAMAGE);
    }

    public boolean canJump() {
        return this.entityData.get(DATA_CAN_JUMP);
    }

    public float getJumpPower() {
        return this.entityData.get(DATA_JUMP_POWER);
    }

    public boolean isSoundEnabled() {
        return this.entityData.get(DATA_SOUND_ENABLED);
    }

    public float getSoundVolume() {
        return this.entityData.get(DATA_SOUND_VOLUME);
    }

    public float getSoundRange() {
        return this.entityData.get(DATA_SOUND_RANGE);
    }

    public boolean isChasing() {
        return this.entityData.get(DATA_CHASING);
    }

    public float getSpriteHeightBlocks() {
        String id = getNextbotId();
        NextbotDefinition def = !id.isBlank() ? NextbotCatalog.getInstance().findById(id) : null;
        float baseHeight = def != null ? def.defaultHeightBlocks() : DEFAULT_BASE_HEIGHT_BLOCKS;
        if (!Float.isFinite(baseHeight) || baseHeight <= 0.1f) {
            baseHeight = DEFAULT_BASE_HEIGHT_BLOCKS;
        }
        return baseHeight * getScale();
    }

    public float getSpriteWidthBlocks() {
        return getSpriteHeightBlocks();
    }

    public int getJumpEventNonce() {
        return this.entityData.get(DATA_JUMP_NONCE);
    }

    public int getTauntEventNonce() {
        return this.entityData.get(DATA_TAUNT_NONCE);
    }

    public @Nullable UUID getOwnerUuid() {
        return this.ownerUuid;
    }

    public void setOwnerUuid(@Nullable UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    @Override
    public float maxUpStep() {
        return MAX_UP_STEP;
    }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        float spriteHeight = getSpriteHeightBlocks();
        float spriteWidth = getSpriteWidthBlocks();
        // Keep collision hull slightly slimmer than the 2D billboard so default-scale Nextbots
        // glide cleanly through standard 1x2 Minecraft doorways and corridors.
        float width = Mth.clamp(spriteWidth * 0.34f, MIN_BBOX_WIDTH, MAX_BBOX_WIDTH);
        float height = Mth.clamp(spriteHeight * 0.86f, MIN_BBOX_HEIGHT, MAX_BBOX_HEIGHT);
        this.lastDimWidth = width;
        this.lastDimHeight = height;
        return EntityDimensions.scalable(width, height);
    }

    private void refreshDimensionsIfNeeded() {
        float spriteHeight = getSpriteHeightBlocks();
        float spriteWidth = getSpriteWidthBlocks();
        float width = Mth.clamp(spriteWidth * 0.34f, MIN_BBOX_WIDTH, MAX_BBOX_WIDTH);
        float height = Mth.clamp(spriteHeight * 0.86f, MIN_BBOX_HEIGHT, MAX_BBOX_HEIGHT);
        if (Math.abs(width - this.lastDimWidth) > 0.04f || Math.abs(height - this.lastDimHeight) > 0.04f) {
            this.lastDimWidth = width;
            this.lastDimHeight = height;
            this.refreshDimensions();
        }
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        double halfW = Math.max(this.getBbWidth() * 0.5, getSpriteWidthBlocks() * 0.5) + 0.5;
        double height = Math.max(this.getBbHeight(), getSpriteHeightBlocks()) + 0.5;
        double x = this.getX();
        double y = this.getY();
        double z = this.getZ();
        return new AABB(x - halfW, y - 0.5, z - halfW, x + halfW, y + height, z + halfW);
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        double dx = x - this.getX();
        double dy = y - this.getY();
        double dz = z - this.getZ();
        if (steps <= 0 || (dx * dx + dy * dy + dz * dz) > LERP_SNAP_DIST_SQ) {
            snapToPosition(x, y, z, yRot);
            return;
        }
        this.lerpX = x;
        this.lerpY = y;
        this.lerpZ = z;
        this.lerpYRot = yRot;
        this.lerpSteps = steps;
    }

    private void snapToPosition(double x, double y, double z, float yRot) {
        this.setPos(x, y, z);
        this.xo = x;
        this.yo = y;
        this.zo = z;
        this.xOld = x;
        this.yOld = y;
        this.zOld = z;
        this.setYRot(yRot);
        this.yRotO = yRot;
        this.lerpSteps = 0;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide()) {
            tickClientInterpolation();
            return;
        }
        tickServer();
    }

    private void tickClientInterpolation() {
        if (this.lerpSteps > 0) {
            double dx = this.lerpX - this.getX();
            double dy = this.lerpY - this.getY();
            double dz = this.lerpZ - this.getZ();
            if ((dx * dx + dy * dy + dz * dz) > LERP_SNAP_DIST_SQ) {
                snapToPosition(this.lerpX, this.lerpY, this.lerpZ, (float) this.lerpYRot);
                return;
            }
            double nx = this.getX() + dx / this.lerpSteps;
            double ny = this.getY() + dy / this.lerpSteps;
            double nz = this.getZ() + dz / this.lerpSteps;
            double yawDelta = Mth.wrapDegrees(this.lerpYRot - this.getYRot());
            this.setYRot(this.getYRot() + (float) (yawDelta / this.lerpSteps));
            this.lerpSteps--;
            this.setPos(nx, ny, nz);
        }
    }

    private void tickServer() {
        if (this.attackCooldown > 0) {
            this.attackCooldown--;
        }
        if (this.jumpCooldown > 0) {
            this.jumpCooldown--;
        }
        if (this.tauntCooldown > 0) {
            this.tauntCooldown--;
        }
        if (this.repathCooldown > 0) {
            this.repathCooldown--;
        }
        refreshDimensionsIfNeeded();

        ServerLevel serverLevel = (ServerLevel) this.level();
        Vec3 vel = this.getDeltaMovement();
        double vx = vel.x;
        double vy = vel.y;
        double vz = vel.z;

        ServerPlayer target = isChaseEnabled()
                ? findNearestSurvivalTarget(serverLevel, getChaseRange())
                : null;
        boolean chasingNow = target != null;
        if (chasingNow != isChasing()) {
            this.entityData.set(DATA_CHASING, chasingNow);
        }

        if (target != null) {
            double directDx = target.getX() - this.getX();
            double directDz = target.getZ() - this.getZ();
            double directHorizDistSq = directDx * directDx + directDz * directDz;

            // Track stuck progress so corner/doorframe snags trigger immediate repathing
            double movedSq = (this.getX() - this.lastProgressX) * (this.getX() - this.lastProgressX)
                    + (this.getY() - this.lastProgressY) * (this.getY() - this.lastProgressY)
                    + (this.getZ() - this.lastProgressZ) * (this.getZ() - this.lastProgressZ);
            if (movedSq >= 0.0324) { // >= 0.18 blocks
                this.lastProgressX = this.getX();
                this.lastProgressY = this.getY();
                this.lastProgressZ = this.getZ();
                this.stuckTicks = 0;
            } else {
                this.stuckTicks++;
            }

            double targetMovedSq = (target.getX() - this.lastPathTargetX) * (target.getX() - this.lastPathTargetX)
                    + (target.getY() - this.lastPathTargetY) * (target.getY() - this.lastPathTargetY)
                    + (target.getZ() - this.lastPathTargetZ) * (target.getZ() - this.lastPathTargetZ);
            boolean pathMissing = this.currentPath == null
                    || this.currentPath.isEmpty()
                    || this.pathNodeIndex >= this.currentPath.waypoints().size();
            boolean needRepath = this.repathCooldown <= 0
                    || pathMissing
                    || (targetMovedSq > 5.0 && this.repathCooldown <= 5)
                    || this.stuckTicks == 14;

            if (needRepath) {
                this.currentPath = NextbotPathfinder.findPath(
                        NextbotPathfinder.fromLevel(serverLevel),
                        this.getX(), this.getY(), this.getZ(),
                        target.getX(), target.getY(), target.getZ(),
                        this.getBbWidth(), this.getBbHeight(),
                        canJump(), getJumpPower(),
                        NextbotPathfinder.DEFAULT_MAX_NODES
                );
                this.pathNodeIndex = 0;
                this.lastPathTargetX = target.getX();
                this.lastPathTargetY = target.getY();
                this.lastPathTargetZ = target.getZ();
                // Repath more frequently when close to the target or following a partial path
                this.repathCooldown = directHorizDistSq <= 144.0 ? 8 : 14;
            }

            double steerX = target.getX();
            double steerY = target.getY();
            double steerZ = target.getZ();
            boolean waypointRequiresJump = false;

            if (this.currentPath != null && !this.currentPath.isEmpty()) {
                double arrivalRadius = Math.max(0.65, this.getBbWidth() * 0.78);
                this.pathNodeIndex = NextbotPathfinder.advanceWaypointIndex(
                        this.currentPath.waypoints(),
                        this.pathNodeIndex,
                        this.getX(), this.getY(), this.getZ(),
                        arrivalRadius
                );
                if (this.pathNodeIndex < this.currentPath.waypoints().size()) {
                    NextbotPathfinder.Waypoint wp = this.currentPath.waypoints().get(this.pathNodeIndex);
                    boolean onFinalDirect = !this.currentPath.partial()
                            && this.pathNodeIndex == this.currentPath.waypoints().size() - 1;
                    if (!onFinalDirect || wp.requiresJump()) {
                        steerX = wp.x();
                        steerY = wp.y();
                        steerZ = wp.z();
                        waypointRequiresJump = wp.requiresJump();
                    }
                }
            }

            double steerDx = steerX - this.getX();
            double steerDz = steerZ - this.getZ();
            double steerHorizDistSq = steerDx * steerDx + steerDz * steerDz;

            // Keep GMod ice-like drift, adding slight traction only if wedged on a doorframe/corner
            double accel = this.onGround()
                    ? (this.stuckTicks >= 10 ? 0.22 : GROUND_ACCEL_FACTOR)
                    : AIR_ACCEL_FACTOR;
            double[] steered = computeHorizontalSteering(
                    this.getX(), this.getZ(),
                    steerX, steerZ,
                    vx, vz,
                    getSpeed(),
                    accel
            );
            vx = steered[0];
            vz = steered[1];

            if (steerHorizDistSq > 1.0e-4) {
                float targetYaw = Mth.wrapDegrees((float) (Mth.atan2(steerDz, steerDx) * (180.0 / Math.PI)) - 90.0f);
                this.setYRot(targetYaw);
                this.yRotO = targetYaw;
            }

            // Buoyancy in water so Nextbots cross rivers smoothly and climb out onto banks
            if (this.isInWater() && (steerY > this.getY() - 0.25 || this.horizontalCollision)) {
                vy = Math.max(vy + 0.075, 0.14);
            }

            double closeReach = Math.max(1.8, getSpriteWidthBlocks() * 0.55 + 0.6);
            double closeReachSq = closeReach * closeReach;
            boolean pathJumpNow = waypointRequiresJump
                    && canJump()
                    && this.onGround()
                    && this.jumpCooldown <= 0
                    && steerHorizDistSq <= 4.84;
            boolean unstuckHop = this.stuckTicks >= 24
                    && canJump()
                    && this.onGround()
                    && this.jumpCooldown <= 0
                    && this.distanceToSqr(target) > closeReachSq;
            boolean fallbackJump = this.distanceToSqr(target) > closeReachSq && shouldJumpToward(
                    canJump(),
                    this.onGround(),
                    this.horizontalCollision,
                    this.minorHorizontalCollision,
                    this.getY(),
                    target.getY(),
                    target.onGround(),
                    directHorizDistSq,
                    closeReachSq,
                    this.jumpCooldown
            );
            if (pathJumpNow || unstuckHop || fallbackJump) {
                vy = getJumpPower();
                this.jumpCooldown = JUMP_COOLDOWN_TICKS;
                this.hasImpulse = true;
                if (unstuckHop) {
                    this.stuckTicks = 0;
                }
                this.entityData.set(DATA_JUMP_NONCE, getJumpEventNonce() + 1);
            }

            if (this.tauntCooldown <= 0) {
                this.entityData.set(DATA_TAUNT_NONCE, getTauntEventNonce() + 1);
                this.tauntCooldown = 120 + this.random.nextInt(140);
            }

            if (isAttackEnabled() && getAttackDamage() > 0.0f && this.attackCooldown <= 0) {
                double reach = Math.max(1.1, getSpriteWidthBlocks() * 0.55);
                if (this.distanceToSqr(target) <= reach * reach) {
                    attackTarget(target, directDx, directDz, directHorizDistSq);
                }
            }
        } else {
            this.currentPath = null;
            this.pathNodeIndex = 0;
            this.repathCooldown = 0;
            this.stuckTicks = 0;
            double drag = this.onGround() ? GROUND_FRICTION : AIR_DRAG;
            vx *= drag;
            vz *= drag;
            if (Math.abs(vx) < 1.0e-4) {
                vx = 0.0;
            }
            if (Math.abs(vz) < 1.0e-4) {
                vz = 0.0;
            }
            if (this.tauntCooldown < 40) {
                this.tauntCooldown = 40;
            }
        }

        if (!this.isNoGravity()) {
            vy -= GRAVITY_PER_TICK;
        }
        vy = Math.max(-TERMINAL_FALL_SPEED, vy * VERTICAL_DRAG);

        double prevX = this.getX();
        double prevZ = this.getZ();
        this.stuckSpeedMultiplier = Vec3.ZERO;
        this.isInPowderSnow = false;
        this.setDeltaMovement(vx, vy, vz);
        this.move(MoverType.SELF, this.getDeltaMovement());
        Vec3 postMoveVel = this.getDeltaMovement();
        Vec3 preserved = preserveUnblockedHorizontalVelocity(
                vx, vz,
                this.getX() - prevX,
                this.getZ() - prevZ,
                postMoveVel.y
        );
        this.setDeltaMovement(preserved);
        this.stuckSpeedMultiplier = Vec3.ZERO;
        this.isInPowderSnow = false;
        this.hasImpulse = false;

        if (this.getY() < serverLevel.getMinBuildHeight() - 64) {
            this.discard();
        } else {
            NextbotChunkTickets.update(serverLevel, this.getUUID(), this.chunkPosition(), isChaseEnabled());
        }
    }

    /**
     * Preserves intended horizontal velocity on any axis that was not physically blocked by a wall
     * during {@link Entity#move(MoverType, Vec3)}, neutralizing block-based slowdowns (slime, honey,
     * soul sand, powder snow, cobwebs, modded slowing blocks).
     */
    public static Vec3 preserveUnblockedHorizontalVelocity(
            double intendedVx,
            double intendedVz,
            double movedX,
            double movedZ,
            double postMoveVy
    ) {
        double safeVy = Double.isFinite(postMoveVy) ? postMoveVy : 0.0;
        double safeVx = (Double.isFinite(intendedVx) && Double.isFinite(movedX) && Mth.equal(intendedVx, movedX))
                ? intendedVx
                : 0.0;
        double safeVz = (Double.isFinite(intendedVz) && Double.isFinite(movedZ) && Mth.equal(intendedVz, movedZ))
                ? intendedVz
                : 0.0;
        return new Vec3(safeVx, safeVy, safeVz);
    }

    @Override
    public void makeStuckInBlock(BlockState state, Vec3 motionMultiplier) {
        // Ignore cobwebs, powder snow, sweet berry bushes, honey sides, and modded slow traps.
        this.stuckSpeedMultiplier = Vec3.ZERO;
    }

    @Override
    protected float getBlockSpeedFactor() {
        return 1.0f;
    }

    @Override
    protected float getBlockJumpFactor() {
        return 1.0f;
    }

    @Override
    public boolean isSteppingCarefully() {
        return true;
    }

    @Override
    public boolean isSuppressingBounce() {
        return true;
    }

    @Override
    public boolean canFreeze() {
        return false;
    }

    @Override
    public void setIsInPowderSnow(boolean isInPowderSnow) {
        this.isInPowderSnow = false;
    }

    @Override
    public boolean isPushedByFluid() {
        return false;
    }

    @Override
    public Component getName() {
        Component custom = this.getCustomName();
        if (custom != null) {
            return custom;
        }
        String id = getNextbotId();
        NextbotDefinition def = !id.isBlank() ? NextbotCatalog.getInstance().findById(id) : null;
        String resolved = resolveDisplayName(id, def);
        return resolved != null ? Component.literal(resolved) : super.getName();
    }

    /**
     * Resolves a human-readable killer/display name from the catalog definition or sanitized Nextbot ID.
     * Returns {@code null} when neither provides a name so callers can fall back to {@code super.getName()}.
     */
    public static @Nullable String resolveDisplayName(@Nullable String nextbotId, @Nullable NextbotDefinition def) {
        if (def != null && def.displayName() != null && !def.displayName().isBlank()) {
            return def.displayName().trim();
        }
        String cleaned = NextbotConfig.sanitizeId(nextbotId);
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.startsWith("nextbot_")) {
            cleaned = cleaned.substring("nextbot_".length());
        } else if (cleaned.startsWith("npc_")) {
            cleaned = cleaned.substring("npc_".length());
        } else if (cleaned.startsWith("nb_")) {
            cleaned = cleaned.substring("nb_".length());
        }
        String[] parts = cleaned.split("[_\\-]+");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                out.append(part.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return out.length() > 0 ? out.toString() : null;
    }

    private void attackTarget(ServerPlayer target, double dx, double dz, double horizDistSq) {
        float damage = getAttackDamage();
        // Pass this entity as causing/direct source so death.attack.mob formats "<player> was slain by <nextbot>".
        target.hurt(this.damageSources().source(DamageTypes.MOB_ATTACK, this), damage);
        double norm = horizDistSq > 1.0e-6 ? Math.sqrt(horizDistSq) : 1.0;
        double knockX = horizDistSq > 1.0e-6 ? (dx / norm) * 0.55 : 0.0;
        double knockZ = horizDistSq > 1.0e-6 ? (dz / norm) * 0.55 : 0.0;
        target.push(knockX, 0.28, knockZ);
        target.hurtMarked = true;
        this.attackCooldown = ATTACK_COOLDOWN_TICKS;
    }

    private @Nullable ServerPlayer findNearestSurvivalTarget(ServerLevel level, float chaseRange) {
        double maxDistSq = (double) chaseRange * (double) chaseRange;
        double bestDistSq = maxDistSq;
        ServerPlayer nearest = null;
        for (ServerPlayer player : level.players()) {
            boolean isSurvival = player.gameMode != null
                    && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL;
            if (!isSurvivalTargetable(player.isAlive(), player.isRemoved(), isSurvival)) {
                continue;
            }
            double distSq = this.distanceToSqr(player);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                nearest = player;
            }
        }
        return nearest;
    }

    /**
     * Spawns brief poof particles and sound, then discards this Nextbot entity.
     */
    public void despawnWithEffect() {
        if (this.level() instanceof ServerLevel serverLevel) {
            double cy = this.getY() + this.getBbHeight() * 0.5;
            serverLevel.sendParticles(ParticleTypes.POOF, this.getX(), cy, this.getZ(), 14, 0.3, 0.5, 0.3, 0.05);
            serverLevel.playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.ITEM_FRAME_REMOVE_ITEM, SoundSource.NEUTRAL, 0.9f, 0.9f);
        }
        this.discard();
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
    public void remove(RemovalReason reason) {
        if (!this.level().isClientSide()
                && this.level() instanceof ServerLevel serverLevel
                && (reason.shouldDestroy() || reason == RemovalReason.CHANGED_DIMENSION)) {
            NextbotChunkTickets.release(serverLevel, this.getUUID());
        }
        super.remove(reason);
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSq) {
        return distanceSq <= MAX_RENDER_DIST * MAX_RENDER_DIST;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (stack.getItem() instanceof GModNextbotSpawnerItem || stack.getItem() instanceof GModModelEditorItem) {
            if (this.level().isClientSide()) {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.openNextbotConfigScreen(this.getId());
                }
            }
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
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
            boolean toolSneakRemove = player.isShiftKeyDown()
                    && (isRemovalTool(player.getMainHandItem()) || isRemovalTool(player.getOffhandItem()));
            if (toolSneakRemove || player.getAbilities().instabuild) {
                despawnWithEffect();
                return true;
            }
        }
        if (source.getEntity() != null) {
            Vec3 push = this.position().subtract(source.getEntity().position());
            double hLen = Math.hypot(push.x, push.z);
            if (hLen > 1.0e-4) {
                double strength = Math.min(1.2, 0.45 + amount * 0.08);
                this.push((push.x / hLen) * strength, 0.22, (push.z / hLen) * strength);
                return true;
            }
        }
        return false;
    }

    private static boolean isRemovalTool(ItemStack stack) {
        return stack.getItem() instanceof GModNextbotSpawnerItem
                || stack.getItem() instanceof GModModelEditorItem
                || stack.getItem() instanceof GModToolgunItem;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains(TAG_CONFIG, Tag.TAG_COMPOUND)) {
            setNextbotConfig(NextbotConfig.fromTag(tag.getCompound(TAG_CONFIG)));
        } else {
            setNextbotConfig(NextbotConfig.fromTag(tag));
        }
        this.ownerUuid = tag.hasUUID(TAG_OWNER_UUID) ? tag.getUUID(TAG_OWNER_UUID) : null;
        this.refreshDimensions();
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put(TAG_CONFIG, getNextbotConfig().toTag());
        if (this.ownerUuid != null) {
            tag.putUUID(TAG_OWNER_UUID, this.ownerUuid);
        }
    }
}
