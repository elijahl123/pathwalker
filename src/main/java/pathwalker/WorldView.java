package pathwalker;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.VoxelShape;
import pathwalker.core.Cell;
import pathwalker.core.Costs;
import pathwalker.core.CellSource;
import pathwalker.core.Pos;

/**
 * Translates loaded blocks for finding and following paths, by the settings that were in force when it was made. Always
 * reads the blocks as they are right now. {@link SearchWorld} does the same for searches.
 */
final class WorldView implements CellSource {
    /** Extra times its real time that a step counts where lava will soon be. */
    private static final double LAVA_COMING = 8;
    private static final int LAVA_REACH = 4;
    /** How many times as long it takes to cross soul sand, which has a speed factor of 0.4. */
    private static final double DRAG = 2.1;
    private static final Cell VOID = Cell.solid(Cell.NEVER);

    private final Level level;
    private final LocalPlayer player;
    private final Predicate<BlockState> keep;
    private final List<Waypoints.Waypoint> areas;
    private final Zone zone;
    private final boolean canBreak;
    private final double breakCost;
    private final boolean wearCost;
    private final Terrain.Live terrain;
    private final double slowness;
    private Toolbox tools;
    private final Reference2ObjectOpenHashMap<BlockState, Cell> byState = new Reference2ObjectOpenHashMap<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private Risks risks = Risks.NONE;
    /** Places the player could not get to although the way looked free. Another way is worth a long detour. */
    private java.util.Set<Pos> shunned = java.util.Set.of();
    private static final double SHUNNED = 40;
    private boolean flowing;
    private boolean vinesGiveWay;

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
        this.terrain = new Terrain.Live((ClientLevel) level);
        // Soul Speed takes the effect of soul sand away.
        this.slowness = 1 - player.getAttributeValue(Attributes.MOVEMENT_EFFICIENCY);
    }

    private WorldView(WorldView other, Zone zone) {
        level = other.level;
        player = other.player;
        keep = other.keep;
        areas = other.areas;
        this.zone = zone;
        canBreak = other.canBreak;
        breakCost = other.breakCost;
        wearCost = other.wearCost;
        terrain = other.terrain;
        slowness = other.slowness;
        risks = other.risks;
        shunned = other.shunned;
        flowing = other.flowing;
        vinesGiveWay = other.vinesGiveWay;
    }

    /** The same for another thread, with the rules of a place that is being worked on as they are now. */
    WorldView still() {
        return zone == null ? this : new WorldView(this, zone.still());
    }

    /**
     * Makes places near monsters count for more.
     *
     * @param flowing whether lava is spreading, so that places it will soon get to count for much more
     */
    WorldView shunning(java.util.Set<Pos> places) {
        shunned = places;
        return this;
    }

    /** Takes vines for nothing to climb on, because the tree that they hang from is being cut. */
    WorldView withoutVines(boolean vinesGiveWay) {
        this.vinesGiveWay = vinesGiveWay;
        return this;
    }

    WorldView avoiding(Risks risks, boolean flowing) {
        this.risks = risks;
        this.flowing = flowing;
        return this;
    }

    @Override
    public double risk(int x, int y, int z) {
        return risk(terrain, level.environmentAttributes().getDimensionValue(EnvironmentAttributes.FAST_LAVA), x, y, z);
    }

    double risk(Terrain terrain, boolean fastLava, int x, int y, int z) {
        return risks.at(x, y, z) + (flowing && lavaIsComing(terrain, fastLava, x, y, z) ? LAVA_COMING : 0)
                + (!shunned.isEmpty() && shunned.contains(new Pos(x, y, z)) ? SHUNNED : 0);
    }

    double risk(Pos p) {
        return risk(p.x(), p.y(), p.z());
    }

    /** Whether lava near this place still has some way to flow, and may flow here. */
    private boolean lavaIsComing(Terrain terrain, boolean fast, int x, int y, int z) {
        for (int dx = -LAVA_REACH; dx <= LAVA_REACH; dx++) {
            int rest = LAVA_REACH - Math.abs(dx);
            for (int dz = -rest; dz <= rest; dz++) {
                // One block more, because touching the side of it is enough to burn.
                if (reach(terrain, fast, x + dx, y, z + dz) + 1 >= Math.abs(dx) + Math.abs(dz)) {
                    return true;
                }
            }
        }
        return reach(terrain, fast, x, y + 1, z) >= 0 || reach(terrain, fast, x, y + 2, z) >= 0;
    }

    /** How many blocks lava spreads from here, or a negative number when there is none. */
    private int reach(Terrain terrain, boolean fast, int x, int y, int z) {
        BlockState state = level.isOutsideBuildHeight(y) ? null : terrain.block(x, y, z);
        FluidState fluid = state == null ? null : state.getFluidState();
        if (fluid == null || !fluid.is(FluidTags.LAVA)) {
            return -9;
        }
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
        return now(x, y, z);
    }

    Cell now(Pos p) {
        return now(p.x(), p.y(), p.z());
    }

    Cell now(int x, int y, int z) {
        if (y < level.getMinY()) {
            return VOID;
        }
        if (y > level.getMaxY()) {
            return Cell.AIR;
        }
        BlockState state = terrain.block(x, y, z);
        if (state == null) {
            return Cell.UNLOADED;
        }
        cursor.set(x, y, z);
        Cell cell = byState.get(state);
        if (cell == null) {
            if (tools == null) {
                tools = new Toolbox(player, true);
            }
            cell = describe(state, level, cursor, tools);
            byState.put(state, cell);
        }
        return isOffLimits(cursor) ? cell.unbreakable() : cell;
    }

    @Override
    public boolean canPour(int x, int y, int z) {
        return canPour(terrain, level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, new BlockPos(x, y, z)), x, y, z);
    }

    boolean canPour(Terrain terrain, boolean evaporates, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        if (evaporates || isInArea(x, z) || zone != null && zone.contains(pos) || y <= level.getMinY() || y > level.getMaxY()) {
            return false;
        }
        BlockState state = terrain.block(x, y, z), below = terrain.block(x, y - 1, z);
        // Water goes inside a block that can hold it, such as leaves, which leaves nothing to land in.
        return state != null && state.isAir() && below.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, pos.below())
                && !(below.getBlock() instanceof LiquidBlockContainer);
    }

    @Override
    public boolean canPlace(int x, int y, int z) {
        return canPlace(terrain, get(x, y, z), x, y, z);
    }

    boolean canPlace(Terrain terrain, Cell cell, int x, int y, int z) {
        if (level.isOutsideBuildHeight(y) || !cell.passable() || cell.danger() || cell.climbable()) {
            return false;
        }
        BlockPos pos = new BlockPos(x, y, z);
        return terrain.block(x, y, z).canBeReplaced()
                && (zone != null && zone.contains(pos) ? zone.mayPlace(pos) : !isInArea(x, z));
    }

    /** Where the open air begins, not counting leaves, or the lowest height there is where nothing is loaded. */
    int surface(int x, int z) {
        return terrain.surface(x, z);
    }

    ClientLevel level() {
        return (ClientLevel) level;
    }

    /** Whether everything this uses can be read on another thread. A place that is being worked on changes all the time. */
    boolean isSteady() {
        return zone == null;
    }

    Toolbox toolbox() {
        return new Toolbox(player, true);
    }

    /** Whether the settings or a protected area forbid breaking this block. */
    boolean isProtected(BlockState state, BlockPos pos) {
        return keep.test(state) || isOffLimits(pos);
    }

    /** Whether something may be broken that is no obstacle, such as grass. */
    boolean mayClear(BlockState state, BlockPos pos) {
        return canBreak && state.getFluidState().isEmpty() && !isProtected(state, pos);
    }

    boolean isOffLimits(BlockPos pos) {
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

    /** What a kind of block is like. Uses nothing that changes, so that any thread may call this. */
    Cell describe(BlockState state, BlockGetter level, BlockPos pos, Toolbox tools) {
        if (state.isAir()) {
            return Cell.AIR;
        }
        if (state.getFluidState().is(FluidTags.LAVA)) {
            return Cell.LAVA;
        }
        if (state.is(Blocks.POWDER_SNOW)) {
            // Nothing to stand on or to get through, but quick to clear away. Whoever falls into it has to dig as well.
            float hardness = state.getDestroySpeed(level, pos);
            boolean breakable = canBreak && hardness >= 0 && !keep.test(state);
            return new Cell(false, 0, false, false, false, false, false, true, breakable ? tools.breakTicks(state, hardness) : Cell.NEVER,
                    breakCost * (wearCost ? tools.wear(state) : 1), 1, false);
        }
        boolean danger = isDanger(state);
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (!danger && state.getBlock() instanceof DoorBlock door && door.type().canOpenByHand()
                || state.getBlock() instanceof FenceGateBlock) {
            return Cell.DOOR;
        }
        if (state.is(Blocks.SCAFFOLDING)) {
            return state.getFluidState().is(FluidTags.WATER) ? Cell.WATER : Cell.SCAFFOLDING;
        }
        if (state.is(BlockTags.CLIMBABLE)) {
            if (vinesGiveWay && state.is(Blocks.VINE)) {
                return Cell.AIR;
            }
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
                breakable ? tools.breakTicks(state, hardness) : Cell.NEVER,
                breakCost * (wearCost ? tools.wear(state) : 1), drag(state), state.getBlock() instanceof FarmlandBlock);
    }

    /** How many times as long it takes to walk over a block. */
    private double drag(BlockState state) {
        if (Target.Block.isGrownLeaf(state) && state.getValueOrElse(LeavesBlock.DISTANCE, 1) == LeavesBlock.DECAY_DISTANCE) {
            // The tree is gone, so this may be gone at any moment as well.
            return Costs.WITHERING;
        }
        double speed = state.getBlock().getSpeedFactor();
        return 1 + (DRAG - 1) * (1 - speed) / (1 - 0.4) * slowness;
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
