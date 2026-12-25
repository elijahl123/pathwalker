package pathwalker.chatgpt;

/** Something that went wrong with ChatGPT. The message is for the player and never holds anything secret. */
public final class Trouble extends Exception {
    public Trouble(String message) {
        super(message);
    }

    Trouble(String message, Throwable cause) {
        super(message, cause);
    }
}
