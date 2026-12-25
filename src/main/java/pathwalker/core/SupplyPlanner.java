package pathwalker.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import pathwalker.core.CraftPlanner.Part;
import pathwalker.core.CraftPlanner.Recipe;

/**
 * Works out what to gather, smelt and craft, one after another, to get an item. This includes the tools it takes to
 * gather something, a crafting table, a furnace and the fuel for it.
 *
 * @param <I> the kind of thing that stands for an item
 */
public final class SupplyPlanner<I> {
    private static final double CARRIED = 0.001;
    private static final double CRAFTING = 0.05;
    private static final double SMELTING = 2;
    private static final int MAX_ROUNDS = 80;
    /** Whoever needs more than this is going round in circles, with each round taking many times as much. */
    private static final int MAX_AMOUNT = 100_000;

    /** One use of a furnace. */
    public record Smelting<I>(Part<I> input, I result) { }

    /** @param smelts how many items one of these can smelt */
    public record Fuel<I>(I item, double smelts) { }

    /** What can be done with items and where they come from. */
    public interface World<I> {
        Collection<Recipe<I>> recipes(I item);

        Collection<Smelting<I>> smelting(I item);

        /** How much work it is to gather one of these, or infinity when that is impossible. */
        double cost(I item);

        /** The tool that must be made before this can be gathered, or null when the player has what it takes. */
        I toolFor(I item);
    }

    /**
     * Something to make, once everything in {@code gather} is there.
     *
     * @param input what to smelt, or null for crafting
     * @param fuel  what to burn for that
     */
    public record Task<I>(I item, int amount, I input, I fuel, int fuelAmount, Map<I, Integer> gather) { }

    /**
     * @param tasks   what to make in this order, empty when something can't be had
     * @param missing the names and numbers of what can't be had
     * @param used    how many of each item that is carried already are used up
     * @param left    what is there afterwards, with everything that was made
     */
    public record Plan<I>(List<Task<I>> tasks, Map<String, Integer> missing, Map<I, Integer> used, Map<I, Integer> left) {
        public boolean isPossible() {
            return missing.isEmpty();
        }

        /** Everything there is to gather, for all of the tasks. */
        public Map<I, Integer> gather() {
            Map<I, Integer> all = new LinkedHashMap<>();
            tasks.forEach(t -> t.gather.forEach((item, count) -> all.merge(item, count, Integer::sum)));
            return all;
        }
    }

    private record Making<I>(I item, int amount, boolean smelt) { }

    private final World<I> world;
    private final I table;
    private final I furnace;
    private final List<Fuel<I>> fuels;

    public SupplyPlanner(World<I> world, I table, I furnace, List<Fuel<I>> fuels) {
        this.world = world;
        this.table = table;
        this.furnace = furnace;
        this.fuels = fuels;
    }

    /**
     * Plans to make at least this many new ones, whether or not some are carried already.
     *
     * @param hasTable   whether there is a crafting table to go to
     * @param hasFurnace whether there is a furnace to go to
     * @return null when the item can be neither crafted nor smelted
     */
    public Plan<I> plan(I item, int amount, Map<I, Integer> carried, boolean hasTable, boolean hasFurnace) {
        if (world.recipes(item).isEmpty() && world.smelting(item).isEmpty()) {
            return null;
        }
        List<Making<I>> list = new ArrayList<>();
        list.add(new Making<>(item, amount, new Round(item, carried, hasTable, hasFurnace).isSmelted(item)));
        for (int i = 0; i < MAX_ROUNDS; i++) {
            Round round = new Round(item, carried, hasTable, hasFurnace);
            Plan<I> plan = round.run(list);
            if (plan != null) {
                return plan;
            }
        }
        return new Plan<>(List.of(), Map.of("a way to make it", 1), Map.of(), carried);
    }

    /** One attempt to go through a list of things to make. Adds what turns out to be needed first to the list. */
    private final class Round {
        private final I goal;
        private final Map<I, Integer> carried;
        private final Map<I, Integer> left;
        private final Map<String, Integer> missing = new LinkedHashMap<>();
        /** All items that can play a part, directly or indirectly. */
        private final Set<I> involved = new HashSet<>();
        private Map<I, Double> costs;
        private boolean hasTable;
        private boolean hasFurnace;

        private Map<I, Integer> gather;
        private Map<I, Integer> smelt;
        private boolean needsTable;

        Round(I goal, Map<I, Integer> carried, boolean hasTable, boolean hasFurnace) {
            this.goal = goal;
            this.carried = carried;
            this.left = new HashMap<>(carried);
            this.hasTable = hasTable;
            this.hasFurnace = hasFurnace;
            // Never use up what is to be made: one that is carried already must not go into a new one.
            left.remove(goal);
            involve(goal);
            fuels.forEach(f -> involve(f.item));
            involve(table);
            involve(furnace);
        }

