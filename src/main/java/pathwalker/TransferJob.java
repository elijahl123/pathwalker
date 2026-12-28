package pathwalker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import pathwalker.ChestJob.Kind;
import pathwalker.Chests.Chest;

/**
 * Carries everything that is in the chests around one waypoint to those around another, in as many trips as it takes. The
 * chests themselves stay where they are. Over a long way, empty shulker boxes are filled to carry more at a time and
 * emptied again at the other end.
 */
final class TransferJob implements Job {
    private static final int STORAGE_SLOTS = 36;
    private static final int NONE = -1;
    /** Close enough to a waypoint to know what is around it. */
    private static final int NEAR = 32;
    /** Chests may take a moment to show after a long trip. */
    private static final int LOOK_TICKS = 10;
    /** From this many blocks on, a trip less is worth the time that it takes to fill and empty a shulker box. */
    private static final int FAR = 30;
    /** With fewer stacks than this at a time it isn't worth putting a box down. */
    private static final int WORTH_PACKING = 5;

    /** One of the two storage areas. */
    private static final class Side {
        private final String name;
        private final Waypoints.Waypoint area;
        private final List<Chest> chests = new ArrayList<>();
        /** Those that could not be reached or opened. */
        private final Set<Chest> closed = new HashSet<>();
        /** What was in the chests when they were closed. */
        private final Map<Chest, List<ItemStack>> known = new HashMap<>();
        /** Those that have been opened for this. The others are only known from memory. */
        private final Set<Chest> seen = new HashSet<>();
        private boolean surveyed;
        private boolean travelled;
        private int looking;
        private String problem;

        Side(String name, Waypoints.Waypoint area) {
            this.name = name;
            this.area = area;
        }

        List<Chest> usable() {
            return ChestJob.without(chests, closed);
        }

        List<Chest> unknown() {
            return ChestJob.without(usable(), known.keySet());
        }

        boolean isNear(LocalPlayer player) {
            return Math.hypot(player.getX() - area.x(), player.getZ() - area.z()) <= NEAR;
        }

        boolean contains(Chest chest) {
            return chest.halves().stream().anyMatch(p -> area.protects(p.getX(), p.getZ()) && Math.abs(p.getY() - area.y()) <= Chests.HEIGHT);
        }

        /** How many items are left in it, as far as they can be got at. */
        int left() {
            return usable().stream().filter(known::containsKey).flatMap(chest -> known.get(chest).stream()).mapToInt(ItemStack::getCount).sum();
        }

        void forget() {
            chests.clear();
            closed.clear();
            known.clear();
            seen.clear();
            surveyed = false;
            travelled = false;
            looking = 0;
            problem = null;
        }
    }

    private enum Phase {
        LOAD, UNLOAD,
        /** Takes back what there was no room for. */
        RETURN
    }

    private final Walker walker;
    private final Config config;
    private final Side from;
    private final Side to;
    private final Chests access;
    private final Pack pack;
    private final boolean far;
    private Phase phase = Phase.LOAD;
    private boolean prepared;
    /** The area that the player is on the way to, only to see what is there. */
    private Side heading;
    private Chest current;
    private int visits;

    /** How many of each kind the player is carrying from the chests, outside of shulker boxes. */
    private final Map<Kind, Integer> cargo = new HashMap<>();
    /** How many of each kind are the player's own. */
    private final Map<Kind, Integer> own = new HashMap<>();
    /** The sizes of the player's own stacks, to tell them from the cargo. */
    private final Map<Kind, List<Integer>> ownStacks = new HashMap<>();
    /** The shulker boxes that were filled for this, as they are now. */
    private final List<ItemStack> filled = new ArrayList<>();
    private ItemStack using = ItemStack.EMPTY;
    private int packed;
    private boolean noPacking;
    private boolean noUnpacking;
    private int moved;
    private int movedBefore = NONE;
    private Space space;

