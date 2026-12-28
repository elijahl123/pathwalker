package pathwalker.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.BiPredicate;

/**
 * Works out how to put up one layer of a building: where to stand, one place after the other, and what to place from each.
 * It builds the layer in its head many times, each time a little differently, and keeps the way that takes the least time,
 * counting the walks as well as the blocks to climb on that it takes, which have to be put up and taken away again.
 */
public final class BuildPlanner {
    /** What stands in a place. {@link #WAY} are doors, ladders and similar, which the player gets through but can't see through. */
    public static final byte FREE = 0, SOLID = 1, WAY = 2, BAD = 3;
    /** Still free, but a block of the building goes there, so none to climb on. */
    public static final byte KEPT = 4;
    /** Holds others up and hides them, but nobody can stand on it, such as a fence or a glass pane. */
    public static final byte THIN = 5;
    /** Free, but nobody gets there once the building is done, so whatever is put there to climb on had better not be. */
    public static final byte INNER = 6;

    /** Ticks for a step on level ground, up and down, and for a stop. */
    private static final float FLAT = 4.5F, UP = 7, DOWN = 5, STOP = 8;
    /**
     * Ticks for a block to climb on: putting it up, and coming back in the end to take it away. That is about 50, but when something goes
     * wrong it is mostly with these.
     */
    private static final float CLIMB = 100;
    /** The same in a place that gets walled in. When it is still there at the end, the way to it is through a wall. */
    private static final float CLIMB_INSIDE = 300;
    /** What a block costs that can't be placed from anywhere, which then takes some improvising. */
    private static final double LEFT_OUT = 200;
    /** What it costs to be walled in or stuck high up at the end. */
    private static final double SHUT_IN = 2500, STUCK = 10_000;
    /** One in so many ways begins from scratch. */
    private static final int FRESH = 50;
    /** How much worse than the last one a way may be on average in the beginning. */
    private static final double WORSE = 0.001;
    /** How many stops to change at once. */
    private static final int LONGEST = 12;
    /** What it costs to leave something for later that is to be taken away, and to take it away. */
    private static final double LEFT_STANDING = 45, DIG = 8;
    private static final double EYE = 1.62;
    private static final double REACH = 4.1;
    private static final int SPAN = 4;
    private static final int MAX_DROP = 3;
    private static final int[][] SIDES = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};

    /** The blocks around a building as they stand, in a box. */
    public static final class Site {
        final int x0, y0, z0, w, h, d;
        final byte[] cells;

        public Site(Pos low, Pos high) {
            x0 = low.x();
            y0 = low.y();
            z0 = low.z();
            w = high.x() - x0 + 1;
            h = high.y() - y0 + 1;
            d = high.z() - z0 + 1;
            cells = new byte[w * h * d];
        }

        public int size() {
            return cells.length;
        }

        public Pos at(int i) {
            return new Pos(x0 + i % w, y0 + i / (w * d), z0 + i / w % d);
        }

        public void set(int i, byte what) {
            cells[i] = what;
        }

        public void set(Pos p, byte what) {
            cells[index(p.x(), p.y(), p.z())] = what;
        }

        int index(int x, int y, int z) {
            x -= x0;
            y -= y0;
            z -= z0;
            return x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= d ? -1 : x + w * (z + d * y);
        }
    }

    /**
     * A block to place, or to take away.
     *
     * @param kind what there is once it is placed: {@link #SOLID}, {@link #THIN}, {@link #WAY}, or {@link #FREE} for a torch or similar
     * @param ways from where it can be placed as planned: for each side of it that something may be at, down, up, north, south, west and east,
     *             a bit for each way the player may look then, south, west, north and east, then the same four for looking steeply down and
     *             steeply up. Null when it doesn't matter.
     * @param needs the sides at which there must be a block for it to stay there, as bits, such as the one below a carpet
     * @param away  whether it is to be taken away instead, see {@link #away}
     */
    public record Part(Pos pos, byte kind, int[] ways, int needs, boolean away) {
        /** Something that stands there and is to be taken away again. */
        public static Part away(Pos pos) {
            return new Part(pos, FREE, null, 0, true);
        }
    }

    /** A place for the feet, and what to place from there, in this order. */
    public record Stop(Pos feet, List<Pos> places) { }

    /**
     * @param cost    ticks for walking and for blocks to climb on
     * @param climbs  how many blocks to climb on that takes
     * @param leftOut what can't be placed from anywhere, apart from what nothing is there for to attach it to
     * @param tries   how many ways were compared
     */
    public record Plan(List<Stop> stops, double cost, int climbs, List<Pos> leftOut, int tries) { }

    private final Site site;
    private final Part[] parts;
    /** For each place in the box the part that goes there, or -1. */
    private final int[] partAt;
    private final int[] cellOf;
    private final int start;
    private final int up;
    /** Places for the feet from which something can be seen, and for each place in the box which of them it is, or -1. */
    private final int[] stands;
    private final int[] standAt;
    /** What can be seen from where. A pair is a stand and a part, with the sides of the part that can be clicked on from there as bits. */
    private final int[] pairStand, pairPart;
    private final byte[] pairSides;
    /** The pairs of a stand are those from firstPair[stand] up to firstPair[stand + 1]. */
    private final int[] firstPair;
    private final int[][] pairsOfPart;
    private final double[] weights;

    // How it stands in the attempt that is being made.
    private byte[] cells;
    /** Factors to make some places look better than they are, drawn beforehand since it takes so many. */
    private static final double[][] LUCK = new double[6][1 << 14];

    static {
        Random random = new Random(1);
        for (int noise = 0; noise < LUCK.length; noise++) {
            for (int i = 0; i < LUCK[noise].length; i++) {
                LUCK[noise][i] = Math.exp(0.12 * noise * random.nextGaussian());
            }
        }
    }

    private final BitSet left = new BitSet();
    private final BitSet hidden = new BitSet();
    /** The sides of each part that something is at. */
    private final byte[] sides;
    private final double[] gains;
    private byte[] firstSides;
    /** The sides of each part at which something else has to be put up first, since nothing of the building is there in time. */
    private final byte[] helped;
    /** The part right below each part that has to be there first, or -1. */
    private final int[] below;
    private int helpers;
    /** Parts with nothing to attach them to, whatever else is put up. */
    private final BitSet floating = new BitSet();
    private double[] firstGains;
    private final double[] worth;
    private int climbs;
    private double total;
    private double[] luck;
    private int fate;

    private final float[] cost;
    private final int[] from;
    private final int[] round;
    private int now;
    /** The place that a way is looked for to, or -1 for all of them. */
    private int aim = -1;
    /** Whether the ways that are looked for may lead over blocks that are put up for that. */
    private boolean mayClimb = true;
    private final Buckets queue = new Buckets();

    public BuildPlanner(Site site, List<Part> parts, Pos start) {
        this(site, parts, start, (feet, what) -> false);
    }

    /** @param hopeless whether something can't be done from a place, as far as is known from having tried, or nothing at all when given null */
    public BuildPlanner(Site site, List<Part> parts, Pos start, BiPredicate<Pos, Pos> hopeless) {
        this.site = site;
        this.parts = parts.toArray(Part[]::new);
        this.start = site.index(start.x(), start.y(), start.z());
        up = site.w * site.d;
        cells = site.cells.clone();
        cost = new float[site.size()];
        from = new int[site.size()];
        round = new int[site.size()];
        partAt = new int[site.size()];
        cellOf = new int[this.parts.length];
        sides = new byte[this.parts.length];
        worth = new double[this.parts.length];
        Arrays.fill(partAt, -1);
        BitSet near = new BitSet(site.size());
        for (int i = 0; i < this.parts.length; i++) {
            Pos p = this.parts[i].pos;
            cellOf[i] = site.index(p.x(), p.y(), p.z());
            partAt[cellOf[i]] = i;
            for (int x = -SPAN; x <= SPAN; x++) {
                for (int y = -SPAN - 1; y <= 2; y++) {
                    for (int z = -SPAN; z <= SPAN; z++) {
                        int stand = site.index(p.x() + x, p.y() + y, p.z() + z);
                        if (stand >= up && stand + up < cells.length && isOpen(stand) && isOpen(stand + up)) {
                            near.set(stand);
                        }
                    }
                }
            }
        }
        stands = near.stream().filter(stand -> cells[stand] != WAY && !hopeless.test(site.at(stand), null)).toArray();
        standAt = new int[site.size()];
        Arrays.fill(standAt, -1);
        firstPair = new int[stands.length + 1];
        gains = new double[stands.length];
        int[] pairs = new int[2 * (stands.length + 16)];
        byte[] from = new byte[pairs.length / 2];
        int[] seen = new int[this.parts.length];
        int count = 0;
        for (int s = 0; s < stands.length; s++) {
            int stand = stands[s];
            standAt[stand] = s;
            firstPair[s] = count;
            int sx = stand % site.w, sy = stand / up, sz = stand / site.w % site.d;
            for (int y = Math.max(0, sy - 2); y <= Math.min(site.h - 1, sy + SPAN + 1); y++) {
                for (int z = Math.max(0, sz - SPAN); z <= Math.min(site.d - 1, sz + SPAN); z++) {
                    for (int x = Math.max(0, sx - SPAN); x <= Math.min(site.w - 1, sx + SPAN); x++) {
                        int cell = x + site.w * (z + site.d * y), i = partAt[cell];
                        if (i < 0 || cell == stand || cell == stand + up || cell == stand - up && this.parts[i].away || distance(stand, i) > REACH + 0.4) {
                            continue;
                        }
                        byte clickable = visible(stand, i, clickable(stand, i));
                        if (clickable == 0 || hopeless.test(site.at(stand), this.parts[i].pos)) {
                            continue;
                        }
                        if (count == from.length) {
                            pairs = Arrays.copyOf(pairs, 4 * count);
                            from = Arrays.copyOf(from, 2 * count);
                        }
                        pairs[2 * count] = s;
                        pairs[2 * count + 1] = i;
                        from[count++] = clickable;
                        seen[i]++;
                    }
                }
            }
        }
        firstPair[stands.length] = count;
        pairStand = new int[count];
        pairPart = new int[count];
        pairSides = Arrays.copyOf(from, count);
        pairsOfPart = new int[this.parts.length][];
        weights = new double[this.parts.length];
        for (int i = 0; i < this.parts.length; i++) {
            pairsOfPart[i] = new int[seen[i]];
            // What can only be done from a few places is worth more while the player is there.
            weights[i] = (1 + 6.0 / (1 + seen[i])) * (this.parts[i].away ? 0.4 : 1);
        }
        for (int k = 0; k < count; k++) {
            pairStand[k] = pairs[2 * k];
            pairPart[k] = pairs[2 * k + 1];
            pairsOfPart[pairPart[k]][--seen[pairPart[k]]] = k;
        }
        helped = helpers();
        below = new int[this.parts.length];
        for (int i = 0; i < this.parts.length; i++) {
            int under = cellOf[i] < up ? -1 : partAt[cellOf[i] - up];
            boolean first = under >= 0 && !this.parts[i].away && !this.parts[under].away && !floating.get(under) && pairsOfPart[under].length > 0 && (this.parts[under].needs & 2) == 0;
            below[i] = first ? under : -1;
        }
    }

    /** Finds out which parts nothing can be attached to in time, however they are ordered, and where another block would help. */
    private byte[] helpers() {
        byte[] helped = new byte[parts.length];
        byte[] there = new byte[parts.length];
        BitSet open = new BitSet();
        for (int i = 0; i < parts.length; i++) {
            open.set(i, !parts[i].away);
            for (int side = 0; side < 6; side++) {
                int n = beside(cellOf[i], side);
                if (n >= 0 && holds(cells[n])) {
                    there[i] |= (byte) (1 << side);
                }
            }
        }
        while (true) {
            for (boolean more = true; more;) {
                more = false;
                for (int i = open.nextSetBit(0); i >= 0; i = open.nextSetBit(i + 1)) {
                    if ((there[i] & parts[i].needs) != parts[i].needs || (there[i] & sidesFor(i)) == 0) {
                        continue;
                    }
                    open.clear(i);
                    more = true;
                    for (int side = 0; side < 6 && holds(parts[i].kind); side++) {
                        int n = beside(cellOf[i], side);
                        if (n >= 0 && partAt[n] >= 0) {
                            there[partAt[n]] |= (byte) (1 << (side ^ 1));
                        }
                    }
                }
            }
            int next = -1;
            for (int i = open.nextSetBit(0); i >= 0 && next < 0; i = open.nextSetBit(i + 1)) {
                for (int side = 0; side < 6; side++) {
                    int n = beside(cellOf[i], side);
                    if ((sidesFor(i) & 1 << side) != 0 && (there[i] & parts[i].needs | 1 << side & parts[i].needs) == parts[i].needs && n >= 0 && climb(n) > 0 && partAt[n] < 0 && isAnchored(n)) {
                        helped[i] |= (byte) (1 << side);
                    }
                }
                next = helped[i] == 0 ? -1 : i;
            }
            if (next < 0) {
                floating.or(open);
                return helped;
            }
            there[next] |= helped[next];
            helpers++;
        }
    }

    private boolean isAnchored(int cell) {
        for (int side = 0; side < 6; side++) {
            int n = beside(cell, side);
            if (n >= 0 && holds(cells[n])) {
                return true;
            }
        }
        return false;
    }

    /** The place at that side, or -1 outside the box. */
    private int beside(int cell, int side) {
        Pos p = site.at(cell);
        return site.index(p.x() + SIDES[side][0], p.y() + SIDES[side][1], p.z() + SIDES[side][2]);
    }

    /** The sides that it can be attached to as planned, as bits. */
    private int sidesFor(int part) {
        int[] ways = parts[part].ways;
        int found = 0;
        for (int side = 0; side < 6; side++) {
            found |= ways == null || ways[side] != 0 ? 1 << side : 0;
        }
        return found;
    }

    /** Compares ways until the time is up, or until there have been so many. */
    public Plan plan(long nanos, int most, long seed) {
        return plan(nanos, most, seed, List.of());
    }

    /** @param before stops from an earlier plan to begin with */
    public Plan plan(long nanos, int most, long seed, List<Pos> before) {
        long end = System.nanoTime() + nanos;
        Random random = new Random(seed);
        if (start < 0 || parts.length == 0) {
            return new Plan(List.of(), 0, 0, List.of(), 0);
        }
        Plan best = null, last = null;
        int tries = 0;
        double left = 1;
        do {
            // The first time without any dice. Later on mostly the last way with some change, which may be a little worse at first.
            Taste taste = tries == 0 ? new Taste(0, 12, 0) : new Taste(1 + random.nextInt(LUCK.length - 1), 4 + 20 * random.nextDouble(), random.nextInt(8) == 0 ? random.nextDouble() : 0);
            Plan plan = attempt(random, taste, last == null && !before.isEmpty() ? before : last == null || random.nextInt(FRESH) == 0 ? List.of() : change(random, last.stops),
                    last == null ? Double.MAX_VALUE : last.cost - WORSE * last.cost * left * Math.log(1 - random.nextDouble()));
            tries++;
            if (plan != null) {
                last = plan;
                best = best == null || plan.cost < best.cost ? plan : best;
            }
            left = Math.min(1 - (double) tries / most, (double) (end - System.nanoTime()) / nanos);
        } while (left > 0 && !Thread.currentThread().isInterrupted());
        return new Plan(best.stops, best.cost, best.climbs, best.leftOut, tries);
    }

    /** The same stops with some of them left out, elsewhere or the other way round, or null in place of those to be chosen anew. */
    private static List<Pos> change(Random random, List<Stop> stops) {
        List<Pos> way = new ArrayList<>(stops.size() + 4);
        stops.forEach(s -> way.add(s.feet));
        int n = way.size();
        if (n < 2) {
            return List.of();
        }
        int at = random.nextInt(n), many = Math.min(n - at, 1 + random.nextInt(random.nextInt(LONGEST) + 1));
        List<Pos> some = way.subList(at, at + many);
        switch (random.nextInt(6)) {
            case 0 -> some.clear();
            case 1 -> {
                List<Pos> moved = List.copyOf(some);
                some.clear();
                int to = Math.clamp(at + random.nextInt(-30, 31), 0, way.size());
                way.addAll(to, moved);
            }
            case 2 -> Collections.reverse(some);
            case 3 -> way.subList(at, n).clear();
            default -> {
                some.clear();
                way.addAll(at, Collections.nCopies(1 + random.nextInt(many), null));
            }
        }
        return way;
    }

    /**
     * How to choose the next place.
     *
     * @param noise how much is left to luck, as a row of {@link #LUCK}
     * @param rest  ticks to add to each walk, so that it doesn't go for every single block that is near
     * @param low   how much more a block is worth for each block that it is below the highest
     */
    private record Taste(int noise, double rest, double low) { }

    /** One way to do it that makes these stops, or null when it isn't better than the best so far. */
    private Plan attempt(Random random, Taste taste, List<Pos> first, double limit) {
        begin(taste);
        List<Stop> stops = new ArrayList<>();
        int at = start;
        luck = LUCK[taste.noise];
        fate = random.nextInt(luck.length);
        for (int n = 0; !left.isEmpty(); n++) {
            Pos wanted = n < first.size() ? first.get(n) : null;
            int to = wanted == null || index(wanted) < 0 ? -1 : standAt[index(wanted)];
            if (wanted != null && (to < 0 || gains[to] < 0.01 || cells[stands[to]] == WAY)) {
                // Nothing is left to do there.
                continue;
            }
            int next = choose(at, to, taste.rest, limit - total);
            if (next < 0) {
                if (n < first.size()) {
                    continue;
                }
                break;
            }
            int stand = stands[next];
            total += cost[stand] + STOP;
            if (total >= limit) {
                return null;
            }
            for (int p = stand; p != at; p = from[p]) {
                // Whatever isn't there to stand on has to be put up.
                if (!isFloor(p - up) && cells[p - up] != WAY && cells[p] != WAY) {
                    fill(p - up, SOLID);
                    climbs++;
                }
            }
            at = stand;
            List<Pos> places = place(next);
            if (!places.isEmpty()) {
                stops.add(new Stop(site.at(stand), places));
            }
        }
        if (!isWayOut(at)) {
            // Once everything is built, there will be nothing left to get down on.
            total += Arrays.stream(parts).allMatch(Part::away) ? STUCK : SHUT_IN;
        }
        List<Pos> leftOut = left.stream().mapToObj(i -> parts[i].pos).toList();
        total += left.stream().mapToDouble(i -> parts[i].away ? LEFT_STANDING : LEFT_OUT).sum();
        return total >= limit ? null : new Plan(stops, total, climbs, leftOut, 1);
    }

    /** Whether the player can still walk away from there without putting up anything, instead of being walled in or stuck high up. */
    private boolean isWayOut(int at) {
        aim = -1;
        mayClimb = false;
        now++;
        queue.clear();
        cost[at] = 0;
        round[at] = now;
        queue.add(0, at);
        for (int p = queue.poll(); p >= 0; p = queue.poll()) {
            int x = p % site.w, z = p / site.w % site.d;
            if (x == 0 || z == 0 || x == site.w - 1 || z == site.d - 1) {
                mayClimb = true;
                return true;
            }
            spread(p);
        }
        mayClimb = true;
        return false;
    }

    /** Whether something in that place would wall the player in where nothing can be put down to climb out on, since a block of the building goes there. */
    private boolean isLastWay(int stand, int cell, byte what) {
        int over = cell - stand;
        if (over < 0 || climb(stand) > 0 || !canLeave(stand)) {
            return false;
        }
        byte before = cells[cell];
        cells[cell] = what;
        boolean last = !canLeave(stand);
        cells[cell] = before;
        return last;
    }

    private boolean canLeave(int p) {
        int x = p % site.w, z = p / site.w % site.d;
        if (p + 2 * up >= cells.length || x == 0 || z == 0 || x == site.w - 1 || z == site.d - 1) {
            return true;
        }
        for (int k = 0; k < 4; k++) {
            int q = p + DX[k] + DZ[k] * site.w;
            if (isOpen(q + up) && (isOpen(q) || isFloor(q) && isOpen(p + 2 * up) && isOpen(q + 2 * up))) {
                return true;
            }
        }
        return false;
    }

    private int index(Pos p) {
        return site.index(p.x(), p.y(), p.z());
    }

    private void begin(Taste taste) {
        System.arraycopy(site.cells, 0, cells, 0, cells.length);
        left.clear();
        left.set(0, parts.length);
        left.andNot(floating);
        hidden.clear();
        climbs = helpers;
        total = CLIMB * helpers;
        if (taste.low == 0 && firstGains != null) {
            System.arraycopy(weights, 0, worth, 0, worth.length);
            System.arraycopy(firstSides, 0, sides, 0, sides.length);
            System.arraycopy(firstGains, 0, gains, 0, gains.length);
            return;
        }
        Arrays.fill(gains, 0);
        int top = 0;
        for (int cell : cellOf) {
            top = Math.max(top, cell / up);
        }
        for (int i = 0; i < parts.length; i++) {
            worth[i] = weights[i] * (1 + taste.low * (top - cellOf[i] / up));
            sides[i] = helped[i];
            Pos p = parts[i].pos;
            for (int side = 0; side < 6; side++) {
                int n = site.index(p.x() + SIDES[side][0], p.y() + SIDES[side][1], p.z() + SIDES[side][2]);
                if (n >= 0 && holds(cells[n])) {
                    sides[i] |= (byte) (1 << side);
                }
            }
        }
        for (int k = 0; k < pairStand.length; k++) {
            if ((pairSides[k] & usable(pairPart[k])) != 0) {
                gains[pairStand[k]] += worth[pairPart[k]];
            }
        }
        if (taste.low == 0) {
            firstSides = sides.clone();
            firstGains = gains.clone();
        }
    }

    /** The sides at which it can be placed by now. */
    private int usable(int part) {
        if (below[part] >= 0 && left.get(below[part])) {
            // Not before the one below, which would hardly be within sight any more.
            return 0;
        }
        return parts[part].away ? -1 : (sides[part] & parts[part].needs) != parts[part].needs ? 0 : sides[part];
    }

    private static boolean holds(byte cell) {
        return cell == SOLID || cell == THIN;
    }

    /** Puts something there, which others can then be placed against, or takes it away. */
    private void fill(int cell, byte what) {
        boolean held = holds(cells[cell]), holds = holds(what);
        cells[cell] = what;
        if (held == holds) {
            return;
        }
        Pos p = site.at(cell);
        for (int side = 0; side < 6; side++) {
            int n = site.index(p.x() - SIDES[side][0], p.y() - SIDES[side][1], p.z() - SIDES[side][2]);
            int i = n < 0 ? -1 : partAt[n];
            if (i < 0 || !left.get(i)) {
                continue;
            }
            int before = usable(i);
            sides[i] ^= (byte) (1 << side);
            int after = usable(i);
            for (int k : pairsOfPart[i]) {
                boolean could = (pairSides[k] & before) != 0, can = (pairSides[k] & after) != 0;
                if (could != can && !hidden.get(k)) {
                    gains[pairStand[k]] += can ? worth[i] : -worth[i];
                }
            }
        }
    }

    /** Takes this pair out, since something is in between now. */
    private void hide(int k) {
        hidden.set(k);
        gains[pairStand[k]] -= worth[pairPart[k]];
    }

    /** Places all that can be placed from there, the farthest first so that nothing gets in the way of the rest. */
    private List<Pos> place(int s) {
        int stand = stands[s];
        List<Pos> places = new ArrayList<>();
        List<Integer> open = new ArrayList<>();
        for (int k = firstPair[s]; k < firstPair[s + 1]; k++) {
            if (left.get(pairPart[k]) && !hidden.get(k)) {
                open.add(k);
            }
        }
        // Lower ones first, since those above would close in on them. What is to go comes last, since it may still be of use.
        open.sort((a, b) -> parts[pairPart[a]].away != parts[pairPart[b]].away ? parts[pairPart[a]].away ? 1 : -1 : cellOf[pairPart[a]] / up != cellOf[pairPart[b]] / up ? Integer.compare(cellOf[pairPart[a]] / up, cellOf[pairPart[b]] / up)
                : Double.compare(distance(stand, pairPart[b]), distance(stand, pairPart[a])));
        boolean more = true;
        while (more) {
            more = false;
            for (int n = 0; n < open.size(); n++) {
                int k = open.get(n), i = pairPart[k];
                if ((pairSides[k] & usable(i)) == 0) {
                    continue;
                }
                open.remove(n--);
                if (visible(stand, i, pairSides[k] & usable(i)) == 0 || !parts[i].away && isLastWay(stand, cellOf[i], parts[i].kind)) {
                    hide(k);
                    continue;
                }
                total += parts[i].away ? DIG : 0;
                for (int pair : pairsOfPart[i]) {
                    if ((pairSides[pair] & usable(i)) != 0 && !hidden.get(pair)) {
                        gains[pairStand[pair]] -= worth[i];
                    }
                }
                left.clear(i);
                int above = cellOf[i] + up < cells.length ? partAt[cellOf[i] + up] : -1;
                if (above >= 0 && below[above] == i) {
                    for (int pair : pairsOfPart[above]) {
                        gains[pairStand[pair]] += (pairSides[pair] & usable(above)) != 0 && !hidden.get(pair) ? worth[above] : 0;
                    }
                }
                fill(cellOf[i], parts[i].kind);
                places.add(parts[i].pos);
                more = true;
            }
        }
        return places;
    }

    /**
     * The place where most gets done for the time that it takes to get there, or that one if there is a way to it. Leaves the way there in
     * {@link #from}.
     */
    private int choose(int at, int wanted, double rest, double limit) {
        aim = wanted < 0 ? -1 : stands[wanted];
        double most = 0;
        if (wanted < 0) {
            for (int s = 0; s < stands.length; s++) {
                if (gains[s] > 0.01) {
                    most = Math.max(most, gains[s] * luck[s + fate & luck.length - 1]);
                }
            }
            if (most == 0) {
                return -1;
            }
        }
        double best = 0;
        int chosen = -1;
        now++;
        queue.clear();
        cost[at] = 0;
        from[at] = at;
        round[at] = now;
        queue.add((int) (ahead(at) * Buckets.FINE), at);
        for (int p = queue.poll(); p >= 0; p = queue.poll()) {
            float c = cost[p];
            if (queue.at() > (int) ((c + ahead(p)) * Buckets.FINE) + 1) {
                continue;
            }
            if (queue.at() > limit * Buckets.FINE) {
                // Whatever is further away makes it worse than the last way.
                return chosen;
            }
            int s = standAt[p];
            if (wanted >= 0) {
                if (s == wanted) {
                    return s;
                }
            } else {
                if (best > 0 && most / (c + rest) <= best) {
                    // Nothing further away can be worth it.
                    break;
                }
                if (s >= 0 && gains[s] > 0.01 && cells[p] != WAY && gains[s] * luck[s + fate & luck.length - 1] / (c + rest) > best) {
                    best = gains[s] * luck[s + fate & luck.length - 1] / (c + rest);
                    chosen = s;
                }
            }
            spread(p);
        }
        return chosen;
    }

    /** Looks at all the places next to this one. */
    private void spread(int p) {
        float c = cost[p];
        int x = p % site.w, z = p / site.w % site.d;
        for (int k = 0; k < 4; k++) {
            if (x + DX[k] < 0 || x + DX[k] >= site.w || z + DZ[k] < 0 || z + DZ[k] >= site.d) {
                continue;
            }
            int q = p + DX[k] + DZ[k] * site.w;
            if (isOpen(q) && isOpen(q + up)) {
                if (isFloor(q - up)) {
                    reach(p, q, c + FLAT);
                } else {
                    if (mayClimb && climb(q - up) > 0) {
                        reach(p, q, c + FLAT + climb(q - up));
                    }
                    for (int drop = 1; drop <= MAX_DROP && q - (drop + 1) * up >= 0 && isOpen(q - drop * up); drop++) {
                        if (isFloor(q - (drop + 1) * up)) {
                            reach(p, q - drop * up, c + FLAT + DOWN);
                            break;
                        }
                    }
                }
            }
            if (q + 2 * up < cells.length && isFloor(q) && isOpen(p + 2 * up) && isOpen(q + up) && isOpen(q + 2 * up)) {
                reach(p, q + up, c + UP);
            }
        }
        boolean ladder = cells[p] == WAY && cells[p + up] == WAY;
        if (p + 2 * up < cells.length && isOpen(p + 2 * up) && (ladder || mayClimb && climb(p) > 0)) {
            reach(p, p + up, c + (ladder ? UP : UP + climb(p)));
        }
        if (p - 2 * up >= 0 && cells[p - up] == WAY) {
            reach(p, p - up, c + DOWN);
        }
    }

    private void reach(int p, int q, float c) {
        if (q < up || q + up >= cells.length || round[q] == now && cost[q] <= c) {
            return;
        }
        round[q] = now;
        cost[q] = c;
        from[q] = p;
        queue.add((int) ((c + ahead(q)) * Buckets.FINE), q);
    }

    /** At least how long it takes from there to the place that is aimed for. */
    private float ahead(int p) {
        if (aim < 0) {
            return 0;
        }
        return FLAT * (Math.abs(p % site.w - aim % site.w) + Math.abs(p / site.w % site.d - aim / site.w % site.d)) + (UP - FLAT) * Math.max(0, aim / up - p / up);
    }

    /** Hands out the nearest place first. Much quicker than a sorted queue, since all the ways are short. */
    private static final class Buckets {
        static final int FINE = 2;
        private int[][] buckets = new int[256][];
        private int[] sizes = new int[256];
        private int at, last;

        void clear() {
            Arrays.fill(sizes, 0, Math.min(last + 1, sizes.length), 0);
            at = 0;
            last = 0;
        }

        void add(int c, int what) {
            if (c >= buckets.length) {
                buckets = Arrays.copyOf(buckets, 2 * c);
                sizes = Arrays.copyOf(sizes, 2 * c);
            }
            if (buckets[c] == null) {
                buckets[c] = new int[16];
            } else if (sizes[c] == buckets[c].length) {
                buckets[c] = Arrays.copyOf(buckets[c], 2 * sizes[c]);
            }
            buckets[c][sizes[c]++] = what;
            last = Math.max(last, c);
            at = Math.min(at, c);
        }

        /** The next one, or -1. */
        int poll() {
            while (at <= last && sizes[at] == 0) {
                at++;
            }
            return at > last ? -1 : buckets[at][--sizes[at]];
        }

        int at() {
            return at;
        }
    }

    /** What it costs to put a block to climb on there, or 0 where that can't be. */
    private float climb(int i) {
        return cells[i] == FREE ? CLIMB : cells[i] == INNER ? CLIMB_INSIDE : 0;
    }

    private boolean isOpen(int i) {
        return cells[i] == FREE || cells[i] == WAY || cells[i] == KEPT || cells[i] == INNER;
    }

    private boolean isFloor(int i) {
        return i < 0 || cells[i] == SOLID;
    }

    private double distance(int stand, int part) {
        Pos p = parts[part].pos;
        double dx = stand % site.w + site.x0 - p.x(), dz = stand / site.w % site.d + site.z0 - p.z();
        double dy = stand / up + site.y0 + EYE - p.y() - 0.5;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** The sides of this part at which a block could be clicked on from there, as bits. */
    private byte clickable(int stand, int part) {
        Pos p = parts[part].pos;
        double ex = stand % site.w + site.x0 + 0.5, ey = stand / up + site.y0 + EYE, ez = stand / site.w % site.d + site.z0 + 0.5;
        int found = 0;
        for (int side = 0; side < 6; side++) {
            int[] to = SIDES[side];
            // Of what stands there, the side that faces the player.
            int out = parts[part].away ? -1 : 1;
            double fx = p.x() + 0.5 + to[0] * 0.5 - ex, fy = p.y() + 0.5 + to[1] * 0.5 - ey, fz = p.z() + 0.5 + to[2] * 0.5 - ez;
            if (out * (fx * to[0] + fy * to[1] + fz * to[2]) > 0.05 && fx * fx + fy * fy + fz * fz <= REACH * REACH
                    && (parts[part].ways == null || (parts[part].ways[side] | ~looks(fx, fy, fz)) == -1)) {
                found |= 1 << side;
            }
        }
        return (byte) found;
    }

    /** Which ways someone may look who looks there, as bits like in {@link Part#ways}. More than one when it is close. */
    private static int looks(double dx, double dy, double dz) {
        int looks = 0;
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (az >= 0.8 * ax) {
            looks |= dz >= 0 ? 1 : 4;
        }
        if (ax >= 0.8 * az) {
            looks |= dx < 0 ? 2 : 8;
        }
        int steep = looks << (dy < 0 ? 4 : 8);
        return ay > 1.2 * Math.max(ax, az) ? steep : ay < 0.8 * Math.max(ax, az) ? looks : looks | steep;
    }

    /** Those of these sides of the place of this part that the player sees from there, with nothing in between. */
    private byte visible(int stand, int part, int among) {
        int found = 0;
        for (int side = 0; side < 6; side++) {
            if ((among & 1 << side) != 0 && isInView(stand, part, SIDES[side])) {
                found |= 1 << side;
            }
        }
        return (byte) found;
    }

    private boolean isInView(int stand, int part, int[] side) {
        double x = stand % site.w + 0.5, y = stand / up + EYE, z = stand / site.w % site.d + 0.5;
        int goal = cellOf[part];
        // The middle of the side, seen from within the place itself, or from the outside when something is there.
        double off = parts[part].away ? 0.55 : 0.45;
        double dx = goal % site.w + 0.5 + off * side[0] - x, dy = goal / up + 0.5 + off * side[1] - y, dz = goal / site.w % site.d + 0.5 + off * side[2] - z;
        int steps = (int) Math.ceil(10 * Math.sqrt(dx * dx + dy * dy + dz * dz));
        int last = -1;
        for (int k = 1; k <= steps; k++) {
            double t = (double) k / steps;
            int i = (int) (x + dx * t) + site.w * ((int) (z + dz * t) + site.d * (int) (y + dy * t));
            if (i != last && i != stand + up && i != goal && (i < 0 || i >= cells.length || cells[i] != FREE && cells[i] != KEPT && cells[i] != INNER)) {
                return false;
            }
            last = i;
        }
        return true;
    }
}
