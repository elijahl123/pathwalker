package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/**
 * Builds a schematic. First gets the materials, and puts what doesn't fit in the inventory into chests next to the site.
 * Then builds from the bottom up, on blocks that are taken away again at the end. What is left to do is always read from
 * the world, so that a building can be finished later.
 */
final class SchematicJob implements Job, Zone {
    /** How far around the building the player may put up blocks to stand on. */
    private static final int MARGIN = 6;
    private static final int DEPTH = 3;
    /** Closer than this to the building it is in sight. */
    private static final int NEAR = 24;
    private static final int STORAGE_SLOTS = 36;
    /** Slots to keep free for what is picked up along the way. */
    private static final int SPARE_SLOTS = 3;
    private static final int MAX_CHESTS = 8;
    private static final int MAX_BATCH = 4 * 64;
    private static final int MAX_FAILURES = 3;
    private static final int PLACE_TICKS = 4;
    private static final int AIM_TICKS = 2;
    private static final int SNEAK_TICKS = 4;
    private static final int REFRESH_TICKS = 100;
    private static final int SIGN_TICKS = 40;
    private static final int MAX_TRIES = 5;
    private static final double CENTERED = 0.06;
    private static final int MAX_CENTERING = 20;
    /** Trips in a row that led to nothing. */
    private static final int MAX_TROUBLE = 40;
    private static final int STUCK = 4;
    private static final int MAX_IDLE = 100;
    private static final int MAX_DESCENTS = 6;
    private static final int MAX_CLEANUP = 80;
    private static final int MAX_REMOVALS = 3;
    private static final int MAX_REPAIRS = 3;
    /** How far from a block leaves are cleared when it can't be placed. */
    private static final int LEAVES = 2;
    /** How near an open spot has to be to take away a block to stand on through it. */
    private static final int OPENING = 3;
    private static final int REACH = 6;
    /** How much to look for places to stand at a time. */
    private static final int SCAN_TASKS = 24;
    private static final int SCAN_STANDS = 60;
    private static final int STANDS_PER_TASK = 10;
    private static final long SCAN_NANOS = 8_000_000;
    private static final int MAX_SCAFFOLD = 64;
    private static final int HELPER_SEARCH = 4096;
    private static final int RETRY_AFTER = 12;
    /** Chests may take a moment to show after a long trip. */
    private static final int LOOK_TICKS = 10;
    private static final int SAFE_FALL = 3;
    private static final int NAMES = 12;
    private static final List<Item> SCAFFOLDING = List.of(Items.DIRT, Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.ANDESITE,
            Items.DIORITE, Items.GRANITE, Items.NETHERRACK, Items.BLACKSTONE, Items.END_STONE);

    /** One thing to do: a block to place or, without a state, one to break. */
    private record Task(BlockPos pos, BlockState state, boolean loose, boolean helper) {
        static Task dig(BlockPos pos) {
            return new Task(pos, null, false, false);
        }
    }

    /** Somewhere to stand, with the eyes and body the player would have there. */
    private record Stand(BlockPos feet, Vec3 eye, AABB body) { }

    private record Refusal(BlockPos feet, BlockPos pos) { }

    private enum Stage { DIG, LAYER, LOOSE, COME_DOWN, CLEAN_UP }

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final Recipes recipes;
    private final String file;
    private final String name;
    private final Waypoints.Waypoint waypoint;
    private final String command;
    /** Under what to remember this building. */
    private final String key;
    private final Blueprint blueprint;
    private final Depot depot;
    private final Pickup pickup;
    private boolean picking;

    private Job part;
    private int ticks;
    private boolean onTheWay;
    private boolean looked;
    private int looking;

    // What the world is like
    private final Set<Long> surveyed = new HashSet<>();
    /** What is still to be placed, by height. */
    private final TreeMap<Integer, Set<BlockPos>> missing = new TreeMap<>();
    /** Blocks that are in the place of others, or inside the building where nothing should be. */
    private final Set<BlockPos> wrong = new LinkedHashSet<>();
    private final Set<BlockPos> clear = new HashSet<>();
    private final Map<Item, Integer> need = new LinkedHashMap<>();
    private final Set<BlockPos> turned = new HashSet<>();
    private final Map<BlockPos, Block> scaffold = new LinkedHashMap<>();
    /** How often each block to stand on was taken out of the building before it was closed. */
    private final Map<BlockPos, Integer> uncovered = new HashMap<>();
    private int total;
    private int refreshed = -REFRESH_TICKS;
    private boolean dirty = true;

    // Materials
    private List<Item> toInspect;
    private final Map<Item, String> unavailable = new LinkedHashMap<>();
    private final Map<Item, Integer> failures = new HashMap<>();
    private Map<Item, Integer> atStart = Map.of();
    private Item scaffolding;
    private boolean noScaffolding;
    private boolean noChests;
    private boolean chestsPlanned;
    private int chestsToPlace;
    private final Set<BlockPos> badSpots = new HashSet<>();
    private boolean full;
    private Map<Item, Integer> lastTaken = Map.of();
    private Map<Item, Integer> lastIngredients = Map.of();
    /** Whether the player has just taken what the next thing is made of. */
    private boolean supplied;
    private int closedChests;

    // Building
    private Stage stage = Stage.DIG;
    private int layer = Integer.MIN_VALUE;
    /** Whether to break parts of the building if need be, to get out of a room without a door. They are placed again. */
    private boolean relaxed;
    /** Whether even blocks may be broken for that which can't be picked up again. */
    private boolean desperate;
    private Scan scan;
    private List<Stand> heading = List.of();
    private final Set<BlockPos> badStands = new HashSet<>();
    private final Set<Refusal> refusals = new HashSet<>();
    private final Map<BlockPos, Integer> tries = new HashMap<>();
    /** What could not be done, and at what progress to try it again. */
    private final Map<BlockPos, Integer> later = new HashMap<>();
    private int progress;
    private int progressAtRetry = -1;
    private int progressAtTake = -1;
    private int progressAtRoom = -1;
    private Task lastPlaced;
    private Item used;
    private int signPlaced = -SIGN_TICKS;
    private Task aimed;
    private Task sneaking;
    private BlockPos digging;
    private int digTicks;
    private int digLimit;
    private int trouble;
    /** Trips in a row that didn't get there. */
    private int unreachable;
    /** Ticks in a row without a trip or anything done. */
    private int idle;
    /** Those in the way of the building, although not where it stands. */
    private final Set<BlockPos> leaves = new HashSet<>();
    private int cleanups;
    /** How often each block to stand on was taken away in the end, since the way to one can take another. */
    private final Map<BlockPos, Integer> removals = new HashMap<>();
    /** Whether the way may have led through blocks of the building since the last look at what is missing. */
    private boolean brokeThrough;
    private int repairs;
    private int descents;
    /** Whether to stand only where the player can get down from again. */
    private boolean grounded;
    private int centering;
    private int pause;

