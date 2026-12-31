package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.block.NestNodeBlock;
import com.myhd2.hd2objectives.block.ObjectiveStructureBlocks;
import com.myhd2.hd2objectives.core.NestNodeSet;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2weapons.data.HD2WeaponRegistry;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.block.ProjectileExplosion;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.UUID;

/**
 * The wiring between the game's event stream and the objective runtime
 *.
 *
 * <p>Everything that can change an objective from outside a tick funnels through here, so the
 * director never has to poll the world to notice that a player logged out or that a grenade went
 * off. That is what makes the tick pass cheap: it only walks the mission's own objective list.
 *
 * <p><b>The explosion bridge is deliberately thin</b> (section 29). An explosion is <i>read</i>, not
 * created, scaled or re-implemented: the framework asks which of its own nest nodes the blast
 * reached and hands the answer to {@link NestNodeSet}. Terminids keep their own explosion handling
 * through {@code TerminidDamagePipeline}, which this file never touches.
 */
@EventBusSubscriber(modid = HD2Objectives.MOD_ID)
public final class ObjectiveEvents {

    /**
     * How far outside an objective's own footprint an explosion is still routed to it.
     *
     * <p>One extra block beyond the widest supported node radius. The blast does not have to be
     * inside the footprint to matter -an explosion just outside it can still be the one that
     * finished the nest -and this is the bound that keeps the routing test a constant.
     */
    private static final double EXPLOSION_ROUTING_MARGIN = 48.0;

    private ObjectiveEvents() {
    }

