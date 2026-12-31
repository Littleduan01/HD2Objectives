package com.myhd2.hd2objectives.data;

import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The immutable snapshot of loaded objective definitions.
 *
 * <p>One snapshot object, replaced atomically on reload. A running mission therefore cannot see a
 * definition set that is half old and half new, which is the failure a mutable registry would
 * produce: an objective created before the reload and one created after would disagree about what
 * the same id means.
 *
 * <p><b>Pure JDK.</b> The loader reads files through Minecraft's resource manager, but the
 * snapshot itself is plain data, so the offline self-test can build one from the shipped files and
 * assert what the runtime will actually see.
 */
public final class ObjectiveDefinitionRegistry {

    /**
     * A snapshot with nothing in it -what a server sees before the first reload.
     *
     * <p>Built through {@link #of} rather than by calling the constructor with three empty
     * collections: {@code List.of()} carries no element type, and the compiler cannot tell which of
     * the three parameters it belongs to. Going through the factory also means an empty registry is
     * guaranteed to have the same shape as a loaded one.
     */
    public static final ObjectiveDefinitionRegistry EMPTY =
            new ObjectiveDefinitionRegistry(Map.of(), Map.of(), List.of());

    private final Map<String, ObjectiveDefinition> byId;
    private final Map<String, List<ObjectiveDefinition>> byType;
    private final List<String> problems;

    private ObjectiveDefinitionRegistry(Map<String, ObjectiveDefinition> byId,
                                        Map<String, List<ObjectiveDefinition>> byType,
                                        List<String> problems) {
        this.byId = Collections.unmodifiableMap(byId);
        this.byType = Collections.unmodifiableMap(byType);
        this.problems = List.copyOf(problems);
    }

    /**
     * Builds a snapshot from parsed definitions.
     *
     * <p>Duplicate ids are rejected rather than last-wins: two files claiming
     * {@code hd2objectives:terminal_upload} is a packaging mistake, and silently keeping one of
     * them makes "which one am I running?" unanswerable -the same class of bug the work order's
     * POC marking exists to prevent elsewhere.
     *
     * @throws IllegalArgumentException on a duplicate id
     */
    public static ObjectiveDefinitionRegistry of(Collection<ObjectiveDefinition> definitions) {
        Map<String, ObjectiveDefinition> byId = new LinkedHashMap<>();
        Map<String, List<ObjectiveDefinition>> byType = new TreeMap<>();
        List<String> problems = new ArrayList<>();
        for (ObjectiveDefinition definition : definitions) {
            String key = normalize(definition.id());
            ObjectiveDefinition previous = byId.put(key, definition);
            if (previous != null) {
                throw new IllegalArgumentException("duplicate objective definition id \""
                        + definition.id() + "\"");
            }
            byType.computeIfAbsent(definition.type().id(), k -> new ArrayList<>())
                    .add(definition);
        }
        return new ObjectiveDefinitionRegistry(byId, byType, problems);
    }

    /** The id form used for lookup: lowercase, and without a leading namespace if unqualified. */
    public static String normalize(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        return colon < 0 ? trimmed : trimmed.substring(colon + 1);
    }

    // ------------------------------------------------------------------ lookup

    /**
     * Looks a definition up.
     *
     * <p>Accepts the bare id ({@code terminal_upload}) and the namespaced one
     * ({@code hd2objectives:terminal_upload}) and returns the same object for both. The reason is
     * ergonomic and safety-critical at once: a debug command should not need a namespace, but a
     * JSON file and a log line should carry one, and two spellings that resolve to two different
     * definitions would be a bug in the making.
     */
    public ObjectiveDefinition get(String id) {
        return byId.get(normalize(id));
    }

    public boolean contains(String id) {
        return byId.containsKey(normalize(id));
    }

    public int size() {
        return byId.size();
    }

    public boolean isEmpty() {
        return byId.isEmpty();
    }

    /** Every definition, in load order. */
    public Collection<ObjectiveDefinition> all() {
        return byId.values();
    }

    /** Every definition of one type, in load order. */
    public List<ObjectiveDefinition> ofType(com.myhd2.hd2objectives.core.ObjectiveType type) {
        return byType.getOrDefault(type.id(), List.of());
    }

    /** Every definition of one category, in load order. */
    public List<ObjectiveDefinition> ofCategory(ObjectiveCategory category) {
        List<ObjectiveDefinition> out = new ArrayList<>();
        for (ObjectiveDefinition definition : byId.values()) {
            if (definition.category() == category) {
                out.add(definition);
            }
        }
        return out;
    }

    /** Every definition carrying a tag. Used by the future mission layout pass. */
    public List<ObjectiveDefinition> withTag(String tag) {
        List<ObjectiveDefinition> out = new ArrayList<>();
        if (tag == null) {
            return out;
        }
        for (ObjectiveDefinition definition : byId.values()) {
            if (definition.hasTag(tag)) {
                out.add(definition);
            }
        }
        return out;
    }

    /** The ids, sorted, for the {@code list} command and for a reproducible log line. */
    public List<String> ids() {
        List<String> out = new ArrayList<>(byId.keySet());
        Collections.sort(out);
        return out;
    }

    /** Every distinct tag in use. */
    public Set<String> tags() {
        Set<String> out = new LinkedHashSet<>();
        for (ObjectiveDefinition definition : byId.values()) {
            out.addAll(definition.tags());
        }
        return out;
    }

    /** Problems found while loading; empty is the healthy state. */
    public List<String> problems() {
        return problems;
    }

    public boolean isHealthy() {
        return problems.isEmpty();
    }

    /** One line per definition, for the reload log. */
    public String describe() {
        StringBuilder sb = new StringBuilder("definitions=").append(byId.size());
        for (String type : byType.keySet()) {
            sb.append(' ').append(type).append('=').append(byType.get(type).size());
        }
        return sb.toString();
    }
}
