package pathwalker.core;

/** What to do next after a task has ended early, for the messages that don't say so themselves. */
public final class Advice {
    private Advice() { }

    /**
     * @param message  why it ended
     * @param breaking whether breaking blocks is allowed
     * @param placing  whether placing blocks is allowed
     * @param range    how far it may look, or 0 for no limit
     * @return the message, with a sentence on what to do about it where there is something to do
     */
    public static String with(String message, boolean breaking, boolean placing, int range) {
        String next = next(message, breaking, placing, range);
        return next == null ? message : message + " " + next;
    }

    static String next(String message, boolean breaking, boolean placing, int range) {
        if (message.contains("/")) {
            // It names a command already.
            return null;
        }
        if (message.contains("Couldn't find a way to") || message.contains("I can't get to")) {
            return !breaking ? "Breaking blocks is off, and /goto set breaking true lets me dig through."
                    : !placing ? "Placing blocks is off, and /goto set placing true lets me bridge gaps and climb."
                    : message.contains("protected area") ? "Start from outside it, or make it smaller with /wp protect."
                    : "Go closer or to another side of it and use the command again.";
        }
        if (message.contains("Couldn't find") || message.contains("I couldn't find any more")) {
            return range > 0 ? "/goto set range unlimited makes me look further than " + range + " blocks."
                    : message.contains("the server has sent") ? "Move on a bit and use the command again."
                    : message.contains("any more") ? "Use the command again in another place." : null;
        }
        if (message.contains("keep getting stuck") || message.contains("keeps changing")) {
            return "Move a few blocks away and use the command again.";
        }
        if (message.contains("Your inventory is full")) {
            return message.contains("Make some room") ? null : "Make room, for example with /putaway and a waypoint that has chests, and use the command again.";
        }
        if (message.contains("There is no room here to place")) {
            return "Stand on open, level ground and use the command again.";
        }
        if (message.contains("I keep coming back with too little")) {
            return "Get the rest yourself, or use the command again where there is more of it.";
        }
        if (message.contains("no tool left that gets drops")) {
            return "Make a new one with /craft and use the command again.";
        }
        return null;
    }
}
