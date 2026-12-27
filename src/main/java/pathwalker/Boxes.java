package pathwalker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;

/** What can be known about shulker boxes that are items: carried by the player or lying in a chest. */
final class Boxes {
    static final int SLOTS = 27;
    private static final int STORAGE_SLOTS = 36;

    private Boxes() { }

    static boolean isBox(BlockState state) {
        return state.getBlock() instanceof ShulkerBoxBlock;
    }

    static boolean isBox(ItemStack stack) {
        return stack.getItem() instanceof BlockItem item && item.getBlock() instanceof ShulkerBoxBlock;
    }

    /** Whether it can be told what is inside: not when it still has to be filled by the world, or is locked. */
    private static boolean isReadable(ItemStack box) {
        return isBox(box) && box.getCount() == 1 && !box.has(DataComponents.CONTAINER_LOOT) && !box.has(DataComponents.LOCK);
    }

    /** Whether the player has given it a name, and so a purpose. */
    static boolean isNamed(ItemStack box) {
        return box.has(DataComponents.CUSTOM_NAME);
    }

    /** What is in each slot of a box. Nothing for anything else. */
    static List<ItemStack> contents(ItemStack box) {
        if (!isReadable(box)) {
            return List.of();
        }
        NonNullList<ItemStack> slots = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
        box.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).copyInto(slots);
        return slots;
    }

    static boolean isEmpty(ItemStack box) {
        return isReadable(box) && contents(box).stream().allMatch(ItemStack::isEmpty);
    }

    /** These stacks and what is in the boxes among them. */
    static Stream<ItemStack> withContents(ItemStack stack) {
        return isBox(stack) ? Stream.concat(Stream.of(stack), contents(stack).stream().filter(inside -> !inside.isEmpty())) : Stream.of(stack);
    }

    /** Whether the player may put boxes down and take them along again, and wants that. */
    static boolean areUsed(LocalPlayer player, Config config) {
        return config.shulkers && config.placing && config.breaking && player.mayBuild() && !player.getAbilities().instabuild;
    }

    /** The slots with the boxes that the player carries. */
    static List<Integer> slots(LocalPlayer player) {
        List<Integer> slots = new ArrayList<>();
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            if (isReadable(player.getInventory().getItem(slot))) {
                slots.add(slot);
            }
        }
        return slots;
    }

    /** The slot with a box just like this one, or -1. */
    static int find(LocalPlayer player, ItemStack box) {
        return slots(player).stream().filter(slot -> ItemStack.isSameItemSameComponents(player.getInventory().getItem(slot), box)).findFirst().orElse(-1);
    }

    /** Whether there is room in a box for at least a part of a stack. */
    static boolean hasRoomFor(ItemStack box, ItemStack stack) {
        return stack.getItem().canFitInsideContainerItems() && ChestJob.hasRoomFor(contents(box), stack);
    }

    /** What there is most of in a box, or the box itself when it is empty. */
    static Item mostly(ItemStack box) {
        Map<Item, Integer> count = new HashMap<>();
        contents(box).stream().filter(stack -> !stack.isEmpty()).forEach(stack -> count.merge(stack.getItem(), stack.getCount(), Integer::sum));
        return count.entrySet().stream().max(Map.Entry.<Item, Integer>comparingByValue().thenComparing(e -> BuiltInRegistries.ITEM.getId(e.getKey())))
                .map(Map.Entry::getKey).orElse(box.getItem());
    }

    /** What kinds of things are in a box. */
    static Set<Item> kinds(ItemStack box) {
        Set<Item> kinds = new HashSet<>();
        contents(box).stream().filter(stack -> !stack.isEmpty()).forEach(stack -> kinds.add(stack.getItem()));
        return kinds;
    }
}
