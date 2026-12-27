package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import pathwalker.Chests.Chest;
import pathwalker.core.ChestPlan;

/**
 * Sorts what is in the chests around a waypoint, so that the same items are together. It looks into all of them,
 * decides what belongs where, and carries things over in the empty slots of the inventory.
 */
final class SortJob extends ChestJob {
    private static final int STORAGE_SLOTS = 36;
    private static final int NONE = -1;
    /** The order of the game's own list of items, in which similar ones are close together. */
    private static final Comparator<Kind> ORDER = Comparator
            .comparingInt((Kind kind) -> BuiltInRegistries.ITEM.getId(kind.place))
            .thenComparingInt(kind -> BuiltInRegistries.ITEM.getId(kind.stack.getItem()))
            .thenComparing(kind -> kind.stack.getComponentsPatch().toString())
            .thenComparingInt(Kind::hashCode);

    /** How many slots every kind gets in every chest. Null until all chests have been looked into. */
    private Map<Chest, Map<Kind, Integer>> plan;
    /** How many of each kind the player is carrying from one chest to another. */
    private final Map<Kind, Integer> cargo = new HashMap<>();
    private boolean changed;
    private int visits;

    SortJob(Walker walker, String name, Waypoints.Waypoint area) {
        super(walker, name, area);
    }

    @Override
    boolean isUsable(List<ItemStack> contents) {
        // Those with stacks to put together need a visit before the plan is made.
        return count(contents).entrySet().stream().allMatch(e -> Math.ceilDiv(e.getValue(), e.getKey().most())
                == contents.stream().filter(stack -> !stack.isEmpty() && new Kind(stack).equals(e.getKey())).count());
    }

    @Override
    void choose(Minecraft client, LocalPlayer player) {
        List<Chest> usable = without(chests, closed);
        if (plan == null) {
            current = nearest(player, without(usable, known.keySet()));
            if (current != null) {
                return;
            }
            if (usable.isEmpty()) {
                walker.stop(client, "I can't get to or open any of the chests around " + name + ".");
                return;
            }
            plan(usable);
        }
        // Even when only one stack can be carried at a time, this is plenty.
        if (++visits > 50 + 3 * chests.stream().mapToInt(Chest::size).sum()) {
            walker.stop(client, "Stopped: what is in the chests keeps changing.");
            return;
        }
        cargo.keySet().removeIf(kind -> cargoSlot(player, kind) == NONE);
        usable = usable.stream().filter(plan::containsKey).toList();
        int free = freeSlots(player);
        int most = 0;
        for (Chest chest : usable) {
            List<ItemStack> contents = known.get(chest);
            int value = (int) cargo.keySet().stream().filter(kind -> wants(chest, contents, kind)).count()
                    + Math.min(free, surplus(chest, contents).size());
            if (value > most || value > 0 && value == most && chest.distanceTo(player) < current.distanceTo(player)) {
                current = chest;
                most = value;
            }
        }
        if (current != null) {
            return;
        }
        if (!cargo.isEmpty()) {
            makeRoom(client, player, usable);
            return;
        }
        if (usable.stream().anyMatch(chest -> !surplus(chest, known.get(chest)).isEmpty())) {
            walker.stop(client, "I need at least one empty slot in your inventory to carry things from chest to chest.");
            return;
        }
        current = nearest(player, usable.stream().filter(chest -> nextSwap(known.get(chest)) != null).toList());
        if (current == null) {
            walker.done(client, (changed ? "Sorted " : "Everything is in order already in ")
                    + Chests.count(client.level, usable) + " around " + name + "." + closedNote());
        }
    }

    /** Something was added to the chests in the meantime, so what is left goes wherever there is room. */
    private void makeRoom(Minecraft client, LocalPlayer player, List<Chest> usable) {
        Kind kind = cargo.keySet().iterator().next();
        current = nearest(player, usable.stream().filter(chest -> takes(chest, kind.stack) && known.get(chest).stream().anyMatch(ItemStack::isEmpty)).toList());
        if (current == null) {
            walker.stop(client, "There is no room left in the chests.");
        } else {
            plan.get(current).merge(kind, 1, Integer::sum);
        }
    }

