package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractCraftingMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import pathwalker.core.CraftPlanner;
import pathwalker.core.Pos;

/**
 * Crafts an item from what the player carries. Recipes that need more than the inventory's own grid are made at the
 * nearest crafting table. If none is close, one is made and placed, after getting the wood for it if necessary.
 */
final class CraftingJob implements Job {
    /** The reason when none can be reached and it may not place one. */
    static final String NO_TABLE = "I can't get to the crafting table.";
    private static final int STORAGE_SLOTS = 36;
    private static final int RESULT_TICKS = 60;
    private static final int TAKE_TICKS = 20;
    /** How much longer to wait for the server to show the whole of a batch. */
    private static final int BATCH_TICKS = 100;
    /** Lets the server's answer arrive before the next click. */
    private static final int PAUSE_TICKS = 2;
    private static final int MAX_WOOD_TRIPS = 3;
    private static final int MAX_TROUBLE = 5;
    /** About how many clicks to make at most to fill the grid once. */
    private static final int MAX_CLICKS = 96;

    private enum Stage { FILL, RESULT, TAKEN }

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final CraftPlanner<Item> planner;
    private final Item item;
    private final int amount;
    private final boolean mayPlace;
    private final Consumer<String> then;
    private final Station table;

    private final Deque<CraftPlanner.Step<Item>> steps = new ArrayDeque<>();
    private MiningJob wood;
    /** What is carried and will be used up. */
    private final Map<Item, Integer> reserved = new HashMap<>();
    private Stage stage = Stage.FILL;
    private int timer;
    private int pause;
    private int made;
    /** How many times over the recipe in the grid is being crafted in one go. */
    private int batch = 1;
    private int woodTrips;
    private int trouble;

    CraftingJob(Walker walker, Config config, Waypoints waypoints, CraftPlanner<Item> planner, Item item, int amount) {
        this(walker, config, waypoints, planner, item, amount, p -> true, true, null);
    }

    /**
     * Crafting as a part of another job.
     *
     * @param usable   which crafting tables may be used
     * @param mayPlace whether to place a new one, and make it if needed, when there is none to go to
     * @param then     called at the end, with the reason if it ended early or else null
     */
    CraftingJob(Walker walker, Config config, Waypoints waypoints, CraftPlanner<Item> planner, Item item, int amount,
                Predicate<Pos> usable, boolean mayPlace, Consumer<String> then) {
        this(walker, config, waypoints, planner, item, amount, usable, mayPlace, Set.of(), then);
    }

    /** @param tables the only crafting tables to use, however far away they are, or none for any that are near */
    CraftingJob(Walker walker, Config config, Waypoints waypoints, CraftPlanner<Item> planner, Item item, int amount,
                Predicate<Pos> usable, boolean mayPlace, Set<BlockPos> tables, Consumer<String> then) {
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.planner = planner;
        this.item = item;
        this.amount = amount;
        this.mayPlace = mayPlace && tables.isEmpty();
        this.then = then;
        this.table = new Station(walker, Blocks.CRAFTING_TABLE, "a crafting table", CraftingMenu.class, usable, tables);
    }

    /** The crafting table that was placed for this, or null. */
    BlockPos placed() {
        return table.placed();
    }

    int made() {
        return made;
    }

    /** Why the item can't be crafted from what the player carries, or null when it can. */
    String problem(LocalPlayer player) {
        CraftPlanner.Plan<Item> plan = planner.plan(item, amount - made, carried(player));
        if (plan == null) {
            return "There is no crafting recipe for " + Recipes.name(item) + ".";
        }
        return plan.isPossible() ? null : "To craft " + (amount - made) + " " + Recipes.name(item) + " you are missing: "
                + plan.missing().entrySet().stream().map(e -> e.getValue() + " " + e.getKey())
                .collect(Collectors.joining(", ")) + ".";
    }

    @Override
    public boolean worksBehindScreen() {
        return false;
    }

    @Override
    public boolean isUsing(Screen screen) {
        return table.isInUse() && screen instanceof CraftingScreen;
    }

    @Override
    public void planned(Pos end) {
        if (wood != null) {
            wood.planned(end);
        }
    }

    @Override
    public List<BlockPos> queue() {
        return wood == null ? List.of() : wood.queue();
    }

    @Override
    public int reserved(Item what) {
        return what == item || wood != null && wood.reserved(what) > 0 ? Integer.MAX_VALUE : reserved.getOrDefault(what, 0);
    }

