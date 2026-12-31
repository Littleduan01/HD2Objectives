package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.block.NestNodeBlockEntity;
import com.myhd2.hd2objectives.block.RadarStationBlockEntity;
import com.myhd2.hd2objectives.block.TerminalBlockEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Block entities for the three structures.
 *
 * <p><b>What a block entity is allowed to hold here.</b> Only a durable, position-derived link to
 * its objective: an instance id as a string and a node id. Never a reference to the objective
 * runtime — a {@code BlockEntity} outlives a mission (the chunk can be saved, the world can be
 * reloaded, the mission can end while the block is still in a chunk that has not ticked), so a
 * stored reference would be a world reference by proxy, which section 7 forbids.
 *
 * <p>Conversely the runtime never holds a {@code BlockPos} of a live structure as its primary
 * handle: it holds the anchor, which is a primitive. The two sides meet through the registry's
 * external-key index at the moment one of them needs the other, and never before.
 */
public final class HD2ObjectiveBlockEntities {

    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, HD2Objectives.MOD_ID);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<TerminalBlockEntity>>
            TERMINAL = BLOCK_ENTITIES.register("terminal",
                    () -> BlockEntityType.Builder
                            .of(TerminalBlockEntity::new, HD2ObjectiveBlocks.TERMINAL.get())
                            .build(null));

    public static final DeferredHolder<BlockEntityType<?>,
            BlockEntityType<RadarStationBlockEntity>> RADAR = BLOCK_ENTITIES.register(
                    "radar_station",
                    () -> BlockEntityType.Builder
                            .of(RadarStationBlockEntity::new, HD2ObjectiveBlocks.RADAR.get())
                            .build(null));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<NestNodeBlockEntity>>
            NEST_NODE = BLOCK_ENTITIES.register("nest_node",
                    () -> BlockEntityType.Builder
                            .of(NestNodeBlockEntity::new, HD2ObjectiveBlocks.NEST_NODE.get())
                            .build(null));

    private HD2ObjectiveBlockEntities() {
    }

    public static void register(IEventBus modBus) {
        BLOCK_ENTITIES.register(modBus);
    }
}
