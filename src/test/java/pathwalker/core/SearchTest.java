package pathwalker.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SearchTest {
    static final Cell STONE = Cell.solid(20);
    static final Cell BEDROCK = Cell.solid(Cell.NEVER);
    static final Cell SLAB = new Cell(false, 0.5, false, false, false, false, false, true, Cell.NEVER);
    static final Cell SAND = new Cell(false, 1, false, false, false, true, false, true, 10);

    /** Unbreakable floor at y=0 and air above it, unless set otherwise. */
    static class Grid implements CellSource {
        final Map<Pos, Cell> cells = new HashMap<>();
        Cell floor = BEDROCK;
        int limit = 1000;

        public Cell get(int x, int y, int z) {
            if (Math.abs(x) > limit || Math.abs(z) > limit) {
                return Cell.UNLOADED;
            }
            Cell c = cells.get(new Pos(x, y, z));
            return c != null ? c : y == 0 ? floor : y < 0 ? BEDROCK : Cell.AIR;
        }

        Grid fill(int x1, int y1, int z1, int x2, int y2, int z2, Cell c) {
            for (int x = x1; x <= x2; x++) {
                for (int y = y1; y <= y2; y++) {
                    for (int z = z1; z <= z2; z++) {
                        cells.put(new Pos(x, y, z), c);
                    }
                }
            }
            return this;
        }

        /** A closed unbreakable corridor along x, one wide, open from y=1 to y=height. */
        Grid corridor(int length, int height) {
            fill(-1, -6, -1, length + 1, height + 1, 1, BEDROCK);
            return fill(0, 1, 0, length, height, 0, Cell.AIR);
        }
    }

    static final Skills WALKER = new Skills(3, false, false, 180, leap -> false);
    static final Skills PARKOUR = new Skills(3, true, true, 180, leap -> false);

    static Search run(CellSource w, Pos from, Goal goal) {
        return run(w, from, goal, WALKER);
    }

    static Search run(CellSource w, Pos from, Goal goal, Skills skills) {
        Search s = Search.create(w, from, goal, skills, 200_000, 1.2);
        while (s.advance(Long.MAX_VALUE) == Search.Status.RUNNING) { }
        return s;
    }

    static Path find(CellSource w, Pos from, Goal goal) {
        Search s = run(w, from, goal);
        assertEquals(Search.Status.FOUND, s.status());
        return s.path();
    }

    static void none(CellSource w, Pos from, Goal goal) {
        Search s = run(w, from, goal);
        assertEquals(Search.Status.NO_PATH, s.status());
        assertNull(s.path());
    }

    static boolean uses(Path p, Move m) {
        return p.steps().stream().anyMatch(s -> s.move() == m);
    }

    static List<Pos> broken(CellSource w, Path p) {
        List<Pos> out = new ArrayList<>();
        for (int i = 1; i < p.steps().size(); i++) {
            for (Pos c : p.steps().get(i).clearance(p.steps().get(i - 1).pos())) {
                Cell cell = w.get(c.x(), c.y(), c.z());
                if (!cell.passable() && !cell.door()) {
                    out.add(c);
                }
            }
        }
        return out;
    }

    /** No step may stand on a block that an earlier step dug out. */
    static void assertFloorsRemain(CellSource w, Path p, String message) {
        List<Pos> gone = new ArrayList<>();
        for (int i = 1; i < p.steps().size(); i++) {
            Pos b = p.steps().get(i).pos();
            for (Pos c : p.steps().get(i).clearance(p.steps().get(i - 1).pos())) {
                if (!w.get(c.x(), c.y(), c.z()).passable()) {
                    gone.add(c);
                }
            }
            assertFalse(gone.contains(new Pos(b.x(), b.y() - 1, b.z())), message + ", dug floor under step " + i);
        }
    }

    @Test void neverStandsOnBlockItDugOut() {
        Grid w = new Grid().fill(-12, -9, -12, 12, 0, 12, STONE).fill(3, -6, 0, 3, 0, 0, Cell.AIR);
        assertFloorsRemain(w, find(w, new Pos(3, -6, 0), new Goal.At(new Pos(8, 1, 0))), "dig up");
    }

    static final Pos A = new Pos(0, 1, 0);

    @Test void noticesNewLavaAndMissingFloor() {
        Grid w = new Grid();
        Path p = find(w, A, new Goal.At(new Pos(9, 1, 0)));
        assertEquals(-1, p.broken(w, 0, 100));
        assertEquals(6, p.broken(new Grid().fill(6, 1, 0, 6, 1, 0, Cell.LAVA), 0, 100));
        assertEquals(6, p.broken(new Grid().fill(6, 0, 0, 6, 0, 0, Cell.AIR), 0, 100));
        assertEquals(-1, p.broken(new Grid().fill(6, 1, 0, 6, 1, 0, Cell.LAVA), 0, 5));
        assertEquals(-1, p.broken(new Grid().fill(3, 1, 0, 3, 1, 0, Cell.LAVA), 4, 100));
        assertEquals(-1, p.broken(new Grid().fill(6, 1, 1, 6, 1, 1, Cell.LAVA), 0, 100), "beside the way is no reason to stop");
    }

    @Test void noticesLavaBehindBlockToDig() {
        Grid w = new Grid().corridor(9, 2).fill(5, 1, 0, 5, 2, 0, STONE);
        Path p = find(w, A, new Goal.At(new Pos(9, 1, 0)));
        assertEquals(-1, p.broken(w, 0, 100));
        assertEquals(5, p.broken(w.fill(5, 1, 1, 5, 1, 1, Cell.LAVA), 0, 100));
    }

    /** What is planned must count as safe by the same rules, or the player would stop for nothing. */
    @Test void plannedPathsAreNotBroken() {
        for (int seed = 0; seed < 60; seed++) {
            Random r = new Random(seed);
            Grid w = new Grid();
            for (int i = 0; i < 900; i++) {
                Cell c = switch (r.nextInt(8)) {
                    case 0 -> Cell.LAVA;
                    case 1, 2 -> Cell.WATER;
                    case 3 -> Cell.LADDER;
                    case 4 -> Cell.AIR;
                    default -> STONE;
                };
                int x = r.nextInt(30) - 3, y = r.nextInt(5), z = r.nextInt(16) - 8;
                w.fill(x, y, z, x + r.nextInt(2), y, z + r.nextInt(2), c);
            }
            w.fill(0, 0, 0, 0, 0, 0, BEDROCK).fill(0, 1, 0, 0, 2, 0, Cell.AIR);
            for (Skills skills : List.of(WALKER, new Skills(3, true, true, 180, leap -> false, 20, false))) {
                Search s = run(w, A, new Goal.Column(24, 0), skills);
                if (s.status() == Search.Status.FOUND) {
                    int broken = s.path().broken(w, 0, 1000);
                    assertEquals(-1, broken, () -> "step " + s.path().steps().subList(Math.max(0, broken - 1), broken + 1));
                }
            }
        }
    }

    @Test void joinsWhereTheyMeet() {
        Path old = find(new Grid(), A, new Goal.At(new Pos(20, 1, 0)));
        Path other = find(new Grid(), new Pos(6, 1, 0), new Goal.At(new Pos(6, 1, 9)));
        Path joined = old.join(2, other);
        assertEquals(new Pos(2, 1, 0), joined.steps().get(0).pos());
        assertEquals(new Pos(6, 1, 9), joined.end());
        assertEquals(4 + 9 + 1, joined.steps().size());
        assertNull(old.join(7, other));
    }

    @Test void keepsAwayFromRisk() {
        Grid w = new Grid() {
            @Override
            public double risk(int x, int y, int z) {
                return Math.hypot(x - 10, z) < 6 ? 3 : 1;
            }
        };
        assertTrue(find(w, A, new Goal.At(new Pos(20, 1, 0))).steps().stream()
                .allMatch(s -> Math.hypot(s.pos().x() - 10, s.pos().z()) >= 5));
        // But not at any price.
        assertEquals(21, find(new Grid() {
            @Override
            public double risk(int x, int y, int z) {
                return x == 10 ? 3 : 1;
            }
        }, A, new Goal.At(new Pos(20, 1, 0))).steps().size());
    }

    @Test void packsNegativePositions() {
        for (Pos p : List.of(new Pos(-1, -64, -1), new Pos(29_999_999, 319, -29_999_999), new Pos(0, 0, 0))) {
            assertEquals(p, Pos.unpack(Pos.pack(p.x(), p.y(), p.z())));
        }
    }

    @Test void walksStraight() {
        Path p = find(new Grid(), A, new Goal.At(new Pos(10, 1, 0)));
        assertEquals(11, p.steps().size());
        assertTrue(p.complete());
    }

    @Test void cutsCorners() {
        assertEquals(9, find(new Grid(), A, new Goal.At(new Pos(8, 1, 8))).steps().size());
    }

    @Test void goesAroundUnbreakableWall() {
        Grid w = new Grid().fill(3, 1, -4, 3, 5, 4, BEDROCK);
        Path p = find(w, A, new Goal.At(new Pos(6, 1, 0)));
        assertTrue(broken(w, p).isEmpty());
        assertTrue(p.steps().stream().anyMatch(s -> Math.abs(s.pos().z()) == 5));
    }

    @Test void digsThroughWhenDetourIsLong() {
        Grid w = new Grid().fill(3, 1, -60, 3, 60, 60, STONE);
        Path p = find(w, A, new Goal.At(new Pos(6, 1, 0)));
        assertEquals(List.of(new Pos(3, 2, 0), new Pos(3, 1, 0)), broken(w, p));
    }

    @Test void walksAroundWhenDetourIsShort() {
        Grid w = new Grid().fill(3, 1, -1, 3, 5, 1, STONE);
        assertTrue(broken(w, find(w, A, new Goal.At(new Pos(6, 1, 0)))).isEmpty());
    }

    @Test void protectedBlocksAreNeverBroken() {
        Grid w = new Grid().fill(3, 1, -60, 3, 60, 60, STONE);
        w.fill(3, 1, -10, 3, 60, 10, BEDROCK);
        Path p = find(w, A, new Goal.At(new Pos(6, 1, 0)));
        assertFalse(broken(w, p).isEmpty());
        assertTrue(broken(w, p).stream().allMatch(b -> Math.abs(b.z()) > 10));
    }

    @Test void sealedByProtectedBlocksFails() {
        none(new Grid().corridor(10, 2).fill(5, 1, 0, 5, 2, 0, BEDROCK), A, new Goal.At(new Pos(10, 1, 0)));
    }

    @Test void climbsOneBlockButNotTwo() {
        Path p = find(new Grid().corridor(10, 4).fill(5, 1, 0, 10, 1, 0, BEDROCK), A, new Goal.At(new Pos(10, 2, 0)));
        assertTrue(uses(p, Move.UP));
        none(new Grid().corridor(10, 5).fill(5, 1, 0, 10, 2, 0, BEDROCK), A, new Goal.At(new Pos(10, 3, 0)));
    }

    @Test void cannotJumpFromSlabOntoBlockAboveIt() {
        Grid w = new Grid().corridor(3, 5).fill(0, 1, 0, 0, 1, 0, SLAB).fill(1, 1, 0, 3, 2, 0, BEDROCK);
        none(w, new Pos(0, 2, 0), new Goal.At(new Pos(3, 3, 0)));
    }

    @Test void slabStaircaseIsWalkable() {
        Grid w = new Grid().corridor(6, 5).fill(2, 1, 0, 2, 1, 0, SLAB).fill(3, 1, 0, 6, 1, 0, BEDROCK);
        find(w, A, new Goal.At(new Pos(6, 2, 0)));
    }

    @Test void respectsMaxFall() {
        Grid ok = new Grid().corridor(4, 7).fill(0, 1, 0, 1, 3, 0, BEDROCK);
        assertTrue(uses(find(ok, new Pos(0, 4, 0), new Goal.At(new Pos(4, 1, 0))), Move.DROP));
        Grid high = new Grid().corridor(4, 8).fill(0, 1, 0, 1, 4, 0, BEDROCK);
        none(high, new Pos(0, 5, 0), new Goal.At(new Pos(4, 1, 0)));
    }

    @Test void longFallIntoWaterIsAllowed() {
        Grid w = new Grid().corridor(4, 14).fill(0, 1, 0, 1, 10, 0, BEDROCK).fill(2, 1, 0, 4, 1, 0, Cell.WATER);
        find(w, new Pos(0, 11, 0), new Goal.At(new Pos(4, 1, 0)));
    }

    @Test void leapsOneWideGapButNotTwo() {
        Grid one = new Grid().corridor(8, 4).fill(4, -5, 0, 4, 0, 0, Cell.AIR);
        assertTrue(uses(find(one, A, new Goal.At(new Pos(8, 1, 0))), Move.LEAP));
        none(new Grid().corridor(8, 4).fill(4, -5, 0, 5, 0, 0, Cell.AIR), A, new Goal.At(new Pos(8, 1, 0)));
    }

    /** The end of a corridor with a bottomless gap in it, whose far side is higher or lower. */
    private static boolean crosses(int gap, int rise) {
        Grid w = new Grid().corridor(16, 6).fill(4, -5, 0, 16, 0, 0, Cell.AIR);
        w.fill(4 + gap, -5, 0, 16, rise, 0, BEDROCK);
        Search s = run(w, A, new Goal.At(new Pos(16, 1 + rise, 0)), PARKOUR);
        return s.status() == Search.Status.FOUND && uses(s.path(), Move.LEAP);
    }

    @Test void parkourLeapsAsFarAsAPlayerCan() {
        assertTrue(crosses(1, 0) && crosses(2, 0) && crosses(3, 0) && crosses(4, 0));
        assertFalse(crosses(5, 0));
        assertTrue(crosses(3, 1));
        assertFalse(crosses(4, 1));
        assertTrue(crosses(4, -1));
        assertFalse(crosses(2, 2) || crosses(1, -4));
    }

    @Test void parkourNeedsHeadroomAndAClearFlight() {
        Pos end = new Pos(8, 1, 0);
        Grid low = new Grid().corridor(8, 2).fill(4, -5, 0, 5, 0, 0, Cell.AIR);
        assertEquals(Search.Status.NO_PATH, run(low, A, new Goal.At(end), PARKOUR).status());
        Grid blocked = new Grid().corridor(8, 4).fill(4, -5, 0, 5, 0, 0, Cell.AIR).fill(5, 3, 0, 5, 3, 0, BEDROCK);
        assertEquals(Search.Status.NO_PATH, run(blocked, A, new Goal.At(end), PARKOUR).status());
        Grid lava = new Grid().corridor(8, 4).fill(4, 0, 0, 5, 0, 0, Cell.LAVA);
        assertTrue(uses(run(lava, A, new Goal.At(end), PARKOUR).path(), Move.LEAP));
    }

    @Test void leapsToOffsetPillarsButNotOneThatWasRefused() {
        Grid w = new Grid().fill(-8, -6, -8, 12, 0, 8, Cell.AIR);
        w.fill(0, -6, 0, 0, 0, 0, BEDROCK).fill(3, -6, 2, 3, 0, 2, BEDROCK).fill(6, -6, -1, 6, 0, -1, BEDROCK);
        Pos middle = new Pos(3, 1, 2);
        Goal goal = new Goal.At(new Pos(6, 1, -1));
        Path p = run(w, A, goal, PARKOUR).path();
        assertEquals(List.of(A, middle, p.end()), p.steps().stream().map(Step::pos).toList());
        Skills without = new Skills(3, true, true, 180, new Leap(A, middle)::equals);
        assertEquals(Search.Status.NO_PATH, run(w, A, goal, without).status());
    }

    @Test void bucketAllowsLongFallsWhereItCanBePoured() {
        Grid w = new Grid().corridor(4, 34).fill(0, 1, 0, 1, 30, 0, BEDROCK);
        Pos top = new Pos(0, 31, 0);
        Goal bottom = new Goal.At(new Pos(4, 1, 0));
        assertTrue(uses(run(w, top, bottom, PARKOUR).path(), Move.DROP));
        none(w, top, bottom);
        w.fill(2, 0, 0, 2, 0, 0, SLAB);
        assertEquals(Search.Status.NO_PATH, run(w, top, bottom, PARKOUR).status());
    }

    @Test void swimsAcrossAndClimbsOut() {
        Grid w = new Grid().corridor(10, 4).fill(3, -3, 0, 7, 0, 0, Cell.WATER);
        Path p = find(w, A, new Goal.At(new Pos(10, 1, 0)));
        assertTrue(p.steps().stream().anyMatch(s -> w.get(s.pos().x(), s.pos().y(), s.pos().z()).water()));
        assertTrue(uses(p, Move.UP));
    }

    @Test void swimsUpAndDown() {
        Grid w = new Grid().fill(-1, -11, -1, 1, 1, 1, BEDROCK).fill(0, -10, 0, 0, 0, 0, Cell.WATER);
        w.fill(0, 1, 0, 0, 3, 0, Cell.AIR);
        assertTrue(uses(find(w, new Pos(0, -10, 0), new Goal.At(new Pos(0, 0, 0))), Move.SWIM_UP));
        assertTrue(uses(find(w, new Pos(0, 0, 0), new Goal.At(new Pos(0, -10, 0))), Move.SWIM_DOWN));
    }

    /** A water-filled tunnel, sealed except for air at both ends. */
    private static Grid floodedTunnel(int length) {
        Grid w = new Grid().corridor(length + 6, 4).fill(3, 1, 0, length + 3, 4, 0, BEDROCK);
        w.fill(2, -3, 0, length + 4, 0, 0, Cell.WATER);
        return w;
    }

    @Test void divesOnlyAsFarAsAirLasts() {
        find(floodedTunnel(8), A, new Goal.At(new Pos(14, 1, 0)));
        none(floodedTunnel(40), A, new Goal.At(new Pos(46, 1, 0)));
    }

    @Test void prefersDryTunnelToOneThatFloods() {
        Grid w = new Grid().fill(2, 1, -1, 8, 2, 5, STONE).fill(1, 3, -2, 9, 40, 6, BEDROCK);
        w.fill(1, 1, -2, 9, 2, -2, BEDROCK).fill(1, 1, 6, 9, 2, 6, BEDROCK);
        w.fill(3, 1, -1, 7, 1, -1, Cell.WATER);
        for (int z = -60; z <= 60; z++) {
            if (z < -1 || z > 5) {
                w.fill(5, 1, z, 5, 60, z, BEDROCK);
            }
        }
        Path p = find(w, A, new Goal.At(new Pos(10, 1, 0)));
        assertTrue(broken(w, p).stream().allMatch(b -> b.z() > 0), broken(w, p).toString());
    }

    @Test void columnInLakeEndsAtTheSurface() {
        Grid w = new Grid().fill(1, -5, -20, 40, 0, 20, Cell.WATER);
        assertEquals(new Pos(20, 0, 0), find(w, A, new Goal.Column(20, 0)).end());
        Path dive = find(w, new Pos(20, -5, 0), new Goal.Column(20, 0));
        assertEquals(0, dive.end().y());
    }

    @Test void neverEntersLava() {
        none(new Grid().corridor(10, 3).fill(5, 1, 0, 5, 1, 0, Cell.LAVA), A, new Goal.At(new Pos(10, 1, 0)));
        none(new Grid().corridor(10, 3).fill(5, 0, 0, 5, 0, 0, Cell.LAVA), A, new Goal.At(new Pos(10, 1, 0)));
    }

    @Test void neverDigsIntoBlockHoldingBackLava() {
        Grid w = new Grid().corridor(10, 2).fill(5, 1, 0, 5, 2, 0, STONE);
        find(w, A, new Goal.At(new Pos(10, 1, 0)));
        w.fill(5, 3, 0, 5, 3, 0, Cell.LAVA);
        none(w, A, new Goal.At(new Pos(10, 1, 0)));
    }

    @Test void digsDownStepByStep() {
        Grid w = new Grid().fill(-3, -10, -3, 3, 0, 3, STONE);
        Path p = find(w, A, new Goal.Touching(List.of(new Pos(0, -6, 0))));
        assertFalse(broken(w, p).isEmpty());
        assertFalse(broken(w, p).contains(new Pos(0, -6, 0)));
    }

    @Test void neverDigsDownIntoDeepShaft() {
        Grid w = new Grid().fill(-1, -21, -1, 1, 4, 1, BEDROCK).fill(0, 1, 0, 0, 3, 0, Cell.AIR);
        w.fill(0, 0, 0, 0, 0, 0, STONE).fill(0, -20, 0, 0, -1, 0, Cell.AIR);
        none(w, A, new Goal.At(new Pos(0, -20, 0)));
    }

    @Test void digsStaircaseUp() {
        Grid w = new Grid().fill(1, 1, -8, 12, 12, 8, STONE);
        Path p = find(w, A, new Goal.Touching(List.of(new Pos(6, 7, 0))));
        assertTrue(uses(p, Move.UP));
    }

    @Test void countsSandThatFallsIntoTheTunnel() {
        Grid w = new Grid().corridor(10, 2).fill(5, 1, 0, 5, 2, 0, STONE);
        w.fill(5, 3, 0, 5, 4, 0, SAND);
        find(w, A, new Goal.At(new Pos(10, 1, 0)));
        w.fill(5, 4, 0, 5, 4, 0, new Cell(false, 1, false, false, false, true, false, true, Cell.NEVER));
        none(w, A, new Goal.At(new Pos(10, 1, 0)));
    }

    @Test void usesLadderAndDoor() {
        Grid w = new Grid().corridor(6, 9).fill(3, 1, 0, 6, 6, 0, BEDROCK).fill(2, 1, 0, 2, 6, 0, Cell.LADDER);
        assertTrue(uses(find(w, A, new Goal.At(new Pos(6, 7, 0))), Move.CLIMB_UP));
        assertTrue(uses(find(w, new Pos(6, 7, 0), new Goal.At(A)), Move.CLIMB_DOWN));
        Grid d = new Grid().corridor(6, 2).fill(3, 1, 0, 3, 2, 0, Cell.DOOR);
        assertTrue(broken(d, find(d, A, new Goal.At(new Pos(6, 1, 0)))).isEmpty());
    }

    @Test void doesNotLetGoOfOneVineToReachTheNextOneAroundACorner() {
        Grid w = new Grid().fill(-1, -1, -2, 5, 12, 3, BEDROCK).fill(0, 1, 0, 0, 2, 0, Cell.AIR).fill(1, 1, 0, 2, 9, 1, Cell.AIR)
                .fill(1, 1, 0, 1, 5, 0, Cell.LADDER).fill(2, 5, 1, 2, 7, 1, Cell.LADDER).fill(3, 7, 1, 3, 8, 1, Cell.AIR);
        none(w, A, new Goal.At(new Pos(3, 7, 1)));
        w.fill(2, 5, 0, 2, 5, 0, Cell.LADDER);
        Path path = find(w, A, new Goal.At(new Pos(3, 7, 1)));
        assertFalse(uses(path, Move.DIAGONAL), path.toString());
    }

    @Test void climbsScaffoldingAndWalksOverIt() {
        Grid w = new Grid().corridor(6, 9).fill(4, 1, 0, 6, 6, 0, BEDROCK).fill(2, 1, 0, 3, 6, 0, Cell.SCAFFOLDING);
        Path up = find(w, A, new Goal.At(new Pos(6, 7, 0))), down = find(w, new Pos(6, 7, 0), new Goal.At(A));
        assertTrue(uses(up, Move.CLIMB_UP));
        assertTrue(uses(down, Move.CLIMB_DOWN));
        assertTrue(down.steps().stream().anyMatch(s -> s.pos().equals(new Pos(3, 7, 0))), down.toString());
        assertEquals(-1, up.broken(w, 0, 100));
        assertEquals(-1, down.broken(w, 0, 100));
        assertTrue(broken(w, up).isEmpty());
    }

    @Test void doesNotFallIntoScaffolding() {
        // Its top holds whoever comes from above, so the way down leads through each one.
        Grid w = new Grid().corridor(6, 9).fill(0, 1, 0, 1, 6, 0, BEDROCK).fill(2, 1, 0, 2, 5, 0, Cell.SCAFFOLDING);
        Path p = find(w, new Pos(0, 7, 0), new Goal.At(new Pos(4, 1, 0)));
        assertTrue(p.steps().stream().anyMatch(s -> s.pos().equals(new Pos(2, 6, 0)) || s.move() == Move.LEAP), p.toString());
    }

    @Test void picksTheReachableTarget() {
        Grid w = new Grid().fill(2, 1, -2, 6, 5, 2, BEDROCK);
        Pos buried = new Pos(4, 2, 0), free = new Pos(-20, 1, 0);
        Path p = find(w, A, new Goal.Touching(List.of(buried, free)));
        assertEquals(-19, p.end().x());
    }

    @Test void stopsShortOfMobAndTouchesBlock() {
        Path near = find(new Grid(), A, new Goal.Near(new Pos(10, 1, 0), 2));
        assertEquals(new Pos(8, 1, 0), near.end());
        assertEquals(new Pos(9, 1, 0), find(new Grid().fill(10, 1, 0, 10, 1, 0, STONE), A,
                new Goal.Touching(List.of(new Pos(10, 1, 0)))).end());
    }

    @Test void entersABoxAtItsNearestSide() {
        Goal room = new Goal.Within(new Pos(8, 1, -3), new Pos(12, 3, 3), false);
        assertEquals(new Pos(8, 1, 0), find(new Grid(), A, room).end());
        assertFalse(room.reached(8, 4, 0));
        assertEquals(new Pos(8, 1, 0), room.place(new Pos(0, 1, 0)));
        Goal open = Goal.Within.above(8, -3, 12, 3, 0);
        assertEquals(new Pos(8, 1, 0), find(new Grid(), A, open).end());
        assertFalse(open.reached(9, -1, 0));
        assertEquals(new Pos(8, 70, 3), open.place(new Pos(-5, 70, 9)));
        assertEquals(0, open.estimate(9, 200, 0));
    }

    @Test void givesPartialPathAtEdgeOfLoadedWorld() {
        Grid w = new Grid();
        w.limit = 20;
        Search s = run(w, A, new Goal.Column(100, 0));
        assertEquals(Search.Status.LIMIT, s.status());
        assertTrue(s.expanded() < 200, "searched " + s.expanded());
        assertNotNull(s.path());
        assertFalse(s.path().complete());
        assertTrue(s.path().end().x() >= 17, s.path().end().toString());
    }

    /** Only the area around the player is loaded, as in the game, and the goal is far outside it. */
    @Test void longTripIsMadeInStages() {
        Grid w = new Grid();
        w.fill(90, 1, -30, 90, 6, 25, BEDROCK).fill(400, 1, -30, 404, 3, 30, STONE);
        Pos goal = new Pos(1500, 1, 700);
        Pos at = A;
        for (int stage = 0; stage < 60; stage++) {
            Pos here = at;
            CellSource loaded = (x, y, z) -> Math.abs(x - here.x()) > 80 || Math.abs(z - here.z()) > 80
                    ? Cell.UNLOADED : w.cells.getOrDefault(new Pos(x, y, z), y <= 0 ? BEDROCK : Cell.AIR);
            Search s = run(loaded, at, new Goal.Touching(List.of(goal)));
            assertNotNull(s.path(), "stuck at " + at);
            at = s.path().end();
            if (s.path().complete()) {
                return;
            }
        }
        fail("only got to " + at);
    }

    @Test void spiralVisitsEveryCellOnceRingByRing() {
        Spiral spiral = new Spiral();
        java.util.Set<Pos> seen = new java.util.HashSet<>();
        int ring = 0;
        for (int i = 0; i < 21 * 21; i++) {
            assertTrue(seen.add(new Pos(spiral.x(), 0, spiral.z())));
            assertEquals(Math.max(Math.abs(spiral.x()), Math.abs(spiral.z())), spiral.ring());
            assertTrue(spiral.ring() >= ring);
            ring = spiral.ring();
            spiral.advance();
        }
        assertEquals(10, ring);
    }

    @Test void nodeLimitGivesPartialPath() {
        Search s = new Search(new Grid(), A, new Goal.At(new Pos(500, 1, 3)), WALKER, 100, 1.2);
        while (s.advance(1_000_000) == Search.Status.RUNNING) { }
        assertEquals(Search.Status.LIMIT, s.status());
        assertTrue(s.path().end().x() > 20);
    }

    /** On random terrain every returned step must be physically possible and must respect protected blocks. */
    @Test void randomTerrainPathsAreAlwaysValid() {
        int found = 0;
        for (int seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            Grid w = new Grid();
            for (int x = -10; x <= 10; x++) {
                for (int z = -10; z <= 10; z++) {
                    for (int y = -3; y <= 5; y++) {
                        double v = r.nextDouble();
                        Cell c = v < .55 - .05 * y ? (r.nextInt(4) == 0 ? BEDROCK : STONE)
                                : v < .60 ? Cell.WATER : v < .63 ? Cell.LAVA : v < .65 ? SAND : Cell.AIR;
                        w.cells.put(new Pos(x, y, z), c);
                    }
                }
            }
            w.limit = 10;
            w.fill(-10, 6, -10, 10, 6, -10, Cell.AIR);
            Search s = run(w, new Pos(-8, 7, -8), new Goal.Column(8, 8));
            if (s.status() != Search.Status.FOUND) {
                continue;
            }
            found++;
            Path p = s.path();
            for (int i = 1; i < p.steps().size(); i++) {
                Pos a = p.steps().get(i - 1).pos(), b = p.steps().get(i).pos();
                Move m = p.steps().get(i).move();
                assertTrue(Math.abs(a.x() - b.x()) <= (m == Move.LEAP ? 2 : 1));
                assertTrue(b.y() - a.y() <= 1);
                Cell feet = w.get(b.x(), b.y(), b.z());
                assertFalse(feet.danger() || w.get(b.x(), b.y() + 1, b.z()).danger(), "danger, seed " + seed);
                assertTrue(feet.water() || a.y() - b.y() <= 3, "fall, seed " + seed);
            }
            assertFloorsRemain(w, p, "seed " + seed);
            for (Pos b : broken(w, p)) {
                assertTrue(w.get(b.x(), b.y(), b.z()).breakTicks() < Cell.NEVER, "protected, seed " + seed);
            }
        }
        assertTrue(found > 50, "only " + found + " paths");
    }

    static Skills builder(int blocks) {
        return new Skills(3, false, false, 180, leap -> false, blocks, false);
    }

    static long placed(Path p) {
        return p.steps().stream().filter(s -> s.move().places()).count();
    }

    /** Two ledges with a gap that is too deep to climb out of. */
    static Grid gap(int width) {
        return new Grid().corridor(20 + width, 12).fill(0, 1, 0, 5, 6, 0, BEDROCK).fill(6 + width, 1, 0, 20 + width, 6, 0, BEDROCK);
    }

    @Test void bridgesAGapWithBlocks() {
        Grid w = gap(5);
        Goal over = new Goal.At(new Pos(15, 7, 0));
        Search s = run(w, new Pos(2, 7, 0), over, builder(4));
        assertEquals(Search.Status.FOUND, s.status());
        // The last gap is left open and jumped over.
        assertEquals(4, placed(s.path()));
        assertNotEquals(Search.Status.FOUND, run(w, new Pos(2, 7, 0), over, builder(3)).status());
        none(w, new Pos(2, 7, 0), over);
    }

    @Test void pillarsUpWithBlocks() {
        Grid w = new Grid().corridor(10, 12).fill(6, 1, 0, 10, 6, 0, BEDROCK);
        Goal up = new Goal.At(new Pos(8, 7, 0));
        Search s = run(w, new Pos(2, 1, 0), up, builder(20));
        assertEquals(Search.Status.FOUND, s.status());
        assertTrue(uses(s.path(), Move.PILLAR));
        assertTrue(placed(s.path()) <= 6);
        none(w, new Pos(2, 1, 0), up);
    }

    @Test void prefersAShortWayRoundToPlacingBlocks() {
        Grid w = new Grid().fill(3, 0, -4, 4, 0, 4, Cell.AIR).fill(3, -5, -4, 4, -1, 4, Cell.AIR);
        Search s = run(w, new Pos(0, 1, 0), new Goal.At(new Pos(7, 1, 0)), builder(64));
        assertEquals(0, placed(s.path()));
    }

    @Test void doesNotBuildInDangerOrWhereItIsForbidden() {
        Grid w = gap(5).fill(6, 6, 0, 10, 6, 0, Cell.LAVA).fill(0, 9, 0, 25, 12, 0, BEDROCK);
        assertNotEquals(Search.Status.FOUND, run(w, new Pos(2, 7, 0), new Goal.At(new Pos(15, 7, 0)), builder(64)).status());
    }

    @Test void worthwhileDiggingDependsOnTheEffort() {
        Goal goal = new Goal.At(new Pos(6, 1, 0));
        for (double effort : new double[] {1, 5}) {
            Cell wall = new Cell(false, 1, false, false, false, false, false, true, 10, effort, 1);
            Grid w = new Grid().fill(3, 1, -9, 3, 9, 9, wall);
            Path p = find(w, new Pos(0, 1, 0), goal);
            assertEquals(effort == 1, !broken(w, p).isEmpty(), "effort " + effort);
        }
    }

    @Test void getsOutIntoTheOpenBeforeGoingOn() {
        // Rock up to y=30 with a long cave at the bottom that leads towards the goal.
        Grid w = new Grid().fill(-40, 1, -40, 120, 30, 40, STONE).fill(0, 1, 0, 60, 2, 0, Cell.AIR);
        Goal.Heights heights = (x, z) -> x >= -40 && x <= 120 && Math.abs(z) <= 40 ? 31 : 1;
        Goal out = new Goal.Surface(heights, new Goal.At(new Pos(75, 31, 0)));
        Search s = run(w, new Pos(0, 1, 0), out, builder(64));
        assertEquals(Search.Status.FOUND, s.status());
        assertTrue(s.path().end().y() >= 28 && s.path().end().x() < 40, "ends at " + s.path().end());
    }

    @Test void theBottomOfARavineIsNotTheSurface() {
        Goal.Heights heights = (x, z) -> Math.abs(z) <= 3 ? 1 : 40;
        Goal out = new Goal.Surface(heights, new Goal.At(new Pos(75, 40, 0)));
        assertFalse(out.reached(0, 1, 0));
        assertTrue(out.reached(0, 40, 5));
    }

    /** Rock with a lake in it that is three deep, and room for the player to stand at the shore. */
    private static Grid rockyLake() {
        return new Grid().fill(-10, -12, -10, 20, 0, 10, STONE).fill(3, -2, -6, 15, 0, 6, Cell.WATER);
    }

    private static void staysDry(Grid w, Path p) {
        for (Step s : p.steps()) {
            Pos at = s.pos();
            assertFalse(w.get(at.x(), at.y() + 1, at.z()).water(), "head under water at " + at);
        }
    }

    @Test
    void digsBelowALakeFromTheShore() {
        Grid w = rockyLake();
        for (Skills skills : List.of(WALKER, PARKOUR)) {
            Search s = run(w, new Pos(0, 1, 0), new Goal.At(new Pos(7, -6, 0)), skills);
            assertEquals(Search.Status.FOUND, s.status());
            staysDry(w, s.path());
        }
    }

    @Test
    void swimsToTheShoreToDigBelowALake() {
        Grid w = rockyLake();
        Path p = find(w, new Pos(7, 0, 0), new Goal.At(new Pos(7, -7, 0)));
        staysDry(w, p);
    }

    @Test
    void digsUnderWaterWhenThereIsNoOtherWay() {
        Grid w = new Grid().fill(-10, -12, -10, 20, 0, 10, BEDROCK).fill(3, -1, -6, 15, 0, 6, Cell.WATER).fill(7, -2, 0, 7, -2, 0, STONE);
        find(w, new Pos(0, 1, 0), new Goal.At(new Pos(7, -2, 0)));
        // All the way down the shaft would be full of water.
        w.fill(7, -9, 0, 7, -2, 0, STONE);
        assertNotEquals(Search.Status.FOUND, run(w, new Pos(0, 1, 0), new Goal.At(new Pos(7, -9, 0))).status());
        assertEquals(Search.Status.FOUND, run(w, new Pos(0, 1, 0), new Goal.At(new Pos(7, -9, 0)),
                new Skills(3, false, false, Double.POSITIVE_INFINITY, leap -> false)).status());
    }

    /** A lake with a way round it along one side. */
    private static Grid lake(int length, int width) {
        return new Grid().fill(3, -3, -4, 3 + length, 0, width, Cell.WATER);
    }

    @Test void crossesALakeInABoat() {
        Grid w = lake(80, 60);
        Goal goal = new Goal.At(new Pos(90, 1, 25));
        Search swims = run(w, new Pos(0, 1, 25), goal, PARKOUR);
        Search rows = run(w, new Pos(0, 1, 25), goal, new Skills(3, false, true, 180, leap -> false, 0, true));
        assertEquals(Search.Status.FOUND, rows.status());
        long wet = rows.path().steps().stream().filter(s -> w.get(s.pos().x(), s.pos().y(), s.pos().z()).water()).count();
        long before = swims.path().steps().stream().filter(s -> w.get(s.pos().x(), s.pos().y(), s.pos().z()).water()).count();
        assertTrue(wet >= 70, wet + " steps in the water with a boat");
        assertTrue(before <= wet, before + " steps in the water without");
    }

    @Test void aBoatNeedsOpenWater() {
        Grid w = lake(10, 10).fill(6, 2, 3, 6, 2, 3, STONE);
        assertTrue(Search.isOpenWater(w, 8, 0, 6));
        assertFalse(Search.isOpenWater(w, 3, 0, 6), "beside the bank");
        assertFalse(Search.isOpenWater(w, 7, 0, 4), "something overhead");
        assertFalse(Search.isOpenWater(w, 8, -1, 6), "below the surface");
    }

    @Test void goesRoundSoulSand() {
        Cell soulSand = new Cell(false, 0.875, false, false, false, false, false, true, Cell.NEVER, 1, 2.1);
        Grid w = new Grid().fill(2, 0, -3, 30, 0, 3, soulSand);
        Path p = find(w, new Pos(0, 1, 0), new Goal.At(new Pos(32, 1, 0)));
        long slow = p.steps().stream().filter(s -> w.get(s.pos().x(), 0, s.pos().z()) == soulSand).count();
        assertTrue(slow < 4, slow + " steps on soul sand");
    }

    @Test void doesNotDropOrLeapOntoAField() {
        Cell field = new Cell(false, 0.9375, false, false, false, false, false, true, Cell.NEVER, 1, 1, true);
        Grid w = new Grid().fill(-9, 1, -9, 0, 1, 9, BEDROCK).fill(1, 0, -5, 9, 0, 5, field);
        Path p = find(w, new Pos(0, 2, 0), new Goal.At(new Pos(9, 1, 0)));
        assertTrue(p.steps().stream().noneMatch(s -> s.move() == Move.DROP && w.get(s.pos().x(), 0, s.pos().z()) == field), "drops onto the field");
        Grid ditch = new Grid().fill(3, 0, -4, 3, 0, 4, Cell.WATER).fill(3, -1, -4, 3, -1, 4, BEDROCK).fill(4, 0, -9, 9, 0, 9, field);
        Path q = run(ditch, new Pos(0, 1, 0), new Goal.At(new Pos(8, 1, 0)), PARKOUR).path();
        assertFalse(uses(q, Move.LEAP), "leaps onto the field");
    }

    @Test void climbsRatherThanGoingALongWayRound() {
        Grid w = new Grid().fill(4, 1, -40, 5, 3, 40, BEDROCK);
        assertTrue(placed(run(w, new Pos(0, 1, 0), new Goal.At(new Pos(9, 1, 0)), builder(64)).path()) > 0);
    }

    @Test void columnsAgreeWithTheBlocks() {
        Random random = new Random(7);
        Cell[] kinds = {Cell.AIR, Cell.AIR, STONE, SLAB, Cell.WATER, Cell.LAVA, Cell.DOOR};
        Grid w = new Grid();
        for (int i = 0; i < 4000; i++) {
            w.cells.put(new Pos(random.nextInt(40) - 20, random.nextInt(60) - 30, random.nextInt(40) - 20), kinds[random.nextInt(kinds.length)]);
        }
        Columns columns = new Columns(w);
        CellCache cache = new CellCache();
        for (int i = 0; i < 20_000; i++) {
            int x = random.nextInt(40) - 20, y = random.nextInt(60) - 30, z = random.nextInt(40) - 20;
            int landings = columns.landings(x, y, z, 5);
            boolean free = true, danger = false;
            for (int n = 0; n < 5; n++) {
                Cell c = w.get(x, y - n, z);
                assertEquals(c.top() >= 0.9 && !c.danger(), (landings >> n & 1) != 0);
                danger |= n < 4 && c.danger();
                Cell up = w.get(x, y + n, z);
                free &= n > 2 || up.passable() && !up.danger() && !up.water();
            }
            assertEquals(free, columns.isFree(x, y, z));
            assertEquals(danger, columns.hasDanger(x, y, z, 4));
            Cell kept = cache.get(x, y, z);
            assertTrue(kept == null || kept == w.get(x, y, z));
            cache.put(x, y, z, w.get(x, y, z));
            assertSame(w.get(x, y, z), cache.get(x, y, z));
        }
    }

    @Test void columnsNoticeWhatIsNotLoaded() {
        Grid w = new Grid();
        w.limit = 10;
        Columns columns = new Columns(w);
        columns.landings(5, 1, 5, 5);
        assertFalse(columns.sawUnloaded());
        columns.landings(11, 1, 5, 5);
        assertTrue(columns.sawUnloaded());
        assertFalse(columns.sawUnloaded());
    }

    @Test void knowsAWayToSetOffOnBeforeItIsDone() {
        Grid w = new Grid().fill(40, 1, -60, 40, 9, 60, BEDROCK);
        Search s = new Search(w, new Pos(0, 1, 0), new Goal.At(new Pos(60, 1, 0)), WALKER, 200_000, 1.2);
        assertNull(s.preview());
        while (s.expanded() < 300) {
            assertEquals(Search.Status.RUNNING, s.advance(0));
        }
        Path early = s.preview();
        assertFalse(early.complete());
        assertTrue(early.end().x() > 20);
        while (s.advance(Long.MAX_VALUE) == Search.Status.RUNNING) { }
        assertEquals(Search.Status.FOUND, s.status());
    }

    @Test void doesNotDigDownOntoLooseGravel() {
        Cell gravel = new Cell(false, 1, false, false, false, true, false, true, 5);
        Grid w = new Grid().fill(-1, -9, -1, 1, 4, 1, BEDROCK).fill(0, 1, 0, 0, 3, 0, Cell.AIR)
                .fill(0, 0, 0, 0, 0, 0, Cell.solid(5)).fill(0, -1, 0, 0, -1, 0, gravel);
        Pos from = new Pos(0, 1, 0), to = new Pos(0, 0, 0);
        assertTrue(uses(find(w, from, new Goal.At(to)), Move.DIG_DOWN));
        w.fill(0, -8, 0, 0, -2, 0, Cell.AIR);
        none(w, from, new Goal.At(to));
    }

    @Test void doesNotDigAwayWhatAVineHangsFrom() {
        Grid w = new Grid().fill(-1, -9, -1, 1, 4, 1, BEDROCK).fill(0, 1, 0, 0, 3, 0, Cell.AIR)
                .fill(0, 0, 0, 0, 0, 0, Cell.solid(5)).fill(0, -8, 0, 0, -1, 0, Cell.AIR);
        w.fill(0, -3, 0, 0, -1, 0, Cell.LADDER);
        none(w, new Pos(0, 1, 0), new Goal.At(new Pos(0, -1, 0)));
    }

    static final Skills HORSE = new Skills(new Mount(0.225, 0.7, 0, 6, true), leap -> false);

    @Test void aHorseNeedsTwoBlocksOfRoom() {
        Grid w = new Grid().fill(4, 1, -30, 4, 9, 30, BEDROCK).fill(4, 1, 0, 4, 9, 0, Cell.AIR).fill(4, 1, 20, 4, 9, 21, Cell.AIR);
        Search s = run(w, new Pos(0, 1, 0), new Goal.At(new Pos(9, 1, 0)), HORSE);
        assertEquals(Search.Status.FOUND, s.status());
        assertTrue(s.path().steps().stream().anyMatch(step -> step.pos().equals(new Pos(4, 1, 20))), s.path().toString());
        // The rider's head needs three blocks.
        w.fill(4, 3, 20, 4, 3, 21, BEDROCK);
        assertTrue(run(w, new Pos(0, 1, 0), new Goal.At(new Pos(9, 1, 0)), HORSE).path().steps().stream()
                .noneMatch(step -> step.pos().equals(new Pos(4, 1, 20))));
    }

    @Test void aHorseJumpsAsFarAsItCan() {
        Ride strong = new Ride(new Grid().fill(4, -20, -30, 6, 0, 30, Cell.AIR), HORSE.mount());
        // Half of the horse is over the edge at both ends.
        assertEquals(new Pos(6, 1, 0), strong.jump(3, 1, 0, 1, 0).to());
        assertEquals(new Pos(3, 1, 0), strong.jump(6, 1, 0, -1, 0).to());
        Grid wall = new Grid().fill(4, 1, -30, 4, 2, 30, BEDROCK);
        assertEquals(new Pos(4, 3, 0).x(), new Ride(wall, HORSE.mount()).jump(2, 1, 0, 1, 0).to().x(), 1);
        assertNull(new Ride(wall, new Mount(0.225, 0.4, 0, 6, true)).jump(2, 1, 0, 1, 0));
    }

    @Test void aHorseGetsOverAFence() {
        Cell fence = new Cell(false, 0, false, false, false, false, false, true, 5);
        Grid w = new Grid().fill(4, 1, -30, 4, 1, 30, fence);
        Search s = run(w, new Pos(0, 1, 0), new Goal.At(new Pos(9, 1, 0)), HORSE);
        assertEquals(Search.Status.FOUND, s.status());
        assertEquals(1, s.path().steps().stream().filter(step -> step.move() == Move.HURDLE).count());
        Skills weak = new Skills(new Mount(0.225, 0.42, 0, 6, true), leap -> false);
        assertTrue(run(w, new Pos(0, 1, 0), new Goal.At(new Pos(9, 1, 0)), weak).path().steps().stream()
                .noneMatch(step -> step.move() == Move.HURDLE));
    }
}
