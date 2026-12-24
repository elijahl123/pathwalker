package pathwalker;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import pathwalker.core.Cell;
import pathwalker.core.CellCache;
import pathwalker.core.CellSource;
import pathwalker.core.Goal;

/**
 * The world for a single search. Remembers every block that it has looked at. Reads the loaded chunks until
 * {@link #copy}, and copies of them from then on, so that the search can go on in the background.
 */
final class SearchWorld implements CellSource, Goal.Heights {
    private static final Cell VOID = Cell.solid(Cell.NEVER);

    private final WorldView view;
    private final Toolbox tools;
    private final int lowest;
    private final int highest;
    private final boolean fastLava;
    private final boolean evaporates;
    private final CellCache cache = new CellCache();
    private final Reference2ObjectOpenHashMap<BlockState, Cell> byState = new Reference2ObjectOpenHashMap<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private Terrain terrain;

    SearchWorld(WorldView view) {
        this.view = view;
        tools = view.toolbox();
        lowest = view.level().getMinY();
        highest = view.level().getMaxY();
        fastLava = view.level().environmentAttributes().getDimensionValue(EnvironmentAttributes.FAST_LAVA);
        evaporates = view.level().environmentAttributes().getDimensionValue(EnvironmentAttributes.WATER_EVAPORATES);
        terrain = new Terrain.Live(view.level());
    }

    /** Reads from copies from now on, which the caller has to go on making. Null when this world has to be read directly. */
    Terrain.Copy copy(int x, int z, boolean withHeights) {
        if (!view.isSteady()) {
            return null;
        }
        Terrain.Copy copy = new Terrain.Copy(view.level(), x, z, withHeights);
        terrain = copy;
        return copy;
    }

    @Override
    public Cell get(int x, int y, int z) {
        if (y < lowest) {
            return VOID;
        }
        if (y > highest) {
            return Cell.AIR;
        }
        Cell cell = cache.get(x, y, z);
        if (cell == null) {
            cell = read(x, y, z);
            cache.put(x, y, z, cell);
        }
        return cell;
    }

    private Cell read(int x, int y, int z) {
        BlockState state = terrain.block(x, y, z);
        if (state == null) {
            return Cell.UNLOADED;
        }
        Cell cell = byState.get(state);
        if (cell == null) {
            cell = view.describe(state, EmptyBlockGetter.INSTANCE, cursor.set(x, y, z), tools);
            byState.put(state, cell);
        }
        return view.isOffLimits(cursor.set(x, y, z)) ? cell.unbreakable() : cell;
    }

    @Override
    public boolean canPour(int x, int y, int z) {
        return view.canPour(terrain, evaporates, x, y, z);
    }

    @Override
    public boolean canPlace(int x, int y, int z) {
        return view.canPlace(terrain, get(x, y, z), x, y, z);
    }

    @Override
    public double risk(int x, int y, int z) {
        return view.risk(terrain, fastLava, x, y, z);
    }

    @Override
    public int at(int x, int z) {
        return terrain.surface(x, z);
    }
}
