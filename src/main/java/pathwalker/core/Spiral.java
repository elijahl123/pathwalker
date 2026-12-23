package pathwalker.core;

/** Visits every cell of a grid, ring by ring outwards from the middle. */
public final class Spiral {
    private int ring;
    private int step;
    private int x;
    private int z;

    /** How many rings out the current cell is. */
    public int ring() {
        return ring;
    }

    public int x() {
        return x;
    }

    public int z() {
        return z;
    }

    /** Moves to the next cell. A new spiral starts at 0, 0. */
    public void advance() {
        if (step == 8 * ring) {
            ring++;
            step = 0;
        }
        int side = step / (2 * ring), along = step % (2 * ring);
        step++;
        switch (side) {
            case 0 -> set(ring, -ring + along);
            case 1 -> set(ring - along, ring);
            case 2 -> set(-ring, ring - along);
            default -> set(-ring + along, -ring);
        }
    }

    private void set(int x, int z) {
        this.x = x;
        this.z = z;
    }
}
