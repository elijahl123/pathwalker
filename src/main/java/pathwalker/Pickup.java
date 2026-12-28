package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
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
    /** How far up in water to look for items. */
    private static final int MAX_RISE = 32;

    private final Walker walker;
    private final int radius;
    private final int below;
    private final Predicate<Item> wanted;
    private final List<BlockPos> places = new ArrayList<>();
    private final Map<Integer, Integer> trips = new HashMap<>();
    private ItemEntity current;
    /** What is worth putting up blocks for to get to it. */
    private Set<Item> needed = Set.of();

    Pickup(Walker walker) {
        this(walker, RADIUS, 0, item -> true);
    }

    /**
     * @param radius how far from the places to look
     * @param below  how much further to look below them, for what falls from high up
     * @param wanted which items to pick up, and to say something about when there is no room for them
     */
    Pickup(Walker walker, int radius, int below, Predicate<Item> wanted) {
        this.wanted = wanted;
        this.below = below;
        this.walker = walker;
        this.radius = radius;
    }

    void add(BlockPos place) {
        places.add(place);
    }

    /** These are fetched even from where it takes blocks to climb on. */
    void need(Set<Item> items) {
        needed = Set.copyOf(items);
    }

    boolean isEmpty() {
        return places.isEmpty();
    }

    void clear() {
        places.clear();
    }

    /** Sets off to the nearest dropped item. False when there is none left to pick up. */
    boolean travel(Minecraft client, LocalPlayer player) {
        List<ItemEntity> open = open(player);
        if (open.isEmpty()) {
            return false;
        }
        current = open.get(0);
        walker.travel(client, new Target.Drop(current, isStubborn(current), needed.contains(current.getItem().getItem())));
        tried(current);
        return true;
    }

    /** The items that are still worth going to, the nearest first. */
    List<ItemEntity> open(LocalPlayer player) {
        return drops(player, true).stream().filter(item -> trips.getOrDefault(item.getId(), 0) < MAX_TRIPS)
                .sorted(Comparator.comparingDouble(item -> item.distanceToSqr(player))).toList();
    }

    /** Whether it was not picked up from next to it. */
    boolean isStubborn(ItemEntity item) {
        return trips.getOrDefault(item.getId(), 0) > 0;
    }

    /** Counts a trip to this item. */
    void tried(ItemEntity item) {
        trips.merge(item.getId(), 1, Integer::sum);
    }

    /** There is no way to these. */
    void giveUp(List<ItemEntity> items) {
        items.forEach(item -> trips.put(item.getId(), MAX_TRIPS));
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
        Set<ItemEntity> items = new HashSet<>();
        for (BlockPos p : places) {
            items.addAll(player.level().getEntitiesOfClass(ItemEntity.class, new AABB(p).inflate(radius).expandTowards(0, -below, 0).expandTowards(0, water(player, p), 0),
                    item -> item.isAlive() && wanted.test(item.getItem().getItem()) && fitting == fits(player, item)));
        }
        return items;
    }

    /** How much water there is above a place. Items rise in it, further than the radius while the player is up for air. */
    private static int water(LocalPlayer player, BlockPos place) {
        int height = 0;
        while (height < MAX_RISE && player.level().getFluidState(place.above(height + 1)).is(FluidTags.WATER)) {
            height++;
        }
        return height;
    }

    /** Whether there is room in the inventory for at least a part of this. */
    static boolean fits(LocalPlayer player, ItemEntity item) {
        Inventory inventory = player.getInventory();
        return inventory.getFreeSlot() >= 0 || inventory.getSlotWithRemainingSpace(item.getItem()) >= 0;
    }
}