        private void involve(I start) {
            List<I> open = new ArrayList<>(List.of(start));
            while (!open.isEmpty()) {
                I item = open.remove(open.size() - 1);
                if (involved.add(item)) {
                    world.recipes(item).forEach(r -> r.parts().forEach(p -> open.addAll(p.options())));
                    world.smelting(item).forEach(s -> open.addAll(s.input().options()));
                }
            }
        }

        /** Null when something was added to the list, which calls for another round. */
        Plan<I> run(List<Making<I>> list) {
            list.forEach(m -> involve(m.item));
            List<Task<I>> tasks = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) {
                Making<I> making = list.get(i);
                if (making.amount > MAX_AMOUNT) {
                    missing.put("a way to make it", 1);
                    return failed();
                }
                gather = new LinkedHashMap<>();
                smelt = new LinkedHashMap<>();
                needsTable = false;
                Making<I> first = null;
                I input = null;
                Fuel<I> fuel = null;
                int burning = 0;
                if (making.smelt) {
                    if (!hasFurnace && !take(furnace)) {
                        list.add(i, new Making<>(furnace, 1, false));
                        return null;
                    }
                    hasFurnace = true;
                    input = input(making.item);
                    if (input == null) {
                        return failed();
                    }
                    first = supply(input, making.amount);
                    if (first == null) {
                        fuel = fuel(making.amount);
                        burning = fuel == null ? 0 : amount(fuel, making.amount);
                        if (fuel == null) {
                            missing.merge("fuel", 1, Integer::sum);
                            return failed();
                        }
                        first = supply(fuel.item, burning);
                    }
                    left.merge(making.item, making.amount, Integer::sum);
                } else {
                    Recipe<I> recipe = recipe(making.item, making.item.equals(goal));
                    for (int made = 0; made < making.amount; made += recipe.count()) {
                        craft(recipe, 0);
                    }
                }
                if (!missing.isEmpty()) {
                    return failed();
                }
                if (first == null && !smelt.isEmpty()) {
                    var next = smelt.entrySet().iterator().next();
                    first = new Making<>(next.getKey(), next.getValue(), true);
                }
                if (first == null && needsTable && !hasTable) {
                    if (take(table)) {
                        hasTable = true;
                    } else {
                        first = new Making<>(table, 1, false);
                    }
                }
                for (I item : gather.keySet()) {
                    I tool = first == null ? world.toolFor(item) : null;
                    if (tool != null && list.subList(0, i).stream().noneMatch(m -> m.item.equals(tool))) {
                        first = new Making<>(tool, 1, false);
                    }
                }
                if (first != null) {
                    list.add(i, first);
                    return null;
                }
                tasks.add(new Task<>(making.item, making.amount, input, fuel == null ? null : fuel.item, burning, gather));
            }
            Map<I, Integer> used = new HashMap<>();
            carried.forEach((item, count) -> {
                int gone = count - left.getOrDefault(item, 0);
                if (gone > 0 && !item.equals(goal)) {
                    used.put(item, gone);
                }
            });
            return new Plan<>(tasks, Map.of(), used, left);
        }

        private Plan<I> failed() {
            return new Plan<>(List.of(), missing, Map.of(), carried);
        }

        private boolean take(I item) {
            int count = left.getOrDefault(item, 0);
            if (count > 0) {
                use(item, 1);
            }
            return count > 0;
        }

        private void use(I item, int count) {
            int now = left.merge(item, -count, Integer::sum);
            if (now <= 0) {
                left.remove(item);
                // It is not free any more.
                costs = null;
            }
        }

        // Furnace

        /** What to smelt into this. It is one kind only, since a furnace takes no mixture. */
        private I input(I result) {
            I best = null;
            double least = Double.POSITIVE_INFINITY;
            String name = "a way to smelt it";
            for (Smelting<I> way : world.smelting(result)) {
                name = way.input.name();
                for (I option : way.input.options()) {
                    if (cost(option) < least) {
                        best = option;
                        least = cost(option);
                    }
                }
            }
            if (best == null) {
                missing.merge(name, 1, Integer::sum);
            }
            return best;
        }

        private int amount(Fuel<I> fuel, int smelts) {
            return (int) Math.ceil(smelts / fuel.smelts);
        }

        private Fuel<I> fuel(int smelts) {
            Fuel<I> best = null;
            double least = Double.POSITIVE_INFINITY;
            for (Fuel<I> fuel : fuels) {
                int count = amount(fuel, smelts), have = left.getOrDefault(fuel.item, 0);
                // More has to be got when there is too little, and what is carried says nothing about how.
                double each = have >= count ? CARRIED : wayCost(fuel.item);
                boolean roundabout = have < count && isSmelted(fuel.item);
                if (!roundabout && each * count < least) {
                    best = fuel;
                    least = each * count;
                }
            }
            return best;
        }

