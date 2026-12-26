package pathwalker.core;

/**
 * What the path search needs to know about one block.
 *
 * @param passable   the player's body fits through it (air, plants, water, thin carpets)
 * @param top        height of the surface a player can stand on, 0 when there is none
 * @param water      the player swims in it
 * @param danger     touching or standing on it hurts or traps the player
 * @param climbable  ladder, vine and similar. With a top it is scaffolding, which holds the player up from above only
 * @param falling    sand, gravel and similar, which drop when the block below is removed
 * @param door       can be opened by hand
 * @param loaded     false when the chunk is not available
 * @param breakTicks time to break it with the best available tool, infinite when it must not be broken
 * @param effort     how many times that time to count when choosing a path
 * @param drag       how many times as long as usual it takes to walk over it, more than 1 for soul sand and similar
 * @param soft       farmland, which turns to dirt when somebody lands on it from a jump
 */
public record Cell(boolean passable, double top, boolean water, boolean danger, boolean climbable,
                   boolean falling, boolean door, boolean loaded, double breakTicks, double effort, double drag, boolean soft) {
    public static final double NEVER = Double.POSITIVE_INFINITY;
    public static final Cell AIR = new Cell(true, 0, false, false, false, false, false, true, NEVER);
    public static final Cell WATER = new Cell(true, 0, true, false, false, false, false, true, NEVER);
    public static final Cell LAVA = new Cell(true, 0, false, true, false, false, false, true, NEVER);
    public static final Cell LADDER = new Cell(true, 0, false, false, true, false, false, true, NEVER);
    public static final Cell SCAFFOLDING = new Cell(true, 1, false, false, true, false, false, true, NEVER);
    public static final Cell DOOR = new Cell(false, 0, false, false, false, false, true, true, NEVER);
    public static final Cell UNLOADED = new Cell(false, 0, false, false, false, false, false, false, NEVER);

    public Cell(boolean passable, double top, boolean water, boolean danger, boolean climbable, boolean falling,
                boolean door, boolean loaded, double breakTicks, double effort, double drag) {
        this(passable, top, water, danger, climbable, falling, door, loaded, breakTicks, effort, drag, false);
    }

    public Cell(boolean passable, double top, boolean water, boolean danger, boolean climbable, boolean falling,
                boolean door, boolean loaded, double breakTicks) {
        this(passable, top, water, danger, climbable, falling, door, loaded, breakTicks, 1, 1);
    }

    /** The same block, but one that must not be broken. */
    public Cell unbreakable() {
        return breakTicks == NEVER ? this
                : new Cell(passable, top, water, danger, climbable, falling, door, loaded, NEVER, 1, drag, soft);
    }

    public static Cell solid(double breakTicks) {
        return new Cell(false, 1, false, false, false, false, false, true, breakTicks);
    }
}
