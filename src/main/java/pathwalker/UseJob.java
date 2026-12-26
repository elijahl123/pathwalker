package pathwalker;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.InBedChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Right-clicks a block, with an item or an empty hand: opens a door, pulls a lever, plants seeds, fills a bucket and so on. */
final class UseJob extends SiteJob {
    private static final int AIM_TICKS = 2;
    private static final int WAIT_TICKS = 8;
    private static final int MAX_FAILURES = 10;
    private static final double BED_REACH = 2.5;

    /** What the game last said above the hotbar, such as that monsters are near the bed. */
    static String said = "";

    private final Item holding;
    private final int amount;
    private final boolean leaveOpen;
    private int used;
    private int failures;
    private boolean aimed;
    private boolean clicked;
    private boolean worked;
    private BlockState before;
    private BlockState aboveBefore;
    private ItemStack heldBefore;
    private String what = "";

    /**
     * @param holding   what to have in hand, or null for nothing
     * @param amount    how many times on the same block when its place is given, or else on how many of them
     * @param leaveOpen whether to leave something open that opens
     */
    UseJob(Walker walker, Site site, Item holding, int amount, boolean leaveOpen) {
        super(walker, site);
        this.holding = holding;
        this.amount = amount;
        this.leaveOpen = leaveOpen;
    }

    @Override
    public int reserved(Item what) {
        return what == holding ? Integer.MAX_VALUE : 0;
    }

    @Override
    public boolean isUsing(Screen screen) {
        return clicked && (screen instanceof InBedChatScreen || screen instanceof MenuAccess<?> && !(screen instanceof InventoryScreen));
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return !clicked;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        // The player looks somewhere else now.
        aimed = false;
    }

    /** Whether the click has to be on top of the block. */
    private boolean isOnTop() {
        return holding instanceof BlockItem || holding instanceof BucketItem && holding != Items.BUCKET;
    }

    @Override
    List<BlockPos> choose(Minecraft client, LocalPlayer player) {
        if (holding != null && Hands.find(player, holding) < 0 && !player.getAbilities().instabuild) {
            walker.stop(client, "You don't carry any " + Recipes.name(holding) + ".");
            return List.of();
        }
        Level level = player.level();
        List<BlockPos> all = site.find(player).stream().filter(p -> level.getFluidState(p).isEmpty() || !isFluid(level, p)
                || level.getFluidState(p).isSource()).filter(p -> !(holding instanceof BlockItem) || site.at() != null
                || level.getBlockState(p.above()).canBeReplaced()).toList();
        if (all.isEmpty()) {
            walker.stop(client, site.at() == null ? site.missing() : "There is no " + site.text() + ".");
            return all;
        }
        if (holding == Items.FLINT_AND_STEEL || holding == Items.FIRE_CHARGE || holding == Items.LAVA_BUCKET) {
            WorldView view = walker.look(player);
            all = all.stream().filter(p -> !view.isOffLimits(p)).toList();
            if (all.isEmpty()) {
                walker.stop(client, "I don't use " + Recipes.name(holding) + " in a protected area.");
                return all;
            }
        }
        BlockState first = level.getBlockState(all.get(0));
        if (first.getBlock() instanceof BedBlock && level.dimension() != Level.OVERWORLD
                || first.getBlock() instanceof RespawnAnchorBlock && level.dimension() != Level.NETHER) {
            walker.stop(client, "That would explode in this dimension.");
        }
        return all;
    }

    /** Whether there is nothing but water or lava. */
    private static boolean isFluid(Level level, BlockPos pos) {
        return !level.getFluidState(pos).isEmpty() && level.getBlockState(pos).getShape(level, pos).isEmpty();
    }

    @Override
    boolean canDo(LocalPlayer player, Vec3 eye, AABB body, boolean now) {
        return aim(player, eye) != null && (!(player.level().getBlockState(current).getBlock() instanceof BedBlock)
                || isBesideBed(body.getBottomCenter()));
    }

