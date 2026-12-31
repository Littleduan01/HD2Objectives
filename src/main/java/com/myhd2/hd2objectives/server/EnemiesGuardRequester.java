package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2enemies.combat.director.CompositionSpawnService;
import com.myhd2.hd2enemies.combat.director.EncounterScheduler;
import com.myhd2.hd2enemies.combat.director.SpawnSource;
import com.myhd2.hd2enemies.combat.director.TerminidCombatDirector;
import com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors;
import com.myhd2.hd2enemies.combat.encounter.EncounterType;
import com.myhd2.hd2objectives.core.GuardPlacement;
import com.myhd2.hd2objectives.core.GuardTrigger;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;

/**
 * The objective guard bridge into .
 *
 * <p>This class is the <b>entire</b> interface between the objective framework and the enemy
 * runtime. Section 19 is the reason it is this small: an objective guard is a scripted encounter,
 * and anything a Terminid calls for itself keeps going through HD2Enemies' own caller → breach
 * path. There is no enemy type, no species, no budget arithmetic and no group handling anywhere in
 * this file — the framework says "please place an encounter of this profile here with this budget
 * and this seed", and the director answers.
 *
 * <p><b>Why a separate class and not a method on the director.</b> Section 57 lists "build a second
 * enemy spawn system" as an immediate STOP condition, and the cheapest way to make that condition
 * auditable is for the whole cross-module surface to be one file with one method that calls exactly
 * one HD2Enemies entry point.
 *
 * <p><b>Compile-time dependency, runtime optionality.</b> HD2Objectives declares HD2Enemies as a
 * required mod, so this class is always loadable. The call is still wrapped defensively: a guard
 * request failing must cost the objective its fight, not the mission its tick.
 */
public final class EnemiesGuardRequester implements MissionObjectiveDirector.GuardRequester {

    private final ServerLevel level;

    public EnemiesGuardRequester(ServerLevel level) {
        this.level = level;
    }

