package pathwalker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** Finds the chests, barrels and shulker boxes around a waypoint, gets the player to them and opens them. */
final class Chests {
    /** How far above and below the waypoint to look, so that chests in a cave far below a house don't count. */
    static final int HEIGHT = 20;
    private static final int ROW = 9;
    private static final int ROWS = 3;
    private static final int OPEN_TICKS = 40;
    /** Lets the server's answer arrive before the next click. */
    private static final int PAUSE_TICKS = 3;
    private static final int MAX_TRIPS = 4;
    private static final int MAX_CENTERING = 20;
    private static final double CENTERED = 0.06;
    private static final int REACH = 5;
    private static final int CLOSE = 8;
    /** How far the lid of a shulker box goes up. */
    private static final float LID = 0.5F;

    /** A chest, both halves of a large one, a barrel, or a shulker box that was put down. */
    record Chest(List<BlockPos> halves) {
        int size() {
            return halves.size() * ROWS * ROW;
        }

        double distanceTo(LocalPlayer player) {
            return halves.stream().mapToDouble(p -> player.distanceToSqr(Vec3.atCenterOf(p))).min().orElseThrow();
        }

        boolean isThere(Level level) {
            return halves.stream().allMatch(p -> isStorage(level.getBlockState(p)))
                    && at(level, halves.get(0)).halves.size() == halves.size();
        }

        boolean isBarrel(Level level) {
            return Chests.isBarrel(level.getBlockState(halves.get(0)));
        }

        /** Whether it is a shulker box, which doesn't take others of its kind. */
        boolean isBox(Level level) {
            return Boxes.isBox(level.getBlockState(halves.get(0)));
        }

        /** What to call it: "chest", "barrel" or "shulker box". */
        String kind(Level level) {
            return isBox(level) ? "shulker box" : isBarrel(level) ? "barrel" : "chest";
        }
    }

    enum Result {
        /** On the way to it, or opening it. */
        BUSY,
        OPEN,
        /** It can't be reached or opened. */
        FAILED,
        /** It was open, but the player or something else closed it. */
        CLOSED
    }

    private final Walker walker;
    private final Set<BlockPos> badStands = new HashSet<>();
    private Chest current;
    private boolean opening;
    private boolean open;
    private boolean travelled;
    private boolean unreachable;
    private int trips;
    private int centering;
    private int timer;
    private int pause;

    Chests(Walker walker) {
        this.walker = walker;
    }

    /** All chests, barrels and shulker boxes in the protected area of a waypoint, as far as it is loaded, from the top down and row by row. */
    static List<Chest> find(ClientLevel level, LocalPlayer player, Waypoints.Waypoint area) {
        List<Chest> chests = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        int view = Minecraft.getInstance().options.getEffectiveRenderDistance() + 1;
        for (int dx = -view; dx <= view; dx++) {
            for (int dz = -view; dz <= view; dz++) {
                int cx = (player.getBlockX() >> 4) + dx, cz = (player.getBlockZ() >> 4) + dz;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                BlockScan.scan(chunk, Chests::isStorage, p -> {
                    BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
                    if (area.protects(p.x(), p.z()) && Math.abs(p.y() - area.y()) <= HEIGHT && !seen.contains(pos)) {
                        Chest chest = at(level, pos);
                        seen.addAll(chest.halves);
                        chests.add(chest);
                    }
                });
            }
        }
        return chests;
    }

    /** Not trapped chests, because opening one sets something off. */
    static boolean isChest(BlockState state) {
        return state.getBlock() instanceof ChestBlock && !state.is(Blocks.TRAPPED_CHEST);
    }

    static boolean isBarrel(BlockState state) {
        return state.getBlock() instanceof BarrelBlock;
    }

    /** Whether the player may keep things in it that the mod can use: a chest, a barrel or a shulker box. */
    static boolean isStorage(BlockState state) {
        return isChest(state) || isBarrel(state) || Boxes.isBox(state);
    }

    /** How many there are, such as "2 chests and 1 barrel". */
    static String count(Level level, Collection<Chest> all) {
        int barrels = (int) all.stream().filter(chest -> chest.isBarrel(level)).count();
        int boxes = (int) all.stream().filter(chest -> chest.isBox(level)).count(), chests = all.size() - barrels - boxes;
        List<String> parts = new ArrayList<>();
        if (chests > 0 || all.isEmpty()) {
            parts.add(chests + (chests == 1 ? " chest" : " chests"));
        }
        if (barrels > 0) {
            parts.add(barrels + (barrels == 1 ? " barrel" : " barrels"));
        }
        if (boxes > 0) {
            parts.add(boxes + (boxes == 1 ? " shulker box" : " shulker boxes"));
        }
        return parts.size() < 3 ? String.join(" and ", parts) : parts.get(0) + ", " + parts.get(1) + " and " + parts.get(2);
    }

    /** Whether something on top keeps it shut, or where the lid of a shulker box goes. A barrel opens all the same. */
    private static boolean isBlocked(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (Boxes.isBox(state)) {
            // The game asks the same before it opens one.
            return !level.noCollision(Shulker.getProgressDeltaAabb(1, state.getValue(ShulkerBoxBlock.FACING), 0, LID, Vec3.atBottomCenterOf(pos)).deflate(1e-6));
        }
        return isChest(state) && ChestBlock.isChestBlockedAt(level, pos);
    }

    /** The other half of a large chest, or the block itself. */
    private static BlockPos otherHalf(BlockPos pos, BlockState state) {
        return !isChest(state) || state.getValue(ChestBlock.TYPE) == ChestType.SINGLE ? pos : ChestBlock.getConnectedBlockPos(pos, state);
    }

