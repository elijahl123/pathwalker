package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** What the player asked to go to. */
interface Target {
    String name();

    /** The goal to search for now, or null when nothing in range matches. */
    Goal locate(LocalPlayer player);

    /** Called when the current goal cannot be reached. True when there is another candidate to try. */
    default boolean skip() {
        return false;
    }

    /** True when the thing has moved so far that the path should be planned again. */
    default boolean moved() {
        return false;
    }

    /** Blocks that belong to the target and must not be dug through. */
    default Predicate<BlockState> keep() {
        return state -> false;
    }

    /** Where to look on arrival, or null. */
    default Vec3 lookAt(LocalPlayer player) {
        return null;
    }

    record Place(String name, Goal goal) implements Target {
        public Goal locate(LocalPlayer player) {
            return goal;
        }
    }

    final class Block implements Target {
        private static final int MAX_CANDIDATES = 64;
        private final String name;
        private final Predicate<BlockState> matcher;
        private final int range;
        private List<Pos> found = List.of();

        Block(String name, int range) {
            this.name = name;
            this.matcher = BlockMatcher.matcher(name);
            this.range = range;
        }

        public String name() {
            return name;
        }

        public Predicate<BlockState> keep() {
            return matcher;
        }

        public Goal locate(LocalPlayer player) {
            found = find((ClientLevel) player.level(), player.blockPosition());
            return found.isEmpty() ? null : new Goal.Touching(found);
        }

        public Vec3 lookAt(LocalPlayer player) {
            Vec3 eye = player.getEyePosition();
            return found.stream()
                    .filter(p -> matcher.test(player.level().getBlockState(new BlockPos(p.x(), p.y(), p.z()))))
                    .map(p -> new Vec3(p.x() + 0.5, p.y() + 0.5, p.z() + 0.5))
                    .min(Comparator.comparingDouble(eye::distanceToSqr)).orElse(null);
        }

        /** The closest matches, looking outwards ring by ring so that common blocks are found quickly. */
        private List<Pos> find(ClientLevel level, BlockPos from) {
            List<Pos> matches = new ArrayList<>();
            int cx = from.getX() >> 4, cz = from.getZ() >> 4;
            int rings = (range + 15) / 16;
            for (int ring = 0; ring <= rings; ring++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    int step = Math.abs(dx) == ring || ring == 0 ? 1 : 2 * ring;
                    for (int dz = -ring; dz <= ring; dz += step) {
                        if (level.hasChunk(cx + dx, cz + dz)) {
                            scan(level.getChunk(cx + dx, cz + dz), from, matches);
                        }
                    }
                }
                if (ring >= 1 && matches.size() >= MAX_CANDIDATES) {
                    break;
                }
            }
            matches.sort(Comparator.comparingDouble(p -> distance(p, from)));
            return List.copyOf(matches.subList(0, Math.min(MAX_CANDIDATES, matches.size())));
        }

        private void scan(LevelChunk chunk, BlockPos from, List<Pos> matches) {
            LevelChunkSection[] sections = chunk.getSections();
            for (int i = 0; i < sections.length; i++) {
                LevelChunkSection section = sections[i];
                if (section.hasOnlyAir() || !section.maybeHas(matcher)) {
                    continue;
                }
                int baseY = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(i));
                for (int n = 0; n < 4096; n++) {
                    int x = n & 15, z = n >> 4 & 15, y = n >> 8;
                    if (matcher.test(section.getBlockState(x, y, z))) {
                        Pos p = new Pos(chunk.getPos().getMinBlockX() + x, baseY + y, chunk.getPos().getMinBlockZ() + z);
                        if (distance(p, from) <= (double) range * range) {
                            matches.add(p);
                        }
                    }
                }
            }
        }

        private static double distance(Pos p, BlockPos from) {
            double dx = p.x() - from.getX(), dy = p.y() - from.getY(), dz = p.z() - from.getZ();
            return dx * dx + dy * dy + dz * dz;
        }
    }

    final class Creature implements Target {
        private static final double STOP_AT = 2;
        private static final int MAX_SKIPS = 8;
        private final String name;
        private final Predicate<Entity> matcher;
        private final int range;
        private final Set<Integer> unreachable = new HashSet<>();
        private Entity current;
        private Pos plannedAt;

        Creature(String name, Predicate<Entity> matcher, int range) {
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
                double best = (double) range * range;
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
            return new Goal.Near(plannedAt, STOP_AT);
        }

        public boolean skip() {
            if (current == null || unreachable.size() >= MAX_SKIPS) {
                return false;
            }
            unreachable.add(current.getId());
            current = null;
            return true;
        }

        public boolean moved() {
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

        private static Pos at(Entity e) {
            BlockPos p = e.blockPosition();
            return new Pos(p.getX(), p.getY(), p.getZ());
        }
    }
}
