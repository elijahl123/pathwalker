package pathwalker.core;

import java.util.Map;

/**
 * Keeps a task from acting on a shortage that has only just turned up, until the server has said what the player
 * really carries. On a server that lags, its word about a slot can come after the player has put something else
 * there, and for a moment a whole stack looks gone on screen.
 *
 * @param <K> what is counted, such as items
 */
public final class Doubt<K> {
    private final int patience;
    private Map<K, Integer> believed = Map.of();
    private boolean doubting;
    private boolean confirmed;
    private int waited;
    private int answersBefore;

    /** @param patience how many calls to wait for the server before taking the shortage as it is */
    public Doubt(int patience) {
        this.patience = patience;
    }

    /**
     * Whether the shortage can be acted on. Called every tick with what is lacking then.
     *
     * @param lacking what is short, and how many
     * @param answers how often the server has sent the whole inventory so far
     * @param ask     has the server send it again
     */
    public boolean isSure(Map<K, Integer> lacking, int answers, Runnable ask) {
        if (lacking.entrySet().stream().allMatch(e -> believed.getOrDefault(e.getKey(), 0) >= e.getValue())) {
            // Nothing new. What is lacking only gets less while it is being fetched.
            believed = Map.copyOf(lacking);
            doubting = false;
            return true;
        }
        if (!doubting) {
            doubting = true;
            confirmed = false;
            waited = 0;
            answersBefore = answers;
            ask.run();
            return false;
        }
        if (answers == answersBefore && ++waited < patience) {
            return false;
        }
        if (answers != answersBefore && !confirmed) {
            // That may have been an answer to an earlier question, from before the server knew of the last clicks.
            // The next one can't be.
            confirmed = true;
            waited = 0;
            answersBefore = answers;
            ask.run();
            return false;
        }
        believed = Map.copyOf(lacking);
        doubting = false;
        return true;
    }
}
