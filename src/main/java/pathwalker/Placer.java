package pathwalker;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Finds out where to click to place a block, the way a player would: on a face that is in plain sight. */
final class Placer {
    /** Where on a face to try, measured from its middle. */
    private static final double[][] SPOTS = {{0, 0}, {-0.35, -0.35}, {-0.35, 0.35}, {0.35, -0.35}, {0.35, 0.35}};
    /** Stay clear of the longest reach, since the player never stands exactly in the middle of a block. */
    private static final double SPARE_REACH = 0.4;

    private Placer() { }

    /**
     * The click that places a piece, or null when there is none.
     *
     * @param eye   where the player's eyes are
     * @param body  the space the player takes up
     * @param exact whether the player is there now, rather than only planning to be
     */
    static BlockHitResult find(LocalPlayer player, Vec3 eye, AABB body, House.Piece piece, boolean exact) {
        Level level = player.level();
        BlockPos pos = piece.pos();
        double reach = player.blockInteractionRange() - (exact ? 0 : SPARE_REACH);
        if (!level.getBlockState(pos).canBeReplaced() || body.intersects(new AABB(pos))
                || eye.distanceTo(Vec3.atCenterOf(pos)) > reach + 1) {
            return null;
        }
        for (Direction side : Direction.values()) {
            BlockPos support = pos.relative(side);
            if (piece.upright() && side != Direction.DOWN || !canClick(level, support)) {
                continue;
            }
            Direction face = side.getOpposite();
            Vec3 middle = Vec3.atCenterOf(support).add(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5));
            if (eye.subtract(middle).dot(Vec3.atLowerCornerOf(face.getUnitVec3i())) <= 0.01) {
                continue;
            }
            for (double[] spot : SPOTS) {
                Vec3 point = switch (face.getAxis()) {
                    case X -> middle.add(0, spot[0], spot[1]);
                    case Y -> middle.add(spot[0], 0, spot[1]);
                    case Z -> middle.add(spot[0], spot[1], 0);
                };
                if (eye.distanceTo(point) > reach || !piece.looking().isEmpty()
                        && !piece.looking().contains(Direction.fromYRot(Walker.angles(eye, point)[0]))) {
                    continue;
                }
                Vec3 end = point.add(point.subtract(eye).normalize().scale(0.1));
                BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(support) && hit.getDirection() == face) {
                    return hit;
                }
            }
        }
        return null;
    }

    /** False for blocks where a click would do something else, such as open them. */
    private static boolean canClick(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.isCollisionShapeFullBlock(level, pos) && state.getMenuProvider(level, pos) == null
                && !state.hasBlockEntity() && !(state.getBlock() instanceof BedBlock)
                && !(state.getBlock() instanceof DoorBlock) && !(state.getBlock() instanceof FenceGateBlock)
                && !(state.getBlock() instanceof TrapDoorBlock);
    }
}
