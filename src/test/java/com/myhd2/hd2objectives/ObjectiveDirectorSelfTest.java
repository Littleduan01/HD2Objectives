package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.core.CompletionRule;
import com.myhd2.hd2objectives.core.FailureRule;
import com.myhd2.hd2objectives.core.GuardPlacement;
import com.myhd2.hd2objectives.core.GuardTrigger;
import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveConclusion;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveSeed;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.PlacementSource;
import com.myhd2.hd2objectives.core.ObjectiveEvent;
import com.myhd2.hd2objectives.server.MissionObjectiveDirector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The director itself, driven offline (work order sections 9, 18, 21, 44, 50).
 *
 * <p><b>Why this is possible at all.</b> {@link MissionObjectiveDirector} is pure JDK: it reaches the
 * world through {@link MissionObjectiveDirector.WorldView} and the enemy runtime through
 * {@link MissionObjectiveDirector.GuardRequester}, and it holds no {@code ServerLevel}, no entity and
 * no chunk. So the <i>same object the server runs</i> can be driven here with a fake world, which is
 * what makes the guard and cleanup assertions below meaningful rather than a re-implementation's.
 *
 * <p><b>What this covers that nothing else did.</b> Before this class, the director had zero direct
 * tests: the pure-JDK self-test covered the rules it calls, and the simulation covered the state
 * machine, but nothing exercised the wiring between them — when a guard actually fires, what
 * {@code ON_COMPLETE_PREPARE} does to completion, and whether cleanup really returns every gauge to
 * zero. Those are the parts a live test would otherwise have had to find.
 */
class ObjectiveDirectorSelfTest {

    // ================================================================== fixtures

    /** A world with no blocks and no players unless a test asks for them. */
    private static final class FakeWorld implements MissionObjectiveDirector.WorldView {
        final List<UUID> players = new ArrayList<>();
        final Map<UUID, double[]> positions = new HashMap<>();
        final Set<UUID> ineligible = new java.util.HashSet<>();
        final List<ObjectiveInstance> placed = new ArrayList<>();
        final List<ObjectiveInstance> removed = new ArrayList<>();
        boolean standable = true;
        boolean chunksLoaded = true;
        boolean placeSucceeds = true;
        int tick;
        int structureSyncs;

        @Override
        public List<UUID> playerIds() {
            return new ArrayList<>(players);
        }

        @Override
        public boolean isEligible(UUID playerId) {
            return players.contains(playerId) && !ineligible.contains(playerId);
        }

        @Override
        public double[] playerPosition(UUID playerId) {
            return positions.get(playerId);
        }

        @Override
        public boolean isStandable(int x, int y, int z) {
            return standable;
        }

        @Override
        public boolean isChunkLoaded(int x, int y, int z) {
            return chunksLoaded;
        }

        @Override
        public boolean placeStructure(ObjectiveInstance instance) {
            if (placeSucceeds) {
                placed.add(instance);
            }
            return placeSucceeds;
        }

        @Override
        public void removeStructure(ObjectiveInstance instance) {
            removed.add(instance);
        }

        @Override
        public void syncBlockEntities(ObjectiveInstance instance) {
            structureSyncs++;
        }

        @Override
        public int currentTick() {
            return tick;
        }
    }

    /** Records every guard request the director makes, and answers with a policy. */
    private static final class RecordingGuards implements MissionObjectiveDirector.GuardRequester {
        private final List<String> triggers = new ArrayList<>();
        private final List<Long> seeds = new ArrayList<>();
        private final List<String> profiles = new ArrayList<>();
        private final List<Integer> budgets = new ArrayList<>();
        private boolean place = true;
        private int calls;

        @Override
        public boolean requestGuard(String profile, int budget, long seed,
                                    GuardPlacement.Candidate anchor, ObjectiveInstance instance,
                                    GuardTrigger trigger) {
            calls++;
            triggers.add(trigger.id());
            seeds.add(seed);
            profiles.add(profile);
            budgets.add(budget);
            return place;
        }

        // Explicit accessors rather than direct field reads. A nested class can read another nested
        // class's private fields in Java, but these are read from *inside a nested class of the
        // nested class's sibling*, where the compiler resolves them differently - and an accessor is
        // one line and removes the question entirely.
        List<String> triggers() {
            return List.copyOf(triggers);
        }

        List<Long> seeds() {
            return List.copyOf(seeds);
        }

        List<String> profiles() {
            return List.copyOf(profiles);
        }

        List<Integer> budgets() {
            return List.copyOf(budgets);
        }

        int calls() {
            return calls;
        }

        void refuseEverything() {
            place = false;
        }
    }

    /**
     * A radar with no guard, for tests that care about the wheel rather than the fight.
     *
     * <p>`interactionRadius` (5) is the field the operator lock is taken against and is deliberately
     * larger than the terminal's 4, so a test can stand at the dish without also having to solve the
     * terminal's zero-hold step chain. `toleranceDegrees` is 0 so nothing can complete by accident
     * while a test is holding the wheel.
     */
    private static ObjectiveDefinition radar() {
        return new ObjectiveDefinition("hd2objectives:test_radar", ObjectiveType.RADAR_STATION,
                ObjectiveCategory.SECONDARY, 16.0, 5.0, null, 0, GuardTrigger.NONE, 0,
                CompletionRule.FINAL_STEP, FailureRule.NONE, 0, "objective.test_radar", "test_radar",
                Set.of("mission"), "5x5", 5.0, PlacementSource.DEBUG,
                new ObjectiveTypeConfig.RadarConfig(
                        ObjectiveTypeConfig.RadarConfig.TargetSource.MISSION_SEED,
                        0.0, 45.0, 0.0, 40, 1.5, 5.0, -20.0, 85.0, 1, 600, 20, 5.0, 80.0, false));
    }

    private static ObjectiveDefinition terminal(GuardTrigger trigger, int threshold,
                                                GuardTrigger ignoredForClarity) {
        return new ObjectiveDefinition("hd2objectives:test_terminal", ObjectiveType.TERMINAL_UPLOAD,
                ObjectiveCategory.PRIMARY, 14.0, 4.0, "hd2enemies:objective_guard", 28, trigger,
                threshold, CompletionRule.PROGRESS_FULL, FailureRule.NONE, 0, "k", "Terminal",
                Set.of(), "3x3", 3.0, PlacementSource.DEBUG,
                new ObjectiveTypeConfig.TerminalConfig(20.0, 2.0, 4.0, 14.0, 0.25, 40, threshold,
                        true, false));
    }

