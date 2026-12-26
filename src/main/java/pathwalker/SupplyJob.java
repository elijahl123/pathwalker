package pathwalker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final Recipes recipes;
    private final Item item;
    private final int amount;
    private final Predicate<Pos> usable;
    /** Called at the end instead of telling the player, or null. */
    private final Consumer<String> then;
    private final Storage.Workshop workshop;
    /** What was looked for in vain, with the reason. */
    private final Map<Item, String> unavailable = new LinkedHashMap<>();
    private Job part;
    /** What is carried and will be used up. */
    private Map<Item, Integer> reserved = Map.of();
    private int made;
    private int trouble;
    private boolean noFurnace;
    /** Whether the crafting tables in the player's protected areas can't be reached. */
    private boolean noHomeTable;
    private BlockPos ownTable;
    private String announced = "";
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
        this.workshop = workshop;
        this.noFurnace = workshop.newFurnace();
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.recipes = recipes;
        this.item = item;
        this.amount = amount;
        this.usable = usable;
        this.then = then;
    }

    /** Leaves what is asked for in the furnace instead of waiting for it, and ends then. One stack at most. */
    SupplyJob leaving(Consumer<SmeltingJob.Load> leave) {
        this.leave = leave;
        return this;
    }

    // Planning

    private boolean canCraftNow(LocalPlayer player) {
        CraftPlanner.Plan<Item> plan = recipes.planner().plan(item, amount - made, CraftingJob.carried(player));
        return plan != null && plan.isPossible();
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
        SupplyPlanner<Item> planner = planner(recipes, sources, stored, tools);
        boolean hasTable = hasTable(player);
        boolean hasFurnace = hasFurnace(player);
        SupplyPlanner.Plan<Item> plan = planner.plan(item, amount - made, carried, hasTable, hasFurnace);
        if (hasTable && workshop.tables().isEmpty() && remembered(player, Blocks.CRAFTING_TABLE).isEmpty() && plan != null && plan.gather().keySet().stream().anyMatch(i -> !stored.contains(i) && sources.cost(i) > FAR)) {
            // That table will be out of reach by then, so take one along.
            SupplyPlanner.Plan<Item> withTable = planner.plan(item, amount - made, carried, false, hasFurnace);
            return withTable.isPossible() ? withTable : plan;
        }
        return plan;
    }

    /**
     * @param stored what can be had from chests with hardly any work
     * @param tools  what the player could take out of chests, or will have by then, to mine with
     */
    static SupplyPlanner<Item> planner(Recipes recipes, Sources sources, Set<Item> stored, Set<Item> tools) {
        List<SupplyPlanner.Fuel<Item>> fuels = new ArrayList<>();
        for (Item i : BuiltInRegistries.ITEM) {
            ItemStack stack = new ItemStack(i);
            if (i == Items.COAL || i == Items.CHARCOAL || stack.is(ItemTags.PLANKS) || stack.is(ItemTags.LOGS_THAT_BURN)) {
                if (!stack.is(ItemTags.NON_FLAMMABLE_WOOD)) {
                    fuels.add(new SupplyPlanner.Fuel<>(i, smelts(i)));
                }
            }
        }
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
            return new CraftingJob(walker, config, waypoints, recipes.planner(), item, amount - made).problem(player);
        }
        return plan.isPossible() ? null : problem(plan);
    }

    /** The same if the player had these things from chests too. */
    String problem(LocalPlayer player, Map<Item, Integer> stock) {
        Map<Item, Integer> all = new LinkedHashMap<>(CraftingJob.carried(player));
        stock.forEach((i, count) -> all.merge(i, count, Integer::sum));
        CraftPlanner.Plan<Item> now = recipes.planner().plan(item, amount, all);
        if (now != null && now.isPossible()) {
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
                && plan.tasks().stream().allMatch(t -> t.input() == null || t.item() == item);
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
        return "To craft " + (amount - made) + " " + Recipes.name(item) + " you need something I can't get: "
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
        return what == item ? Integer.MAX_VALUE : Math.max(reserved.getOrDefault(what, 0), part == null ? 0 : part.reserved(what));
    }

    @Override
    public void failed(String reason) {
        if (part != null) {
            part.failed(reason);
        }
    }

    @Override
    public String title() {
        return "getting " + Recipes.name(item);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return part == null || part.pause(client, player);
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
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

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (part != null) {
            part.work(client, player);
            return;
        }
        walker.rest(client);
        if (made >= amount) {
            if (then != null) {
                then.accept(null);
                return;
            }
            walker.done(client, "Crafted " + made + " " + Recipes.name(item) + ".");
            return;
        }
        if (canCraftNow(player)) {
            craft(client, item, amount - made);
            return;
        }
        Sources sources = new Sources(player, config, waypoints, unavailable.keySet(), usable);
        SupplyPlanner.Plan<Item> plan = plan(player, sources);
        if (plan == null || !plan.isPossible()) {
            stop(client, plan == null ? "I can't make it." : problem(plan));
            return;
        }
        reserved = plan.used();
        SupplyPlanner.Task<Item> task = plan.tasks().get(0);
        if (task.gather().isEmpty()) {
            if (task.input() == null) {
                craft(client, task.item(), task.amount());
            } else {
                smelt(client, task);
            }
            return;
        }
        if (takeTable(client, player)) {
            return;
        }
        // While getting something, get enough of it for everything.
        Item next = task.gather().keySet().stream().filter(sources::isReady).min(Comparator.comparingDouble(sources::cost))
                .orElse(task.gather().keySet().iterator().next());
        gather(client, player, sources, next, plan.gather().get(next));
    }

    /** How many are finished. */
    int made() {
        return made;
    }

    private void stop(Minecraft client, String reason) {
        if (then != null) {
            then.accept(reason);
            return;
        }
        walker.stop(client, (made > 0 ? "Crafted " + made + " of " + amount + " " + Recipes.name(item) + ". " : "") + reason);
    }

    private void craft(Minecraft client, Item what, int count) {
        CraftingJob[] job = new CraftingJob[1];
        Set<BlockPos> tables = stations(client.player, Blocks.CRAFTING_TABLE, workshop.tables());
        job[0] = new CraftingJob(walker, config, waypoints, recipes.planner(), what, count, p -> true, true, tables, reason -> {
            if (job[0].placed() != null) {
                ownTable = job[0].placed();
            }
            made += what == item ? job[0].made() : 0;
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
        boolean leaving = leave != null && task.item() == item;
        Walker.say(client, "Smelting " + task.amount() + " " + Recipes.name(task.item()) + "." + (leaving ? " I'll do other things meanwhile." : ""));
        part = new SmeltingJob(walker, task.input(), task.item(), task.amount(), task.fuel(), smelts(task.fuel()),
                stations(client.player, Blocks.FURNACE, workshop.furnaces()), leaving ? leave : null, reason -> {
            finishPart();
            if (reason == null) {
                made += task.item() == item ? task.amount() : 0;
            } else if (reason.equals(SmeltingJob.NO_FURNACE) && !noFurnace && workshop.furnaces().isEmpty()) {
                noFurnace = true;
            } else {
                stop(client, reason);
            }
        });
    }

    private void gather(Minecraft client, LocalPlayer player, Sources sources, Item what, int count) {
        int before = MiningJob.carried(player, Set.of(what));
        String news = "Getting " + count + " " + Recipes.name(what) + ".";
        if (!news.equals(announced)) {
            announced = news;
            Walker.say(client, news);
        }
        part = sources.gather(walker, config, waypoints, what, before + count, usable, reason -> {
            finishPart();
            boolean more = MiningJob.carried(player, Set.of(what)) > before;
            if (reason == null && more) {
                trouble = 0;
            } else if (reason == null) {
                if (++trouble > MAX_TROUBLE) {
                    unavailable.put(what, "What I break doesn't give any.");
                }
            } else if (reason.startsWith("Your inventory is full")) {
                stop(client, reason);
            } else if (!more || ++trouble > MAX_TROUBLE) {
                unavailable.put(what, reason);
            }
        });
        if (part instanceof MiningJob mining && new ItemStack(what).is(ItemTags.LOGS)) {
            mining.oneTree();
        }
    }

    /** Takes along the crafting table that was placed here, since the next one is needed somewhere else. */
    private boolean takeTable(Minecraft client, LocalPlayer player) {
        BlockPos table = ownTable;
        if (table == null || !table.closerThan(player.blockPosition(), TAKE_RANGE)
                || !player.level().getBlockState(table).is(Blocks.CRAFTING_TABLE)
                || WorldView.protection(config).test(Blocks.CRAFTING_TABLE.defaultBlockState())) {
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
