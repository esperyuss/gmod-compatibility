package com.gmodmodels.common.entity;

import com.gmodmodels.animation.SkeletonSolver;
import com.gmodmodels.animation.ValveBipedMapper;
import com.gmodmodels.animation.ValveBipedMapper.MappedSkeleton;
import com.gmodmodels.animation.ValveBipedMapper.ValveBipedBone;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.registry.ModAttachments;
import com.gmodmodels.common.weapon.WeaponProjectileSpec;
import com.gmodmodels.common.weapon.WeaponProjectileSpec.ProjectileKind;
import com.gmodmodels.common.weapon.WeaponShotOrigin;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Custom Source/GMod ranged weapon projectile supporting addon-provided {@code .mdl} projectiles
 * (e.g. Far Cry rockets/grenades, TFA projectiles) as well as default 3D bullets, buckshot pellets,
 * rockets, grenades, bolts, and energy bolts.
 *
 * <p>100% dedicated-server safe (zero client, LWJGL, or Blaze3D imports).
 */
public class GModProjectileEntity extends Projectile {
    private static final EntityDataAccessor<String> DATA_MODEL_ID =
            SynchedEntityData.defineId(GModProjectileEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Byte> DATA_KIND =
            SynchedEntityData.defineId(GModProjectileEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Float> DATA_MODEL_SCALE =
            SynchedEntityData.defineId(GModProjectileEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_EXPLOSIVE =
            SynchedEntityData.defineId(GModProjectileEntity.class, EntityDataSerializers.BOOLEAN);

    // 0 disables the visual offset when an obstruction forced a shorter spawn.
    private static final EntityDataAccessor<Byte> DATA_LAUNCH_HAND =
            SynchedEntityData.defineId(GModProjectileEntity.class, EntityDataSerializers.BYTE);
    // Visual convergence distance only. The client must not repeat the raycast after the player turns.
    private static final EntityDataAccessor<Float> DATA_AIM_DISTANCE =
            SynchedEntityData.defineId(GModProjectileEntity.class, EntityDataSerializers.FLOAT);

    private static final String NBT_MODEL_ID = "ModelId";
    private static final String NBT_KIND = "Kind";
    private static final String NBT_MODEL_SCALE = "ModelScale";
    private static final String NBT_EXPLOSIVE = "Explosive";
    private static final String NBT_DAMAGE = "Damage";
    private static final String NBT_GRAVITY = "Gravity";
    private static final String NBT_EXPLOSION_RADIUS = "ExplosionRadius";
    private static final String NBT_MAX_AGE = "MaxAge";
    private static final double CROSSHAIR_AIM_RANGE = 64.0;
    private static final double MIN_AIM_CONVERGENCE_DOT = 0.25;
    private static final Map<LoadedSourceModel, Float> MODEL_SHOULDER_Y_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private float damage = 4.0f;
    private float gravity = 0.008f;
    private float explosionRadius = 0.0f;
    private int maxAgeTicks = 80;
    private boolean hitHandled;
    private @Nullable Vec3 trackingStart;

    public GModProjectileEntity(EntityType<? extends GModProjectileEntity> entityType, Level level) {
        super(entityType, level);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(DATA_MODEL_ID, "");
        builder.define(DATA_KIND, (byte) ProjectileKind.BULLET.ordinal());
        builder.define(DATA_MODEL_SCALE, 1.0f);
        builder.define(DATA_EXPLOSIVE, false);
        builder.define(DATA_LAUNCH_HAND, (byte) 0);
        builder.define(DATA_AIM_DISTANCE, 0.0f);
    }

    public float getAimDistance() {
        return this.entityData.get(DATA_AIM_DISTANCE);
    }

    @Override
    public void recreateFromPacket(ClientboundAddEntityPacket packet) {
        super.recreateFromPacket(packet);
        // A movement update can replace both interpolation endpoints before the first rendered frame.
        trackingStart = position();
    }

    public Vec3 getTrackingStart() {
        return trackingStart != null ? trackingStart : new Vec3(xOld, yOld, zOld);
    }

    public @Nullable InteractionHand visibleLaunchHand() {
        return switch (this.entityData.get(DATA_LAUNCH_HAND)) {
            case 1 -> InteractionHand.MAIN_HAND;
            case 2 -> InteractionHand.OFF_HAND;
            default -> null;
        };
    }

    public String getProjectileModelId() {
        return this.entityData.get(DATA_MODEL_ID);
    }

    public ProjectileKind getProjectileKind() {
        return ProjectileKind.byOrdinal(this.entityData.get(DATA_KIND) & 0xFF);
    }

    public float getModelScale() {
        float scale = this.entityData.get(DATA_MODEL_SCALE);
        return Float.isFinite(scale) && scale > 0.05f ? scale : 1.0f;
    }

    public boolean isExplosive() {
        return this.entityData.get(DATA_EXPLOSIVE);
    }

    public float getDamage() {
        return this.damage;
    }

    /**
     * Applies resolved {@link WeaponProjectileSpec} attributes and per-projectile damage.
     */
    public void configure(@Nullable WeaponProjectileSpec spec, float perProjectileDamage) {
        WeaponProjectileSpec resolved = spec != null ? spec : WeaponProjectileSpec.DEFAULT_BULLET;
        this.entityData.set(DATA_MODEL_ID, resolved.projectileModelId());
        this.entityData.set(DATA_KIND, (byte) resolved.kind().ordinal());
        this.entityData.set(DATA_MODEL_SCALE, resolved.modelScale());
        this.entityData.set(DATA_EXPLOSIVE, resolved.explosive());

        this.damage = Float.isFinite(perProjectileDamage) && perProjectileDamage > 0.0f
                ? Math.min(200.0f, perProjectileDamage)
                : 4.0f;
        this.gravity = resolved.gravity();
        this.explosionRadius = resolved.explosionRadius();
        this.maxAgeTicks = (resolved.explosive() || resolved.kind() == ProjectileKind.BOLT) ? 160 : 80;
        this.addTag(GModWeaponItem.RAPID_ARROW_TAG);
    }

    /**
     * Resolves the bind-pose shoulder height (in meters above ground {@code Y=0} at {@code scale=1.0})
     * for an equipped Source playermodel, falling back to hull proportion when no shoulder bone exists.
     */
    public static float resolveModelShoulderHeight(@Nullable LoadedSourceModel model) {
        if (model == null) {
            return Float.NaN;
        }
        Float cached = MODEL_SHOULDER_Y_CACHE.get(model);
        if (cached != null) {
            return cached;
        }
        float resolved = Float.NaN;
        List<SourceBone> bones = model.bones();
        if (!bones.isEmpty()) {
            MappedSkeleton rig = ValveBipedMapper.mapSkeleton(bones);
            ValveBipedBone[] candidates = {
                    ValveBipedBone.R_UPPERARM,
                    ValveBipedBone.L_UPPERARM,
                    ValveBipedBone.SPINE4,
                    ValveBipedBone.SPINE2
            };
            for (ValveBipedBone slot : candidates) {
                int idx = rig.indexOf(slot);
                if (idx >= 0) {
                    float y = computeSingleBoneWorldY(model, idx);
                    if (Float.isFinite(y) && y > 0.15f) {
                        resolved = y;
                        break;
                    }
                }
            }
        }
        if (!Float.isFinite(resolved)) {
            float hullH = model.hullMax().y - model.hullMin().y;
            if (Float.isFinite(hullH) && hullH > 0.2f) {
                resolved = hullH * 0.65f;
            }
        }
        MODEL_SHOULDER_Y_CACHE.put(model, resolved);
        return resolved;
    }

    private static float computeSingleBoneWorldY(LoadedSourceModel model, int boneIdx) {
        List<SourceBone> bones = model.bones();
        int count = bones.size();
        if (boneIdx < 0 || boneIdx >= count) {
            return Float.NaN;
        }
        List<Integer> chain = new ArrayList<>(12);
        boolean[] visited = new boolean[count];
        int cur = boneIdx;
        while (cur >= 0 && cur < count && !visited[cur]) {
            visited[cur] = true;
            chain.add(cur);
            int p = bones.get(cur).parentIndex();
            if (p == cur) {
                break;
            }
            cur = p;
        }
        Matrix4f mat = SkeletonSolver.computeRootBasis(model.rootYawOffsetDeg(), model.recommendedScale());
        for (int i = chain.size() - 1; i >= 0; i--) {
            SourceBone b = bones.get(chain.get(i));
            Quaternionf q = new Quaternionf(b.restQuat());
            if (!Float.isFinite(q.x) || !Float.isFinite(q.y) || !Float.isFinite(q.z)
                    || !Float.isFinite(q.w) || q.lengthSquared() < 1.0e-10f) {
                q.identity();
            } else {
                q.normalize();
            }
            mat.mul(new Matrix4f().translationRotate(b.restPos(), q));
        }
        return mat.m31();
    }

    /**
     * Computes the third-person firearm/muzzle pivot height in blocks above {@code shooter.getY()}
     * from the active Source playermodel shoulder height (or vanilla fallback) and scale.
     */
    public static float computeGunPivotHeight(
            float modelShoulderY,
            float bbHeight,
            float eyeHeight,
            float modelScale,
            boolean crouching,
            boolean hasActiveSourceModel
    ) {
        float safeBb = Float.isFinite(bbHeight) && bbHeight > 0.2f ? bbHeight : 1.8f;
        float safeEye = Float.isFinite(eyeHeight) && eyeHeight > 0.2f ? eyeHeight : 1.62f;
        float safeScale = Float.isFinite(modelScale) && modelScale > 0.05f ? modelScale : 1.0f;

        if (hasActiveSourceModel) {
            float rawY = (Float.isFinite(modelShoulderY) && modelShoulderY > 0.15f)
                    ? modelShoulderY * safeScale * (crouching ? 0.78f : 0.96f)
                    : safeBb * (crouching ? 0.56f : 0.68f) * safeScale;
            float maxY = (safeScale <= 1.05f)
                    ? Math.max(0.35f, safeEye - 0.10f)
                    : Math.min(6.0f, Math.max(safeEye - 0.10f, rawY));
            return Mth.clamp(rawY, 0.25f, maxY);
        }

        float rawY = crouching ? (safeEye - 0.22f) : (safeEye - 0.28f);
        return Mth.clamp(rawY, 0.25f, Math.max(0.35f, safeEye - 0.08f));
    }

    public void launchFrom(LivingEntity shooter, float speed, float spreadDeg) {
        launchFrom(shooter, InteractionHand.MAIN_HAND, speed, spreadDeg);
    }

    public void launchFrom(LivingEntity shooter, @Nullable InteractionHand hand, float speed, float spreadDeg) {
        InteractionHand used = hand != null ? hand : InteractionHand.MAIN_HAND;
        launch(computeLaunch(shooter, used, GModWeaponItem.getConfig(shooter.getItemInHand(used))), speed, spreadDeg);
    }

    /** All pellets in a shot share a pose and target. Spread is still sampled per entity. */
    public record Launch(Vec3 position, Vec3 direction, @Nullable InteractionHand visibleHand, float aimDistance) {
        public Launch(Vec3 position, Vec3 direction, @Nullable InteractionHand visibleHand) {
            this(position, direction, visibleHand, (float) CROSSHAIR_AIM_RANGE);
        }
    }

    public static Launch computeLaunch(LivingEntity shooter, InteractionHand hand, GModWeaponConfig weapon) {
        Vec3 look = shooter.getLookAngle().normalize();
        boolean rightHand = (hand == InteractionHand.MAIN_HAND) == (shooter.getMainArm() == HumanoidArm.RIGHT);
        ModelAppearanceConfig appearance = shooter instanceof Player player
                ? ModAttachments.getPlayerAppearance(player) : ModelAppearanceConfig.DEFAULT;
        ISourceModelManager manager = SourceModelRegistry.get();
        LoadedSourceModel playerModel = appearance.isActive() && manager != null
                ? manager.getOrLoad(appearance.modelId()) : null;
        float modelScale = appearance.isActive() ? appearance.scale() : 1.0f;
        float gunY = computeGunPivotHeight(
                resolveModelShoulderHeight(playerModel), shooter.getBbHeight(), shooter.getEyeHeight(),
                modelScale, shooter.isCrouching(), appearance.isActive());
        Vec3 pivotPos = shooter.position().add(0.0, gunY, 0.0);
        Vec3 rawMuzzle = manager != null && weapon.isConfigured()
                ? WeaponShotOrigin.resolve(shooter, rightHand, weapon, manager, appearance, playerModel) : null;
        if (rawMuzzle == null) {
            // With no usable model, use yaw for the lateral axis even when looking vertically.
            Vec3 right = Vec3.directionFromRotation(0.0f, shooter.getYRot() + 90.0f);
            float scale = Mth.clamp(modelScale, 0.45f, 2.5f);
            rawMuzzle = pivotPos.add(look.scale(0.58 * scale)).add(right.scale((rightHand ? 0.18 : -0.18) * scale));
        }

        Level level = shooter.level();
        BlockHitResult muzzleClip = level.clip(new ClipContext(
                pivotPos,
                rawMuzzle,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                shooter
        ));
        Vec3 spawnPos = (muzzleClip.getType() == HitResult.Type.BLOCK)
                ? pivotPos.lerp(muzzleClip.getLocation(), 0.85)
                : rawMuzzle;

        // Long world models can extend past a point-blank target. Keep the start on its near side.
        EntityHitResult close = ProjectileUtil.getEntityHitResult(
                level, shooter, pivotPos, spawnPos, new AABB(pivotPos, spawnPos).inflate(0.3),
                e -> e.canBeHitByProjectile() && !e.isPassengerOfSameVehicle(shooter)
                        && !(e instanceof GModProjectileEntity), 0.3f);
        if (close != null) {
            spawnPos = pivotPos.lerp(close.getLocation(), 0.85);
        }

        Vec3 eyePos = shooter.getEyePosition();
        Vec3 aimEnd = eyePos.add(look.scale(CROSSHAIR_AIM_RANGE));
        BlockHitResult blockTarget = level.clip(new ClipContext(
                eyePos,
                aimEnd,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                shooter
        ));
        if (blockTarget.getType() == HitResult.Type.BLOCK) {
            aimEnd = blockTarget.getLocation();
        }
        EntityHitResult entityTarget = ProjectileUtil.getEntityHitResult(
                level,
                shooter,
                eyePos,
                aimEnd,
                new AABB(eyePos, aimEnd).inflate(1.0),
                e -> !e.isSpectator() && e.isPickable() && e != shooter && !(e instanceof GModProjectileEntity),
                0.3f
        );
        if (entityTarget != null) {
            aimEnd = entityTarget.getLocation();
        }

        Vec3 toTarget = aimEnd.subtract(spawnPos);
        boolean converge = toTarget.lengthSqr() > 1.0e-4 && toTarget.dot(look) > MIN_AIM_CONVERGENCE_DOT;
        Vec3 aimDir = converge ? toTarget.normalize() : look;

        boolean clipped = muzzleClip.getType() == HitResult.Type.BLOCK || close != null;
        return new Launch(spawnPos, aimDir, clipped ? null : hand,
                (float) (converge ? toTarget.length() : CROSSHAIR_AIM_RANGE));
    }

    public void launch(Launch launch, float speed, float spreadDeg) {
        this.entityData.set(DATA_LAUNCH_HAND, (byte) (launch.visibleHand() == null ? 0
                : launch.visibleHand() == InteractionHand.MAIN_HAND ? 1 : 2));
        if (launch.visibleHand() != null && getProjectileKind().isBullet()) {
            this.entityData.set(DATA_AIM_DISTANCE, launch.aimDistance());
        }
        this.setPos(launch.position());
        Vec3 direction = launch.direction();
        this.shoot(direction.x, direction.y, direction.z, speed, spreadDeg);
        updateRotationFromVelocity();
    }

    @Override
    public void tick() {
        super.tick();

        if (!this.level().isClientSide() && this.tickCount > this.maxAgeTicks) {
            this.discard();
            return;
        }

        HitResult hitResult = ProjectileUtil.getHitResultOnMoveVector(this, this::canHitEntity);
        if (hitResult.getType() != HitResult.Type.MISS && !this.hitHandled) {
            this.onHit(hitResult);
            if (this.isRemoved()) {
                return;
            }
        }

        Vec3 vel = this.getDeltaMovement();
        double nextX = this.getX() + vel.x;
        double nextY = this.getY() + vel.y;
        double nextZ = this.getZ() + vel.z;
        this.setPos(nextX, nextY, nextZ);

        ProjectileKind kind = getProjectileKind();
        if (this.level().isClientSide()) {
            spawnClientTrailParticles(kind, nextX, nextY, nextZ, vel);
        }

        float drag = 1.0f;
        if (this.isInWater()) {
            drag = 0.85f;
        } else if (kind == ProjectileKind.GRENADE || kind == ProjectileKind.BOLT) {
            drag = 0.994f;
        }
        double nextVy = vel.y * drag - this.gravity;
        this.setDeltaMovement(vel.x * drag, nextVy, vel.z * drag);
        updateRotationFromVelocity();
    }

    @Override
    protected boolean canHitEntity(Entity target) {
        if (!super.canHitEntity(target)) {
            return false;
        }
        if (target instanceof GModProjectileEntity) {
            return false;
        }
        return target != this.getOwner() || this.tickCount > 2;
    }

    @Override
    protected void onHitEntity(EntityHitResult result) {
        if (this.level().isClientSide() || this.hitHandled) {
            return;
        }
        this.hitHandled = true;

        Entity target = result.getEntity();
        Entity owner = this.getOwner();
        if (target instanceof LivingEntity living) {
            living.invulnerableTime = 0;
        }
        DamageSource source = this.level().damageSources().thrown(this, owner);
        target.hurt(source, this.damage);

        if (isExplosive() && this.explosionRadius > 0.1f) {
            detonate(result.getLocation(), target);
        } else if (this.level() instanceof ServerLevel sl) {
            Vec3 loc = result.getLocation();
            sl.sendParticles(ParticleTypes.CRIT, loc.x, loc.y, loc.z, 3, 0.06, 0.06, 0.06, 0.08);
        }
        this.discard();
    }

    @Override
    protected void onHitBlock(BlockHitResult result) {
        super.onHitBlock(result);
        if (this.level().isClientSide() || this.hitHandled) {
            return;
        }
        this.hitHandled = true;

        Vec3 hitPos = result.getLocation();
        if (isExplosive() && this.explosionRadius > 0.1f) {
            detonate(hitPos, null);
        } else if (this.level() instanceof ServerLevel sl) {
            BlockState state = this.level().getBlockState(result.getBlockPos());
            if (!state.isAir()) {
                sl.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state),
                        hitPos.x, hitPos.y, hitPos.z, 4, 0.05, 0.05, 0.05, 0.08);
            }
            sl.sendParticles(ParticleTypes.SMOKE, hitPos.x, hitPos.y, hitPos.z, 1, 0.02, 0.02, 0.02, 0.02);
            this.level().playSound(
                    null,
                    hitPos.x,
                    hitPos.y,
                    hitPos.z,
                    SoundEvents.STONE_HIT,
                    SoundSource.BLOCKS,
                    0.30f,
                    1.4f + this.level().getRandom().nextFloat() * 0.3f
            );
        }
        this.discard();
    }

    private void detonate(Vec3 center, @Nullable Entity directTarget) {
        Entity owner = this.getOwner();
        DamageSource expSource = this.level().damageSources().explosion(this, owner);
        this.level().explode(
                this,
                expSource,
                null,
                center.x,
                center.y,
                center.z,
                Math.min(this.explosionRadius, 3.5f),
                false,
                Level.ExplosionInteraction.NONE
        );

        double radius = Math.max(1.5, this.explosionRadius);
        AABB box = new AABB(
                center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius
        );
        List<LivingEntity> nearby = this.level().getEntitiesOfClass(LivingEntity.class, box);
        for (LivingEntity target : nearby) {
            if (target == directTarget || !target.isAlive() || target.isSpectator()) {
                continue;
            }
            double dist = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0).distanceTo(center);
            if (dist > radius) {
                continue;
            }
            double falloff = Math.max(0.15, 1.0 - (dist / radius));
            float splashDamage = (float) (this.damage * 0.85 * falloff);
            if (target == owner) {
                splashDamage *= 0.45f;
            }
            if (splashDamage > 0.25f) {
                target.invulnerableTime = 0;
                target.hurt(expSource, splashDamage);
            }
        }
    }

