package pathwalker;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import pathwalker.core.Goal;
import pathwalker.core.Pos;
import pathwalker.core.SupplyPlanner;

/**
 * Crafts one or more items with what is in the chests around a waypoint and in the shulker boxes that the player carries.
 * What isn't there either is gathered in the same way as without them, for all of the items in one go. Goes back and forth
 * when the materials don't all fit in the inventory.
 */
final class StockedCraftJob implements Job {
    /** Lets the server send what is in the area. */
    private static final int LOOK_TICKS = 10;
    private static final int NEAR = 5;
    /** How far to walk back to the chests with what is left over. */
    private static final int CLOSE_BY = 32;
    private static final int STORAGE_SLOTS = 36;

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final Recipes recipes;
    /** What to make, how many of each, and how many of each are finished. */
    private final List<Item> items;
    private final int[] amounts;
    private final int[] made;
    /** What to call all of it together, or null. */
    private final String label;
    /** The name of the waypoint. */
    private final String name;
    /** Null to use only the shulker boxes. */
    private final Waypoints.Waypoint waypoint;
    private final Depot depot;
    private SupplyJob part;
    /** What is being taken out of the chests, which must not be used up on the way. */
    private Map<Item, Integer> taking = Map.of();
    private final Set<Item> taken = new HashSet<>();
    private Map<Item, Integer> atStart;
    /** The same when the player last took over for a while. */
    private Map<Item, Integer> atPause = Map.of();
    private boolean puttingBack;
    /** What to make with what was taken last. */
    private List<SupplyPlanner.Want<Item>> batch = List.of();
    private int looking;
    private boolean travelled;
    private boolean looked;
    /** Whether something was made since the chests were looked into, which was only done until there was enough for that. */
    private boolean madeSince;
    private boolean checked;

    /** @param label what to call all of it, or null */
    StockedCraftJob(Walker walker, Config config, Waypoints waypoints, Recipes recipes, List<SupplyPlanner.Want<Item>> wants, String label,
                    String name, Waypoints.Waypoint waypoint) {
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.recipes = recipes;
        this.items = wants.stream().map(SupplyPlanner.Want::item).toList();
        this.amounts = wants.stream().mapToInt(SupplyPlanner.Want::amount).toArray();
        this.made = new int[amounts.length];
        this.label = label;
        this.name = name;
        this.waypoint = waypoint;
        this.depot = new Depot(walker, config);
    }

    /** Where it looks for materials, such as "in the chests around home". */
    private String place() {
        return waypoint == null ? "in your shulker boxes" : "in the chests around " + name;
    }

    /** What is still to be made. */
    private List<SupplyPlanner.Want<Item>> open() {
        List<SupplyPlanner.Want<Item>> open = new ArrayList<>();
        for (int i = 0; i < amounts.length; i++) {
            if (made[i] < amounts[i]) {
                open.add(new SupplyPlanner.Want<>(items.get(i), amounts[i] - made[i]));
            }
        }
        return open;
    }

    /**
     * Those of the things to make that can be made in one go. That is all of them, except for one that goes into another one and
     * is in the chests already, such as planks and chests: those planks are for the chests, and new ones are made afterwards.
     */
    static List<SupplyPlanner.Want<Item>> together(Recipes recipes, List<SupplyPlanner.Want<Item>> open, Map<Item, Integer> stock) {
        List<SupplyPlanner.Want<Item>> group = open.stream().filter(want -> !stock.containsKey(want.item())
                || open.stream().noneMatch(other -> other != want && recipes.goesInto(want.item(), other.item()))).toList();
        return group.isEmpty() ? open.subList(0, 1) : group;
    }

    @Override
    public boolean worksBehindScreen() {
        return part == null ? !depot.isBusy() : part.worksBehindScreen();
    }

    @Override
    public boolean isUsing(Screen screen) {
        return part == null ? depot.isUsing(screen) : part.isUsing(screen);
    }

    @Override
    public boolean interrupts(LocalPlayer player, boolean hurt) {
        return part != null && part.interrupts(player, hurt);
    }

    @Override
    public void planned(Pos end) {
        if (part != null) {
            part.planned(end);
        }
    }

    @Override
    public List<BlockPos> queue() {
        return part == null ? List.of() : part.queue();
    }

    @Override
    public int reserved(Item what) {
        return items.contains(what) ? Integer.MAX_VALUE : Math.max(taking.getOrDefault(what, 0), part == null ? 0 : part.reserved(what));
    }

