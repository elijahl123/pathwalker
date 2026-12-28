package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import pathwalker.core.Spiral;

/**
 * Knows in which biomes blocks occur, such as dark oak in a dark forest, and where the nearest of those biomes are. In
 * single player the world's seed tells that without generating any land.
 */
final class Habitats {
    /** @param rich   where there is plenty of it
     *  @param sparse where there is some, but it may take a while to find */
    record Habitat(Set<String> rich, Set<String> sparse) { }

    private static final Map<Block, Habitat> ALL = new HashMap<>();

    static {
        // From the game's own files: which biomes have a feature that places the block, or a ground made of it.
        String taigas = "taiga snowy_taiga old_growth_pine_taiga old_growth_spruce_taiga";
        String birches = "birch_forest old_growth_birch_forest";
        String forests = "forest flower_forest dark_forest " + birches;
        String windy = "windswept_forest windswept_hills windswept_gravelly_hills";
        String jungles = "jungle bamboo_jungle sparse_jungle";
        String badlands = "badlands eroded_badlands wooded_badlands";
        String snowy = "snowy_plains ice_spikes snowy_slopes grove";
        add("forest flower_forest dark_forest wooded_badlands windswept_forest swamp",
                "plains sunflower_plains jungle bamboo_jungle sparse_jungle meadow savanna savanna_plateau river windswept_hills windswept_savanna",
                "oak_log", "oak_leaves");
        add("forest flower_forest " + birches, "dark_forest meadow", "birch_log", "birch_leaves");
        add(taigas + " grove windswept_forest", "dappled_forest windswept_hills windswept_gravelly_hills snowy_plains ice_spikes", "spruce_log", "spruce_leaves");
        add("jungle bamboo_jungle", "sparse_jungle", "jungle_log", "jungle_leaves", "bamboo", "melon", "cocoa");
        add("savanna savanna_plateau windswept_savanna", "", "acacia_log", "acacia_leaves");
        add("dark_forest", "", "dark_oak_log", "dark_oak_leaves");
        add("pale_garden", "", "pale_oak_log", "pale_oak_leaves", "pale_moss_block", "pale_moss_carpet", "pale_hanging_moss", "closed_eyeblossom", "open_eyeblossom", "creaking_heart");
        add("cherry_grove", "", "cherry_log", "cherry_leaves", "pink_petals");
        add("mangrove_swamp", "", "mangrove_log", "mangrove_leaves", "mangrove_roots", "muddy_mangrove_roots", "mud");
        add("dappled_forest", "", "poplar_log");
        add("dark_forest mushroom_fields", "", "brown_mushroom_block", "red_mushroom_block", "mushroom_stem");
        add("mushroom_fields", "", "mycelium");

        add("flower_forest plains sunflower_plains", "meadow", "azure_bluet", "oxeye_daisy", "cornflower");
        add("flower_forest", "plains sunflower_plains", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip");
        add("flower_forest", "meadow", "allium");
        add("swamp", "", "blue_orchid");
        add("swamp mangrove_swamp", "", "lily_pad");
        add("sunflower_plains", "", "sunflower");
        add(forests, "", "lilac", "rose_bush", "peony", "lily_of_the_valley");
        add("meadow " + birches, "", "wildflowers");
        add(taigas, "", "sweet_berry_bush", "large_fern");
        add(taigas, jungles, "fern");
        add("desert", badlands, "cactus");
        add("desert " + badlands, "swamp mangrove_swamp old_growth_pine_taiga old_growth_spruce_taiga", "dead_bush");
        add(jungles, "swamp", "vine");

        add(badlands, "", "red_sand", "red_sandstone", "terracotta", "white_terracotta", "orange_terracotta", "yellow_terracotta",
                "brown_terracotta", "red_terracotta", "light_gray_terracotta");
        add("desert", "", "sandstone");
        add("old_growth_pine_taiga old_growth_spruce_taiga", "bamboo_jungle", "podzol", "mossy_cobblestone");
        add(snowy + " snowy_taiga jagged_peaks frozen_peaks", "snowy_beach frozen_river", "snow");
        add("snowy_slopes grove jagged_peaks", "ice_spikes frozen_peaks", "snow_block");
        add("snowy_slopes grove", "", "powder_snow");
        add("ice_spikes frozen_peaks", "frozen_ocean deep_frozen_ocean", "packed_ice");
        add("frozen_ocean deep_frozen_ocean", "", "blue_ice");
        add("frozen_river frozen_ocean", "snowy_plains snowy_taiga", "ice");
        add("stony_peaks", "", "calcite");
        add("jagged_peaks frozen_peaks stony_peaks snowy_slopes grove meadow cherry_grove " + windy, "", "emerald_ore", "deepslate_emerald_ore");
        add("warm_ocean", "", "sea_pickle", "tube_coral_block", "brain_coral_block", "bubble_coral_block", "fire_coral_block", "horn_coral_block");
        add("ocean deep_ocean cold_ocean deep_cold_ocean lukewarm_ocean deep_lukewarm_ocean", "", "kelp", "kelp_plant");

        add("lush_caves", "", "moss_block", "moss_carpet", "azalea", "flowering_azalea", "spore_blossom", "big_dripleaf", "small_dripleaf", "rooted_dirt");
        add("dripstone_caves", "", "dripstone_block", "pointed_dripstone");
        add("deep_dark", "", "sculk", "sculk_vein", "sculk_catalyst", "sculk_sensor", "sculk_shrieker");
        add("sulfur_caves", "", "sulfur", "potent_sulfur", "sulfur_spike");

        add("crimson_forest", "", "crimson_stem", "crimson_fungus", "crimson_nylium", "crimson_roots", "nether_wart_block", "weeping_vines");
        add("warped_forest", "", "warped_stem", "warped_fungus", "warped_nylium", "warped_roots", "warped_wart_block", "twisting_vines", "nether_sprouts");
        add("crimson_forest warped_forest", "", "shroomlight");
        add("soul_sand_valley", "nether_wastes", "soul_sand");
        add("soul_sand_valley", "", "soul_soil", "bone_block");
        add("basalt_deltas", "soul_sand_valley", "basalt");
    }

    private static void add(String rich, String sparse, String... blocks) {
        Habitat habitat = new Habitat(split(rich), split(sparse));
        for (String name : blocks) {
            BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).ifPresent(b -> ALL.put(b, habitat));
        }
    }

