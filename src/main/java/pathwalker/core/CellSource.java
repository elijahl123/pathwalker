package pathwalker.core;

@FunctionalInterface
public interface CellSource {
    Cell get(int x, int y, int z);
}
