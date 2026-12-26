package pathwalker;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.core.BlockPos;
import pathwalker.core.Goal;
import pathwalker.core.Path;
import pathwalker.core.Pos;
import pathwalker.core.Search;
import pathwalker.core.Skills;

/**
 * A search for a path. It begins on the game's own thread, where most are done at once, and a long one moves to a thread
 * of its own with copies of the loaded chunks.
 */
final class SearchTask {
    private static final ExecutorService BACKGROUND = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "Pathwalker search");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    private static final long COPY_NANOS = 3_000_000;
    /** How often to look whether anyone still wants the result. */
    private static final long SLICE_NANOS = 2_000_000;
    /** Set once something went wrong in the background, and then every search stays on the game's thread. */
    private static boolean broken;
    /** How long to wait for the background in every tick. For tests, whose ticks are much shorter than real ones. */
    static long patience;

    private final Search search;
    private final SearchWorld world;
    private final Pos start;
    private final boolean needsHeights;
    private Terrain.Copy copy;
    private int ticks;
    private boolean alone;
    private volatile boolean cancelled;
    private volatile boolean previewWanted;
    private volatile Path preview;
    private volatile boolean done;
    private volatile Throwable problem;

    /** @param out whether to look for the way into the open first, with the goal coming after that */
    SearchTask(WorldView view, Pos start, Goal goal, boolean out, Skills skills, int maxNodes, double greed) {
        this.start = start;
        needsHeights = out;
        world = new SearchWorld(view);
        search = Search.create(world, start, out ? new Goal.Surface(world, goal) : goal, skills, maxNodes, greed);
    }

    /**
     * Goes on with the search, and is to be called in every tick until it is done.
     *
     * @param nanos about how long it may take here before it moves to the background
     */
    boolean work(long nanos) {
        ticks++;
        if (copy == null) {
            if (search.advance(nanos) != Search.Status.RUNNING) {
                return true;
            }
            copy = broken || alone ? null : world.copy(start.x(), start.z(), needsHeights);
            alone = copy == null;
            if (copy != null) {
                copy.work(COPY_NANOS);
                BACKGROUND.execute(this::run);
            }
            return false;
        }
        copy.work(COPY_NANOS);
        long begin = System.nanoTime();
        Lag.waiting = patience > 0;
        for (long end = begin + patience; !done && System.nanoTime() < end; ) {
            Thread.onSpinWait();
        }
        Lag.waited += System.nanoTime() - begin;
        Lag.waiting = false;
        return done;
    }

    /** Whether something that goes on in the background is done. Tests wait a little for it, since their ticks are short. */
    static boolean await(java.util.concurrent.Future<?> work) {
        long begin = System.nanoTime();
        Lag.waiting = patience > 0;
        for (long end = begin + patience; !work.isDone() && System.nanoTime() < end; ) {
            Thread.onSpinWait();
        }
        Lag.waited += System.nanoTime() - begin;
        Lag.waiting = false;
        return work.isDone();
    }

    private void run() {
        try {
            while (!cancelled && search.advance(SLICE_NANOS) == Search.Status.RUNNING) {
                if (previewWanted && preview == null) {
                    preview = search.preview();
                }
            }
        } catch (CancellationException e) {
            // Nobody wants the result any more.
        } catch (Throwable e) {
            problem = e;
        }
        done = true;
    }

    void cancel() {
        cancelled = true;
        if (copy != null) {
            copy.close();
        }
    }

    /** Whether the search broke off in the background. It has to be done again, which will then not happen there. */
    boolean failed() {
        if (problem == null) {
            return false;
        }
        PathwalkerClient.LOGGER.error("A search in the background broke off at {}, so searches stay on the game's thread from now on",
                new BlockPos(start.x(), start.y(), start.z()), problem);
        broken = true;
        return true;
    }

    /** How many ticks this has been going on. */
    int ticks() {
        return ticks;
    }

    /** The way to the closest point so far, or null while there is none. Asking begins the work on it. */
    Path preview() {
        previewWanted = true;
        return preview;
    }

    Search.Status status() {
        return search.status();
    }

    boolean sawUnloaded() {
        return search.sawUnloaded();
    }

    boolean isGoalUnloaded() {
        return search.isGoalUnloaded();
    }

    int expanded() {
        return search.expanded();
    }

    int maxNodes() {
        return search.maxNodes();
    }

    double cost() {
        return search.cost();
    }

    Path path() {
        return search.path();
    }
}
