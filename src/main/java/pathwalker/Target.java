package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import pathwalker.core.Goal;
import pathwalker.core.Path;
import pathwalker.core.Pos;
import pathwalker.core.Spiral;

/** What the player asked to go to. */
interface Target {
    String name();

    /** The goal to search for now, or null when nothing in range matches. */
    Goal locate(LocalPlayer player);

    /** Called when the current goal cannot be reached. True when there is another candidate to try. */
    default boolean skip() {
        return false;
    }

    /**
     * Called every tick while {@link #locate} finds nothing. True for as long as it is still worth waiting, because
     * the target is being looked for further away.
     */
    default boolean lookFurther(Minecraft client) {
        return false;
    }

    /** What to tell the player while looking further away. */
    default String progress() {
        return "";
    }

    /** Why nothing was found, or null when there is nothing special to say about it. */
    default String failure() {
        return null;
    }

    /** True when the target has changed so much that the path should be planned again. */
    default boolean moved(LocalPlayer player) {
        return false;
    }

    /** Called when the journey ends for any reason. */
    default void close() { }

    /** Blocks that belong to the target and must not be dug through. */
    default Predicate<BlockState> keep() {
        return state -> false;
    }

    /** How many positions to search at most before giving the target up, or 0 to go on as far as possible. */
    default int limit() {
        return 0;
    }

    /** Whether to go round monsters on the way. */
    default boolean isWary() {
        return limit() == 0;
    }

    /** Whether to stay at the end of the way for a moment, until something there has happened. */
    default boolean isWaiting(LocalPlayer player) {
        return false;
    }

    /** Whether getting there is worth using up blocks. */
    default boolean mayPlace() {
        return limit() == 0;
    }

    /** Where to look on arrival, or null. */
    default Vec3 lookAt(LocalPlayer player) {
        return null;
    }

    /** The box to mark on screen as the destination, or null. */
    AABB marker(LocalPlayer player, Path path);

    record Place(String name, Goal goal) implements Target {
        public Goal locate(LocalPlayer player) {
            return goal;
        }

        public AABB marker(LocalPlayer player, Path path) {
            Pos p = goal instanceof Goal.At at ? at.target() : path.complete() ? path.end() : null;
            return p == null ? null : new AABB(new BlockPos(p.x(), p.y(), p.z()));
        }
    }

    /** Whichever of these places is quickest to get to, all of them close by. */
    record Spot(String name, Goal goal) implements Target {
        public Goal locate(LocalPlayer player) {
            return goal;
        }

        public int limit() {
            return 8_000;
        }

        public AABB marker(LocalPlayer player, Path path) {
            Pos p = path.end();
            return new AABB(new BlockPos(p.x(), p.y(), p.z()));
        }
    }

    /** Like a spot, but worth putting up blocks for to get there. */
    record Perch(String name, Goal goal) implements Target {
        public Goal locate(LocalPlayer player) {
            return goal;
        }

        public int limit() {
            return 30_000;
        }

        public boolean mayPlace() {
            return true;
        }

        public AABB marker(LocalPlayer player, Path path) {
            Pos p = path.end();
            return new AABB(new BlockPos(p.x(), p.y(), p.z()));
        }
    }

