package pathwalker;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import pathwalker.Chests.Chest;

/**
 * Puts everything that is not in the hotbar into the chests around a waypoint: first with the same items where there
 * are some, then wherever there is room. Shulker boxes are emptied first, if there is room for what is in them.
 */
final class PutAwayJob extends ChestJob {
    private static final int STORAGE_SLOTS = 36;

    private final Set<Chest> used = new HashSet<>();
    private final Config config;
    private final Pack pack;
    private ItemStack using = ItemStack.EMPTY;
    /** Boxes that go into the chests with everything in them. */
    private final List<ItemStack> whole = new ArrayList<>();
    private int unloaded;
    private int emptied;
    private int moved;

    PutAwayJob(Walker walker, Config config, String name, Waypoints.Waypoint area) {
        super(walker, name, area);
        this.config = config;
        this.pack = new Pack(walker);
    }

    // Shulker boxes

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (!pack.isBusy()) {
            super.work(client, player);
            return;
        }
        walker.stay(client, player);
        Pack.Result result = pack.work(client, player);
        if (result == Pack.Result.BUSY || pack.wasHurried()) {
            return;
        }
        if (result == Pack.Result.CLOSED) {
            walker.handOver(client, "Stopped because the shulker box was closed.");
        } else if (result == Pack.Result.FAILED || unloaded == 0) {
            whole.add(using);
        } else if (Boxes.isEmpty(pack.back())) {
            emptied++;
        }
    }

    @Override
    public void failed(String reason) {
        if (pack.isBusy()) {
            pack.failed();
        } else {
            super.failed(reason);
        }
    }

    @Override
    public boolean isUsing(Screen screen) {
        return super.isUsing(screen) || pack.isUsing(screen);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return pack.isBusy() ? pack.pause() : super.pause(client, player);
    }

    @Override
    public void close() {
        pack.close();
        super.close();
    }

    /** Whether it is a box to empty before it is put away: one without a name, since a name says that it belongs together. */
    private boolean isToEmpty(LocalPlayer player, ItemStack stack) {
        return Boxes.isBox(stack) && Boxes.areUsed(player, config) && !Boxes.isNamed(stack) && !Boxes.contents(stack).isEmpty() && !Boxes.isEmpty(stack)
                && whole.stream().noneMatch(box -> ItemStack.isSameItemSameComponents(box, stack));
    }

    /** Begins to empty a box. False when there is none to empty, or no room for what is in it. */
    private boolean empty(LocalPlayer player, List<Chest> usable) {
        int free = (int) usable.stream().map(known::get).filter(Objects::nonNull).flatMap(List::stream).filter(ItemStack::isEmpty).count();
        for (int slot = Inventory.getSelectionSize(); slot < STORAGE_SLOTS; slot++) {
            ItemStack box = player.getInventory().getItem(slot);
            if (!isToEmpty(player, box)) {
                continue;
            }
            if (Boxes.contents(box).stream().filter(stack -> !stack.isEmpty()).count() > free) {
                whole.add(box.copy());
                continue;
            }
            using = box.copy();
            unloaded = 0;
            leave();
            pack.begin(player, slot, this::unload);
            return true;
        }
        return false;
    }

    /** Moves one stack from the box to an empty slot, not into the hotbar. */
    private boolean unload(LocalPlayer player, AbstractContainerMenu menu) {
        Minecraft client = Minecraft.getInstance();
        for (int slot = Inventory.getSelectionSize(); slot < STORAGE_SLOTS; slot++) {
            if (slot == pack.home() || !player.getInventory().getItem(slot).isEmpty()) {
                continue;
            }
            int from = IntStream.range(0, size(menu)).filter(i -> menu.getSlot(i).hasItem()).findFirst().orElse(-1);
            if (from < 0) {
                return false;
            }
            pickUp(client, player, menu, from);
            pickUp(client, player, menu, slotOf(player, menu, slot).index);
            unloaded++;
            return true;
        }
        return false;
    }

    // Chests

    /** Whether there is anything to put away. */
    static boolean hasWork(LocalPlayer player) {
        return !carried(player).isEmpty();
    }

    private static List<ItemStack> carried(LocalPlayer player) {
        return player.getInventory().getNonEquipmentItems().subList(Inventory.getSelectionSize(), STORAGE_SLOTS)
                .stream().filter(stack -> !stack.isEmpty()).toList();
    }

    @Override
    public String title() {
        return "putting things away at " + name;
    }

    @Override
    void choose(Minecraft client, LocalPlayer player) {
        List<ItemStack> carried = carried(player);
        if (carried.isEmpty()) {
            walker.done(client, "Put away " + count() + "." + (emptied == 0 ? "" : emptied == 1 ? " I emptied a shulker box for that."
                    : " I emptied " + emptied + " shulker boxes for that."));
            return;
        }
        List<Chest> usable = without(chests, closed);
        List<ItemStack> ready = carried.stream().filter(stack -> !isToEmpty(player, stack)).toList();
        current = nearest(player, without(usable, known.keySet()));
        if (current == null) {
            current = nearest(player, usable.stream().filter(chest -> ready.stream().anyMatch(
                    stack -> belongs(chest, known.get(chest), stack))).toList());
        }
        if (current == null) {
            current = nearest(player, usable.stream().filter(chest -> ready.stream().anyMatch(
                    stack -> takes(chest, stack) && hasRoomFor(known.get(chest), stack))).toList());
        }
        if (current == null && ready.size() < carried.size()) {
            // There may be none to empty after all, and then they go away as they are.
            empty(player, usable);
            return;
        }
        if (current == null) {
            walker.stop(client, usable.isEmpty() ? "I can't get to or open any of the chests around " + name + "."
                    : "The chests are full. Put away " + count() + ", " + carried.stream().mapToInt(ItemStack::getCount).sum()
                    + " didn't fit." + closedNote());
        }
    }

    @Override
    void tend(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        List<ItemStack> contents = contents(menu);
        boolean seenAll = without(without(chests, closed), known.keySet()).stream().allMatch(current::equals);
        for (int slot = Inventory.getSelectionSize(); slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.isEmpty() || isToEmpty(player, stack) || !(belongs(current, contents, stack)
                    || seenAll && takes(current, stack) && hasRoomFor(contents, stack) && !belongsElsewhere(stack))) {
                continue;
            }
            int before = stack.getCount();
            sendOver(client, player, menu, slotOf(player, menu, slot).index);
            int put = before - player.getInventory().getItem(slot).getCount();
            if (put <= 0) {
                // It doesn't take this, whatever it looks like.
                closed.add(current);
                current = null;
                return;
            }
            moved += put;
            used.add(current);
            Status.progress(client, "Put away " + count());
            return;
        }
        known.put(current, contents);
        current = null;
    }

    /** Whether there are such items in a chest already, and room for more. */
    private static boolean belongs(Chest chest, List<ItemStack> contents, ItemStack stack) {
        return takes(chest, stack) && contents.stream().anyMatch(there -> there.is(stack.getItem())) && hasRoomFor(contents, stack);
    }

    private boolean belongsElsewhere(ItemStack stack) {
        return known.entrySet().stream().anyMatch(e -> !e.getKey().equals(current) && !closed.contains(e.getKey())
                && belongs(e.getKey(), e.getValue(), stack));
    }

    private String count() {
        return moved + (moved == 1 ? " item" : " items") + " in " + Chests.count(Minecraft.getInstance().level, used);
    }
}
