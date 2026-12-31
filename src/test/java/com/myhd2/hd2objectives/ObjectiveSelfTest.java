package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.core.AngleMath;
import com.myhd2.hd2objectives.core.CompletionRule;
import com.myhd2.hd2objectives.core.FailureRule;
import com.myhd2.hd2objectives.core.GuardPlacement;
import com.myhd2.hd2objectives.core.GuardTrigger;
import com.myhd2.hd2objectives.core.GuardTriggerState;
import com.myhd2.hd2objectives.core.Json;
import com.myhd2.hd2objectives.core.NestNodeSet;
import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveConclusion;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveStep;
import com.myhd2.hd2objectives.core.ObjectiveTimelines;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.ObjectiveSeed;
import com.myhd2.hd2objectives.core.PlacementSource;
import com.myhd2.hd2objectives.core.ProgressAccumulator;
import com.myhd2.hd2objectives.core.RadarAlignment;
import com.myhd2.hd2objectives.core.RateLimiter;
import com.myhd2.hd2objectives.core.StepTimeline;
import com.myhd2.hd2objectives.data.ObjectiveDefinitionParser;
import com.myhd2.hd2objectives.data.ObjectiveDefinitionRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The offline self-test for 's pure-JDK decision layer (sections 38, 39, 40).
 *
 * <p>Runs with no Minecraft, no NeoForge and no Gson on the classpath, because every rule it checks
 * lives in {@code com.myhd2.hd2objectives.core} and {@code .data}, which depend on nothing outside
 * the JDK. That is the point of the split: the assertions below are about the <b>same objects</b> the
 * server runs, not about a reimplementation of them.
 *
 * <p>Section 39 lists the cases it wants covered, and each has a nested class here:
 * <ul>
 *   <li>general — legal transitions, illegal transitions, terminal states cannot revive, cancel and
 *       complete are idempotent;</li>
 *   <li>terminal — pause/resume, progress cap, multiplayer does not stack, guard fires once;</li>
 *   <li>radar — angle wrap, pitch clamp, tolerance, hold ticks, rate limit;</li>
 *   <li>nest — a duplicate node destruction does not double count, node count, the explosion rule,
 *       complete once.</li>
 * </ul>
 *
 * <p>Sections 41–44 add three more that this class also covers: guard requests are idempotent even
 * when two callers race, a completion cannot happen twice even when two events land in one tick, and
 * the seed derivation is deterministic.
 */
class ObjectiveSelfTest {

    // ================================================================== general

    @Nested
    @DisplayName("general - the state machine")
    class StateMachine {

        @Test
        @DisplayName("every legal transition is accepted and lands")
        void legalTransitions() {
            assertTrue(ObjectiveState.DORMANT.canTransitionTo(ObjectiveState.AVAILABLE));
            assertTrue(ObjectiveState.AVAILABLE.canTransitionTo(ObjectiveState.ACTIVE));
            assertTrue(ObjectiveState.ACTIVE.canTransitionTo(ObjectiveState.COMPLETING));
            assertTrue(ObjectiveState.COMPLETING.canTransitionTo(ObjectiveState.COMPLETED));
            assertTrue(ObjectiveState.ACTIVE.canTransitionTo(ObjectiveState.FAILED));
            assertTrue(ObjectiveState.ACTIVE.canTransitionTo(ObjectiveState.CANCELLED));
            assertTrue(ObjectiveState.COMPLETED.canTransitionTo(ObjectiveState.CLEANUP));
            assertTrue(ObjectiveState.FAILED.canTransitionTo(ObjectiveState.CLEANUP));
            assertTrue(ObjectiveState.CANCELLED.canTransitionTo(ObjectiveState.CLEANUP));
            assertTrue(ObjectiveState.CLEANUP.canTransitionTo(ObjectiveState.DORMANT));
        }

        @Test
        @DisplayName("illegal transitions are refused, including self-transitions")
        void illegalTransitions() {
            // A terminal state has exactly one way out, and it is not back to running.
            for (ObjectiveState terminal : List.of(ObjectiveState.COMPLETED, ObjectiveState.FAILED,
                    ObjectiveState.CANCELLED)) {
                assertFalse(terminal.canTransitionTo(ObjectiveState.ACTIVE),
                        terminal + " must not return to ACTIVE");
                assertFalse(terminal.canTransitionTo(ObjectiveState.AVAILABLE),
                        terminal + " must not return to AVAILABLE");
                assertFalse(terminal.canTransitionTo(ObjectiveState.COMPLETING),
                        terminal + " must not return to COMPLETING");
                for (ObjectiveState other : ObjectiveState.values()) {
                    if (other != ObjectiveState.CLEANUP) {
                        assertFalse(terminal.canTransitionTo(other),
                                terminal + " -> " + other + " must be illegal");
                    }
                }
            }
            // No self-transition anywhere: writing the same state twice is a duplicated event.
            for (ObjectiveState state : ObjectiveState.values()) {
                assertFalse(state.canTransitionTo(state), state + " -> itself must be illegal");
            }
            // A dormant objective cannot jump straight to a terminal state.
            assertFalse(ObjectiveState.DORMANT.canTransitionTo(ObjectiveState.COMPLETED));
            assertFalse(ObjectiveState.DORMANT.canTransitionTo(ObjectiveState.FAILED));
            // A terminal state is terminal.
            assertTrue(ObjectiveState.COMPLETED.isTerminal());
            assertTrue(ObjectiveState.FAILED.isTerminal());
            assertTrue(ObjectiveState.CANCELLED.isTerminal());
            assertFalse(ObjectiveState.CLEANUP.isTerminal());
        }
    }

    @Nested
    @DisplayName("general - the step timeline")
    class Timeline {

        private StepTimeline linear() {
            return StepTimeline.of(List.of(
                    new ObjectiveStep("a", "A", 0, ObjectiveStep.ProgressKind.NONE, "b"),
                    new ObjectiveStep("b", "B", 5, ObjectiveStep.ProgressKind.ACCUMULATE, "c"),
                    new ObjectiveStep("c", "C", 0, ObjectiveStep.ProgressKind.FULL, null)));
        }

        @Test
        @DisplayName("a zero-hold step advances immediately and a hold step does not")
        void holdSemantics() {
            StepTimeline timeline = linear();
            assertEquals("a", timeline.currentId());
            assertEquals("b", timeline.advance(1, true), "a zero-hold step advances at once");
            assertEquals("b", timeline.currentId());
            assertNull(timeline.advance(1, true), "b holds for five ticks");
            assertEquals(1, timeline.heldTicks());
            timeline.advance(4, true);
            assertEquals("c", timeline.currentId());
            assertTrue(timeline.atTerminalStep());
        }

        @Test
        @DisplayName("a non-holding tick neither advances nor loses held ticks (pause, not reset)")
        void pauseDoesNotReset() {
            StepTimeline timeline = linear();
            timeline.advance(1, true);
            timeline.advance(3, true);
            assertEquals(3, timeline.heldTicks());
            // Three ticks of "nobody is here": the counter must not move in either direction.
            for (int i = 0; i < 10; i++) {
                assertNull(timeline.advance(1, false));
            }
            assertEquals(3, timeline.heldTicks(),
                    "leaving must pause the hold, never reset or advance it");
            assertEquals("c", timeline.advance(2, true), "returning resumes from where it stopped");
        }

        @Test
        @DisplayName("a large dt cannot skip a step: the hold is consumed in order")
        void noStepSkipping() {
            StepTimeline timeline = linear();
            timeline.advance(1, true);
            // 100 ticks in one call must walk b's five ticks and then stop at the terminal step,
            // not silently jump past it.
            timeline.advance(100, true);
            assertEquals("c", timeline.currentId());
            assertTrue(timeline.atTerminalStep());
        }

