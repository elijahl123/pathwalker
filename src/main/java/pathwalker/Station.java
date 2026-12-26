package pathwalker;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** Gets the player to a crafting table or furnace and opens it. Can place one that the player carries. */
final class Station {
    /** One further away than this is not worth the walk. */
    private static final int RANGE = 64;
    private static final int OPEN_TICKS = 30;
    private static final int PLACE_TICKS = 20;
    /** Lets the server's answer arrive before the next click. */
    private static final int PAUSE_TICKS = 2;
    private static final int MAX_TROUBLE = 5;
    private static final int MAX_OPEN_TRIES = 4;
    private static final int OPEN_RANGE = 24;
    /** Further away from the one to use than this, the player first has to get there. */
    private static final int HOME_RANGE = 24;
    private static final int MAX_TRIPS = 3;

    enum Result {
        /** On the way to one, or opening it. */
        BUSY,
        /** There is none to get to and none may be placed. */
        NONE,
        NO_ROOM
    }

    private final Walker walker;
    private final Block block;
    private final Class<? extends AbstractContainerMenu> menu;
    private final Predicate<Pos> usable;
    private final Set<BlockPos> home;
    private final Target.Block target;
    private final Set<BlockPos> bad = new HashSet<>();
    private final Set<BlockPos> badSpots = new HashSet<>();
    private final Set<BlockPos> tried = new HashSet<>();
    private BlockPos opening;
    private BlockPos placing;
    private BlockPos placed;
    private BlockPos last;
    private int timer;
    private int pause;
    private int trouble;
    private int trips;
    private boolean travelling;
    private boolean none;
    private boolean open;

    /** @param usable which ones may be used */
    Station(Walker walker, Block block, String name, Class<? extends AbstractContainerMenu> menu, Predicate<Pos> usable) {
        this(walker, block, name, menu, usable, Set.of());
    }

    /** @param home the only ones that may be used, however far away they are, or none for any that are near */
    Station(Walker walker, Block block, String name, Class<? extends AbstractContainerMenu> menu, Predicate<Pos> usable,
            Set<BlockPos> home) {
        this.home = home;
        this.walker = walker;
        this.block = block;
        this.menu = menu;
        this.usable = home.isEmpty() ? usable : p -> home.contains(new BlockPos(p.x(), p.y(), p.z()));
        this.target = new Target.Block(name, state -> state.is(block), this.usable, RANGE);
    }

    boolean isOpen() {
        return open;
    }

    /** Whether it is open or about to be. */
    boolean isInUse() {
        return open || opening != null;
    }

    /** The one that was placed for this, or null. */
    BlockPos placed() {
        return placed;
    }

    /** True when it was open but something closed it. */
    boolean wasClosed(LocalPlayer player) {
        if (open && !menu.isInstance(player.containerMenu)) {
            open = false;
            return true;
        }
        return false;
    }

    void failed() {
        travelling = false;
        none = true;
    }

    /** Closes it for a while. False while one is just being opened or placed. */
    boolean pause() {
        if (opening != null || placing != null) {
            return false;
        }
        close();
        travelling = false;
        trips = 0;
        return true;
    }

    void close() {
        target.close();
        LocalPlayer player = Minecraft.getInstance().player;
        if (open && player != null && menu.isInstance(player.containerMenu)) {
            player.closeContainer();
        }
        open = false;
    }

    /** Never uses this one. */
    void avoid(BlockPos pos) {
        bad.add(pos);
        target.reject(new Pos(pos.getX(), pos.getY(), pos.getZ()));
    }

    /** Closes this one and never uses it again. */
    void reject(LocalPlayer player, BlockPos pos) {
        bad.add(pos);
        target.reject(new Pos(pos.getX(), pos.getY(), pos.getZ()));
        player.closeContainer();
        open = false;
    }

    /** Waits for one to open or to appear. False when there is nothing to wait for. */
    boolean isBusy(LocalPlayer player) {
        if (pause > 0) {
            pause--;
            return true;
        }
        if (opening != null) {
            if (menu.isInstance(player.containerMenu)) {
                last = opening;
                opening = null;
                open = true;
                pause = PAUSE_TICKS;
            } else if (--timer <= 0) {
                bad.add(opening);
                target.reject(new Pos(opening.getX(), opening.getY(), opening.getZ()));
                opening = null;
            }
            return true;
        }
        if (placing != null) {
            if (player.level().getBlockState(placing).is(block)) {
                placed = placing;
                placing = null;
            } else if (--timer <= 0) {
                badSpots.add(placing);
                placing = null;
            }
            return true;
        }
        return false;
    }

    /** The one that was opened last. */
    BlockPos last() {
        return last;
    }

