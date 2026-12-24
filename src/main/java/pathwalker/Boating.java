package pathwalker;

import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Pos;
import pathwalker.core.Search;
import pathwalker.core.Step;

/**
 * Crosses wide water in a boat that the player carries: puts it on the water, gets in, rows along the path, gets out,
 * and takes the boat along again.
 */
final class Boating {
    private enum Stage { NONE, LAUNCH, BOARD, ROW, LEAVE, PACK, COLLECT }

    private static final int STORAGE_SLOTS = 36;
    /** How far away to put the boat, so that it is in reach but does not touch the player. */
    private static final double NEAREST = 1.4;
    private static final double FURTHEST = 3.1;
    private static final int TRIES = 3;
    private static final int LAUNCH_TICKS = 60;
    private static final int BOARD_TICKS = 30;
    private static final int LEAVE_TICKS = 30;
    private static final int PACK_TICKS = 100;
    private static final int COLLECT_TICKS = 80;
    /** Once in the boat, even a short way in it is worth it. */
    private static final int WORTH_ROWING = 4;
    private static final int LOOK_AHEAD = 24;
    private static final int BANK = 10;
    private static final int LOOK_EVERY = 4;
    /** In water, a boat keeps nine tenths of its speed from each tick to the next, turning as well as moving. */
    private static final double COASTING = 9;
    private static final double SLOW = 0.03;
    private static final int STUCK_TICKS = 25;
    private static final double SEARCH_RADIUS = 5;

    private Stage stage = Stage.NONE;
    /** The boat that was put down here, as long as it has not been picked up again. */
    private int mine = -1;
    private AbstractBoat boat;
    private ItemStack kind = ItemStack.EMPTY;
    private int carried;
    private int ticks;
    private int tries;
    private int slow;
    private int aim;
    private int aimWait;
    private boolean givenUp;
    private boolean done;
    private List<Step> steps = List.of();
    /** The last step of the crossing. */
    private int last;

