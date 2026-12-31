package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.core.CompletionRule;
import com.myhd2.hd2objectives.core.FailureRule;
import com.myhd2.hd2objectives.core.GuardTrigger;
import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;
import com.myhd2.hd2objectives.core.PlacementSource;
import com.myhd2.hd2objectives.server.InteractionSessions;
import com.myhd2.hd2objectives.server.MissionObjectiveDirector;
import com.myhd2.hd2objectives.server.RadarComponent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The radar's adjustment wheel: who is holding it, and how the hold ends.
 *
 * <p><b>The rule being pinned.</b> Pressing the interact key at the dish takes the wheel — one
 * operator, as section 26 asks — and while a player holds it the four adjustment keys steer the dish
 * instead of moving them. Pressing the key again, walking away, dying, logging out, changing
 * dimension, the objective finishing and the objective being released must each end the hold.
 *
 * <p><b>Why these tests can exist at all.</b> The hold is not a flag: it is the operator session in
 * {@link InteractionSessions}, and both the steering authority and the fact the client reads
 * ({@code holdingControls} on the tracker entry) are derived from it. That layer is pure JDK, so the
 * <i>same object the server runs</i> is driven here with a fake world — which is what makes "the hold
 * cannot leak" an assertion rather than a hope. The client-side half of the movement lock
 * ({@code ObjectiveHud.onMovementInput}) needs Minecraft and is therefore <b>not</b> covered here;
 * these tests pin the server fact it is keyed to.
 *
 * <p><b>Why the fixture is local.</b> {@code ObjectiveDirectorSelfTest} has an equivalent fake world,
 * but its harness is private to that file and this one has to stay runnable on the pure-JDK test
 * classpath, so the fixture is repeated rather than shared. The shape is deliberately the same, so a
 * change to the director's seams shows up in both.
 */
class RadarWheelHoldSelfTest {

    // ================================================================== fixture

    /** A world with no blocks and no players unless a test asks for them. */
    private static final class FakeWorld implements MissionObjectiveDirector.WorldView {
        final List<UUID> players = new ArrayList<>();
        final Map<UUID, double[]> positions = new HashMap<>();
        final Set<UUID> ineligible = new HashSet<>();
        final List<ObjectiveInstance> placed = new ArrayList<>();
        final List<ObjectiveInstance> removed = new ArrayList<>();
        int tick;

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
            return true;
        }

        @Override
        public boolean isChunkLoaded(int x, int y, int z) {
            return true;
        }

        @Override
        public boolean placeStructure(ObjectiveInstance instance) {
            placed.add(instance);
            return true;
        }

        @Override
        public void removeStructure(ObjectiveInstance instance) {
            removed.add(instance);
        }

