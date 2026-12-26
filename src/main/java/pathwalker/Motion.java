package pathwalker;

import java.util.List;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Works out where the player would go with certain keys held, by repeating the game's own movement rules on land and
 * in the air. A jump is only made after it has been tried here.
 */
final class Motion {
    private static final int MAX_TICKS = 60;
    /** The game scales the movement keys by this. */
    private static final double INPUT = 0.98;
    /** How much further than worked out a landing may be and still be safe. */
    private static final double SPARE = 0.15;
    /** A fall of up to this many blocks does no harm. */
    private static final double SAFE_FALL = 3;

    private final LocalPlayer player;
    private final double walkSpeed;
    private final double jumpPower;
    private final double gravity;
    private AABB box;
    private Vec3 speed;
    private boolean ground;
    private boolean bumped;

    Motion(LocalPlayer player) {
        this.player = player;
        walkSpeed = walkSpeed(player);
        jumpPower = player.getAttributeValue(Attributes.JUMP_STRENGTH) + player.getJumpBoostPower();
        gravity = player.getAttributeValue(Attributes.GRAVITY);
        box = player.getBoundingBox();
        speed = player.getDeltaMovement();
        ground = player.onGround();
    }

    private Motion(Motion from) {
        player = from.player;
        walkSpeed = from.walkSpeed;
        jumpPower = from.jumpPower;
        gravity = from.gravity;
        box = from.box;
        speed = from.speed;
        ground = from.ground;
        bumped = from.bumped;
    }

    /** Movement speed without the bonus for sprinting. */
    static double walkSpeed(LocalPlayer player) {
        return player.getAttributeValue(Attributes.MOVEMENT_SPEED) / (player.isSprinting() ? 1.3 : 1);
    }

    Motion copy() {
        return new Motion(this);
    }

    boolean ground() {
        return ground;
    }

    /** Whether there is something underfoot. For one tick after an edge the game still lets a player jump. */
    boolean supported() {
        return Entity.collideBoundingBox(player, new Vec3(0, -0.1, 0), box, player.level(), List.of()).y > -0.1;
    }

    /** Whether something was in the way sideways. */
    boolean bumped() {
        return bumped;
    }

    double x() {
        return (box.minX + box.maxX) / 2;
    }

    double y() {
        return box.minY;
    }

    double z() {
        return (box.minZ + box.maxZ) / 2;
    }

    /**
     * One tick of movement.
     *
     * @param forward 1 to sprint forwards, -1 to walk backwards, 0 for no keys
     * @param dx      direction the player faces, of length 1
     */
    void tick(int forward, boolean jump, double dx, double dz) {
        double x = speed.x, y = speed.y, z = speed.z, friction = 1, push;
        if (x * x + z * z < 9e-6) {
            x = 0;
            z = 0;
        }
        double slow = 1;
        boolean sprint = forward > 0;
        if (ground) {
            BlockPos floor = BlockPos.containing(x(), box.minY - 0.5, z());
            Block block = player.level().getBlockState(floor).getBlock();
            friction = block.getFriction();
            slow = block.getSpeedFactor();
            push = walkSpeed * (sprint ? 1.3 : 1);
            if (friction > 0.6) {
                push *= 0.216 / (friction * friction * friction);
            }
            if (jump) {
                y = Math.max(y, jumpPower * block.getJumpFactor());
                if (sprint) {
                    x += dx * 0.2;
                    z += dz * 0.2;
                }
            }
        } else {
            push = sprint ? 0.026 : 0.02;
        }
        x += dx * push * forward * INPUT;
        z += dz * push * forward * INPUT;
        Vec3 wanted = new Vec3(x, y, z);
        Vec3 moved = Entity.collideBoundingBox(player, wanted, box, player.level(), List.of());
        box = box.move(moved);
        ground = y < 0 && moved.y != y;
        if (Math.abs(moved.x - x) > 1e-7) {
            bumped = true;
            x = 0;
        }
        if (Math.abs(moved.z - z) > 1e-7) {
            bumped = true;
            z = 0;
        }
        if (moved.y != y) {
            y = 0;
        }
        speed = new Vec3(x * friction * 0.91 * slow, (y - gravity) * 0.98, z * friction * 0.91 * slow);
    }

    /**
     * Flies until landing: forward for some ticks, then with {@code after} held.
     *
     * @return whether the player lands, no lower than {@code lowest}
     */
    boolean fly(int forward, int after, double dx, double dz, double lowest) {
        lowest -= 0.01;
        for (int i = 0; i < MAX_TICKS && !ground && (speed.y > 0 || box.minY > lowest); i++) {
            tick(i < forward ? 1 : after, false, dx, dz);
        }
        return ground && box.minY > lowest;
    }

    /**
     * Whether the player can stop here without sliding off an edge. Braking is counted on for low edges only: after a
     * landing the player turns to the next step first, so where it goes down far, the landing has to hold without it and
     * with a little to spare.
     */
    boolean settles(double dx, double dz) {
        return stops(dx, dz) && !slidesOff(dx, dz);
    }

    /** Whether the player can stop here by braking, as at the end of a leap. */
    boolean stops(double dx, double dz) {
        Motion m = copy();
        for (int i = 0; i < 6; i++) {
            m.tick(m.speed.x * dx + m.speed.z * dz > 0.05 ? -1 : 0, false, dx, dz);
            if (!m.ground) {
                return false;
            }
        }
        return true;
    }

    /** Whether the player, left to slide, would go over an edge that it is harmful to fall from. */
    private boolean slidesOff(double dx, double dz) {
        Motion sliding = copy();
        sliding.box = sliding.box.move(dx * SPARE, 0, dz * SPARE);
        for (int i = 0; i < 8; i++) {
            sliding.tick(0, false, dx, dz);
            if (!sliding.ground) {
                return sliding.isHighUp();
            }
        }
        return false;
    }

    /** Whether a fall from here would hurt, or end in something that is not ground. */
    private boolean isHighUp() {
        return player.level().noCollision(player, box.expandTowards(0, -SAFE_FALL, 0));
    }
}
