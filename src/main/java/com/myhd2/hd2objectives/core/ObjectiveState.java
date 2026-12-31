package com.myhd2.hd2objectives.core;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The objective state machine's alphabet.
 *
 * <p><b>Why an enum and not booleans.</b> The work order forbids assembling state out of
 * booleans, and the reason is concrete: with {@code active}/{@code done}/{@code failed} flags
 * there are eight combinations, of which five are nonsense, and every reader has to guess which
 * five. Here there are seven values, one of which is the initial one, three of which are
 * terminal, and the legal edges are written down exactly once — in {@link #canTransitionTo}.
 *
 * <p><b>Terminal means terminal.</b> {@link #COMPLETED}, {@link #FAILED} and {@link #CANCELLED}
 * have no outgoing edge to {@link #ACTIVE} (or to anything else except {@link #CLEANUP}). A
 * completed objective cannot be re-activated by a second network packet, a second explosion, or
 * a debug command that fires twice — the transition itself is the guard, so no caller has to
 * remember to write {@code if (!done)}.
 *
 * <p><b>Why a separate {@link #CLEANUP}.</b> "Finished" and "released" are different facts. An
 * objective that is {@code COMPLETED} still owns a marker, possibly a placed structure and a
 * registered subscriber list; mission teardown has to be able to walk those and release them
 * without pretending the objective was never completed. Collapsing the two would make the
 * mission result unable to tell "this objective completed and was cleaned up" from "this
 * objective vanished".
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum ObjectiveState {

    /**
     * Known to the registry but not yet offered to players.
     *
     * <p>Reachable from creation and from {@link #CLEANUP}. It exists so a mission can stage
     * objectives ahead of time (and so a debug command can create one without starting it).
     */
    DORMANT,

    /** Offered to players: visible on the HUD, marker live, interaction possible. */
    AVAILABLE,

    /** Started. Progress accumulates; guard triggers may fire. */
    ACTIVE,

    /**
     * The completion rule is satisfied but the terminal bookkeeping has not run yet.
     *
     * <p>Deliberately a distinct state rather than "jump straight to COMPLETED": the guard
     * trigger {@code ON_COMPLETE_PREPARE} fires here (section 18), which is what makes
     * "defend while the upload verifies" expressible without a second flag.
     */
    COMPLETING,

    /** Successfully finished. Terminal. */
    COMPLETED,

    /** Failed by its failure rule (timeout, destruction, explicit debug fail). Terminal. */
    FAILED,

    /** Cancelled by the mission (shutdown, admin, world unload). Terminal. */
    CANCELLED,

    /**
     * Resources released; the instance is on its way out of the registry.
     *
     * <p>The only state a terminal state may move to, and the only state from which an instance
     * may return to {@link #DORMANT} (a mission that reuses an objective slot).
     */
    CLEANUP;

    /** The three states nothing may leave except into {@link #CLEANUP}. */
    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }

    /** True while progress may still change. */
    public boolean isLive() {
        return this == AVAILABLE || this == ACTIVE || this == COMPLETING;
    }

    /** True once the objective has finished successfully and has not been torn down yet. */
    public boolean isSuccessful() {
        return this == COMPLETED;
    }

    /** The state the HUD should treat as "this objective is over", success or not. */
    public boolean isFinishedForDisplay() {
        return isTerminal();
    }

    private static final Map<ObjectiveState, Set<ObjectiveState>> EDGES = Map.of(
            DORMANT, EnumSet.of(AVAILABLE, CANCELLED, CLEANUP),
            AVAILABLE, EnumSet.of(ACTIVE, CANCELLED, FAILED, CLEANUP),
            // COMPLETING is the only non-terminal state a live objective may reach, and
            // COMPLETING may not fall back to ACTIVE: once the completion rule is satisfied the
            // only honest outcomes are "finish" or "the mission took it away".
            ACTIVE, EnumSet.of(COMPLETING, COMPLETED, FAILED, CANCELLED, CLEANUP),
            COMPLETING, EnumSet.of(COMPLETED, FAILED, CANCELLED, CLEANUP),
            COMPLETED, EnumSet.of(CLEANUP),
            FAILED, EnumSet.of(CLEANUP),
            CANCELLED, EnumSet.of(CLEANUP),
            CLEANUP, EnumSet.of(DORMANT)
    );

    /**
     * The single source of truth for legal transitions.
     *
     * <p>Every state change in the framework goes through this method — the director, the debug
     * commands and the interaction components all ask here rather than each carrying its own
     * {@code if}. A self-transition is never legal: writing the same state twice is a caller
     * bug (usually a duplicated event), and accepting it would hide exactly the double-complete
     * case section 44 asks to be impossible.
     */
    public boolean canTransitionTo(ObjectiveState target) {
        if (target == null) {
            return false;
        }
        Set<ObjectiveState> allowed = EDGES.get(this);
        return allowed != null && allowed.contains(target);
    }

    /** Never null; the empty set means "terminal, nothing but cleanup". */
    public Set<ObjectiveState> allowedTargets() {
        return EDGES.getOrDefault(this, Set.of());
    }

    /** Compact display form used by the HUD and the debug commands. */
    public String displayName() {
        return switch (this) {
            case DORMANT -> "Dormant";
            case AVAILABLE -> "Available";
            case ACTIVE -> "Active";
            case COMPLETING -> "Completing";
            case COMPLETED -> "Complete";
            case FAILED -> "Failed";
            case CANCELLED -> "Cancelled";
            case CLEANUP -> "Cleanup";
        };
    }
}