        @Override
        public int currentTick() {
            return tick;
        }
    }

    /**
     * The dish, with a target the dish never happens to be pointing at.
     *
     * <p>{@code toleranceDegrees = 0.0} on purpose: an aligned dish links, a linked dish completes,
     * and a completed objective reports no hold — so a test about holding must not be able to pass or
     * fail because a seed-derived bearing happened to land inside the window.
     */
    private static ObjectiveDefinition radarDefinition() {
        return new ObjectiveDefinition("hd2objectives:test_radar", ObjectiveType.RADAR_STATION,
                ObjectiveCategory.SECONDARY, 16.0, 5.0, null, 0, GuardTrigger.NONE, 0,
                CompletionRule.FINAL_STEP, FailureRule.NONE, 0, "objective.test_radar", "test_radar",
                Set.of("mission"), "5x5", 5.0, PlacementSource.DEBUG,
                new ObjectiveTypeConfig.RadarConfig(
                        ObjectiveTypeConfig.RadarConfig.TargetSource.MISSION_SEED,
                        0.0, 45.0, 0.0, 40, 1.5, 5.0, -20.0, 85.0, 1, 600, 20, 5.0, 80.0, false));
    }

    private record Harness(MissionObjectiveDirector director, FakeWorld world) {

        static Harness of() {
            FakeWorld world = new FakeWorld();
            return new Harness(new MissionObjectiveDirector(UUID.randomUUID(), 0x5EEDL,
                    "test:mission", world, MissionObjectiveDirector.NO_GUARDS), world);
        }

        ObjectiveInstance create() {
            return director.create(radarDefinition(), 0, 100, 0, PlacementSource.DEBUG, false);
        }

        /** Puts a player at the dish (the objective's anchor is 0/100/0) and in the world. */
        UUID standAtDish(UUID player) {
            if (!world.players.contains(player)) {
                world.players.add(player);
            }
            world.ineligible.remove(player);
            world.positions.put(player, new double[] {0.5, 100.0, 0.5});
            return player;
        }

        /** Moves a player well outside the interaction radius, without removing them. */
        void walkAway(UUID player) {
            world.positions.put(player, new double[] {40.5, 100.0, 0.5});
        }

        /** One director pass at a given mission tick. */
        void tick(int at) {
            world.tick = at;
            director.tick();
        }

        boolean action(ObjectiveInstance instance, UUID player, ObjectiveActionType action,
                       float value, int at) {
            return director.componentFor(instance).onPlayerAction(instance, director, player,
                    action, value, at);
        }

        /** The interact key: grab the wheel. */
        void interact(ObjectiveInstance instance, UUID player, int at) {
            action(instance, player, ObjectiveActionType.ENGAGE, 0.0F, at);
        }

        /** The interact key pressed a second time: let go. */
        void release(ObjectiveInstance instance, UUID player, int at) {
            action(instance, player, ObjectiveActionType.ABORT, 0.0F, at);
        }

        /** The player-gone door the event layer uses for logout, death and a dimension change. */
        void playerGone(ObjectiveInstance instance, UUID player) {
            director.componentFor(instance).onPlayerGone(instance, director, player);
        }

        RadarComponent radar(ObjectiveInstance instance) {
            return (RadarComponent) director.componentFor(instance);
        }

        InteractionSessions sessions(ObjectiveInstance instance) {
            return radar(instance).sessions();
        }

        /** The entry the server would send this player, or null once the objective is released. */
        ObjectiveUiSnapshot.Entry entry(ObjectiveInstance instance, UUID player) {
            return director.snapshotFor(player).find(instance.instanceId().toString());
        }

        /** The fact the client is keyed to: "this player is holding the wheel right now". */
        boolean holds(ObjectiveInstance instance, UUID player) {
            ObjectiveUiSnapshot.Entry entry = entry(instance, player);
            return entry != null && entry.holdingControls();
        }
    }

    @Test
    void onlyGeneratedSecondaryIsHiddenUntilEligibleSurveyThenSharedWithLateJoiner() {
        Harness h = Harness.of();
        ObjectiveInstance generated = h.director.create(radarDefinition(), 0, 100, 0,
                PlacementSource.MISSION_LAYOUT, true);
        ObjectiveInstance manual = h.create();
        UUID player = h.standAtDish(UUID.randomUUID());
        h.world.ineligible.add(player);
        assertNull(h.entry(generated, player));
        assertTrue(h.entry(manual, player) != null);
        h.world.ineligible.clear();
        h.world.positions.put(player, new double[] {45, 100, 0});
        assertNull(h.entry(generated, player));
        int before = h.director.revision();
        h.world.positions.put(player, new double[] {44, 100, 0});
        assertTrue(h.entry(generated, player) != null);
        UUID joiner = h.standAtDish(UUID.randomUUID());
        h.world.positions.put(joiner, new double[] {199, 100, 0});
        assertTrue(h.entry(generated, joiner) != null);
        assertEquals(before + 1, h.director.revision());
    }

    // ================================================================== holding

    @Nested
    @DisplayName("the wheel - taking it (sections 22, 26)")
    class Holding {

        @Test
        @DisplayName("standing at the dish does not take the wheel")
        void standingAtTheDishIsNotHolding() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());

            for (int tick = 0; tick < 20; tick++) {
                h.tick(tick);
            }
            assertFalse(h.holds(instance, player),
                    "walking up to the dish must not lock the player to it: the wheel is taken by "
                            + "pressing the key, and the movement lock is keyed to the same fact");
            assertTrue(h.sessions(instance).isEmpty());
            assertNull(h.sessions(instance).operatorId());
        }

        @Test
        @DisplayName("pressing the key takes the wheel, and the tracker says so")
        void engagingTakesTheWheel() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());

            h.interact(instance, player, 0);

            assertTrue(h.sessions(instance).holdsControls(player));
            assertEquals(player, h.sessions(instance).operatorId());
            assertTrue(h.holds(instance, player),
                    "the hold has to reach the client as the entry it already receives - that field "
                            + "is the whole input-suppression signal, and there is no second packet "
                            + "for it to disagree with");
        }

        @Test
        @DisplayName("pressing the key again while holding neither stacks nor releases")
        void engagingTwiceKeepsTheOneSession() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());

            h.interact(instance, player, 0);
            h.interact(instance, player, 1);

            assertEquals(1, h.sessions(instance).sessionCount(),
                    "a held session is refreshed, not duplicated - one player, one wheel");
            assertTrue(h.holds(instance, player));
        }

        @Test
        @DisplayName("only one player at a time holds the wheel, and only that player can steer it")
        void oneOperatorAtATime() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID first = h.standAtDish(UUID.randomUUID());
            UUID second = h.standAtDish(UUID.randomUUID());

            h.interact(instance, first, 0);
            h.interact(instance, second, 1);

            assertTrue(h.holds(instance, first), "the first player keeps the wheel");
            assertFalse(h.holds(instance, second),
                    "a second player at the same dish must not be locked to it - they were refused "
                            + "the lock, and a client that locked anyway could not walk away");
            assertEquals(first, h.sessions(instance).operatorId());
            assertFalse(h.sessions(instance).holdsControls(second),
                    "the refused player does not hold the wheel - and `holdsControls` is the only "
                            + "predicate that may grant one, because the permissive `mayOperate` it "
                            + "replaced answered true when nobody held the lock and let a steering "
                            + "keypress grab the wheel, which then froze that player's movement");

            double before = h.radar(instance).alignment().azimuth();
            assertFalse(h.action(instance, second, ObjectiveActionType.ADJUST_AZIMUTH, 1.5F, 2),
                    "steering is gated on the same session, so the refused player cannot move the "
                            + "dish either");
            assertEquals(before, h.radar(instance).alignment().azimuth(), 1e-9);
            assertTrue(h.action(instance, first, ObjectiveActionType.ADJUST_AZIMUTH, 1.5F, 3));
            assertTrue(h.radar(instance).alignment().azimuth() > before);
        }

        @Test
        @DisplayName("steering with the four keys does not cost the holder the wheel")
        void steeringKeepsTheWheel() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());
            h.interact(instance, player, 0);

            for (int i = 1; i <= 5; i++) {
                assertTrue(h.action(instance, player, ObjectiveActionType.ADJUST_AZIMUTH, 1.5F,
                        i * 10), "an adjustment while holding must still be accepted");
            }
            assertTrue(h.holds(instance, player),
                    "a player steering the dish is still holding it - releasing them on the first "
                            + "key press would make the wheel unusable");
        }

        @Test
        @DisplayName("the wheel is kept while the holder stands at the dish, tick after tick")
        void theHoldSurvivesStandingStill() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());
            h.interact(instance, player, 0);

            for (int tick = 1; tick <= 200; tick++) {
                h.tick(tick);
            }
            assertTrue(h.holds(instance, player),
                    "the session timeout is idle-based and a present operator is confirmed every "
                            + "pass; a hold that expired on its own would drop the wheel - and the "
                            + "player's movement lock - out from under somebody standing still");
        }
    }

    // ================================================================== releasing

    @Nested
    @DisplayName("the wheel - letting go (sections 26, 34, 43)")
    class Releasing {

        @Test
        @DisplayName("pressing the key again releases the wheel, and the next player can take it")
        void pressingTheKeyAgainReleases() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID first = h.standAtDish(UUID.randomUUID());
            UUID second = h.standAtDish(UUID.randomUUID());

            h.interact(instance, first, 0);
            h.release(instance, first, 1);

            assertTrue(h.sessions(instance).isEmpty());
            assertNull(h.sessions(instance).operatorId());
            assertFalse(h.holds(instance, first));

            h.interact(instance, second, 2);
            assertTrue(h.holds(instance, second),
                    "the release frees the dish for the next operator, and the hold follows it");
        }

        @Test
        @DisplayName("walking out of range releases the wheel")
        void walkingOutOfRangeReleases() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());
            h.interact(instance, player, 0);
            assertTrue(h.holds(instance, player));

            h.walkAway(player);
            h.tick(1);

            assertTrue(h.sessions(instance).isEmpty(),
                    "the pruning rule is the one release path that does not come from a key: the "
                            + "session stopped being valid");
            assertFalse(h.holds(instance, player));
        }

        @Test
        @DisplayName("dying releases the wheel")
        void dyingReleases() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());
            h.interact(instance, player, 0);

            // What the world view reports for a dead or spectating player.
            h.world().ineligible.add(player);
            h.tick(1);

            assertTrue(h.sessions(instance).isEmpty());
            assertFalse(h.holds(instance, player));
        }

        @Test
        @DisplayName("the player-gone door releases the wheel (logout and dimension change)")
        void playerGoneReleases() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());
            h.interact(instance, player, 0);

            // Logout, death and a dimension change all reach the component through this one call in
            // ObjectiveEvents.handlePlayerGone, which is why one door is enough to test.
            h.playerGone(instance, player);

            assertTrue(h.sessions(instance).isEmpty());
            assertNull(h.sessions(instance).operatorId());
            assertFalse(h.holds(instance, player),
                    "a wheel held across a logout would freeze the dish - and the returning player - "
                            + "for everybody else");
        }

        @Test
        @DisplayName("a finished objective reports no hold")
        void aFinishedObjectiveIsNotHeld() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());
            h.interact(instance, player, 0);
            assertTrue(h.holds(instance, player));

            assertTrue(h.director().debugComplete(instance, player));
            assertEquals(ObjectiveState.COMPLETED, instance.state());

            assertFalse(h.holds(instance, player),
                    "a linked dish has no wheel to hold. The session itself is left to the release "
                            + "hook - a component stops ticking once its objective leaves the live "
                            + "set - so the wire fact is qualified by the objective's state as well "
                            + "as by the session, and the client is freed either way");
        }

        @Test
        @DisplayName("releasing the objective releases the wheel and drops the entry")
        void releasingTheObjectiveReleases() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            UUID player = h.standAtDish(UUID.randomUUID());
            RadarComponent radar = h.radar(instance);
            h.interact(instance, player, 0);
            assertTrue(radar.holdsControls(player));

            assertTrue(h.director().remove(instance));

            assertTrue(radar.sessions().isEmpty(),
                    "the release hook is the last door: an objective torn down while its wheel is "
                            + "held must not leave the hold behind");
            assertNull(radar.sessions().operatorId());
            assertNull(h.entry(instance, player),
                    "and the tracker no longer carries the objective at all, so a client that "
                            + "received the release cannot still be holding it");
            assertTrue(h.director().components().isEmpty());
        }

        @Test
        @DisplayName("no release path leaves a hold behind, and the gauges come back to zero")
        void noHoldLeaks() {
            Harness h = Harness.of();
            ObjectiveInstance instance = h.create();
            RadarComponent radar = h.radar(instance);
            UUID first = h.standAtDish(UUID.randomUUID());
            UUID second = h.standAtDish(UUID.randomUUID());

            // 1. the key pressed again
            h.interact(instance, first, 0);
            assertTrue(radar.holdsControls(first));
            h.release(instance, first, 1);
            assertTrue(radar.sessions().isEmpty(), "the key again must clear the hold");

            // 2. walking out of range
            h.interact(instance, first, 2);
            assertTrue(radar.holdsControls(first));
            h.walkAway(first);
            h.tick(3);
            assertTrue(radar.sessions().isEmpty(), "walking away must clear the hold");

            // 3. dying
            h.standAtDish(first);
            h.interact(instance, first, 4);
            assertTrue(radar.holdsControls(first));
            h.world().ineligible.add(first);
            h.tick(5);
            assertTrue(radar.sessions().isEmpty(), "death must clear the hold");

            // 4. the player-gone door (logout, dimension change)
            h.standAtDish(second);
            h.interact(instance, second, 6);
            assertTrue(radar.holdsControls(second));
            h.playerGone(instance, second);
            assertTrue(radar.sessions().isEmpty(), "logout must clear the hold");

            // 5. the objective being released
            h.interact(instance, second, 7);
            assertTrue(radar.holdsControls(second));
            assertTrue(h.director().remove(instance));
            assertTrue(radar.sessions().isEmpty(), "a release must clear the hold");

            assertNull(radar.sessions().operatorId());
            assertTrue(h.director().registry().isFullyReleased());
            assertTrue(h.director().components().isEmpty());
            assertEquals(1, h.director().metrics().cleanupRuns());
            assertTrue(h.director().metrics().gaugesAreZero(),
                    "the A10 acceptance check, re-asserted here because a hold is exactly the kind "
                            + "of state that would show up as a non-zero gauge");
        }
    }
}
