package pathwalker;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Stands between Baritone and the world. While Baritone has its turn, every block that it is about to break or place
 * goes through here, whatever its route says, since it breaks what is in the way when it can't see what it wants.
 * Clicks by the player and by the rest of this mod don't come at that time.
 */
public final class Gate {
    private static Pilot pilot;

    private Gate() { }

    /** Begins to watch, until {@link #open}. */
    static void watch(Pilot who) {
        pilot = who;
    }

    static void open() {
        pilot = null;
    }

    /** Whether the block may be broken now. If so, the tool for it is in the player's hand after this. */
    public static boolean mayBreak(BlockPos pos) {
        return pilot == null || pilot.mayBreak(pos);
    }

    /** What to answer instead of clicking on a block, or null to go ahead. The right block to place is in the player's hand then. */
    public static InteractionResult beforeUse(LocalPlayer player, InteractionHand hand, BlockHitResult hit) {
        return pilot == null || pilot.mayUse(player, hand, hit) ? null : InteractionResult.FAIL;
    }

    public static void afterUse(InteractionResult result) {
        if (pilot != null) {
            pilot.used(result);
        }
    }

    /** Whether an item may be used in the air. Baritone only does that with buckets, which this mod sees to by itself. */
    public static boolean mayUseItem() {
        return pilot == null;
    }
}
