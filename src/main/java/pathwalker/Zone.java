package pathwalker;

import net.minecraft.core.BlockPos;

/** A place that is being worked on, with its own rules for what may be changed on the way through. They come before protected areas. */
interface Zone {
    boolean contains(int x, int z);

    boolean contains(BlockPos pos);

    boolean mayBreak(BlockPos pos);

    /** Whether a block may be placed here to walk on. */
    boolean mayPlace(BlockPos pos);

    /** The same rules as they are now, which stay like that and may be asked for on any thread. */
    Zone still();
}
