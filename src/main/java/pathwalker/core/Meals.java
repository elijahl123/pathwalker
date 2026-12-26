package pathwalker.core;

import java.util.List;

/** Decides what to eat and when, from the points that food gives. Knows nothing about the game itself. */
public final class Meals {
    private static final int FULL = 20;
    /** Health only comes back with at least this much hunger. */
    private static final int HEALING = 18;
    /** From this much missing health on, it is worth filling up to the top, where health comes back 8 times as fast. */
    private static final float BADLY_HURT = 6;
    /** Small snacks wait until here as well, or the player would stop for a bite all the time. */
    private static final int PECKISH = 14;
    /** Never waits longer than this, whatever the food gives. At 6 the player can't sprint any more. */
    private static final int STARVING = 8;

    private Meals() {
    }

    /** What a food gives: points of hunger (two for each symbol) and of saturation, which health is made from. */
    public record Food(int nutrition, float saturation) {
        float points() {
            return nutrition + saturation;
        }

        /** The part that isn't lost. Saturation can't go above the hunger. */
        float gain(int hunger, float full) {
            int after = Math.min(FULL, hunger + nutrition);
            return after - hunger + Math.min(Math.max(0, after - full), saturation);
        }
    }

    /**
     * What to eat now, as an index in the list, or -1 to eat nothing yet. Entries that can't be eaten are null.
     *
     * @param hunger how full the player is, 20 at most
     * @param saturation what is left of it
     * @param missing the health that has to come back, 0 when that is no reason to eat
     */
    public static int choose(List<Food> foods, int hunger, float saturation, float missing) {
        if (hunger >= FULL) {
            return -1;
        }
        boolean heal = missing >= 1 && hunger < HEALING || missing >= BADLY_HURT;
        int best = -1;
        for (int i = 0; i < foods.size(); i++) {
            if (foods.get(i) != null && (best < 0 || isBetter(foods.get(i), foods.get(best), heal, hunger, saturation))) {
                best = i;
            }
        }
        return best < 0 || heal || hunger <= limit(foods.get(best)) ? best : -1;
    }

    /** The hunger at which all of this food fits. */
    private static int limit(Food food) {
        return Math.clamp(FULL - food.nutrition(), STARVING, PECKISH);
    }

    private static boolean isBetter(Food a, Food b, boolean heal, int hunger, float saturation) {
        if (!heal) {
            return a.points() > b.points();
        }
        float more = a.gain(hunger, saturation) - b.gain(hunger, saturation);
        // With the same gain, the smaller one is enough.
        return more > 0.01F || more > -0.01F && a.points() < b.points();
    }
}
