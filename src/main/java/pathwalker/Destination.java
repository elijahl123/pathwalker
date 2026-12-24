package pathwalker;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import pathwalker.core.Goal;
import pathwalker.core.Path;
import pathwalker.core.Pos;

/** A structure or biome that has to be found first. */
final class Destination implements Target {
    /** Looks for the nearest place of some kind, a bit further with every tick. */
    interface Finder {
        /** True while the search is still going on. */
        boolean advance();

        /** What was found once the search has ended, or null. */
        Found found();

        /** How far out the search has got in blocks, or 0 when that isn't known. */
        int distance();

        /** Why nothing can be found, or null when there just is none near enough. */
        String failure();

        /** Looks once more from up close, after what was found turned out to be out of reach. Null when that is no use. */
        default Found again(BlockPos at) {
            return null;
        }

        void cancel();
    }

    /**
     * @param what  the exact kind
     * @param goals where to go, the best one first
     */
    record Found(String what, int x, int z, List<Goal> goals) { }

    /** Further away than this from something in the ground, it is quicker to walk outside than to dig all the way. */
    private static final int FAR = 96;
    /** This close to it the way down begins. */
    private static final int NEAR = 64;
    private static final int AROUND = 16;

    private final String name;
    private final Finder finder;
    private final int range;
    private Found found;
    private int tried;
    private boolean again;
    /** What is in the ground, while still on the way to the land above it. Otherwise null. */
    private Goal above;

    Destination(String name, Finder finder, int range) {
        this.name = name;
        this.finder = finder;
        this.range = range;
    }

    public String name() {
        return name;
    }

    public Goal locate(LocalPlayer player) {
        if (found == null) {
            return null;
        }
        Goal goal = found.goals().get(tried);
        above = goal instanceof Goal.Within w && !w.open() && !player.level().dimensionType().hasCeiling()
                && away(player, goal) > FAR ? goal : null;
        if (above == null) {
            return goal;
        }
        Pos min = ((Goal.Within) goal).min(), max = ((Goal.Within) goal).max();
        return Goal.Within.above(min.x() - AROUND, min.z() - AROUND, max.x() + AROUND, max.z() + AROUND,
                player.level().getSeaLevel() - AROUND);
    }

    private static double away(LocalPlayer player, Goal goal) {
        Pos feet = Walker.feet(player), to = goal.place(feet);
        return Math.hypot(to.x() - feet.x(), to.z() - feet.z());
    }

    public boolean moved(LocalPlayer player) {
        return above != null && away(player, above) < NEAR;
    }

    public boolean lookFurther(Minecraft client) {
        if (finder.advance()) {
            return true;
        }
        Found result = finder.found();
        if (result == null) {
            return false;
        }
        BlockPos from = client.player.blockPosition();
        int away = (int) Math.round(Math.hypot(result.x() - from.getX(), result.z() - from.getZ()));
        if (range > 0 && away > range) {
            return false;
        }
        found = result;
        PathwalkerClient.LOGGER.info("Places to go for {}: {}", name, result.goals());
        Walker.say(client, "Found " + result.what() + " at x " + result.x() + ", z " + result.z() + ", " + away
                + " blocks away.");
        return true;
    }

    public String progress() {
        return "Looking for " + name + (finder.distance() > 0 ? ", " + finder.distance() + " blocks out" : "")
                + ". /goto stop to cancel";
    }

    public String failure() {
        return finder.failure();
    }

    public boolean skip() {
        if (found == null) {
            return false;
        }
        if (++tried < found.goals().size()) {
            return true;
        }
        Found closer = again ? null : finder.again(Minecraft.getInstance().player.blockPosition());
        again = true;
        tried = closer == null ? found.goals().size() - 1 : 0;
        found = closer == null ? found : closer;
        return closer != null;
    }

    public void close() {
        finder.cancel();
    }

    public AABB marker(LocalPlayer player, Path path) {
        if (!path.complete()) {
            return null;
        }
        Pos p = path.end();
        return new AABB(new BlockPos(p.x(), p.y(), p.z()));
    }
}
