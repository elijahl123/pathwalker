package pathwalker;

import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import pathwalker.core.Flight;
import pathwalker.core.Flight.Glider;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/**
 * Covers most of a long way in the air: puts on an elytra that the player carries, takes off with firework rockets,
 * glides to a good place near the goal, and puts the chestplate back on.
 */
final class Gliding {
    private enum Stage { NONE, STAND, JUMP, RISE, FLY, LAND, CHANGE }

    private static final int STORAGE_SLOTS = 36;
    /** The number of the chest armor slot in the inventory menu. */
    private static final int CHEST = 6;
    /** Below this distance, walking is about as quick and costs no rockets. */
    private static final int WORTH_FLYING = 150;
    /** One to take off and one to spare. */
    private static final int FEWEST_ROCKETS = 2;
    /** An elytra loses one use each second. */
    private static final int ENOUGH_USES = 40;
    private static final int LAST_USES = 12;
    private static final int TRIES = 3;
    private static final int LOOK_EVERY = 10;
    private static final double TURN = 8;
    /** Turning faster makes a glider sink faster. */
    private static final double SOFT_TURN = 5;

    private static final int JUMP_TICKS = 5;
    /** In creative mode, the second jump starts to fly in another way, which the walker ends, so there is a third. */
    private static final int CREATIVE_JUMP_TICKS = 3;
    private static final int TAKE_OFF_TICKS = 25;
    /** How high the player is at the top of a jump. */
    private static final double HOP = 1.2;
    private static final int[] TURNS = {0, 20, -20, 45, -45, 75, -75, 105, -105, 140, -140, 180};
    private static final int[] RISES = {-50, -65, -78, -88};

    private static final int VIEW = 160;
    private static final int VIEW_STEP = 8;
    private static final int WIDTH = 6;
    /** How far to stay above everything that is on the way. */
    private static final int CLEARANCE = 20;
    private static final int LOW_CLEARANCE = 9;
    /** How much higher than needed to climb each time. */
    private static final int RESERVE = 25;
    /** This much of the way has to be loaded to fly on. */
    private static final int CLEAR_VIEW = 56;
    private static final int HOLDING_TICKS = 1200;
    private static final int CHECKED_TICKS = 40;
    private static final double SLOW = 1.05;
    /** How many blocks a rocket is good for at the higher speed. */
    private static final int ROCKET_RANGE = 180;
    /** How far a glider surely gets for each block of height. */
    private static final double RATIO = 7;

    private static final int SITE_DISTANCE = 128;
    private static final int SITE_RADIUS = 48;
    private static final int SITE_STEP = 3;
    private static final int NEAR = 4;
    private static final int ABOVE = 12;
    private static final int HIGH = 16;
    private static final int LANDING_TICKS = 600;
    private static final double[] DROPS = {-85, -70, -55};
    private static final int CHANGE_TICKS = 60;
    /** The player may brush the ground just when the rocket begins to push. */
    private static final int FOOTING = 8;
    private static final double STILL = 0.0004;
    private static final int STAND_TICKS = 12;
    /** How long a rocket may take to begin to push. */
    private static final int LAG = 3;

    /** Where to come down. */
    private record Site(int x, int y, int z) { }

    private Stage stage = Stage.NONE;
    private int ticks;
    private int tries;
    private int wait;
    private boolean givenUp;
    private boolean done;
    /** Whether to come down as soon as possible. */
    private boolean weak;
    private double yaw;
    private double pitch;
    /** For how many ticks the last rocket goes on at least. */
    private int burning;
    private boolean climbing;
    private int holding;
    /** For the log: ticks in the air, those of them spent waiting for chunks, and landing. */
    private int flown;
    private int waited;
    private int landing;
    private Site site;
    /** Whether the elytra was put on here, with what in its place, and the slot that is in now. */
    private boolean changed;
    private ItemStack replaced = ItemStack.EMPTY;
    private int replacedSlot;

    /** Whether the player is in the air, where nothing else may interfere. */
    boolean isAirborne() {
        return stage == Stage.JUMP || stage == Stage.RISE || stage == Stage.FLY || stage == Stage.LAND;
    }

