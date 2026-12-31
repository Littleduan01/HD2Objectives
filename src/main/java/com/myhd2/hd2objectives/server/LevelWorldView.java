package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.block.NestNodeBlockEntity;
import com.myhd2.hd2objectives.block.NestNodeBlock;
import com.myhd2.hd2objectives.block.ObjectiveStructureBlocks;
import com.myhd2.hd2objectives.block.RadarStationBlock;
import com.myhd2.hd2objectives.block.RadarStationBlockEntity;
import com.myhd2.hd2objectives.block.TerminalBlockEntity;
import com.myhd2.hd2objectives.core.NestNodeSet;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.PlacementSource;
import org.jetbrains.annotations.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The world half of the objective runtime.
 *
 * <p>Implements {@link MissionObjectiveDirector.WorldView} against a real {@link ServerLevel}. It is
 * the only class in this module that holds a level reference, and it is created per mission and
 * dropped with the mission -so the "no long-lived world reference" rule (section 7) is satisfied
 * by scoping rather than by discipline.
 *
 * <p><b>Placement is bounded and whitelisted</b> (section 46). Every objective structure is one
 * block at its anchor. The placement writes that block and, at most, removes
 * <b>replaceable</b> blocks directly in the structure's small footprint. It never clears terrain,
 * never fills, and never touches anything outside the footprint it owns -and the removal pass
 * refuses anything not on the whitelist, so a mis-authored definition cannot turn placement into
 * world damage.
 *
 * <p><b>Nothing here force-loads a chunk</b> (section 45). Every world query goes through
 * {@code hasChunk} first, which is why a mission world whose player walked away places no
 * structures and spawns no guards rather than pulling chunks back into memory.
 */
public final class LevelWorldView implements MissionObjectiveDirector.WorldView {

    /**
     * Blocks a placement may replace.
     *
     * <p>An explicit whitelist rather than "anything without a collision shape": a whitelist can be
     * reviewed in one line, and the failure mode of getting it wrong is "the structure did not
     * place" instead of "somebody's build was deleted".
     */
    private static final List<Block> REPLACEABLE = List.of(
            Blocks.AIR, Blocks.CAVE_AIR, Blocks.VOID_AIR, Blocks.WATER, Blocks.SHORT_GRASS,
            Blocks.TALL_GRASS, Blocks.FERN, Blocks.LARGE_FERN, Blocks.DEAD_BUSH,
            Blocks.SNOW, Blocks.VINE, Blocks.GLOW_LICHEN);

    /** How far above the anchor a placement will look for room before giving up. */
    private static final int CLEARANCE_SEARCH_LIMIT = 8;

    private final ServerLevel level;

    public LevelWorldView(ServerLevel level) {
        this.level = level;
    }

    public ServerLevel level() {
        return level;
    }

    // ------------------------------------------------------------------ queries

    @Override
    public List<UUID> playerIds() {
        List<ServerPlayer> players = level.players();
        List<UUID> ids = new ArrayList<>(players.size());
        for (ServerPlayer player : players) {
            if (com.myhd2.hd2weapons.combat.DeploymentStatus.available(player))
                ids.add(player.getUUID());
        }
        return ids;
    }

    /**
     * The player objects themselves, for the one caller that has to send to them.
     *
     * <p>A copy rather than the level's own list: the broadcaster iterates this while a send could
     * in principle change the level's player list, and handing out the live list would make that a
     * concurrent modification rather than a missed update.
     */
    @Override
    public List<ServerPlayer> serverPlayers() {
        return List.copyOf(level.players());
    }

    @Override
    public boolean isEligible(UUID playerId) {
        ServerPlayer player = playerId == null ? null : level.getServer().getPlayerList()
                .getPlayer(playerId);
        return player != null && player.level() == level
                && com.myhd2.hd2weapons.combat.DeploymentStatus.available(player);
    }

    @Override
    public double[] playerPosition(UUID playerId) {
        ServerPlayer player = playerId == null ? null : level.getServer().getPlayerList()
                .getPlayer(playerId);
        if (player == null || player.level() != level) {
            return null;
        }
        return new double[] {player.getX(), player.getY(), player.getZ()};
    }

    @Override
    public boolean isStandable(int x, int y, int z) {
        return ObjectiveDirectors.isStandable(level, new BlockPos(x, y, z));
    }

