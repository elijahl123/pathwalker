package pathwalker.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @param steps    positions in order, beginning with the start
 * @param complete true when the last step is at the goal, false when it is only the closest point found
 */
public record Path(List<Step> steps, boolean complete) {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    public Pos end() {
        return steps.get(steps.size() - 1).pos();
    }

    /**
     * What is left of this path from a step on, changing over to another path where they first meet. Null when they
     * don't.
     */
    public Path join(int from, Path other) {
        Map<Pos, Integer> places = new HashMap<>();
        for (int i = 0; i < other.steps.size(); i++) {
            places.put(other.steps.get(i).pos(), i);
        }
        for (int i = from; i < steps.size(); i++) {
            Integer at = places.get(steps.get(i).pos());
            if (at != null) {
                List<Step> joined = new ArrayList<>(steps.subList(from, i + 1));
                joined.addAll(other.steps.subList(at + 1, other.steps.size()));
                return new Path(List.copyOf(joined), other.complete);
            }
        }
        return null;
    }

    /**
     * Looks for a step that was fine when the path was planned but is not any more, because lava or fire has got
     * there or the floor is gone.
     *
     * @param world the world as it is now
     * @param from  the step the player is on
     * @param count how many steps to check after that one
     * @return the first such step, or -1
     */
    public int broken(CellSource world, int from, int count) {
        for (int i = from + 1; i < steps.size() && i <= from + count; i++) {
            if (isBroken(world, steps.get(i - 1).pos(), steps.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isBroken(CellSource world, Pos from, Step step) {
        Pos p = step.pos();
        Cell feet = world.get(p.x(), p.y(), p.z());
        if (hurts(feet) || hurts(world.get(p.x(), p.y() + 1, p.z()))) {
            return true;
        }
        for (Pos c : step.clearance(from)) {
            Cell cell = world.get(c.x(), c.y(), c.z());
            if (hurts(cell) || !cell.passable() && !cell.door() && cell.loaded() && holdsBack(world, c)) {
                return true;
            }
        }
        if (step.move() == Move.DIAGONAL) {
            for (int h = 0; h <= 1; h++) {
                if (hurts(world.get(p.x(), p.y() + h, from.z())) || hurts(world.get(from.x(), p.y() + h, p.z()))) {
                    return true;
                }
            }
        }
        // These don't need a floor, or get one on the way.
        if (step.move().places() || step.move() == Move.CLIMB_UP || feet.water() || feet.climbable()) {
            return false;
        }
        Cell floor = world.get(p.x(), p.y() - 1, p.z());
        return floor.loaded() && (floor.danger() || floor.top() <= 0);
    }

    private static boolean hurts(Cell cell) {
        return cell.passable() && cell.danger();
    }

    /** Whether something harmful would flow in when this block is dug out. */
    private static boolean holdsBack(CellSource world, Pos p) {
        for (int[] d : SIDES) {
            if (hurts(world.get(p.x() + d[0], p.y(), p.z() + d[1]))) {
                return true;
            }
        }
        return hurts(world.get(p.x(), p.y() + 1, p.z()));
    }
}
