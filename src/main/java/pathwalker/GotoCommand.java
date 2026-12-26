package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.DoubleArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.coordinates.WorldCoordinates;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.structure.Structure;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** The /goto command. */
final class GotoCommand {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private GotoCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        dispatcher.register(new GotoCommand(config, walker, waypoints).build());
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> build() {
        return literal("goto")
                .then(literal("block").then(argument("block", StringArgument.greedyString())
                        .suggests(GotoCommand::suggestBlocks).executes(this::block)))
                .then(literal("mob").then(argument("type", IdentifierArgument.id())
                        .suggests((c, b) -> SuggestionContext.suggestResource(BuiltInRegistries.ENTITY_TYPE.keySet(), b))
                        .executes(this::mob)))
                .then(literal("player").then(argument("name", StringArgument.word())
                        .suggests((c, b) -> SuggestionContext.suggest(c.getSource().onlinePlayerNames(), b))
                        .executes(this::player)))
                .then(literal("pos").then(argument("position", BlockPosArgument.blockPos()).executes(this::position)))
                .then(literal("xz").then(argument("column", ColumnPosArgument.columnPos()).executes(this::column)))
                .then(literal("structure").then(argument("structure", StringArgument.greedyString())
                        .suggests((c, b) -> Kinds.suggest(structures(c), b)).executes(this::structure)))
                .then(literal("biome").then(argument("biome", StringArgument.greedyString())
                        .suggests((c, b) -> Kinds.suggest(biomes(c), b)).executes(this::biome)))
                .then(literal("waypoint").then(WaypointCommand.name(waypoints).executes(this::waypoint)))
                .then(literal("stop").executes(c -> stop(c, walker)))
                .then(literal("protect")
                        .then(literal("add").then(argument("block", StringArgument.greedyString())
                                .suggests(GotoCommand::suggestBlocks).executes(this::protect)))
                        .then(literal("remove").then(argument("block", StringArgument.greedyString())
                                .suggests((c, b) -> SuggestionContext.suggest(config.protectedBlocks, b))
                                .executes(this::unprotect)))
                        .then(literal("list").executes(this::listProtected))
                        .then(literal("clear").executes(this::clearProtected)))
                .then(literal("place")
                        .then(literal("add").then(argument("block", StringArgument.greedyString())
                                .suggests(GotoCommand::suggestBlocks).executes(this::allowPlacing)))
                        .then(literal("remove").then(argument("block", StringArgument.greedyString())
                                .suggests((c, b) -> SuggestionContext.suggest(config.placeableBlocks, b))
                                .executes(this::forbidPlacing)))
                        .then(literal("list").executes(this::listPlaceable))
                        .then(literal("reset").executes(this::resetPlaceable)))
                .then(literal("set")
                        .then(toggle("breaking", c -> c.breaking, (c, v) -> c.breaking = v))
                        .then(number("batch", 1, 64, c -> c.batch, (c, v) -> c.batch = v))
                        .then(literal("breakcost")
                                .executes(c -> tell(c.getSource(), "breakcost is " + config.breakCost + "."))
                                .then(argument("value", DoubleArgument.doubleArg(0.1, 1000)).executes(c -> {
                                    config.breakCost = DoubleArgument.getDouble(c, "value");
                                    changed(c);
                                    return tell(c.getSource(), "breakcost is now " + config.breakCost + ".");
                                })))
                        .then(toggle("breakpause", c -> c.breakPause, (c, v) -> c.breakPause = v))
                        .then(toggle("wearcost", c -> c.wearCost, (c, v) -> c.wearCost = v))
                        .then(toggle("pauseonscreen", c -> c.pauseOnScreen, (c, v) -> c.pauseOnScreen = v))
                        .then(toggle("avoid", c -> c.avoid, (c, v) -> c.avoid = v))
                        .then(toggle("closedoors", c -> c.closeDoors, (c, v) -> c.closeDoors = v))
                        .then(toggle("placing", c -> c.placing, (c, v) -> c.placing = v))
                        .then(toggle("surfacefirst", c -> c.surfaceFirst, (c, v) -> c.surfaceFirst = v))
                        .then(toggle("torches", c -> c.torches, (c, v) -> c.torches = v))
                        .then(toggle("containers", c -> c.protectContainers, (c, v) -> c.protectContainers = v))
                        .then(toggle("sprint", c -> c.sprint, (c, v) -> c.sprint = v))
                        .then(toggle("parkour", c -> c.parkour, (c, v) -> c.parkour = v))
                        .then(toggle("bucket", c -> c.bucket, (c, v) -> c.bucket = v))
                        .then(toggle("boat", c -> c.boat, (c, v) -> c.boat = v))
                        .then(toggle("elytra", c -> c.elytra, (c, v) -> c.elytra = v))
                        .then(toggle("eating", c -> c.eating, (c, v) -> c.eating = v))
                        .then(toggle("countitems", c -> c.countItems, (c, v) -> c.countItems = v))
                        .then(toggle("path", c -> c.showPath, (c, v) -> c.showPath = v))
                        .then(number("homerange", 0, 100_000, c -> c.homeRange, (c, v) -> c.homeRange = v))
                        .then(number("maxfall", 1, 20, c -> c.maxFall, (c, v) -> c.maxFall = v))
                        .then(number("range", 16, Integer.MAX_VALUE, c -> c.maxRange, (c, v) -> c.maxRange = v)
                                .executes(c -> tell(c.getSource(), "range is "
                                        + (config.maxRange == 0 ? "unlimited" : config.maxRange) + "."))
                                .then(literal("unlimited").executes(c -> {
                                    config.maxRange = 0;
                                    changed(c);
                                    return tell(c.getSource(), "range is now unlimited.");
                                }))));
    }

