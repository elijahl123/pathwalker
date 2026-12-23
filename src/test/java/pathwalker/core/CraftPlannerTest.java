package pathwalker.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import pathwalker.core.CraftPlanner.Part;
import pathwalker.core.CraftPlanner.Plan;
import pathwalker.core.CraftPlanner.Recipe;

class CraftPlannerTest {
    private static final Part<String> PLANKS = new Part<>("any planks", List.of("oak planks", "birch planks"));

    private static final List<Recipe<String>> RECIPES = List.of(
            recipe(1, 1, "oak planks", 4, one("oak log")),
            recipe(1, 1, "birch planks", 4, one("birch log")),
            recipe(1, 2, "stick", 4, PLANKS, PLANKS),
            recipe(2, 2, "table", 1, PLANKS, PLANKS, PLANKS, PLANKS),
            recipe(3, 3, "diamond pickaxe", 1, one("diamond"), one("diamond"), one("diamond"), empty(), one("stick"),
                    empty(), empty(), one("stick"), empty()),
            recipe(1, 1, "diamond", 9, one("diamond block")),
            recipe(3, 3, "diamond block", 1, nine("diamond")));

    private static Part<String> one(String item) {
        return new Part<>(item, List.of(item));
    }

    private static Part<String> empty() {
        return new Part<>("", List.of());
    }

    @SuppressWarnings("unchecked")
    private static Part<String>[] nine(String item) {
        Part<String>[] parts = new Part[9];
        Arrays.fill(parts, one(item));
        return parts;
    }

    @SafeVarargs
    private static Recipe<String> recipe(int width, int height, String result, int count, Part<String>... parts) {
        return new Recipe<>(width, height, List.of(parts), result, count);
    }

    private static Plan<String> plan(String item, int amount, Map<String, Integer> carried) {
        return new CraftPlanner<String>(CraftPlannerTest::making).plan(item, amount, carried);
    }

    private static Collection<Recipe<String>> making(String item) {
        return RECIPES.stream().filter(r -> r.result().equals(item)).toList();
    }

    private static List<String> results(Plan<String> plan) {
        return plan.steps().stream().map(s -> s.recipe().result()).toList();
    }

    @Test void usesWhatIsCarried() {
        Plan<String> plan = plan("diamond pickaxe", 1, Map.of("diamond", 5, "stick", 2));
        assertEquals(List.of("diamond pickaxe"), results(plan));
        assertEquals(2, plan.left().get("diamond"));
        assertNull(plan.steps().get(0).items().get(3));
    }

    @Test void makesPartsFromLogs() {
        Plan<String> plan = plan("diamond pickaxe", 1, Map.of("diamond", 3, "birch log", 1));
        assertEquals(List.of("birch planks", "stick", "diamond pickaxe"), results(plan));
        assertEquals(2, plan.left().get("birch planks"));
        assertEquals(2, plan.left().get("stick"));
    }

    @Test void listsWhatIsMissing() {
        Plan<String> plan = plan("diamond pickaxe", 2, Map.of("diamond", 4, "stick", 1));
        assertFalse(plan.isPossible());
        assertTrue(plan.steps().isEmpty());
        assertEquals(Map.of("diamond", 2, "stick", 3), plan.missing());
    }

    @Test void neverGoesInCircles() {
        assertEquals(Map.of("diamond", 9), plan("diamond block", 1, Map.of("stick", 64)).missing());
        assertEquals(Map.of("diamond block", 1), plan("diamond", 1, Map.of("diamond", 8)).missing());
    }

    @Test void takesPartsOutOfBlocks() {
        assertEquals(List.of("diamond", "diamond pickaxe"),
                results(plan("diamond pickaxe", 1, Map.of("diamond block", 1, "stick", 2))));
    }

    @Test void repeatsUntilThereAreEnough() {
        Plan<String> plan = plan("stick", 9, Map.of("oak planks", 6));
        assertEquals(3, plan.steps().size());
        assertEquals(12, plan.left().get("stick"));
    }

    @Test void mixesKindsWhenNoneIsEnough() {
        assertTrue(plan("table", 1, Map.of("oak planks", 2, "birch planks", 2)).isPossible());
    }

    @Test void knowsWhatFitsTheInventoryGrid() {
        assertTrue(making("table").iterator().next().fits(2, 2));
        assertFalse(making("diamond pickaxe").iterator().next().fits(2, 2));
    }

    @Test void noRecipe() {
        assertNull(plan("bedrock", 1, Map.of()));
    }
}
