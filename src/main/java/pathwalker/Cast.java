package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.Pos;

/**
 * A direction in which to throw a fishing line so that it lands in water.
 *
 * @param good whether treasure can be caught there and the fish bite as fast as they can
 */
record Cast(float yaw, float pitch, boolean good) {
    private static final int DIRECTIONS = 32;
    private static final float[] PITCHES = {10, 0, 20, -10, 30, 45};
    private static final int FLIGHT_TICKS = 60;
    private static final double GRAVITY = 0.03;
    private static final double DRAG = 0.92;
    /** How far around the player to look for places to stand, and how far up and down where there is a roof. */
    private static final int RANGE = 64;
    private static final int NEAR = 8;
    private static final int NEAR_HEIGHT = 3;
    /** Water no further from the shore than this, and no further down, is worth trying. */
    private static final int[] REACH = {3, 5, 7};
    private static final int DEPTH = 5;
    private static final int MAX_TRIED = 150;
    private static final int ENOUGH = 6;
    /** When a place was no good, the next one is at least this far away. */
    static final double APART = 16;

    /** A part of the shore not to fish at. */
    record Avoid(BlockPos middle, double range) {
        boolean covers(BlockPos place) {
            return middle.closerThan(place, range);
        }
    }


    /** The best way to cast from a place, or null when there is no water within reach. */
    static Cast from(LocalPlayer player, Vec3 feet) {
        Cast best = null;
        for (float pitch : PITCHES) {
            for (int i = 0; i < DIRECTIONS; i++) {
                float yaw = i * 360F / DIRECTIONS - 180;
                BlockPos landing = land(player, feet.add(0, player.getEyeHeight(Pose.STANDING), 0), yaw, pitch);
                if (landing == null) {
                    continue;
                }
                boolean good = player.level().canSeeSky(landing.above()) && isOpen(player, landing);
                if (good) {
                    return new Cast(yaw, pitch, true);
                }
                best = best == null ? new Cast(yaw, pitch, false) : best;
            }
        }
        return best;
    }

    /** The block of still water in which the bobber comes down, moving the way the game moves it, or null. */
    private static BlockPos land(LocalPlayer player, Vec3 eye, float yaw, float pitch) {
        double turn = Math.toRadians(yaw);
        Vec3 ahead = new Vec3(-Math.sin(turn), 0, Math.cos(turn));
        Vec3 way = ahead.add(0, -Math.tan(Math.toRadians(pitch)), 0);
        Vec3 speed = way.scale(0.6 / way.length() + 0.5);
        Vec3 at = eye.add(ahead.scale(0.3));
        for (int i = 0; i < FLIGHT_TICKS; i++) {
            BlockPos block = BlockPos.containing(at);
            BlockState state = player.level().getBlockState(block);
            if (state.getFluidState().is(FluidTags.WATER)) {
                return state.getFluidState().isSource() && player.level().getBlockState(block.above()).isAir() ? block : null;
            }
            speed = speed.add(0, -GRAVITY, 0);
            Vec3 next = at.add(speed);
            if (player.level().clip(new ClipContext(at, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).getType()
                    != HitResult.Type.MISS) {
                return null;
            }
            at = next;
            speed = speed.scale(DRAG);
        }
        return null;
    }

    /** Whether the game counts this as open water: five by five blocks, two deep, with nothing in or above it. */
    private static boolean isOpen(LocalPlayer player, BlockPos at) {
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-2, -1, -2), at.offset(2, 2, 2))) {
            BlockState state = player.level().getBlockState(p);
            boolean fits = p.getY() > at.getY() ? state.isAir() || state.is(Blocks.LILY_PAD)
                    : state.getFluidState().is(FluidTags.WATER) && state.getFluidState().isSource()
                    && state.getCollisionShape(player.level(), p).isEmpty();
            if (!fits) {
                return false;
            }
        }
        return true;
    }

    /** Places to fish from. */
    record Spots(List<Pos> places, boolean good) { }

    /**
     * The nearest places at the water, those from which anything can be caught if there are any.
     *
     * @param avoid places that were no good
     */
    static Spots around(LocalPlayer player, WorldView view, List<Avoid> avoid) {
        BlockPos from = player.blockPosition();
        List<BlockPos> places = new ArrayList<>();
        for (int x = from.getX() - RANGE; x <= from.getX() + RANGE; x++) {
            for (int z = from.getZ() - RANGE; z <= from.getZ() + RANGE; z++) {
                int y = view.surface(x, z);
                if (y > ((ClientLevel) player.level()).getMinY()) {
                    places.add(new BlockPos(x, y, z));
                }
            }
        }
        for (BlockPos p : BlockPos.betweenClosed(from.offset(-NEAR, -NEAR_HEIGHT, -NEAR), from.offset(NEAR, NEAR_HEIGHT, NEAR))) {
            if (p.getY() < view.surface(p.getX(), p.getZ())) {
                places.add(p.immutable());
            }
        }
        places.removeIf(p -> !isShore(view, p) || avoid.stream().anyMatch(a -> a.covers(p)));
        places.sort(Comparator.comparingDouble(p -> p.distSqr(from)));
        List<Pos> good = new ArrayList<>(), fair = new ArrayList<>();
        for (BlockPos p : places.subList(0, Math.min(places.size(), MAX_TRIED))) {
            Cast cast = from(player, Vec3.atBottomCenterOf(p));
            if (cast != null) {
                (cast.good ? good : fair).add(new Pos(p.getX(), p.getY(), p.getZ()));
            }
            if (good.size() >= ENOUGH) {
                break;
            }
        }
        return good.isEmpty() ? new Spots(fair.subList(0, Math.min(fair.size(), ENOUGH)), false) : new Spots(good, true);
    }

    /** Whether the player can stand here and there is water close by. */
    private static boolean isShore(WorldView view, BlockPos p) {
        Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
        if (floor.top() <= 0 || floor.danger() || !isFree(view.now(p.getX(), p.getY(), p.getZ()))
                || !isFree(view.now(p.getX(), p.getY() + 1, p.getZ()))) {
            return false;
        }
        for (int i = 0; i < 8; i++) {
            for (int reach : REACH) {
                int x = p.getX() + Math.round(reach * Mth.cos(i * Mth.PI / 4)), z = p.getZ() + Math.round(reach * Mth.sin(i * Mth.PI / 4));
                for (int down = 1; down <= DEPTH; down++) {
                    Cell cell = view.now(x, p.getY() - down, z);
                    if (cell.water()) {
                        return true;
                    }
                    if (!cell.passable()) {
                        break;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isFree(Cell cell) {
        return cell.passable() && !cell.danger() && !cell.water();
    }
}