    final class Block implements Target {
        private static final int MAX_CANDIDATES = 64;
        private static final int MAX_SKIPS = 8;
        private static final int CHECK_TICKS = 20;
        private static final int LOOK_TICKS = 40;
        private static final int MUCH_NEARER = 8;
        /** The feet can be this far below a block that is broken from right under it. */
        private static final int MAX_DEPTH = 5;
        private static final int MAX_AVOID = 12;
        /** How many chunks around a place in the right biome to look at. */
        private static final int PLACE_RINGS = 6;
        /** This far from where the biomes were looked for, others may be nearer. */
        private static final int SEARCHED_FROM = 128;
        private final String name;
        private final Predicate<BlockState> matcher;
        private final Predicate<Pos> usable;
        private final int range;
        /** Whether to break them on the way as well, since there are plenty. */
        private boolean plenty;
        private Predicate<BlockState> spared = state -> false;
        private boolean fromAbove;
        private final Set<Pos> unreachable = new HashSet<>();
        /** Those of them that there was no way to, the nearest first. */
        private final Set<Pos> skipped = new LinkedHashSet<>();
        /** Matches outside the loaded area. */
        private final List<Pos> far = new ArrayList<>();
        private List<Pos> found = List.of();
        /** The blocks to go for before any others. */
        private List<Pos> group = List.of();
        /** Whether they are so close by that a long search for a way isn't worth it. */
        private boolean near;
        private boolean grouped;
        private int limit;
        /** Places from which nothing of the group could be broken. */
        private final Set<Pos> avoid = new HashSet<>();
        /** Places in water, from which breaking the group would take too long. */
        private Set<Pos> wet = Set.of();
        private SeedSearch seedSearch;
        /** The biomes that have it, or null when that isn't known, and whether to look all around the player instead. */
        private Habitats.Habitat habitat;
        private boolean everywhere;
        private Habitats.Finder finder;
        private int nextPlace;
        /** Where the search goes on now, or null when it is around the player. */
        private Habitats.Place place;
        /** Whether the player knows where the journey goes. */
        private boolean told;
        private boolean local;
        private boolean looking;
        private int skips;
        private int ticks;

        /**
         * @param usable which positions count
         * @param range  how far to look in blocks, or 0 for no limit
         */
        Block(String name, Predicate<BlockState> matcher, Predicate<Pos> usable, int range) {
            this.usable = usable;
            this.name = name;
            this.matcher = matcher;
            this.range = range;
        }

        public String name() {
            return name;
        }

        /** Whether they can be broken from the edge next to them as well, since they are in the open. */
        void breakFromAbove() {
            fromAbove = true;
        }

        /** Gives those that there was no way to another chance. The one that was the nearest, or null when there are none. */
        Pos reconsider() {
            if (skipped.isEmpty()) {
                return null;
            }
            Pos first = skipped.iterator().next();
            unreachable.removeAll(skipped);
            skipped.clear();
            skips = 0;
            return first;
        }

        /** Whether the way may lead through them instead of around them. */
        void breakOnTheWay(boolean plenty) {
            this.plenty = plenty;
        }

        /** What the way never leads through, whatever else it may break. */
        void spare(Predicate<BlockState> spared) {
            this.spared = spared;
        }

        boolean breaksOnTheWay() {
            return plenty;
        }

        public Predicate<BlockState> keep() {
            return plenty ? spared : matcher.or(spared);
        }

        public Goal locate(LocalPlayer player) {
            if (looking) {
                return null;
            }
            BlockPos from = player.blockPosition();
            found = nearest(group.stream().filter(p -> !unreachable.contains(p) && !isGone(player, p)).toList(), from);
            grouped = near && !found.isEmpty();
            if (!found.isEmpty()) {
                return touching(player);
            }
            found = dry(player, MAX_CANDIDATES, true);
            if (found.isEmpty()) {
                found = nearest(findLoaded((ClientLevel) player.level(), from, false), from);
            }
            if (found.isEmpty()) {
                far.removeIf(p -> unreachable.contains(p) || !usable.test(p) || isGone(player, p));
                found = nearest(far, from);
            }
            return found.isEmpty() ? null : touching(player);
        }

