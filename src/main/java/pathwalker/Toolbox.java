package pathwalker;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.effect.MobEffectUtil;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;

/** The tools that the player carries at one moment, and how fast they are with the effects that the player has. */
final class Toolbox {
    private static final int STORAGE_SLOTS = 36;
    /** A tool this close to breaking is left alone. */
    private static final int SPARE_USES = 5;

    private final LocalPlayer player;
    private final boolean creative;
    private final Holder<Enchantment> efficiency;
    private final double haste;
    private final int selected;
    private final List<ItemStack> stacks = new ArrayList<>();

    /** @param copy whether to copy the items, so that this can be used while the inventory changes */
    Toolbox(LocalPlayer player, boolean copy) {
        this.player = player;
        creative = player.getAbilities().instabuild;
        efficiency = player.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.EFFICIENCY);
        haste = haste(player);
        selected = player.getInventory().getSelectedSlot();
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            // A tool that is only being carried somewhere is not to be worn out.
            stacks.add(stack.isDamageableItem() && Walker.isCargo(player, stack) ? ItemStack.EMPTY : copy ? stack.copy() : stack);
        }
    }

    /** What Haste, a conduit and Mining Fatigue do to the speed, as in the game itself. */
    private static double haste(LocalPlayer player) {
        double factor = player.getAttributeValue(Attributes.BLOCK_BREAK_SPEED);
        if (MobEffectUtil.hasDigSpeed(player)) {
            factor *= 1 + (MobEffectUtil.getDigSpeedAmplification(player) + 1) * 0.2;
        }
        if (player.hasEffect(MobEffects.MINING_FATIGUE)) {
            factor *= Math.pow(0.3, player.getEffect(MobEffects.MINING_FATIGUE).getAmplifier() + 1);
        }
        return factor;
    }

    /** Share of the block broken per tick, before its hardness and the player's effects are taken into account. */
    double speed(ItemStack stack, BlockState state) {
        if (stack.has(DataComponents.PIERCING_WEAPON)
                || !stack.canDestroyBlock(state, player.level(), BlockPos.ZERO, player)
                || stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= SPARE_USES) {
            return 0;
        }
        double speed = stack.getDestroySpeed(state);
        if (speed > 1) {
            int level = EnchantmentHelper.getItemEnchantmentLevel(efficiency, stack);
            speed += level > 0 ? level * level + 1 : 0;
        }
        return speed / (Tools.dropsFrom(stack, state) ? 30 : 100);
    }

    /** The fastest tool for a block, or what is in the player's hand when that is no slower. */
    private ItemStack fastest(BlockState state) {
        ItemStack best = stacks.get(selected);
        double most = speed(best, state);
        for (ItemStack stack : stacks) {
            double speed = speed(stack, state);
            if (speed > most + 1e-6) {
                best = stack;
                most = speed;
            }
        }
        return best;
    }

    double breakTicks(BlockState state, double hardness) {
        if (creative || hardness == 0) {
            return 1;
        }
        double speed = speed(fastest(state), state) * haste;
        return speed <= 0 ? Double.POSITIVE_INFINITY : Math.ceil(hardness / speed);
    }

    /** How much more to count for breaking a block, from 1 with a new tool to 4 with one that is almost used up. */
    double wear(BlockState state) {
        ItemStack tool = fastest(state);
        if (creative || !tool.isDamageableItem() || tool.getDestroySpeed(state) <= 1) {
            return 1;
        }
        double used = (double) tool.getDamageValue() / tool.getMaxDamage();
        return 1 + 3 * used * used;
    }
}
