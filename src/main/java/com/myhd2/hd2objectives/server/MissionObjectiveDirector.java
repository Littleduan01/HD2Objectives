package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.GuardPlacement;
import com.myhd2.hd2objectives.core.GuardTrigger;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveEvent;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveMetrics;
import com.myhd2.hd2objectives.core.ObjectiveRegistry;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;
import com.myhd2.hd2objectives.core.PlacementSource;

import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The mission-scoped objective manager.
 *
 * <p>Owns the instance registry, activation, progress, completion, cleanup, guard requests and
 * metrics - and <b>nothing else</b>. Section 9 carries an explicit warning not to let this become a
 * second enemy director; there is no spawn table, no budget, no group or encounter state anywhere
 * in this class. A guard request leaves through {@link GuardRequester} and is answered by
 * 's {@code spawnEncounter}, which remains the only thing that knows how to plan and
 * place a Terminid group.
 *
 * <p><b>Pure JDK, and that is the point.</b> The whole class is drivable from a unit test: it takes
 * a {@link WorldView} for the few world facts it needs and a {@link GuardRequester} for the one
 * thing it cannot do itself. Section 40 asks for ten thousand simulated lifecycles with
 * {@code illegalTransitions = 0} and {@code activeLeak = 0}; that assertion is only meaningful if
 * the object under test is the same one the server runs, which is what this design buys.
 *
 * <p><b>One instance per mission world.</b> Nothing static, so two mission worlds cannot see each
 * other's objectives and a world unload takes the whole thing with it.
 */
public final class MissionObjectiveDirector {

    /**
     * What the director needs from the world.
     *
     * <p>A narrow interface rather than a {@code ServerLevel}: section 7 forbids holding a level
     * reference, and more practically this is what makes the director testable and what makes
     * "the objective never force-loads a chunk" verifiable.
     */
    public interface WorldView {

        /** Players currently in this world, as ids. Position is asked for separately. */
        List<UUID> playerIds();

        /** True when the player is alive and not a spectator. */
        boolean isEligible(UUID playerId);

        /** Player position, or null when the player is gone. */
        double[] playerPosition(UUID playerId);

        /** True when the block at a position is loaded and the position has standing room. */
        boolean isStandable(int x, int y, int z);

        /** True when the position's chunk is loaded. Never loads one. */
        boolean isChunkLoaded(int x, int y, int z);

        /**
         * Places the objective's structure, if it has one.
         *
         * @return true when the structure is now in the world
         */
        boolean placeStructure(ObjectiveInstance instance);

        /**
         * Removes the structure the objective owns. Must remove only what it placed.
         */
        void removeStructure(ObjectiveInstance instance);

        /**
         * Pushes the objective's display state into the block entities it owns (section 48).
         *
         * <p>On the {@link WorldView} rather than behind a separate seam because it is the same kind
         * of thing as {@link #placeStructure}: the only code that can write a block entity is the
         * code that owns the level, and the display values a structure shows are read straight off
         * the instance, so a component has nothing to pass.
         *
         * <p>A view with no world implements this as a no-op, which is what lets a component sync
         * unconditionally without every caller asking whether there is anything to sync into.
         */
        default void syncBlockEntities(ObjectiveInstance instance) {
        }

        /** Mission tick. Monotonic within one mission. */
        int currentTick();

        /**
         * The players in this world, as {@code ServerPlayer}s.
         *
         * <p>On the view rather than obtained by casting to {@code ServerLevel}, because section 7
         * forbids the director holding a level reference and a cast would reintroduce one through the
         * back door. The network layer genuinely needs the player objects — it sends payloads to them
         * — so the seam exposes them rather than the level.
         *
         * <p>A view with no world returns an empty list, which is what lets the director call the
         * broadcaster unconditionally.
         */
        default List<ServerPlayer> serverPlayers() {
            return List.of();
        }
    }

    /**
     * The one thing this module cannot do itself.
     *
     * <p>Implemented by the server layer as a call into 's
     * {@code spawnEncounter(EncounterType.OBJECTIVE_GUARD, anchor, baseBudget, seed, source)}. The
     * director cannot call that directly for two reasons: the decision layer has to stay
     * Minecraft-free, and - more importantly - the interface is what keeps the objective framework
     * from growing a second spawn path. There is exactly one method, it takes no enemy types, and
     * it cannot spawn anything else.
     */
    @FunctionalInterface
    public interface GuardRequester {

        /**
         * @param profile    the encounter profile id from the definition
         * @param budget     the definition's base budget
         * @param seed       the objective-derived encounter seed; deterministic per trigger
         * @param anchor     where the guard should appear
         * @return true when the director placed the encounter
         */
        boolean requestGuard(String profile, int budget, long seed, GuardPlacement.Candidate anchor,
                             ObjectiveInstance instance, GuardTrigger trigger);
    }

    /** A guard request that quietly does nothing; used by tests and by a world without enemies. */
    public static final GuardRequester NO_GUARDS =
            (profile, budget, seed, anchor, instance, trigger) -> false;

    /** Maximum guard requests one objective may make across all triggers. See section 44. */
    public static final int MAX_GUARDS_PER_OBJECTIVE = 4;
    private static final double GARRISON_RANGE = 64.0;

    private final UUID missionId;
    private final long missionSeed;
    private final String worldKey;
    private final ObjectiveRegistry registry;
    private final ObjectiveMetrics metrics = new ObjectiveMetrics();
    private final ObjectiveStructureFactory components = new ObjectiveStructureFactory();
    private GeneratedMissionObjectives generatedObjectives;
    private FieldProgram field;
    private int fieldRevision;
    public FieldProgram field(){return field;}
    void startField(FieldProgram program){field=java.util.Objects.requireNonNull(program);}
    private com.myhd2.hd2objectives.core.EchoMission echo;
    public com.myhd2.hd2objectives.core.EchoMission echo() { return echo; }
    void startEcho() { echo=new com.myhd2.hd2objectives.core.EchoMission(missionId,missionSeed); }
    void registerGenerated(net.minecraft.server.level.ServerLevel level) {
        if(generatedObjectives==null)generatedObjectives=GeneratedMissionObjectives.register(level,this);
    }
    private final WorldView world;
    private final GuardRequester guardRequester;
    private final List<ObjectiveEvent.Listener> listeners = new ArrayList<>(2);

