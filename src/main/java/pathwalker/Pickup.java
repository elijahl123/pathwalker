package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

/** Picks up the items lying around places where something was dropped. */
final class Pickup {
    /** Dropped items can be picked up after half a second. */
    static final int DROP_TICKS = 14;
    static final int RADIUS = 6;
    private static final int MAX_TRIPS = 2;

    private final Walker walker;
    private final int radius;
    private final int below;
    private final List<BlockPos> places = new ArrayList<>();
    private final Map<Integer, Integer> trips = new HashMap<>();
    private ItemEntity current;

    Pickup(Walker walker) {
        this(walker, RADIUS, 0);
    }

    /**
     * @param radius how far from the places to look
     * @param below  how much further to look below them, for what falls from high up
     */
    Pickup(Walker walker, int radius, int below) {
        this.below = below;
        this.walker = walker;
        this.radius = radius;
    }

    void add(BlockPos place) {
        places.add(place);
    }

    BlockPos last() {
        return places.get(places.size() - 1);
    }

    boolean isEmpty() {
        return places.isEmpty();
    }

    void clear() {
        places.clear();
    }

    /** Sets off to the nearest dropped item. False when there is none left to pick up. */
    boolean travel(Minecraft client, LocalPlayer player) {
        current = drops(player, true).stream().filter(item -> trips.getOrDefault(item.getId(), 0) < MAX_TRIPS)
                .min(Comparator.comparingDouble(item -> item.distanceToSqr(player))).orElse(null);
        if (current == null) {
            return false;
        }
        int tries = trips.merge(current.getId(), 1, Integer::sum);
        walker.travel(client, new Target.Drop(current, tries > 1));
        return true;
    }

    /** The last trip did not get there. */
    void failed() {
        trips.put(current.getId(), MAX_TRIPS);
    }

    /** Whether there are items that do not fit in the inventory. */
    boolean isFull(LocalPlayer player) {
        return !drops(player, false).isEmpty();
    }

    /** How many of these items are lying there that fit in the inventory. */
    int count(LocalPlayer player, Set<Item> items) {
        return drops(player, true).stream().map(ItemEntity::getItem).filter(stack -> items.contains(stack.getItem()))
                .mapToInt(ItemStack::getCount).sum();
    }

    private Set<ItemEntity> drops(LocalPlayer player, boolean fitting) {
        Inventory inventory = player.getInventory();
        Set<ItemEntity> items = new HashSet<>();
        for (BlockPos p : places) {
            items.addAll(player.level().getEntitiesOfClass(ItemEntity.class, new AABB(p).inflate(radius).expandTowards(0, -below, 0),
                    item -> item.isAlive() && fitting == (inventory.getFreeSlot() >= 0
                            || inventory.getSlotWithRemainingSpace(item.getItem()) >= 0)));
        }
        return items;
    }
}
