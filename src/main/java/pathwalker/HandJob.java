package pathwalker;

import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.Equippable;

/** Does something with the player's own things on the spot. */
final class HandJob implements Job {
    private static final int STORAGE_SLOTS = 36;
    private static final int PAUSE_TICKS = 3;
    private static final int USE_PAUSE = 5;
    /** Bows and the like are drawn this long. Food and drink are finished before. */
    private static final int MAX_USE = 100;
    private static final int DRAW = 25;
    private static final int LONG = 1000;

    enum Act { EQUIP, TAKE_OFF, DROP, USE_ITEM, WAIT }

    private final Walker walker;
    private final Act act;
    private final Item item;
    private final int amount;
    private final EquipmentSlot slot;
    private int pause;
    private int count;
    private int ticks;
    private boolean moved;
    private boolean using;

    /**
     * @param item   what to do it with, or null when only the slot matters
     * @param amount how many to drop, or 0 for all, how often to use it, or how many seconds to wait
     * @param slot   where to wear or hold it, or null for where it belongs
     */
    HandJob(Walker walker, Act act, Item item, int amount, EquipmentSlot slot) {
        this.walker = walker;
        this.act = act;
        this.item = item;
        this.amount = amount;
        this.slot = slot;
    }

    @Override
    public boolean worksBehindScreen() {
        return act == Act.WAIT;
    }

    @Override
    public void failed(String reason) { }

    @Override
    public String title() {
        return act == Act.WAIT ? "waiting" : item == null ? "changing what you wear" : "using " + Recipes.name(item);
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return !using;
    }

    @Override
    public boolean needsPlace() {
        return false;
    }

    @Override
    public void close() {
        if (using) {
            letGo(Minecraft.getInstance());
        }
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        if (pause > 0) {
            pause--;
            return;
        }
        switch (act) {
            case EQUIP -> equip(client, player);
            case TAKE_OFF -> takeOff(client, player);
            case DROP -> drop(client, player);
            case USE_ITEM -> use(client, player);
            case WAIT -> {
                if (++ticks >= 20 * amount) {
                    walker.done(client, "Waited " + amount + (amount == 1 ? " second." : " seconds."));
                }
            }
        }
    }

    // Wearing

    private static Slot slotFor(LocalPlayer player, EquipmentSlot where) {
        int index = switch (where) {
            case HEAD -> InventoryMenu.ARMOR_SLOT_START;
            case CHEST -> InventoryMenu.ARMOR_SLOT_START + 1;
            case LEGS -> InventoryMenu.ARMOR_SLOT_START + 2;
            case FEET -> InventoryMenu.ARMOR_SLOT_START + 3;
            default -> InventoryMenu.SHIELD_SLOT;
        };
        return player.inventoryMenu.getSlot(index);
    }

    private static void click(Minecraft client, LocalPlayer player, Slot at, ContainerInput input, int button) {
        CraftingJob.click(client, player, player.inventoryMenu, at.index, button, input);
    }

    /** Where in the inventory this is, the best one first. */
    private static List<Slot> carried(LocalPlayer player, Item what, boolean best) {
        Comparator<Slot> order = Comparator.comparing(s -> !CraftingJob.isPlain(s.getItem()));
        if (best) {
            order = Comparator.<Slot>comparingInt(s -> -s.getItem().getEnchantments().size()).thenComparingInt(s -> s.getItem().getDamageValue());
        }
        return player.inventoryMenu.slots.stream().filter(s -> s.container == player.getInventory() && s.getContainerSlot() < STORAGE_SLOTS
                && s.getItem().is(what)).sorted(order).toList();
    }

