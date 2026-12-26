package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Places a block at a certain place, or some of them on the ground near by. */
final class PlaceJob extends SiteJob {
    private static final int NEAR = 5;
    private static final int AHEAD = 2;
    private static final int WAIT_TICKS = 20;
    private static final int AIM_TICKS = 2;
    private static final int MAX_TRIES = 3;

    private final Item item;
    private final int amount;
    private int placed;
    private int tries;
    private int waiting;
    private boolean aimed;

    /** @param site where to put it. Its kind says nothing here */
    PlaceJob(Walker walker, Site site, Item item, int amount) {
        super(walker, site);
        this.item = item;
        this.amount = site.at() == null ? amount : 1;
    }

    @Override
    public int reserved(Item what) {
        return what == item ? amount - placed : 0;
    }

    private House.Piece piece(BlockPos pos) {
        return new House.Piece(pos, item, state -> state.getBlock().asItem() == item, Set.of(), false);
    }

    @Override
    List<BlockPos> choose(Minecraft client, LocalPlayer player) {
        if (Hands.find(player, item) < 0 && !player.getAbilities().instabuild) {
            walker.stop(client, "You don't carry any " + Recipes.name(item) + ".");
            return List.of();
        }
        Level level = player.level();
        if (site.at() != null) {
            BlockState there = level.getBlockState(site.at());
            if (piece(site.at()).isDone(level)) {
                walker.done(client, "There is " + Recipes.name(item) + " at " + Site.place(site.at()) + " already.");
            } else if (!there.canBeReplaced()) {
                walker.stop(client, "There is " + there.getBlock().getName().getString() + " at " + Site.place(site.at()) + ", so nothing can be placed there.");
            }
            return List.of(site.at());
        }
        BlockPos middle = site.middle(player);
        // In front of the player rather than behind.
        Vec3 best = site.area() != null ? Vec3.atCenterOf(middle) : player.position().add(Vec3.directionFromRotation(0, player.getYRot()).scale(AHEAD));
        List<BlockPos> spots = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(middle.offset(-NEAR, -2, -NEAR), middle.offset(NEAR, 2, NEAR))) {
            BlockState there = level.getBlockState(p);
            if (there.canBeReplaced() && there.getFluidState().isEmpty() && level.getBlockState(p.above()).canBeReplaced()
                    && level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP)
                    && !new AABB(p).intersects(player.getBoundingBox())) {
                spots.add(p.immutable());
            }
        }
        spots.sort(Comparator.comparingDouble(p -> Vec3.atCenterOf(p).distanceToSqr(best)));
        return spots;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        // The player looks somewhere else now.
        aimed = false;
    }

    @Override
    boolean canDo(LocalPlayer player, Vec3 eye, AABB body, boolean now) {
        return Placer.find(player, eye, body, piece(current), now) != null;
    }

    @Override
    void act(Minecraft client, LocalPlayer player) {
        if (piece(current).isDone(player.level())) {
            tries = 0;
            waiting = 0;
            aimed = false;
            if (++placed >= amount) {
                walker.done(client, "Placed " + placed + " " + Recipes.name(item) + (placed == 1 ? " at " + Site.place(current) : "") + ".");
            } else {
                lookAgain();
            }
            return;
        }
        if (waiting > 0) {
            waiting--;
            return;
        }
        if (tries >= MAX_TRIES) {
            problem = "The " + Recipes.name(item) + " doesn't stay at " + Site.place(current) + ".";
            tries = 0;
            aimed = false;
            next();
            return;
        }
        if (!Hands.hold(client, player, item)) {
            walker.stop(client, count() + "There is no " + Recipes.name(item) + " left.");
            return;
        }
        BlockHitResult hit = Placer.find(player, player.getEyePosition(), player.getBoundingBox(), piece(current), true);
        if (hit == null) {
            // Something has moved.
            acting = false;
            return;
        }
        Walker.face(player, hit.getLocation());
        if (!aimed) {
            // The server has to know which way the player looks before the click.
            aimed = true;
            pause = AIM_TICKS;
            return;
        }
        tries++;
        waiting = WAIT_TICKS;
        if (client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) {
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
        }
    }

    private String count() {
        return placed == 0 ? "" : "Placed " + placed + " of " + amount + ". ";
    }

    @Override
    void finish(Minecraft client, LocalPlayer player) {
        walker.stop(client, count() + (site.at() != null ? "I can't place " + Recipes.name(item) + " at " + Site.place(site.at())
                + ". There has to be a full block next to it, and I have to be able to see that. " : "There is no room for " + Recipes.name(item) + " here. ")
                + (problem == null ? "" : problem));
    }
}
