package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The terminal console's block entity.
 *
 * <p>Holds the upload percentage, the step id and the objective state so a client can light the
 * console's screen without knowing anything about the objective framework. Section 48 asks for
 * "simple screen / light state" and nothing more; the model itself is a Minecraft-style blockout,
 * because section 12 explicitly defers final art.
 *
 * <p>No ticker. The block entity never ticks: every value it displays is pushed to it by the
 * server-side component when it changes, which is what keeps a mission's terminal from costing a
 * block tick per tick for the length of a raid.
 */
public class TerminalBlockEntity extends ObjectiveBlockEntity {

    public TerminalBlockEntity(BlockPos pos, BlockState state) {
        super(HD2ObjectiveBlockEntities.TERMINAL.get(), pos, state);
    }

    /** Generated radar terminals use a separate display, including when dark or uploading. */
    public boolean radarConsole() {
        return "radar_console".equals(nodeId());
    }

    /** True when the client should render the console as powered. */
    public boolean isPowered() {
        String state = objectiveState();
        return "ACTIVE".equals(state) || "COMPLETING".equals(state) || "COMPLETED".equals(state);
    }

    /** True when the console is finished and should show the completion light. */
    public boolean isFinished() {
        return "COMPLETED".equals(objectiveState());
    }

    /** True when the console failed. Drawn as a dead panel rather than a lit one. */
    public boolean isFailed() {
        return "FAILED".equals(objectiveState()) || "CANCELLED".equals(objectiveState());
    }

    /** True when a player is close enough for the console to show its interaction prompt. */
    public boolean isInteractive() {
        return isPowered() && !isFinished() && !isFailed();
    }
}