    @Override
    public void failed(String reason) {
        if (wood != null) {
            wood.failed(reason);
        } else {
            table.failed();
        }
    }

    @Override
    public String title() {
        return "crafting " + Recipes.name(item);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        if (wood != null) {
            return wood.pause(client, player);
        }
        if (stage != Stage.FILL || !table.pause()) {
            return false;
        }
        if (player.containerMenu == player.inventoryMenu) {
            emptyGrid(client, player, player.inventoryMenu);
        }
        steps.clear();
        trouble = 0;
        return true;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        if (wood != null) {
            wood.resume(client, player);
        }
    }

    @Override
    public void close() {
        if (wood != null) {
            wood.close();
        }
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        if (player != null && client.gameMode != null && player.containerMenu == player.inventoryMenu) {
            emptyGrid(client, player, player.inventoryMenu);
        }
        table.close();
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (wood != null) {
            wood.work(client, player);
            return;
        }
        walker.rest(client);
        if (pause > 0) {
            pause--;
            return;
        }
        if (table.wasClosed(player)) {
            resync(player);
            stop(client, "The crafting table was closed.");
            return;
        }
        if (table.isBusy(player)) {
            return;
        }
        if (!steps.isEmpty()) {
            craft(client, player);
            return;
        }
        if (made >= amount) {
            if (then != null) {
                then.accept(null);
            } else {
                walker.done(client, "Crafted " + made + " " + Recipes.name(item) + ".");
            }
            return;
        }
        String problem = problem(player);
        if (problem != null) {
            stop(client, problem);
            return;
        }
        Map<Item, Integer> carried = carried(player);
        CraftPlanner.Plan<Item> plan = planner.plan(item, amount - made, carried);
        reserved.clear();
        carried.forEach((i, count) -> reserved.put(i, count - Math.min(count, plan.left().getOrDefault(i, 0))));
        if (table.isOpen() || plan.steps().stream().allMatch(s -> s.recipe().fits(2, 2))) {
            steps.addAll(grouped(plan.steps()));
        } else {
            getTable(client, player, plan);
        }
    }

    private void stop(Minecraft client, String reason) {
        if (then != null) {
            then.accept(reason);
            return;
        }
        walker.stop(client, (made > 0 ? "Crafted " + made + " of " + amount + " " + Recipes.name(item) + ". " : "") + reason);
    }

    // Getting to a crafting table

    /** @param plan what the table is for, so that its materials are not used up for the table itself */
    private void getTable(Minecraft client, LocalPlayer player, CraftPlanner.Plan<Item> plan) {
        boolean spare = mayPlace && plan.left().getOrDefault(Items.CRAFTING_TABLE, 0) > 0;
        switch (table.approach(client, player, spare)) {
            case BUSY -> {
                return;
            }
            case NO_ROOM -> {
                stop(client, "There is no room here to place a crafting table.");
                return;
            }
            case NONE -> { }
        }
        if (!mayPlace) {
            stop(client, NO_TABLE);
            return;
        }
        CraftPlanner.Plan<Item> forTable = planner.plan(Items.CRAFTING_TABLE, 1, plan.left());
        if (forTable != null && forTable.isPossible()) {
            steps.addAll(grouped(forTable.steps()));
            return;
        }
        getWood(client);
    }