    /** For a new trip. */
    void reset() {
        givenUp = false;
        tries = 0;
        wait = 0;
        site = null;
        holding = 0;
    }

    /** The player takes over. The chestplate is not forgotten. */
    void stop() {
        stage = Stage.NONE;
        weak = false;
        done = false;
        reset();
    }

    /** Comes down as soon as possible. */
    void hurry() {
        weak = true;
    }

    /** Whether the player has just come down and needs a path from there. Only true once. */
    boolean isDone() {
        boolean was = done;
        done = false;
        return was;
    }

    /** Whether the player had to come down for being hurt. Only true once. */
    boolean wasHurried() {
        boolean was = weak;
        weak = false;
        return was;
    }

    /** Whether flying makes sense on this trip, as soon as there is room to take off. */
    boolean isWanted(LocalPlayer player, Goal goal) {
        Level level = player.level();
        if (givenUp || level.dimensionType().hasCeiling() || level.dimension() == Level.END || player.isPassenger()
                || player.containerMenu != player.inventoryMenu || player.hasEffect(MobEffects.LEVITATION)
                || !player.getAbilities().mayBuild) {
            return false;
        }
        Pos from = Walker.feet(player), to = goal.place(from);
        return Math.hypot(to.x() - from.x(), to.z() - from.z()) >= WORTH_FLYING && rockets(player) >= FEWEST_ROCKETS
                && (uses(worn(player)) >= ENOUGH_USES || elytra(player) >= 0 && canTakeOff(player));
    }

    private static ItemStack worn(LocalPlayer player) {
        return player.getItemBySlot(EquipmentSlot.CHEST);
    }

    /** Whether the player can take off what they wear, which a curse may forbid. */
    private static boolean canTakeOff(LocalPlayer player) {
        return worn(player).isEmpty() || player.inventoryMenu.getSlot(CHEST).mayPickup(player);
    }

    /** For how many seconds this can be used to glide. */
    private static int uses(ItemStack stack) {
        if (!LivingEntity.canGlideUsing(stack, EquipmentSlot.CHEST)) {
            return 0;
        }
        return stack.isDamageableItem() ? stack.getMaxDamage() - stack.getDamageValue() - 1 : Integer.MAX_VALUE;
    }

