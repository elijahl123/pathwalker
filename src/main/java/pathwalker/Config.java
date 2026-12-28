package pathwalker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;

/** Settings, saved as config/pathwalker.json whenever a command changes one. */
public final class Config {
    static final String CLASSIC = "classic";
    static final String BARITONE = "baritone";
    static final List<String> ENGINES = List.of(BARITONE, CLASSIC);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("pathwalker.json");

    /** Common blocks that nobody misses. */
    static final List<String> PLACEABLE = List.of("minecraft:dirt", "minecraft:coarse_dirt", "minecraft:cobblestone",
            "minecraft:stone", "minecraft:cobbled_deepslate", "minecraft:deepslate", "minecraft:granite", "minecraft:diorite",
            "minecraft:andesite", "minecraft:tuff", "minecraft:netherrack", "minecraft:basalt", "minecraft:blackstone",
            "minecraft:end_stone");

    /** Which engine moves the player on foot: "baritone", or "classic" for the one this mod had before. For comparing them. */
    public String engine = BARITONE;
    /** Block ids and #tags that are never broken. */
    public List<String> protectedBlocks = new ArrayList<>();
    /** Also never break chests, furnaces, signs and other blocks that hold data, or beds. */
    public boolean protectContainers = true;
    public boolean breaking = true;
    public boolean sprint = true;
    /** Jump while sprinting, leap over wide gaps and swim fast. Needs sprinting. */
    public boolean parkour = true;
    /** Land long falls with a water bucket when the player carries one. */
    public boolean bucket = true;
    /** Cross wide water in a boat when the player carries one. */
    public boolean boat = true;
    /** Fly most of a long way when the player carries an elytra and firework rockets. */
    public boolean elytra = true;
    /** Put down shulker boxes that the player carries, to take things out of them or to fill them. */
    public boolean shulkers = true;
    /** Eat safe food from the inventory when hungry or badly hurt. */
    public boolean eating = true;
    /** For /mine, count the items in the inventory instead of the blocks that are broken. */
    public boolean countItems = true;
    /** Stop for as long as any screen is open, instead of only for those that need the player to stay. */
    public boolean pauseOnScreen = false;
    /** Show the panel with the task, the step, what is next and how far along it is. Without it, steps go to the chat. */
    public boolean hud = true;
    /** Keep away from monsters and spawners when that is no great detour. */
    public boolean avoid = true;
    /** Close doors and gates after going through. */
    public boolean closeDoors = true;
    /** Place blocks to bridge gaps and to get up. */
    public boolean placing = true;
    /** Block ids and #tags that may be placed for that. */
    public List<String> placeableBlocks = new ArrayList<>(PLACEABLE);
    /** From deep below, get out into the open before heading for a place at the surface. */
    public boolean surfaceFirst = true;
    /** How many times its real time breaking a block counts when choosing a route. */
    public double breakCost = 1;
    /** Count more for breaking blocks when the tool for it is worn. */
    public boolean wearCost = true;
    /** Wait for a moment after every block, as the game has it. Without that only in a world of the player's own. */
    public boolean breakPause = false;
    /** Light up dark places while mining. */
    public boolean torches = true;
    /** Whether to cut down the rest of a tree when there is already enough wood. */
    public boolean wholeTrees = true;
    /** Whether crafting and building may use logs without leaves that nobody seems to have built with. */
    public boolean looseWood = true;
    /** How many blocks to line up at a time while mining. A tree always counts as one. */
    public int batch = 16;
    /** Hit hostile mobs that come within this many blocks, also while the player is in control. */
    public boolean guard = false;
    public double guardRadius = 3;
    /** Draw the route in the world while travelling. */
    public boolean showPath = true;
    public int maxFall = 3;
    /**
     * How far to go back to a crafting table or furnace in a protected area instead of making another, in blocks. 0 to
     * only use those close by.
     */
    public int homeRange = 300;
    /** Which model of ChatGPT to ask, or an empty text for the one that OpenAI puts first. */
    public String model = "";
    /** How far to look for blocks and mobs, or 0 for no limit. */
    public int maxRange = 0;

    public static Config load() {
        if (Files.exists(FILE)) {
            try {
                Config config = GSON.fromJson(Files.readString(FILE), Config.class);
                if (config != null) {
                    if (config.protectedBlocks == null) {
                        config.protectedBlocks = new ArrayList<>();
                    }
                    if (config.placeableBlocks == null) {
                        config.placeableBlocks = new ArrayList<>(PLACEABLE);
                    }
                    if (!ENGINES.contains(config.engine)) {
                        config.engine = BARITONE;
                    }
                    if (config.model == null) {
                        config.model = "";
                    }
                    config.tidy();
                    return config;
                }
            } catch (IOException | JsonParseException e) {
                // Digging with an unread never-break list could destroy something the player protected.
                // Set aside, or the next setting that is changed would write over the list for good.
                PathwalkerClient.LOGGER.error("Could not read {}. Block breaking is off until it is fixed. Your file is kept as {}.", FILE,
                        SafeFile.setAside(FILE), e);
                Config safe = new Config();
                safe.breaking = false;
                return safe;
            }
        }
        return new Config();
    }

    /** Brings values that were typed into the file by hand back into the range the commands allow. */
    private void tidy() {
        protectedBlocks = new ArrayList<>(protectedBlocks.stream().filter(java.util.Objects::nonNull).toList());
        placeableBlocks = new ArrayList<>(placeableBlocks.stream().filter(java.util.Objects::nonNull).toList());
        batch = Math.clamp(batch, 1, 64);
        maxFall = Math.clamp(maxFall, 1, 20);
        guardRadius = Double.isNaN(guardRadius) ? 3 : Math.clamp(guardRadius, 1, 3);
        breakCost = Double.isNaN(breakCost) ? 1 : Math.clamp(breakCost, 0.1, 1000);
        homeRange = Math.max(0, homeRange);
        maxRange = maxRange <= 0 ? 0 : Math.max(16, maxRange);
    }

    public void save() {
        try {
            SafeFile.write(FILE, GSON.toJson(this));
        } catch (IOException e) {
            PathwalkerClient.LOGGER.error("Could not save {}", FILE, e);
        }
    }
}
