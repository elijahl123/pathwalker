package pathwalker;

import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Reads block names such as {@code diamond_ore}, {@code minecraft:chest} or {@code #minecraft:logs}. */
final class BlockMatcher {
    private BlockMatcher() { }

    /** The full form of a name, or empty when no such block or tag exists. */
    static Optional<String> normalize(String text) {
        boolean tag = text.startsWith("#");
        Identifier id = Identifier.tryParse(tag ? text.substring(1) : text);
        if (id == null) {
            return Optional.empty();
        }
        if (tag) {
            TagKey<Block> key = TagKey.create(Registries.BLOCK, id);
            return BuiltInRegistries.BLOCK.get(key).isPresent() ? Optional.of("#" + id) : Optional.empty();
        }
        return BuiltInRegistries.BLOCK.containsKey(id) ? Optional.of(id.toString()) : Optional.empty();
    }

    /** Matches a name in its full form. A name that no longer exists matches nothing. */
    static Predicate<BlockState> matcher(String name) {
        if (name.startsWith("#")) {
            Identifier id = Identifier.tryParse(name.substring(1));
            if (id == null) {
                return state -> false;
            }
            TagKey<Block> key = TagKey.create(Registries.BLOCK, id);
            return state -> state.is(key);
        }
        Block block = BuiltInRegistries.BLOCK.getOptional(Identifier.tryParse(name)).orElse(null);
        return state -> state.getBlock() == block;
    }
}
