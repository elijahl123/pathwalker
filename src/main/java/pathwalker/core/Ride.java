package pathwalker.core;

/**
 * Where a horse with a rider fits, and what it can jump. A horse is nearly one and a half blocks wide, so it stands
 * in the middle of two by two blocks. Its position is that of the one with the lowest x and z.
 */
public final class Ride {
    /** A bit more than half the width of a horse. */
    public static final double HALF = 0.7;
    /** The highest step it takes without a jump. */
    static final double STEP = 1;
    /** Fences and walls stick out of their block. A player doesn't walk on them, but a horse can rest there. */
    private static final double FENCE = 1.5;
    /** From its feet to the top of the rider's head. */
    private static final double HEIGHT = 2.7;
    /** The horse alone. Nothing stops the rider's head, it just ends up inside of the blocks. */
    private static final double BODY = 1.6;
    /** How far from the middle of the landing place a jump may come down. */
    private static final double OFF = 0.6;
    /** How far from the middle a jump may begin. */
    private static final double TAKE_OFF = 0.25;
    private static final int FURTHEST = 9;
    private static final int DEEPEST = 4;

    /** A jump straight ahead: how long to charge for it and how long it takes. */
    public record Jump(Pos to, int charge, int ticks) { }

    private final CellSource world;
    private final Mount mount;

    public Ride(CellSource world, Mount mount) {
        this.world = world;
        this.mount = mount;
    }

