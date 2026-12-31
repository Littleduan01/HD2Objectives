package com.myhd2.hd2objectives.core;

/**
 * Angle arithmetic that cannot get the wrap wrong.
 *
 * <p>The work order is explicit about the failure it wants prevented: comparing Euler numbers
 * directly makes {@code 359°} and {@code 1°} look 358 degrees apart when they are two degrees
 * apart. Every comparison in the radar goes through {@link #shortestDelta}, and every clamp goes
 * through {@link #wrapAzimuth} / {@link #clampElevation}, so there is exactly one place in the
 * module where an angle is compared.
 *
 * <p><b>Units.</b> Degrees, not radians. The values come from a definition file a human edits
 * ({@code toleranceDegrees: 6.0}), they end up in a HUD read-out, and a debug command prints
 * them. Radians would add a conversion at every boundary and one more chance to get it wrong.
 *
 * <p><b>Why elevation is clamped and azimuth is wrapped.</b> A radar dish physically cannot point
 * below the horizon or past straight up, so the elevation axis is <i>bounded</i> — pushing past
 * the limit must stop, not silently come back from the other side. The azimuth axis is a
 * turntable: it has no ends, so it wraps. Treating them the same way is the bug this class
 * exists to make impossible.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class AngleMath {

    /** Full turn in degrees. */
    public static final double FULL_TURN = 360.0;

    /** Half turn in degrees; the bound of the shortest-delta range. */
    public static final double HALF_TURN = 180.0;

    /** Lowest elevation a dish may be pointed at. */
    public static final double MIN_ELEVATION = -90.0;

    /** Highest elevation a dish may be pointed at. */
    public static final double MAX_ELEVATION = 90.0;

    private AngleMath() {
    }

    /**
     * Normalizes any azimuth into {@code [0, 360)}.
     *
     * <p>Handles negative input ({@code -10 -> 350}) and multiple turns ({@code 725 -> 5}).
     * Non-finite input returns 0 rather than NaN: one NaN silently poisons every later
     * comparison, and a stuck axis is far easier to diagnose than a dish that answers every
     * question "no".
     */
    public static double wrapAzimuth(double degrees) {
        if (!Double.isFinite(degrees)) {
            return 0.0;
        }
        double wrapped = degrees % FULL_TURN;
        if (wrapped < 0.0) {
            wrapped += FULL_TURN;
        }
        // `%` can return exactly 360.0 for a tiny negative input that rounds up; keep the
        // half-open contract [0, 360) so comparisons never see two spellings of "north".
        return wrapped >= FULL_TURN ? 0.0 : wrapped;
    }

    /** Elevation clamped into {@code [-90, 90]}. Non-finite input returns 0. */
    public static double clampElevation(double degrees) {
        if (!Double.isFinite(degrees)) {
            return 0.0;
        }
        return Math.max(MIN_ELEVATION, Math.min(MAX_ELEVATION, degrees));
    }

    /**
     * The shortest signed distance from {@code from} to {@code to}, in {@code (-180, 180]}.
     *
     * <p>{@code shortestDelta(359, 1) == 2}, {@code shortestDelta(1, 359) == -2}. Positive means
     * "turn clockwise (azimuth increasing) to get there".
     */
    public static double shortestDelta(double from, double to) {
        double a = wrapAzimuth(from);
        double b = wrapAzimuth(to);
        double delta = b - a;
        if (delta > HALF_TURN) {
            delta -= FULL_TURN;
        } else if (delta <= -HALF_TURN) {
            delta += FULL_TURN;
        }
        return delta;
    }

    /** Absolute angular distance with wrap handled. Always in {@code [0, 180]}. */
    public static double absoluteDelta(double from, double to) {
        return Math.abs(shortestDelta(from, to));
    }

    /**
     * True when two azimuths are within {@code tolerance} degrees of each other <i>across the
     * wrap point</i>. This is the single predicate the radar's alignment check uses.
     */
    public static boolean azimuthWithin(double current, double target, double tolerance) {
        if (!(tolerance >= 0.0)) {
            return false;
        }
        return absoluteDelta(current, target) <= tolerance;
    }

    /**
     * Elevation is not wrapped, so its distance is a plain subtraction. Kept as a named method
     * anyway: writing {@code Math.abs(a - b)} at a call site is how somebody later "fixes" the
     * radar by calling the azimuth helper on an elevation by mistake.
     */
    public static double elevationDelta(double current, double target) {
        return clampElevation(target) - clampElevation(current);
    }

    public static boolean elevationWithin(double current, double target, double tolerance) {
        if (!(tolerance >= 0.0)) {
            return false;
        }
        return Math.abs(elevationDelta(current, target)) <= tolerance;
    }

    /**
     * Computes the azimuth/elevation pair that points from one block position at another.
     *
     * <pre>
     * azimuth   = atan2(dx, dz)     0 = +Z (south), increasing clockwise seen from above
     * elevation = -atan2(dy, horizontal)
     * </pre>
     *
     * <p>This is the only place the module converts a world-space direction into dish angles, so
     * a future real target only has to supply a
     * position. Defined here in pure JDK, with the sign conventions stated, because the
     * alternative — writing the trigonometry inline where the target provider lives — is how the
     * vertical axis ends up inverted in the northern hemisphere and nobody notices until a
     * two-client test.
     */
    public static double[] azimuthElevation(double fromX, double fromY, double fromZ,
                                            double toX, double toY, double toZ) {
        double dx = toX - fromX;
        double dy = toY - fromY;
        double dz = toZ - fromZ;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double azimuth = wrapAzimuth(Math.toDegrees(Math.atan2(dx, dz)));
        double elevation = clampElevation(-Math.toDegrees(Math.atan2(dy, horizontal)));
        return new double[] {azimuth, elevation};
    }

    /**
     * A deterministic direction derived from a seed (section 23's default
     * {@code RadarTargetProvider}).
     *
     * <p>Uniform on the sphere rather than uniform in the two angles: picking azimuth and
     * elevation independently would cluster targets near the poles, which is the classic way a
     * "random direction" ends up pointing at the sky half the time.
     *
     * @return {@code {azimuthDegrees, elevationDegrees}} with the elevation clamped into the
     *         dish's physical range
     */
    public static double[] deriveDirection(long seed, long salt, double minElevation,
                                           double maxElevation) {
        double u = ObjectiveSeed.unit(seed, salt) * 2.0 - 1.0;          // cos(theta), [-1, 1)
        double azimuth = ObjectiveSeed.unit(seed, salt + 1L) * FULL_TURN;
        double elevation = clampElevation(Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, u)))));
        double lo = clampElevation(minElevation);
        double hi = clampElevation(maxElevation);
        if (hi < lo) {
            double swap = lo;
            lo = hi;
            hi = swap;
        }
        return new double[] {wrapAzimuth(azimuth), Math.max(lo, Math.min(hi, elevation))};
    }

    /** Short display form: {@code "359.4°"} with a fixed number of decimals. */
    public static String describe(double azimuth, double elevation) {
        return String.format(java.util.Locale.ROOT, "az=%.1f\u00B0 el=%.1f\u00B0",
                wrapAzimuth(azimuth), clampElevation(elevation));
    }
}