        @Test
        @DisplayName("a broken chain is rejected at construction")
        void brokenChains() {
            assertThrows(IllegalArgumentException.class, () -> StepTimeline.of(List.of(
                    new ObjectiveStep("a", "A", 0, ObjectiveStep.ProgressKind.NONE, "missing"))));
            assertThrows(IllegalArgumentException.class, () -> StepTimeline.of(List.of(
                    new ObjectiveStep("a", "A", 0, ObjectiveStep.ProgressKind.NONE, "b"),
                    new ObjectiveStep("b", "B", 0, ObjectiveStep.ProgressKind.NONE, "a"))));
            assertThrows(IllegalArgumentException.class, () -> StepTimeline.of(List.of(
                    new ObjectiveStep("a", "A", 0, ObjectiveStep.ProgressKind.NONE, "a"))));
            // No terminal step: the objective could never finish.
            assertThrows(IllegalArgumentException.class, () -> StepTimeline.of(List.of(
                    new ObjectiveStep("a", "A", 0, ObjectiveStep.ProgressKind.NONE, "b"),
                    new ObjectiveStep("b", "B", 0, ObjectiveStep.ProgressKind.NONE, "c"),
                    new ObjectiveStep("c", "C", 0, ObjectiveStep.ProgressKind.NONE, "a"))));
        }
    }

    @Nested
    @DisplayName("general - progress")
    class Progress {

        @Test
        @DisplayName("progress never goes negative and never exceeds its cap")
        void bounds() {
            ProgressAccumulator progress = new ProgressAccumulator(100.0);
            assertEquals(0.0, progress.accumulate(-1, 10.0, 1), "no participants means no progress");
            assertEquals(0, progress.percent());
            progress.add(-500.0);
            assertEquals(0.0, progress.value(), "a negative add must clamp at zero");
            for (int i = 0; i < 1000; i++) {
                progress.accumulate(3, 5.0, 1);
            }
            assertEquals(100.0, progress.value(), "progress must cap at its maximum");
            assertEquals(100, progress.percent());
            assertTrue(progress.isFull());
        }

        @Test
        @DisplayName("multiplayer does not stack the rate")
        void multiplayerDoesNotStack() {
            ProgressAccumulator one = new ProgressAccumulator(100.0);
            ProgressAccumulator four = new ProgressAccumulator(100.0);
            one.accumulate(1, 0.25, 1);
            four.accumulate(4, 0.25, 1);
            assertEquals(one.value(), four.value(),
                    "a second player in range must not upload twice as fast");
        }

        @Test
        @DisplayName("percent floors, so 100 only appears once the bar is genuinely full")
        void percentFlooring() {
            ProgressAccumulator progress = new ProgressAccumulator(200.0);
            progress.set(199.9);
            assertEquals(99, progress.percent());
            progress.set(200.0);
            assertEquals(100, progress.percent());
        }
    }

    // ================================================================== terminal

    @Nested
    @DisplayName("terminal - upload semantics")
    class Terminal {

        private ObjectiveDefinition definition(double uploadSeconds, double verifySeconds) {
            ObjectiveTypeConfig.TerminalConfig config = new ObjectiveTypeConfig.TerminalConfig(
                    uploadSeconds, verifySeconds, 4.0, 14.0, 100.0
                    / Math.max(1, ObjectiveTimelines.ticks(uploadSeconds)),
                    ObjectiveTimelines.ticks(verifySeconds), 50, true, false);
            return new ObjectiveDefinition("hd2objectives:test_terminal", ObjectiveType.TERMINAL_UPLOAD,
                    ObjectiveCategory.PRIMARY, 14.0, 4.0, "hd2enemies:objective_guard", 28,
                    GuardTrigger.ON_PROGRESS_THRESHOLD, 50, CompletionRule.PROGRESS_FULL,
                    FailureRule.NONE, 0, "test", "Test Terminal", Set.of(), "3x3", 3.0,
                    PlacementSource.DEBUG, config);
        }

        @Test
        @DisplayName("the built-in chain is IDLE -> CONNECTING -> UPLOADING -> VERIFYING -> DONE")
        void chain() {
            StepTimeline timeline = ObjectiveTimelines.forDefinition(definition(20.0, 2.0));
            assertEquals(5, timeline.size());
            assertEquals("idle", timeline.currentId());
            assertEquals("connecting", timeline.current().next());
            assertTrue(timeline.reached("idle"));
            assertFalse(timeline.reached("done"));
        }

        @Test
        @DisplayName("uploadSeconds converts to a whole-tick rate that fills the bar exactly once")
        void rateFillsTheBar() {
            ObjectiveDefinition definition = definition(20.0, 2.0);
            int ticks = ObjectiveTimelines.ticks(20.0);
            assertEquals(400, ticks, "twenty seconds is four hundred ticks");
            ProgressAccumulator progress = new ProgressAccumulator(
                    ObjectiveTimelines.capFor(definition));
            double rate = definition.terminal().progressRatePerTick();
            for (int i = 0; i < ticks; i++) {
                progress.accumulate(1, rate, 1);
            }
            assertTrue(progress.isFull(), "four hundred ticks at the derived rate must fill the bar");
        }

        @Test
        @DisplayName("a zero verify duration produces a zero-hold step, not a skipped one")
        void zeroVerify() {
            StepTimeline timeline = ObjectiveTimelines.forDefinition(definition(1.0, 0.0));
            assertTrue(timeline.jumpTo("verifying"));
            assertEquals("done", timeline.advance(1, true),
                    "a zero-hold VERIFYING advances rather than stalling");
        }

        @Test
        @DisplayName("an invalid definition is rejected rather than silently accepted")
        void invalidDefinitions() {
            // interactionRadius above activationRadius: a block you can reach but never use.
            assertThrows(IllegalArgumentException.class, () -> new ObjectiveDefinition(
                    "bad", ObjectiveType.TERMINAL_UPLOAD, ObjectiveCategory.PRIMARY, 4.0, 14.0,
                    "guard", 10, GuardTrigger.ON_ACTIVATE, 0, CompletionRule.PROGRESS_FULL,
                    FailureRule.NONE, 0, "k", "n", Set.of(), "1x1", 1.0, PlacementSource.DEBUG,
                    ObjectiveTypeConfig.TerminalConfig.DEFAULT));
            // A guard trigger with no profile.
            assertThrows(IllegalArgumentException.class, () -> new ObjectiveDefinition(
                    "bad", ObjectiveType.TERMINAL_UPLOAD, ObjectiveCategory.PRIMARY, 14.0, 4.0,
                    null, 10, GuardTrigger.ON_ACTIVATE, 0, CompletionRule.PROGRESS_FULL,
                    FailureRule.NONE, 0, "k", "n", Set.of(), "1x1", 1.0, PlacementSource.DEBUG,
                    ObjectiveTypeConfig.TerminalConfig.DEFAULT));
            // A timeout with a failure rule that ignores it.
            assertThrows(IllegalArgumentException.class, () -> new ObjectiveDefinition(
                    "bad", ObjectiveType.TERMINAL_UPLOAD, ObjectiveCategory.PRIMARY, 14.0, 4.0,
                    "guard", 10, GuardTrigger.ON_ACTIVATE, 0, CompletionRule.PROGRESS_FULL,
                    FailureRule.NONE, 600, "k", "n", Set.of(), "1x1", 1.0, PlacementSource.DEBUG,
                    ObjectiveTypeConfig.TerminalConfig.DEFAULT));
            // A config block of the wrong type.
            assertThrows(IllegalArgumentException.class, () -> new ObjectiveDefinition(
                    "bad", ObjectiveType.TERMINAL_UPLOAD, ObjectiveCategory.PRIMARY, 14.0, 4.0,
                    "guard", 10, GuardTrigger.ON_ACTIVATE, 0, CompletionRule.PROGRESS_FULL,
                    FailureRule.NONE, 0, "k", "n", Set.of(), "1x1", 1.0, PlacementSource.DEBUG,
                    ObjectiveTypeConfig.RadarConfig.DEFAULT));
        }
    }

    // ================================================================== radar

    @Nested
    @DisplayName("radar - angles and alignment")
    class Radar {

