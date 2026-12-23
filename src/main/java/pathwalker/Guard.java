package pathwalker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.player.Inventory;

/** Hits hostile mobs that come close with a sword, whether or not the mod is moving the player. Off by default. */
final class Guard {
    /** How long to keep the sword in hand after the last threat. */
    private static final int CALM = 10;

    private final Waypoints waypoints;
    /** What the player held before, or -1. */
    private int before = -1;
    /** Where in the hotbar the sword is, and where outside of it it came from, or -1. */
    private int sword;
    private int stored;
    private int calm;

    Guard(Waypoints waypoints) {
        this.waypoints = waypoints;
    }

    /**
     * True while there is a mob to fight, when nothing else should be done.
     *
     * @param paused whether to leave everything to the player for now, because of a screen
     */
    boolean work(Minecraft client, LocalPlayer player, Config config, boolean paused) {
        if (!config.guard || paused || player.isUsingItem() || player.isSpectator()) {
            if (before >= 0 && !config.guard) {
                putBack(client, player);
            }
            return false;
        }
        Entity threat = HuntJob.nearest(player, config.guardRadius + 4, e -> isThreat(player, e, config.guardRadius));
        int slot = threat == null ? -1 : Tools.weapon(player, false);
        if (slot < 0) {
            if (before >= 0 && --calm <= 0) {
                putBack(client, player);
            }
            return false;
        }
        Inventory inventory = player.getInventory();
        if (slot != inventory.getSelectedSlot()) {
            int held = inventory.getSelectedSlot();
            Tools.hold(client, slot);
            sword = inventory.getSelectedSlot();
            if (before < 0) {
                before = held;
                stored = Inventory.isHotbarSlot(slot) ? -1 : slot;
            }
        }
        calm = CALM;
        if (player.getAttackStrengthScale(0) >= 1) {
            client.gameMode.attack(player, threat);
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
            player.connection.send(ServerboundPunchPacket.INSTANCE);
        }
        return true;
    }

    private void putBack(Minecraft client, LocalPlayer player) {
        // Unless the player has picked something else in the meantime.
        if (player.getInventory().getSelectedSlot() == sword) {
            if (stored >= 0 && player.containerMenu == player.inventoryMenu) {
                Tools.swap(client, stored, sword);
            }
            player.getInventory().setSelectedSlot(before);
        }
        before = -1;
    }

    /** Leaves alone what has a name, and what is only hostile once provoked. */
    private boolean isThreat(LocalPlayer player, Entity e, double radius) {
        return e instanceof Enemy && HuntJob.isFree(e, waypoints)
                && !((e instanceof NeutralMob || e instanceof AbstractPiglin) && !((Mob) e).isAggressive())
                && e.getBoundingBox().distanceToSqr(player.getEyePosition()) <= radius * radius
                && player.isWithinEntityInteractionRange(e, 0) && player.hasLineOfSight(e);
    }
}
