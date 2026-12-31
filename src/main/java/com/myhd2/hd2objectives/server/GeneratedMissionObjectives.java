package com.myhd2.hd2objectives.server;

import com.myhd2.hd2core.mission.MissionWorldLayout;
import com.myhd2.hd2objectives.HD2ObjectiveBlocks;
import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.PlacementSource;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Registers every objective before play and installs its devices when their chunks arrive. */
final class GeneratedMissionObjectives {
    private static final boolean AVAILABLE = hasLayoutReader();
    private final List<Pending> pending = new ArrayList<>();
    private final List<MissionWorldLayout.SceneryDevice> sceneryDevices;

    private GeneratedMissionObjectives(MissionWorldLayout layout, MissionObjectiveDirector director) {
        sceneryDevices = new ArrayList<>(layout.sceneryDevices());
        if (layout.operation()!=null) {
            if(!director.registry().isEmpty()) throw new IllegalStateException("existing objectives");
            boolean echo="M01".equals(layout.operation().template());
            switch(layout.operation().template()) {
                case "M01" -> { checkCommand("data_upload",true);checkCommand("echo_recorder",false); }
                case "M06" -> checkCommand("data_upload",true);
                case "M08" -> checkCommand("field_stabilizer",false);
                case "M05" -> checkCommand("cave_seal",false);
            }
            for(var node:layout.objectives()) {
                var def=ObjectiveDirectors.definitions().get(node.definitionId());
                if(def==null || def.type()!=com.myhd2.hd2objectives.core.ObjectiveType.TERMINAL_UPLOAD
                        || !def.tags().contains("operation_v2") || !def.category().id().equals(node.category())
                        || def.completionRule()!=com.myhd2.hd2objectives.core.CompletionRule.PROGRESS_FULL
                        || def.timeoutTicks()!=0 || def.tags().contains("field_task")==echo
                        || def.interactionRadius()!=(echo?EchoComponent.reach(node.slotId()):24))
                    throw new IllegalArgumentException("Missing or incompatible definition "+node.definitionId());
            }
            if(echo)director.startEcho();
            else director.startField(FieldProgram.create(layout));
        }
        for (var node : layout.objectives()) {
            ObjectiveDefinition definition = ObjectiveDirectors.definitions().get(node.definitionId());
            if (definition == null) {
                HD2Objectives.logger().error("[HD2Objectives] Missing generated objective {} ({})",
                        node.slotId(), node.definitionId());
                continue;
            }
            ObjectiveCategory category = ObjectiveCategory.parse(node.category(), definition.category());
            BlockPos anchor = node.anchor();
            ObjectiveInstance instance = director.create(withCategory(definition, category), anchor.getX(),
                    anchor.getY(), anchor.getZ(), PlacementSource.MISSION_LAYOUT, true);
            if(instance==null && layout.operation()!=null)
                throw new IllegalStateException("failed to register "+node.slotId());
            if (instance != null) {
                instance.putRuntimeText("structure.facing", node.facing());
                instance.putRuntimeText("layout.slotId", node.slotId());
                pending.add(new Pending(instance, node.terminal(), node.valve()));
            }
        }
    }

    /** Validate the enabled command and its resolved payload before reserving any objectives. */
    private static void checkCommand(String path,boolean self) {
        var id=net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("hd2weapons",path);
        var command=com.myhd2.hd2weapons.stratagem.StratagemRegistry.get(id);
        var mode=self?com.myhd2.hd2weapons.stratagem.StratagemDefinition.TargetingMode.SELF
                :com.myhd2.hd2weapons.stratagem.StratagemDefinition.TargetingMode.THROWN_BEACON;
        if(command==null || !command.enabled() || command.category()!=com.myhd2.hd2weapons.stratagem.StratagemDefinition.Category.OBJECTIVE
                || command.targetingMode()!=mode || command.cooldownTicks()!=0 || !command.unlimitedCharges()
                || self && !command.defaultEquipped() || !id.equals(command.payloadId()))
            throw new IllegalArgumentException("missing or incompatible operation command "+path);
        var payload=com.myhd2.hd2weapons.stratagem.StratagemRegistry.payload(id);
        if(payload==null || payload.kind()!=com.myhd2.hd2weapons.stratagem.StratagemPayloadDefinition.Kind.UTILITY
                || payload.delayTicks()!=0 || command.callInTicks()>3500)
            throw new IllegalArgumentException("missing or incompatible operation payload "+path);
    }

