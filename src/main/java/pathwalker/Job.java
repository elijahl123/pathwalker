package pathwalker;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import pathwalker.core.Pos;

/** Something that takes several journeys, with other work in between. */
interface Job {
    /** Called every tick while the player is not travelling. */
    void work(Minecraft client, LocalPlayer player);

    /** Called when a journey ends before its target was reached. */
    void failed(String reason);

    /** Whether the job opened this screen itself, so that it should go on while the screen is showing. */
    default boolean isUsing(Screen screen) {
        return false;
    }

    /**
     * Whether the work between journeys can go on while the player has the inventory, the chat or something similar
     * open. Not when it opens screens or moves items around itself.
     */
    default boolean worksBehindScreen() {
        return true;
    }

    /**
     * Whether something more urgent has come up than the current journey. Asked every tick while travelling, and when
     * it is so, the journey ends without {@link #failed} being called.
     *
     * @param hurt whether the player has been hurt since the last time
     */
    default boolean interrupts(LocalPlayer player, boolean hurt) {
        return false;
    }

    /** How many of these that the player carries must not be used up by placing them on the way. */
    default int reserved(Item item) {
        return 0;
    }

    /** How many of just these the player only carries from one place to another, so that they must not be eaten, worn out or used in another way. */
    default int cargo(ItemStack stack) {
        return 0;
    }

    /** An area in which nothing may be dug out while travelling, or null. */
    default Waypoints.Waypoint site() {
        return null;
    }

    /** Where the job has its own rules for what may be broken and placed on the way, or null. */
    default Zone zone() {
        return null;
    }

    /** Whether a tree is being cut, so that what hangs from it may be gone at any moment. */
    default boolean isFelling() {
        return false;
    }

    /** Called when a block was placed on the way to walk on it. */
    default void placed(BlockPos pos) { }

    /** Called every tick while a block is being broken to get through. */
    default void digging(BlockPos pos) { }

    /** What the tool for breaking a block on the way has to be good for besides being quick. */
    default Tools.Want want(BlockState state) {
        return Tools.Want.NOTHING;
    }

    /** Called when a way to the current target was found. {@code end} is where it leads. */
    default void planned(Pos end) { }

    /** The blocks that will be broken next, to show them. The first one is being worked on. */
    default List<BlockPos> queue() {
        return List.of();
    }

    /** What comes after the work that is going on, such as "return to base", or null when nothing does or it is not known. */
    default String after() {
        return null;
    }

    /** What the player calls it, such as "mining iron ore". */
    default String title() {
        return "the task";
    }

    /**
     * Lets go of whatever is open or in hand, because the player takes over for a while. Asked again every tick until it
     * is true, so that something can be finished first that must not be left halfway. {@link #work} goes on later.
     */
    default boolean pause(Minecraft client, LocalPlayer player) {
        return true;
    }

    /** Called when it goes on after that. The player may have changed anything in the meantime. */
    default void resume(Minecraft client, LocalPlayer player) { }

    /** Whether the player has to be back where they were before it goes on. */
    default boolean needsPlace() {
        return true;
    }

    /** Called when the job ends for any reason. */
    void close();

    /** Whether to jump over gaps on the way, which may leave the player where there is no way back. */
    default boolean mayLeap() {
        return true;
    }
}