    private static ObjectiveDefinition nest(GuardTrigger trigger, int threshold, int required) {
        return new ObjectiveDefinition("hd2objectives:test_nest", ObjectiveType.TERMINID_NEST,
                ObjectiveCategory.PRIMARY, 24.0, 24.0, "hd2enemies:objective_guard", 32, trigger,
                threshold, CompletionRule.NODE_COUNT, FailureRule.NONE, 0, "k", "Nest", Set.of(),
                "21x21", 4.0, PlacementSource.DEBUG,
                new ObjectiveTypeConfig.NestConfig(required, List.of(
                        new ObjectiveTypeConfig.NestNodeSpec("n0", 0, 0, 0),
                        new ObjectiveTypeConfig.NestNodeSpec("n1", 8, 0, 0),
                        new ObjectiveTypeConfig.NestNodeSpec("n2", -8, 0, 0)),
                        100.0, 0.0, 10.0, true, 100.0, 0.0, threshold, 6.0,
                        ObjectiveTypeConfig.NestConfig.BORE_DEMOLITION_THRESHOLD,
                        ObjectiveTypeConfig.NestConfig.SHELL_DEMOLITION_THRESHOLD, 1.5));
    }

    private static ObjectiveDefinition timed(int timeoutTicks) {
        return new ObjectiveDefinition("hd2objectives:test_timed", ObjectiveType.TERMINAL_UPLOAD,
                ObjectiveCategory.SECONDARY, 14.0, 4.0, null, 0, GuardTrigger.NONE, 0,
                CompletionRule.PROGRESS_FULL, FailureRule.TIMEOUT, timeoutTicks, "k", "Timed",
                Set.of(), "1x1", 1.0, PlacementSource.DEBUG,
                new ObjectiveTypeConfig.TerminalConfig(20.0, 0.0, 4.0, 14.0, 0.25, 0, 0, true, false));
    }

    private record Harness(MissionObjectiveDirector director, FakeWorld world,
                           RecordingGuards guards, List<ObjectiveEvent> events) {

        static Harness of() {
            FakeWorld world = new FakeWorld();
            RecordingGuards guards = new RecordingGuards();
            List<ObjectiveEvent> events = new ArrayList<>();
            MissionObjectiveDirector director = new MissionObjectiveDirector(UUID.randomUUID(),
                    0x5EEDL, "test:mission", world, guards);
            director.addListener(events::add);
            return new Harness(director, world, guards, events);
        }

        ObjectiveInstance create(ObjectiveDefinition definition) {
            return director.create(definition, 0, 100, 0, PlacementSource.DEBUG, false);
        }

        /** Drives progress directly, the way a component would. */
        void progressTo(ObjectiveInstance instance, double value) {
            instance.progress().set(value);
            instance.invalidateProgressPush();
            director.reportProgress(instance, true);
        }

        /**
         * Presses the interact key at an objective.
         *
         * <p>Goes through the component's own action entry point, which is the same door the network
         * handler uses, so a change to how an action is dispatched shows up here rather than passing
         * silently.
         */
        void interact(ObjectiveInstance instance, UUID player, long tick) {
            director.componentFor(instance).onPlayerAction(instance, director, player,
                    com.myhd2.hd2objectives.core.ObjectiveActionType.ENGAGE, 0.0F, (int) tick);
        }

        /** The radar component's session store, for a test that holds or drops a lock directly. */
        com.myhd2.hd2objectives.server.InteractionSessions sessionsOf(ObjectiveInstance instance) {
            return ((com.myhd2.hd2objectives.server.RadarComponent) director.componentFor(instance))
                    .sessions();
        }
    }

    @Test
    void garrisonRequiresEligibleApproachToPlacedLoadedSiteAndFiresOnlyOnce() {
        var h = Harness.of();
        var site = h.director.create(nest(GuardTrigger.ON_APPROACH, 0, 3), 0, 100, 0,
                PlacementSource.MISSION_LAYOUT, true);
        UUID id = UUID.randomUUID();
        h.world.players.add(id);
        h.world.positions.put(id, new double[] {64, 100, 0});
        h.director.offer(site);
        h.director.tick();
        site.markStructurePlaced(true);
        h.world.chunksLoaded = false;
        h.world.tick = 10;
        h.director.tick();
        h.world.chunksLoaded = true;
        h.world.ineligible.add(id);
        h.world.tick = 20;
        h.director.tick();
        h.world.ineligible.clear();
        h.world.positions.put(id, new double[] {65, 100, 0});
        h.world.tick = 30;
        h.director.tick();
        assertEquals(0, h.guards.calls());
        h.world.positions.put(id, new double[] {64, 100, 0});
        h.world.tick = 40;
        h.director.tick();
        assertEquals(List.of("on_approach"), h.guards.triggers());
        assertEquals(ObjectiveState.AVAILABLE, site.state());
        h.world.positions.put(id, new double[] {1, 100, 0});
        for (int i = 0; i < 120; i++) {
            h.world.tick++;
            h.director.tick();
        }
        assertEquals(ObjectiveState.ACTIVE, site.state());
        assertEquals(1, h.guards.calls());
    }

    // ================================================================== lifecycle

    @Nested
    @DisplayName("director - creation and state")
    class Creation {

        @Test
        @DisplayName("creating places the structure, offers the objective and emits both events")
        void create() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            assertNotNull(instance);
            assertEquals(ObjectiveState.AVAILABLE, instance.state());
            assertTrue(instance.structurePlaced());
            assertEquals(1, h.world().placed.size());
            assertEquals(1, h.director().metrics().created());
            assertEquals(1, h.director().registry().size());
            assertTrue(h.events().stream()
                    .anyMatch(e -> e instanceof ObjectiveEvent.ObjectiveCreated));
            assertTrue(h.events().stream()
                    .anyMatch(e -> e instanceof ObjectiveEvent.ObjectiveAvailable));
        }

        @Test
        @DisplayName("a creation that cannot place its structure still creates a working objective")
        void structureFailureIsNotCreationFailure() {
            Harness h = Harness.of();
            h.world().placeSucceeds = false;
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            assertNotNull(instance, "the structure is a visual affordance, not the mechanic");
            assertFalse(instance.structurePlaced());
            assertEquals(ObjectiveState.AVAILABLE, instance.state());
            assertEquals(1, h.director().metrics().created());
        }

