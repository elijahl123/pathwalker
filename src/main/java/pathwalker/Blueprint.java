package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;

/** What goes where, and how to tell whether it is there. Also what to place for it. */
final class Blueprint {
    /** What a player chooses by where they stand and click. The rest follows from the blocks around, or from use. */
    private static final Set<String> CHOSEN = Set.of("facing", "axis", "half", "type", "face", "hanging", "rotation",
            "orientation", "hinge", "part", "attachment", "vertical_direction");
    private static final List<IntegerProperty> COUNTS = List.of(BlockStateProperties.LAYERS, BlockStateProperties.CANDLES,
            BlockStateProperties.PICKLES, BlockStateProperties.EGGS, BlockStateProperties.FLOWER_AMOUNT,
            BlockStateProperties.SEGMENT_AMOUNT);
    private static final Set<String> FACES = Set.of("up", "down", "north", "south", "east", "west");
    /** Grass grows and wears off by itself, and needs Silk Touch to pick up. */
    private static final Set<Block> SOIL = Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.FARMLAND, Blocks.DIRT_PATH);

    enum Status {
        DONE,
        /** There is room for it, or a part of it is there. */
        MISSING,
        /** The right block, but not placed the right way. */
        TURNED,
        /** Something else is there. */
        WRONG
    }

    /** What to place, from the bottom up. */
    private final Map<BlockPos, BlockState> plan = new LinkedHashMap<>();
    /** All places where something will be, with those that come along with another, such as the upper half of a door. */
    private final Map<BlockPos, BlockState> filled = new HashMap<>();
    /** Lowest and highest place of each column. */
    private final Map<Long, int[]> columns = new HashMap<>();
    /** What can't be placed by hand, such as water, and how often it occurs. */
    private final Map<String, Integer> leftOut = new TreeMap<>();
    /** Free places in and around the building with a way to the outside, or null as long as nobody has asked. */
    private Set<BlockPos> open;
    private final BlockPos low;
    private final BlockPos high;

    /** @param feet the block that the middle of the lowest layer goes to */
    Blueprint(Schematic schematic, BlockPos feet) {
        BlockPos size = schematic.size();
        low = feet.offset(-(size.getX() / 2), 0, -(size.getZ() / 2));
        high = low.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        List<BlockPos> places = new ArrayList<>(schematic.blocks().keySet());
        places.sort((a, b) -> a.getY() != b.getY() ? a.getY() - b.getY() : a.compareTo(b));
        for (BlockPos p : places) {
            BlockState state = schematic.blocks().get(p);
            BlockPos pos = low.offset(p);
            if (!isPlaceable(state)) {
                if (!comesAlong(state)) {
                    leftOut.merge(state.getBlock().getName().getString(), 1, Integer::sum);
                    continue;
                }
            } else {
                plan.put(pos, state);
            }
            filled.put(pos, state);
            int[] range = columns.computeIfAbsent(column(pos.getX(), pos.getZ()), c -> new int[] {pos.getY(), pos.getY()});
            range[1] = pos.getY();
        }
    }

    private static long column(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    Map<BlockPos, BlockState> plan() {
        return plan;
    }

    Map<String, Integer> leftOut() {
        return leftOut;
    }

    BlockPos low() {
        return low;
    }

    BlockPos high() {
        return high;
    }

    /** From the lowest layer of the schematic to the highest block, which can be well below the top of the schematic. */
    int height() {
        return columns.values().stream().mapToInt(range -> range[1]).max().orElse(low.getY()) - low.getY() + 1;
    }

    boolean fills(BlockPos pos) {
        return filled.containsKey(pos);
    }

    /** From the lowest to the highest block of a column, or null when nothing is there. */
    int[] column(BlockPos pos) {
        return columns.get(column(pos.getX(), pos.getZ()));
    }

    /** Whether a free place has nothing but blocks of the building around it, without a door or anything else to get through, so that nobody gets there in the end. */
    boolean encloses(BlockPos pos) {
        if (open == null) {
            open = new HashSet<>();
            BlockPos from = low.offset(-1, -1, -1), to = high.offset(1, 1, 1);
            Deque<BlockPos> queue = new ArrayDeque<>(List.of(from));
            open.add(from);
            while (!queue.isEmpty()) {
                BlockPos p = queue.poll();
                for (Direction d : Direction.values()) {
                    BlockPos next = p.relative(d);
                    if (next.getX() >= from.getX() && next.getX() <= to.getX() && next.getY() >= from.getY() && next.getY() <= to.getY()
                            && next.getZ() >= from.getZ() && next.getZ() <= to.getZ() && isWay(next) && open.add(next)) {
                        queue.add(next);
                    }
                }
            }
        }
        return pos.getX() >= low.getX() && pos.getX() <= high.getX() && pos.getY() >= low.getY() && pos.getY() <= high.getY()
                && pos.getZ() >= low.getZ() && pos.getZ() <= high.getZ() && !open.contains(pos);
    }

    /** Whether a player gets through this place once everything stands. */
    private boolean isWay(BlockPos pos) {
        BlockState state = filled.get(pos);
        if (state == null || state.is(BlockTags.CLIMBABLE) || state.getBlock() instanceof CarpetBlock || state.getBlock() instanceof FenceGateBlock) {
            return true;
        }
        if (state.getBlock() instanceof DoorBlock door) {
            return door.type().canOpenByHand();
        }
        return state.getBlock() instanceof TrapDoorBlock ? !state.is(Blocks.IRON_TRAPDOOR)
                : state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos).isEmpty();
    }

    Set<Long> columns() {
        return columns.keySet();
    }

    // Kinds of blocks

    /** The second half of something that is placed as a whole. */
    private static boolean comesAlong(BlockState state) {
        return state.getValueOrElse(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER) == DoubleBlockHalf.UPPER
                || state.getValueOrElse(BlockStateProperties.BED_PART, BedPart.FOOT) == BedPart.HEAD || state.is(Blocks.PISTON_HEAD);
    }

    private static boolean isPlaceable(BlockState state) {
        return !comesAlong(state) && (state.getBlock().asItem() instanceof BlockItem || potted(state) != null);
    }

    /** The plant in a flower pot, or null. */
    static Block potted(BlockState state) {
        return state.getBlock() instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR ? pot.getPotted() : null;
    }

    static boolean isSoil(BlockState state) {
        return SOIL.contains(state.getBlock());
    }

    private static boolean hasFaces(BlockState state) {
        return state.getBlock() instanceof MultifaceBlock || state.getBlock() instanceof VineBlock;
    }

    private static boolean isSame(BlockState there, BlockState wanted) {
        return there.is(wanted.getBlock()) || isSoil(there) && isSoil(wanted);
    }

    /** What to place next at a spot where this is already. */
    static Item item(BlockState there, BlockState wanted) {
        Block plant = potted(wanted);
        return plant == null ? wanted.getBlock().asItem() : there.is(Blocks.FLOWER_POT) ? plant.asItem() : Items.FLOWER_POT;
    }

    /** What is needed to go on from what is there. */
    static Map<Item, Integer> materials(BlockState there, BlockState wanted) {
        Block plant = potted(wanted);
        if (plant != null) {
            return there.is(Blocks.FLOWER_POT) ? Map.of(plant.asItem(), 1) : Map.of(Items.FLOWER_POT, 1, plant.asItem(), 1);
        }
        Item item = isSoil(wanted) ? Items.DIRT : wanted.getBlock().asItem();
        return Map.of(item, Math.max(1, amount(wanted) - (isSame(there, wanted) ? amount(there) : 0)));
    }

    /** How many items this state is made of. */
    private static int amount(BlockState state) {
        if (hasFaces(state)) {
            return (int) state.getProperties().stream().filter(p -> isFace(state, p)).count();
        }
        if (state.getValueOrElse(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM) == SlabType.DOUBLE) {
            return 2;
        }
        return COUNTS.stream().filter(state::hasProperty).mapToInt(state::getValue).findFirst().orElse(1);
    }

    private static boolean isFace(BlockState state, Property<?> property) {
        return FACES.contains(property.getName()) && state.getValue(property) == Boolean.TRUE;
    }

    /** Whether everything that a player chooses is as planned. */
    private static boolean looksLike(BlockState there, BlockState wanted) {
        if (isSoil(wanted)) {
            return true;
        }
        for (Property<?> property : wanted.getProperties()) {
            // Whether a chest is half of a large one depends on the chest beside it.
            boolean chosen = CHOSEN.contains(property.getName()) && property != BlockStateProperties.CHEST_TYPE;
            if (chosen && !there.getValue(property).equals(wanted.getValue(property))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDoubleSlab(BlockState state) {
        return state.getValueOrElse(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM) == SlabType.DOUBLE;
    }

    static Status status(BlockState there, BlockState wanted) {
        if (potted(wanted) != null && there.is(Blocks.FLOWER_POT)) {
            return Status.MISSING;
        }
        if (!isSame(there, wanted)) {
            return there.canBeReplaced() ? Status.MISSING : Status.WRONG;
        }
        if (hasFaces(wanted)) {
            return wanted.getProperties().stream().allMatch(p -> !isFace(wanted, p) || isFace(there, p)) ? Status.DONE : Status.MISSING;
        }
        if (amount(there) < amount(wanted)) {
            return Status.MISSING;
        }
        return looksLike(there, wanted) ? Status.DONE : Status.TURNED;
    }

    /**
     * Whether placing something that gives this state gets closer to what is planned.
     *
     * @param loose whether it may face another way
     */
    static boolean leadsTo(BlockState there, BlockState next, BlockState wanted, boolean loose) {
        if (potted(wanted) != null) {
            return next.is(Blocks.FLOWER_POT);
        }
        if (!isSame(next, wanted)) {
            return false;
        }
        if (hasFaces(wanted)) {
            return !next.equals(there) && wanted.getProperties().stream().allMatch(p -> !isFace(next, p) || isFace(wanted, p));
        }
        int now = there.is(wanted.getBlock()) ? amount(there) : 0;
        if (amount(next) <= now || amount(next) > amount(wanted)) {
            return false;
        }
        return loose || isDoubleSlab(wanted) || looksLike(next, wanted);
    }

    /** Whether the direction in which the player looks makes a difference. */
    static boolean dependsOnLook(BlockState wanted) {
        return wanted.getProperties().stream().anyMatch(p -> Set.of("facing", "rotation", "orientation").contains(p.getName()));
    }

    /** Whether a player can place it in more than one way. */
    static boolean isTurnable(BlockState wanted) {
        return wanted.getProperties().stream().anyMatch(p -> CHOSEN.contains(p.getName()));
    }

    /** The sides at which there must be a block for this one to stay there, as bits in the order of {@link Direction}. */
    static int needs(BlockState state, Level level, BlockPos pos) {
        return state.getBlock() instanceof Fallable || !state.canSurvive(level, pos) ? 1 << heldAt(state).ordinal() : 0;
    }

    /** Whether there is something where this one hangs from or stands on. */
    static boolean isHeld(BlockState state, Level level, BlockPos pos) {
        return !level.getBlockState(pos.relative(heldAt(state))).canBeReplaced();
    }

    /** The side that something hangs from or stands on. */
    private static Direction heldAt(BlockState state) {
        if (state.hasProperty(BlockStateProperties.HANGING)) {
            return state.getValue(BlockStateProperties.HANGING) ? Direction.UP : Direction.DOWN;
        }
        if (state.hasProperty(BlockStateProperties.ATTACH_FACE) && state.getValue(BlockStateProperties.ATTACH_FACE) != AttachFace.WALL) {
            return state.getValue(BlockStateProperties.ATTACH_FACE) == AttachFace.CEILING ? Direction.UP : Direction.DOWN;
        }
        boolean wall = state.hasProperty(BlockStateProperties.ATTACH_FACE) || state.getBlock() instanceof LadderBlock || state.getBlock() instanceof WallTorchBlock
                || state.getBlock() instanceof WallSignBlock || state.getBlock() instanceof WallBannerBlock;
        return wall ? state.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite() : Direction.DOWN;
    }

    /** From where something that needs another block can be placed as planned, once that is there. See {@link Placement#ways}. */
    static int[] waysOnceHeld(BlockState state) {
        int[] ways = new int[6];
        Direction side = heldAt(state);
        ways[side.ordinal()] = side == Direction.DOWN && state.getBlock() instanceof DoorBlock ? 0x11 << state.getValue(DoorBlock.FACING).get2DDataValue() : 0xFFF;
        return ways;
    }

    static boolean isChest(BlockState state) {
        return state.getBlock() instanceof ChestBlock;
    }
}
