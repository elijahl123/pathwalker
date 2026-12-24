package pathwalker.core;

/**
 * What the horse that the player rides can do.
 *
 * @param speed    its movement speed attribute
 * @param power    how fast it goes up at the start of a fully charged jump, in blocks per tick
 * @param boost    the part of that which is there without any charge
 * @param safeFall longest fall that hurts neither the horse nor the player, in blocks
 * @param swims    whether it stays at the surface of deep water
 */
public record Mount(double speed, double power, double boost, int safeFall, boolean swims) {
    /** How long to charge a jump for, in ticks. The game turns nine into about the same as ten. */
    static final int[] CHARGES = {1, 2, 3, 4, 5, 6, 7, 8, 10};
    public static final int FULL = 10;

    /** On the ground, how much of its speed the horse keeps from one tick to the next, and in the air. */
    public static final double GRIP = 0.546;
    static final double DRAG = 0.91;
    private static final double PUSH = 0.98;
    private static final double IN_AIR = 0.1;
    private static final double GRAVITY = 0.08;
    private static final double SINK = 0.98;
    /** How much a full charge throws the horse forwards. */
    private static final double THROW = 0.4;
    private static final double SWIMMING = 10;

    /** Ticks for one block at a gallop. */
    public double pace() {
        return (1 - GRIP) / (PUSH * speed);
    }

    /** The time for one block of swimming. */
    double swimming() {
        return SWIMMING;
    }

    /** How strong a jump is after charging for so many ticks. */
    static double strength(int charge) {
        return charge >= FULL - 1 ? 1 : 0.4 + 0.4 * charge * 10 / 90;
    }

    /** How far along and how high the horse is during a jump, counted from where it stood. */
    public static final class Flight {
        private final Mount mount;
        double along;
        double height;
        double forwards;
        double upwards;
        int ticks;

        /** The beginning of a jump from standing still. */
        Flight(Mount mount, int charge) {
            this.mount = mount;
            forwards = THROW * strength(charge);
            upwards = mount.power * strength(charge) + mount.boost;
        }

        /** A jump that is already going on. */
        public Flight(Mount mount, double along, double height, double forwards, double upwards) {
            this.mount = mount;
            this.along = along;
            this.height = height;
            this.forwards = forwards;
            this.upwards = upwards;
            ticks = 1;
        }

        /** Whether to push on in order to get this far by the time the horse has come down to a height. */
        public boolean fallsShort(double distance, double level) {
            double speed = forwards, up = upwards, high = height, at = along;
            for (int i = ticks; i < 100 && (up > 0 || high > level); i++) {
                high += up;
                up = (up - GRAVITY) * SINK;
                at += speed;
                speed *= i == 0 ? GRIP : DRAG;
            }
            return at < distance;
        }

        /** Speeds up if wanted, before {@link #rise} and {@link #glide}. */
        void push(boolean on) {
            forwards += on ? PUSH * mount.speed * (ticks == 0 ? 1 : IN_AIR) : 0;
        }

        void rise() {
            height += upwards;
            upwards = (upwards - GRAVITY) * SINK;
        }

        void glide(boolean blocked) {
            // Something in the way stops the horse right in front of it. The edges of blocks are at whole numbers.
            along = blocked ? Math.max(along, Math.ceil(along + Ride.HALF - 1e-6) - Ride.HALF - 1e-6) : along + forwards;
            forwards = blocked ? 0 : forwards * (ticks == 0 ? GRIP : DRAG);
            ticks++;
        }
    }
}
