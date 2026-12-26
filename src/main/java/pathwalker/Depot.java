package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import pathwalker.Chests.Chest;

/**
 * The chests at a building site: its own, for materials that don't fit in the inventory, and those that the player has
 * around the waypoint. Materials are taken from both, and what is left over can go back to where it came from. Everything
 * else is only put into its own and into those of a storage area that the player named.
 */
final class Depot {
    static final int SLOTS = 27;
    private static final int STORAGE_SLOTS = 36;

    private enum Order { NONE, LOOK, PUT, TAKE }

    private final Chests access;
    /** All chests with what was in them when they were closed, or null where that isn't known yet. */
    private final Map<Chest, List<ItemStack>> chests = new LinkedHashMap<>();
    private final Set<Chest> own = new LinkedHashSet<>();
    /** Those of the player that materials may be put into. */
    private final Set<Chest> storage = new HashSet<>();
    /** What was taken out of each of them. */
    private final Map<Chest, Set<Item>> taken = new HashMap<>();
    /** Those that this order is done with. */
    private final Set<Chest> visited = new HashSet<>();
    private Order order = Order.NONE;
    private IntPredicate movable;
    private Map<Item, Integer> wanted = Map.of();
    private BooleanSupplier enough;
    private Chest current;
    private int closed;
    /** Those that it only knows from memory. */
    private final Set<Chest> remembered = new HashSet<>();
    private boolean surprised;

    Depot(Walker walker) {
        this.access = new Chests(walker);
    }

