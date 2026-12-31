package com.myhd2.hd2objectives.core;

import java.util.UUID;

/**
 * The objective event API.
 *
 * <p>A sealed interface with one record per event, delivered through
 * {@link Listener}. <b>Not a global event bus.</b> Section 31 asks for the events to exist and
 * warns against abusing a bus to provide them: a NeoForge-wide event would let any mod subscribe
 * to another mod's objective lifecycle, would fire on the wrong thread if a subscriber asked it
 * to, and would make "who owns this objective" unanswerable. These events are mission-local and
 * are delivered synchronously, on the server thread, to listeners a mission registered.
 *
 * <p>Every payload is a primitive, an id or an enum — the same rule section 7 states for the
 * runtime instance, and for the same reason: a listener that captured a {@code ServerPlayer}
 * from an event would keep that player alive for the length of a mission.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public sealed interface ObjectiveEvent {

    /** The objective instance this event is about. */
    UUID instanceId();

    /** The definition id, denormalised so a listener does not need the registry. */
    String definitionId();

    /** Mission tick at which the event happened. */
    int tick();

    /** Emitted once, when the instance enters the registry. */
    record ObjectiveCreated(UUID instanceId, String definitionId, int tick, int x, int y, int z,
                            PlacementSource source) implements ObjectiveEvent {
    }

    /** Emitted when DORMANT -&gt; AVAILABLE. */
    record ObjectiveAvailable(UUID instanceId, String definitionId, int tick)
            implements ObjectiveEvent {
    }

    /** Emitted when the objective starts (either AVAILABLE -&gt; ACTIVE). */
    record ObjectiveActivated(UUID instanceId, String definitionId, int tick,
                              UUID activatedBy) implements ObjectiveEvent {
    }

    /**
     * Emitted when progress changed meaningfully.
     *
     * <p>This event is already the <i>meaningful</i> one: section 16 forbids pushing a packet per
     * tick, and the runtime raises this only when the integer percentage moves. A listener
     * therefore never has to apply its own throttle to avoid a log storm.
     */
    record ObjectiveProgressed(UUID instanceId, String definitionId, int tick, int percent,
                               double value, double cap, String stepId) implements ObjectiveEvent {
    }

    /** Emitted when the step timeline's cursor moved. */
    record ObjectiveStepChanged(UUID instanceId, String definitionId, int tick, String fromStep,
                                String toStep) implements ObjectiveEvent {
    }

    /** Emitted once, on the transition into COMPLETED. */
    record ObjectiveCompleted(UUID instanceId, String definitionId, int tick,
                              ObjectiveConclusion conclusion, int durationTicks)
            implements ObjectiveEvent {
    }

    /** Emitted once, on the transition into FAILED. */
    record ObjectiveFailed(UUID instanceId, String definitionId, int tick,
                           ObjectiveConclusion conclusion) implements ObjectiveEvent {
    }

    /** Emitted once, on the transition into CANCELLED. */
    record ObjectiveCancelled(UUID instanceId, String definitionId, int tick,
                              ObjectiveConclusion conclusion) implements ObjectiveEvent {
    }

    /**
     * Emitted when a guard was requested and the encounter director answered.
     *
     * <p>Carries the outcome rather than only the request, because "the guard fired" and "the
     * guard fired and the planner refused it" produce identical logs otherwise, and section 41's
     * integration test needs to distinguish them.
     */
    record ObjectiveGuardTriggered(UUID instanceId, String definitionId, int tick,
                                   GuardTrigger trigger, String profile, int baseBudget,
                                   long encounterSeed, boolean placed)
            implements ObjectiveEvent {
    }

    /** Emitted when the instance is cleaned up and about to leave the registry. */
    record ObjectiveCleanedUp(UUID instanceId, String definitionId, int tick)
            implements ObjectiveEvent {
    }

    /**
     * A receiver. Registered per mission; nothing global.
     *
     * <p>Implementations are called on the server thread inside the director's tick, so they must
     * not block, must not allocate per call, and must not throw: the dispatcher catches and logs,
     * but a throwing listener still costs the mission a tick's worth of objective progress.
     */
    @FunctionalInterface
    interface Listener {
        void onObjectiveEvent(ObjectiveEvent event);
    }

    /** A listener that ignores everything; convenient default and useful in tests. */
    Listener NOOP = event -> {
    };
}
