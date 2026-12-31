package com.myhd2.hd2objectives.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveMissionResult;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.PlacementSource;
import com.myhd2.hd2objectives.data.ObjectiveDefinitionLoader;
import com.myhd2.hd2objectives.data.ObjectiveDefinitionRegistry;
import com.myhd2.hd2objectives.server.MissionObjectiveDirector;
import com.myhd2.hd2objectives.server.NestComponent;
import com.myhd2.hd2objectives.server.ObjectiveBroadcaster;
import com.myhd2.hd2objectives.server.ObjectiveDirectors;
import com.myhd2.hd2objectives.server.ServerObjectiveHooks;
import com.myhd2.hd2objectives.server.RadarComponent;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * {@code /hd2objective ...} — the debug and inspection surface.
 *
 * <p>Section 36 lists the required subcommands and one more requirement that shapes every line in
 * this file: <b>"debug overrides must be visibly overrides."</b> So every mutating subcommand here
 * prints the word {@code DEBUG}, every completion it performs is recorded as
 * {@link com.myhd2.hd2objectives.core.ObjectiveConclusion#DEBUG_COMPLETED} rather than as a gameplay
 * success, and the mission result distinguishes it. A mission result produced by typing commands
 * must never be mistakable for one produced by playing.
 *
 * <p>Nothing here runs on a tick. Every subcommand is evaluated once, when typed, which is what
 * keeps the debug surface out of the performance budget (section 45).
 */
public final class HD2ObjectiveCommand {

    /** Radius the commands look for a subject in when no id is given. */
    private static final double NEARBY_RADIUS = 48.0;

    private HD2ObjectiveCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("hd2objective")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("list").executes(HD2ObjectiveCommand::list))
                .then(Commands.literal("info")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(HD2ObjectiveCommand::suggestInstances)
                                .executes(HD2ObjectiveCommand::info)))
                .then(Commands.literal("create")
                        .then(Commands.argument("type", StringArgumentType.word())
                                .suggests(HD2ObjectiveCommand::suggestDefinitions)
                                .executes(context -> create(context,
                                        StringArgumentType.getString(context, "type"), null))
                                // An explicit position, for callers that have no meaningful one of
                                // their own. The console defaults to (0, 0, 0), and a mission world
                                // is a flat plain whose surface is at platformY - 1, so an
                                // objective created from RCON without coordinates lands inside
                                // solid stone where nobody can see or reach it.
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                .then(Commands.argument("z",
                                                                IntegerArgumentType.integer())
                                                        .executes(context -> create(context,
                                                                StringArgumentType.getString(context,
                                                                        "type"),
                                                                new BlockPos(
                                                                        IntegerArgumentType
                                                                                .getInteger(context,
                                                                                        "x"),
                                                                        IntegerArgumentType
                                                                                .getInteger(context,
                                                                                        "y"),
                                                                        IntegerArgumentType
                                                                                .getInteger(context,
                                                                                        "z")))))))))
                .then(Commands.literal("activate")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(HD2ObjectiveCommand::suggestInstances)
                                .executes(HD2ObjectiveCommand::activate)))
                .then(Commands.literal("complete")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(HD2ObjectiveCommand::suggestInstances)
                                .executes(HD2ObjectiveCommand::complete)))
                .then(Commands.literal("fail")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(HD2ObjectiveCommand::suggestInstances)
                                .executes(HD2ObjectiveCommand::fail)))
                .then(Commands.literal("remove")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(HD2ObjectiveCommand::suggestInstances)
                                .executes(HD2ObjectiveCommand::remove)))
                .then(Commands.literal("status").executes(HD2ObjectiveCommand::status))
                .then(Commands.literal("worlds").executes(context -> {
                    CommandSourceStack source = context.getSource();
                    source.sendSuccess(() -> Component.literal("mission worlds: "
                            + describedWorlds()), false);
                    return 1;
                }))
                .then(Commands.literal("world")
                        .then(Commands.argument("name", ResourceLocationArgument.id())
                                .executes(context -> selectWorld(context,
                                        ResourceLocationArgument.getId(context, "name")
                                                .toString()))))
                .then(Commands.literal("load")
                        .then(Commands.argument("dimension", ResourceLocationArgument.id())
                                .executes(context -> loadDimension(context,
                                        ResourceLocationArgument.getId(context, "dimension")
                                                .toString()))))
                .then(Commands.literal("result").executes(HD2ObjectiveCommand::result))
                .then(Commands.literal("selftest").executes(HD2ObjectiveCommand::selftest))
                .then(Commands.literal("guard")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(HD2ObjectiveCommand::suggestInstances)
                                .executes(context -> guard(context, null))
                                .then(Commands.argument("trigger", StringArgumentType.word())
                                        .suggests((context, builder) -> {
                                            for (com.myhd2.hd2objectives.core.GuardTrigger trigger
                                                    : com.myhd2.hd2objectives.core.GuardTrigger
                                                            .values()) {
                                                if (!trigger.isNone()) {
                                                    builder.suggest(trigger.id());
                                                }
                                            }
                                            return builder.buildFuture();
                                        })
                                        .executes(context -> guard(context,
                                                StringArgumentType.getString(context,
                                                        "trigger"))))))
                .then(Commands.literal("reload").executes(HD2ObjectiveCommand::reload))
                .then(Commands.literal("radar")
                        .then(Commands.literal("target")
                                .then(Commands.argument("id", StringArgumentType.string())
                                        .suggests(HD2ObjectiveCommand::suggestRadars)
                                        .then(Commands.argument("azimuth",
                                                        DoubleArgumentType.doubleArg(-360.0, 360.0))
                                                .then(Commands.argument("elevation",
                                                                DoubleArgumentType.doubleArg(-90.0,
                                                                        90.0))
                                                        .executes(HD2ObjectiveCommand::radarTarget)))))
                        .then(Commands.literal("set")
                                .then(Commands.argument("id", StringArgumentType.string())
                                        .suggests(HD2ObjectiveCommand::suggestRadars)
                                        .then(Commands.argument("azimuth",
                                                        DoubleArgumentType.doubleArg(-360.0, 360.0))
                                                .then(Commands.argument("elevation",
                                                                DoubleArgumentType.doubleArg(-90.0,
                                                                        90.0))
                                                        .executes(HD2ObjectiveCommand::radarSet)))))
                .then(Commands.literal("nest")
                        .then(Commands.literal("destroy")
                                .then(Commands.argument("id", StringArgumentType.string())
                                        .suggests(HD2ObjectiveCommand::suggestNests)
                                        .then(Commands.argument("node",
                                                        StringArgumentType.word())
                                                .executes(context -> nestDestroy(context,
                                                        StringArgumentType.getString(context,
                                                                "node"))))
                                        .executes(context -> nestDestroy(context, "*")))))));
    }

    // ------------------------------------------------------------------ list / info / status

    private static int list(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveDefinitionRegistry definitions = ObjectiveDefinitionLoader.current();
        MissionObjectiveDirector director = directorFor(source);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "objective definitions: %d | %s", definitions.size(), definitions.describe())),
                false);
        for (ObjectiveDefinition definition : definitions.all()) {
            source.sendSuccess(() -> Component.literal("  " + definition.describe()), false);
        }
        if (definitions.isEmpty()) {
            source.sendSuccess(() -> Component.literal(
                    "  (none loaded - check that data/hd2objectives/objectives/ exists in the "
                            + "mod jar or the world's datapack)"), false);
        }
        if (director == null) {
            source.sendSuccess(() -> Component.literal(
                    "live objectives: none (this world is not a mission world; a mission world is "
                            + "named mission_<id>)"), false);
            return 1;
        }
        List<ObjectiveInstance> instances = new ArrayList<>(director.registry().all());
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "live objectives: %d (live=%d revision=%d)", instances.size(),
                director.registry().liveCount(), director.revision())), false);
        for (ObjectiveInstance instance : instances) {
            source.sendSuccess(() -> Component.literal("  " + describeInstance(instance)), false);
        }
        return Math.max(1, instances.size());
    }

    private static int info(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        MissionObjectiveDirector director = directorFor(source);
        source.sendSuccess(() -> Component.literal("objective " + instance.shortId()
                + " (" + instance.instanceId() + ")"), false);
        source.sendSuccess(() -> Component.literal("  definition: "
                + instance.definition().describe()), false);
        source.sendSuccess(() -> Component.literal("  state: " + instance.state()
                + " conclusion=" + instance.conclusion()
                + " step=" + instance.timeline().describe()), false);
        source.sendSuccess(() -> Component.literal("  anchor: " + instance.anchorDescribe()
                + " world=" + instance.worldKey()
                + " source=" + instance.placementSource().id()
                + " seed=" + instance.seed() + " serial=" + instance.serial()), false);
        source.sendSuccess(() -> Component.literal("  ticks: created=" + instance.createdTick()
                + " available=" + instance.availableTick()
                + " activated=" + instance.activatedTick()
                + " completed=" + instance.completedTick()
                + " duration=" + instance.durationTicks(source.getServer().getTickCount())), false);
        source.sendSuccess(() -> Component.literal("  " + instance.guardState().describe()), false);
        if (director != null && director.componentFor(instance) != null) {
            var component = director.componentFor(instance);
            source.sendSuccess(() -> Component.literal("  component: "
                    + component.debugDescribe(instance)), false);
        }
        if (!instance.runtimeView().isEmpty() || !instance.runtimeTextView().isEmpty()) {
            source.sendSuccess(() -> Component.literal("  runtime: " + instance.runtimeView()
                    + " " + instance.runtimeTextView()), false);
        }
        return 1;
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The director a command should act on.
     *
     * <p>The command source's own level is the wrong answer when the command comes from the console:
     * the console sits in the node's main level (the lobby), which is never the mission world, so
     * every subcommand would answer "not a mission world" while a mission is in fact running. This
     * resolves - in order - a player's own level, then an explicitly selected world, then the only
     * mission world when there is exactly one.
     *
     * <p>The "exactly one" fallback is deliberate and bounded: with a single mission world there is
     * no ambiguity to resolve, and requiring a selection would make the common case unusable from
     * RCON. With two, the caller is told to pick one rather than silently operating on the wrong
     * mission.
     */
    private static MissionObjectiveDirector directorFor(CommandSourceStack source) {
        if (source.getEntity() instanceof ServerPlayer player
                && player.level() instanceof ServerLevel playerLevel) {
            MissionObjectiveDirector fromPlayer = ObjectiveDirectors.of(playerLevel);
            if (fromPlayer != null) {
                return fromPlayer;
            }
        }
        if (selectedWorld != null) {
            MissionObjectiveDirector selected = ObjectiveDirectors.all().stream()
                    .filter(candidate -> candidate.worldKey().contains(selectedWorld))
                    .findFirst().orElse(null);
            if (selected != null) {
                return selected;
            }
        }
        MissionObjectiveDirector fromLevel = ObjectiveDirectors.of(source.getLevel());
        if (fromLevel != null) {
            return fromLevel;
        }
        List<MissionObjectiveDirector> all = ObjectiveDirectors.all();
        return all.size() == 1 ? all.get(0) : null;
    }

    /**
     * The world name a console caller last selected with {@code /hd2objective world <name>}, or
     * null.
     *
     * <p>A single static field for the whole server rather than per-caller state: the console is
     * the only caller that needs it (a player resolves through their own level), and per-caller
     * state for one caller is state that can only go wrong.
     */
    private static String selectedWorld;

    private static int selectWorld(CommandContext<CommandSourceStack> context, String needle) {
        CommandSourceStack source = context.getSource();
        selectedWorld = needle;
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            source.sendFailure(Component.literal("no mission world matches \"" + needle
                    + "\"; known: " + describedWorlds()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("objective commands now target "
                + director.worldKey() + " (" + director.registry().size() + " objective(s))"),
                false);
        return 1;
    }

    /**
     * Brings up the objective runtime for a mission dimension, without needing a player.
     *
     * <p>The runtime is created on demand: a mission world gets its director when the first player
     * joins it, which is the right production behaviour — a world nobody visits should cost nothing.
     * It is the wrong behaviour for inspection, and it is a genuine hole rather than only a test
     * inconvenience: a mission world whose players all disconnected has a director that was created
     * and is still alive, but a mission world that has been created and not yet entered has nothing
     * to look at, and from the console there is no way to tell the two apart.
     *
     * <p>So this is the explicit "create it now" the lazy path deliberately does not have. It is
     * idempotent (an existing director is returned, not replaced) and it refuses a dimension whose
     * name is not a mission world, because creating a director on the lobby would put an objective
     * registry on a world that will never use one.
     */
    private static int loadDimension(CommandContext<CommandSourceStack> context, String dimension) {
        CommandSourceStack source = context.getSource();
        ServerLevel target = null;
        for (ServerLevel level : source.getServer().getAllLevels()) {
            String key = worldKeyOf(level);
            if (key.equals(dimension) || key.endsWith(":" + dimension)) {
                target = level;
                break;
            }
        }
        if (target == null) {
            source.sendFailure(Component.literal("no loaded level matches \"" + dimension
                    + "\". Loaded levels: " + describedLevels(source)));
            return 0;
        }
        String key = worldKeyOf(target);
        if (!key.contains(ObjectiveDirectors.MISSION_WORLD_PREFIX)) {
            source.sendFailure(Component.literal(key + " is not a mission world (a mission world's "
                    + "dimension path starts with \"" + ObjectiveDirectors.MISSION_WORLD_PREFIX
                    + "\")"));
            return 0;
        }
        MissionObjectiveDirector director = ObjectiveDirectors.of(target);
        if (director == null) {
            source.sendFailure(Component.literal("could not bring up the objective runtime for "
                    + key));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("objective runtime ready for " + key
                + " (mission=" + shortId(director.missionId())
                + " seed=" + director.missionSeed()
                + " objectives=" + director.registry().size() + ")"), false);
        return 1;
    }

    /** The world key the objective runtime uses, for the dimension comparison above. */
    private static String worldKeyOf(ServerLevel level) {
        return ServerObjectiveHooks.worldKeyOf(level);
    }

    private static String describedLevels(CommandSourceStack source) {
        StringBuilder sb = new StringBuilder();
        for (ServerLevel level : source.getServer().getAllLevels()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(ServerObjectiveHooks.worldKeyOf(level));
        }
        return sb.toString();
    }

    private static String describedWorlds() {
        List<MissionObjectiveDirector> all = ObjectiveDirectors.all();
        if (all.isEmpty()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        for (MissionObjectiveDirector director : all) {
            if (sb.length() > 0) {
                sb.append(", ");
            }            sb.append(director.worldKey()).append('[').append(director.registry().size())
                    .append(']');
        }
        return sb.toString();
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        MissionObjectiveDirector director = directorFor(source);
        ObjectiveDefinitionRegistry definitions = ObjectiveDefinitionLoader.current();
        source.sendSuccess(() -> Component.literal("== HD2Objectives status =="), false);
        source.sendSuccess(() -> Component.literal("definitions: " + definitions.size() + " ("
                + definitions.describe() + ")"), false);
        source.sendSuccess(() -> Component.literal("mission directors: " + ObjectiveDirectors.count()
                + " | tracker entries held: " + ObjectiveBroadcaster.trackedPlayers()), false);
        if (director == null) {
            source.sendSuccess(() -> Component.literal(
                    "no objective director for this command source (level "
                            + source.getLevel().dimension().location()
                            + " is not a mission world)"), false);
            for (MissionObjectiveDirector other : ObjectiveDirectors.all()) {
                source.sendSuccess(() -> Component.literal("  mission world "
                        + other.worldKey() + " holds " + other.registry().size()
                        + " objective(s) - use /hd2objective world <name> to target it"), false);
            }
            return 1;
        }
        source.sendSuccess(() -> Component.literal("mission=" + shortId(director.missionId())
                + " seed=" + director.missionSeed() + " world=" + director.worldKey()), false);
        source.sendSuccess(() -> Component.literal("metrics: " + director.metrics().describe()),
                false);
        source.sendSuccess(() -> Component.literal("registry: size=" + director.registry().size()
                + " live=" + director.registry().liveCount()
                + " externalKeys=" + director.registry().externalKeyCount()
                + " components=" + director.components().size()
                + " fullyReleased=" + director.registry().isFullyReleased()), false);
        source.sendSuccess(() -> Component.literal("gauges zero: "
                + director.metrics().gaugesAreZero()), false);
        return 1;
    }

    private static int result(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        ObjectiveMissionResult result = director.resultSnapshot(true);
        for (String line : result.describe().split("\n")) {
            String text = line;
            source.sendSuccess(() -> Component.literal(text), false);
        }
        return 1;
    }

    /**
     * Round-trips the objective channel against a real buffer (section 16).
     *
     * <p>Reachable from the game on purpose: the check needs {@code FriendlyByteBuf}, so it cannot
     * live in the offline test source set, and a codec bug is invisible to every check that does not
     * actually encode and decode. A live test disconnected a client on
     * {@code Not enough bytes in buffer, expected 81, but got 1} from this payload's reader, and
     * reading the writer and reader side by side did not find it. This command is what finds it.
     */
    private static int selftest(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        com.myhd2.hd2objectives.net.ObjectivePayloadSelfCheck.Result result =
                com.myhd2.hd2objectives.net.ObjectivePayloadSelfCheck.run();
        for (String line : result.describe().split("\n")) {
            String text = line;
            if (result.isHealthy()) {
                source.sendSuccess(() -> Component.literal(text), false);
            } else {
                source.sendFailure(Component.literal(text));
            }
        }
        return result.isHealthy() ? 1 : 0;
    }

    private static int reload(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        // Deliberately not a file re-read: definitions load through the datapack reload listener,
        // and a second load path would be a second set of rules. This reports what the server has.
        ObjectiveDefinitionRegistry definitions = ObjectiveDefinitionLoader.current();
        source.sendSuccess(() -> Component.literal("definitions currently loaded: "
                + definitions.size() + " (" + definitions.describe() + "); use /reload to "
                + "re-read data/hd2objectives/objectives/"), false);
        return 1;
    }

    // ------------------------------------------------------------------ create / transitions

    /**
     * Creates an objective.
     *
     * <p><b>The director is resolved once, and every subsequent step uses that same object.</b> The
     * first cut resolved it here and then handed {@code source.getLevel()} to
     * {@code ObjectiveDirectors.create}, which resolves the director <i>again</i> from the level it
     * was given — and for a console caller that level is the node's main world, so creation failed
     * with "not a mission world" while {@code status} (which only used the resolved director)
     * worked perfectly. Two resolutions of the same question is one resolution too many.
     *
     * @param explicit an explicit anchor, or null to use the caller's own position
     */
    private static int create(CommandContext<CommandSourceStack> context, String typeOrId,
                              BlockPos explicit) {
        CommandSourceStack source = context.getSource();
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        ObjectiveDefinition definition = resolveDefinition(typeOrId);
        if (definition == null) {
            source.sendFailure(Component.literal("unknown objective definition \"" + typeOrId
                    + "\"; known: " + ObjectiveDefinitionLoader.current().ids()));
            return 0;
        }
        BlockPos anchor = explicit != null ? explicit : BlockPos.containing(source.getPosition());
        if (explicit == null && !(source.getEntity() instanceof ServerPlayer)) {
            source.sendFailure(Component.literal("a console caller has no meaningful position "
                    + "(its anchor would be 0 0 0, which in a flat mission world is solid stone). "
                    + "Pass explicit coordinates: /hd2objective create " + definition.id()
                    + " <x> <y> <z>"));
            return 0;
        }
        ObjectiveInstance instance = director.create(definition, anchor.getX(), anchor.getY(),
                anchor.getZ(), PlacementSource.DEBUG, false);
        if (instance == null) {
            source.sendFailure(Component.literal("could not create the objective (see the server "
                    + "log: unknown definition, registry full, or a component failure)"));
            return 0;
        }
        // A structure that could not be placed is reported rather than hidden. The objective is
        // still fully functional - the block is a visual affordance, not the mechanic - but a
        // tester who cannot see a terminal will read that as "the framework did not work", and the
        // fix (pick a different anchor, or move closer so the chunk is loaded) is one line.
        if (!instance.structurePlaced()) {
            source.sendFailure(Component.literal("DEBUG created " + instance.shortId() + " "
                    + definition.id() + " at " + instance.anchorDescribe() + " but the structure "
                    + "was NOT placed: no clear, loaded ground at that anchor. Pick another "
                    + "position (a loaded chunk with two free blocks above solid ground)."));
        } else {
            source.sendSuccess(() -> Component.literal("DEBUG created " + instance.shortId() + " "
                    + definition.id() + " at " + instance.anchorDescribe()), true);
        }
        // Pushed to the whole mission level rather than to the caller: from the console the caller
        // is nobody, and the players in the world are exactly who needs to see the new objective.
        for (ServerLevel level : source.getServer().getAllLevels()) {
            if (ServerObjectiveHooks.worldKeyOf(level).equals(instance.worldKey())) {
                ObjectiveBroadcaster.pushTo(director, level);
                break;
            }
        }
        return 1;
    }

    private static int activate(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        if (instance.state() == ObjectiveState.DORMANT) {
            director.offer(instance);
        }
        boolean ok = director.activate(instance, playerIdOrNull(source));
        if (!ok) {
            source.sendFailure(Component.literal("DEBUG activate refused: the objective is "
                    + instance.state()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("DEBUG activated " + instance.shortId()
                + " -> " + instance.state()), true);
        ObjectiveBroadcaster.pushTo(director, source.getLevel());
        return 1;
    }

    private static int complete(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        boolean ok = director.debugComplete(instance, playerIdOrNull(source));
        if (!ok) {
            // The most likely cause is "already completed": the transition table refuses a second
            // completion, which is exactly what section 44 asks for. Said out loud so a tester does
            // not read it as a broken command.
            source.sendFailure(Component.literal("DEBUG complete refused: the objective is already "
                    + instance.state()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("DEBUG completed " + instance.shortId()
                + " (conclusion=" + instance.conclusion().id() + ")"), true);
        ObjectiveBroadcaster.pushTo(director, source.getLevel());
        return 1;
    }

    private static int fail(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        if (!director.debugFail(instance)) {
            source.sendFailure(Component.literal("DEBUG fail refused: the objective is "
                    + instance.state()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("DEBUG failed " + instance.shortId()), true);
        ObjectiveBroadcaster.pushTo(director, source.getLevel());
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        String id = instance.shortId();
        boolean removed = director.remove(instance);
        source.sendSuccess(() -> Component.literal(removed
                ? "DEBUG removed " + id + " (structure, sessions and registry entry released)"
                : "DEBUG remove found nothing to release for " + id), true);
        ObjectiveBroadcaster.pushTo(director, source.getLevel());
        return removed ? 1 : 0;
    }

    // ------------------------------------------------------------------ radar

    private static int radarTarget(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        double azimuth = DoubleArgumentType.getDouble(context, "azimuth");
        double elevation = DoubleArgumentType.getDouble(context, "elevation");
        RadarComponent radar = radarOf(source, instance);
        if (radar == null) {
            source.sendFailure(Component.literal("that objective is not a radar station"));
            return 0;
        }
        radar.setTarget(instance, azimuth, elevation);
        source.sendSuccess(() -> Component.literal("DEBUG radar target set: "
                + radar.alignment().describe()), true);
        push(source);
        return 1;
    }

    private static int radarSet(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        double azimuth = DoubleArgumentType.getDouble(context, "azimuth");
        double elevation = DoubleArgumentType.getDouble(context, "elevation");
        RadarComponent radar = radarOf(source, instance);
        if (radar == null) {
            source.sendFailure(Component.literal("that objective is not a radar station"));
            return 0;
        }
        radar.setPosition(instance, azimuth, elevation);
        source.sendSuccess(() -> Component.literal("DEBUG radar position set: "
                + radar.alignment().describe()), true);
        push(source);
        return 1;
    }

    // ------------------------------------------------------------------ guard

    /**
     * Debug: asks the encounter director for an objective's guard (sections 18, 36, 41).
     *
     * <p>The guard path is the one part of this framework that cannot be exercised without a player
     * in the right place at the right moment, so it is the part most in need of a lever. This is
     * that lever, and it is honest about being one: it prints {@code DEBUG}, it consumes the trigger
     * exactly once like the production path, and the mission result records the guard as requested
     * rather than as a normal gameplay trigger.
     */
    private static int guard(CommandContext<CommandSourceStack> context, String triggerName) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        com.myhd2.hd2objectives.core.GuardTrigger trigger;
        if (triggerName == null) {
            trigger = MissionObjectiveDirector.guardTriggerOf(instance);
            if (trigger.isNone()) {
                source.sendFailure(Component.literal("this objective never asks for a guard "
                        + "(guardTrigger = none). Name one explicitly, or edit the definition."));
                return 0;
            }
        } else {
            try {
                trigger = com.myhd2.hd2objectives.core.GuardTrigger.parse(triggerName, null);
            } catch (IllegalArgumentException e) {
                source.sendFailure(Component.literal(e.getMessage()));
                return 0;
            }
            if (trigger.isNone()) {
                source.sendFailure(Component.literal("\"none\" is not a request; name a real "
                        + "trigger"));
                return 0;
            }
        }
        boolean placed = director.debugRequestGuard(instance, trigger);
        int requested = instance.guardState().attempts(trigger);
        int spawned = instance.guardState().spawned(trigger);
        int refused = instance.guardState().refused(trigger);
        if (placed) {
            source.sendSuccess(() -> Component.literal("DEBUG guard " + trigger.id() + " for "
                    + instance.shortId() + " placed (requested=" + requested + " spawned=" + spawned
                    + ") - see the server log for the encounter line"), true);
        } else if (requested == 0) {
            // The trigger was already consumed by an earlier call. Both the production path and this
            // command share the one-shot rule, so this is the expected answer on a second try.
            source.sendFailure(Component.literal("DEBUG guard " + trigger.id() + " refused: that "
                    + "trigger was already consumed for " + instance.shortId()
                    + " (a guard trigger fires once - section 18)"));
        } else {
            source.sendFailure(Component.literal("DEBUG guard " + trigger.id() + " for "
                    + instance.shortId() + " was requested but NOT placed (refused=" + refused
                    + "). The server log names the reason: the encounter director refused it "
                    + "(budget, no standable ground near the anchor, or an empty plan)."));
        }
        push(source);
        return placed ? 1 : 0;
    }

    // ------------------------------------------------------------------ nest
    private static int nestDestroy(CommandContext<CommandSourceStack> context, String nodeId) {
        CommandSourceStack source = context.getSource();
        ObjectiveInstance instance = resolve(context, StringArgumentType.getString(context, "id"));
        if (instance == null) {
            return notFound(source);
        }
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return notMissionWorld(source);
        }
        if (!(director.componentFor(instance) instanceof NestComponent nest)) {
            source.sendFailure(Component.literal("that objective is not a Terminid nest"));
            return 0;
        }
        int tick = director.currentTickPublic();
        if ("*".equals(nodeId)) {
            int changed = nest.debugDestroyAll(instance, director, tick);
            source.sendSuccess(() -> Component.literal("DEBUG destroyed " + changed
                    + " nest node(s): " + nest.nodes().describe()), true);
            ObjectiveBroadcaster.pushTo(director, source.getLevel());
            return changed > 0 ? 1 : 0;
        }
        boolean ok = nest.debugDestroy(instance, director, nodeId, tick);
        if (!ok) {
            source.sendFailure(Component.literal("DEBUG nest destroy refused for node \"" + nodeId
                    + "\" (unknown, already destroyed, or refused): " + nest.nodes().describe()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("DEBUG destroyed nest node " + nodeId + ": "
                + nest.nodes().describe()), true);
        ObjectiveBroadcaster.pushTo(director, source.getLevel());
        return 1;
    }

    // ------------------------------------------------------------------ helpers

    private static RadarComponent radarOf(CommandSourceStack source, ObjectiveInstance instance) {
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return null;
        }
        return director.componentFor(instance) instanceof RadarComponent radar ? radar : null;
    }

    private static void push(CommandSourceStack source) {
        MissionObjectiveDirector director = directorFor(source);
        if (director != null) {
            ObjectiveBroadcaster.pushTo(director, source.getLevel());
        }
    }

    /**
     * Resolves a subject without an id: the nearest live objective to the command's position.
     *
     * <p>Section 36's commands all take an id, and typing an eight-character hex prefix at a
     * terminal is a bad experience. This is not a hidden second form: an id that matches nothing is
     * reported as not found rather than silently falling back, so "no argument" and "a typo" behave
     * differently.
     */
    private static ObjectiveInstance resolve(CommandContext<CommandSourceStack> context, String id) {
        CommandSourceStack source = context.getSource();
        MissionObjectiveDirector director = directorFor(source);
        if (director == null) {
            return null;
        }
        if (id == null || id.isBlank() || "*".equals(id)) {
            return director.registry().nearestWithin(source.getPosition().x,
                    source.getPosition().y, source.getPosition().z, NEARBY_RADIUS, true);
        }
        ObjectiveInstance exact = director.registry().get(parseUuid(id));
        if (exact != null) {
            return exact;
        }
        // A short prefix, because that is what every log line and the list output shows.
        for (ObjectiveInstance instance : director.registry().all()) {
            if (instance.shortId().equalsIgnoreCase(id)
                    || instance.definitionId().equalsIgnoreCase(id)) {
                return instance;
            }
        }
        return null;
    }

    private static UUID parseUuid(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ObjectiveDefinition resolveDefinition(String typeOrId) {
        ObjectiveDefinitionRegistry definitions = ObjectiveDefinitionLoader.current();
        ObjectiveDefinition direct = definitions.get(typeOrId);
        if (direct != null) {
            return direct;
        }
        // A bare type name resolves to the first definition of that type, so
        // `/hd2objective create terminal_upload` works without naming the namespace.
        for (ObjectiveType type : ObjectiveType.values()) {
            if (type.id().equalsIgnoreCase(typeOrId)) {
                List<ObjectiveDefinition> ofType = definitions.ofType(type);
                if (!ofType.isEmpty()) {
                    return ofType.get(0);
                }
            }
        }
        return null;
    }

    private static UUID playerIdOrNull(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        return player == null ? null : player.getUUID();
    }

    private static String describeInstance(ObjectiveInstance instance) {
        return String.format(Locale.ROOT, "%s %s %s %s step=%s %s anchor=%s",
                instance.shortId(), instance.definition().category().id(),
                instance.definition().type().id(), instance.state(),
                instance.timeline().currentId(), instance.progress().describe(),
                instance.anchorDescribe());
    }

    private static String shortId(UUID id) {
        return id == null ? "-" : id.toString().substring(0, 8);
    }

    private static int notFound(CommandSourceStack source) {
        source.sendFailure(Component.literal("no such objective. Use /hd2objective list, or omit "
                + "the id to use the nearest one."));
        return 0;
    }

    private static int notMissionWorld(CommandSourceStack source) {
        source.sendFailure(Component.literal("this world has no objective mission. Mission worlds "
                + "are named mission_<id>."));
        return 0;
    }

    // ------------------------------------------------------------------ suggestions

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion
            .Suggestions> suggestInstances(CommandContext<CommandSourceStack> context,
                                           com.mojang.brigadier.suggestion.SuggestionsBuilder
                                                   builder) {
        MissionObjectiveDirector director = directorFor(context.getSource());
        if (director == null) {
            return builder.buildFuture();
        }
        for (ObjectiveInstance instance : director.registry().all()) {
            builder.suggest(instance.shortId(),
                    Component.literal(instance.definitionId() + " " + instance.state()));
        }
        return builder.buildFuture();
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion
            .Suggestions> suggestDefinitions(CommandContext<CommandSourceStack> context,
                                             com.mojang.brigadier.suggestion.SuggestionsBuilder
                                                     builder) {
        for (String id : ObjectiveDefinitionLoader.current().ids()) {
            builder.suggest(id);
        }
        for (ObjectiveType type : ObjectiveType.values()) {
            builder.suggest(type.id());
        }
        return builder.buildFuture();
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion
            .Suggestions> suggestRadars(CommandContext<CommandSourceStack> context,
                                        com.mojang.brigadier.suggestion.SuggestionsBuilder
                                                builder) {
        MissionObjectiveDirector director = directorFor(context.getSource());
        if (director == null) {
            return builder.buildFuture();
        }
        for (ObjectiveInstance instance : director.registry().ofType(ObjectiveType.RADAR_STATION)) {
            builder.suggest(instance.shortId());
        }
        return builder.buildFuture();
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion
            .Suggestions> suggestNests(CommandContext<CommandSourceStack> context,
                                       com.mojang.brigadier.suggestion.SuggestionsBuilder
                                               builder) {
        MissionObjectiveDirector director = directorFor(context.getSource());
        if (director == null) {
            return builder.buildFuture();
        }
        for (ObjectiveInstance instance : director.registry().ofType(ObjectiveType.TERMINID_NEST)) {
            builder.suggest(instance.shortId());
        }
        return builder.buildFuture();
    }
}
