package pathwalker;

import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Breaks a fall that would hurt by pouring out water just before the ground, then takes the water back. */
final class BucketLanding {
    private static final int LOOK_DOWN = 120;
    /** The game itself lets a player fall this far without harm. */
    private static final int HARMLESS = 3;
    private static final int PATIENCE = 80;
    private static final int CERTAIN = 15;

    private BlockPos poured;
    private int ticks;
    /** For how many ticks the water has been back in the bucket. */
    private int taken;
    private boolean falling;

    static boolean ready(LocalPlayer player) {
        return player.mayBuild() && slot(player, Items.WATER_BUCKET) >= 0;
    }

    private static int slot(LocalPlayer player, Item item) {
        for (int slot = 0; slot < 36; slot++) {
            if (player.getInventory().getItem(slot).is(item)) {
                return slot;
            }
        }
        return -1;
    }

    void reset() {
        poured = null;
        falling = false;
    }

    /** Whether the player is in a fall that has to end in the water. */
    boolean falling() {
        return falling;
    }

    /** Call every tick. True while the player must stand still to take the water back. */
    boolean work(Minecraft client, LocalPlayer player, Supplier<WorldView> view, int maxFall) {
        if (poured != null) {
            return takeBack(client, player);
        }
        falling = false;
        if (player.onGround() || player.isInWater() || player.onClimbable() || player.getDeltaMovement().y > -0.4
                || player.getAbilities().invulnerable || player.hasEffect(MobEffects.SLOW_FALLING) || !ready(player)) {
            return false;
        }
        Vec3 eye = player.getEyePosition();
        BlockHitResult ground = player.level().clip(new ClipContext(eye, eye.subtract(0, LOOK_DOWN, 0),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));
        BlockPos water = ground.getBlockPos().above();
        double height = player.getY() - ground.getLocation().y;
        if (ground.getType() != HitResult.Type.BLOCK || ground.getDirection() != Direction.UP
                || player.fallDistance + height <= Math.max(HARMLESS, maxFall) + 0.5
                || !view.get().canPour(water.getX(), water.getY(), water.getZ())) {
            return false;
        }
        falling = true;
        Tools.hold(client, slot(player, Items.WATER_BUCKET));
        player.setXRot(90);
        if (eye.y - ground.getLocation().y < player.blockInteractionRange() - 0.1
                && player.getMainHandItem().is(Items.WATER_BUCKET)) {
            client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
            poured = water;
            ticks = 0;
            taken = 0;
        }
        return false;
    }

    private boolean takeBack(Minecraft client, LocalPlayer player) {
        boolean landed = player.onGround() || player.isInWater();
        falling = !landed;
        ticks++;
        if (!landed) {
            taken = 0;
            return false;
        }
        boolean full = slot(player, Items.WATER_BUCKET) >= 0;
        // The server may have seen it differently and put the water back, so keep an eye on it for a while.
        taken = full ? taken + 1 : 0;
        int empty = slot(player, Items.BUCKET);
        if (taken > CERTAIN || ticks > PATIENCE || !full && empty < 0) {
            reset();
            return false;
        }
        if (!full && ticks % 2 == 0) {
            Tools.hold(client, empty);
            // The bottom of it, which is further down than the eyes even when the player is swimming. The server may see them
            // standing, and from there, looking up from below the middle would miss the water.
            Walker.face(player, Vec3.atBottomCenterOf(poured));
            client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        }
        return !full;
    }
}
