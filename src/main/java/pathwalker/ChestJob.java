package pathwalker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import pathwalker.Chests.Chest;

/** Something to do with all the chests in the protected area of a waypoint. */
abstract class ChestJob implements Job {
    /** Close enough to the waypoint to know what is around it. */
    private static final int NEAR = 32;
    /** Chests may take a moment to show after a long trip. */
    private static final int LOOK_TICKS = 10;

    /** Items that go on the same stack. */
    static final class Kind {
        final ItemStack stack;
        /** Next to what it belongs: the same item, or for a shulker box that isn't empty what there is most of in it. */
        final Item place;

        Kind(ItemStack stack) {
            this.stack = stack.copy();
            this.place = Boxes.isBox(stack) ? Boxes.mostly(stack) : stack.getItem();
        }

        int most() {
            return stack.getMaxStackSize();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Kind kind && ItemStack.isSameItemSameComponents(stack, kind.stack);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(stack);
        }
    }

    protected final Walker walker;
    protected final String name;
    protected final List<Chest> chests = new ArrayList<>();
    /** Those that could not be reached or opened. */
    protected final Set<Chest> closed = new HashSet<>();
    protected Chest current;
    /** What was in the chests when they were closed. */
    protected final Map<Chest, List<ItemStack>> known = new HashMap<>();
    /** Those of them that nobody has looked into for this. */
    protected final Set<Chest> remembered = new HashSet<>();
    private final Waypoints.Waypoint area;
    private final Chests access;
    private boolean onTheWay;
    private boolean arrived;
    private int looking;
    private String problem;

    ChestJob(Walker walker, String name, Waypoints.Waypoint area) {
        this.walker = walker;
        this.name = name;
        this.area = area;
        this.access = new Chests(walker);
    }

    /** Closes the chest that is open, to do something other than going to the next one. */
    void leave() {
        access.close();
    }

    /** Chooses {@link #current}, or ends the job. Called while no chest is being used. */
    abstract void choose(Minecraft client, LocalPlayer player);

    /** Does one thing in the open chest, and sets {@link #current} to null when there is nothing left to do in it. */
    abstract void tend(Minecraft client, LocalPlayer player, AbstractContainerMenu menu);

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        if (!arrived) {
            arrive(client, player);
            return;
        }
        if (current == null) {
            choose(client, player);
            if (current == null) {
                return;
            }
        }
        switch (access.visit(client, player, current)) {
            case BUSY -> { }
            case OPEN -> tend(client, player, access.menu(player));
            case FAILED -> {
                closed.add(current);
                current = null;
            }
            case CLOSED -> walker.handOver(client, "Stopped because the " + word(client) + " was closed.");
        }
    }

    private void arrive(Minecraft client, LocalPlayer player) {
        if (!onTheWay && !isNear(player)) {
            onTheWay = true;
            walker.travel(client, area.target(name));
            return;
        }
        if (looking++ < LOOK_TICKS) {
            return;
        }
        chests.addAll(Chests.find(client.level, player, area));
        if (chests.isEmpty()) {
            walker.stop(client, problem != null ? problem : "There are no chests, barrels or shulker boxes in the protected area around " + name + ".");
            return;
        }
        for (Chest chest : chests) {
            List<ItemStack> contents = PathwalkerClient.stock.contents(chest);
            if (contents != null && isUsable(contents)) {
                known.put(chest, contents);
                remembered.add(chest);
            }
        }
        arrived = true;
    }

    /** Whether it is enough to remember what is in a chest, instead of looking into it first. */
    boolean isUsable(List<ItemStack> contents) {
        return true;
    }

    private boolean isNear(LocalPlayer player) {
        return Math.hypot(player.getX() - area.x(), player.getZ() - area.z()) <= NEAR;
    }

    @Override
    public boolean interrupts(LocalPlayer player, boolean hurt) {
        // The waypoint itself may be hard to get to, and doesn't matter.
        return !arrived && isNear(player);
    }

    @Override
    public void failed(String reason) {
        if (arrived) {
            access.failed();
        } else {
            problem = reason;
        }
    }

    @Override
    public boolean worksBehindScreen() {
        return false;
    }

    @Override
    public boolean isUsing(Screen screen) {
        return access.isUsing(screen);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return access.pause();
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        // The chests and what is in them may not be the same any more, so this begins again from the start.
        chests.clear();
        closed.clear();
        known.clear();
        remembered.clear();
        current = null;
        onTheWay = false;
        arrived = false;
        problem = null;
        looking = 0;
    }

    @Override
    public boolean needsPlace() {
        return false;
    }

    @Override
    public void close() {
        access.close();
    }

    /** The menu of the chest that is open, or null. */
    protected AbstractContainerMenu menu(LocalPlayer player) {
        return access.menu(player);
    }

    private String word(Minecraft client) {
        return current == null || client.level == null ? "chest" : current.kind(client.level);
    }

    /** Whether something may go into a chest at all. A shulker box doesn't take another. */
    protected static boolean takes(Chest chest, ItemStack stack) {
        return stack.getItem().canFitInsideContainerItems() || !chest.isBox(Minecraft.getInstance().level);
    }

    protected Chest nearest(LocalPlayer player, Collection<Chest> among) {
        return among.stream().min(Comparator.comparingDouble(chest -> chest.distanceTo(player))).orElse(null);
    }

    /** Adds a word about the chests that were left out. */
    protected String closedNote() {
        return closed.isEmpty() ? "" : closed.size() == 1 ? " I couldn't get to or open 1 of the chests."
                : " I couldn't get to or open " + closed.size() + " of the chests.";
    }

    // Slots

    static int size(AbstractContainerMenu menu) {
        return menu instanceof ChestMenu chest ? chest.getRowCount() * 9 : Boxes.SLOTS;
    }

    static List<ItemStack> contents(AbstractContainerMenu menu) {
        return menu.slots.subList(0, size(menu)).stream().map(slot -> slot.getItem().copy()).toList();
    }

    /** The slot of the menu that shows this place in the player's inventory. */
    static Slot slotOf(LocalPlayer player, AbstractContainerMenu menu, int inventorySlot) {
        return menu.slots.stream().filter(slot -> slot.container == player.getInventory()
                && slot.getContainerSlot() == inventorySlot).findFirst().orElseThrow();
    }

    static void pickUp(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, int slot) {
        CraftingJob.click(client, player, menu, slot, 0, ContainerInput.PICKUP);
    }

    static void sendOver(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, int slot) {
        CraftingJob.click(client, player, menu, slot, 0, ContainerInput.QUICK_MOVE);
    }

    static boolean hasRoomFor(List<ItemStack> contents, ItemStack stack) {
        return contents.stream().anyMatch(there -> there.isEmpty() || fits(there, stack));
    }

    /** Whether at least one more can be added to a stack that is not full. */
    static boolean fits(ItemStack there, ItemStack stack) {
        return there.getCount() < there.getMaxStackSize() && ItemStack.isSameItemSameComponents(there, stack);
    }

    static <T> List<T> without(Collection<T> all, Collection<?> some) {
        return all.stream().filter(Objects::nonNull).filter(one -> !some.contains(one)).toList();
    }
}
