package pathwalker;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import pathwalker.Chests.Chest;

/**
 * Puts everything that is not in the hotbar into the chests around a waypoint: first with the same items where there
 * are some, then wherever there is room.
 */
final class PutAwayJob extends ChestJob {
    private static final int STORAGE_SLOTS = 36;

    /** What was in the chests when they were closed. */
    private final Map<Chest, List<ItemStack>> known = new HashMap<>();
    private final Set<Chest> used = new HashSet<>();
    private int moved;

    PutAwayJob(Walker walker, String name, Waypoints.Waypoint area) {
        super(walker, name, area);
    }

    /** Whether there is anything to put away. */
    static boolean hasWork(LocalPlayer player) {
        return !carried(player).isEmpty();
    }

    private static List<ItemStack> carried(LocalPlayer player) {
        return player.getInventory().getNonEquipmentItems().subList(Inventory.getSelectionSize(), STORAGE_SLOTS)
                .stream().filter(stack -> !stack.isEmpty()).toList();
    }

    @Override
    void choose(Minecraft client, LocalPlayer player) {
        List<ItemStack> carried = carried(player);
        if (carried.isEmpty()) {
            walker.done(client, "Put away " + count() + ".");
            return;
        }
        List<Chest> usable = without(chests, closed);
        current = nearest(player, without(usable, known.keySet()));
        if (current == null) {
            current = nearest(player, usable.stream().filter(chest -> carried.stream().anyMatch(
                    stack -> belongs(known.get(chest), stack))).toList());
        }
        if (current == null) {
            current = nearest(player, usable.stream().filter(chest -> carried.stream().anyMatch(
                    stack -> hasRoomFor(known.get(chest), stack))).toList());
        }
        if (current == null) {
            walker.stop(client, usable.isEmpty() ? "I can't get to or open any of the chests around " + name + "."
                    : "The chests are full. Put away " + count() + ", " + carried.stream().mapToInt(ItemStack::getCount).sum()
                    + " didn't fit." + closedNote());
        }
    }

    @Override
    void tend(Minecraft client, LocalPlayer player, ChestMenu menu) {
        List<ItemStack> contents = contents(menu);
        boolean seenAll = without(without(chests, closed), known.keySet()).stream().allMatch(current::equals);
        for (int slot = Inventory.getSelectionSize(); slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.isEmpty() || !(belongs(contents, stack) || seenAll && hasRoomFor(contents, stack) && !belongsElsewhere(stack))) {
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
            client.gui.hud.setOverlayMessage(Component.literal("Put away " + count()), false);
            return;
        }
        known.put(current, contents);
        current = null;
    }

    /** Whether there are such items in a chest already, and room for more. */
    private static boolean belongs(List<ItemStack> contents, ItemStack stack) {
        return contents.stream().anyMatch(there -> there.is(stack.getItem())) && hasRoomFor(contents, stack);
    }

    private boolean belongsElsewhere(ItemStack stack) {
        return known.entrySet().stream().anyMatch(e -> !e.getKey().equals(current) && !closed.contains(e.getKey())
                && belongs(e.getValue(), stack));
    }

    private String count() {
        return moved + (moved == 1 ? " item" : " items") + " in " + used.size() + (used.size() == 1 ? " chest" : " chests");
    }
}
