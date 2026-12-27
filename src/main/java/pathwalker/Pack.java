package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import pathwalker.core.Cell;

/**
 * Uses a shulker box that the player carries: puts it down close by, moves things in or out of it, breaks it and takes
 * it along again. Nothing else is done while it stands there.
 */
final class Pack {
    enum Result {
        BUSY,
        /** It is back in the inventory. */
        DONE,
        /** It could not be put down or opened. The player still has it. */
        FAILED,
        /** Someone closed it. It is back in the inventory all the same. */
        CLOSED
    }

    /** What to do with the open box. */
    interface Work {
        /** Moves one stack. False when there is nothing left to do. */
        boolean move(LocalPlayer player, AbstractContainerMenu menu);
    }

    private enum Step { NONE, PLACE, OPEN, MOVE, BREAK, FETCH }

    /** How far away to look for a place for it, to the sides and up or down. */
    private static final int RANGE = 8;
    private static final int HEIGHT = 12;
    /** How deep the ground around it may lie, so that it can be fetched if it falls there. */
    private static final int DROP = 2;
    private static final int MAX_SPOTS = 4;
    private static final int MAX_TRIES = 3;
    private static final int ANSWER_TICKS = 40;
    /** Lets the server's answer arrive before the next click. */
    private static final int PAUSE_TICKS = 3;
    /** How long to wait for it to turn up in the inventory or on the ground. */
    private static final int FETCH_TICKS = 100;

    private final Walker walker;
    private final Reach reach;
    private Pickup pickup;
    private Step step = Step.NONE;
    private Work work;
    private ItemStack box = ItemStack.EMPTY;
    private List<BlockPos> spots = List.of();
    private BlockPos spot;
    private Result result;
    private boolean opening;
    private boolean hurry;
    /** Whether something has to go into the box first, because its slot was taken in the meantime. */
    private boolean crowded;
    private int makingRoom;
    /** What the player had before the box was put down. */
    private Map<Item, Integer> before = Map.of();
    private int tries;
    private int timer;
    private int limit;
    private int pause;
    /** Where the player had it, and in which slot of the hotbar it was to be put down. */
    private int from;
    private int hotbar;
    private ItemStack displaced = ItemStack.EMPTY;
    /** The boxes that the player had while this one was not among them. */
    private List<ItemStack> others = List.of();
    private ItemStack back = ItemStack.EMPTY;

    Pack(Walker walker) {
        this.walker = walker;
        this.reach = new Reach(walker);
    }

    /** Begins with the box in this slot. */
    void begin(LocalPlayer player, int slot, Work work) {
        if (player.containerMenu != player.inventoryMenu) {
            // Nothing can be taken into the hand before that.
            player.closeContainer();
        }
        this.work = work;
        box = player.getInventory().getItem(slot).copy();
        spots = spots(player);
        spot = null;
        step = Step.PLACE;
        result = Result.DONE;
        back = ItemStack.EMPTY;
        hurry = false;
        crowded = false;
        makingRoom = 0;
        before = carried(player);
        tries = 0;
        timer = 0;
        pause = 0;
        from = -1;
    }

    boolean isBusy() {
        return step != Step.NONE;
    }

    /** Whether it is not in the inventory at the moment. */
    boolean isOut() {
        return step.ordinal() > Step.PLACE.ordinal();
    }

    /** The box as it is now that it is back, or an empty stack. */
    ItemStack back() {
        return back;
    }

    boolean isUsing(Screen screen) {
        return (step == Step.OPEN || step == Step.MOVE) && screen instanceof ShulkerBoxScreen;
    }

    /** Takes the box back as soon as possible. True once the player has it, or nothing has been done with it yet. */
    boolean pause() {
        hurry = true;
        return !isOut();
    }

    /** The slot that it came from, which should stay free for it, or -1 before it was put down. */
    int home() {
        return from;
    }

    /** Whether it had to end early because of that. */
    boolean wasHurried() {
        return hurry;
    }

    void failed() {
        if (step == Step.FETCH) {
            pickup.failed();
        } else {
            reach.failed();
        }
    }

