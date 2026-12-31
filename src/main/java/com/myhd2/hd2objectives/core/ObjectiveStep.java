package com.myhd2.hd2objectives.core;

/**
 * One step of an objective's type-specific progression.
 *
 * <p>The work order names the terminal's steps explicitly ({@code IDLE / CONNECTING /
 * UPLOADING / VERIFYING / DONE}). Those are not a terminal-only concept: the radar has
 * {@code SEARCHING / OPERATING / ALIGNED / LINKED} and the nest has
 * {@code INTACT / ENGAGED / CLEARED}. Rather than three parallel enums with three parallel
 * transition tables, the framework stores an ordered list of these on the definition and drives
 * every type through the same {@link StepTimeline}.
 *
 * <p>{@link #holdTicks} is what distinguishes a momentary step from a sustained one. A terminal
 * spends {@code 200} ticks uploading; a radar link requires the alignment to hold for
 * {@code 40} ticks. Both are "stay in this step for N ticks and then advance", which is why one
 * field covers both — and why the radar's {@code alignedTicks} counter (section 24) is the same
 * counter the timeline already keeps.
 *
 * @param id           stable identifier, lowercase, used by commands and by the HUD key
 * @param label        player-facing label; a translation key is produced from it on the client
 * @param holdTicks    ticks this step must be held before it advances; 0 = advance immediately
 * @param progressKind how progress behaves while this step is current
 * @param next         the step that follows; null for a terminal step
 */
public record ObjectiveStep(String id, String label, int holdTicks, ProgressKind progressKind,
                            String next) {

    /** How the progress bar behaves while a step is current. */
    public enum ProgressKind {
        /**
         * Progress does not move. Interaction is what advances the step, not time.
         * Used by the terminal's {@code IDLE} and {@code CONNECTING}.
         */
        NONE,
        /**
         * Progress accumulates while the step's own condition holds, and <b>pauses</b> when it
         * does not (section 20: "leaving pauses, it does not reset"). The terminal's
         * {@code UPLOADING} and the nest's {@code ENGAGED}.
         */
        ACCUMULATE,
        /**
         * Progress is a derived read-out rather than an accumulator — the radar's alignment is a
         * function of the current angle, so it cannot be "accumulated" without lying about what
         * the number means.
         */
        DERIVED,
        /** Progress is fixed at 100%. */
        FULL
    }

    public ObjectiveStep {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("a step needs an id");
        }
        if (holdTicks < 0) {
            throw new IllegalArgumentException("holdTicks must not be negative: " + holdTicks);
        }
        if (progressKind == null) {
            throw new IllegalArgumentException("step " + id + " needs a progress kind");
        }
        if (label == null || label.isBlank()) {
            label = id;
        }
    }

    /** True when this step is the last one in its timeline. */
    public boolean isTerminalStep() {
        return next == null;
    }

    public boolean holds() {
        return holdTicks > 0;
    }
}
