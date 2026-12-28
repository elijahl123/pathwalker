package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import pathwalker.core.Batches;
import pathwalker.core.Cell;
import pathwalker.core.Goal;
import pathwalker.core.Pos;
import pathwalker.core.Search;

/**
 * Breaks blocks of one kind, picks up what they drop and may walk to a waypoint afterwards. Goes on until a number of
 * them is broken or, when it knows what they drop, until the player carries that number of items.
 */
final class MiningJob implements Job {
    /** Why it ends when the last tool that will do is worn out. */
    static final String NO_TOOL = "You have no tool left that gets drops from it.";

    private static final int SETTLE_TICKS = 10;
    private static final int MAX_WASTED_TRIPS = 8;
    private static final int MAX_MISSES = 20;
    private static final int MAX_AIRBORNE = 40;
    /** Getting back into place against a stream takes longer. */
    private static final int MAX_WET_MISSES = 100;
    /** A block that isn't broken by the time the player runs out of air this often is left. */
    private static final int MAX_GASPS = 2;
    /** How soon after a block is broken its drops are there to be seen. */
    private static final int APPEAR_TICKS = 8;
    /** With fewer stacks than this of what is mined, the rest of what was picked up goes into the shulker box as well. */
    private static final int WORTH_STOWING = 4;
    /** Ends mining when this many blocks in a row gave nothing that counts. */
    private static final int MAX_BARREN = 100;

    /** From how many places to try a block that turned out to be out of reach. */
    private static final int MAX_TRIES = 3;
    /** How many of the closest blocks to choose a batch from. */
    private static final int CANDIDATES = 512;
    /** Dirt to spare, since the ground is lower where some was taken. */
    private static final int SPARE_DIRT = 2;
    /** How many connected blocks to look at from one that was broken. More are found as it goes on. */
    private static final int GROUP = 64;
    /** The same for a tree, all of which has to be known to get enough dirt for its top. */
    private static final int TREE_GROUP = 400;
    /** The highest a log can be above the feet to be in reach from right below. */
    private static final int LOG_REACH = 5;
    /** How much dirt to get at most to climb up a tree, and how far from the player. */
    private static final int MAX_CLIMB = 32;
    private static final int MAX_CLIMBS = 5;
    private static final int DIRT_RANGE = 12;
    /** How far to go for it when there is none that close. */
    private static final int FAR_DIRT_RANGE = 40;
    /** How many trees to climb with nothing of them in reach, and how far away they may be. */
    private static final int MAX_OUT_OF_REACH = 4;
    private static final int TREE_RANGE = 32;
    /** Logs from the top of a tree fall this far at most. */
    private static final int MAX_TREE = 30;
    /** Drops that are held up by leaves higher than this above the ground stay there. Only giant trees reach that far. */
    private static final int CROWN = 10;

