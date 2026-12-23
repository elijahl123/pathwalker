package pathwalker;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.Suggestion;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** Plays short scenarios in a real client and single player world. Run with: gradlew runClientGameTest */
@SuppressWarnings("UnstableApiUsage")
public class WalkerGameTest implements FabricClientGameTest {
    /** Floor height of the arena. The player stands at Y + 1. */
    private static final int Y = 100;
    private static final String ONLY = System.getProperty("pathwalker.scenario", "");

    private ClientGameTestContext context;
    private TestSingleplayerContext world;
    private final List<String> failures = new ArrayList<>();
    private int passed;
    private float lowestHealth;
    private int lowestAir;
    private int lastTicks;

    @Override
    public void runTest(ClientGameTestContext context) {
        this.context = context;
        try (TestSingleplayerContext singleplayer = context.worldBuilder()
                .adjustSettings(s -> s.setAllowCommands(true)).create()) {
            world = singleplayer;
            singleplayer.getConnection().waitForChunksRender();
            server("gamerule minecraft:advance_time false");
            server("gamerule minecraft:spawn_mobs false");
            server("difficulty peaceful");
            scenarios();
        }
        if (selected("far terrain") || selected("craft terrain") || selected("mine terrain")
                || selected("build terrain") || selected("hunt terrain")) {
            runTerrain();
        }
        PathwalkerClient.LOGGER.info("SCENARIOS {} passed, {} failed {}", passed, failures.size(), failures);
        if (!failures.isEmpty()) {
            throw new AssertionError("Failed: " + failures);
        }
    }