    /** Where the player carries a boat, or -1. One with a chest is left alone. */
    static int slot(LocalPlayer player) {
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            if (isBoat(player.getInventory().getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean isBoat(ItemStack stack) {
        return stack.is(ItemTags.BOATS) && !stack.is(ItemTags.CHEST_BOATS);
    }

    private static int count(LocalPlayer player) {
        int count = 0;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            count += isBoat(stack) ? stack.getCount() : 0;
        }
        return count;
    }

    static boolean isRiding(LocalPlayer player) {
        return player.getVehicle() instanceof AbstractBoat;
    }

    /** Whether the player rides on something that they can't get around with here, such as a horse. */
    static boolean isStuckIn(LocalPlayer player) {
        return player.isPassenger() && !(isRiding(player) && player.getVehicle().getFirstPassenger() == player);
    }

    /** Whether a path may count on a boat. */
    boolean isReady(LocalPlayer player) {
        return !givenUp && (isRiding(player) || slot(player) >= 0);
    }

    /** For a new trip. A boat that the player is still in, or that still has to be picked up, is not forgotten. */
    void reset() {
        givenUp = false;
        if (stage == Stage.LAUNCH || stage == Stage.BOARD || stage == Stage.ROW) {
            stage = Stage.NONE;
        }
    }

    /** Forgets everything, when the player takes over. */
    void stop() {
        stage = Stage.NONE;
        givenUp = false;
        steps = List.of();
    }

    /**
     * Whether something is left to do that doesn't depend on where the path leads: getting out when there is no use for
     * the boat any more, and packing it up. True while busy with that.
     */
    boolean finish(Minecraft client, LocalPlayer player, WorldView view, boolean unused) {
        if (isRiding(player) && unused && stage != Stage.LEAVE) {
            leave(player);
        }
        return switch (stage) {
            case LEAVE -> {
                getOut(client, player);
                yield true;
            }
            case PACK -> pack(client, player);
            case COLLECT -> collect(client, player, view);
            default -> false;
        };
    }

    /** Whether the player has been brought somewhere and needs a new path from there. Only true once. */
    boolean isDone() {
        boolean was = done;
        done = false;
        return was;
    }

    /**
     * Follows the path over open water, or gets ready for that. Returns the step that the player has got to, or -1 when
     * there is nothing here for a boat.
     */
    int follow(Minecraft client, LocalPlayer player, List<Step> path, int index, WorldView view, boolean parkour, boolean more) {
        boolean riding = isRiding(player);
        if (stage == Stage.NONE || stage == Stage.ROW && !riding) {
            if (givenUp && !riding) {
                return -1;
            }
            int first = first(path, index, view, riding);
            if (first < 0) {
                if (riding) {
                    leave(player);
                    return index;
                }
                return -1;
            }
            last = last(path, first, view);
            double length = length(path, Math.max(index, first - 1), last);
            if (riding ? length < WORTH_ROWING : length < Search.shortestCrossing(parkour) || slot(player) < 0) {
                if (riding) {
                    leave(player);
                    return index;
                }
                return -1;
            }
            steps = path;
            aim = -1;
            tries = 0;
            enter(riding ? Stage.ROW : Stage.LAUNCH);
            PathwalkerClient.LOGGER.info("Crossing {} blocks of water by boat from {} to {}", Math.round(length), player.position(), path.get(last).pos());
        }
        if (path != steps) {
            // The rest of a long trip has been found in the meantime.
            steps = path;
            int first = first(path, index, view, true);
            last = first < 0 ? index : last(path, first, view);
            aim = -1;
        }
        ticks++;
        return switch (stage) {
            case LAUNCH -> launch(client, player, index, view);
            case BOARD -> board(client, player, index);
            case ROW -> row(client, player, index, view, more);
            default -> index;
        };
    }

    private void enter(Stage next) {
        stage = next;
        ticks = 0;
        slow = 0;
    }

    private void giveUp(String why) {
        PathwalkerClient.LOGGER.info("No boat on this trip: {}", why);
        givenUp = true;
        enter(mine >= 0 && boat != null && boat.isAlive() ? Stage.PACK : Stage.NONE);
    }

    private static boolean isOpen(WorldView view, Pos p) {
        return Search.isOpenWater(view, p.x(), p.y(), p.z());
    }

    /**
     * The first of the next few steps that is on open water. A boat that is already near a bank may take longer to get
     * away from it, as long as there is water all the way.
     */
    private static int first(List<Step> path, int index, WorldView view, boolean riding) {
        for (int i = index; i < path.size() && i <= index + (riding ? BANK : 3); i++) {
            if (isOpen(view, path.get(i).pos())) {
                return i;
            }
            if (riding && !view.now(path.get(i).pos()).water()) {
                return -1;
            }
        }
        return -1;
    }

    private static int last(List<Step> path, int first, WorldView view) {
        int y = path.get(first).pos().y(), i = first;
        while (i + 1 < path.size() && path.get(i + 1).pos().y() == y && isOpen(view, path.get(i + 1).pos())) {
            i++;
        }
        return i;
    }

    private static double length(List<Step> path, int from, int to) {
        double length = 0;
        for (int i = from; i < to; i++) {
            length += distance(path.get(i).pos(), path.get(i + 1).pos());
        }
        return length;
    }

    private static double distance(Pos a, Pos b) {
        return Math.hypot(a.x() - b.x(), a.z() - b.z());
    }

    /** Puts the boat on the water a little ahead of the player. */
    private int launch(Minecraft client, LocalPlayer player, int index, WorldView view) {
        Walker.halt(client);
        Options keys = client.options;
        int slot = slot(player);
        if (ticks > LAUNCH_TICKS || slot < 0) {
            giveUp("couldn't put it on the water");
            return index;
        }
        Pos spot = null;
        for (int i = index; i <= Math.min(index + 6, last) && spot == null; i++) {
            double distance = Walker.flatDistance(player, steps.get(i).pos());
            if (distance > NEAREST && distance < FURTHEST && isOpen(view, steps.get(i).pos())) {
                spot = steps.get(i).pos();
            }
        }
        Walker.press(keys.keyJump, player.isInWater());
        if (spot == null) {
            Pos next = steps.get(Math.min(index + 1, steps.size() - 1)).pos();
            Walker.steer(keys, player, next.x() + 0.5, next.z() + 0.5);
            return Walker.flatDistance(player, next) < 0.5 ? Math.min(index + 1, last) : index;
        }
        Tools.hold(client, slot);
        Vec3 point = new Vec3(spot.x() + 0.5, spot.y() + 0.88, spot.z() + 0.5);
        if (player.isUnderWater() || player.isSwimming() || player.getEyeY() < point.y + 0.2
                || !isBoat(player.getMainHandItem()) || ticks % 5 != 0) {
            return index;
        }
        Walker.face(player, point);
        kind = player.getMainHandItem().copyWithCount(1);
        carried = count(player);
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        enter(Stage.BOARD);
        return index;
    }

    private int board(Minecraft client, LocalPlayer player, int index) {
        Walker.halt(client);
        Walker.press(client.options.keyJump, player.isInWater());
        if (isRiding(player)) {
            enter(Stage.ROW);
            return index;
        }
        if (ticks == 1) {
            boat = null;
        }
        if (boat == null || !boat.isAlive()) {
            boat = player.level().getEntitiesOfClass(AbstractBoat.class, player.getBoundingBox().inflate(SEARCH_RADIUS),
                            b -> b.isAlive() && b.getPassengers().isEmpty() && b.tickCount <= ticks + 5)
                    .stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
            mine = boat == null ? -1 : boat.getId();
        }
        if (ticks > BOARD_TICKS) {
            if (boat != null || ++tries >= TRIES) {
                giveUp("couldn't get in");
            } else {
                enter(Stage.LAUNCH);
            }
            return index;
        }
        if (boat == null) {
            return index;
        }
        if (!player.isWithinEntityInteractionRange(boat, 0)) {
            Walker.steer(client.options, player, boat.getX(), boat.getZ());
        } else if (ticks % 4 == 0 && !player.isShiftKeyDown()) {
            Walker.face(player, boat.position().add(0, 0.3, 0));
            client.gameMode.interact(player, boat, new EntityHitResult(boat, boat.position().add(0, 0.3, 0)), InteractionHand.MAIN_HAND);
        }
        return index;
    }

    /** @param more whether the path goes on over water after the crossing, or stops short of the target there */
    private int row(Minecraft client, LocalPlayer player, int index, WorldView view, boolean more) {
        boat = (AbstractBoat) player.getVehicle();
        // The step that is nearest now, but not one that the path only comes back to later.
        double nearest = Walker.flatDistance(player, steps.get(index).pos());
        for (int i = index + 1; i <= Math.min(index + 6, last); i++) {
            double distance = Walker.flatDistance(player, steps.get(i).pos());
            if (distance <= nearest) {
                nearest = distance;
                index = i;
            }
        }
        double speed = Math.hypot(boat.getX() - boat.xo, boat.getZ() - boat.zo);
        slow = speed < SLOW ? slow + 1 : 0;
        Pos end = steps.get(last).pos();
        double left = Walker.flatDistance(player, end);
        if (left < 1.2 || index >= last - 1 && slow > 3 || slow > STUCK_TICKS || ticks > 40 && index >= last && speed < 0.1) {
            if (slow > STUCK_TICKS && index < last - 3) {
                PathwalkerClient.LOGGER.info("The boat is stuck at {}", boat.position());
                givenUp = true;
            }
            leave(player);
            return index;
        }
        if (aim <= index || --aimWait <= 0) {
            aim = aim(player, index, view);
            aimWait = LOOK_EVERY;
        }
        Pos to = steps.get(aim).pos();
        float yaw = Walker.angles(player.position(), new Vec3(to.x() + 0.5, player.getY(), to.z() + 0.5))[0];
        float turned = Mth.wrapDegrees(boat.getYRot() - boat.yRotO);
        float off = Mth.wrapDegrees(yaw - boat.getYRot());
        double rest = off - turned * COASTING;
        Options keys = client.options;
        Walker.halt(client);
        Walker.turn(player, yaw, 12);
        Walker.press(keys.keyRight, rest > 4);
        Walker.press(keys.keyLeft, rest < -4);
        // Against the bank it can go at full speed, which is a good way to stop.
        boolean brake = more && last == steps.size() - 1 && left < speed * COASTING;
        Walker.press(keys.keyUp, Math.abs(off) < 50 && !brake);
        return index;
    }

    /** The furthest step that the boat can go to in a straight line. */
    private int aim(LocalPlayer player, int index, WorldView view) {
        for (int i = Math.min(index + LOOK_AHEAD, last); i > index + 1; i -= i > index + 8 ? 4 : 1) {
            Pos to = steps.get(i).pos();
            double dx = to.x() + 0.5 - player.getX(), dz = to.z() + 0.5 - player.getZ();
            int samples = (int) Math.ceil(Math.hypot(dx, dz));
            boolean open = true;
            for (int s = 1; s <= samples && open; s++) {
                open = Search.isOpenWater(view, Mth.floor(player.getX() + dx * s / samples), to.y(), Mth.floor(player.getZ() + dz * s / samples));
            }
            if (open) {
                return i;
            }
        }
        return Math.min(index + 1, last);
    }

    private void leave(LocalPlayer player) {
        boat = (AbstractBoat) player.getVehicle();
        enter(Stage.LEAVE);
    }

    private void getOut(Minecraft client, LocalPlayer player) {
        Walker.halt(client);
        ticks++;
        if (!player.isPassenger()) {
            if (boat != null && boat.getId() == mine) {
                enter(Stage.PACK);
            } else {
                done();
            }
            return;
        }
        // The game puts the player down on the side that they look to, if there is ground.
        if (!steps.isEmpty()) {
            Pos on = steps.get(Math.min(last + 2, steps.size() - 1)).pos();
            if (Walker.flatDistance(player, on) > 0.5) {
                Walker.turn(player, Walker.angles(player.position(), new Vec3(on.x() + 0.5, player.getY(), on.z() + 0.5))[0], 12);
            }
        }
        Walker.press(client.options.keyShift, ticks % LEAVE_TICKS > 2);
    }

    /** Hits the boat until it turns into an item. */
    private boolean pack(Minecraft client, LocalPlayer player) {
        Walker.halt(client);
        Walker.press(client.options.keyJump, player.isInWater());
        ticks++;
        if (boat == null || !boat.isAlive()) {
            mine = -1;
            enter(Stage.COLLECT);
            return true;
        }
        if (ticks > PACK_TICKS || !boat.getPassengers().isEmpty()) {
            PathwalkerClient.LOGGER.info("Left the boat behind at {}", boat.position());
            done();
            return false;
        }
        if (!player.isWithinEntityInteractionRange(boat, 0)) {
            Walker.steer(client.options, player, boat.getX(), boat.getZ());
            return true;
        }
        int weapon = Tools.weapon(player, true);
        if (weapon >= 0) {
            Tools.hold(client, weapon);
        }
        Walker.face(player, boat.position().add(0, 0.3, 0));
        if (player.getAttackStrengthScale(0) >= 1) {
            client.gameMode.attack(player, boat);
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
            player.connection.send(ServerboundPunchPacket.INSTANCE);
        }
        return true;
    }

    private boolean collect(Minecraft client, LocalPlayer player, WorldView view) {
        Walker.halt(client);
        Walker.press(client.options.keyJump, player.isInWater());
        ticks++;
        if (player.getAbilities().instabuild || count(player) >= carried || ticks > COLLECT_TICKS) {
            if (!player.getAbilities().instabuild && count(player) < carried) {
                PathwalkerClient.LOGGER.info("Couldn't pick up the boat at {}", player.position());
            }
            done();
            return false;
        }
        ItemEntity item = player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(SEARCH_RADIUS),
                        e -> e.isAlive() && e.getItem().is(kind.getItem()))
                .stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
        if (item != null && Math.hypot(item.getX() - player.getX(), item.getZ() - player.getZ()) > 0.8
                && !view.now(Mth.floor(item.getX()), Mth.floor(item.getY()), Mth.floor(item.getZ())).danger()) {
            Walker.steer(client.options, player, item.getX(), item.getZ());
        }
        return true;
    }

    private void done() {
        mine = -1;
        steps = List.of();
        stage = Stage.NONE;
        done = true;
    }
}