    private void spawnClientTrailParticles(ProjectileKind kind, double x, double y, double z, Vec3 vel) {
        if (kind == ProjectileKind.ROCKET) {
            this.level().addParticle(ParticleTypes.SMOKE, x, y, z, -vel.x * 0.08, -vel.y * 0.08 + 0.01, -vel.z * 0.08);
            this.level().addParticle(ParticleTypes.FLAME, x, y, z, 0.0, 0.0, 0.0);
        } else if (kind == ProjectileKind.GRENADE) {
            this.level().addParticle(ParticleTypes.SMOKE, x, y, z, 0.0, 0.01, 0.0);
        } else if (kind == ProjectileKind.ENERGY && (this.tickCount % 2 == 0)) {
            this.level().addParticle(ParticleTypes.ELECTRIC_SPARK, x, y, z, 0.0, 0.0, 0.0);
        }
    }

    private void updateRotationFromVelocity() {
        Vec3 vel = this.getDeltaMovement();
        double horiz = Math.hypot(vel.x, vel.z);
        if (horiz > 1.0e-5 || Math.abs(vel.y) > 1.0e-5) {
            float yaw = (float) (Mth.atan2(vel.x, vel.z) * (180.0 / Math.PI));
            float pitch = (float) (Mth.atan2(vel.y, horiz) * (180.0 / Math.PI));
            this.setYRot(yaw);
            this.setXRot(pitch);
            if (this.tickCount == 0) {
                this.yRotO = yaw;
                this.xRotO = pitch;
            }
        }
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        return distanceSqr < 128.0 * 128.0;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains(NBT_MODEL_ID, Tag.TAG_STRING)) {
            this.entityData.set(DATA_MODEL_ID, tag.getString(NBT_MODEL_ID));
        }
        if (tag.contains(NBT_KIND, Tag.TAG_ANY_NUMERIC)) {
            this.entityData.set(DATA_KIND, (byte) ProjectileKind.byOrdinal(tag.getInt(NBT_KIND)).ordinal());
        }
        if (tag.contains(NBT_MODEL_SCALE, Tag.TAG_ANY_NUMERIC)) {
            this.entityData.set(DATA_MODEL_SCALE, tag.getFloat(NBT_MODEL_SCALE));
        }
        if (tag.contains(NBT_EXPLOSIVE)) {
            this.entityData.set(DATA_EXPLOSIVE, tag.getBoolean(NBT_EXPLOSIVE));
        }
        if (tag.contains(NBT_DAMAGE, Tag.TAG_ANY_NUMERIC)) {
            this.damage = tag.getFloat(NBT_DAMAGE);
        }
        if (tag.contains(NBT_GRAVITY, Tag.TAG_ANY_NUMERIC)) {
            this.gravity = tag.getFloat(NBT_GRAVITY);
        }
        if (tag.contains(NBT_EXPLOSION_RADIUS, Tag.TAG_ANY_NUMERIC)) {
            this.explosionRadius = tag.getFloat(NBT_EXPLOSION_RADIUS);
        }
        if (tag.contains(NBT_MAX_AGE, Tag.TAG_ANY_NUMERIC)) {
            this.maxAgeTicks = Math.max(10, tag.getInt(NBT_MAX_AGE));
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString(NBT_MODEL_ID, getProjectileModelId());
        tag.putInt(NBT_KIND, getProjectileKind().ordinal());
        tag.putFloat(NBT_MODEL_SCALE, getModelScale());
        tag.putBoolean(NBT_EXPLOSIVE, isExplosive());
        tag.putFloat(NBT_DAMAGE, this.damage);
        tag.putFloat(NBT_GRAVITY, this.gravity);
        tag.putFloat(NBT_EXPLOSION_RADIUS, this.explosionRadius);
        tag.putInt(NBT_MAX_AGE, this.maxAgeTicks);
    }
}
