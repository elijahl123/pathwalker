package pathwalker.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import pathwalker.core.CraftPlanner.Part;
import pathwalker.core.CraftPlanner.Recipe;
import pathwalker.core.SupplyPlanner.Fuel;
import pathwalker.core.SupplyPlanner.Plan;
import pathwalker.core.SupplyPlanner.Smelting;
import pathwalker.core.SupplyPlanner.Task;

class SupplyPlannerTest {
    private static final Part<String> PLANKS = new Part<>("any planks", List.of("oak planks", "birch planks"));
    private static final Part<String> STICK = one("stick");

    private static final List<Recipe<String>> RECIPES = List.of(
            recipe(1, 1, "oak planks", 4, one("oak log")),
            recipe(1, 1, "birch planks", 4, one("birch log")),
            recipe(1, 2, "stick", 4, PLANKS, PLANKS),
            recipe(2, 2, "table", 1, PLANKS, PLANKS, PLANKS, PLANKS),
            recipe(3, 3, "furnace", 1, one("cobble"), one("cobble"), one("cobble"), one("cobble"), one("cobble"),
                    one("cobble"), one("cobble"), one("cobble")),
            pickaxe("wooden pickaxe", PLANKS), pickaxe("stone pickaxe", one("cobble")),
            pickaxe("iron pickaxe", one("iron")), pickaxe("diamond pickaxe", one("diamond")),
            recipe(1, 1, "iron", 9, one("iron block")),
            recipe(3, 3, "iron block", 1, one("iron"), one("iron"), one("iron"), one("iron"), one("iron"), one("iron"),
                    one("iron"), one("iron"), one("iron")),
            recipe(1, 1, "raw iron", 9, one("raw iron block")),
            recipe(3, 3, "raw iron block", 1, one("raw iron"), one("raw iron"), one("raw iron"), one("raw iron"), one("raw iron"),
                    one("raw iron"), one("raw iron"), one("raw iron"), one("raw iron")),
            recipe(3, 1, "gear", 1, one("part"), one("part"), one("part")),
            recipe(3, 1, "other gear", 1, one("part"), one("part"), one("part")),
            recipe(3, 3, "part", 1, one("scrap"), one("scrap"), one("scrap"), one("scrap"), one("scrap"), one("scrap"),
                    one("scrap"), one("scrap"), one("scrap")),
            recipe(3, 3, "bow", 1, one("string"), STICK, one("string"), STICK, one("string"), STICK));

    private static final Map<String, Double> COSTS = Map.of("oak log", 4.0, "birch log", 5.0, "cobble", 1.0,
            "raw iron", 10.0, "diamond", 60.0, "coal", 6.0);
    private static final Map<String, String> TOOLS = Map.of("cobble", "wooden pickaxe", "coal", "wooden pickaxe",
            "raw iron", "stone pickaxe", "diamond", "iron pickaxe");

    private static Recipe<String> pickaxe(String name, Part<String> head) {
        return recipe(3, 3, name, 1, head, head, head, STICK, STICK);
    }

    private static Part<String> one(String item) {
        return new Part<>(item, List.of(item));
    }

    @SafeVarargs
    private static Recipe<String> recipe(int width, int height, String result, int count, Part<String>... parts) {
        return new Recipe<>(width, height, List.of(parts), result, count);
    }

    static Plan<String> plan(String item, int amount, Map<String, Integer> carried) {
        return plan(item, amount, carried, Set.of());
    }

    private static Plan<String> plan(String item, int amount, Map<String, Integer> carried, Set<String> unavailable) {
        return planner(carried, unavailable, 1).plan(item, amount, carried, false, false);
    }

    private static SupplyPlanner<String> planner(Map<String, Integer> carried, Set<String> unavailable, int ovens) {
        return new SupplyPlanner<>(new SupplyPlanner.World<String>() {
            public int furnaces(int amount) {
                return amount >= 12 ? ovens : 1;
            }

            public Collection<Recipe<String>> recipes(String i) {
                return RECIPES.stream().filter(r -> r.result().equals(i)).toList();
            }

            public Collection<Smelting<String>> smelting(String i) {
                return switch (i) {
                    case "iron" -> List.of(new Smelting<>(one("raw iron"), i));
                    case "stone" -> List.of(new Smelting<>(one("cobble"), i));
                    case "scrap" -> List.of(new Smelting<>(one("gear"), i));
                    case "smooth stone" -> List.of(new Smelting<>(one("stone"), i));
                    default -> List.of();
                };
            }

            public double cost(String i) {
                return unavailable.contains(i) ? Double.POSITIVE_INFINITY : COSTS.getOrDefault(i, Double.POSITIVE_INFINITY);
            }

            public String toolFor(String i) {
                Set<String> have = new HashSet<>(carried.keySet());
                return have.contains(TOOLS.get(i)) ? null : TOOLS.get(i);
            }
        }, "table", "furnace", List.of(new Fuel<>("oak planks", 1.5), new Fuel<>("birch planks", 1.5), new Fuel<>("coal", 8)));
    }

