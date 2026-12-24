package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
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
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import pathwalker.core.Cell;
import pathwalker.core.Pos;

/**
 * Breaks blocks of one kind, picks up what they drop and may walk to a waypoint afterwards. Goes on until a number of
 * them is broken or, when it knows what they drop, until the player carries that number of items.
 */
final class MiningJob implements Job {
    private static final int SETTLE_TICKS = 10;
    private static final int MAX_WASTED_TRIPS = 8;
    private static final int MAX_MISSES = 20;
    /** Getting back into place against a stream takes longer. */
    private static final int MAX_WET_MISSES = 100;
    /** How soon after a block is broken its drops are there to be seen. */
    private static final int APPEAR_TICKS = 8;
    /** Ends mining when this many blocks in a row gave nothing that counts. */
    private static final int MAX_BARREN = 100;

    /** From how many places to try a block that turned out to be out of reach. */
    private static final int MAX_TRIES = 3;
    /** Dirt to spare, since the ground is lower where some was taken. */
    private static final int SPARE_DIRT = 2;
    /** How many connected blocks to look at from one that was broken. More are found as it goes on. */
    private static final int GROUP = 64;
    /** The highest a log can be above the feet to be in reach from right below. */
    private static final int LOG_REACH = 5;
    /** How much dirt to get at most to climb up a tree, and how far from the player. */
    private static final int MAX_CLIMB = 16;
    private static final int MAX_CLIMBS = 5;
    private static final int DIRT_RANGE = 12;
    /** Logs from the top of a tree fall this far at most. */
    private static final int MAX_TREE = 30;

    private enum Trip { NONE, BLOCKS, DROP, HOME }

    private final Walker walker;
    private final Config config;
    private final String name;
    private final Set<Block> blocks;
    private final int amount;
    /** The items to count, or null to count the blocks that are broken. */
    private final Set<Item> items;
    private final Target home;
    private final Predicate<Pos> usable;
    private final Consumer<String> then;
    private final Target.Block target;

    private final Set<BlockPos> rejected = new HashSet<>();
    /** What is left of the vein or tree that was begun, which comes before any other. */
    private final Set<BlockPos> group = new HashSet<>();
    /** Where the player stood when a block turned out to be out of reach after all, and how often that was so. */
    private final Map<BlockPos, BlockPos> missedFrom = new HashMap<>();
    private final Map<BlockPos, Integer> missed = new HashMap<>();
    /** Those that there was no way to when they were part of the group. */
    private final Set<BlockPos> abandoned = new HashSet<>();
    private final Waypoints waypoints;
    /** Getting dirt to climb on, or null. */
    private MiningJob climbing;
    /** How often dirt was fetched for this tree. */
    private int climbs;
    /** The lowest place where something of the group was broken, and whether there was no way to the rest of it. */
    private int base = Integer.MAX_VALUE;
    private boolean stuck;
    /** Knows where blocks were broken since the last time all drops were picked up. */
    private final Pickup pickup;
    private final Torches torches = new Torches();
    private Trip trip = Trip.NONE;
    private BlockPos digging;
    private int digTicks;
    private int digLimit;
    /** Whether the player has been in water while breaking this block, where that takes five times as long. */
    private boolean wet;
    private int misses;
    private int waiting;
    private int settling;
    private boolean leftBehind;
    private int wastedTrips;
    private int mined;
    private int carried;
    private int barren;
    private int most;
    /** Why mining ended before the amount was reached, or null. */
    private String ended;
    private boolean announced;
    private boolean oneTree;
    private boolean homeFailed;
    /** Whether a block was left because the player can't hold their breath for that long. */
    private boolean tooDeep;

    /**
     * @param items which items to carry this many of in the end, or null to break this many blocks
     * @param home  where to go afterwards, or null to stay
     */
    MiningJob(Walker walker, Config config, Waypoints waypoints, String name, Set<Block> blocks, Set<Item> items,
              int amount, Target home) {
        this(walker, config, waypoints, name, blocks, items, p -> true, amount, home, null);
    }

    /**
     * Mining as a part of another job.
     *
     * @param usable which positions may be mined
     * @param then   called at the end, with the reason if it ended early or else null
     */
    MiningJob(Walker walker, Config config, Waypoints waypoints, String name, Set<Block> blocks, Predicate<Pos> usable,
              int amount, Consumer<String> then) {
        this(walker, config, waypoints, name, blocks, null, usable, amount, null, then);
    }

