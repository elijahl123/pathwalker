package pathwalker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;

/** Picks and equips the fastest tool the player carries. */
final class Tools {
    private static final int STORAGE_SLOTS = 36;
    /** A tool this close to breaking is left alone. */
    private static final int SPARE_USES = 5;

    private Tools() { }

    /** Share of the block broken per tick, before its hardness is taken into account. */
    private static double speed(LocalPlayer player, ItemStack stack, BlockState state) {
        if (stack.has(DataComponents.PIERCING_WEAPON)
                || !stack.canDestroyBlock(state, player.level(), BlockPos.ZERO, player)
                || stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= SPARE_USES) {
            return 0;
        }
        double speed = stack.getDestroySpeed(state);
        if (speed > 1) {
            Holder<Enchantment> efficiency = player.level().registryAccess()
                    .lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.EFFICIENCY);
            int level = EnchantmentHelper.getItemEnchantmentLevel(efficiency, stack);
            speed += level > 0 ? level * level + 1 : 0;
        }
        boolean correct = !state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state);
        return speed / (correct ? 30 : 100);
    }

    private static int bestSlot(LocalPlayer player, BlockState state) {
        Inventory inventory = player.getInventory();
        int best = inventory.getSelectedSlot();
        double bestSpeed = speed(player, inventory.getItem(best), state);
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            double speed = speed(player, inventory.getItem(slot), state);
            if (speed > bestSpeed + 1e-6) {
                best = slot;
                bestSpeed = speed;
            }
        }
        return best;
    }

    static double breakTicks(LocalPlayer player, BlockState state, double hardness) {
        if (player.getAbilities().instabuild || hardness == 0) {
            return 1;
        }
        double speed = speed(player, player.getInventory().getItem(bestSlot(player, state)), state);
        return speed <= 0 ? Double.POSITIVE_INFINITY : Math.ceil(hardness / speed);
    }

    /** Puts the best tool in the player's hand, moving it into the hotbar when it is stored elsewhere. */
    static void equip(Minecraft client, BlockState state) {
        LocalPlayer player = client.player;
        Inventory inventory = player.getInventory();
        int slot = bestSlot(player, state);
        if (slot == inventory.getSelectedSlot()) {
            return;
        }
        if (Inventory.isHotbarSlot(slot)) {
            inventory.setSelectedSlot(slot);
            return;
        }
        if (player.containerMenu != player.inventoryMenu) {
            return;
        }
        int hotbar = inventory.getSelectedSlot();
        for (int i = 0; i < Inventory.getSelectionSize(); i++) {
            if (inventory.getItem(i).isEmpty()) {
                hotbar = i;
                break;
            }
        }
        // Slots 9 to 35 have the same numbers in the inventory menu as in the inventory itself.
        client.gameMode.handleContainerInput(player.inventoryMenu.containerId, slot, hotbar, ContainerInput.SWAP, player);
        inventory.setSelectedSlot(hotbar);
    }
}
