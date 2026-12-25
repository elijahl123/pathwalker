package pathwalker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Pos;
import pathwalker.core.Spiral;

/** Lights up all blocks of some kinds in the loaded land, also through walls. */
final class Exposer {
    /** How many boxes to draw at most, the nearest ones. */
    static final int MOST = 1000;
    /** At this distance a block looks as small as a box may get. */
    private static final double SMALLEST = 40;
    /** How long to look through chunks in each tick. */
    private static final long NANOS = 2_000_000;
    /** The time between two rounds through all chunks. */
    private static final int REST_TICKS = 20;
    /** How often to choose again which ones are the nearest. */
    private static final int CHOOSE_TICKS = 5;

    /** Other colors than those of the route and of the blocks lined up for mining. */
    enum Color {
        CYAN(0x22FFEE), RED(0xFF3333), PURPLE(0xAA55FF), WHITE(0xFFFFFF), LIME(0xAAFF00), GOLD(0xFFAA00);

        private final GizmoStyle style;

        Color(int rgb) {
            style = GizmoStyle.strokeAndFill(0xFF000000 | rgb, 3, 0x50000000 | rgb);
        }

        /** What to call it in a message. */
        String title() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** One kind that is lit up. */
    private static final class Kind {
        private final String name;
        private final Set<Block> blocks;
        private final Color color;
        /** Where they are in each chunk that has been looked through. */
        private final Map<Long, List<BlockPos>> found = new HashMap<>();
        private List<BlockPos> shown = List.of();
        /** The chunks of the current round, which goes from the player outwards. */
        private Spiral round;
        private ChunkPos middle;
        private final Set<Long> seen = new HashSet<>();
        /** When the next round begins. */
        private int next;
        private int count;
        private boolean announced;

        Kind(String name, Set<Block> blocks, Color color) {
            this.name = name;
            this.blocks = blocks;
            this.color = color;
        }

        void forget() {
            found.clear();
            shown = List.of();
            round = null;
            next = 0;
        }
    }

    private final Map<String, Kind> kinds = new LinkedHashMap<>();
    private ClientLevel level;
    private int ticks;

    /** Lights up these too. Gives their color. */
    Color add(String name, Set<Block> blocks) {
        Kind known = kinds.get(name);
        if (known != null) {
            known.announced = false;
            known.round = null;
            known.next = 0;
            return known.color;
        }
        Color color = Color.values()[kinds.size() % Color.values().length];
        for (Color c : Color.values()) {
            if (kinds.values().stream().noneMatch(k -> k.color == c)) {
                color = c;
                break;
            }
        }
        kinds.put(name, new Kind(name, blocks, color));
        return color;
    }

    /** False when these were not lit up. */
    boolean remove(String name) {
        return kinds.remove(name) != null;
    }

    /** A name without the part that is the same for all of the game's own blocks. */
    static String title(String name) {
        return name.replace("minecraft:", "");
    }

    void clear() {
        kinds.clear();
    }

    /** The names of what is lit up, each with its color. */
    Map<String, Color> kinds() {
        Map<String, Color> all = new LinkedHashMap<>();
        kinds.values().forEach(k -> all.put(k.name, k.color));
        return all;
    }

    /** What is drawn at the moment. */
    List<BlockPos> shown(String name) {
        return kinds.containsKey(name) ? kinds.get(name).shown : List.of();
    }

    void tick(Minecraft client) {
        if (client.level != level) {
            level = client.level;
            kinds.values().forEach(Kind::forget);
        }
        if (level == null || client.player == null || kinds.isEmpty()) {
            return;
        }
        ticks++;
        BlockPos from = client.player.blockPosition();
        for (Kind kind : kinds.values()) {
            look(client, kind, from, NANOS / kinds.size());
            if (ticks % CHOOSE_TICKS == 0 || kind.shown.isEmpty()) {
                kind.shown = nearest(kind.found.values().stream().flatMap(List::stream).toList(), from);
            }
        }
        draw(client);
    }