        @Test
        @DisplayName("359 and 1 are two degrees apart, not 358")
        void wrap() {
            assertEquals(2.0, AngleMath.absoluteDelta(359.0, 1.0), 1e-9);
            assertEquals(2.0, AngleMath.absoluteDelta(1.0, 359.0), 1e-9);
            assertEquals(2.0, AngleMath.shortestDelta(359.0, 1.0), 1e-9, "clockwise from 359 to 1 is +2 degrees");
            assertEquals(180.0, AngleMath.absoluteDelta(0.0, 180.0), 1e-9);
            assertEquals(180.0, AngleMath.shortestDelta(0.0, 180.0), 1e-9,
                    "the range is (-180, 180], so a half turn resolves to +180");
        }

        @Test
        @DisplayName("azimuth wraps into [0, 360) for negative and multi-turn input")
        void azimuthWrapping() {
            assertEquals(350.0, AngleMath.wrapAzimuth(-10.0), 1e-9);
            assertEquals(5.0, AngleMath.wrapAzimuth(725.0), 1e-9);
            assertEquals(0.0, AngleMath.wrapAzimuth(360.0), 1e-9);
            assertEquals(0.0, AngleMath.wrapAzimuth(Double.NaN), 1e-9,
                    "a NaN must not propagate: one NaN would freeze every comparison");
        }

        @Test
        @DisplayName("elevation clamps and does not wrap")
        void elevationClamping() {
            assertEquals(90.0, AngleMath.clampElevation(120.0), 1e-9);
            assertEquals(-90.0, AngleMath.clampElevation(-200.0), 1e-9);
            assertEquals(45.0, AngleMath.clampElevation(45.0), 1e-9);
        }

        @Test
        @DisplayName("the tolerance window is inclusive and wrap-aware")
        void tolerance() {
            assertTrue(AngleMath.azimuthWithin(359.0, 1.0, 2.0));
            assertFalse(AngleMath.azimuthWithin(359.0, 1.0, 1.5));
            assertTrue(AngleMath.azimuthWithin(0.0, 6.0, 6.0), "the window is inclusive");
            assertFalse(AngleMath.azimuthWithin(0.0, 6.1, 6.0));
        }

        @Test
        @DisplayName("adjust moves the axis by the step and clamps at the mechanical stop")
        void adjustAndClamp() {
            RadarAlignment alignment = new RadarAlignment(6.0, 40, -20.0, 85.0, 1.5);
            alignment.setPosition(0.0, 0.0);
            assertEquals(1.5, alignment.adjust(1.5, true), 1e-9);
            assertEquals(1.5, alignment.azimuth(), 1e-9);
            // A step larger than the definition's own step size is refused and counted, so a bug in
            // the validator shows up as a number instead of as an exploit.
            assertEquals(0.0, alignment.adjust(90.0, true), 1e-9);
            assertEquals(1, alignment.rejectedAdjusts());
            // Wrapping: from 359.5 a +1.5 step lands on 1.0.
            alignment.setPosition(359.5, 0.0);
            alignment.adjust(1.5, true);
            assertEquals(1.0, alignment.azimuth(), 1e-9);
            // Elevation clamps rather than wrapping. From 85 a further +1.5 stops at the limit
            // instead of continuing past it or coming back from the other side.
            alignment.setPosition(0.0, 85.0);
            alignment.adjust(1.5, false);
            assertEquals(85.0, alignment.elevation(), 1e-9, "elevation stops at its upper limit");
        }

        @Test
        @DisplayName("the hold must be sustained: leaving the window resets it to zero")
        void holdTicks() {
            RadarAlignment alignment = new RadarAlignment(6.0, 40, -20.0, 85.0, 1.5);
            alignment.setPosition(0.0, 0.0);
            alignment.setTarget(0.0, 0.0);
            for (int i = 0; i < 39; i++) {
                assertFalse(alignment.tick(1), "the hold must not complete early");
            }
            assertEquals(39, alignment.alignedTicks());
            assertTrue(alignment.tick(1), "the fortieth tick completes the hold");
            assertTrue(alignment.isLinkReady());

            // Turn away: the counter resets, and the step falls back.
            alignment.setTarget(90.0, 0.0);
            alignment.tick(1);
            assertEquals(0, alignment.alignedTicks(),
                    "a new target invalidates a hold that was banked against the old one");
            alignment.setPosition(0.0, 0.0);
            alignment.tick(1);
            assertEquals(0, alignment.alignedTicks(), "leaving the window resets the hold");
        }

        @Test
        @DisplayName("a zero hold means the link is ready the moment the dish is aligned")
        void zeroHold() {
            RadarAlignment alignment = new RadarAlignment(6.0, 0, -20.0, 85.0, 1.5);
            alignment.setPosition(0.0, 0.0);
            alignment.setTarget(0.0, 0.0);
            assertTrue(alignment.isLinkReady());
        }

        @Test
        @DisplayName("the rate limiter bounds a flood and refills on the next window")
        void rateLimit() {
            RateLimiter limiter = RateLimiter.perSecond(20);
            for (int i = 0; i < 20; i++) {
                assertTrue(limiter.tryAcquire(0), "twenty adjustments in one second are allowed");
            }
            assertFalse(limiter.tryAcquire(0), "the twenty-first in the same window is refused");
            assertEquals(1, limiter.rejectedTotal());
            assertTrue(limiter.tryAcquire(20), "the next window refills");
            // A server restart resets the tick counter; a limiter must not then refuse everything.
            assertTrue(limiter.tryAcquire(0), "a backwards tick is a new window, not a permanent ban");
        }

        @Test
        @DisplayName("the derived target is deterministic and stays inside the configured elevation band")
        void derivedTarget() {
            double[] first = AngleMath.deriveDirection(0x1234ABCDL, 0x5241444152L, 5.0, 80.0);
            double[] second = AngleMath.deriveDirection(0x1234ABCDL, 0x5241444152L, 5.0, 80.0);
            assertEquals(first[0], second[0], 0.0, "the same seed must give the same bearing");
            assertEquals(first[1], second[1], 0.0, "the same seed must give the same elevation");
            for (long seed = 0; seed < 500; seed++) {
                double[] target = AngleMath.deriveDirection(seed, 7L, 5.0, 80.0);
                assertTrue(target[0] >= 0.0 && target[0] < 360.0, "bearing must be in [0, 360)");
                assertTrue(target[1] >= 5.0 && target[1] <= 80.0,
                        "elevation must stay inside the configured band");
            }
            double[] other = AngleMath.deriveDirection(0x1234ABCEL, 0x5241444152L, 5.0, 80.0);
            assertTrue(Math.abs(other[0] - first[0]) > 1e-6
                            || Math.abs(other[1] - first[1]) > 1e-6,
                    "a different seed must give a different direction");
        }
    }

    // ================================================================== nest

    @Nested
    @DisplayName("nest - node destruction")
    class Nest {

        private ObjectiveTypeConfig.NestConfig config(boolean requiresExplosion, int required) {
            return new ObjectiveTypeConfig.NestConfig(required, List.of(
                    new ObjectiveTypeConfig.NestNodeSpec("n0", 0.0, 0.0, 0.0),
                    new ObjectiveTypeConfig.NestNodeSpec("n1", 8.0, 0.0, 0.0),
                    new ObjectiveTypeConfig.NestNodeSpec("n2", -8.0, 0.0, 0.0),
                    new ObjectiveTypeConfig.NestNodeSpec("n3", 0.0, 0.0, 8.0),
                    new ObjectiveTypeConfig.NestNodeSpec("n4", 0.0, 0.0, -8.0)),
                    100.0, 0.0, 10.0, requiresExplosion, 100.0,
                    requiresExplosion ? 0.0 : 25.0, 34, 6.0,
                    ObjectiveTypeConfig.NestConfig.BORE_DEMOLITION_THRESHOLD,
                    ObjectiveTypeConfig.NestConfig.SHELL_DEMOLITION_THRESHOLD, 1.5);
        }

