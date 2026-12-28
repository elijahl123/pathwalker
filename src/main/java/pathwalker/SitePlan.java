package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import pathwalker.core.BuildPlanner;
import pathwalker.core.Cell;
import pathwalker.core.Pos;

/**
 * The plan for the layers that are being built: where to stand, one place after the other, and what to place from each.
 * It is worked out in the background from a copy of what stands there, while the player waits.
 */
final class SitePlan {
    /** How many plans are worked on side by side, each in its own way. */
    private static final int THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4);
    private static final ExecutorService BACKGROUND = Executors.newFixedThreadPool(THREADS, work -> {
        Thread thread = new Thread(work, "Pathwalker build plan");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    /** How long to compare ways to build a layer, for each block of it and at most. */
    private static final long PART_NANOS = 15_000_000, MOST_NANOS = 6_000_000_000L;
    /** The same for a plan that only has to be mended. */
    private static final long AGAIN_NANOS = 800_000_000;
    /** How many ways to compare for each block. */
    private static final int TRIES = 200;
    /** How long to copy blocks in a tick. */
    private static final long COPY_NANOS = 3_000_000;
    /** How far around the blocks to look, and how far below. */
    private static final int MARGIN = 6, BELOW = 12, ABOVE = 4;

    private final long begun = System.nanoTime();
    private final Pos start;
    private final List<BuildPlanner.Part> parts;
    private final BuildPlanner.Site site;
    private final BiPredicate<Pos, Pos> hopeless;
    private final List<Pos> before;
    private int copied;
    private List<Future<BuildPlanner.Plan>> work;
    private Deque<BuildPlanner.Stop> stops;
    private BuildPlanner.Plan plan;

    /**
     * @param ground   how high the building begins
     * @param hopeless what didn't work from where so far, see {@link BuildPlanner}
     * @param before   the stops of the plan that this one replaces, if any
     */
    SitePlan(BlockPos start, List<BuildPlanner.Part> parts, int ground, BiPredicate<Pos, Pos> hopeless, List<Pos> before) {
        this.hopeless = hopeless;
        this.before = List.copyOf(before);
        this.start = new Pos(start.getX(), start.getY(), start.getZ());
        this.parts = List.copyOf(parts);
        int x0 = start.getX(), x1 = x0, y0 = start.getY(), y1 = y0, z0 = start.getZ(), z1 = z0;
        for (BuildPlanner.Part part : parts) {
            x0 = Math.min(x0, part.pos().x());
            x1 = Math.max(x1, part.pos().x());
            y0 = Math.min(y0, part.pos().y());
            y1 = Math.max(y1, part.pos().y());
            z0 = Math.min(z0, part.pos().z());
            z1 = Math.max(z1, part.pos().z());
        }
        site = new BuildPlanner.Site(new Pos(x0 - MARGIN, Math.max(y0 - BELOW, Math.min(y0, ground) - 2), z0 - MARGIN), new Pos(x1 + MARGIN, y1 + ABOVE, z1 + MARGIN));
    }

    /**
     * Goes on with it. True once there is a plan.
     *
     * @param kept  where a block of the building goes, so that nothing else may be put there
     * @param inner where nobody gets once the building is done
     */
    boolean work(WorldView view, Predicate<BlockPos> kept, Predicate<BlockPos> inner) {
        if (stops != null) {
            return true;
        }
        long end = System.nanoTime() + COPY_NANOS;
        while (copied < site.size()) {
            Pos p = site.at(copied);
            byte kind = kind(view.now(p.x(), p.y(), p.z()));
            BlockPos place = new BlockPos(p.x(), p.y(), p.z());
            site.set(copied++, kind != BuildPlanner.FREE ? kind : kept.test(place) ? BuildPlanner.KEPT : inner.test(place) ? BuildPlanner.INNER : kind);
            if ((copied & 255) == 0 && System.nanoTime() > end) {
                return false;
            }
        }
        if (work == null) {
            work = new ArrayList<>();
            for (int seed = 1; seed <= THREADS; seed++) {
                int own = seed;
                work.add(BACKGROUND.submit(() -> new BuildPlanner(site, parts, start, hopeless)
                        .plan(Math.min(before.isEmpty() ? MOST_NANOS : AGAIN_NANOS, PART_NANOS * parts.size()), TRIES * parts.size(), own, before)));
            }
        }
        if (!work.stream().allMatch(Future::isDone)) {
            return false;
        }
        plan = new BuildPlanner.Plan(List.of(), Double.MAX_VALUE, 0, List.of(), 0);
        int tries = 0;
        for (Future<BuildPlanner.Plan> one : work) {
            try {
                BuildPlanner.Plan found = one.get();
                tries += found.tries();
                plan = found.cost() < plan.cost() ? found : plan;
            } catch (ExecutionException | InterruptedException e) {
                PathwalkerClient.LOGGER.warn("Couldn't plan these blocks", e);
            }
        }
        stops = new ArrayDeque<>(plan.stops());
        PathwalkerClient.LOGGER.info("Planned {} blocks: {} stops, {} blocks to climb on, {} left out, about {} ticks, the best of {} ways in {} s", parts.size(),
                stops.size(), plan.climbs(), plan.leftOut().size(), Math.round(plan.cost()), tries, String.format("%.1f", (System.nanoTime() - begun) / 1e9));
        return true;
    }

    static byte kind(Cell cell) {
        return cell.danger() || cell.water() || !cell.loaded() ? BuildPlanner.BAD : cell.door() || cell.climbable() ? BuildPlanner.WAY
                : cell.passable() ? BuildPlanner.FREE : cell.top() > 0 ? BuildPlanner.SOLID : BuildPlanner.THIN;
    }

    /** Where to stand next, or null when that was all. */
    BlockPos stand() {
        BuildPlanner.Stop stop = stops.peek();
        return stop == null ? null : new BlockPos(stop.feet().x(), stop.feet().y(), stop.feet().z());
    }

    /** What to place from there. */
    List<BlockPos> places() {
        List<BlockPos> places = new ArrayList<>();
        if (!stops.isEmpty()) {
            stops.peek().places().forEach(p -> places.add(new BlockPos(p.x(), p.y(), p.z())));
        }
        return places;
    }

    boolean isReady() {
        return stops != null;
    }

    /** Whether it leaves so much out that something must be wrong, such as the player being walled in. */
    boolean isPoor() {
        return 2 * plan.leftOut().size() > plan.stops().stream().mapToInt(stop -> stop.places().size()).sum();
    }

    /** Where else to stand after this one. */
    List<Pos> rest() {
        return stops.stream().skip(1).map(BuildPlanner.Stop::feet).toList();
    }

    void next() {
        stops.poll();
    }

    void cancel() {
        if (work != null) {
            work.forEach(w -> w.cancel(true));
        }
    }
}
