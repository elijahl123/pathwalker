package pathwalker.core;

/**
 * Works out where gliding with an elytra leads, by the same rules as the game. Angles are in degrees, as the game has
 * them: a pitch of -90 looks straight up, and a yaw of 0 looks towards positive z.
 */
public final class Flight {
    /** Looking up this much, a glider hardly moves forward and sinks so slowly that landing does no harm. */
    public static final double PARACHUTE = -40;
    /** Sinking slower than 0.5, a fall does not count as one. The server has a slightly different idea of the speed. */
    private static final double GENTLE = 0.4;
    private static final double SINKING = 0.33;
    private static final double LEVEL = -20;
    private static final double HARMLESS_FALL = 3;
    private static final double GRAVITY = 0.08;
    private static final double STEP = 0.4;
    /** How far a rocket carries a glider in a tick. */
    private static final double THRUST = 1.5;

    private Flight() { }

    /** Whether there is room for a glider at a position, which is the middle of the underside. */
    public interface Air {
        boolean free(double x, double y, double z);
    }

    /** Chooses where to look from where the glider is. */
    public interface Pilot {
        /** Sets {@link Glider#yaw} and {@link Glider#pitch} for the next tick. */
        void steer(Glider glider, int tick);
    }

    /** What a flight comes to. */
    public enum End { FLYING, LANDED, CRASHED }

    /** A glider on its way. */
    public static final class Glider {
        public double x, y, z, vx, vy, vz;
        public double yaw, pitch;
        public double fallen;
        public End end = End.FLYING;
        public int ticks;

        public Glider(double x, double y, double z, double vx, double vy, double vz, double yaw, double pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        public Glider copy() {
            Glider g = new Glider(x, y, z, vx, vy, vz, yaw, pitch);
            g.fallen = fallen;
            return g;
        }

        public double speed() {
            return Math.hypot(vx, vz);
        }

        /** How the game changes the speed of a glider in a tick. */
        void accelerate() {
            double lean = Math.toRadians(pitch), turn = Math.toRadians(yaw);
            double flat = Math.cos(lean), dx = -Math.sin(turn), dz = Math.cos(turn);
            double lift = flat * flat, speed = speed();
            vy += GRAVITY * (-1 + lift * 0.75);
            if (flat > 1e-6) {
                if (vy < 0) {
                    double forward = vy * -0.1 * lift;
                    vx += dx * forward;
                    vy += forward;
                    vz += dz * forward;
                }
                if (lean < 0) {
                    double up = speed * -Math.sin(lean) * 0.04;
                    vx -= dx * up;
                    vy += up * 3.2;
                    vz -= dz * up;
                }
                vx += (dx * speed - vx) * 0.1;
                vz += (dz * speed - vz) * 0.1;
            }
            vx *= 0.99;
            vy *= 0.98;
            vz *= 0.99;
        }

        void push() {
            double lean = Math.toRadians(pitch), turn = Math.toRadians(yaw);
            double flat = Math.cos(lean), dx = -Math.sin(turn) * flat, dy = -Math.sin(lean), dz = Math.cos(turn) * flat;
            vx += dx * 0.1 + (dx * THRUST - vx) * 0.5;
            vy += dy * 0.1 + (dy * THRUST - vy) * 0.5;
            vz += dz * 0.1 + (dz * THRUST - vz) * 0.5;
        }

        /** Moves on by a tick. */
        public void tick(Air air, boolean rocket) {
            accelerate();
            fallen = vy > -GENTLE ? Math.min(fallen, 1) : fallen;
            int parts = Math.max(1, (int) Math.ceil(Math.max(Math.abs(vy), speed()) / STEP));
            for (int i = 0; i < parts && end == End.FLYING; i++) {
                double nx = x + vx / parts, ny = y + vy / parts, nz = z + vz / parts;
                if (air.free(nx, ny, nz)) {
                    fallen = vy < 0 ? fallen - vy / parts : 0;
                    x = nx;
                    y = ny;
                    z = nz;
                } else if (vy < 0 && !air.free(x, ny, z)) {
                    end = fallen > HARMLESS_FALL ? End.CRASHED : End.LANDED;
                } else if (vy > 0 && !air.free(x, ny, z)) {
                    vy = 0;
                } else {
                    // The game takes ten times the speed that is lost, less three.
                    if (speed() * 10 - 3 >= 1) {
                        end = End.CRASHED;
                    }
                    vx = 0;
                    vz = 0;
                    if (vy < 0) {
                        fallen -= vy / parts;
                    }
                    y = air.free(x, ny, z) ? ny : y;
                }
            }
            if (rocket) {
                push();
            }
            ticks++;
        }
    }

    /** Flies on for some time, or until the ground. */
    public static Glider fly(Glider from, Air air, Pilot pilot, int rocketTicks, int ticks) {
        Glider g = from.copy();
        for (int i = 0; i < ticks && g.end == End.FLYING; i++) {
            pilot.steer(g, i);
            g.tick(air, i < rocketTicks);
        }
        return g;
    }

    /** Keeps looking the same way. */
    public static Pilot straight(double yaw, double pitch, double turn) {
        return (g, i) -> {
            g.yaw += Math.clamp(difference(yaw, g.yaw), -turn, turn);
            g.pitch += Math.clamp(pitch - g.pitch, -turn, turn);
        };
    }

    /** Heads for a place and sinks slowly on the way. */
    public static Pilot towards(double x, double z, double pitch, double turn) {
        return (g, i) -> {
            double dx = x - g.x, dz = z - g.z;
            if (dx * dx + dz * dz > 0.25) {
                g.yaw += Math.clamp(difference(yaw(dx, dz), g.yaw), -turn, turn);
            }
            g.pitch += Math.clamp(pitch - g.pitch, -turn, turn);
        };
    }

    /** Heads for a place to land there. Without speed, for example up against a wall, a lower look keeps the glider from falling. */
    public static Pilot landing(double x, double z, double turn) {
        Pilot slow = towards(x, z, PARACHUTE, turn), level = towards(x, z, LEVEL, turn);
        return (g, i) -> (g.vy < -SINKING ? level : slow).steer(g, i);
    }

    public static double yaw(double dx, double dz) {
        return Math.toDegrees(Math.atan2(-dx, dz));
    }

    /** By how much to turn to look that way, from -180 to 180. */
    public static double difference(double to, double from) {
        double d = (to - from) % 360;
        return d >= 180 ? d - 360 : d < -180 ? d + 360 : d;
    }
}
