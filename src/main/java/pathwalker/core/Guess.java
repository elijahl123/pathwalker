package pathwalker.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Finds the names that a mistyped one most likely stands for. */
public final class Guess {
    private static final int MOST = 3;

    private Guess() { }

    /**
     * @param word  what was typed
     * @param names everything that could have been meant, with or without "minecraft:" in front
     * @return " Did you mean a, b or c?" with a space in front, or nothing when no name is anywhere near
     */
    public static String hint(String word, Collection<String> names) {
        List<String> close = closest(word, names);
        if (close.isEmpty()) {
            return "";
        }
        String last = close.get(close.size() - 1);
        return " Did you mean " + (close.size() == 1 ? last : String.join(", ", close.subList(0, close.size() - 1)) + " or " + last) + "?";
    }

    /** The few names nearest to the word, best first: one that starts with it, holds it, or is a slip of the keys away. */
    public static List<String> closest(String word, Collection<String> names) {
        String typed = bare(word);
        if (typed.isEmpty()) {
            return List.of();
        }
        record Scored(String name, int score) { }
        List<Scored> scored = new ArrayList<>();
        for (String name : names) {
            String bare = bare(name);
            int score;
            if (bare.equals(typed)) {
                score = 0;
            } else if (bare.startsWith(typed)) {
                score = 1;
            } else if (bare.contains(typed) || typed.length() > 3 && typed.contains(bare) && bare.length() > 2) {
                score = 2;
            } else {
                int slips = distance(typed, bare, 1 + typed.length() / 4);
                if (slips < 0) {
                    continue;
                }
                score = 2 + slips;
            }
            scored.add(new Scored(bare, score * 100 + Math.abs(bare.length() - typed.length())));
        }
        return scored.stream().sorted(Comparator.comparingInt(Scored::score).thenComparing(Scored::name)).map(Scored::name).distinct().limit(MOST).toList();
    }

    private static String bare(String name) {
        String lower = name.toLowerCase(Locale.ROOT).trim().replace(' ', '_');
        return lower.startsWith("minecraft:") ? lower.substring("minecraft:".length()) : lower;
    }

    /** How many letters to add, drop or change to get from one to the other, or -1 when more than the limit. */
    static int distance(String a, String b, int limit) {
        if (Math.abs(a.length() - b.length()) > limit) {
            return -1;
        }
        int[] before = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            before[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int[] row = new int[b.length() + 1];
            row[0] = i;
            int least = i;
            for (int j = 1; j <= b.length(); j++) {
                row[j] = Math.min(Math.min(row[j - 1], before[j]) + 1, before[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                least = Math.min(least, row[j]);
            }
            if (least > limit) {
                return -1;
            }
            before = row;
        }
        return before[b.length()] <= limit ? before[b.length()] : -1;
    }
}
