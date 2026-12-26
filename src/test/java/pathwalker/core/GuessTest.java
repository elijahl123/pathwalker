package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class GuessTest {
    private static final List<String> NAMES = List.of("minecraft:iron_ore", "deepslate_iron_ore", "iron_block", "stone", "zombie", "home", "cow");

    @Test
    void aSlipOfTheKeysFindsTheName() {
        assertEquals(List.of("zombie"), Guess.closest("zombei", NAMES));
        assertEquals(List.of("home"), Guess.closest("hom", NAMES));
    }

    @Test
    void aPartOfTheNameFindsAllThatHoldIt() {
        assertEquals(List.of("iron_ore", "iron_block", "deepslate_iron_ore"), Guess.closest("iron", NAMES));
    }

    @Test
    void spacesAndCapitalsDoNotMatter() {
        assertEquals(" Did you mean iron_ore or deepslate_iron_ore?", Guess.hint("Iron Ore", NAMES));
    }

    @Test
    void nothingNearGivesNoHint() {
        assertEquals("", Guess.hint("xylophone", NAMES));
        assertEquals("", Guess.hint("", NAMES));
    }
}
