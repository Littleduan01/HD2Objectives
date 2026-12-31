package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * Why an objective ended (sections 32, 34).
 *
 * <p>Recorded per objective and aggregated into the mission result. A bare {@code FAILED} answer
 * is not enough for the result snapshot the work order asks for: "the upload timed out" and "the
 * terminal was destroyed" are the same state and completely different mission outcomes, and the
 * player-facing summary has to say which happened.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum ObjectiveConclusion {

    /** Still running. The value a live objective carries. */
    NONE,

    /** The definition's completion rule was satisfied and the objective reached COMPLETED. */
    COMPLETION_RULE_MET,

    /** A debug command completed it (section 36). Marked separately so a result can be trusted. */
    DEBUG_COMPLETED,

    /** {@code timeoutTicks} elapsed after activation. */
    TIMEOUT,

    /** The objective's structure block was destroyed. */
    STRUCTURE_DESTROYED,

    /** A debug command failed it. */
    DEBUG_FAILED,

    /** The mission cancelled it — shutdown, admin action, world unload, or mission end. */
    MISSION_CANCELLED;

    /** True when this conclusion means the objective succeeded. */
    public boolean isSuccess() {
        return this == COMPLETION_RULE_MET;
    }

    /** True when this conclusion means the player was not the reason it failed. */
    public boolean isMissionLevel() {
        return this == MISSION_CANCELLED;
    }

    /**
     * True when the outcome was produced by a debug command rather than by gameplay.
     *
     * <p>Mirrors the POC marking of 's {@code MissionCombatContext}: an override is
     * structurally visible in the data rather than only in a log line, so a mission result can
     * never be mistaken for a legitimate one.
     */
    public boolean isDebugOverride() {
        return this == DEBUG_COMPLETED || this == DEBUG_FAILED;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Short player-facing reason. Not a translation key: the HUD maps it. */
    public String displayName() {
        return switch (this) {
            case NONE -> "";
            case COMPLETION_RULE_MET -> "Complete";
            case DEBUG_COMPLETED -> "Complete (debug)";
            case TIMEOUT -> "Out of time";
            case STRUCTURE_DESTROYED -> "Structure lost";
            case DEBUG_FAILED -> "Failed (debug)";
            case MISSION_CANCELLED -> "Mission ended";
        };
    }
}
