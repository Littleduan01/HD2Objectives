package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveType;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * In-process upload requests: <b>which</b> objective one refers to, and how often a player may be
 * told there is none.
 *
 * <p><b>What this is for.</b> HD2's upload is started by entering a stratagem code while standing at
 * the objective, not by holding an interact key. That code lives in HD2Weapons, which cannot depend
 * on this module, so it arrives as a public event (see {@link UploadRequestListener}). This class is
 * the part of the answer that is pure logic: turn "a player at this position" into "this objective,
 * or none", and decide whether the player should be told about "none".
 *
 * <p><b>⚠️ A resolved objective is a candidate, not a permission.</b>
 * {@link #resolveTarget} answers a <i>routing</i> question using the same numbers the authority
 * uses, so that its answer cannot be wider than the authority's reach:
 *
 * <ul>
 *   <li>the type filter is {@link ObjectiveType#TERMINAL_UPLOAD} — a nest is not a terminal;</li>
 *   <li>the state filter is {@link ObjectiveActionGate#acceptsActions}, which is the authority's own
 *       predicate rather than a second interpretation of it;</li>
 *   <li>the radius is {@code definition().interactionRadius()} — <b>the same field</b>
 *       {@code ObjectiveActionHandler} checks. Using a larger number here would resolve objectives
 *       the authority then refuses, which shows up as an "invalid action" in the metrics and as
 *       nothing at all for the player.</li>
 * </ul>
 *
 * Even with all three, the answer is still only a candidate: whoever receives it must call
 * {@link ObjectiveActionHandler#dispatch}, which re-runs {@link ObjectiveActionGate#screen} against
 * the server's own position, world, liveness and state. Nothing here grants anything.
 *
 * <p><b>Bounded and pruned.</b> The notice table holds one entry per player who asked within the
 * last {@link #NOTICE_WINDOW_TICKS} ticks — at most the online player count — and entries are
 * dropped by age on every call, on logout, and on shutdown. It is not a cache that has to be
 * remembered about.
 *
 * <p><b>⚠️ ONE CLOCK.</b> The notice window is compared on the caller-supplied tick, which is
 * HD2Weapons' {@code StratagemRuntime.now()} — the overworld game time — and never on a mission
 * tick. A mission world's tick counter restarts at zero, so a window written in one world and read
 * in another would either silence a message for the rest of the mission (negative difference) or
 * repeat it on every call. That is the same failure {@code StratagemRuntime.now()} documents.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class UploadRequests {

    /**
     * How long a player is not told again that there is no terminal in range. 5 seconds.
     *
     * <p>This is a backstop, not the rate limiter: the stratagem itself costs the player a five
     * keystroke code to enter, and a per-player cooldown on the definition applies on top. The
     * message exists so a player who does the right thing in the wrong place learns why nothing
     * happened; it must not become a chat flood for somebody leaning on the keys.
     */
    public static final int NOTICE_WINDOW_TICKS = 100;

    /** Player id -&gt; the tick their last "no terminal here" notice was sent at. */
    private static final Map<UUID, Long> LAST_NOTICE = new HashMap<>();

    private UploadRequests() {
    }

    /**
     * The objective an upload request from this position refers to, or null when there is none.
     *
     * <p>The <b>nearest</b> eligible terminal wins, rather than every terminal in range: one code
     * must start one upload. Two terminals inside one interaction radius is a placement accident,
     * and starting both would be a mystery rather than a feature.
     *
     * @param objectives the mission's own objective list — never the world's entity or block lists
     * @param x          the caller's position, as the server knows it
     * @param y          as above
     * @param z          as above
     */
    public static ObjectiveInstance resolveTarget(Collection<ObjectiveInstance> objectives,
                                                  double x, double y, double z) {
        if (objectives == null) {
            return null;
        }
        ObjectiveInstance best = null;
        double bestDistanceSquared = Double.MAX_VALUE;
        for (ObjectiveInstance instance : objectives) {
            if (instance == null || instance.isCleanedUp()) {
                continue;
            }
            if (instance.definition().type() != ObjectiveType.TERMINAL_UPLOAD) {
                continue;
            }
            if (!ObjectiveActionGate.acceptsActions(instance)) {
                continue;
            }
            double radius = instance.definition().interactionRadius();
            if (!instance.isWithin(x, y, z, radius)) {
                continue;
            }
            double distanceSquared = instance.distanceSquaredTo(x, y, z);
            if (distanceSquared < bestDistanceSquared) {
                bestDistanceSquared = distanceSquared;
                best = instance;
            }
        }
        return best;
    }

    /**
     * True when this player may be told "there is no terminal in range" now, and records the
     * attempt when it returns true.
     *
     * <p>{@code gameTick < 0} means the caller could not read a clock; the notice is then allowed
     * every time rather than silenced forever. Losing a throttle is recoverable, losing the message
     * is the failure the player actually notices.
     */
    public static boolean noticeDue(UUID playerId, long gameTick) {
        if (playerId == null) {
            return false;
        }
        prune(gameTick);
        Long last = LAST_NOTICE.get(playerId);
        if (last != null && gameTick >= 0L && last <= gameTick
                && gameTick - last < NOTICE_WINDOW_TICKS) {
            return false;
        }
        LAST_NOTICE.put(playerId, gameTick);
        return true;
    }

    /** Drops a player's notice record: logout, death, dimension change. */
    public static void forget(UUID playerId) {
        if (playerId != null) {
            LAST_NOTICE.remove(playerId);
        }
    }

    /** Drops everything. Server shutdown and the leak assertion. */
    public static void clear() {
        LAST_NOTICE.clear();
    }

    /** Entries currently held. Asserted to return to zero by the offline test. */
    public static int trackedPlayers() {
        return LAST_NOTICE.size();
    }

    /**
     * Drops entries older than one window that are still holding a value.
     *
     * <p>Age-based rather than count-based so the table cannot be grown by anything an outsider
     * controls: an entry only exists between one player's request and one window later. An entry
     * written with an unknown clock ({@code < 0}) is treated as stale, because it can never be
     * compared again — and dropping it costs at most one extra notice.
     */
    private static void prune(long gameTick) {
        if (LAST_NOTICE.isEmpty() || gameTick < 0L) {
            return;
        }
        LAST_NOTICE.values().removeIf(last -> last < 0L
                || gameTick - last >= NOTICE_WINDOW_TICKS);
    }
}
