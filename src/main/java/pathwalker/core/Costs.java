package pathwalker.core;

/** Rough move times in game ticks. */
public final class Costs {
    public static final double WALK = 3;
    public static final double WATER = 10;
    /** Swimming at a sprint, which takes water at least two deep. */
    public static final double SWIM = 5.5;
    public static final double SUBMERGED = 6;
    /** Rowing over open water. */
    public static final double BOAT = 2.7;
    /** Putting a boat on the water, getting in and out, and picking it up again. */
    public static final double BOARDING = 80;
    public static final double JUMP = 4;
    public static final double FALL = 1.5;
    public static final double CLIMB = 8.5;
    public static final double LEAP = 5;
    /** Pouring out a water bucket under a fall and picking the water up again. */
    public static final double BUCKET = 12;
    public static final double DOOR = 6;
    /** Turning to a block and starting on it, on top of the break time itself. */
    public static final double BREAK_EXTRA = 6;
    /** The part of that which is the game's pause after every block. */
    public static final double BREAK_PAUSE = 5;
    /** Sneaking to the edge and putting a block there. Enough to make a short way round better than using up blocks. */
    public static final double BRIDGE = 26;
    /** Jumping up and putting a block underneath. */
    public static final double PILLAR = 10;
    public static final double NEAR_DANGER = 12;
    /** Walking over leaves that are about to decay counts as this many times as long, and more for every one of them. */
    public static final double WITHERING = 6;
    public static final double GIVING_WAY = 25;
    /** The same high up, where nothing below would stop the fall. */
    public static final double GIVING_WAY_HIGH = 100;
    /** Landing on farmland, which ruins it. Enough to go a good way round. */
    public static final double TRAMPLING = 60;
    /** Breaking a block that holds back water, which then fills the tunnel. */
    public static final double FLOODING = 200;
    /**
     * For every block that is broken with the head under water, on top of the time it takes. It means going up for air
     * and coming back, so a good way round on dry land is better.
     */
    public static final double WET_DIGGING = 40;
    /** The most that one step of digging counts towards holding the player's breath. They can come up for air in between. */
    public static final double WET_STEP = 60;
    /** The same for water that is deep, which goes on coming in wherever the tunnel leads down from there. */
    public static final double DEEP_FLOODING = 800;
    /** Digging next to sand or gravel that hangs over a hole, which brings all of it down. */
    public static final double CAVE_IN = 40;
    /** Digging is this many times slower with the head under water, and again when not standing on anything. */
    public static final double SLOW_DIGGING = 5;

    private Costs() { }
}