    private void plan(List<Chest> usable) {
        List<Chest> inOrder = usable.stream().sorted(Comparator
                .comparingInt((Chest chest) -> chest.halves().get(0).getX() >> 2)
                .thenComparingInt(chest -> chest.halves().get(0).getZ() >> 2)
                .thenComparingInt(chest -> -chest.halves().get(0).getY())
                .thenComparing(chest -> chest.halves().get(0))).toList();
        Map<Kind, Integer> total = new TreeMap<>(ORDER);
        inOrder.forEach(chest -> count(known.get(chest)).forEach((kind, count) -> total.merge(kind, count, Integer::sum)));
        cargo.forEach((kind, count) -> total.merge(kind, count, Integer::sum));
        List<List<ChestPlan.Need<Kind>>> groups = new ArrayList<>(), boxes = new ArrayList<>();
        // A shulker box that was put down doesn't take others, so where there is one, those have to find a place first.
        boolean picky = usable.stream().anyMatch(chest -> chest.isBox(Minecraft.getInstance().level));
        Kind last = null;
        for (var entry : total.entrySet()) {
            Kind kind = entry.getKey();
            var where = picky && !kind.stack.getItem().canFitInsideContainerItems() ? boxes : groups;
            if (where.isEmpty() || last == null || last.place != kind.place) {
                where.add(new ArrayList<>());
            }
            where.getLast().add(new ChestPlan.Need<>(kind, Math.ceilDiv(entry.getValue(), kind.most())));
            last = kind;
        }
        var slots = ChestPlan.divide(inOrder.stream().map(Chest::size).toList(), inOrder.stream().map(chest -> !chest.isBox(Minecraft.getInstance().level)).toList(),
                boxes, groups);
        plan = new HashMap<>();
        for (int i = 0; i < inOrder.size(); i++) {
            plan.put(inOrder.get(i), slots.get(i));
        }
    }

    private static Map<Kind, Integer> count(List<ItemStack> contents) {
        Map<Kind, Integer> count = new HashMap<>();
        contents.stream().filter(stack -> !stack.isEmpty()).forEach(stack -> count.merge(new Kind(stack), stack.getCount(), Integer::sum));
        return count;
    }

    /** Whether more of this kind belongs in a chest. */
    private boolean lacks(Chest chest, List<ItemStack> contents, Kind kind) {
        return count(contents).getOrDefault(kind, 0) < plan.get(chest).getOrDefault(kind, 0) * kind.most();
    }

    /** The same, when there is also a way to put it in. */
    private boolean wants(Chest chest, List<ItemStack> contents, Kind kind) {
        return lacks(chest, contents, kind) && (hasRoomFor(contents, kind.stack) || !surplus(chest, contents).isEmpty());
    }

    /** The slots with what belongs in another chest. */
    private List<Integer> surplus(Chest chest, List<ItemStack> contents) {
        Map<Kind, List<Integer>> slots = new HashMap<>();
        for (int i = 0; i < contents.size(); i++) {
            if (!contents.get(i).isEmpty()) {
                slots.computeIfAbsent(new Kind(contents.get(i)), kind -> new ArrayList<>()).add(i);
            }
        }
        List<Integer> surplus = new ArrayList<>();
        slots.forEach((kind, taken) -> {
            // What was added after the plan was made stays where it is.
            boolean isPlanned = plan.values().stream().anyMatch(chestPlan -> chestPlan.containsKey(kind));
            int rest = isPlanned ? taken.size() - plan.get(chest).getOrDefault(kind, 0) : 0;
            taken.stream().sorted(Comparator.comparingInt(i -> contents.get(i).getCount())).limit(Math.max(0, rest)).forEach(surplus::add);
        });
        return surplus;
    }

