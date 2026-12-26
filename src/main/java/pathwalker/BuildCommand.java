package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;

/** The /build command. */
final class BuildCommand {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private BuildCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        BuildCommand command = new BuildCommand(config, walker, waypoints);
        dispatcher.register(literal("build")
                .executes(c -> GotoCommand.usage(c.getSource(), "What to build, and at which waypoint? For example:",
                        "/build schematics  lists the files in " + Schematic.FOLDER,
                        "/build materials house.schem  what a schematic takes",
                        "/build schematic house.schem home  builds it at the waypoint home",
                        "/build schematic house.schem home storage depot  takes materials from the chests around depot",
                        "/build starter_home home  a small house without a file",
                        "/build stop  take back control"))
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(literal("schematics").executes(command::list))
                .then(literal("materials").then(file().executes(command::materials)))
                .then(command.schematic())
                .then(literal("starter_home").then(WaypointCommand.name(waypoints).executes(c -> command.build(c, false))
                        .then(command.storage(c -> command.build(c, true))))));
    }

    // Schematics

    private static RequiredArgumentBuilder<FabricClientCommandSource, String> file() {
        return argument("file", StringArgument.string()).suggests((c, b) -> {
            String typed = b.getRemainingLowerCase().replace("\"", "");
            Schematic.names().stream().filter(n -> n.toLowerCase(Locale.ROOT).contains(typed)).map(BuildCommand::quoted).forEach(b::suggest);
            return b.buildFuture();
        });
    }

    /** The name the way it has to be typed in a command. */
    static String quoted(String name) {
        return name.chars().allMatch(c -> StringReader.isAllowedInUnquotedString((char) c)) ? name
                : "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> schematic() {
        var name = WaypointCommand.name(waypoints).executes(c -> build(c, 0, false)).then(storage(c -> build(c, 0, true)));
        var rotate = literal("rotate");
        for (int degrees : new int[] {90, 180, 270}) {
            rotate.then(literal(String.valueOf(degrees)).executes(c -> build(c, degrees, false))
                    .then(storage(c -> build(c, degrees, true))));
        }
        return literal("schematic").then(file().then(name.then(rotate)));
    }

    /** The part of the command that names a waypoint where the player keeps materials. */
    private LiteralArgumentBuilder<FabricClientCommandSource> storage(Command<FabricClientCommandSource> build) {
        return literal("storage").then(WaypointCommand.name(waypoints, "storage").executes(build));
    }

    private Storage storage(CommandContext<FabricClientCommandSource> context) {
        Waypoints.Waypoint waypoint = ChestCommands.area(context, waypoints, "storage");
        return waypoint == null ? null : new Storage(walker, StringArgument.getString(context, "storage"), waypoint);
    }

    private int list(CommandContext<FabricClientCommandSource> context) {
        List<String> names = Schematic.names();
        return names.isEmpty()
                ? fail(context.getSource(), "There are no schematics yet. Put .schem, .litematic or .nbt files in " + Schematic.FOLDER + ".")
                : tell(context.getSource(), "Schematics: " + String.join(", ", names) + ". Build one with /build schematic <file> <waypoint>.");
    }

    private int materials(CommandContext<FabricClientCommandSource> context) {
        String file = StringArgument.getString(context, "file");
        try {
            Schematic schematic = Schematic.load(file);
            Blueprint blueprint = new Blueprint(schematic, BlockPos.ZERO);
            Map<Item, Integer> items = new HashMap<>();
            blueprint.plan().values().forEach(state -> Blueprint.materials(Blocks.AIR.defaultBlockState(), state)
                    .forEach((item, count) -> items.merge(item, count, Integer::sum)));
            BlockPos size = schematic.size();
            return tell(context.getSource(), file + " is " + size.getX() + " wide, " + size.getY() + " high and " + size.getZ() + " long. It takes "
                    + items.entrySet().stream().sorted(Map.Entry.<Item, Integer>comparingByValue().reversed())
                    .map(e -> e.getValue() + " " + Recipes.name(e.getKey())).collect(Collectors.joining(", ")) + "." + leftOut(schematic, blueprint));
        } catch (Schematic.Unreadable e) {
            return fail(context.getSource(), e.getMessage());
        }
    }

    /** What the schematic has that can't be built. */
    private static String leftOut(Schematic schematic, Blueprint blueprint) {
        return (blueprint.leftOut().isEmpty() ? "" : " I can't place " + blueprint.leftOut().entrySet().stream()
                .map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", ")) + ", so I leave that out.")
                + (schematic.unknown().isEmpty() ? "" : " This version of the game doesn't have " + String.join(", ", schematic.unknown()) + ".");
    }

    private int build(CommandContext<FabricClientCommandSource> context, int degrees, boolean stored) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints);
        if (waypoint == null) {
            return 0;
        }
        String problem = problem(player);
        if (problem != null) {
            return fail(source, problem);
        }
        Storage storage = stored ? storage(context) : null;
        if (stored && storage == null) {
            return 0;
        }
        String file = StringArgument.getString(context, "file"), name = StringArgument.getString(context, "name");
        try {
            Schematic schematic = Schematic.load(file).rotated(switch (degrees) {
                case 90 -> Rotation.CLOCKWISE_90;
                case 180 -> Rotation.CLOCKWISE_180;
                case 270 -> Rotation.COUNTERCLOCKWISE_90;
                default -> Rotation.NONE;
            });
            Blueprint blueprint = new Blueprint(schematic, new BlockPos(waypoint.x(), waypoint.y(), waypoint.z()));
            String command = "/build schematic " + quoted(file) + " " + name + (degrees == 0 ? "" : " rotate " + degrees)
                    + (stored ? " storage " + storage.name() : "");
            SchematicJob job = new SchematicJob(walker, config, waypoints, Recipes.of(source.getClient()), file, blueprint, degrees, name,
                    waypoint, storage, command);
            problem = job.problem(player);
            if (problem != null) {
                return fail(source, problem);
            }
            walker.start(source.getClient(), job);
            BlockPos size = schematic.size();
            return tell(source, "Building " + file + " at " + name + ", " + blueprint.plan().size() + " blocks on "
                    + size.getX() + " by " + size.getZ() + "." + leftOut(schematic, blueprint) + " Use /build stop to take back control.");
        } catch (Schematic.Unreadable e) {
            return fail(source, e.getMessage());
        }
    }

    private String problem(LocalPlayer player) {
        return player.isSpectator() || Boating.isStuckIn(player) ? "I can't build while you are spectating or riding something."
                : !player.mayBuild() ? "You can't place blocks in this game mode."
                : !config.breaking ? "Building needs breaking blocks, which is off. Turn it on with /goto set breaking true." : null;
    }

    // The starter home

    private int build(CommandContext<FabricClientCommandSource> context, boolean stored) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints);
        if (waypoint == null) {
            return 0;
        }
        String reason = problem(player);
        if (reason != null) {
            return fail(source, reason);
        }
        if (player.level().dimension() != Level.OVERWORLD) {
            return fail(source, "I can only build in the Overworld.");
        }
        Storage storage = stored ? storage(context) : null;
        if (stored && storage == null) {
            return 0;
        }
        String name = StringArgument.getString(context, "name");
        BuildingJob job = new BuildingJob(walker, config, waypoints, Recipes.of(source.getClient()).planner(), name,
                waypoint, new House(new BlockPos(waypoint.x(), waypoint.y(), waypoint.z())), storage);
        String problem = job.problem(player);
        if (problem != null) {
            return fail(source, problem);
        }
        walker.start(source.getClient(), job);
        return tell(source, "Building a starter home at " + name + ". Use /build stop to take back control.");
    }
}
