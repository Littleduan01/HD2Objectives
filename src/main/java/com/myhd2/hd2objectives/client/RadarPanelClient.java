package com.myhd2.hd2objectives.client;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.block.TerminalBlockEntity;
import com.myhd2.hd2objectives.core.RadarConsole;
import com.myhd2.hd2objectives.core.RadarConsole.Stage;
import com.myhd2.hd2objectives.core.RadarLook;
import com.myhd2.hd2objectives.net.RadarDevice;
import com.myhd2.hd2objectives.net.RadarPanelInput;
import com.myhd2.hd2objectives.net.RadarPanelState;
import net.minecraft.Util;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = HD2Objectives.MOD_ID, value = Dist.CLIENT)
public final class RadarPanelClient {
    private static final int TTL = 24;
    private record View(RadarPanelState packet, int at) {
        RadarPanelState state() { return packet.aged(clock - at); }
    }
    private static final Map<UUID, View> VIEWS = new HashMap<>();
    private static int clock, repeatAt, turn = -1;
    private static ResourceLocation world;
    private record Focus(UUID site, int session, long began, float yaw, float pitch, boolean mirrored) {}
    private static Focus focus;

    private RadarPanelClient() {}

    static void clear() {
        releaseFocus(Minecraft.getInstance());
        turn = -1;
        VIEWS.clear();
        world = null;
    }

    static void accept(RadarPanelState p) {
        var level = Minecraft.getInstance().level;
        if (level == null || !p.world().equals(level.dimension().location())) return;
        if (!p.world().equals(world)) clear();
        world = p.world();
        if (VIEWS.size() >= 8 && !VIEWS.containsKey(p.site())) return;
        View old = VIEWS.put(p.site(), new View(p, clock));
        if (old != null && old.packet.session() != p.session() && old.packet.occupied()) turn = -1;
    }

    static RadarPanelState screen(TerminalBlockEntity screen) {
        for (var view : VIEWS.values()) {
            var p = view.packet;
            if (p.terminal().equals(screen.getBlockPos()) && p.site().toString().equals(screen.objectiveId()))
                return view.state();
        }
        return null;
    }

    private static RadarPanelState owned(LocalPlayer player) {
        if (player == null || !player.isAlive() || player.isSpectator() || VIEWS.isEmpty()
                || !player.level().dimension().location().equals(world)) return null;
        for (var view : VIEWS.values()) {
            var p = view.packet;
            if (p.occupied() && p.actor().equals(player.getUUID()) && clock - view.at <= TTL) return p;
        }
        return null;
    }

    public static boolean owns(LocalPlayer player) { return owned(player) != null; }

    private static void send(RadarPanelState p, int key) {
        PacketDistributor.sendToServer(new RadarPanelInput(p.site(), key == RadarConsole.OPEN ? 0 : p.session(), key));
    }

    /** Called at the head of KeyboardHandler by the same mixin that owns the evacuation screen. */
    public static boolean key(LocalPlayer player, int key, int scan, int action) {
        var current = owned(player);
        if (current == null) {
            if (!ObjectiveHud.interactKey().matches(key, scan)) return false;
            for (var view : VIEWS.values()) {
                var p = view.packet;
                if (p.occupied() || !(p.stage().keyboard() || p.atValve() && !p.aligned())) continue;
                if (RadarDevice.matches(player, p.atValve() ? p.valve() : p.terminal(), p.atValve(), true)) {
                    if (action == GLFW.GLFW_PRESS) send(p, RadarConsole.OPEN);
                    return true;
                }
            }
            return false;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE || ObjectiveHud.interactKey().matches(key, scan)) {
            if (action == GLFW.GLFW_PRESS) {
                turn = -1;
                send(current, RadarConsole.CLOSE);
            }
            return true;
        }
        int direction = switch (key) {
            case GLFW.GLFW_KEY_W -> RadarConsole.UP;
            case GLFW.GLFW_KEY_A -> RadarConsole.LEFT;
            case GLFW.GLFW_KEY_S -> RadarConsole.DOWN;
            case GLFW.GLFW_KEY_D -> RadarConsole.RIGHT;
            default -> -1;
        };
        if (direction < 0) return false;
        if (action == GLFW.GLFW_RELEASE && direction == turn) turn = -1;
        if (action == GLFW.GLFW_PRESS) {
            if (current.atValve() && (direction == RadarConsole.LEFT || direction == RadarConsole.RIGHT)) {
                turn = direction;
                repeatAt = clock + 4;
                send(current, direction);
            } else if (current.stage() == Stage.CODE || current.stage() == Stage.SWITCH) {
                send(current, direction);
            }
        }
        return true;
    }

    private static final Object FOCUS_CAMERA_TOKEN = new Object();

    private static void releaseFocus(Minecraft mc) {
        com.myhd2.hd2core.client.camera.ClientCameraArbiter.popCameraType(FOCUS_CAMERA_TOKEN);
        focus = null;
    }

