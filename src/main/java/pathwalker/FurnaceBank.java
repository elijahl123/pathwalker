package pathwalker;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;

/**
 * Smelts in several furnaces at the same time, as a player with a lot to smelt would: shares the items out among them,
 * waits, and takes everything out again. Furnaces that the player carries are placed for it.
 */
final class FurnaceBank implements Job {
    private final Walker walker;
    private final Item input;
    private final Item result;
    private final int amount;
    private final Item fuel;
    private final double smelts;
    private final int furnaces;
    private final Set<BlockPos> home;
    private final Consumer<String> then;
    private final List<SmeltingJob.Load> loads = new ArrayList<>();
    private final Set<BlockPos> used = new HashSet<>();
    private Job part;
    /** How many were put into furnaces so far, and how many came out. */
    private int loaded;
    private int got;
    /** How many furnaces are filled in this round. */
    private int filled;
    /** Whether there is no other furnace to fill before the ones in use are empty again. */
    private boolean noMore;

    /**
     * @param furnaces how many to use at the same time
     * @param home     the only ones to use, or none for any that are near
     * @param then     called at the end, with the reason if it ended early or else null
     */
    FurnaceBank(Walker walker, Item input, Item result, int amount, Item fuel, double smelts, int furnaces, Set<BlockPos> home,
                Consumer<String> then) {
        this.walker = walker;
        this.input = input;
        this.result = result;
        this.amount = amount;
        this.fuel = fuel;
        this.smelts = smelts;
        this.furnaces = furnaces;
        this.home = home;
        this.then = then;
    }

    /** How far along it is: what is in the furnaces counts for half. */
    double progress() {
        return amount == 0 ? 1 : (got + (loaded - got) * 0.5) / amount;
    }

    int furnaces() {
        return furnaces;
    }

    int waiting() {
        return loaded - got;
    }

    @Override
    public boolean worksBehindScreen() {
        return part == null || part.worksBehindScreen();
    }

    @Override
    public boolean isUsing(Screen screen) {
        return part != null && part.isUsing(screen);
    }

    @Override
    public void failed(String reason) {
        if (part != null) {
            part.failed(reason);
        }
    }

    @Override
    public String title() {
        return "smelting " + Recipes.name(result);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return part == null || part.pause(client, player);
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        if (part != null) {
            part.resume(client, player);
        }
    }

    @Override
    public void close() {
        if (part != null) {
            part.close();
            part = null;
        }
        if (!loads.isEmpty() && Minecraft.getInstance().player != null) {
            Walker.say(Minecraft.getInstance(), "There are still " + (loaded - got) + " " + Recipes.name(result) + " in the furnaces around "
                    + loads.get(0).furnace().toShortString() + ".");
        }
    }

    private void finishPart() {
        part.close();
        part = null;
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (part != null) {
            part.work(client, player);
            return;
        }
        walker.rest(client);
        if (loaded < amount && filled < furnaces && !noMore) {
            fill();
        } else if (!loads.isEmpty()) {
            empty(client);
        } else if (loaded < amount && filled > 0) {
            // The furnaces are free again for what did not fit.
            filled = 0;
            noMore = false;
            used.clear();
        } else {
            then.accept(loaded < amount ? SmeltingJob.NO_FURNACE : null);
        }
    }

    /** Puts the next share into a furnace that isn't in use yet and leaves it there. */
    private void fill() {
        int share = (amount - loaded + furnaces - filled - 1) / (furnaces - filled), before = loads.size();
        part = new SmeltingJob(walker, input, result, share, fuel, smelts, home, loads::add, reason -> {
            finishPart();
            if (Lag.DEBUG) {
                System.out.println("BENCH BANK fill share " + share + " reason " + reason + " loads " + loads + " filled " + filled + " loaded " + loaded);
            }
            if (loads.size() > before) {
                SmeltingJob.Load load = loads.get(before);
                loaded += load.count();
                used.add(load.furnace());
                filled++;
            } else if (loads.isEmpty() && filled == 0) {
                then.accept(reason == null ? SmeltingJob.NO_FURNACE : reason);
            } else {
                noMore = true;
            }
        }).avoiding(used);
    }

    /** Waits at the furnace that was filled first and takes out what is in it. */
    private void empty(Minecraft client) {
        SmeltingJob.Load load = loads.get(0);
        part = new CollectJob(walker, load.furnace(), result, CollectJob.Mode.WAIT, (taken, left, reason) -> {
            finishPart();
            if (Lag.DEBUG) {
                System.out.println("BENCH BANK took " + taken + " left " + left + " reason " + reason + " of " + load);
            }
            loads.remove(load);
            got += taken;
            if (reason != null) {
                loads.clear();
                then.accept(reason);
            } else if (taken < load.count()) {
                // Someone took some of it, so that has to be smelted again.
                loaded -= load.count() - taken;
            }
        });
    }
}
