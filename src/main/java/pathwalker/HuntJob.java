package pathwalker;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.Goal;
import pathwalker.core.Path;
import pathwalker.core.Spiral;

/** Kills a number of mobs of one kind, picks up what they drop and may walk to a waypoint afterwards. */
class HuntJob implements Job {
    /** How far apart the places are from which to look around for more. */
    private static final int LEG = 80;
    private static final int MAX_LEGS = 48;
    private static final int CHECK_TICKS = 20;
    private static final int MAX_CHASES = 12;
    /** Mobs this close are dealt with before picking anything up. */
    private static final double CLOSE = 8;
    /** Monsters this close come to the player by themselves. */
    private static final double COMING = 5;
    private static final int PATIENCE = 30;
    /** Keep further away than this from a monster while the next blow is not ready. */
    private static final double ELBOW_ROOM = 2.7;
    /** A creeper calms down once the player is more than 7 blocks away. */
    private static final double BLAST = 8;
    /** From this part of its fuse on, a creeper is only run from. */
    private static final float TOO_LATE = 0.15f;
    /** Creepers light their fuse within 3 blocks, which is just less than the player's reach. */
    private static final double FUSE = 3.1;
    private static final double CREEPER_ROOM = 4.5;
    /** Running any closer to a creeper would carry the player right up to it. */
    private static final double STANDOFF = 6;
    private static final double CREEPER_COMING = 7.5;
    private static final int CREEPER_PATIENCE = 80;
    /** Going down or up a block is this much further than going along one. */
    private static final double STEEP = 3;
    private static final int WAYS_OUT = 16;
    private static final double STEP = 1.6;
    private static final float WEAK = 10;
    private static final int HEAL_TICKS = 600;
    private static final int ENOUGH_FOOD = 18;
    private static final double SAFE = 16;

    private enum Trip { NONE, PREY, DROP, LOOK, OTHER, HOME }

    private final Walker walker;
    private final Config config;
    private final Waypoints waypoints;
    private final String name;
    private final Predicate<Entity> kind;
    private final int amount;
    private final Target home;
    private final Consumer<String> then;
    private final Pickup pickup;
    private final Set<Integer> rejected = new HashSet<>();
    /** Mobs the player has hit, to see which of them die. */
    private final Set<LivingEntity> hurt = new HashSet<>();
    /** Mobs that attacked the player, which are fought whatever their kind. */
    private final Set<Mob> foes = new HashSet<>();
    private int hurtBefore;
    private final Spiral spiral = new Spiral();
    private BlockPos start;
    private Trip trip = Trip.NONE;
    private LivingEntity prey;
    private int kills;
    private int legs;
    private int chases;
    private int waiting;
    private int patience;
    /** Whether the prey did not come when it was waited for. */
    private boolean goClose;
    private int healing;
    private boolean leftBehind;
    private String ended;
    private boolean announced;
    private boolean homeFailed;

    /** @param home where to go afterwards, or null to stay */
    HuntJob(Walker walker, Config config, Waypoints waypoints, String name, Predicate<Entity> kind, int amount, Target home) {
        this(walker, config, waypoints, name, kind, amount, home, null);
    }

    /** @param then called at the end instead of telling the player, with the reason if it ended early or else null */
    HuntJob(Walker walker, Config config, Waypoints waypoints, String name, Predicate<Entity> kind, int amount, Target home,
            Consumer<String> then) {
        this.walker = walker;
        this.config = config;
        this.waypoints = waypoints;
        this.name = name;
        this.kind = kind;
        this.amount = amount;
        this.home = home;
        this.then = then;
        this.pickup = new Pickup(walker);
    }

    /** Whether the hunt has brought what it was for. */
    boolean isEnough(LocalPlayer player) {
        return kills >= amount;
    }

    /** Gets what is wanted from a mob without hurting it. False when it has to be killed. */
    boolean spare(Minecraft client, LocalPlayer player, LivingEntity mob) {
        return false;
    }

    /** Whether a monster that attacked the player is to be fought. */
    boolean mayFight(LocalPlayer player, Entity e) {
        return true;
    }

