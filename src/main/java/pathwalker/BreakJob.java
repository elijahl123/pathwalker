package pathwalker;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Breaks a certain block, or some of a kind, and picks up what falls out. Leaves alone what the player wants kept. */
final class BreakJob extends SiteJob {
    private static final int PAUSE_TICKS = 5;

    private final Config config;
    private final int amount;
    private final Pickup pickup;
    private int broken;
    private String what = "";
    private BlockState digging;
    private int ticks;
    private int limit;
    private boolean picking;

    BreakJob(Walker walker, Config config, Site site, int amount) {
        super(walker, site);
        this.config = config;
        this.amount = site.at() == null ? amount : 1;
        this.pickup = new Pickup(walker);
    }

    @Override
    public void failed(String reason) {
        if (picking) {
            pickup.failed();
        } else {
            super.failed(reason);
        }
    }

    @Override
    List<BlockPos> choose(Minecraft client, LocalPlayer player) {
        if (!config.breaking) {
            walker.stop(client, "Breaking blocks is off. Turn it on with /goto set breaking true.");
            return List.of();
        }
        List<BlockPos> found = site.find(player);
        WorldView view = walker.look(player);
        List<BlockPos> allowed = found.stream().filter(p -> !view.isProtected(player.level().getBlockState(p), p)).toList();
        if (allowed.isEmpty() && broken == 0) {
            walker.stop(client, found.isEmpty() ? site.at() == null ? site.missing() : "There is no " + site.text() + "."
                    : "I must not break the " + site.text() + ". " + (view.isOffLimits(found.get(0)) ? "It is in a protected area."
                    : "It is on the list of blocks to keep, or it is something like a chest or bed, which /goto set containers false allows."));
        } else if (site.at() != null && allowed.stream().anyMatch(p -> player.level().getBlockState(p).getDestroySpeed(player.level(), p) < 0)) {
            walker.stop(client, "That can't be broken.");
        }
        return allowed.stream().filter(p -> player.level().getBlockState(p).getDestroySpeed(player.level(), p) >= 0).toList();
    }

    @Override
    boolean canDo(LocalPlayer player, Vec3 eye, AABB body, boolean now) {
        // Not from on top of it.
        boolean above = body.minY > current.getY() && body.maxX > current.getX() && body.minX < current.getX() + 1
                && body.maxZ > current.getZ() && body.minZ < current.getZ() + 1;
        return !above && walker.canAim(player, eye, current);
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (picking && pause == 0) {
            if (!pickup.travel(client, player)) {
                walker.done(client, "Broke " + broken + " " + what + ".");
            }
            return;
        }
        super.work(client, player);
    }

    @Override
    void act(Minecraft client, LocalPlayer player) {
        BlockState state = player.level().getBlockState(current);
        if (digging == null) {
            digging = state;
            ticks = 0;
            limit = (int) Math.min(100 + 6 * Tools.breakTicks(player, state, state.getDestroySpeed(player.level(), current)), 100_000);
        }
        if (state.getBlock() != digging.getBlock()) {
            what = digging.getBlock().getName().getString();
            digging = null;
            pickup.add(current);
            pause = PAUSE_TICKS;
            if (++broken >= amount) {
                picking = true;
                pause = Pickup.DROP_TICKS;
            } else {
                lookAgain();
            }
            return;
        }
        if (!walker.dig(client, player, current) || ++ticks > limit) {
            digging = null;
            acting = false;
            reach.reject(player);
        }
    }

    @Override
    void finish(Minecraft client, LocalPlayer player) {
        walker.stop(client, broken > 0 ? "Broke " + broken + " of " + amount + " " + what + ". " + (problem == null ? "There are no more near by." : problem)
                : problem == null ? site.missing() : problem);
    }
}
