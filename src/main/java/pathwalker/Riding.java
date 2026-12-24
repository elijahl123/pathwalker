package pathwalker;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Mount;
import pathwalker.core.Move;
import pathwalker.core.Pos;
import pathwalker.core.Ride;
import pathwalker.core.Step;

/** Takes the horse that the player sits on along a path, with the same keys the player would use. */
final class Riding {
    private enum Stage { GALLOP, CHARGE, FLY }

    /** How far to look ahead for a straight way, in steps. */
    private static final int LOOK_AHEAD = 14;
    private static final int LOOK_EVERY = 3;
    private static final int CHECKED = 6;
    /** How much weaker the horse is pushed to the side and backwards. */
    private static final double SIDEWAYS = 0.5;
    private static final double BACKWARDS = 0.25;
    /** Fast enough between obstacles on both sides. */
    private static final double CAREFUL = 0.35;
    private static final double THERE = 0.5;
    /** How exactly to stand before a jump, along its direction and to the side. */
    private static final double ALONG = 0.25;
    private static final double ACROSS = 0.2;
    /** Hilly ground can make a fall a bit deeper than planned. */
    private static final int SPARE_FALL = 1;
    private static final int STUCK_TICKS = 50;
    /** When to look for another way after ending up too far below the path. */
    private static final int FALLEN_TICKS = 5;
    private static final int FLY_TICKS = 100;

    private Stage stage = Stage.GALLOP;
    private int ticks;
    private int idle;
    private int aim = -1;
    private int aimWait;
    private Ride.Jump jump;
    private boolean trouble;
    /** How the keys pushed the horse in the last tick. This only has an effect in the next one. */
    private Vec3 pushed = Vec3.ZERO;

    /** The horse, donkey or mule that the player is in control of, or null. */
    static AbstractHorse horse(LocalPlayer player) {
        return player.getControlledVehicle() instanceof AbstractHorse horse && !(horse instanceof Camel) ? horse : null;
    }

    static Mount mount(LocalPlayer player) {
        AbstractHorse horse = horse(player);
        return horse == null ? null : new Mount(horse.getAttributeValue(Attributes.MOVEMENT_SPEED),
                horse.getAttributeValue(Attributes.JUMP_STRENGTH), horse.getJumpBoostPower(),
                Mth.floor(horse.getAttributeValue(Attributes.SAFE_FALL_DISTANCE)) - SPARE_FALL, horse.is(EntityTypeTags.CAN_FLOAT_WHILE_RIDDEN));
    }

