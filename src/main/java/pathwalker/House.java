package pathwalker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MushroomBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.state.BlockState;
import pathwalker.core.Pos;

/**
 * The plan of the starter home: 5 by 5 blocks around a waypoint, with the door to the south.
 * <pre>
 *   L P P P L      L log, P planks
 *   P B . C P      B bed, C double chest
 *   P B . C P      T crafting table, F furnace
 *   P T . F P      D door
 *   L P D P L
 * </pre>
 */
final class House {
    /** Blocks from the middle to the walls. */
    static final int RADIUS = 2;
    private static final int HEIGHT = 3;
    /** How far the ground may lie below the floor. */
    private static final int MAX_GAP = 2;
    private static final Set<Direction> ANY = Set.of();

    /**
     * One thing to place.
     *
     * @param item    what to place, or null for a bed of any colour
     * @param looking which ways the player may look while placing it, or none when that doesn't matter
     * @param upright whether it must be placed on top of the block below it
     */
    record Piece(BlockPos pos, Item item, Predicate<BlockState> matcher, Set<Direction> looking, boolean upright) {
        boolean isDone(Level level) {
            return matcher.test(level.getBlockState(pos));
        }
    }

    private final BlockPos middle;
    /** Groups of pieces, each to be finished before the next one is begun. */
    private final List<List<Piece>> stages = new ArrayList<>();
    /** What belongs in the places that don't stay empty. */
    private final Map<BlockPos, Predicate<BlockState>> plan = new HashMap<>();

