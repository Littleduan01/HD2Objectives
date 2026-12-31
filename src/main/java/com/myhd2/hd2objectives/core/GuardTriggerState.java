package com.myhd2.hd2objectives.core;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Guard idempotency.
 *
 * <p>Section 44 is blunt about what must be impossible: two explosions, two players, a duplicated
 * network packet or two events in one tick must still produce <b>one</b> completion and <b>one</b>
 * guard. The state machine handles the first; this class handles the second.
 *
 * <p><b>Why a set and not a boolean.</b> A definition may name one trigger today, but the
 * framework's whole point is that objective four needs no new Java. A single {@code guardFired}
 * boolean would silently mean "the ON_ACTIVATE guard fired" the day a definition wants both
 * {@code ON_PROGRESS_THRESHOLD} and {@code ON_COMPLETE_PREPARE}, and the second one would never
 * fire — a bug with no error message anywhere.
 *
 * <p><b>Counting, not just flagging.</b> {@link #attempts} is recorded as well, because "the
 * spawn was requested and the director refused it" is not the same as "the spawn happened". A
 * refused guard must not be retried forever (that is a per-tick log storm), so the trigger is
 * consumed either way — but the counter is what lets {@code /hd2objective status} report that the
 * guard was asked for and produced nothing, which is the one case a live test has to be able to
 * see.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class GuardTriggerState {

    /**
     * Hard ceiling on how many times one trigger may be requested for one objective.
     *
     * <p>1 is the correct value for every trigger section 18 lists, and the framework exposes it
     * as a constant rather than a field so a definition cannot raise it. A trigger that fires
     * twice is a second guard wave, which is a gameplay decision the work order did not ask for.
     */
    public static final int MAX_ATTEMPTS_PER_TRIGGER = 1;

    private final Set<GuardTrigger> fired = EnumSet.noneOf(GuardTrigger.class);
    private final Map<GuardTrigger, Integer> attempts = new EnumMap<>(GuardTrigger.class);
    private final Map<GuardTrigger, Integer> requestedAtTick = new EnumMap<>(GuardTrigger.class);
    private final Map<GuardTrigger, Integer> spawnedCount = new EnumMap<>(GuardTrigger.class);
    private final Map<GuardTrigger, Integer> refusedCount = new EnumMap<>(GuardTrigger.class);

    /**
     * True when this trigger has not been consumed yet and may be requested.
     *
     * <p>{@link GuardTrigger#NONE} is never requestable — a definition that says "no guard" must
     * not be able to spawn one through a caller that forgot to check the definition.
     */
    public boolean canRequest(GuardTrigger trigger) {
        if (trigger == null || trigger.isNone()) {
            return false;
        }
        return attempts.getOrDefault(trigger, 0) < MAX_ATTEMPTS_PER_TRIGGER;
    }

    /**
     * Consumes a trigger.
     *
     * @return true when this call is the one that consumed it, false when it was already consumed
     *         (in which case nothing changed)
     */
    public boolean consume(GuardTrigger trigger, int tick) {
        if (!canRequest(trigger)) {
            return false;
        }
        fired.add(trigger);
        attempts.merge(trigger, 1, Integer::sum);
        requestedAtTick.put(trigger, tick);
        return true;
    }

    /**
     * Records what the encounter director answered for a consumed trigger.
     *
     * <p>Ignored when the trigger was never requested: a result cannot exist for a request that
     * was not made, and accepting one would let a stray callback inflate the metrics.
     */
    public void recordOutcome(GuardTrigger trigger, boolean placed) {
        if (trigger == null || !fired.contains(trigger)) {
            return;
        }
        if (placed) {
            spawnedCount.merge(trigger, 1, Integer::sum);
        } else {
            refusedCount.merge(trigger, 1, Integer::sum);
        }
    }

    public boolean hasFired(GuardTrigger trigger) {
        return trigger != null && fired.contains(trigger);
    }

    /** True once any trigger at all has been consumed. */
    public boolean anyFired() {
        return !fired.isEmpty();
    }

    public int attempts(GuardTrigger trigger) {
        return trigger == null ? 0 : attempts.getOrDefault(trigger, 0);
    }

    public int spawned(GuardTrigger trigger) {
        return trigger == null ? 0 : spawnedCount.getOrDefault(trigger, 0);
    }

    public int refused(GuardTrigger trigger) {
        return trigger == null ? 0 : refusedCount.getOrDefault(trigger, 0);
    }

    /** Mission tick at which a trigger was consumed, or -1. */
    public int requestedAtTick(GuardTrigger trigger) {
        return trigger == null ? -1 : requestedAtTick.getOrDefault(trigger, -1);
    }

    /** A copy, so a caller cannot consume a trigger by mutating what it was handed. */
    public Set<GuardTrigger> firedTriggers() {
        return Set.copyOf(fired);
    }

    /** Total guard encounters this objective asked the director for. */
    public int totalRequested() {
        int total = 0;
        for (int n : attempts.values()) {
            total += n;
        }
        return total;
    }

    /** Total guard encounters the director actually placed for this objective. */
    public int totalSpawned() {
        int total = 0;
        for (int n : spawnedCount.values()) {
            total += n;
        }
        return total;
    }

    /** Total requests the director refused (budget, geometry, empty plan). */
    public int totalRefused() {
        int total = 0;
        for (int n : refusedCount.values()) {
            total += n;
        }
        return total;
    }

    /**
     * Clears everything (section 34: cleanup must release guard trigger state).
     *
     * <p>Also called by the debug commands and by an objective that is re-armed. It is a full
     * reset rather than a partial one on purpose: leaving {@code attempts} behind would make a
     * re-armed objective permanently unable to request a guard, which is a stuck state with no
     * visible cause.
     */
    public void clear() {
        fired.clear();
        attempts.clear();
        requestedAtTick.clear();
        spawnedCount.clear();
        refusedCount.clear();
    }

    public String describe() {
        if (fired.isEmpty()) {
            return "guard: not fired";
        }
        StringBuilder sb = new StringBuilder("guard:");
        for (GuardTrigger trigger : fired) {
            sb.append(' ').append(trigger.id())
                    .append("[t=").append(requestedAtTick.getOrDefault(trigger, -1))
                    .append(" spawned=").append(spawned(trigger))
                    .append(" refused=").append(refused(trigger))
                    .append(']');
        }
        return sb.toString();
    }
}
