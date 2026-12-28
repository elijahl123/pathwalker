package pathwalker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import pathwalker.core.CraftPlanner;
import pathwalker.core.Pos;
import pathwalker.core.SupplyPlanner;

/**
 * Crafts an item and first gets everything for it that the player doesn't carry: raw materials, the tools to mine them,
 * and smelted ones. Plans again after every part of the work, from what is in the inventory by then.
 */
final class SupplyJob implements Job {
    private static final int MAX_TROUBLE = 3;
    /** A crafting table this close is taken along when leaving. */
    private static final int TAKE_RANGE = 6;
    /** Getting something that takes this much work may lead far away. */
    private static final double FAR = 10;
    /** Less than anything else, but more than using what is carried. */
    private static final double STORED = 0.002;
    private static final double LOG_SMELTS = 1.5;
    private static final double COAL_SMELTS = 8;
    private static final int MAX_OVENS = 4;

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final Recipes recipes;
    /** What to make, how many of each, and how many of each are finished. */
    private final List<Item> items;
    private final int[] amounts;
    private final int[] made;
    /** What to call all of it together, or null. */
    private String label;
    private final Predicate<Pos> usable;
    /** Called at the end instead of telling the player, or null. */
    private final Consumer<String> then;
    private final Storage.Workshop workshop;
    /** What was looked for in vain, with the reason. */
    private final Map<Item, String> unavailable = new LinkedHashMap<>();
    private Job part;
    /** What is carried and will be used up. */
    private Map<Item, Integer> reserved = Map.of();
    private int trouble;
    /** Whether the inventory was full, so that something has to be made of what is there before getting more. */
    private boolean crowded;
    private boolean noFurnace;
    /** Whether the crafting tables in the player's protected areas can't be reached. */
    private boolean noHomeTable;
    private BlockPos ownTable;
    /** How often there was less to smelt with than planned. */
    private int shortages;
    /** From this many blocks on, the better pickaxe is crafted before the rest is mined. */
    private static final int WORTH_A_TOOL = 16;
    /** This comes by itself while digging for anything else, so it is the last thing to look for once there is a pickaxe for all the rest. */
    private static final Set<Item> STONE = Set.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE);
    private String announced = "";
    /** The plan that is being carried out, for telling what comes next. */
    private SupplyPlanner.Plan<Item> doing;
    private Consumer<SmeltingJob.Load> leave;

    SupplyJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, Item item, int amount) {
        this(walker, config, waypoints, recipes, item, amount, p -> true, null);
    }

    /**
     * Crafting as a part of another job.
     *
     * @param usable which blocks may be mined for it
     * @param then   called at the end, with the reason if it ended early or else null
     */
    SupplyJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, Item item, int amount,
              Predicate<Pos> usable, Consumer<String> then) {
        this(walker, config, waypoints, recipes, item, amount, usable, Storage.Workshop.ANY, then);
    }

    /** @param workshop where to craft and smelt. It ends with {@link CraftingJob#NO_TABLE} or {@link SmeltingJob#NO_FURNACE} if that can't be reached. */
    SupplyJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, Item item, int amount,
              Predicate<Pos> usable, Storage.Workshop workshop, Consumer<String> then) {
        this(walker, config, waypoints, recipes, List.of(new SupplyPlanner.Want<>(item, amount)), usable, workshop, then);
    }

    /** Several things at once, with one plan for all of them. */
    SupplyJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, List<SupplyPlanner.Want<Item>> wants) {
        this(walker, config, waypoints, recipes, wants, p -> true, Storage.Workshop.ANY, null);
    }

    /** Several things at once as a part of another job. */
    SupplyJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, List<SupplyPlanner.Want<Item>> wants, Consumer<String> then) {
        this(walker, config, waypoints, recipes, wants, p -> true, Storage.Workshop.ANY, then);
    }

    private SupplyJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, List<SupplyPlanner.Want<Item>> wants,
              Predicate<Pos> usable, Storage.Workshop workshop, Consumer<String> then) {
        this.items = wants.stream().map(SupplyPlanner.Want::item).toList();
        this.amounts = wants.stream().mapToInt(SupplyPlanner.Want::amount).toArray();
        this.made = new int[amounts.length];
        this.workshop = workshop;
        this.noFurnace = workshop.newFurnace();
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.recipes = recipes;
        this.usable = usable;
        this.then = then;
    }

    /** Gives all of it a name, such as "Iron Armor". */
    SupplyJob called(String name) {
        label = name;
        return this;
    }

    /** What is still to be made. */
    private List<SupplyPlanner.Want<Item>> open() {
        List<SupplyPlanner.Want<Item>> open = new ArrayList<>();
        for (int i = 0; i < amounts.length; i++) {
            if (made[i] < amounts[i]) {
                open.add(new SupplyPlanner.Want<>(items.get(i), amounts[i] - made[i]));
            }
        }
        return open;
    }

    private boolean isWanted(Item what) {
        return items.contains(what);
    }

    private void count(Item what, int more) {
        int i = items.indexOf(what);
        if (i >= 0) {
            made[i] += more;
        }
    }

    /** Such as "2 Iron Helmet, 1 Iron Boots". */
    private String list(boolean finished) {
        return list(items, amounts, made, finished);
    }

    static String list(List<Item> items, int[] amounts, int[] made, boolean finished) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < amounts.length; i++) {
            int count = finished ? made[i] : amounts[i] - made[i];
            if (count > 0) {
                parts.add(count + " " + Recipes.name(items.get(i)));
            }
        }
        return String.join(", ", parts);
    }

    private String name() {
        return name(label, items);
    }

    static String name(String label, List<Item> items) {
        return label != null ? label : items.size() == 1 ? Recipes.name(items.get(0))
                : items.stream().limit(2).map(Recipes::name).collect(Collectors.joining(", ")) + (items.size() > 2 ? " and " + (items.size() - 2) + " more" : "");
    }

    /** How many furnaces are worth having for this many items: each one more has to save more time than it takes to make. */
    static int ovens(int amount) {
        int ovens = 1;
        while (ovens < MAX_OVENS && ovens * (ovens + 1) < amount / 1.5) {
            ovens++;
        }
        return ovens;
    }

    /** Leaves what is asked for in the furnace instead of waiting for it, and ends then. One stack at most. */
    SupplyJob leaving(Consumer<SmeltingJob.Load> leave) {
        this.leave = leave;
        return this;
    }

    // Planning

    private boolean canCraftNow(LocalPlayer player) {
        return canCraft(CraftingJob.carried(player));
    }

    /** Whether everything can be crafted from these things, one after another, without any of it going into the next. */
    private boolean canCraft(Map<Item, Integer> carried) {
        Map<Item, Integer> left = new LinkedHashMap<>(carried);
        if (items.size() > 1) {
            items.forEach(left::remove);
        }
        for (SupplyPlanner.Want<Item> want : open()) {
            CraftPlanner.Plan<Item> plan = recipes.planner().plan(want.item(), want.amount(), left);
            if (plan == null || !plan.isPossible()) {
                return false;
            }
            left = new LinkedHashMap<>(plan.left());
            if (items.size() > 1) {
                left.remove(want.item());
            }
        }
        return true;
    }

    /** Whether more furnaces may be made to smelt in several at once. Not where the player has furnaces of their own to go back to. */
    private boolean mayAddFurnaces(LocalPlayer player) {
        List<Waypoints.Waypoint> areas = waypoints.protecting(Minecraft.getInstance());
        // Around the player's own place nothing is added: what stands there is what they want there.
        if (leave != null || workshop != Storage.Workshop.ANY || noFurnace
                || areas.stream().anyMatch(w -> w.protects(player.getBlockX(), player.getBlockZ()))
                || Station.isNear(player, Blocks.FURNACE, p -> areas.stream().anyMatch(w -> w.protects(p.x(), p.z())))) {
            return false;
        }
        return Station.isNear(player, Blocks.FURNACE, p -> true) || CraftingJob.carried(player).containsKey(Items.FURNACE)
                || remembered(player, Blocks.FURNACE).isEmpty();
    }

    private SupplyPlanner.Plan<Item> plan(LocalPlayer player, Sources sources) {
        return plan(player, sources, CraftingJob.carried(player), Set.of(), Set.of());
    }

    /**
     * @param carried what to use up first
     * @param stored  what can be had from chests with hardly any work
     * @param tools   what the player could take out of chests to mine with
     */
    private SupplyPlanner.Plan<Item> plan(LocalPlayer player, Sources sources, Map<Item, Integer> carried, Set<Item> stored,
                                          Set<Item> tools) {
        return thinking(player, sources, carried, stored, tools).get();
    }

    /**
     * Looks at everything the plan depends on now, and leaves the planning itself for later. That can take a tenth of
     * a second, which would show as a stutter, so while a task is running it happens away from the game's own thread.
     */
    private java.util.function.Supplier<SupplyPlanner.Plan<Item>> thinking(LocalPlayer player, Sources sources, Map<Item, Integer> carried,
                                                                         Set<Item> stored, Set<Item> tools) {
        boolean more = mayAddFurnaces(player);
        SupplyPlanner<Item> planner = planner(recipes, sources, stored, tools, count -> more ? ovens(count) : 1);
        boolean hasTable = hasTable(player);
        boolean hasFurnace = hasFurnace(player);
        List<SupplyPlanner.Want<Item>> open = open();
        // That table will be out of reach by the time it is needed, if something has to be fetched from far away.
        boolean leaving = hasTable && workshop.tables().isEmpty() && remembered(player, Blocks.CRAFTING_TABLE).isEmpty();
        Map<Item, Integer> then = carried;
        if (leaving && canTakeTable(player)) {
            // So take one along: the one that was put down for this, or else a new one.
            then = new LinkedHashMap<>(carried);
            then.merge(Items.CRAFTING_TABLE, 1, Integer::sum);
        }
        Map<Item, Integer> withTable = then;
        return () -> {
            long began = System.nanoTime();
            SupplyPlanner.Plan<Item> plan = planner.plan(open, carried, hasTable, hasFurnace);
            if (leaving && plan != null && plan.gather().keySet().stream().anyMatch(i -> !stored.contains(i) && sources.cost(i) > FAR)) {
                SupplyPlanner.Plan<Item> other = planner.plan(open, withTable, false, hasFurnace);
                plan = other.isPossible() ? other : plan;
            }
            if (Lag.DEBUG) {
                System.out.println("BENCH TIME plan " + (System.nanoTime() - began) / 100_000 / 10.0 + " ms on " + Thread.currentThread().getName());
            }
            return plan;
        };
    }

    /**
     * @param stored what can be had from chests with hardly any work
     * @param tools  what the player could take out of chests, or will have by then, to mine with
     */
    static SupplyPlanner<Item> planner(Recipes recipes, Sources sources, Set<Item> stored, Set<Item> tools) {
        return planner(recipes, sources, stored, tools, count -> 1);
    }

    private static List<SupplyPlanner.Fuel<Item>> fuels;
    private static Object fuelsLevel;

    /** What burns in a furnace and is easy to come by. Going through every item takes long, so once for each world. */
    private static List<SupplyPlanner.Fuel<Item>> fuels() {
        Object level = Minecraft.getInstance().level;
        if (fuels == null || level != fuelsLevel) {
            List<SupplyPlanner.Fuel<Item>> found = new ArrayList<>();
            for (Item i : BuiltInRegistries.ITEM) {
                ItemStack stack = new ItemStack(i);
                if (i == Items.COAL || i == Items.CHARCOAL || stack.is(ItemTags.PLANKS) || stack.is(ItemTags.LOGS_THAT_BURN)) {
                    if (!stack.is(ItemTags.NON_FLAMMABLE_WOOD)) {
                        found.add(new SupplyPlanner.Fuel<>(i, smelts(i)));
                    }
                }
            }
            fuels = List.copyOf(found);
            fuelsLevel = level;
        }
        return fuels;
    }

    /** @param ovens how many furnaces to use for a number of items */
    static SupplyPlanner<Item> planner(Recipes recipes, Sources sources, Set<Item> stored, Set<Item> tools, java.util.function.IntUnaryOperator ovens) {
        List<SupplyPlanner.Fuel<Item>> fuels = fuels();
        return new SupplyPlanner<>(new SupplyPlanner.World<>() {
            public Collection<CraftPlanner.Recipe<Item>> recipes(Item i) {
                return recipes.crafting(i);
            }

            public Collection<SupplyPlanner.Smelting<Item>> smelting(Item i) {
                return recipes.smelting(i);
            }

            public double cost(Item i) {
                return stored.contains(i) ? STORED : sources.cost(i);
            }

            public Item toolFor(Item i) {
                return stored.contains(i) || sources.toolAmong(i, tools) != null ? null : sources.toolFor(i);
            }

            public int furnaces(int count) {
                return ovens.applyAsInt(count);
            }
        }, Items.CRAFTING_TABLE, Items.FURNACE, fuels);
    }

    /** Whether there is a crafting table to go to, so that the player needn't make one. */
    boolean hasTable(LocalPlayer player) {
        return !workshop.tables().isEmpty() || Station.isNear(player, Blocks.CRAFTING_TABLE, p -> true)
                || !remembered(player, Blocks.CRAFTING_TABLE).isEmpty();
    }

    boolean hasFurnace(LocalPlayer player) {
        return !workshop.furnaces().isEmpty() || !noFurnace && (Station.isNear(player, Blocks.FURNACE, p -> true)
                || !remembered(player, Blocks.FURNACE).isEmpty());
    }

    /** The crafting tables or furnaces in a protected area that are worth going back to. */
    private Set<BlockPos> remembered(LocalPlayer player, Block block) {
        return (block == Blocks.CRAFTING_TABLE ? noHomeTable : noFurnace) ? Set.of()
                : PathwalkerClient.stock.nearest(Minecraft.getInstance(), player, block, config.homeRange);
    }

    /** The only ones to use for the next part of the work, or none when any that is near will do, or a new one. */
    private Set<BlockPos> stations(LocalPlayer player, Block block, Set<BlockPos> given) {
        return !given.isEmpty() || CraftingJob.carried(player).containsKey(block.asItem()) || Station.isNear(player, block, p -> true)
                ? given : remembered(player, block);
    }

    private static double smelts(Item fuel) {
        return fuel == Items.COAL || fuel == Items.CHARCOAL ? COAL_SMELTS : LOG_SMELTS;
    }

    /** Why the item can't be made, or null when it can as far as is known now. */
    String problem(LocalPlayer player) {
        if (canCraftNow(player)) {
            return null;
        }
        SupplyPlanner.Plan<Item> plan = player.getAbilities().instabuild ? null
                : plan(player, new Sources(player, config, waypoints, unavailable.keySet(), usable));
        if (plan == null) {
            // This says what is missing, or that there is no recipe at all.
            for (SupplyPlanner.Want<Item> want : open()) {
                String problem = new CraftingJob(walker, config, waypoints, recipes.planner(), want.item(), want.amount()).problem(player);
                if (problem != null) {
                    return problem;
                }
            }
            return "I can't make it.";
        }
        return plan.isPossible() ? null : problem(plan);
    }

    /** The same if the player had these things from chests too. */
    String problem(LocalPlayer player, Map<Item, Integer> stock) {
        Map<Item, Integer> all = new LinkedHashMap<>(CraftingJob.carried(player));
        stock.forEach((i, count) -> all.merge(i, count, Integer::sum));
        if (canCraft(all)) {
            return null;
        }
        SupplyPlanner.Plan<Item> plan = plan(player, new Sources(player, config, waypoints, unavailable.keySet(), usable), all, Set.of(), Set.of());
        return plan != null && plan.isPossible() ? null : problem(player);
    }

    /**
     * How to make it with the things in chests.
     *
     * @param take    what to take out of them
     * @param gather  what is still lacking then and has to be found elsewhere
     * @param problem why it can't be made even so, or null
     */
    record Stocked(Map<Item, Integer> take, Map<Item, Integer> gather, String problem) { }

    /** Works out how to make it with what is carried and everything in chests, and only the rest from elsewhere. */
    Stocked withStock(LocalPlayer player, Map<Item, Integer> stock) {
        Map<Item, Integer> carried = CraftingJob.carried(player), all = new LinkedHashMap<>(carried), take = new LinkedHashMap<>();
        stock.forEach((i, count) -> all.merge(i, count, Integer::sum));
        Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), usable);
        SupplyPlanner.Plan<Item> plan = plan(player, sources, all, Set.of(), stock.keySet());
        if (plan == null || !plan.isPossible()) {
            return new Stocked(Map.of(), Map.of(), plan == null ? problem(player) : problem(plan));
        }
        plan.used().forEach((i, count) -> {
            int more = count - carried.getOrDefault(i, 0);
            if (more > 0) {
                take.put(i, more);
            }
        });
        for (Item i : plan.gather().keySet()) {
            Item tool = sources.toolAmong(i, stock.keySet());
            if (tool != null) {
                take.putIfAbsent(tool, 1);
            }
        }
        return new Stocked(take, plan.gather(), null);
    }

    /** Whether it can be made at once with what is carried and in chests, without waiting for a furnace to make a part of it. */
    boolean isReady(LocalPlayer player, Map<Item, Integer> stock) {
        Map<Item, Integer> all = new LinkedHashMap<>(CraftingJob.carried(player));
        stock.forEach((i, count) -> all.merge(i, count, Integer::sum));
        SupplyPlanner.Plan<Item> plan = plan(player, new Sources(player, config, waypoints, unavailable.keySet(), usable), all, Set.of(), Set.of());
        return plan != null && plan.isPossible() && plan.gather().isEmpty()
                && plan.tasks().stream().allMatch(t -> t.input() == null || isWanted(t.item()));
    }

    /** What to take for it out of the things in chests. */
    Map<Item, Integer> fromStock(LocalPlayer player, Map<Item, Integer> stock) {
        Map<Item, Integer> items = new LinkedHashMap<>();
        if (!stock.isEmpty() && !canCraftNow(player)) {
            SupplyPlanner.Plan<Item> plan = plan(player, new Sources(player, config, waypoints, unavailable.keySet(), usable),
                    CraftingJob.carried(player), stock.keySet(), Set.of());
            if (plan != null) {
                plan.gather().forEach((i, count) -> {
                    if (stock.containsKey(i)) {
                        items.put(i, Math.min(count, stock.get(i)));
                    }
                });
            }
        }
        return items;
    }

    private String problem(SupplyPlanner.Plan<Item> plan) {
        String reasons = unavailable.isEmpty() ? "" : " " + String.join(" ", new HashSet<>(unavailable.values()));
        return "To craft " + list(false) + " you need something I can't get: "
                + plan.missing().entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", "))
                + "." + reasons;
    }

    /** What has to be gathered, such as "3 Raw Iron, 2 Oak Log", or nothing. */
    String shopping(LocalPlayer player) {
        return canCraftNow(player) ? "" : list(plan(player, new Sources(player, config, waypoints, unavailable.keySet(), usable)).gather());
    }

    /** How many slots the raw materials take up. */
    int stacks(LocalPlayer player) {
        SupplyPlanner.Plan<Item> plan = canCraftNow(player) ? null : plan(player, new Sources(player, config, waypoints, unavailable.keySet(), usable));
        return plan == null ? 0 : plan.gather().entrySet().stream()
                .mapToInt(e -> (e.getValue() - 1) / new ItemStack(e.getKey()).getMaxStackSize() + 1).sum();
    }

    static String list(Map<Item, Integer> items) {
        return items.entrySet().stream().map(e -> e.getValue() + " " + Recipes.name(e.getKey()))
                .collect(Collectors.joining(", "));
    }

    // Working

    @Override
    public boolean worksBehindScreen() {
        return part == null || part.worksBehindScreen();
    }

    @Override
    public boolean isUsing(Screen screen) {
        return part != null && part.isUsing(screen);
    }

    @Override
    public boolean interrupts(LocalPlayer player, boolean hurt) {
        return part != null && part.interrupts(player, hurt);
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
    public int reserved(Item what) {
        // Also what was gathered earlier, not only what is being gathered now.
        return isWanted(what) ? Integer.MAX_VALUE : Math.max(reserved.getOrDefault(what, 0), part == null ? 0 : part.reserved(what));
    }

    @Override
    public void failed(String reason) {
        if (part != null) {
            part.failed(reason);
        }
    }

    @Override
    public String title() {
        return "getting " + name();
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return part == null || part.pause(client, player);
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        // What the player carries may have changed.
        planning = null;
        if (part != null) {
            part.resume(client, player);
        }
    }

    @Override
    public void close() {
        if (part != null) {
            part.close();
        }
    }

    private void finishPart() {
        part.close();
        part = null;
    }

    private static final java.util.concurrent.ExecutorService PLANNING = java.util.concurrent.Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "Pathwalker plan");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    /** A plan that is being worked out away from the game's thread, and what was found around the player for it. */
    private java.util.concurrent.CompletableFuture<SupplyPlanner.Plan<Item>> planning;
    private Sources planningWith;
    private Map<Item, Integer> planningFor;

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (part != null) {
            part.work(client, player);
            return;
        }
        walker.rest(client);
        List<SupplyPlanner.Want<Item>> open = open();
        if (open.isEmpty()) {
            if (then != null) {
                then.accept(null);
                return;
            }
            walker.done(client, "Crafted " + list(true) + ".");
            return;
        }
        if (canCraftNow(player)) {
            planning = null;
            craft(client, open.get(0).item(), open.get(0).amount());
            return;
        }
        Map<Item, Integer> carried = CraftingJob.carried(player);
        if (planning != null && !carried.equals(planningFor)) {
            // Something was picked up or used in the meantime, so that plan is for another moment.
            planning = null;
        }
        if (planning == null) {
            if (!Habitats.prepare(client)) {
                return;
            }
            planningFor = carried;
            planningWith = new Sources(player, config, waypoints, unavailable.keySet(), usable);
            planningWith.settle();
            java.util.function.Supplier<SupplyPlanner.Plan<Item>> thinking = thinking(player, planningWith, carried, Set.of(), Set.of());
            planning = java.util.concurrent.CompletableFuture.supplyAsync(thinking, PLANNING);
        }
        if (!SearchTask.await(planning)) {
            return;
        }
        Sources sources = planningWith;
        SupplyPlanner.Plan<Item> plan;
        try {
            plan = planning.join();
        } catch (RuntimeException e) {
            PathwalkerClient.LOGGER.error("Planning in the background broke off, so it is done again here", e);
            plan = plan(player, sources);
        }
        planning = null;
        planningWith = null;
        if (plan == null || !plan.isPossible()) {
            if (Lag.DEBUG) {
                System.out.println("BENCH PLAN FAILED carried " + CraftingJob.carried(player) + " table " + hasTable(player) + " furnace " + hasFurnace(player) + " more " + mayAddFurnaces(player) + " open " + open() + " unavailable " + unavailable + " tools " + player.getInventory().getNonEquipmentItems().stream().filter(i -> i.isDamageableItem()).map(i -> i.getItem() + ":" + i.getDamageValue()).toList());
            }
            stop(client, plan == null ? "I can't make it." : problem(plan));
            return;
        }
        reserved = plan.used();
        doing = plan;
        if (Lag.DEBUG) {
            System.out.println("BENCH PLAN carried " + CraftingJob.carried(player) + " gather " + plan.gather() + " tasks " + plan.tasks());
        }
        Item pickaxe = handyPickaxe(player, plan, sources);
        if (pickaxe != null) {
            craft(client, pickaxe, 1);
            return;
        }
        SupplyPlanner.Task<Item> task = plan.tasks().get(0);
        Set<Item> toGet = toGet(plan, sources);
        if (toGet.isEmpty()) {
            make(client, task);
            return;
        }
        if (takeTable(client, player)) {
            return;
        }
        // While getting something, get enough of it for everything.
        boolean isStoneLast = plan.gather().keySet().stream().allMatch(sources::isReady);
        Item next = toGet.stream().filter(sources::isReady).min(Comparator.comparing((Item i) -> isStoneLast && STONE.contains(i))
                .thenComparingDouble(sources::cost)).orElse(toGet.iterator().next());
        // All the wood before anything that takes digging down, so that nothing calls for a trip back up.
        Item wood = plan.gather().keySet().stream().filter(i -> new ItemStack(i).is(ItemTags.LOGS)).findFirst().orElse(null);
        if (wood != null && !new ItemStack(next).is(ItemTags.LOGS) && sources.cost(wood) <= FAR) {
            next = wood;
        }
        if (!FarmJob.hasRoom(player, Set.of(next))) {
            // Making something may leave some room for it. Otherwise it would stay on the ground.
            Item other = open.stream().map(SupplyPlanner.Want::item).filter(i -> isAtHand(player, i)).findFirst().orElse(null);
            if (other != null) {
                craft(client, other, 1);
                return;
            }
            if (task.gather().isEmpty()) {
                make(client, task);
                return;
            }
        }
        gather(client, player, sources, next, share(plan, next));
    }

    private void make(Minecraft client, SupplyPlanner.Task<Item> task) {
        if (task.input() == null) {
            craft(client, task.item(), task.amount());
        } else {
            smelt(client, task);
        }
    }

    /**
     * What to get now, or nothing when it is time to make something. Everything that the player can get with the tools at
     * hand comes before anything is made, so that nothing calls for another trip. Only tools that it takes to get the rest
     * come in between.
     */
    private Set<Item> toGet(SupplyPlanner.Plan<Item> plan, Sources sources) {
        Set<Item> first = plan.tasks().get(0).gather().keySet();
        if (crowded || isToolNext(plan, sources)) {
            return first;
        }
        Set<Item> ready = plan.gather().keySet().stream().filter(sources::isReady).collect(Collectors.toCollection(LinkedHashSet::new));
        return ready.isEmpty() ? first : ready;
    }

    /** Whether a tool for what is still to be gathered can be crafted out of what is there, without a furnace. */
    private static boolean isToolNext(SupplyPlanner.Plan<Item> plan, Sources sources) {
        Map<Item, Integer> gather = plan.gather();
        boolean muchStone = STONE.stream().mapToInt(i -> gather.getOrDefault(i, 0)).sum() >= WORTH_A_TOOL;
        for (SupplyPlanner.Task<Item> task : plan.tasks()) {
            if (!task.gather().isEmpty() || task.input() != null) {
                return false;
            }
            if (task.item() == Items.STONE_PICKAXE && muchStone || gather.keySet().stream().anyMatch(i -> sources.toolFor(i) == task.item())) {
                return true;
            }
        }
        return false;
    }

    /**
     * A pickaxe that was asked for anyway and can be crafted out of what is carried, when there is none left to go on with.
     * That saves finding the materials for one that nobody asked for.
     */
    private Item handyPickaxe(LocalPlayer player, SupplyPlanner.Plan<Item> plan, Sources sources) {
        List<Item> stuck = plan.gather().keySet().stream().filter(i -> !sources.isReady(i)).toList();
        if (stuck.isEmpty()) {
            return null;
        }
        return open().stream().map(SupplyPlanner.Want::item).filter(i -> new ItemStack(i).is(ItemTags.PICKAXES))
                .filter(i -> stuck.stream().anyMatch(what -> sources.toolAmong(what, Set.of(i)) != null))
                .filter(i -> isAtHand(player, i)).findFirst().orElse(null);
    }

    /** Whether one of these can be crafted out of what is carried, without using up anything else that was asked for. */
    private boolean isAtHand(LocalPlayer player, Item what) {
        Map<Item, Integer> carried = CraftingJob.carried(player);
        items.forEach(carried::remove);
        CraftPlanner.Plan<Item> way = recipes.planner().plan(what, 1, carried);
        return way != null && way.isPossible();
    }

    /**
     * How many to get now. Enough for everything, unless a stone pickaxe is made of the first few: then the rest of the stone
     * waits for that, as long as it is enough to be worth stopping for. There is stone everywhere, so that takes no other trip.
     * Anything else, such as the diamonds for a pickaxe and armor, is mined in one go.
     */
    private static int share(SupplyPlanner.Plan<Item> plan, Item item) {
        int all = plan.gather().get(item);
        int first = 0;
        for (SupplyPlanner.Task<Item> task : plan.tasks()) {
            first += task.gather().getOrDefault(item, 0);
            if (task.gather().containsKey(item) && task.item() == Items.STONE_PICKAXE) {
                return all - first >= WORTH_A_TOOL ? first : all;
            }
        }
        return all;
    }

    /** How many are finished. */
    int made() {
        return made[0];
    }

    /** How many of this are finished. */
    int made(Item what) {
        int i = items.indexOf(what);
        return i < 0 ? 0 : made[i];
    }

    private void stop(Minecraft client, String reason) {
        if (then != null) {
            then.accept(reason);
            return;
        }
        String finished = list(true);
        walker.stop(client, (finished.isEmpty() ? "" : items.size() == 1 ? "Crafted " + made[0] + " of " + amounts[0] + " " + Recipes.name(items.get(0)) + ". "
                : "Crafted " + finished + ", but not " + list(false) + ". ") + reason);
    }

    /** What the plan does after getting or making this, in a few words, or null at the end. */
    private String after(Item current) {
        if (doing == null) {
            return null;
        }
        List<String> steps = new ArrayList<>();
        List<Item> of = new ArrayList<>();
        doing.gather().forEach((item, count) -> {
            steps.add("get " + count + " " + Recipes.name(item));
            of.add(item);
        });
        for (SupplyPlanner.Task<Item> task : doing.tasks()) {
            steps.add((task.input() == null ? "craft " : "smelt ") + task.amount() + " " + Recipes.name(task.item()));
            of.add(task.item());
        }
        int at = of.lastIndexOf(current);
        // What is gathered is listed first, and all of it is gathered before anything is made.
        int gathers = doing.gather().size();
        int then = at < gathers ? at + 1 : gathers > 0 ? 0 : at + 1;
        if (at < 0 || then >= steps.size()) {
            return null;
        }
        int more = steps.size() - 2;
        return steps.get(then) + (more > 0 ? ", then " + more + " more" : "");
    }

    private void craft(Minecraft client, Item what, int count) {
        Status.step(client, "Crafting " + count + " " + Recipes.name(what), after(what));
        CraftingJob[] job = new CraftingJob[1];
        Set<BlockPos> tables = stations(client.player, Blocks.CRAFTING_TABLE, workshop.tables());
        job[0] = new CraftingJob(walker, config, waypoints, recipes.planner(), what, count, p -> true, true, tables, reason -> {
            if (job[0].placed() != null) {
                ownTable = job[0].placed();
            }
            count(what, job[0].made());
            crowded &= reason != null;
            finishPart();
            if (CraftingJob.NO_TABLE.equals(reason) && workshop.tables().isEmpty() && !noHomeTable) {
                noHomeTable = true;
            } else if (reason != null) {
                stop(client, reason);
            }
        });
        part = job[0];
    }

    private void smelt(Minecraft client, SupplyPlanner.Task<Item> task) {
        boolean leaving = leave != null && isWanted(task.item());
        Set<BlockPos> furnaces = stations(client.player, Blocks.FURNACE, workshop.furnaces());
        // Those of the player's own are all there to be used.
        int ovens = leaving ? 1 : Math.max(task.furnaces(), Math.min(furnaces.size(), ovens(task.amount())));
        Status.step(client, "Smelting " + task.amount() + " " + Recipes.name(task.item()) + (ovens > 1 ? " in " + ovens + " furnaces" : ""), after(task.item()));
        int before = MiningJob.carried(client.player, Set.of(task.item()));
        Consumer<String> end = reason -> {
            finishPart();
            if (reason == null) {
                crowded = false;
                count(task.item(), task.amount());
            } else if (reason.equals(SmeltingJob.NO_FURNACE) && !noFurnace && workshop.furnaces().isEmpty()) {
                noFurnace = true;
            } else if (reason.startsWith(SmeltingJob.TOO_LITTLE) && ++shortages <= MAX_TROUBLE) {
                // Something was used up on the way, a plank for a new pickaxe perhaps. The next plan gets what is missing.
                count(task.item(), Math.min(task.amount(), Math.max(0, MiningJob.carried(client.player, Set.of(task.item())) - before)));
            } else {
                stop(client, reason);
            }
        };
        part = ovens > 1 ? new FurnaceBank(walker, task.input(), task.item(), task.amount(), task.fuel(), smelts(task.fuel()), ovens, furnaces, end)
                : new SmeltingJob(walker, task.input(), task.item(), task.amount(), task.fuel(), smelts(task.fuel()), furnaces, leaving ? leave : null, end);
    }

    private void gather(Minecraft client, LocalPlayer player, Sources sources, Item what, int count) {
        int before = MiningJob.carried(player, Set.of(what));
        Status.step(client, "Getting " + count + " " + Recipes.name(what), after(what));
        part = sources.gather(walker, config, waypoints, what, before + count, usable, reason -> {
            finishPart();
            boolean more = MiningJob.carried(player, Set.of(what)) > before;
            if (reason == null && more) {
                trouble = 0;
            } else if (reason == null) {
                if (++trouble > MAX_TROUBLE) {
                    unavailable.put(what, "What I break doesn't give any.");
                }
            } else if (reason.startsWith("Your inventory is full") && !crowded) {
                // Crafting something may make room.
                crowded = true;
            } else if (reason.startsWith("Your inventory is full")) {
                stop(client, reason);
            } else if (!more && !reason.equals(MiningJob.NO_TOOL) || ++trouble > MAX_TROUBLE) {
                // A tool that wore out on the way there is no reason to give up: the next plan begins with a new one.
                unavailable.put(what, reason);
            }
        });
        if (part instanceof MiningJob mining && new ItemStack(what).is(ItemTags.LOGS)) {
            mining.oneTree();
        }
    }

    /** Whether the table that was put down for this is still there to be taken along. */
    private boolean canTakeTable(LocalPlayer player) {
        BlockPos table = ownTable;
        return table != null && table.closerThan(player.blockPosition(), TAKE_RANGE)
                && player.level().getBlockState(table).is(Blocks.CRAFTING_TABLE)
                && !WorldView.protection(config).test(Blocks.CRAFTING_TABLE.defaultBlockState());
    }

    /** Takes along the crafting table that was placed here, since the next one is needed somewhere else. */
    private boolean takeTable(Minecraft client, LocalPlayer player) {
        BlockPos table = ownTable;
        if (!canTakeTable(player)) {
            return false;
        }
        // One try is enough.
        ownTable = null;
        Pos pos = new Pos(table.getX(), table.getY(), table.getZ());
        Set<Block> blocks = Set.of(Blocks.CRAFTING_TABLE);
        part = new MiningJob(walker, config, waypoints, "the crafting table", blocks, pos::equals, 1, reason -> finishPart());
        return true;
    }
}
