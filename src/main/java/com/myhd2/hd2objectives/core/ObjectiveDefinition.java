package com.myhd2.hd2objectives.core;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * A data-driven objective definition.
 *
 * <p>One JSON file per definition, loaded and validated once per data reload into an immutable
 * record. Nothing in the runtime reads a file: the loader hands the registry a map of these and
 * the tick loop only ever touches the record. That is what makes a definition edit a reload
 * rather than a rebuild, and it is also what keeps the tick path free of allocation.
 *
 * <p><b>Everything section 6 lists is a field here</b>, including the ones the three current
 * slices do not read yet ({@code tags}, {@code placementSource}, {@code footprint}). They exist
 * because the framework's success criterion is that objective number four is a JSON file: a field
 * that is missing today is a field somebody adds tomorrow, along with a second code path to read
 * it.
 *
 * <p><b>Type-specific numbers are not here.</b> They live in {@link ObjectiveTypeConfig} and are
 * reached through {@link #terminal()}, {@link #radar()} and {@link #nest()}, each of which throws
 * when the definition is of a different type. A caller that asks a nest for its upload duration
 * has a bug, and it should hear about it at the call site rather than read a zero and divide by
 * it.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public record ObjectiveDefinition(
        String id,
        ObjectiveType type,
        ObjectiveCategory category,
        double activationRadius,
        double interactionRadius,
        String guardProfile,
        int guardBaseBudget,
        GuardTrigger guardTrigger,
        int guardThresholdPercent,
        CompletionRule completionRule,
        FailureRule failureRule,
        int timeoutTicks,
        String uiKey,
        String debugName,
        Set<String> tags,
        String footprint,
        double clearanceHeight,
        PlacementSource placementSource,
        Object typeConfig) {

    /** Bound on {@code timeoutTicks}; 24 real hours of ticks, well inside an int. */
    public static final int MAX_TIMEOUT_TICKS = 20 * 60 * 60 * 24;

    public ObjectiveDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("an objective definition needs an id");
        }
        if (type == null) {
            throw new IllegalArgumentException("definition \"" + id + "\" needs a type");
        }
        if (category == null) {
            throw new IllegalArgumentException("definition \"" + id + "\" needs a category");
        }
        if (completionRule == null) {
            throw new IllegalArgumentException("definition \"" + id + "\" needs a completionRule");
        }
        if (failureRule == null) {
            throw new IllegalArgumentException("definition \"" + id + "\" needs a failureRule");
        }
        if (guardTrigger == null) {
            throw new IllegalArgumentException("definition \"" + id + "\" needs a guardTrigger; "
                    + "write \"none\" to say so on purpose");
        }
        if (!(activationRadius > 0.0) || !Double.isFinite(activationRadius)) {
            throw new IllegalArgumentException("definition \"" + id
                    + "\" activationRadius must be positive and finite");
        }
        if (!(interactionRadius > 0.0) || !Double.isFinite(interactionRadius)) {
            throw new IllegalArgumentException("definition \"" + id
                    + "\" interactionRadius must be positive and finite");
        }
        if (interactionRadius > activationRadius) {
            throw new IllegalArgumentException("definition \"" + id + "\" has interactionRadius ("
                    + interactionRadius + ") above activationRadius (" + activationRadius
                    + "); interaction happens inside activation, not outside it");
        }
        if (guardBaseBudget < 0) {
            throw new IllegalArgumentException("definition \"" + id
                    + "\" guardBaseBudget must not be negative");
        }
        if (guardThresholdPercent < 0 || guardThresholdPercent > 100) {
            throw new IllegalArgumentException("definition \"" + id
                    + "\" guardThresholdPercent must be 0..100 but was " + guardThresholdPercent);
        }
        if (!guardTrigger.isNone()) {
            if (guardProfile == null || guardProfile.isBlank()) {
                throw new IllegalArgumentException("definition \"" + id + "\" sets guardTrigger "
                        + guardTrigger.id() + " but names no guardProfile");
            }
            if (guardBaseBudget <= 0) {
                throw new IllegalArgumentException("definition \"" + id + "\" sets guardTrigger "
                        + guardTrigger.id() + " but guardBaseBudget is not positive; a guard "
                        + "request with no budget is a request the planner will refuse");
            }
            if (guardTrigger.isProgressBased() && guardThresholdPercent <= 0) {
                throw new IllegalArgumentException("definition \"" + id + "\" uses "
                        + "ON_PROGRESS_THRESHOLD with a threshold of 0, which fires on the first "
                        + "tick of progress rather than at a meaningful point");
            }
        }
        if (timeoutTicks < 0 || timeoutTicks > MAX_TIMEOUT_TICKS) {
            throw new IllegalArgumentException("definition \"" + id + "\" timeoutTicks must be in "
                    + "0.." + MAX_TIMEOUT_TICKS);
        }
        if (failureRule.requiresTimeout() && timeoutTicks <= 0) {
            throw new IllegalArgumentException("definition \"" + id + "\" uses failureRule "
                    + failureRule.id() + " but has no timeoutTicks");
        }
        if (timeoutTicks > 0 && failureRule != FailureRule.TIMEOUT) {
            // A timeout with a rule that ignores it is a definition that reads as if it expires
            // and does not. Reject rather than warn: silently ignoring data is how a designer
            // spends an afternoon on a bug that is not there.
            throw new IllegalArgumentException("definition \"" + id + "\" declares timeoutTicks="
                    + timeoutTicks + " but failureRule=" + failureRule.id()
                    + "; use failureRule timeout, or drop the timeout");
        }
        if (uiKey == null || uiKey.isBlank()) {
            uiKey = id;
        }
        if (debugName == null || debugName.isBlank()) {
            debugName = id;
        }
        tags = tags == null ? Set.of()
                : java.util.Collections.unmodifiableSet(new LinkedHashSet<>(tags));
        if (footprint == null || footprint.isBlank()) {
            footprint = "single";
        }
        if (!Double.isFinite(clearanceHeight) || clearanceHeight < 0.0 || clearanceHeight > 64.0) {
            throw new IllegalArgumentException("definition \"" + id
                    + "\" clearanceHeight must be in 0..64");
        }
        if (placementSource == null) {
            placementSource = PlacementSource.MANUAL;
        }
        if (typeConfig == null) {
            throw new IllegalArgumentException("definition \"" + id + "\" has no typeConfig");
        }
        checkTypeConfig(id, type, typeConfig);
    }

    /**
     * Rejects a config block that does not belong to the declared type.
     *
     * <p>This is the check that turns "somebody changed {@code type} but not {@code typeConfig}"
     * from a runtime {@code ClassCastException} into a load-time error naming both.
     */
    private static void checkTypeConfig(String id, ObjectiveType type, Object config) {
        Class<?> expected = switch (type) {
            case TERMINAL_UPLOAD -> ObjectiveTypeConfig.TerminalConfig.class;
            case RADAR_STATION -> ObjectiveTypeConfig.RadarConfig.class;
            case TERMINID_NEST -> ObjectiveTypeConfig.NestConfig.class;
        };
        if (!expected.isInstance(config)) {
            throw new IllegalArgumentException("definition \"" + id + "\" is type " + type.id()
                    + " but carries a " + config.getClass().getSimpleName()
                    + " (expected " + expected.getSimpleName() + ")");
        }
    }

    // ------------------------------------------------------------------ typed accessors

    /** @throws IllegalStateException when this definition is not a terminal */
    public ObjectiveTypeConfig.TerminalConfig terminal() {
        return require(ObjectiveTypeConfig.TerminalConfig.class, ObjectiveType.TERMINAL_UPLOAD);
    }

    /** @throws IllegalStateException when this definition is not a radar */
    public ObjectiveTypeConfig.RadarConfig radar() {
        return require(ObjectiveTypeConfig.RadarConfig.class, ObjectiveType.RADAR_STATION);
    }

    /** @throws IllegalStateException when this definition is not a nest */
    public ObjectiveTypeConfig.NestConfig nest() {
        return require(ObjectiveTypeConfig.NestConfig.class, ObjectiveType.TERMINID_NEST);
    }

    private <T> T require(Class<T> clazz, ObjectiveType expectedType) {
        if (type != expectedType) {
            throw new IllegalStateException("objective definition \"" + id + "\" is a "
                    + type.id() + ", not a " + expectedType.id()
                    + "; asking it for " + clazz.getSimpleName() + " numbers is a caller bug");
        }
        return clazz.cast(typeConfig);
    }

    // ------------------------------------------------------------------ queries

    public boolean isPrimary() {
        return category == ObjectiveCategory.PRIMARY;
    }

    public boolean hasTag(String tag) {
        return tag != null && tags.contains(tag.toLowerCase(Locale.ROOT));
    }

    /** True when this definition can ever ask for a guard. */
    public boolean canRequestGuard() {
        return !guardTrigger.isNone();
    }

    public boolean hasTimeout() {
        return failureRule == FailureRule.TIMEOUT && timeoutTicks > 0;
    }

    /**
     * One line for the log and for {@code /hd2objective info}. Built here rather than at each
     * call site so two commands cannot describe the same definition differently.
     */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append(id).append(" [").append(type.id()).append('/').append(category.id()).append(']');
        sb.append(" activate=").append(trim(activationRadius));
        sb.append(" interact=").append(trim(interactionRadius));
        if (canRequestGuard()) {
            sb.append(" guard=").append(guardProfile).append('@').append(guardBaseBudget)
                    .append('/').append(guardTrigger.id());
            if (guardTrigger.isProgressBased()) {
                sb.append('(').append(guardThresholdPercent).append("%)");
            }
        } else {
            sb.append(" guard=none");
        }
        sb.append(" complete=").append(completionRule.id());
        sb.append(" fail=").append(failureRule.id());
        if (timeoutTicks > 0) {
            sb.append('/').append(timeoutTicks).append('t');
        }
        if (!tags.isEmpty()) {
            sb.append(" tags=").append(String.join(",", tags));
        }
        return sb.toString();
    }

    private static String trim(double d) {
        return d == Math.rint(d) ? Long.toString((long) d)
                : String.format(Locale.ROOT, "%.1f", d);
    }
}
