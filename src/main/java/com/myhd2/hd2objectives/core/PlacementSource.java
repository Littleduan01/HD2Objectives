package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * Where an objective's anchor came from (section 11).
 *
 * <p>Today every objective in a real session comes from {@link #DEBUG} or {@link #MANUAL}: the
 * work order explicitly defers procedural mission layout to a later task, and says the first
 * version works from hand-placed anchors. The field exists now, rather than being added when
 * layout arrives, for two reasons:
 *
 * <ul>
 *   <li>A debug-created objective has to be <b>recognisable as such</b> after the fact. The debug
 *       commands are supposed to be visibly overrides (section 36), and a result summary that
 *       cannot distinguish "the mission placed five terminals" from "somebody typed
 *       {@code /hd2objective create} five times" is a result summary nobody can trust.</li>
 *   <li>{@link #MISSION_LAYOUT} and {@link #STRUCTURE_MARKER} are the two seams the later task
 *       will plug into. Naming them now costs one enum and documents the intended direction.</li>
 * </ul>
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum PlacementSource {

    /** A hand-written anchor in a definition file, or a world coordinate from a command. */
    MANUAL,

    /**
     * Created by a debug command.
     *
     * <p>Treated as an override everywhere it matters: the mission result records it, and the
     * guard path still spawns but the metrics distinguish it.
     */
    DEBUG,

    /** Reserved: a procedural layout pass chose this position. */
    MISSION_LAYOUT,

    /** Reserved: a structure marker in the world (a datapack structure, a map marker) did. */
    STRUCTURE_MARKER;

    public static PlacementSource parse(String raw, PlacementSource fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown placement source \"" + raw
                    + "\" (expected one of manual, debug, mission_layout, structure_marker)");
        }
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** True when a human placed this rather than the mission. */
    public boolean isOverride() {
        return this == DEBUG;
    }
}
