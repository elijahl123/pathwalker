package pathwalker;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import pathwalker.core.Pos;

/**
 * Tells wood that grew from wood that somebody has built with. That is trees, and loose wood without any leaves as well:
 * fallen trunks, stumps, and what was left in the air when a tree was cut.
 *
 * <p>All logs that touch each other are looked at together, since the lower trunk and the branches of many trees are far
 * from the leaves. What was found out is remembered for a while: a tree loses its leaves while it is being cut, and the
 * rest of it is still the same tree. Only for use on the game's own thread.
 */
final class Timber {
    /** How many logs to look at together. The biggest trees have about 300, but in a dark forest they all touch. */
    private static final int MOST = 1500;
    /** For how long wood stays part of a tree without another look, and for how long anything else is left alone. */
    private static final int TREE_TICKS = 6000;
    private static final int OTHER_TICKS = 100;
    private static final int MOST_KNOWN = 100_000;
    /** Loose wood that stands on the ground has at most this many logs, on so small a piece of ground. */
    private static final int MOST_STANDING = 100;
    private static final int WIDTH = 3;
    /** A fallen trunk is longer, but narrow and low. */
    private static final int LENGTH = 16;
    private static final int LOW = 2;
    /** What the player may have put down next to a tree without building anything. */
    private static final Set<Block> TOOLS = Set.of(Blocks.CRAFTING_TABLE, Blocks.FURNACE, Blocks.TORCH, Blocks.WALL_TORCH, Blocks.CHEST,
            Blocks.COBBLESTONE, Blocks.COBBLED_DEEPSLATE);
    /** What else grows on trees and around them. */
    private static final Set<Block> WILD = Set.of(Blocks.MANGROVE_ROOTS, Blocks.MUDDY_MANGROVE_ROOTS, Blocks.MANGROVE_PROPAGULE, Blocks.COCOA,
            Blocks.BEE_NEST, Blocks.MOSS_CARPET, Blocks.PALE_MOSS_CARPET, Blocks.PALE_HANGING_MOSS, Blocks.CREAKING_HEART, Blocks.RESIN_CLUMP,
            Blocks.SHROOMLIGHT, Blocks.SOUL_SAND, Blocks.LILY_PAD, Blocks.BAMBOO, Blocks.SWEET_BERRY_BUSH, Blocks.MUSHROOM_STEM, Blocks.DIRT_PATH);

    private record Verdict(boolean grown, long until) { }

    private static final Map<BlockPos, Verdict> KNOWN = new HashMap<>();
    private static Level known;

    private Timber() { }

    /** Whether the log at this place grew there, so that it may be cut. */
    static boolean isGrown(Level level, Pos p) {
        if (level.getChunkSource().getChunkNow(p.x() >> 4, p.z() >> 4) == null) {
            return true;
        }
        if (known != level || KNOWN.size() > MOST_KNOWN) {
            KNOWN.clear();
            known = level;
        }
        BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
        if (!level.getBlockState(pos).is(BlockTags.LOGS)) {
            return false;
        }
        Verdict verdict = KNOWN.get(pos);
        long now = level.getGameTime();
        if (verdict == null || now > verdict.until || now < verdict.until - TREE_TICKS) {
            look(level, pos, now);
            verdict = KNOWN.get(pos);
        }
        return verdict.grown;
    }

    /** Called when a log is gone. What is put there later is something else. */
    static void forget(BlockPos pos) {
        KNOWN.remove(pos);
    }

    static void forgetAll() {
        KNOWN.clear();
    }

    /** Looks at all the wood that is connected to this log. */
    private static void look(Level level, BlockPos from, long now) {
        Set<BlockPos> wood = new HashSet<>(Set.of(from));
        Deque<BlockPos> next = new ArrayDeque<>(wood);
        boolean leafy = false, built = false, wild = true;
        while (!next.isEmpty() && wood.size() < MOST) {
            BlockPos p = next.poll();
            built |= isWorked(level.getBlockState(p));
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                BlockState state = level.getBlockState(q);
                if (state.is(BlockTags.LOGS)) {
                    if (!wood.contains(q)) {
                        BlockPos log = q.immutable();
                        wood.add(log);
                        next.add(log);
                    }
                } else if (isFoliage(state)) {
                    leafy = true;
                } else if (!isWild(level, q, state)) {
                    wild = false;
                    built |= !TOOLS.contains(state.getBlock());
                }
            }
        }
        boolean all = leafy && !built || PathwalkerClient.config.looseWood && !leafy && !built && wild && isLoose(level, wood);
        for (BlockPos p : wood) {
            // A house may touch a tree, and then only what is right below the leaves is sure to belong to the tree.
            boolean grown = all || leafy && !isPost(level, p) && CraftingJob.isTree(level, new Pos(p.getX(), p.getY(), p.getZ()));
            KNOWN.put(p, new Verdict(grown, now + (grown ? TREE_TICKS : OTHER_TICKS)));
        }
    }

    /** Whether this log is held on two sides by something that was built, like the corner of a house. */
    private static boolean isPost(Level level, BlockPos p) {
        return Direction.stream().map(p::relative).filter(q -> {
            BlockState state = level.getBlockState(q);
            return !state.is(BlockTags.LOGS) && !isWild(level, q, state) && !TOOLS.contains(state.getBlock());
        }).count() > 1;
    }

    /** Leaves that grew, not those that a player has placed. */
    private static boolean isFoliage(BlockState state) {
        return state.is(BlockTags.WART_BLOCKS) || state.is(BlockTags.LEAVES) && !state.getValueOrElse(LeavesBlock.PERSISTENT, false);
    }

    /** Stripped logs and wood with bark all around don't grow. */
    private static boolean isWorked(BlockState state) {
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return name.startsWith("stripped_") || name.endsWith("_wood") || name.endsWith("_hyphae");
    }

    /** What is found next to wood that nobody has built with. */
    private static boolean isWild(Level level, BlockPos p, BlockState state) {
        return state.isAir() || House.isNatural(level, p, state) || state.is(BlockTags.LEAVES) || state.is(BlockTags.DIRT) || state.is(BlockTags.NYLIUM)
                || state.is(BlockTags.BASE_STONE_NETHER) || state.is(BlockTags.REPLACEABLE) || state.getBlock() instanceof VineBlock
                || WILD.contains(state.getBlock());
    }

    /**
     * Whether wood without leaves is shaped like a part of a tree. In the air it always is. On the ground it has to be a
     * trunk or lie there like a fallen one, since a hut or a fence can be made of nothing but logs, too.
     */
    private static boolean isLoose(Level level, Set<BlockPos> wood) {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (BlockPos p : wood) {
            minY = Math.min(minY, p.getY());
            maxY = Math.max(maxY, p.getY());
            BlockState below = level.getBlockState(p.below());
            if (below.isSolidRender() && !below.is(BlockTags.LOGS)) {
                minX = Math.min(minX, p.getX());
                maxX = Math.max(maxX, p.getX());
                minZ = Math.min(minZ, p.getZ());
                maxZ = Math.max(maxZ, p.getZ());
            }
        }
        if (minX > maxX) {
            return wood.size() < MOST;
        }
        int width = Math.min(maxX - minX, maxZ - minZ) + 1, length = Math.max(maxX - minX, maxZ - minZ) + 1;
        return wood.size() <= MOST_STANDING && (length <= WIDTH || width == 1 && length <= LENGTH && maxY - minY < LOW);
    }
}
