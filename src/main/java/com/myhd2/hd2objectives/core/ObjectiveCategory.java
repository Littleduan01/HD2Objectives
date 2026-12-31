package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * Primary vs. secondary.
 *
 * <p>Category is not decoration: it decides whether the objective blocks mission completion
 * ({@link #PRIMARY}), whether the HUD puts it in the tracked slot or the side list
 * ({@link #isTracked()}), and whether the mission result counts it as required. It is a separate
 * axis from {@code type} on purpose — a nest can be a primary objective in one mission and an
 * optional side objective in the next, and encoding that in the type would mean two definitions
 * per combination.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum ObjectiveCategory {

    /** Required. The mission cannot be considered successful unless every primary is complete. */
    PRIMARY,

    /** Optional. Contributes to the result but never blocks it. */
    SECONDARY;

    public static ObjectiveCategory parse(String raw, ObjectiveCategory fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown category \"" + raw
                    + "\" (expected primary or secondary)");
        }
    }

    /** True when the default HUD should track this objective's marker. */
    public boolean isTracked() {
        return this == PRIMARY;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
