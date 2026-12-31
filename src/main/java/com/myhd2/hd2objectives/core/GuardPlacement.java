package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded candidate generation for an objective guard's spawn anchor
 *.
 *
 * <p>The encounter director needs an anchor; this class proposes a small, deterministic set of
 * candidates near the objective and stops at the first one the world accepts. Three properties
 * matter and each is a work-order requirement:
 *
 * <ul>
 *   <li><b>Deterministic.</b> The candidates come from the objective's seed, so the same objective
 *       in the same mission proposes the same ring in the same order. A guard that landed
 *       somewhere odd can therefore be reproduced from the seed alone, which is what section 10
 *       asks for and what makes a reported bug replayable.</li>
 *   <li><b>Bounded and event-driven.</b> A fixed candidate count, evaluated only when a guard
 *       actually fires — never per tick. Section 45 rules out scanning blocks every tick, and a
 *       guard fires at most once per objective (section 18).</li>
 *   <li><b>Ring, not footprint.</b> Section 46 forbids unbounded terrain clearing. Guard candidates
 *       sit on a ring <i>outside</i> the objective's own footprint, so a guard never spawns inside
 *       the terminal a player is standing at, and the objective never has to clear ground for one.
 *       The world test is a read: a candidate either has standable ground or it is skipped.</li>
 * </ul>
 *
 * <p><b>Why not ask the world directly.</b> The candidate rule — how far out, in what order, how
 * many tries — is gameplay policy and belongs in the offline subset, where it can be simulated.
 * The world test (is this chunk loaded, is it standable) is the half that needs Minecraft, and it
 * arrives as a predicate, so this class holds no world reference at all (section 7).
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class GuardPlacement {

    /**
     * How far out the ring sits, in blocks.
     *
     * <p>Far enough that a guard does not materialise on top of the objective's own block, close
     * enough that it reaches the fight. POC, and the same order of magnitude the encounter
     * scheduler's clawback bands use.
     */
    public static final List<double[]> RINGS = List.of(
            new double[] {10.0, 16.0},
            new double[] {17.0, 24.0},
            new double[] {7.0, 9.0});

    /** Candidates drawn per ring before falling through to the next. */
    public static final int CANDIDATES_PER_RING = 6;

    /** Vertical offset applied to a candidate, so a guard stands on the surface not in it. */
    public static final int STAND_OFFSET = 1;

    private GuardPlacement() {
    }

    /**
     * A proposed candidate.
     *
     * @param x        block X
     * @param y        block Y (surface + {@link #STAND_OFFSET})
     * @param z        block Z
     * @param ring     which ring it came from; > 0 means a closer fallback band was needed
     * @param distance horizontal distance from the objective anchor
     */
    public record Candidate(int x, int y, int z, int ring, double distance) {
        /** The {@code "x y z"} form used in the log line and the guard metrics. */
        public String describe() {
            return x + " " + y + " " + z + " (ring " + ring + ", "
                    + String.format(java.util.Locale.ROOT, "%.1f", distance) + "m)";
        }
    }

    /**
     * Generates the candidate list.
     *
     * <p>Every candidate is offset <b>upward</b> by {@link #STAND_OFFSET} from the anchor's Y. The
     * caller is expected to resolve the actual surface; the offset exists so that a caller which
     * does not have a heightmap (the offline simulation) still gets a plausible position rather
     * than one buried in the floor.
     *
     * @param seed       the objective seed; the same seed always yields the same list
     * @param anchorX    objective anchor X
     * @param anchorY    objective anchor Y
     * @param anchorZ    objective anchor Z
     * @param maxResults hard cap on the returned list; keeps the caller's loop bounded even if a
     *                   ring is widened later
     */
    public static List<Candidate> generate(long seed, int anchorX, int anchorY, int anchorZ,
                                           int maxResults) {
        if (maxResults <= 0) {
            return List.of();
        }
        List<Candidate> out = new ArrayList<>(Math.min(maxResults, RINGS.size()
                * CANDIDATES_PER_RING));
        long salt = 0x4755415244L;
        for (int ring = 0; ring < RINGS.size() && out.size() < maxResults; ring++) {
            double[] band = RINGS.get(ring);
            double min = band[0];
            double span = Math.max(0.0, band[1] - band[0]);
            // A fixed angular stride plus a seeded rotation: the six candidates of a ring are
            // spread evenly (no clustering, which is what a purely random angle gives you) while
            // the whole ring still rotates with the seed (so two objectives do not stack guards on
            // the same six compass points).
            double rotation = ObjectiveSeed.unit(seed, salt + ring) * (Math.PI * 2.0);
            for (int i = 0; i < CANDIDATES_PER_RING && out.size() < maxResults; i++) {
                double angle = rotation + (Math.PI * 2.0 * i) / CANDIDATES_PER_RING;
                double distance = min + ObjectiveSeed.unit(seed, salt + ring * 16L + i) * span;
                int x = (int) Math.floor(anchorX + 0.5 + Math.cos(angle) * distance);
                int z = (int) Math.floor(anchorZ + 0.5 + Math.sin(angle) * distance);
                out.add(new Candidate(x, anchorY + STAND_OFFSET, z, ring, distance));
            }
            salt += 0x1000L;
        }
        return out;
    }

    /**
     * Picks the first candidate a caller accepts.
     *
     * <p>The predicate is the world test. Returning the first acceptance — rather than scoring all
     * of them — is what keeps the search bounded: at most {@code RINGS * CANDIDATES_PER_RING}
     * world queries, and in practice one or two.
     *
     * @param accepts asked about each candidate in order; must be cheap and side-effect free
     * @return the accepted candidate, or null when the world refused every one
     */
    public static Candidate select(List<Candidate> candidates,
                                   java.util.function.Predicate<Candidate> accepts) {
        if (candidates == null || accepts == null) {
            return null;
        }
        for (Candidate candidate : candidates) {
            if (accepts.test(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * The anchor to use when the world refused every candidate.
     *
     * <p>Deliberately <b>not</b> null. A guard request that produces nothing is a silently missing
     * fight — the exact failure the  live-test round spent time chasing on patrols. Falling back
     * to the objective's own anchor puts the encounter somewhere the player will see it, and the
     * caller records that the fallback happened so the log and the metrics say so.
     */
    public static Candidate fallback(int anchorX, int anchorY, int anchorZ) {
        return new Candidate(anchorX, anchorY + STAND_OFFSET, anchorZ, -1, 0.0);
    }
}
