package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.CraftPlanner;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/**
 * Builds a house. Whatever is missing is gathered first and made at a crafting table next to the site. What is left to
 * do is always read from the world, so that a house can be finished later.
 */
final class BuildingJob implements Job {
    /** Closer than this the site is in sight, and a table counts as standing next to it. */
    private static final int NEAR = 24;
    private static final int BENCH_RANGE = 8;
    private static final int STAND_RANGE = 4;
    /** Trees and stone this close to the house are left alone. */
    private static final int CLEARANCE = 5;
    private static final int COBBLESTONE = 8;
    private static final int WOOL = 3;
    private static final int SHEEP_RANGE = 48;
    private static final int MAX_TRIPS = 4;
    private static final int PLACE_TICKS = 4;
    private static final int AIM_TICKS = 2;
    private static final int JUMP_TICKS = 40;
    /** A little less than the height of a jump. */
    private static final double JUMP = 1.1;
    private static final int MAX_TRIES = 6;
    private static final double CENTERED = 0.06;
    private static final int MAX_CENTERING = 20;
    private static final int MAX_TROUBLE = 60;
    private static final List<Item> STONES = List.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.BLACKSTONE);

    /** One thing to do from one place: a piece to place or, without one, a block to break. */
    private record Task(House.Piece piece, BlockPos pos) { }

    /** A block that the game doesn't let the player place from here, for whatever reason. */
    private record Refusal(BlockPos feet, BlockPos pos) { }

    /** Somewhere to stand, with the eyes and body the player would have there. */
    private record Stand(BlockPos feet, Vec3 eye, AABB body, double lift) {
        Stand raised() {
            return new Stand(feet, eye.add(0, JUMP, 0), body.move(0, JUMP, 0), JUMP);
        }
    }

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final CraftPlanner<Item> planner;
    private final String name;
    private final House house;
    private final Waypoints.Waypoint site;
    private final Goal nearby;
    /** Where the player keeps materials, or null, and what is in the chests there. */
    private final Storage storage;
    private final Depot depot;
    private int taken;
    private boolean stocked;

    /** The gathering or crafting that is going on, or null. */
    private Job part;
    private final Pickup pickup;
    private boolean picking;
    private boolean surveyed;
    /** Where blocks had to be cleared away when building began. */
    private Set<BlockPos> natural = Set.of();
    private List<House.Piece> missing;
    private int total;
    /** The crafting table by the site. */
    private BlockPos bench;
    private boolean ownBench;
    private final Set<BlockPos> badBenches = new HashSet<>();
    private String lastWork = "";
    private int trips;

    private BlockPos digging;
    private int digTicks;
    private int digLimit;
    private Task aimed;
    private int jumping;
    private List<Task> jumpFor = List.of();
    /** The places that the player is on the way to one of. */
    private List<Stand> heading = List.of();
    private final Set<BlockPos> badStands = new HashSet<>();
    private House.Piece lastPlaced;
    private final Map<BlockPos, Integer> tries = new HashMap<>();
    private final Set<Refusal> refusals = new HashSet<>();
    private int trouble;
    private int centering;
    private int pause;

    BuildingJob(Walker walker, Config config, Waypoints waypoints, CraftPlanner<Item> planner, String name,
                Waypoints.Waypoint waypoint, House house, Storage storage) {
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.planner = planner;
        this.name = name;
        this.house = house;
        this.storage = storage;
        this.stocked = storage == null;
        this.depot = new Depot(walker, config);
        this.pickup = new Pickup(walker);
        this.site = new Waypoints.Waypoint(waypoint.dimension(), waypoint.x(), waypoint.y(), waypoint.z(),
                House.RADIUS, House.RADIUS);
        this.nearby = new Goal.Near(new Pos(waypoint.x(), waypoint.y(), waypoint.z()), 5);
    }

    // What is needed

    /**
     * What the player still has to get.
     *
     * @param logs    oak logs to chop
     * @param stone   stone to mine
     * @param pickaxe whether that takes a new pickaxe
     * @param bed     whether wool is needed for a bed, or the bed itself
     * @param items   what to craft in this order, apart from the bed
     */
    private record Needs(int logs, int stone, boolean pickaxe, boolean bed, Map<Item, Integer> items) {
        boolean crafting() {
            return bed || !items.isEmpty();
        }
    }

    private Needs needs(LocalPlayer player) {
        return needs(player, CraftingJob.carried(player));
    }

    private Needs needs(LocalPlayer player, Map<Item, Integer> carried) {
        Function<Item, Integer> lacking = item -> Math.max(0,
                (int) missing.stream().filter(p -> p.item() == item).count() - carried.getOrDefault(item, 0));
        int chests = lacking.apply(Items.CHEST), furnaces = lacking.apply(Items.FURNACE);
        int doors = lacking.apply(Items.OAK_DOOR), tables = ownBench ? 0 : lacking.apply(Items.CRAFTING_TABLE);
        boolean bed = missing.stream().anyMatch(p -> p.item() == null)
                && carried.keySet().stream().noneMatch(BuildingJob::isBed);
        int stone = furnaces * COBBLESTONE - STONES.stream().mapToInt(i -> carried.getOrDefault(i, 0)).sum();
        boolean pickaxe = stone > 0 && !Tools.canHarvest(player, Blocks.STONE.defaultBlockState());

        int planks = (int) missing.stream().filter(p -> p.item() == Items.OAK_PLANKS).count();
        // Three for the pickaxe itself and two for its sticks. The door recipe makes three doors.
        int forParts = 8 * chests + (bed ? 3 : 0) + 6 * doors + 4 * tables + (pickaxe ? 5 : 0);
        int planksToMake = Math.max(0, planks + forParts - carried.getOrDefault(Items.OAK_PLANKS, 0));
        int logs = (int) missing.stream().filter(p -> p.item() == Items.OAK_LOG).count()
                + (planksToMake + 3) / 4 - carried.getOrDefault(Items.OAK_LOG, 0);

        Map<Item, Integer> items = new LinkedHashMap<>();
        items.put(Items.WOODEN_PICKAXE, pickaxe ? 1 : 0);
        items.put(Items.CHEST, chests);
        items.put(Items.FURNACE, furnaces);
        items.put(Items.OAK_DOOR, doors);
        items.put(Items.CRAFTING_TABLE, tables);
        items.put(Items.OAK_PLANKS, lacking.apply(Items.OAK_PLANKS));
        items.values().removeIf(count -> count == 0);
        return new Needs(Math.max(0, logs), Math.max(0, stone), pickaxe, bed, items);
    }

    private static boolean isBed(Item item) {
        return new ItemStack(item).is(ItemTags.BEDS);
    }

    /** Why building can't begin, or null when it can. */
    String problem(LocalPlayer player) {
        Level level = player.level();
        boolean loaded = house.isLoaded(level);
        if (loaded) {
            String problem = house.problem(level, WorldView.protection(config), natural);
            if (problem != null) {
                return "I can't build at " + name + ". " + problem;
            }
        }
        missing = house.missing(level);
        if (loaded && missing.isEmpty()) {
            return "The starter home at " + name + " is already finished.";
        }
        if (player.getAbilities().instabuild || !needs(player).crafting() || storage != null || loaded && findBench(level) != null) {
            return null;
        }
        return canMakeBench(player) ? null
                : "You need 1 wood log in your inventory to start, for the crafting table.";
    }

    private boolean canMakeBench(LocalPlayer player) {
        Map<Item, Integer> carried = CraftingJob.carried(player);
        CraftPlanner.Plan<Item> plan = planner.plan(Items.CRAFTING_TABLE, 1, carried);
        return carried.containsKey(Items.CRAFTING_TABLE) || plan != null && plan.isPossible();
    }

    // The job

    @Override
    public Waypoints.Waypoint site() {
        return site;
    }

    @Override
    public boolean worksBehindScreen() {
        return part == null ? !depot.isBusy() : part.worksBehindScreen();
    }

    @Override
    public boolean isUsing(Screen screen) {
        return part == null ? depot.isUsing(screen) : part.isUsing(screen);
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
        if (item == Items.OAK_LOG || item == Items.OAK_PLANKS) {
            return Integer.MAX_VALUE;
        }
        boolean furnace = STONES.contains(item) && missing.stream().anyMatch(p -> p.item() == Items.FURNACE)
                && !carries(Minecraft.getInstance().player, Items.FURNACE);
        return Math.max(furnace ? COBBLESTONE : 0, part == null ? 0 : part.reserved(item));
    }

    @Override
    public void failed(String reason) {
        if (part != null) {
            part.failed(reason);
        } else if (depot.isBusy()) {
            depot.failed();
        } else if (!stocked) {
            storage.failed();
        } else if (picking) {
            pickup.failed();
        } else if (!heading.isEmpty()) {
            heading.forEach(s -> badStands.add(s.feet));
            heading = List.of();
        } else {
            stop(Minecraft.getInstance(), reason);
        }
    }

    @Override
    public String title() {
        return "building the starter home at " + name;
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return part == null ? jumping == 0 && depot.pause() : part.pause(client, player);
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        depot.resume();
        if (part != null) {
            part.resume(client, player);
        }
        // The player looks somewhere else now.
        aimed = null;
    }

    @Override
    public void close() {
        if (part != null) {
            part.close();
        }
        depot.close();
    }

    private void stop(Minecraft client, String reason) {
        PathwalkerClient.LOGGER.info("Stopped building at {} with trouble {}, {} bad places to stand, {} refused clicks, "
                + "{} pieces missing, in the way: {}", client.player.position(), trouble, badStands.size(), refusals.size(),
                missing.size(), house.allInTheWay(client.level));
        walker.stop(client, "Stopped building. " + reason + " Use /build starter_home " + name
                + (storage == null ? "" : " storage " + storage.name()) + " to go on.");
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (part != null) {
            part.work(client, player);
            return;
        }
        if (depot.isBusy()) {
            walker.stay(client, player);
            if (!depot.work(client, player)) {
                stop(client, "The " + depot.using() + " was closed.");
            }
            return;
        }
        if (digging != null) {
            dig(client, player);
            return;
        }
        walker.rest(client);
        if (jumping > 0) {
            jump(client, player);
            return;
        }
        if (pause > 0) {
            pause--;
            return;
        }
        if (lastPlaced != null) {
            if (lastPlaced.isDone(player.level())) {
                progressed();
            }
            lastPlaced = null;
        }
        if (picking || !pickup.isEmpty()) {
            picking = pickup.travel(client, player);
            if (!picking) {
                pickup.clear();
            }
            return;
        }
        Level level = player.level();
        boolean here = player.blockPosition().closerThan(house.middle(), NEAR) && house.isLoaded(level);
        if (here) {
            missing = house.missing(level);
            total = Math.max(total, missing.size());
            if (bench != null && !isStored(bench) && !level.getBlockState(bench).is(Blocks.CRAFTING_TABLE)) {
                bench = null;
                ownBench = false;
            }
        }
        boolean creative = player.getAbilities().instabuild;
        if (!stocked && !creative) {
            stock(client, player);
            return;
        }
        Needs needs = needs(player);
        boolean crafting = !creative && needs.crafting();
        // Anything that is still to be gathered is looked for from the site, once it is clear that the house fits there.
        if (crafting && isStored(bench) && (surveyed || !isGathering(player, needs))) {
            prepare(client, player, needs);
            return;
        }
        if (!here) {
            // As asked for, the table is made before setting off.
            if (crafting && bench == null && !surveyed && !carries(player, Items.CRAFTING_TABLE) && canMakeBench(player)) {
                craft(client, Items.CRAFTING_TABLE, 1);
            } else if (surveyed && crafting && gather(client, player, needs)) {
                return;
            } else {
                walker.travel(client, new Target.Place(name, nearby));
            }
            return;
        }
        if (!surveyed) {
            String problem = house.problem(level, WorldView.protection(config), natural);
            if (problem != null) {
                walker.stop(client, "I can't build at " + name + ". " + problem);
                return;
            }
            natural = house.allInTheWay(level);
            surveyed = true;
        }
        if (!crafting) {
            Status.step(client, "Placing blocks");
            Status.progress(client, "Built " + (total - missing.size()) + " of " + total + " pieces");
        }
        if (missing.isEmpty() && house.inTheWay(level).isEmpty()) {
            walker.done(client, "The starter home at " + name + " is finished.");
        } else if (crafting) {
            prepare(client, player, needs);
        } else if (ownBench && bench != null && !creative) {
            // It goes into the house.
            if (!act(client, player, List.of(new Task(null, bench)))) {
                bench = null;
                ownBench = false;
            }
        } else {
            build(client, player);
        }
    }

    // The storage area

    private boolean isStored(BlockPos table) {
        return table != null && storage != null && storage.workshop().tables().contains(table);
    }

    /** Takes what is of use for the house from the chests in the storage area: first finished parts, then planks, then the rest. */
    private void stock(Minecraft client, LocalPlayer player) {
        if (!storage.isDone()) {
            if (!needs(player).crafting()) {
                stocked = true;
                return;
            }
            switch (storage.visit(client, player)) {
                case BUSY -> { }
                case FAILED -> Walker.say(client, "I can't get to " + storage.name() + ", so I go on without what is stored there.", ChatFormatting.YELLOW);
                case FOUND -> {
                    depot.addStorage(storage.chests());
                    bench = storage.workshop().tables().stream().min(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition()))).orElse(null);
                    if (storage.chests().isEmpty()) {
                        Walker.say(client, "There are no chests, barrels or shulker boxes around " + storage.name() + ".", ChatFormatting.YELLOW);
                    } else {
                        Status.step(client, "Looking for materials in the chests around " + storage.name());
                    }
                    depot.look(() -> hasEverything(player));
                }
            }
            return;
        }
        if (depot.isSurprised()) {
            taken = 0;
            depot.look(() -> hasEverything(player));
            return;
        }
        if (taken == 3) {
            stocked = true;
            return;
        }
        Map<Item, Integer> stored = depot.contents(), carried = CraftingJob.carried(player), wanted = new LinkedHashMap<>();
        Needs needs = needs(player);
        switch (taken++) {
            case 0 -> {
                missing.stream().filter(p -> p.item() != null).forEach(p -> wanted.merge(p.item(), 1, Integer::sum));
                if (needs.bed) {
                    stored.keySet().stream().filter(BuildingJob::isBed).findFirst().ifPresent(bed -> wanted.put(bed, 1));
                }
            }
            case 1 -> wanted.put(Items.OAK_PLANKS, carried.getOrDefault(Items.OAK_PLANKS, 0) + 4 * needs.logs);
            default -> {
                wanted.put(Items.OAK_LOG, carried.getOrDefault(Items.OAK_LOG, 0) + needs.logs);
                int stone = needs.stone;
                for (Item item : STONES) {
                    int some = Math.min(stone, stored.getOrDefault(item, 0));
                    wanted.put(item, carried.getOrDefault(item, 0) + some);
                    stone -= some;
                }
                if (needs.bed && SheepJob.wool(carried) < WOOL) {
                    stored.keySet().stream().filter(i -> new ItemStack(i).is(ItemTags.WOOL) && stored.get(i) + carried.getOrDefault(i, 0) >= WOOL)
                            .findFirst().ifPresent(wool -> wanted.put(wool, WOOL));
                }
            }
        }
        depot.take(wanted);
    }

    private boolean hasEverything(LocalPlayer player) {
        Map<Item, Integer> all = new HashMap<>(CraftingJob.carried(player));
        depot.contents().forEach((item, count) -> all.merge(item, count, Integer::sum));
        Needs needs = needs(player, all);
        return needs.logs == 0 && needs.stone == 0 && (!needs.bed || SheepJob.wool(all) >= WOOL);
    }

    // Gathering and crafting

    private void prepare(Minecraft client, LocalPlayer player, Needs needs) {
        if (bench == null) {
            bench = findBench(player.level());
        }
        if (bench == null) {
            setUpBench(client, player);
            return;
        }
        if (gather(client, player, needs)) {
            return;
        }
        if (needs.pickaxe) {
            craft(client, Items.WOODEN_PICKAXE, 1);
        } else if (needs.bed) {
            Map<Item, Integer> carried = CraftingJob.carried(player);
            for (Item item : BuiltInRegistries.ITEM) {
                if (isBed(item) && planner.plan(item, 1, carried) instanceof CraftPlanner.Plan<Item> plan && plan.isPossible()) {
                    craft(client, item, 1);
                    return;
                }
            }
            stop(client, "I can't craft a bed.");
        } else {
            var first = needs.items.entrySet().iterator().next();
            craft(client, first.getKey(), first.getValue());
        }
    }

    private boolean isGathering(LocalPlayer player, Needs needs) {
        return needs.logs > 0 || needs.stone > 0 && !needs.pickaxe || needs.bed && SheepJob.wool(CraftingJob.carried(player)) < WOOL;
    }

    /** Sets off to get the next material that is missing. False when there is none, or when it needs a tool first. */
    private boolean gather(Minecraft client, LocalPlayer player, Needs needs) {
        boolean wool = needs.bed && SheepJob.wool(CraftingJob.carried(player)) < WOOL;
        if (wool && SheepJob.isAnyNear(player, waypoints, SHEEP_RANGE)) {
            // They may be hard to find again later.
            getWool(client);
        } else if (needs.logs > 0) {
            mine(client, "oak_log", needs.logs, Set.of(Blocks.OAK_LOG), p -> CraftingJob.isTree(client.level, p));
        } else if (needs.stone > 0 && !needs.pickaxe) {
            mine(client, "stone", needs.stone, Set.of(Blocks.STONE, Blocks.DEEPSLATE), p -> true);
        } else if (wool) {
            getWool(client);
        } else {
            return false;
        }
        return true;
    }

    private void getWool(Minecraft client) {
        if (begin(client, "wool", "Getting wool for the bed from sheep")) {
            part = new SheepJob(walker, config, waypoints, WOOL, end(client, "wool"));
        }
    }

    private void mine(Minecraft client, String what, int amount, Set<Block> blocks, Predicate<Pos> usable) {
        Predicate<BlockState> isProtected = WorldView.protection(config);
        if (blocks.stream().anyMatch(b -> isProtected.test(b.defaultBlockState()))) {
            stop(client, "I need " + amount + " " + what + ", but it is protected. See /goto protect list.");
        } else if (begin(client, what + amount, "Getting " + amount + " " + what)) {
            part = new MiningJob(walker, config, waypoints, what, blocks, p -> isAway(p) && usable.test(p), amount,
                    end(client, what));
        }
    }

    /** False, after stopping, when the same work has been tried over and over without getting anywhere. */
    private boolean begin(Minecraft client, String work, String message) {
        trips = work.equals(lastWork) ? trips + 1 : 1;
        lastWork = work;
        if (trips > MAX_TRIPS) {
            stop(client, "I keep coming back with too little.");
            return false;
        }
        Status.step(client, message);
        return true;
    }

    private Consumer<String> end(Minecraft client, String what) {
        return problem -> {
            part.close();
            part = null;
            if (problem != null) {
                stop(client, "I couldn't get enough " + what + ". " + problem);
            }
        };
    }

    private boolean isAway(Pos p) {
        return Math.max(Math.abs(p.x() - house.middle().getX()), Math.abs(p.z() - house.middle().getZ())) > CLEARANCE;
    }

    private void craft(Minecraft client, Item item, int amount) {
        part = new CraftingJob(walker, config, waypoints, planner, item, amount,
                p -> bench != null && p.equals(new Pos(bench.getX(), bench.getY(), bench.getZ())), false,
                isStored(bench) ? storage.workshop().tables() : Set.of(), problem -> {
            part.close();
            part = null;
            if (CraftingJob.NO_TABLE.equals(problem) && isStored(bench)) {
                Walker.say(client, "I can't use the crafting table at " + storage.name() + ", so I use one next to the site.", ChatFormatting.YELLOW);
                bench = null;
                return;
            }
            if (problem != null) {
                stop(client, "I couldn't craft " + Recipes.name(item) + ". " + problem);
            }
        });
    }

    private static boolean carries(LocalPlayer player, Item item) {
        return CraftingJob.carried(player).containsKey(item);
    }

    /** A crafting table that already stands next to the site or in the house. */
    private BlockPos findBench(Level level) {
        for (BlockPos p : BlockPos.withinManhattan(house.middle(), 2 * BENCH_RANGE)) {
            if (level.getBlockState(p).is(Blocks.CRAFTING_TABLE) && p.closerThan(house.middle(), BENCH_RANGE)) {
                return p.immutable();
            }
        }
        return null;
    }

    private void setUpBench(Minecraft client, LocalPlayer player) {
        if (!carries(player, Items.CRAFTING_TABLE)) {
            if (canMakeBench(player)) {
                craft(client, Items.CRAFTING_TABLE, 1);
            } else {
                stop(client, "I need 1 wood log for the crafting table.");
            }
            return;
        }
        Level level = player.level();
        while (true) {
            BlockPos spot = benchSpot(level);
            if (spot == null) {
                stop(client, "There is no room for a crafting table next to the site.");
                return;
            }
            House.Piece piece = new House.Piece(spot, Items.CRAFTING_TABLE, s -> s.is(Blocks.CRAFTING_TABLE), Set.of(), true);
            if (act(client, player, List.of(new Task(piece, spot)))) {
                ownBench = true;
                return;
            }
            badBenches.add(spot);
        }
    }

    /** The closest free spot around the house that leaves room to walk around it. */
    private BlockPos benchSpot(Level level) {
        List<BlockPos> spots = new ArrayList<>();
        BlockPos middle = house.middle();
        int far = House.RADIUS + 4;
        for (BlockPos p : BlockPos.betweenClosed(middle.offset(-far, -3, -far), middle.offset(far, 3, far))) {
            int dx = Math.abs(p.getX() - middle.getX()), dz = p.getZ() - middle.getZ();
            boolean inFront = dx <= 1 && dz > 0;
            if (Math.max(dx, Math.abs(dz)) > House.RADIUS + 1 && !inFront && !badBenches.contains(p)
                    && level.getBlockState(p).isAir() && level.getBlockState(p.above()).isAir()
                    && level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP)) {
                spots.add(p.immutable());
            }
        }
        return spots.stream().min(Comparator.comparingDouble(p -> p.distSqr(middle))).orElse(null);
    }

    // Building

    private void build(Minecraft client, LocalPlayer player) {
        Level level = player.level();
        List<BlockPos> wrong = house.inTheWay(level);
        if (!wrong.isEmpty()) {
            // The floor is swapped block by block, so that there is always something to stand on.
            boolean floor = wrong.get(0).getY() < house.middle().getY();
            List<House.Piece> holes = !floor ? List.of() : house.next(level).stream()
                    .filter(p -> level.getBlockState(p.pos()).isAir() && p.pos().getY() < house.middle().getY()).toList();
            if (!holes.isEmpty() && act(client, player, tasks(holes))) {
                return;
            }
            String problem = house.problem(level, WorldView.protection(config), natural);
            if (problem != null) {
                stop(client, problem);
            } else if (!act(client, player, digs(wrong)) && !act(client, player, digs(house.allInTheWay(level).stream()
                    .filter(p -> floor || p.getY() >= house.middle().getY()).toList()))) {
                // Leaves lower down can hide the ones above, which is why any block will do.
                stop(client, "I can't get to the block at " + wrong.get(0).toShortString() + " to clear it away.");
            }
            return;
        }
        List<House.Piece> next = house.next(level);
        if (!act(client, player, tasks(next)) && !act(client, player, digs(leaves(level, next.get(0).pos())))) {
            stop(client, "I can't find a place to put the block at " + next.get(0).pos().toShortString() + " from.");
        }
    }

    /** Natural leaves around the house, which can hide the place for a block, beginning with the closest to it. */
    private List<BlockPos> leaves(Level level, BlockPos pos) {
        int far = House.RADIUS + 2;
        var keep = WorldView.protection(config);
        return BlockPos.betweenClosedStream(house.middle().offset(-far, 0, -far), house.middle().offset(far, House.RADIUS + 4, far))
                .filter(p -> {
                    BlockState state = level.getBlockState(p);
                    return state.is(BlockTags.LEAVES) && !state.getValueOrElse(LeavesBlock.PERSISTENT, false) && !keep.test(state);
                }).map(BlockPos::immutable).sorted(Comparator.comparingDouble(p -> p.distSqr(pos))).toList();
    }

    private static List<Task> digs(List<BlockPos> blocks) {
        return blocks.stream().map(p -> new Task(null, p)).toList();
    }

    private static List<Task> tasks(List<House.Piece> pieces) {
        return pieces.stream().map(p -> new Task(p, p.pos())).toList();
    }

    /**
     * Does one of these things, or goes to where that is possible. Prefers what can be done on the spot, and jumps only
     * to place something when there is no other way. False when nothing works.
     */
    private boolean act(Minecraft client, LocalPlayer player, List<Task> tasks) {
        if (trouble > MAX_TROUBLE) {
            return false;
        }
        Stand here = here(player);
        for (Task task : tasks) {
            if (canDo(player, here, task, true)) {
                perform(client, player, task);
                return true;
            }
        }
        if (!heading.isEmpty()) {
            Pos feet = new Pos(here.feet.getX(), here.feet.getY(), here.feet.getZ());
            if (Walker.flatDistance(player, feet) > CENTERED && ++centering < MAX_CENTERING) {
                // The place was judged from the middle of the block.
                Walker.steer(client.options, player, feet.x() + 0.5, feet.z() + 0.5);
                return true;
            }
            // It looked good from afar, but it isn't.
            heading = List.of();
            if (canJump(player, here) && tasks.stream().anyMatch(t -> canDo(player, here.raised(), t, true))) {
                // Or only from a little higher up.
                jumpFor = tasks;
                jumping = JUMP_TICKS;
                return true;
            }
            badStands.add(here.feet);
        }
        List<Stand> stands = stands(player);
        if (go(client, stands.stream().filter(s -> tasks.stream().anyMatch(t -> canDo(player, s, t, false))).toList())) {
            return true;
        }
        if (canJump(player, here) && tasks.stream().anyMatch(t -> canDo(player, here.raised(), t, true))) {
            jumpFor = tasks;
            jumping = JUMP_TICKS;
            return true;
        }
        return go(client, stands.stream().filter(s -> canJump(player, s)
                && tasks.stream().anyMatch(t -> canDo(player, s.raised(), t, false))).toList());
    }

    /** Sets off to the easiest of these places to reach. False when there are none. */
    private boolean go(Minecraft client, List<Stand> stands) {
        if (stands.isEmpty()) {
            return false;
        }
        trouble++;
        centering = 0;
        heading = stands;
        walker.travel(client, new Target.Spot("a place to build from", new Goal.AnyOf(stands.stream()
                .map(s -> new Pos(s.feet.getX(), s.feet.getY(), s.feet.getZ())).toList())));
        return true;
    }

    private static Stand here(LocalPlayer player) {
        Pos feet = Walker.feet(player);
        return new Stand(new BlockPos(feet.x(), feet.y(), feet.z()), player.getEyePosition(), player.getBoundingBox(), 0);
    }

    /** All places around the house to stand. */
    private List<Stand> stands(LocalPlayer player) {
        WorldView view = walker.look(player);
        List<Stand> stands = new ArrayList<>();
        int range = House.RADIUS + STAND_RANGE;
        for (BlockPos p : BlockPos.betweenClosed(house.middle().offset(-range, -4, -range), house.middle().offset(range, 5, range))) {
            Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
            if (badStands.contains(p) || floor.passable() || floor.top() <= 0 || floor.danger()
                    || !isOpen(view, p) || !isOpen(view, p.above())) {
                continue;
            }
            Vec3 feet = new Vec3(p.getX() + 0.5, p.getY() - 1 + floor.top(), p.getZ() + 0.5);
            stands.add(new Stand(p.immutable(), feet.add(0, player.getEyeHeight(), 0),
                    player.getBoundingBox().move(feet.subtract(player.position())), 0));
        }
        return stands;
    }

    private static boolean isOpen(WorldView view, BlockPos p) {
        Cell cell = view.now(p.getX(), p.getY(), p.getZ());
        return cell.passable() && !cell.danger() && !cell.water();
    }

    private boolean canJump(LocalPlayer player, Stand s) {
        return !badStands.contains(s.feet) && isOpen(walker.look(player), s.feet.above(2));
    }

    private boolean canDo(LocalPlayer player, Stand s, Task task, boolean now) {
        if (task.piece != null) {
            return !refusals.contains(new Refusal(s.feet, task.pos))
                    && Placer.find(player, s.eye, s.body, task.piece, now) != null;
        }
        return s.lift == 0 && !s.feet.below().equals(task.pos) && !(now && isUnder(player, task.pos))
                && walker.canAim(player, s.eye, task.pos);
    }

    private static boolean isUnder(LocalPlayer player, BlockPos p) {
        AABB body = player.getBoundingBox();
        return p.getY() < player.getY() && body.maxX > p.getX() && body.minX < p.getX() + 1
                && body.maxZ > p.getZ() && body.minZ < p.getZ() + 1;
    }

    private void perform(Minecraft client, LocalPlayer player, Task task) {
        heading = List.of();
        if (task.piece == null) {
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
        if (player.level().getBlockState(digging).isAir()) {
            walker.rest(client);
            if (digging.equals(bench)) {
                pickup.add(digging);
                pause = Pickup.DROP_TICKS;
                bench = null;
                ownBench = false;
            } else {
                pause = PLACE_TICKS;
            }
            digging = null;
            progressed();
            return;
        }
        if (!walker.dig(client, player, digging) || ++digTicks > digLimit) {
            walker.rest(client);
            digging = null;
            badStands.add(here(player).feet);
            pause = PLACE_TICKS;
        }
    }

    private void place(Minecraft client, LocalPlayer player, Task task) {
        House.Piece piece = task.piece;
        if (!hold(client, player, piece)) {
            // Used up or thrown away. The next look at the inventory shows what is missing.
            pause = PLACE_TICKS;
            return;
        }
        Stand here = here(player);
        BlockHitResult hit = Placer.find(player, here.eye, here.body, piece, true);
        if (hit == null) {
            return;
        }
        Walker.face(player, hit.getLocation());
        if (!piece.looking().isEmpty() && !task.equals(aimed)) {
            // The server has to know which way the player looks before the click.
            aimed = task;
            pause = AIM_TICKS;
            return;
        }
        aimed = null;
        lastPlaced = piece;
        int count = tries.merge(piece.pos(), 1, Integer::sum);
        if (count > MAX_TRIES) {
            PathwalkerClient.LOGGER.info("Can't place {} from {} against {} {}, near {}", piece.pos(), player.position(),
                    hit.getBlockPos(), hit.getDirection(), player.level().getEntities(player, new AABB(piece.pos())));
            tries.remove(piece.pos());
            refusals.add(new Refusal(here.feet, piece.pos()));
            trouble += MAX_TRIES;
            return;
        }
        if (client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) {
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
        }
        // Someone may be standing there, so wait longer every time.
        pause = PLACE_TICKS * count;
    }

    private void progressed() {
        badStands.clear();
        refusals.clear();
        tries.clear();
        trouble = 0;
    }

    private void jump(Minecraft client, LocalPlayer player) {
        Stand here = here(player);
        if (!player.onGround()) {
            for (Task task : jumpFor) {
                if (task.piece != null && !task.piece.isDone(player.level()) && canDo(player, here, task, true)) {
                    place(client, player, task);
                    jumping = 0;
                    pause = 3 * PLACE_TICKS;
                    return;
                }
            }
        }
        Walker.press(client.options.keyJump, player.onGround());
        if (--jumping == 0) {
            trouble++;
            badStands.add(here.feet);
        }
    }

    /** Takes the piece in hand. In creative mode it comes from nowhere. */
    private static boolean hold(Minecraft client, LocalPlayer player, House.Piece piece) {
        Item item = piece.item() != null ? piece.item() : CraftingJob.carried(player).keySet().stream()
                .filter(BuildingJob::isBed).findFirst().orElse(Items.BED.white());
        Inventory inventory = player.getInventory();
        if (player.getAbilities().instabuild && !carries(player, item)) {
            int free = inventory.getFreeSlot();
            int slot = Inventory.isHotbarSlot(free) ? free : inventory.getSelectedSlot();
            ItemStack stack = new ItemStack(item);
            inventory.setItem(slot, stack);
            // The hotbar begins at 36 in the inventory menu.
            client.gameMode.handleCreativeModeItemAdd(stack, 36 + slot);
        }
        Tools.hold(client, CraftingJob.findInInventory(player, item));
        return player.getMainHandItem().is(item) && CraftingJob.isPlain(player.getMainHandItem());
    }
}
