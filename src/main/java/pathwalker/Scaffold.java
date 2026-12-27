package pathwalker;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.state.BlockState;

/** Finds the blocks in the inventory that may be placed to walk on. */
final class Scaffold {
    private static final int STORAGE_SLOTS = 36;

    private Scaffold() { }

    /** Whether the player can stand on it anywhere it is placed, and nothing opens when it is clicked. */
    static boolean isSolid(Block block) {
        BlockState state = block.defaultBlockState();
        return state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) && !(block instanceof Fallable)
                && !state.hasBlockEntity() && !WorldView.isDanger(state);
    }

    private static boolean isUsable(ItemStack stack, List<Predicate<BlockState>> allowed) {
        return stack.getItem() instanceof BlockItem item && !stack.has(DataComponents.CUSTOM_NAME)
                && allowed.stream().anyMatch(rule -> rule.test(item.getBlock().defaultBlockState())) && isSolid(item.getBlock());
    }

    private static List<Predicate<BlockState>> allowed(Config config) {
        return config.placeableBlocks.stream().map(BlockMatcher::matcher).toList();
    }

    /** How many of each item there are to place, apart from those that are needed for something else. */
    private static Map<Item, Integer> spare(LocalPlayer player, Config config, ToIntFunction<Item> reserved) {
        List<Predicate<BlockState>> allowed = allowed(config);
        Map<Item, Integer> items = new HashMap<>();
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (isUsable(stack, allowed)) {
                items.merge(stack.getItem(), player.getAbilities().instabuild ? 1000 : stack.getCount(), Integer::sum);
            }
        }
        items.replaceAll((item, count) -> count - Math.min(count, reserved.applyAsInt(item)));
        items.values().removeIf(count -> count <= 0);
        return items;
    }

    /** @param reserved how many of an item are needed for something else */
    static int count(LocalPlayer player, Config config, ToIntFunction<Item> reserved) {
        if (!config.placing || !player.mayBuild()) {
            return 0;
        }
        return spare(player, config, reserved).values().stream().mapToInt(Integer::intValue).sum();
    }

    /** What there is to place, apart from what is needed for something else. */
    static List<Item> items(LocalPlayer player, Config config, ToIntFunction<Item> reserved) {
        return !config.placing || !player.mayBuild() ? List.of() : List.copyOf(spare(player, config, reserved).keySet());
    }

    /** The slot to place from, or -1. One that is in hand comes first, then the smallest stack to free its slot. */
    static int slot(LocalPlayer player, Config config, ToIntFunction<Item> reserved) {
        List<Predicate<BlockState>> allowed = allowed(config);
        Set<Item> spare = spare(player, config, reserved).keySet();
        Inventory inventory = player.getInventory();
        if (isUsable(inventory.getSelectedItem(), allowed) && spare.contains(inventory.getSelectedItem().getItem())) {
            return inventory.getSelectedSlot();
        }
        int best = -1;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (isUsable(stack, allowed) && spare.contains(stack.getItem()) && (best < 0 || stack.getCount() < inventory.getItem(best).getCount())) {
                best = slot;
            }
        }
        return best;
    }
}
