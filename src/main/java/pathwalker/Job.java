package pathwalker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;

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

    /** Called when the job ends for any reason. */
    void close();
}
