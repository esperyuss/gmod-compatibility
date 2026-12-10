package com.gmodmodels.client.input;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.api.IGModModelEntity;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.common.gravity.GravityBeamTracker;
import com.gmodmodels.common.gravity.GravityGunPhysics;
import com.gmodmodels.common.physics.ModelPhysicsAnalyzer;
import com.gmodmodels.common.ragdoll.MobRagdollManager;
import com.gmodmodels.source.model.LoadedSourceModel;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Client-side predictive spring smoothing for entities held by the Gravity / Physics Gun,
 * preventing server-tick packet jitter and rubber-banding.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class GravityClientSmoothing {
    private static final class ClientHoldState {
        Vec3 pos;
        final GravityGunPhysics.CatapultTracker tracker;

        ClientHoldState(Vec3 pos, Vec3 desiredPos) {
            this.pos = pos;
            this.tracker = new GravityGunPhysics.CatapultTracker(pos, desiredPos);
        }
    }

    private static final Map<Integer, ClientHoldState> SMOOTH_STATES = new HashMap<>();

    private GravityClientSmoothing() {
    }

    public static float getBeamTension(int entityId) {
        ClientHoldState state = SMOOTH_STATES.get(entityId);
        return state != null ? state.tracker.getBeamTension() : 0.0f;
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        Map<UUID, GravityBeamTracker.BeamState> beams = GravityBeamTracker.snapshot();
        if (mc.level == null || beams.isEmpty()) {
            SMOOTH_STATES.clear();
            return;
        }

        Set<Integer> activeIds = new HashSet<>(beams.size());
        for (Map.Entry<UUID, GravityBeamTracker.BeamState> entry : beams.entrySet()) {
            Player holder = mc.level.getPlayerByUUID(entry.getKey());
            GravityBeamTracker.BeamState beam = entry.getValue();
            Entity target = mc.level.getEntity(beam.targetEntityId());
            if (holder == null || target == null || target.isRemoved()) {
                continue;
            }

            activeIds.add(target.getId());
            Vec3 desiredFeet = GravityGunPhysics.computeHoldTargetFeet(
                    mc.level, holder, target, beam.holdDistance(), 1.0f);
            ClientHoldState state = SMOOTH_STATES.get(target.getId());
            if (state == null) {
                state = new ClientHoldState(target.position(), desiredFeet);
                SMOOTH_STATES.put(target.getId(), state);
            }

            Vec3 prevPos = state.pos;
            float mass = resolveMass(target);
            Vec3 step = state.tracker.stepSpring(prevPos, desiredFeet, mass);
            Vec3 nextPos = prevPos.add(step);
            if (nextPos.distanceToSqr(target.position()) > 16.0) {
                nextPos = nextPos.lerp(target.position(), 0.5);
            }
            state.tracker.recordAchievedStep(nextPos.subtract(prevPos), desiredFeet);
            state.pos = nextPos;

            target.xo = prevPos.x;
            target.yo = prevPos.y;
            target.zo = prevPos.z;
            target.xOld = prevPos.x;
            target.yOld = prevPos.y;
            target.zOld = prevPos.z;
            target.setPos(nextPos.x, nextPos.y, nextPos.z);
            target.setDeltaMovement(Vec3.ZERO);
            target.fallDistance = 0.0f;
        }

        SMOOTH_STATES.keySet().retainAll(activeIds);
    }

    private static float resolveMass(Entity target) {
        if (target instanceof IGModModelEntity modelEntity) {
            ModelAppearanceConfig cfg = modelEntity.getAppearance();
            ISourceModelManager mgr = SourceModelRegistry.get();
            LoadedSourceModel model = (mgr != null && cfg.isActive()) ? mgr.getOrLoad(cfg.modelId()) : null;
            if (model != null) {
                return ModelPhysicsAnalyzer.analyze(model, cfg.bodygroups(), cfg.yawOffsetDeg())
                        .scaled(cfg.scale())
                        .mass();
            }
        }
        if (MobRagdollManager.isRagdollSupported(target)) {
            return MobRagdollManager.estimateMass(target);
        }
        return 4.0f;
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        SMOOTH_STATES.clear();
    }
}