    /** Mining as a part of another job until the player carries this many of the items. */
    MiningJob(Walker walker, Config config, Waypoints waypoints, String name, Set<Block> blocks, Set<Item> items,
              Predicate<Pos> usable, int amount, Consumer<String> then) {
        this(walker, config, waypoints, name, blocks, items, usable, amount, null, then);
    }

    private MiningJob(Walker walker, Config config, Waypoints waypoints, String name, Set<Block> blocks,
                      Set<Item> items, Predicate<Pos> usable, int amount, Target home, Consumer<String> then) {
        this.walker = walker;
        this.waypoints = waypoints;
        boolean trees = blocks.stream().anyMatch(b -> b.defaultBlockState().is(BlockTags.LOGS));
        this.pickup = new Pickup(walker, Pickup.RADIUS, trees ? MAX_TREE : 0);
        this.config = config;
        this.name = name;
        this.blocks = blocks;
        this.amount = amount;
        this.items = items;
        this.home = home;
        this.usable = usable;
        this.then = then;
        this.target = new Target.Block(name, this::wanted, p -> isOutside(waypoints, p) && usable.test(p), config.maxRange);
    }

    /** Has the job end after each tree, since another kind may be closer by then. */
    MiningJob oneTree() {
        oneTree = true;
        return this;
    }

    static boolean isOutside(Waypoints waypoints, Pos p) {
        return waypoints.protecting(Minecraft.getInstance()).stream().noneMatch(w -> w.protects(p.x(), p.z()));
    }

    private boolean wanted(BlockState state) {
        return blocks.contains(state.getBlock());
    }

    @Override
    public void failed(String reason) {
        if (climbing != null) {
            climbing.failed(reason);
            return;
        }
        switch (trip) {
            case BLOCKS -> {
                if (group.isEmpty()) {
                    ended = reason;
                } else if (!stuck) {
                    // With enough to climb on from the ground there may be one.
                    stuck = true;
                } else {
                    PathwalkerClient.LOGGER.info("No way to {} more {}: {}", group.size(), name, reason);
                    abandoned.addAll(group);
                    group.clear();
                }
            }
            case DROP -> pickup.failed();
            case HOME -> {
                homeFailed = true;
                ended = reason;
            }
            case NONE -> { }
        }
        trip = Trip.NONE;
    }

    @Override
    public int reserved(Item item) {
        if (climbing != null && climbing.reserved(item) > 0) {
            return Integer.MAX_VALUE;
        }
        boolean mine = items != null ? items.contains(item)
                : item instanceof BlockItem i && blocks.contains(i.getBlock()) || blocks.stream().anyMatch(b -> Drops.of(b) == item);
        return mine ? Integer.MAX_VALUE : 0;
    }

    @Override
    public void close() {
        if (climbing != null) {
            climbing.close();
        }
        target.close();
    }

    /** How many of these items the player carries. */
    static int carried(LocalPlayer player, Set<Item> items) {
        return items.stream().mapToInt(player.getInventory()::countItem).sum();
    }

    private int progress() {
        return items == null ? mined : carried;
    }

    private boolean isEnough() {
        return progress() >= amount;
    }

    /** What has been done so far, such as "Mined 3 stone" or "You have 3 Cobblestone". */
    private String result() {
        return (items == null ? "Mined " : "You have ") + progress() + (isEnough() ? " " : " of " + amount + " ") + name;
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (climbing != null) {
            climbing.work(client, player);
            return;
        }
        carried = items == null ? 0 : carried(player, items);
        if (homeFailed) {
            walker.stop(client, result() + ", but I didn't get back. " + ended);
            return;
        }
        Trip last = trip;
        trip = Trip.NONE;
        if (last == Trip.HOME) {
            walker.done(client, result() + " and returned to " + home.name() + ".");
            return;
        }
        if (last == Trip.DROP) {
            waiting = Pickup.DROP_TICKS;
        }
        if (digging != null) {
            dig(client, player);
            return;
        }
        if (isSettling(player)) {
            walker.stay(client, player);
            return;
        }
        boolean isFull = !isEnough() && pickup.isFull(player);
        if (isFull && ended == null) {
            ended = "Your inventory is full.";
        }
        int expected = items == null ? mined : carried + pickup.count(player, items);
        if (items != null && expected + 1 == amount && waiting > Pickup.DROP_TICKS - APPEAR_TICKS) {
            // What just broke may have given the last one.
            waiting--;
            walker.stay(client, player);
            return;
        }
        if (config.torches && expected < amount && ended == null
                && torches.work(client, player, walker.look(player), this::wanted)) {
            return;
        }
        if (expected < amount && ended == null) {
            BlockPos next = nextInReach(player);
            if (next != null) {
                begin(client, player, next);
                return;
            }
            if (last == Trip.BLOCKS) {
                giveUpOnTouched(player);
            }
            if (finishGroup(client, player)) {
                return;
            }
        }
        walker.stay(client, player);
        if (waiting > 0) {
            waiting--;
            return;
        }
        if (pickup.travel(client, player)) {
            trip = Trip.DROP;
            return;
        }
        leftBehind |= pickup.isFull(player);
        pickup.clear();
        if (!isEnough() && ended == null && finishGroup(client, player)) {
            return;
        }
        if (oneTree && mined > 0 && !isEnough() && ended == null) {
            then.accept(null);
            return;
        }
        if (!isEnough() && ended == null) {
            target.prefer(List.of());
            trip = Trip.BLOCKS;
            walker.travel(client, target);
        } else {
            end(client);
        }
    }

