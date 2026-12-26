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
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;

/** The /hunt command. It is not called /kill because Minecraft has a command with that name. */
final class HuntCommand {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private HuntCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        HuntCommand command = new HuntCommand(config, walker, waypoints);
        dispatcher.register(literal("hunt")
                .executes(c -> GotoCommand.usage(c.getSource(), "What to hunt, and how many? For example:",
                        "/hunt cow 5  kills 5 cows with your sword or axe",
                        "/hunt chicken 8 return home  then walks to the waypoint home",
                        "/hunt stop  take back control"))
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(argument("mob", IdentifierArgument.id())
                        .suggests((c, b) -> SuggestionContext.suggestResource(BuiltInRegistries.ENTITY_TYPE.stream()
                                .filter(HuntCommand::isMob).map(BuiltInRegistries.ENTITY_TYPE::getKey), b))
                        .executes(c -> GotoCommand.fail(c.getSource(), "How many? Put the number after it, such as /hunt "
                                + IdentifierArgument.getId(c, "mob").getPath() + " 5."))
                        .then(argument("amount", IntegerArgument.integer(1))
                                .executes(c -> command.hunt(c, null, null))
                                .then(literal("return").then(WaypointCommand.name(waypoints)
                                        .executes(command::huntAndReturn))))));
    }

    /** Whether this kind is alive and not a player. */
    private static boolean isMob(EntityType<?> type) {
        return DefaultAttributes.hasSupplier(type) && type != EntityTypes.PLAYER && type != EntityTypes.ARMOR_STAND
                && type != EntityTypes.MANNEQUIN;
    }

    private int huntAndReturn(CommandContext<FabricClientCommandSource> context) {
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints);
        return waypoint == null ? 0 : hunt(context, StringArgument.getString(context, "name"), waypoint);
    }

    private int hunt(CommandContext<FabricClientCommandSource> context, String home, Waypoints.Waypoint waypoint) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        Identifier id = IdentifierArgument.getId(context, "mob");
        Optional<EntityType<?>> type = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
        if (type.isEmpty() || !isMob(type.get())) {
            return fail(source, "There is no mob called " + id + "." + GotoCommand.mobsLike(id.getPath()));
        }
        String name = type.get().getDescription().getString();
        if (player.isSpectator() || Boating.isStuckIn(player)) {
            return fail(source, "I can't hunt while you are spectating or riding something. Get off or change the game mode first.");
        }
        if (player.level().getDifficulty() == Difficulty.PEACEFUL && !type.get().isAllowedInPeaceful()) {
            return fail(source, "The difficulty is Peaceful, so there is no " + name + ".");
        }
        int amount = IntegerArgument.getInteger(context, "amount");
        walker.start(source.getClient(), new HuntJob(walker, config, waypoints, name, e -> e.getType() == type.get(), amount,
                waypoint == null ? null : waypoint.target(home)));
        return tell(source, "Hunting " + amount + " " + name + (home == null ? "" : ", then returning to " + home)
                + ". Use /hunt stop to take back control.");
    }
}
