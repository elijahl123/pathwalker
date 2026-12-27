package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** Tells trees apart whose branches touch each other, such as in a dark forest. */
final class Grove {
    /** How far out to look, and at how many logs at most. The biggest trees have about 300. */
    private static final int REACH = 24;
    private static final int MOST = 2000;

    private final Level level;
    private final Predicate<BlockState> wanted;

    Grove(Level level, Predicate<BlockState> wanted) {
        this.level = level;
        this.wanted = wanted;
    }

    /**
     * The logs that are connected to this one but belong to another tree, since they are closer to its trunk along the
     * wood.
     *
     * @param from a log, or where one was just broken
     */
    Set<BlockPos> others(BlockPos from) {
        // How the wood spreads out from here, so that the trunk closest along it comes first.
        Set<BlockPos> wood = new HashSet<>();
        List<BlockPos> roots = new ArrayList<>();
        Deque<BlockPos> next = new ArrayDeque<>(List.of(from));
        wood.add(from);
        while (!next.isEmpty() && wood.size() < MOST) {
            BlockPos p = next.poll();
            if (isRoot(p, from)) {
                roots.add(p);
            }
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                if (!wood.contains(q) && Math.abs(q.getX() - from.getX()) <= REACH && Math.abs(q.getZ() - from.getZ()) <= REACH
                        && wanted.test(level.getBlockState(q))) {
                    BlockPos log = q.immutable();
                    wood.add(log);
                    next.add(log);
                }
            }
        }
        if (roots.isEmpty()) {
            return Set.of();
        }
        Set<BlockPos> trunk = trunk(roots);
        if (trunk.size() == roots.size()) {
            return Set.of();
        }
        // From all trunks at once. What is equally far from two of them goes to the one that was begun.
        Map<BlockPos, Boolean> mine = new HashMap<>();
        for (BlockPos root : trunk) {
            mine.put(root, true);
            next.add(root);
        }
        for (BlockPos root : roots) {
            if (mine.putIfAbsent(root, false) == null) {
                next.add(root);
            }
        }
        while (!next.isEmpty()) {
            BlockPos p = next.poll();
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                if (wood.contains(q) && !mine.containsKey(q)) {
                    BlockPos log = q.immutable();
                    mine.put(log, mine.get(p));
                    next.add(log);
                }
            }
        }
        Set<BlockPos> others = new HashSet<>();
        mine.forEach((p, isMine) -> {
            if (!isMine) {
                others.add(p);
            }
        });
        return others;
    }

    /** The first of these and those right next to it, as some trees have a trunk that is two blocks wide. */
    private static Set<BlockPos> trunk(List<BlockPos> roots) {
        Set<BlockPos> trunk = new HashSet<>();
        Deque<BlockPos> next = new ArrayDeque<>(List.of(roots.get(0)));
        trunk.add(roots.get(0));
        while (!next.isEmpty()) {
            BlockPos p = next.poll();
            for (BlockPos q : roots) {
                if (Math.abs(q.getX() - p.getX()) <= 1 && Math.abs(q.getZ() - p.getZ()) <= 1 && trunk.add(q)) {
                    next.add(q);
                }
            }
        }
        return trunk;
    }

    /** Whether a trunk begins here: more wood above, and something below that isn't part of a tree. */
    private boolean isRoot(BlockPos p, BlockPos from) {
        BlockState below = level.getBlockState(p.below());
        return (p.above().equals(from) || wanted.test(level.getBlockState(p.above()))) && !below.is(BlockTags.LOGS) && !below.is(BlockTags.LEAVES)
                && below.isSolidRender();
    }
}
