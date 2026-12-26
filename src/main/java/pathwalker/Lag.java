package pathwalker;

/** How long the mod keeps the game's own thread busy in each tick, which is what shows as a stutter. */
final class Lag {
    static final boolean DEBUG = Boolean.getBoolean("pathwalker.debug");
    static final boolean ALL = Boolean.getBoolean("pathwalker.all");
    /** For tests: also measure the time the thread worked, not only the time that passed. */
    static final boolean DEBUG_CPU = System.getProperty("pathwalker.scenario") != null || DEBUG;

    /** Ticks that took up to 1, 2, 5, 10, 20, 50 ms, and longer. */
    static final long[] LIMITS = {1_000_000, 2_000_000, 5_000_000, 10_000_000, 20_000_000, 50_000_000, Long.MAX_VALUE};
    static final int[] counts = new int[LIMITS.length];
    static long slowest;
    static long total;
    /** Time spent waiting on purpose during the current tick, which only tests do. */
    static volatile long waited;
    /** Whether the game's thread is waiting on purpose right now. */
    static volatile boolean waiting;

    /** For tests: where the game's thread is when a tick takes long, and how often. */
    static final java.util.Map<String, Integer> culprits = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile long began;
    private static volatile Thread game;
    private static volatile boolean sampled;
    private static volatile boolean sampledLate;

    private Lag() { }

    /** Starts looking at what the game's thread is doing whenever a tick has taken 15 ms. */
    static void watch() {
        if (game != null) {
            return;
        }
        game = Thread.currentThread();
        Thread watcher = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(3);
                } catch (InterruptedException e) {
                    return;
                }
                long since = began;
                boolean late = since != 0 && sampled && !sampledLate && System.nanoTime() - since > 45_000_000;
                if (!waiting && (since != 0 && !sampled && System.nanoTime() - since - waited > 15_000_000 || late && System.nanoTime() - since - waited > 45_000_000)) {
                    sampled = true;
                    sampledLate = late;
                    StringBuilder where = new StringBuilder();
                    int frames = 0;
                    for (StackTraceElement frame : game.getStackTrace()) {
                        if (frame.getClassName().startsWith("pathwalker") && !frame.getClassName().contains("Lag") && frames++ < 9) {
                            where.append(frame.getClassName().replace("pathwalker.", "")).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber()).append(" < ");
                        }
                    }
                    if (!where.toString().contains("SearchTask.work")) {
                        culprits.merge((late ? "LONG " : "") + where, 1, Integer::sum);
                    }
                }
            }
        }, "Pathwalker lag watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    /** The same counted in time the game's thread really worked, which other programs on the computer don't change. */
    static final int[] busyCounts = new int[LIMITS.length];
    static long busiest;
    private static long busyFrom;
    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();

    static void begin() {
        busyFrom = DEBUG_CPU ? THREADS.getCurrentThreadCpuTime() : 0;
        sampled = false;
        sampledLate = false;
        began = System.nanoTime();
    }

    static void add(long nanos) {
        began = 0;
        if (DEBUG_CPU) {
            long busy = THREADS.getCurrentThreadCpuTime() - busyFrom - waited;
            busiest = Math.max(busiest, busy);
            for (int i = 0; i < LIMITS.length; i++) {
                if (busy <= LIMITS[i]) {
                    busyCounts[i]++;
                    break;
                }
            }
        }
        nanos -= waited;
        waited = 0;
        slowest = Math.max(slowest, nanos);
        total += nanos;
        for (int i = 0; i < LIMITS.length; i++) {
            if (nanos <= LIMITS[i]) {
                counts[i]++;
                break;
            }
        }
    }

    static void reset() {
        culprits.clear();
        java.util.Arrays.fill(counts, 0);
        java.util.Arrays.fill(busyCounts, 0);
        busiest = 0;
        slowest = 0;
        total = 0;
    }

    static String summary() {
        return "slowest tick " + slowest / 100_000 / 10.0 + " ms, over 5 ms: " + (counts[3] + counts[4] + counts[5] + counts[6])
                + ", over 10 ms: " + (counts[4] + counts[5] + counts[6]) + ", over 20 ms: " + (counts[5] + counts[6]) + ", over 50 ms: " + counts[6]
                + ", mean " + (total / Math.max(1, java.util.Arrays.stream(counts).sum())) / 1000 + " us"
                + (DEBUG_CPU ? " | busy: slowest " + busiest / 100_000 / 10.0 + " ms, over 20 ms: " + (busyCounts[5] + busyCounts[6]) + ", over 50 ms: " + busyCounts[6] : "");
    }
}