    @Override
    void tend(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        List<ItemStack> contents = contents(menu);
        if (!menu.getCarried().isEmpty()) {
            putDown(client, player, menu);
            return;
        }
        if (remembered.remove(current) && !ItemStack.listMatches(contents, known.get(current))) {
            // Not what it used to be, so look into all of them and plan again.
            known.keySet().removeAll(remembered);
            remembered.clear();
            plan = null;
        }
        if (merge(client, player, menu, contents)) {
            changed = true;
            return;
        }
        if (plan != null && (deliver(client, player, menu, contents) || take(client, player, menu, contents))) {
            changed = true;
            Status.progress(client, "Sorting the chests around " + name);
            return;
        }
        if (plan != null && isFinal(contents)) {
            int[] swap = nextSwap(contents);
            if (swap != null) {
                changed = true;
                pickUp(client, player, menu, swap[0]);
                pickUp(client, player, menu, swap[1]);
                if (!menu.getCarried().isEmpty()) {
                    pickUp(client, player, menu, swap[0]);
                }
                return;
            }
        }
        known.put(current, contents);
        current = null;
    }

    /** Something is still held by the mouse, so it goes to the first empty slot. */
    private void putDown(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        menu.slots.stream().filter(slot -> !slot.hasItem()).findFirst().ifPresentOrElse(
                slot -> pickUp(client, player, menu, slot.index),
                () -> walker.stop(client, "Stopped: there is no room to put things down."));
    }

    /** Puts two stacks together that are not full. */
    private static boolean merge(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, List<ItemStack> contents) {
        for (int i = 0; i < contents.size(); i++) {
            ItemStack stack = contents.get(i);
            if (stack.isEmpty() || stack.getCount() >= stack.getMaxStackSize()) {
                continue;
            }
            for (int j = i + 1; j < contents.size(); j++) {
                if (fits(contents.get(j), stack)) {
                    pickUp(client, player, menu, j);
                    pickUp(client, player, menu, i);
                    if (!menu.getCarried().isEmpty()) {
                        pickUp(client, player, menu, j);
                    }
                    return true;
                }
            }
        }
        return false;
    }

    /** Puts something in that belongs in this chest, in exchange for something else when it is full. */
    private boolean deliver(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, List<ItemStack> contents) {
        for (Kind kind : cargo.keySet()) {
            int slot = cargoSlot(player, kind);
            if (slot == NONE || !wants(current, contents, kind)) {
                continue;
            }
            int from = slotOf(player, menu, slot).index;
            int before = player.getInventory().getItem(slot).getCount();
            if (hasRoomFor(contents, kind.stack)) {
                sendOver(client, player, menu, from);
                ItemStack rest = player.getInventory().getItem(slot);
                unload(kind, before - rest.getCount());
                return rest.getCount() < before;
            }
            int to = surplus(current, contents).get(0);
            pickUp(client, player, menu, from);
            pickUp(client, player, menu, to);
            pickUp(client, player, menu, from);
            unload(kind, before);
            load(contents.get(to));
            return true;
        }
        return false;
    }

    /** Takes out something that belongs in another chest. */
    private boolean take(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, List<ItemStack> contents) {
        List<Integer> surplus = surplus(current, contents);
        int slot = freeSlot(player);
        if (surplus.isEmpty() || slot == NONE) {
            return false;
        }
        // Not with a shift-click, which would mix it with what the player already has.
        pickUp(client, player, menu, surplus.get(0));
        pickUp(client, player, menu, slotOf(player, menu, slot).index);
        load(contents.get(surplus.get(0)));
        return true;
    }

    private void load(ItemStack stack) {
        cargo.merge(new Kind(stack), stack.getCount(), Integer::sum);
    }

    private void unload(Kind kind, int count) {
        cargo.computeIfPresent(kind, (k, there) -> there > count ? there - count : null);
    }

    /** Whether nothing more will be brought to this chest. */
    private boolean isFinal(List<ItemStack> contents) {
        return plan.get(current).keySet().stream().filter(kind -> lacks(current, contents, kind))
                .noneMatch(kind -> cargo.containsKey(kind) || known.entrySet().stream()
                        .filter(e -> !e.getKey().equals(current) && plan.containsKey(e.getKey()) && !closed.contains(e.getKey()))
                        .anyMatch(e -> surplus(e.getKey(), e.getValue()).stream().anyMatch(i -> new Kind(e.getValue().get(i)).equals(kind))));
    }

