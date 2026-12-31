package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Binds each live objective to the component that drives it.
 *
 * <p>One map <b>per director</b>, keyed by instance id, holding the component for every objective
 * that mission owns. The director's tick loop walks its objectives and asks this class for the
 * matching component, so the tick loop itself contains no switch on the objective type -which is
 * what section 63's success criterion actually requires. Adding a fourth objective is one arm of
 * {@link #attach} plus one component class, and nothing in the director changes.
 *
 * <p><b>Per director, not static.</b> A static map would be a cross-mission leak: two mission
 * worlds can be alive at once (a destroyer plus a worker, or a mission being torn down while the
 * next is created), and a component from the first mission would then still be reachable from the
 * second's process. Tying the map to the director means "the mission went away" and "the components
 * went away" are the same statement.
 *
 * <p><b>The map is the leak surface.</b> A component holds state that only exists while its
 * objective does, so an entry that outlives its instance is a leak with a nice name. Every removal
 * path goes through {@link #detach}, and {@link #size()} is asserted against the registry size by
 * the self-test and by the debug command.
 *
 * <p>Pure JDK: the components' own world access is already behind the director's interfaces.
 */
public final class ObjectiveStructureFactory {

    private final Map<UUID, ObjectiveComponent> components = new LinkedHashMap<>();

    /**
     * Creates and attaches the component for an objective.
     *
     * <p>Called from inside {@code ObjectiveRegistry.create} with the finished instance, which is
     * the only moment the instance's id is known and the component's state can be keyed to it.
     * A unique factory per director keeps the map from outliving the mission.
     */
    ObjectiveComponent attach(ObjectiveInstance instance) {
        ObjectiveComponent component = switch (instance.definition().type()) {
            case TERMINAL_UPLOAD -> instance.placementSource()==com.myhd2.hd2objectives.core.PlacementSource.MISSION_LAYOUT
                    && instance.definition().tags().contains("operation_v2")
                    ? (instance.definition().tags().contains("field_task")?new FieldComponent():new EchoComponent())
                    : new TerminalComponent();
            case RADAR_STATION -> instance.placementSource() == com.myhd2.hd2objectives.core.PlacementSource.MISSION_LAYOUT
                    ? null : new RadarComponent(instance);
            case TERMINID_NEST -> new NestComponent(instance);
        };
        // A generated radar cannot accept input until both devices have materialized.
        if (component != null) components.put(instance.instanceId(), component);
        return component;
    }

    void bindGeneratedRadar(ObjectiveInstance site, ObjectiveComponent radar) {
        if (components.putIfAbsent(site.instanceId(), radar) != null)
            throw new IllegalStateException("Radar already bound");
    }

    /** The component driving an objective, or null when it has been released. */
    ObjectiveComponent of(ObjectiveInstance instance) {
        return instance == null ? null : components.get(instance.instanceId());
    }

    /**
     * Releases an objective's component (section 34).
     *
     * <p>Idempotent: a second call finds nothing and does nothing, which is required because
     * {@code remove} and {@code releaseAll} can both run for the same objective when a mission
     * cancel races a world unload.
     */
    void detach(ObjectiveInstance instance, MissionObjectiveDirector director) {
        if (instance == null) {
            return;
        }
        ObjectiveComponent component = components.remove(instance.instanceId());
        if (component != null) {
            try {
                component.onRelease(instance, director);
            } catch (RuntimeException e) {
                HD2Objectives.logger().warn("[HD2Objectives] component release threw for {}: {}",
                        instance.definitionId(), e.toString());
            }
        }
    }

    /**
     * Syncs the block entities an objective owns, then clears the icon flag.
     *
     * <p><b>This hook existed as a flag long before it had a caller.</b> {@code ObjectiveInstance}
     * carries {@code iconDirty} / {@code markIconDirty} / {@code clearIconDirty}, and the director
     * sets them on every transition and every meaningful progress change — but nothing ever read
     * them, so {@code setProgress}, {@code setAttitude} and {@code setHealthRatio} were never called
     * after placement. All three structures stayed frozen at their initial values for their whole
     * lifetime: a terminal whose screen never lit up, a dish that never turned, a node that never
     * darkened.
     *
     * <p>It survived every earlier check because everything it touches compiles, its NBT
     * round-trips, and the only way to notice is to stand in front of the block and look at it.
     * Work order section 48 asks for exactly these three visuals, so the wiring gap was the whole of
     * that section.
     *
     * <p>Called once per objective per tick, and only while the icon flag is set — which a terminal
     * clears on the first tick after its displayed percentage moves.
     */
    void syncIcon(ObjectiveInstance instance, MissionObjectiveDirector director) {
        if (instance == null || !instance.isIconDirty()) {
            return;
        }
        ObjectiveComponent component = components.get(instance.instanceId());
        try {
            if (component != null) {
                component.onStructureSync(instance, director);
            }
        } catch (RuntimeException e) {
            HD2Objectives.logger().warn("[HD2Objectives] structure sync threw for {}: {}",
                    instance.definitionId(), e.toString());
        }
        // Cleared even when the component is gone: a released objective's flag is meaningless, and
        // leaving it set would make this method retry forever.
        instance.clearIconDirty();
    }

    /** One director pass for one objective. A missing component is a released objective. */
    void tick(ObjectiveInstance instance, MissionObjectiveDirector director, List<UUID> players,
              int tick) {
        if (instance.isCleanedUp() || instance.state() == ObjectiveState.CLEANUP) {
            return;
        }
        ObjectiveComponent component = components.get(instance.instanceId());
        if (component == null) {
            return;
        }
        try {
            component.tick(instance, director, players, tick);
        } catch (RuntimeException e) {
            // One misbehaving component must not stop the mission's other objectives. Logged with
            // the objective's identity so the failure is attributable, and swallowed so the loop
            // continues - the alternative is one bad objective freezing all of them.
            HD2Objectives.logger().warn("[HD2Objectives] tick threw for {} ({}): {}",
                    instance.definitionId(), instance.shortId(), e.toString());
        }
        // The timeout rule is the framework's, not a component's: a definition either has one or it
        // does not, and every type has to honour it identically. Section 34 lists timeout among the
        // endings the first version must support, and one implementation is how that stays true.
        if (instance.timeoutExceeded() && instance.state() == ObjectiveState.ACTIVE) {
            director.fail(instance, com.myhd2.hd2objectives.core.ObjectiveConclusion.TIMEOUT);
        }
    }

    /**
     * Builds the HUD entry for an objective through its component.
     *
     * <p>{@code viewerId} is carried through to the component because one field of the entry is a
     * fact about a <i>person</i> rather than about a position: whether this viewer is holding the
     * objective's controls. See {@link RadarComponent}.
     */
    public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance instance, UUID viewerId,
                                        double[] viewer,
                                        MissionObjectiveDirector director) {
        boolean inRange = viewer != null && instance.isWithin(viewer[0], viewer[1], viewer[2],
                instance.definition().interactionRadius());
        boolean canInteract = inRange && !instance.isTerminal() && !instance.isCleanedUp()
                && instance.state() != ObjectiveState.DORMANT;
        ObjectiveComponent component = components.get(instance.instanceId());
        if (component == null) {
            // A released objective: nothing is held, because there is no component left to hold it.
            return ObjectiveUiSupport.entry(instance, director, viewer, inRange, canInteract, false,
                    instance.timeline().current().label(), 0, false,
                    instance.guardState().anyFired(), "");
        }
        return component.toUiEntry(instance, director, viewerId, viewer, inRange, canInteract);
    }

    /** The component for an objective, for the action handler's dispatch. */
    public ObjectiveComponent componentFor(ObjectiveInstance instance) {
        return components.get(instance.instanceId());
    }

    /** How many components are attached. Asserted against the registry size by the self-test. */
    public int size() {
        return components.size();
    }

    /** Every attached component, for the debug command. */
    public Collection<ObjectiveComponent> all() {
        return List.copyOf(components.values());
    }

    /** True when nothing is attached -the post-cleanup leak assertion (section 50 A10). */
    public boolean isEmpty() {
        return components.isEmpty();
    }
}