    private static boolean hasLayoutReader() {
        if (!ModList.get().isLoaded("hd2core")) return false;
        try {
            Class.forName("com.myhd2.hd2core.mission.MissionWorldLayout", false,
                    GeneratedMissionObjectives.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    static boolean preflight(ServerLevel level) {
        if(!AVAILABLE || !level.dimension().location().getPath().startsWith("mission_")) return false;
        var layout=MissionWorldLayout.get(level);
        if(layout==null || layout.operation()==null) return false;
        var director=ObjectiveDirectors.of(level);
        if(director==null || director.isClosed())return false;
        try {
            director.registerGenerated(level);
            if (director.echo()==null && director.field()==null || director.registry().size()!=layout.objectives().size()
                    || !director.missionId().equals(layout.missionId()))throw new IllegalStateException("incomplete registration");
            layout.acknowledge(level,true);
            HD2Objectives.logger().info("{} checked mission={} layout={} digest={} slots={}",layout.operation().template(),
                    layout.missionId(),layout.operation().layoutId(),layout.operation().digest(),director.registry().size());
            return true;
        } catch (RuntimeException bad) {
            director.close();
            layout.acknowledge(level,false);
            HD2Objectives.logger().error("Rejecting mission {}: {}",layout.missionId(),bad.toString());
            return false;
        }
    }

    static UUID missionId(ServerLevel level) {
        if (!AVAILABLE) return null;
        var layout = MissionWorldLayout.get(level);
        return layout == null ? null : layout.missionId();
    }

    static long seed(ServerLevel level, long fallback) {
        if (!AVAILABLE) return fallback;
        var layout = MissionWorldLayout.get(level);
        return layout == null ? fallback : layout.layoutSeed();
    }

    static GeneratedMissionObjectives register(ServerLevel level, MissionObjectiveDirector director) {
        if (!AVAILABLE) return null;
        var layout = MissionWorldLayout.get(level);
        return layout == null ? null : new GeneratedMissionObjectives(layout, director);
    }

    void materialize(ServerLevel level, LevelWorldView world, MissionObjectiveDirector director) {
        sceneryDevices.removeIf(device -> {
            BlockPos pos = device.position();
            if (!world.generatedCellIsFree(pos)) return false;
            Block block = device.block().equals("hd2objectives:terminal")
                    ? HD2ObjectiveBlocks.TERMINAL.get() : HD2ObjectiveBlocks.INDUSTRIAL_VALVE.get();
            return level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
        });
        pending.removeIf(placement -> {
            ObjectiveInstance instance = placement.instance();
            if (instance.isCleanedUp() || instance.isTerminal()) return true;
            if (director.field()!=null && !director.field().visible(instance.runtimeText("layout.slotId")))return false;
            if (director.echo()!=null && "D".equals(instance.runtimeText("layout.slotId"))
                    && !director.echo().unlocked()) return false;
            if (!propReady(world, placement.terminal()) || !propReady(world, placement.valve())
                    || !director.placeGeneratedStructure(instance)) return false;
            placeProp(level, placement.terminal(), HD2ObjectiveBlocks.TERMINAL.get());
            placeProp(level, placement.valve(), HD2ObjectiveBlocks.INDUSTRIAL_VALVE.get());
            if (instance.definition().type() == com.myhd2.hd2objectives.core.ObjectiveType.RADAR_STATION) {
                var radar = new MissionRadar(instance);
                var upload = ObjectiveDirectors.definitions().get("hd2objectives:terminal_upload");
                if (!radar.bind(instance, level, placement.terminal(), placement.valve(),
                        upload == null ? null : upload.terminal())) {
                    director.offer(instance);
                    director.fail(instance, com.myhd2.hd2objectives.core.ObjectiveConclusion.STRUCTURE_DESTROYED);
                    return true;
                }
                director.components().bindGeneratedRadar(instance, radar);
            }
            director.offer(instance);
            director.components().syncIcon(instance, director);
            return true;
        });
    }

    private static boolean propReady(LevelWorldView world, BlockPos pos) {
        return pos == null || world.generatedCellIsFree(pos);
    }

    private static void placeProp(ServerLevel level, BlockPos pos, Block block) {
        if (pos != null) level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
    }

    private static ObjectiveDefinition withCategory(ObjectiveDefinition source, ObjectiveCategory category) {
        // A generated site has one standing garrison in place of its old interaction spawn.
        var trigger = source.guardTrigger().isNone() ? source.guardTrigger()
                : com.myhd2.hd2objectives.core.GuardTrigger.ON_APPROACH;
        return new ObjectiveDefinition(source.id(), source.type(), category, source.activationRadius(),
                source.interactionRadius(), source.guardProfile(), source.guardBaseBudget(), trigger,
                source.guardThresholdPercent(), source.completionRule(), source.failureRule(), source.timeoutTicks(),
                source.uiKey(), source.debugName(), source.tags(), source.footprint(), source.clearanceHeight(),
                source.placementSource(), source.typeConfig());
    }

    private record Pending(ObjectiveInstance instance, BlockPos terminal, BlockPos valve) {}
}