    /** A bed only lets those sleep who are closer to it than an arm's length. */
    private boolean isBesideBed(Vec3 feet) {
        Vec3 bed = Vec3.atBottomCenterOf(current);
        return Math.abs(feet.x - bed.x) <= BED_REACH && Math.abs(feet.z - bed.z) <= BED_REACH && Math.abs(feet.y - bed.y) <= 1.5;
    }

    /** Where to click, or null when that isn't possible from there. */
    private BlockHitResult aim(LocalPlayer player, Vec3 eye) {
        Level level = player.level();
        boolean fluid = isFluid(level, current);
        if (!fluid && !isOnTop()) {
            return walker.aimAt(player, eye, current);
        }
        Vec3 point = fluid ? Vec3.atCenterOf(current).add(0, 0.3, 0) : Vec3.atBottomCenterOf(current.above());
        Vec3 end = eye.add(point.subtract(eye).normalize().scale(player.blockInteractionRange()));
        BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
                fluid ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(current) ? hit : null;
    }

    @Override
    void act(Minecraft client, LocalPlayer player) {
        Level level = player.level();
        if (clicked) {
            judge(client, player);
            return;
        }
        if (holding == null) {
            Hands.free(player);
        } else if (!Hands.hold(client, player, holding)) {
            walker.stop(client, count() + "There is no " + Recipes.name(holding) + " left.");
            return;
        }
        BlockHitResult hit = aim(player, player.getEyePosition());
        if (hit == null) {
            acting = false;
            aimed = false;
            reach.reject(player);
            return;
        }
        Walker.face(player, hit.getLocation());
        if (!aimed) {
            aimed = true;
            pause = AIM_TICKS;
            return;
        }
        said = "";
        before = level.getBlockState(current);
        aboveBefore = level.getBlockState(current.above());
        heldBefore = player.getMainHandItem().copy();
        what = before.getBlock().getName().getString();
        InteractionResult result = isFluid(level, current) ? InteractionResult.PASS : client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        if (!result.consumesAction() && !(result instanceof InteractionResult.Fail) && !player.getMainHandItem().isEmpty()) {
            result = client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        }
        worked = result.consumesAction();
        if (worked) {
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
        }
        clicked = true;
        pause = WAIT_TICKS;
    }

    /** Sees whether the click has done anything. */
    private void judge(Minecraft client, LocalPlayer player) {
        Level level = player.level();
        clicked = false;
        aimed = false;
        boolean changed = level.getBlockState(current) != before || level.getBlockState(current.above()) != aboveBefore
                || !ItemStack.matches(heldBefore, player.getMainHandItem()) || player.containerMenu != player.inventoryMenu;
        if (before.getBlock() instanceof BedBlock) {
            // Whatever comes next waits for the morning, as the walker does nothing while the player sleeps.
            worked = player.isSleeping();
            changed = false;
        }
        if (player.containerMenu != player.inventoryMenu && !leaveOpen) {
            player.closeContainer();
        }
        if (worked || changed) {
            failures = 0;
            if (++used >= amount) {
                walker.done(client, "Used the " + what + (holding == null ? "" : " with " + Recipes.name(holding)) + (used == 1 ? "" : " " + used + " times") + ".");
                return;
            }
            if (site.at() == null) {
                next();
            }
            return;
        }
        problem = before.getBlock() instanceof BedBlock ? "You can't sleep there now." : "Nothing happened when I used the " + what
                + (holding == null ? "" : " with " + Recipes.name(holding)) + ".";
        problem += said.isEmpty() ? "" : " The game says: " + said;
        if (site.at() != null || ++failures >= MAX_FAILURES || before.getBlock() instanceof BedBlock) {
            walker.stop(client, count() + problem);
        } else {
            next();
        }
    }

    private String count() {
        return used == 0 ? "" : "Used " + used + " of " + amount + ". ";
    }

    @Override
    void finish(Minecraft client, LocalPlayer player) {
        walker.stop(client, count() + (problem == null ? "There is no more " + site.kind() + " near by." : problem));
    }
}
