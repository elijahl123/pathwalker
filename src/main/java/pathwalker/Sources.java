package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import pathwalker.core.Pos;

/** Where to get the materials for crafting: from blocks that occur in nature and from animals. */
final class Sources {
    /** How much further something seems for each block it is away, and for not being in sight at all. */
    private static final double DISTANCE = 1 / 16.0;
    private static final double OUT_OF_SIGHT = 40;
    private static final double ANIMAL = 12;
    private static final double SHEEP = 8;

    /** How much work it is to get what one of these blocks drops. */
    private static final Map<String, Double> OVERWORLD = new LinkedHashMap<>();
    private static final Map<String, Double> NETHER = new LinkedHashMap<>();
    private static final Map<String, Double> END = Map.of("end_stone", 1.0, "chorus_flower", 8.0);
    private static final Map<Item, EntityType<?>> ANIMALS = Map.of(Items.LEATHER, EntityTypes.COW,
            Items.BEEF, EntityTypes.COW, Items.PORKCHOP, EntityTypes.PIG, Items.MUTTON, EntityTypes.SHEEP,
            Items.CHICKEN, EntityTypes.CHICKEN, Items.FEATHER, EntityTypes.CHICKEN, Items.RABBIT, EntityTypes.RABBIT,
            Items.RABBIT_HIDE, EntityTypes.RABBIT);
    private static final List<String> WOOL = List.of("white_wool", "light_gray_wool", "gray_wool", "black_wool", "brown_wool");
    private static final List<Item> TOOLS = List.of(Items.WOODEN_PICKAXE, Items.STONE_PICKAXE, Items.IRON_PICKAXE,
            Items.DIAMOND_PICKAXE, Items.WOODEN_SHOVEL);

    static {
        add(OVERWORLD, 1, "stone", "deepslate", "dirt", "grass_block", "sand", "red_sand", "gravel", "granite", "diorite",
                "andesite", "tuff", "sandstone", "red_sandstone", "netherrack", "moss_block", "mud");
        add(OVERWORLD, 2, "clay", "snow", "snow_block", "calcite", "dripstone_block", "terracotta", "smooth_basalt");
        add(OVERWORLD, 3, "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip",
                "white_tulip", "pink_tulip", "oxeye_daisy", "cornflower", "lily_of_the_valley", "sunflower", "lilac",
                "rose_bush", "peony", "sugar_cane", "cactus", "bamboo", "pumpkin", "melon", "brown_mushroom", "red_mushroom");
        add(OVERWORLD, 6, "coal_ore", "deepslate_coal_ore", "copper_ore", "deepslate_copper_ore");
        add(OVERWORLD, 10, "iron_ore", "deepslate_iron_ore");
        add(OVERWORLD, 15, "redstone_ore", "deepslate_redstone_ore", "lapis_ore", "deepslate_lapis_ore", "amethyst_cluster");
        add(OVERWORLD, 25, "gold_ore", "deepslate_gold_ore", "obsidian");
        add(OVERWORLD, 60, "diamond_ore", "deepslate_diamond_ore", "emerald_ore", "deepslate_emerald_ore");
        add(NETHER, 1, "netherrack", "soul_sand", "soul_soil", "blackstone", "basalt", "gravel");
        add(NETHER, 3, "crimson_fungus", "warped_fungus", "magma_block");
        add(NETHER, 5, "crimson_stem", "warped_stem", "nether_quartz_ore", "glowstone");
        add(NETHER, 6, "nether_gold_ore");
        add(NETHER, 25, "obsidian");
        add(NETHER, 200, "ancient_debris");
        for (Identifier id : BuiltInRegistries.BLOCK.keySet()) {
            if (id.getNamespace().equals("minecraft") && id.getPath().endsWith("_log") && !id.getPath().startsWith("stripped_")) {
                add(OVERWORLD, 4, id.getPath());
            }
        }
    }

    private static void add(Map<String, Double> map, double cost, String... names) {
        for (String name : names) {
            map.put(name, cost);
        }
    }

