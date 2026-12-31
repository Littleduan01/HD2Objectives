package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;

/**
 * Builds the one HUD entry shape every component shares.
 *
 * <p>Section 17 asks the HUD for the objective's name, its current step, its progress and its
 * outcome, plus a marker with a distance and a primary/secondary distinction. The three slices
 * differ in what the step and the read-out <i>say</i>; they do not differ in the shape of the
 * answer. Building that shape in one place is what stops the radar's HUD from quietly losing the
 * marker distance the other two have.
 *
 * <p>Distances are computed here because this is the only place a viewer position is available.
 * They are rendered as {@code -1} when there is no viewer (a log line, a command), which the client
 * reads as "no distance to show" rather than as "zero blocks away".
 */
public final class ObjectiveUiSupport {

    private ObjectiveUiSupport() {
    }

    /**
     * The entry shape for a component that has <b>no held control</b> — the terminal and the nest.
     *
     * <p>An overload rather than a default argument, because "nobody holds anything here" is a
     * statement about those two components and not about the shape: an objective whose controls
     * <i>can</i> be held (the radar's wheel) must call the full form below, and if it did not, the
     * client would simply never be told to hold the player still. The full form's parameter list is
     * the reviewable difference.
     */
    public static ObjectiveUiSnapshot.Entry entry(ObjectiveInstance instance,
                                           MissionObjectiveDirector director, double[] viewer,
                                           boolean inRange, boolean canInteract, String stepLabel,
                                           int holdTicksRemaining, boolean multipleOperators,
                                           boolean guardActive, String extraReadout) {
        return entry(instance, director, viewer, inRange, canInteract, false, stepLabel,
                holdTicksRemaining, multipleOperators, guardActive, extraReadout);
    }

    /**
     * @param extraReadout a type-specific line (radar bearing, nest node count); may be empty
     * @param holdTicksRemaining ticks a sustained step still needs; 0 when not applicable
     * @param primary true when this entry belongs in the tracked slot; taken from the definition
     * @param holdingControls true when <i>this viewer</i> currently holds the objective's controls;
     *                        for the radar that is the adjustment wheel. Per viewer like the
     *                        distance, and read by the client to hold the player still while the
     *                        wheel is held
     */
    public static ObjectiveUiSnapshot.Entry entry(ObjectiveInstance instance,
                                           MissionObjectiveDirector director, double[] viewer,
                                           boolean inRange, boolean canInteract,
                                           boolean holdingControls, String stepLabel,
                                           int holdTicksRemaining, boolean multipleOperators,
                                           boolean guardActive, String extraReadout) {
        double distance = -1.0;
        if (viewer != null) {
            distance = Math.sqrt(instance.distanceSquaredTo(viewer[0], viewer[1], viewer[2]));
        }
        ObjectiveState state = instance.state();
        // The BARE definition id, which the client turns into a translation key
        // (`hd2objectives.objective.<id>`).
        //
        // This used to be `debugName + " - " + extraReadout`, which produced two visible bugs at
        // once: the client built `hd2objectives.objective.terminid_nest - 5/5 nodes`, found no such
        // key, and rendered the raw key on the HUD; and English text ("5/5 nodes") reached a Chinese
        // player through a path that was supposed to be language-neutral. A display string is not a
        // key, and a label is not a place to append a read-out - the read-out is derived on the
        // client from state the entry already carries (percent, holdTicks, conclusion).
        String label = instance.definition().debugName();
        return new ObjectiveUiSnapshot.Entry(
                instance.instanceId().toString(),
                instance.definitionId(),
                instance.definition().uiKey(),
                label,
                instance.definition().category(),
                instance.definition().type(),
                state,
                instance.timeline().currentId(),
                stepLabel == null ? instance.timeline().current().label() : stepLabel,
                instance.timeline().cursor(),
                instance.timeline().size(),
                instance.progress().percent(),
                instance.definition().isPrimary(),
                instance.anchorX(), instance.anchorY(), instance.anchorZ(),
                distance,
                inRange,
                canInteract,
                state.isTerminal() ? instance.conclusion().id() : "",
                Math.max(0, holdTicksRemaining),
                guardActive,
                holdingControls);
    }
}
