package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.player.Inventory;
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
import net.minecraft.world.phys.AABB;
import pathwalker.core.CraftPlanner;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/**
 * Crafts an item from what the player carries. Recipes that need more than the inventory's own grid are made at the
 * nearest crafting table. If none is close, one is made and placed, after getting the wood for it if necessary.
 */
final class CraftingJob implements Job {
    /** A crafting table further away than this is not worth the walk. */
    private static final int TABLE_RANGE = 64;
    private static final int STORAGE_SLOTS = 36;
    private static final int OPEN_TICKS = 30;
    private static final int PLACE_TICKS = 20;
    private static final int RESULT_TICKS = 60;
    private static final int TAKE_TICKS = 20;
    /** Lets the server's answer arrive before the next click. */
    private static final int PAUSE_TICKS = 2;
    private static final int MAX_WOOD_TRIPS = 3;
    private static final int MAX_TROUBLE = 5;
    private static final int MAX_OPEN_TRIES = 4;
    private static final int OPEN_RANGE = 24;

    private enum Stage { FILL, RESULT, TAKEN }

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final CraftPlanner<Item> planner;
    private final Item item;
    private final int amount;
    private final Predicate<Pos> usable;
    private final Consumer<String> then;
    private final Target.Block table;

    private final Deque<CraftPlanner.Step<Item>> steps = new ArrayDeque<>();
    private final Set<BlockPos> badTables = new HashSet<>();
    private final Set<BlockPos> badSpots = new HashSet<>();
    private final Set<BlockPos> tried = new HashSet<>();
    private MiningJob wood;
    private Stage stage = Stage.FILL;
    private BlockPos opening;
    private BlockPos placing;
    private int timer;
    private int pause;
    private int made;
    private int woodTrips;
    private int trouble;
    private boolean travelling;
    private boolean noTable;
    private boolean open;

    CraftingJob(Walker walker, Config config, Waypoints waypoints, CraftPlanner<Item> planner, Item item, int amount) {
        this(walker, config, waypoints, planner, item, amount, p -> true, null);
    }

    /**
     * Crafting as a part of another job.
     *
     * @param usable which crafting tables may be used. No new one is placed
     * @param then   called at the end, with the reason if it ended early or else null
     */
    CraftingJob(Walker walker, Config config, Waypoints waypoints, CraftPlanner<Item> planner, Item item, int amount,
                Predicate<Pos> usable, Consumer<String> then) {
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.planner = planner;
        this.item = item;
        this.amount = amount;
        this.usable = usable;
        this.then = then;
        this.table = new Target.Block("a crafting table", state -> state.is(Blocks.CRAFTING_TABLE), usable,
                TABLE_RANGE);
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
    public boolean isUsing(Screen screen) {
        return (open || opening != null) && screen instanceof CraftingScreen;
    }

    @Override
    public void failed(String reason) {
        if (wood != null) {
            wood.failed(reason);
        } else {
            travelling = false;
            noTable = true;
        }
    }

    @Override
    public void close() {
        table.close();
        if (wood != null) {
            wood.close();
        }
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        if (open && player.containerMenu instanceof CraftingMenu) {
            player.closeContainer();
        } else if (player.containerMenu == player.inventoryMenu) {
            emptyGrid(client, player, player.inventoryMenu);
        }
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
        if (opening != null) {
            waitForTable(player);
            return;
        }
        if (open && !(player.containerMenu instanceof CraftingMenu)) {
            open = false;
            stop(client, "The crafting table was closed.");
            return;
        }
        if (placing != null) {
            if (player.level().getBlockState(placing).is(Blocks.CRAFTING_TABLE)) {
                placing = null;
            } else if (--timer <= 0) {
                badSpots.add(placing);
                placing = null;
            }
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
        CraftPlanner.Plan<Item> plan = planner.plan(item, amount - made, carried(player));
        if (open || plan.steps().stream().allMatch(s -> s.recipe().fits(2, 2))) {
            steps.addAll(plan.steps());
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
        BlockPos near = tableInReach(player);
        if (near != null) {
            travelling = false;
            opening = near;
            timer = OPEN_TICKS;
            walker.use(client, player, near);
            return;
        }
        if (travelling) {
            // Next to one that can't be used from here.
            travelling = false;
            giveUpOnTouched(player);
        }
        if (!noTable) {
            travelling = true;
            walker.travel(client, table);
            return;
        }
        if (then != null) {
            stop(client, "I can't get to the crafting table.");
            return;
        }
        if (plan.left().getOrDefault(Items.CRAFTING_TABLE, 0) > 0) {
            place(client, player);
            return;
        }
        CraftPlanner.Plan<Item> forTable = planner.plan(Items.CRAFTING_TABLE, 1, plan.left());
        if (forTable != null && forTable.isPossible()) {
            steps.addAll(forTable.steps());
            return;
        }
        getWood(client);
    }

    private BlockPos tableInReach(LocalPlayer player) {
        int reach = (int) Math.ceil(player.blockInteractionRange());
        BlockPos feet = player.blockPosition();
        for (BlockPos p : BlockPos.withinManhattan(feet, 2 * reach)) {
            if (player.level().getBlockState(p).is(Blocks.CRAFTING_TABLE) && !badTables.contains(p)
                    && usable.test(new Pos(p.getX(), p.getY(), p.getZ())) && walker.canUse(player, p)) {
                return p.immutable();
            }
        }
        return null;
    }

    private void waitForTable(LocalPlayer player) {
        if (player.containerMenu instanceof CraftingMenu) {
            opening = null;
            open = true;
            pause = PAUSE_TICKS;
        } else if (--timer <= 0) {
            badTables.add(opening);
            table.reject(new Pos(opening.getX(), opening.getY(), opening.getZ()));
            opening = null;
        }
    }

    private void giveUpOnTouched(LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 2, 1))) {
            if (player.level().getBlockState(p).is(Blocks.CRAFTING_TABLE)) {
                table.reject(new Pos(p.getX(), p.getY(), p.getZ()));
            }
        }
        noTable |= ++trouble > MAX_TROUBLE;
    }