    /**
     * Asks the encounter director for one objective guard.
     *
     * <p>Routes through {@link EncounterScheduler#spawnEncounter} — the stable entry point
     * reserved for this task, and the reason no spawning code needed to
     * change on either side.
     *
     * <p>{@code registerAsAutomaticPatrol} stays false (via the five-argument overload): an
     * objective guard is not a patrol, and registering it as one would let the patrol recycle sweep
     * despawn a fight the objective is still waiting on. HD2Enemies' own javadoc for the
     * six-argument overload states exactly this.
     */
    @Override
    public boolean requestGuard(String profile, int budget, long seed,
                                GuardPlacement.Candidate anchor, ObjectiveInstance instance,
                                GuardTrigger trigger) {
        EncounterType type = resolveProfile(profile);
        if (type == null) {
            HD2Objectives.logger().warn(
                    "[HD2Objectives] guard profile \"{}\" is not a known encounter type; the "
                            + "guard for {} was not requested", profile, instance.definitionId());
            return false;
        }
        // `of`, not `peek`. This is the whole bug this line used to be.
        //
        // `TerminidCombatDirectors` exposes two accessors and they differ in exactly the way that
        // matters here:
        //
        //     of(level)   - computeIfAbsent: creates the world's director if it has none
        //     peek(level) - get: returns null when the world has none
        //
        // The director is created LAZILY - by the first thing that needs it - and nothing in the
        // mission-start path asks for one. So an objective whose guard fires before any enemy
        // activity in that world found `peek` returning null, logged "no combat director ... the
        // guard was skipped", and gave up. Live evidence, from the first real play session:
        //
        //     [HD2Objectives] no combat director for minecraft:mission_45c148b2
        //                     - the guard for hd2objectives:radar_station was skipped
        //     metrics: guardRequested=1 guardSpawned=0
        //
        // The objective was working exactly as specified; it was asking the wrong question. A guard
        // IS the first thing that needs the director, so it is the thing that must create it.
        //
        // What is deliberately still not done: creating a director for a world that is not a mission
        // world. `TerminidCombatDirectors.of` owns that decision (it checks the `mission_` world-name
        // prefix and the context provider), and second-guessing it here would be the second
        // implementation section 57 forbids.
        // The guard goes in a mission world or nowhere. Checked here, before asking anybody to
        // build anything, because `TerminidCombatDirectors.of` deliberately does NOT refuse a
        // non-mission world - it builds a director with a null context and leaves the judgement to
        // its caller. Asking for a director in the lobby would therefore succeed and then sit there
        // ticking for a world that will never fight.
        if (!ObjectiveDirectors.isMissionWorld(level)) {
            HD2Objectives.logger().info(
                    "[HD2Objectives] {} is not a mission world - the guard for {} was skipped",
                    level.dimension().location(), instance.definitionId());
            return false;
        }
        TerminidCombatDirector director;
        try {
            director = TerminidCombatDirectors.of(level);
        } catch (RuntimeException e) {
            // A world that cannot host encounters at all still must not take the objective down
            // with it: the guard is an addition to the objective, not a precondition for it.
            HD2Objectives.logger().warn(
                    "[HD2Objectives] could not obtain a combat director for {} - the guard for {} "
                            + "was skipped: {}", level.dimension().location(),
                    instance.definitionId(), e.toString());
            return false;
        }
        if (director == null) {
            // Unreachable against the current  implementation, which always returns a director.
            // Kept because the alternative is a null dereference on the next line if that ever
            // changes, and one branch is cheaper than the outage.
            HD2Objectives.logger().warn(
                    "[HD2Objectives] the encounter director registry returned no director for {} - "
                            + "the guard for {} was skipped",
                    level.dimension().location(), instance.definitionId());
            return false;
        }
        try {
            CompositionSpawnService.Placement placement = director.spawnEncounter(type,
                    new Vec3(anchor.x() + 0.5, anchor.y(), anchor.z() + 0.5), budget, seed,
                    SpawnSource.MISSION);
            if (!placement.placed()) {
                // `refusalReason` is the string the director already builds for exactly this
                // question ("the planner refused: ...", "the runtime budget is full", "no standable
                // ground"). Reusing it rather than re-deriving a reason is what keeps one answer to
                // "why did nothing spawn" in the codebase.
                HD2Objectives.logger().info(
                        "[HD2Objectives] guard for {} was refused by the encounter director "
                                + "({} @ {}): {}", instance.definitionId(), type.encounterId(),
                        anchor.describe(), placement.refusalReason());
                return false;
            }
            HD2EnemiesLog.guardPlaced(instance, trigger, type, anchor, placement);
            return true;
        } catch (RuntimeException e) {
            HD2Objectives.logger().warn("[HD2Objectives] guard request threw for {}: {}",
                    instance.definitionId(), e.toString());
            return false;
        }
    }

    /**
     * Maps a definition's {@code guardProfile} string onto an encounter type.
     *
     * <p>Matched against {@link EncounterType#encounterId()} rather than by enum name so a
     * definition file names the profile the director actually registers — {@code
     * "hd2enemies:objective_guard"} — and a typo produces "unknown profile" instead of silently
     * selecting a different encounter.
     */
    public static EncounterType resolveProfile(String profile) {
        if (profile == null || profile.isBlank()) {
            return null;
        }
        String normalized = profile.trim().toLowerCase(Locale.ROOT);
        for (EncounterType type : EncounterType.values()) {
            if (type.encounterId().equals(normalized)
                    || type.encounterId().endsWith(":" + normalized)) {
                return type;
            }
        }
        return null;
    }

    /** Kept separate so the log line lives next to the call that produces it. */
    private static final class HD2EnemiesLog {
        private HD2EnemiesLog() {
        }

        static void guardPlaced(ObjectiveInstance instance, GuardTrigger trigger, EncounterType type,
                                GuardPlacement.Candidate anchor,
                                CompositionSpawnService.Placement placement) {
            HD2Objectives.logger().info(
                    "[HD2Objectives] guard for {} fired on {} - {} at {} (planned={} "
                            + "placed={} cost={})",
                    instance.definitionId(), trigger.id(), type.encounterId(),
                    anchor.describe(), placement.accounting().plannedEntities(),
                    placement.accounting().placedEntities(),
                    placement.accounting().placedCost());
        }
    }
}