    private void end(Minecraft client) {
        if (then != null) {
            then.accept(isEnough() ? null : ended);
            return;
        }
        String result = result() + (isEnough() ? "." : ". " + ended);
        if (leftBehind) {
            result += " Some drops didn't fit and are still on the ground.";
        }
        if (home == null) {
            if (isEnough()) {
                walker.done(client, result);
            } else {
                walker.stop(client, result);
            }
            return;
        }
        if (!announced) {
            announced = true;
            Walker.say(client, result + " Returning to " + home.name() + ".",
                    isEnough() ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
        }
        trip = Trip.HOME;
        walker.travel(client, home);
    }

    // Finishing what was begun

    /** Adds what is connected to a block that was just broken, also across corners. */
    private void extendGroup(LocalPlayer player, BlockPos from) {
        Deque<BlockPos> queue = new ArrayDeque<>(List.of(from));
        Set<BlockPos> seen = new HashSet<>(queue);
        while (!queue.isEmpty() && seen.size() <= GROUP) {
            BlockPos p = queue.poll();
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                if (!seen.contains(q) && isOpen(player, q)) {
                    BlockPos next = q.immutable();
                    seen.add(next);
                    queue.add(next);
                    group.add(next);
                }
            }
        }
    }

    private boolean isOpen(LocalPlayer player, BlockPos p) {
        return wanted(player.level().getBlockState(p)) && !rejected.contains(p) && !abandoned.contains(p)
                && target.isUsable(new Pos(p.getX(), p.getY(), p.getZ()));
    }

    /** Goes on with the vein or tree that was begun. False when there is nothing left of it, or it has to wait. */
    private boolean finishGroup(Minecraft client, LocalPlayer player) {
        group.removeIf(p -> !isOpen(player, p));
        if (group.isEmpty()) {
            climbs = 0;
            base = Integer.MAX_VALUE;
            stuck = false;
            return false;
        }
        boolean tree = isTree(player);
        if (!tree && !pickup.isEmpty()) {
            // In a long vein the drops would be left far behind. Under a tree they lie together.
            return false;
        }
        if (tree && getDirt(client, player)) {
            return true;
        }
        if (stuck && !tree) {
            abandoned.addAll(group);
            group.clear();
            return false;
        }
        target.prefer(group.stream().map(p -> new Pos(p.getX(), p.getY(), p.getZ())).toList());
        trip = Trip.BLOCKS;
        walker.travel(client, target);
        return true;
    }

    private boolean isTree(LocalPlayer player) {
        return group.stream().anyMatch(p -> player.level().getBlockState(p).is(BlockTags.LOGS));
    }

