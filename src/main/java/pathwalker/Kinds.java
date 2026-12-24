package pathwalker;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;

/** The kinds of structure or biome that a name in a command stands for. */
record Kinds<T>(String name, HolderSet<T> set) {
    /**
     * Finds a kind, or a tag with "#" in front. The "#" can be left out where nothing else has that name, and for
     * families such as "village", which has a kind of its own for every biome.
     */
    static <T> Optional<Kinds<T>> find(HolderLookup<T> all, ResourceKey<? extends Registry<T>> registry, String text) {
        boolean tagged = text.startsWith("#");
        Identifier id = Identifier.tryParse(tagged ? text.substring(1) : text);
        if (id == null) {
            return Optional.empty();
        }
        Optional<HolderSet.Named<T>> tag = all.get(TagKey.create(registry, id)).filter(set -> set.size() > 0);
        if (tag.isPresent() && (tagged || isFamily(tag.get()))) {
            return tag.map(set -> new Kinds<>(tagged ? "#" + id : id.toString(), set));
        }
        Optional<Holder.Reference<T>> one = tagged ? Optional.empty() : all.get(ResourceKey.create(registry, id));
        if (one.isPresent()) {
            return one.map(holder -> new Kinds<>(id.toString(), HolderSet.direct(holder)));
        }
        return tag.map(set -> new Kinds<>("#" + id, set));
    }

    static <T> CompletableFuture<Suggestions> suggest(HolderLookup<T> all, SuggestionsBuilder builder) {
        if (all == null) {
            return Suggestions.empty();
        }
        if (builder.getRemaining().startsWith("#")) {
            return SuggestionContext.suggestResource(all.listTags().map(tag -> tag.key().location()), builder, "#");
        }
        return SuggestionContext.suggestResource(Stream.concat(all.listElementIds().map(ResourceKey::identifier),
                all.listTags().filter(Kinds::isFamily).map(tag -> tag.key().location())).distinct(), builder);
    }

    /** Whether all members carry the name of the tag in theirs, as village_plains and village_desert do. */
    private static <T> boolean isFamily(HolderSet.Named<T> tag) {
        return tag.size() > 0 && tag.stream().allMatch(holder -> holder.unwrapKey()
                .filter(key -> key.identifier().getPath().contains(tag.key().location().getPath())).isPresent());
    }
}
