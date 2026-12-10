package com.gmodmodels.client.ragdoll;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.animation.RagdollLimbPhysics;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side state tracker & 60+ FPS articulated limb simulator for ragdolled Minecraft mobs.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class ClientMobRagdollController {
    private static final ClientMobRagdollController INSTANCE = new ClientMobRagdollController();

    public static final class ClientRagdollState {
        public final int entityId;
        public boolean held;
        public final Quaternionf prevOrientation = new Quaternionf();
        public final Quaternionf currentOrientation = new Quaternionf();
        public final Quaternionf targetOrientation = new Quaternionf();
        public final Vector3f serverLinearVel = new Vector3f();
        public final Vector3f serverAngularVel = new Vector3f();
        public float supportDownY = 0.5f;
        public float localComY = 0.5f;
        public float prevSupportDownY = 0.5f;
        public float recoveryProgress = 0.0f;

        public final RagdollLimbPhysics.LimbState limbs;
        public long lastFrameNanos = 0L;
        public double lastRenderX;
        public double lastRenderY;
        public double lastRenderZ;
        public boolean hasLastRenderPos = false;
        public long lastSyncTickMs = System.currentTimeMillis();

        ClientRagdollState(int entityId) {
            this.entityId = entityId;
            this.limbs = new RagdollLimbPhysics.LimbState(entityId);
        }

        public Quaternionf getInterpolatedOrientation(float partialTick) {
            Quaternionf from = new Quaternionf(prevOrientation);
            Quaternionf to = currentOrientation;
            if (from.dot(to) < 0.0f) {
                from.set(-from.x, -from.y, -from.z, -from.w);
            }
            return from.slerp(to, Mth.clamp(partialTick, 0.0f, 1.0f)).normalize();
        }

        public float getInterpolatedSupportDownY(float partialTick) {
            return Mth.lerp(Mth.clamp(partialTick, 0.0f, 1.0f), prevSupportDownY, supportDownY);
        }
    }

    private final Map<Integer, ClientRagdollState> states = new ConcurrentHashMap<>();

    private ClientMobRagdollController() {
    }

    public static ClientMobRagdollController getInstance() {
        return INSTANCE;
    }

    public boolean isRagdolled(@Nullable Entity entity) {
        return entity != null && states.containsKey(entity.getId());
    }

    public @Nullable ClientRagdollState getState(@Nullable Entity entity) {
        return entity != null ? states.get(entity.getId()) : null;
    }

    public void onSync(
            int entityId,
            boolean active,
            boolean held,
            float qx, float qy, float qz, float qw,
            float velX, float velY, float velZ,
            float angVelX, float angVelY, float angVelZ,
            float supportDownY,
            float localComY,
            float recoveryProgress
    ) {
        if (!active) {
            states.remove(entityId);
            return;
        }
        Quaternionf q = new Quaternionf(qx, qy, qz, qw);
        if (q.lengthSquared() < 1.0e-8f) {
            q.identity();
        } else {
            q.normalize();
        }

        ClientRagdollState state = states.get(entityId);
        boolean isNew = (state == null);
        if (isNew) {
            state = new ClientRagdollState(entityId);
            state.prevOrientation.set(q);
            state.currentOrientation.set(q);
            state.prevSupportDownY = supportDownY;
            state.supportDownY = supportDownY;
            states.put(entityId, state);
        }
        state.held = held;
        state.targetOrientation.set(q);
        state.serverLinearVel.set(velX, velY, velZ);
        state.serverAngularVel.set(angVelX, angVelY, angVelZ);
        state.supportDownY = supportDownY;
        state.localComY = localComY;
        state.recoveryProgress = Mth.clamp(recoveryProgress, 0.0f, 1.0f);
        state.lastSyncTickMs = System.currentTimeMillis();
    }

    /**
     * Advances articulated limb physics at full render frame rate so Gravity Gun up/down shaking
     * drives responsive 60+ FPS joint motion (skipped during Iris shadow passes).
     */
    public void stepLimbsForRender(
            Entity entity,
            ClientRagdollState state,
            float partialTick,
            boolean inShadowPass
    ) {
        if (entity == null || state == null || inShadowPass) {
            return;
        }
        long nowNanos = System.nanoTime();
        if (state.lastFrameNanos == 0L) {
            state.lastFrameNanos = nowNanos;
            state.lastRenderX = Mth.lerp(partialTick, entity.xo, entity.getX());
            state.lastRenderY = Mth.lerp(partialTick, entity.yo, entity.getY());
            state.lastRenderZ = Mth.lerp(partialTick, entity.zo, entity.getZ());
            state.hasLastRenderPos = true;
            return;
        }

        float dt = (nowNanos - state.lastFrameNanos) * 1.0e-9f;
        if (dt < 0.001f) {
            return;
        }
        state.lastFrameNanos = nowNanos;
        dt = Math.min(dt, 0.05f);

        double rx = Mth.lerp(partialTick, entity.xo, entity.getX());
        double ry = Mth.lerp(partialTick, entity.yo, entity.getY());
        double rz = Mth.lerp(partialTick, entity.zo, entity.getZ());

        // Prefer live client-smoothed displacement velocity while held (zero-latency shaking!)
        // and combine with server rigid-body velocity when flying/tumbling.
        Vector3f effectiveVel = new Vector3f(state.serverLinearVel);
        if (state.hasLastRenderPos) {
            float vx = (float) ((rx - state.lastRenderX) / dt);
            float vy = (float) ((ry - state.lastRenderY) / dt);
            float vz = (float) ((rz - state.lastRenderZ) / dt);
            Vector3f clientVel = new Vector3f(vx, vy, vz);
            if (clientVel.lengthSquared() < 900.0f) {
                if (state.held) {
                    effectiveVel.set(clientVel);
                } else if (clientVel.lengthSquared() > 0.01f) {
                    effectiveVel.lerp(clientVel, 0.5f);
                }
            }
        }
        state.lastRenderX = rx;
        state.lastRenderY = ry;
        state.lastRenderZ = rz;
        state.hasLastRenderPos = true;

        Quaternionf qRender = state.getInterpolatedOrientation(partialTick);
        boolean grounded = !state.held && entity.onGround() && effectiveVel.lengthSquared() < 1.2f;

        RagdollLimbPhysics.step(
                state.limbs,
                dt,
                qRender,
                effectiveVel,
                state.serverAngularVel,
                state.held,
                grounded,
                state.recoveryProgress
        );
    }

    public void clearAll() {
        states.clear();
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            INSTANCE.states.clear();
            return;
        }
        Iterator<Map.Entry<Integer, ClientRagdollState>> it = INSTANCE.states.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, ClientRagdollState> entry = it.next();
            int id = entry.getKey();
            ClientRagdollState st = entry.getValue();
            Entity entity = mc.level.getEntity(id);
            if (entity == null || entity.isRemoved() || !entity.isAlive()) {
                it.remove();
                continue;
            }
            st.prevOrientation.set(st.currentOrientation);
            st.prevSupportDownY = st.supportDownY;

            Quaternionf from = new Quaternionf(st.currentOrientation);
            if (from.dot(st.targetOrientation) < 0.0f) {
                from.set(-from.x, -from.y, -from.z, -from.w);
            }
            float alpha = st.held ? 0.85f : 0.80f;
            from.slerp(st.targetOrientation, alpha, st.currentOrientation).normalize();
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        INSTANCE.clearAll();
    }
}
