package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2ObjectiveBlocks;
import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.block.RadarStationBlock;
import com.myhd2.hd2objectives.block.RadarStationBlockEntity;
import com.myhd2.hd2objectives.core.ObjectiveConclusion;
import com.myhd2.hd2objectives.block.TerminalBlockEntity;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveTimelines;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;
import com.myhd2.hd2objectives.core.RadarConsole;
import com.myhd2.hd2objectives.core.RadarConsole.Stage;
import com.myhd2.hd2objectives.net.RadarDevice;
import com.myhd2.hd2objectives.net.RadarPanelInput;
import com.myhd2.hd2objectives.net.RadarPanelState;
import com.myhd2.hd2weapons.stratagem.MissionDestroyerPresence;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

/** One generated site. Legacy ENGAGE, ADJUST and CONFIRM cannot bypass the physical devices. */
public final class MissionRadar implements ObjectiveComponent {
    private static final String UPLOAD = "hd2weapons:data_upload";
    private static final double VIEW_SQ = 32 * 32;
    private static volatile Predicate<ServerPlayer> member = p -> true;
    private static volatile Predicate<ServerPlayer> free = p -> true;

    private static final net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> LOCK_SOUND =
            net.minecraft.core.Holder.direct(net.minecraft.sounds.SoundEvent.createVariableRangeEvent(
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(HD2Objectives.MOD_ID, "radar_lock")));
    private final BlockPos tower;
    private BlockPos terminal, valve;
    private Vec3 dishPivot;
    private RadarConsole console;
    private double range;
    private List<UUID> watchers = List.of();
    private int openAttempt = -10;
    private boolean running;

    MissionRadar(ObjectiveInstance site) {
        tower = new BlockPos(site.anchorX(), site.anchorY(), site.anchorZ());
    }

    /** Installed by HD2Mission. No module cycle or stored player reference. */
    public static void install(Predicate<ServerPlayer> eligible, Predicate<ServerPlayer> canOpen) {
        member = eligible;
        free = canOpen;
    }

    boolean bind(ObjectiveInstance site, ServerLevel level, BlockPos panel, BlockPos wheel,
              ObjectiveTypeConfig.TerminalConfig upload) {
        if (panel == null || wheel == null || upload == null || !towerExists(site, level)
                || !(level.getBlockEntity(panel) instanceof TerminalBlockEntity screen)
                || !level.getBlockState(wheel).is(HD2ObjectiveBlocks.INDUSTRIAL_VALVE.get())) {
            HD2Objectives.logger().warn("[Radar] missing devices or upload definition at {}", tower);
            return false;
        }
        terminal = panel.immutable();
        valve = wheel.immutable();
        // The raised pitch pivot is 38 + 192 model units above and 21 in front of the mount.
        // Use that same physical point for ship bearing and the operator's line of sight.
        var facing = level.getBlockState(tower).getValue(RadarStationBlock.FACING);
        dishPivot = Vec3.atBottomCenterOf(tower).add(facing.getStepX() * 21.0 / 16,
                230.0 / 16, facing.getStepZ() * 21.0 / 16);
        range = upload.interactionRadius();
        console = new RadarConsole(site.definition().radar(), ObjectiveTimelines.ticks(upload.uploadSeconds()));
        screen.bindNode(site.instanceId().toString(), "radar_console");
        return true;
    }

    public static boolean operating(ServerPlayer player) {
        var director = ObjectiveDirectors.peek(player.serverLevel());
        if (director == null) return false;
        for (var site : director.registry().live()) {
            if (director.componentFor(site) instanceof MissionRadar radar && radar.console != null
                    && radar.console.owns(player.getUUID())) return true;
        }
        return false;
    }

