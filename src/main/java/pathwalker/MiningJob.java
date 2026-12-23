package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import pathwalker.core.Cell;
import pathwalker.core.Pos;

/** Breaks a number of blocks of one kind, picks up what they drop and may walk to a waypoint afterwards. */
final class MiningJob implements Job {
    /** Dropped items can be picked up after half a second. */
    private static final int DROP_TICKS = 14;
    private static final int DROP_RADIUS = 6;
    private static final int SETTLE_TICKS = 10;
    private static final int MAX_WASTED_TRIPS = 8;
    private static final int MAX_MISSES = 20;

    private enum Trip { NONE, BLOCKS, DROP, HOME }

    private final Walker walker;
    private final Config config;
    private final String name;
    private final Set<Block> blocks;
    private final int amount;
    private final Target home;
    private final Predicate<Pos> usable;
    private final Consumer<String> then;
    private final Target.Block target;

    private final Set<BlockPos> rejected = new HashSet<>();
    /** Where blocks were broken since the last time all drops were picked up. */
    private final List<BlockPos> broken = new ArrayList<>();
    private final Map<Integer, Integer> dropTrips = new HashMap<>();
    private Trip trip = Trip.NONE;
    private ItemEntity drop;
    private BlockPos digging;
    private int digTicks;
    private int digLimit;
    private int misses;
    private int waiting;
    private int settling;
    private boolean leftBehind;
    private int wastedTrips;
    private int mined;
    /** Why mining ended before the amount was reached, or null. */
    private String ended;
    private boolean announced;
    private boolean homeFailed;

    /** @param home where to go afterwards, or null to stay */
    MiningJob(Walker walker, Config config, Waypoints waypoints, String name, Set<Block> blocks, int amount, Target home) {
        this(walker, config, waypoints, name, blocks, p -> true, amount, home, null);
    }

    /**
     * Mining as a part of another job.
     *
     * @param usable which positions may be mined
     * @param then   called at the end, with the reason if it ended early or else null
     */
    MiningJob(Walker walker, Config config, Waypoints waypoints, String name, Set<Block> blocks, Predicate<Pos> usable,
              int amount, Consumer<String> then) {
        this(walker, config, waypoints, name, blocks, usable, amount, null, then);
    }

    private MiningJob(Walker walker, Config config, Waypoints waypoints, String name, Set<Block> blocks,
                      Predicate<Pos> usable, int amount, Target home, Consumer<String> then) {
        this.walker = walker;
        this.config = config;
        this.name = name;
        this.blocks = blocks;
        this.amount = amount;
        this.home = home;
        this.usable = usable;
        this.then = then;
        this.target = new Target.Block(name, this::wanted, p -> isOutside(waypoints, p) && usable.test(p), config.maxRange);
    }

    private static boolean isOutside(Waypoints waypoints, Pos p) {
        return waypoints.protecting(Minecraft.getInstance()).stream().noneMatch(w -> w.protects(p.x(), p.z()));
    }

    private boolean wanted(BlockState state) {
        return blocks.contains(state.getBlock());
    }

    @Override
    public void failed(String reason) {
        switch (trip) {
            case BLOCKS -> ended = reason;
            case DROP -> dropTrips.put(drop.getId(), 2);
            case HOME -> {
                homeFailed = true;
                ended = reason;
            }
            case NONE -> { }
        }
        trip = Trip.NONE;
    }

