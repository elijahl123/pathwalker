package pathwalker;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Goal;
import pathwalker.core.Pos;
import pathwalker.mixin.FishingHookAccessor;

/** Fishes from the shore, and fights monsters that come near in between. */
final class FishingJob extends HuntJob {
    /** How close monsters may come: those that shoot, creepers and all others. */
    private static final double SHOOTING = 8;
    private static final double EXPLODING = 7;
    private static final double NEAR = 5;
    /** Rods that are enchanted or have a name are put away before they break. */
    private static final int SPARE_USES = 5;
    /** The time for the bobber to appear, to land, and for the slowest fish to bite. */
    private static final int THROW_TICKS = 20;
    private static final int LANDING_TICKS = 60;
    private static final int BITE_TICKS = 2400;
    /** The time for the server to take the bobber away. */
    private static final int REEL_TICKS = 20;
    /** The time for the catch to appear, and to fly to the player. */
    private static final int CATCH_TICKS = 20;
    private static final int FLIGHT_TICKS = 40;
    private static final double CATCH_RANGE = 4;
    private static final int MAX_FAILURES = 3;
    /** At this distance monsters lose sight of the player. Before that, drowned go on throwing tridents. */
    private static final double OUT_OF_RANGE = 40;
    private static final double SHORE = 4;
    private static final double MOVED = 0.7;

    private final int amount;
    private int caught;
    private int kills;
    private Cast cast;
    /** Where the player stood when that was chosen. */
    private Vec3 stand;
    /** The places at the water that were last headed for, because there is nothing better near. */
    private List<Pos> places = List.of();
    private boolean aimed;
    /** How long the line has been out. */
    private int out;
    /** How long to wait for the bobber to appear after casting. */
    private int throwing;
    private int reeling;
    private int failures;
    /** Where the bobber was when a fish was pulled in, or null once the catch has been seen to. */
    private Vec3 pulled;
    private int since;
    /** The place of a monster to get away from, or null. */
    private BlockPos flee;
    private int lastHurt;
    private final Set<ItemEntity> flying = new HashSet<>();
    private final List<Cast.Avoid> avoid = new ArrayList<>();

    /**
     * @param amount how many things to catch, or 0 to go on until there is a reason to stop
     * @param home   where to go afterwards, or null to stay
     */
    FishingJob(Walker walker, Config config, Waypoints waypoints, int amount, Target home) {
        super(walker, config, waypoints, "water to fish in", FishingJob::isThreat, Integer.MAX_VALUE, home);
        this.amount = amount;
    }

