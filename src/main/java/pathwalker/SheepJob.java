package pathwalker;

import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;

/** Gets enough wool of one colour from sheep: with shears if the player carries some, or else by killing them. */
final class SheepJob extends HuntJob {
    /** The wool to get, or null when any colour will do. */
    private final Item colour;
    private final int amount;

    /** @param then called at the end, with the reason if there is not enough or else null */
    SheepJob(Walker walker, Config config, Waypoints waypoints, int amount, Consumer<String> then) {
        this(walker, config, waypoints, null, amount, then);
    }

    /** @param colour the wool to get, or null when any colour will do */
    SheepJob(Walker walker, Config config, Waypoints waypoints, Item colour, int amount, Consumer<String> then) {
        super(walker, config, waypoints, "sheep", e -> hasWool(e) && (colour == null || wool((Sheep) e) == colour), amount,
                null, then);
        this.colour = colour;
        this.amount = amount;
    }

    /** The most wool of one colour that the player carries. */
    static int wool(Map<Item, Integer> carried) {
        return carried.entrySet().stream().filter(e -> new ItemStack(e.getKey()).is(ItemTags.WOOL))
                .mapToInt(Map.Entry::getValue).max().orElse(0);
    }

    /** Whether there are sheep to get wool from no further away than this. */
    static boolean isAnyNear(LocalPlayer player, Waypoints waypoints, double range) {
        return nearest(player, range, e -> hasWool(e) && isFree(e, waypoints)) != null;
    }

    private static Item wool(Sheep sheep) {
        return BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(sheep.getColor().getName() + "_wool"));
    }

    private static boolean hasWool(Entity e) {
        return e instanceof Sheep sheep && sheep.readyForShearing();
    }

    @Override
    boolean isEnough(LocalPlayer player) {
        Map<Item, Integer> carried = CraftingJob.carried(player);
        return (colour == null ? wool(carried) : carried.getOrDefault(colour, 0)) >= amount;
    }

    @Override
    boolean spare(Minecraft client, LocalPlayer player, LivingEntity mob) {
        int shears = CraftingJob.findInInventory(player, Items.SHEARS);
        if (!player.getInventory().getItem(shears).is(Items.SHEARS)) {
            return false;
        }
        Tools.hold(client, shears);
        client.gameMode.interact(player, mob, new EntityHitResult(mob), InteractionHand.MAIN_HAND);
        return true;
    }
}
