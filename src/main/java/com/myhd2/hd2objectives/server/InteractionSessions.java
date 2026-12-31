package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.ObjectiveInstance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interaction and operator-lock sessions.
 *
 * <p>Two things that look similar and are not:
 *
 * <ul>
 *   <li><b>An interaction session</b> — "this player is using the terminal". Several may exist at
 *       once, and the terminal's progress rule explicitly does not stack them: at least one legal
 *       participant means progress, two participants do not mean double progress (section 20).</li>
 *   <li><b>An operator lock</b> — "this player is driving the dish". Section 26 asks the first
 *       version for a single active operator, with other players observing.</li>
 * </ul>
 *
 * <p><b>Sessions are keyed by player id, never by a player object.</b> Section 7 forbids keeping a
 * {@code ServerPlayer} reference, and the practical reason is stronger than the rule: a session
 * that held the player would keep the entity alive after a logout, and would have to be invalidated
 * by a check somebody could forget. A UUID cannot go stale — it simply stops resolving.
 *
 * <p><b>Every session has an owner and an expiry.</b> Section 4.2 lists unbounded allocation as
 * something that must be prevented, and "a map that grows one entry per player per objective and is
 * never pruned" is exactly that. A session is dropped when its owner logs out, dies, leaves range,
 * stops being valid for {@link #sessionTimeoutTicks()} ticks, or when the objective is released.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class InteractionSessions {

    /** How long a session survives without a fresh, valid interaction. */
    public static final int DEFAULT_TIMEOUT_TICKS = 40;

    private final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private final int timeoutTicks;
    private UUID operatorId;

    /** One player's session. */
    public record Session(UUID playerId, UUID instanceId, int startedTick, int lastValidTick,
                          boolean operator) {

        /** Ticks since the session was last confirmed valid. */
        public int idleTicks(int nowTick) {
            return Math.max(0, nowTick - lastValidTick);
        }

        public int durationTicks(int nowTick) {
            return Math.max(0, nowTick - startedTick);
        }
    }

    public InteractionSessions() {
        this(DEFAULT_TIMEOUT_TICKS);
    }

    /**
     * @param timeoutTicks how long a session survives without a fresh valid interaction; clamped
     *                     into a sane range so a caller cannot accidentally disable expiry, which
     *                     would turn this map into the unbounded growth section 4.2 forbids
     */
    public InteractionSessions(int timeoutTicks) {
        this.timeoutTicks = Math.max(1, Math.min(20 * 60 * 5, timeoutTicks));
    }

    /** Session timeout in ticks. */
    public int sessionTimeoutTicks() {
        return timeoutTicks;
    }

    // ------------------------------------------------------------------ open / close

    /**
     * Opens or refreshes a session.
     *
     * <p>Refreshing an existing session updates {@code lastValidTick} and leaves
     * {@code startedTick} alone — a player who keeps interacting has one session, not one per tick.
     *
     * @param wantOperator true to also take the operator lock, if it is free or already theirs
     * @return true when the player now holds a session; false when they were refused the lock
     */
    public boolean open(UUID playerId, UUID instanceId, int tick, boolean wantOperator) {
        if (playerId == null || instanceId == null) {
            return false;
        }
        Session existing = sessions.get(playerId);
        boolean isOperator = existing != null && existing.operator();
        if (wantOperator && !isOperator) {
            isOperator = operatorId == null || operatorId.equals(playerId);
            if (!isOperator) {
                // Section 26: a single active operator. A second player is not rejected from the
                // objective - they simply do not get the lock, which is why this returns false
                // rather than throwing.
                return existing != null;
            }
            operatorId = playerId;
        }
        if (existing == null) {
            sessions.put(playerId, new Session(playerId, instanceId, tick, tick, isOperator));
        } else {
            sessions.put(playerId, new Session(playerId, instanceId, existing.startedTick(), tick,
                    isOperator));
        }
        return true;
    }

    /** True when the player already holds a session on this objective. */
    public boolean has(UUID playerId, UUID instanceId) {
        Session session = playerId == null ? null : sessions.get(playerId);
        return session != null && session.instanceId().equals(instanceId);
    }

    /** Confirms a session is still valid. Returns false when there was nothing to confirm. */
    public boolean touch(UUID playerId, int tick) {
        Session session = playerId == null ? null : sessions.get(playerId);
        if (session == null) {
            return false;
        }
        sessions.put(playerId, new Session(session.playerId(), session.instanceId(),
                session.startedTick(), tick, session.operator()));
        return true;
    }

    /**
     * Closes a player's session (section 43).
     *
     * <p>Called on logout, death and dimension change. It clears <b>only</b> the session and the
     * operator lock: section 43 is explicit that these three events must not cancel the objective.
     * A player dying next to a half-uploaded terminal is a setback for them, not for the mission.
     */
    public boolean close(UUID playerId) {
        Session removed = playerId == null ? null : sessions.remove(playerId);
        if (playerId != null && playerId.equals(operatorId)) {
            operatorId = null;
        }
        return removed != null;
    }

    /** Closes every session belonging to one objective. Used when it is released. */
    public int closeAll(UUID instanceId) {
        if (instanceId == null) {
            return 0;
        }
        List<UUID> doomed = new ArrayList<>();
        for (Session session : sessions.values()) {
            if (session.instanceId().equals(instanceId)) {
                doomed.add(session.playerId());
            }
        }
        for (UUID playerId : doomed) {
            close(playerId);
        }
        return doomed.size();
    }

    /**
     * Drops sessions that have gone stale.
     *
     * <p>The single pruning point. Called once per director pass with the objective's own
     * neighbourhood already resolved, so a session whose owner walked away, logged out or died is
     * released by the same rule that governs everything else: it stopped being valid.
     *
     * @param valid a predicate answering "is this player still legitimately here?"
     * @return how many sessions were dropped
     */
    public int prune(int nowTick, java.util.function.Predicate<UUID> valid) {
        List<UUID> doomed = new ArrayList<>();
        for (Session session : sessions.values()) {
            if (nowTick - session.lastValidTick() > timeoutTicks || !valid.test(session.playerId())) {
                doomed.add(session.playerId());
            }
        }
        for (UUID playerId : doomed) {
            close(playerId);
        }
        return doomed.size();
    }

    // ------------------------------------------------------------------ reads

    public int sessionCount() {
        return sessions.size();
    }

    /**
     * How many players currently hold the operator lock on this objective: 0 or 1.
     *
     * <p>Exists so the metrics can be <b>read from here</b> instead of counted in parallel. The
     * operator gauge used to be maintained by increment/decrement methods that nothing called, so it
     * sat at 0 forever and the leak assertion it fed could never fail.
     *
     * <p>Derived from {@code operatorId}, which is the field the lock itself is stored in, so this
     * cannot disagree with {@link #holdsControls} — there is no second piece
     * of state to keep in step.
     */
    public int operatorCount() {
        return operatorId == null ? 0 : 1;
    }

    public boolean isEmpty() {
        return sessions.isEmpty();
    }

    /** Number of sessions belonging to one objective. */
    public int countFor(UUID instanceId) {
        int n = 0;
        for (Session session : sessions.values()) {
            if (session.instanceId().equals(instanceId)) {
                n++;
            }
        }
        return n;
    }

    /**
     * The participants in one objective, as ids.
     *
     * <p>The terminal's progress rule reads this: {@code size() > 0} means "at least one legal
     * player is present". It deliberately returns a list rather than a boolean so the HUD can say
     * "2 operators" without the framework having to guess — and so a future rule can distinguish
     * one from several without a new query.
     */
    public List<UUID> participants(UUID instanceId) {
        List<UUID> out = new ArrayList<>();
        for (Session session : sessions.values()) {
            if (session.instanceId().equals(instanceId)) {
                out.add(session.playerId());
            }
        }
        return Collections.unmodifiableList(out);
    }

    public UUID operatorId() {
        return operatorId;
    }

    /**
     * True when this player is currently holding this objective's controls.
     *
     * <p>For the radar that is the adjustment wheel: the player who pressed the interact key has
     * their hands on it, and while they do the four direction keys steer the dish instead of moving
     * them. This method is the <b>only</b> answer to "is the wheel held" anywhere in the module, and
     * that is the point of it: the fact is <i>derived</i> from the session rather than mirrored into
     * a second flag, so every path that releases a session ({@link #close}, {@link #closeAll},
     * {@link #prune}, {@link #clear}) releases the hold in the same statement. There is no
     * {@code holding} boolean that a caller could forget to clear, and nothing to keep in sync.
     *
     * <p><b>What used to sit next to this method, and why it is gone.</b> There was a
     * {@code mayOperate(playerId)} that also answered <i>true when nobody held the lock</i>, so that
     * a first adjustment packet could take the wheel without a separate ENGAGE round trip. It was
     * removed after it cost a live player control of their own character: pressing W at the dish
     * took the lock through that leniency, the client mirrored "you are on the wheel", movement
     * suppression engaged, and the key that had just grabbed the wheel was also the key that could
     * no longer move them. Walking up to a dish and pressing the steering keys is not an obscure
     * thing to do, so the leniency was buying a saved round trip at the price of a trap.
     *
     * <p>It was <b>deleted rather than left unused</b> on purpose: a permissive predicate with no
     * callers is an invitation to wire it back in, and the failure it produces is invisible on the
     * server (the session has usually timed out by the time anyone looks) and total on the client.
     * Taking the wheel is the interact key's job; nothing else may grant it.
     */
    public boolean holdsControls(UUID playerId) {
        Session session = playerId == null ? null : sessions.get(playerId);
        return session != null && session.operator();
    }

    /** Every session, for the debug command. */
    public List<Session> all() {
        return Collections.unmodifiableList(new ArrayList<>(sessions.values()));
    }

    /** Drops everything. Cleanup (section 34) and the leak assertion. */
    public void clear() {
        sessions.clear();
        operatorId = null;
    }

    public String describe() {
        if (sessions.isEmpty()) {
            return "sessions: none";
        }
        StringBuilder sb = new StringBuilder("sessions:");
        for (Session session : sessions.values()) {
            sb.append(' ').append(session.playerId().toString().substring(0, 8));
            if (session.operator()) {
                sb.append("(operator)");
            }
        }
        return sb.toString();
    }
}
