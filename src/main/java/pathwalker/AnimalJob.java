package pathwalker;

import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;

/** Hunts animals of one kind until the player carries enough of something they drop. */
final class AnimalJob extends HuntJob {
    private final Item item;
    private final int amount;

    /** @param then called at the end, with the reason if there is not enough or else null */
    AnimalJob(Walker walker, Config config, Waypoints waypoints, EntityType<?> type, Item item, int amount,
              Consumer<String> then) {
        super(walker, config, waypoints, type.getDescription().getString(), e -> e.getType() == type, amount, null, then);
        this.item = item;
        this.amount = amount;
    }

    @Override
    boolean isEnough(LocalPlayer player) {
        return MiningJob.carried(player, Set.of(item)) >= amount;
    }
}
