package pathwalker;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

/**
 * What blocks drop when they are mined with a common tool. The game only keeps this on the server, so it is read from
 * the files that come with the game.
 */
final class Drops {
    private static final Map<Block, Optional<Item>> KNOWN = new ConcurrentHashMap<>();

    private Drops() { }

    /** Reads those of all these blocks. */
    static void read(Set<Block> blocks) {
        if (KNOWN.keySet().containsAll(blocks)) {
            return;
        }
        try (PackResources pack = ServerPacksSource.createVanillaPackSource().fullResources()) {
            for (Block block : blocks) {
                KNOWN.computeIfAbsent(block, b -> read(pack, b));
            }
        }
    }

    /** The item this block always gives, or null when that depends on luck or isn't known. */
    static Item of(Block block) {
        read(Set.of(block));
        return KNOWN.get(block).orElse(null);
    }

    private static Optional<Item> read(PackResources pack, Block block) {
        var table = block.getLootTable();
        if (table.isEmpty()) {
            return Optional.empty();
        }
        Identifier id = table.get().identifier().withPath(path -> "loot_table/" + path + ".json");
        var file = pack.getResource(PackType.SERVER_DATA, id);
        if (file == null) {
            return Optional.empty();
        }
        try (Reader reader = new InputStreamReader(file.get(), StandardCharsets.UTF_8)) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            for (JsonElement pool : list(json, "pools")) {
                String item = isUsual(pool.getAsJsonObject()) ? first(list(pool.getAsJsonObject(), "entries")) : null;
                if (item != null) {
                    return BuiltInRegistries.ITEM.getOptional(Identifier.parse(item));
                }
            }
        } catch (IOException | RuntimeException e) {
            PathwalkerClient.LOGGER.warn("Could not read what {} drops", block, e);
        }
        return Optional.empty();
    }

    private static JsonArray list(JsonObject json, String name) {
        return json.has(name) ? json.getAsJsonArray(name) : new JsonArray();
    }

    /** The first item that takes neither luck nor a special tool. */
    private static String first(JsonArray entries) {
        for (JsonElement element : entries) {
            JsonObject entry = element.getAsJsonObject();
            if (!isUsual(entry)) {
                continue;
            }
            if (entry.has("children")) {
                String item = first(entry.getAsJsonArray("children"));
                if (item != null) {
                    return item;
                }
            } else if (entry.get("type").getAsString().equals("minecraft:item")) {
                return entry.get("name").getAsString();
            }
        }
        return null;
    }

    private static boolean isUsual(JsonObject entry) {
        return !entry.has("condition") || isUsuallyTrue(entry.get("condition"));
    }

    private static boolean isUsuallyTrue(JsonElement condition) {
        if (condition.isJsonPrimitive()) {
            return !condition.getAsString().contains(":tool/");
        }
        if (condition.isJsonArray()) {
            return condition.getAsJsonArray().asList().stream().allMatch(Drops::isUsuallyTrue);
        }
        JsonObject json = condition.getAsJsonObject();
        return switch (json.get("type").getAsString()) {
            case "minecraft:match_tool", "minecraft:table_bonus", "minecraft:random_chance",
                    "minecraft:random_chance_with_enchanted_bonus" -> false;
            case "minecraft:inverted" -> !isUsuallyTrue(json.get("term"));
            case "minecraft:any_of" -> json.getAsJsonArray("terms").asList().stream().anyMatch(Drops::isUsuallyTrue);
            case "minecraft:all_of" -> json.getAsJsonArray("terms").asList().stream().allMatch(Drops::isUsuallyTrue);
            default -> true;
        };
    }
}