    /** Adds one of its own. */
    void add(Chest chest, boolean empty) {
        List<ItemStack> contents = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            contents.add(ItemStack.EMPTY);
        }
        chests.put(chest, empty ? contents : null);
        own.add(chest);
    }

    /** Adds those of the player that aren't known yet. */
    void addFound(List<Chest> found) {
        for (Chest chest : found) {
            if (!chests.containsKey(chest)) {
                List<ItemStack> contents = PathwalkerClient.stock.contents(chest);
                chests.put(chest, contents);
                if (contents != null) {
                    remembered.add(chest);
                }
            }
        }
    }

    /**
     * Whether something was gone that should have been in a chest. What is remembered about the others isn't trusted any
     * more then, so that they have to be looked into. Only true once.
     */
    boolean isSurprised() {
        boolean was = surprised;
        surprised = false;
        return was;
    }

    private void distrust() {
        surprised = true;
        remembered.forEach(chest -> chests.put(chest, null));
        remembered.clear();
    }

    /** Compares a chest that has just been opened with what is remembered about it. */
    private void verify(List<ItemStack> contents) {
        if (remembered.remove(current)) {
            Map<Item, Integer> before = count(chests.get(current).stream()), now = count(contents.stream());
            if (before.entrySet().stream().anyMatch(e -> now.getOrDefault(e.getKey(), 0) < e.getValue())) {
                PathwalkerClient.LOGGER.info("The chest at {} has less in it than before: {}, now {}", current, before, now);
                distrust();
            }
        }
    }

    /** Adds those of the player where materials may be kept as well. */
    void addStorage(List<Chest> found) {
        addFound(found);
        storage.addAll(found);
    }

    /** Whether there are any besides its own. */
    boolean hasFound() {
        return chests.size() > own.size();
    }

    boolean hasStorage() {
        return !storage.isEmpty();
    }

    /** Where its own ones are. */
    List<BlockPos> chests() {
        return own.stream().map(chest -> chest.halves().get(0)).toList();
    }

    /** How many there are that it hasn't looked into. */
    int unknown() {
        return (int) chests.values().stream().filter(Objects::isNull).count();
    }

    /** How many could not be reached or opened. */
    int closed() {
        return closed;
    }

    boolean isBusy() {
        return order != Order.NONE;
    }

    int count(Item item) {
        return contents().getOrDefault(item, 0);
    }

    /** What is known to be in all of them. */
    Map<Item, Integer> contents() {
        return count(chests.values().stream().filter(Objects::nonNull).flatMap(List::stream));
    }

    private static Map<Item, Integer> count(Stream<ItemStack> stacks) {
        Map<Item, Integer> items = new LinkedHashMap<>();
        stacks.filter(CraftingJob::isPlain)
                .forEach(stack -> items.merge(stack.getItem(), stack.getCount(), Integer::sum));
        return items;
    }

    int freeSlots() {
        return (int) Stream.concat(own.stream(), storage.stream()).distinct().map(chests::get).filter(Objects::nonNull).flatMap(List::stream).filter(ItemStack::isEmpty).count();
    }

    /** Whether nothing is left in its own ones. */
    boolean isEmpty() {
        return own.stream().map(chests::get).allMatch(c -> c != null && c.stream().allMatch(ItemStack::isEmpty));
    }

    /**
     * Goes to see what is in the chests that aren't known yet, its own first.
     *
     * @param enough whether there is no need to look into any more of the others
     */
    void look(BooleanSupplier enough) {
        this.enough = enough;
        begin(Order.LOOK);
    }

    /** Whether there is a place for anything out of these slots. */
    boolean canPut(LocalPlayer player, IntPredicate slots) {
        movable = slots;
        return chests.entrySet().stream().anyMatch(e -> slotToPut(player, e.getKey(), e.getValue()) >= 0);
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

    /** Closes what is open for a while. What was to be done there stays the same. */
    boolean pause() {
        return access.pause();
    }

    /** Takes note of what the player has moved by hand, as far as that has been seen. */
    void resume() {
        chests.replaceAll((chest, contents) -> {
            List<ItemStack> now = contents == null ? null : PathwalkerClient.stock.contents(chest);
            return now == null ? contents : now;
        });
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
            boolean others = order != Order.LOOK || !enough.getAsBoolean();
            current = chests.keySet().stream().filter(c -> (others || own.contains(c)) && !visited.contains(c) && isUseful(player, c))
                    .min(Comparator.comparing((Chest c) -> !own.contains(c)).thenComparingDouble(c -> c.distanceTo(player))).orElse(null);
            if (current == null) {
                close();
                return true;
            }
        }
        switch (access.visit(client, player, current)) {
            case BUSY -> { }
            case OPEN -> {
                ChestMenu menu = access.menu(player);
                verify(ChestJob.contents(menu));
                if (!move(client, player, menu)) {
                    chests.put(current, ChestJob.contents(menu));
                    leave();
                }
            }
            case FAILED -> {
                // Can't be counted on.
                PathwalkerClient.LOGGER.info("Can't use the chest at {}", current);
                chests.remove(current);
                own.remove(current);
                storage.remove(current);
                boolean gone = !current.isThere(client.level);
                if (remembered.remove(current) && gone) {
                    distrust();
                } else {
                    closed++;
                }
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

    private boolean isUseful(LocalPlayer player, Chest chest) {
        List<ItemStack> contents = chests.get(chest);
        if (contents == null) {
            return order == Order.LOOK || order == Order.PUT && slotToPut(player, chest, null) >= 0;
        }
        return switch (order) {
            case PUT -> slotToPut(player, chest, contents) >= 0;
            case TAKE -> slotToTake(player, contents) >= 0;
            default -> false;
        };
    }

    /** @param contents null when nobody has looked yet, which is only worth it for one that anything can go into */
    private int slotToPut(LocalPlayer player, Chest chest, List<ItemStack> contents) {
        boolean open = own.contains(chest) || storage.contains(chest);
        if (contents == null && !open) {
            return -1;
        }
        Set<Item> back = taken.getOrDefault(chest, Set.of());
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (movable.test(slot) && (open || back.contains(stack.getItem())) && (contents == null || ChestJob.hasRoomFor(contents, stack))) {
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
        int slot = order == Order.PUT ? slotToPut(player, current, contents) : order == Order.TAKE ? slotToTake(player, contents) : -1;
        if (slot < 0) {
            return false;
        }
        if (order == Order.TAKE) {
            taken.computeIfAbsent(current, c -> new HashSet<>()).add(contents.get(slot).getItem());
        }
        ChestJob.sendOver(client, player, menu, order == Order.PUT ? ChestJob.slotOf(player, menu, slot).index : slot);
        return true;
    }
}
