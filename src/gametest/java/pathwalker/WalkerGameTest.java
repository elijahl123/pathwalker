package pathwalker;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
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

    @Override
    public void runTest(ClientGameTestContext context) {
        this.context = context;
        try (TestSingleplayerContext singleplayer = context.worldBuilder().create()) {
            world = singleplayer;
            singleplayer.getConnection().waitForChunksRender();
            server("gamerule minecraft:advance_time false");
            server("difficulty peaceful");
            scenarios();
        }
        if ("far terrain".contains(ONLY)) {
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
            if ("terrain".contains(ONLY)) {
                terrain();
            }
            if ("far terrain".contains(ONLY)) {
                farTerrain();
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
            context.waitTicks(3);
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

    /** Runs one scenario on a clean arena. Use -Pscenario=name to run only those whose name contains it. */
    private void scenario(String name, Runnable body) {
        if (name.contains(ONLY)) {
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
        server("kill @e[type=!minecraft:player]");
        server("gamemode survival @p");
        server("clear @p");
        server("fill -14 90 -14 14 100 14 minecraft:bedrock");
        server("fill -14 101 -14 14 115 14 minecraft:air");
        server("tp @p 0.5 101 0.5 0 0");
        context.waitTicks(25);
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

    /** Pixels in the exact colour of the path line, away from the hotbar. */
    private int drawn() {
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
        PathwalkerClient.LOGGER.info("SCENARIO {} took {} ticks, lowest health {}, lowest air {}", name, ticks,
                lowestHealth, lowestAir);
        check(name + " was not hurt", lowestHealth == 20 && lowestAir > 0);
        if (ticks >= limit) {
            context.takeScreenshot(name.replace(' ', '-'));
            check(name + " finished in time at " + context.computeOnClient(c -> c.player.position()), false);
            command("goto stop");
        }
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