    private void equip(Minecraft client, LocalPlayer player) {
        Equippable wearable = new ItemStack(item).get(DataComponents.EQUIPPABLE);
        EquipmentSlot where = slot != null ? slot : wearable != null && wearable.slot().getType() == EquipmentSlot.Type.HUMANOID_ARMOR
                ? wearable.slot() : EquipmentSlot.MAINHAND;
        if (player.getItemBySlot(where).is(item)) {
            walker.done(client, (where.isArmor() ? "You wear " : "You hold ") + Recipes.name(item) + (moved ? " now." : " already."));
            return;
        }
        List<Slot> from = carried(player, item, true);
        if (from.isEmpty()) {
            walker.stop(client, "You don't carry any " + Recipes.name(item) + ".");
            return;
        }
        if (moved) {
            walker.stop(client, Recipes.name(item) + " can't be put there.");
            return;
        }
        moved = true;
        pause = PAUSE_TICKS;
        if (where == EquipmentSlot.MAINHAND) {
            Tools.hold(client, from.get(0).getContainerSlot());
            return;
        }
        Slot to = slotFor(player, where);
        if (!to.mayPlace(from.get(0).getItem()) || to.hasItem() && !to.mayPickup(player)) {
            return;
        }
        click(client, player, from.get(0), ContainerInput.PICKUP, 0);
        click(client, player, to, ContainerInput.PICKUP, 0);
        if (!player.inventoryMenu.getCarried().isEmpty()) {
            click(client, player, from.get(0), ContainerInput.PICKUP, 0);
        }
    }

    private void takeOff(Minecraft client, LocalPlayer player) {
        List<EquipmentSlot> all = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND);
        Slot next = all.stream().filter(s -> slot == null || s == slot).map(s -> slotFor(player, s))
                .filter(s -> s.hasItem() && (item == null || s.getItem().is(item))).findFirst().orElse(null);
        if (next == null) {
            if (count > 0) {
                walker.done(client, "Took off " + (item == null ? count + (count == 1 ? " thing." : " things.") : Recipes.name(item) + "."));
            } else {
                walker.stop(client, "You don't wear " + (item == null ? "anything there." : Recipes.name(item) + "."));
            }
            return;
        }
        String name = Recipes.name(next.getItem().getItem());
        boolean stuck = !next.mayPickup(player);
        if (!stuck) {
            click(client, player, next, ContainerInput.QUICK_MOVE, 0);
        }
        if (next.hasItem()) {
            walker.stop(client, stuck ? name + " can't be taken off." : "There is no room in your inventory for " + name + ".");
            return;
        }
        count++;
        pause = PAUSE_TICKS;
    }

    // Dropping

    private void drop(Minecraft client, LocalPlayer player) {
        int left = amount == 0 ? Integer.MAX_VALUE : amount - count;
        List<Slot> from = carried(player, item, false);
        if (left <= 0 || from.isEmpty()) {
            if (count == 0) {
                walker.stop(client, "You don't carry any " + Recipes.name(item) + ".");
            } else {
                walker.done(client, "Dropped " + count + " " + Recipes.name(item) + ".");
            }
            return;
        }
        Slot at = from.get(0);
        int there = at.getItem().getCount();
        if (there <= left) {
            click(client, player, at, ContainerInput.THROW, 1);
            count += there;
        } else {
            for (int i = 0; i < left; i++) {
                click(client, player, at, ContainerInput.THROW, 0);
            }
            count += left;
        }
        walker.threw(player, item);
        pause = PAUSE_TICKS;
    }

    // Using

    private void use(Minecraft client, LocalPlayer player) {
        if (using) {
            int most = player.getMainHandItem().getUseDuration(player) > LONG ? DRAW : MAX_USE;
            if (player.isUsingItem() && ++ticks < most) {
                Walker.press(client.options.keyUse, true);
                return;
            }
            letGo(client);
            count++;
            pause = USE_PAUSE;
            return;
        }
        if (count >= amount) {
            walker.done(client, "Used " + Recipes.name(item) + (count == 1 ? "." : " " + count + " times."));
            return;
        }
        if (!Hands.hold(client, player, item)) {
            walker.stop(client, count == 0 ? "You don't carry any " + Recipes.name(item) + "." : "Used " + Recipes.name(item) + " " + count + " of "
                    + amount + " times. There is no more.");
            return;
        }
        boolean worked = client.gameMode.useItem(player, InteractionHand.MAIN_HAND).consumesAction();
        if (player.isUsingItem()) {
            using = true;
            ticks = 0;
            Walker.press(client.options.keyUse, true);
        } else if (worked) {
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
            count++;
            pause = USE_PAUSE;
        } else {
            walker.stop(client, "Nothing happens when I use " + Recipes.name(item) + " here."
                    + (new ItemStack(item).has(DataComponents.FOOD) ? " You may not be hungry." : ""));
        }
    }

    private void letGo(Minecraft client) {
        using = false;
        Walker.press(client.options.keyUse, false);
        if (client.player != null && client.player.isUsingItem()) {
            client.gameMode.releaseUsingItem(client.player);
        }
    }
}