    public static void input(ServerPlayer player, RadarPanelInput packet) {
        var director = ObjectiveDirectors.peek(player.serverLevel());
        if (director == null || director.isClosed() || packet.key() < 0 || packet.key() > RadarConsole.CLOSE) return;
        var site = director.registry().get(packet.site());
        if (site == null || !site.structurePlaced() || !site.isLive()
                || !(director.componentFor(site) instanceof MissionRadar radar) || radar.console == null) return;
        radar.handle(site, director, player, packet);
    }

    private void handle(ObjectiveInstance site, MissionObjectiveDirector director, ServerPlayer player,
                        RadarPanelInput packet) {
        int tick = director.currentTickPublic();
        UUID id = player.getUUID();
        boolean wheel = console.stage() == Stage.ALIGN;
        if (packet.key() == RadarConsole.OPEN) {
            if (packet.session() != 0 || console.operator() != null || (!wheel && !console.stage().keyboard())
                    || tick - openAttempt < 4 || !eligible(player)
                    || !RadarDevice.matches(player, wheel ? valve : terminal, wheel, true)
                    || !deviceExists(site, player.serverLevel(), wheel) || !free.test(player)) return;
            openAttempt = tick;
            Vec3 delta = Vec3.ZERO;
            if (console.stage() == Stage.OFF) {
                var ship = MissionDestroyerPresence.residentShip(player.serverLevel(), id);
                if (ship == null) {
                    player.displayClientMessage(Component.translatable("hd2objectives.radar.no_ship"), true);
                    return;
                }
                var level = player.serverLevel();
                if (!towerExists(site, level)) return;
                delta = ship.position().subtract(dishPivot);
            }
            if (!console.open(id, tick, ThreadLocalRandom.current().nextInt(RadarConsole.CODE_COUNT),
                    delta.x, delta.y, delta.z)) return;
            if (site.state() == ObjectiveState.AVAILABLE) director.activate(site, id);
        } else {
            if (!console.owns(id) || packet.session() != console.session()) return;
            boolean seeking = wheel && !console.dish().isAligned();
            if (packet.key() != RadarConsole.CLOSE && !validOperator(site, player)) {
                console.close(id);
            } else if (!console.input(id, packet.session(), packet.key(), tick)) return;
            // Only the accepted turn into the green sector can chime. Repeated snapshots,
            // key repeats and the later upload-ready state have no sound side effects.
            if (seeking && console.dish().isAligned()) {
                Vec3 at = Vec3.atCenterOf(valve);
                player.serverLevel().playSound(null, at.x, at.y, at.z, LOCK_SOUND,
                        net.minecraft.sounds.SoundSource.BLOCKS, 1.65F, 1F);
            }
        }
        update(site, director, tick, true);
    }

    private static boolean eligible(ServerPlayer p) {
        return p != null && p.isAlive() && !p.isSpectator() && !p.isPassenger() && p.getCamera() == p
                && p.connection.isAcceptingMessages() && member.test(p);
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return ObjectiveDirectors.isLoaded(level, pos.getX(), pos.getZ());
    }

    private boolean towerExists(ObjectiveInstance site, ServerLevel level) {
        return loaded(level, tower) && level.getBlockEntity(tower) instanceof RadarStationBlockEntity mount
                && site.instanceId().toString().equals(mount.objectiveId());
    }

    private boolean deviceExists(ObjectiveInstance site, ServerLevel level, boolean wheel) {
        if (wheel) return loaded(level, valve)
                && level.getBlockState(valve).is(HD2ObjectiveBlocks.INDUSTRIAL_VALVE.get());
        return loaded(level, terminal) && level.getBlockEntity(terminal) instanceof TerminalBlockEntity screen
                && screen.radarConsole() && site.instanceId().toString().equals(screen.objectiveId());
    }

    private boolean validOperator(ObjectiveInstance site, ServerPlayer player) {
        boolean wheel = console.stage() == Stage.ALIGN;
        return eligible(player) && player.containerMenu == player.inventoryMenu
                && deviceExists(site, player.serverLevel(), wheel)
                && RadarDevice.matches(player, wheel ? valve : terminal, wheel, false);
    }

