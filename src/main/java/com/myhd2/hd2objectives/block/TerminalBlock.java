package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import com.myhd2.hd2objectives.core.ObjectiveConclusion;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.server.MissionObjectiveDirector;
import com.myhd2.hd2objectives.server.ObjectiveDirectors;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.state.BlockBehaviour.simpleCodec;
import net.minecraft.world.level.material.FluidState;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * The terminal upload console.
 *
 * <p>A block plus a block entity, as section 49 asks. The block owns nothing about the objective:
 * it knows its instance id, and every question is answered by asking the mission's director through
 * {@link ObjectiveDirectors}. That is what makes "the world owns the structure, the objective owns
 * the state" true rather than aspirational -a reloaded chunk comes back with a bound but possibly
 * orphaned block, and the block reports that honestly instead of inventing state.
 *
 * <p><b>Hardness is a gameplay decision, not a durability one.</b> The console is very hard and
 * explosion-proof so that it can only be interacted with through the objective's own rules: a
 * terminal that a stray grenade could delete would make the {@code structure_destroyed} failure
 * rule a lottery. Deliberate destruction is still possible with a pickaxe, which is what the failure
 * rule is for.
 */
public class TerminalBlock extends BaseEntityBlock {

    private static final VoxelShape BASE_SHAPE = box(-8, 0, 0, 24, 24, 16);

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level,
                                  BlockPos pos, CollisionContext context) {
        return BASE_SHAPE;
    }

    public TerminalBlock(Properties properties) {
        super(properties);
    }

    /**
     * The block's serialiser codec.
     *
     * <p>Required by {@code BaseEntityBlock} since 1.21.1. A single-argument block with no
     * blockstate properties has exactly one valid form, so the codec is the trivial one -
     * {@code simpleCodec} wires the constructor and says so in one line, instead of hand-rolling a
     * {@code MapCodec.unit} that would silently ignore a properties object a future change adds.
     */
    @Override
    protected com.mojang.serialization.MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(TerminalBlock::new);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TerminalBlockEntity(pos, state);
    }

    /** No ticker on purpose: every displayed value is pushed, never polled (section 45). */
    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                 BlockEntityType<T> type) {
        return null;
    }

    /**
     * Reports a deliberate break to the objective runtime.
     *
     * <p>This is the "ordinary gunfire / manual destruction" half of section 28 for the terminal's
     * {@code structure_destroyed} rule. It runs on the server only; a client-side call is ignored
     * because {@link #resolveObjective} needs a {@link ServerLevel}.
     */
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
                        "[HD2Objectives] terminal for {} was destroyed at {} by {}",
                        instance.definitionId(), pos, actor == null ? "the world"
                                : actor.toString().substring(0, 8));
            }
        }
        return removed;
    }

    /**
     * The objective this block belongs to, or null.
     *
     * <p>Resolved through the block entity's stored id rather than by position, so a terminal that
     * placement moved upward past an obstruction is still found -and so two objectives sharing an
     * anchor column cannot be confused for each other.
     */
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

    /** The block entity type, for the registration and for the renderer. */
    public static BlockEntityType<TerminalBlockEntity> type() {
        return HD2ObjectiveBlockEntities.TERMINAL.get();
    }
}
