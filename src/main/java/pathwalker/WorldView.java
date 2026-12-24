package pathwalker;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.VoxelShape;
import pathwalker.core.Cell;
import pathwalker.core.CellSource;
import pathwalker.core.Pos;

/** Translates loaded blocks for the path search. Made fresh for every search, so it can cache. */
final class WorldView implements CellSource {
    /** Extra times its real time that a step counts where lava will soon be. */
    private static final double LAVA_COMING = 8;
    private static final int LAVA_REACH = 4;
    private static final Cell VOID = Cell.solid(Cell.NEVER);

    private final Level level;
    private final LocalPlayer player;
    private final Predicate<BlockState> keep;
    private final List<Waypoints.Waypoint> areas;
    private final Zone zone;
    private final boolean canBreak;
    private final double breakCost;
    private final boolean wearCost;
    private final Long2ObjectOpenHashMap<Cell> byPosition = new Long2ObjectOpenHashMap<>();
    private final Reference2ObjectOpenHashMap<BlockState, Cell> byState = new Reference2ObjectOpenHashMap<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private Risks risks = Risks.NONE;
    private boolean flowing;

    /**
     * @param areas  waypoints around which nothing may be broken
     * @param zone   a place with rules of its own, or null
     * @param target blocks being walked to, which must not be dug through on the way
     */
    WorldView(LocalPlayer player, Config config, List<Waypoints.Waypoint> areas, Zone zone, Predicate<BlockState> target) {
        this.level = player.level();
        this.player = player;
        this.canBreak = config.breaking && player.mayBuild();
        this.areas = areas;
        this.zone = zone;
        this.breakCost = config.breakCost;
        this.wearCost = config.wearCost;
        this.keep = target.or(protection(config));
    }

    /**
     * Makes places near monsters count for more.
     *
     * @param flowing whether lava is spreading, so that places it will soon get to count for much more
     */
    WorldView avoiding(Risks risks, boolean flowing) {
        this.risks = risks;
        this.flowing = flowing;
        return this;
    }

    @Override
    public double risk(int x, int y, int z) {
        return risks.at(x, y, z) + (flowing && lavaIsComing(x, y, z) ? LAVA_COMING : 0);
    }

    double risk(Pos p) {
        return risk(p.x(), p.y(), p.z());
    }

    /** Whether lava near this place still has some way to flow, and may flow here. */
    private boolean lavaIsComing(int x, int y, int z) {
        for (int dx = -LAVA_REACH; dx <= LAVA_REACH; dx++) {
            int rest = LAVA_REACH - Math.abs(dx);
            for (int dz = -rest; dz <= rest; dz++) {
                // One block more, because touching the side of it is enough to burn.
                if (reach(x + dx, y, z + dz) + 1 >= Math.abs(dx) + Math.abs(dz)) {
                    return true;
                }
            }
        }
        return reach(x, y + 1, z) >= 0 || reach(x, y + 2, z) >= 0;
    }

    /** How many blocks lava spreads from here, or a negative number when there is none. */
    private int reach(int x, int y, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        FluidState fluid = chunk == null ? null : chunk.getFluidState(x, y, z);
        if (fluid == null || !fluid.is(FluidTags.LAVA)) {
            return -9;
        }
        boolean fast = level.environmentAttributes().getDimensionValue(EnvironmentAttributes.FAST_LAVA);
        return fast ? fluid.getAmount() - 1 : (fluid.getAmount() - 1) / 2;
    }

    /** Everything the settings say must never be broken. */
    static Predicate<BlockState> protection(Config config) {
        Predicate<BlockState> rule = state -> config.protectContainers
                && (state.hasBlockEntity() || state.is(BlockTags.BEDS));
        for (String name : config.protectedBlocks) {
            rule = rule.or(BlockMatcher.matcher(name));
        }
        return rule;
    }

    @Override
    public Cell get(int x, int y, int z) {
        long key = Pos.pack(x, y, z);
        Cell cell = byPosition.get(key);
        if (cell == null) {
            cell = now(x, y, z);
            byPosition.put(key, cell);
        }
        return cell;
    }

    Cell now(Pos p) {
        return now(p.x(), p.y(), p.z());
    }

