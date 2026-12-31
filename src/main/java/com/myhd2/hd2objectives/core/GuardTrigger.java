package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * When an objective may ask  for a guard encounter (section 18).
 *
 * <p>The trigger names are the interface between this module and the encounter director: the
 * director decides <i>what</i> spawns, the objective only decides <i>when</i> to ask. Section 19
 * is the reason there is no {@code ON_REINFORCEMENT} value here — a guard is a scripted
 * encounter, and anything a Terminid calls for itself keeps going through the breach path in
 * HD2Enemies. An objective that could trigger reinforcements would be a second reinforcement
 * system, which section 57 lists as an immediate STOP.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum GuardTrigger {

    /**
     * The objective never asks for a guard.
     *
     * <p>Present as an explicit value rather than "leave the field out" so that a definition
     * file says so on purpose: {@code "guardTrigger": "none"} is a decision, a missing key is an
     * accident, and {@code DefinitionValidator} treats the two differently.
     */
    NONE,

    /** The moment the objective enters {@code ACTIVE}. */
    ON_ACTIVATE,

    /**
     * The first time progress crosses the definition's threshold.
     *
     * <p>"First time" is enforced by the idempotency set, not by the threshold comparison: a
     * player who walks away and comes back crosses the same threshold again, and must not summon
     * a second wave for doing so.
     */
    ON_PROGRESS_THRESHOLD,

    /**
     * The moment the completion rule is satisfied and the objective enters {@code COMPLETING}.
     *
     * <p>This is what makes "hold the line while the upload verifies" expressible: the work is
     * done, but the objective is not over, and something is trying to stop it.
     */
    ON_COMPLETE_PREPARE,

    /** Generated sites are defended before the first interaction. */
    ON_APPROACH;

    public static GuardTrigger parse(String raw, GuardTrigger fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown guardTrigger \"" + raw
                    + "\" (expected one of none, on_activate, on_progress_threshold, "
                    + "on_complete_prepare, on_approach)");
        }
    }

    public boolean isNone() {
        return this == NONE;
    }

    /** Stable name used as the idempotency key and as the guard seed salt. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** True when this trigger is evaluated against progress rather than against a state edge. */
    public boolean isProgressBased() {
        return this == ON_PROGRESS_THRESHOLD;
    }
}
