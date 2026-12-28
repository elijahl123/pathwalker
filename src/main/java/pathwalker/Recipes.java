package pathwalker;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import pathwalker.core.CraftPlanner;
import pathwalker.core.SupplyPlanner;

/**
 * All furnace recipes and shaped and shapeless crafting recipes, also those the player has not unlocked. In single player they come from the
 * world, with its data packs and mods. A server does not send them, so there the game's own recipes are used.
 */
final class Recipes {
    private static Object source;
    private static Recipes cached;

    private final Map<Item, List<CraftPlanner.Recipe<Item>>> byResult = new HashMap<>();

    private final Map<Item, List<SupplyPlanner.Smelting<Item>>> smelting = new HashMap<>();

    private Recipes(Collection<Recipe<?>> recipes, ClientLevel level) {
        for (Recipe<?> recipe : recipes) {
            if (recipe instanceof SmeltingRecipe furnace) {
                ItemStack result = furnace.assemble(new SingleRecipeInput(ItemStack.EMPTY));
                CraftPlanner.Part<Item> input = part(furnace.input(), level);
                // Tools and armor are never melted down for the little metal they give back.
                boolean isGear = input.options().stream().anyMatch(i -> new ItemStack(i).isDamageableItem());
                if (result.isItemEnabled(level.enabledFeatures()) && !input.options().isEmpty() && !isGear && result.getCount() == 1) {
                    smelting.computeIfAbsent(result.getItem(), i -> new ArrayList<>())
                            .add(new SupplyPlanner.Smelting<>(input, result.getItem()));
                }
                continue;
            }
            CraftPlanner.Recipe<Item> converted = convert(recipe, level);
            if (converted != null) {
                byResult.computeIfAbsent(converted.result(), i -> new ArrayList<>()).add(converted);
            }
        }
    }

    static Recipes of(Minecraft client) {
        var server = client.getSingleplayerServer();
        Object current = server != null ? server.getRecipeManager().getRecipes() : client.getConnection();
        if (cached == null || source != current) {
            cached = new Recipes(server != null
                    ? server.getRecipeManager().getRecipes().stream().<Recipe<?>>map(RecipeHolder::value).toList()
                    : builtIn(client.level), client.level);
            source = current;
        }
        return cached;
    }

    CraftPlanner<Item> planner() {
        return new CraftPlanner<>(item -> byResult.getOrDefault(item, List.of()));
    }

    /** Everything that can be crafted or smelted. */
    Set<Item> craftable() {
        Set<Item> items = new HashSet<>(byResult.keySet());
        items.addAll(smelting.keySet());
        return items;
    }

    List<CraftPlanner.Recipe<Item>> crafting(Item item) {
        return byResult.getOrDefault(item, List.of());
    }

    /** Whether an item is a part of another one, or of a part of it. */
    boolean goesInto(Item part, Item whole) {
        Set<Item> seen = new HashSet<>(Set.of(whole));
        List<Item> open = new ArrayList<>(seen);
        while (!open.isEmpty()) {
            for (CraftPlanner.Recipe<Item> recipe : crafting(open.remove(open.size() - 1))) {
                for (CraftPlanner.Part<Item> needed : recipe.parts()) {
                    for (Item option : needed.options()) {
                        if (option == part) {
                            return true;
                        }
                        if (seen.add(option)) {
                            open.add(option);
                        }
                    }
                }
            }
        }
        return false;
    }

    List<SupplyPlanner.Smelting<Item>> smelting(Item item) {
        return smelting.getOrDefault(item, List.of());
    }

    /** The recipes that come with this version of the game. */
    static List<Recipe<?>> builtIn(ClientLevel level) {
        List<Recipe<?>> recipes = new ArrayList<>();
        var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        try (PackResources pack = ServerPacksSource.createVanillaPackSource().fullResources()) {
            pack.listResources(PackType.SERVER_DATA, "minecraft", "recipe", (id, file) -> {
                try (Reader reader = new InputStreamReader(file.get(), StandardCharsets.UTF_8)) {
                    JsonElement json = JsonParser.parseReader(reader);
                    Recipe.DIRECT_CODEC.parse(ops, json).result().ifPresent(recipes::add);
                } catch (IOException | RuntimeException e) {
                    PathwalkerClient.LOGGER.warn("Could not read recipe {}", id, e);
                }
            });
        }
        return recipes;
    }

    /** Null for recipes of another kind, such as smelting, or that are switched off in this world. */
    private static CraftPlanner.Recipe<Item> convert(Recipe<?> recipe, ClientLevel level) {
        int width, height;
        List<CraftPlanner.Part<Item>> parts = new ArrayList<>();
        ItemStack result;
        if (recipe instanceof ShapedRecipe shaped) {
            width = shaped.getWidth();
            height = shaped.getHeight();
            result = shaped.assemble(CraftingInput.EMPTY);
            var placement = shaped.placementInfo();
            for (int index : placement.slotsToIngredientIndex()) {
                parts.add(index < 0 ? new CraftPlanner.Part<>("", List.of())
                        : part(placement.ingredients().get(index), level));
            }
        } else if (recipe instanceof ShapelessRecipe shapeless) {
            var ingredients = shapeless.placementInfo().ingredients();
            width = ingredients.size() == 1 ? 1 : ingredients.size() <= 4 ? 2 : 3;
            height = (ingredients.size() + width - 1) / width;
            result = shapeless.assemble(CraftingInput.EMPTY);
            ingredients.forEach(i -> parts.add(part(i, level)));
        } else {
            return null;
        }
        boolean usable = !parts.isEmpty() && result.isItemEnabled(level.enabledFeatures())
                && parts.stream().noneMatch(p -> !p.name().isEmpty() && p.options().isEmpty());
        return usable ? new CraftPlanner.Recipe<>(width, height, parts, result.getItem(), result.getCount()) : null;
    }

    private static CraftPlanner.Part<Item> part(Ingredient ingredient, ClientLevel level) {
        HolderSet<Item> items = ((SlotDisplay.TagSlotDisplay) ingredient.display()).tag();
        List<Item> options = items.stream().map(Holder::value).filter(i -> i.isEnabled(level.enabledFeatures())).toList();
        String name = items.unwrapKey().filter(tag -> options.size() > 1)
                .map(tag -> "any " + tag.location().getPath().replace('_', ' ').replace('/', ' '))
                .orElseGet(() -> options.stream().map(Recipes::name).collect(Collectors.joining(" or ")));
        return new CraftPlanner.Part<>(name.isEmpty() ? "something switched off in this world" : name, options);
    }

    static String name(Item item) {
        return new ItemStack(item).getHoverName().getString();
    }
}