    /** Called for each one that has died. */
    void killed(Minecraft client) {
        if (then == null) {
            Status.progress(client, "Killed " + kills + " of " + amount + " " + name);
        }
    }

    /** What to say about the hunt at the end. */
    String summary() {
        return "Killed " + kills + (kills < amount ? " of " + amount : "") + " " + name;
    }

    /** What to say when looking around has led to nothing. */
    String noneLeft() {
        return "I couldn't find any more.";
    }

    /** Whether what the player is looking for can be seen from here. */
    boolean isInView(LocalPlayer player) {
        return nearest(player, Double.POSITIVE_INFINITY) != null;
    }

    /** What to do when there is nothing to fight and nothing to pick up. */
    void next(Minecraft client, LocalPlayer player) {
        prey = easiest(player);
        goClose = false;
        chases = 0;
        if (prey == null) {
            seek(client);
        }
    }

    /** Called when a trip that {@link #go} began did not get there. */
    void missed() { }

    final void go(Minecraft client, Target target) {
        trip = Trip.OTHER;
        walker.travel(client, target);
    }

    /** Ends the job as soon as no monster is left to fight. */
    final void finish(String reason) {
        ended = reason;
    }

    final WorldView look(LocalPlayer player) {
        return walker.look(player);
    }

    /** Fights back when a mob has hurt the player. Returns the one that did, or null. */
    final Entity provoke(LocalPlayer player) {
        Entity by = player.getLastDamageSource() == null ? null : player.getLastDamageSource().getEntity();
        return by instanceof Mob mob && mob.isAlive() && mob != prey && !rejected.contains(mob.getId()) && foes.add(mob) ? by : null;
    }

    @Override
    public void failed(String reason) {
        switch (trip) {
            case PREY -> {
                if (prey != null && prey.isAlive()) {
                    rejected.add(prey.getId());
                }
                prey = null;
            }
            case DROP -> pickup.failed();
            case HOME -> {
                homeFailed = true;
                ended = reason;
            }
            case OTHER -> missed();
            case LOOK, NONE -> { }
        }
        trip = Trip.NONE;
    }

    @Override
    public boolean interrupts(LocalPlayer player, boolean isHurt) {
        boolean attacked = isHurt && provoke(player) != null;
        boolean waits = prey instanceof Creeper && trip == Trip.PREY && !goClose && player.distanceTo(prey) < STANDOFF
                && player.hasLineOfSight(prey);
        if (attacked || waits || swelling(player) != null) {
            trip = Trip.NONE;
            return true;
        }
        return false;
    }

    @Override
    public String after() {
        return home != null && !announced ? "return to " + home.name() : null;
    }

    @Override
    public String title() {
        return "hunting " + name;
    }

    @Override
    public boolean needsPlace() {
        return false;
    }

