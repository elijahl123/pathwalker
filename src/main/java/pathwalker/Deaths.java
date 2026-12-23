package pathwalker;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import pathwalker.core.Cell;
import pathwalker.core.Pos;

/** Keeps the place where the player last died as a waypoint. */
final class Deaths {
    static final String NAME = "death";
    private static final int NEARBY = 5;

    private final Walker walker;
    private final Waypoints waypoints;
    private boolean dead;
    private String message;

    Deaths(Walker walker, Waypoints waypoints) {
        this.walker = walker;
        this.waypoints = waypoints;
    }

    void tick(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            dead = false;
            message = null;
            return;
        }
        if (!player.isAlive()) {
            if (!dead) {
                dead = true;
                save(client, player);
            }
            return;
        }
        dead = false;
        if (message != null) {
            // Only now, because the death screen covers the chat.
            String command = "/goto waypoint " + NAME;
            player.sendSystemMessage(Component.literal(message + " ").withStyle(ChatFormatting.YELLOW)
                    .append(Component.literal("[Get your items]").withStyle(style -> style
                            .withColor(ChatFormatting.GREEN).withUnderlined(true)
                            .withClickEvent(new ClickEvent.RunCommand(command))
                            .withHoverEvent(new HoverEvent.ShowText(Component.literal(command))))));
            message = null;
        }
    }

    private void save(Minecraft client, LocalPlayer player) {
        Pos at = Walker.feet(player);
        if (at.y() < client.level.getMinY()) {
            // Everything is lost in the void, so an earlier place may still be of more use.
            return;
        }
        Pos p = ground(walker.look(player), at, client.level.getMinY());
        waypoints.put(client, NAME, p);
        message = "You died at " + p.x() + " " + p.y() + " " + p.z() + ".";
    }

    /** Where the player can stand to pick up what fell from here. */
    private static Pos ground(WorldView view, Pos at, int lowest) {
        int y = at.y();
        while (y > lowest && isAir(view.now(at.x(), y, at.z())) && isAir(view.now(at.x(), y - 1, at.z()))) {
            y--;
        }
        Pos under = new Pos(at.x(), y, at.z()), best = null;
        double least = Double.POSITIVE_INFINITY;
        for (int dx = -NEARBY; dx <= NEARBY; dx++) {
            for (int dy = -NEARBY; dy <= NEARBY; dy++) {
                for (int dz = -NEARBY; dz <= NEARBY; dz++) {
                    Pos p = new Pos(under.x() + dx, under.y() + dy, under.z() + dz);
                    double distance = dx * dx + dy * dy + dz * dz;
                    if (distance < least && canStand(view, p)) {
                        best = p;
                        least = distance;
                    }
                }
            }
        }
        return best == null ? under : best;
    }

    private static boolean isAir(Cell c) {
        return c.passable() && !c.danger() && !c.water() && !c.climbable();
    }

    private static boolean canStand(WorldView view, Pos p) {
        Cell feet = view.now(p), head = view.now(p.x(), p.y() + 1, p.z()), floor = view.now(p.x(), p.y() - 1, p.z());
        return feet.passable() && !feet.danger() && head.passable() && !head.danger()
                && (feet.water() || feet.climbable() || floor.top() > 0 && !floor.danger());
    }
}
