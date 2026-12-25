package pathwalker;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** Gets the player to a place from which something can be done to a block. */
final class Reach {
    private static final int FAR = 24;
    private static final int CLOSE = 8;
    private static final int RANGE = 5;
    private static final int MAX_TRIPS = 5;
    private static final int MAX_CENTERING = 20;
    private static final double CENTERED = 0.06;

    /** Whether it can be done from somewhere. */
    interface Check {
        /**
         * @param eye  where the player's eyes would be
         * @param body the space that the player would take up
         * @param now  whether the player is there now, rather than only planning to be
         */
        boolean from(Vec3 eye, AABB body, boolean now);
    }

    enum Result { BUSY, THERE, FAILED }

    private final Walker walker;
    private final Set<BlockPos> badStands = new HashSet<>();
    private BlockPos current;
    private boolean travelled;
    private boolean unreachable;
    private int trips;
    private int centering;

    Reach(Walker walker) {
        this.walker = walker;
    }

    /** The last journey didn't get there. */
    void failed() {
        unreachable = true;
    }

    /** This can't be done from here after all, so find another place. */
    void reject(LocalPlayer player) {
        Pos feet = Walker.feet(player);
        badStands.add(new BlockPos(feet.x(), feet.y(), feet.z()));
        travelled = false;
    }

    static boolean isLoaded(Minecraft client, BlockPos pos) {
        return client.level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    /** To be called every tick until the player is there. */
    Result go(Minecraft client, LocalPlayer player, BlockPos pos, Check check) {
        if (!pos.equals(current)) {
            current = pos;
            badStands.clear();
            travelled = false;
            unreachable = false;
            trips = 0;
        }
        if (unreachable) {
            return Result.FAILED;
        }
        if (!isLoaded(client, pos) || !pos.closerThan(player.blockPosition(), FAR)) {
            if (++trips > MAX_TRIPS) {
                return Result.FAILED;
            }
            walker.travel(client, new Target.Place(pos.toShortString(), new Goal.Near(new Pos(pos.getX(), pos.getY(), pos.getZ()), CLOSE)));
            return Result.BUSY;
        }
        Pos feet = Walker.feet(player);
        BlockPos stand = new BlockPos(feet.x(), feet.y(), feet.z());
        if (!badStands.contains(stand) && check.from(player.getEyePosition(), player.getBoundingBox(), true)) {
            return Result.THERE;
        }
        if (travelled) {
            // The place was judged from the middle of the block.
            if (Walker.flatDistance(player, feet) > CENTERED && ++centering < MAX_CENTERING) {
                Walker.steer(client.options, player, feet.x() + 0.5, feet.z() + 0.5);
                return Result.BUSY;
            }
            badStands.add(stand);
        }
        List<Pos> stands = stands(player, pos, check);
        if (stands.isEmpty() || ++trips > MAX_TRIPS) {
            return Result.FAILED;
        }
        travelled = true;
        centering = 0;
        walker.travel(client, new Target.Spot("a place to do it from", new Goal.AnyOf(stands)));
        return Result.BUSY;
    }

    private List<Pos> stands(LocalPlayer player, BlockPos middle, Check check) {
        WorldView view = walker.look(player);
        List<Pos> stands = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(middle.offset(-RANGE, -RANGE - 1, -RANGE), middle.offset(RANGE, RANGE, RANGE))) {
            Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
            if (badStands.contains(p) || floor.passable() || floor.top() <= 0 || floor.danger() || !isOpen(view, p) || !isOpen(view, p.above())) {
                continue;
            }
            Vec3 feet = new Vec3(p.getX() + 0.5, p.getY() - 1 + floor.top(), p.getZ() + 0.5);
            if (check.from(feet.add(0, player.getEyeHeight(), 0), player.getBoundingBox().move(feet.subtract(player.position())), false)) {
                stands.add(new Pos(p.getX(), p.getY(), p.getZ()));
            }
        }
        return stands;
    }

    private static boolean isOpen(WorldView view, BlockPos p) {
        Cell cell = view.now(p.getX(), p.getY(), p.getZ());
        return cell.passable() && !cell.danger() && !cell.water();
    }
}