    @Override
    public void failed(String reason) {
        if (part != null) {
            part.failed(reason);
        } else if (depot.isBusy()) {
            depot.failed();
        }
    }

    @Override
    public String title() {
        return "crafting " + SupplyJob.name(label, items);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        if (part == null ? !depot.pause() : !part.pause(client, player)) {
            return false;
        }
        atPause = CraftingJob.carried(player);
        return true;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        depot.resume();
        if (part != null) {
            part.resume(client, player);
        }
        if (atStart != null) {
            // What the player got or used in the meantime has nothing to do with this.
            Map<Item, Integer> now = CraftingJob.carried(player);
            now.forEach((what, count) -> atStart.merge(what, count - atPause.getOrDefault(what, 0), Integer::sum));
            atPause.forEach((what, count) -> atStart.computeIfPresent(what, (w, there) -> now.containsKey(w) ? there : Math.max(0, there - count)));
        }
    }

    @Override
    public void close() {
        if (part != null) {
            part.close();
        }
        depot.close();
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (part != null) {
            part.work(client, player);
            return;
        }
        if (depot.isBusy()) {
            walker.stay(client, player);
            if (!depot.work(client, player)) {
                walker.handOver(client, "Stopped because the " + depot.using() + " was closed.");
            }
            return;
        }
        walker.rest(client);
        if (atStart == null) {
            atStart = CraftingJob.carried(player);
        }
        List<SupplyPlanner.Want<Item>> open = open();
        if (open.isEmpty()) {
            if (!putBack(player)) {
                walker.done(client, "Crafted " + SupplyJob.list(items, amounts, made, true) + ".");
            }
            return;
        }
        if (!batch.isEmpty() && depot.isSurprised()) {
            Walker.say(client, "Something is missing in the chests. I'll look into all of them.");
            batch = List.of();
            looked = false;
        }
        if (!batch.isEmpty()) {
            craft(client, batch);
            return;
        }
        if (!looked) {
            SupplyJob.Stocked own = supply(open).withStock(player, Map.of());
            if (own.problem() == null && own.gather().isEmpty()) {
                craft(client, open);
            } else {
                look(client, player);
            }
            return;
        }
        fetch(client, player);
    }

    /** Returns what was taken out and not used, since whole stacks are taken. False when that is done. */
    private boolean putBack(LocalPlayer player) {
        if (puttingBack || waypoint == null || taken.isEmpty() && depot.borrowed(player) == 0 || !waypoint.protects(player.getBlockX(), player.getBlockZ())
                && Math.hypot(player.getX() - waypoint.x(), player.getZ() - waypoint.z()) > CLOSE_BY) {
            return false;
        }
        puttingBack = true;
        IntPredicate spare = slot -> {
            ItemStack stack = player.getInventory().getItem(slot);
            return depot.isBorrowed(stack) || CraftingJob.isPlain(stack) && taken.contains(stack.getItem()) && CraftingJob.carried(player).get(stack.getItem())
                    - stack.getCount() >= atStart.getOrDefault(stack.getItem(), 0)
                    // Not what was made of it because it was asked for.
                    + (items.contains(stack.getItem()) ? made[items.indexOf(stack.getItem())] : 0);
        };
        if (!depot.canPut(player, spare)) {
            return false;
        }
        depot.put(spare);
        return true;
    }

    private SupplyJob supply(List<SupplyPlanner.Want<Item>> wants) {
        return new SupplyJob(walker, config, waypoints, recipes, wants);
    }

    /** Goes to the waypoint and then sees what is in the chests, until there is enough. */
    private void look(Minecraft client, LocalPlayer player) {
        if (waypoint == null) {
            looked = true;
            return;
        }
        if (!isThere(player, waypoint)) {
            depot.addFound(PathwalkerClient.stock.chests(client, waypoint));
            if (depot.hasFound() && depot.unknown() == 0) {
                // No need to go there just to look.
                looked = true;
                return;
            }
            if (travelled) {
                stop(client, "I can't get to " + name + ".");
                return;
            }
            travelled = true;
            walker.travel(client, near(name, waypoint));
            return;
        }
        if (looking++ < LOOK_TICKS) {
            return;
        }
        looked = true;
        depot.addFound(Chests.find(client.level, player, waypoint));
        depot.look(() -> {
            List<SupplyPlanner.Want<Item>> group = together(recipes, open(), depot.contents());
            SupplyJob.Stocked way = supply(group).withStock(player, stock(group));
            return way.problem() == null && way.gather().isEmpty();
        });
    }

