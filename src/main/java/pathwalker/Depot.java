package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.Level;
import pathwalker.Chests.Chest;

/**
 * The chests at a building site: its own, for materials that don't fit in the inventory, and those that the player has
 * around the waypoint. Materials are taken from both, and what is left over can go back to where it came from. Everything
 * else is only put into its own and into those of a storage area that the player named.
 *
 * <p>Shulker boxes count as well: what is in those that the player carries is taken out of them on the spot, those that
 * lie in a chest are taken along whole, and empty ones make it possible to carry more at a time.
 */
final class Depot {
    static final int SLOTS = 27;
    private static final int STORAGE_SLOTS = 36;

    /** From this many blocks on, a box that the player carries is sooner at hand than a chest. */
    private static final int BOX_WORTH = 24;
    /** Every stack more in a box saves room in the inventory, but taking the box along and unpacking it takes time as well. */
    private static final int WORTH_TAKING = 3;
    /** Slots to keep free for carrying things from the chests to a box. */
    private static final int WORKING_SLOTS = 10;
    /** A box with less room than this isn't worth filling up. */
    private static final int WORTH_FILLING = 5;
    /** In case that a chest never gives what it seems to have. */
    private static final int MAX_STEPS = 200;
    private static final int MAX_BOX_FAILURES = 2;

    private enum Order {
        NONE, LOOK, PUT, TAKE,
        /** Puts things into the boxes that the player carries. */
        STOW,
        /** Takes along in boxes what doesn't fit in the inventory. */
        HAUL
    }

    private final Chests access;
    /** All chests with what was in them when they were closed, or null where that isn't known yet. */
    private final Map<Chest, List<ItemStack>> chests = new LinkedHashMap<>();
    private final Set<Chest> own = new LinkedHashSet<>();
    /** Those of the player that materials may be put into. */
    private final Set<Chest> storage = new HashSet<>();
    /** What was taken out of each of them. */
    private final Map<Chest, Set<Item>> taken = new HashMap<>();
    /** Those that this order is done with. */
    private final Set<Chest> visited = new HashSet<>();
    private Order order = Order.NONE;
    private IntPredicate movable;
    private Map<Item, Integer> wanted = Map.of();
    private BooleanSupplier enough;
    private Chest current;
    private int closed;
    /** Those that it only knows from memory. */
    private final Set<Chest> remembered = new HashSet<>();
    private boolean surprised;

    // Shulker boxes
    /** Null when only the chests count. */
    private final Config config;
    private final Pack pack;
    /** Those that were filled for this, as they are now, which may be filled further. */
    private final List<ItemStack> filled = new ArrayList<>();
    /** Those that came out of a chest. */
    private final List<ItemStack> borrowed = new ArrayList<>();
    /** Empty ones that are needed for something else. */
    private Predicate<Item> spoken = item -> false;
    private ItemStack using = ItemStack.EMPTY;
    private int moved;
    private int steps;
    private int failures;
    /** Whether to leave them alone for this order. */
    private boolean noBoxes;
    /** Whether to leave the chests of the storage area alone for this order. */
    private boolean nearOnly;
    /** Everything that is needed, in the order in which it is, and what of it to carry outside of the boxes. */
    private Map<Item, Integer> all = Map.of();
    private Map<Item, Integer> first = Map.of();
    /** What goes into the next box, and how many of each. */
    private Map<Item, Integer> loading;
    /** Which box to take out of the current chest, or null. */
    private Predicate<ItemStack> fetching;
    /** What is in all of the chests, or null when that has to be counted again. */
    private Map<Item, Integer> stored;
    /** What is in the boxes that the player carries, and what those boxes were like when it was counted. */
    private Map<Item, Integer> packed = Map.of();
    private List<Object> counted = List.of();

    /** @param config null to leave shulker boxes alone */
    Depot(Walker walker, Config config) {
        this.access = new Chests(walker);
        this.pack = new Pack(walker);
        this.config = config;
    }

    /** Empty boxes of these kinds are not for carrying things. */
    void keep(Predicate<Item> spoken) {
        this.spoken = spoken;
    }