    /** @param mayPlace whether to place one that the player carries when no other can be reached */
    Result approach(Minecraft client, LocalPlayer player, boolean mayPlace) {
        BlockPos near = inReach(player);
        if (near != null) {
            travelling = false;
            opening = near;
            timer = OPEN_TICKS;
            walker.use(client, player, near);
            return Result.BUSY;
        }
        if (travelling) {
            // Next to one that can't be used from here.
            travelling = false;
            giveUpOnTouched(player);
        }
        BlockPos far = none ? null : home.stream().filter(p -> !bad.contains(p)).min(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition())))
                .filter(p -> !p.closerThan(player.blockPosition(), HOME_RANGE)).orElse(null);
        if (far != null && ++trips <= MAX_TRIPS) {
            walker.travel(client, new Target.Place(target.name(), new Goal.Near(new Pos(far.getX(), far.getY(), far.getZ()), HOME_RANGE / 2)));
            return Result.BUSY;
        }
        if (!none) {
            travelling = true;
            walker.travel(client, target);
            return Result.BUSY;
        }
        return mayPlace && home.isEmpty() ? place(client, player) : Result.NONE;
    }

    /** Whether there is one in the loaded chunks that is close enough to go to. */
    static boolean isNear(LocalPlayer player, Block block, Predicate<Pos> usable) {
        BlockPos from = player.blockPosition();
        boolean[] found = {false};
        int chunks = RANGE / 16;
        for (int dx = -chunks; dx <= chunks && !found[0]; dx++) {
            for (int dz = -chunks; dz <= chunks && !found[0]; dz++) {
                LevelChunk chunk = ((ClientLevel) player.level()).getChunkSource().getChunkNow(
                        (from.getX() >> 4) + dx, (from.getZ() >> 4) + dz);
                if (chunk != null) {
                    BlockScan.scan(chunk, state -> state.is(block), p -> found[0] |= usable.test(p)
                            && from.closerThan(new BlockPos(p.x(), p.y(), p.z()), RANGE));
                }
            }
        }
        return found[0];
    }

    private BlockPos inReach(LocalPlayer player) {
        int reach = (int) Math.ceil(player.blockInteractionRange());
        BlockPos feet = player.blockPosition();
        if (last != null && isUsable(player, last)) {
            return last;
        }
        for (BlockPos p : BlockPos.withinManhattan(feet, 2 * reach)) {
            if (isUsable(player, p)) {
                return p.immutable();
            }
        }
        return null;
    }

    private boolean isUsable(LocalPlayer player, BlockPos p) {
        return player.level().getBlockState(p).is(block) && !bad.contains(p)
                && usable.test(new Pos(p.getX(), p.getY(), p.getZ())) && walker.canUse(player, p);
    }

    private void giveUpOnTouched(LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 2, 1))) {
            if (player.level().getBlockState(p).is(block)) {
                target.reject(new Pos(p.getX(), p.getY(), p.getZ()));
            }
        }
        none |= ++trouble > MAX_TROUBLE;
    }

    private Result place(Minecraft client, LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        for (BlockPos p : BlockPos.withinManhattan(feet, 4)) {
            if (canHold(player, p) && walker.canPlaceOn(player, p.below())) {
                Tools.hold(client, CraftingJob.findInInventory(player, block.asItem()));
                placing = p.immutable();
                timer = PLACE_TICKS;
                walker.placeOn(client, player, placing.below());
                return Result.BUSY;
            }
        }
        BlockPos ground = tried.size() < MAX_OPEN_TRIES ? openGround(player) : null;
        if (ground == null) {
            return Result.NO_ROOM;
        }
        tried.add(ground);
        walker.travel(client, new Target.Place("open ground",
                new Goal.At(new Pos(ground.getX(), ground.getY(), ground.getZ()))));
        return Result.BUSY;
    }

    /** The nearest place to stand with room for the block beside it. There is none in a treetop, for example. */
    private BlockPos openGround(LocalPlayer player) {
        for (BlockPos p : BlockPos.withinManhattan(player.blockPosition(), OPEN_RANGE)) {
            if (tried.contains(p) || !isFree(player, p) || !isFree(player, p.above())
                    || player.level().getBlockState(p.below()).is(BlockTags.LOGS)
                    || !player.level().getBlockState(p.below()).isFaceSturdy(player.level(), p.below(), Direction.UP)) {
                continue;
            }
            for (Direction side : Direction.Plane.HORIZONTAL) {
                if (canHold(player, p.relative(side)) && isFree(player, p.relative(side).above())) {
                    return p.immutable();
                }
            }
        }
        return null;
    }

    private static boolean isFree(LocalPlayer player, BlockPos p) {
        BlockState state = player.level().getBlockState(p);
        return state.canBeReplaced() && state.getFluidState().isEmpty();
    }

    private boolean canHold(LocalPlayer player, BlockPos p) {
        Level level = player.level();
        BlockState state = level.getBlockState(p);
        BlockState support = level.getBlockState(p.below());
        AABB box = new AABB(p);
        return !badSpots.contains(p) && state.canBeReplaced() && state.getFluidState().isEmpty()
                && support.isFaceSturdy(level, p.below(), Direction.UP) && !support.hasBlockEntity()
                && support.getMenuProvider(level, p.below()) == null
                && !box.intersects(player.getBoundingBox()) && level.getEntities(player, box).isEmpty();
    }
}
