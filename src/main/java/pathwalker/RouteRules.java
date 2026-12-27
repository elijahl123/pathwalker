package pathwalker;

import java.util.concurrent.ConcurrentHashMap;

import baritone.api.IBaritone;
import baritone.api.pathing.movement.ActionCosts;
import baritone.cache.WorldData;
import baritone.pathing.movement.CalculationContext;
import baritone.utils.BlockStateInterface;
import baritone.utils.ToolSet;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;

import pathwalker.core.Cell;
import pathwalker.core.Costs;

/**
 * What Baritone's search may do and what it costs, by the settings, areas and jobs of this mod. This only keeps it from
 * planning what is forbidden. What it really does goes through {@link Gate}.
 */
final class RouteRules extends CalculationContext {
    private final WorldView view;
    private final WorldView steady;
    /** For the thread that searches. It remembers places, which the world may have changed when the game asks. */
    private final SearchWorld remembered;
    private final Thread game = Thread.currentThread();

    /**
     * @param places whether there are blocks that may be placed
     * @param bucket whether long falls into poured out water are possible
     * @param sprint whether the player may and can sprint
     */
    RouteRules(IBaritone baritone, LocalPlayer player, WorldView view, boolean places, boolean bucket, boolean sprint) {
        super(baritone, true, player.level(), (WorldData) baritone.getPlayerContext().worldData(),
                new BlockStateInterface(baritone.getPlayerContext(), true), new Speeds(player), places, bucket, sprint, frostWalker(player),
                (float) player.getAttributeValue(Attributes.WATER_MOVEMENT_EFFICIENCY));
        this.view = view;
        steady = view.still();
        remembered = new SearchWorld(steady);
    }

    private static int frostWalker(LocalPlayer player) {
        return EnchantmentHelper.getItemEnchantmentLevel(player.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.FROST_WALKER), player.getItemBySlot(EquipmentSlot.FEET));
    }

    private boolean isLive() {
        return Thread.currentThread() == game;
    }

    private Cell cell(int x, int y, int z) {
        if (isLive()) {
            return view.now(x, y, z);
        }
        synchronized (remembered) {
            // One search may still be on its way out when the next begins.
            return remembered.get(x, y, z);
        }
    }

    @Override
    public double breakCostMultiplierAt(int x, int y, int z, BlockState current) {
        if (isLoose(x, y - 1, z)) {
            // Baritone looks at what is above and beside a block, but not at the floor that comes down with it.
            return ActionCosts.COST_INF;
        }
        Cell cell = cell(x, y, z);
        if (cell.breakTicks() != Cell.NEVER) {
            return cell.effort();
        }
        // What the player could just walk through, such as grass, isn't known as breakable here.
        return cell.passable() && !cell.danger() && (isLive() ? view : steady).mayClear(current, new BlockPos(x, y, z)) ? 1 : ActionCosts.COST_INF;
    }

    /** Whether this is sand or gravel over a hole, which stays up only until a block next to it changes. */
    private boolean isLoose(int x, int y, int z) {
        int down = y;
        while (cell(x, down, z).falling()) {
            down--;
        }
        return down < y && cell(x, down, z).passable();
    }

    @Override
    public double costOfPlacingAt(int x, int y, int z, BlockState current) {
        if (isLive() && !current.canBeReplaced()) {
            // Baritone asks again in the middle of a step, when the block may just have been placed.
            return placeBlockCost;
        }
        if (!hasThrowaway || !worldBorder.canPlaceAt(x, z) || !mayPlace(x, y, z)) {
            return ActionCosts.COST_INF;
        }
        return placeBlockCost;
    }

    private boolean mayPlace(int x, int y, int z) {
        if (isLive()) {
            return view.canPlace(x, y, z);
        }
        synchronized (remembered) {
            return remembered.canPlace(x, y, z);
        }
    }

    /** Not marked as overriding anything: a Baritone without this simply doesn't ask, and then the landing itself is refused. */
    public double placeBucketCostAt(int x, int y, int z) {
        if (isLive()) {
            return view.canPour(x, y, z) ? Costs.BUCKET : ActionCosts.COST_INF;
        }
        synchronized (remembered) {
            return remembered.canPour(x, y, z) ? Costs.BUCKET : ActionCosts.COST_INF;
        }
    }

    /** Not the vines on a tree that is being cut, for example, which may be gone at any moment. */
    public boolean canClimbAt(int x, int y, int z) {
        return cell(x, y, z).climbable();
    }

    /** Fields, which are ruined by that. Not marked as overriding anything either. */
    public double costOfLandingOn(int x, int y, int z, BlockState state) {
        return cell(x, y, z).soft() ? Costs.TRAMPLING : 0;
    }

    /** Places near monsters, spreading lava and the like. Not marked as overriding anything either. */
    public double costMultiplierAt(int x, int y, int z) {
        if (isLive()) {
            return view.risk(x, y, z);
        }
        synchronized (remembered) {
            return remembered.risk(x, y, z);
        }
    }

    @Override
    public boolean isPossiblyProtected(int x, int y, int z) {
        return (isLive() ? view : steady).isOffLimits(new BlockPos(x, y, z));
    }

    /** How fast blocks break with the best tool of the whole inventory, not only of the hotbar. */
    private static final class Speeds extends ToolSet {
        private final Toolbox tools;
        private final ConcurrentHashMap<BlockState, Double> known = new ConcurrentHashMap<>();

        Speeds(LocalPlayer player) {
            super(player);
            tools = new Toolbox(player, true);
        }

        @Override
        public double getStrVsBlock(BlockState state) {
            return known.computeIfAbsent(state, s -> {
                float hardness = s.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                double ticks = hardness < 0 ? Double.POSITIVE_INFINITY : tools.breakTicks(s, hardness);
                return Double.isInfinite(ticks) ? -1 : 1 / Math.max(1, ticks);
            });
        }
    }
}
