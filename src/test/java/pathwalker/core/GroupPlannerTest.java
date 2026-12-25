package pathwalker.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GroupPlannerTest {
    private static GroupPlanner<String> group(Map<String, Integer> spare) {
        return new GroupPlanner<>((item, amount, carried, made) -> {
            // Tools and the table made before are there for the next ones.
            Map<String, Integer> all = new HashMap<>(carried);
            made.stream().filter(m -> m.contains("pickaxe") || m.equals("table") || m.equals("furnace")).forEach(m -> all.putIfAbsent(m, 1));
            return SupplyPlannerTest.plan(item, amount, all);
        }, spare);
    }

    private static void finish(GroupPlanner<String> group) {
        while (!group.isDone()) {
            group.advance();
        }
    }

    @Test
    void addsUpRawMaterials() {
        var group = group(Map.of("wooden pickaxe", 1, "coal", 9, "furnace", 1, "table", 1));
        group.make("oak planks", 40);
        group.make("stone", 10);
        group.make("stick", 8);
        group.make("smooth stone", 6);
        group.gather("oak log", 3);
        finish(group);
        assertEquals(Map.of("oak log", 3 + 10 + 1, "cobble", 16), group.gather());
        assertEquals(Map.of("stone", 16, "smooth stone", 6), group.smelt());
        assertEquals(List.of("stone", "smooth stone"), List.copyOf(group.smelt().keySet()));
        assertEquals(List.of("oak planks", "stick", "stone", "smooth stone"), group.goals().stream().map(GroupPlanner.Goal::item).toList());
    }

    @Test
    void usesWhatIsThereOnce() {
        var group = group(Map.of("oak log", 2, "table", 1));
        group.make("oak planks", 8);
        group.make("stick", 4);
        finish(group);
        assertEquals(Map.of("oak log", 1), group.gather());
        assertEquals(Map.of("oak log", 2), group.goals().get(0).used());
    }

    @Test
    void usesWhatIsLeftOver() {
        var group = group(Map.of("table", 1));
        group.make("stick", 2);
        group.make("oak planks", 2);
        finish(group);
        // One log makes four planks, of which the sticks take two.
        assertEquals(Map.of("oak log", 1), group.gather());
    }

    @Test
    void leavesOutWhatIsImpossible() {
        var group = group(Map.of("string", 3, "stick", 9, "table", 1));
        group.make("bow", 4);
        group.make("oak planks", 4);
        finish(group);
        assertEquals(1, group.goals().get(0).amount());
        assertEquals(Map.of("oak log", 1), group.gather());
    }
}
