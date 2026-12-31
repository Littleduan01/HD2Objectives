package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * The failure rule (section 34).
 *
 * <p>Section 34 asks the first version to support exactly three endings: a timeout, a mission
 * cancel and a world unload. Mission cancel and world unload are framework-level and therefore
 * not represented here at all — they are the director's {@code cancel}/{@code close} paths and
 * apply to every objective regardless of its definition. A definition only chooses which of the
 * <i>objective-local</i> rules can end it.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum FailureRule {

    /** Only the mission can end this objective early. */
    NONE,

    /** {@code timeoutTicks} after activation, the objective fails. */
    TIMEOUT,

    /**
     * The objective's own physical structure was destroyed (the terminal block broken, the dish
     * torn down).
     *
     * <p>Not the same as a nest node being destroyed: a node's destruction is <i>progress</i>.
     * This rule is about the thing the player was supposed to protect.
     */
    STRUCTURE_DESTROYED;

    public static FailureRule parse(String raw, FailureRule fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown failureRule \"" + raw
                    + "\" (expected one of none, timeout, structure_destroyed)");
        }
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** True when the definition must carry a positive {@code timeoutTicks}. */
    public boolean requiresTimeout() {
        return this == TIMEOUT;
    }
}