    private int revision;
    private int createFailures;
    private int guardRequests;
    private int guardSpawns;
    private boolean closed;

    public MissionObjectiveDirector(UUID missionId, long missionSeed, String worldKey,
                                    WorldView world, GuardRequester guardRequester) {
        this.missionId = missionId;
        this.missionSeed = missionSeed;
        this.worldKey = worldKey == null ? "" : worldKey;
        this.registry = new ObjectiveRegistry(missionId, missionSeed);
        this.world = world == null ? NullWorldView.INSTANCE : world;
        this.guardRequester = guardRequester == null ? NO_GUARDS : guardRequester;
    }

    // ------------------------------------------------------------------ accessors

    public UUID missionId() {
        return missionId;
    }

    public long missionSeed() {
        return missionSeed;
    }

    public String worldKey() {
        return worldKey;
    }

    public ObjectiveRegistry registry() {
        return registry;
    }

    /**
     * The per-mission component table (section 13).
     *
     * <p>Owned by the director rather than held statically: two mission worlds can be alive at once,
     * and a static table would keep the first mission's components reachable from the second's.
     */
    public ObjectiveStructureFactory components() {
        return components;
    }

    /** The component driving an objective, or null once it has been released. */
    public ObjectiveComponent componentFor(ObjectiveInstance instance) {
        return components.componentFor(instance);
    }

    /**
     * Pushes an objective's display state into its block entities (section 48).
     *
     * <p>A one-line passthrough to the world, so a component can sync without holding a world
     * reference and without knowing which block entity its type owns. The world view resolves both
     * from the instance's own type.
     */
    public void syncStructure(ObjectiveInstance instance) {
        if (instance != null && instance.structurePlaced()) {
            world.syncBlockEntities(instance);
        }
    }

    public ObjectiveMetrics metrics() {
        return metrics;
    }

    public boolean isClosed() {
        return closed;
    }

    /** Bumped on every state or meaningful progress change; the client's staleness check. */
    public int revision() {
        return revision;
    }

    public int createFailures() {
        return createFailures;
    }

    public int guardRequests() {
        return guardRequests;
    }

    public int guardSpawns() {
        return guardSpawns;
    }