    /** All blocks that are worth looking for in nature. */
    static Stream<Block> natural() {
        return Stream.of(OVERWORLD, NETHER, END).flatMap(map -> map.keySet().stream())
                .flatMap(name -> BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).stream());
    }

    private final Map<Item, Set<Block>> blocks = new HashMap<>();
    private final Map<Item, Double> costs = new HashMap<>();
    private final LocalPlayer player;
    private final Waypoints waypoints;
    private final Predicate<Pos> usable;

    /**
     * Looks at what there is around the player.
     *
     * @param unavailable what has been looked for in vain
     * @param usable      which blocks may be mined
     */
    Sources(LocalPlayer player, Config config, Waypoints waypoints, Set<Item> unavailable, Predicate<Pos> usable) {
        this.player = player;
        this.waypoints = waypoints;
        this.usable = usable;
        ResourceKey<Level> dimension = player.level().dimension();
        boolean overworld = dimension == Level.OVERWORLD;
        Map<String, Double> all = overworld ? OVERWORLD : dimension == Level.NETHER ? NETHER : dimension == Level.END ? END : Map.of();
        Map<Block, Double> byBlock = new LinkedHashMap<>();
        if (config.breaking && player.mayBuild()) {
            Predicate<BlockState> isProtected = WorldView.protection(config);
            all.forEach((name, cost) -> BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name))
                    .filter(b -> !isProtected.test(b.defaultBlockState())).ifPresent(b -> byBlock.put(b, cost)));
        }
        Habitats.prepare(Minecraft.getInstance());
        Drops.read(byBlock.keySet());
        long began = System.nanoTime();
        Map<Block, Double> distances = distances(byBlock.keySet());
        if (Lag.DEBUG) {
            System.out.println("BENCH TIME sources " + (System.nanoTime() - began) / 100_000 / 10.0 + " ms");
        }
        byBlock.forEach((block, cost) -> {
            Item item = Drops.of(block);
            if (item == null || unavailable.contains(item)) {
                return;
            }
            blocks.computeIfAbsent(item, i -> new HashSet<>()).add(block);
            // Of what isn't in sight, the kind that grows in a biome close by is the one to go for.
            double away = distances.containsKey(block) ? distances.get(block) * DISTANCE
                    : OUT_OF_SIGHT + Habitats.distance(Minecraft.getInstance(), block) * DISTANCE;
            costs.merge(item, cost + away, Math::min);
        });
        if (overworld) {
            ANIMALS.keySet().stream().filter(i -> !unavailable.contains(i)).forEach(i -> costs.put(i, ANIMAL));
            // White sheep are by far the most common.
            WOOL.stream().map(Sources::item).filter(i -> !unavailable.contains(i))
                    .forEach(i -> costs.put(i, i == item("white_wool") ? SHEEP : 5 * SHEEP));
        }
    }

    private static Item item(String name) {
        return BuiltInRegistries.ITEM.getOptional(Identifier.withDefaultNamespace(name)).orElse(Items.AIR);
    }

    /** A part of the world with logs in it, and how far away it is at least. */
    private record Wood(LevelChunk chunk, int index, Set<Block> kinds, double distance) { }

    /** About how far away the nearest one of each kind is, as far as the loaded chunks go. */
    private Map<Block, Double> distances(Set<Block> wanted) {
        Map<Block, Double> nearest = new HashMap<>();
        List<Wood> woods = new ArrayList<>();
        BlockPos from = player.blockPosition();
        int view = Minecraft.getInstance().options.getEffectiveRenderDistance() + 3;
        for (int dx = -view; dx <= view; dx++) {
            for (int dz = -view; dz <= view; dz++) {
                LevelChunk chunk = ((ClientLevel) player.level()).getChunkSource().getChunkNow(
                        (from.getX() >> 4) + dx, (from.getZ() >> 4) + dz);
                if (chunk == null) {
                    continue;
                }
                LevelChunkSection[] sections = chunk.getSections();
                for (int i = 0; i < sections.length; i++) {
                    int y = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(i)) + 8;
                    double distance = 16 * Math.hypot(dx, dz) + Math.abs(y - from.getY());
                    if (!sections[i].hasOnlyAir()) {
                        Set<Block> logs = new HashSet<>();
                        sections[i].maybeHas(state -> {
                            if (wanted.contains(state.getBlock()) && state.is(BlockTags.LOGS)) {
                                logs.add(state.getBlock());
                            } else if (wanted.contains(state.getBlock())) {
                                nearest.merge(state.getBlock(), distance, Math::min);
                            }
                            // Goes through all kinds of blocks this way.
                            return false;
                        });
                        if (!logs.isEmpty()) {
                            woods.add(new Wood(chunk, i, logs, gap(chunk, y - 8, from)));
                        }
                    }
                }
            }
        }
        // Logs are often part of a house. Only wood that grew counts, and trees can be close together, so this has to be exact.
        woods.sort(Comparator.comparingDouble(Wood::distance));
        for (Wood wood : woods) {
            if (wood.kinds.stream().allMatch(b -> nearest.getOrDefault(b, Double.POSITIVE_INFINITY) <= wood.distance)) {
                continue;
            }
            int baseX = wood.chunk.getPos().getMinBlockX(), baseZ = wood.chunk.getPos().getMinBlockZ();
            int baseY = SectionPos.sectionToBlockCoord(wood.chunk.getSectionYFromSectionIndex(wood.index));
            for (int n = 0; n < 4096; n++) {
                Block block = wood.chunk.getSection(wood.index).getBlockState(n & 15, n >> 8, n >> 4 & 15).getBlock();
                if (!wood.kinds.contains(block)) {
                    continue;
                }
                Pos p = new Pos(baseX + (n & 15), baseY + (n >> 8), baseZ + (n >> 4 & 15));
                double distance = Math.sqrt(from.distSqr(new BlockPos(p.x(), p.y(), p.z())));
                if (distance < nearest.getOrDefault(block, Double.POSITIVE_INFINITY) && usable.test(p)
                        && MiningJob.isOutside(waypoints, p) && Timber.isGrown(player.level(), p)) {
                    nearest.put(block, distance);
                }
            }
        }
        return nearest;
    }

    /** How far away the closest corner of a part of a chunk is. */
    private static double gap(LevelChunk chunk, int bottom, BlockPos from) {
        int x = chunk.getPos().getMinBlockX(), z = chunk.getPos().getMinBlockZ();
        return Math.sqrt(from.distSqr(new BlockPos(Math.clamp(from.getX(), x, x + 15), Math.clamp(from.getY(), bottom, bottom + 15),
                Math.clamp(from.getZ(), z, z + 15))));
    }

    double cost(Item item) {
        return costs.getOrDefault(item, Double.POSITIVE_INFINITY);
    }

    /** The tool to make first for everything, once that has been looked up for use away from the game's thread. */
    private Map<Item, Item> settled;

    /** Looks at the player's tools now, so that nothing has to be asked of the game later. */
    void settle() {
        Map<Item, Item> tools = new HashMap<>();
        for (Item item : blocks.keySet()) {
            Item tool = toolFor(item);
            if (tool != null) {
                tools.put(item, tool);
            }
        }
        settled = tools;
    }

    /** The tool to make first, or null when the player can get this already. */
    Item toolFor(Item item) {
        if (settled != null) {
            return settled.get(item);
        }
        Set<Block> from = blocks.getOrDefault(item, Set.of());
        if (from.isEmpty() || !harvestable(item).isEmpty()) {
            return null;
        }
        for (Item tool : TOOLS) {
            if (from.stream().anyMatch(b -> new ItemStack(tool).isCorrectToolForDrops(b.defaultBlockState()))) {
                return tool;
            }
        }
        return null;
    }

    /** One of these tools that the player could get it with, or null when it takes none or none of them will do. */
    Item toolAmong(Item item, Set<Item> tools) {
        return toolFor(item) == null ? null : tools.stream().filter(tool -> blocks.get(item).stream()
                .anyMatch(b -> new ItemStack(tool).isCorrectToolForDrops(b.defaultBlockState()))).findFirst().orElse(null);
    }

    private Set<Block> harvestable(Item item) {
        Set<Block> from = new HashSet<>(blocks.getOrDefault(item, Set.of()));
        from.removeIf(b -> !Tools.canHarvest(player, b.defaultBlockState(), b.asItem() != item));
        return from;
    }

    /** Whether the player can go and get this right now. */
    boolean isReady(Item item) {
        return toolFor(item) == null;
    }

    /**
     * Gets an item until the player carries this many.
     *
     * @param usable which blocks may be mined
     * @param then   called at the end, with the reason if there is not enough or else null
     */
    Job gather(Walker walker, Config config, Waypoints waypoints, Item item, int amount,
               Predicate<Pos> usable, Consumer<String> then) {
        String name = Recipes.name(item);
        Set<Block> from = harvestable(item);
        if (from.isEmpty()) {
            return WOOL.stream().anyMatch(n -> item(n) == item)
                    ? new SheepJob(walker, config, waypoints, item, amount, then)
                    : new AnimalJob(walker, config, waypoints, ANIMALS.get(item), item, amount, then);
        }
        Level level = player.level();
        boolean isWood = from.stream().allMatch(b -> b.defaultBlockState().is(BlockTags.LOGS));
        return new MiningJob(walker, config, waypoints, name, from, Set.of(item),
                p -> usable.test(p) && (!isWood || Timber.isGrown(level, p)), amount, then);
    }
}
