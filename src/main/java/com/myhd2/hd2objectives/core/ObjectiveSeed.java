package com.myhd2.hd2objectives.core;

/**
 * Deterministic objective seeds.
 *
 * <pre>
 * objectiveSeed = mix64(missionSeed, objectiveSerial, definitionId, anchor)
 * </pre>
 *
 * <p>Every value that has to be reproducible is derived from these integers and nothing else:
 * the radar's target direction (section 23), the nest's node health jitter (section 28) and the
 * seed handed to the encounter director when a guard is requested (section 18). No wall clock, no
 * {@code java.util.Random}, no iteration order — a bug reported with a mission seed and an
 * objective serial can be replayed exactly, offline, in the simulation.
 *
 * <p><b>Constants match {@code com.myhd2.hd2enemies.combat.encounter.EncounterSeed}.</b> Both
 * use the SplitMix64 finalizer with the same golden-ratio increment. They are written out twice
 * rather than shared because the dependency direction is one-way
 * ({@code HD2Objectives -> HD2Enemies}), and HD2Enemies must not learn about objectives. The
 * duplication is checked by {@code ObjectiveSelfTest}: the two implementations are asserted to
 * produce identical output for identical input, so a future edit to either constant fails the
 * build instead of silently making objective replays diverge from encounter replays.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveSeed {

    /** Golden-ratio increment of SplitMix64. Must equal {@code EncounterSeed.GAMMA}. */
    public static final long GAMMA = 0x9E3779B97F4A7C15L;

    /** Second SplitMix64 multiplier. Must equal the one in {@code EncounterSeed.mix64}. */
    private static final long MIX_A = 0xBF58476D1CE4E5B9L;

    /** Third SplitMix64 multiplier. Must equal the one in {@code EncounterSeed.mix64}. */
    private static final long MIX_B = 0x94D049BB133111EBL;

    /** Used when the mission layer supplied no seed at all (a non-mission world). */
    public static final long NO_MISSION_SEED = 0x484432454E454D59L;

    private ObjectiveSeed() {
    }

    /** The SplitMix64 finalizer: one input bit changes every output bit. */
    public static long mix64(long value) {
        long z = value + GAMMA;
        z = (z ^ (z >>> 30)) * MIX_A;
        z = (z ^ (z >>> 27)) * MIX_B;
        return z ^ (z >>> 31);
    }

    /**
     * A stable 64-bit hash of a definition id.
     *
     * <p>Hand-rolled rather than {@code String.hashCode()}: the JDK's string hash is specified,
     * but it is 32 bits and pathological for the short, similarly-prefixed ids this project uses
     * ({@code hd2objectives:terminal_upload} and {@code hd2objectives:terminal_uplink} would land
     * close together). A 64-bit FNV-1a over UTF-8 bytes spreads them.
     */
    public static long idHash(String definitionId) {
        if (definitionId == null || definitionId.isEmpty()) {
            return 0L;
        }
        long hash = 0xCBF29CE484222325L;
        byte[] bytes = definitionId.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (byte b : bytes) {
            hash ^= (b & 0xFFL);
            hash *= 0x100000001B3L;
        }
        return mix64(hash);
    }

    /**
     * Whole-block anchor hash. Non-finite coordinates collapse to a fixed value, never NaN.
     *
     * <p>Flooring means an anchor passed as {@code 12.0001} and one passed as {@code 12.4} share
     * a seed, which is what makes a seed printed in a log line reproducible from the on-screen
     * coordinates a player reports.
     */
    public static long anchorHash(double x, double y, double z) {
        long bx = Double.isFinite(x) ? (long) Math.floor(x) : 0L;
        long by = Double.isFinite(y) ? (long) Math.floor(y) : 0L;
        long bz = Double.isFinite(z) ? (long) Math.floor(z) : 0L;
        long h = mix64(bx * GAMMA);
        h = mix64(h ^ (by * 0xC2B2AE3D27D4EB4FL));
        h = mix64(h ^ (bz * 0x165667B19E3779F9L));
        return h;
    }

    /**
     * The objective seed.
     *
     * @param missionSeed     the mission's seed; {@link #NO_MISSION_SEED} when there is none
     * @param objectiveSerial monotonically increasing per mission registry; 0 for the first
     * @param definitionId    the definition id, e.g. {@code hd2objectives:terminal_upload}
     * @param anchorX         anchor X; only the whole block matters
     * @param anchorY         anchor Y
     * @param anchorZ         anchor Z
     */
    public static long of(long missionSeed, long objectiveSerial, String definitionId,
                          double anchorX, double anchorY, double anchorZ) {
        long h = mix64(missionSeed ^ idHash(definitionId));
        h = mix64(h ^ (objectiveSerial * GAMMA));
        return mix64(h ^ anchorHash(anchorX, anchorY, anchorZ));
    }

    /**
     * The seed handed to the encounter director for a guard (section 18).
     *
     * <p>Keyed by trigger so the same objective triggering <i>different</i> triggers gets
     * different rosters, while the same trigger requested twice (a duplicate packet, a retried
     * call) asks for the identical encounter. Idempotency at the spawn layer and determinism at
     * the seed layer are two independent defences against a double guard, and the work order asks
     * for both.
     *
     * @param attempt reserved for a deliberately different roster on a retry;
     *                pass {@code 0} for the first and only attempt this task makes
     */
    public static long guardSeed(long objectiveSeed, String triggerName, int attempt) {
        long h = mix64(objectiveSeed ^ idHash(triggerName));
        return mix64(h ^ (attempt * GAMMA));
    }

    /**
     * A bounded pseudo-random value in {@code [0, bound)} derived from a seed.
     *
     * <p>Designed to be used as {@code value = derive(seed, salt, 1000)} and then divided, so no
     * caller needs a mutable RNG whose state could drift between a restart and a replay. Returns
     * 0 for a non-positive bound rather than throwing: a zero-width range is a data question, not
     * a crash.
     */
    public static long derive(long seed, long salt, long bound) {
        if (bound <= 0) {
            return 0L;
        }
        long mixed = mix64(seed ^ (salt * GAMMA));
        return Math.floorMod(mixed, bound);
    }

    /** A unit-interval double in {@code [0, 1)} derived from a seed. */
    public static double unit(long seed, long salt) {
        long mixed = mix64(seed ^ (salt * GAMMA));
        // 53 significant bits, the same contract Math.random documents.
        return (mixed >>> 11) * 0x1.0p-53;
    }
}