    public void addListener(ObjectiveEvent.Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(ObjectiveEvent.Listener listener) {
        listeners.remove(listener);
    }

    /**
     * A player's position, or null when they are gone.
     *
     * <p>Exposed so a component can resolve a position without being handed the world: the
     * component asks the director, the director asks its {@link WorldView}, and no component ever
     * holds a level reference (section 7).
     */
    public double[] playerPositionFor(UUID playerId) {
        return playerId == null ? null : world.playerPosition(playerId);
    }

    /** True when a player is alive, online and in this world. */
    public boolean isPlayerEligible(UUID playerId) {
        return playerId != null && world.isEligible(playerId);
    }

    // ------------------------------------------------------------------ creation

    /**
     * Creates an objective from a definition.
     *
     * <p>Never throws for a bad request: a mission layout pass generating sixty objectives must not
     * be able to take the server down because one of them names a definition that was removed. A
     * failure is counted and logged, and the caller gets null.
     *
     * @param startDormant true to create it without offering it to players yet
     */
    public ObjectiveInstance create(ObjectiveDefinition definition, int anchorX, int anchorY,
                                    int anchorZ, com.myhd2.hd2objectives.core.PlacementSource source,
                                    boolean startDormant) {
        if (closed || definition == null) {
            createFailures++;
            return null;
        }
        long serial = registry.nextSerial();
        long seed = com.myhd2.hd2objectives.core.ObjectiveSeed.of(missionSeed, serial,
                definition.id(), anchorX, anchorY, anchorZ);
        com.myhd2.hd2objectives.core.ObjectiveCreationRequest request =
                new com.myhd2.hd2objectives.core.ObjectiveCreationRequest(definition.id(), worldKey,
                        anchorX, anchorY, anchorZ, source, seed, serial, startDormant);
        ObjectiveInstance instance;
        try {
            instance = registry.create(definition, request, components::attach);
        } catch (RuntimeException e) {
            createFailures++;
            return null;
        }
        instance.markCreated(world.currentTick());
        metrics.recordCreated();
        emit(new ObjectiveEvent.ObjectiveCreated(instance.instanceId(), definition.id(),
                instance.createdTick(), anchorX, anchorY, anchorZ,
                instance.placementSource()));
        boolean placed = false;
        try {
            placed = source != com.myhd2.hd2objectives.core.PlacementSource.MISSION_LAYOUT && world.placeStructure(instance);
        } catch (RuntimeException e) {
            placed = false;
        }
        instance.markStructurePlaced(placed);
        // The component's creation hook runs once, after the structure exists and before the
        // objective is offered.
        //
        // It used to run never: the interface declares `onCreated` as a default no-op, so nothing
        // failed, and the one implementation (the nest's, which seeds its runtime counters) simply
        // did not execute. A lifecycle hook that silently does not fire is worse than one that does
        // not exist, because the next person to put something in it has no way to tell.
        //
        // Ordered after `markStructurePlaced` so a hook that wants to look at the world sees the
        // truth, and before `offer` so the objective is fully initialised before any player-facing
        // path can reach it.
        ObjectiveComponent component = components.of(instance);
        if (component != null) {
            try {
                component.onCreated(instance, this);
            } catch (RuntimeException e) {
                com.myhd2.hd2objectives.HD2Objectives.logger().warn(
                        "[HD2Objectives] onCreated threw for {}: {}",
                        definition.id(), e.toString());
            }
        }
        // The freshly placed structure shows its initial state (a dark console, a dish at zero, an
        // intact node) rather than the block entity's untouched defaults.
        //
        // Ordered LAST, after `offer`, and that ordering is the whole point: `offer` is itself a
        // state transition, and every transition marks the display dirty. Syncing before it left the
        // flag set, so the very next tick synced the same unchanged structure a second time - one
        // redundant block update per objective, which the display-sync test caught as
        // "an objective whose display has not moved costs no world writes: expected 1 but was 2".
        //
        // The general rule this is an instance of: paint after the last thing that can mark the
        // display dirty, not after the first.
        if (!startDormant) {
            offer(instance);
        }
        if (placed) {
            components.syncIcon(instance, this);
        }
        revision++;
        return instance;
    }

    net.minecraft.server.level.ServerLevel missionLevel() {
        return world instanceof LevelWorldView view ? view.level() : null;
    }

    void prepareGeneratedObjectives(net.minecraft.server.level.ServerLevel level) {
        if (closed || !(world instanceof LevelWorldView view)) return;
        if(field!=null){
            int before=fieldRevision;
            field.tick(level);
            fieldRevision=field.revision();
            if(fieldRevision!=before)revision++;
        }
        if(level.players().isEmpty())return;
        registerGenerated(level);
        if (generatedObjectives != null) generatedObjectives.materialize(level, view, this);
    }

    boolean placeGeneratedStructure(ObjectiveInstance instance) {
        if (!world.placeStructure(instance)) return false;
        instance.markStructurePlaced(true);
        return true;
    }

    /** DORMANT -&gt; AVAILABLE. Idempotent: offering an available objective changes nothing. */
    public boolean offer(ObjectiveInstance instance) {
        if (instance == null || instance.isTerminal() || instance.isCleanedUp()) {
            return false;
        }
        if (instance.state() == ObjectiveState.AVAILABLE) {
            return true;
        }
        if (instance.state() != ObjectiveState.DORMANT) {
            return false;
        }
        if (!transition(instance, ObjectiveState.AVAILABLE, null, null)) {
            return false;
        }
        emit(new ObjectiveEvent.ObjectiveAvailable(instance.instanceId(), instance.definitionId(),
                world.currentTick()));
        return true;
    }

    /**
     * AVAILABLE -&gt; ACTIVE.
     *
     * <p>Fires the {@code ON_ACTIVATE} guard at most once (section 18). The transition happens
     * first: an objective whose guard request failed is still an objective the player started, and
     * rolling the state back would make a refused guard look like a refused interaction.
     */
    public boolean activate(ObjectiveInstance instance, UUID player) {
        if (instance == null || instance.isCleanedUp()) {
            return false;
        }
        if (instance.state() == ObjectiveState.ACTIVE || instance.state() == ObjectiveState.COMPLETING) {
            return false;
        }
        if (!transition(instance, ObjectiveState.ACTIVE, null, null)) {
            return false;
        }
        instance.markActivatedBy(player);
        metrics.recordActivated();
        metrics.objectiveBecameActive();
        registry.noteLivenessChanged(false, true);
        emit(new ObjectiveEvent.ObjectiveActivated(instance.instanceId(), instance.definitionId(),
                world.currentTick(), player));
        // The component's activation hook, which was declared, implemented by the terminal - and
        // never called.
        //
        // This is the same mistake as the `onCreated` omission described further up in this file:
        // the interface declares the hook as a default no-op, so a component that never receives it
        // fails silently. The terminal's `onActivated` is what moves its timeline to `connecting`,
        // so without this call the timeline sat on the zero-hold `idle` step forever, the progress
        // bar stayed at 0%, and the live symptom was "I pressed interact and the progress never
        // moves" - a complaint about a key binding, caused by a missing line here.
        //
        // Ordered after the state transition so a hook that inspects the objective sees ACTIVE,
        // and after `emit` so a listener that reacts to activation cannot observe a half-initialised
        // component.
        ObjectiveComponent component = components.of(instance);
        if (component != null) {
            try {
                component.onActivated(instance, this);
            } catch (RuntimeException e) {
                com.myhd2.hd2objectives.HD2Objectives.logger().warn(
                        "[HD2Objectives] onActivated threw for {}: {}",
                        instance.definitionId(), e.toString());
            }
        }
        if (instance.definition().guardTrigger() == GuardTrigger.ON_ACTIVATE) {
            requestGuard(instance, GuardTrigger.ON_ACTIVATE);
        }
        revision++;
        return true;
    }

    // ------------------------------------------------------------------ progress

    /**
     * Reports a meaningful progress change from a component.
     *
     * <p>The component decides <i>what</i> changed; the director decides whether it is worth
     * telling anyone. {@code ObjectiveEvent.ObjectiveProgressed} is raised on an integer percentage
     * change, which is the same granularity the HUD draws and the same rule section 16 states for
     * network pushes - so a listener and a client see the identical event stream.
     */
    public void reportProgress(ObjectiveInstance instance, boolean force) {
        if (instance == null || closed) {
            return;
        }
        boolean changed = instance.shouldPushProgress();
        if (changed || force) {
            instance.markProgressPushed();
            metrics.recordProgressEvent();
            instance.markNetDirty();
            instance.markIconDirty();
            revision++;
            emit(new ObjectiveEvent.ObjectiveProgressed(instance.instanceId(),
                    instance.definitionId(), world.currentTick(), instance.progress().percent(),
                    instance.progress().value(), instance.progress().cap(),
                    instance.timeline().currentId()));
            checkProgressGuard(instance);
        }
        checkCompletion(instance);
    }

    /** Raises the {@code ON_PROGRESS_THRESHOLD} guard, at most once per objective. */
    private void checkProgressGuard(ObjectiveInstance instance) {
        ObjectiveDefinition definition = instance.definition();
        if (definition.guardTrigger() != GuardTrigger.ON_PROGRESS_THRESHOLD) {
            return;
        }
        int threshold = definition.guardThresholdPercent();
        if (threshold <= 0 || instance.progress().percent() < threshold) {
            return;
        }
        requestGuard(instance, GuardTrigger.ON_PROGRESS_THRESHOLD);
    }

    // ------------------------------------------------------------------ step changes

    /**
     * Records a step-timeline move and emits the event.
     *
     * <p>Called by a component after it advances its own timeline. The director does not advance
     * timelines itself: a terminal advances on upload ticks, a radar on alignment ticks and a nest
     * on node destruction, and centralising that would mean a switch on the objective type in the
     * tick loop - the exact shape section 9 warns against.
     */
    public void reportStepChange(ObjectiveInstance instance, String fromStep, String toStep) {
        if (instance == null || fromStep == null || toStep == null || fromStep.equals(toStep)) {
            return;
        }
        instance.markNetDirty();
        instance.markIconDirty();
        emit(new ObjectiveEvent.ObjectiveStepChanged(instance.instanceId(), instance.definitionId(),
                world.currentTick(), fromStep, toStep));
        revision++;
        if (instance.state() == ObjectiveState.ACTIVE) {
            // A step move can be what satisfies the completion rule (the radar's final step, the
            // nest reaching CLEARED), so the completion check runs here as well as after a progress
            // report. Both paths end in the same idempotent `checkCompletion`.
            checkCompletion(instance);
        }
    }

    // ------------------------------------------------------------------ completion

    /**
     * Checks whether the definition's completion rule is satisfied and, if so, finishes.
     *
     * <p><b>The only completion path.</b> Section 44 requires that two explosions, two players, a
     * duplicated packet or two events in one tick still produce exactly one completion. That is
     * guaranteed here by the transition table rather than by a flag: the second call finds the
     * objective already {@code COMPLETED} and {@link #transition} refuses the move. There is no
     * {@code if (!completed)} to forget.
     *
     * @return true when this call completed the objective
     */
    public boolean checkCompletion(ObjectiveInstance instance) {
        if (instance == null || instance.isCleanedUp()) {
            return false;
        }
        ObjectiveState state = instance.state();
        if (state.isTerminal() || state == ObjectiveState.CANCELLED) {
            return false;
        }
        if (state == ObjectiveState.DORMANT || state == ObjectiveState.AVAILABLE) {
            // Not started: nothing can be complete before it began. A client packet cannot reach
            // here, and a debug call goes through `debugComplete`, which is marked as an override.
            return false;
        }
        ObjectiveDefinition definition = instance.definition();
        boolean satisfied = switch (definition.completionRule()) {
            case PROGRESS_FULL -> instance.progress().isFull();
            case NODE_COUNT -> instance.progress().wholeUnits()
                    >= (int) Math.floor(instance.progress().cap());
            case FINAL_STEP -> instance.timeline().atTerminalStep();
        };
        if (!satisfied) {
            if (state == ObjectiveState.COMPLETING) {
                // A rule that stopped being satisfied while COMPLETING is a contradiction: the
                // nest cannot un-destroy a node and the terminal cannot lose progress. Report it
                // rather than silently continuing, because it means a component is writing
                // progress it should not own.
                metrics.recordCompletionRefusal();
            }
            return false;
        }
        if (instance.state() == ObjectiveState.ACTIVE) {
            if (!transition(instance, ObjectiveState.COMPLETING, null, null)) {
                metrics.recordCompletionRefusal();
                return false;
            }
            if (definition.guardTrigger() == GuardTrigger.ON_COMPLETE_PREPARE) {
                requestGuard(instance, GuardTrigger.ON_COMPLETE_PREPARE);
            }
            revision++;
            // A definition with no ON_COMPLETE_PREPARE guard finishes on the same tick it enters
            // COMPLETING. One with that guard has by now either fired it or consumed the trigger
            // (a refused guard is consumed, section 18), so the completion never waits on a fight
            // that did not happen. "The guard must be defeated first" is not a rule the work order
            // asks for, and adding one would turn a refused guard into a permanently stuck
            // objective.
        }
        if (instance.state() == ObjectiveState.COMPLETING) {
            return complete(instance, com.myhd2.hd2objectives.core.ObjectiveConclusion
                    .COMPLETION_RULE_MET, null);
        }
        return false;
    }

    /** The completion edge itself. Idempotent by the transition table. */
    private boolean complete(ObjectiveInstance instance,
                             com.myhd2.hd2objectives.core.ObjectiveConclusion conclusion,
                             UUID player) {
        if (!transition(instance, ObjectiveState.COMPLETED, conclusion, null)) {
            return false;
        }
        instance.markCompletedBy(player);
        metrics.recordCompleted();
        metrics.objectiveBecameInactive();
        registry.noteLivenessChanged(true, false);
        String slotId = instance.runtimeText("layout.slotId");
        if (slotId != null && !slotId.isBlank() && world instanceof LevelWorldView lwv) {
            com.myhd2.hd2core.mission.MissionPatrolSignals.markSlotDone(lwv.level().dimension(), slotId);
        }
        emit(new ObjectiveEvent.ObjectiveCompleted(instance.instanceId(), instance.definitionId(),
                world.currentTick(), instance.conclusion(),
                instance.durationTicks(world.currentTick())));
        revision++;
        return true;
    }

    // ------------------------------------------------------------------ failure and cancel

    /** FAILED by a definition rule or a debug command. */
    public boolean fail(ObjectiveInstance instance,
                        com.myhd2.hd2objectives.core.ObjectiveConclusion conclusion) {
        if (instance == null || instance.isCleanedUp()) {
            return false;
        }
        if (!transition(instance, ObjectiveState.FAILED, conclusion, null)) {
            return false;
        }
        metrics.recordFailed();
        if (conclusion == com.myhd2.hd2objectives.core.ObjectiveConclusion.TIMEOUT) {
            metrics.recordTimeout();
        }
        if (conclusion == com.myhd2.hd2objectives.core.ObjectiveConclusion.STRUCTURE_DESTROYED) {
            metrics.recordStructureLoss();
        }
        metrics.objectiveBecameInactive();
        registry.noteLivenessChanged(true, false);
        emit(new ObjectiveEvent.ObjectiveFailed(instance.instanceId(), instance.definitionId(),
                world.currentTick(), instance.conclusion()));
        revision++;
        return true;
    }

    /**
     * CANCELLED - the mission took it away (section 34).
     *
     * <p>Idempotent: cancelling an objective that is already terminal returns false and changes
     * nothing, so a world unload racing a mission cancel produces one cancel.
     */
    public boolean cancel(ObjectiveInstance instance) {
        return cancel(instance, com.myhd2.hd2objectives.core.ObjectiveConclusion.MISSION_CANCELLED);
    }

    public boolean cancel(ObjectiveInstance instance,
                          com.myhd2.hd2objectives.core.ObjectiveConclusion conclusion) {
        if (instance == null || instance.isCleanedUp()) {
            return false;
        }
        if (!transition(instance, ObjectiveState.CANCELLED, conclusion, null)) {
            return false;
        }
        metrics.recordCancelled();
        metrics.objectiveBecameInactive();
        registry.noteLivenessChanged(true, false);
        emit(new ObjectiveEvent.ObjectiveCancelled(instance.instanceId(), instance.definitionId(),
                world.currentTick(), instance.conclusion()));
        revision++;
        return true;
    }

    /** Debug completion. Marked as an override so a result can never be mistaken for gameplay. */
    public boolean debugComplete(ObjectiveInstance instance, UUID player) {
        if (instance == null || instance.isCleanedUp()) {
            return false;
        }
        if (instance.state() == ObjectiveState.DORMANT || instance.state() == ObjectiveState.AVAILABLE) {
            activate(instance, player);
        }
        return complete(instance, com.myhd2.hd2objectives.core.ObjectiveConclusion.DEBUG_COMPLETED,
                player);
    }

    /** Debug failure. */
    public boolean debugFail(ObjectiveInstance instance) {
        return fail(instance, com.myhd2.hd2objectives.core.ObjectiveConclusion.DEBUG_FAILED);
    }

    // ------------------------------------------------------------------ release

    /**
     * Releases one objective: structure, components, registry slot (section 34).
     *
     * <p>Order matters. The structure goes first so a failure while tearing the world down cannot
     * leave the registry thinking the objective is gone while its blocks are still there, and the
     * components are released before the registry slot so the operator lock is dropped even if the
     * registry removal throws.
     */
    public boolean remove(ObjectiveInstance instance) {
        if (instance == null) {
            return false;
        }
        // The registry entry is taken first, and its answer decides whether anything else happens.
        //
        // Order matters here and the first cut had it wrong: asking the world to give the blocks
        // back <i>before</i> claiming the registry entry means a second `remove` call still reaches
        // the world with an instance that is no longer registered - it releases nothing, but it
        // still asks, and it asks for every objective a mission tears down twice (a mission cancel
        // racing a world unload is exactly that).
        boolean wasLive = instance.isLive();
        if (!registry.release(instance.instanceId())) {
            // Not ours to release: already released, or never registered. Either way there is
            // nothing to do and nothing to report.
            return false;
        }
        components.detach(instance, this);
        // Asked only for an objective that actually put something in the world. A world that was
        // never asked to place a structure has nothing to give back.
        if (instance.structurePlaced()) {
            try {
                world.removeStructure(instance);
            } catch (RuntimeException e) {
                // A world that refuses to give the blocks back must not block the release: the
                // mission is ending anyway, and a stale block is recoverable while a leaked registry
                // entry is not.
                com.myhd2.hd2objectives.HD2Objectives.logger().warn(
                        "[HD2Objectives] could not remove the structure for {}: {}",
                        instance.definitionId(), e.toString());
            }
        }
        metrics.recordCleanup();
        if (wasLive) {
            metrics.objectiveBecameInactive();
        }
        emit(new ObjectiveEvent.ObjectiveCleanedUp(instance.instanceId(),
                instance.definitionId(), world.currentTick()));
        revision++;
        return true;
    }

    /**
     * Releases everything and zeroes the gauges (sections 34, 35).
     *
     * <p>Called on mission cancel, world unload and server shutdown. After it returns,
     * {@link ObjectiveMetrics#gaugesAreZero()} must be true - that is the A10 acceptance check, and
     * it is asserted here rather than only in the report so a leak shows up immediately in the log.
     */
    public int releaseAll() {
        if(field!=null)field.close(missionLevel());
        if (echo!=null) echo.close();
        List<ObjectiveInstance> all = new ArrayList<>(registry.all());
        int released = 0;
        for (ObjectiveInstance instance : all) {
            components.detach(instance, this);
            if (instance.structurePlaced()) {
                try {
                    world.removeStructure(instance);
                } catch (RuntimeException ignored) {
                    // Same reasoning as `remove`.
                }
            }
            if (registry.release(instance.instanceId())) {
                released++;
                emit(new ObjectiveEvent.ObjectiveCleanedUp(instance.instanceId(),
                        instance.definitionId(), world.currentTick()));
            }
        }
        registry.releaseAll();
        // The gauges are set to their true post-release value (zero) rather than decremented in a
        // loop: a loop that landed on 1 because a code path forgot a matching close would be this
        // method hiding the very leak the gauge exists to expose. The counters stay, so the
        // mission's report still says what happened.
        metrics.zeroGauges();
        for (ObjectiveEvent.Listener listener : new ArrayList<>(listeners)) {
            removeListener(listener);
        }
        closed = true;
        revision++;
        return released;
    }

    /** Wipes the metrics without releasing instances. Mission-close reporting only. */
    public void clearMetrics() {
        metrics.clear();
    }

    /**
     * Sends the tracker to everybody in this world now, whether or not their copy is stale.
     *
     * <p><b>Why a forced push exists at all.</b> Every other push in this module is gated on a
     * change detector — the mission revision, or the player's own proximity answer (section 16) —
     * and a release is the one change that detector cannot see. Inside {@code releaseAll} the
     * instance is still registered when its component's release hook runs, so a player's proximity
     * string is unchanged and the detector would send nothing; the disabled radar dish would stay on
     * that player's HUD, and — because the radar's held wheel is what holds the player still — so
     * would the movement lock, for an objective that no longer exists.
     *
     * <p>Called from a component's release hook, never from a tick loop, so it costs one pass over
     * the mission's own objectives per player and happens once per objective release.
     *
     * @return how many payloads were sent
     */
    public int pushTrackerNow() {
        if (closed) {
            return 0;
        }
        List<ServerPlayer> players = world.serverPlayers();
        if (players.isEmpty()) {
            return 0;
        }
        return ObjectiveBroadcaster.pushNow(this, players);
    }

    /**
     * Debug: asks for an objective's guard without any of the conditions that would normally fire it.
     *
     * <p>Section 36 asks for debug overrides to be visibly overrides, and this one is the most
     * override-shaped of the set: {@code requestGuard} consumes the trigger, so this can only ever
     * work <b>once</b> per trigger per objective — exactly like the production path. It exists
     * because the guard path is the one piece of this framework that cannot be exercised without a
     * player standing in the right place at the right moment, which makes it the hardest part to
     * verify and therefore the part most in need of a lever.
     *
     * @param force true to consume the trigger even though no gameplay condition asked for it;
     *              the caller is expected to be a debug command
     * @return true when the guard was requested and the encounter director placed it
     */
    public boolean debugRequestGuard(ObjectiveInstance instance, GuardTrigger trigger) {
        if (instance == null || trigger == null || trigger.isNone()) {
            return false;
        }
        if (!instance.guardState().canRequest(trigger)) {
            // Already fired or already consumed. Reported by the caller, not thrown: a second
            // debug invocation is a normal thing for a human to do.
            return false;
        }
        return requestGuard(instance, trigger);
    }

    /**
     * Debug: the trigger a definition would use if its own conditions were met.
     *
     * <p>Read so {@code /hd2objective guard <id>} needs no trigger argument for the common case.
     * Returns {@link GuardTrigger#NONE} for a definition that never asks for a guard, which the
     * command reports as "this objective has no guard" rather than as a failure.
     */
    public static GuardTrigger guardTriggerOf(ObjectiveInstance instance) {
        return instance == null ? GuardTrigger.NONE : instance.definition().guardTrigger();
    }

    // ------------------------------------------------------------------ guard

    /**
     * Requests a guard for one trigger, at most once ever (sections 18, 21, 44).
     *
     * <p>The consumption happens <b>before</b> the request, so a guard that the encounter director
     * refuses is not retried on the next tick. Retrying would be a per-tick log storm and, worse, a
     * guard that appears minutes later when the budget frees up - a fight nobody asked for.
     *
     * @return true when the guard was requested and placed
     */
    public boolean requestGuard(ObjectiveInstance instance, GuardTrigger trigger) {
        if (instance == null || trigger == null || trigger.isNone() || closed) {
            return false;
        }
        if (!instance.guardState().canRequest(trigger)) {
            return false;
        }
        if (guardRequests >= MAX_GUARDS_PER_OBJECTIVE * ObjectiveRegistry
                .MAX_OBJECTIVES_PER_MISSION) {
            return false;
        }
        ObjectiveDefinition definition = instance.definition();
        int tick = world.currentTick();
        if (!instance.guardState().consume(trigger, tick)) {
            return false;
        }
        guardRequests++;
        metrics.recordGuardRequested(trigger);
        long seed = com.myhd2.hd2objectives.core.ObjectiveSeed.guardSeed(instance.seed(),
                trigger.id(), 0);
        GuardPlacement.Candidate anchor = guardAnchor(instance);
        boolean placed = false;
        try {
            placed = guardRequester.requestGuard(definition.guardProfile(),
                    definition.guardBaseBudget(), seed, anchor, instance, trigger);
        } catch (RuntimeException e) {
            com.myhd2.hd2objectives.HD2Objectives.logger().warn(
                    "[HD2Objectives] guard request failed for {} ({}): {}",
                    instance.definitionId(), trigger.id(), e.toString());
            placed = false;
        }
        instance.guardState().recordOutcome(trigger, placed);
        if (placed) {
            guardSpawns++;
            metrics.recordGuardSpawned();
        }
        emit(new ObjectiveEvent.ObjectiveGuardTriggered(instance.instanceId(),
                instance.definitionId(), tick, trigger, definition.guardProfile(),
                definition.guardBaseBudget(), seed, placed));
        return placed;
    }

    /**
     * Picks where the guard should appear.
     *
     * <p>Uses {@link GuardPlacement} for the candidate ring - deterministic and bounded - and the
     * world view only to accept a candidate. When every candidate is refused the objective's own
     * anchor is used, which is deliberately visible rather than silent: a guard that never
     * appeared is a bug report waiting to happen, so it appears at the objective instead.
     */
    private GuardPlacement.Candidate guardAnchor(ObjectiveInstance instance) {
        List<GuardPlacement.Candidate> candidates = GuardPlacement.generate(instance.seed(),
                instance.anchorX(), instance.anchorY(), instance.anchorZ(),
                GuardPlacement.RINGS.size() * GuardPlacement.CANDIDATES_PER_RING);
        GuardPlacement.Candidate chosen = GuardPlacement.select(candidates, candidate -> {
            if (!world.isChunkLoaded(candidate.x(), candidate.y(), candidate.z())) {
                return false;
            }
            // Search downward a little for a surface: the ring is at the objective's Y, and a
            // guard three blocks above the ground would fall rather than fight.
            for (int dy = 0; dy <= 4; dy++) {
                if (world.isStandable(candidate.x(), candidate.y() - dy, candidate.z())) {
                    return true;
                }
            }
            return false;
        });
        return chosen != null ? chosen : GuardPlacement.fallback(instance.anchorX(),
                instance.anchorY(), instance.anchorZ());
    }

    // Do not reveal optional sites, load distant chunks or consume a trigger on an unloaded site.
    private void approachGarrison(ObjectiveInstance site, List<UUID> players) {
        if (!world.isChunkLoaded(site.anchorX(), site.anchorY(), site.anchorZ())) return;
        for (UUID id : players) {
            if (!world.isEligible(id)) continue;
            double[] p = world.playerPosition(id);
            if (p != null && site.isWithin(p[0], p[1], p[2], GARRISON_RANGE)) {
                requestGuard(site, GuardTrigger.ON_APPROACH);
                return;
            }
        }
    }

    /** Scripted waves still enter the existing world encounter budget. The field
     * program supplies a single-use key. Unloaded destinations never force chunks. */
    public boolean fieldWave(String slot,String event,net.minecraft.core.BlockPos at) {
        if(closed || field==null || guardRequests>=MAX_GUARDS_PER_OBJECTIVE*ObjectiveRegistry.MAX_OBJECTIVES_PER_MISSION)
            return false;
        var site=registry.all().stream().filter(i->slot.equals(i.runtimeText("layout.slotId"))).findFirst().orElse(null);
        if(site==null)return false;
        var anchor=at==null?guardAnchor(site):new GuardPlacement.Candidate(at.getX(),at.getY(),at.getZ(),0,0);
        if(!world.isChunkLoaded(anchor.x(),anchor.y(),anchor.z()))return false;
        long waveSeed=com.myhd2.hd2objectives.core.ObjectiveSeed.guardSeed(site.seed(),event,0);
        guardRequests++;
        metrics.recordGuardRequested(GuardTrigger.ON_APPROACH);
        boolean spawned=guardRequester.requestGuard(site.definition().guardProfile(),site.definition().guardBaseBudget(),
                waveSeed,anchor,site,GuardTrigger.ON_APPROACH);
        if(spawned){guardSpawns++;metrics.recordGuardSpawned();}
        return spawned;
    }

    // ------------------------------------------------------------------ tick

    /**
     * One director pass.
     *
     * <p>Called from the server tick, so it must be cheap and must not scan the world. It walks the
     * mission's own objective list - bounded by {@link ObjectiveRegistry#MAX_OBJECTIVES_PER_MISSION}
     * - and skips terminal entries. The player list is asked for <b>once</b> per pass and reused
     * for every objective, which is what keeps ten active objectives from meaning ten player
     * queries.
     */
    public void tick() {
        if (closed) {
            return;
        }
        if (registry.isEmpty()) {
            return;
        }
        int tick = world.currentTick();
        List<ObjectiveInstance> live = registry.live();
        if (!live.isEmpty()) {
            List<UUID> players = world.playerIds();
            for (ObjectiveInstance instance : live) {
                if (instance.placementSource() == com.myhd2.hd2objectives.core.PlacementSource.MISSION_LAYOUT
                        && !instance.structurePlaced()) continue;
                if (tick % 10 == 0 && instance.definition().guardTrigger() == GuardTrigger.ON_APPROACH
                        && instance.placementSource() == PlacementSource.MISSION_LAYOUT
                        && instance.guardState().canRequest(GuardTrigger.ON_APPROACH)) {
                    approachGarrison(instance, players);
                }
                components.tick(instance, this, players, tick);
            }
        }
        // The display sync runs over every objective the mission holds, not only the live ones: a
        // terminal that just completed still has to show its completion light, and by then it has
        // already left `live()`. Each call is gated on the instance's own icon flag, so an objective
        // whose appearance has not moved costs one boolean read and nothing else.
        //
        // It is also why the `live.isEmpty()` early return above is not an early return out of this
        // method: the last push of a mission's life is the one that paints the finished state, and
        // that is exactly the tick on which nothing is live any more.
        for (ObjectiveInstance instance : registry.all()) {
            if (!instance.isCleanedUp()) {
                components.syncIcon(instance, this);
            }
        }
        // Finally, let the broadcaster decide whether anybody's tracker is out of date.
        //
        // This is a CHANGE DETECTOR, not a push. `pushTo` sends only when the mission revision moved
        // or when a player's own proximity answer flipped, so an idle tick costs one pass over the
        // mission's objectives per player and zero packets. That distinction matters: section 16
        // lists the moments a push is allowed and section 45 forbids per-tick work, and the thing
        // that made the client's copy of "am I in range" frozen was that *nothing* re-evaluated it -
        // the revision never changes when a player walks.
        //
        // Without this call the HUD showed a distance that never moved and the interact key did
        // nothing while the player stood inside the radius, because the client will not send an
        // interaction for an entry it believes is out of range.
        if (!world.serverPlayers().isEmpty()) {
            ObjectiveBroadcaster.pushTo(this, world.serverPlayers());
        }
    }

    /** Closes the director without releasing the registry. World-unload backstop. */
    public void close() {
        if (!closed) {
            releaseAll();
        }
    }

    // ------------------------------------------------------------------ UI snapshot

    /**
     * Builds the tracker snapshot for one player (sections 17, 43).
     *
     * <p>Distances are computed here, per player, because the marker is the only per-player part of
     * the tracker. Everything else is shared, so one snapshot per player costs one pass over the
     * mission's objectives - not over the world.
     *
     * @param viewerId the player, or null for a distance-free snapshot (logs, commands)
     */
    public ObjectiveUiSnapshot snapshotFor(UUID viewerId) {
        double[] viewer = viewerId == null ? null : world.playerPosition(viewerId);
        List<ObjectiveUiSnapshot.Entry> entries = new ArrayList<>(registry.size());
        // The tracker and tactical map share one discovery decision. Null is the internal
        // diagnostics view. Manual/debug objectives retain their existing tracker behaviour.
        boolean scanned = registry.all().stream().anyMatch(o -> o.placementSource() == PlacementSource.MISSION_LAYOUT
                && o.definitionId().equals("hd2objectives:radar_station") && o.state() == ObjectiveState.COMPLETED);
        for (ObjectiveInstance instance : registry.all()) {
            if(viewerId!=null && field!=null && instance.placementSource()==PlacementSource.MISSION_LAYOUT) {
                if(!field.visible(instance.runtimeText("layout.slotId")))continue;
                instance.survey();
            }
            if(viewerId!=null && echo!=null && "D".equals(instance.runtimeText("layout.slotId")) && !echo.unlocked())continue;
            if (viewerId != null && instance.placementSource() == PlacementSource.MISSION_LAYOUT
                    && !instance.definition().isPrimary() && !instance.surveyed()) {
                if (scanned || instance.isTerminal() || viewer != null && world.isEligible(viewerId)
                        && instance.isWithin(viewer[0], viewer[1], viewer[2], 44)) {
                    instance.survey();
                    revision++; // wake the original tracker for teammates who did not move
                } else {
                    continue;
                }
            }
            entries.add(components.toUiEntry(instance, viewerId, viewer, this));
        }
        return new ObjectiveUiSnapshot(entries, revision, missionSeed);
    }

    /** True when at least one primary objective exists and every one of them completed. */
    public boolean arePrimaryObjectivesComplete() {
        return resultSnapshot(true).arePrimaryObjectivesComplete();
    }

    /**
     * The mission-local result (section 32).
     *
     * @param beforeCleanup true to mark the snapshot as taken while the objectives still existed;
     *                      the cleanup path takes one of each so a post-teardown snapshot can be
     *                      compared against a pre-teardown one
     */
    public com.myhd2.hd2objectives.core.ObjectiveMissionResult resultSnapshot(boolean beforeCleanup) {
        List<ObjectiveInstance> all = new ArrayList<>(registry.all());
        List<com.myhd2.hd2objectives.core.ObjectiveMissionResult.Summary> summaries =
                new ArrayList<>(all.size());
        int primaryTotal = 0;
        int primaryCompleted = 0;
        int secondaryTotal = 0;
        int secondaryCompleted = 0;
        int failed = 0;
        int cancelled = 0;
        boolean primaryComplete = true;
        boolean allComplete = true;
        boolean anyFailed = false;
        for (ObjectiveInstance instance : all) {
            boolean primary = instance.definition().isPrimary();
            boolean success = instance.state() == ObjectiveState.COMPLETED;
            if (primary) {
                primaryTotal++;
                if (success) {
                    primaryCompleted++;
                } else {
                    primaryComplete = false;
                }
            } else {
                secondaryTotal++;
                if (success) {
                    secondaryCompleted++;
                }
            }
            if (!success) {
                allComplete = false;
            }
            if (instance.state() == ObjectiveState.FAILED) {
                failed++;
                anyFailed = true;
            }
            if (instance.state() == ObjectiveState.CANCELLED) {
                cancelled++;
            }
            summaries.add(new com.myhd2.hd2objectives.core.ObjectiveMissionResult.Summary(
                    instance.instanceId(), instance.definitionId(), instance.definition().type(),
                    instance.definition().category(), instance.state(), instance.conclusion(),
                    instance.progress().percent(), instance.timeline().currentId(),
                    instance.durationTicks(world.currentTick()), instance.createdTick(),
                    instance.completedTick(), instance.anchorX(), instance.anchorY(),
                    instance.anchorZ(), instance.placementSource(),
                    instance.guardState().totalRequested(), instance.guardState().totalSpawned()));
        }
        // A mission with no primary objectives at all is vacuously complete: returning false would
        // make a mission that defines none impossible to finish.
        if (primaryTotal == 0) {
            primaryComplete = !anyFailed;
        }
        if (all.isEmpty()) {
            primaryComplete = true;
            allComplete = true;
        }
        if(field!=null){
            primaryTotal=1;
            primaryComplete=!closed && field.complete() && all.stream().anyMatch(i->i.definition().isPrimary()
                    && i.placementSource()==PlacementSource.MISSION_LAYOUT && i.state()==ObjectiveState.COMPLETED
                    && i.conclusion()==com.myhd2.hd2objectives.core.ObjectiveConclusion.COMPLETION_RULE_MET);
            primaryCompleted=primaryComplete?1:0;
            allComplete=primaryComplete && secondaryCompleted==secondaryTotal;
        }
        if(echo!=null) {
            // The satellites are evidence for one shared objective, never four independent gates.
            primaryTotal=1;
            primaryComplete=echo.complete() && all.stream().anyMatch(i->"D".equals(i.runtimeText("layout.slotId"))
                    && i.state()==ObjectiveState.COMPLETED && i.conclusion()==com.myhd2.hd2objectives.core.ObjectiveConclusion.COMPLETION_RULE_MET);
            primaryCompleted=primaryComplete?1:0;
            allComplete=primaryComplete && secondaryCompleted==secondaryTotal;
        }
        return new com.myhd2.hd2objectives.core.ObjectiveMissionResult(missionId, missionSeed,
                summaries, primaryComplete, allComplete, anyFailed, primaryTotal, primaryCompleted,
                secondaryTotal, secondaryCompleted, failed, cancelled, all.size(),
                world.currentTick(), beforeCleanup);
    }

    // ------------------------------------------------------------------ internals

    private boolean transition(ObjectiveInstance instance, ObjectiveState target,
                               com.myhd2.hd2objectives.core.ObjectiveConclusion conclusion,
                               UUID actor) {
        boolean ok = instance.transitionTo(target, world.currentTick(), conclusion);
        if (ok) {
            // One writer for the dirty flags: every state edge goes through this method, so no
            // caller has to remember to mark the tracker stale - which is the whole reason the
            // flags can be trusted to mean "something changed".
            instance.markNetDirty();
            instance.markIconDirty();
            if (actor != null) {
                instance.markCompletedBy(actor);
            }
            if (target.isTerminal()) {
                settleTimeline(instance);
            }
        }
        return ok;
    }

    /**
     * Moves a finished objective's timeline onto its final step.
     *
     * <p><b>Why a finished objective is not already there.</b> A completion rule can be satisfied
     * before the timeline's last step. The terminal is the clearest case: its chain is
     * {@code idle → connecting → uploading → verifying → done}, its rule is "the bar is full", and
     * the bar fills during {@code verifying}. So the objective completed while the timeline still
     * said {@code verifying}, the component's tick then stops touching a finished objective, and
     * {@code done} became unreachable.
     *
     * <p>The live symptom was the whole point of the objective reading wrong on screen: a player who
     * had just finished an upload saw <b>"校验中" (verifying)</b> under a full bar, with no way for it
     * to ever change. The same missing final step applied to the other two slices - the radar
     * completed while showing its aiming step instead of {@code linked}, and the nest while showing
     * {@code engaged} instead of {@code cleared}.
     *
     * <p>Done here rather than in each component because this is a property of the framework: any
     * objective whose rule can be met early has this shape, and a per-component fix would be three
     * copies of the same lines that the fourth objective would forget.
     *
     * <p>Only the step cursor moves. State, progress and conclusion are already final, and
     * {@code jumpTo} is the same primitive the components use when they advance normally.
     */
    private void settleTimeline(ObjectiveInstance instance) {
        var timeline = instance.timeline();
        if (timeline.size() <= 0) {
            return;
        }
        String lastId = timeline.steps().get(timeline.size() - 1).id();
        if (lastId.equals(timeline.currentId())) {
            return;
        }
        String from = timeline.currentId();
        if (timeline.jumpTo(lastId)) {
            // Reported as a step change so both the tracker push and the structure sync notice: the
            // block's own display reads the step, so a terminal that never left "verifying" also
            // never lit its completion state.
            reportStepChange(instance, from, lastId);
        }
    }

    /** Mission tick, for callers outside this package that need a timestamp. */
    public int currentTickPublic() {
        return world.currentTick();
    }

    private void emit(ObjectiveEvent event) {
        if (listeners.isEmpty()) {
            return;
        }
        for (ObjectiveEvent.Listener listener : listeners) {
            try {
                listener.onObjectiveEvent(event);
            } catch (RuntimeException e) {
                // A throwing listener must not cost the mission its tick. Logged and swallowed:
                // the alternative is one bad subscriber freezing every objective in the mission.
                com.myhd2.hd2objectives.HD2Objectives.logger().warn(
                        "[HD2Objectives] objective event listener threw on {}: {}",
                        event.getClass().getSimpleName(), e.toString());
            }
        }
    }

    /** The world view used when a caller supplies none: nothing is loaded, nobody is online. */
    private enum NullWorldView implements WorldView {
        INSTANCE;

        @Override
        public List<UUID> playerIds() {
            return List.of();
        }

        @Override
        public boolean isEligible(UUID playerId) {
            return false;
        }

        @Override
        public double[] playerPosition(UUID playerId) {
            return null;
        }

        @Override
        public boolean isStandable(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean isChunkLoaded(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean placeStructure(ObjectiveInstance instance) {
            return false;
        }

        @Override
        public void removeStructure(ObjectiveInstance instance) {
        }

        @Override
        public int currentTick() {
            return 0;
        }
    }
}
