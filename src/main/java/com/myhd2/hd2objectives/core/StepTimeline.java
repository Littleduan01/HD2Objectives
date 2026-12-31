package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An ordered, validated list of {@link ObjectiveStep}s with a deterministic cursor
 *.
 *
 * <p>The timeline is pure data plus one integer. It never reads a clock: the caller supplies
 * {@code dtTick}, so the same inputs produce the same sequence offline, in a unit test and on a
 * live server. That is the whole reason the state machine can be simulated 10,000 times
 * (section 40) and the simulation result then means something.
 *
 * <p><b>Hold semantics.</b> A step with {@code holdTicks = N} advances after N ticks spent in it
 * <i>holding</i>. Holding is decided by the caller through {@link #advance}, which is how "the
 * player walked away, so the upload pauses" is expressed without a second flag: the caller
 * simply stops calling {@code advance} with {@code holding = true}, and the held-tick counter
 * stays where it is. Section 20 requires exactly that — pause, not reset.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class StepTimeline {

    private final List<ObjectiveStep> steps;
    private final Map<String, Integer> indexById;
    private int cursor;
    private int heldTicks;

    private StepTimeline(List<ObjectiveStep> steps, Map<String, Integer> indexById) {
        this.steps = List.copyOf(steps);
        this.indexById = Map.copyOf(indexById);
    }

    /**
     * Builds and validates a timeline.
     *
     * @throws IllegalArgumentException when the chain is broken — an unknown {@code next}, a
     *                                  cycle, a duplicate id, or no terminal step. A definition
     *                                  with a broken chain would otherwise hang an objective in
     *                                  {@code ACTIVE} forever with no error anywhere.
     */
    public static StepTimeline of(List<ObjectiveStep> steps) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("a timeline needs at least one step");
        }
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < steps.size(); i++) {
            ObjectiveStep step = steps.get(i);
            if (step == null) {
                throw new IllegalArgumentException("step " + i + " is null");
            }
            if (index.put(step.id(), i) != null) {
                throw new IllegalArgumentException("duplicate step id \"" + step.id() + "\"");
            }
        }
        int terminals = 0;
        for (ObjectiveStep step : steps) {
            if (step.isTerminalStep()) {
                terminals++;
                continue;
            }
            if (!index.containsKey(step.next())) {
                throw new IllegalArgumentException("step \"" + step.id() + "\" points at unknown "
                        + "step \"" + step.next() + "\"");
            }
        }
        if (terminals == 0) {
            throw new IllegalArgumentException("a timeline needs a terminal step (next == null); "
                    + "without one an objective can never finish");
        }
        // Walk the chain from the head. Anything not reached is either part of a cycle or an
        // orphan, and both mean the definition is not the linear progression the framework
        // promises. Detecting it here costs nothing and saves a stuck mission later.
        List<String> walked = new ArrayList<>();
        String currentId = steps.get(0).id();
        while (currentId != null) {
            if (walked.contains(currentId)) {
                throw new IllegalArgumentException("the step chain loops back to \"" + currentId
                        + "\"; a timeline must be linear");
            }
            walked.add(currentId);
            ObjectiveStep current = steps.get(index.get(currentId));
            currentId = current.next();
        }
        if (walked.size() != steps.size()) {
            List<String> orphans = new ArrayList<>(index.keySet());
            orphans.removeAll(walked);
            throw new IllegalArgumentException("unreachable step(s) " + orphans
                    + " - the chain from \"" + steps.get(0).id() + "\" never reaches them");
        }
        return new StepTimeline(steps, index);
    }

    // ------------------------------------------------------------------ queries

    public int size() {
        return steps.size();
    }

    public ObjectiveStep current() {
        return steps.get(cursor);
    }

    public int cursor() {
        return cursor;
    }

    public String currentId() {
        return current().id();
    }

    /** Ticks the current step has been held. Reset on every advance. */
    public int heldTicks() {
        return heldTicks;
    }

    public boolean atTerminalStep() {
        return current().isTerminalStep();
    }

    /** 0-based order of a step id, or -1 when it is not in this timeline. */
    public int indexOf(String stepId) {
        Integer i = indexById.get(stepId);
        return i == null ? -1 : i;
    }

    /** True when the cursor is at or past {@code stepId}. */
    public boolean reached(String stepId) {
        int i = indexOf(stepId);
        return i >= 0 && cursor >= i;
    }

    public List<ObjectiveStep> steps() {
        return steps;
    }

    /** A stable read-out for the HUD: {@code "UPLOADING (3/5)"}. */
    public String describe() {
        return current().id().toUpperCase(java.util.Locale.ROOT) + " (" + (cursor + 1)
                + "/" + steps.size() + ")";
    }

    // ------------------------------------------------------------------ mutation

    /**
     * Advances the timeline by one tick of "the step's condition holds".
     *
     * @return the step id that was entered, or null when the cursor did not move
     */
    public String advance() {
        return advance(1, true);
    }

    /**
     * @param dtTicks ticks to account for; must be positive
     * @param holding true when the current step's own condition holds this tick. When false the
     *                held-tick counter is left untouched, which is the "pause, do not reset"
     *                behaviour section 20 asks for.
     * @return the newly entered step id, or null when the cursor did not move
     */
    public String advance(int dtTicks, boolean holding) {
        if (dtTicks <= 0) {
            throw new IllegalArgumentException("dtTicks must be positive but was " + dtTicks);
        }
        ObjectiveStep step = current();
        if (!holding || step.holdTicks() == 0) {
            // A zero-hold step advances on the first tick it is current; a non-holding tick
            // leaves both the cursor and the hold counter alone.
            if (!holding) {
                return null;
            }
            return step.holdTicks() == 0 ? stepInto(step.next()) : null;
        }
        // Accumulate in chunks so a large dt cannot skip a whole step: a step that must be held
        // for 40 ticks cannot be satisfied by one 100-tick jump, which is what a lagging server
        // would otherwise hand us.
        int remaining = dtTicks;
        String entered = null;
        while (remaining > 0) {
            ObjectiveStep active = current();
            if (active.holdTicks() == 0) {
                String moved = stepInto(active.next());
                if (moved == null) {
                    return entered;
                }
                entered = moved;
                continue;
            }
            int needed = active.holdTicks() - heldTicks;
            int spend = Math.min(remaining, needed);
            heldTicks += spend;
            remaining -= spend;
            if (heldTicks >= active.holdTicks()) {
                String moved = stepInto(active.next());
                if (moved == null) {
                    return entered;
                }
                entered = moved;
            }
        }
        return entered;
    }

    /**
     * Rewinds or fast-forwards to a named step. Used by the debug commands only
     * (section 36: {@code /hd2objective activate <id>}). Refuses unknown ids rather than
     * silently doing nothing.
     */
    public boolean jumpTo(String stepId) {
        Integer target = indexById.get(stepId);
        if (target == null) {
            return false;
        }
        cursor = target;
        heldTicks = 0;
        return true;
    }

    /** Back to the head step, hold counter cleared. */
    public void reset() {
        cursor = 0;
        heldTicks = 0;
    }

    private String stepInto(String nextId) {
        if (nextId == null) {
            return null;
        }
        Integer next = indexById.get(nextId);
        if (next == null) {
            return null;
        }
        cursor = next;
        heldTicks = 0;
        return nextId;
    }
}
