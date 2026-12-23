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
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("pathwalker.json");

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
    /** Draw the route in the world while travelling. */
    public boolean showPath = true;
    public int maxFall = 3;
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
                    return config;
                }
            } catch (IOException | JsonParseException e) {
                // Digging with an unread never-break list could destroy something the player protected.
                PathwalkerClient.LOGGER.error("Could not read {}. Block breaking is off until it is fixed.", FILE, e);
                Config safe = new Config();
                safe.breaking = false;
                return safe;
            }
        }
        return new Config();
    }

    public void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(this));
        } catch (IOException e) {
            PathwalkerClient.LOGGER.error("Could not save {}", FILE, e);
        }
    }
}