    /** @param command what the player can type to go on */
    SchematicJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, String file, Blueprint blueprint,
                 int degrees, String name, Waypoints.Waypoint waypoint, String command) {
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.recipes = recipes;
        this.file = file;
        this.blueprint = blueprint;
        this.key = file + " " + waypoint + " " + degrees;
        this.name = name;
        this.waypoint = waypoint;
        this.command = command;
        this.depot = new Depot(walker);
        this.pickup = new Pickup(walker);
        this.total = blueprint.plan().size();
    }

    /** Why building can't begin, or null when it can. */
    String problem(LocalPlayer player) {
        Level level = player.level();
        if (blueprint.low().getY() <= level.getMinY() || blueprint.high().getY() >= level.getMaxY()) {
            return "It doesn't fit between the bottom and the top of the world there.";
        }
        if (blueprint.plan().isEmpty()) {
            return "There is nothing in " + file + " that can be placed by hand.";
        }
        refresh(player);
        String problem = survey(player);
        return problem != null ? problem : surveyed.size() == chunks().size() && missing.isEmpty() && wrong.isEmpty()
                ? file + " at " + name + " is already finished." : null;
    }

    // The world

    private Set<Long> chunks() {
        Set<Long> chunks = new HashSet<>();
        for (int x = blueprint.low().getX() >> 4; x <= blueprint.high().getX() >> 4; x++) {
            for (int z = blueprint.low().getZ() >> 4; z <= blueprint.high().getZ() >> 4; z++) {
                chunks.add(chunk(x, z));
            }
        }
        return chunks;
    }

    private static long chunk(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    private static boolean isLoaded(Level level, BlockPos p) {
        return level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) != null;
    }

    /** Looks at the parts of the site that have come into sight. Says what is in the way there, or returns null. */
    private String survey(LocalPlayer player) {
        Level level = player.level();
        Set<Long> fresh = chunks();
        fresh.removeAll(surveyed);
        fresh.removeIf(c -> level.getChunkSource().getChunkNow((int) (c >> 32), (int) (long) c) == null);
        if (fresh.isEmpty()) {
            return null;
        }
        if (surveyed.isEmpty()) {
            Builds.Extras extras = Builds.load(Minecraft.getInstance(), key);
            for (BlockPos p : extras.scaffold()) {
                BlockState state = level.getBlockState(p);
                if (Scaffold.isSolid(state.getBlock()) && !blueprint.fills(p)) {
                    scaffold.put(p, state.getBlock());
                }
            }
            extras.chests().stream().filter(p -> level.getBlockState(p).is(Blocks.CHEST))
                    .forEach(p -> depot.add(Chests.at(level, p), false));
        }
        Predicate<BlockState> isProtected = WorldView.protection(config);
        int obstacles = 0;
        String first = null;
        for (long c : fresh) {
            int minX = (int) (c >> 32) << 4, minZ = (int) c << 4;
            BlockPos from = new BlockPos(Math.max(minX, blueprint.low().getX()), blueprint.low().getY(), Math.max(minZ, blueprint.low().getZ()));
            BlockPos to = new BlockPos(Math.min(minX + 15, blueprint.high().getX()), blueprint.high().getY(),
                    Math.min(minZ + 15, blueprint.high().getZ()));
            for (BlockPos p : BlockPos.betweenClosed(from, to)) {
                BlockState state = level.getBlockState(p);
                if (state.isAir()) {
                    continue;
                }
                if (state.getFluidState().is(FluidTags.LAVA)) {
                    return "There is lava in the way at " + p.toShortString() + ".";
                }
                BlockState wanted = blueprint.plan().get(p);
                int[] column = blueprint.column(p);
                boolean inside = column != null && p.getY() >= column[0] && p.getY() <= column[1];
                boolean natural = House.isNatural(level, p, state);
                if (wanted == null ? blueprint.fills(p) || !inside || !state.getFluidState().isEmpty()
                        : Blueprint.status(state, wanted) != Blueprint.Status.WRONG) {
                    continue;
                }
                if (natural && !isProtected.test(state)) {
                    clear.add(p.immutable());
                } else if (wanted != null && !scaffold.containsKey(p)) {
                    obstacles++;
                    first = first != null ? first : state.getBlock().getName().getString() + " at " + p.toShortString();
                }
            }
        }
        if (obstacles > 0) {
            return first + (obstacles > 1 ? " and " + (obstacles - 1) + " more blocks are" : " is")
                    + " in the way. I only clear away natural blocks.";
        }
        surveyed.addAll(fresh);
        dirty = true;
        return null;
    }

    /** Reads from the world what is left to do. What is out of sight stays as it was. */
    private void refresh(LocalPlayer player) {
        Level level = player.level();
        refreshed = ticks;
        dirty = false;
        need.clear();
        wrong.clear();
        blueprint.plan().forEach((pos, wanted) -> {
            BlockState state = isLoaded(level, pos) ? level.getBlockState(pos) : null;
            Set<BlockPos> row = missing.computeIfAbsent(pos.getY(), y -> new LinkedHashSet<>());
            if (state == null) {
                if (!surveyed.contains(chunk(pos.getX() >> 4, pos.getZ() >> 4))) {
                    row.add(pos);
                }
            } else {
                update(row, pos, state, wanted);
            }
            if (row.contains(pos)) {
                Blueprint.materials(state == null ? Blocks.AIR.defaultBlockState() : state, wanted)
                        .forEach((item, count) -> need.merge(item, count, Integer::sum));
            }
        });
        missing.values().removeIf(Set::isEmpty);
        for (BlockPos p : clear) {
            if (isLoaded(level, p) && !level.getBlockState(p).isAir() && !blueprint.fills(p)
                    && level.getBlockState(p).getFluidState().isEmpty() && !scaffold.containsKey(p)) {
                wrong.add(p);
            }
        }
        leaves.stream().filter(p -> isWild(level, p)).forEach(wrong::add);
    }

    private void update(Set<BlockPos> row, BlockPos pos, BlockState state, BlockState wanted) {
        switch (Blueprint.status(state, wanted)) {
            case DONE -> {
                row.remove(pos);
                turned.remove(pos);
            }
            case TURNED -> {
                row.remove(pos);
                turned.add(pos);
            }
            case MISSING -> row.add(pos);
            case WRONG -> {
                row.add(pos);
                wrong.add(pos);
            }
        }
    }

    private int left() {
        return missing.values().stream().mapToInt(Set::size).sum();
    }

    // Rules for the way

    @Override
    public Zone zone() {
        return this;
    }

    @Override
    public boolean contains(int x, int z) {
        return x >= blueprint.low().getX() - MARGIN && x <= blueprint.high().getX() + MARGIN
                && z >= blueprint.low().getZ() - MARGIN && z <= blueprint.high().getZ() + MARGIN;
    }

    @Override
    public boolean contains(BlockPos p) {
        return contains(p.getX(), p.getZ()) && p.getY() >= blueprint.low().getY() - DEPTH
                && p.getY() <= blueprint.high().getY() + MARGIN;
    }

    @Override
    public boolean mayBreak(BlockPos p) {
        Level level = Minecraft.getInstance().level;
        BlockState state = level.getBlockState(p);
        if (scaffold.containsKey(p) || wrong.contains(p)) {
            return true;
        }
        if (blueprint.fills(p)) {
            boolean allowed = relaxed && !state.hasBlockEntity() && (desperate || dropsItself(state));
            brokeThrough |= allowed;
            return allowed;
        }
        return isWild(level, p);
    }

    /** Whether these are leaves of a tree that nobody has claimed. */
    private boolean isWild(Level level, BlockPos p) {
        BlockState state = level.getBlockState(p);
        return state.is(BlockTags.LEAVES) && !state.getValueOrElse(LeavesBlock.PERSISTENT, false)
                && waypoints.protecting(Minecraft.getInstance()).stream().noneMatch(w -> w.protects(p.getX(), p.getZ()));
    }

    /** Has the leaves removed that may hide where these blocks go. False when there are none left to try. */
    private boolean clearLeaves(Level level, List<Task> tasks) {
        boolean found = false;
        for (Task task : tasks) {
            for (BlockPos p : BlockPos.betweenClosed(task.pos.offset(-LEAVES, -1, -LEAVES), task.pos.offset(LEAVES, LEAVES + 1, LEAVES))) {
                if (!blueprint.fills(p) && isWild(level, p) && leaves.add(p.immutable())) {
                    wrong.add(p.immutable());
                    found = true;
                }
            }
        }
        return found;
    }

    private static boolean dropsItself(BlockState state) {
        // How many slabs come out depends on whether there are two.
        return (state.getBlock() instanceof SlabBlock || Drops.of(state.getBlock()) == state.getBlock().asItem()) && Tools.canHarvest(Minecraft.getInstance().player, state);
    }

    @Override
    public boolean mayPlace(BlockPos p) {
        return !blueprint.fills(p) && (!grounded || isWayDown(Minecraft.getInstance().level, p));
    }

    @Override
    public void placed(BlockPos pos) {
        if (contains(pos)) {
            scaffold.put(pos.immutable(), Minecraft.getInstance().level.getBlockState(pos).getBlock());
        }
    }

    private boolean isScaffold(Level level, BlockPos p) {
        return scaffold.containsKey(p) && Scaffold.isSolid(level.getBlockState(p).getBlock());
    }

    @Override
    public void planned(Pos end) {
        if (part != null) {
            part.planned(end);
        }
    }

    @Override
    public List<BlockPos> queue() {
        return part == null ? List.of() : part.queue();
    }

    @Override
    public int reserved(Item item) {
        return need.containsKey(item) ? Integer.MAX_VALUE : part != null ? part.reserved(item) : 0;
    }

    // The job

    @Override
    public boolean worksBehindScreen() {
        return part == null ? !depot.isBusy() : part.worksBehindScreen();
    }

    /** The game asks for the text of every sign that is placed. */
    private boolean isSign(Screen screen) {
        return screen instanceof AbstractSignEditScreen && ticks - signPlaced < SIGN_TICKS;
    }

    private void closeSign(Minecraft client) {
        if (isSign(client.gui.screen())) {
            client.gui.screen().onClose();
        }
    }

    @Override
    public boolean isUsing(Screen screen) {
        return isSign(screen) || (part != null ? part.isUsing(screen) : depot.isUsing(screen));
    }

    @Override
    public boolean interrupts(LocalPlayer player, boolean hurt) {
        closeSign(Minecraft.getInstance());
        return part != null && part.interrupts(player, hurt);
    }

    @Override
    public void failed(String reason) {
        if (part != null) {
            part.failed(reason);
        } else if (depot.isBusy()) {
            depot.failed();
        } else if (picking) {
            pickup.failed();
        } else if (!heading.isEmpty()) {
            heading.forEach(s -> badStands.add(s.feet));
            heading = List.of();
            unreachable++;
        } else {
            stop(Minecraft.getInstance(), reason);
        }
    }

    @Override
    public void close() {
        if (part != null) {
            part.close();
        }
        depot.close();
        save();
    }

    private void save() {
        Minecraft client = Minecraft.getInstance();
        if (!surveyed.isEmpty() && client.level != null) {
            Builds.save(client, key, depot.chests(), scaffold.keySet());
        }
    }

    private void stop(Minecraft client, String reason) {
        PathwalkerClient.LOGGER.info("Stopped building at {}: stage {}, layer {}, trouble {}, {} bad places to stand, {} missing, "
                + "{} in the way, {} blocks to stand on", client.player.position(), stage, layer, trouble, badStands.size(),
                left(), wrong.size(), scaffold.size());
        walker.stop(client, "Stopped building. " + reason + " Use " + command + " to go on.");
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        ticks++;
        closeSign(client);
        if (part != null) {
            part.work(client, player);
            return;
        }
        if (depot.isBusy()) {
            walker.stay(client, player);
            if (!depot.work(client, player)) {
                walker.stop(client, "Stopped because the chest was closed. Use " + command + " to go on.");
            }
            // The chest may have been far from the site.
            onTheWay = false;
            return;
        }
        if (digging != null) {
            dig(client, player);
            return;
        }
        walker.rest(client);
        Walker.press(client.options.keyShift, sneaking != null);
        if (pause > 0) {
            pause--;
            return;
        }
        if (lastPlaced != null) {
            check(player);
        }
        if (scan != null) {
            scan.advance(client, player);
            return;
        }
        if (picking || !pickup.isEmpty()) {
            picking = pickup.travel(client, player);
            if (!picking) {
                pickup.clear();
            }
            return;
        }
        if (dirty || ticks - refreshed > REFRESH_TICKS && heading.isEmpty()) {
            refresh(player);
        }
        if (!isNear(player) && (surveyed.isEmpty() || !isGatheringLeft(player))) {
            goThere(client);
            return;
        }
        String problem = survey(player);
        if (problem != null) {
            walker.stop(client, "I can't build " + file + " at " + name + ". " + problem);
            return;
        }
        if (dirty) {
            refresh(player);
        }
        if (!looked) {
            if (looking++ < LOOK_TICKS) {
                return;
            }
            looked = true;
            atStart = CraftingJob.carried(player);
            depot.addFound(Chests.find(client.level, player, waypoint));
            // The others only matter if something is lacking.
            depot.look(() -> true);
            return;
        }
        if (!player.getAbilities().instabuild && !prepare(client, player)) {
            return;
        }
        build(client, player);
    }

    private boolean isNear(LocalPlayer player) {
        double dx = Math.max(0, Math.max(blueprint.low().getX() - player.getX(), player.getX() - blueprint.high().getX() - 1));
        double dz = Math.max(0, Math.max(blueprint.low().getZ() - player.getZ(), player.getZ() - blueprint.high().getZ() - 1));
        return Math.hypot(dx, dz) <= NEAR && Math.abs(player.getY() - waypoint.y()) <= NEAR + blueprint.high().getY() - blueprint.low().getY();
    }

    private void goThere(Minecraft client) {
        if (onTheWay) {
            // It has ended somewhere else.
            stop(client, "I can't get to " + name + ".");
            return;
        }
        onTheWay = true;
        int around = Math.max(blueprint.high().getX() - blueprint.low().getX(), blueprint.high().getZ() - blueprint.low().getZ()) / 2 + MARGIN;
        walker.travel(client, new Target.Place(name, new Goal.Near(new Pos(waypoint.x(), waypoint.y(), waypoint.z()), around)));
    }

    // Materials

    /** What is needed and neither carried nor in the chests, as far as it can be had. */
    private Map<Item, Integer> shortfall(LocalPlayer player) {
        Map<Item, Integer> lacking = new LinkedHashMap<>();
        need.forEach((item, count) -> {
            int more = count - have(player, item);
            if (more > 0) {
                lacking.put(item, more);
            }
        });
        return lacking;
    }

    private int have(LocalPlayer player, Item item) {
        return carried(player, item) + depot.count(item);
    }

    private static int carried(LocalPlayer player, Item item) {
        Map<Item, Integer> carried = CraftingJob.carried(player);
        return carried.getOrDefault(item, 0) + (item == Items.DIRT ? carried.getOrDefault(Items.GRASS_BLOCK, 0) : 0);
    }

    private boolean isGatheringLeft(LocalPlayer player) {
        return !player.getAbilities().instabuild && toInspect != null && toInspect.isEmpty()
                && shortfall(player).keySet().stream().anyMatch(i -> !unavailable.containsKey(i)) && !isCrammed(player);
    }

    /** Where the player carries it, or -1. */
    private static int slotOf(LocalPlayer player, Item item) {
        return CraftingJob.carried(player).containsKey(item) ? CraftingJob.findInInventory(player, item) : -1;
    }

    private static int freeSlots(LocalPlayer player) {
        int free = 0;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            free += player.getInventory().getItem(slot).isEmpty() ? 1 : 0;
        }
        return free;
    }

    private boolean isCrammed(LocalPlayer player) {
        return full || freeSlots(player) < SPARE_SLOTS;
    }

    private static int slots(Map<Item, Integer> items) {
        return items.entrySet().stream().mapToInt(e -> (e.getValue() - 1) / new ItemStack(e.getKey()).getMaxStackSize() + 1).sum();
    }

    private static String list(Map<Item, Integer> items) {
        String text = items.entrySet().stream().sorted(Map.Entry.<Item, Integer>comparingByValue().reversed()).limit(NAMES)
                .map(e -> e.getValue() + " " + Recipes.name(e.getKey())).collect(Collectors.joining(", "));
        return items.size() > NAMES ? text + " and " + (items.size() - NAMES) + " other things" : text;
    }

    /** Gets the materials ready. True when building can go on. */
    private boolean prepare(Minecraft client, LocalPlayer player) {
        Map<Item, Integer> lacking = shortfall(player);
        if (!lacking.isEmpty() && depot.unknown() > 0) {
            Walker.say(client, "Looking for materials in the chests around " + name + ".");
            depot.look(() -> shortfall(player).isEmpty());
            return false;
        }
        if (depot.closed() > closedChests) {
            int more = depot.closed() - closedChests;
            closedChests = depot.closed();
            Walker.say(client, "I couldn't get to or open " + more + (more == 1 ? " chest." : " chests."));
        }
        if (!inspect(client, player, lacking)) {
            return false;
        }
        lacking.keySet().removeAll(unavailable.keySet());
        if (!placeChests(client, player)) {
            return false;
        }
        if (stage.ordinal() >= Stage.COME_DOWN.ordinal()) {
            return true;
        }
        if (!lacking.isEmpty()) {
            if (needsChests(client, player, lacking) || !supplied && isCrammed(player) && makeRoom(client, player)) {
                return false;
            }
            gather(client, player, lacking);
            return false;
        }
        return hasScaffolding(client, player);
    }

    /** Finds out what can't be had, one item at a time, and tells the player before anything is begun. */
    private boolean inspect(Minecraft client, LocalPlayer player, Map<Item, Integer> lacking) {
        if (toInspect == null) {
            toInspect = new ArrayList<>(lacking.keySet());
        }
        if (toInspect.isEmpty()) {
            return true;
        }
        Item item = toInspect.remove(toInspect.size() - 1);
        Sources sources = new Sources(player, config, waypoints, Set.of(), this::isAway);
        if (sources.cost(item) == Double.POSITIVE_INFINITY) {
            String problem = supply(item, Math.min(lacking.getOrDefault(item, 1), new ItemStack(item).getMaxStackSize()), null)
                    .problem(player, spare(player));
            if (problem != null) {
                unavailable.put(item, "");
            }
        }
        if (toInspect.isEmpty()) {
            Map<Item, Integer> cannot = unavailable(player), can = new LinkedHashMap<>(lacking);
            can.keySet().removeAll(cannot.keySet());
            if (!can.isEmpty()) {
                Walker.say(client, "I need to get " + list(can) + ".");
            }
            if (!cannot.isEmpty()) {
                Walker.say(client, "I can't get " + list(cannot) + ". I'll build the rest and leave those places open. "
                        + "If you have them, put them in your inventory" + (waypoint.isProtecting() ? " or a chest in the protected area" : "")
                        + " and use " + command + " again.");
            }
        }
        return false;
    }

    /** What is still lacking and can't be had. */
    private Map<Item, Integer> unavailable(LocalPlayer player) {
        Map<Item, Integer> lacking = shortfall(player);
        lacking.keySet().retainAll(unavailable.keySet());
        return lacking;
    }

    /** Whether it is far enough from the site to dig there. */
    private boolean isAway(Pos p) {
        return !contains(p.x(), p.z());
    }

    private SupplyJob supply(Item item, int amount, Consumer<String> then) {
        return new SupplyJob(walker, config, waypoints, recipes, item, amount, this::isAway, then);
    }

    private void gather(Minecraft client, LocalPlayer player, Map<Item, Integer> lacking) {
        Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), this::isAway);
        // What is made of other things comes first, since that may use up some of those.
        Item item = lacking.keySet().stream().filter(i -> sources.cost(i) == Double.POSITIVE_INFINITY).findFirst()
                .orElseGet(() -> lacking.keySet().stream().min(Comparator.comparingDouble(sources::cost)).orElseThrow());
        int most = new ItemStack(item).getMaxStackSize();
        int room = Math.max(1, freeSlots(player) - SPARE_SLOTS);
        int amount = Math.min(Math.min(lacking.get(item), MAX_BATCH), room * most);
        int before = carried(player, item);
        Item tool = sources.cost(item) == Double.POSITIVE_INFINITY ? null : sources.toolFor(item);
        if (tool != null) {
            if (fetchFor(player, tool, 1)) {
                return;
            }
            Walker.say(client, "Making a " + Recipes.name(tool) + " for the " + Recipes.name(item) + ".");
            part = supply(tool, 1, reason -> {
                finishPart();
                if (reason != null) {
                    giveUp(client, item, reason);
                }
            });
            return;
        }
        Consumer<String> then = reason -> {
            finishPart();
            int got = carried(client.player, item) - before;
            if (got > 0) {
                failures.remove(item);
            }
            if (reason == null) {
                return;
            }
            if (reason.startsWith("Your inventory is full")) {
                full = true;
            }
            if (failures.merge(item, 1, Integer::sum) >= (full ? MAX_FAILURES : got > 0 ? 2 : 1)) {
                giveUp(client, item, reason);
            }
        };
        if (sources.cost(item) < Double.POSITIVE_INFINITY) {
            Walker.say(client, "Getting " + amount + " " + Recipes.name(item) + ".");
            part = sources.gather(walker, config, waypoints, item, CraftingJob.carried(player).getOrDefault(item, 0) + amount,
                    this::isAway, then);
            return;
        }
        while (amount > 1 && slots(supply(item, amount, null).fromStock(player, spare(player))) > room) {
            amount = (amount + 1) / 2;
        }
        if (fetchFor(player, item, amount)) {
            return;
        }
        while (amount > 1 && supply(item, amount, null).stacks(player) > room) {
            amount = (amount + 1) / 2;
        }
        String problem = supply(item, amount, null).problem(player);
        if (problem != null) {
            giveUp(client, item, problem);
            return;
        }
        Walker.say(client, "Making " + amount + " " + Recipes.name(item) + ".");
        part = supply(item, amount, then);
    }

    /** What is in the chests and not needed for the building as it is. */
    private Map<Item, Integer> spare(LocalPlayer player) {
        Map<Item, Integer> spare = depot.contents();
        spare.replaceAll((item, count) -> count - Math.max(0, need.getOrDefault(item, 0) - carried(player, item)));
        spare.values().removeIf(count -> count <= 0);
        return spare;
    }

    /** Takes what an item is made of from the chests, or the item itself. False when there is nothing to take. */
    private boolean fetchFor(LocalPlayer player, Item item, int amount) {
        Map<Item, Integer> spare = spare(player);
        Map<Item, Integer> wanted = spare.containsKey(item) ? new LinkedHashMap<>(Map.of(item, amount))
                : supply(item, amount, null).fromStock(player, spare);
        Map<Item, Integer> carried = CraftingJob.carried(player);
        wanted.replaceAll((i, count) -> count + carried.getOrDefault(i, 0));
        if (wanted.isEmpty() || wanted.equals(lastIngredients)) {
            return false;
        }
        lastIngredients = wanted;
        supplied = true;
        depot.take(wanted);
        return true;
    }

    private void giveUp(Minecraft client, Item item, String reason) {
        unavailable.put(item, reason);
        Walker.say(client, "I couldn't get enough " + Recipes.name(item) + ". " + reason + " I'll go on with the rest.");
    }

    private void finishPart() {
        part.close();
        part = null;
        supplied = false;
        onTheWay = false;
        dirty = true;
    }

    // Storage

    /** Makes chests when there is more to get than fits in the inventory. False when there is nothing to do. */
    private boolean needsChests(Minecraft client, LocalPlayer player, Map<Item, Integer> lacking) {
        int over = slots(lacking) - (freeSlots(player) - SPARE_SLOTS) - depot.freeSlots();
        if (chestsPlanned || over <= 0) {
            return false;
        }
        chestsPlanned = true;
        int count = Math.min(MAX_CHESTS, (over + Depot.SLOTS - 1) / Depot.SLOTS);
        Walker.say(client, "That is more than fits in your inventory, so I'll store materials in " + count
                + (count == 1 ? " chest" : " chests") + " next to the site.");
        makeChests(client, player, count);
        return true;
    }

    private void makeChests(Minecraft client, LocalPlayer player, int count) {
        chestsToPlace = count;
        int more = count - Math.max(0, carried(player, Items.CHEST) - need.getOrDefault(Items.CHEST, 0));
        if (more <= 0) {
            return;
        }
        part = supply(Items.CHEST, more, reason -> {
            finishPart();
            if (reason != null) {
                noChests = true;
                chestsToPlace = 0;
                Walker.say(client, "I couldn't make chests to store materials in. " + reason);
            }
        });
    }

    /** Puts up the chests that were made. True when there are none left to place. */
    private boolean placeChests(Minecraft client, LocalPlayer player) {
        if (chestsToPlace <= 0) {
            return true;
        }
        if (slotOf(player, Items.CHEST) < 0) {
            chestsToPlace = 0;
            return true;
        }
        if (!isNear(player)) {
            goThere(client);
            return false;
        }
        BlockPos spot = chestSpot(player.level());
        if (spot == null) {
            Walker.say(client, "There is no room for a chest next to the site.");
            noChests = true;
            chestsToPlace = 0;
            return true;
        }
        Task task = new Task(spot, Blocks.CHEST.defaultBlockState(), true, false);
        if (!tryHere(client, player, List.of(task))) {
            scan = new Scan(List.of(task), () -> badSpots.add(spot));
        }
        return false;
    }

    /** The closest free spot around the building, apart from other chests. */
    private BlockPos chestSpot(Level level) {
        BlockPos middle = new BlockPos(waypoint.x(), waypoint.y(), waypoint.z());
        BlockPos best = null;
        for (BlockPos p : BlockPos.betweenClosed(blueprint.low().getX() - MARGIN, waypoint.y() - DEPTH, blueprint.low().getZ() - MARGIN,
                blueprint.high().getX() + MARGIN, waypoint.y() + DEPTH, blueprint.high().getZ() + MARGIN)) {
            boolean beside = p.getX() < blueprint.low().getX() - 2 || p.getX() > blueprint.high().getX() + 2
                    || p.getZ() < blueprint.low().getZ() - 2 || p.getZ() > blueprint.high().getZ() + 2;
            if (!beside || badSpots.contains(p) || best != null && best.distSqr(middle) <= p.distSqr(middle)
                    || !level.getBlockState(p).canBeReplaced() || !level.getFluidState(p).isEmpty() || !level.getBlockState(p.above()).isAir()
                    || !level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP)
                    || Direction.Plane.HORIZONTAL.stream().anyMatch(d -> Blueprint.isChest(level.getBlockState(p.relative(d))))) {
                continue;
            }
            best = p.immutable();
        }
        return best;
    }

    /** Whether this slot holds materials or something that was picked up along the way, and not one of the player's own things. */
    private boolean isStorable(LocalPlayer player, int slot, boolean materials) {
        ItemStack stack = player.getInventory().getItem(slot);
        Item item = stack.getItem();
        if (!CraftingJob.isPlain(stack) || stack.isDamageableItem() || stack.has(DataComponents.FOOD) || item instanceof BucketItem
                || item == Items.TORCH || item == scaffolding && carried(player, item) - stack.getCount() < MAX_SCAFFOLD) {
            return false;
        }
        if (need.containsKey(item)) {
            return materials;
        }
        return CraftingJob.carried(player).getOrDefault(item, 0) - stack.getCount() >= atStart.getOrDefault(item, 0);
    }

    /** Empties the inventory into the chests. False when nothing can be done about it. */
    private boolean makeRoom(Minecraft client, LocalPlayer player) {
        full = false;
        boolean any = false;
        for (int slot = 0; slot < STORAGE_SLOTS && !any; slot++) {
            any = isStorable(player, slot, true);
        }
        if (!any) {
            stop(client, "Your inventory is full. Make some room in it for the materials.");
            return true;
        }
        if (!isNear(player)) {
            goThere(client);
            return true;
        }
        if (!depot.canPut(player, slot -> isStorable(player, slot, true))) {
            if (noChests || depot.chests().size() >= 4 * MAX_CHESTS) {
                stop(client, "Your inventory is full, and I have no room to store materials.");
            } else {
                makeChests(client, player, 1);
            }
            return true;
        }
        depot.put(slot -> isStorable(player, slot, true));
        return true;
    }

    /** Gets materials from the chests, for the lowest blocks first. False when they aren't there. */
    private boolean fetch(LocalPlayer player) {
        Map<Item, Integer> wanted = new LinkedHashMap<>();
        Level level = player.level();
        int room = freeSlots(player) - 1;
        collect:
        for (Set<BlockPos> row : missing.values()) {
            for (BlockPos p : row) {
                for (var e : Blueprint.materials(level.getBlockState(p), blueprint.plan().get(p)).entrySet()) {
                    if (depot.count(e.getKey()) == 0) {
                        continue;
                    }
                    wanted.merge(e.getKey(), e.getValue(), Integer::sum);
                    Map<Item, Integer> more = new LinkedHashMap<>(wanted);
                    more.replaceAll((item, count) -> count - carried(player, item));
                    more.values().removeIf(count -> count <= 0);
                    if (slots(more) > Math.max(1, room)) {
                        break collect;
                    }
                }
            }
        }
        if (wanted.keySet().stream().allMatch(item -> carried(player, item) >= wanted.get(item))) {
            return false;
        }
        if (freeSlots(player) < SPARE_SLOTS && depot.freeSlots() > 0) {
            boolean any = false;
            for (int slot = 0; slot < STORAGE_SLOTS && !any; slot++) {
                any = isStorable(player, slot, false) || isStorable(player, slot, true)
                        && !wanted.containsKey(player.getInventory().getItem(slot).getItem());
            }
            if (any) {
                depot.put(slot -> isStorable(player, slot, false) || isStorable(player, slot, true)
                        && !wanted.containsKey(player.getInventory().getItem(slot).getItem()));
                return true;
            }
        }
        if (wanted.equals(lastTaken) && progress == progressAtTake) {
            if (freeSlots(player) > 0 || progress == progressAtRoom) {
                return false;
            }
            // Nothing could be taken for want of room.
            progressAtRoom = progress;
            lastTaken = Map.of();
            return makeRoom(Minecraft.getInstance(), player);
        }
        lastTaken = wanted;
        progressAtTake = progress;
        depot.take(wanted);
        return true;
    }

    // Blocks to stand on

    private int scaffoldGoal() {
        int height = blueprint.high().getY() - blueprint.low().getY() + 1;
        return height <= 2 ? 0 : Math.min(MAX_SCAFFOLD, 8 + 2 * height);
    }

    /** Whether there are blocks to climb on. Goes to get some if there are not. */
    private boolean hasScaffolding(Minecraft client, LocalPlayer player) {
        int goal = scaffoldGoal();
        if (noScaffolding || !config.placing || goal == 0 || missing.isEmpty()) {
            return true;
        }
        int count = Scaffold.count(player, config, this::reserved);
        if (count >= (scaffolding == null ? goal / 2 : goal / 4)) {
            return true;
        }
        Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), this::isAway);
        List<Predicate<BlockState>> placeable = config.placeableBlocks.stream().map(BlockMatcher::matcher).toList();
        scaffolding = SCAFFOLDING.stream().filter(i -> !need.containsKey(i) && sources.isReady(i) && sources.cost(i) < Double.POSITIVE_INFINITY
                && placeable.stream().anyMatch(m -> m.test(((BlockItem) i).getBlock().defaultBlockState())))
                .min(Comparator.comparingDouble(sources::cost)).orElse(null);
        if (scaffolding == null || isCrammed(player) && freeSlots(player) == 0) {
            noScaffolding = true;
            return true;
        }
        Walker.say(client, "Getting " + (goal - count) + " " + Recipes.name(scaffolding) + " to climb on.");
        part = sources.gather(walker, config, waypoints, scaffolding, CraftingJob.carried(player).getOrDefault(scaffolding, 0) + goal - count,
                this::isAway, reason -> {
            finishPart();
            noScaffolding = reason != null;
        });
        return false;
    }

    /** The block to build against where there is nothing else, or null. */
    private BlockState helperBlock(LocalPlayer player) {
        int slot = Scaffold.slot(player, config, this::reserved);
        if (slot < 0 || !config.placing) {
            return player.getAbilities().instabuild && config.placing ? Blocks.DIRT.defaultBlockState() : null;
        }
        return ((BlockItem) player.getInventory().getItem(slot).getItem()).getBlock().defaultBlockState();
    }

    // Building

    private void build(Minecraft client, LocalPlayer player) {
        if (++idle > MAX_IDLE) {
            idle = 0;
            trouble += STUCK;
            PathwalkerClient.LOGGER.info("Nothing happens at {}: stage {}, layer {}, holding {}, aimed {}, last tried {}", player.position(),
                    stage, layer, player.getMainHandItem(), aimed, tries);
            tries.keySet().forEach(this::putOff);
        }
        if (player.getAbilities().instabuild && config.placing && scaffoldGoal() > 0
                && Scaffold.count(player, config, i -> 0) == 0) {
            hold(client, player, new ItemStack(Items.DIRT));
        }
        client.gui.hud.setOverlayMessage(Component.literal("Built " + (total - left()) + " of " + total + " blocks"), false);
        if (trouble > MAX_TROUBLE) {
            if (stage == Stage.CLEAN_UP) {
                finish(client, player);
            } else {
                stage = Stage.COME_DOWN;
                later.clear();
                trouble = 0;
            }
            return;
        }
        if (brokeThrough && !relaxed || brokeThrough && stage.ordinal() < Stage.COME_DOWN.ordinal()) {
            repair(player);
            return;
        }
        if (stage.ordinal() < Stage.COME_DOWN.ordinal()) {
            relaxed = unreachable >= STUCK;
            desperate = unreachable >= 2 * STUCK;
        }
        switch (stage) {
            case DIG -> attempt(client, player, digs(player), () -> {
                stage = Stage.LAYER;
                layer = Integer.MIN_VALUE;
            });
            case LAYER -> buildLayer(client, player);
            case LOOSE -> attempt(client, player, tasks(player, missing.values().stream().flatMap(Set::stream).toList(), true), () -> {
                later.clear();
                trouble = 0;
                stage = Stage.COME_DOWN;
            });
            case COME_DOWN -> {
                if (relaxed) {
                    // It may have gone down through the building. What was broken goes back in from the outside.
                    relaxed = false;
                    refresh(player);
                    missing.values().forEach(row -> row.stream().filter(p -> !isCarried(player, p)).forEach(pickup::add));
                    if (!missing.isEmpty() && !pickup.isEmpty()) {
                        pickup.add(player.blockPosition());
                    }
                    later.clear();
                    stage = missing.isEmpty() ? Stage.COME_DOWN : Stage.DIG;
                } else if (!comeDown(client, player)) {
                    stage = Stage.CLEAN_UP;
                }
            }
            case CLEAN_UP -> cleanUp(client, player);
        }
    }

    /** Finds out which blocks of the building were broken on the way. They are picked up and go back in. */
    private void repair(LocalPlayer player) {
        brokeThrough = false;
        Set<BlockPos> before = missing.values().stream().flatMap(Set::stream).collect(Collectors.toSet());
        refresh(player);
        List<BlockPos> broken = missing.values().stream().flatMap(Set::stream).filter(p -> !before.contains(p)).toList();
        if (broken.isEmpty()) {
            return;
        }
        broken.stream().filter(p -> !isCarried(player, p)).forEach(pickup::add);
        if (stage == Stage.CLEAN_UP && ++repairs <= MAX_REPAIRS) {
            stage = Stage.DIG;
        }
    }

    /** Goes to the ground next to the building. False when the player is there, or when that has been tried enough. */
    private boolean comeDown(Minecraft client, LocalPlayer player) {
        Level level = player.level();
        BlockPos feet = here(player).feet;
        if (!isInside(feet) && !scaffold.containsKey(feet.below()) || ++descents > MAX_DESCENTS) {
            return false;
        }
        List<Pos> ground = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(blueprint.low().getX() - MARGIN, waypoint.y() - DEPTH, blueprint.low().getZ() - MARGIN,
                blueprint.high().getX() + MARGIN, waypoint.y() + DEPTH, blueprint.high().getZ() + MARGIN)) {
            if (!isInside(p) && !scaffold.containsKey(p.below()) && level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP)
                    && level.getBlockState(p).getCollisionShape(level, p).isEmpty()
                    && level.getBlockState(p.above()).getCollisionShape(level, p.above()).isEmpty()) {
                ground.add(new Pos(p.getX(), p.getY(), p.getZ()));
            }
        }
        if (ground.isEmpty()) {
            return false;
        }
        relaxed = descents % 2 == 0;
        desperate = descents > 2;
        grounded = descents > 1;
        heading = List.of(here(player));
        idle = 0;
        walker.travel(client, new Target.Perch("the ground", new Goal.AnyOf(ground)));
        return true;
    }

    /** Whether this is above, below or in the building. */
    private boolean isInside(BlockPos p) {
        return p.getX() >= blueprint.low().getX() && p.getX() <= blueprint.high().getX()
                && p.getZ() >= blueprint.low().getZ() && p.getZ() <= blueprint.high().getZ();
    }

    private void cleanUp(Minecraft client, LocalPlayer player) {
        Level level = player.level();
        List<Task> tasks = scaffold.keySet().stream().filter(p -> isScaffold(level, p) && isDue(p) && removals.getOrDefault(p, 0) < MAX_REMOVALS)
                // First those that nothing else rests on, since the others are the way down.
                .sorted(Comparator.comparing((BlockPos p) -> !level.getBlockState(p.below()).isAir())
                        .thenComparingInt(p -> -p.getY()).thenComparingDouble(p -> p.distSqr(player.blockPosition()))).map(Task::dig).toList();
        if (!tasks.isEmpty() && ++cleanups <= MAX_CLEANUP + 3 * total) {
            attempt(client, player, tasks, () -> { });
        } else if (comeDown(client, player)) {
            stage = Stage.COME_DOWN;
        } else {
            finish(client, player);
        }
    }

    /** Whether there is nothing but air and blocks to stand on between this place and the ground. */
    private boolean isWayDown(Level level, BlockPos feet) {
        BlockPos p = feet.below();
        while (p.getY() > waypoint.y() - DEPTH && !blueprint.fills(p)
                && (scaffold.containsKey(p) || level.getBlockState(p).getCollisionShape(level, p).isEmpty())) {
            p = p.below();
        }
        return p.getY() <= waypoint.y() || !blueprint.fills(p);
    }

    /** Has another go at what didn't work before if something has changed since. Otherwise it may face any way. */
    private void retry() {
        if (!later.isEmpty() && progress > progressAtRetry) {
            progressAtRetry = progress;
            stage = Stage.DIG;
        } else {
            stage = Stage.LOOSE;
        }
        later.clear();
        badStands.clear();
    }

    private void buildLayer(Minecraft client, LocalPlayer player) {
        Integer y = missing.ceilingKey(layer);
        if (y == null) {
            retry();
            return;
        }
        List<BlockPos> row = missing.get(y).stream().filter(this::isDue).toList();
        List<Task> inside = buried(player.level(), y);
        if (!inside.isEmpty()) {
            attempt(client, player, inside, () -> inside.forEach(t -> uncovered.put(t.pos, MAX_REMOVALS)));
            return;
        }
        List<Task> tasks = tasks(player, row, false);
        if (!tasks.isEmpty()) {
            attempt(client, player, tasks, () -> { });
            return;
        }
        if (!player.getAbilities().instabuild && row.stream().anyMatch(p -> !isCarried(player, p)
                && depot.count(material(player, p)) > 0) && fetch(player)) {
            return;
        }
        Task helper = helper(player, row);
        if (helper != null) {
            attempt(client, player, List.of(helper), () -> row.forEach(this::putOff));
            return;
        }
        layer = y + 1;
    }

    /**
     * Blocks to stand on inside the building that this layer is about to close in. Each is taken away a few times at
     * most, in case it is needed again and again.
     */
    private List<Task> buried(Level level, int y) {
        return scaffold.keySet().stream().filter(p -> p.getY() < y && isInside(p) && uncovered.getOrDefault(p, 0) < MAX_REMOVALS && isDue(p)
                && isScaffold(level, p) && missing.get(y).stream().anyMatch(open -> Math.abs(open.getX() - p.getX()) <= OPENING
                && Math.abs(open.getZ() - p.getZ()) <= OPENING)).sorted(Comparator.comparingInt((BlockPos p) -> -p.getY())).map(Task::dig).toList();
    }

    private boolean isDue(BlockPos p) {
        return later.getOrDefault(p, 0) <= progress;
    }

    private void putOff(BlockPos p) {
        later.put(p, progress + RETRY_AFTER);
    }

    private Item material(LocalPlayer player, BlockPos p) {
        Item item = Blueprint.item(player.level().getBlockState(p), blueprint.plan().get(p));
        boolean creative = player.getAbilities().instabuild;
        return creative || !Blueprint.isSoil(blueprint.plan().get(p)) || CraftingJob.carried(player).containsKey(Items.GRASS_BLOCK)
                && item == Items.GRASS_BLOCK ? item : Items.DIRT;
    }

    private boolean isCarried(LocalPlayer player, BlockPos p) {
        return player.getAbilities().instabuild || slotOf(player, material(player, p)) >= 0;
    }

    private List<Task> digs(LocalPlayer player) {
        // From the top down, but anything within reach will do.
        return wrong.stream().filter(this::isDue).sorted(Comparator.comparingInt((BlockPos p) -> -p.getY())
                .thenComparingDouble(p -> p.distSqr(player.blockPosition()))).map(Task::dig).toList();
    }

    /** Those of the places where a block could be placed now if the player were in the right spot, the nearest first. */
    private List<Task> tasks(LocalPlayer player, List<BlockPos> places, boolean loose) {
        Level level = player.level();
        List<BlockPos> sorted = places.stream().filter(p -> isDue(p) && isLoaded(level, p) && !wrong.contains(p) && isCarried(player, p))
                .sorted(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition()))).toList();
        List<Task> tasks = new ArrayList<>();
        for (BlockPos p : sorted) {
            Task task = new Task(p, blueprint.plan().get(p), loose, false);
            if (hasSupport(player, task)) {
                tasks.add(task);
                if (tasks.size() >= 2 * SCAN_TASKS) {
                    break;
                }
            }
        }
        return tasks;
    }

    private Placement.Wish wish(LocalPlayer player, Task task) {
        Item item = task.helper || !blueprint.plan().containsKey(task.pos) ? task.state.getBlock().asItem() : material(player, task.pos);
        return new Placement.Wish(task.pos, task.state, new ItemStack(item), task.loose);
    }

    private boolean hasSupport(LocalPlayer player, Task task) {
        Level level = player.level();
        BlockState there = level.getBlockState(task.pos);
        if (!there.canBeReplaced() || Blueprint.potted(task.state) != null && there.is(Blocks.FLOWER_POT)) {
            // Something is added to what is there.
            return true;
        }
        if (task.state.getBlock() instanceof Fallable && FallingBlock.isFree(level.getBlockState(task.pos.below()))) {
            return false;
        }
        return !Placement.sides(player, wish(player, task), p -> Placement.isSupport(level, p)).isEmpty();
    }

    /** A block to put up next to a place that nothing can be attached to yet, or null when that doesn't help. */
    private Task helper(LocalPlayer player, List<BlockPos> row) {
        BlockState block = helperBlock(player);
        if (block == null) {
            return null;
        }
        Level level = player.level();
        for (BlockPos p : row) {
            if (!isDue(p) || wrong.contains(p) || !isLoaded(level, p) || !isCarried(player, p) || !level.getBlockState(p).canBeReplaced()) {
                continue;
            }
            Task task = new Task(p, blueprint.plan().get(p), false, false);
            if (hasSupport(player, task)) {
                continue;
            }
            Set<Direction> sides = Placement.sides(player, wish(player, task), s -> isOpen(level, s));
            BlockPos start = sides.contains(Direction.DOWN) ? p.below() : sides.stream().map(p::relative).findFirst().orElse(null);
            BlockPos spot = start == null || task.state.getBlock() instanceof Fallable ? null : anchor(level, start);
            if (spot != null) {
                return new Task(spot, block, true, true);
            }
            putOff(p);
        }
        return null;
    }

    private boolean isOpen(Level level, BlockPos p) {
        return !blueprint.fills(p) && level.getBlockState(p).canBeReplaced();
    }

    /** The first block of a line of blocks from something solid to this place. */
    private BlockPos anchor(Level level, BlockPos start) {
        Deque<BlockPos> queue = new ArrayDeque<>(List.of(start));
        Set<BlockPos> seen = new HashSet<>(queue);
        while (!queue.isEmpty() && seen.size() < HELPER_SEARCH) {
            BlockPos p = queue.poll();
            for (Direction d : Direction.values()) {
                BlockPos next = p.relative(d);
                if (Placement.isSupport(level, next)) {
                    return p;
                }
                if (contains(next) && isOpen(level, next) && seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return null;
    }

    /** Does one of these things, or goes to where that is possible. */
    private void attempt(Minecraft client, LocalPlayer player, List<Task> tasks, Runnable otherwise) {
        if (tasks.isEmpty()) {
            otherwise.run();
        } else if (!tryHere(client, player, tasks)) {
            scan = new Scan(tasks, otherwise);
        }
    }

    /** False when nothing can be done from here. */
    private boolean tryHere(Minecraft client, LocalPlayer player, List<Task> tasks) {
        Stand here = here(player);
        for (Task task : tasks) {
            if (task.pos.distToCenterSqr(player.position()) < (REACH + 1) * (REACH + 1) && canDo(player, here, task, true)) {
                heading = List.of();
                perform(client, player, task);
                return true;
            }
        }
        if (heading.isEmpty()) {
            return false;
        }
        Pos feet = new Pos(here.feet.getX(), here.feet.getY(), here.feet.getZ());
        if (Walker.flatDistance(player, feet) > CENTERED && ++centering < MAX_CENTERING) {
            // The place was judged from the middle of the block.
            Walker.steer(client.options, player, feet.x() + 0.5, feet.z() + 0.5);
            return true;
        }
        heading = List.of();
        badStands.add(here.feet);
        return false;
    }

    private static Stand here(LocalPlayer player) {
        Pos feet = Walker.feet(player);
        return new Stand(new BlockPos(feet.x(), feet.y(), feet.z()), player.position().add(0, player.getEyeHeight(Pose.STANDING), 0),
                player.getBoundingBox());
    }

    private boolean canDo(LocalPlayer player, Stand s, Task task, boolean now) {
        if (task.state == null && stage == Stage.LAYER && s.feet.getY() < Objects.requireNonNullElse(missing.ceilingKey(layer), layer)) {
            // From above, since the player would need the block again to get out.
            return false;
        }
        if (task.state != null) {
            return !refusals.contains(new Refusal(s.feet, task.pos)) && click(player, s, task, now) != null;
        }
        if (now && isUnder(player, task.pos) || s.feet.below().equals(task.pos)) {
            return scaffold.containsKey(task.pos) && isSafeBelow(player.level(), task.pos) && walker.canAim(player, s.eye, task.pos);
        }
        return walker.canAim(player, s.eye, task.pos);
    }

    private static Placement.Click click(LocalPlayer player, Stand s, Task task, boolean now, Placement.Wish wish) {
        return Placement.find(player, s.eye, player.getEyeHeight(Pose.STANDING) - player.getEyeHeight(Pose.CROUCHING), s.body, wish, now);
    }

    private Placement.Click click(LocalPlayer player, Stand s, Task task, boolean now) {
        return click(player, s, task, now, wish(player, task));
    }

    private static boolean isUnder(LocalPlayer player, BlockPos p) {
        AABB body = player.getBoundingBox();
        return p.getY() < player.getY() && body.maxX > p.getX() && body.minX < p.getX() + 1
                && body.maxZ > p.getZ() && body.minZ < p.getZ() + 1;
    }

    /** Whether the player can drop down when this block goes. */
    private static boolean isSafeBelow(Level level, BlockPos p) {
        for (int i = 1; i <= SAFE_FALL; i++) {
            BlockState state = level.getBlockState(p.below(i));
            if (!state.getCollisionShape(level, p.below(i)).isEmpty()) {
                return !WorldView.isDanger(state);
            }
            if (WorldView.isDanger(state)) {
                return false;
            }
        }
        return false;
    }

    private void perform(Minecraft client, LocalPlayer player, Task task) {
        if (task.state == null) {
            BlockState state = player.level().getBlockState(task.pos);
            digging = task.pos;
            digTicks = 0;
            digLimit = (int) Math.min(100 + 6 * Tools.breakTicks(player, state,
                    state.getDestroySpeed(player.level(), task.pos)), 100_000);
            dig(client, player);
        } else {
            place(client, player, task);
        }
    }

    private void dig(Minecraft client, LocalPlayer player) {
        if (player.level().getBlockState(digging).isAir() || !player.level().getFluidState(digging).isEmpty()) {
            walker.rest(client);
            if (scaffold.remove(digging) != null) {
                if (stage == Stage.CLEAN_UP) {
                    removals.merge(digging, 1, Integer::sum);
                }
                uncovered.merge(digging, 1, Integer::sum);
            }
            wrong.remove(digging);
            digging = null;
            pause = stage == Stage.CLEAN_UP ? 2 * PLACE_TICKS : 1;
            progressed();
            return;
        }
        if (!walker.dig(client, player, digging) || ++digTicks > digLimit) {
            walker.rest(client);
            refusals.add(new Refusal(here(player).feet, digging));
            badStands.add(here(player).feet);
            putOff(digging);
            digging = null;
            trouble++;
            pause = PLACE_TICKS;
        }
    }

    private void place(Minecraft client, LocalPlayer player, Task task) {
        Placement.Wish wish = wish(player, task);
        if (!hold(client, player, wish.stack())) {
            // Used up or thrown away. The next look at the inventory shows what is missing.
            dirty = true;
            pause = PLACE_TICKS;
            return;
        }
        Stand here = here(player);
        Placement.Click click = click(player, here, task, true, wish);
        if (click == null) {
            return;
        }
        Walker.face(player, click.hit().getLocation());
        if (click.sneak() && !task.equals(sneaking)) {
            sneaking = task;
            Walker.press(client.options.keyShift, true);
            pause = SNEAK_TICKS;
            return;
        }
        if (Blueprint.dependsOnLook(task.state) && !task.equals(aimed)) {
            // The server has to know which way the player looks before the click.
            aimed = task;
            pause = AIM_TICKS;
            return;
        }
        aimed = null;
        sneaking = null;
        if (tries.merge(task.pos, 1, Integer::sum) > MAX_TRIES) {
            PathwalkerClient.LOGGER.info("Can't place {} at {} from {} against {} {}", task.state, task.pos, player.position(),
                    click.hit().getBlockPos(), click.hit().getDirection());
            tries.remove(task.pos);
            refusals.add(new Refusal(here.feet, task.pos));
            trouble += MAX_TRIES;
            putOff(task.pos);
            return;
        }
        lastPlaced = task;
        if (task.state.getBlock() instanceof SignBlock) {
            signPlaced = ticks;
        }
        used = wish.stack().getItem();
        if (client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, click.hit()).consumesAction()) {
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
        }
        // Someone may be standing there, so wait longer every time.
        pause = PLACE_TICKS * tries.get(task.pos);
    }

    /** Looks at what has become of the last click. */
    private void check(LocalPlayer player) {
        Task task = lastPlaced;
        lastPlaced = null;
        BlockState state = player.level().getBlockState(task.pos);
        BlockState wanted = blueprint.plan().get(task.pos);
        if (wanted == null) {
            if (!state.is(task.state.getBlock())) {
                return;
            }
            if (task.helper) {
                scaffold.put(task.pos, state.getBlock());
            } else {
                depot.add(new Chests.Chest(List.of(task.pos)), true);
                chestsToPlace--;
                save();
            }
            progressed();
            return;
        }
        Set<BlockPos> row = missing.get(task.pos.getY());
        if (row == null || state.canBeReplaced() && !state.is(wanted.getBlock())) {
            return;
        }
        update(row, task.pos, state, wanted);
        if (row.isEmpty()) {
            missing.remove(task.pos.getY());
        }
        need.computeIfPresent(Blueprint.isSoil(wanted) ? Items.DIRT : used, (item, count) -> count > 1 ? count - 1 : null);
        progressed();
    }

    private void progressed() {
        progress++;
        badStands.clear();
        refusals.clear();
        tries.clear();
        trouble = 0;
        unreachable = 0;
        idle = 0;
        if (stage != Stage.CLEAN_UP) {
            stage = Stage.DIG;
        }
    }

    /** Takes an item in hand. In creative mode it comes from nowhere. */
    private static boolean hold(Minecraft client, LocalPlayer player, ItemStack wanted) {
        Item item = wanted.getItem();
        Inventory inventory = player.getInventory();
        if (player.getAbilities().instabuild && slotOf(player, item) < 0) {
            int free = inventory.getFreeSlot();
            int slot = Inventory.isHotbarSlot(free) ? free : inventory.getSelectedSlot();
            ItemStack stack = new ItemStack(item);
            inventory.setItem(slot, stack);
            // The hotbar begins at 36 in the inventory menu.
            client.gameMode.handleCreativeModeItemAdd(stack, 36 + slot);
        }
        int slot = slotOf(player, item);
        if (slot >= 0) {
            Tools.hold(client, slot);
        }
        return player.getMainHandItem().is(item) && CraftingJob.isPlain(player.getMainHandItem());
    }

    // The end

    private void finish(Minecraft client, LocalPlayer player) {
        refresh(player);
        int left = left();
        StringBuilder text = new StringBuilder(left == 0 ? "Finished " + file + " at " + name + "."
                : "Built " + (total - left) + " of " + total + " blocks of " + file + " at " + name + ".");
        Map<Item, Integer> cannot = player.getAbilities().instabuild ? Map.of() : unavailable(player);
        if (!cannot.isEmpty()) {
            text.append(" I couldn't get ").append(list(cannot)).append(".");
        }
        List<BlockPos> stuck = missing.values().stream().flatMap(Set::stream).filter(p -> isCarried(player, p)).toList();
        if (!stuck.isEmpty()) {
            text.append(" I couldn't find a way to place ").append(stuck.size()).append(stuck.size() == 1 ? " block" : " blocks")
                    .append(", such as the ").append(blueprint.plan().get(stuck.get(0)).getBlock().getName().getString())
                    .append(" at ").append(stuck.get(0).toShortString()).append(".");
        }
        if (!turned.isEmpty()) {
            text.append(" ").append(turned.size()).append(turned.size() == 1 ? " block faces" : " blocks face").append(" another way than planned: ")
                    .append(turned.stream().limit(3).map(p -> blueprint.plan().get(p).getBlock().getName().getString() + " at " + p.toShortString())
                            .collect(Collectors.joining(", "))).append(turned.size() > 3 ? " and others." : ".");
        }
        scaffold.keySet().removeIf(p -> !isScaffold(player.level(), p));
        if (!scaffold.isEmpty()) {
            text.append(" I couldn't take away ").append(scaffold.size()).append(" of the blocks I stood on.");
        }
        if (player.getY() > waypoint.y() + SAFE_FALL + 1 && !player.getAbilities().instabuild) {
            text.append(" Mind the way down, I didn't find a safe one.");
        }
        if (!depot.isEmpty()) {
            text.append(" There are materials left in the chest at ").append(depot.chests().get(0).toShortString())
                    .append(depot.chests().size() > 1 ? " and the others." : ".");
        }
        if (left > 0) {
            text.append(" Use ").append(command).append(" to go on.");
            walker.stop(client, text.toString());
        } else {
            walker.done(client, text.toString());
        }
    }

    // Places to stand

    /** Looks for places from which one of some tasks can be done, a little at a time so that the game doesn't stutter. */
    private final class Scan {
        private final List<Task> tasks;
        private final Runnable otherwise;
        private final List<Stand> found = new ArrayList<>();
        /** Whether to look at places where the player would have to put up a block to stand on. */
        private boolean floating;
        private int next;

        Scan(List<Task> tasks, Runnable otherwise) {
            this.tasks = tasks.subList(0, Math.min(tasks.size(), SCAN_TASKS));
            this.otherwise = otherwise;
        }

        void advance(Minecraft client, LocalPlayer player) {
            long end = System.nanoTime() + SCAN_NANOS;
            WorldView view = walker.look(player);
            boolean canFloat = config.placing && helperBlock(player) != null;
            while (System.nanoTime() < end) {
                if (found.size() >= SCAN_STANDS || next >= tasks.size()) {
                    if (found.isEmpty() && !floating && canFloat) {
                        floating = true;
                        next = 0;
                        continue;
                    }
                    finish(client);
                    return;
                }
                look(player, view, tasks.get(next++));
            }
        }

        private void finish(Minecraft client) {
            scan = null;
            if (!found.isEmpty()) {
                trouble++;
                centering = 0;
                heading = found;
                idle = 0;
                walker.travel(client, new Target.Perch("a place to build from", new Goal.AnyOf(found.stream()
                        .map(s -> new Pos(s.feet.getX(), s.feet.getY(), s.feet.getZ())).distinct().toList())));
                return;
            }
            if (stage.ordinal() < Stage.COME_DOWN.ordinal() && clearLeaves(client.level, tasks)) {
                stage = Stage.DIG;
                return;
            }
            tasks.forEach(t -> putOff(t.pos));
            badStands.clear();
            otherwise.run();
        }

        private void look(LocalPlayer player, WorldView view, Task task) {
            int count = 0;
            BlockPos from = player.blockPosition();
            List<BlockPos> places = new ArrayList<>();
            for (BlockPos p : BlockPos.betweenClosed(task.pos.offset(-4, -5, -4), task.pos.offset(4, 4, 4))) {
                Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
                boolean solid = !floor.passable() && floor.top() > 0 && !floor.danger();
                if (badStands.contains(p) || !isFree(view, p) || !isFree(view, p.above())
                        || solid == floating || floating && !view.canPlace(p.getX(), p.getY() - 1, p.getZ())) {
                    continue;
                }
                places.add(p.immutable());
            }
            // From the outside if possible, or the player has to climb out in the end.
            places.sort(Comparator.comparing((BlockPos p) -> task.state != null && isInside(p) && p.getY() < task.pos.getY())
                    .thenComparingDouble(p -> p.distSqr(from)));
            for (BlockPos p : places) {
                double top = floating ? 1 : view.now(p.getX(), p.getY() - 1, p.getZ()).top();
                Vec3 feet = new Vec3(p.getX() + 0.5, p.getY() - 1 + top, p.getZ() + 0.5);
                if ((grounded || stage == Stage.CLEAN_UP) && !isWayDown(player.level(), p)) {
                    continue;
                }
                Stand stand = new Stand(p, feet.add(0, player.getEyeHeight(Pose.STANDING), 0),
                        player.getDimensions(Pose.STANDING).makeBoundingBox(feet));
                if (canDo(player, stand, task, false)) {
                    found.add(stand);
                    if (++count >= STANDS_PER_TASK) {
                        return;
                    }
                }
            }
        }

        private static boolean isFree(WorldView view, BlockPos p) {
            Cell cell = view.now(p.getX(), p.getY(), p.getZ());
            return cell.passable() && !cell.danger() && !cell.water();
        }
    }
}
