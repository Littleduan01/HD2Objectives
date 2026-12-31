package com.myhd2.hd2objectives.data;

import com.myhd2.hd2objectives.core.CompletionRule;
import com.myhd2.hd2objectives.core.FailureRule;
import com.myhd2.hd2objectives.core.GuardTrigger;
import com.myhd2.hd2objectives.core.Json;
import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveTimelines;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.PlacementSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Parses one objective definition file into an {@link ObjectiveDefinition}
 *.
 *
 * <p><b>Why this is not written with Gson.</b> The parser has to run in the offline self-test
 * subset, which is compiled and executed with no Minecraft, NeoForge or Gson on the classpath
 * (section 38). More importantly, this is the <i>same</i> code the server runs: the self-test
 * feeds it the exact bytes of {@code data/hd2objectives/objectives/*.json}, so "the shipped
 * definitions parse" is a compile-time-checked fact rather than something a build script hopes.
 *
 * <p><b>Fail loudly, and by default.</b> Unknown keys are an error, not a warning. A typo such as
 * {@code "guardTriggerr"} would otherwise load as "no guard", and the resulting bug — an objective
 * that never spawns its guard — is invisible in every log line. A rejected file with the key name
 * in the message costs a designer thirty seconds; the silent version cost a live-test round.
 *
 * <p><b>Defaults are for tuning values, not for identity.</b> {@code id}, {@code type} and
 * {@code category} are required. Everything else may be omitted and falls back to a value the
 * definition's own constructor would accept, so a minimal file is valid and a complete one is
 * explicit.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public final class ObjectiveDefinitionParser {

    /** Every key this parser accepts at the root. Anything else is an error. */
    private static final Set<String> KNOWN_KEYS = Set.of(
            "id", "type", "category", "activationRadius", "interactionRadius",
            "guardProfile", "guardBaseBudget", "guardTrigger", "guardThresholdPercent",
            "completionRule", "failureRule", "timeoutTicks", "uiKey", "debugName", "tags",
            "footprint", "clearanceHeight", "placementSource", "typeConfig");

    private ObjectiveDefinitionParser() {
    }

    /**
     * Parses a definition from raw JSON text.
     *
     * @param sourceName where the text came from, for error messages
     * @throws ObjectiveDataException on any malformed, unknown or out-of-range field
     */
    public static ObjectiveDefinition parse(String sourceName, String jsonText) {
        Map<String, Object> root;
        try {
            root = Json.parseObject(jsonText);
        } catch (RuntimeException e) {
            throw new ObjectiveDataException(sourceName, "not valid JSON: " + e.getMessage(), e);
        }
        return parse(sourceName, root);
    }

    /** Parses a definition from an already-decoded object. */
    public static ObjectiveDefinition parse(String sourceName, Map<String, Object> root) {
        try {
            for (String key : root.keySet()) {
                if (!KNOWN_KEYS.contains(key)) {
                    throw new IllegalArgumentException("unknown key \"" + key
                            + "\"; known keys are " + new java.util.TreeSet<>(KNOWN_KEYS));
                }
            }
            String id = requireString(root, "id", sourceName);
            ObjectiveType type = ObjectiveType.parse(requireString(root, "type", sourceName));
            ObjectiveCategory category = ObjectiveCategory.parse(
                    requireString(root, "category", sourceName), null);
            String guardProfile = stringOf(root, "guardProfile", null);
            int guardBaseBudget = intOf(root, "guardBaseBudget", 0);
            GuardTrigger guardTrigger = GuardTrigger.parse(stringOf(root, "guardTrigger", "none"),
                    GuardTrigger.NONE);
            int guardThresholdPercent = intOf(root, "guardThresholdPercent",
                    guardTrigger.isProgressBased() ? 50 : 0);
            CompletionRule completionRule = CompletionRule.parse(
                    stringOf(root, "completionRule", defaultCompletionRule(type)), null);
            FailureRule failureRule = FailureRule.parse(stringOf(root, "failureRule", "none"),
                    FailureRule.NONE);
            int timeoutTicks = intOf(root, "timeoutTicks", 0);
            String uiKey = stringOf(root, "uiKey", id);
            String debugName = stringOf(root, "debugName", id);
            Set<String> tags = stringSetOf(root, "tags");
            String footprint = stringOf(root, "footprint", "single");
            double clearanceHeight = doubleOf(root, "clearanceHeight",
                    defaultClearance(type));
            PlacementSource placementSource = PlacementSource.parse(
                    stringOf(root, "placementSource", "manual"), PlacementSource.MANUAL);

            // The type block is parsed FIRST, because it is the authority for the two radii.
            //
            // This ordering is load-bearing and was wrong in the first cut. Both blocks can carry
            // `interactionRadius` and `activationRadius` - the type block because they are
            // genuinely type-specific numbers (a terminal's reach is not a radar's), the top level
            // because section 6 lists them as definition fields. Reading the type block first and
            // letting it win means a definition that states two different numbers gets ONE of them,
            // deterministically, instead of the top-level value quietly shadowing the type-specific
            // one and the file reading as if both applied.
            Object typeConfig = parseTypeConfig(sourceName, id, type, root.get("typeConfig"));
            double[] radii = radiiFor(root, typeConfig);
            double activationRadius = radii[0];
            double interactionRadius = radii[1];

            return new ObjectiveDefinition(id, type, category, activationRadius,
                    interactionRadius, guardProfile, guardBaseBudget, guardTrigger,
                    guardThresholdPercent, completionRule, failureRule, timeoutTicks, uiKey,
                    debugName, tags, footprint, clearanceHeight, placementSource, typeConfig);
        } catch (ObjectiveDataException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ObjectiveDataException(sourceName,
                    e.getMessage() == null ? e.toString() : e.getMessage(), e);
        }
    }

    /**
     * The two radii, with the type block taking precedence over the top level.
     *
     * <p>Only the terminal's {@code typeConfig} carries a radius pair: its reach is genuinely a
     * property of the console. The radar's and the nest's read from the top level, which is where
     * section 6 lists them.
     *
     * @return {@code {activationRadius, interactionRadius}}
     */
    private static double[] radiiFor(Map<String, Object> root, Object typeConfig) {
        if (typeConfig instanceof ObjectiveTypeConfig.TerminalConfig terminal) {
            return new double[] {terminal.activationRadius(), terminal.interactionRadius()};
        }
        double activation = doubleOf(root, "activationRadius", 12.0);
        double interaction = doubleOf(root, "interactionRadius", 4.0);
        return new double[] {activation, interaction};
    }

    private static String defaultCompletionRule(ObjectiveType type) {
        return switch (type) {
            case TERMINAL_UPLOAD -> "progress_full";
            case RADAR_STATION -> "final_step";
            case TERMINID_NEST -> "node_count";
        };
    }

    private static double defaultClearance(ObjectiveType type) {
        return switch (type) {
            case TERMINAL_UPLOAD -> 3.0;
            case RADAR_STATION -> 5.0;
            case TERMINID_NEST -> 4.0;
        };
    }

    // ------------------------------------------------------------------ type config

    /**
     * Parses the per-type block.
     *
     * <p>A missing block falls back to the type's default rather than erroring: a definition only
     * needs to state the numbers it disagrees with. A block whose shape does not match the
     * declared type <b>is</b> an error, because that means somebody changed one and not the other
     * — the exact mismatch {@link ObjectiveDefinition}'s constructor already refuses at runtime,
     * caught earlier and with a file name attached.
     */
    private static Object parseTypeConfig(String sourceName, String id, ObjectiveType type,
                                          Object raw) {
        boolean present = raw != null;
        Map<String, Object> block = Map.of();
        if (present) {
            if (!(raw instanceof Map<?, ?> map)) {
                throw new ObjectiveDataException(sourceName,
                        "typeConfig must be an object but was " + Json.describe(raw));
            }
            block = toStringKeyedMap(map, sourceName, "typeConfig");
        }
        return switch (type) {
            case TERMINAL_UPLOAD -> parseTerminal(sourceName, block, present);
            case RADAR_STATION -> parseRadar(sourceName, block, present);
            case TERMINID_NEST -> parseNest(sourceName, block, present);
        };
    }

    private static ObjectiveTypeConfig.TerminalConfig parseTerminal(String sourceName,
                                                                    Map<String, Object> block,
                                                                    boolean present) {
        if (!present) {
            return ObjectiveTypeConfig.TerminalConfig.DEFAULT;
        }
        checkKeys(sourceName, "typeConfig", block, Set.of("uploadSeconds", "verifySeconds",
                "interactionRadius", "activationRadius", "guardThresholdPercent",
                "pauseWhenEmpty", "playersStackProgress"));
        ObjectiveTypeConfig.TerminalConfig d = ObjectiveTypeConfig.TerminalConfig.DEFAULT;
        double uploadSeconds = doubleOf(block, "uploadSeconds", d.uploadSeconds());
        double verifySeconds = doubleOf(block, "verifySeconds", d.verifySeconds());
        double interactionRadius = doubleOf(block, "interactionRadius", d.interactionRadius());
        double activationRadius = doubleOf(block, "activationRadius", d.activationRadius());
        int threshold = intOf(block, "guardThresholdPercent", d.guardThresholdPercent());
        boolean pause = boolOf(block, "pauseWhenEmpty", d.pauseWhenEmpty());
        boolean stack = boolOf(block, "playersStackProgress", d.playersStackProgress());
        int uploadTicks = Math.max(1, ObjectiveTimelines.ticks(uploadSeconds));
        return new ObjectiveTypeConfig.TerminalConfig(uploadSeconds, verifySeconds,
                interactionRadius, activationRadius, 100.0 / uploadTicks,
                ObjectiveTimelines.ticks(verifySeconds), threshold, pause, stack);
    }

    private static ObjectiveTypeConfig.RadarConfig parseRadar(String sourceName,
                                                              Map<String, Object> block,
                                                              boolean present) {
        if (!present) {
            return ObjectiveTypeConfig.RadarConfig.DEFAULT;
        }
        checkKeys(sourceName, "typeConfig", block, Set.of("targetSource", "debugTargetAzimuth",
                "debugTargetElevation", "toleranceDegrees", "holdSeconds", "holdTicks",
                "stepDegrees", "maxStepDegrees", "minElevation", "maxElevation", "maxOperators",
                "operatorTimeoutTicks", "adjustsPerSecond", "minTargetElevation",
                "maxTargetElevation", "requireConfirm"));
        ObjectiveTypeConfig.RadarConfig d = ObjectiveTypeConfig.RadarConfig.DEFAULT;
        ObjectiveTypeConfig.RadarConfig.TargetSource targetSource =
                ObjectiveTypeConfig.RadarConfig.TargetSource.parse(
                        stringOf(block, "targetSource", d.targetSource().name().toLowerCase(
                                Locale.ROOT)), d.targetSource());
        double debugAzimuth = doubleOf(block, "debugTargetAzimuth", d.debugTargetAzimuth());
        double debugElevation = doubleOf(block, "debugTargetElevation", d.debugTargetElevation());
        double tolerance = doubleOf(block, "toleranceDegrees", d.toleranceDegrees());
        int holdTicks = block.containsKey("holdTicks")
                ? intOf(block, "holdTicks", d.holdTicks())
                : ObjectiveTimelines.ticks(doubleOf(block, "holdSeconds",
                        d.holdTicks() / (double) ObjectiveTimelines.TICKS_PER_SECOND));
        double stepDegrees = doubleOf(block, "stepDegrees", d.stepDegrees());
        double maxStep = doubleOf(block, "maxStepDegrees", Math.max(stepDegrees, d.maxStepDegrees()));
        double minElevation = doubleOf(block, "minElevation", d.minElevation());
        double maxElevation = doubleOf(block, "maxElevation", d.maxElevation());
        int maxOperators = intOf(block, "maxOperators", d.maxOperators());
        int operatorTimeout = intOf(block, "operatorTimeoutTicks", d.operatorTimeoutTicks());
        int adjustsPerSecond = intOf(block, "adjustsPerSecond", d.adjustsPerSecond());
        double minTargetElevation = doubleOf(block, "minTargetElevation",
                d.minTargetElevation());
        double maxTargetElevation = doubleOf(block, "maxTargetElevation",
                d.maxTargetElevation());
        boolean requireConfirm = boolOf(block, "requireConfirm", d.requireConfirm());
        return new ObjectiveTypeConfig.RadarConfig(targetSource, debugAzimuth, debugElevation,
                tolerance, holdTicks, stepDegrees, maxStep, minElevation, maxElevation,
                maxOperators, operatorTimeout, adjustsPerSecond, minTargetElevation,
                maxTargetElevation, requireConfirm);
    }

    private static ObjectiveTypeConfig.NestConfig parseNest(String sourceName,
                                                            Map<String, Object> block,
                                                            boolean present) {
        if (!present) {
            return ObjectiveTypeConfig.NestConfig.DEFAULT;
        }
        checkKeys(sourceName, "typeConfig", block, Set.of("requiredNodes", "nodes", "nodeHealth",
                "nodeHealthJitter", "nodeRadius", "requiresExplosion", "explosionDamage",
                "gunDamage", "guardThresholdPercent", "destroyRadius",
                "boreDemolitionThreshold", "shellDemolitionThreshold", "boreRadius"));
        ObjectiveTypeConfig.NestConfig d = ObjectiveTypeConfig.NestConfig.DEFAULT;
        int requiredNodes = intOf(block, "requiredNodes", d.requiredNodes());
        List<ObjectiveTypeConfig.NestNodeSpec> nodes = parseNodes(sourceName, block.get("nodes"),
                d.nodes());
        double nodeHealth = doubleOf(block, "nodeHealth", d.nodeHealth());
        double jitter = doubleOf(block, "nodeHealthJitter", d.nodeHealthJitter());
        double radius = doubleOf(block, "nodeRadius", d.nodeRadius());
        boolean requiresExplosion = boolOf(block, "requiresExplosion", d.requiresExplosion());
        double explosionDamage = doubleOf(block, "explosionDamage", d.explosionDamage());
        double gunDamage = doubleOf(block, "gunDamage",
                requiresExplosion ? 0.0 : Math.max(1.0, d.explosionDamage() / 10.0));
        int threshold = intOf(block, "guardThresholdPercent", d.guardThresholdPercent());
        double destroyRadius = doubleOf(block, "destroyRadius", d.destroyRadius());
        // The demolition thresholds. Both are editable per nest because they are the nest's
        // difficulty knob: lowering `shellDemolitionThreshold` makes a nest that any grenade can
        // crack, raising it makes one that needs a barrage.
        int boreThreshold = intOf(block, "boreDemolitionThreshold",
                ObjectiveTypeConfig.NestConfig.BORE_DEMOLITION_THRESHOLD);
        int shellThreshold = intOf(block, "shellDemolitionThreshold",
                ObjectiveTypeConfig.NestConfig.SHELL_DEMOLITION_THRESHOLD);
        double boreRadius = doubleOf(block, "boreRadius", d.boreRadius());
        return new ObjectiveTypeConfig.NestConfig(requiredNodes, nodes, nodeHealth, jitter, radius,
                requiresExplosion, explosionDamage, gunDamage, threshold, destroyRadius,
                boreThreshold, shellThreshold, boreRadius);
    }

    private static List<ObjectiveTypeConfig.NestNodeSpec> parseNodes(String sourceName,
                                                                     Object raw,
                                                                     List<ObjectiveTypeConfig
                                                                             .NestNodeSpec> fallback) {
        if (raw == null) {
            return fallback;
        }
        if (!(raw instanceof List<?> list)) {
            throw new ObjectiveDataException(sourceName,
                    "typeConfig.nodes must be an array but was " + Json.describe(raw));
        }
        List<ObjectiveTypeConfig.NestNodeSpec> nodes = new ArrayList<>(list.size());
        int index = 0;
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> map)) {
                throw new ObjectiveDataException(sourceName,
                        "typeConfig.nodes[" + index + "] must be an object but was "
                                + Json.describe(element));
            }
            Map<String, Object> node = toStringKeyedMap(map, sourceName,
                    "typeConfig.nodes[" + index + "]");
            checkKeys(sourceName, "typeConfig.nodes[" + index + "]", node,
                    Set.of("id", "dx", "dy", "dz", "healthMultiplier"));
            nodes.add(new ObjectiveTypeConfig.NestNodeSpec(
                    requireString(node, "id", sourceName),
                    doubleOf(node, "dx", 0.0),
                    doubleOf(node, "dy", 0.0),
                    doubleOf(node, "dz", 0.0),
                    doubleOf(node, "healthMultiplier", 1.0)));
            index++;
        }
        return nodes;
    }

    // ------------------------------------------------------------------ field helpers

    private static Map<String, Object> toStringKeyedMap(Map<?, ?> raw, String sourceName,
                                                        String what) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new ObjectiveDataException(sourceName,
                        what + " has a non-string key: " + entry.getKey());
            }
            out.put(key, entry.getValue());
        }
        return out;
    }

    private static void checkKeys(String sourceName, String what, Map<String, Object> block,
                                  Set<String> allowed) {
        for (String key : block.keySet()) {
            if (!allowed.contains(key)) {
                throw new ObjectiveDataException(sourceName, what + " has unknown key \"" + key
                        + "\"; known keys are " + new java.util.TreeSet<>(allowed));
            }
        }
    }

    private static String requireString(Map<String, Object> map, String key, String sourceName) {
        Object value = map.get(key);
        if (value == null) {
            throw new ObjectiveDataException(sourceName, "missing required key \"" + key + "\"");
        }
        if (!(value instanceof String s) || s.isBlank()) {
            throw new ObjectiveDataException(sourceName, "\"" + key + "\" must be a non-empty "
                    + "string but was " + Json.describe(value));
        }
        return s;
    }

    private static String stringOf(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException("\"" + key + "\" must be a string but was "
                    + Json.describe(value));
        }
        return s;
    }

    private static double doubleOf(Map<String, Object> map, String key, double fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("\"" + key + "\" must be finite but was " + d);
            }
            return d;
        }
        if (value instanceof String s) {
            // A number written as a JSON string is a real authoring mistake (hand-edited files do
            // it constantly) and accepting it here is cheaper than a support round-trip.
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("\"" + key + "\" is not a number: \"" + s
                        + "\"");
            }
        }
        throw new IllegalArgumentException("\"" + key + "\" must be a number but was "
                + Json.describe(value));
    }

    private static int intOf(Map<String, Object> map, String key, int fallback) {
        double d = doubleOf(map, key, fallback);
        if (d != Math.rint(d)) {
            throw new IllegalArgumentException("\"" + key + "\" must be a whole number but was "
                    + d);
        }
        if (d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("\"" + key + "\" is outside the integer range");
        }
        return (int) d;
    }

    private static boolean boolOf(Map<String, Object> map, String key, boolean fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException("\"" + key + "\" must be true or false but was "
                + Json.describe(value));
    }

    private static Set<String> stringSetOf(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return Set.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("\"" + key + "\" must be an array of strings but "
                    + "was " + Json.describe(value));
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object element : list) {
            if (!(element instanceof String s) || s.isBlank()) {
                throw new IllegalArgumentException("\"" + key + "\" entries must be non-empty "
                        + "strings but one was " + Json.describe(element));
            }
            out.add(s.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /**
     * A definition file that could not be loaded.
     *
     * <p>Carries the source name so the message names the file. Without it, a rejected definition
     * in a directory of six produces "typeConfig.nodes[2].dz is not a number" with no way to tell
     * which file to open.
     */
    public static final class ObjectiveDataException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final String sourceName;

        public ObjectiveDataException(String sourceName, String message) {
            this(sourceName, message, null);
        }

        public ObjectiveDataException(String sourceName, String message, Throwable cause) {
            super(sourceName + ": " + message, cause);
            this.sourceName = sourceName;
        }

        public String sourceName() {
            return sourceName;
        }
    }

    // ------------------------------------------------------------------ whole-directory load

    /**
     * The result of loading a whole directory of definition files.
     *
     * @param registry the snapshot the runtime will read
     * @param problems one message per rejected file, empty when everything loaded
     * @param loaded   how many files were accepted
     */
    public record LoadResult(ObjectiveDefinitionRegistry registry, List<String> problems,
                             int loaded) {

        public boolean isHealthy() {
            return problems.isEmpty();
        }
    }

    /**
     * Parses a whole directory of definitions.
     *
     * <p><b>This is the production load algorithm.</b> {@code ObjectiveDefinitionLoader} does
     * nothing but read resources into a map and call this, and the offline self-test calls it with
     * the shipped files' bytes. One algorithm, two callers — so "the shipped definitions parse" is
     * the same statement as "the server can load them", rather than a test that passes while the
     * server fails.
     *
     * <p>Files are processed in the order given; a caller wanting reproducibility sorts first.
     * A file that fails is recorded and skipped: one typo must not remove the other five
     * objectives from a mission.
     */
    public static LoadResult parseAll(Map<String, String> filesBySourceName) {
        Map<String, ObjectiveDefinition> parsed = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        int loaded = 0;
        for (Map.Entry<String, String> entry : filesBySourceName.entrySet()) {
            String sourceName = entry.getKey();
            try {
                ObjectiveDefinition definition = parse(sourceName, entry.getValue());
                String key = ObjectiveDefinitionRegistry.normalize(definition.id());
                if (parsed.containsKey(key)) {
                    // Two files, one id. Keeping the first and naming the file is the only
                    // answer that does not silently change which definition a mission runs.
                    problems.add(sourceName + ": duplicate definition id \"" + definition.id()
                            + "\" (another file already claimed it); this file was ignored");
                    continue;
                }
                parsed.put(key, definition);
                loaded++;
            } catch (ObjectiveDataException e) {
                problems.add(e.getMessage());
            } catch (RuntimeException e) {
                problems.add(sourceName + ": " + e);
            }
        }
        ObjectiveDefinitionRegistry registry;
        try {
            registry = ObjectiveDefinitionRegistry.of(parsed.values());
        } catch (RuntimeException e) {
            problems.add("registry build failed: " + e.getMessage());
            registry = ObjectiveDefinitionRegistry.EMPTY;
        }
        // Step chains are validated eagerly: a chain that loops or has no terminal step would
        // otherwise be discovered by a player standing at an objective that never finishes.
        for (ObjectiveDefinition definition : registry.all()) {
            try {
                ObjectiveTimelines.forDefinition(definition);
            } catch (RuntimeException e) {
                problems.add(definition.id() + ": step chain is invalid: " + e.getMessage());
            }
        }
        return new LoadResult(registry, List.copyOf(problems), loaded);
    }
}