    @Override
    public void close() {
        target.close();
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (homeFailed) {
            walker.stop(client, "Mined " + mined + " " + name + ", but I didn't get back. " + ended);
            return;
        }
        Trip last = trip;
        trip = Trip.NONE;
        if (last == Trip.HOME) {
            walker.done(client, "Mined " + mined + " " + name + " and returned to " + home.name() + ".");
            return;
        }
        if (last == Trip.DROP) {
            waiting = DROP_TICKS;
        }
        if (digging != null) {
            dig(client, player);
            return;
        }
        if (isSettling(player)) {
            walker.rest(client);
            return;
        }
        if (mined < amount && ended == null && !broken.isEmpty() && !drops(player, false).isEmpty()) {
            ended = "Your inventory is full.";
        }
        if (mined < amount && ended == null) {
            BlockPos next = nextInReach(player);
            if (next != null) {
                begin(client, player, next);
                return;
            }
            if (last == Trip.BLOCKS) {
                giveUpOnTouched(player);
            }
        }
        walker.rest(client);
        if (waiting > 0) {
            waiting--;
            return;
        }
        if (!broken.isEmpty() && collect(client, player)) {
            return;
        }
        leftBehind |= !broken.isEmpty() && !drops(player, false).isEmpty();
        broken.clear();
        if (mined < amount && ended == null) {
            trip = Trip.BLOCKS;
            walker.travel(client, target);
        } else {
            end(client);
        }
    }

