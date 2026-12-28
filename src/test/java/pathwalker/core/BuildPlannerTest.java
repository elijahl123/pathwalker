package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BuildPlannerTest {
    private static final Pos START = new Pos(0, 1, 6);

    /** Level ground at height 0 with nothing on it. */
    private static BuildPlanner.Site meadow() {
        BuildPlanner.Site site = new BuildPlanner.Site(new Pos(-10, 0, -10), new Pos(10, 12, 10));
        for (int i = 0; i < site.size(); i++) {
            site.set(i, site.at(i).y() == 0 ? BuildPlanner.SOLID : BuildPlanner.FREE);
        }
        return site;
    }

    private static BuildPlanner.Part block(int x, int y, int z) {
        return new BuildPlanner.Part(new Pos(x, y, z), BuildPlanner.SOLID, null, 0, false);
    }

    private static List<BuildPlanner.Part> box(int x1, int y1, int z1, int x2, int y2, int z2) {
        List<BuildPlanner.Part> parts = new ArrayList<>();
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                for (int z = z1; z <= z2; z++) {
                    parts.add(block(x, y, z));
                }
            }
        }
        return parts;
    }

    /** By number of ways and not by time, so that it comes out the same everywhere. */
    private static BuildPlanner.Plan plan(BuildPlanner.Site site, List<BuildPlanner.Part> parts, int ways) {
        return new BuildPlanner(site, parts, START).plan(60_000_000_000L, ways, 1);
    }

    private static List<Pos> order(BuildPlanner.Plan plan) {
        return plan.stops().stream().flatMap(s -> s.places().stream()).toList();
    }

    @Test
    void everyBlockIsPlacedOnceAndNeverWhereThePlayerStands() {
        List<BuildPlanner.Part> parts = box(-3, 1, -3, 3, 2, 3);
        BuildPlanner.Plan plan = plan(meadow(), parts, 100);
        List<Pos> order = order(plan);
        assertEquals(List.of(), plan.leftOut());
        assertEquals(parts.size(), order.size());
        assertEquals(parts.size(), new HashSet<>(order).size());
        Set<Pos> placed = new HashSet<>();
        for (BuildPlanner.Stop stop : plan.stops()) {
            Pos feet = stop.feet();
            assertFalse(placed.contains(feet), "stands inside a block at " + feet);
            for (Pos p : stop.places()) {
                assertFalse(p.equals(feet) || p.equals(new Pos(feet.x(), feet.y() + 1, feet.z())), "in its own body at " + p);
                placed.add(p);
            }
        }
    }

    @Test
    void aBlockComesBeforeTheOneAboveIt() {
        List<Pos> order = order(plan(meadow(), box(-2, 1, -2, 2, 3, 2), 100));
        for (Pos p : order) {
            int below = order.indexOf(new Pos(p.x(), p.y() - 1, p.z()));
            assertTrue(below < order.indexOf(p), p + " before the one below it");
        }
    }

    @Test
    void aLowWallTakesNoBlocksToClimbOn() {
        BuildPlanner.Plan plan = plan(meadow(), box(-4, 1, 0, 4, 2, 0), 100);
        assertEquals(List.of(), plan.leftOut());
        assertEquals(0, plan.climbs());
    }

    @Test
    void moreSearchingNeverMakesItWorse() {
        List<BuildPlanner.Part> parts = box(-5, 1, -5, 5, 1, 5);
        double first = plan(meadow(), parts, 1).cost();
        double some = plan(meadow(), parts, 50).cost();
        double many = plan(meadow(), parts, 500).cost();
        assertTrue(some <= first && many <= some, first + ", " + some + ", " + many);
        assertTrue(many < first, "no better after 500 ways than after one: " + many);
    }

    @Test
    void whatHasToHangOnSomethingComesAfterIt() {
        // A carpet that needs the block below it.
        BuildPlanner.Part carpet = new BuildPlanner.Part(new Pos(0, 2, 0), BuildPlanner.FREE, null, 1, false);
        List<Pos> order = order(plan(meadow(), List.of(carpet, block(0, 1, 0)), 20));
        assertEquals(List.of(new Pos(0, 1, 0), new Pos(0, 2, 0)), order);
    }

    @Test
    void whatCannotBePlacedIsSaid() {
        // All around it is stone, so nobody gets to see it.
        BuildPlanner.Site site = meadow();
        for (int x = -1; x <= 1; x++) {
            for (int y = 1; y <= 3; y++) {
                for (int z = -1; z <= 1; z++) {
                    if (x != 0 || y != 2 || z != 0) {
                        site.set(new Pos(x, y, z), BuildPlanner.SOLID);
                    }
                }
            }
        }
        BuildPlanner.Plan plan = plan(site, List.of(block(0, 2, 0), block(5, 1, 5)), 20);
        assertEquals(List.of(new Pos(0, 2, 0)), plan.leftOut());
        assertEquals(List.of(new Pos(5, 1, 5)), order(plan));
    }

    @Test
    void doesNotWallItselfInWhileFillingAnArea() {
        List<BuildPlanner.Part> parts = box(-6, 1, -6, 6, 2, 6);
        BuildPlanner.Site site = meadow();
        // As in the game, nothing else may be put where these go.
        parts.forEach(p -> site.set(p.pos(), BuildPlanner.KEPT));
        BuildPlanner.Plan plan = plan(site, parts, 200);
        assertEquals(List.of(), plan.leftOut());
        assertEquals(0, plan.climbs());
    }

    @Test
    void takesAwayWhatItIsTold() {
        BuildPlanner.Site site = meadow();
        Pos dirt = new Pos(2, 1, 2);
        site.set(dirt, BuildPlanner.SOLID);
        assertEquals(List.of(dirt), order(plan(site, List.of(BuildPlanner.Part.away(dirt)), 20)));
    }
}