    private void runTerrain() {
        try (TestSingleplayerContext singleplayer = context.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(WalkerGameTest::natural).create()) {
            world = singleplayer;
            singleplayer.getConnection().waitForChunksRender();
            server("difficulty peaceful");
            if (selected("walk terrain")) {
                terrain();
            }
            if (selected("far terrain")) {
                farTerrain();
            }
            if (selected("craft terrain")) {
                craftTerrain();
            }
            if (selected("mine terrain")) {
                mineTerrain();
            }
            if (selected("build terrain")) {
                buildTerrain();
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
                    context.computeOnClient(c -> c.player.getHealth() == 20 && Math.abs(c.player.getY() - 101) < 0.1));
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

        scenario("fast swimming", () -> {
            server("fill 2 97 -2 70 100 2 minecraft:bedrock");
            server("fill 3 98 -1 60 100 1 minecraft:water");
            int fast = timed("fast swimming", "goto pos 64 101 0", 64);
            check("swims at a sprint, " + fast + " ticks", fast < 480);
            check("swims with air to spare, " + lowestAir, lowestAir > 60);
            server("fill 15 97 -2 70 100 2 minecraft:air");
        });

        scenario("door", () -> {
            wall("bedrock");
            fill(5, 1, 0, 5, 1, 0, "oak_door[facing=east,half=lower]");
            fill(5, 2, 0, 5, 2, 0, "oak_door[facing=east,half=upper]");
            go("door", "goto pos 9 101 0", 300);
            at("door", 9, Y + 1, 0);
        });

        scenario("dig down", () -> {
            server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
            fill(-12, -9, -12, 12, 0, 12, "stone");
            go("dig down", "goto pos 3 94 0", 900);
            at("dig down", 3, Y - 6, 0);
            go("dig back up", "goto pos 8 101 0", 900);
            at("dig back up", 8, Y + 1, 0);
        });

        scenario("dig through falling sand", () -> {
            wall("sand");
            server("item replace entity @p hotbar.3 with minecraft:diamond_shovel");
            go("dig through falling sand", "goto pos 9 101 0", 600);
            at("dig through falling sand", 9, Y + 1, 0);
        });

        scenario("path on screen", () -> {
            fill(4, 1, -14, 4, 1, 14, "stone");
            fill(7, 1, -14, 7, 6, 14, "stone");
            fill(11, 1, 3, 11, 1, 3, "diamond_ore");
            server("item replace entity @p hotbar.3 with minecraft:diamond_pickaxe");
            server("tp @p -5.5 101 0.5 -90 12");
            context.waitTicks(10);
            command("goto block diamond_ore");
            context.waitTicks(8);
            check("path is drawn", drawn() > 0);
            context.takeScreenshot("path-first-person");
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

        scenario("craft lists what is missing", () -> {
            server("give @p minecraft:stick");
            server("give @p minecraft:diamond[custom_name=\"Keepsake\"] 3");
            context.waitTicks(5);
            String problem = craftProblem("diamond_pickaxe");
            check(problem, problem.endsWith("you are missing: 3 Diamond, 1 Stick."));
            String table = craftProblem("crafting_table");
            check(table, table.endsWith("you are missing: 4 any planks."));
            String none = craftProblem("bedrock");
            check(none, none.startsWith("There is no crafting recipe"));
            go("craft with things missing", "craft diamond_pickaxe", 100);
            check("nothing was used", carried("diamond") == 3 && carried("stick") == 1);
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

        scenario("build from finished parts", () -> {
            meadow();
            giveHouse();
            command("wp add home 2 101 -3");
            go("build from finished parts", "build starter_home home", 3000);
            house("finished parts", 2, 1, -3);
            check("nothing left over", carried("oak_planks") + carried("oak_log") + carried("chest") == 0);
            lookFrom(2, 1, -2, 2, 1, -5);
            context.takeScreenshot("build-inside");
            command("goto pos 5 101 6");
            context.waitTicks(80);
            check("can leave by the door", context.computeOnClient(c -> c.player.getBlockZ() > 0));
            command("goto stop");
            lookFrom(8, 1, 5, 2, 2, -3);
            context.takeScreenshot("build-outside");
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
            context.takeScreenshot("build-tree");
            house("tree", 2, 1, -3);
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
            check("the creepers were killed before they blew up: " + killed + " of 3", killed >= 2);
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
            server("give @p minecraft:stick 64");
            context.waitTicks(5);
            command("craft ladder 27");
            context.waitFor(c -> c.gui.screen() != null, 200);
            context.waitTicks(20);
            context.takeScreenshot("crafting");
            context.runOnClient(c -> c.player.closeContainer());
            context.waitTicks(10);
            check("closing the table stops it", context.computeOnClient(c -> !PathwalkerClient.walker.active()));
            int ladders = carried("ladder"), sticks = carried("stick");
            check("nothing lost, " + ladders + " ladders and " + sticks + " sticks",
                    ladders > 0 && ladders < 27 && ladders / 3 * 7 + sticks == 64);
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
        scenario("suggested commands", () -> {
            // With cheats on, the game offers all of its own commands as well.
            check("cheats are on", !suggestions("gamemode ").isEmpty());
            CommandDispatcher<CommandSourceStack> game = new CommandDispatcher<>();
            Commands.registerVanillaCommands(game, Commands.CommandSelection.ALL, Commands.createValidationContext());
            List<String> builtIn = game.getRoot().getChildren().stream().map(node -> node.getName()).toList();
            check("none of the " + builtIn.size() + " built-in commands has the same name",
                    builtIn.contains("waypoint") && List.of("goto", "mine", "wp", "craft", "build", "hunt").stream().noneMatch(builtIn::contains));
            for (String[] c : new String[][] {{"goto", "block", "waypoint"}, {"goto protect", "add"},
                    {"mine", "stop", "minecraft:stone"}, {"craft", "stop", "minecraft:ladder"},
                    {"build", "stop", "starter_home"}, {"hunt", "stop", "minecraft:zombie"}, {"wp", "add", "remove", "list", "protect"}}) {
                List<String> offered = suggestions(c[0] + " ");
                check(c[0] + " offers its arguments " + offered.stream().limit(9).toList(),
                        offered.containsAll(List.of(c).subList(1, c.length)));
            }
            command("wp add camp 8 101 -8");
            check("protect offers waypoints", suggestions("wp protect ").contains("camp")
                    && suggestions("wp protect camp ").contains("off"));
            check("mine offers waypoints", suggestions("mine stone 3 return ").contains("camp"));
            check("hunt offers waypoints", suggestions("hunt cow 3 return ").contains("camp"));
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
        if (selected(name)) {
            arena();
            body.run();
        }
    }

    private static void natural(WorldCreationUiState settings) {
        settings.setSeed("pathwalker");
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
        context.takeScreenshot("terrain-end");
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
        context.takeScreenshot("terrain-craft-end");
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
        context.takeScreenshot("terrain-mine-end");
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
        context.takeScreenshot("terrain-build-end");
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
        fight("terrain hunt", "hunt zombie 3 return base", 12000);
        check("back from the hunt", context.computeOnClient(c -> c.player.blockPosition().equals(base)));
        server("difficulty peaceful");
        server("time set noon");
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
        context.takeScreenshot("terrain-seed-search");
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

    private void checkTouching(String block) {
        check("touching " + block, context.computeOnClient(c -> {
            BlockPos feet = c.player.blockPosition();
            return BlockPos.betweenClosedStream(feet.offset(-1, -1, -1), feet.offset(1, 2, 1))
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
        server("fill -14 90 -14 14 100 14 minecraft:bedrock");
        server("fill -14 101 -14 14 115 14 minecraft:air");
        server("tp @p 0.5 101 0.5 0 0");
        context.waitTicks(25);
    }

    /** Turns the platform into a field of grass. */
    private void meadow() {
        fill(-14, -2, -14, 14, -1, 14, "dirt");
        fill(-14, 0, -14, 14, 0, 14, "grass_block");
    }

    /** A walled field on which monsters stay alive. */
    private void night() {
        meadow();
        pen();
        server("time set midnight");
        server("difficulty easy");
        context.waitTicks(5);
    }

    /** How many mobs of a kind the player has killed so far. */
    private int killed(EntityType<?> type) {
        return world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().get(0).getStats()
                .getValue(Stats.ENTITY_KILLED.get(type)));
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

    private String buildProblem(String waypoint) {
        return context.computeOnClient(c -> {
            var w = PathwalkerClient.waypoints.here(c).get(waypoint);
            return new BuildingJob(PathwalkerClient.walker, PathwalkerClient.config, PathwalkerClient.waypoints,
                    Recipes.of(c).planner(), waypoint, w, new House(new BlockPos(w.x(), w.y(), w.z()))).problem(c.player);
        });
    }

    private void wall(String block) {
        fill(5, 1, -14, 5, 14, 14, block);
    }

    private void fill(int x1, int y1, int z1, int x2, int y2, int z2, String block) {
        server("fill " + x1 + " " + (Y + y1) + " " + z1 + " " + x2 + " " + (Y + y2) + " " + z2 + " minecraft:" + block);
        world.getConnection().waitForClientboundPackets();
    }

    private void server(String command) {
        world.getServer().runCommand(command);
    }

    private void command(String command) {
        context.runOnClient(c -> c.player.connection.sendCommand(command));
        context.waitTick();
    }

    /** Makes a trip to a block in the first row and returns how long it took. */
    private int timed(String name, String command, int x) {
        go(name, command, 1200);
        int y = Integer.parseInt(command.split(" ")[3]);
        at(name, x, y, 0);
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

    private void go(String name, String command, int limit) {
        run(name, command, limit);
        check(name + " was not hurt", lowestHealth == 20 && lowestAir > 0);
    }

    /** Like {@link #go}, but getting hurt is fine as long as the player lives and finishes. */
    private void fight(String name, String command, int limit) {
        run(name, command, limit);
        check(name + " was survived", lowestHealth > 6);
    }

    private void run(String name, String command, int limit) {
        context.waitTicks(5);
        command(command);
        int ticks = 0;
        lowestHealth = 20;
        lowestAir = 300;
        while (context.computeOnClient(c -> PathwalkerClient.walker.active()) && ticks++ < limit) {
            context.waitTick();
            if (ticks == 60 && name.startsWith("terrain")) {
                context.takeScreenshot(name.replaceAll("[^a-z0-9-]+", "-"));
            }
            context.runOnClient(c -> {
                lowestHealth = Math.min(lowestHealth, c.player.getHealth());
                lowestAir = Math.min(lowestAir, c.player.getAirSupply());
            });
        }
        lastTicks = ticks;
        PathwalkerClient.LOGGER.info("SCENARIO {} took {} ticks, lowest health {}, lowest air {}", name, ticks,
                lowestHealth, lowestAir);
        if (ticks >= limit) {
            context.takeScreenshot(name.replace(' ', '-'));
            check(name + " finished in time at " + context.computeOnClient(c -> c.player.position()), false);
            command("goto stop");
        }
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
        return context.computeOnClient(c -> new CraftingJob(PathwalkerClient.walker, PathwalkerClient.config,
                PathwalkerClient.waypoints, Recipes.of(c).planner(),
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

    private long blocks(String name, int x1, int y1, int z1, int x2, int y2, int z2) {
        return context.computeOnClient(c -> BlockPos.betweenClosedStream(x1, Y + y1, z1, x2, Y + y2, z2)
                .filter(p -> BlockMatcher.matcher("minecraft:" + name).test(c.level.getBlockState(p))).count());
    }

    private void at(String name, int x, int y, int z) {
        BlockPos pos = context.computeOnClient(c -> c.player.blockPosition());
        check(name + " ended at " + pos.toShortString(), pos.equals(new BlockPos(x, y, z)));
    }

    private void block(String name, int x, int y, int z, String expected) {
        BlockState state = context.computeOnClient(c -> c.level.getBlockState(new BlockPos(x, Y + y, z)));
        check(name, state.toString().contains("minecraft:" + expected));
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