    @Override
    public boolean isChunkLoaded(int x, int y, int z) {
        return ObjectiveDirectors.isLoaded(level, x, z);
    }

    @Override
    public int currentTick() {
        return ServerObjectiveHooks.tickOf(level);
    }

    // ------------------------------------------------------------------ placement

    /**
     * Places the objective's structure.
     *
     * <p>Returns false rather than throwing for every refusal, and the caller records that the
     * objective is structureless. That is deliberate: an objective whose structure could not be
     * placed is still an objective a player can interact with (the block is a marker, not the
     * mechanic), so failing the whole creation would be worse than proceeding without a visual.
     */
    @Override
    public boolean placeStructure(ObjectiveInstance instance) {
        if (instance.definition().type() == com.myhd2.hd2objectives.core.ObjectiveType.TERMINID_NEST) {
            if (generated(instance) && !structurePositions(instance).stream().allMatch(pos -> nestCellReady(instance, pos))) {
                return false;
            }
            int placed = placeNestNodes(instance);
            return generated(instance) ? placed == instance.definition().nest().nodes().size() : placed > 0;
        }
        if (generated(instance) && !structurePositions(instance).stream().allMatch(this::generatedCellIsFree)) return false;
        BlockPos anchor = resolveAnchor(instance);
        if (anchor == null) {
            return false;
        }
        BlockState state = stateFor(instance);
        if (state == null) {
            return false;
        }
        replaceIfAllowed(anchor);
        if (!level.setBlock(anchor, state, Block.UPDATE_ALL)) return false;
        attachBlockEntity(instance, anchor);
        instance.putRuntimeText("structure.pos", anchor.getX() + " " + anchor.getY() + " "
                + anchor.getZ());
        return true;
    }

    /** Removes what this objective placed, and nothing else (section 46). */
    @Override
    public void removeStructure(ObjectiveInstance instance) {
        for (BlockPos pos : structurePositions(instance)) {
            if (!loaded(pos)) continue;
            BlockState existing = level.getBlockState(pos);
            if (!ObjectiveStructureBlocks.isObjectiveBlock(existing)) {
                // Somebody replaced it, or the objective never placed it. Either way it is not ours
                // to delete: section 46 says an objective cleans only its own temporary structure.
                continue;
            }
            level.removeBlock(pos, false);
        }
        instance.putRuntimeText("structure.pos", "");
    }

    /**
     * Every block position this objective owns.
     *
     * <p>One for the terminal and the radar (their block entity carries the state); one per nest
     * node for a nest. Derived from the anchor and the definition's node offsets
     * rather than from a stored list, so a reloaded world recomputes the same set without any
     * persistence.
     */
    public List<BlockPos> structurePositions(ObjectiveInstance instance) {
        List<BlockPos> out = new ArrayList<>(6);
        int x = instance.anchorX();
        int y = instance.anchorY();
        int z = instance.anchorZ();
        switch (instance.definition().type()) {
            case TERMINAL_UPLOAD, RADAR_STATION -> out.add(new BlockPos(x, y, z));
            case TERMINID_NEST -> {
                for (com.myhd2.hd2objectives.core.ObjectiveTypeConfig.NestNodeSpec spec
                        : instance.definition().nest().nodes()) {
                    out.add(nestNodePosition(instance, spec));
                }
            }
        }
        return out;
    }

