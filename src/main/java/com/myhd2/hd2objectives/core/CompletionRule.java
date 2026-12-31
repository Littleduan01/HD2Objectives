package com.myhd2.hd2objectives.core;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * The completion rule: what "done" means for an objective (section 6).
 *
 * <p>Kept as data rather than as a subclass per objective type. The three vertical slices differ
 * in their <i>mechanics</i> — a terminal accumulates ticks, a dish aligns an axis, a nest counts
 * destroyed nodes — but all three agree on the shape of the finish line: either a bar filled, a
 * count reached, or a step chain walked to its end. Encoding those three as a rule lets the
 * director own the completion check once, which is precisely what section 63 asks for: adding a
 * fourth objective must not mean writing a fourth completion path.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum CompletionRule {

    /**
     * The progress bar reaching its cap.
     *
     * <p>The terminal's {@code uploadSeconds} becomes the cap's rate, so "100%" and "the upload
     * finished" are the same statement and cannot drift apart.
     */
    PROGRESS_FULL,

    /**
     * The step chain reaching its terminal step.
     *
     * <p>Used where the finish is a sequence rather than an amount — the radar's
     * {@code ALIGNED -> LINKED} handshake.
     */
    FINAL_STEP,

    /**
     * {@code destroyedCount >= requiredCount}.
     *
     * <p>Same arithmetic as {@link #PROGRESS_FULL} but a different <i>meaning</i>, and the
     * distinction is load-bearing for the mission result: "the nest lost 5 of 5 nodes" and "the
     * upload reached 100%" are summarised differently, and a rule that could only be read back as
     * a percentage would lose that. The runtime enforces the same no-double-count guarantee for
     * both.
     */
    NODE_COUNT;

    /** The rules that are decided by an accumulated number rather than by the step cursor. */
    private static final Set<CompletionRule> NUMERIC =
            EnumSet.of(PROGRESS_FULL, NODE_COUNT);

    public static CompletionRule parse(String raw, CompletionRule fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown completionRule \"" + raw
                    + "\" (expected one of progress_full, final_step, node_count)");
        }
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** True when progress has to be accumulated for this rule to become satisfiable. */
    public boolean isNumeric() {
        return NUMERIC.contains(this);
    }
}