    /** The path position of a horse. When it stands between two, one that has room for it. */
    static Pos at(AbstractHorse horse, WorldView view, Mount mount) {
        int y = Mth.floor(horse.getY() + (horse.isInWater() && !horse.onGround() ? 0.1 : 0.65));
        Ride ride = new Ride(view::now, mount);
        Pos best = new Pos((int) Math.round(horse.getX()) - 1, y, (int) Math.round(horse.getZ()) - 1);
        double nearest = Double.POSITIVE_INFINITY;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Pos p = new Pos((int) Math.round(horse.getX()) - 1 + dx, y, (int) Math.round(horse.getZ()) - 1 + dz);
                double distance = distance(horse, p);
                if (distance < nearest && distance < 1.2 && ride.canStand(p.x(), y, p.z())) {
                    nearest = distance;
                    best = p;
                }
            }
        }
        return best;
    }

    private static double distance(AbstractHorse horse, Pos p) {
        return Math.hypot(horse.getX() - p.x() - 1, horse.getZ() - p.z() - 1);
    }

    void reset() {
        stage = Stage.GALLOP;
        ticks = 0;
        idle = 0;
        aim = -1;
        jump = null;
        trouble = false;
        pushed = Vec3.ZERO;
    }

    /** Whether the horse is about to jump or in the air, which is no time for another path. */
    boolean isJumping() {
        return stage != Stage.GALLOP;
    }

    /** Whether something has gone wrong since this was last asked, so that a new path is needed. */
    boolean hadTrouble() {
        boolean had = trouble;
        trouble = false;
        return had;
    }

    /** For a new list of steps that goes on from the same place. */
    void changed() {
        aim = -1;
    }

    /**
     * Does what is needed in this tick.
     *
     * @param more whether the path stops short of the target, so that there is no need to slow down at its end
     * @return the step that the horse has got to
     */
    int follow(Minecraft client, LocalPlayer player, List<Step> steps, int index, WorldView view, Mount mount, boolean more) {
        AbstractHorse horse = horse(player);
        Walker.halt(client);
        Ride ride = new Ride(view::now, mount);
        if (stage == Stage.FLY) {
            return fly(client, player, horse, steps, index, mount);
        }
        if (stage == Stage.CHARGE) {
            return charge(client, player, horse, steps, index);
        }
        int before = index;
        index = advance(horse, steps, index);
        idle = index > before ? 0 : idle + 1;
        int last = steps.size() - 1;
        if (index == last) {
            return index;
        }
        for (int i = index + 1; i <= Math.min(index + CHECKED, last); i++) {
            Pos p = steps.get(i).pos();
            if (!ride.canStand(p.x(), p.y(), p.z())) {
                trouble = true;
                return index;
            }
        }
        if (idle > STUCK_TICKS || idle > FALLEN_TICKS && horse.onGround()
                && horse.getY() < Math.min(steps.get(index).pos().y(), steps.get(index + 1).pos().y()) - 1.2) {
            trouble = true;
            return index;
        }
        if (steps.get(index + 1).move() == Move.HURDLE && distance(horse, steps.get(index).pos()) < 1.2) {
            line(client, player, horse, steps, index, ride, mount);
            return index;
        }
        gallop(client, player, horse, steps, index, ride, mount, more);
        return index;
    }

    /** The step that is nearest now. A jump is only behind the horse once it has landed. */
    private static int advance(AbstractHorse horse, List<Step> steps, int index) {
        int last = steps.size() - 1, found = index;
        double nearest = distance(horse, steps.get(index).pos());
        for (int i = index + 1; i <= Math.min(index + LOOK_AHEAD, last) && steps.get(i).move() != Move.HURDLE; i++) {
            Pos p = steps.get(i).pos();
            double distance = distance(horse, p);
            if (distance <= nearest && Math.abs(horse.getY() - p.y()) < 1.6 && (i < last || distance < THERE)) {
                nearest = distance;
                found = i;
            }
        }
        return found;
    }

    private void gallop(Minecraft client, LocalPlayer player, AbstractHorse horse, List<Step> steps, int index, Ride ride,
            Mount mount, boolean more) {
        int last = index;
        while (last + 1 < steps.size() && last < index + LOOK_AHEAD && steps.get(last + 1).move() != Move.HURDLE) {
            last++;
        }
        if (aim <= index || aim > last || --aimWait <= 0) {
            aim = aim(horse, steps, index, last, ride);
            aimWait = LOOK_EVERY;
        }
        Pos to = steps.get(Math.max(aim, index)).pos();
        double distance = distance(horse, to), speed = horse.getDeltaMovement().horizontalDistance();
        float yaw = Walker.angles(horse.position(), new Vec3(to.x() + 1, horse.getY(), to.z() + 1))[0];
        Walker.turn(player, yaw, 12);
        float off = Math.abs(Mth.wrapDegrees(yaw - player.getYRot()));
        boolean stops = aim == last && (last == steps.size() - 1 ? !more : steps.get(last + 1).move() == Move.HURDLE);
        boolean narrow = aim <= index + 1 || !horse.isInWater() && slidesOff(horse, ride);
        double pulse = pulse(horse, mount);
        boolean go = off < 40 && !(stops && distance - coast(horse).horizontalDistance() < pulse / 2)
                && !(narrow && horse.onGround() && speed > CAREFUL * Mount.GRIP);
        Walker.press(client.options.keyUp, go);
        pushed = go ? player.getLookAngle().multiply(1, 0, 1).normalize().scale(push(horse, mount)) : Vec3.ZERO;
    }

    /** Whether the horse would come to rest over an edge or against something if the keys were let go now. */
    private boolean slidesOff(AbstractHorse horse, Ride ride) {
        Vec3 rest = horse.position().add(coast(horse));
        return ride.walk(rest.x, Mth.floor(horse.getY() + 0.65), rest.z) == Integer.MIN_VALUE;
    }

    /** The furthest step that the horse can go to in a straight line. */
    private static int aim(AbstractHorse horse, List<Step> steps, int index, int last, Ride ride) {
        for (int i = last; i > index + 1; i -= i > index + 6 ? 2 : 1) {
            Pos to = steps.get(i).pos();
            double dx = to.x() + 1 - horse.getX(), dz = to.z() + 1 - horse.getZ();
            int samples = (int) Math.ceil(Math.hypot(dx, dz) * 2);
            int y = Mth.floor(horse.getY() + 0.65);
            for (int s = 1; s <= samples && y != Integer.MIN_VALUE; s++) {
                y = ride.walk(horse.getX() + dx * s / samples, y, horse.getZ() + dz * s / samples);
            }
            if (y == to.y()) {
                return i;
            }
        }
        return Math.min(index + 1, last);
    }

    /** Gets into place for a jump: in the middle of the last step before it, facing the next one. */
    private void line(Minecraft client, LocalPlayer player, AbstractHorse horse, List<Step> steps, int index, Ride ride,
            Mount mount) {
        Pos from = steps.get(index).pos(), to = steps.get(index + 1).pos();
        int dx = Integer.signum(to.x() - from.x()), dz = Integer.signum(to.z() - from.z());
        Vec3 coast = coast(horse);
        double x = from.x() + 1 - horse.getX(), z = from.z() + 1 - horse.getZ();
        double ahead = x * dx + z * dz, right = -x * dz + z * dx;
        double moreAhead = ahead - coast.x * dx - coast.z * dz, moreRight = right + coast.x * dz - coast.z * dx;
        face(player, dx, dz);
        Options keys = client.options;
        double pulse = pulse(horse, mount), push = push(horse, mount);
        double forward = moreAhead > Math.max(ALONG, pulse) / 2 ? 1 : moreAhead < -ALONG / 2 ? -BACKWARDS : 0;
        double side = moreRight > ACROSS / 2 ? SIDEWAYS : moreRight < -ACROSS / 2 ? -SIDEWAYS : 0;
        if (forward == 0 && Math.abs(moreRight) < Math.min(ACROSS, pulse * SIDEWAYS / 2)) {
            side = 0;
        }
        Walker.press(keys.keyUp, forward > 0);
        Walker.press(keys.keyDown, forward < 0);
        Walker.press(keys.keyRight, side > 0);
        Walker.press(keys.keyLeft, side < 0);
        pushed = new Vec3(forward * dx - side * dz, 0, forward * dz + side * dx).scale(push);
        if (Math.abs(ahead) < ALONG && Math.abs(right) < ACROSS && forward == 0 && side == 0 && coast.horizontalDistance() < 0.1
                && horse.onGround() && isFacing(player, dx, dz)) {
            jump = ride.jump(from, to);
            if (jump == null) {
                trouble = true;
                return;
            }
            Walker.halt(client);
            stage = Stage.CHARGE;
            ticks = 0;
        }
    }

    /** How much of its speed the horse keeps on the ground here. Ice is slippery. */
    private static double grip(AbstractHorse horse) {
        return horse.level().getBlockState(horse.getBlockPosBelowThatAffectsMyMovement()).getBlock().getFriction() * 0.91;
    }

    /** How much faster the horse gets when it is pushed forwards for a tick. */
    private static double push(AbstractHorse horse, Mount mount) {
        return 0.98 * mount.speed() * Math.pow(Mount.GRIP / grip(horse), 3);
    }

    /** How far a push of a single tick moves the horse. */
    private static double pulse(AbstractHorse horse, Mount mount) {
        return push(horse, mount) / (1 - grip(horse));
    }

    /** How far the horse goes on when no more keys are pressed. */
    private Vec3 coast(AbstractHorse horse) {
        return horse.getDeltaMovement().multiply(1, 0, 1).add(pushed).scale(1 / (1 - grip(horse)));
    }

    private static float yaw(int dx, int dz) {
        return Walker.angles(Vec3.ZERO, new Vec3(dx, 0, dz))[0];
    }

    private static void face(LocalPlayer player, int dx, int dz) {
        Walker.turn(player, yaw(dx, dz), 0);
    }

    private static boolean isFacing(LocalPlayer player, int dx, int dz) {
        return Math.abs(Mth.wrapDegrees(yaw(dx, dz) - player.getYRot())) < 1;
    }

    private int charge(Minecraft client, LocalPlayer player, AbstractHorse horse, List<Step> steps, int index) {
        if (++ticks > Mount.FULL + 20 || index + 1 >= steps.size() || !steps.get(index + 1).pos().equals(jump.to())) {
            stage = Stage.GALLOP;
            trouble = true;
            return index;
        }
        boolean ready = ticks > 1 && player.getJumpRidingScale() > jump.charge() * 0.1F - 0.01F;
        Walker.press(client.options.keyJump, !ready);
        if (ready) {
            Walker.press(client.options.keyUp, true);
            stage = Stage.FLY;
            ticks = 0;
        }
        return index;
    }

    private int fly(Minecraft client, LocalPlayer player, AbstractHorse horse, List<Step> steps, int index, Mount mount) {
        ticks++;
        Pos from = steps.get(index).pos(), to = steps.get(index + 1).pos();
        if (ticks > 4 && (horse.onGround() || horse.isInWater()) || ticks > FLY_TICKS) {
            stage = Stage.GALLOP;
            aim = -1;
            idle = 0;
            if (distance(horse, to) < 1.4 && Math.abs(horse.getY() - to.y()) < 1.1) {
                return index + 1;
            }
            PathwalkerClient.LOGGER.info("The jump from {} to {} ended at {}", from, to, horse.position());
            trouble = true;
            return index;
        }
        int dx = Integer.signum(to.x() - from.x()), dz = Integer.signum(to.z() - from.z());
        face(player, dx, dz);
        Vec3 speed = horse.getDeltaMovement();
        double along = (horse.getX() - from.x() - 1) * dx + (horse.getZ() - from.z() - 1) * dz;
        double distance = Math.abs(to.x() - from.x()) + Math.abs(to.z() - from.z());
        Walker.press(client.options.keyUp, ticks <= 2
                || new Mount.Flight(mount, along, horse.getY(), speed.x * dx + speed.z * dz, speed.y).fallsShort(distance, to.y()));
        return index;
    }
}
