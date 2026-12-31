package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * The three per-type parameter blocks.
 *
 * <p>Section 6 is explicit: "radarAngle / uploadDuration / nestCount must not be scattered across
 * Java if/else". They live in these records, are produced by the definition loader, and are read
 * by exactly one component each. A definition whose {@code type} does not match its config is
 * rejected at load time rather than at first use — which matters, because the alternative is
 * discovering the mismatch when a player is standing at the objective.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveTypeConfig {

    private ObjectiveTypeConfig() {
    }

    /**
     * A safe default for a config block that a definition omitted entirely.
     *
     * <p>Returning a real config rather than null keeps every reader free of null checks, and the
     * values are the ones a validator accepts, so a half-written definition still loads and then
     * says so in the log.
     */
    public static Object defaultFor(ObjectiveType type) {
        return switch (type) {
            case TERMINAL_UPLOAD -> TerminalConfig.DEFAULT;
            case RADAR_STATION -> RadarConfig.DEFAULT;
            case TERMINID_NEST -> NestConfig.DEFAULT;
        };
    }

    // ------------------------------------------------------------------ terminal

    /**
     * Terminal upload parameters (sections 20, 21).
     *
     * @param uploadSeconds          how long a full upload takes with one legal operator present
     * @param verifySeconds          the {@code VERIFYING} hold after the bar fills; 0 skips it
     * @param interactionRadius      how close a player must be to start or continue
     * @param activationRadius       how close a player must be for the objective to become ACTIVE
     * @param progressRatePerTick    pre-computed rate, so the tick loop never divides
     * @param verifyHoldTicks        pre-computed hold, for the same reason
     * @param guardThresholdPercent  the progress percentage that fires
     *                               {@code ON_PROGRESS_THRESHOLD}; 0 when unused
     * @param pauseWhenEmpty         true = leave pauses (required by section 20); false = a
     *                               deliberately harsher variant, allowed by data
     * @param playersStackProgress   false = multiplayer does not upload faster (section 20)
     */
    public record TerminalConfig(double uploadSeconds, double verifySeconds,
                                 double interactionRadius, double activationRadius,
                                 double progressRatePerTick, int verifyHoldTicks,
                                 int guardThresholdPercent, boolean pauseWhenEmpty,
                                 boolean playersStackProgress) {

        /**
         * The fallback for a definition that omits {@code typeConfig} entirely.
         *
         * <p>{@code uploadSeconds = 40} and the rate derived from it are HD2's own numbers for the
         * upload objective (helldivers.wiki.gg/wiki/Upload_Escape_Pod_Data: "The upload will take 40
         * seconds"), matching the shipped {@code terminal_upload.json}. Before 2026-10-03 this said
         * 20 s and was marked POC; the duration is now sourced and the two places agree.
         *
         * <p>The radii stay POC: 4 blocks of reach for the console itself. HD2 uses one 30 m radius
         * for both "the stratagem is offered here" and "the upload keeps running", while MyHD2
         * splits those into {@code activationRadius} (30, taken from HD2) and
         * {@code interactionRadius} (4, the physical console). See the divergence note in the
         * data-upload report.
         */
        public static final TerminalConfig DEFAULT =
                new TerminalConfig(40.0, 2.0, 4.0, 12.0, 100.0 / 800.0, 40, 50, true, false);

        public TerminalConfig {
            if (!(uploadSeconds > 0.0)) {
                throw new IllegalArgumentException("uploadSeconds must be positive but was "
                        + uploadSeconds);
            }
            if (verifySeconds < 0.0) {
                throw new IllegalArgumentException("verifySeconds must not be negative");
            }
            if (!(interactionRadius > 0.0)) {
                throw new IllegalArgumentException("interactionRadius must be positive");
            }
            if (!(activationRadius > 0.0)) {
                throw new IllegalArgumentException("activationRadius must be positive");
            }
            if (activationRadius < interactionRadius) {
                throw new IllegalArgumentException("activationRadius (" + activationRadius
                        + ") must not be smaller than interactionRadius (" + interactionRadius
                        + "): an objective you can reach but never activate is unusable");
            }
            if (!(progressRatePerTick > 0.0)) {
                throw new IllegalArgumentException("progressRatePerTick must be positive");
            }
            if (verifyHoldTicks < 0) {
                throw new IllegalArgumentException("verifyHoldTicks must not be negative");
            }
            if (guardThresholdPercent < 0 || guardThresholdPercent > 100) {
                throw new IllegalArgumentException("guardThresholdPercent must be 0..100 but was "
                        + guardThresholdPercent);
            }
        }
    }

    // ------------------------------------------------------------------ radar

    /**
     * Radar station parameters (sections 22-26).
     *
     * @param targetSource            how the target direction is obtained; see {@link TargetSource}
     * @param debugTargetAzimuth      used when {@code targetSource == DEBUG_VECTOR}
     * @param debugTargetElevation    used when {@code targetSource == DEBUG_VECTOR}
     * @param toleranceDegrees        the alignment window on both axes
     * @param holdTicks               ticks the alignment must survive before the link is made
     * @param stepDegrees             how far one accepted adjust packet moves the axis
     * @param maxStepDegrees          hard bound on an incoming adjust value (section 15)
     * @param minElevation            lower mechanical limit
     * @param maxElevation            upper mechanical limit
     * @param maxOperators            section 26: single active operator lock in the first version
     * @param operatorTimeoutTicks    idle ticks after which the lock is released
     * @param adjustsPerSecond        rate limit for continuous input (section 16)
     * @param minTargetElevation      lowest elevation a derived target may land on
     * @param maxTargetElevation      highest elevation a derived target may land on
     * @param requireConfirm          true = {@code CONFIRM} is needed after the hold completes
     */
    public record RadarConfig(TargetSource targetSource, double debugTargetAzimuth,
                              double debugTargetElevation, double toleranceDegrees,
                              int holdTicks, double stepDegrees, double maxStepDegrees,
                              double minElevation, double maxElevation, int maxOperators,
                              int operatorTimeoutTicks, int adjustsPerSecond,
                              double minTargetElevation, double maxTargetElevation,
                              boolean requireConfirm) {

        /** Where the dish is being pointed (section 23). */
        public enum TargetSource {
            /**
             * Derived from the mission and objective seeds. The default: 's Super
             * Destroyer does not exist yet, and section 23 forbids hardcoding a Destroyer entity
             * to work around that.
             */
            MISSION_SEED,
            /** A fixed vector from the definition. Debug-friendly and replayable. */
            DEBUG_VECTOR;

            public static TargetSource parse(String raw, TargetSource fallback) {
                if (raw == null || raw.isBlank()) {
                    return fallback;
                }
                try {
                    return valueOf(raw.trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("unknown radar targetSource \"" + raw
                            + "\" (expected mission_seed or debug_vector)");
                }
            }
        }

        /** POC: 6° window held for 2 s, 1.5°/packet, 20 packets/s. All values are placeholders. */
        public static final RadarConfig DEFAULT = new RadarConfig(
                TargetSource.MISSION_SEED, 0.0, 45.0,
                6.0, 40, 1.5, 5.0,
                -20.0, 85.0, 1, 600, 20,
                5.0, 80.0, false);

        public RadarConfig {
            if (targetSource == null) {
                throw new IllegalArgumentException("radar targetSource is required");
            }
            if (!(toleranceDegrees >= 0.0)) {
                throw new IllegalArgumentException("toleranceDegrees must not be negative");
            }
            if (holdTicks < 0) {
                throw new IllegalArgumentException("holdTicks must not be negative");
            }
            if (!(stepDegrees > 0.0)) {
                throw new IllegalArgumentException("stepDegrees must be positive");
            }
            if (!(maxStepDegrees >= stepDegrees)) {
                throw new IllegalArgumentException("maxStepDegrees (" + maxStepDegrees
                        + ") must be at least stepDegrees (" + stepDegrees
                        + "); otherwise every legitimate packet is rejected as out of range");
            }
            if (!(minElevation < maxElevation)) {
                throw new IllegalArgumentException("minElevation must be below maxElevation");
            }
            if (minElevation < AngleMath.MIN_ELEVATION || maxElevation > AngleMath.MAX_ELEVATION) {
                throw new IllegalArgumentException("elevation limits must stay inside ["
                        + AngleMath.MIN_ELEVATION + ", " + AngleMath.MAX_ELEVATION + "]");
            }
            if (maxOperators < 1) {
                throw new IllegalArgumentException("maxOperators must be at least 1");
            }
            if (operatorTimeoutTicks < 0) {
                throw new IllegalArgumentException("operatorTimeoutTicks must not be negative");
            }
            if (adjustsPerSecond < 1) {
                throw new IllegalArgumentException("adjustsPerSecond must be at least 1; "
                        + "0 would silently freeze the dish and read as a broken client");
            }
            if (!(minTargetElevation <= maxTargetElevation)) {
                throw new IllegalArgumentException(
                        "minTargetElevation must not exceed maxTargetElevation");
            }
        }

        /** Degrees of adjustment one accepted packet may apply, already bounded. */
        public double clampedStep(double requested) {
            if (!Double.isFinite(requested)) {
                return 0.0;
            }
            return Math.max(-maxStepDegrees, Math.min(maxStepDegrees, requested));
        }
    }

    // ------------------------------------------------------------------ nest

    /**
     * Terminid nest parameters (sections 27-30).
     *
     * @param requiredNodes      how many nodes must be destroyed to complete
     * @param nodes              the node layout; must contain at least {@code requiredNodes}
     * @param nodeHealth         base health of every node
     * @param nodeHealthJitter   health spread derived from the objective seed; 0 = uniform
     * @param nodeRadius         horizontal spread of the generated layout
     * @param requiresExplosion  true = ordinary gunfire does not destroy a node (section 28)
     * @param explosionDamage    damage one qualifying explosion does to a node
     * @param gunDamage          damage one ordinary hit does; only meaningful when
     *                           {@code requiresExplosion} is false
     * @param guardThresholdPercent progress percentage that fires the guard trigger
     * @param destroyRadius      how far an explosion must be to count
     */
    public record NestConfig(int requiredNodes, java.util.List<NestNodeSpec> nodes,
                             double nodeHealth, double nodeHealthJitter, double nodeRadius,
                             boolean requiresExplosion, double explosionDamage, double gunDamage,
                             int guardThresholdPercent, double destroyRadius,
                             int boreDemolitionThreshold, int shellDemolitionThreshold,
                             double boreRadius) {

        /** Bug Hole inner zone: demolition force 30 or more, explosive required (updated 2026-12-19). */
        public static final int BORE_DEMOLITION_THRESHOLD = 30;

        /** Bug Hole outer zone: demolition force 40 or more (explosive or direct hit). */
        public static final int SHELL_DEMOLITION_THRESHOLD = 40;

        /**
         * POC geometry, real demolition thresholds.
         *
         * <p><b>The two thresholds are the whole point of the nest.</b> They come from the Helldivers 2
         * demolition system (helldivers.wiki.gg/wiki/Demolition and /wiki/Bug_Hole), where a Bug Hole
         * has two hit zones with different requirements:
         *
         * <ul>
         *   <li><b>Bore</b> (the hole itself): demolition force <b>&ge; 20</b>, and the attack
         *       <i>must</i> be explosive.</li>
         *   <li><b>Shell</b> (the surface around it): demolition force <b>&ge; 40</b>, explosive not
         *       required.</li>
         * </ul>
         *
         * <p>Demolition force is a documented stat that is <b>independent of damage and armour
         * penetration</b> — a weapon can hit hard and still not open a structure. That is what makes
         * the mechanic legible: the GL-21 grenade launcher sits at force 30, below the shell's 40, so
         * it physically cannot crack the shell and must put its round <i>into</i> the hole. The
         * GP-20 Ultimatum and EAT-411 Leveller sit at 40, so they crack it from the surface. The
         * orbital barrages sit at 50.
         *
         * <p>Also modelled: the wiki notes that an explosion's demolition force <b>falls off in the
         * outer radius</b>, which is the real reason a near miss fails.
         *
         * <p>{@code boreRadius} is the one number here that is <b>not</b> from the wiki: HD2 decides
         * "did it go in the hole" geometrically, and the wiki does not publish a radius. 1.5 blocks is
         * a POC stand-in for "inside the hole rather than on the rim" and is the value most likely to
         * need tuning from play.
         */
        public static final NestConfig DEFAULT = new NestConfig(5,
                java.util.List.of(
                        new NestNodeSpec("n0", 0.0, 0, 0.0),
                        new NestNodeSpec("n1", 8.0, 0, 0.0),
                        new NestNodeSpec("n2", -8.0, 0, 0.0),
                        new NestNodeSpec("n3", 0.0, 0, 8.0),
                        new NestNodeSpec("n4", 0.0, 0, -8.0)),
                100.0, 0.0, 10.0, true, 100.0, 0.0, 0, 6.0,
                BORE_DEMOLITION_THRESHOLD, SHELL_DEMOLITION_THRESHOLD, 3.0);

        public NestConfig {
            if (requiredNodes < 1) {
                throw new IllegalArgumentException("requiredNodes must be at least 1");
            }
            if (nodes == null || nodes.isEmpty()) {
                throw new IllegalArgumentException("a nest needs at least one node");
            }
            nodes = java.util.List.copyOf(nodes);
            // The bore must be the easier way in. If the shell were the lower threshold the two
            // zones would collapse into one and the "shoot it into the hole" mechanic would be
            // unreachable - a grenade launcher would just crack the shell like everything else.
            if (boreDemolitionThreshold < 1) {
                throw new IllegalArgumentException("boreDemolitionThreshold must be at least 1");
            }
            if (shellDemolitionThreshold < boreDemolitionThreshold) {
                throw new IllegalArgumentException("shellDemolitionThreshold ("
                        + shellDemolitionThreshold + ") must not be below boreDemolitionThreshold ("
                        + boreDemolitionThreshold + "): the hole must be the easier target");
            }
            if (!(boreRadius > 0.0)) {
                throw new IllegalArgumentException("boreRadius must be positive");
            }
            if (nodes.size() < requiredNodes) {
                throw new IllegalArgumentException("requiredNodes (" + requiredNodes
                        + ") exceeds the layout size (" + nodes.size()
                        + "): the objective could never complete");
            }
            if (!(nodeHealth > 0.0)) {
                throw new IllegalArgumentException("nodeHealth must be positive");
            }
            if (nodeHealthJitter < 0.0 || nodeHealthJitter >= 1.0) {
                throw new IllegalArgumentException("nodeHealthJitter must be in [0, 1) but was "
                        + nodeHealthJitter);
            }
            if (nodeRadius < 0.0) {
                throw new IllegalArgumentException("nodeRadius must not be negative");
            }
            if (!(explosionDamage > 0.0)) {
                throw new IllegalArgumentException("explosionDamage must be positive");
            }
            if (!requiresExplosion && !(gunDamage > 0.0)) {
                throw new IllegalArgumentException("gunDamage must be positive when "
                        + "requiresExplosion is false, otherwise no weapon can ever destroy a "
                        + "node and the objective is unwinnable");
            }
            if (guardThresholdPercent < 0 || guardThresholdPercent > 100) {
                throw new IllegalArgumentException("guardThresholdPercent must be 0..100");
            }
            if (destroyRadius < 0.0) {
                throw new IllegalArgumentException("destroyRadius must not be negative");
            }
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (NestNodeSpec node : nodes) {
                if (!ids.add(node.id())) {
                    throw new IllegalArgumentException("duplicate nest node id \"" + node.id()
                            + "\" - the destroyed set is keyed by id, so a duplicate would make "
                            + "one of the two nodes permanently indestructible");
                }
            }
        }
    }

    /**
     * One node in a nest layout (section 28).
     *
     * <p>An offset from the objective anchor plus a health multiplier, never an absolute world
     * position: the same definition has to be placeable at any anchor, and a stored world
     * position is exactly the kind of long-lived world reference section 7 forbids.
     *
     * @param id                stable node id, unique inside its definition
     * @param dx                offset east
     * @param dy                offset up
     * @param dz                offset south
     * @param healthMultiplier  scales the definition's {@code nodeHealth}; 1.0 = unmodified
     */
    public record NestNodeSpec(String id, double dx, double dy, double dz,
                               double healthMultiplier) {

        public NestNodeSpec(String id, double dx, double dy, double dz) {
            this(id, dx, dy, dz, 1.0);
        }

        public NestNodeSpec {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("a nest node needs an id");
            }
            if (!(healthMultiplier > 0.0) || !Double.isFinite(healthMultiplier)) {
                throw new IllegalArgumentException("node \"" + id
                        + "\" healthMultiplier must be positive and finite");
            }
            for (double v : new double[] {dx, dy, dz}) {
                if (!Double.isFinite(v) || Math.abs(v) > 512.0) {
                    throw new IllegalArgumentException("node \"" + id + "\" has an offset outside "
                            + "the sane \u00B1512 block footprint");
                }
            }
        }

        /** Health for this node given the definition's base health. */
        public double health(double base) {
            return base * healthMultiplier;
        }
    }
}