    /** Where the player carries the elytra that lasts longest, or -1. */
    private static int elytra(LocalPlayer player) {
        int best = -1, most = ENOUGH_USES - 1;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            int uses = uses(stack);
            if (uses > most && !Walker.isCargo(player, stack)) {
                best = slot;
                most = uses;
            }
        }
        return best;
    }

    /** Rockets with stars explode and hurt whoever flies with them. */
    private static boolean isRocket(ItemStack stack) {
        Fireworks fireworks = stack.get(DataComponents.FIREWORKS);
        return stack.is(Items.FIREWORK_ROCKET) && (fireworks == null || fireworks.explosions().isEmpty());
    }

    private static int find(LocalPlayer player, Predicate<ItemStack> kind) {
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            if (kind.test(player.getInventory().getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static int rockets(LocalPlayer player) {
        int count = 0;
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            count += isRocket(stack) && !Walker.isCargo(player, stack) ? stack.getCount() : 0;
        }
        return count;
    }

    private static int burnTicks(ItemStack rocket) {
        Fireworks fireworks = rocket.get(DataComponents.FIREWORKS);
        return 10 * (1 + (fireworks == null ? 0 : fireworks.flightDuration()));
    }

    /** Takes off if there is room for that here. True when that has begun. */
    boolean takeOff(Minecraft client, LocalPlayer player, Goal goal) {
        if (!player.onGround() || player.isInWater() || --wait > 0) {
            return false;
        }
        wait = LOOK_EVERY;
        if (wayUp(player, goal) == null) {
            return false;
        }
        enter(Stage.STAND);
        return true;
    }

    /** Waits until the player has come to a halt, since even a little speed leads to another place. */
    private void stand(Minecraft client, LocalPlayer player, Goal goal) {
        if (ticks < STAND_TICKS && player.getDeltaMovement().horizontalDistanceSqr() > STILL) {
            Walker.press(client.options.keyShift, player.onGround());
            return;
        }
        double[] way = goal == null || !player.onGround() ? null : wayUp(player, goal);
        if (way == null) {
            stage = Stage.NONE;
            return;
        }
        if (uses(worn(player)) < ENOUGH_USES) {
            putOn(client, player, elytra(player));
        }
        yaw = way[0];
        pitch = way[1];
        site = null;
        holding = 0;
        weak = false;
        enter(Stage.JUMP);
        Status.progress(client, "Flying with your elytra");
        PathwalkerClient.LOGGER.info("Taking off at {} with {} rockets, yaw {}, pitch {}, to {}", player.position(), rockets(player),
                Math.round(yaw), Math.round(pitch), goal.place(Walker.feet(player)));
    }

    /** A direction in which nothing is in the way of taking off, as near as possible to the wanted one, or null. */
    private double[] wayUp(LocalPlayer player, Goal goal) {
        Pos to = goal.place(Walker.feet(player));
        double wanted = Flight.yaw(to.x() + 0.5 - player.getX(), to.z() + 0.5 - player.getZ());
        Level level = player.level();
        for (double h = 0.4; h <= HOP + 0.1; h += 0.4) {
            if (!free(level, player.getX(), player.getY() + h, player.getZ(), 0.3, 1.8)) {
                return null;
            }
        }
        int burn = burnTicks(player.getInventory().getItem(find(player, Gliding::isRocket)));
        for (int up : RISES) {
            for (int turn : TURNS) {
                Glider g = new Glider(player.getX(), player.getY() + HOP - 0.2, player.getZ(), 0, 0, 0, wanted + turn, up);
                Glider late = Flight.fly(g, wide(level, 0.6, 1.8), (at, i) -> { }, 0, LAG);
                Glider end = rising(wide(level, 0.6, 1.8), g, burn);
                if (end.end == Flight.End.FLYING && end.y > highest(level, end.x, end.z, WIDTH) + 3
                        && late.end == Flight.End.FLYING && rising(wide(level, 0.6, 1.8), late, burn).end == Flight.End.FLYING) {
                    return new double[] {wanted + turn, up};
                }
            }
        }
        return null;
    }

    /** Where a rocket leads when looking the same way all the time. */
    private static Glider rising(Flight.Air air, Glider from, int burn) {
        return Flight.fly(from, air, (at, i) -> { }, burn, burn + 8);
    }

    private void enter(Stage next) {
        stage = next;
        ticks = 0;
    }

    /** Call every tick of a trip. True while flying, or changing clothes after that. */
    boolean work(Minecraft client, LocalPlayer player, Goal goal, boolean allowed) {
        if (stage == Stage.NONE) {
            if (!player.isFallFlying() || hasLanded(player)) {
                takeBack(client, player);
                return false;
            }
            // The player was gliding already when the trip began.
            site = null;
            holding = 0;
            climbing = false;
            burning = 0;
            yaw = player.getYRot();
            pitch = player.getXRot();
            enter(Stage.FLY);
        }
        ticks++;
        burning = Math.max(0, burning - 1);
        Walker.halt(client);
        Walker.press(client.options.keyAttack, false);
        switch (stage) {
            case STAND -> stand(client, player, goal);
            case JUMP -> jump(client, player);
            case RISE -> rise(player);
            case FLY, LAND -> fly(client, player, goal, allowed);
            case CHANGE -> {
                if (slippedOff(client, player)) {
                    break;
                }
                // Not to slide off a tree.
                Walker.press(client.options.keyShift, player.onGround());
                boolean still = ticks > 3 && burning == 0 && (player.isInWater() || player.onGround()
                        && player.getDeltaMovement().horizontalDistanceSqr() < STILL);
                if (ticks > CHANGE_TICKS || still && (!changed || takeBack(client, player))) {
                    Walker.halt(client);
                    stage = Stage.NONE;
                    site = null;
                    done = true;
                }
            }
            default -> { }
        }
        return true;
    }

    private void look(LocalPlayer player) {
        player.setYRot(player.getYRot() + (float) Flight.difference(yaw, player.getYRot()));
        player.setXRot((float) Math.clamp(pitch, -90, 90));
    }

    private void jump(Minecraft client, LocalPlayer player) {
        look(player);
        Tools.hold(client, find(player, Gliding::isRocket));
        int second = player.getAbilities().mayfly ? CREATIVE_JUMP_TICKS : JUMP_TICKS;
        if (player.isFallFlying()) {
            if (fire(client, player)) {
                climbing = true;
                enter(Stage.RISE);
            }
        } else if (ticks > TAKE_OFF_TICKS || ticks > second + 2 && player.onGround()) {
            PathwalkerClient.LOGGER.info("Couldn't take off at {}", player.position());
            givenUp = ++tries >= TRIES;
            enter(Stage.CHANGE);
        } else {
            Walker.press(client.options.keyJump, ticks == 1 || ticks > second && ticks % 2 == second % 2);
        }
    }

    private boolean fire(Minecraft client, LocalPlayer player) {
        int slot = find(player, Gliding::isRocket);
        if (slot < 0 || !player.isFallFlying()) {
            return false;
        }
        Tools.hold(client, slot);
        ItemStack rocket = player.getMainHandItem();
        if (!isRocket(rocket)) {
            return false;
        }
        burning = burnTicks(rocket) + 6;
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        return true;
    }

    private void rise(LocalPlayer player) {
        Level level = player.level();
        if (rising(open(level), glider(player, yaw, pitch), burning).end != Flight.End.FLYING) {
            // Not quite where it was meant to go.
            double[] before = {yaw, pitch};
            search:
            for (int up : RISES) {
                for (int turn : TURNS) {
                    if (rising(wide(level, 0.45, 0.8), glider(player, before[0] + turn, up), burning).end == Flight.End.FLYING) {
                        yaw = before[0] + turn;
                        pitch = up;
                        PathwalkerClient.LOGGER.info("Turned to yaw {}, pitch {} at {}", Math.round(yaw), up, player.position());
                        break search;
                    }
                }
            }
        }
        look(player);
        if (ticks > FOOTING && hasLanded(player)) {
            land(player);
        } else if (burning <= 6) {
            enter(Stage.FLY);
        }
    }

    private static Glider glider(LocalPlayer player, double yaw, double pitch) {
        return new Glider(player.getX(), player.getY(), player.getZ(), player.getDeltaMovement().x,
                player.getDeltaMovement().y, player.getDeltaMovement().z, yaw, pitch);
    }

    private static boolean hasLanded(LocalPlayer player) {
        return player.onGround() || player.isInWater() || !player.isFallFlying() && player.onClimbable();
    }

    private void land(LocalPlayer player) {
        PathwalkerClient.LOGGER.info("Came down at {} with {} health and {} rockets left, aimed for {}", player.position(),
                player.getHealth(), rockets(player), site);
        PathwalkerClient.LOGGER.info("In the air for {} ticks, waited for {} of them, landed for {}", flown, waited, landing);
        flown = 0;
        waited = 0;
        landing = 0;
        enter(Stage.CHANGE);
        enter(Stage.CHANGE);
    }

    /** Glides on when the player only touched something, such as the edge of a treetop, and falls again. */
    private boolean slippedOff(Minecraft client, LocalPlayer player) {
        if (hasLanded(player) || uses(worn(player)) == 0) {
            return false;
        }
        if (player.isFallFlying()) {
            enter(Stage.FLY);
        } else {
            Walker.press(client.options.keyJump, ticks % 2 == 0);
        }
        return true;
    }

    private void fly(Minecraft client, LocalPlayer player, Goal goal, boolean allowed) {
        if (hasLanded(player) || !player.isFallFlying() && ticks > 5) {
            land(player);
            return;
        }
        Level level = player.level();
        Glider me = glider(player, player.getYRot(), player.getXRot());
        flown++;
        waited += holding > 0 ? 1 : 0;
        landing += stage == Stage.LAND ? 1 : 0;
        Pos to = goal == null ? Walker.feet(player) : goal.place(Walker.feet(player));
        boolean ending = weak || !allowed || goal == null || uses(worn(player)) <= LAST_USES || rockets(player) == 0;
        double left = Math.hypot(to.x() + 0.5 - me.x, to.z() + 0.5 - me.z);
        if (site == null && left < SITE_DISTANCE && top(level, to.x(), to.z()) != Integer.MIN_VALUE) {
            site = findSite(level, to.x(), to.z(), to);
        }
        if (stage == Stage.LAND || site != null && isTimeToLand(level, me)) {
            if (stage != Stage.LAND) {
                enter(Stage.LAND);
                PathwalkerClient.LOGGER.info("Landing from {} at {}", player.position(), site);
            }
            descend(level, me);
        } else {
            cruise(client, player, level, me, to, ending);
        }
        look(player);
    }

    /** Whether slowing down now leads to the place to land. */
    private boolean isTimeToLand(Level level, Glider me) {
        double distance = Math.hypot(site.x + 0.5 - me.x, site.z + 0.5 - me.z);
        if (distance < NEAR * 2) {
            return true;
        }
        if (distance > SITE_DISTANCE || ticks % 2 != 0) {
            return false;
        }
        Glider end = Flight.fly(me, open(level), Flight.landing(site.x + 0.5, site.z + 0.5, SOFT_TURN), burning, LANDING_TICKS);
        return end.end == Flight.End.LANDED && Math.hypot(site.x + 0.5 - end.x, site.z + 0.5 - end.z) <= NEAR;
    }

    private void descend(Level level, Glider me) {
        Flight.Pilot pilot = Flight.landing(site.x + 0.5, site.z + 0.5, SOFT_TURN);
        if (me.y - site.y > HIGH) {
            for (double drop : DROPS) {
                Flight.Pilot fast = Flight.towards(site.x + 0.5, site.z + 0.5, drop, SOFT_TURN);
                Flight.Pilot slow = Flight.landing(site.x + 0.5, site.z + 0.5, SOFT_TURN);
                Glider end = Flight.fly(me, open(level), (g, i) -> (i < 10 ? fast : slow).steer(g, i), burning, LANDING_TICKS);
                if (end.end == Flight.End.LANDED && end.fallen < 2 && Math.hypot(site.x + 0.5 - end.x, site.z + 0.5 - end.z) <= NEAR * 1.5) {
                    pilot = fast;
                    break;
                }
            }
        }
        pilot.steer(me, 0);
        yaw = me.yaw;
        pitch = me.pitch;
    }

    /** @param ending whether to come down here instead of at the goal */
    private void cruise(Minecraft client, LocalPlayer player, Level level, Glider me, Pos to, boolean ending) {
        double tx = site == null ? to.x() + 0.5 : site.x + 0.5, tz = site == null ? to.z() + 0.5 : site.z + 0.5;
        double left = Math.hypot(tx - me.x, tz - me.z);
        double heading = Flight.yaw(tx - me.x, tz - me.z);
        double dx = -Math.sin(Math.toRadians(heading)), dz = Math.cos(Math.toRadians(heading));
        double floor = highest(level, me.x, me.z, WIDTH) + LOW_CLEARANCE, slope = 0;
        int seen = 0;
        for (int s = VIEW_STEP; s <= Math.min(VIEW, left - ABOVE); s += VIEW_STEP) {
            int top = Integer.MIN_VALUE;
            boolean loaded = true;
            for (int side = -WIDTH; side <= WIDTH; side += WIDTH) {
                int height = top(level, Mth.floor(me.x + dx * s + dz * side), Mth.floor(me.z + dz * s - dx * side));
                loaded &= height != Integer.MIN_VALUE;
                top = Math.max(top, height);
            }
            if (!loaded) {
                break;
            }
            seen = s;
            double safe = top + (site != null && left - s < 64 ? LOW_CLEARANCE : CLEARANCE);
            floor = Math.max(floor, safe);
            slope = Math.max(slope, (safe - me.y) / Math.max(1, s - VIEW_STEP));
        }
        if (site != null) {
            floor = Math.max(floor, site.y + ABOVE + (left - 2 * ABOVE) / RATIO);
        }
        boolean blind = seen < CLEAR_VIEW && left - ABOVE > seen + VIEW_STEP;
        holding = blind ? holding + 1 : 0;
        ending |= holding > HOLDING_TICKS;
        int rockets = rockets(player);
        if (ending && site == null && (me.y < floor + RESERVE || weak || blind)) {
            double ahead = Math.min(40, me.y - top(level, Mth.floor(me.x), Mth.floor(me.z)));
            site = findSite(level, Mth.floor(me.x + dx * ahead), Mth.floor(me.z + dz * ahead), to);
        }
        if (me.y < floor) {
            climbing = true;
        } else if (me.y > floor + (site == null ? RESERVE : 2)) {
            climbing = false;
        }
        boolean mayFire = climbing && rockets > 0 && burning == 0 && Math.hypot(me.speed(), me.vy) < SLOW;
        double lean, turn = heading;
        if (climbing && (rockets > 0 || burning > 0)) {
            lean = -Math.clamp(Math.toDegrees(Math.atan(slope)) + 15, 40, 75);
        } else if (blind) {
            turn = me.yaw + 4;
            lean = -10;
        } else {
            double spare = me.y - floor;
            boolean plenty = (long) rockets * ROCKET_RANGE > left * 1.3;
            lean = site != null ? spare > left / 3 ? 55 : spare > left / 5 ? 40 : spare > left / 9 ? 30 : 5
                    : spare > left / 5 ? 40 : plenty && spare > 10 ? 25 : 6;
        }
        if (!isSafe(level, me, turn, lean, mayFire ? burning + 20 : burning)) {
            boolean found = false;
            boolean boost = rockets > 0 && burning < 5;
            for (int up : new int[] {-40, -65}) {
                for (int side : TURNS) {
                    if (!found && isSafe(level, me, heading + side, up, boost ? 20 : burning)) {
                        found = true;
                        turn = heading + side;
                        lean = up;
                    }
                }
            }
            if (found) {
                mayFire = boost && burning == 0;
            } else {
                // Slowly enough that running into something does no harm.
                lean = Flight.PARACHUTE;
                mayFire = false;
            }
        }
        Flight.straight(turn, lean, TURN).steer(me, 0);
        yaw = me.yaw;
        pitch = me.pitch;
        if (mayFire && me.pitch < -25) {
            fire(client, player);
        }
    }

    private static boolean isSafe(Level level, Glider me, double yaw, double pitch, int rocket) {
        return Flight.fly(me, roomy(level), Flight.straight(yaw, pitch, TURN), rocket, CHECKED_TICKS).end == Flight.End.FLYING;
    }

    /** The best place to come down near here, for going on to the goal from there. */
    private static Site findSite(Level level, int x, int z, Pos goal) {
        Site best = null;
        double least = Double.POSITIVE_INFINITY;
        for (int dx = -SITE_RADIUS; dx <= SITE_RADIUS; dx += SITE_STEP) {
            for (int dz = -SITE_RADIUS; dz <= SITE_RADIUS; dz += SITE_STEP) {
                int sx = x + dx, sz = z + dz, y = top(level, sx, sz);
                double cost = y == Integer.MIN_VALUE ? least : Math.hypot(dx, dz) + 0.2 * Math.hypot(sx - goal.x(), sz - goal.z());
                if (cost < least) {
                    cost += trouble(level, sx, y, sz);
                    if (cost < least) {
                        least = cost;
                        best = new Site(sx, y, sz);
                    }
                }
            }
        }
        return best;
    }

    /** How bad a place is to land, in blocks of walking. */
    private static double trouble(Level level, int x, int y, int z) {
        double cost = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int height = top(level, x + dx, z + dz);
                if (height == Integer.MIN_VALUE || height <= level.getMinY()) {
                    return Double.POSITIVE_INFINITY;
                }
                BlockPos ground = new BlockPos(x + dx, height - 1, z + dz);
                BlockState state = level.getBlockState(ground), above = level.getBlockState(ground.above());
                if (state.getFluidState().is(FluidTags.LAVA) || WorldView.isDanger(state) || WorldView.isDanger(above)) {
                    return Double.POSITIVE_INFINITY;
                }
                cost += 2 * Math.min(8, Math.abs(height - y));
                cost += state.getFluidState().isEmpty() ? 0 : 2.5;
                cost += state.is(BlockTags.LEAVES) ? 5 : 0;
            }
        }
        // Trees and walls that a glider would run into before it gets here.
        for (int dx = -8; dx <= 8; dx += 2) {
            for (int dz = -8; dz <= 8; dz += 2) {
                int height = top(level, x + dx, z + dz);
                cost += height == Integer.MIN_VALUE ? 0 : (Math.max(Math.abs(dx), Math.abs(dz)) <= 6 ? 1.5 : 0.5) * Math.clamp(height - y - 1, 0, 6);
            }
        }
        int lowest = Integer.MAX_VALUE;
        for (int side = 0; side < 8; side++) {
            double angle = side * Math.PI / 4;
            int height = top(level, x + (int) Math.round(9 * Math.cos(angle)), z + (int) Math.round(9 * Math.sin(angle)));
            if (height != Integer.MIN_VALUE) {
                lowest = Math.min(lowest, height);
            }
        }
        // On a roof or a pillar.
        return lowest != Integer.MAX_VALUE && y - lowest > 3 ? cost + 40 : cost;
    }

    /** The lowest height above everything in a column, or the least number there is where nothing is loaded. */
    private static int top(Level level, int x, int z) {
        LevelChunk chunk = ((ClientLevel) level).getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk == null ? Integer.MIN_VALUE : chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15) + 1;
    }

    private static int highest(Level level, double x, double z, double radius) {
        int most = Integer.MIN_VALUE;
        double step = Math.min(1, radius);
        for (double dx = -radius; dx <= radius; dx += step) {
            for (double dz = -radius; dz <= radius; dz += step) {
                most = Math.max(most, top(level, Mth.floor(x + dx), Mth.floor(z + dz)));
            }
        }
        return most;
    }

    private static boolean free(Level level, double x, double y, double z, double radius, double height) {
        if (y >= highest(level, x, z, radius)) {
            return true;
        }
        AABB box = new AABB(x - radius, y, z - radius, x + radius, y + height, z + radius);
        return level.noCollision(box) && !level.containsAnyLiquid(box);
    }

    private static Flight.Air open(Level level) {
        return (x, y, z) -> free(level, x, y, z, 0.3, 0.6);
    }

    /** For taking off, which never goes exactly as planned. */
    private static Flight.Air wide(Level level, double radius, double height) {
        return (x, y, z) -> free(level, x, y, z, radius, height);
    }

    /** With some room to spare, for all but landing. */
    private static Flight.Air roomy(Level level) {
        return (x, y, z) -> y - 3 >= highest(level, x, z, 1.5);
    }

    private void putOn(Minecraft client, LocalPlayer player, int slot) {
        replaced = worn(player).copy();
        replacedSlot = slot;
        changed = true;
        exchange(client, player, slot);
    }

    /** Exchanges what is in a slot with what the player wears on their chest. */
    private static void exchange(Minecraft client, LocalPlayer player, int slot) {
        if (Inventory.isHotbarSlot(slot)) {
            Tools.swap(client, CHEST, slot);
            return;
        }
        int hotbar = player.getInventory().getSelectedSlot();
        Tools.swap(client, slot, hotbar);
        Tools.swap(client, CHEST, hotbar);
        Tools.swap(client, slot, hotbar);
    }

    /** Puts back on what the player wore before. Call until true, also after the player has taken over. */
    boolean takeBack(Minecraft client, LocalPlayer player) {
        if (!changed) {
            return true;
        }
        if (isAirborne() || !hasLanded(player) || player.containerMenu != player.inventoryMenu
                || !player.inventoryMenu.getCarried().isEmpty()) {
            return false;
        }
        Inventory inventory = player.getInventory();
        if (worn(player).has(DataComponents.GLIDER)) {
            Predicate<ItemStack> before = stack -> replaced.isEmpty() ? stack.isEmpty() : ItemStack.isSameItemSameComponents(stack, replaced);
            int slot = before.test(inventory.getItem(replacedSlot)) ? replacedSlot : find(player, before);
            if (slot >= 0) {
                exchange(client, player, slot);
            }
        }
        forget();
        return true;
    }

    /** Whether the player still has the elytra on that was put on here. */
    boolean isChanged() {
        return changed;
    }

    void forget() {
        changed = false;
        replaced = ItemStack.EMPTY;
    }
}