    static int findInInventory(LocalPlayer player, Item wanted) {
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(wanted) && isPlain(stack)) {
                return slot;
            }
        }
        return player.getInventory().getSelectedSlot();
    }

    // Wood

    private void getWood(Minecraft client) {
        if (!config.breaking) {
            stop(client, "There is no crafting table close by, and breaking blocks for wood is off.");
            return;
        }
        if (++woodTrips > MAX_WOOD_TRIPS) {
            stop(client, "I couldn't get wood for a crafting table.");
            return;
        }
        Set<Block> logs = MineCommand.blocks("#minecraft:logs");
        logs.removeIf(b -> WorldView.protection(config).test(b.defaultBlockState()));
        Status.step(client, "Getting wood for a crafting table");
        // One log is enough for the four planks of a table.
        wood = new MiningJob(walker, config, waypoints, "wood", logs, p -> isTree(Minecraft.getInstance().level, p), 1, problem -> {
            wood.close();
            wood = null;
            if (problem != null) {
                stop(client, "I couldn't get wood for a crafting table. " + problem);
            }
        });
    }

    /** Whether a log belongs to a tree rather than a building: there are leaves that grew at the top of it. */
    static boolean isTree(Level level, Pos p) {
        if (level.getChunkSource().getChunkNow(p.x() >> 4, p.z() >> 4) == null) {
            return true;
        }
        BlockPos.MutableBlockPos top = new BlockPos.MutableBlockPos(p.x(), p.y(), p.z());
        for (int i = 0; i < 32 && level.getBlockState(top).is(BlockTags.LOGS); i++) {
            top.move(Direction.UP);
        }
        for (BlockPos q : BlockPos.betweenClosed(top.offset(-2, -2, -2), top.offset(2, 1, 2))) {
            BlockState state = level.getBlockState(q);
            if (state.is(BlockTags.WART_BLOCKS)
                    || state.is(BlockTags.LEAVES) && !state.getValueOrElse(LeavesBlock.PERSISTENT, false)) {
                return true;
            }
        }
        return false;
    }

    // Crafting

    /**
     * Puts the same uses of a recipe next to each other, so that they can be crafted in one go as a player does with a
     * whole stack. What something else is made of still comes first.
     */
    static <I> List<CraftPlanner.Step<I>> grouped(List<CraftPlanner.Step<I>> steps) {
        Map<CraftPlanner.Step<I>, Integer> counts = new LinkedHashMap<>();
        steps.forEach(step -> counts.merge(step, 1, Integer::sum));
        List<CraftPlanner.Step<I>> order = new ArrayList<>();
        List<CraftPlanner.Step<I>> open = new ArrayList<>(counts.keySet());
        while (!open.isEmpty()) {
            CraftPlanner.Step<I> next = null;
            for (CraftPlanner.Step<I> step : open) {
                if (open.stream().noneMatch(other -> other != step && step.items().contains(other.recipe().result()))) {
                    next = step;
                    break;
                }
            }
            if (next == null) {
                // They are made of each other, so the order has to stay as it was planned.
                return steps;
            }
            open.remove(next);
            for (int i = 0; i < counts.get(next); i++) {
                order.add(next);
            }
        }
        return order;
    }

    /** How many of the next steps are the same and can be crafted at once without too many clicks. */
    private int batchSize(CraftPlanner.Step<Item> step) {
        int same = 0, places = 0, limit = 64;
        for (CraftPlanner.Step<Item> next : steps) {
            if (!next.equals(step)) {
                break;
            }
            same++;
        }
        for (Item part : step.items()) {
            if (part != null) {
                places++;
                limit = Math.min(limit, new ItemStack(part).getMaxStackSize());
            }
        }
        limit = Math.min(limit, new ItemStack(step.recipe().result()).getMaxStackSize() == 1 ? 1 : 64);
        return Math.max(1, Math.min(same, Math.min(limit, places <= 1 ? 64 : MAX_CLICKS / places)));
    }

    /** Does the next click of the current recipe. */
    private void craft(Minecraft client, LocalPlayer player) {
        AbstractCraftingMenu menu = (AbstractCraftingMenu) player.containerMenu;
        CraftPlanner.Step<Item> step = steps.peek();
        Slot result = menu.getResultSlot();
        switch (stage) {
            case FILL -> {
                batch = batchSize(step);
                if (emptyGrid(client, player, menu)) {
                    pause = PAUSE_TICKS;
                    if (++trouble > MAX_TROUBLE) {
                        stop(client, "Your inventory is full.");
                    }
                } else if (fillGrid(client, player, menu, step, batch)) {
                    stage = Stage.RESULT;
                    timer = RESULT_TICKS;
                } else {
                    // The inventory is not what it was when this was planned.
                    steps.clear();
                    pause = PAUSE_TICKS;
                    if (++trouble > MAX_TROUBLE) {
                        stop(client, "Your inventory keeps changing.");
                    }
                }
            }
            case RESULT -> {
                if (result.getItem().is(step.recipe().result()) && result.getItem().getCount() == step.recipe().count()) {
                    click(client, player, menu, result.index, 0, ContainerInput.QUICK_MOVE);
                    stage = Stage.TAKEN;
                    timer = TAKE_TICKS;
                    pause = PAUSE_TICKS;
                } else if (--timer <= 0) {
                    stop(client, "The game doesn't let me craft " + Recipes.name(step.recipe().result())
                            + ". You may have to unlock its recipe first.");
                }
            }
            case TAKEN -> {
                // The game here only expects the first of a batch. The rest shows once the server has answered, which
                // takes a while when it is busy, and nothing may be planned on the inventory before that.
                boolean settled = batch == 1 || menu.getInputGridSlots().stream()
                        .noneMatch(slot -> slot.hasItem() && step.items().contains(slot.getItem().getItem()));
                if (!result.hasItem() && !settled) {
                    if (--timer <= -BATCH_TICKS) {
                        // Not all of it was made. Look at what is there now.
                        steps.clear();
                        stage = Stage.FILL;
                        pause = PAUSE_TICKS;
                        if (++trouble > MAX_TROUBLE) {
                            stop(client, "Your inventory keeps changing.");
                        }
                    }
                } else if (!result.hasItem()) {
                    for (int i = 0; i < batch; i++) {
                        steps.remove();
                    }
                    stage = Stage.FILL;
                    trouble = 0;
                    if (step.recipe().result() == item) {
                        made += step.recipe().count() * batch;
                        Status.progress(client, "Crafted " + made + " of " + amount + " "
                                + Recipes.name(item));
                    }
                } else if (--timer <= 0) {
                    stop(client, "Your inventory is full.");
                }
            }
        }
    }

    /** Puts this many items in each place of the grid. False when something is not there. */
    private static boolean fillGrid(Minecraft client, LocalPlayer player, AbstractCraftingMenu menu,
                                    CraftPlanner.Step<Item> step, int each) {
        Map<Item, List<Integer>> places = new LinkedHashMap<>();
        for (int i = 0; i < step.items().size(); i++) {
            if (step.items().get(i) != null) {
                int width = step.recipe().width();
                int place = i / width * menu.getGridWidth() + i % width;
                places.computeIfAbsent(step.items().get(i), k -> new ArrayList<>())
                        .add(menu.getInputGridSlots().get(place).index);
            }
        }
        for (var entry : places.entrySet()) {
            for (int place : entry.getValue()) {
                int need = each;
                while (need > 0) {
                    Slot source = findSlot(player, menu, entry.getKey());
                    if (source == null) {
                        return false;
                    }
                    int count = source.getItem().getCount();
                    click(client, player, menu, source.index, 0, ContainerInput.PICKUP);
                    if (count <= need) {
                        // The whole stack at once.
                        click(client, player, menu, place, 0, ContainerInput.PICKUP);
                        need -= count;
                        continue;
                    }
                    for (; need > 0; need--) {
                        click(client, player, menu, place, 1, ContainerInput.PICKUP);
                    }
                    click(client, player, menu, source.index, 0, ContainerInput.PICKUP);
                }
            }
        }
        return true;
    }

    /** Moves anything left in the grid back to the inventory. True when there was something. */
    private static boolean emptyGrid(Minecraft client, LocalPlayer player, AbstractCraftingMenu menu) {
        boolean any = false;
        for (Slot slot : menu.getInputGridSlots()) {
            if (slot.hasItem()) {
                click(client, player, menu, slot.index, 0, ContainerInput.QUICK_MOVE);
                any = true;
            }
        }
        return any;
    }

    static void click(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, int slot, int button,
                              ContainerInput input) {
        client.gameMode.handleContainerInput(menu.containerId, slot, button, input, player);
    }

    /**
     * Asks the server what the player carries. A whole batch is crafted there at once while the game here only expects the
     * first of it, and the answer is lost when the screen is closed in that moment.
     */
    static void resync(LocalPlayer player) {
        AbstractContainerMenu menu = player.inventoryMenu;
        // A click on nothing, numbered so that the server takes it for out of date and sends everything again.
        player.connection.send(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(menu.containerId,
                menu.getStateId() - 1, (short) -1, (byte) 0, ContainerInput.PICKUP,
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), net.minecraft.network.HashedStack.EMPTY));
    }

    static Slot findSlot(LocalPlayer player, AbstractContainerMenu menu, Item wanted) {
        for (Slot slot : menu.slots) {
            if (slot.container == player.getInventory() && slot.getContainerSlot() < STORAGE_SLOTS
                    && slot.getItem().is(wanted) && isPlain(slot.getItem())) {
                return slot;
            }
        }
        return null;
    }

    /** Named, enchanted, worn or filled items are never used up. */
    static boolean isPlain(ItemStack stack) {
        return !stack.isEmpty() && stack.getComponentsPatch().isEmpty();
    }

    static Map<Item, Integer> carried(LocalPlayer player) {
        Inventory inventory = player.getInventory();
        Map<Item, Integer> items = new LinkedHashMap<>();
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (isPlain(stack)) {
                items.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        return items;
    }
}