    /** Adds one of its own. */
    void add(Chest chest, boolean empty) {
        List<ItemStack> contents = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            contents.add(ItemStack.EMPTY);
        }
        note(chest, empty ? contents : null);
        own.add(chest);
    }

    private void note(Chest chest, List<ItemStack> contents) {
        chests.put(chest, contents);
        stored = null;
    }

    /** Adds those of the player that aren't known yet. */
    void addFound(List<Chest> found) {
        for (Chest chest : found) {
            if (!chests.containsKey(chest)) {
                List<ItemStack> contents = PathwalkerClient.stock.contents(chest);
                note(chest, contents);
                if (contents != null) {
                    remembered.add(chest);
                }
            }
        }
    }

    /**
     * Whether something was gone that should have been in a chest. What is remembered about the others isn't trusted any
     * more then, so that they have to be looked into. Only true once.
     */
    boolean isSurprised() {
        boolean was = surprised;
        surprised = false;
        return was;
    }

    private void distrust() {
        surprised = true;
        remembered.forEach(chest -> note(chest, null));
        remembered.clear();
    }

    /** Compares a chest that has just been opened with what is remembered about it. */
    private void verify(List<ItemStack> contents) {
        if (remembered.remove(current)) {
            Map<Item, Integer> before = count(chests.get(current).stream()), now = count(contents.stream());
            if (before.entrySet().stream().anyMatch(e -> now.getOrDefault(e.getKey(), 0) < e.getValue())) {
                PathwalkerClient.LOGGER.info("The chest at {} has less in it than before: {}, now {}", current, before, now);
                distrust();
            }
        }
    }

    /** Adds those of the player where materials may be kept as well. */
    void addStorage(List<Chest> found) {
        addFound(found);
        storage.addAll(found);
    }

    /** Whether there are any besides its own. */
    boolean hasFound() {
        return chests.size() > own.size();
    }

    boolean hasStorage() {
        return !storage.isEmpty();
    }

    /** Where its own ones are. */
    List<BlockPos> chests() {
        return own.stream().map(chest -> chest.halves().get(0)).toList();
    }

    /** How many there are that it hasn't looked into. */
    int unknown() {
        return (int) chests.values().stream().filter(Objects::isNull).count();
    }

    /** How many could not be reached or opened. */
    int closed() {
        return closed;
    }

    boolean isBusy() {
        return order != Order.NONE;
    }

    int count(Item item) {
        return contents().getOrDefault(item, 0);
    }

    /** What is known to be in all of them, and in shulker boxes that lie in them or that the player carries. */
    Map<Item, Integer> contents() {
        if (stored == null) {
            boolean boxes = areBoxesUsed();
            stored = count(chests.values().stream().filter(Objects::nonNull).flatMap(List::stream).flatMap(s -> boxes ? Boxes.withContents(s) : Stream.of(s)));
        }
        Map<Item, Integer> all = new LinkedHashMap<>(stored);
        packed().forEach((item, count) -> all.merge(item, count, Integer::sum));
        return all;
    }

    /** The same without what is in the chests of the storage area. */
    Map<Item, Integer> nearby() {
        Map<Item, Integer> all = count(chests.entrySet().stream().filter(e -> e.getValue() != null && !storage.contains(e.getKey())).flatMap(e -> e.getValue().stream()));
        packed().forEach((item, count) -> all.merge(item, count, Integer::sum));
        return all;
    }

    private static Map<Item, Integer> count(Stream<ItemStack> stacks) {
        Map<Item, Integer> items = new LinkedHashMap<>();
        stacks.filter(CraftingJob::isPlain)
                .forEach(stack -> items.merge(stack.getItem(), stack.getCount(), Integer::sum));
        return items;
    }

    // Shulker boxes

    private boolean areBoxesUsed() {
        LocalPlayer player = Minecraft.getInstance().player;
        return config != null && player != null && failures < MAX_BOX_FAILURES && Boxes.areUsed(player, config);
    }

    /** What is in the boxes that the player carries. */
    Map<Item, Integer> packed() {
        if (!areBoxesUsed()) {
            return Map.of();
        }
        LocalPlayer player = Minecraft.getInstance().player;
        // Asked for again and again, so it is only counted when something is different.
        List<Object> now = new ArrayList<>();
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (Boxes.isBox(stack)) {
                now.add(stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY));
            }
        }
        if (now.size() != counted.size() || !IntStream.range(0, now.size()).allMatch(i -> now.get(i) == counted.get(i))) {
            counted = now;
            packed = count(Boxes.slots(player).stream().map(slot -> player.getInventory().getItem(slot)).flatMap(box -> Boxes.contents(box).stream()));
        }
        return packed;
    }

    /** Whether there are any that could be of use, carried or in a chest. */
    boolean hasBoxes(LocalPlayer player) {
        return areBoxesUsed() && (!Boxes.slots(player).isEmpty()
                || chests.values().stream().filter(Objects::nonNull).flatMap(List::stream).anyMatch(Boxes::isBox));
    }

    private static boolean isAmong(List<ItemStack> boxes, ItemStack box) {
        return boxes.stream().anyMatch(b -> ItemStack.isSameItemSameComponents(b, box));
    }

    /** How many boxes the player carries that came out of a chest. */
    int borrowed(LocalPlayer player) {
        return (int) Boxes.slots(player).stream().filter(slot -> isBorrowed(player.getInventory().getItem(slot))).count();
    }

    /** Whether it is a box that came out of a chest. */
    boolean isBorrowed(ItemStack stack) {
        return Boxes.isBox(stack) && isAmong(borrowed, stack);
    }

    /** Whether anything may go into it: not when it has a name, or something else in it that the player put there. */
    private boolean isFree(ItemStack box) {
        return !Boxes.isNamed(box) && (Boxes.isEmpty(box) ? !spoken.test(box.getItem()) : isAmong(filled, box));
    }

    /** Whether a stack may go into a box. Where there is some of the same already, it belongs as well. */
    private boolean mayGoInto(ItemStack box, ItemStack stack) {
        return CraftingJob.isPlain(stack) && (isFree(box) || !Boxes.isNamed(box) && Boxes.kinds(box).contains(stack.getItem())) && Boxes.hasRoomFor(box, stack);
    }

    /** How many slots there are in the boxes that the player carries. */
    int boxSlots(LocalPlayer player) {
        return !areBoxesUsed() ? 0 : Boxes.slots(player).stream().map(slot -> player.getInventory().getItem(slot)).filter(this::isFree)
                .mapToInt(Depot::room).sum();
    }

    private static int room(ItemStack box) {
        return (int) Boxes.contents(box).stream().filter(ItemStack::isEmpty).count();
    }

    /** Whether any of this can go into a box that the player carries. */
    boolean canStow(LocalPlayer player, IntPredicate slots) {
        movable = slots;
        return areBoxesUsed() && boxToFill(player) >= 0;
    }

    /** @param movable which slots of the inventory to empty into the boxes that the player carries */
    void stow(IntPredicate movable) {
        this.movable = movable;
        begin(Order.STOW);
    }

    /** The one that most of it fits into, or -1. */
    private int boxToFill(LocalPlayer player) {
        int best = -1;
        long most = 0;
        for (int slot : Boxes.slots(player)) {
            ItemStack box = player.getInventory().getItem(slot);
            long stacks = IntStream.range(0, STORAGE_SLOTS).filter(movable).filter(i -> mayGoInto(box, player.getInventory().getItem(i))).count();
            stacks = Math.min(stacks, room(box) + 1);
            if (stacks > most) {
                best = slot;
                most = stacks;
            }
        }
        return best;
    }

    /** The box with the most of what is wanted, or -1. */
    private int boxToOpen(LocalPlayer player) {
        if (freeSlots(player) < 2) {
            return -1;
        }
        int best = -1;
        int most = 0;
        for (int slot : Boxes.slots(player)) {
            int useful = useful(player.getInventory().getItem(slot), lacking(player, wanted, Map.of()));
            if (useful > most) {
                best = slot;
                most = useful;
            }
        }
        return best;
    }

    /** What of this the player has neither in the inventory nor in these. */
    private static Map<Item, Integer> lacking(LocalPlayer player, Map<Item, Integer> wanted, Map<Item, Integer> also) {
        Map<Item, Integer> carried = CraftingJob.carried(player), lacking = new LinkedHashMap<>();
        wanted.forEach((item, count) -> {
            int more = count - carried.getOrDefault(item, 0) - also.getOrDefault(item, 0);
            if (more > 0) {
                lacking.put(item, more);
            }
        });
        return lacking;
    }

    /** How many stacks of this are in a box. */
    private static int useful(ItemStack box, Map<Item, Integer> lacking) {
        Map<Item, Integer> inside = count(Boxes.contents(box).stream());
        inside.keySet().retainAll(lacking.keySet());
        inside.replaceAll((item, count) -> Math.min(count, lacking.get(item)));
        return slots(inside);
    }

    private static int slots(Map<Item, Integer> items) {
        return items.entrySet().stream().mapToInt(e -> Math.ceilDiv(e.getValue(), new ItemStack(e.getKey()).getMaxStackSize())).sum();
    }

    private static int freeSlots(LocalPlayer player) {
        return (int) IntStream.range(0, STORAGE_SLOTS).filter(slot -> player.getInventory().getItem(slot).isEmpty()).count();
    }

    /**
     * Takes along from the storage area as much as possible, for a long way: what doesn't fit in the inventory goes into
     * shulker boxes, starting with what is needed last.
     *
     * @param first how many of each item to have in the inventory in the end
     * @param all   how many of everything are needed altogether, in the order in which they are
     */
    void haul(Map<Item, Integer> first, Map<Item, Integer> all) {
        this.first = first;
        this.all = all;
        loading = null;
        steps = 0;
        begin(Order.HAUL);
    }

    /** Takes things only out of what is at hand: its own chests and the boxes that the player carries. */
    void takeNearby(Map<Item, Integer> wanted) {
        take(wanted);
        nearOnly = true;
    }

    /** Decides what comes next for {@link Order#HAUL}: a chest to go to, a box to fill, or the end of it. */
    private void plan(LocalPlayer player) {
        fetching = null;
        int free = freeSlots(player);
        Map<Item, Integer> lacking = lacking(player, all, packed());
        Map<Item, Integer> loose = count(storage.stream().map(chests::get).filter(Objects::nonNull).flatMap(List::stream)), there = new LinkedHashMap<>();
        lacking.forEach((item, count) -> {
            if (loose.getOrDefault(item, 0) > 0) {
                there.put(item, Math.min(count, loose.get(item)));
            }
        });
        boolean fits = slots(there) < free;
        if (noBoxes || !areBoxesUsed() || ++steps > MAX_STEPS || fits && there.equals(lacking)) {
            loadRest(player);
            return;
        }
        // What is packed already only has to be taken along.
        Predicate<ItemStack> full = box -> {
            int useful = useful(box, lacking);
            return useful >= WORTH_TAKING || useful > 0 && Boxes.kinds(box).stream().anyMatch(i -> lacking.getOrDefault(i, 0) > there.getOrDefault(i, 0));
        };
        if (free > WORKING_SLOTS && goTo(player, full)) {
            return;
        }
        if (fits) {
            loadRest(player);
            return;
        }
        int slot = Boxes.slots(player).stream().filter(s -> isFree(player.getInventory().getItem(s)) && room(player.getInventory().getItem(s)) >= WORTH_FILLING)
                .max(Comparator.comparingInt(s -> room(player.getInventory().getItem(s)))).orElse(-1);
        if (slot < 0) {
            if (!(free > 1 && goTo(player, box -> Boxes.isEmpty(box) && isFree(box))) && !(free > WORTH_TAKING && goTo(player, full))) {
                loadRest(player);
            }
            return;
        }
        if (loading == null) {
            loading = new LinkedHashMap<>();
            Map<Item, Integer> carried = CraftingJob.carried(player);
            int room = room(player.getInventory().getItem(slot));
            for (Item item : new ArrayList<>(all.keySet()).reversed()) {
                int most = new ItemStack(item).getMaxStackSize(), some = Math.min(Math.min(all.get(item) - packed().getOrDefault(item, 0),
                        carried.getOrDefault(item, 0) + loose.getOrDefault(item, 0)), room * most);
                if (some > 0) {
                    loading.put(item, some);
                    room -= Math.ceilDiv(some, most);
                }
            }
            wanted = loading;
            visited.clear();
        }
        if (goTo(player, null)) {
            return;
        }
        movable = s -> loading.containsKey(player.getInventory().getItem(s).getItem());
        use(player, slot, true);
    }

    /**
     * Goes to the nearest chest of the storage area with something of use. False when there is none.
     *
     * @param box which shulker box to take out of it, or null for what is wanted
     */
    private boolean goTo(LocalPlayer player, Predicate<ItemStack> box) {
        fetching = box;
        current = storage.stream().filter(c -> chests.get(c) != null && !(fetching == null && visited.contains(c)) && isUseful(player, c))
                .min(Comparator.comparingDouble(c -> c.distanceTo(player))).orElse(null);
        return current != null;
    }

    /** The last part of it: what is needed first goes into the inventory. */
    private void loadRest(LocalPlayer player) {
        Map<Item, Integer> packed = packed(), carried = CraftingJob.carried(player), wanted = new LinkedHashMap<>();
        // Room to get at what is in the boxes later on.
        int room = freeSlots(player) - 2;
        for (Map<Item, Integer> part : List.of(first, all)) {
            for (var e : part.entrySet()) {
                Item item = e.getKey();
                int have = wanted.getOrDefault(item, carried.getOrDefault(item, 0)), most = new ItemStack(item).getMaxStackSize();
                int some = Math.min(Math.min(e.getValue(), all.getOrDefault(item, e.getValue()) - packed.getOrDefault(item, 0)) - have, room * most);
                if (some > 0) {
                    wanted.put(item, have + some);
                    room -= Math.ceilDiv(some, most);
                }
            }
        }
        take(wanted);
        noBoxes = true;
    }

    /** Begins to take something out of a box that the player carries, or to put something in. */
    private void use(LocalPlayer player, int slot, boolean fill) {
        using = player.getInventory().getItem(slot).copy();
        moved = 0;
        PathwalkerClient.LOGGER.info("{} a shulker box at {}, {} slots free", fill ? "Filling" : "Emptying", player.blockPosition(), freeSlots(player));
        pack.begin(player, slot, (p, menu) -> fill ? fill(p, menu) : unload(p, menu));
    }

    private boolean fill(LocalPlayer player, AbstractContainerMenu menu) {
        List<ItemStack> contents = ChestJob.contents(menu);
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (movable.test(slot) && CraftingJob.isPlain(stack) && stack.getItem().canFitInsideContainerItems() && ChestJob.hasRoomFor(contents, stack)
                    && (isFree(using) || Boxes.kinds(using).contains(stack.getItem()))) {
                ChestJob.sendOver(Minecraft.getInstance(), player, menu, ChestJob.slotOf(player, menu, slot).index);
                moved++;
                return true;
            }
        }
        return false;
    }

    private boolean unload(LocalPlayer player, AbstractContainerMenu menu) {
        // One slot has to stay free for the box.
        int slot = freeSlots(player) < 2 ? -1 : slotToTake(player, ChestJob.contents(menu));
        if (slot < 0) {
            return false;
        }
        ChestJob.sendOver(Minecraft.getInstance(), player, menu, slot);
        moved++;
        return true;
    }

    /** Goes on with the box that is being used. False when it was closed by someone else. */
    private boolean workBox(Minecraft client, LocalPlayer player) {
        Pack.Result result = pack.work(client, player);
        if (result == Pack.Result.BUSY || order == Order.NONE) {
            return true;
        }
        boolean ours = order == Order.TAKE ? isAmong(filled, using) : isFree(using);
        ItemStack back = pack.back();
        if (!back.isEmpty()) {
            // It is another stack now that there is something else in it.
            if (forget(filled, using) | ours) {
                filled.add(back);
            }
            if (forget(borrowed, using)) {
                borrowed.add(back);
            }
        }
        loading = null;
        if (pack.wasHurried()) {
            return true;
        }
        if (result == Pack.Result.FAILED || moved == 0) {
            failures++;
            noBoxes = true;
            stored = null;
            if (failures == MAX_BOX_FAILURES) {
                Walker.say(client, "I can't put down a shulker box here, so I go on without what is in it.", ChatFormatting.YELLOW);
            }
        } else {
            failures = 0;
        }
        return result != Pack.Result.CLOSED;
    }

    private static boolean forget(List<ItemStack> boxes, ItemStack one) {
        return Pack.remove(boxes, one);
    }

    /** Whether there was no way to put down a box the last time, which is worth trying from somewhere else. */
    boolean isBoxStuck() {
        return failures > 0 && failures < MAX_BOX_FAILURES;
    }

    int freeSlots() {
        return (int) Stream.concat(own.stream(), storage.stream()).distinct().map(chests::get).filter(Objects::nonNull).flatMap(List::stream).filter(ItemStack::isEmpty).count();
    }

    /** Whether nothing is left in its own ones. */
    boolean isEmpty() {
        return own.stream().map(chests::get).allMatch(c -> c != null && c.stream().allMatch(ItemStack::isEmpty));
    }

    /**
     * Goes to see what is in the chests that aren't known yet, its own first.
     *
     * @param enough whether there is no need to look into any more of the others
     */
    void look(BooleanSupplier enough) {
        this.enough = enough;
        begin(Order.LOOK);
    }

    /** Whether there is a place for anything out of these slots. */
    boolean canPut(LocalPlayer player, IntPredicate slots) {
        movable = slots;
        return chests.entrySet().stream().anyMatch(e -> slotToPut(player, e.getKey(), e.getValue()) >= 0);
    }

    /** @param movable which slots of the inventory to empty */
    void put(IntPredicate movable) {
        this.movable = movable;
        begin(Order.PUT);
    }

    /** @param wanted how many of each item to carry in the end */
    void take(Map<Item, Integer> wanted) {
        this.wanted = wanted;
        begin(Order.TAKE);
    }

    private void begin(Order next) {
        order = next;
        visited.clear();
        current = null;
        fetching = null;
        noBoxes = false;
        nearOnly = false;
    }

    boolean isUsing(Screen screen) {
        return access.isUsing(screen) || pack.isUsing(screen);
    }

    /** Closes what is open for a while. What was to be done there stays the same. */
    boolean pause() {
        // A box that stands around is taken along first.
        return pack.isBusy() ? pack.pause() : access.pause();
    }

    /** Takes note of what the player has moved by hand, as far as that has been seen. */
    void resume() {
        chests.replaceAll((chest, contents) -> {
            List<ItemStack> now = contents == null ? null : PathwalkerClient.stock.contents(chest);
            return now == null ? contents : now;
        });
        stored = null;
        // The player may have used the boxes for something else.
        loading = null;
    }

    void failed() {
        if (pack.isBusy()) {
            pack.failed();
        } else {
            access.failed();
        }
    }

    void close() {
        pack.close();
        access.close();
        order = Order.NONE;
    }

    /** What is being used, for telling that it was closed. */
    String using() {
        Level level = Minecraft.getInstance().level;
        return current == null || level == null ? "shulker box" : current.kind(level);
    }

    /** False when the order can't be finished because the chest was closed by someone else. */
    boolean work(Minecraft client, LocalPlayer player) {
        if (pack.isBusy()) {
            return workBox(client, player);
        }
        if (current == null && order == Order.HAUL) {
            plan(player);
            if (pack.isBusy()) {
                return true;
            }
        }
        if (current == null) {
            boolean others = order != Order.LOOK || !enough.getAsBoolean();
            current = order == Order.STOW ? null : chests.keySet().stream().filter(c -> (others || own.contains(c)) && !visited.contains(c)
                            && !(nearOnly && storage.contains(c)) && isUseful(player, c))
                    .min(Comparator.comparing((Chest c) -> !own.contains(c)).thenComparingDouble(c -> c.distanceTo(player))).orElse(null);
            int box = noBoxes || !areBoxesUsed() ? -1 : order == Order.TAKE ? boxToOpen(player) : order == Order.STOW ? boxToFill(player) : -1;
            if (box >= 0 && (current == null || !own.contains(current) && current.distanceTo(player) > BOX_WORTH * BOX_WORTH)) {
                current = null;
                use(player, box, order == Order.STOW);
                return true;
            }
            if (current == null) {
                close();
                return true;
            }
        }
        switch (access.visit(client, player, current)) {
            case BUSY -> { }
            case OPEN -> {
                AbstractContainerMenu menu = access.menu(player);
                verify(ChestJob.contents(menu));
                if (!move(client, player, menu)) {
                    note(current, ChestJob.contents(menu));
                    leave();
                }
            }
            case FAILED -> {
                // Can't be counted on.
                PathwalkerClient.LOGGER.info("Can't use the chest at {}", current);
                chests.remove(current);
                stored = null;
                own.remove(current);
                storage.remove(current);
                boolean gone = !current.isThere(client.level);
                if (remembered.remove(current) && gone) {
                    distrust();
                } else {
                    closed++;
                }
                leave();
            }
            case CLOSED -> {
                return false;
            }
        }
        return true;
    }

    private void leave() {
        access.close();
        visited.add(current);
        current = null;
    }

    private boolean isUseful(LocalPlayer player, Chest chest) {
        List<ItemStack> contents = chests.get(chest);
        if (contents == null) {
            return order == Order.LOOK || order == Order.PUT && slotToPut(player, chest, null) >= 0;
        }
        return switch (order) {
            case PUT -> slotToPut(player, chest, contents) >= 0;
            case TAKE, HAUL -> slotToTake(player, contents) >= 0;
            default -> false;
        };
    }

    /** @param contents null when nobody has looked yet, which is only worth it for one that anything can go into */
    private int slotToPut(LocalPlayer player, Chest chest, List<ItemStack> contents) {
        boolean open = own.contains(chest) || storage.contains(chest);
        if (contents == null && !open) {
            return -1;
        }
        Set<Item> back = taken.getOrDefault(chest, Set.of());
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (movable.test(slot) && (open || back.contains(stack.getItem())) && (contents == null || ChestJob.hasRoomFor(contents, stack)) && ChestJob.takes(chest, stack)) {
                return slot;
            }
        }
        return -1;
    }

    private int slotToTake(LocalPlayer player, List<ItemStack> contents) {
        if (fetching != null) {
            return IntStream.range(0, contents.size()).filter(i -> Boxes.isBox(contents.get(i)) && fetching.test(contents.get(i))).findFirst().orElse(-1);
        }
        Map<Item, Integer> carried = CraftingJob.carried(player);
        for (int slot = 0; slot < contents.size(); slot++) {
            ItemStack stack = contents.get(slot);
            if (CraftingJob.isPlain(stack) && carried.getOrDefault(stack.getItem(), 0) < wanted.getOrDefault(stack.getItem(), 0)
                    && (player.getInventory().getFreeSlot() >= 0 || player.getInventory().getSlotWithRemainingSpace(stack) >= 0)) {
                return slot;
            }
        }
        return order == Order.TAKE && !pack.isBusy() ? boxToTake(player, contents) : -1;
    }

    /** A box with something that is lacking and that isn't to be had without unpacking, when there is room for the box. */
    private int boxToTake(LocalPlayer player, List<ItemStack> contents) {
        if (noBoxes || !areBoxesUsed() || freeSlots(player) < WORTH_TAKING || contents.stream().noneMatch(Boxes::isBox)) {
            return -1;
        }
        Map<Item, Integer> loose = count(chests.entrySet().stream().filter(e -> e.getValue() != null && !visited.contains(e.getKey())
                && !(nearOnly && storage.contains(e.getKey()))).flatMap(e -> (e.getKey().equals(current) ? contents : e.getValue()).stream()));
        packed().forEach((item, count) -> loose.merge(item, count, Integer::sum));
        Map<Item, Integer> lacking = lacking(player, wanted, loose);
        int best = -1;
        for (int slot = 0; slot < contents.size() && !lacking.isEmpty(); slot++) {
            if (useful(contents.get(slot), lacking) > (best < 0 ? 0 : useful(contents.get(best), lacking))) {
                best = slot;
            }
        }
        return best;
    }

    /** Moves one stack. False when there is nothing left to do here. */
    private boolean move(Minecraft client, LocalPlayer player, AbstractContainerMenu menu) {
        List<ItemStack> contents = ChestJob.contents(menu);
        int slot = order == Order.PUT ? slotToPut(player, current, contents) : order == Order.TAKE || order == Order.HAUL ? slotToTake(player, contents) : -1;
        if (slot < 0) {
            return false;
        }
        if (order != Order.PUT) {
            ItemStack stack = contents.get(slot);
            taken.computeIfAbsent(current, c -> new HashSet<>()).add(stack.getItem());
            if (Boxes.isBox(stack)) {
                borrowed.add(stack.copy());
            }
            if (fetching != null) {
                // One at a time, since that changes what the next one is good for.
                ChestJob.sendOver(client, player, menu, slot);
                fetching = box -> false;
                return true;
            }
        }
        ChestJob.sendOver(client, player, menu, order == Order.PUT ? ChestJob.slotOf(player, menu, slot).index : slot);
        return true;
    }
}
