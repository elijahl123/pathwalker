package pathwalker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Puts what is needed for a click in the player's hand. */
final class Hands {
    private static final int STORAGE_SLOTS = 36;

    private Hands() { }

    /** The slot with this item, by preference one without a name, enchantments or wear, or -1. */
    static int find(LocalPlayer player, Item item) {
        int found = -1;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(item)) {
                if (CraftingJob.isPlain(stack)) {
                    return slot;
                }
                found = found < 0 ? slot : found;
            }
        }
        return found;
    }

    /** How many of these the player carries, whatever is special about them. */
    static int count(LocalPlayer player, Item item) {
        int count = 0;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            count += stack.is(item) ? stack.getCount() : 0;
        }
        return count;
    }

    /** Takes an item in hand. In creative mode it comes from nowhere. False when the player has none. */
    static boolean hold(Minecraft client, LocalPlayer player, Item item) {
        if (player.getMainHandItem().is(item)) {
            return true;
        }
        int slot = find(player, item);
        Inventory inventory = player.getInventory();
        if (slot < 0 && player.getAbilities().instabuild) {
            int free = inventory.getFreeSlot();
            slot = Inventory.isHotbarSlot(free) ? free : inventory.getSelectedSlot();
            ItemStack stack = new ItemStack(item);
            inventory.setItem(slot, stack);
            // The hotbar begins at 36 in the inventory menu.
            client.gameMode.handleCreativeModeItemAdd(stack, 36 + slot);
        }
        if (slot < 0) {
            return false;
        }
        Tools.hold(client, slot);
        return player.getMainHandItem().is(item);
    }

    /** Makes sure that a click doesn't place a block or use something up that happens to be in hand. */
    static void free(LocalPlayer player) {
        Inventory inventory = player.getInventory();
        if (player.getMainHandItem().isEmpty()) {
            return;
        }
        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            if (inventory.getItem(slot).isEmpty()) {
                inventory.setSelectedSlot(slot);
                return;
            }
        }
        for (int slot = 0; slot < Inventory.getSelectionSize() && player.getMainHandItem().getItem() instanceof BlockItem; slot++) {
            if (!(inventory.getItem(slot).getItem() instanceof BlockItem)) {
                inventory.setSelectedSlot(slot);
            }
        }
    }
}
