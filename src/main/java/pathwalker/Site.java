package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/**
 * Which block to do something with.
 *
 * @param block what kind it is, in its full form, or an empty text for any
 * @param at    where it is, or null for the nearest of its kind
 * @param name  the waypoint that it has to be around, or an empty text
 * @param area  that waypoint, or null
 */
record Site(String block, BlockPos at, String name, Waypoints.Waypoint area) {
    /** Stands for the kinds of blocks that things are kept in, where the player didn't say which. */
    static final String STORAGE = "#pathwalker:storage";
    /** How far away the nearest one may be. */
    static final int RANGE = 64;
    private static final int FAR = 24;
    private static final int CLOSE = 8;
    /** What counts as around a waypoint without a protected area. */
    private static final int AROUND = 16;

    /** What the player calls it. */
    String kind() {
        return block.isEmpty() ? "block" : block.equals(STORAGE) ? "chest, barrel or shulker box" : block.replaceFirst("^#?[a-z0-9_.-]+:", "").replace('_', ' ');
    }

    /** The same with where it is. */
    String text() {
        return kind() + (at == null ? "" : " at " + place(at)) + (name.isEmpty() ? "" : " around " + name);
    }

    static String place(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    /** The same with the kind of what is there, when only the place was given. */
    Site identified(ClientLevel level) {
        return at == null || !block.isEmpty() || level.getBlockState(at).isAir() ? this
                : new Site(BuiltInRegistries.BLOCK.getKey(level.getBlockState(at).getBlock()).toString(), at, name, area);
    }

    /** Why there is none. */
    String missing() {
        return "There is no " + kind() + (name.isEmpty() ? " within " + RANGE + " blocks." : " around " + name + ".");
    }

    /** Where to go before anything can be seen, or null when the player is close enough. */
    Target journey(Minecraft client, LocalPlayer player) {
        if (at != null) {
            return Reach.isLoaded(client, at) && at.closerThan(player.blockPosition(), FAR) ? null
                    : new Target.Place(place(at), new Goal.Near(new Pos(at.getX(), at.getY(), at.getZ()), CLOSE));
        }
        return area == null || StockedCraftJob.isThere(player, area) ? null : StockedCraftJob.near(name, area);
    }

    /** The middle of where to look. */
    BlockPos middle(LocalPlayer player) {
        return at != null ? at : area != null ? new BlockPos(area.x(), area.y(), area.z()) : player.blockPosition();
    }

    Predicate<BlockState> matcher() {
        if (block.isEmpty()) {
            return state -> !state.isAir();
        }
        if (block.equals(STORAGE)) {
            return Chests::isStorage;
        }
        Predicate<BlockState> kind = BlockMatcher.matcher(block);
        // Those of copper are chests too.
        return block.equals("minecraft:chest") ? kind.or(Chests::isChest) : kind;
    }

    /** All that fit, the nearest first. With a place there is only the one there, if it fits. */
    List<BlockPos> find(LocalPlayer player) {
        ClientLevel level = (ClientLevel) player.level();
        Predicate<BlockState> matcher = matcher();
        if (at != null) {
            return matcher.test(level.getBlockState(at)) ? List.of(at) : List.of();
        }
        BlockPos from = player.blockPosition();
        List<BlockPos> found = new ArrayList<>();
        int chunks = RANGE / 16;
        for (int dx = -chunks; dx <= chunks; dx++) {
            for (int dz = -chunks; dz <= chunks; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow((from.getX() >> 4) + dx, (from.getZ() >> 4) + dz);
                if (chunk != null) {
                    BlockScan.scan(chunk, matcher, p -> {
                        BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
                        if (area == null ? pos.closerThan(from, RANGE) : isAround(pos)) {
                            found.add(pos);
                        }
                    });
                }
            }
        }
        found.sort(Comparator.comparingDouble(p -> p.distSqr(from)));
        return found;
    }

    private boolean isAround(BlockPos p) {
        return Math.abs(p.getY() - area.y()) <= Chests.HEIGHT && (area.isProtecting() ? area.protects(p.getX(), p.getZ())
                : Math.hypot(p.getX() - area.x(), p.getZ() - area.z()) <= AROUND);
    }
}
