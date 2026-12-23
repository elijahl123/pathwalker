package pathwalker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;

/** Picks and equips the fastest tool the player carries. */
final class Tools {
    private static final int STORAGE_SLOTS = 36;
    /** A tool this close to breaking is left alone. */
    private static final int SPARE_USES = 5;

    /** What matters when choosing a tool besides its speed. */
    enum Want {
        NOTHING,
        /** That the block drops something. */
        DROPS,
        /** That the block drops what it does without Silk Touch. */
        COMMON_DROPS
    }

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
        return speed / (dropsFrom(stack, state) ? 30 : 100);
    }

    private static boolean dropsFrom(ItemStack stack, BlockState state) {
        return !state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state);
    }

    private static boolean hasSilkTouch(LocalPlayer player, ItemStack stack) {
        return EnchantmentHelper.getItemEnchantmentLevel(player.level().registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SILK_TOUCH), stack) > 0;
    }

    /** Whether the player carries something that makes this block drop its items. Always true in creative mode. */
    static boolean canHarvest(LocalPlayer player, BlockState state) {
        return canHarvest(player, state, false);
    }

    /** @param common whether it has to be without Silk Touch */
    static boolean canHarvest(LocalPlayer player, BlockState state, boolean common) {
        if (player.getAbilities().instabuild) {
            return true;
        }
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (dropsFrom(stack, state) && speed(player, stack, state) > 0 && !(common && hasSilkTouch(player, stack))) {
                return true;
            }
        }
        return false;
    }

    /** The slot with the fastest tool among those that give what is wanted, if there are any. */
    private static int bestSlot(LocalPlayer player, BlockState state, Want want) {
        Inventory inventory = player.getInventory();
        int best = inventory.getSelectedSlot();
        double bestSpeed = score(player, inventory.getItem(best), state, want);
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            double speed = score(player, inventory.getItem(slot), state, want);
            if (speed > bestSpeed + 1e-6) {
                best = slot;
                bestSpeed = speed;
            }
        }
        return best;
    }

    private static double score(LocalPlayer player, ItemStack stack, BlockState state, Want want) {
        double speed = speed(player, stack, state);
        boolean gives = dropsFrom(stack, state) && (want != Want.COMMON_DROPS || !hasSilkTouch(player, stack));
        return want != Want.NOTHING && gives ? speed * 1000 : speed;
    }

    static double breakTicks(LocalPlayer player, BlockState state, double hardness) {
        if (player.getAbilities().instabuild || hardness == 0) {
            return 1;
        }
        double speed = speed(player, player.getInventory().getItem(bestSlot(player, state, Want.NOTHING)), state);
        return speed <= 0 ? Double.POSITIVE_INFINITY : Math.ceil(hardness / speed);
    }

    /** How much more to count for breaking a block, from 1 with a new tool to 4 with one that is almost used up. */
    static double wear(LocalPlayer player, BlockState state) {
        ItemStack tool = player.getInventory().getItem(bestSlot(player, state, Want.NOTHING));
        if (player.getAbilities().instabuild || !tool.isDamageableItem() || tool.getDestroySpeed(state) <= 1) {
            return 1;
        }
        double used = (double) tool.getDamageValue() / tool.getMaxDamage();
        return 1 + 3 * used * used;
    }

    /** Puts the best tool in the player's hand, moving it into the hotbar when it is stored elsewhere. */
    static void equip(Minecraft client, BlockState state, Want want) {
        hold(client, bestSlot(client.player, state, want));
    }

    /** Puts the sword or axe that does the most damage over time in the player's hand, if there is one. */
    static void holdWeapon(Minecraft client) {
        int best = weapon(client.player, true);
        if (best >= 0) {
            hold(client, best);
        }
    }

    /** The slot with the sword, or perhaps axe, that does the most damage over time, or -1. */
    static int weapon(LocalPlayer player, boolean axes) {
        Inventory inventory = player.getInventory();
        int best = -1;
        double most = 0;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.is(ItemTags.SWORDS) && !(axes && stack.is(ItemTags.AXES))
                    || stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= SPARE_USES) {
                continue;
            }
            double damage = strength(player, stack, Attributes.ATTACK_DAMAGE)
                    * strength(player, stack, Attributes.ATTACK_SPEED);
            if (damage > most || damage == most && slot == inventory.getSelectedSlot()) {
                best = slot;
                most = damage;
            }
        }
        return best;
    }

    private static double strength(LocalPlayer player, ItemStack stack, Holder<Attribute> attribute) {
        return stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
                .compute(attribute, player.getAttributeBaseValue(attribute), EquipmentSlot.MAINHAND);
    }

    /** Puts what is in an inventory slot in the player's hand. */
    static void hold(Minecraft client, int slot) {
        LocalPlayer player = client.player;
        Inventory inventory = player.getInventory();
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
        swap(client, slot, hotbar);
        inventory.setSelectedSlot(hotbar);
    }

    /** Exchanges what is in a slot outside the hotbar with what is in one of the hotbar. */
    static void swap(Minecraft client, int slot, int hotbar) {
        LocalPlayer player = client.player;
        // Slots 9 to 35 have the same numbers in the inventory menu as in the inventory itself.
        client.gameMode.handleContainerInput(player.inventoryMenu.containerId, slot, hotbar, ContainerInput.SWAP, player);
    }
}
