package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BatchesTest {
    private static final Pos START = new Pos(0, 0, 0);

    @Test
    void prefersBlocksThatAreTogether() {
        Pos single = new Pos(-5, 0, 0);
        List<Pos> vein = List.of(new Pos(7, 0, 0), new Pos(8, 1, 0), new Pos(9, 1, 1));
        List<Pos> all = List.of(single, vein.get(0), vein.get(1), vein.get(2));
        assertEquals(Set.copyOf(vein), Set.copyOf(Batches.choose(all, START, 8, p -> 0)));
    }

    @Test
    void doesNotPassByForSomethingFar() {
        Pos single = new Pos(-5, 0, 0);
        List<Pos> all = List.of(single, new Pos(20, 0, 0), new Pos(21, 0, 0), new Pos(22, 0, 0));
        assertEquals(List.of(single), Batches.choose(all, START, 8, p -> 0));
    }

    @Test
    void keepsToTheSize() {
        List<Pos> row = java.util.stream.IntStream.range(1, 30).mapToObj(x -> new Pos(x, 0, 0)).toList();
        assertEquals(row.subList(0, 8), Batches.choose(row, START, 8, p -> 0));
        assertEquals(row.subList(0, 1), Batches.choose(row, START, 1, p -> 0));
    }

    @Test
    void takesWhatTouchesFirst() {
        Pos seed = new Pos(5, 0, 0), far = new Pos(5, 0, 3);
        List<Pos> vein = List.of(new Pos(6, 1, 0), new Pos(7, 2, 0), new Pos(8, 3, 0));
        List<Pos> batch = Batches.around(seed, List.of(seed, far, vein.get(0), vein.get(1), vein.get(2)), 4, p -> 1);
        assertFalse(batch.contains(far));
        assertTrue(batch.containsAll(vein));
    }

    @Test
    void nothingToChooseFrom() {
        assertEquals(List.of(), Batches.choose(List.of(), START, 8, p -> 0));
    }
}
