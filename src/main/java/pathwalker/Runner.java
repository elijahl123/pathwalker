package pathwalker;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.Leap;
import pathwalker.core.Move;
import pathwalker.core.Pos;
import pathwalker.core.Skills;
import pathwalker.core.Step;

/** The fast ways to move: sprinting with jumps, leaping over gaps, and swimming at a sprint. */
final class Runner {
    private static final int LOOK_AHEAD = 20;
    private static final int[][] SIDES = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** Keys to hold in the air: forward for this many ticks, and then forward (1), nothing (0) or back (-1). */
    private static final int[][] FLIGHTS = {
        {99, 1}, {10, 0}, {7, 0}, {5, 0}, {3, 0}, {1, 0}, {0, 0}, {7, -1}, {5, -1}, {3, -1}, {1, -1}, {0, -1}};
    /** How far from the middle of a block a leap may land. */
    private static final double EDGE = 0.7;
    private static final int MAX_LEAP_TICKS = 80;
    /** Going up, a jump gains this much on top of the drop. */
    private static final double JUMP_HEIGHT = 1.25;
    /** Jumping twice within 7 ticks starts flying in creative mode. */
    private static final int CREATIVE_WAIT = 9;

    /**
     * A stretch with nothing to dig, open or leap over.
     *
     * @param index the step the player has got to
     * @param aim   the step to head straight for
     * @param last  where the stretch ends
     */
    record Run(int index, int aim, int last, boolean swim) { }

    /** A jump in progress. The leap is null when just running. */
    private record Flight(double dx, double dz, Leap leap) { }

    private final Walker walker;
    private Flight flight;
    private Leap leap;
    private int leapTicks;
    private int jumpWait;
    private boolean breathing;

    Runner(Walker walker) {
        this.walker = walker;
    }

    void reset() {
        flight = null;
        leap = null;
        breathing = false;
    }

    boolean flying() {
        return flight != null;
    }

    /** Works out how far the player can run or swim from here, or null when the next step is something else. */
    Run plan(LocalPlayer player, List<Step> steps, int index, WorldView view, ClientLevel level) {
        jumpWait = Math.max(0, jumpWait - 1);
        boolean swim = player.isInWater();
        int last = index;
        while (last + 1 < steps.size() && last - index < LOOK_AHEAD
                && easy(steps.get(last), steps.get(last + 1), view, swim)) {
            last++;
        }
        // Starting to swim takes a dive, so it needs some way to go and room below.
        boolean shallow = player.onGround() && !player.isUnderWater();
        if (last == index || swim && !player.isSwimming() && (shallow || last - index < 5)) {
            return null;
        }
        int aim = last;
        while (aim > index && !straight(player, steps, index, aim, view, swim)) {
            aim--;
        }
        if (aim > index) {
            // Cutting corners leaves the path itself, so count the distance to where it is joined again.
            double left = Walker.flatDistance(player, steps.get(aim).pos());
            while (index + 1 < aim && left < distance(steps.get(index + 1).pos(), steps.get(aim).pos()) + 0.3) {
                index++;
            }
        }
        if (!swim) {
            int inLine = inLine(player, steps, index, last);
            aim = Math.max(aim, inLine);
        }
        return aim > index ? new Run(index, aim, last, swim) : null;
    }

    private static boolean easy(Step from, Step to, WorldView view, boolean swim) {
        Move move = to.move();
        boolean flat = move == Move.WALK || move == Move.DIAGONAL;
        if (!flat && (swim || move != Move.UP && move != Move.DROP) || view.now(from.pos()).door()) {
            return false;
        }
        for (Pos p : to.clearance(from.pos())) {
            if (!view.now(p).passable()) {
                return false;
            }
        }
        return swim ? deep(view, to.pos()) : dry(view, to.pos());
    }

    private static boolean deep(WorldView view, Pos p) {
        return view.now(p).water()
                && (view.now(p.x(), p.y() - 1, p.z()).water() || view.now(p.x(), p.y() + 1, p.z()).water());
    }

