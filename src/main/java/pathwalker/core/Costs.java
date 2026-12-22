package pathwalker.core;

/** Rough move times in game ticks. */
public final class Costs {
    public static final double WALK = 3.6;
    public static final double WATER = 10;
    public static final double SUBMERGED = 6;
    public static final double JUMP = 4;
    public static final double FALL = 1.5;
    public static final double CLIMB = 8.5;
    public static final double LEAP = 5;
    public static final double DOOR = 6;
    /** Turning to a block and starting on it, on top of the break time itself. */
    public static final double BREAK_EXTRA = 6;
    public static final double NEAR_DANGER = 12;
    /** Breaking a block that holds back water, which then fills the tunnel. */
    public static final double FLOODING = 200;
    /** Digging is this many times slower with the head under water, and again when not standing on anything. */
    public static final double SLOW_DIGGING = 5;

    private Costs() { }
}
