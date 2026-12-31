package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One live objective: a definition plus everything that has happened to it
 *.
 *
 * <p><b>What is stored.</b> Section 7 requires the instance to persist only "UUID / ResourceLocation
 * / BlockPos / Vec3 / primitive / immutable id", and to hold no long-lived strong reference to a
 * {@code ServerPlayer}, {@code ServerLevel}, {@code Entity} or {@code Chunk}. That is why the
 * world is a {@link String} here rather than a {@code ResourceKey}: the runtime instance is a pure
 * JDK object, so the entire state machine can be simulated 10,000 times offline (section 40) with
 * no Minecraft on the classpath. A {@code ResourceKey<Level>} would drag the game into the
 * simulation and into every unit test.
 *
 * <p><b>Where the type-specific state lives.</b> In {@link #runtime()}, a string-keyed map of
 * primitives, written by whichever component owns the objective. The map is bounded by
 * construction — {@link #MAX_RUNTIME_ENTRIES} — because an unbounded map keyed by something a
 * client influences is an unbounded allocation (section 4.2), and because a leak here would only
 * show up after a long mission.
 *
 * <p><b>Progress is not a raw field.</b> It goes through {@link ProgressAccumulator}, so the
 * "never negative, never above the cap" invariant is enforced once rather than at each of the
 * several places that can move it.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveInstance {

    /**
     * Ceiling on runtime-state keys per instance.
     *
     * <p>32 is comfortably above what the three slices use (the radar's six values, the nest's
     * destroyed-node set, the terminal's counter) and low enough that a bug which writes a
     * per-node or per-player key cannot grow without limit for the length of a raid.
     */
    public static final int MAX_RUNTIME_ENTRIES = 32;

    private final UUID instanceId;
    private final ObjectiveDefinition definition;
    private final UUID missionId;
    private final String worldKey;
    private final int anchorX;
    private final int anchorY;
    private final int anchorZ;
    private final PlacementSource placementSource;
    private final long seed;
    private final long serial;

    private final StepTimeline timeline;
    private final ProgressAccumulator progress;
    private final GuardTriggerState guardState = new GuardTriggerState();
    private final Map<String, Double> runtime = new LinkedHashMap<>();
    private final Map<String, String> runtimeText = new LinkedHashMap<>();

    private ObjectiveState state = ObjectiveState.DORMANT;
    private ObjectiveConclusion conclusion = ObjectiveConclusion.NONE;
    private int createdTick;
    private int availableTick = -1;
    private int activatedTick = -1;
    private int completedTick = -1;
    private int lastTouchedTick;
    private UUID activatedBy;
    private UUID completedBy;
    private boolean structurePlaced;
    private boolean cleanedUp;
    private int lastSentPercent = -1;
    private int ticksInState;

    /**
     * True when something happened to this objective since the flag was last cleared.
     *
     * <p>This is the "dirty state" half of section 45's "event driven + dirty-state sync": the
     * director sets it whenever a transition, a progress change or a step change happens, and the
     * broadcast pass reads it once per tick. That keeps the network push tied to a real change
     * instead of to a timer, and it means no component has to remember to tell the client anything.
     *
     * <p>{@code netDirty} gates the tracker payload; {@code iconDirty} gates the block entity's
     * display fields. Both start true so a newly created objective is sent once without its creator
     * having to remember to ask.
     */
    private boolean netDirty = true;

    private boolean iconDirty = true;

    /**
     * @param timeline the definition's step chain, already built; owned by this instance
     * @param progress the accumulator, its cap already set from the definition
     */
    public ObjectiveInstance(UUID instanceId, ObjectiveDefinition definition, UUID missionId,
                             String worldKey, int anchorX, int anchorY, int anchorZ,
                             PlacementSource placementSource, long seed, long serial,
                             StepTimeline timeline, ProgressAccumulator progress) {
        if (instanceId == null) {
            throw new IllegalArgumentException("an objective instance needs an id");
        }
        if (definition == null) {
            throw new IllegalArgumentException("an objective instance needs a definition");
        }
        if (timeline == null || progress == null) {
            throw new IllegalArgumentException("an objective instance needs its timeline and "
                    + "progress accumulator");
        }
        this.instanceId = instanceId;
        this.definition = definition;
        this.missionId = missionId;
        this.worldKey = worldKey == null ? "" : worldKey;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.placementSource = placementSource == null ? PlacementSource.MANUAL : placementSource;
        this.seed = seed;
        this.serial = serial;
        this.timeline = timeline;
        this.progress = progress;
    }

    // ------------------------------------------------------------------ identity

    public UUID instanceId() {
        return instanceId;
    }

    public ObjectiveDefinition definition() {
        return definition;
    }

    public String definitionId() {
        return definition.id();
    }

    public UUID missionId() {
        return missionId;
    }

    public String worldKey() {
        return worldKey;
    }

    public PlacementSource placementSource() {
        return placementSource;
    }

    public long seed() {
        return seed;
    }

    public long serial() {
        return serial;
    }

    public int anchorX() {
        return anchorX;
    }

    public int anchorY() {
        return anchorY;
    }

    public int anchorZ() {
        return anchorZ;
    }

    /** Anchor as an {@code "x y z"} string, for logs and command output. */
    public String anchorDescribe() {
        return anchorX + " " + anchorY + " " + anchorZ;
    }

    /** Squared distance from this objective's anchor to a position. Used by range checks. */
    public double distanceSquaredTo(double x, double y, double z) {
        double dx = anchorX - x;
        double dy = anchorY - y;
        double dz = anchorZ - z;
        return dx * dx + dy * dy + dz * dz;
    }

    /** True when a position is inside {@code radius} (squared compare, so no {@code sqrt}). */
    public boolean isWithin(double x, double y, double z, double radius) {
        return radius > 0.0 && distanceSquaredTo(x, y, z) <= radius * radius;
    }

    public StepTimeline timeline() {
        return timeline;
    }

    public ProgressAccumulator progress() {
        return progress;
    }

    public GuardTriggerState guardState() {
        return guardState;
    }

    private boolean surveyed;
    public boolean surveyed() { return surveyed; }
    public void survey() { surveyed = true; }

    /** Short id for logs and HUD lines; the full UUID is never useful to a human. */
    public String shortId() {
        return instanceId.toString().substring(0, 8);
    }

    // ------------------------------------------------------------------ state

    public ObjectiveState state() {
        return state;
    }

    public ObjectiveConclusion conclusion() {
        return conclusion;
    }

    public boolean isLive() {
        return state.isLive();
    }

    public boolean isTerminal() {
        return state.isTerminal();
    }

    /** True once the instance has been released; it must not be ticked again. */
    public boolean isCleanedUp() {
        return cleanedUp;
    }

    public int createdTick() {
        return createdTick;
    }

    public int availableTick() {
        return availableTick;
    }

    public int activatedTick() {
        return activatedTick;
    }

    public int completedTick() {
        return completedTick;
    }

    public int lastTouchedTick() {
        return lastTouchedTick;
    }

    public int ticksInState() {
        return ticksInState;
    }

    public UUID activatedBy() {
        return activatedBy;
    }

    public UUID completedBy() {
        return completedBy;
    }

    public boolean structurePlaced() {
        return structurePlaced;
    }

    public void markStructurePlaced(boolean placed) {
        this.structurePlaced = placed;
    }

    /** Ticks between activation and completion, or between activation and now while live. */
    public int durationTicks(int nowTick) {
        if (activatedTick < 0) {
            return 0;
        }
        int end = completedTick >= 0 ? completedTick : nowTick;
        return Math.max(0, end - activatedTick);
    }

    // ------------------------------------------------------------------ transitions

    /**
     * Attempts a state transition.
     *
     * <p>The one place that asks {@link ObjectiveState#canTransitionTo}. Returns false for an
     * illegal move and changes nothing — including no counter, so a rejected duplicate cannot
     * inflate the metrics either.
     *
     * @param tick    mission tick
     * @param outcome the conclusion to record; used only when entering a terminal state
     */
    public boolean transitionTo(ObjectiveState target, int tick, ObjectiveConclusion outcome) {
        if (target == null || !state.canTransitionTo(target)) {
            return false;
        }
        state = target;
        ticksInState = 0;
        lastTouchedTick = tick;
        switch (target) {
            case AVAILABLE -> availableTick = tick;
            case ACTIVE -> {
                if (activatedTick < 0) {
                    activatedTick = tick;
                    createdTick = createdTick == 0 ? tick : createdTick;
                }
            }
            case COMPLETED -> {
                completedTick = tick;
                conclusion = outcome == null ? ObjectiveConclusion.COMPLETION_RULE_MET : outcome;
            }
            case FAILED -> {
                completedTick = tick;
                conclusion = outcome == null ? ObjectiveConclusion.DEBUG_FAILED : outcome;
            }
            case CANCELLED -> {
                completedTick = tick;
                conclusion = outcome == null ? ObjectiveConclusion.MISSION_CANCELLED : outcome;
            }
            case CLEANUP -> cleanedUp = true;
            default -> {
                // DORMANT: nothing to record.
            }
        }
        return true;
    }

    /** Records the mission tick this instance was created at. Only the registry calls this. */
    public void markCreated(int tick) {
        this.createdTick = tick;
        this.lastTouchedTick = tick;
    }

    /** Records who activated it. Separate from the transition so a system activation is legal. */
    public void markActivatedBy(UUID player) {
        this.activatedBy = player;
    }

    public void markCompletedBy(UUID player) {
        this.completedBy = player;
    }

    /**
     * Advances the per-state tick counter.
     *
     * <p>Counted rather than derived from a start tick so that a state entered twice (a re-armed
     * objective) starts from zero again, and so the timeout rule cannot fire early after a
     * rewind.
     */
    public void tickState(int dtTicks) {
        ticksInState += dtTicks;
        lastTouchedTick += dtTicks;
    }

    /** True when {@code timeoutTicks} has elapsed since activation. */
    public boolean timeoutExceeded() {
        return definition.hasTimeout() && activatedTick >= 0
                && ticksInState >= definition.timeoutTicks();
    }

    // ------------------------------------------------------------------ runtime state

    /**
     * Writes a primitive.
     *
     * @throws IllegalStateException when the map is full, rather than silently dropping the write:
     *         a component whose keys are not bounded is a bug, and a silent drop would turn it
     *         into a wrong answer instead of a loud one.
     */
    public void putRuntime(String key, double value) {
        if (key == null) {
            return;
        }
        if (!runtime.containsKey(key) && runtime.size() >= MAX_RUNTIME_ENTRIES) {
            throw new IllegalStateException("objective " + shortId() + " runtime state is full ("
                    + MAX_RUNTIME_ENTRIES + " entries); a component is writing unbounded keys");
        }
        runtime.put(key, value);
    }

    public double runtime(String key, double fallback) {
        Double v = key == null ? null : runtime.get(key);
        return v == null ? fallback : v;
    }

    public boolean hasRuntime(String key) {
        return key != null && runtime.containsKey(key);
    }

    public int runtimeInt(String key, int fallback) {
        return (int) Math.round(runtime(key, fallback));
    }

    /** Text runtime state, used for id sets (destroyed node ids) and enum names. */
    public void putRuntimeText(String key, String value) {
        if (key == null || value == null) {
            return;
        }
        if (!runtimeText.containsKey(key) && runtimeText.size() >= MAX_RUNTIME_ENTRIES) {
            throw new IllegalStateException("objective " + shortId() + " text runtime state is "
                    + "full (" + MAX_RUNTIME_ENTRIES + " entries)");
        }
        runtimeText.put(key, value);
    }

    public String runtimeText(String key) {
        return key == null ? null : runtimeText.get(key);
    }

    /** Read-only view for the debug command. */
    public Map<String, Double> runtimeView() {
        return Collections.unmodifiableMap(runtime);
    }

    public Map<String, String> runtimeTextView() {
        return Collections.unmodifiableMap(runtimeText);
    }

    /** Number of runtime keys in use, for the leak assertion in the self-test. */
    public int runtimeEntries() {
        return runtime.size() + runtimeText.size();
    }

    // ------------------------------------------------------------------ HUD push throttling

    /**
     * True when the integer percentage differs from the last one pushed to clients.
     *
     * <p>Section 16: the server pushes on state change, meaningful progress change, or
     * interaction open/close — not per tick. A terminal uploading for 400 ticks at 1%/4 ticks
     * would otherwise push 400 packets per player; this reduces it to a hundred.
     */
    public boolean shouldPushProgress() {
        return progress.percent() != lastSentPercent;
    }

    public void markProgressPushed() {
        lastSentPercent = progress.percent();
    }

    public int lastSentPercent() {
        return lastSentPercent;
    }

    /** Marks progress dirty so the next tick pushes regardless of the percentage. */
    public void invalidateProgressPush() {
        lastSentPercent = -1;
    }

    // ------------------------------------------------------------------ change flags

    public boolean isNetDirty() {
        return netDirty;
    }

    public void markNetDirty() {
        this.netDirty = true;
    }

    public void clearNetDirty() {
        this.netDirty = false;
    }

    public boolean isIconDirty() {
        return iconDirty;
    }

    public void markIconDirty() {
        this.iconDirty = true;
    }

    public void clearIconDirty() {
        this.iconDirty = false;
    }

    // ------------------------------------------------------------------ cleanup

    /**
     * Releases everything this instance owns, in one place (section 34).
     *
     * <p>Section 34 lists what cleanup must remove: the runtime instance, interaction sessions,
     * the operator lock, the world marker, temporary blocks and entities, network subscribers,
     * guard trigger state and timers. The parts that live outside this object are released by the
     * director, which owns them; everything this object owns — the state map, the guard state, the
     * timeline cursor — is dropped here, and `cleanedUp` latches so a second call is a no-op.
     *
     * <p>The latched flag is what makes "cancel is idempotent" (section 39) true at this level: a
     * world unload racing a mission cancel produces one cleanup, not two.
     */
    public void release() {
        runtime.clear();
        runtimeText.clear();
        guardState.clear();
        timeline.reset();
        cleanedUp = true;
    }

    /** Snapshot of the runtime keys, for the self-test's leak assertion. */
    public List<String> runtimeKeys() {
        List<String> keys = new ArrayList<>(runtime.keySet());
        keys.addAll(runtimeText.keySet());
        return keys;
    }

    @Override
    public String toString() {
        return "Objective[" + shortId() + ' ' + definition.id() + ' ' + state + ' '
                + progress.describe() + " step=" + timeline.currentId() + ']';
    }
}
