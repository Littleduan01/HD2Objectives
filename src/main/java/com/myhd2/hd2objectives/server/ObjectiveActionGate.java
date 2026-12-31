package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;

/**
 * The section-15 gate, as a pure function of plain values.
 *
 * <p><b>Why this is its own class.</b> It used to be the middle of
 * {@link ObjectiveActionHandler#onAction}, which takes a {@code ServerPlayer} and an
 * {@code IPayloadContext} — and a checker that can only be reached by starting a server is a checker
 * that does not get checked. Moving the predicates here means they depend on nothing but an
 * {@link ObjectiveInstance} and four scalars, so the offline test can walk every rejection in the
 * list. This is the same move {@code StratagemValidator} makes in HD2Weapons, for the same reason.
 *
 * <p><b>It is the only gate.</b> There are two ways an action can enter the runtime — the client
 * payload ({@code ObjectiveActionHandler.onAction}) and an in-process request from another module
 * (the data-upload stratagem, {@link UploadRequestListener}) — and both of them run
 * {@link #screen} before anything is dispatched. Adding a second copy of these predicates for the
 * new path was the alternative, and it is exactly the shape that drifts: the new path would be the
 * one that forgets the world check.
 *
 * <p><b>Order is part of the contract.</b> The checks run in the order section 15 lists them, and
 * {@link Rejection} names each one, so a live test can tell "the client sent nothing" from "the
 * server refused everything" from "the server refused <i>this</i>".
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveActionGate {

    /**
     * One value per check, in the order the checks run.
     *
     * <p>{@link #NONE} means the request passed the gate. It does <b>not</b> mean the action had an
     * effect: the gate answers "is this request allowed to reach the component", and the component
     * answers "did anything change". Keeping those two answers separate is what makes
     * {@code ObjectiveActionHandler} able to push a tracker update only on a real change.
     */
    public enum Rejection {
        /** The request passed every check. */
        NONE,
        /** No instance, or no action: a forged or stale id, or a malformed payload. */
        UNKNOWN_INSTANCE,
        /** The instance belongs to a different world than the player. */
        WRONG_WORLD,
        /** Dead or spectating: dead men do not upload. */
        NOT_ALIVE,
        /** Released, or in a state that does not accept actions. */
        NOT_ACCEPTING,
        /** Outside the definition's interaction radius. */
        OUT_OF_RANGE,
        /** The action makes no sense for this objective's type. */
        ILLEGAL_ACTION
    }

    private ObjectiveActionGate() {
    }

    /**
     * Runs the checks a request must pass before a component may see it.
     *
     * @param instance       the objective the request names, or null when it named nothing real
     * @param playerWorldKey the player's world, from {@code ServerPlayer} — never from the request
     * @param alive          the player is alive
     * @param spectator      the player is a spectator
     * @param x              the player's position <b>as the server knows it</b>
     * @param y              as above
     * @param z              as above
     * @param action         the requested verb
     * @return {@link Rejection#NONE} when the request may be dispatched
     */
    public static Rejection screen(ObjectiveInstance instance, String playerWorldKey,
                                   boolean alive, boolean spectator,
                                   double x, double y, double z, ObjectiveActionType action) {
        if (instance == null || action == null) {
            return Rejection.UNKNOWN_INSTANCE;
        }
        // The world check reads the instance's own key rather than the director's.
        //
        // The two are equal by construction for anything a director creates (it stamps its own
        // worldKey onto every instance, see MissionObjectiveDirector.create), so this is the same
        // comparison one level closer to the thing being acted on. That matters for the second
        // entry point: the stratagem path resolves a *candidate* instance and hands it here, and
        // this gate must not have to trust that the candidate came from the right registry.
        if (!worldKeyOf(instance).equals(playerWorldKey)) {
            return Rejection.WRONG_WORLD;
        }
        if (!alive || spectator) {
            return Rejection.NOT_ALIVE;
        }
        if (!acceptsActions(instance)) {
            return Rejection.NOT_ACCEPTING;
        }
        double radius = instance.definition().interactionRadius();
        if (!instance.isWithin(x, y, z, radius)) {
            return Rejection.OUT_OF_RANGE;
        }
        if (!isLegalFor(instance, action)) {
            return Rejection.ILLEGAL_ACTION;
        }
        return Rejection.NONE;
    }

    /** True when the objective's state allows a player to interact with it at all. */
    public static boolean acceptsActions(ObjectiveInstance instance) {
        if (instance == null || instance.isCleanedUp()) {
            return false;
        }
        ObjectiveState state = instance.state();
        return state == ObjectiveState.AVAILABLE || state == ObjectiveState.ACTIVE
                || state == ObjectiveState.COMPLETING;
    }

    /**
     * True when the action makes sense for this objective's type.
     *
     * <p>A radar adjustment sent to a nest is not a security failure — it is a client that
     * disagrees with the server about what is in front of it, which is what a stale HUD looks like.
     * It is refused here rather than counted differently because a large number of them is the
     * signature of a forged client rather than of a stale one, and the metric that counts them is
     * the one a live test reads.
     */
    public static boolean isLegalFor(ObjectiveInstance instance, ObjectiveActionType action) {
        if (instance == null || action == null) {
            return false;
        }
        return switch (instance.definition().type()) {
            case TERMINAL_UPLOAD -> action == ObjectiveActionType.ENGAGE
                    || action == ObjectiveActionType.CONFIRM
                    || action == ObjectiveActionType.ABORT;
            case RADAR_STATION -> true;
            case TERMINID_NEST -> action == ObjectiveActionType.ENGAGE
                    || action == ObjectiveActionType.ABORT;
        };
    }

    /** A stable world key for cross-world comparison; never null. */
    public static String worldKeyOf(ObjectiveInstance instance) {
        String key = instance == null ? null : instance.worldKey();
        return key == null ? "" : key;
    }
}