    /** Drives every director. Cheap when there is nothing to do. */
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        var levels = event.getServer().getAllLevels();
        ObjectiveDirectors.tickAll(levels);
        for (ServerLevel level : levels) {
            MissionObjectiveDirector director = ObjectiveDirectors.peek(level);
            if (director == null || director.registry().isEmpty()) {
                continue;
            }
            flushDirtyState(director, level);
        }
    }

    /**
     * Sends the tracker to anybody whose copy is stale, once per tick at most.
     *
     * <p>Reading a dirty flag rather than pushing unconditionally is what makes section 16's "only
     * on a state change, a meaningful progress change or an interaction open/close" true for
     * changes that happen inside a component's tick -an upload crossing a whole percentage, a dish
     * aligning -as well as for changes driven by an event.
     */
    private static void flushDirtyState(MissionObjectiveDirector director, ServerLevel level) {
        boolean anyDirty = false;
        for (ObjectiveInstance instance : director.registry().all()) {
            if (instance.isNetDirty()) {
                anyDirty = true;
                break;
            }
        }
        if (!anyDirty) {
            return;
        }
        int sent = ObjectiveBroadcaster.pushTo(director, level);
        if (sent > 0) {
            // Cleared only after a successful pass, so a level with no eligible players keeps the
            // flag set and the next player to join gets the current state rather than nothing.
            for (ObjectiveInstance instance : director.registry().all()) {
                instance.clearNetDirty();
            }
        }
    }

    /**
     * A player left: drop their interaction session, their operator lock and their tracker
     * bookkeeping (section 43).
     *
     * <p>Explicitly does <b>not</b> cancel any objective. Section 43 is unambiguous: death, logout
     * and dimension change clear the session and the lock and nothing else. A mission whose
     * objectives were cancelled because somebody disconnected would be unplayable on a server where
     * people relog.
     */
    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        handlePlayerGone(player, "logout");
    }

    /** A player changed dimension: same cleanup, and the tracker no longer applies. */
    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        handlePlayerGone(player, "dimension change");
        // Entering a mission world counts as a late join (section 43): the player must receive the
        // current objective snapshot, because their client has never seen this mission's tracker.
        MissionObjectiveDirector joined = ObjectiveDirectors.forPlayer(player);
        if (joined != null) {
            ObjectiveBroadcaster.sendLateJoinSnapshot(joined, player);
        } else {
            ObjectiveBroadcaster.sendEmpty(player);
        }
    }

    /**
     * A player joined the server.
     *
     * <p>Sent through the same late-join path as a dimension change, and delayed by one tick on
     * purpose: the payload channel is negotiated during the configuration phase, and a send in the
     * same tick the join event fires can race that negotiation and be dropped. One tick is the
     * smallest delay that is reliably after the connection is play-ready.
     */
    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!(player.level() instanceof ServerLevel level)) {
            return;
        }
        MissionObjectiveDirector director = ObjectiveDirectors.of(level);
        if (director == null) {
            return;
        }
        level.getServer().execute(() -> ObjectiveBroadcaster.sendLateJoinSnapshot(director, player));
    }

    /** A player died: the session and the operator lock go, the objective does not (section 43). */
    @SubscribeEvent
    public static void onLivingDeath(net.neoforged.neoforge.event.entity.living.LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            handlePlayerGone(player, "death");
        }
    }

    /** Shared cleanup for logout, death and dimension change. */
    private static void handlePlayerGone(ServerPlayer player, String reason) {
        MissionObjectiveDirector director = ObjectiveDirectors.forPlayer(player);
        ObjectiveBroadcaster.forget(player);
        // The upload-request notice throttle is per player and must not outlive their session as a
        // keyed-but-unreachable entry. The class prunes by age on its own; this is the explicit
        // half of the lifecycle rule (§34).
        UploadRequests.forget(player.getUUID());
        if (director == null) {
            return;
        }
        UUID playerId = player.getUUID();
        for (ObjectiveInstance instance : director.registry().all()) {
            ObjectiveComponent component = director.componentFor(instance);
            if (component == null) {
                continue;
            }
            try {
                component.onPlayerGone(instance, director, playerId);
            } catch (RuntimeException e) {
                HD2Objectives.logger().warn(
                        "[HD2Objectives] session cleanup threw for {} ({}): {}",
                        instance.definitionId(), reason, e.toString());
            }
        }
    }

    /** A stratagem's silent direct-hit half must never count as a second demolition hit. */
    @SubscribeEvent
    public static void onHd2Blast(com.myhd2.hd2weapons.combat.HD2BlastEvent event) {
        if (event == null || event.silent() || event.level() == null) return;
        damageNests(event.level(), event.centre(), event.radius(), event.demolitionForce(),
                event.fullRadiusDemolition());
    }

    @SubscribeEvent
    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var explosion = event.getExplosion();
        // TaCZ also posts Detonate for an impact owned by HD2Weapons. Its affected-block list
        // can already be empty, but its centre is still valid. Only the HD2 blast carries the
        // weapon's actual demolition force. Match FarBlastRelay's ownership check, in any order.
        if (explosion instanceof ProjectileExplosion
                && explosion.getDirectSourceEntity() instanceof EntityKineticBullet bullet) {
            var weapon = HD2WeaponRegistry.get(bullet.getGunId()).orElse(null);
            if (weapon != null && weapon.explodesOnImpact()) return;
        }
        damageNests(level, explosion.center(), explosion.radius(), NestComponent.DEFAULT_DEMOLITION_FORCE, false);
    }

    /** All explosion sources must pass the same per-node geometry test, once per blast. */
    private static void damageNests(ServerLevel level, Vec3 centre, float radius, int force, boolean fullRadius) {
        MissionObjectiveDirector director = ObjectiveDirectors.peek(level);
        if (director == null || director.registry().isEmpty()) return;
        LevelWorldView world = new LevelWorldView(level);
        int tick = director.currentTickPublic();
        // A completed objective leaves the live view during this loop.
        for (ObjectiveInstance instance : new ArrayList<>(director.registry().live())) {
            if (!instance.structurePlaced() || !(director.componentFor(instance) instanceof NestComponent nest)) {
                continue;
            }
            double reach = instance.definition().nest().nodeRadius() + EXPLOSION_ROUTING_MARGIN + radius;
            if (!instance.isWithin(centre.x, centre.y, centre.z, reach)) continue;
            int destroyed = nest.damageNodesWithBore(instance, director, centre.x, centre.y, centre.z,
                    radius, tick, force, fullRadius, node -> {
                        var block = world.placedNestNode(instance, node);
                        if (block == null) return null;
                        var pos = block.getBlockPos();
                        var facing = block.getBlockState().getValue(NestNodeBlock.FACING);
                        boolean inside = NestNodeBlock.isInsideBore(pos, facing, centre.x, centre.y, centre.z);
                        return new NestComponent.BoreSample(pos.getX() + 0.5, pos.getY() + 0.5,
                                pos.getZ() + 0.5, inside);
                    });
            if (destroyed > 0) {
                instance.markNetDirty();
                instance.markIconDirty();
                nestBlockVisualsChanged(level, instance, nest);
            }
        }
    }

    /**
     * Non-explosive direct-hit demolition against a bug hole shell: requires explicit
     * demolition force >= shellDemolitionThreshold (40). Explosive weapons are handled by
     * {@link #onHd2Blast} on the following tick.
     */
    @SubscribeEvent(priority = net.neoforged.bus.api.EventPriority.LOW)
    public static void onAmmoHitBlock(com.tacz.guns.api.event.server.AmmoHitBlockEvent event) {
        if (event == null || event.isCanceled()) {
            return;
        }
        var ammo = event.getAmmo();
        if (ammo == null || !(ammo.level() instanceof ServerLevel level)) {
            return;
        }
        var hit = event.getHitResult();
        if (hit == null) {
            return;
        }
        var pos = hit.getBlockPos();
        var state = level.getBlockState(pos);
        if (!ObjectiveStructureBlocks.isNestNode(state)) {
            return;
        }
        var gunId = ammo.getGunId();
        if (gunId == null) {
            return;
        }
        var def = com.myhd2.hd2weapons.data.HD2WeaponRegistry.get(gunId).orElse(null);
        if (def == null || def.explodesOnImpact() || def.demolitionForce() <= 0) {
            return;
        }
        if (!(level.getBlockEntity(pos) instanceof com.myhd2.hd2objectives.block.NestNodeBlockEntity entity)
                || !entity.isBound()) {
            return;
        }
        ObjectiveInstance instance = com.myhd2.hd2objectives.block.NestNodeBlock.resolveObjective(level, entity);
        MissionObjectiveDirector director = ObjectiveDirectors.peek(level);
        if (instance == null || director == null
                || !(director.componentFor(instance) instanceof NestComponent nest)) {
            return;
        }
        if (nest.damageNodeDirect(instance, director, entity.nodeId(),
                def.demolitionForce(), director.currentTickPublic())) {
            instance.markNetDirty();
            instance.markIconDirty();
            nestBlockVisualsChanged(level, instance, nest);
        }
    }

    /**
     * Removes the block of every node the nest reports as destroyed.
     *
     * <p>The blocks are blast-proof on purpose (see {@code HD2ObjectiveBlocks}), so the visual
     * removal is the framework's job rather than the vanilla blast's. Doing it here -after the pure
     * decision layer has decided -is what makes "one explosion destroys one node once" true: the
     * vanilla path cannot remove a node behind the runtime's back.
     */
    private static void nestBlockVisualsChanged(ServerLevel level, ObjectiveInstance instance,
                                                NestComponent nest) {
        if (!(level instanceof ServerLevel server)) {
            return;
        }
        // A LevelWorldView is created on demand here rather than held: the explosion path is not on
        // a hot loop, and a short-lived view keeps the "no long-lived world reference" rule intact.
        LevelWorldView view = new LevelWorldView(server);
        for (NestNodeSet.Node node : nest.nodes().all()) {
            if (!node.isDestroyed()) {
                continue;
            }
            view.breakNodeBlock(instance, node.id());
        }
    }

    /**
     * A level unloaded -for a mission world that means the mission is over (sections 34, 50 A8).
     *
     * <p>Releases the director and everything it owns. The per-tick reap in
     * {@link ObjectiveDirectors#tickAll} is the backstop for the case where this event does not
     * fire, which is exactly what happens when a mission world is deleted through Bukkit's
     * {@code unloadWorld}.
     */
    /**
     * Points the objective layer's progress reports at the game bus.
     *
     * <p>Runs on the first server tick rather than in a static initialiser, because it must be in place
     * before the first upload and must not run during class loading: {@code TerminalComponent} is
     * loaded by the pure-JDK tests, and touching the bus from a static initialiser here would drag
     * NeoForge into that classpath through this class instead.
     *
     * <p>This is the whole reason {@link StratagemProgressSink} exists — see its javadoc. The NeoForge
     * reference lives here, in a class that is already unloadable without NeoForge, and nowhere near
     * the decision layer the tests cover.
     */
    private static volatile boolean sinkInstalled;

    @SubscribeEvent
    public static void onServerTickInstallSink(ServerTickEvent.Post event) {
        if (sinkInstalled) {
            return;
        }
        sinkInstalled = true;
        StratagemProgressSink.install((instanceId, stratagemId, players, progress, active) -> {
            net.minecraft.resources.ResourceLocation id =
                    net.minecraft.resources.ResourceLocation.tryParse(stratagemId);
            if (id == null) {
                return;
            }
            for (UUID playerId : players) {
                net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                        new com.myhd2.hd2weapons.stratagem.StratagemInProgressEvent(
                                playerId, id, active, progress));
            }
        });
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            ObjectiveDirectors.closeFor(level);
        }
    }

    /** Last-resort shutdown: release every objective so a restart starts from nothing. */
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        sinkInstalled = false;
        int released = ObjectiveDirectors.releaseAllObjectives();
        ObjectiveBroadcaster.clear();
        // The upload-request notice throttle is keyed by player id and lives outside any director,
        // so it needs its own reset on the way down (§34).
        UploadRequests.clear();
        if (released > 0) {
            HD2Objectives.logger().info(
                    "[HD2Objectives] released {} objective(s) on shutdown", released);
        }
    }
}