    private boolean nearTerminal(double x, double y, double z) {
        return terminal != null && Vec3.atCenterOf(terminal).distanceToSqr(x, y, z) <= range * range;
    }

    /** Called only after HD2Weapons validates the existing SELF stratagem sequence. */
    static boolean tryUpload(MissionObjectiveDirector director, ServerPlayer player) {
        if (!eligible(player)) return false;
        for (var site : director.registry().live()) {
            if (!(director.componentFor(site) instanceof MissionRadar radar) || radar.console == null
                    || !radar.nearTerminal(player.getX(), player.getY(), player.getZ())
                    || !radar.deviceExists(site, player.serverLevel(), false)) continue;
            if (radar.console.stage() == Stage.UPLOADING) return true;
            if (!radar.console.startUpload()) continue;
            radar.watchers = List.of(player.getUUID());
            radar.running = true;
            radar.publishProgress(site, radar.watchers, true);
            radar.update(site, director, director.currentTickPublic(), true);
            return true;
        }
        return false;
    }

    @Override
    public void tick(ObjectiveInstance site, MissionObjectiveDirector director, List<UUID> players, int tick) {
        if (console == null) return;
        var level = director.missionLevel();
        if (level == null) return;
        // A destructible prop in an unloaded chunk is unknown. Only a loaded, missing
        // device can fail the objective. Stop publishing progress on that same tick.
        if ((tick % 10 == 0 || running) && (loaded(level, tower) && !towerExists(site, level)
                || loaded(level, terminal) && !deviceExists(site, level, false)
                || loaded(level, valve) && !deviceExists(site, level, true))) {
            console.close(console.operator());
            clearDeparted(site, List.of());
            watchers = List.of();
            running = false;
            director.fail(site, ObjectiveConclusion.STRUCTURE_DESTROYED);
            return;
        }
        boolean changed = false;
        UUID owner = console.operator();
        if (owner != null) {
            var player = level.getServer().getPlayerList().getPlayer(owner);
            if (player == null || player.serverLevel() != level || !validOperator(site, player))
                changed = console.close(owner);
        }
        if (console.stage() == Stage.UPLOADING) {
            List<UUID> present = new ArrayList<>(4);
            if (deviceExists(site, level, false)) {
                for (var p : level.players()) {
                    if (nearTerminal(p.getX(), p.getY(), p.getZ()) && eligible(p)) present.add(p.getUUID());
                }
            }
            if (!present.equals(watchers)) {
                clearDeparted(site, present);
                watchers = List.copyOf(present);
                changed = true;
            }
            running = !watchers.isEmpty();
        }
        console.tick(tick, running);
        if (console.stage() == Stage.DONE) {
            clearDeparted(site, List.of());
            watchers = List.of();
            running = false;
        } else if (running && (changed || tick % 10 == 0)) {
            publishProgress(site, watchers, true);
        }
        if (console.stage() == Stage.LIFTING && console.elapsed() % 6 == 0) site.markIconDirty();
        update(site, director, tick, changed || owner != null && console.operator() == null || tick % 10 == 0);
    }

    private void clearDeparted(ObjectiveInstance site, List<UUID> present) {
        if (watchers.isEmpty()) return;
        var gone = watchers.stream().filter(id -> !present.contains(id)).toList();
        if (!gone.isEmpty()) publishProgress(site, gone, false);
    }

    private void publishProgress(ObjectiveInstance site, List<UUID> ids, boolean active) {
        float progress = active ? (float) console.elapsed() / console.duration() : 0F;
        StratagemProgressSink.current().publish(site.instanceId(), UPLOAD, ids, progress, active);
    }

