package pathwalker.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The way out of lava, fire, powder snow and the like. No path ever leads into those, so the usual search knows no
 * steps through them either, but a blow, a slip or a flow can put the player there.
 */
public final class Refuge {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** What a block is like. */
    public interface Cells {
        Cell at(int x, int y, int z);
    }

    private Refuge() { }

    /** Whether standing here, with the feet in this block, hurts or traps the player. */
    public static boolean isBad(Cells cells, Pos p) {
        Cell feet = cells.at(p.x(), p.y(), p.z()), head = cells.at(p.x(), p.y() + 1, p.z()), floor = cells.at(p.x(), p.y() - 1, p.z());
        return feet.passable() && feet.danger() || head.passable() && head.danger() || floor.danger() && !feet.water();
    }

    /** Whether the player can stay here without harm. */
    public static boolean isSafe(Cells cells, Pos p) {
        Cell feet = cells.at(p.x(), p.y(), p.z()), head = cells.at(p.x(), p.y() + 1, p.z()), floor = cells.at(p.x(), p.y() - 1, p.z());
        return fits(feet) && !feet.danger() && fits(head) && !head.danger()
                && (feet.water() || feet.climbable() || floor.top() > 0 && !floor.danger());
    }

    private static boolean fits(Cell c) {
        return c.passable() && c.loaded();
    }

    /**
     * The shortest way from a bad place to a safe one, through whatever the player's body fits through: sideways, up and
     * down as in a liquid, and up onto a block at the side.
     *
     * @param reach how many blocks away to look at most
     * @return the places to pass after the start, the safe one last. Empty when there is none
     */
    public static List<Pos> way(Cells cells, Pos start, int reach) {
        Map<Pos, Pos> from = new HashMap<>();
        ArrayDeque<Pos> open = new ArrayDeque<>();
        from.put(start, start);
        open.add(start);
        while (!open.isEmpty()) {
            Pos p = open.remove();
            if (!p.equals(start) && isSafe(cells, p)) {
                List<Pos> way = new ArrayList<>();
                for (Pos q = p; !q.equals(start); q = from.get(q)) {
                    way.add(q);
                }
                Collections.reverse(way);
                return way;
            }
            boolean headroom = fits(cells.at(p.x(), p.y() + 2, p.z()));
            for (int[] d : SIDES) {
                int x = p.x() + d[0], z = p.z() + d[1];
                Cell under = cells.at(x, p.y() - 1, z);
                boolean held = swims(cells.at(x, p.y(), z)) || swims(under) || under.top() > 0;
                if (held && fits(cells.at(x, p.y(), z)) && fits(cells.at(x, p.y() + 1, z))) {
                    offer(from, open, start, reach, p, new Pos(x, p.y(), z));
                } else if (headroom && cells.at(x, p.y(), z).top() > 0 && fits(cells.at(x, p.y() + 1, z)) && fits(cells.at(x, p.y() + 2, z))) {
                    // Out over the edge, as from water.
                    offer(from, open, start, reach, p, new Pos(x, p.y() + 1, z));
                }
            }
            if (headroom && swims(cells.at(p.x(), p.y(), p.z()))) {
                offer(from, open, start, reach, p, new Pos(p.x(), p.y() + 1, p.z()));
            }
            if (fits(cells.at(p.x(), p.y() - 1, p.z()))) {
                offer(from, open, start, reach, p, new Pos(p.x(), p.y() - 1, p.z()));
            }
        }
        return List.of();
    }

    /** Whether the player can rise in it by holding the jump key: water and lava, not fire or a web. */
    private static boolean swims(Cell c) {
        return c.water() || c.equals(Cell.LAVA);
    }

    private static void offer(Map<Pos, Pos> from, ArrayDeque<Pos> open, Pos start, int reach, Pos p, Pos next) {
        if (Math.abs(next.x() - start.x()) <= reach && Math.abs(next.y() - start.y()) <= reach && Math.abs(next.z() - start.z()) <= reach
                && from.putIfAbsent(next, p) == null) {
            open.add(next);
        }
    }
}
