package pathwalker;

/** Whether the game draws the screen and keeps to its usual pace. The tests turn it off except to look at a picture. */
public final class Drawing {
    public static volatile boolean enabled = true;

    private Drawing() { }
}
