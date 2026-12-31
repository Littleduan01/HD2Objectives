package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;

import java.util.List;
import java.util.UUID;

/**
 * The reusable pieces of objective behaviour.
 *
 * <p>Section 13 names the components it expects ({@code InteractionComponent},
 * {@code ProgressComponent}, {@code GuardTriggerComponent}, {@code TimerComponent},
 * {@code DestructionComponent}, {@code AlignmentComponent}, {@code ObjectiveUiState}) and then adds
 * the sentence that decides how they are built here: <b>"serve the three vertical slices first, do
 * not abstract for abstraction's sake."</b>
 *
 * <p>So this interface is deliberately thin. Guard triggering and timers are not separate components
 * because they have exactly one implementation each and both are already correct in the director: a
 * guard fires from a state edge or a progress threshold (two lines, one call site) and a timeout is
 * one comparison against {@code ticksInState}. Wrapping either in a component would add a layer that
 * every future reader has to look through to find the rule.
 *
 * <p>What <i>is</i> shared is the part that genuinely differs per objective: how it advances, what a
 * player can do to it, what an outside event does to it, and what the HUD shows. Those are the
 * methods below, and each of the three slices overrides only the ones it has an answer for.
 */
public interface ObjectiveComponent {

    /** Called once, right after the instance is registered. Must not touch the world. */
    default void onCreated(ObjectiveInstance instance, MissionObjectiveDirector director) {
    }

    /** Called on the transition into ACTIVE. */
    default void onActivated(ObjectiveInstance instance, MissionObjectiveDirector director) {
    }

    /**
     * One director pass.
     *
     * <p>{@code players} is the pass's player list, handed in rather than queried: the director
     * asks the world once per pass and every component shares the answer, which is what keeps ten
     * active objectives from meaning ten player queries (section 45).
     *
     * <p>Must be cheap and must not scan the world.
     */
    default void tick(ObjectiveInstance instance, MissionObjectiveDirector director,
                      List<UUID> players, int tick) {
    }

    /**
     * A player pressed something.
     *
     * <p>The action has already been fully validated by {@link ObjectiveActionHandler} — existence,
     * world, liveness, range, state, step, action type, payload range and rate limit. A component
     * therefore only has to decide whether the action makes <i>sense for this objective</i>; it
     * must not re-do the security checks, because two copies of a security rule is one copy plus
     * one place for them to disagree.
     *
     * @return true when the action changed something the client should be told about
     */
    default boolean onPlayerAction(ObjectiveInstance instance, MissionObjectiveDirector director,
                                   UUID playerId, com.myhd2.hd2objectives.core.ObjectiveActionType
                                           action, float value, int tick) {
        return false;
    }

    /** A player left the world, died or changed dimension (section 43). */
    default void onPlayerGone(ObjectiveInstance instance, MissionObjectiveDirector director,
                              UUID playerId) {
    }

    /**
     * An explosion detonated.
     *
     * <p>Delivered for every qualifying explosion within the objective's neighbourhood, already
     * filtered by the world layer so the component does no distance work it does not need.
     *
     * @return true when the explosion changed the objective
     */
    default boolean onExplosion(ObjectiveInstance instance, MissionObjectiveDirector director,
                                double x, double y, double z, float power, int tick) {
        return false;
    }

    /**
     * A player broke one of the objective's own blocks.
     *
     * @return true when the break changed the objective
     */
    default boolean onStructureBlockBroken(ObjectiveInstance instance,
                                           MissionObjectiveDirector director, UUID playerId,
                                           int x, int y, int z, int tick) {
        return false;
    }

    /** Releases everything this component owns. Must be idempotent (section 34). */
    default void onRelease(ObjectiveInstance instance, MissionObjectiveDirector director) {
    }

    /** The HUD entry. Everything the client draws is produced here (section 17). */
    ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance instance,
                                        MissionObjectiveDirector director, double[] viewer,
                                        boolean inRange, boolean canInteract);

    /**
     * The HUD entry, for one identified viewer.
     *
     * <p>An overload rather than a new abstract method, and that is deliberate: {@code viewer} is
     * only a position, and a position cannot answer the one question that is genuinely per-viewer
     * beyond distance — "is <b>this</b> player holding the controls right now?" (the radar's
     * adjustment wheel, which holds the player still while the four direction keys steer the dish).
     * The two components that have no held control inherit this default and keep the simpler
     * signature; the radar overrides this one and answers it from its own session state.
     *
     * @param viewerId the player this entry is built for, or null for a viewer-less snapshot (a log
     *                 line, a command)
     */
    default ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance instance,
                                                MissionObjectiveDirector director, UUID viewerId,
                                                double[] viewer, boolean inRange,
                                                boolean canInteract) {
        return toUiEntry(instance, director, viewer, inRange, canInteract);
    }

    /** A short player-facing label for the current step. */
    default String currentStepLabel(ObjectiveInstance instance) {
        return instance.timeline().current().label();
    }

    /** Extra state for the debug command. Never player-facing. */
    default String debugDescribe(ObjectiveInstance instance) {
        return instance.definition().type().id() + " " + instance.progress().describe();
    }

    /**
     * True when this component keeps per-player session state.
     *
     * <p>Read by the director's release path and by the leak check. It is a declaration rather than
     * a discovery: a component that says {@code false} while holding a session map would be a leak
     * the framework could not see, so the two components that hold one both override this and the
     * assertion in {@code ObjectiveSelfTest} is what keeps them honest.
     */
    default boolean wantsInteractionSessions() {
        return false;
    }

    /**
     * Pushes this objective's display state into the block entities it owns (section 48).
     *
     * <p>The pair of this method is {@code ObjectiveInstance.iconDirty}: the director sets that flag
     * on every state change and every meaningful progress change, and the framework calls this once
     * per tick while it is set. Splitting it out of {@link #tick} keeps the world write out of the
     * progress loop — a component ticks twenty times a second and pushes only when something the
     * player can see has actually moved.
     *
     * <p>A component with nothing to display leaves this empty. A component that <b>does</b> have
     * something to display and forgets to override it gets a frozen structure with no error
     * anywhere, which is exactly how this method came to exist: the flag, the block-entity setters
     * and the renderers were all present and correct, and the line joining them was missing.
     */
    default void onStructureSync(ObjectiveInstance instance, MissionObjectiveDirector director) {
    }

    /** True when the objective is finished, for a component that tracks its own finality. */
    static boolean finished(ObjectiveInstance instance) {
        ObjectiveState state = instance.state();
        return state.isTerminal() || state == ObjectiveState.CLEANUP || instance.isCleanedUp();
    }
}
