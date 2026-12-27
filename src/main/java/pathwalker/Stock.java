package pathwalker;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import pathwalker.Chests.Chest;

/**
 * Remembers what is around the waypoints with a protected area: which chests, barrels and shulker boxes there are and what was in them when they
 * were last closed, by the player or the mod, and where the crafting tables and furnaces are. Kept for every world in
 * config/pathwalker-stock.json.
 *
 * <p>Whoever uses this has to expect that something has changed since, and look again when it has.
 */
final class Stock {
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("pathwalker-stock.json");
    private static final int SLOTS = 27;
    /** How long after a click a chest may take to open. */
    private static final int OPEN_TICKS = 100;
    /** Doesn't write for every chest that is closed. */
    private static final int SAVE_TICKS = 100;

    /** @param restless whether a hopper may change what is in it at any time */
    private record Seen(List<ItemStack> slots, boolean restless) { }

    /** What is known about one dimension of a world. */
    private static final class Place {
        /** With null for those that nobody has looked into. */
        private final Map<Chest, Seen> chests = new LinkedHashMap<>();
        /** Which of them are shulker boxes. */
        private final Set<BlockPos> boxes = new HashSet<>();
        private final Set<BlockPos> tables = new HashSet<>();
        private final Set<BlockPos> furnaces = new HashSet<>();
    }

    private final Waypoints waypoints;
    /** Everything in the file, by world and dimension. */
    private JsonObject saved;
    private String key;
    private Place place = new Place();
    private DynamicOps<JsonElement> ops;
    private boolean changed;
    private int unsaved;
    private final Deque<ChunkPos> toScan = new ArrayDeque<>();

    private BlockPos clicked;
    private int sinceClick;
    private Chest open;
    private AbstractContainerMenu menu;

    Stock(Waypoints waypoints) {
        this.waypoints = waypoints;
    }

    // Watching

    /** To be called when the player, or the mod for the player, clicks on a block. */
    void clicked(BlockPos pos) {
        clicked = pos.immutable();
        sinceClick = 0;
    }

