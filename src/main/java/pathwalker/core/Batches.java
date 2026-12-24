package pathwalker.core;

import java.util.ArrayList;
import java.util.Arrays;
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

    private record Batch(List<Pos> blocks, double effort) { }

    private Batches() { }

    /**
     * The batch that takes the least walking for each of its blocks.
     *
     * @param blocks all there is to choose from, the nearest first
     * @param burden how much less a block is wanted than others that are equally close, from 0 to 1
     */
    public static List<Pos> choose(List<Pos> blocks, Pos from, int size, ToDoubleFunction<Pos> burden) {
        if (blocks.isEmpty()) {
            return List.of();
        }
        double[] burdens = blocks.stream().mapToDouble(burden).toArray();
        double nearest = distance(from, blocks.get(0));
        Batch best = null;
        double least = Double.POSITIVE_INFINITY;
        for (Pos seed : blocks.subList(0, Math.min(MAX_SEEDS, blocks.size()))) {
            double away = distance(from, seed);
            if (away > nearest + DETOUR) {
                break;
            }
            Batch batch = grow(seed, blocks, size, burdens);
            double effort = (away + batch.effort) / batch.blocks.size();
            if (effort < least - 1e-9) {
                best = batch;
                least = effort;
            }
        }
        return best.blocks;
    }

    /** A block and those close to it. What touches comes before everything else, so a vein stays together. */
    public static List<Pos> around(Pos seed, List<Pos> blocks, int size, ToDoubleFunction<Pos> burden) {
        return grow(seed, blocks, size, blocks.stream().mapToDouble(burden).toArray()).blocks;
    }

    private static Batch grow(Pos seed, List<Pos> blocks, int size, double[] burdens) {
        List<Pos> batch = new ArrayList<>(List.of(seed));
        List<Pos> rest = new ArrayList<>(blocks);
        rest.remove(seed);
        double[] gaps = new double[rest.size()];
        Arrays.fill(gaps, Double.POSITIVE_INFINITY);
        Pos last = seed;
        double effort = 0;
        while (batch.size() < size) {
            int next = -1;
            double least = Double.POSITIVE_INFINITY;
            for (int i = 0; i < gaps.length; i++) {
                Pos p = rest.get(i);
                if (p == null) {
                    continue;
                }
                double gap = distance(last, p);
                gaps[i] = Math.min(gaps[i], gap <= TOUCHING ? 0 : gap);
                double cost = gaps[i] + burdens[i] + COMPACT * distance(seed, p);
                if (gaps[i] <= LINK && cost < least) {
                    next = i;
                    least = cost;
                }
            }
            if (next < 0) {
                break;
            }
            last = rest.set(next, null);
            batch.add(last);
            effort += gaps[next];
        }
        return new Batch(batch, effort);
    }

    private static double distance(Pos a, Pos b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