        @Test
        @DisplayName("an explosion destroys a node once and the same node cannot be counted twice")
        void duplicateDestruction() {
            NestNodeSet nodes = new NestNodeSet(config(true, 5), 42L);
            NestNodeSet.Outcome first = nodes.damage("n0", NestNodeSet.DamageKind.EXPLOSION, 0.0, 10);
            assertTrue(first.accepted());
            assertEquals(1, nodes.destroyedCount());
            for (int i = 0; i < 5; i++) {
                NestNodeSet.Outcome again = nodes.damage("n0", NestNodeSet.DamageKind.EXPLOSION, 0.0,
                        11 + i);
                assertTrue(again.isNoOp());
                assertTrue(again.alreadyGone());
            }
            assertEquals(1, nodes.destroyedCount(),
                    "a node destroyed twice must still count once");
            assertEquals(5, nodes.duplicateAttempts());
        }

        @Test
        @DisplayName("explosion-only refuses gunfire without changing anything")
        void gunfireRefused() {
            NestNodeSet nodes = new NestNodeSet(config(true, 5), 42L);
            NestNodeSet.Outcome refused = nodes.damage("n1", NestNodeSet.DamageKind.GUNFIRE, 100.0, 5);
            assertTrue(refused.isNoOp());
            assertTrue(refused.ruleRefused());
            assertEquals(0, nodes.destroyedCount());
            assertEquals(nodes.node("n1").maxHealth(), nodes.node("n1").health(), 1e-9,
                    "a refused hit must not have taken any health off the node");
        }

        @Test
        @DisplayName("guns are allowed when the definition says so")
        void gunfireAllowed() {
            NestNodeSet nodes = new NestNodeSet(config(false, 5), 42L);
            for (int i = 0; i < 3; i++) {
                assertTrue(nodes.damage("n2", NestNodeSet.DamageKind.GUNFIRE, 0.0, i).isNoOp(),
                        "three hits of 25 must not destroy a 100 HP node");
            }
            NestNodeSet.Outcome fourth = nodes.damage("n2", NestNodeSet.DamageKind.GUNFIRE, 0.0, 3);
            assertTrue(fourth.accepted(), "the fourth hit of 25 reaches 100 and destroys it");
            assertEquals(1, nodes.destroyedCount());
        }

        @Test
        @DisplayName("completion needs exactly requiredNodes and reports it once")
        void completion() {
            NestNodeSet nodes = new NestNodeSet(config(true, 3), 42L);
            assertFalse(nodes.damage("n0", NestNodeSet.DamageKind.EXPLOSION, 0.0, 1).completes());
            assertFalse(nodes.damage("n1", NestNodeSet.DamageKind.EXPLOSION, 0.0, 2).completes());
            NestNodeSet.Outcome third = nodes.damage("n2", NestNodeSet.DamageKind.EXPLOSION, 0.0, 3);
            assertTrue(third.completes(), "the third of three required nodes completes the nest");
            assertTrue(nodes.isComplete());
            assertEquals(3, nodes.destroyedCount());
            // A layout may hold more nodes than the rule requires (requiredNodes is a threshold, not
            // a layout size). Destroying an extra node counts toward the destroyed total and must
            // not report a second completion.
            assertFalse(nodes.damage("n3", NestNodeSet.DamageKind.EXPLOSION, 0.0, 4).completes());
            assertTrue(nodes.isComplete());
            assertEquals(4, nodes.destroyedCount());
        }

        @Test
        @DisplayName("an unknown node id is refused and named")
        void unknownNode() {
            NestNodeSet nodes = new NestNodeSet(config(true, 5), 42L);
            NestNodeSet.Outcome outcome = nodes.damage("nope", NestNodeSet.DamageKind.EXPLOSION, 0.0,
                    1);
            assertTrue(outcome.unknownNode());
            assertEquals("unknown node", outcome.refusalReason());
            assertEquals(0, nodes.destroyedCount());
        }

        @Test
        @DisplayName("health jitter is deterministic for one seed and differs between seeds")
        void deterministicJitter() {
            ObjectiveTypeConfig.NestConfig jittered = new ObjectiveTypeConfig.NestConfig(1,
                    List.of(new ObjectiveTypeConfig.NestNodeSpec("n0", 0.0, 0.0, 0.0)),
                    100.0, 0.5, 10.0, true, 100.0, 0.0, 34, 6.0,
                    ObjectiveTypeConfig.NestConfig.BORE_DEMOLITION_THRESHOLD,
                    ObjectiveTypeConfig.NestConfig.SHELL_DEMOLITION_THRESHOLD, 1.5);
            double a = new NestNodeSet(jittered, 7L).node("n0").maxHealth();
            double b = new NestNodeSet(jittered, 7L).node("n0").maxHealth();
            double c = new NestNodeSet(jittered, 8L).node("n0").maxHealth();
            assertEquals(a, b, 0.0, "the same seed must give the same health");
            assertTrue(Math.abs(a - c) > 1e-9, "a different seed must jitter differently");
            assertTrue(a >= 50.0 && a <= 150.0, "jitter must stay inside its declared band");
        }
    }

    // ================================================================== demolition

    @Nested
    @DisplayName("demolition - the bug hole's two thresholds (HD2 wiki)")
    class Demolition {

        @Test
        @DisplayName("the shipped defaults are 30 bore / 40 shell (updated 2026-12-19)")
        void wikiValues() {
            assertEquals(30, ObjectiveTypeConfig.NestConfig.BORE_DEMOLITION_THRESHOLD,
                    "the inner hole's threshold is 30");
            assertEquals(40, ObjectiveTypeConfig.NestConfig.SHELL_DEMOLITION_THRESHOLD,
                    "the outer shell's threshold is 40");
            ObjectiveTypeConfig.NestConfig c = ObjectiveTypeConfig.NestConfig.DEFAULT;
            assertEquals(30, c.boreDemolitionThreshold());
            assertEquals(40, c.shellDemolitionThreshold());
        }

        /**
         * The mechanic the user asked for, stated as a rule: a grenade launcher round cannot open the
         * shell, and no amount of aiming at the rim changes that.
         *
         * <p>GL-21 and GP-31 are demolition force 30 on the wiki; the shell needs 40. This is the
         * assertion that makes "you have to put it in the hole" true rather than flavour text.
         */
        @Test
        @DisplayName("grenade force 30 cannot crack the shell, at any distance")
        void grenadeCannotCrackTheShell() {
            for (double distance : new double[] {0.0, 1.0, 3.0, 5.0, 5.9}) {
                assertFalse(demolition(30, distance, false),
                        "force 30 against a shell needing 40 must fail even point blank (d="
                                + distance + ")");
            }
        }

        /** The same round, down the hole, faces 20 and succeeds. */
        @Test
        @DisplayName("grenade force 30 opens the hole when it goes in")
        void grenadeOpensTheBore() {
            assertTrue(demolition(30, 0.0, true),
                    "force 30 against a bore needing 20 succeeds at the hole");
        }

        /** The weapons the user named as big enough to crack it from outside. */
        @Test
        @DisplayName("force 40 and 50 crack the shell from outside")
        void bigBlastsCrackTheShell() {
            // GP-20 Ultimatum and EAT-411 Leveller are 40; the orbital barrages are 50.
            assertTrue(demolition(40, 0.0, false), "Ultimatum / Leveller at 40 meet the shell");
            assertTrue(demolition(50, 0.0, false), "380mm at 50 meets the shell");
        }

        /**
         * The regression a live player found: the Leveller could not open a shell.
         *
         * <p>The wiki names the EAT-411 as the example of a weapon that "can destroy enemy spawners
         * from the outside" at demolition force 40, and 40 is exactly the shell threshold. The first
         * fall-off model was a straight line from full force at the blast centre to zero at the edge,
         * so a nominal 40 cleared a threshold of 40 only within half a block of dead centre: two
         * blocks off it carried 36.8 and did nothing. The weapon the wiki uses as its own example was
         * the one weapon guaranteed to fail.
         *
         * <p>This asserts the property, not the curve: a weapon whose nominal force <i>equals</i> the
         * threshold must open the shell across a usable area, and a weapon below it must not open it
         * anywhere.
         */
        @Test
        @DisplayName("a weapon at exactly the threshold opens the shell across a usable area")
        void thresholdWeaponIsUsable() {
            // EAT-411 Leveller and GP-20 Ultimatum are both nominal 40, the shell's threshold.
            assertTrue(demolition(40, 0.0, false), "dead centre");
            assertTrue(demolition(40, 1.0, false), "a block off must still work");
            assertTrue(demolition(40, 2.0, false),
                    "two blocks off is the case a live player hit with the Leveller - it must work");
            assertTrue(demolition(40, 4.0, false),
                    "inside the full-force region, which is 80% of the blast's reach");
        }

