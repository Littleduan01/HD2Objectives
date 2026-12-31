package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.block.NestNodeBlock;
import com.myhd2.hd2objectives.block.RadarStationBlock;
import com.myhd2.hd2objectives.block.TerminalBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Objective structure blocks.
 *
 * <p>Section 49 asks for terminal and radar to be a block plus a block entity rather than a custom
 * entity. The reason matters for the framework, not just for the art budget: a block is saved by
 * the chunk, survives a relog, is visible to vanilla tooling, and — critically — cannot be "kept
 * alive" by the objective runtime. Section 7 forbids a long-lived world reference, and the cheapest
 * way to obey that is for the world to own the structure and for the objective to find it by
 * position when it needs it.
 *
 * <p><b>Hardness is a gameplay rule here, not a durability number.</b> Every structure block is
 * very hard and completely blast-proof. That combination is deliberate:
 *
 * <ul>
 *   <li>{@code blastResistance(Float.MAX_VALUE)} means a vanilla explosion <b>never</b> deletes an
 *       objective block on its own. The nest's destruction therefore has exactly one author — the
 *       objective's own explosion bridge — instead of two racing ones. Without it, a node could be
 *       removed by the vanilla blast and again by the framework, and the second removal would be a
 *       duplicate that section 44 requires to be impossible.</li>
 *   <li>{@code strength(50)} means an ordinary hit does almost nothing, so "ordinary gunfire
 *       destroys a node" is decided by the definition's {@code requiresExplosion} flag and not by
 *       how many times somebody swung a pickaxe. A terminal can still be deliberately broken; it
 *       just takes long enough to be a decision.</li>
 * </ul>
 *
 * <p>Breaking is also legal by design: the terminal's and radar's {@code STRUCTURE_DESTROYED}
 * failure rule has to be reachable by a player who means it (section 34), and an orphaned node left
 * behind by an ended mission must not become an indestructible object in the world.
 *
 * <p>The blocks register no items: an objective structure is placed by the framework, not carried by
 * a player. An item would be a second way to create an objective, and section 14 wants exactly one
 * authority for that.
 */
public final class HD2ObjectiveBlocks {

    /** Hardness shared by every structure block. See the class javadoc. */
    private static final float STRUCTURE_HARDNESS = 50.0F;

    /** Blast resistance shared by every structure block: effectively immune to vanilla blasts. */
    private static final float STRUCTURE_BLAST_RESISTANCE = Float.MAX_VALUE;

    public static final DeferredRegister.Blocks BLOCKS =
            DeferredRegister.createBlocks(HD2Objectives.MOD_ID);

    /** Terminal upload console. */
    public static final DeferredBlock<TerminalBlock> TERMINAL =
            BLOCKS.register("terminal", () -> new TerminalBlock(properties(MapColor.COLOR_LIGHT_GRAY)
                    .sound(SoundType.METAL)));

    /** Radar station dish mount. */
    public static final DeferredBlock<RadarStationBlock> RADAR =
            BLOCKS.register("radar_station", () -> new RadarStationBlock(
                    properties(MapColor.COLOR_GRAY).sound(SoundType.METAL)));

    /** Standalone industrial valve for mission structures. */
    public static final DeferredBlock<Block> INDUSTRIAL_VALVE =
            BLOCKS.register("industrial_valve", () -> new Block(
                    properties(MapColor.COLOR_GRAY).sound(SoundType.METAL)));

    /** One destructible node of a Terminid nest. */
    public static final DeferredBlock<NestNodeBlock> NEST_NODE =
            BLOCKS.register("nest_node", () -> new NestNodeBlock(properties(MapColor.COLOR_PURPLE)
                    .sound(SoundType.SLIME_BLOCK)));

    /** The nest's central mound. Carries no objective state; it is the visual anchor. */
    public static final DeferredBlock<Block> NEST_CORE =
            BLOCKS.register("nest_core", () -> new Block(properties(MapColor.COLOR_BLACK)
                    .sound(SoundType.SLIME_BLOCK)));

    private HD2ObjectiveBlocks() {
    }

    private static BlockBehaviour.Properties properties(MapColor color) {
        return BlockBehaviour.Properties.of()
                .mapColor(color)
                .strength(STRUCTURE_HARDNESS, STRUCTURE_BLAST_RESISTANCE)
                .requiresCorrectToolForDrops()
                .noLootTable()
                .noOcclusion();
    }

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
    }
}
