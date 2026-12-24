package pathwalker;

import java.util.ArrayList;
import java.util.Collection;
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
    /** What was looked for in vain, with the reason. */
    private final Map<Item, String> unavailable = new LinkedHashMap<>();
    private Job part;
    private int made;
    private int trouble;
    private boolean noFurnace;
    private BlockPos ownTable;
    private String announced = "";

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
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.recipes = recipes;
        this.item = item;
        this.amount = amount;
        this.usable = usable;
        this.then = then;
    }

    // Planning

    private boolean canCraftNow(LocalPlayer player) {
        CraftPlanner.Plan<Item> plan = recipes.planner().plan(item, amount - made, CraftingJob.carried(player));
        return plan != null && plan.isPossible();
    }

    private SupplyPlanner.Plan<Item> plan(LocalPlayer player, Sources sources) {
        List<SupplyPlanner.Fuel<Item>> fuels = new ArrayList<>();
        for (Item i : BuiltInRegistries.ITEM) {
            ItemStack stack = new ItemStack(i);
            if (i == Items.COAL || i == Items.CHARCOAL || stack.is(ItemTags.PLANKS) || stack.is(ItemTags.LOGS_THAT_BURN)) {
                if (!stack.is(ItemTags.NON_FLAMMABLE_WOOD)) {
                    fuels.add(new SupplyPlanner.Fuel<>(i, smelts(i)));
                }
            }
        }
        SupplyPlanner<Item> planner = new SupplyPlanner<>(new SupplyPlanner.World<>() {
            public Collection<CraftPlanner.Recipe<Item>> recipes(Item i) {
                return recipes.crafting(i);
            }

            public Collection<SupplyPlanner.Smelting<Item>> smelting(Item i) {
                return recipes.smelting(i);
            }

            public double cost(Item i) {
                return sources.cost(i);
            }

            public Item toolFor(Item i) {
                return sources.toolFor(i);
            }
        }, Items.CRAFTING_TABLE, Items.FURNACE, fuels);
        Map<Item, Integer> carried = CraftingJob.carried(player);
        boolean hasTable = Station.isNear(player, Blocks.CRAFTING_TABLE, p -> true);
        boolean hasFurnace = !noFurnace && Station.isNear(player, Blocks.FURNACE, p -> true);
        SupplyPlanner.Plan<Item> plan = planner.plan(item, amount - made, carried, hasTable, hasFurnace);
        if (hasTable && plan != null && plan.gather().keySet().stream().anyMatch(i -> sources.cost(i) > FAR)) {
            // That table will be out of reach by then, so take one along.
            SupplyPlanner.Plan<Item> withTable = planner.plan(item, amount - made, carried, false, hasFurnace);
            return withTable.isPossible() ? withTable : plan;
        }
        return plan;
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
                : plan(player, new Sources(player, config, unavailable.keySet()));
        if (plan == null) {
            // This says what is missing, or that there is no recipe at all.
            return new CraftingJob(walker, config, waypoints, recipes.planner(), item, amount - made).problem(player);
        }
        return plan.isPossible() ? null : problem(plan);
    }

    private String problem(SupplyPlanner.Plan<Item> plan) {
        String reasons = unavailable.isEmpty() ? "" : " " + String.join(" ", new HashSet<>(unavailable.values()));
        return "To craft " + (amount - made) + " " + Recipes.name(item) + " you need something I can't get: "
                + plan.missing().entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", "))
                + "." + reasons;
    }

    /** What has to be gathered, such as "3 Raw Iron, 2 Oak Log", or nothing. */
    String shopping(LocalPlayer player) {
        return canCraftNow(player) ? "" : list(plan(player, new Sources(player, config, unavailable.keySet())).gather());
    }

    /** How many slots the raw materials take up. */
    int stacks(LocalPlayer player) {
        SupplyPlanner.Plan<Item> plan = canCraftNow(player) ? null : plan(player, new Sources(player, config, unavailable.keySet()));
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
    public boolean keeps(Item item) {
        return part != null && part.keeps(item);
    }

    @Override
    public void failed(String reason) {
        if (part != null) {
            part.failed(reason);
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
        Sources sources = new Sources(player, config, unavailable.keySet());
        SupplyPlanner.Plan<Item> plan = plan(player, sources);
        if (plan == null || !plan.isPossible()) {
            stop(client, plan == null ? "I can't make it." : problem(plan));
            return;
        }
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
        Item next = task.gather().keySet().stream().filter(sources::isReady).findFirst()
                .orElse(task.gather().keySet().iterator().next());
        gather(client, player, sources, next, plan.gather().get(next));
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
        job[0] = new CraftingJob(walker, config, waypoints, recipes.planner(), what, count, p -> true, true, reason -> {
            if (job[0].placed() != null) {
                ownTable = job[0].placed();
            }
            made += what == item ? job[0].made() : 0;
            finishPart();
            if (reason != null) {
                stop(client, reason);
            }
        });
        part = job[0];
    }

    private void smelt(Minecraft client, SupplyPlanner.Task<Item> task) {
        Walker.say(client, "Smelting " + task.amount() + " " + Recipes.name(task.item()) + ".");
        part = new SmeltingJob(walker, task.input(), task.item(), task.amount(), task.fuel(), smelts(task.fuel()), reason -> {
            finishPart();
            if (reason == null) {
                made += task.item() == item ? task.amount() : 0;
            } else if (reason.equals(SmeltingJob.NO_FURNACE) && !noFurnace) {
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
            if (reason == null) {
                trouble = 0;
            } else if (reason.startsWith("Your inventory is full")) {
                stop(client, reason);
            } else if (MiningJob.carried(player, Set.of(what)) <= before || ++trouble > MAX_TROUBLE) {
                unavailable.put(what, reason);
            }
        });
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