    /** Whether the player is close enough to a waypoint to see the chests around it. */
    static boolean isThere(LocalPlayer player, Waypoints.Waypoint waypoint) {
        return Math.abs(player.getY() - waypoint.y()) <= Chests.HEIGHT && (waypoint.protects(player.getBlockX(), player.getBlockZ())
                || Math.hypot(player.getX() - waypoint.x(), player.getZ() - waypoint.z()) <= NEAR);
    }

    static Target near(String name, Waypoints.Waypoint waypoint) {
        return new Target.Place(name, new Goal.Near(new Pos(waypoint.x(), waypoint.y(), waypoint.z()), NEAR));
    }

    /** What is in the chests. One that is finished already isn't taken for a new one. */
    private Map<Item, Integer> stock(List<SupplyPlanner.Want<Item>> group) {
        Map<Item, Integer> stock = depot.contents();
        group.forEach(want -> stock.remove(want.item()));
        return stock;
    }

    /** Takes the materials for as many as fit in the inventory. */
    private void fetch(Minecraft client, LocalPlayer player) {
        List<SupplyPlanner.Want<Item>> group = together(recipes, open(), depot.contents());
        Map<Item, Integer> stock = stock(group);
        SupplyJob.Stocked way = supply(group).withStock(player, stock);
        if (madeSince && depot.unknown() > 0 && (way.problem() != null || !way.gather().isEmpty())) {
            // The rest may be in the others.
            madeSince = false;
            looked = false;
            travelled = false;
            looking = 0;
            return;
        }
        if (!checked) {
            checked = true;
            if (depot.closed() > 0) {
                Walker.say(client, "I couldn't open " + depot.closed() + " of the chests.");
            }
            if (way.problem() == null && !way.gather().isEmpty()) {
                Walker.say(client, (waypoint == null ? "Your shulker boxes don't have everything." : "The chests around " + name + " don't have everything.") + " I'll get the rest: "
                        + SupplyJob.list(way.gather()) + ".");
            }
        }
        if (way.problem() != null) {
            stop(client, way.problem() + " It isn't " + place() + " either.");
            return;
        }
        if (player.getAbilities().instabuild && !way.gather().isEmpty()) {
            stop(client, "In creative mode I don't gather the rest.");
            return;
        }
        // Room for a shulker box, and to take something out of it.
        int room = Math.max(1, freeSlots(player) - (depot.hasBoxes(player) ? 3 : 1));
        while (slots(way.take()) > room && (group.size() > 1 || group.get(0).amount() > 1)) {
            group = group.size() > 1 ? group.subList(0, group.size() - 1)
                    : List.of(new SupplyPlanner.Want<>(group.get(0).item(), (group.get(0).amount() + 1) / 2));
            way = supply(group).withStock(player, stock);
        }
        batch = group;
        if (way.take().isEmpty()) {
            return;
        }
        Status.step(client, "Taking " + SupplyJob.list(way.take()) + (waypoint == null ? " out of a shulker box" : " out of the chests"));
        Map<Item, Integer> carried = CraftingJob.carried(player);
        taking = new LinkedHashMap<>(way.take());
        taking.replaceAll((i, more) -> more + carried.getOrDefault(i, 0));
        taken.addAll(taking.keySet());
        depot.take(taking);
    }

    private void craft(Minecraft client, List<SupplyPlanner.Want<Item>> wants) {
        SupplyJob[] job = new SupplyJob[1];
        job[0] = new SupplyJob(walker, config, waypoints, recipes, wants, reason -> {
            for (int i = 0; i < made.length; i++) {
                made[i] += job[0].made(items.get(i));
            }
            part.close();
            part = null;
            batch = List.of();
            madeSince = true;
            taking = Map.of();
            if (reason != null) {
                stop(client, reason);
            }
        });
        part = job[0];
    }

    private void stop(Minecraft client, String reason) {
        String finished = SupplyJob.list(items, amounts, made, true);
        walker.stop(client, (finished.isEmpty() ? "" : items.size() == 1 ? "Crafted " + made[0] + " of " + amounts[0] + " " + Recipes.name(items.get(0)) + ". "
                : "Crafted " + finished + ", but not " + SupplyJob.list(items, amounts, made, false) + ". ") + reason);
    }

    private static int freeSlots(LocalPlayer player) {
        int free = 0;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            free += player.getInventory().getItem(slot).isEmpty() ? 1 : 0;
        }
        return free;
    }

    private static int slots(Map<Item, Integer> items) {
        return items.entrySet().stream().mapToInt(e -> (e.getValue() - 1) / new ItemStack(e.getKey()).getMaxStackSize() + 1).sum();
    }
}