    TransferJob(Walker walker, Config config, String from, Waypoints.Waypoint source, String to, Waypoints.Waypoint destination) {
        this.walker = walker;
        this.config = config;
        this.from = new Side(from, source);
        this.to = new Side(to, destination);
        this.access = new Chests(walker);
        this.pack = new Pack(walker);
        this.far = Math.hypot(source.x() - destination.x(), source.z() - destination.z()) >= FAR;
    }

    @Override
    public String title() {
        return "moving the storage from " + from.name + " to " + to.name;
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        if (pack.isBusy()) {
            workBox(client, player);
            return;
        }
        if (!prepared) {
            prepare(client, player);
        }
        if (current == null) {
            choose(client, player);
            if (current == null) {
                return;
            }
        }
        Side side = side();
        switch (access.visit(client, player, current)) {
            case BUSY -> { }
            case OPEN -> {
                AbstractContainerMenu menu = access.menu(player);
                side.seen.add(current);
                if (!(phase == Phase.LOAD ? take(client, player, menu) : deliver(client, player, menu)) && current != null) {
                    side.known.put(current, ChestJob.contents(menu));
                    leave();
                }
            }
            case FAILED -> {
                side.closed.add(current);
                leave();
            }
            case CLOSED -> walker.handOver(client, "Stopped because the " + current.kind(client.level) + " was closed.");
        }
    }

    /** Where the chests are that are being used. */
    private Side side() {
        return phase == Phase.UNLOAD ? to : from;
    }

    private void leave() {
        access.close();
        current = null;
        space = null;
    }

