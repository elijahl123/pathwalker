package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import java.util.Optional;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;

/** The /craft command. */
final class CraftCommand {
    private static final int MAX_AMOUNT = 999;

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
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(argument("item", IdentifierArgument.id())
                        .suggests((c, b) -> SuggestionContext.suggestResource(Recipes.of(c.getSource().getClient())
                                .craftable().stream().map(BuiltInRegistries.ITEM::getKey), b))
                        .executes(c -> command.craft(c, 1))
                        .then(argument("amount", IntegerArgument.integer(1, MAX_AMOUNT))
                                .executes(c -> command.craft(c, IntegerArgument.getInteger(c, "amount")))
                                .then(WaypointCommand.name(waypoints)
                                        .executes(c -> command.craftFrom(c, IntegerArgument.getInteger(c, "amount")))))
                        .then(WaypointCommand.name(waypoints).executes(c -> command.craftFrom(c, 1)))));
    }

    private int craft(CommandContext<FabricClientCommandSource> context, int amount) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        Item item = item(context);
        if (item == null) {
            return 0;
        }
        SupplyJob job = new SupplyJob(walker, config, waypoints, Recipes.of(source.getClient()), item, amount);
        String problem = job.problem(player);
        if (problem != null) {
            return fail(source, problem);
        }
        String shopping = job.shopping(player);
        walker.start(source.getClient(), job);
        return tell(source, "Crafting " + amount + " " + Recipes.name(item)
                + (shopping.isEmpty() ? "" : ". I'm getting what is missing first: " + shopping) + ". Use /craft stop to take back control.");
    }

    /** Crafts with what is in the chests around a waypoint as well. */
    private int craftFrom(CommandContext<FabricClientCommandSource> context, int amount) {
        FabricClientCommandSource source = context.getSource();
        Item item = item(context);
        Waypoints.Waypoint waypoint = item == null ? null : ChestCommands.area(context, waypoints);
        if (waypoint == null) {
            return 0;
        }
        String name = StringArgument.getString(context, "name");
        Recipes recipes = Recipes.of(source.getClient());
        if (recipes.crafting(item).isEmpty() && recipes.smelting(item).isEmpty()) {
            return fail(source, new SupplyJob(walker, config, waypoints, recipes, item, amount).problem(source.getPlayer()));
        }
        walker.start(source.getClient(), new StockedCraftJob(walker, config, waypoints, recipes, item, amount, name, waypoint));
        return tell(source, "Crafting " + amount + " " + Recipes.name(item) + " with what you carry and what is in the chests around "
                + name + ". Use /craft stop to take back control.");
    }

    /** The item named in the command. Tells the player and returns null when it can't be crafted now. */
    private static Item item(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        Identifier id = IdentifierArgument.getId(context, "item");
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(id);
        if (item.isEmpty()) {
            fail(source, "There is no item called " + id + ".");
            return null;
        }
        if (source.getPlayer().isSpectator() || Boating.isStuckIn(source.getPlayer())) {
            fail(source, "I can't craft while you are spectating or riding something.");
            return null;
        }
        return item.get();
    }
}
