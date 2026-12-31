package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.data.ObjectiveDefinitionRegistry;
import com.myhd2.hd2objectives.data.ObjectiveDefinitionLoader;
import com.myhd2.hd2objectives.core.ObjectiveSeed;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The per-level director registry.
 *
 * <p>Mirrors the shape  chose for the combat director and for the same reasons: no
 * static global state, one director per {@link ServerLevel}, and a level's director lives and dies
 * with the level. A mission world that unloads takes its objectives with it, and a second mission
 * cannot see the first one's instances.
 *
 * <p><b>Mission identity comes from the world name.</b> Mission worlds are named
 * {@code mission_<id>}, which is the only mission fact a mod can read without talking to another
 * process. Rather than reconstruct a UUID from a short suffix — the bug HD2Enemies already hit and
 * documented, where a padded short form produced a malformed UUID and left the mission id null
 * forever — a name-based UUID is derived. It is stable across restarts of the same world, which is
 * what section 10 needs from a mission seed.
 *
 * <p><b>Three cleanup routes, deliberately redundant.</b> A world unload event, a server-stopping
 * event, and a per-tick reap against the live level list. Mission worlds are torn down through
 * Bukkit's {@code unloadWorld}, which is a CraftBukkit path whose NeoForge unload event is not ours
 * to guarantee; the reap is what makes "a deleted mission world leaves nothing behind" true whether
 * or not that event fires (section 34, section 50 A8).
 */
public final class ObjectiveDirectors {

    /** Prefix used by the mission world manager. Must match HD2Enemies'. */
    public static final String MISSION_WORLD_PREFIX = "mission_";

    private static final Map<ResourceKey<Level>, MissionObjectiveDirector> DIRECTORS =
            new HashMap<>();

    /** Players currently in an interaction, so a snapshot can be sent when one opens. */
    private static int reapCounter;

    private ObjectiveDirectors() {
    }

    // ------------------------------------------------------------------ lookup

    /** The director for a level, creating one when the level is a mission world. */
    public static MissionObjectiveDirector of(ServerLevel level) {
        if (level == null || !isMissionWorld(level)) {
            return null;
        }
        return DIRECTORS.computeIfAbsent(level.dimension(), key -> create(level));
    }

    private static MissionObjectiveDirector create(ServerLevel level) {
        UUID missionId = missionIdFor(level);
        long seed = GeneratedMissionObjectives.seed(level, ObjectiveSeed.mix64(EncounterSeedCompat.fromMissionId(missionId)));
        MissionObjectiveDirector director = new MissionObjectiveDirector(missionId, seed,
                ServerObjectiveHooks.worldKeyOf(level), new LevelWorldView(level),
                new EnemiesGuardRequester(level));
        HD2Objectives.logger().info(
                "[HD2Objectives] objective director created for {} (mission={} seed={})",
                level.dimension().location(),
                missionId == null ? "-" : missionId.toString().substring(0, 8), seed);
        return director;
    }

    /** The existing director for a level, or null. Never creates one. */
    public static MissionObjectiveDirector peek(ServerLevel level) {
        return level == null ? null : DIRECTORS.get(level.dimension());
    }

    /** The director responsible for a player, or null when they are not in a mission world. */
    public static MissionObjectiveDirector forPlayer(ServerPlayer player) {
        if (player == null || !(player.level() instanceof ServerLevel level)) {
            return null;
        }
        return of(level);
    }

    /** Every live director. Used by the shutdown and reap paths. */
    public static List<MissionObjectiveDirector> all() {
        return new ArrayList<>(DIRECTORS.values());
    }

    public static int count() {
        return DIRECTORS.size();
    }

    /** The loaded definition registry. Read through the director-free path for commands. */
    public static ObjectiveDefinitionRegistry definitions() {
        return ObjectiveDefinitionLoader.current();
    }

    // ------------------------------------------------------------------ identity

    /** True when a level's name marks it as a mission world. */
    public static boolean isMissionWorld(ServerLevel level) {
        return level != null && missionIdFor(level) != null;
    }