    private void look(Minecraft client, Kind kind, BlockPos from, long nanos) {
        ChunkPos here = ChunkPos.containing(from);
        // One of the nine chunks around the player in each tick, where blocks change the most.
        scan(kind, here.x() + ticks % 3 - 1, here.z() + ticks / 3 % 3 - 1, from);
        if (kind.round == null && ticks < kind.next) {
            return;
        }
        if (kind.round == null) {
            kind.round = new Spiral();
            kind.middle = here;
            kind.seen.clear();
            kind.count = 0;
        }
        int rings = client.options.getEffectiveRenderDistance() + 3;
        long end = System.nanoTime() + nanos;
        int ring = kind.round.ring();
        while (System.nanoTime() < end) {
            boolean enough = kind.round.ring() > ring && ring >= 1 && kind.count >= MOST;
            ring = kind.round.ring();
            if (ring > rings || enough) {
                // What is not loaded any more, or further away than all that are shown.
                kind.found.keySet().retainAll(kind.seen);
                kind.round = null;
                kind.next = ticks + REST_TICKS;
                announce(client, kind, from);
                return;
            }
            int x = kind.middle.x() + kind.round.x(), z = kind.middle.z() + kind.round.z();
            kind.count += scan(kind, x, z, from);
            kind.seen.add(ChunkPos.pack(x, z));
            kind.round.advance();
        }
    }

    /** Looks through one chunk. Gives how many there are. */
    private int scan(Kind kind, int x, int z, BlockPos from) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
        List<BlockPos> matches = new ArrayList<>();
        if (chunk != null) {
            BlockScan.scan(chunk, state -> kind.blocks.contains(state.getBlock()), p -> matches.add(block(p)));
        }
        if (matches.isEmpty()) {
            kind.found.remove(ChunkPos.pack(x, z));
        } else {
            kind.found.put(ChunkPos.pack(x, z), nearest(matches, from));
        }
        return matches.size();
    }

    private static BlockPos block(Pos p) {
        return new BlockPos(p.x(), p.y(), p.z());
    }

    private static List<BlockPos> nearest(List<BlockPos> all, BlockPos from) {
        if (all.size() <= MOST) {
            return all;
        }
        // Tens of thousands for something like stone, so sort plain numbers: the distance, and then which one it is.
        long[] keys = new long[all.size()];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = (long) all.get(i).distSqr(from) << 32 | i;
        }
        Arrays.sort(keys);
        return Arrays.stream(keys, 0, MOST).mapToObj(key -> all.get((int) key)).toList();
    }

    /** Says once how many there are, after the first look at all of the loaded land. */
    private static void announce(Minecraft client, Kind kind, BlockPos from) {
        if (kind.announced) {
            return;
        }
        kind.announced = true;
        BlockPos nearest = kind.found.values().stream().flatMap(List::stream).min(Comparator.comparingDouble(p -> p.distSqr(from))).orElse(null);
        String name = title(kind.name);
        if (nearest == null) {
            Walker.say(client, "There is no " + name + " in the land that is loaded. Any that comes into range will light up.",
                    ChatFormatting.YELLOW);
        } else {
            Walker.say(client, name + ": " + (kind.count > MOST ? "too many to light up more than the nearest " + MOST : kind.count + " found")
                    + ". The nearest is at " + nearest.getX() + " " + nearest.getY() + " " + nearest.getZ() + ".", ChatFormatting.GREEN);
        }
    }

    /** The box around a block, which is larger far away so that it doesn't become too small to see. */
    private static AABB box(BlockPos p, Vec3 eye) {
        AABB box = new AABB(p);
        return box.inflate(Math.max(0.015, (Math.sqrt(box.distanceToSqr(eye)) / SMALLEST - 1) / 2));
    }

    private void draw(Minecraft client) {
        // While the server has time frozen, the game keeps old shapes instead of replacing them each tick.
        if (!level.tickRateManager().runsNormally()) {
            return;
        }
        try (Gizmos.TemporaryCollection ignored = client.collectPerTickGizmos()) {
            for (Kind kind : kinds.values()) {
                for (BlockPos p : kind.shown) {
                    // It may have been broken since.
                    if (kind.blocks.contains(level.getBlockState(p).getBlock())) {
                        Gizmos.cuboid(box(p, client.player.getEyePosition()), kind.color.style).setAlwaysOnTop();
                    }
                }
            }
        }
    }
}
