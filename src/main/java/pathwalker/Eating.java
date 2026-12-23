package pathwalker;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.TeleportRandomlyConsumeEffect;

/** Eats something from the inventory when the player gets hungry or has to heal. */
final class Eating {
    private static final int STORAGE_SLOTS = 36;
    private static final int FULL = 20;
    /** Below this there is room for a whole steak. */
    private static final int HUNGRY = 14;
    /** Health comes back by itself with at least this much food. */
    private static final int HEALING = 18;
    static final float WEAK = 10;
    /** With a monster this close there is no time for a meal. */
    private static final double DANGER = 8;
    private static final int MAX_TICKS = 100;
    /** Lets the server's answer arrive before looking at the hunger again. */
    private static final int PAUSE = 5;
    private static final int RETRY = 100;
    private static final int RECOVERY_TICKS = 1200;

    private boolean eating;
    private int ticks;
    private int pause;
    private int recovery;

    /**
     * Stays put until the player is well again, if there is something to eat for that and no monster near. False when
     * that can't be done, or when the player is hurt while it is going on.
     */
    boolean recover(LocalPlayer player) {
        if (recovery > 0 || bestSlot(player) < 0 || isInDanger(player)) {
            return false;
        }
        recovery = RECOVERY_TICKS;
        pause = 0;
        return true;
    }

    /** True while eating or recovering. The player must not do anything else then. */
    boolean work(Minecraft client, LocalPlayer player, boolean enabled) {
        if (eating) {
            if (enabled && player.isUsingItem() && ++ticks < MAX_TICKS && !isInDanger(player)) {
                Walker.press(client.options.keyUse, true);
                return true;
            }
            stop(client);
            pause = PAUSE;
            return true;
        }
        if (!enabled) {
            recovery = 0;
            return false;
        }
        boolean recovering = recovery > 0 && --recovery > 0 && player.getHealth() <= WEAK && !isInDanger(player);
        if (!recovering) {
            recovery = 0;
        }
        if (pause > 0) {
            pause--;
            return recovering;
        }
        int food = player.getFoodData().getFoodLevel();
        boolean wants = food <= HUNGRY || player.getHealth() <= WEAK && food < HEALING;
        if (!wants || !player.onGround() && !player.isInWater() || isInDanger(player)) {
            return recovering;
        }
        int slot = bestSlot(player);
        if (slot < 0) {
            recovery = 0;
            return false;
        }
        Tools.hold(client, slot);
        String name = player.getMainHandItem().getHoverName().getString();
        Walker.press(client.options.keyUse, true);
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        if (!player.isUsingItem()) {
            Walker.press(client.options.keyUse, false);
            pause = RETRY;
            return recovering;
        }
        client.gui.hud.setOverlayMessage(Component.literal("Eating " + name), false);
        eating = true;
        ticks = 0;
        return true;
    }

    /** Lets go of the food. */
    void stop(Minecraft client) {
        if (eating) {
            Walker.press(client.options.keyUse, false);
            if (client.gui.screen() != null && client.player != null && client.player.isUsingItem()) {
                // The game only looks at the key while no screen is open.
                client.gameMode.releaseUsingItem(client.player);
            }
            eating = false;
        }
    }

    void reset(Minecraft client) {
        stop(client);
        pause = 0;
        recovery = 0;
    }

    private static boolean isInDanger(LocalPlayer player) {
        return HuntJob.nearest(player, DANGER, e -> e instanceof Enemy && player.hasLineOfSight(e)) != null;
    }

    /** The food that fills the player best without being wasted, or -1 when there is none that is safe. */
    private static int bestSlot(LocalPlayer player) {
        Inventory inventory = player.getInventory();
        int room = FULL - player.getFoodData().getFoodLevel();
        int best = -1;
        double most = Double.NEGATIVE_INFINITY;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!isSafe(stack)) {
                continue;
            }
            FoodProperties food = stack.get(DataComponents.FOOD);
            int used = Math.min(room, food.nutrition());
            double score = used - 2 * (food.nutrition() - used) + food.saturation() / 2;
            if (score > most) {
                best = slot;
                most = score;
            }
        }
        return best;
    }

    /**
     * Whether this can be eaten without any bad effect. Golden apples are too precious to be eaten for hunger, and what
     * is in a suspicious stew can't be known. Something with a name is kept as well.
     */
    static boolean isSafe(ItemStack stack) {
        Consumable consumable = stack.get(DataComponents.CONSUMABLE);
        if (consumable == null || !stack.has(DataComponents.FOOD) || stack.has(DataComponents.CUSTOM_NAME)
                || stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE) || stack.is(Items.SUSPICIOUS_STEW)) {
            return false;
        }
        List<?> effects = consumable.onConsumeEffects();
        return effects.stream().noneMatch(e -> e instanceof TeleportRandomlyConsumeEffect
                || e instanceof ApplyStatusEffectsConsumeEffect apply && apply.effects().stream()
                .anyMatch(effect -> effect.getEffect().value().getCategory() == MobEffectCategory.HARMFUL));
    }
}
