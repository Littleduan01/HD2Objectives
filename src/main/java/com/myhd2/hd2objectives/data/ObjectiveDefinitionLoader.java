package com.myhd2.hd2objectives.data;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.neoforge.event.AddReloadListenerEvent;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads every objective definition from {@code data/hd2objectives/objectives/*.json}
 *.
 *
 * <p>Read on startup and on a datapack reload, then held as one immutable snapshot
 * ({@link ObjectiveDefinitionRegistry}). The runtime never reads a file.
 *
 * <p><b>This class only reads bytes.</b> Every decision about what a definition means — required
 * fields, unknown keys, duplicate ids, broken step chains — belongs to
 * {@link ObjectiveDefinitionParser#parseAll}, which the offline self-test also calls. That split
 * is deliberate: it means the headers of the shipped files are checked by the same code the server
 * runs, not by a test that reimplements the rules.
 *
 * <p><b>Empty is not an error, but it is reported.</b> A server whose datapack lacks the directory
 * gets an empty snapshot and a warning naming the path. The framework still loads and
 * {@code /hd2objective list} says the registry is empty, which is a far better failure than a crash
 * in mod construction — and it is why the shipped definitions live inside the mod jar rather than
 * only in a world datapack.
 */
public final class ObjectiveDefinitionLoader {

    /**
     * Resource-manager directory, relative to {@code data/}.
     *
     * <p>{@code listResources} prefixes {@code data/<namespace>/} itself, so this is the path after
     * the namespace. It matches the task's suggested
     * {@code data/hd2objectives/objectives/*.json} exactly.
     */
    public static final String DIRECTORY = "objectives";

    /** The suffix every definition file must carry. */
    public static final String SUFFIX = ".json";

    private static volatile ObjectiveDefinitionRegistry current = ObjectiveDefinitionRegistry.EMPTY;

    private ObjectiveDefinitionLoader() {
    }

    /** The snapshot every runtime path reads. Never touches a file. */
    public static ObjectiveDefinitionRegistry current() {
        return current;
    }

    public static void onAddReloadListener(AddReloadListenerEvent event) {
        event.addListener((ResourceManagerReloadListener) ObjectiveDefinitionLoader::load);
    }

    /**
     * Reloads every definition.
     *
     * <p>Package-visible so the offline self-test can drive the same code path a reload does; there
     * is no second entry point.
     */
    static void load(ResourceManager manager) {
        Map<ResourceLocation, Resource> found = manager.listResources(DIRECTORY,
                id -> id.getPath().endsWith(SUFFIX)
                        && id.getNamespace().equals(HD2Objectives.MOD_ID));

        if (found.isEmpty()) {
            current = ObjectiveDefinitionRegistry.EMPTY;
            HD2Objectives.logger().warn(
                    "[HD2Objectives] no objective definitions found under data/{}/{}/ - the "
                            + "registry is empty and /hd2objective create knows no types",
                    HD2Objectives.MOD_ID, DIRECTORY);
            return;
        }

        // Sorted by resource id so two servers loading the same pack produce the same registry
        // order. Without this the order is the pack's iteration order, which is stable in practice
        // and guaranteed nowhere - and "the ids came out in a different order" is a difference
        // that shows up as an unreproducible command listing.
        List<ResourceLocation> ordered = new ArrayList<>(found.keySet());
        ordered.sort(Comparator.comparing(ResourceLocation::toString));

        Map<String, String> texts = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (ResourceLocation fileId : ordered) {
            try (InputStream stream = found.get(fileId).open()) {
                texts.put(fileId.toString(),
                        new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                problems.add(fileId + ": could not be read: " + e.getMessage());
            }
        }

        ObjectiveDefinitionParser.LoadResult result = ObjectiveDefinitionParser.parseAll(texts);
        problems.addAll(result.problems());
        current = result.registry();
        log(problems, result.loaded());
    }

    private static void log(List<String> problems, int loaded) {
        HD2Objectives.logger().info("[HD2Objectives] objective definitions loaded: {} ({})",
                loaded, current.describe());
        for (String problem : problems) {
            HD2Objectives.logger().error("[HD2Objectives] definition problem: {}", problem);
        }
        if (!problems.isEmpty()) {
            HD2Objectives.logger().warn("[HD2Objectives] {} definition problem(s) - the affected "
                    + "objectives are unavailable, the rest are live", problems.size());
        }
    }

    /**
     * Replaces the snapshot directly.
     *
     * <p>For tests and for a future config-driven path; production reloads go through
     * {@link #load}. Restores {@link ObjectiveDefinitionRegistry#EMPTY} when handed null.
     */
    public static void install(ObjectiveDefinitionRegistry registry) {
        current = registry == null ? ObjectiveDefinitionRegistry.EMPTY : registry;
    }

    /**
     * Parses one already-read definition through the production code path.
     *
     * <p>Exists so a caller holding text (a test, a command that wants to validate a pasted
     * definition) does not need a resource manager — and so it cannot drift from what the server
     * does, because it <b>is</b> what the server does.
     */
    public static ObjectiveDefinition parseText(String sourceName, String text) {
        return ObjectiveDefinitionParser.parse(sourceName, text);
    }

    /** Parses a whole directory of already-read definitions. See {@link #parseText}. */
    public static ObjectiveDefinitionParser.LoadResult parseAll(Map<String, String> files) {
        return ObjectiveDefinitionParser.parseAll(files);
    }
}
