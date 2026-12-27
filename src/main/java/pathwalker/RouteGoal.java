package pathwalker;

import baritone.api.pathing.goals.Goal;
import baritone.api.utils.interfaces.IGoalRenderPos;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;

import pathwalker.core.Pos;

/** One of our goals, in the form in which Baritone takes them. Asked on the game's thread and on that of its search. */
final class RouteGoal implements Goal, IGoalRenderPos {
    /** What a block takes in Baritone's reckoning, against what it takes in ours. */
    private static final double SCALE = 3.563 / 3;

    private final pathwalker.core.Goal goal;
    private final ClientLevel level;
    private final Pos from;

    /** @param from where the player is, for goals that are wherever is nearest */
    RouteGoal(pathwalker.core.Goal goal, ClientLevel level, Pos from) {
        this.goal = goal;
        this.level = level;
        this.from = from;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return goal.reached(x, y, z) && !(goal.needsAir() && level.getFluidState(new BlockPos(x, y + 1, z)).is(FluidTags.WATER));
    }

    boolean isReached(Pos p) {
        return isInGoal(p.x(), p.y(), p.z());
    }

    @Override
    public double heuristic(int x, int y, int z) {
        return goal.estimate(x, y, z) * SCALE;
    }

    @Override
    public BlockPos getGoalPos() {
        Pos place = goal.place(from);
        return new BlockPos(place.x(), place.y(), place.z());
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RouteGoal g && g.level == level && g.goal.equals(goal);
    }

    @Override
    public int hashCode() {
        return goal.hashCode();
    }

    @Override
    public String toString() {
        return goal.getClass().getSimpleName() + " near " + getGoalPos().toShortString();
    }
}
