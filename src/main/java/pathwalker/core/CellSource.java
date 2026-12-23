package pathwalker.core;

@FunctionalInterface
public interface CellSource {
    Cell get(int x, int y, int z);

    /** Whether a water bucket emptied onto the block below puts water here, and does no harm. */
    default boolean canPour(int x, int y, int z) {
        return get(x, y, z).equals(Cell.AIR) && get(x, y - 1, z).top() == 1;
    }
}
