package pathwalker;

import java.util.Set;
import java.util.function.Consumer;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Smelts items at the nearest empty furnace, or at one that the player carries, and waits for them or leaves them in it. */
final class SmeltingJob implements Job {
    private static final int STACK = 64;
    private static final int PAUSE_TICKS = 3;
    /** One item takes 200 ticks. */
    private static final int MAX_WAIT = 400;
    static final String TOO_LITTLE = "There is not enough ";
    static final String NO_FURNACE = "There is no furnace I can use.";

    /** Items that were left in a furnace. */
    record Load(BlockPos furnace, Item result, int count) { }

    private enum Stage { CHECK, LIGHT, COOK, TAKE }

    private final Walker walker;
    private final Item input;
    private final Item result;
    private final int amount;
    private final Item fuel;
    private final double smelts;
    private final Consumer<String> then;
    private final Consumer<Load> leave;
    private final Station furnace;
    private boolean left;
    private Stage stage = Stage.CHECK;
    private int done;
    private int batch;
    private int ready;
    private int timer;
    private int pause;
    /** The furnace where a batch was left when the player took over for a while, or null. */
    private BlockPos cooking;
    /** How many of the result the player had then. */
    private int had;

    /**
     * @param smelts   how many items one piece of fuel can smelt
     * @param furnaces the only ones to use, however far away they are, or none for any that are near
     * @param leave  gets what is in the furnace as soon as it burns, one stack at most, or null to wait for the items
     * @param then   called at the end, with the reason if it ended early or else null
     */
    SmeltingJob(Walker walker, Item input, Item result, int amount, Item fuel, double smelts, Set<BlockPos> furnaces,
                Consumer<Load> leave, Consumer<String> then) {
        this.leave = leave;
        this.walker = walker;
        this.input = input;
        this.result = result;
        this.amount = amount;
        this.fuel = fuel;
        this.smelts = smelts;
        this.then = then;
        this.furnace = new Station(walker, Blocks.FURNACE, "a furnace", FurnaceMenu.class, p -> true, furnaces);
    }

    /** Leaves these furnaces alone, because they are in use for something else. */
    SmeltingJob avoiding(Set<BlockPos> taken) {
        taken.forEach(furnace::avoid);
        return this;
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
        return "smelting " + Recipes.name(result);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        if (furnace.isOpen() && (stage == Stage.LIGHT || stage == Stage.TAKE)) {
            return false;
        }
        BlockPos used = furnace.isOpen() && stage == Stage.COOK ? furnace.last() : cooking;
        if (!furnace.pause()) {
            return false;
        }
        // It goes on without the player.
        cooking = used;
        had = CraftingJob.carried(player).getOrDefault(result, 0);
        return true;
    }

    @Override
    public void close() {
        Minecraft client = Minecraft.getInstance();
        if (furnace.isOpen() && stage != Stage.CHECK && !left && client.player != null
                && client.player.containerMenu instanceof FurnaceMenu menu) {
            empty(client, client.player, menu);
        }
        if (cooking != null && client.player != null) {
            Walker.say(client, "There are " + batch + " " + Recipes.name(result) + " in the furnace at " + cooking.toShortString() + ".");
        }
        furnace.close();
    }

