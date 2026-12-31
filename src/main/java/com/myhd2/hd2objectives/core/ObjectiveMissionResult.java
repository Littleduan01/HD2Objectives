package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * The mission-local result.
 *
 * <p>Section 32 asks for a snapshot of what happened, explicitly <b>without</b> a database write
 * and <b>without</b> rewards. Section 33 adds the second requirement: a later task ('s
 * extraction) must be able to ask "are the primary objectives complete?" without walking the
 * objective map itself.
 *
 * <p><b>Why this is a separate type at all.</b> The alternative — letting a consumer iterate the
 * registry — makes every consumer responsible for the primary/secondary rule, the terminal-state
 * rule and the "a cancelled objective is not a failure" rule. Those rules would then exist in as
 * many copies as there are consumers, and the first one to get it subtly wrong produces a mission
 * that extracts successfully from an unfinished raid. One snapshot type, computed once, is the
 * whole point.
 *
 * <p><b>Immutable and detached.</b> The snapshot copies primitives; nothing in it points back at
 * a live instance. That is what lets it be handed to a plugin-messaging boundary or held across a
 * mission teardown without keeping the objective runtime alive.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public record ObjectiveMissionResult(UUID missionId, long missionSeed, List<Summary> summaries,
                                     boolean primaryComplete, boolean allComplete,
                                     boolean anyFailed, int primaryTotal, int primaryCompleted,
                                     int secondaryTotal, int secondaryCompleted, int failedCount,
                                     int cancelledCount, int createdCount,
                                     int missionTickAtSnapshot, boolean snapshotBeforeCleanup) {

    /** One objective's contribution, flattened. */
    public record Summary(UUID instanceId, String definitionId, ObjectiveType type,
                          ObjectiveCategory category, ObjectiveState state,
                          ObjectiveConclusion conclusion, int percent, String finalStep,
                          int durationTicks, int createdTick, int completedTick,
                          int anchorX, int anchorY, int anchorZ, PlacementSource placementSource,
                          int guardsRequested, int guardsSpawned) {

        /** True when this objective finished successfully. */
        public boolean isSuccess() {
            return state == ObjectiveState.COMPLETED;
        }

        /** True when this objective ended badly. A cancel is not a failure. */
        public boolean isFailure() {
            return state == ObjectiveState.FAILED;
        }

        /** True when the mission took it away rather than the players losing it. */
        public boolean isCancelled() {
            return state == ObjectiveState.CANCELLED;
        }

        /** True when it never ran and never will. */
        public boolean isDormant() {
            return state == ObjectiveState.DORMANT || state == ObjectiveState.AVAILABLE;
        }

        /** One line for the report and for {@code /hd2objective status}. */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(category.id()).append('/').append(type.id()).append("] ");
            sb.append(definitionId).append(" -> ").append(state.displayName());
            if (conclusion != ObjectiveConclusion.NONE) {
                sb.append(" (").append(conclusion.id()).append(')');
            }
            if (state.isLive()) {
                sb.append(' ').append(percent).append('%');
            }
            sb.append(" step=").append(finalStep);
            if (durationTicks > 0) {
                sb.append(' ').append(durationTicks).append('t');
            }
            if (guardsRequested > 0) {
                sb.append(" guard=").append(guardsSpawned).append('/').append(guardsRequested);
            }
            return sb.toString();
        }
    }

    /** An empty result, for a mission with no objectives at all. */
    public static ObjectiveMissionResult empty(UUID missionId, long missionSeed, int nowTick) {
        return new ObjectiveMissionResult(missionId, missionSeed, List.of(),
                true, true, false, 0, 0, 0, 0, 0, 0, 0, nowTick, false);
    }

    public ObjectiveMissionResult {
        summaries = summaries == null ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(summaries));
    }

    // ------------------------------------------------------------------ the section 33 queries

    /**
     * The query  is expected to call.
     *
     * <p>True when there is at least one primary objective and every one of them completed.
     * Vacuously true with no primary objectives at all: a mission that defines none has nothing
     * to block on, and returning false would make such a mission impossible to finish.
     */
    public boolean arePrimaryObjectivesComplete() {
        return primaryComplete;
    }

    /** True when <i>every</i> objective, primary and secondary, completed. */
    public boolean areAllObjectivesComplete() {
        return allComplete;
    }

    /** True when any objective failed. Cancellations do not count. */
    public boolean hasFailures() {
        return anyFailed;
    }

    /** The primary objectives that did not complete, in creation order. */
    public List<Summary> incompletePrimaries() {
        List<Summary> out = new ArrayList<>();
        for (Summary s : summaries) {
            if (s.category() == ObjectiveCategory.PRIMARY && !s.isSuccess()) {
                out.add(s);
            }
        }
        return out;
    }

    /** The objectives that failed, in creation order. */
    public List<Summary> failures() {
        List<Summary> out = new ArrayList<>();
        for (Summary s : summaries) {
            if (s.isFailure()) {
                out.add(s);
            }
        }
        return out;
    }

    /** Look one objective up by instance id. */
    public Summary find(UUID instanceId) {
        if (instanceId == null) {
            return null;
        }
        for (Summary s : summaries) {
            if (s.instanceId().equals(instanceId)) {
                return s;
            }
        }
        return null;
    }

    /**
     * Every objective the mission never finished, in creation order.
     *
     * <p>Used by the cleanup path: a snapshot taken before teardown is what proves the mission
     * knew what it was cancelling, and a snapshot taken after teardown must show the same
     * objectives with their original conclusions rather than an empty list.
     */
    public List<Summary> unfinished() {
        List<Summary> out = new ArrayList<>();
        for (Summary s : summaries) {
            if (s.state().isLive() || s.isDormant()) {
                out.add(s);
            }
        }
        return out;
    }

    public int totalGuardsRequested() {
        int total = 0;
        for (Summary s : summaries) {
            total += s.guardsRequested();
        }
        return total;
    }

    public int totalGuardsSpawned() {
        int total = 0;
        for (Summary s : summaries) {
            total += s.guardsSpawned();
        }
        return total;
    }

    /** Multi-line summary for the final report and for {@code /hd2objective result}. */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("mission=").append(missionId == null ? "-"
                : missionId.toString().substring(0, 8));
        sb.append(" objectives=").append(createdCount);
        sb.append(" primary=").append(primaryCompleted).append('/').append(primaryTotal);
        sb.append(" secondary=").append(secondaryCompleted).append('/').append(secondaryTotal);
        sb.append(" failed=").append(failedCount).append(" cancelled=").append(cancelledCount);
        sb.append(" primaryComplete=").append(primaryComplete);
        sb.append(" allComplete=").append(allComplete);
        sb.append(" guards=").append(totalGuardsSpawned()).append('/')
                .append(totalGuardsRequested());
        if (snapshotBeforeCleanup) {
            sb.append(" [pre-cleanup snapshot]");
        }
        for (Summary s : summaries) {
            sb.append('\n').append("  ").append(s.describe());
        }
        return sb.toString();
    }
}
