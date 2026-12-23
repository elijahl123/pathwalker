package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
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

    final class Block implements Target {
        private static final int MAX_CANDIDATES = 64;
        private static final int MAX_SKIPS = 8;
        private static final int CHECK_TICKS = 20;
        private final String name;
        private final Predicate<BlockState> matcher;
        private final Predicate<Pos> usable;
        private final int range;
        private final Set<Pos> unreachable = new HashSet<>();
        /** Matches outside the loaded area. */
        private final List<Pos> far = new ArrayList<>();
        private List<Pos> found = List.of();
        private SeedSearch seedSearch;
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

        public Predicate<BlockState> keep() {
            return matcher;
        }

        public Goal locate(LocalPlayer player) {
            if (looking) {
                return null;
            }
            BlockPos from = player.blockPosition();
            found = nearest(findLoaded((ClientLevel) player.level(), from), from);
            if (found.isEmpty()) {
                far.removeIf(p -> unreachable.contains(p) || !usable.test(p) || isGone(player, p));
                found = nearest(far, from);
            }
            return found.isEmpty() ? null : new Goal.Touching(found);
        }

        public boolean lookFurther(Minecraft client) {
            if (seedSearch == null) {
                BlockPos from = client.player.blockPosition();
                seedSearch = SeedSearch.create(client, matcher, new Pos(from.getX(), from.getY(), from.getZ()), range);
                if (seedSearch == null) {
                    return false;
                }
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
            return more;
        }

        public String progress() {
            return "Looking for " + name + ", " + seedSearch.distance() + " blocks out. /goto stop to cancel";
        }

        public boolean skip() {
            if (++skips > MAX_SKIPS) {
                return false;
            }
            unreachable.addAll(found);
            return true;
        }

        /** Leaves this block out from now on. */
        void reject(Pos p) {
            unreachable.add(p);
        }

        /** Something was found and used, so failing to reach others may start counting again. */
        void progressed() {
            skips = 0;
        }

        public boolean moved(LocalPlayer player) {
            return !found.isEmpty() && ++ticks % CHECK_TICKS == 0 && found.stream().allMatch(p -> isGone(player, p));
        }

        public void close() {
            if (seedSearch != null) {
                seedSearch.cancel();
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
            return matches.stream().sorted(Comparator.comparingDouble(p -> distance(p, from)))
                    .limit(MAX_CANDIDATES).toList();
        }

        /** Matches in loaded chunks, ring by ring outwards so that common blocks are found quickly. */
        private List<Pos> findLoaded(ClientLevel level, BlockPos from) {
            List<Pos> matches = new ArrayList<>();
            int view = Minecraft.getInstance().options.getEffectiveRenderDistance() + 3;
            int rings = range == 0 ? view : Math.min(view, (range + 15) / 16);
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
                    BlockScan.scan(chunk, matcher, p -> {
                        if (!unreachable.contains(p) && usable.test(p)
                                && (range == 0 || distance(p, from) <= (double) range * range)) {
                            matches.add(p);
                        }
                    });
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
        private Pos plannedAt;

        /** @param exact stand right on it rather than next to it */
        Drop(ItemEntity item, boolean exact) {
            this.item = item;
            this.exact = exact;
        }

        public boolean mayPlace() {
            return false;
        }

        public String name() {
            return "the dropped item";
        }

        public Goal locate(LocalPlayer player) {
            if (!item.isAlive()) {
                return null;
            }
            plannedAt = Creature.at(item);
            return exact ? new Goal.At(plannedAt) : new Goal.PickUp(plannedAt);
        }

        public boolean moved(LocalPlayer player) {
            // One that a stream carries off is followed a little at a time.
            return !item.isAlive() || !Creature.at(item).equals(plannedAt) && item.onGround()
                    || item.isInWater() && item.distanceToSqr(plannedAt.x() + 0.5, item.getY(), plannedAt.z() + 0.5) > DRIFT * DRIFT;
        }

        public AABB marker(LocalPlayer player, Path path) {
            return item.getBoundingBox();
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