    /** Whether this is a monster that has come too close. Those that only defend themselves are left alone. */
    private static boolean isThreat(Entity e) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (!(e instanceof Enemy) || (e instanceof NeutralMob || e instanceof AbstractPiglin) && !((Mob) e).isAggressive()) {
            return false;
        }
        double near = shoots(e) ? SHOOTING : e instanceof Creeper ? EXPLODING : NEAR;
        return player != null && e.closerThan(player, near) && player.hasLineOfSight(e) && isWorthChasing(player, e);
    }

    /** Nobody should swim or fly after a monster. */
    private static boolean isWorthChasing(LocalPlayer player, Entity e) {
        return !isAfloat(e) && !(shoots(e) && isByWater(e)) && !(e instanceof Phantom) && !(e instanceof Ghast) || player.isWithinEntityInteractionRange(e, 0);
    }

    /** Whether it swims, or bobs up and down at the surface. */
    private static boolean isAfloat(Entity e) {
        return e.isInWater() || e.level().getFluidState(e.blockPosition().below()).is(FluidTags.WATER);
    }

    /** Whether it can get back into the water before the player is there. */
    private static boolean isByWater(Entity e) {
        return e instanceof Drowned && BlockPos.betweenClosedStream(e.getBoundingBox().inflate(SHORE, 1, SHORE))
                .anyMatch(p -> e.level().getFluidState(p).is(FluidTags.WATER));
    }

    /** The slot with the best fishing rod that may be used, or -1. */
    static int rod(LocalPlayer player) {
        Inventory inventory = player.getInventory();
        int best = -1, most = -1;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            boolean precious = stack.isEnchanted() || stack.has(DataComponents.CUSTOM_NAME);
            if (!stack.is(Items.FISHING_ROD) || precious && stack.getMaxDamage() - stack.getDamageValue() <= SPARE_USES) {
                continue;
            }
            int levels = stack.getEnchantments().entrySet().stream().mapToInt(e -> e.getIntValue()).sum();
            if (levels > most || levels == most && slot == inventory.getSelectedSlot()) {
                best = slot;
                most = levels;
            }
        }
        return best;
    }

    @Override
    public String title() {
        return "fishing";
    }

    @Override
    public boolean pause(Minecraft client, LocalPlayer player) {
        if (pulled != null) {
            // The catch is on its way.
            return false;
        }
        if (player.fishing != null && player.getMainHandItem().is(Items.FISHING_ROD)) {
            use(client, player);
            reeling = REEL_TICKS;
        }
        throwing = 0;
        aimed = false;
        return true;
    }

    @Override
    public boolean needsPlace() {
        // The water may be out of sight from anywhere else.
        return true;
    }

    @Override
    boolean isEnough(LocalPlayer player) {
        return amount > 0 && caught >= amount && pulled == null;
    }

    @Override
    boolean mayFight(LocalPlayer player, Entity e) {
        return isWorthChasing(player, e);
    }

    @Override
    void killed(Minecraft client) {
        kills++;
    }

    @Override
    String summary() {
        return "Caught " + caught + (amount > 0 && caught < amount ? " of " + amount : "") + (caught == 1 && amount <= 1 ? " thing" : " things")
                + (kills == 0 ? "" : " and killed " + kills + (kills == 1 ? " monster" : " monsters"));
    }

    @Override
    String noneLeft() {
        return "I couldn't find water to fish in.";
    }

    @Override
    boolean isInView(LocalPlayer player) {
        return !Cast.around(player, look(player), avoid).places().isEmpty();
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        if (player.hurtTime > lastHurt && player.getLastDamageSource() != null
                && player.getLastDamageSource().getEntity() instanceof Mob mob && mob.isAlive() && !isWorthChasing(player, mob)) {
            // Something in the water that shoots or stings. It is better to fish somewhere else.
            flee = mob.blockPosition();
            pulled = null;
            avoid.add(new Cast.Avoid(flee, OUT_OF_RANGE));
            leave(player);
        }
        lastHurt = player.hurtTime;
        super.work(client, player);
    }

    /** Looks for another place, not close to this one. */
    private void leave(LocalPlayer player) {
        avoid.add(new Cast.Avoid(player.blockPosition(), Cast.APART));
        cast = null;
        places = List.of();
        failures = 0;
    }

    @Override
    void next(Minecraft client, LocalPlayer player) {
        if (flee != null) {
            BlockPos from = flee;
            flee = null;
            go(client, new Target.Spot("a safer place", new Goal.Away(new Pos(from.getX(), from.getY(), from.getZ()), OUT_OF_RANGE)));
            return;
        }
        FishingHook hook = player.fishing;
        reeling = hook == null ? 0 : reeling - 1;
        if (hook != null && reeling <= 0) {
            throwing = 0;
            watch(client, player, hook);
        } else if (pulled != null) {
            land(client, player);
        } else if (hook != null) {
            // It is on its way back.
            return;
        } else if (throwing > 0) {
            if (--throwing == 0) {
                failed(player);
            }
        } else if (rod(player) < 0) {
            finish(caught == 0 ? "I need a fishing rod." : "I have no fishing rod left to use.");
        } else if (choose(client, player)) {
            cast(client, player);
        }
    }

    /** Pulls in the line when a fish bites, or when it has landed in the wrong place. */
    private void watch(Minecraft client, LocalPlayer player, FishingHook hook) {
        out++;
        boolean bite = ((FishingHookAccessor) hook).pathwalker$isBiting();
        boolean stray = hook.getHookedIn() != null || out > LANDING_TICKS && !floats(hook) || out > BITE_TICKS;
        if (!bite && !stray || !player.getMainHandItem().is(Items.FISHING_ROD)) {
            return;
        }
        use(client, player);
        reeling = REEL_TICKS;
        if (bite) {
            pulled = hook.position();
            since = 0;
            failures = 0;
            flying.clear();
        } else {
            failed(player);
        }
    }

    /** Whether the bobber is on the water. It bobs so high that the game often doesn't count it as being in it. */
    private static boolean floats(FishingHook hook) {
        return hook.level().getFluidState(BlockPos.containing(hook.position().add(0, -0.3, 0))).is(FluidTags.WATER);
    }

    private void failed(LocalPlayer player) {
        if (++failures >= MAX_FAILURES) {
            leave(player);
        }
    }

    /** Waits for the catch to arrive, and gets it when it falls short. */
    private void land(Minecraft client, LocalPlayer player) {
        since++;
        if (since <= CATCH_TICKS) {
            for (ItemEntity item : player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(34),
                    e -> e.tickCount <= CATCH_TICKS && e.position().closerThan(pulled, CATCH_RANGE))) {
                if (flying.add(item)) {
                    caught++;
                    client.gui.hud.setOverlayMessage(Component.literal("Caught " + item.getItem().getHoverName().getString() + " ("
                            + caught + (amount > 0 ? " of " + amount : "") + ")"), false);
                }
            }
        }
        flying.removeIf(item -> !item.isAlive());
        if (flying.isEmpty() ? since <= CATCH_TICKS : since <= FLIGHT_TICKS) {
            return;
        }
        for (ItemEntity item : flying) {
            if (!Pickup.fits(player, item)) {
                finish("Your inventory is full.");
            }
            gather(item.blockPosition());
        }
        flying.clear();
        pulled = null;
    }

    /** Finds a way to cast from here, or sets off to where there is one. True when ready to cast. */
    private boolean choose(Minecraft client, LocalPlayer player) {
        if (cast != null && stand.closerThan(player.position(), MOVED)) {
            return true;
        }
        boolean steady = player.onGround() && !player.isInWater();
        if (!steady && !player.isInWater()) {
            return false;
        }
        boolean bad = avoid.stream().anyMatch(a -> a.covers(player.blockPosition()));
        cast = steady && !bad ? Cast.from(player, player.position()) : null;
        stand = player.position();
        aimed = false;
        boolean arrived = places.contains(Walker.feet(player));
        if (cast != null && (cast.good() || arrived)) {
            return true;
        }
        if (arrived) {
            // The place looked better from afar.
            leave(player);
            return false;
        }
        Cast.Spots spots = Cast.around(player, look(player), avoid);
        if (cast != null && !spots.good()) {
            return true;
        }
        cast = null;
        if (spots.places().isEmpty()) {
            seek(client);
            return false;
        }
        places = spots.places();
        go(client, new Target.Spot("the water", new Goal.AnyOf(places)));
        return false;
    }

    /** The trip to the water did not get there. */
    @Override
    void missed() {
        avoid.addAll(places.stream().map(p -> new Cast.Avoid(new BlockPos(p.x(), p.y(), p.z()), Cast.APART)).toList());
        places = List.of();
        if (++failures >= MAX_FAILURES) {
            finish("I couldn't get to the water.");
        }
    }

    private void cast(Minecraft client, LocalPlayer player) {
        Tools.hold(client, rod(player));
        player.setYRot(player.getYRot() + Mth.wrapDegrees(cast.yaw() - player.getYRot()));
        player.setXRot(cast.pitch());
        if (!aimed || !player.getMainHandItem().is(Items.FISHING_ROD)) {
            // The server gets to know where the player looks at the end of the tick.
            aimed = true;
            return;
        }
        use(client, player);
        aimed = false;
        out = 0;
        throwing = THROW_TICKS;
    }

    private static void use(Minecraft client, LocalPlayer player) {
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
    }
}
