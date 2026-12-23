package pathwalker.core;

/** How the player gets from one path position to the next. */
public enum Move {
    START, WALK, DIAGONAL, UP, DROP, DIG_DOWN, LEAP, SWIM_UP, SWIM_DOWN, CLIMB_UP, CLIMB_DOWN,
    /** Forward onto a block that is placed first. */
    BRIDGE,
    /** Straight up, placing a block underneath. */
    PILLAR;

    /** Whether the player ends up standing on a block placed for this move. */
    public boolean places() {
        return this == BRIDGE || this == PILLAR;
    }
}