    /** Finds out what has become of what was left in the furnace while the player was away. */
    private void lookAgain(Minecraft client, LocalPlayer player, FurnaceMenu menu) {
        boolean same = cooking.equals(furnace.last());
        cooking = null;
        if (!same) {
            stage = Stage.CHECK;
            return;
        }
        ItemStack output = menu.getResultSlot().getItem();
        int there = menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT).getItem().getCount() + (output.is(result) ? output.getCount() : 0);
        // The player may have taken some of it, finished or not.
        done += Math.clamp(CraftingJob.carried(player).getOrDefault(result, 0) - had, 0, Math.max(0, batch - there));
        batch = Math.min(batch, there);
        ready = 0;
        timer = MAX_WAIT;
        if (batch == 0) {
            if (done < amount) {
                load(client, player, menu);
            } else {
                then.accept(null);
            }
        }
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.rest(client);
        if (pause > 0) {
            pause--;
            return;
        }
        if (furnace.wasClosed(player)) {
            then.accept("The furnace was closed.");
            return;
        }
        if (furnace.isBusy(player)) {
            return;
        }
        if (!furnace.isOpen()) {
            boolean spare = CraftingJob.carried(player).getOrDefault(Items.FURNACE, 0) > 0;
            switch (furnace.approach(client, player, spare)) {
                case BUSY -> { }
                case NONE -> then.accept(NO_FURNACE);
                case NO_ROOM -> then.accept("There is no room here to place a furnace.");
            }
            return;
        }
        FurnaceMenu menu = (FurnaceMenu) player.containerMenu;
        if (cooking != null) {
            lookAgain(client, player, menu);
            return;
        }
        Slot output = menu.getResultSlot();
        switch (stage) {
            case CHECK -> {
                if (menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT).hasItem()
                        || menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).hasItem() || output.hasItem()) {
                    // Someone is using this one.
                    furnace.reject(player, furnace.last());
                    return;
                }
                load(client, player, menu);
            }
            case LIGHT -> {
                if (menu.isLit()) {
                    left = true;
                    leave.accept(new Load(furnace.last(), result, batch));
                    then.accept(null);
                } else if (--timer <= 0) {
                    then.accept("The furnace doesn't smelt " + Recipes.name(input) + ".");
                }
            }
            case COOK -> {
                int now = output.getItem().is(result) ? output.getItem().getCount() : 0;
                if (now > ready) {
                    ready = now;
                    timer = MAX_WAIT;
                }
                if (ready >= batch) {
                    CraftingJob.click(client, player, menu, output.index, 0, ContainerInput.QUICK_MOVE);
                    stage = Stage.TAKE;
                    pause = PAUSE_TICKS;
                } else if (--timer <= 0) {
                    then.accept("The furnace doesn't smelt " + Recipes.name(input) + ".");
                }
            }
            case TAKE -> {
                if (output.hasItem()) {
                    then.accept("Your inventory is full.");
                    return;
                }
                done += batch;
                if (done < amount) {
                    load(client, player, menu);
                } else {
                    then.accept(null);
                }
            }
        }
    }

    private void load(Minecraft client, LocalPlayer player, FurnaceMenu menu) {
        batch = Math.min(amount - done, STACK);
        int burning = Math.min(STACK, (int) Math.ceil(batch / smelts));
        int there = menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).getItem().getCount();
        stage = leave == null ? Stage.COOK : Stage.LIGHT;
        ready = 0;
        timer = MAX_WAIT;
        if (!put(client, player, menu, input, batch, AbstractFurnaceMenu.INGREDIENT_SLOT)
                || !put(client, player, menu, fuel, burning - there, AbstractFurnaceMenu.FUEL_SLOT)) {
            if (Lag.DEBUG) {
                System.out.println("BENCH SMELT FAILED batch " + batch + " burning " + burning + " there " + there + " fuel " + fuel + " carried " + CraftingJob.carried(player)
                        + " slots " + menu.getSlot(0).getItem() + " " + menu.getSlot(1).getItem() + " " + menu.getSlot(2).getItem() + " at " + furnace.last());
            }
            then.accept(TOO_LITTLE + Recipes.name(input) + " or fuel left.");
        }
    }

    /** Moves a number of items from the inventory to a slot. False when there are not enough. */
    private static boolean put(Minecraft client, LocalPlayer player, FurnaceMenu menu, Item item, int count, int slot) {
        while (count > 0) {
            Slot source = CraftingJob.findSlot(player, menu, item);
            if (source == null) {
                return false;
            }
            int there = source.getItem().getCount();
            CraftingJob.click(client, player, menu, source.index, 0, ContainerInput.PICKUP);
            if (there <= count) {
                CraftingJob.click(client, player, menu, slot, 0, ContainerInput.PICKUP);
                count -= there;
                continue;
            }
            for (; count > 0; count--) {
                CraftingJob.click(client, player, menu, slot, 1, ContainerInput.PICKUP);
            }
            CraftingJob.click(client, player, menu, source.index, 0, ContainerInput.PICKUP);
        }
        return true;
    }

    /** Takes back whatever is in the furnace. */
    static void empty(Minecraft client, LocalPlayer player, FurnaceMenu menu) {
        for (int slot = 0; slot < AbstractFurnaceMenu.SLOT_COUNT; slot++) {
            if (menu.getSlot(slot).hasItem()) {
                CraftingJob.click(client, player, menu, slot, 0, ContainerInput.QUICK_MOVE);
            }
        }
    }
}
