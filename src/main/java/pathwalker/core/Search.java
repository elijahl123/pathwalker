package pathwalker.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * A* over standing positions. Call {@link #advance} repeatedly, so that the work can be spread over time or stopped.
 */
public class Search {
    public enum Status { RUNNING, FOUND, NO_PATH, LIMIT }

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] CORNERS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final double INF = Double.POSITIVE_INFINITY;
    private static final double MAX_JUMP = 1.2;
    /** From how high up a fall does no harm worth a detour. */
    private static final int HARMLESS_FALL = 5;
    private static final int MAX_LONG_FALL = 100;
    /** Widest leap in blocks, by how much lower the landing is, starting with one block higher. */
    private static final double[] REACH = {4.15, 5.01, 5.55, 5.85, 6.45};
    private static final int WIDEST = 6;
    /** The columns that a leap passes, by how far it goes. */
    private static final int[][][] PASSED = passed();
    /** Part of that reach comes from jumping just past the edge, which is not safe over lava. */
    private static final double LATE = 0.4;
    private static final double MIN_PROGRESS = 3 * Costs.WALK;
    /** Further than this, jumps onto ground one block lower are left out where the ground just goes down. */
    private static final double DOWNHILL = 3.1;
    /** How far below the player and how close by a goal is that counts as right below. */
    private static final int DEPTH = 3;
    private static final int BELOW = 24;
    /** How far water spreads on level ground. */
    private static final int SPREAD = 7;
    /** Added to that when it is over the player's head and not only at the feet. */
    private static final int OVERHEAD = 16;
    /** How far back to look for a dug block that a later step would need to stand on. */
    private static final int DUG_MEMORY = 24;

    private final CellSource world;
    private final Goal goal;
    private final Skills skills;
    private final int maxNodes;
    private final double greed;
    private final Columns columns;
    private final double shortestCrossing;

    private final LongIntMap index = new LongIntMap();
    /** The same for places that are under water once the way there has been dug, which are no good to go on digging from. */
    private final LongIntMap flooded = new LongIntMap();
    private long[] keys = new long[1024];
    private double[] g = new double[1024];
    private double[] f = new double[1024];
    private double[] submerged = new double[1024];
    /** How much further water that comes in where the path digs would spread from each position, or 0 where it stays dry. */
    private byte[] flood = new byte[1024];
    /** How far each position is across open water, or 0. */
    private float[] afloat = new float[1024];
    private int[] parent = new int[1024];
    private int[] placed = new int[1024];
    private Move[] moves = new Move[1024];
    private int[] heapSlot = new int[1024];
    private int nodes;
    private int[] heap = new int[1024];
    private int heapSize;

    private final double breakExtra;
    private double digFactor = 1;
    /** Whether the player's head is under water at the current position. */
    private boolean diving;
    /** Whether the player is in water there, so that no more of it can come in. */
    private boolean wading;
    private int current;
    private int closest;
    private double closestEstimate;
    private final double startEstimate;
    private final Pos goalPlace;
    private final boolean dryStart;
    private boolean sawUnloaded;
    private boolean atEdge;
    private final boolean goalUnloaded;
    private int expanded;
    private Status status = Status.RUNNING;

    /**
     * @param maxNodes how many positions to look at before settling for a partial path
     * @param greed    1 finds the fastest path. More looks at fewer positions, and the path may take up to that many
     *                 times as long.
     */
    public Search(CellSource world, Pos start, Goal goal, Skills skills, int maxNodes, double greed) {
        this.world = world;
        this.goal = goal;
        this.skills = skills;
        this.maxNodes = maxNodes;
        this.greed = greed;
        breakExtra = Costs.BREAK_EXTRA - (skills.pause() ? 0 : Costs.BREAK_PAUSE);
        columns = new Columns(world);
        shortestCrossing = shortestCrossing(skills.parkour());
        Pos place = goal.place(start);
        goalPlace = place;
        dryStart = !world.get(start.x(), start.y(), start.z()).water();
        goalUnloaded = !world.get(place.x(), place.y(), place.z()).loaded();
        startEstimate = goal.estimate(start.x(), start.y(), start.z());
        closestEstimate = startEstimate;
        current = -1;
        offer(start.x(), start.y(), start.z(), 0, Move.START);
    }

    /** The search that suits these skills. */
    public static Search create(CellSource world, Pos start, Goal goal, Skills skills, int maxNodes, double greed) {
        return skills.mount() == null ? new Search(world, start, goal, skills, maxNodes, greed)
                : new RideSearch(world, start, goal, skills, maxNodes, greed);
    }

    Goal goal() {
        return goal;
    }

    Skills skills() {
        return skills;
    }

    /** Whether the goal is reached at this position. */
    boolean isThere(Pos p) {
        return goal.reached(p.x(), p.y(), p.z()) && !(goal.needsAir() && isUnder(p));
    }

    private boolean isUnder(Pos p) {
        return cell(p.x(), p.y() + 1, p.z()).water() || flood[current] > OVERHEAD;
    }

    /** Whether the way to the closest point is of use even when nothing better can be found. */
    boolean endsAnywhere() {
        return false;
    }

    public Status status() {
        return status;
    }

    /** Whether the search came up against chunks that are not loaded. */
    public boolean sawUnloaded() {
        return sawUnloaded;
    }

    /** Whether the goal itself was outside the loaded chunks. */
    public boolean isGoalUnloaded() {
        return goalUnloaded;
    }

    public int maxNodes() {
        return maxNodes;
    }

    public int expanded() {
        return expanded;
    }

    /** Runs until finished or until about this much time has passed. */
    public Status advance(long nanos) {
        long begin = System.nanoTime();
        while (status == Status.RUNNING) {
            if ((expanded & 15) == 15 && System.nanoTime() - begin > nanos) {
                expandNext();
                break;
            }
            expandNext();
        }
        return status;
    }

    /** The way to the closest point so far, while still searching. Null when that is no real progress. */
    public Path preview() {
        return startEstimate - closestEstimate >= MIN_PROGRESS ? build(closest, false) : null;
    }

    /**
     * The full path when found. After {@code LIMIT}, or when loaded chunks ran out, the path to the closest
     * point found if that is real progress. Otherwise null.
     */
    public Path path() {
        if (status == Status.FOUND) {
            return build(current, true);
        }
        boolean usable = status == Status.LIMIT || status == Status.NO_PATH && (sawUnloaded || endsAnywhere());
        if (usable && startEstimate - closestEstimate >= MIN_PROGRESS) {
            return build(closest, false);
        }
        return null;
    }

    /** About how many ticks the way takes, or infinite when none was found. */
    public double cost() {
        return status == Status.FOUND ? g[current] : INF;
    }

    private Path build(int node, boolean complete) {
        List<Step> steps = new ArrayList<>();
        for (int n = node; n >= 0; n = parent[n]) {
            steps.add(new Step(Pos.unpack(keys[n]), moves[n]));
        }
        Collections.reverse(steps);
        return new Path(List.copyOf(steps), complete);
    }

    private void expandNext() {
        if (heapSize == 0) {
            status = Status.NO_PATH;
            return;
        }
        if (expanded >= maxNodes) {
            status = Status.LIMIT;
            return;
        }
        current = pop();
        expanded++;
        Pos p = Pos.unpack(keys[current]);
        if (isThere(p)) {
            status = Status.FOUND;
            return;
        }
        double estimate = goal.estimate(p.x(), p.y(), p.z());
        // A path that stops short must not leave the player out on a ledge with no blocks left, or without air.
        if (estimate < closestEstimate && !moves[current].places() && !isAboveInWater(p)
                && (submerged[current] == 0 || skills.maxSubmerged() == INF)) {
            closestEstimate = estimate;
            closest = current;
        }
        atEdge = false;
        expand(p.x(), p.y(), p.z());
        if (atEdge && goalUnloaded && startEstimate - estimate >= MIN_PROGRESS) {
            // The goal lies beyond the loaded area. This is the best way to its edge, so go there and look again.
            closest = current;
            status = Status.LIMIT;
        }
    }

    /**
     * Whether this is out on the water with the goal below its ground. That is close to it in a straight line, but no
     * place to dig from for someone who is on land.
     */
    private boolean isAboveInWater(Pos p) {
        return dryStart && goalPlace.y() < p.y() - DEPTH && Math.abs(goalPlace.x() - p.x()) + Math.abs(goalPlace.z() - p.z()) < BELOW
                && cell(p.x(), p.y(), p.z()).water() && !cell(goalPlace.x(), goalPlace.y(), goalPlace.z()).water();
    }

    void expand(int x, int y, int z) {
        Cell feet = cell(x, y, z);
        double top = moves[current].places() ? 1 : cell(x, y - 1, z).top();
        boolean swimming = feet.water();
        wading = swimming;
        diving = skills.maxSubmerged() < INF && (cell(x, y + 1, z).water() || flood[current] > OVERHEAD);
        digFactor = (cell(x, y + 1, z).water() || flood[current] > OVERHEAD ? Costs.SLOW_DIGGING : 1) * (top > 0 ? 1 : Costs.SLOW_DIGGING);

        for (int[] d : SIDES) {
            int nx = x + d[0], nz = z + d[1];
            double body = clear(nx, y, nz) + clear(nx, y + 1, nz);
            if (body < INF) {
                if (supported(nx, y, nz)) {
                    offer(nx, y, nz, body + ground(nx, y, nz), Move.WALK);
                } else if (!swimming && !cell(x, y - 1, z).climbable() && canPlace(x, y, z, top, nx, y, nz) && world.canPlace(nx, y - 1, nz)) {
                    offer(nx, y, nz, body + Costs.BRIDGE + nearDanger(nx, y, nz), Move.BRIDGE);
                }
                drop(x, y, z, nx, nz, body);
            }
            up(x, y, z, nx, nz, swimming, top);
            leaps(x, y, z, d, top);
        }
        for (int[] d : CORNERS) {
            int nx = x + d[0], nz = z + d[1];
            if (open(nx, y, z) && open(nx, y + 1, z) && open(x, y, nz) && open(x, y + 1, nz)
                    && open(nx, y, nz) && open(nx, y + 1, nz) && supported(nx, y, nz)
                    && (!isHanging(x, y, z) && !isHanging(nx, y, nz) || supported(nx, y, z) && supported(x, y, nz))) {
                offer(nx, y, nz, ground(nx, y, nz) * Math.sqrt(2), Move.DIAGONAL);
            }
        }
        vertical(x, y, z, feet);
    }

    private void up(int x, int y, int z, int nx, int nz, boolean swimming, double top) {
        boolean surface = swimming && !cell(x, y + 1, z).water();
        double from = surface ? 1 : top;
        Cell floor = cell(nx, y, nz);
        // Between two columns of scaffolding, climbing first is the only way that works.
        boolean inside = isScaffolding(cell(x, y, z)) || isScaffolding(cell(nx, y + 1, nz));
        if (inside || from <= 0 || floor.top() <= 0 || floor.danger() || 1 + floor.top() - from > MAX_JUMP) {
            return;
        }
        double cost = clear(x, y + 2, z) + clear(nx, y + 1, nz) + clear(nx, y + 2, nz);
        if (cost < INF) {
            offer(nx, y + 1, nz, cost + ground(nx, y + 1, nz) + Costs.JUMP, Move.UP);
        }
    }

    private static boolean isScaffolding(Cell c) {
        return c.climbable() && c.top() > 0;
    }

    private void drop(int x, int y, int z, int nx, int nz, double body) {
        double first = clear(nx, y - 1, nz);
        if (first < INF && cell(nx, y, nz).water() && cell(nx, y - 1, nz).water()) {
            // Diving forwards. Nobody falls in water.
            offer(nx, y - 1, nz, body + first + 2 * Costs.WATER + Costs.SUBMERGED + nearDanger(nx, y - 1, nz), Move.DROP);
        } else if (first < INF) {
            land(nx, y, nz, body + first + Costs.WALK, Move.DROP);
        }
    }

    /** Falls down a column whose first block below {@code y} is already known to be clear or cleared. */
    private void land(int x, int y, int z, double cost, Move move) {
        for (int n = 1; n <= MAX_LONG_FALL; n++) {
            Cell c = cell(x, y - n, z);
            if (n > 1 && !(c.passable() && !c.danger()) || isScaffolding(c)) {
                // The top of scaffolding is a floor for whoever comes from above.
                return;
            }
            Cell below = cell(x, y - n - 1, z);
            if (c.water() || c.climbable() && n <= skills.maxFall() || below.top() > 0) {
                boolean bucket = !c.water() && n > skills.maxFall();
                if (!c.water() && below.danger() || bucket && !(skills.bucket() && world.canPour(x, y - n, z))) {
                    return;
                }
                offer(x, y - n, z, cost + fall(n) + (bucket ? Costs.BUCKET : 0) + (!c.water() && below.soft() ? Costs.TRAMPLING : 0)
                        + nearDanger(x, y - n, z), move);
                return;
            }
        }
    }

    /** Jumps that start by crossing the edge on one side of the block. */
    private void leaps(int x, int y, int z, int[] d, double top) {
        if (top < Columns.LANDING || cell(x, y, z).water() || cell(x, y, z).climbable() || cell(x + d[0], y - 1, z + d[1]).top() > 0
                || !open(x, y + 2, z) || !columns.isFree(x + d[0], y, z + d[1])) {
            return;
        }
        if (!skills.parkour()) {
            leap(x, y, z, 2 * d[0], 0, 2 * d[1]);
            return;
        }
        // The highest point of a jump is over a block up, which counts towards the damage.
        int lowest = Math.max(2 - REACH.length, Math.min(0, 2 - skills.maxFall()));
        // Running down such a slope is about as fast, and there are a great many of these jumps to look at.
        boolean downhill = columns.landings(x + d[0], y - 2, z + d[1], 1) != 0;
        for (int along = 2; along <= WIDEST; along++) {
            for (int across = -along; across <= along; across++) {
                int dx = along * d[0] + across * d[1], dz = along * d[1] + across * d[0];
                int found = columns.landings(x + dx, y, z + dz, 2 - lowest);
                if (found == 0) {
                    continue;
                }
                double distance = Math.sqrt(along * along + across * across);
                if (downhill && distance > DOWNHILL) {
                    found &= ~4;
                }
                for (int dy = 1; dy >= lowest; dy--) {
                    if ((found >> 1 - dy & 1) != 0 && distance <= REACH[1 - dy]) {
                        leap(x, y, z, dx, dy, dz);
                    }
                }
            }
        }
        if (columns.sawUnloaded()) {
            sawUnloaded = true;
            atEdge = true;
        }
    }

    private void leap(int x, int y, int z, int dx, int dy, int dz) {
        int nx = x + dx, ny = y + dy, nz = z + dz;
        Cell landing = cell(nx, ny - 1, nz);
        if (landing.top() < Columns.LANDING || landing.danger() || !open(nx, ny, nz) || !open(nx, ny + 1, nz)
                || skills.refused().test(new Leap(new Pos(x, y, z), new Pos(nx, ny, nz)))) {
            return;
        }
        double distance = Math.sqrt(dx * dx + dz * dz);
        boolean risky = false;
        int[] passed = PASSED[dx + WIDEST][dz + WIDEST];
        for (int i = 0; i < passed.length; i += 2) {
            int cx = x + passed[i], cz = z + passed[i + 1];
            boolean target = cx == nx && cz == nz;
            if (!(target && dy > 0) && !columns.isFree(cx, y, cz) || dy < 0 && !target && !open(cx, y - 1, cz)) {
                return;
            }
            risky |= columns.hasDanger(cx, y - 1, cz, 4);
        }
        if (risky && (!skills.parkour() || distance > REACH[1 - dy] - LATE)) {
            return;
        }
        offer(nx, ny, nz, distance * Costs.WALK + Costs.LEAP + (dy > 0 ? Costs.JUMP : 0)
                + (landing.soft() ? Costs.TRAMPLING : 0) + (risky ? Costs.NEAR_DANGER : nearDanger(nx, ny, nz)), Move.LEAP);
    }

    private static int[][][] passed() {
        int[][][] all = new int[2 * WIDEST + 1][2 * WIDEST + 1][];
        for (int dx = -WIDEST; dx <= WIDEST; dx++) {
            for (int dz = -WIDEST; dz <= WIDEST; dz++) {
                all[dx + WIDEST][dz + WIDEST] = passed(dx, dz);
            }
        }
        return all;
    }

    /** The columns that the player's body touches on a straight line from the middle of a block, without that block. */
    private static int[] passed(int dx, int dz) {
        Set<Pos> found = new LinkedHashSet<>();
        int samples = (int) Math.ceil(Math.hypot(dx, dz) * 4);
        for (int i = 1; i <= samples; i++) {
            double x = 0.5 + dx * (double) i / samples, z = 0.5 + dz * (double) i / samples;
            for (int corner = 0; corner < 4; corner++) {
                found.add(new Pos((int) Math.floor(x + (corner < 2 ? -0.31 : 0.31)), 0,
                        (int) Math.floor(z + (corner % 2 == 0 ? -0.31 : 0.31))));
            }
        }
        found.remove(new Pos(0, 0, 0));
        return found.stream().flatMapToInt(p -> IntStream.of(p.x(), p.z())).toArray();
    }

    private void vertical(int x, int y, int z, Cell feet) {
        Cell above = cell(x, y + 1, z), below = cell(x, y - 1, z);
        double head = clear(x, y + 2, z);
        if (feet.water() && above.water() && head < INF) {
            offer(x, y + 1, z, head + Costs.WATER, Move.SWIM_UP);
        }
        if (feet.climbable() && above.passable() && !above.danger() && head < INF) {
            offer(x, y + 1, z, head + Costs.CLIMB, Move.CLIMB_UP);
        }
        if (head < INF && !feet.water() && canPlace(x, y, z, moves[current].places() ? 1 : below.top(), x, y + 1, z)
                && above.passable() && world.canPlace(x, y, z)) {
            offer(x, y + 1, z, head + Costs.PILLAR + nearDanger(x, y + 1, z), Move.PILLAR);
        }
        if (below.water()) {
            offer(x, y - 1, z, Costs.WATER, Move.SWIM_DOWN);
        } else if (below.climbable()) {
            offer(x, y - 1, z, Costs.CLIMB, Move.CLIMB_DOWN);
        } else if (!below.passable() && !below.door()) {
            double dig = clear(x, y - 1, z);
            // Vines that hang from this block go with it, so there is nothing to hold on to.
            if (dig < INF && !cell(x, y - 2, z).climbable()) {
                land(x, y, z, dig, Move.DIG_DOWN);
            }
        }
    }

    /** Whether the player has a block left to place against the full one they stand on. */
    private boolean canPlace(int x, int y, int z, double top, int nx, int ny, int nz) {
        return top == 1 && placed[current] < skills.blocks()
                && !skills.refused().test(new Leap(new Pos(x, y, z), new Pos(nx, ny, nz)));
    }

    /** A fall speeds up, so its second half takes less time than its first. */
    private static double fall(int blocks) {
        return Math.min(blocks * Costs.FALL, 6 + 0.55 * blocks);
    }

    private boolean supported(int x, int y, int z) {
        Cell c = cell(x, y, z), below = cell(x, y - 1, z);
        return c.water() || c.climbable() || below.top() > 0 && !below.danger();
    }

    /** Whether only a ladder or a vine keeps the player from falling here. Past its corner there is nothing to hold on to. */
    private boolean isHanging(int x, int y, int z) {
        Cell c = cell(x, y, z);
        return c.climbable() && !c.water() && c.top() <= 0 && cell(x, y - 1, z).top() <= 0;
    }

    private double ground(int x, int y, int z) {
        // Under water, count on the slow way, so that the player's air is sure to last.
        boolean deep = skills.parkour() && cell(x, y - 1, z).water() && !cell(x, y + 1, z).water();
        double cost = !cell(x, y, z).water() ? Costs.WALK * cell(x, y - 1, z).drag() : deep ? Costs.SWIM : Costs.WATER;
        if (cell(x, y + 1, z).water()) {
            cost += Costs.SUBMERGED;
        } else if (skills.boat() && afloat[current] >= shortestCrossing && isOpenWater(world, x, y, z)) {
            // Up to there it takes as long as swimming would, counting the time to get the boat out and pack it up.
            return Costs.BOAT;
        }
        return cost + nearDanger(x, y, z);
    }

    private static boolean isFlat(Move move) {
        return move == Move.WALK || move == Move.DIAGONAL;
    }

    /** Whether a boat fits here, on water with air above. */
    public static boolean isOpenWater(CellSource world, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Cell above = world.get(x + dx, y + 1, z + dz), over = world.get(x + dx, y + 2, z + dz);
                if (!world.get(x + dx, y, z + dz).water() || !above.passable() || above.water() || above.danger()
                        || !over.passable() || over.danger()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** How long a crossing has to be for a boat to be worth getting out, in blocks. */
    public static double shortestCrossing(boolean parkour) {
        return Costs.BOARDING / ((parkour ? Costs.SWIM : Costs.WATER) - Costs.BOAT);
    }

    private double nearDanger(int x, int y, int z) {
        for (int[] d : SIDES) {
            if (cell(x + d[0], y, z + d[1]).danger() || cell(x + d[0], y - 1, z + d[1]).danger()) {
                return Costs.NEAR_DANGER;
            }
        }
        if (!isGivingWay(x, y - 1, z)) {
            return 0;
        }
        for (int below = 2; below <= HARMLESS_FALL + 1; below++) {
            if (!cell(x, y - below, z).passable() && !isGivingWay(x, y - below, z)) {
                return Costs.GIVING_WAY;
            }
        }
        return Costs.GIVING_WAY_HIGH;
    }

    /** Leaves of a tree that is gone. */
    private boolean isGivingWay(int x, int y, int z) {
        return cell(x, y, z).drag() >= Costs.WITHERING;
    }

    private boolean open(int x, int y, int z) {
        Cell c = cell(x, y, z);
        return c.passable() && !c.danger();
    }

    /** Cost of making a block passable: 0 when it already is, infinite when it cannot or must not be. */
    private double clear(int x, int y, int z) {
        Cell c = cell(x, y, z);
        if (c.passable()) {
            return c.danger() ? INF : 0;
        }
        if (c.door()) {
            return Costs.DOOR;
        }
        if (c.breakTicks() == INF) {
            return INF;
        }
        double cost = effort(c);
        int up = y + 1;
        for (Cell above = cell(x, up, z); above.falling(); above = cell(x, ++up, z)) {
            if (above.breakTicks() == INF) {
                return INF;
            }
            cost += effort(above);
        }
        if (isLoose(x, y - 1, z)) {
            return INF;
        }
        boolean flood = false, deep = false;
        for (int i = 0; i < 5; i++) {
            Cell side = i == 4 ? cell(x, up, z) : cell(x + SIDES[i][0], y, z + SIDES[i][1]);
            if (side.passable() && side.danger()) {
                return INF;
            }
            if (side.water()) {
                flood = true;
                deep |= !wading && cell(i == 4 ? x : x + SIDES[i][0], (i == 4 ? up : y) + 1, i == 4 ? z : z + SIDES[i][1]).water();
            }
            if (i < 4 && side.falling() && isLoose(x + SIDES[i][0], y, z + SIDES[i][1])) {
                cost += Costs.CAVE_IN;
            }
        }
        return deep ? cost + Costs.DEEP_FLOODING : flood ? cost + Costs.FLOODING : cost;
    }

    /** Whether this is sand or gravel over a hole, which stays up only until a block next to it changes. */
    private boolean isLoose(int x, int y, int z) {
        int down = y;
        while (cell(x, down, z).falling()) {
            down--;
        }
        return down < y && cell(x, down, z).passable();
    }

    private double effort(Cell c) {
        return (c.breakTicks() * digFactor + breakExtra) * c.effort() + (diving ? Costs.WET_DIGGING : 0);
    }

    private static boolean isSolid(Cell c) {
        return !c.passable() && !c.door();
    }

    /**
     * How much water comes in at a place that a step leads to. The world is read as it is now, so without this a shaft in
     * the ground of a lake would look dry.
     */
    private int flooding(int x, int y, int z, Move move) {
        if (current < 0 || skills.mount() != null || move == Move.LEAP || move.places()) {
            return 0;
        }
        Cell feet = cell(x, y, z), head = cell(x, y + 1, z);
        if (head.water() || !isSolid(feet) && !isSolid(head)) {
            return 0;
        }
        Pos from = Pos.unpack(keys[current]);
        boolean over = cell(from.x(), from.y() + 1, from.z()).water();
        int comes = Math.max(flood[current], over ? OVERHEAD + SPREAD + 1 : cell(from.x(), from.y(), from.z()).water() ? SPREAD + 1 : 0);
        int level = 0;
        if (y < from.y()) {
            level = comes > 0 ? OVERHEAD + SPREAD + 1 : 0;
        } else if (y == from.y()) {
            level = comes == OVERHEAD + 1 ? 0 : Math.max(0, comes - 1);
        } else if (over) {
            level = SPREAD;
        }
        for (int[] d : SIDES) {
            if (isSolid(head) && cell(x + d[0], y + 1, z + d[1]).water()) {
                return Math.max(level, OVERHEAD + SPREAD);
            }
            if (isSolid(feet) && cell(x + d[0], y, z + d[1]).water()) {
                level = Math.max(level, SPREAD);
            }
        }
        return isSolid(head) && cell(x, y + 2, z).water() ? Math.max(level, OVERHEAD + SPREAD) : level;
    }

    final Cell cell(int x, int y, int z) {
        Cell c = world.get(x, y, z);
        if (!c.loaded()) {
            sawUnloaded = true;
            atEdge = true;
        }
        return c;
    }

    final void offer(int x, int y, int z, double cost, Move move) {
        double total = current < 0 ? 0 : g[current] + cost * world.risk(x, y, z);
        int water = flooding(x, y, z, move);
        boolean dug = water > OVERHEAD;
        double held = 0;
        if (dug) {
            held = submerged[current] + Math.min(cost, Costs.WET_STEP);
            total += Costs.SUBMERGED;
        } else if (current >= 0 && cell(x, y + 1, z).water()) {
            held = submerged[current] + (isSolid(cell(x, y, z)) ? Math.min(cost, Costs.WET_STEP) : cost);
        }
        if (held > skills.maxSubmerged()) {
            return;
        }
        long key = Pos.pack(x, y, z);
        // A dry way to the same place may take longer and still be the only one that leads on.
        LongIntMap known = dug ? flooded : index;
        int n = known.get(key);
        if (n >= 0 && total >= g[n] - 1e-6 || dugOnTheWay(x, y - 1, z)) {
            return;
        }
        if (n < 0) {
            n = nodes++;
            if (n == keys.length) {
                grow();
            }
            known.put(key, n);
            keys[n] = key;
            heapSlot[n] = -1;
        }
        g[n] = total;
        f[n] = total + greed * goal.estimate(x, y, z);
        submerged[n] = held;
        flood[n] = (byte) water;
        afloat[n] = current >= 0 && skills.boat() && isFlat(move) && isOpenWater(world, x, y, z)
                ? afloat[current] + (move == Move.WALK ? 1 : 1.414F) : 0;
        parent[n] = current;
        placed[n] = current < 0 ? 0 : placed[current] + (move.places() ? 1 : 0);
        moves[n] = move;
        if (heapSlot[n] < 0) {
            if (heapSize == heap.length) {
                heap = Arrays.copyOf(heap, heapSize * 2);
            }
            heapSlot[n] = heapSize;
            heap[heapSize++] = n;
        }
        siftUp(heapSlot[n]);
    }

    /**
     * The world is read as it is now, but earlier steps may dig. This stops a path from counting on a floor that
     * it has already removed.
     */
    private boolean dugOnTheWay(int x, int y, int z) {
        if (current < 0 || cell(x, y, z).passable()) {
            return false;
        }
        Pos floor = new Pos(x, y, z);
        int n = current;
        for (int i = 0; i < DUG_MEMORY && parent[n] >= 0; i++, n = parent[n]) {
            Pos to = Pos.unpack(keys[n]);
            if (Math.abs(to.x() - x) <= 1 && Math.abs(to.z() - z) <= 1 && Math.abs(to.y() - y) <= 3
                    && new Step(to, moves[n]).clearance(Pos.unpack(keys[parent[n]])).contains(floor)) {
                return true;
            }
        }
        return false;
    }

    private void grow() {
        int size = keys.length * 2;
        keys = Arrays.copyOf(keys, size);
        g = Arrays.copyOf(g, size);
        f = Arrays.copyOf(f, size);
        submerged = Arrays.copyOf(submerged, size);
        flood = Arrays.copyOf(flood, size);
        afloat = Arrays.copyOf(afloat, size);
        parent = Arrays.copyOf(parent, size);
        placed = Arrays.copyOf(placed, size);
        moves = Arrays.copyOf(moves, size);
        heapSlot = Arrays.copyOf(heapSlot, size);
    }

    private int pop() {
        int result = heap[0];
        heapSlot[result] = -1;
        int last = heap[--heapSize];
        if (heapSize > 0) {
            int slot = 0;
            while (true) {
                int child = 2 * slot + 1;
                if (child >= heapSize) {
                    break;
                }
                if (child + 1 < heapSize && f[heap[child + 1]] < f[heap[child]]) {
                    child++;
                }
                if (f[heap[child]] >= f[last]) {
                    break;
                }
                place(heap[child], slot);
                slot = child;
            }
            place(last, slot);
        }
        return result;
    }

    private void siftUp(int slot) {
        int node = heap[slot];
        while (slot > 0) {
            int up = (slot - 1) / 2;
            if (f[heap[up]] <= f[node]) {
                break;
            }
            place(heap[up], slot);
            slot = up;
        }
        place(node, slot);
    }

    private void place(int node, int slot) {
        heap[slot] = node;
        heapSlot[node] = slot;
    }
}