    /** Gives up, wherever the box is. */
    void close() {
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        boolean out = isOut();
        step = Step.NONE;
        if (player == null || !out) {
            return;
        }
        if (player.containerMenu instanceof ShulkerBoxMenu) {
            player.closeContainer();
        }
        if (find(player) < 0) {
            Walker.say(client, "Your shulker box is still at " + spot.toShortString() + ". Don't forget to take it along.", ChatFormatting.YELLOW);
        }
    }

    /** To be called every tick until it is not {@link Result#BUSY} any more. */
    Result work(Minecraft client, LocalPlayer player) {
        if (pause > 0) {
            pause--;
            return Result.BUSY;
        }
        switch (step) {
            case PLACE -> place(client, player);
            case OPEN -> open(client, player);
            case MOVE -> move(player);
            case BREAK -> dig(client, player);
            case FETCH -> fetch(client, player);
            default -> { }
        }
        return step == Step.NONE ? result : Result.BUSY;
    }

    private void end(Result how) {
        result = how;
        step = Step.NONE;
    }

    // Putting it down

    private void place(Minecraft client, LocalPlayer player) {
        int slot = Boxes.find(player, box);
        if (hurry || slot < 0) {
            end(hurry ? Result.DONE : Result.FAILED);
            return;
        }
        if (spot == null) {
            if (spots.isEmpty() || tries >= MAX_SPOTS) {
                PathwalkerClient.LOGGER.info("No place for a shulker box near {}, {} tried", player.blockPosition(), tries);
                end(Result.FAILED);
                return;
            }
            spot = spots.get(0);
            tries++;
            timer = 0;
        }
        House.Piece piece = new House.Piece(spot, box.getItem(), Boxes::isBox, Set.of(), true);
        switch (reach.go(client, player, spot, (eye, body, now) -> Placer.find(player, eye, body, piece, now) != null)) {
            case BUSY -> { }
            case FAILED -> nextSpot();
            case THERE -> {
                BlockHitResult hit = Placer.find(player, player.getEyePosition(), player.getBoundingBox(), piece, true);
                if (hit == null || !isGood(player, walker.look(player), spot) || timer >= MAX_TRIES) {
                    nextSpot();
                    return;
                }
                if (from < 0) {
                    from = slot;
                    displaced = ItemStack.EMPTY;
                }
                if (!Boxes.isBox(player.getMainHandItem()) || !ItemStack.isSameItemSameComponents(player.getMainHandItem(), box)) {
                    int free = player.getInventory().getSelectedSlot();
                    ItemStack inHand = player.getMainHandItem().copy();
                    Tools.hold(client, slot);
                    hotbar = player.getInventory().getSelectedSlot();
                    displaced = hotbar == free && !Inventory.isHotbarSlot(slot) ? inHand : ItemStack.EMPTY;
                } else {
                    hotbar = player.getInventory().getSelectedSlot();
                }
                timer++;
                pause = 1;
                if (!Boxes.isBox(player.getMainHandItem())) {
                    // It is still on its way into the hand, and anything else would be put down instead.
                    return;
                }
                Walker.face(player, hit.getLocation());
                others = boxes(player);
                remove(others, box);
                if (client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) {
                    player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
                    step = Step.OPEN;
                    opening = false;
                    timer = 0;
                    tries = 0;
                }
            }
        }
    }

    private void nextSpot() {
        BlockPos bad = spot;
        // Those next to it are hardly any better.
        spots = spots.stream().filter(p -> p.distManhattan(bad) > 2).toList();
        spot = null;
    }