    private void end(Minecraft client) {
        if (then != null) {
            then.accept(mined >= amount ? null : ended);
            return;
        }
        String result = mined >= amount ? "Mined " + mined + " " + name + "."
                : "Mined " + mined + " of " + amount + " " + name + ". " + ended;
        if (leftBehind) {
            result += " Some drops didn't fit and are still on the ground.";
        }
        if (home == null) {
            if (mined >= amount) {
                walker.done(client, result);
            } else {
                walker.stop(client, result);
            }
            return;
        }
        if (!announced) {
            announced = true;
            Walker.say(client, result + " Returning to " + home.name() + ".",
                    mined >= amount ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
        }
        trip = Trip.HOME;
        walker.travel(client, home);
    }

    // Digging

    private void begin(Minecraft client, LocalPlayer player, BlockPos pos) {
        BlockState state = player.level().getBlockState(pos);
        if (!Tools.canHarvest(player, state)) {
            ended = "You have no tool left that gets drops from it.";
            return;
        }
        digging = pos;
        digTicks = 0;
        misses = 0;
        double ticks = Tools.breakTicks(player, state, state.getDestroySpeed(player.level(), pos));
        digLimit = (int) Math.min(100 + 6 * ticks, 100_000);
        dig(client, player);
    }

    private void dig(Minecraft client, LocalPlayer player) {
        if (!wanted(player.level().getBlockState(digging))) {
            walker.rest(client);
            settling = SETTLE_TICKS;
            broken.add(digging);
            digging = null;
            mined++;
            wastedTrips = 0;
            target.progressed();
            waiting = DROP_TICKS;
            client.gui.hud.setOverlayMessage(Component.literal("Mined " + mined + " of " + amount + " " + name), false);
            return;
        }
        misses = walker.dig(client, player, digging) ? 0 : misses + 1;
        if (misses > MAX_MISSES || ++digTicks > digLimit || !allowed(player, digging)) {
            reject(digging);
            digging = null;
            walker.rest(client);
        }
    }

    /**
     * True while sand or gravel may be coming down where a block was just broken. A block that falls away would
     * otherwise look as if it had been mined.
     */
    private boolean isSettling(LocalPlayer player) {
        if (settling == 0) {
            return false;
        }
        BlockPos last = broken.get(broken.size() - 1);
        AABB column = new AABB(last).expandTowards(0, 12, 0).expandTowards(0, -2, 0);
        if (!player.level().getEntitiesOfClass(FallingBlockEntity.class, column).isEmpty()) {
            return true;
        }
        settling--;
        return player.level().getBlockState(last).isAir()
                && player.level().getBlockState(last.above()).getBlock() instanceof Fallable;
    }

    private void reject(BlockPos pos) {
        rejected.add(pos);
        target.reject(new Pos(pos.getX(), pos.getY(), pos.getZ()));
    }

    /** The best block to break without moving: not the one underfoot if possible, and from the top down. */
    private BlockPos nextInReach(LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        int reach = (int) Math.ceil(player.blockInteractionRange());
        List<BlockPos> options = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-reach, -reach, -reach), feet.offset(reach, reach + 2, reach))) {
            if (wanted(player.level().getBlockState(p)) && !rejected.contains(p)) {
                options.add(p.immutable());
            }
        }
        options.sort(Comparator.comparing((BlockPos p) -> isUnderfoot(player, p))
                .thenComparing(p -> -p.getY()).thenComparing(p -> p.distSqr(feet)));
        for (BlockPos p : options) {
            if (walker.canAim(player, p) && allowed(player, p)) {
                return p;
            }
        }
        return null;
    }

    private static boolean isUnderfoot(LocalPlayer player, BlockPos p) {
        AABB body = player.getBoundingBox();
        return p.getY() < player.getY() && body.maxX > p.getX() && body.minX < p.getX() + 1
                && body.maxZ > p.getZ() && body.minZ < p.getZ() + 1;
    }

    /** False when breaking this block is forbidden, lets lava out, or drops the player or sand on the player. */
    private boolean allowed(LocalPlayer player, BlockPos p) {
        WorldView view = walker.look(player);
        if (!config.breaking || view.isProtected(player.level().getBlockState(p), p)
                || !usable.test(new Pos(p.getX(), p.getY(), p.getZ()))) {
            return false;
        }
        for (Direction d : Direction.values()) {
            BlockPos beside = p.relative(d);
            Cell cell = view.now(beside.getX(), beside.getY(), beside.getZ());
            if (cell.danger() && cell.passable()) {
                return false;
            }
        }
        if (isUnderfoot(player, p)) {
            return hasFloor(view, p);
        }
        boolean overhead = p.getY() > player.getY() && p.getX() == player.getBlockX() && p.getZ() == player.getBlockZ();
        return !overhead || !view.now(p.getX(), p.getY() + 1, p.getZ()).falling();
    }

    private boolean hasFloor(WorldView view, BlockPos p) {
        for (int depth = 1; depth <= config.maxFall; depth++) {
            Cell cell = view.now(p.getX(), p.getY() - depth, p.getZ());
            if (cell.danger() || !cell.loaded()) {
                return false;
            }
            if (!cell.passable() || cell.water()) {
                return true;
            }
        }
        return false;
    }

    /** The player is where the path led, but nothing here can be broken safely. */
    private void giveUpOnTouched(LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 2, 1))) {
            if (wanted(player.level().getBlockState(p))) {
                reject(p.immutable());
            }
        }
        if (++wastedTrips > MAX_WASTED_TRIPS) {
            ended = "I can't safely break the others I found.";
        }
    }

    // Picking up

    /** Sets off to the nearest dropped item. False when there is none left to pick up. */
    private boolean collect(Minecraft client, LocalPlayer player) {
        drop = drops(player, true).stream().filter(item -> dropTrips.getOrDefault(item.getId(), 0) < 2)
                .min(Comparator.comparingDouble(item -> item.distanceToSqr(player))).orElse(null);
        if (drop == null) {
            return false;
        }
        int tries = dropTrips.merge(drop.getId(), 1, Integer::sum);
        trip = Trip.DROP;
        walker.travel(client, new Target.Drop(drop, tries > 1));
        return true;
    }

    /** Items lying around the broken blocks that do, or do not, fit in the inventory. */
    private Set<ItemEntity> drops(LocalPlayer player, boolean fitting) {
        Inventory inventory = player.getInventory();
        Set<ItemEntity> items = new HashSet<>();
        for (BlockPos p : broken) {
            items.addAll(player.level().getEntitiesOfClass(ItemEntity.class, new AABB(p).inflate(DROP_RADIUS),
                    item -> item.isAlive() && fitting == (inventory.getFreeSlot() >= 0
                            || inventory.getSlotWithRemainingSpace(item.getItem()) >= 0)));
        }
        return items;
    }
}
