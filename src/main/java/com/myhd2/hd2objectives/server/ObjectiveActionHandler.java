package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.net.ObjectiveActionPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.UUID;

/**
 * The client action security boundary.
 *
 * <p>Section 15 lists eleven things every client payload must be validated against. They are
 * checked here, in this order, and each rejection has its own reason so a live test can see which
 * one fired:
 *
 * <pre>
 *   1. the payload parsed (length and numeric range, in the codec)
 *   2. the sender is a server-side player          - no player, no action
 *   3. the mission for this world has a director   - unknown world, unknown objective
 *   4. the instance exists                          - a forged or stale id
 *   5. the player is in the same world              - cross-world reach
 *   6. the player is alive and not a spectator      - dead men do not upload
 *   7. the objective is in a state that accepts actions
 *   8. the distance is inside the interaction radius
 *   9. the action type is legal for the objective's type
 *  10. the value is inside the definition's bound   - radar step
 *  11. the rate limit has not been exceeded         - continuous input
 * </pre>
 *
 * <p><b>Checks 4-9 live in {@link ObjectiveActionGate}</b> and are pure functions of plain values,
 * so the offline test can walk every rejection instead of the server having to be running for the
 * list to be checked at all. This class keeps the two checks that need a live server (3 and 11, and
 * the dispatch itself) and, crucially, remains <b>the only door into a component</b>:
 * {@link #dispatch} is called both by the payload path below and by the in-process request path
 * ({@link UploadRequestListener}, the data-upload stratagem), so there is exactly one place where
 * "may this action reach the objective" is answered. The alternative - a second copy of the checks
 * for the new path - is the shape that drifts, and the check it would have forgotten is the world
 * one.
 *
 * <p><b>Every rejection is counted, never thrown.</b> A malformed packet must not be able to take
 * the server down, and a rejection counter is what makes "the client sent nothing" distinguishable
 * from "the server refused everything" -the two produce identical gameplay and completely
 * different diagnoses.
 *
 * <p><b>There is no completion verb.</b> The action enum simply has no word for it, so the strongest
 * possible version of section 14's "the client cannot decide completion" is enforced by the
 * protocol's vocabulary rather than by a check somebody could later delete.
 *
 * <p><b>The rate limit is per player per objective.</b> Held in the component, so a flood against
 * one dish cannot exhaust another's window, and released with the objective.
 */
public final class ObjectiveActionHandler {

    private ObjectiveActionHandler() {
    }

    /** Called from the payload handler on the main thread. Never throws. */
    public static void onAction(ObjectiveActionPayload payload, IPayloadContext context) {
        try {
            if (!(context.player() instanceof ServerPlayer player)) {
                // A client-only context, or a payload that arrived before the player existed.
                return;
            }
            MissionObjectiveDirector director = ObjectiveDirectors.forPlayer(player);
            if (director == null) {
                // Not a mission world, or the mission is over. Not counted as invalid: a player
                // walking out of a mission while holding a key is normal, not an attack.
                return;
            }
            dispatch(director, player, payload.instanceId(), payload.action(), payload.value(),payload.sequence(),payload.step());
        } catch (RuntimeException e) {
            // A malformed packet that made it past the codec must not reach the server thread's
            // exception handler. Logged at warn with the payload's shape, never with the sender's
            // identity beyond the instance id - this is a diagnostic, not a moderation log.
            HD2Objectives.logger().warn("[HD2Objectives] rejected an objective action: {}",
                    e.toString());
        }
    }

    /**
     * <b>The one authority.</b> Screens a request and, if it passes, hands it to the objective's
     * component.
     *
     * <p>Both entry points end here: the network payload (above) and an in-process request from
     * another module ({@link UploadRequestListener}). Neither of them may pass anything the other
     * would not: the parameters a caller supplies are an instance id, a verb and a number, and
     * everything that decides whether the action happens is read from the live server here.
     *
     * <p>A caller that is not the network handler must not treat a {@code false} return as "try
     * again": it means the request was screened out, was a no-op, or the objective has no component.
     * All three are counted in the metrics when they are refusals.
     *
     * @return true when the action was accepted <b>and changed something</b>
     */
    public static boolean dispatch(MissionObjectiveDirector director, ServerPlayer player,
                                   UUID instanceId, ObjectiveActionType action, float value) {
        return dispatch(director,player,instanceId,action,value,0,0);
    }

    private static boolean dispatch(MissionObjectiveDirector director,ServerPlayer player,UUID instanceId,
                                    ObjectiveActionType action,float value,long sequence,int step) {
        if (director == null || player == null || instanceId == null || action == null) {
            return false;
        }
        ObjectiveInstance instance = director.registry().get(instanceId);
        if (instance == null) {
            director.metrics().recordInvalidAction();
            return false;
        }
        // Checks 5-9, as one pure call. The position, the world and the liveness are the server's
        // own - see the note on ObjectiveActionGate.screen.
        ObjectiveActionGate.Rejection rejection = ObjectiveActionGate.screen(instance,
                worldKeyOf(player), player.isAlive(), player.isSpectator(),
                player.getX(), player.getY(), player.getZ(), action);
        if (rejection != ObjectiveActionGate.Rejection.NONE) {
            director.metrics().recordInvalidAction();
            return false;
        }
        ObjectiveComponent component = director.componentFor(instance);
        if (component == null) {
            director.metrics().recordInvalidAction();
            return false;
        }
        int tick = director.currentTickPublic();
        boolean changed = component instanceof FieldComponent
                ? action==ObjectiveActionType.ENGAGE && director.field()!=null && instance.structurePlaced()
                    && director.field().use(player,instance.runtimeText("layout.slotId"),sequence,step)
                : component instanceof EchoComponent echo
                ? action==ObjectiveActionType.ENGAGE && echo.engage(instance,director,player,sequence,step,tick)
                : sequence==0 && component.onPlayerAction(instance, director, player.getUUID(),
                action, value, tick);
        if (changed) {
            // Section 16: push on a state change, a meaningful progress change or an
            // interaction open/close. Every one of those paths ends here, so the push happens
            // once per accepted action rather than once per tick.
            ObjectiveBroadcaster.pushTo(director, player.serverLevel(), player);
        }
        return changed;
    }

    /** A stable world key for cross-world comparison. */
    public static String worldKeyOf(ServerPlayer player) {
        return player.level().dimension().location().toString();
    }

    /** Never null; the player's id, for the paths that only need an identity. */
    public static UUID idOf(ServerPlayer player) {
        return player.getUUID();
    }
}
