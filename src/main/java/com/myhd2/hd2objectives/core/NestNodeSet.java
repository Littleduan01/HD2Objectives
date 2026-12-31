package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The nest's node set and destruction bookkeeping.
 *
 * <p>Section 30 states the requirement in one line: "the same node must not be counted twice".
 * That is not a property of the explosion handler or of the block — a block can be told to break
 * twice by a duplicated event, two players can hit the same node in the same tick, and a
 * {@code LivingDestroyBlockEvent} can fire twice for one logical destruction. It is a property of
 * <b>this</b> set, which is why the set exists as a pure-JDK object that a unit test can hammer.
 *
 * <p><b>Nodes are identified by their definition id, not by position.</b> A position is a world
 * reference (section 7 forbids keeping one) and two nodes could legitimately share a column at
 * different heights. The id is stable, comes from the definition, and is what a command types.
 *
 * <p><b>Damage rules are data.</b> Section 28 asks whether ordinary gunfire may destroy a node to
 * be data-driven, with {@code requiresExplosion = true} as the recommended default. Both branches
 * are implemented here rather than in the block, so the block stays a block and the rule stays
 * testable offline.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class NestNodeSet {

    /** How a node was damaged. Chosen by the caller from the damage source it saw. */
    public enum DamageKind {
        /** A qualifying explosion. */
        EXPLOSION,
        /** An ordinary projectile or melee hit. */
        GUNFIRE,
        /** A debug command. Always allowed, and always recorded as an override. */
        DEBUG
    }

    /**
     * The result of one destruction attempt.
     *
     * @param accepted     true when this call is the one that destroyed the node
     * @param alreadyGone  true when the node existed and was already destroyed — the duplicate
     *                     case section 44 is about
     * @param unknownNode  true when no node carries that id
     * @param ruleRefused  true when the damage kind was not allowed to destroy this node
     * @param nodeId       the node involved, or the id that was asked for
     * @param destroyed    total destroyed after this call
     * @param required     total required for completion
     * @param latticeNote  true when this call completed the nest
     */
    public record Outcome(boolean accepted, boolean alreadyGone, boolean unknownNode,
                          boolean ruleRefused, String nodeId, int destroyed, int required,
                          boolean completes) {

        /** True when nothing about the nest changed. */
        public boolean isNoOp() {
            return !accepted;
        }

        /** A short reason for the log; empty when the call was accepted. */
        public String refusalReason() {
            if (accepted) {
                return "";
            }
            if (unknownNode) {
                return "unknown node";
            }
            if (alreadyGone) {
                return "already destroyed";
            }
            if (ruleRefused) {
                return "damage kind refused by the definition";
            }
            return "no change";
        }
    }

    /** One node's mutable state. */
    public static final class Node {
        private final String id;
        private final double dx;
        private final double dy;
        private final double dz;
        private final double maxHealth;
        private double health;
        private boolean destroyed;
        private int destroyedAtTick = -1;
        private int hits;

        Node(String id, double dx, double dy, double dz, double maxHealth) {
            this.id = id;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.maxHealth = maxHealth;
            this.health = maxHealth;
        }

        public String id() {
            return id;
        }

        public double dx() {
            return dx;
        }

        public double dy() {
            return dy;
        }

        public double dz() {
            return dz;
        }

        public double maxHealth() {
            return maxHealth;
        }

        public double health() {
            return health;
        }

        public boolean isDestroyed() {
            return destroyed;
        }

        public int destroyedAtTick() {
            return destroyedAtTick;
        }

        /** How many damaging events this node has absorbed, accepted or not. */
        public int hits() {
            return hits;
        }

        public double healthRatio() {
            return maxHealth <= 0.0 ? 1.0 : Math.max(0.0, Math.min(1.0, health / maxHealth));
        }

        /** World position for this node, given the objective anchor. */
        public double worldX(double anchorX) {
            return anchorX + dx;
        }

        public double worldY(double anchorY) {
            return anchorY + dy;
        }

        public double worldZ(double anchorZ) {
            return anchorZ + dz;
        }

        @Override
        public String toString() {
            return id + (destroyed ? " destroyed@" + destroyedAtTick
                    : " " + Math.round(healthRatio() * 100) + "%");
        }
    }

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final int requiredNodes;
    private final boolean requiresExplosion;
    private final double explosionDamage;
    private final double gunDamage;
    private final double destroyRadius;
    private final double jitter;

    private int destroyedCount;
    private int duplicateAttempts;
    private int refusedAttempts;

    /**
     * Builds the set from a definition's config.
     *
     * @param objectiveSeed the instance seed, used to jitter each node's health so two nests in one
     *                      mission are not identical without making the result unreproducible
     */
    public NestNodeSet(ObjectiveTypeConfig.NestConfig config, long objectiveSeed) {
        if (config == null) {
            throw new IllegalArgumentException("a nest config is required");
        }
        this.requiredNodes = config.requiredNodes();
        this.requiresExplosion = config.requiresExplosion();
        this.explosionDamage = config.explosionDamage();
        this.gunDamage = config.gunDamage();
        this.destroyRadius = config.destroyRadius();
        this.jitter = config.nodeHealthJitter();
        int salt = 0;
        for (ObjectiveTypeConfig.NestNodeSpec spec : config.nodes()) {
            double base = spec.health(config.nodeHealth());
            if (jitter > 0.0) {
                // Deterministic from (seed, node index): the same mission replays identically, and
                // a node's health does not change if another node is destroyed first.
                double unit = ObjectiveSeed.unit(objectiveSeed, 0x4E455354L + salt);
                base *= 1.0 + (unit * 2.0 - 1.0) * jitter;
            }
            nodes.put(spec.id().toLowerCase(Locale.ROOT),
                    new Node(spec.id(), spec.dx(), spec.dy(), spec.dz(), base));
            salt++;
        }
    }

    // ------------------------------------------------------------------ reads

    public int totalNodes() {
        return nodes.size();
    }

    public int requiredNodes() {
        return requiredNodes;
    }

    public int destroyedCount() {
        return destroyedCount;
    }

    public int remainingNodes() {
        return nodes.size() - destroyedCount;
    }

    public boolean requiresExplosion() {
        return requiresExplosion;
    }

    public double explosionDamage() {
        return explosionDamage;
    }

    public double gunDamage() {
        return gunDamage;
    }

    public double destroyRadius() {
        return destroyRadius;
    }

    /** How many times a call arrived for an already-destroyed node (section 44). */
    public int duplicateAttempts() {
        return duplicateAttempts;
    }

    /** How many calls were refused by the damage rule. Not the same as a duplicate. */
    public int refusedAttempts() {
        return refusedAttempts;
    }

    /** True when enough nodes are gone. The completion rule reads this, not the caller. */
    public boolean isComplete() {
        return destroyedCount >= requiredNodes;
    }

    public Node node(String id) {
        return id == null ? null : nodes.get(id.toLowerCase(Locale.ROOT));
    }

    /** The node nearest a world position, or null when none is within {@code radius}. */
    public Node nearestNode(double anchorX, double anchorY, double anchorZ, double x, double y,
                            double z, double radius) {
        if (!(radius > 0.0)) {
            return null;
        }
        double best = radius * radius;
        Node found = null;
        for (Node node : nodes.values()) {
            if (node.isDestroyed()) {
                continue;
            }
            double dx = node.worldX(anchorX) - x;
            double dy = node.worldY(anchorY) - y;
            double dz = node.worldZ(anchorZ) - z;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= best) {
                best = d2;
                found = node;
            }
        }
        return found;
    }

    /** Every node, in definition order. */
    public List<Node> all() {
        return Collections.unmodifiableList(new ArrayList<>(nodes.values()));
    }

    /**
     * The node at the nest's centre — the hole a round has to go down.
     *
     * <p>Defined as the node whose offset from the anchor is zero, which is what "the hole" means
     * geometrically: the anchor names the nest, and the core sits on it. The shipped layouts all
     * place a node there.
     *
     * <p>Falls back to the first node when a layout has nothing at dead centre. That keeps this
     * method total and, more importantly, keeps the demolition check meaningful: without a centre
     * there is no "inside the hole", so every blast would be scored against the shell threshold and
     * a grenade could never destroy a nest. Naming the nearest thing to the centre as the hole is
     * the closest a layout without one can come to the mechanic.
     */
    public Node core() {
        Node first = null;
        for (Node node : nodes.values()) {
            if (first == null) {
                first = node;
            }
            if (node.dx == 0.0 && node.dz == 0.0) {
                return node;
            }
        }
        return first;
    }

    /** Ids of the destroyed nodes, in destruction order is <b>not</b> guaranteed — set order. */
    public Set<String> destroyedIds() {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (Node node : nodes.values()) {
            if (node.isDestroyed()) {
                out.add(node.id());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ destruction

    /**
     * Applies damage to one node.
     *
     * <p>Every rejection path is a distinct {@link Outcome} rather than a shared {@code false}, so
     * a live test can tell "the same node was hit twice" from "a gun hit an explosion-only node"
     * from "the id was wrong" — three different bugs that would otherwise produce the same log
     * line.
     *
     * @param kind      where the damage came from; decides whether the rule allows it
     * @param amount    damage to apply; 0 means "use the definition's value for this kind"
     * @param nowTick   mission tick, recorded for the summary
     */
    public Outcome damage(String nodeId, DamageKind kind, double amount, int nowTick) {
        Node node = node(nodeId);
        if (node == null) {
            return new Outcome(false, false, true, false, nodeId, destroyedCount, requiredNodes,
                    false);
        }
        if (node.isDestroyed()) {
            // The duplicate path. Counted, not thrown: a second explosion on a dead node is
            // expected in gameplay, and refusing it silently is exactly the requirement.
            duplicateAttempts++;
            node.hits++;
            return new Outcome(false, true, false, false, node.id(), destroyedCount,
                    requiredNodes, false);
        }
        node.hits++;
        DamageKind effective = kind == null ? DamageKind.GUNFIRE : kind;
        if (effective == DamageKind.GUNFIRE && requiresExplosion) {
            refusedAttempts++;
            return new Outcome(false, false, false, true, node.id(), destroyedCount,
                    requiredNodes, false);
        }
        double applied = amount > 0.0 ? amount
                : (effective == DamageKind.EXPLOSION ? explosionDamage : gunDamage);
        if (!(applied > 0.0) || !Double.isFinite(applied)) {
            refusedAttempts++;
            return new Outcome(false, false, false, false, node.id(), destroyedCount,
                    requiredNodes, false);
        }
        node.health -= applied;
        if (node.health > 0.0) {
            return new Outcome(false, false, false, false, node.id(), destroyedCount,
                    requiredNodes, false);
        }
        // `wasComplete` is read before the increment, and it is what makes `completes` mean "this
        // call crossed the threshold" rather than "the nest happens to be complete now".
        //
        // Found by the nest completion test: with the obvious `destroyedCount >= requiredNodes`
        // the flag came back true for every node destroyed after the requirement was met, so a
        // 5-node layout with requiredNodes = 3 reported completion three times. Nothing downstream
        // would have acted on it twice - the state machine is what refuses a second completion -
        // but a boolean named `completes` that is true three times is a lie, and the next caller
        // that trusts it would have introduced a second completion path.
        boolean wasComplete = destroyedCount >= requiredNodes;
        node.health = 0.0;
        node.destroyed = true;
        node.destroyedAtTick = nowTick;
        destroyedCount++;
        return new Outcome(true, false, false, false, node.id(), destroyedCount, requiredNodes,
                !wasComplete && destroyedCount >= requiredNodes);
    }

    /**
     * Destroys every node regardless of rule. Debug path only (section 36).
     *
     * @return how many nodes this call actually destroyed
     */
    public int destroyAll(int nowTick) {
        int changed = 0;
        for (Node node : nodes.values()) {
            if (node.isDestroyed()) {
                continue;
            }
            node.destroyed = true;
            node.destroyedAtTick = nowTick;
            node.health = 0.0;
            destroyedCount++;
            changed++;
        }
        return changed;
    }

    /** Clears all state (section 34). */
    public void reset() {
        for (Node node : nodes.values()) {
            node.destroyed = false;
            node.destroyedAtTick = -1;
            node.hits = 0;
            node.health = node.maxHealth;
        }
        destroyedCount = 0;
        duplicateAttempts = 0;
        refusedAttempts = 0;
    }

    /**
     * The progress value this set contributes, in the same units the completion rule uses: whole
     * destroyed nodes. The runtime copies this into the objective's accumulator so the HUD bar and
     * the node count can never disagree.
     */
    public double progressValue() {
        return destroyedCount;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("nodes=").append(destroyedCount).append('/').append(requiredNodes)
                .append(" (of ").append(nodes.size()).append(')');
        sb.append(requiresExplosion ? " explosion-only" : " guns-allowed");
        if (duplicateAttempts > 0) {
            sb.append(" duplicates=").append(duplicateAttempts);
        }
        if (refusedAttempts > 0) {
            sb.append(" refused=").append(refusedAttempts);
        }
        for (Node node : nodes.values()) {
            sb.append(' ').append(node);
        }
        return sb.toString();
    }
}
