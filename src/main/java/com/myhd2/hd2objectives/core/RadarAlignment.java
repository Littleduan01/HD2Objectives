package com.myhd2.hd2objectives.core;

import java.util.Locale;

/**
 * The radar's server-authoritative mechanical state.
 *
 * <p>Section 24 lists what the state must hold — azimuth, elevation, targetAzimuth,
 * targetElevation, tolerance, alignedTicks — and section 14 says the server owns all of it. This
 * class is that state and the only code allowed to move it. A client sends
 * {@code ADJUST_AZIMUTH(+1 step)}; it never sends an angle, an alignment flag or a completion.
 *
 * <p><b>Pure JDK, and inside the offline subset.</b> Section 38 asks for the angle maths to be
 * testable without the game, and section 39 asks specifically for wrap, clamp, tolerance, hold and
 * rate-limit coverage. All five are properties of this class and {@link RateLimiter}, which is why
 * a client cannot influence any of them.
 *
 * <p><b>The two axes are not symmetric.</b> Azimuth wraps ({@code 359°} is two degrees from
 * {@code 1°}), elevation is bounded (a dish cannot point below the floor). Both facts are
 * implemented once, in {@link AngleMath}, and this class only ever calls it.
 *
 * <p><b>Hold, not just enter.</b> Section 24 requires the alignment to be <i>held</i> for N ticks.
 * The counter lives here rather than in the step timeline so that it can be inspected, reported
 * and simulated independently — and so that leaving the window resets it to zero without touching
 * the step cursor, which is the behaviour a player who overshoots expects.
 */
public final class RadarAlignment {

    private final double toleranceDegrees;
    private final int holdTicks;
    private final double minElevation;
    private final double maxElevation;
    private final double stepDegrees;

    private double azimuth;
    private double elevation;
    private double targetAzimuth;
    private double targetElevation;
    private int alignedTicks;
    private int totalAdjusts;
    private int rejectedAdjusts;

    public RadarAlignment(double toleranceDegrees, int holdTicks, double minElevation,
                          double maxElevation, double stepDegrees) {
        if (!(toleranceDegrees >= 0.0)) {
            throw new IllegalArgumentException("toleranceDegrees must not be negative");
        }
        if (holdTicks < 0) {
            throw new IllegalArgumentException("holdTicks must not be negative");
        }
        if (!(minElevation < maxElevation)) {
            throw new IllegalArgumentException("minElevation must be below maxElevation");
        }
        if (!(stepDegrees > 0.0)) {
            throw new IllegalArgumentException("stepDegrees must be positive");
        }
        this.toleranceDegrees = toleranceDegrees;
        this.holdTicks = holdTicks;
        this.minElevation = minElevation;
        this.maxElevation = maxElevation;
        this.stepDegrees = stepDegrees;
    }

    /** Builds from a definition's config. The only sanctioned construction path in production. */
    public static RadarAlignment forConfig(ObjectiveTypeConfig.RadarConfig config) {
        return new RadarAlignment(config.toleranceDegrees(), config.holdTicks(),
                config.minElevation(), config.maxElevation(), config.stepDegrees());
    }

    // ------------------------------------------------------------------ reads

    public double azimuth() {
        return azimuth;
    }

    public double elevation() {
        return elevation;
    }

    public double targetAzimuth() {
        return targetAzimuth;
    }

    public double targetElevation() {
        return targetElevation;
    }

    public double toleranceDegrees() {
        return toleranceDegrees;
    }

    public int holdTicks() {
        return holdTicks;
    }

    public double minElevation() {
        return minElevation;
    }

    public double maxElevation() {
        return maxElevation;
    }

    public double stepDegrees() {
        return stepDegrees;
    }

    public int alignedTicks() {
        return alignedTicks;
    }

    public int totalAdjusts() {
        return totalAdjusts;
    }

    /** Adjusts refused because the value was out of range or non-finite (section 15). */
    public int rejectedAdjusts() {
        return rejectedAdjusts;
    }

    /** Azimuth distance to the target, in {@code [0, 180]}. */
    public double azimuthError() {
        return AngleMath.absoluteDelta(azimuth, targetAzimuth);
    }

    /** Elevation distance to the target, not wrapped. */
    public double elevationError() {
        return Math.abs(AngleMath.clampElevation(targetElevation) - elevation);
    }

    /** True when both axes are inside the tolerance window right now. */
    public boolean isAligned() {
        return AngleMath.azimuthWithin(azimuth, targetAzimuth, toleranceDegrees)
                && AngleMath.elevationWithin(elevation, targetElevation, toleranceDegrees);
    }

    /**
     * How close the dish is, from 0 to 1.
     *
     * <p>Deliberately not "the alignment percentage": a HUD that reads 100% while the dish is a
     * hair outside the window would be lying about the one thing the player is looking at. 1.0
     * is reached only when {@link #isAligned()} is true; below that it falls off with the larger
     * of the two axis errors, normalised over a half turn.
     */
    public double signalQuality() {
        if (isAligned()) {
            return 1.0;
        }
        double worst = Math.max(azimuthError(), elevationError() * 2.0);
        double ratio = 1.0 - Math.min(1.0, worst / AngleMath.HALF_TURN);
        return Math.max(0.0, ratio);
    }