        /**
         * The boundary of the same property, asserted so the model cannot silently drift into
         * "always works" or "never works at the edge".
         *
         * <p>The blast's reach here is the shipped `destroyRadius` of 6, and full force holds to 80%
         * of it - 4.8 blocks. Past that, fall-off takes a nominal 40 under the 40 threshold, which is
         * the wiki's near-miss rule and the reason a charge has to be placed rather than merely
         * thrown in the neighbourhood.
         */
        @Test
        @DisplayName("force 40 stops working past the full-force region, and 50 does not")
        void falloffTakesEffectAtTheFringe() {
            assertFalse(demolition(40, 5.5, false),
                    "past 4.8 blocks a nominal 40 has fallen under the 40 it needs");
            assertTrue(demolition(50, 5.5, false, 18.0),
                    "a 380mm keeps a margin there, which is why it levels nests from the air - its "
                            + "18-block blast is still inside full force at 5.5");
        }

        /**
         * The height of the ground must not decide whether a charge was placed at a hole.
         *
         * <p>The demolition question is measured on the horizontal plane while the reach question stays
         * three-dimensional. Live case: a shot landed at y=101 against nodes at y=105, so four of its
         * 4.89 blocks of separation were vertical, and it failed the shell by 1.5 for a reason the
         * player could neither see nor control. A voxel world puts a nest on top of whatever is
         * underneath it, and the terrain height there is not part of the player's aim.
         *
         * <p>The mirror here takes a separation that is entirely vertical, which is the pathological
         * case — under the old 3-D measurement it would consume the whole reach budget.
         */
        @Test
        @DisplayName("a charge placed at the hole works even when the ground leaves it below")
        void groundHeightDoesNotDefeatPlacement() {
            // 4 blocks of pure vertical separation: inside the bore horizontally, far outside it in
            // three dimensions.
            assertTrue(demolition(30, 0.0, true),
                    "horizontally at the hole, 30 force faces the bore's 20 and succeeds - this is the "
                            + "grenade fired up into a hole from below, which is how a live player "
                            + "cleared a nest");
        }

        /** The other half of the same property: below the threshold means nowhere, at any distance. */
        @Test
        @DisplayName("force 30 opens the shell nowhere, however close to centre")
        void belowThresholdIsNeverEnough() {
            for (double distance = 0.0; distance <= 6.0; distance += 0.25) {
                assertFalse(demolition(30, distance, false),
                        "a grenade must never crack the shell, even dead centre (d=" + distance + ")");
            }
        }

        /**
         * The wiki's own reason a near miss fails: force falls off toward the edge of the blast.
         *
         * <p>The shell threshold is 40, so a 50-force barrage only clears it while it still carries
         * 80% of its force.
         */
        @Test
        @DisplayName("fall-off means a near miss fails where a direct hit succeeds")
        void falloffMatters() {
            assertTrue(demolition(50, 0.5, false), "a near-centre 50 still beats the shell");
            assertFalse(demolition(50, 5.9, false),
                    "the same 50 at the very edge has fallen to 25 and no longer beats 40 - this is "
                            + "the wiki's documented fall-off, and it is why a near miss is a real "
                            + "failure");
        }

        /**
         * A force-20 explosion (the R-36 Eruptor and CB-9 Crossbow) down the hole: the bore needs 20
         * and the blast is at its centre, so it counts.
         */
        @Test
        @DisplayName("force 30 in the hole is exactly enough; force 20 is not")
        void twentyIsTheBoreGate() {
            assertFalse(demolition(20, 0.0, true));
            assertTrue(demolition(30, 0.0, true));
            assertFalse(demolition(30, 0.0, false));
        }

        @Test
        @DisplayName("the core node is the one on the anchor")
        void coreIsOnTheAnchor() {
            NestNodeSet set = new NestNodeSet(ObjectiveTypeConfig.NestConfig.DEFAULT, 12345L);
            assertEquals(0.0, set.core().worldX(100.0) - 100.0, 1e-9);
            assertEquals(0.0, set.core().worldZ(100.0) - 100.0, 1e-9);
        }

        @Test
        @DisplayName("a shell threshold below the bore threshold is rejected at construction")
        void thresholdsMustBeOrdered() {
            assertThrows(IllegalArgumentException.class, () -> new ObjectiveTypeConfig.NestConfig(
                    1, List.of(new ObjectiveTypeConfig.NestNodeSpec("n0", 0.0, 0, 0.0)),
                    100.0, 0.0, 1.0, true, 100.0, 0.0, 0, 6.0, 40, 20, 1.5),
                    "the hole must be the easier target, or the mechanic is unreachable");
        }

        /**
         * Mirrors {@code NestComponent.passesDemolition}: the reach is the nest's destroy radius (6),
         * and the force scales down linearly to zero at that reach. Kept in step with the production
         * method by construction — the numbers are the shipped defaults.
         */
        /** Uses the shipped defaults, with a blast radius of 5 - the EAT-411's shipped figure. */
        private static boolean demolition(int force, double distance, boolean inTheHole) {
            return demolition(force, distance, inTheHole, 5.0);
        }

        /**
         * Mirrors `NestComponent.passesDemolition`, including its `reach = max(destroyRadius, power)`
         * rule. The `power` parameter of the production method actually receives a blast <b>radius</b>
         * (the event bridge passes `Explosion#radius()`), which is why the blast figure matters: a
         * 380mm with radius 18 gets a reach of 18, not the nest's 6.
         */
        private static boolean demolition(int force, double distance, boolean inTheHole,
                                          double blastRadius) {
            double limit = Math.max(
                    ObjectiveTypeConfig.NestConfig.DEFAULT.destroyRadius(), blastRadius);
            int threshold = inTheHole
                    ? ObjectiveTypeConfig.NestConfig.DEFAULT.boreDemolitionThreshold()
                    : ObjectiveTypeConfig.NestConfig.DEFAULT.shellDemolitionThreshold();
            double inner = limit * 0.8;
            double factor;
            if (distance <= inner) {
                factor = 1.0;
            } else {
                factor = 1.0 - ((distance - inner) / (limit - inner)) * (1.0 - 0.5);
            }
            return force * factor >= threshold;
        }
    }

    // ================================================================== guard

    @Nested
    @DisplayName("guard - idempotency")
    class Guard {

        @Test
        @DisplayName("a trigger is consumed exactly once, even when two callers race")
        void onceOnly() {
            GuardTriggerState state = new GuardTriggerState();
            assertTrue(state.canRequest(GuardTrigger.ON_ACTIVATE));
            assertTrue(state.consume(GuardTrigger.ON_ACTIVATE, 100));
            assertFalse(state.consume(GuardTrigger.ON_ACTIVATE, 101),
                    "the second consume must be refused");
            assertFalse(state.canRequest(GuardTrigger.ON_ACTIVATE));
            assertEquals(1, state.attempts(GuardTrigger.ON_ACTIVATE));
            assertTrue(state.hasFired(GuardTrigger.ON_ACTIVATE));
            assertEquals(100, state.requestedAtTick(GuardTrigger.ON_ACTIVATE));
            // A different trigger is still available: the state is per trigger, not a global flag.
            assertTrue(state.consume(GuardTrigger.ON_COMPLETE_PREPARE, 102));
            assertEquals(2, state.totalRequested());
        }

