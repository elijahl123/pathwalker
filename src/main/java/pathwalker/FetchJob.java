package pathwalker;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;

/** Looks into all chests around a waypoint, and may take something out of them. */
final class FetchJob implements Job {
    /** Lets the server send what is in the area. */
    private static final int LOOK_TICKS = 10;
    private static final int NAMED = 12;

    private final Walker walker;
    private final String name;
    private final Waypoints.Waypoint waypoint;
    private final Depot depot;
    private final Item item;
    private final int count;
    private boolean known;
    /** How many the player had at the beginning. */
    private int before = -1;
    private boolean taking;
    private int looking;
    private boolean travelled;

    /**
     * @param item  what to take, or null to only look
     * @param count how many more of it to take, or as many as there are
     */
    FetchJob(Walker walker, String name, Waypoints.Waypoint waypoint, Item item, int count) {
        this.walker = walker;
        this.name = name;
        this.waypoint = waypoint;
        this.depot = new Depot(walker, null);
        this.item = item;
        this.count = count;
    }

    @Override
    public boolean worksBehindScreen() {
        return !depot.isBusy();
    }

    @Override
    public boolean isUsing(Screen screen) {
        return depot.isUsing(screen);
    }

    @Override
    public void failed(String reason) {
        if (depot.isBusy()) {
            depot.failed();
        }
    }

    @Override
    public String title() {
        return "looking into the chests at " + name;
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return depot.pause();
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        depot.resume();
    }

    @Override
    public void close() {
        depot.close();
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (depot.isBusy()) {
            walker.stay(client, player);
            if (!depot.work(client, player)) {
                walker.handOver(client, "Stopped because the " + depot.using() + " was closed.");
            } else if (!depot.isBusy()) {
                known = !depot.isSurprised();
                taking &= known;
            }
            return;
        }
        walker.rest(client);
        if (!known) {
            look(client, player);
        } else if (item == null) {
            walker.done(client, depot.contents().isEmpty() ? "The chests around " + name + " are empty." : "In the chests around " + name + ": "
                    + most(depot.contents()) + ".");
        } else {
            take(client, player);
        }
    }

    private void look(Minecraft client, LocalPlayer player) {
        if (!StockedCraftJob.isThere(player, waypoint)) {
            depot.addFound(PathwalkerClient.stock.chests(client, waypoint));
            if (depot.hasFound() && depot.unknown() == 0) {
                // No need to go there just to look.
                known = true;
                return;
            }
            if (travelled) {
                walker.stop(client, "I can't get to " + name + ".");
                return;
            }
            travelled = true;
            walker.travel(client, StockedCraftJob.near(name, waypoint));
            return;
        }
        if (looking++ < LOOK_TICKS) {
            return;
        }
        List<Chests.Chest> chests = Chests.find(client.level, player, waypoint);
        if (chests.isEmpty()) {
            walker.stop(client, "There are no chests, barrels or shulker boxes in the protected area around " + name + ".");
            return;
        }
        depot.addFound(chests);
        depot.look(() -> false);
    }

    private void take(Minecraft client, LocalPlayer player) {
        int carried = CraftingJob.carried(player).getOrDefault(item, 0);
        before = before < 0 ? carried : before;
        if (!taking && carried < before + count && depot.count(item) > 0) {
            taking = true;
            depot.take(Map.of(item, before + count));
            return;
        }
        int taken = carried - before;
        String result = "Took " + taken + " " + Recipes.name(item) + " out of the chests around " + name + ".";
        if (taken == 0 && depot.count(item) == 0) {
            walker.done(client, "There is no " + Recipes.name(item) + " in the chests around " + name + ".");
        } else if (taken < count && depot.count(item) > 0) {
            walker.stop(client, result + " There was no room for more in your inventory.");
        } else {
            walker.done(client, result + (taken < count ? " There is no more." : ""));
        }
    }

    /** What there is most of. */
    static String most(Map<Item, Integer> items) {
        Map<Item, Integer> most = new LinkedHashMap<>();
        items.entrySet().stream().sorted(Map.Entry.comparingByValue(Comparator.reverseOrder())).limit(NAMED)
                .forEach(e -> most.put(e.getKey(), e.getValue()));
        return SupplyJob.list(most) + (items.size() > NAMED ? " and " + (items.size() - NAMED) + " other things" : "");
    }
}
