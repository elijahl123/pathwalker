package pathwalker;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import pathwalker.core.Pos;
import pathwalker.core.Spiral;

/**
 * Finds blocks in areas the player has not loaded, in single player. The game's own server is asked for chunks ring by
 * ring around the player: it reads those that were saved before and generates the rest from the world's seed.
 */
final class SeedSearch {
    private static final int AT_ONCE = 24;
    private static final int TRIES = 3;
    /** Keeps a chunk until it is ready and for a second after, and then lets go of it by itself. */
    private static final TicketType TICKET = new TicketType(20, TicketType.FLAG_LOADING);
    private static final ChunkStatus STAGE = ChunkStatus.FEATURES;

    private final ServerLevel level;
    private final Predicate<BlockState> matcher;
    private final int centerX;
    private final int centerZ;
    private final int maxRing;
    private final Spiral spiral = new Spiral();
    private final AtomicInteger waiting = new AtomicInteger();
    private final Queue<Pos> found = new ConcurrentLinkedQueue<>();
    private final long began = System.nanoTime();
    private int looked;
    private int outside;
    private boolean exhausted;
    private volatile boolean cancelled;

    private SeedSearch(ServerLevel level, Predicate<BlockState> matcher, Pos from, int maxBlocks) {
        this.level = level;
        this.matcher = matcher;
        this.centerX = from.x() >> 4;
        this.centerZ = from.z() >> 4;
        this.maxRing = maxBlocks <= 0 ? Integer.MAX_VALUE : (maxBlocks + 15) / 16;
    }

    /** @return null when this is not a single player world */
    static SeedSearch create(Minecraft client, Predicate<BlockState> matcher, Pos from, int maxBlocks) {
        IntegratedServer server = client.getSingleplayerServer();
        ServerLevel level = server == null ? null : server.getLevel(client.level.dimension());
        return level == null ? null : new SeedSearch(level, matcher, from, maxBlocks);
    }

    /**
     * Looks around another place than where the player is.
     *
     * @param rings how many chunks to go out from there at most
     */
    static SeedSearch around(Minecraft client, Predicate<BlockState> matcher, int x, int z, int rings) {
        return create(client, matcher, new Pos(x, 0, z), 16 * rings);
    }

    /** Asks for more chunks. True while the search is still going on. */
    boolean advance() {
        while (found.isEmpty() && !exhausted && waiting.get() < AT_ONCE) {
            if (spiral.ring() > maxRing || outside > 8 * spiral.ring() + 8) {
                exhausted = true;
                break;
            }
            ChunkPos pos = new ChunkPos(centerX + spiral.x(), centerZ + spiral.z());
            spiral.advance();
            if (level.getWorldBorder().isWithinBounds(pos)) {
                outside = 0;
                looked++;
                waiting.incrementAndGet();
                request(pos, TRIES);
            } else {
                outside++;
            }
        }
        return waiting.get() > 0 || found.isEmpty() && !exhausted;
    }

    /** How far out the search has got, in blocks. */
    int distance() {
        return spiral.ring() * 16;
    }

    /** True when there is nowhere left to look. */
    boolean exhausted() {
        return exhausted;
    }

    /** The matches so far. The search goes on with the next {@link #advance}. */
    List<Pos> takeFound() {
        List<Pos> list = new ArrayList<>();
        for (Pos p = found.poll(); p != null; p = found.poll()) {
            list.add(p);
        }
        PathwalkerClient.LOGGER.info("Looked at {} chunks in {} s, up to {} blocks out: {} matches", looked,
                (System.nanoTime() - began) / 1_000_000_000, distance(), list.size());
        return list;
    }

    void cancel() {
        cancelled = true;
        exhausted = true;
    }

    private void request(ChunkPos pos, int tries) {
        if (cancelled) {
            waiting.decrementAndGet();
            return;
        }
        level.getServer().execute(() ->
                level.getChunkSource().addTicket(new Ticket(TICKET, ChunkLevel.byStatus(STAGE)), pos));
        CompletableFuture.supplyAsync(() -> level.getChunkSource().getChunkFuture(pos.x(), pos.z(), STAGE, true),
                        Util.backgroundExecutor())
                .thenCompose(future -> future)
                .thenApplyAsync(result -> {
                    ChunkAccess chunk = result.orElse(null);
                    if (chunk == null) {
                        return false;
                    }
                    if (!cancelled) {
                        BlockScan.scan(chunk, matcher, found::add);
                    }
                    return true;
                }, Util.backgroundExecutor())
                .whenComplete((ok, error) -> {
                    if (error == null && ok) {
                        waiting.decrementAndGet();
                    } else if (tries > 1) {
                        request(pos, tries - 1);
                    } else {
                        PathwalkerClient.LOGGER.warn("Could not look at chunk {}", pos, error);
                        waiting.decrementAndGet();
                    }
                });
    }
}