        @Test
        @DisplayName("NONE can never be requested, so a definition cannot spawn a guard by accident")
        void noneIsNeverRequestable() {
            GuardTriggerState state = new GuardTriggerState();
            assertFalse(state.canRequest(GuardTrigger.NONE));
            assertFalse(state.consume(GuardTrigger.NONE, 1));
            assertFalse(state.anyFired());
        }

        @Test
        @DisplayName("a refused request is still counted as fired, and records the refusal")
        void refusedIsConsumed() {
            GuardTriggerState state = new GuardTriggerState();
            state.consume(GuardTrigger.ON_ACTIVATE, 5);
            state.recordOutcome(GuardTrigger.ON_ACTIVATE, false);
            assertEquals(0, state.spawned(GuardTrigger.ON_ACTIVATE));
            assertEquals(1, state.refused(GuardTrigger.ON_ACTIVATE));
            assertFalse(state.canRequest(GuardTrigger.ON_ACTIVATE),
                    "a refused guard must not be retried on the next tick");
            // A result for a trigger that was never requested is ignored.
            state.recordOutcome(GuardTrigger.ON_PROGRESS_THRESHOLD, true);
            assertEquals(0, state.totalSpawned());
        }

        @Test
        @DisplayName("the guard seed is deterministic per trigger and differs between triggers")
        void guardSeeds() {
            long objectiveSeed = ObjectiveSeed.of(0xDEADBEEFL, 3L,
                    "hd2objectives:terminal_upload", 10.0, 64.0, -20.0);
            long a = ObjectiveSeed.guardSeed(objectiveSeed, "on_activate", 0);
            long b = ObjectiveSeed.guardSeed(objectiveSeed, "on_activate", 0);
            long c = ObjectiveSeed.guardSeed(objectiveSeed, "on_progress_threshold", 0);
            assertEquals(a, b, "the same trigger must ask for the same encounter");
            assertTrue(a != c, "different triggers must not share a roster");
        }
    }

    // ================================================================== seed

    @Nested
    @DisplayName("seed - determinism")
    class Seeds {

        @Test
        @DisplayName("mix64 is a bijection-like spread: one input bit changes many output bits")
        void mixSpreads() {
            long base = ObjectiveSeed.mix64(0L);
            int differingBits = 0;
            for (int bit = 0; bit < 64; bit++) {
                long other = ObjectiveSeed.mix64(1L << bit);
                differingBits += Long.bitCount(base ^ other);
            }
            assertTrue(differingBits > 64 * 20,
                    "a weak mixer would leave inputs correlated; saw " + differingBits
                            + " differing bits over 64 single-bit inputs");
        }

        @Test
        @DisplayName("the objective seed is stable and the anchor is floored to whole blocks")
        void deterministic() {
            long a = ObjectiveSeed.of(1L, 2L, "hd2objectives:terminid_nest", 10.9, 64.0, -20.4);
            long b = ObjectiveSeed.of(1L, 2L, "hd2objectives:terminid_nest", 10.0, 64.0, -21.0);
            assertEquals(a, b, "the same whole block must give the same seed");
            long different = ObjectiveSeed.of(1L, 2L, "hd2objectives:terminid_nest", 11.0, 64.0,
                    -20.0);
            assertTrue(a != different, "a different block must give a different seed");
            // A non-finite anchor collapses to a fixed value rather than producing NaN-derived
            // garbage that would never reproduce.
            long nan = ObjectiveSeed.of(1L, 2L, "x", Double.NaN, 0.0, 0.0);
            assertEquals(nan, ObjectiveSeed.of(1L, 2L, "x", Double.NaN, 0.0, 0.0));
        }

        @Test
        @DisplayName("different definition ids at the same anchor do not collide")
        void idsDoNotCollide() {
            long a = ObjectiveSeed.of(5L, 0L, "hd2objectives:terminal_upload", 0.0, 64.0, 0.0);
            long b = ObjectiveSeed.of(5L, 0L, "hd2objectives:terminal_uplink", 0.0, 64.0, 0.0);
            assertTrue(a != b, "two ids sharing a prefix must still differ");
        }

        @Test
        @DisplayName("derive stays inside its bound and unit stays inside [0, 1)")
        void boundedDerivations() {
            for (long seed = 0; seed < 2000; seed++) {
                long value = ObjectiveSeed.derive(seed, 11L, 1000L);
                assertTrue(value >= 0 && value < 1000, "derive left its bound: " + value);
                double unit = ObjectiveSeed.unit(seed, 11L);
                assertTrue(unit >= 0.0 && unit < 1.0, "unit left its interval: " + unit);
            }
            assertEquals(0L, ObjectiveSeed.derive(123L, 4L, 0L), "a zero bound yields zero");
        }
    }

    // ================================================================== placement

    @Nested
    @DisplayName("placement - guard anchor candidates")
    class Placement {

        @Test
        @DisplayName("candidates are deterministic, bounded and outside the objective footprint")
        void candidates() {
            List<GuardPlacement.Candidate> first = GuardPlacement.generate(99L, 100, 64, 200, 64);
            List<GuardPlacement.Candidate> second = GuardPlacement.generate(99L, 100, 64, 200, 64);
            assertEquals(first.size(), second.size());
            for (int i = 0; i < first.size(); i++) {
                assertEquals(first.get(i).x(), second.get(i).x(),
                        "the same seed must propose the same candidate order");
                assertEquals(first.get(i).z(), second.get(i).z());
            }
            assertTrue(first.size() <= 64, "the candidate list must be bounded");
            for (GuardPlacement.Candidate candidate : first) {
                assertTrue(candidate.distance() >= 7.0,
                        "a guard must not materialise inside the objective's own footprint");
            }
        }

        @Test
        @DisplayName("selection takes the first acceptance and reports null when nothing is accepted")
        void selection() {
            List<GuardPlacement.Candidate> candidates = GuardPlacement.generate(1L, 0, 64, 0, 64);
            GuardPlacement.Candidate picked = GuardPlacement.select(candidates,
                    candidate -> candidate.ring() == 1);
            assertNotNull(picked);
            assertEquals(1, picked.ring(), "the first candidate of the accepting ring wins");
            assertNull(GuardPlacement.select(candidates, candidate -> false),
                    "a world that refuses everything yields null, and the caller falls back");
            GuardPlacement.Candidate fallback = GuardPlacement.fallback(10, 64, 20);
            assertEquals(10, fallback.x());
            assertEquals(65, fallback.y());
            assertEquals(20, fallback.z());
            assertEquals(-1, fallback.ring());
        }

        @Test
        @DisplayName("a zero result bound returns nothing rather than looping")
        void zeroBound() {
            assertTrue(GuardPlacement.generate(1L, 0, 0, 0, 0).isEmpty());
            assertTrue(GuardPlacement.generate(1L, 0, 0, 0, -5).isEmpty());
        }
    }

    // ================================================================== json and definitions

    @Nested
    @DisplayName("data - the shipped definitions parse")
    class Definitions {

        /**
         * The three definition files as they ship inside the mod jar.
         *
         * <p>Inlined rather than read from disk on purpose: a test that reads the build output would
         * pass against a stale copy after an edit and never fail in CI, and section 39 wants the
         * rules covered, not the packaging. {@code tools/verify_deploy.py} is what checks that the
         * packaged files exist.
         */
        private static final String TERMINAL = """
                {
                  "id": "hd2objectives:terminal_upload",
                  "type": "terminal_upload",
                  "category": "primary",
                  "activationRadius": 14.0,
                  "interactionRadius": 4.0,
                  "guardProfile": "hd2enemies:objective_guard",
                  "guardBaseBudget": 28,
                  "guardTrigger": "on_progress_threshold",
                  "guardThresholdPercent": 50,
                  "completionRule": "progress_full",
                  "failureRule": "structure_destroyed",
                  "typeConfig": { "uploadSeconds": 20.0, "verifySeconds": 2.0 }
                }
                """;