        /** Sets a number of items aside. Returns what to make before that is possible, or null. */
        private Making<I> supply(I item, int count) {
            int lacking = count - left.getOrDefault(item, 0);
            if (lacking <= 0) {
                use(item, count);
                return null;
            }
            if (isGathered(item)) {
                gather.merge(item, lacking, Integer::sum);
                left.remove(item);
                costs = null;
                return null;
            }
            return new Making<>(item, lacking, isSmelted(item));
        }

        // Crafting

        private void craft(Recipe<I> recipe, int depth) {
            for (Part<I> part : recipe.parts()) {
                if (!part.options().isEmpty()) {
                    consume(part, depth);
                }
            }
            needsTable |= !recipe.fits(2, 2);
            left.merge(recipe.result(), recipe.count(), Integer::sum);
        }

        private void consume(Part<I> part, int depth) {
            I most = null, cheapest = null;
            for (I option : part.options()) {
                if (option.equals(goal)) {
                    continue;
                }
                if (left.getOrDefault(option, 0) > (most == null ? 0 : left.get(most))) {
                    most = option;
                }
                if (cheapest == null || cost(option) < cost(cheapest)) {
                    cheapest = option;
                }
            }
            if (most != null) {
                use(most, 1);
            } else if (cheapest == null || cost(cheapest) == Double.POSITIVE_INFINITY || depth > MAX_ROUNDS) {
                missing.merge(part.name(), 1, Integer::sum);
            } else if (isGathered(cheapest)) {
                gather.merge(cheapest, 1, Integer::sum);
            } else if (isSmelted(cheapest)) {
                smelt.merge(cheapest, 1, Integer::sum);
            } else {
                craft(recipe(cheapest, false), depth + 1);
                use(cheapest, 1);
            }
        }

        // Costs

        private double cost(I item) {
            if (costs == null) {
                costs = new HashMap<>();
                boolean changed = true;
                while (changed) {
                    changed = false;
                    for (I i : involved) {
                        double cost = i.equals(goal) ? Double.POSITIVE_INFINITY
                                : left.getOrDefault(i, 0) > 0 ? CARRIED : wayCost(i);
                        if (cost < costs.getOrDefault(i, Double.POSITIVE_INFINITY) - 1e-9) {
                            costs.put(i, cost);
                            changed = true;
                        }
                    }
                }
            }
            return costs.getOrDefault(item, Double.POSITIVE_INFINITY);
        }

        /** What it takes to get one more. */
        private double wayCost(I item) {
            return Math.min(world.cost(item), Math.min(craftingCost(item), smeltingCost(item)));
        }

        private double craftingCost(I item) {
            return world.recipes(item).stream().mapToDouble(this::cost).min().orElse(Double.POSITIVE_INFINITY);
        }

        private double smeltingCost(I item) {
            return world.smelting(item).stream().mapToDouble(s -> cost(s.input) + SMELTING).min()
                    .orElse(Double.POSITIVE_INFINITY);
        }

        private double cost(Recipe<I> recipe) {
            double sum = 0;
            for (Part<I> part : recipe.parts()) {
                sum += part.options().isEmpty() ? 0 : cost(part);
            }
            return sum / recipe.count() + CRAFTING;
        }

        private double cost(Part<I> part) {
            double least = Double.POSITIVE_INFINITY;
            for (I option : part.options()) {
                // While the costs are being worked out, only those known so far count.
                least = Math.min(least, costs == null ? cost(option) : costs.getOrDefault(option, Double.POSITIVE_INFINITY));
            }
            return least;
        }

        private boolean isGathered(I item) {
            return world.cost(item) <= Math.min(craftingCost(item), smeltingCost(item));
        }

        boolean isSmelted(I item) {
            cost(item);
            return smeltingCost(item) < Math.min(craftingCost(item), item.equals(goal) ? Double.POSITIVE_INFINITY : world.cost(item));
        }

        /** The cheapest recipe. For the goal, the one with the fewest parts that can't be had. */
        private Recipe<I> recipe(I item, boolean isGoal) {
            Recipe<I> best = null;
            double least = 0;
            for (Recipe<I> recipe : world.recipes(item)) {
                double cost = cost(recipe);
                if (isGoal && cost == Double.POSITIVE_INFINITY) {
                    cost = 1e9 * recipe.parts().stream().filter(p -> !p.options().isEmpty() && cost(p) == Double.POSITIVE_INFINITY).count();
                }
                if (best == null || cost < least) {
                    best = recipe;
                    least = cost;
                }
            }
            return best;
        }
    }
}
