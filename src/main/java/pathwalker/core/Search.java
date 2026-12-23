package pathwalker.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A* over standing positions. Call {@link #advance} repeatedly: the work is spread over game ticks so that
 * the world is only read from the game's own thread.
 */
public final class Search {
    public enum Status { RUNNING, FOUND, NO_PATH, LIMIT }

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] CORNERS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final double INF = Double.POSITIVE_INFINITY;
    private static final double MAX_JUMP = 1.2;
    private static final int MAX_WATER_FALL = 40;
    private static final double GREED = 1.2;
    private static final double MIN_PROGRESS = 3 * Costs.WALK;
    /** How far back to look for a dug block that a later step would need to stand on. */
    private static final int DUG_MEMORY = 24;

    private final CellSource world;
    private final Goal goal;
    private final int maxFall;
    private final int maxNodes;
    private final double maxSubmerged;

    private final LongIntMap index = new LongIntMap();
    private long[] keys = new long[1024];
    private double[] g = new double[1024];
    private double[] f = new double[1024];
    private double[] submerged = new double[1024];
    private int[] parent = new int[1024];
    private Move[] moves = new Move[1024];
    private int[] heapSlot = new int[1024];
    private int nodes;
    private int[] heap = new int[1024];
    private int heapSize;

    private double digFactor = 1;
    private int current;
    private int closest;
    private double closestEstimate;
    private final double startEstimate;
    private boolean sawUnloaded;
    private boolean atEdge;
    private final boolean goalUnloaded;
    private int expanded;
    private Status status = Status.RUNNING;

    /**
     * @param maxFall      longest drop onto land, in blocks
     * @param maxNodes     how many positions to look at before settling for a partial path
     * @param maxSubmerged longest time in ticks to keep the player's head under water
     */
    public Search(CellSource world, Pos start, Goal goal, int maxFall, int maxNodes, double maxSubmerged) {
        this.world = world;
        this.goal = goal;
        this.maxFall = maxFall;
        this.maxNodes = maxNodes;
        this.maxSubmerged = maxSubmerged;
        Pos place = goal.place(start);
        goalUnloaded = !world.get(place.x(), place.y(), place.z()).loaded();
        startEstimate = goal.estimate(start.x(), start.y(), start.z());
        closestEstimate = startEstimate;
        current = -1;
        offer(start.x(), start.y(), start.z(), 0, Move.START);
    }

    public Status status() {
        return status;
    }

    /** Whether the search came up against chunks that are not loaded. */
    public boolean sawUnloaded() {
        return sawUnloaded;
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

    /**
     * The full path when found. After {@code LIMIT}, or when loaded chunks ran out, the path to the closest
     * point found if that is real progress. Otherwise null.
     */
    public Path path() {
        if (status == Status.FOUND) {
            return build(current, true);
        }
        boolean usable = status == Status.LIMIT || status == Status.NO_PATH && sawUnloaded;
        if (usable && startEstimate - closestEstimate >= MIN_PROGRESS) {
            return build(closest, false);
        }
        return null;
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
        if (goal.reached(p.x(), p.y(), p.z())
                && !(goal.needsAir() && cell(p.x(), p.y() + 1, p.z()).water())) {
            status = Status.FOUND;
            return;
        }
        double estimate = goal.estimate(p.x(), p.y(), p.z());
        if (estimate < closestEstimate) {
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

    private void expand(int x, int y, int z) {
        Cell feet = cell(x, y, z);
        double top = cell(x, y - 1, z).top();
        boolean swimming = feet.water();
        digFactor = (cell(x, y + 1, z).water() ? Costs.SLOW_DIGGING : 1) * (top > 0 ? 1 : Costs.SLOW_DIGGING);

        for (int[] d : SIDES) {
            int nx = x + d[0], nz = z + d[1];
            double body = clear(nx, y, nz) + clear(nx, y + 1, nz);
            if (body < INF) {
                if (supported(nx, y, nz)) {
                    offer(nx, y, nz, body + ground(nx, y, nz), Move.WALK);
                }
                drop(x, y, z, nx, nz, body);
            }
            up(x, y, z, nx, nz, swimming, top);
            leap(x, y, z, d, top);
        }
        for (int[] d : CORNERS) {
            int nx = x + d[0], nz = z + d[1];
            if (open(nx, y, z) && open(nx, y + 1, z) && open(x, y, nz) && open(x, y + 1, nz)
                    && open(nx, y, nz) && open(nx, y + 1, nz) && supported(nx, y, nz)) {
                offer(nx, y, nz, ground(nx, y, nz) * Math.sqrt(2), Move.DIAGONAL);
            }
        }
        vertical(x, y, z, feet);
    }

    private void up(int x, int y, int z, int nx, int nz, boolean swimming, double top) {
        boolean surface = swimming && !cell(x, y + 1, z).water();
        double from = surface ? 1 : top;
        Cell floor = cell(nx, y, nz);
        if (from <= 0 || floor.top() <= 0 || floor.danger() || 1 + floor.top() - from > MAX_JUMP) {
            return;
        }
        double cost = clear(x, y + 2, z) + clear(nx, y + 1, nz) + clear(nx, y + 2, nz);
        if (cost < INF) {
            offer(nx, y + 1, nz, cost + ground(nx, y + 1, nz) + Costs.JUMP, Move.UP);
        }
    }

    private void drop(int x, int y, int z, int nx, int nz, double body) {
        double first = clear(nx, y - 1, nz);
        if (first < INF) {
            land(nx, y, nz, body + first + Costs.WALK, Move.DROP);
        }
    }

    /** Falls down a column whose first block below {@code y} is already known to be clear or cleared. */
    private void land(int x, int y, int z, double cost, Move move) {
        for (int n = 1; n <= MAX_WATER_FALL; n++) {
            Cell c = cell(x, y - n, z);
            if (n > 1 && !(c.passable() && !c.danger())) {
                return;
            }
            Cell below = cell(x, y - n - 1, z);
            if (c.water() || c.climbable() && n <= maxFall || below.top() > 0) {
                if (!c.water() && (n > maxFall || below.danger())) {
                    return;
                }
                offer(x, y - n, z, cost + n * Costs.FALL + nearDanger(x, y - n, z), move);
                return;
            }
        }
    }

    private void leap(int x, int y, int z, int[] d, double top) {
        int mx = x + d[0], mz = z + d[1], nx = mx + d[0], nz = mz + d[1];
        if (top < 0.9 || cell(mx, y - 1, mz).top() > 0) {
            return;
        }
        if (!open(x, y + 2, z) || !open(mx, y - 1, mz)) {
            return;
        }
        for (int h = 0; h <= 2; h++) {
            if (!open(mx, y + h, mz) || !open(nx, y + h, nz)) {
                return;
            }
        }
        Cell landing = cell(nx, y - 1, nz);
        if (landing.top() >= 0.9 && !landing.danger() && !cell(mx, y, mz).water()) {
            offer(nx, y, nz, 2 * Costs.WALK + Costs.LEAP + nearDanger(nx, y, nz), Move.LEAP);
        }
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
        if (below.water()) {
            offer(x, y - 1, z, Costs.WATER, Move.SWIM_DOWN);
        } else if (below.climbable()) {
            offer(x, y - 1, z, Costs.CLIMB, Move.CLIMB_DOWN);
        } else if (!below.passable() && !below.door()) {
            double dig = clear(x, y - 1, z);
            if (dig < INF) {
                land(x, y, z, dig, Move.DIG_DOWN);
            }
        }
    }

    private boolean supported(int x, int y, int z) {
        Cell c = cell(x, y, z), below = cell(x, y - 1, z);
        return c.water() || c.climbable() || below.top() > 0 && !below.danger();
    }

    private double ground(int x, int y, int z) {
        double cost = cell(x, y, z).water() ? Costs.WATER : Costs.WALK;
        if (cell(x, y + 1, z).water()) {
            cost += Costs.SUBMERGED;
        }
        return cost + nearDanger(x, y, z);
    }

    private double nearDanger(int x, int y, int z) {
        for (int[] d : SIDES) {
            if (cell(x + d[0], y, z + d[1]).danger() || cell(x + d[0], y - 1, z + d[1]).danger()) {
                return Costs.NEAR_DANGER;
            }
        }
        return 0;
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
        double cost = c.breakTicks() * digFactor + Costs.BREAK_EXTRA;
        int up = y + 1;
        for (Cell above = cell(x, up, z); above.falling(); above = cell(x, ++up, z)) {
            if (above.breakTicks() == INF) {
                return INF;
            }
            cost += above.breakTicks() * digFactor + Costs.BREAK_EXTRA;
        }
        boolean flood = false;
        for (int i = 0; i < 5; i++) {
            Cell side = i == 4 ? cell(x, up, z) : cell(x + SIDES[i][0], y, z + SIDES[i][1]);
            if (side.passable() && side.danger()) {
                return INF;
            }
            flood |= side.water();
        }
        return flood ? cost + Costs.FLOODING : cost;
    }

    private Cell cell(int x, int y, int z) {
        Cell c = world.get(x, y, z);
        if (!c.loaded()) {
            sawUnloaded = true;
            atEdge = true;
        }
        return c;
    }

    private void offer(int x, int y, int z, double cost, Move move) {
        double total = current < 0 ? 0 : g[current] + cost;
        double held = current >= 0 && cell(x, y + 1, z).water() ? submerged[current] + cost : 0;
        if (held > maxSubmerged) {
            return;
        }
        long key = Pos.pack(x, y, z);
        int n = index.get(key);
        if (n >= 0 && total >= g[n] - 1e-6 || dugOnTheWay(x, y - 1, z)) {
            return;
        }
        if (n < 0) {
            n = nodes++;
            if (n == keys.length) {
                grow();
            }
            index.put(key, n);
            keys[n] = key;
            heapSlot[n] = -1;
        }
        g[n] = total;
        f[n] = total + GREED * goal.estimate(x, y, z);
        submerged[n] = held;
        parent[n] = current;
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
        parent = Arrays.copyOf(parent, size);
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