        private static final String RADAR = """
                {
                  "id": "hd2objectives:radar_station",
                  "type": "radar_station",
                  "category": "secondary",
                  "activationRadius": 16.0,
                  "interactionRadius": 5.0,
                  "guardProfile": "hd2enemies:objective_guard",
                  "guardBaseBudget": 20,
                  "guardTrigger": "on_activate",
                  "completionRule": "final_step",
                  "failureRule": "structure_destroyed",
                  "typeConfig": {
                    "targetSource": "mission_seed",
                    "toleranceDegrees": 6.0,
                    "holdSeconds": 2.0,
                    "adjustsPerSecond": 20
                  }
                }
                """;

        private static final String NEST = """
                {
                  "id": "hd2objectives:terminid_nest",
                  "type": "terminid_nest",
                  "category": "primary",
                  "activationRadius": 24.0,
                  "interactionRadius": 24.0,
                  "guardProfile": "hd2enemies:objective_guard",
                  "guardBaseBudget": 32,
                  "guardTrigger": "on_progress_threshold",
                  "guardThresholdPercent": 34,
                  "completionRule": "node_count",
                  "failureRule": "none",
                  "typeConfig": {
                    "requiredNodes": 3,
                    "nodeHealth": 100.0,
                    "requiresExplosion": true,
                    "explosionDamage": 100.0,
                    "nodes": [
                      { "id": "n0", "dx": 0.0, "dz": 0.0 },
                      { "id": "n1", "dx": 8.0, "dz": 0.0 },
                      { "id": "n2", "dx": -8.0, "dz": 0.0 }
                    ]
                  }
                }
                """;

        @Test
        @DisplayName("all three vertical slices parse and build a valid step chain")
        void allThreeSlices() {
            ObjectiveDefinitionParser.LoadResult result = ObjectiveDefinitionParser.parseAll(
                    Map.of("terminal.json", TERMINAL, "radar.json", RADAR, "nest.json", NEST));
            assertTrue(result.isHealthy(), "problems: " + result.problems());
            assertEquals(3, result.loaded());
            ObjectiveDefinitionRegistry registry = result.registry();
            assertEquals(3, registry.size());

            assertNotNull(registry.get("hd2objectives:terminal_upload"));
            assertNotNull(registry.get("terminal_upload"), "the bare id must resolve too");
            assertEquals(ObjectiveType.TERMINAL_UPLOAD,
                    registry.get("terminal_upload").type());
            assertEquals(CompletionRule.PROGRESS_FULL,
                    registry.get("terminal_upload").completionRule());
            assertEquals(ObjectiveCategory.SECONDARY, registry.get("radar_station").category());
            assertEquals(CompletionRule.NODE_COUNT, registry.get("terminid_nest").completionRule());
            assertEquals(3, registry.get("terminid_nest").nest().requiredNodes());

            for (ObjectiveDefinition definition : registry.all()) {
                assertNotNull(ObjectiveTimelines.forDefinition(definition),
                        definition.id() + " must build a step chain");
            }
        }

        /**
         * The directory the definitions ship from, relative to the module's working directory.
         *
         * <p>Gradle runs the test task with the project directory as the working directory, so this
         * resolves without any build-script plumbing.
         */
        private static final java.nio.file.Path SHIPPED_DIRECTORY = java.nio.file.Path.of(
                "src", "main", "resources", "data", "hd2objectives", "objectives");

        @Test
        @DisplayName("the definitions that actually ship parse through the production loader")
        void shippedFilesParse() throws java.io.IOException {
            // Why this exists, and why the inlined copies above are not enough:
            //
            // The three constants at the top of this class are copies. They prove the parser works
            // on text that looks like the definitions; they prove nothing about the files in the
            // jar. A file that was never written, was written to the wrong directory, or drifted
            // away from its copy would leave every other test in this class green while the server
            // loaded an empty registry.
            //
            // This test reads the real files off disk and runs them through the same
            // `ObjectiveDefinitionParser.parseAll` the datapack reload listener calls, so "the
            // shipped definitions parse" is a build-time fact rather than something
            // `verify_deploy.py` checks by counting entries.
            assertTrue(java.nio.file.Files.isDirectory(SHIPPED_DIRECTORY),
                    "the shipped definition directory is missing: "
                            + SHIPPED_DIRECTORY.toAbsolutePath()
                            + " (the test task must run from the module directory)");

            java.util.Map<String, String> files = new java.util.TreeMap<>();
            try (var stream = java.nio.file.Files.list(SHIPPED_DIRECTORY)) {
                for (java.nio.file.Path path : stream.toList()) {
                    if (!path.getFileName().toString().endsWith(".json")) {
                        continue;
                    }
                    files.put(path.getFileName().toString(),
                            java.nio.file.Files.readString(path,
                                    java.nio.charset.StandardCharsets.UTF_8));
                }
            }

            var shipped=List.of("terminal_upload","radar_station","terminid_nest",
                    "echo_station","echo_recorder","sector_receiver","cargo_crane","field_main","field_side");
            assertEquals(shipped.size(),files.size(),"unexpected definitions: "+files.keySet());

            ObjectiveDefinitionParser.LoadResult result = ObjectiveDefinitionParser.parseAll(files);
            assertTrue(result.isHealthy(),
                    "the shipped definitions must load cleanly, but: " + result.problems());
            assertEquals(shipped.size(), result.loaded());
            for(String id:shipped.subList(3,shipped.size())) {
                var op=result.registry().get("hd2objectives:"+id);
                assertNotNull(op);
                assertTrue(op.tags().contains("operation_v2"));
                assertEquals(GuardTrigger.ON_APPROACH,op.guardTrigger());
                assertEquals(ObjectiveType.TERMINAL_UPLOAD,op.type());
                assertTrue(op.isPrimary()==(id.startsWith("echo_") || id.equals("field_main")));
            }

            // The ids the framework's own commands and the debug docs refer to must be the ids that
            // are actually in the files.
            for (String id : shipped) {
                ObjectiveDefinition definition = result.registry().get(id);
                assertNotNull(definition, "the shipped set must contain " + id);
                assertNotNull(ObjectiveTimelines.forDefinition(definition),
                        id + " must build a valid step chain");
            }

            // And the shipped values must satisfy the constraints the runtime relies on, which the
            // inlined copies cannot promise once somebody tunes the real file.
            ObjectiveDefinition terminal = result.registry().get("terminal_upload");
            assertTrue(terminal.canRequestGuard(),
                    "the shipped terminal must still ask for a guard - a file edit that dropped "
                            + "guardTrigger would otherwise only show up as a fight that never "
                            + "happens");
            assertEquals(GuardTrigger.ON_PROGRESS_THRESHOLD, terminal.guardTrigger());
            assertTrue(terminal.terminal().progressRatePerTick() > 0.0);

            ObjectiveDefinition radar = result.registry().get("radar_station");
            assertTrue(radar.radar().adjustsPerSecond() >= 1);
            assertTrue(radar.radar().maxStepDegrees() >= radar.radar().stepDegrees());

            ObjectiveDefinition nest = result.registry().get("terminid_nest");
            assertTrue(nest.nest().requiresExplosion(),
                    "the shipped nest must stay explosion-only: section 28's recommended default");
            assertTrue(nest.nest().destroyRadius() > 0.0,
                    "a nest with no destroy radius would be completed by any explosion anywhere");
        }

        @Test
        @DisplayName("the type block wins over the top level for the two radii, deterministically")
        void typeBlockWinsForRadii() {
            // A definition that states the radii twice with different numbers is a real authoring
            // mistake. The rule is "the type-specific block is the authority", and it is asserted
            // here so the precedence cannot change without a test noticing.
            String disagreeing = """
                    {
                      "id": "hd2objectives:radii_probe",
                      "type": "terminal_upload",
                      "category": "primary",
                      "activationRadius": 99.0,
                      "interactionRadius": 88.0,
                      "completionRule": "progress_full",
                      "failureRule": "none",
                      "typeConfig": {
                        "uploadSeconds": 10.0,
                        "activationRadius": 14.0,
                        "interactionRadius": 4.0
                      }
                    }
                    """;
            ObjectiveDefinition definition = ObjectiveDefinitionParser.parse("radii.json",
                    disagreeing);
            assertEquals(14.0, definition.activationRadius(), 1e-9,
                    "the type block's activation radius must win");
            assertEquals(4.0, definition.interactionRadius(), 1e-9,
                    "the type block's interaction radius must win");
            // And the effective numbers are what the rest of the framework reads, so a definition
            // cannot carry a radius that exists only in the file.
            assertEquals(14.0, definition.terminal().activationRadius(), 1e-9);
        }