        /**
         * Whether a block borders on water that is over the player's head. From there, breaking it takes many times as long
         * and the player has to come up for air, and from a dry side it lets the water in.
         */
        static boolean isSunken(LocalPlayer player, Pos p) {
            LevelChunk chunk = player.level().getChunkSource().getChunkNow(p.x() >> 4, p.z() >> 4);
            if (chunk == null) {
                return false;
            }
            for (Direction d : Direction.values()) {
                BlockPos beside = new BlockPos(p.x() + d.getStepX(), p.y() + d.getStepY(), p.z() + d.getStepZ());
                if (d != Direction.DOWN && isWater(player.level().getBlockState(beside)) && isWater(player.level().getBlockState(beside.above()))) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isWater(BlockState state) {
            return state.getFluidState().is(FluidTags.WATER);
        }

        /** How far from dry land something may be to dig for it from there, and for how long to remember where that is. */
        private static final int TUNNEL = 8;
        private static final int SHORE_TICKS = 100;
        /** Digging down from the surface begins this far below it at most. Deeper than that, the player is in a cave. */
        private static final int OUTSIDE = 12;
        private Shores shores;
        private long mapped;
        private BlockPos mappedAt;

        /** Where there is land, or null when that makes no difference because the player is below the ground. */
        Shores shores(LocalPlayer player) {
            ClientLevel level = (ClientLevel) player.level();
            Pos feet = Walker.feet(player);
            if (level.dimensionType().hasCeiling() || !Shores.isInOpenWater(level, feet)
                    && feet.y() < new Terrain.Live(level).surface(feet.x(), feet.z()) - OUTSIDE) {
                return null;
            }
            long now = level.getGameTime();
            if (shores == null || now - mapped > SHORE_TICKS || now < mapped || !mappedAt.closerThan(player.blockPosition(), 32)) {
                shores = new Shores(level, player.blockPosition());
                mapped = now;
                mappedAt = player.blockPosition();
            }
            return shores;
        }

        /** Whether the player can get at a block without going under water. */
        private static boolean isDry(LocalPlayer player, Shores shores, Pos p) {
            return (shores == null || shores.away(p.x(), p.z()) <= TUNNEL) && !isSunken(player, p);
        }

        /** The closest ones that the player can get at without going under water, the nearest first. */
        List<Pos> dry(LocalPlayer player, int most, boolean fresh) {
            BlockPos from = player.blockPosition();
            Shores land = shores(player);
            return nearest(findLoaded((ClientLevel) player.level(), from, fresh, Double.POSITIVE_INFINITY, p -> isDry(player, land, p)), from, most);
        }

        private Goal touching(LocalPlayer player) {
            if (!grouped) {
                return touching(player, found, Set.of());
            }
            Set<Pos> left = new HashSet<>(avoid);
            left.addAll(wet);
            return touching(player, found, left);
        }

        /** Where to stand to break any one of these. */
        Goal touching(LocalPlayer player, List<Pos> blocks, Set<Pos> avoid) {
            return new Goal.Touching(blocks, blocks.stream().map(p -> depth(player, p)).toList(), avoid,
                    fromAbove);
        }

        /**
         * How far below a block the feet may be to break it, when there is only air, leaves or more of the same in between.
         * Leaves are cleared out of the way from where the player stands.
         */
        private int depth(LocalPlayer player, Pos p) {
            int depth = Goal.Touching.DEPTH;
            LevelChunk chunk = player.level().getChunkSource().getChunkNow(p.x() >> 4, p.z() >> 4);
            while (chunk != null && depth < MAX_DEPTH) {
                BlockState state = chunk.getBlockState(new BlockPos(p.x(), p.y() + 1 - depth, p.z()));
                if (!state.isAir() && !matcher.test(state) && !isGrownLeaf(state)) {
                    break;
                }
                depth++;
            }
            return depth;
        }

        /** Whether these are leaves of a tree and not some that a player has put there. */
        static boolean isGrownLeaf(BlockState state) {
            return state.is(BlockTags.LEAVES) && !state.getValueOrElse(LeavesBlock.PERSISTENT, false);
        }

        /** Has the rest of the group approached from elsewhere. False when this place was left out already. */
        boolean avoid(BlockPos feet) {
            return grouped && avoid.size() < MAX_AVOID && avoid.add(new Pos(feet.getX(), feet.getY(), feet.getZ()));
        }

        /** Has the group approached from anywhere but these places in water. */
        void avoidWater(Set<Pos> wet) {
            this.wet = wet;
        }

        boolean avoidsWater() {
            return !wet.isEmpty();
        }

        /**
         * Sets the blocks to go for before any others.
         *
         * @param limit how many positions to search at most before giving them up, or 0 to go to them from any distance
         */
        void prefer(List<Pos> group, int limit) {
            boolean near = limit > 0;
            this.limit = limit;
            this.group = group;
            this.near = near;
            grouped = near && !group.isEmpty();
        }

        /** The closest ones in the loaded area, the nearest first. */
        List<Pos> around(LocalPlayer player, int most) {
            BlockPos from = player.blockPosition();
            return nearest(findLoaded((ClientLevel) player.level(), from, false), from, most);
        }

        public int limit() {
            return grouped ? limit : 0;
        }

        public boolean isWary() {
            return true;
        }

        public boolean mayPlace() {
            return true;
        }

        /** Those that can be broken from this place as far as the search knows. */
        List<Pos> touched(BlockPos feet) {
            return found.stream().filter(p -> p.x() == feet.getX() && p.z() == feet.getZ()
                    && p.y() > feet.getY() && p.y() <= feet.getY() + MAX_DEPTH).toList();
        }

        /** Has it give up when there is none in sight, since only those close by are of any use. */
        void stayClose() {
            local = true;
        }

        public boolean lookFurther(Minecraft client) {
            if (local) {
                return false;
            }
            if (seedSearch == null && !beginSearch(client)) {
                return looking;
            }
            looking = seedSearch.advance();
            if (looking) {
                return true;
            }
            boolean more = !seedSearch.exhausted();
            BlockPos from = client.player.blockPosition();
            for (Pos p : seedSearch.takeFound()) {
                if (usable.test(p) && (range == 0 || distance(p, from) <= (double) range * range)) {
                    far.add(p);
                    more = true;
                }
            }
            if (more && place != null && !told && !far.isEmpty()) {
                told = true;
                Walker.say(client, "There is no " + name.replace("minecraft:", "") + " in sight, so I'm going to the " + Habitats.name(place.biome()) + " "
                        + Math.round(place.away(from)) + " blocks away, near x " + place.x() + ", z " + place.z() + ".");
            }
            if (!more && place != null) {
                // There is none in that place, so on to the next one.
                seedSearch = null;
                return true;
            }
            return more;
        }

        /**
         * Chooses where to look: in the nearest biome that has it or, when there is none or it can be anywhere, all around
         * the player. False while that isn't clear yet, or when there is no looking further.
         */
        private boolean beginSearch(Minecraft client) {
            if (habitat == null && !everywhere) {
                habitat = Habitats.of(matcher);
                everywhere = habitat == null;
            }
            BlockPos from = client.player.blockPosition();
            if (!everywhere) {
                if (finder == null || nextPlace > 0 && !finder.from().closerThan(from, SEARCHED_FROM)) {
                    // The nearest ones from here are others by now.
                    finder = Habitats.Finder.create(client, habitat, range);
                    nextPlace = 0;
                }
                if (finder == null) {
                    looking = false;
                    return false;
                }
                looking = !finder.isDone();
                if (looking || finder.places().isEmpty()) {
                    // Generating land all around would only fill up the disk when there is no such biome for miles.
                    return false;
                }
                if (nextPlace < finder.places().size()) {
                    place = finder.places().get(nextPlace++);
                    seedSearch = SeedSearch.around(client, matcher, place.x(), place.z(), PLACE_RINGS);
                    return seedSearch != null;
                }
                everywhere = true;
            }
            place = null;
            seedSearch = SeedSearch.create(client, matcher, new Pos(from.getX(), from.getY(), from.getZ()), range);
            looking = false;
            return seedSearch != null;
        }

        public String progress() {
            String where = seedSearch == null ? ", which biome has it" : place != null ? " in the " + Habitats.name(place.biome())
                    + " at x " + place.x() + ", z " + place.z() : ", " + seedSearch.distance() + " blocks out";
            return "Looking for " + name + where + ". /goto stop to cancel";
        }

        public String failure() {
            if (habitat == null || local) {
                return null;
            }
            if (!Minecraft.getInstance().hasSingleplayerServer()) {
                return "There is no " + name.replace("minecraft:", "") + " in the part of the world the server has sent so far. Go near one of these biomes first: "
                        + Habitats.names(habitat) + ".";
            }
            return finder == null || !finder.isDone() || !finder.places().isEmpty() ? null : "There is no " + name.replace("minecraft:", "") + " in sight, and none of the biomes that have it within "
                    + (range > 0 ? Math.min(range, Habitats.MAX_DISTANCE) : Habitats.MAX_DISTANCE) + " blocks: " + Habitats.names(habitat) + ".";
        }

        public boolean skip() {
            if (++skips > MAX_SKIPS) {
                return false;
            }
            found.stream().filter(unreachable::add).forEach(skipped::add);
            return true;
        }

        boolean isUsable(Pos p) {
            return usable.test(p) && !unreachable.contains(p);
        }

        /** Leaves this block out from now on. */
        void reject(Pos p) {
            skipped.remove(p);
            unreachable.add(p);
        }

        /** Something was found and used, so failing to reach others may start counting again. */
        void progressed() {
            skips = 0;
            avoid.clear();
        }

        public boolean moved(LocalPlayer player) {
            if (found.isEmpty() || ++ticks % CHECK_TICKS != 0) {
                return false;
            }
            return found.stream().allMatch(p -> isGone(player, p)) || !grouped && ticks % LOOK_TICKS == 0 && turn(player);
        }

        private boolean turn(LocalPlayer player) {
            if (isNearerNow(player)) {
                group = List.of();
                return true;
            }
            return false;
        }

        /** Whether something much closer than all that were known when setting off has come into sight. */
        private boolean isNearerNow(LocalPlayer player) {
            BlockPos from = player.blockPosition();
            double known = Math.sqrt(found.stream().mapToDouble(p -> distance(p, from)).min().orElseThrow());
            double near = Math.min(known - MUCH_NEARER, 0.7 * known);
            Shores land = known > MUCH_NEARER ? shores(player) : null;
            // Only as far out as it matters, since this is asked again and again on the way.
            return known > MUCH_NEARER && findLoaded((ClientLevel) player.level(), from, true, near).stream()
                    .anyMatch(p -> Math.sqrt(distance(p, from)) < near && isDry(player, land, p));
        }

        public void close() {
            if (seedSearch != null) {
                seedSearch.cancel();
            }
            if (finder != null) {
                finder.cancel();
            }
        }

        public Vec3 lookAt(LocalPlayer player) {
            Vec3 eye = player.getEyePosition();
            return found.stream().filter(p -> !isGone(player, p))
                    .map(p -> new Vec3(p.x() + 0.5, p.y() + 0.5, p.z() + 0.5))
                    .min(Comparator.comparingDouble(eye::distanceToSqr)).orElse(null);
        }

        /** The match nearest to where the path ends, which is not always the one nearest to the player. */
        public AABB marker(LocalPlayer player, Path path) {
            BlockPos head = new BlockPos(path.end().x(), path.end().y() + 1, path.end().z());
            return found.stream().min(Comparator.comparingDouble(p -> distance(p, head)))
                    .map(p -> new AABB(new BlockPos(p.x(), p.y(), p.z()))).orElse(null);
        }

        /** True when the block can be seen not to be there any more. */
        private boolean isGone(LocalPlayer player, Pos p) {
            LevelChunk chunk = player.level().getChunkSource().getChunkNow(p.x() >> 4, p.z() >> 4);
            return chunk != null && !matcher.test(chunk.getBlockState(new BlockPos(p.x(), p.y(), p.z())));
        }

        private static List<Pos> nearest(List<Pos> matches, BlockPos from) {
            return nearest(matches, from, MAX_CANDIDATES);
        }

        private static List<Pos> nearest(List<Pos> matches, BlockPos from, int most) {
            return matches.stream().sorted(Comparator.comparingDouble(p -> distance(p, from)))
                    .limit(most).toList();
        }

        /** What a look through a chunk found, for a while, since going through all its blocks again and again takes long. */
        private record Scanned(LevelChunk chunk, long time, List<Pos> matches) { }

        private final java.util.Map<Long, Scanned> scanned = new java.util.HashMap<>();
        /** How long a chunk isn't looked through again when the search is only repeated to keep up to date. */
        private static final int SCAN_TICKS = 200;

        /**
         * Matches in loaded chunks, ring by ring outwards so that common blocks are found quickly.
         *
         * @param fresh whether to look at every block now. Otherwise chunks that were looked through a short while ago
         *              are not gone through again: what was found there is only checked to be still there.
         */
        private List<Pos> findLoaded(ClientLevel level, BlockPos from, boolean fresh) {
            return findLoaded(level, from, fresh, Double.POSITIVE_INFINITY, p -> true);
        }

        private List<Pos> findLoaded(ClientLevel level, BlockPos from, boolean fresh, double within) {
            return findLoaded(level, from, fresh, within, p -> true);
        }

        /**
         * @param within how far away matches are of any use, in blocks
         * @param good   which ones to look for
         */
        private List<Pos> findLoaded(ClientLevel level, BlockPos from, boolean fresh, double within, Predicate<Pos> good) {
            List<Pos> matches = new ArrayList<>();
            int view = Minecraft.getInstance().options.getEffectiveRenderDistance() + 3;
            int rings = Math.min(range == 0 ? view : Math.min(view, (range + 15) / 16), (int) Math.min(view, within / 16 + 1));
            Spiral spiral = new Spiral();
            for (int ring = 0; ring <= rings; spiral.advance()) {
                if (spiral.ring() > ring) {
                    if (ring >= 1 && matches.size() >= MAX_CANDIDATES) {
                        break;
                    }
                    ring = spiral.ring();
                }
                LevelChunk chunk = ring > rings ? null : level.getChunkSource().getChunkNow(
                        (from.getX() >> 4) + spiral.x(), (from.getZ() >> 4) + spiral.z());
                if (chunk != null) {
                    long key = chunk.getPos().pack();
                    Scanned known = scanned.get(key);
                    long now = level.getGameTime();
                    boolean again = fresh || known == null || known.chunk != chunk || now - known.time > SCAN_TICKS || now < known.time;
                    if (again) {
                        List<Pos> all = new ArrayList<>();
                        BlockScan.scan(chunk, matcher, all::add);
                        known = new Scanned(chunk, now, all);
                        scanned.put(key, known);
                    }
                    for (Pos p : known.matches) {
                        if ((again || matcher.test(chunk.getBlockState(new BlockPos(p.x(), p.y(), p.z())))) && !unreachable.contains(p) && usable.test(p)
                                && good.test(p) && (range == 0 || distance(p, from) <= (double) range * range)) {
                            matches.add(p);
                        }
                    }
                }
            }
            return matches;
        }

        private static double distance(Pos p, BlockPos from) {
            double dx = p.x() - from.getX(), dy = p.y() - from.getY(), dz = p.z() - from.getZ();
            return dx * dx + dy * dy + dz * dz;
        }
    }

    /** An item on the ground. */
    final class Drop implements Target {
        private static final double DRIFT = 1.5;
        private final ItemEntity item;
        private final boolean exact;
        private final boolean climbs;
        private Pos plannedAt;

        /** @param exact stand right on it rather than next to it */
        Drop(ItemEntity item, boolean exact) {
            this(item, exact, false);
        }

        /** @param climbs whether it is worth putting up blocks to get to it */
        Drop(ItemEntity item, boolean exact, boolean climbs) {
            this.item = item;
            this.exact = exact;
            this.climbs = climbs;
        }

        public boolean mayPlace() {
            return climbs;
        }

        public String name() {
            return "the dropped item";
        }

        public Goal locate(LocalPlayer player) {
            if (!item.isAlive()) {
                return null;
            }
            plannedAt = lying(item);
            return exact ? new Goal.At(plannedAt) : new Goal.PickUp(plannedAt);
        }

        public boolean moved(LocalPlayer player) {
            return isGone(item, plannedAt);
        }

        /** The place to go to for an item. On farmland, slabs and similar it is the block above, as for the player's feet. */
        static Pos lying(ItemEntity item) {
            if (item.isInWater()) {
                return new Pos(Mth.floor(item.getX()), Mth.floor(item.getY()), Mth.floor(item.getZ()));
            }
            if (!item.onGround()) {
                return landing(item);
            }
            int y = Mth.floor(item.getY() + 0.65);
            AABB box = item.getBoundingBox();
            // One at the edge of a block may be held up by that alone, with its middle over a drop or over water.
            for (double[] p : new double[][] {{item.getX(), item.getZ()}, {box.minX, item.getZ()}, {box.maxX, item.getZ()}, {item.getX(), box.minZ},
                    {item.getX(), box.maxZ}, {box.minX, box.minZ}, {box.minX, box.maxZ}, {box.maxX, box.minZ}, {box.maxX, box.maxZ}}) {
                BlockPos below = BlockPos.containing(p[0], y - 1, p[1]);
                if (!item.level().getBlockState(below).getCollisionShape(item.level(), below).isEmpty()) {
                    return new Pos(below.getX(), y, below.getZ());
                }
            }
            return new Pos(Mth.floor(item.getX()), y, Mth.floor(item.getZ()));
        }

        /** Where an item in the air comes down if it falls straight. There may be no way to where it is now. */
        private static Pos landing(ItemEntity item) {
            Level level = item.level();
            BlockPos start = item.blockPosition();
            for (BlockPos p = start; p.getY() > level.getMinY(); p = p.below()) {
                if (!level.getFluidState(p).isEmpty()) {
                    return new Pos(p.getX(), p.getY(), p.getZ());
                }
                BlockPos below = p.below();
                VoxelShape shape = level.getBlockState(below).getCollisionShape(level, below);
                if (!shape.isEmpty()) {
                    return new Pos(p.getX(), Mth.floor(below.getY() + shape.max(Direction.Axis.Y) + 0.65), p.getZ());
                }
            }
            return new Pos(start.getX(), start.getY(), start.getZ());
        }

        /** Whether an item isn't where the way leads any more. */
        private static boolean isGone(ItemEntity item, Pos plannedAt) {
            // One that a stream carries off is followed a little at a time.
            return !item.isAlive() || !lying(item).equals(plannedAt) && item.onGround()
                    || item.isInWater() && item.distanceToSqr(plannedAt.x() + 0.5, item.getY(), plannedAt.z() + 0.5) > DRIFT * DRIFT;
        }

        public boolean isWaiting(LocalPlayer player) {
            return item.isAlive() && player.isInWater();
        }

        public AABB marker(LocalPlayer player, Path path) {
            return item.getBoundingBox();
        }
    }

    /** The nearest of several items on the ground, or a block to break when that is quicker to get to. */
    final class Gather implements Target {
        private static final int MOST = 16;
        private final List<ItemEntity> items;
        private final Predicate<ItemEntity> stubborn;
        private final Predicate<BlockState> spared;
        /** The blocks, or null for only the items. */
        private final Block blocks;
        /** The item that the way leads to, and where it was. Null when it leads to a block. */
        private ItemEntity headed;
        private Pos plannedAt;

        /**
         * @param items    the nearest first
         * @param stubborn those to stand right on rather than next to
         * @param spared   what the way never leads through
         */
        Gather(List<ItemEntity> items, Predicate<ItemEntity> stubborn, Predicate<BlockState> spared, Block blocks) {
            this.items = List.copyOf(items.subList(0, Math.min(MOST, items.size())));
            this.stubborn = stubborn;
            this.spared = spared;
            this.blocks = blocks;
        }

        /** The item that the way led to, or null. */
        ItemEntity headed() {
            return headed;
        }

        boolean isMixed() {
            return blocks != null;
        }

        List<ItemEntity> left() {
            return items.stream().filter(ItemEntity::isAlive).toList();
        }

        public boolean mayPlace() {
            return blocks != null && blocks.mayPlace();
        }

        public int limit() {
            return blocks == null ? 0 : blocks.limit();
        }

        public boolean isWary() {
            return true;
        }

        public Predicate<BlockState> keep() {
            return blocks == null ? spared : blocks.keep();
        }

        public String name() {
            return blocks == null ? "the dropped items" : blocks.name() + " or dropped items";
        }

        private Goal goal(ItemEntity item) {
            Pos at = Drop.lying(item);
            return stubborn.test(item) ? new Goal.At(at) : new Goal.PickUp(at);
        }

        public Goal locate(LocalPlayer player) {
            headed = null;
            List<Goal> goals = new ArrayList<>(left().stream().map(this::goal).toList());
            Goal block = blocks == null ? null : blocks.locate(player);
            if (block != null) {
                goals.add(block);
            }
            return goals.isEmpty() ? null : new Goal.First(goals);
        }

        /** Called with where the way leads. */
        void planned(Pos end) {
            headed = left().stream().filter(item -> goal(item).reached(end.x(), end.y(), end.z())).findFirst().orElse(null);
            plannedAt = headed == null ? null : Drop.lying(headed);
        }

        public boolean moved(LocalPlayer player) {
            return headed != null ? Drop.isGone(headed, plannedAt) : blocks != null && blocks.moved(player);
        }

        public boolean isWaiting(LocalPlayer player) {
            return headed != null && headed.isAlive() && player.isInWater();
        }

        public AABB marker(LocalPlayer player, Path path) {
            return headed != null ? headed.getBoundingBox() : blocks == null ? null : blocks.marker(player, path);
        }
    }

    final class Creature implements Target {
        static final double STOP_AT = 2;
        private static final int MAX_SKIPS = 8;
        private final String name;
        private final Predicate<Entity> matcher;
        private final int range;
        private final double stopAt;
        private final Set<Integer> unreachable = new HashSet<>();
        private Entity current;
        private Pos plannedAt;

        Creature(String name, Predicate<Entity> matcher, int range) {
            this(name, matcher, range, STOP_AT);
        }

        /** @param stopAt how close to get to it */
        Creature(String name, Predicate<Entity> matcher, int range, double stopAt) {
            this.stopAt = stopAt;
            this.name = name;
            this.matcher = matcher;
            this.range = range;
        }

        public String name() {
            return name;
        }

        public Goal locate(LocalPlayer player) {
            if (current == null || current.isRemoved() || !current.isAlive()) {
                current = null;
                double best = range == 0 ? Double.POSITIVE_INFINITY : (double) range * range;
                for (Entity e : ((ClientLevel) player.level()).entitiesForRendering()) {
                    double d = e.distanceToSqr(player);
                    if (e != player && e.isAlive() && d <= best && !unreachable.contains(e.getId()) && matcher.test(e)) {
                        current = e;
                        best = d;
                    }
                }
            }
            if (current == null) {
                return null;
            }
            plannedAt = at(current);
            return new Goal.Near(plannedAt, stopAt);
        }

        public boolean skip() {
            if (current == null || unreachable.size() >= MAX_SKIPS) {
                return false;
            }
            unreachable.add(current.getId());
            current = null;
            return true;
        }

        public boolean moved(LocalPlayer player) {
            if (current == null || current.isRemoved() || !current.isAlive()) {
                return true;
            }
            Pos now = at(current);
            return Math.abs(now.x() - plannedAt.x()) + Math.abs(now.y() - plannedAt.y())
                    + Math.abs(now.z() - plannedAt.z()) > 3;
        }

        public Vec3 lookAt(LocalPlayer player) {
            return current == null ? null : current.getEyePosition();
        }

        public AABB marker(LocalPlayer player, Path path) {
            return current == null ? null : current.getBoundingBox();
        }

        private static Pos at(Entity e) {
            BlockPos p = e.blockPosition();
            return new Pos(p.getX(), p.getY(), p.getZ());
        }
    }
}
