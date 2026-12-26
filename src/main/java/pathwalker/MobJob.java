package pathwalker;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Shearable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;

/** Right-clicks mobs of one kind, each only once: feeds, shears, milks, trades and so on. */
final class MobJob implements Job {
    private static final int RANGE = 64;
    private static final int WAIT_TICKS = 8;
    private static final int MAX_FAILURES = 8;

    private final Walker walker;
    private final EntityType<?> type;
    private final Item holding;
    private final int amount;
    private final boolean leaveOpen;
    private final String name;
    private final Set<Integer> done = new HashSet<>();
    private ItemStack before;
    private boolean clicked;
    private boolean worked;
    private int pause;
    private int used;
    private int failures;
    private String problem;

    /** @param holding what to have in hand, or null for nothing */
    MobJob(Walker walker, EntityType<?> type, Item holding, int amount, boolean leaveOpen) {
        this.walker = walker;
        this.type = type;
        this.holding = holding;
        this.amount = amount;
        this.leaveOpen = leaveOpen;
        this.name = type.getDescription().getString();
    }

    @Override
    public int reserved(Item what) {
        return what == holding ? Integer.MAX_VALUE : 0;
    }

    @Override
    public boolean worksBehindScreen() {
        return false;
    }

    @Override
    public void failed(String reason) {
        problem = reason;
    }

    @Override
    public String title() {
        return "what I do with " + name;
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        return !clicked;
    }

    @Override
    public void close() { }

    private boolean isFitting(Entity e) {
        return e.getType() == type && e instanceof LivingEntity mob && mob.isAlive() && !done.contains(e.getId())
                && !(holding != null && e instanceof AgeableMob young && young.isBaby())
                && !(holding == Items.SHEARS && e instanceof Shearable woolly && !woolly.readyForShearing());
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        if (pause > 0) {
            pause--;
            return;
        }
        if (clicked) {
            judge(client, player);
            return;
        }
        if (holding != null && Hands.find(player, holding) < 0 && !player.getAbilities().instabuild) {
            end(client, used == 0 ? "You don't carry any " + Recipes.name(holding) + "." : "There is no " + Recipes.name(holding) + " left.");
            return;
        }
        LivingEntity mob = HuntJob.nearest(player, RANGE, this::isFitting) instanceof LivingEntity found ? found : null;
        if (mob == null) {
            end(client, used == 0 && problem == null ? "I can't see any " + name + " that this would work on within " + RANGE + " blocks." : "I can't find any more.");
            return;
        }
        if (problem != null) {
            end(client, problem);
            return;
        }
        if (!player.isWithinEntityInteractionRange(mob, 0) || !player.hasLineOfSight(mob)) {
            walker.travel(client, new Target.Creature(name, this::isFitting, RANGE));
            return;
        }
        if (holding == null) {
            Hands.free(player);
        } else {
            Hands.hold(client, player, holding);
        }
        Walker.face(player, mob.getBoundingBox().getCenter());
        done.add(mob.getId());
        before = player.getMainHandItem().copy();
        worked = client.gameMode.interact(player, mob, new EntityHitResult(mob), InteractionHand.MAIN_HAND).consumesAction();
        clicked = true;
        pause = WAIT_TICKS;
    }

    private void judge(Minecraft client, LocalPlayer player) {
        clicked = false;
        boolean opened = player.containerMenu != player.inventoryMenu;
        worked |= opened || !ItemStack.matches(before, player.getMainHandItem()) || player.isPassenger();
        if (opened && !leaveOpen) {
            player.closeContainer();
        }
        if (worked && ++used >= amount) {
            walker.done(client, "Used " + (holding == null ? "an empty hand" : Recipes.name(holding)) + " on " + used + " " + name + ".");
        } else if (!worked && ++failures >= MAX_FAILURES) {
            end(client, "Nothing happens when I do that.");
        }
    }

    private void end(Minecraft client, String reason) {
        walker.stop(client, (used > 0 ? "Did that with " + used + " of " + amount + " " + name + ". " : "") + reason);
    }
}
