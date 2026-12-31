package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the step chain and the progress cap for a definition (sections 20, 24, 30).
 *
 * <p>Section 6 forbids the per-type numbers from being scattered across Java {@code if/else}
 * blocks. The exception that proves the rule is this class: <i>something</i> has to know that a
 * terminal's chain is {@code IDLE → CONNECTING → UPLOADING → VERIFYING → DONE} while a nest's is
 * {@code INTACT → ENGAGED → CLEARED}. That knowledge lives here, in one method with three arms, as
 * a <b>shape</b> rather than as numbers — every duration, radius and count still comes from the
 * definition. Adding a fourth objective type means adding one arm here and nothing else.
 *
 * <p><b>Why the chains are not in the JSON.</b> A step chain is the grammar of a mechanic, not a
 * tuning value; serialising it would let a definition describe a chain the component cannot drive,
 * and the resulting failure ("the objective never leaves CONNECTING") is exactly the kind of
 * silent stall the work order keeps asking to be made impossible. The numbers inside the chain are
 * data; the chain itself is code.
 *
 * <p><b>The cap.</b> {@link #capFor} is what the progress bar's 100% means:
 * <ul>
 *   <li>a terminal's upload is 100 "percent units", so the HUD reads naturally;</li>
 *   <li>a radar link is 1 unit, because there is nothing to count up;</li>
 *   <li>a nest is its node count, because "3 of 5 nodes" is the honest read-out and a percentage
 *       would round two different states onto the same number.</li>
 * </ul>
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveTimelines {

    /** Progress cap used by every percentage-based objective. */
    public static final double PERCENT_CAP = 100.0;

    private ObjectiveTimelines() {
    }

    /**
     * The progress cap for a definition.
     *
     * @throws IllegalArgumentException when a nest's node list is empty, which cannot happen for a
     *                                  validated definition but is checked rather than divided by
     */
    public static double capFor(ObjectiveDefinition definition) {
        if (definition == null) {
            throw new IllegalArgumentException("a definition is required");
        }
        return switch (definition.completionRule()) {
            case PROGRESS_FULL, FINAL_STEP -> PERCENT_CAP;
            case NODE_COUNT -> {
                int required = definition.nest().requiredNodes();
                if (required < 1) {
                    throw new IllegalArgumentException("nest \"" + definition.id()
                            + "\" has a non-positive requiredNodes");
                }
                yield required;
            }
        };
    }

    /**
     * The step chain for a definition, validated.
     *
     * <p>Hold durations are computed from the definition's seconds so the framework's tick rate is
     * applied in exactly one place. {@code 20} is Minecraft's tick rate and is a constant here
     * rather than a magic number at three call sites.
     */
    public static StepTimeline forDefinition(ObjectiveDefinition definition) {
        if (definition == null) {
            throw new IllegalArgumentException("a definition is required");
        }
        List<ObjectiveStep> steps = switch (definition.type()) {
            case TERMINAL_UPLOAD -> terminalSteps(definition);
            case RADAR_STATION -> radarSteps(definition);
            case TERMINID_NEST -> nestSteps(definition);
        };
        return StepTimeline.of(steps);
    }

    /** Ticks per second. Minecraft's fixed rate; named so the conversions below read as units. */
    public static final int TICKS_PER_SECOND = 20;

    /** Seconds to whole ticks, rounded up so a non-zero duration never becomes zero. */
    public static int ticks(double seconds) {
        if (!(seconds > 0.0)) {
            return 0;
        }
        return (int) Math.ceil(seconds * TICKS_PER_SECOND);
    }

    // ------------------------------------------------------------------ chains

    /**
     * Terminal: {@code IDLE → CONNECTING → UPLOADING → VERIFYING → DONE} (section 20).
     *
     * <p>{@code CONNECTING} is a real step with a short hold rather than an instant transition: it
     * is what the player sees when they press the button, and a zero-tick step would make the
     * interaction feel like it did nothing before the bar started moving. {@code VERIFYING} is
     * data-driven and may be zero, and it is the step {@code ON_COMPLETE_PREPARE} hangs off — that
     * is where a definition says "hold the line while it finishes".
     */
    private static List<ObjectiveStep> terminalSteps(ObjectiveDefinition definition) {
        ObjectiveTypeConfig.TerminalConfig config = definition.terminal();
        List<ObjectiveStep> steps = new ArrayList<>(5);
        steps.add(new ObjectiveStep("idle", "Standby", 0, ObjectiveStep.ProgressKind.NONE,
                "connecting"));
        steps.add(new ObjectiveStep("connecting", "Connecting", 10,
                ObjectiveStep.ProgressKind.NONE, "uploading"));
        int uploadTicks = Math.max(1, ticks(config.uploadSeconds()));
        steps.add(new ObjectiveStep("uploading", "Uploading", uploadTicks,
                ObjectiveStep.ProgressKind.ACCUMULATE, "verifying"));
        steps.add(new ObjectiveStep("verifying", "Verifying", config.verifyHoldTicks(),
                ObjectiveStep.ProgressKind.FULL, "done"));
        steps.add(new ObjectiveStep("done", "Complete", 0, ObjectiveStep.ProgressKind.FULL, null));
        return steps;
    }

    /**
     * Radar: {@code SEARCHING → OPERATING → ALIGNED → LINKED} (sections 22-26).
     *
     * <p>{@code ALIGNED} holds for the definition's {@code holdTicks} and its progress is
     * {@code DERIVED}: the read-out is a function of the current angle, not an accumulator. That
     * distinction is what makes the dish honest — if the operator turns it away, the bar has to
     * fall, and an accumulator could not do that without a "subtract" path that section 39's
     * {@code negativeProgress == 0} assertion would then have to guard.
     */
    private static List<ObjectiveStep> radarSteps(ObjectiveDefinition definition) {
        ObjectiveTypeConfig.RadarConfig config = definition.radar();
        List<ObjectiveStep> steps = new ArrayList<>(4);
        steps.add(new ObjectiveStep("searching", "Searching", 0, ObjectiveStep.ProgressKind.NONE,
                "operating"));
        steps.add(new ObjectiveStep("operating", "Adjusting", 0,
                ObjectiveStep.ProgressKind.DERIVED, "aligned"));
        steps.add(new ObjectiveStep("aligned", "Signal locked", config.holdTicks(),
                ObjectiveStep.ProgressKind.DERIVED, "linked"));
        steps.add(new ObjectiveStep("linked", "Linked", 0, ObjectiveStep.ProgressKind.FULL, null));
        return steps;
    }

    /**
     * Nest: {@code INTACT → ENGAGED → CLEARED} (sections 27-30).
     *
     * <p>{@code ENGAGED} has no hold: the nest is cleared by destroying nodes, and the step
     * advances the moment the first one goes. The completion rule is {@code NODE_COUNT}, so the
     * timeline reaching {@code CLEARED} and the destroyed count reaching {@code requiredNodes} are
     * the same event observed twice — which is why the runtime checks both and asserts they agree.
     */
    private static List<ObjectiveStep> nestSteps(ObjectiveDefinition definition) {
        List<ObjectiveStep> steps = new ArrayList<>(3);
        steps.add(new ObjectiveStep("intact", "Nest intact", 0, ObjectiveStep.ProgressKind.NONE,
                "engaged"));
        steps.add(new ObjectiveStep("engaged", "Nest engaged", 0,
                ObjectiveStep.ProgressKind.ACCUMULATE, "cleared"));
        steps.add(new ObjectiveStep("cleared", "Nest destroyed", 0,
                ObjectiveStep.ProgressKind.FULL, null));
        return steps;
    }
}
