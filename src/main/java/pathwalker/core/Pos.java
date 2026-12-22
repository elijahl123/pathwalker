package pathwalker.core;

/** An integer block position. A path position is the block the player's feet are in. */
public record Pos(int x, int y, int z) {
    /** Packs a position into a long: 26 bits each for x and z, 12 for y. */
    public static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    public static Pos unpack(long key) {
        return new Pos((int) (key >> 38), (int) (key << 52 >> 52), (int) (key << 26 >> 38));
    }
}
