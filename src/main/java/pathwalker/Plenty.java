package pathwalker;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Tells blocks that the ground is made of, such as stone and dirt, from those that have to be looked for, such as ores
 * and logs. Where there is one of the first kind there are many, so it doesn't matter which of them are taken.
 */
final class Plenty {
    private static final List<TagKey<Block>> TAGS = List.of(BlockTags.BASE_STONE_OVERWORLD, BlockTags.BASE_STONE_NETHER,
            BlockTags.SUBSTRATE_OVERWORLD, BlockTags.SAND, BlockTags.BADLANDS_TERRACOTTA);
    private static final Set<Block> OTHERS = Set.of(Blocks.COBBLESTONE, Blocks.COBBLED_DEEPSLATE, Blocks.GRAVEL, Blocks.SANDSTONE,
            Blocks.RED_SANDSTONE, Blocks.CALCITE, Blocks.SMOOTH_BASALT, Blocks.END_STONE, Blocks.SOUL_SAND, Blocks.SOUL_SOIL,
            Blocks.SNOW_BLOCK, Blocks.PACKED_ICE);
    private static final Set<Block> RARE = Set.of(Blocks.SUSPICIOUS_SAND, Blocks.MUDDY_MANGROVE_ROOTS);

    private Plenty() { }

    static boolean is(Block block) {
        return !RARE.contains(block) && (OTHERS.contains(block) || TAGS.stream().anyMatch(block.defaultBlockState()::is));
    }

    /** Other blocks of the ground that give the same when broken with what the player has, such as stone for cobblestone. */
    static Set<Block> sources(LocalPlayer player, Set<Block> blocks) {
        Set<Item> items = new HashSet<>();
        blocks.stream().filter(Plenty::is).forEach(b -> items.add(b.asItem()));
        Set<Block> found = new HashSet<>();
        if (items.isEmpty()) {
            return found;
        }
        for (Block block : BuiltInRegistries.BLOCK) {
            if (!blocks.contains(block) && is(block)) {
                found.add(block);
            }
        }
        Drops.read(found);
        found.removeIf(b -> !items.contains(Drops.of(b)) || !Tools.canHarvest(player, b.defaultBlockState(), true));
        return found;
    }
}