    /** True when the hold has been satisfied; the link may be made. */
    public boolean isLinkReady() {
        return holdTicks == 0 ? isAligned() : alignedTicks >= holdTicks;
    }

    /** Ticks the operator still has to hold the window, or 0. */
    public int holdRemaining() {
        return Math.max(0, holdTicks - alignedTicks);
    }

    // ------------------------------------------------------------------ mutation

    /** The target the dish is trying to find. Called by the target provider, never by a client. */
    public void setTarget(double targetAzimuth, double targetElevation) {
        this.targetAzimuth = AngleMath.wrapAzimuth(targetAzimuth);
        this.targetElevation = AngleMath.clampElevation(targetElevation);
        // A new target invalidates a hold in progress: keeping the counter would let an operator
        // "bank" alignment against a target that no longer exists.
        this.alignedTicks = 0;
    }

    /** Puts the dish down at a known attitude. Debug and reset paths only. */
    public void setPosition(double azimuth, double elevation) {
        this.azimuth = AngleMath.wrapAzimuth(azimuth);
        this.elevation = clampElevation(elevation);
        this.alignedTicks = 0;
    }

    /**
     * Applies one adjust request.
     *
     * @param step   the signed amount the client asked for; the server clamps it to
     *               {@code maxStepDegrees} before this method ever sees it, and this method clamps
     *               again into the mechanical range
     * @param isYaw  true for azimuth, false for elevation
     * @return the amount actually applied, which is 0 when the axis was already against its stop
     *         <b>or when the request was rejected</b>; check {@link #rejectedAdjusts()} to tell the
     *         two apart
     */
    public double adjust(double step, boolean isYaw) {
        if (!Double.isFinite(step)) {
            rejectedAdjusts++;
            return 0.0;
        }
        double requested = Math.abs(step);
        if (requested > stepDegrees + 1e-9) {
            // The server-side validator should have caught this; counting it here means a bug in
            // the validator shows up as a number instead of as an exploit.
            rejectedAdjusts++;
            return 0.0;
        }
        double before = isYaw ? azimuth : elevation;
        if (isYaw) {
            // Wrapping the sum is what makes 359 + 5 -> 4 rather than 364. Doing it here rather
            // than at read time means no stored value is ever out of range.
            azimuth = AngleMath.wrapAzimuth(azimuth + step);
        } else {
            elevation = clampElevation(elevation + step);
        }
        totalAdjusts++;
        double applied = (isYaw ? azimuth : elevation) - before;
        return applied;
    }

    /**
     * Advances the hold counter by one tick of wall time.
     *
     * <p>{@code dtTicks} rather than one tick, so a lagging server catches up without the operator
     * losing their progress. The counter is clamped at {@code holdTicks}, never beyond: a value
     * larger than the requirement would be indistinguishable from "held for ages" in the
     * report.
     *
     * @return true when this call completed the hold
     */
    public boolean tick(int dtTicks) {
        if (dtTicks <= 0) {
            return false;
        }
        if (!isAligned()) {
            alignedTicks = 0;
            return false;
        }
        int before = alignedTicks;
        alignedTicks = Math.min(holdTicks, alignedTicks + dtTicks);
        return holdTicks > 0 && before < holdTicks && alignedTicks >= holdTicks;
    }

    /** True when the hold is already satisfied. Used by the completion check. */
    public boolean holdSatisfied() {
        return holdTicks == 0 ? isAligned() : alignedTicks >= holdTicks;
    }

    /** Clears the hold without moving the dish. Operator change and debug reset use this. */
    public void clearHold() {
        alignedTicks = 0;
    }

    /** Full reset, including counters. Cleanup path (section 34). */
    public void reset() {
        azimuth = 0.0;
        elevation = 0.0;
        targetAzimuth = 0.0;
        targetElevation = 0.0;
        alignedTicks = 0;
        totalAdjusts = 0;
        rejectedAdjusts = 0;
    }

    private double clampElevation(double value) {
        return Math.max(minElevation, Math.min(maxElevation, AngleMath.clampElevation(value)));
    }

    /**
     * One line for {@code /hd2objective info} and the HUD debug overlay.
     *
     * <p>Prints the signed shortest azimuth delta rather than the two absolute angles, because
     * that is what the operator needs: "-2.4°" says which way to turn, "356.1 / 358.5" does not.
     */
    public String describe() {
        return String.format(Locale.ROOT,
                "az=%.1f target=%.1f delta=%+.1f | el=%.1f target=%.1f delta=%+.1f | "
                        + "tol=%.1f hold=%d/%d q=%.2f adjusts=%d rejected=%d",
                azimuth, targetAzimuth, AngleMath.shortestDelta(azimuth, targetAzimuth),
                elevation, targetElevation, elevationError(), toleranceDegrees,
                alignedTicks, holdTicks, signalQuality(), totalAdjusts, rejectedAdjusts);
    }
}