    /** The next two slots to exchange so that a chest gets in order, or null when it is. */
    private static int[] nextSwap(List<ItemStack> contents) {
        Map<ItemStack, Kind> kinds = new IdentityHashMap<>();
        contents.stream().filter(stack -> !stack.isEmpty()).forEach(stack -> kinds.put(stack, new Kind(stack)));
        List<ItemStack> sorted = kinds.keySet().stream().sorted(Comparator.comparing((ItemStack stack) -> kinds.get(stack), ORDER)
                .thenComparing(ItemStack::getCount, Comparator.reverseOrder())).toList();
        for (int i = 0; i < sorted.size(); i++) {
            if (ItemStack.matches(contents.get(i), sorted.get(i))) {
                continue;
            }
            for (int j = i + 1; j < contents.size(); j++) {
                if (ItemStack.matches(contents.get(j), sorted.get(i))) {
                    return new int[] {j, i};
                }
            }
        }
        return null;
    }

    // Inventory

    /** A stack in the inventory that came from a chest, or {@link #NONE}. */
    private int cargoSlot(LocalPlayer player, Kind kind) {
        int most = cargo.getOrDefault(kind, 0);
        int best = NONE;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            // The player's own stacks of the same kind may be larger.
            if (!stack.isEmpty() && stack.getCount() <= most && ItemStack.isSameItemSameComponents(stack, kind.stack)
                    && (best == NONE || stack.getCount() > player.getInventory().getItem(best).getCount())) {
                best = slot;
            }
        }
        return best;
    }

    /** An empty slot, by preference not in the hotbar, or {@link #NONE}. */
    private static int freeSlot(LocalPlayer player) {
        for (int i = 0; i < STORAGE_SLOTS; i++) {
            int slot = (i + Inventory.getSelectionSize()) % STORAGE_SLOTS;
            if (player.getInventory().getItem(slot).isEmpty()) {
                return slot;
            }
        }
        return NONE;
    }

    private static int freeSlots(LocalPlayer player) {
        return (int) player.getInventory().getNonEquipmentItems().stream().filter(ItemStack::isEmpty).count();
    }

    /** Puts what is being carried into the open chest, so that the player isn't left with it. */
    private void putBack(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        for (Kind kind : List.copyOf(cargo.keySet())) {
            for (int slot = cargoSlot(player, kind); slot != NONE; slot = cargoSlot(player, kind)) {
                int before = player.getInventory().getItem(slot).getCount();
                sendOver(client, player, menu, slotOf(player, menu, slot).index);
                int put = before - player.getInventory().getItem(slot).getCount();
                if (put <= 0) {
                    break;
                }
                unload(kind, put);
            }
        }
    }

    @Override
    public String title() {
        return "sorting the chests at " + name;
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        AbstractContainerMenu menu = menu(player);
        if (menu != null) {
            if (!menu.getCarried().isEmpty()) {
                return false;
            }
            putBack(client, player, menu);
        }
        if (!super.pause(client, player)) {
            return false;
        }
        int left = cargo.values().stream().mapToInt(Integer::intValue).sum();
        if (left > 0) {
            Walker.say(client, "You are carrying " + left + (left == 1 ? " item" : " items") + " from the chests until I go on.");
        }
        return true;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        super.resume(client, player);
        plan = null;
        visits = 0;
        // The player may have put some of it somewhere else.
        cargo.replaceAll((kind, most) -> Math.min(most, player.getInventory().getNonEquipmentItems().stream()
                .filter(stack -> stack.getCount() <= most && ItemStack.isSameItemSameComponents(stack, kind.stack)).mapToInt(ItemStack::getCount).sum()));
        cargo.values().removeIf(count -> count == 0);
    }

    @Override
    public void close() {
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        AbstractContainerMenu menu = player == null ? null : menu(player);
        if (menu != null) {
            putBack(client, player, menu);
        }
        super.close();
        int left = cargo.values().stream().mapToInt(Integer::intValue).sum();
        if (left > 0) {
            Walker.say(client, "You are still carrying " + left + (left == 1 ? " item" : " items")
                    + " from the chests. /putaway " + name + " puts away everything but your hotbar.", ChatFormatting.YELLOW);
        }
    }
}
