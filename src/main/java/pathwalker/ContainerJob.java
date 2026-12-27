package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.BlastFurnaceMenu;
import net.minecraft.world.inventory.BrewingStandMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CrafterMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.SmokerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipePropertySet;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Opens a chest, furnace or anything else that holds items, and puts things in, takes them out or replaces them. */
final class ContainerJob extends SiteJob {
    private static final String CHEST = "minecraft:chest";
    private static final int STORAGE_SLOTS = 36;
    private static final int OPEN_TICKS = 40;
    /** Lets the server's answer arrive before the next click. */
    private static final int PAUSE_TICKS = 3;
    private static final int MAX_KINDS = 30;
    /** The slots of a brewing stand. */
    private static final int INGREDIENT = 3, BREWING_FUEL = 4;

    enum Act { OPEN, PUT_IN, TAKE_OUT, REPLACE }

    private final Act act;
    private final Item item;
    private final int amount;
    private final String slot;
    private final Item old;
    private final boolean leaveOpen;
    /** Whether barrels only come after the chests. */
    private final boolean chestFirst;

    private boolean opening;
    private boolean open;
    private int timer;
    private int moved;
    /** The slots to replace something in, or null before they have been chosen. */
    private Deque<Slot> replacing;
    private int replaced;
    /** How many to put where something was taken out, or 0. */
    private int owed;
    private int tried;

    /**
     * @param item      what to move, or for {@link Act#OPEN} what has to be in it, or null for anything
     * @param amount    how many to move, or 0 for all
     * @param slot      which slot, by its name or number, or an empty text for any
     * @param old       what to replace, or null for whatever is in the slot
     * @param leaveOpen whether to leave it open for the player in the end
     */
    ContainerJob(Walker walker, Site site, Act act, Item item, int amount, String slot, Item old, boolean leaveOpen) {
        // What somebody calls a chest may well be a barrel.
        super(walker, site.block().equals(CHEST) ? new Site(Site.STORAGE, site.at(), site.name(), site.area()) : site);
        this.chestFirst = site.block().equals(CHEST);
        this.act = act;
        this.item = item;
        this.amount = amount;
        this.slot = slot;
        this.old = old;
        this.leaveOpen = leaveOpen;
    }

    @Override
    public int reserved(Item what) {
        return what == item && (act == Act.PUT_IN || act == Act.REPLACE) ? Integer.MAX_VALUE : 0;
    }

    @Override
    public boolean isUsing(Screen screen) {
        return (open || opening) && screen instanceof AbstractContainerScreen && !(screen instanceof InventoryScreen);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        // It doesn't take long, and must not be done twice.
        return !open && !opening;
    }

