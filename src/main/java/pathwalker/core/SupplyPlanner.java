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

        /** How many furnaces to smelt this many items in at the same time, when more of them can be made. */
        default int furnaces(int amount) {
            return 1;
        }
    }

    /** Something that is asked for. */
    public record Want<I>(I item, int amount) { }

    /**
     * Something to make, once everything in {@code gather} is there.
     *
     * @param input    what to smelt, or null for crafting
     * @param fuel     what to burn for that
     * @param furnaces in how many furnaces to smelt at the same time
     */
    public record Task<I>(I item, int amount, I input, I fuel, int fuelAmount, int furnaces, Map<I, Integer> gather) { }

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

    /** @param wanted whether this is what was asked for, rather than something it takes to get there */
    private record Making<I>(I item, int amount, boolean smelt, boolean wanted) {
        Making(I item, int amount, boolean smelt) {
            this(item, amount, smelt, false);
        }
    }

    /** The most work a further furnace may be: its stone has to be near or carried. */
    private static final double OVEN_WORK = 24;

    private final World<I> world;
    /** Costs that were worked out, by what is to be made and what is carried. They hold as long as the world does. */
    private final Map<List<Object>, Map<I, Double>> known = new HashMap<>();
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
        return plan(List.of(new Want<>(item, amount)), carried, hasTable, hasFurnace);
    }

    /**
     * Plans to make several things, with one round of gathering for all of them and what is smelted put together.
     *
     * @return null when one of them can be neither crafted nor smelted
     */
    public Plan<I> plan(List<Want<I>> wants, Map<I, Integer> carried, boolean hasTable, boolean hasFurnace) {
        Set<I> wanted = new HashSet<>();
        List<Making<I>> list = new ArrayList<>();
        for (Want<I> want : wants) {
            if (world.recipes(want.item).isEmpty() && world.smelting(want.item).isEmpty()) {
                return null;
            }
            wanted.add(want.item);
        }
        for (Want<I> want : wants) {
            Round round = new Round(wanted, carried, hasTable, hasFurnace);
            round.goal = want.item;
            list.add(new Making<>(want.item, want.amount, round.isSmelted(want.item), true));
        }
        for (int i = 0; i < MAX_ROUNDS + 40 * wants.size(); i++) {
            Round round = new Round(wanted, carried, hasTable, hasFurnace);
            Plan<I> plan = round.run(list);
            if (plan != null) {
                return plan;
            }
        }
        if (Boolean.getBoolean("pathwalker.debug")) {
            System.out.println("BENCH ROUNDS " + list);
        }
        return new Plan<>(List.of(), Map.of("a way to make it", 1), Map.of(), carried);
    }

    /** One attempt to go through a list of things to make. Adds what turns out to be needed first to the list. */
    private final class Round {
        /** Everything that was asked for. */
        private final Set<I> wanted;
        /** The one of them that is being worked towards. */
        private I goal;
        /** How many furnaces there are to use by now. */
        private int ovens;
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

        Round(Set<I> wanted, Map<I, Integer> carried, boolean hasTable, boolean hasFurnace) {
            this.wanted = wanted;
            this.carried = carried;
            this.left = new HashMap<>(carried);
            this.hasTable = hasTable;
            this.hasFurnace = hasFurnace;
            this.ovens = hasFurnace ? 1 : 0;
            // Never use up what is to be made: one that is carried already must not go into a new one.
            wanted.forEach(left::remove);
            wanted.forEach(this::involve);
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
                I towards = null;
                for (int j = i; j < list.size() && towards == null; j++) {
                    towards = list.get(j).wanted ? list.get(j).item : null;
                }
                if (towards != null && !towards.equals(goal)) {
                    goal = towards;
                    costs = null;
                }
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
                int used = 1;
                Making<I> oven = null;
                if (making.smelt) {
                    // More furnaces are only made when that is possible. One is a must.
                    cost(furnace);
                    int want = Math.max(1, world.furnaces(making.amount));
                    int lacking = Math.max(want, 1) - ovens - left.getOrDefault(furnace, 0);
                    if (want > 1 && lacking > 0 && fromScratch(furnace, lacking) > OVEN_WORK) {
                        // Not worth going far for: the ones that are there will do.
                        want = Math.max(1, ovens + left.getOrDefault(furnace, 0));
                        lacking = want - ovens - left.getOrDefault(furnace, 0);
                    }
                    if (lacking > 0 && (ovens + left.getOrDefault(furnace, 0) == 0 || want > 1)) {
                        // Only once the tools are there for what goes into it: a better pickaxe gets the stone sooner.
                        oven = new Making<>(furnace, lacking, false);
                    }
                    int placed = Math.min(left.getOrDefault(furnace, 0), Math.max(0, want - ovens));
                    if (placed > 0) {
                        use(furnace, placed);
                    }
                    ovens += placed;
                    used = oven != null ? want : Math.max(1, Math.min(ovens, want));
                    hasFurnace = true;
                    input = input(making.item);
                    if (input == null) {
                        return failed();
                    }
                    first = supply(input, making.amount);
                    if (first == null) {
                        fuel = fuel(making.amount, used);
                        burning = fuel == null ? 0 : amount(fuel, making.amount, used);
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
                        for (int j = i + 1; j < list.size(); j++) {
                            if (list.get(j).wanted && list.get(j).item.equals(tool)) {
                                // That one was asked for anyway, so make it sooner rather than make two.
                                list.add(i, list.remove(j));
                                return null;
                            }
                        }
                        first = new Making<>(tool, 1, false);
                    }
                }
                if (first == null) {
                    first = oven;
                }
                if (first != null) {
                    insert(list, i, first);
                    return null;
                }
                tasks.add(new Task<>(making.item, making.amount, input, fuel == null ? null : fuel.item, burning, used, gather));
                if (making.wanted) {
                    // It is not there for anything that comes later.
                    int rest = left.getOrDefault(making.item, 0) - making.amount;
                    if (rest > 0) {
                        left.put(making.item, rest);
                    } else {
                        left.remove(making.item);
                    }
                    costs = null;
                    kept.merge(making.item, making.amount, Integer::sum);
                }
            }
            Map<I, Integer> gone = new HashMap<>();
            carried.forEach((item, count) -> {
                int less = count - left.getOrDefault(item, 0);
                if (less > 0 && !wanted.contains(item)) {
                    gone.put(item, less);
                }
            });
            kept.forEach((item, count) -> left.merge(item, count, Integer::sum));
            return new Plan<>(tasks, Map.of(), gone, left);
        }

        /** What was made because it was asked for. */
        private final Map<I, Integer> kept = new HashMap<>();

        /** Puts something before a place in the list, or adds it to the same thing if that is made earlier anyway. */
        private void insert(List<Making<I>> list, int at, Making<I> first) {
            for (int j = 0; j < at; j++) {
                Making<I> earlier = list.get(j);
                if (!earlier.wanted && earlier.item.equals(first.item) && earlier.smelt == first.smelt) {
                    list.set(j, new Making<>(earlier.item, earlier.amount + first.amount, earlier.smelt));
                    return;
                }
            }
            list.add(at, first);
        }

        /** How much work one more of these is, going by what is carried in full and else by where its parts are found. */
        private double fromScratch(I item, int count) {
            double least = Double.POSITIVE_INFINITY;
            for (Recipe<I> recipe : world.recipes(item)) {
                double sum = 0;
                for (Part<I> part : recipe.parts()) {
                    double cheapest = Double.POSITIVE_INFINITY;
                    for (I option : part.options()) {
                        boolean carriesAll = left.getOrDefault(option, 0) >= recipe.parts().size() * count;
                        cheapest = Math.min(cheapest, carriesAll ? 0 : world.cost(option));
                    }
                    sum += part.options().isEmpty() ? 0 : cheapest;
                }
                least = Math.min(least, sum);
            }
            return least;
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

        /** How much of it this takes when every furnace gets its own share. */
        private int amount(Fuel<I> fuel, int smelts, int furnaces) {
            int each = (smelts + furnaces - 1) / furnaces, sum = 0;
            for (int rest = smelts; rest > 0; rest -= each) {
                sum += (int) Math.ceil(Math.min(each, rest) / fuel.smelts);
            }
            return sum;
        }

        private Fuel<I> fuel(int smelts, int furnaces) {
            Fuel<I> best = null;
            double least = Double.POSITIVE_INFINITY;
            for (Fuel<I> fuel : fuels) {
                int count = amount(fuel, smelts, furnaces), have = left.getOrDefault(fuel.item, 0);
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
            // All that is carried goes into this, so it says nothing about how to get more: without this, nine carried ones
            // made into a block and back would look like a cheap way to one more.
            if (left.remove(item) != null) {
                costs = null;
            }
            if (isGathered(item)) {
                gather.merge(item, lacking, Integer::sum);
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
                // Every round begins like the one before, so most of these were worked out already.
                Set<I> carried = new HashSet<>();
                for (I i : involved) {
                    if (left.getOrDefault(i, 0) > 0) {
                        carried.add(i);
                    }
                }
                List<Object> key = java.util.Arrays.asList(goal, involved.size(), carried);
                costs = known.get(key);
                if (costs != null) {
                    return costs.getOrDefault(item, Double.POSITIVE_INFINITY);
                }
                known.put(key, costs = new HashMap<>());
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
