package pathwalker.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Works out what belongs in which chest, so that the same items end up together. */
public final class ChestPlan {
    /** How many slots one kind of item takes up when its stacks are filled up. */
    public record Need<K>(K kind, int slots) { }

    private ChestPlan() { }

    /**
     * Fills the chests one after the other. A group that would be cut in two by the end of a chest starts in the next
     * one, as long as there is room to spare.
     *
     * @param sizes  the number of slots of every chest, together at least as many as are needed
     * @param groups kinds that belong together, in the order in which they should come
     * @return for every chest how many slots each kind gets
     */
    public static <K> List<Map<K, Integer>> divide(List<Integer> sizes, List<List<Need<K>>> groups) {
        List<Map<K, Integer>> chests = new ArrayList<>();
        sizes.forEach(size -> chests.add(new HashMap<>()));
        int spare = sizes.stream().mapToInt(Integer::intValue).sum() - groups.stream().mapToInt(ChestPlan::slots).sum();
        if (spare < 0) {
            throw new IllegalArgumentException("too much for these chests");
        }
        int chest = 0;
        int free = sizes.isEmpty() ? 0 : sizes.get(0);
        for (List<Need<K>> group : groups) {
            int slots = slots(group);
            if (slots > free && free <= spare && chest + 1 < sizes.size() && slots <= sizes.get(chest + 1)) {
                spare -= free;
                free = sizes.get(++chest);
            }
            for (Need<K> need : group) {
                for (int rest = need.slots(); rest > 0; ) {
                    if (free == 0) {
                        free = sizes.get(++chest);
                    }
                    int part = Math.min(rest, free);
                    chests.get(chest).merge(need.kind(), part, Integer::sum);
                    rest -= part;
                    free -= part;
                }
            }
        }
        return chests;
    }

    /**
     * The same where some things don't go into every chest. Those are given their place first.
     *
     * @param open  which of the chests they go into
     * @param picky the groups of those things
     */
    public static <K> List<Map<K, Integer>> divide(List<Integer> sizes, List<Boolean> open, List<List<Need<K>>> picky, List<List<Need<K>>> groups) {
        if (picky.isEmpty()) {
            return divide(sizes, groups);
        }
        List<Integer> some = new ArrayList<>(), left = new ArrayList<>();
        for (int i = 0; i < sizes.size(); i++) {
            some.add(open.get(i) ? sizes.get(i) : 0);
        }
        List<Map<K, Integer>> chests = divide(some, picky);
        for (int i = 0; i < sizes.size(); i++) {
            left.add(sizes.get(i) - chests.get(i).values().stream().mapToInt(Integer::intValue).sum());
        }
        List<Map<K, Integer>> others = divide(left, groups);
        for (int i = 0; i < sizes.size(); i++) {
            others.get(i).forEach(chests.get(i)::put);
        }
        return chests;
    }

    private static <K> int slots(List<Need<K>> group) {
        return group.stream().mapToInt(Need::slots).sum();
    }
}
