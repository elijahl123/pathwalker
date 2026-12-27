package pathwalker;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * The panel in the corner that says what the mod is doing: the task, the step it is on, what comes next and how far
 * along it is. Steps go here instead of into the chat, which is left for the beginning, the end and trouble.
 */
final class Status {
    /** The colours everything the mod shows is made of. The route and the panel's edge share one, as do goal and progress. */
    static final int ROUTE = 0xFF33CCFF;
    static final int GOAL = 0xFF44FF66;
    static final int WORK = 0xFFFF7733;
    static final int WAITING = 0xFFFFDD33;
    private static final int BACK = 0xA0101418;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int FAINT = 0xFFA8B0B8;
    private static final int TRACK = 0x50FFFFFF;
    private static final int MARGIN = 6;
    private static final int PAD = 5;
    private static final int LINE = 10;
    private static final int MIN_WIDTH = 120;
    private static final int MAX_WIDTH = 230;
    /** How long a passing note stays, in ticks. */
    private static final int FRESH = 100;
    private static final Pattern COUNT = Pattern.compile("(\\d+) of (\\d+)");

    private static String step;
    private static String next;
    private static String spoken;
    private static String progress;
    private static String note;
    private static long noteAt;
    private static long ticks;
    private static int failures;

    private Status() { }

    /** A step of the task that has begun, such as getting one of the materials. Shown in the panel, not in the chat. */
    static void step(Minecraft client, String text) {
        step(client, text, null);
    }

    /** The same, with what comes after it when that is known. */
    static void step(Minecraft client, String text, String then) {
        next = then;
        boolean same = text.equals(spoken);
        spoken = text;
        if (!same) {
            progress = null;
        }
        step = text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
        if (!PathwalkerClient.config.hud && !same && client.player != null) {
            // Without the panel, the chat is the only place for it.
            client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(text));
        }
    }

    /** How far along the step is, such as "Mined 9 of 24 Raw Iron", which stays until the step changes. Takes the place of the line above the hotbar. */
    static void progress(Minecraft client, String text) {
        if (COUNT.matcher(text).find()) {
            progress = text;
        } else {
            // Something in passing, such as eating: it goes away by itself.
            note = text;
            noteAt = ticks;
        }
        if (!PathwalkerClient.config.hud) {
            client.gui.hud.setOverlayMessage(net.minecraft.network.chat.Component.literal(text), false);
        }
    }

    static void tick(Walker walker) {
        ticks++;
        if (!walker.active() && walker.pausedTitle() == null) {
            step = null;
            next = null;
            spoken = null;
            progress = null;
        }
    }

    static void register(Walker walker) {
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("pathwalker", "status"), graphics -> {
            try {
                draw(graphics, walker);
            } catch (RuntimeException e) {
                // A panel that can't be drawn is no reason to end the game.
                if (failures++ % 1200 == 0) {
                    PathwalkerClient.LOGGER.error("Could not draw the panel", e);
                }
            }
        });
    }

    /** The lines of the panel, for tests too: the title first. Empty when there is nothing to show. */
    static List<String> lines(Walker walker) {
        List<String> lines = new ArrayList<>();
        String paused = walker.pausedTitle();
        String title = walker.active() ? walker.title() : paused;
        if (title == null) {
            return lines;
        }
        lines.add(Character.toUpperCase(title.charAt(0)) + title.substring(1) + (walker.active() ? "" : " (paused)"));
        if (!walker.active()) {
            lines.add("Go on with /resume");
            return lines;
        }
        if (step != null) {
            lines.add("Now: " + step);
        }
        String heading = walker.heading();
        if (heading != null) {
            lines.add("Going to: " + heading);
        }
        String then = next != null ? next : walker.next();
        if (then != null) {
            lines.add("Next: " + then);
        }
        if (note != null && ticks - noteAt <= FRESH) {
            lines.add(note);
        }
        if (progress != null) {
            lines.add(progress);
        }
        return lines;
    }

    private static void draw(GuiGraphicsExtractor graphics, Walker walker) {
        Minecraft client = Minecraft.getInstance();
        if (!PathwalkerClient.config.hud || client.player == null || client.gui.hud.isHidden() || client.gui.hud.getDebugOverlay().showDebugScreen()) {
            return;
        }
        List<String> lines = lines(walker);
        if (lines.isEmpty()) {
            return;
        }
        Font font = client.font;
        int width = MIN_WIDTH;
        for (int i = 0; i < lines.size(); i++) {
            lines.set(i, font.plainSubstrByWidth(lines.get(i), MAX_WIDTH - 2 * PAD - 3));
            width = Math.max(width, font.width(lines.get(i)) + 2 * PAD + 3);
        }
        boolean counted = walker.active() && progress != null;
        Matcher count = counted ? COUNT.matcher(progress) : null;
        boolean bar = count != null && count.find() && Integer.parseInt(count.group(2)) > 0;
        int height = 2 * PAD + lines.size() * LINE - 1 + (bar ? 5 : 0);
        int x = MARGIN, y = MARGIN;
        graphics.fill(x, y, x + width, y + height, BACK);
        // The edge has the colour of whatever it is doing: on the way, at work, or waiting for the player.
        graphics.fill(x, y, x + 2, y + height, !walker.active() ? WAITING : walker.heading() != null ? ROUTE : WORK);
        for (int i = 0; i < lines.size(); i++) {
            graphics.text(font, lines.get(i), x + PAD + 3, y + PAD + i * LINE, i == 0 || i == lines.size() - 1 && counted ? TEXT : FAINT, false);
        }
        if (bar) {
            int done = Integer.parseInt(count.group(1)), total = Integer.parseInt(count.group(2));
            int left = x + PAD + 3, right = x + width - PAD, top = y + height - PAD - 2;
            graphics.fill(left, top, right, top + 2, TRACK);
            graphics.fill(left, top, left + (int) Math.round((right - left) * Math.clamp(done / (double) total, 0, 1)), top + 2, GOAL);
        }
    }
}
