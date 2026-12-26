package pathwalker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.level.storage.LevelResource;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** Named places, kept apart for every world and server in config/pathwalker-waypoints.json. */
final class Waypoints {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("pathwalker-waypoints.json");

    /**
     * @param protectX how far east and west of the waypoint nothing may be broken, at any height
     * @param protectZ the same for north and south. Both are 0 when nothing is protected
     */
    record Waypoint(String dimension, int x, int y, int z, int protectX, int protectZ) {
        boolean isProtecting() {
            return protectX > 0 && protectZ > 0;
        }

        /** Whether a column is inside the protected area. The edge counts as inside. */
        boolean protects(int blockX, int blockZ) {
            return isProtecting() && Math.abs((long) blockX - x) <= protectX && Math.abs((long) blockZ - z) <= protectZ;
        }

        String area() {
            return "x " + (x - protectX) + " to " + (x + protectX) + ", z " + (z - protectZ) + " to " + (z + protectZ);
        }

        boolean isHere(Minecraft client) {
            return dimension.equals(currentDimension(client));
        }

        Target target(String name) {
            return new Target.Place(name, new Goal.At(new Pos(x, y, z)));
        }

        @Override
        public String toString() {
            return x + " " + y + " " + z;
        }
    }

    private final Map<String, Map<String, Waypoint>> worlds;

    private Waypoints(Map<String, Map<String, Waypoint>> worlds) {
        this.worlds = worlds;
    }

    static Waypoints load() {
        Map<String, Map<String, Waypoint>> worlds = new TreeMap<>();
        if (Files.exists(FILE)) {
            try {
                Map<String, TreeMap<String, Waypoint>> saved = GSON.fromJson(Files.readString(FILE),
                        new TypeToken<Map<String, TreeMap<String, Waypoint>>>() { }.getType());
                if (saved != null) {
                    worlds.putAll(saved);
                }
            } catch (IOException | JsonParseException e) {
                Path backup = FILE.resolveSibling(FILE.getFileName() + ".broken");
                PathwalkerClient.LOGGER.error("Could not read {}. Keeping it as {}.", FILE, backup, e);
                try {
                    Files.move(FILE, backup, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException second) {
                    PathwalkerClient.LOGGER.error("Could not keep a copy", second);
                }
            }
        }
        return new Waypoints(worlds);
    }

    private static Object namedLevel;
    private static String named;

    /** The waypoints of the world the player is in. */
    Map<String, Waypoint> here(Minecraft client) {
        return worlds.getOrDefault(world(client), Map.of());
    }

    /**
     * Adds or moves a waypoint. One that moves takes its protected area along.
     *
     * @return the waypoint that had this name before, or null
     */
    Waypoint put(Minecraft client, String name, Pos p) {
        Map<String, Waypoint> all = worlds.computeIfAbsent(world(client), w -> new TreeMap<>());
        Waypoint old = all.get(name);
        all.put(name, new Waypoint(currentDimension(client), p.x(), p.y(), p.z(),
                old == null ? 0 : old.protectX, old == null ? 0 : old.protectZ));
        save();
        return old;
    }

    /** Sets the size of the protected area, or removes it with 0. The waypoint must exist. */
    Waypoint protect(Minecraft client, String name, int protectX, int protectZ) {
        Waypoint changed = worlds.get(world(client)).computeIfPresent(name,
                (n, w) -> new Waypoint(w.dimension, w.x, w.y, w.z, protectX, protectZ));
        save();
        return changed;
    }

    /** The waypoints in this dimension that have a protected area. */
    List<Waypoint> protecting(Minecraft client) {
        // Asked for every block of a scan.
        if (protecting == null || protectingLevel != client.level) {
            protectingLevel = client.level;
            protecting = here(client).values().stream().filter(w -> w.isProtecting() && w.isHere(client)).toList();
        }
        return protecting;
    }

    private List<Waypoint> protecting;
    private Object protectingLevel;

    boolean remove(Minecraft client, String name) {
        Map<String, Waypoint> all = worlds.get(world(client));
        if (all == null || all.remove(name) == null) {
            return false;
        }
        save();
        return true;
    }

    static String currentDimension(Minecraft client) {
        return client.level.dimension().identifier().toString();
    }

    static String world(Minecraft client) {
        // Asked for every block of a scan, and working out the folder's name takes long. It can't change within a level.
        Object level = client.level;
        if (level == null || level != namedLevel) {
            namedLevel = level;
            named = name(client);
        }
        return named;
    }

    private static String name(Minecraft client) {
        if (client.getSingleplayerServer() != null) {
            Path folder = client.getSingleplayerServer().getWorldPath(LevelResource.ROOT).normalize();
            return "world " + folder.getFileName();
        }
        ServerData server = client.getCurrentServer();
        return "server " + (server == null ? "unknown" : server.ip);
    }

    private void save() {
        protecting = null;
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(worlds));
        } catch (IOException e) {
            PathwalkerClient.LOGGER.error("Could not save {}", FILE, e);
        }
    }
}