        @Test
        @DisplayName("a dormant creation is not offered until something offers it")
        void dormantCreation() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.director().create(
                    terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE), 0, 100, 0,
                    PlacementSource.DEBUG, true);
            assertNotNull(instance);
            assertEquals(ObjectiveState.DORMANT, instance.state());
            assertTrue(h.director().offer(instance));
            assertEquals(ObjectiveState.AVAILABLE, instance.state());
            assertTrue(h.director().offer(instance), "offering twice is idempotent");
        }

        @Test
        @DisplayName("the created instance carries a seed derived from the mission, not a clock")
        void deterministicSeed() {
            FakeWorld world = new FakeWorld();
            MissionObjectiveDirector first = new MissionObjectiveDirector(UUID.randomUUID(),
                    0xABCDL, "test:mission", world, MissionObjectiveDirector.NO_GUARDS);
            MissionObjectiveDirector second = new MissionObjectiveDirector(first.missionId(), 0xABCDL,
                    "test:mission", world, MissionObjectiveDirector.NO_GUARDS);
            ObjectiveDefinition definition = terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE);
            ObjectiveInstance a = first.create(definition, 0, 100, 0, PlacementSource.DEBUG, false);
            ObjectiveInstance b = second.create(definition, 0, 100, 0, PlacementSource.DEBUG, false);
            assertEquals(a.seed(), b.seed(),
                    "the same mission and the same anchor must give the same objective seed");
        }
    }

    // ================================================================== guards

    @Nested
    @DisplayName("director - guard triggering (sections 18, 21, 44)")
    class Guards {

        @Test
        @DisplayName("ON_PROGRESS_THRESHOLD fires once, at the threshold, and never again")
        void progressThresholdFiresOnce() {
            Harness h = Harness.of();
            ObjectiveDefinition definition = terminal(GuardTrigger.ON_PROGRESS_THRESHOLD, 50,
                    GuardTrigger.NONE);
            ObjectiveInstance instance = h.create(definition);
            h.director().activate(instance, null);
            assertEquals(0, h.guards().calls(), "no guard before the threshold");

            h.progressTo(instance, 49.0);
            assertEquals(0, h.guards().calls(), "49% is below a 50% threshold");

            h.progressTo(instance, 50.0);
            assertEquals(1, h.guards().calls(), "the threshold fires the guard");
            assertEquals(List.of("on_progress_threshold"), h.guards().triggers());

            // The cases section 44 names: progress moves again, the player walks away and comes
            // back, a duplicate event arrives. None of them may produce a second guard.
            h.progressTo(instance, 60.0);
            h.progressTo(instance, 55.0);
            h.progressTo(instance, 100.0);
            assertEquals(1, h.guards().calls(), "a guard trigger fires once per objective");
            assertEquals(1, instance.guardState().totalRequested());
        }

        @Test
        @DisplayName("ON_ACTIVATE fires at activation, not before")
        void onActivateFiresAtActivation() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.ON_ACTIVATE, 0,
                    GuardTrigger.NONE));
            assertEquals(0, h.guards().calls(), "not at creation");
            h.director().activate(instance, null);
            assertEquals(1, h.guards().calls());
            assertEquals(List.of("on_activate"), h.guards().triggers());
            h.progressTo(instance, 100.0);
            assertEquals(1, h.guards().calls(), "progress must not re-fire an ON_ACTIVATE guard");
        }

        @Test
        @DisplayName("ON_COMPLETE_PREPARE fires on the way into COMPLETING and does not block it")
        void onCompletePrepare() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.ON_COMPLETE_PREPARE, 0,
                    GuardTrigger.NONE));
            h.director().activate(instance, null);
            h.progressTo(instance, 100.0);
            assertEquals(1, h.guards().calls(), "the completing edge fires the guard");
            assertEquals(List.of("on_complete_prepare"), h.guards().triggers());
            assertEquals(ObjectiveState.COMPLETED, instance.state(),
                    "a completing guard must not hold the objective open: a refused guard would "
                            + "otherwise leave it stuck forever");
        }

        @Test
        @DisplayName("a guard the encounter director refuses is consumed, not retried")
        void refusedGuardIsConsumed() {
            Harness h = Harness.of();
            h.guards().refuseEverything();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.ON_ACTIVATE, 0,
                    GuardTrigger.NONE));
            h.director().activate(instance, null);
            assertEquals(1, h.guards().calls());
            assertEquals(0, instance.guardState().totalSpawned());
            assertEquals(1, instance.guardState().totalRefused());
            // The important half: no retry storm, and no guard appearing later out of nowhere.
            for (int i = 0; i < 50; i++) {
                h.progressTo(instance, i * 2.0);
            }
            assertEquals(1, h.guards().calls(), "a refused guard must not be retried");
        }

        @Test
        @DisplayName("a guard carried with NONE never fires")
        void noneNeverFires() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(instance, null);
            h.progressTo(instance, 100.0);
            assertEquals(0, h.guards().calls());
        }

        @Test
        @DisplayName("the guard request carries the definition's profile and budget")
        void requestCarriesDefinition() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.ON_ACTIVATE, 0,
                    GuardTrigger.NONE));
            h.director().activate(instance, null);
            assertEquals(List.of("hd2enemies:objective_guard"), h.guards().profiles());
            assertEquals(List.of(28), h.guards().budgets());
        }

        @Test
        @DisplayName("the guard seed is deterministic for one objective and differs between objectives")
        void guardSeedDeterminism() {
            Harness h = Harness.of();
            ObjectiveInstance first = h.create(terminal(GuardTrigger.ON_ACTIVATE, 0,
                    GuardTrigger.NONE));
            ObjectiveInstance second = h.create(nest(GuardTrigger.ON_ACTIVATE, 0, 3));
            h.director().activate(first, null);
            h.director().activate(second, null);
            assertEquals(2, h.guards().seeds().size());
            assertTrue(!h.guards().seeds().get(0).equals(h.guards().seeds().get(1)),
                    "two objectives must not ask the planner for the same encounter");
        }

        @Test
        @DisplayName("the debug guard request honours the same one-shot rule")
        void debugRequestHonoursOneShot() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.ON_ACTIVATE, 0,
                    GuardTrigger.NONE));
            assertTrue(h.director().debugRequestGuard(instance, GuardTrigger.ON_ACTIVATE));
            assertFalse(h.director().debugRequestGuard(instance, GuardTrigger.ON_ACTIVATE),
                    "the lever must not become a way to summon guards repeatedly");
            assertEquals(1, h.guards().calls());
            // A different trigger is still available on the same objective.
            assertTrue(h.director().debugRequestGuard(instance, GuardTrigger.ON_PROGRESS_THRESHOLD));
            assertEquals(2, h.guards().calls());
        }
    }

    // ================================================================== completion

    @Nested
    @DisplayName("director - completion idempotency (section 44)")
    class Completion {

        @Test
        @DisplayName("completion happens once even when the rule is reported satisfied repeatedly")
        void completeOnce() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(instance, null);
            h.progressTo(instance, 100.0);
            assertEquals(ObjectiveState.COMPLETED, instance.state());
            assertEquals(1, h.director().metrics().completed());
            for (int i = 0; i < 10; i++) {
                h.progressTo(instance, 100.0);
                h.director().checkCompletion(instance);
            }
            assertEquals(1, h.director().metrics().completed(), "completion is once per objective");
            assertEquals(1, h.events().stream()
                    .filter(e -> e instanceof ObjectiveEvent.ObjectiveCompleted).count());
        }

        @Test
        @DisplayName("two completions in the same tick still produce one")
        void sameTickDoubleComplete() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(nest(GuardTrigger.NONE, 0, 3));
            h.director().activate(instance, null);
            double[] before = {instance.progress().value()};
            // Both calls land on the same tick value, which is the section 44 case.
            h.director().checkCompletion(instance);
            instance.progress().set(instance.progress().cap());
            h.director().checkCompletion(instance);
            h.director().checkCompletion(instance);
            assertEquals(ObjectiveState.COMPLETED, instance.state());
            assertEquals(1, h.director().metrics().completed());
            assertEquals(before[0], before[0]);
        }

        @Test
        @DisplayName("an objective cannot complete before it has started")
        void noCompletionBeforeStart() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.director().create(
                    terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE), 0, 100, 0,
                    PlacementSource.DEBUG, true);
            instance.progress().set(100.0);
            assertFalse(h.director().checkCompletion(instance),
                    "a dormant objective with a full bar is not complete");
            assertEquals(ObjectiveState.DORMANT, instance.state());
        }

        @Test
        @DisplayName("a nest completes only when the required node count is reached")
        void nestNodeCount() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(nest(GuardTrigger.NONE, 0, 3));
            h.director().activate(instance, null);
            h.progressTo(instance, 1.0);
            assertEquals(ObjectiveState.ACTIVE, instance.state());
            h.progressTo(instance, 2.0);
            assertEquals(ObjectiveState.ACTIVE, instance.state());
            h.progressTo(instance, 3.0);
            assertEquals(ObjectiveState.COMPLETED, instance.state());
        }

        @Test
        @DisplayName("the timeout rule fails an objective that ran too long")
        void timeout() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(timed(200));
            h.director().activate(instance, null);
            // Two hundred ticks in one jump: the rule is "ticks in state", not "number of calls".
            instance.tickState(199);
            h.director().tick();
            assertEquals(ObjectiveState.ACTIVE, instance.state(), "one tick short is still active");
            instance.tickState(2);
            h.director().tick();
            assertEquals(ObjectiveState.FAILED, instance.state());
            assertEquals(ObjectiveConclusion.TIMEOUT, instance.conclusion());
            assertEquals(1, h.director().metrics().timeouts());
            assertEquals(1, h.director().metrics().failed());
        }
    }

    // ================================================================== proximity

    @Nested
    @DisplayName("director - approach activates (sections 20, 51 B1)")
    class ProximityActivation {

        /**
         * The regression this class exists for, in two halves that failed for different reasons.
         *
         * <p><b>Half one - the gate.</b> The terminal's "approach activates" branch was gated on a
         * flag whose only assignment lived in {@code onActivated}, which runs only once the objective
         * is already active. So the condition was "activate by proximity if it has already been
         * activated by proximity", it never held, and a terminal could only ever be started with the
         * interact key. That key shipped unbound, so the terminal sat at 0% forever.
         *
         * <p><b>Half two - the hook.</b> Removing the gate made the objective go ACTIVE, and it still
         * showed 0%: {@code onActivated} was never called by anything, so the terminal's timeline
         * never left the zero-hold {@code idle} step. The hook was declared, implemented, and dead.
         *
         * <p>Both produced the same live report - "the progress never moves" - and neither is
         * visible to a test that only checks the state machine. A test that walks a player up to a
         * terminal and watches the bar is what separates them.
         */
        @Test
        @DisplayName("activation moves the terminal's timeline off idle")
        void activationRunsTheHook() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            assertEquals("idle", instance.timeline().currentId());

            h.director().activate(instance, null);
            assertEquals(ObjectiveState.ACTIVE, instance.state());
            assertEquals("connecting", instance.timeline().currentId(),
                    "the terminal's onActivated hook is what leaves the zero-hold `idle` step. When "
                            + "the hook was not called, the timeline stayed on `idle` forever, the "
                            + "progress bar never moved, and the objective was unplayable while still "
                            + "reporting itself ACTIVE.");
        }

        @Test
        @DisplayName("a terminal becomes ACTIVE and starts uploading when a player walks up to it")
        void walkingUpStartsTheTerminal() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));

            UUID player = UUID.randomUUID();
            // Inside the activation radius (14) and inside the interaction radius (4): a player
            // standing at the console. Nothing is pressed.
            h.world().players.add(player);
            h.world().positions.put(player, new double[] {0.5, 100.0, 0.5});

            h.director().tick();
            assertEquals(ObjectiveState.ACTIVE, instance.state(),
                    "walking up to a terminal must start it - no key press involved");
            assertEquals("connecting", instance.timeline().currentId());
        }

        /**
         * The two radii answer two different questions, pinned in the direction the definitions
         * actually use.
         *
         * <p>A terminal is offered - and in this framework started - when a player comes within the
         * activation radius. The interaction radius decides who counts as an <i>operator</i>, which
         * is what moves the bar and holds the session lock. So walking past at 9.5 blocks starts the
         * terminal without uploading anything.
         *
         * <p>The first version of this test asserted the opposite and was wrong: it assumed
         * activation needed the interaction radius. The code and the radar both use the activation
         * radius, and "arriving starts it" is what section 51 B1 asks for.
         */
        @Test
        @DisplayName("past it inside the activation radius starts it; outside interaction it does not upload")
        void passingByStartsButDoesNotUpload() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));

            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, new double[] {9.5, 100.0, 0.5});

            for (int tick = 0; tick < 60; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(ObjectiveState.ACTIVE, instance.state(),
                    "inside the activation radius, so the objective is offered and started");
            assertEquals(0.0, instance.progress().value(), 1e-9,
                    "outside the interaction radius, so nobody is operating it and the bar must not "
                            + "move - this is the difference between 'near' and 'at'");
        }

        @Test
        @DisplayName("progress accumulates only while a player stands at the terminal")
        void progressNeedsAPlayerPresent() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));

            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, new double[] {0.5, 100.0, 0.5});

            // The terminal's design is "approach activates, interact uploads". Arriving brings it to
            // ACTIVE; the operator then opens a session with the interact action, which is the step
            // that proves they are standing at this console rather than walking past it. Section 51
            // B1/B2 names both halves, so the test drives both.
            for (int tick = 0; tick < 10; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(ObjectiveState.ACTIVE, instance.state());
            h.interact(instance, player, 10L);

            // IDLE and CONNECTING are zero-hold steps, so a few more ticks reach UPLOADING.
            for (int tick = 10; tick < 40; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            double standing = instance.progress().value();
            assertTrue(standing > 0.0, "an operator at the console must move the bar");
            assertEquals("uploading", instance.timeline().currentId());

            // Walk away. Section 20: leaving pauses, it does not reset.
            h.world().positions.put(player, new double[] {40.5, 100.0, 0.5});
            for (int tick = 40; tick < 100; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(standing, instance.progress().value(), 1e-9,
                    "leaving must PAUSE the upload - section 20 forbids resetting it, and a reset "
                            + "would be indistinguishable from 'the work was lost'");

            // Come back and re-open the session. It resumes from where it stopped, not from zero -
            // and the session was dropped while away, so this also proves a returning operator is
            // not refused.
            h.world().positions.put(player, new double[] {0.5, 100.0, 0.5});
            h.world().tick = 100;
            h.director().tick();
            h.interact(instance, player, 100L);
            for (int tick = 101; tick < 140; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertTrue(instance.progress().value() > standing,
                    "returning must resume from the paused value, not restart");
        }

        @Test
        @DisplayName("the guard threshold fires while a player operates the terminal")
        void guardFiresDuringUpload() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.ON_PROGRESS_THRESHOLD, 50,
                    GuardTrigger.NONE));

            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, new double[] {0.5, 100.0, 0.5});

            for (int tick = 0; tick < 10; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            h.interact(instance, player, 10L);

            for (int tick = 10; tick < 500 && h.guards().calls() == 0; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(1, h.guards().calls(),
                    "a terminal guarded at 50% must call for its guard while the upload runs");
            assertEquals(List.of("on_progress_threshold"), h.guards().triggers());
        }
        @Test
        @DisplayName("a completed objective's timeline lands on its final step, not the step it finished in")
        void completionSettlesTheTimeline() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(instance, null);

            // The terminal completes during VERIFYING: its rule is "the bar is full" and the bar
            // fills there, one step short of DONE. Before this was fixed the objective completed
            // while the timeline still read "verifying", the component's tick stopped touching it,
            // and the last step was unreachable - so the player who had just finished an upload read
            // "校验中" (verifying) under a full bar, forever.
            h.progressTo(instance, 100.0);
            assertEquals(ObjectiveState.COMPLETED, instance.state());
            assertEquals("done", instance.timeline().currentId(),
                    "a finished objective must show its final step, not the step it happened to "
                            + "finish in");
        }

        @Test
        @DisplayName("the settle does not disturb the recorded conclusion or progress")
        void completionSettleKeepsTheResult() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(instance, null);
            h.progressTo(instance, 100.0);

            assertEquals(ObjectiveConclusion.COMPLETION_RULE_MET, instance.conclusion(),
                    "moving the cursor must not rewrite why the objective ended");
            assertEquals(instance.progress().cap(), instance.progress().value(), 1e-9,
                    "and must not touch the bar");
            com.myhd2.hd2objectives.core.ObjectiveMissionResult result =
                    h.director().resultSnapshot(true);
            assertTrue(result.areAllObjectivesComplete());
        }

        @Test
        @DisplayName("completing twice does not move the cursor twice")
        void completionSettleIsIdempotent() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(instance, null);
            h.progressTo(instance, 100.0);
            assertEquals("done", instance.timeline().currentId());
            for (int i = 0; i < 5; i++) {
                h.progressTo(instance, 100.0);
                h.director().checkCompletion(instance);
            }
            assertEquals("done", instance.timeline().currentId());
            assertEquals(1, h.director().metrics().completed());
        }

        @Test
        @DisplayName("a failed objective also lands on its final step")
        void failureSettlesTheTimeline() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(timed(10));
            h.director().activate(instance, null);
            instance.tickState(11);
            h.director().tick();
            assertEquals(ObjectiveState.FAILED, instance.state());
            assertEquals(instance.timeline().size() - 1, instance.timeline().cursor(),
                    "whatever a timeout looks like on this timeline, it is not an unfinished step");
        }
    }

    // ================================================================== release

    @Nested
    @DisplayName("director - cleanup (sections 34, 50 A10)")
    class Cleanup {

        @Test
        @DisplayName("removing releases the structure, the registry entry and the component")
        void removeReleasesEverything() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(instance, null);
            assertTrue(h.director().remove(instance));
            assertEquals(1, h.world().removed.size());
            assertEquals(0, h.director().registry().size());
            assertEquals(0, h.director().components().size());
            assertTrue(h.director().registry().isFullyReleased());
            assertEquals(1, h.director().metrics().cleanupRuns());
            assertTrue(h.director().metrics().gaugesAreZero(),
                    "the only live objective was released, so every gauge must be back to zero");
        }

        @Test
        @DisplayName("removing twice releases once")
        void removeIsIdempotent() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            assertTrue(h.director().remove(instance));
            assertFalse(h.director().remove(instance));
            assertEquals(1, h.world().removed.size(), "the world must not be asked twice");
            assertEquals(1, h.director().metrics().cleanupRuns());
        }

        @Test
        @DisplayName("releaseAll empties everything and returns every gauge to zero")
        void releaseAll() {
            Harness h = Harness.of();
            for (int i = 0; i < 5; i++) {
                ObjectiveInstance instance = h.director().create(
                        terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE), i * 30, 100, 0,
                        PlacementSource.DEBUG, false);
                assertNotNull(instance);
                h.director().activate(instance, null);
            }
            assertEquals(5, h.director().registry().size());
            assertEquals(5, h.director().metrics().activeObjectives());

            int released = h.director().releaseAll();
            assertEquals(5, released);
            assertEquals(0, h.director().registry().size());
            assertEquals(0, h.director().components().size());
            assertTrue(h.director().registry().isFullyReleased());
            assertEquals(0, h.director().metrics().activeObjectives());
            assertEquals(0, h.director().metrics().activeInteractions());
            assertEquals(0, h.director().metrics().activeOperators());
            assertTrue(h.director().metrics().gaugesAreZero(), "this is the A10 assertion");
            assertTrue(h.director().isClosed());
        }

        @Test
        @DisplayName("a closed director refuses to create")
        void closedRefusesCreation() {
            Harness h = Harness.of();
            h.director().releaseAll();
            assertNull(h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE)));
            assertEquals(1, h.director().createFailures());
        }

        @Test
        @DisplayName("cancelling a finished objective changes nothing")
        void cancelIsIdempotent() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(instance, null);
            h.progressTo(instance, 100.0);
            assertEquals(ObjectiveState.COMPLETED, instance.state());
            assertFalse(h.director().cancel(instance),
                    "a completed objective cannot become cancelled");
            assertEquals(ObjectiveState.COMPLETED, instance.state());
            assertEquals(0, h.director().metrics().cancelled());
        }
    }

    // ================================================================== snapshot

    @Nested
    @DisplayName("director - the result snapshot (sections 32, 33)")
    class Result {

        @Test
        @DisplayName("a completed primary makes the mission's primaries complete")
        void primaryComplete() {
            Harness h = Harness.of();
            ObjectiveInstance primary = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(primary, null);
            h.progressTo(primary, 100.0);
            com.myhd2.hd2objectives.core.ObjectiveMissionResult result =
                    h.director().resultSnapshot(true);
            assertTrue(result.arePrimaryObjectivesComplete());
            assertTrue(result.areAllObjectivesComplete());
            assertEquals(1, result.primaryTotal());
            assertEquals(1, result.primaryCompleted());
            assertEquals(1, result.createdCount());
            assertTrue(result.incompletePrimaries().isEmpty());
        }

        @Test
        @DisplayName("an unfinished primary blocks the mission, and says which")
        void unfinishedPrimaryBlocks() {
            Harness h = Harness.of();
            ObjectiveInstance primary = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(primary, null);
            h.progressTo(primary, 40.0);
            com.myhd2.hd2objectives.core.ObjectiveMissionResult result =
                    h.director().resultSnapshot(true);
            assertFalse(result.arePrimaryObjectivesComplete());
            assertFalse(result.areAllObjectivesComplete());
            assertEquals(1, result.incompletePrimaries().size());
            assertEquals(1, result.unfinished().size());
        }

        @Test
        @DisplayName("a secondary failing does not block the mission")
        void secondaryFailureDoesNotBlock() {
            Harness h = Harness.of();
            ObjectiveInstance primary = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            h.director().activate(primary, null);
            h.progressTo(primary, 100.0);
            ObjectiveInstance secondary = h.create(timed(10));
            h.director().activate(secondary, null);
            secondary.tickState(11);
            h.director().tick();
            assertEquals(ObjectiveState.FAILED, secondary.state());

            com.myhd2.hd2objectives.core.ObjectiveMissionResult result =
                    h.director().resultSnapshot(true);
            assertTrue(result.arePrimaryObjectivesComplete(),
                    "a secondary objective must never block completion");
            assertTrue(result.hasFailures());
            assertFalse(result.areAllObjectivesComplete());
            assertEquals(1, result.failures().size());
        }

        @Test
        @DisplayName("a mission with no objectives is vacuously complete, not forever unfinished")
        void emptyMissionIsComplete() {
            Harness h = Harness.of();
            com.myhd2.hd2objectives.core.ObjectiveMissionResult result =
                    h.director().resultSnapshot(true);
            assertTrue(result.arePrimaryObjectivesComplete());
            assertTrue(result.areAllObjectivesComplete());
            assertFalse(result.hasFailures());
        }

        @Test
        @DisplayName("a debug completion is recorded as an override, not as a success")
        void debugCompletionIsMarked() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            assertTrue(h.director().debugComplete(instance, null));
            assertEquals(ObjectiveConclusion.DEBUG_COMPLETED, instance.conclusion());
            assertTrue(instance.conclusion().isDebugOverride());
            assertFalse(instance.conclusion().isSuccess(),
                    "a result produced by a command must never read as gameplay");
        }
    }

    // ================================================================== structure sync

    @Nested
    @DisplayName("director - display sync wiring (section 48)")
    class StructureSync {

        @Test
        @DisplayName("the structure is synced once at creation and again whenever the display moves")
        void syncFollowsChanges() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            int afterCreate = h.world().structureSyncs;
            assertEquals(1, afterCreate, "the freshly placed structure is painted exactly once");

            // Idle ticks must cost nothing. This is the assertion that keeps the display sync from
            // becoming a per-tick world write, which is the shape section 45 forbids - and it caught
            // exactly that: the first cut synced once in `create` and once again on the next tick,
            // because the icon flag was still set.
            for (int tick = 1; tick <= 20; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(afterCreate, h.world().structureSyncs,
                    "an objective whose display has not moved costs no world writes");

            h.director().activate(instance, null);
            h.world().tick = 21;
            h.director().tick();
            assertTrue(h.world().structureSyncs > afterCreate,
                    "a state change must reach the block entity - this is what makes the terminal's "
                            + "screen light up and the dish turn");

            h.progressTo(instance, 100.0);
            int afterComplete = h.world().structureSyncs;
            for (int tick = 22; tick <= 25; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertTrue(h.world().structureSyncs > afterComplete,
                    "a completed objective still pushes its final state, even though it is no "
                            + "longer live - the completion light is the last thing a player sees");
        }

        @Test
        @DisplayName("an objective whose structure could not be placed is never synced")
        void noSyncWithoutStructure() {
            Harness h = Harness.of();
            h.world().placeSucceeds = false;
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            assertFalse(instance.structurePlaced());
            for (int tick = 1; tick <= 10; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(0, h.world().structureSyncs,
                    "there is nothing in the world to paint, so nothing should be asked of it");
        }
    }

    // ================================================================== upload requests

    /**
     * The upload request path (section 20) - the stratagem that starts a terminal upload.
     *
     * <p><b>What this drives.</b> In HD2 the upload is not started by an interact key: the player
     * enters the "Upload Data" stratagem code while standing at the objective. That code lives in
     * HD2Weapons, which announces it on the public event bus; this module resolves which objective
     * it refers to and then goes through {@code ObjectiveActionHandler.dispatch} - the same door
     * the interact key uses. The two halves that decide anything are pure JDK
     * ({@link com.myhd2.hd2objectives.server.UploadRequests} for routing,
     * {@link com.myhd2.hd2objectives.server.ObjectiveActionGate} for the authority), so both are
     * driven here directly, on the same objects the server runs.
     *
     * <p><b>What this does not cover.</b> {@code dispatch} itself takes a {@code ServerPlayer}, so
     * the three reads it performs - the player's world key, liveness and position - cannot happen
     * here; the tests pass those values in explicitly, which is exactly what makes the second test
     * below the important one: a request that claims a position the server does not agree with must
     * still be refused. The event subscription and the action-bar message are likewise only
     * reachable with a live server and are marked PENDING in the report, not claimed here.
     */
    @Nested
    @DisplayName("upload requests - the data-upload stratagem (section 20)")
    class UploadRequestRouting {

        /**
         * The stratagem path, as far as it can run without a player object: resolve a target from
         * the mission's own objective list, then screen it through the authority's own gate.
         *
         * @return true when the request would be allowed to reach the component
         */
        private boolean requestAccepted(Harness h, UUID player) {
            double[] position = h.world().positions.get(player);
            ObjectiveInstance target = com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                    h.director().registry().all(), position[0], position[1], position[2]);
            if (target == null) {
                return false;
            }
            return screen(h, player, target)
                    == com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.NONE;
        }

        /** The authority's answer for a request made from where the server says the player is. */
        private com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection screen(
                Harness h, UUID player, ObjectiveInstance target) {
            double[] position = h.world().positions.get(player);
            return com.myhd2.hd2objectives.server.ObjectiveActionGate.screen(target, "test:mission",
                    true, false, position[0], position[1], position[2],
                    com.myhd2.hd2objectives.core.ObjectiveActionType.ENGAGE);
        }

        /** Where the harness puts an objective's anchor. */
        private double[] atAnchor() {
            return new double[] {0.5, 100.0, 0.5};
        }

        @Test
        @DisplayName("a code entered 40 blocks away resolves to nothing and changes nothing")
        void farAwayDoesNothing() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, new double[] {40.5, 100.0, 0.5});

            assertNull(com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                            h.director().registry().all(), 40.5, 100.0, 0.5),
                    "40 blocks away must resolve to no terminal at all");
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.OUT_OF_RANGE,
                    screen(h, player, instance),
                    "and if a request named this objective anyway, the authority's own radius check "
                            + "must refuse it - the request may not widen the gate");

            for (int tick = 0; tick < 60; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(0.0, instance.progress().value(), 1e-9,
                    "nothing may upload while the player is 40 blocks away");
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.NONE,
                    com.myhd2.hd2objectives.server.ObjectiveActionGate.screen(instance,
                            "test:mission", true, false, 0.5, 100.0, 0.5,
                            com.myhd2.hd2objectives.core.ObjectiveActionType.ENGAGE),
                    "the same request from the anchor passes - so the refusal above is about the "
                            + "position and nothing else");
        }

        @Test
        @DisplayName("a code entered at the terminal starts the upload by itself")
        void inRangeStartsTheUpload() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, atAnchor());

            // Walking up starts the objective (unchanged behaviour), but the bar cannot move
            // without an operator session.
            for (int tick = 0; tick < 10; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(ObjectiveState.ACTIVE, instance.state());
            assertEquals(0.0, instance.progress().value(), 1e-9,
                    "being near a terminal is not operating it");

            assertTrue(requestAccepted(h, player),
                    "a code entered at the terminal must be accepted by the routing AND by the "
                            + "authority - no interact key involved");
            // The one call dispatch makes once the gate passes. `interact` is the harness's name
            // for "the component's own action entry point", which is the same door the packet uses.
            h.interact(instance, player, 10L);

            for (int tick = 10; tick < 40; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertTrue(instance.progress().value() > 0.0,
                    "the upload must run by itself while the player stays at the terminal");
            assertEquals("uploading", instance.timeline().currentId());
        }

        @Test
        @DisplayName("walking out of range stops the upload and drops the session")
        void walkingAwayStopsIt() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, atAnchor());

            for (int tick = 0; tick < 10; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertTrue(requestAccepted(h, player), "the request starts the upload");
            h.interact(instance, player, 10L);
            for (int tick = 10; tick < 40; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            double uploading = instance.progress().value();
            assertTrue(uploading > 0.0, "the bar must have moved while the operator stood there");

            com.myhd2.hd2objectives.server.TerminalComponent component =
                    (com.myhd2.hd2objectives.server.TerminalComponent)
                            h.director().componentFor(instance);
            assertTrue(component.sessions().sessionCount() > 0,
                    "the operator holds a session while in range");

            // Walk away. Section 20: leaving PAUSES, it does not reset and it does not drain.
            h.world().positions.put(player, new double[] {20.5, 100.0, 0.5});
            for (int tick = 40; tick < 100; tick++) {
                h.world().tick = tick;
                h.director().tick();
            }
            assertEquals(uploading, instance.progress().value(), 1e-9,
                    "walking out of range must stop the upload where it was - pause, never reset");
            assertEquals(0, component.sessions().sessionCount(),
                    "the session must be pruned the moment its owner leaves the radius - this is "
                            + "what makes 'runs away, upload stops' true without a per-tick scan of "
                            + "every player");
            assertNull(com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                            h.director().registry().all(), 20.5, 100.0, 0.5),
                    "and from there the code resolves to nothing, so it cannot restart it");
        }

        @Test
        @DisplayName("the request carries no authority of its own")
        void requestCarriesNoAuthority() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(terminal(GuardTrigger.NONE, 0, GuardTrigger.NONE));
            UUID player = UUID.randomUUID();
            h.world().players.add(player);

            // (1) A claimed position. A caller may hand the router any position it likes - that is
            // what the event carries - and it will resolve a candidate. The authority re-reads the
            // server's position, so a claimed position buys nothing.
            assertSame(instance, com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                            h.director().registry().all(), 0.5, 100.0, 0.5),
                    "a claimed position at the terminal may resolve a candidate");
            h.world().positions.put(player, new double[] {40.5, 100.0, 0.5});
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.OUT_OF_RANGE,
                    screen(h, player, instance),
                    "but the authority checks where the player really is, so the candidate is "
                            + "refused and counted as an invalid action");

            // (2) Another world.
            h.world().positions.put(player, atAnchor());
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.WRONG_WORLD,
                    com.myhd2.hd2objectives.server.ObjectiveActionGate.screen(instance,
                            "minecraft:overworld", true, false, 0.5, 100.0, 0.5,
                            com.myhd2.hd2objectives.core.ObjectiveActionType.ENGAGE),
                    "a request for another world must be refused");

            // (3) Dead or spectating.
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.NOT_ALIVE,
                    com.myhd2.hd2objectives.server.ObjectiveActionGate.screen(instance,
                            "test:mission", false, false, 0.5, 100.0, 0.5,
                            com.myhd2.hd2objectives.core.ObjectiveActionType.ENGAGE),
                    "a dead player must not be able to start an upload");
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.NOT_ALIVE,
                    com.myhd2.hd2objectives.server.ObjectiveActionGate.screen(instance,
                            "test:mission", true, true, 0.5, 100.0, 0.5,
                            com.myhd2.hd2objectives.core.ObjectiveActionType.ENGAGE),
                    "nor a spectator");

            // (4) A verb that is not legal for a terminal: whatever the request asks for, only the
            //     three session verbs may reach this objective's component.
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.ILLEGAL_ACTION,
                    com.myhd2.hd2objectives.server.ObjectiveActionGate.screen(instance,
                            "test:mission", true, false, 0.5, 100.0, 0.5,
                            com.myhd2.hd2objectives.core.ObjectiveActionType.ADJUST_AZIMUTH),
                    "a radar adjustment sent to a terminal must not reach its component");

            // (5) A nest is not a terminal, even at the same coordinates.
            ObjectiveInstance nestInstance = h.create(nest(GuardTrigger.NONE, 0, 3));
            assertSame(instance, com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                            h.director().registry().all(), 0.5, 100.0, 0.5),
                    "the routing must be for terminal objectives only, even when a nest shares the "
                            + "coordinates");
            assertNotNull(nestInstance);

            // (6) A finished terminal is not a target, and the gate agrees.
            h.director().activate(instance, null);
            h.progressTo(instance, 100.0);
            assertEquals(ObjectiveState.COMPLETED, instance.state());
            assertNull(com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                            h.director().registry().all(), 0.5, 100.0, 0.5),
                    "a completed terminal must not be re-resolved");
            assertEquals(com.myhd2.hd2objectives.server.ObjectiveActionGate.Rejection.NOT_ACCEPTING,
                    screen(h, player, instance),
                    "and the authority refuses it independently");

            // (7) The lobby: a mission-less world has no objective list to resolve against.
            assertNull(com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                    List.of(), 0.5, 100.0, 0.5), "an empty mission resolves to nothing");
            assertNull(com.myhd2.hd2objectives.server.UploadRequests.resolveTarget(
                    null, 0.5, 100.0, 0.5), "and so does no mission at all");
        }
    }

    // ================================================================== notice throttle

    /**
     * The "there is no terminal in range" notice.
     *
     * <p>It is the only feedback a player gets from the request path, so it has to be reliable; it
     * is also the only thing that could turn a key-press into a chat flood, so it has to be
     * throttled. Both halves are asserted here, plus the clock rule: the window is compared on the
     * caller's tick, which is the overworld clock, because a mission world's tick counter restarts
     * at zero and a window written in one world and read in another would go silent for the rest of
     * the mission.
     */
    @Nested
    @DisplayName("upload requests - the 'no terminal' notice")
    class UploadNotice {

        @Test
        @DisplayName("the notice is per player, expires, survives a clock reset and is pruned")
        void noticeThrottled() {
            com.myhd2.hd2objectives.server.UploadRequests.clear();
            UUID a = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            int window = com.myhd2.hd2objectives.server.UploadRequests.NOTICE_WINDOW_TICKS;

            assertTrue(com.myhd2.hd2objectives.server.UploadRequests.noticeDue(a, 1000L),
                    "the first notice must be sent");
            assertFalse(com.myhd2.hd2objectives.server.UploadRequests.noticeDue(a, 1001L),
                    "a second notice inside the window must be suppressed");
            assertFalse(com.myhd2.hd2objectives.server.UploadRequests
                            .noticeDue(a, 1000L + window - 1),
                    "one tick before the window ends it is still suppressed");
            assertTrue(com.myhd2.hd2objectives.server.UploadRequests
                            .noticeDue(a, 1000L + window),
                    "the window must expire");
            assertTrue(com.myhd2.hd2objectives.server.UploadRequests.noticeDue(b, 1001L),
                    "another player has a window of their own");

            // The ONE CLOCK case: after a dimension change, or in a mission world whose tick
            // counter is behind, the tick can be smaller than the recorded one. That must not
            // silence the message.
            assertTrue(com.myhd2.hd2objectives.server.UploadRequests.noticeDue(a, 12L),
                    "a smaller tick must never extend the window (a mission clock restarts at 0)");
            assertTrue(com.myhd2.hd2objectives.server.UploadRequests.noticeDue(a, -1L),
                    "with no clock at all the notice must still be sent - losing a throttle is "
                            + "recoverable, losing the message is what a player notices");

            // Lifecycle: logout forgets, shutdown clears.
            com.myhd2.hd2objectives.server.UploadRequests.forget(a);
            assertTrue(com.myhd2.hd2objectives.server.UploadRequests.noticeDue(a, 5000L),
                    "forgetting a player must re-open their window");
            assertTrue(com.myhd2.hd2objectives.server.UploadRequests.trackedPlayers() >= 1,
                    "the table holds the players who asked");
            com.myhd2.hd2objectives.server.UploadRequests.clear();
            assertEquals(0, com.myhd2.hd2objectives.server.UploadRequests.trackedPlayers(),
                    "clear() must leave nothing behind");

            // Pruning by age: the table cannot grow with anything an outsider controls.
            com.myhd2.hd2objectives.server.UploadRequests.noticeDue(a, 100L);
            com.myhd2.hd2objectives.server.UploadRequests.noticeDue(b, 100L);
            assertEquals(2, com.myhd2.hd2objectives.server.UploadRequests.trackedPlayers());
            com.myhd2.hd2objectives.server.UploadRequests.noticeDue(a, 100L + window * 2L);
            assertEquals(1, com.myhd2.hd2objectives.server.UploadRequests.trackedPlayers(),
                    "entries older than one window must be pruned on the next call");
            com.myhd2.hd2objectives.server.UploadRequests.clear();
        }
    }

    // ================================================================== gauges

    @Nested
    @DisplayName("metrics - the operator gauge actually measures something (section 50 A10)")
    class OperatorGauge {

        /**
         * The regression this class exists for.
         *
         * <p>`ObjectiveMetrics` declared `operatorLocked()` / `operatorReleased()` and two
         * interaction counterparts, and **nothing in the module ever called any of them**. So
         * `activeOperators` was permanently 0, which made `gaugesAreZero()` — the assertion
         * `` acceptance item A10 rests on — **unfailable**. A leaked operator lock could
         * not have been detected by it, and the live acceptance run reported `activeOperators=0` as
         * evidence that nothing leaked.
         *
         * <p>So this test asserts the property that was missing rather than the number: with a lock
         * deliberately held, the gauge must **not** read zero. If the wiring is ever removed again,
         * this fails — which is the whole point, because the previous version of this assertion could
         * not fail.
         */
        @Test
        @DisplayName("a held operator lock makes the gauge non-zero; dropping it makes it zero again")
        void theGaugeIsNotVacuous() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(radar());

            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, new double[] {0.5, 100.0, 0.5});

            // A tick with nobody holding: the operator gauge must be a real zero, not a hopeful one.
            //
            // Note `gaugesAreZero()` is deliberately NOT asserted here. It is the conjunction of all
            // three gauges, and the live objective this test just created already makes
            // `activeObjectives` non-zero - so asserting it now would fail for a reason that has
            // nothing to do with the lock. The first version of this test made exactly that mistake.
            h.world().tick = 1;
            h.director().tick();
            assertEquals(0, h.director().metrics().activeOperators());

            // Take the wheel out of band. The ticket is about the lock the radar already owns, so the
            // lock is taken on the same store the component uses rather than through a second path.
            //
            // The tick must come from the director, not from a literal: `FakeWorld`'s clock starts
            // somewhere in the hundreds, and a session's expiry is measured against the tick it was
            // opened at - a literal 2 would be pruned as long expired on the very next tick and the
            // test would fail for a reason that has nothing to do with the gauge.
            com.myhd2.hd2objectives.server.InteractionSessions sessions = h.sessionsOf(instance);
            int openTick = h.director().currentTickPublic();
            assertTrue(sessions.open(player, instance.instanceId(), openTick, true),
                    "the radar's own session store grants the operator lock");

            h.world().tick = openTick + 1;
            h.director().tick();
            assertEquals(1, h.director().metrics().activeOperators(),
                    "a held lock must show up in the gauge - this is the assertion that was "
                            + "previously impossible to fail [state=" + instance.state()
                            + " sessions=" + sessions.sessionCount()
                            + " operatorCount=" + sessions.operatorCount()
                            + " gauge=" + h.director().metrics().activeOperators() + "]");

            // Drop it and confirm the gauge follows the store back down.
            assertTrue(sessions.close(player));
            h.world().tick = openTick + 2;
            h.director().tick();
            assertEquals(0, h.director().metrics().activeOperators(),
                    "releasing the lock must return the gauge to zero");

            // And now the whole-of-gauges assertion is meaningful: with the lock gone, release the
            // mission too, and every gauge must genuinely be zero. This is the A10 shape.
            h.director().releaseAll();
            assertTrue(h.director().metrics().gaugesAreZero(),
                    "after releasing the lock AND the mission, every gauge is zero - which is what "
                            + "A10 actually claims, and what could not fail before the gauge was "
                            + "wired to the session store");
        }

        /** The gauge is derived from the session store, so it cannot disagree with it. */
        @Test
        @DisplayName("the gauge and the session store never disagree")
        void theGaugeTracksTheStore() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create(radar());
            UUID player = UUID.randomUUID();
            h.world().players.add(player);
            h.world().positions.put(player, new double[] {0.5, 100.0, 0.5});

            assertEquals(h.sessionsOf(instance).operatorCount(),
                    h.director().metrics().activeOperators(),
                    "both start empty");

            int t = h.director().currentTickPublic();
            h.sessionsOf(instance).open(player, instance.instanceId(), t, true);
            h.world().tick = t + 1;
            h.director().tick();
            assertEquals(h.sessionsOf(instance).operatorCount(),
                    h.director().metrics().activeOperators(),
                    "the gauge is a read of the store, not a parallel count");

            h.sessionsOf(instance).close(player);
            h.world().tick = t + 2;
            h.director().tick();
            assertEquals(h.sessionsOf(instance).operatorCount(),
                    h.director().metrics().activeOperators());
        }
    }
}
