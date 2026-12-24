package pathwalker;

import com.mojang.datafixers.util.Pair;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/**
 * Finds the nearest place in a biome: first in the loaded area, and in single player then further away as well, where
 * the world's seed tells which biome is where without generating the land.
 */
final class BiomeSearch implements Destination.Finder {
    /** The same as for the game's own command. */
    private static final int MAX_DISTANCE = 6400;
    private static final int STEP = 32;
    private static final int STEP_UP = 64;
    /** Size of the cubes in which to look and to arrive. The seed gives one biome for each of them. */
    private static final int CELL = 4;
    /** The real ground may be this much lower than the height worked out from the seed. */
    private static final int SLOPE = 8;
    /** How much further away a place in a cave may be than one inside the rock. */
    private static final int DIG = 48;
    /** The borders between biomes are ragged, so a place with the same biome all around is worth this much more. */
    private static final int BORDER = 24;
    /** The same for a cave that isn't under a lake or the sea, through which there is no digging down. */
    private static final int LAKE = 64;
    private static final int MAX_GOALS = 6;
    /** Places closer together than this are likely out of reach for the same reason. */
    private static final int APART = 20;

    private record Cave(BlockPos at, double away) { }

    private final Kinds<Biome> wanted;
    private final Predicate<Holder<Biome>> matcher;
    private final ClientLevel client;
    private final ServerLevel level;
    private final BlockPos from;
    private final int maxDistance;
    private final int view;
    private CompletableFuture<Destination.Found> search;
    private volatile String failure;

    /** @param range how far to look in blocks, or 0 for no limit of the player's */
    BiomeSearch(Minecraft client, Kinds<Biome> wanted, int range) {
        this(client, wanted, range, client.getSingleplayerServer());
    }

    /** @param server null to look only at what is loaded */
    BiomeSearch(Minecraft client, Kinds<Biome> wanted, int range, IntegratedServer server) {
        this.wanted = wanted;
        this.client = client.level;
        this.from = client.player.blockPosition();
        this.view = client.options.getEffectiveRenderDistance() + 1;
        this.maxDistance = range > 0 ? Math.min(range, MAX_DISTANCE) : MAX_DISTANCE;
        this.level = server == null ? null : server.getLevel(client.level.dimension());
        // The server of a single player world has its own copies of the same biomes.
        List<ResourceKey<Biome>> keys = wanted.set().stream().flatMap(holder -> holder.unwrapKey().stream()).toList();
        this.matcher = holder -> holder.unwrapKey().filter(keys::contains).isPresent();
    }

    public boolean advance() {
        if (search == null) {
            Destination.Found near = lookAround(from);
            search = near != null || level == null ? CompletableFuture.completedFuture(near)
                    : CompletableFuture.supplyAsync(this::lookFar, Util.backgroundExecutor()).exceptionally(e -> {
                        PathwalkerClient.LOGGER.error("Could not look for {}", wanted.name(), e);
                        failure = "Something went wrong while looking for " + wanted.name() + ". The game's log says more.";
                        return null;
                    });
        }
        return !search.isDone();
    }

    public Destination.Found found() {
        return search.join();
    }

    public int distance() {
        return 0;
    }

    public String failure() {
        return failure;
    }

    /** The search ends by itself after a while, and then nobody asks for what it found. */
    public void cancel() { }

    public Destination.Found again(BlockPos at) {
        return lookAround(at);
    }

