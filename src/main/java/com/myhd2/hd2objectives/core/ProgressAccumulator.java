package com.myhd2.hd2objectives.core;

/**
 * Progress accumulation with an explicit cap and a pause.
 *
 * <p>Two rules from the work order live here and nowhere else:
 *
 * <ul>
 *   <li><b>Progress never exceeds its cap and never goes negative.</b> A duplicated network
 *       packet, a double-counted interaction tick or a hand-edited definition cannot push the bar
 *       past 100%. {@code ObjectiveSelfTest} asserts {@code negativeProgress == 0} over the whole
 *       simulation, and this class is where that is guaranteed.</li>
 *   <li><b>Multiplayer does not stack.</b> Section 20 is explicit: "at least one legal player in
 *       range → progress". Two players uploading do <i>not</i> upload twice as fast, so the
 *       caller reports "how many legal participants" and the accumulator advances by one tick's
 *       worth regardless. Reporting the count instead of a boolean means the HUD can show
 *       "2 operators" without the framework having to guess.</li>
 * </ul>
 *
 * <p>The accumulator is a <b>double</b> in {@code [0, cap]}, not a ratio: the terminal's 200-tick
 * upload and the nest's 3-of-5 node count both fit, and rounding is deferred to {@link #percent()}
 * so the HUD cannot show "99%" for a finished objective.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ProgressAccumulator {

    private final double cap;
    private double value;

    public ProgressAccumulator(double cap) {
        if (!(cap > 0.0) || !Double.isFinite(cap)) {
            throw new IllegalArgumentException("cap must be a positive finite number but was "
                    + cap);
        }
        this.cap = cap;
    }

    /** A fresh accumulator with the same cap. */
    public ProgressAccumulator copyEmpty() {
        return new ProgressAccumulator(cap);
    }

    public double cap() {
        return cap;
    }

    public double value() {
        return value;
    }

    /** 0..100, rounded down so 100 only appears once the objective is genuinely complete. */
    public int percent() {
        double ratio = value / cap;
        if (ratio >= 1.0) {
            return 100;
        }
        if (ratio <= 0.0) {
            return 0;
        }
        return (int) Math.floor(ratio * 100.0);
    }

    public boolean isFull() {
        return value >= cap;
    }

    public boolean isAtLeastPercent(int percent) {
        return percent() >= percent;
    }

    /** 0..1, for a HUD bar that must not jump in whole percent steps. */
    public double ratio() {
        return Math.min(1.0, Math.max(0.0, value / cap));
    }

    /** Remaining units, never negative. */
    public double remaining() {
        return Math.max(0.0, cap - value);
    }

    /**
     * Advances by {@code ratePerTick} for {@code dtTicks}, but only while at least one legal
     * participant is present.
     *
     * <p>{@code participants <= 0} is the "everyone walked away" case: the bar holds exactly
     * where it was. That is the pause-not-reset rule, and it is implemented by doing nothing
     * rather than by subtracting anything — a reset would be a second way to lose progress and
     * section 20 asks for exactly one.
     *
     * @return the amount actually added, which is 0 when paused or already full
     */
    public double accumulate(int participants, double ratePerTick, int dtTicks) {
        if (dtTicks <= 0) {
            throw new IllegalArgumentException("dtTicks must be positive but was " + dtTicks);
        }
        if (participants <= 0 || ratePerTick <= 0.0 || isFull()) {
            return 0.0;
        }
        double before = value;
        value = Math.min(cap, value + ratePerTick * dtTicks);
        return value - before;
    }

    /**
     * Adds an absolute amount, clamped into {@code [0, cap]}.
     *
     * <p>Used by event-driven progress (a nest node destroyed, a debug command setting a value).
     * Clamping rather than rejecting means a duplicate event is harmless: the second add finds
     * the bar already full and changes nothing, which is the same guarantee the transition table
     * gives for the state.
     */
    public double add(double amount) {
        if (amount == 0.0 || !Double.isFinite(amount)) {
            return 0.0;
        }
        double before = value;
        value = Math.min(cap, Math.max(0.0, value + amount));
        return value - before;
    }

    /**
     * Sets an absolute value, clamped. Debug-only path (section 36):
     * {@code /hd2objective radar set ...}. Refuses NaN rather than storing it, because a NaN
     * progress value makes every subsequent comparison false and the HUD would simply freeze.
     */
    public void set(double absolute) {
        if (!Double.isFinite(absolute)) {
            return;
        }
        value = Math.min(cap, Math.max(0.0, absolute));
    }

    /** Back to zero. Only the debug commands and a mission-local restart should call this. */
    public void reset() {
        value = 0.0;
    }

    /**
     * Progress expressed as a whole number of "units done", for counters that are naturally
     * integral (nodes destroyed). Never exceeds {@code cap}.
     */
    public int wholeUnits() {
        return (int) Math.min(cap, Math.floor(value + 1e-9));
    }

    public String describe() {
        return percent() + "% (" + trim(value) + "/" + trim(cap) + ")";
    }

    private static String trim(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString((long) d);
        }
        return String.format(java.util.Locale.ROOT, "%.2f", d);
    }

    /**
     * The ticks a given rate needs to fill the bar from its current value.
     *
     * <p>Read-only helper for the HUD countdown; returns 0 when the bar is already full or the
     * rate is non-positive, so a caller cannot divide by zero to compute an ETA.
     */
    public int ticksToFill(double ratePerTick) {
        if (ratePerTick <= 0.0 || isFull()) {
            return 0;
        }
        return (int) Math.ceil(remaining() / ratePerTick);
    }

    /**
     * Rate needed to fill the bar in {@code ticks}.
     *
     * <p>This is how the terminal converts a definition's human-readable
     * {@code uploadSeconds} into a per-tick rate once, at load time, instead of dividing in the
     * tick loop where a zero would be a division by zero on the server thread.
     */
    public double rateForDuration(int ticks) {
        if (ticks <= 0) {
            return cap;
        }
        return cap / ticks;
    }
}
