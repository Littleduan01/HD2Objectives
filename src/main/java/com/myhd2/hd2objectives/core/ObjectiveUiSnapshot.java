package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The tracked-objective view a client renders.
 *
 * <p>Section 17 asks the HUD to show the primary objective's name, its current step, its progress
 * and its outcome, and to distinguish secondaries. Section 43 adds that a player who joins
 * mid-mission must receive a snapshot of the current state. Both are answered by the same thing: a
 * flat, immutable, primitive-only list.
 *
 * <p><b>Why one type for the HUD and the late join.</b> They are the same question asked at
 * different times — "what should this player see right now?" — and answering it with two code
 * paths is how a late joiner ends up with a HUD that does not match the one everybody else has.
 * The per-player part is only the marker distances, which {@link Entry#distance} carries already
 * computed.
 *
 * <p><b>Flat and copyable.</b> No instance references, no maps, no live objects: the client is not
 * trusted with more than it renders, and a snapshot that survives being written to a packet is a
 * snapshot that cannot leak server state (section 14).
 *
 * <p><b>{@code holdingControls} is per viewer, like the distance.</b> It answers "is <i>this</i>
 * player holding this objective's controls right now" — for the radar, the adjustment wheel, which
 * is what makes the client hold the player still while the four direction keys steer the dish. It
 * is computed from the objective's own session state at the moment the entry is built, never stored
 * here, so a snapshot can never disagree with the session it came from.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public record ObjectiveUiSnapshot(List<Entry> entries, int revision, long missionSeed) {

    /** One objective as the client sees it. */
    public record Entry(String instanceId, String definitionId, String uiKey, String label,
                        ObjectiveCategory category, ObjectiveType type, ObjectiveState state,
                        String stepId, String stepLabel, int stepIndex, int stepCount,
                        int percent, boolean primary, int anchorX, int anchorY, int anchorZ,
                        double distance, boolean inRange, boolean canInteract,
                        String conclusion, int holdTicksRemaining, boolean guardActive,
                        boolean holdingControls) {

        /** True when the HUD should show this entry in the tracked slot. */
        public boolean isTracked() {
            return primary;
        }

        /** True when the objective is over, successfully or not. */
        public boolean isFinished() {
            return state.isTerminal();
        }

        /** Player-facing outcome line, or empty while the objective is still running. */
        public String outcomeLabel() {
            if (!state.isTerminal()) {
                return "";
            }
            return state.displayName();
        }

        /** A one-line HUD string. The client may reformat; this is the stable fallback. */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(primary ? "[PRIMARY] " : "[SIDE] ").append(label);
            sb.append(" - ").append(state.displayName());
            if (!stepId.isEmpty()) {
                sb.append(" (").append(stepLabel).append(' ').append(stepIndex + 1).append('/')
                        .append(stepCount).append(')');
            }
            if (state.isLive()) {
                sb.append(' ').append(percent).append('%');
            }
            if (distance >= 0.0) {
                sb.append(' ').append(Math.round(distance)).append('m');
            }
            return sb.toString();
        }
    }

    public ObjectiveUiSnapshot {
        entries = entries == null ? List.of()
                : java.util.Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public static ObjectiveUiSnapshot empty() {
        return new ObjectiveUiSnapshot(List.of(), 0, 0L);
    }

    /** The tracked (primary) entries, in the order the server sent them. */
    public List<Entry> tracked() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e.isTracked()) {
                out.add(e);
            }
        }
        return out;
    }

    /** The secondary entries. */
    public List<Entry> secondaries() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (!e.isTracked()) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * The markers a client should draw: everything that has an anchor and is not finished.
     *
     * <p>Bounded by the entry list, which is bounded by the mission's objective count — never by
     * the number of entities in the world (section 45).
     */
    public List<Entry> markers() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (!e.isFinished()) {
                out.add(e);
            }
        }
        return out;
    }

    public Entry find(String instanceId) {
        if (instanceId == null) {
            return null;
        }
        for (Entry e : entries) {
            if (e.instanceId().equals(instanceId)) {
                return e;
            }
        }
        return null;
    }

    /** True when nothing is worth sending; the server then sends nothing at all. */
    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int count(ObjectiveState state) {
        int n = 0;
        for (Entry e : entries) {
            if (e.state() == state) {
                n++;
            }
        }
        return n;
    }
}