    private void update(ObjectiveInstance site, MissionObjectiveDirector director, int tick, boolean send) {
        String before = site.timeline().currentId();
        site.progress().set(console.percent());
        if (!before.equals(console.stage().step)) {
            site.timeline().jumpTo(console.stage().step);
            director.reportStepChange(site, before, console.stage().step);
            send = true;
        }
        if (site.shouldPushProgress()) director.reportProgress(site, false);
        if (!send) return;
        var level = director.missionLevel();
        if (level == null) return;
        site.markIconDirty();
        var dish = console.dish();
        Stage stage = console.stage();
        UUID actor = console.actor(tick);
        RadarPanelState packet = null;
        for (var p : level.players()) {
            if (p.distanceToSqr(Vec3.atCenterOf(terminal)) > VIEW_SQ
                    && p.distanceToSqr(Vec3.atCenterOf(valve)) > VIEW_SQ) continue;
            if (!ObjectiveBroadcaster.canReceive(p, RadarPanelState.TYPE.id())) continue;
            if (packet == null) packet = new RadarPanelState(level.dimension().location(), site.instanceId(),
                    terminal, valve, dishPivot, stage, console.elapsed(), console.duration(),
                    running || stage == Stage.LOADING || stage == Stage.LIFTING,
                    console.sequence(), console.progress(), console.failureTicks(tick), (float) dish.azimuth(),
                    (float) dish.targetAzimuth(), (float) dish.toleranceDegrees(),
                    stage.ordinal() >= Stage.ALIGN.ordinal() && dish.isAligned(),
                    actor == null ? RadarPanelState.NOBODY : actor, console.operator() == null ? 0 : console.session(),
                    console.gesture(), console.gestureTicks(tick));
            PacketDistributor.sendToPlayer(p, packet);
        }
    }

    @Override
    public void onStructureSync(ObjectiveInstance site, MissionObjectiveDirector director) {
        var level = director.missionLevel();
        if (level == null || console == null) return;
        String step = site.timeline().currentId();
        String state = site.state().name();
        if (loaded(level, tower) && level.getBlockEntity(tower) instanceof RadarStationBlockEntity mount
                && site.instanceId().toString().equals(mount.objectiveId())) {
            var dish = console.dish();
            int lift = console.stage() == Stage.LIFTING ? console.elapsed() / 6 : 0;
            mount.setProgress(lift, step, state);
            mount.setAttitude((float) dish.azimuth(), (float) dish.elevation(), dish.isLinkReady());
        }
        if (deviceExists(site, level, false)
                && level.getBlockEntity(terminal) instanceof TerminalBlockEntity screen)
            screen.setProgress(site.progress().percent(), step, state);
    }

    @Override
    public void onPlayerGone(ObjectiveInstance site, MissionObjectiveDirector director, UUID id) {
        if (console == null) return;
        if (watchers.contains(id)) {
            publishProgress(site, List.of(id), false);
            watchers = watchers.stream().filter(other -> !id.equals(other)).toList();
            running = !watchers.isEmpty();
        }
        if (console.close(id) && site.isLive()) update(site, director, director.currentTickPublic(), true);
    }

    @Override
    public void onRelease(ObjectiveInstance site, MissionObjectiveDirector director) {
        clearDeparted(site, List.of());
        watchers = List.of();
        var level = director.missionLevel();
        if (level != null && console != null) {
            if (deviceExists(site, level, false)) level.removeBlock(terminal, false);
            if (deviceExists(site, level, true)) level.removeBlock(valve, false);
        }
        console = null;
    }

    @Override
    public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance site, MissionObjectiveDirector director,
                                               double[] viewer, boolean inRange, boolean canInteract) {
        boolean upload = console != null && (console.stage() == Stage.READY || console.stage() == Stage.UPLOADING)
                && viewer != null && nearTerminal(viewer[0], viewer[1], viewer[2]);
        // No legacy wheel flag: only the new per-device session can own the movement keys.
        return ObjectiveUiSupport.entry(site, director, viewer, upload, false, currentStepLabel(site),
                0, false, site.guardState().anyFired(), "");
    }
}