    private void place(Minecraft client, LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        for (BlockPos p : BlockPos.withinManhattan(feet, 4)) {
            if (canHoldTable(player, p) && walker.canPlaceOn(player, p.below())) {
                Tools.hold(client, findInInventory(player, Items.CRAFTING_TABLE));
                placing = p.immutable();
                timer = PLACE_TICKS;
                walker.placeOn(client, player, placing.below());
                return;
            }
        }
        BlockPos open = tried.size() < MAX_OPEN_TRIES ? openGround(player) : null;
        if (open == null) {
            stop(client, "There is no room here to place a crafting table.");
            return;
        }
        tried.add(open);
        walker.travel(client, new Target.Place("open ground", new Goal.At(new Pos(open.getX(), open.getY(), open.getZ()))));
    }

    /** The nearest place to stand with room for a table beside it. There is none in a treetop, for example. */
    private BlockPos openGround(LocalPlayer player) {
        for (BlockPos p : BlockPos.withinManhattan(player.blockPosition(), OPEN_RANGE)) {
            if (tried.contains(p) || !isFree(player, p) || !isFree(player, p.above())
                    || player.level().getBlockState(p.below()).is(BlockTags.LOGS)
                    || !player.level().getBlockState(p.below()).isFaceSturdy(player.level(), p.below(), Direction.UP)) {
                continue;
            }
            for (Direction side : Direction.Plane.HORIZONTAL) {
                if (canHoldTable(player, p.relative(side)) && isFree(player, p.relative(side).above())) {
                    return p.immutable();
                }
            }
        }
        return null;
    }

    private static boolean isFree(LocalPlayer player, BlockPos p) {
        BlockState state = player.level().getBlockState(p);
        return state.canBeReplaced() && state.getFluidState().isEmpty();
    }

    private boolean canHoldTable(LocalPlayer player, BlockPos p) {
        Level level = player.level();
        BlockState state = level.getBlockState(p);
        BlockState support = level.getBlockState(p.below());
        AABB box = new AABB(p);
        return !badSpots.contains(p) && state.canBeReplaced() && state.getFluidState().isEmpty()
                && support.isFaceSturdy(level, p.below(), Direction.UP) && !support.hasBlockEntity()
                && support.getMenuProvider(level, p.below()) == null
                && !box.intersects(player.getBoundingBox()) && level.getEntities(player, box).isEmpty();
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
        Walker.say(client, "There is no crafting table close by, so I'm getting wood for one.");
        Level level = client.level;
        // One log is enough for the four planks of a table.
        wood = new MiningJob(walker, config, waypoints, "wood", logs, p -> isTree(level, p), 1, problem -> {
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

    /** Does the next click of the current recipe. */
    private void craft(Minecraft client, LocalPlayer player) {
        AbstractCraftingMenu menu = (AbstractCraftingMenu) player.containerMenu;
        CraftPlanner.Step<Item> step = steps.peek();
        Slot result = menu.getResultSlot();
        switch (stage) {
            case FILL -> {
                if (emptyGrid(client, player, menu)) {
                    pause = PAUSE_TICKS;
                    if (++trouble > MAX_TROUBLE) {
                        stop(client, "Your inventory is full.");
                    }
                } else if (fillGrid(client, player, menu, step)) {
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
                if (!result.hasItem()) {
                    steps.remove();
                    stage = Stage.FILL;
                    trouble = 0;
                    if (step.recipe().result() == item) {
                        made += step.recipe().count();
                        client.gui.hud.setOverlayMessage(Component.literal("Crafted " + made + " of " + amount + " "
                                + Recipes.name(item)), false);
                    }
                } else if (--timer <= 0) {
                    stop(client, "Your inventory is full.");
                }
            }
        }
    }

    /** Puts one item in each place of the grid. False when something is not there. */
    private static boolean fillGrid(Minecraft client, LocalPlayer player, AbstractCraftingMenu menu,
                                    CraftPlanner.Step<Item> step) {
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
            Deque<Integer> open = new ArrayDeque<>(entry.getValue());
            while (!open.isEmpty()) {
                Slot source = findSlot(player, menu, entry.getKey());
                if (source == null) {
                    return false;
                }
                int count = source.getItem().getCount();
                click(client, player, menu, source.index, 0, ContainerInput.PICKUP);
                for (; count > 0 && !open.isEmpty(); count--) {
                    click(client, player, menu, open.remove(), 1, ContainerInput.PICKUP);
                }
                if (!menu.getCarried().isEmpty()) {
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

    private static void click(Minecraft client, LocalPlayer player, AbstractCraftingMenu menu, int slot, int button,
                              ContainerInput input) {
        client.gameMode.handleContainerInput(menu.containerId, slot, button, input, player);
    }

    private static Slot findSlot(LocalPlayer player, AbstractCraftingMenu menu, Item wanted) {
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
