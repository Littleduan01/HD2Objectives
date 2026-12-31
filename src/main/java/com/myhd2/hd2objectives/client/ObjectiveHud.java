package com.myhd2.hd2objectives.client;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.net.HD2ObjectiveBridges;
import com.myhd2.hd2objectives.net.ObjectiveActionPayload;
import com.myhd2.hd2objectives.net.ObjectiveStatePayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The objective HUD, marker overlay and radar input.
 *
 * <p>Client-side only, and reached only through the bridge the payload handler calls. Everything it
 * draws comes from {@link ObjectiveStatePayload}; it never computes an objective's state, never
 * decides whether something is complete, and never sends anything except an action intent.
 *
 * <p><b>The HUD is deliberately minimal</b> (section 17): the primary objective's name, its current
 * step, its progress and its outcome, with secondaries visually distinguished. There is no map
 * system, no route line and no animation — the work order rules those out for this pass, and a
 * tracker that draws more than the server knows is a tracker that can lie.
 *
 * <p><b>Radar input is a stream of bounded steps.</b> Holding the key sends
 * {@code ADJUST_AZIMUTH(+step)} every N ticks; releasing stops. The client never sends an angle, so
 * a modified client cannot point the dish at the target directly — it can only ask for small
 * increments that the server clamps and rate limits (sections 15, 24).
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = HD2Objectives.MOD_ID, value = Dist.CLIENT)
public final class ObjectiveHud {

    /** Ticks between repeated radar adjustments while a key is held. */
    private static final int ADJUST_INTERVAL_TICKS = 2;

    /** Degrees per adjustment packet. Small enough that overshoot is correctable. */
    private static final float ADJUST_STEP = 1.5F;

    private static KeyMapping azimuthLeft;
    private static KeyMapping azimuthRight;
    private static KeyMapping elevationUp;
    private static KeyMapping elevationDown;
    private static long operationSequence;
    private static KeyMapping interact;
    private static KeyMapping abort;

    private static final List<ObjectiveStatePayload.Entry> ENTRIES = new ArrayList<>();
    private static int revision = -1;
    private static long missionSeed;

    /**
     * The world the mirrored tracker describes, or null before the first payload.
     *
     * <p>Kept so a dimension change can drop the mirror. That is not bookkeeping for its own sake:
     * {@code holdingControls} on an entry is what holds the player still, and a player who leaves the
     * world the entry describes would otherwise keep a lock that the server has already released and
     * can no longer tell them about — the tracker is refused for a player who is not in the mission
     * world, which is correct and leaves the client holding a stale "you are on the wheel".
     */
    private static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> mirrorDimension;

    private static int adjustCooldown;
    private static UUID lastActionInstance;

    private ObjectiveHud() {
    }

