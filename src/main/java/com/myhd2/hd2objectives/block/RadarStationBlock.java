package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import com.myhd2.hd2objectives.core.ObjectiveConclusion;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.server.MissionObjectiveDirector;
import com.myhd2.hd2objectives.server.ObjectiveDirectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;

import static net.minecraft.world.level.block.state.BlockBehaviour.simpleCodec;
import net.minecraft.world.level.material.FluidState;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * The radar station's mount.
 *
 * <p>A block plus a block entity, as section 49 asks. The dish's rotation is driven by the two
 * values the block entity carries (section 48); everything else about the mechanic -the target,
 * the tolerance, the hold, the operator lock -lives on the server and is never sent to the client
 * as anything but a rendered angle and a tracker line.
 *
 * <p>Explosion-proof and very hard, for the same reason the terminal is: the
 * {@code structure_destroyed} failure rule has to be something a player does on purpose, not
 * something a stray blast rolls for.
 */
public class RadarStationBlock extends BaseEntityBlock {

    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;
    private static final VoxelShape BASE_SHAPE = box(-8, 0, -8, 24, 16, 24);

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level,
                                  BlockPos pos, CollisionContext context) {
        return BASE_SHAPE;
    }

    public RadarStationBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.SOUTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(FACING);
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
        return simpleCodec(RadarStationBlock::new);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new RadarStationBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                 BlockEntityType<T> type) {
        return null;
    }

    @Override
    public boolean onDestroyedByPlayer(BlockState state, Level level, BlockPos pos, Player player,
                                       boolean willHarvest, FluidState fluid) {
        boolean removed = super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid);
        if (removed && level instanceof ServerLevel server) {
            ObjectiveInstance instance = resolveObjective(server, pos);
            MissionObjectiveDirector director = ObjectiveDirectors.peek(server);
            if (instance != null && director != null) {
                UUID actor = player == null ? null : player.getUUID();
                director.fail(instance, ObjectiveConclusion.STRUCTURE_DESTROYED);
                com.myhd2.hd2objectives.HD2Objectives.logger().info(
                        "[HD2Objectives] radar for {} was destroyed at {} by {}",
                        instance.definitionId(), pos, actor == null ? "the world"
                                : actor.toString().substring(0, 8));
            }
        }
        return removed;
    }

    /** The objective this mount belongs to, or null. See {@link TerminalBlock#resolveObjective}. */
    @Nullable
    public static ObjectiveInstance resolveObjective(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof ObjectiveBlockEntity entity)
                || !entity.isBound()) {
            return null;
        }
        MissionObjectiveDirector director = ObjectiveDirectors.peek(level);
        if (director == null) {
            return null;
        }
        try {
            return director.registry().get(UUID.fromString(entity.objectiveId()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static BlockEntityType<RadarStationBlockEntity> type() {
        return HD2ObjectiveBlockEntities.RADAR.get();
    }
}