    /** Ground to run on with nothing harmful around it. */
    private static boolean dry(WorldView view, Pos p) {
        if (view.now(p).water() || view.now(p).climbable() || view.now(p.x(), p.y() - 1, p.z()).top() <= 0) {
            return false;
        }
        for (int[] d : SIDES) {
            for (int h = -1; h <= 1; h++) {
                if (view.now(p.x() + d[0], p.y() + h, p.z() + d[1]).danger()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Whether the player can go to a step in one straight line at the same height. */
    private static boolean straight(LocalPlayer player, List<Step> steps, int index, int to, WorldView view,
                                    boolean swim) {
        int y = steps.get(index).pos().y();
        for (int i = index + 1; i <= to; i++) {
            if (steps.get(i).pos().y() != y) {
                return false;
            }
        }
        // Cutting a corner must not lead back to what the path goes round.
        double risk = view.risk(steps.get(index).pos());
        for (int i = index + 1; i <= to; i++) {
            risk = Math.max(risk, view.risk(steps.get(i).pos()));
        }
        Pos end = steps.get(to).pos();
        double dx = end.x() + 0.5 - player.getX(), dz = end.z() + 0.5 - player.getZ();
        int samples = (int) Math.ceil(Math.hypot(dx, dz) * 4);
        for (int i = 0; i <= samples; i++) {
            double x = player.getX() + dx * i / Math.max(1, samples), z = player.getZ() + dz * i / Math.max(1, samples);
            for (int corner = 0; corner < 4; corner++) {
                int cx = (int) Math.floor(x + (corner < 2 ? -0.32 : 0.32));
                int cz = (int) Math.floor(z + (corner % 2 == 0 ? -0.32 : 0.32));
                Cell feet = view.now(cx, y, cz), head = view.now(cx, y + 1, cz);
                if (!feet.passable() || feet.danger() || !head.passable() || head.danger()) {
                    return false;
                }
            }
            Pos middle = new Pos((int) Math.floor(x), y, (int) Math.floor(z));
            if (i > 0 && (!(swim ? deep(view, middle) : dry(view, middle)) || view.risk(middle) > risk + 0.3)) {
                return false;
            }
        }
        return true;
    }

    /** The furthest step in the direction of the next one, whatever the height, when the player is on that line. */
    private static int inLine(LocalPlayer player, List<Step> steps, int index, int last) {
        Pos a = steps.get(index).pos(), b = steps.get(index + 1).pos();
        int dx = b.x() - a.x(), dz = b.z() - a.z(), end = index + 1;
        while (end < last && steps.get(end + 1).pos().x() - steps.get(end).pos().x() == dx
                && steps.get(end + 1).pos().z() - steps.get(end).pos().z() == dz) {
            end++;
        }
        double off = Math.abs((player.getX() - a.x() - 0.5) * dz - (player.getZ() - a.z() - 0.5) * dx)
                / Math.hypot(dx, dz);
        return off < 0.3 ? end : index + 1;
    }

    private static double distance(Pos a, Pos b) {
        return Math.hypot(a.x() - b.x(), a.z() - b.z());
    }

    /** Keeps going through the air until landing. False when the player is not in the air. */
    boolean fly(Minecraft client, LocalPlayer player) {
        if (flight == null) {
            return false;
        }
        if (player.onGround() || player.isInWater() || player.onClimbable()) {
            flight = null;
            return false;
        }
        int keys = 1;
        if (flight.leap != null) {
            int[] best = FLIGHTS[0];
            double least = Double.POSITIVE_INFINITY;
            for (int[] way : FLIGHTS) {
                Motion m = new Motion(player);
                boolean lands = m.fly(way[0], way[1], flight.dx, flight.dz, flight.leap.to().y());
                double miss = miss(m, flight.leap.to()) + (lands ? 0 : 10);
                if (miss < least) {
                    least = miss;
                    best = way;
                }
            }
            keys = best[0] > 0 ? 1 : best[1];
        }
        hold(client, player, flight.dx, flight.dz, keys, false);
        return true;
    }

    /** False when the ordinary careful way of moving fits better. */
    boolean run(Minecraft client, LocalPlayer player, List<Step> steps, int index, Run run, Skills skills) {
        Pos aim = steps.get(run.aim()).pos();
        double dx = aim.x() + 0.5 - player.getX(), dz = aim.z() + 0.5 - player.getZ(), left = Math.hypot(dx, dz);
        if (left < 0.3) {
            return false;
        }
        dx /= left;
        dz /= left;
        if (run.swim()) {
            swim(client, player, aim, dx, dz);
            return true;
        }
        if (!player.onGround()) {
            return false;
        }
        Move next = steps.get(index + 1).move();
        boolean stop = run.aim() == run.last();
        boolean ready = ahead(player, dx, dz) < 5 && !sneaking(client, player);
        double lowest = Math.min(player.getY(), steps.get(run.last()).pos().y());
        for (int i = index + 1; i < run.last(); i++) {
            lowest = Math.min(lowest, steps.get(i).pos().y());
        }
        // From right beside the end a jump leads past it, and the next one back again. Under low leaves even a short one does.
        if (ready && jumpWait == 0 && (!stop || left > 1)) {
            Motion m = new Motion(player);
            m.tick(1, true, dx, dz);
            if (m.fly(99, 1, dx, dz, Math.max(lowest, player.getY() - Math.max(0, skills.maxFall() - JUMP_HEIGHT))) && !m.bumped()
                    && lands(player, m, steps, index, run, left - (stop ? 0.6 : 0)) && m.settles(dx, dz)) {
                flight = new Flight(dx, dz, null);
                hold(client, player, dx, dz, 1, true);
                return true;
            }
        }
        if (next == Move.DROP) {
            Motion m = new Motion(player);
            for (int i = 0; i < 12 && m.ground(); i++) {
                m.tick(1, false, dx, dz);
            }
            if (!ready || m.ground() || !m.fly(99, 1, dx, dz, Math.max(lowest, player.getY() - skills.maxFall())) || m.bumped()
                    || !lands(player, m, steps, index, run, 0) || !m.settles(dx, dz)) {
                return false;
            }
            flight = new Flight(dx, dz, null);
            hold(client, player, dx, dz, 1, false);
            return true;
        }
        boolean up = next == Move.UP && player.getY() < steps.get(index + 1).pos().y() - 0.6
                && Walker.flatDistance(player, steps.get(index + 1).pos()) < 1.35 && ahead(player, dx, dz) < 25;
        if (up && jumpWait > 0) {
            return false;
        }
        boolean fast = !stop || left > 1;
        hold(client, player, dx, dz, 1, up || player.horizontalCollision && jumpWait == 0
                && !walker.view().now(steps.get(index + 1).pos().x(), steps.get(index + 1).pos().y() - 1, steps.get(index + 1).pos().z()).soft());
        Walker.press(client.options.keyUp, ahead(player, dx, dz) < 30);
        if (!fast) {
            Walker.press(client.options.keySprint, false);
            player.setSprinting(false);
        }
        return true;
    }

    /** Whether a flight ends on the path, or beside it on the straight line that is being run. */
    private static boolean lands(LocalPlayer player, Motion m, List<Step> steps, int index, Run run, double furthest) {
        long y = Math.round(m.y());
        if (Math.abs(m.y() - y) > 0.01) {
            return false;
        }
        Pos at = new Pos((int) Math.floor(m.x()), (int) y, (int) Math.floor(m.z()));
        boolean flat = steps.get(run.aim()).pos().y() == steps.get(index).pos().y() && y == steps.get(index).pos().y();
        double gone = Math.hypot(m.x() - player.getX(), m.z() - player.getZ());
        if (flat && gone <= furthest) {
            for (int i = index + 1; i <= run.aim(); i++) {
                if (steps.get(i).pos().y() != y) {
                    flat = false;
                }
            }
            if (flat) {
                return true;
            }
        }
        boolean last = run.aim() == run.last();
        for (int i = index + 1; i <= run.aim(); i++) {
            if (steps.get(i).pos().equals(at)) {
                return !last || i < run.aim() || miss(m, at) < 0.4;
            }
        }
        return false;
    }

    /** Leaps to a block over a gap, stepping back first when that is what it takes. */
    void leap(Minecraft client, LocalPlayer player, Leap wanted) {
        if (!wanted.equals(leap)) {
            leap = wanted;
            leapTicks = 0;
        }
        Pos from = wanted.from(), to = wanted.to();
        double dx = to.x() + 0.5 - player.getX(), dz = to.z() + 0.5 - player.getZ(), left = Math.hypot(dx, dz);
        if (!player.onGround() || left < 1) {
            // Just landed, or still coming down.
            Pos stand = left < 1 ? to : from;
            creep(client, player, stand.x() + 0.5, stand.z() + 0.5, false);
            return;
        }
        dx /= left;
        dz /= left;
        if (++leapTicks > MAX_LEAP_TICKS) {
            walker.refuse(client, player, wanted);
            return;
        }
        if (ahead(player, dx, dz) > 3) {
            creep(client, player, from.x() + 0.5, from.z() + 0.5, true);
            Walker.turn(player, yaw(dx, dz), 12);
            return;
        }
        if (sneaking(client, player)) {
            // Straighten up first: a sneaking player can't sprint.
            Walker.halt(client);
            return;
        }
        Motion run = new Motion(player);
        // The server doesn't notice a jump made just past the edge, and then takes the player to fall into lava below.
        boolean lateJump = !overDanger(walker.view(), wanted);
        double now = run.supported() || lateJump ? best(run, to, dx, dz) : Double.POSITIVE_INFINITY;
        double later = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 12 && later > EDGE; i++) {
            run.tick(1, false, dx, dz);
            if (!run.ground() || run.bumped() || !run.supported() && (now <= EDGE || !lateJump)) {
                break;
            }
            later = best(run, to, dx, dz);
        }
        if (jumpWait == 0 && now <= EDGE && now <= later + 0.05) {
            flight = new Flight(dx, dz, wanted);
            hold(client, player, dx, dz, 1, true);
        } else if (now <= EDGE || later <= EDGE) {
            hold(client, player, dx, dz, 1, false);
        } else {
            double tx = to.x() - from.x(), tz = to.z() - from.z(), length = Math.hypot(tx, tz);
            creep(client, player, from.x() + 0.5 - tx / length * 0.6, from.z() + 0.5 - tz / length * 0.6, true);
        }
    }

    private static boolean sneaking(Minecraft client, LocalPlayer player) {
        return client.options.keyShift.isDown() || player.isCrouching();
    }

    private static boolean overDanger(WorldView view, Leap leap) {
        Pos a = leap.from(), b = leap.to();
        int samples = (int) Math.ceil(distance(a, b) * 2);
        for (int i = 0; i <= samples; i++) {
            int x = (int) Math.floor(a.x() + 0.5 + (b.x() - a.x()) * (double) i / samples);
            int z = (int) Math.floor(a.z() + 0.5 + (b.z() - a.z()) * (double) i / samples);
            for (int below = 1; below <= 4; below++) {
                if (view.now(x, a.y() - below, z).danger()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** How far from the middle of the block the best jump from here lands. */
    private static double best(Motion start, Pos to, double dx, double dz) {
        double least = Double.POSITIVE_INFINITY;
        Motion up = start.copy();
        up.tick(1, true, dx, dz);
        for (int[] way : FLIGHTS) {
            Motion m = up.copy();
            if (m.fly(way[0], way[1], dx, dz, to.y()) && !m.bumped() && Math.abs(m.y() - to.y()) < 0.1
                    && miss(m, to) < least && m.stops(dx, dz)) {
                least = miss(m, to);
            }
        }
        return least;
    }

    private static double miss(Motion m, Pos to) {
        return Math.max(Math.abs(m.x() - to.x() - 0.5), Math.abs(m.z() - to.z() - 0.5));
    }

    private void swim(Minecraft client, LocalPlayer player, Pos aim, double dx, double dz) {
        Options keys = client.options;
        boolean surface = !Walker.wet(player.level(), aim.x(), aim.y() + 1, aim.z());
        breathing = surface && player.getAirSupply() < (breathing ? player.getMaxAirSupply() - 10 : 150);
        double depth = player.getY() - aim.y() - (surface ? 0 : 0.2);
        Walker.turn(player, yaw(dx, dz), (float) Math.clamp(depth * 50, -40, 40));
        Walker.halt(client);
        Walker.press(keys.keyUp, ahead(player, dx, dz) < 60);
        Walker.press(keys.keySprint, true);
        // The game only starts to swim with the head under water.
        Walker.press(keys.keyShift, !player.isSwimming() && !player.isUnderWater());
        Walker.press(keys.keyJump, player.isSwimming() && (breathing ? depth < 0.6 : depth < -0.8));
    }

    /** Small steps to a spot, optionally holding on to the edge. */
    private static void creep(Minecraft client, LocalPlayer player, double x, double z, boolean sneak) {
        Walker.halt(client);
        Walker.steer(client.options, player, x, z);
        Walker.press(client.options.keyShift, sneak);
        player.setSprinting(false);
    }

    private void hold(Minecraft client, LocalPlayer player, double dx, double dz, int forward, boolean jump) {
        Options keys = client.options;
        Walker.turn(player, yaw(dx, dz), 12);
        Walker.halt(client);
        Walker.press(keys.keyUp, forward > 0);
        Walker.press(keys.keyDown, forward < 0);
        Walker.press(keys.keySprint, forward > 0);
        Walker.press(keys.keyJump, jump);
        if (jump && player.getAbilities().mayfly) {
            jumpWait = CREATIVE_WAIT;
        }
    }

    private static float yaw(double dx, double dz) {
        return Walker.angles(Vec3.ZERO, new Vec3(dx, 0, dz))[0];
    }

    private static float ahead(LocalPlayer player, double dx, double dz) {
        return Walker.facing(player, player.getX() + dx * 10, player.getZ() + dz * 10);
    }
}