    private static Set<String> split(String names) {
        return names.isEmpty() ? Set.of() : Set.of(names.split(" "));
    }

    private Habitats() { }

    static Map<Block, Habitat> all() {
        return ALL;
    }

    /** Where this occurs, or null when that can be anywhere. */
    static Habitat of(Block block) {
        return ALL.get(block);
    }

    /** Where any of these blocks occur, or null when at least one of them can be anywhere. */
    static Habitat of(Predicate<BlockState> matcher) {
        Set<String> rich = new HashSet<>(), sparse = new HashSet<>();
        ALL.forEach((block, habitat) -> {
            if (matcher.test(block.defaultBlockState())) {
                rich.addAll(habitat.rich);
                sparse.addAll(habitat.sparse);
            }
        });
        if (rich.isEmpty() || Sources.natural().anyMatch(b -> !ALL.containsKey(b) && matcher.test(b.defaultBlockState()))) {
            return null;
        }
        sparse.removeAll(rich);
        return new Habitat(rich, sparse);
    }

    /** Such as "dark forest". */
    static String name(String biome) {
        return biome.replace('_', ' ');
    }

    /** Such as "dark forest, mushroom fields". */
    static String names(Habitat habitat) {
        return habitat.rich.stream().sorted().map(Habitats::name).collect(Collectors.joining(", "));
    }

    // Where the biomes are