    /** Whether the other half of a large chest can be seen from here too. */
    static boolean isWhole(Level level, BlockPos pos) {
        BlockPos other = otherHalf(pos, level.getBlockState(pos));
        return level.getChunkSource().getChunkNow(other.getX() >> 4, other.getZ() >> 4) != null;
    }

    /** The chest that this block is a part of, or the barrel. */
    static Chest at(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        BlockPos other = otherHalf(pos, state);
        BlockState beside = level.getBlockState(other);
        if (other.equals(pos) || !beside.is(state.getBlock())
                || beside.getValue(ChestBlock.TYPE) != state.getValue(ChestBlock.TYPE).getOpposite()) {
            return new Chest(List.of(pos));
        }
        return new Chest(pos.compareTo(other) < 0 ? List.of(pos, other) : List.of(other, pos));
    }

    boolean isUsing(Screen screen) {
        return (open || opening) && (screen instanceof ContainerScreen || screen instanceof ShulkerBoxScreen);
    }

    /** The menu of the chest that is open, or null. */
    AbstractContainerMenu menu(LocalPlayer player) {
        return open && isMenu(player.containerMenu) ? player.containerMenu : null;
    }

    /** Whether it is the menu of a chest, a barrel or a shulker box. */
    static boolean isMenu(AbstractContainerMenu menu) {
        return menu instanceof ChestMenu || menu instanceof ShulkerBoxMenu;
    }

    void failed() {
        unreachable = true;
    }

    /** Closes it for a while. False while one is just being opened. */
    boolean pause() {
        if (opening) {
            return false;
        }
        close();
        return true;
    }

    void close() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (open && player != null && isMenu(player.containerMenu)) {
            player.closeContainer();
        }
        open = false;
        opening = false;
        current = null;
    }

    /** Gets a chest open. To be called every tick until that has worked or failed. */
    Result visit(Minecraft client, LocalPlayer player, Chest chest) {
        if (!chest.equals(current)) {
            close();
            current = chest;
            travelled = false;
            unreachable = false;
            trips = 0;
            badStands.clear();
            pause = PAUSE_TICKS;
        }
        if (open && !isMenu(player.containerMenu)) {
            close();
            return Result.CLOSED;
        }
        if (pause > 0) {
            pause--;
            return Result.BUSY;
        }
        if (open) {
            return Result.OPEN;
        }
        if (opening) {
            return waitForMenu(player, chest);
        }
        BlockPos first = chest.halves.get(0);
        if (!unreachable && client.level.getChunkSource().getChunkNow(first.getX() >> 4, first.getZ() >> 4) == null) {
            // Too far away to see whether it is still there.
            if (++trips > MAX_TRIPS) {
                return fail();
            }
            walker.travel(client, new Target.Place("a chest or barrel", new Goal.Near(new Pos(first.getX(), first.getY(), first.getZ()), CLOSE)));
            return Result.BUSY;
        }
        if (unreachable || !chest.isThere(player.level())
                || chest.halves.stream().anyMatch(p -> isBlocked(player.level(), p))) {
            return fail();
        }
        for (BlockPos half : chest.halves) {
            if (walker.canUse(player, half)) {
                opening = true;
                timer = OPEN_TICKS;
                walker.use(client, player, half);
                return Result.BUSY;
            }
        }
        return approach(client, player, chest);
    }

    private Result fail() {
        close();
        return Result.FAILED;
    }

    private Result waitForMenu(LocalPlayer player, Chest chest) {
        // It has a number from the moment that the server has sent what is inside. Until then it looks empty.
        if (isMenu(player.containerMenu) && player.containerMenu.getStateId() != 0) {
            opening = false;
            open = true;
            pause = PAUSE_TICKS;
            // Some servers show a menu of their own instead of what is in the chest.
            return ChestJob.size(player.containerMenu) == chest.size() ? Result.BUSY : fail();
        }
        return --timer > 0 ? Result.BUSY : fail();
    }

    private Result approach(Minecraft client, LocalPlayer player, Chest chest) {
        Pos feet = Walker.feet(player);
        if (travelled) {
            // The place was judged from the middle of the block.
            if (Walker.flatDistance(player, feet) > CENTERED && ++centering < MAX_CENTERING) {
                Walker.steer(client.options, player, feet.x() + 0.5, feet.z() + 0.5);
                return Result.BUSY;
            }
            badStands.add(new BlockPos(feet.x(), feet.y(), feet.z()));
        }
        List<Pos> stands = stands(player, chest);
        if (stands.isEmpty() || ++trips > MAX_TRIPS) {
            return fail();
        }
        travelled = true;
        centering = 0;
        walker.travel(client, new Target.Spot("a " + chest.kind(player.level()), new Goal.AnyOf(stands)));
        return Result.BUSY;
    }

    /** The places from which the chest can be opened, the nearest to it first. */
    private List<Pos> stands(LocalPlayer player, Chest chest) {
        WorldView view = walker.look(player);
        BlockPos middle = chest.halves.get(0);
        List<Pos> stands = new ArrayList<>();
        for (BlockPos p : BlockPos.withinManhattan(middle, 2 * REACH)) {
            Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
            if (p.getX() - middle.getX() > REACH || middle.getX() - p.getX() > REACH
                    || p.getZ() - middle.getZ() > REACH || middle.getZ() - p.getZ() > REACH
                    || badStands.contains(p) || floor.passable() || floor.top() <= 0 || floor.danger()
                    || !isOpen(view, p) || !isOpen(view, p.above())) {
                continue;
            }
            Vec3 eye = new Vec3(p.getX() + 0.5, p.getY() - 1 + floor.top() + player.getEyeHeight(), p.getZ() + 0.5);
            if (chest.halves.stream().anyMatch(half -> walker.canUse(player, eye, half))) {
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
