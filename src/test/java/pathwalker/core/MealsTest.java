package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import pathwalker.core.Meals.Food;

class MealsTest {
    private static final Food STEAK = new Food(8, 12.8F);
    private static final Food BREAD = new Food(5, 6);
    private static final Food COOKIE = new Food(2, 0.4F);
    private static final Food STEW = new Food(10, 12);
    private static final Food FEAST = new Food(20, 20);

    private static int choose(int hunger, float missing, Food... foods) {
        return Meals.choose(Arrays.asList(foods), hunger, 0, missing);
    }

    @Test
    void waitsUntilAllOfTheBestFoodFits() {
        assertEquals(-1, choose(13, 0, BREAD, STEAK));
        assertEquals(1, choose(12, 0, BREAD, STEAK));
        assertEquals(-1, choose(11, 0, STEW));
        assertEquals(0, choose(10, 0, STEW));
    }

    @Test
    void neverWaitsUntilSprintingStops() {
        assertEquals(-1, choose(9, 0, FEAST));
        assertEquals(0, choose(8, 0, FEAST));
    }

    @Test
    void doesNotStopForEverySnack() {
        assertEquals(-1, choose(15, 0, COOKIE));
        assertEquals(0, choose(14, 0, COOKIE));
    }

    @Test
    void eatsAsSoonAsLostHealthWouldNotComeBack() {
        assertEquals(1, choose(17, 1, BREAD, STEAK));
        assertEquals(-1, choose(17, 0.5F, BREAD, STEAK));
        assertEquals(-1, choose(18, 5, BREAD, STEAK));
        assertEquals(1, choose(19, 6, BREAD, STEAK));
    }

    @Test
    void nothingWhenFullOrWithoutFood() {
        assertEquals(-1, choose(20, 15, STEAK));
        assertEquals(-1, choose(3, 15, null, null));
        assertEquals(-1, Meals.choose(List.of(), 3, 0, 15));
        assertEquals(1, choose(3, 15, null, BREAD));
    }

    @Test
    void theSmallerFoodWhenBothHealAsMuch() {
        // Saturation is nearly full, so only the hunger counts and both fill that up.
        assertEquals(1, Meals.choose(List.of(STEAK, BREAD), 17, 17, 4));
    }
}