    /** Where it could stand, the best places first. */
    private List<BlockPos> spots(LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        WorldView view = walker.look(player);
        List<BlockPos> found = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-RANGE, -HEIGHT, -RANGE), feet.offset(RANGE, HEIGHT / 2, RANGE))) {
            if (isGood(player, view, p)) {
                found.add(p.immutable());
            }
        }
        // From right next to the player it comes back by itself.
        found.sort(Comparator.comparingDouble(p -> Math.hypot(p.getX() + 0.5 - player.getX(), p.getZ() + 0.5 - player.getZ()) + 2 * Math.abs(p.getY() - player.getY())));
        return found;
    }

    /** Whether it can be put down and opened there, and nothing can happen to it when it is taken up again. */
    private static boolean isGood(LocalPlayer player, WorldView view, BlockPos p) {
        Level level = player.level();
        BlockState there = level.getBlockState(p);
        if (!there.isAir() && (view.isOffLimits(p) || !there.canBeReplaced() || !there.getFluidState().isEmpty())
                || !level.getBlockState(p.above()).isAir() || !Placer.canClick(level, p.below()) || level.isOutsideBuildHeight(p.above())) {
            return false;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Cell beside = view.now(p.getX() + dx, p.getY(), p.getZ() + dz);
                if (beside.danger() || beside.water() || beside.passable() && !isFloor(level, view, p.offset(dx, -1, dz))) {
                    return false;
                }
            }
        }
        return level.getEntities((Entity) null, new AABB(p), entity -> entity.blocksBuilding && entity.isAlive()).isEmpty();
    }

    /** Whether something that falls here ends up where it can be picked up. */
    private static boolean isFloor(Level level, WorldView view, BlockPos from) {
        for (int depth = 0; depth <= DROP; depth++) {
            BlockPos p = from.below(depth);
            Cell cell = view.now(p.getX(), p.getY(), p.getZ());
            if (cell.danger() || cell.water() || level.getBlockState(p).getBlock() instanceof HopperBlock) {
                return false;
            }
            if (!cell.passable()) {
                return true;
            }
        }
        return false;
    }

    // Using it

    private void open(Minecraft client, LocalPlayer player) {
        if (player.containerMenu instanceof ShulkerBoxMenu menu && menu.getStateId() != 0) {
            step = Step.MOVE;
            pause = PAUSE_TICKS;
            return;
        }
        if (opening && ++timer < ANSWER_TICKS) {
            return;
        }
        if (!Boxes.isBox(player.level().getBlockState(spot))) {
            // The server didn't take it.
            step = find(player) >= 0 ? Step.PLACE : Step.FETCH;
            timer = 0;
            if (step == Step.FETCH) {
                expect();
            } else if (++tries > MAX_TRIES) {
                end(Result.FAILED);
            }
            return;
        }
        if (hurry && !crowded || tries >= MAX_TRIES) {
            result = hurry ? Result.DONE : Result.FAILED;
            begone();
            return;
        }
        switch (reach.go(client, player, spot, (eye, body, now) -> walker.canUse(player, eye, spot))) {
            case BUSY -> { }
            case FAILED -> tries = MAX_TRIES;
            case THERE -> {
                walker.use(client, player, spot);
                opening = true;
                timer = 0;
                tries++;
            }
        }
    }

    private void move(LocalPlayer player) {
        if (!(player.containerMenu instanceof ShulkerBoxMenu)) {
            result = Result.CLOSED;
            begone();
        } else if (crowded) {
            makeRoom(player, player.containerMenu);
            crowded = false;
            player.closeContainer();
            begone();
        } else if (hurry || !work.move(player, player.containerMenu)) {
            player.closeContainer();
            begone();
        }
    }

    /** Puts one stack of what has been added since the box was put down into it. */
    private void makeRoom(LocalPlayer player, AbstractContainerMenu menu) {
        List<ItemStack> contents = ChestJob.contents(menu);
        Map<Item, Integer> now = carried(player);
        for (int slot = Inventory.INVENTORY_SIZE - 1; slot >= 0; slot--) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && now.get(stack.getItem()) > before.getOrDefault(stack.getItem(), 0)
                    && stack.getItem().canFitInsideContainerItems() && ChestJob.hasRoomFor(contents, stack)) {
                ChestJob.sendOver(Minecraft.getInstance(), player, menu, ChestJob.slotOf(player, menu, slot).index);
                if (player.getInventory().getItem(slot).isEmpty()) {
                    return;
                }
            }
        }
    }

    private static Map<Item, Integer> carried(LocalPlayer player) {
        Map<Item, Integer> all = new HashMap<>();
        player.getInventory().getNonEquipmentItems().stream().filter(stack -> !stack.isEmpty())
                .forEach(stack -> all.merge(stack.getItem(), stack.getCount(), Integer::sum));
        return all;
    }

    // Taking it back

    private void begone() {
        step = Step.BREAK;
        tries = 0;
        timer = 0;
        limit = 0;
        pause = 1;
    }

    private void dig(Minecraft client, LocalPlayer player) {
        BlockState state = player.level().getBlockState(spot);
        if (!Boxes.isBox(state)) {
            expect();
            return;
        }
        if (player.getInventory().getFreeSlot() < 0) {
            if (++makingRoom <= MAX_TRIES) {
                // Something was picked up in the meantime.
                crowded = true;
                step = Step.OPEN;
                opening = false;
                tries = 0;
                return;
            }
            walker.handOver(client, "Stopped because your inventory is full, so that there is no room for the shulker box.");
            return;
        }
        limit = limit > 0 ? limit : (int) Math.min(100 + 6 * Tools.breakTicks(player, state, state.getDestroySpeed(player.level(), spot)), 10_000);
        switch (reach.go(client, player, spot, (eye, body, now) -> walker.canAim(player, eye, spot) && !isOnTop(body))) {
            case BUSY -> { }
            case FAILED -> walker.handOver(client, "Stopped because I can't get to the shulker box that I put down.");
            case THERE -> {
                if (!walker.dig(client, player, spot, Tools.Want.NOTHING) || ++timer > limit) {
                    timer = 0;
                    reach.reject(player);
                }
            }
        }
    }

    private boolean isOnTop(AABB body) {
        return body.minY > spot.getY() && body.maxX > spot.getX() && body.minX < spot.getX() + 1
                && body.maxZ > spot.getZ() && body.minZ < spot.getZ() + 1;
    }

    /** It lies on the ground now, or is on its way to the player. */
    private void expect() {
        step = Step.FETCH;
        timer = 0;
        pickup = new Pickup(walker, Pickup.RADIUS, HEIGHT, item -> item == box.getItem());
        pickup.add(spot);
    }

    private void fetch(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        int slot = find(player);
        if (slot >= 0) {
            back = player.getInventory().getItem(slot).copy();
            putBack(client, player, slot);
            end(result);
            return;
        }
        if (player.getInventory().getFreeSlot() < 0) {
            walker.handOver(client, "Stopped because your inventory is full, so that I can't pick up the shulker box.");
            return;
        }
        if (++timer < Pickup.DROP_TICKS || pickup.travel(client, player)) {
            return;
        }
        if (timer > FETCH_TICKS) {
            walker.handOver(client, "Stopped because I can't get the shulker box back that I put down.");
        }
    }

    /** The slot of the one that the player didn't have while it was away, or -1. */
    private int find(LocalPlayer player) {
        List<ItemStack> before = new ArrayList<>(others);
        for (int slot : Boxes.slots(player)) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!remove(before, stack) && stack.is(box.getItem())) {
                return slot;
            }
        }
        return -1;
    }

    private static List<ItemStack> boxes(LocalPlayer player) {
        return new ArrayList<>(Boxes.slots(player).stream().map(slot -> player.getInventory().getItem(slot).copy()).toList());
    }

    /** Takes one that is just like this out of a list. False when there is none. */
    static boolean remove(List<ItemStack> boxes, ItemStack one) {
        for (int i = 0; i < boxes.size(); i++) {
            if (ItemStack.isSameItemSameComponents(boxes.get(i), one)) {
                boxes.remove(i);
                return true;
            }
        }
        return false;
    }

    /** Puts what was in the player's hotbar back there, and the box where it came from. */
    private void putBack(Minecraft client, LocalPlayer player, int slot) {
        if (from < 0 || Inventory.isHotbarSlot(from) || player.containerMenu != player.inventoryMenu) {
            return;
        }
        ItemStack there = player.getInventory().getItem(from);
        if (!displaced.isEmpty() && ItemStack.isSameItemSameComponents(there, displaced)) {
            Tools.swap(client, from, hotbar);
        } else if (there.isEmpty() && Inventory.isHotbarSlot(slot)) {
            Tools.swap(client, from, slot);
        }
    }
}