    /** Up to here every patch counts, as for the game's own command. Further out only larger ones are found. */
    private static final int CLOSE = 6400;
    static final int MAX_DISTANCE = 20_000;
    private static final int STEP = 32;
    private static final int WIDE_STEP = 96;
    /** High enough to be above any ground, where only the biomes of the surface are. */
    private static final int[] SURFACE = {200};
    private static final int[] UNDERGROUND = {0, -40};
    private static final int[] BOTH = {200, 0, -40};
    private static final Set<String> CAVES = Set.of("lush_caves", "dripstone_caves", "deep_dark", "sulfur_caves", "ice_caves");
    /** A place where there is little of something has to be this much closer than one with plenty of it. */
    private static final int SCARCE = 300;
    /** Places closer together than this are likely in the same patch, or there is little hope for the second one if there was nothing at the first. */
    private static final int APART = 192;
    private static final int MAX_PLACES = 6;

    /** A place in one of the biomes. */
    record Place(String biome, int x, int z) {
        double away(BlockPos from) {
            return Math.hypot(x - from.getX(), z - from.getZ());
        }
    }

    private interface Visitor {
        void visit(String biome, int x, int z);
    }

    /**
     * Goes through the biomes around a place, ring by ring. Runs on a thread of its own.
     *
     * @param inner how close by to begin
     */
    private static void survey(ServerLevel level, BlockPos from, int inner, int radius, int step, int[] heights, Visitor visitor, BooleanSupplier isDone) {
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        NoiseBiomeResolver biomes = source.createUncachedResolver(level.getChunkSource().randomState());
        // The biomes of the Nether are the same at any height.
        int[] at = level.dimensionType().hasCeiling() ? new int[] {level.getSeaLevel()} : heights;
        Spiral spiral = new Spiral();
        while (spiral.ring() * step <= radius && !isDone.getAsBoolean()) {
            int x = from.getX() + spiral.x() * step, z = from.getZ() + spiral.z() * step;
            spiral.advance();
            double away = Math.hypot(x - from.getX(), z - from.getZ());
            if (away < inner || away > radius || !level.getWorldBorder().isWithinBounds(new BlockPos(x, 0, z))) {
                continue;
            }
            for (int y : at) {
                biomes.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z)).unwrapKey()
                        .filter(key -> key.identifier().getNamespace().equals("minecraft"))
                        .ifPresent(key -> visitor.visit(key.identifier().getPath(), x, z));
            }
        }
    }

    private static ServerLevel level(Minecraft client) {
        IntegratedServer server = client.getSingleplayerServer();
        return server == null ? null : server.getLevel(client.level.dimension());
    }

    /** Looks for the nearest places where something occurs, outside the part of the world that is loaded. */
    static final class Finder {
        private final BlockPos from;
        private final CompletableFuture<List<Place>> search;
        private volatile boolean cancelled;

        private Finder(ServerLevel level, Habitat habitat, BlockPos from, int nearest, int range) {
            this.from = from;
            int radius = range > 0 ? Math.min(range, MAX_DISTANCE) : MAX_DISTANCE;
            search = CompletableFuture.supplyAsync(() -> look(level, habitat, nearest, radius), Util.backgroundExecutor()).exceptionally(e -> {
                PathwalkerClient.LOGGER.error("Could not look for {}", habitat, e);
                return List.of();
            });
        }

        /** Null when there is no telling where the biomes are, since this is not a single player world. */
        static Finder create(Minecraft client, Habitat habitat, int range) {
            ServerLevel level = level(client);
            int view = 16 * client.options.getEffectiveRenderDistance();
            return level == null ? null : new Finder(level, habitat, client.player.blockPosition(), view, range);
        }

        private List<Place> look(ServerLevel level, Habitat habitat, int nearest, int radius) {
            long began = System.nanoTime();
            List<Place> all = new ArrayList<>();
            double[] enough = {Double.POSITIVE_INFINITY};
            int[] farthest = {0};
            int[] heights = habitat.rich.stream().noneMatch(CAVES::contains) ? SURFACE : CAVES.containsAll(habitat.rich) ? UNDERGROUND : BOTH;
            Visitor visitor = (biome, x, z) -> {
                Place place = new Place(biome, x, z);
                farthest[0] = Math.max(Math.abs(x - from.getX()), Math.abs(z - from.getZ()));
                boolean rich = habitat.rich.contains(biome);
                if ((rich || habitat.sparse.contains(biome)) && place.away(from) >= nearest) {
                    all.add(place);
                    if (rich) {
                        // Some more, in case that there is nothing at the first one after all.
                        enough[0] = Math.min(enough[0], place.away(from) * 1.5 + SCARCE);
                    }
                }
            };
            BooleanSupplier isDone = () -> cancelled || farthest[0] > enough[0];
            survey(level, from, 0, Math.min(CLOSE, radius), STEP, heights, visitor, isDone);
            if (all.isEmpty() && radius > CLOSE) {
                survey(level, from, CLOSE, radius, WIDE_STEP, heights, visitor, isDone);
            }
            all.sort(Comparator.comparingDouble(p -> p.away(from) + (habitat.rich.contains(p.biome) ? 0 : SCARCE)));
            List<Place> best = new ArrayList<>();
            for (Place place : all) {
                if (best.size() < MAX_PLACES && best.stream().allMatch(b -> Math.hypot(b.x - place.x, b.z - place.z) >= APART)) {
                    best.add(place);
                }
            }
            PathwalkerClient.LOGGER.info("Looked for {} up to {} blocks out in {} ms: {}", habitat.rich, farthest[0],
                    (System.nanoTime() - began) / 1_000_000, best);
            return best;
        }

        BlockPos from() {
            return from;
        }

        boolean isDone() {
            return SearchTask.await(search);
        }

        /** The best one first. */
        List<Place> places() {
            return search.join();
        }

        void cancel() {
            cancelled = true;
        }
    }

    // How far away each biome is, for choosing between materials

    private static final int AROUND = 1500;
    /** After going this far, what was found out is not good enough any more. */
    private static final int MOVED = 400;
    private static ServerLevel surveyed;
    private static BlockPos center;
    private static CompletableFuture<Map<String, List<Place>>> around;

    /** Finds out which biomes are around the player, unless that is known. True once it is, or when it can't be found out. */
    static boolean prepare(Minecraft client) {
        ServerLevel level = level(client);
        if (level == null) {
            around = null;
            surveyed = null;
            return true;
        }
        BlockPos from = client.player.blockPosition();
        if (around == null || surveyed != level || Math.hypot(center.getX() - from.getX(), center.getZ() - from.getZ()) > MOVED) {
            surveyed = level;
            center = from;
            around = CompletableFuture.supplyAsync(() -> {
                Map<String, List<Place>> found = new HashMap<>();
                survey(level, from, 0, AROUND, STEP, BOTH, (biome, x, z) -> found.computeIfAbsent(biome, b -> new ArrayList<>()).add(new Place(biome, x, z)), () -> false);
                return found;
            }, Util.backgroundExecutor()).exceptionally(e -> {
                PathwalkerClient.LOGGER.error("Could not find out which biomes are nearby", e);
                return Map.of();
            });
        }
        return SearchTask.await(around);
    }

    /**
     * About how far it is to where these blocks occur, or 0 when that can be anywhere or isn't known. The furthest it can
     * be if there is none nearby.
     */
    static double distance(Minecraft client, Block block) {
        Habitat habitat = of(block);
        if (habitat == null || around == null || !around.isDone() || surveyed != level(client)) {
            return 0;
        }
        BlockPos from = client.player.blockPosition();
        double rich = nearest(habitat.rich, from), sparse = nearest(habitat.sparse, from);
        return Math.min(2 * AROUND, Math.min(rich, sparse + SCARCE));
    }

    private static double nearest(Set<String> biomes, BlockPos from) {
        Map<String, List<Place>> known = around.join();
        return biomes.stream().flatMap(b -> known.getOrDefault(b, List.of()).stream()).mapToDouble(p -> p.away(from)).min()
                .orElse(Double.POSITIVE_INFINITY);
    }
}