    /**
     * The mission id for a level, derived from its name.
     *
     * <p>A name-based UUID rather than a parsed one: {@code mission_3f2a} carries a short id, not a
     * full UUID, and an earlier attempt in this project to pad the short form produced a string
     * {@code UUID.fromString} rejected — silently, leaving the mission id null for the life of the
     * server. This cannot fail: any non-empty suffix yields a stable UUID.
     */
    public static UUID missionIdFor(ServerLevel level) {
        if (level == null) {
            return null;
        }
        String path = level.dimension().location().getPath();
        if (!path.startsWith(MISSION_WORLD_PREFIX)) {
            return null;
        }
        String raw = path.substring(MISSION_WORLD_PREFIX.length());
        if (raw.isEmpty()) {
            return null;
        }
        UUID generated = GeneratedMissionObjectives.missionId(level);
        if (generated != null) return generated;
        // Namespaced by this mod so an objective mission id and an encounter mission id for the
        // same world are the same value only if both derive it the same way. HD2Enemies derives it
        // from "hd2enemies:<raw>"; deliberate difference documented in the report, because the two
        // ids are compared only within their own module.
        return UUID.nameUUIDFromBytes(
                ("hd2objectives:" + raw).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ tick and cleanup

    /**
     * Drives every director and reaps orphans.
     *
     * <p>Called from the server tick. Cheap when there is nothing to do: a director with no live
     * objectives returns after one empty-list check, and the reap is a comparison against the
     * server's level list (which is tiny).
     */
    public static void tickAll(Iterable<ServerLevel> levels) {
        for (ServerLevel level : levels) {
            MissionObjectiveDirector director = DIRECTORS.get(level.dimension());
            if (director==null && level.players().isEmpty() && level.getServer().getTickCount()%4==0
                    && GeneratedMissionObjectives.preflight(level)) director=peek(level);
            if (director == null && !level.players().isEmpty() && GeneratedMissionObjectives.missionId(level) != null) {
                director = of(level);
            }
            if (director == null) {
                // Only create for mission worlds, and only when a caller has already decided this
                // world runs objectives. Creation on every tick for every world would put a
                // director (and its registry) on the lobby.
                continue;
            }
            director.prepareGeneratedObjectives(level);
            director.tick();
        }
        if ((++reapCounter & 0x3F) == 0) {
            reapUnloaded(levels);
        }
    }

    /** Closes and forgets a level's director. Called on world unload and mission end. */
    public static void closeFor(ServerLevel level) {
        MissionObjectiveDirector director = level == null ? null : DIRECTORS.remove(
                level.dimension());
        if (director != null) {
            director.close();
            HD2Objectives.logger().info("[HD2Objectives] objective director released for {}",
                    level.dimension().location());
        }
    }

    /** Last-resort shutdown. */
    public static void closeAll() {
        List<MissionObjectiveDirector> all = new ArrayList<>(DIRECTORS.values());
        DIRECTORS.clear();
        for (MissionObjectiveDirector director : all) {
            director.close();
        }
    }

    /**
     * Releases directors whose level is gone (section 34, section 50 A8).
     *
     * <p>The backstop for the same reason HD2Enemies has one: a mission world deleted through
     * {@code unloadWorld} may never fire the NeoForge unload event, and a director left behind
     * would hold its objectives, their components and their markers for the life of the server.
     *
     * @return how many directors were released
     */
    public static int reapUnloaded(Iterable<ServerLevel> liveLevels) {
        if (DIRECTORS.isEmpty()) {
            return 0;
        }
        Set<ResourceKey<Level>> alive = new java.util.HashSet<>();
        for (ServerLevel level : liveLevels) {
            alive.add(level.dimension());
        }
        List<ResourceKey<Level>> orphaned = null;
        for (ResourceKey<Level> key : DIRECTORS.keySet()) {
            if (!alive.contains(key)) {
                if (orphaned == null) {
                    orphaned = new ArrayList<>();
                }
                orphaned.add(key);
            }
        }
        if (orphaned == null) {
            return 0;
        }
        for (ResourceKey<Level> key : orphaned) {
            MissionObjectiveDirector director = DIRECTORS.remove(key);
            if (director != null) {
                HD2Objectives.logger().info(
                        "[HD2Objectives] releasing orphaned objective director for {}",
                        key.location());
                director.close();
            }
        }
        return orphaned.size();
    }

    /** True when no director is registered — the post-cleanup acceptance check. */
    public static boolean isEmpty() {
        return DIRECTORS.isEmpty();
    }

    /** Players near an objective, for the marker-distance pass. */
    public static List<ServerPlayer> playersIn(ServerLevel level) {
        return level == null ? List.of() : level.players();
    }

    /** True when a position is in a loaded chunk. Never loads one. */
    public static boolean isLoaded(ServerLevel level, int x, int z) {
        return level != null && level.getChunkSource().hasChunk(x >> 4, z >> 4);
    }

    /** True when a position has standing room: solid below, clear at and above. */
    public static boolean isStandable(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !isLoaded(level, pos.getX(), pos.getZ())) {
            return false;
        }
        BlockPos below = pos.below();
        if (level.getBlockState(below).getCollisionShape(level, below).isEmpty()) {
            return false;
        }
        if (!level.getFluidState(pos).isEmpty()) {
            return false;
        }
        return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getBlockState(pos.above()).getCollisionShape(level, pos.above())
                .isEmpty();
    }

    /** Drops a component's static-free state on a full shutdown. Test/backstop only. */
    public static int releaseAllObjectives() {
        int released = 0;
        for (MissionObjectiveDirector director : new ArrayList<>(DIRECTORS.values())) {
            released += director.releaseAll();
        }
        DIRECTORS.clear();
        return released;
    }

    /**
     * Creates an objective from a definition id at a position.
     *
     * <p>The single creation entry point for the command and for the future mission layout pass.
     * Returns null with a log line when the definition is unknown, the world is not a mission world,
     * or the registry is full — never an exception, because a mission layout pass creating sixty
     * objectives must not be able to take the server down.
     */
    public static ObjectiveInstance create(ServerLevel level, String definitionId, int x, int y,
                                           int z,
                                           com.myhd2.hd2objectives.core.PlacementSource source,
                                           boolean dormant) {
        MissionObjectiveDirector director = of(level);
        if (director == null) {
            return null;
        }
        com.myhd2.hd2objectives.core.ObjectiveDefinition definition =
                definitions().get(definitionId);
        if (definition == null) {
            return null;
        }
        return director.create(definition, x, y, z, source, dormant);
    }

    /**
     * A compatibility shim for the mission seed.
     *
     * <p>The encounter seed derivation lives in HD2Enemies and is duplicated here in
     * {@link ObjectiveSeed} — checked equal by the self-test. Calling through this shim keeps the
     * production path using the same function the test compares, so a change to either copy fails
     * the build rather than silently making objective replays diverge from encounter replays.
     */
    private static final class EncounterSeedCompat {
        private EncounterSeedCompat() {
        }

        static long fromMissionId(UUID missionId) {
            if (missionId == null) {
                return ObjectiveSeed.NO_MISSION_SEED;
            }
            return com.myhd2.hd2enemies.combat.encounter.EncounterSeed.fromMissionId(missionId);
        }
    }
}