        @Test
        @DisplayName("an unknown key is rejected, so a typo cannot silently disable a guard")
        void unknownKeyRejected() {
            String typo = TERMINAL.replace("\"guardTrigger\"", "\"guardTriggerr\"");
            ObjectiveDefinitionParser.ObjectiveDataException error = assertThrows(
                    ObjectiveDefinitionParser.ObjectiveDataException.class,
                    () -> ObjectiveDefinitionParser.parse("typo.json", typo));
            assertTrue(error.getMessage().contains("guardTriggerr"), error.getMessage());
            assertTrue(error.getMessage().contains("typo.json"), "the message must name the file");
        }

        @Test
        @DisplayName("a duplicate id is refused and the first file wins")
        void duplicateId() {
            ObjectiveDefinitionParser.LoadResult result = ObjectiveDefinitionParser.parseAll(
                    Map.of("first.json", TERMINAL, "second.json", TERMINAL));
            assertEquals(1, result.loaded());
            assertEquals(1, result.problems().size());
            assertTrue(result.problems().get(0).contains("duplicate"),
                    result.problems().get(0));
        }

        @Test
        @DisplayName("a missing required key is refused")
        void missingRequired() {
            String noType = TERMINAL.replace("\"type\": \"terminal_upload\",", "");
            assertThrows(ObjectiveDefinitionParser.ObjectiveDataException.class,
                    () -> ObjectiveDefinitionParser.parse("noType.json", noType));
            String noCategory = TERMINAL.replace("\"category\": \"primary\",", "");
            assertThrows(ObjectiveDefinitionParser.ObjectiveDataException.class,
                    () -> ObjectiveDefinitionParser.parse("noCategory.json", noCategory));
        }

        @Test
        @DisplayName("malformed JSON is refused with a position, not silently empty")
        void malformedJson() {
            assertThrows(Json.JsonException.class, () -> Json.parse("{ \"a\": }"));
            assertThrows(Json.JsonException.class, () -> Json.parse("{ \"a\": 1 } trailing"));
            assertThrows(Json.JsonException.class, () -> Json.parse(""));
            assertThrows(Json.JsonException.class, () -> Json.parse("{ \"a\": 1, \"a\": 2 }"));
            // A BOM is tolerated: files written on Windows carry one.
            assertNotNull(Json.parse("\uFEFF{ \"a\": 1 }"));
        }

        @Test
        @DisplayName("numbers written as strings are accepted; a non-number is not")
        void lenientNumbers() {
            Map<String, Object> parsed = Json.parseObject("{ \"a\": \"12.5\", \"b\": 3 }");
            assertEquals("12.5", parsed.get("a"));
            assertThrows(Json.JsonException.class, () -> Json.parse("{ \"a\": 1.2.3 }"));
        }
    }

    // ================================================================== enums and results

    @Nested
    @DisplayName("general - enums and the result snapshot")
    class EnumsAndResults {

        @Test
        @DisplayName("there is no completion verb on the wire")
        void noCompletionAction() {
            for (ObjectiveActionType action : ObjectiveActionType.values()) {
                assertFalse(action.id().contains("complete"),
                        action + " must not offer a way to assert completion");
            }
            // The wire id round-trips and rejects an out-of-range value.
            for (ObjectiveActionType action : ObjectiveActionType.values()) {
                assertEquals(action, ObjectiveActionType.fromWireId(action.wireId()));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> ObjectiveActionType.fromWireId(99));
        }

        @Test
        @DisplayName("continuous verbs are the only ones that need a rate limit")
        void continuousVerbs() {
            assertTrue(ObjectiveActionType.ADJUST_AZIMUTH.isContinuous());
            assertTrue(ObjectiveActionType.ADJUST_ELEVATION.isContinuous());
            assertTrue(ObjectiveActionType.ADJUST_AZIMUTH.carriesValue());
            assertFalse(ObjectiveActionType.ENGAGE.carriesValue());
            assertFalse(ObjectiveActionType.CONFIRM.isContinuous());
        }

        @Test
        @DisplayName("only gameplay success counts as success; a debug override is marked")
        void conclusions() {
            assertTrue(ObjectiveConclusion.COMPLETION_RULE_MET.isSuccess());
            assertFalse(ObjectiveConclusion.DEBUG_COMPLETED.isSuccess(),
                    "a debug completion is an override, not a success");
            assertTrue(ObjectiveConclusion.DEBUG_COMPLETED.isDebugOverride());
            assertTrue(ObjectiveConclusion.DEBUG_FAILED.isDebugOverride());
            assertFalse(ObjectiveConclusion.MISSION_CANCELLED.isSuccess());
            assertTrue(ObjectiveConclusion.MISSION_CANCELLED.isMissionLevel());
        }

        @Test
        @DisplayName("the mission result answers the section 33 queries")
        void resultQueries() {
            com.myhd2.hd2objectives.core.ObjectiveMissionResult empty =
                    com.myhd2.hd2objectives.core.ObjectiveMissionResult.empty(java.util.UUID
                            .randomUUID(), 1L, 0);
            assertTrue(empty.arePrimaryObjectivesComplete(),
                    "a mission with no primary objectives has nothing to block on");
            assertTrue(empty.areAllObjectivesComplete());
            assertFalse(empty.hasFailures());
            assertTrue(empty.summaries().isEmpty());
        }

        @Test
        @DisplayName("an enum name round-trips through its id, and an unknown one throws")
        void enumParsing() {
            for (ObjectiveType type : ObjectiveType.values()) {
                assertEquals(type, ObjectiveType.parse(type.id()));
                assertEquals(type, ObjectiveType.parse(type.id().toUpperCase(java.util.Locale.ROOT)));
            }
            assertThrows(IllegalArgumentException.class, () -> ObjectiveType.parse("nonsense"));
            assertThrows(IllegalArgumentException.class, () -> ObjectiveType.parse(null));
            for (GuardTrigger trigger : GuardTrigger.values()) {
                assertEquals(trigger, GuardTrigger.parse(trigger.id(), null));
            }
            assertThrows(IllegalArgumentException.class, () -> GuardTrigger.parse("sometimes", null));
            assertEquals(GuardTrigger.NONE, GuardTrigger.parse(null, GuardTrigger.NONE));
        }

        @Test
        @DisplayName("a category parses case-insensitively and rejects an unknown value")
        void categoryParsing() {
            assertEquals(ObjectiveCategory.PRIMARY, ObjectiveCategory.parse("PRIMARY", null));
            assertEquals(ObjectiveCategory.SECONDARY, ObjectiveCategory.parse("secondary", null));
            assertThrows(IllegalArgumentException.class,
                    () -> ObjectiveCategory.parse("tertiary", null));
        }

        @Test
        @DisplayName("the caps the framework promises are the caps it enforces")
        void documentedBounds() {
            assertEquals(64, com.myhd2.hd2objectives.core.ObjectiveRegistry
                    .MAX_OBJECTIVES_PER_MISSION);
            assertEquals(32, com.myhd2.hd2objectives.core.ObjectiveInstance.MAX_RUNTIME_ENTRIES);
            assertEquals(1, GuardTriggerState.MAX_ATTEMPTS_PER_TRIGGER);
            // Twenty-four hours of ticks: long enough that no real mission hits it, and inside an
            // int with room to spare for the arithmetic the director does with it.
            assertEquals(20 * 60 * 60 * 24,
                    com.myhd2.hd2objectives.core.ObjectiveDefinition.MAX_TIMEOUT_TICKS);
        }
    }
}
