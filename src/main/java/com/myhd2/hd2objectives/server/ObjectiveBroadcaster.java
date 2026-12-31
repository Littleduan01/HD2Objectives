package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;
import com.myhd2.hd2objectives.net.ObjectiveStatePayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pushes the objective tracker to clients.
 *
 * <p><b>Dirty state, not a tick loop push.</b> Section 16 lists the three moments the server may
 * push — a state change, a meaningful progress change, an interaction open/close — and section 45
 * forbids per-tick work. So this class never pushes on a timer: every push is reachable only from an
 * accepted action, a state or progress event, or an explicit late-join snapshot request. There is
 * deliberately no catch-up interval, because a periodic push is exactly the "server pushes every N
 * ticks" pattern the work order rules out.
 *
 * <p><b>Per-player revision, not a broadcast.</b> Each player tracks the revision they last
 * received, so a player who already has the current state is skipped. Without that, a
 * five-objective mission with four players would send twenty payloads for one change, and the
 * payload is O(objectives) — the amplification section 4.2 warns about.
 *
 * <p>Distances are per player, so the snapshot is rebuilt per recipient. That is the only per-player
 * cost, and it is one pass over the mission's objectives, never over the world.
 *
 * <p><b>The revision map is the one unbounded-growth risk here</b>, so every exit path calls
 * {@link #forget}, and {@link #trackedPlayers()} exists to be asserted against zero.
 */
public final class ObjectiveBroadcaster {

    private static final java.util.Set<UUID> OFFERED_UPLOAD = new java.util.HashSet<>();
    private static final Map<UUID, Integer> LAST_REVISION = new HashMap<>();
    private static final Map<UUID, Integer> LAST_PUSH_TICK = new HashMap<>();

    /**
     * Each player's last-known proximity answer, per objective: {@code "instanceId=1"} or
     * {@code "instanceId=0"}.
     *
     * <p><b>Why a revision-only staleness test was not enough.</b> Whether the player is close
     * enough to press the button is a per-player fact that depends on where they are standing, and
     * the revision only changes when the <i>mission</i> changes. So a player could walk from thirty
     * blocks away to touching a terminal and receive nothing, because no revision had moved — their
     * last entry still said "out of range". On the HUD this was a distance that never changed, and
     * on the input path it was worse: the client refuses to send an interaction for an entry it
     * believes is out of range, so the interact key silently did nothing while the player stood
     * inside the radius. Live evidence: a screenshot showing "8 m" while the player was 0.46 blocks
     * from the terminal, with {@code invalidActions=0} on the server, which proves the packet was
     * never sent rather than rejected.
     *
     * <p>Stored as a compact string rather than a nested map so the whole per-player record stays
     * one map entry — the same map that already had to be pruned.
     */
    private static final Map<UUID, String> LAST_PROXIMITY = new HashMap<>();

    private ObjectiveBroadcaster() {
    }

    /**
     * Sends the current tracker to every player in the director's world whose copy is stale.
     *
     * <p>Called after an accepted action and after any state or progress change. Never on a timer.
     */
    public static int pushTo(MissionObjectiveDirector director, ServerLevel level) {
        return pushTo(director, level, null);
    }

    /**
     * The same staleness check, over a caller-supplied player list.
     *
     * <p>Exists so the director can drive the check without holding a {@code ServerLevel} (section 7):
     * it asks its {@code WorldView} for the players and hands them here. The decision about whether
     * anything needs sending is identical either way.
     */
    public static int pushTo(MissionObjectiveDirector director, List<ServerPlayer> players) {
        if (director == null || director.isClosed() || players == null) {
            return 0;
        }
        int sent = 0;
        for (ServerPlayer player : players) {
            if (player == null) {
                continue;
            }
            boolean missionMoved = isStale(player, director.revision());
            boolean proximityMoved = proximityChanged(player, director);
            if ((missionMoved || proximityMoved) && sendTo(director, player)) {
                sent++;
            }
        }
        return sent;
    }

    /**
     * Sends the tracker to every given player, stale or not.
     *
     * <p>For the one change the staleness detector cannot express: a release. See
     * {@code MissionObjectiveDirector.pushTrackerNow} for why a release is invisible to it. This is
     * still not a timer — it is called from a component's release hook, once per objective release,
     * and it re-uses {@link #sendTo}, so the per-player bookkeeping is updated exactly as an ordinary
     * push updates it.
     *
     * @return how many payloads were sent
     */
    public static int pushNow(MissionObjectiveDirector director, List<ServerPlayer> players) {
        if (director == null || director.isClosed() || players == null) {
            return 0;
        }
        int sent = 0;
        for (ServerPlayer player : players) {
            if (player != null && sendTo(director, player)) {
                sent++;
            }
        }
        return sent;
    }

    /**
     * @param only restrict to one player, or null for everyone in the level
     * @return how many payloads were sent
     */
    public static int pushTo(MissionObjectiveDirector director, ServerLevel level,
                             ServerPlayer only) {
        if (director == null || level == null || director.isClosed()) {
            return 0;
        }
        List<ServerPlayer> players = only == null ? level.players() : List.of(only);
        int sent = 0;
        for (ServerPlayer player : players) {
            // Two reasons to send: the mission moved, or this player's own proximity answer moved.
            // The second is what makes walking up to a terminal reach the client at all.
            boolean missionMoved = isStale(player, director.revision());
            boolean proximityMoved = proximityChanged(player, director);
            if ((missionMoved || proximityMoved) && sendTo(director, player)) {
                sent++;
            }
        }
        return sent;
    }

    /**
     * Recomputes the player's proximity answer for every objective and reports whether it differs
     * from the last one sent.
     *
     * <p>Cost is one pass over the mission's objectives for one player — bounded by
     * {@code MAX_OBJECTIVES_PER_MISSION} and independent of world size, which is the same shape as
     * {@code snapshotFor} and the reason section 45's "no per-tick world scan" rule is not bent by
     * this. It is called from the director's tick, not from a timer of its own.
     *
     * @return true when at least one objective's answer changed, in which case the player needs a
     *         fresh tracker
     */
    private static boolean proximityChanged(ServerPlayer player, MissionObjectiveDirector director) {
        ObjectiveUiSnapshot snapshot;
        try {
            snapshot = director.snapshotFor(player.getUUID());
        } catch (RuntimeException e) {
            return false;
        }
        StringBuilder sb = new StringBuilder(64);
        for (ObjectiveUiSnapshot.Entry entry : snapshot.entries()) {
            sb.append(entry.instanceId()).append('=').append(entry.inRange() ? '1' : '0')
                    .append(';');
        }
        String now = sb.toString();
        String before = LAST_PROXIMITY.get(player.getUUID());
        LAST_PROXIMITY.put(player.getUUID(), now);
        // Published on every rebuild, NOT only when the string changed.
        //
        // The change detector answers "does this player need a new tracker", which is not the same
        // question as "what should their menu contain". A player who is standing at the terminal the
        // first time this runs has no previous answer to differ from — and if the publish sat behind
        // the change test, the stratagem would never be offered to exactly the player who is in the
        // right place. Publishing unconditionally is safe because the receiver de-duplicates: it
        // re-sends a loadout only when the answer actually moved, so a stationary player costs a set
        // lookup and no packet.
        if(director.echo()==null && director.field()==null)publishStratagemAvailability(player, snapshot);
        // A first-time player has no previous answer, and that is not a change: their late-join
        // snapshot already carries the current one, and reporting a change here would double-send.
        return before != null && !before.equals(now);
    }

    /**
     * Tells HD2Weapons which objective stratagems this player should see in their menu.
     *
     * <p><b>The direction problem this solves.</b> A {@code Category.OBJECTIVE} stratagem —
     * {@code hd2weapons:data_upload} — is offered only at the thing it operates (HD2 lists
     * 「上传数据」 at the terminal and nowhere else). Deciding that needs the mission's objectives and
     * this player's distance from them, which is knowledge that lives <i>here</i>; HD2Weapons cannot
     * ask for it, because the dependency runs one way (). So the fact is published and
     * HD2Weapons subscribes.
     *
     * <p><b>Why here.</b> This method already exists to answer "did this player's proximity answer
     * move", and a mission stratagem appearing or disappearing is exactly that event. Reusing it means
     * no new tick loop, no new change detector, and no second place that could disagree about whether
     * the player is near a terminal. It runs only when the answer actually changed, so a player
     * standing still costs nothing.
     *
     * <p><b>What is published is reachability, not a verdict.</b> Withdrawing a menu entry is not
     * authorisation: HD2Weapons re-checks the same predicate before acting on an input, and its own
     * sequence handling stays the only authority. If this never publishes, the stratagem simply never
     * appears — the visible, recoverable failure rather than a silent one.
     */
    private static void publishStratagemAvailability(ServerPlayer player,
                                                     ObjectiveUiSnapshot snapshot) {
        // Aggregate the entire snapshot. An out-of-range site must not mask one in reach.
        boolean available = player.isAlive() && !player.isSpectator() && uploadAvailable(snapshot);
        if (!available && !OFFERED_UPLOAD.remove(player.getUUID())) return;
        if (available) OFFERED_UPLOAD.add(player.getUUID());
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                new com.myhd2.hd2weapons.stratagem.StratagemAvailabilityEvent(
                        player.getUUID(), net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
                                "hd2weapons", "data_upload"), available));
    }

    static boolean uploadAvailable(ObjectiveUiSnapshot snapshot) {
        for (ObjectiveUiSnapshot.Entry entry : snapshot.entries()) {
            if (!entry.inRange() || entry.isFinished()) continue;
            if (entry.type() == com.myhd2.hd2objectives.core.ObjectiveType.TERMINAL_UPLOAD
                    || entry.type() == com.myhd2.hd2objectives.core.ObjectiveType.RADAR_STATION
                    && ("radar_ready".equals(entry.stepId()) || "uploading".equals(entry.stepId())))
                return true;
        }
        return false;
    }

    /**
     * Pushes to one player.
     *
     * @return true when a payload was sent; false when the player already had this revision, is in
     *         another world, or cannot receive the channel
     */
    public static boolean sendTo(MissionObjectiveDirector director, ServerPlayer player) {
        if (director == null || player == null || director.isClosed()) {
            return false;
        }
        if (!ObjectiveActionHandler.worldKeyOf(player).equals(director.worldKey())) {
            // The player changed dimension between the event and this call. Sending the tracker of a
            // world they are not in would put markers on the HUD that cannot be walked to.
            return false;
        }
        if (!canReceive(player)) {
            // A client without the mod. Not an error and not logged per event: an optional channel
            // that spams a warning for every vanilla client is a log nobody reads.
            return false;
        }
        ObjectiveUiSnapshot snapshot = director.snapshotFor(player.getUUID());
        int revision = director.revision();
        try {
            PacketDistributor.sendToPlayer(player, ObjectiveStatePayload.of(snapshot, revision));
            director.metrics().recordNetworkPush();
            LAST_REVISION.put(player.getUUID(), revision);
            LAST_PUSH_TICK.put(player.getUUID(), director.currentTickPublic());
            return true;
        } catch (RuntimeException e) {
            com.myhd2.hd2objectives.HD2Objectives.logger().warn(
                    "[HD2Objectives] could not send the tracker to {}: {}",
                    player.getName().getString(), e.toString());
            return false;
        }
    }

    /**
     * The late-join snapshot (section 43).
     *
     * <p>A player who joins mid-mission must receive the current objective state. Implemented by
     * forgetting their revision and then sending: a freshly joined player has no recorded revision,
     * so the ordinary path would already send, but forgetting first makes the intent explicit and
     * makes a reconnect after a dimension change behave the same way.
     */
    public static boolean sendLateJoinSnapshot(MissionObjectiveDirector director,
                                               ServerPlayer player) {
        if (director == null || player == null) {
            return false;
        }
        forget(player);
        return sendTo(director, player);
    }

    /**
     * Sends an empty tracker, clearing the HUD.
     *
     * <p>Used when a mission ends or a player leaves it. Without this the last tracker a client
     * received would stay on screen for the rest of the session — a HUD showing completed objectives
     * from a mission that no longer exists.
     */
    public static boolean sendEmpty(ServerPlayer player) {
        if (player == null || !canReceive(player)) {
            return false;
        }
        try {
            PacketDistributor.sendToPlayer(player,
                    new ObjectiveStatePayload(List.of(), 0, 0L));
            forget(player);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ per-player state

    private static boolean isStale(ServerPlayer player, int revision) {
        Integer last = LAST_REVISION.get(player.getUUID());
        return last == null || last != revision;
    }

    /**
     * Drops a player's tracker bookkeeping.
     *
     * <p>Called on logout and on dimension change. This is the one unbounded-growth risk in the
     * class: a map keyed by player id that is never pruned grows with every player who ever joined.
     */
    public static void forget(ServerPlayer player) {
        if (player == null) {
            return;
        }
        LAST_REVISION.remove(player.getUUID());
        LAST_PUSH_TICK.remove(player.getUUID());
        LAST_PROXIMITY.remove(player.getUUID());
        OFFERED_UPLOAD.remove(player.getUUID());
    }

    /** Mission tick of a player's last push, or -1. Diagnostics only. */
    public static int lastPushTick(ServerPlayer player) {
        Integer tick = player == null ? null : LAST_PUSH_TICK.get(player.getUUID());
        return tick == null ? -1 : tick;
    }

    /** Entries currently held. Asserted to return to zero by the leak check. */
    public static int trackedPlayers() {
        return LAST_REVISION.size();
    }

    /** Drops everything. Server shutdown and the post-mission leak assertion. */
    public static void clear() {
        LAST_REVISION.clear();
        LAST_PUSH_TICK.clear();
        LAST_PROXIMITY.clear();
        OFFERED_UPLOAD.clear();
    }

    /**
     * True when the client negotiated the objective channel.
     *
     * <p>Uses NeoForge's own negotiation rather than a version handshake of our own: the framework
     * must not grow a second protocol for a question the loader already answers.
     */
    public static boolean canReceive(ServerPlayer player) {
        return canReceive(player, ObjectiveStatePayload.TYPE_ID);
    }

    static boolean canReceive(ServerPlayer player, net.minecraft.resources.ResourceLocation channel) {
        if (player == null || player.connection == null || player.connection.getConnection().channel() == null) {
            return false;
        }
        try {
            return NetworkRegistry.hasChannel(player.connection, channel);
        } catch (RuntimeException e) {
            // A connection that is not fully negotiated yet. Reporting "cannot receive" is correct
            // and keeps this method total.
            return false;
        }
    }
}
