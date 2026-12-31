package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * One destructible node of a Terminid nest.
 *
 * <p>Holds its objective id, its node id and its health ratio. The health ratio is the only value
 * the client needs (section 48: "destruction state / simple particles"), and it is in basis points
 * so the saved NBT carries no floating-point drift across a chunk save.
 *
 * <p><b>Why a block and not an entity.</b> Section 49 allows either for the nest but asks for the
 * reason to be stated. A block is the right answer here for three reasons: it is saved by the chunk
 * with no runtime bookkeeping at all; it cannot be "kept alive" by the objective (which is what
 * section 7 is about); and the explosion path already has a block list, so {@code
 * ExplosionEvent.Detonate} gives the framework the exact set of positions a blast touched without
 * any spatial query. An entity would need a per-tick despawn guard, a chunk ticket, and its own
 * damage routing through a pipeline that section 29 explicitly says must stay Terminid-only.
 *
 * <p><b>No ticker.</b> Like the other two structures, this block entity never ticks. The health
 * value is pushed by the server-side component when a node takes damage.
 */
public class NestNodeBlockEntity extends ObjectiveBlockEntity {

    public NestNodeBlockEntity(BlockPos pos, BlockState state) {
        super(HD2ObjectiveBlockEntities.NEST_NODE.get(), pos, state);
    }

    /** True when this node has already been destroyed. */
    public boolean isBroken() {
        return isDestroyed();
    }

    /** True when the node is damaged but standing. Drives the cracked model variant. */
    public boolean isDamaged() {
        double ratio = healthRatio();
        return ratio > 0.0 && ratio < 1.0;
    }
}
