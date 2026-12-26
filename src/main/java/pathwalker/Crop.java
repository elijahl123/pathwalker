package pathwalker;

import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AttachedStemBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.TorchflowerCropBlock;
import net.minecraft.world.level.block.state.BlockState;

/** The kinds of plants that are worth harvesting again and again, by what has to be done with them. */
enum Crop {
    /** Wheat, carrots, potatoes and beetroots. */
    FIELD,
    WART,
    COCOA,
    /** Berries, which are picked from a plant that stays. */
    BERRIES,
    /** All but the lowest block is cut, which grows again. */
    CANE,
    /** Melons and pumpkins that hang on a stem. */
    FRUIT;

    /** What kind this is, ripe or not, or null when it is none of them. */
    static Crop of(BlockState state) {
        // Torchflowers don't give any seeds back, and pitcher plants don't either.
        if (state.getBlock() instanceof CropBlock) {
            return state.getBlock() instanceof TorchflowerCropBlock ? null : FIELD;
        }
        if (state.getBlock() instanceof NetherWartBlock) {
            return WART;
        }
        if (state.getBlock() instanceof CocoaBlock) {
            return COCOA;
        }
        if (state.getBlock() instanceof SweetBerryBushBlock || state.getBlock() instanceof CaveVines) {
            return BERRIES;
        }
        if (state.is(Blocks.SUGAR_CANE)) {
            return CANE;
        }
        return state.is(Blocks.MELON) || state.is(Blocks.PUMPKIN) ? FRUIT : null;
    }

    boolean isRipe(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return switch (this) {
            case FIELD -> ((CropBlock) state.getBlock()).isMaxAge(state);
            case WART -> state.getValue(NetherWartBlock.AGE) == NetherWartBlock.MAX_AGE;
            case COCOA -> state.getValue(CocoaBlock.AGE) == CocoaBlock.MAX_AGE;
            case BERRIES -> CaveVines.hasGlowBerries(state) || state.getBlock() instanceof SweetBerryBushBlock
                    && state.getValue(SweetBerryBushBlock.AGE) == SweetBerryBushBlock.MAX_AGE;
            // The second block. What is above comes down with it.
            case CANE -> level.getBlockState(pos.below()).is(Blocks.SUGAR_CANE) && !level.getBlockState(pos.below(2)).is(Blocks.SUGAR_CANE);
            case FRUIT -> hangsOnStem(level, pos, state);
        };
    }

    private static boolean hangsOnStem(Level level, BlockPos pos, BlockState fruit) {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockState stem = level.getBlockState(pos.relative(d));
            if (stem.is(fruit.is(Blocks.MELON) ? Blocks.ATTACHED_MELON_STEM : Blocks.ATTACHED_PUMPKIN_STEM)
                    && stem.getValue(AttachedStemBlock.FACING) == d.getOpposite()) {
                return true;
            }
        }
        return false;
    }

    /** Whether it takes a right-click instead of breaking it. */
    boolean isPicked() {
        return this == BERRIES;
    }

    boolean isReplanted() {
        return this == FIELD || this == WART || this == COCOA;
    }

    /** What to plant to get this again. */
    Item seed(BlockState was) {
        return was.getBlock().asItem();
    }

    /** What falls when it is harvested. Now and then there is a poisonous potato as well. */
    Set<Item> gives(BlockState was) {
        if (this == FRUIT) {
            return Set.of(was.is(Blocks.MELON) ? Items.MELON_SLICE : Items.PUMPKIN);
        }
        Item seed = seed(was);
        return was.is(Blocks.WHEAT) ? Set.of(seed, Items.WHEAT) : was.is(Blocks.BEETROOTS) ? Set.of(seed, Items.BEETROOT) : Set.of(seed);
    }

    /** What stands there after planting. */
    BlockState young(BlockState was) {
        BlockState young = was.getBlock().defaultBlockState();
        return this == COCOA ? young.setValue(CocoaBlock.FACING, was.getValue(CocoaBlock.FACING)) : young;
    }

    /** Which side of the ground, or of the log it grows on, to click on. */
    Direction side(BlockState was) {
        return this == COCOA ? was.getValue(CocoaBlock.FACING).getOpposite() : Direction.UP;
    }
}