    @Override
    public void close() { }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.rest(client);
        if (homeFailed) {
            walker.stop(client, summary() + ", but I didn't get back. " + ended);
            return;
        }
        Trip last = trip;
        trip = Trip.NONE;
        if (last == Trip.HOME) {
            walker.done(client, summary() + ", and returned to " + home.name() + ".");
            return;
        }
        if (start == null) {
            start = player.blockPosition();
        }
        if (last == Trip.DROP) {
            waiting = Pickup.DROP_TICKS;
        } else if (last == Trip.LOOK) {
            // Those that were out of reach may have moved.
            rejected.clear();
        }
        if (player.hurtTime > hurtBefore) {
            // On a trip the walker tells of a blow. While standing, as when fishing or waiting, nobody did, so that a
            // skeleton could shoot from farther away than monsters are looked for until the player was nearly dead.
            provoke(player);
        }
        hurtBefore = player.hurtTime;
        count(client);
        boolean enough = isEnough(player) || ended != null;
        foes.removeIf(mob -> !mob.isAlive() || mob.isRemoved() || mob.distanceTo(player) > SAFE);
        if (fight(client, player, enough)) {
            return;
        }
        if (waiting > 0) {
            waiting--;
            return;
        }
        if (pickup.travel(client, player)) {
            trip = Trip.DROP;
            return;
        }
        leftBehind |= pickup.isFull(player);
        pickup.clear();
        if (enough) {
            end(client);
        } else if (!heal(player)) {
            next(client, player);
        }
    }

    private void end(Minecraft client) {
        if (then != null) {
            then.accept(ended);
            return;
        }
        String result = summary() + "." + (ended == null ? "" : " " + ended);
        if (leftBehind) {
            result += " Some drops didn't fit and are still on the ground.";
        }
        if (home == null) {
            if (ended == null) {
                walker.done(client, result);
            } else {
                walker.stop(client, result);
            }
            return;
        }
        if (!announced) {
            announced = true;
            Status.step(client, "Returning to " + home.name());
            if (ended != null) {
                Walker.say(client, result + " Returning to " + home.name() + ".", ChatFormatting.YELLOW);
            }
        }
        trip = Trip.HOME;
        walker.travel(client, home);
    }

    /** Notices which of the mobs that were hit have died. */
    private void count(Minecraft client) {
        for (LivingEntity mob : Set.copyOf(hurt)) {
            if (mob.isDeadOrDying() && !kind.test(mob)) {
                gather(mob);
            } else if (mob.isDeadOrDying()) {
                kills++;
                healing = 0;
                legs = 0;
                gather(mob);
                killed(client);
            }
            if (mob.isDeadOrDying() || mob.isRemoved()) {
                hurt.remove(mob);
            }
        }
    }

    /** Remembers to pick up what this mob has dropped. */
    final void gather(LivingEntity mob) {
        gather(mob.blockPosition());
    }

    final void gather(BlockPos place) {
        pickup.add(place);
        waiting = Pickup.DROP_TICKS;
    }

    /** With little health left, waits for it to come back while nothing is near. True while that is going on. */
    private boolean heal(LocalPlayer player) {
        return player.getHealth() <= WEAK && player.getFoodData().getFoodLevel() >= ENOUGH_FOOD && ++healing < HEAL_TICKS
                && nearest(player, SAFE, e -> e instanceof Enemy) == null;
    }

    // Finding

    /** Goes round in ever wider squares until one comes into view. */
    final void seek(Minecraft client) {
        spiral.advance();
        if (++legs > MAX_LEGS || config.maxRange > 0 && spiral.ring() * LEG > config.maxRange) {
            ended = noneLeft();
            return;
        }
        trip = Trip.LOOK;
        walker.travel(client, new Lookout(
                new Goal.Column(start.getX() + spiral.x() * LEG, start.getZ() + spiral.z() * LEG)));
    }

    /** Somewhere to look around. The trip ends early when a mob comes into view. */
    private final class Lookout implements Target {
        private final Goal goal;
        private int ticks;

        Lookout(Goal goal) {
            this.goal = goal;
        }

        public boolean mayPlace() {
            return false;
        }

        public String name() {
            return "the next place to look for " + name;
        }

        public Goal locate(LocalPlayer player) {
            return isInView(player) ? null : goal;
        }

        public boolean moved(LocalPlayer player) {
            return ++ticks % CHECK_TICKS == 0 && isInView(player);
        }

        public AABB marker(LocalPlayer player, Path path) {
            return null;
        }
    }

    /** The one that is likely the least work to get to, which is rather one on the surface than one in a cave below. */
    private LivingEntity easiest(LocalPlayer player) {
        LivingEntity best = null;
        double least = Double.POSITIVE_INFINITY;
        for (Entity e : ((ClientLevel) player.level()).entitiesForRendering()) {
            double effort = Math.hypot(e.getX() - player.getX(), e.getZ() - player.getZ()) + STEEP * Math.abs(e.getY() - player.getY());
            if (effort < least && isPrey(e) && (config.maxRange <= 0 || e.closerThan(player, config.maxRange))) {
                best = (LivingEntity) e;
                least = effort;
            }
        }
        return best;
    }

    private LivingEntity nearest(LocalPlayer player, double range) {
        double most = config.maxRange > 0 ? Math.min(range, config.maxRange) : range;
        return (LivingEntity) nearest(player, most, this::isPrey);
    }

    static Entity nearest(LocalPlayer player, double range, Predicate<Entity> matcher) {
        Entity best = null;
        double least = range * range;
        for (Entity e : ((ClientLevel) player.level()).entitiesForRendering()) {
            double distance = e.distanceToSqr(player);
            if (e != player && distance <= least && e.isAlive() && matcher.test(e)) {
                best = e;
                least = distance;
            }
        }
        return best;
    }

    private boolean isPrey(Entity e) {
        return kind.test(e) && isFree(e, waypoints) && !rejected.contains(e.getId());
    }

    /**
     * Leaves alone everything that may belong to someone: mobs with a name, tame or on a lead, and animals in a
     * protected area. The young of animals are spared as well.
     */
    static boolean isFree(Entity e, Waypoints waypoints) {
        if (!(e instanceof Mob mob) || mob.isDeadOrDying() || mob.hasCustomName() || mob.isLeashed()
                || mob instanceof TamableAnimal pet && pet.isTame() || mob instanceof AbstractHorse horse && horse.isTamed()
                && !(horse instanceof Camel)) {
            return false;
        }
        return mob instanceof Enemy || !(mob instanceof AgeableMob && mob.isBaby())
                && waypoints.protecting(Minecraft.getInstance()).stream().noneMatch(w -> w.protects(mob.getBlockX(), mob.getBlockZ()));
    }

    // Fighting

    private static boolean canReach(LocalPlayer player, Entity e) {
        return player.isWithinEntityInteractionRange(e, 0) && player.hasLineOfSight(e);
    }

    /** A creeper close by that is about to explode, or null. */
    private static Entity swelling(LocalPlayer player) {
        Entity late = nearest(player, BLAST, e -> e instanceof Creeper c && c.getSwellDir() > 0 && c.getSwelling(1) > TOO_LATE);
        return late != null ? late : nearest(player, BLAST, e -> e instanceof Creeper c && c.getSwellDir() > 0);
    }

    /**
     * Goes after a mob that is close, or the one chosen before. False when there is none to deal with now.
     *
     * @param enough whether to fight only those that attacked the player
     */
    private boolean fight(Minecraft client, LocalPlayer player, boolean enough) {
        Entity creeper = swelling(player);
        Predicate<Entity> wanted = e -> (!enough && isPrey(e) || foes.contains(e) && mayFight(player, e)) && !rejected.contains(e.getId());
        boolean ready = player.getAttackStrengthScale(0) >= 1;
        LivingEntity handy = (LivingEntity) nearest(player, CLOSE, e -> wanted.test(e) && canReach(player, e));
        boolean late = creeper instanceof Creeper c && c.getSwelling(1) > TOO_LATE;
        if (creeper != null && (late || !ready || handy == null) && retreat(client, player, creeper, true)) {
            return true;
        }
        if (handy != null) {
            prey = handy;
        } else if (prey == null || !wanted.test(prey) || !prey.isAlive() || !foes.isEmpty() && !foes.contains(prey)) {
            prey = (LivingEntity) nearest(player, SAFE, foes.isEmpty() ? e -> wanted.test(e) && e.closerThan(player, CLOSE)
                    : e -> foes.contains(e) && wanted.test(e));
            goClose = false;
            chases = 0;
        }
        if (prey == null) {
            return false;
        }
        if (handy == null) {
            approach(client, player, ready);
            return true;
        }
        patience = 0;
        Walker.face(player, prey.getBoundingBox().getCenter());
        if (kind.test(prey) && spare(client, player, prey)) {
            gather(prey);
            prey = null;
            return true;
        }
        Tools.holdWeapon(client);
        if (ready && player.getAttackStrengthScale(0) >= 1) {
            strike(client, player);
        } else if (isMelee(prey) && player.distanceTo(prey) < (prey instanceof Creeper ? CREEPER_ROOM : ELBOW_ROOM)) {
            retreat(client, player, prey, false);
        }
        return true;
    }

    private static boolean isMelee(Entity e) {
        return e instanceof Enemy && !shoots(e);
    }

    /** Whether this one attacks from afar. A drowned only does so with a trident. */
    static boolean shoots(Entity e) {
        return e instanceof RangedAttackMob && !(e instanceof Drowned drowned && !drowned.getMainHandItem().is(Items.TRIDENT));
    }

    private void strike(Minecraft client, LocalPlayer player) {
        // A sword also hits the ones standing next to it.
        for (Entity e : player.level().getEntities(player, prey.getBoundingBox().inflate(1, 0.25, 1), this::isPrey)) {
            hurt.add((LivingEntity) e);
        }
        hurt.add(prey);
        client.gameMode.attack(player, prey);
        player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
        player.connection.send(ServerboundPunchPacket.INSTANCE);
        chases = 0;
        goClose = false;
    }

    private void approach(Minecraft client, LocalPlayer player, boolean ready) {
        double distance = player.distanceTo(prey);
        boolean creeper = prey instanceof Creeper;
        if (isMelee(prey) && distance < (creeper ? CREEPER_COMING : COMING) && player.hasLineOfSight(prey) && !goClose
                && ++patience < (creeper ? CREEPER_PATIENCE : PATIENCE)) {
            // It comes by itself, so use the time to get ready.
            Walker.face(player, prey.getBoundingBox().getCenter());
            if (creeper ? distance < (ready ? FUSE : CREEPER_ROOM) : !ready && distance < ELBOW_ROOM + 1) {
                retreat(client, player, prey, false);
            }
            return;
        }
        goClose |= patience >= (creeper ? CREEPER_PATIENCE : PATIENCE);
        patience = 0;
        if (++chases > MAX_CHASES) {
            rejected.add(prey.getId());
            prey = null;
            return;
        }
        Entity wanted = prey;
        trip = Trip.PREY;
        walker.travel(client, new Target.Creature(name, e -> e == wanted, 0, creeper && !goClose ? STANDOFF : Target.Creature.STOP_AT));
    }

    /**
     * Takes a step away from the monsters, to where there is safe ground and most room.
     *
     * @param run whether to turn round and sprint instead of facing the monster
     */
    private boolean retreat(Minecraft client, LocalPlayer player, Entity from, boolean run) {
        WorldView view = walker.look(player);
        List<Entity> all = player.level().getEntities(player, player.getBoundingBox().inflate(BLAST),
                e -> e == from || e instanceof Enemy && e.isAlive());
        Vec3 best = null;
        double most = room(all, player.position());
        for (int i = 0; i < WAYS_OUT; i++) {
            Vec3 way = new Vec3(1, 0, 0).yRot((float) (2 * Math.PI * i / WAYS_OUT));
            double room = room(all, player.position().add(way.scale(STEP)));
            if (room > most && isSafe(view, player, way, STEP / 2) && isSafe(view, player, way, STEP)) {
                best = way;
                most = room;
            }
        }
        if (best == null) {
            return false;
        }
        Walker.face(player, run ? player.getEyePosition().add(best) : from.getBoundingBox().getCenter());
        Walker.press(client.options.keySprint, run);
        if (run) {
            Walker.press(client.options.keyUp, true);
        } else {
            Walker.steer(client.options, player, player.getX() + best.x * 3, player.getZ() + best.z * 3);
        }
        return true;
    }

    private static double room(List<Entity> all, Vec3 place) {
        return all.stream().mapToDouble(e -> e.position().distanceTo(place)).min().orElse(0);
    }

    private static boolean isSafe(WorldView view, LocalPlayer player, Vec3 way, double distance) {
        BlockPos p = BlockPos.containing(player.getX() + way.x * distance, player.getY() + 0.5, player.getZ() + way.z * distance);
        Cell feet = view.now(p.getX(), p.getY(), p.getZ()), head = view.now(p.getX(), p.getY() + 1, p.getZ());
        Cell floor = view.now(p.getX(), p.getY() - 1, p.getZ());
        if (floor.passable() && !floor.danger()) {
            // One step down is fine.
            floor = view.now(p.getX(), p.getY() - 2, p.getZ());
        }
        return feet.passable() && !feet.danger() && !feet.water() && head.passable() && !head.danger()
                && !floor.passable() && !floor.danger() && floor.top() > 0;
    }
}