    /** Begins with what is remembered about both areas. */
    private void prepare(Minecraft client, LocalPlayer player) {
        prepared = true;
        own.clear();
        ownStacks.clear();
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty()) {
                own.merge(new Kind(stack), stack.getCount(), Integer::sum);
                ownStacks.computeIfAbsent(new Kind(stack), kind -> new ArrayList<>()).add(stack.getCount());
            }
        }
        cargo.forEach((kind, count) -> {
            own.computeIfPresent(kind, (k, there) -> there > count ? there - count : null);
            // After a pause it can't be told any more which stack is whose.
            ownStacks.remove(kind);
        });
        recall(client, to);
        recall(client, from);
    }

    private void recall(Minecraft client, Side side) {
        side.chests.clear();
        side.chests.addAll(PathwalkerClient.stock.chests(client, side.area));
        if (side == from) {
            // Where the areas overlap, things are in the right place already.
            side.chests.removeIf(to::contains);
        }
        for (Chest chest : side.chests) {
            List<ItemStack> contents = PathwalkerClient.stock.contents(chest);
            if (contents != null) {
                side.known.putIfAbsent(chest, contents);
            }
        }
        space = null;
    }

    /** Goes to an area for the first time, to see which chests there are. True once that is known. */
    private boolean survey(Minecraft client, LocalPlayer player, Side side) {
        if (side.surveyed) {
            return true;
        }
        if (!side.isNear(player)) {
            if (side.travelled) {
                walker.stop(client, side.problem != null ? side.problem : "I can't get to " + side.name + ".");
                return false;
            }
            side.travelled = true;
            heading = side;
            walker.travel(client, side.area.target(side.name));
            return false;
        }
        heading = null;
        if (side.looking++ < LOOK_TICKS) {
            return false;
        }
        PathwalkerClient.stock.refresh(client, player, side.area);
        recall(client, side);
        side.surveyed = true;
        return true;
    }

    // Deciding

    /** Chooses {@link #current}, begins with a shulker box, or ends the job. */
    private void choose(Minecraft client, LocalPlayer player) {
        if (++visits > 100 + 6 * (slots(from) + slots(to))) {
            walker.stop(client, "Stopped: what is in the chests keeps changing. Moved " + count() + ".");
            return;
        }
        cargo.keySet().removeIf(kind -> cargoSlot(player, kind) == NONE);
        filled.removeIf(box -> Boxes.find(player, box) < 0);
        space = null;
        if (phase == Phase.LOAD) {
            load(client, player);
        } else {
            unload(client, player);
        }
    }

    private static int slots(Side side) {
        return side.chests.stream().mapToInt(Chest::size).sum();
    }

    private void load(Minecraft client, LocalPlayer player) {
        if (to.chests.isEmpty() && !to.surveyed && to.isNear(player)) {
            // Better to know before anything is carried there. From further away it takes no longer to find out with a load.
            survey(client, player, to);
            return;
        }
        if (to.chests.isEmpty() && to.surveyed) {
            walker.stop(client, none(to));
            return;
        }
        if (!survey(client, player, from)) {
            return;
        }
        if (from.chests.isEmpty()) {
            boolean shared = PathwalkerClient.stock.chests(client, from.area).stream().anyMatch(to::contains);
            walker.stop(client, shared ? "All of the chests around " + from.name + " are in the protected area of " + to.name + " as well." : none(from));
            return;
        }
        boolean packing = isPacking(player);
        boolean boxesFirst = packing && stacksLeft() > freeSlots(player);
        current = from.usable().stream().filter(chest -> from.known.containsKey(chest)
                        ? from.known.get(chest).stream().anyMatch(stack -> isTakeable(player, stack)) : freeSlot(player) != NONE)
                .min(Comparator.comparing((Chest chest) -> !(boxesFirst && from.known.getOrDefault(chest, List.of()).stream().anyMatch(TransferJob::isFree)))
                        .thenComparingDouble(chest -> chest.distanceTo(player))).orElse(null);
        if (current != null) {
            return;
        }
        boolean more = isMore();
        if (more && packing && fillBox(player)) {
            return;
        }
        if (!cargo.isEmpty() || !filled.isEmpty()) {
            phase = Phase.UNLOAD;
        } else if (more) {
            walker.stop(client, "I need at least one empty slot in your inventory to carry things." + (moved == 0 ? "" : " Moved " + count() + "."));
        } else {
            finish(client);
        }
    }

    private static String none(Side side) {
        return "There are no chests, barrels or shulker boxes in the protected area around " + side.name + ".";
    }

    private void unload(Minecraft client, LocalPlayer player) {
        Side side = side();
        if (!survey(client, player, side)) {
            return;
        }
        List<Kind> loose = loose(player);
        if (!loose.isEmpty()) {
            current = nearest(player, side.unknown());
            if (current == null) {
                current = nearest(player, side.usable().stream().filter(chest -> loose.stream().anyMatch(kind -> belongs(side, chest, kind.stack))).toList());
            }
            if (current == null) {
                current = nearest(player, side.usable().stream().filter(chest -> loose.stream().anyMatch(
                        kind -> hasRoom(chest, side.known.get(chest), kind.stack))).toList());
            }
            if (current != null) {
                return;
            }
            if (phase == Phase.RETURN) {
                full(client);
            } else {
                phase = Phase.RETURN;
            }
            return;
        }
        if (!filled.isEmpty()) {
            if (noUnpacking) {
                // They go in as they are.
                filled.forEach(box -> cargo.putIfAbsent(new Kind(box), 1));
                filled.clear();
            } else {
                emptyBox(player);
            }
            return;
        }
        if (phase == Phase.RETURN) {
            full(client);
        } else if (!isMore()) {
            finish(client);
        } else if (moved == movedBefore) {
            walker.stop(client, "Stopped: what is in the chests keeps changing. Moved " + count() + ".");
        } else {
            movedBefore = moved;
            phase = Phase.LOAD;
        }
    }

    /** What can go into the chests now. Boxes that still have to be emptied can't, and empty ones are kept for the next trip. */
    private List<Kind> loose(LocalPlayer player) {
        boolean again = phase == Phase.UNLOAD && isPacking(player) && isMore();
        return cargo.keySet().stream().filter(kind -> filled.stream().noneMatch(box -> ItemStack.isSameItemSameComponents(box, kind.stack))
                && !(again && isFree(kind.stack))).toList();
    }

    /** Ends it when nothing more can be moved. */
    private void finish(Minecraft client) {
        int left = from.left();
        if (left > 0) {
            // Perhaps there is more room than remembered.
            if (to.known.keySet().removeIf(chest -> !to.seen.contains(chest))) {
                phase = Phase.LOAD;
            } else {
                full(client);
            }
            return;
        }
        String note = closedNote();
        if (moved == 0 && from.closed.isEmpty()) {
            walker.done(client, "There is nothing in the chests around " + from.name + ", so there is nothing to move.");
        } else if (moved == 0 || !from.closed.isEmpty()) {
            walker.stop(client, "Moved " + count() + " from " + from.name + " to " + to.name + "." + note);
        } else {
            walker.done(client, "Moved " + count() + " from " + from.name + " to " + to.name + "." + note);
        }
    }

    private void full(Minecraft client) {
        int left = from.left();
        walker.stop(client, (to.chests.isEmpty() ? none(to) : to.usable().isEmpty() ? "I can't get to or open any of the chests around " + to.name + "."
                : "The chests around " + to.name + " are full.") + " Moved " + count() + ", and " + left + (left == 1 ? " is" : " are")
                + " still at " + from.name + "." + closedNote());
    }

    private String count() {
        return moved + (moved == 1 ? " item" : " items");
    }

    private String closedNote() {
        StringBuilder note = new StringBuilder();
        for (Side side : List.of(from, to)) {
            if (!side.closed.isEmpty() && !side.usable().isEmpty() || side == from && !side.closed.isEmpty()) {
                note.append(" I couldn't get to or open ").append(side.closed.size()).append(" of the chests around ").append(side.name).append(".");
            }
        }
        return note.toString();
    }

    private static Chest nearest(LocalPlayer player, Collection<Chest> among) {
        return among.stream().min(Comparator.comparingDouble(chest -> chest.distanceTo(player))).orElse(null);
    }

    /** Whether there is, or may be, anything left to fetch for which there is room at the other end. */
    private boolean isMore() {
        return !from.unknown().isEmpty() || from.usable().stream().flatMap(chest -> from.known.get(chest).stream()).anyMatch(stack -> !stack.isEmpty() && fits(stack));
    }

    private long stacksLeft() {
        return from.usable().stream().filter(from.known::containsKey).flatMap(chest -> from.known.get(chest).stream()).filter(stack -> !stack.isEmpty()).count();
    }

    // Room at the other end

    /** How much room there is, less what is on its way. */
    private static final class Space {
        private int free;
        /** Those of the free slots that also take a shulker box. */
        private int forBoxes;
        private final Map<Kind, Integer> partial = new HashMap<>();
        private final Map<Kind, Integer> coming = new HashMap<>();

        private int needs(Kind kind, int count) {
            return Math.ceilDiv(Math.max(0, count - partial.getOrDefault(kind, 0)), kind.most());
        }

        void add(Kind kind, int count) {
            int before = needs(kind, coming.getOrDefault(kind, 0)), slots = needs(kind, coming.merge(kind, count, Integer::sum)) - before;
            free -= slots;
            forBoxes = Math.min(free, kind.stack.getItem().canFitInsideContainerItems() ? forBoxes : forBoxes - slots);
        }

        boolean fits(ItemStack stack) {
            Kind kind = new Kind(stack);
            int there = coming.getOrDefault(kind, 0), slots = needs(kind, there + stack.getCount()) - needs(kind, there);
            return slots <= (stack.getItem().canFitInsideContainerItems() ? free : forBoxes);
        }
    }

    /** Whether there will be room for this as well. Until all of the chests are known, that is taken for granted. */
    private boolean fits(ItemStack stack) {
        if (!to.unknown().isEmpty() || to.usable().isEmpty()) {
            return to.unknown().size() > 0 || !to.surveyed;
        }
        if (space == null) {
            Minecraft client = Minecraft.getInstance();
            space = new Space();
            for (Chest chest : to.usable()) {
                boolean box = chest.isBox(client.level);
                for (ItemStack there : to.known.get(chest)) {
                    if (there.isEmpty()) {
                        space.free++;
                        space.forBoxes += box ? 0 : 1;
                    } else if (there.getCount() < there.getMaxStackSize()) {
                        space.partial.merge(new Kind(there), there.getMaxStackSize() - there.getCount(), Integer::sum);
                    }
                }
            }
            cargo.forEach(space::add);
            filled.stream().flatMap(box -> Boxes.contents(box).stream()).filter(inside -> !inside.isEmpty())
                    .forEach(inside -> space.add(new Kind(inside), inside.getCount()));
        }
        return space.fits(stack);
    }

    // Taking and putting

    private boolean isTakeable(LocalPlayer player, ItemStack stack) {
        return !stack.isEmpty() && (freeSlot(player) != NONE || slotToAddTo(player, stack) != NONE) && fits(stack);
    }

    /** Takes one stack out of the open chest. False when there is nothing more to take, or no room for it. */
    private boolean take(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        List<ItemStack> contents = ChestJob.contents(menu);
        boolean packing = isPacking(player);
        int slot = IntStream.range(0, contents.size()).boxed().filter(i -> isTakeable(player, contents.get(i)))
                .min(Comparator.comparing((Integer i) -> !(packing && isFree(contents.get(i)))).thenComparing(i -> i)).orElse(NONE);
        if (slot == NONE) {
            return false;
        }
        ItemStack stack = contents.get(slot);
        int onto = slotToAddTo(player, stack), empty = freeSlot(player);
        // Not with a shift-click, which would mix it with what the player already has.
        ChestJob.pickUp(client, player, menu, slot);
        if (onto != NONE) {
            ChestJob.pickUp(client, player, menu, ChestJob.slotOf(player, menu, onto).index);
        }
        if (!menu.getCarried().isEmpty()) {
            ChestJob.pickUp(client, player, menu, empty != NONE ? ChestJob.slotOf(player, menu, empty).index : slot);
        }
        int taken = stack.getCount() - menu.getSlot(slot).getItem().getCount();
        if (taken <= 0) {
            // It doesn't give this, whatever it looks like.
            from.closed.add(current);
            leave();
            return false;
        }
        note(stack, taken);
        Status.progress(client, "Taking things out of the chests at " + from.name + ", moved " + count() + " so far");
        return true;
    }

    /** Puts one stack into the open chest. False when nothing more belongs there. */
    private boolean deliver(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        Side side = side();
        List<ItemStack> contents = ChestJob.contents(menu);
        boolean seenAll = side.unknown().stream().allMatch(current::equals);
        for (Kind kind : loose(player)) {
            int slot = cargoSlot(player, kind);
            if (slot == NONE || !hasRoom(current, contents, kind.stack) || !(holds(contents, kind.stack) || seenAll
                    && side.usable().stream().noneMatch(chest -> !chest.equals(current) && belongs(side, chest, kind.stack)))) {
                continue;
            }
            int put = send(client, player, menu, kind, slot);
            if (put <= 0) {
                side.closed.add(current);
                leave();
                return false;
            }
            Status.progress(client, phase == Phase.RETURN ? "Putting back what didn't fit" : "Moved " + count() + " to " + to.name);
            return true;
        }
        return false;
    }

    /** Moves a stack of the cargo into the open chest and returns how much of it went in. */
    private int send(Minecraft client, LocalPlayer player, AbstractContainerMenu menu, Kind kind, int slot) {
        int before = player.getInventory().getItem(slot).getCount();
        ChestJob.sendOver(client, player, menu, ChestJob.slotOf(player, menu, slot).index);
        int put = before - player.getInventory().getItem(slot).getCount();
        if (put > 0) {
            if (phase == Phase.UNLOAD) {
                moved += Math.min(put, cargo.getOrDefault(kind, 0));
            }
            forget(kind, put);
        }
        return put;
    }

    private void note(ItemStack stack, int count) {
        cargo.merge(new Kind(stack), count, Integer::sum);
        space = null;
    }

    private void forget(Kind kind, int count) {
        cargo.computeIfPresent(kind, (k, there) -> there > count ? there - count : null);
        space = null;
    }

    private static boolean hasRoom(Chest chest, List<ItemStack> contents, ItemStack stack) {
        return ChestJob.takes(chest, stack) && ChestJob.hasRoomFor(contents, stack);
    }

    private static boolean holds(List<ItemStack> contents, ItemStack stack) {
        return contents.stream().anyMatch(there -> there.is(stack.getItem()));
    }

    /** Whether there are such items in a chest already, and room for more. */
    private static boolean belongs(Side side, Chest chest, ItemStack stack) {
        List<ItemStack> contents = side.known.get(chest);
        return contents != null && holds(contents, stack) && hasRoom(chest, contents, stack);
    }

    // Shulker boxes

    private boolean isPacking(LocalPlayer player) {
        return far && !noPacking && !noUnpacking && Boxes.areUsed(player, config);
    }

    /** Whether it is a box that anything may go into. One with a name has a purpose of its own. */
    private static boolean isFree(ItemStack stack) {
        return Boxes.isBox(stack) && !Boxes.isNamed(stack) && Boxes.isEmpty(stack);
    }

    /** Begins to put what was taken into a box that the player carries. False when there is none, or too little to put in. */
    private boolean fillBox(LocalPlayer player) {
        int stacks = cargo.entrySet().stream().filter(e -> e.getKey().stack.getItem().canFitInsideContainerItems())
                .mapToInt(e -> Math.ceilDiv(e.getValue(), e.getKey().most())).sum();
        if (stacks < WORTH_PACKING) {
            return false;
        }
        // One that is half full first.
        int slot = Boxes.slots(player).stream().filter(s -> {
            ItemStack box = player.getInventory().getItem(s);
            return room(box) >= WORTH_PACKING && (isFree(box) || filled.stream().anyMatch(f -> ItemStack.isSameItemSameComponents(f, box)));
        }).min(Comparator.comparingInt(s -> room(player.getInventory().getItem(s)))).orElse(NONE);
        if (slot == NONE) {
            return false;
        }
        begin(player, slot, this::fill);
        return true;
    }

    private static int room(ItemStack box) {
        return (int) Boxes.contents(box).stream().filter(ItemStack::isEmpty).count();
    }

    private void emptyBox(LocalPlayer player) {
        begin(player, Boxes.find(player, filled.get(0)), this::empty);
    }

    private void begin(LocalPlayer player, int slot, Pack.Work work) {
        access.close();
        using = player.getInventory().getItem(slot).copy();
        packed = 0;
        pack.begin(player, slot, work);
    }

    private boolean fill(LocalPlayer player, AbstractContainerMenu menu) {
        List<ItemStack> contents = ChestJob.contents(menu);
        for (Kind kind : cargo.keySet()) {
            int slot = cargoSlot(player, kind);
            if (slot == NONE || !kind.stack.getItem().canFitInsideContainerItems() || !ChestJob.hasRoomFor(contents, kind.stack)) {
                continue;
            }
            int before = player.getInventory().getItem(slot).getCount();
            ChestJob.sendOver(Minecraft.getInstance(), player, menu, ChestJob.slotOf(player, menu, slot).index);
            int put = before - player.getInventory().getItem(slot).getCount();
            if (put <= 0) {
                return false;
            }
            forget(kind, put);
            packed++;
            return true;
        }
        return false;
    }

    /** Moves one stack from the box to an empty slot. */
    private boolean empty(LocalPlayer player, AbstractContainerMenu menu) {
        int from = IntStream.range(0, ChestJob.size(menu)).filter(i -> menu.getSlot(i).hasItem()).findFirst().orElse(NONE);
        for (int i = 0; i < STORAGE_SLOTS && from != NONE; i++) {
            int slot = (i + Inventory.getSelectionSize()) % STORAGE_SLOTS;
            // The box needs its place back.
            if (slot == pack.home() || !player.getInventory().getItem(slot).isEmpty()) {
                continue;
            }
            ItemStack stack = menu.getSlot(from).getItem().copy();
            ChestJob.pickUp(Minecraft.getInstance(), player, menu, from);
            ChestJob.pickUp(Minecraft.getInstance(), player, menu, ChestJob.slotOf(player, menu, slot).index);
            note(stack, stack.getCount());
            packed++;
            return true;
        }
        return false;
    }

    private void workBox(Minecraft client, LocalPlayer player) {
        Pack.Result result = pack.work(client, player);
        if (result == Pack.Result.BUSY) {
            return;
        }
        ItemStack back = pack.back();
        if (!back.isEmpty()) {
            // It is another stack now that there is something else in it.
            Pack.remove(filled, using);
            if (!Boxes.isEmpty(back)) {
                filled.add(back);
            }
            Kind before = new Kind(using);
            if (cargo.containsKey(before)) {
                forget(before, 1);
                note(back, 1);
            }
        }
        space = null;
        if (pack.wasHurried()) {
            return;
        }
        if (result == Pack.Result.CLOSED) {
            walker.handOver(client, "Stopped because the shulker box was closed.");
        } else if (result == Pack.Result.FAILED || packed == 0) {
            if (phase == Phase.LOAD) {
                noPacking = true;
            } else {
                noUnpacking = true;
                Walker.say(client, "There is no place here to put down a shulker box and empty it, so it goes into the chests as it is.", ChatFormatting.YELLOW);
            }
        }
    }

    // Inventory

    /** A stack in the inventory that came from the chests, or {@link #NONE}. */
    private int cargoSlot(LocalPlayer player, Kind kind) {
        int most = cargo.getOrDefault(kind, 0), best = NONE, grown = NONE;
        if (most == 0) {
            return NONE;
        }
        int spare = carried(player, kind.stack) - own.getOrDefault(kind, 0);
        List<Integer> theirs = new ArrayList<>(ownStacks.getOrDefault(kind, List.of()));
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, kind.stack) || theirs.remove((Integer) stack.getCount())) {
                continue;
            }
            if (stack.getCount() <= most) {
                best = best == NONE || stack.getCount() > player.getInventory().getItem(best).getCount() ? slot : best;
            } else if (stack.getCount() <= spare) {
                // Something of the kind was picked up on the way.
                grown = slot;
            }
        }
        return best != NONE ? best : grown;
    }

    private static int carried(LocalPlayer player, ItemStack like) {
        return IntStream.range(0, STORAGE_SLOTS).mapToObj(player.getInventory()::getItem)
                .filter(stack -> ItemStack.isSameItemSameComponents(stack, like)).mapToInt(ItemStack::getCount).sum();
    }

    /** A stack of the cargo that this can be added to, or {@link #NONE}. */
    private int slotToAddTo(LocalPlayer player, ItemStack stack) {
        if (!stack.isStackable() || cargo.isEmpty()) {
            return NONE;
        }
        int most = cargo.getOrDefault(new Kind(stack), 0);
        if (most == 0 || carried(player, stack) != most) {
            // The player has some as well, and those are not to be mixed up.
            return NONE;
        }
        return IntStream.range(0, STORAGE_SLOTS).filter(slot -> ChestJob.fits(player.getInventory().getItem(slot), stack)).findFirst().orElse(NONE);
    }

    /** An empty slot, by preference not in the hotbar, or {@link #NONE}. */
    private static int freeSlot(LocalPlayer player) {
        return IntStream.range(0, STORAGE_SLOTS).map(i -> (i + Inventory.getSelectionSize()) % STORAGE_SLOTS)
                .filter(slot -> player.getInventory().getItem(slot).isEmpty()).findFirst().orElse(NONE);
    }

    private static int freeSlots(LocalPlayer player) {
        return (int) IntStream.range(0, STORAGE_SLOTS).filter(slot -> player.getInventory().getItem(slot).isEmpty()).count();
    }

    /** How many items the player has that are on their way, also in shulker boxes. */
    private int carrying(LocalPlayer player) {
        int loose = cargo.entrySet().stream().mapToInt(e -> Math.min(e.getValue(), carried(player, e.getKey().stack))).sum();
        return loose + filled.stream().filter(box -> Boxes.find(player, box) >= 0).flatMap(box -> Boxes.contents(box).stream()).mapToInt(ItemStack::getCount).sum();
    }

    // As a job

    @Override
    public int reserved(Item item) {
        return cargo.entrySet().stream().filter(e -> e.getKey().stack.is(item)).mapToInt(Map.Entry::getValue).sum();
    }

    @Override
    public int cargo(ItemStack stack) {
        return cargo.isEmpty() ? 0 : cargo.getOrDefault(new Kind(stack), 0);
    }

    @Override
    public boolean interrupts(LocalPlayer player, boolean hurt) {
        // The waypoint itself may be hard to get to, and doesn't matter.
        return heading != null && heading.isNear(player);
    }

    @Override
    public void failed(String reason) {
        if (pack.isBusy()) {
            pack.failed();
        } else if (heading != null) {
            heading.problem = reason;
        } else {
            access.failed();
        }
    }

    @Override
    public boolean worksBehindScreen() {
        return false;
    }

    @Override
    public boolean isUsing(Screen screen) {
        return access.isUsing(screen) || pack.isUsing(screen);
    }

    @Override
    public boolean needsPlace() {
        return false;
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        if (pack.isBusy() ? !pack.pause() : !access.pause()) {
            return false;
        }
        int left = carrying(player);
        if (left > 0) {
            Walker.say(client, "You are carrying " + left + (left == 1 ? " item" : " items") + " from " + from.name + " until I go on.");
        }
        return true;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        // The chests and what is in them may not be the same any more, and the player may have put some of the cargo somewhere else.
        pack.close();
        access.close();
        from.forget();
        to.forget();
        heading = null;
        current = null;
        prepared = false;
        visits = 0;
        movedBefore = NONE;
        cargo.replaceAll((kind, most) -> Math.min(most, carried(player, kind.stack)));
        cargo.values().removeIf(count -> count == 0);
        filled.removeIf(box -> Boxes.find(player, box) < 0);
        if (cargo.isEmpty() && filled.isEmpty()) {
            phase = Phase.LOAD;
        }
    }

    @Override
    public void close() {
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        AbstractContainerMenu menu = player == null ? null : access.menu(player);
        if (menu != null) {
            for (Kind kind : List.copyOf(cargo.keySet())) {
                if (filled.stream().anyMatch(box -> ItemStack.isSameItemSameComponents(box, kind.stack)) || !ChestJob.takes(current, kind.stack)) {
                    continue;
                }
                for (int slot = cargoSlot(player, kind); slot != NONE && send(client, player, menu, kind, slot) > 0; slot = cargoSlot(player, kind)) { }
            }
        }
        pack.close();
        access.close();
        int left = player == null ? 0 : carrying(player);
        if (left > 0) {
            Walker.say(client, "You are still carrying " + left + (left == 1 ? " item" : " items") + " from " + from.name + ". /putaway " + to.name
                    + " puts away everything but your hotbar.", ChatFormatting.YELLOW);
        }
    }
}
