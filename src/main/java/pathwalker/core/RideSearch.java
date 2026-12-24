package pathwalker.core;

/**
 * Finds paths for a horse with the player on it. Times count as if it was as fast as the player, so that they fit the
 * estimates of the goals.
 */
public final class RideSearch extends Search {
    /** The deepest fall into water. */
    private static final int DIVE = 2;
    /** How far to go round for a gentle way into the water. A horse at a gallop may miss a ledge and fall deeper. */
    private static final double DIVING = 80;
    private static final double SQRT2 = Math.sqrt(2);
    private static final double STEPPING = 0.5;
    /** Getting into place, turning and the first moment of a charge. */
    private static final double READY = 8;
    /** Riding with one foot over an edge, for every block that is missing below. */
    private static final double EDGE = 3;

    private final Mount mount;
    private final Ride ride;
    /** Turns ticks on this horse into the time a player would count for the same distance. */
    private final double scale;

    public RideSearch(CellSource world, Pos start, Goal goal, Skills skills, int maxNodes, double greed) {
        super(world, start, goal, skills, maxNodes, greed);
        mount = skills.mount();
        ride = new Ride(this::cell, mount);
        scale = Costs.WALK / mount.pace();
    }

    @Override
    boolean isThere(Pos p) {
        for (int i = 0; i < 4; i++) {
            if (goal().reached(p.x() + (i & 1), p.y(), p.z() + (i >> 1))) {
                return true;
            }
        }
        return false;
    }

    /** When there is no way for the horse, the player can walk the last part. */
    @Override
    boolean endsAnywhere() {
        return true;
    }

    @Override
    void expand(int x, int y, int z) {
        double from = ride.level(x, y, z);
        boolean swimming = ride.isAfloat(x, y, z);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                boolean went = step(x, y, z, dx, dz, from);
                if (!went && !swimming && (dx == 0 || dz == 0)) {
                    Ride.Jump jump = ride.jump(x, y, z, dx, dz);
                    if (jump != null && !skills().refused().test(new Leap(new Pos(x, y, z), jump.to()))) {
                        Pos to = jump.to();
                        offer(to.x(), to.y(), to.z(), (READY + jump.charge() + jump.ticks()) * scale + danger(to.x(), to.y(), to.z()), Move.HURDLE);
                    }
                }
            }
        }
    }

    private boolean step(int x, int y, int z, int dx, int dz, double from) {
        int nx = x + dx, nz = z + dz;
        boolean corner = dx != 0 && dz != 0;
        if (ride.isFree(nx, y + 1, nz) && ride.canStand(nx, y + 1, nz) && ride.level(nx, y + 1, nz) - from <= Ride.STEP + 1e-6) {
            // Room for the rider's head on the way up.
            if (ride.isFree(x, y + 1, z) && (!corner || ride.isFree(nx, y + 1, z) && ride.isFree(x, y + 1, nz))) {
                go(nx, y + 1, nz, corner, STEPPING);
                return true;
            }
            return false;
        }
        if (!ride.isFree(nx, y, nz) || corner && !(ride.isFree(nx, y, z) && ride.isFree(x, y, nz))) {
            return false;
        }
        for (int n = 0; n <= mount.safeFall(); n++) {
            if (n > 0 && !ride.isFree(nx, y - n, nz)) {
                return false;
            }
            if (ride.canStand(nx, y - n, nz)) {
                // A horse that falls into deep water goes under, and that throws the rider off.
                if (ride.level(nx, y - n, nz) - from > Ride.STEP + 1e-6 || corner && n > 1 || n > DIVE && ride.isWet(nx, y - n, nz)) {
                    return false;
                }
                double falling = n == 0 ? 0 : Math.max(0, 6 + 0.55 * n - 2 * mount.pace()) * scale;
                go(nx, y - n, nz, corner, falling + (n > 1 && ride.isWet(nx, y - n, nz) ? DIVING : 0));
                return n <= 1;
            }
        }
        return false;
    }

    private void go(int x, int y, int z, boolean corner, double extra) {
        double ticks = (corner ? SQRT2 : 1) * (ride.isAfloat(x, y, z) ? mount.swimming()
                : ride.isWet(x, y, z) ? mount.swimming() / 2 : mount.pace() * ride.drag(x, y, z));
        int missing = ride.isAfloat(x, y, z) ? 0 : 4 - ride.support(x, y, z);
        offer(x, y, z, ticks * scale + extra + missing * EDGE + danger(x, y, z), Move.RIDE);
    }

    private double danger(int x, int y, int z) {
        for (int cx = x - 1; cx <= x + 2; cx++) {
            for (int cz = z - 1; cz <= z + 2; cz++) {
                if (cell(cx, y, cz).danger() || cell(cx, y - 1, cz).danger()) {
                    return Costs.NEAR_DANGER;
                }
            }
        }
        return 0;
    }
}
