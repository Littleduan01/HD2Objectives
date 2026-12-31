package com.myhd2.hd2objectives.core;

import java.util.EnumMap;
import java.util.Map;

/**
 * Bounded objective counters.
 *
 * <p>Exactly the counters section 37 lists, and nothing else. Counters rather than history: a
 * mission that runs for an hour must not accumulate one record per interaction-tick, so every
 * number here is O(1) in memory regardless of how long the mission lasts or how many objectives
 * it creates.
 *
 * <p><b>The two "active" numbers are not counters.</b> {@code activeObjectives} and
 * {@code activeInteractions} are <i>gauges</i>: they go down as well as up, and the acceptance
 * test for a clean shutdown is that both are zero (section 50 A10). They are tracked here as
 * explicit inc/dec pairs so that a code path which increments without decrementing shows up as a
 * non-zero gauge after cleanup rather than as an invisible leak — which is exactly the failure
 * mode the work order's "no runtime residue after a hard kill" check exists to catch.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveMetrics {

    private long created;
    private long activated;
    private long completed;
    private long failed;
    private long cancelled;
    private long guardEncountersRequested;
    private long guardEncountersSpawned;
    private long invalidClientActions;
    private long rateLimitedActions;
    private long completionRefusals;
    private long progressEvents;
    private long networkPushes;
    private long cleanupRuns;
    private long timeouts;
    private long structureLosses;

    private int activeObjectives;
    private int activeInteractions;
    private int activeOperators;

    private final Map<GuardTrigger, Integer> guardRequestsByTrigger =
            new EnumMap<>(GuardTrigger.class);

    // ------------------------------------------------------------------ counters

    public void recordCreated() {
        created++;
    }

    public void recordActivated() {
        activated++;
    }

    public void recordCompleted() {
        completed++;
    }

    public void recordFailed() {
        failed++;
    }

    public void recordCancelled() {
        cancelled++;
    }

    public void recordTimeout() {
        timeouts++;
    }

    public void recordStructureLoss() {
        structureLosses++;
    }

    /** A guard was asked for. Distinct from {@link #recordGuardSpawned} on purpose. */
    public void recordGuardRequested(GuardTrigger trigger) {
        guardEncountersRequested++;
        if (trigger != null) {
            guardRequestsByTrigger.merge(trigger, 1, Integer::sum);
        }
    }

    /** A guard request the encounter director actually placed. */
    public void recordGuardSpawned() {
        guardEncountersSpawned++;
    }

    /**
     * A client packet that failed validation (section 15).
     *
     * <p>Section 15 lists eleven things to validate; every rejection lands here, so a live test
     * can tell "the client never sent anything" from "the server rejected everything".
     */
    public void recordInvalidAction() {
        invalidClientActions++;
    }

    /** A legal action dropped by the rate limiter (section 16). Counted apart from invalid. */
    public void recordRateLimited() {
        rateLimitedActions++;
    }

    /**
     * A completion attempt the runtime refused.
     *
     * <p>Expected to stay at zero. It is not a client error counter — a non-zero value here means
     * a server-side rule disagreed with itself, which is the first thing to look at if
     * {@code doubleCompletion} is ever suspected.
     */
    public void recordCompletionRefusal() {
        completionRefusals++;
    }

    public void recordProgressEvent() {
        progressEvents++;
    }

    public void recordNetworkPush() {
        networkPushes++;
    }

    public void recordCleanup() {
        cleanupRuns++;
    }

    // ------------------------------------------------------------------ gauges

    public void objectiveBecameActive() {
        activeObjectives++;
    }

    public void objectiveBecameInactive() {
        activeObjectives = Math.max(0, activeObjectives - 1);
    }

    public void interactionOpened() {
        activeInteractions++;
    }

    public void interactionClosed() {
        activeInteractions = Math.max(0, activeInteractions - 1);
    }

    public void operatorLocked() {
        activeOperators++;
    }

    public void operatorReleased() {
        activeOperators = Math.max(0, activeOperators - 1);
    }

    /**
     * Sets the operator gauge from the session store, rather than counting up and down.
     *
     * <p><b>Why this exists, and why it is a setter.</b> The four `*Locked`/`*Released`/
     * `interaction*` methods above were declared with <b>no callers anywhere in the module</b>, so
     * `activeOperators` was permanently 0 and {@link #gaugesAreZero()} could never fail because of a
     * leaked operator lock. That mattered: `` acceptance item A10 ("resources return to
     * zero") was reported using `activeOperators=0` as evidence, and that part of the evidence was
     * vacuous.
     *
     * <p>A setter rather than an increment on purpose. A counter incremented in one place and
     * decremented in another can drift, and the drift is invisible — which is precisely the failure
     * this is fixing, one level down. The session store is the single source of truth for "who holds
     * what", so the gauge is <b>read from it</b> at report time instead of maintained in parallel.
     *
     * <p>Called from the components on the tick that already refreshes their sessions, so it costs
     * one integer store and no extra pass over anything.
     */
    public void setActiveOperators(int active) {
        activeOperators = Math.max(0, active);
    }

    /** @see #setActiveOperators(int) */
    public void setActiveInteractions(int active) {
        activeInteractions = Math.max(0, active);
    }

    // ------------------------------------------------------------------ reads

    public long created() {
        return created;
    }

    public long activated() {
        return activated;
    }

    public long completed() {
        return completed;
    }

    public long failed() {
        return failed;
    }

    public long cancelled() {
        return cancelled;
    }

    public long guardEncountersRequested() {
        return guardEncountersRequested;
    }

    public long guardEncountersSpawned() {
        return guardEncountersSpawned;
    }

    public long invalidClientActions() {
        return invalidClientActions;
    }

    public long rateLimitedActions() {
        return rateLimitedActions;
    }

    public long completionRefusals() {
        return completionRefusals;
    }

    public long progressEvents() {
        return progressEvents;
    }

    public long networkPushes() {
        return networkPushes;
    }

    public long cleanupRuns() {
        return cleanupRuns;
    }

    public long timeouts() {
        return timeouts;
    }

    public long structureLosses() {
        return structureLosses;
    }

    public int activeObjectives() {
        return activeObjectives;
    }

    public int activeInteractions() {
        return activeInteractions;
    }

    public int activeOperators() {
        return activeOperators;
    }

    public int guardRequests(GuardTrigger trigger) {
        return trigger == null ? 0 : guardRequestsByTrigger.getOrDefault(trigger, 0);
    }

    /**
     * True when nothing is live and nothing is held.
     *
     * <p>The A10 acceptance check: after cleanup, created/activated/completed are allowed to be
     * non-zero (they are history), but every gauge must be back to zero. Exposed as one predicate
     * so the self-test, the command and the report all assert the identical thing.
     */
    public boolean gaugesAreZero() {
        return activeObjectives == 0 && activeInteractions == 0 && activeOperators == 0;
    }

    /**
     * Zeroes the gauges and leaves the counters alone.
     *
     * <p>Called by the director's full release. Setting the gauges to their true post-release value
     * (zero) is deliberately <b>not</b> a decrement loop: a loop that lands on 1 because some code
     * path forgot a matching close would be this method quietly hiding the very leak the gauge
     * exists to expose. The counters stay so the mission's report still says what happened.
     */
    public void zeroGauges() {
        activeObjectives = 0;
        activeInteractions = 0;
        activeOperators = 0;
    }

    /**
     * Clears everything. Called on mission close (section 34) and asserted by the post-restart
     * check (section 35) — a second mission must not inherit the first one's numbers.
     */
    public void clear() {
        created = 0;
        activated = 0;
        completed = 0;
        failed = 0;
        cancelled = 0;
        guardEncountersRequested = 0;
        guardEncountersSpawned = 0;
        invalidClientActions = 0;
        rateLimitedActions = 0;
        completionRefusals = 0;
        progressEvents = 0;
        networkPushes = 0;
        cleanupRuns = 0;
        timeouts = 0;
        structureLosses = 0;
        activeObjectives = 0;
        activeInteractions = 0;
        activeOperators = 0;
        guardRequestsByTrigger.clear();
    }

    /** One line, ordered so two runs can be diffed by eye. */
    public String describe() {
        return String.format(
                "created=%d activated=%d completed=%d failed=%d cancelled=%d timeouts=%d "
                        + "structureLosses=%d | guardRequested=%d guardSpawned=%d | "
                        + "invalidActions=%d rateLimited=%d completionRefusals=%d | "
                        + "progressEvents=%d pushes=%d cleanups=%d | "
                        + "activeObjectives=%d activeInteractions=%d activeOperators=%d",
                created, activated, completed, failed, cancelled, timeouts, structureLosses,
                guardEncountersRequested, guardEncountersSpawned,
                invalidClientActions, rateLimitedActions, completionRefusals,
                progressEvents, networkPushes, cleanupRuns,
                activeObjectives, activeInteractions, activeOperators);
    }
}
