package pathwalker;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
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

    private final Map<Item, Set<Block>> blocks = new HashMap<>();
    private final Map<Item, Double> costs = new HashMap<>();
    private final LocalPlayer player;

    /**
     * Looks at what there is around the player.
     *
     * @param unavailable what has been looked for in vain
     */
    Sources(LocalPlayer player, Config config, Set<Item> unavailable) {
        this.player = player;
        ResourceKey<Level> dimension = player.level().dimension();
        boolean overworld = dimension == Level.OVERWORLD;
        Map<String, Double> all = overworld ? OVERWORLD : dimension == Level.NETHER ? NETHER : dimension == Level.END ? END : Map.of();
        Map<Block, Double> byBlock = new LinkedHashMap<>();
        if (config.breaking && player.mayBuild()) {
            Predicate<BlockState> isProtected = WorldView.protection(config);
            all.forEach((name, cost) -> BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name))
                    .filter(b -> !isProtected.test(b.defaultBlockState())).ifPresent(b -> byBlock.put(b, cost)));
        }
        Drops.read(byBlock.keySet());
        Map<Block, Double> distances = distances(byBlock.keySet());
        byBlock.forEach((block, cost) -> {
            Item item = Drops.of(block);
            if (item == null || unavailable.contains(item)) {
                return;
            }
            blocks.computeIfAbsent(item, i -> new HashSet<>()).add(block);
            double away = distances.containsKey(block) ? distances.get(block) * DISTANCE : OUT_OF_SIGHT;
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

    /** About how far away the nearest one of each kind is, as far as the loaded chunks go. */
    private Map<Block, Double> distances(Set<Block> wanted) {
        Map<Block, Double> nearest = new HashMap<>();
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
                        sections[i].maybeHas(state -> {
                            if (wanted.contains(state.getBlock())) {
                                nearest.merge(state.getBlock(), distance, Math::min);
                            }
                            // Goes through all kinds of blocks this way.
                            return false;
                        });
                    }
                }
            }
        }
        return nearest;
    }

    double cost(Item item) {
        return costs.getOrDefault(item, Double.POSITIVE_INFINITY);
    }

    /** The tool to make first, or null when the player can get this already. */
    Item toolFor(Item item) {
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
                p -> usable.test(p) && (!isWood || CraftingJob.isTree(level, p)), amount, then);
    }
}