    /** The nearest place in the loaded chunks. A place at the surface goes before those below it. */
    private Destination.Found lookAround(BlockPos from) {
        BlockPos open = null;
        double openAway = Double.POSITIVE_INFINITY;
        List<Cave> caves = new ArrayList<>();
        int chunkX = from.getX() >> 4, chunkZ = from.getZ() >> 4;
        for (int cx = chunkX - view; cx <= chunkX + view; cx++) {
            for (int cz = chunkZ - view; cz <= chunkZ + view; cz++) {
                LevelChunk chunk = client.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                for (int i = 0; i < chunk.getSectionsCount(); i++) {
                    if (!chunk.getSection(i).getBiomes().maybeHas(matcher)) {
                        continue;
                    }
                    for (int cell = 0; cell < 64; cell++) {
                        int x = (cell & 3) * CELL, y = (cell >> 4) * CELL, z = (cell >> 2 & 3) * CELL;
                        if (!matcher.test(chunk.getSection(i).getBiomes().get(x + 1, y + 1, z + 1))) {
                            continue;
                        }
                        BlockPos at = new BlockPos(cx * 16 + x, SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(i)) + y,
                                cz * 16 + z);
                        double flat = Math.hypot(at.getX() + 1.5 - from.getX(), at.getZ() + 1.5 - from.getZ());
                        int ground = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + 1, z + 1) + 1;
                        if (!client.dimensionType().hasCeiling() && ground >= at.getY() && ground < at.getY() + CELL) {
                            double away = flat + (isInside(at) ? 0 : BORDER);
                            if (away < openAway) {
                                openAway = away;
                                open = at;
                            }
                        } else if (at.getY() < ground) {
                            double away = Math.hypot(flat, at.getY() - from.getY())
                                    + (chunk.getBlockState(at.offset(1, 1, 1)).isAir() ? 0 : DIG)
                                    + (isInside(at) ? 0 : BORDER)
                                    + (chunk.getFluidState(new BlockPos(at.getX() + 1, ground - 1, at.getZ() + 1)).isEmpty() ? 0 : LAKE);
                            caves.add(new Cave(at, away));
                        }
                    }
                }
            }
        }
        if (open != null) {
            return found(client.getBiome(open.offset(1, 1, 1)), open, true);
        }
        caves.sort(Comparator.comparingDouble(Cave::away));
        List<BlockPos> best = new ArrayList<>();
        for (Cave cave : caves) {
            if (best.size() < MAX_GOALS && best.stream().allMatch(p -> p.distSqr(cave.at()) >= APART * APART)) {
                best.add(cave.at());
            }
        }
        if (best.isEmpty()) {
            return null;
        }
        Destination.Found first = found(client.getBiome(best.get(0).offset(1, 1, 1)), best.get(0), false);
        return new Destination.Found(first.what(), first.x(), first.z(), best.stream().map(BiomeSearch::cell).toList());
    }

    private boolean isInside(BlockPos at) {
        int x = at.getX() + 1, y = at.getY() + 1, z = at.getZ() + 1;
        return matcher.test(client.getBiome(x - CELL, y, z)) && matcher.test(client.getBiome(x + CELL, y, z))
                && matcher.test(client.getBiome(x, y, z - CELL)) && matcher.test(client.getBiome(x, y, z + CELL));
    }

    /** Runs on a thread of its own. */
    private Destination.Found lookFar() {
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        BiomeSource source = generator.getBiomeSource();
        if (source.possibleBiomes().stream().noneMatch(matcher)) {
            failure = "There is no " + wanted.name() + " in this dimension.";
            return null;
        }
        Pair<BlockPos, Holder<Biome>> result = level.findClosestBiome3d(matcher, from, maxDistance, STEP, STEP_UP);
        if (result == null) {
            failure = "Couldn't find " + wanted.name() + " within " + maxDistance + " blocks.";
            return null;
        }
        RandomState random = level.getChunkSource().randomState();
        NoiseBiomeResolver biomes = source.createCachingResolver(random);
        BlockPos at = edge(biomes, result.getFirst());
        if (level.dimensionType().hasCeiling()) {
            return found(result.getSecond(), at, false);
        }
        for (BlockPos pos : List.of(at, result.getFirst())) {
            int ground = generator.getFirstFreeHeight(pos.getX(), pos.getZ(), Heightmap.Types.WORLD_SURFACE_WG, level, random);
            BlockPos top = pos.atY(ground);
            if (matcher.test(biome(biomes, top))) {
                return found(biome(biomes, top), top.below(SLOPE), true);
            }
        }
        return found(result.getSecond(), result.getFirst(), false);
    }

    /** The search takes big steps, so the biome may well begin closer by. */
    private BlockPos edge(NoiseBiomeResolver biomes, BlockPos to) {
        double dx = from.getX() - to.getX(), dz = from.getZ() - to.getZ(), length = Math.hypot(dx, dz);
        BlockPos edge = to, before = to;
        for (int back = CELL; back < Math.min(length, 2 * STEP); back += CELL) {
            BlockPos pos = new BlockPos((int) Math.round(to.getX() + dx * back / length), to.getY(),
                    (int) Math.round(to.getZ() + dz * back / length));
            if (!matcher.test(biome(biomes, pos))) {
                break;
            }
            before = edge;
            edge = pos;
        }
        // Not right at the border, which the game blurs.
        return before;
    }

    private static Holder<Biome> biome(NoiseBiomeResolver biomes, BlockPos pos) {
        return biomes.getNoiseBiome(QuartPos.fromBlock(pos.getX()), QuartPos.fromBlock(pos.getY()), QuartPos.fromBlock(pos.getZ()));
    }

    /** @param open whether to go to the surface there, or else to exactly this height */
    private Destination.Found found(Holder<Biome> biome, BlockPos at, boolean open) {
        int x = (at.getX() & -CELL) + 1, y = at.getY() & -CELL, z = (at.getZ() & -CELL) + 1;
        Goal goal = open ? Goal.Within.above(x, z, x + 1, z + 1, y) : cell(at);
        return new Destination.Found(biome.unwrapKey().map(key -> key.identifier().toString()).orElse(wanted.name()),
                x, z, List.of(goal));
    }

    /** The middle of a cube, since the borders are ragged. */
    private static Goal cell(BlockPos at) {
        int x = (at.getX() & -CELL) + 1, y = (at.getY() & -CELL) + 1, z = (at.getZ() & -CELL) + 1;
        return new Goal.Within(new Pos(x, y, z), new Pos(x + 1, y + 1, z + 1), false);
    }
}
