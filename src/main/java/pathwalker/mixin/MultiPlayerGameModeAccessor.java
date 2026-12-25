package pathwalker.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What the game keeps about the block that the player is breaking. */
@Mixin(MultiPlayerGameMode.class)
public interface MultiPlayerGameModeAccessor {
    /** The number of ticks until the player can begin on the next block. */
    @Accessor("destroyDelay")
    void pathwalker$setDestroyDelay(int ticks);

    /** The tool that the player began with. With another one, the game begins again. */
    @Accessor("destroyingItem")
    ItemStack pathwalker$getDestroyingItem();

    @Accessor("destroyingItem")
    void pathwalker$setDestroyingItem(ItemStack stack);
}
