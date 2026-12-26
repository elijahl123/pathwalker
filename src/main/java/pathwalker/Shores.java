package pathwalker;

import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import pathwalker.core.Costs;
import pathwalker.core.Pos;

/**
 * Where there is dry land in the loaded area, as far as the surface goes. What lies below a lake or the sea can only be
 * dug for from there, since any shaft that begins in the water fills up with it.
 */
final class Shores {
    /** One place in every square of this size is looked at. */
    private static final int TILE = 4;
    private static final int UNKNOWN = Integer.MAX_VALUE;
    /** About how many ticks each block of the way through rock takes. */
    static final double THROUGH_ROCK = 20;

    private final int minX;
    private final int minZ;
    private final int width;
    /** The height to stand at where there is land, or {@link #UNKNOWN}. */
    private final int[] land;
    /** How many tiles it is to the nearest land. */
    private final int[] away;
    private boolean any;

    Shores(ClientLevel level, BlockPos around) {
        int chunks = Minecraft.getInstance().options.getEffectiveRenderDistance() + 1;
        minX = (around.getX() >> 4) - chunks << 4;
        minZ = (around.getZ() >> 4) - chunks << 4;
        width = (2 * chunks + 1) * 16 / TILE;
        land = new int[width * width];
        away = new int[width * width];
        Arrays.fill(land, UNKNOWN);
        Terrain terrain = new Terrain.Live(level);
        for (int i = 0; i < width; i++) {
            for (int j = 0; j < width; j++) {
                int x = minX + i * TILE + 1, z = minZ + j * TILE + 1;
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                    away[i * width + j] = width;
                    continue;
                }
                int y = terrain.surface(x, z), beside = terrain.surface(x + 1, z + 1);
                boolean dry = y > level.getMinY() && !isWater(terrain, level, x, y - 1, z) && !isWater(terrain, level, x + 1, beside - 1, z + 1);
                away[i * width + j] = dry ? 0 : width;
                if (dry) {
                    land[i * width + j] = y;
                    any = true;
                }
            }
        }
        for (int i = 0; i < width; i++) {
            for (int j = 0; j < width; j++) {
                closer(i, j, i - 1, j);
                closer(i, j, i, j - 1);
            }
        }
        for (int i = width - 1; i >= 0; i--) {
            for (int j = width - 1; j >= 0; j--) {
                closer(i, j, i + 1, j);
                closer(i, j, i, j + 1);
            }
        }
    }

    private void closer(int i, int j, int fromI, int fromJ) {
        if (fromI >= 0 && fromJ >= 0 && fromI < width && fromJ < width) {
            away[i * width + j] = Math.min(away[i * width + j], away[fromI * width + fromJ] + 1);
        }
    }

    /** Ice counts too, because there is water below it. */
    private static boolean isWater(Terrain terrain, ClientLevel level, int x, int y, int z) {
        BlockState state = level.isOutsideBuildHeight(y) ? null : terrain.block(x, y, z);
        return state != null && (state.getFluidState().is(FluidTags.WATER) || state.is(BlockTags.ICE));
    }

    /** Whether there is any land at all in the loaded area. */
    boolean any() {
        return any;
    }

    /** About how many blocks it is from above a place to the nearest land. */
    int away(int x, int z) {
        int i = Math.floorDiv(x - minX, TILE), j = Math.floorDiv(z - minZ, TILE);
        return i < 0 || j < 0 || i >= width || j >= width ? width * TILE : away[i * width + j] * TILE;
    }

    /** The place on land from which to dig to a place below the ground, or null when there is no land. */
    Pos landing(Pos from, Pos to) {
        Pos best = null;
        double least = Double.POSITIVE_INFINITY;
        for (int slot = 0; slot < land.length; slot++) {
            if (land[slot] != UNKNOWN) {
                Pos p = new Pos(minX + slot / width * TILE + 1, land[slot], minZ + slot % width * TILE + 1);
                double ticks = ticks(from, p, to);
                if (ticks < least) {
                    best = p;
                    least = ticks;
                }
            }
        }
        return best;
    }

    /** About how many ticks it takes to go ashore and dig from there. */
    double ticks(Pos from, Pos to) {
        Pos landing = landing(from, to);
        return landing == null ? Double.POSITIVE_INFINITY : ticks(from, landing, to);
    }

    private static double ticks(Pos from, Pos landing, Pos to) {
        return Math.hypot(landing.x() - from.x(), landing.z() - from.z()) * Costs.SWIM
                + Math.sqrt(square(landing.x() - to.x()) + square(landing.y() - to.y()) + square(landing.z() - to.z())) * THROUGH_ROCK;
    }

    private static double square(double d) {
        return d * d;
    }

    /** Whether a place is in open water, with nothing but that between it and the sky. */
    static boolean isInOpenWater(ClientLevel level, Pos p) {
        Terrain terrain = new Terrain.Live(level);
        int surface = terrain.surface(p.x(), p.z());
        // A player who swims bobs up and down.
        for (int y = Math.min(p.y(), surface - 1); y < surface; y++) {
            BlockState state = level.isOutsideBuildHeight(y) ? null : terrain.block(p.x(), y, p.z());
            if (state == null || !state.getFluidState().is(FluidTags.WATER)) {
                return false;
            }
        }
        return p.y() <= surface;
    }
}
