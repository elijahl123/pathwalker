package pathwalker;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.RedStoneOreBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

/** Finds the click that puts a block down the way it is planned, by asking the game what each click would give. */
final class Placement {
    /** Not right in the middle, where rounding could make it the other half of the block for the server. */
    private static final double[][] SPOTS = {{0.05, 0.05}, {0, -0.3}, {0, 0.3}, {-0.3, 0}, {0.3, 0}};
    /** Kept in reserve, since the player won't stand exactly in the middle of a block. */
    private static final double SPARE_REACH = 0.3;
    private static final AABB NOWHERE = new AABB(0, -10_000, 0, 0.1, -9_999, 0.1);
    private static final Method PLACEMENT_STATE;

    static {
        try {
            PLACEMENT_STATE = BlockItem.class.getDeclaredMethod("getPlacementState", BlockPlaceContext.class);
            PLACEMENT_STATE.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    /** @param sneak whether the player must sneak, since the click would open or use the block otherwise */
    record Click(BlockHitResult hit, boolean sneak) { }

    /** Something to place. With {@code loose} it may face any way. */
    record Wish(BlockPos pos, BlockState state, ItemStack stack, boolean loose) { }

    private Placement() { }

    /** What would be at the position after a click, or null when nothing would be placed there. */
    private static BlockState simulate(LocalPlayer player, ItemStack stack, BlockHitResult hit, BlockPos pos, float yaw,
                                       float pitch, AABB body) {
        if (!(stack.getItem() instanceof BlockItem item)) {
            return null;
        }
        float oldYaw = player.getYRot(), oldPitch = player.getXRot();
        AABB oldBody = player.getBoundingBox();
        try {
            player.setYRot(yaw);
            player.setXRot(pitch);
            player.setBoundingBox(body);
            BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
            if (!context.canPlace() || (context = item.updatePlacementContext(context)) == null
                    || !context.getClickedPos().equals(pos)) {
                return null;
            }
            BlockState next = (BlockState) PLACEMENT_STATE.invoke(item, context);
            // The game looks for the player only near where they are now, not where they would be. Without this, it would
            // seem possible to place a block from the very spot that it goes to.
            return next != null && Shapes.joinIsNotEmpty(next.getCollisionShape(player.level(), pos).move(pos), Shapes.create(body), BooleanOp.AND)
                    ? null : next;
        } catch (IllegalAccessException | InvocationTargetException e) {
            PathwalkerClient.LOGGER.warn("Can't tell how {} would be placed", stack, e);
            return null;
        } finally {
            player.setYRot(oldYaw);
            player.setXRot(oldPitch);
            player.setBoundingBox(oldBody);
        }
    }

    /**
     * The sides from which the block can be placed as planned, if the player could look at them from anywhere.
     *
     * @param support which of the blocks around to go by
     */
    static Set<Direction> sides(LocalPlayer player, Wish wish, Predicate<BlockPos> support) {
        Set<Direction> sides = EnumSet.noneOf(Direction.class);
        BlockState there = player.level().getBlockState(wish.pos);
        for (Direction side : Direction.values()) {
            if (support.test(wish.pos.relative(side)) && couldPlace(player, wish, there, side)) {
                sides.add(side);
            }
        }
        return sides;
    }

    /**
     * From where it can be placed as planned: for each side with something to click on, in the order of {@link Direction}, a bit
     * for each of the four ways the player may look then, from south on by way of west, and the same again for looking steeply down
     * and steeply up.
     */
    static int[] ways(LocalPlayer player, Wish wish) {
        BlockState there = Blocks.AIR.defaultBlockState();
        int[] ways = new int[6];
        for (Direction side : Direction.values()) {
            for (int quarter = 0; quarter < 4; quarter++) {
                for (int steep = 0; steep < 3; steep++) {
                    if (couldPlace(player, wish, there, side, quarter * 90, steep)) {
                        ways[side.ordinal()] |= 1 << quarter + 4 * steep;
                    }
                }
            }
        }
        return ways;
    }

    private static boolean couldPlace(LocalPlayer player, Wish wish, BlockState there, Direction side, int yaw, int steep) {
        if (steep == 1 && side == Direction.UP || steep == 2 && side == Direction.DOWN) {
            return false;
        }
        double towards = Vec3.directionFromRotation(0, yaw).dot(Vec3.atLowerCornerOf(side.getUnitVec3i()));
        if (side.getAxis().isHorizontal() && towards < -0.1) {
            return false;
        }
        for (double[] spot : SPOTS) {
            BlockHitResult hit = sent(new BlockHitResult(point(wish.pos, side, spot), side.getOpposite(), wish.pos, false));
            for (int pitch : steep == 1 ? new int[] {60} : steep == 2 ? new int[] {-60} : new int[] {0, side == Direction.UP ? -40 : 40}) {
                BlockState next = simulate(player, wish.stack, hit, wish.pos, yaw, pitch, NOWHERE);
                if (next != null && Blueprint.leadsTo(there, next, wish.state, wish.loose)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The places around it from which it could be placed as planned if there was a block, the easiest first. */
    static List<BlockPos> helpers(LocalPlayer player, Wish wish, Predicate<BlockPos> open) {
        BlockState there = player.level().getBlockState(wish.pos);
        return sides(player, wish, open).stream().sorted(Comparator.comparingInt((Direction side) -> side == Direction.DOWN ? 0
                : side == Direction.UP ? 2 : couldPlace(player, wish, there, side, true) ? 1 : 3)).map(wish.pos::relative).toList();
    }

    private static boolean couldPlace(LocalPlayer player, Wish wish, BlockState there, Direction side) {
        return couldPlace(player, wish, there, side, false);
    }

    /** @param straight whether the player has to look straight at that side, rather than past it */
    private static boolean couldPlace(LocalPlayer player, Wish wish, BlockState there, Direction side, boolean straight) {
        Direction face = side.getOpposite();
        for (double[] spot : SPOTS) {
            // As if the block itself were clicked, so that it works for a support that isn't there yet.
            BlockHitResult hit = sent(new BlockHitResult(point(wish.pos, side, spot), face, wish.pos, false));
            for (int yaw = 0; yaw < 360; yaw += wish.state.getValues().anyMatch(v -> v.property().getName().equals("rotation")) ? 15 : 90) {
                // Nobody sees a side of a block while looking the other way.
                double towards = Vec3.directionFromRotation(0, yaw).dot(Vec3.atLowerCornerOf(side.getUnitVec3i()));
                if (side.getAxis().isHorizontal() && towards < (straight ? 0.5 : -0.1)) {
                    continue;
                }
                for (int pitch = side == Direction.DOWN ? 0 : -70; pitch <= (side == Direction.UP ? 0 : 70); pitch += 70) {
                    BlockState next = simulate(player, wish.stack, hit, wish.pos, yaw, pitch, NOWHERE);
                    if (next != null && Blueprint.leadsTo(there, next, wish.state, wish.loose)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A point on the border between a block and the one at its side. */
    private static Vec3 point(BlockPos pos, Direction side, double[] spot) {
        Vec3 middle = Vec3.atCenterOf(pos).add(side.getStepX() * 0.5, side.getStepY() * 0.5, side.getStepZ() * 0.5);
        return switch (side.getAxis()) {
            case X -> middle.add(0, spot[1], spot[0]);
            case Y -> middle.add(spot[0], 0, spot[1]);
            case Z -> middle.add(spot[0], spot[1], 0);
        };
    }

    /**
     * The click that does it, or null when there is none.
     *
     * @param eye      where the player's eyes are when standing
     * @param lower    how much lower they are when sneaking
     * @param body     the space that the player takes up
     * @param exact    whether the player is there now, rather than only planning to be
     */
    static Click find(LocalPlayer player, Vec3 eye, double lower, AABB body, Wish wish, boolean exact) {
        Level level = player.level();
        double reach = player.blockInteractionRange() - (exact ? 0 : SPARE_REACH);
        if (eye.distanceTo(Vec3.atCenterOf(wish.pos)) > reach + 1) {
            return null;
        }
        BlockState there = level.getBlockState(wish.pos);
        if (!there.isAir() && !there.getShape(level, wish.pos).isEmpty()) {
            BlockHitResult hit = onItself(player, eye, reach, body, wish, there);
            if (hit != null) {
                return new Click(hit, false);
            }
        }
        if (there.is(Blocks.FLOWER_POT)) {
            return null;
        }
        List<Direction> later = new ArrayList<>();
        for (Direction side : Direction.values()) {
            BlockPos support = wish.pos.relative(side);
            BlockState state = level.getBlockState(support);
            if (!isSupport(level, support)) {
                continue;
            }
            if (!isHarmless(level, support, state)) {
                later.add(side);
                continue;
            }
            BlockHitResult hit = beside(player, eye, reach, body, wish, there, side);
            if (hit != null) {
                return new Click(hit, false);
            }
        }
        for (Direction side : later) {
            BlockHitResult hit = beside(player, eye.subtract(0, lower, 0), reach, body, wish, there, side);
            if (hit != null) {
                return new Click(hit, true);
            }
        }
        return null;
    }

    static boolean isSupport(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir() && !state.canBeReplaced() && !state.getShape(level, pos).isEmpty();
    }

    /** Whether clicking on it does nothing. */
    static boolean isHarmless(Level level, BlockPos pos, BlockState state) {
        var block = state.getBlock();
        return block instanceof StairBlock || block instanceof SlabBlock || block instanceof WallBlock
                || block instanceof FenceBlock || block instanceof IronBarsBlock
                || state.isCollisionShapeFullBlock(level, pos) && !state.hasBlockEntity() && state.getMenuProvider(level, pos) == null
                && !(block instanceof NoteBlock) && !(block instanceof RedStoneOreBlock);
    }

    /** Adds to what is there already, such as the second slab or another candle. */
    private static BlockHitResult onItself(LocalPlayer player, Vec3 eye, double reach, AABB body, Wish wish, BlockState there) {
        Level level = player.level();
        AABB box = there.getShape(level, wish.pos).bounds().move(wish.pos);
        for (Direction side : Direction.values()) {
            Vec3 point = box.getCenter().add(side.getStepX() * box.getXsize() * 0.48, side.getStepY() * box.getYsize() * 0.48,
                    side.getStepZ() * box.getZsize() * 0.48);
            BlockHitResult hit = clip(player, eye, point, reach);
            if (hit == null || !hit.getBlockPos().equals(wish.pos)) {
                continue;
            }
            if (there.is(Blocks.FLOWER_POT) && Blueprint.potted(wish.state) != null || gives(player, eye, body, wish, there, hit)) {
                return hit;
            }
        }
        return null;
    }

    private static BlockHitResult beside(LocalPlayer player, Vec3 eye, double reach, AABB body, Wish wish, BlockState there,
                                         Direction side) {
        BlockPos support = wish.pos.relative(side);
        Vec3 inward = Vec3.atLowerCornerOf(side.getOpposite().getUnitVec3i());
        if (eye.subtract(point(wish.pos, side, SPOTS[0])).dot(inward) <= 0.01) {
            return null;
        }
        for (double[] spot : SPOTS) {
            BlockHitResult hit = clip(player, eye, point(wish.pos, side, spot), reach);
            if (hit != null && hit.getBlockPos().equals(support) && gives(player, eye, body, wish, there, hit)) {
                return hit;
            }
        }
        return null;
    }

    private static BlockHitResult clip(LocalPlayer player, Vec3 eye, Vec3 point, double reach) {
        if (eye.distanceTo(point) > reach) {
            return null;
        }
        Vec3 end = eye.add(point.subtract(eye).normalize().scale(reach));
        BlockHitResult hit = player.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.BLOCK ? sent(hit) : null;
    }

    /**
     * The click as the server gets it. The point goes over the line as three small numbers counted from the block, which
     * is less exact than what the game works with here. A point a hair to one side of the middle of a block arrives in the
     * middle, and a door that was to hang on the right then hangs on the left. Going by what arrives, such a point is
     * seen to be no good and another one is taken.
     */
    static BlockHitResult sent(BlockHitResult hit) {
        BlockPos on = hit.getBlockPos();
        Vec3 at = hit.getLocation();
        Vec3 there = new Vec3(on.getX() + (double) (float) (at.x - on.getX()), on.getY() + (double) (float) (at.y - on.getY()),
                on.getZ() + (double) (float) (at.z - on.getZ()));
        return new BlockHitResult(there, hit.getDirection(), on, hit.isInside());
    }

    private static boolean gives(LocalPlayer player, Vec3 eye, AABB body, Wish wish, BlockState there, BlockHitResult hit) {
        float[] angles = Walker.angles(eye, hit.getLocation());
        BlockState next = simulate(player, wish.stack, hit, wish.pos, angles[0], angles[1], body);
        return next != null && Blueprint.leadsTo(there, next, wish.state, wish.loose);
    }
}
