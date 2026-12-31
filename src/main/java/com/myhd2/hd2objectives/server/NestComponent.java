package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.NestNodeSet;
import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The Terminid nest slice.
 *
 * <p>Flow: approach → nodes discovered → destroy nodes → all destroyed → complete. The destruction
 * itself is not implemented here and must not be: section 29 forbids rewriting the explosion system,
 * so this component only <i>receives</i> the explosions the server already produced and asks
 * {@link NestNodeSet} whether they destroyed anything.
 *
 * <p><b>No entity, no Terminid part.</b> Section 29 is explicit that a nest must not be forced into
 * {@code TerminidPart} and that {@code TerminidDamagePipeline} stays responsible for Terminids only.
 * The nodes are ordinary blocks with ordinary block entities, which is also what section 49 asks
 * for and what makes them survive a chunk save without any runtime bookkeeping.
 *
 * <p><b>The objective never counts a node twice.</b> All the arithmetic lives in
 * {@link NestNodeSet#damage}, which tracks a per-node destroyed flag; this class only translates
 * an explosion into a call. That is why the duplicate-explosion case (section 53 D4) is a unit test
 * of the pure-JDK set rather than a live test of a block.
 */
public final class NestComponent implements ObjectiveComponent {

    /** Explosions farther than this from a node are ignored before any per-node work. */
    private final NestNodeSet nodes;
    private final InteractionSessions observers = new InteractionSessions();

    private int lastReportedDestroyed = -1;

    public NestComponent(ObjectiveInstance instance) {
        this.nodes = new NestNodeSet(instance.definition().nest(), instance.seed());
    }

    /** The node set, for the debug command and for the block entities' health read-out. */
    public NestNodeSet nodes() {
        return nodes;
    }

    @Override
    public void onCreated(ObjectiveInstance instance, MissionObjectiveDirector director) {
        instance.progress().set(0.0);
        instance.putRuntimeText("nest.nodes", Integer.toString(nodes.totalNodes()));
    }

    @Override
    public void onStructureSync(ObjectiveInstance instance, MissionObjectiveDirector director) {
        // Section 48's "destruction state": a node's colour walks from live carapace to husk as its
        // synced health ratio falls. Reached only while the icon flag is set, so a nest with nothing
        // happening costs no world writes.
        director.syncStructure(instance);
    }

    @Override
    public void onActivated(ObjectiveInstance instance, MissionObjectiveDirector director) {
        instance.timeline().jumpTo("engaged");
        director.reportStepChange(instance, "intact", "engaged");
    }

    @Override
    public void tick(ObjectiveInstance instance, MissionObjectiveDirector director,
                     List<UUID> players, int tick) {
        if (ObjectiveComponent.finished(instance)) {
            observers.clear();
            return;
        }
        ObjectiveTypeConfig.NestConfig config = instance.definition().nest();
        double activationSq = instance.definition().activationRadius()
                * instance.definition().activationRadius();
        boolean anyoneNear = false;
        boolean anyoneInInteractionRange = false;
        UUID nearestPlayer = null;
        double nearestSq = Double.MAX_VALUE;
        double interactionSq = instance.definition().interactionRadius()
                * instance.definition().interactionRadius();
        List<UUID> inRange = new ArrayList<>(2);
        for (UUID playerId : players) {
            double[] position = director.playerPositionFor(playerId);
            if (position == null) {
                continue;
            }
            double d2 = instance.distanceSquaredTo(position[0], position[1], position[2]);
            if (d2 <= activationSq) {
                anyoneNear = true;
                if (d2 < nearestSq) {
                    nearestSq = d2;
                    nearestPlayer = playerId;
                }
            }
            if (d2 <= interactionSq) {
                anyoneInInteractionRange = true;
                inRange.add(playerId);
            }
        }
        if (instance.state() == ObjectiveState.DORMANT && anyoneNear) {
            director.offer(instance);
        }
        if (instance.state() == ObjectiveState.AVAILABLE && anyoneNear) {
            // A nest is "activated" by being found: unlike a terminal it has nothing to press, and
            // the guard trigger hangs off activation, so requiring a button press would mean the
            // nest's fight never starts.
            director.activate(instance, nearestPlayer);
        }
        if (anyoneInInteractionRange) {
            for (UUID playerId : inRange) {
                observers.touch(playerId, tick);
            }
        }
        observers.prune(tick, inRange::contains);

        // The destroyed count is the progress value. Copying it here rather than in the explosion
        // handler means the HUD bar and the node count cannot disagree, and it means a reload of
        // the runtime from any source still produces the same read-out.
        double before = instance.progress().value();
        instance.progress().set(nodes.progressValue());
        if (instance.progress().value() != before || nodes.destroyedCount() != lastReportedDestroyed) {
            lastReportedDestroyed = nodes.destroyedCount();
            director.reportProgress(instance, true);
        }
        if (nodes.isComplete() && instance.timeline().currentId().equals("engaged")) {
            String from = instance.timeline().currentId();
            instance.timeline().jumpTo("cleared");
            director.reportStepChange(instance, from, "cleared");
        }
    }

    @Override
    public boolean onExplosion(ObjectiveInstance instance, MissionObjectiveDirector director,
                               double x, double y, double z, float power, int tick) {
        return damageNodes(instance, director, x, y, z, power, tick) > 0;
    }

    /** Default force for ordinary explosions. Current thresholds are 30 inside and 40 outside. */
    public static final int DEFAULT_DEMOLITION_FORCE = 30;

    public int damageNodes(ObjectiveInstance instance, MissionObjectiveDirector director,
                           double x, double y, double z, float power, int tick) {
        return damageNodes(instance, director, x, y, z, power, tick, DEFAULT_DEMOLITION_FORCE);
    }

    /**
     * Every live source supplies the actual placed block centre and a facing-aware passage test.
     * A missing sample skips the node, e.g. if its chunk is unloaded. Proximity cannot prove entry.
     */
    public int damageNodesWithBore(ObjectiveInstance instance, MissionObjectiveDirector director,
                                   double x, double y, double z, float power, int tick,
                                   int demolitionForce,
                                   java.util.function.Function<NestNodeSet.Node, BoreSample> sampler) {
        return damageNodesWithBore(instance, director, x, y, z, power, tick,
                demolitionForce, false, sampler);
    }

    public int damageNodesWithBore(ObjectiveInstance instance, MissionObjectiveDirector director,
                                   double x, double y, double z, float power, int tick,
                                   int demolitionForce, boolean fullRadiusDemolition,
                                   java.util.function.Function<NestNodeSet.Node, BoreSample> sampler) {
        if (ObjectiveComponent.finished(instance)) {
            return 0;
        }
        ObjectiveTypeConfig.NestConfig config = instance.definition().nest();
        double limit = power > 0.0F ? Math.max(config.destroyRadius(), power)
                : config.destroyRadius();
        double limitSq = limit * limit;
        java.util.List<String> reached = new java.util.ArrayList<>(nodes.totalNodes());
        for (NestNodeSet.Node node : nodes.all()) {
            if (node.isDestroyed()) {
                continue;
            }
            BoreSample sample = sampler.apply(node);
            if (sample == null) continue;
            double dx = sample.x() - x;
            double dy = sample.y() - y;
            double dz = sample.z() - z;
            double distanceSq = dx * dx + dy * dy + dz * dz;
            if (distanceSq > limitSq) {
                continue;
            }
            double planarDistanceSq = dx * dx + dz * dz;
            if (!passesDemolition(config, demolitionForce, planarDistanceSq, limitSq,
                    sample.insideBore(), fullRadiusDemolition)) {
                continue;
            }
            reached.add(node.id());
        }
        if (reached.isEmpty()) {
            return 0;
        }
        int destroyed = 0;
        for (String nodeId : reached) {
            NestNodeSet.Outcome outcome = nodes.damage(nodeId, NestNodeSet.DamageKind.EXPLOSION,
                    config.explosionDamage(), tick);
            if (outcome.accepted()) {
                destroyed++;
            }
        }
        if (destroyed > 0) {
            instance.invalidateProgressPush();
            director.reportProgress(instance, true);
        }
        return destroyed;
    }

    public record BoreSample(double x, double y, double z, boolean insideBore) {}

    /**
     * Direct-hit (non-explosive) shell demolition: succeeds when a weapon's explicit demolition
     * force meets or exceeds {@code shellDemolitionThreshold} (40).
     */
    public boolean damageNodeDirect(ObjectiveInstance instance, MissionObjectiveDirector director,
                                    String nodeId, int demolitionForce, int tick) {
        if (ObjectiveComponent.finished(instance) || nodeId == null) {
            return false;
        }
        ObjectiveTypeConfig.NestConfig config = instance.definition().nest();
        if (demolitionForce < config.shellDemolitionThreshold()) {
            return false;
        }
        NestNodeSet.Outcome outcome = nodes.damage(nodeId, NestNodeSet.DamageKind.EXPLOSION,
                config.explosionDamage(), tick);
        if (!outcome.accepted()) {
            return false;
        }
        instance.invalidateProgressPush();
        director.reportProgress(instance, true);
        return true;
    }

    /**
     * Compatibility entry for callers with no placed geometry. This can prove a shell hit only.
     * The runtime supplies a sampler to {@link #damageNodesWithBore} for all explosion types.
     */
    public int damageNodes(ObjectiveInstance instance, MissionObjectiveDirector director,
                           double x, double y, double z, float power, int tick,
                           int demolitionForce) {
        return damageNodesWithBore(instance, director, x, y, z, power, tick, demolitionForce,
                node -> new BoreSample(node.worldX(instance.anchorX()), node.worldY(instance.anchorY()),
                        node.worldZ(instance.anchorZ()), false));
    }

    /**
     * How much of a blast's reach carries its <b>full</b> demolition force.
     *
     * <p>The wiki says demolition force falls off "in the outer radius" — fall-off is a property of
     * the fringe, not a ramp from the centre. This constant is where the inner region ends: inside
     * {@code 0.8 × reach} a charge delivers its whole nominal force, and from there to the edge it
     * decays to {@link #FALLOFF_FLOOR}.
     *
     * <p><b>It is 0.8 rather than a smaller number because of a project-specific constraint the wiki
     * does not know about.</b> This project deliberately cut the EAT-411's explosion radius from the
     * HD2 figure of 25 to <b>5</b> (see {@code EPORT.md}: at radius 25 its 2500 damage
     * made it a room-clearing nuke). Demolition reach is however derived from the same
     * {@code destroyRadius} the damage path uses, so a large fall-off region means a weapon whose
     * nominal force <i>equals</i> the shell threshold spends most of its reach below that threshold:
     * at 0.6 the Leveller cleared 40 only inside 3.6 blocks and lost the mechanic it exists for.
     * With 0.8 it clears the shell out to 4.8 blocks, and a 380mm keeps full force across its whole
     * reach.
     *
     * <p>The property to preserve if these numbers are ever retuned: a nominal 30 must stay below 40
     * at <b>every</b> distance, and a nominal 40 must be above it somewhere a player can actually
     * aim. Both are asserted in {@code ObjectiveSelfTest$Demolition}.
     */
    private static final double FALLOFF_INNER_FRACTION = 0.8;

    /**
     * What fraction of its nominal force a charge still carries at the very edge of its blast.
     *
     * <p>Not zero, because a demolition charge at the rim of its own explosion is still a demolition
     * charge; zero would also make the fringe behave as a hard edge, which is the opposite of what a
     * fall-off is for.
     */
    private static final double FALLOFF_FLOOR = 0.5;

    /** Distance attenuates force only on the fringe. Passing the shell threshold never requires entry. */
    private static boolean passesDemolition(ObjectiveTypeConfig.NestConfig config,
                                            int demolitionForce, double distanceSq, double limitSq,
                                            boolean blastWentInTheHole,
                                            boolean fullRadiusDemolition) {
        int threshold = blastWentInTheHole ? config.boreDemolitionThreshold()
                : config.shellDemolitionThreshold();
        if (fullRadiusDemolition || limitSq <= 0.0) {
            return demolitionForce >= threshold;
        }
        double reach = Math.sqrt(limitSq);
        double distance = Math.min(reach, Math.sqrt(distanceSq));
        double inner = reach * FALLOFF_INNER_FRACTION;
        double factor;
        if (distance <= inner) {
            // Inside the inner radius the charge delivers its whole nominal force. `inner` is
            // positive whenever `reach` is, so this branch cannot divide by zero.
            factor = 1.0;
        } else {
            double t = (distance - inner) / (reach - inner);
            factor = 1.0 - t * (1.0 - FALLOFF_FLOOR);
        }
        return demolitionForce * factor >= threshold;
    }

    @Override
    public boolean onStructureBlockBroken(ObjectiveInstance instance,
                                          MissionObjectiveDirector director, UUID playerId,
                                          int x, int y, int z, int tick) {
        if (ObjectiveComponent.finished(instance)) {
            return false;
        }
        // Section 28: whether ordinary damage may destroy a node is data. When the definition says
        // `requiresExplosion`, a broken node block is refused here and the node set records the
        // refusal - so a live test can see "the gun hit it and nothing happened" rather than
        // guessing whether the event arrived at all.
        NestNodeSet.Node node = nodeAt(instance, x, y, z);
        if (node == null) {
            return false;
        }
        NestNodeSet.Outcome outcome = nodes.damage(node.id(), NestNodeSet.DamageKind.GUNFIRE,
                instance.definition().nest().gunDamage(), tick);
        if (!outcome.accepted()) {
            return false;
        }
        instance.invalidateProgressPush();
        director.reportProgress(instance, true);
        return true;
    }

    /**
     * The node whose world position matches a block position, or null.
     *
     * <p>Matched by anchor plus offset rather than by a stored block reference: section 7 forbids
     * keeping a world position as the runtime's handle, and a computed position cannot go stale.
     */
    public NestNodeSet.Node nodeAt(ObjectiveInstance instance, int x, int y, int z) {
        for (NestNodeSet.Node node : nodes.all()) {
            if ((int) Math.floor(node.worldX(instance.anchorX())) == x
                    && (int) Math.floor(node.worldY(instance.anchorY())) == y
                    && (int) Math.floor(node.worldZ(instance.anchorZ())) == z) {
                return node;
            }
        }
        return null;
    }

    /** Debug: destroy every node at once (section 36). */
    public int debugDestroyAll(ObjectiveInstance instance, MissionObjectiveDirector director,
                               int tick) {
        int changed = nodes.destroyAll(tick);
        if (changed > 0) {
            instance.invalidateProgressPush();
            director.reportProgress(instance, true);
        }
        return changed;
    }

    /** Debug: destroy one node by id (section 36). */
    public boolean debugDestroy(ObjectiveInstance instance, MissionObjectiveDirector director,
                                String nodeId, int tick) {
        NestNodeSet.Outcome outcome = nodes.damage(nodeId, NestNodeSet.DamageKind.DEBUG, 0.0,
                tick);
        if (outcome.accepted()) {
            instance.invalidateProgressPush();
            director.reportProgress(instance, true);
        }
        return outcome.accepted();
    }

    @Override
    public void onPlayerGone(ObjectiveInstance instance, MissionObjectiveDirector director,
                             UUID playerId) {
        observers.close(playerId);
    }

    @Override
    public void onRelease(ObjectiveInstance instance, MissionObjectiveDirector director) {
        observers.clear();
        nodes.reset();
    }

    @Override
    public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance instance,
                                               MissionObjectiveDirector director, double[] viewer,
                                               boolean inRange, boolean canInteract) {
        return ObjectiveUiSupport.entry(instance, director, viewer, inRange, canInteract,
                currentStepLabel(instance), 0, false, instance.guardState().anyFired(),
                nodes.destroyedCount() + "/" + nodes.requiredNodes() + " nodes");
    }

    @Override
    public String currentStepLabel(ObjectiveInstance instance) {
        return nodes.destroyedCount() + " / " + nodes.requiredNodes() + " nodes destroyed";
    }

    @Override
    public String debugDescribe(ObjectiveInstance instance) {
        return "nest " + nodes.describe() + " | step=" + instance.timeline().describe()
                + " progress=" + instance.progress().describe();
    }

    /** True when every required node is gone. Read by the completion check through progress. */
    public boolean isCleared() {
        return nodes.isComplete();
    }
}
