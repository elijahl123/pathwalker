package pathwalker.core;

import java.util.Collections;
import java.util.List;
import java.util.Set;

public interface Goal {
    boolean reached(int x, int y, int z);

    /** Estimated ticks still needed from this position. */
    double estimate(int x, int y, int z);

    /** Where the goal is as seen from a position, to tell whether that area is loaded. */
    Pos place(Pos from);

    /** Whether the player must be able to breathe on arrival. */
    default boolean needsAir() {
        return false;
    }

    static double travel(double dx, double dy, double dz) {
        double ax = Math.abs(dx), az = Math.abs(dz);
        double flat = Math.max(ax, az) + (Math.sqrt(2) - 1) * Math.min(ax, az);
        return flat * Costs.WALK + (dy > 0 ? dy * Costs.JUMP : -dy * Costs.FALL);
    }

    /** Feet in exactly this block. */
    record At(Pos target) implements Goal {
        public Pos place(Pos from) {
            return target;
        }

        public boolean reached(int x, int y, int z) {
            return x == target.x() && y == target.y() && z == target.z();
        }

        public double estimate(int x, int y, int z) {
            return travel(target.x() - x, target.y() - y, target.z() - z);
        }
    }

    /** How high the ground is, or the water, where that is known. */
    interface Heights {
        /** The lowest free block above it. */
        int at(int x, int z);

        /** The same, but at the bottom of a ravine or hole the height of its edges. */
        default int around(int x, int z) {
            return Math.max(at(x, z), Math.max(Math.min(at(x - RIM, z), at(x + RIM, z)), Math.min(at(x, z - RIM), at(x, z + RIM))));
        }
    }

    /** Widest half of a ravine that does not count as the surface. */
    int RIM = 10;

    /** Out in the open, by preference on the side of the goal that comes after. */
    record Surface(Heights heights, Goal then) implements Goal {
        /** Climbing out usually takes digging or placing blocks. */
        private static final double CLIMB = 10;
        private static final double SIDEWAYS = 0.3;
        private static final int SLOPE = 3;

        public Pos place(Pos from) {
            return new Pos(from.x(), heights.at(from.x(), from.z()), from.z());
        }

        public boolean reached(int x, int y, int z) {
            return y >= heights.at(x, z) - 1 && y >= heights.around(x, z) - SLOPE;
        }

        public double estimate(int x, int y, int z) {
            return Math.max(0, heights.at(x, z) - 1 - y) * CLIMB + SIDEWAYS * then.estimate(x, y, z);
        }
    }

    /** On dry land close to a place there. */
    record Ashore(Pos landing) implements Goal {
        private static final int NEAR = 2;

        public Pos place(Pos from) {
            return landing;
        }

        public boolean reached(int x, int y, int z) {
            return Math.abs(x - landing.x()) <= NEAR && Math.abs(z - landing.z()) <= NEAR && y >= landing.y() - 1;
        }

        public boolean needsAir() {
            return true;
        }

        public double estimate(int x, int y, int z) {
            return travel(landing.x() - x, landing.y() - y, landing.z() - z);
        }
    }

    /** The nearest place to breathe. */
    record Air() implements Goal {
        public Pos place(Pos from) {
            return from;
        }

        public boolean reached(int x, int y, int z) {
            return true;
        }

        public boolean needsAir() {
            return true;
        }

        public double estimate(int x, int y, int z) {
            return 0;
        }
    }

    /** Whatever is reached first. */
    record First(List<Goal> goals) implements Goal {
        public First {
            goals = List.copyOf(goals);
            if (goals.isEmpty()) {
                throw new IllegalArgumentException("no goals");
            }
        }

        public Pos place(Pos from) {
            return goals.get(0).place(from);
        }

        public boolean reached(int x, int y, int z) {
            for (Goal g : goals) {
                if (g.reached(x, y, z)) {
                    return true;
                }
            }
            return false;
        }

        public double estimate(int x, int y, int z) {
            double best = Double.POSITIVE_INFINITY;
            for (Goal g : goals) {
                best = Math.min(best, g.estimate(x, y, z));
            }
            return best;
        }
    }

    /** Feet in any one of these blocks. */
    record AnyOf(List<Pos> targets) implements Goal {
        public AnyOf {
            targets = List.copyOf(targets);
            if (targets.isEmpty()) {
                throw new IllegalArgumentException("no targets");
            }
        }

        public Pos place(Pos from) {
            return targets.get(0);
        }

        public boolean reached(int x, int y, int z) {
            return targets.contains(new Pos(x, y, z));
        }

        public double estimate(int x, int y, int z) {
            double best = Double.POSITIVE_INFINITY;
            for (Pos t : targets) {
                best = Math.min(best, travel(t.x() - x, t.y() - y, t.z() - z));
            }
            return best;
        }
    }

    /** Any height at this column where the player can breathe. */
    record Column(int tx, int tz) implements Goal {
        public Pos place(Pos from) {
            return new Pos(tx, from.y(), tz);
        }

        public boolean reached(int x, int y, int z) {
            return x == tx && z == tz;
        }