    // ------------------------------------------------------------------ registration

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        // Two kinds of key, bound differently on purpose.
        //
        // <b>Actions get a default; adjustments do not.</b> The interact and abort keys are how a
        // player starts and stops an objective at a block, and shipping them unbound meant the
        // feature had no working entry point out of the box - in the first real play session the
        // player pressed the interact key, nothing happened, and the report was "the interact key
        // does nothing". A control the player cannot find is not a conservative default, it is a
        // missing feature.
        //
        // The radar's four adjustment keys stay UNBOUND. They are a fine adjustment for one
        // objective type, they are the kind of key a player will want to place themselves, and
        // binding four more keys by default is how a mod starts colliding with every other mod.
        //
        // `[` and `]` for interact/abort: adjacent, unclaimed by vanilla, unclaimed by this project
        // (HD2Weapons holds B and H plus the four arrows), and outside the movement keys - the
        //  precedent is explicit that movement keys are not ours to take.
        azimuthLeft = new KeyMapping("key.hd2objectives.azimuth_left", GLFW.GLFW_KEY_UNKNOWN,
                "key.categories.hd2objectives");
        azimuthRight = new KeyMapping("key.hd2objectives.azimuth_right", GLFW.GLFW_KEY_UNKNOWN,
                "key.categories.hd2objectives");
        elevationUp = new KeyMapping("key.hd2objectives.elevation_up", GLFW.GLFW_KEY_UNKNOWN,
                "key.categories.hd2objectives");
        elevationDown = new KeyMapping("key.hd2objectives.elevation_down", GLFW.GLFW_KEY_UNKNOWN,
                "key.categories.hd2objectives");
        interact = new KeyMapping("key.hd2objectives.interact", GLFW.GLFW_KEY_E,
                "key.categories.hd2objectives");
        abort = new KeyMapping("key.hd2objectives.abort", GLFW.GLFW_KEY_RIGHT_BRACKET,
                "key.categories.hd2objectives");
        event.register(azimuthLeft);
        event.register(azimuthRight);
        event.register(elevationUp);
        event.register(elevationDown);
        event.register(interact);
        event.register(abort);
        HD2ObjectiveBridges.install(new Bridge());
    }

    /** The installed bridge. Called from the payload handler on the client thread. */
    private static final class Bridge implements com.myhd2.hd2objectives.net
            .HD2ObjectiveClientBridge {
        @Override
        public void onState(ObjectiveStatePayload payload) {
            accept(payload);
        }

        @Override
        public void onRadar(com.myhd2.hd2objectives.net.RadarPanelState state) {
            RadarPanelClient.accept(state);
        }

        @Override
        public void onDisconnect() {
            clear();
        }
    }

    /** Applies a tracker payload. Stale revisions are dropped (section 43's late-join race). */
    public static void accept(ObjectiveStatePayload payload) {
        if (payload == null) {
            return;
        }
        if (payload.isEmpty() && payload.revision() == 0) {
            // The explicit "clear the HUD" payload the server sends when a mission ends.
            clear();
            return;
        }
        if (revision >= 0 && payload.revision() < revision) {
            return;
        }
        revision = payload.revision();
        missionSeed = payload.missionSeed();
        ENTRIES.clear();
        ENTRIES.addAll(payload.entries());
        trackMirrorDimension(currentDimension());
    }

    public static void clear() {
        ENTRIES.clear();
        RadarPanelClient.clear();
        revision = -1;
        adjustCooldown = 0;
        lastActionInstance = null;
    }

    /** The dimension the client is in, or null while it is not in a world. */
    private static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>
            currentDimension() {
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        return level == null ? null : level.dimension();
    }

    /**
     * Keeps the tracker tied to the world it was built in, dropping it when the player leaves.
     *
     * <p>A dimension change is one of the paths a hold must not survive. The server drops the
     * session on the way out (its player-gone hook), and the payload that would say so is
     * deliberately not sent to a player who is no longer in that world — so the client has to notice
     * on its own, and "the entry describes a world I am not in" is something only the client can
     * see.
     *
     * <p>First observation sets the dimension without clearing: a payload that arrives before the
     * first client tick must not be wiped by the tick that follows it.
     */
    private static void trackMirrorDimension(
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        if (dimension == null || dimension.equals(mirrorDimension)) {
            return;
        }
        if (mirrorDimension != null) {
            clear();
        }
        mirrorDimension = dimension;
    }

    /** D5=A shared rebindable interact key (default E) reused by terminal/evac/launch/map panels. */
    public static KeyMapping interactKey() {
        return interact;
    }

    /** Translated label of {@link #interactKey()}, falling back to "E" before registration. */
    public static String interactLabel() {
        return interact != null ? interact.getTranslatedKeyMessage().getString() : "E";
    }

    /** Screen-pixel minimum top Y for the fallback objective tracker (injected by ClientHudRouter). */
    public static java.util.function.IntSupplier topRightMinY = () -> 6;

    /** True when the client has a tracker to draw. */
    // Optional client presentation only. The director, interactions and world markers stay authoritative.
    private static java.util.function.BooleanSupplier fieldTracker = () -> false;
    public static void fieldTracker(java.util.function.BooleanSupplier active) { fieldTracker=active; }
    public static String fieldDetail(int x,int z) {
        for(var e:ENTRIES)if(e.anchorX()==x && e.anchorZ()==z)return detailLine(e,false).getString();
        return "";
    }

    public static boolean hasEntries() {
        return !ENTRIES.isEmpty();
    }

    // ------------------------------------------------------------------ tick

    @SubscribeEvent
    public static void onClientTickPre(ClientTickEvent.Pre event) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || minecraft.screen != null || interact == null) {
            return;
        }
        if (interact.getKey().equals(minecraft.options.keyInventory.getKey())
                && (heldControls() != null || nearestInteractable() != null)) {
            while (minecraft.options.keyInventory.consumeClick()) {
            }
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            clear();
            return;
        }
        trackMirrorDimension(minecraft.level.dimension());
        if (adjustCooldown > 0) {
            adjustCooldown--;
        }
        handleRadarKeys(player);
        handleInteractKeys(player);
    }

    // ------------------------------------------------------------------ the wheel

    /**
     * The objective whose controls this player is holding, or null.
     *
     * <p>Read from the entries the <b>server</b> sent, never from what this client believes it did:
     * the hold is the radar's operator session, the server is the only thing that knows whether the
     * lock was granted (a second player at the same dish is refused it), and a client that guessed
     * would lock itself out of walking while the server had somebody else on the wheel.
     */
    private static ObjectiveStatePayload.Entry heldControls() {
        for (ObjectiveStatePayload.Entry entry : ENTRIES) {
            if (entry.holdingControls()
                    && entry.type() == com.myhd2.hd2objectives.core.ObjectiveType.RADAR_STATION
                    && !entry.state().isTerminal()) {
                return entry;
            }
        }
        return null;
    }

    /**
     * True while the wheel is in this player's hands and they are still standing at the dish.
     *
     * <p>Three conditions, and the third is a safety net rather than a rule: the entry says the
     * server granted the hold, the objective is still running, and the dish is still within reach.
     * Each of the three can only ever make the lock <i>shorter</i>, so a stale payload cannot freeze
     * a player — which is the one failure this must not have, because the only way out of a lock is a
     * key the server has to accept.
     */
    private static boolean holdingControls() {
        ObjectiveStatePayload.Entry held = heldControls();
        return held != null && near(player(), held);
    }

    /**
     * The wheel holds the player in place: while it is held, WASD must not drive them.
     *
     * <p><b>Why {@code MovementInputUpdateEvent}.</b> It fires from {@code LocalPlayer} right after
     * {@code input.tick(...)} has recomputed the impulses from the key states, so clearing them here
     * is what the player actually moves with. Clearing them a tick earlier — in
     * {@code ClientTickEvent}, or by repositioning the player every tick — either gets overwritten by
     * the next {@code input.tick()} or fights vanilla's own movement, which is the rubber-banding the
     * work order rules out. This is the same event and the same eight fields
     * {@code StratagemClientTick} uses for its own movement conflict, and the fields are cleared
     * rather than the keys unbound so that releasing the wheel needs no rebinding and no state.
     *
     * <p><b>This is a feel-level lock, and the authority is elsewhere.</b> A modified client could
     * ignore it; what it cannot do is steer the dish, because the four adjustment actions are gated
     * on the server-side operator session. Movement-cheat detection is explicitly out of scope for a
     * PvE server, so the honest statement is: the client is held still, and
     * the server holds the controls.
     */
    @SubscribeEvent
    public static void onMovementInput(
            net.neoforged.neoforge.client.event.MovementInputUpdateEvent event) {
        if (!holdingControls()) {
            return;
        }
        net.minecraft.client.player.Input input = event.getInput();
        input.leftImpulse = 0.0F;
        input.forwardImpulse = 0.0F;
        input.up = false;
        input.down = false;
        input.left = false;
        input.right = false;
        input.jumping = false;
        input.shiftKeyDown = false;
    }

    /**
     * Radar input.
     *
     * <p>Sent as a step per interval rather than once per press: the dish has to be steerable at a
     * useful rate, and a per-tick stream would be a rate-limit violation by design. The interval is
     * the client's own politeness — the server enforces its own limit regardless.
     */
    private static void handleRadarKeys(LocalPlayer player) {
        if (!(player.level() instanceof net.minecraft.client.multiplayer.ClientLevel)) {
            return;
        }
        ObjectiveStatePayload.Entry radar = operatorTarget();
        if (radar == null) {
            return;
        }
        float step = 0.0F;
        ObjectiveActionType action = null;
        if (azimuthLeft != null && azimuthLeft.isDown()) {
            step = -ADJUST_STEP;
            action = ObjectiveActionType.ADJUST_AZIMUTH;
        } else if (azimuthRight != null && azimuthRight.isDown()) {
            step = ADJUST_STEP;
            action = ObjectiveActionType.ADJUST_AZIMUTH;
        } else if (elevationUp != null && elevationUp.isDown()) {
            step = ADJUST_STEP;
            action = ObjectiveActionType.ADJUST_ELEVATION;
        } else if (elevationDown != null && elevationDown.isDown()) {
            step = -ADJUST_STEP;
            action = ObjectiveActionType.ADJUST_ELEVATION;
        }
        if (action == null || adjustCooldown > 0) {
            return;
        }
        if (!send(radar, ObjectiveActionPayload.adjust(parseId(radar.instanceId()), action, step))) {
            return;
        }
        adjustCooldown = ADJUST_INTERVAL_TICKS;
    }

    private static void handleInteractKeys(LocalPlayer player) {
        if (interact == null || abort == null) {
            return;
        }
        if (interact.consumeClick()) {
            // One key, two meanings, and that is the interaction the work order describes: press it
            // at the dish and you take the adjustment wheel, press it again and you let go.
            //
            // The release is the ABORT verb the server already has. Sending ENGAGE again - which is
            // what this used to do unconditionally - is a no-op on a session that is already held, so
            // the player would have had no way off the wheel with the key the work order names.
            ObjectiveStatePayload.Entry held = heldControls();
            if (held != null) {
                send(held, ObjectiveActionPayload.of(parseId(held.instanceId()),
                        ObjectiveActionType.ABORT));
            } else {
                ObjectiveStatePayload.Entry nearest = nearestInteractable();
                if (nearest != null) {
                    if(nearest.stepId().startsWith("echo_") || nearest.stepId().startsWith("field_")) {
                        int step;
                        try { step=Integer.parseInt(nearest.stepId().substring(nearest.stepId().indexOf('_')+1)); }
                        catch(NumberFormatException malformed) {return;}
                        operationSequence=Math.max(System.currentTimeMillis(),operationSequence+1);
                        if(step>=0)send(nearest,new ObjectiveActionPayload(parseId(nearest.instanceId()),
                                ObjectiveActionType.ENGAGE,0,operationSequence,step));
                    } else send(nearest, ObjectiveActionPayload.of(parseId(nearest.instanceId()),
                            ObjectiveActionType.ENGAGE));
                }
            }
        }
        if (abort.consumeClick() && lastActionInstance != null) {
            PacketDistributor.sendToServer(ObjectiveActionPayload.of(lastActionInstance,
                    ObjectiveActionType.ABORT));
            lastActionInstance = null;
        }
    }

    /** The radar the player is currently standing at, or null. */
    private static ObjectiveStatePayload.Entry operatorTarget() {
        for (ObjectiveStatePayload.Entry entry : ENTRIES) {
            if (near(player(), entry) && entry.canInteract()
                    && entry.type() == com.myhd2.hd2objectives.core.ObjectiveType.RADAR_STATION) {
                return entry;
            }
        }
        return null;
    }

    /** The nearest interactable objective the player is standing at, or null. */
    private static ObjectiveStatePayload.Entry nearestInteractable() {
        ObjectiveStatePayload.Entry best = null;
        double bestDistance = Double.MAX_VALUE;
        for (ObjectiveStatePayload.Entry entry : ENTRIES) {
            if (!near(player(), entry) || !entry.canInteract()) {
                continue;
            }
            double distance = distanceTo(player(), entry);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = entry;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ local geometry

    private static net.minecraft.client.player.LocalPlayer player() {
        return Minecraft.getInstance().player;
    }

    /**
     * How far the objective is from the player, <b>computed now</b> rather than read from the entry.
     *
     * <p>The entry carries a distance the server measured when it built the snapshot. That snapshot
     * is only rebuilt when something changes, so the number in it is the distance at the moment of
     * the last push — it does not follow the player. On the HUD this showed as a distance that
     * "never changes no matter how close I get", which is exactly what the first real play session
     * reported.
     *
     * <p>The anchor position is on the wire, so the client can answer a purely local question
     * locally. The server's value stays as the fallback for a payload that predates the anchors.
     */
    private static double distanceTo(net.minecraft.client.player.LocalPlayer player,
                                     ObjectiveStatePayload.Entry entry) {
        if (player == null) {
            return entry.distance();
        }
        double dx = player.getX() - (entry.anchorX() + 0.5);
        double dy = player.getY() - entry.anchorY();
        double dz = player.getZ() - (entry.anchorZ() + 0.5);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * True when the player is close enough to act on the objective.
     *
     * <p>Uses the local distance against a per-type reach. The server's {@code inRange} flag is not
     * consulted, for the same reason as {@link #distanceTo}: a flag computed at the last push goes
     * stale the moment the player walks, and a stale "false" is what stopped the interact key from
     * doing anything.
     *
     * <p>The reach comes from a table rather than from the payload because the interaction radius is
     * a property of the <i>definition</i>, and definitions are not sent to clients — a client only
     * needs enough to decide "can I press the button here", and the server still re-checks
     * authoritatively before acting on it.
     */
    private static boolean near(net.minecraft.client.player.LocalPlayer player,
                                ObjectiveStatePayload.Entry entry) {
        if (player == null) {
            return entry.inRange();
        }
        if (entry.state().isTerminal() || entry.state() == ObjectiveState.CLEANUP) {
            return false;
        }
        return distanceTo(player, entry) <= interactionReach(entry);
    }

    /** Per-type interaction reach, mirroring the shipped definitions. */
    private static double interactionReach(ObjectiveStatePayload.Entry entry) {
        if(entry.stepId().startsWith("field_"))return 24;
        if(entry.stepId().startsWith("echo_"))return switch(entry.label()){
            case "echo_recorder" -> 12;
            case "cargo_crane" -> 7;
            default -> 4;
        };
        return switch (entry.type()) {
            case TERMINAL_UPLOAD -> 4.0;
            case RADAR_STATION -> 5.0;
            case TERMINID_NEST -> 24.0;
        };
    }

    private static boolean send(ObjectiveStatePayload.Entry entry,
                                ObjectiveActionPayload payload) {
        if (entry == null || payload == null) {
            return false;
        }
        PacketDistributor.sendToServer(payload);
        lastActionInstance = payload.instanceId();
        return true;
    }

    private static UUID parseId(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            // A malformed id from the server is a protocol bug, not a client one; dropping the
            // action keeps the client from sending a packet the server will reject anyway.
            return null;
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
    }

    // ------------------------------------------------------------------ HUD

    @SubscribeEvent
    public static void onRenderGui(RenderGuiEvent.Post event) {
        if (ENTRIES.isEmpty()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        GuiGraphics graphics = event.getGuiGraphics();
        if (fieldTracker.getAsBoolean()) return;
        int width = graphics.guiWidth();
        int y = Math.max(6, topRightMinY.getAsInt());
        // Top-right, under the effect icons: the left side is occupied by the stratagem panel
        //  added, and two overlapping panels is a bug report waiting to happen.
        int right = width - 6;
        for (ObjectiveStatePayload.Entry entry : ENTRIES) {
            if (entry.state() == ObjectiveState.CLEANUP) {
                continue;
            }
            int colour = colourFor(entry);
            // Every visible string is a translation key resolved here, on the client. The server
            // sends keys and numbers; it never sends a rendered sentence, so one mission reads
            // correctly in every language and the definition files stay language-neutral.
            Component title = titleFor(entry);
            int titleWidth = minecraft.font.width(title);
            graphics.drawString(minecraft.font, title, right - titleWidth, y, colour, true);
            y += 10;
            Component detail = detailLine(entry);
            int detailWidth = minecraft.font.width(detail);
            graphics.drawString(minecraft.font, detail, right - detailWidth, y, 0xFFFFFF, true);
            y += 12;
            if (y > graphics.guiHeight() / 2) {
                break;
            }
        }
    }

    /** The tracked objective's name, prefixed so a side objective is distinguishable at a glance. */
    private static Component titleFor(ObjectiveStatePayload.Entry entry) {
        Component name = Component.translatable(objectiveKey(entry)).withStyle(entry.primary()
                ? ChatFormatting.GOLD : ChatFormatting.GRAY);
        Component prefix = Component.translatable(entry.primary() ? "hd2objectives.hud.primary"
                : "hd2objectives.hud.secondary");
        // `Component` is the immutable interface and has no append; only MutableComponent does. The
        // chain therefore starts from `empty()`, which is mutable.
        return Component.empty().append(prefix).append(" ").append(name);
    }

    /**
     * The objective's name key.
     *
     * <p>Built from the definition's {@code debugName}, which holds the bare id
     * ({@code terminal_upload}) rather than a display string, so the same definition serves every
     * language. An id with no entry in the language file renders as the key itself, which is ugly
     * but honest — and it is a missing translation, not a missing objective.
     */
    private static String objectiveKey(ObjectiveStatePayload.Entry entry) {
        return "hd2objectives.objective." + entry.label();
    }

    /** The step's name key, derived from the step id the server sent. */
    private static String stepKey(String stepId) {
        return "hd2objectives.step." + stepId;
    }

    /**
     * The read-out line under the objective's name.
     *
     * <p>Assembled as a list of translatable parts rather than as one concatenated sentence: word
     * order and separators differ between languages, and a server that concatenated them could only
     * ever produce the order it happened to know.
     */
    private static Component detailLine(ObjectiveStatePayload.Entry entry) {
        return detailLine(entry,true);
    }
    private static Component detailLine(ObjectiveStatePayload.Entry entry,boolean showPercent) {
        MutableComponent line = entry.stepId().startsWith("echo_") || entry.stepId().startsWith("field_")
                ? Component.literal(entry.stepLabel().replace("{key}",interact==null?"":interact.getTranslatedKeyMessage().getString()))
                : Component.translatable(stepKey(entry.stepId())).copy();
        if (showPercent && entry.state().isLive()) {
            line.append("  ").append(Component.literal(entry.percent() + "%"));
        }
        if (entry.holdTicksRemaining() > 0) {
            line.append("  ").append(Component.translatable("hd2objectives.hud.hold",
                    String.format(java.util.Locale.ROOT, "%.1f",
                            entry.holdTicksRemaining() / 20.0)));
        }
        if (distanceTo(player(), entry) >= 0.0) {
            line.append("  ").append(Component.translatable("hd2objectives.hud.distance",
                    Long.toString(Math.round(distanceTo(player(), entry)))));
        }
        if (entry.state().isTerminal()) {
            line.append("  ").append(Component.translatable("hd2objectives.hud." + entry.state()
                    .name().toLowerCase(java.util.Locale.ROOT)));
        }
        return line;
    }

    private static int colourFor(ObjectiveStatePayload.Entry entry) {
        return switch (entry.state()) {
            case COMPLETED -> 0x55FF55;
            case FAILED -> 0xFF5555;
            case CANCELLED -> 0xAAAAAA;
            case COMPLETING -> 0xFFFF55;
            case ACTIVE -> entry.primary() ? 0xFFD700 : 0xFFFFFF;
            default -> 0xCCCCCC;
        };
    }

    // ------------------------------------------------------------------ markers

    /**
     * Draws a directional marker for every objective the server says is unfinished (section 17).
     *
     * <p>A screen-space indicator rather than a world-space billboard. The work order asks for a
     * marker and a distance and explicitly <b>not</b> for a map system, and the HUD layer is where a
     * marker that has to be readable through terrain belongs. It also keeps this class from needing
     * a render type of its own, which is what section 12's "playable Minecraft-style blockout now,
     * final art later" allows for a first version.
     *
     * <p>Compass-relative rather than camera-relative: the marker sits at a fixed offset for a fixed
     * world direction, so it does not jump around when the player looks up or down. Bounded by the
     * entry list, which is bounded by the mission's objective count.
     */
    private static void drawMarkers(GuiGraphics graphics, Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        int centreX = width / 2;
        int centreY = height / 2;
        int radius = Math.min(width, height) / 2 - 24;
        if (radius < 16) {
            return;
        }
        for (ObjectiveStatePayload.Entry entry : ENTRIES) {
            // The compass marker is the one place the pushed distance was still read, and there the
            // staleness mattered most: a marker whose number does not change as you walk towards it
            // is worse than no number, because it looks like the objective is not getting closer.
            if (entry.state().isTerminal()) {
                continue;
            }
            double dx = entry.anchorX() + 0.5 - player.getX();
            double dz = entry.anchorZ() + 0.5 - player.getZ();
            double horizontal = Math.sqrt(dx * dx + dz * dz);
            if (horizontal < 1.0E-4) {
                continue;
            }
            double yaw = Math.toRadians(player.getYRot());
            // Rotate the world direction into the player's frame: forward is -Z in vanilla's
            // convention, which is why the forward component is negated.
            double forward = -(dx * Math.sin(yaw) + dz * Math.cos(yaw)) / horizontal;
            double rightward = (dx * Math.cos(yaw) - dz * Math.sin(yaw)) / horizontal;
            int x = centreX + (int) (rightward * radius);
            int y = centreY - (int) (forward * radius);
            String label = (entry.primary() ? "\u25C6 " : "\u25C7 ")
                    + Math.round(distanceTo(player, entry)) + "m";
            int colour = entry.primary() ? 0xFFD700 : 0xCCCCCC;
            int textWidth = minecraft.font.width(label);
            graphics.drawString(minecraft.font, label, x - textWidth / 2, y, colour, true);
        }
    }

    /** A one-line debug string for the F3-style overlay and for the debug command echo. */
    public static String describeState() {
        if (ENTRIES.isEmpty()) {
            return "objectives: none";
        }
        StringBuilder sb = new StringBuilder("objectives=").append(ENTRIES.size())
                .append(" revision=").append(revision)
                .append(" seed=").append(missionSeed);
        for (ObjectiveStatePayload.Entry entry : ENTRIES) {
            sb.append('\n').append("  ").append(entry.primary() ? "P" : "S").append(' ')
                    .append(entry.definitionId()).append(' ').append(entry.state())
                    .append(' ').append(entry.percent()).append("% ")
                    .append(entry.stepId());
        }
        return sb.toString();
    }

    /** The category of the tracked entry, for the future selection UI. */
    public static ObjectiveCategory trackedCategory() {
        for (ObjectiveStatePayload.Entry entry : ENTRIES) {
            if (entry.primary()) {
                return entry.category();
            }
        }
        return null;
    }

    /** Localised component for a message key the server sent. Falls back to the raw key. */
    public static Component label(String key) {
        return Component.translatableWithFallback(key, key);
    }
}
