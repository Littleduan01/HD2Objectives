package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Structure-block identity helpers.
 *
 * <p>Two questions, one file, so that "is this block mine?" has exactly one implementation. The
 * placement/removal code needs it to decide whether it may delete a block (section 46: an objective
 * cleans only its own structure), and the explosion path needs it to decide whether a blast inside
 * an objective's neighbourhood actually touched something it owns.
 *
 * <p>Deliberately built on block identity rather than on a block-entity lookup: a
 * {@code getBlockEntity} call loads nothing but does allocate, and the explosion path runs for
 * every blast. A block-state comparison is the cheapest correct answer.
 */
public final class ObjectiveStructureBlocks {

    private ObjectiveStructureBlocks() {
    }

    /** True when the state is any objective structure block. */
    public static boolean isObjectiveBlock(BlockState state) {
        return state != null && (state.is(HD2ObjectiveBlocks.TERMINAL.get())
                || state.is(HD2ObjectiveBlocks.RADAR.get())
                || state.is(HD2ObjectiveBlocks.NEST_NODE.get())
                || state.is(HD2ObjectiveBlocks.NEST_CORE.get()));
    }

    /** True when the state is specifically a destructible nest node. */
    public static boolean isNestNode(BlockState state) {
        return state != null && state.is(HD2ObjectiveBlocks.NEST_NODE.get());
    }

    /** True when the state is the nest's central mound. Carries no objective state. */
    public static boolean isNestCore(BlockState state) {
        return state != null && state.is(HD2ObjectiveBlocks.NEST_CORE.get());
    }

    /** True when the state is the terminal's console. */
    public static boolean isTerminal(BlockState state) {
        return state != null && state.is(HD2ObjectiveBlocks.TERMINAL.get());
    }

    /** True when the state is the radar's mount. */
    public static boolean isRadar(BlockState state) {
        return state != null && state.is(HD2ObjectiveBlocks.RADAR.get());
    }

    /**
     * True when breaking this block should be reported to the objective runtime.
     *
     * <p>Every structure block qualifies: the terminal and the radar because breaking one is a
     * failure condition when the definition says so, and the nest nodes because breaking one is
     * <i>progress</i> when the definition allows gunfire. The distinction lives in the component,
     * not here — this method only answers "is this ours".
     */
    public static boolean isObjectiveStructure(BlockState state) {
        return isObjectiveBlock(state);
    }
}