    House(BlockPos middle) {
        this.middle = middle;
        layer(-1, false);
        for (int y = 0; y < HEIGHT; y++) {
            layer(y, true);
        }
        // The bed comes first, since its foot is placed from where the crafting table goes.
        stage(new Piece(at(-1, 0, 0), null, state -> state.is(BlockTags.BEDS), Set.of(Direction.NORTH), true));
        also(at(-1, 0, -1), state -> state.is(BlockTags.BEDS));
        stage(piece(1, 0, 0, Items.CHEST, Blocks.CHEST, Set.of(Direction.EAST), true));
        stage(piece(1, 0, -1, Items.CHEST, Blocks.CHEST, Set.of(Direction.EAST), true));
        stage(piece(1, 0, 1, Items.FURNACE, Blocks.FURNACE, Set.of(Direction.EAST), true));
        stage(piece(-1, 0, 1, Items.CRAFTING_TABLE, Blocks.CRAFTING_TABLE, ANY, true));
        // The roof goes from the outside in, so that all of it can be placed from inside. That takes a jump from on top
        // of the furniture for the corners.
        List<Piece> corners = new ArrayList<>(), edges = new ArrayList<>(), rest = new ArrayList<>();
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                (isCorner(x, z) ? corners : isWall(x, z) ? edges : rest).add(planks(x, HEIGHT, z));
            }
        }
        stage(corners.toArray(Piece[]::new));
        stage(edges.toArray(Piece[]::new));
        stage(rest.toArray(Piece[]::new));
        stage(piece(0, 0, RADIUS, Items.OAK_DOOR, Blocks.OAK_DOOR, Set.of(Direction.NORTH, Direction.SOUTH), true));
        also(at(0, 1, RADIUS), state -> state.is(Blocks.OAK_DOOR));
    }

    private void layer(int y, boolean wall) {
        List<Piece> pieces = new ArrayList<>();
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                boolean doorway = x == 0 && z == RADIUS && y < 2;
                if (!wall) {
                    pieces.add(planks(x, y, z));
                } else if (isCorner(x, z)) {
                    pieces.add(piece(x, y, z, Items.OAK_LOG, Blocks.OAK_LOG, ANY, true));
                } else if (isWall(x, z) && !doorway) {
                    pieces.add(planks(x, y, z));
                }
            }
        }
        stage(pieces.toArray(Piece[]::new));
    }

    private static boolean isCorner(int x, int z) {
        return Math.abs(x) == RADIUS && Math.abs(z) == RADIUS;
    }

    private static boolean isWall(int x, int z) {
        return Math.abs(x) == RADIUS || Math.abs(z) == RADIUS;
    }

    private Piece planks(int x, int y, int z) {
        return piece(x, y, z, Items.OAK_PLANKS, Blocks.OAK_PLANKS, ANY, false);
    }

    private Piece piece(int x, int y, int z, Item item, Block block, Set<Direction> looking, boolean upright) {
        return new Piece(at(x, y, z), item, state -> state.is(block), looking, upright);
    }

    private BlockPos at(int x, int y, int z) {
        return middle.offset(x, y, z);
    }

    private void stage(Piece... pieces) {
        stages.add(List.of(pieces));
        for (Piece piece : pieces) {
            also(piece.pos, piece.matcher);
        }
    }

    private void also(BlockPos pos, Predicate<BlockState> matcher) {
        plan.put(pos, matcher);
    }

    BlockPos middle() {
        return middle;
    }

    /** Whether this is a part of the house, its inside or the step in front of the door. */
    boolean contains(BlockPos p) {
        int x = p.getX() - middle.getX(), y = p.getY() - middle.getY(), z = p.getZ() - middle.getZ();
        return Math.abs(x) <= RADIUS && Math.abs(z) <= RADIUS && y >= -1 && y <= HEIGHT
                || x == 0 && z == RADIUS + 1 && y >= 0 && y <= 1;
    }

    private Iterable<BlockPos> places() {
        return BlockPos.betweenClosed(at(-RADIUS, -1, -RADIUS), at(RADIUS, HEIGHT, RADIUS + 1));
    }

    boolean isLoaded(Level level) {
        for (int x = -RADIUS - 1; x <= RADIUS + 1; x += 2 * RADIUS + 2) {
            for (int z = -RADIUS - 1; z <= RADIUS + 1; z += 2 * RADIUS + 2) {
                if (level.getChunkSource().getChunkNow(middle.getX() + x >> 4, middle.getZ() + z >> 4) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    /** All that is still to be placed, in the order of the stages. */
    List<Piece> missing(Level level) {
        return stages.stream().flatMap(List::stream).filter(p -> !p.isDone(level)).toList();
    }

    /** What is left of the first stage that is not finished. */
    List<Piece> next(Level level) {
        return stages.stream().map(stage -> stage.stream().filter(p -> !p.isDone(level)).toList())
                .filter(stage -> !stage.isEmpty()).findFirst().orElse(List.of());
    }

    /** Blocks that have to go: first those above the floor from the top down, then those in the floor. */
    List<BlockPos> inTheWay(Level level) {
        for (int y = HEIGHT; y >= -1; y--) {
            List<BlockPos> found = new ArrayList<>();
            for (BlockPos p : BlockPos.betweenClosed(at(-RADIUS, y, -RADIUS), at(RADIUS, y, RADIUS + 1))) {
                if (contains(p) && isInTheWay(level, p)) {
                    found.add(p.immutable());
                }
            }
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    private boolean isInTheWay(Level level, BlockPos p) {
        BlockState state = level.getBlockState(p);
        if (state.isAir()) {
            return false;
        }
        // The trunk of a tree can pass for a corner, but then the ground below it could not be reached any more.
        boolean coversGround = p.getY() == middle.getY() && contains(p.below()) && isInTheWay(level, p.below());
        return coversGround || !plan.getOrDefault(p, s -> false).test(state);
    }

    /** All blocks that have to go. */
    Set<BlockPos> allInTheWay(Level level) {
        Set<BlockPos> found = new HashSet<>();
        for (BlockPos p : places()) {
            if (contains(p) && isInTheWay(level, p)) {
                found.add(p.immutable());
            }
        }
        return found;
    }

    /**
     * Why the house can't be built here, or null when it can.
     *
     * @param natural places that are known to hold natural blocks. A trunk can't be told from a pillar any more once
     *                its leaves are gone
     */
    String problem(Level level, Predicate<BlockState> isProtected, Set<BlockPos> natural) {
        if (middle.getY() - 1 <= level.getMinY() || middle.getY() + HEIGHT >= level.getMaxY()) {
            return "The waypoint is too close to the end of the world.";
        }
        for (BlockPos p : BlockPos.betweenClosed(at(-RADIUS - 1, -2, -RADIUS - 1), at(RADIUS + 1, HEIGHT, RADIUS + 1))) {
            if (!level.getFluidState(p).isEmpty()) {
                return "There is water or lava too close, at " + p.toShortString() + ".";
            }
        }
        for (BlockPos p : places()) {
            if (!contains(p) || !isInTheWay(level, p)) {
                continue;
            }
            BlockState state = level.getBlockState(p);
            String name = state.getBlock().getName().getString();
            if (isProtected.test(state)) {
                return name + " at " + p.toShortString() + " is in the way, and it is protected.";
            }
            if (!natural.contains(p) && !isNatural(level, p, state)) {
                return name + " at " + p.toShortString() + " is in the way. I only clear away natural blocks.";
            }
        }
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                int gap = 0;
                while (gap <= MAX_GAP && level.getBlockState(at(x, -2 - gap, z)).getCollisionShape(level, at(x, -2 - gap, z)).isEmpty()) {
                    gap++;
                }
                if (gap > MAX_GAP && !plan.get(at(x, -1, z)).test(level.getBlockState(at(x, -1, z)))) {
                    return "The ground is too uneven. It drops away at " + at(x, -1, z).toShortString() + ".";
                }
            }
        }
        return null;
    }

    /** Whether a block is part of the landscape, as opposed to something that a player may have put there. */
    private static boolean isNatural(Level level, BlockPos p, BlockState state) {
        if (state.is(BlockTags.LOGS)) {
            return CraftingJob.isTree(level, new Pos(p.getX(), p.getY(), p.getZ()));
        }
        return state.canBeReplaced() || state.is(BlockTags.SUBSTRATE_OVERWORLD) || state.is(BlockTags.SAND)
                || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.SNOW) || state.is(BlockTags.ORES)
                || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS) || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.BADLANDS_TERRACOTTA) || state.is(BlockTags.ICE)
                || state.getBlock() instanceof VegetationBlock || state.getBlock() instanceof MushroomBlock
                || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY) || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.CALCITE) || state.is(Blocks.SUGAR_CANE) || state.is(Blocks.CACTUS)
                || state.is(Blocks.PUMPKIN) || state.is(Blocks.MELON);
    }
}
