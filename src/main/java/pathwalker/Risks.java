package pathwalker;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.level.block.SpawnerBlock;
import net.minecraft.world.level.block.TrialSpawnerBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Path;
import pathwalker.core.Pos;

/** Where monsters, their spawners and things thrown away are at one moment, so that a path can keep away from them. */
final class Risks {
    static final Risks NONE = new Risks();
    /** Monsters notice the player from further away, but going round that far would take too long. */
    private static final double MOB_RADIUS = 8;
    private static final double MOB_COST = 2;
    /** Spawners work while a player is this close. */
    private static final double SPAWNER_RADIUS = 16;
    private static final double SPAWNER_COST = 1;
    /** Things are picked up from a bit more than a block away. */
    private static final double ITEM_RADIUS = 2;
    private static final double ITEM_COST = 4;
    private static final double MOST = 4;
    /** A difference in height counts double, since it usually means that there is ground in between. */
    private static final double HEIGHT = 2;
    private static final int CHUNKS = 8;
    /** How near a monster has to be to the path ahead to make it worth planning again. */
    private static final double CLOSE = 5;
    private static final int NEXT = 2;
    private static final int STEPS = 30;
    /** A monster that has gone this far since is like a new one. */
    private static final double MOVED = 4;

    /** Something to keep away from. The extra cost at its centre fades towards the edge, or is the same all over. */
    private record Source(Vec3 at, double radius, double cost, boolean fades) {
        double extra(double x, double y, double z) {
            double dx = x - at.x, dy = (y - at.y) * HEIGHT, dz = z - at.z;
            double squared = dx * dx + dy * dy + dz * dz;
            if (squared >= radius * radius) {
                return 0;
            }
            return fades ? cost * (1 - Math.sqrt(squared) / radius) : cost;
        }
    }

    private final Map<Object, Vec3> places = new HashMap<>();
    /** The sources that reach into each cube of 16 blocks. */
    private final Long2ObjectOpenHashMap<List<Source>> cubes = new Long2ObjectOpenHashMap<>();

    private Risks() { }

    /** The same, and the things that lie around which the player doesn't want back. */
    Risks andThings(LocalPlayer player, Predicate<ItemEntity> unwanted) {
        Risks risks = new Risks();
        risks.places.putAll(places);
        cubes.forEach((cube, sources) -> risks.cubes.put((long) cube, new ArrayList<>(sources)));
        for (Entity e : ((ClientLevel) player.level()).entitiesForRendering()) {
            if (e instanceof ItemEntity thing && unwanted.test(thing)) {
                risks.add(e.getId(), new Source(e.position(), ITEM_RADIUS, ITEM_COST, false));
            }
        }
        return risks;
    }

    static Risks around(LocalPlayer player) {
        ClientLevel level = (ClientLevel) player.level();
        if (player.getAbilities().invulnerable || level.getDifficulty() == Difficulty.PEACEFUL) {
            return NONE;
        }
        Risks risks = new Risks();
        for (Entity e : level.entitiesForRendering()) {
            if (isMonster(e)) {
                risks.add(e.getId(), new Source(e.position(), MOB_RADIUS, MOB_COST, true));
            }
        }
        int cx = player.getBlockX() >> 4, cz = player.getBlockZ() >> 4;
        for (int x = cx - CHUNKS; x <= cx + CHUNKS; x++) {
            for (int z = cz - CHUNKS; z <= cz + CHUNKS; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) {
                    continue;
                }
                for (BlockPos p : chunk.getBlockEntities().keySet()) {
                    var block = chunk.getBlockState(p).getBlock();
                    if (block instanceof SpawnerBlock || block instanceof TrialSpawnerBlock) {
                        risks.add(p.immutable(), new Source(Vec3.atBottomCenterOf(p), SPAWNER_RADIUS, SPAWNER_COST, false));
                    }
                }
            }
        }
        return risks;
    }

    /** Leaves out what is only hostile once provoked. */
    private static boolean isMonster(Entity e) {
        return e instanceof Enemy && e.isAlive()
                && !((e instanceof NeutralMob || e instanceof AbstractPiglin) && !((Mob) e).isAggressive());
    }

    private void add(Object key, Source s) {
        places.put(key, s.at);
        double high = s.radius / HEIGHT;
        for (int x = cube(s.at.x - s.radius); x <= cube(s.at.x + s.radius); x++) {
            for (int y = cube(s.at.y - high); y <= cube(s.at.y + high); y++) {
                for (int z = cube(s.at.z - s.radius); z <= cube(s.at.z + s.radius); z++) {
                    cubes.computeIfAbsent(Pos.pack(x, y, z), k -> new ArrayList<>()).add(s);
                }
            }
        }
    }

    private static int cube(double v) {
        return (int) Math.floor(v) >> 4;
    }

    /** How many times its real time a step to this place counts. */
    double at(int x, int y, int z) {
        if (cubes.isEmpty()) {
            return 1;
        }
        List<Source> near = cubes.get(Pos.pack(x >> 4, y >> 4, z >> 4));
        if (near == null) {
            return 1;
        }
        double extra = 0;
        for (int i = 0; i < near.size(); i++) {
            extra += near.get(i).extra(x + 0.5, y, z + 0.5);
        }
        return 1 + Math.min(extra, MOST);
    }

    /** Whether something new has turned up near the path ahead since the earlier look, or has moved there. */
    boolean isNewOn(Path path, int index, LocalPlayer player, Risks before) {
        for (var entry : places.entrySet()) {
            Vec3 at = entry.getValue(), old = before.places.get(entry.getKey());
            if (old != null && old.closerThan(at, MOVED)) {
                continue;
            }
            for (int i = index + NEXT; i < path.steps().size() && i <= index + STEPS; i++) {
                Pos p = path.steps().get(i).pos();
                double distance = at.distanceTo(new Vec3(p.x() + 0.5, p.y(), p.z() + 0.5));
                // One that comes from behind can't be avoided this way.
                if (distance < CLOSE && distance < at.distanceTo(player.position())) {
                    return true;
                }
            }
        }
        return false;
    }
}
