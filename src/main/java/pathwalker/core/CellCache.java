package pathwalker.core;

import java.util.ArrayList;
import java.util.List;

/** Remembers the cells of a world, in cubes of 16 blocks. Neighbours are nearly always in the same one. */
public final class CellCache {
    private static final int SIZE = 16 * 16 * 16;

    private final LongIntMap index = new LongIntMap();
    private final List<Cell[]> cubes = new ArrayList<>();
    private Cell[] latest;
    private int latestX;
    private int latestY;
    private int latestZ;

    /** The cell put here before, or null. */
    public Cell get(int x, int y, int z) {
        return cube(x >> 4, y >> 4, z >> 4)[slot(x, y, z)];
    }

    public void put(int x, int y, int z, Cell cell) {
        cube(x >> 4, y >> 4, z >> 4)[slot(x, y, z)] = cell;
    }

    private Cell[] cube(int x, int y, int z) {
        if (latest != null && x == latestX && y == latestY && z == latestZ) {
            return latest;
        }
        long key = Pos.pack(x, y, z);
        int n = index.get(key);
        if (n < 0) {
            n = cubes.size();
            index.put(key, n);
            cubes.add(new Cell[SIZE]);
        }
        latest = cubes.get(n);
        latestX = x;
        latestY = y;
        latestZ = z;
        return latest;
    }

    private static int slot(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }
}