    /** Fetches dirt from close by when the top of the tree is out of reach and there is nothing to climb on. */
    private boolean getDirt(Minecraft client, LocalPlayer player) {
        int top = group.stream().mapToInt(BlockPos::getY).max().orElseThrow();
        int missing = Math.min(MAX_CLIMB, top - LOG_REACH - (stuck ? Math.min(base, player.getBlockY()) : player.getBlockY()) + (stuck ? SPARE_DIRT : 0)) - Scaffold.count(player, config, this::reserved);
        if (missing <= 0 || climbs >= MAX_CLIMBS || !config.placing || !config.breaking || player.getAbilities().instabuild
                || config.placeableBlocks.stream().noneMatch(n -> BlockMatcher.matcher(n).test(Blocks.DIRT.defaultBlockState()))) {
            return false;
        }
        missing += SPARE_DIRT;
        climbs++;
        BlockPos from = player.blockPosition();
        walker.stay(client, player);
        climbing = new MiningJob(walker, config, waypoints, "dirt to climb on", Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.PODZOL),
                Set.of(Items.DIRT), p -> isSpareDirt(player, from, p), player.getInventory().countItem(Items.DIRT) + missing, problem -> {
            climbing.close();
            climbing = null;
        });
        return true;
    }

    /** Dirt near the player that is open to the sky side and that no log stands on. */
    private static boolean isSpareDirt(LocalPlayer player, BlockPos from, Pos p) {
        if (Math.abs(p.x() - from.getX()) > DIRT_RANGE || Math.abs(p.z() - from.getZ()) > DIRT_RANGE
                || Math.abs(p.y() - from.getY()) > LOG_REACH) {
            return false;
        }
        BlockState above = player.level().getBlockState(new BlockPos(p.x(), p.y() + 1, p.z()));
        return above.isAir() || above.canBeReplaced() && above.getFluidState().isEmpty();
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
        wet = false;
        double ticks = Tools.breakTicks(player, state, state.getDestroySpeed(player.level(), pos));
        digLimit = (int) Math.min(100 + 6 * ticks, 100_000);
        dig(client, player);
    }

    private void dig(Minecraft client, LocalPlayer player) {
        if (!wanted(player.level().getBlockState(digging))) {
            walker.stay(client, player);
            settling = SETTLE_TICKS;
            pickup.add(digging);
            group.remove(digging);
            base = Math.min(base, digging.getY());
            stuck = false;
            extendGroup(player, digging);
            digging = null;
            mined++;
            int now = items == null ? mined : carried + pickup.count(player, items);
            barren = now > most ? 0 : barren + 1;
            most = Math.max(most, now);
            if (barren > MAX_BARREN) {
                ended = "What I break doesn't give any.";
            }
            wastedTrips = 0;
            target.progressed();
            waiting = Pickup.DROP_TICKS;
            client.gui.hud.setOverlayMessage(Component.literal((items == null ? "Mined " : "") + now + " of " + amount + " " + name), false);
            return;
        }
        // Not only now, because a floating player bobs up and down.
        wet |= player.isInWater();
        misses = walker.dig(client, player, digging, items == null ? Tools.Want.DROPS : Tools.Want.COMMON_DROPS) ? 0 : misses + 1;
        boolean outOfReach = misses > (player.isInWater() ? MAX_WET_MISSES : MAX_MISSES);
        if (outOfReach || ++digTicks > (wet ? 5 * digLimit : digLimit) || !allowed(player, digging)) {
            PathwalkerClient.LOGGER.info("Leaving {} at {} after {} ticks from {}", name, digging, digTicks, player.position());
            // It may work from another place.
            missedFrom.put(digging, player.blockPosition());
            if (!outOfReach || missed.merge(digging, 1, Integer::sum) >= MAX_TRIES) {
                reject(digging);
            }
            digging = null;
            walker.stay(client, player);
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
        BlockPos last = pickup.last();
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
            if (wanted(player.level().getBlockState(p)) && !rejected.contains(p) && !feet.equals(missedFrom.get(p))) {
                options.add(p.immutable());
            }
        }
        if (isTree(player)) {
            // The next tree has to wait.
            options.removeIf(p -> !group.contains(p) && player.level().getBlockState(p).is(BlockTags.LOGS));
        }
        options.sort(Comparator.comparing((BlockPos p) -> isUnderfoot(player, p))
                .thenComparing(p -> -p.getY()).thenComparing(p -> p.distSqr(feet)));
        for (BlockPos p : options) {
            if (walker.canAim(player, p) && allowed(player, p)) {
                if (walker.hasBreathFor(player, p)) {
                    return p;
                }
                tooDeep = true;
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
        if (target.avoid(feet)) {
            return;
        }
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 2, 1))) {
            if (wanted(player.level().getBlockState(p))) {
                PathwalkerClient.LOGGER.info("Can't break {} at {} from {}", name, p, player.position());
                reject(p.immutable());
            }
        }
        for (Pos p : target.touched(feet)) {
            BlockPos above = new BlockPos(p.x(), p.y(), p.z());
            if (wanted(player.level().getBlockState(above))) {
                reject(above);
            }
        }
        if (++wastedTrips > MAX_WASTED_TRIPS) {
            ended = tooDeep ? "The others I found are under water, and you can't hold your breath long enough to break them."
                    : "I can't safely break the others I found.";
        }
    }
}
