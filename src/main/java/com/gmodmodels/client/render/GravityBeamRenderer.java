package com.gmodmodels.client.render;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.client.input.GravityClientSmoothing;
import com.gmodmodels.common.gravity.GravityBeamTracker;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Map;
import java.util.UUID;

/**
 * Renders 3D quadratic Bezier energy beams for active Gravity / Physics Gun grabs
 * during {@link RenderLevelStageEvent.Stage#AFTER_ENTITIES}.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class GravityBeamRenderer {
    private static final int SEGMENTS = 24;

    private GravityBeamRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }

        Map<UUID, GravityBeamTracker.BeamState> beams = GravityBeamTracker.snapshot();
        if (beams.isEmpty()) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }

        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        double animTime = (level.getGameTime() + partialTick) * 0.35;
        Camera camera = event.getCamera();
        Vec3 camPos = camera.getPosition();

        PoseStack poseStack = event.getPoseStack();
        PoseStack.Pose stackPose = poseStack.last();
        Matrix4f poseMatrix = stackPose.pose();

        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
        VertexConsumer lineConsumer = bufferSource.getBuffer(RenderType.lines());

        boolean drewAny = false;
        for (Map.Entry<UUID, GravityBeamTracker.BeamState> entry : beams.entrySet()) {
            Player holder = level.getPlayerByUUID(entry.getKey());
            Entity target = level.getEntity(entry.getValue().targetEntityId());
            if (holder == null || holder.isRemoved() || target == null || target.isRemoved()) {
                continue;
            }

            Vec3 start = computeBeamStart(mc, camera, camPos, holder, partialTick);
            Vec3 end = target.getPosition(partialTick).add(0.0, target.getBbHeight() * 0.5, 0.0);
            double dist = start.distanceTo(end);
            if (dist < 1.0e-4) {
                continue;
            }

            float tension = GravityClientSmoothing.getBeamTension(target.getId());
            double effectiveTime = animTime * (1.0 + tension * 0.9);
            Vec3 viewDir = holder.getViewVector(partialTick).normalize();
            double bendFactor = Math.max(0.25, 0.45 - tension * 0.14);
            Vec3 ctrl = start.add(viewDir.scale(dist * bendFactor));

            // Derive orthonormal perpendicular axes for animated beam strands
            Vec3 chord = end.subtract(start).normalize();
            Vec3 refUp = Math.abs(chord.y) > 0.92 ? new Vec3(1.0, 0.0, 0.0) : new Vec3(0.0, 1.0, 0.0);
            Vec3 perpU = chord.cross(refUp).normalize();
            Vec3 perpV = chord.cross(perpU).normalize();

            // 1. Bright core strand
            drawBeamStrand(
                    lineConsumer, stackPose, poseMatrix, camPos,
                    start, ctrl, end, perpU, perpV,
                    effectiveTime * 1.4, 0.012 + tension * 0.012, 10.0, 0.0,
                    195 + Math.round(60 * tension), 248, 255, 255
            );
            // 2. Electric cyan spiral strand
            drawBeamStrand(
                    lineConsumer, stackPose, poseMatrix, camPos,
                    start, ctrl, end, perpU, perpV,
                    effectiveTime, 0.045 + tension * 0.020, 8.0, 0.0,
                    45 + Math.round(70 * tension), 205 + Math.round(45 * tension), 255, 215 + Math.round(40 * tension)
            );
            // 3. Warm Gravity-Gun orange/amber counter-spiral (intensifies with catapult tension)
            drawBeamStrand(
                    lineConsumer, stackPose, poseMatrix, camPos,
                    start, ctrl, end, perpU, perpV,
                    -effectiveTime * 1.15, 0.040 + tension * 0.025, 7.0, Math.PI * 0.65,
                    255, Math.min(255, 165 + Math.round(75 * tension)), Math.min(255, 45 + Math.round(140 * tension)),
                    Math.min(255, 200 + Math.round(55 * tension))
            );
            // 4. Soft outer glow strand
            drawBeamStrand(
                    lineConsumer, stackPose, poseMatrix, camPos,
                    start, ctrl, end, perpU, perpV,
                    effectiveTime * 0.7, 0.068 + tension * 0.022, 5.0, Math.PI * 1.3,
                    120 + Math.round(80 * tension), 225, 255, 130 + Math.round(70 * tension)
            );
            drewAny = true;
        }

        if (drewAny) {
            bufferSource.endBatch(RenderType.lines());
        }
    }

    private static Vec3 computeBeamStart(
            Minecraft mc,
            Camera camera,
            Vec3 camPos,
            Player holder,
            float partialTick
    ) {
        double handSign = (holder.getMainArm() == HumanoidArm.RIGHT) ? 1.0 : -1.0;

        if (holder == mc.player && mc.options.getCameraType().isFirstPerson()) {
            Vector3f look = camera.getLookVector();
            Vector3f up = camera.getUpVector();
            Vector3f right = new Vector3f(camera.getLeftVector()).negate();
            return camPos.add(
                    look.x * 0.52 + right.x * (0.28 * handSign) - up.x * 0.22,
                    look.y * 0.52 + right.y * (0.28 * handSign) - up.y * 0.22,
                    look.z * 0.52 + right.z * (0.28 * handSign) - up.z * 0.22
            );
        }

        Vec3 eyePos = holder.getEyePosition(partialTick);
        Vec3 look = holder.getViewVector(partialTick);
        Vec3 right = look.cross(new Vec3(0.0, 1.0, 0.0));
        if (right.lengthSqr() < 1.0e-6) {
            right = new Vec3(1.0, 0.0, 0.0);
        } else {
            right = right.normalize();
        }
        return eyePos
                .add(look.scale(0.55))
                .add(right.scale(0.32 * handSign))
                .add(0.0, -0.22, 0.0);
    }

    private static void drawBeamStrand(
            VertexConsumer consumer,
            PoseStack.Pose stackPose,
            Matrix4f poseMatrix,
            Vec3 camPos,
            Vec3 p0,
            Vec3 p1,
            Vec3 p2,
            Vec3 perpU,
            Vec3 perpV,
            double phaseOffset,
            double amplitude,
            double frequency,
            double angleShift,
            int r, int g, int b, int a
    ) {
        Vec3 prev = evalStrandPoint(p0, p1, p2, perpU, perpV, 0.0, phaseOffset, amplitude, frequency, angleShift);
        for (int i = 1; i <= SEGMENTS; i++) {
            double t = (double) i / (double) SEGMENTS;
            Vec3 curr = evalStrandPoint(p0, p1, p2, perpU, perpV, t, phaseOffset, amplitude, frequency, angleShift);

            float x0 = (float) (prev.x - camPos.x);
            float y0 = (float) (prev.y - camPos.y);
            float z0 = (float) (prev.z - camPos.z);
            float x1 = (float) (curr.x - camPos.x);
            float y1 = (float) (curr.y - camPos.y);
            float z1 = (float) (curr.z - camPos.z);

            float dx = x1 - x0;
            float dy = y1 - y0;
            float dz = z1 - z0;
            float lenSq = dx * dx + dy * dy + dz * dz;
            float nx = 0.0f;
            float ny = 1.0f;
            float nz = 0.0f;
            if (lenSq > 1.0e-8f) {
                float invLen = (float) (1.0 / Math.sqrt(lenSq));
                nx = dx * invLen;
                ny = dy * invLen;
                nz = dz * invLen;
            }

            consumer.addVertex(poseMatrix, x0, y0, z0)
                    .setColor(r, g, b, a)
                    .setNormal(stackPose, nx, ny, nz);
            consumer.addVertex(poseMatrix, x1, y1, z1)
                    .setColor(r, g, b, a)
                    .setNormal(stackPose, nx, ny, nz);

            prev = curr;
        }
    }

    private static Vec3 evalStrandPoint(
            Vec3 p0,
            Vec3 p1,
            Vec3 p2,
            Vec3 perpU,
            Vec3 perpV,
            double t,
            double phaseOffset,
            double amplitude,
            double frequency,
            double angleShift
    ) {
        double omt = 1.0 - t;
        double b0 = omt * omt;
        double b1 = 2.0 * omt * t;
        double b2 = t * t;

        double bx = b0 * p0.x + b1 * p1.x + b2 * p2.x;
        double by = b0 * p0.y + b1 * p1.y + b2 * p2.y;
        double bz = b0 * p0.z + b1 * p1.z + b2 * p2.z;

        double envelope = Math.sin(Math.PI * t);
        double angle = t * frequency + phaseOffset + angleShift;
        double offU = Math.sin(angle) * amplitude * envelope;
        double offV = Math.cos(angle) * amplitude * envelope;

        return new Vec3(
                bx + perpU.x * offU + perpV.x * offV,
                by + perpU.y * offU + perpV.y * offV,
                bz + perpU.z * offU + perpV.z * offV
        );
    }
}