    /** Apply real rotation before vanilla movement sync and again after mouse input, before rendering.
     * Teammates get the ordinary head rotation packets. No camera entity or player position changes. */
    private static void followDish() {
        if (world == null && focus == null) return;
        var mc = Minecraft.getInstance();
        var player = mc.player;
        var panel = owned(player);
        if (panel == null || !panel.atValve() || player.isPassenger() || mc.getCameraEntity() != player
                || mc.screen != null || !mc.isWindowActive()) {
            releaseFocus(mc);
            return;
        }
        long now = Util.getMillis();
        if (focus == null || !panel.site().equals(focus.site()) || panel.session() != focus.session()) {
            releaseFocus(mc);
            boolean mirrored = mc.options.getCameraType().isMirrored();
            focus = new Focus(panel.site(), panel.session(), now, player.getYRot(), player.getXRot(), mirrored);
            if (mirrored) {
                com.myhd2.hd2core.client.camera.ClientCameraArbiter.pushCameraType(FOCUS_CAMERA_TOKEN, CameraType.THIRD_PERSON_BACK);
            }
        }
        var delta = panel.dishPivot().subtract(player.getEyePosition());
        var look = RadarLook.aim(focus.yaw(), focus.pitch(), delta.x, delta.y, delta.z, now - focus.began());
        player.setYRot(look.yaw());
        player.setXRot(look.pitch());
        player.setYHeadRot(look.yaw());
        player.yRotO = player.yHeadRotO = look.yaw();
        player.xRotO = look.pitch();
    }

    @SubscribeEvent
    public static void lookBeforeTick(ClientTickEvent.Pre event) { followDish(); }

    @SubscribeEvent
    public static void lookBeforeFrame(RenderFrameEvent.Pre event) { followDish(); }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        clock++;
        if (world == null) return;
        if (mc.level == null || !world.equals(mc.level.dimension().location())) {
            clear();
            return;
        }
        VIEWS.values().removeIf(v -> clock - v.at > TTL);
        var p = owned(mc.player);
        if (p == null || !p.atValve() || mc.screen != null || !mc.isWindowActive()) {
            turn = -1;
        } else if (turn >= 0 && clock >= repeatAt) {
            send(p, turn);
            repeatAt = clock + 1;
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) { clear(); }

    /** Reuse the existing first-person and observer arm poses, but follow the tilted glass. */
    public static Vec3 handTarget(LivingEntity player, float partial) {
        if (VIEWS.isEmpty() || !player.isAlive() || !player.level().dimension().location().equals(world)) return null;
        for (var view : VIEWS.values()) {
            if (!view.packet.actor().equals(player.getUUID())) continue;
            var p = view.state();
            if (!p.occupied() && p.gestureTicks() == 0) continue;
            double weight = Math.sin(Math.PI * Math.clamp((p.gestureTicks() - partial) / RadarConsole.GESTURE_TICKS, 0F, 1F));
            double dx = (p.gesture() == RadarConsole.LEFT ? 1 : p.gesture() == RadarConsole.RIGHT ? -1 : 0) * .18 * weight;
            if (p.atValve()) return RadarDevice.center(p.valve(), true).add(dx, .15, 0);
            Vec3 point = RadarDevice.center(p.terminal(), false);
            if (p.stage() == Stage.SWITCH || p.stage() == Stage.LIFTING)
                point = point.add(.43, 0, 0).subtract(RadarDevice.UP.scale(.12));
            double dy = (p.gesture() == RadarConsole.UP ? 1 : p.gesture() == RadarConsole.DOWN ? -1 : 0)
                    * (p.stage() == Stage.LIFTING ? .28 : .17) * weight;
            return point.add(dx, 0, 0).add(RadarDevice.UP.scale(dy));
        }
        return null;
    }

    /** Only a nearby valve hint. The dial, timer and code stay on the physical glass. */
    @SubscribeEvent
    public static void valveHint(RenderLevelStageEvent e) {
        if (VIEWS.isEmpty() || e.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) return;
        for (var view : VIEWS.values()) {
            var p = view.packet;
            if (!(p.atValve() || p.stage() == Stage.READY)) continue;
            Vec3 center = RadarDevice.center(p.valve(), true);
            if (mc.player.distanceToSqr(center) > 25) continue;
            String interact = ObjectiveHud.interactLabel();
            String label = p.aligned() ? "✓  已对准" : !p.occupied() ? interact + "  转动阀门"
                    : p.actor().equals(mc.player.getUUID()) ? "A  ↶     ↷  D     " + interact + "  松开" : "操作中";
            var stack = e.getPoseStack();
            stack.pushPose();
            Vec3 pos = center.add(0, .87, 0).subtract(e.getCamera().getPosition());
            stack.translate(pos.x, pos.y, pos.z);
            stack.mulPose(e.getCamera().rotation());
            stack.scale(-.009F, -.009F, .009F);
            mc.font.drawInBatch(label, -mc.font.width(label) / 2F, -4, p.aligned() ? 0xff55ff99 : 0xffffffff,
                    false, stack.last().pose(), mc.renderBuffers().bufferSource(), Font.DisplayMode.NORMAL,
                    0xdd10171c, LightTexture.FULL_BRIGHT);
            stack.popPose();
        }
    }
}
