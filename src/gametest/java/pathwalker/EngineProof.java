package pathwalker;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.GoalXZ;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;

/** Shows that Baritone itself works in this version of the game, with nothing of Pathwalker's in between. */
@SuppressWarnings("UnstableApiUsage")
final class EngineProof {
    private EngineProof() { }

    /** Walks 120 blocks through ordinary land and then mines 6 raw iron. Returns what came of it. */
    static String run(ClientGameTestContext context) {
        IBaritone baritone = context.computeOnClient(c -> BaritoneAPI.getProvider().getPrimaryBaritone());
        BlockPos from = context.computeOnClient(c -> c.player.blockPosition());
        context.runOnClient(c -> baritone.getCustomGoalProcess().setGoalAndPath(new GoalXZ(from.getX() + 120, from.getZ())));
        int walked = wait(context, 6000, c -> !baritone.getCustomGoalProcess().isActive());
        BlockPos to = context.computeOnClient(c -> c.player.blockPosition());
        context.runOnClient(c -> baritone.getMineProcess().mineByName(6, "iron_ore", "deepslate_iron_ore"));
        int mined = wait(context, 24000, c -> !baritone.getMineProcess().isActive());
        int iron = context.computeOnClient(c -> c.player.getInventory().countItem(Items.RAW_IRON));
        context.runOnClient(c -> baritone.getPathingBehavior().cancelEverything());
        return "walked from " + from + " to " + to + " in " + walked + " ticks, mined " + iron + " raw iron in " + mined + " ticks";
    }

    private static int wait(ClientGameTestContext context, int limit, java.util.function.Predicate<Minecraft> done) {
        int ticks = 0;
        while (ticks++ < limit && !context.computeOnClient(done::test)) {
            if (context.computeOnClient(c -> BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().getInProgress().isPresent())) {
                try {
                    Thread.sleep(30);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            context.waitTick();
        }
        return ticks;
    }
}
