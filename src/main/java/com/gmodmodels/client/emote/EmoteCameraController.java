package com.gmodmodels.client.emote;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.item.GModGravityGunItem;
import com.gmodmodels.config.EmotePreferencesStore;
import com.gmodmodels.config.EmotePreferencesStore.EmoteCameraMode;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculateDetachedCameraDistanceEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import org.jetbrains.annotations.Nullable;

/**
 * Zero-mixin 360-degree free-orbit camera controller for local player emotes.
 *
 * <p>Uses {@link CameraType#THIRD_PERSON_BACK} (never {@code THIRD_PERSON_FRONT}, which mirrors angles
 * post-event) and anchors the local player at {@code (lockedFacingYaw, 0.0f)} every render frame and
 * client tick so mouse deltas smoothly orbit the camera around the character without spinning the
 * character or spamming rotation packets to the server.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class EmoteCameraController {
    private static final EmoteCameraController INSTANCE = new EmoteCameraController();

    private static final float DEFAULT_ORBIT_PITCH = 15.0f;
    private static final float DEFAULT_ORBIT_DISTANCE = 3.5f;
    private static final float MIN_ORBIT_PITCH = -85.0f;
    private static final float MAX_ORBIT_PITCH = 85.0f;
    private static final float MIN_SCROLL_DISTANCE = 1.8f;
    private static final float MAX_SCROLL_DISTANCE = 8.0f;
    private static final float MIN_DETACHED_DISTANCE = 1.8f;
    private static final float MAX_DETACHED_DISTANCE = 10.0f;
    private static final float SCROLL_ZOOM_STEP = 0.35f;

    private boolean active = false;
    private @Nullable CameraType prevCameraType = null;
    private float lockedFacingYaw = 0.0f;
    private float savedPreEmotePitch = 0.0f;
    private float orbitYaw = 0.0f;
    private float orbitPitch = DEFAULT_ORBIT_PITCH;
    private float orbitDistance = DEFAULT_ORBIT_DISTANCE;
    private EmoteCameraMode mode = EmoteCameraMode.ORBIT_3P;
    private final EmoteCameraTransition transition = new EmoteCameraTransition();
    private long lastFrameNanos = 0L;

    private EmoteCameraController() {
    }

    public static EmoteCameraController getInstance() {
        return INSTANCE;
    }

    public EmoteCameraMode getMode() {
        EmoteCameraMode stored = EmotePreferencesStore.getInstance().getCameraMode();
        this.mode = stored != null ? stored : EmoteCameraMode.ORBIT_3P;
        return this.mode;
    }

    public void setMode(@Nullable EmoteCameraMode newMode) {
        EmoteCameraMode previousMode = this.mode;
        EmoteCameraMode resolved = newMode != null ? newMode : EmoteCameraMode.ORBIT_3P;
        this.mode = resolved;
        EmotePreferencesStore.getInstance().setCameraMode(resolved);

        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null) {
            return;
        }
        LocalPlayer player = mc.player;
        if (resolved == EmoteCameraMode.ORBIT_3P) {
            if (previousMode != EmoteCameraMode.ORBIT_3P) {
                float fromYaw = (player != null && Float.isFinite(player.getYRot()))
                        ? Mth.wrapDegrees(player.getYRot())
                        : lockedFacingYaw;
                float fromPitch = (player != null && Float.isFinite(player.getXRot()))
                        ? Mth.clamp(player.getXRot(), -90.0f, 90.0f)
                        : savedPreEmotePitch;
                startTransition(fromYaw, fromPitch, 0.0f);
            }
            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            if (player != null) {
                applyAnchor(player);
            }
        } else {
            transition.reset();
            lastFrameNanos = 0L;
            mc.options.setCameraType(CameraType.FIRST_PERSON);
            if (player != null) {
                restorePlayerAngles(player, lockedFacingYaw, savedPreEmotePitch);
            }
        }
    }

    public EmoteCameraMode toggleMode() {
        EmoteCameraMode next = (getMode() == EmoteCameraMode.ORBIT_3P)
                ? EmoteCameraMode.FIRST_PERSON
                : EmoteCameraMode.ORBIT_3P;
        setMode(next);
        return next;
    }

    public void onEmoteStarted(@Nullable LocalPlayer player, float facingYaw) {
        Minecraft mc = Minecraft.getInstance();
        if (player == null || mc == null || mc.options == null) {
            return;
        }
        float safeYaw = Float.isFinite(facingYaw) ? Mth.wrapDegrees(facingYaw) : Mth.wrapDegrees(player.getYRot());
        boolean wasActive = this.active;
        if (!wasActive) {
            this.prevCameraType = mc.options.getCameraType();
            this.savedPreEmotePitch = Float.isFinite(player.getXRot()) ? Mth.clamp(player.getXRot(), -90.0f, 90.0f) : 0.0f;
            this.orbitYaw = Mth.wrapDegrees(safeYaw + 180.0f);
            this.orbitPitch = DEFAULT_ORBIT_PITCH;
            this.orbitDistance = DEFAULT_ORBIT_DISTANCE;
        }
        this.lockedFacingYaw = safeYaw;
        this.mode = EmotePreferencesStore.getInstance().getCameraMode();
        this.active = true;

        if (this.mode == EmoteCameraMode.ORBIT_3P) {
            if (!wasActive) {
                if (this.prevCameraType == CameraType.THIRD_PERSON_BACK) {
                    startTransition(safeYaw, this.savedPreEmotePitch, EmoteCameraTransition.VANILLA_THIRD_PERSON_DISTANCE);
                } else if (this.prevCameraType == CameraType.THIRD_PERSON_FRONT) {
                    startTransition(
                            Mth.wrapDegrees(safeYaw + 180.0f),
                            -this.savedPreEmotePitch,
                            EmoteCameraTransition.VANILLA_THIRD_PERSON_DISTANCE
                    );
                } else {
                    startTransition(safeYaw, this.savedPreEmotePitch, 0.0f);
                }
            }
            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            applyAnchor(player);
        } else {
            transition.reset();
            lastFrameNanos = 0L;
            mc.options.setCameraType(CameraType.FIRST_PERSON);
        }
    }

    public void onEmoteStopped(@Nullable LocalPlayer player) {
        if (!this.active) {
            return;
        }
        this.active = false;
        this.transition.reset();
        this.lastFrameNanos = 0L;

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.options != null && this.prevCameraType != null) {
            mc.options.setCameraType(this.prevCameraType);
        }
        this.prevCameraType = null;

        if (player != null) {
            restorePlayerAngles(player, this.lockedFacingYaw, this.savedPreEmotePitch);
        }
    }

    /**
     * Updates the character's locked facing yaw during traversal emotes without disturbing the free-orbit camera.
     */
    public void updateLockedFacingYaw(float newFacingYaw) {
        if (!Float.isFinite(newFacingYaw)) {
            return;
        }
        this.lockedFacingYaw = Mth.wrapDegrees(newFacingYaw);
        if (this.active && this.mode == EmoteCameraMode.ORBIT_3P) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                applyAnchor(mc.player);
            }
        }
    }

    public boolean isActive() {
        return active;
    }

    public boolean isOrbitThirdPersonActive() {
        return active && mode == EmoteCameraMode.ORBIT_3P;
    }

    public float getOrbitYaw() {
        return orbitYaw;
    }

    public float getOrbitPitch() {
        return orbitPitch;
    }

    public float getOrbitDistance() {
        return orbitDistance;
    }

    @SubscribeEvent
    public static void onRenderFramePre(RenderFrameEvent.Pre event) {
        INSTANCE.handleRenderFramePre();
    }

    @SubscribeEvent
    public static void onClientTickPre(ClientTickEvent.Pre event) {
        INSTANCE.handleClientTickPre();
    }

    @SubscribeEvent
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (!INSTANCE.isOrbitThirdPersonActive()) {
            return;
        }
        EmoteCameraTransition.Sample sample = INSTANCE.transition.sample(
                INSTANCE.orbitYaw, INSTANCE.orbitPitch, INSTANCE.orbitDistance);
        event.setYaw(sample.yaw());
        event.setPitch(sample.pitch());
        event.setRoll(0.0f);
    }

    @SubscribeEvent
    public static void onCalculateDetachedCameraDistance(CalculateDetachedCameraDistanceEvent event) {
        if (!INSTANCE.isOrbitThirdPersonActive()) {
            return;
        }
        if (INSTANCE.transition.isActive()) {
            EmoteCameraTransition.Sample sample = INSTANCE.transition.sample(
                    INSTANCE.orbitYaw, INSTANCE.orbitPitch, INSTANCE.orbitDistance);
            event.setDistance(Mth.clamp(sample.distance(), 0.0f, MAX_DETACHED_DISTANCE));
            return;
        }
        event.setDistance(Mth.clamp(INSTANCE.orbitDistance, MIN_DETACHED_DISTANCE, MAX_DETACHED_DISTANCE));
    }

    @SubscribeEvent
    public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        if (!INSTANCE.isOrbitThirdPersonActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.screen != null) {
            return;
        }
        if (mc.player.getMainHandItem().getItem() instanceof GModGravityGunItem) {
            return;
        }
        double delta = event.getScrollDeltaY();
        if (delta == 0.0) {
            return;
        }
        INSTANCE.orbitDistance = Mth.clamp(
                INSTANCE.orbitDistance - (float) delta * SCROLL_ZOOM_STEP,
                MIN_SCROLL_DISTANCE,
                MAX_SCROLL_DISTANCE
        );
        event.setCanceled(true);
    }

    private void handleRenderFramePre() {
        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.options == null) {
            active = false;
            prevCameraType = null;
            transition.reset();
            lastFrameNanos = 0L;
            return;
        }
        if (!ClientEmoteController.getInstance().isLocalPlayerEmoting()) {
            onEmoteStopped(mc.player);
            return;
        }

        // Detect F5 camera toggle between ORBIT_3P and FIRST_PERSON without losing prevCameraType
        CameraType currentCam = mc.options.getCameraType();
        if (mode == EmoteCameraMode.ORBIT_3P && currentCam != CameraType.THIRD_PERSON_BACK) {
            setMode(EmoteCameraMode.FIRST_PERSON);
            return;
        }
        if (mode == EmoteCameraMode.FIRST_PERSON && currentCam != CameraType.FIRST_PERSON) {
            setMode(EmoteCameraMode.ORBIT_3P);
            return;
        }

        if (mode != EmoteCameraMode.ORBIT_3P) {
            return;
        }

        advanceTransition(mc.isPaused());

        LocalPlayer player = mc.player;
        if (mc.screen == null) {
            float dYaw = Mth.wrapDegrees(player.getYRot() - lockedFacingYaw);
            float dPitch = player.getXRot();
            if (Float.isFinite(dYaw)) {
                orbitYaw = Mth.wrapDegrees(orbitYaw + dYaw);
            }
            if (Float.isFinite(dPitch)) {
                orbitPitch = Mth.clamp(orbitPitch + dPitch, MIN_ORBIT_PITCH, MAX_ORBIT_PITCH);
            }
        }
        applyAnchor(player);
    }

    private void startTransition(float fromYaw, float fromPitch, float fromDistance) {
        transition.start(fromYaw, fromPitch, fromDistance, EmoteCameraTransition.DEFAULT_DURATION_SEC);
        lastFrameNanos = System.nanoTime();
    }

    private void advanceTransition(boolean paused) {
        long now = System.nanoTime();
        if (!transition.isActive()) {
            lastFrameNanos = now;
            return;
        }
        long prev = lastFrameNanos;
        lastFrameNanos = now;
        if (paused || prev <= 0L) {
            return;
        }
        float dt = (now - prev) * 1.0e-9f;
        transition.advance(dt);
    }

    private void handleClientTickPre() {
        if (!active || mode != EmoteCameraMode.ORBIT_3P) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        // Keep local player anchored before LocalPlayer.sendPosition() runs so no head-spin packets are sent
        applyAnchor(mc.player);
    }

    private void applyAnchor(LocalPlayer player) {
        player.setYRot(lockedFacingYaw);
        player.yRotO = lockedFacingYaw;
        player.yBodyRot = lockedFacingYaw;
        player.yBodyRotO = lockedFacingYaw;
        player.yHeadRot = lockedFacingYaw;
        player.yHeadRotO = lockedFacingYaw;
        player.setXRot(0.0f);
        player.xRotO = 0.0f;
    }

    private static void restorePlayerAngles(LocalPlayer player, float yaw, float pitch) {
        float safeYaw = Float.isFinite(yaw) ? Mth.wrapDegrees(yaw) : 0.0f;
        float safePitch = Float.isFinite(pitch) ? Mth.clamp(pitch, -90.0f, 90.0f) : 0.0f;
        player.setYRot(safeYaw);
        player.yRotO = safeYaw;
        player.yBodyRot = safeYaw;
        player.yBodyRotO = safeYaw;
        player.yHeadRot = safeYaw;
        player.yHeadRotO = safeYaw;
        player.setXRot(safePitch);
        player.xRotO = safePitch;
    }
}
