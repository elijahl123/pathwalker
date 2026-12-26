package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AdviceTest {
    @Test
    void aSettingThatIsInTheWayIsNamed() {
        assertTrue(Advice.with("Couldn't find a way to home.", false, true, 0).endsWith("/goto set breaking true lets me dig through."));
        assertTrue(Advice.with("Couldn't find a way to home.", true, false, 0).contains("/goto set placing true"));
        assertTrue(Advice.with("Couldn't find Diamond Ore within 64 blocks.", true, true, 64).contains("/goto set range unlimited"));
    }

    @Test
    void aMessageThatNamesACommandStaysAsItIs() {
        String message = "The horse can't get any closer. To go on without it, get off and use /goto again.";
        assertEquals(message, Advice.with(message, true, true, 0));
    }

    @Test
    void nothingIsMadeUpForOtherMessages() {
        assertEquals("You have 12 Raw Iron.", Advice.with("You have 12 Raw Iron.", true, true, 0));
        assertEquals("Couldn't find Diamond Ore.", Advice.with("Couldn't find Diamond Ore.", true, true, 0));
    }

    @Test
    void aFullInventoryPointsToPutaway() {
        assertTrue(Advice.with("Your inventory is full.", true, true, 0).contains("/putaway"));
    }
}
