package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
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
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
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
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.BuildPlanner;
import pathwalker.core.Cell;
import pathwalker.core.Goal;
import pathwalker.core.GroupPlanner;
import pathwalker.core.Pos;
import pathwalker.core.SupplyPlanner;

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
    /** From this many blocks between the storage area and the site on, packing shulker boxes takes less time than another trip. */
    private static final int FAR_STORAGE = 40;
    private static final int MAX_CHESTS = 8;
    private static final int MAX_BATCH = 4 * 64;
    private static final int MAX_FAILURES = 3;
    private static final int PLACE_TICKS = 4;
    /** The same in a world of the player's own, where the answer is there on the next tick. */
    private static final int QUICK_TICKS = 2;
    private static final int AIM_TICKS = 2;
    /** Ticks after which it looks again before the click. */
    private static final int AIM_LASTS = 10;
    private static final int SNEAK_TICKS = 4;
    private static final int REFRESH_TICKS = 100;
    private static final int SIGN_TICKS = 40;
    private static final int MAX_TRIES = 5;
    private static final double CENTERED = 0.06;
    private static final int MAX_CENTERING = 20;
    /** From how far off the usual steering still gets the player nearer to the middle of a block. */
    private static final double ROUGH = 0.12;
    /** How often it starts over after coming down without anything new placed, before it ends with what it has. */
    private static final int MAX_STARTS_OVER = 3;
    /** How long to wait for the server to say what the player carries. */
    private static final int MAX_DOUBT = 100;
    /** Trips in a row that led to nothing. */
    private static final int MAX_TROUBLE = 40;
    private static final int STUCK = 4;
    /** How often to go to the same place while nothing gets done. */
    private static final int MAX_VISITS = 3;
    /** How often it may take away as many of the blocks it stood on as the building is high without fewer being left. Getting to the last few can take as many new ones every time. */
    private static final int MAX_IN_VAIN = 2;
    /** And at how many places it has to have done so twice, since a high building takes many blocks to climb on. */
    private static final int MAX_AGAIN = 6;
    /** Trips in a row after which there was no less left to do. */
    private static final int MAX_FRUITLESS = 40;
    /** Up to how far from each other blocks it stood on are taken away together. */
    private static final int HEAP_GAP = 2;
    /** How far from those it may put up others to get to them: as far as the player reaches. */
    private static final int BESIDE = 4;
    /** Trips in a row that may fail before it leaves those for later. */
    private static final int MAX_LOCAL_TROUBLE = 5;
    /** How many places to look at for a way to the ground. */
    private static final int EXIT_SEARCH = 6000;
    /** How often it may set aside what led to that and go on with something else. */
    private static final int MAX_SET_ASIDE = 5;
    private static final int MAX_IDLE = 100;
    private static final int MAX_DESCENTS = 6;
    private static final int MAX_CLEANUP = 80;
    private static final int MAX_REMOVALS = 3;
    private static final int MAX_OPENINGS = 3;
    private static final int MAX_REPAIRS = 3;
    /** How far from a block leaves are cleared when it can't be placed. */
    private static final int LEAVES = 2;
    /** How near an open spot has to be to take away a block to stand on through it. */
    private static final int OPENING = 3;
    /** How many of those it may take away for each that is there, since getting to one can take new ones. */
    private static final int MAX_BURIED = 2;
    private static final int REACH = 6;
    /** From how many blocks on to plan a layer beforehand. */
    private static final int WORTH_PLANNING = 4;
    /** After so many blocks that couldn't be placed as planned, the rest is planned again. */
    private static final int MANY_MISSES = 3;
    /** From how many different places something is tried by plan before it is left to improvising. */
    private static final int MAX_FAILED_STOPS = 4;
    /** With more blocks than this left in the layers that were planned, they are planned again before any higher ones. */
    private static final int MANY_LEFT = 40;
    /** From how many blocks on a building is so large that it cleans up on the way. */
    private static final int LARGE = 500;
    /** How many layers to plan together. With more there are too many ways to find a good one. */
    private static final int LAYERS_AT_ONCE = 2;
    /** How much to look for places to stand at a time. */
    private static final int SCAN_TASKS = 24;
    private static final int SCAN_STANDS = 60;
    private static final int STANDS_PER_TASK = 10;
    private static final long SCAN_NANOS = 8_000_000;
    private static final int MAX_SCAFFOLD = 64;
    private static final int HELPER_SEARCH = 4096;
    private static final int RETRY_AFTER = 12;
    /** How often that is doubled at most for something that keeps failing. */
    private static final int MAX_DELAY = 6;
    /** Chests may take a moment to show after a long trip. */
    private static final int LOOK_TICKS = 10;
    private static final int SAFE_FALL = 3;
    private static final int NAMES = 12;
    /** How often to go through everything together before going on with one thing after another. */
    private static final int MAX_ROUNDS = 2;
    private static final int MAX_DEPTH = 5;
    private static final int STACK = 64;
    private static final int SMELT_TICKS = 200;
    private static final int COAL_SMELTS = 8;
    /** For fewer items than this it isn't worth going to a furnace before all raw materials are there. */
    private static final int WORTH_LOADING = 8;
    private static final int SPARE_BLOCKS = 4;
    /** How many blocks to have ready to build against, when there is scaffolding to climb on. */
    private static final int FEW_BLOCKS = 8;
    /** How many times as much scaffolding to take from the chests as one tower needs. */
    private static final int TOWERS_AT_ONCE = 3;
    private static final int MAX_TOWERS = 24;
    /** How long to plan at a time, so that the game doesn't stutter. */
    private static final long PLAN_NANOS = 8_000_000;
    private static final List<Item> SCAFFOLDING = List.of(Items.DIRT, Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.ANDESITE,
            Items.DIORITE, Items.GRANITE, Items.NETHERRACK, Items.BLACKSTONE, Items.END_STONE);

    /** One thing to do: a block to place or, without a state, one to break. */
    private record Task(BlockPos pos, BlockState state, boolean loose, boolean helper) {
        static Task dig(BlockPos pos) {
            return new Task(pos, null, false, false);
        }
    }

    /**
     * Something that is being smelted while the player does other things.
     *
     * @param ready the time of the world when it should be done, if the furnace is never too far away to work
     */
    private record Load(BlockPos furnace, Item result, int count, long ready, int tries) { }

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
    /** Where the player keeps materials, or null. */
    private final Storage storage;
    /** At what progress the player last took as much along from there as fits. */
    private int progressAtLoad = -1;
    /** What could not be found from somewhere else, so that it is looked for from the site before giving up. */
    private final Set<Item> fromSite = new HashSet<>();
    private boolean returning;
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
    /** How many of those it may still take away before each layer. */
    private final Map<Integer, Integer> buriedLeft = new HashMap<>();
    /** What it stood on that was taken away, by the layer that came next then. When it is back before that layer is done, it is needed to get out. */
    private final Map<BlockPos, Integer> takenBefore = new HashMap<>();
    /** For each block that was put up to click on, the place of the building that it is there for. */
    private final Map<BlockPos, BlockPos> helperFor = new HashMap<>();
    /** Where the one goes that is being put up for a place, and all that have been tried for it. */
    private final Map<BlockPos, BlockPos> helperAt = new HashMap<>();
    private final Map<BlockPos, Set<BlockPos>> triedHelpers = new HashMap<>();
    /** What has to face a certain way and could not be placed like that from anywhere. */
    private final Set<BlockPos> awkward = new HashSet<>();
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
    /** At what progress to look for some again, when the building itself still took all the dirt or there was no room for it. */
    private int climbingFrom;
    /** What could not be found to climb on. */
    private final Set<Item> noClimbing = new HashSet<>();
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
    /** What everything that is lacking takes together, or null when that has to be worked out again. */
    private GroupPlanner<Item> group;
    /** How many of each raw material there have to be for it. */
    private final Map<Item, Integer> rawGoals = new LinkedHashMap<>();
    /** What is still to be smelted and then to be made. */
    private final Map<Item, Integer> toSmelt = new LinkedHashMap<>();
    private final Deque<GroupPlanner.Goal<Item>> toMake = new ArrayDeque<>();
    private final Set<Item> fetchedFor = new HashSet<>();
    private boolean planned;
    private boolean gathered;
    private int rounds;
    private String announced = "";
    private final List<Load> loads = new ArrayList<>();
    /** How many furnaces can be used at the same time. */
    private int maxLoads = Integer.MAX_VALUE;
    /** What can't be made before something comes out of a furnace or more materials are there. */
    private final Set<Object> blocked = new HashSet<>();
    /** What can be made now, as was just found out. */
    private Object ready;
    /** Whether there is nothing left to make until then. */
    private boolean waiting;
    /** What the things that are made after that take. */
    private final Set<Item> kept = new HashSet<>();
    private boolean toWorkshop;
    private boolean noWorkshop;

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
    /** Whether it is getting the blocks it stood on out of a room that has no way in, and whether that was tried. */
    private boolean breakingIn;
    private boolean brokeIn;
    private final Set<Refusal> refusals = new HashSet<>();
    /** How often it went to each place, or could not get there, since there was last less left to do than ever before. */
    private final Map<BlockPos, Integer> visits = new HashMap<>();
    private boolean arrived;
    private int leastLeft = Integer.MAX_VALUE;
    /** Trips since then. */
    private int fruitless;
    private int setAside;
    private final Map<BlockPos, Integer> tries = new HashMap<>();
    /** What could not be done, and at what progress to try it again. */
    private final Map<BlockPos, Integer> later = new HashMap<>();
    private final Map<BlockPos, Integer> putOffs = new HashMap<>();
    private int progress;
    private int progressAtRetry = -1;
    private int progressAtTake = -1;
    private int progressAtRoom = -1;
    /** When it last went down to unpack a shulker box there. */
    private int progressAtDescent = -1;
    private Task lastPlaced;
    private Item used;
    private int signPlaced = -SIGN_TICKS;
    private Task aimed;
    /** The plan for a layer, or null when there is none. */
    private SitePlan route;
    private int routeLayer = Integer.MIN_VALUE;
    /** How much was left to build when it was made. */
    private int leftAtRoute;
    private int routeAt;
    /** How many of those it was made for. */
    private int partsOfRoute;
    /** From where each kind of block can be placed, see {@link Placement#ways}. */
    private final Map<BlockState, int[]> ways = new HashMap<>();
    /** Whether it is about the blocks it stood on, after the building is done. */
    private boolean routeClears;
    /** What was planned but didn't work, and from where. Without a place, the player couldn't get there. */
    private final Set<Refusal> hopeless = new HashSet<>();
    private final Map<BlockPos, Integer> failedStops = new HashMap<>();
    /** Those that didn't work at the present stop. */
    private final Set<BlockPos> missed = new HashSet<>();
    private int misses, progressAtPlan, progressAtRoute;
    /** Ticks that it took to work it out. */
    private int planning;
    /** The highest layer that has been in a plan so far, and before the present one. */
    private Integer plannedTo, plannedBefore;
    /** After how much progress another plan may work out. */
    private int planAgainAt;
    /** Whether it has been to the place that comes next in the plan. */
    private boolean atStop;
    /** What couldn't be placed from where it was planned. */
    private final Set<BlockPos> skipped = new LinkedHashSet<>();
    /** Whether it has moved to the middle of that place. */
    private boolean centered;
    /** Where the player stood when it turned to look the right way, and when that was. */
    private BlockPos aimedFrom;
    private int aimedAt;
    private Task sneaking;
    private BlockPos digging;
    private int digTicks;
    private int digLimit;
    private int trouble;
    /** Trips in a row that didn't get there. */
    private int unreachable;
    /** Ticks in a row without a trip or anything done. */
    private int idle;
    private boolean creeping;
    /** Whether a shortage that has just turned up is real. */
    private final pathwalker.core.Doubt<Item> doubt = new pathwalker.core.Doubt<>(MAX_DOUBT);
    private int startsOver;
    /** Those in the way of the building, although not where it stands. */
    private final Set<BlockPos> leaves = new HashSet<>();
    private int cleanups;
    private boolean cleaning;
    /** The blocks it stood on that it is taking away now, all close to each other. */
    private Set<BlockPos> heap = Set.of();
    /** Those that it could not get rid of that way. */
    private final Set<BlockPos> notYet = new HashSet<>();
    /** Where it may put up others for that, or null for anywhere. */
    private Set<Long> columns;
    /** Whether it may also put them up elsewhere, for those that it can't get to in any other way. */
    private boolean spread;
    /** Blocks it stood on that it leaves where they are, since getting one always left another one behind. */
    private final Set<BlockPos> givenUp = new HashSet<>();
    /** How often each block to stand on was taken away in the end, since the way to one can take another. */
    private final Map<BlockPos, Integer> removals = new HashMap<>();
    /** Doors, gates and trapdoors that are open in the plan. They are placed closed and opened at the end. */
    private final List<BlockPos> openable = new ArrayList<>();
    private final Map<BlockPos, Integer> openings = new HashMap<>();
    private boolean opened;
    private boolean openedLast;
    private boolean sweptLast;
    /** The fewest blocks of its own that were left at any time while cleaning up. */
    private int fewest = Integer.MAX_VALUE;
    /** How many it took away since then. */
    private int inVain;
    /** Whether the way may have led through blocks of the building since the last look at what is missing. */
    private boolean brokeThrough;
    /** The blocks of the building that went for that. */
    private final Set<BlockPos> through = new LinkedHashSet<>();
    /** What the player was on the way to do. It is done before those are put back, or getting there was for nothing. */
    private List<Task> errand = List.of();
    /** How much was left to build when it last went through the building. Only when there is less may it do so again. */
    private int leftAtThrough = Integer.MAX_VALUE;
    private int repairs;
    private int descents;
    /** How often it didn't get down. */
    private int heldUp;
    /** Whether it has already tried once more without breaking anything since there was a way out after all. */
    private boolean foundExit;
    /** Whether to stand only where the player can get down from again. */
    private boolean grounded;
    /** Whether blocks high up may also be taken away from where there is only a bridge back. */
    private boolean daring;
    private int centering;
    private int pause;

    // Scaffolding
    private final Towers towers;
    /** Where one is being put up, or null. */
    private BlockPos raising;
    /** How many blocks high it is to be. */
    private int raisingTo;
    private int raisingTries;
    private int raisingMoves;
    private int raised;
    /** The one that is taken down, since its scaffolding is needed elsewhere, or null. */
    private BlockPos toppling;
    /** What that is for, and how high. */
    private BlockPos next;
    private int nextHeight;
    /** The highest layer that a tower was put up for. */
    private int towerLayer = Integer.MIN_VALUE;
    private int towersPut;
    private final Set<BlockPos> badTowers = new HashSet<>();
    /** What was left to build when the last one was put up for want of a place to stand, and how many of those were no help. */
    private int leftAtTower;
    private int useless;
    /** At what progress to use scaffolding alone again, after there was no way without other blocks. */
    private int sparingFrom;
    private boolean sparing;

    /**
     * @param storage where the player keeps materials, or null
     * @param command what the player can type to go on
     */
    SchematicJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, String file, Blueprint blueprint,
                 int degrees, String name, Waypoints.Waypoint waypoint, Storage storage, String command) {
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.recipes = recipes;
        this.file = file;
        this.blueprint = blueprint;
        blueprint.plan().forEach((p, state) -> {
            if (isOpenable(state)) {
                openable.add(p);
            }
        });
        walker.leaveOpen(openable);
        this.key = file + " " + waypoint + " " + degrees;
        this.name = name;
        this.waypoint = waypoint;
        this.command = command;
        this.storage = storage;
        this.depot = new Depot(walker, config);
        depot.keep(need::containsKey);
        // What it breaks high up may fall all the way down.
        this.pickup = new Pickup(walker, Pickup.RADIUS, blueprint.height(), item -> true);
        this.towers = new Towers(blueprint, waypoint.y(), MARGIN, scaffold.keySet());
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
                if ((Scaffold.isSolid(state.getBlock()) || state.is(Blocks.SCAFFOLDING)) && !blueprint.fills(p)) {
                    scaffold.put(p, state.getBlock());
                }
            }
            extras.chests().stream().filter(p -> level.getBlockState(p).is(Blocks.CHEST))
                    .forEach(p -> depot.add(Chests.at(level, p), false));
            extras.furnaces().forEach(f -> loads.add(new Load(new BlockPos(f.x(), f.y(), f.z()), BuiltInRegistries.ITEM.getValue(Identifier.parse(f.item())),
                    f.count(), f.ready(), 0)));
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

    private final Map<Item, Boolean> spares = new HashMap<>();
    private int spareTick = -1;

    @Override
    public boolean mayBreak(BlockPos p) {
        Level level = Minecraft.getInstance().level;
        BlockState state = level.getBlockState(p);
        if (scaffold.containsKey(p) || wrong.contains(p)) {
            return true;
        }
        if (blueprint.fills(p)) {
            // Only an answer. Every search and every look at the ground asks this, also for blocks that stay.
            return relaxed && !state.hasBlockEntity() && (dropsItself(state) || desperate && (stage.ordinal() >= Stage.COME_DOWN.ordinal() || hasSpare(state)));
        }
        return isWild(level, p);
    }

    @Override
    public Zone still() {
        LocalPlayer player = Minecraft.getInstance().player;
        Level level = player.level();
        Set<BlockPos> put = Set.copyOf(scaffold.keySet()), bad = Set.copyOf(wrong);
        List<Waypoints.Waypoint> areas = List.copyOf(waypoints.protecting(Minecraft.getInstance()));
        boolean open = relaxed, any = stage.ordinal() >= Stage.COME_DOWN.ordinal(), ground = grounded, dares = daring, none = sparing && !heading.isEmpty();
        // Only this last resort asks about them, and counting takes a while.
        Set<Item> spare = !open || !desperate || any ? Set.of() : blueprint.plan().values().stream().map(s -> s.getBlock().asItem()).distinct()
                .filter(i -> have(player, i) > need.getOrDefault(i, 0)).collect(Collectors.toUnmodifiableSet());
        boolean last = desperate;
        Set<Long> beside = stage == Stage.CLEAN_UP ? columns : null;
        return new Zone() {
            @Override
            public boolean contains(int x, int z) {
                return SchematicJob.this.contains(x, z);
            }

            @Override
            public boolean contains(BlockPos p) {
                return SchematicJob.this.contains(p);
            }

            @Override
            public boolean mayBreak(BlockPos p) {
                BlockState state = level.getBlockState(p);
                if (put.contains(p) || bad.contains(p)) {
                    return true;
                }
                if (blueprint.fills(p)) {
                    return open && !state.hasBlockEntity() && (dropsItself(state) || last && (any || spare.contains(state.getBlock().asItem())));
                }
                return isWildLeaf(state) && areas.stream().noneMatch(w -> w.protects(p.getX(), p.getZ()));
            }

            @Override
            public boolean mayPlace(BlockPos p) {
                return !none && !blueprint.fills(p) && (beside == null || isBeside(level, beside, p, put::contains)) && (!ground || isWayDown(level, p, put::contains, dares) || canPillar(level, p.above()));
            }

            @Override
            public Zone still() {
                return this;
            }
        };
    }

    @Override
    public void digging(BlockPos p) {
        if (part != null) {
            part.digging(p);
        }
        if (blueprint.fills(p) && !scaffold.containsKey(p) && !wrong.contains(p) && !p.equals(digging)) {
            // A part of the building goes to get through. It is put back when the player is where they were going.
            brokeThrough = true;
            if (through.add(p.immutable())) {
                PathwalkerClient.LOGGER.info("Digs through the building at {}, stage {}, layer {}, {} left", p.toShortString(), stage, layer, left());
            }
        }
    }

    /** Whether these are leaves of a tree that nobody has claimed. */
    private boolean isWild(Level level, BlockPos p) {
        return isWildLeaf(level.getBlockState(p))
                && waypoints.protecting(Minecraft.getInstance()).stream().noneMatch(w -> w.protects(p.getX(), p.getZ()));
    }

    private static boolean isWildLeaf(BlockState state) {
        return state.is(BlockTags.LEAVES) && !state.getValueOrElse(LeavesBlock.PERSISTENT, false);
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

    /**
     * Whether there is one more of this block, carried or in the chests, than the building still needs. A block that breaks without
     * dropping anything is gone for good, so without one to put in its place the building would only end
     * a block short somewhere else.
     */
    private boolean hasSpare(BlockState state) {
        LocalPlayer player = Minecraft.getInstance().player;
        Item item = state.getBlock().asItem();
        if (spareTick != player.tickCount) {
            spareTick = player.tickCount;
            spares.clear();
        }
        return spares.computeIfAbsent(item, i -> have(player, i) > need.getOrDefault(i, 0));
    }

    private static boolean dropsItself(BlockState state) {
        // How many slabs come out depends on whether there are two.
        return (state.getBlock() instanceof SlabBlock || Drops.of(state.getBlock()) == state.getBlock().asItem()) && Tools.canHarvest(Minecraft.getInstance().player, state);
    }

    @Override
    public boolean mayLeap() {
        // It would have to put up a bridge to get back. And high up on the site a jump that falls short hurts, while a block to walk on costs next to nothing.
        return stage != Stage.CLEAN_UP && heading.isEmpty();
    }

    @Override
    public boolean mayPlace(BlockPos p) {
        Level level = Minecraft.getInstance().level;
        return !(sparing && !heading.isEmpty()) && !blueprint.fills(p) && (stage != Stage.CLEAN_UP || columns == null || isBeside(level, columns, p, scaffold::containsKey)) && (!grounded || isWayDown(level, p) || canPillar(level, p.above()));
    }

    @Override
    public void placed(BlockPos pos) {
        // On the way to a place to build from, it may lead a little around the site.
        if (contains(pos) || part == null && !heading.isEmpty()) {
            scaffold.put(pos.immutable(), Minecraft.getInstance().level.getBlockState(pos).getBlock());
        }
    }

    private boolean isScaffold(Level level, BlockPos p) {
        return scaffold.containsKey(p) && Scaffold.isSolid(level.getBlockState(p).getBlock());
    }

    private boolean isLeftover(Level level, BlockPos p) {
        return isScaffold(level, p) && !givenUp.contains(p);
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
        if (item == Items.DIRT && need.containsKey(item) && !(waiting && kept.contains(item))) {
            // What is more than the ground of the building takes is for climbing.
            return Math.max(need.get(item), part != null ? part.reserved(item) : 0);
        }
        return need.containsKey(item) || waiting && kept.contains(item) ? Integer.MAX_VALUE : part != null ? part.reserved(item) : 0;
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
        } else if (storage != null && storage.isVisiting()) {
            storage.failed();
        } else if (toWorkshop) {
            toWorkshop = false;
            noWorkshop = true;
        } else if (picking) {
            pickup.failed();
        } else if (!heading.isEmpty()) {
            if (sparing) {
                // Then with blocks to climb on.
                sparingFrom = progress + RETRY_AFTER;
            } else {
                heading.forEach(s -> {
                    badStands.add(s.feet);
                    visits.merge(s.feet, 1, Integer::sum);
                });
                unreachable++;
                heldUp += stage == Stage.COME_DOWN ? 1 : 0;
            }
            heading = List.of();
        } else {
            stop(Minecraft.getInstance(), reason);
        }
    }

    @Override
    public String title() {
        return "building " + file + " at " + name;
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        closeSign(client);
        if (part == null ? !depot.pause() : !part.pause(client, player)) {
            return false;
        }
        if (lastPlaced != null) {
            // Whether it is there shows a little later. A block to stand on has to be remembered, or it would stay.
            if (pause > 0) {
                return false;
            }
            check(player);
        }
        save();
        return true;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        depot.resume();
        if (part != null) {
            part.resume(client, player);
        }
        dirty = true;
        onTheWay = false;
        // The player looks somewhere else now.
        aimed = null;
        sneaking = null;
    }

    @Override
    public void close() {
        dropPlan();
        if (part != null) {
            part.close();
        }
        depot.close();
        save();
        if (Minecraft.getInstance().player != null) {
            loads.forEach(load -> Walker.say(Minecraft.getInstance(), "There are " + load.count + " " + Recipes.name(load.result) + " in the furnace at "
                    + load.furnace.toShortString() + ". I'll get them when you go on."));
        }
    }

    private void save() {
        Minecraft client = Minecraft.getInstance();
        if (!surveyed.isEmpty() && client.level != null) {
            Builds.save(client, key, depot.chests(), scaffold.keySet(), loads.stream().map(l -> new Builds.Furnace(l.furnace.getX(),
                    l.furnace.getY(), l.furnace.getZ(), BuiltInRegistries.ITEM.getKey(l.result).toString(), l.count, l.ready)).toList());
        }
    }

    private void stop(Minecraft client, String reason) {
        PathwalkerClient.LOGGER.info("Stopped building at {}: stage {}, layer {}, trouble {}, {} bad places to stand, {} missing, "
                + "{} in the way, {} blocks to stand on", client.player.position(), stage, layer, trouble, badStands.size(),
                left(), wrong.size(), scaffold.size());
        walker.stop(client, "Stopped building. " + reason + " Use " + command + " to go on.");
    }

    private final Map<String, Integer> whys = new java.util.TreeMap<>();

    private void why(String what) {
        if (Lag.DEBUG) {
            whys.merge(what, 1, Integer::sum);
        }
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        ticks++;
        closeSign(client);
        if (part != null) {
            why("part");
            part.work(client, player);
            return;
        }
        if (depot.isBusy()) {
            why("chest");
            walker.stay(client, player);
            if (!depot.work(client, player)) {
                walker.handOver(client, "Stopped because the " + depot.using() + " was closed. Use " + command + " to go on.");
            }
            // The chest may have been far from the site.
            onTheWay = false;
            return;
        }
        if (digging != null) {
            why("dig");
            dig(client, player);
            return;
        }
        walker.rest(client);
        Walker.press(client.options.keyShift, sneaking != null);
        if (pause > 0) {
            why("pause");
            pause--;
            return;
        }
        if (lastPlaced != null) {
            check(player);
        }
        if (scan != null) {
            why("scan");
            scan.advance(client, player);
            return;
        }
        if (picking || !pickup.isEmpty()) {
            why("pickup");
            picking = pickup.travel(client, player);
            if (!picking) {
                pickup.clear();
            }
            return;
        }
        if (dirty || ticks - refreshed > REFRESH_TICKS && heading.isEmpty()) {
            refresh(player);
        }
        if (storage != null && storage.isVisiting()) {
            visitStorage(client, player);
            return;
        }
        if (!loads.isEmpty() && !player.getAbilities().instabuild && raising == null && toppling == null && next == null && tendFurnace(client, player)) {
            return;
        }
        if (returning) {
            if (!isNear(player)) {
                goThere(client);
                return;
            }
            returning = false;
            onTheWay = false;
        }
        if (!isNear(player) && (surveyed.isEmpty() || !isGatheringLeft(player) && !isInspecting())) {
            if (!surveyed.isEmpty() && loadUp(player)) {
                return;
            }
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
        // What it dug out on the way here lies around, so nothing has to be gathered for that.
        boolean open = brokeThrough && stage.ordinal() < Stage.COME_DOWN.ordinal();
        if (!open && !player.getAbilities().instabuild && !prepare(client, player)) {
            return;
        }
        why(walker.active() ? "walk" : "build");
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
        return carried(player, item) + depot.count(item) + coming(item);
    }

    /** How many of it are in furnaces. */
    private int coming(Item item) {
        return loads.stream().filter(l -> l.result == item).mapToInt(Load::count).sum();
    }

    private static int carried(LocalPlayer player, Item item) {
        Map<Item, Integer> carried = CraftingJob.carried(player);
        return carried.getOrDefault(item, 0) + (item == Items.DIRT ? carried.getOrDefault(Items.GRASS_BLOCK, 0) : 0);
    }

    /** Whether the player is in the storage area and it isn't clear yet what is lacking. */
    private boolean isInspecting() {
        return storage != null && storage.isDone() && (toInspect == null || !toInspect.isEmpty());
    }

    private void visitStorage(Minecraft client, LocalPlayer player) {
        onTheWay = false;
        switch (storage.visit(client, player)) {
            case BUSY -> { }
            case FAILED -> Walker.say(client, "I can't get to " + storage.name() + ", so I go on without what is stored there.", ChatFormatting.YELLOW);
            case FOUND -> {
                depot.addStorage(storage.chests());
                if (storage.chests().isEmpty()) {
                    Walker.say(client, "There are no chests, barrels or shulker boxes around " + storage.name() + ".", ChatFormatting.YELLOW);
                } else {
                    Status.step(client, "Looking for materials in the chests around " + storage.name());
                    depot.look(() -> shortfall(player).isEmpty() && !lacksScaffolding(player, true));
                }
            }
        }
    }

    /** Before leaving the storage area, takes along as much as fits. False when there is nothing more to take. */
    private boolean loadUp(LocalPlayer player) {
        if (storage == null || player.getAbilities().instabuild || !storage.isNear(player) || progressAtLoad == progress || freeSlots(player) < SPARE_SLOTS) {
            return false;
        }
        progressAtLoad = progress;
        return fetch(player);
    }

    private boolean isGatheringLeft(LocalPlayer player) {
        return !player.getAbilities().instabuild && !waiting && toInspect != null && toInspect.isEmpty()
                && shortfall(player).keySet().stream().anyMatch(i -> !unavailable.containsKey(i))
                && (!isCrammed(player) || depot.hasStorage());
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
        if (!doubt.isSure(lacking, Refused.answers, () -> Refused.ask(player))) {
            // It may only be the inventory on screen running behind. Going to gather it again would be wrong.
            return false;
        }
        if (!lacking.isEmpty() && depot.unknown() > 0) {
            Status.step(client, "Looking for materials in the chests around " + name);
            depot.look(() -> shortfall(player).isEmpty());
            return false;
        }
        boolean building = stage.ordinal() < Stage.COME_DOWN.ordinal();
        if (building && depot.unknown() > 0 && lacksScaffolding(player, true)) {
            Status.step(client, "Looking for scaffolding in the chests around " + name);
            depot.look(() -> !lacksScaffolding(player, true));
            return false;
        }
        if (depot.closed() > closedChests) {
            int more = depot.closed() - closedChests;
            closedChests = depot.closed();
            Walker.say(client, "I couldn't get to or open " + more + (more == 1 ? " chest or barrel." : " chests or barrels."));
        }
        if ((!lacking.isEmpty() || building && lacksScaffolding(player, true)) && storage != null && !storage.isDone()) {
            visitStorage(client, player);
            return false;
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
        if (!lacking.isEmpty() && !waiting) {
            if (rounds <= MAX_ROUNDS && !planGroup(player, lacking)) {
                return false;
            }
            Map<Item, Integer> raw = rawLacking(player);
            if (needsChests(client, player, slots(raw) > slots(lacking) ? raw : lacking) || !supplied && isCrammed(player) && makeRoom(client, player)) {
                return false;
            }
            if (rounds > MAX_ROUNDS) {
                gather(client, player, lacking);
            } else if (!raw.isEmpty()) {
                if (!loadEarly(client, player)) {
                    gatherRaw(client, player, raw);
                }
            } else if (gathered) {
                // Some of it may have been used up for tools, or something else has to do.
                group = null;
            } else {
                makeAll(client, player, lacking);
            }
            return false;
        }
        if (lacksScaffolding(player, false) && !lacksScaffolding(player, true) && freeSlots(player) > 0 && fetch(player)) {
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
                        + "If you have them, put them in your inventory" + (storage != null ? " or a chest or barrel around " + storage.name() : waypoint.isProtecting() ? " or a chest or barrel in the protected area" : "")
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
        return new SupplyJob(walker, config, waypoints, recipes, item, amount, this::isAway, workshop(), reason -> {
                    boolean busy = !loads.isEmpty() && SmeltingJob.NO_FURNACE.equals(reason);
                    if (!busy && storage != null && storage.dropped(reason)) {
                        // It is tried again with others, which may take more materials.
                        finishPart();
                    } else {
                        then.accept(reason);
                    }
                });
    }

    /** Where to make things: at the furnaces that aren't at work for this building yet. */
    private Storage.Workshop workshop() {
        if (storage == null) {
            return Storage.Workshop.ANY;
        }
        Storage.Workshop all = storage.workshop();
        Set<BlockPos> furnaces = new HashSet<>(all.furnaces());
        loads.forEach(l -> furnaces.remove(l.furnace));
        return new Storage.Workshop(all.tables(), furnaces, all.newFurnace());
    }

    // Everything together: first the raw materials, then what is made of them

    /** Works out what all that is lacking takes. False while that isn't finished. */
    private boolean planGroup(LocalPlayer player, Map<Item, Integer> lacking) {
        if (group == null) {
            Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), this::isAway);
            Map<Item, Integer> spare = depot.contents();
            CraftingJob.carried(player).forEach((item, count) -> spare.merge(item, count, Integer::sum));
            loads.forEach(l -> spare.merge(l.result, l.count, Integer::sum));
            need.forEach((item, count) -> spare.computeIfPresent(item, (i, there) -> there > count ? there - count : null));
            SupplyJob any = supply(Items.CRAFTING_TABLE, 1, null);
            boolean hasTable = any.hasTable(player), hasFurnace = any.hasFurnace(player);
            group = new GroupPlanner<>((item, amount, carried, made) -> {
                Set<Item> tools = new HashSet<>(made);
                tools.addAll(spare.keySet());
                return SupplyJob.planner(recipes, sources, Set.of(), tools).plan(item, amount, carried,
                        hasTable || made.contains(Items.CRAFTING_TABLE), hasFurnace || made.contains(Items.FURNACE));
            }, spare);
            Map<Item, Integer> direct = new LinkedHashMap<>(lacking);
            direct.keySet().removeIf(item -> sources.cost(item) == Double.POSITIVE_INFINITY);
            direct.forEach(group::gather);
            // The tools for those come first, since they do for the rest as well.
            direct.keySet().stream().filter(item -> sources.toolAmong(item, spare.keySet()) == null).map(sources::toolFor)
                    .filter(Objects::nonNull).distinct().forEach(tool -> group.make(tool, 1));
            Set<Item> made = new LinkedHashSet<>(lacking.keySet());
            made.removeAll(direct.keySet());
            partsLast(made).forEach(item -> group.make(item, lacking.get(item)));
            planned = false;
            rawGoals.clear();
            toSmelt.clear();
            toMake.clear();
            fetchedFor.clear();
            blocked.clear();
            ready = null;
            gathered = false;
        }
        long end = System.nanoTime() + PLAN_NANOS;
        while (!group.isDone()) {
            if (System.nanoTime() > end) {
                return false;
            }
            group.advance();
        }
        if (!planned) {
            planned = true;
            PathwalkerClient.LOGGER.info("Planned {} lacking things {}: gather {}, smelt {}, make {}", lacking.size(), lacking, group.gather(), group.smelt(),
                    group.goals().stream().map(g -> g.amount() + " " + g.item() + " of " + g.used()).toList());
            group.gather().forEach((item, count) -> rawGoals.put(item, count + have(player, item)));
            toSmelt.putAll(group.smelt());
            toMake.addAll(group.goals());
        }
        return true;
    }

    /** Puts what others are made of after those, so that it isn't used up again once it is there. */
    private List<Item> partsLast(Set<Item> items) {
        Map<Item, Integer> ranks = new HashMap<>();
        // A few times over, since parts are made of parts. Some things can be turned into each other, so it has to end.
        for (int i = 0; i < MAX_DEPTH; i++) {
            for (Item item : items) {
                int next = ranks.getOrDefault(item, 0) + 1;
                Stream.concat(recipes.crafting(item).stream().flatMap(r -> r.parts().stream()), recipes.smelting(item).stream().map(SupplyPlanner.Smelting::input))
                        .flatMap(p -> p.options().stream()).distinct().filter(p -> p != item && items.contains(p))
                        .forEach(p -> ranks.merge(p, Math.min(next, MAX_DEPTH), Math::max));
            }
        }
        return items.stream().sorted(Comparator.comparingInt(item -> ranks.getOrDefault(item, 0))).toList();
    }

    private Map<Item, Integer> rawLacking(LocalPlayer player) {
        Map<Item, Integer> raw = new LinkedHashMap<>();
        rawGoals.forEach((item, count) -> {
            int more = count - have(player, item);
            if (more > 0) {
                raw.put(item, more);
            }
        });
        return raw;
    }

    /** Gets all there is to get of one raw material. */
    private void gatherRaw(Minecraft client, LocalPlayer player, Map<Item, Integer> raw) {
        gathered = true;
        String text = list(raw);
        if (announced.isEmpty() && !toMake.isEmpty()) {
            announced = text;
            Walker.say(client, "First I'll get all the raw materials: " + text + ". Then I'll make everything else.");
        }
        Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), this::isAway);
        // What takes no tool comes first, since the tools may be made of it. Then what goes into a furnace, so that it can begin.
        Set<Item> smelted = smelted();
        Item item = raw.keySet().stream().min(Comparator.comparing((Item i) -> !sources.isReady(i)).thenComparing(i -> !smelted.contains(i)).thenComparingDouble(sources::cost)).orElseThrow();
        if (sources.cost(item) == Double.POSITIVE_INFINITY) {
            // It can't be had any more.
            rawGoals.remove(item);
            return;
        }
        // A few of these may be placed on the way, to climb on.
        gather(client, player, sources, item, raw.get(item) + (SCAFFOLDING.contains(item) && !toMake.isEmpty() ? SPARE_BLOCKS : 0));
    }

    /** Smelts and crafts, once all raw materials are there: things of the same material one after another. */
    private void makeAll(Minecraft client, LocalPlayer player, Map<Item, Integer> lacking) {
        toMake.removeIf(g -> lacking.getOrDefault(g.item(), 0) <= 0);
        Item smelt = nextToSmelt();
        GroupPlanner.Goal<Item> goal = smelt != null ? null : toMake.stream().filter(g -> !blocked.contains(g)).findFirst().orElse(null);
        if (smelt == null && goal == null) {
            if (loads.isEmpty()) {
                group = null;
                rounds++;
            } else {
                waiting = true;
                kept.clear();
                kept.addAll(smelted());
                toMake.forEach(g -> kept.addAll(g.used().keySet()));
            }
            return;
        }
        int amount = smelt != null ? portion(smelt) : Math.min(goal.amount(), lacking.get(goal.item()));
        if (!loads.isEmpty() && !isReady(player, smelt != null ? smelt : goal, smelt != null ? smelt : goal.item(), amount)) {
            return;
        }
        if (goToWorkshop(client, player, "I have the raw materials. Going to " + (storage == null ? "" : storage.name()) + " to make the rest.")) {
            return;
        }
        if (smelt != null) {
            load(client, player, smelt);
            return;
        }
        if (fetchedFor.add(goal.base()) && fetchForGroup(player, goal.base())) {
            return;
        }
        make(client, player, goal.item(), Math.min(amount, MAX_BATCH), null, (made, reason) -> {
            if (reason != null) {
                toMake.remove(goal);
            }
        });
    }

    /** Goes to the storage area if things are to be made there. False when the player is there, or can't get there. */
    private boolean goToWorkshop(Minecraft client, LocalPlayer player, String news) {
        if (storage == null || !storage.isFound() || noWorkshop || storage.isNear(player)) {
            toWorkshop = false;
            return false;
        }
        if (toWorkshop) {
            noWorkshop = true;
        } else {
            Walker.say(client, news);
            storage.goBack(client);
        }
        toWorkshop = !toWorkshop;
        return true;
    }

    // Furnaces that work while the player does something else

    /** What goes into furnaces, and what may keep them burning. */
    private Set<Item> smelted() {
        Set<Item> items = new HashSet<>();
        if (!toSmelt.isEmpty()) {
            items.addAll(List.of(Items.COAL, Items.CHARCOAL));
        }
        toSmelt.keySet().forEach(item -> recipes.smelting(item).forEach(s -> items.addAll(s.input().options())));
        return items;
    }

    private int freeFurnaces() {
        return Math.min(storage == null ? 1 : Math.max(1, storage.workshop().furnaces().size()), maxLoads) - loads.size();
    }

    /** How many of it to put into one furnace, so that all that are free get some. One coal is enough for eight. */
    private int portion(Item item) {
        int all = toSmelt.get(item), each = (all - 1) / Math.max(1, freeFurnaces()) + 1;
        return Math.min(all, Math.min(STACK, (each + COAL_SMELTS - 1) / COAL_SMELTS * COAL_SMELTS));
    }

    /** What to put into a furnace next, or null when there is nothing or no furnace is free. */
    private Item nextToSmelt() {
        return freeFurnaces() <= 0 ? null : toSmelt.keySet().stream().filter(i -> !blocked.contains(i)).findFirst().orElse(null);
    }

    /** Whether something can be made at once. Looks at one thing at a time, since that takes a moment. */
    private boolean isReady(LocalPlayer player, Object thing, Item item, int amount) {
        if (thing.equals(ready)) {
            return true;
        }
        if (supply(item, amount, null).isReady(player, spare(player))) {
            ready = thing;
        } else {
            blocked.add(thing);
        }
        return false;
    }

    /** Fills a furnace before all raw materials are there. False when there is nothing to put into one yet. */
    private boolean loadEarly(Minecraft client, LocalPlayer player) {
        Item item = nextToSmelt();
        if (item == null) {
            return false;
        }
        int amount = portion(item);
        if (toSmelt.get(item) < WORTH_LOADING) {
            blocked.add(item);
        } else if (isReady(player, item, item, amount) && !goToWorkshop(client, player, "Going to " + (storage == null ? "" : storage.name())
                + " to smelt " + Recipes.name(item) + " while I get the rest.")) {
            load(client, player, item);
        }
        return true;
    }

    /** Puts something into a furnace and leaves it there. */
    private void load(Minecraft client, LocalPlayer player, Item item) {
        int before = loads.size(), all = toSmelt.get(item);
        make(client, player, item, portion(item), load -> {
            loads.add(new Load(load.furnace(), load.result(), load.count(), client.level.getGameTime() + (long) SMELT_TICKS * load.count(), 0));
            save();
        }, (made, reason) -> {
            int loaded = loads.size() > before ? loads.get(before).count : made;
            if (loads.size() > before && !rawLacking(client.player).isEmpty()) {
                // What it took doesn't have to be found again.
                group = null;
            }
            if (reason != null && before > 0) {
                // The others are taken, so this one has to wait for them.
                maxLoads = before;
            } else if (reason != null || loaded >= all) {
                // If something went wrong, it is tried again for each thing that needs it.
                toSmelt.remove(item);
            } else {
                toSmelt.put(item, all - loaded);
            }
        });
    }

    /** Goes back to a furnace that is done, or to wait for one if there is nothing else to do. */
    private boolean tendFurnace(Minecraft client, LocalPlayer player) {
        Load first = loads.stream().min(Comparator.comparingLong(Load::ready)).orElseThrow();
        if (first.ready <= player.level().getGameTime()) {
            collect(client, player, first, CollectJob.Mode.FINISHED);
            return true;
        }
        if ((waiting || shortfall(player).keySet().stream().allMatch(unavailable::containsKey)) && !canBuildMeanwhile(player, first)) {
            collect(client, player, first, CollectJob.Mode.WAIT);
            return true;
        }
        return false;
    }

    /** Whether there is something to build before the first one of the blocks that are still to come. */
    private boolean canBuildMeanwhile(LocalPlayer player, Load load) {
        // Farther away than this the furnace would stand still.
        int range = player.level() instanceof ClientLevel level ? level.getServerSimulationDistance() - 1 : 0;
        if (Math.max(Math.abs((load.furnace.getX() >> 4) - (waypoint.x() >> 4)), Math.abs((load.furnace.getZ() >> 4) - (waypoint.z() >> 4))) > range) {
            return false;
        }
        if (!wrong.isEmpty()) {
            return true;
        }
        for (Set<BlockPos> row : missing.values()) {
            if (row.stream().anyMatch(p -> isCarried(player, p) || depot.count(material(player, p)) > 0)) {
                return true;
            }
            if (row.stream().anyMatch(p -> isAwaited(player, p))) {
                return false;
            }
        }
        return true;
    }

    /** Whether the block for this place comes out of a furnace or is made of something that does. */
    private boolean isAwaited(LocalPlayer player, BlockPos p) {
        Item item = material(player, p);
        return !loads.isEmpty() && !isCarried(player, p) && depot.count(item) == 0 && (coming(item) > 0 || waiting && !unavailable.containsKey(item));
    }

    private void collect(Minecraft client, LocalPlayer player, Load load, CollectJob.Mode mode) {
        if (freeSlots(player) == 0 && makeRoom(client, player)) {
            return;
        }
        heading = List.of();
        Status.step(client, mode == CollectJob.Mode.WAIT ? "Waiting for the " + Recipes.name(load.result) + " in the furnace"
                : "Getting the " + Recipes.name(load.result) + " out of the furnace");
        part = new CollectJob(walker, load.furnace, load.result, mode, (got, left, reason) -> {
            finishPart();
            if (CollectJob.CLOSED.equals(reason)) {
                walker.handOver(client, "Stopped because the furnace was closed. Use " + command + " to go on.");
                return;
            }
            loads.remove(load);
            if (CollectJob.FULL.equals(reason)) {
                full = true;
                left = load.count;
            }
            if (reason != null && load.tries < MAX_FAILURES) {
                // Another try after a while.
                loads.add(new Load(load.furnace, load.result, load.count, client.level.getGameTime() + SMELT_TICKS, load.tries + 1));
            } else if (left > 0) {
                loads.add(new Load(load.furnace, load.result, left, client.level.getGameTime() + (long) SMELT_TICKS * left, 0));
            }
            if (reason != null && load.tries >= MAX_FAILURES) {
                Walker.say(client, "I couldn't get the " + Recipes.name(load.result) + " out of the furnace at " + load.furnace.toShortString() + ".",
                        ChatFormatting.YELLOW);
            }
            if (got + left < load.count && reason == null || load.tries >= MAX_FAILURES) {
                // Some of it is gone and has to be made again.
                group = null;
            }
            waiting = false;
            maxLoads = Integer.MAX_VALUE;
            if (stage.ordinal() > Stage.LAYER.ordinal() && got > 0 && need.containsKey(load.result)) {
                stage = Stage.DIG;
                later.clear();
            }
            save();
        });
    }

    /** Takes everything out of the chests that is needed for the things of one material, if it fits. False if there is nothing to take. */
    private boolean fetchForGroup(LocalPlayer player, Item base) {
        Map<Item, Integer> spare = spare(player), carried = CraftingJob.carried(player), wanted = new LinkedHashMap<>(), more = new LinkedHashMap<>();
        toMake.stream().filter(g -> g.base() == base).forEach(g -> g.used().forEach((item, count) -> wanted.merge(item, count, Integer::sum)));
        wanted.replaceAll((item, count) -> Math.min(count, carried.getOrDefault(item, 0) + spare.getOrDefault(item, 0)));
        wanted.forEach((item, count) -> {
            if (count > carried.getOrDefault(item, 0)) {
                more.put(item, count - carried.getOrDefault(item, 0));
            }
        });
        if (more.isEmpty() || slots(more) > freeSlots(player) - 2 * SPARE_SLOTS) {
            return false;
        }
        wanted.keySet().retainAll(more.keySet());
        supplied = true;
        depot.take(wanted);
        return true;
    }

    /** One after another: the way it is done when that doesn't work out. */
    private void gather(Minecraft client, LocalPlayer player, Map<Item, Integer> lacking) {
        Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), this::isAway);
        // What is made of other things comes first, since that may use up some of those.
        Item item = lacking.keySet().stream().filter(i -> sources.cost(i) == Double.POSITIVE_INFINITY).findFirst()
                .orElseGet(() -> lacking.keySet().stream().min(Comparator.comparingDouble(sources::cost)).orElseThrow());
        if (sources.cost(item) < Double.POSITIVE_INFINITY) {
            gather(client, player, sources, item, lacking.get(item));
            return;
        }
        make(client, player, item, Math.min(lacking.get(item), MAX_BATCH), null, (made, reason) -> {
            if (made > 0) {
                failures.remove(item);
            }
            if (reason != null && failures.merge(item, 1, Integer::sum) >= (full ? MAX_FAILURES : made > 0 ? 2 : 1)) {
                giveUp(client, item, reason);
            }
        });
    }

    private int room(LocalPlayer player) {
        return Math.max(1, freeSlots(player) - SPARE_SLOTS);
    }

    /** Gets a raw material, or first the tool for it. */
    private void gather(Minecraft client, LocalPlayer player, Sources sources, Item item, int lacking) {
        Item tool = sources.toolFor(item);
        if (tool != null) {
            if (fetchFor(player, tool, 1)) {
                return;
            }
            Status.step(client, "Making a " + Recipes.name(tool) + " for the " + Recipes.name(item));
            // Not worth a trip to the storage area.
            part = new SupplyJob(walker, config, waypoints, recipes, tool, 1, this::isAway, reason -> {
                finishPart();
                group = null;
                if (reason != null) {
                    giveUp(client, item, reason);
                }
            });
            return;
        }
        if (storage != null && storage.isNear(player) && fromSite.contains(item) && !isNear(player)) {
            returning = true;
            return;
        }
        int amount = Math.min(Math.min(lacking, MAX_BATCH), room(player) * new ItemStack(item).getMaxStackSize());
        int before = carried(player, item);
        Status.step(client, "Getting " + amount + " " + Recipes.name(item));
        part = sources.gather(walker, config, waypoints, item, CraftingJob.carried(player).getOrDefault(item, 0) + amount,
                this::isAway, reason -> {
            finishPart();
            int got = carried(client.player, item) - before;
            if (got > 0) {
                failures.remove(item);
            }
            if (reason == null) {
                return;
            }
            if (storage != null && !isNear(client.player) && fromSite.add(item)) {
                returning = true;
                return;
            }
            if (reason.startsWith("Your inventory is full")) {
                full = true;
            }
            if (failures.merge(item, 1, Integer::sum) >= (full ? MAX_FAILURES : got > 0 ? 2 : 1)) {
                giveUp(client, item, reason);
            }
        });
    }

    /**
     * Smelts or crafts something, or first takes what it is made of from the chests.
     *
     * @param leave gets what was put into a furnace to stay there, or null to wait for it
     * @param then  gets how many there are more than before, and the reason if it ended early or else null
     */
    private void make(Minecraft client, LocalPlayer player, Item item, int amount, Consumer<SmeltingJob.Load> leave, BiConsumer<Integer, String> then) {
        int room = room(player), before = carried(player, item);
        amount = Math.min(amount, room * new ItemStack(item).getMaxStackSize());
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
        // Some are better than none.
        while (problem != null && amount > 1) {
            amount /= 2;
            problem = supply(item, amount, null).problem(player);
        }
        if (problem != null) {
            then.accept(0, problem);
            return;
        }
        Status.step(client, "Making " + amount + " " + Recipes.name(item));
        part = supply(item, amount, reason -> {
            finishPart();
            if (reason != null && reason.startsWith("Your inventory is full")) {
                full = true;
            }
            then.accept(carried(client.player, item) - before, reason);
        }).leaving(leave);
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
        group = null;
        Walker.say(client, "I couldn't get enough " + Recipes.name(item) + ". " + reason + " I'll go on with the rest.");
    }

    private void finishPart() {
        part.close();
        part = null;
        supplied = false;
        onTheWay = false;
        dirty = true;
        blocked.clear();
        ready = null;
    }

    // Storage

    /** Makes chests when there is more to get than fits in the inventory. False when there is nothing to do. */
    private boolean needsChests(Minecraft client, LocalPlayer player, Map<Item, Integer> lacking) {
        int over = slots(lacking) - (freeSlots(player) - SPARE_SLOTS) - depot.freeSlots() - depot.boxSlots(player);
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
        // Empty shulker boxes are there for the next time that something doesn't fit.
        if (!CraftingJob.isPlain(stack) || stack.isDamageableItem() || Boxes.isBox(stack) && !need.containsKey(item) && depot.hasBoxes(player)
                || stack.has(DataComponents.FOOD) || item instanceof BucketItem
                || item == Items.TORCH || item == Items.SCAFFOLDING && wantsTowers() || item == scaffolding && carried(player, item) - stack.getCount() < MAX_SCAFFOLD) {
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
        if (!(isNear(player) || storage != null && storage.isNear(player)) || !depot.canPut(player, slot -> isStorable(player, slot, true))) {
            if (depot.canStow(player, slot -> isStorable(player, slot, true))) {
                // No need to go anywhere for that.
                Status.step(client, "Packing materials into a shulker box");
                depot.stow(slot -> isStorable(player, slot, true));
                return true;
            }
        }
        boolean room = depot.canPut(player, slot -> isStorable(player, slot, true));
        if (!isNear(player) && !(room && depot.hasStorage())) {
            goThere(client);
            return true;
        }
        if (!room) {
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
        if (lacksScaffolding(player, false) && depot.count(Items.SCAFFOLDING) > 0) {
            wanted.put(Items.SCAFFOLDING, Math.min(MAX_SCAFFOLD, TOWERS_AT_ONCE * towers.height()) - standing());
        }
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
            if (depot.isBoxStuck() && progress != progressAtDescent) {
                // High up there may be no place to put down a shulker box, but there is on the ground.
                progressAtDescent = progress;
                if (comeDown(Minecraft.getInstance(), player)) {
                    descents--;
                    lastTaken = Map.of();
                    return true;
                }
            }
            // The first free slot is for the box that something is taken out of.
            if (freeSlots(player) > (depot.packed().isEmpty() ? 0 : 1) || progress == progressAtRoom) {
                return false;
            }
            // Nothing could be taken for want of room.
            progressAtRoom = progress;
            lastTaken = Map.of();
            return makeRoom(Minecraft.getInstance(), player);
        }
        lastTaken = wanted;
        progressAtTake = progress;
        if (!isStorageFar() || !depot.hasBoxes(player)) {
            depot.take(wanted);
            return true;
        }
        Map<Item, Integer> nearby = depot.nearby();
        if (!storage.isNear(player) && wanted.entrySet().stream().anyMatch(e -> carried(player, e.getKey()) < e.getValue() && nearby.containsKey(e.getKey()))) {
            Status.step(Minecraft.getInstance(), "Getting materials for the next blocks");
            depot.takeNearby(wanted);
            return true;
        }
        // The way is long, so everything that is still to be built with is taken along, as far as there are boxes for it.
        Map<Item, Integer> all = new LinkedHashMap<>(wanted);
        missing.values().forEach(row -> row.forEach(p -> Blueprint.materials(level.getBlockState(p), blueprint.plan().get(p))
                .keySet().forEach(item -> all.put(item, need.getOrDefault(item, 0)))));
        wanted.forEach((item, count) -> all.merge(item, count, Math::max));
        all.replaceAll((item, count) -> count - (nearby.getOrDefault(item, 0) - depot.packed().getOrDefault(item, 0)) - coming(item));
        all.values().removeIf(count -> count <= 0);
        Status.step(Minecraft.getInstance(), "Packing as much as possible to take along");
        depot.haul(wanted, all);
        return true;
    }

    /** Whether it is so far from the storage area to the site that every trip counts. */
    private boolean isStorageFar() {
        return storage != null && storage.isFound() && Math.hypot(storage.place().x() - waypoint.x(), storage.place().z() - waypoint.z()) > FAR_STORAGE;
    }

    // Blocks to stand on

    private int scaffoldGoal(LocalPlayer player) {
        int height = blueprint.high().getY() - blueprint.low().getY() + 1;
        return height <= 2 ? 0 : wantsTowers() && !lacksScaffolding(player, false) ? FEW_BLOCKS : Math.min(MAX_SCAFFOLD, 8 + 2 * height);
    }

    /** Whether there are blocks to climb on. Goes to get some if there are not. */
    private boolean hasScaffolding(Minecraft client, LocalPlayer player) {
        int goal = scaffoldGoal(player);
        boolean soilLeft = need.getOrDefault(Items.DIRT, 0) > carried(player, Items.DIRT);
        if (noScaffolding || progress < climbingFrom || !config.placing || goal == 0 || missing.isEmpty()) {
            return true;
        }
        int count = Scaffold.count(player, config, this::reserved);
        if (count >= (scaffolding == null ? goal / 2 : goal / 4)) {
            return true;
        }
        Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), this::isAway);
        List<Predicate<BlockState>> placeable = config.placeableBlocks.stream().map(BlockMatcher::matcher).toList();
        scaffolding = SCAFFOLDING.stream().filter(i -> !noClimbing.contains(i) && (!need.containsKey(i) || i == Items.DIRT && !soilLeft) && sources.isReady(i) && sources.cost(i) < Double.POSITIVE_INFINITY
                && placeable.stream().anyMatch(m -> m.test(((BlockItem) i).getBlock().defaultBlockState())))
                .min(Comparator.comparingDouble(sources::cost)).orElse(null);
        if (scaffolding == null) {
            // Once the ground is laid, dirt is good for climbing.
            noScaffolding = !soilLeft || noClimbing.contains(Items.DIRT);
            climbingFrom = progress + RETRY_AFTER;
            return true;
        }
        if (freeSlots(player) == 0 && !CraftingJob.carried(player).containsKey(scaffolding)) {
            if (progress != progressAtRoom) {
                progressAtRoom = progress;
                climbingFrom = progress + 1;
                if (unreachable > 0 && makeRoom(client, player)) {
                    // It is needed now.
                    climbingFrom = progress;
                    return false;
                }
            }
            return true;
        }
        Status.step(client, "Getting " + (goal - count) + " " + Recipes.name(scaffolding) + " to climb on");
        part = sources.gather(walker, config, waypoints, scaffolding, CraftingJob.carried(player).getOrDefault(scaffolding, 0) + goal - count,
                this::isAway, reason -> {
            finishPart();
            if (reason != null) {
                if (freeSlots(player) == 0) {
                    // There will be room when more has been built.
                    climbingFrom = progress + RETRY_AFTER;
                } else {
                    // Then something else, if there is anything.
                    noClimbing.add(scaffolding);
                }
                PathwalkerClient.LOGGER.info("Can't get {} to climb on. {}", scaffolding, reason);
                scaffolding = null;
            }
        });
        return false;
    }

    // Scaffolding

    /** Whether there is something left to build that is too high to reach from the ground. */
    private boolean wantsTowers() {
        return config.placing && !missing.isEmpty() && missing.lastKey() - waypoint.y() >= Towers.LOW;
    }

    /** Whether there is too little scaffolding for a tower as high as the building, with or without what is in the chests. */
    private boolean lacksScaffolding(LocalPlayer player, boolean everywhere) {
        return wantsTowers() && !player.getAbilities().instabuild
                && spareScaffolding(player) + standing() + (everywhere ? depot.count(Items.SCAFFOLDING) : 0) < towers.height();
    }

    /** How much of it the player carries that isn't a part of the building. */
    private int spareScaffolding(LocalPlayer player) {
        int carried = carried(player, Items.SCAFFOLDING);
        return carried > 0 && player.getAbilities().instabuild ? 1000 : Math.max(0, carried - need.getOrDefault(Items.SCAFFOLDING, 0));
    }

    private boolean isTower(BlockPos p) {
        return scaffold.get(p) == Blocks.SCAFFOLDING;
    }

    private int standing() {
        return (int) scaffold.keySet().stream().filter(this::isTower).count();
    }

    /** Where the towers begin, the farthest from the player first. */
    private List<BlockPos> bases(LocalPlayer player) {
        return scaffold.keySet().stream().filter(p -> isTower(p) && !isTower(p.below()) && player.level().getBlockState(p).is(Blocks.SCAFFOLDING))
                .sorted(Comparator.comparingDouble(p -> -p.distSqr(player.blockPosition()))).toList();
    }

    /** Puts up a tower when none is high enough for the layer that is next. False when there is nothing to do. */
    private boolean beginTower(LocalPlayer player, int y) {
        int spare = spareScaffolding(player), all = spare + standing();
        if (y <= towerLayer || y - waypoint.y() < Towers.LOW || !config.placing || all == 0 || towersPut >= MAX_TOWERS || badTowers.size() > MAX_FAILURES) {
            return false;
        }
        Level level = player.level();
        List<BlockPos> bases = bases(player);
        if (bases.stream().anyMatch(p -> p.getY() + Towers.standing(level, p) >= y - 1)) {
            return false;
        }
        BlockPos base = bases.stream().filter(p -> !badTowers.contains(p) && towers.height(p) >= y - p.getY()
                && Towers.standing(level, p) + spare >= y - p.getY()).findFirst().orElse(null);
        if (base == null) {
            base = towers.best(player, y, all, badTowers);
        }
        towerLayer = y;
        return base != null && beginTower(player, base, towers.height(base));
    }

    /** False when that isn't possible. If need be, takes down another one first. */
    private boolean beginTower(LocalPlayer player, BlockPos base, int height) {
        int spare = spareScaffolding(player), there = Towers.standing(player.level(), base);
        if (spare >= Math.min(spare + standing() - there, height - there)) {
            putUp(base, height);
            return true;
        }
        // The highest one is the way up and down.
        Level level = player.level();
        toppling = bases(player).stream().sorted(Comparator.comparingInt((BlockPos p) -> Towers.standing(level, p)))
                .filter(p -> isDue(p) && !p.equals(base)).findFirst().orElse(null);
        next = toppling == null ? null : base;
        nextHeight = height;
        return toppling != null;
    }

    private void putUp(BlockPos base, int height) {
        towersPut++;
        raising = base;
        raisingTo = height;
        raisingTries = 0;
        raisingMoves = 0;
        raised = 0;
    }

    /** Places the lowest block and then clicks it from the ground, which adds more on top. */
    private void raise(Minecraft client, LocalPlayer player) {
        Level level = player.level();
        BlockPos base = raising;
        int height = Towers.standing(level, base);
        for (int i = 0; i < height; i++) {
            scaffold.put(base.above(i), Blocks.SCAFFOLDING);
        }
        if (height > raised) {
            raised = height;
            raisingTries = 0;
            idle = 0;
        }
        if (height >= raisingTo || spareScaffolding(player) == 0) {
            raising = null;
            save();
            progressed();
            return;
        }
        if (raisingTries > MAX_TRIES || raisingMoves > MAX_FAILURES || !isDue(base)) {
            PathwalkerClient.LOGGER.info("Can't put up scaffolding at {}, {} high", base, height);
            badTowers.add(base);
            raising = null;
            if (height == 0) {
                towersPut--;
            }
            return;
        }
        if (height == 0) {
            attempt(client, player, List.of(new Task(base, Blocks.SCAFFOLDING.defaultBlockState(), true, true)), () -> badTowers.add(base));
            if (badTowers.contains(base)) {
                raising = null;
            }
            return;
        }
        heading = List.of();
        if (!hold(client, player, new ItemStack(Items.SCAFFOLDING))) {
            raisingTries++;
            pause = PLACE_TICKS;
            return;
        }
        BlockHitResult hit = Towers.click(player, base);
        if (hit == null) {
            goBeside(client, player, base);
            return;
        }
        Walker.face(player, hit.getLocation());
        raisingTries++;
        if (client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) {
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
        }
        pause = PLACE_TICKS;
    }

    /** To whoever holds scaffolding all of it is solid, so that they can't click on anything from inside. */
    private static void putAwayScaffolding(LocalPlayer player) {
        Inventory inventory = player.getInventory();
        for (int slot = 0; slot < Inventory.getSelectionSize() && player.getMainHandItem().is(Items.SCAFFOLDING); slot++) {
            if (!inventory.getItem(slot).is(Items.SCAFFOLDING)) {
                inventory.setSelectedSlot(slot);
            }
        }
    }

    private void goBeside(Minecraft client, LocalPlayer player, BlockPos base) {
        raisingMoves++;
        badStands.add(here(player).feet);
        WorldView view = walker.look(player);
        List<Stand> stands = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(base.offset(-2, -1, -2), base.offset(2, 1, 2))) {
            Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
            if ((p.getX() != base.getX() || p.getZ() != base.getZ()) && !badStands.contains(p) && Scan.isFree(view, p)
                    && Scan.isFree(view, p.above()) && !floor.passable() && floor.top() > 0 && !floor.danger()
                    && walker.canUse(player, new Vec3(p.getX() + 0.5, p.getY() - 1 + floor.top() + player.getEyeHeight(Pose.STANDING), p.getZ() + 0.5), base)) {
                stands.add(new Stand(p.immutable(), null, null));
            }
        }
        if (stands.isEmpty()) {
            raisingMoves = MAX_FAILURES + 1;
            return;
        }
        heading = stands;
        sparing = raisingMoves < MAX_FAILURES;
        idle = 0;
        walker.travel(client, new Target.Perch("the scaffolding", goal(stands)));
    }

    private static Goal goal(List<Stand> stands) {
        return new Goal.AnyOf(stands.stream().map(s -> new Pos(s.feet.getX(), s.feet.getY(), s.feet.getZ())).distinct().toList());
    }

    /** Breaks the lowest block of a tower, so that all of it comes down. */
    private void topple(Minecraft client, LocalPlayer player, BlockPos base) {
        attempt(client, player, List.of(Task.dig(base)), () -> toppling = null);
    }

    /** Notes that a tower has lost its lowest block. The others drop one after another. */
    private void toppled(BlockPos base) {
        int height = 1;
        for (BlockPos p = base.above(); isTower(p); p = p.above()) {
            scaffold.remove(p);
            height++;
        }
        toppling = null;
        pickup.add(base);
        pause = 2 * height + 2 * Pickup.DROP_TICKS;
        save();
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
        boolean crept = creeping;
        creeping = false;
        act(client, player);
        if (crept && !creeping) {
            // Whatever came after the small steps, the sneak key must not stay down for it.
            if (!walker.isTravelling()) {
                Walker.press(client.options.keyUp, false);
                Walker.press(client.options.keyDown, false);
                Walker.press(client.options.keyLeft, false);
                Walker.press(client.options.keyRight, false);
            }
            Walker.press(client.options.keyShift, sneaking != null);
        }
    }

    private void act(Minecraft client, LocalPlayer player) {
        if (++idle > MAX_IDLE) {
            idle = 0;
            trouble += STUCK;
            PathwalkerClient.LOGGER.info("Nothing happens at {}: stage {}, layer {}, holding {}, aimed {}, last tried {}", player.position(),
                    stage, layer, player.getMainHandItem(), aimed, tries);
            if (Lag.DEBUG) {
                System.out.println("BENCH IDLE scan " + (scan != null) + " depot " + depot.isBusy() + " part " + (part != null) + " picking " + picking
                        + " heading " + heading.size() + " raising " + raising + " toppling " + toppling + " walking " + walker.active()
                        + " last taken " + lastTaken + " free " + freeSlots(player) + " pause " + pause + " missing " + missing + " later " + later + " progress " + progress + " walker " + walker.state());
            }
            tries.keySet().forEach(this::putOff);
        }
        if (player.getAbilities().instabuild && config.placing && scaffoldGoal(player) > 0
                && Scaffold.count(player, config, i -> 0) == 0) {
            hold(client, player, new ItemStack(Items.DIRT));
        }
        Status.step(client, "Placing blocks");
        Status.progress(client, "Built " + (total - left()) + " of " + total + " blocks");
        if (fruitless > MAX_FRUITLESS && stage.ordinal() < Stage.COME_DOWN.ordinal()) {
            PathwalkerClient.LOGGER.info("Nothing gets done at {}: stage {}, layer {}, {} left, was after {}", player.position(), stage, layer, left(), errand);
            fruitless = 0;
            if (++setAside > MAX_SET_ASIDE) {
                trouble = MAX_TROUBLE + 1;
            } else {
                // One thing that doesn't work out must not keep it from all the others.
                errand.forEach(t -> {
                    putOff(t.pos);
                    if (t.state == null) {
                        uncovered.put(t.pos, MAX_REMOVALS);
                    }
                });
                errand = List.of();
            }
        }
        if (trouble > MAX_TROUBLE) {
            if (Lag.DEBUG) {
                System.out.println("BENCH TROUBLE " + stage + " layer " + layer + " at " + player.blockPosition().toShortString() + " left " + left());
            }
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
            if (stage.ordinal() < Stage.COME_DOWN.ordinal()) {
                if (!finishErrand(client, player)) {
                    repair(player);
                }
            } else if (!hasOpening(player) || !comeDown(client, player)) {
                // From the outside. Otherwise it would close the room around itself and have to open it once more.
                repair(player);
            }
            return;
        }
        if (stage.ordinal() < Stage.COME_DOWN.ordinal()) {
            // Putting back what it took out counts as progress, so without looking at what is left it could go on like that for ever.
            boolean through = unreachable >= STUCK && left() < leftAtThrough;
            boolean anything = through && unreachable >= 2 * STUCK;
            if (through && !relaxed || anything && !desperate) {
                // There may be a way now to where there was none.
                visits.clear();
            }
            relaxed = through;
            desperate = anything;
        }
        if (raising != null) {
            raise(client, player);
            return;
        }
        if (toppling != null) {
            if (player.level().getBlockState(toppling).is(Blocks.SCAFFOLDING) && isDue(toppling)) {
                topple(client, player, toppling);
            } else {
                toppling = null;
            }
            return;
        }
        if (next != null) {
            BlockPos base = next;
            next = null;
            if (stage.ordinal() < Stage.COME_DOWN.ordinal() && beginTower(player, base, nextHeight)) {
                return;
            }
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
                if (relaxed && ++startsOver <= MAX_STARTS_OVER) {
                    // It may have gone down through the building. What was broken goes back in from the outside.
                    // Not for ever: while nothing gets placed, the stages before this one keep setting relaxed again.
                    relaxed = false;
                    refresh(player);
                    pickUp(player, missing.values().stream().flatMap(Set::stream).toList());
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

    /** Does what can be done of that for which it dug through the building. False when nothing is left of it. */
    private boolean finishErrand(Minecraft client, LocalPlayer player) {
        Level level = player.level();
        errand = errand.stream().filter(t -> isDue(t.pos) && (t.state == null ? !level.getBlockState(t.pos).isAir()
                : t.helper ? level.getBlockState(t.pos).canBeReplaced()
                : missing.getOrDefault(t.pos.getY(), Set.of()).contains(t.pos) && isCarried(player, t.pos) && hasSupport(player, t))).toList();
        if (!errand.isEmpty() && tryHere(client, player, errand)) {
            return true;
        }
        errand = List.of();
        return false;
    }

    /** Finds out which blocks of the building were broken on the way. They are picked up and go back in. */
    private void repair(LocalPlayer player) {
        brokeThrough = false;
        errand = List.of();
        refresh(player);
        List<BlockPos> broken = through.stream().filter(p -> missing.getOrDefault(p.getY(), Set.of()).contains(p)).toList();
        through.clear();
        if (stage.ordinal() < Stage.COME_DOWN.ordinal()) {
            leftAtThrough = left() - broken.size();
        }
        if (broken.isEmpty()) {
            return;
        }
        pickUp(player, broken);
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
        // Through the building only when there was no other way down, since each block of it that goes has to be put back.
        // One that was held up on a roof may since have come to where a door leads out.
        if (heldUp > 0 && !foundExit && hasExit(player, feet, null)) {
            heldUp = 0;
            foundExit = true;
        }
        relaxed = heldUp % 2 == 1;
        desperate = heldUp > 2;
        grounded = descents > 1;
        heading = List.of(here(player));
        sparing = false;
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
        if (!cleaning) {
            // From here on it is about the blocks it stood on.
            cleaning = true;
            leastLeft = Integer.MAX_VALUE;
            visits.clear();
        }
        int most = MAX_IN_VAIN * blueprint.height() + RETRY_AFTER;
        if (!spread && (inVain > most || trouble > MAX_LOCAL_TROUBLE)) {
            // Not this one, at least not from close by.
            inVain = 0;
            trouble = 0;
            unreachable = 0;
            visits.clear();
            notYet.addAll(heap);
            heap = Set.of();
        }
        if (inVain > most && scaffold.size() <= fewest && removals.values().stream().filter(n -> n > 1).count() >= MAX_AGAIN || inVain > 4 * most) {
            inVain = 0;
            // Not yet those in a closed room, which it can still break into.
            if (givenUp.addAll(scaffold.keySet().stream().filter(p -> !isTower(p) && (brokeIn || !blueprint.encloses(p))).toList())) {
                PathwalkerClient.LOGGER.info("Leaves {} blocks it stood on, since getting them puts up as many again", givenUp.size());
            }
        }
        Level level = player.level();
        if (breakingIn && scaffold.keySet().stream().noneMatch(p -> isLeftover(level, p) && blueprint.encloses(p))) {
            // Everything is out of the closed room. What was opened to get in goes back in from the outside.
            breakingIn = false;
            relaxed = false;
            if (brokeThrough) {
                return;
            }
        }
        // Doors, gates and trapdoors that are open in the plan, while what it stood on to place them is still there.
        List<Task> shut = shut(level).stream().filter(p -> openings.getOrDefault(p, 0) < MAX_OPENINGS).map(Task::dig).toList();
        if (!shut.isEmpty() && !opened) {
            attempt(client, player, shut, () -> opened = true);
            return;
        }
        if (!breakingIn && followPlan(client, player, layer)) {
            return;
        }
        Set<BlockPos> due = scaffold.keySet().stream().filter(p -> isLeftover(level, p) && isDue(p) && removals.getOrDefault(p, 0) < MAX_REMOVALS)
                .collect(Collectors.toSet());
        if (!spread) {
            // One heap after the other. Going up beside one to walk to another leaves a new heap behind every time.
            due.removeAll(notYet);
            due = heap(player, due);
        }
        List<Task> tasks = due.stream()
                // First those that nothing else rests on, since the others are the way down.
                .sorted(Comparator.comparing((BlockPos p) -> !level.getBlockState(p.below()).isAir())
                        .thenComparingInt(p -> -p.getY()).thenComparingDouble(p -> p.distSqr(player.blockPosition()))).map(Task::dig).toList();
        if (!tasks.isEmpty() && ++cleanups <= MAX_CLEANUP + 3 * total) {
            attempt(client, player, tasks, () -> { });
        } else if (!spread) {
            // What is left can only be reached from further away.
            spread = true;
            PathwalkerClient.LOGGER.info("Goes for the last {} blocks it stood on from anywhere", scaffold.size());
            inVain = 0;
            heap = Set.of();
            columns = null;
            later.clear();
            refusals.clear();
            badStands.clear();
            visits.clear();
        } else if (!daring && tasks.isEmpty() && scaffold.keySet().stream().anyMatch(p -> isLeftover(level, p) && !isTower(p))) {
            daring = true;
            later.clear();
            badStands.clear();
            visits.clear();
        } else if (comeDown(client, player)) {
            stage = Stage.COME_DOWN;
        } else {
            // They may have been the way down.
            BlockPos tower = bases(player).stream().filter(p -> isDue(p) && removals.getOrDefault(p, 0) < MAX_REMOVALS)
                    .min(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition()))).orElse(null);
            if (tower == null) {
                // Has another go at one that couldn't be reached before.
                tower = bases(player).stream().filter(p -> removals.getOrDefault(p, 0) < MAX_REMOVALS).findFirst().orElse(null);
                if (tower != null) {
                    removals.merge(tower, 1, Integer::sum);
                    later.remove(tower);
                    refusals.clear();
                    badStands.clear();
                    visits.clear();
                }
            }
            if (tower != null && ++cleanups <= MAX_CLEANUP + 3 * total) {
                topple(client, player, tower);
            } else if (!brokeIn && config.breaking && scaffold.keySet().stream().anyMatch(p -> isLeftover(level, p) && blueprint.encloses(p))) {
                // What is left stands in a room without a way in. As a player would, it takes out a block or two of the
                // building, gets them, and puts back what it took out.
                brokeIn = true;
                breakingIn = true;
                relaxed = true;
                cleanups = 0;
                descents = 0;
                heldUp = 0;
                removals.clear();
                later.clear();
                refusals.clear();
                badStands.clear();
                visits.clear();
            } else if (!sweptLast && scaffold.keySet().stream().anyMatch(p -> isLeftover(level, p))) {
                // One more go at everything from where it ended up, which is often the ground right beside them.
                sweptLast = true;
                removals.clear();
                later.clear();
                refusals.clear();
                badStands.clear();
                visits.clear();
            } else if (!shut.isEmpty() && !openedLast) {
                // Once more from the ground, for those that what it stood on was in the way of.
                openedLast = true;
                opened = false;
                refusals.clear();
                badStands.clear();
                visits.clear();
            } else {
                finish(client, player);
            }
        }
    }

    /**
     * Those of these blocks that stand together with the ones it is taking away already, or with the nearest one when that is done.
     * Until then it puts up others only beside them, so that they go on the way down.
     */
    private Set<BlockPos> heap(LocalPlayer player, Set<BlockPos> due) {
        Set<BlockPos> grown = grow(heap);
        if (due.stream().noneMatch(grown::contains)) {
            // Whatever is left of that one couldn't be reached.
            notYet.addAll(grown);
            due.removeAll(grown);
            trouble = 0;
            unreachable = 0;
            visits.clear();
            grown = grow(due.stream().min(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition()))).map(Set::of).orElse(Set.of()));
        }
        heap = grown;
        Set<Long> beside = new HashSet<>();
        for (BlockPos p : heap) {
            for (int x = -BESIDE; x <= BESIDE; x++) {
                for (int z = -BESIDE; z <= BESIDE; z++) {
                    beside.add(BlockPos.asLong(p.getX() + x, 0, p.getZ() + z));
                }
            }
        }
        columns = beside;
        return due.stream().filter(heap::contains).collect(Collectors.toSet());
    }

    /** These and all blocks it stood on that are next to them, or next to those and so on. */
    private Set<BlockPos> grow(Set<BlockPos> from) {
        Set<BlockPos> grown = new HashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        from.stream().filter(scaffold::containsKey).forEach(p -> {
            grown.add(p);
            queue.add(p);
        });
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            for (BlockPos near : BlockPos.betweenClosed(p.offset(-HEAP_GAP, -HEAP_GAP, -HEAP_GAP), p.offset(HEAP_GAP, HEAP_GAP, HEAP_GAP))) {
                if (scaffold.containsKey(near) && !grown.contains(near)) {
                    BlockPos next = near.immutable();
                    grown.add(next);
                    queue.add(next);
                }
            }
        }
        return grown;
    }

    /**
     * Whether a block to stand on may go here while it takes away the others: near them, and above the ground. On a roof
     * or a floor it would stay behind when the player gets down on the outside.
     */
    private boolean isBeside(Level level, Set<Long> columns, BlockPos p, Predicate<BlockPos> scaffold) {
        if (!columns.contains(BlockPos.asLong(p.getX(), 0, p.getZ()))) {
            return false;
        }
        BlockPos below = p.below();
        while (below.getY() > waypoint.y() - DEPTH && !blueprint.fills(below) && (scaffold.test(below) || level.getBlockState(below).canBeReplaced())) {
            below = below.below();
        }
        return !blueprint.fills(below);
    }

    /** Doors, gates and trapdoors that are in place but closed, and open in the plan. */
    private List<BlockPos> shut(Level level) {
        return openable.stream().filter(p -> {
            BlockState there = level.getBlockState(p);
            return there.is(blueprint.plan().get(p).getBlock()) && !there.getValue(BlockStateProperties.OPEN)
                    && !there.getValueOrElse(BlockStateProperties.POWERED, false);
        }).toList();
    }

    /** Whether a player can open this by hand and it is open in the plan. */
    private static boolean isOpenable(BlockState state) {
        boolean byHand = state.getBlock() instanceof DoorBlock door ? door.type().canOpenByHand()
                : state.getBlock() instanceof TrapDoorBlock ? !state.is(Blocks.IRON_TRAPDOOR) : state.getBlock() instanceof FenceGateBlock;
        return byHand && state.getValue(BlockStateProperties.OPEN)
                && state.getValueOrElse(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER) == DoubleBlockHalf.LOWER;
    }

    /** Whether one can dig down from here to the ground, through nothing but blocks to stand on and without falling far. */
    private boolean isWayDown(Level level, BlockPos feet) {
        return isWayDown(level, feet, scaffold::containsKey, daring);
    }

    private boolean isWayDown(Level level, BlockPos feet, Predicate<BlockPos> scaffold, boolean daring) {
        BlockPos p = feet.below();
        int fall = 0;
        while (p.getY() > waypoint.y() - DEPTH && !blueprint.fills(p)) {
            boolean open = level.getBlockState(p).getCollisionShape(level, p).isEmpty();
            // The block that is to be put up here to stand on isn't there yet.
            if (!open && !scaffold.test(p) || open && !p.equals(feet.below()) && ++fall > SAFE_FALL && !daring) {
                break;
            }
            if (!open) {
                fall = 0;
            }
            p = p.below();
        }
        return (fall <= SAFE_FALL || daring) && (p.getY() <= waypoint.y() || !blueprint.fills(p));
    }

    /**
     * Whether the player can put up a column of blocks from the ground or a floor to stand here, and dig it away again on
     * the way down: how a player reaches the last hole in a roof or a block high up under it.
     */
    private boolean canPillar(Level level, BlockPos feet) {
        BlockPos p = feet.below();
        while (p.getY() > waypoint.y() - DEPTH && level.getBlockState(p).canBeReplaced() && level.getFluidState(p).isEmpty()) {
            p = p.below();
        }
        return p.getY() < feet.getY() - 1 && level.getBlockState(p).isFaceSturdy(level, p, Direction.UP)
                && !WorldView.isDanger(level.getBlockState(p));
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
        if (route != null && followPlan(client, player, routeLayer)) {
            return;
        }
        Integer y = missing.ceilingKey(layer);
        if (y == null) {
            List<Task> hiding = hiding(player.level());
            if (hiding.isEmpty()) {
                retry();
            } else {
                attempt(client, player, hiding, () -> hiding.forEach(t -> uncovered.put(t.pos, MAX_REMOVALS)));
            }
            return;
        }
        List<BlockPos> row = missing.get(y).stream().filter(this::isDue).toList();
        if (beginTower(player, y)) {
            return;
        }
        List<Task> inside = buried(player.level(), y);
        if (!inside.isEmpty() && buriedLeft.computeIfAbsent(y, key -> MAX_BURIED * buried(player.level(), y).size() + RETRY_AFTER) <= 0) {
            // It keeps putting up as many again. They can wait for the end.
            inside = List.of();
        }
        if (!inside.isEmpty()) {
            List<Task> dirt = inside;
            attempt(client, player, dirt, () -> dirt.forEach(t -> uncovered.put(t.pos, MAX_REMOVALS)));
            return;
        }
        List<Task> tasks = tasks(player, row, false);
        if (!tasks.isEmpty()) {
            if (!followPlan(client, player, y)) {
                attempt(client, player, tasks, () -> { });
            }
            return;
        }
        if (!player.getAbilities().instabuild && row.stream().anyMatch(p -> !isCarried(player, p)
                && depot.count(material(player, p)) > 0) && fetch(player)) {
            return;
        }
        Task helper = helper(player, missing.get(y));
        if (helper != null) {
            attempt(client, player, List.of(helper), () -> noHelper(helperFor.get(helper.pos)));
            return;
        }
        if (missing.get(y).stream().anyMatch(p -> isAwaited(player, p))) {
            // What goes on top of it comes later, since it may not hold without it.
            collect(client, player, loads.stream().min(Comparator.comparingLong(Load::ready)).orElseThrow(), CollectJob.Mode.WAIT);
            return;
        }
        layer = y + 1;
    }

    /**
     * Builds this layer the way that was worked out beforehand. False when there is nothing left of the plan and no use in another one,
     * so that the rest is done from wherever it can be.
     */
    private boolean followPlan(Minecraft client, LocalPlayer player, int y) {
        if (stage != Stage.CLEAN_UP && (relaxed || desperate || grounded) || !bases(player).isEmpty()) {
            dropPlan();
            return false;
        }
        if (route == null) {
            boolean clearing = stage == Stage.CLEAN_UP;
            // Higher up only when little is left below, and only after having tried that from anywhere, since the next layers may close it in.
            List<BlockPos> rest = clearing || plannedTo == null ? List.of() : missing.headMap(plannedTo, true).values().stream().flatMap(Set::stream)
                    .filter(p -> isWorthATry(player.level(), p) && isCarried(player, p)).toList();
            boolean many = rest.size() > MANY_LEFT;
            if (!many && rest.stream().anyMatch(this::isDue)) {
                return false;
            }
            int top = Math.max(y, plannedTo == null ? y : many ? plannedTo : plannedTo + 1);
            Integer next = clearing ? null : missing.ceilingKey(top);
            if (next == null && partsOfRoute > 0 && todo() > leftAtRoute - partsOfRoute / 2 && routeClears == clearing) {
                // It can't do much better a second time.
                return false;
            }
            // What was left out goes along with the next layers. Another round for that alone would be a long walk for a few blocks.
            top = next == null || many ? top : next + LAYERS_AT_ONCE - 1;
            List<BuildPlanner.Part> parts = parts(player, top, clearing);
            if (!clearing && parts.stream().filter(p -> !p.away()).count() < WORTH_PLANNING || parts.size() < WORTH_PLANNING || progress < planAgainAt) {
                return false;
            }
            routeClears = clearing;
            plannedBefore = plannedTo;
            plannedTo = top;
            routeLayer = y;
            leftAtRoute = todo();
            partsOfRoute = parts.size();
            atStop = false;
            routeAt = ticks;
            progressAtRoute = progress;
            planning = 0;
            skipped.clear();
            route = plan(player, parts, List.of());
        }
        if (!route.work(walker.look(player), blueprint::fills, blueprint::encloses)) {
            Status.step(client, "Planning where to build from");
            planning++;
            idle = 0;
            return true;
        }
        if (route.isPoor()) {
            // It has to get out of somewhere first, or something is in the way.
            planAgainAt = progress + RETRY_AFTER;
            plannedTo = plannedBefore;
            dropPlan();
            return false;
        }
        for (BlockPos stand = route.stand(); stand != null; stand = route.stand()) {
            List<Task> all = Stream.concat(route.places().stream().filter(p -> !missed.contains(p) && isMissing(p) && !wrong.contains(p) && isCarried(player, p))
                    .map(p -> new Task(p, blueprint.plan().get(p), false, false)).filter(t -> hasSupport(player, t)),
                    route.places().stream().filter(p -> !missed.contains(p) && isAway(player.level(), p)).map(Task::dig)).toList();
            // One after the other as planned, since the later ones may hide the earlier ones.
            List<Task> tasks = all.subList(0, Math.min(1, all.size()));
            if (!tasks.isEmpty()) {
                if (tryHere(client, player, tasks)) {
                    return true;
                }
                if (!centered && here(player).feet.equals(stand)) {
                    atStop = true;
                    // It did the others from a little to the side.
                    centered = true;
                    centering = 0;
                    arrived = true;
                    heading = List.of(stand(player, stand));
                    return true;
                }
                if (centered && all.size() > 1 && here(player).feet.equals(stand)) {
                    BlockPos p = tasks.getFirst().pos;
                    missed.add(p);
                    hopeless.add(new Refusal(stand, p));
                    if (isMissing(p) && progress > progressAtPlan && replan(player, Stream.concat(Stream.of(stand), route.rest().stream().map(q -> new BlockPos(q.x(), q.y(), q.z()))).toList())) {
                        failedStops.merge(p, 1, Integer::sum);
                    }
                    return true;
                }
                if (!atStop) {
                    Stand there = stand(player, stand);
                    if (all.stream().anyMatch(t -> canDo(player, there, t, false))) {
                        atStop = true;
                        centered = false;
                        sparing = false;
                        go(client, List.of(there), all);
                        return true;
                    }
                }
            }
            for (BlockPos p : route.places()) {
                if (isMissing(p) && !hasSupport(player, new Task(p, blueprint.plan().get(p), false, false))) {
                    Task helper = helper(player, List.of(p));
                    if (helper != null && tryHere(client, player, List.of(helper))) {
                        return true;
                    }
                    if (helper != null && !atStop && canDo(player, stand(player, stand), helper, false)) {
                        atStop = true;
                        centered = true;
                        sparing = false;
                        go(client, List.of(stand(player, stand)), List.of(helper));
                        return true;
                    }
                }
            }
            route.places().stream().filter(this::isMissing).forEach(skipped::add);
            if (heading.isEmpty() && !skipped.isEmpty() && tryHere(client, player, tasks(player, List.copyOf(skipped), false))) {
                // What didn't work from where it was planned.
                return true;
            }
            miss(player, stand);
            if (misses >= MANY_MISSES && !route.rest().isEmpty() && progress > progressAtPlan
                    && replan(player, route.rest().stream().map(p -> new BlockPos(p.x(), p.y(), p.z())).toList())) {
                return true;
            }
            missed.clear();
            route.next();
            atStop = false;
            centered = false;
        }
        PathwalkerClient.LOGGER.info("Did {} of {} planned blocks in {} ticks after {} of planning", leftAtRoute - todo(), partsOfRoute, ticks - routeAt - planning, planning);
        if (progress == progressAtRoute) {
            // Nothing at all came of it, so another one now would be the same.
            planAgainAt = progress + RETRY_AFTER;
        }
        planning = 0;
        route = null;
        return true;
    }

    /** What to do up to this height, or what to take away when the building is done. */
    private List<BuildPlanner.Part> parts(LocalPlayer player, int top, boolean clearing) {
        Level level = player.level();
        WorldView view = walker.look(player);
        Toolbox tools = new Toolbox(player, false);
        List<BuildPlanner.Part> parts = new ArrayList<>();
        // Only what there is enough of, or it would have to leave in the middle of it for more.
        Map<Item, Integer> stock = new HashMap<>(CraftingJob.carried(player));
        for (Set<BlockPos> row : clearing ? List.<Set<BlockPos>>of() : missing.headMap(top, true).values()) {
            for (BlockPos p : row) {
                if (isLoaded(level, p) && !wrong.contains(p) && isWorthATry(level, p) && isCarried(player, p)
                        && (player.getAbilities().instabuild || stock.merge(material(player, p), -1, Integer::sum) >= 0)) {
                    BlockState state = blueprint.plan().get(p);
                    parts.add(new BuildPlanner.Part(new Pos(p.getX(), p.getY(), p.getZ()), SitePlan.kind(view.describe(state, level, p, tools)), ways(player, p),
                            Blueprint.needs(state, level, p), false));
                }
            }
        }
        // Whatever it stood on goes as soon as it is no longer of use, while the player is near. Where nothing is far that can wait until the
        // end, since it might need some of it again, but not where it gets walled in.
        boolean all = clearing || blueprint.plan().size() >= LARGE;
        scaffold.keySet().stream().filter(p -> (all || blueprint.encloses(p)) && isAway(level, p)).forEach(p -> parts.add(BuildPlanner.Part.away(new Pos(p.getX(), p.getY(), p.getZ()))));
        return parts;
    }

    private SitePlan plan(LocalPlayer player, List<BuildPlanner.Part> parts, List<Pos> before) {
        misses = 0;
        missed.clear();
        centered = false;
        progressAtPlan = progress;
        atStop = false;
        Set<Refusal> known = Set.copyOf(hopeless);
        return new SitePlan(here(player).feet, parts, waypoint.y(), (feet, what) -> known.contains(new Refusal(new BlockPos(feet.x(), feet.y(), feet.z()),
                what == null ? null : new BlockPos(what.x(), what.y(), what.z()))), before);
    }

    /** Plans what is left again, since it was planned with something in place that isn't there. */
    private boolean replan(LocalPlayer player, List<BlockPos> before) {
        List<BuildPlanner.Part> parts = parts(player, plannedTo, routeClears);
        if (parts.isEmpty()) {
            return false;
        }
        route = plan(player, parts, before.stream().map(p -> new Pos(p.getX(), p.getY(), p.getZ())).toList());
        return true;
    }

    /** Not what can't stay there although all that it needs is there, such as sugar cane without water, or what has failed from everywhere. */
    private boolean isWorthATry(Level level, BlockPos p) {
        BlockState state = blueprint.plan().get(p);
        return failedStops.getOrDefault(p, 0) < MAX_FAILED_STOPS && (state.canSurvive(level, p) || !Blueprint.isHeld(state, level, p));
    }

    /** Remembers what didn't work at this stop. */
    private void miss(LocalPlayer player, BlockPos stand) {
        boolean there = here(player).feet.equals(stand);
        List<BlockPos> undone = route.places().stream().filter(p -> isMissing(p) && isCarried(player, p) || isAway(player.level(), p)).toList();
        for (BlockPos p : undone) {
            // A block that is missing may soon be walled in. What is to be taken away can wait.
            misses += isMissing(p) ? MANY_MISSES : 1;
            failedStops.merge(p, 1, Integer::sum);
        }
        if (!undone.isEmpty() && atStop && !there) {
            hopeless.add(new Refusal(stand, null));
            misses += MANY_MISSES;
        }
        undone.stream().filter(p -> isAway(player.level(), p) || hasSupport(player, new Task(p, blueprint.plan().get(p), false, false)))
                .forEach(p -> hopeless.add(new Refusal(stand, p)));
    }

    private int todo() {
        return stage == Stage.CLEAN_UP ? scaffold.size() : left();
    }

    /** Whether this is something it stood on that may go. */
    private boolean isAway(Level level, BlockPos p) {
        return isLeftover(level, p) && !isTower(p) && (stage == Stage.CLEAN_UP || !isHelping(p) && !uncovered.containsKey(p));
    }

    private boolean isPlanned(BlockPos p) {
        return route != null && route.isReady() && route.places().contains(p);
    }

    private boolean isMissing(BlockPos p) {
        return missing.getOrDefault(p.getY(), Set.of()).contains(p);
    }

    private int[] ways(LocalPlayer player, BlockPos p) {
        BlockState state = blueprint.plan().get(p);
        if (!Blueprint.isTurnable(state)) {
            return null;
        }
        int[] known = ways.get(state);
        if (known == null) {
            known = Placement.ways(player, wish(player, new Task(p, state, false, false)));
            if (Arrays.stream(known).allMatch(w -> w == 0)) {
                // It wouldn't stay there yet, so this says nothing.
                return Blueprint.waysOnceHeld(state);
            }
            ways.put(state, known);
        }
        return known;
    }

    private void dropPlan() {
        if (route != null) {
            route.cancel();
            route = null;
        }
    }

    /** The player standing there, on a block that is to be put up if there is none. */
    private Stand stand(LocalPlayer player, BlockPos p) {
        Cell floor = walker.look(player).now(p.getX(), p.getY() - 1, p.getZ());
        Vec3 feet = new Vec3(p.getX() + 0.5, p.getY() - 1 + (floor.passable() || floor.top() <= 0 ? 1 : floor.top()), p.getZ() + 0.5);
        return new Stand(p, feet.add(0, player.getEyeHeight(Pose.STANDING), 0), player.getDimensions(Pose.STANDING).makeBoundingBox(feet));
    }

    /** Sets off to one of these places to do one of these things there. */
    private void go(Minecraft client, List<Stand> stands, List<Task> tasks) {
        trouble++;
        centering = 0;
        heading = stands;
        errand = tasks;
        arrived = false;
        fruitless++;
        idle = 0;
        walker.travel(client, new Target.Perch("a place to build from", goal(stands)));
    }

    /**
     * Blocks to stand on inside the building that this layer is about to close in. Each is taken away a few times at
     * most, in case it is needed again and again.
     */
    private List<Task> buried(Level level, int y) {
        return scaffold.keySet().stream().filter(p -> p.getY() < y && blueprint.encloses(p) && !isHelping(p) && takenBefore.getOrDefault(p, Integer.MIN_VALUE) != y && uncovered.getOrDefault(p, 0) < MAX_REMOVALS && isDue(p)
                && isScaffold(level, p) && missing.subMap(y, y + LAYERS_AT_ONCE).values().stream().flatMap(Set::stream).anyMatch(open -> Math.abs(open.getX() - p.getX()) <= OPENING
                && Math.abs(open.getZ() - p.getZ()) <= OPENING)).sorted(Comparator.comparingInt((BlockPos p) -> -p.getY())).map(Task::dig).toList();
    }

    /** Blocks that it stood on right beside or above what is still missing, where they may be all that hides it. */
    private List<Task> hiding(Level level) {
        return missing.values().stream().flatMap(Set::stream).flatMap(p -> Arrays.stream(Direction.values()).filter(d -> d != Direction.DOWN).map(p::relative)).distinct()
                .filter(p -> isScaffold(level, p) && !isTower(p) && !isHelping(p) && isDue(p) && uncovered.getOrDefault(p, 0) < MAX_REMOVALS).map(Task::dig).toList();
    }

    /** Whether something is still to be placed against this block. */
    private boolean isHelping(BlockPos p) {
        BlockPos place = helperFor.get(p);
        return place != null && (isDue(place) || helperAt.containsKey(place)) && missing.getOrDefault(place.getY(), Set.of()).contains(place);
    }

    private boolean isDue(BlockPos p) {
        return later.getOrDefault(p, 0) <= progress;
    }

    private void putOff(BlockPos p) {
        // Longer every time. Otherwise it would come back to the same few places all through the building.
        later.put(p, progress + (RETRY_AFTER << Math.min(putOffs.merge(p, 1, Integer::sum) - 1, MAX_DELAY)));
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

    /** Looks around those of the places that nothing is left for once the others have got theirs. What was broken there may have fallen anywhere. */
    private void pickUp(LocalPlayer player, List<BlockPos> places) {
        if (player.getAbilities().instabuild) {
            return;
        }
        Map<Item, Integer> stock = new HashMap<>(CraftingJob.carried(player));
        List<BlockPos> lacking = places.stream().filter(p -> stock.merge(material(player, p), -1, Integer::sum) < 0).toList();
        lacking.forEach(pickup::add);
        pickup.need(lacking.stream().map(p -> material(player, p)).collect(Collectors.toSet()));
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
        return !Placement.sides(player, wish(player, task), p -> Placement.isSupport(level, p) && !isTower(p)).isEmpty();
    }

    /**
     * A block to put up next to a place that nothing can be attached to yet, or from where it can't be placed the way it
     * is planned, or null when that doesn't help.
     */
    private Task helper(LocalPlayer player, Collection<BlockPos> row) {
        BlockState block = helperBlock(player);
        if (block == null) {
            return null;
        }
        Level level = player.level();
        BlockPos best = null, bestStart = null;
        Chain bestChain = null;
        for (BlockPos p : row) {
            if (wrong.contains(p) || !isLoaded(level, p) || !isCarried(player, p) || !level.getBlockState(p).canBeReplaced()) {
                continue;
            }
            Task task = new Task(p, blueprint.plan().get(p), false, false);
            BlockPos start = helperAt.get(p);
            boolean begun = start != null && isOpen(level, start);
            if (!begun) {
                boolean stuck = !isDue(p) && awkward.contains(p);
                if (!stuck && (!isDue(p) || hasSupport(player, task))) {
                    continue;
                }
                Set<BlockPos> tried = triedHelpers.getOrDefault(p, Set.of());
                start = tried.size() >= MAX_REMOVALS || task.state.getBlock() instanceof Fallable ? null
                        : Placement.helpers(player, wish(player, task), s -> isOpen(level, s) && !tried.contains(s)).stream().findFirst().orElse(null);
            }
            Chain chain = start == null ? null : anchor(level, start);
            if (chain == null) {
                helperAt.remove(p);
                if (isDue(p)) {
                    putOff(p);
                }
            } else if (begun || bestChain == null || chain.length < bestChain.length) {
                best = p;
                bestStart = start;
                bestChain = chain;
                if (begun || chain.length == 1) {
                    break;
                }
            }
        }
        if (best == null) {
            return null;
        }
        triedHelpers.computeIfAbsent(best, p -> new HashSet<>()).add(bestStart);
        helperAt.put(best, bestStart);
        helperFor.put(bestChain.first, best);
        return new Task(bestChain.first, block, true, true);
    }

    /** Gives up on the block that was to be put up next to this place. */
    private void noHelper(BlockPos place) {
        helperAt.remove(place);
        putOff(place);
    }

    private boolean isOpen(Level level, BlockPos p) {
        return !blueprint.fills(p) && level.getBlockState(p).canBeReplaced();
    }

    /** A line of blocks from something solid to a place. */
    private record Chain(BlockPos first, int length) { }

    private Chain anchor(Level level, BlockPos start) {
        Deque<BlockPos> queue = new ArrayDeque<>(List.of(start));
        Map<BlockPos, Integer> lengths = new HashMap<>(Map.of(start, 1));
        while (!queue.isEmpty() && lengths.size() < HELPER_SEARCH) {
            BlockPos p = queue.poll();
            for (Direction d : Direction.values()) {
                BlockPos next = p.relative(d);
                if (Placement.isSupport(level, next) && !isTower(next)) {
                    return new Chain(p, lengths.get(p));
                }
                if (contains(next) && isOpen(level, next) && lengths.putIfAbsent(next, lengths.get(p) + 1) == null) {
                    queue.add(next);
                }
            }
        }
        return null;
    }

    /** Does one of these things, or goes to where that is possible. */
    private void attempt(Minecraft client, LocalPlayer player, List<Task> tasks, Runnable otherwise) {
        if (!tasks.isEmpty() && tasks.get(0).state != Blocks.SCAFFOLDING.defaultBlockState()) {
            putAwayScaffolding(player);
        }
        if (tasks.isEmpty()) {
            otherwise.run();
        } else if (!tryHere(client, player, tasks)) {
            scan = new Scan(tasks, otherwise);
        }
    }

    /** False when nothing can be done from here. */
    private boolean tryHere(Minecraft client, LocalPlayer player, List<Task> tasks) {
        Stand here = here(player);
        if (!heading.isEmpty() && !arrived) {
            arrived = true;
            visits.merge(here.feet, 1, Integer::sum);
        }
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
            // The place was judged from the middle of the block, and a click can depend on a few hundredths.
            if (Walker.flatDistance(player, feet) > ROUGH) {
                Walker.steer(client.options, player, feet.x() + 0.5, feet.z() + 0.5);
            } else {
                // Too near for that, which lets go of the keys within 0.08 either way. It used to stand here and wait.
                creeping = true;
                Walker.creep(client.options, player, feet.x() + 0.5, feet.z() + 0.5, !player.level().getBlockState(here.feet.below()).is(Blocks.SCAFFOLDING));
            }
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
        if (task.state == null && stage == Stage.LAYER && !isTower(task.pos) && !isPlanned(task.pos) && s.feet.getY() < Objects.requireNonNullElse(missing.ceilingKey(layer), layer)) {
            // From above, since the player would need the block again to get out.
            return false;
        }
        if (task.state != null) {
            return !refusals.contains(new Refusal(s.feet, task.pos)) && click(player, s, task, now) != null;
        }
        if (openable.contains(task.pos)) {
            // Not from on it or in it, since it would give way or push the player.
            return !s.feet.equals(task.pos) && !s.feet.below().equals(task.pos) && !s.feet.above().equals(task.pos)
                    && walker.canUse(player, s.eye, task.pos);
        }
        if (isTower(task.pos) && (s.feet.getY() > task.pos.getY() + 1 || isTower(s.feet) || isTower(s.feet.below()))) {
            // Whoever is on it would fall.
            return false;
        }
        if (now && isUnder(player, task.pos) || s.feet.below().equals(task.pos)) {
            return scaffold.containsKey(task.pos) && isSafeBelow(player.level(), task.pos) && walker.canAim(player, s.eye, task.pos);
        }
        return walker.canAim(player, s.eye, task.pos) && (stage != Stage.CLEAN_UP || task.state != null || daring || breakingIn
                || !scaffold.containsKey(task.pos) || isPlanned(task.pos) || !hasExit(player, s.feet, null) || hasExit(player, s.feet, task.pos));
    }

    private static Placement.Click click(LocalPlayer player, Stand s, Task task, boolean now, Placement.Wish wish) {
        Placement.Click click = Placement.find(player, s.eye, player.getEyeHeight(Pose.STANDING) - player.getEyeHeight(Pose.CROUCHING), s.body, wish, now);
        // Whoever sneaks on scaffolding goes down in it.
        return click != null && click.sneak() && player.level().getBlockState(s.feet.below()).is(Blocks.SCAFFOLDING) ? null : click;
    }

    private Placement.Click click(LocalPlayer player, Stand s, Task task, boolean now) {
        return closesWayDown(s, task) ? null : click(player, s, task, now, wish(player, task));
    }

    /** Whether someone up here would shut the hole above the blocks they climbed on. Allowed when nothing else worked. */
    private boolean closesWayDown(Stand s, Task task) {
        BlockPos p = task.pos;
        return stage == Stage.LAYER && task.state != null && !task.helper && !Blueprint.isTurnable(task.state)
                && s.feet.getY() >= p.getY() && p.getY() - waypoint.y() > SAFE_FALL && scaffold.containsKey(p.below())
                && !isTower(p.below()) && towers.height() > spareScaffolding(Minecraft.getInstance().player) + standing()
                && !blueprint.encloses(p.below()) && !later.containsKey(p) && blueprint.plan().containsKey(p);
    }

    /** Whether the player can walk, drop or dig down from here to the ground without putting up anything, and without this block. */
    private boolean hasExit(LocalPlayer player, BlockPos feet, BlockPos without) {
        return leadsTo(player, feet, without, p -> !isInside(p) && p.getY() <= waypoint.y() + 1 && !scaffold.containsKey(p.below()));
    }

    /** Whether the player is in a closed room of the building and can walk out where it took something out, without putting up anything. */
    private boolean hasOpening(LocalPlayer player) {
        BlockPos feet = here(player).feet;
        return blueprint.encloses(feet) && leadsTo(player, feet, null, p -> blueprint.fills(p) || !blueprint.encloses(p));
    }

    private boolean leadsTo(LocalPlayer player, BlockPos feet, BlockPos without, Predicate<BlockPos> there) {
        WorldView view = walker.look(player);
        Deque<BlockPos> queue = new ArrayDeque<>(List.of(feet));
        Set<BlockPos> seen = new HashSet<>(queue);
        while (!queue.isEmpty() && seen.size() < EXIT_SEARCH) {
            BlockPos p = queue.poll();
            if (there.test(p)) {
                return true;
            }
            List<BlockPos> steps = new ArrayList<>();
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos next = p.relative(d);
                if (isRoom(view, next, without) && isRoom(view, next.above(), without)) {
                    steps.add(landing(view, next, without));
                } else if (isRoom(view, p.above(2), without) && isRoom(view, next.above(), without) && isRoom(view, next.above(2), without)) {
                    steps.add(next.above());
                }
            }
            if (scaffold.containsKey(p.below())) {
                // It digs itself down.
                steps.add(landing(view, p.below(), without));
            } else if (view.now(p.getX(), p.getY() - 1, p.getZ()).climbable()) {
                steps.add(p.below());
            }
            if (view.now(p.getX(), p.getY(), p.getZ()).climbable() && isRoom(view, p.above(2), without)) {
                steps.add(p.above());
            }
            for (BlockPos next : steps) {
                if (next != null && seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return false;
    }

    /** Where someone who steps here comes to stand, or null when that is too far down. */
    private BlockPos landing(WorldView view, BlockPos p, BlockPos without) {
        for (int i = 0; i <= SAFE_FALL; i++) {
            BlockPos floor = p.below(i + 1);
            Cell cell = view.now(floor.getX(), floor.getY(), floor.getZ());
            if (cell.danger()) {
                return null;
            }
            if (!isRoom(view, floor, without) || cell.climbable() || cell.water()) {
                return p.below(i);
            }
        }
        return null;
    }

    private static boolean isRoom(WorldView view, BlockPos p, BlockPos without) {
        Cell cell = view.now(p.getX(), p.getY(), p.getZ());
        return p.equals(without) || cell.passable() || cell.door();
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
        if (Lag.DEBUG && (Lag.ALL || stage.ordinal() >= Stage.COME_DOWN.ordinal() || left() < 12)) {
            System.out.println("BENCH DO " + stage + " " + (task.state == null ? "dig" : "place " + task.state.getBlock().getName().getString()) + (task.helper ? " helper" : "")
                    + " at " + task.pos.toShortString() + " from " + player.blockPosition().toShortString() + " left " + left() + " mine " + scaffold.size()
                    + " relaxed " + relaxed + " grounded " + grounded + " daring " + daring + " cleanups " + cleanups + " repairs " + repairs);
        }
        if (task.state == null && openable.contains(task.pos)) {
            openings.merge(task.pos, 1, Integer::sum);
            walker.rest(client);
            walker.use(client, player, task.pos);
            pause = 2 * PLACE_TICKS;
            progressed();
        } else if (task.state == null) {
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
            boolean tower = isTower(digging);
            if (scaffold.remove(digging) != null) {
                if (stage == Stage.CLEAN_UP) {
                    removals.merge(digging, 1, Integer::sum);
                    // Columns of scaffolding come down as a whole.
                    inVain += tower ? 0 : 1;
                    if (scaffold.size() < fewest) {
                        // Fewer are left than ever before, so standing here again was worth it and no going in circles.
                        fewest = scaffold.size();
                        inVain = 0;
                        removals.clear();
                    }
                }
                uncovered.merge(digging, 1, Integer::sum);
                if (stage == Stage.LAYER) {
                    Integer y = missing.ceilingKey(layer);
                    buriedLeft.computeIfPresent(y == null ? layer : y, (key, count) -> count - 1);
                    takenBefore.put(digging.immutable(), y == null ? layer : y);
                }
            }
            wrong.remove(digging);
            pause = stage == Stage.CLEAN_UP ? 2 * PLACE_TICKS : 1;
            if (tower) {
                toppled(digging);
            }
            digging = null;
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
        if (Blueprint.dependsOnLook(task.state) && !(task.equals(aimed) && here.feet.equals(aimedFrom) && ticks - aimedAt <= AIM_LASTS)) {
            // The server has to know which way the player looks before the click. After walking elsewhere it has to look again.
            aimed = task;
            aimedFrom = here.feet;
            aimedAt = ticks;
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
        if (Lag.DEBUG && Blueprint.isTurnable(task.state)) {
            System.out.println("BENCH CLICK " + task.state + " at " + task.pos.toShortString() + " on " + click.hit().getBlockPos().toShortString() + " " + click.hit().getDirection()
                    + " point " + click.hit().getLocation() + " from " + player.position() + " yaw " + player.getYRot() + " pitch " + player.getXRot() + " sneak " + click.sneak());
        }
        if (client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, click.hit()).consumesAction()) {
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
        }
        // Someone may be standing there, so wait longer every time. In the player's own world the first answer comes at
        // once, as it does for breaking. What it will stand on gets the full time, to be sure that it is there.
        int again = tries.get(task.pos);
        pause = again == 1 && !task.helper && !walker.hasBreakPause() ? QUICK_TICKS : PLACE_TICKS * again;
    }

    /** Looks at what has become of the last click. */
    private void check(LocalPlayer player) {
        Task task = lastPlaced;
        lastPlaced = null;
        BlockState state = player.level().getBlockState(task.pos);
        BlockState wanted = blueprint.plan().get(task.pos);
        if (Lag.DEBUG && Blueprint.isTurnable(task.state)) {
            System.out.println("BENCH CLICKED " + task.pos.toShortString() + " is now " + state);
        }
        if (wanted == null) {
            if (!state.is(task.state.getBlock())) {
                return;
            }
            if (task.helper) {
                scaffold.put(task.pos, state.getBlock());
                BlockPos place = helperFor.get(task.pos);
                if (place != null && task.pos.equals(helperAt.get(place))) {
                    helperAt.remove(place);
                    later.remove(place);
                }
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
        int left = left() + wrong.size() + (stage == Stage.CLEAN_UP ? scaffold.size() : 0);
        if (left < leastLeft) {
            // Only this counts. Something that is taken out and put back can go on for ever.
            leastLeft = left;
            visits.clear();
            fruitless = 0;
            setAside = 0;
        }
        badStands.clear();
        refusals.clear();
        tries.clear();
        trouble = 0;
        unreachable = 0;
        idle = 0;
        startsOver = 0;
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
        if (!loads.isEmpty()) {
            Load load = loads.get(0);
            collect(client, player, load, need.containsKey(load.result) ? CollectJob.Mode.WAIT : CollectJob.Mode.EVERYTHING);
            return;
        }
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
        scaffold.keySet().removeIf(p -> !isScaffold(player.level(), p) && !(isTower(p) && player.level().getBlockState(p).is(Blocks.SCAFFOLDING)));
        if (Lag.DEBUG) {
            System.out.println("BENCH WHY " + whys + " of " + ticks);
            scaffold.keySet().forEach(q -> System.out.println("BENCH LEFT " + q.toShortString() + " " + player.level().getBlockState(q).getBlock().getName().getString()
                    + " encloses " + blueprint.encloses(q) + " removals " + removals.getOrDefault(q, 0) + " due " + isDue(q) + " brokeIn " + brokeIn + " cleanups " + cleanups));
        }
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
        int boxes = depot.borrowed(player);
        if (boxes > 0) {
            text.append(boxes == 1 ? " You still carry a shulker box" : " You still carry " + boxes + " shulker boxes").append(" from ")
                    .append(storage == null ? "the chests." : storage.name() + ".");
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
        /** Where scaffolding could go, when nothing can be done without. */
        private Deque<BlockPos> spots;
        private BlockPos spot;
        private int spotHeight;
        private int most;

        Scan(List<Task> tasks, Runnable otherwise) {
            this.tasks = tasks.subList(0, Math.min(tasks.size(), SCAN_TASKS));
            this.otherwise = otherwise;
        }

        void advance(Minecraft client, LocalPlayer player) {
            long end = System.nanoTime() + SCAN_NANOS;
            WorldView view = walker.look(player);
            boolean canFloat = config.placing && helperBlock(player) != null;
            while (System.nanoTime() < end) {
                if (next >= tasks.size() && found.isEmpty() && !floating && judge(player)) {
                    continue;
                }
                if (spot != null) {
                    scan = null;
                    begin(player);
                    return;
                }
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

        /** Finds the place for a tower from which most can be done, one place at a time. False when that is finished. */
        private boolean judge(LocalPlayer player) {
            if (spots == null) {
                Task first = tasks.get(0);
                boolean building = first.state != null && stage.ordinal() < Stage.COME_DOWN.ordinal();
                boolean clearing = first.state == null && stage == Stage.CLEAN_UP && !isTower(first.pos);
                boolean useful = (building || clearing) && config.placing && raising == null && toppling == null && towersPut < MAX_TOWERS
                        && useless <= MAX_FAILURES && first.pos.getY() - waypoint.y() >= Towers.LOW && available(player) > 0;
                spots = useful ? towers.around(player.level(), tasks.get(0).pos, badTowers) : new ArrayDeque<>();
            }
            BlockPos base = spots.poll();
            if (base == null) {
                return false;
            }
            int height = Math.min(available(player), towers.height(base));
            Set<Task> doable = new HashSet<>();
            for (int y = Math.max(base.getY() + 1 + Towers.standing(player.level(), base), tasks.get(0).pos.getY() - 3); y <= Math.min(base.getY() + height, tasks.get(0).pos.getY() + 2); y++) {
                Vec3 feet = new Vec3(base.getX() + 0.5, y, base.getZ() + 0.5);
                Stand stand = new Stand(base.atY(y), feet.add(0, player.getEyeHeight(Pose.STANDING), 0),
                        player.getDimensions(Pose.STANDING).makeBoundingBox(feet));
                if (canDo(player, stand, tasks.get(0), false)) {
                    tasks.stream().filter(t -> !doable.contains(t) && canDo(player, stand, t, false)).forEach(doable::add);
                }
                if (doable.size() > most || doable.size() == most && most > 0 && y - base.getY() < spotHeight) {
                    // No higher than that takes, so that there is enough for others.
                    most = doable.size();
                    spot = base;
                    spotHeight = y - base.getY();
                }
            }
            return true;
        }

        /** Counts what stands elsewhere as well, since that can be taken down. */
        private int available(LocalPlayer player) {
            return spareScaffolding(player) + standing();
        }

        private void begin(LocalPlayer player) {
            boolean helped = left() < leftAtTower || leftAtTower == 0;
            if (!beginTower(player, spot, spotHeight)) {
                badTowers.add(spot);
            } else {
                useless = helped ? 0 : useless + 1;
                leftAtTower = left();
            }
        }

        private void finish(Minecraft client) {
            scan = null;
            if (!found.isEmpty()) {
                // While it takes them away, first by ladders and stairs, since every block it puts up is one more to get.
                sparing = !floating && progress >= sparingFrom && (stage == Stage.CLEAN_UP
                        || stage.ordinal() < Stage.COME_DOWN.ordinal() && !bases(client.player).isEmpty());
                go(client, found, tasks);
                return;
            }
            if (stage.ordinal() < Stage.COME_DOWN.ordinal() && clearLeaves(client.level, tasks)) {
                stage = Stage.DIG;
                return;
            }
            if (Lag.DEBUG) {
                System.out.println("BENCH NOSTAND " + stage + " layer " + layer + " relaxed " + relaxed + " desperate " + desperate + " grounded " + grounded
                        + " floating " + floating + " places " + all + " no way down " + noWay + " tried " + tried + " refusals " + refusals.size() + " bad " + badStands.size() + " at " + client.player.blockPosition().toShortString() + " trouble " + trouble + " unreachable " + unreachable + " tasks "
                        + tasks.stream().map(t -> t.pos.toShortString() + (t.state == null ? " dig" : " " + t.state.getBlock().getName().getString()) + (t.helper ? " helper" : "")).toList());
            }
            if (Lag.DEBUG) {
                for (Task t : tasks) {
                    StringBuilder around = new StringBuilder("BENCH AROUND " + t.pos.toShortString() + " is " + client.level.getBlockState(t.pos).getBlock().getName().getString());
                    for (Direction d : Direction.values()) {
                        BlockPos n = t.pos.relative(d);
                        around.append(", ").append(d).append(' ').append(client.level.getBlockState(n).getBlock().getName().getString())
                                .append(scaffold.containsKey(n) ? " (mine)" : "").append(Placement.isSupport(client.level, n) ? " support" : "");
                    }
                    System.out.println(around);
                }
            }
            tasks.forEach(t -> putOff(t.pos));
            tasks.stream().filter(t -> t.state != null && Blueprint.isTurnable(t.state)).forEach(t -> awkward.add(t.pos));
            badStands.clear();
            otherwise.run();
        }

        private int noWay, tried, all;

        private void look(LocalPlayer player, WorldView view, Task task) {
            int count = 0;
            BlockPos from = player.blockPosition();
            List<BlockPos> places = new ArrayList<>();
            for (BlockPos p : BlockPos.betweenClosed(task.pos.offset(-4, -5, -4), task.pos.offset(4, 4, 4))) {
                Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
                boolean solid = (!floor.passable() || floor.climbable()) && floor.top() > 0 && !floor.danger();
                if (badStands.contains(p) || visits.getOrDefault(p, 0) >= MAX_VISITS || !isFree(view, p) || !isFree(view, p.above())
                        || solid == floating || floating && !view.canPlace(p.getX(), p.getY() - 1, p.getZ())) {
                    continue;
                }
                places.add(p.immutable());
            }
            // From the outside if possible, or the player has to climb out in the end.
            places.sort(Comparator.comparing((BlockPos p) -> task.state != null && isInside(p) && p.getY() < task.pos.getY())
                    // Not from one of its own blocks where the building itself will do.
                    .thenComparing(p -> stage == Stage.CLEAN_UP && scaffold.containsKey(p.below()))
                    .thenComparingDouble(p -> p.distSqr(from)));
            all += places.size();
            for (BlockPos p : places) {
                double top = floating ? 1 : view.now(p.getX(), p.getY() - 1, p.getZ()).top();
                Vec3 feet = new Vec3(p.getX() + 0.5, p.getY() - 1 + top, p.getZ() + 0.5);
                if ((grounded || stage == Stage.CLEAN_UP) && !breakingIn && !isWayDown(player.level(), p) && !(floating && canPillar(player.level(), p))
                        && !(stage == Stage.CLEAN_UP && !floating && !scaffold.containsKey(p.below()))) {
                    noWay++;
                    continue;
                }
                tried++;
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
