package pathwalker;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.Suggestion;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.stats.Stats;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import pathwalker.chatgpt.Account;
import pathwalker.chatgpt.StandIn;

/** Plays short scenarios in a real client and single player world. Run with: gradlew runClientGameTest */
@SuppressWarnings("UnstableApiUsage")
public class WalkerGameTest implements FabricClientGameTest {
    /** Floor height of the arena. The player stands at Y + 1. */
    private static final int Y = 100;
    /** Which engine to use, or empty for the usual one. */
    private static final String ENGINE = System.getProperty("pathwalker.engine", "");
    private static final String ONLY = System.getProperty("pathwalker.scenario", "");
    private static final List<String> PLACES = List.of("structure village", "structure mineshaft", "structure stronghold",
            "structure shipwreck", "biome beach", "biome lush_caves", "biome river");
    /** After how many ticks to pause a task again and again, or 0. For trying it with tests that are about something else. */
    private static final int PAUSES = Integer.getInteger("pathwalker.pauses", 0);
    private static final boolean PHOTOS = Boolean.getBoolean("pathwalker.photos");
    /** Every so many ticks of a timed task, a picture is taken. */
    private static final int EVERY = Integer.getInteger("pathwalker.every", 0);

    private ClientGameTestContext context;
    private TestSingleplayerContext world;
    private final List<String> failures = new ArrayList<>();
    private int passed;
    private long stonesPlaced;
    private final List<Integer> batches = new ArrayList<>();
    private float lowestHealth;
    /** What the player did in the last ticks, written down when they get hurt. */
    private final java.util.ArrayDeque<String> recent = new java.util.ArrayDeque<>();
    private float lastHealth = 20;
    private int lowestAir;
    /** From how high up the player came down on farmland. From more than half a block, it may turn to dirt. */
    private double hardestOnField;
    private double highest;
    /** For how many ticks the player dug with the head under water. */
    private int wetDigging;
    /** Something to do once during the next run, when the player has come this far along x. */
    /** Runs in every tick of a scenario. */
    private Runnable watch;
    private Runnable surprise;
    private int surpriseAt;
    private double nearestMob;
    private int pauses = PAUSES;
    /** Whether the player went away during the last pause. */
    private boolean away;
    private int lastTicks;
    /** For how many ticks the player glided. */
    private int flown;

    @Override
    public void runTest(ClientGameTestContext context) {
        this.context = context;
        try (TestSingleplayerContext singleplayer = context.worldBuilder()
                .adjustSettings(s -> s.setAllowCommands(true)).create()) {
            world = singleplayer;
            singleplayer.getConnection().waitForChunksRender();
            hurry();
            server("gamerule minecraft:advance_time false");
            server("gamerule minecraft:spawn_mobs false");
            server("difficulty peaceful");
            scenarios();
            // Last, because they end far from where the others take place.
            elytraScenarios();
        }
        if (selected("transfer terrain") || selected("ride terrain") || java.util.stream.IntStream.rangeClosed(1, 3).anyMatch(i -> selected("horseback terrain part " + i)) || java.util.stream.IntStream.rangeClosed(1, 3).anyMatch(i -> selected("elytra terrain part " + i)) || selected("engine terrain") || selected("ocean terrain") || selected("dig terrain") || selected("walk terrain") || selected("deep terrain") || selected("far terrain") || selected("craft terrain") || selected("mine terrain") || WOODS.stream().anyMatch(b -> selected("wood terrain " + b) || selected("chest terrain " + b)) || selected("expose terrain")
                || HABITATS.stream().anyMatch(b -> selected("habitat terrain " + b))
                || java.util.stream.IntStream.rangeClosed(1, 3).anyMatch(i -> selected("plenty terrain part " + i))
                || selected("build terrain") || selected("hunt terrain") || selected("fish terrain") || selectsPlaces() || selectsBench()) {
            runTerrain();
        }
        if (selected("hard: leaves the game and comes back")) {
            rejoin();
        }
        Drawing.enabled = true;
        PathwalkerClient.LOGGER.info("SCENARIOS {} passed, {} failed {}", passed, failures.size(), failures);
        if (!failures.isEmpty()) {
            throw new AssertionError("Failed: " + failures);
        }
    }

    /** Leaves out drawing and waiting, so that the game runs many times faster than usual. */
    private void hurry() {
        Drawing.enabled = false;
        if (!ENGINE.isEmpty()) {
            context.runOnClient(c -> PathwalkerClient.config.engine = ENGINE);
        }
        server("tick rate 500");
        // As much as a search in the background gets done in a tick of the usual length.
        SearchTask.patience = 45_000_000;
    }

    private void runTerrain() {
        Drawing.enabled = true;
        try (TestSingleplayerContext singleplayer = context.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(WalkerGameTest::natural).create()) {
            world = singleplayer;
            singleplayer.getConnection().waitForChunksRender();
            hurry();
            server("difficulty peaceful");
            for (String task : BENCHES) {
                for (int place = 0; place < BENCH_PLACES.length; place++) {
                    if (ONLY.contains("bench") && selected("bench " + task + " " + place)) {
                        bench(task, place);
                    }
                }
            }
            if (selected("transfer terrain")) {
                transferTerrain();
            }
            if (selected("ride terrain")) {
                rideTerrain();
            }
            for (int part = 1; part <= 3; part++) {
                if (selected("horseback terrain part " + part)) {
                    horsebackTerrain(part);
                }
            }
            for (int part = 1; part <= 3; part++) {
                if (selected("elytra terrain part " + part)) {
                    elytraTerrain(part);
                }
            }
            for (int part = 1; part <= 3; part++) {
                if (selected("plenty terrain part " + part)) {
                    plentyTerrain(part);
                }
            }
            if (selected("engine terrain")) {
                server("gamemode survival @p");
                server("tp @p " + ground());
                kit();
                context.waitTicks(100);
                String result = EngineProof.run(context);
                PathwalkerClient.LOGGER.info("SCENARIO engine terrain: {}", result);
                check("Baritone mines by itself", carried("raw_iron") >= 6);
            }
            if (selected("ocean terrain")) {
                oceanTerrain();
            }
            if (selected("dig terrain")) {
                digTerrain();
            }
            if (selected("walk terrain")) {
                terrain();
            }
            if (selected("deep terrain")) {
                deepTerrain();
            }
            if (selected("far terrain")) {
                farTerrain();
            }
            if (selected("craft terrain")) {
                craftTerrain();
            }
            if (selected("expose terrain")) {
                exposeTerrain();
            }
            for (String biome : WOODS) {
                if (selected("wood terrain " + biome)) {
                    woodTerrain(biome, false);
                }
                if (selected("chest terrain " + biome)) {
                    woodTerrain(biome, true);
                }
            }
            for (String what : HABITATS) {
                if (selected("habitat terrain " + what)) {
                    habitatTerrain(what);
                }
            }
            if (selected("mine terrain")) {
                mineTerrain();
            }
            if (selected("build terrain")) {
                buildTerrain();
            }
            if (selectsPlaces()) {
                placeTerrain();
            }
            if (selected("fish terrain")) {
                fishTerrain();
            }
            if (selected("hunt terrain")) {
                huntTerrain();
            }
        }
    }

    private void scenarios() {
        scenario("walk", () -> {
            go("walk", "goto pos 10 101 4", 200);
            at("walk", 10, Y + 1, 4);
        });

        scenario("steps up and down", () -> {
            fill(4, 1, -8, 4, 1, 8, "stone");
            fill(5, 1, -8, 5, 2, 8, "stone");
            go("steps up and down", "goto pos 9 101 0", 200);
            at("steps up and down", 9, Y + 1, 0);
            block("steps are not dug", 5, 2, 0, "stone");
        });

        scenario("dig with pickaxe from inventory", () -> {
            wall("stone");
            server("give @p minecraft:dirt");
            server("item replace entity @p inventory.13 with minecraft:diamond_pickaxe");
            go("dig with pickaxe from inventory", "goto pos 9 101 0", 300);
            at("dig with pickaxe from inventory", 9, Y + 1, 0);
            check("pickaxe is in hand", context.computeOnClient(c ->
                    c.player.getInventory().getSelectedItem().getItem().toString().contains("diamond_pickaxe")));
        });

        scenario("protected wall is refused", () -> {
            wall("stone");
            server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
            command("goto protect add stone");
            go("protected wall is refused", "goto pos 9 101 0", 300);
            block("protected wall stands", 5, 1, 0, "stone");
            check("stayed on this side", context.computeOnClient(c -> c.player.getX() < 5));
            command("goto protect remove stone");
            check("list is empty again", context.computeOnClient(c -> PathwalkerClient.config.protectedBlocks.isEmpty()));
        });

        scenario("breaking off", () -> {
            wall("stone");
            command("goto set breaking false");
            go("breaking off", "goto pos 9 101 0", 300);
            block("wall stands with breaking off", 5, 1, 0, "stone");
            command("goto set breaking true");
        });

        scenario("containers are safe", () -> {
            wall("chest");
            go("containers are safe", "goto pos 9 101 0", 300);
            block("chest stands", 5, 1, 0, "chest");
        });

        scenario("block", () -> {
            fill(9, 1, 3, 9, 1, 3, "diamond_ore");
            go("block", "goto block diamond_ore", 200);
            check("beside the ore", context.computeOnClient(c ->
                    c.player.blockPosition().distManhattan(new BlockPos(9, Y + 1, 3)) <= 1));
            block("ore is not broken", 9, 1, 3, "diamond_ore");
        });

        scenario("mob", () -> {
            server("summon minecraft:pig 9 101 -5 {NoAI:1b}");
            context.waitTicks(10);
            go("mob", "goto mob pig", 200);
            check("beside the pig", context.computeOnClient(c -> c.player.distanceToSqr(9.5, Y + 1, -4.5) < 12));
        });

        scenario("wandering mob", () -> {
            for (int i = 0; i < 3; i++) {
                server("summon minecraft:cow 11 101 " + (i * 6 - 8));
            }
            context.waitTicks(10);
            go("wandering mob", "goto mob cow", 600);
            check("beside a cow", context.computeOnClient(c -> !c.level.getEntities(c.player,
                    c.player.getBoundingBox().inflate(4), e -> e.getType().toString().contains("cow")).isEmpty()));
        });

        scenario("swim", () -> {
            fill(3, -2, -8, 8, 0, 8, "water");
            go("swim", "goto pos 11 101 0", 400);
            at("swim", 11, Y + 1, 0);
        });

        scenario("surfaces for air", () -> {
            fill(-10, -9, -10, 10, 0, 10, "water");
            server("tp @p 0.5 95 0.5");
            context.waitTicks(215);
            go("surfaces for air", "goto pos 12 101 0", 600);
            at("surfaces for air", 12, Y + 1, 0);
        });

        scenario("ladder up", () -> {
            fill(4, 1, -8, 12, 6, 8, "bedrock");
            fill(3, 1, 0, 3, 6, 0, "ladder[facing=west]");
            go("ladder up", "goto pos 8 107 0", 400);
            at("ladder up", 8, Y + 7, 0);
            go("ladder down", "goto pos 0 101 0", 400);
            at("ladder down", 0, Y + 1, 0);
        });

        scenario("leap", () -> {
            fill(4, -4, -12, 4, 0, 12, "air");
            go("leap", "goto pos 9 101 0", 200);
            at("leap", 9, Y + 1, 0);
        });

        scenario("parkour speed", () -> {
            server("fill 0 100 0 90 100 0 minecraft:bedrock");
            int fast = timed("parkour speed", "goto pos 80 101 0", 80);
            command("goto set parkour false");
            server("tp @p 0.5 101 0.5 0 0");
            context.waitTicks(10);
            int slow = timed("parkour speed off", "goto pos 80 101 0", 80);
            command("goto set parkour true");
            check("parkour is faster, " + fast + " against " + slow + " ticks", fast < slow * 0.85);
            server("fill 15 100 0 90 100 0 minecraft:air");
        });

        scenario("parkour gaps", () -> {
            for (int gap = 1; gap <= 4; gap++) {
                arena();
                fill(3, -10, -14, 14, 0, 14, "air");
                fill(3 + gap, 0, 0, 14, 0, 0, "stone");
                go("parkour gap of " + gap, "goto pos 11 101 0", 200);
                at("parkour gap of " + gap, 11, Y + 1, 0);
            }
        });

        scenario("parkour pillars", () -> {
            fill(1, -10, -14, 14, 0, 14, "air");
            int[][] pillars = {{4, 0, 0}, {7, 1, 2}, {10, 0, -1}, {10, 0, 3}, {6, -1, 6}, {3, 0, 8}};
            for (int[] p : pillars) {
                fill(p[0], p[1], p[2], p[0], p[1], p[2], "stone");
            }
            fill(-14, -10, 1, 0, 0, 14, "air");
            go("parkour pillars", "goto pos 3 101 8", 500);
            at("parkour pillars", 3, Y + 1, 8);
            check("parkour pillars without harm", lowestHealth == 20);
        });

        scenario("parkour over lava", () -> {
            fill(3, 0, -14, 5, 0, 14, "lava");
            go("parkour over lava", "goto pos 9 101 0", 200);
            at("parkour over lava", 9, Y + 1, 0);
            check("parkour over lava without harm", lowestHealth == 20);
        });

        scenario("parkour stairs", () -> {
            for (int i = 0; i < 6; i++) {
                fill(3 + i, 1, -1, 14, 1 + i, 1, "stone");
            }
            timed("parkour up", "goto pos 12 107 0", 12);
            timed("parkour down", "goto pos 0 101 0", 0);
            check("parkour stairs without harm", lowestHealth == 20);
        });

        scenario("parkour in creative", () -> {
            server("gamemode creative @p");
            for (int i = 0; i < 4; i++) {
                fill(5 + i, 1, -1, 14, 1 + i, 1, "stone");
            }
            fill(-14, 3, -1, 14, 3, 1, "stone");
            fill(5, 3, -1, 8, 3, 1, "air");
            fill(5, 1, -1, 5, 1, 1, "stone");
            go("creative low tunnel and steps", "goto pos 10 105 0", 300);
            at("creative low tunnel and steps", 10, Y + 5, 0);
            fill(0, 14, 0, 0, 14, 0, "stone");
            server("tp @p 0.5 115 0.5");
            context.waitTicks(15);
            go("creative long fall", "goto pos -6 104 0", 200);
            at("creative long fall", -6, Y + 4, 0);
            check("not flying", context.computeOnClient(c -> !c.player.getAbilities().flying));
        });

        scenario("parkour off", () -> {
            command("goto set parkour false");
            fill(3, -10, -14, 5, 0, 14, "air");
            go("parkour off", "goto pos 9 101 0", 200);
            check("parkour off stays on this side", context.computeOnClient(c -> c.player.getX() < 4));
            command("goto set parkour true");
        });

        scenario("bucket landing", () -> {
            for (int height : new int[] {5, 14, 60}) {
                arena();
                fill(0, height, 0, 0, height, 0, "stone");
                server("item replace entity @p inventory.4 with minecraft:water_bucket");
                server("tp @p 0.5 " + (Y + height + 1) + " 0.5");
                context.waitTicks(15);
                String name = "bucket landing from " + height;
                go(name, "goto pos 6 101 0", 400);
                at(name, 6, Y + 1, 0);
                check(name + " without harm, health " + lowestHealth, lowestHealth == 20);
                check(name + " keeps the water", carried("water_bucket") == 1);
                context.waitTicks(20);
                check(name + " leaves none behind", blocks("water", -4, 1, -4, 8, 1, 4) == 0);
                fill(0, height, 0, 0, height, 0, "air");
            }
        });

        scenario("bucket with chat open", () -> {
            fill(0, 40, 0, 0, 40, 0, "stone");
            server("give @p minecraft:water_bucket");
            server("tp @p 0.5 141 0.5");
            context.waitTicks(15);
            command("goto pos 6 101 0");
            context.waitFor(c -> c.player.getY() < 130);
            context.setScreen(() -> new ChatScreen("", false));
            context.waitTicks(60);
            check("lands unharmed with the chat open", context.computeOnClient(c ->
                    c.player.getHealth() == 20 && c.player.getY() < 103));
            context.setScreen(() -> null);
            go("bucket with chat open", "goto pos 6 101 0", 200);
            check("water is back after the chat", carried("water_bucket") == 1);
            fill(0, 40, 0, 0, 40, 0, "air");
        });

        scenario("bucket catches a stumble", () -> {
            fill(-13, 30, 0, 14, 30, 0, "stone");
            server("give @p minecraft:water_bucket");
            server("tp @p -12.5 131 0.5");
            context.waitTicks(15);
            command("goto pos 14 131 0");
            context.waitFor(c -> c.player.getX() > -10);
            fill(-13, 30, 0, 14, 30, 0, "air");
            context.waitTicks(60);
            check("the bucket breaks an unplanned fall, health " + context.computeOnClient(c -> c.player.getHealth()),
                    context.computeOnClient(c -> c.player.getHealth() == 20 && c.player.getY() >= 101 && c.player.getY() < 103));
            context.runOnClient(c -> PathwalkerClient.LOGGER.info("SCENARIO stumbled to {}", c.player.position()));
            check("and the water is back", carried("water_bucket") == 1);
            command("goto stop");
        });

        scenario("too hungry for parkour", () -> {
            context.runOnClient(c -> c.player.getFoodData().setFoodLevel(6));
            fill(3, -10, -14, 5, 0, 14, "air");
            command("goto pos 9 101 0");
            context.runOnClient(c -> c.player.getFoodData().setFoodLevel(6));
            context.waitTicks(40);
            check("too hungry to leap", context.computeOnClient(c -> c.player.getX() < 4 && c.player.getY() > 100));
            command("goto stop");
            context.runOnClient(c -> c.player.getFoodData().setFoodLevel(20));
        });

        scenario("swim over a shelf", () -> {
            fill(2, -3, -14, 6, 0, 14, "water");
            fill(7, 0, -14, 12, 0, 14, "water");
            go("swim over a shelf", "goto pos 14 101 0", 300);
            at("swim over a shelf", 14, Y + 1, 0);
            go("swim back over a shelf", "goto pos 0 101 0", 300);
            at("swim back over a shelf", 0, Y + 1, 0);
        });

        scenario("bucket refused", () -> {
            fill(0, 12, 0, 0, 12, 0, "bedrock");
            server("tp @p 0.5 113 0.5");
            context.waitTicks(15);
            go("bucket refused without one", "goto pos 6 101 0", 100);
            check("stays up without a bucket at " + context.computeOnClient(c -> c.player.position()), context.computeOnClient(c -> c.player.getY() > 112));
            server("give @p minecraft:water_bucket");
            fill(-5, 0, -5, 5, 0, 5, "oak_leaves[persistent=true]");
            fill(-5, -1, -5, 5, -1, 5, "stone");
            go("bucket refused over leaves", "goto pos 3 101 0", 100);
            check("stays up over leaves", context.computeOnClient(c -> c.player.getY() > 112));
            fill(0, 12, 0, 0, 12, 0, "air");
            context.waitTicks(60);
        });

        scenario("horse on the flat", () -> {
            fill(-14, 0, -14, 80, 0, 14, "bedrock");
            int walk = timed("flat on foot", "goto pos 70 101 5", 70);
            server("tp @p 0.5 101 0.5 0 0");
            mount("horse", 0.225, 0.7);
            int ride = ride("flat on a horse", "goto pos 70 101 5", 70, 101, 5, 600);
            check("a horse is faster, " + ride + " against " + walk + " ticks", ride < walk * 0.8);
        });

        scenario("horse round corners", () -> {
            // A gap one block wide straight ahead and one two blocks wide further away, then stairs.
            fill(4, 1, -14, 4, 6, 14, "stone");
            fill(4, 1, 0, 4, 6, 0, "air");
            fill(4, 1, 8, 4, 6, 9, "air");
            fill(8, 1, -14, 8, 1, 14, "stone");
            fill(9, 1, -14, 9, 2, 14, "stone");
            fill(10, 1, -14, 13, 3, 14, "stone");
            mount("horse", 0.3, 0.7);
            ride("horse round corners", "goto pos 12 104 -5", 12, 104, -5, 600);
            check("nothing broken", blocks("stone", 4, 1, -14, 4, 6, 14) == 29 * 6 - 18);
            ride("horse back down", "goto pos -5 101 0", -5, 101, 0, 600);
        });

        for (double jump : new double[] {0.5, 0.7, 1}) {
            scenario("horse jumps with " + jump, () -> {
                fill(-14, -9, -14, 40, 0, 14, "bedrock");
                fill(5, -5, -14, 7, 0, 14, "air");
                fill(14, 1, -14, 14, 1, 14, "oak_fence");
                if (jump > 0.6) {
                    fill(21, 1, -14, 21, 2, 14, "stone");
                    fill(27, -5, -14, 30, 0, 14, "air");
                }
                mount("mule", 0.2, jump);
                ride("jumps with " + jump, "goto pos 36 101 0", 36, 101, 0, 900);
                ride("jumps back with " + jump, "goto pos -5 101 0", -5, 101, 0, 900);
            });
        }

        scenario("fast horse jumps", () -> {
            fill(-14, -9, -14, 40, 0, 14, "bedrock");
            fill(5, -5, -14, 8, 0, 14, "air");
            fill(14, 1, -14, 14, 2, 14, "cobblestone_wall");
            fill(20, 1, -14, 23, 3, 14, "stone");
            mount("horse", 0.3375, 1);
            ride("fast horse jumps", "goto pos 36 101 0", 36, 101, 0, 900);
            ride("fast horse jumps back", "goto pos -5 101 0", -5, 101, 0, 900);
        });

        scenario("horse jumps onto a roof", () -> {
            fill(-14, -9, -14, 40, 0, 14, "bedrock");
            fill(5, 3, -14, 9, 3, 14, "oak_planks");
            fill(5, 1, 6, 9, 2, 7, "stone");
            fill(10, 1, -14, 40, 3, 14, "stone");
            mount("horse", 0.24, 0.85);
            // It can't jump where there is a hollow below the edge.
            ride("horse jumps onto a roof", "goto pos 20 104 0", 20, 104, 0, 900);
            fill(-14, 1, -14, 40, 3, 14, "air");
        });

        scenario("horse jumps from ice", () -> {
            fill(-14, -9, -14, 40, 0, 14, "bedrock");
            fill(-14, 0, -14, 40, 0, 14, "packed_ice");
            fill(8, -5, -14, 10, 0, 14, "air");
            mount("horse", 0.225, 0.7);
            ride("horse jumps from ice", "goto pos 30 101 0", 30, 101, 0, 900);
        });

        scenario("horse rides on behind the chat", () -> {
            fill(-14, 0, -14, 40, 0, 14, "bedrock");
            mount("horse", 0.225, 0.7);
            command("goto pos 36 101 0");
            context.waitTicks(20);
            context.setScreen(() -> new ChatScreen("", false));
            double x = context.computeOnClient(c -> c.player.getX());
            context.waitTicks(20);
            check("rides on with the chat open", context.computeOnClient(c -> c.player.getX()) > x + 4);
            context.setScreen(() -> null);
            command("goto stop");
            context.waitTicks(20);
            double stopped = context.computeOnClient(c -> c.player.getX());
            context.waitTicks(10);
            check("the horse stands still", Math.abs(context.computeOnClient(c -> c.player.getX()) - stopped) < 0.1);
            check("still on the horse", context.computeOnClient(c -> Riding.horse(c.player) != null));
        });

        scenario("horse through a lake", () -> {
            fill(-14, -5, -14, 40, 0, 14, "bedrock");
            fill(5, -4, -14, 25, 0, 14, "water");
            mount("horse", 0.225, 0.7);
            ride("horse through a lake", "goto pos 32 101 0", 32, 101, 0, 900);
        });

        scenario("horse goes into water", () -> {
            fill(-14, -9, -14, 40, 0, 14, "bedrock");
            fill(8, -7, -14, 25, 0, 14, "water");
            fill(-14, 1, -14, 7, 1, 14, "stone");
            fill(5, 2, -14, 7, 5, 14, "air");
            server("tp @p 0.5 " + (Y + 2) + " 0.5");
            context.waitTicks(5);
            mount("horse", 0.225, 0.7);
            ride("horse goes into water", "goto pos 32 101 0", 32, 101, 0, 900);
        });

        scenario("horse doesn't dive", () -> {
            fill(-14, -9, -14, 40, 0, 14, "bedrock");
            fill(8, -7, -14, 25, 0, 14, "water");
            fill(-14, 1, -14, 7, 3, 14, "stone");
            // A way down at the side.
            fill(5, 2, 10, 7, 3, 14, "air");
            server("tp @p 0.5 " + (Y + 4) + " 0.5");
            context.waitTicks(5);
            mount("horse", 0.225, 0.7);
            ride("horse doesn't dive", "goto pos 32 101 0", 32, 101, 0, 900);
            fill(-14, 1, -14, 40, 4, 14, "air");
        });

        scenario("horse is left outside", () -> {
            fill(6, 1, -5, 12, 5, 5, "stone");
            fill(7, 1, -4, 11, 4, 4, "air");
            fill(6, 1, 0, 6, 2, 0, "air");
            mount("horse", 0.225, 0.7);
            go("horse is left outside", "goto pos 9 101 2", 600);
            at("horse is left outside", 9, Y + 1, 2);
            check("on foot at the end", context.computeOnClient(c -> !c.player.isPassenger()));
        });

        scenario("horse keeps away from lava", () -> {
            fill(4, 0, -14, 6, 0, 14, "lava");
            fill(4, 0, 5, 6, 0, 7, "bedrock");
            mount("horse", 0.3375, 0.4);
            ride("horse keeps away from lava", "goto pos 12 101 0", 12, 101, 0, 900);
        });

        scenario("gets on and off a horse on the way", () -> {
            fill(-14, 0, -14, 40, 0, 14, "bedrock");
            mount("horse", 0.225, 0.7);
            command("mine coal_ore 1");
            check("no mining on a horse", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            command("goto pos 36 101 0");
            context.waitTicks(20);
            server("ride @p dismount");
            context.waitTicks(20);
            check("goes on without the horse", context.computeOnClient(c -> PathwalkerClient.walker.active() && !c.player.isPassenger()));
            server("ride @p mount @e[type=minecraft:horse,limit=1]");
            context.waitTicks(60);
            check("rode on", context.computeOnClient(c -> Riding.horse(c.player) != null && c.player.getX() > 20));
        });

        scenario("no riding without a saddle", () -> {
            server("summon minecraft:horse 1 101 1 {Tame:1b,NoAI:1b}");
            context.waitTicks(5);
            server("ride @p mount @e[type=minecraft:horse,limit=1]");
            context.waitTicks(10);
            command("goto pos 9 101 0");
            check("not without a saddle", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
        });

        scenario("boat over a lake", () -> {
            lake();
            int swim = timed("lake without a boat", "goto pos 100 101 0", 100);
            server("tp @p 0.5 101 0.5 0 0");
            server("give @p minecraft:oak_boat");
            context.waitTicks(20);
            int boat = timed("lake with a boat", "goto pos 100 101 0", 100);
            check("a boat is faster, " + boat + " against " + swim + " ticks", boat < swim * 0.75);
            check("has the boat back", carried("oak_boat") == 1);
            check("no boat left behind", boats() == 0);
            command("goto set boat false");
            server("tp @p 0.5 101 0.5 0 0");
            context.waitTicks(10);
            command("goto pos 100 101 0");
            context.waitTicks(200);
            check("no boat when that is off", boats() == 0 && carried("oak_boat") == 1);
            command("goto stop");
            command("goto set boat true");
            server("tp @p 0.5 101 0.5 0 0");
            context.waitTicks(10);
            command("goto pos 100 101 0");
            for (int i = 0; i < 400 && context.computeOnClient(c -> c.player.getX() < 40); i++) {
                context.waitTick();
            }
            check("rows", context.computeOnClient(c -> Boating.isRiding(c.player)));
            command("goto stop");
            context.waitTicks(40);
            check("stays in the boat when stopped", context.computeOnClient(c -> Boating.isRiding(c.player)));
            go("goes on in the boat", "goto pos 100 101 0", 800);
            check("got out on the other side", context.computeOnClient(c -> !c.player.isPassenger()));
            check("has the boat back after a stop", carried("oak_boat") == 1);
            command("goto pos 70 100 0");
            waitForArrival(800);
            check("gets out in the middle", context.computeOnClient(c -> !c.player.isPassenger() && c.player.getBlockX() == 70));
            check("has the boat back in the middle", carried("oak_boat") == 1);
            dry();
        });

        scenario("no boat for a pond", () -> {
            fill(2, -3, -8, 12, 0, 8, "water");
            server("give @p minecraft:oak_boat");
            context.waitTicks(10);
            go("pond", "goto pos 13 101 0", 300);
            at("pond", 13, Y + 1, 0);
            check("boat not used", carried("oak_boat") == 1);
        });

        scenario("fast swimming", () -> {
            server("fill 2 97 -2 70 100 2 minecraft:bedrock");
            server("fill 3 98 -1 60 100 1 minecraft:water");
            int fast = timed("fast swimming", "goto pos 64 101 0", 64);
            check("swims at a sprint, " + fast + " ticks", fast < 480);
            check("swims with air to spare, " + lowestAir, lowestAir > 60);
            server("fill 15 97 -2 70 100 2 minecraft:air");
        });

        for (boolean parkour : new boolean[] {true, false}) {
            String how = parkour ? "" : " when walking";
            scenario("new lava on the way" + how, () -> {
                command("goto set parkour " + parkour);
                server("tp @p -11.5 101 0.5");
                surpriseAt = -5;
                surprise = () -> fill(2, 1, -3, 2, 1, 3, "lava");
                go("new lava on the way" + how, "goto pos 12 101 0", 900);
                at("new lava on the way" + how, 12, Y + 1, 0);
                command("goto set parkour true");
            });

            scenario("floor gone on the way" + how, () -> {
                command("goto set parkour " + parkour);
                server("tp @p -11.5 101 0.5");
                fill(1, -9, -9, 9, 0, 9, "bedrock");
                surpriseAt = -5;
                surprise = () -> fill(1, -9, -9, 9, 0, 9, "air");
                go("floor gone on the way" + how, "goto pos 12 101 0", 900);
                at("floor gone on the way" + how, 12, Y + 1, 0);
                command("goto set parkour true");
            });
        }

        scenario("round a monster", () -> {
            night();
            String mob = "summon minecraft:zombie 0 101 0 {NoAI:1b}";
            server("tp @p -11.5 101 0.5");
            server(mob);
            go("round a monster", "goto pos 11 101 0", 600);
            at("round a monster", 11, Y + 1, 0);
            check("kept away, nearest " + nearestMob, nearestMob > 3);
            command("goto set avoid false");
            go("past a monster", "goto pos -11 101 0", 600);
            check("went straight when told to, nearest " + nearestMob, nearestMob < 3);
            command("goto set avoid true");
            server("kill @e[type=zombie]");
            surpriseAt = -8;
            surprise = () -> server("summon minecraft:zombie 2 101 0 {NoAI:1b}");
            go("round a new monster", "goto pos 11 101 0", 600);
            at("round a new monster", 11, Y + 1, 0);
            check("kept away from the new one, nearest " + nearestMob, nearestMob > 2.5);
        });

        scenario("round a spawner", () -> {
            night();
            fill(0, 1, -13, 0, 1, -13, "spawner");
            server("tp @p -11.5 101 -3.5");
            boolean[] around = new boolean[1];
            surpriseAt = -1;
            surprise = () -> around[0] = context.computeOnClient(c -> c.player.getZ()) > 1;
            go("round a spawner", "goto pos 12 101 -4", 600);
            at("round a spawner", 12, Y + 1, -4);
            check("kept away from the spawner", around[0]);
        });

        scenario("back to where you died", () -> {
            meadow();
            server("give @p minecraft:diamond 3");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:bread 7");
            // In the air, so that the exact spot is no place to stand.
            server("tp @p 5.5 104 5.5");
            server("kill @p");
            context.waitTicks(10);
            // The screen that waits for the world only goes away once something has been drawn.
            Drawing.enabled = true;
            context.runOnClient(c -> c.player.respawn());
            context.waitTicks(5);
            context.waitFor(c -> c.gui.screen() == null);
            Drawing.enabled = false;
            server("tp @p -10.5 101 -10.5");
            context.waitTicks(20);
            check("nothing left after dying", carried("diamond") == 0);
            check("death is a waypoint", context.computeOnClient(c -> PathwalkerClient.waypoints.here(c).containsKey("death")));
            // The way a click on the message sends it.
            context.runOnClient(c -> c.player.connection.sendUnattendedCommand("goto waypoint death", null));
            context.waitTick();
            check("a click sets off", context.computeOnClient(c -> PathwalkerClient.walker.active()));
            go("back to where you died", "goto waypoint death", 900);
            check("got everything back", carried("diamond") == 3 && carried("iron_pickaxe") == 1 && carried("bread") == 7);
            go("nothing left there", "goto waypoint death", 900);
            command("wp remove death");
        });

        scenario("doors closed behind", () -> {
            // Two walls with a door each and little room between them, then a gate, an open door and a sideways one.
            doorway(2, "oak_door[facing=east", false);
            doorway(4, "spruce_door[facing=west", false);
            fill(6, 1, -14, 6, 14, 14, "bedrock");
            fill(6, 1, 0, 6, 1, 0, "oak_fence_gate[facing=east]");
            fill(6, 2, 0, 6, 2, 0, "air");
            doorway(8, "birch_door[hinge=right,facing=east", true);
            doorway(10, "oak_door[facing=north", true);
            go("doors closed behind", "goto pos 12 101 0", 400);
            at("doors closed behind", 12, Y + 1, 0);
            for (int x : new int[] {2, 4, 6, 8, 10}) {
                check("closed behind at " + x, isClosed(x, 1, 0));
            }
            go("doors on the way back", "goto pos 0 101 0", 400);
            at("doors on the way back", 0, Y + 1, 0);
            for (int x : new int[] {2, 4, 6, 8, 10}) {
                check("closed on the way back at " + x, isClosed(x, 1, 0));
            }
            // Ending right behind a door, turning off right behind one, and holding a block that could be placed.
            server("give @p dirt 5");
            go("just behind a door", "goto pos 3 101 0", 200);
            context.waitTicks(10);
            at("just behind a door", 3, Y + 1, 0);
            check("closed when ending next to it", isClosed(2, 1, 0) && isClosed(4, 1, 0));
            go("round the corner", "goto pos 1 101 3", 200);
            check("closed when turning off", isClosed(2, 1, 0));
            command("goto set closedoors false");
            go("leaves doors open", "goto pos 3 101 0", 200);
            context.waitTicks(10);
            check("left open when asked to", !isClosed(2, 1, 0));
            command("goto set closedoors true");
        });

        scenario("door", () -> {
            wall("bedrock");
            fill(5, 1, 0, 5, 1, 0, "oak_door[facing=east,half=lower]");
            fill(5, 2, 0, 5, 2, 0, "oak_door[facing=east,half=upper]");
            go("door", "goto pos 9 101 0", 300);
            at("door", 9, Y + 1, 0);
            check("door is closed again", isClosed(5, 1, 0));
        });

        scenario("dig down", () -> {
            server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
            fill(-12, -9, -12, 12, 0, 12, "stone");
            go("dig down", "goto pos 3 94 0", 900);
            at("dig down", 3, Y - 6, 0);
            go("dig back up", "goto pos 8 101 0", 900);
            at("dig back up", 8, Y + 1, 0);
        });

        scenario("dig down through rails", () -> {
            server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
            fill(-3, -9, -3, 3, 0, 3, "stone");
            fill(0, 1, -3, 0, 1, 3, "rail");
            go("dig down through rails", "goto pos 0 95 0", 600);
            at("dig down through rails", 0, Y - 5, 0);
            fill(6, -9, -3, 9, 0, 3, "stone");
            fill(6, 1, -3, 9, 1, 3, "moss_carpet");
            server("tp @p 7.5 102 0.5");
            context.waitTicks(10);
            go("dig down through a carpet", "goto pos 7 95 0", 600);
            at("dig down through a carpet", 7, Y - 5, 0);
        });

        scenario("dig through falling sand", () -> {
            wall("sand");
            server("item replace entity @p hotbar.3 with minecraft:diamond_shovel");
            go("dig through falling sand", "goto pos 9 101 0", 600);
            at("dig through falling sand", 9, Y + 1, 0);
        });

        scenario("under gravel", () -> {
            server("item replace entity @p hotbar.3 with minecraft:diamond_shovel");
            fill(-1, 1, -1, 1, 5, 1, "gravel");
            fight("under gravel", "goto pos 9 101 0", 600);
            at("under gravel", 9, Y + 1, 0);
        });

        for (String engine : List.of(Config.BARITONE, Config.CLASSIC)) {
            scenario("no tunnel over loose gravel, " + engine, () -> {
                fill(1, -12, -3, 9, 5, 3, "bedrock");
                fill(1, 1, -1, 9, 2, 1, "stone");
                fill(3, -10, 0, 7, -1, 0, "air");
                fill(3, 0, 0, 7, 0, 0, "gravel strict");
                fill(1, 1, -14, 1, 5, -4, "bedrock");
                fill(1, 1, 4, 1, 5, 14, "bedrock");
                server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
                command("goto set engine " + engine);
                try {
                    go("no tunnel over loose gravel, " + engine, "goto pos 11 101 0", 1500);
                    at("no tunnel over loose gravel, " + engine, 11, Y + 1, 0);
                    check("the gravel stayed up, " + engine, blocks("gravel", 3, 0, 0, 7, 0, 0) == 5);
                } finally {
                    command("goto set engine baritone");
                }
            });
        }

        scenario("no digging onto loose gravel", () -> {
            server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
            fill(-12, -16, -12, 12, 0, 12, "stone");
            fill(0, -15, 0, 0, -3, 0, "air");
            fill(0, -2, 0, 0, -2, 0, "gravel strict");
            go("no digging onto loose gravel", "goto pos 0 91 3", 1500);
            at("no digging onto loose gravel", 0, Y - 9, 3);
        });

        scenario("path on screen", () -> {
            Drawing.enabled = true;
            context.waitTicks(20);
            fill(4, 1, -14, 4, 1, 14, "stone");
            fill(7, 1, -14, 7, 6, 14, "stone");
            fill(11, 1, 3, 11, 1, 3, "diamond_ore");
            server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
            server("tp @p -5.5 101 0.5 -90 12");
            context.waitTicks(10);
            command("goto block diamond_ore");
            context.waitTicks(8);
            check("path is drawn", drawn() > 0);
            photo("path-first-person");
            command("goto set path false");
            context.waitTicks(3);
            check("path is hidden", drawn() == 0);
            command("goto set path true");
            server("tp @p -5.5 101 0.5 -90 12");
            context.waitTicks(8);
            check("path is drawn again", drawn() > 0);
            command("goto stop");
            context.waitTicks(3);
            check("path goes away on stop", drawn() == 0);
            server("tp @p -5.5 101 0.5 -90 12");
            go("path on screen", "goto block diamond_ore", 300);
            context.waitTicks(3);
            check("path goes away on arrival", drawn() == 0);
            Drawing.enabled = false;
        });

        scenario("far target", () -> {
            context.runOnClient(c -> c.options.renderDistance().set(6));
            server("tp @p 0.5 -60 40.5");
            server("forceload add 700 40");
            context.waitTicks(100);
            server("setblock 700 -60 40 minecraft:diamond_ore");
            context.waitTicks(20);
            server("forceload remove all");
            context.waitTicks(20);
            command("goto set range 128");
            go("far target with a limit", "goto block diamond_ore", 200);
            check("not found within 128", context.computeOnClient(c -> c.player.getX() < 2));
            command("goto set range unlimited");
            go("far target", "goto block diamond_ore", 4000);
            check("reached the far ore", context.computeOnClient(c -> c.player.getX() > 698));
            go("far coordinates", "goto pos 400 -60 -200", 4000);
            at("far coordinates", 400, -60, -200);
        });

        scenario("tunnel speed", () -> {
            server("gamemode survival @p");
            server("give @p minecraft:iron_pickaxe");
            fill(2, 1, -14, 14, 12, 14, "stone");
            command("goto set placing false");
            int ticks = timed("tunnel speed", "goto pos 13 101 0", 13);
            server("tp @p 0.5 101 0.5 0 0");
            context.waitTicks(10);
            int up = timed("tunnel speed up", "goto pos 12 111 4", 12);
            command("goto set placing true");
            check("digs upwards quickly, " + up + " ticks", up < 700);
            check("digs a tunnel quickly, " + ticks + " ticks", ticks < 400);
        });

        scenario("pillar speed", () -> {
            server("gamemode survival @p");
            server("give @p minecraft:cobblestone 64");
            int ticks = timed("pillar speed", "goto pos 0 121 0", 0);
            check("climbs quickly, " + ticks + " ticks", ticks < 260);
        });

        scenario("soul sand speed", () -> {
            server("fill 0 100 0 60 100 0 minecraft:bedrock");
            int plain = timed("plain speed", "goto pos 30 101 0", 30);
            server("tp @p 0.5 101 0.5 0 0");
            server("fill 2 100 0 28 100 0 minecraft:soul_sand");
            context.waitTicks(10);
            int slow = timed("soul sand speed", "goto pos 30 101 0", 30);
            PathwalkerClient.LOGGER.info("SCENARIO soul sand takes {} instead of {} ticks", slow, plain);
        });

        scenario("effects on digging", () -> {
            server("gamemode survival @p");
            server("give @p minecraft:iron_pickaxe");
            context.waitTicks(5);
            double plain = stoneTicks();
            server("effect give @p minecraft:haste 100 1");
            context.waitTicks(5);
            double haste = stoneTicks();
            server("effect clear @p");
            server("effect give @p minecraft:mining_fatigue 100 0");
            context.waitTicks(5);
            double fatigue = stoneTicks();
            check("counts effects, " + haste + " < " + plain + " < " + fatigue, haste < plain && fatigue > 3 * plain);
        });

        scenario("mine a vein and return", () -> {
            server("tp @p -8.5 101 0.5");
            context.waitTicks(10);
            command("wp add home");
            fill(6, 1, 0, 7, 2, 1, "diamond_ore");
            fill(9, 1, -6, 9, 1, -6, "deepslate_diamond_ore");
            fill(12, 1, 6, 12, 1, 6, "diamond_ore");
            server("give @p minecraft:golden_pickaxe");
            server("item replace entity @p inventory.13 with minecraft:iron_pickaxe");
            go("mine 9", "mine diamond_ore 9 return home", 1200);
            check("nine diamonds picked up", carried("diamond") == 9);
            at("back home", -9, Y + 1, 0);
        });

        scenario("materials are not used to climb", () -> {
            // At the bottom of a pit, with only just enough stone for the furnace.
            fill(-14, 1, -14, 14, 5, 14, "stone");
            fill(-6, 1, -1, -4, 5, 1, "air");
            fill(-14, 5, -14, 14, 5, 14, "grass_block");
            fill(-6, 5, -1, -4, 5, 1, "air");
            tree("oak", 6, 6, 0);
            server("tp @p -4.5 101 0.5");
            server("give @p minecraft:cobblestone 8");
            server("give @p minecraft:wooden_pickaxe");
            watch = () -> stonesPlaced = Math.max(stonesPlaced, blocks("cobblestone", -14, 1, -14, 14, 12, 14));
            stonesPlaced = 0;
            go("materials are not used to climb", "craft furnace", 3000);
            check("a furnace", carried("furnace") == 1);
            check("no cobblestone was placed, but " + stonesPlaced, stonesPlaced == 0);
            watch = null;
        });
        scenario("materials bridge a gap when nothing else can", () -> {
            fill(-14, 0, -14, 14, 0, 14, "air");
            fill(-14, 0, -2, -4, 0, 2, "bedrock");
            fill(4, 0, -2, 14, 0, 2, "bedrock");
            tree("oak", 10, 1, 0);
            server("tp @p -8.5 101 0.5");
            server("give @p minecraft:cobblestone 20");
            go("materials bridge a gap when nothing else can", "craft furnace", 3000);
            check("a furnace from the other side", carried("furnace") == 1);
        });
        scenario("nearest kind of tree", () -> {
            meadow();
            // The logs of a house, which are not for cutting.
            fill(-3, 1, 5, -3, 3, 5, "oak_log");
            fill(-2, 1, 5, 0, 3, 5, "oak_planks");
            tree("oak", 12, 1, -8);
            tree("birch", -9, 1, 0);
            tree("spruce", -9, 1, -9);
            // Three logs are needed, and each tree has two.
            go("nearest kind of tree", "craft chest", 3000);
            check("a chest", carried("chest") == 1);
            check("the house stays", blocks("oak_log", -3, 1, 5, -3, 3, 5) == 3);
            check("the birch was cut", blocks("birch_log", -14, 1, -14, 14, 6, 14) == 0);
            check("then the spruce", blocks("spruce_log", -14, 1, -14, 14, 6, 14) < 2);
            check("the far oak stays", blocks("oak_log", 12, 1, -8, 12, 6, -8) == 2);
        });
        scenario("a nearer tree comes into sight", () -> {
            fill(14, 0, -2, 60, 0, 2, "stone");
            tree("oak", 58, 1, 0);
            server("tp @p -11.5 101 0.5");
            surpriseAt = -6;
            surprise = () -> tree("oak", 20, 1, 0);
            // At full speed the player can be past that spot before the tree is there.
            server("tick rate 60");
            go("a nearer tree comes into sight", "mine oak_log 1", 2000);
            server("tick rate 500");
            check("the nearer one was cut, all of it", blocks("oak_log", 20, 1, 0, 20, 3, 0) == 0);
            check("the far one stays", blocks("oak_log", 58, 1, 0, 58, 3, 0) == 2);
            fill(14, 0, -2, 60, 6, 2, "air");
        });
        scenario("mine part of a tree", () -> {
            meadow();
            tree("oak", 6, 1, 0);
            command("goto set wholetrees false");
            go("mine part of a tree", "mine oak_log 1", 2000);
            command("goto set wholetrees true");
            check("the rest of the tree stays", blocks("oak_log", 6, 1, 0, 6, 6, 0) == 1);
        });
        scenario("mine one tree after the other", () -> {
            meadow();
            grove(new int[][] {{5, 0, 6}, {5, 5, 5}, {9, 2, 6}, {-6, -4, 5}, {1, -8, 6}});
            trees("mine logs", "mine oak_log 28", new int[][] {{5, 0}, {5, 5}, {9, 2}, {-6, -4}, {1, -8}}, 5000);
            check("all 28 logs", carried("oak_log") == 28);
        });

        scenario("mine part of a grove", () -> {
            meadow();
            grove(new int[][] {{5, 0, 6}, {5, 4, 6}, {8, 2, 6}, {-6, -4, 6}});
            trees("mine two trees", "mine oak_log 12", new int[][] {{5, 0}, {5, 4}, {8, 2}, {-6, -4}}, 3000);
            check("twelve logs", carried("oak_log") == 12);
            check("two whole trees, " + blocks("oak_log", -14, 1, -14, 14, 14, 14) + " logs left", blocks("oak_log", -14, 1, -14, 14, 14, 14) == 12);
        });

        scenario("mine tall trees", () -> {
            meadow();
            grove(new int[][] {{5, 0, 10}, {5, 6, 9}, {-7, -4, 10}});
            trees("mine tall trees", "mine oak_log 29", new int[][] {{5, 0}, {5, 6}, {-7, -4}}, 6000);
            check("all 29 logs", carried("oak_log") == 29);
        });

        scenario("mine trees that grew", () -> {
            meadow();
            server("place feature minecraft:fancy_oak 6 101 0");
            server("place feature minecraft:birch 6 101 8");
            server("place feature minecraft:spruce -7 101 -6");
            server("place feature minecraft:oak -6 101 7");
            context.waitTicks(10);
            long logs = blocks("oak_log", -14, 1, -14, 14, 14, 14) + blocks("birch_log", -14, 1, -14, 14, 14, 14)
                    + blocks("spruce_log", -14, 1, -14, 14, 14, 14);
            grove(new int[0][]);
            trees("mine trees that grew", "mine #minecraft:logs " + logs, new int[][] {{6, 8}, {-7, -6}, {-6, 7}}, 8000);
            String left = context.computeOnClient(c -> BlockPos.betweenClosedStream(-14, Y + 1, -14, 14, Y + 14, 14)
                    .filter(p -> c.level.getBlockState(p).is(BlockTags.LOGS)).map(BlockPos::toShortString).toList().toString());
            String dropped = context.computeOnClient(c -> {
                List<String> items = new ArrayList<>();
                for (var e : c.level.entitiesForRendering()) {
                    if (e instanceof net.minecraft.world.entity.item.ItemEntity item && item.getItem().is(net.minecraft.tags.ItemTags.LOGS)
                            // Those on top of leaves come down when the leaves are gone.
                            && item.onGround() && item.getY() < Y + 2) {
                        items.add(item.position() + " x" + item.getItem().getCount() + " on " + c.level.getBlockState(item.blockPosition().below()));
                    }
                }
                return items.toString();
            });
            check("no logs left on the ground " + dropped, dropped.equals("[]"));
            check("no logs left of " + logs + " " + left, blocks("oak_log", -14, 1, -14, 14, 14, 14) + blocks("birch_log", -14, 1, -14, 14, 14, 14)
                    + blocks("spruce_log", -14, 1, -14, 14, 14, 14) == 0);
        });

        for (String kind : List.of("acacia", "dark_oak", "pale_oak", "cherry", "mangrove", "tall_mangrove", "jungle_tree",
                "mega_jungle_tree", "mega_spruce", "fancy_oak", "azalea_tree", "red_poplar", "yellow_poplar")) {
            for (int round = 1; round <= Integer.getInteger("pathwalker.rounds", 3); round++) {
                scenario("whole tree " + kind + " " + round, () -> wholeTrees(kind));
                scenario("chest from " + kind + " " + round, () -> craftWholeTrees(kind));
            }
        }

        scenario("loose wood is used and houses are not", () -> {
            meadow();
            // What is left of an acacia, a fallen birch and a stump, all without leaves.
            fill(7, 5, 6, 7, 6, 6, "acacia_log");
            fill(8, 7, 6, 8, 7, 6, "acacia_log");
            fill(-9, 1, 3, -6, 1, 3, "birch_log[axis=x]");
            fill(6, 1, -8, 6, 2, -8, "spruce_log");
            // A hut of nothing but logs, and a post that holds up a roof.
            fill(-5, 1, -12, -1, 3, -8, "oak_log");
            fill(-4, 1, -11, -2, 3, -9, "air");
            fill(-3, 1, -8, -3, 2, -8, "air");
            fill(3, 1, 0, 3, 3, 0, "oak_log");
            fill(2, 4, -1, 4, 4, 1, "oak_planks");
            long hut = blocks("oak_log", -14, 1, -14, 14, 14, 14);
            server("give @p minecraft:iron_axe");
            server("give @p minecraft:crafting_table");
            command("goto set range 40");
            go("loose wood is used", "craft chest 2 barrel", 6000);
            command("goto set range unlimited");
            check("a barrel and two chests from loose wood", carried("chest") == 2 && carried("barrel") == 1);
            check("the hut and the post stay", blocks("oak_log", -14, 1, -14, 14, 14, 14) == hut);
            long acacia = blocks("acacia_log", -14, 1, -14, 14, 14, 14), birch = blocks("birch_log", -14, 1, -14, 14, 14, 14),
                    spruce = blocks("spruce_log", -14, 1, -14, 14, 14, 14);
            check("no piece is cut in half: " + acacia + " " + birch + " " + spruce,
                    (acacia == 0 || acacia == 3) && (birch == 0 || birch == 4) && (spruce == 0 || spruce == 2));
        });
        scenario("mine a tall tree with no dirt around", () -> {
            grove(new int[][] {{5, 0, 11}});
            command("goto set range unlimited");
            // It used to look for dirt all over the world and never came back.
            go("mine a tall tree with no dirt around", "mine oak_log 3", 3000);
            check("most of the tree, " + logsLeft().size() + " left", logsLeft().size() < 5);
        });
        scenario("mine a tall tree with dirt further away", () -> {
            fill(14, -1, -2, 30, 0, 2, "stone");
            fill(24, 0, -2, 30, 0, 2, "dirt");
            grove(new int[][] {{-5, 0, 11}});
            command("goto set range unlimited");
            go("mine a tall tree with dirt further away", "mine oak_log 3", 3000);
            check("the whole tree, " + logsLeft().size() + " left", logsLeft().isEmpty());
            fill(14, -1, -2, 30, 0, 2, "air");
        });
        scenario("loose wood can be left alone", () -> {
            meadow();
            fill(5, 1, 0, 5, 3, 0, "oak_log");
            tree("birch", 11, 1, 0);
            server("give @p minecraft:crafting_table");
            command("goto set range 40");
            command("goto set loosewood false");
            go("loose wood can be left alone", "craft oak_planks 4 birch_planks 4", 600);
            check("the post stays", blocks("oak_log", 5, 1, 0, 5, 3, 0) == 3);
            command("goto set loosewood true");
            go("loose wood is taken again", "craft oak_planks 4", 3000);
            check("the post is gone", blocks("oak_log", 5, 1, 0, 5, 3, 0) == 0);
            command("goto set range unlimited");
        });
        scenario("a house next to a tree stays", () -> {
            meadow();
            server("place feature minecraft:acacia 5 101 5");
            context.waitTicks(10);
            long wood = blocks("acacia_log", -14, 1, -14, 14, 14, 14);
            // The corner of it touches the trunk.
            fill(0, 1, 0, 4, 3, 4, "acacia_planks");
            fill(1, 1, 1, 3, 3, 3, "air");
            for (int[] corner : new int[][] {{0, 0}, {0, 4}, {4, 0}, {4, 4}}) {
                fill(corner[0], 1, corner[1], corner[0], 3, corner[1], "acacia_log");
            }
            server("give @p minecraft:iron_axe");
            server("give @p minecraft:crafting_table");
            command("goto set range 40");
            go("wood from a tree next to a house", "craft barrel", 6000);
            command("goto set range unlimited");
            check("the corners of the house stay, tree of " + wood, blocks("acacia_log", 0, 1, 0, 4, 3, 0) == 6 && blocks("acacia_log", 0, 1, 4, 4, 3, 4) == 6);
        });
        scenario("mine a whole tree with a full inventory", () -> {
            meadow();
            server("place feature minecraft:acacia 5 101 5");
            context.waitTicks(10);
            for (int slot = 0; slot < 27; slot++) {
                server("item replace entity @p inventory." + slot + " with minecraft:wooden_hoe");
            }
            for (int slot = 2; slot < 9; slot++) {
                server("item replace entity @p hotbar." + slot + " with minecraft:wooden_hoe");
            }
            server("item replace entity @p hotbar.0 with minecraft:iron_axe");
            server("item replace entity @p hotbar.1 with minecraft:acacia_log 62");
            // There is no room for anything to climb on.
            server("item replace entity @p hotbar.2 with minecraft:dirt 64");
            command("goto set range 40");
            go("mine a whole tree with a full inventory", "mine acacia_log 100", 4000);
            command("goto set range unlimited");
            check("nothing of the tree stays " + logsLeft(), logsLeft().size() <= 1);
            check("as many logs as fit", carried("acacia_log") == 64);
        });

        scenario("mine in batches", () -> {
            meadow();
            // One lies on its own close by, the others are together a little further away.
            fill(-3, 1, 4, -3, 1, 4, "iron_ore");
            int[][] vein = {{6, 1, 0}, {6, 1, 1}, {7, 1, 1}, {7, 2, 1}, {8, 1, 3}, {9, 1, 3}, {9, 2, 3}, {10, 1, 5}, {10, 1, 6}};
            for (int[] p : vein) {
                fill(p[0], p[1], p[2], p[0], p[1], p[2], "iron_ore");
            }
            server("give @p minecraft:iron_pickaxe");
            command("goto set batch 4");
            queues("mine in batches", "mine iron_ore 9", "iron_ore", 2000);
            check("four at a time, but " + batches, batches.equals(List.of(4, 4, 1)));
            check("the single one stands", blocks("iron_ore", -3, 1, 4, -3, 1, 4) == 1);
            command("goto set batch 16");
        });
        scenario("mine only what is lined up", () -> {
            meadow();
            fill(3, 1, -3, 7, 2, 3, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            command("goto set batch 10");
            queues("mine only what is lined up", "mine iron_ore 25", "iron_ore", 3000);
            check("ten at a time, but " + batches, batches.size() == 3
                    && batches.get(0) == 10 && batches.get(1) == 10 && batches.get(2) <= 6);
            command("goto set batch 16");
        });
        scenario("a tree is one batch", () -> {
            meadow();
            grove(new int[][] {{5, 0, 5}, {10, 6, 5}});
            command("goto set batch 2");
            queues("a tree is one batch", "mine oak_log 10", "oak_log", 3000);
            check("one tree at a time, but " + batches, batches.equals(List.of(5, 5)));
            command("goto set batch 16");
        });
        scenario("pictures of a batch", () -> {
            meadow();
            for (int[] p : new int[][] {{9, 1, 0}, {9, 1, 1}, {10, 1, 1}, {10, 2, 1}, {10, 1, 3}, {8, 1, 4}}) {
                fill(p[0], p[1], p[2], p[0], p[1], p[2], "iron_ore");
            }
            server("give @p minecraft:iron_pickaxe");
            server("tp @p -3.5 101 -1.5 -70 12");
            server("effect give @p minecraft:slowness 60 4 true");
            command("mine iron_ore 6");
            context.waitTicks(10);
            check("the batch is there on the way", context.computeOnClient(c -> PathwalkerClient.walker.queue().size()) == 6);
            photo("batch-on-the-way");
            server("effect clear @p");
            context.waitFor(c -> !PathwalkerClient.walker.active(), 1200);
            check("nothing is lined up any more", context.computeOnClient(c -> PathwalkerClient.walker.queue().isEmpty()));
        });
        scenario("mine without a pause", () -> {
            int[] took = new int[2];
            for (int i = 0; i < 2; i++) {
                // All of it is in reach from the start.
                fill(2, 1, -1, 2, 2, 1, "stone");
                server("clear @p");
                server("give @p minecraft:iron_pickaxe");
                server("tp @p 0.5 101 0.5");
                command("goto set breakpause " + (i == 0));
                go("mine without a pause", "mine stone 6", 600);
                took[i] = lastTicks;
                check("six stones", carried("cobblestone") == 6);
            }
            command("goto set breakpause false");
            check("quicker without the pause, " + took[1] + " instead of " + took[0], took[1] <= took[0] - 12);
        });
        scenario("mine plenty of stone in a hill", () -> {
            meadow();
            fill(3, 1, -12, 14, 8, 12, "stone");
            plenty("a hill", "minecraft:iron_pickaxe", "stone", "cobblestone");
        });
        scenario("mine plenty of stone below the ground", () -> {
            fill(-14, -12, -14, 14, -3, 14, "stone");
            meadow();
            plenty("the ground", "minecraft:iron_pickaxe", "stone", "cobblestone");
        });
        scenario("mine plenty of cobblestone where there is none", () -> {
            meadow();
            fill(3, 1, -12, 14, 8, 12, "stone");
            plenty("a hill of stone", "minecraft:iron_pickaxe", "cobblestone", "cobblestone");
        });
        scenario("mine plenty of dirt", () -> {
            fill(-14, -5, -14, 14, -3, 14, "stone");
            meadow();
            plenty("a meadow", "minecraft:iron_shovel", "dirt", "dirt");
        });
        scenario("mine plenty of deepslate in a tunnel", () -> {
            fill(-14, -4, -14, 14, 10, 14, "deepslate");
            fill(-14, 1, -1, 4, 3, 1, "air");
            plenty("a tunnel", "minecraft:diamond_pickaxe", "deepslate", "cobbled_deepslate");
        });
        scenario("mine only for what was asked", () -> {
            fill(5, 1, -2, 5, 1, 2, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            for (int z = -4; z <= 4; z += 4) {
                server("summon minecraft:item 7.5 101 " + z + ".5 {Item:{id:\"minecraft:rotten_flesh\",count:1}}");
            }
            go("mine only for what was asked", "mine diamond_ore 5", 600);
            check("five diamonds", carried("diamond") == 5);
            check("two of the others stay, but " + carried("rotten_flesh") + " were picked up", carried("rotten_flesh") <= 1);
        });
        scenario("expose", () -> {
            fill(-3, 1, -14, -3, 5, 14, "stone");
            fill(-7, 1, 0, -7, 1, 0, "chest");
            fill(-6, 1, 5, -6, 1, 5, "chest");
            fill(-8, 2, -5, -8, 2, -4, "diamond_ore");
            fill(-8, 3, -4, -8, 3, -4, "deepslate_diamond_ore");
            command("expose chest");
            command("expose diamond_ore");
            context.waitTicks(200);
            check("both chests", exposed("chest").equals(Set.of(new BlockPos(-7, Y + 1, 0), new BlockPos(-6, Y + 1, 5))));
            check("ore of both kinds", exposed("diamond_ore").size() == 3);
            check("two colors", new HashSet<>(PathwalkerClient.exposer.kinds().values()).size() == 2);
            server("tp @p 4.5 101 0.5 90 10");
            photo("expose-through-a-wall");
            fill(-7, 1, 0, -7, 1, 0, "air");
            fill(6, 1, 6, 6, 1, 6, "chest");
            context.waitTicks(40);
            check("the new one instead of the old one", exposed("chest").equals(Set.of(new BlockPos(6, Y + 1, 6), new BlockPos(-6, Y + 1, 5))));
            go("walk while it is on", "goto pos 0 101 5", 200);
            command("expose off chest");
            check("only the ore is left", PathwalkerClient.exposer.kinds().keySet().equals(Set.of("minecraft:diamond_ore")));
            command("expose off");
            check("nothing is left", PathwalkerClient.exposer.kinds().isEmpty());
        });
        scenario("expose what is everywhere", () -> {
            command("expose bedrock");
            command("expose emerald_block");
            context.waitTicks(200);
            List<BlockPos> shown = context.computeOnClient(c -> PathwalkerClient.exposer.shown("minecraft:bedrock"));
            check("no more than the most, but " + shown.size(), shown.size() == Exposer.MOST);
            check("the nearest ones", shown.stream().allMatch(p -> p.closerThan(new BlockPos(0, Y, 0), 40)));
            check("none of what isn't there", exposed("emerald_block").isEmpty());
            command("expose off");
        });
        scenario("mine what is quick to get to", () -> {
            // The nearest one is behind a wall that goes on for a long way.
            fill(5, 0, -14, 5, 12, 12, "bedrock");
            fill(7, 1, 0, 7, 1, 0, "iron_ore");
            fill(-9, 1, 0, -9, 1, 0, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            go("mine what is quick to get to", "mine iron_ore 1", 600);
            check("the one behind the wall stands", blocks("iron_ore", 7, 1, 0, 7, 1, 0) == 1);
            server("clear @p minecraft:raw_iron");
            go("mine behind a wall", "mine iron_ore 1", 900);
            check("then that one too", carried("raw_iron") == 1);
        });
        scenario("mine a vein before the next one", () -> {
            fill(5, 1, 0, 7, 3, 3, "stone");
            fill(5, 1, 1, 5, 3, 1, "iron_ore");
            fill(6, 3, 2, 7, 3, 3, "iron_ore");
            fill(-4, 1, 0, -4, 1, 0, "iron_ore");
            fill(-6, 1, 3, -6, 1, 3, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p 2.5 101 1.5");
            go("mine one vein", "mine iron_ore 7", 1500);
            check("the single ones stand", blocks("iron_ore", -6, 1, 0, -4, 1, 3) == 2);
        });

        scenario("mine stops at the amount", () -> {
            fill(3, 1, -3, 6, 1, 3, "stone");
            server("give @p minecraft:iron_pickaxe");
            go("mine 5 of 28", "mine stone 5", 600);
            check("five picked up", carried("cobblestone") == 5);
            check("the rest stand", blocks("stone", 3, 1, -3, 6, 1, 3) == 23);
        });

        scenario("mine what there is", () -> {
            command("goto set range 40");
            fill(4, 1, 0, 4, 1, 0, "emerald_ore");
            server("give @p minecraft:iron_pickaxe");
            command("wp add home -6 101 -6");
            go("mine more than there is", "mine emerald_ore 3 return home", 600);
            check("one emerald", carried("emerald") == 1);
            at("back home early", -6, Y + 1, -6);
            command("goto set range unlimited");
        });

        scenario("mine needs a tool", () -> {
            fill(4, 1, 0, 4, 1, 0, "diamond_ore");
            server("give @p minecraft:stone_pickaxe");
            go("mine without iron", "mine diamond_ore 1", 100);
            block("ore stands without iron", 4, 1, 0, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            command("goto protect add diamond_ore");
            go("mine protected", "mine diamond_ore 1", 100);
            block("protected ore stands", 4, 1, 0, "diamond_ore");
            command("goto protect clear");
        });

        scenario("mine leaves ore by lava", () -> {
            command("goto set range 40");
            fill(5, 0, 0, 5, 0, 0, "lava");
            fill(5, 1, 0, 5, 1, 0, "diamond_ore");
            fill(-5, 0, 0, -5, 0, 0, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            go("mine by lava", "mine diamond_ore 2", 600);
            block("ore above lava stands", 5, 1, 0, "diamond_ore");
            check("the safe one is picked up", carried("diamond") == 1);
            command("goto set range unlimited");
        });

        scenario("mine sand", () -> {
            fill(4, 1, 0, 4, 8, 0, "sand");
            server("give @p minecraft:iron_shovel");
            go("mine sand", "mine sand 8", 900);
            check("eight sand, got " + carried("sand"), carried("sand") == 8);
        });

        scenario("mine with a full inventory", () -> {
            fill(4, 1, -2, 4, 1, 2, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:dirt 2240");
            go("mine when full", "mine diamond_ore 5", 400);
            check("stopped when full", blocks("diamond_ore", 4, 1, -2, 4, 1, 2) > 0 && carried("diamond") == 0);
        });

        scenario("craft at a table", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            server("give @p minecraft:stick 21");
            go("craft at a table", "craft ladder 7", 600);
            check("nine ladders from three batches, got " + carried("ladder"), carried("ladder") == 9);
            check("all sticks used", carried("stick") == 0);
            check("screen is closed", context.computeOnClient(c -> c.gui.screen() == null));
            check("no second table", blocks("crafting_table", -14, 1, -14, 14, 5, 14) == 1);
        });

        scenario("craft a set", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            server("give @p minecraft:iron_ingot 26");
            go("craft a set", "craft iron_armor", 600);
            for (String part : List.of("iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots")) {
                check("has " + part, carried(part) == 1);
            }
            check("two ingots left", carried("iron_ingot") == 2);
        });

        scenario("craft several things", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            server("give @p minecraft:stick 16");
            server("give @p minecraft:oak_planks 6");
            go("craft several things", "craft ladder 4 oak_button 2 crafting_table", 600);
            check("six ladders, got " + carried("ladder"), carried("ladder") == 6);
            check("two buttons, got " + carried("oak_button"), carried("oak_button") == 2);
            check("a table, got " + carried("crafting_table"), carried("crafting_table") == 1);
            check("nothing left", carried("oak_planks") == 0 && carried("stick") == 2);
        });

        scenario("craft several things one of which is carried", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            server("give @p minecraft:stick 14");
            server("give @p minecraft:ladder 3");
            server("give @p minecraft:oak_planks 1");
            go("craft more of what is carried", "craft ladder 3 oak_button", 600);
            check("six ladders now, got " + carried("ladder"), carried("ladder") == 6);
            check("one button", carried("oak_button") == 1);
        });

        scenario("craft says what is wrong", () -> {
            server("give @p minecraft:stick 14");
            for (String wrong : List.of("craft ladder 3 4", "craft ladder nonsense", "craft ladder 0", "craft ladder 3 bedrock", "craft ladder 5000")) {
                go(wrong, wrong, 20);
                check(wrong + " starts nothing", lastTicks == 0 && carried("stick") == 14);
            }
        });

        scenario("craft without a table", () -> {
            server("give @p minecraft:oak_log 2");
            server("give @p minecraft:cobblestone 3");
            go("craft and make a table", "craft stone_pickaxe", 600);
            check("a stone pickaxe", carried("stone_pickaxe") == 1);
            check("placed one table", blocks("crafting_table", -14, 1, -14, 14, 5, 14) == 1);
            check("nothing lost, " + carried("oak_planks") + " planks and " + carried("stick") + " sticks left",
                    carried("oak_planks") == 2 && carried("stick") == 2);
        });

        scenario("craft in the inventory", () -> {
            server("give @p minecraft:birch_planks 4");
            go("craft in the inventory", "craft stick 8", 200);
            check("eight sticks", carried("stick") == 8 && carried("birch_planks") == 0);
            check("no table needed", blocks("crafting_table", -14, 1, -14, 14, 5, 14) == 0);
        });

        procedures();
        pausing();
        onBaritone();
        remembering();
        stress();
        stress2();
        stress3();
        stress4();
        shulkers();
        transferring();

        scenario("craft from chests at a waypoint", () -> {
            depot("craft-stock");
            store(6, 1, 5, 4, "iron_ingot", 10);
            store(9, 1, 0, 2, "stick", 5);
            store(6, 1, -5, 0, "oak_planks", 8);
            server("tp @p -11.5 101 -11.5");
            go("craft from chests", "craft iron_pickaxe depot", 1500);
            check("an iron pickaxe from chests", carried("iron_pickaxe") == 1);
            check("a table from what is in the chests", blocks("crafting_table", -14, 1, -14, 14, 5, 14) == 1);
            check("the rest is back " + storedInDepot(), storedInDepot().equals(Map.of("iron_ingot", 7, "stick", 3, "oak_planks", 4)));
            check("nothing else is carried", filled() == 1);
            inStep("craft from chests");
            check("no screen is left open after crafting", context.computeOnClient(c -> c.gui.screen() == null));
            command("wp remove depot");
        });

        scenario("craft from chests with what is missing from elsewhere", () -> {
            depot("craft-part");
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            store(6, 1, 5, 0, "stick", 2);
            store(6, 1, -5, 7, "wooden_pickaxe", 1);
            fill(-10, 1, -8, -8, 1, -8, "stone");
            go("craft with a tool from a chest", "craft stone_pickaxe depot", 1500);
            check("a stone pickaxe", carried("stone_pickaxe") == 1);
            check("stone was dug", blocks("stone", -10, 1, -8, -8, 1, -8) == 0);
            command("wp remove depot");
        });

        scenario("one trip for what several things take", () -> {
            depot("one-trip");
            fill(2, 1, -2, 2, 1, -2, "crafting_table");
            store(6, 1, 5, 4, "stick", 7);
            fill(-12, 1, -12, -8, 1, -11, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            oneTrip("one trip from chests", "craft diamond_helmet diamond_sword diamond_shovel 2 depot", 3000, 9);
            check("all of it from chests, " + carried("diamond_helmet") + carried("diamond_sword") + carried("diamond_shovel"),
                    carried("diamond_helmet") == 1 && carried("diamond_sword") == 1 && carried("diamond_shovel") == 2);
            check("the sticks that are left are back " + storedInDepot(), storedInDepot().equals(Map.of("stick", 2)));
            command("wp remove depot");
        });

        scenario("one trip with a shulker box", () -> {
            server("give @p minecraft:crafting_table");
            fill(-12, 1, -12, -8, 1, -11, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:" + box("stick 7", "apple 3"));
            context.waitTicks(5);
            oneTrip("one trip with a shulker box", "craft diamond_helmet diamond_sword diamond_shovel 2", 3000, 9);
            check("all of it with a box, " + carried("diamond_helmet") + carried("diamond_sword") + carried("diamond_shovel"),
                    carried("diamond_helmet") == 1 && carried("diamond_sword") == 1 && carried("diamond_shovel") == 2);
            boxesAreBack("one trip", 1);
        });

        scenario("one trip even with a pickaxe first", () -> {
            server("give @p minecraft:crafting_table");
            fill(-13, 1, -12, -8, 1, -8, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:stick 2");
            oneTrip("one trip with a pickaxe first", "craft diamond_pickaxe diamond_armor", 3000, 27);
            check("a pickaxe and armor", List.of("diamond_pickaxe", "diamond_helmet", "diamond_chestplate", "diamond_leggings", "diamond_boots")
                    .stream().allMatch(piece -> carried(piece) == 1));
        });

        scenario("one trip for two kinds of ore", () -> {
            server("give @p minecraft:crafting_table");
            fill(2, 1, 2, 2, 1, 2, "furnace");
            fill(-12, 1, -12, -8, 1, -12, "iron_ore");
            fill(-12, 1, 12, -8, 1, 12, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:coal 2");
            server("give @p minecraft:stick 1");
            boolean[] early = new boolean[1];
            watch = () -> early[0] |= carried("iron_ingot") + carried("iron_sword") > 0 && blocks("diamond_ore", -14, 1, -14, 14, 1, 14) > 0;
            go("one trip for two kinds of ore", "craft iron_sword diamond_helmet", 4000);
            watch = null;
            check("a sword and a helmet", carried("iron_sword") == 1 && carried("diamond_helmet") == 1);
            check("nothing was smelted before the diamonds were there", !early[0]);
        });

        scenario("makes room by crafting", () -> {
            fill(-12, 1, 12, -8, 1, 12, "diamond_ore");
            server("item replace entity @p hotbar.0 with minecraft:iron_pickaxe");
            server("item replace entity @p hotbar.1 with minecraft:stick 2");
            server("item replace entity @p hotbar.2 with minecraft:crafting_table");
            server("item replace entity @p hotbar.3 with minecraft:cobblestone 3");
            for (int i = 4; i < 36; i++) {
                server("item replace entity @p " + (i < 9 ? "hotbar." + i : "inventory." + (i - 9)) + " with minecraft:apple 64");
            }
            context.waitTicks(5);
            go("makes room by crafting", "craft stone_pickaxe diamond_helmet", 3000);
            check("both in spite of a full inventory, " + carried("cobblestone") + " cobblestone, " + carried("diamond") + " diamonds",
                    carried("stone_pickaxe") == 1 && carried("diamond_helmet") == 1);
            check("nothing thrown away", carried("apple") == 32 * 64);
        });

        scenario("goes on with the pickaxe that was asked for", () -> {
            server("give @p minecraft:crafting_table");
            fill(-13, 1, -12, -8, 1, -11, "diamond_ore");
            // Good for five more blocks, and there is no iron for another one.
            server("give @p minecraft:iron_pickaxe[damage=240]");
            server("give @p minecraft:stick 2");
            context.waitTicks(5);
            command("goto set range 60");
            go("goes on with the pickaxe that was asked for", "craft diamond_helmet diamond_pickaxe", 3000);
            command("goto set range unlimited");
            check("a helmet and a pickaxe, " + carried("diamond") + " diamonds", carried("diamond_helmet") == 1 && carried("diamond_pickaxe") == 1);
        });

        scenario("planks in a chest go into the chest", () -> {
            depot("planks-and-chest");
            fill(2, 1, -2, 2, 1, -2, "crafting_table");
            store(6, 1, 5, 4, "oak_planks", 8);
            store(6, 1, -5, 2, "oak_log", 1);
            go("planks in a chest go into the chest", "craft oak_planks 4 chest depot", 2500);
            check("a chest and four planks", carried("chest") == 1 && carried("oak_planks") == 4);
            check("out of what was there " + storedInDepot(), storedInDepot().isEmpty());
            command("wp remove depot");
        });

        scenario("craft from chests in batches", () -> {
            depot("craft-batches");
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            for (int i = 0; i < 5; i++) {
                store(6, 1, i < 3 ? 5 : -5, i, "oak_planks", 64);
            }
            for (int i = 0; i < 33; i++) {
                server("item replace entity @p " + (i < 9 ? "hotbar." + i : "inventory." + (i - 9)) + " with minecraft:cobblestone 9");
            }
            go("craft in batches", "craft chest 40 depot", 6000);
            check("forty chests, got " + carried("chest"), carried("chest") == 40);
            check("own things are untouched", carried("cobblestone") == 33 * 9);
            check("all planks used " + storedInDepot(), storedInDepot().isEmpty() && carried("oak_planks") == 0);
            command("wp remove depot");
        });

        scenario("craft from chests that don't have it", () -> {
            depot("craft-lacking");
            store(6, 1, 5, 0, "stick", 9);
            store(9, 1, 0, 0, "bow", 1);
            go("craft what the chests lack", "craft bow depot", 1500);
            check("nothing was taken " + storedInDepot(), storedInDepot().equals(Map.of("stick", 9, "bow", 1)) && filled() == 0);
            server("tp @p -11.5 101 -11.5");
            server("give @p minecraft:oak_planks 2");
            go("craft with own things", "craft stick 4 depot", 300);
            check("stayed there", carried("stick") == 4 && context.computeOnClient(c -> c.player.getX() < -9));
            command("wp remove depot");
            command("wp add open 5 101 0");
            command("craft bow open");
            check("needs a protected area", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            command("wp remove open");
        });

        scenario("biome that is loaded", () -> {
            server("fillbiome 6 96 6 13 111 13 minecraft:desert");
            // As on a server, where nothing but the loaded area is known.
            context.runOnClient(c -> {
                var kinds = Kinds.find(c.level.registryAccess().lookupOrThrow(Registries.BIOME), Registries.BIOME, "desert").orElseThrow();
                PathwalkerClient.walker.start(c, new Destination("desert", new BiomeSearch(c, kinds, 0, null), 0));
            });
            waitForArrival(400);
            check("in the desert", inBiome("desert"));
            check("took the near edge", context.computeOnClient(c -> c.player.getX() < 12 && c.player.getZ() < 12));
            server("tp @p 0.5 101 0.5");
            go("biome by command", "goto biome desert", 400);
            check("in the desert again", inBiome("desert"));
            context.runOnClient(c -> {
                var kinds = Kinds.find(c.level.registryAccess().lookupOrThrow(Registries.BIOME), Registries.BIOME, "jungle").orElseThrow();
                PathwalkerClient.walker.start(c, new Destination("jungle", new BiomeSearch(c, kinds, 0, null), 0));
            });
            waitForArrival(100);
            check("gives up on a server", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            server("fillbiome 6 96 6 13 111 13 minecraft:plains");
        });

        scenario("which biome has what", () -> {
            Set<String> biomes = context.computeOnClient(c -> c.level.registryAccess().lookupOrThrow(Registries.BIOME).listElementIds()
                    .map(k -> k.identifier().getPath()).collect(java.util.stream.Collectors.toSet()));
            Set<String> wrong = new HashSet<>();
            Habitats.all().values().forEach(h -> {
                wrong.addAll(h.rich());
                wrong.addAll(h.sparse());
            });
            wrong.removeAll(biomes);
            check("all those biomes exist " + wrong + ", " + Habitats.all().size() + " blocks", wrong.isEmpty() && Habitats.all().size() > 100);
            List<String> homeless = context.computeOnClient(c -> Sources.natural().filter(b -> b.defaultBlockState().is(BlockTags.LOGS) && Habitats.of(b) == null)
                    .map(b -> BuiltInRegistries.BLOCK.getKey(b).getPath()).toList());
            check("a biome for every tree " + homeless, homeless.isEmpty());
            check("dark oak", Habitats.of(BlockMatcher.matcher("dark_oak_log")).rich().equals(Set.of("dark_forest")));
            check("any log", Habitats.of(BlockMatcher.matcher("#minecraft:logs")).rich().containsAll(Set.of("dark_forest", "taiga", "savanna")));
            check("stone is anywhere", Habitats.of(BlockMatcher.matcher("stone")) == null);
            check("so is one of these", Habitats.of(BlockMatcher.matcher("#minecraft:sand")) == null);
        });

        scenario("names of structures and biomes", () -> {
            check("village is a family", found(Registries.STRUCTURE, "village") > 3);
            check("one village", found(Registries.STRUCTURE, "minecraft:village_plains") == 1);
            check("all mineshafts", found(Registries.STRUCTURE, "mineshaft") == 2);
            check("one stronghold", found(Registries.STRUCTURE, "stronghold") == 1);
            check("a forest is one biome", found(Registries.BIOME, "forest") == 1);
            check("a tag of biomes", found(Registries.BIOME, "#is_forest") > 3 && found(Registries.BIOME, "is_forest") > 3);
            check("no such structure", found(Registries.STRUCTURE, "nonsense") == 0);
            check("no such biome", found(Registries.BIOME, "#nonsense") == 0);
            check("suggests villages", suggestions("goto structure vill").contains("minecraft:village"));
            check("suggests biomes", suggestions("goto biome des").contains("minecraft:desert"));
            command("goto structure fortress");
            waitForArrival(400);
            check("a fortress is elsewhere", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
        });

        scenario("craft lists what it can't get", () -> {
            server("give @p minecraft:stick");
            server("give @p minecraft:string[custom_name=\"Keepsake\"] 3");
            context.waitTicks(5);
            String problem = craftProblem("bow");
            check(problem, problem.endsWith("you need something I can't get: 3 String."));
            String none = craftProblem("bedrock");
            check(none, none.startsWith("There is no crafting recipe"));
            go("craft with things missing", "craft bow", 100);
            check("nothing was used", carried("string") == 3 && carried("stick") == 1);
            server("gamemode creative @p");
            context.waitTicks(5);
            String creative = craftProblem("diamond_pickaxe");
            check(creative, creative.endsWith("you are missing: 3 Diamond, 1 Stick."));
        });

        scenario("craft an iron pickaxe from nothing", this::ironFromNothing);

        scenario("craft with a pickaxe that wears out on the way", () -> {
            fill(5, 1, -4, 16, 6, 4, "stone");
            fill(12, 1, 0, 12, 1, 0, "iron_ore");
            fill(2, 1, 3, 2, 1, 3, "furnace");
            // Three blocks from being kept for good, which is not enough to get to the ore.
            server("give @p minecraft:stone_pickaxe[damage=123]");
            server("give @p minecraft:cobblestone 3");
            server("give @p minecraft:stick 2");
            server("give @p minecraft:oak_planks 4");
            server("give @p minecraft:coal 1");
            context.waitTicks(10);
            command("goto set placing false");
            go("craft with a pickaxe that wears out on the way", "craft iron_ingot 1", 2000);
            command("goto set placing true");
            check("one ingot in spite of the worn pickaxe", carried("iron_ingot") == 1);
        });

        scenario("craft at a furnace that is in use", () -> {
            fill(4, 1, 0, 4, 1, 0, "furnace");
            server("item replace block 4 101 0 container.2 with minecraft:glass 5");
            fill(8, 1, 3, 8, 1, 3, "furnace");
            server("give @p minecraft:raw_iron 3");
            server("give @p minecraft:raw_gold 1");
            server("give @p minecraft:coal 1");
            go("smelt at the free furnace", "craft iron_ingot 3", 1200);
            check("three ingots", carried("iron_ingot") == 3 && carried("raw_iron") == 0 && carried("coal") == 0);
            check("the glass is still there", world.getServer().computeOnServer(sv -> sv.overworld()
                    .getBlockEntity(new BlockPos(4, 101, 0)) instanceof net.minecraft.world.Container c
                    && c.getItem(2).getCount() == 5));
        });

        scenario("craft with leather and wool", () -> {
            meadow();
            pen();
            fill(2, 1, 0, 2, 1, 0, "crafting_table");
            server("give @p minecraft:stone_sword");
            server("give @p minecraft:oak_planks 3");
            for (int i = 0; i < 4; i++) {
                server("summon minecraft:sheep " + (4 + i) + " 101 6 {Color:0b}");
            }
            server("summon minecraft:sheep 6 101 -6 {Color:15b}");
            go("craft a bed", "craft white_bed", 2500);
            check("a bed", carried("white_bed") == 1);
            check("the black sheep lives", mobs("sheep") >= 1 && carried("black_wool") == 0);
        });

        scenario("eats when hungry", () -> {
            server("give @p minecraft:rotten_flesh 5");
            server("give @p minecraft:golden_apple 2");
            server("give @p minecraft:chicken 3");
            server("item replace entity @p inventory.13 with minecraft:cooked_beef 3");
            hunger(8);
            go("eats when hungry", "goto pos 10 101 4", 600);
            at("eats when hungry", 10, Y + 1, 4);
            check("ate one steak", carried("cooked_beef") == 2 && carried("rotten_flesh") == 5
                    && carried("golden_apple") == 2 && carried("chicken") == 3);
            hunger(8);
            command("goto set eating false");
            go("doesn't eat when that is off", "goto pos -8 101 4", 600);
            check("still two steaks", carried("cooked_beef") == 2);
            command("goto set eating true");
            server("clear @p minecraft:cooked_beef");
            hunger(8);
            go("walks on hungry", "goto pos 10 101 4", 600);
            check("no bad food", carried("rotten_flesh") == 5 && carried("chicken") == 3);
        });

        scenario("eats to heal", () -> {
            // In peaceful, health and hunger come back by themselves.
            server("difficulty easy");
            server("give @p minecraft:bread 10");
            hunger(16);
            server("damage @p 13");
            context.waitTicks(15);
            run("eats to heal", "goto pos 10 101 4", 1500);
            at("eats to heal", 10, Y + 1, 4);
            check("ate bread, " + carried("bread") + " left", carried("bread") < 10);
        });

        scenario("eats when a little hurt", () -> {
            server("difficulty easy");
            server("give @p minecraft:bread 10");
            server("item replace entity @p inventory.13 with minecraft:cooked_beef 3");
            hunger(16);
            go("not hungry enough", "goto pos 10 101 4", 600);
            check("kept the food, " + carried("bread") + " bread, " + carried("cooked_beef") + " steaks",
                    carried("bread") == 10 && carried("cooked_beef") == 3);
            hunger(16);
            server("damage @p 4");
            context.waitTicks(15);
            run("eats when a little hurt", "goto pos -12 101 4", 1500);
            check("ate the best food, " + carried("bread") + " bread, " + carried("cooked_beef") + " steaks",
                    carried("bread") == 10 && carried("cooked_beef") == 2);
            context.waitTicks(60);
            float health = context.computeOnClient(c -> c.player.getHealth());
            check("healed, " + health + " health", health >= 19);
        });

        scenario("eats when all of it fits", () -> {
            server("difficulty easy");
            server("give @p minecraft:bread 10");
            server("item replace entity @p inventory.13 with minecraft:cooked_beef 3");
            hunger(13);
            go("a steak would be wasted", "goto pos 10 101 4", 600);
            check("no steak yet", carried("bread") == 10 && carried("cooked_beef") == 3);
            hunger(12);
            go("a steak fits", "goto pos -12 101 4", 600);
            check("ate a steak, " + carried("bread") + " bread, " + carried("cooked_beef") + " steaks",
                    carried("bread") == 10 && carried("cooked_beef") == 2);
        });

        scenario("doesn't eat in a fire", () -> {
            server("difficulty easy");
            server("give @p minecraft:bread 10");
            hunger(16);
            command("goto pos 12 101 12");
            context.waitTicks(10);
            server("damage @p 2 minecraft:on_fire");
            context.waitTicks(5);
            check("goes on right after a hit", context.computeOnClient(c -> !c.player.isUsingItem()));
            context.waitFor(c -> !PathwalkerClient.walker.active(), 1500);
            at("eats once it is over", 12, Y + 1, 12);
            check("ate later, " + carried("bread") + " bread", carried("bread") < 10);
        });

        scenario("eats after a hard hit", () -> {
            server("difficulty easy");
            server("give @p minecraft:bread 10");
            hunger(16);
            command("goto pos 12 101 12");
            context.waitTicks(10);
            server("damage @p 15");
            context.waitFor(c -> !PathwalkerClient.walker.active(), 2500);
            at("goes on after a hard hit", 12, Y + 1, 12);
            float health = context.computeOnClient(c -> c.player.getHealth());
            check("got well first, " + health + " health and " + carried("bread") + " bread", health > 10 && carried("bread") < 10);
            server("clear @p");
            hunger(16);
            command("goto pos -12 101 -12");
            context.waitTicks(10);
            server("damage @p 10");
            context.waitTicks(10);
            check("stops when there is no food", context.computeOnClient(c -> !PathwalkerClient.walker.active()
                    && c.player.getX() > -10));
        });

        scenario("craft gives up on what isn't there", () -> {
            command("goto set range 40");
            fill(5, 1, 0, 5, 1, 0, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:stick 2");
            server("give @p minecraft:crafting_table");
            go("craft with too few diamonds", "craft diamond_pickaxe", 1500);
            check("got the one there is", carried("diamond") == 1 && carried("diamond_pickaxe") == 0);
            command("goto set range unlimited");
        });

        scenario("mine counts what is carried", () -> {
            fill(3, 1, -3, 6, 1, 3, "diamond_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:diamond 6");
            go("mine up to 16", "mine diamond_ore 16", 1500);
            check("sixteen diamonds", carried("diamond") == 16);
            check("ten ores are gone", blocks("diamond_ore", 3, 1, -3, 6, 1, 3) == 18);
            go("mine nothing more", "mine diamond_ore 16", 100);
            check("none mined", lastTicks == 0 && blocks("diamond_ore", 3, 1, -3, 6, 1, 3) == 18);
            command("goto set countitems false");
            go("mine two more", "mine diamond_ore 2", 600);
            check("two more", carried("diamond") == 18 && blocks("diamond_ore", 3, 1, -3, 6, 1, 3) == 16);
            command("goto set countitems true");
        });

        scenario("mine with fortune and silk touch", () -> {
            fill(3, 1, -3, 6, 1, 3, "redstone_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:diamond_pickaxe[enchantments={silk_touch:1}]");
            go("mine redstone", "mine redstone_ore 12", 900);
            check("redstone, got " + carried("redstone"), carried("redstone") >= 12 && carried("redstone") <= 20
                    && carried("redstone_ore") == 0);
            server("clear @p minecraft:iron_pickaxe");
            context.waitTicks(5);
            go("mine with silk touch only", "mine redstone_ore 2", 900);
            check("two blocks", carried("redstone_ore") == 2);
        });

        scenario("knows what blocks drop", () -> {
            context.runOnClient(c -> {
                String[][] known = {{"diamond_ore", "diamond"}, {"deepslate_iron_ore", "raw_iron"}, {"stone", "cobblestone"},
                        {"gravel", "gravel"}, {"wheat", "wheat"}, {"grass_block", "dirt"}, {"oak_log", "oak_log"},
                        {"clay", "clay_ball"}, {"glowstone", "glowstone_dust"}, {"snow", "snowball"},
                        {"amethyst_cluster", "amethyst_shard"}, {"nether_gold_ore", "gold_nugget"}, {"oak_leaves", null},
                        {"glass", null}, {"sand", "sand"}};
                for (String[] pair : known) {
                    var item = Drops.of(BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(pair[0])));
                    check(pair[0] + " drops " + item, item == null ? pair[1] == null
                            : BuiltInRegistries.ITEM.getKey(item).getPath().equals(pair[1]));
                }
            });
        });

        scenario("craft gets wood from a tree", () -> {
            fill(3, 1, 3, 3, 3, 6, "oak_log");
            fill(9, 0, -9, 9, 0, -9, "dirt");
            server("place feature minecraft:oak 9 " + (Y + 1) + " -9");
            server("give @p minecraft:cobblestone 8");
            go("craft gets wood", "craft furnace", 1500);
            check("a furnace", carried("furnace") == 1);
            check("placed a table", blocks("crafting_table", -14, 1, -14, 14, 5, 14) == 1);
            check("the log wall stands", blocks("oak_log", 3, 1, 3, 3, 3, 6) == 12);
        });

        scenario("craft in a treetop", () -> {
            fill(-2, 3, -2, 2, 6, 2, "oak_leaves[persistent=true]");
            fill(0, 1, 0, 0, 3, 0, "oak_log");
            fill(0, 4, 0, 0, 5, 0, "air");
            server("tp @p 0.5 104 0.5");
            context.waitTicks(15);
            server("give @p minecraft:cobblestone 8");
            server("give @p minecraft:oak_planks 4");
            go("craft in a treetop", "craft furnace", 800);
            check("a furnace from the treetop", carried("furnace") == 1);
        });

        scenario("mines obsidian in a stream", () -> {
            stream();
            fill(-2, 0, -1, 2, 0, 1, "obsidian");
            server("give @p minecraft:diamond_pickaxe");
            go("mines obsidian in a stream", "mine obsidian 5", 4000);
            check("five obsidian from the stream", carried("obsidian") >= 5);
        });

        scenario("mines the bank of a stream", () -> {
            stream();
            fill(-5, 1, 2, -3, 1, 2, "obsidian");
            server("give @p minecraft:diamond_pickaxe");
            go("mines the bank of a stream", "mine obsidian 3", 2000);
            check("three obsidian from the bank", carried("obsidian") >= 3);
        });

        scenario("mines in a deep stream", () -> {
            stream();
            fill(-8, -1, -1, 8, 0, 1, "air");
            fill(-8, -1, -1, -8, 1, 1, "water");
            context.waitTicks(80);
            fill(-5, 0, 2, -4, 0, 2, "obsidian");
            fill(-5, -2, 0, -5, -2, 0, "obsidian");
            server("give @p minecraft:diamond_pickaxe");
            go("mines in a deep stream", "mine obsidian 3", 5000);
            check("three obsidian from the deep stream", carried("obsidian") >= 3);
        });

        scenario("mines ore high in a stream", () -> {
            stream();
            // Walls that can be dug, since the far ones are out of reach from the stream when it carries the player off.
            fill(-14, 1, 2, 14, 3, 4, "stone");
            fill(-5, 3, 2, -3, 3, 2, "obsidian");
            fill(-1, 3, -1, -1, 3, 1, "obsidian");
            server("give @p minecraft:diamond_pickaxe");
            go("mines ore high in a stream", "mine obsidian 6", 4000);
            check("six obsidian from above the stream", carried("obsidian") >= 6);
        });

        scenario("mines in a waterfall", () -> {
            // Water that comes down and spreads over the ground from there, as when lava has been put out.
            fill(-6, 0, -6, 6, 0, 6, "obsidian");
            fill(0, 6, 0, 0, 6, 0, "water");
            server("give @p minecraft:diamond_pickaxe");
            server("tp @p 3.5 101 0.5");
            context.waitTicks(80);
            go("mines in a waterfall", "mine obsidian 6", 4000);
            check("six obsidian around the waterfall", carried("obsidian") >= 6);
        });

        scenario("digs through a wall in a stream", () -> {
            stream();
            fill(1, 1, -1, 1, 3, 1, "stone");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p 5.5 101 0.5");
            go("digs through a wall in a stream", "goto pos -6 101 0", 2000);
            at("digs through a wall in a stream", -6, Y + 1, 0);
        });

        scenario("mines under water", () -> {
            server("fill -14 101 -14 14 107 14 minecraft:water");
            fill(-14, 7, 0, 0, 7, 0, "bedrock");
            fill(8, 0, 0, 10, 1, 0, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p -3.5 108 0.5");
            context.waitTicks(15);
            go("mines under water", "mine iron_ore 3", 3000);
            check("three iron from the bottom", carried("raw_iron") >= 3);
        });

        scenario("lake: digs to ore below it from the shore", () -> {
            pond();
            fill(6, -8, 0, 8, -8, 0, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            go("ore below a lake", "mine iron_ore 3", 4000);
            check("three iron from below the lake", carried("raw_iron") >= 3);
            check("stayed dry below the lake, " + wetDigging + " ticks of digging under water", wetDigging == 0);
        });

        scenario("lake: prefers dry ore", () -> {
            pond();
            fill(4, -4, 0, 6, -4, 0, "iron_ore");
            fill(-12, -1, 8, -12, -1, 10, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            go("dry ore first", "mine iron_ore 3", 3000);
            check("three iron from dry land", carried("raw_iron") >= 3);
            check("left the ore in the lake alone", blocks("iron_ore", 4, -4, 0, 6, -4, 0) == 3);
            go("then the ore in the lake", "mine iron_ore 6", 3000);
            check("six iron in the end", carried("raw_iron") >= 6);
        });

        scenario("lake: ore in its bed", () -> {
            pond();
            fill(6, -4, 0, 8, -4, 0, "iron_ore");
            fill(7, -5, 0, 7, -7, 0, "iron_ore");
            server("give @p minecraft:stone_pickaxe");
            go("ore in the bed of a lake", "mine iron_ore 6", 6000);
            check("six iron from the bed", carried("raw_iron") >= 6);
        });

        scenario("lake: goes to a cave below it", () -> {
            pond();
            fill(6, -9, -1, 8, -8, 1, "air");
            server("give @p minecraft:iron_pickaxe");
            go("cave below a lake", "goto pos 7 " + (Y - 9) + " 0", 3000);
            at("cave below a lake", 7, Y - 9, 0);
            check("the cave stayed dry", blocks("water", 6, -9, -1, 8, -8, 1) == 0);
            go("and back up", "goto pos -10 101 0", 3000);
            at("back from the cave", -10, Y + 1, 0);
        });

        scenario("lake: from the middle of it", () -> {
            pond();
            fill(6, -8, 0, 8, -8, 0, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p 7.5 100 0.5");
            go("ore below while swimming", "mine iron_ore 3", 4000);
            check("three iron from below while swimming", carried("raw_iron") >= 3);
            check("swam to the shore first, " + wetDigging + " ticks of digging under water", wetDigging == 0);
        });

        scenario("lake: to a cave from the middle of it", () -> {
            pond();
            fill(6, -9, -1, 8, -8, 1, "air");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p 7.5 100 0.5");
            go("cave below while swimming", "goto pos 7 " + (Y - 9) + " 0", 3000);
            at("cave below while swimming", 7, Y - 9, 0);
            check("the cave stayed dry from the shore", blocks("water", 6, -9, -1, 8, -8, 1) == 0 && wetDigging == 0);
        });

        scenario("lake: far down", () -> {
            fill(-14, 1, -14, 14, 13, 14, "bedrock");
            fill(-13, 1, -13, 13, 13, 13, "water");
            fill(6, 0, 0, 8, 0, 0, "iron_ore");
            server("give @p minecraft:diamond_pickaxe");
            server("tp @p -3.5 113 0.5");
            context.waitTicks(15);
            go("dive to the ground", "goto pos 5 101 3", 1500);
            at("dive to the ground", 5, Y + 1, 3);
            go("up from the ground", "goto pos -14 114 0", 1500);
            at("up from the ground", -14, Y + 14, 0);
            go("ore far down", "mine iron_ore 3", 6000);
            check("three iron from far down", carried("raw_iron") >= 3);
        });

        scenario("mines under water below a ceiling", () -> {
            fill(-14, 1, -14, 14, 8, 14, "bedrock");
            fill(-13, 1, -13, 13, 8, 13, "air");
            fill(-13, 1, -13, 13, 7, 13, "water");
            fill(3, 3, -5, 13, 3, 5, "bedrock");
            fill(8, 1, 0, 8, 1, 4, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p -3.5 108 0.5");
            context.waitTicks(15);
            run("mines below a ceiling", "mine iron_ore 5", 6000);
            check("five iron from below a ceiling", carried("raw_iron") >= 5);
            check("did not run out of air below the ceiling, lowest " + lowestAir, lowestAir > 0 && lowestHealth == 20);
        });

        scenario("travels with the inventory open", () -> {
            wall("stone");
            server("give @p minecraft:diamond_pickaxe");
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            go("travels with the inventory open", "goto pos 9 101 0", 600);
            at("travels with the inventory open", 9, Y + 1, 0);
            check("the inventory is still open", context.computeOnClient(c -> c.gui.screen() instanceof InventoryScreen));
            behind(() -> null);
        });

        scenario("mines with a screen open", () -> {
            fill(4, 1, 0, 7, 2, 0, "iron_ore");
            server("item replace entity @p inventory.13 with minecraft:iron_pickaxe");
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            go("mines with the inventory open", "mine iron_ore 4", 900);
            check("four iron with the inventory open", carried("raw_iron") == 4);
            behind(() -> new ChatScreen("", false));
            go("mines with the chat open", "mine iron_ore 6", 900);
            check("six iron with the chat open", carried("raw_iron") == 6);
            behind(() -> null);
        });

        scenario("panel shows the step", () -> {
            fill(4, 1, 0, 7, 2, 0, "iron_ore");
            server("item replace entity @p inventory.13 with minecraft:iron_pickaxe");
            List<String> seen = new ArrayList<>();
            watch = () -> {
                List<String> now = context.computeOnClient(c -> Status.lines(PathwalkerClient.walker));
                if (now.size() >= seen.size() && !now.isEmpty()) {
                    seen.clear();
                    seen.addAll(now);
                }
            };
            go("mines for the panel", "mine iron_ore 4", 900);
            watch = null;
            check("the panel names the task: " + seen, !seen.isEmpty() && seen.get(0).startsWith("Mining"));
            check("the panel counts: " + seen, seen.stream().anyMatch(l -> l.contains(" of 4 ")));
            context.waitTicks(2);
            check("the panel goes away at the end", context.computeOnClient(c -> Status.lines(PathwalkerClient.walker).isEmpty()));
        });

        scenario("commands say what to type", () -> {
            for (String[] wrong : new String[][] {
                    {"goto zombei", "Did you mean zombie"},
                    {"goto mob zombei", "Did you mean zombie"},
                    {"goto block iron ore", "Did you mean iron_ore"},
                    {"goto hme", "There is no waypoint, block, mob or player called hme"},
                    {"mine iron_ore", "How many? Put the number after it, such as /mine iron_ore 16."},
                    {"hunt cow", "such as /hunt cow 5"},
                    {"goto waypoint nowhere", "Add it where you stand with /wp add nowhere"}}) {
                context.runOnClient(c -> GotoCommand.problem = "");
                command(wrong[0]);
                String said = context.computeOnClient(c -> GotoCommand.problem);
                check("/" + wrong[0] + " says: " + said, said.contains(wrong[1]));
                check("/" + wrong[0] + " starts nothing", !context.computeOnClient(c -> PathwalkerClient.walker.active()));
            }
            command("wp add porch 8 101 0");
            context.runOnClient(c -> GotoCommand.problem = "");
            command("goto waypoint porhc");
            check("a waypoint that is nearly right is offered", context.computeOnClient(c -> GotoCommand.problem).contains("Did you mean porch"));
            for (String bare : List.of("goto", "mine", "craft", "build", "farm", "hunt", "wp", "goto set")) {
                context.runOnClient(c -> GotoCommand.problem = "");
                command(bare);
                check("/" + bare + " alone gives examples", context.computeOnClient(c -> GotoCommand.problem.isEmpty() && !PathwalkerClient.walker.active()));
            }
            if (PHOTOS) {
                context.runOnClient(c -> c.gui.hud.getChat().clearMessages(false));
                command("goto");
                photo("help-goto");
                context.runOnClient(c -> c.gui.hud.getChat().clearMessages(false));
                command("goto zombei");
                command("mine iron_ore");
                command("goto waypoint porhc");
                command("goto set");
                photo("help-errors");
            }
            go("goes to a waypoint by its name alone", "goto porch", 300);
            at("goes to a waypoint by its name alone", 8, Y + 1, 0);
            go("goes to coordinates alone", "goto 3 101 0", 300);
            at("goes to coordinates alone", 3, Y + 1, 0);
            server("setblock 9 101 0 minecraft:gold_block");
            go("goes to a block by its name alone", "goto gold_block", 300);
            check("stands next to the gold", context.computeOnClient(c -> c.player.blockPosition().closerThan(new BlockPos(9, Y + 1, 0), 2.5)));
            command("wp remove porch");
        });

        scenario("mines while screens open and close", () -> {
            fill(4, 1, 0, 6, 1, 0, "obsidian");
            server("give @p minecraft:diamond_pickaxe");
            command("mine obsidian 3");
            for (int i = 0; i < 60 && context.computeOnClient(c -> PathwalkerClient.walker.active()); i++) {
                boolean open = i % 2 == 0;
                behind(() -> open ? new InventoryScreen(Minecraft.getInstance().player) : null);
                context.waitTicks(i % 6 < 2 ? 7 : 230);
            }
            check("three obsidian with screens opening and closing", carried("obsidian") == 3);
            behind(() -> null);
        });

        scenario("lets go when a screen opens", () -> {
            fill(2, 1, 0, 2, 1, 0, "obsidian");
            server("give @p minecraft:diamond_pickaxe");
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            command("mine obsidian 1");
            context.waitTicks(60);
            check("is digging", context.computeOnClient(c -> c.gameMode.isDestroying()));
            command("mine stop");
            context.waitTicks(3);
            check("stops digging with the inventory open", context.computeOnClient(c -> !c.gameMode.isDestroying()));
            behind(() -> null);
        });

        scenario("eats with a screen open", () -> {
            server("item replace entity @p inventory.13 with minecraft:cooked_beef 3");
            hunger(8);
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            go("eats with the inventory open", "goto pos 10 101 4", 600);
            at("eats with the inventory open", 10, Y + 1, 4);
            check("ate one steak behind the chat", carried("cooked_beef") == 2);
            behind(() -> null);
        });

        scenario("doors with a screen open", () -> {
            doorway(5, "oak_door[facing=east", false);
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            go("doors with the inventory open", "goto pos 9 101 0", 400);
            at("doors with the inventory open", 9, Y + 1, 0);
            context.waitTicks(10);
            check("closed the door behind the chat", isClosed(5, 1, 0));
            behind(() -> null);
        });

        scenario("pauses at a chest", () -> {
            server("setblock 0 101 2 minecraft:chest");
            command("goto pos 12 101 0");
            context.runOnClient(c -> c.gameMode.useItemOn(c.player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(new Vec3(0.5, Y + 1.5, 2), Direction.NORTH, new BlockPos(0, Y + 1, 2), false)));
            context.waitFor(c -> c.gui.screen() instanceof ContainerScreen);
            // The chest opens when the server answers, and until then the walk goes on: what counts is that it stops then,
            // at the end of the jump that a sprint may be in.
            context.waitTicks(15);
            double opened = context.computeOnClient(c -> c.player.getX());
            context.waitTicks(40);
            check("waits at the chest", context.computeOnClient(c -> PathwalkerClient.walker.active()
                    && c.gui.screen() instanceof ContainerScreen && c.player.getX() < Math.min(11, opened + 0.5)));
            context.runOnClient(c -> c.player.closeContainer());
            context.waitFor(c -> !PathwalkerClient.walker.active(), 400);
            at("goes on after the chest", 12, Y + 1, 0);
            command("goto set pauseonscreen true");
            command("goto pos -12 101 0");
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            context.waitTicks(40);
            check("waits when that is set", context.computeOnClient(c -> PathwalkerClient.walker.active() && c.player.getX() > 6));
            behind(() -> null);
            context.waitFor(c -> !PathwalkerClient.walker.active(), 400);
            at("goes on after that", -12, Y + 1, 0);
            command("goto set pauseonscreen false");
        });

        scenario("craft waits for the inventory", () -> {
            server("setblock 8 101 0 minecraft:crafting_table");
            server("give @p minecraft:oak_planks 8");
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            command("craft chest");
            context.waitTicks(200);
            check("nothing is made while the inventory is open", carried("chest") == 0 && carried("oak_planks") == 8
                    && context.computeOnClient(c -> PathwalkerClient.walker.active() && c.gui.screen() instanceof InventoryScreen));
            behind(() -> null);
            context.waitFor(c -> !PathwalkerClient.walker.active(), 600);
            check("crafts once it is closed", carried("chest") == 1);
        });

        scenario("puts away", this::putsAway);

        scenario("puts away until the chests are full", () -> {
            server("setblock 5 101 0 minecraft:chest");
            command("wp add depot 5 101 2");
            command("wp protect depot 4");
            for (int i = 0; i < 25; i++) {
                store(5, 1, 0, i, "stone", 64);
            }
            for (int i = 0; i < 4; i++) {
                server("item replace entity @p inventory." + i + " with minecraft:dirt 64");
            }
            go("puts away until full", "putaway depot", 400);
            // The server may still be behind.
            context.waitTicks(10);
            check("two stacks fit " + stored(5, 1, 0), stored(5, 1, 0).equals(Map.of("stone", 1600, "dirt", 128)) && carried("dirt") == 128);
            command("wp protect depot off");
            command("putaway depot");
            context.waitTicks(3);
            check("needs a protected area", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            command("wp remove depot");
        });

        scenario("sorts chests", () -> {
            depot("sorts");
            Map<String, Integer> all = mess(110);
            server("give @p minecraft:diamond_pickaxe");
            server("give @p minecraft:cobblestone 10");
            go("sorts chests", "sortchests depot", 3000);
            sorted("sorts chests", all);
            inStep("sorts chests");
            check("own things stay", carried("cobblestone") == 10 && carried("diamond_pickaxe") == 1 && filled() == 2);
            go("sorts what is sorted", "sortchests depot", 1000);
            sorted("sorts what is sorted", all);
            command("wp remove depot");
        });

        scenario("sorts full chests", () -> {
            depot("sorts-full");
            Map<String, Integer> all = mess(5 * 27);
            for (int i = 0; i < 35; i++) {
                server("item replace entity @p " + (i < 9 ? "hotbar." + i : "inventory." + (i - 9)) + " with minecraft:cobblestone 9");
            }
            go("sorts full chests with one empty slot", "sortchests depot", 12000);
            sorted("sorts full chests", all);
            check("own cobblestone stays", carried("cobblestone") == 35 * 9 && filled() == 35);
            command("wp remove depot");
        });

        scenario("sorts without room to carry", () -> {
            depot("no-room");
            Map<String, Integer> all = mess(60);
            for (int i = 0; i < 36; i++) {
                server("item replace entity @p " + (i < 9 ? "hotbar." + i : "inventory." + (i - 9)) + " with minecraft:cobblestone 9");
            }
            go("sorts without room to carry", "sortchests depot", 1500);
            check("nothing is lost without room", storedInDepot().equals(all) && carried("cobblestone") == 36 * 9);
            command("wp remove depot");
        });

        scenario("stops sorting halfway", () -> {
            depot("stops-sorting");
            Map<String, Integer> all = mess(110);
            for (int round = 0; round < 6; round++) {
                command("sortchests depot");
                context.waitTicks(110 + 23 * round);
                if (round % 2 == 0) {
                    command("sortchests stop");
                } else {
                    context.runOnClient(c -> c.player.closeContainer());
                }
                context.waitTicks(20);
                if (context.computeOnClient(c -> PathwalkerClient.walker.active())) {
                    command("sortchests stop");
                }
                context.waitTicks(5);
                // One may just have been opening.
                context.runOnClient(c -> c.player.closeContainer());
                context.waitTicks(5);
                Map<String, Integer> there = new TreeMap<>(storedInDepot());
                for (String kind : all.keySet()) {
                    there.merge(kind, (int) carried(kind), Integer::sum);
                }
                check("nothing is lost when stopped, round " + round, there.equals(new TreeMap<>(all)));
                run("puts the rest back " + round, "putaway depot", 900);
            }
            command("wp remove depot");
        });

        scenario("leaves chests it can't open", () -> {
            depot("cant-open");
            // One with a stone on it, one walled in, and one that is moved out of the way halfway.
            server("setblock 6 102 5 minecraft:stone");
            fill(-1, 3, 5, 1, 5, 7, "bedrock");
            server("setblock 0 103 6 minecraft:chest");
            Map<String, Integer> all = mess(80);
            Map<String, Integer> blocked = stored(6, 1, 5), walled = stored(0, 3, 6);
            go("leaves chests it can't open", "sortchests depot", 2000);
            check("nothing is lost with chests it can't open", storedInDepot().equals(all));
            inStep("chests it can't open");
            check("they are as before", stored(6, 1, 5).equals(blocked) && stored(0, 3, 6).equals(walled) && !walled.isEmpty());
            check("the walls stand", blocks("bedrock", -1, 3, 5, 1, 5, 7) == 26);
            server("item replace entity @p inventory.3 with minecraft:emerald 5");
            context.waitTicks(5);
            go("puts away next to chests it can't open", "putaway depot", 900);
            caughtUp(() -> storedInDepot().getOrDefault("emerald", 0) == 5);
            check("put in another one", storedInDepot().getOrDefault("emerald", 0) == 5 && stored(6, 1, 5).equals(blocked));
            command("wp remove depot");
        });

        scenario("chests seen from far away", () -> {
            depot("far");
            command("wp add depot 100 101 0");
            command("wp protect depot 97");
            server("item replace entity @p inventory.3 with minecraft:emerald 5");
            fill(-14, 1, -14, -14, 5, 14, "bedrock");
            command("putaway depot");
            context.waitTicks(60);
            check("heads for the waypoint first", context.computeOnClient(c -> PathwalkerClient.walker.active()));
            command("putaway stop");
            // The waypoint is inside a rock, but what matters is what is around it.
            fill(15, 0, -3, 70, 0, 3, "bedrock");
            fill(64, 1, -1, 66, 4, 1, "bedrock");
            server("setblock 60 101 2 minecraft:chest");
            command("wp add faraway 65 102 0");
            command("wp protect faraway 7");
            context.waitTicks(20);
            go("goes there first", "putaway faraway", 900);
            // What went into the chest is counted on the server, which can be a moment behind. Without the wait the
            // emeralds handed out next were the ones that the late click then moved, and everything after it failed.
            for (int i = 0; i < 400 && !stored(60, 1, 2).equals(Map.of("emerald", 5)); i++) {
                context.waitTick();
            }
            check("put away far off", stored(60, 1, 2).equals(Map.of("emerald", 5)));
            server("tp @p 0.5 101 0.5");
            server("item replace entity @p inventory.3 with minecraft:emerald 5");
            command("wp add faraway 62 101 0");
            context.waitTicks(20);
            go("goes to the waypoint first", "putaway faraway", 900);
            // What went into the chest is counted on the server, which can be a moment behind.
            for (int i = 0; i < 400 && !stored(60, 1, 2).equals(Map.of("emerald", 10)); i++) {
                context.waitTick();
            }
            check("put away at the waypoint", stored(60, 1, 2).equals(Map.of("emerald", 10)));
            fill(15, 0, -3, 70, 4, 3, "air");
            command("wp remove faraway");
            server("tp @p 0.5 101 0.5");
            server("item replace entity @p inventory.3 with minecraft:emerald 5");
            command("wp add empty 0 101 0");
            command("wp protect empty 1");
            go("no chests there", "putaway empty", 200);
            check("keeps things when there are no chests", carried("emerald") == 5);
            command("wp remove empty");
            command("wp remove depot");
        });

        scenario("puts away into barrels", () -> {
            depot("puts-away-barrels");
            barrels();
            store(6, 1, -5, 3, "cobblestone", 40);
            store(0, 3, 6, 0, "oak_log", 1);
            String[] things = {"cobblestone 64", "oak_log 30", "diamond 3", "cobblestone 20"};
            for (int i = 0; i < things.length; i++) {
                server("item replace entity @p inventory." + i * 3 + " with minecraft:" + things[i]);
            }
            go("puts away into barrels", "putaway depot", 900);
            context.waitTicks(10);
            check("cobblestone is in its barrel " + stored(6, 1, -5), stored(6, 1, -5).getOrDefault("cobblestone", 0) == 124);
            check("logs are in their barrel " + stored(0, 3, 6), stored(0, 3, 6).getOrDefault("oak_log", 0) == 31);
            check("it is all there " + storedInDepot(), storedInDepot().equals(Map.of("cobblestone", 124, "oak_log", 31, "diamond", 3)) && filled() == 0);
            inStep("puts away into barrels");
            command("wp remove depot");
        });

        scenario("sorts chests and barrels", () -> {
            depot("sorts-barrels");
            barrels();
            Map<String, Integer> all = mess(110);
            go("sorts chests and barrels", "sortchests depot", 3000);
            sorted("sorts chests and barrels", all);
            inStep("sorts chests and barrels");
            check("knows that they are sorted", opened("sort barrels again", "sortchests depot", 600) == 0);
            command("wp remove depot");
        });

        scenario("a wall of barrels", () -> {
            fill(-14, 1, 6, 14, 5, 6, "stone");
            for (int y = 1; y <= 4; y++) {
                for (int x = -4; x <= 3; x++) {
                    server("setblock " + x + " " + (Y + y) + " 5 minecraft:barrel[facing=" + (x % 2 == 0 ? "north" : "up") + "]");
                    store(x, y, 5, (3 * y + x + 40) % 27, "bread", y);
                }
            }
            // One in the floor.
            server("setblock 3 100 0 minecraft:barrel[facing=up]");
            store(3, 0, 0, 5, "stick", 7);
            command("wp add depot 0 101 0");
            command("wp protect depot 8");
            check("each on its own", context.computeOnClient(c ->
                    Chests.find(c.level, c.player, PathwalkerClient.waypoints.here(c).get("depot")).size() == 33));
            go("a wall of barrels", "sortchests depot", 6000);
            context.waitTicks(10);
            Map<String, Integer> first = new TreeMap<>(stored(3, 0, 0));
            int holding = first.isEmpty() ? 0 : 1;
            for (int y = 1; y <= 4; y++) {
                for (int x = -4; x <= 3; x++) {
                    Map<String, Integer> there = stored(x, y, 5);
                    holding += there.isEmpty() ? 0 : 1;
                    there.forEach((kind, count) -> first.merge(kind, count, Integer::sum));
                }
            }
            check("all in one barrel, " + holding + " " + first, holding == 1 && first.equals(Map.of("bread", 80, "stick", 7)));
            fill(3, 0, 0, 3, 0, 0, "bedrock");
            command("wp remove depot");
        });

        scenario("a wall of chests", () -> {
            fill(-14, 1, 6, 14, 5, 6, "stone");
            for (int y = 1; y <= 4; y++) {
                for (int x = -4; x <= 3; x += 2) {
                    server("setblock " + x + " " + (Y + y) + " 5 minecraft:chest[facing=north,type=left]");
                    server("setblock " + (x + 1) + " " + (Y + y) + " 5 minecraft:chest[facing=north,type=right]");
                    store(x, y, 5, (3 * y + x + 40) % 27, "bread", y);
                    store(x + 1, y, 5, 2, "stick", 1);
                }
            }
            command("wp add depot 0 101 0");
            command("wp protect depot 8");
            check("they are large ones", context.computeOnClient(c ->
                    Chests.find(c.level, c.player, PathwalkerClient.waypoints.here(c).get("depot")).size() == 16));
            go("a wall of chests", "sortchests depot", 4000);
            // The server may still be at the last clicks.
            context.waitTicks(10);
            Map<String, Integer> first = new TreeMap<>();
            int holding = 0;
            for (int y = 1; y <= 4; y++) {
                for (int x = -4; x <= 3; x += 2) {
                    Map<String, Integer> there = new TreeMap<>(stored(x, y, 5));
                    stored(x + 1, y, 5).forEach((kind, count) -> there.merge(kind, count, Integer::sum));
                    holding += there.isEmpty() ? 0 : 1;
                    there.forEach((kind, count) -> first.merge(kind, count, Integer::sum));
                }
            }
            check("all in one large chest, " + holding + " " + first + ", " + carried("stick") + " sticks carried", holding == 1 && first.equals(Map.of("bread", 40, "stick", 16)));
            command("wp remove depot");
        });

        scenario("build from finished parts", () -> {
            meadow();
            giveHouse();
            command("wp add home 2 101 -3");
            go("build from finished parts", "build starter_home home", 3000);
            house("finished parts", 2, 1, -3);
            check("nothing left over", carried("oak_planks") + carried("oak_log") + carried("chest") == 0);
            lookFrom(2, 1, -2, 2, 1, -5);
            photo("build-inside");
            command("goto pos 5 101 6");
            context.waitTicks(80);
            check("can leave by the door", context.computeOnClient(c -> c.player.getBlockZ() > 0));
            command("goto stop");
            lookFrom(8, 1, 5, 2, 2, -3);
            photo("build-outside");
            check(buildProblem("home"), buildProblem("home").contains("already finished"));
        });

        scenario("build crafts the parts", () -> {
            meadow();
            server("give @p minecraft:oak_log 41");
            server("give @p minecraft:cobblestone 8");
            server("give @p minecraft:red_wool 3");
            command("wp add home 2 101 -3");
            go("build crafts the parts", "build starter_home home", 5000);
            house("crafted parts", 2, 1, -3);
            check("the table went into the house", blocks("crafting_table", -14, 1, -14, 14, 5, 14) == 1);
            check("41 logs are just enough", carried("oak_log") == 0);
        });

        scenario("build gathers materials", () -> {
            meadow();
            fill(-13, -1, 8, -7, 0, 13, "stone");
            // Frightened sheep would run off the platform.
            pen();
            server("place feature minecraft:oak 9 " + (Y + 1) + " 9");
            server("place feature minecraft:oak 9 " + (Y + 1) + " 3");
            server("summon minecraft:sheep -9 101 2 {Color:0b}");
            server("summon minecraft:sheep -11 101 0 {Color:15b}");
            server("summon minecraft:sheep -9 101 -2 {Color:0b}");
            server("summon minecraft:sheep -11 101 4 {Color:0b}");
            server("give @p minecraft:oak_log 36");
            command("wp add home 0 101 -7");
            go("build gathers materials", "build starter_home home", 9000);
            house("gathered", 0, 1, -7);
        });

        scenario("build shears sheep", () -> {
            meadow();
            giveHouse();
            pen();
            server("clear @p minecraft:white_bed");
            server("give @p minecraft:shears");
            server("give @p minecraft:oak_log 2");
            server("summon minecraft:sheep -9 101 2 {Color:0b}");
            server("summon minecraft:sheep -11 101 0 {Color:0b}");
            server("summon minecraft:sheep -9 101 -2 {Color:0b}");
            command("wp add home 2 101 -3");
            go("build shears sheep", "build starter_home home", 5000);
            house("sheared", 2, 1, -3);
            check("the sheep live", context.computeOnClient(c -> {
                int sheep = 0;
                for (var e : c.level.entitiesForRendering()) {
                    sheep += e.getType().toString().contains("sheep") ? 1 : 0;
                }
                return sheep == 3;
            }));
        });

        scenario("build on uneven ground", () -> {
            meadow();
            fill(-2, 1, -14, 14, 1, -4, "grass_block");
            fill(-2, 2, -14, 14, 2, -5, "grass_block");
            fill(1, 3, -14, 14, 3, -5, "grass_block");
            fill(-14, 0, -14, -1, 0, 14, "air");
            fill(-14, -1, -14, -1, -1, 14, "air");
            fill(-14, -2, -14, -1, -2, 14, "grass_block");
            giveHouse();
            command("wp add home 1 101 -3");
            go("build on uneven ground", "build starter_home home", 5000);
            house("uneven", 1, 1, -3);
        });

        scenario("build where a tree stands", () -> {
            meadow();
            server("place feature minecraft:oak 1 " + (Y + 1) + " -4");
            server("place feature minecraft:oak 4 " + (Y + 1) + " -1");
            giveHouse();
            command("wp add home 2 101 -3");
            go("build where a tree stands", "build starter_home home", 5000);
            photo("build-tree");
            house("tree", 2, 1, -3);
        });

        scenario("build under a tree", () -> {
            meadow();
            fill(-1, 3, -6, 1, 5, -4, "oak_leaves[persistent=false,distance=1]");
            fill(-1, 5, -7, 3, 5, -3, "oak_leaves[persistent=false,distance=1]");
            fill(-1, 1, -7, -1, 5, -7, "oak_log");
            giveHouse();
            command("wp add home 1 101 -3");
            go("build under a tree", "build starter_home home", 5000);
            house("under a tree", 1, 1, -3);
        });

        scenario("gets out from under a ceiling to breathe", () -> {
            fill(-14, -9, -14, 14, 0, 14, "stone");
            fill(-3, -6, -3, 6, -5, 3, "water");
            fill(6, -4, 0, 6, 0, 0, "water");
            server("tp @p 0.5 95 0.5");
            world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).setAirSupply(90));
            context.waitTicks(3);
            // Nothing to dig with, so it is quicker to swim out.
            run("breathe", "goto pos -10 101 -10", 1500);
            check("did not run out of air, lowest " + lowestAir, lowestAir > 0 && lowestHealth == 20);
            at("breathe", -10, Y + 1, -10);
        });

        scenario("build continues where it stopped", () -> {
            meadow();
            giveHouse();
            command("wp add home 2 101 -3");
            command("wp protect home 8");
            command("build starter_home home");
            context.waitTicks(1000);
            command("build stop");
            check("stopped half way", blocks("oak_planks", -14, 0, -14, 14, 5, 14) > 20
                    && blocks("oak_planks", -14, 0, -14, 14, 5, 14) < 84);
            go("build continues", "build starter_home home", 3000);
            house("continued", 2, 1, -3);
            command("wp protect home off");
        });

        scenario("build keeps its stone", () -> {
            meadow();
            // The stone for the furnace lies at the bottom of a pit, and the dirt was used up.
            fill(5, -5, -13, 13, 0, -5, "bedrock");
            fill(6, -4, -12, 12, 0, -6, "sandstone");
            fill(8, -3, -10, 10, 0, -8, "air");
            fill(8, -4, -10, 10, -4, -8, "stone");
            server("tp @p 0.5 101 9.5");
            for (String item : List.of("oak_planks 84", "oak_log 12", "chest 2", "crafting_table", "oak_door", "white_bed",
                    "stone_pickaxe")) {
                server("give @p minecraft:" + item);
            }
            command("wp add home 0 101 2");
            stonesPlaced = 0;
            watch = () -> stonesPlaced = Math.max(stonesPlaced, blocks("cobblestone", -14, -5, -14, 14, 12, 14));
            go("build keeps its stone", "build starter_home home", 6000);
            watch = null;
            house("home with a mined furnace", 0, 1, 2);
            check("no stone of the furnace was placed, but " + stonesPlaced, stonesPlaced == 0);
        });
        scenario("build in creative mode", () -> {
            meadow();
            server("gamemode creative @p");
            context.waitTicks(5);
            command("wp add home 2 101 -3");
            go("build in creative mode", "build starter_home home", 3000);
            house("creative", 2, 1, -3);
        });

        scenario("build refuses", () -> {
            meadow();
            command("wp add home 2 101 -3");
            String log = buildProblem("home");
            check(log, log.contains("1 wood log"));
            server("give @p minecraft:birch_log");
            context.waitTicks(5);
            check("one log is enough to start", buildProblem("home") == null);
            fill(3, 1, -2, 3, 1, -2, "cobblestone");
            String wall = buildProblem("home");
            check(wall, wall.contains("Cobblestone") && wall.contains("in the way"));
            go("build with a wall in the way", "build starter_home home", 100);
            block("wall stands", 3, 1, -2, "cobblestone");
            fill(3, 1, -2, 3, 1, -2, "water");
            String water = buildProblem("home");
            check(water, water.contains("water"));
        });

        scenario("schematic files", () -> {
            SchematicFiles.Design cottage = SchematicFiles.cottage();
            for (String file : List.of("test/cottage.schem", "test/cottage.litematic", "test/cottage.nbt")) {
                SchematicFiles.write(file, cottage);
                check(file + " reads back the same", read(file).blocks().equals(cottage.blocks));
            }
            // Grass was called differently then.
            SchematicFiles.write("test/old one.nbt", new SchematicFiles.Design().at(0, 0, 0, "stone").at(1, 0, 0, "short_grass"), 3465,
                    Map.of("short_grass", "grass"));
            check("an old file " + read("test/old one.nbt").blocks(), read("test/old one.nbt").blocks().containsValue(Blocks.SHORT_GRASS.defaultBlockState()));
            for (String file : List.of("nowhere.schem", "../options.txt", "old.schematic", "test/broken.schem")) {
                try {
                    java.nio.file.Files.writeString(Schematic.FOLDER.resolve("test/broken.schem"), "nonsense");
                    Schematic.load(file);
                    check(file + " is refused", false);
                } catch (Schematic.Unreadable | IOException e) {
                    check(file + " is refused: " + e.getMessage(), e instanceof Schematic.Unreadable);
                }
            }
            List<String> offered = suggestions("build schematic ");
            check("offers " + offered, offered.contains("\"test/cottage.nbt\"") && offered.contains("\"test/old one.nbt\""));
            command("build schematics");
            command("build materials \"test/cottage.litematic\"");
        });

        scenario("schematic cottage", () -> {
            meadow();
            SchematicFiles.Design cottage = SchematicFiles.cottage();
            SchematicFiles.write("test/cottage.litematic", cottage);
            supply(cottage);
            server("give @p minecraft:dirt 64");
            command("wp add home 2 101 -4");
            go("schematic cottage", "build schematic \"test/cottage.litematic\" home", 12000);
            built("cottage", cottage, "test/cottage.litematic", 0, 2, 1, -4);
            lookFrom(9, 5, 6, 2, 3, -4);
            photo("schematic-cottage");
            check("no blocks left standing around", blocks("dirt", -14, 1, -14, 14, 14, 14) == 0);
        });

        scenario("schematic turned in creative mode", () -> {
            meadow();
            server("gamemode creative @p");
            context.waitTicks(5);
            SchematicFiles.Design cottage = SchematicFiles.cottage();
            SchematicFiles.write("test/cottage.schem", cottage);
            command("wp add home 2 101 -4");
            go("schematic turned", "build schematic \"test/cottage.schem\" home rotate 90", 12000);
            // Time to close the door behind it.
            context.waitTicks(40);
            lookFrom(9, 5, 6, 2, 3, -4);
            photo("schematic-turned");
            built("turned", cottage, "test/cottage.schem", 90, 2, 1, -4);
        });

        scenario("schematic tower", () -> {
            meadow();
            SchematicFiles.Design tower = new SchematicFiles.Design().box(1, 0, 1, 3, 11, 3, "stone_bricks").box(2, 0, 2, 2, 11, 2, "air")
                    .box(0, 12, 0, 4, 12, 4, "oak_slab[type=top]").at(2, 11, 0, "stone_brick_stairs[facing=south,half=top]");
            tower.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/tower.nbt", tower);
            supply(tower);
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:dirt 64");
            command("wp add home 4 101 -4");
            go("schematic tower", "build schematic \"test/tower.nbt\" home", 12000);
            built("tower", tower, "test/tower.nbt", 0, 4, 1, -4);
            check("no blocks left standing around", blocks("dirt", -14, 1, -14, 14, 14, 14) == 0);
        });

        scenario("scaffolding to climb", () -> {
            fill(4, 1, -2, 8, 6, 2, "stone");
            fill(3, 1, 0, 3, 6, 0, "scaffolding");
            command("goto set breaking false");
            go("up the scaffolding", "goto pos 6 107 0", 500);
            at("up the scaffolding", 6, Y + 7, 0);
            go("down the scaffolding", "goto pos 0 101 0", 500);
            at("down the scaffolding", 0, Y + 1, 0);
            command("goto set breaking true");
            check("it still stands", blocks("scaffolding", 3, 1, 0, 3, 6, 0) == 6);
        });

        scenario("scaffolding for a tower", () -> {
            SchematicFiles.Design tower = highTower();
            supply(tower);
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:scaffolding 40");
            server("give @p minecraft:dirt 10");
            command("wp add home 4 101 -4");
            go("scaffolding for a tower", "build schematic \"test/high.nbt\" home", 12000);
            built("tower", tower, "test/high.nbt", 0, 4, 1, -4);
            scaffoldingIsBack(40);
        });

        scenario("scaffolding, but only a little", () -> {
            SchematicFiles.Design tower = highTower();
            supply(tower);
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:scaffolding 7");
            server("give @p minecraft:dirt 64");
            command("wp add home 4 101 -4");
            go("scaffolding, but only a little", "build schematic \"test/high.nbt\" home", 12000);
            built("tower", tower, "test/high.nbt", 0, 4, 1, -4);
            scaffoldingIsBack(7);
        });

        scenario("scaffolding out of the storage", () -> {
            SchematicFiles.Design tower = highTower();
            storageArea();
            supply(tower);
            server("give @p minecraft:iron_pickaxe");
            store(48, 1, 3, 3, "scaffolding", 30);
            store(48, 1, -3, 3, "scaffolding", 64);
            command("wp add home 4 101 -4");
            go("scaffolding out of the storage", "build schematic \"test/high.nbt\" home storage depot", 14000);
            built("tower", tower, "test/high.nbt", 0, 4, 1, -4);
            int inside = stored(48, 1, 3).getOrDefault("scaffolding", 0) + stored(48, 1, -3).getOrDefault("scaffolding", 0);
            check("took some of it, " + inside + " left there", inside < 94);
            scaffoldingIsBack(94 - inside);
            noStorageArea();
        });

        scenario("scaffolding goes on where it stopped", () -> {
            SchematicFiles.Design tower = highTower();
            supply(tower);
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:scaffolding 20");
            server("give @p minecraft:dirt 10");
            command("wp add home 4 101 -4");
            command("build schematic \"test/high.nbt\" home");
            for (int i = 0; i < 6000 && blocks("stone_bricks", 3, 6, -5, 5, 6, -3) == 0; i += 20) {
                context.waitTicks(20);
            }
            check("scaffolding stands", blocks("scaffolding", -14, 1, -14, 14, 20, 14) > 5);
            command("goto stop");
            context.waitTicks(20);
            go("scaffolding goes on", "build schematic \"test/high.nbt\" home", 12000);
            built("tower", tower, "test/high.nbt", 0, 4, 1, -4);
            scaffoldingIsBack(20);
        });

        scenario("scaffolding for a house", () -> {
            SchematicFiles.Design house = tallHouse();
            supply(house);
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:scaffolding 32");
            server("give @p minecraft:dirt 10");
            command("wp add home 0 101 -5");
            go("scaffolding for a house", "build schematic \"test/tall.schem\" home", 20000);
            built("house", house, "test/tall.schem", 0, 0, 1, -5);
            scaffoldingIsBack(32);
        });

        scenario("schematic of a tall house", () -> {
            SchematicFiles.Design house = tallHouse();
            supply(house);
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:dirt 64");
            command("wp add home 0 101 -5");
            go("schematic of a tall house", "build schematic \"test/tall.schem\" home", 20000);
            if (PHOTOS) {
                server("gamemode spectator @p");
                server("tp @p -10 113 -4 facing -3 108 -4");
                photo("tall-west");
                server("tp @p -3 116 -12 facing -3 108 -4");
                photo("tall-north");
                server("tp @p 0 106 -5 facing -3 108 -4");
                photo("tall-inside");
                server("gamemode survival @p");
            }
            built("house", house, "test/tall.schem", 0, 0, 1, -5);
            check("no blocks left standing around", blocks("dirt", -14, 1, -14, 14, 20, 14) == 0);
        });

        scenario("schematic gathers and stores", () -> {
            meadow();
            fill(-14, -5, 6, 14, -1, 14, "stone");
            for (int x = -12; x <= 12; x += 6) {
                server("place feature minecraft:oak " + x + " " + (Y + 1) + " 9");
            }
            SchematicFiles.Design hut = new SchematicFiles.Design().box(0, 0, 0, 5, 2, 5, "cobblestone").box(1, 1, 1, 4, 2, 4, "air")
                    .box(0, 3, 0, 5, 3, 5, "oak_slab[type=bottom]").box(2, 1, 5, 2, 2, 5, "air").at(1, 1, 1, "sea_lantern")
                    .at(4, 1, 1, "water").at(3, 1, 3, "crafting_table");
            hut.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/hut.schem", hut);
            // Hardly any room, all of it with things of the player's own.
            for (int slot = 9; slot < 36; slot++) {
                server("item replace entity @p container." + slot + " with minecraft:diamond_hoe");
            }
            server("item replace entity @p container.0 with minecraft:iron_pickaxe");
            server("item replace entity @p container.1 with minecraft:iron_axe");
            server("item replace entity @p container.2 with minecraft:ender_pearl 3");
            server("item replace entity @p container.3 with minecraft:ender_eye 3");
            context.waitTicks(5);
            command("wp add home 0 101 -6");
            command("wp protect home 6");
            go("schematic gathers", "build schematic \"test/hut.schem\" home", 20000);
            photo("schematic-hut");
            hut.blocks.values().removeIf(s -> s.is(Blocks.SEA_LANTERN) || s.is(Blocks.WATER));
            built("hut", hut, "test/hut.schem", 0, 0, 1, -6);
            block("no sea lantern", -2, 2, -8, "air");
            check("own things are kept", carried("diamond_hoe") == 27 && carried("ender_pearl") == 3 && carried("ender_eye") == 3);
            check("a chest was made", blocks("chest", -14, 1, -14, 14, 5, 14) > 0);
            // What was missing is added later.
            server("give @p minecraft:sea_lantern");
            context.waitTicks(5);
            go("schematic finished later", "build schematic \"test/hut.schem\" home", 3000);
            block("sea lantern", -2, 2, -8, "sea_lantern");
            command("wp protect home off");
        });

        scenario("schematic out of chests", () -> {
            meadow();
            SchematicFiles.Design shed = new SchematicFiles.Design().box(0, 0, 0, 4, 2, 4, "bricks").box(1, 0, 1, 3, 2, 3, "air")
                    .box(0, 3, 0, 4, 3, 4, "oak_slab[type=bottom]").box(2, 0, 4, 2, 1, 4, "air").at(1, 0, 1, "glowstone");
            shed.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/shed.schem", shed);
            server("setblock 10 101 10 minecraft:barrel[facing=up]");
            server("setblock 10 102 10 minecraft:stone");
            server("setblock -10 101 9 minecraft:chest[facing=north,type=left]");
            server("setblock -9 101 9 minecraft:chest[facing=north,type=right]");
            server("setblock 13 101 -13 minecraft:chest");
            store(10, 1, 10, 3, "bricks", 30);
            store(10, 1, 10, 7, "diamond", 5);
            store(-10, 1, 9, 2, "bricks", 64);
            // The slabs and the table for them have to be made of these.
            store(-9, 1, 9, 20, "oak_log", 16);
            store(-9, 1, 9, 21, "glowstone", 1);
            store(13, 1, -13, 0, "bricks", 64);
            server("give @p minecraft:dirt 40");
            command("wp add home 0 101 -5");
            command("wp protect home 11 16");
            go("schematic out of chests", "build schematic \"test/shed.schem\" home", 9000);
            built("shed", shed, "test/shed.schem", 0, 0, 1, -5);
            check("diamonds stay " + stored(10, 1, 10), stored(10, 1, 10).getOrDefault("diamond", 0) == 5);
            check("chests outside the area are left alone", stored(13, 1, -13).equals(Map.of("bricks", 64)));
            check("no chest of its own", blocks("chest", -14, 1, -14, 14, 5, 14) == 3);
            command("wp protect home off");
        });
        SchematicFiles.Design mixed = new SchematicFiles.Design().box(0, 0, 0, 6, 0, 6, "stone_bricks").box(0, 1, 0, 6, 1, 0, "oak_planks")
                .box(0, 1, 6, 6, 1, 6, "smooth_stone").box(0, 1, 1, 0, 1, 5, "oak_fence").box(6, 1, 1, 6, 1, 5, "stone")
                .box(2, 1, 2, 4, 1, 2, "oak_stairs[facing=south]").box(2, 1, 4, 4, 1, 4, "stone_brick_stairs[facing=north]")
                .box(2, 1, 3, 4, 1, 3, "oak_slab[type=bottom]").box(0, 2, 6, 6, 2, 6, "stone_slab[type=bottom]")
                .box(0, 2, 0, 6, 2, 0, "oak_log").box(6, 2, 1, 6, 2, 5, "cobblestone_wall");
        SchematicFiles.write("test/mixed.schem", mixed);
        scenario("storage for a schematic", () -> {
            meadow();
            storageArea();
            SchematicFiles.Design shed = new SchematicFiles.Design().box(0, 0, 0, 4, 2, 4, "bricks").box(1, 0, 1, 3, 2, 3, "air")
                    .box(0, 3, 0, 4, 3, 4, "oak_slab[type=bottom]").box(2, 0, 4, 2, 1, 4, "air").at(1, 0, 1, "glowstone")
                    .at(0, 1, 2, "glass").at(4, 1, 2, "glass");
            shed.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/stored.schem", shed);
            store(48, 1, 3, 3, "bricks", 30);
            store(48, 1, 3, 7, "diamond", 5);
            store(48, 1, -3, 2, "bricks", 64);
            // The slabs and the glass have to be made there.
            store(48, 1, -3, 20, "oak_log", 16);
            store(48, 1, -3, 21, "glowstone", 1);
            store(48, 1, -3, 22, "sand", 2);
            store(48, 1, -3, 23, "coal", 1);
            server("give @p minecraft:dirt 40");
            command("wp add home 0 101 -5");
            go("storage for a schematic", "build schematic \"test/stored.schem\" home storage depot", 12000);
            built("shed", shed, "test/stored.schem", 0, 0, 1, -5);
            check("diamonds stay " + stored(48, 1, 3), stored(48, 1, 3).getOrDefault("diamond", 0) == 5);
            check("used the table and furnace there", workshopOnly());
            check("no chest at the site", blocks("chest", -14, 1, -14, 14, 5, 14) == 0);
            noStorageArea();
        });
        SchematicFiles.Design greenhouse = new SchematicFiles.Design().box(0, 0, 0, 6, 0, 6, "oak_planks").box(0, 1, 0, 6, 1, 6, "oak_planks")
                .box(1, 1, 1, 5, 1, 5, "air").box(0, 2, 0, 6, 2, 6, "glass").box(1, 2, 1, 5, 2, 5, "air");
        greenhouse.blocks.values().removeIf(BlockState::isAir);
        SchematicFiles.write("test/greenhouse.schem", greenhouse);
        scenario("smelt while building", () -> {
            greenhouseSite(24);
            command("build schematic \"test/greenhouse.schem\" home storage depot");
            long most = 0;
            int ticks = 0;
            for (; ticks < 12000 && context.computeOnClient(c -> PathwalkerClient.walker.active()); ticks += 5) {
                context.waitTicks(5);
                if (stored(51, 1, -1).getOrDefault("sand", 0) > 0) {
                    most = Math.max(most, blocks("oak_planks", -14, 1, -14, 14, 5, 14));
                }
            }
            PathwalkerClient.LOGGER.info("SCENARIO smelt while building took {} ticks", ticks);
            check("built while the furnace was at work " + most, most == 73);
            check("nothing is left in the furnace " + stored(51, 1, -1), stored(51, 1, -1).isEmpty());
            built("greenhouse", greenhouse, "test/greenhouse.schem", 0, 0, 1, -7);
            check("used the table and furnace there", workshopOnly());
            noStorageArea();
        });
        scenario("smelt more than a furnace holds", () -> {
            greenhouseSite(100);
            server("setblock 51 101 -2 minecraft:furnace[facing=west]");
            SchematicFiles.Design tank = new SchematicFiles.Design().box(0, 0, 0, 8, 0, 8, "glass").box(0, 1, 0, 8, 1, 0, "oak_planks");
            SchematicFiles.write("test/tank.schem", tank);
            command("build schematic \"test/tank.schem\" home storage depot");
            boolean both = false;
            int ticks = 0;
            for (; ticks < 30000 && context.computeOnClient(c -> PathwalkerClient.walker.active()); ticks += 20) {
                context.waitTicks(20);
                both |= stored(51, 1, -1).containsKey("sand") && stored(51, 1, -2).containsKey("sand");
            }
            PathwalkerClient.LOGGER.info("SCENARIO smelt in two furnaces took {} ticks", ticks);
            check("used both furnaces at the same time", both);
            built("tank", tank, "test/tank.schem", 0, 0, 1, -7);
            check("nothing is left in the furnaces", stored(51, 1, -1).isEmpty() && stored(51, 1, -2).isEmpty());
            noStorageArea();
        });
        scenario("smelt and stop meanwhile", () -> {
            greenhouseSite(24);
            command("build schematic \"test/greenhouse.schem\" home storage depot");
            for (int i = 0; i < 3000 && blocks("oak_planks", -14, 1, -14, 14, 5, 14) < 10; i += 5) {
                context.waitTicks(5);
            }
            command("build stop");
            context.waitTicks(5);
            Map<String, Integer> there = stored(51, 1, -1);
            check("left it in the furnace " + there, there.getOrDefault("sand", 0) + there.getOrDefault("glass", 0) == 24);
            go("smelt and go on", "build schematic \"test/greenhouse.schem\" home storage depot", 9000);
            built("greenhouse", greenhouse, "test/greenhouse.schem", 0, 0, 1, -7);
            check("nothing is left in the furnace " + stored(51, 1, -1), stored(51, 1, -1).isEmpty());
            noStorageArea();
        });
        scenario("smelt in a furnace that disappears", () -> {
            greenhouseSite(48);
            command("build schematic \"test/greenhouse.schem\" home storage depot");
            for (int i = 0; i < 3000 && blocks("oak_planks", -14, 1, -14, 14, 5, 14) < 10; i += 5) {
                context.waitTicks(5);
            }
            server("item replace block 51 101 -1 container.0 with minecraft:air");
            context.waitTicks(20);
            for (int i = 0; i < 20000 && context.computeOnClient(c -> PathwalkerClient.walker.active()); i += 20) {
                context.waitTicks(20);
            }
            built("greenhouse with stolen sand", greenhouse, "test/greenhouse.schem", 0, 0, 1, -7);
            fill(-7, 1, -14, 7, 4, 0, "air");
            store(48, 1, -3, 20, "oak_planks", 64);
            store(48, 1, -3, 21, "oak_planks", 20);
            store(48, 1, -3, 22, "sand", 48);
            store(48, 1, -3, 23, "coal", 10);
            store(48, 1, -3, 24, "cobblestone", 8);
            command("wp chests depot forget");
            command("build schematic \"test/greenhouse.schem\" home storage depot");
            for (int i = 0; i < 3000 && blocks("oak_planks", -14, 1, -14, 14, 5, 14) < 10; i += 5) {
                context.waitTicks(5);
            }
            fill(51, 1, -1, 51, 1, -1, "air");
            for (int i = 0; i < 20000 && context.computeOnClient(c -> PathwalkerClient.walker.active()); i += 20) {
                context.waitTicks(20);
            }
            built("greenhouse without the furnace", greenhouse, "test/greenhouse.schem", 0, 0, 1, -7);
            noStorageArea();
        });
        scenario("group materials", () -> {
            meadow();
            fill(-14, -5, -14, 14, -1, 14, "stone");
            for (int x = -12; x <= 12; x += 6) {
                server("place feature minecraft:oak " + x + " " + (Y + 1) + " 11");
                server("place feature minecraft:oak " + x + " " + (Y + 1) + " 5");
            }
            storageArea();
            store(48, 1, 3, 3, "coal", 20);
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:iron_axe");
            server("give @p minecraft:iron_shovel");
            server("give @p minecraft:dirt 64");
            command("wp add home 0 101 -7");
            go("group materials", "build schematic \"test/mixed.schem\" home storage depot", 40000);
            built("mixed", mixed, "test/mixed.schem", 0, 0, 1, -7);
            check("used the table and furnace there", workshopOnly());
            noStorageArea();
        });
        scenario("group without a storage", () -> {
            meadow();
            fill(-14, -5, -14, 14, -1, 14, "stone");
            for (int x = -12; x <= 12; x += 6) {
                server("place feature minecraft:oak " + x + " " + (Y + 1) + " 11");
                server("place feature minecraft:oak " + x + " " + (Y + 1) + " 5");
            }
            server("give @p minecraft:coal 20");
            server("give @p minecraft:dirt 64");
            command("wp add home 0 101 -7");
            go("group without a storage", "build schematic \"test/mixed.schem\" home", 40000);
            built("mixed", mixed, "test/mixed.schem", 0, 0, 1, -7);
        });
        scenario("storage with a workshop out of reach", () -> {
            meadow();
            storageArea();
            for (int z = -1; z <= 1; z += 2) {
                fill(50, 1, z - 1, 52, 2, z + 1, "bedrock");
            }
            server("setblock 51 101 1 minecraft:crafting_table");
            server("setblock 51 101 -1 minecraft:furnace[facing=west]");
            SchematicFiles.Design few = new SchematicFiles.Design().box(0, 0, 0, 2, 0, 2, "oak_slab[type=bottom]").at(1, 1, 1, "glass");
            SchematicFiles.write("test/few.schem", few);
            store(48, 1, 3, 3, "oak_log", 16);
            store(48, 1, 3, 4, "cobblestone", 20);
            store(48, 1, 3, 5, "sand", 2);
            store(48, 1, 3, 6, "coal", 1);
            command("wp add home 0 101 -5");
            go("storage with a workshop out of reach", "build schematic \"test/few.schem\" home storage depot", 6000);
            built("few", few, "test/few.schem", 0, 0, 1, -5);
            // The same for a house, which gets a table next to the site then.
            store(48, 1, 3, 3, "oak_log", 45);
            store(48, 1, 3, 4, "cobblestone", 20);
            store(48, 1, 3, 5, "red_wool", 3);
            command("wp chests depot forget");
            command("wp add home 0 101 5");
            go("storage with a table out of reach", "build starter_home home storage depot", 7000);
            house("with the table out of reach", 0, 1, 5);
            noStorageArea();
        });
        scenario("storage takes what does not fit", () -> {
            meadow();
            storageArea();
            // Solid ground with dirt to dig at some distance from any edge.
            fill(-14, -5, -14, 14, 0, 14, "stone");
            fill(-11, -2, 1, 11, 0, 11, "dirt");
            // There is room for five stacks and it takes seven.
            SchematicFiles.Design block = new SchematicFiles.Design().box(0, 0, 0, 8, 4, 8, "dirt");
            SchematicFiles.write("test/heap.schem", block);
            for (int slot = 5; slot < 36; slot++) {
                server("item replace entity @p container." + slot + " with minecraft:diamond_hoe");
            }
            server("item replace entity @p container.0 with minecraft:iron_shovel");
            context.waitTicks(5);
            command("wp add home 0 101 -8");
            command("build schematic \"test/heap.schem\" home storage depot");
            int most = 0;
            for (int i = 0; i < 40000 && context.computeOnClient(c -> PathwalkerClient.walker.active()); i += 20) {
                context.waitTicks(20);
                if (i % 200 == 0) {
                    most = Math.max(most, stored(48, 1, 3).getOrDefault("dirt", 0) + stored(48, 1, -3).getOrDefault("dirt", 0));
                }
            }
            built("heap", block, "test/heap.schem", 0, 0, 1, -8);
            check("kept dirt in the storage, " + most, most > 64);
            check("made no chests", blocks("chest", -14, 1, -14, 52, 5, 14) == 2 && carried("chest") == 0);
            check("own things are kept", carried("diamond_hoe") == 31);
            noStorageArea();
        });
        scenario("storage for a starter home", () -> {
            meadow();
            storageArea();
            server("setblock 48 101 -3 minecraft:barrel[facing=down]");
            server("setblock 48 102 -3 minecraft:stone");
            // One log is lacking.
            server("place feature minecraft:oak 9 " + (Y + 1) + " 9");
            store(48, 1, 3, 0, "oak_log", 30);
            store(48, 1, 3, 1, "cobblestone", 20);
            store(48, 1, -3, 5, "oak_planks", 40);
            store(48, 1, -3, 6, "red_wool", 5);
            store(48, 1, -3, 7, "diamond", 5);
            command("wp add home 2 101 -3");
            go("storage for a starter home", "build starter_home home storage depot", 7000);
            house("from the storage", 2, 1, -3);
            check("diamonds stay", stored(48, 1, -3).getOrDefault("diamond", 0) == 5);
            check("used the table there", blocks("crafting_table", 40, 1, -6, 52, 5, 6) == 1 && blocks("crafting_table", -14, 1, -14, 52, 5, 14) == 2);
            noStorageArea();
        });
        scenario("storage that is of no use", () -> {
            meadow();
            giveHouse();
            command("wp add home 2 101 -3");
            command("wp add depot 9 101 8");
            command("build starter_home home storage depot");
            check("needs a protected area", !context.computeOnClient(c -> PathwalkerClient.walker.active()));
            check("offers waypoints", suggestions("build starter_home home storage ").contains("depot")
                    && suggestions("build schematic \"a.schem\" home rotate 90 ").contains("storage"));
            command("wp protect depot 3");
            // Nothing is there, and nothing is needed from there.
            go("storage that is not needed", "build starter_home home storage depot", 3000);
            house("without the storage", 2, 1, -3);
            // Empty and out of reach, so it has to be made of what is carried.
            meadow();
            fill(-14, 1, -14, 14, 6, 14, "air");
            server("clear @p");
            server("give @p minecraft:oak_log 41");
            server("give @p minecraft:cobblestone 8");
            server("give @p minecraft:red_wool 3");
            command("wp add home 2 101 -3");
            go("storage that is empty", "build starter_home home storage depot", 6000);
            house("with an empty storage", 2, 1, -3);
            command("wp protect depot off");
            command("wp remove depot");
        });
        scenario("schematic goes on out of chests", () -> {
            meadow();
            SchematicFiles.Design wall = new SchematicFiles.Design().box(0, 0, 0, 9, 1, 2, "bricks").at(4, 1, 1, "glowstone");
            SchematicFiles.write("test/wall.schem", wall);
            // Far enough from the site that it has to come back.
            fill(14, 0, -2, 50, 0, 2, "stone");
            server("setblock 48 101 0 minecraft:chest");
            supply(wall);
            command("wp add home 0 101 -5");
            command("wp protect home 50");
            command("build schematic \"test/wall.schem\" home");
            // It plans first, and how many ticks go by meanwhile depends on the computer.
            for (int i = 0; i < 2000 && blocks("bricks", -14, 1, -14, 14, 4, 14) < 20; i++) {
                context.waitTick();
            }
            command("build stop");
            long before = blocks("bricks", -14, 1, -14, 14, 4, 14);
            check("stopped half way at " + before, before > 5 && before < 55);
            // The rest is in the chest now, and there is only one free slot to carry it in.
            server("clear @p");
            store(48, 1, 0, 0, "bricks", 64);
            store(48, 1, 0, 1, "glowstone", 1);
            for (int i = 0; i < 35; i++) {
                server("item replace entity @p " + (i < 9 ? "hotbar." + i : "inventory." + (i - 9)) + " with minecraft:diamond_hoe");
            }
            go("schematic goes on out of chests", "build schematic \"test/wall.schem\" home", 5000);
            built("wall", wall, "test/wall.schem", 0, 0, 1, -5);
            check("own things stay", carried("diamond_hoe") == 35);
            command("wp protect home off");
            fill(14, 0, -2, 50, 1, 2, "air");
        });
        scenario("schematic goes on where it stopped", () -> {
            meadow();
            SchematicFiles.Design arch = new SchematicFiles.Design().box(0, 0, 0, 1, 7, 1, "bricks").box(7, 0, 0, 8, 7, 1, "bricks")
                    .box(0, 8, 0, 8, 8, 1, "bricks").at(4, 5, 0, "glowstone");
            SchematicFiles.write("test/arch.nbt", arch);
            supply(arch);
            server("give @p minecraft:dirt 64");
            command("wp add home 0 101 -5");
            command("build schematic \"test/arch.nbt\" home");
            for (int i = 0; i < 4000 && blocks("bricks", -14, 1, -14, 14, 14, 14) < 40; i++) {
                context.waitTick();
            }
            command("build stop");
            long before = blocks("bricks", -14, 1, -14, 14, 14, 14);
            check("stopped half way at " + before, before > 10 && before < 82);
            go("schematic goes on", "build schematic \"test/arch.nbt\" home", 9000);
            built("arch", arch, "test/arch.nbt", 0, 0, 1, -5);
            check("no blocks left standing around", blocks("dirt", -14, 1, -14, 14, 14, 14) == 0);
        });

        scenario("schematic without a door", () -> {
            meadow();
            // A closed box with things inside, and one with its own ground that a hill is in the way of.
            SchematicFiles.Design box = new SchematicFiles.Design().box(0, 0, 0, 4, 4, 4, "oak_planks").box(1, 1, 1, 3, 3, 3, "air")
                    .at(2, 1, 2, "crafting_table").at(2, 3, 2, "lantern[hanging=true]").at(1, 2, 2, "wall_torch[facing=east]");
            box.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/box.schem", box);
            fill(-3, 1, -8, 5, 2, -4, "dirt");
            fill(-1, 3, -8, 5, 3, -5, "grass_block");
            server("place feature minecraft:oak 0 " + (Y + 1) + " -2");
            supply(box);
            server("give @p minecraft:dirt 64");
            command("wp add home 0 101 -4");
            go("schematic without a door", "build schematic \"test/box.schem\" home", 12000);
            built("box", box, "test/box.schem", 0, 0, 1, -4);
            check("came out of it", context.computeOnClient(c -> Math.max(Math.abs(c.player.getBlockX()), Math.abs(c.player.getBlockZ() + 4)) > 2));
            check("nothing else inside", blocks("air", -1, 2, -5, 1, 4, -3) == 27 - 3);
        });

        scenario("schematic of loose parts", () -> {
            meadow();
            SchematicFiles.Design parts = new SchematicFiles.Design().at(0, 4, 0, "oak_log[axis=x]").at(3, 3, 0, "oak_stairs[facing=south,half=top]")
                    .at(6, 2, 0, "sand").at(6, 1, 0, "stone").at(0, 3, 1, "observer[facing=up]").at(0, 3, 0, "stone").at(2, 0, 4, "piston[facing=west]")
                    .at(4, 0, 4, "oak_sign[rotation=6]").at(6, 0, 4, "snow[layers=5]").at(0, 1, 6, "end_rod[facing=down]").at(0, 2, 6, "stone")
                    .at(2, 0, 6, "grindstone[face=floor,facing=east]").at(4, 0, 6, "anvil[facing=west]").at(6, 0, 6, "hopper[facing=west]")
                    .at(3, 0, 0, "water").at(4, 0, 0, "rail").at(3, 0, 6, "grass_block").at(1, 0, 6, "cobblestone_wall").at(1, 1, 6, "oak_fence");
            SchematicFiles.write("test/parts.nbt", parts);
            supply(parts);
            server("give @p minecraft:cobblestone 64");
            command("wp add home 0 101 -5");
            go("schematic of loose parts", "build schematic \"test/parts.nbt\" home", 16000);
            parts.blocks.values().removeIf(state -> state.is(Blocks.WATER));
            built("parts", parts, "test/parts.nbt", 0, 0, 1, -5);
            check("no blocks left standing around", blocks("cobblestone", -14, 1, -14, 14, 14, 14) == 0);
        });

        scenario("schematic full of turned blocks", () -> {
            meadow();
            SchematicFiles.Design frame = SchematicFiles.frame();
            SchematicFiles.write("test/frame.schem", frame);
            supply(frame);
            server("give @p minecraft:iron_axe");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:dirt 64");
            command("wp add home 0 101 -2");
            repeats("schematic full of turned blocks", "build schematic \"test/frame.schem\" home", 30000);
            built("frame", frame, "test/frame.schem", 0, 0, 1, -2);
            check("no blocks left standing around", blocks("dirt", -14, 1, -14, 14, 20, 14) == 0);
        });

        scenario("schematic with an unreachable side", () -> {
            meadow();
            // Only someone below it could place it this way, and that is where the ground is.
            SchematicFiles.Design design = new SchematicFiles.Design().at(0, 0, 0, "observer[facing=up]").at(2, 0, 0, "stone");
            SchematicFiles.write("test/observer.nbt", design);
            supply(design);
            command("wp add home 2 101 -4");
            go("schematic with an unreachable side", "build schematic \"test/observer.nbt\" home", 2500);
            check("it is there, another way round", blocks("observer", -14, 1, -14, 14, 14, 14) == 1);
            check("the rest is there", blocks("stone", -14, 1, -14, 14, 14, 14) == 1);
        });

        scenario("schematic refuses", () -> {
            meadow();
            SchematicFiles.write("test/block.nbt", new SchematicFiles.Design().box(0, 0, 0, 2, 2, 2, "stone_bricks"));
            command("wp add home 2 101 -4");
            fill(2, 2, -4, 2, 2, -4, "gold_block");
            go("schematic with something in the way", "build schematic \"test/block.nbt\" home", 100);
            block("it stands", 2, 2, -4, "gold_block");
            check("nothing was built", blocks("stone_bricks", -14, 1, -14, 14, 14, 14) == 0);
        });

        scenario("farm a field", () -> {
            field();
            command("wp add field 6 101 0");
            command("wp protect field 6");
            command("wp add base -9 101 9");
            long wheat = blocks("wheat", 2, 1, -4, 10, 1, 4);
            go("farm a field", "farm field return base", 6000);
            at("farm a field", -9, Y + 1, 9);
            fieldIsBack("the field", wheat);
            check("harvested wheat " + carried("wheat") + ", carrots " + carried("carrot") + ", potatoes " + carried("potato") + ", beetroots "
                    + carried("beetroot"), carried("wheat") == wheat - 9 && carried("carrot") >= 18 && carried("potato") >= 18 && carried("beetroot") == 9);
            check("nothing is left on the ground, " + dropped(), dropped() == 0);
            go("nothing is ripe yet", "farm field", 1000);
            check("stays where it is", blocks("wheat", 2, 1, -4, 10, 1, 4) == wheat);
            command("wp remove field");
            command("wp remove base");
            server("gamerule minecraft:random_tick_speed 3");
        });

        scenario("farm a fenced field from within a radius", () -> {
            field();
            fill(1, 1, -5, 11, 1, -5, "oak_fence");
            fill(1, 1, 5, 11, 1, 5, "oak_fence");
            fill(1, 1, -5, 1, 1, 5, "oak_fence");
            fill(11, 1, -5, 11, 1, 5, "oak_fence");
            fill(1, 1, 0, 1, 1, 0, "oak_fence_gate[facing=east]");
            command("wp add field 6 101 0");
            server("give @p minecraft:diamond_hoe[enchantments={\"minecraft:fortune\":3}]");
            // Outside of the radius.
            fill(-9, 0, -9, -9, 0, -9, "farmland[moisture=7]");
            fill(-9, 1, -9, -9, 1, -9, "wheat[age=7]");
            long fences = blocks("oak_fence", 1, 1, -5, 11, 1, 5), wheat = blocks("wheat", 2, 1, -4, 10, 1, 4);
            go("farm a fenced field", "farm field 5", 6000);
            fieldIsBack("the fenced field", wheat);
            check("the fence is still there", blocks("oak_fence", 1, 1, -5, 11, 1, 5) == fences);
            check("the hoe is not worn", context.computeOnClient(c -> c.player.getInventory().getNonEquipmentItems().stream()
                    .anyMatch(s -> s.is(Items.DIAMOND_HOE) && s.getDamageValue() == 0)));
            check("fortune gave more carrots, " + carried("carrot"), carried("carrot") > 45);
            block("the wheat outside is still there", -9, 1, -9, "wheat}[age=7");
            command("wp remove field");
            server("gamerule minecraft:random_tick_speed 3");
        });

        scenario("farm all other kinds", () -> {
            server("gamerule minecraft:random_tick_speed 0");
            fill(-10, 0, -10, -6, 0, -8, "soul_sand");
            fill(-10, 1, -10, -6, 1, -8, "nether_wart[age=3]");
            fill(-10, 1, 6, -10, 4, 6, "jungle_log");
            fill(-9, 2, 6, -9, 4, 6, "cocoa[age=2,facing=west]");
            fill(-10, 2, 5, -10, 3, 5, "cocoa[age=2,facing=south]");
            fill(-10, 4, 5, -10, 4, 5, "cocoa[age=1,facing=south]");
            fill(0, 0, 8, 4, 0, 8, "grass_block");
            fill(0, 1, 8, 4, 1, 8, "sweet_berry_bush[age=3]");
            fill(8, 4, 8, 10, 4, 10, "stone");
            fill(8, 3, 8, 10, 3, 10, "cave_vines[berries=true]");
            fill(8, 0, -10, 12, 0, -10, "water");
            fill(8, 0, -9, 12, 0, -9, "sand");
            fill(8, 1, -9, 12, 3, -9, "sugar_cane");
            fill(-2, 0, -10, 2, 0, -9, "farmland[moisture=7]");
            fill(-2, 1, -9, -2, 1, -9, "melon");
            fill(-2, 1, -10, -2, 1, -10, "attached_melon_stem[facing=south]");
            fill(1, 1, -9, 1, 1, -9, "pumpkin");
            fill(1, 1, -10, 1, 1, -10, "attached_pumpkin_stem[facing=south]");
            fill(12, 1, 2, 12, 1, 2, "pumpkin");
            fill(2, 1, -10, 2, 1, -10, "torchflower");
            command("wp add farm 0 101 0");
            go("farm all other kinds", "farm farm", 9000);
            context.waitTicks(10);
            check("nether wart is planted again, " + carried("nether_wart"), blocks("nether_wart", -10, 1, -10, -6, 1, -8) == 15 && carried("nether_wart") >= 15);
            block("nether wart is young", -8, 1, -9, "nether_wart}[age=0");
            check("cocoa is planted again, " + carried("cocoa_beans"), blocks("cocoa", -10, 2, 5, -9, 4, 6) == 6 && carried("cocoa_beans") >= 10);
            block("unripe cocoa stays", -10, 4, 5, "cocoa}[age=1");
            block("berries are picked", 2, 1, 8, "sweet_berry_bush}[age=1");
            check("berries, " + carried("sweet_berries") + " and " + carried("glow_berries"), carried("sweet_berries") >= 10 && carried("glow_berries") == 9);
            check("sugar cane grows again, " + carried("sugar_cane"), blocks("sugar_cane", 8, 1, -9, 12, 3, -9) == 5 && carried("sugar_cane") == 10);
            check("melon and pumpkin", carried("melon_slice") >= 3 && carried("pumpkin") == 1);
            check("stems stay", blocks("melon_stem", -2, 1, -10, -2, 1, -10) == 1 && blocks("pumpkin_stem", 1, 1, -10, 1, 1, -10) == 1);
            block("the pumpkin without a stem stays", 12, 1, 2, "pumpkin}");
            block("the torchflower stays", 2, 1, -10, "torchflower}");
            command("wp remove farm");
            server("gamerule minecraft:random_tick_speed 3");
        });

        scenario("farm with a full inventory", () -> {
            field();
            for (int i = 0; i < 35; i++) {
                server("give @p minecraft:bedrock 64");
            }
            command("wp add field 6 101 0");
            long wheat = blocks("wheat", 2, 1, -4, 10, 1, 4);
            go("farm with a full inventory", "farm field", 4000);
            check("still has the bedrock", carried("bedrock") == 35 * 64);
            check("nothing is left on the ground, " + dropped(), dropped() == 0);
            check("left the wheat or planted it again", blocks("wheat", 2, 1, -4, 10, 1, 4) == wheat);
            check("farmland is whole", blocks("farmland", 2, 0, -4, 10, 0, 4) == 80);
            command("wp remove field");
            server("gamerule minecraft:random_tick_speed 3");
        });

        scenario("farm where there is nothing", () -> {
            command("wp add field 6 101 0");
            go("farm where there is nothing", "farm field", 500);
            command("farm nowhere");
            check("needs a waypoint", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            command("goto protect add wheat");
            field();
            long wheat = blocks("wheat", 2, 1, -4, 10, 1, 4);
            go("farm without the wheat", "farm field", 4000);
            check("wheat is on the list to keep, " + carried("wheat") + " " + carried("carrot") + " " + blocks("wheat", 2, 1, -4, 10, 1, 4) + " " + wheat, carried("wheat") == 0 && carried("carrot") > 0 && blocks("wheat", 2, 1, -4, 10, 1, 4) == wheat);
            command("goto protect remove wheat");
            command("wp remove field");
            server("gamerule minecraft:random_tick_speed 3");
        });

        scenario("farm on both sides of a channel", () -> {
            server("gamerule minecraft:random_tick_speed 0");
            server("kill @e[type=item]");
            fill(-4, 0, 3, 4, 0, 11, "farmland[moisture=7]");
            fill(0, 0, 3, 0, 0, 11, "water");
            fill(-4, 1, 3, 4, 1, 11, "potatoes[age=7]");
            fill(0, 1, 3, 0, 1, 11, "air");
            fill(-5, 1, 2, 5, 2, 2, "bedrock");
            fill(-5, 1, 12, 5, 2, 12, "bedrock");
            fill(5, 1, 2, 5, 2, 12, "bedrock");
            for (int i = 0; i < 6; i++) {
                go("cross the channel", "goto pos " + (i % 2 == 0 ? 3 : -3) + " 101 " + (4 + i), 300);
            }
            context.waitTicks(5);
            check("farmland is whole after crossing the channel, " + blocks("farmland", -4, 0, 3, 4, 0, 11), blocks("farmland", -4, 0, 3, 4, 0, 11) == 72);
            command("wp add field 0 101 -5");
            go("farm on both sides of a channel", "farm field", 6000);
            context.waitTicks(10);
            check("lands gently on the field while farming, from " + hardestOnField, hardestOnField < 0.5);
            check("farmland on both sides is whole, " + blocks("farmland", -4, 0, 3, 4, 0, 11), blocks("farmland", -4, 0, 3, 4, 0, 11) == 72);
            check("potatoes are planted again, " + blocks("potatoes", -4, 1, 3, 4, 1, 11), blocks("potatoes", -4, 1, 3, 4, 1, 11) == 72);
            server("summon item 0.93 101 8.7 {Item:{id:\"minecraft:stick\",count:1}}");
            server("tp @p -2.5 101 -6.5");
            context.waitTicks(10);
            command("wp add edge 1 101 8");
            fill(3, 1, 8, 3, 1, 8, "potatoes[age=7]");
            fill(1, 1, 8, 1, 1, 8, "potatoes[age=7]");
            go("pick up from the edge of the channel", "farm edge 3", 2000);
            check("picked up what lay on the edge", carried("stick") == 1);
            command("wp remove edge");
            check("nothing is left in the channel, " + dropped(), dropped() == 0);
            command("wp remove field");
            server("gamerule minecraft:random_tick_speed 3");
        });

        for (String engine : List.of(Config.BARITONE, Config.CLASSIC)) {
            scenario("gets out of a channel without ruining the field, " + engine, () -> {
                fill(-4, 0, 3, 4, 0, 11, "farmland[moisture=7]");
                fill(0, 0, 3, 0, 0, 11, "water");
                command("goto set engine " + engine);
                try {
                    for (int i = 0; i < 6; i++) {
                        server("tp @p 0.5 100.3 " + (4 + i) + ".5");
                        context.waitTicks(10);
                        go("gets out of a channel, " + engine, "goto pos " + (i % 2 == 0 ? 3 : -3) + " 101 " + (4 + i), 300);
                        check("lands gently on the field, " + engine + ", from " + hardestOnField, hardestOnField < 0.5);
                    }
                } finally {
                    command("goto set engine baritone");
                    fill(-4, 0, 3, 4, 0, 11, "bedrock");
                }
            });

            scenario("goes round a field further down, " + engine, () -> {
                fill(-6, 1, -5, 0, 1, 5, "stone");
                fill(1, 0, -3, 6, 0, 3, "farmland[moisture=7]");
                server("tp @p -2.5 102 0.5");
                command("goto set engine " + engine);
                try {
                    go("goes round a field further down, " + engine, "goto pos 8 101 0", 400);
                    at("goes round a field further down, " + engine, 8, Y + 1, 0);
                    check("doesn't jump down on the field, " + hardestOnField, hardestOnField < 0.5);
                } finally {
                    command("goto set engine baritone");
                    fill(1, 0, -3, 6, 0, 3, "bedrock");
                }
            });
        }

        scenario("farm from far away", () -> {
            field();
            command("wp add field 6 101 0");
            int view = context.computeOnClient(c -> c.options.renderDistance().get());
            context.runOnClient(c -> c.options.renderDistance().set(5));
            for (int x = 15; x < 160; x += 50) {
                fill(x, 0, -2, x + 49, 0, 2, "bedrock");
                fill(x, 1, -2, x + 49, 3, 2, "air");
                server("tp @p " + (x + 45) + " 101 0.5");
                context.waitTicks(40);
            }
            check("the field is out of sight", context.computeOnClient(c -> c.level.getChunkSource().getChunkNow(0, 0) == null));
            command("wp add here");
            go("farm from far away", "farm field return here", 6000);
            check("is back where it started", context.computeOnClient(c -> c.player.getX()) > 155 && carried("wheat") == 27);
            context.runOnClient(c -> c.options.renderDistance().set(view));
            server("tp @p 0.5 101 0.5");
            context.waitTicks(60);
            fieldIsBack("the far field", 36);
            fill(15, 0, -2, 164, 3, 2, "air");
            command("wp remove field");
            command("wp remove here");
            server("gamerule minecraft:random_tick_speed 3");
        });

        scenario("walk over a field", () -> {
            field();
            fill(2, 1, -5, 10, 3, -5, "bedrock");
            fill(2, 1, 5, 10, 3, 5, "bedrock");
            fill(11, 1, -14, 11, 3, -5, "bedrock");
            fill(1, 1, -14, 1, 3, -5, "bedrock");
            fill(1, 1, 5, 1, 3, 14, "bedrock");
            fill(11, 1, 5, 11, 3, 14, "bedrock");
            for (int i = 0; i < 3; i++) {
                go("walk over a field", "goto pos 13 101 " + (i - 1), 400);
                go("walk back over a field", "goto pos -3 101 " + (1 - i), 400);
            }
            check("farmland is whole, " + blocks("farmland", 2, 0, -4, 10, 0, 4), blocks("farmland", 2, 0, -4, 10, 0, 4) == 80);
            server("gamerule minecraft:random_tick_speed 3");
        });

        scenario("fish in a pond", () -> {
            fill(6, -3, -14, 14, 0, 14, "water");
            server("give @p minecraft:dirt 9");
            server("item replace entity @p inventory.5 with minecraft:fishing_rod");
            command("wp add base 0 101 -9");
            int before = items();
            go("fish in a pond", "fish 6 return base", 9000);
            at("fish in a pond", 0, Y + 1, -9);
            check("caught six, but " + (items() - before), items() - before >= 6);
            command("wp remove base");
        });

        scenario("fish in a small pool below a roof", () -> {
            fill(-14, 4, -14, 14, 4, 14, "stone");
            fill(-3, 1, -7, 3, 3, -7, "stone");
            fill(4, 0, 3, 5, 0, 5, "water");
            server("give @p minecraft:fishing_rod");
            int before = items();
            go("fish in a small pool", "fish 2", 9000);
            check("caught two, but " + (items() - before), items() - before >= 2);
        });

        scenario("fish behind the inventory", () -> {
            fill(6, -3, -14, 14, 0, 14, "water");
            server("give @p minecraft:fishing_rod");
            behind(() -> new InventoryScreen(Minecraft.getInstance().player));
            int before = items();
            go("fish behind the inventory", "fish 2", 5000);
            check("caught two behind the inventory, but " + (items() - before), items() - before >= 2);
            context.setScreen(() -> null);
        });

        scenario("fish until something runs out", () -> {
            fill(6, -3, -14, 14, 0, 14, "water");
            server("give @p minecraft:fishing_rod[damage=62]");
            server("give @p minecraft:fishing_rod[damage=60,custom_name=\"Old Faithful\"]");
            int before = items();
            go("fish until the rod breaks", "fish", 5000);
            check("the plain rod is gone and the other one is not", carried("fishing_rod") >= 1);
            check("caught two before it broke, but " + (items() + 1 - before), items() + 1 - before >= 2);
            server("clear @p");
            server("give @p minecraft:fishing_rod");
            for (int i = 0; i < 35; i++) {
                server("give @p minecraft:dirt 64");
            }
            go("fish until the inventory is full", "fish", 5000);
            check("still has the dirt", carried("dirt") == 35 * 64);
        });

        scenario("no fishing without a rod", () -> {
            command("fish");
            check("needs a rod", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
        });

        for (String mob : List.of("zombie", "skeleton", "creeper", "spider", "drowned")) {
            scenario("fish and fight a " + mob, () -> {
                night();
                fill(6, -3, -13, 13, 0, 13, "water");
                server("give @p minecraft:fishing_rod");
                server("give @p minecraft:iron_sword");
                server("item replace entity @p armor.chest with minecraft:iron_chestplate");
                String more = mob.equals("skeleton") ? " {equipment:{mainhand:{id:\"minecraft:bow\"}}}" : "";
                server("summon minecraft:" + mob + " -10 101 6" + more);
                server("summon minecraft:" + mob + " -10 101 -6" + more);
                server("summon minecraft:cow -3 101 3");
                int before = items();
                fight("fish and fight a " + mob, "fish 4", 9000);
                check("no " + mob + " is left", mobs(mob) == 0);
                check("the cow lives", mobs("cow") == 1);
                check("caught four with a " + mob + ", but " + (items() - before), items() - before >= 4);
            });
        }

        scenario("fish without a sword", () -> {
            night();
            fill(6, -3, -13, 13, 0, 13, "water");
            server("give @p minecraft:fishing_rod");
            server("item replace entity @p armor.chest with minecraft:iron_chestplate");
            server("summon minecraft:zombie -10 101 6 {IsBaby:0b}");
            fight("fish without a sword", "fish 3", 9000);
            check("no zombie is left", mobs("zombie") == 0);
        });

        scenario("fish and leave the calm alone", () -> {
            night();
            fill(6, -3, -13, 13, 0, 13, "water");
            server("give @p minecraft:fishing_rod");
            server("give @p minecraft:iron_sword");
            server("summon minecraft:zombified_piglin -3 101 3 {IsBaby:0b}");
            server("summon minecraft:villager -3 101 -3");
            server("summon minecraft:wolf -4 101 0");
            go("fish and leave the calm alone", "fish 3", 9000);
            check("nobody was harmed", mobs("zombified_piglin") == 1 && mobs("villager") == 1 && mobs("wolf") == 1);
        });

        scenario("hunt cows and return", () -> {
            meadow();
            pen();
            server("give @p minecraft:wooden_sword");
            server("give @p minecraft:iron_sword");
            server("summon minecraft:cow 8 101 2");
            server("summon minecraft:cow 9 101 -6");
            server("summon minecraft:cow -9 101 8");
            server("summon minecraft:cow 4 101 4 {Age:-20000}");
            server("summon minecraft:cow 4 101 -4 {CustomName:\"Bessie\"}");
            command("wp add base 0 101 -9");
            go("hunt cows", "hunt cow 2 return base", 1500);
            at("hunt cows", 0, Y + 1, -9);
            check("one cow, the calf and Bessie are left", mobs("cow") == 3);
            check("picked up beef", carried("beef") >= 2);
            check("used the better sword", context.computeOnClient(c ->
                    c.player.getInventory().getSelectedItem().getItem().toString().contains("iron_sword")));
        });

        scenario("hunt more than there are", () -> {
            meadow();
            pen();
            command("goto set range 40");
            server("summon minecraft:chicken 8 101 2");
            server("summon minecraft:chicken 9 101 -6");
            // Fenced in, or it may wander out of the protected area.
            fill(-12, 1, -12, -8, 1, -8, "oak_fence");
            fill(-11, 1, -11, -9, 1, -9, "air");
            server("summon minecraft:chicken -10 101 -10");
            command("wp add yard -10 101 -10");
            command("wp protect yard 2");
            command("wp add base 0 101 -9");
            go("hunt chickens", "hunt chicken 5 return base", 2500);
            at("hunt chickens", 0, Y + 1, -9);
            check("the one in the protected area lives", mobs("chicken") == 1);
            command("wp remove yard");
            command("goto set range unlimited");
        });

        scenario("hunt zombies", () -> {
            night();
            server("give @p minecraft:stone_sword");
            for (int i = 0; i < 5; i++) {
                server("summon minecraft:zombie 10 101 " + (i * 5 - 10) + " {IsBaby:0b}");
            }
            fight("hunt zombies", "hunt zombie 5", 2000);
            check("no zombies are left", mobs("zombie") == 0);
        });

        scenario("hunt creepers", () -> {
            night();
            server("give @p minecraft:stone_sword");
            server("summon minecraft:creeper 10 101 3");
            server("summon minecraft:creeper 8 101 -9");
            server("summon minecraft:creeper -9 101 6");
            int before = killed(EntityTypes.CREEPER);
            fight("hunt creepers", "hunt creeper 3", 2000);
            check("no creepers are left", mobs("creeper") == 0);
            int killed = killed(EntityTypes.CREEPER) - before;
            // How many blow up is a matter of luck when they come together.
            PathwalkerClient.LOGGER.info("SCENARIO hunt creepers killed {} of 3", killed);
        });

        scenario("hunt skeletons", () -> {
            night();
            server("give @p minecraft:iron_sword");
            server("item replace entity @p armor.chest with minecraft:iron_chestplate");
            server("summon minecraft:skeleton 10 101 3 {equipment:{mainhand:{id:\"minecraft:bow\"}}}");
            server("summon minecraft:skeleton 8 101 -9 {equipment:{mainhand:{id:\"minecraft:bow\"}}}");
            fight("hunt skeletons", "hunt skeleton 2", 2000);
            check("no skeletons are left", mobs("skeleton") == 0);
        });

        scenario("hunt refuses", () -> {
            go("hunt zombies in peaceful", "hunt zombie 1", 20);
            check("nothing started", lastTicks == 0);
            go("hunt a boat", "hunt oak_boat 1", 20);
            check("a boat is no mob", lastTicks == 0);
        });

        scenario("craft can be stopped", () -> {
            fill(2, 1, 0, 2, 1, 0, "crafting_table");
            // Whole stacks go in at once, so it takes a lot to still be at it after a moment.
            server("give @p minecraft:stick 1280");
            context.waitTicks(5);
            command("craft ladder 540");
            context.waitFor(c -> c.player.getInventory().countItem(net.minecraft.world.item.Items.LADDER) > 0, 400);
            photo("crafting");
            context.runOnClient(c -> c.player.closeContainer());
            context.waitTicks(10);
            check("closing the table stops it", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            // What lay on the table comes back a moment later.
            context.waitTicks(40);
            int ladders = carried("ladder"), sticks = carried("stick");
            check("nothing lost, " + ladders + " ladders and " + sticks + " sticks",
                    ladders > 0 && ladders < 540 && ladders / 3 * 7 + sticks == 1280);
        });

        scenario("craft with a full inventory", () -> {
            fill(2, 1, 0, 2, 1, 0, "crafting_table");
            server("give @p minecraft:stick 8");
            server("give @p minecraft:dirt 2240");
            go("craft with a full inventory", "craft ladder", 300);
            context.waitTicks(10);
            check("sticks are back, " + carried("stick") + " and " + carried("ladder") + " ladders",
                    carried("ladder") == 0 && carried("stick") == 8);
        });

        scenario("craft recipes for servers", () -> {
            int[] sizes = context.computeOnClient(c -> new int[] {Recipes.builtIn(c.level).size(),
                    c.getSingleplayerServer().getRecipeManager().getRecipes().size()});
            check("read " + sizes[0] + " of " + sizes[1] + " recipes from the game", sizes[0] > 1000 && sizes[0] == sizes[1]);
        });

        // A name that Minecraft uses too would run, but only show the game's own arguments.
        scenario("bridge over a gap", () -> {
            fill(3, -12, -14, 9, 0, 14, "air");
            server("give @p minecraft:cobblestone 10");
            go("bridge over a gap", "goto pos 12 101 0", 900);
            at("bridge over a gap", 12, Y + 1, 0);
            int left = carried("cobblestone");
            check("placed some, " + left + " left", left < 10 && left == 10 - blocks("cobblestone", 3, 0, -14, 9, 0, 14));
        });

        scenario("bridge without blocks", () -> {
            fill(3, -12, -14, 9, 0, 14, "air");
            server("give @p minecraft:oak_planks 20");
            go("no bridge from planks", "goto pos 12 101 0", 900);
            check("stayed on this side", context.computeOnClient(c -> c.player.getX() < 4 && c.player.getY() > Y));
            check("planks are kept", carried("oak_planks") == 20);
            command("goto place add oak_planks");
            go("bridge from planks", "goto pos 12 101 0", 900);
            at("bridge from planks", 12, Y + 1, 0);
            command("goto place remove oak_planks");
            check("the list is as before", context.computeOnClient(c -> PathwalkerClient.config.placeableBlocks.equals(Config.PLACEABLE)));
            command("goto place add sand");
            check("sand is refused", context.computeOnClient(c -> PathwalkerClient.config.placeableBlocks.equals(Config.PLACEABLE)));
        });

        scenario("placing off and protected", () -> {
            fill(3, -12, -14, 9, 0, 14, "air");
            server("give @p minecraft:dirt 20");
            command("goto set placing false");
            go("placing off", "goto pos 12 101 0", 900);
            check("no dirt used when off", carried("dirt") == 20);
            command("goto set placing true");
            command("wp add gap 6 101 0");
            command("wp protect gap 3 40");
            go("no placing in a protected area", "goto pos 12 101 0", 900);
            check("no dirt used there", carried("dirt") == 20);
            command("wp remove gap");
        });

        scenario("bridge around corners", () -> {
            // The stone first, so that the player never stands on nothing while the server is busy.
            fill(-1, 0, -1, 1, 0, 1, "stone");
            fill(9, 0, 9, 11, 0, 11, "stone");
            fill(-14, -12, -14, 14, 0, 14, "air replace minecraft:bedrock");
            server("give @p minecraft:dirt 64");
            go("bridge around corners", "goto pos 10 101 10", 1500);
            at("bridge around corners", 10, Y + 1, 10);
        });

        scenario("pillar up", () -> {
            fill(5, 1, -2, 9, 7, 2, "bedrock");
            server("give @p minecraft:dirt 20");
            go("pillar up", "goto pos 7 108 0", 900);
            at("pillar up", 7, Y + 8, 0);
            check("placed at most seven", carried("dirt") >= 13);
        });

        scenario("pillar up through a roof", () -> {
            fill(-3, 1, -3, 3, 8, 3, "stone");
            fill(-1, 1, -1, 1, 2, 1, "air");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:dirt 20");
            go("pillar up through a roof", "goto pos 0 109 0", 1500);
            at("pillar up through a roof", 0, Y + 9, 0);
        });

        scenario("cost of breaking", () -> {
            // Through one block of stone, or 20 blocks round it.
            fill(5, 1, -10, 5, 4, 14, "stone");
            server("give @p minecraft:iron_pickaxe");
            command("goto set breakcost 30");
            go("round the wall", "goto pos 9 101 0", 600);
            check("the wall is whole", blocks("stone", 5, 1, -10, 5, 4, 14) == 100);
            command("goto set breakcost 1");
            go("through the wall", "goto pos 0 101 0", 600);
            check("the wall has a hole", blocks("stone", 5, 1, -10, 5, 4, 14) == 98);
        });

        scenario("cost of a worn tool", () -> {
            fill(5, 1, -6, 5, 4, 14, "stone");
            server("give @p minecraft:iron_pickaxe[damage=235]");
            go("round with a worn pickaxe", "goto pos 9 101 0", 600);
            check("the wall is spared", blocks("stone", 5, 1, -6, 5, 4, 14) == 84);
            command("goto set wearcost false");
            go("through with a worn pickaxe", "goto pos 0 101 0", 600);
            check("the wall has a hole now", blocks("stone", 5, 1, -6, 5, 4, 14) == 82);
            command("goto set wearcost true");
        });

        scenario("torches while mining", () -> {
            server("time set midnight");
            fill(-14, 1, -4, 14, 9, 4, "stone");
            fill(-13, 1, -1, 12, 2, 1, "air");
            fill(13, 1, 0, 13, 1, 0, "iron_ore");
            fill(-13, 1, -2, -13, 1, -2, "iron_ore");
            fill(0, 1, 2, 0, 1, 2, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:torch 16");
            context.waitTicks(20);
            check("it is dark", context.computeOnClient(c -> Torches.isDark(c.level, c.player.blockPosition())));
            go("mine in the dark", "mine iron_ore 3", 900);
            long torches = blocks("torch", -14, 1, -4, 14, 9, 4);
            check("placed " + torches + " torches", torches == 3 && carried("torch") == 13 && carried("raw_iron") == 3);
            command("goto set torches false");
            fill(-13, 1, -1, 12, 2, 1, "air");
            fill(0, 1, 2, 0, 1, 2, "iron_ore");
            context.waitTicks(20);
            go("mine in the dark without torches", "mine iron_ore 4", 900);
            check("no torches when off", blocks("torch", -14, 1, -4, 14, 9, 4) == 0);
            command("goto set torches true");
        });

        scenario("no torches in the light", () -> {
            fill(4, 1, 0, 4, 1, 0, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:torch 16");
            go("mine in the light", "mine iron_ore 1", 300);
            check("all torches are left", carried("torch") == 16);
        });

        scenario("guard", () -> {
            night();
            server("give @p minecraft:apple");
            server("give @p minecraft:iron_sword");
            context.runOnClient(c -> c.player.getInventory().setSelectedSlot(0));
            int before = killed(EntityTypes.ZOMBIE);
            server("summon minecraft:zombie 6 101 0");
            context.waitTicks(200);
            check("nothing is hit when off", mobs("zombie") == 1 && killed(EntityTypes.ZOMBIE) == before);
            command("guard on");
            for (int i = 0; i < 400 && mobs("zombie") > 0; i++) {
                context.waitTick();
            }
            // The count comes from the server, which can be a moment behind on a busy computer.
            for (int i = 0; i < 100 && killed(EntityTypes.ZOMBIE) == before; i++) {
                context.waitTick();
            }
            check("the guard kills it", killed(EntityTypes.ZOMBIE) == before + 1);
            context.waitTicks(30);
            check("the apple is back in hand", context.computeOnClient(c -> c.player.getInventory().getSelectedSlot() == 0));
            server("summon minecraft:zombified_piglin 1 101 1 {NoAI:1b}");
            server("summon minecraft:cow 0 101 2 {NoAI:1b}");
            server("summon minecraft:zombie 1 101 -1 {NoAI:1b,CustomName:'Bob'}");
            context.waitTicks(60);
            check("peaceful ones are left alone", mobs("zombified_piglin") == 1 && mobs("cow") == 1 && mobs("zombie") == 1
                    && context.computeOnClient(c -> c.player.getInventory().getSelectedSlot() == 0));
            server("kill @e[type=!minecraft:player]");
            server("effect give @p minecraft:instant_health 1 5");
            server("summon minecraft:zombie 6 101 0");
            run("walk with the guard", "goto pos 10 101 0", 900);
            at("walk with the guard", 10, Y + 1, 0);
            // It may have been left behind for a moment, and the server can lag behind on a busy computer.
            for (int i = 0; i < 2000 && mobs("zombie") > 0; i++) {
                context.waitTick();
            }
            check("killed on the way, " + mobs("zombie") + " left " + zombies() + ", killed " + (killed(EntityTypes.ZOMBIE) - before), killed(EntityTypes.ZOMBIE) == before + 2);
            command("guard off");
        });

        scenario("suggested commands", () -> {
            // With cheats on, the game offers all of its own commands as well.
            check("cheats are on", !suggestions("gamemode ").isEmpty());
            CommandDispatcher<CommandSourceStack> game = new CommandDispatcher<>();
            Commands.registerVanillaCommands(game, Commands.CommandSelection.ALL, Commands.createValidationContext());
            List<String> builtIn = game.getRoot().getChildren().stream().map(node -> node.getName()).toList();
            check("none of the " + builtIn.size() + " built-in commands has the same name",
                    builtIn.contains("waypoint") && List.of("goto", "mine", "wp", "craft", "build", "hunt", "guard", "putaway", "sortchests", "transferstorage", "fish", "farm", "expose", "procedure", "pause",
                            "resume").stream().noneMatch(builtIn::contains));
            for (String[] c : new String[][] {{"goto", "block", "waypoint"}, {"goto protect", "add"}, {"goto place", "add", "list"}, {"guard", "on", "off", "radius"},
                    {"mine", "stop", "minecraft:stone"}, {"craft", "stop", "minecraft:ladder"},
                    {"build", "stop", "starter_home", "schematic", "schematics", "materials"}, {"hunt", "stop", "minecraft:zombie"}, {"wp", "add", "remove", "list", "protect"}}) {
                List<String> offered = suggestions(c[0] + " ");
                check(c[0] + " offers its arguments " + offered.stream().limit(9).toList(),
                        offered.containsAll(List.of(c).subList(1, c.length)));
            }
            command("wp add camp 8 101 -8");
            check("protect offers waypoints", suggestions("wp protect ").contains("camp")
                    && suggestions("wp protect camp ").contains("off"));
            check("mine offers waypoints", suggestions("mine stone 3 return ").contains("camp"));
            check("hunt offers waypoints", suggestions("hunt cow 3 return ").contains("camp"));
            check("craft offers sets " + suggestions("craft iron_ar"), suggestions("craft iron_ar").contains("minecraft:iron_armor"));
            check("craft offers an amount, a waypoint and more items", suggestions("craft ladder ").containsAll(List.of("16", "camp"))
                    && suggestions("craft ladder 9 ").contains("camp") && suggestions("craft ladder 9 tor").contains("minecraft:torch")
                    && !suggestions("craft ladder 9 ").contains("16"));
            check("hunt leaves out what is not a mob", !suggestions("hunt ").contains("minecraft:arrow"));
            command("wp remove camp");
        });

        scenario("protected area", () -> {
            server("give @p minecraft:diamond_pickaxe");
            command("wp add house 5 101 0");
            command("wp protect house 2 4");
            wall("stone");
            go("dig around the area", "goto pos 9 101 0", 600);
            at("dug around the area", 9, Y + 1, 0);
            check("the wall in the area stands", blocks("stone", 5, 1, -4, 5, 14, 4) == 9 * 14);
            check("the wall was dug outside it", blocks("stone", 5, 1, -14, 5, 14, 14) < 29 * 14);
            check("saved", context.computeOnClient(c -> Waypoints.load().here(c).get("house").protects(3, -4)
                    && !Waypoints.load().here(c).get("house").protects(2, 0)));

            command("wp protect house 40");
            wall("stone");
            go("walled in by the area", "goto pos 0 101 0", 300);
            check("a whole wall stands", blocks("stone", 5, 1, -14, 5, 14, 14) == 29 * 14
                    && context.computeOnClient(c -> c.player.getX() > 5));
            command("wp protect house off");
            go("dig with the area off", "goto pos 0 101 0", 300);
            at("dug with the area off", 0, Y + 1, 0);
            command("wp remove house");
        });

        scenario("mine around a protected area", () -> {
            command("goto set range 40");
            server("give @p minecraft:diamond_pickaxe");
            fill(3, 1, 0, 6, 1, 0, "diamond_ore");
            fill(-6, 1, 5, -6, 1, 5, "diamond_ore");
            command("wp add house 4 101 0");
            command("wp protect house 1 3");
            context.waitTicks(5);
            go("mine 5 with 2 outside", "mine diamond_ore 5 return house", 900);
            check("only the two outside are mined", carried("diamond") == 2);
            check("ore in the area stands", blocks("diamond_ore", 3, 1, 0, 5, 1, 0) == 3);
            command("wp remove house");
            command("goto set range unlimited");
        });

        scenario("waypoints", () -> {
            command("wp add camp 8 101 -8");
            go("to a waypoint", "goto waypoint camp", 300);
            at("at the waypoint", 8, Y + 1, -8);
            command("wp add camp");
            check("saved with the world", context.computeOnClient(c ->
                    Waypoints.load().here(c).get("camp").toString().equals("8 101 -8")));
            command("wp remove camp");
            check("removed", context.computeOnClient(c -> !Waypoints.load().here(c).containsKey("camp")));
        });

        scenario("stop mining", () -> {
            fill(8, 1, -8, 12, 3, 8, "obsidian");
            server("give @p minecraft:diamond_pickaxe");
            context.waitTicks(5);
            command("mine obsidian 5");
            context.waitTicks(80);
            check("is mining", context.computeOnClient(c -> PathwalkerClient.walker.active()));
            command("mine stop");
            context.waitTicks(3);
            check("mining stops", context.computeOnClient(c -> !PathwalkerClient.walker.active()
                    && !c.options.keyAttack.isDown()));
        });

        scenario("stop", () -> {
            command("goto pos 12 101 0");
            context.waitTicks(12);
            check("is walking", context.computeOnClient(c -> PathwalkerClient.walker.active()));
            command("goto stop");
            context.waitTicks(20);
            double x = context.computeOnClient(c -> c.player.getX());
            context.waitTicks(10);
            check("stop hands back control", context.computeOnClient(c -> !PathwalkerClient.walker.active()
                    && !c.options.keyUp.isDown() && !c.options.keySprint.isDown() && Math.abs(c.player.getX() - x) < 0.05));
            check("stopped early", x < 11);
        });
    }

    /** Use -Pscenario=name to run only the scenarios whose name contains it, or !name for all others. */
    /** Everything, names that contain a text or don't (!text), or one part of all but the terrain (2/3). */
    private static boolean selected(String name) {
        if (ONLY.matches("\\d+/\\d+")) {
            String[] part = ONLY.split("/");
            int parts = Integer.parseInt(part[1]);
            return !name.contains("terrain") && Math.floorMod(name.hashCode(), parts) == Integer.parseInt(part[0]) - 1;
        }
        return ONLY.startsWith("!") ? !name.contains(ONLY.substring(1))
                : Arrays.stream(ONLY.split(",", -1)).anyMatch(name::contains);
    }

    /** Runs one scenario on a clean arena. */
    private void scenario(String name, Runnable body) {
        // Some things only go wrong now and then.
        for (int i = selected(name) ? Integer.getInteger("pathwalker.repeat", 1) : 0; i > 0; i--) {
            if (context.computeOnClient(c -> c.player.isDeadOrDying())) {
                // What killed the player has been reported, and shouldn't fail the others.
                context.runOnClient(c -> c.player.respawn());
                context.waitTicks(20);
            }
            arena();
            try {
                body.run();
            } catch (RuntimeException e) {
                // The other scenarios can still tell something.
                PathwalkerClient.LOGGER.error("SCENARIO {} broke off", name, e);
                check(name + " ran to its end", false);
                command("goto stop");
            }
        }
    }

    private static void natural(WorldCreationUiState settings) {
        settings.setSeed(System.getProperty("pathwalker.seed", "pathwalker").isEmpty() ? "pathwalker" : System.getProperty("pathwalker.seed"));
        settings.setAllowCommands(true);
        settings.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
        settings.setWorldType(settings.getNormalPresetList().stream()
                .filter(t -> t.preset() != null && t.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
    }

    /** A round trip through ordinary generated terrain. */
    private void terrain() {
        server("gamemode survival @p");
        server("give @p minecraft:iron_pickaxe");
        server("give @p minecraft:iron_axe");
        server("give @p minecraft:iron_shovel");
        context.waitTicks(100);
        int x = context.computeOnClient(c -> c.player.getBlockX());
        int z = context.computeOnClient(c -> c.player.getBlockZ());
        int[][] stops = {{60, 0}, {60, 60}, {0, 60}, {-60, 0}, {0, -60}, {0, 0}};
        for (int[] stop : stops) {
            int tx = x + stop[0], tz = z + stop[1];
            String name = "terrain to " + stop[0] + " " + stop[1];
            go(name, "goto xz " + tx + " " + tz, 1200);
            check(name + " arrived", context.computeOnClient(c ->
                    c.player.getBlockX() == tx && c.player.getBlockZ() == tz));
        }
        for (String block : new String[] {"#minecraft:logs", "coal_ore", "iron_ore"}) {
            go("terrain to " + block, "goto block " + block, 1600);
            checkTouching(block.contains(":") ? block : "minecraft:" + block);
        }
        go("terrain back to the surface", "goto pos " + x + " " + world.getServer().computeOnServer(s ->
                s.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)) + " " + z, 2000);
        check("back at the start", context.computeOnClient(c -> c.player.getBlockX() == x && c.player.getBlockZ() == z));
        photo("terrain-end");
    }

    /** With no table anywhere near, in ordinary generated terrain. */
    private void craftTerrain() {
        server("gamemode survival @p");
        server("clear @p");
        server("give @p minecraft:cobblestone 8");
        server("tp @p " + ground());
        context.waitTicks(100);
        go("terrain craft", "craft furnace", 4000);
        check("a furnace from the wild", carried("furnace") == 1);
        photo("terrain-craft-end");
        server("clear @p");
        server("give @p minecraft:cooked_beef 4");
        go("terrain craft from nothing", "craft iron_pickaxe", 12000);
        check("an iron pickaxe from the wild", carried("iron_pickaxe") == 1);
        photo("terrain-craft-nothing");
    }

    /** The nearest grass, away from water and from treetops, which can't be climbed again without placing blocks. */
    private String ground() {
        return world.getServer().computeOnServer(s -> {
            BlockPos start = s.getPlayerList().getPlayers().get(0).blockPosition();
            return BlockPos.betweenClosedStream(start.offset(-40, 0, -40), start.offset(40, 0, 40))
                    .map(p -> s.overworld().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, p))
                    .filter(p -> s.overworld().getBlockState(p.below()).is(Blocks.GRASS_BLOCK))
                    .min(Comparator.comparingDouble(p -> p.distSqr(start)))
                    .map(p -> p.getX() + " " + p.getY() + " " + p.getZ()).orElseThrow();
        });
    }

    /** How long it takes to light up blocks in ordinary generated terrain. */
    private void exposeTerrain() {
        server("tp @p " + ground());
        context.waitTicks(100);
        for (String name : List.of("chest", "iron_ore", "stone")) {
            command("expose " + name);
            long[] times = new long[300];
            for (int i = 0; i < times.length; i++) {
                times[i] = context.computeOnClient(c -> {
                    long begin = System.nanoTime();
                    PathwalkerClient.exposer.tick(c);
                    return System.nanoTime() - begin;
                });
                context.waitTick();
            }
            java.util.Arrays.sort(times);
            PathwalkerClient.LOGGER.info("SCENARIO expose {} took {} us per tick, {} us in the slowest", name, times[150] / 1000, times[299] / 1000);
            check(name + " is quick enough to look for", times[150] < 10_000_000);
            context.runOnClient(c -> PathwalkerClient.exposer.shown("minecraft:" + name).stream()
                    .min(Comparator.comparingDouble(p -> p.distSqr(c.player.blockPosition())))
                    .ifPresent(p -> Walker.face(c.player, Vec3.atCenterOf(p))));
            photo("expose-" + name);
            command("expose off");
        }
    }

    /** Mining in ordinary generated terrain, some of it out of sight, and the way back up. */
    private void mineTerrain() {
        server("gamemode survival @p");
        server("give @p minecraft:iron_pickaxe 1");
        server("give @p minecraft:iron_axe");
        String ground = ground();
        server("tp @p " + ground);
        context.waitTicks(100);
        command("wp add base");
        BlockPos base = context.computeOnClient(c -> c.player.blockPosition());
        go("terrain mine logs", "mine #minecraft:logs 6 return base", 3000);
        check("six logs", carried("oak_log") + carried("birch_log") + carried("spruce_log") >= 6);
        check("back from the trees", context.computeOnClient(c -> c.player.blockPosition().equals(base)));
        go("terrain mine iron", "mine iron_ore 4 return base", 6000);
        check("four iron", carried("raw_iron") >= 4);
        check("back from the mine", context.computeOnClient(c -> c.player.blockPosition().equals(base)));
        photo("terrain-mine-end");
    }

    /** What only occurs in some biomes, and "table", which can be made of any wood. */
    private static final List<String> HABITATS = List.of("dark_oak_log", "acacia_log", "cherry_log", "poplar_log", "oak_log",
            "moss_block", "blue_orchid", "table", "warped_stem");

    /** Gets something that doesn't occur where the player begins. */
    private void habitatTerrain(String what) {
        String name = "habitat terrain " + what;
        server("clear @p");
        if (what.equals("warped_stem")) {
            // Only the search, since the way through the Nether is another matter.
            server("gamemode creative @p");
            server("execute in minecraft:the_nether run tp @p 0 128 0");
            context.waitTicks(100);
            command("goto block warped_stem");
            for (int i = 0; i < 12_000 && context.computeOnClient(c -> PathwalkerClient.walker.looksForTarget()); i++) {
                context.waitTick();
            }
            check(name + ": is on the way", context.computeOnClient(c -> PathwalkerClient.walker.active() && !PathwalkerClient.walker.looksForTarget()));
            command("goto stop");
            server("execute in minecraft:overworld run tp @p -79 90 105");
            context.waitTicks(100);
            return;
        }
        server("gamemode survival @p");
        server("time set day");
        if (what.equals("table") || what.equals("oak_log")) {
            // From the middle of a desert, where there are no trees at all.
            BlockPos desert = world.getServer().computeOnServer(s -> {
                pathwalker.core.Spiral spiral = new pathwalker.core.Spiral();
                var chunks = s.overworld().getChunkSource();
                var biomes = chunks.getGenerator().getBiomeSource().createUncachedResolver(chunks.randomState());
                for (; ; spiral.advance()) {
                    int x = 64 * spiral.x(), z = 64 * spiral.z();
                    if (IntStream.rangeClosed(-3, 3).allMatch(dx -> IntStream.rangeClosed(-3, 3).allMatch(dz -> biomes.getNoiseBiome((x + 60 * dx) >> 2, 50, (z + 60 * dz) >> 2)
                            .is(net.minecraft.world.level.biome.Biomes.DESERT)))) {
                        return new BlockPos(x, 0, z);
                    }
                }
            });
            server("gamemode spectator @p");
            server("tp @p " + desert.getX() + " 200 " + desert.getZ());
            context.waitTicks(100);
            server("tp @p " + context.computeOnClient(c -> desert.getX() + " " + c.level.getHeight(Heightmap.Types.MOTION_BLOCKING, desert.getX(), desert.getZ()) + " " + desert.getZ()));
            server("gamemode survival @p");
        } else {
            server("tp @p -79 90 105");
            context.waitTicks(40);
            server("tp @p " + ground());
        }
        server("effect give @p minecraft:saturation infinite 1 true");
        server("give @p minecraft:iron_pickaxe");
        server("give @p minecraft:iron_axe");
        server("give @p minecraft:iron_shovel");
        context.runOnClient(c -> c.options.renderDistance().set(8));
        context.waitTicks(100);
        BlockPos start = context.computeOnClient(c -> c.player.blockPosition());
        long began = System.nanoTime();
        long[] looked = {0};
        watch = () -> looked[0] = context.computeOnClient(c -> PathwalkerClient.walker.looksForTarget()) ? System.nanoTime() : looked[0];
        run(name, what.equals("table") ? "craft crafting_table" : "mine " + what + " 4", 20_000);
        watch = null;
        PathwalkerClient.LOGGER.info("HABITAT {}: {} ticks, looked for {} ms, ended {} blocks away", what, lastTicks, looked[0] == 0 ? 0 : (looked[0] - began) / 1_000_000,
                Math.round(Math.sqrt(start.distSqr(context.computeOnClient(c -> c.player.blockPosition())))));
        check(name + " was survived", lowestHealth > 6);
        check(name + ": has it", what.equals("table") ? carried("crafting_table") == 1 : carried(what) >= 4);
        command("goto stop");
    }

    private static final List<String> WOODS = List.of("savanna", "windswept_savanna", "dark_forest", "pale_garden", "mangrove_swamp", "jungle",
            "cherry_grove", "old_growth_spruce_taiga", "swamp", "flower_forest");

    /** Cuts wood where such trees grow by themselves, close together and on slopes, and checks that no bits of them stay in the air. */
    private void woodTerrain(String biome, boolean crafting) {
        String name = (crafting ? "chest terrain " : "wood terrain ") + biome;
        server("gamemode spectator @p");
        BlockPos there = world.getServer().computeOnServer(s -> {
            var found = s.overworld().findClosestBiome3d(b -> b.is(net.minecraft.resources.Identifier.withDefaultNamespace(biome)),
                    new BlockPos(0, 70, 0), 12_800, 64, 64);
            return found == null ? null : found.getFirst();
        });
        if (there == null) {
            check(name + ": there is one", false);
            return;
        }
        server("tp @p " + there.getX() + " 200 " + there.getZ());
        context.waitTicks(40);
        Drawing.enabled = true;
        singleplayerReady();
        Drawing.enabled = false;
        String ground = context.computeOnClient(c -> {
            for (BlockPos p : BlockPos.withinManhattan(c.player.blockPosition().atY(0), 24)) {
                int y = c.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ());
                BlockPos feet = new BlockPos(p.getX(), y, p.getZ());
                if (c.level.getBlockState(feet.below()).is(BlockTags.DIRT) || c.level.getBlockState(feet.below()).is(Blocks.GRASS_BLOCK)) {
                    return feet.getX() + ".5 " + y + " " + feet.getZ() + ".5";
                }
            }
            return c.player.getBlockX() + " " + c.level.getHeight(Heightmap.Types.MOTION_BLOCKING, c.player.getBlockX(), c.player.getBlockZ()) + " " + c.player.getBlockZ();
        });
        server("gamemode survival @p");
        server("clear @p");
        server("kill @e[type=item]");
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().get(0);
            player.setHealth(player.getMaxHealth());
            player.getFoodData().setFoodLevel(20);
        });
        server("tp @p " + ground);
        context.waitTicks(60);
        server("give @p minecraft:iron_axe");
        BlockPos start = context.computeOnClient(c -> c.player.blockPosition());
        Set<BlockPos> before = woodAround(start);
        for (int amount : crafting ? new int[0] : new int[] {10, 30}) {
            run(name + " " + amount, "mine #minecraft:logs " + amount, 8000);
            check(name + " " + amount + ": has them", context.computeOnClient(c -> c.player.getInventory().countItem(Items.ACACIA_LOG) >= 0
                    && PathwalkerClient.walker.active() == false));
        }
        for (int amount = 1; crafting && amount <= 3; amount++) {
            run(name + " chest " + amount, "craft chest " + amount, 8000);
            check(name + " chest " + amount, carried("chest") >= amount);
        }
        check(name + " was survived", lowestHealth > 10);
        context.waitTicks(10);
        Set<BlockPos> after = woodAround(start);
        Set<BlockPos> cut = new HashSet<>(before);
        cut.removeAll(after);
        List<String> bits = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        for (BlockPos log : after) {
            if (!seen.add(log)) {
                continue;
            }
            List<BlockPos> piece = new ArrayList<>(List.of(log));
            boolean rooted = false, touched = false;
            for (int i = 0; i < piece.size(); i++) {
                BlockPos p = piece.get(i);
                rooted |= context.computeOnClient(c -> c.level.getBlockState(p.below()).isSolidRender() && !c.level.getBlockState(p.below()).is(BlockTags.LOGS)
                        || c.level.getBlockState(p.below()).is(Blocks.MANGROVE_ROOTS));
                for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                    touched |= cut.contains(q);
                    if (after.contains(q) && seen.add(q.immutable())) {
                        piece.add(q.immutable());
                    }
                }
            }
            if (touched) {
                (rooted ? new ArrayList<String>() : bits).add(piece.size() + " at " + piece.get(0).toShortString());
                PathwalkerClient.LOGGER.info("SCENARIO {} leaves {} logs of a tree {} at {}: {}", name, piece.size(), rooted ? "standing" : "IN THE AIR", piece.get(0),
                        piece.stream().limit(40).map(BlockPos::toShortString).toList());
            }
        }
        check(name + ": cut " + cut.size() + ", bits left in the air: " + bits, bits.isEmpty() && !cut.isEmpty());
        photo(name.replace(' ', '-'));
    }

    private Set<BlockPos> woodAround(BlockPos start) {
        return context.computeOnClient(c -> BlockPos.betweenClosedStream(start.offset(-48, -24, -48), start.offset(48, 48, 48))
                .filter(p -> c.level.getBlockState(p).is(BlockTags.LOGS)).map(BlockPos::immutable).collect(java.util.stream.Collectors.toSet()));
    }

    /** Stone and dirt in two places in ordinary generated terrain. */
    private void plentyTerrain(int part) {
        server("gamemode survival @p");
        BlockPos start = context.computeOnClient(c -> c.player.blockPosition());
        int[][] places = {{0, 0}, {60, 0}, {0, 60}, {-60, 0}, {0, -60}, {60, 60}};
        for (int place = 2 * part - 2; place < 2 * part; place++) {
            server("gamemode spectator @p");
            server("tp @p " + (start.getX() + places[place][0]) + " 200 " + (start.getZ() + places[place][1]));
            context.waitTicks(40);
            singleplayerReady();
            String ground = ground();
            server("gamemode survival @p");
            for (String block : List.of("stone", "dirt")) {
                server("clear @p");
                server("give @p minecraft:iron_pickaxe");
                server("give @p minecraft:iron_shovel");
                server("tp @p " + ground);
                context.waitTicks(40);
                String item = block.equals("stone") ? "cobblestone" : block;
                go("plenty terrain " + place + ": 64 " + block, "mine " + block + " 64", 8000);
                check("64 " + item, carried(item) >= 64);
            }
        }
    }

    /** Waits until the land around the player is there. */
    private void singleplayerReady() {
        world.getConnection().waitForChunksRender();
        context.waitTicks(100);
    }

    /** A whole house in ordinary generated terrain, with nothing but one log to begin with. */
    private void buildTerrain() {
        server("gamemode survival @p");
        server("clear @p");
        String[] ground = ground().split(" ");
        server("tp @p " + String.join(" ", ground));
        context.waitTicks(100);
        // The nearest place that is flat and free enough.
        BlockPos spot = context.computeOnClient(c -> {
            for (BlockPos p : BlockPos.withinManhattan(c.player.blockPosition(), 48)) {
                if (c.level.getBlockState(p).isAir() && c.level.getBlockState(p.below()).is(Blocks.GRASS_BLOCK)
                        && new House(p).problem(c.level, s -> false, Set.of()) == null) {
                    return p.immutable();
                }
            }
            return c.player.blockPosition();
        });
        for (int i = 0; i < 4; i++) {
            server("execute positioned " + (spot.getX() - 40) + " 0 " + (spot.getZ() - 30 + i * 3)
                    + " positioned over motion_blocking run summon minecraft:sheep ~ ~ ~ {Color:0b}");
        }
        server("give @p minecraft:oak_log");
        command("wp add home " + spot.getX() + " " + spot.getY() + " " + spot.getZ());
        go("terrain build", "build starter_home home", 40000);
        house("terrain", spot.getX(), spot.getY() - Y, spot.getZ());
        lookFrom(spot.getX() + 6, spot.getY() - Y + 3, spot.getZ() + 8, spot.getX(), spot.getY() - Y + 1, spot.getZ());
        photo("terrain-build-end");
    }

    /** Monsters at night in ordinary generated terrain, as they appear there by themselves. */
    private void huntTerrain() {
        server("gamemode survival @p");
        server("clear @p");
        server("tp @p " + ground());
        server("give @p minecraft:iron_sword");
        for (String[] piece : new String[][] {{"head", "helmet"}, {"chest", "chestplate"}, {"legs", "leggings"}, {"feet", "boots"}}) {
            server("item replace entity @p armor." + piece[0] + " with minecraft:iron_" + piece[1]);
        }
        server("time set midnight");
        server("difficulty easy");
        context.waitTicks(200);
        command("wp add base");
        BlockPos base = context.computeOnClient(c -> c.player.blockPosition());
        run("terrain hunt", "hunt zombie 3 return base", 12000);
        // How many monsters come at once is a matter of luck, and with 3 hearts left it stops where it is.
        check("back from the hunt or stopped", lowestHealth <= 6
                || context.computeOnClient(c -> c.player.blockPosition().equals(base)));
        server("difficulty peaceful");
        server("time set noon");
    }

    /** From deep in the ground to a far place at the surface. */
    private void deepTerrain() {
        server("gamemode survival @p");
        server("clear @p");
        server("give @p minecraft:iron_pickaxe 1");
        server("give @p minecraft:cobblestone 64");
        String[] ground = ground().split(" ");
        int x = Integer.parseInt(ground[0]), z = Integer.parseInt(ground[2]);
        server("tp @p " + x + ".5 -20 " + z + ".5");
        // Nothing can be changed there until that land is loaded.
        context.waitTicks(100);
        server("fill " + (x - 1) + " -20 " + (z - 1) + " " + (x + 1) + " -18 " + (z + 1) + " minecraft:air");
        server("fill " + (x - 1) + " -21 " + (z - 1) + " " + (x + 1) + " -21 " + (z + 1) + " minecraft:stone");
        server("tp @p " + x + ".5 -20 " + z + ".5");
        context.waitTicks(40);
        command("goto xz " + (x + 150) + " " + z);
        int ticks = 0, inTheOpen = -1, away = 0;
        while (context.computeOnClient(c -> PathwalkerClient.walker.active()) && ticks++ < 9000) {
            context.waitTick();
            boolean open = context.computeOnClient(c -> c.player.getY()
                    >= PathwalkerClient.walker.look(c.player).surface(c.player.getBlockX(), c.player.getBlockZ()) - 1);
            if (open && inTheOpen < 0) {
                inTheOpen = ticks;
                away = context.computeOnClient(c -> c.player.getBlockX()) - x;
            }
        }
        PathwalkerClient.LOGGER.info("SCENARIO out of the deep took {} ticks, in the open after {}, {} blocks on", ticks, inTheOpen, away);
        check("up first, " + away + " blocks on", inTheOpen > 0 && away < 60);
        int tx = x + 150;
        check("there from the deep", context.computeOnClient(c -> c.player.getBlockX() == tx && c.player.getBlockZ() == z));
    }

    /** On horseback through ordinary generated land, and the same on foot. */
    private void rideTerrain() {
        server("gamemode survival @p");
        String ground = ground();
        int x = Integer.parseInt(ground.split(" ")[0]), z = Integer.parseInt(ground.split(" ")[2]);
        for (int[] to : new int[][] {{200, 60}, {-150, 200}, {-60, -220}}) {
            for (boolean horse : new boolean[] {true, false}) {
                server("tp @p " + ground);
                context.waitTicks(100);
                if (horse) {
                    mount("horse", 0.225, 0.7);
                }
                int tx = x + to[0], tz = z + to[1];
                String name = "ride terrain to " + to[0] + " " + to[1] + (horse ? " on a horse" : " on foot");
                go(name, "goto xz " + tx + " " + tz, 4000);
                check(name + " arrived at " + context.computeOnClient(c -> c.player.position()), context.computeOnClient(c ->
                        Math.abs(c.player.getX() - tx - 0.5) < 1.5 && Math.abs(c.player.getZ() - tz - 0.5) < 1.5));
                if (horse) {
                    PathwalkerClient.LOGGER.info("SCENARIO {} still riding: {}", name, context.computeOnClient(c -> c.player.isPassenger()));
                    server("ride @p dismount");
                    server("kill @e[type=minecraft:horse]");
                    context.waitTicks(10);
                }
            }
        }
    }

    /** One horse after the other, from good to bad, in all directions. */
    private void horsebackTerrain(int part) {
        server("gamemode survival @p");
        String ground = ground();
        int x = Integer.parseInt(ground.split(" ")[0]), z = Integer.parseInt(ground.split(" ")[2]);
        for (int i = part - 1; i < 24; i += 3) {
            double angle = i * Math.PI / 12;
            int tx = x + (int) (Math.cos(angle) * 180), tz = z + (int) (Math.sin(angle) * 180);
            server("tp @p " + ground);
            context.waitTicks(60);
            mount(i % 4 == 0 ? "donkey" : "horse", i % 4 == 0 ? 0.175 : 0.15 + 0.03 * (i % 7), i % 4 == 0 ? 0.5 : 0.45 + 0.1 * (i % 6));
            String name = "horseback terrain to " + tx + " " + tz;
            float before = context.computeOnClient(c -> Riding.horse(c.player).getHealth());
            go(name, "goto xz " + tx + " " + tz, 7000);
            String at = context.computeOnClient(c -> c.player.position() + ", riding: " + c.player.isPassenger()
                    + (Riding.horse(c.player) == null ? "" : ", lost " + (before - Riding.horse(c.player).getHealth())));
            check(name + " arrived at " + at, context.computeOnClient(c ->
                    Math.abs(c.player.getX() - tx - 0.5) < 1.5 && Math.abs(c.player.getZ() - tz - 0.5) < 1.5));
            PathwalkerClient.LOGGER.info("SCENARIO {} at {}", name, at);
            server("ride @p dismount");
            server("kill @e[type=minecraft:horse]");
            server("kill @e[type=minecraft:donkey]");
            context.waitTicks(10);
        }
    }

    /** Far trips in ordinary generated terrain with an elytra, each from where the last one ended. */
    private void elytraTerrain(int part) {
        String ground = ground();
        server("clear @p");
        server("gamemode survival @p");
        server("tp @p " + ground);
        server("item replace entity @p armor.chest with minecraft:iron_chestplate");
        server("give @p minecraft:elytra");
        context.runOnClient(c -> c.options.renderDistance().set(10));
        context.waitTicks(100);
        for (int i = 0; i < 4; i++) {
            server("give @p minecraft:firework_rocket[minecraft:fireworks={flight_duration:" + (1 + i % 3) + "}] 32");
            double angle = (part * 2 + i * 1.7) * Math.PI / 3;
            int length = 350 + 220 * i;
            int x = context.computeOnClient(c -> c.player.getBlockX()) + (int) (Math.cos(angle) * length);
            int z = context.computeOnClient(c -> c.player.getBlockZ()) + (int) (Math.sin(angle) * length);
            int rockets = carried("firework_rocket");
            flown = 0;
            watch = () -> {
                if (context.computeOnClient(c -> c.player.isFallFlying())) {
                    flown++;
                    try {
                        // At the speed of a real game, since it matters how fast chunks turn up.
                        Thread.sleep(45);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
            };
            String name = "elytra terrain over " + length + " to " + x + " " + z;
            go(name, "goto xz " + x + " " + z, 9000);
            watch = null;
            PathwalkerClient.LOGGER.info("SCENARIO {} flew {} ticks, used {} rockets", name, flown, rockets - carried("firework_rocket"));
            check(name + " flew", flown > 100);
            // The place itself may be somewhere that can't be reached, such as in a stream of bubbles.
            check(name + " arrived", context.computeOnClient(c -> Math.hypot(c.player.getX() - x, c.player.getZ() - z) < 20));
            check(name + " has the chestplate back on", wears("iron_chestplate") && carried("elytra") == 1);
        }
    }

    /** An elytra and other things that decide whether to fly. */
    private void elytraScenarios() {
        String plain = "minecraft:firework_rocket", star = plain + "[minecraft:fireworks={explosions:[{shape:\"small_ball\",colors:[I;255]}]}]";
        scenario("elytra switched off", () -> {
            command("goto set elytra false");
            staysOnFoot("elytra switched off", "iron_chestplate", plain + " 16", 300);
            command("goto set elytra true");
        });
        scenario("elytra with stars", () -> staysOnFoot("elytra with stars", "iron_chestplate", star + " 16", 300));
        scenario("elytra with one rocket", () -> staysOnFoot("elytra with one rocket", "iron_chestplate", plain, 300));
        scenario("elytra for a short way", () -> staysOnFoot("elytra for a short way", "iron_chestplate", plain + " 16", 100));
        scenario("elytra under a cursed chestplate", () -> staysOnFoot("elytra under a cursed chestplate",
                "iron_chestplate[minecraft:enchantments={\"minecraft:binding_curse\":1}]", plain + " 16", 300));
        scenario("elytra worn already", () -> {
            server("item replace entity @p armor.chest with minecraft:elytra");
            server("give @p " + plain + " 16");
            go("elytra worn already", "goto xz 300 0", 3000);
            check("elytra is still worn", wears("elytra") && carried("elytra") == 0);
            check("elytra worn already saved rockets", carried("firework_rocket") >= 12);
        });
        scenario("elytra in creative mode", () -> {
            server("gamemode creative @p");
            server("give @p minecraft:elytra");
            server("give @p " + plain + " 16");
            command("goto xz 300 0");
            context.waitTicks(60);
            check("elytra in creative mode flies", context.computeOnClient(c -> c.player.isFallFlying()));
            for (int i = 0; i < 1500 && context.computeOnClient(c -> PathwalkerClient.walker.active()); i++) {
                context.waitTick();
            }
            check("elytra in creative mode arrived", context.computeOnClient(c -> c.player.getBlockX() == 300 && c.player.onGround()));
            check("elytra in creative mode is off again", wears("air") && carried("elytra") == 1);
        });
        scenario("elytra and stopping", () -> {
            server("item replace entity @p armor.chest with minecraft:iron_chestplate");
            server("give @p minecraft:elytra");
            server("give @p " + plain + " 16");
            command("goto xz 600 0");
            context.waitTicks(80);
            check("elytra is on in the air", wears("elytra") && context.computeOnClient(c -> c.player.isFallFlying()));
            command("goto stop");
            check("elytra stays on in the air", wears("elytra"));
            for (int i = 0; i < 1500 && !context.computeOnClient(c -> c.player.onGround()); i++) {
                context.runOnClient(c -> c.player.setXRot(-40));
                context.waitTick();
            }
            context.waitTicks(20);
            check("elytra is off after stopping", wears("iron_chestplate") && carried("elytra") == 1);
        });
        scenario("elytra and a pause in the air", () -> {
            server("item replace entity @p armor.chest with minecraft:iron_chestplate");
            server("give @p minecraft:elytra");
            server("give @p " + plain + " 16");
            command("goto xz 600 0");
            context.waitTicks(80);
            command("pause");
            context.waitTicks(2);
            check("pauses in the air", pausedTitle() != null && wears("elytra") && context.computeOnClient(c -> c.player.isFallFlying()));
            for (int i = 0; i < 15; i++) {
                context.runOnClient(c -> c.player.setXRot(0));
                context.waitTick();
            }
            check("the player glides on", pausedTitle() != null && context.computeOnClient(c -> c.player.isFallFlying()));
            go("elytra after a pause in the air", "resume", 3000);
            check("elytra after a pause arrived", context.computeOnClient(c -> c.player.getBlockX() == 600 && c.player.getBlockZ() == 0));
            check("elytra is off after the pause", wears("iron_chestplate") && carried("elytra") == 1);
        });
        scenario("elytra and a new trip in the air", () -> {
            server("item replace entity @p armor.chest with minecraft:iron_chestplate");
            server("give @p minecraft:elytra");
            server("give @p " + plain + " 16");
            command("goto xz 600 0");
            context.waitTicks(80);
            go("elytra and a new trip in the air", "goto xz 200 200", 3000);
            check("elytra is off after the new trip", wears("iron_chestplate") && carried("elytra") == 1);
        });
    }

    private void staysOnFoot(String name, String chest, String rockets, int distance) {
        server("item replace entity @p armor.chest with minecraft:" + chest);
        server("give @p minecraft:elytra");
        server("give @p " + rockets);
        command("goto xz " + distance + " 0");
        for (int i = 0; i < 40; i++) {
            context.waitTick();
            check(name + " stays on foot", wears("iron_chestplate") && context.computeOnClient(c -> !c.player.isFallFlying()));
        }
        command("goto stop");
        context.waitTicks(20);
    }

    private boolean wears(String item) {
        return context.computeOnClient(c -> BuiltInRegistries.ITEM.getKey(c.player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).getItem())
                .getPath().equals(item));
    }

    /** Finds water in ordinary generated terrain and fishes there through a night with monsters. */
    private void fishTerrain() {
        String ground = ground();
        server("gamemode survival @p");
        server("tp @p " + ground);
        context.waitTicks(100);
        server("give @p minecraft:fishing_rod");
        int before = items();
        go("fish terrain by day", "fish 10", 15000);
        check("caught ten by day, but " + (items() - before), items() - before >= 10);
        server("tp @p " + ground);
        server("give @p minecraft:iron_sword");
        for (String part : List.of("head:helmet", "chest:chestplate", "legs:leggings", "feet:boots")) {
            server("item replace entity @p armor." + part.split(":")[0] + " with minecraft:iron_" + part.split(":")[1]);
        }
        server("give @p minecraft:cooked_beef 16");
        server("gamerule minecraft:advance_time false");
        server("time set midnight");
        server("difficulty normal");
        int night = items();
        fight("fish terrain by night", "fish 15", 25000);
        check("caught fifteen by night, but " + (items() - night), items() - night >= 10);
        server("tp @p " + ground);
        server("effect give @p minecraft:instant_health 1 5");
        boolean[] thrown = {false};
        watch = () -> {
            BlockPos bobber = context.computeOnClient(c -> c.player.fishing != null && c.player.fishing.isInWater() ? c.player.fishing.blockPosition() : null);
            if (!thrown[0] && bobber != null) {
                thrown[0] = true;
                server("summon minecraft:drowned " + bobber.getX() + " " + (bobber.getY() - 1) + " " + bobber.getZ()
                        + " {equipment:{mainhand:{id:\"minecraft:trident\"}}}");
            }
        };
        // It may give up at low health, but it has to get away alive.
        run("fish terrain near a trident", "fish 5", 15000);
        check("fish terrain near a trident was survived", lowestHealth > 0);
        watch = null;
        check("a drowned was there", thrown[0]);
        server("difficulty peaceful");
    }

    /** Across a real ocean, further than what is loaded, by swimming and by boat. */
    private void oceanTerrain() {
        server("gamemode survival @p");
        server("give @p minecraft:cooked_beef 64");
        context.waitTicks(100);
        context.runOnClient(c -> c.options.renderDistance().set(6));
        BlockPos sea = world.getServer().computeOnServer(s -> s.overworld().findClosestBiome3d(b -> b.is(net.minecraft.world.level.biome.Biomes.DEEP_OCEAN),
                s.getPlayerList().getPlayers().get(0).blockPosition(), 6400, 32, 64).getFirst());
        for (boolean boat : new boolean[] {false, true}) {
            server("effect give @p minecraft:water_breathing 100");
            server("tp @p " + sea.getX() + " 63 " + sea.getZ());
            context.waitTicks(200);
            // The land has to be loaded first, and the player sinks meanwhile.
            server("tp @p " + sea.getX() + " 63 " + sea.getZ());
            if (boat) {
                server("give @p minecraft:oak_boat");
            }
            context.waitTicks(30);
            server("effect clear @p");
            int tx = sea.getX() + 250, tz = sea.getZ() + 40;
            go("ocean terrain " + (boat ? "by boat" : "swimming"), "goto xz " + tx + " " + tz, 5000);
            check("across the ocean", context.computeOnClient(c -> c.player.getBlockX() == tx && c.player.getBlockZ() == tz));
            if (boat) {
                check("has the boat after the ocean", carried("oak_boat") == 1);
            }
        }
    }

    /** To places deep in the rock, which takes long searches. */
    private void digTerrain() {
        server("gamemode survival @p");
        server("give @p minecraft:diamond_pickaxe");
        server("give @p minecraft:cobblestone 64");
        String[] ground = ground().split(" ");
        int x = Integer.parseInt(ground[0]), z = Integer.parseInt(ground[2]);
        int total = 0;
        for (int[] to : new int[][] {{90, -30, 20}, {-70, -20, 70}, {-60, -40, -40}}) {
            server("tp @p " + String.join(" ", ground));
            context.waitTicks(100);
            String place = (x + to[0]) + " " + to[1] + " " + (z + to[2]);
            go("dig terrain to " + place, "goto pos " + place, 6000);
            check("dug to " + place, context.computeOnClient(c -> (c.player.getBlockX() + " " + c.player.getBlockY() + " "
                    + c.player.getBlockZ()).equals(place)));
            total += lastTicks;
        }
        PathwalkerClient.LOGGER.info("SCENARIO dig terrain took {} ticks in all", total);
    }

    private static boolean selectsPlaces() {
        return selected("place terrain nearest") || PLACES.stream().anyMatch(kind -> selected("place terrain " + kind.split(" ")[1]));
    }

    /** Structures and biomes of an ordinary generated world. */
    private void placeTerrain() {
        server("gamemode survival @p");
        server("clear @p");
        server("give @p minecraft:diamond_pickaxe");
        server("give @p minecraft:cobblestone 192");
        server("give @p minecraft:cooked_beef 64");
        context.waitTicks(100);
        context.runOnClient(c -> c.options.renderDistance().set(5));
        if (selected("place terrain nearest")) {
            for (String kind : List.of("village", "mineshaft", "ruined_portal", "shipwreck", "stronghold", "trial_chambers",
                    "buried_treasure", "mansion")) {
                nearest(kind);
            }
        }
        for (String kind : PLACES) {
            String name = kind.split(" ")[1];
            if (!selected("place terrain " + name)) {
                continue;
            }
            run("to " + name, "goto " + kind, 30000);
            PathwalkerClient.LOGGER.info("SCENARIO to {} took {} ticks, now at {}", name, lastTicks,
                    context.computeOnClient(c -> c.player.blockPosition().toShortString()));
            photo("place-" + name);
            check("at " + name, kind.startsWith("biome") ? inBiome(name) : inStructure(name, name.equals("mineshaft") || name.equals("stronghold")));
        }
        command("goto structure end_city");
        waitForArrival(1000);
        check("an end city is elsewhere", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
    }

    /** Compares what is found with the game's own search. */
    private void nearest(String name) {
        StructureSearch search = context.computeOnClient(c -> StructureSearch.create(c, Kinds.find(c.getSingleplayerServer()
                .registryAccess().lookupOrThrow(Registries.STRUCTURE), Registries.STRUCTURE, name).orElseThrow()));
        long began = System.nanoTime();
        while (search.advance() && System.nanoTime() - began < 120_000_000_000L) {
            context.waitTick();
        }
        long time = (System.nanoTime() - began) / 1_000_000;
        BlockPos from = context.computeOnClient(c -> c.player.blockPosition());
        BlockPos theirs = world.getServer().computeOnServer(server -> {
            var set = Kinds.find(server.registryAccess().lookupOrThrow(Registries.STRUCTURE), Registries.STRUCTURE, name).orElseThrow().set();
            var level = server.overworld();
            var pair = level.getChunkSource().getGenerator().findNearestMapStructure(level, set, from, 100, false);
            return pair == null ? null : pair.getFirst();
        });
        Destination.Found mine = search.found();
        double my = mine == null ? -1 : Math.hypot(mine.x() - from.getX(), mine.z() - from.getZ());
        double their = theirs == null ? -1 : Math.hypot(theirs.getX() - from.getX(), theirs.getZ() - from.getZ());
        PathwalkerClient.LOGGER.info("SCENARIO nearest {}: {} blocks in {} ms, the game says {}", name, my, time, their);
        // A structure reaches further than the corner that the game names.
        check("nearest " + name, mine == null ? theirs == null : theirs == null || my <= their + 120);
    }

    private boolean inStructure(String name, boolean buried) {
        BlockPos feet = context.computeOnClient(c -> c.player.blockPosition());
        return world.getServer().computeOnServer(server -> {
            var set = Kinds.find(server.registryAccess().lookupOrThrow(Registries.STRUCTURE), Registries.STRUCTURE, name).orElseThrow().set();
            var level = server.overworld();
            var found = level.getChunkSource().getGenerator().findNearestMapStructure(level, set, feet, 100, false);
            for (var structure : set) {
                var start = level.structureManager().getStartForStructure(structure.value(), level.getChunk(found.getFirst()));
                if (start != null) {
                    var box = start.getBoundingBox();
                    PathwalkerClient.LOGGER.info("SCENARIO {} from {}: {}", name, feet, box);
                    // At the surface the height isn't always final, and being next to it is enough.
                    boolean beside = feet.getX() >= box.minX() - 3 && feet.getX() <= box.maxX() + 3
                            && feet.getZ() >= box.minZ() - 3 && feet.getZ() <= box.maxZ() + 3;
                    return beside && (!buried || box.isInside(feet));
                }
            }
            return false;
        });
    }

    private boolean inBiome(String name) {
        return context.computeOnClient(c -> c.level.getBiome(c.player.blockPosition()).unwrapKey().orElseThrow()
                .identifier().getPath().equals(name));
    }

    /** How many kinds a name stands for. */
    private <T> int found(ResourceKey<Registry<T>> registry, String name) {
        return context.computeOnClient(c -> Kinds.find(c.getSingleplayerServer().registryAccess().lookupOrThrow(registry), registry, name)
                .map(kinds -> kinds.set().size()).orElse(0));
    }

    /** Ninety blocks of water between two banks, with an island in the way. */
    private void lake() {
        server("fill 0 95 -14 104 95 14 minecraft:bedrock");
        server("fill 3 96 -14 95 100 14 minecraft:water");
        server("fill 3 96 -15 95 101 -15 minecraft:bedrock");
        server("fill 3 96 15 95 101 15 minecraft:bedrock");
        server("fill 96 96 -14 104 100 14 minecraft:bedrock");
        server("fill 45 96 -3 50 102 6 minecraft:bedrock");
        context.waitTicks(20);
    }

    private void dry() {
        server("fill 3 95 -15 53 102 15 minecraft:air");
        server("fill 54 95 -15 104 102 15 minecraft:air");
    }

    private int boats() {
        return world.getServer().computeOnServer(s -> s.overworld().getEntitiesOfClass(net.minecraft.world.entity.vehicle.boat.AbstractBoat.class,
                new net.minecraft.world.phys.AABB(-20, 80, -20, 120, 120, 20)).size());
    }

    private double stoneTicks() {
        return context.computeOnClient(c -> Tools.breakTicks(c.player, Blocks.STONE.defaultBlockState(), 1.5));
    }

    private void waitForArrival(int limit) {
        for (int i = 0; i < limit && context.computeOnClient(c -> PathwalkerClient.walker.active()); i++) {
            context.waitTick();
        }
    }

    /** Targets far beyond the loaded area of an ordinary generated world. */
    private void farTerrain() {
        server("gamemode survival @p");
        server("give @p minecraft:iron_pickaxe");
        context.waitTicks(100);
        context.runOnClient(c -> c.options.renderDistance().set(5));
        // Generated from the seed a few hundred blocks away, with nothing nearer.
        go("seed search", "goto block pumpkin", 6000);
        checkTouching("minecraft:pumpkin");
        photo("terrain-seed-search");
        int x = context.computeOnClient(c -> c.player.getBlockX()) + 250;
        int z = context.computeOnClient(c -> c.player.getBlockZ());
        go("far trip", "goto xz " + x + " " + z, 6000);
        check("far trip arrived", context.computeOnClient(c ->
                c.player.getBlockX() == x && c.player.getBlockZ() == z));
        command("goto block minecraft:dragon_egg");
        context.waitTicks(200);
        check("still searching", context.computeOnClient(c -> PathwalkerClient.walker.active()));
        command("goto stop");
        check("search can be stopped", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
        context.waitTicks(60);
    }

    // Whole tasks as a player would give them, timed and recorded, to compare versions.

    private static final List<String> BENCHES = List.of("travel", "mine", "wetmine", "armor", "armorsplit", "build", "farm",
            "baretravel", "ores", "bareores", "gear", "gearrev", "gearhome", "gearmix");
    private static final int[][] BENCH_PLACES = {{0, 0}, {320, 0}, {0, 320}, {-320, 0}, {0, -320}};
    private Probe probe;

    private static boolean selectsBench() {
        return ONLY.contains("bench") && BENCHES.stream().anyMatch(t -> IntStream.range(0, BENCH_PLACES.length).anyMatch(i -> selected("bench " + t + " " + i)));
    }

    /** Counts what the player does in every tick of a task, and writes down whenever the mod goes on to something else. */
    private final class Probe {
        private final String name;
        private int ticks, moving, working, thinking, idle, screen, changes, said;
        private double distance;
        private Vec3 last;
        private String trace = "";
        private final List<String> lines = new ArrayList<>();
        private int stillFor, longestStill;
        private boolean wet;

        Probe(String name) {
            this.name = name;
            context.runOnClient(c -> {
                Lag.watch();
                Lag.reset();
                Walker.heard = line -> {
                    said++;
                    lines.add(ticks + ": " + line);
                    PathwalkerClient.LOGGER.info("BENCH {} @{} says: {}", name, ticks, line);
                };
            });
        }

        void sample() {
            context.runOnClient(c -> {
                ticks++;
                Vec3 now = c.player.position();
                double moved = last == null ? 0 : now.distanceTo(last);
                last = now;
                distance += moved;
                String state = PathwalkerClient.walker.trace();
                if (!state.equals(trace)) {
                    trace = state;
                    changes++;
                    PathwalkerClient.LOGGER.info("BENCH {} @{} {} at {} {} {}", name, ticks, state, c.player.getBlockX(), c.player.getBlockY(), c.player.getBlockZ());
                }
                if (c.player.isInWater() != wet) {
                    wet = !wet;
                    PathwalkerClient.LOGGER.info("BENCH {} @{} {} the water at {}", name, ticks, wet ? "in" : "out of", c.player.position());
                    if (wet && Boolean.getBoolean("pathwalker.debug")) {
                        BlockPos here = c.player.blockPosition();
                        PathwalkerClient.LOGGER.info("BENCH {} water sources near: {}", name, BlockPos.betweenClosedStream(here.offset(-4, -2, -4), here.offset(4, 6, 4))
                                .filter(p -> c.level.getFluidState(p).isSource()).map(p -> p.getX() + " " + p.getY() + " " + p.getZ()).toList());
                        PathwalkerClient.LOGGER.info("BENCH {} follows {}", name, PathwalkerClient.walker.ahead());
                    }
                }
                boolean busy = c.gameMode.isDestroying() || c.player.isUsingItem();
                if (moved > 0.03) {
                    moving++;
                } else if (busy) {
                    working++;
                } else if (c.gui.screen() != null || c.player.containerMenu != c.player.inventoryMenu) {
                    screen++;
                } else if (state.endsWith("(thinking)")) {
                    thinking++;
                } else {
                    idle++;
                }
                stillFor = moved > 0.03 || busy ? 0 : stillFor + 1;
                longestStill = Math.max(longestStill, stillFor);
            });
        }

        void end(String result) {
            context.runOnClient(c -> Walker.heard = null);
            Lag.culprits.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(12)
                    .forEach(e -> PathwalkerClient.LOGGER.info("BENCH LAG {} x{} {}", name, e.getValue(), e.getKey()));
            PathwalkerClient.LOGGER.info("BENCH RESULT {}: {} | ticks {} ({} s) | moving {} | working {} | at a screen {} | thinking {} | idle {} | longest standstill {} | distance {} | changes {} | chat lines {} | {}",
                    name, result, ticks, ticks / 20, moving, working, screen, thinking, idle, longestStill, Math.round(distance), changes, said, Lag.summary());
        }
    }

    private int surface(int x, int z) {
        return world.getServer().computeOnServer(s -> s.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
    }

    /** A flat square of grass with nothing on it. Returns the height to stand at. */
    private int flatten(int x, int z, int radius) {
        int y = surface(x, z);
        server("fill " + (x - radius) + " " + (y - 3) + " " + (z - radius) + " " + (x + radius) + " " + (y - 2) + " " + (z + radius) + " minecraft:dirt");
        server("fill " + (x - radius) + " " + (y - 1) + " " + (z - radius) + " " + (x + radius) + " " + (y - 1) + " " + (z + radius) + " minecraft:grass_block");
        for (int layer = y; layer < y + 24; layer += 8) {
            server("fill " + (x - radius) + " " + layer + " " + (z - radius) + " " + (x + radius) + " " + (layer + 7) + " " + (z + radius) + " minecraft:air");
        }
        server("kill @e[type=item]");
        return y;
    }

    private void sampleBare() {
        probe.sample();
        lowestHealth = Math.min(lowestHealth, context.computeOnClient(c -> c.player.getHealth()));
    }

    private void bench(String task, int place) {
        String name = "bench " + task + " " + place;
        server("gamemode spectator @p");
        BlockPos spawn = world.getServer().computeOnServer(s -> s.overworld().getRespawnData().pos());
        server("tp @p " + (spawn.getX() + BENCH_PLACES[place][0]) + " 200 " + (spawn.getZ() + BENCH_PLACES[place][1]));
        context.waitTicks(40);
        // Chunks are only drawn while the screen is.
        Drawing.enabled = true;
        singleplayerReady();
        Drawing.enabled = false;
        if (task.equals("wetmine")) {
            // In the middle of a river or the sea.
            BlockPos water = world.getServer().computeOnServer(s -> s.overworld().findClosestBiome3d(
                    b -> b.is(net.minecraft.tags.BiomeTags.IS_RIVER) || b.is(net.minecraft.tags.BiomeTags.IS_OCEAN),
                    new BlockPos(spawn.getX() + BENCH_PLACES[place][0] * 3, 63, spawn.getZ() + BENCH_PLACES[place][1] * 3), 6400, 32, 64).getFirst());
            server("tp @p " + water.getX() + " 200 " + water.getZ());
            context.waitTicks(40);
            Drawing.enabled = true;
            singleplayerReady();
            Drawing.enabled = false;
        }
        String[] ground = (task.equals("wetmine") ? context.computeOnClient(c -> c.player.getBlockX() + " 63 " + c.player.getBlockZ()) : ground()).split(" ");
        int x = Integer.parseInt(ground[0]), y = Integer.parseInt(ground[1]), z = Integer.parseInt(ground[2]);
        server("gamemode survival @p");
        server("clear @p");
        server("time set noon");
        server("gamerule minecraft:advance_time false");
        server("gamerule minecraft:spawn_mobs false");
        server("kill @e[type=item]");
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().get(0);
            player.setHealth(player.getMaxHealth());
            player.getFoodData().setFoodLevel(20);
            player.getFoodData().setSaturation(5);
        });
        server("tp @p " + x + ".5 " + y + " " + z + ".5");
        context.waitTicks(60);
        context.runOnClient(c -> PathwalkerClient.stock.clear());
        forgetWaypoints();
        String result;
        switch (task) {
            case "travel" -> {
                kit();
                probe = new Probe(name);
                run(name + " out", "goto xz " + (x + 400) + " " + z, 12000);
                boolean out = context.computeOnClient(c -> c.player.getBlockX() == x + 400 && c.player.getBlockZ() == z);
                run(name + " back", "goto pos " + x + " " + y + " " + z, 12000);
                boolean back = context.computeOnClient(c -> c.player.blockPosition().closerThan(new BlockPos(x, y, z), 2));
                result = (out ? "arrived" : "NOT ARRIVED") + ", " + (back ? "came back" : "NOT BACK");
            }
            case "mine" -> {
                kit();
                server("give @p minecraft:torch 32");
                command("wp add base");
                probe = new Probe(name);
                run(name + " iron", "mine iron_ore 12 return base", 20000);
                run(name + " coal", "mine coal_ore 24 return base", 20000);
                result = carried("raw_iron") + "/12 raw iron, " + carried("coal") + "/24 coal, "
                        + (context.computeOnClient(c -> c.player.blockPosition().closerThan(new BlockPos(x, y, z), 2)) ? "came back" : "NOT BACK");
            }
            // The same with Baritone alone, as somebody would use it who has only that.
            case "baretravel" -> {
                kit();
                probe = new Probe(name);
                EngineProof.travel(context, this::sampleBare, x + 400, z);
                boolean out = context.computeOnClient(c -> c.player.getBlockX() == x + 400 && c.player.getBlockZ() == z);
                EngineProof.travel(context, this::sampleBare, x, z);
                boolean back = context.computeOnClient(c -> c.player.getBlockX() == x && c.player.getBlockZ() == z);
                result = (out ? "arrived" : "NOT ARRIVED") + ", " + (back ? "came back" : "NOT BACK");
            }
            case "ores", "bareores" -> {
                kit();
                server("give @p minecraft:torch 32");
                probe = new Probe(name);
                if (task.equals("ores")) {
                    run(name + " iron", "mine iron_ore 12", 20000);
                    run(name + " coal", "mine coal_ore 24", 20000);
                } else {
                    lowestHealth = 20;
                    EngineProof.mine(context, this::sampleBare, 12, "iron_ore", "deepslate_iron_ore");
                    EngineProof.mine(context, this::sampleBare, 24, "coal_ore", "deepslate_coal_ore");
                }
                result = carried("raw_iron") + "/12 raw iron, " + carried("coal") + "/24 coal, lowest health " + lowestHealth;
            }
            case "wetmine" -> {
                kit();
                server("give @p minecraft:torch 32");
                probe = new Probe(name);
                run(name + " iron", "mine iron_ore 8", 12000);
                int air = lowestAir, wet = wetDigging;
                run(name + " coal", "mine coal_ore 12", 12000);
                result = carried("raw_iron") + "/8 raw iron, " + carried("coal") + "/12 coal, lowest air " + Math.min(air, lowestAir)
                        + ", dug under water " + (wet + wetDigging) + ", lowest health " + lowestHealth;
            }
            case "dbgplan" -> {
                for (String give : List.of("cooked_beef 32", "crafting_table 1", "birch_planks 16", "furnace 4", "oak_planks 11", "raw_iron 23", "cobblestone 54", "dirt 9")) {
                    server("give @p minecraft:" + give);
                }
                probe = new Probe(name);
                run(name, "craft iron_armor", 300);
                result = "x";
            }
            case "armor", "armorsplit" -> {
                server("give @p minecraft:cooked_beef 32");
                probe = new Probe(name);
                List<String> parts = List.of("iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots");
                if (task.equals("armor")) {
                    run(name, "craft iron_armor", 60000);
                } else {
                    for (String part : parts) {
                        run(name + " " + part, "craft " + part, 40000);
                    }
                }
                result = parts.stream().filter(p -> carried(p) >= 1).count() + "/4 pieces";
            }
            // Many things of one material, or of several, asked for in one command.
            case "gear", "gearrev", "gearhome", "gearmix" -> {
                kit();
                server("give @p minecraft:torch 32");
                boolean home = task.equals("gearhome") || task.equals("gearmix");
                if (home) {
                    int floor = flatten(x, z, 5);
                    server("setblock " + (x + 3) + " " + floor + " " + (z - 1) + " minecraft:crafting_table");
                    server("setblock " + (x + 3) + " " + floor + " " + (z + 1) + " minecraft:furnace[facing=west]");
                    server("setblock " + (x - 3) + " " + floor + " " + z + " minecraft:chest[facing=east]");
                    server("item replace block " + (x - 3) + " " + floor + " " + z + " container.3 with minecraft:oak_log 16");
                    server("item replace block " + (x - 3) + " " + floor + " " + z + " container.7 with minecraft:coal 12");
                    server("tp @p " + x + ".5 " + floor + " " + z + ".5");
                    context.waitTicks(20);
                    command("wp add home " + x + " " + floor + " " + z);
                    command("wp protect home 6");
                }
                String what = switch (task) {
                    case "gearrev" -> "diamond_tools diamond_armor";
                    case "gearhome" -> "diamond_armor diamond_tools home";
                    case "gearmix" -> "iron_armor diamond_armor";
                    default -> "diamond_armor diamond_tools";
                };
                probe = new Probe(name);
                run(name, "craft " + what, 90000);
                List<String> pieces = new ArrayList<>();
                for (String set : what.replace(" home", "").split(" ")) {
                    String material = set.substring(0, set.indexOf('_'));
                    (set.endsWith("armor") ? List.of("helmet", "chestplate", "leggings", "boots") : List.of("pickaxe", "axe", "shovel", "hoe", "sword"))
                            .forEach(piece -> pieces.add(material + "_" + piece));
                }
                result = pieces.stream().filter(p -> carried(p) >= 1).count() + "/" + pieces.size() + " pieces, lowest health " + lowestHealth;
            }
            case "build" -> {
                int site = flatten(x, z, 12);
                int dx = x + 56, depot = flatten(dx, z, 7);
                for (int i = 0; i < 4; i++) {
                    server("setblock " + (dx + 3) + " " + depot + " " + (z - 3 + 2 * i) + " minecraft:chest[facing=west]");
                }
                server("setblock " + (dx - 3) + " " + depot + " " + (z + 1) + " minecraft:crafting_table");
                server("setblock " + (dx - 3) + " " + depot + " " + (z - 1) + " minecraft:furnace[facing=east]");
                // Raw materials for all of it, as someone would have them lying around, and some finished parts.
                String[][] stored = {{"oak_log", "64"}, {"oak_log", "64"}, {"cobblestone", "64"}, {"cobblestone", "40"}, {"coal", "12"}, {"bread", "5"},
                        {"oak_log", "64"}, {"oak_planks", "64"}, {"iron_ingot", "9"}, {"oak_log", "40"}, {"chest", "10"}, {"stick", "7"}, {"dirt", "64"},
                        {"oak_stairs", "30"}, {"cobblestone", "64"}, {"oak_log", "64"}};
                for (int i = 0; i < stored.length; i++) {
                    server("item replace block " + (dx + 3) + " " + depot + " " + (z - 3 + 2 * (i % 4)) + " container." + (3 + i / 4 * 2)
                            + " with minecraft:" + stored[i][0] + " " + stored[i][1]);
                }
                SchematicFiles.write("test/storage_room.schem", SchematicFiles.storage());
                server("tp @p " + (x - 14) + ".5 " + surface(x - 14, z) + " " + z + ".5");
                context.waitTicks(20);
                server("give @p minecraft:iron_axe");
                server("give @p minecraft:iron_pickaxe");
                server("give @p minecraft:iron_shovel");
                server("give @p minecraft:cooked_beef 16");
                command("wp add home " + x + " " + site + " " + z);
                command("wp add depot " + dx + " " + depot + " " + z);
                command("wp protect depot 7");
                probe = new Probe(name);
                run(name, "build schematic \"test/storage_room.schem\" home storage depot", 120000);
                Blueprint blueprint = new Blueprint(read("test/storage_room.schem"), new BlockPos(x, site, z));
                long wrong = world.getServer().computeOnServer(server -> blueprint.plan().entrySet().stream()
                        .filter(e -> Blueprint.status(server.overworld().getBlockState(e.getKey()), e.getValue()) != Blueprint.Status.DONE).count());
                long dirt = world.getServer().computeOnServer(server -> BlockPos.betweenClosedStream(x - 8, site, z - 10, x + 8, site + 12, z + 10)
                        .filter(p -> server.overworld().getBlockState(p).is(Blocks.DIRT)).count());
                result = (blueprint.plan().size() - wrong) + "/" + blueprint.plan().size() + " blocks right, " + dirt + " dirt left at the site, lowest health " + lowestHealth;
                lookFromAbs(x + 9, site + 8, z + 14, x, site + 3, z);
                photo(name.replace(' ', '-') + "-end");
            }
            case "farm" -> {
                int field = flatten(x, z, 14);
                int floor = field - 1;
                server("fill " + (x - 9) + " " + floor + " " + (z - 9) + " " + (x + 9) + " " + floor + " " + (z + 9) + " minecraft:farmland[moisture=7]");
                for (int line : new int[] {-5, 4}) {
                    server("fill " + (x + line) + " " + floor + " " + (z - 9) + " " + (x + line) + " " + floor + " " + (z + 9) + " minecraft:water");
                }
                server("gamerule minecraft:random_tick_speed 0");
                String[] crops = {"wheat[age=7]", "wheat[age=7]", "carrots[age=7]", "wheat[age=3]", "potatoes[age=7]", "beetroots[age=3]", "wheat[age=7]"};
                for (int row = -9; row <= 9; row++) {
                    server("fill " + (x - 9) + " " + field + " " + (z + row) + " " + (x + 9) + " " + field + " " + (z + row) + " minecraft:" + crops[Math.floorMod(row, crops.length)]);
                }
                for (int line : new int[] {-5, 4}) {
                    server("fill " + (x + line) + " " + field + " " + (z - 9) + " " + (x + line) + " " + field + " " + (z + 9) + " minecraft:air");
                }
                context.waitTicks(10);
                server("kill @e[type=item]");
                int bx = x - 40, by = surface(bx, z);
                server("tp @p " + bx + ".5 " + by + " " + z + ".5");
                context.waitTicks(40);
                BlockPos base = context.computeOnClient(c -> c.player.blockPosition());
                server("give @p minecraft:cooked_beef 8");
                command("wp add base");
                command("wp add field " + x + " " + field + " " + z);
                command("wp protect field 11");
                long ripe = cropsAt(x, field, z, true);
                probe = new Probe(name);
                run(name, "farm field return base", 30000);
                context.waitTicks(10);
                long left = cropsAt(x, field, z, true);
                long empty = world.getServer().computeOnServer(server -> BlockPos.betweenClosedStream(x - 9, field, z - 9, x + 9, field, z + 9)
                        .filter(p -> server.overworld().getBlockState(p).isAir() && server.overworld().getBlockState(p.below()).is(Blocks.FARMLAND)).count());
                long trampled = world.getServer().computeOnServer(server -> BlockPos.betweenClosedStream(x - 9, floor, z - 9, x + 9, floor, z + 9)
                        .filter(p -> server.overworld().getBlockState(p).is(Blocks.DIRT)).count());
                result = (ripe - left) + "/" + ripe + " ripe harvested, " + empty + " left empty, " + trampled + " trampled, " + dropped() + " items on the ground, "
                        + (context.computeOnClient(c -> c.player.blockPosition().equals(base)) ? "came back" : "NOT BACK");
                server("gamerule minecraft:random_tick_speed 3");
            }
            default -> throw new IllegalArgumentException(task);
        }
        probe.end(result);
        probe = null;
        forgetWaypoints();
    }

    private void forgetWaypoints() {
        for (String name : context.computeOnClient(c -> List.copyOf(PathwalkerClient.waypoints.here(c).keySet()))) {
            command("wp remove " + name);
        }
    }

    private long cropsAt(int x, int y, int z, boolean ripe) {
        return world.getServer().computeOnServer(server -> BlockPos.betweenClosedStream(x - 9, y, z - 9, x + 9, y, z + 9).filter(p -> {
            BlockState state = server.overworld().getBlockState(p);
            return state.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop && crop.isMaxAge(state) == ripe;
        }).count());
    }

    /** What someone in the middle of the game carries. */
    private void kit() {
        for (String item : List.of("iron_pickaxe", "iron_axe", "iron_shovel", "iron_sword", "cooked_beef 16", "dirt 32")) {
            server("give @p minecraft:" + item);
        }
    }

    private void lookFromAbs(int x, int y, int z, int tx, int ty, int tz) {
        server("gamemode spectator @p");
        server("tp @p " + x + " " + y + " " + z + " facing " + tx + " " + ty + " " + tz);
        context.waitTicks(20);
    }

    private void checkTouching(String block) {
        check("touching " + block, context.computeOnClient(c -> {
            // The player may stand on the edge of the block next to it.
            return BlockPos.betweenClosedStream(c.player.getBoundingBox().inflate(1))
                    .anyMatch(p -> BlockMatcher.matcher(block).test(c.level.getBlockState(p)));
        }));
    }

    /** A clean floating platform with the player at its start, so that no scenario affects the next. */
    private void arena() {
        server("difficulty peaceful");
        server("time set noon");
        server("kill @e[type=!minecraft:player]");
        server("gamemode survival @p");
        server("clear @p");
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().get(0);
            player.setHealth(player.getMaxHealth());
            player.getFoodData().setFoodLevel(20);
            player.getFoodData().setSaturation(5);
            player.clearFire();
        });
        server("fill -14 90 -14 14 100 14 minecraft:bedrock");
        server("fill -14 101 -14 14 115 14 minecraft:air");
        // Some scenarios need more room at this side.
        server("fill 15 90 -14 40 107 14 minecraft:air");
        // Carpets, torches and the like drop when what they rest on goes. The next scenario would pick them up.
        server("kill @e[type=minecraft:item]");
        server("tp @p 0.5 101 0.5 0 0");
        context.waitTicks(25);
        // Scenarios fill the same chests from the server, which nobody could remember.
        context.runOnClient(c -> PathwalkerClient.stock.clear());
        // A pause that was not over when a scenario failed.
        while (context.computeOnClient(c -> PathwalkerClient.walker.dropPaused())) { }
    }

    /** Runs a command and returns how many chests were opened for it. */
    private int opened(String name, String command, int limit) {
        Set<Integer> menus = new HashSet<>();
        watch = () -> context.runOnClient(c -> {
            if (c.player.containerMenu instanceof ChestMenu menu) {
                menus.add(menu.containerId);
            }
        });
        go(name, command, limit);
        watch = null;
        PathwalkerClient.LOGGER.info("SCENARIO {} opened {} chests", name, menus.size());
        return menus.size();
    }

    private void remembering() {
        scenario("remember what is in the chests", () -> {
            depot("remember");
            store(6, 1, 5, 4, "iron_ingot", 10);
            store(9, 1, 0, 2, "stick", 9);
            store(6, 1, -5, 0, "oak_planks", 12);
            store(0, 3, 6, 0, "bread", 3);
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            check("looks into all of them once", opened("look into the chests", "sortchests depot", 3000) >= 4);
            Map<String, Integer> all = storedInDepot();
            context.waitTicks(5);
            String known = context.computeOnClient(c -> {
                Map<String, Integer> items = new TreeMap<>();
                PathwalkerClient.stock.items(c, PathwalkerClient.waypoints.here(c).get("depot"))
                        .forEach((item, count) -> items.put(BuiltInRegistries.ITEM.getKey(item).getPath(), count));
                return items.toString();
            });
            check("knows what is in them: " + known, known.equals(all.toString()));
            check("nothing to sort without opening any", opened("sort again", "sortchests depot", 600) == 0);
            server("tp @p -11.5 101 -11.5");
            int opened = opened("craft from memory", "craft iron_pickaxe depot", 1500);
            check("only opens the chests it needs, " + opened, opened <= 4 && carried("iron_pickaxe") == 1);
            // The player moves something by hand.
            server("item replace entity @p hotbar.5 with minecraft:emerald 4");
            server("tp @p 0.5 101 3.5");
            context.waitTicks(5);
            context.runOnClient(c -> {
                BlockPos chest = new BlockPos(0, 103, 6);
                c.gameMode.useItemOn(c.player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(chest), Direction.NORTH, chest, false));
            });
            context.waitTicks(10);
            context.runOnClient(c -> c.gameMode.handleContainerInput(c.player.containerMenu.containerId, 59, 0,
                    net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, c.player));
            context.waitTicks(5);
            context.runOnClient(c -> c.player.closeContainer());
            context.waitTicks(5);
            String byHand = context.computeOnClient(c -> PathwalkerClient.stock.items(c, PathwalkerClient.waypoints.here(c).get("depot")).toString());
            check("saw what was put in by hand, " + byHand, byHand.contains("merald=4") && carried("emerald") == 0);
            // As if somebody else had been there.
            for (int[] chest : DEPOT) {
                server("data modify block " + chest[0] + " " + (Y + chest[1]) + " " + chest[2] + " Items set value []");
            }
            store(0, 3, 6, 5, "iron_ingot", 3);
            store(6, 1, 5, 8, "stick", 2);
            server("tp @p -11.5 101 -11.5");
            go("craft what is in another chest now", "craft iron_axe depot", 2000);
            check("found it in the other chest", carried("iron_axe") == 1);
            command("wp chests depot forget");
            store(9, 1, 0, 2, "stick", 9);
            store(9, 1, -1, 2, "iron_ingot", 9);
            go("look again", "sortchests depot", 3000);
            // Everything is in the first one now.
            server("setblock 9 101 0 minecraft:air");
            server("setblock 9 101 -1 minecraft:air");
            go("craft when a chest is gone", "craft iron_shovel depot", 2000);
            check("made it from the others", carried("iron_shovel") == 1);
            command("wp chests depot");
            command("wp chests depot forget");
            check("forgets", context.computeOnClient(c -> PathwalkerClient.stock.items(c, PathwalkerClient.waypoints.here(c).get("depot")).isEmpty()));
            command("wp remove depot");
        });

        scenario("remember what is in the barrels", () -> {
            depot("remember-barrels");
            barrels();
            store(6, 1, -5, 4, "iron_ingot", 10);
            store(0, 3, 6, 2, "stick", 9);
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            server("tp @p -11.5 101 -11.5");
            go("craft out of barrels", "craft iron_pickaxe depot", 1500);
            check("made it out of barrels " + storedInDepot(), carried("iron_pickaxe") == 1 && storedInDepot().equals(Map.of("iron_ingot", 7, "stick", 7)));
            go("look into all", "sortchests depot", 3000);
            context.waitTicks(10);
            context.runOnClient(c -> PathwalkerClient.stock.leave());
            context.waitTicks(5);
            server("tp @p -11.5 101 -11.5");
            int opened = opened("craft out of barrels again", "craft iron_axe depot", 1500);
            check("remembers the barrels between games, " + opened, opened <= 2 && carried("iron_axe") == 1);
            // By hand, into the one with a stone on it.
            server("item replace entity @p hotbar.5 with minecraft:emerald 4");
            server("tp @p 6.5 101 -2.5");
            context.waitTicks(5);
            context.runOnClient(c -> {
                BlockPos barrel = new BlockPos(6, 101, -5);
                c.gameMode.useItemOn(c.player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(barrel), Direction.SOUTH, barrel, false));
            });
            context.waitTicks(10);
            context.runOnClient(c -> c.gameMode.handleContainerInput(c.player.containerMenu.containerId, 59, 0,
                    net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, c.player));
            context.waitTicks(5);
            context.runOnClient(c -> c.player.closeContainer());
            context.waitTicks(5);
            String byHand = context.computeOnClient(c -> PathwalkerClient.stock.items(c, PathwalkerClient.waypoints.here(c).get("depot")).toString());
            check("saw what was put into the barrel by hand, " + byHand, byHand.contains("merald=4") && carried("emerald") == 0);
            command("wp chests depot");
            command("wp chests depot forget");
            // A hopper fills a barrel at any time.
            server("setblock 6 102 -5 minecraft:hopper[facing=down]");
            for (int[] chest : DEPOT) {
                server("data modify block " + chest[0] + " " + (Y + chest[1]) + " " + chest[2] + " Items set value []");
            }
            store(0, 3, 6, 2, "stick", 9);
            go("look at the barrel with a hopper", "sortchests depot", 3000);
            server("item replace block 6 102 -5 container.0 with minecraft:iron_ingot 1");
            context.waitTicks(60);
            go("craft with what the hopper put into the barrel", "craft iron_shovel depot", 2000);
            check("saw what the hopper put into the barrel", carried("iron_shovel") == 1);
            command("wp remove depot");
        });

        scenario("remember chests between games", () -> {
            depot("remember-file");
            store(6, 1, 5, 4, "iron_ingot", 10);
            store(9, 1, 0, 2, "diamond_sword[custom_name=\"Sting\",damage=5]", 1);
            store(6, 1, -5, 0, "oak_planks", 12);
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            fill(8, 1, -3, 8, 1, -3, "furnace[facing=west]");
            go("look before leaving", "sortchests depot", 3000);
            context.waitTicks(60);
            java.util.function.Function<Minecraft, String> all = c -> {
                var area = PathwalkerClient.waypoints.here(c).get("depot");
                return PathwalkerClient.stock.chests(c, area).stream().map(chest -> chest.halves() + " " + PathwalkerClient.stock.contents(chest).stream()
                                .map(s -> s + " " + s.getHoverName().getString() + " " + s.getDamageValue()).toList())
                        .sorted().toList() + " " + PathwalkerClient.stock.stations(c, area, Blocks.CRAFTING_TABLE) + PathwalkerClient.stock.stations(c, area, Blocks.FURNACE);
            };
            String before = context.computeOnClient(all::apply);
            context.runOnClient(c -> PathwalkerClient.stock.leave());
            String after = context.computeOnClient(all::apply);
            check("the same after reading it again, " + after, before.equals(after) && after.contains("Sting") && after.contains("x=8, y=101, z=3")
                    && after.contains("x=8, y=101, z=-3"));
            command("wp remove depot");
        });

        scenario("remember that a hopper fills a chest", () -> {
            depot("remember-hopper");
            fill(6, 2, 5, 6, 2, 5, "hopper[facing=down]");
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            store(6, 1, -5, 0, "stick", 12);
            go("look at the hopper", "sortchests depot", 3000);
            server("item replace block 6 102 5 container.0 with minecraft:iron_ingot 3");
            context.waitTicks(60);
            go("craft with what the hopper brought", "craft iron_pickaxe depot", 2000);
            check("saw what the hopper brought", carried("iron_pickaxe") == 1);
            command("wp remove depot");
        });

        scenario("remember it all from far away", () -> {
            depot("remember-far");
            store(6, 1, 5, 4, "iron_ingot", 3);
            store(9, 1, 0, 2, "stick", 2);
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            go("look before going far", "sortchests depot", 3000);
            int view = context.computeOnClient(c -> c.options.renderDistance().get());
            context.runOnClient(c -> c.options.renderDistance().set(5));
            for (int x = 15; x < 260; x += 50) {
                fill(x, 0, -2, x + 49, 0, 2, "bedrock");
                fill(x, 1, -2, x + 49, 3, 2, "air");
                server("tp @p " + (x + 45) + " 101 0.5");
                context.waitTicks(40);
            }
            check("the depot is out of sight", context.computeOnClient(c -> c.level.getChunkSource().getChunkNow(0, 0) == null));
            int opened = opened("craft from far away", "craft iron_pickaxe depot", 4000);
            check("got it all at the depot, " + opened, carried("iron_pickaxe") == 1 && opened == 1 && blocks("crafting_table", -14, 1, -14, 14, 4, 14) == 1);
            server("tp @p 255.5 101 0.5");
            context.waitTicks(60);
            server("give @p minecraft:stick 7");
            server("give @p minecraft:oak_planks 4");
            go("back to the table from far away", "craft ladder", 4000);
            check("used the table at home", carried("ladder") == 3 && carried("oak_planks") == 4
                    && context.computeOnClient(c -> c.player.getX()) < 14);
            context.runOnClient(c -> c.options.renderDistance().set(view));
            server("tp @p 0.5 101 0.5");
            context.waitTicks(60);
            fill(15, 0, -2, 110, 3, 2, "air");
            command("wp remove depot");
        });

        scenario("remember the crafting table and the furnace", () -> {
            depot("remember-stations");
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            fill(8, 1, -3, 8, 1, -3, "furnace[facing=west]");
            fill(15, 0, -2, 110, 0, 2, "bedrock");
            fill(15, 1, -2, 110, 3, 2, "air");
            context.waitTicks(30);
            server("tp @p 105.5 101 0.5");
            context.waitTicks(20);
            server("give @p minecraft:raw_iron 3");
            server("give @p minecraft:coal 2");
            server("give @p minecraft:stick 2");
            server("give @p minecraft:oak_planks 8");
            server("give @p minecraft:cobblestone 16");
            go("back to the furnace and the table", "craft iron_pickaxe", 3000);
            check("made it", carried("iron_pickaxe") == 1);
            check("no other table or furnace", carried("oak_planks") == 8 && carried("cobblestone") == 16
                    && blocks("crafting_table", -14, 1, -14, 110, 4, 14) == 1 && blocks("furnace", -14, 1, -14, 110, 4, 14) == 1);
            server("tp @p 105.5 101 0.5");
            command("goto set homerange 0");
            go("a table of its own", "craft ladder", 2000);
            server("give @p minecraft:stick 7");
            go("a table of its own again", "craft ladder", 2000);
            command("goto set homerange 300");
            long tables = blocks("crafting_table", -14, 1, -14, 110, 4, 14);
            check("made another table when told not to go back, " + tables + " and " + carried("ladder"), tables == 2 && carried("ladder") == 6);
            // Something is in the way of the ones at home.
            fill(105, 1, -2, 110, 3, 2, "air");
            fill(15, 1, -2, 110, 3, -2, "air");
            fill(95, 1, -2, 110, 1, 2, "air");
            server("clear @p");
            server("give @p minecraft:stick 7");
            server("give @p minecraft:oak_planks 4");
            fill(60, 1, -2, 60, 3, 2, "bedrock");
            fill(30, -10, -2, 45, 0, 2, "air");
            server("tp @p 105.5 101 0.5");
            context.waitTicks(20);
            tables = blocks("crafting_table", -14, 1, -14, 110, 4, 14);
            check("only the one at home is left, " + tables, tables == 1);
            go("no way back", "craft ladder", 3000);
            tables = blocks("crafting_table", -14, 1, -14, 110, 4, 14);
            check("made one after all, " + tables, carried("ladder") == 3 && tables == 2);
            server("tp @p 0.5 101 0.5");
            context.waitTicks(20);
            fill(15, 0, -14, 110, 3, 14, "air");
            command("wp remove depot");
        });
    }

    /** Turns the platform into a field of grass. */
    private void plenty(String where, String tool, String block, String item) {
        server("give @p " + tool);
        server("tp @p 0.5 101 0.5");
        go("mine 64 " + block + " in " + where, "mine " + block + " 64", 6000);
        check("64 " + item + " from " + where + ", " + carried(item), carried(item) >= 64);
    }

    private void meadow() {
        fill(-14, -2, -14, 14, -1, 14, "dirt");
        fill(-14, 0, -14, 14, 0, 14, "grass_block");
    }

    /** A meadow and a tower with a wide roof. */
    private SchematicFiles.Design highTower() {
        meadow();
        SchematicFiles.Design tower = new SchematicFiles.Design().box(1, 0, 1, 3, 11, 3, "stone_bricks").box(2, 0, 2, 2, 11, 2, "air")
                .box(0, 12, 0, 4, 12, 4, "oak_slab[type=top]").at(2, 11, 0, "stone_brick_stairs[facing=south,half=top]");
        tower.blocks.values().removeIf(BlockState::isAir);
        SchematicFiles.write("test/high.nbt", tower);
        return tower;
    }

    /** A meadow and a house with two floors and a steep roof. */
    private SchematicFiles.Design tallHouse() {
        meadow();
        SchematicFiles.Design house = new SchematicFiles.Design().box(1, 0, 0, 7, 7, 8, "bricks").box(2, 0, 1, 6, 7, 7, "air")
                .box(2, 3, 1, 6, 3, 7, "oak_planks").box(4, 0, 8, 4, 1, 8, "air").at(1, 5, 4, "glass").at(7, 5, 4, "glass");
        for (int i = 0; i < 4; i++) {
            house.box(i, 7 + i, 0, i, 7 + i, 8, "oak_stairs[facing=east]").box(8 - i, 7 + i, 0, 8 - i, 7 + i, 8, "oak_stairs[facing=west]");
            house.box(i + 1, 7 + i, 0, 7 - i, 7 + i, 0, "bricks").box(i + 1, 7 + i, 8, 7 - i, 7 + i, 8, "bricks");
        }
        house.box(4, 11, 0, 4, 11, 8, "oak_slab[type=bottom]");
        house.blocks.values().removeIf(BlockState::isAir);
        SchematicFiles.write("test/tall.schem", house);
        return house;
    }

    // A piece that lands on a ledge may stay there.
    private void scaffoldingIsBack(int count) {
        check("no scaffolding left standing", blocks("scaffolding", -14, 1, -14, 14, 20, 14) == 0);
        check("no blocks left standing around", blocks("dirt", -14, 1, -14, 14, 20, 14) == 0);
        check("scaffolding is back, " + carried("scaffolding") + " of " + count, carried("scaffolding") >= count - 2);
    }

    /** Two chests, a crafting table and a furnace around the waypoint "depot", at the end of a road away from the meadow. */
    private void storageArea() {
        fill(15, 0, -2, 40, 0, 2, "stone");
        fill(41, 0, -6, 52, 0, 6, "stone");
        server("setblock 48 101 3 minecraft:chest");
        server("setblock 48 101 -3 minecraft:chest");
        server("setblock 51 101 1 minecraft:crafting_table");
        server("setblock 51 101 -1 minecraft:furnace[facing=west]");
        command("wp add depot 46 101 0");
        command("wp protect depot 6");
    }

    /** A site and a storage area with planks and sand for a small greenhouse. */
    private void greenhouseSite(int sand) {
        meadow();
        storageArea();
        store(48, 1, -3, 20, "oak_planks", 64);
        store(48, 1, -3, 21, "oak_planks", 20);
        store(48, 1, -3, 22, "sand", Math.min(sand, 64));
        if (sand > 64) {
            store(48, 1, -3, 25, "sand", sand - 64);
        }
        store(48, 1, -3, 23, "coal", 20);
        server("give @p minecraft:dirt 30");
        command("wp add home 0 101 -7");
    }

    private void noStorageArea() {
        command("wp protect depot off");
        command("wp remove depot");
        fill(15, 0, -6, 52, 5, 6, "air");
    }

    /** Whether the only table and furnace are those of the storage area. */
    private boolean workshopOnly() {
        return blocks("crafting_table", -14, 1, -14, 52, 5, 14) == 1 && blocks("furnace", -14, 1, -14, 52, 5, 14) == 1
                && carried("crafting_table") == 0 && carried("furnace") == 0;
    }

    /** A walled field on which monsters stay alive. */
    private void night() {
        meadow();
        pen();
        server("time set midnight");
        server("difficulty easy");
        context.waitTicks(5);
    }

    private void hunger(int food) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().get(0);
            player.getFoodData().setFoodLevel(food);
            player.getFoodData().setSaturation(0);
            // What earlier walking has used up is kept in a hidden number. Left alone, the level could drop by one a few
            // steps into the scenario, which is one point too hungry for what is tested.
            player.getFoodData().addExhaustion(-4);
        });
        context.waitTicks(10);
    }

    /** How many mobs of a kind the player has killed so far. */
    private int killed(EntityType<?> type) {
        return world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().get(0).getStats()
                .getValue(Stats.ENTITY_KILLED.get(type)));
    }

    /** Where the ones are that are left, and whom they are after. */
    private String zombies() {
        return world.getServer().computeOnServer(server -> {
            StringBuilder text = new StringBuilder();
            for (var e : server.overworld().getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.Mob mob) {
                    text.append(mob.blockPosition().toShortString()).append(" after ").append(mob.getTarget()).append("; ");
                }
            }
            return text.toString();
        });
    }

    private long mobs(String type) {
        return context.computeOnClient(c -> {
            long count = 0;
            for (var e : c.level.entitiesForRendering()) {
                count += e.isAlive() && e.getType() == BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace(type)) ? 1 : 0;
            }
            return count;
        });
    }

    private void pen() {
        fill(-14, 1, -14, 14, 2, -14, "bedrock");
        fill(-14, 1, 14, 14, 2, 14, "bedrock");
        fill(-14, 1, -14, -14, 2, 14, "bedrock");
        fill(14, 1, -14, 14, 2, 14, "bedrock");
    }

    private void giveHouse() {
        for (String item : List.of("oak_planks 84", "oak_log 12", "chest 2", "furnace", "crafting_table", "oak_door",
                "white_bed")) {
            server("give @p minecraft:" + item);
        }
    }

    /** Checks every part of a starter home built around this place. */
    private void house(String name, int x, int y, int z) {
        check(name + ": 84 planks", blocks("oak_planks", x - 2, y - 1, z - 2, x + 2, y + 3, z + 2) == 84);
        check(name + ": 12 logs", blocks("oak_log", x - 2, y, z - 2, x + 2, y + 2, z + 2) == 12);
        for (int dx = -2; dx <= 2; dx += 4) {
            for (int dz = -2; dz <= 2; dz += 4) {
                block(name + ": upright log", x + dx, y + 2, z + dz, "oak_log}[axis=y]");
            }
        }
        block(name + ": furnace", x + 1, y, z + 1, "furnace}[facing=west");
        block(name + ": chest", x + 1, y, z, "chest}[facing=west,type=left");
        block(name + ": other half", x + 1, y, z - 1, "chest}[facing=west,type=right");
        block(name + ": table", x - 1, y, z + 1, "crafting_table");
        check(name + ": bed", context.computeOnClient(c -> c.level.getBlockState(new BlockPos(x - 1, Y + y, z - 1))
                .toString().contains("_bed}[facing=north,occupied=false,part=head]")));
        block(name + ": door", x, y, z + 2, "oak_door");
        check(name + ": nothing else inside", blocks("air", x - 1, y, z - 1, x + 1, y + 2, z + 1) == 27 - 6);
    }

    private void lookFrom(int x, int y, int z, int tx, int ty, int tz) {
        server("tp @p " + x + ".5 " + (Y + y) + " " + z + ".5 facing " + tx + " " + (Y + ty) + " " + tz);
        context.waitTicks(20);
    }

    private static Schematic read(String file) {
        try {
            return Schematic.load(file);
        } catch (Schematic.Unreadable e) {
            throw new IllegalStateException(e.getMessage());
        }
    }

    /** Gives the player exactly what a building takes. */
    private void supply(SchematicFiles.Design design) {
        Map<String, Integer> items = new TreeMap<>();
        for (BlockState state : design.blocks.values()) {
            String text = state.toString();
            if (!text.contains("half=upper") && !text.contains("part=head")) {
                Blueprint.materials(Blocks.AIR.defaultBlockState(), state).forEach((item, count) ->
                        items.merge(BuiltInRegistries.ITEM.getKey(item).toString(), count, Integer::sum));
            }
        }
        items.forEach((item, count) -> server("give @p " + item + " " + count));
    }

    /** Checks every block of a building with its middle at this place. */
    private void built(String name, SchematicFiles.Design design, String file, int degrees, int x, int y, int z) {
        // A door that the player has just gone through closes a little later.
        context.waitTicks(45);
        Schematic schematic = read(file).rotated(degrees == 90 ? net.minecraft.world.level.block.Rotation.CLOCKWISE_90
                : net.minecraft.world.level.block.Rotation.NONE);
        Blueprint blueprint = new Blueprint(schematic, new BlockPos(x, Y + y, z));
        List<String> problems = world.getServer().computeOnServer(server -> {
            List<String> found = new ArrayList<>();
            blueprint.plan().forEach((pos, wanted) -> {
                BlockState there = server.overworld().getBlockState(pos);
                boolean expected = degrees != 0 || design.blocks.containsValue(wanted);
                if (expected && Blueprint.status(there, wanted) != Blueprint.Status.DONE) {
                    found.add(pos.toShortString() + " " + there + " instead of " + wanted);
                } else if (expected && !wanted.is(Blocks.IRON_TRAPDOOR) && (wanted.getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                        || wanted.getBlock() instanceof net.minecraft.world.level.block.TrapDoorBlock
                        || wanted.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock)
                        && there.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN)
                        != wanted.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN)) {
                    found.add(pos.toShortString() + " open " + there.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN));
                }
            });
            return found;
        });
        check(name + ": all " + blueprint.plan().size() + " blocks are right " + problems.stream().limit(6).toList(), problems.isEmpty());
    }

    private String buildProblem(String waypoint) {
        return context.computeOnClient(c -> {
            var w = PathwalkerClient.waypoints.here(c).get(waypoint);
            return new BuildingJob(PathwalkerClient.walker, PathwalkerClient.config, PathwalkerClient.waypoints,
                    Recipes.of(c).planner(), waypoint, w, new House(new BlockPos(w.x(), w.y(), w.z())), null).problem(c.player);
        });
    }

    private void wall(String block) {
        fill(5, 1, -14, 5, 14, 14, block);
    }

    private void fill(int x1, int y1, int z1, int x2, int y2, int z2, String block) {
        server("fill " + x1 + " " + (Y + y1) + " " + z1 + " " + x2 + " " + (Y + y2) + " " + z2 + " minecraft:" + block);
        world.getConnection().waitForClientboundPackets();
    }

    /** Takes a picture for a person to look at, when asked for with -Pphotos. */
    private Set<BlockPos> exposed(String name) {
        return context.computeOnClient(c -> Set.copyOf(PathwalkerClient.exposer.shown("minecraft:" + name)));
    }

    private void photo(String name) {
        if (PHOTOS) {
            boolean before = Drawing.enabled;
            Drawing.enabled = true;
            context.waitTicks(20);
            context.takeScreenshot(name);
            Drawing.enabled = before;
        }
    }

    private void server(String command) {
        world.getServer().runCommand(command);
        world.getConnection().waitForClientboundPackets();
    }

    private void command(String command) {
        context.runOnClient(c -> c.player.connection.sendCommand(command));
        context.waitTick();
    }

    /** Makes a trip to a block in the first row and returns how long it took. */
    /** Puts the player on an animal that is ready to ride. */
    private void mount(String kind, double speed, double jump) {
        String at = context.computeOnClient(c -> c.player.getX() + " " + c.player.getY() + " " + c.player.getZ());
        server("summon minecraft:" + kind + " " + at + " {Tame:1b,equipment:{saddle:{id:\"minecraft:saddle\"}},attributes:[{id:\"minecraft:movement_speed\",base:"
                + speed + "},{id:\"minecraft:jump_strength\",base:" + jump + "}]}");
        context.waitTicks(5);
        server("ride @p mount @e[type=minecraft:" + kind + ",limit=1,sort=nearest]");
        context.waitTicks(10);
        check("sits on a " + kind, context.computeOnClient(c -> Riding.horse(c.player) != null));
    }

    /** A trip on the horse, which ends with the horse over the target. */
    private int ride(String name, String command, int x, int y, int z, int limit) {
        float[] health = new float[1];
        float before = context.computeOnClient(c -> Riding.horse(c.player).getHealth());
        go(name, command, limit);
        String end = context.computeOnClient(c -> {
            health[0] = Riding.horse(c.player) == null ? 0 : Riding.horse(c.player).getHealth();
            return c.player.position().toString();
        });
        check(name + " on the horse there, " + end, context.computeOnClient(c -> Riding.horse(c.player) != null
                && Math.abs(c.player.getX() - x - 0.5) < 1.5 && Math.abs(c.player.getZ() - z - 0.5) < 1.5
                && Math.abs(Riding.horse(c.player).getY() - y) < 1));
        check(name + " horse was not hurt", health[0] >= before);
        PathwalkerClient.LOGGER.info("SCENARIO {} took {} ticks", name, lastTicks);
        return lastTicks;
    }

    private int timed(String name, String command, int x) {
        go(name, command, 1200);
        int y = Integer.parseInt(command.split(" ")[3]);
        at(name, x, y, Integer.parseInt(command.split(" ")[4]));
        PathwalkerClient.LOGGER.info("SCENARIO {} took {} ticks", name, lastTicks);
        return lastTicks;
    }

    /** Pixels in the exact colour of the path line, away from the hotbar. */
    private int drawn() {
        // The chat covers part of the path.
        context.runOnClient(c -> c.gui.hud.getChat().clearMessages(true));
        context.waitTick();
        try {
            BufferedImage image = ImageIO.read(context.takeScreenshot("path-check").toFile());
            int count = 0;
            for (int y = image.getHeight() / 5; y < image.getHeight() * 2 / 3; y++) {
                for (int x = image.getWidth() / 10; x < image.getWidth() * 2 / 3; x++) {
                    int c = image.getRGB(x, y), r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
                    if (Math.abs(r - 0x33) < 12 && Math.abs(g - 0xCC) < 12 && b > 243) {
                        count++;
                    }
                }
            }
            PathwalkerClient.LOGGER.info("SCENARIO {} path pixels", count);
            return count;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Five chests worth of room around a waypoint called depot: two small ones, a large one and one that is up high.
     * Also containers that must be left alone: a trapped chest, an ender chest and a chest outside the area.
     */
    private void depot(String name) {
        PathwalkerClient.LOGGER.info("Setting up a depot for {}", name);
        server("setblock 6 101 5 minecraft:chest");
        server("setblock 6 101 -5 minecraft:chest[facing=south]");
        server("setblock 9 101 0 minecraft:chest[facing=west,type=left]");
        server("setblock 9 101 -1 minecraft:chest[facing=west,type=right]");
        fill(0, 1, 6, 0, 2, 6, "stone");
        server("setblock 0 103 6 minecraft:chest");
        // In the way of getting to these.
        server("setblock 3 101 7 minecraft:trapped_chest");
        server("setblock 4 101 7 minecraft:ender_chest");
        server("setblock -10 101 10 minecraft:chest");
        command("wp add depot 5 101 0");
        command("wp protect depot 7");
    }

    /** Turns two of the small chests of the depot into barrels, one of them with a block on top that would keep a chest shut. */
    private void barrels() {
        server("setblock 6 101 -5 minecraft:barrel[facing=up]");
        server("setblock 6 102 -5 minecraft:stone");
        server("setblock 0 103 6 minecraft:barrel[facing=north]");
        context.waitTicks(5);
    }

    /** Checks that this many diamonds are mined, and that nothing is made of them before all of them are. */
    private void oneTrip(String name, String command, int limit, int diamonds) {
        boolean[] early = new boolean[1];
        long left = blocks("diamond_ore", -14, 1, -14, 14, 1, 14) - diamonds;
        watch = () -> early[0] |= blocks("diamond_ore", -14, 1, -14, 14, 1, 14) > left && context.computeOnClient(c -> c.player.getInventory().getNonEquipmentItems()
                .stream().anyMatch(i -> BuiltInRegistries.ITEM.getKey(i.getItem()).getPath().matches("diamond_.+")));
        go(name, command, limit);
        watch = null;
        long over = blocks("diamond_ore", -14, 1, -14, 14, 1, 14) - left;
        check(name + ": as many as it takes, " + -over + " too many", over == 0);
        check(name + ": everything was mined before anything was made", !early[0]);
    }

    private void store(int x, int y, int z, int slot, String item, int count) {
        server("item replace block " + x + " " + (Y + y) + " " + z + " container." + slot + " with minecraft:" + item + " " + count);
    }

    private static final int[][] DEPOT = {{6, 1, 5}, {6, 1, -5}, {9, 1, 0}, {9, 1, -1}, {0, 3, 6}};

    /** Fills slots of the depot all over the place. Returns how many there are of everything. */
    private Map<String, Integer> mess(int slots) {
        String[] kinds = {"cobblestone", "oak_log", "diamond", "iron_ingot", "bread", "egg", "stick", "iron_sword", "dirt",
                "oak_planks", "ender_pearl", "wheat", "bone"};
        java.util.Random random = new java.util.Random(4);
        List<Integer> places = new ArrayList<>();
        for (int i = 0; i < 5 * 27; i++) {
            places.add(i);
        }
        java.util.Collections.shuffle(places, random);
        for (int place : places.subList(0, slots)) {
            String kind = kinds[random.nextInt(kinds.length)];
            int most = kind.equals("iron_sword") ? 1 : kind.equals("egg") || kind.equals("ender_pearl") ? 16 : 64;
            int[] chest = DEPOT[place / 27];
            store(chest[0], chest[1], chest[2], place % 27, kind, random.nextBoolean() ? most : 1 + random.nextInt(most));
        }
        context.waitTicks(2);
        return storedInDepot();
    }

    /** What is in one half of a chest. */
    private Map<String, Integer> stored(int x, int y, int z) {
        return world.getServer().computeOnServer(server -> {
            Map<String, Integer> all = new TreeMap<>();
            var chest = (Container) server.overworld().getBlockEntity(new BlockPos(x, Y + y, z));
            for (int i = 0; i < chest.getContainerSize(); i++) {
                ItemStack stack = chest.getItem(i);
                if (!stack.isEmpty()) {
                    all.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath(), stack.getCount(), Integer::sum);
                }
            }
            return all;
        });
    }

    private Map<String, Integer> storedInDepot() {
        Map<String, Integer> all = new TreeMap<>();
        for (int[] chest : DEPOT) {
            stored(chest[0], chest[1], chest[2]).forEach((kind, count) -> all.merge(kind, count, Integer::sum));
        }
        return all;
    }

    /** Whether the server and the client agree on what the player has and which menu is open. */
    private void inStep(String name) {
        // The server has to know first that the chest is closed.
        context.waitTicks(5);
        server("item replace entity @p inventory.26 with minecraft:clay_ball 5");
        context.waitTicks(3);
        check(name + ": server and client agree, " + world.getServer().computeOnServer(server ->
                server.getPlayerList().getPlayers().get(0).containerMenu.getClass().getSimpleName()), carried("clay_ball") == 5);
        server("item replace entity @p inventory.26 with minecraft:air");
        context.waitTicks(3);
    }

    private long filled() {
        return context.computeOnClient(c -> c.player.getInventory().getNonEquipmentItems().stream().filter(stack -> !stack.isEmpty()).count());
    }

    /** Checks that nothing got lost and that every kind is in one piece in every chest, without gaps. */
    private void sorted(String name, Map<String, Integer> all) {
        context.waitTicks(5);
        check(name + ": nothing is lost", storedInDepot().equals(all));
        Map<String, Integer> places = new TreeMap<>();
        boolean neat = true;
        for (int[][] halves : new int[][][] {{DEPOT[0]}, {DEPOT[1]}, {DEPOT[3], DEPOT[2]}, {DEPOT[4]}}) {
            List<String> slots = world.getServer().computeOnServer(server -> {
                List<String> found = new ArrayList<>();
                for (int[] half : halves) {
                    var chest = (Container) server.overworld().getBlockEntity(new BlockPos(half[0], Y + half[1], half[2]));
                    for (int i = 0; i < chest.getContainerSize(); i++) {
                        found.add(chest.getItem(i).isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(chest.getItem(i).getItem()).getPath());
                    }
                }
                return found;
            });
            List<String> runs = new ArrayList<>();
            for (String slot : slots) {
                if (runs.isEmpty() || !runs.getLast().equals(slot)) {
                    runs.add(slot);
                }
            }
            PathwalkerClient.LOGGER.info("SCENARIO chest: {}", runs);
            // Empty slots only at the end.
            neat &= runs.indexOf("") < 0 || runs.indexOf("") == runs.size() - 1;
            runs.stream().filter(kind -> !kind.isEmpty()).forEach(kind -> places.merge(kind, 1, Integer::sum));
        }
        check(name + ": no gaps", neat);
        check(name + ": the same things are together " + places, places.values().stream().mapToInt(n -> n - 1).sum() <= 3);
    }

    /** Opens a screen, or closes the one that is open. */
    private void behind(Supplier<Screen> screen) {
        context.setScreen(screen);
        context.waitTicks(2);
    }

    /** Checks that nothing is placed or taken away at the same place again and again. */
    private void repeats(String name, String command, int limit) {
        repeats(name, command, limit, 4);
    }

    /** @param most how often the same place may change */
    private void repeats(String name, String command, int limit, int most) {
        Map<BlockPos, BlockState> last = new HashMap<>();
        Map<BlockPos, Integer> changes = new HashMap<>();
        watch = () -> context.runOnClient(c -> BlockPos.betweenClosed(-14, Y + 1, -14, 14, Y + 16, 14).forEach(p -> {
            BlockState now = c.level.getBlockState(p), before = last.put(p.immutable(), now);
            if (before != null && !before.is(now.getBlock())) {
                changes.merge(p.immutable(), 1, Integer::sum);
            }
        }));
        go(name, command, limit);
        watch = null;
        List<String> often = changes.entrySet().stream().filter(e -> e.getValue() > most).map(e -> e.getKey().toShortString() + " " + e.getValue() + " times").toList();
        PathwalkerClient.LOGGER.info("SCENARIO {} changes at {} places", changes.values().stream().mapToInt(n -> n).sum(), changes.size());
        check("nothing is done over and over: " + often, often.isEmpty());
    }

    /** Checks that a build ends by itself without taking its own blocks out again and again, and says how much of it stands. */
    private void keeps(String name, String command, SchematicFiles.Design design, int limit, int most) {
        int left = context.computeOnClient(c -> c.player.getInventory().countItem(net.minecraft.world.item.Items.OAK_PLANKS));
        long before = blocks("oak_planks", -14, 1, -14, 14, 16, 14);
        repeats(name, command, limit, most);
        context.waitTicks(40);
        long there = blocks("oak_planks", -14, 1, -14, 14, 16, 14);
        long planned = design.blocks.values().stream().filter(b -> b.is(Blocks.OAK_PLANKS)).count();
        int carried = context.computeOnClient(c -> c.player.getInventory().countItem(net.minecraft.world.item.Items.OAK_PLANKS));
        PathwalkerClient.LOGGER.info("SCENARIO {}: {} of {} stand, {} carried, health {}", name, there, planned, carried, lowestHealth);
        check(name + " loses nothing, " + there + " stand and " + carried + " carried", there + carried == before + left);
    }

    /** Checks that only blocks that were lined up are broken, and notes the size of each batch when it begins. */
    private void queues(String name, String command, String block, int limit) {
        batches.clear();
        List<String> others = new ArrayList<>();
        Set<BlockPos> all = new HashSet<>();
        Map<BlockPos, Integer> seen = new HashMap<>();
        int[] tick = {0};
        BlockPos.betweenClosedStream(-14, Y + 1, -14, 14, Y + 14, 14).filter(p -> isThere(p, block)).forEach(p -> all.add(p.immutable()));
        watch = () -> {
            tick[0]++;
            List<BlockPos> queue = context.computeOnClient(c -> List.copyOf(PathwalkerClient.walker.queue()));
            if (!queue.isEmpty() && queue.stream().noneMatch(seen::containsKey)) {
                batches.add(queue.size());
            }
            queue.forEach(p -> seen.put(p, tick[0]));
            all.removeIf(p -> {
                boolean gone = !isThere(p, block);
                if (gone && !seen.containsKey(p)) {
                    others.add(p.toShortString());
                }
                return gone;
            });
        };
        go(name, command, limit);
        watch = null;
        check("nothing else was broken: " + others, others.isEmpty());
    }

    private boolean isThere(BlockPos p, String block) {
        return context.computeOnClient(c -> BlockMatcher.matcher("minecraft:" + block).test(c.level.getBlockState(p)));
    }

    /** A small tree with two logs. */
    private void tree(String kind, int x, int y, int z) {
        fill(x - 1, y + 2, z - 1, x + 1, y + 2, z + 1, kind + "_leaves");
        fill(x, y, z, x, y + 1, z, kind + "_log");
    }

    /** Trees that are always the same: x, z and how many logs high. */
    private void grove(int[][] trees) {
        for (int[] t : trees) {
            fill(t[0] - 2, t[2] - 2, t[1] - 2, t[0] + 2, t[2] - 1, t[1] + 2, "oak_leaves[persistent=true]");
            fill(t[0] - 1, t[2], t[1] - 1, t[0] + 1, t[2] + 1, t[1] + 1, "oak_leaves[persistent=true]");
            fill(t[0], 1, t[1], t[0], t[2], t[1], "oak_log");
        }
        server("give @p minecraft:iron_axe");
        command("goto set range 40");
    }

    /** Checks that no second tree is begun while there is something left of another. */
    private void trees(String name, String command, int[][] trees, int limit) {
        long[] whole = Arrays.stream(trees).mapToLong(this::logs).toArray();
        List<String> begun = new ArrayList<>();
        watch = () -> {
            List<String> open = new ArrayList<>();
            for (int i = 0; i < trees.length; i++) {
                long left = logs(trees[i]);
                if (left > 0 && left < whole[i]) {
                    open.add(trees[i][0] + " " + trees[i][1] + ": " + left);
                }
            }
            if (open.size() > 1 && !begun.contains(open.toString())) {
                begun.add(open.toString());
            }
        };
        go(name, command, limit);
        command("goto set range unlimited");
        watch = null;
        check(name + ": one tree at a time " + begun, begun.isEmpty());
    }

    /** Cuts two trees of a kind that grew by chance and checks that nothing of them stays. */
    private void wholeTrees(String kind) {
        meadow();
        server("fill -14 116 -14 14 145 14 minecraft:air");
        server("place feature minecraft:" + kind + " 5 101 5");
        server("place feature minecraft:" + kind + " -7 101 -5");
        context.waitTicks(10);
        List<String> before = logsLeft();
        PathwalkerClient.LOGGER.info("SCENARIO {} has {} logs {}", kind, before.size(), before);
        check(kind + " grew", before.size() > 3);
        server("give @p minecraft:iron_axe 1");
        command("goto set range 40");
        // It has enough before the end of the second tree, and still has to finish it.
        run("whole tree " + kind, "mine #minecraft:logs " + (kind.startsWith("mega") ? before.size() : before.size() / 2 + 1), 12_000);
        check("whole tree " + kind + " was survived", lowestHealth > 12);
        command("goto set range unlimited");
        List<String> left = logsLeft();
        Set<String> untouched = new HashSet<>(left);
        for (boolean west : new boolean[] {false, true}) {
            List<String> tree = before.stream().filter(p -> isWest(p) == west).toList();
            long rest = tree.stream().filter(untouched::contains).count();
            check(kind + " at " + (west ? -7 : 5) + ": " + rest + " of " + tree.size() + " logs left " + left + " with the player at "
                    + context.computeOnClient(c -> c.player.position()) + " and " + droppedLogs(), rest == 0 || rest == tree.size());
        }
        check(kind + ": " + left.size() + " left of " + before.size(), left.isEmpty() || left.stream().allMatch(p -> isWest(p) == isWest(left.get(0))));
    }

    /** The same with a task that needs only a few logs. A tree is finished or not begun. */
    private void craftWholeTrees(String kind) {
        meadow();
        server("fill -14 116 -14 14 145 14 minecraft:air");
        server("place feature minecraft:" + kind + " 5 101 5");
        server("place feature minecraft:" + kind + " -7 101 -5");
        context.waitTicks(10);
        List<String> before = logsLeft();
        server("give @p minecraft:iron_axe 1");
        server("give @p minecraft:crafting_table 1");
        command("goto set range 40");
        run("chest from " + kind, "craft chest", 12_000);
        command("goto set range unlimited");
        check(kind + " gave a chest", carried("chest") == 1);
        check("chest from " + kind + " was survived", lowestHealth > 12);
        List<String> left = logsLeft();
        for (boolean west : new boolean[] {false, true}) {
            long whole = before.stream().filter(p -> isWest(p) == west).count();
            long rest = left.stream().filter(p -> isWest(p) == west).count();
            check("crafting with " + kind + " at " + (west ? -7 : 5) + ": " + rest + " of " + whole + " logs left " + left, rest == 0 || rest == whole);
        }
    }

    /** Whether a log belongs to the tree at -7 and not to the one at 5. */
    private static boolean isWest(String log) {
        return Integer.parseInt(log.split(", ")[0]) < -1;
    }

    private List<String> logsLeft() {
        return context.computeOnClient(c -> BlockPos.betweenClosedStream(-20, Y + 1, -20, 20, Y + 45, 20)
                .filter(p -> c.level.getBlockState(p).is(BlockTags.LOGS)).map(BlockPos::toShortString).toList());
    }

    private String droppedLogs() {
        return context.computeOnClient(c -> {
            List<String> items = new ArrayList<>();
            for (var e : c.level.entitiesForRendering()) {
                if (e instanceof net.minecraft.world.entity.item.ItemEntity item && item.getItem().is(net.minecraft.tags.ItemTags.LOGS)) {
                    items.add(item.blockPosition().toShortString() + " x" + item.getItem().getCount());
                }
            }
            return "dropped " + items;
        });
    }

    private long logs(int[] tree) {
        return context.computeOnClient(c -> BlockPos.betweenClosedStream(tree[0], Y + 1, tree[1], tree[0], Y + 14, tree[1])
                .filter(p -> c.level.getBlockState(p).is(BlockTags.LOGS)).count());
    }

    private void go(String name, String command, int limit) {
        run(name, command, limit);
        check(name + " was not hurt", lowestHealth == 20 && lowestAir > 0);
    }

    /** Like {@link #go}, but getting hurt is fine as long as the player lives and finishes. */
    private void fight(String name, String command, int limit) {
        run(name, command, limit);
        check(name + " was survived", lowestHealth > 6);
    }

    /** Pauses what is going on, goes to a corner of the arena, does something there and lets it go on. */
    private void takeOver() {
        if (!context.computeOnClient(c -> PathwalkerClient.walker.active() && Riding.horse(c.player) == null && !c.player.isFallFlying())) {
            return;
        }
        String before = context.computeOnClient(c -> PathwalkerClient.walker.pausedTitle());
        command("pause");
        boolean paused = context.computeOnClient(c -> PathwalkerClient.walker.pausedTitle()) != before;
        for (int i = 0; i < 1000 && !paused && context.computeOnClient(c -> PathwalkerClient.walker.active() || PathwalkerClient.procedure.active()); i++) {
            context.waitTick();
            paused = context.computeOnClient(c -> PathwalkerClient.walker.pausedTitle()) != before;
        }
        if (!paused) {
            // It was just over.
            return;
        }
        String held = context.computeOnClient(c -> (PathwalkerClient.walker.active() ? "active " : "") + (c.gui.screen() != null ? c.gui.screen().getClass().getSimpleName() + " " : "")
                + (c.player.containerMenu != c.player.inventoryMenu ? "container " : "") + (c.options.keyUp.isDown() ? "up " : "") + (c.options.keyAttack.isDown() ? "attack " : "")
                + (c.options.keyUse.isDown() ? "use " : "") + (c.options.keyShift.isDown() ? "shift" : ""));
        check("lets go of everything when paused " + held, held.isEmpty());
        context.waitTicks(3);
        String corner = context.computeOnClient(c -> {
            for (int[] p : new int[][] {{-13, -13}, {13, 13}, {-13, 13}, {13, -13}, {0, 0}}) {
                BlockPos feet = new BlockPos(p[0], Y + 1, p[1]);
                if (c.level.getBlockState(feet).isAir() && c.level.getBlockState(feet.above()).isAir() && !c.level.getBlockState(feet.below()).isAir()) {
                    return p[0] + 0.5 + " " + (Y + 1) + " " + (p[1] + 0.5);
                }
            }
            return "";
        });
        // Every other time it stays where it is.
        away = !away;
        if (away && !corner.isEmpty()) {
            server("tp @p " + corner);
        }
        context.waitTicks(8);
        command("resume");
        check("goes on after a pause", context.computeOnClient(c -> PathwalkerClient.walker.pausedTitle()) == before);
    }

    private void run(String name, String command, int limit) {
        context.waitTicks(5);
        command(command);
        int ticks = 0;
        // Generating chunks takes real time, of which there is little in a tick here.
        long end = System.nanoTime() + limit * 50_000_000L;
        int nextPause = pauses;
        if (pauses > 0) {
            // The way back takes time as well.
            limit *= 4;
        }
        lowestHealth = 20;
        lowestAir = 300;
        wetDigging = 0;
        hardestOnField = 0;
        nearestMob = 1000;
        while (isBusy()) {
            boolean looking = context.computeOnClient(c -> PathwalkerClient.walker.looksForTarget());
            if (looking ? System.nanoTime() > end : ticks++ >= limit) {
                break;
            }
            context.waitTick();
            if (pauses > 0 && ticks >= nextPause && !context.computeOnClient(c -> PathwalkerClient.walker.isGoingBack())) {
                takeOver();
                nextPause = ticks + pauses;
            }
            if (watch != null) {
                watch.run();
            }
            if (probe != null) {
                probe.sample();
                if (PHOTOS && EVERY > 0 && probe.ticks % EVERY == EVERY / 2) {
                    photo(probe.name.replace(' ', '-') + "-" + probe.ticks);
                }
            }
            if (surprise != null && context.computeOnClient(c -> c.player.getX()) >= surpriseAt) {
                surprise.run();
                surprise = null;
            }
            if (ticks == 60 && name.startsWith("terrain")) {
                photo(name.replaceAll("[^a-z0-9-]+", "-"));
            }
            context.runOnClient(c -> {
                if (c.player.getHealth() < lastHealth) {
                    PathwalkerClient.LOGGER.info("HURT {} to {} during {}:", lastHealth, c.player.getHealth(), name);
                    recent.forEach(line -> PathwalkerClient.LOGGER.info("HURT   {}", line));
                }
                lastHealth = c.player.getHealth();
                recent.add(String.format("%.2f %.2f %.2f ground %s fall %.1f | %s | %s", c.player.getX(), c.player.getY(), c.player.getZ(),
                        c.player.onGround(), c.player.fallDistance, PathwalkerClient.walker.trace(), PathwalkerClient.walker.ahead()));
                if (recent.size() > 50) {
                    recent.remove();
                }
                lowestHealth = Math.min(lowestHealth, c.player.getHealth());
                lowestAir = Math.min(lowestAir, c.player.getAirSupply());
                if (c.player.onGround() && c.level.getBlockState(c.player.getOnPos()).is(Blocks.FARMLAND)) {
                    if (highest - c.player.getY() > 0.5) {
                        PathwalkerClient.LOGGER.info("FIELD hit from {} during {}:", highest - c.player.getY(), name);
                        recent.forEach(line -> PathwalkerClient.LOGGER.info("FIELD   {}", line));
                    }
                    hardestOnField = Math.max(hardestOnField, highest - c.player.getY());
                }
                highest = c.player.onGround() || c.player.isInWater() ? c.player.getY() : Math.max(highest, c.player.getY());
                wetDigging += c.gameMode.isDestroying() && c.player.isUnderWater() ? 1 : 0;
                for (var e : c.level.entitiesForRendering()) {
                    if (e instanceof Enemy) {
                        nearestMob = Math.min(nearestMob, e.distanceTo(c.player));
                    }
                }
            });
        }
        surprise = null;
        lastTicks = ticks;
        PathwalkerClient.LOGGER.info("SCENARIO {} took {} ticks, lowest health {}, lowest air {}, digging under water {}", name, ticks,
                lowestHealth, lowestAir, wetDigging);
        if (isBusy()) {
            photo(name.replace(' ', '-'));
            check(name + " finished in time at " + context.computeOnClient(c -> c.player.position()), false);
            command("goto stop");
        }
    }

    // Pausing

    /** Starts something and lets this many ticks pass. */
    private void begin(String command, int ticks) {
        context.waitTicks(5);
        command(command);
        for (int i = 0; i < 2000 && !context.computeOnClient(c -> PathwalkerClient.walker.active()); i++) {
            context.waitTick();
        }
        context.waitTicks(ticks);
    }

    /** Pauses what is going on, and waits until the player has control. */
    private void pause(String name) {
        command("pause");
        waitForControl(name);
    }

    private void waitForControl(String name) {
        int waited = 0;
        while (waited < 400 && context.computeOnClient(c -> PathwalkerClient.walker.active())) {
            context.waitTick();
            waited++;
        }
        check(name + ": paused after " + waited + " ticks", context.computeOnClient(c -> !PathwalkerClient.walker.active()
                && PathwalkerClient.walker.pausedTitle() != null && c.gui.screen() == null && c.player.containerMenu == c.player.inventoryMenu));
    }

    private boolean isBusy() {
        return context.computeOnClient(c -> PathwalkerClient.walker.active() || PathwalkerClient.procedure.active() && !PathwalkerClient.procedure.isPaused());
    }

    private static int total(Map<String, Integer> all) {
        return all.values().stream().mapToInt(i -> i).sum();
    }

    private String pausedTitle() {
        return context.computeOnClient(c -> PathwalkerClient.walker.pausedTitle());
    }

    private void ironFromNothing() {
        meadow();
        server("fill -14 90 -14 14 97 14 minecraft:stone");
        server("place feature minecraft:oak 9 " + (Y + 1) + " -9");
        server("place feature minecraft:oak 9 " + (Y + 1) + " 0");
        fill(-9, 0, 4, -8, 0, 5, "iron_ore");
        go("craft from nothing", "craft iron_pickaxe", 6000);
        check("an iron pickaxe", carried("iron_pickaxe") == 1);
        check("made the stone one on the way", carried("stone_pickaxe") == 1);
        check("one furnace", blocks("furnace", -14, -10, -14, 14, 5, 14) == 1);
        photo("craft-from-nothing");
    }

    private void putsAway() {
        depot("puts-away");
        store(6, 1, 5, 3, "cobblestone", 40);
        store(6, 1, -5, 0, "oak_log", 1);
        server("give @p minecraft:diamond_pickaxe");
        server("item replace entity @p hotbar.4 with minecraft:cobblestone 7");
        server("item replace entity @p armor.head with minecraft:iron_helmet");
        server("item replace entity @p weapon.offhand with minecraft:torch 5");
        String[] things = {"cobblestone 64", "oak_log 30", "diamond 3", "iron_sword[damage=5]", "cobblestone 20", "shulker_box", "bread 9"};
        for (int i = 0; i < things.length; i++) {
            server("item replace entity @p inventory." + i * 3 + " with minecraft:" + things[i]);
        }
        server("tp @p -11.5 101 -11.5");
        go("puts away", "putaway depot", 900);
        check("the hotbar stays", carried("cobblestone") == 7 && carried("diamond_pickaxe") == 1);
        check("armor and offhand stay", context.computeOnClient(c ->
                c.player.getInventory().getItem(39).getCount() == 1 && c.player.getInventory().getItem(40).getCount() == 5));
        check("nothing else is left", context.computeOnClient(c -> c.player.getInventory().getNonEquipmentItems()
                .stream().filter(stack -> !stack.isEmpty()).count()) == 2);
        check("cobblestone is with cobblestone " + stored(6, 1, 5), stored(6, 1, 5).getOrDefault("cobblestone", 0) == 124);
        check("logs are with logs " + stored(6, 1, -5), stored(6, 1, -5).getOrDefault("oak_log", 0) == 31);
        // The chests are read on the server, which can be a while behind the clicks.
        Map<String, Integer> all = Map.of("cobblestone", 124, "oak_log", 31, "diamond", 3, "iron_sword", 1, "shulker_box", 1, "bread", 9);
        for (int i = 0; i < 400 && !storedInDepot().equals(all); i++) {
            context.waitTick();
        }
        check("everything is there " + storedInDepot(), storedInDepot().equals(all));
        inStep("puts away");
        check("no screen is left open", context.computeOnClient(c -> c.gui.screen() == null));
        check("other containers are empty", stored(-10, 1, 10).isEmpty() && stored(3, 1, 7).isEmpty());
        command("putaway depot");
        context.waitTicks(3);
        check("nothing more to do", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
        command("wp remove depot");
    }

    // With Baritone, whichever engine is the usual one

    /** Checks as well that Baritone took the trips in it, and did not leave them to the other engine. */
    /** A step up at the side of a tunnel, whose current holds the player where the ceiling is too low to jump. */
    private void climbOutOfCurrent(String name) {
        fill(2, 1, -6, 14, 8, 4, "stone");
        fill(4, 1, 0, 11, 2, 0, "air");
        fill(6, 2, -4, 6, 3, 0, "air");
        fill(4, 1, 0, 4, 1, 0, "water");
        command("goto set breaking false");
        context.waitTicks(60);
        server("tp @p 6.4 101 0.3");
        go(name, "goto pos 6 102 -4", 160);
        command("goto set breaking true");
    }

    private void baritone(String name, Runnable body) {
        scenario("engine: " + name, () -> {
            String usual = context.computeOnClient(c -> PathwalkerClient.config.engine);
            context.runOnClient(c -> PathwalkerClient.config.engine = Config.BARITONE);
            int trips = Pilot.trips, losses = Pilot.losses;
            try {
                body.run();
                check(name + ": Baritone took " + (Pilot.trips - trips) + " trips and gave up " + (Pilot.losses - losses),
                        Pilot.trips > trips && Pilot.losses - losses <= (Pilot.trips - trips) / 2);
            } finally {
                context.runOnClient(c -> PathwalkerClient.config.engine = usual);
            }
        });
    }

    /** Gives the server time for the last clicks. It may be many ticks behind here, and what counts is what it has in the end. */
    private void caughtUp(java.util.function.BooleanSupplier done) {
        for (int i = 0; i < 400 && !done.getAsBoolean(); i++) {
            context.waitTick();
        }
    }

    /** Runs until this is so, or for a number of ticks at most. */
    private boolean until(int ticks, java.util.function.Predicate<Minecraft> done) {
        for (int i = 0; i < ticks; i++) {
            if (context.computeOnClient(done::test)) {
                return true;
            }
            context.waitTick();
        }
        return false;
    }

    /** What Baritone gets for an answer when it wants to hit a block here, or to place one on top of it. */
    private boolean hits(int x, int y, int z) {
        return context.computeOnClient(c -> {
            Gate.watch(PathwalkerClient.walker.pilot());
            try {
                BlockPos pos = new BlockPos(x, Y + y, z);
                BlockState before = c.level.getBlockState(pos);
                return c.gameMode.startDestroyBlock(pos, Direction.UP) || c.level.getBlockState(pos) != before;
            } finally {
                Gate.open();
                c.gameMode.stopDestroyBlock();
            }
        });
    }

    private boolean places(int x, int y, int z) {
        return context.computeOnClient(c -> {
            Gate.watch(PathwalkerClient.walker.pilot());
            try {
                BlockPos pos = new BlockPos(x, Y + y, z);
                return c.gameMode.useItemOn(c.player, net.minecraft.world.InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false)).consumesAction();
            } finally {
                Gate.open();
            }
        });
    }

    /** Whether nothing moves the player or hits anything any more. */
    private void still(String name) {
        context.waitTicks(15);
        Vec3 before = context.computeOnClient(c -> c.player.position());
        context.waitTicks(20);
        check(name + ": stands still", context.computeOnClient(c -> c.player.position().distanceTo(before) < 0.01));
        check(name + ": hits nothing", context.computeOnClient(c -> !c.gameMode.isDestroying() && !c.options.keyAttack.isDown()));
        check(name + ": the player's own keys work", context.computeOnClient(c -> c.player.input instanceof net.minecraft.client.player.KeyboardInput));
    }

    private void onBaritone() {
        baritone("protected area", () -> {
            server("give @p minecraft:diamond_pickaxe");
            server("give @p minecraft:dirt 64");
            command("wp add house 5 101 0");
            command("wp protect house 2 4");
            wall("stone");
            go("route past the area", "goto pos 9 101 0", 600);
            at("route past the area", 9, Y + 1, 0);
            check("nothing in the area is dug", blocks("stone", 5, 1, -4, 5, 14, 4) == 9 * 14);
            check("the way is dug outside it", blocks("stone", 5, 1, -14, 5, 14, 14) < 29 * 14);
            command("wp protect house 40");
            wall("stone");
            run("no route out of the area", "goto pos 0 101 0", 400);
            check("the wall in the area stands", blocks("stone", 5, 1, -14, 5, 14, 14) == 29 * 14 && blocks("dirt", -14, 1, -14, 14, 14, 14) == 0);
            command("wp remove house");
        });

        baritone("never-break blocks", () -> {
            server("give @p minecraft:diamond_pickaxe");
            wall("stone");
            fill(5, 1, 11, 5, 3, 11, "dirt");
            command("goto protect add stone");
            go("route through what may be broken", "goto pos 9 101 0", 600);
            at("route through what may be broken", 9, Y + 1, 0);
            check("no stone is broken", blocks("stone", 5, 1, -14, 5, 14, 14) == 29 * 14 - 3);
            command("goto protect remove stone");
            wall("barrel");
            run("no route through barrels", "goto pos 0 101 0", 400);
            check("all barrels stand", blocks("barrel", 5, 1, -14, 5, 14, 14) == 29 * 14);
        });

        baritone("the last gate", () -> {
            // Whatever a route says, this is asked right before the click.
            server("give @p minecraft:diamond_pickaxe");
            server("give @p minecraft:dirt 64");
            fill(2, 1, 0, 2, 1, 0, "dirt");
            fill(2, 1, 1, 2, 1, 1, "stone");
            fill(2, 1, -1, 2, 1, -1, "chest");
            fill(-2, 1, 0, -2, 1, 0, "netherrack");
            fill(-3, 1, 0, -3, 1, 0, "lava");
            fill(-4, 1, -1, -3, 1, 1, "bedrock");
            fill(-3, 1, 0, -3, 1, 0, "lava");
            command("goto protect add stone");
            begin("goto pos 12 101 12", 0);
            context.runOnClient(c -> c.player.setPos(0.5, Y + 1, 0.5));
            int refused = Pilot.refused;
            check("a never-break block is not hit", !hits(2, 1, 1));
            check("it is counted", Pilot.refused > refused);
            command("goto stop");
            for (String[] rule : new String[][] {{"a chest", "2 1 -1"}, {"what holds back lava", "-2 1 0"}}) {
                begin("goto pos 12 101 12", 0);
                context.runOnClient(c -> c.player.setPos(0.5, Y + 1, 0.5));
                String[] at = rule[1].split(" ");
                check(rule[0] + " is not hit", !hits(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2])));
                command("goto stop");
            }
            command("wp add spot -1 101 2");
            command("wp protect spot 1");
            begin("goto pos 12 101 12", 0);
            context.runOnClient(c -> c.player.setPos(0.5, Y + 1, 0.5));
            check("nothing is placed in a protected area", !places(-1, 0, 2) && blocks("dirt", -2, 1, 1, 0, 1, 3) == 0);
            command("goto stop");
            begin("goto pos 12 101 12", 0);
            context.runOnClient(c -> c.player.setPos(0.5, Y + 1, 0.5));
            check("placing elsewhere works", places(1, 0, -2) && blocks("dirt", 1, 1, -2, 1, 1, -2) == 1);
            check("and so does breaking", hits(2, 1, 0));
            command("goto stop");
            for (String block : List.of("note_block", "red_bed", "cake")) {
                // Without sneaking, a click would use them instead.
                fill(-1, 1, -2, -1, 1, -2, block);
                begin("goto pos 12 101 12", 0);
                context.runOnClient(c -> c.player.setPos(0.5, Y + 1, 0.5));
                int before = Pilot.refused;
                check("nothing is placed against a " + block, !places(-1, 1, -2) && Pilot.refused > before);
                command("goto stop");
            }
            command("wp remove spot");
            command("goto protect remove stone");
            run("a trip after that", "goto pos 6 101 6", 300);
        });

        baritone("breaking and placing off", () -> {
            server("give @p minecraft:diamond_pickaxe");
            server("give @p minecraft:dirt 64");
            server("give @p minecraft:diamond_block 64");
            fill(4, -4, -14, 8, 0, 14, "air");
            go("bridge of dirt", "goto pos 11 101 0", 600);
            at("bridge of dirt", 11, Y + 1, 0);
            check("only what may be placed is used", carried("diamond_block") == 64 && carried("dirt") < 64);
            fill(4, -4, -14, 8, 0, 14, "air");
            command("goto set placing false");
            int before = carried("dirt");
            command("goto set range 32");
            run("no bridge", "goto pos 0 101 0", 300);
            check("nothing is placed", carried("dirt") == before && blocks("dirt", 4, -4, -14, 8, 1, 14) == 0);
            command("goto set placing true");
            command("goto set range 0");
        });

        baritone("lava behind the wall", () -> {
            server("give @p minecraft:diamond_pickaxe");
            wall("stone");
            fill(6, 1, -13, 6, 3, 9, "lava");
            fill(7, 1, -14, 7, 4, 10, "glass");
            fill(6, 1, 10, 6, 4, 10, "glass");
            fill(6, 1, -14, 6, 4, -14, "glass");
            fill(6, 4, -13, 6, 4, 9, "glass");
            fill(6, 1, -13, 6, 3, 9, "lava");
            long lava = blocks("lava", 6, 1, -14, 6, 3, 10);
            go("dig where no lava comes", "goto pos 11 101 0", 900);
            at("dig where no lava comes", 11, Y + 1, 0);
            check("the lava stays where it is", lava > 60 && blocks("lava", -14, 1, -14, 14, 3, 14) == lava);
        });

        baritone("corners that hurt", () -> {
            // One lane that winds its way through, with something on every side of every corner.
            for (String[] what : new String[][] {{"grass_block", "sweet_berry_bush[age=3]"}, {"netherrack", "fire"}}) {
                fill(-2, 0, -14, 10, 0, 14, what[0]);
                fill(-2, 1, -14, 10, 1, 14, what[1]);
                fill(-2, 1, 0, 2, 1, 0, "air");
                fill(2, 1, 0, 2, 1, 3, "air");
                fill(2, 1, 3, 4, 1, 3, "air");
                fill(4, 1, 2, 4, 1, 3, "air");
                fill(4, 1, 2, 6, 1, 2, "air");
                fill(6, 1, -3, 6, 1, 2, "air");
                fill(6, 1, -3, 10, 1, -3, "air");
                server("tp @p -4.5 101 0.5");
                go("round corners with " + what[1], "goto pos 12 101 0", 600);
                at("round corners with " + what[1], 12, Y + 1, 0);
            }
        });

        baritone("maxfall", () -> {
            fill(-6, 1, -6, 0, 6, 6, "bedrock");
            for (int i = 0; i < 5; i++) {
                fill(-5 + i, 1, 7, -5 + i, 5 - i, 8, "bedrock");
            }
            server("tp @p -2.5 107 0.5");
            context.waitTicks(10);
            double[] fall = new double[1];
            watch = () -> fall[0] = Math.max(fall[0], context.computeOnClient(c -> c.player.fallDistance));
            go("down without a deep fall", "goto pos 8 101 0", 900);
            watch = null;
            at("down without a deep fall", 8, Y + 1, 0);
            check("never fell further than allowed, " + fall[0], fall[0] < 3.6);
        });

        baritone("pause in a jump", () -> {
            fill(15, 0, -14, 30, 0, 14, "bedrock");
            for (int i = 0; i < 4; i++) {
                fill(3 + 5 * i, -9, -14, 5 + 5 * i, 0, 14, "air");
            }
            server("tp @p -11.5 101 0.5");
            for (int round = 0; round < 3; round++) {
                int part = round;
                begin(round == 0 ? "goto pos 25 101 0" : "resume", 0);
                check("in the air " + round, until(400, c -> !c.player.onGround() && c.player.getX() > 3 + 5 * part));
                pause("over a gap " + round);
                check("on solid ground " + round, context.computeOnClient(c -> c.player.onGround() && c.player.getY() > Y + 0.9));
                still("paused over a gap " + round);
            }
            go("the rest of the way", "resume", 400);
        });

        baritone("pause and stop while digging", () -> {
            fill(4, 1, -14, 12, 14, 14, "stone");
            server("give @p minecraft:stone_pickaxe");
            begin("goto pos 13 101 0", 0);
            check("digs", until(400, c -> c.player.getX() > 5));
            context.waitTicks(3);
            pause("in a tunnel");
            still("paused in a tunnel");
            long left = blocks("stone", 4, 1, -14, 12, 14, 14);
            context.waitTicks(40);
            check("digs nothing during the pause", blocks("stone", 4, 1, -14, 12, 14, 14) == left);
            begin("resume", 0);
            check("digs again", until(400, c -> c.player.getX() > 8));
            context.waitTicks(3);
            command("goto stop");
            still("stopped in a tunnel");
            left = blocks("stone", 4, 1, -14, 12, 14, 14);
            context.waitTicks(40);
            check("digs nothing after a stop", blocks("stone", 4, 1, -14, 12, 14, 14) == left);
            quiet("stopped while digging");
            go("another trip after that", "goto pos 13 101 0", 600);
            at("another trip after that", 13, Y + 1, 0);
        });

        baritone("screens on the way", () -> {
            command("goto set pauseonscreen true");
            server("tp @p -11.5 101 0.5");
            begin("goto pos 12 101 0", 0);
            until(200, c -> c.player.getX() > -6);
            context.setScreen(() -> new ChatScreen("", false));
            still("behind the chat");
            check("still on it", context.computeOnClient(c -> PathwalkerClient.walker.active() && c.player.getX() < 11));
            context.setScreen(() -> null);
            check("goes on after that", until(300, c -> !PathwalkerClient.walker.active()));
            at("goes on after that", 12, Y + 1, 0);
            command("goto set pauseonscreen false");
        });

        baritone("eats on the way", () -> {
            server("tp @p -11.5 101 -11.5");
            server("item replace entity @p inventory.13 with minecraft:cooked_beef 3");
            surpriseAt = -8;
            surprise = () -> hunger(8);
            double[] place = new double[1];
            watch = () -> place[0] = context.computeOnClient(c -> c.player.isUsingItem() ? c.player.getX() : place[0]);
            go("eats on the way", "goto pos 12 101 12", 900);
            watch = null;
            at("eats on the way", 12, Y + 1, 12);
            check("had a steak on the way, at " + place[0], carried("cooked_beef") == 2 && place[0] > -9 && place[0] < 11.9);
        });

        baritone("guards on the way", () -> {
            night();
            server("give @p minecraft:iron_sword");
            int before = killed(EntityTypes.ZOMBIE);
            command("guard on");
            command("goto set avoid false");
            server("tp @p -11.5 101 0.5");
            surpriseAt = -7;
            surprise = () -> server("summon minecraft:zombie 0 101 0");
            fight("guards on the way", "goto pos 12 101 0", 1200);
            at("guards on the way", 12, Y + 1, 0);
            for (int i = 0; i < 2000 && mobs("zombie") > 0; i++) {
                context.waitTick();
            }
            for (int i = 0; i < 200 && killed(EntityTypes.ZOMBIE) == before; i++) {
                context.waitTick();
            }
            check("the zombie is dead", killed(EntityTypes.ZOMBIE) == before + 1);
            command("goto set avoid true");
            command("guard off");
        });

        baritone("digs out of a wet pit", () -> {
            fill(2, 1, -4, 12, 4, 4, "stone");
            fill(4, 1, 0, 4, 4, 0, "air");
            fill(4, 1, 0, 4, 1, 0, "water");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p 4.5 101 0.5");
            context.waitTicks(10);
            int losses = Pilot.losses;
            go("tunnels out of a wet pit", "goto pos 10 101 0", 400);
            check("tunnels out of a wet pit without giving up", Pilot.losses == losses);
        });

        baritone("digs out of a deep wet pit", () -> {
            fill(2, 1, -4, 12, 7, 4, "stone");
            fill(4, 1, 0, 4, 7, 0, "air");
            fill(4, 1, 0, 4, 3, 0, "water");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p 4.5 103 0.5");
            context.waitTicks(10);
            int losses = Pilot.losses;
            go("tunnels out of a deep wet pit", "goto pos 10 103 0", 400);
            check("tunnels out of a deep wet pit without giving up", Pilot.losses == losses);
        });

        baritone("swims under a low ceiling", () -> {
            fill(2, 1, -4, 14, 8, 4, "stone");
            fill(4, 1, 0, 4, 8, 0, "air");
            fill(4, 1, 0, 12, 3, 0, "air");
            fill(4, 1, 0, 12, 2, 0, "water");
            fill(3, 4, 0, 3, 8, 0, "air");
            server("tp @p 3.5 104 0.5");
            context.waitTicks(10);
            int losses = Pilot.losses;
            go("swims under a low ceiling", "goto pos 12 102 0", 400);
            check("swims under a low ceiling without giving up", Pilot.losses == losses);
        });

        baritone("digs under water below a low ceiling", () -> {
            fill(2, 1, -4, 14, 8, 4, "stone");
            fill(4, 1, 0, 4, 3, 0, "air");
            fill(4, 1, 0, 4, 2, 0, "water");
            server("give @p minecraft:stone_pickaxe");
            server("tp @p 4.5 102 0.5");
            context.waitTicks(10);
            int losses = Pilot.losses;
            go("digs under water below a low ceiling", "goto pos 6 101 0", 600);
            check("digs under water below a low ceiling without giving up", Pilot.losses == losses);
        });

        baritone("places a step in water", () -> {
            fill(1, 1, -4, 12, 2, 4, "stone");
            fill(3, 1, 0, 4, 2, 0, "air");
            fill(3, 1, 0, 4, 1, 0, "water");
            server("give @p minecraft:dirt 16");
            server("tp @p 3.5 101 0.5");
            context.waitTicks(10);
            command("goto set breaking false");
            int losses = Pilot.losses;
            go("places a step in water", "goto pos 9 103 0", 400);
            check("places a step in water without giving up", Pilot.losses == losses);
            command("goto set breaking true");
        });

        baritone("places a step against a current", () -> {
            fill(1, 1, -4, 12, 2, 4, "stone");
            fill(3, 1, 0, 6, 2, 0, "air");
            fill(3, 1, 0, 3, 1, 0, "water");
            server("give @p minecraft:dirt 16");
            context.waitTicks(60);
            server("tp @p 3.5 101 0.5");
            context.waitTicks(5);
            command("goto set breaking false");
            int losses = Pilot.losses;
            go("places a step against a current", "goto pos 11 103 0", 400);
            check("places a step against a current without giving up", Pilot.losses == losses);
            command("goto set breaking true");
        });

        baritone("climbs out of a current", () -> {
            climbOutOfCurrent("climbs out of a current");
        });

        scenario("climbs out of a current with the old engine", () -> {
            command("goto set engine classic");
            try {
                climbOutOfCurrent("climbs out of a current with the old engine");
            } finally {
                command("goto set engine baritone");
            }
        });

        for (String engine : List.of(Config.BARITONE, Config.CLASSIC)) {
            scenario("round a corner in a current, " + engine, () -> {
                fill(2, 1, -6, 14, 8, 4, "stone");
                fill(4, 1, 0, 11, 2, 0, "air");
                fill(6, 1, -4, 6, 2, -1, "air");
                // Water stops at a sign, so all of it pushes past the way out.
                fill(6, 1, -1, 6, 1, -1, "oak_sign");
                fill(4, 1, 0, 4, 1, 0, "water");
                command("goto set breaking false");
                command("goto set engine " + engine);
                context.waitTicks(60);
                server("tp @p 6.4 101 0.3");
                try {
                    go("round a corner in a current, " + engine, "goto pos 6 101 -4", 160);
                } finally {
                    command("goto set engine baritone");
                    command("goto set breaking true");
                }
            });
        }

        for (String engine : List.of(Config.BARITONE, Config.CLASSIC)) {
            scenario("from vine to vine, " + engine, () -> {
                fill(1, 1, -1, 12, 12, -1, "stone");
                fill(3, 1, 0, 3, 4, 0, "vine[north=true]");
                fill(4, 4, 0, 4, 7, 0, "vine[north=true]");
                fill(5, 7, 0, 5, 10, 0, "vine[north=true]");
                fill(6, 9, 0, 8, 9, 0, "stone");
                command("goto set breaking false");
                command("goto set engine " + engine);
                try {
                    go("from vine to vine, " + engine, "goto pos 8 110 0", 500);
                    check("from vine to vine, " + engine + ", without falling, health " + lowestHealth + ", " + lastTicks + " ticks", lowestHealth == 20);
                } finally {
                    command("goto set engine baritone");
                    command("goto set breaking true");
                }
            });
        }

        for (String engine : List.of(Config.BARITONE, Config.CLASSIC)) {
            scenario("holds on to a vine while digging, " + engine, () -> {
                fill(5, 1, -3, 9, 14, 3, "bedrock");
                fill(4, 1, 0, 4, 7, 0, "vine[east=true]");
                fill(4, 11, 0, 4, 11, 0, "oak_log");
                server("give @p minecraft:iron_axe");
                context.waitTicks(5);
                command("goto set engine " + engine);
                command("goto set range 32");
                try {
                    go("mines from a vine, " + engine, "mine oak_log 1", 1500);
                    check("mines from a vine, " + engine + ", in " + lastTicks + " ticks, left on the ground " + droppedLogs(), carried("oak_log") == 1 && lastTicks < 700);
                } finally {
                    command("goto set range unlimited");
                    command("goto set engine baritone");
                }
            });

            scenario("digs its way up a vine, " + engine, () -> {
                fill(5, 1, -3, 9, 8, 3, "bedrock");
                fill(4, 1, 0, 4, 8, 0, "vine[east=true]");
                // Right above the vine, where it is in the way of the head.
                fill(4, 10, 0, 4, 10, 0, "stone");
                server("give @p minecraft:iron_pickaxe");
                context.waitTicks(5);
                command("goto set engine " + engine);
                try {
                    go("digs its way up a vine, " + engine, "goto pos 7 109 0", 800);
                    check("digs its way up a vine, " + engine + ", in " + lastTicks + " ticks", lowestHealth == 20 && lastTicks < 500);
                } finally {
                    command("goto set engine baritone");
                }
            });
        }

        baritone("climbs out of a wet pit", () -> {
            fill(-6, 1, -6, 6, 8, 6, "stone");
            fill(0, 1, 0, 0, 8, 0, "air");
            fill(0, 1, 0, 0, 1, 0, "water");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:cobblestone 32");
            server("tp @p 0.5 101 0.5");
            context.waitTicks(10);
            int losses = Pilot.losses;
            go("climbs out of a wet pit", "goto pos 3 109 3", 600);
            check("climbs out of a wet pit without giving up", Pilot.losses == losses);
        });

        baritone("a whole craft", this::ironFromNothing);
        baritone("a whole putaway", this::putsAway);
    }

    private void pausing() {
        scenario("pause a trip", () -> {
            command("resume");
            command("pause");
            check("there is nothing to pause", pausedTitle() == null && !context.computeOnClient(c -> PathwalkerClient.walker.active()));
            begin("goto pos 12 101 12", 3);
            pause("a trip");
            double before = context.computeOnClient(c -> c.player.position().distanceTo(Vec3.atBottomCenterOf(new BlockPos(12, Y + 1, 12))));
            context.waitTicks(20);
            double x = context.computeOnClient(c -> c.player.getX());
            context.waitTicks(20);
            check("stands still", before > 3 && x == context.computeOnClient(c -> c.player.getX()));
            context.runOnClient(c -> c.player.setYRot(90));
            context.getInput().holdKeyFor(options -> options.keyUp, 15);
            check("the player walks", context.computeOnClient(c -> c.player.getX()) < x - 1);
            command("pause");
            check("still the same pause", "the trip to 12 101 12".equals(pausedTitle()));
            go("the rest of the trip", "resume", 300);
            at("a trip with a pause", 12, Y + 1, 12);
            command("resume");
            check("nothing is left to do", pausedTitle() == null && !context.computeOnClient(c -> PathwalkerClient.walker.active()));
        });

        scenario("pause with the key", () -> {
            begin("goto pos 12 101 12", 3);
            context.getInput().pressKey(InputConstants.KEY_K);
            waitForControl("the key");
            context.setScreen(() -> new ChatScreen("", false));
            context.getInput().pressKey(InputConstants.KEY_K);
            context.waitTicks(3);
            check("a k in the chat does nothing", !context.computeOnClient(c -> PathwalkerClient.walker.active()));
            context.setScreen(() -> null);
            context.getInput().pressKey(InputConstants.KEY_K);
            context.waitTicks(3);
            check("the key goes on", context.computeOnClient(c -> PathwalkerClient.walker.active()) && pausedTitle() == null);
            context.setScreen(() -> new ChatScreen("", false));
            context.getInput().pressKey(InputConstants.KEY_K);
            context.waitTicks(3);
            check("a k in the chat doesn't pause", pausedTitle() == null);
            context.setScreen(() -> null);
            command("goto stop");

            depot("pause-key");
            Map<String, Integer> all = mess(70);
            command("sortchests depot");
            for (int i = 0; i < 1000 && !(context.computeOnClient(c -> c.gui.screen()) instanceof ContainerScreen); i++) {
                context.waitTick();
            }
            context.getInput().holdKeyFor(InputConstants.KEY_K, 3);
            waitForControl("the key while a chest is open");
            context.waitTicks(5);
            check("it doesn't go on by itself", pausedTitle() != null);
            context.getInput().pressKey(InputConstants.KEY_K);
            go("sort after the key", "wp list", 3000);
            sorted("sort after the key", all);
            command("wp remove depot");
        });

        scenario("pause in the saddle", () -> {
            fill(-14, 0, -14, 80, 0, 14, "bedrock");
            mount("horse", 0.225, 0.7);
            begin("goto pos 70 101 5", 30);
            pause("a ride");
            context.waitTicks(10);
            check("still in the saddle", context.computeOnClient(c -> Riding.horse(c.player) != null && c.player.getX() < 40));
            ride("on after a pause in the saddle", "resume", 70, 101, 5, 600);
        });

        scenario("pause in a boat", () -> {
            lake();
            server("give @p minecraft:oak_boat");
            context.waitTicks(20);
            command("goto pos 100 101 0");
            for (int i = 0; i < 400 && context.computeOnClient(c -> c.player.getX() < 40); i++) {
                context.waitTick();
            }
            pause("rowing");
            context.waitTicks(20);
            check("still in the boat", context.computeOnClient(c -> c.player.isPassenger()));
            go("rowing on after a pause", "resume", 1500);
            at("rowing on after a pause", 100, Y + 1, 0);
            check("the boat is back, " + boats() + " left", carried("oak_boat") == 1 && boats() == 0);
            dry();
        });

        scenario("pause to do something else", () -> {
            fill(6, 1, 0, 7, 2, 1, "diamond_ore");
            fill(-6, 1, 6, -6, 1, 8, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            begin("mine diamond_ore 8", 60);
            pause("mining diamonds");
            begin("mine iron_ore 3", 60);
            pause("mining iron as well");
            check("the last one comes first", "mining Raw Iron".equals(pausedTitle()));
            go("a trip in between", "goto pos -12 101 -12", 400);
            at("a trip in between", -12, Y + 1, -12);
            check("both are still paused", "mining Raw Iron".equals(pausedTitle()) && carried("raw_iron") < 3 && carried("diamond") < 8);
            go("first the iron", "resume", 600);
            check("all of the iron, " + carried("raw_iron"), carried("raw_iron") == 3 && carried("diamond") < 8);
            go("then the diamonds", "resume", 900);
            check("all of the diamonds, " + carried("diamond"), carried("diamond") == 8 && pausedTitle() == null);
        });

        scenario("pause and stop", () -> {
            begin("goto pos 12 101 12", 10);
            pause("a trip to stop");
            begin("goto pos -12 101 12", 10);
            command("goto stop");
            check("only the other trip was stopped", "the trip to 12 101 12".equals(pausedTitle()));
            command("goto stop");
            check("now nothing is paused", pausedTitle() == null);
            command("resume");
            context.waitTicks(3);
            check("so there is nothing to go on with", !context.computeOnClient(c -> PathwalkerClient.walker.active()));
        });

        scenario("pause and use the furnace", () -> {
            fill(4, 1, 0, 4, 1, 0, "furnace");
            server("give @p minecraft:raw_iron 3");
            server("give @p minecraft:coal 2");
            begin("craft iron_ingot 3", 60);
            pause("smelting");
            server("item replace block 4 101 0 container.0 with minecraft:air");
            server("item replace block 4 101 0 container.2 with minecraft:air");
            server("clear @p minecraft:raw_iron");
            server("clear @p minecraft:iron_ingot");
            server("give @p minecraft:raw_iron 3");
            context.waitTicks(10);
            go("smelt after it was emptied", "resume", 1500);
            check("three ingots all the same, " + carried("iron_ingot"), carried("iron_ingot") == 3);

            server("clear @p");
            server("give @p minecraft:raw_iron 3");
            server("give @p minecraft:coal 2");
            begin("craft iron_ingot 3", 60);
            pause("smelting again");
            server("tp @p -12.5 101 -12.5");
            context.waitTicks(700);
            go("fetch what was smelted meanwhile", "resume", 1500);
            check("the furnace went on, " + lastTicks + " ticks", carried("iron_ingot") == 3 && lastTicks < 300);
        });

        scenario("pause and change the chests", () -> {
            depot("pause-chests");
            Map<String, Integer> all = mess(70);
            begin("sortchests depot", 90);
            pause("sorting");
            context.waitTicks(10);
            Map<String, Integer> now = storedInDepot();
            int hands = context.computeOnClient(c -> IntStream.range(0, 36).map(i -> c.player.getInventory().getItem(i).getCount()).sum());
            check("nothing is lost, " + hands + " in hand", total(all) == total(now) + hands);
            server("clear @p");
            context.waitTicks(10);
            go("sort what is left", "resume", 3000);
            sorted("sort what is left", now);
            command("wp remove depot");
        });

        scenario("pause again and again", () -> {
            pauses = 140;
            try {
                meadow();
                giveHouse();
                command("wp add home 2 101 -3");
                go("a house with pauses", "build starter_home home", 5000);
                house("with pauses", 2, 1, -3);
                arena();
                fill(6, 1, 0, 7, 2, 1, "diamond_ore");
                server("give @p minecraft:iron_pickaxe");
                go("mine with pauses", "mine diamond_ore 8", 1200);
                check("eight diamonds, " + carried("diamond"), carried("diamond") == 8);
                arena();
                depot("pause-often");
                Map<String, Integer> all = mess(70);
                go("sort with pauses", "sortchests depot", 3000);
                sorted("sort with pauses", all);
                command("wp remove depot");
            } finally {
                pauses = PAUSES;
            }
        });

        scenario("pause and leave the dimension", () -> {
            server("execute in minecraft:the_nether run forceload add 0 0");
            context.waitTicks(20);
            server("execute in minecraft:the_nether run fill -2 200 -2 2 200 2 minecraft:stone");
            begin("goto pos 12 101 12", 10);
            pause("before the Nether");
            // The screen that waits for the world only goes away once something has been drawn.
            Drawing.enabled = true;
            server("execute in minecraft:the_nether run tp @p 0.5 201 0.5");
            context.waitTicks(20);
            context.waitFor(c -> c.gui.screen() == null);
            check("in the Nether", context.computeOnClient(c -> c.level.dimension() == Level.NETHER));
            command("resume");
            context.waitTicks(3);
            check("doesn't go on there", !context.computeOnClient(c -> PathwalkerClient.walker.active()) && pausedTitle() != null);
            server("execute in minecraft:overworld run tp @p -8.5 101 -8.5");
            context.waitTicks(20);
            context.waitFor(c -> c.gui.screen() == null);
            Drawing.enabled = false;
            go("on after the Nether", "resume", 400);
            at("on after the Nether", 12, Y + 1, 12);
            server("execute in minecraft:the_nether run forceload remove 0 0");
        });

        scenario("pause and die", () -> {
            begin("goto pos 12 101 12", 10);
            pause("before dying");
            server("kill @p");
            context.waitTicks(20);
            Drawing.enabled = true;
            context.runOnClient(c -> c.player.respawn());
            context.waitTicks(5);
            context.waitFor(c -> c.gui.screen() == null);
            Drawing.enabled = false;
            check("dying ends the pause", pausedTitle() == null);
        });

        scenario("pause a procedure", () -> withChatGpt(openai -> {
            openai.answers.add(plan(step("goto_position", "11 101 11", ""), step("goto_position", "-11 101 -11", "")));
            BlockPos start = context.computeOnClient(c -> c.player.blockPosition());
            command("procedure walk around");
            pause("a question");
            context.waitTicks(100);
            check("waits with the answer", context.computeOnClient(c -> PathwalkerClient.procedure.isPaused() && c.player.blockPosition().equals(start)));
            begin("resume", 10);
            pause("a step");
            go("something else during a procedure", "goto pos 0 101 -12", 400);
            at("something else during a procedure", 0, Y + 1, -12);
            check("the procedure is still there", context.computeOnClient(c -> PathwalkerClient.procedure.isPaused()));
            go("the rest of the procedure", "resume", 900);
            at("the rest of the procedure", -11, Y + 1, -11);
            check("asked once", openai.requests.size() == 1 && pausedTitle() == null);

            openai.answers.add(plan(step("goto_position", "11 101 11", "")));
            begin("procedure walk there", 10);
            pause("another step");
            command("procedure stop");
            check("a paused procedure can be stopped", pausedTitle() == null && !context.computeOnClient(c -> PathwalkerClient.procedure.active()));
        }));
    }

    // Procedures, with a stand-in for ChatGPT

    /** Runs something with a stand-in for OpenAI that the player has signed in to. */
    private void withChatGpt(Consumer<StandIn> body) {
        try (StandIn openai = new StandIn()) {
            Path folder = Files.createTempDirectory("chatgpt");
            context.runOnClient(c -> PathwalkerClient.procedure.use(new Account(folder.resolve("chatgpt.json"), openai.endpoints())));
            ProcedureCommand.browser = openai::browse;
            command("procedure too early");
            check("needs to be signed in", context.computeOnClient(c -> !PathwalkerClient.procedure.active()));
            command("procedure signin");
            for (int i = 0; i < 2000 && !context.computeOnClient(c -> PathwalkerClient.procedure.account().isAllowed()); i++) {
                context.waitTick();
            }
            check("signed in", context.computeOnClient(c -> PathwalkerClient.procedure.account().isAllowed()));
            body.accept(openai);
            check("OpenAI got what it expects " + openai.complaints, openai.complaints.isEmpty());
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String plan(String... steps) {
        return "{\"message\":\"Here I go.\",\"steps\":[" + String.join(",", steps) + "]}";
    }

    /** @param rest more fields, such as {@code "amount":3} */
    private static String step(String action, String what, String rest) {
        return "{\"action\":\"" + action + "\",\"what\":" + (what == null ? "null" : "\"" + what + "\"") + (rest.isEmpty() ? "" : "," + rest) + "}";
    }

    /** What ChatGPT was told in one of the requests. */
    private static JsonObject told(StandIn openai, int request) {
        return JsonParser.parseString(openai.requests.get(request).getAsJsonArray("input").get(0).getAsJsonObject().getAsJsonArray("content")
                .get(0).getAsJsonObject().get("text").getAsString()).getAsJsonObject();
    }

    private void procedures() {
        scenario("procedure for a full set of iron armor", () -> withChatGpt(openai -> {
            depot("procedure-armor");
            store(6, 1, 5, 4, "iron_ingot", 10);
            store(9, 1, 0, 2, "raw_iron", 4);
            store(6, 1, -5, 0, "coal", 8);
            fill(-10, 1, -8, -7, 3, -8, "iron_ore");
            fill(-6, 1, 6, -6, 1, 6, "crafting_table");
            fill(-6, 1, 8, -6, 1, 8, "furnace[facing=north]");
            // Stone for two more furnaces, which 14 pieces of ore are worth.
            fill(-13, 1, 10, -10, 2, 12, "stone");
            server("give @p minecraft:stone_pickaxe");
            server("give @p minecraft:coal 3");
            String home = "\"waypoint\":\"depot\"", one = "\"amount\":1", set = "\"amount\":24";
            openai.answers.add(plan(step("check_chests", null, home),
                    step("take", "iron_ingot", set + "," + home),
                    step("take", "raw_iron", set + "," + home + ",\"counting\":[\"iron_ingot\"]"),
                    step("craft", "stone_pickaxe", one + ",\"counting\":[\"iron_pickaxe\"]"),
                    step("mine", "iron_ore", set + ",\"counting\":[\"iron_ingot\"]"), step("craft", "iron_ingot", set),
                    step("craft", "iron_helmet", one), step("craft", "iron_chestplate", one), step("craft", "iron_leggings", one),
                    step("craft", "iron_boots", one)));
            go("a full set of iron armor", "procedure get me a full set of iron armor", 9000);
            for (String part : List.of("iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots")) {
                check("has " + part, carried(part) == 1);
            }
            check("mined only what was missing, " + blocks("iron_ore", -14, 1, -14, 14, 5, 14) + " left", blocks("iron_ore", -14, 1, -14, 14, 5, 14) == 2);
            check("smelted in the furnaces that were worth it, " + blocks("furnace", -14, 1, -14, 14, 5, 14), blocks("furnace", -14, 1, -14, 14, 5, 14) >= 1);
            check("no iron left over", carried("iron_ingot") == 0 && carried("raw_iron") == 0 && storedInDepot().equals(Map.of("coal", 8)));
            check("asked once", openai.requests.size() == 1);
            JsonObject told = told(openai, 0);
            check("the request is passed on", told.get("request").getAsString().equals("get me a full set of iron armor"));
            check("ChatGPT knows what is carried " + told, told.getAsJsonObject("situation").getAsJsonObject("inventory").get("coal").getAsInt() == 3);
            String name = context.computeOnClient(c -> c.getUser().getName());
            check("the player's name stays here", !openai.requests.toString().contains(name));
            command("wp remove depot");
        }));

        scenario("procedure that asks how to go on", () -> withChatGpt(openai -> {
            depot("procedure-next");
            store(6, 1, 5, 4, "bread", 7);
            fill(4, 1, -8, 4, 1, -8, "diamond_ore");
            openai.answers.add(plan(step("check_chests", null, "\"waypoint\":\"depot\""), step("decide_next", null, "")));
            openai.answers.add(plan(step("take", "bread", "\"amount\":5,\"waypoint\":\"depot\""), step("mine", "diamond_ore", "\"amount\":1"),
                    step("goto_position", "-9 101 9", "")));
            openai.answers.add(plan(step("goto_position", "-9 9", "")));
            go("asks how to go on", "procedure something", 3000);
            check("three questions, " + openai.requests.size(), openai.requests.size() == 3);
            check("knows what is in the chests", told(openai, 1).toString().contains("\"in_chests\":{\"bread\":7}"));
            check("knows what went wrong " + told(openai, 2), told(openai, 2).get("reason").getAsString().contains("don't have a tool")
                    && told(openai, 2).getAsJsonArray("steps_done").size() == 2 && told(openai, 2).getAsJsonArray("steps_not_done_yet").size() == 1);
            check("took the bread", carried("bread") == 7 || carried("bread") == 5);
            at("went on after that", -9, Y + 1, 9);
            command("wp remove depot");
        }));

        scenario("procedure with steps that can't be used", () -> withChatGpt(openai -> {
            openai.answers.add(plan(step("goto_position", "9 101 9", ""), step("command", "op somebody", "")));
            openai.answers.add(plan(step("goto_position", "9 101 9; kill", "")));
            openai.answers.add(plan(step("take", "bread", "\"amount\":5,\"waypoint\":\"nowhere\"")));
            openai.answers.add(plan(step("mine", "iron_ore", "\"amount\":0")));
            openai.answers.add(plan(step("craft", "excalibur", "\"amount\":1")));
            openai.answers.add(plan(step("craft", "excalibur", "\"amount\":1")));
            go("steps that can't be used", "procedure be naughty", 1000);
            check("asked again each time, " + openai.requests.size(), openai.requests.size() == 6);
            check("did nothing", context.computeOnClient(c -> c.player.getX() < 5 && c.player.getZ() < 5));
            openai.answers.add("text I can't do that.");
            go("an answer in words", "procedure write a poem", 200);
            openai.answers.add("429 subscription_sharing_usage_limit_exceeded");
            go("nothing left of the plan", "procedure come on", 200);
            command("procedure model model-c");
            command("procedure model model-b");
            context.waitTicks(200);
            openai.answers.add("text Hello.");
            go("another model", "procedure say hello", 200);
            check("asked the other model", openai.requests.get(openai.requests.size() - 1).get("model").getAsString().equals("model-b"));
            command("procedure model default");
            command("procedure signout");
            context.waitTicks(200);
            check("signed out", openai.revoked && context.computeOnClient(c -> !PathwalkerClient.procedure.account().isSignedIn()));
        }));

        scenario("procedure with a furnace and a barrel", () -> withChatGpt(openai -> {
            fill(-6, 1, 3, -6, 1, 3, "furnace[facing=east]");
            fill(-6, 1, -3, -6, 1, -3, "barrel[facing=up]");
            for (String what : List.of("coal 3", "raw_iron 5", "charcoal 4", "diamond 7", "emerald 9")) {
                server("give @p minecraft:" + what);
            }
            String furnace = "\"block\":\"furnace\"", barrel = "\"block\":\"barrel\"";
            openai.answers.add(plan(step("put_in", "raw_iron", "\"amount\":3," + furnace), step("put_in", "coal", "\"slot\":\"fuel\",\"at\":\"-6 101 3\""),
                    step("replace", "charcoal", "\"slot\":\"fuel\",\"other_item\":\"coal\"," + furnace), step("wait", null, "\"amount\":31"),
                    step("take_out", "iron_ingot", furnace), step("put_in", "diamond", "\"amount\":4,\"slot\":\"5\"," + barrel),
                    step("replace", "emerald", "\"slot\":\"5\"," + barrel), step("put_in", "diamond", "\"amount\":2," + barrel),
                    step("take_out", "emerald", "\"amount\":1," + barrel), step("open", "diamond", barrel)));
            go("a furnace and a barrel", "procedure do things with my furnace", 3000);
            check("asked once, " + openai.requests.size() + " " + told(openai, openai.requests.size() - 1), openai.requests.size() == 1);
            context.waitTicks(10);
            check("ingots " + carried("iron_ingot") + ", ore " + carried("raw_iron"), carried("iron_ingot") == 3 && carried("raw_iron") == 2);
            check("coal back " + carried("coal") + ", charcoal " + carried("charcoal"), carried("coal") == 2 && carried("charcoal") == 2);
            Map<String, Integer> inside = stored(-6, 1, -3);
            check("the barrel has " + inside, inside.equals(Map.of("emerald", 3, "diamond", 2)));
            check("the fuel is " + stored(-6, 1, 3), stored(-6, 1, 3).equals(Map.of("charcoal", 2)));
            check("the barrel is open", context.computeOnClient(c -> c.player.containerMenu instanceof ChestMenu));
            check("told what is near " + told(openai, 0), told(openai, 0).getAsJsonObject("situation").get("nearby").toString().contains("barrel at -6 101 -3"));
            context.runOnClient(c -> c.player.closeContainer());
            openai.answers.add(plan(step("replace", "diamond", "\"other_item\":\"bread\"," + barrel)));
            openai.answers.add(plan(step("put_in", "emerald", furnace)));
            openai.answers.add(plan(step("take_out", "bread", barrel)));
            openai.answers.add(plan(step("put_in", "emerald", "\"slot\":\"fuel\"," + barrel)));
            openai.answers.add(plan(step("put_in", "gold_ingot", barrel)));
            openai.answers.add(plan(step("open", null, "\"block\":\"loom\"")));
            go("a furnace and things that don't work", "procedure do what can't be done", 3000);
            for (int i = 2; i <= 6; i++) {
                PathwalkerClient.LOGGER.info("Reason {}: {}", i, told(openai, i).get("reason"));
            }
            check("nothing is lost", stored(-6, 1, -3).equals(inside) && carried("emerald") == 6 && carried("diamond") == 5);
        }));

        scenario("procedure with chests by hand", () -> withChatGpt(openai -> {
            depot("procedure-hand");
            store(6, 1, 5, 4, "dirt", 10);
            store(6, 1, 5, 8, "dirt", 20);
            store(9, 1, 0, 2, "bread", 9);
            server("give @p minecraft:cobblestone 25");
            server("give @p minecraft:apple 3");
            String home = "\"waypoint\":\"depot\"";
            openai.answers.add(plan(step("replace", "cobblestone", "\"other_item\":\"dirt\"," + home), step("take_out", "bread", "\"amount\":4," + home),
                    step("put_in", "apple", "\"at\":\"0 103 6\",\"slot\":\"27\""), step("take_out", null, "\"at\":\"0 103 6\",\"slot\":\"27\""),
                    step("open", null, "\"at\":\"0 103 6\""), step("goto_position", "-9 101 9", "")));
            go("chests by hand", "procedure swap things", 3000);
            check("asked once, " + openai.requests.size() + " " + told(openai, openai.requests.size() - 1), openai.requests.size() == 1);
            check("the chest has " + stored(6, 1, 5), stored(6, 1, 5).equals(Map.of("cobblestone", 25)));
            check("carries dirt " + carried("dirt") + ", bread " + carried("bread") + ", apple " + carried("apple"),
                    carried("dirt") == 30 && carried("bread") == 4 && carried("apple") == 3);
            at("went on after the chest", -9, Y + 1, 9);
            command("wp remove depot");
        }));

        scenario("procedure with chests and barrels", () -> withChatGpt(openai -> {
            // The barrel is closer than the chest.
            fill(3, 1, 0, 3, 1, 0, "barrel[facing=up]");
            fill(3, 2, 0, 3, 2, 0, "stone");
            fill(7, 1, 0, 7, 1, 0, "chest");
            store(3, 1, 0, 0, "diamond", 3);
            server("give @p minecraft:apple 5");
            server("give @p minecraft:bread 5");
            String chest = "\"block\":\"chest\"";
            openai.answers.add(plan(step("put_in", "apple", "\"amount\":2"), step("put_in", "bread", "\"amount\":2," + chest),
                    step("take_out", "diamond", "\"amount\":1," + chest)));
            go("chests and barrels", "procedure put things somewhere", 2000);
            check("the nearest one of both " + stored(3, 1, 0), stored(3, 1, 0).equals(Map.of("diamond", 2, "apple", 2)) && carried("diamond") == 1);
            check("a chest is a chest " + stored(7, 1, 0), stored(7, 1, 0).equals(Map.of("bread", 2)) && openai.requests.size() == 1);
            fill(7, 1, 0, 7, 1, 0, "air");
            openai.answers.add(plan(step("break", "chest", "\"amount\":1")));
            openai.answers.add(plan(step("open", null, chest)));
            command("goto set containers false");
            go("no chest to break", "procedure break the chest", 1000);
            command("goto set containers true");
            check("the barrel is no chest to break " + told(openai, 2), told(openai, 2).get("reason").getAsString().contains("There is no chest within")
                    && blocks("barrel", 3, 1, 0, 3, 1, 0) == 1);
            check("opened the barrel", context.computeOnClient(c -> c.player.containerMenu instanceof ChestMenu));
            context.runOnClient(c -> c.player.closeContainer());
        }));

        scenario("procedure with blocks", () -> withChatGpt(openai -> {
            command("wp add safe -9 101 -9");
            command("wp protect safe 2");
            fill(-9, 1, -9, -9, 1, -9, "gold_block");
            fill(6, 1, 0, 6, 1, 0, "dirt");
            fill(6, 1, 3, 6, 1, 3, "lever[face=floor]");
            fill(3, 1, 7, 3, 2, 7, "stone");
            server("setblock -5 101 5 minecraft:oak_door[half=lower]");
            server("setblock -5 102 5 minecraft:oak_door[half=upper]");
            fill(-8, 0, 0, -6, 0, 0, "farmland[moisture=7]");
            fill(9, 0, 9, 9, 0, 9, "water");
            for (String what : List.of("chest 2", "torch 5", "wheat_seeds 8", "bucket", "stone_shovel", "oak_planks 9")) {
                server("give @p minecraft:" + what);
            }
            openai.answers.add(plan(step("place", "chest", "\"at\":\"3 101 -4\""), step("place", "torch", "\"amount\":3"), step("break", null, "\"at\":\"6 101 0\""),
                    step("use_block", null, "\"block\":\"lever\""), step("use_block", "oak_door", ""),
                    step("use_block", null, "\"block\":\"farmland\",\"other_item\":\"wheat_seeds\",\"amount\":3"),
                    step("use_block", null, "\"block\":\"water\",\"other_item\":\"bucket\""), step("place", "torch", "\"at\":\"3 102 6\""),
                    step("use_block", null, "\"at\":\"9 100 6\",\"other_item\":\"water_bucket\""), step("break", null, "\"block\":\"gold_block\"")));
            openai.answers.add(plan(step("use_block", null, "\"block\":\"crafting_table\"")));
            openai.answers.add(plan(step("place", "oak_planks", "\"at\":\"3 101 -4\"")));
            openai.answers.add(plan(step("place", "oak_planks", "\"at\":\"0 108 -4\"")));
            openai.answers.add(plan());
            go("blocks", "procedure do things with blocks", 4000);
            for (int i = 1; i < openai.requests.size(); i++) {
                PathwalkerClient.LOGGER.info("Reason {}: {} {}", i, told(openai, i).get("reason"), told(openai, i).get("steps_done"));
            }
            check("asked again only for what is wrong, " + openai.requests.size(), openai.requests.size() == 5
                    && told(openai, 1).get("reason").getAsString().contains("protected area") && told(openai, 1).getAsJsonArray("steps_done").size() == 9);
            block("chest placed", 3, 1, -4, "chest");
            block("torch on the wall", 3, 2, 6, "wall_torch}[facing=north");
            block("lever pulled", 6, 1, 3, "lever}[face=floor,facing=north,powered=true");
            block("door open", -5, 1, 5, "oak_door}[facing=north,half=lower,hinge=left,open=true");
            block("gold is still there", -9, 1, -9, "gold_block");
            check("three torches, " + blocks("torch", -14, 1, -14, 14, 3, 14), blocks("torch", -14, 1, -14, 14, 3, 14) == 3);
            check("three plants, " + blocks("wheat", -14, 1, -14, 14, 3, 14), blocks("wheat", -14, 1, -14, 14, 3, 14) == 3 && carried("wheat_seeds") == 5);
            check("dirt was picked up, " + carried("dirt"), blocks("dirt", 6, 1, 0, 6, 1, 0) == 0 && carried("dirt") == 1);
            block("water was moved", 9, 1, 6, "water}[level=0");
            check("the bucket is empty, " + carried("bucket"), carried("bucket") == 1 && context.computeOnClient(c -> !c.level.getFluidState(new BlockPos(9, Y, 9)).isSource()));
            fill(-14, 1, -14, 14, 3, 14, "air");
            fill(-14, 0, -14, 14, 0, 14, "stone");
            command("wp remove safe");
        }));

        scenario("procedure with the player's own things", () -> withChatGpt(openai -> {
            for (String what : List.of("iron_helmet", "diamond_helmet", "iron_boots", "shield", "diamond_sword", "dirt 20", "snowball 4", "shears", "bucket", "golden_apple 2")) {
                server("give @p minecraft:" + what);
            }
            server("summon minecraft:sheep 6 101 6 {NoAI:1b}");
            server("summon minecraft:sheep -6 101 6 {NoAI:1b}");
            server("summon minecraft:cow 6 101 -6 {NoAI:1b}");
            openai.answers.add(plan(step("equip", "iron_helmet", ""), step("equip", "diamond_helmet", ""), step("equip", "iron_boots", ""), step("equip", "shield", "\"slot\":\"offhand\""),
                    step("drop", "dirt", "\"amount\":13"), step("use_item", "snowball", "\"amount\":3"), step("use_item", "golden_apple", ""),
                    step("use_on_mob", "sheep", "\"other_item\":\"shears\",\"amount\":2"), step("use_on_mob", "cow", "\"other_item\":\"bucket\""),
                    step("take_off", null, "\"slot\":\"feet\""), step("equip", "diamond_sword", ""), step("take_off", "elytra", "")));
            openai.answers.add(plan(step("equip", "iron_leggings", "")));
            openai.answers.add(plan(step("use_on_mob", "pig", "")));
            openai.answers.add(plan());
            go("own things", "procedure do things with my things", 3000);
            for (int i = 1; i < openai.requests.size(); i++) {
                PathwalkerClient.LOGGER.info("Reason {}: {} {}", i, told(openai, i).get("reason"), told(openai, i).get("steps_done"));
            }
            check("only failed where it should, " + openai.requests.size(), openai.requests.size() == 4 && told(openai, 1).getAsJsonArray("steps_done").size() == 11);
            check("wears and holds the right things", context.computeOnClient(c -> c.player.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET)
                    && c.player.getItemBySlot(EquipmentSlot.FEET).isEmpty() && c.player.getOffhandItem().is(Items.SHIELD) && c.player.getMainHandItem().is(Items.DIAMOND_SWORD)));
            check("carries dirt " + carried("dirt") + ", snowballs " + carried("snowball") + ", milk " + carried("milk_bucket") + ", apples " + carried("golden_apple"),
                    carried("dirt") == 7 && carried("snowball") == 1 && carried("milk_bucket") == 1 && carried("golden_apple") == 1 && carried("iron_helmet") == 1);
            check("both sheep are shorn", context.computeOnClient(c -> {
                for (var e : c.level.entitiesForRendering()) {
                    if (e instanceof net.minecraft.world.entity.animal.sheep.Sheep sheep && !sheep.isSheared()) {
                        return false;
                    }
                }
                return true;
            }));
            server("kill @e[type=!player]");
        }));

        scenario("procedure with a bed and a brewing stand", () -> withChatGpt(openai -> {
            command("wp add corner 9 101 9");
            fill(3, 1, 0, 3, 1, 0, "barrel");
            fill(10, 1, 9, 10, 1, 9, "barrel");
            fill(-3, 1, 0, -3, 1, 0, "brewing_stand");
            server("setblock -6 101 6 minecraft:red_bed[part=head,facing=north]");
            server("setblock -6 101 7 minecraft:red_bed[part=foot,facing=north]");
            server("setblock 6 101 -6 minecraft:chest[facing=north,type=left]");
            server("setblock 7 101 -6 minecraft:chest[facing=north,type=right]");
            server("summon minecraft:cow 6 101 6 {NoAI:0b}");
            server("summon minecraft:cow 7 101 6 {NoAI:0b}");
            for (String what : List.of("blaze_powder 3", "nether_wart 2", "wheat 5", "paper 7")) {
                server("give @p minecraft:" + what);
            }
            server("time set day");
            String stand = "\"block\":\"brewing_stand\"";
            openai.answers.add(plan(step("put_in", "blaze_powder", "\"amount\":1," + stand), step("put_in", "nether_wart", stand),
                    step("put_in", "paper", "\"amount\":2,\"block\":\"barrel\",\"waypoint\":\"corner\""), step("put_in", "paper", "\"amount\":3,\"at\":\"7 101 -6\",\"slot\":\"54\""),
                    step("use_on_mob", "cow", "\"other_item\":\"wheat\",\"amount\":2"), step("wait", null, "\"amount\":6"),
                    step("use_block", null, "\"block\":\"#minecraft:beds\"")));
            openai.answers.add(plan());
            go("a bed and a brewing stand", "procedure get ready for the night", 3000);
            check("only the bed failed " + told(openai, openai.requests.size() - 1), openai.requests.size() == 2 && told(openai, 1).get("reason").getAsString().contains("can't sleep"));
            check("brewing stand " + stored(-3, 1, 0), stored(-3, 1, 0).equals(Map.of("nether_wart", 2)) && carried("blaze_powder") == 2);
            check("the barrel at the waypoint " + stored(10, 1, 9), stored(10, 1, 9).equals(Map.of("paper", 2)) && stored(3, 1, 0).isEmpty());
            check("the large chest " + stored(6, 1, -6) + stored(7, 1, -6), stored(6, 1, -6).size() + stored(7, 1, -6).size() == 1 && carried("paper") == 2);
            check("a calf was born", context.computeOnClient(c -> {
                int cows = 0;
                for (var e : c.level.entitiesForRendering()) {
                    cows += e.getType() == EntityTypes.COW ? 1 : 0;
                }
                return cows == 3;
            }));
            server("time set midnight");
            server("tick rate 100");
            context.waitTicks(10);
            openai.answers.add(plan(step("use_block", null, "\"at\":\"3 101 0\""), step("use_block", null, "\"block\":\"#minecraft:beds\""),
                    step("drop", "wheat", "\"amount\":1")));
            go("go to bed", "procedure go to bed", 1000);
            check("sleeps, then drops something", openai.requests.size() == 3 && context.computeOnClient(c -> !c.player.isSleeping()));
            openai.answers.add(plan(step("use_block", null, "\"block\":\"#minecraft:beds\"")));
            go("go to bed again", "procedure go to bed", 1000);
            check("is asleep", openai.requests.size() == 4 && context.computeOnClient(c -> c.player.isSleeping()));
            context.waitTicks(60);
            server("tick rate 500");
            server("time set day");
            context.waitTicks(150);
            server("kill @e[type=!player]");
            command("wp remove corner");
        }));

        scenario("procedure with a field", () -> withChatGpt(openai -> {
            field();
            command("wp add field 6 101 0");
            fill(-6, 1, 6, -6, 1, 6, "crafting_table");
            openai.answers.add(plan(step("farm", null, "\"waypoint\":\"field\""), step("craft", "bread", "\"amount\":2")));
            go("procedure with a field", "procedure make bread from my field", 8000);
            check("baked bread, " + carried("bread"), carried("bread") == 2 && openai.requests.size() == 1);
            command("wp remove field");
            server("gamerule minecraft:random_tick_speed 3");
        }));

        scenario("procedure that the player ends", () -> withChatGpt(openai -> {
            for (String end : List.of("procedure stop", "mine stop", "goto pos -5 101 0")) {
                server("tp @p 0.5 101 0.5");
                openai.answers.add(plan(step("goto_position", "11 101 11", ""), step("goto_position", "-11 101 -11", "")));
                command("procedure walk around");
                for (int i = 0; i < 1000 && !context.computeOnClient(c -> PathwalkerClient.walker.active()); i++) {
                    context.waitTick();
                }
                context.waitTicks(5);
                command(end);
                context.waitTicks(3);
                check("ended by " + end, context.computeOnClient(c -> !PathwalkerClient.procedure.active()
                        && PathwalkerClient.walker.active() == end.startsWith("goto")));
                command("goto stop");
            }
        }));

        scenario("procedure with the other steps", () -> withChatGpt(openai -> {
            depot("procedure-other");
            command("wp add far -9 101 9");
            server("item replace entity @p inventory.3 with minecraft:cobblestone 20");
            server("give @p minecraft:iron_sword");
            server("summon minecraft:chicken 3 101 -9 {NoAI:1b}");
            fill(-9, 1, -9, -9, 1, -9, "gold_block");
            openai.answers.add(plan(step("put_away", null, "\"waypoint\":\"depot\""), step("sort_chests", null, "\"waypoint\":\"depot\""),
                    step("hunt", "chicken", "\"amount\":1"), step("goto_block", "gold_block", ""), step("craft", "arrow", "\"amount\":4,\"counting\":[\"iron_sword\"]")));
            openai.answers.add(plan(step("mine", "stone", "\"amount\":1,\"counting\":[\"iron_sword\"]"),
                    step("goto_waypoint", null, "\"waypoint\":\"far\"")));
            go("the other steps", "procedure tidy up", 4000);
            check("cobblestone is in the chests " + storedInDepot(), storedInDepot().getOrDefault("cobblestone", 0) == 20);
            check("the chicken is gone", context.computeOnClient(c -> {
                for (var e : c.level.entitiesForRendering()) {
                    if (e.getType() == EntityTypes.CHICKEN) {
                        return false;
                    }
                }
                return true;
            }));
            at("at the waypoint", -9, Y + 1, 9);
            check("says why arrows can't be had", openai.requests.size() == 2 && told(openai, 1).has("reason"));
            command("wp remove depot");
            command("wp remove far");
        }));
    }

    /** What the chat box offers after this text. */
    private List<String> suggestions(String text) {
        return context.computeOnClient(c -> {
            var parsed = c.player.connection.commandSuggestions()
                    .parse(text, c.player.connection.getSuggestionsProvider());
            return parsed.computeSuggestions(text.length()).join().getList().stream()
                    .map(Suggestion::getText).toList();
        });
    }

    private String craftProblem(String item) {
        return context.computeOnClient(c -> new SupplyJob(PathwalkerClient.walker, PathwalkerClient.config,
                PathwalkerClient.waypoints, Recipes.of(c),
                BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(item)), 1).problem(c.player));
    }

    private int carried(String item) {
        return context.computeOnClient(c -> {
            int count = 0;
            for (int slot = 0; slot < 36; slot++) {
                var stack = c.player.getInventory().getItem(slot);
                count += stack.getItem().toString().equals("minecraft:" + item) ? stack.getCount() : 0;
            }
            return count;
        });
    }

    /** A field of 9 by 9 with water in the middle: wheat, of which a row isn't ripe, carrots, potatoes and beetroots. */
    private void field() {
        server("gamerule minecraft:random_tick_speed 0");
        // What stood on the ground of the scenario before has fallen off.
        server("kill @e[type=item]");
        fill(2, 0, -4, 10, 0, 4, "farmland[moisture=7]");
        fill(6, 0, 0, 6, 0, 0, "water");
        fill(2, 1, -4, 10, 1, -1, "wheat[age=7]");
        fill(2, 1, -2, 10, 1, -2, "wheat[age=3]");
        fill(2, 1, 0, 10, 1, 1, "carrots[age=7]");
        fill(2, 1, 2, 10, 1, 3, "potatoes[age=7]");
        fill(2, 1, 4, 10, 1, 4, "beetroots[age=3]");
        fill(6, 1, 0, 6, 1, 0, "air");
        context.waitTicks(5);
    }

    private void fieldIsBack(String name, long wheat) {
        context.waitTicks(10);
        check(name + ": farmland is whole, " + blocks("farmland", 2, 0, -4, 10, 0, 4), blocks("farmland", 2, 0, -4, 10, 0, 4) == 80);
        check(name + ": wheat is planted again, " + blocks("wheat", 2, 1, -4, 10, 1, 4), blocks("wheat", 2, 1, -4, 10, 1, 4) == wheat);
        check(name + ": carrots, potatoes and beetroots too", blocks("carrots", 2, 1, 0, 10, 1, 1) == 17 && blocks("potatoes", 2, 1, 2, 10, 1, 3) == 18
                && blocks("beetroots", 2, 1, 4, 10, 1, 4) == 9);
        block(name + ": what is ripe was harvested", 9, 1, -4, "wheat}[age=0");
        block(name + ": what isn't ripe stays", 9, 1, -2, "wheat}[age=3");
    }

    /** How many items lie around. */
    private int dropped() {
        return context.computeOnClient(c -> {
            int count = 0;
            for (var e : c.level.entitiesForRendering()) {
                if (e.getType() == EntityTypes.ITEM) {
                    PathwalkerClient.LOGGER.info("SCENARIO left {} at {}, {} ticks old", ((ItemEntity) e).getItem(), e.position(), e.tickCount);
                    count++;
                }
            }
            return count;
        });
    }

    /** How many items of any kind the player carries. */
    private int items() {
        return context.computeOnClient(c -> {
            int count = 0;
            for (int slot = 0; slot < 36; slot++) {
                count += c.player.getInventory().getItem(slot).getCount();
            }
            return count;
        });
    }

    /** Stone all over with a lake of four blocks deep in it, from x 2 to 12. */
    private void pond() {
        fill(-14, -9, -14, 14, 0, 14, "stone");
        fill(2, -3, -8, 12, 0, 8, "water");
        context.waitTicks(10);
    }

    /** A channel along x in which water runs from -8 towards higher x, with the player in the middle of it. */
    private void stream() {
        fill(-14, 1, -14, 14, 3, 14, "bedrock");
        fill(-8, 1, -1, 8, 3, 1, "air");
        fill(-8, 1, -1, -8, 1, 1, "water");
        server("tp @p -0.5 101 0.5");
        context.waitTicks(80);
    }

    private long blocks(String name, int x1, int y1, int z1, int x2, int y2, int z2) {
        return context.computeOnClient(c -> BlockPos.betweenClosedStream(x1, Y + y1, z1, x2, Y + y2, z2)
                .filter(p -> BlockMatcher.matcher("minecraft:" + name).test(c.level.getBlockState(p))).count());
    }

    private void at(String name, int x, int y, int z) {
        BlockPos pos = context.computeOnClient(c -> c.player.blockPosition());
        check(name + " ended at " + pos.toShortString(), pos.equals(new BlockPos(x, y, z)));
    }

    /** A wall across the way with a door in it. */
    private void doorway(int x, String door, boolean open) {
        fill(x, 1, -14, x, 14, 14, "bedrock");
        fill(x, 1, 0, x, 1, 0, door + ",half=lower,open=" + open + "]");
        fill(x, 2, 0, x, 2, 0, door + ",half=upper,open=" + open + "]");
    }

    /** Whether the server agrees that a door or gate is closed. */
    private boolean isClosed(int x, int y, int z) {
        context.waitTicks(2);
        return world.getServer().computeOnServer(s -> s.overworld().getBlockState(new BlockPos(x, Y + y, z)))
                .toString().contains("open=false");
    }

    private void block(String name, int x, int y, int z, String expected) {
        BlockState state = context.computeOnClient(c -> c.level.getBlockState(new BlockPos(x, Y + y, z)));
        check(name, state.toString().contains("minecraft:" + expected));
    }

    // Trying to break it

    /** Nothing is held, open or going on any more. */
    private void quiet(String name) {
        context.waitTicks(3);
        String held = context.computeOnClient(c -> (PathwalkerClient.walker.active() ? "active " : "")
                + (PathwalkerClient.walker.pausedTitle() != null ? "paused " : "")
                + (c.gui.screen() != null ? c.gui.screen().getClass().getSimpleName() + " " : "")
                + (c.player.containerMenu != c.player.inventoryMenu ? "container " : "") + (c.options.keyUp.isDown() ? "up " : "")
                + (c.options.keyAttack.isDown() ? "attack " : "") + (c.options.keyUse.isDown() ? "use " : "")
                + (c.options.keyJump.isDown() ? "jump " : "") + (c.options.keyShift.isDown() ? "shift " : "")
                + (c.gameMode.isDestroying() ? "destroying" : ""));
        check(name + ": nothing is held or going on [" + held + "]", held.isEmpty());
    }

    private void dieAndComeBack() {
        server("kill @p");
        context.waitTicks(20);
        Drawing.enabled = true;
        context.runOnClient(c -> c.player.respawn());
        context.waitTicks(5);
        context.waitFor(c -> c.gui.screen() == null);
        Drawing.enabled = false;
        server("tp @p 0.5 101 0.5 0 0");
        context.waitTicks(10);
    }

    /** Waits until a screen of this kind is open, at most so many ticks. */
    private boolean waitForMenu(Class<?> menu, int limit) {
        for (int i = 0; i < limit; i++) {
            if (context.computeOnClient(c -> menu.isInstance(c.player.containerMenu))) {
                return true;
            }
            context.waitTick();
        }
        return false;
    }

    private void stress() {
        scenario("hard: dies while mining", () -> {
            fill(4, 1, -2, 8, 2, 2, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            begin("mine iron_ore 40", 40);
            dieAndComeBack();
            quiet("after dying in the mine");
            go("a trip after dying", "goto pos -10 101 -10", 400);
            at("a trip after dying", -10, Y + 1, -10);
            command("wp remove death");
        });
        scenario("hard: dies at a chest", () -> {
            depot("hard-chest");
            for (int i = 0; i < 20; i++) {
                server("give @p minecraft:cobblestone 64");
            }
            command("putaway depot");
            check("a chest was opened", waitForMenu(ChestMenu.class, 600));
            dieAndComeBack();
            quiet("after dying at a chest");
            go("a trip after dying at a chest", "goto pos -10 101 -10", 400);
            at("a trip after dying at a chest", -10, Y + 1, -10);
            command("wp remove death");
            command("wp remove depot");
        });
        scenario("hard: dies at the crafting table", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            server("give @p minecraft:stick 64");
            server("give @p minecraft:stick 64");
            server("give @p minecraft:stick 64");
            command("craft ladder 80");
            check("the table was opened", waitForMenu(net.minecraft.world.inventory.CraftingMenu.class, 600));
            dieAndComeBack();
            quiet("after dying at the table");
            server("give @p minecraft:stick 21");
            go("craft after dying", "craft ladder 7", 600);
            check("ladders after dying, got " + carried("ladder"), carried("ladder") == 9);
            command("wp remove death");
        });
        scenario("hard: leaves the dimension while mining", () -> {
            server("execute in minecraft:the_nether run forceload add 0 0");
            context.waitTicks(20);
            server("execute in minecraft:the_nether run fill -6 200 -6 6 200 6 minecraft:stone");
            server("execute in minecraft:the_nether run fill -6 201 -6 6 204 6 minecraft:air");
            fill(4, 1, -2, 8, 2, 2, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            begin("mine iron_ore 40", 40);
            Drawing.enabled = true;
            server("execute in minecraft:the_nether run tp @p 0.5 201 0.5");
            context.waitTicks(20);
            context.waitFor(c -> c.gui.screen() == null);
            quiet("in the Nether after mining");
            go("a trip in the Nether", "goto pos 4 201 4", 400);
            check("arrived in the Nether", context.computeOnClient(c -> c.player.blockPosition().equals(new BlockPos(4, 201, 4))));
            server("execute in minecraft:overworld run tp @p 0.5 101 0.5");
            context.waitTicks(20);
            context.waitFor(c -> c.gui.screen() == null);
            Drawing.enabled = false;
            server("execute in minecraft:the_nether run forceload remove 0 0");
        });
        scenario("hard: leaves the dimension at a chest", () -> {
            server("execute in minecraft:the_nether run forceload add 0 0");
            context.waitTicks(20);
            server("execute in minecraft:the_nether run fill -6 200 -6 6 200 6 minecraft:stone");
            server("execute in minecraft:the_nether run fill -6 201 -6 6 204 6 minecraft:air");
            depot("hard-nether");
            for (int i = 0; i < 20; i++) {
                server("give @p minecraft:cobblestone 64");
            }
            command("putaway depot");
            check("a chest was opened", waitForMenu(ChestMenu.class, 600));
            int before = items();
            Drawing.enabled = true;
            server("execute in minecraft:the_nether run tp @p 0.5 201 0.5");
            context.waitTicks(20);
            context.waitFor(c -> c.gui.screen() == null);
            quiet("in the Nether after the chest");
            server("execute in minecraft:overworld run tp @p 0.5 101 0.5");
            context.waitTicks(20);
            context.waitFor(c -> c.gui.screen() == null);
            Drawing.enabled = false;
            int stored = total(storedInDepot());
            check("nothing got lost between chest and Nether, " + (items() + stored), items() + stored == 20 * 64);
            go("puts away after coming back", "putaway depot", 2000);
            check("all of it is stored in the end, " + storedInDepot(), total(storedInDepot()) + items() == 20 * 64);
            server("execute in minecraft:the_nether run forceload remove 0 0");
            command("wp remove depot");
        });
        scenario("hard: the pickaxe breaks", () -> {
            fill(4, 1, -2, 6, 1, 2, "iron_ore");
            server("give @p minecraft:iron_pickaxe[damage=240]");
            go("mine with a pickaxe that breaks", "mine iron_ore 12", 1500);
            check("the pickaxe is kept", carried("iron_pickaxe") == 1);
            check("ore is left, " + blocks("iron_ore", 4, 1, -2, 6, 1, 2), blocks("iron_ore", 4, 1, -2, 6, 1, 2) == 10);
            quiet("after the pickaxe broke");
        });
        scenario("hard: the axe breaks", () -> {
            meadow();
            tree("oak", 6, 1, 0);
            tree("oak", 6, 1, 5);
            server("give @p minecraft:wooden_axe[damage=52]");
            go("cut trees with an axe that breaks", "mine #minecraft:logs 4", 3000);
            check("got the logs by hand, " + carried("oak_log"), carried("oak_log") == 4 && carried("wooden_axe") == 1);
            quiet("after the axe broke");
        });
        scenario("hard: starving on a trip", () -> {
            hunger(0);
            run("a trip without food", "goto pos 12 101 12", 900);
            at("a trip without food", 12, Y + 1, 12);
            fill(4, 1, -2, 4, 1, 2, "stone");
            server("give @p minecraft:iron_pickaxe");
            server("tp @p 0.5 101 0.5");
            hunger(0);
            run("mining without food", "mine stone 5", 1500);
            check("mined while starving, " + carried("cobblestone"), carried("cobblestone") == 5 || !context.computeOnClient(c -> c.player.isAlive()) || lowestHealth <= 6);
            quiet("after starving");
        });
        scenario("hard: the ore disappears", () -> {
            fill(8, 1, -2, 10, 2, 2, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            command("goto set range 32");
            begin("mine iron_ore 30", 25);
            fill(8, 1, -2, 10, 2, 2, "air");
            int waited = 0;
            while (waited++ < 600 && isBusy()) {
                context.waitTick();
            }
            check("mining ends when the ore is gone, after " + waited, !isBusy());
            quiet("after the ore was gone");
            command("goto set range unlimited");
        });
        scenario("hard: the chests disappear", () -> {
            depot("hard-gone");
            for (int i = 0; i < 20; i++) {
                server("give @p minecraft:cobblestone 64");
            }
            command("putaway depot");
            check("a chest was opened", waitForMenu(ChestMenu.class, 600));
            for (int[] p : DEPOT) {
                fill(p[0], p[1], p[2], p[0], p[1], p[2], "air");
            }
            server("kill @e[type=item]");
            int waited = 0;
            while (waited++ < 1500 && isBusy()) {
                context.waitTick();
            }
            check("putting away ends when the chests are gone, after " + waited, !isBusy());
            quiet("after the chests were gone");
            command("wp remove depot");
        });
        scenario("hard: the crops disappear", () -> {
            field();
            command("wp add field 6 101 0");
            begin("farm field", 60);
            fill(2, 1, -4, 10, 1, 4, "air");
            fill(2, 0, -4, 10, 0, 4, "stone");
            server("kill @e[type=item]");
            int waited = 0;
            while (waited++ < 2000 && isBusy()) {
                context.waitTick();
            }
            check("farming ends when the field is gone, after " + waited, !isBusy());
            quiet("after the field was gone");
            command("wp remove field");
            server("gamerule minecraft:random_tick_speed 3");
        });
        scenario("hard: another task at a chest", () -> {
            depot("hard-other");
            for (int i = 0; i < 20; i++) {
                server("give @p minecraft:cobblestone 64");
            }
            command("putaway depot");
            check("a chest was opened", waitForMenu(ChestMenu.class, 600));
            go("a trip from the chest", "goto pos -10 101 -10", 600);
            at("a trip from the chest", -10, Y + 1, -10);
            quiet("after a trip from the chest");
            check("nothing got lost, " + (items() + total(storedInDepot())), items() + total(storedInDepot()) == 20 * 64);
            command("wp remove depot");
        });
        scenario("hard: another task at the table", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            for (int i = 0; i < 6; i++) {
                server("give @p minecraft:stick 64");
            }
            command("craft ladder 160");
            check("the table was opened", waitForMenu(net.minecraft.world.inventory.CraftingMenu.class, 600));
            context.waitTicks(7);
            go("a trip from the table", "goto pos -10 101 -10", 600);
            at("a trip from the table", -10, Y + 1, -10);
            quiet("after a trip from the table");
            // What was in the grid comes back with the server's next word, which takes a while when it is busy.
            for (int i = 0; i < 400 && carried("stick") + carried("ladder") / 3 * 7 != 6 * 64; i++) {
                context.waitTick();
            }
            int sticks = carried("stick"), ladders = carried("ladder");
            check("no sticks got lost: " + sticks + " sticks, " + ladders + " ladders", sticks + ladders / 3 * 7 == 6 * 64 && dropped() == 0);
            int kept = world.getServer().computeOnServer(sv -> sv.getPlayerList().getPlayers().get(0).getInventory().countItem(net.minecraft.world.item.Items.STICK)
                    + sv.getPlayerList().getPlayers().get(0).getInventory().countItem(net.minecraft.world.item.Items.LADDER) / 3 * 7);
            check("and the server has the sticks too, " + kept, kept == 6 * 64);
        });
        scenario("hard: paused task, then others, then on", () -> {
            fill(8, 1, -2, 10, 2, 2, "iron_ore");
            fill(-9, 1, -2, -8, 1, 2, "coal_ore");
            server("give @p minecraft:iron_pickaxe");
            begin("mine iron_ore 30", 30);
            pause("mining iron");
            begin("mine coal_ore 10", 20);
            pause("mining coal");
            go("a trip in between", "goto pos 0 101 12", 600);
            go("coal goes on", "resume", 2000);
            check("all the coal, " + carried("coal"), carried("coal") == 10);
            go("iron goes on", "resume", 3000);
            check("all the iron, " + carried("raw_iron"), carried("raw_iron") == 30);
            quiet("after going on twice");
        });
        scenario("hard: many tasks in a row", () -> {
            server("give @p minecraft:iron_pickaxe");
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            System.gc();
            long before = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
            long first = 0, last = 0;
            for (int round = 0; round < 40; round++) {
                fill(4, 1, -2, 5, 1, 2, "stone");
                long start = System.nanoTime();
                run("round " + round + " there", "goto pos 12 101 " + (round % 2 == 0 ? 12 : -12), 600);
                run("round " + round + " mine", "mine stone 10", 900);
                run("round " + round + " back", "goto 0 101 0", 600);
                server("give @p minecraft:stick 7");
                run("round " + round + " craft", "craft ladder 3", 600);
                server("clear @p minecraft:cobblestone");
                server("clear @p minecraft:ladder");
                long took = (System.nanoTime() - start) / 1_000_000;
                first = round == 1 ? took : first;
                last = took;
                if (isBusy() || carried("stick") > 0) {
                    check("round " + round + " went through", false);
                    break;
                }
            }
            System.gc();
            long after = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
            PathwalkerClient.LOGGER.info("SCENARIO many tasks: memory {} MB to {} MB, a round took {} ms at first and {} ms in the end",
                    before >> 20, after >> 20, first, last);
            check("memory doesn't grow much, " + (before >> 20) + " to " + (after >> 20) + " MB", after - before < 150L << 20);
            check("rounds don't get slower, " + first + " to " + last + " ms", last < first * 2 + 500);
            quiet("after many tasks");
        });
    }

    private int lying() {
        return context.computeOnClient(c -> {
            int count = 0;
            for (var e : c.level.entitiesForRendering()) {
                if (e instanceof ItemEntity item) {
                    count += item.getItem().getCount();
                }
            }
            return count;
        });
    }

    private void waitUntilIdle(String name, int limit) {
        int waited = 0;
        while (waited++ < limit && isBusy()) {
            context.waitTick();
        }
        check(name + " ends by itself, after " + waited + " ticks", !isBusy());
        if (isBusy()) {
            command("goto stop");
        }
    }

    private void stress2() {
        scenario("hard: the fishing rod breaks", () -> {
            fill(6, -3, -13, 13, 0, 13, "water");
            server("give @p minecraft:fishing_rod[damage=62]");
            run("fish with a rod that breaks", "fish 6", 12000);
            check("the rod is used up", carried("fishing_rod") == 0);
            quiet("after the rod broke");
        });
        scenario("hard: fishing with a full inventory", () -> {
            fill(6, -3, -13, 13, 0, 13, "water");
            for (int i = 0; i < 35; i++) {
                server("give @p minecraft:bedrock 64");
            }
            server("give @p minecraft:fishing_rod");
            run("fish with a full inventory", "fish 3", 6000);
            check("still has the bedrock", carried("bedrock") == 35 * 64);
            quiet("after fishing with a full inventory");
        });
        scenario("hard: the table disappears", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            for (int i = 0; i < 6; i++) {
                server("give @p minecraft:stick 64");
            }
            command("craft ladder 160");
            check("the table was opened", waitForMenu(net.minecraft.world.inventory.CraftingMenu.class, 600));
            context.waitTicks(6);
            fill(8, 1, 3, 8, 1, 3, "air");
            waitUntilIdle("crafting without the table", 1500);
            quiet("after the table was gone");
            // What was in the grid comes back with the server's next word, which takes a while when it is busy.
            for (int i = 0; i < 400 && carried("stick") + carried("ladder") / 3 * 7 != 6 * 64; i++) {
                context.waitTick();
            }
            int sticks = carried("stick"), ladders = carried("ladder");
            check("no sticks got lost without the table: " + sticks + " sticks, " + ladders + " ladders, " + lying() + " lying about",
                    sticks + ladders / 3 * 7 == 6 * 64 && lying() == 0);
            int there = world.getServer().computeOnServer(sv -> sv.getPlayerList().getPlayers().get(0).getInventory().countItem(net.minecraft.world.item.Items.STICK)
                    + sv.getPlayerList().getPlayers().get(0).getInventory().countItem(net.minecraft.world.item.Items.LADDER) / 3 * 7);
            check("and the server has them too, " + there, there == 6 * 64);
        });
        scenario("hard: the materials disappear", () -> {
            fill(8, 1, 3, 8, 1, 3, "crafting_table");
            for (int i = 0; i < 6; i++) {
                server("give @p minecraft:stick 64");
            }
            command("goto set range 32");
            command("craft ladder 160");
            check("the table was opened", waitForMenu(net.minecraft.world.inventory.CraftingMenu.class, 600));
            context.waitTicks(6);
            server("clear @p minecraft:stick");
            waitUntilIdle("crafting without the sticks", 3000);
            quiet("after the sticks were gone");
            command("goto set range unlimited");
        });
        scenario("hard: a chest is broken while sorting", () -> {
            depot("hard-sort");
            Map<String, Integer> all = mess(60);
            command("sortchests depot");
            check("a chest was opened", waitForMenu(ChestMenu.class, 600));
            context.waitTicks(40);
            int[] p = DEPOT[0];
            // So that what is in it falls out, as when somebody breaks it.
            server("setblock " + p[0] + " " + (Y + p[1]) + " " + p[2] + " minecraft:air destroy");
            waitUntilIdle("sorting with a chest gone", 6000);
            quiet("after a chest was gone");
            int left = items() + lying();
            for (int[] d : DEPOT) {
                left += d == p ? 0 : total(stored(d[0], d[1], d[2]));
            }
            // The chest itself lies there as well.
            check("nothing got lost while sorting, " + left + " of " + (total(all) + 1), left == total(all) + 1);
            command("wp remove depot");
        });
        scenario("hard: places that can't be reached", () -> {
            run("into the bedrock", "goto pos 0 95 0", 1200);
            check("gave up on the bedrock", !isBusy());
            run("up into the sky", "goto pos 3 180 3", 1200);
            check("gave up on the sky", !isBusy());
            run("below the world", "goto pos 3 -200 3", 1200);
            check("gave up below the world", !isBusy());
            run("above the world", "goto pos 3 2000 3", 1200);
            check("gave up above the world", !isBusy());
            quiet("after places that can't be reached");
        });
        scenario("hard: the mob dies on the way", () -> {
            server("summon minecraft:cow 12 101 12 {NoAI:1b}");
            server("effect give @p minecraft:slowness 60 3 true");
            command("goto set range 32");
            begin("goto mob cow", 30);
            server("kill @e[type=minecraft:cow]");
            waitUntilIdle("the trip to a cow that died", 600);
            server("effect clear @p");
            server("kill @e[type=item]");
            command("goto set range unlimited");
            quiet("after the cow died");
        });
        scenario("hard: pause and go on in a hurry", () -> {
            server("effect give @p minecraft:slowness 60 2 true");
            begin("goto pos 12 101 12", 5);
            for (int i = 0; i < 12; i++) {
                command("pause");
                command("resume");
                command("resume");
                command("pause");
                command("pause");
                context.waitTicks(i % 3);
                command("resume");
            }
            server("effect clear @p");
            for (int i = 0; i < 5 && pausedTitle() != null; i++) {
                command("resume");
                context.waitTicks(3);
            }
            waitUntilIdle("the trip with many pauses", 900);
            at("the trip with many pauses", 12, Y + 1, 12);
            quiet("after many pauses");
        });
        scenario("hard: the waypoint is removed on the way", () -> {
            command("wp add far 12 101 12");
            server("effect give @p minecraft:slowness 60 3 true");
            begin("goto far", 20);
            command("wp remove far");
            server("effect clear @p");
            waitUntilIdle("the trip to a removed waypoint", 600);
            quiet("after the waypoint was removed");
        });
        scenario("hard: stopping when nothing is going on", () -> {
            for (String c : List.of("goto stop", "mine stop", "craft stop", "build stop", "hunt stop", "fish stop", "farm stop", "putaway stop",
                    "sortchests stop", "transferstorage stop", "transferstorage", "procedure stop", "pause", "resume", "expose off", "expose", "wp list", "goto set", "goto protect list",
                    "goto place list", "build schematics", "procedure", "guard off", "wp remove nothing", "wp protect nothing 5",
                    "wp chests nothing", "goto waypoint nothing", "farm nothing", "putaway nothing", "sortchests nothing", "transferstorage nothing nothing", "transferstorage nothing nowhere",
                    "build starter_home nothing", "craft nothing_at_all", "mine nothing_at_all 3", "hunt nothing_at_all 3", "goto nothing_at_all",
                    "goto structure nothing_at_all", "goto biome nothing_at_all", "build materials nothing.schem", "build schematic nothing.schem nothing")) {
                command(c);
                context.waitTicks(2);
            }
            quiet("after stopping nothing");
            go("a trip after all that", "goto pos 5 101 5", 300);
            at("a trip after all that", 5, Y + 1, 5);
        });
        scenario("hard: as a spectator", () -> {
            fill(4, 1, -2, 4, 1, 2, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("gamemode spectator @p");
            context.waitTicks(5);
            command("goto set range 32");
            for (String c : List.of("goto pos 10 101 10", "mine iron_ore 3", "craft stick 4", "fish 2", "hunt cow 1")) {
                command(c);
                waitUntilIdle(c + " as a spectator", 600);
            }
            command("goto set range unlimited");
            server("gamemode survival @p");
            server("tp @p 0.5 101 0.5");
            context.waitTicks(5);
            quiet("after being a spectator");
        });
        scenario("hard: in a minecart", () -> {
            fill(-3, 1, 0, 3, 1, 0, "rail");
            server("summon minecraft:minecart 0.5 101 0.5");
            context.waitTicks(5);
            server("ride @p mount @e[type=minecraft:minecart,limit=1]");
            context.waitTicks(10);
            fill(4, 1, 4, 4, 1, 6, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            for (String c : List.of("goto pos 10 101 10", "mine iron_ore 3")) {
                command(c);
                waitUntilIdle(c + " in a minecart", 900);
            }
            server("ride @p dismount");
            server("kill @e[type=minecraft:minecart]");
            server("kill @e[type=item]");
            quiet("after the minecart");
        });
        scenario("hard: lava and monsters while mining", () -> {
            night();
            fill(3, 0, -3, 5, 0, 3, "lava");
            fill(8, 1, -2, 9, 2, 2, "iron_ore");
            fill(8, 1, -3, 9, 2, -3, "lava");
            server("give @p minecraft:iron_pickaxe");
            server("give @p minecraft:iron_sword");
            server("give @p minecraft:cooked_beef 16");
            for (String slot : List.of("head with minecraft:iron_helmet", "chest with minecraft:iron_chestplate", "legs with minecraft:iron_leggings", "feet with minecraft:iron_boots")) {
                server("item replace entity @p armor." + slot);
            }
            server("summon minecraft:zombie -10 101 6 {IsBaby:0b}");
            server("summon minecraft:zombie 12 101 -10 {IsBaby:0b}");
            server("summon minecraft:skeleton -10 101 -6 {equipment:{mainhand:{id:\"minecraft:bow\"}}}");
            command("guard on");
            fight("mine by lava among monsters", "mine iron_ore 12", 6000);
            command("guard off");
            check("alive with the ore, " + carried("raw_iron"), context.computeOnClient(c -> c.player.isAlive()) && (carried("raw_iron") >= 12 || lowestHealth <= 6));
            quiet("after mining among monsters");
        });
        scenario("hard: dies while building", () -> {
            meadow();
            giveHouse();
            command("wp add home 2 101 -3");
            command("wp protect home 8");
            command("build starter_home home");
            context.waitTicks(600);
            server("gamerule minecraft:keep_inventory true");
            dieAndComeBack();
            server("gamerule minecraft:keep_inventory false");
            quiet("after dying on the building site");
            go("build after dying", "build starter_home home", 4000);
            house("after dying", 2, 1, -3);
            command("wp protect home off");
            command("wp remove home");
            command("wp remove death");
        });
        scenario("hard: lit up blocks and another dimension", () -> {
            server("execute in minecraft:the_nether run forceload add 0 0");
            context.waitTicks(20);
            server("execute in minecraft:the_nether run fill -6 200 -6 6 200 6 minecraft:stone");
            server("execute in minecraft:the_nether run fill -6 201 -6 6 204 6 minecraft:air");
            fill(4, 1, 4, 4, 1, 6, "chest");
            command("expose chest");
            context.waitTicks(40);
            Drawing.enabled = true;
            server("execute in minecraft:the_nether run tp @p 0.5 201 0.5");
            context.waitTicks(40);
            context.waitFor(c -> c.gui.screen() == null);
            context.waitTicks(40);
            server("execute in minecraft:overworld run tp @p 0.5 101 0.5");
            context.waitTicks(20);
            context.waitFor(c -> c.gui.screen() == null);
            Drawing.enabled = false;
            context.waitTicks(60);
            check("chests are lit up again, " + exposed("chest").size(), exposed("chest").size() == 3);
            command("expose off");
            server("execute in minecraft:the_nether run forceload remove 0 0");
            quiet("after lighting up blocks");
        });
        scenario("hard: a mistake inside the mod", () -> {
            int[] calls = new int[2];
            context.runOnClient(c -> PathwalkerClient.walker.start(c, new Job() {
                @Override
                public void work(Minecraft client, net.minecraft.client.player.LocalPlayer player) {
                    calls[0]++;
                    client.options.keyUp.setDown(true);
                    throw new IllegalStateException("made up for the test");
                }

                @Override
                public void failed(String reason) { }

                @Override
                public void close() {
                    calls[1]++;
                    throw new IllegalStateException("made up for the test, while ending");
                }
            }));
            context.waitTicks(10);
            check("the job that throws is given up, after " + calls[0] + " calls", calls[0] == 1 && calls[1] >= 1);
            quiet("after a mistake inside the mod");
            go("a trip after a mistake", "goto pos 5 101 5", 300);
            at("a trip after a mistake", 5, Y + 1, 5);
        });
        scenario("hard: a settings file that can't be read", () -> {
            java.nio.file.Path file = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("pathwalker.json");
            java.nio.file.Path broken = file.resolveSibling("pathwalker.json.broken");
            try {
                String before = java.nio.file.Files.exists(file) ? java.nio.file.Files.readString(file) : null;
                String cut = "{\n  \"protectedBlocks\": [\n    \"minecraft:oak_planks\",\n    \"minecraft:gla";
                java.nio.file.Files.writeString(file, cut);
                Config read = Config.load();
                check("digging is off with an unreadable file", !read.breaking);
                read.save();
                check("the player's file is kept", java.nio.file.Files.exists(broken) && java.nio.file.Files.readString(broken).equals(cut));
                java.nio.file.Files.writeString(file, "{\"batch\": 0, \"maxFall\": 900, \"protectedBlocks\": [null, \"minecraft:glass\"]}");
                Config odd = Config.load();
                check("odd values are put right: " + odd.batch + " " + odd.maxFall + " " + odd.protectedBlocks,
                        odd.batch == 1 && odd.maxFall == 20 && odd.protectedBlocks.equals(List.of("minecraft:glass")) && odd.breaking);
                java.nio.file.Files.deleteIfExists(broken);
                if (before == null) {
                    java.nio.file.Files.deleteIfExists(file);
                } else {
                    java.nio.file.Files.writeString(file, before);
                }
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    /** A pool of lava one deep in the floor, three wide, with the player in the middle of it and in armor. */
    private void intoLava() {
        for (String slot : List.of("head with minecraft:iron_helmet", "chest with minecraft:iron_chestplate", "legs with minecraft:iron_leggings", "feet with minecraft:iron_boots")) {
            server("item replace entity @p armor." + slot);
        }
        fill(3, 0, -3, 5, 0, 3, "lava");
        context.waitTicks(5);
    }

    /** How many ticks it takes until the player is out of the lava, or -1 when that takes too long. Puts the fire out then. */
    private int outOfLava(int limit) {
        int ticks = 0;
        while (ticks < limit && context.computeOnClient(c -> c.player.isInLava() || !c.player.onGround())) {
            context.waitTick();
            ticks++;
        }
        float health = context.computeOnClient(c -> c.player.getHealth());
        boolean out = context.computeOnClient(c -> c.player.isAlive() && !c.player.isInLava());
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().get(0);
            player.clearFire();
            player.setHealth(player.getMaxHealth());
        });
        server("effect give @p minecraft:fire_resistance 20 0 true");
        PathwalkerClient.LOGGER.info("SCENARIO out of the lava: {} after {} ticks with {} health", out, ticks, health);
        return out && health > 6 ? ticks : -1;
    }

    private void stress3() {
        scenario("hard: pushed into lava on a trip", () -> {
            intoLava();
            begin("goto pos -12 101 0", 3);
            server("tp @p 4.5 100.2 0.5");
            context.waitTicks(3);
            int ticks = outOfLava(200);
            check("gets out of the lava on a trip, after " + ticks + " ticks", ticks >= 0);
            waitUntilIdle("the trip after the lava", 900);
            at("the trip after the lava", -12, Y + 1, 0);
            server("effect clear @p");
            quiet("after the lava");
        });
        scenario("hard: pushed into lava while guarding", () -> {
            intoLava();
            server("give @p minecraft:iron_sword");
            fill(8, 1, -2, 8, 1, 2, "iron_ore");
            server("give @p minecraft:iron_pickaxe");
            server("difficulty easy");
            server("summon minecraft:zombie 6.5 101 0.5 {NoAI:1b,IsBaby:0b,Health:1000f,attributes:[{id:\"minecraft:max_health\",base:1000}]}");
            command("guard on");
            begin("mine iron_ore 5", 3);
            server("tp @p 4.5 100.2 0.5");
            context.waitTicks(3);
            int ticks = outOfLava(200);
            check("gets out of the lava with a monster near, after " + ticks + " ticks", ticks >= 0);
            command("guard off");
            command("goto stop");
            server("kill @e[type=minecraft:zombie]");
            server("effect clear @p");
            quiet("after the lava with a monster near");
        });
        scenario("hard: pushed into lava at the crafting table", () -> {
            intoLava();
            fill(6, 1, 1, 6, 1, 1, "crafting_table");
            for (int i = 0; i < 6; i++) {
                server("give @p minecraft:stick 64");
            }
            server("tp @p 7.5 101 0.5");
            command("craft ladder 160");
            check("the table was opened", waitForMenu(net.minecraft.world.inventory.CraftingMenu.class, 600));
            server("tp @p 4.5 100.2 0.5");
            context.waitTicks(3);
            int ticks = outOfLava(200);
            check("gets out of the lava from the table, after " + ticks + " ticks", ticks >= 0);
            command("goto stop");
            server("effect clear @p");
            quiet("after the lava at the table");
        });
        scenario("hard: fallen into powder snow", () -> {
            fill(3, 0, -1, 5, 0, 1, "powder_snow");
            begin("goto pos -12 101 0", 3);
            server("tp @p 4.5 100.2 0.5");
            context.waitTicks(3);
            waitUntilIdle("the trip out of the snow", 1200);
            at("the trip out of the snow", -12, Y + 1, 0);
            check("the snow did no harm, " + context.computeOnClient(c -> c.player.getHealth()), context.computeOnClient(c -> c.player.getHealth()) >= 18);
            quiet("after the snow");
        });
        scenario("hard: standing in fire", () -> {
            fill(2, 0, -2, 6, 0, 2, "netherrack");
            fill(2, 1, -2, 6, 1, 2, "fire");
            server("give @p minecraft:iron_sword");
            server("difficulty easy");
            server("summon minecraft:zombie 7.5 101 0.5 {NoAI:1b,IsBaby:0b,Health:1000f,attributes:[{id:\"minecraft:max_health\",base:1000}]}");
            command("guard on");
            server("effect give @p minecraft:regeneration 30 4 true");
            begin("goto pos 12 101 12", 2);
            server("tp @p 4.5 101 0.5");
            int ticks = 0;
            while (ticks < 200 && context.computeOnClient(c -> !c.level.getBlockState(c.player.blockPosition()).isAir())) {
                context.waitTick();
                ticks++;
            }
            check("walks out of the fire, after " + ticks + " ticks", ticks < 100);
            command("guard off");
            command("goto stop");
            server("kill @e[type=minecraft:zombie]");
            server("effect clear @p");
            fill(2, 1, -2, 6, 1, 2, "air");
            world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).clearFire());
            quiet("after the fire");
        });
    }

    /** Leaves the world in the middle of a task, with another one paused, and comes back to it. */
    private void rejoin() {
        Drawing.enabled = true;
        TestSingleplayerContext first = context.worldBuilder().adjustSettings(s -> s.setAllowCommands(true)).create();
        world = first;
        first.getConnection().waitForChunksRender();
        hurry();
        server("gamerule minecraft:spawn_mobs false");
        arena();
        fill(4, 1, -2, 8, 2, 2, "iron_ore");
        server("give @p minecraft:iron_pickaxe");
        command("wp add camp 0 101 0");
        begin("goto pos -12 101 -12", 10);
        pause("a trip before leaving");
        begin("mine iron_ore 40", 60);
        check("at work before leaving", context.computeOnClient(c -> PathwalkerClient.walker.active()));
        int ore = carried("raw_iron");
        var save = first.getWorldSave();
        Drawing.enabled = true;
        first.close();
        context.waitTicks(20);
        check("nothing goes on at the title screen", context.computeOnClient(c -> !PathwalkerClient.walker.active()
                && PathwalkerClient.walker.pausedTitle() == null && !c.options.keyAttack.isDown() && !c.options.keyUp.isDown()));
        try (TestSingleplayerContext again = save.open()) {
            world = again;
            again.getConnection().waitForChunksRender();
            hurry();
            context.waitTicks(20);
            quiet("after coming back to the world");
            check("the ore is still carried, " + carried("raw_iron") + " of " + ore, carried("raw_iron") >= ore);
            check("the waypoint is still there", context.computeOnClient(c -> PathwalkerClient.waypoints.here(c).containsKey("camp")));
            go("mining after coming back", "mine iron_ore 40", 3000);
            check("all the ore after coming back, " + carried("raw_iron"), carried("raw_iron") == 40);
            go("a trip after coming back", "goto camp", 600);
            at("a trip after coming back", 0, Y + 1, 0);
            command("wp remove camp");
        }
    }

    private void stress4() {
        scenario("hard: shot from afar while fishing", () -> {
            night();
            fill(6, -3, -13, 13, 0, 13, "water");
            server("give @p minecraft:fishing_rod");
            server("give @p minecraft:iron_sword");
            server("item replace entity @p armor.chest with minecraft:iron_chestplate");
            server("tp @p 4.5 101 0.5 -90 0");
            context.waitTicks(10);
            command("fish 3");
            for (int i = 0; i < 600 && !context.computeOnClient(c -> c.player.fishing != null); i++) {
                context.waitTick();
            }
            check("the line is out", context.computeOnClient(c -> c.player.fishing != null));
            // It comes while the player stands and waits for a bite, and it keeps its distance and shoots from
            // there, farther away than monsters are looked for.
            server("summon minecraft:skeleton -9 101 0 {equipment:{mainhand:{id:\"minecraft:bow\"}},attributes:[{id:\"minecraft:movement_speed\",base:0}]}");
            lowestHealth = 20;
            for (int i = 0; i < 9000 && context.computeOnClient(c -> PathwalkerClient.walker.active()); i++) {
                context.waitTick();
                lowestHealth = Math.min(lowestHealth, context.computeOnClient(c -> c.player.getHealth()));
            }
            check("fishing with a skeleton far away was survived, lowest health " + lowestHealth, lowestHealth > 6);
            check("the skeleton far away is dead", mobs("skeleton") == 0);
            quiet("after the skeleton far away");
        });
        scenario("hard: the inventory on screen runs behind", () -> {
            meadow();
            SchematicFiles.Design wall = new SchematicFiles.Design().box(0, 0, 0, 9, 1, 2, "oak_log");
            SchematicFiles.write("test/logs.schem", wall);
            supply(wall);
            command("wp add home 0 101 -5");
            command("goto set range 32");
            command("build schematic \"test/logs.schem\" home");
            for (int i = 0; i < 2000 && blocks("oak_log", -14, 1, -14, 14, 4, 14) < 10; i++) {
                context.waitTick();
            }
            // As when word from a server that lags overwrites a slot: on screen the logs are gone, in truth they are there.
            context.runOnClient(c -> {
                for (int slot = 0; slot < 36; slot++) {
                    if (c.player.getInventory().getItem(slot).getItem().toString().equals("minecraft:oak_log")) {
                        c.player.getInventory().setItem(slot, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                }
            });
            waitUntilIdle("build with the inventory behind", 4000);
            built("wall with the inventory behind", wall, "test/logs.schem", 0, 0, 1, -5);
            command("goto set range unlimited");
            command("wp remove home");
            quiet("after the inventory was behind");
        });
        scenario("hard: doors hinged on either side", () -> {
            meadow();
            SchematicFiles.Design doors = new SchematicFiles.Design().box(0, 0, 0, 8, 2, 0, "oak_planks");
            String[] kinds = {"facing=north,hinge=left", "facing=north,hinge=right", "facing=south,hinge=left", "facing=south,hinge=right"};
            for (int i = 0; i < 4; i++) {
                doors.at(1 + 2 * i, 0, 0, "oak_door[" + kinds[i] + ",half=lower]").at(1 + 2 * i, 1, 0, "oak_door[" + kinds[i] + ",half=upper]");
            }
            // A pair, and one at the end of a wall with nothing on its other side.
            doors.box(0, 0, 4, 5, 2, 4, "oak_planks").box(6, 0, 4, 6, 2, 4, "air");
            doors.at(2, 0, 4, "oak_door[facing=north,hinge=left,half=lower]").at(2, 1, 4, "oak_door[facing=north,hinge=left,half=upper]");
            doors.at(3, 0, 4, "oak_door[facing=north,hinge=right,half=lower]").at(3, 1, 4, "oak_door[facing=north,hinge=right,half=upper]");
            doors.at(6, 0, 4, "oak_door[facing=north,hinge=left,half=lower]").at(6, 1, 4, "oak_door[facing=north,hinge=left,half=upper]");
            doors.at(7, 0, 4, "oak_planks").at(7, 1, 4, "oak_planks");
            doors.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/doors.schem", doors);
            supply(doors);
            server("give @p minecraft:dirt 32");
            command("wp add home 0 101 -8");
            command("goto set range 32");
            go("build doors hinged on either side", "build schematic \"test/doors.schem\" home", 6000);
            built("doors", doors, "test/doors.schem", 0, 0, 1, -8);
            command("goto set range unlimited");
            command("wp remove home");
            quiet("after the doors");
        });
        scenario("hard: the last block goes into a hole", () -> {
            // As "schematic goes on out of chests", but always stopped at the point where the glowstone is walled in.
            meadow();
            SchematicFiles.Design wall = new SchematicFiles.Design().box(0, 0, 0, 9, 1, 2, "bricks").at(4, 1, 1, "glowstone");
            SchematicFiles.write("test/wall.schem", wall);
            fill(14, 0, -2, 50, 0, 2, "stone");
            server("setblock 48 101 0 minecraft:chest");
            supply(wall);
            command("wp add home 0 101 -5");
            command("wp protect home 50");
            command("build schematic \"test/wall.schem\" home");
            for (int i = 0; i < 2000 && blocks("bricks", -14, 1, -14, 14, 4, 14) < 29; i++) {
                context.waitTick();
            }
            command("build stop");
            long before = blocks("bricks", -14, 1, -14, 14, 4, 14);
            check("stopped half way at " + before, before > 5 && before < 55);
            server("clear @p");
            store(48, 1, 0, 0, "bricks", 64);
            store(48, 1, 0, 1, "glowstone", 1);
            for (int i = 0; i < 35; i++) {
                server("item replace entity @p " + (i < 9 ? "hotbar." + i : "inventory." + (i - 9)) + " with minecraft:diamond_hoe");
            }
            go("build with the last block in a hole", "build schematic \"test/wall.schem\" home", 5000);
            built("wall with a hole", wall, "test/wall.schem", 0, 0, 1, -5);
            check("own things stay", carried("diamond_hoe") == 35);
            command("wp protect home off");
            fill(14, 0, -2, 50, 1, 2, "air");
            quiet("after the block in a hole");
        });
        scenario("hard: no brick is broken for nothing", () -> {
            // A wall three deep and two high with one block missing in the middle of the top. Nothing to climb with and no pickaxe:
            // the only way up is to break a brick, and by hand that brick is gone.
            meadow();
            SchematicFiles.Design wall = new SchematicFiles.Design().box(0, 0, 0, 9, 1, 2, "bricks");
            SchematicFiles.write("test/thick.schem", wall);
            fill(-5, 1, -6, 4, 2, -4, "bricks");
            fill(-1, 2, -5, -1, 2, -5, "air");
            server("give @p minecraft:bricks 1");
            command("wp add home 0 101 -5");
            command("goto set range 32");
            go("build without a way up", "build schematic \"test/thick.schem\" home", 6000);
            context.waitTicks(40);
            int standing = world.getServer().computeOnServer(sv -> {
                int count = 0;
                for (BlockPos p : BlockPos.betweenClosed(new BlockPos(-5, 101, -6), new BlockPos(4, 102, -4))) {
                    count += sv.overworld().getBlockState(p).is(Blocks.BRICKS) ? 1 : 0;
                }
                return count;
            });
            int kept = world.getServer().computeOnServer(sv -> sv.getPlayerList().getPlayers().get(0).getInventory().countItem(net.minecraft.world.item.Items.BRICKS));
            check("no brick is gone, " + standing + " stand and " + kept + " carried of 60", standing + kept == 60);
            command("goto set range unlimited");
            command("wp remove home");
            fill(-6, 1, -7, 5, 4, -3, "air");
            quiet("after the wall without a way up");
        });
        scenario("hard: planks are not dug out to climb", () -> {
            // As above, but of a block that can be picked up again. It used to be broken, put back, broken again and so on.
            fill(-14, -2, -14, 14, 0, 14, "stone");
            SchematicFiles.Design wall = new SchematicFiles.Design().box(0, 0, 0, 9, 1, 2, "oak_planks");
            SchematicFiles.write("test/planks.schem", wall);
            fill(-5, 1, -6, 4, 2, -4, "oak_planks");
            fill(-1, 2, -5, -1, 2, -5, "air");
            server("give @p minecraft:oak_planks 1");
            command("wp add home 0 101 -5");
            command("goto set range 32");
            keeps("planks with a hole", "build schematic \"test/planks.schem\" home", wall, 4000, 4);
            command("goto set range unlimited");
            command("wp remove home");
        });
        scenario("hard: rooms on top of each other", () -> {
            meadow();
            SchematicFiles.Design rooms = new SchematicFiles.Design().box(0, 0, 0, 6, 8, 6, "oak_planks").box(1, 1, 1, 5, 3, 5, "air").box(1, 5, 1, 5, 7, 5, "air")
                    .at(3, 5, 3, "crafting_table").at(3, 7, 3, "lantern[hanging=true]");
            rooms.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/rooms.schem", rooms);
            supply(rooms);
            server("give @p minecraft:dirt 64");
            command("wp add home 0 101 -5");
            keeps("rooms", "build schematic \"test/rooms.schem\" home", rooms, 15000, 4);
            command("wp remove home");
        });
        scenario("hard: a garden and high walls", () -> {
            // The garden takes all the dirt at first. It used to give up on dirt to climb on for good because of that, dug its way
            // up through the walls instead and put them back again and again.
            meadow();
            SchematicFiles.Design house = new SchematicFiles.Design().box(0, 0, 0, 6, 0, 6, "grass_block").box(0, 1, 0, 6, 8, 6, "oak_planks").box(1, 1, 1, 5, 8, 5, "air")
                    .box(1, 5, 1, 5, 5, 5, "oak_planks").at(3, 1, 0, "air").at(3, 2, 0, "air");
            house.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/garden.schem", house);
            server("give @p minecraft:oak_planks " + house.blocks.values().stream().filter(b -> b.is(Blocks.OAK_PLANKS)).count());
            server("give @p minecraft:iron_shovel");
            fill(16, -2, -8, 30, 0, 8, "dirt");
            command("wp add home 0 101 0");
            command("goto set range 40");
            keeps("a garden and high walls", "build schematic \"test/garden.schem\" home", house, 15000, 8);
            built("garden and walls", house, "test/garden.schem", 0, 0, 1, 0);
            command("goto set range unlimited");
            command("wp remove home");
        });
        scenario("hard: a house with doors and two floors", () -> {
            // Rooms with a door counted as sealed. Before every layer it took the dirt out of them, and put up as much again to get there.
            // In the end it climbed over the roof from one heap to the next and left a new one behind every time.
            meadow();
            SchematicFiles.Design house = new SchematicFiles.Design().box(0, 0, 0, 16, 10, 12, "oak_planks").box(1, 1, 1, 7, 4, 11, "air").box(9, 1, 1, 15, 4, 11, "air")
                    .box(1, 6, 1, 7, 9, 11, "air").box(9, 6, 1, 15, 9, 11, "air").box(8, 1, 6, 8, 2, 6, "air").box(8, 6, 6, 8, 7, 6, "air")
                    .box(1, 1, 1, 1, 5, 1, "ladder[facing=south]").at(4, 1, 12, "oak_door[facing=north,half=lower]").at(4, 2, 12, "oak_door[facing=north,half=upper]")
                    .at(8, 1, 6, "oak_door[facing=east,half=lower]").at(8, 2, 6, "oak_door[facing=east,half=upper]").box(0, 11, 0, 16, 11, 0, "oak_planks").box(0, 11, 12, 16, 11, 12, "oak_planks");
            house.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/floors.schem", house);
            supply(house);
            server("give @p minecraft:dirt 128");
            server("give @p minecraft:iron_axe");
            server("give @p minecraft:iron_shovel");
            command("wp add home 0 101 0");
            command("goto set range 40");
            repeats("a house with doors and two floors", "build schematic \"test/floors.schem\" home", 30000, 8);
            built("floors", house, "test/floors.schem", 0, 0, 1, 0);
            long left = blocks("dirt", -14, 1, -14, 14, 16, 14);
            check("no dirt stays behind, " + left + " left", left == 0);
            command("goto set range unlimited");
            command("wp remove home");
        });
        scenario("hard: a high hall with a door", () -> {
            // The pillars and beams inside can only be reached from dirt, which has to stay until the layers above are done.
            meadow();
            SchematicFiles.Design hall = new SchematicFiles.Design().box(0, 0, 0, 18, 10, 18, "oak_planks").box(1, 1, 1, 17, 9, 17, "air")
                    .at(9, 1, 18, "oak_door[facing=north,half=lower]").at(9, 2, 18, "oak_door[facing=north,half=upper]");
            for (int x = 5; x <= 13; x += 4) {
                for (int z = 5; z <= 13; z += 4) {
                    hall.box(x, 1, z, x, 9, z, "oak_planks");
                }
            }
            hall.box(5, 5, 5, 13, 5, 5, "oak_planks").box(5, 7, 9, 13, 7, 9, "oak_planks").box(5, 9, 13, 13, 9, 13, "oak_planks");
            hall.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/hall.schem", hall);
            supply(hall);
            server("give @p minecraft:dirt 256");
            server("give @p minecraft:iron_axe");
            server("give @p minecraft:iron_shovel");
            command("wp add home 0 101 0");
            command("goto set range 40");
            Blueprint blueprint = new Blueprint(read("test/hall.schem"), new BlockPos(0, Y + 1, 0));
            check("a hall with a door is not sealed", !blueprint.encloses(new BlockPos(2, Y + 4, 2)));
            // About half of these ticks go by while it plans.
            repeats("a high hall with a door", "build schematic \"test/hall.schem\" home", 60000, 6);
            built("hall", hall, "test/hall.schem", 0, 0, 1, 0);
            long left = blocks("dirt", -14, 1, -14, 14, 16, 14);
            check("no dirt stays behind in the hall, " + left + " left", left == 0);
            command("goto set range unlimited");
            command("wp remove home");
        });
        scenario("hard: down a ladder through a floor", () -> {
            fill(-6, 0, -6, 6, 0, 6, "bedrock");
            fill(-6, 6, -6, 6, 6, 6, "bedrock");
            fill(0, 1, -1, 0, 6, -1, "bedrock");
            fill(0, 1, 0, 0, 6, 0, "ladder[facing=south]");
            command("goto set engine classic");
            for (int x = -1; x <= 1; x++) {
                // From the side it stopped 0.03 blocks short of falling, and once on the ladder it pushed against the ceiling and went up again.
                server("tp @p " + (2.5 * x + 0.5) + " 107 " + (x == 0 ? 3.5 : 0.5));
                context.waitTicks(10);
                go("down a ladder", "goto pos 4 101 " + x, 400);
                at("down a ladder", 4, Y + 1, x);
            }
            command("goto set engine baritone");
        });
        scenario("hard: no block goes where the player would stand", () -> {
            // The player is far away, which is when the game itself doesn't notice.
            fill(-14, 0, -14, 14, 0, 14, "stone");
            server("give @p minecraft:stone 1");
            server("tp @p -12.5 101 0.5");
            context.waitTicks(10);
            boolean[] found = context.computeOnClient(c -> {
                boolean[] results = new boolean[2];
                for (int i = 0; i < 2; i++) {
                    net.minecraft.world.phys.Vec3 feet = new net.minecraft.world.phys.Vec3(12.5 - i, 101, 0.5);
                    results[i] = Placement.find(c.player, feet.add(0, c.player.getEyeHeight(net.minecraft.world.entity.Pose.STANDING), 0), 0.35,
                            c.player.getDimensions(net.minecraft.world.entity.Pose.STANDING).makeBoundingBox(feet),
                            new Placement.Wish(new BlockPos(12, 101, 0), Blocks.STONE.defaultBlockState(), new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE), false), false) != null;
                }
                return results;
            });
            check("not from the place itself", !found[0]);
            check("but from beside it", found[1]);
        });
        scenario("hard: the server turns blocks down", () -> {
            meadow();
            server("give @p minecraft:cobblestone 10");
            context.waitTicks(5);
            Refusing.left = 1;
            context.runOnClient(c -> {
                for (int slot = 0; slot < 9; slot++) {
                    if (c.player.getInventory().getItem(slot).getItem().toString().equals("minecraft:cobblestone")) {
                        c.player.getInventory().setSelectedSlot(slot);
                    }
                }
                c.gameMode.useItemOn(c.player, net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.phys.BlockHitResult(
                        new net.minecraft.world.phys.Vec3(1.5, 101, 0.5), net.minecraft.core.Direction.UP, new BlockPos(1, 100, 0), false));
            });
            context.waitTicks(60);
            int there = world.getServer().computeOnServer(sv -> sv.getPlayerList().getPlayers().get(0).getInventory().countItem(net.minecraft.world.item.Items.COBBLESTONE));
            check("a block the server passed over is not counted as used, " + carried("cobblestone") + " of " + there, carried("cobblestone") == there);
            Refusing.left = 0;
            server("clear @p");
            SchematicFiles.Design wall = new SchematicFiles.Design().box(0, 0, 0, 9, 1, 2, "bricks").at(4, 1, 1, "glowstone");
            SchematicFiles.write("test/wall.schem", wall);
            supply(wall);
            // Something to stand on. Without it the top of the middle row is out of reach from the ground: "hard: no brick is broken for nothing".
            server("give @p minecraft:dirt 8");
            command("wp add home 0 101 -5");
            command("goto set range 32");
            Refusing.left = 5;
            go("build with blocks turned down", "build schematic \"test/wall.schem\" home", 4000);
            check("all five were turned down", Refusing.left == 0);
            Refusing.left = 0;
            built("wall with blocks turned down", wall, "test/wall.schem", 0, 0, 1, -5);
            int kept = world.getServer().computeOnServer(sv -> sv.getPlayerList().getPlayers().get(0).getInventory().countItem(net.minecraft.world.item.Items.BRICKS));
            String around = world.getServer().computeOnServer(sv -> {
                StringBuilder found = new StringBuilder();
                for (net.minecraft.world.entity.Entity e : sv.overworld().getAllEntities()) {
                    if (e instanceof net.minecraft.world.entity.item.ItemEntity item) {
                        found.append(item.getItem()).append(" at ").append(item.blockPosition().toShortString()).append("; ");
                    }
                }
                for (int x = -12; x <= 12; x++) {
                    for (int y = 100; y <= 106; y++) {
                        for (int z = -12; z <= 12; z++) {
                            BlockPos p = new BlockPos(x, y, z);
                            if (sv.overworld().getBlockState(p).is(net.minecraft.world.level.block.Blocks.BRICKS) && (z < -6 || z > -4 || y > 102 || y < 101 || x < -5 || x > 4)) {
                                found.append("bricks stand at ").append(p.toShortString()).append("; ");
                            }
                        }
                    }
                }
                return found.toString();
            });
            check("no bricks are left over, " + carried("bricks") + ", the server says " + kept + ", around: " + around, carried("bricks") == 0 && kept == 0);
            command("goto set range unlimited");
            command("wp remove home");
            quiet("after blocks were turned down");
        });
    }

    // Moving a storage

    private static final int[][] CELLAR = {{-13, 1, -4}, {-13, 1, -3}, {-13, 1, -1}, {-13, 1, 0}, {-13, 1, 2}, {-13, 1, 3}};

    /** Three large chests around a waypoint called cellar, on the other side of the arena from the depot. */
    private void cellar() {
        for (int i = 0; i < CELLAR.length; i++) {
            server("setblock -13 101 " + CELLAR[i][2] + " minecraft:chest[facing=east,type=" + (i % 2 == 0 ? "left" : "right") + "]");
        }
        command("wp add cellar -9 101 0");
        command("wp protect cellar 5");
        context.waitTicks(5);
    }

    private Map<String, Integer> storedIn(int[][] chests) {
        Map<String, Integer> all = new TreeMap<>();
        for (int[] chest : chests) {
            stored(chest[0], chest[1], chest[2]).forEach((kind, count) -> all.merge(kind, count, Integer::sum));
        }
        return all;
    }

    /** What the player has, slot by slot in no order. */
    private List<String> belongings() {
        return world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().get(0).getInventory().getNonEquipmentItems().stream()
                .filter(stack -> !stack.isEmpty()).map(stack -> stack + " " + stack.getComponentsPatch()).sorted().toList());
    }

    private static Map<String, Integer> sum(Map<String, Integer> a, Map<String, Integer> b) {
        Map<String, Integer> all = new TreeMap<>(a);
        b.forEach((kind, count) -> all.merge(kind, count, Integer::sum));
        return all;
    }

    /** Runs a command and returns everything that was said in the chat. */
    private String said(Runnable what) {
        StringBuilder said = new StringBuilder();
        context.runOnClient(c -> Walker.heard = line -> said.append(line).append('\n'));
        what.run();
        context.runOnClient(c -> Walker.heard = null);
        PathwalkerClient.LOGGER.info("SAID {}", said.toString().replace('\n', '|'));
        return said.toString();
    }

    private void noCellar() {
        command("wp remove cellar");
        command("wp remove depot");
    }

    /** Between two places in ordinary generated terrain that can't be seen from each other. */
    private void transferTerrain() {
        server("gamemode survival @p");
        server("difficulty peaceful");
        server("time set noon");
        context.waitTicks(100);
        BlockPos start = context.computeOnClient(c -> c.player.blockPosition());
        int[][] places = {{start.getX() + 12, 0}, {start.getX() + 230, 1}};
        List<int[][]> chests = new ArrayList<>();
        for (int[] place : places) {
            int x = place[0], z = start.getZ();
            server("forceload add " + (x - 8) + " " + (z - 8) + " " + (x + 8) + " " + (z + 8));
            context.waitTicks(40);
            int y = world.getServer().computeOnServer(s -> s.overworld().getChunk(x >> 4, z >> 4)
                    .getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15));
            server("fill " + (x - 4) + " " + y + " " + (z - 4) + " " + (x + 4) + " " + y + " " + (z + 4) + " minecraft:stone");
            server("fill " + (x - 4) + " " + (y + 1) + " " + (z - 4) + " " + (x + 4) + " " + (y + 5) + " " + (z + 4) + " minecraft:air");
            int[][] four = {{x - 3, y + 1 - Y, z - 3}, {x, y + 1 - Y, z - 3}, {x - 3, y + 1 - Y, z + 3}, {x, y + 1 - Y, z + 3}};
            for (int[] at : four) {
                server("setblock " + at[0] + " " + (Y + at[1]) + " " + at[2] + " minecraft:chest");
            }
            chests.add(four);
            String name = place[1] == 0 ? "near" : "distant";
            command("wp add " + name + " " + x + " " + (y + 1) + " " + z);
            command("wp protect " + name + " 6");
        }
        String[] kinds = {"cobblestone", "oak_log", "diamond", "iron_ingot", "bread", "dirt", "iron_pickaxe", "wheat"};
        for (int i = 0; i < 90; i++) {
            int[] at = chests.get(0)[i / 27];
            store(at[0], at[1], at[2], i % 27, kinds[i % kinds.length], i % kinds.length == 6 ? 1 : 64);
        }
        server("item replace entity @p hotbar.1 with minecraft:blue_shulker_box");
        server("item replace entity @p hotbar.2 with minecraft:dirt 40");
        context.waitTicks(10);
        Map<String, Integer> all = storedIn(chests.get(0));
        run("transfer terrain", "transferstorage near distant", 12000);
        caughtUp(() -> storedIn(chests.get(1)).equals(all));
        check("everything is there: " + storedIn(chests.get(1)) + " of " + all + ", left " + storedIn(chests.get(0)), storedIn(chests.get(1)).equals(all));
        check("the player carries nothing of it: " + belongings(), boxes() == 1 && carried("diamond") == 0 && carried("iron_pickaxe") == 0 && carried("bread") == 0);
        PathwalkerClient.LOGGER.info("TRANSFER in terrain, 218 blocks: {} ticks", lastTicks);
        command("wp remove near");
        command("wp remove distant");
    }

    private void transferring() {
        scenario("transfers a storage", () -> {
            depot("transfer");
            cellar();
            Map<String, Integer> all = mess(110);
            store(-13, 1, 0, 5, "bread", 3);
            server("item replace entity @p hotbar.0 with minecraft:iron_pickaxe[damage=20]");
            server("item replace entity @p hotbar.4 with minecraft:bread 5");
            server("item replace entity @p inventory.2 with minecraft:cobblestone 30");
            server("item replace entity @p inventory.7 with minecraft:iron_sword");
            context.waitTicks(5);
            List<String> before = belongings();
            String said = said(() -> go("transfers a storage", "transferstorage depot cellar", 6000));
            caughtUp(() -> storedInDepot().isEmpty());
            Map<String, Integer> there = storedIn(CELLAR);
            check("everything has moved: " + there + " of " + all + ", left " + storedInDepot(), storedInDepot().isEmpty() && there.equals(sum(all, Map.of("bread", 3))));
            check("the player has the same as before " + belongings(), belongings().equals(before));
            check("says how much: " + said, said.contains("Moved " + total(all) + " items from depot to cellar."));
            inStep("transfers a storage");
            said = said(() -> check("nothing more to do, without opening any", opened("transfers nothing", "transferstorage depot cellar", 600) == 0));
            check("says that there is nothing: " + said, said.contains("nothing to move"));
            go("transfers it back", "transferstorage cellar depot", 6000);
            caughtUp(() -> storedIn(CELLAR).isEmpty());
            check("everything is back", storedIn(CELLAR).isEmpty() && storedInDepot().equals(there));
            check("the player still has the same", belongings().equals(before));
            noCellar();
        });

        scenario("transfers until the chests are full", () -> {
            depot("transfer-full");
            command("wp add cellar -9 101 0");
            command("wp protect cellar 5");
            server("setblock -13 101 0 minecraft:chest[facing=east]");
            int[][] small = {{-13, 1, 0}};
            for (int i = 0; i < 20; i++) {
                store(-13, 1, 0, i, "stone", 64);
            }
            for (int i = 0; i < 12; i++) {
                store(6, 1, 5, i, "dirt", 64);
                store(6, 1, -5, i, "oak_log", 64);
            }
            context.waitTicks(5);
            String said = said(() -> run("transfers until full", "transferstorage depot cellar", 3000));
            context.waitTicks(10);
            Map<String, Integer> left = storedInDepot(), there = storedIn(small);
            check("7 stacks fit: " + there, total(there) == 27 * 64 && there.get("stone") == 1280);
            check("the rest is back where it was: " + left + ", " + belongings(), sum(left, there).equals(Map.of("stone", 1280, "dirt", 768, "oak_log", 768)) && filled() == 0);
            check("says so: " + said, said.contains("are full. Moved 448 items, and 1088 are still at depot."));
            // Now that it is known how much room there is, only that much is taken along.
            server("item replace block -13 101 0 container.3 with minecraft:air");
            server("item replace block -13 101 0 container.4 with minecraft:air");
            command("wp chests cellar forget");
            opened("look into the cellar", "sortchests cellar", 600);
            int[] most = new int[1];
            watch = () -> most[0] = Math.max(most[0], (int) filled());
            run("transfers what fits", "transferstorage depot cellar", 2000);
            watch = null;
            context.waitTicks(10);
            check("two stacks taken, two put there, " + most[0], most[0] == 2 && total(storedIn(small)) == 27 * 64 && total(storedInDepot()) == 1088 - 128 && filled() == 0);
            inStep("transfers until full");
            noCellar();
        });

        scenario("transfers with little room and a shut chest", () -> {
            depot("transfer-tight");
            cellar();
            barrels();
            store(6, 1, -5, 3, "diamond", 40);
            store(6, 1, 5, 3, "emerald", 40);
            store(6, 1, 5, 9, "emerald", 40);
            store(9, 1, 0, 9, "saddle", 1);
            store(9, 1, -1, 2, "potion", 1);
            // Nothing can be got out of this one.
            server("setblock 6 102 5 minecraft:stone");
            clutter(26);
            for (int i = 0; i < 9; i++) {
                server("item replace entity @p hotbar." + i + " with minecraft:stone 5");
            }
            context.waitTicks(5);
            List<String> before = belongings();
            String said = said(() -> run("transfers with one slot", "transferstorage depot cellar", 3000));
            caughtUp(() -> total(storedIn(CELLAR)) == 42);
            check("what could be got at has moved: " + storedIn(CELLAR), storedIn(CELLAR).equals(Map.of("diamond", 40, "saddle", 1, "potion", 1)));
            check("the player has the same as before", belongings().equals(before));
            check("says that one chest was shut: " + said, said.contains("get to or open 1 of the chests around depot"));
            server("setblock 6 102 5 minecraft:air");
            server("item replace entity @p inventory.0 with minecraft:stick");
            context.waitTicks(5);
            said = said(() -> run("transfers without a slot", "transferstorage depot cellar", 600));
            check("needs a slot: " + said, said.contains("at least one empty slot") && stored(6, 1, 5).getOrDefault("emerald", 0) == 80);
            noCellar();
        });

        scenario("transfers that can't be", () -> {
            depot("transfer-wrong");
            String said = said(() -> {
                command("transferstorage depot depot");
                command("transferstorage depot nowhere");
                command("transferstorage");
                command("transferstorage stop");
            });
            command("wp add cellar -9 101 0");
            command("transferstorage depot cellar");
            context.waitTicks(2);
            check("none of them starts", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            command("wp protect cellar 3");
            store(6, 1, 5, 3, "emerald", 40);
            said = said(() -> run("transfers to nowhere", "transferstorage depot cellar", 600));
            check("there are no chests: " + said, said.contains("no chests") && said.contains("around cellar") && stored(6, 1, 5).getOrDefault("emerald", 0) == 40);
            said = said(() -> run("transfers from nowhere", "transferstorage cellar depot", 600));
            check("there are no chests: " + said, said.contains("no chests") && said.contains("around cellar"));
            command("wp protect cellar 40");
            said = said(() -> run("transfers within one place", "transferstorage depot cellar", 600));
            check("they are the same: " + said, said.contains("as well") && stored(6, 1, 5).getOrDefault("emerald", 0) == 40);
            check("offers waypoints", suggestions("transferstorage ").containsAll(List.of("depot", "cellar", "stop")) && suggestions("transferstorage depot ").contains("cellar"));
            quiet("after transfers that can't be");
            noCellar();
        });

        scenario("transfers with pauses", () -> {
            depot("transfer-pauses");
            cellar();
            Map<String, Integer> all = mess(80);
            server("item replace entity @p hotbar.0 with minecraft:iron_pickaxe");
            context.waitTicks(5);
            List<String> before = belongings();
            pauses = 60;
            try {
                go("transfers with pauses", "transferstorage depot cellar", 4000);
            } finally {
                pauses = PAUSES;
            }
            caughtUp(() -> storedInDepot().isEmpty());
            check("nothing is lost: " + storedIn(CELLAR) + ", left " + storedInDepot(), storedIn(CELLAR).equals(all));
            check("the player has the same as before", belongings().equals(before));
            for (int ticks : new int[] {25, 60, 100, 150}) {
                begin("transferstorage cellar depot", ticks);
                command("transferstorage stop");
                context.waitTicks(15);
                Map<String, Integer> hands = world.getServer().computeOnServer(server -> {
                    Map<String, Integer> found = new TreeMap<>();
                    server.getPlayerList().getPlayers().get(0).getInventory().getNonEquipmentItems().stream().filter(stack -> !stack.isEmpty())
                            .forEach(stack -> found.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath(), stack.getCount(), Integer::sum));
                    return found;
                });
                hands.remove("iron_pickaxe");
                check("nothing is lost when stopped after " + ticks + ", in hand " + hands, sum(sum(storedIn(CELLAR), storedInDepot()), hands).equals(all));
                quiet("after stopping a transfer");
                if (!hands.isEmpty()) {
                    run("puts the rest away", "putaway depot", 900);
                }
            }
            noCellar();
        });

        for (boolean used : new boolean[] {true, false}) {
            scenario("transfers from far away" + (used ? " in shulker boxes" : " without shulker boxes"), () -> {
                int distance = 110;
                meadow();
                farStorage(distance);
                cellar();
                int[][] far = {{distance, 1, -4}, {distance - 1, 1, -4}, {distance, 1, 4}, {distance + 1, 1, 4}};
                String[] kinds = {"cobblestone", "oak_log", "diamond", "iron_ingot", "bread", "dirt", "oak_planks", "wheat", "bone"};
                for (int i = 0; i < 100; i++) {
                    store(far[i / 27][0], 1, far[i / 27][2], i % 27, kinds[i % kinds.length], 64);
                }
                store(distance + 1, 1, 4, 19, "diamond_pickaxe", 1);
                store(distance + 1, 1, 4, 20, "diamond_sword", 1);
                server("item replace block " + (distance + 1) + " 101 4 container.22 with minecraft:" + boxOf("red_shulker_box", "treasure", "emerald 9", "gold_ingot 3"));
                server("item replace block " + (distance + 1) + " 101 4 container.24 with minecraft:shulker_box");
                server("item replace block " + (distance + 1) + " 101 4 container.25 with minecraft:shulker_box");
                context.waitTicks(5);
                Map<String, Integer> all = storedIn(far);
                server("item replace entity @p hotbar.0 with minecraft:stone_pickaxe");
                server("item replace entity @p hotbar.1 with minecraft:blue_shulker_box");
                server("item replace entity @p hotbar.2 with minecraft:dirt 20");
                hunger(12);
                command("goto set shulkers " + used);
                List<String> before = belongings();
                go("transfers from far away", "transferstorage depot cellar", 20000);
                PathwalkerClient.LOGGER.info("TRANSFER {} blocks, {}: {} ticks", distance, used ? "with boxes" : "without", lastTicks);
                command("goto set shulkers true");
                caughtUp(() -> storedIn(CELLAR).equals(all));
                check("everything has moved: " + storedIn(CELLAR) + " of " + all, storedIn(CELLAR).equals(all));
                // The player's own pickaxe breaks the boxes, not the better one that is being carried.
                check("the player has the same as before " + belongings(), belongings().stream().map(b -> b.replaceAll(" \\{.*damage.*", " {}")).toList().equals(before));
                check("the boxes are empty, except for the one with a name", world.getServer().computeOnServer(server -> {
                    int empty = 0, full = 0;
                    for (int[] at : CELLAR) {
                        var chest = (Container) server.overworld().getBlockEntity(new BlockPos(at[0], Y + 1, at[2]));
                        for (int i = 0; i < chest.getContainerSize(); i++) {
                            ItemStack stack = chest.getItem(i);
                            empty += Boxes.isBox(stack) && Boxes.isEmpty(stack) ? 1 : 0;
                            full += Boxes.isBox(stack) && Boxes.isNamed(stack) && Boxes.contents(stack).stream().mapToInt(ItemStack::getCount).sum() == 12 ? 1 : 0;
                        }
                    }
                    return empty == 2 && full == 1;
                }));
                boxesAreBack("transfers", 1);
                inStep("transfers from far away");
                noFarStorage(distance);
                command("wp remove cellar");
            });
        }

        scenario("transfers shulker boxes with pauses", () -> {
            meadow();
            farStorage(60);
            cellar();
            int[][] far = {{60, 1, -4}, {59, 1, -4}, {60, 1, 4}, {61, 1, 4}};
            for (int i = 0; i < 70; i++) {
                store(far[i / 27][0], 1, far[i / 27][2], i % 27, i % 2 == 0 ? "oak_log" : "stone", 64);
            }
            server("item replace entity @p hotbar.1 with minecraft:blue_shulker_box");
            server("tp @p " + 57 + " 101 0");
            context.waitTicks(20);
            pauses = 170;
            try {
                go("transfers shulker boxes with pauses", "transferstorage depot cellar", 6000);
            } finally {
                pauses = PAUSES;
            }
            caughtUp(() -> total(storedIn(CELLAR)) == 70 * 64);
            check("everything has moved: " + storedIn(CELLAR) + " " + belongings(), storedIn(CELLAR).equals(Map.of("oak_log", 2240, "stone", 2240)) && filled() == 1);
            boxesAreBack("transfers with pauses", 1);
            noFarStorage(60);
            command("wp remove cellar");
        });

        scenario("procedure that transfers a storage", () -> withChatGpt(openai -> {
            depot("transfer-procedure");
            cellar();
            store(6, 1, 5, 3, "emerald", 40);
            openai.answers.add(plan(step("transfer_storage", null, "\"waypoint\":\"depot\",\"storage\":\"cellar\"")));
            go("procedure that transfers", "procedure move it all to the cellar", 2000);
            caughtUp(() -> storedIn(CELLAR).equals(Map.of("emerald", 40)));
            check("they have moved", storedIn(CELLAR).equals(Map.of("emerald", 40)));
            noCellar();
        }));
    }

    // Shulker boxes

    /** A shulker box for a command, with these things in it, such as "stone 64". */
    private static String box(String... stacks) {
        return boxOf("shulker_box", null, stacks);
    }

    private static String boxOf(String kind, String name, String... stacks) {
        List<String> slots = new ArrayList<>();
        for (int i = 0; i < stacks.length; i++) {
            String[] stack = stacks[i].split(" ");
            slots.add("{slot:" + i + ",item:{id:\"minecraft:" + stack[0] + "\",count:" + stack[1] + "}}");
        }
        return kind + "[container=[" + String.join(",", slots) + "]" + (name == null ? "" : ",custom_name=\"" + name + "\"") + "]";
    }

    /** The same stack a number of times. */
    private static String[] times(int count, String stack) {
        return java.util.Collections.nCopies(count, stack).toArray(String[]::new);
    }

    private static String[] both(String[] a, String[] b) {
        return java.util.stream.Stream.of(a, b).flatMap(java.util.Arrays::stream).toArray(String[]::new);
    }

    /** What the server says is in the shulker boxes that the player carries. */
    private Map<String, Integer> packed() {
        return world.getServer().computeOnServer(server -> {
            Map<String, Integer> all = new TreeMap<>();
            for (ItemStack box : server.getPlayerList().getPlayers().get(0).getInventory().getNonEquipmentItems()) {
                Boxes.contents(box).stream().filter(stack -> !stack.isEmpty())
                        .forEach(stack -> all.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath(), stack.getCount(), Integer::sum));
            }
            return all;
        });
    }

    private long boxes() {
        return world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().get(0).getInventory().getNonEquipmentItems().stream()
                .filter(Boxes::isBox).count());
    }

    /** How many logs are left of an oak that stood here. */
    private static long blocks(Level level, int x) {
        return BlockPos.betweenClosedStream(x - 4, Y + 1, 4, x + 4, Y + 14, 12).filter(p -> level.getBlockState(p).is(Blocks.OAK_LOG)).count();
    }

    /** What the hotbar looks like, slot by slot. */
    private List<String> hotbar() {
        return context.computeOnClient(c -> c.player.getInventory().getNonEquipmentItems().subList(0, 9).stream().map(ItemStack::toString).toList());
    }

    /** Checks that no shulker box was left standing or lying around, and that the player has this many. */
    private void boxesAreBack(String name, int count) {
        context.waitTicks(5);
        check(name + ": no box is left standing", blocks("shulker_box", -14, -2, -14, 14, 30, 14) == 0 && blocks("shulker_box", 15, 1, -6, 130, 5, 6) == 0);
        check(name + ": " + boxes() + " of " + count + " boxes carried", boxes() == count);
    }

    /** A road to a storage area with two chests, a table and a furnace, with its middle this far away. */
    private void farStorage(int x) {
        for (int from = 15; from < x + 7; from += 32) {
            fill(from, 0, -3, Math.min(from + 31, x + 6), 0, 3, "stone");
        }
        fill(x - 5, 0, -6, x + 6, 0, 6, "stone");
        for (int z : new int[] {-4, 4}) {
            server("setblock " + x + " 101 " + z + " minecraft:chest[facing=" + (z > 0 ? "north" : "south") + ",type=left]");
            server("setblock " + (x + (z > 0 ? 1 : -1)) + " 101 " + z + " minecraft:chest[facing=" + (z > 0 ? "north" : "south") + ",type=right]");
        }
        server("setblock " + (x + 5) + " 101 1 minecraft:crafting_table");
        server("setblock " + (x + 5) + " 101 -1 minecraft:furnace[facing=west]");
        command("wp add depot " + x + " 101 0");
        command("wp protect depot 6");
        context.waitTicks(10);
    }

    private void noFarStorage(int x) {
        command("wp protect depot off");
        command("wp remove depot");
        for (int from = 15; from < x + 7; from += 32) {
            fill(from, 0, -6, Math.min(from + 31, x + 6), 5, 6, "air");
        }
        server("kill @e[type=minecraft:item]");
    }

    /** Puts a design's materials into the four halves of the chests of a far storage area, stack by stack. Returns how many stacks that is. */
    private int stockUp(SchematicFiles.Design design, int x) {
        Map<String, Integer> items = new TreeMap<>();
        for (BlockState state : design.blocks.values()) {
            Blueprint.materials(Blocks.AIR.defaultBlockState(), state).forEach((item, count) -> items.merge(BuiltInRegistries.ITEM.getKey(item).getPath(), count, Integer::sum));
        }
        int slot = 0;
        for (var item : items.entrySet()) {
            for (int left = item.getValue(); left > 0; left -= 64) {
                int[] half = {x, -4, x - 1, -4, x, 4, x + 1, 4};
                store(half[slot / 27 * 2], 1, half[slot / 27 * 2 + 1], slot % 27, item.getKey(), Math.min(left, 64));
                slot++;
            }
        }
        return slot;
    }

    /** Fills slots of the inventory with things that are of no use, so that there is less room. */
    private void clutter(int slots) {
        for (int i = 0; i < slots; i++) {
            server("item replace entity @p inventory." + (26 - i) + " with minecraft:wooden_hoe");
        }
    }

    private void shulkers() {
        scenario("shulker box as a chest", () -> {
            depot("box-as-chest");
            server("setblock 6 101 5 minecraft:shulker_box");
            Map<String, Integer> all = mess(110);
            go("sorts chests and a shulker box", "sortchests depot", 3000);
            sorted("sorts chests and a shulker box", all);
            inStep("sorts chests and a shulker box");
            server("item replace entity @p inventory.3 with minecraft:emerald 5");
            server("item replace entity @p inventory.4 with minecraft:" + boxOf("shulker_box", "mine", "stone 3"));
            context.waitTicks(3);
            go("puts away with a shulker box", "putaway depot", 900);
            caughtUp(() -> storedInDepot().getOrDefault("shulker_box", 0) == 1);
            check("the emeralds are there", storedInDepot().getOrDefault("emerald", 0) == 5);
            check("the box is in a chest, not in the other box", storedInDepot().getOrDefault("shulker_box", 0) == 1 && !stored(6, 1, 5).containsKey("shulker_box"));
            command("wp remove depot");
        });

        scenario("shulker box is all there is", () -> {
            depot("only-boxes");
            for (int[] chest : DEPOT) {
                server("setblock " + chest[0] + " " + (Y + chest[1]) + " " + chest[2] + " minecraft:air");
            }
            server("setblock 6 101 5 minecraft:shulker_box");
            server("setblock 6 101 -5 minecraft:red_shulker_box[facing=west]");
            // Its lid goes to the side, and there is a stone.
            server("setblock 0 101 -6 minecraft:blue_shulker_box[facing=east]");
            server("setblock 1 101 -6 minecraft:stone");
            server("item replace entity @p inventory.3 with minecraft:emerald 5");
            server("item replace entity @p inventory.4 with minecraft:shulker_box");
            context.waitTicks(3);
            run("puts away into shulker boxes", "putaway depot", 900);
            check("the emeralds are in one of them", stored(6, 1, 5).getOrDefault("emerald", 0) + stored(6, 1, -5).getOrDefault("emerald", 0) == 5);
            check("the box stays with the player", boxes() == 1);
            command("wp remove depot");
        });

        scenario("shulker boxes in chests are sorted", () -> {
            depot("boxes-in-chests");
            Map<String, Integer> all = new TreeMap<>();
            store(6, 1, 5, 20, "diamond", 7);
            store(6, 1, 5, 2, "stone", 60);
            store(6, 1, -5, 4, "stone", 64);
            server("item replace block 0 103 6 container.5 with minecraft:" + boxOf("red_shulker_box", null, "stone 64", "stone 64", "diamond 3"));
            server("item replace block 9 101 0 container.3 with minecraft:" + box("diamond 64"));
            server("item replace block 9 101 0 container.8 with minecraft:shulker_box");
            context.waitTicks(3);
            go("sorts shulker boxes", "sortchests depot", 2000);
            List<String> first = new ArrayList<>();
            for (int[] chest : DEPOT) {
                all.clear();
                all.putAll(stored(chest[0], chest[1], chest[2]));
                first.add(all.toString());
            }
            check("the red box is with the stone and the other one with the diamonds " + first, first.stream().anyMatch(c -> c.contains("red_shulker_box=1") && c.contains("stone=124")
                    && c.contains("diamond=7")) && first.stream().noneMatch(c -> c.contains("shulker_box=1") && !c.contains("stone=124")));
            command("wp remove depot");
        });

        scenario("puts away out of shulker boxes", () -> {
            depot("unpacks");
            store(6, 1, 5, 0, "stone", 10);
            store(6, 1, -5, 0, "diamond", 1);
            for (int i = 0; i < 9; i++) {
                server("item replace entity @p hotbar." + i + " with minecraft:" + (i == 0 ? "iron_pickaxe" : i == 3 ? box("apple 5") : "cobblestone " + (i + 1)));
            }
            server("item replace entity @p inventory.2 with minecraft:" + box(both(times(20, "stone 64"), new String[] {"diamond 9", "diamond_sword 1"})));
            server("item replace entity @p inventory.7 with minecraft:" + boxOf("lime_shulker_box", "keep", "stone 64", "stone 64"));
            server("item replace entity @p inventory.8 with minecraft:" + boxOf("white_shulker_box", null, both(times(4, "dirt 64"), times(23, "oak_log 1"))));
            server("item replace entity @p inventory.9 with minecraft:bread 4");
            context.waitTicks(5);
            List<String> before = hotbar();
            go("puts away out of shulker boxes", "putaway depot", 2500);
            caughtUp(() -> storedInDepot().getOrDefault("white_shulker_box", 0) == 1 && storedInDepot().getOrDefault("oak_log", 0) == 23);
            Map<String, Integer> all = storedInDepot();
            check("everything is in the chests " + all, all.getOrDefault("stone", 0) == 1290 && all.getOrDefault("diamond", 0) == 10 && all.getOrDefault("diamond_sword", 0) == 1
                    && all.getOrDefault("dirt", 0) == 256 && all.getOrDefault("oak_log", 0) == 23 && all.getOrDefault("bread", 0) == 4);
            check("and the boxes as well", all.getOrDefault("shulker_box", 0) == 1 && all.getOrDefault("white_shulker_box", 0) == 1 && all.getOrDefault("lime_shulker_box", 0) == 1);
            check("the hotbar is as it was " + hotbar(), hotbar().equals(before));
            boxesAreBack("puts away", 1);
            check("only the hotbar is left", filled() == 9);
            inStep("puts away out of shulker boxes");
            command("wp remove depot");
        });

        scenario("puts away a full shulker box as it is", () -> {
            depot("no-room-to-unpack");
            for (int[] chest : DEPOT) {
                for (int i = 0; i < 26; i++) {
                    store(chest[0], chest[1], chest[2], i, "stone", 64);
                }
            }
            server("item replace entity @p inventory.2 with minecraft:" + box(times(20, "dirt 64")));
            context.waitTicks(5);
            go("puts away a full shulker box as it is", "putaway depot", 900);
            context.waitTicks(10);
            check("it is in a chest with everything in it " + storedInDepot() + ", " + filled() + " slots filled", storedInDepot().getOrDefault("shulker_box", 0) == 1 && !storedInDepot().containsKey("dirt") && filled() == 0);
            command("goto set shulkers false");
            for (int[] chest : DEPOT) {
                server("data remove block " + chest[0] + " " + (Y + chest[1]) + " " + chest[2] + " Items");
            }
            server("item replace entity @p inventory.2 with minecraft:" + box(times(20, "dirt 64")));
            context.waitTicks(5);
            context.runOnClient(c -> PathwalkerClient.stock.clear());
            go("puts away a box with the setting off", "putaway depot", 900);
            context.waitTicks(10);
            check("nothing was taken out of it " + storedInDepot(), storedInDepot().getOrDefault("shulker_box", 0) == 1 && !storedInDepot().containsKey("dirt"));
            command("goto set shulkers true");
            command("wp remove depot");
        });

        scenario("crafts out of shulker boxes", () -> {
            server("give @p minecraft:" + box("oak_planks 64", "apple 3", "stick 5"));
            server("give @p minecraft:" + boxOf("blue_shulker_box", "tools", "iron_ingot 40"));
            context.waitTicks(5);
            go("crafts out of shulker boxes", "craft chest 4 iron_pickaxe", 2500);
            check("4 chests and a pickaxe, " + carried("chest") + ", " + carried("iron_pickaxe"), carried("chest") == 4 && carried("iron_pickaxe") == 1);
            check("the rest is still there " + packed(), packed().getOrDefault("apple", 0) == 3 && packed().getOrDefault("iron_ingot", 0) + carried("iron_ingot") == 37);
            boxesAreBack("crafts", 2);
            inStep("crafts out of shulker boxes");
            server("clear @p");
            command("goto set shulkers false");
            server("give @p minecraft:" + box("oak_planks 64"));
            context.waitTicks(5);
            command("craft chest");
            context.waitTicks(5);
            command("goto stop");
            check("not with the setting off", packed().getOrDefault("oak_planks", 0) == 64);
            command("goto set shulkers true");
        });

        scenario("crafts out of a shulker box in a chest", () -> {
            depot("box-in-chest");
            server("setblock 2 101 -3 minecraft:crafting_table");
            store(6, 1, 5, 0, "stick", 3);
            server("item replace block 6 101 -5 container.4 with minecraft:" + box("stick 64", "diamond 2"));
            context.waitTicks(3);
            go("crafts out of a shulker box in a chest", "craft ladder 9 depot", 2500);
            check("9 ladders", carried("ladder") == 9);
            check("the box is back in its chest " + stored(6, 1, -5) + packed(), stored(6, 1, -5).getOrDefault("shulker_box", 0) == 1 && boxes() == 0);
            boxesAreBack("crafts from a chest", 0);
            command("wp remove depot");
        });

        scenario("builds out of shulker boxes", () -> {
            meadow();
            SchematicFiles.Design house = SchematicFiles.cottage();
            SchematicFiles.write("test/cottage.schem", house);
            Map<String, Integer> items = new TreeMap<>();
            for (BlockState state : house.blocks.values()) {
                String text = state.toString();
                if (!text.contains("half=upper") && !text.contains("part=head")) {
                    Blueprint.materials(Blocks.AIR.defaultBlockState(), state).forEach((item, count) -> items.merge(BuiltInRegistries.ITEM.getKey(item).getPath(), count, Integer::sum));
                }
            }
            List<String> stacks = new ArrayList<>();
            items.forEach((item, count) -> {
                int most = new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(item))).getMaxStackSize();
                for (int left = count; left > 0; left -= most) {
                    stacks.add(item + " " + Math.min(left, most));
                }
            });
            check("it fits in two boxes, " + stacks.size(), stacks.size() <= 54);
            int half = Math.min(27, (stacks.size() + 1) / 2);
            server("give @p minecraft:" + box(stacks.subList(0, half).toArray(String[]::new)));
            server("give @p minecraft:" + boxOf("purple_shulker_box", null, stacks.subList(half, stacks.size()).toArray(String[]::new)));
            server("give @p minecraft:iron_axe");
            server("give @p minecraft:dirt 40");
            command("wp add home 0 101 -7");
            go("builds out of shulker boxes", "build schematic \"test/cottage.schem\" home", 12000);
            built("cottage out of boxes", house, "test/cottage.schem", 0, 0, 1, -7);
            boxesAreBack("builds", 2);
            command("wp remove home");
        });

        for (int distance : new int[] {48, 110}) {
            for (boolean used : new boolean[] {true, false}) {
                scenario("packs shulker boxes at " + distance + (used ? "" : " without"), () -> {
                    meadow();
                    farStorage(distance);
                    SchematicFiles.Design block = new SchematicFiles.Design().box(0, 0, 0, 13, 3, 14, "stone_bricks")
                            .box(0, 4, 0, 13, 7, 14, "oak_planks").box(0, 8, 0, 13, 10, 14, "bricks");
                    SchematicFiles.write("test/block.schem", block);
                    int stacks = stockUp(block, distance);
                    server("item replace block " + distance + " 101 4 container.26 with minecraft:shulker_box");
                    server("item replace block " + distance + " 101 4 container.25 with minecraft:shulker_box");
                    clutter(22);
                    server("give @p minecraft:iron_pickaxe");
                    server("give @p minecraft:dirt 40");
                    command("goto set shulkers " + used);
                    command("wp add home 0 101 -6");
                    // About half of these ticks go by while it plans, which takes half a minute, since a test runs many times faster than the game.
                    if (used) {
                        go("packs shulker boxes", "build schematic \"test/block.schem\" home storage depot", 50000);
                    } else {
                        // It jumps down from the unfinished building to go for more, further than is good for it.
                        run("goes without shulker boxes", "build schematic \"test/block.schem\" home storage depot", 50000);
                    }
                    PathwalkerClient.LOGGER.info("BOXES {} blocks away, {}: {} stacks, {} ticks", distance, used ? "with boxes" : "without", stacks, lastTicks);
                    command("goto set shulkers true");
                    built("block", block, "test/block.schem", 0, 0, 1, -6);
                    boxesAreBack("packs", used ? (int) boxes() : 0);
                    command("wp remove home");
                    noFarStorage(distance);
                });
            }
        }

        for (int distance : new int[] {16, 60}) {
            scenario("builds out of a shulker box in a chest at " + distance, () -> {
                meadow();
                farStorage(distance + 6);
                SchematicFiles.Design block = new SchematicFiles.Design().box(0, 0, 0, 7, 1, 7, "stone_bricks").box(0, 2, 0, 7, 3, 7, "oak_planks");
                SchematicFiles.write("test/slab.schem", block);
                int x = distance + 6;
                store(x, 1, -4, 3, "stone_bricks", 40);
                server("item replace block " + x + " 101 4 container.5 with minecraft:" + box("oak_planks 64", "oak_planks 64", "stone_bricks 64", "stone_bricks 24", "apple 3"));
                server("item replace block " + x + " 101 -4 container.6 with minecraft:" + boxOf("red_shulker_box", "other", "diamond 5"));
                server("give @p minecraft:iron_pickaxe");
                server("give @p minecraft:dirt 20");
                command("wp add home 0 101 -6");
                go("builds out of a box in a chest", "build schematic \"test/slab.schem\" home storage depot", 9000);
                built("slab", block, "test/slab.schem", 0, 0, 1, -6);
                Map<String, Integer> all = stored(x, 1, -4);
                stored(x, 1, 4).forEach((item, count) -> all.merge(item, count, Integer::sum));
                check("the other box stays in its chest " + all, all.getOrDefault("red_shulker_box", 0) == 1);
                check("the apples are still in the box " + packed(), all.getOrDefault("shulker_box", 0) == 1 || packed().getOrDefault("apple", 0) == 3);
                boxesAreBack("builds", (int) boxes());
                command("wp remove home");
                noFarStorage(x);
            });
        }

        scenario("gathers into a shulker box", () -> {
            meadow();
            fill(-14, -5, 6, 14, -1, 14, "stone");
            for (int x = -12; x <= 12; x += 6) {
                server("place feature minecraft:oak " + x + " " + (Y + 1) + " 9");
            }
            SchematicFiles.Design hut = new SchematicFiles.Design().box(0, 0, 0, 5, 2, 5, "cobblestone").box(1, 1, 1, 4, 2, 4, "air")
                    .box(0, 3, 0, 5, 3, 5, "oak_slab[type=bottom]").box(2, 1, 5, 2, 2, 5, "air").at(3, 1, 3, "crafting_table");
            hut.blocks.values().removeIf(BlockState::isAir);
            SchematicFiles.write("test/hut.schem", hut);
            for (int slot = 9; slot < 36; slot++) {
                server("item replace entity @p container." + slot + " with minecraft:" + (slot == 20 ? "shulker_box" : "diamond_hoe"));
            }
            server("item replace entity @p container.0 with minecraft:iron_pickaxe");
            server("item replace entity @p container.1 with minecraft:iron_axe");
            server("item replace entity @p container.2 with minecraft:ender_pearl 3");
            server("item replace entity @p container.3 with minecraft:ender_eye 3");
            context.waitTicks(5);
            command("wp add home 0 101 -6");
            go("gathers into a shulker box", "build schematic \"test/hut.schem\" home", 20000);
            built("hut", hut, "test/hut.schem", 0, 0, 1, -6);
            check("own things are kept", carried("diamond_hoe") == 26 && carried("ender_pearl") == 3 && carried("ender_eye") == 3);
            check("no chest was needed", blocks("chest", -14, 1, -14, 14, 5, 14) == 0);
            boxesAreBack("gathers", 1);
            command("wp remove home");
        });

        scenario("mines into shulker boxes", () -> {
            fill(-14, 1, 4, 14, 6, 14, "stone");
            clutter(27);
            for (int i = 0; i < 9; i++) {
                server("item replace entity @p hotbar." + i + " with minecraft:" + (i == 0 ? "diamond_pickaxe" : i == 1 ? "shulker_box" : i < 7 ? "wooden_hoe" : "air"));
            }
            context.waitTicks(5);
            go("mines into shulker boxes", "mine stone 300", 9000);
            int all = carried("cobblestone") + packed().getOrDefault("cobblestone", 0);
            check("300 cobblestone, " + all + ", in the box " + packed(), all >= 300 && packed().getOrDefault("cobblestone", 0) >= 100);
            boxesAreBack("mines", 1);
            inStep("mines into shulker boxes");
        });

        scenario("cuts trees into a shulker box", () -> {
            meadow();
            for (int x = -9; x <= 9; x += 9) {
                server("place feature minecraft:oak " + x + " " + (Y + 1) + " 8");
            }
            clutter(27);
            for (int i = 0; i < 9; i++) {
                server("item replace entity @p hotbar." + i + " with minecraft:" + (i == 0 ? "iron_axe" : i == 1 ? "shulker_box" : i == 2 ? "dirt 63" : "wooden_hoe"));
            }
            context.waitTicks(5);
            long before = blocks("oak_log", -14, 1, -14, 14, 14, 14);
            server("clear @p minecraft:wooden_hoe 1");
            server("give @p minecraft:oak_log 63");
            context.waitTicks(5);
            go("cuts trees into a shulker box", "mine oak_log 72", 6000);
            long left = blocks("oak_log", -14, 1, -14, 14, 14, 14);
            // The last one may still lie on top of the leaves.
            int lying = context.computeOnClient(c -> java.util.stream.StreamSupport.stream(c.level.entitiesForRendering().spliterator(), false)
                    .filter(e -> e instanceof ItemEntity item && item.getItem().is(net.minecraft.world.item.Items.OAK_LOG)).mapToInt(e -> ((ItemEntity) e).getItem().getCount()).sum());
            check("no log is lost, " + carried("oak_log") + ", " + packed() + " and " + lying + " lying around, " + (before - left) + " cut",
                    carried("oak_log") + packed().getOrDefault("oak_log", 0) + lying == 63 + before - left);
            check("no bits of a tree are left, " + left + " of " + before, left < before && world.getServer().computeOnServer(server -> {
                for (int x = -9; x <= 9; x += 9) {
                    boolean stump = server.overworld().getBlockState(new BlockPos(x, Y + 1, 8)).is(Blocks.OAK_LOG);
                    if (!stump && blocks(server.overworld(), x) > 0) {
                        return false;
                    }
                }
                return true;
            }));
            boxesAreBack("cuts trees", 1);
        });

        scenario("pauses with a shulker box on the ground", () -> {
            server("give @p minecraft:" + box(times(20, "oak_planks 64")));
            context.waitTicks(5);
            for (int ticks : new int[] {4, 8, 12, 16, 22, 30}) {
                begin("craft chest 100", ticks);
                pause("with a box, " + ticks + " ticks");
                context.waitTicks(3);
                boxesAreBack("paused", 1);
                context.waitTicks(20);
                run("goes on", "resume", 3000);
                long planks = packed().getOrDefault("oak_planks", 0) + carried("oak_planks") + 8 * carried("chest") + 4 * carried("crafting_table")
                        + 4 * blocks("crafting_table", -14, 1, -14, 14, 5, 14);
                check("no planks are lost, " + planks, planks == 1280);
                server("clear @p minecraft:chest");
                server("clear @p minecraft:oak_planks");
                server("clear @p minecraft:shulker_box");
                fill(-14, 1, -14, 14, 4, 14, "air");
                server("give @p minecraft:" + box(times(20, "oak_planks 64")));
                server("clear @p minecraft:crafting_table");
                context.waitTicks(5);
            }
        });

        scenario("inventory fills up with a shulker box on the ground", () -> {
            server("give @p minecraft:" + box(times(20, "oak_planks 64")));
            context.waitTicks(5);
            begin("craft chest 100", 8);
            for (int i = 0; i < 40 && boxes() > 0; i++) {
                context.waitTick();
            }
            check("the box is out", boxes() == 0);
            server("give @p minecraft:cobblestone 2304");
            for (int i = 0; i < 1000 && isBusy(); i++) {
                context.waitTick();
            }
            server("kill @e[type=minecraft:item]");
            boxesAreBack("fills up", 1);
            check("some of it is in the box now " + packed(), packed().getOrDefault("cobblestone", 0) + packed().getOrDefault("oak_planks", 0) > 0);
        });

        scenario("stops with a shulker box on the ground", () -> {
            server("give @p minecraft:" + box(times(20, "oak_planks 64")));
            context.waitTicks(5);
            begin("craft chest 40", 14);
            command("goto stop");
            context.waitTicks(10);
            check("it says where the box is " + context.computeOnClient(c -> PathwalkerClient.walker.outcome().message()),
                    blocks("shulker_box", -14, 1, -14, 14, 5, 14) + boxes() == 1);
        });

        scenario("looks for a safe place for a shulker box", () -> {
            // A ledge over a deep drop, with lava next to the only wide part, and more room further on.
            fill(-14, -10, -14, 14, 0, 14, "air");
            fill(0, 0, 0, 0, 0, 12, "stone");
            fill(-3, 0, 5, 3, 0, 11, "stone");
            fill(-2, 0, 0, -1, 0, 1, "stone");
            server("setblock -2 100 1 minecraft:lava");
            server("give @p minecraft:" + box("oak_planks 64"));
            context.waitTicks(10);
            go("looks for a safe place", "craft oak_slab 6", 2500);
            check("6 slabs", carried("oak_slab") == 6);
            boxesAreBack("safe place", 1);
            fill(-3, 0, 5, 3, 5, 11, "air");
        });
    }

    private void check(String name, boolean ok) {
        PathwalkerClient.LOGGER.info("SCENARIO {} {}", ok ? "PASS" : "FAIL", name);
        if (ok) {
            passed++;
        } else {
            failures.add(name);
        }
    }
}