    private static List<String> made(Plan<String> plan) {
        return plan.tasks().stream().map(Task::item).toList();
    }

    @Test void startsFromNothing() {
        Plan<String> plan = plan("iron pickaxe", 1, Map.of());
        assertTrue(plan.isPossible(), plan.missing().toString());
        assertEquals("iron pickaxe", made(plan).get(made(plan).size() - 1));
        List<String> order = List.of("table", "wooden pickaxe", "stone pickaxe", "furnace", "iron", "iron pickaxe");
        assertEquals(order, made(plan).stream().filter(order::contains).toList());
        assertEquals(3, plan.gather().get("raw iron"));
        assertEquals(11, plan.gather().get("cobble"));
        // 4 for the table, 3 for a pickaxe, 2 to burn and three times 2 for sticks, of which some are left over.
        int logs = plan.gather().get("oak log");
        assertTrue(logs >= 3 && logs <= 5, logs + " logs");
    }

    @Test void goesUpToDiamonds() {
        Plan<String> plan = plan("diamond pickaxe", 1, Map.of());
        assertTrue(plan.isPossible(), plan.missing().toString());
        assertEquals(3, plan.gather().get("diamond"));
        assertEquals(3, plan.gather().get("raw iron"));
        assertTrue(made(plan).indexOf("iron pickaxe") < made(plan).indexOf("diamond pickaxe"));
    }

    @Test void usesWhatIsCarried() {
        Plan<String> plan = plan("iron pickaxe", 1, Map.of("iron", 2, "raw iron", 5, "stick", 2, "coal", 1, "table", 1,
                "furnace", 1));
        assertTrue(plan.isPossible());
        assertEquals(Map.of(), plan.gather());
        assertEquals(List.of("iron", "iron pickaxe"), made(plan));
        assertEquals(1, plan.tasks().get(0).amount());
        assertEquals("coal", plan.tasks().get(0).fuel());
        assertEquals(1, plan.tasks().get(0).fuelAmount());
    }

    @Test void prefersTheWoodThatIsCarriedAndThenTheNearest() {
        Plan<String> plan = plan("table", 2, Map.of("birch log", 1));
        assertEquals(Map.of("oak log", 1), plan.gather());
    }

    @Test void saysWhatCannotBeHad() {
        Plan<String> plan = plan("bow", 1, Map.of());
        assertFalse(plan.isPossible());
        assertEquals(Map.of("string", 3), plan.missing());
    }

    @Test void givesUpOnWhatWasNotFound() {
        assertEquals(Map.of("birch log", 1), plan("table", 1, Map.of(), Set.of("oak log")).gather());
        assertEquals(Map.of("any planks", 4), plan("table", 1, Map.of(), Set.of("oak log", "birch log")).missing());
    }

    @Test void neverUsesUpWhatIsToBeMade() {
        // The other way to get iron is to take apart a block that would be made of iron.
        Plan<String> plan = plan("iron", 3, Map.of("iron", 9, "stone pickaxe", 1, "coal", 1, "furnace", 1));
        assertEquals(Map.of("raw iron", 3), plan.gather());
        assertEquals(List.of("iron"), made(plan));
    }