        public boolean needsAir() {
            return true;
        }

        public double estimate(int x, int y, int z) {
            return travel(tx - x, 0, tz - z);
        }
    }

    /**
     * Anywhere in a box, both corners included.
     *
     * @param open for places under the open sky, of which only the lowest height that counts is known. The player must
     *             be able to breathe there.
     */
    record Within(Pos min, Pos max, boolean open) implements Goal {
        /** Every height from the lowest one that counts. */
        public static Within above(int minX, int minZ, int maxX, int maxZ, int floor) {
            return new Within(new Pos(minX, floor, minZ), new Pos(maxX, Integer.MAX_VALUE, maxZ), true);
        }

        public Pos place(Pos from) {
            return new Pos(Math.clamp(from.x(), min.x(), max.x()), Math.clamp(from.y(), min.y(), max.y()),
                    Math.clamp(from.z(), min.z(), max.z()));
        }

        public boolean reached(int x, int y, int z) {
            return x >= min.x() && x <= max.x() && y >= min.y() && y <= max.y() && z >= min.z() && z <= max.z();
        }

        public boolean needsAir() {
            return open;
        }

        public double estimate(int x, int y, int z) {
            return travel(Math.clamp(x, min.x(), max.x()) - x, Math.clamp(y, min.y(), max.y()) - y,
                    Math.clamp(z, min.z(), max.z()) - z);
        }
    }

    /** Within a radius of a position, for mobs and players. */
    record Near(Pos target, double radius) implements Goal {
        public Pos place(Pos from) {
            return target;
        }

        public boolean reached(int x, int y, int z) {
            double dx = x - target.x(), dy = y - target.y(), dz = z - target.z();
            return Math.abs(dy) <= 1 && dx * dx + dz * dz <= radius * radius;
        }

        public double estimate(int x, int y, int z) {
            return Math.max(0, travel(target.x() - x, target.y() - y, target.z() - z) - radius * Costs.WALK);
        }
    }

    /** Anywhere that is at least this far from a position. */
    record Away(Pos from, double radius) implements Goal {
        public Pos place(Pos position) {
            return position;
        }

        public boolean reached(int x, int y, int z) {
            return Math.hypot(x - from.x(), z - from.z()) >= radius;
        }

        public boolean needsAir() {
            return true;
        }

        public double estimate(int x, int y, int z) {
            return Math.max(0, radius - Math.hypot(x - from.x(), z - from.z())) * Costs.WALK;
        }
    }

    /** Close enough to pick up an item that lies here. */
    record PickUp(Pos item) implements Goal {
        public Pos place(Pos from) {
            return item;
        }

        public boolean reached(int x, int y, int z) {
            int dy = item.y() - y;
            return Math.abs(item.x() - x) + Math.abs(item.z() - z) <= 1 && dy >= 0 && dy <= 1;
        }

        public double estimate(int x, int y, int z) {
            int dy = item.y() - y;
            return Math.max(0, travel(item.x() - x, dy > 0 ? dy - 1 : dy, item.z() - z) - Costs.WALK);
        }
    }

    /**
     * Body touching any one of these blocks: beside it, on top of it, below it or inside it. The closest target
     * comes first.
     *
     * @param depths how far below each of them the feet may be, when there is nothing in between
     * @param avoid  places that turned out to be no good
     * @param over   whether the edge next to one, a block higher, is good as well, for what is out in the open
     */
    record Touching(List<Pos> targets, List<Integer> depths, Set<Pos> avoid, boolean over) implements Goal {
        /** Without looking for free space, the head has to touch it. */
        public static final int DEPTH = 2;

        public Touching(List<Pos> targets) {
            this(targets, Collections.nCopies(targets.size(), DEPTH), Set.of(), false);
        }

        public Touching {
            targets = List.copyOf(targets);
            depths = List.copyOf(depths);
            avoid = Set.copyOf(avoid);
            if (targets.isEmpty()) {
                throw new IllegalArgumentException("no targets");
            }
        }

        public Pos place(Pos from) {
            return targets.get(0);
        }

        public boolean reached(int x, int y, int z) {
            if (!avoid.isEmpty() && avoid.contains(new Pos(x, y, z))) {
                return false;
            }
            for (int i = 0; i < targets.size(); i++) {
                Pos t = targets.get(i);
                int side = Math.abs(t.x() - x) + Math.abs(t.z() - z);
                int dy = t.y() - y;
                if (side == 0 && dy >= -1 && dy <= depths.get(i) || side == 1 && (dy == 0 || dy == 1 || over && dy == -1)) {
                    return true;
                }
            }
            return false;
        }

        public double estimate(int x, int y, int z) {
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i < targets.size(); i++) {
                Pos t = targets.get(i);
                int depth = depths.get(i);
                int dx = Math.max(0, Math.abs(t.x() - x) - 1), dz = Math.max(0, Math.abs(t.z() - z) - 1);
                int dy = t.y() - y;
                int rest = dy > depth ? dy - depth : Math.min(dy + 1, 0);
                best = Math.min(best, travel(dx, rest, dz));
            }
            return best;
        }
    }
}
