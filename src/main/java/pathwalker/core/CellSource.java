package pathwalker.core;

@FunctionalInterface
public interface CellSource {
    Cell get(int x, int y, int z);

    /** Whether a water bucket emptied onto the block below puts water here, and does no harm. */
    default boolean canPour(int x, int y, int z) {
        return get(x, y, z).equals(Cell.AIR) && get(x, y - 1, z).top() == 1;
    }

    /** Whether the player may put a block here. */
    default boolean canPlace(int x, int y, int z) {
        Cell c = get(x, y, z);
        return c.passable() && !c.danger() && !c.climbable();
    }

    /** How many times its real time a step to this place counts, 1 or more. More where monsters are near. */
    default double risk(int x, int y, int z) {
        return 1;
    }
}
