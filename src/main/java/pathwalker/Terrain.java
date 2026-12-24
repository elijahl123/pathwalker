package pathwalker;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;
import pathwalker.core.Spiral;

/** Where a search reads its blocks: from the loaded chunks themselves, or from copies that another thread may read. */
interface Terrain {
    /** Null when the block is not loaded. The height has to be within the world. */
    BlockState block(int x, int y, int z);

    /** Where the open air begins, not counting leaves, or the lowest height there is where nothing is loaded. */
    int surface(int x, int z);

    /** The world as it is, only for the game's own thread. */
    record Live(ClientLevel level) implements Terrain {
        @Override
        public BlockState block(int x, int y, int z) {
            // Not hasChunk: on the client that is always true, even where nothing is loaded.
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) {
                return null;
            }
            LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
            return section.hasOnlyAir() ? Blocks.AIR.defaultBlockState() : section.getBlockState(x & 15, y & 15, z & 15);
        }

        @Override
        public int surface(int x, int z) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            return chunk == null ? level.getMinY() : height(chunk, x, z);
        }

        private static int height(LevelChunk chunk, int x, int z) {
            return chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15) + 1;
        }
    }

    /**
     * Copies of the loaded chunks. The game's thread makes them a few at a time, beginning where the player is, and
     * the thread that searches waits when it gets to one that is not there yet.
     */
    final class Copy implements Terrain {
        private static final int MARGIN = 3;
        private static final Column NOTHING = new Column(null, null);

        /** Sections that are all air are null. */
        private record Column(PalettedContainer<BlockState>[] sections, int[] heights) { }

        private final ClientLevel level;
        private final int lowest;
        private final int middleX;
        private final int middleZ;
        private final int radius;
        private final int width;
        private final boolean withHeights;
        private final AtomicReferenceArray<Column> columns;
        private final Spiral spiral = new Spiral();
        private boolean closed;

        /** @param withHeights whether {@link #surface} will be asked for */
        Copy(ClientLevel level, int x, int z, boolean withHeights) {
            this.level = level;
            this.withHeights = withHeights;
            lowest = level.getMinY();
            middleX = x >> 4;
            middleZ = z >> 4;
            radius = Minecraft.getInstance().options.getEffectiveRenderDistance() + MARGIN;
            width = 2 * radius + 1;
            columns = new AtomicReferenceArray<>(width * width);
        }

        /** Copies chunks for about this long, unless all are done. */
        void work(long nanos) {
            if (spiral.ring() > radius) {
                return;
            }
            long end = System.nanoTime() + nanos;
            do {
                columns.set(slot(spiral.x(), spiral.z()), copy(level.getChunkSource().getChunkNow(middleX + spiral.x(), middleZ + spiral.z())));
                spiral.advance();
            } while (spiral.ring() <= radius && System.nanoTime() < end);
            synchronized (this) {
                notifyAll();
            }
        }

        /** Ends the search that is waiting for more, if there is one. */
        synchronized void close() {
            closed = true;
            notifyAll();
        }

        @SuppressWarnings("unchecked")
        private Column copy(LevelChunk chunk) {
            if (chunk == null) {
                return NOTHING;
            }
            LevelChunkSection[] sections = chunk.getSections();
            PalettedContainer<BlockState>[] copies = new PalettedContainer[sections.length];
            for (int i = 0; i < sections.length; i++) {
                copies[i] = sections[i].hasOnlyAir() ? null : sections[i].getStates().copy();
            }
            int[] heights = null;
            if (withHeights) {
                heights = new int[256];
                for (int i = 0; i < heights.length; i++) {
                    heights[i] = Live.height(chunk, i & 15, i >> 4);
                }
            }
            return new Column(copies, heights);
        }

        private int slot(int x, int z) {
            return (x + radius) * width + z + radius;
        }

        private Column column(int x, int z) {
            int cx = (x >> 4) - middleX, cz = (z >> 4) - middleZ;
            if (Math.abs(cx) > radius || Math.abs(cz) > radius) {
                return NOTHING;
            }
            int slot = slot(cx, cz);
            Column column = columns.get(slot);
            return column == null ? await(slot) : column;
        }

        private synchronized Column await(int slot) {
            while (columns.get(slot) == null) {
                if (closed) {
                    throw new CancellationException();
                }
                try {
                    wait();
                } catch (InterruptedException e) {
                    throw new CancellationException();
                }
            }
            return columns.get(slot);
        }

        @Override
        public BlockState block(int x, int y, int z) {
            Column column = column(x, z);
            if (column == NOTHING) {
                return null;
            }
            PalettedContainer<BlockState> section = column.sections[(y >> 4) - (lowest >> 4)];
            return section == null ? Blocks.AIR.defaultBlockState() : section.get(x & 15, y & 15, z & 15);
        }

        @Override
        public int surface(int x, int z) {
            Column column = column(x, z);
            return column == NOTHING ? lowest : column.heights[(z & 15) << 4 | x & 15];
        }
    }
}
