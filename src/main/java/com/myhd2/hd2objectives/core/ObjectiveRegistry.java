package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The mission-scoped instance registry.
 *
 * <p>Owns the instance set, the objective serial and the lookup indices. It is deliberately
 * <b>not</b> a second combat director: it knows nothing about Terminids, spawning, budgets or
 * groups. Everything enemy-related is delegated to  through one callback
 * ({@code GuardRequester}); the registry's whole job is to hold instances, hand them out by id and
 * release them.
 *
 * <p><b>No per-tick scanning.</b> Section 45 forbids scanning every player, block or entity each
 * tick, and the same discipline applies here: the registry never iterates its map to answer a
 * question unless the caller explicitly asks for a list. There is an active-objective index
 * maintained on insertion and removal, so {@code activeCount()} is a field read rather than a
 * sweep.
 *
 * <p><b>Anchored lookups are bounded.</b> {@link #nearestWithin} walks the active list, but callers
 * only reach it from an event (a player interacting, an explosion detonating), never from a tick
 * loop; and the list is bounded by a mission's objective count, not by the world.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveRegistry {

    /** Hard ceiling on live objectives per mission. */
    public static final int MAX_OBJECTIVES_PER_MISSION = 64;

    /** The id used when an instance is created before its definition is known. Never happens. */
    private static final String UNKNOWN = "hd2objectives:unknown";

    private final UUID missionId;
    private final long missionSeed;
    private final Map<UUID, ObjectiveInstance> byId = new LinkedHashMap<>();
    private final Map<String, UUID> instanceIdByExternalKey = new LinkedHashMap<>();
    private long serial;
    private int liveCount;

    public ObjectiveRegistry(UUID missionId, long missionSeed) {
        this.missionId = missionId;
        this.missionSeed = missionSeed;
    }

    public UUID missionId() {
        return missionId;
    }

    public long missionSeed() {
        return missionSeed;
    }

    /** Next serial for seed derivation. Monotonic; never reused inside one mission. */
    public long nextSerial() {
        return serial++;
    }

    // ------------------------------------------------------------------ creation

    /**
     * Builds and registers an instance.
     *
     * <p>The {@code initializer} is called exactly once with the finished instance, and is the
     * only place a type-specific component may be attached. A failed initializer must throw: the
     * instance is registered first so the component can see its own id, and a half-built objective
     * left in the registry would be far worse than a refused creation.
     *
     * @throws IllegalStateException when the mission is at {@link #MAX_OBJECTIVES_PER_MISSION}
     */
    public ObjectiveInstance create(ObjectiveDefinition definition,
                                    ObjectiveCreationRequest request,
                                    Function<ObjectiveInstance, ?> initializer) {
        if (definition == null) {
            throw new IllegalArgumentException("cannot create an objective without a definition");
        }
        if (request == null) {
            throw new IllegalArgumentException("cannot create an objective without a request");
        }
        if (byId.size() >= MAX_OBJECTIVES_PER_MISSION) {
            throw new IllegalStateException("mission " + (missionId == null ? "-"
                    : missionId.toString().substring(0, 8)) + " already holds "
                    + MAX_OBJECTIVES_PER_MISSION + " objectives; refusing to create another");
        }
        StepTimeline timeline = request.placementSource() == PlacementSource.MISSION_LAYOUT
                && definition.type() == ObjectiveType.RADAR_STATION
                ? RadarConsole.timeline() : ObjectiveTimelines.forDefinition(definition);
        ProgressAccumulator progress = new ProgressAccumulator(ObjectiveTimelines.capFor(definition));
        ObjectiveInstance instance = new ObjectiveInstance(UUID.randomUUID(), definition, missionId,
                request.worldKey(), request.anchorX(), request.anchorY(), request.anchorZ(),
                request.placementSource(), request.seed(), request.serial(), timeline, progress);
        byId.put(instance.instanceId(), instance);
        try {
            if (initializer != null) {
                initializer.apply(instance);
            }
        } catch (RuntimeException e) {
            byId.remove(instance.instanceId());
            throw e;
        }
        return instance;
    }

    /** Registers an already-built instance. Used by the simulation, which builds its own. */
    public void register(ObjectiveInstance instance) {
        if (instance == null || byId.containsKey(instance.instanceId())) {
            return;
        }
        byId.put(instance.instanceId(), instance);
    }

    // ------------------------------------------------------------------ lookup

    public ObjectiveInstance get(UUID instanceId) {
        return instanceId == null ? null : byId.get(instanceId);
    }

    public boolean contains(UUID instanceId) {
        return instanceId != null && byId.containsKey(instanceId);
    }

    public int size() {
        return byId.size();
    }

    /** Live objectives: AVAILABLE, ACTIVE or COMPLETING. A field read, not a sweep. */
    public int liveCount() {
        return liveCount;
    }

    public boolean isEmpty() {
        return byId.isEmpty();
    }

    public Collection<ObjectiveInstance> all() {
        return Collections.unmodifiableCollection(byId.values());
    }

    /** Every live objective, in creation order. */
    public List<ObjectiveInstance> live() {
        List<ObjectiveInstance> out = new ArrayList<>(liveCount);
        for (ObjectiveInstance instance : byId.values()) {
            if (instance.isLive() && !instance.isCleanedUp()) {
                out.add(instance);
            }
        }
        return out;
    }

    /** Every objective of one category, in creation order. Used by the result snapshot. */
    public List<ObjectiveInstance> ofCategory(ObjectiveCategory category) {
        List<ObjectiveInstance> out = new ArrayList<>();
        for (ObjectiveInstance instance : byId.values()) {
            if (instance.definition().category() == category) {
                out.add(instance);
            }
        }
        return out;
    }

    public List<ObjectiveInstance> ofType(ObjectiveType type) {
        List<ObjectiveInstance> out = new ArrayList<>();
        for (ObjectiveInstance instance : byId.values()) {
            if (instance.definition().type() == type) {
                out.add(instance);
            }
        }
        return out;
    }

    /**
     * The closest live objective within {@code radius} of a position.
     *
     * <p>Reached only from an event, never from a tick loop (section 45). The distance test is
     * squared, so no {@code sqrt} runs per candidate.
     *
     * @param includeDormant true to also consider DORMANT objectives (the debug commands want
     *                       this; gameplay does not)
     */
    public ObjectiveInstance nearestWithin(double x, double y, double z, double radius,
                                           boolean includeDormant) {
        if (!(radius > 0.0)) {
            return null;
        }
        double best = radius * radius;
        ObjectiveInstance found = null;
        for (ObjectiveInstance instance : byId.values()) {
            if (instance.isCleanedUp() || instance.isTerminal()) {
                continue;
            }
            if (!includeDormant && instance.state() == ObjectiveState.DORMANT) {
                continue;
            }
            double dx = instance.anchorX() - x;
            double dy = instance.anchorY() - y;
            double dz = instance.anchorZ() - z;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= best) {
                best = d2;
                found = instance;
            }
        }
        return found;
    }

    /** Squared distance from a position to an instance's anchor; never negative. */
    public static double distanceSquared(ObjectiveInstance instance, double x, double y,
                                         double z) {
        double dx = instance.anchorX() - x;
        double dy = instance.anchorY() - y;
        double dz = instance.anchorZ() - z;
        return dx * dx + dy * dy + dz * dz;
    }

    // ------------------------------------------------------------------ external keys

    /**
     * Binds a non-UUID key (a block position string, a node id) to an instance.
     *
     * <p>This is how a block entity that was loaded from disk — and therefore only knows its own
     * position — finds the objective it belongs to, without the objective having to store a
     * block reference (section 7). The map is bounded by
     * {@link ObjectiveInstance#MAX_RUNTIME_ENTRIES} multiplied by the objective count, and every
     * entry is removed by {@link #release}.
     */
    public void bindExternalKey(String key, UUID instanceId) {
        if (key == null || instanceId == null) {
            return;
        }
        if (!instanceIdByExternalKey.containsKey(key)
                && instanceIdByExternalKey.size()
                >= MAX_OBJECTIVES_PER_MISSION * ObjectiveInstance.MAX_RUNTIME_ENTRIES) {
            throw new IllegalStateException("external key index is full; an objective is binding "
                    + "keys without releasing them");
        }
        instanceIdByExternalKey.put(key, instanceId);
    }

    public ObjectiveInstance byExternalKey(String key) {
        if (key == null) {
            return null;
        }
        UUID id = instanceIdByExternalKey.get(key);
        return id == null ? null : byId.get(id);
    }

    public int externalKeyCount() {
        return instanceIdByExternalKey.size();
    }

    // ------------------------------------------------------------------ release

    /**
     * Releases one instance: its external keys, then its own state, then its registry slot
     * (section 34).
     *
     * @return true when something was released, false when the id was unknown or already released
     */
    public boolean release(UUID instanceId) {
        ObjectiveInstance instance = byId.remove(instanceId);
        if (instance == null) {
            return false;
        }
        if (instance.isLive()) {
            liveCount = Math.max(0, liveCount - 1);
        }
        instanceIdByExternalKey.values().removeIf(instanceId::equals);
        instance.release();
        return true;
    }

    /** The instance moved between live and not-live. The director reports this, not the state. */
    public void noteLivenessChanged(boolean wasLive, boolean isLive) {
        if (wasLive == isLive) {
            return;
        }
        liveCount = Math.max(0, liveCount + (isLive ? 1 : -1));
    }

    /**
     * Drops everything (section 34: world unload / mission cancel).
     *
     * <p>Every instance is released before the maps are cleared, so a crash of some kind cannot
     * leave an instance's own state (a node set, an operator lock) alive after the mission is
     * gone. Returns how many instances were released, which is what the acceptance check reports.
     */
    public int releaseAll() {
        int released = 0;
        for (ObjectiveInstance instance : new ArrayList<>(byId.values())) {
            instance.release();
            released++;
        }
        byId.clear();
        instanceIdByExternalKey.clear();
        liveCount = 0;
        return released;
    }

    /** True when nothing at all is held — the post-cleanup leak assertion (section 50 A10). */
    public boolean isFullyReleased() {
        return byId.isEmpty() && instanceIdByExternalKey.isEmpty() && liveCount == 0;
    }

    /** The definition id used before a definition is resolved; kept for the log path only. */
    public static String unknownDefinitionId() {
        return UNKNOWN;
    }
}