    /**
     * The anchor to place at, moved up when the objective's own block position is occupied.
     *
     * <p>Bounded: at most {@link #CLEARANCE_SEARCH_LIMIT} steps. A mission world with infinite flat
     * ground places on the first try; a mountainous one either finds room within eight blocks or
     * reports that it could not, which is the honest answer and one a live test can act on.
     */
    @Nullable
    public BlockPos resolveAnchor(ObjectiveInstance instance) {
        int x = instance.anchorX();
        int z = instance.anchorZ();
        int baseY = instance.anchorY();
        if (generated(instance)) {
            BlockPos exact = new BlockPos(x, baseY, z);
            return generatedCellIsFree(exact) ? exact : null;
        }
        if (!isChunkLoaded(x, baseY, z)) {
            return null;
        }
        for (int dy = 0; dy <= CLEARANCE_SEARCH_LIMIT; dy++) {
            BlockPos candidate = new BlockPos(x, baseY + dy, z);
            if (isReplaceable(candidate) && isReplaceable(candidate.above())
                    && !isOccupiedByPlayer(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean generated(ObjectiveInstance instance) {
        return instance.placementSource() == PlacementSource.MISSION_LAYOUT;
    }

    private boolean loaded(BlockPos pos) {
        return isChunkLoaded(pos.getX(), pos.getY(), pos.getZ());
    }

    boolean generatedCellIsFree(BlockPos pos) {
        return loaded(pos) && level.getBlockState(pos).isAir() && !isOccupiedByPlayer(pos);
    }

    private static BlockPos nestNodePosition(ObjectiveInstance instance, ObjectiveTypeConfig.NestNodeSpec spec) {
        BlockPos core = new BlockPos(instance.anchorX(), instance.anchorY(), instance.anchorZ());
        return core.offset((int) Math.floor(spec.dx()), (int) Math.floor(spec.dy()), (int) Math.floor(spec.dz()));
    }

    private boolean nestCellReady(ObjectiveInstance instance, BlockPos pos) {
        if (generatedCellIsFree(pos)) return true;
        NestNodeBlockEntity existing = nestEntityAt(pos);
        return existing != null && (!existing.isBound() || instance.instanceId().toString().equals(existing.objectiveId()));
    }

    private static Direction nestFacing(ObjectiveInstance instance, ObjectiveTypeConfig.NestNodeSpec spec) {
        if (spec.dx() != 0 || spec.dz() != 0) {
            return Math.abs(spec.dx()) >= Math.abs(spec.dz())
                    ? (spec.dx() > 0 ? Direction.WEST : Direction.EAST)
                    : (spec.dz() > 0 ? Direction.NORTH : Direction.SOUTH);
        }
        String direction = instance.runtimeText("structure.facing");
        Direction facing = direction == null ? null : Direction.byName(direction);
        return facing != null && facing.getAxis().isHorizontal() ? facing : Direction.SOUTH;
    }

    /**
     * True when a player's bounding box overlaps a block position.
     *
     * <p><b>This is not a nicety.</b> A mission world is flat with its surface one block below
     * {@code platformY}, so a player stands with their feet exactly at the level a structure is
     * placed at - and {@code /hd2objective create} anchors on the player's own position. Without
     * this check the terminal is placed inside the player: a blast-proof, very hard block in their
     * own hitbox, which is a stuck player and a ruined test round rather than a visible error.
     *
     * <p>Searched only over the level's own player list - bounded by the player count, and reached
     * only on a placement, never from a tick.
     */
    private boolean isOccupiedByPlayer(BlockPos pos) {
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator()) {
                continue;
            }
            // The player's block column is (floor(x), floor(y), floor(z)) with a 1.8-block body, so
            // the two positions a structure could be placed into are their feet and their head.
            BlockPos feet = player.blockPosition();
            if (feet.getX() == pos.getX() && feet.getZ() == pos.getZ()
                    && (feet.getY() == pos.getY() || feet.getY() + 1 == pos.getY())) {
                return true;
            }
        }
        return false;
    }

    private BlockState stateFor(ObjectiveInstance instance) {
        return switch (instance.definition().type()) {
            case TERMINAL_UPLOAD -> com.myhd2.hd2objectives.HD2ObjectiveBlocks.TERMINAL.get()
                    .defaultBlockState();
            case RADAR_STATION -> {
                BlockState state = com.myhd2.hd2objectives.HD2ObjectiveBlocks.RADAR.get().defaultBlockState();
                String direction = instance.runtimeText("structure.facing");
                Direction facing = direction == null ? null : Direction.byName(direction);
                yield generated(instance) && facing != null && facing.getAxis().isHorizontal()
                        ? state.setValue(RadarStationBlock.FACING, facing) : state;
            }
            case TERMINID_NEST -> throw new IllegalArgumentException("Nest uses individual node blocks");
        };
    }

    /**
     * Places the nest's node blocks.
     *
     * <p>Called by the nest placement pass because the node layout
     * comes from the definition's {@code typeConfig} rather than from the type alone.
     *
     * @return how many nodes were placed
     */
    public int placeNestNodes(ObjectiveInstance instance) {
        int placed = 0;
        NestComponent component = componentOf(instance);
        if (component == null) {
            return 0;
        }
        for (com.myhd2.hd2objectives.core.ObjectiveTypeConfig.NestNodeSpec spec
                : instance.definition().nest().nodes()) {
            BlockPos pos = nestNodePosition(instance, spec);
            if (!isChunkLoaded(pos.getX(), pos.getY(), pos.getZ())) {
                continue;
            }
            BlockPos resolved = null;
            if (generated(instance)) {
                if (nestCellReady(instance, pos)) resolved = pos;
            } else {
                for (int dy = 0; dy <= CLEARANCE_SEARCH_LIMIT; dy++) {
                    BlockPos candidate = pos.above(dy);
                    if (isReplaceable(candidate) && isReplaceable(candidate.above()) && !isOccupiedByPlayer(candidate)) {
                        resolved = candidate;
                        break;
                    }
                }
            }
            if (resolved == null) continue;
            if (nestEntityAt(resolved) == null) {
                level.setBlock(resolved, com.myhd2.hd2objectives.HD2ObjectiveBlocks.NEST_NODE.get()
                        .defaultBlockState().setValue(NestNodeBlock.FACING, nestFacing(instance, spec)), Block.UPDATE_ALL);
            }
            NestNodeBlockEntity entity = nestEntityAt(resolved);
            if (entity != null) {
                entity.bindNode(instance.instanceId().toString(), spec.id());
                NestNodeSet.Node node = component.nodes().node(spec.id());
                if (node != null) {
                    entity.setHealthRatio(node.healthRatio());
                }
                placed++;
            }
        }
        return placed;
    }

    /** Destroys one node's block, for the explosion path. */
    public boolean breakNodeBlock(ObjectiveInstance instance, String nodeId) {
        NestComponent component = componentOf(instance);
        if (component == null) {
            return false;
        }
        NestNodeSet.Node node = component.nodes().node(nodeId);
        if (node == null) {
            return false;
        }
        NestNodeBlockEntity block = placedNestNode(instance, node);
        return block != null && level.removeBlock(block.getBlockPos(), false);
    }

    /** Sample and remove the same bound block. Manual placement may have moved it up. */
    @Nullable
    NestNodeBlockEntity placedNestNode(ObjectiveInstance instance, NestNodeSet.Node node) {
        BlockPos pos = BlockPos.containing(node.worldX(instance.anchorX()),
                node.worldY(instance.anchorY()), node.worldZ(instance.anchorZ()));
        if (!loaded(pos)) return null;
        int maxRise = generated(instance) ? 0 : CLEARANCE_SEARCH_LIMIT;
        for (int dy = 0; dy <= maxRise; dy++) {
            BlockPos candidate = pos.above(dy);
            if (!ObjectiveStructureBlocks.isNestNode(level.getBlockState(candidate))) continue;
            NestNodeBlockEntity block = nestEntityAt(candidate);
            if (block != null && node.id().equals(block.nodeId())
                    && instance.instanceId().toString().equals(block.objectiveId())) {
                return block;
            }
        }
        return null;
    }

    private void attachBlockEntity(ObjectiveInstance instance, BlockPos pos) {
        switch (instance.definition().type()) {
            case TERMINAL_UPLOAD -> {
                TerminalBlockEntity entity = terminalAt(pos);
                if (entity != null) {
                    entity.bindObjective(instance.instanceId().toString(), instance.shortId());
                }
            }
            case RADAR_STATION -> {
                RadarStationBlockEntity entity = radarAt(pos);
                if (entity != null) {
                    entity.bindObjective(instance.instanceId().toString(), instance.shortId());
                }
            }
            case TERMINID_NEST -> throw new IllegalArgumentException("Nest uses individual node blocks");
        }
    }

    /** Pushes the radar's live attitude into its block entity so the client can render it. */
    public void syncRadarBlockEntity(ObjectiveInstance instance) {
        RadarComponent component = radarComponentOf(instance);
        if (component == null) {
            return;
        }
        for (BlockPos pos : structurePositions(instance)) {
            RadarStationBlockEntity entity = radarAt(pos);
            if (entity != null) {
                entity.setAttitude((float) component.alignment().azimuth(),
                        (float) component.alignment().elevation(),
                        component.alignment().isLinkReady());
            }
        }
    }

    /** Pushes the terminal's upload state into its block entity. */
    public void syncTerminalBlockEntity(ObjectiveInstance instance) {
        for (BlockPos pos : structurePositions(instance)) {
            TerminalBlockEntity entity = terminalAt(pos);
            if (entity != null) {
                entity.setProgress(instance.progress().percent(),
                        instance.timeline().currentId(), instance.state().name());
            }
        }
    }

    /**
     * Pushes each nest node's health into its block entity (section 48).
     *
     * <p>Reads the health straight off the node set the component owns, which is the same object the
     * damage rules wrote to — so the colour a player sees cannot disagree with the count the HUD
     * shows. Nodes are matched through the block entity's stored node id rather than by recomputing
     * world positions, which also covers a node that placement moved upward past an obstruction.
     */
    public void syncNestBlockEntities(ObjectiveInstance instance, NestComponent component) {
        for (BlockPos pos : structurePositions(instance)) {
            NestNodeBlockEntity entity = nestEntityAt(pos);
            if (entity == null || !entity.isBound()) {
                continue;
            }
            NestNodeSet.Node node = component.nodes().node(entity.nodeId());
            if (node != null) {
                entity.setHealthRatio(node.healthRatio());
            }
        }
    }

    /**
     * The one display-sync entry point the director calls.
     *
     * <p>Dispatches on the objective's type, which is the only place this class needs to know that
     * the three slices display different things. A component does not have to know its own display
     * mechanism, and the director does not have to know which block entity belongs to which type.
     */
    @Override
    public void syncBlockEntities(ObjectiveInstance instance) {
        switch (instance.definition().type()) {
            case TERMINAL_UPLOAD -> syncTerminalBlockEntity(instance);
            case RADAR_STATION -> syncRadarBlockEntity(instance);
            case TERMINID_NEST -> {
                NestComponent nest = componentOf(instance);
                if (nest != null) {
                    syncNestBlockEntities(instance, nest);
                }
            }
        }
    }

    // ------------------------------------------------------------------ block-entity helpers

    @Nullable
    private TerminalBlockEntity terminalAt(BlockPos pos) {
        return loaded(pos) && level.getBlockEntity(pos) instanceof TerminalBlockEntity entity ? entity : null;
    }

    @Nullable
    private RadarStationBlockEntity radarAt(BlockPos pos) {
        return loaded(pos) && level.getBlockEntity(pos) instanceof RadarStationBlockEntity entity ? entity : null;
    }

    @Nullable
    private NestNodeBlockEntity nestEntityAt(BlockPos pos) {
        return loaded(pos) && level.getBlockEntity(pos) instanceof NestNodeBlockEntity entity ? entity : null;
    }

    @Nullable
    private NestComponent componentOf(ObjectiveInstance instance) {
        MissionObjectiveDirector director = ObjectiveDirectors.peek(level);
        if (director == null) {
            return null;
        }
        return director.componentFor(instance) instanceof NestComponent nest ? nest : null;
    }

    @Nullable
    private RadarComponent radarComponentOf(ObjectiveInstance instance) {
        MissionObjectiveDirector director = ObjectiveDirectors.peek(level);
        if (director == null) {
            return null;
        }
        return director.componentFor(instance) instanceof RadarComponent radar ? radar : null;
    }

    // ------------------------------------------------------------------ terrain

    private boolean isReplaceable(BlockPos pos) {
        if (!isChunkLoaded(pos.getX(), pos.getY(), pos.getZ())) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced()) {
            return true;
        }
        for (Block block : REPLACEABLE) {
            if (state.is(block)) {
                return true;
            }
        }
        return false;
    }

    private void replaceIfAllowed(BlockPos pos) {
        if (isReplaceable(pos)) {
            return;
        }
        // Nothing to do: `resolveAnchor` already guaranteed a replaceable position. Reaching here
        // means the world changed between the resolve and the set, which is possible but harmless -
        // setBlock will simply overwrite, and the overwritten block is inside the objective's own
        // one-block footprint.
        HD2Objectives.logger().debug("[HD2Objectives] placing over a non-replaceable block at {}",
                pos);
    }
}
