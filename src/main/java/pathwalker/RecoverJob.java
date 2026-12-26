package pathwalker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;

/** Goes to where the player died and picks up what is lying there. */
final class RecoverJob implements Job {
    /** Items may take a moment to show after a long trip. */
    private static final int LOOK_TICKS = 20;
    /** How far items fly apart when the player dies, with some to spare for a death in the air. */
    private static final int SCATTER = 12;

    private final Walker walker;
    private final Waypoints.Waypoint place;
    private final Pickup pickup;
    private boolean onTheWay;
    private boolean arrived;
    private int waiting;
    private int before;
    private String problem;

    RecoverJob(Walker walker, Waypoints.Waypoint place) {
        this.walker = walker;
        this.place = place;
        this.pickup = new Pickup(walker, SCATTER, 0, item -> true);
        pickup.add(new BlockPos(place.x(), place.y(), place.z()));
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        if (problem != null) {
            walker.stop(client, problem);
            return;
        }
        if (!onTheWay) {
            onTheWay = true;
            before = count(player);
            walker.travel(client, place.target("where you died"));
            return;
        }
        if (!arrived) {
            arrived = true;
            waiting = LOOK_TICKS;
        }
        if (pickup.travel(client, player)) {
            waiting = Pickup.DROP_TICKS;
            return;
        }
        if (waiting-- > 0) {
            return;
        }
        int found = count(player) - before;
        String rest = pickup.isFull(player) ? " Your inventory is full, so some are still lying there." : "";
        walker.done(client, "Arrived where you died. " + (found > 0 ? "Picked up " + found + (found == 1 ? " item." : " items.")
                : rest.isEmpty() ? "There are no items here any more." : "") + rest);
    }

    private static int count(LocalPlayer player) {
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            count += player.getInventory().getItem(slot).getCount();
        }
        return count;
    }

    @Override
    public void failed(String reason) {
        if (arrived) {
            pickup.failed();
        } else {
            problem = reason;
        }
    }

    @Override
    public String title() {
        return "getting your things back";
    }

    @Override
    public boolean needsPlace() {
        return false;
    }

    @Override
    public void close() { }
}
