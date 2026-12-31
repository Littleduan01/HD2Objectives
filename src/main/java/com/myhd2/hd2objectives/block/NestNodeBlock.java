package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import com.myhd2.hd2objectives.core.NestBore;
import com.myhd2.hd2objectives.core.NestNodeSet;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.server.MissionObjectiveDirector;
import com.myhd2.hd2objectives.server.NestComponent;
import com.myhd2.hd2objectives.server.ObjectiveDirectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;

import static net.minecraft.world.level.block.state.BlockBehaviour.simpleCodec;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * One destructible Terminid nest node.
 *
 * <p>Almost all of the destruction logic is deliberately <b>not</b> here. Section 29 forbids
 * rewriting the explosion system, so the event bridge classifies the blast centre relative to each
 * placed node's open passage. Any structural damage is routed into
 * the pure-JDK {@link NestNodeSet}, which owns the "a node cannot be destroyed twice" rule.
 *
 * <p>What this block does own is the <b>ordinary</b> damage path: a player breaking the block. That
 * is the "does ordinary gunfire destroy a node" question from section 28, and the answer comes from
 * the definition -a node with {@code requiresExplosion} refuses it, and the refusal is counted
 * rather than silent, so a live test can see that the hit arrived and was declined.
 *
 * <p><b>No ticker.</b> Section 48 asks for a destruction state and simple particles; both are
 * pushed by the server component when a node takes damage, which costs nothing per tick.
 */
public class NestNodeBlock extends BaseEntityBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    // Concave cave mouth VoxelShape per horizontal facing so grenades can physically fly/roll inside.
    // Authored nest_entrance.obj (facing=north, mouth opens to -Z):
    //   inner bore X=[0.063, 0.930], Y=[0.305, 1.250], Z=[-0.469, 1.063], back wall Z=1.050.
    private static volatile Map<Direction, VoxelShape> concaveShapes;

    private static Map<Direction, VoxelShape> concaveShapes() {
        Map<Direction, VoxelShape> m = concaveShapes;
        if (m == null) {
            m = buildConcaveShapes();
            concaveShapes = m;
        }
        return m;
    }

    private static Map<Direction, VoxelShape> buildConcaveShapes() {
        Map<Direction, VoxelShape> map = new EnumMap<>(Direction.class);
        map.put(Direction.NORTH, buildShapeFor(Direction.NORTH));
        map.put(Direction.EAST,  buildShapeFor(Direction.EAST));
        map.put(Direction.SOUTH, buildShapeFor(Direction.SOUTH));
        map.put(Direction.WEST,  buildShapeFor(Direction.WEST));
        return map;
    }

    private static VoxelShape buildShapeFor(Direction facing) {
        // 5 slabs around the open front mouth (width 0.76, height 0.60, depth 0.82)
        VoxelShape base = rotBox(facing, 0.0, 0.0, 0.0, 1.0, NestBore.FLOOR, 1.0);
        VoxelShape roof = rotBox(facing, 0.0, NestBore.CEILING, 0.0, 1.0, 1.0, 1.0);
        VoxelShape left = rotBox(facing, 0.0, NestBore.FLOOR, 0.0, NestBore.LEFT, NestBore.CEILING, 1.0);
        VoxelShape right = rotBox(facing, NestBore.RIGHT, NestBore.FLOOR, 0.0, 1.0, NestBore.CEILING, 1.0);
        VoxelShape back = rotBox(facing, NestBore.LEFT, NestBore.FLOOR, NestBore.BACK,
                NestBore.RIGHT, NestBore.CEILING, 1.0);
        return Shapes.or(base, roof, left, right, back);
    }

    private static VoxelShape rotBox(Direction facing, double x0, double y0, double z0,
                                     double x1, double y1, double z1) {
        // Rotate unit-cube NORTH-local coordinates around (0.5, y, 0.5) to the block's facing.
        return switch (facing) {
            case EAST  -> Shapes.box(1.0 - z1, y0, x0, 1.0 - z0, y1, x1);
            case SOUTH -> Shapes.box(1.0 - x1, y0, 1.0 - z1, 1.0 - x0, y1, 1.0 - z0);
            case WEST  -> Shapes.box(z0, y0, 1.0 - x1, z1, y1, 1.0 - x0);
            default    -> Shapes.box(x0, y0, z0, x1, y1, z1);
        };
    }

    /**
     * Tests the actual blast centre against the same passage that the projectile traverses.
     */
    public static boolean isInsideBore(BlockPos pos, Direction facing, double wx, double wy, double wz) {
        return NestBore.contains(facing.getStepX(), facing.getStepZ(),
                wx - pos.getX(), wy - pos.getY(), wz - pos.getZ());
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        Map<Direction, VoxelShape> m = concaveShapes();
        return m.getOrDefault(state.getValue(FACING), m.get(Direction.NORTH));
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        Map<Direction, VoxelShape> m = concaveShapes();
        return m.getOrDefault(state.getValue(FACING), m.get(Direction.NORTH));
    }

    public NestNodeBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return rotate(state, mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    protected com.mojang.serialization.MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(NestNodeBlock::new);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new NestNodeBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                 BlockEntityType<T> type) {
        return null;
    }

    /**
     * The ordinary-damage path.
     *
     * <p>Returns {@code false} -cancelling the break -when the definition requires an explosion.
     * That is what makes the data-driven rule actually protect the node: without it the block would
     * simply break and the rule would be a comment.
     */
    @Override
    public boolean onDestroyedByPlayer(BlockState state, Level level, BlockPos pos, Player player,
                                       boolean willHarvest, FluidState fluid) {
        if (!(level instanceof ServerLevel server)) {
            return super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid);
        }
        NestNodeBlockEntity entity = server.getBlockEntity(pos) instanceof NestNodeBlockEntity e
                ? e : null;
        if (entity == null || !entity.isBound()) {
            // An orphaned node (the mission ended, or the block was placed by hand). Let it break
            // like any other block rather than leaving an indestructible object in the world.
            return super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid);
        }
        ObjectiveInstance instance = resolveObjective(server, entity);
        MissionObjectiveDirector director = ObjectiveDirectors.peek(server);
        if (instance == null || director == null) {
            return super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid);
        }
        if (!(director.componentFor(instance) instanceof NestComponent nest)) {
            return super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid);
        }
        NestNodeSet.Node node = nest.nodes().node(entity.nodeId());
        if (node == null || node.isDestroyed()) {
            return super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid);
        }
        NestNodeSet.Outcome outcome = nest.nodes().damage(node.id(), NestNodeSet.DamageKind.GUNFIRE,
                instance.definition().nest().gunDamage(), director.currentTickPublic());
        if (!outcome.accepted()) {
            // Refused by the definition (`requiresExplosion`) or merely not enough damage yet. In
            // both cases the block stays: the objective's rule outranks the vanilla break.
            entity.setHealthRatio(node.healthRatio());
            return false;
        }
        // Destroyed by ordinary damage. Let the block break; the component's tick sees the new
        // destroyed count and pushes progress.
        server.destroyBlock(pos, false, player);
        return false;
    }

    /** The objective this node belongs to, or null. */
    @Nullable
    public static ObjectiveInstance resolveObjective(ServerLevel level, NestNodeBlockEntity entity) {
        MissionObjectiveDirector director = ObjectiveDirectors.peek(level);
        if (director == null || !entity.isBound()) {
            return null;
        }
        try {
            return director.registry().get(UUID.fromString(entity.objectiveId()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static BlockEntityType<NestNodeBlockEntity> type() {
        return HD2ObjectiveBlockEntities.NEST_NODE.get();
    }
}
