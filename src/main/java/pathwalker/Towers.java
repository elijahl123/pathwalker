package pathwalker;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Finds where to put up scaffolding next to a building, and the clicks that make it higher. */
final class Towers {
    /** What is lower than this above the ground can be reached without. */
    static final int LOW = 3;
    private static final int DEPTH = 3;
    private static final int REACH = 4;

    private final Blueprint blueprint;
    private final int ground;
    /** Blocks that will be taken away again. */
    private final Set<BlockPos> temporary;
    /** Columns in the open, with nothing planned in them or only something high up, such as the edge of a roof. */
    private final Set<BlockPos> open = new HashSet<>();

    /**
     * @param ground the height of the player's feet at the site
     * @param margin how far around the building to look
     * @param temporary blocks that will be taken away again, so that no tower may stand on them
     */
    Towers(Blueprint blueprint, int ground, int margin, Set<BlockPos> temporary) {
        this.temporary = temporary;
        this.blueprint = blueprint;
        this.ground = ground;
        BlockPos low = blueprint.low().offset(-margin, 0, -margin), high = blueprint.high().offset(margin, 0, margin);
        // Starts outside, so that nobody ends up in a courtyard without a way out.
        Deque<BlockPos> queue = new ArrayDeque<>(List.of(low.atY(0)));
        open.addAll(queue);
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos next = p.relative(d);
                if (next.getX() >= low.getX() && next.getX() <= high.getX() && next.getZ() >= low.getZ() && next.getZ() <= high.getZ()
                        && top(next) >= ground + LOW && open.add(next)) {
                    queue.add(next);
                }
            }
        }
    }

    /** How many blocks of scaffolding it takes to step onto the top of the building. */
    int height() {
        return blueprint.high().getY() - ground + 1;
    }

    /** How high the player's feet can get in a column. */
    private int top(BlockPos column) {
        int[] planned = blueprint.column(column);
        return planned == null ? blueprint.high().getY() + 1 : planned[0] - 2;
    }

    /** How many it takes from this place on the ground. */
    int height(BlockPos base) {
        return top(base) - base.getY();
    }

    /** The place on the ground where a tower in this column would begin, or null when there is no room for one. */
    private BlockPos base(Level level, BlockPos column) {
        BlockPos p = column.atY(ground + DEPTH);
        while (!level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP) || level.getBlockState(p.below()).is(Blocks.SCAFFOLDING)) {
            p = p.below();
            if (p.getY() < ground - DEPTH) {
                return null;
            }
        }
        if (temporary.contains(p.below())) {
            return null;
        }
        for (int y = p.getY(); y <= top(column) + 1; y++) {
            BlockPos q = column.atY(y);
            BlockState state = level.getBlockState(q);
            if (!state.is(Blocks.SCAFFOLDING) && !state.canBeReplaced() || !state.getFluidState().isEmpty() || WorldView.isDanger(state)
                    // Towers side by side would hold each other up when one is taken down.
                    || Direction.Plane.HORIZONTAL.stream().anyMatch(d -> level.getBlockState(q.relative(d)).is(Blocks.SCAFFOLDING))) {
                return null;
            }
        }
        return p;
    }

    /**
     * Where the most layers from a certain one on are right beside the tower, or null when there is no place.
     *
     * @param y     the height of the player's feet that it has to reach
     * @param count how much scaffolding there is
     */
    BlockPos best(LocalPlayer player, int y, int count, Collection<BlockPos> bad) {
        List<BlockPos> places = open.stream().filter(c -> top(c) >= y).map(c -> base(player.level(), c))
                .filter(p -> p != null && !bad.contains(p) && p.getY() + count >= y).toList();
        int most = places.stream().mapToInt(p -> beside(p, y)).max().orElse(0);
        return places.stream().filter(p -> beside(p, y) == most).filter(p -> near(p, y) > 0)
                .max(Comparator.comparingInt((BlockPos p) -> near(p, y)).thenComparingDouble(p -> -p.distSqr(player.blockPosition()))).orElse(null);
    }

    /** How many layers can be stepped on from a column. */
    private int beside(BlockPos column, int from) {
        return (int) IntStream.range(from - 1, top(column))
                .filter(y -> Direction.Plane.HORIZONTAL.stream().anyMatch(d -> blueprint.fills(column.relative(d).atY(y)))).count();
    }

    /** How much of the building is within reach at some height. */
    private int near(BlockPos p, int from) {
        return (int) blueprint.plan().keySet().stream().filter(b -> b.getY() >= from && b.getY() <= top(p) + REACH
                && Math.hypot(b.getX() - p.getX(), b.getZ() - p.getZ()) <= REACH).count();
    }

    /** Where a tower could stand to reach one of the blocks, the closest first. */
    Deque<BlockPos> around(Level level, BlockPos block, Collection<BlockPos> bad) {
        return new ArrayDeque<>(open.stream().filter(c -> Math.hypot(c.getX() - block.getX(), c.getZ() - block.getZ()) <= REACH)
                .map(c -> base(level, c)).filter(p -> Objects.nonNull(p) && !bad.contains(p))
                .sorted(Comparator.comparingDouble(p -> Math.hypot(p.getX() - block.getX(), p.getZ() - block.getZ()))).toList());
    }

    /** How many blocks high the scaffolding is that begins here. */
    static int standing(Level level, BlockPos base) {
        int height = 0;
        while (level.getBlockState(base.above(height)).is(Blocks.SCAFFOLDING)) {
            height++;
        }
        return height;
    }

    /** Where to click with scaffolding in hand to put one more on top, or null when that can't be done from here. */
    static BlockHitResult click(LocalPlayer player, BlockPos base) {
        Level level = player.level();
        Vec3 eye = player.getEyePosition();
        for (int i = 0, height = standing(level, base); i < height; i++) {
            Vec3 middle = Vec3.atCenterOf(base.above(i));
            for (Direction side : Direction.Plane.HORIZONTAL) {
                Vec3 out = Vec3.atLowerCornerOf(side.getUnitVec3i()), point = middle.add(out.scale(0.5));
                if (eye.subtract(point).dot(out) <= 0.05) {
                    continue;
                }
                Vec3 end = eye.add(point.subtract(eye).normalize().scale(player.blockInteractionRange()));
                BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (hit.getType() == HitResult.Type.BLOCK && !hit.isInside() && hit.getDirection() == side
                        && hit.getBlockPos().equals(base.above(i))) {
                    return hit;
                }
            }
        }
        return null;
    }
}
