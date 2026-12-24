package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep.Decoration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/**
 * Finds the nearest structure in single player. The game's own server works out from the world's seed where each kind
 * may be, without generating the land there. It is asked for a little at a time, so that the game keeps running.
 */
final class StructureSearch implements Destination.Finder {
    /** As far as the game's own command looks, in cells of the grid that a kind of structure is spread over. */
    private static final int MAX_RINGS = 100;
    /** Time to use up in one go. A tick of the server takes 50 milliseconds. */
    private static final long SLICE = 15_000_000;
    private static final int MAX_GOALS = 6;
    /** How close to a structure at the surface counts as being there. */
    private static final int BESIDE = 2;
    /** The ground can be this much lower than a structure. */
    private static final int SLOPE = 4;
    private static final Set<Decoration> BURIED = EnumSet.of(Decoration.UNDERGROUND_STRUCTURES, Decoration.STRONGHOLDS,
            Decoration.UNDERGROUND_DECORATION);

    /** Places where a structure may be, from near to far. */
    private static final class Grid {
        final Set<Holder<Structure>> structures = new LinkedHashSet<>();
        final RandomSpreadStructurePlacement placement;
        int ring;

        Grid(RandomSpreadStructurePlacement placement) {
            this.placement = placement;
        }

        /** Nothing in the rings that are left is closer than this. */
        double reach() {
            return ring > MAX_RINGS ? Double.POSITIVE_INFINITY : Math.max(0, ring - 1) * placement.spacing() * 16.0;
        }
    }

    private record Candidate(ChunkPos chunk, StructurePlacement placement, Set<Holder<Structure>> structures, double away) { }

    private final ServerLevel level;
    private final Kinds<Structure> wanted;
    private final BlockPos from;
    private final List<Grid> grids = new ArrayList<>();
    private final List<Candidate> candidates = new ArrayList<>();
    private boolean prepared;
    private volatile Destination.Found found;
    private volatile String failure;
    private volatile int distance;
    private volatile boolean busy;
    private volatile boolean done;

    private StructureSearch(ServerLevel level, Kinds<Structure> wanted, BlockPos from) {
        this.level = level;
        this.wanted = wanted;
        this.from = from;
    }

    /** Only for single player. */
    static StructureSearch create(Minecraft client, Kinds<Structure> wanted) {
        return new StructureSearch(client.getSingleplayerServer().getLevel(client.level.dimension()), wanted,
                client.player.blockPosition());
    }

    public boolean advance() {
        if (!done && !busy) {
            busy = true;
            level.getServer().execute(this::slice);
        }
        return !done;
    }

    public Destination.Found found() {
        return found;
    }

    public int distance() {
        return distance;
    }

    public String failure() {
        return failure;
    }

    public void cancel() {
        done = true;
    }

    /** Runs on the server's thread. */
    private void slice() {
        try {
            if (!prepared) {
                prepared = true;
                prepare();
            }
            long end = System.nanoTime() + SLICE;
            while (!done && System.nanoTime() < end) {
                step();
            }
        } catch (RuntimeException e) {
            PathwalkerClient.LOGGER.error("Could not look for {}", wanted.name(), e);
            failure = "Something went wrong while looking for " + wanted.name() + ". The game's log says more.";
            found = null;
            done = true;
        } finally {
            busy = false;
        }
    }

    private void prepare() {
        if (!level.getServer().getWorldGenSettings().options().generateStructures()) {
            failure = "This world was made without structures.";
            done = true;
            return;
        }
        ChunkGeneratorStructureState state = level.getChunkSource().getGeneratorState();
        Map<StructurePlacement, Grid> spread = new LinkedHashMap<>();
        Map<ConcentricRingsStructurePlacement, Set<Holder<Structure>>> rings = new LinkedHashMap<>();
        for (Holder<Structure> structure : wanted.set()) {
            for (StructurePlacement placement : state.getPlacementsForStructure(structure)) {
                if (placement instanceof RandomSpreadStructurePlacement random) {
                    spread.computeIfAbsent(random, p -> new Grid(random)).structures.add(structure);
                } else if (placement instanceof ConcentricRingsStructurePlacement ring) {
                    rings.computeIfAbsent(ring, p -> new LinkedHashSet<>()).add(structure);
                }
            }
        }
        grids.addAll(spread.values());
        rings.forEach((placement, structures) -> {
            List<ChunkPos> positions = state.getRingPositionsFor(placement);
            if (positions != null) {
                positions.forEach(chunk -> add(chunk, placement, structures));
            }
        });
        if (grids.isEmpty() && candidates.isEmpty()) {
            failure = "There is no " + wanted.name() + " in this dimension.";
            done = true;
        }
    }

