package pathwalker;

import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.FurnaceScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;

/** Goes back to a furnace that items were left in and takes them out. */
final class CollectJob implements Job {
    private static final int PAUSE_TICKS = 3;
    /** One item takes 200 ticks. */
    private static final int MAX_WAIT = 400;
    static final String CLOSED = "The furnace was closed.";
    static final String FULL = "Your inventory is full.";

    enum Mode {
        /** Only what is finished. */
        FINISHED,
        /** Waits there until everything is finished. */
        WAIT,
        /** Also what isn't smelted yet. */
        EVERYTHING
    }

    /** What has become of it. */
    interface End {
        /**
         * @param got    how many finished items were taken out
         * @param left   how many are still in the furnace and being smelted
         * @param reason why it ended early, or null
         */
        void accept(int got, int left, String reason);
    }

    private final Walker walker;
    private final Item result;
    private final End end;
    private final Station furnace;
    private Mode mode;
    private int got;
    private int waitingFor = -1;
    private int timer = MAX_WAIT;
    private int pause;
    private boolean taking;

    CollectJob(Walker walker, BlockPos pos, Item result, Mode mode, End end) {
        this.walker = walker;
        this.result = result;
        this.mode = mode;
        this.end = end;
        this.furnace = new Station(walker, Blocks.FURNACE, "the furnace", FurnaceMenu.class, p -> true, Set.of(pos));
    }

    @Override
    public boolean worksBehindScreen() {
        return false;
    }

    @Override
    public boolean isUsing(Screen screen) {
        return furnace.isInUse() && screen instanceof FurnaceScreen;
    }

    @Override
    public void failed(String reason) {
        furnace.failed();
    }

    @Override
    public String title() {
        return "getting " + Recipes.name(result) + " out of the furnace";
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        if (taking || !furnace.pause()) {
            return false;
        }
        waitingFor = -1;
        timer = MAX_WAIT;
        return true;
    }

    @Override
    public void close() {
        furnace.close();
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.rest(client);
        if (pause > 0) {
            pause--;
            return;
        }
        if (furnace.wasClosed(player)) {
            end.accept(got, 0, CLOSED);
            return;
        }
        if (furnace.isBusy(player)) {
            return;
        }
        if (!furnace.isOpen()) {
            if (furnace.approach(client, player, false) != Station.Result.BUSY) {
                end.accept(got, 0, SmeltingJob.NO_FURNACE);
            }
            return;
        }
        FurnaceMenu menu = (FurnaceMenu) player.containerMenu;
        Slot output = menu.getResultSlot(), input = menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT);
        int left = input.getItem().getCount();
        if (left > 0 && !menu.isLit() && --timer <= 0) {
            // It has run out of fuel.
            mode = Mode.EVERYTHING;
        }
        if (!taking && left > 0 && (mode == Mode.WAIT || mode == Mode.FINISHED && !menu.isLit())) {
            if (left != waitingFor) {
                waitingFor = left;
                timer = MAX_WAIT;
            }
            return;
        }
        if (output.hasItem()) {
            if (taking) {
                end.accept(got, left, FULL);
                return;
            }
            taking = true;
            got = output.getItem().is(result) ? output.getItem().getCount() : 0;
            CraftingJob.click(client, player, menu, output.index, 0, ContainerInput.QUICK_MOVE);
            pause = PAUSE_TICKS;
            return;
        }
        if (mode == Mode.EVERYTHING || left == 0) {
            // Also fuel that wasn't used, since a furnace with something in it belongs to someone.
            SmeltingJob.empty(client, player, menu);
            left = 0;
        }
        end.accept(got, left, null);
    }
}
