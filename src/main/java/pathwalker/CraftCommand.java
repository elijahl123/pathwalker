package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import pathwalker.core.SupplyPlanner;

/**
 * The /craft command: one item, several of them, or a whole set such as iron_armor, optionally with the chests around a
 * waypoint. Everything that is asked for in one command is planned together.
 */
final class CraftCommand {
    private static final int MAX_AMOUNT = 999;
    /** What belongs to a set, by the end of its name. */
    private static final Map<String, List<String>> SETS = Map.of(
            "armor", List.of("helmet", "chestplate", "leggings", "boots"),
            "tools", List.of("pickaxe", "axe", "shovel", "hoe", "sword"));

    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private CraftCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        CraftCommand command = new CraftCommand(config, walker, waypoints);
        dispatcher.register(literal("craft")
                .executes(c -> GotoCommand.usage(c.getSource(), "What to craft? It gets what is missing by itself. For example:",
                        "/craft iron_pickaxe  one of them",
                        "/craft ladder 9 torch 16  several things at once",
                        "/craft iron_armor  a whole set, also iron_tools",
                        "/craft chest 4 home  from the chests around the waypoint home",
                        "/craft stop  take back control"))
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(argument("item", IdentifierArgument.id())
                        .suggests((c, b) -> SuggestionContext.suggestResource(names(c.getSource().getClient()), b))
                        .executes(c -> command.craft(c, ""))
                        .then(argument("more", StringArgument.greedyString())
                                .suggests(command::suggestMore)
                                .executes(c -> command.craft(c, StringArgument.getString(c, "more"))))));
    }

    /** Everything that can be named: what can be crafted or smelted, and the sets. */
    private static Stream<Identifier> names(Minecraft client) {
        Recipes recipes = Recipes.of(client);
        return Stream.concat(sets(recipes).keySet().stream().map(Identifier::withDefaultNamespace),
                recipes.craftable().stream().map(BuiltInRegistries.ITEM::getKey));
    }

    /** The sets that can be made, such as iron_armor with its four pieces. */
    static Map<String, List<Item>> sets(Recipes recipes) {
        Map<String, List<Item>> sets = new TreeMap<>();
        for (Identifier id : BuiltInRegistries.ITEM.keySet()) {
            for (var kind : SETS.entrySet()) {
                String first = "_" + kind.getValue().get(0);
                if (!id.getNamespace().equals("minecraft") || !id.getPath().endsWith(first)) {
                    continue;
                }
                String material = id.getPath().substring(0, id.getPath().length() - first.length());
                List<Item> pieces = new ArrayList<>();
                for (String piece : kind.getValue()) {
                    BuiltInRegistries.ITEM.getOptional(Identifier.withDefaultNamespace(material + "_" + piece))
                            .filter(i -> !recipes.crafting(i).isEmpty()).ifPresent(pieces::add);
                }
                if (pieces.size() == kind.getValue().size()) {
                    sets.put(material + "_" + kind.getKey(), pieces);
                }
            }
        }
        return sets;
    }

    /** Offers amounts, more items and waypoints for what comes after the first item. */
    private CompletableFuture<Suggestions> suggestMore(CommandContext<FabricClientCommandSource> context, SuggestionsBuilder builder) {
        String typed = builder.getRemaining();
        int cut = typed.lastIndexOf(' ') + 1;
        String word = typed.substring(cut).toLowerCase(Locale.ROOT);
        String[] before = typed.substring(0, cut).trim().split(" +");
        boolean afterAmount = before.length > 0 && before[before.length - 1].matches("\\d+");
        SuggestionsBuilder here = builder.createOffset(builder.getStart() + cut);
        Minecraft client = context.getSource().getClient();
        if (word.isEmpty() && !afterAmount) {
            // An amount for the item just named.
            Stream.of("2", "4", "8", "16", "64").forEach(here::suggest);
        }
        waypoints.here(client).keySet().stream().filter(name -> name.toLowerCase(Locale.ROOT).startsWith(word)).forEach(here::suggest);
        SuggestionContext.filterResources(names(client).toList(), word, id -> id, id -> here.suggest(id.toString()));
        return here.buildFuture();
    }

    /**
     * What a command asks for.
     *
     * @param wants    the items and how many of each
     * @param label    what to call all of it, when it is one set, or null
     * @param waypoint the name of the waypoint whose chests to use, or null
     */
    private record Order(Map<Item, Integer> wants, String label, String waypoint) { }

    /** Reads what comes after /craft. Tells the player and returns null when something in it can't be understood. */
    private Order read(FabricClientCommandSource source, Identifier first, String more) {
        Recipes recipes = Recipes.of(source.getClient());
        Map<String, List<Item>> sets = sets(recipes);
        Map<Item, Integer> wants = new LinkedHashMap<>();
        List<String> words = new ArrayList<>(List.of(first.toString()));
        more = more.trim();
        if (!more.isEmpty()) {
            words.addAll(List.of(more.split(" +")));
        }
        String label = null, waypoint = null;
        List<Item> last = List.of();
        boolean counted = true;
        int named = 0;
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i);
            if (word.matches("\\d+")) {
                if (counted) {
                    fail(source, i == 0 ? "Name the item first and then the amount, such as /craft ladder 9."
                            : "There are two amounts in a row. Put each amount after its item, such as /craft torch 16 ladder 9.");
                    return null;
                }
                int amount = word.length() > 4 ? MAX_AMOUNT + 1 : Integer.parseInt(word);
                if (amount < 1 || amount > MAX_AMOUNT) {
                    fail(source, "The amount has to be between 1 and " + MAX_AMOUNT + ".");
                    return null;
                }
                // The 1 that was counted for naming it is replaced.
                last.forEach(item -> wants.merge(item, amount - 1, Integer::sum));
                counted = true;
                continue;
            }
            Identifier id = Identifier.tryParse(word.toLowerCase(Locale.ROOT));
            String set = id != null && id.getNamespace().equals("minecraft") ? id.getPath() : "";
            Optional<Item> item = id == null ? Optional.empty() : BuiltInRegistries.ITEM.getOptional(id);
            boolean isLast = i == words.size() - 1;
            if (i > 0 && isLast && waypoints.here(source.getClient()).containsKey(word)) {
                waypoint = word;
                continue;
            }
            if (sets.containsKey(set)) {
                last = sets.get(set);
                label = named == 0 ? title(set) : null;
            } else if (item.isPresent()) {
                last = List.of(item.get());
                label = null;
            } else {
                fail(source, unknown(source, word, i > 0 && isLast, sets));
                return null;
            }
            named++;
            last.forEach(piece -> wants.merge(piece, 1, Integer::sum));
            counted = false;
        }
        for (Item item : wants.keySet()) {
            if (recipes.crafting(item).isEmpty() && recipes.smelting(item).isEmpty()) {
                fail(source, Recipes.name(item) + " can't be crafted or smelted. " + (wants.size() > 1 ? "Leave it out, or get it another way first."
                        : "Try /mine or /hunt for what occurs in nature."));
                return null;
            }
        }
        return new Order(wants, named == 1 ? label : null, waypoint);
    }

    /** Says what a word could have meant. */
    private String unknown(FabricClientCommandSource source, String word, boolean maybeWaypoint, Map<String, List<Item>> sets) {
        String bare = word.toLowerCase(Locale.ROOT).replace("minecraft:", "");
        List<String> close = Stream.concat(sets.keySet().stream(), Recipes.of(source.getClient()).craftable().stream()
                        .map(i -> BuiltInRegistries.ITEM.getKey(i).getPath()))
                .filter(name -> name.contains(bare) || bare.length() > 3 && bare.contains(name)).sorted().limit(4).toList();
        String hint = close.isEmpty() ? "Press Tab after /craft to see what there is." : "Did you mean " + String.join(", ", close) + "?";
        return "There is no item " + (maybeWaypoint ? "or waypoint " : "") + "called " + word + ". " + hint;
    }

    private static String title(String set) {
        return Stream.of(set.split("_")).map(part -> part.substring(0, 1).toUpperCase(Locale.ROOT) + part.substring(1)).collect(Collectors.joining(" "));
    }

    private static String list(Map<Item, Integer> wants) {
        return wants.entrySet().stream().map(e -> e.getValue() + " " + Recipes.name(e.getKey())).collect(Collectors.joining(", "));
    }

    private int craft(CommandContext<FabricClientCommandSource> context, String more) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        Order order = read(source, IdentifierArgument.getId(context, "item"), more);
        if (order == null) {
            return 0;
        }
        if (player.isSpectator() || Boating.isStuckIn(player)) {
            return fail(source, "I can't craft while you are spectating or riding something. Get off or change the game mode first.");
        }
        Recipes recipes = Recipes.of(source.getClient());
        String what = order.label != null ? "a set of " + order.label + " (" + list(order.wants) + ")" : list(order.wants);
        if (order.waypoint != null) {
            return craftFrom(context, order, recipes, what);
        }
        if (areBoxesOfUse(player, order, recipes)) {
            walker.start(source.getClient(), stocked(recipes, new ArrayList<>(order.wants.entrySet()), 0, null, null));
            return tell(source, "Crafting " + what + " with what you carry, also in your shulker boxes. Use /craft stop to take back control.");
        }
        List<SupplyPlanner.Want<Item>> wants = order.wants.entrySet().stream().map(e -> new SupplyPlanner.Want<>(e.getKey(), e.getValue())).toList();
        SupplyJob job = new SupplyJob(walker, config, waypoints, recipes, wants).called(order.label);
        String problem = job.problem(player);
        if (problem != null) {
            return fail(source, problem);
        }
        String shopping = job.shopping(player);
        walker.start(source.getClient(), job);
        return tell(source, "Crafting " + what
                + (shopping.isEmpty() ? "" : ". I'm getting what is missing first: " + shopping) + ". Use /craft stop to take back control.");
    }

    /** Whether some of what it takes is in the shulker boxes that the player carries, and nowhere else at hand. */
    private boolean areBoxesOfUse(LocalPlayer player, Order order, Recipes recipes) {
        Map<Item, Integer> packed = new Depot(walker, config).packed();
        return order.wants.entrySet().stream().anyMatch(want -> {
            Map<Item, Integer> stock = new LinkedHashMap<>(packed);
            stock.remove(want.getKey());
            return !stock.isEmpty() && !new SupplyJob(walker, config, waypoints, recipes, want.getKey(), want.getValue()).withStock(player, stock).take().isEmpty();
        });
    }

    /** Crafts with what is in the chests around a waypoint as well, one kind of item after another. */
    private int craftFrom(CommandContext<FabricClientCommandSource> context, Order order, Recipes recipes, String what) {
        FabricClientCommandSource source = context.getSource();
        Waypoints.Waypoint waypoint = ChestCommands.area(source, waypoints, order.waypoint);
        if (waypoint == null) {
            return 0;
        }
        List<Map.Entry<Item, Integer>> wants = new ArrayList<>(order.wants.entrySet());
        walker.start(source.getClient(), stocked(recipes, wants, 0, order.waypoint, waypoint));
        return tell(source, "Crafting " + what + " with what you carry and what is in the chests around "
                + order.waypoint + ". Use /craft stop to take back control.");
    }

    private StockedCraftJob stocked(Recipes recipes, List<Map.Entry<Item, Integer>> wants, int index, String name, Waypoints.Waypoint waypoint) {
        StockedCraftJob job = new StockedCraftJob(walker, config, waypoints, recipes, wants.get(index).getKey(), wants.get(index).getValue(), name, waypoint);
        return index + 1 < wants.size() ? job.then(() -> stocked(recipes, wants, index + 1, name, waypoint)) : job;
    }
}