    /** From this age on, an item that the player is next to should be picked up, and how long to wait for it at least. */
    private static final int READY_TICKS = 15;
    private static final int GRAB_TICKS = 6;
    /** How long to put off a pause for the drop of a log, and how close it has to be. */
    private static final int LINGER_TICKS = 40;
    private static final double NEARBY = 3;
    /** Drops further away than this are not left for later. */
    private static final double LEFT_BEHIND = 8;
    /** The rest of a tree is worth a longer search than that of a batch, which others can take the place of. */
    private static final int TREE_NODES = 20_000;
    private static final int BATCH_NODES = 6_000;
    /** Getting out of the water is worth it when breaking a block from there saves this many ticks. */
    private static final int WADE_TICKS = 40;
    private static final int MAX_WADES = 3;
    /** How many batches in different places to compare, and how far to look for a way to each. */
    private static final int OPTIONS = 3;
    private static final int SCOUT_NODES = 20_000;
    private static final long SCOUT_NANOS = 8_000_000;
    /** How much longer the way to something on dry land may take, in ticks for each block, than to something under water. */
    private static final double SUNKEN = 400;
    /** How the reason begins when there is no room for more. */
    static final String FULL = "Your inventory is full";
    private static final String NO_LAND = "The ones I found are below the sea or a lake, and I see no dry land to dig from. Go ashore first.";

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
    /** What to break next, and nothing else until that is done. A whole tree, or a batch of blocks that are close together. */
    private final List<BlockPos> queue = new ArrayList<>();
    /** Batches in different places to choose from, the best in a straight line first. Empty once that is done. */
    private final List<Batches.Batch> options = new ArrayList<>();
    /** Finds out how long the way to the first of them takes, or null. */
    private SearchTask scout;
    /** The best one so far, and the time that it takes for each block. */
    private Batches.Batch best;
    private double least;
    /** The best one on dry land that the search didn't get to, and about how long it takes for each block. */
    private Batches.Batch guessed;
    private double guess = Double.POSITIVE_INFINITY;
    /** Where there is land, or null when the player is below the ground, and whether the player is out on the water. */
    private Shores shores;
    private boolean swimming;
    /** Whether nothing of the queue has been broken yet, so that it may be far away. */
    private boolean fresh;
    /** Whether there was nothing to line up the last time. */
    private boolean looked;
    private final boolean trees;
    /** Whether these are blocks such as stone, any of which will do. There is no batch then, only what is in reach. */
    private boolean plenty;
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
    private int dirtRange = DIRT_RANGE;
    /** Logs that belong to other trees which touch the one that was begun. */
    private final Set<BlockPos> others = new HashSet<>();
    /** The lowest place where something of the group was broken, and whether there was no way to the rest of it. */
    private int base = Integer.MAX_VALUE;
    private boolean stuck;
    /** Whether a tree was begun and isn't finished yet. */
    private boolean felling;
    /** How many trees there was no way to at first. */
    private int outOfReach;
    /** Knows where blocks were broken since the last time all drops were picked up. */
    private final Pickup pickup;
    private final Torches torches = new Torches();
    private Trip trip = Trip.NONE;
    /** The current trip to drops, or to drops and blocks. */
    private Target.Gather gather;
    /** Whether drops and blocks can be headed for at the same time, which there was no way to if not. */
    private boolean mixing = true;
    /** The item that the player has come for, until it is picked up, and for how long that has been so. */
    private ItemEntity awaited;
    private int awaiting;
    private int lingering;
    /** The last block that was broken, and until when its drop may turn up. */
    private BlockPos broken;
    private int due;
    /** The last one that was broken to get through. */
    private BlockPos passed;
    /** Which items come from these blocks, or null when that can't be told. */
    private Set<Item> yields;
    private BlockPos digging;
    private int digTicks;
    private int digLimit;
    /** How often the player had gone up for air when this block was begun. */
    private int gasps;
    /** Whether the player has been in water while breaking this block, where that takes five times as long. */
    private boolean wet;
    /** Whether the player has been hanging on a vine or a ladder meanwhile, where it takes just as long. */
    private boolean hung;
    /** How often the player got out of the water to break something of this batch from there. */
    private int waded;
    private int misses;
    /** For how long the player has been in the air instead of beginning with the next log. */
    private int airborne;
    private int settling;
    private boolean leftBehind;
    private int wastedTrips;
    private int mined;
    private int needed;
    private int carried;
    private int barren;
    private int most;
    /** Why mining ended before the amount was reached, or null. */
    private String ended;
    /** Uses the shulker boxes that the player carries. */
    private final Depot depot;
    private Map<Item, Integer> atStart;
    private int packedAtStart;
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
        this.depot = new Depot(walker, config);
        this.trees = blocks.stream().anyMatch(b -> b.defaultBlockState().is(BlockTags.LOGS));
        this.pickup = new Pickup(walker, Pickup.RADIUS, trees ? MAX_TREE : 0, this::isYield);
        this.config = config;
        this.name = name;
        this.blocks = blocks;
        this.amount = amount;
        this.items = items;
        this.home = home;
        this.usable = usable;
        this.then = then;
        this.target = new Target.Block(name, this::wanted, p -> isOutside(waypoints, p) && usable.test(p), config.maxRange);
        // Without counting items there is no telling how many were broken on the way.
        this.plenty = items != null && blocks.stream().allMatch(Plenty::is);
        target.breakOnTheWay(plenty);
        if (trees) {
            target.breakFromAbove();
            target.spare(state -> state.is(BlockTags.LOGS));
        }
    }

    /** Whether this is what is mined here, and not something that lies there for another reason. */
    private boolean isYield(Item item) {
        if (items != null) {
            return items.contains(item);
        }
        if (yields == null) {
            yields = new HashSet<>();
            for (Block block : blocks) {
                Item drop = Drops.of(block);
                if (drop == null) {
                    // It takes luck, so anything may come from it.
                    yields.clear();
                    break;
                }
                yields.add(drop);
                yields.add(block.asItem());
            }
        }
        return yields.isEmpty() || yields.contains(item);
    }

    // Shulker boxes

    /** Puts what was mined into a shulker box when the inventory is full. False when there is none with room. */
    private boolean stow(Minecraft client, LocalPlayer player) {
        if (then != null) {
            // Whoever asked for this knows better what to do.
            return false;
        }
        IntPredicate found = slot -> {
            ItemStack stack = player.getInventory().getItem(slot);
            return !stack.isEmpty() && isYield(stack.getItem());
        };
        IntPredicate more = slot -> {
            ItemStack stack = player.getInventory().getItem(slot);
            // What came along on the way fills the inventory as well. Not what the player had before, or may need.
            return found.test(slot) || CraftingJob.isPlain(stack) && !stack.isDamageableItem() && !stack.has(DataComponents.FOOD) && !(stack.getItem() instanceof BucketItem)
                    && stack.getItem() != Items.TORCH && CraftingJob.carried(player).get(stack.getItem()) - stack.getCount() >= atStart.getOrDefault(stack.getItem(), 0);
        };
        boolean few = IntStream.range(0, player.getInventory().getNonEquipmentItems().size()).filter(found).count() < WORTH_STOWING;
        IntPredicate slots = few ? more : found;
        if (!depot.canStow(player, slots)) {
            return false;
        }
        Status.step(client, "Packing what I mined into a shulker box");
        depot.stow(slots);
        return true;
    }

    /** How many of the items this job has put into boxes. */
    private int stowed() {
        return items == null ? 0 : Math.max(0, items.stream().mapToInt(i -> depot.packed().getOrDefault(i, 0)).sum() - packedAtStart);
    }

    /** Has the job end when there is nothing left to mine in sight, instead of looking for it far away. */
    MiningJob stayClose() {
        target.stayClose();
        return this;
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
        if (depot.isBusy()) {
            depot.failed();
            return;
        }
        if (climbing != null) {
            climbing.failed(reason);
            return;
        }
        switch (trip) {
            case BLOCKS -> {
                if (target.avoidsWater()) {
                    // Then from there after all.
                    target.avoidWater(Set.of());
                } else if (!trees && !queue.isEmpty() && !fresh) {
                    PathwalkerClient.LOGGER.info("No way to {} more {}: {}", queue.size(), name, reason);
                    abandoned.addAll(queue);
                    queue.clear();
                } else if (trees && group.isEmpty() && climbToOne()) {
                    PathwalkerClient.LOGGER.info("No way to {} yet, trying with something to climb on", name);
                } else if (!trees || group.isEmpty()) {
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
            case DROP -> {
                if (gather.isMixed()) {
                    mixing = false;
                } else {
                    pickup.giveUp(gather.left());
                }
            }
            case HOME -> {
                homeFailed = true;
                ended = reason;
            }
            case NONE -> { }
        }
        trip = Trip.NONE;
    }

    @Override
    public void planned(Pos end) {
        if (climbing != null) {
            climbing.planned(end);
            return;
        }
        if (trip == Trip.DROP) {
            gather.planned(end);
        }
        BlockPos head = new BlockPos(end.x(), end.y() + 1, end.z());
        if (plenty || trip != Trip.BLOCKS || !group.isEmpty() || queue.stream().anyMatch(p -> p.closerThan(head, LOG_REACH))) {
            return;
        }
        // The way led to another one than expected, or it wasn't clear yet to which.
        LocalPlayer player = Minecraft.getInstance().player;
        queue.clear();
        BlockPos.betweenClosedStream(head.offset(-1, -2, -1), head.offset(1, LOG_REACH, 1)).map(BlockPos::immutable)
                .filter(p -> isUsable(player, p)).min(Comparator.comparingDouble(p -> p.distSqr(head))).ifPresent(p -> lineUp(player, p));
    }

    @Override
    public List<BlockPos> queue() {
        if (climbing != null) {
            return climbing.queue();
        }
        if (digging == null || queue.isEmpty()) {
            return queue;
        }
        List<BlockPos> all = new ArrayList<>(queue);
        all.remove(digging);
        all.add(0, digging);
        return all;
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
    public boolean isFelling() {
        return trees && (felling || trip == Trip.DROP);
    }

    @Override
    public void digging(BlockPos pos) {
        if (climbing != null) {
            climbing.digging(pos);
        } else if ((plenty || target.breaksOnTheWay()) && !pos.equals(passed) && wanted(Minecraft.getInstance().level.getBlockState(pos))) {
            passed = pos;
            pickup.add(pos);
        }
    }

    @Override
    public Tools.Want want(BlockState state) {
        return climbing != null ? climbing.want(state) : plenty && wanted(state) ? Tools.Want.COMMON_DROPS : Tools.Want.NOTHING;
    }

    @Override
    public String after() {
        return home != null && !announced ? "return to " + home.name() : null;
    }

    @Override
    public String title() {
        return "mining " + name;
    }

    @Override
    public boolean isUsing(Screen screen) {
        return depot.isUsing(screen);
    }

    @Override
    public boolean worksBehindScreen() {
        return !depot.isBusy();
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        if (!depot.pause()) {
            return false;
        }
        if (climbing != null) {
            return climbing.pause(client, player);
        }
        // What falls on top of the blocks the player has climbed on is out of reach from anywhere else.
        if (trees && digging == null && lingering++ < LINGER_TICKS && (player.tickCount < due - APPEAR_TICKS + Pickup.DROP_TICKS
                || drops(player).stream().anyMatch(item -> item.closerThan(player, NEARBY)))) {
            return false;
        }
        lingering = 0;
        return true;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        // The player's ticks begin anew in another dimension.
        due = Math.min(due, player.tickCount + APPEAR_TICKS);
        if (climbing != null) {
            climbing.resume(client, player);
        }
    }

    @Override
    public void close() {
        depot.close();
        if (climbing != null) {
            climbing.close();
        }
        stopScouting();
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
        return (items == null ? "Mined " : "You have ") + progress() + (isEnough() ? " " : " of " + amount + " ") + name
                + (stowed() > 0 ? ", " + stowed() + " of them in shulker boxes" : "");
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (climbing != null) {
            climbing.work(client, player);
            return;
        }
        if (atStart == null) {
            atStart = CraftingJob.carried(player);
            packedAtStart = items == null ? 0 : items.stream().mapToInt(i -> depot.packed().getOrDefault(i, 0)).sum();
        }
        if (depot.isBusy()) {
            walker.stay(client, player);
            if (!depot.work(client, player)) {
                walker.handOver(client, "Stopped because the shulker box was closed.");
            }
            return;
        }
        carried = items == null ? 0 : carried(player, items) + stowed();
        if (homeFailed) {
            walker.stop(client, result() + ", but I didn't get back. " + ended);
            return;
        }
        boolean steady = player.onGround() || player.isInWater() || player.onClimbable() || player.getAbilities().flying;
        if (trees && digging == null && !steady && airborne++ < MAX_AIRBORNE) {
            // What is in reach at the top of a jump is out of it again a moment later.
            walker.stay(client, player);
            return;
        }
        airborne = 0;
        Trip last = trip;
        trip = Trip.NONE;
        looked &= last == Trip.NONE;
        if (last == Trip.HOME) {
            walker.done(client, result() + " and returned to " + home.name() + ".");
            return;
        }
        if (last == Trip.DROP) {
            awaited = gather.headed();
            awaiting = 0;
            if (awaited != null) {
                pickup.tried(awaited);
            } else if (gather.isMixed()) {
                last = Trip.BLOCKS;
            }
        }
        if (digging != null) {
            dig(client, player);
            return;
        }
        if (isSettling(player)) {
            walker.stay(client, player);
            return;
        }
        boolean isFull = pickup.isFull(player) && (!isEnough() || isTreeLeft(player));
        if (isFull && ended == null && stow(client, player)) {
            return;
        }
        if (isFull && !isEnough() && ended == null) {
            ended = FULL + ".";
        }
        int expected = items == null ? mined : carried + pickup.count(player, items);
        // Bits of a tree that stay in the air look bad, so the rest of it is cut as well.
        boolean finishing = isFinishing(player, expected >= amount);
        if (items != null && expected + 1 == amount && isDropDue(player)) {
            // What just broke may have given the last one.
            walker.stay(client, player);
            return;
        }
        if (config.torches && expected < amount && ended == null
                && torches.work(client, player, walker.look(player), this::wanted)) {
            return;
        }
        if (expected < amount && ended == null || finishing) {
            updateQueue(player, Math.max(1, amount - expected));
            BlockPos next = nextInReach(player);
            if (next != null && isBetterAshore(player, next) && goOn(client, player)) {
                return;
            }
            if (next != null) {
                begin(client, player, next);
                return;
            }
            if (last == Trip.BLOCKS) {
                BlockPos before = trees || plenty ? null : inFront(player);
                if (before != null) {
                    begin(client, player, before);
                    return;
                }
                giveUpOnTouched(player);
            }
            if (!trees && (!plenty && isDropDue(player) || isAwaiting())) {
                walker.stay(client, player);
                return;
            }
            if (goOn(client, player)) {
                return;
            }
        }
        if (trees && player.tickCount < due - APPEAR_TICKS + Pickup.DROP_TICKS || isDropDue(player) || isAwaiting()) {
            walker.stay(client, player);
            return;
        }
        if (collect(client, player, false)) {
            return;
        }
        leftBehind |= pickup.isFull(player);
        pickup.clear();
        if (!isEnough() && ended == null && goOn(client, player)) {
            return;
        }
        walker.stay(client, player);
        if (oneTree && mined > 0 && !isEnough() && ended == null) {
            then.accept(null);
            return;
        }
        if (!isEnough() && ended == null) {
            target.prefer(List.of(), 0);
            trip = Trip.BLOCKS;
            walker.travel(client, target);
        } else {
            end(client);
        }
    }

    /**
     * Whether there is more to cut of the tree that was begun although the player has enough, or no room for more. What
     * asked for this in order to go on with something else can make room first, and comes back for the rest.
     */
    private boolean isFinishing(LocalPlayer player, boolean isEnough) {
        boolean isFull = ended != null && ended.startsWith(FULL);
        return (isEnough && ended == null || isFull && (isEnough || then == null)) && isTreeLeft(player);
    }

    private boolean isTreeLeft(LocalPlayer player) {
        if (!trees || !felling || !config.wholeTrees) {
            return false;
        }
        group.removeIf(p -> !isOpen(player, p));
        return !group.isEmpty();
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
            Status.step(client, "Returning to " + home.name());
            if (!isEnough()) {
                Walker.say(client, result + " Returning to " + home.name() + ".", ChatFormatting.YELLOW);
            }
        }
        trip = Trip.HOME;
        walker.travel(client, home);
    }

    // What was dropped

    /** The items to go for. What lies in the crown of a giant tree isn't worth the climb over leaves that are about to go. */
    private List<ItemEntity> drops(LocalPlayer player) {
        List<ItemEntity> open = pickup.open(player);
        return !trees ? open : open.stream().filter(item -> Target.Drop.lying(item).y() - player.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                item.getBlockX(), item.getBlockZ()) <= CROWN).toList();
    }

    /** Whether the drop of the block that was just broken has yet to turn up. */
    private boolean isDropDue(LocalPlayer player) {
        return player.tickCount < due && player.level().getEntitiesOfClass(ItemEntity.class, new AABB(broken).inflate(1),
                item -> item.tickCount <= APPEAR_TICKS && isYield(item.getItem().getItem())).isEmpty();
    }

    /** Whether the player is next to an item that can't be picked up yet. */
    private boolean isAwaiting() {
        if (awaited != null && awaited.isAlive() && (awaited.tickCount < READY_TICKS || awaiting < GRAB_TICKS)) {
            awaiting++;
            return true;
        }
        awaited = null;
        return false;
    }

    /**
     * Sets off to the nearest drop. False when there is none left to pick up.
     *
     * @param mixed whether to go to a block of the queue instead when that is nearer
     */
    private boolean collect(Minecraft client, LocalPlayer player, boolean mixed) {
        List<ItemEntity> open = drops(player);
        if (open.isEmpty()) {
            return false;
        }
        gather = new Target.Gather(open, pickup::isStubborn, state -> trees && state.is(BlockTags.LOGS), mixed ? target : null);
        trip = Trip.DROP;
        walker.travel(client, gather);
        return true;
    }

    // What to mine together

    private boolean isUsable(LocalPlayer player, BlockPos p) {
        return wanted(player.level().getBlockState(p)) && !rejected.contains(p) && target.isUsable(new Pos(p.getX(), p.getY(), p.getZ()));
    }

    /** Takes out what is gone, and lines up the next batch once everything is. */
    private void updateQueue(LocalPlayer player, int needed) {
        this.needed = needed;
        queue.removeIf(p -> !isOpen(player, p));
        group.removeIf(p -> !isOpen(player, p));
        if (plenty) {
            queue.clear();
            inReach(player).stream().filter(p -> isShown(player, p)).limit(size()).forEach(queue::add);
            return;
        }
        if (trees) {
            if (!group.isEmpty()) {
                queue.clear();
                queue.addAll(group);
            }
            return;
        }
        while (queue.size() > Math.max(1, needed)) {
            // Something gave more than one, or its drop had not shown up yet.
            queue.remove(queue.size() - 1);
        }
        if (!queue.isEmpty() || looked) {
            return;
        }
        BlockPos rest = group.stream().min(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition()))).orElse(null);
        if (rest != null) {
            lineUp(player, rest);
            fresh = false;
            return;
        }
        looked = true;
        stopScouting();
        long began = System.nanoTime();
        List<Pos> candidates = open(player, target.dry(player, CANDIDATES, false));
        long scanned = System.nanoTime();
        shores = target.shores(player);
        swimming = shores != null && Shores.isInOpenWater((ClientLevel) player.level(), Walker.feet(player));
        lineUpOptions(player, candidates, OPTIONS);
        Set<Pos> dry = new HashSet<>(candidates);
        Map<Boolean, List<Pos>> others = candidates(player).stream().filter(p -> !dry.contains(p))
                .collect(Collectors.partitioningBy(p -> Target.Block.isSunken(player, p)));
        // One batch of each kind is enough to compare those on dry land with. Below the sea there is nowhere to dig from.
        if (!swimming || shores.any()) {
            lineUpOptions(player, others.get(false), options.isEmpty() ? OPTIONS : 1);
        }
        lineUpOptions(player, others.get(true), options.isEmpty() ? OPTIONS : 1);
        if (options.isEmpty() && !others.get(false).isEmpty()) {
            ended = NO_LAND;
        }
        if (Lag.DEBUG) {
            System.out.println("BENCH TIME batches " + candidates.size() + " blocks, size " + size() + ", scan " + (scanned - began) / 100_000 / 10.0
                    + " ms, choose " + (System.nanoTime() - scanned) / 100_000 / 10.0 + " ms");
        }
        if (!options.isEmpty()) {
            queue.addAll(blocks(options.get(0)));
        }
        fresh = true;
        waded = 0;
        target.avoidWater(Set.of());
    }

    private void lineUpOptions(LocalPlayer player, List<Pos> from, int most) {
        if (!from.isEmpty()) {
            options.addAll(Batches.best(from, Walker.feet(player), size(), p -> burden(player, p), most));
        }
    }

    /** About how long it takes to get to a batch when the search has not found out. */
    private double guess(LocalPlayer player, Batches.Batch batch) {
        return batch.share(shores != null && shores.any() ? shores.ticks(Walker.feet(player), batch.blocks().get(0))
                : batch.away() * Shores.THROUGH_ROCK);
    }

    private static List<BlockPos> blocks(Batches.Batch batch) {
        return batch.blocks().stream().map(p -> new BlockPos(p.x(), p.y(), p.z())).toList();
    }

    private void stopScouting() {
        if (scout != null) {
            scout.cancel();
        }
        scout = null;
        best = null;
        least = Double.POSITIVE_INFINITY;
        guessed = null;
        guess = Double.POSITIVE_INFINITY;
        options.clear();
    }

    /**
     * Finds out which of the batches is the quickest to get to for what it brings, since the nearest one in a straight
     * line may be behind a lake or thick rock. True while that is going on.
     */
    private boolean isScouting(LocalPlayer player) {
        if (options.size() < 2 && scout == null && best == null && guessed == null && !swimming) {
            return false;
        }
        while (!options.isEmpty()) {
            Batches.Batch next = options.get(0);
            boolean under = Target.Block.isSunken(player, next.blocks().get(0));
            double extra = under ? SUNKEN : 0;
            if (swimming && !under) {
                // A search from out on the water would end at the ground of it. The player goes ashore first.
                propose(next, guess(player, next));
                options.remove(0);
                continue;
            }
            // Not even a straight way would make this one better.
            if (next.share() + extra < least) {
                if (scout == null) {
                    scout = walker.scout(player, target, target.touching(player, next.blocks(), Set.of()), SCOUT_NODES);
                }
                if (!scout.work(SCOUT_NANOS)) {
                    return true;
                }
                boolean failed = scout.failed();
                double share = failed ? Double.POSITIVE_INFINITY : next.share(scout.cost()) + extra;
                if (!failed && !under && scout.status() == Search.Status.LIMIT) {
                    propose(next, guess(player, next));
                }
                PathwalkerClient.LOGGER.info("{} {} from {} on would take {} ticks each, {} in a straight line", next.blocks().size(), name,
                        next.blocks().get(0), Math.round(share), Math.round(next.share()));
                scout = null;
                if (share < least) {
                    least = share;
                    best = next;
                }
            }
            options.remove(0);
        }
        if (best == null && guessed == null && swimming) {
            ended = shores.any() ? null : NO_LAND;
        }
        if (guessed != null && guess < least && (best == null || Target.Block.isSunken(player, best.blocks().get(0)))) {
            // Too far away to be sure of the way, but better than going under water.
            best = guessed;
        }
        if (best != null) {
            queue.clear();
            queue.addAll(blocks(best));
        }
        stopScouting();
        return false;
    }

    private void propose(Batches.Batch batch, double share) {
        PathwalkerClient.LOGGER.info("{} {} from {} on may take {} ticks each", batch.blocks().size(), name, batch.blocks().get(0), Math.round(share));
        if (share < guess) {
            guess = share;
            guessed = batch;
        }
    }

    private int size() {
        return Math.min(Math.max(1, config.batch), Math.max(1, needed));
    }

    private List<Pos> candidates(LocalPlayer player) {
        return open(player, target.around(player, CANDIDATES));
    }

    private List<Pos> open(LocalPlayer player, List<Pos> blocks) {
        return blocks.stream().filter(p -> isOpen(player, new BlockPos(p.x(), p.y(), p.z()))).toList();
    }

    /** Lines up this block and what belongs to it. */
    private void lineUp(LocalPlayer player, BlockPos first) {
        abandoned.remove(first);
        queue.clear();
        fresh = true;
        waded = 0;
        target.avoidWater(Set.of());
        if (trees) {
            Set<BlockPos> apart = new Grove(player.level(), this::wanted).others(first);
            queue.add(first);
            connected(player, first).stream().filter(p -> !apart.contains(p)).forEach(queue::add);
            return;
        }
        for (Pos p : Batches.around(new Pos(first.getX(), first.getY(), first.getZ()), candidates(player), size(), p -> burden(player, p))) {
            queue.add(new BlockPos(p.x(), p.y(), p.z()));
        }
    }

    /** Blocks in the open are easier to get at than buried ones, and digging down is the last thing to do. */
    private static double burden(LocalPlayer player, Pos p) {
        BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
        boolean open = Direction.stream().anyMatch(d -> player.level().getBlockState(pos.relative(d)).isAir());
        return (open ? 0 : 0.5) + Math.clamp((player.getBlockY() - p.y()) * 0.1, 0, 0.5);
    }

    // Finishing what was begun

    /** What is connected to a block, also across corners. */
    private Set<BlockPos> connected(LocalPlayer player, BlockPos from) {
        Set<BlockPos> found = new LinkedHashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>(List.of(from));
        Set<BlockPos> seen = new HashSet<>(queue);
        while (!queue.isEmpty() && seen.size() <= (trees ? TREE_GROUP : GROUP)) {
            BlockPos p = queue.poll();
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                if (!seen.contains(q) && isOpen(player, q)) {
                    BlockPos next = q.immutable();
                    seen.add(next);
                    queue.add(next);
                    found.add(next);
                }
            }
        }
        return found;
    }

    private boolean isOpen(LocalPlayer player, BlockPos p) {
        return !abandoned.contains(p) && isUsable(player, p);
    }

    /** What belongs to a vein but is under water has to wait until there is nothing better. */
    private boolean isLeftForLater(LocalPlayer player, BlockPos p) {
        return !trees && Target.Block.isSunken(player, new Pos(p.getX(), p.getY(), p.getZ()));
    }

    /** Goes to what is next in the queue, or the rest of the tree. False when there is nothing left of it, or it has to wait. */
    private boolean goOn(Minecraft client, LocalPlayer player) {
        if (plenty) {
            List<ItemEntity> drops = drops(player);
            if (drops.isEmpty() || !mixing || drops.stream().anyMatch(item -> !item.closerThan(player, LEFT_BEHIND))) {
                return false;
            }
            target.prefer(List.of(), 0);
            return collect(client, player, true);
        }
        if (!trees) {
            if (queue.isEmpty()) {
                return false;
            }
            List<ItemEntity> drops = drops(player);
            if (fresh && !pickup.isEmpty() || !drops.isEmpty() && (!mixing || drops.stream().anyMatch(item -> !item.closerThan(player, LEFT_BEHIND)))) {
                // They would be left far behind.
                return false;
            }
            if (fresh && isScouting(player)) {
                walker.stay(client, player);
                return true;
            }
            if (ended != null) {
                return false;
            }
            target.prefer(queue.stream().map(p -> new Pos(p.getX(), p.getY(), p.getZ())).toList(), fresh ? 0 : BATCH_NODES);
            if (collect(client, player, true)) {
                return true;
            }
            trip = Trip.BLOCKS;
            walker.travel(client, target);
            return true;
        }
        group.removeIf(p -> !isOpen(player, p));
        if (group.isEmpty()) {
            climbs = 0;
            dirtRange = DIRT_RANGE;
            base = Integer.MAX_VALUE;
            stuck = false;
            felling = false;
            others.clear();
            return false;
        }
        if (getDirt(client, player)) {
            return true;
        }
        target.prefer(group.stream().map(p -> new Pos(p.getX(), p.getY(), p.getZ())).toList(), TREE_NODES);
        trip = Trip.BLOCKS;
        walker.travel(client, target);
        return true;
    }

    /** Turns to a tree with all its wood out of reach, for which it takes dirt. False when there is none, or not close by. */
    private boolean climbToOne() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (outOfReach >= MAX_OUT_OF_REACH || !config.placing || !config.breaking) {
            return false;
        }
        Pos log = target.reconsider();
        if (log == null) {
            return false;
        }
        BlockPos first = new BlockPos(log.x(), log.y(), log.z());
        if (!first.closerThan(player.blockPosition(), TREE_RANGE) || !isOpen(player, first)) {
            return false;
        }
        outOfReach++;
        group.add(first);
        group.addAll(connected(player, first));
        stuck = true;
        return true;
    }

    /** Fetches dirt from close by when the top of the tree is out of reach and there is nothing to climb on. */
    private boolean getDirt(Minecraft client, LocalPlayer player) {
        int top = group.stream().mapToInt(BlockPos::getY).max().orElseThrow();
        int missing = Math.min(MAX_CLIMB, top - (stuck ? Goal.Touching.DEPTH : LOG_REACH) - (stuck ? Math.min(base, player.getBlockY()) : player.getBlockY()) + (stuck ? SPARE_DIRT : 0)) - Scaffold.count(player, config, this::reserved);
        if (missing <= 0 || climbs >= MAX_CLIMBS || !config.placing || !config.breaking || player.getAbilities().instabuild
                || config.placeableBlocks.stream().noneMatch(n -> BlockMatcher.matcher(n).test(Blocks.DIRT.defaultBlockState()))) {
            return false;
        }
        missing += SPARE_DIRT;
        climbs++;
        // From up in the tree the ground is further below.
        BlockPos from = player.blockPosition();
        int ground = Math.min(base, from.getY());
        int range = dirtRange, before = player.getInventory().countItem(Items.DIRT);
        walker.stay(client, player);
        climbing = new MiningJob(walker, config, waypoints, "dirt to climb on", Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.PODZOL),
                Set.of(Items.DIRT), p -> isSpareDirt(player, from, ground, range, p), before + missing, problem -> {
            climbing.close();
            climbing = null;
            if (problem != null && player.getInventory().countItem(Items.DIRT) == before) {
                dirtRange = FAR_DIRT_RANGE;
            }
        });
        climbing.plenty = false;
        // Dirt further away doesn't count, so looking for it all over the world would never end.
        climbing.stayClose();
        // The way down may lead through what the player has climbed up on, which is dirt as well.
        climbing.target.breakOnTheWay(true);
        // But not through another tree, bits of which would stay.
        climbing.target.spare(state -> state.is(BlockTags.LOGS));
        return true;
    }

    /** Dirt near the player that is open to the sky side and that no log stands on. */
    private static boolean isSpareDirt(LocalPlayer player, BlockPos from, int ground, int range, Pos p) {
        if (Math.abs(p.x() - from.getX()) > range || Math.abs(p.z() - from.getZ()) > range
                || p.y() < ground - LOG_REACH || p.y() > from.getY() + LOG_REACH) {
            return false;
        }
        BlockState above = player.level().getBlockState(new BlockPos(p.x(), p.y() + 1, p.z()));
        return above.isAir() || above.canBeReplaced() && above.getFluidState().isEmpty();
    }

    // Digging

    private void begin(Minecraft client, LocalPlayer player, BlockPos pos) {
        BlockState state = player.level().getBlockState(pos);
        if (!Tools.canHarvest(player, state)) {
            ended = NO_TOOL;
            return;
        }
        if (group.isEmpty()) {
            // This one begins another tree.
            felling = false;
            others.clear();
        }
        if (!plenty && !queue.contains(pos)) {
            lineUp(player, pos);
        }
        stopScouting();
        awaited = null;
        digging = pos;
        walker.wasDisplaced();
        digTicks = 0;
        gasps = walker.gasps();
        misses = 0;
        wet = false;
        hung = false;
        double ticks = Tools.breakTicks(player, state, state.getDestroySpeed(player.level(), pos));
        digLimit = (int) Math.min(100 + 6 * ticks, 100_000);
        dig(client, player);
    }

    private void dig(Minecraft client, LocalPlayer player) {
        if (!wanted(player.level().getBlockState(digging))) {
            walker.stay(client, player);
            settling = SETTLE_TICKS;
            pickup.add(digging);
            Timber.forget(digging);
            broken = digging;
            due = player.tickCount + APPEAR_TICKS;
            mixing = true;
            group.remove(digging);
            base = Math.min(base, digging.getY());
            stuck = false;
            if (trees && !felling) {
                felling = true;
                // From the ground there may have been no way to its top.
                target.reconsider();
                others.clear();
                others.addAll(new Grove(player.level(), this::wanted).others(digging));
                group.removeAll(others);
            }
            if (!plenty) {
                boolean diving = Walker.isUnderWater(player);
                connected(player, digging).stream().filter(p -> !others.contains(p) && (diving || !isLeftForLater(player, p))).forEach(group::add);
            }
            queue.remove(digging);
            fresh = false;
            looked = false;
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
            Status.progress(client, (items == null ? "Mined " : "") + now + " of " + amount + " " + name
                    + (now < amount && !queue.isEmpty() ? ", " + queue.size() + " lined up"
                    : isFinishing(player, now >= amount) ? ", cutting the last " + group.size() + " of this tree" : ""));
            // Every tick counts, so on to the next one at once.
            work(client, player);
            return;
        }
        // Not only now, because a floating player bobs up and down.
        wet |= player.isInWater();
        hung |= Walker.isHanging(player);
        misses = walker.dig(client, player, digging, items == null ? Tools.Want.DROPS : Tools.Want.COMMON_DROPS) ? 0 : misses + 1;
        // After going away to breathe, set out again at once, or that air is used up by waiting.
        boolean outOfReach = walker.wasDisplaced() && misses > 0 || misses > (wet ? MAX_WET_MISSES : MAX_MISSES);
        if (walker.gasps() - gasps >= MAX_GASPS) {
            PathwalkerClient.LOGGER.info("Leaving {} at {} because it takes too long under water, from {}", name, digging, player.position());
            tooDeep = true;
            reject(digging);
            digging = null;
            walker.stay(client, player);
            return;
        }
        if (outOfReach || ++digTicks > (wet || hung ? 5 * digLimit : digLimit) || !allowed(player, digging)) {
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
        BlockPos last = broken;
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
        List<BlockPos> options = inReach(player);
        if (!plenty && !queue.isEmpty()) {
            // Everything else has to wait.
            options.retainAll(new HashSet<>(queue));
        }
        if (trees) {
            // What is behind leaves may come into sight by itself.
            options.sort(Comparator.comparing(p -> !walker.canUse(player, p)));
        }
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

    /**
     * Whether to look for a dry place to break this from, because breaking anything takes five times as long while the
     * player is afloat. Not from under water, where the way out may be long. Only says so a few times for each batch.
     */
    private boolean isBetterAshore(LocalPlayer player, BlockPos p) {
        BlockState state = player.level().getBlockState(p);
        if (trees || plenty || fresh || swimming || waded >= MAX_WADES || !player.isInWater() || player.onGround() || Walker.isUnderWater(player)
                || Tools.breakTicks(player, state, state.getDestroySpeed(player.level(), p)) * 4 < WADE_TICKS) {
            return false;
        }
        waded++;
        int reach = (int) Math.ceil(player.blockInteractionRange());
        BlockPos feet = player.blockPosition();
        target.avoidWater(BlockPos.betweenClosedStream(feet.offset(-reach, -reach, -reach), feet.offset(reach, reach, reach))
                .filter(w -> player.level().getFluidState(w).is(FluidTags.WATER)).map(w -> new Pos(w.getX(), w.getY(), w.getZ()))
                .collect(Collectors.toSet()));
        return true;
    }

    /** What the queue leaves out of a big vein can be in the way of the rest, and is just as good. */
    private BlockPos inFront(LocalPlayer player) {
        return inReach(player).stream().filter(p -> isOpen(player, p) && !isLeftForLater(player, p) && walker.canAim(player, p)
                && allowed(player, p) && walker.hasBreathFor(player, p)).findFirst().orElse(null);
    }

    /** Those that may be close enough to break, in the order in which to try them. */
    private List<BlockPos> inReach(LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        int reach = (int) Math.ceil(player.blockInteractionRange());
        List<BlockPos> options = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-reach, -reach, -reach), feet.offset(reach, reach + 2, reach))) {
            if (wanted(player.level().getBlockState(p)) && !rejected.contains(p) && !feet.equals(missedFrom.get(p))) {
                options.add(p.immutable());
            }
        }
        Comparator<BlockPos> order = Comparator.comparing(p -> isUnderfoot(player, p));
        // Drops of the nearest ones take the least walking, and those of deeper ones the most.
        order = plenty ? order.thenComparing(p -> p.getY() < feet.getY()) : order.thenComparing(p -> -p.getY());
        options.sort(order.thenComparing(p -> p.distSqr(feet)));
        return options;
    }

    /** Whether at least one side of it is open. */
    private static boolean isShown(LocalPlayer player, BlockPos p) {
        return Direction.stream().anyMatch(d -> !player.level().getBlockState(p.relative(d)).isSolidRender());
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
                PathwalkerClient.LOGGER.info("Can't break {} at {} from {}{}{}{}{}", name, p.immutable(), player.position(),
                        walker.canAim(player, p) ? "" : ", out of sight", allowed(player, p) ? "" : ", not safe",
                        walker.hasBreathFor(player, p) ? "" : ", too long under water", queue.contains(p) || queue.isEmpty() ? "" : ", not its turn");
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