    @Override
    public void close() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (open && player != null && player.containerMenu != player.inventoryMenu) {
            player.closeContainer();
        }
        open = false;
        opening = false;
    }

    // Choosing

    private static boolean opens(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getMenuProvider(level, pos) != null || state.getBlock() instanceof EnderChestBlock;
    }

    @Override
    List<BlockPos> choose(Minecraft client, LocalPlayer player) {
        if ((act == Act.PUT_IN || act == Act.REPLACE) && Hands.count(player, item) == 0) {
            walker.stop(client, "You don't carry any " + Recipes.name(item) + ".");
            return List.of();
        }
        Level level = player.level();
        List<BlockPos> found = site.find(player);
        if (found.isEmpty()) {
            walker.stop(client, site.at() == null ? site.missing() : "There is no " + site.text() + ".");
            return found;
        }
        Set<BlockPos> seen = new HashSet<>();
        List<BlockPos> all = new ArrayList<>();
        for (BlockPos p : found) {
            if (opens(level, p) && seen.add(p)) {
                all.add(p);
                seen.addAll(halves(level, p));
            }
        }
        if (all.isEmpty()) {
            walker.stop(client, "A " + site.kind() + " can't be opened.");
        }
        if (chestFirst) {
            all.sort(Comparator.comparing((BlockPos p) -> Boxes.isBox(level.getBlockState(p))).thenComparing(p -> Chests.isBarrel(level.getBlockState(p))));
        }
        Item wanted = act == Act.REPLACE ? old : act == Act.PUT_IN ? null : item;
        if (wanted != null) {
            // First those that had it the last time, then those that nobody has looked into.
            all.sort(Comparator.comparingInt(p -> {
                if (!Chests.isStorage(level.getBlockState(p))) {
                    return 1;
                }
                List<ItemStack> contents = PathwalkerClient.stock.contents(Chests.at(level, p));
                return contents == null ? 1 : contents.stream().anyMatch(s -> s.is(wanted)) ? 0 : 2;
            }));
        }
        return all;
    }

    private static List<BlockPos> halves(Level level, BlockPos pos) {
        return Chests.isStorage(level.getBlockState(pos)) ? Chests.at(level, pos).halves() : List.of(pos);
    }

    @Override
    boolean canDo(LocalPlayer player, Vec3 eye, AABB body, boolean now) {
        return halves(player.level(), current).stream().anyMatch(p -> walker.canUse(player, eye, p));
    }

    /** What the player calls the current one. */
    private String kind() {
        return !site.block().equals(Site.STORAGE) ? site.kind() : Chests.at(Minecraft.getInstance().level, current).kind(Minecraft.getInstance().level);
    }

    // Working

    @Override
    void act(Minecraft client, LocalPlayer player) {
        AbstractContainerMenu menu = player.containerMenu;
        if (open) {
            if (menu == player.inventoryMenu) {
                open = false;
                walker.handOver(client, "Stopped because the " + kind() + " was closed.");
                return;
            }
            pause = PAUSE_TICKS;
            switch (act) {
                case OPEN -> look(client, player, menu);
                case PUT_IN -> putIn(client, player, menu);
                case TAKE_OUT -> takeOut(client, player, menu);
                case REPLACE -> replace(client, player, menu);
            }
            return;
        }
        if (!opening) {
            for (BlockPos half : halves(player.level(), current)) {
                if (walker.canUse(player, half)) {
                    opening = true;
                    timer = OPEN_TICKS;
                    walker.use(client, player, half);
                    return;
                }
            }
            acting = false;
            return;
        }
        // It has a number from the moment that the server has sent what is inside.
        if (menu != player.inventoryMenu && (menu.getStateId() != 0 || timer < OPEN_TICKS / 2)) {
            opening = false;
            if (act != Act.OPEN && !isStorage(menu)) {
                player.closeContainer();
                walker.stop(client, "Nothing can be kept in a " + kind() + ".");
                return;
            }
            open = true;
            tried++;
            replacing = null;
            pause = PAUSE_TICKS;
        } else if (--timer <= 0) {
            opening = false;
            leave(player, "The " + kind() + " at " + Site.place(current) + " doesn't open.");
        }
    }

    /** Goes on with the next one. */
    private void leave(LocalPlayer player, String reason) {
        if (open) {
            player.closeContainer();
        }
        open = false;
        problem = reason == null ? problem : reason;
        next();
    }

    private static boolean isStorage(AbstractContainerMenu menu) {
        return menu instanceof ChestMenu || menu instanceof ShulkerBoxMenu || menu instanceof HopperMenu || menu instanceof DispenserMenu
                || menu instanceof AbstractFurnaceMenu || menu instanceof BrewingStandMenu || menu instanceof CrafterMenu;
    }

    private String place() {
        return "the " + kind() + " at " + Site.place(current);
    }

    private void look(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        List<Slot> slots = isStorage(menu) ? own(player, menu) : List.of();
        if (item != null && slots.stream().noneMatch(s -> s.getItem().is(item))) {
            leave(player, null);
            return;
        }
        String message = "Opened " + place() + "." + (isStorage(menu) ? " " + contents(menu, slots) : "");
        // It stays open when the job ends without closing it.
        open = !leaveOpen;
        walker.done(client, message);
    }

    private String contents(AbstractContainerMenu menu, List<Slot> slots) {
        Map<String, Integer> all = new LinkedHashMap<>();
        for (Slot s : slots) {
            if (s.hasItem()) {
                String name = nameOf(menu, s);
                all.merge(Recipes.name(s.getItem().getItem()) + (name.isEmpty() ? "" : " (" + name + ")"), s.getItem().getCount(), Integer::sum);
            }
        }
        return all.isEmpty() ? "It is empty." : "In it: " + all.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(MAX_KINDS).map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", ")) + (all.size() > MAX_KINDS ? " and more." : ".");
    }

    // Slots

    private static List<Slot> own(LocalPlayer player, AbstractContainerMenu menu) {
        return menu.slots.stream().filter(s -> s.container != player.getInventory()).toList();
    }

    private static String nameOf(AbstractContainerMenu menu, Slot s) {
        if (menu instanceof AbstractFurnaceMenu) {
            return s.index == AbstractFurnaceMenu.INGREDIENT_SLOT ? "input" : s.index == AbstractFurnaceMenu.FUEL_SLOT ? "fuel" : "output";
        }
        return !(menu instanceof BrewingStandMenu) ? "" : s.index == INGREDIENT ? "ingredient" : s.index == BREWING_FUEL ? "fuel" : "bottle";
    }

    /** The slots that were asked for, or null when there are no such slots. */
    private List<Slot> named(LocalPlayer player, AbstractContainerMenu menu) {
        List<Slot> all = own(player, menu);
        if (slot.isEmpty()) {
            return all;
        }
        if (slot.matches("\\d+")) {
            int number = Integer.parseInt(slot);
            return number >= 1 && number <= all.size() ? List.of(all.get(number - 1)) : null;
        }
        String name = !(menu instanceof BrewingStandMenu) ? slot : slot.equals("input") ? "ingredient" : slot.equals("output") ? "bottle" : slot;
        List<Slot> found = all.stream().filter(s -> nameOf(menu, s).equals(name)).toList();
        return found.isEmpty() ? null : found;
    }

    private static boolean canSmelt(LocalPlayer player, AbstractContainerMenu menu, ItemStack stack) {
        return player.level().recipeAccess().propertySet(menu instanceof BlastFurnaceMenu ? RecipePropertySet.BLAST_FURNACE_INPUT
                : menu instanceof SmokerMenu ? RecipePropertySet.SMOKER_INPUT : RecipePropertySet.FURNACE_INPUT).test(stack);
    }

    /** Whether something belongs in a slot. The game lets anything into the top of a furnace, but it would only be in the way there. */
    private static boolean belongs(LocalPlayer player, AbstractContainerMenu menu, Slot s, ItemStack stack) {
        return s.mayPlace(stack) && !(menu instanceof AbstractFurnaceMenu && s.index == AbstractFurnaceMenu.INGREDIENT_SLOT && !canSmelt(player, menu, stack));
    }

    private static int room(Slot s, ItemStack stack) {
        int most = Math.min(s.getMaxStackSize(stack), stack.getMaxStackSize());
        return !s.hasItem() ? most : ItemStack.isSameItemSameComponents(s.getItem(), stack) ? Math.max(0, most - s.getItem().getCount()) : 0;
    }

    /** The places in the inventory that hold an item, those without anything special about them first. */
    private static List<Slot> carried(LocalPlayer player, AbstractContainerMenu menu, Item what) {
        return menu.slots.stream().filter(s -> s.container == player.getInventory() && s.getContainerSlot() < STORAGE_SLOTS && s.getItem().is(what))
                .sorted(Comparator.comparing(s -> !CraftingJob.isPlain(s.getItem()))).toList();
    }

    /** Where in the inventory at least one of these fits. */
    private static Slot pocket(LocalPlayer player, AbstractContainerMenu menu, ItemStack stack) {
        List<Slot> all = menu.slots.stream().filter(s -> s.container == player.getInventory() && s.getContainerSlot() < STORAGE_SLOTS
                && room(s, stack) > 0).toList();
        return all.stream().filter(Slot::hasItem).findFirst().orElse(all.isEmpty() ? null : all.get(0));
    }

    /** Moves some of what is in one slot to another that has room for it. */
    private static void move(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, Slot from, Slot to, int count) {
        int there = from.getItem().getCount();
        CraftingJob.click(client, player, menu, from.index, 0, ContainerInput.PICKUP);
        if (count >= there) {
            CraftingJob.click(client, player, menu, to.index, 0, ContainerInput.PICKUP);
        } else {
            for (int i = 0; i < count; i++) {
                CraftingJob.click(client, player, menu, to.index, 1, ContainerInput.PICKUP);
            }
        }
        if (!menu.getCarried().isEmpty()) {
            CraftingJob.click(client, player, menu, from.index, 0, ContainerInput.PICKUP);
        }
    }

    // Moving

    private int remaining() {
        return amount == 0 ? Integer.MAX_VALUE : amount - moved;
    }

    private void putIn(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        List<Slot> from = carried(player, menu, item);
        if (from.isEmpty() || remaining() <= 0) {
            walker.done(client, "Put " + moved + " " + Recipes.name(item) + " into " + place() + "." + (remaining() > 0 && amount > 0 ? " There were no more." : ""));
            return;
        }
        List<Slot> slots = named(player, menu);
        if (slots == null) {
            leave(player, noSlot());
            return;
        }
        if (menu instanceof BrewingStandMenu && slot.isEmpty()) {
            // Blaze powder is fuel first.
            slots = slots.stream().sorted(Comparator.comparingInt(s -> s.index == BREWING_FUEL ? 0 : 1)).toList();
        } else if (menu instanceof AbstractFurnaceMenu && slot.isEmpty() && canSmelt(player, menu, from.get(0).getItem())) {
            slots = slots.stream().filter(s -> s.index == AbstractFurnaceMenu.INGREDIENT_SLOT).toList();
        }
        ItemStack stack = from.get(0).getItem();
        List<Slot> fitting = slots.stream().filter(s -> belongs(player, menu, s, stack)).toList();
        Slot to = fitting.stream().filter(s -> s.hasItem() && room(s, stack) > 0).findFirst()
                .orElse(fitting.stream().filter(s -> !s.hasItem()).findFirst().orElse(null));
        if (to == null) {
            leave(player, fitting.isEmpty() ? Recipes.name(item) + " doesn't belong in " + (slot.isEmpty() ? "" : "slot " + slot + " of ") + place() + "."
                    : "There is no room in " + place() + (slots.size() == 1 && slots.get(0).hasItem() ? ", " + describe(slots.get(0)) + " is in the way." : "."));
            return;
        }
        int count = Math.min(Math.min(stack.getCount(), room(to, stack)), remaining());
        move(client, player, menu, from.get(0), to, count);
        moved += count;
    }

    private String noSlot() {
        return "The " + kind() + " has no slot " + slot + ".";
    }

    private static String describe(Slot s) {
        return s.getItem().getCount() + " " + Recipes.name(s.getItem().getItem());
    }

    private void takeOut(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        List<Slot> slots = named(player, menu);
        if (slots == null) {
            leave(player, noSlot());
            return;
        }
        Slot from = slots.stream().filter(s -> s.hasItem() && (item == null || s.getItem().is(item)) && s.mayPickup(player))
                .min(Comparator.comparing(s -> !CraftingJob.isPlain(s.getItem()))).orElse(null);
        if (from == null || remaining() <= 0) {
            if (remaining() <= 0 || amount == 0 && moved > 0) {
                walker.done(client, taken(player));
            } else {
                leave(player, null);
            }
            return;
        }
        ItemStack stack = from.getItem().copy();
        int count;
        if (stack.getCount() <= remaining() || !from.mayPlace(stack)) {
            CraftingJob.click(client, player, menu, from.index, 0, ContainerInput.QUICK_MOVE);
            count = stack.getCount() - from.getItem().getCount();
        } else {
            Slot to = pocket(player, menu, stack);
            count = to == null ? 0 : Math.min(remaining(), room(to, stack));
            if (to != null) {
                move(client, player, menu, from, to, count);
            }
        }
        moved += count;
        if (count == 0) {
            walker.stop(client, (moved > 0 ? taken(player) + " " : "") + "Your inventory is full.");
        }
    }

    private String taken(LocalPlayer player) {
        return "Took " + moved + " " + (item == null ? "items" : Recipes.name(item)) + " out of the " + kind() + ".";
    }

    private void replace(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        if (replacing == null) {
            List<Slot> slots = named(player, menu);
            if (slots == null) {
                leave(player, noSlot());
                return;
            }
            replacing = new ArrayDeque<>(slots.stream().filter(s -> old == null ? slots.size() == 1 : s.getItem().is(old)).toList());
            if (replacing.isEmpty()) {
                leave(player, null);
                return;
            }
        }
        Slot at = replacing.peek();
        List<Slot> from = carried(player, menu, item);
        if (at == null || from.isEmpty() || remaining() <= 0) {
            String message = "Put " + moved + " " + Recipes.name(item) + " into " + place() + (old == null ? "" : " instead of " + Recipes.name(old)) + ".";
            if (moved == 0) {
                walker.stop(client, "You don't carry any more " + Recipes.name(item) + ".");
            } else {
                walker.done(client, message + (at != null && remaining() > 0 ? " There was not enough for all of it." : ""));
            }
            return;
        }
        ItemStack stack = from.get(0).getItem();
        if (!belongs(player, menu, at, stack)) {
            leave(player, Recipes.name(item) + " doesn't belong in that slot of " + place() + ".");
            return;
        }
        if (owed == 0) {
            owed = amount > 0 ? remaining() : at.hasItem() ? at.getItem().getCount() : Integer.MAX_VALUE;
            if (at.hasItem()) {
                CraftingJob.click(client, player, menu, at.index, 0, ContainerInput.QUICK_MOVE);
                if (at.hasItem()) {
                    walker.stop(client, "Your inventory is full, so there is nowhere to put the " + Recipes.name(at.getItem().getItem()) + ".");
                }
                return;
            }
        }
        int count = Math.min(Math.min(stack.getCount(), room(at, stack)), owed);
        if (count > 0) {
            move(client, player, menu, from.get(0), at, count);
            moved += count;
            owed -= count;
        }
        if (owed <= 0 || room(at, stack) == 0 || count == 0) {
            owed = 0;
            replacing.poll();
        }
    }

    @Override
    void finish(Minecraft client, LocalPlayer player) {
        if (act == Act.TAKE_OUT && moved > 0) {
            walker.done(client, taken(player) + " There was no more.");
            return;
        }
        if (act == Act.REPLACE && moved > 0) {
            walker.done(client, "Put in " + moved + " " + Recipes.name(item) + "." + (problem == null ? "" : " " + problem));
            return;
        }
        if (act == Act.PUT_IN && moved > 0) {
            walker.stop(client, "Put in only " + moved + " " + Recipes.name(item) + ". " + problem);
            return;
        }
        Item wanted = act == Act.REPLACE ? old : act == Act.PUT_IN ? null : item;
        walker.stop(client, problem != null ? problem : wanted == null ? "There is nothing in it."
                : "There is no " + Recipes.name(wanted) + " in " + (tried == 1 ? "the " + site.text() : "any of the " + tried + " I opened (" + site.text() + ")") + ".");
    }
}
