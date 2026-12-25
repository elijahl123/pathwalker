package pathwalker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/** Remembers what was put up around a building besides the building itself, so that a stopped one can be finished later. */
final class Builds {
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("pathwalker-builds.json");
    private static final Gson GSON = new GsonBuilder().create();

    /**
     * A furnace that something was left in.
     *
     * @param ready the time of the world when it should be done
     */
    record Furnace(int x, int y, int z, String item, int count, long ready) { }

    /** Chests with materials, furnaces that work for it, and blocks that were only placed to stand on or build against. */
    static final class Extras {
        private List<int[]> chests = new ArrayList<>();
        private List<int[]> scaffold = new ArrayList<>();
        private List<Furnace> furnaces = new ArrayList<>();

        List<Furnace> furnaces() {
            return furnaces == null ? List.of() : furnaces;
        }

        List<BlockPos> chests() {
            return positions(chests);
        }

        List<BlockPos> scaffold() {
            return positions(scaffold);
        }

        private static List<BlockPos> positions(List<int[]> list) {
            return list == null ? List.of() : list.stream().map(p -> new BlockPos(p[0], p[1], p[2])).toList();
        }
    }

    private Builds() { }

    private static String key(Minecraft client, String building) {
        return Waypoints.world(client) + " " + Waypoints.currentDimension(client) + " " + building;
    }

    private static Map<String, Extras> read() {
        try {
            Map<String, Extras> all = Files.exists(FILE)
                    ? GSON.fromJson(Files.readString(FILE), new TypeToken<TreeMap<String, Extras>>() { }.getType()) : null;
            return all == null ? new TreeMap<>() : all;
        } catch (IOException | JsonParseException e) {
            PathwalkerClient.LOGGER.warn("Could not read {}", FILE, e);
            return new TreeMap<>();
        }
    }

    static Extras load(Minecraft client, String building) {
        return read().getOrDefault(key(client, building), new Extras());
    }

    static void save(Minecraft client, String building, Iterable<BlockPos> chests, Iterable<BlockPos> scaffold, List<Furnace> furnaces) {
        Extras extras = new Extras();
        chests.forEach(p -> extras.chests.add(new int[] {p.getX(), p.getY(), p.getZ()}));
        scaffold.forEach(p -> extras.scaffold.add(new int[] {p.getX(), p.getY(), p.getZ()}));
        extras.furnaces.addAll(furnaces);
        Map<String, Extras> all = read();
        if (extras.chests.isEmpty() && extras.furnaces.isEmpty() && extras.scaffold.isEmpty()) {
            if (all.remove(key(client, building)) == null) {
                return;
            }
        } else {
            all.put(key(client, building), extras);
        }
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(all));
        } catch (IOException e) {
            PathwalkerClient.LOGGER.error("Could not save {}", FILE, e);
        }
    }
}
