package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RefugeTest {
    private static final Cell STONE = Cell.solid(10);

    /** Stone up to height 0 and air above, with whatever else is put into it. */
    private static final class World implements Refuge.Cells {
        private final Map<Pos, Cell> cells = new HashMap<>();

        World fill(int x1, int y1, int z1, int x2, int y2, int z2, Cell cell) {
            for (int x = x1; x <= x2; x++) {
                for (int y = y1; y <= y2; y++) {
                    for (int z = z1; z <= z2; z++) {
                        cells.put(new Pos(x, y, z), cell);
                    }
                }
            }
            return this;
        }

        @Override
        public Cell at(int x, int y, int z) {
            return cells.getOrDefault(new Pos(x, y, z), y <= 0 ? STONE : Cell.AIR);
        }
    }

    @Test
    void solidGroundIsSafeAndLavaIsNot() {
        World world = new World().fill(0, 0, 0, 4, 0, 4, Cell.LAVA);
        assertTrue(Refuge.isSafe(world, new Pos(-1, 1, 0)));
        assertFalse(Refuge.isBad(world, new Pos(-1, 1, 0)));
        assertTrue(Refuge.isBad(world, new Pos(2, 0, 2)));
        assertFalse(Refuge.isSafe(world, new Pos(2, 0, 2)));
        // Hovering over the lava is nowhere to stay.
        assertFalse(Refuge.isSafe(world, new Pos(2, 1, 2)));
    }

    @Test
    void leavesAPoolByTheNearestBank() {
        World world = new World().fill(0, 0, 0, 6, 0, 2, Cell.LAVA);
        List<Pos> way = Refuge.way(world, new Pos(1, 0, 1), 12);
        assertEquals(new Pos(-1, 1, 1), way.get(way.size() - 1));
        assertEquals(2, way.size());
        assertEquals(new Pos(7, 1, 1), last(Refuge.way(world, new Pos(5, 0, 1), 12)));
    }

    @Test
    void risesFromTheBottomOfDeepLava() {
        World world = new World().fill(0, -3, 0, 2, 0, 2, Cell.LAVA);
        List<Pos> way = Refuge.way(world, new Pos(1, -3, 1), 12);
        assertFalse(way.isEmpty());
        assertTrue(Refuge.isSafe(world, last(way)));
        assertEquals(1, last(way).y());
    }

    @Test
    void walksOffAHotFloor() {
        Cell magma = new Cell(false, 1, false, true, false, false, false, true, 10);
        World world = new World().fill(0, 0, 0, 2, 0, 2, magma);
        assertTrue(Refuge.isBad(world, new Pos(1, 1, 1)));
        List<Pos> way = Refuge.way(world, new Pos(1, 1, 1), 12);
        assertEquals(2, way.size());
        assertTrue(Refuge.isSafe(world, last(way)));
    }

    @Test
    void doesNotGoThroughWallsOrOverAir() {
        // A pit of lava with walls all around that are too high to get over.
        World world = new World().fill(-1, 1, -1, 1, 4, 1, STONE).fill(0, 0, 0, 0, 0, 0, Cell.LAVA).fill(0, 1, 0, 0, 4, 0, Cell.AIR);
        assertEquals(List.of(), Refuge.way(world, new Pos(0, 0, 0), 12));
    }

    @Test
    void givesUpBeyondItsReach() {
        World world = new World().fill(-20, 0, -20, 20, 0, 20, Cell.LAVA);
        assertEquals(List.of(), Refuge.way(world, new Pos(0, 0, 0), 12));
    }

    @Test
    void prefersWaterToNothing() {
        World world = new World().fill(-20, 0, -20, 20, 0, 20, Cell.LAVA).fill(3, 0, 0, 3, 0, 0, Cell.WATER);
        assertEquals(new Pos(3, 0, 0), last(Refuge.way(world, new Pos(0, 0, 0), 12)));
    }

    private static Pos last(List<Pos> way) {
        return way.get(way.size() - 1);
    }
}