    void tick(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            leave();
            return;
        }
        enter(client);
        watch(client, player);
        if (toScan.isEmpty()) {
            toScan.addAll(chunks(client, player, waypoints.protecting(client)));
        } else {
            ChunkPos next = toScan.poll();
            scan(client.level, next.x(), next.z(), waypoints.protecting(client));
        }
        if (changed && ++unsaved > SAVE_TICKS) {
            save();
        }
    }

    /** Keeps what has not been saved yet, before the world or the game is closed. */
    void leave() {
        close();
        if (changed) {
            save();
        }
        key = null;
        place = new Place();
        toScan.clear();
    }

    private void enter(Minecraft client) {
        String now = Waypoints.world(client) + " " + Waypoints.currentDimension(client);
        if (now.equals(key)) {
            return;
        }
        leave();
        key = now;
        ops = client.level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        load();
    }

    /** Sees which chest is open and, once it is closed again, what is in it. */
    private void watch(Minecraft client, LocalPlayer player) {
        if (menu != null && player.containerMenu != menu) {
            close();
        }
        if (clicked != null && ++sinceClick > OPEN_TICKS) {
            clicked = null;
        }
        if (menu == null && clicked != null && Chests.isMenu(player.containerMenu) && player.containerMenu.getStateId() != 0) {
            AbstractContainerMenu now = player.containerMenu;
            BlockPos pos = clicked;
            clicked = null;
            if (Chests.isStorage(client.level.getBlockState(pos)) && waypoints.protecting(client).stream().anyMatch(w -> isIn(w, pos))) {
                Chest chest = Chests.at(client.level, pos);
                if (ChestJob.size(now) == chest.size()) {
                    if (chest.isBox(client.level)) {
                        place.boxes.add(pos);
                    }
                    open = chest;
                    menu = now;
                }
            }
        }
    }

    private void close() {
        if (menu != null) {
            ClientLevel level = Minecraft.getInstance().level;
            place.chests.put(open, new Seen(ChestJob.contents(menu), level != null && isRestless(level, open)));
            changed = true;
        }
        menu = null;
        open = null;
    }

    private static boolean isRestless(ClientLevel level, Chest chest) {
        for (BlockPos half : chest.halves()) {
            for (Direction side : Direction.values()) {
                BlockState beside = level.getBlockState(half.relative(side));
                if (beside.getBlock() instanceof HopperBlock
                        && (side == Direction.DOWN || beside.getValue(HopperBlock.FACING) == side.getOpposite())) {
                    return true;
                }
            }
        }
        return false;
    }

    // Looking around

    private static boolean isIn(Waypoints.Waypoint area, BlockPos pos) {
        return area.protects(pos.getX(), pos.getZ()) && Math.abs(pos.getY() - area.y()) <= Chests.HEIGHT;
    }

    /** The loaded chunks that these areas reach into. */
    private static Set<ChunkPos> chunks(Minecraft client, LocalPlayer player, Collection<Waypoints.Waypoint> areas) {
        Set<ChunkPos> chunks = new HashSet<>();
        int view = client.options.getEffectiveRenderDistance() + 1, px = player.getBlockX() >> 4, pz = player.getBlockZ() >> 4;
        for (Waypoints.Waypoint area : areas) {
            for (int x = Math.max(px - view, area.x() - area.protectX() >> 4); x <= Math.min(px + view, area.x() + area.protectX() >> 4); x++) {
                for (int z = Math.max(pz - view, area.z() - area.protectZ() >> 4); z <= Math.min(pz + view, area.z() + area.protectZ() >> 4); z++) {
                    if (client.level.getChunkSource().getChunkNow(x, z) != null) {
                        chunks.add(new ChunkPos(x, z));
                    }
                }
            }
        }
        return chunks;
    }

    /** Compares what is known about an area with what can be seen of it from here. */
    void refresh(Minecraft client, LocalPlayer player, Waypoints.Waypoint area) {
        enter(client);
        chunks(client, player, List.of(area)).forEach(c -> scan(client.level, c.x(), c.z(), waypoints.protecting(client)));
    }

    private void scan(ClientLevel level, int x, int z, List<Waypoints.Waypoint> areas) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk == null) {
            return;
        }
        Set<Chest> chests = new HashSet<>();
        Set<BlockPos> tables = new HashSet<>(), furnaces = new HashSet<>(), boxes = new HashSet<>();
        BlockScan.scan(chunk, state -> state.is(Blocks.CRAFTING_TABLE) || state.is(Blocks.FURNACE) || Chests.isStorage(state), p -> {
            BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
            if (areas.stream().anyMatch(area -> isIn(area, pos))) {
                BlockState state = level.getBlockState(pos);
                if (state.is(Blocks.CRAFTING_TABLE)) {
                    tables.add(pos);
                } else if (state.is(Blocks.FURNACE)) {
                    furnaces.add(pos);
                } else if (Chests.isWhole(level, pos)) {
                    chests.add(Chests.at(level, pos));
                    if (Boxes.isBox(state)) {
                        boxes.add(pos);
                    }
                }
            }
        });
        changed |= renew(place.tables, tables, x, z) | renew(place.furnaces, furnaces, x, z) | renew(place.boxes, boxes, x, z);
        changed |= place.chests.keySet().removeIf(chest -> chest.halves().stream().anyMatch(p -> isIn(p, x, z))
                && chest.halves().stream().allMatch(p -> level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) != null)
                && !chests.contains(chest));
        for (Chest chest : chests) {
            if (!place.chests.containsKey(chest)) {
                place.chests.put(chest, null);
                changed = true;
            }
        }
    }

    private static boolean isIn(BlockPos p, int x, int z) {
        return p.getX() >> 4 == x && p.getZ() >> 4 == z;
    }

    private static boolean renew(Set<BlockPos> known, Set<BlockPos> now, int x, int z) {
        return known.removeIf(p -> isIn(p, x, z) && !now.contains(p)) | known.addAll(now);
    }

    // Asking

    /** What was in a chest when it was last closed, or null when that isn't known or may have changed by itself. */
    List<ItemStack> contents(Chest chest) {
        Seen seen = chest.equals(open) ? null : place.chests.get(chest);
        return seen == null || seen.restless ? null : seen.slots.stream().map(ItemStack::copy).toList();
    }

    /** All chests that are known around a waypoint in this dimension. */
    List<Chest> chests(Minecraft client, Waypoints.Waypoint area) {
        enter(client);
        return place.chests.keySet().stream().filter(chest -> chest.halves().stream().anyMatch(p -> isIn(area, p))).toList();
    }

    /** Those that are no shulker boxes. */
    List<Chest> withoutBoxes(List<Chest> chests) {
        return chests.stream().filter(chest -> !place.boxes.contains(chest.halves().get(0))).toList();
    }

    /** How many of these nobody has looked into. */
    int unseen(List<Chest> chests) {
        return (int) chests.stream().filter(chest -> place.chests.get(chest) == null).count();
    }

    /** What was in all chests around a waypoint, as far as it is known. */
    Map<Item, Integer> items(Minecraft client, Waypoints.Waypoint area) {
        return items(chests(client, area));
    }

    /** What was in these, as far as it is known. Not what is in boxes that lie in them. */
    Map<Item, Integer> items(List<Chest> chests) {
        Map<Item, Integer> items = new LinkedHashMap<>();
        chests.stream().map(place.chests::get).filter(seen -> seen != null).flatMap(seen -> seen.slots.stream())
                .filter(CraftingJob::isPlain).forEach(stack -> items.merge(stack.getItem(), stack.getCount(), Integer::sum));
        return items;
    }

    /** The crafting tables or furnaces around a waypoint. */
    Set<BlockPos> stations(Minecraft client, Waypoints.Waypoint area, Block block) {
        enter(client);
        Set<BlockPos> found = new HashSet<>(block == Blocks.CRAFTING_TABLE ? place.tables : place.furnaces);
        found.removeIf(p -> !isIn(area, p));
        return found;
    }

    /** Those of the area that has the nearest one, or none when that is further away than this. */
    Set<BlockPos> nearest(Minecraft client, LocalPlayer player, Block block, int range) {
        Set<BlockPos> best = Set.of();
        double least = (double) range * range;
        for (Waypoints.Waypoint area : waypoints.protecting(client)) {
            Set<BlockPos> there = stations(client, area, block);
            // Those that can be seen from here may be gone since the last look around.
            there.removeIf(p -> client.level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) != null && !client.level.getBlockState(p).is(block));
            for (BlockPos p : there) {
                double distance = p.distSqr(player.blockPosition());
                if (distance <= least) {
                    least = distance;
                    best = there;
                }
            }
        }
        return best;
    }

    /** Forgets everything about an area. What can be seen of it is found again, but not what is in the chests. */
    void forget(Minecraft client, Waypoints.Waypoint area) {
        chests(client, area).forEach(place.chests::remove);
        place.boxes.removeIf(p -> isIn(area, p));
        place.tables.removeIf(p -> isIn(area, p));
        place.furnaces.removeIf(p -> isIn(area, p));
        changed = true;
    }

    /** Forgets everything about this dimension, for the tests. */
    void clear() {
        place = new Place();
        menu = null;
        open = null;
        clicked = null;
        changed = true;
    }

    // Keeping

    private JsonObject all() {
        if (saved == null) {
            saved = new JsonObject();
            try {
                if (Files.exists(FILE) && JsonParser.parseString(Files.readString(FILE)) instanceof JsonObject read) {
                    saved = read;
                }
            } catch (IOException | JsonParseException e) {
                // It can all be seen again.
                PathwalkerClient.LOGGER.warn("Could not read {}", FILE, e);
            }
        }
        return saved;
    }

    private void load() {
        changed = false;
        if (!(all().get(key) instanceof JsonObject json)) {
            return;
        }
        try {
            json.getAsJsonArray("tables").forEach(p -> place.tables.add(position(p)));
            json.getAsJsonArray("furnaces").forEach(p -> place.furnaces.add(position(p)));
            if (json.has("boxes")) {
                json.getAsJsonArray("boxes").forEach(p -> place.boxes.add(position(p)));
            }
            for (JsonElement element : json.getAsJsonArray("chests")) {
                JsonObject chest = element.getAsJsonObject();
                List<BlockPos> halves = new ArrayList<>();
                chest.getAsJsonArray("at").forEach(p -> halves.add(position(p)));
                place.chests.put(new Chest(List.copyOf(halves)), chest.has("slots") ? seen(chest, halves.size() * SLOTS) : null);
            }
        } catch (RuntimeException e) {
            PathwalkerClient.LOGGER.warn("Could not read what is known about {}", key, e);
            place = new Place();
        }
    }

    private Seen seen(JsonObject chest, int size) {
        List<ItemStack> slots = new ArrayList<>(java.util.Collections.nCopies(size, ItemStack.EMPTY));
        for (var entry : chest.getAsJsonObject("slots").entrySet()) {
            var stack = ItemStack.CODEC.parse(ops, entry.getValue()).result();
            if (stack.isEmpty()) {
                // An item from another version or a mod that is gone.
                return null;
            }
            slots.set(Integer.parseInt(entry.getKey()), stack.get());
        }
        return new Seen(slots, chest.get("restless").getAsBoolean());
    }

    private void save() {
        changed = false;
        unsaved = 0;
        JsonObject json = new JsonObject();
        json.add("tables", positions(place.tables));
        json.add("furnaces", positions(place.furnaces));
        json.add("boxes", positions(place.boxes));
        JsonArray chests = new JsonArray();
        place.chests.forEach((chest, seen) -> {
            JsonObject one = new JsonObject();
            one.add("at", positions(chest.halves()));
            if (seen != null) {
                one.addProperty("restless", seen.restless);
                JsonObject slots = new JsonObject();
                for (int i = 0; i < seen.slots.size(); i++) {
                    if (!seen.slots.get(i).isEmpty()) {
                        var stack = ItemStack.CODEC.encodeStart(ops, seen.slots.get(i)).result();
                        if (stack.isEmpty()) {
                            slots = null;
                            break;
                        }
                        slots.add(String.valueOf(i), stack.get());
                    }
                }
                if (slots != null) {
                    one.add("slots", slots);
                }
            }
            chests.add(one);
        });
        json.add("chests", chests);
        all().add(key, json);
        try {
            SafeFile.write(FILE, all().toString());
        } catch (IOException e) {
            PathwalkerClient.LOGGER.error("Could not save {}", FILE, e);
        }
    }

    private static BlockPos position(JsonElement json) {
        JsonArray p = json.getAsJsonArray();
        return new BlockPos(p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt());
    }

    private static JsonArray positions(Collection<BlockPos> all) {
        JsonArray list = new JsonArray();
        for (BlockPos p : all) {
            JsonArray one = new JsonArray();
            one.add(p.getX());
            one.add(p.getY());
            one.add(p.getZ());
            list.add(one);
        }
        return list;
    }
}
