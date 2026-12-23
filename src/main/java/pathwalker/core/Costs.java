package pathwalker.core;

/** Rough move times in game ticks. */
public final class Costs {
    public static final double WALK = 3;
    public static final double WATER = 10;
    /** Swimming at a sprint, which takes water at least two deep. */
    public static final double SWIM = 5.5;
    public static final double SUBMERGED = 6;
    public static final double JUMP = 4;
    public static final double FALL = 1.5;
    public static final double CLIMB = 8.5;
    public static final double LEAP = 5;
    /** Pouring out a water bucket under a fall and picking the water up again. */
    public static final double BUCKET = 12;
    public static final double DOOR = 6;
    /** Turning to a block and starting on it, on top of the break time itself. */
    public static final double BREAK_EXTRA = 6;
    /** Sneaking to the edge and putting a block there. Enough to make a short way round better than using up blocks. */
    public static final double BRIDGE = 26;
    /** Jumping up and putting a block underneath. */
    public static final double PILLAR = 18;
    public static final double NEAR_DANGER = 12;
    /** Breaking a block that holds back water, which then fills the tunnel. */
    public static final double FLOODING = 200;
    /** Digging is this many times slower with the head under water, and again when not standing on anything. */
    public static final double SLOW_DIGGING = 5;

    private Costs() { }
}
