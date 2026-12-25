package pathwalker.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Works out what many items take together: all raw materials to gather, then what to smelt and what to craft, with the
 * things that are made of the same material next to each other. Goes through the items one at a time, since each of them
 * takes a moment. What is left over from one is used for the next.
 *
 * @param <I> the kind of thing that stands for an item
 */
public final class GroupPlanner<I> {
    /** Plans a single item. */
    public interface Planner<I> {
        /**
         * @param carried what there is to use up
         * @param made    what has been made or put to use for the items before, such as tools and a crafting table
         * @return null or an impossible plan when it can't be made
         */
        SupplyPlanner.Plan<I> plan(I item, int amount, Map<I, Integer> carried, Set<I> made);
    }

    /**
     * Something to make.
     *
     * @param base the material that most of it is made of
     * @param used what it takes of the things that are there already
     */
    public record Goal<I>(I item, int amount, I base, Map<I, Integer> used) { }

    private record Wish<I>(I item, int amount) { }

    private final Planner<I> planner;
    private final Deque<Wish<I>> wishes = new ArrayDeque<>();
    private Map<I, Integer> left;
    private final Set<I> made = new HashSet<>();
    private final Map<I, Integer> gather = new LinkedHashMap<>();
    private final Map<I, Integer> smelt = new LinkedHashMap<>();
    private final Map<I, List<Goal<I>>> goals = new LinkedHashMap<>();

    /** @param spare what may be used up */
    public GroupPlanner(Planner<I> planner, Map<I, Integer> spare) {
        this.planner = planner;
        this.left = new LinkedHashMap<>(spare);
    }

    /** Adds something that has to be made. */
    public void make(I item, int amount) {
        wishes.add(new Wish<>(item, amount));
    }

    /** Adds something that has to be gathered as it is. */
    public void gather(I item, int amount) {
        gather.merge(item, amount, Integer::sum);
    }

    public boolean isDone() {
        return wishes.isEmpty();
    }

    /** Plans the next item. If there is not enough for all of it, it plans as many as there is enough for. */
    public void advance() {
        Wish<I> wish = wishes.remove();
        int amount = wish.amount - left.getOrDefault(wish.item, 0);
        take(wish.item, wish.amount);
        SupplyPlanner.Plan<I> plan = null;
        while (amount > 0) {
            plan = planner.plan(wish.item, amount, Collections.unmodifiableMap(left), Collections.unmodifiableSet(made));
            if (plan == null) {
                return;
            }
            if (plan.isPossible()) {
                break;
            }
            amount /= 2;
        }
        if (amount <= 0 || plan == null) {
            return;
        }
        Map<I, Integer> materials = plan.gather();
        materials.forEach((i, count) -> gather.merge(i, count, Integer::sum));
        // A furnace that was brought along stands there from now on.
        made.addAll(plan.used().keySet());
        for (SupplyPlanner.Task<I> task : plan.tasks()) {
            made.add(task.item());
            if (task.input() != null) {
                smelt.merge(task.item(), task.amount(), Integer::sum);
            }
        }
        Map<I, Integer> all = new LinkedHashMap<>(plan.used());
        materials.forEach((i, count) -> all.merge(i, count, Integer::sum));
        I base = all.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(wish.item);
        goals.computeIfAbsent(base, i -> new ArrayList<>()).add(new Goal<>(wish.item, amount, base, plan.used()));
        left = new LinkedHashMap<>(plan.left());
        take(wish.item, amount);
    }

    private void take(I item, int amount) {
        left.computeIfPresent(item, (i, count) -> count > amount ? count - amount : null);
    }

    /** All raw materials that are not there yet. */
    public Map<I, Integer> gather() {
        return gather;
    }

    /** Everything that has to go through a furnace, in this order. */
    public Map<I, Integer> smelt() {
        return smelt;
    }

    /** Everything to make, in groups of the same material. */
    public List<Goal<I>> goals() {
        return goals.values().stream().flatMap(List::stream).toList();
    }
}
