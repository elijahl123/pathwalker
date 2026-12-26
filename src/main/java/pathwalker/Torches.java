package pathwalker;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/** Puts down torches where it is dark, before monsters appear there. */
final class Torches {
    /** Monsters appear without any light from blocks. With this much here, there is some a few blocks further on. */
    private static final int DIM = 7;
    private static final int REACH = 3;
    /** Lets the light of a new torch spread before looking again. */
    private static final int PAUSE = 20;
    private static final int RETRY = 100;

    /** The game time from which to look again. */
    private long next;
    /** Said once per stay in a world, not once per task: a job that gathers many things has many of these. */
    private static Object toldIn;

    /** Whether monsters could soon appear around here. */
    static boolean isDark(Level level, BlockPos pos) {
        return level.getBrightness(LightLayer.BLOCK, pos) <= DIM
                && level.getBrightness(LightLayer.SKY, pos) - level.getSkyDarken() <= DIM;
    }

    /**
     * Places a torch when one is needed.
     *
     * @param wanted blocks that are about to be mined, so that a torch on them would come off
     * @return true in the tick that it was placed
     */
    boolean work(Minecraft client, LocalPlayer player, WorldView view, Predicate<BlockState> wanted) {
        long now = player.level().getGameTime();
        if (now < next || !player.onGround() || !isDark(player.level(), player.blockPosition())) {
            return false;
        }
        int slot = player.getInventory().findSlotMatchingItem(Items.TORCH.getDefaultInstance());
        if (slot < 0 || slot >= Inventory.INVENTORY_SIZE) {
            if (toldIn != player.level()) {
                toldIn = player.level();
                Walker.say(client, "It is dark here and you have no torches, so monsters may appear.");
            }
            return false;
        }
        BlockPos feet = player.blockPosition();
        List<BlockPos> spots = BlockPos.betweenClosedStream(feet.offset(-REACH, -1, -REACH), feet.offset(REACH, 1, REACH))
                .map(BlockPos::immutable).filter(p -> player.level().getBlockState(p).isAir()
                        && !wanted.test(player.level().getBlockState(p.below())) && view.canPlace(p.getX(), p.getY(), p.getZ()))
                .sorted(Comparator.comparingDouble(p -> p.distSqr(feet))).toList();
        for (BlockPos p : spots) {
            House.Piece torch = new House.Piece(p, Items.TORCH, s -> s.is(Blocks.TORCH), Set.of(), true);
            BlockHitResult hit = Placer.find(player, player.getEyePosition(), player.getBoundingBox(), torch, true);
            if (hit != null) {
                Tools.hold(client, slot);
                if (!player.getMainHandItem().is(Items.TORCH)) {
                    break;
                }
                Walker.face(player, hit.getLocation());
                client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
                next = now + PAUSE;
                return true;
            }
        }
        next = now + RETRY;
        return false;
    }
}
