package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class DoubtTest {
    private int asked;

    @Test
    void nothingLackingNeedsNoQuestion() {
        Doubt<String> doubt = new Doubt<>(100);
        assertTrue(doubt.isSure(Map.of(), 0, () -> asked++));
        assertEquals(0, asked);
    }

    @Test
    void aStackThatOnlyLookedGoneIsNotFetchedAgain() {
        Doubt<String> doubt = new Doubt<>(100);
        assertTrue(doubt.isSure(Map.of(), 0, () -> asked++));
        // The logs vanish from the screen.
        assertFalse(doubt.isSure(Map.of("log", 9), 0, () -> asked++));
        assertFalse(doubt.isSure(Map.of("log", 9), 0, () -> asked++));
        assertEquals(1, asked);
        // The server has answered, and they are back.
        assertTrue(doubt.isSure(Map.of(), 1, () -> asked++));
        assertEquals(1, asked);
    }

    @Test
    void aRealShortageIsBelievedOnceTheServerHasAnswered() {
        Doubt<String> doubt = new Doubt<>(100);
        assertFalse(doubt.isSure(Map.of("log", 9), 3, () -> asked++));
        // The first answer may be one to an earlier question, so it asks once more.
        assertFalse(doubt.isSure(Map.of("log", 9), 4, () -> asked++));
        assertTrue(doubt.isSure(Map.of("log", 9), 5, () -> asked++));
        // Less of it lacking, as it comes in, is no news.
        assertTrue(doubt.isSure(Map.of("log", 5), 5, () -> asked++));
        assertTrue(doubt.isSure(Map.of("log", 1), 5, () -> asked++));
        assertEquals(2, asked);
    }

    @Test
    void moreLackingThanBeforeIsAskedAbout() {
        Doubt<String> doubt = new Doubt<>(100);
        assertFalse(doubt.isSure(Map.of("log", 2), 0, () -> asked++));
        assertFalse(doubt.isSure(Map.of("log", 2), 1, () -> asked++));
        assertTrue(doubt.isSure(Map.of("log", 2), 2, () -> asked++));
        assertFalse(doubt.isSure(Map.of("log", 2, "brick", 1), 2, () -> asked++));
        assertFalse(doubt.isSure(Map.of("log", 3), 2, () -> asked++));
        assertEquals(3, asked);
    }

    @Test
    void aServerThatDoesNotAnswerIsNotWaitedForForEver() {
        Doubt<String> doubt = new Doubt<>(5);
        int calls = 1;
        while (!doubt.isSure(Map.of("log", 9), 0, () -> asked++)) {
            calls++;
        }
        assertEquals(6, calls);
        assertEquals(1, asked);
    }
}
