package pathwalker;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.shapes.VoxelShape;
import pathwalker.core.Pos;
import pathwalker.core.Step;

/** Closes doors and gates behind the player, without stopping for it. */
final class Doors {
    /** Time for a server to answer before trying again. */
    private static final int COOLDOWN = 10;
    /** Further away than this, a door is forgotten. */
    private static final double FAR = 8;
    /** How long after a journey a door is still closed. After that the player may want it open. */
    private static final int AFTERWARDS = 40;
    /** How many steps of the path to check for the same door. */
    private static final int AHEAD = 8;

    private final Walker walker;
    /** Doors, by their lower half, and gates to close once they are behind the player. */
    private final Set<BlockPos> open = new HashSet<>();
    private final Set<BlockPos> leave = new HashSet<>();
    /** The doors that were just clicked, each with the ticks until it may be clicked again. */
    private final Map<BlockPos, Integer> clicked = new HashMap<>();
    private ClientLevel level;
    private int idle;

    Doors(Walker walker) {
        this.walker = walker;
    }

    /** Notes a door or gate on the way. */
    void add(BlockPos pos, BlockState state) {
        boolean upper = state.getBlock() instanceof DoorBlock && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER;
        BlockPos door = upper ? pos.below() : pos.immutable();
        if (!leave.contains(door)) {
            open.add(door);
        }
    }

    /** Doors and gates that a building plan shows open. They stay open until the player leaves the world. */
    void leaveOpen(Collection<BlockPos> doors) {
        leave.addAll(doors);
    }

    /** Notes the doors the player is standing in. */
    void enter(LocalPlayer player) {
        for (BlockPos pos : List.of(player.blockPosition(), player.blockPosition().above())) {
            BlockState state = player.level().getBlockState(pos);
            if (isOpen(state)) {
                add(pos, state);
            }
        }
    }

    /** Whether a door to be closed would hit the player where they stand. */
    boolean blocked(LocalPlayer player) {
        return open.stream().anyMatch(pos -> isOpen(player.level().getBlockState(pos)) && touches(player, pos));
    }

    /**
     * Closes a door that is behind the player.
     *
     * @param active whether the mod is in control
     * @param steps  what is left of the path, from the step the player is on, or null while that is being worked out
     * @param paused whether a screen keeps the mod from doing anything
     */
    void work(Minecraft client, LocalPlayer player, boolean active, List<Step> steps, boolean paused) {
        idle = active ? 0 : idle + 1;
        if (level != client.level || idle > AFTERWARDS) {
            open.clear();
            if (level != client.level) {
                leave.clear();
            }
            level = client.level;
        }
        clicked.replaceAll((pos, ticks) -> ticks - 1);
        clicked.values().removeIf(ticks -> ticks <= 0);
        open.removeIf(pos -> !isOpen(level.getBlockState(pos)) || pos.distToCenterSqr(player.position()) > FAR * FAR);
        if (open.isEmpty() || steps == null || paused || player.isUsingItem()
                || player.isSecondaryUseActive() || client.gameMode.isDestroying()) {
            return;
        }
        for (BlockPos pos : open) {
            // A door with a redstone signal, such as from a pressure plate, closes by itself.
            if (level.getBlockState(pos).getValue(BlockStateProperties.POWERED) || clicked.containsKey(pos) || touches(player, pos) || isAhead(steps, pos)) {
                continue;
            }
            if (walker.click(client, player, pos) || level.getBlockState(pos.above()).getBlock() instanceof DoorBlock
                    && walker.click(client, player, pos.above())) {
                clicked.put(pos, COOLDOWN);
                return;
            }
        }
    }

    private static boolean isOpen(BlockState state) {
        return (state.getBlock() instanceof DoorBlock door && door.type().canOpenByHand()
                || state.getBlock() instanceof FenceGateBlock) && state.getValue(BlockStateProperties.OPEN);
    }

    private static boolean touches(LocalPlayer player, BlockPos pos) {
        BlockPos feet = player.blockPosition();
        if (feet.equals(pos) || feet.equals(pos.above()) || feet.above().equals(pos)) {
            return true;
        }
        VoxelShape closed = player.level().getBlockState(pos).setValue(BlockStateProperties.OPEN, false)
                .getCollisionShape(player.level(), pos);
        return !closed.isEmpty() && closed.bounds().move(pos).expandTowards(0, 1, 0).intersects(player.getBoundingBox());
    }

    private static boolean isAhead(List<Step> steps, BlockPos door) {
        for (int i = 1; i < Math.min(steps.size(), AHEAD); i++) {
            Pos p = steps.get(i).pos();
            if (isPart(p, door) || steps.get(i).clearance(steps.get(i - 1).pos()).stream().anyMatch(c -> isPart(c, door))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPart(Pos p, BlockPos door) {
        return p.x() == door.getX() && p.z() == door.getZ() && (p.y() == door.getY() || p.y() == door.getY() + 1);
    }
}
