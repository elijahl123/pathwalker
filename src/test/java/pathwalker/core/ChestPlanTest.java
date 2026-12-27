package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import pathwalker.core.ChestPlan.Need;

class ChestPlanTest {
    private static List<Need<String>> group(String kind, int slots) {
        return List.of(new Need<>(kind, slots));
    }

    @Test
    void keepsGroupsWholeWhenThereIsRoom() {
        assertEquals(List.of(Map.of("a", 20), Map.of("b", 10)),
                ChestPlan.divide(List.of(27, 27), List.of(group("a", 20), group("b", 10))));
    }

    @Test
    void splitsWhenThereIsNoRoomToSpare() {
        assertEquals(List.of(Map.of("a", 20, "b", 7), Map.of("b", 20, "c", 7)),
                ChestPlan.divide(List.of(27, 27), List.of(group("a", 20), group("b", 27), group("c", 7))));
    }

    @Test
    void spreadsWhatIsTooMuchForOneChest() {
        assertEquals(List.of(Map.of("a", 27), Map.of("a", 27), Map.of("a", 6, "b", 1)),
                ChestPlan.divide(List.of(27, 27, 27), List.of(group("a", 60), group("b", 1))));
    }

    @Test
    void refusesWhatDoesNotFit() {
        assertThrows(IllegalArgumentException.class, () -> ChestPlan.divide(List.of(27), List.of(group("a", 28))));
    }

    @Test
    void keepsPickyThingsOutOfSomeChests() {
        assertEquals(List.of(Map.of("a", 27), Map.of("box", 3, "b", 10)),
                ChestPlan.divide(List.of(27, 27), List.of(false, true), List.of(group("box", 3)), List.of(group("a", 27), group("b", 10))));
    }

    @Test
    void refusesPickyThingsThatHaveNoPlace() {
        assertThrows(IllegalArgumentException.class, () -> ChestPlan.divide(List.of(27, 2), List.of(false, true), List.of(group("box", 3)), List.of()));
    }
}