    @Test void doesNotGoRoundInCircles() {
        // One gear gives back far less than it takes, so each round needs many more of them.
        Plan<String> plan = assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
                () -> plan("other gear", 1, Map.of("gear", 1, "coal", 64, "furnace", 1, "table", 1)));
        assertFalse(plan.isPossible());
    }

    @Test void smeltsTwice() {
        Plan<String> plan = plan("smooth stone", 2, Map.of("coal", 2, "furnace", 1, "wooden pickaxe", 1));
        assertEquals(List.of("stone", "smooth stone"), made(plan));
        assertEquals(Map.of("cobble", 2), plan.gather());
    }

    @Test void smeltsManyWithCoal() {
        Plan<String> plan = plan("stone", 640, Map.of("coal", 90, "furnace", 1, "wooden pickaxe", 1));
        assertEquals(80, plan.tasks().get(0).fuelAmount());
        assertEquals(Map.of("cobble", 640), plan.gather());
    }

    private static final List<SupplyPlanner.Want<String>> TWO_PICKAXES = List.of(new SupplyPlanner.Want<>("iron pickaxe", 1),
            new SupplyPlanner.Want<>("iron block", 1));

    @Test void plansSeveralThingsAsOne() {
        Plan<String> plan = planner(Map.of(), Set.of(), 1).plan(TWO_PICKAXES, Map.of(), false, false);
        assertTrue(plan.isPossible(), plan.missing().toString());
        // One trip for all the iron, one table, one furnace, and the iron smelted in one go.
        assertEquals(12, plan.gather().get("raw iron"));
        assertEquals(1, made(plan).stream().filter("iron"::equals).count(), made(plan).toString());
        assertEquals(1, made(plan).stream().filter("table"::equals).count());
        assertEquals(1, made(plan).stream().filter("furnace"::equals).count());
        Task<String> smelt = plan.tasks().get(made(plan).indexOf("iron"));
        assertEquals(12, smelt.amount());
        assertTrue(made(plan).indexOf("iron") < made(plan).indexOf("iron pickaxe"));
        assertTrue(made(plan).contains("iron block"));
    }

    @Test void makesTheToolThatIsWantedBeforeWhatNeedsIt() {
        Plan<String> plan = planner(Map.of(), Set.of(), 1).plan(List.of(new SupplyPlanner.Want<>("diamond pickaxe", 1),
                new SupplyPlanner.Want<>("iron pickaxe", 1)), Map.of(), false, false);
        assertTrue(plan.isPossible(), plan.missing().toString());
        // Not a second one to mine the diamonds with.
        assertEquals(1, made(plan).stream().filter("iron pickaxe"::equals).count(), made(plan).toString());
        assertTrue(made(plan).indexOf("iron pickaxe") < made(plan).indexOf("diamond pickaxe"));
        assertEquals(3, plan.gather().get("raw iron"));
        assertEquals(3, plan.gather().get("diamond"));
    }

    @Test void keepsWhatIsWantedForItself() {
        // The block must not be taken apart again for the pickaxe.
        Plan<String> plan = planner(Map.of(), Set.of(), 1).plan(List.of(new SupplyPlanner.Want<>("iron block", 1),
                new SupplyPlanner.Want<>("iron pickaxe", 1)), Map.of(), false, false);
        assertTrue(plan.isPossible(), plan.missing().toString());
        assertEquals(12, plan.gather().get("raw iron"));
    }

    @Test void usesSeveralFurnacesForALot() {
        Plan<String> plan = planner(Map.of(), Set.of(), 3).plan(TWO_PICKAXES, Map.of(), false, false);
        assertTrue(plan.isPossible(), plan.missing().toString());
        Task<String> smelt = plan.tasks().get(made(plan).indexOf("iron"));
        assertEquals(3, smelt.furnaces());
        // Eight for each furnace, three for the wooden pickaxe's successor.
        assertEquals(27, plan.gather().get("cobble"));
        // Each furnace burns for its own share: 4 items take 3 planks.
        assertTrue(smelt.fuelAmount() >= 9, smelt.fuelAmount() + " fuel");
    }

    @Test void goesOnWhenThePickaxeBroke() {
        Plan<String> plan = planner(Map.of(), Set.of(), 3).plan(TWO_PICKAXES, Map.of("raw iron", 11, "furnace", 3, "cobble", 54,
                "oak planks", 27, "table", 1), false, false);
        assertTrue(plan.isPossible(), plan.missing().toString());
        assertEquals(Map.of("raw iron", 1), plan.gather());
    }

    @Test void goesOnWithTwoKindsOfPlanks() {
        for (int birch = 0; birch <= 12; birch++) {
            for (int oak = 0; oak <= 12; oak += 3) {
                Map<String, Integer> carried = new java.util.HashMap<>(Map.of("raw iron", 11, "furnace", 3, "cobble", 54, "table", 1));
                if (birch > 0) carried.put("birch planks", birch);
                if (oak > 0) carried.put("oak planks", oak);
                Plan<String> plan = planner(Map.of(), Set.of(), 3).plan(TWO_PICKAXES, carried, false, false);
                assertTrue(plan.isPossible(), birch + " birch, " + oak + " oak: " + plan.missing());
            }
        }
    }

    @Test void staysWithOneFurnaceForALittle() {
        Plan<String> plan = planner(Map.of(), Set.of(), 3).plan("iron pickaxe", 1, Map.of(), false, false);
        assertEquals(1, plan.tasks().get(made(plan).indexOf("iron")).furnaces());
        assertEquals(11, plan.gather().get("cobble"));
    }

    @Test void hasNoWayToMakeSomethingWithoutARecipe() {
        assertNull(plan("bedrock", 1, Map.of()));
    }
}