    private int go(CommandContext<FabricClientCommandSource> context, Target target) {
        LocalPlayer player = context.getSource().getPlayer();
        if (player.isPassenger() && Boating.isStuckIn(player) && Riding.horse(player) == null) {
            return fail(context.getSource(), "I can only ride boats, and horses, donkeys and mules with a saddle.");
        }
        return go(context, target.name(), client -> walker.start(client, target), true);
    }

    /** @param rides whether this can be done on a horse */
    private int go(CommandContext<FabricClientCommandSource> context, String name, Consumer<Minecraft> start, boolean rides) {
        FabricClientCommandSource source = context.getSource();
        if (source.getPlayer().isSpectator() || Boating.isStuckIn(source.getPlayer()) && !(rides && Riding.horse(source.getPlayer()) != null)) {
            return fail(source, "I can't walk while you are spectating or riding something.");
        }
        start.accept(source.getClient());
        if (!walker.active()) {
            return 0;
        }
        return tell(source, "Going to " + name + ". Use /goto stop to take back control.");
    }

    private int block(CommandContext<FabricClientCommandSource> context) {
        String text = StringArgument.getString(context, "block").trim();
        Optional<String> name = BlockMatcher.normalize(text);
        if (name.isEmpty()) {
            return fail(context.getSource(), "There is no block or tag called " + text + ".");
        }
        return go(context, new Target.Block(name.get(), BlockMatcher.matcher(name.get()), p -> true,
                config.maxRange));
    }

    private int mob(CommandContext<FabricClientCommandSource> context) {
        Identifier id = IdentifierArgument.getId(context, "type");
        Optional<EntityType<?>> type = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
        if (type.isEmpty()) {
            return fail(context.getSource(), "There is no mob called " + id + ".");
        }
        return go(context, new Target.Creature(id.toString(), e -> e.getType() == type.get(), config.maxRange));
    }

    private int player(CommandContext<FabricClientCommandSource> context) {
        String name = StringArgument.getString(context, "name");
        return go(context, new Target.Creature(name,
                e -> e instanceof Player p && p.getGameProfile().name().equalsIgnoreCase(name), config.maxRange));
    }

    private int position(CommandContext<FabricClientCommandSource> context) {
        Pos p = readPosition(context);
        return p == null ? 0 : go(context, new Target.Place(p.x() + " " + p.y() + " " + p.z(), new Goal.At(p)));
    }

    /** Reads the argument called "position". Tells the player and returns null when it is relative to a view. */
    static Pos readPosition(CommandContext<FabricClientCommandSource> context) {
        if (!(context.getArgument("position", Coordinates.class) instanceof WorldCoordinates at)) {
            fail(context.getSource(), "Use plain or ~ coordinates.");
            return null;
        }
        Player player = context.getSource().getPlayer();
        return new Pos(Mth.floor(at.x().get(player.getX())), Mth.floor(at.y().get(player.getY())),
                Mth.floor(at.z().get(player.getZ())));
    }

