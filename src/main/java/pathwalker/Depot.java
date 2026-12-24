package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import pathwalker.Chests.Chest;

/** The chests next to a building site, for materials that don't fit in the inventory. */
final class Depot {
    static final int SLOTS = 27;
    private static final int STORAGE_SLOTS = 36;

    private enum Order { NONE, LOOK, PUT, TAKE }

    private final Chests access;
    /** All chests with what was in them when they were closed, or null where that isn't known yet. */
    private final Map<BlockPos, List<ItemStack>> chests = new LinkedHashMap<>();
    /** Those that this order is done with. */
    private final Set<BlockPos> visited = new HashSet<>();
    private Order order = Order.NONE;
    private IntPredicate movable;
    private Map<Item, Integer> wanted = Map.of();
    private BlockPos current;

    Depot(Walker walker) {
        this.access = new Chests(walker);
    }

    void add(BlockPos chest, boolean empty) {
        List<ItemStack> contents = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            contents.add(ItemStack.EMPTY);
        }
        chests.put(chest, empty ? contents : null);
    }

    void remove(BlockPos chest) {
        chests.remove(chest);
    }

    List<BlockPos> chests() {
        return List.copyOf(chests.keySet());
    }

    boolean isBusy() {
        return order != Order.NONE;
    }

    int count(Item item) {
        return chests.values().stream().filter(c -> c != null).flatMap(List::stream)
                .filter(stack -> stack.is(item) && CraftingJob.isPlain(stack)).mapToInt(ItemStack::getCount).sum();
    }

    int freeSlots() {
        return (int) chests.values().stream().filter(c -> c != null).flatMap(List::stream).filter(ItemStack::isEmpty).count();
    }

    boolean isEmpty() {
        return chests.values().stream().allMatch(c -> c != null && c.stream().allMatch(ItemStack::isEmpty));
    }

    /** Goes to see what is in the chests that aren't known yet. */
    void look() {
        begin(Order.LOOK);
    }

    /** @param movable which slots of the inventory to empty */
    void put(IntPredicate movable) {
        this.movable = movable;
        begin(Order.PUT);
    }

    /** @param wanted how many of each item to carry in the end */
    void take(Map<Item, Integer> wanted) {
        this.wanted = wanted;
        begin(Order.TAKE);
    }

    private void begin(Order next) {
        order = next;
        visited.clear();
        current = null;
    }

    boolean isUsing(Screen screen) {
        return access.isUsing(screen);
    }

    void failed() {
        access.failed();
    }

    void close() {
        access.close();
        order = Order.NONE;
    }

    /** False when the order can't be finished because the chest was closed by someone else. */
    boolean work(Minecraft client, LocalPlayer player) {
        if (current == null) {
            current = chests.keySet().stream().filter(p -> !visited.contains(p) && isUseful(player, p))
                    .min(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition()))).orElse(null);
            if (current == null) {
                close();
                return true;
            }
        }
        switch (access.visit(client, player, new Chest(List.of(current)))) {
            case BUSY -> { }
            case OPEN -> {
                ChestMenu menu = access.menu(player);
                if (!move(client, player, menu)) {
                    chests.put(current, ChestJob.contents(menu));
                    leave();
                }
            }
            case FAILED -> {
                // Can't be counted on.
                PathwalkerClient.LOGGER.info("Can't use the chest at {}", current);
                chests.remove(current);
                leave();
            }
            case CLOSED -> {
                return false;
            }
        }
        return true;
    }

    private void leave() {
        access.close();
        visited.add(current);
        current = null;
    }

    private boolean isUseful(LocalPlayer player, BlockPos chest) {
        List<ItemStack> contents = chests.get(chest);
        return contents == null || switch (order) {
            case PUT -> slotToPut(player, contents) >= 0;
            case TAKE -> slotToTake(player, contents) >= 0;
            default -> false;
        };
    }

    private int slotToPut(LocalPlayer player, List<ItemStack> contents) {
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            if (movable.test(slot) && ChestJob.hasRoomFor(contents, player.getInventory().getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private int slotToTake(LocalPlayer player, List<ItemStack> contents) {
        Map<Item, Integer> carried = CraftingJob.carried(player);
        for (int slot = 0; slot < contents.size(); slot++) {
            ItemStack stack = contents.get(slot);
            if (CraftingJob.isPlain(stack) && carried.getOrDefault(stack.getItem(), 0) < wanted.getOrDefault(stack.getItem(), 0)
                    && (player.getInventory().getFreeSlot() >= 0 || player.getInventory().getSlotWithRemainingSpace(stack) >= 0)) {
                return slot;
            }
        }
        return -1;
    }

    /** Moves one stack. False when there is nothing left to do here. */
    private boolean move(Minecraft client, LocalPlayer player, ChestMenu menu) {
        List<ItemStack> contents = ChestJob.contents(menu);
        int slot = order == Order.PUT ? slotToPut(player, contents) : order == Order.TAKE ? slotToTake(player, contents) : -1;
        if (slot < 0) {
            return false;
        }
        ChestJob.sendOver(client, player, menu, order == Order.PUT ? ChestJob.slotOf(player, menu, slot).index : slot);
        return true;
    }
}