    /** Whether there is room for the horse and the rider here, whatever is below. */
    public boolean isFree(int x, int y, int z) {
        for (int i = 0; i < 4; i++) {
            for (int h = 0; h < 3; h++) {
                if (!isOpen(x + (i & 1), y + h, z + (i >> 1))) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isOpen(int x, int y, int z) {
        Cell c = world.get(x, y, z);
        return c.passable() && !c.danger();
    }

    /** Whether the horse can be here, on the ground or swimming. */
    public boolean canStand(int x, int y, int z) {
        return isFree(x, y, z) && (isAfloat(x, y, z) || floor(x, y, z) > 0);
    }

    /** Whether this is the surface of water without ground to stand on. */
    public boolean isAfloat(int x, int y, int z) {
        boolean water = false;
        for (int i = 0; i < 4; i++) {
            int cx = x + (i & 1), cz = z + (i >> 1);
            Cell c = world.get(cx, y, cz), below = world.get(cx, y - 1, cz);
            if (top(below) > 0 || world.get(cx, y + 1, cz).water()) {
                return false;
            }
            water |= c.water();
        }
        return water && mount.swims();
    }

    /** Whether the horse gets its feet wet, which slows it down. */
    boolean isWet(int x, int y, int z) {
        for (int i = 0; i < 4; i++) {
            if (world.get(x + (i & 1), y, z + (i >> 1)).water()) {
                return true;
            }
        }
        return false;
    }

    /** How high the ground is within the block below, or 0 when there is none or it isn't safe. */
    double floor(int x, int y, int z) {
        double top = 0;
        for (int i = 0; i < 4; i++) {
            int cx = x + (i & 1), cz = z + (i >> 1);
            Cell below = world.get(cx, y - 1, cz);
            if (below.danger() || world.get(cx, y + 1, cz).water()) {
                return 0;
            }
            top = Math.max(top, top(below));
        }
        return top;
    }

    /** The height of what carries the horse in a block, or 0. */
    private static double top(Cell c) {
        return c.top() > 0 ? c.top() : c.passable() || c.danger() || c.door() || !c.loaded() ? 0 : FENCE;
    }

    /** How many of the four blocks below are solid ground. */
    int support(int x, int y, int z) {
        int count = 0;
        for (int i = 0; i < 4; i++) {
            count += world.get(x + (i & 1), y - 1, z + (i >> 1)).top() > 0 ? 1 : 0;
        }
        return count;
    }

    /** The height of the horse's feet when it stands or swims here. */
    double level(int x, int y, int z) {
        double floor = floor(x, y, z);
        return floor > 0 ? y - 1 + floor : y + 0.45;
    }

    /** How many times as long as usual it takes to walk here. */
    double drag(int x, int y, int z) {
        double drag = 1;
        for (int i = 0; i < 4; i++) {
            drag = Math.max(drag, world.get(x + (i & 1), y - 1, z + (i >> 1)).drag());
        }
        return drag;
    }

    /** The nearest place in one of the four directions that can only be reached by jumping, or null. */
    Jump jump(int x, int y, int z, int dx, int dz) {
        double from = level(x, y, z);
        int highest = (int) Math.floor(highest() + 1e-6);
        if (!canTakeOff(x, y, z)) {
            return null;
        }
        for (int d = 1; d <= FURTHEST; d++) {
            for (int dy = highest; dy >= -DEEPEST; dy--) {
                int nx = x + d * dx, ny = y + dy, nz = z + d * dz;
                if (!canStand(nx, ny, nz) || isWet(nx, ny, nz)) {
                    continue;
                }
                Jump jump = jump(new Pos(x, y, z), new Pos(nx, ny, nz), from);
                if (jump != null) {
                    return jump;
                }
            }
        }
        return null;
    }

    private boolean canTakeOff(int x, int y, int z) {
        return floor(x, y, z) > 0 && !isWet(x, y, z) && drag(x, y, z) == 1 && isOpen(x, y + 3, z) && isOpen(x + 1, y + 3, z)
                && isOpen(x, y + 3, z + 1) && isOpen(x + 1, y + 3, z + 1);
    }

    private double highest() {
        double high = 0;
        for (double up = mount.power() + mount.boost(); up > 0; up = (up - 0.08) * 0.98) {
            high += up;
        }
        return high;
    }

    /** The weakest jump that gets from one place to another in a straight line, or null when none does. */
    public Jump jump(Pos from, Pos to) {
        return jump(from, to, level(from.x(), from.y(), from.z()));
    }

    private Jump jump(Pos from, Pos to, double start) {
        double rise = level(to.x(), to.y(), to.z()) - start;
        for (int charge : Mount.CHARGES) {
            int ticks = fly(from, to, start, rise, charge, 0);
            // It has to work from a bit further forwards or back as well.
            if (ticks > 0 && fly(from, to, start, rise, charge, TAKE_OFF) > 0 && fly(from, to, start, rise, charge, -TAKE_OFF) > 0) {
                return new Jump(to, charge, ticks);
            }
        }
        return null;
    }

    /** How long this jump takes, or 0 when it doesn't get there or falls too deep. */
    private int fly(Pos from, Pos to, double start, double rise, int charge, double ahead) {
        int dx = Integer.signum(to.x() - from.x()), dz = Integer.signum(to.z() - from.z());
        int distance = Math.abs(to.x() - from.x()) + Math.abs(to.z() - from.z());
        Mount.Flight flight = new Mount.Flight(mount, charge);
        flight.along = ahead;
        double top = 0;
        while (flight.ticks < 100) {
            flight.push(flight.fallsShort(distance, rise));
            boolean falling = flight.upwards < 0;
            flight.rise();
            top = Math.max(top, flight.height);
            if (falling && flight.height <= rise) {
                return Math.abs(flight.along - distance) <= OFF && !hits(from, dx, dz, flight.along, start + rise + 0.01, HEIGHT)
                        && top - rise <= mount.safeFall() ? flight.ticks : 0;
            }
            if (hits(from, dx, dz, flight.along, start + flight.height, HEIGHT)) {
                return 0;
            }
            double next = flight.along + flight.forwards;
            boolean blocked = hits(from, dx, dz, next, start + flight.height, BODY);
            // As long as it is on the ground, the horse rather goes on below something than up in front of it.
            if (blocked && flight.ticks == 0 && !(hits(from, dx, dz, next, start, BODY) && hits(from, dx, dz, next, start + STEP, BODY))) {
                return 0;
            }
            flight.glide(blocked);
        }
        return 0;
    }

    /** Whether the horse or its rider touches something so far along a straight line. */
    private boolean hits(Pos from, int dx, int dz, double along, double bottom, double height) {
        int first = (int) Math.floor(along - HALF), last = (int) Math.floor(along + HALF);
        int low = (int) Math.floor(bottom) - 1, high = (int) Math.floor(bottom + height);
        for (int i = first; i <= last; i++) {
            // The middle of the horse is the edge between two blocks.
            int ahead = dx + dz > 0 ? i + 1 : -i;
            for (int side = 0; side <= 1; side++) {
                int x = from.x() + (dx != 0 ? ahead : side), z = from.z() + (dz != 0 ? ahead : side);
                for (int y = low; y <= high; y++) {
                    Cell c = world.get(x, y, z);
                    double top = c.passable() ? c.danger() ? 1 : 0 : c.top() > 0 ? Math.max(1, c.top()) : FENCE;
                    if (top > 0 && y + top > bottom + 1e-6 && (y > low || top > 1 || c.danger())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * The height at which the horse gets somewhere without a jump, coming from a height near by, or a very low number
     * when it can't be there.
     *
     * @param x the middle of the horse
     * @param z the middle of the horse
     */
    public int walk(double x, int y, double z) {
        double wide = HALF + 0.1;
        int x1 = (int) Math.floor(x - wide), x2 = (int) Math.floor(x + wide);
        int z1 = (int) Math.floor(z - wide), z2 = (int) Math.floor(z + wide);
        for (int at = y + 1; at >= y - 1; at--) {
            boolean fits = true, held = false;
            for (int cx = x1; cx <= x2 && fits; cx++) {
                for (int cz = z1; cz <= z2 && fits; cz++) {
                    Cell below = world.get(cx, at - 1, cz);
                    // Water and gaps are for the steps of the path itself.
                    fits = isOpen(cx, at, cz) && isOpen(cx, at + 1, cz) && isOpen(cx, at + 2, cz) && !below.danger()
                            && !world.get(cx, at, cz).water() && (below.top() > 0 && below.top() <= 1 || world.get(cx, at - 2, cz).top() == 1);
                    held |= below.top() > 0;
                }
            }
            if (fits && held) {
                return at;
            }
        }
        return Integer.MIN_VALUE;
    }
}
