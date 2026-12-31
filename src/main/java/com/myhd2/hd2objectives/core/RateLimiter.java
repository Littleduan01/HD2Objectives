package com.myhd2.hd2objectives.core;

/**
 * A fixed-window rate limiter for continuous client input.
 *
 * <p>Section 16 asks for the radar's continuous adjustment to be throttled; section 39 lists rate
 * limiting among the radar's test cases; section 15 lists it among the things every client payload
 * must be checked against. A window counter is the smallest thing that satisfies all three.
 *
 * <p><b>Why a per-window bucket and not a token bucket.</b> A token bucket is smoother, and it is
 * also the wrong shape here: the input is a human pressing a key, so what has to be prevented is
 * "a modified client sends 2000 adjustments in one tick", not a burst of three legitimate presses.
 * A fixed window resets on the tick boundary, which means a legitimate player cannot accumulate
 * debt they then have to wait off — and the limit is expressed in the unit a designer reasons
 * about (adjustments per second).
 *
 * <p><b>Server-side, per player, per objective.</b> The limiter is cheap enough (four fields) that
 * one per session is fine, and putting it per session rather than per player is what stops one
 * player's flood from blocking another's legitimate input.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class RateLimiter {

    private final int limitPerWindow;
    private final int windowTicks;

    private int windowStartTick = Integer.MIN_VALUE;
    private int usedInWindow;
    private int rejectedTotal;

    /**
     * @param limitPerWindow how many actions are allowed inside one window; must be at least 1
     * @param windowTicks    window length in ticks; must be at least 1
     */
    public RateLimiter(int limitPerWindow, int windowTicks) {
        if (limitPerWindow < 1) {
            throw new IllegalArgumentException("limitPerWindow must be at least 1; 0 would "
                    + "silently drop every legitimate action");
        }
        if (windowTicks < 1) {
            throw new IllegalArgumentException("windowTicks must be at least 1");
        }
        this.limitPerWindow = limitPerWindow;
        this.windowTicks = windowTicks;
    }

    /** A limiter sized in actions per second, the unit the definitions use. */
    public static RateLimiter perSecond(int perSecond) {
        return new RateLimiter(perSecond, ObjectiveTimelines.TICKS_PER_SECOND);
    }

    public int limitPerWindow() {
        return limitPerWindow;
    }

    public int windowTicks() {
        return windowTicks;
    }

    /** Actions refused since construction; the metric the live test reads. */
    public int rejectedTotal() {
        return rejectedTotal;
    }

    public int usedInWindow() {
        return usedInWindow;
    }

    /**
     * Asks for permission to perform one action at {@code nowTick}.
     *
     * @return true when the action is allowed and has been counted; false when the window is
     *         exhausted
     */
    public boolean tryAcquire(int nowTick) {
        rollWindow(nowTick);
        if (usedInWindow >= limitPerWindow) {
            rejectedTotal++;
            return false;
        }
        usedInWindow++;
        return true;
    }

    /**
     * Permission check that does <b>not</b> consume. Used where an action has to be validated
     * before the limiter is charged, so a rejected packet does not also eat a token — otherwise a
     * malformed flood could exhaust a legitimate player's window.
     */
    public boolean wouldAllow(int nowTick) {
        rollWindow(nowTick);
        return usedInWindow < limitPerWindow;
    }

    /** Charges one token without a check. Pairs with {@link #wouldAllow}. */
    public void consume() {
        usedInWindow++;
    }

    /** Ticks until the window rolls over; 0 when a free slot is available right now. */
    public int ticksUntilFree(int nowTick) {
        rollWindow(nowTick);
        if (usedInWindow < limitPerWindow) {
            return 0;
        }
        int elapsed = windowStartTick == Integer.MIN_VALUE ? 0 : nowTick - windowStartTick;
        return Math.max(1, windowTicks - elapsed);
    }

    /**
     * Rolls the window if the tick moved past it.
     *
     * <p>{@code nowTick < windowStartTick} is treated as a new window rather than as an error: a
     * server restart resets the tick counter, and a limiter that refused everything after a
     * restart until the tick caught up would look exactly like a broken client.
     */
    private void rollWindow(int nowTick) {
        if (windowStartTick == Integer.MIN_VALUE || nowTick < windowStartTick
                || nowTick - windowStartTick >= windowTicks) {
            windowStartTick = nowTick;
            usedInWindow = 0;
        }
    }

    /** Full reset, for cleanup and for a re-armed session. */
    public void reset() {
        windowStartTick = Integer.MIN_VALUE;
        usedInWindow = 0;
        rejectedTotal = 0;
    }

    public String describe() {
        return "rate=" + usedInWindow + '/' + limitPerWindow + " per " + windowTicks + "t"
                + (rejectedTotal > 0 ? " rejected=" + rejectedTotal : "");
    }
}
