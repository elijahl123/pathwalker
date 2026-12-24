package pathwalker.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Remembers what matters for leaps, for whole columns at a time. A search looks at the same few columns again and
 * again from every place near by, and nearly all of them have nothing to land on.
 */
final class Columns {
    /** The lowest top of a block that a leap can start from or end on. */
    static final double LANDING = 0.9;

    /** Sixteen bits each, for the blocks of a column from the top down. */
    private static final int LANDINGS = 0;
    private static final int FREE = 16;
    private static final int DANGER = 32;
    private static final long KNOWN = 1L << 48;
    private static final long UNLOADED = 1L << 49;

    private final CellSource world;
    private final LongIntMap index = new LongIntMap();
    private final List<long[]> cubes = new ArrayList<>();
    private long[] latest;
    private int latestX;
    private int latestY;
    private int latestZ;
    private boolean sawUnloaded;

    Columns(CellSource world) {
        this.world = world;
    }

    /** One bit for each of the {@code count} blocks from {@code y} down that can be landed on, the lowest for the first. */
    int landings(int x, int y, int z, int count) {
        return bits(LANDINGS, x, y, z, count);
    }

    /** Whether a block and the two above it are free, with no water. */
    boolean isFree(int x, int y, int z) {
        return bits(FREE, x, y + 2, z, 3) == 7;
    }

    /** Whether one of the {@code count} blocks from {@code y} down hurts the player. */
    boolean hasDanger(int x, int y, int z, int count) {
        return bits(DANGER, x, y, z, count) != 0;
    }

    /** Whether something was not loaded since the last time this was asked. */
    boolean sawUnloaded() {
        boolean saw = sawUnloaded;
        sawUnloaded = false;
        return saw;
    }

    private int bits(int kind, int x, int y, int z, int count) {
        int cube = y >> 4, high = y & 15;
        int found = (int) (column(x, cube, z) >> kind & 0xFFFF) >> 15 - high;
        if (high + 1 < count) {
            found |= (int) (column(x, cube - 1, z) >> kind & 0xFFFF) << high + 1;
        }
        return found & (1 << count) - 1;
    }

    private long column(int x, int cube, int z) {
        long[] columns = cube(x >> 4, cube, z >> 4);
        int slot = (z & 15) << 4 | x & 15;
        long bits = columns[slot];
        if (bits == 0) {
            bits = read(x, cube, z);
            columns[slot] = bits;
        }
        sawUnloaded |= (bits & UNLOADED) != 0;
        return bits;
    }

    private long read(int x, int cube, int z) {
        long bits = KNOWN;
        for (int i = 0; i < 16; i++) {
            Cell c = world.get(x, (cube << 4) + 15 - i, z);
            if (!c.loaded()) {
                bits |= UNLOADED;
            } else if (c.danger()) {
                bits |= 1L << DANGER + i;
            } else if (c.top() >= LANDING) {
                bits |= 1L << LANDINGS + i;
            } else if (c.passable() && !c.water()) {
                bits |= 1L << FREE + i;
            }
        }
        return bits;
    }

    private long[] cube(int x, int y, int z) {
        if (latest != null && x == latestX && y == latestY && z == latestZ) {
            return latest;
        }
        long key = Pos.pack(x, y, z);
        int n = index.get(key);
        if (n < 0) {
            n = cubes.size();
            index.put(key, n);
            cubes.add(new long[256]);
        }
        latest = cubes.get(n);
        latestX = x;
        latestY = y;
        latestZ = z;
        return latest;
    }
}
