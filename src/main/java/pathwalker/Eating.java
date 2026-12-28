package pathwalker;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.TeleportRandomlyConsumeEffect;
import pathwalker.core.Meals;

/** Eats something from the inventory when the player gets hungry or has to heal. */
final class Eating {
    private static final int STORAGE_SLOTS = 36;
    static final float WEAK = 10;
    /** With a monster this close there is no time for a meal. */
    private static final double DANGER = 8;
    private static final int MAX_TICKS = 100;
    /** Lets the server's answer arrive before looking at the hunger again. */
    private static final int PAUSE = 5;
    private static final int RETRY = 100;
    private static final int RECOVERY_TICKS = 1200;
    /** Whatever hurts has to be over for this long. Eating in a fire or a cactus would only make it worse. */
    private static final int QUIET = 20;

    private boolean eating;
    private int ticks;
    private int pause;
    private int recovery;
    /** Eating to heal, not because of hunger. */
    private boolean healing;
    private float health;
    private boolean hit;
    private int quietFrom;

    /**
     * Stays put until the player is well again, if there is something to eat for that and no monster near. False when
     * that can't be done, or when the player is hurt while it is going on.
     */
    boolean recover(LocalPlayer player) {
        if (recovery > 0 || foods(player).stream().allMatch(Objects::isNull) || isInDanger(player)) {
            return false;
        }
        recovery = RECOVERY_TICKS;
        pause = 0;
        return true;
    }

    /** Notices when the player is hurt. To be called every tick, also during a leap. */
    void watch(LocalPlayer player) {
        hit = player.getHealth() < health;
        health = player.getHealth();
        if (hit) {
            quietFrom = player.tickCount + QUIET;
        }
        pause = Math.max(0, pause - 1);
    }

    /** Whether a meal would start now. A run made of jumps has to be broken off for that, or it could wait for minutes. */
    boolean isDue(LocalPlayer player, boolean enabled) {
        return enabled && !eating && pause == 0 && slot(player, foods(player), false) >= 0 && canStart(player);
    }

    /** True while eating or recovering. The player must not do anything else then. */
    boolean work(Minecraft client, LocalPlayer player, boolean enabled) {
        if (eating) {
            if (enabled && !(hit && healing) && player.isUsingItem() && ++ticks < MAX_TICKS && !isInDanger(player)) {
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
            return recovering;
        }
        List<Meals.Food> foods = foods(player);
        int slot = slot(player, foods, recovering);
        if (slot < 0) {
            if (recovering && foods.stream().allMatch(Objects::isNull)) {
                recovery = 0;
                return false;
            }
            return recovering;
        }
        if (!canStart(player)) {
            return recovering;
        }
        healing = choose(player, foods, 0) < 0;
        Tools.hold(client, slot);
        String name = player.getMainHandItem().getHoverName().getString();
        Walker.press(client.options.keyUse, true);
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        if (!player.isUsingItem()) {
            Walker.press(client.options.keyUse, false);
            pause = RETRY;
            return recovering;
        }
        Status.progress(client, "Eating " + name);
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
        health = 0;
        quietFrom = 0;
    }

    private static boolean isInDanger(LocalPlayer player) {
        return HuntJob.nearest(player, DANGER, e -> e instanceof Enemy && player.hasLineOfSight(e)) != null;
    }

    private static boolean canStart(LocalPlayer player) {
        return (player.onGround() || player.isInWater()) && !isInDanger(player);
    }

    /** The slot with what to eat now, or -1. */
    private int slot(LocalPlayer player, List<Meals.Food> foods, boolean recovering) {
        return choose(player, foods, canHeal(player, recovering) ? player.getMaxHealth() - player.getHealth() : 0);
    }

    private static int choose(LocalPlayer player, List<Meals.Food> foods, float missing) {
        FoodData hunger = player.getFoodData();
        return Meals.choose(foods, hunger.getFoodLevel(), hunger.getSaturationLevel(), missing);
    }

    /** Whether lost health is a reason to eat. In peaceful it comes back anyway. */
    private boolean canHeal(LocalPlayer player, boolean recovering) {
        return player.level().getDifficulty() != Difficulty.PEACEFUL
                && (recovering || player.tickCount >= quietFrom && !player.isOnFire() && !player.isUnderWater());
    }

    /** What each slot gives when eaten, null where there is nothing that is safe. */
    private static List<Meals.Food> foods(LocalPlayer player) {
        List<Meals.Food> foods = new ArrayList<>(STORAGE_SLOTS);
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            FoodProperties food = isSafe(stack) && !Walker.isCargo(player, stack) ? stack.get(DataComponents.FOOD) : null;
            foods.add(food == null ? null : new Meals.Food(food.nutrition(), food.saturation()));
        }
        return foods;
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
