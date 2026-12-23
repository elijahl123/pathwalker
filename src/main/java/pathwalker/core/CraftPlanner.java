package pathwalker.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Works out which recipes to use, one after another, to turn what the player carries into an item. Parts that are not
 * carried, such as planks or sticks, are made on the way when that is possible.
 *
 * @param <I> the kind of thing that stands for an item
 */
public final class CraftPlanner<I> {
    /** How many recipes deep a part may be made from other parts. */
    private static final int DEPTH = 4;

    /**
     * What may go in one place of the grid.
     *
     * @param name    how to call it when it is missing
     * @param options the items that fit, none for a place that stays empty
     */
    public record Part<I>(String name, List<I> options) { }

    /** @param parts the places of the grid row by row, which may stop before the last row is full */
    public record Recipe<I>(int width, int height, List<Part<I>> parts, I result, int count) {
        public boolean fits(int gridWidth, int gridHeight) {
            return width <= gridWidth && height <= gridHeight;
        }
    }

    /** One use of a recipe. {@code items} has null for a place that stays empty. */
    public record Step<I>(Recipe<I> recipe, List<I> items) { }

    /**
     * @param steps   what to craft in this order, empty when something is missing
     * @param missing the names and numbers of the parts that are missing
     * @param left    what the player will carry afterwards
     */
    public record Plan<I>(List<Step<I>> steps, Map<String, Integer> missing, Map<I, Integer> left) {
        public boolean isPossible() {
            return missing.isEmpty();
        }
    }

    private final Function<I, Collection<Recipe<I>>> recipes;

    /** @param recipes gives the recipes that make an item */
    public CraftPlanner(Function<I, Collection<Recipe<I>>> recipes) {
        this.recipes = recipes;
    }

    /**
     * Plans to make at least this many new ones, whether or not some are carried already.
     *
     * @return the shortest plan, or the one with the least missing. Null when there is no recipe
     */
    public Plan<I> plan(I item, int amount, Map<I, Integer> carried) {
        Plan<I> best = null;
        for (Recipe<I> recipe : recipes.apply(item)) {
            Plan<I> plan = plan(recipe, amount, carried);
            if (best == null || cost(plan) < cost(best)) {
                best = plan;
            }
        }
        return best;
    }

    private static long cost(Plan<?> plan) {
        long missing = plan.missing.values().stream().mapToLong(Integer::longValue).sum();
        return missing * 1_000_000 + plan.steps.size();
    }

    private Plan<I> plan(Recipe<I> recipe, int amount, Map<I, Integer> carried) {
        Map<I, Integer> left = new LinkedHashMap<>(carried);
        List<Step<I>> steps = new ArrayList<>();
        Map<String, Integer> missing = new LinkedHashMap<>();
        Set<I> making = new HashSet<>(Set.of(recipe.result));
        for (int made = 0; made < amount; made += recipe.count) {
            make(recipe, left, steps, missing, making, DEPTH);
        }
        return new Plan<>(missing.isEmpty() ? List.copyOf(steps) : List.of(), missing, left);
    }

    /** @param missing collects what is missing. When null, the first missing part ends the attempt */
    private boolean make(Recipe<I> recipe, Map<I, Integer> left, List<Step<I>> steps, Map<String, Integer> missing,
                         Set<I> making, int depth) {
        List<I> items = new ArrayList<>();
        boolean complete = true;
        for (Part<I> part : recipe.parts) {
            I item = part.options.isEmpty() ? null : take(part, left, steps, making, depth);
            items.add(item);
            if (item == null && !part.options.isEmpty()) {
                complete = false;
                if (missing == null) {
                    return false;
                }
                missing.merge(part.name, 1, Integer::sum);
            }
        }
        if (complete) {
            steps.add(new Step<>(recipe, items));
            left.merge(recipe.result, recipe.count, Integer::sum);
        }
        return complete;
    }

    /** Takes one fitting item from what is left, making it first if needed. Null when that is impossible. */
    private I take(Part<I> part, Map<I, Integer> left, List<Step<I>> steps, Set<I> making, int depth) {
        I most = null;
        for (I option : part.options) {
            // Never the item being made: one that is carried already must not be used up for a new one.
            if (left.getOrDefault(option, 0) > (most == null ? 0 : left.get(most)) && !making.contains(option)) {
                most = option;
            }
        }
        if (most != null) {
            left.merge(most, -1, Integer::sum);
            return most;
        }
        if (depth == 0) {
            return null;
        }
        for (I option : part.options) {
            if (!making.add(option)) {
                continue;
            }
            try {
                for (Recipe<I> recipe : recipes.apply(option)) {
                    Map<I, Integer> then = new LinkedHashMap<>(left);
                    List<Step<I>> extra = new ArrayList<>();
                    if (make(recipe, then, extra, null, making, depth - 1)) {
                        steps.addAll(extra);
                        left.clear();
                        left.putAll(then);
                        left.merge(option, -1, Integer::sum);
                        return option;
                    }
                }
            } finally {
                making.remove(option);
            }
        }
        return null;
    }
}
