package pathwalker.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToDoubleFunction;

/** Chooses which blocks to mine together: ones that are close to each other and not far away. */
public final class Batches {
    /** The farthest a block can be from the rest of a batch. */
    public static final double LINK = 6;
    /** Blocks that touch, if only at a corner, are no further apart than this. */
    private static final double TOUCHING = 1.8;
    /** How much further away than the nearest block a batch may begin when that saves walking. */
    private static final double DETOUR = 8;
    private static final int MAX_SEEDS = 64;
    /** Only decides between blocks that are equally close. */
    private static final double COMPACT = 0.01;

    /**
     * @param blocks in the order in which they were chosen
     * @param effort about how far to walk from one to the next, in blocks
     * @param away   how far away it begins, in a straight line
     */
    public record Batch(List<Pos> blocks, double effort, double away) {
        /** How long it takes for each of its blocks to walk there and along them, when it takes this many ticks to get there. */
        public double share(double ticks) {
            return (ticks + effort * Costs.WALK) / blocks.size();
        }

        /** The same if there were a straight way. */
        public double share() {
            return share(away * Costs.WALK);
        }
    }

    private Batches() { }

    /**
     * The batch that takes the least walking for each of its blocks. There has to be at least one block.
     *
     * @param blocks all there is to choose from, the nearest first
     * @param burden how much less a block is wanted than others that are equally close, from 0 to 1
     */
    public static Batch choose(List<Pos> blocks, Pos from, int size, ToDoubleFunction<Pos> burden) {
        double[] burdens = blocks.stream().mapToDouble(burden).toArray();
        double nearest = distance(from, blocks.get(0));
        Batch best = null;
        double least = Double.POSITIVE_INFINITY;
        int[][] links = null;
        for (int seed = 0; seed < Math.min(MAX_SEEDS, blocks.size()); seed++) {
            double away = distance(from, blocks.get(seed));
            if (away > nearest + DETOUR) {
                break;
            }
            if (links == null && seed > 0) {
                // Worth it from the second batch on.
                links = links(blocks);
            }
            Batch batch = grow(seed, blocks, size, burdens, away, links);
            double effort = batch.share();
            if (effort < least - 1e-9) {
                best = batch;
                least = effort;
            }
        }
        return best;
    }

    /**
     * The best batches in different places, the best one first, going by the distance in a straight line.
     *
     * @param most how many to choose at most
     */
    public static List<Batch> best(List<Pos> blocks, Pos from, int size, ToDoubleFunction<Pos> burden, int most) {
        List<Batch> found = new ArrayList<>();
        List<Pos> rest = blocks;
        // Looking at the world for each block takes long, so only once.
        java.util.Map<Pos, Double> burdens = new java.util.HashMap<>();
        ToDoubleFunction<Pos> known = p -> burdens.computeIfAbsent(p, burden::applyAsDouble);
        while (found.size() < most && !rest.isEmpty()) {
            Batch batch = choose(rest, from, size, known);
            found.add(batch);
            rest = rest.stream().filter(p -> batch.blocks.stream().allMatch(b -> distance(b, p) > LINK)).toList();
        }
        found.sort(Comparator.comparingDouble(Batch::share));
        return found;
    }

    /** A block and those close to it. What touches comes before everything else, so a vein stays together. */
    public static List<Pos> around(Pos seed, List<Pos> blocks, int size, ToDoubleFunction<Pos> burden) {
        List<Pos> all = blocks;
        if (!blocks.contains(seed)) {
            // It may have turned up since the list was made.
            all = new ArrayList<>(blocks);
            all.add(seed);
        }
        return grow(seed, all, size, all.stream().mapToDouble(burden).toArray(), 0).blocks;
    }

    private static Batch grow(Pos seed, List<Pos> blocks, int size, double[] burdens, double away) {
        return grow(blocks.indexOf(seed), blocks, size, burdens, away, null);
    }

    /** Which blocks are close enough to each block to come right after it. */
    private static int[][] links(List<Pos> blocks) {
        int n = blocks.size();
        int[][] links = new int[n][];
        int[] found = new int[n];
        for (int i = 0; i < n; i++) {
            Pos a = blocks.get(i);
            int count = 0;
            for (int j = 0; j < n; j++) {
                if (j != i && distance(a, blocks.get(j)) <= LINK) {
                    found[count++] = j;
                }
            }
            links[i] = Arrays.copyOf(found, count);
        }
        return links;
    }

    /**
     * @param links what {@link #links} gives for these blocks, or null to work it out as far as it is needed
     */
    private static Batch grow(int seed, List<Pos> blocks, int size, double[] burdens, double away, int[][] links) {
        Pos first = blocks.get(seed);
        List<Pos> batch = new ArrayList<>(List.of(first));
        int n = blocks.size();
        // How far each block is from the nearest one that was chosen. Only those within a link's length can come next.
        double[] gaps = new double[n];
        Arrays.fill(gaps, Double.POSITIVE_INFINITY);
        boolean[] taken = new boolean[n];
        taken[seed] = true;
        int[] open = new int[n];
        int opened = 0;
        int last = seed;
        double effort = 0;
        while (batch.size() < size) {
            Pos from = blocks.get(last);
            if (links == null) {
                for (int i = 0; i < n; i++) {
                    opened = reach(blocks, from, i, taken, gaps, open, opened);
                }
            } else {
                for (int i : links[last]) {
                    opened = reach(blocks, from, i, taken, gaps, open, opened);
                }
            }
            int next = -1;
            double least = Double.POSITIVE_INFINITY;
            for (int k = 0; k < opened; k++) {
                int i = open[k];
                if (taken[i]) {
                    continue;
                }
                double cost = gaps[i] + burdens[i] + COMPACT * distance(first, blocks.get(i));
                if (cost < least || cost == least && i < next) {
                    next = i;
                    least = cost;
                }
            }
            if (next < 0) {
                break;
            }
            taken[next] = true;
            last = next;
            batch.add(blocks.get(next));
            effort += gaps[next];
        }
        return new Batch(batch, effort, away);
    }

    private static int reach(List<Pos> blocks, Pos from, int i, boolean[] taken, double[] gaps, int[] open, int opened) {
        if (taken[i]) {
            return opened;
        }
        double gap = distance(from, blocks.get(i));
        if (gap > LINK) {
            return opened;
        }
        if (gaps[i] == Double.POSITIVE_INFINITY) {
            open[opened++] = i;
        }
        gaps[i] = Math.min(gaps[i], gap <= TOUCHING ? 0 : gap);
        return opened;
    }

    private static double distance(Pos a, Pos b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
