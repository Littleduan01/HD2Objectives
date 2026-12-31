package com.myhd2.hd2objectives.core;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * What a client is allowed to ask for.
 *
 * <p>This enum is the entire client-side vocabulary. Section 14 lists it in four lines —
 * "interaction intent, button press, axis adjustment, confirm" — and section 15 adds the reason:
 * a client may not decide completion, progress, guards, rewards, timers or alignment. There is
 * deliberately <b>no</b> {@code COMPLETE} value: the absence of the verb is the strongest
 * possible statement that no packet can complete an objective, and it is stronger than a check
 * that could be forgotten at a call site.
 *
 * <p>Every value here is a <i>request</i>. The runtime re-derives the outcome from server state
 * and ignores the request when it does not fit, which is what makes a forged packet useless
 * rather than merely filtered.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public enum ObjectiveActionType {

    /**
     * The player wants to start using an objective they are standing next to.
     *
     * <p>Doubles as the radar's operator-lock request: an operator session is opened by engaging,
     * not by a separate verb, because a second verb would need its own range check, its own
     * rate limit and its own rejection path for no benefit.
     */
    ENGAGE,

    /** Turn the dish. Carries a signed step; the server clamps and rate-limits it. */
    ADJUST_AZIMUTH,

    /** Tilt the dish. Carries a signed step; the server clamps and rate-limits it. */
    ADJUST_ELEVATION,

    /**
     * The player confirms the current state — "I am done with this session".
     *
     * <p>It does <b>not</b> assert completion. For the terminal it ends the session; for the
     * radar it ends the operator lock. The objective's own rule decides whether anything was
     * actually achieved, which is why this verb is safe to expose and {@code COMPLETE} is not.
     */
    CONFIRM,

    /** The player steps away deliberately. Ends any session and releases any operator lock. */
    ABORT;

    /**
     * The input-driven verbs, which are the only ones a rate limiter has to bound (section 16).
     *
     * <p>Keeping the set here rather than in the rate limiter means a future verb has to make the
     * decision explicitly instead of inheriting "not rate limited" by default.
     */
    private static final Set<ObjectiveActionType> CONTINUOUS =
            EnumSet.of(ADJUST_AZIMUTH, ADJUST_ELEVATION);

    public static ObjectiveActionType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("an action needs a type");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown objective action \"" + raw + "\"");
        }
    }

    /** Ordinal-safe wire id. Sent as a bounded byte; see the payload codecs. */
    public int wireId() {
        return ordinal();
    }

    /** @throws IllegalArgumentException when the id is out of range — never returns null */
    public static ObjectiveActionType fromWireId(int id) {
        ObjectiveActionType[] values = values();
        if (id < 0 || id >= values.length) {
            throw new IllegalArgumentException("action id " + id + " is out of range 0.."
                    + (values.length - 1));
        }
        return values[id];
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** True when this verb carries a numeric argument. */
    public boolean carriesValue() {
        return CONTINUOUS.contains(this);
    }

    /** True when this verb may be sent repeatedly and therefore needs a rate limit. */
    public boolean isContinuous() {
        return CONTINUOUS.contains(this);
    }

    /** True when this verb opens or changes a session rather than moving a value. */
    public boolean isSessionVerb() {
        return !CONTINUOUS.contains(this);
    }
}