    private void add(ChunkPos chunk, StructurePlacement placement, Set<Holder<Structure>> structures) {
        if (level.getWorldBorder().isWithinBounds(chunk)) {
            candidates.add(new Candidate(chunk, placement, structures, away(placement.getLocatePos(chunk))));
        }
    }

    private double away(BlockPos pos) {
        return Math.hypot(pos.getX() - from.getX(), pos.getZ() - from.getZ());
    }

    /** Looks at the nearest candidate, once it is certain that there is none nearer. */
    private void step() {
        Grid next = grids.stream().min(Comparator.comparingDouble(Grid::reach)).orElse(null);
        double reach = next == null ? Double.POSITIVE_INFINITY : next.reach();
        Candidate nearest = candidates.stream().min(Comparator.comparingDouble(Candidate::away)).orElse(null);
        if (nearest != null && nearest.away() <= reach) {
            candidates.remove(nearest);
            distance = (int) nearest.away();
            check(nearest);
        } else if (reach < Double.POSITIVE_INFINITY) {
            expand(next);
        } else {
            done = true;
        }
    }

    private void expand(Grid grid) {
        int ring = grid.ring++;
        int spacing = grid.placement.spacing();
        long seed = level.getChunkSource().getGeneratorState().getLevelSeed();
        for (int x = -ring; x <= ring; x++) {
            for (int z = -ring; z <= ring; z += Math.abs(x) == ring || ring == 0 ? 1 : 2 * ring) {
                add(grid.placement.getPotentialStructureChunk(seed, (from.getX() >> 4) + x * spacing,
                        (from.getZ() >> 4) + z * spacing), grid.placement, grid.structures);
            }
        }
    }

    private void check(Candidate candidate) {
        for (Holder<Structure> structure : candidate.structures()) {
            ChunkPos pos = candidate.chunk();
            if (level.structureManager().checkStructurePresence(pos, structure.value(), candidate.placement(), false)
                    == StructureCheckResult.START_NOT_PRESENT) {
                continue;
            }
            StructureStart start = level.structureManager().getStartForStructure(structure.value(),
                    level.getChunk(pos.x(), pos.z(), ChunkStatus.STRUCTURE_STARTS));
            if (start != null && !start.getPieces().isEmpty()) {
                found = describe(structure, start);
                done = true;
                return;
            }
        }
    }

    private Destination.Found describe(Holder<Structure> structure, StructureStart start) {
        String what = structure.unwrapKey().map(key -> key.identifier().toString()).orElse(wanted.name());
        List<BoundingBox> pieces = start.getPieces().stream().map(StructurePiece::getBoundingBox).toList();
        boolean jigsaw = structure.value() instanceof JigsawStructure;
        // Digging for buried treasure is left to the player, since its depth isn't known yet.
        boolean inside = !(structure.value() instanceof BuriedTreasureStructure)
                && (BURIED.contains(structure.value().step()) || structure.value().terrainAdaptation() == TerrainAdjustment.BURY
                || level.dimensionType().hasCeiling());
        if (!inside) {
            // The middle of a village is the piece it began with. Anything else is a single building.
            BoundingBox box = jigsaw ? pieces.get(0) : start.getBoundingBox();
            // Other kinds only settle on the ground when the land there is generated.
            int floor = (jigsaw ? box.minY() : Math.min(box.minY(), level.getSeaLevel())) - SLOPE;
            return new Destination.Found(what, box.getCenter().getX(), box.getCenter().getZ(), List.of(Goal.Within.above(
                    box.minX() - BESIDE, box.minZ() - BESIDE, box.maxX() + BESIDE, box.maxZ() + BESIDE, floor)));
        }
        List<BoundingBox> rooms = pieces.stream().filter(b -> Math.min(b.getXSpan(), b.getZSpan()) >= 3 && b.getYSpan() >= 3).toList();
        Stream<BoundingBox> nearest = (rooms.isEmpty() ? pieces : rooms).stream()
                .sorted(Comparator.comparingDouble(b -> away(b.getCenter()))).limit(MAX_GOALS);
        List<Goal> goals = nearest.map(StructureSearch::room).toList();
        Pos first = ((Goal.Within) goals.get(0)).min();
        return new Destination.Found(what, first.x(), first.z(), goals);
    }

    /** Between the walls, and not on top of the ceiling. */
    private static Goal room(BoundingBox box) {
        int x = box.getXSpan() >= 5 ? 1 : 0, z = box.getZSpan() >= 5 ? 1 : 0;
        return new Goal.Within(new Pos(box.minX() + x, box.minY(), box.minZ() + z),
                new Pos(box.maxX() - x, Math.max(box.minY(), box.maxY() - 2), box.maxZ() - z), false);
    }
}
