package pathwalker;

import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import pathwalker.core.Pos;

/** Finds blocks in one chunk. */
final class BlockScan {
    private BlockScan() { }

    static void scan(ChunkAccess chunk, Predicate<BlockState> matcher, Consumer<Pos> found) {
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
                    found.accept(new Pos(chunk.getPos().getMinBlockX() + x, baseY + y, chunk.getPos().getMinBlockZ() + z));
                }
            }
        }
    }
}
