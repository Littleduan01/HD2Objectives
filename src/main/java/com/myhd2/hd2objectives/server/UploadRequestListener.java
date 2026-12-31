package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2weapons.stratagem.StratagemSelfCallEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.NeoForge;

import java.util.Set;

/**
 * The data-upload stratagem: another module asks, this module decides.
 *
 * <p><b>Why an event and not a call.</b> The stratagem system lives in HD2Weapons, which cannot
 * depend on this module without creating a cycle (HD2Objectives already compiles against
 * HD2Weapons). So HD2Weapons publishes a fact — "a self-targeted stratagem resolved at this
 * player's feet" — and this class is HD2Objectives' answer to it. HD2Weapons knows nothing about
 * terminals, objectives or uploads, and this module is free to decide the fact means nothing.
 *
 * <p><b>⚠️ The event is a request. It authorises nothing.</b> Everything below is re-derived from
 * the server's own state:
 *
 * <ol>
 *   <li>the stratagem id must be one this listener recognises at all
 *       ({@link #UPLOAD_STRATAGEMS}) — an unknown self-targeted stratagem is somebody else's
 *       business and is dropped silently;</li>
 *   <li>the event's world must be the world the player is in <i>now</i> — a stale request is
 *       dropped, and the authority checks the world again anyway;</li>
 *   <li>there must be an objective mission for the player's world — in the lobby the whole request
 *       ends here, having changed nothing;</li>
 *   <li>a target is <i>resolved</i> from the mission's own objective list by
 *       {@link UploadRequests#resolveTarget}, which uses the authority's own type, state and
 *       radius predicates;</li>
 *   <li>and then the request goes through {@link ObjectiveActionHandler#dispatch} — the same door
 *       the interact key uses — where all eleven of section 15's checks run again against the
 *       server's own position, liveness and state.</li>
 * </ol>
 *
 * <p>Points 3–5 are what make "a player who fires the sequence from the lobby changes nothing"
 * true structurally rather than by a special case: there is no mission, so there is no registry to
 * resolve against, so there is nothing to dispatch.
 *
 * <p><b>The player's position is read here, not taken from the event.</b> The event carries the
 * position the call resolved at (that is the identity of the request), but the routing uses
 * {@code player.getX()} and friends, because that is the value the authority is about to check —
 * one source of truth for "where is this player", read as late as possible.
 *
 * <p><b>Registered explicitly, not with {@code @EventBusSubscriber}.</b> This class's signature
 * mentions a HD2Weapons type, so on a server without HD2Weapons the annotation scan would fail
 * while loading this mod — turning "the upload feature is unavailable" into "the objective
 * framework does not start". {@code HD2Objectives} installs it inside a try/catch instead, and the
 * fallback is the interact key, which never depended on HD2Weapons.
 */
public final class UploadRequestListener {

    /**
     * The stratagem ids that mean "start the upload at the terminal I am standing at".
     *
     * <p>An explicit vocabulary rather than "any self-targeted stratagem": a future self-targeted
     * stratagem (a self-supply, a self-repair) must not silently start uploads because its caller
     * happened to be near a console. Adding a second upload stratagem to the data means adding its
     * id here — one line, in the module that owns the policy.
     */
    public static final Set<ResourceLocation> UPLOAD_STRATAGEMS = Set.of(
            ResourceLocation.fromNamespaceAndPath("hd2weapons", "data_upload"));

    /** The message a player gets when the request found nothing to upload. */
    public static final String NO_TERMINAL_KEY = "hd2objectives.upload.no_terminal";

    private UploadRequestListener() {
    }

    /**
     * Subscribes to the game bus. Called from the mod constructor inside a try/catch, so a missing
     * or older HD2Weapons costs this feature and nothing else.
     */
    public static void install() {
        NeoForge.EVENT_BUS.addListener(UploadRequestListener::onSelfCall);
    }

    /** The one entry point. Never throws: this runs on the server thread inside an event post. */
    public static void onSelfCall(StratagemSelfCallEvent event) {
        try {
            if (event == null || event.stratagemId() == null
                    || !UPLOAD_STRATAGEMS.contains(event.stratagemId())) {
                // Not an upload request. Silently, because a self-targeted stratagem that is none
                // of our business is not an error - it is another feature's event.
                return;
            }
            ServerPlayer player = event.player();
            if (player == null) {
                return;
            }
            if (!ObjectiveActionHandler.worldKeyOf(player).equals(event.dimensionKey())) {
                // The request was made in a world this player is no longer in. Dropped here and
                // checked again by the gate; the interaction must never be routed across worlds.
                return;
            }
            MissionObjectiveDirector director = ObjectiveDirectors.forPlayer(player);
            if (director == null) {
                // The lobby, or a mission that has ended. Nothing to resolve against, nothing
                // changed - this is the case the work order requires to be a no-op.
                notice(player, event.gameTick());
                return;
            }
            if (director.echo()!=null || director.field()!=null) return; // The v2 owner validates the bound upload before advancing.
            if (MissionRadar.tryUpload(director, player)) return;
            ObjectiveInstance target = UploadRequests.resolveTarget(director.registry().all(),
                    player.getX(), player.getY(), player.getZ());
            if (target == null) {
                notice(player, event.gameTick());
                return;
            }
            boolean accepted = ObjectiveActionHandler.dispatch(director, player,
                    target.instanceId(), ObjectiveActionType.ENGAGE, 0.0F);
            if (accepted) {
                HD2Objectives.logger().info(
                        "[HD2Objectives] upload request from {} started {} via the {} stratagem",
                        player.getName().getString(), target.shortId(), event.stratagemId());
            } else {
                // Either the authority refused it, or the action was a no-op. Only the first is
                // interesting, and neither is worth a log line per keystroke: the metrics count
                // refusals, and the definition's own cooldown is what bounds the rate.
                HD2Objectives.logger().debug(
                        "[HD2Objectives] upload request from {} for {} was not accepted",
                        player.getName().getString(), target.shortId());
            }
        } catch (RuntimeException e) {
            // A request that cannot be routed must not travel up into the event bus.
            HD2Objectives.logger().warn(
                    "[HD2Objectives] an upload request could not be routed: {}", e.toString());
        }
    }

    /** Tells the player there was nothing to upload, at most once per window. */
    private static void notice(ServerPlayer player, long gameTick) {
        if (!UploadRequests.noticeDue(player.getUUID(), gameTick)) {
            return;
        }
        // Sent on the action bar, not in chat: it is feedback about a key press, and chat is the
        // one place a repeated message is genuinely disruptive. The key, not the text, is what the
        // server sends - the client renders it in its own language.
        player.displayClientMessage(Component.translatable(NO_TERMINAL_KEY), true);
    }
}
