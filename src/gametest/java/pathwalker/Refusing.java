package pathwalker;

/** Lets a test have the server pass over placed blocks without a word, as it does when it has the player a step behind. */
public final class Refusing {
    /** How many of the next placed blocks the server passes over. */
    public static volatile int left;

    private Refusing() {
    }
}
