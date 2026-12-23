package pathwalker;

import java.util.List;
import java.util.function.Predicate;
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

    private static boolean isUsable(ItemStack stack, List<Predicate<BlockState>> allowed, Predicate<Item> keep) {
        return stack.getItem() instanceof BlockItem item && !stack.has(DataComponents.CUSTOM_NAME) && !keep.test(item)
                && allowed.stream().anyMatch(rule -> rule.test(item.getBlock().defaultBlockState())) && isSolid(item.getBlock());
    }

    private static List<Predicate<BlockState>> allowed(Config config) {
        return config.placeableBlocks.stream().map(BlockMatcher::matcher).toList();
    }

    /** @param keep items that are needed for something else */
    static int count(LocalPlayer player, Config config, Predicate<Item> keep) {
        if (!config.placing || !player.mayBuild()) {
            return 0;
        }
        List<Predicate<BlockState>> allowed = allowed(config);
        int count = 0;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (isUsable(stack, allowed, keep)) {
                count += player.getAbilities().instabuild ? 1000 : stack.getCount();
            }
        }
        return count;
    }

    /** The slot to place from, or -1. One that is in hand comes first, then the smallest stack to free its slot. */
    static int slot(LocalPlayer player, Config config, Predicate<Item> keep) {
        List<Predicate<BlockState>> allowed = allowed(config);
        Inventory inventory = player.getInventory();
        if (isUsable(inventory.getSelectedItem(), allowed, keep)) {
            return inventory.getSelectedSlot();
        }
        int best = -1;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (isUsable(stack, allowed, keep) && (best < 0 || stack.getCount() < inventory.getItem(best).getCount())) {
                best = slot;
            }
        }
        return best;
    }
}