    private int waypoint(CommandContext<FabricClientCommandSource> context) {
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints);
        if (waypoint == null) {
            return 0;
        }
        String name = StringArgument.getString(context, "name");
        if (!name.equals(Deaths.NAME)) {
            return go(context, waypoint.target(name));
        }
        return go(context, "where you died", client -> walker.start(client, new RecoverJob(walker, waypoint)), false);
    }

    private int column(CommandContext<FabricClientCommandSource> context) {
        if (!(context.getArgument("column", Coordinates.class) instanceof WorldCoordinates at)) {
            return fail(context.getSource(), "Use plain or ~ coordinates.");
        }
        Player player = context.getSource().getPlayer();
        int x = Mth.floor(at.x().get(player.getX())), z = Mth.floor(at.z().get(player.getZ()));
        return go(context, new Target.Place("x " + x + ", z " + z, new Goal.Column(x, z)));
    }

    private int structure(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        HolderLookup<Structure> all = structures(context);
        if (all == null) {
            return fail(source, "Only the server knows where its structures are, so I can only find them in single player. "
                    + "Try a block that is found there, such as /goto block bell for a village.");
        }
        String text = StringArgument.getString(context, "structure").trim();
        Optional<Kinds<Structure>> wanted = Kinds.find(all, Registries.STRUCTURE, text);
        if (wanted.isEmpty()) {
            return fail(source, "There is no structure or tag called " + text + ".");
        }
        return go(context, new Destination(wanted.get().name(),
                StructureSearch.create(source.getClient(), wanted.get()), config.maxRange));
    }

    private int biome(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        String text = StringArgument.getString(context, "biome").trim();
        Optional<Kinds<Biome>> wanted = Kinds.find(biomes(context), Registries.BIOME, text);
        if (wanted.isEmpty()) {
            return fail(source, "There is no biome or tag called " + text + ".");
        }
        return go(context, new Destination(wanted.get().name(),
                new BiomeSearch(source.getClient(), wanted.get(), config.maxRange), config.maxRange));
    }

    /** All structures of this world, or null on a server, which doesn't tell. */
    private static HolderLookup<Structure> structures(CommandContext<FabricClientCommandSource> context) {
        IntegratedServer server = context.getSource().getClient().getSingleplayerServer();
        return server == null ? null : server.registryAccess().lookupOrThrow(Registries.STRUCTURE);
    }

    private static HolderLookup<Biome> biomes(CommandContext<FabricClientCommandSource> context) {
        return context.getSource().getClient().level.registryAccess().lookupOrThrow(Registries.BIOME);
    }

    static int stop(CommandContext<FabricClientCommandSource> context, Walker walker) {
        Procedure procedure = PathwalkerClient.procedure;
        // One that is paused stays so while something else is going on.
        boolean stopped = !procedure.isPaused() && procedure.cancel();
        if (!walker.active()) {
            String title = walker.pausedTitle();
            if (stopped || title == null) {
                return tell(context.getSource(), stopped ? "Stopped. You have control." : "I'm not going anywhere.");
            }
            if (procedure.isPausedLast()) {
                procedure.cancel();
            } else {
                walker.dropPaused();
            }
            return tell(context.getSource(), "I won't go on with " + title + ".");
        }
        walker.stop(context.getSource().getClient(), "Stopped. You have control.");
        return 1;
    }

    private int protect(CommandContext<FabricClientCommandSource> context) {
        String text = StringArgument.getString(context, "block").trim();
        Optional<String> name = BlockMatcher.normalize(text);
        if (name.isEmpty()) {
            return fail(context.getSource(), "There is no block or tag called " + text + ".");
        }
        if (!config.protectedBlocks.contains(name.get())) {
            config.protectedBlocks.add(name.get());
            changed(context);
        }
        return tell(context.getSource(), "I will never break " + name.get() + ".");
    }

    private int unprotect(CommandContext<FabricClientCommandSource> context) {
        String text = StringArgument.getString(context, "block").trim();
        String name = BlockMatcher.normalize(text).orElse(text);
        if (!config.protectedBlocks.remove(name)) {
            return fail(context.getSource(), name + " is not on the list.");
        }
        changed(context);
        return tell(context.getSource(), "I may break " + name + " again.");
    }

    private int listProtected(CommandContext<FabricClientCommandSource> context) {
        String names = config.protectedBlocks.isEmpty() ? "nothing yet" : String.join(", ", config.protectedBlocks);
        String extra = config.protectContainers ? " Containers, beds and similar are also safe." : "";
        return tell(context.getSource(), "Never break: " + names + "." + extra);
    }

    private int clearProtected(CommandContext<FabricClientCommandSource> context) {
        config.protectedBlocks.clear();
        changed(context);
        return tell(context.getSource(), "The never-break list is empty.");
    }

    private int allowPlacing(CommandContext<FabricClientCommandSource> context) {
        String text = StringArgument.getString(context, "block").trim();
        Optional<String> name = BlockMatcher.normalize(text);
        if (name.isEmpty()) {
            return fail(context.getSource(), "There is no block or tag called " + text + ".");
        }
        var rule = BlockMatcher.matcher(name.get());
        if (BuiltInRegistries.BLOCK.stream().noneMatch(b -> rule.test(b.defaultBlockState()) && Scaffold.isSolid(b))) {
            return fail(context.getSource(), "I can't use " + name.get() + ", because it isn't a full, solid block that stays where it is put.");
        }
        if (!config.placeableBlocks.contains(name.get())) {
            config.placeableBlocks.add(name.get());
            changed(context);
        }
        return tell(context.getSource(), "I may place " + name.get() + " on the way.");
    }

    private int forbidPlacing(CommandContext<FabricClientCommandSource> context) {
        String text = StringArgument.getString(context, "block").trim();
        String name = BlockMatcher.normalize(text).orElse(text);
        if (!config.placeableBlocks.remove(name)) {
            return fail(context.getSource(), name + " is not on the list.");
        }
        changed(context);
        return tell(context.getSource(), "I won't place " + name + " any more.");
    }

    private int listPlaceable(CommandContext<FabricClientCommandSource> context) {
        return tell(context.getSource(), "Blocks to place on the way: "
                + (config.placeableBlocks.isEmpty() ? "none" : String.join(", ", config.placeableBlocks)) + ".");
    }

    private int resetPlaceable(CommandContext<FabricClientCommandSource> context) {
        config.placeableBlocks = new ArrayList<>(Config.PLACEABLE);
        changed(context);
        return listPlaceable(context);
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> toggle(String name, Function<Config, Boolean> get,
                                                                     BiConsumer<Config, Boolean> set) {
        return literal(name)
                .executes(c -> tell(c.getSource(), name + " is " + get.apply(config) + "."))
                .then(argument("value", BooleanArgument.bool()).executes(c -> {
                    set.accept(config, BooleanArgument.getBool(c, "value"));
                    changed(c);
                    return tell(c.getSource(), name + " is now " + get.apply(config) + ".");
                }));
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> number(String name, int min, int max,
                                                                     Function<Config, Integer> get,
                                                                     BiConsumer<Config, Integer> set) {
        return literal(name)
                .executes(c -> tell(c.getSource(), name + " is " + get.apply(config) + "."))
                .then(argument("value", IntegerArgument.integer(min, max)).executes(c -> {
                    set.accept(config, IntegerArgument.getInteger(c, "value"));
                    changed(c);
                    return tell(c.getSource(), name + " is now " + get.apply(config) + ".");
                }));
    }

    private void changed(CommandContext<FabricClientCommandSource> context) {
        config.save();
        walker.replan(context.getSource().getClient());
    }

    static CompletableFuture<Suggestions> suggestBlocks(CommandContext<FabricClientCommandSource> context,
                                                        SuggestionsBuilder builder) {
        if (builder.getRemaining().startsWith("#")) {
            return SuggestionContext.suggestResource(
                    BuiltInRegistries.BLOCK.getTags().map(tag -> tag.key().location()), builder, "#");
        }
        return SuggestionContext.suggestResource(BuiltInRegistries.BLOCK.keySet(), builder);
    }

    static int tell(FabricClientCommandSource source, String message) {
        source.sendFeedback(Component.literal(message));
        return 1;
    }

    /** Why a command was turned down last. */
    static String problem = "";

    static int fail(FabricClientCommandSource source, String message) {
        problem = message;
        source.sendError(Component.literal(message));
        return 0;
    }
}
