package pathwalker.core;

import java.util.ArrayList;
import java.util.List;

/** One position on a path and the move that reaches it. */
public record Step(Pos pos, Move move) {
    /**
     * The blocks that must be clear before making this move from {@code from}, in the order to clear them.
     * Apart from a plant blocking the view of one of these, they are the only blocks the mod breaks.
     */
    public List<Pos> clearance(Pos from) {
        List<Pos> out = new ArrayList<>();
        int x = pos.x(), y = pos.y(), z = pos.z();
        switch (move) {
            case START, DIAGONAL, LEAP, RIDE, HURDLE -> { }
            case WALK, BRIDGE -> {
                out.add(new Pos(x, y + 1, z));
                out.add(new Pos(x, y, z));
            }
            case UP -> {
                out.add(new Pos(from.x(), from.y() + 2, from.z()));
                out.add(new Pos(x, y + 1, z));
                out.add(new Pos(x, y, z));
            }
            case DROP -> {
                for (int cy = from.y() + 1; cy >= from.y() - 1; cy--) {
                    out.add(new Pos(x, cy, z));
                }
            }
            case DIG_DOWN -> out.add(new Pos(x, from.y() - 1, z));
            case SWIM_UP, CLIMB_UP, PILLAR -> out.add(new Pos(x, y + 1, z));
            case SWIM_DOWN, CLIMB_DOWN -> out.add(new Pos(x, y, z));
        }
        return out;
    }
}
