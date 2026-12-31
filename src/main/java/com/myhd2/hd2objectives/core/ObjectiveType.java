package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * The three vertical slices  must deliver (section 5).
 *
 * <p>The task's own success criterion (section 63) is that objective number four needs no new
 * framework. That is why this enum has three values and not thirty: the three were chosen to
 * cover three different <i>mechanics</i>, not three pieces of content.
 *
 * <ul>
 *   <li>{@link #TERMINAL_UPLOAD} — a proximity interaction that accumulates over time while the
 *       player stays put ("interaction / progress").</li>
 *   <li>{@link #RADAR_STATION} — a continuous mechanical input judged against a world-space
 *       direction ("mechanical aiming").</li>
 *   <li>{@link #TERMINID_NEST} — an aggregate of destructible nodes driven by explosions
 *       ("destruction / combat").</li>
 * </ul>
 *
 * <p>A fourth objective that is one of these three with different numbers is a new JSON file and
 * zero Java. A fourth that is a genuinely new mechanic adds a value here plus one component —
 * which is the intended cost, and the reason the type is an explicit field of the definition
 * rather than something inferred from the parameters present.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum ObjectiveType {

    /** Terminal upload: approach, interact, upload, guard, complete (sections 20-21). */
    TERMINAL_UPLOAD,

    /** Radar station: operator lock, adjust axis, align, hold, link (sections 22-26). */
    RADAR_STATION,

    /** Terminid nest: destroy N nodes, aggregate, complete (sections 27-30). */
    TERMINID_NEST;

    public static ObjectiveType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("an objective definition needs a type");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return valueOf(normalized);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown objective type \"" + raw
                    + "\" (known: terminal_upload, radar_station, terminid_nest)");
        }
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** True when this type needs a placed structure (a block plus its block entity). */
    public boolean hasStructure() {
        return true;
    }

    /** True when the type drives progress from a continuous client input. */
    public boolean isInputDriven() {
        return this == RADAR_STATION;
    }
}