    /** Reads the block as it is right now, without the position cache. */
    Cell now(int x, int y, int z) {
        if (y < level.getMinY()) {
            return VOID;
        }
        if (y > level.getMaxY()) {
            return Cell.AIR;
        }
        // Not hasChunk: on the client that is always true, even where nothing is loaded.
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) {
            return Cell.UNLOADED;
        }
        BlockState state = chunk.getBlockState(cursor.set(x, y, z));
        Cell cell = byState.get(state);
        if (cell == null) {
            cell = describe(state, cursor);
            byState.put(state, cell);
        }
        return isOffLimits(cursor) ? cell.unbreakable() : cell;
    }

    @Override
    public boolean canPour(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z), floor = pos.below();
        BlockState below = level.getBlockState(floor);
        // Water goes inside a block that can hold it, such as leaves, which leaves nothing to land in.
        return !isInArea(x, z) && (zone == null || !zone.contains(pos)) && level.getBlockState(pos).isAir() && below.isCollisionShapeFullBlock(level, floor)
                && !(below.getBlock() instanceof LiquidBlockContainer)
                && !level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos);
    }

    @Override
    public boolean canPlace(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = level.getBlockState(pos);
        return y >= level.getMinY() && y <= level.getMaxY() && state.canBeReplaced()
                && (zone != null && zone.contains(pos) ? zone.mayPlace(pos) : !isInArea(x, z))
                && get(x, y, z).passable() && !get(x, y, z).danger() && !get(x, y, z).climbable();
    }

    /** Where the open air begins, not counting leaves, or the lowest height there is where nothing is loaded. */
    int surface(int x, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk == null ? level.getMinY()
                : chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15) + 1;
    }

    /** Whether the settings or a protected area forbid breaking this block. */
    boolean isProtected(BlockState state, BlockPos pos) {
        return keep.test(state) || isOffLimits(pos);
    }

    private boolean isOffLimits(BlockPos pos) {
        return zone != null && zone.contains(pos) ? !zone.mayBreak(pos) : isInArea(pos.getX(), pos.getZ());
    }

    private boolean isInArea(int x, int z) {
        for (Waypoints.Waypoint area : areas) {
            if (area.protects(x, z)) {
                return true;
            }
        }
        return false;
    }

    private Cell describe(BlockState state, BlockPos pos) {
        if (state.isAir()) {
            return Cell.AIR;
        }
        if (state.getFluidState().is(FluidTags.LAVA)) {
            return Cell.LAVA;
        }
        boolean danger = isDanger(state);
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (!danger && state.getBlock() instanceof DoorBlock door && door.type().canOpenByHand()
                || state.getBlock() instanceof FenceGateBlock) {
            return Cell.DOOR;
        }
        if (state.is(BlockTags.CLIMBABLE) && !state.is(Blocks.SCAFFOLDING)) {
            return Cell.LADDER;
        }
        boolean trapdoor = state.getBlock() instanceof TrapDoorBlock;
        if (shape.isEmpty() || !trapdoor && shape.max(Direction.Axis.Y) <= 0.25) {
            if (danger) {
                return Cell.LAVA;
            }
            return state.getFluidState().is(FluidTags.WATER) ? Cell.WATER : Cell.AIR;
        }
        double top = shape.max(Direction.Axis.Y);
        var box = shape.bounds();
        boolean wide = box.minX <= 0.13 && box.maxX >= 0.87 && box.minZ <= 0.13 && box.maxZ >= 0.87;
        if (top > 1 || !wide || state.getBlock() instanceof CrossCollisionBlock) {
            top = 0;
        }
        float hardness = state.getDestroySpeed(level, pos);
        boolean breakable = canBreak && hardness >= 0 && !trapdoor && !(state.getBlock() instanceof DoorBlock)
                && !keep.test(state);
        return new Cell(false, top, false, danger, false, state.getBlock() instanceof Fallable, false, true,
                breakable ? Tools.breakTicks(player, state, hardness) : Cell.NEVER,
                breakCost * (wearCost ? Tools.wear(player, state) : 1));
    }

    /** Blocks that hurt, trap or teleport the player, or give way underfoot. */
    static boolean isDanger(BlockState state) {
        return state.getBlock() instanceof BaseFireBlock
                || state.is(BlockTags.CAMPFIRES)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.WITHER_ROSE) || state.is(Blocks.COBWEB) || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.POINTED_DRIPSTONE) || state.is(Blocks.BUBBLE_COLUMN)
                || state.is(Blocks.BRITTLE_ICE) || state.is(Blocks.FROSTED_ICE)
                || state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_GATEWAY);
    }
}
