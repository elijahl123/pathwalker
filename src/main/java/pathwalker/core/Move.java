package pathwalker.core;

/** How the player gets from one path position to the next. */
public enum Move {
    START, WALK, DIAGONAL, UP, DROP, DIG_DOWN, LEAP, SWIM_UP, SWIM_DOWN, CLIMB_UP, CLIMB_DOWN,
    /** Forward onto a block that is placed first. */
    BRIDGE,
    /** Straight up, placing a block underneath. */
    PILLAR,
    /** On a horse, one block on, and a step up or down where there is one. */
    RIDE,
    /** On a horse, over something in a charged jump. */
    HURDLE;

    /** Whether the player ends up standing on a block placed for this move. */
    public boolean places() {
        return this == BRIDGE || this == PILLAR;
    }

    /** Whether this is for a horse, whose positions are the first of two by two blocks. */
    public boolean rides() {
        return this == RIDE || this == HURDLE;
    }
}
