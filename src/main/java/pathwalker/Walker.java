package pathwalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import pathwalker.core.Cell;
import pathwalker.core.Goal;
import pathwalker.core.Leap;
import pathwalker.core.Mount;
import pathwalker.core.Move;
import pathwalker.core.Path;
import pathwalker.core.Pos;
import pathwalker.core.Search;
import pathwalker.core.Skills;
import pathwalker.core.Step;
import pathwalker.mixin.MultiPlayerGameModeAccessor;

/**
 * Follows paths by pressing the same movement and attack keys the player would. Runs at the start of each client
 * tick, before the game reads the keys.
 */
final class Walker {
    private static final long SEARCH_NANOS = 12_000_000;
    private static final long AHEAD_NANOS = 4_000_000;
    /** Things that lie around are gone after five minutes, and land this close to who threw them. */
    private static final int THROWN_TICKS = 6000;
    private static final double THROWN_RADIUS = 6;
    private static final int MAX_NODES = 150_000;
    /** How much longer than the fastest path a path may be, so that long searches end soon. */
    private static final double GREED = 1.2;
    /** Targets this close, in ticks of travel, first get a search for the very fastest path. */
    private static final double CLOSE = 200;
    private static final int CLOSE_NODES = 30_000;
    /** With fewer positions than this within reach the player is stuck. */
    private static final int ISLAND = 500;
    private static final long ISLAND_NANOS = 20_000_000;
    /** How many blocks deeper to fall then, and how much health that takes to try. */
    private static final int DEEPER = 3;
    private static final float HEALTHY = 14;
    /** After this many ticks of searching, set off with the best way so far and go on searching on the way. */
    private static final int THINKING_TICKS = 10;
    /** Steps left on a path that stops short of the goal when the search for the next part begins. */
    private static final int AHEAD = 40;
    /** How far ahead of the player the next part begins, so that it is ready when the player gets there. */
    private static final int LEAD = 6;
    private static final int MAX_LEAD = 24;
    private static final int LOOK_AGAIN = 20;
    /** Ticks between looks for monsters that have turned up. */
    private static final int WATCH = 5;
    /** How many steps ahead to check that nothing has changed for the worse. */
    private static final int CHECKED = 10;
    private static final int FLOW_TICKS = 200;
    /** For how long the player has to be held up before jumping. */
    private static final int BLOCKED_TICKS = 6;
    /** Jumping on a field ruins it, so this is only for when nothing else has helped. */
    private static final int FIELD_BLOCKED_TICKS = 30;
    private static final double GENTLE_DEPTH = 0.55;
    /** From this far beside the way on, a swimmer who is held up gets back in line with it first. */
    private static final double OUT_OF_LINE = 0.15;
    /** The game lifts a player out of water at a speed of 0.3. */
    private static final double LIFTED = 0.2;
    /** Roughly how far ahead a jump leads. */
    private static final int AIR_TICKS = 5;
    private static final int SHORT_FALL = 3;
    private static final int STUCK_TICKS = 60;
    private static final int MAX_WAIT = 30;
    private static final int MAX_FAILURES = 6;
    /** After this many failures in one place, only plain steps are used to get away from there. */
    private static final int CAREFUL_FAILURES = 2;
    /** Being this far below the open air counts as deep in the ground. */
    private static final int DEEP = 12;
    /** A goal this little below the open air still counts as being at the surface. */
    private static final int SHALLOW = 6;
    /** Straight below or nearly so, digging up to the goal itself is best. */
    private static final int BENEATH = 16;
    /** How far out from the middle of a block to stand to see the side of it, which is still safe when sneaking. */
    /** Further away than this, the player is not going to get back against the stream. */
    private static final double WASHED_AWAY = 4;
    /** How far above the top block of water to keep the eyes when working from there, and how much further up they get. */
    private static final double EYES_OUT = 0.05;
    private static final double BOBBING = 0.25;
    private static final double BRINK = 0.72;
    private static final int PLACE_PAUSE = 4;
    private static final int MAX_RETURNS = 5;
    /** How far to get away from a place where Baritone found no way before it is asked again. */
    private static final double AWAY = 24;
    /** How many blocks of open water on the straight way there make it worth taking the boat. */
    private static final int WIDE_WATER = 16;
    private static final int WATER_STEP = 4;
    private static final int WATER_LOOK = 160;
    /** Closer to the goal than this, the player leaves the horse behind when it can't get there. */
    private static final int WALKING_DISTANCE = 64;
    private static final int EDGE_WAIT = 200;
    /** The same when the goal is loaded, and it is most likely that there is just no way to it. */
    private static final int EDGE_LOOK = 25;
    private static final int EDGE_RETRY = 10;
    /** How far the player slides after letting go of the keys, in ticks of the current speed. */
    private static final double SLIDE = 2.2;
    /** Further away than this from where a job was paused, the player first has to get near. */
    private static final int FAR_BACK = 24;
    /** The player first comes to a stop when a pause begins: how slow that is, and how long it may take. */
    private static final double SLOW = 0.05;
    private static final int BRAKE_TICKS = 10;
    private static final float TURN = 35;
    private static final float LOW_HEALTH = 6;
    /** Air is counted in ticks, from 300 when full. */
    private static final int LOW_AIR = 100;
    /** The same while working below something solid, from where the way to the air is longer. */
    private static final int LOW_AIR_COVERED = 130;
    private static final int SPARE_AIR = 160;
    /** About how many ticks it takes to swim up or down by one block, and how much air to have left at the top. */
    private static final int RISE_TICKS = 7;
    private static final int SINK_TICKS = 7;
    private static final int RISE_SPARE = 40;
    private static final int THINKING_AIR = 200;
    /** This close to air, being hurt a little is better than turning back. */
    private static final int LAST_STROKES = 6;
    private static final int AIR_NODES = 20_000;
    private static final long AIR_NANOS = 100_000_000;

    private final Config config;
    private final Waypoints waypoints;

    private Job job;
    private Target target;
    private Goal goal;
    private ClientLevel level;
    private WorldView view;
    private SearchTask search;
    private Path path;
    private int index;
    private int idleTicks;
    private int aimFailures;
    private int doorCooldown;
    private BlockPos miningPos;
    private int miningTicks;
    private int settleTicks;
    /** Whether a block is being hit this tick. */
    private boolean striking;
    /** Where to stay in water that pushes the player away. */
    private Vec3 anchor;
    /** How long the player has been held at the end of this trip. */
    private int waited;
    private boolean spending;
    private BlockPos anchoredFor;
    /** Whether that block can be reached from the surface there. */
    private boolean afloat;
    /** How high to keep the player's eyes then, just above the water. */
    private double surface;
    /** The height at which the path expects the player's feet while digging on the way. */
    private int standing;
    private int failures;
    private int edgeTicks;
    private float lastHealth;
    private boolean hurt;
    private boolean surfacing;
    private int gasps;
    /** Whether the current path only leads to the nearest air. */
    private boolean gasping;
    /** Whether the air was not straight up this time, so that there is no going back before it is full. */
    private boolean wentRound;
    private boolean displaced;
    /** On the way out into the open before heading for the goal, and whether that is over for this trip. */
    private boolean climbing;
    private boolean climbed;
    private int placeCooldown;
    private Skills skills;
    private SearchTask ahead;
    private int aheadWait;
    /** Whether that search begins on the way instead of at the end of the path, and with which skills. */
    private boolean rejoining;
    private Skills aheadSkills;
    private WorldView aheadView;
    private int lead = LEAD;
    /** Whether the player set off before the search was done, so that a better path is needed soon. */
    private boolean hasty;
    /** Set when joining on the way has not worked, so that the end of the path is next. */
    private boolean fromEnd;
    /** Whether that search is to get round a monster. */
    private boolean dodging;
    private int watchTicks;
    /** Until when to expect that lava which got in the way goes on spreading, in game time. */
    private long flowingUntil;
    /** The monsters that the current path takes into account. */
    private Risks risks = Risks.NONE;
    private final Set<Leap> refused = new HashSet<>();
    /** How often a path that stops short has led to the same area on this trip. */
    private final Map<Pos, Integer> deadEnds = new HashMap<>();
    private final Runner runner = new Runner(this);
    /** Baritone, which takes trips on foot. What it can't do is left to the rest of this class. */
    private final Pilot pilot;
    /** Where Baritone found no way on this trip, or null. Close to there it isn't asked again. */
    private Vec3 lostAt;
    /** The route by Baritone that was last looked at, and the steps on it that were not to our liking from the start. */
    private Path watched;
    private final java.util.BitSet odd = new java.util.BitSet();
    /** Whether the job has been told where the current route leads. */
    private boolean announced;
    private final Eating eating = new Eating();
    private final Doors doors = new Doors(this);
    private final Guard guard;
    private final BucketLanding landing = new BucketLanding();
    /** The way out of lava or the like, and how old it is in ticks. Null when the player is not in any. */
    private List<Pos> refuge;
    private int refugeAge;
    private boolean fled;
    /** How far to look for a safe place then, and how often to look again. */
    private static final int REFUGE_REACH = 12;
    private static final int REFUGE_TICKS = 4;
    private final Boating boating = new Boating();
    private final Riding riding = new Riding();
    private final Gliding gliding = new Gliding();
    /** Where the horse was in the last tick, while the player rides one. */
    private Pos horsePlace;
    /** Whether the player is to get off the horse. */
    private boolean dismounting;
    private Vec3 troublePlace = Vec3.ZERO;
    /** Steps that failed again and again from the same spot. Forgotten with the next journey. */
    private java.util.Set<Pos> shunned = java.util.Set.of();
    /** What the player threw away lately, and shouldn't pick up again on the way. */
    private final List<Thrown> thrown = new ArrayList<>();
    private static final int SHUN_AFTER = 2;
    private int runs;
    /** The number of the latest one that is still going on or was the last to end. */
    private int run;
    private Outcome outcome;

    /**
     * Something that the player has put off for a while.
     *
     * @param job    the job, or null for a single journey
     * @param target where the player was heading, or null when at work. A procedure between two steps has neither
     * @param place  where the player was
     */
    private record Paused(Job job, Target target, Pos place, String dimension, int run, String title) { }

    /** The last one first. */
    private final Deque<Paused> paused = new ArrayDeque<>();
    /** Whether the player wants to take over as soon as that is possible. */
    private boolean pausing;
    private int braking;
    /** Where the player has to get back to before the job goes on, or null. */
    private Pos back;

    Walker(Config config, Waypoints waypoints) {
        this.config = config;
        this.waypoints = waypoints;
        this.guard = new Guard(waypoints);
        this.pilot = new Pilot(this, config);
    }

    /** For tests. */
    Pilot pilot() {
        return pilot;
    }

    /** Whether the player is in the middle of a jump or the like that nothing may interrupt. */
    private boolean flying() {
        return runner.flying() || pilot.busy();
    }

    /**
     * How something ended that the player or a procedure started.
     *
     * @param run    which one, see {@link #runs}
     * @param handed whether the player has to take over, so that nothing may go on by itself
     */
    record Outcome(int run, boolean done, boolean handed, String message) { }

    /** The number of the latest journey or job. It changes when another one is started, and is the same again when one goes on after a pause. */
    int runs() {
        return run;
    }

    /** How the last one ended that came to an end of its own, or null. */
    Outcome outcome() {
        return outcome;
    }

    boolean active() {
        return target != null || job != null;
    }

    /** Whether a trip is going on, rather than work on the spot. */
    boolean isTravelling() {
        return target != null;
    }

    /** Whether the target has not been found yet. */
    boolean looksForTarget() {
        return target != null && goal == null;
    }

    /** The blocks that the current job will break next. */
    List<BlockPos> queue() {
        return job == null ? List.of() : job.queue();
    }

    /** Makes a single journey. */
    void start(Minecraft client, Target next) {
        prepare(client);
        travel(client, next);
    }

    void start(Minecraft client, Job next) {
        prepare(client);
        job = next;
        view = look(client.player);
    }

    private void prepare(Minecraft client) {
        if (active()) {
            finish(client);
        }
        run = ++runs;
        pausing = false;
        level = client.level;
        surfacing = false;
        gasping = false;
        hurt = false;
        lastHealth = client.player.getHealth();
        if (client.player.getAbilities().flying) {
            client.player.getAbilities().flying = false;
            client.player.onUpdateAbilities();
        }
    }

    /** Sets off to a target, as part of the current job if there is one. */
    void travel(Minecraft client, Target next) {
        back = null;
        head(client, next);
    }

    private void head(Minecraft client, Target next) {
        target = next;
        anchor = null;
        if (client.player == null || !client.player.position().closerThan(troublePlace, 16)) {
            shunned = java.util.Set.of();
        }
        waited = 0;
        spending = false;
        boating.reset();
        gliding.reset();
        refused.clear();
        failures = 0;
        edgeTicks = 0;
        climbed = false;
        watchTicks = 0;
        deadEnds.clear();
        lostAt = null;
        pilot.anew();
        drop();
        plan(client);
    }

    /** Ends everything after success. */
    void done(Minecraft client, String message) {
        finish(client);
        outcome = new Outcome(run, true, false, message);
        say(client, message, ChatFormatting.GREEN);
        remind(client);
    }

    /** The journey can't go on. A job may carry on with something else. */
    private void fail(Minecraft client, String message) {
        if (job == null) {
            stop(client, message);
        } else if (back != null) {
            // The job can go on from here just as well, or finds out that it can't.
            endTrip(client);
        } else {
            endTrip(client);
            job.failed(message);
        }
    }

    private void endTrip(Minecraft client) {
        back = null;
        target = null;
        goal = null;
        drop();
        release(client);
        view = look(client.player);
    }

    void stop(Minecraft client, String message) {
        if (gliding.isAirborne()) {
            message += " You are still gliding, so you have to land yourself." + (gliding.isChanged() ? " I'll put back what you wore after that." : "");
        }
        finish(client);
        outcome = new Outcome(run, false, false, message);
        say(client, pathwalker.core.Advice.with(message, config.breaking, config.placing, config.maxRange), ChatFormatting.YELLOW);
        remind(client);
    }

    /** Ends everything because the player is in danger or has taken over. */
    void handOver(Minecraft client, String message) {
        stop(client, message);
        outcome = new Outcome(run, false, true, message);
    }

    /** Plans again with the current settings. */
    void replan(Minecraft client) {
        if (target != null) {
            plan(client);
        } else if (job != null) {
            view = look(client.player);
        }
    }

    private void finish(Minecraft client) {
        if (target != null) {
            target.close();
        }
        if (job != null) {
            job.close();
        }
        job = null;
        target = null;
        back = null;
        goal = null;
        view = null;
        drop();
        landing.reset();
        boating.stop();
        gliding.stop();
        dismounting = false;
        eating.reset(client);
        level = null;
        release(client);
    }

    /**
     * Gives everything up after a mistake in the mod itself, as far as that is still possible. Whatever was paused is
     * dropped too, since it may be what went wrong.
     */
    void abort(Minecraft client) {
        Job broken = job;
        Target heading = target;
        job = null;
        target = null;
        for (Runnable end : List.<Runnable>of(() -> {
            if (heading != null) {
                heading.close();
            }
        }, () -> {
            if (broken != null) {
                broken.close();
            }
        }, () -> finish(client), () -> {
            while (dropPaused()) { }
        })) {
            try {
                end.run();
            } catch (RuntimeException | StackOverflowError e) {
                PathwalkerClient.LOGGER.error("Could not end it properly", e);
            }
        }
        paused.clear();
        back = null;
        goal = null;
        view = null;
        path = null;
        search = null;
        ahead = null;
        level = null;
        pausing = false;
        outcome = new Outcome(run, false, true, "Something went wrong inside Pathwalker.");
        try {
            release(client);
            LocalPlayer player = client.player;
            if (player != null && client.gui.screen() != null && player.containerMenu != player.inventoryMenu) {
                player.closeContainer();
            }
        } catch (RuntimeException e) {
            PathwalkerClient.LOGGER.error("Could not let go of the keys", e);
        }
    }

    // Taking over for a while

    /** Lets the player take over as soon as nothing is left halfway, which mostly is at once. */
    void pause() {
        pausing = active();
    }

    boolean isPausing() {
        return pausing;
    }

    /** Whether this journey or job is put off. */
    boolean isPaused(int number) {
        return paused.stream().anyMatch(p -> p.run == number);
    }

    boolean isLastPaused(int number) {
        return !paused.isEmpty() && paused.peek().run == number;
    }

    /** What was put off last, or null. */
    String pausedTitle() {
        return paused.isEmpty() ? null : paused.peek().title;
    }

    /** Whether the player is still on the way back to where the job was put off. */
    boolean isGoingBack() {
        return back != null;
    }

    /** Comes to a stop without slipping over an edge. */
    private static void brake(Minecraft client) {
        halt(client);
        press(client.options.keyShift, true);
    }

    /** Whether a screen is showing that the current job has opened. */
    boolean isUsing(Screen screen) {
        return screen != null && job != null && job.isUsing(screen);
    }

    String title() {
        return job != null ? job.title() : "the trip to " + target.name();
    }

    private boolean canEat(LocalPlayer player) {
        return config.eating && !player.getAbilities().invulnerable;
    }

    /** Puts off the current journey or job, so that the player can do something else, even start another one. */
    private void putOff(Minecraft client, LocalPlayer player) {
        boolean flying = gliding.isAirborne();
        // On the way back to a job, that is still where it goes on.
        Paused now = new Paused(job, back != null ? null : target, back != null ? back : feet(player), Waypoints.currentDimension(client), run, title());
        job = null;
        target = null;
        finish(client);
        putOff(client, now, flying ? " You are still gliding, so you have to land yourself." : "");
    }

    /** Puts off what is not a journey or job at the moment: a procedure that waits for an answer. */
    void putOff(Minecraft client, String title) {
        putOff(client, new Paused(null, null, feet(client.player), Waypoints.currentDimension(client), run, title), "");
    }

    private void putOff(Minecraft client, Paused now, String more) {
        paused.push(now);
        pausing = false;
        braking = 0;
        // Whatever comes in between has nothing to do with it.
        run = ++runs;
        offer(client, "Paused " + now.title + ". You have control." + more + " Go on with /resume" + PauseCommand.keyText() + ".");
    }

    /** Says something with a link that goes on with what was put off last. */
    private static void offer(Minecraft client, String message) {
        if (heard != null) {
            heard.accept(message);
        }
        client.player.sendSystemMessage(Component.literal(message + " ").withStyle(ChatFormatting.YELLOW)
                .append(Component.literal("[Go on]").withStyle(style -> style.withColor(ChatFormatting.GREEN).withUnderlined(true)
                        .withClickEvent(new ClickEvent.RunCommand("/resume")).withHoverEvent(new HoverEvent.ShowText(Component.literal("/resume"))))));
    }

    /** Once something else is over, the player may want to go on with what was put off. */
    void remind(Minecraft client) {
        if (!paused.isEmpty() && client.player != null && !(PathwalkerClient.procedure.active() && !PathwalkerClient.procedure.isPaused())) {
            offer(client, "Still paused: " + paused.peek().title + ".");
        }
    }

    /** Goes on with what was put off last. Says why that isn't possible, or returns null. */
    String resume(Minecraft client) {
        LocalPlayer player = client.player;
        Paused next = paused.peek();
        if (next == null) {
            return "Nothing is paused.";
        }
        if (active()) {
            return "I'm still busy with " + title() + ". Pause or stop that first.";
        }
        if (!next.dimension.equals(Waypoints.currentDimension(client))) {
            return "I paused " + next.title + " in another dimension (" + next.dimension.replace("minecraft:", "") + "). Go back there first, or use /goto stop to drop it.";
        }
        if (player.isSpectator() || Boating.isStuckIn(player) && (next.job != null || Riding.horse(player) == null)) {
            return "I can't go on while you are spectating or riding something.";
        }
        paused.pop();
        prepare(client);
        run = next.run;
        say(client, "Going on with " + next.title + ".");
        job = next.job;
        view = look(player);
        if (job != null) {
            job.resume(client, player);
        }
        if (next.target != null) {
            travel(client, next.target);
        } else if (job != null && job.needsPlace() && !feet(player).equals(next.place)) {
            back = next.place;
            head(client, goBack(player));
        }
        return null;
    }

    private Target goBack(LocalPlayer player) {
        Pos at = feet(player);
        String name = "where I was";
        return Math.hypot(back.x() - at.x(), back.z() - at.z()) > FAR_BACK ? new Target.Place(name, new Goal.Near(back, FAR_BACK / 2))
                : new Target.Spot(name, new Goal.At(back));
    }

    /** Drops what was put off last. False when there is nothing. */
    boolean dropPaused() {
        if (paused.isEmpty()) {
            return false;
        }
        close(paused.pop());
        return true;
    }

    void dropPaused(int number) {
        paused.stream().filter(p -> p.run == number).toList().forEach(p -> {
            paused.remove(p);
            close(p);
        });
    }

    private static void close(Paused p) {
        if (p.target != null) {
            p.target.close();
        }
        if (p.job != null) {
            p.job.close();
        }
    }

    /** Whether the player had to leave a place to breathe elsewhere since this was last asked. */
    boolean wasDisplaced() {
        boolean was = displaced;
        displaced = false;
        return was;
    }

    /** Where the path leads. Between journeys that can only be a place to breathe. */
    private String where() {
        return target == null ? "some air" : target.name();
    }

    /** Forgets the path, and any search for one. */
    private void drop() {
        path = null;
        announced = false;
        pilot.release();
        if (search != null) {
            search.cancel();
            search = null;
        }
        if (ahead != null) {
            ahead.cancel();
            ahead = null;
        }
        aheadView = null;
        aheadWait = 0;
        lead = LEAD;
        hasty = false;
        fromEnd = false;
        dodging = false;
        runner.reset();
        riding.reset();
    }

    static void say(Minecraft client, String message) {
        say(client, message, ChatFormatting.WHITE);
    }

    /** For tests: gets every line that is said in the chat. */
    static java.util.function.Consumer<String> heard;

    /** What is going on, for tests and logs. */
    /** The next steps of the path, for the tests' records. */
    String ahead() {
        return path == null ? "no path" : index + " " + path.steps().subList(Math.max(0, index - 1), Math.min(index + 3, path.steps().size()));
    }

    /** Where it is going right now, with how far that still is, or null when it stands and works. */
    String heading() {
        if (target == null) {
            return null;
        }
        int left = path == null ? 0 : path.steps().size() - index;
        return target.name() + (path == null ? ", finding a way" : left > 3 ? ", " + left + " blocks" : "");
    }

    /** What the job does after this, or null. */
    String next() {
        return job != null ? job.after() : null;
    }

    String trace() {
        return (job != null ? job.title() : "-") + " > " + (target != null ? target.name() + (path == null ? " (thinking)" : "") : "-");
    }

    static void say(Minecraft client, String message, ChatFormatting color) {
        if (heard != null) {
            heard.accept(message);
        }
        if (client.player != null) {
            client.player.sendSystemMessage(Component.literal(message).withStyle(color));
        }
    }

    void tick(Minecraft client) {
        try {
            work(client);
        } finally {
            // Baritone comes next in this tick.
            pilot.watch();
        }
    }

    private void work(Minecraft client) {
        LocalPlayer player = client.player;
        striking = false;
        Gate.open();
        if (!paused.isEmpty() && (player == null || client.level == null || !player.isAlive())) {
            if (player != null) {
                say(client, "Not paused any more, because you died: " + paused.stream().map(Paused::title).collect(Collectors.joining(", ")) + ".",
                        ChatFormatting.YELLOW);
            }
            while (dropPaused()) { }
        }
        if (active()) {
            act(client);
        } else if (player != null && client.level != null && player.isAlive() && !client.isPaused()) {
            guard.work(client, player, config, client.gui.screen() != null);
            if (client.gui.screen() == null) {
                gliding.takeBack(client, player);
            }
        } else if (player == null || !player.isAlive()) {
            gliding.forget();
        }
        if (client.gui.screen() != null && !striking && player != null && client.gameMode != null && client.gameMode.isDestroying()) {
            // The game only notices by itself that a block is let go of while no screen is open.
            client.gameMode.stopDestroyBlock();
        }
        if (config.closeDoors && player != null && client.level != null && player.isAlive() && !client.isPaused()) {
            if (path != null) {
                doors.enter(player);
            }
            boolean thinking = goal != null && path == null;
            doors.work(client, player, active(), thinking ? null
                    : path == null ? List.of() : path.steps().subList(index, path.steps().size()),
                    active() ? isPausedBy(client.gui.screen(), player) : client.gui.screen() != null);
        }
        if (config.showPath && job != null && active()) {
            PathDrawer.drawQueue(client, queue(), path == null);
        }
        if (config.showPath && active() && path != null) {
            PathDrawer.draw(client, view, path, index, target == null ? null : target.marker(client.player, path));
        }
    }

    private void act(Minecraft client) {
        if (!active()) {
            return;
        }
        LocalPlayer player = client.player;
        if (player == null || client.level != level || !player.isAlive()) {
            finish(client);
            return;
        }
        eating.watch(player);
        float health = player.getHealth();
        if (health < lastHealth) {
            var damage = player.getLastDamageSource();
            PathwalkerClient.LOGGER.info("Hurt at {}, now {} health, cause {}, on step {}", player.position(), health,
                    damage == null ? "unknown" : damage.getMsgId(),
                    path == null ? "none" : path.steps().subList(index, Math.min(index + 3, path.steps().size())));
        }
        if (gliding.isAirborne() && health < lastHealth && health <= LOW_HEALTH) {
            // Letting go up there would make it worse.
            gliding.hurry();
        } else if (health < lastHealth && health <= LOW_HEALTH && !(config.eating && eating.recover(player)) && !canFlee(player)) {
            // In lava, letting go would be the end. Out of it first.
            handOver(client, "Stopped: your health is low. You have control.");
            return;
        }
        hurt |= health < lastHealth;
        lastHealth = health;
        if (client.isPaused()) {
            return;
        }
        if (player.getAbilities().flying) {
            // Two quick jumps start flying in creative mode.
            player.getAbilities().flying = false;
            player.onUpdateAbilities();
        }
        boolean mounted = Riding.horse(player) != null;
        if (pausing && !landing.falling() && !flying() && !(mounted && riding.isJumping())) {
            if (!mounted && player.onGround() && player.getDeltaMovement().horizontalDistance() > SLOW && ++braking < BRAKE_TICKS) {
                brake(client);
                return;
            }
            if (job == null || job.pause(client, player)) {
                putOff(client, player);
                return;
            }
        }
        if (gliding.work(client, player, goal, config.elytra)) {
            idleTicks = 0;
            hurt = false;
            return;
        }
        if (gliding.isDone()) {
            release(client);
            drop();
            failures = 0;
            if (gliding.wasHurried() && player.getHealth() <= LOW_HEALTH) {
                handOver(client, "Stopped: your health is low. You have control.");
                return;
            }
        }
        // Not even an open chat may interrupt a landing or a leap.
        if (config.bucket && !mounted && landing.work(client, player, () -> look(player), config.maxFall)) {
            halt(client);
            idleTicks = 0;
            return;
        }
        if (!mounted && flee(client, player)) {
            idleTicks = 0;
            return;
        }
        if (fled) {
            // Wherever that led, the way from here is another one.
            fled = false;
            release(client);
            drop();
            if (player.getHealth() <= LOW_HEALTH && !(config.eating && eating.recover(player))) {
                handOver(client, "Stopped: your health is low. You have control.");
                return;
            }
        }
        if (!landing.falling() && !flying() && !(mounted && riding.isJumping()) && isPausedBy(client.gui.screen(), player)) {
            eating.stop(client);
            release(client);
            return;
        }
        if (surface(client, player)) {
            return;
        }
        if (!landing.falling() && !flying() && !(job instanceof HuntJob) && guard.work(client, player, config, false)) {
            halt(client);
            press(client.options.keyAttack, false);
            press(client.options.keyJump, player.isInWater());
            return;
        }
        if ((client.gui.screen() == null || job == null || !job.isUsing(client.gui.screen()))
                && !landing.falling() && !flying()
                && eating.work(client, player, canEat(player))) {
            halt(client);
            press(client.options.keyAttack, false);
            press(client.options.keyJump, player.isInWater());
            return;
        }
        if (pilot.busy() && (!pilot.engaged() || pausing || isPausedBy(client.gui.screen(), player) || eating.isDue(player, canEat(player)))) {
            // Something else is waiting for the player, so Baritone doesn't get another turn once the jump is over.
            release(client);
            return;
        }
        if (boating.finish(client, player, view, target == null || !config.boat)) {
            idleTicks = 0;
            return;
        }
        if (boating.isDone()) {
            release(client);
            if (target != null) {
                drop();
            }
        }
        doorCooldown = Math.max(0, doorCooldown - 1);
        placeCooldown = Math.max(0, placeCooldown - 1);
        if (!landing.falling() && !flying()) {
            if (job != null && target != null && back == null && job.interrupts(player, hurt)) {
                endTrip(client);
            }
            hurt = false;
            if (!mounted && digOut(client, player)) {
                return;
            }
        }
        if (mounted && (dismounting || job != null)) {
            halt(client);
            press(client.options.keyShift, true);
            return;
        }
        if (dismounting) {
            dismounting = false;
            release(client);
        }
        if (skills != null && (path != null || search != null) && mounted != (skills.mount() != null)) {
            PathwalkerClient.LOGGER.info("The player got {} a horse at {}, planning again", mounted ? "on" : "off", player.position());
            // The player got on or off, or fell off.
            if (!mounted && horsePlace != null) {
                say(client, "I go on without the horse. It was last at " + horsePlace.x() + " " + horsePlace.y() + " " + horsePlace.z() + ".",
                        ChatFormatting.YELLOW);
            }
            release(client);
            drop();
        }
        horsePlace = mounted ? feet(player) : null;
        if (target == null) {
            job.work(client, player);
            return;
        }
        if (goal == null || target.moved(player)) {
            plan(client);
            if (target == null) {
                return;
            }
        }
        if (goal == null) {
            rest(client);
            return;
        }
        if (canGlide(player) && !flying() && !landing.falling() && gliding.takeOff(client, player, goal)) {
            release(client);
            drop();
            return;
        }
        if (path == null && search == null && !pilot.engaged() && canPilot(player)) {
            embark(player);
        }
        if (pilot.engaged()) {
            drive(client, player);
        } else if (path == null) {
            release(client);
            floatUp(client, player);
            think(client, player);
        } else {
            follow(client, player);
        }
    }

    /** A long search must not use up the player's air. */
    private static void floatUp(Minecraft client, LocalPlayer player) {
        press(client.options.keyJump, player.isInWater() && (!player.isUnderWater() || player.getAirSupply() < THINKING_AIR));
    }

    // Trips with Baritone

    /** Whether Baritone is the one to take the player to the goal from here. Horses, boats and diving are beyond it. */
    private boolean canPilot(LocalPlayer player) {
        if (!config.engine.equals(Config.BARITONE) || player.getVehicle() != null || player.isUnderWater() || dismounting
                || lostAt != null && player.position().closerThan(lostAt, AWAY)
                || !player.onGround() && !player.isInWater() && !player.onClimbable()) {
            return false;
        }
        lostAt = null;
        Pos from = feet(player), to = goal.place(from);
        Zone site = job == null ? null : job.zone();
        if (site != null && site.contains(from.x(), from.z()) && site.contains(to.x(), to.z())) {
            // Climbing around on a half-finished building takes parkour and scaffolding, and Baritone would rather dig through it.
            return false;
        }
        return !(wet(level, to.x(), to.y(), to.z()) && wet(level, to.x(), to.y() + 1, to.z()))
                && !(config.boat && boating.isReady(player) && isWaterAhead(from, to));
    }

    /** Whether the straight way there leads over so much open water that a boat is better. */
    private boolean isWaterAhead(Pos from, Pos to) {
        double dx = to.x() - from.x(), dz = to.z() - from.z(), far = Math.hypot(dx, dz);
        int wide = 0;
        for (int d = 0; d < Math.min(far, WATER_LOOK); d += WATER_STEP) {
            int x = (int) Math.round(from.x() + dx * d / far), z = (int) Math.round(from.z() + dz * d / far);
            BlockPos top = new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, z);
            wide = Shores.isInOpenWater(level, new Pos(x, top.getY(), z)) ? wide + WATER_STEP : 0;
            if (wide >= WIDE_WATER) {
                return true;
            }
        }
        return false;
    }

    /** Has Baritone begin the trip, or the next part of it. */
    private void embark(LocalPlayer player) {
        skills = skills(player, target);
        view = now(player);
        Pos start = startOf(player, view, skills);
        boolean first = !climbed && target.limit() == 0;
        climbing = first && isBuried(player, start, goal.place(start));
        Goal way = climbing ? new Goal.Surface(view::surface, goal) : first ? ashore(start, goal.place(start)) : null;
        climbing = way != null;
        announced = false;
        pilot.head(player, way == null ? goal : way, target.limit() > 0);
        PathwalkerClient.LOGGER.info("Baritone takes the trip to {} from {}{}", target.name(), start, climbing ? ", into the open first" : "");
    }

    private void drive(Minecraft client, LocalPlayer player) {
        release(client);
        Pilot.State state = pilot.drive(client, player);
        path = pilot.path();
        index = pilot.index();
        switch (state) {
            case SEARCHING -> floatUp(client, player);
            case GOING -> {
                view = now(player);
                edgeTicks = 0;
                announce(path.end());
                watchRoute(client, player);
            }
            case ARRIVED -> {
                if (climbing) {
                    climbing = false;
                    climbed = true;
                    pilot.turnTo(player, goal);
                    return;
                }
                Pos at = feet(player), end = goal.reached(at.x(), at.y(), at.z()) ? at : pilot.feet();
                Move last = end.y() == at.y() ? Move.WALK : player.isInWater() ? end.y() > at.y() ? Move.SWIM_UP : Move.SWIM_DOWN
                        : end.y() > at.y() && player.onClimbable() ? Move.CLIMB_UP : Move.WALK;
                drop();
                view = now(player);
                // Baritone is content with being on the right block, or nearly that high up on a vine. The rest is up to the usual last step.
                skills = skills(player, target);
                path = new Path(List.of(new Step(at, Move.START), new Step(end, last)), goal.reached(end.x(), end.y(), end.z()));
                index = 0;
                idleTicks = 0;
                announce(end);
            }
            case LOST -> lose(player);
        }
    }

    /** Has Baritone look for another way when this one has changed for the worse. */
    private void watchRoute(Minecraft client, LocalPlayer player) {
        if (pilot.isDropping()) {
            return;
        }
        if (path != watched) {
            watched = path;
            odd.clear();
            for (int i = 1; i < path.steps().size(); i++) {
                odd.set(i, path.broken(view::now, i - 1, 1) >= 0);
            }
        }
        for (int i = index + 1; i < Math.min(path.steps().size(), index + 1 + CHECKED); i++) {
            if (!odd.get(i) && path.broken(view::now, i - 1, 1) >= 0) {
                PathwalkerClient.LOGGER.info("The way is not safe any more at {}, planning again", path.steps().get(i));
                flowingUntil = level.getGameTime() + FLOW_TICKS;
                pilot.again();
                brake(client);
                return;
            }
        }
        if (config.avoid && !climbing && !(job instanceof HuntJob) && target.isWary() && ++watchTicks >= WATCH) {
            Risks now = Risks.around(player);
            boolean dodge = now.isNewOn(path, index, player, risks);
            // Don't search all the time when there is no way round.
            watchTicks = dodge ? WATCH - LOOK_AGAIN : 0;
            if (dodge) {
                PathwalkerClient.LOGGER.info("A monster has turned up on the way at {}, planning again", player.position());
                pilot.again();
            }
        }
    }

    /** Lets the job know where the route leads. */
    private void announce(Pos end) {
        if (!announced && !climbing && path.complete() && job != null && back == null) {
            job.planned(end);
        }
        announced |= path.complete();
    }

    /** When Baritone finds no way. */
    private void lose(LocalPlayer player) {
        Pos at = feet(player), to = goal.place(at);
        boolean edge = !view.now(to).loaded();
        PathwalkerClient.LOGGER.info("Baritone found no way to {} from {}", target.name(), at);
        drop();
        climbing = false;
        if (edge && edgeTicks < EDGE_WAIT) {
            // Where the loaded area ends, the next chunks may be on their way.
            edgeTicks += EDGE_RETRY;
        }
        lostAt = player.position();
    }

    /** The world for the search, with the monsters that are there now. */
    WorldView routeView(LocalPlayer player) {
        Risks before = risks;
        WorldView now = survey(player, target);
        // That is about what the route takes into account.
        risks = path == null ? risks : before;
        return now;
    }

    /** What there is to place on the way. */
    List<Item> scaffold(LocalPlayer player) {
        return target != null && target.mayPlace() ? Scaffold.items(player, config, this::reserved) : List.of();
    }

    /** The slot with the block to place next, or -1. */
    int scaffoldSlot(LocalPlayer player) {
        return target != null && target.mayPlace() ? Scaffold.slot(player, config, this::reserved) : -1;
    }

    ClientLevel level() {
        return level;
    }

    /** The world as it is, with what belongs to the target taken for unbreakable. */
    WorldView now(LocalPlayer player) {
        return look(player, target == null ? state -> false : target.keep());
    }

    /** Whether the rules allow breaking a block on the way. */
    boolean mayBreak(LocalPlayer player, BlockPos pos, BlockState state) {
        WorldView now = now(player);
        Cell cell = now.now(pos.getX(), pos.getY(), pos.getZ());
        if (cell.breakTicks() == Cell.NEVER && !(cell.passable() && now.mayClear(state, pos))) {
            return false;
        }
        for (Direction side : Direction.values()) {
            // Lava that this block holds back would come out.
            if (side != Direction.DOWN && !cell.passable() && level.getFluidState(pos.relative(side)).is(FluidTags.LAVA)) {
                return false;
            }
        }
        return true;
    }

    /** Whether the rules allow placing a block there on the way. */
    boolean mayPlace(LocalPlayer player, BlockPos pos) {
        return now(player).canPlace(pos.getX(), pos.getY(), pos.getZ());
    }

    /** Gets the player ready to go on breaking a block on the way. */
    void breaking(LocalPlayer player, BlockPos pos, BlockState state) {
        Tools.equip(Minecraft.getInstance(), state, job == null ? Tools.Want.NOTHING : job.want(state));
        rush(Minecraft.getInstance(), player);
        striking = true;
        if (job != null) {
            job.digging(pos);
        }
    }

    /** A door or gate is being opened on the way. */
    void opening(BlockPos pos, BlockState state) {
        doors.add(pos, state);
    }

    /** A block was placed on the way. */
    void placed(BlockPos pos) {
        if (job != null) {
            job.placed(pos);
        }
    }

    /** What the walker is busy with, for the log. */
    String state() {
        return "target " + (target == null ? null : target.name()) + ", goal " + (goal != null) + ", path "
                + (path == null ? null : index + " of " + path.steps().size() + (index < path.steps().size() ? " " + path.steps().get(index) : ""))
                + ", search " + (search != null) + ", idle " + idleTicks + ", failures " + failures + ", waited " + waited
                + ", mining " + miningPos + ", pausing " + pausing + ", fled " + fled + ", refuge " + refuge;
    }

    private static Pos body(LocalPlayer player) {
        return new Pos(Mth.floor(player.getX()), Mth.floor(player.getY() + 0.2), Mth.floor(player.getZ()));
    }

    /** Whether the player is in lava or fire, on a block that burns, or the like. Being on the brim of a safe block is fine. */
    private boolean isInTrouble(LocalPlayer player, WorldView now) {
        if (player.isSpectator() || player.getVehicle() != null || player.getAbilities().invulnerable) {
            return false;
        }
        if (player.isInLava()) {
            return true;
        }
        if (!player.onGround()) {
            return false;
        }
        Cell in = now.now(body(player));
        BlockPos on = player.getOnPos();
        return in.passable() && in.danger() || now.now(on.getX(), on.getY(), on.getZ()).danger();
    }

    /** Whether the player is in lava or the like and there is a way out, so that going on is better than handing over. */
    private boolean canFlee(LocalPlayer player) {
        WorldView now = look(player);
        return isInTrouble(player, now) && !pathwalker.core.Refuge.way(now::now, body(player), REFUGE_REACH).isEmpty();
    }

    /**
     * Gets the player out of lava, fire, powder snow and the like, where a blow or a slip can put them and from where the
     * usual search knows no steps. This comes before everything else. True while it is going on.
     */
    private boolean flee(Minecraft client, LocalPlayer player) {
        WorldView now = look(player);
        if (player.isInPowderSnow && player.getVehicle() == null && !player.isSpectator()) {
            // There is no swimming or jumping out of that, so away with it. What is left is a hole like any other.
            for (BlockPos pos : List.of(BlockPos.containing(player.getEyePosition()), player.blockPosition())) {
                if (level.getBlockState(pos).is(Blocks.POWDER_SNOW) && now.now(pos.getX(), pos.getY(), pos.getZ()).breakTicks() != Cell.NEVER) {
                    view = view == null ? now : view;
                    if (dig(client, player, pos, Tools.Want.NOTHING, false)) {
                        fled = true;
                        return true;
                    }
                }
            }
        }
        if (!isInTrouble(player, now)) {
            refuge = null;
            return false;
        }
        Pos at = body(player);
        if (refuge == null || refugeAge++ >= REFUGE_TICKS || !refuge.isEmpty() && refuge.get(0).equals(at)) {
            if (refuge == null) {
                PathwalkerClient.LOGGER.info("In lava or the like at {}, getting out first", player.position());
            }
            refuge = pathwalker.core.Refuge.way(now::now, at, REFUGE_REACH);
            refugeAge = 0;
        }
        if (refuge.isEmpty()) {
            // Nowhere to go within reach. Whatever was going on is as good as anything.
            return false;
        }
        if (!fled) {
            fled = true;
            pilot.force();
            release(client);
            eating.stop(client);
            if (client.gameMode.isDestroying()) {
                client.gameMode.stopDestroyBlock();
            }
        }
        Pos next = refuge.get(0);
        Options keys = client.options;
        steer(keys, player, next.x() + 0.5, next.z() + 0.5);
        boolean liquid = player.isInLava() || player.isInWater();
        press(keys.keyJump, liquid || next.y() > at.y() && player.onGround());
        press(keys.keyShift, false);
        press(keys.keySprint, false);
        press(keys.keyAttack, false);
        press(keys.keyUse, false);
        return true;
    }

    /** Gets the player out from under sand or gravel that came down on them. True while that is going on. */
    private boolean digOut(Minecraft client, LocalPlayer player) {
        BlockPos feet = player.blockPosition();
        for (BlockPos pos : List.of(BlockPos.containing(player.getEyePosition()), feet)) {
            if (!(level.getBlockState(pos).getBlock() instanceof FallingBlock)) {
                continue;
            }
            WorldView now = look(player);
            if (now.now(pos.getX(), pos.getY(), pos.getZ()).breakTicks() == Cell.NEVER) {
                continue;
            }
            view = view == null ? now : view;
            if (dig(client, player, pos, Tools.Want.NOTHING, false)) {
                idleTicks = 0;
                return true;
            }
        }
        return false;
    }

    /**
     * Whether to wait until the player closes this screen: when they use a chest or something else that they have to
     * stay with, or when the job needs the inventory for itself.
     */
    private boolean isPausedBy(Screen screen, LocalPlayer player) {
        if (screen == null || job != null && job.isUsing(screen)) {
            return false;
        }
        boolean stays = player.containerMenu != player.inventoryMenu && !(screen instanceof CreativeModeInventoryScreen)
                || screen instanceof AbstractSignEditScreen || screen instanceof LevelLoadingScreen || player.isSleeping();
        return config.pauseOnScreen || stays || target == null && job != null && !job.worksBehindScreen();
    }

    private static boolean breathesWater(LocalPlayer player) {
        return player.getAbilities().invulnerable || player.hasEffect(MobEffects.WATER_BREATHING)
                || player.hasEffect(MobEffects.CONDUIT_POWER);
    }

    /** How long the next path may keep the player's head under water. */
    private static double air(LocalPlayer player) {
        return breathesWater(player) ? Double.POSITIVE_INFINITY : Math.max(0, player.getMaxAirSupply() - SPARE_AIR);
    }

    /** Drops everything to swim up when air runs low. True while that is going on. */
    private boolean surface(Minecraft client, LocalPlayer player) {
        if (breathesWater(player)) {
            surfacing = false;
            return false;
        }
        if (!surfacing && player.isUnderWater() && !(pilot.busy() && player.getAirSupply() > RISE_SPARE) && (player.getAirSupply() < Math.max(LOW_AIR, ticksToAir(player))
                || target == null && player.getAirSupply() < LOW_AIR_COVERED && isCovered(look(player), feet(player)))) {
            surfacing = true;
            gasps++;
            pilot.force();
            gasping = findAir(player);
            wentRound = gasping;
            PathwalkerClient.LOGGER.info("Low on air at {}, {}", player.position(),
                    gasping ? "going round to the air at " + path.end() : "going straight up");
        }
        if (!surfacing) {
            return false;
        }
        if (gasping && path != null && player.isUnderWater()
                && (player.getAirSupply() > 0 || path.steps().size() - index <= LAST_STROKES)) {
            follow(client, player);
            return true;
        }
        gasping = false;
        release(client);
        if (player.getAirSupply() <= 0) {
            handOver(client, "Stopped: you are out of air and I can't reach the surface. You have control.");
        } else if (player.getAirSupply() >= player.getMaxAirSupply()) {
            surfacing = false;
            displaced = wentRound;
            anchor = wentRound ? null : anchor;
            failures += goal == null ? 0 : 1;
            drop();
        } else {
            press(client.options.keyJump, player.isInWater());
            if (target == null && anchor != null && !wentRound && player.isInWater() && flatDistance(player, anchor) < WASHED_AWAY) {
                steer(client.options, player, anchor.x, anchor.z);
            }
        }
        return true;
    }

    /** How often the player has had to go up for air so far. */
    int gasps() {
        return gasps;
    }

    /** How much air it takes to swim straight up from here, with some to spare. */
    private int ticksToAir(LocalPlayer player) {
        return RISE_SPARE + RISE_TICKS * (surfaceAt(look(player), player.getX(), feet(player).y(), player.getZ()) - feet(player).y());
    }

    /** Whether swimming straight up doesn't lead to the air. */
    private static boolean isCovered(WorldView view, Pos from) {
        int y = from.y();
        while (view.now(from.x(), y, from.z()).water()) {
            y++;
        }
        Cell above = view.now(from.x(), y, from.z());
        return !above.passable() || above.danger();
    }

    /** Looks for the quickest way to breathe when there is something overhead. False when it is straight up. */
    private boolean findAir(LocalPlayer player) {
        view = look(player);
        Pos start = feet(player);
        if (!isCovered(view, start)) {
            return false;
        }
        Skills now = new Skills(config.maxFall, false, canParkour(player), Double.POSITIVE_INFINITY, Set.copyOf(refused)::contains);
        Search way = new Search(new SearchWorld(view), start, new Goal.Air(), now, AIR_NODES, 1);
        if (way.advance(AIR_NANOS) != Search.Status.FOUND) {
            return false;
        }
        drop();
        skills = now;
        // Not the end of the trip.
        path = new Path(way.path().steps(), false);
        index = 0;
        idleTicks = 0;
        return true;
    }

    /** Whether there are only a few places to go to, such as on top of a pillar, and a deeper fall would do little harm. */
    private boolean isStranded(LocalPlayer player) {
        return skills.mount() == null && search.status() == Search.Status.NO_PATH && !search.sawUnloaded()
                && skills.maxFall() <= config.maxFall && player.getHealth() >= HEALTHY && !(target instanceof Target.Perch)
                && (search.expanded() < ISLAND || skills.blocks() > 0 && isIsland(player));
    }

    /** Whether there are only a few places to go to without placing blocks. With them it looks at many more in the air around. */
    private boolean isIsland(LocalPlayer player) {
        Skills walking = new Skills(skills.maxFall(), skills.bucket(), skills.parkour(), skills.maxSubmerged(), skills.refused(), 0, skills.boat());
        Search around = new Search(new SearchWorld(view), startOf(player, view, skills), goal, walking, ISLAND, 1);
        return around.advance(ISLAND_NANOS) == Search.Status.NO_PATH && !around.sawUnloaded();
    }

    private Skills skills(LocalPlayer player, Target target) {
        Mount mount = Riding.mount(player);
        if (mount != null) {
            return new Skills(mount, Set.copyOf(refused)::contains);
        }
        boolean unhurt = player.getAbilities().invulnerable;
        Skills all = new Skills(unhurt ? 100 : config.maxFall, config.bucket && !unhurt && BucketLanding.ready(player),
                canParkour(player) && failures < CAREFUL_FAILURES, air(player), refusals(),
                target.mayPlace() ? Scaffold.count(player, config, this::reserved) : 0, config.boat && boating.isReady(player));
        return hasBreakPause() ? all : all.withoutPause();
    }

    /** Leaps that went wrong before, and while a tree is cut those onto its leaves high up, which may be gone before the player lands. */
    private Predicate<Leap> refusals() {
        Set<Leap> known = Set.copyOf(refused);
        ClientLevel in = level;
        return !isFelling() ? known::contains : leap -> known.contains(leap) || isShaky(in, leap.to());
    }

    boolean isFelling() {
        return job != null && job.isFelling();
    }

    private static boolean isShaky(ClientLevel level, Pos to) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(to.x(), to.y() - 1, to.z());
        BlockState ground = level.getBlockState(p);
        if (!ground.is(BlockTags.LEAVES) || ground.getValueOrElse(LeavesBlock.PERSISTENT, false)) {
            return false;
        }
        for (int i = 0; i < SHORT_FALL; i++) {
            if (!level.getBlockState(p.move(Direction.DOWN)).getCollisionShape(level, p).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** Whether the game's pause after every block is to be kept. Others may be playing in a world that is not the player's own. */
    boolean hasBreakPause() {
        Minecraft client = Minecraft.getInstance();
        return config.breakPause || !client.hasSingleplayerServer() || client.getSingleplayerServer().isPublished();
    }

    /** A search from where the player is, only to learn how long the way to a target would take. */
    SearchTask scout(LocalPlayer player, Target to, Goal goal, int maxNodes) {
        WorldView from = survey(player, to);
        Skills now = skills(player, to);
        return new SearchTask(from, startOf(player, from, now), goal, false, now, maxNodes, 1);
    }

    /** What is needed for the job is only placed when there is no other way. The job gets more of it later. */
    private int reserved(Item item) {
        return job == null || spending ? 0 : job.reserved(item);
    }

    /** Whether the player only carries this from one place to another. Not when there is some of the player's own among it. */
    static boolean isCargo(LocalPlayer player, ItemStack stack) {
        Job job = PathwalkerClient.walker == null ? null : PathwalkerClient.walker.job;
        int cargo = job == null || stack.isEmpty() ? 0 : job.cargo(stack);
        return cargo > 0 && player.getInventory().getNonEquipmentItems().stream().filter(other -> ItemStack.isSameItemSameComponents(other, stack))
                .mapToInt(ItemStack::getCount).sum() <= cargo;
    }

    boolean canParkour(LocalPlayer player) {
        return config.parkour && config.sprint && (job == null || job.mayLeap()) && !player.isMobilityRestricted()
                && (player.getFoodData().hasEnoughFood() || player.getAbilities().mayfly)
                && !player.hasEffect(MobEffects.SLOW_FALLING) && !player.hasEffect(MobEffects.LEVITATION)
                && Motion.walkSpeed(player) > 0.0999 && player.getAttributeValue(Attributes.JUMP_STRENGTH) > 0.4199;
    }

    private void plan(Minecraft client) {
        if (!pilot.engaged()) {
            drop();
        }
        goal = target.locate(client.player);
        if (goal != null) {
            if (pilot.engaged() && !climbing) {
                // Most of the route is still good when somebody has taken a few steps.
                announced = false;
                pilot.turnTo(client.player, goal);
            }
            return;
        }
        drop();
        if (target.lookFurther(client)) {
            Status.progress(client, target.progress());
            return;
        }
        if (target.failure() != null) {
            fail(client, target.failure());
            return;
        }
        String where = config.maxRange > 0 ? " within " + config.maxRange + " blocks."
                : client.hasSingleplayerServer() ? "." : " in the part of the world the server has sent so far.";
        fail(client, "Couldn't find " + target.name() + where);
    }

    private void think(Minecraft client, LocalPlayer player) {
        if (search == null) {
            if (edgeTicks > 0 && edgeTicks++ % EDGE_RETRY != 0) {
                return;
            }
            if (!player.onGround() && !player.isInWater() && !player.onClimbable() && !player.isPassenger()) {
                return;
            }
            view = survey(player, target);
            skills = skills(player, target);
            Pos start = startOf(player, view, skills);
            boolean close = goal.estimate(start.x(), start.y(), start.z()) < CLOSE;
            int most = target.limit() > 0 ? target.limit() : close ? CLOSE_NODES : MAX_NODES;
            boolean first = !climbed && skills.mount() == null && target.limit() == 0;
            climbing = first && isBuried(player, start, goal.place(start));
            Goal.Ashore ashore = first && !climbing ? ashore(start, goal.place(start)) : null;
            climbing |= ashore != null;
            search = ashore != null ? new SearchTask(view, start, ashore, false, skills, MAX_NODES, GREED)
                    : climbing ? new SearchTask(view, start, goal, true, skills, MAX_NODES, GREED)
                    : new SearchTask(view, start, goal, false, skills, most, close ? 1 : GREED);
        }
        if (!search.work(SEARCH_NANOS)) {
            if (search.ticks() >= THINKING_TICKS && !climbing && target.limit() == 0 && search.maxNodes() > CLOSE_NODES) {
                setOff(player);
            }
            return;
        }
        if (search.failed()) {
            search = null;
            return;
        }
        if (search.status() == Search.Status.LIMIT && target.limit() == 0 && search.maxNodes() == CLOSE_NODES
                && search.expanded() >= CLOSE_NODES) {
            search = new SearchTask(view, startOf(player, view, skills), goal, false, skills, MAX_NODES, GREED);
            return;
        }
        if (search.status() == Search.Status.NO_PATH && !search.sawUnloaded() && !spending && target.mayPlace() && skills.mount() == null
                && Scaffold.count(player, config, item -> 0) > Scaffold.count(player, config, this::reserved)) {
            spending = true;
            search = null;
            return;
        }
        if (isStranded(player)) {
            // A few hearts at most, and better than staying up there.
            PathwalkerClient.LOGGER.info("Stuck at {}, so falls of {} blocks are fine", player.position(), config.maxFall + DEEPER);
            Skills deeper = new Skills(config.maxFall + DEEPER, skills.bucket(), skills.parkour(), skills.maxSubmerged(), skills.refused(), skills.blocks(), skills.boat());
            skills = skills.pause() ? deeper : deeper.withoutPause();
            search = new SearchTask(view, startOf(player, view, skills), goal, false, skills, search.maxNodes(), 1);
            return;
        }
        Path found = search.path();
        int expanded = search.expanded(), took = search.ticks();
        boolean edge = search.sawUnloaded();
        int wait = search.isGoalUnloaded() ? EDGE_WAIT : EDGE_LOOK;
        if (target.limit() > 0 && (found == null || !found.complete())) {
            search = null;
            fail(client, "Couldn't find a way to " + target.name() + ".");
            return;
        }
        search = null;
        if (climbing) {
            // Out in the open this is not needed again. When there is no way out, neither.
            climbed = found == null || found.complete();
            if (found == null) {
                return;
            }
            found = new Path(found.steps(), false);
        }
        if (found == null && edge && edgeTicks < wait) {
            // Standing where the loaded area ends: give the next chunks a moment to arrive.
            edgeTicks = Math.max(1, edgeTicks);
            return;
        }
        edgeTicks = 0;
        if (found != null && !found.complete() && deadEnds.merge(area(found.end()), 1, Integer::sum) > MAX_RETURNS) {
            // Every part of a long trip ends closer to the goal, so being sent here again and again leads nowhere.
            found = null;
        }
        if (found == null && skills.mount() != null) {
            leaveHorse(client, player);
            return;
        }
        if (found == null) {
            if (target.skip()) {
                deadEnds.clear();
                plan(client);
            } else {
                fail(client, "Couldn't find a way to " + target.name() + "." + areaNote(client, player));
            }
            return;
        }
        Pos end = found.end();
        if (failures > MAX_FAILURES) {
            if (skills.mount() != null) {
                leaveHorse(client, player);
                return;
            }
            fail(client, "Gave up: I keep getting stuck on the way to " + target.name() + ".");
            return;
        }
        PathwalkerClient.LOGGER.info("Path to {}: {} steps, ends at {}, complete: {}, {} positions searched in {} ticks",
                target.name(), found.steps().size(), end, found.complete(), expanded, took);
        path = found;
        index = 0;
        idleTicks = 0;
        aimFailures = 0;
        if (job != null && back == null && found.complete()) {
            job.planned(end);
        }
    }

    /** Goes on without the horse when that is not far, since the horse can't get any closer. */
    private void leaveHorse(Minecraft client, LocalPlayer player) {
        Pos at = feet(player), to = goal.place(at);
        if (Math.hypot(to.x() - at.x(), to.z() - at.z()) > WALKING_DISTANCE) {
            fail(client, "The horse can't get any closer to " + target.name() + ". To go on without it, get off and use the command again.");
            return;
        }
        say(client, "The horse can't get any closer to " + target.name() + ", so I walk from here. It stays at "
                + at.x() + " " + at.y() + " " + at.z() + ".", ChatFormatting.YELLOW);
        dismounting = true;
        failures = 0;
        edgeTicks = 0;
        deadEnds.clear();
        refused.clear();
        drop();
    }

    /** Begins to walk to the closest point that a long search has found so far. The search goes on meanwhile. */
    private void setOff(LocalPlayer player) {
        Path found = search.preview();
        if (found == null || deadEnds.merge(area(found.end()), 1, Integer::sum) > MAX_RETURNS) {
            return;
        }
        PathwalkerClient.LOGGER.info("Setting off to {} with {} steps to {} while still searching", target.name(),
                found.steps().size(), found.end());
        path = found;
        index = 0;
        idleTicks = 0;
        aimFailures = 0;
        hasty = true;
        ahead = search;
        search = null;
        rejoining = true;
        dodging = false;
        aheadSkills = skills;
        aheadView = view;
    }

    private static Pos area(Pos p) {
        return new Pos(p.x() >> 2, p.y() >> 2, p.z() >> 2);
    }

    private boolean canGlide(LocalPlayer player) {
        return config.elytra && target.limit() == 0 && gliding.isWanted(player, goal);
    }

    /** Whether the player is deep in the ground while the goal is at the surface, and not right above. */
    private boolean isBuried(LocalPlayer player, Pos start, Pos to) {
        if (!config.surfaceFirst || level.dimensionType().hasCeiling()
                || Math.hypot(to.x() - start.x(), to.z() - start.z()) < BENEATH) {
            return false;
        }
        Goal.Heights heights = view::surface;
        // To fly, the player has to get out in any case.
        boolean outside = canGlide(player) || goal instanceof Goal.Column || goal instanceof Goal.Within w && w.open() || (view.now(to).loaded()
                ? to.y() >= heights.around(to.x(), to.z()) - SHALLOW : to.y() >= level.getSeaLevel() - SHALLOW);
        return outside && start.y() <= heights.around(start.x(), start.z()) - DEEP;
    }

    /** Where to go first to dig for something below a lake or the sea, or null when the player isn't out on the water or it isn't. */
    private Goal.Ashore ashore(Pos start, Pos to) {
        if (!config.breaking || level.dimensionType().hasCeiling() || !Shores.isInOpenWater(level, start)
                || to.y() >= view.surface(to.x(), to.z()) - SHALLOW && !Shores.isInOpenWater(level, new Pos(to.x(), view.surface(to.x(), to.z()) - 1, to.z()))
                || Shores.isInOpenWater(level, to) || Shores.isInOpenWater(level, new Pos(to.x(), to.y() + 1, to.z()))
                || Target.Block.isSunken(Minecraft.getInstance().player, to)) {
            return null;
        }
        Pos landing = new Shores(level, new BlockPos(start.x(), start.y(), start.z())).landing(start, to);
        if (landing != null) {
            PathwalkerClient.LOGGER.info("Going ashore at {} to dig to {}", landing, to);
        }
        return landing == null ? null : new Goal.Ashore(landing);
    }

    /**
     * While still walking, looks for the next part of a long trip, or for a way round a monster that has turned up.
     * That begins a few steps ahead of the player if possible, since the end of the current part may be a dead end.
     */
    private void planAhead(LocalPlayer player) {
        if (gasping || climbing && !climbed) {
            return;
        }
        List<Step> steps = path.steps();
        if (ahead == null) {
            if (aheadWait > 0) {
                aheadWait--;
                return;
            }
            dodging = false;
            if (path.complete() || !hasty && steps.size() - index > AHEAD) {
                dodging = config.avoid && !climbing && ++watchTicks >= WATCH && !(job instanceof HuntJob) && target.isWary()
                        && Risks.around(player).isNewOn(path, index, player, risks);
                if (watchTicks >= WATCH) {
                    // Don't search all the time when there is no way round.
                    watchTicks = dodging ? WATCH - LOOK_AGAIN : 0;
                }
                if (!dodging) {
                    return;
                }
            }
            // On the way into the open, the rest begins there. From down here it might lead back into the ground.
            int start = (fromEnd || climbing) && !dodging ? steps.size() - 1 : junction(steps);
            rejoining = start < steps.size() - 1;
            if (dodging && !rejoining) {
                return;
            }
            aheadSkills = skills(player, target);
            aheadView = survey(player, target);
            ahead = new SearchTask(aheadView, steps.get(start).pos(), goal, false, aheadSkills, MAX_NODES, GREED);
        }
        if (!ahead.work(AHEAD_NANOS)) {
            return;
        }
        if (ahead.failed()) {
            ahead = null;
            return;
        }
        if (runner.flying() || landing.falling() || riding.isJumping() || index + 1 < steps.size() && (steps.get(index + 1).move() == Move.LEAP
                || steps.get(index + 1).move().places())) {
            // Not in the middle of a jump.
            return;
        }
        Path found = ahead.path();
        ahead = null;
        if (rejoining) {
            if (found == null || !found.complete() && (path.complete() || !isCloser(found.end(), path.end()))) {
                // Nothing better from here. Perhaps there is from the end.
                hasty = false;
                fromEnd = !dodging;
                return;
            }
            Path joined = path.join(index, found);
            if (joined == null) {
                // The player was faster and has passed the junction.
                lead *= 2;
                fromEnd = lead > MAX_LEAD && !dodging;
                aheadWait = lead > MAX_LEAD ? LOOK_AGAIN : 0;
                lead = lead > MAX_LEAD ? LEAD : lead;
                return;
            }
            PathwalkerClient.LOGGER.info("Changed over to a path {} at {}, {} steps, ends at {}, complete: {}",
                    dodging ? "round a monster" : "found on the way", player.position(), joined.steps().size(),
                    joined.end(), joined.complete());
            path = joined;
        } else {
            fromEnd = false;
            if (found == null) {
                aheadWait = LOOK_AGAIN;
                return;
            }
            path = path.join(index, found);
        }
        riding.changed();
        lead = LEAD;
        hasty = false;
        climbing = false;
        skills = aheadSkills;
        view = aheadView;
        index = 0;
        failures = 0;
        if (job != null && back == null && path.complete()) {
            job.planned(path.end());
        }
    }

    private boolean isCloser(Pos a, Pos b) {
        double now = goal.estimate(a.x(), a.y(), a.z()), before = goal.estimate(b.x(), b.y(), b.z());
        return dodging ? now <= before : now < before;
    }

    /** The first step far enough ahead at which another path may begin, or else the last. */
    private int junction(List<Step> steps) {
        // Such a search takes no time, and later may be too late to get round a monster.
        for (int i = index + (dodging ? lead / 2 : lead); i < steps.size() - 1; i++) {
            Pos p = steps.get(i).pos();
            // The search would not know that there is a block to stand on by then, or how much air is left.
            if (!steps.get(i).move().places() && !steps.get(i + 1).move().places() && !view.now(p.x(), p.y() + 1, p.z()).water()) {
                return i;
            }
        }
        return steps.size() - 1;
    }

    /** Points out a protected area at either end of the journey, since that may be why there is no way. */
    private String areaNote(Minecraft client, LocalPlayer player) {
        Pos from = feet(player), to = goal.place(from);
        return waypoints.here(client).entrySet().stream()
                .filter(e -> e.getValue().isHere(client)
                        && (e.getValue().protects(from.x(), from.z()) || e.getValue().protects(to.x(), to.z())))
                .findFirst().map(e -> " I can't dig in the protected area around " + e.getKey() + ".").orElse("");
    }

    private void retry(LocalPlayer player) {
        PathwalkerClient.LOGGER.info("Planning again at {} after trouble with step {} of {}: {}", player.position(),
                index + 1, path.steps().size(), path.steps().subList(index, Math.min(index + 2, path.steps().size())));
        // Trouble in different places is not the same as being stuck in one.
        failures = player.position().closerThan(troublePlace, 16) ? failures + 1 : 1;
        if (failures >= SHUN_AFTER && player.position().closerThan(troublePlace, 1) && index < path.steps().size()) {
            // The same step from the same spot again: whatever is wrong there, a good player would try another way.
            java.util.Set<Pos> more = new java.util.HashSet<>(shunned);
            more.add(path.steps().get(index).pos());
            shunned = java.util.Set.copyOf(more);
        }
        troublePlace = player.position();
        drop();
    }

    /** Keeps the routes of the next minutes off things that were thrown away here. */
    void threw(LocalPlayer player, Item item) {
        thrown.add(new Thrown(player.level(), item, player.position(), player.level().getGameTime() + THROWN_TICKS));
    }

    private record Thrown(net.minecraft.world.level.Level level, Item item, Vec3 from, long until) {
        boolean is(net.minecraft.world.entity.item.ItemEntity thing) {
            return thing.getItem().is(item) && thing.position().closerThan(from, THROWN_RADIUS);
        }
    }

    /** The world for a new search, with the monsters that are there now. */
    private WorldView survey(LocalPlayer player, Target target) {
        // On a hunt there is no keeping away, and a short trip with a limit must not use that up on detours.
        risks = config.avoid && !(job instanceof HuntJob) && target.isWary() ? Risks.around(player) : Risks.NONE;
        long time = level.getGameTime();
        thrown.removeIf(t -> t.level != level || time > t.until);
        if (!thrown.isEmpty()) {
            risks = risks.andThings(player, thing -> thrown.stream().anyMatch(t -> t.is(thing)));
        }
        return look(player, target.keep()).avoiding(risks, level.getGameTime() < flowingUntil).shunning(shunned);
    }

    WorldView view() {
        return view;
    }

    /** Never to be tried again on this trip, since the player can't make it. */
    void refuse(Minecraft client, LocalPlayer player, Leap leap) {
        refused.add(leap);
        release(client);
        retry(player);
    }

    /** The same as {@link #follow} on a horse. */
    private void ride(Minecraft client, LocalPlayer player) {
        planAhead(player);
        index = riding.follow(client, player, path.steps(), index, view, skills.mount(), !path.complete());
        if (riding.hadTrouble()) {
            if (index + 1 < path.steps().size() && path.steps().get(index + 1).move() == Move.HURDLE) {
                refused.add(new Leap(path.steps().get(index).pos(), path.steps().get(index + 1).pos()));
            }
            release(client);
            retry(player);
        } else if (index == path.steps().size() - 1) {
            release(client);
            if (path.complete()) {
                arrive(client, player);
            } else {
                failures = 0;
                drop();
            }
        }
    }

    private void follow(Minecraft client, LocalPlayer player) {
        if (skills.mount() != null) {
            ride(client, player);
            return;
        }
        if (skills.boat() && !runner.flying() && !landing.falling()) {
            int at = boating.follow(client, player, path.steps(), index, view, skills.parkour(), !path.complete());
            if (at >= 0) {
                index = at;
                idleTicks = 0;
                planAhead(player);
                return;
            }
        }
        if (skills.parkour() && !runner.flying() && !canParkour(player)) {
            // Too hungry to sprint, for example.
            release(client);
            drop();
            return;
        }
        planAhead(player);
        boolean flew = runner.flying();
        if (landing.falling()) {
            idleTicks = 0;
        }
        if (runner.fly(client, player)) {
            return;
        }
        if (flew && (pausing || eating.isDue(player, canEat(player)))) {
            // Another jump would put it off once more.
            brake(client);
            return;
        }
        if (flew) {
            // The moment between two jumps is the time to change over to another path.
            planAhead(player);
        }
        List<Step> steps = path.steps();
        Runner.Run run = skills.parkour() ? runner.plan(player, steps, index, view, level) : null;
        if (run != null && run.index() > index) {
            index = run.index();
            idleTicks = 0;
        }
        advance(player, steps, run);
        if (index == steps.size() - 1) {
            release(client);
            if (path.complete()) {
                arrive(client, player);
            } else {
                // Every partial path ends closer to the goal than it began, so this is progress.
                failures = 0;
                drop();
            }
            return;
        }
        int broken = path.broken(view::now, index, CHECKED);
        if (broken >= 0 && !landing.falling()) {
            PathwalkerClient.LOGGER.info("The way is not safe any more at {}, planning again", steps.get(broken));
            flowingUntil = level.getGameTime() + FLOW_TICKS;
            halt(client);
            press(client.options.keyAttack, false);
            if (index == 0) {
                // Not even one step was possible since the last time, so don't go on like this for ever.
                retry(player);
                if (failures > MAX_FAILURES) {
                    fail(client, "Gave up: the way to " + where() + " keeps changing.");
                }
            } else {
                drop();
            }
            return;
        }
        Pos from = steps.get(index).pos();
        Step next = steps.get(index + 1);
        boolean onRun = run != null && run.aim() > index;
        if (!onRun && lost(player, from, next.pos()) || ++idleTicks > STUCK_TICKS) {
            if (idleTicks > STUCK_TICKS && (next.move() == Move.LEAP || next.move().places())) {
                // No room to run up, for example. Another way may be longer, but this one leads nowhere.
                refused.add(new Leap(from, next.pos()));
            }
            release(client);
            retry(player);
            if (failures > MAX_FAILURES) {
                fail(client, "Gave up: I keep getting stuck on the way to " + where() + ".");
            }
            return;
        }
        if (onRun && runner.run(client, player, steps, index, run, skills)) {
            return;
        }
        for (Pos p : next.clearance(from)) {
            Cell cell = view.now(p);
            if (cell.door()) {
                if (!passDoor(client, player, from, next.pos(), p)) {
                    return;
                }
            } else if (!cell.passable()) {
                if (cell.breakTicks() == Cell.NEVER) {
                    release(client);
                    retry(player);
                } else {
                    mine(client, player, p, cell, from);
                    if (striking && canPressOn(player, from, next)) {
                        // Up against the block, so that not a moment is lost once it is gone.
                        steer(client.options, player, next.pos().x() + 0.5, next.pos().z() + 0.5);
                    }
                }
                return;
            }
        }
        if (view.now(from).door() && !passDoor(client, player, from, next.pos(), from)) {
            return;
        }
        aimFailures = 0;
        press(client.options.keyAttack, false);
        if (settling(player, next.pos())) {
            halt(client);
            return;
        }
        if (next.move().places() && view.now(next.pos().x(), next.pos().y() - 1, next.pos().z()).passable()) {
            place(client, player, from, next);
            return;
        }
        if (next.move() == Move.LEAP && skills.parkour()) {
            runner.leap(client, player, new Leap(from, next.pos()));
            return;
        }
        move(client, player, from, next, steps);
    }

    /** Whether it is safe to keep walking while the way to the next step is being dug. */
    private boolean canPressOn(LocalPlayer player, Pos from, Step next) {
        Pos to = next.pos();
        if (next.move() != Move.WALK && next.move() != Move.UP || !player.onGround() || player.isInWater()) {
            return false;
        }
        Cell floor = view.now(to.x(), to.y() - 1, to.z());
        for (Direction d : Direction.values()) {
            // A stream that comes out of there would push the player about.
            if (view.now(to.x() + d.getStepX(), to.y() + d.getStepY(), to.z() + d.getStepZ()).water()
                    || view.now(to.x() + d.getStepX(), to.y() + 1 + d.getStepY(), to.z() + d.getStepZ()).water()) {
                return false;
            }
        }
        return floor.top() > 0 && !floor.danger() && !view.now(to.x(), to.y() + 1, to.z()).falling()
                && !view.now(to.x(), to.y() + 2, to.z()).falling() && !view.now(from).door();
    }

    /** Whether the step after this one goes on in the same direction and has to be dug first. */
    private boolean digsOn(List<Step> steps, int i) {
        if (i + 1 >= steps.size() || steps.get(i).move() != Move.WALK || steps.get(i + 1).move() != Move.WALK) {
            return false;
        }
        Pos a = steps.get(i - 1).pos(), b = steps.get(i).pos(), c = steps.get(i + 1).pos();
        return b.x() - a.x() == c.x() - b.x() && b.z() - a.z() == c.z() - b.z()
                && steps.get(i + 1).clearance(b).stream().anyMatch(p -> !view.now(p).passable() && !view.now(p).door());
    }

    /** Puts a block where the next step needs a floor: from the brink of the last one, or below the feet in a jump. */
    private void place(Minecraft client, LocalPlayer player, Pos from, Step next) {
        Options keys = client.options;
        Pos to = next.pos();
        BlockPos spot = new BlockPos(to.x(), to.y() - 1, to.z());
        boolean up = next.move() == Move.PILLAR;
        press(keys.keySprint, false);
        player.setSprinting(false);
        int slot = Scaffold.slot(player, config, this::reserved);
        if (slot < 0) {
            // Used up sooner than planned. Find a way without, or with what is left.
            release(client);
            retry(player);
            return;
        }
        Tools.hold(client, slot);
        steer(keys, player, from.x() + 0.5 + (to.x() - from.x()) * BRINK, from.z() + 0.5 + (to.z() - from.z()) * BRINK);
        press(keys.keyShift, !up);
        press(keys.keyJump, up && flatDistance(player, from) < 0.2);
        if (placeCooldown > 0) {
            return;
        }
        var piece = new House.Piece(spot, player.getMainHandItem().getItem(), s -> true, Set.of(), false);
        BlockHitResult hit = Placer.find(player, player.getEyePosition(), player.getBoundingBox(), piece, true);
        if (hit == null && player.getMainHandItem().getItem() instanceof BlockItem item) {
            // On top of a slab or a crafting table, for example.
            Placement.Click click = Placement.find(player, player.getEyePosition(), 0, player.getBoundingBox(), new Placement.Wish(spot,
                    item.getBlock().defaultBlockState(), player.getMainHandItem(), true), true);
            if (click != null) {
                press(keys.keyShift, !up || click.sneak());
                hit = !click.sneak() || player.isShiftKeyDown() ? click.hit() : null;
            }
        }
        if (hit != null) {
            face(player, hit.getLocation());
            client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
            placeCooldown = PLACE_PAUSE;
            if (job != null) {
                job.placed(spot);
            }
        }
    }

    /** True for as long as sand or gravel may still be coming down into a space that was just dug out. */
    private boolean settling(LocalPlayer player, Pos to) {
        AABB column = new AABB(to.x(), to.y(), to.z(), to.x() + 1, to.y() + 12, to.z() + 1);
        if (!level.getEntitiesOfClass(FallingBlockEntity.class, column).isEmpty()) {
            return true;
        }
        if (settleTicks > 0) {
            settleTicks--;
            return view.now(to.x(), to.y() + 2, to.z()).falling();
        }
        return false;
    }

    private void arrive(Minecraft client, LocalPlayer player) {
        if (target.isWaiting(player) && waited++ < MAX_WAIT) {
            // Under water, letting go would carry the player up and away.
            Pos end = path.end();
            steer(client.options, player, end.x() + 0.5, end.z() + 0.5);
            press(client.options.keyShift, !player.onGround() && player.getY() > end.y() + 0.2);
            return;
        }
        if (back != null && !feet(player).equals(back) && target instanceof Target.Place) {
            // Close enough to look for the way to the very place.
            head(client, goBack(player));
            return;
        }
        if (job != null) {
            endTrip(client);
            return;
        }
        Vec3 look = target.lookAt(player);
        if (look != null) {
            float[] angles = angles(player.getEyePosition(), look);
            player.setYRot(player.getYRot() + Mth.wrapDegrees(angles[0] - player.getYRot()));
            player.setXRot(angles[1]);
        }
        String name = target.name();
        done(client, "Arrived at " + name + ".");
    }

    /** Moves the index forward to the furthest nearby step the player is standing on. */
    private void advance(LocalPlayer player, List<Step> steps, Runner.Run run) {
        Pos feet = feet(player);
        int furthest = Math.max(index + 3, run == null ? 0 : run.last());
        for (int i = Math.min(furthest, steps.size() - 1); i > index; i--) {
            Pos p = steps.get(i).pos();
            boolean settled = player.onGround() || player.isInWater() || player.onClimbable()
                    || steps.get(i).move() == Move.CLIMB_UP && player.getY() >= p.y();
            settled &= !steps.get(i).move().places() || !view.now(p.x(), p.y() - 1, p.z()).passable();
            boolean onwards = run != null && i < run.last()
                    || skills.parkour() && i < steps.size() - 1 && steps.get(i + 1).move() == Move.LEAP || player.onGround() && digsOn(steps, i);
            // Not halfway in a doorway, where the door could not be closed.
            double reach = i == steps.size() - 1 ? config.closeDoors && doors.blocked(player) ? 0.2 : 0.3 : onwards ? 0.8 : 0.4;
            if (settled && p.equals(feet) && flatDistance(player, p) < reach
                    && (i < steps.size() - 1 || !slidesOff(player, p))) {
                index = i;
                idleTicks = 0;
                aimFailures = 0;
                return;
            }
        }
    }

    /** Whether the player is still so fast that they would come to rest on another block. */
    private static boolean slidesOff(LocalPlayer player, Pos p) {
        Vec3 rest = player.position().add(player.getDeltaMovement().scale(SLIDE));
        return player.onGround() && Math.max(Math.abs(rest.x - p.x() - 0.5), Math.abs(rest.z - p.z() - 0.5)) > 0.45;
    }

    private static boolean lost(LocalPlayer player, Pos a, Pos b) {
        double ax = a.x() + 0.5, az = a.z() + 0.5, dx = b.x() - a.x(), dz = b.z() - a.z();
        double px = player.getX() - ax, pz = player.getZ() - az;
        double length = dx * dx + dz * dz;
        double t = length == 0 ? 0 : Math.clamp((px * dx + pz * dz) / length, 0, 1);
        double off = Math.hypot(px - t * dx, pz - t * dz);
        double low = Math.min(a.y(), b.y());
        return off > 1.3 || player.getY() < low - 1.2 || player.getY() > Math.max(a.y(), b.y()) + 2;
    }

    private void move(Minecraft client, LocalPlayer player, Pos from, Step next, List<Step> steps) {
        Options keys = client.options;
        Pos to = next.pos();
        double x = to.x() + 0.5, z = to.z() + 0.5;
        BlockState landing = level.getBlockState(new BlockPos(to.x(), to.y(), to.z()));
        if (to.y() < from.y() && landing.getBlock() instanceof LadderBlock) {
            // Keep clear of the ladder's top edge, which is just wide enough to stand on, and of the floor on the other side.
            // There are 0.21 blocks between the two, and steering stops up to 0.08 short.
            x += landing.getValue(LadderBlock.FACING).getStepX() * 0.09;
            z += landing.getValue(LadderBlock.FACING).getStepZ() * 0.09;
        }
        double distance = flatDistance(player, to);
        boolean water = player.isInWater();
        boolean ground = player.onGround();
        boolean jump = false, sneak = false, sprint = false, careful = false, floating = false;

        switch (next.move()) {
            case WALK, DIAGONAL -> {
                sprint = config.sprint && !water && straightAhead(steps);
                // Brushing against a wall at the side is no reason to jump: on a brink that would lead over the edge.
                jump = water ? player.getY() < to.y() + 0.3 : ground && player.horizontalCollision
                        && idleTicks > (view.now(to.x(), to.y() - 1, to.z()).soft() ? FIELD_BLOCKED_TICKS : BLOCKED_TICKS);
                if (!water && !ground && player.onClimbable()) {
                    // From one vine to the next, or off the top of it. Letting go would mean sliding down on the way,
                    // below where the next vine may begin. Sneaking holds the player at this height.
                    jump = player.getY() < to.y() + 0.05;
                    sneak = !jump && player.getY() < to.y() + 0.25;
                }
                careful = !water && !ground && isBrinkAhead(player);
                if (water) {
                    if (isLow(from, to)) {
                        // Floating at the surface would bump the head.
                        jump = player.getY() < to.y();
                        sneak = player.getY() > to.y() + 0.1;
                    }
                    // Swim back to the line between the two steps, or a current may hold the player against a wall.
                    double dx = to.x() - from.x(), dz = to.z() - from.z();
                    double t = ((player.getX() - from.x() - 0.5) * dx + (player.getZ() - from.z() - 0.5) * dz) / Math.max(1, dx * dx + dz * dz);
                    double beside = Math.hypot(from.x() + 0.5 + t * dx - player.getX(), from.z() + 0.5 + t * dz - player.getZ());
                    // Pushing against a corner as well leaves too little strength to get back there.
                    boolean blocked = beside > OUT_OF_LINE
                            && !level.noCollision(player, player.getBoundingBox().move(Math.signum(dx) * 0.1, 0, Math.signum(dz) * 0.1));
                    t = Math.clamp(blocked ? t : t + 0.3, 0, 1);
                    x = from.x() + 0.5 + t * dx;
                    z = from.z() + 0.5 + t * dz;
                }
            }
            case UP -> {
                boolean below = player.getY() < to.y() - 0.6;
                // Coming down from high up would ruin a field. Out of water, the game lifts the player over the edge by itself.
                boolean gently = water && view.now(to.x(), to.y() - 1, to.z()).soft();
                boolean touching = player.horizontalCollision;
                // Pushing against the edge any longer would lift the player a second time, and touching it from high up too far.
                floating = gently && player.getY() < to.y()
                        && (player.getDeltaMovement().y > LIFTED || !touching && player.getY() > to.y() - GENTLE_DEPTH);
                jump = gently ? !floating && player.getY() < to.y() - (touching ? GENTLE_DEPTH : 1) : water || ground && below && distance < 1.35 && facing(player, x, z) < 25;
                careful = ground && !below;
                boolean east = to.x() != from.x();
                if (water && below && east != (to.z() != from.z())
                        && Math.abs(east ? z - player.getZ() : x - player.getX()) > OUT_OF_LINE) {
                    // Back in line first. Pushing against the edge as well leaves too little strength against a current.
                    x = east ? player.getX() : x;
                    z = east ? z : player.getZ();
                }
            }
            case LEAP -> {
                double done = Math.hypot(player.getX() - from.x() - 0.5, player.getZ() - from.z() - 0.5);
                jump = ground && done > 0.45 && distance > 1;
                careful = !ground && distance < 0.6;
            }
            case DROP -> {
                careful = distance < 0.7 || !ground;
                if (!ground && player.onClimbable() && player.getY() > from.y() + 0.15 && !view.now(to.x(), from.y() + 2, to.z()).passable()) {
                    // The head is still beside the ceiling there. Pushing against it would only lead up the ladder again.
                    x = player.getX();
                    z = player.getZ();
                }
                sneak = water && !ground && player.getY() > to.y() + 0.2;
            }
            case DIG_DOWN -> careful = true;
            case CLIMB_DOWN -> {
                careful = true;
                // Scaffolding holds the player up until they sneak.
                sneak = landing.is(Blocks.SCAFFOLDING);
            }
            case SWIM_DOWN -> {
                careful = true;
                // On a ledge that would only keep the player from slipping off it.
                sneak = !ground && player.getY() > to.y() + 0.2;
            }
            case SWIM_UP, CLIMB_UP -> {
                careful = true;
                jump = true;
            }
            case BRIDGE, PILLAR -> careful = true;
            case START -> { }
        }

        if (careful) {
            steer(keys, player, x, z);
        } else {
            float[] angles = angles(player.position(), new Vec3(x, player.getY(), z));
            turn(player, angles[0], 12);
            boolean forward = facing(player, x, z) < 30 && !floating;
            press(keys.keyUp, forward);
            press(keys.keyDown, false);
            press(keys.keyLeft, false);
            press(keys.keyRight, false);
        }
        press(keys.keyJump, jump);
        press(keys.keyShift, sneak);
        press(keys.keySprint, sprint);
        if (!sprint && player.isSprinting()) {
            player.setSprinting(false);
        }
    }

    /** Whether the player, who is in the air, would come down somewhere without a floor at this speed. */
    private boolean isBrinkAhead(LocalPlayer player) {
        Vec3 there = player.position().add(player.getDeltaMovement().multiply(AIR_TICKS, 0, AIR_TICKS));
        int x = Mth.floor(there.x), y = Mth.floor(player.getY()), z = Mth.floor(there.z);
        for (int depth = 0; depth <= SHORT_FALL; depth++) {
            if (!view.now(x, y - depth, z).passable()) {
                return false;
            }
        }
        return true;
    }

    /** Whether there is no room above the head on the way from one step to the next. */
    private boolean isLow(Pos from, Pos to) {
        int y = to.y() + 2;
        return !view.now(to.x(), y, to.z()).passable() || !view.now(from.x(), y, to.z()).passable()
                || !view.now(to.x(), y, from.z()).passable();
    }

    /** Small corrections with all four movement keys, without turning, allowing for the speed already built up. */
    static void steer(Options keys, LocalPlayer player, double x, double z) {
        Vec3 speed = player.getDeltaMovement();
        double dx = x - player.getX() - speed.x * 3, dz = z - player.getZ() - speed.z * 3;
        double yaw = Math.toRadians(player.getYRot());
        double ahead = -dx * Math.sin(yaw) + dz * Math.cos(yaw);
        double left = dx * Math.cos(yaw) + dz * Math.sin(yaw);
        press(keys.keyUp, ahead > 0.08);
        press(keys.keyDown, ahead < -0.08);
        press(keys.keyLeft, left > 0.08);
        press(keys.keyRight, left < -0.08);
    }

    /**
     * Steers to an exact spot a fraction of a block away, slowly. {@link #steer} lets go of the keys within 0.08 of
     * the spot, which is too rough for a place that was judged from the middle of a block.
     *
     * @param sneak whether to sneak, which keeps the steps short; not where sneaking does something else
     */
    static void creep(Options keys, LocalPlayer player, double x, double z, boolean sneak) {
        Vec3 speed = player.getDeltaMovement();
        double dx = x - player.getX() - speed.x * 2, dz = z - player.getZ() - speed.z * 2;
        double yaw = Math.toRadians(player.getYRot());
        double ahead = -dx * Math.sin(yaw) + dz * Math.cos(yaw);
        double left = dx * Math.cos(yaw) + dz * Math.sin(yaw);
        press(keys.keyShift, sneak);
        press(keys.keySprint, false);
        press(keys.keyUp, ahead > 0.035);
        press(keys.keyDown, ahead < -0.035);
        press(keys.keyLeft, left > 0.035);
        press(keys.keyRight, left < -0.035);
    }

    /** True when the next few steps carry on in the same direction with nothing to clear. */
    private boolean straightAhead(List<Step> steps) {
        Pos a = steps.get(index).pos(), b = steps.get(index + 1).pos();
        int last = Math.min(index + 3, steps.size() - 1);
        if (last < index + 2) {
            return false;
        }
        for (int i = index + 2; i <= last; i++) {
            Step s = steps.get(i);
            Pos before = steps.get(i - 1).pos();
            if (s.move() != Move.WALK && s.move() != Move.DIAGONAL
                    || s.pos().x() - before.x() != b.x() - a.x() || s.pos().z() - before.z() != b.z() - a.z()) {
                return false;
            }
            for (Pos p : s.clearance(before)) {
                if (!view.now(p).passable()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Opens or closes a door so that it is out of the way. True when it already is. */
    private boolean passDoor(Minecraft client, LocalPlayer player, Pos from, Pos to, Pos door) {
        BlockPos pos = new BlockPos(door.x(), door.y(), door.z());
        BlockState state = level.getBlockState(pos);
        boolean clear;
        if (state.getBlock() instanceof DoorBlock) {
            Direction.Axis travel = from.x() != to.x() ? Direction.Axis.X : Direction.Axis.Z;
            boolean along = state.getValue(DoorBlock.FACING).getAxis() == travel;
            clear = state.getValue(DoorBlock.OPEN) == along;
        } else {
            clear = state.getValue(FenceGateBlock.OPEN);
        }
        if (clear) {
            return true;
        }
        halt(client);
        if (doorCooldown == 0) {
            BlockHitResult hit = aim(player, pos, false);
            if (hit != null) {
                face(player, hit.getLocation());
                client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
                doorCooldown = 10;
                doors.add(pos, state);
            }
        }
        return false;
    }

    private void mine(Minecraft client, LocalPlayer player, Pos p, Cell cell, Pos from) {
        BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
        standing = from.y();
        if (!dig(client, player, pos, job == null ? Tools.Want.NOTHING : job.want(level.getBlockState(pos)), false)) {
            aimFailures++;
            press(client.options.keyJump, player.isInWater() && player.getY() < from.y() + 0.1);
            press(client.options.keyShift, player.isInWater() && player.getY() > from.y() + 0.4);
            steer(client.options, player, from.x() + 0.5, from.z() + 0.5);
            if (aimFailures > 40) {
                release(client);
                retry(player);
            }
            return;
        }
        if (striking) {
            if (job != null) {
                job.digging(pos);
            }
            settleTicks = 8;
            if (!pos.equals(miningPos)) {
                miningPos = pos;
                miningTicks = 0;
            }
            // Mining counts as progress, but not for ever: a server may refuse to let this block break.
            if (++miningTicks < 100 + 6 * cell.breakTicks()) {
                idleTicks = 0;
            }
        }
    }

    /** Works on a block for one tick. False when it is out of sight or reach. */
    boolean dig(Minecraft client, LocalPlayer player, BlockPos pos) {
        return dig(client, player, pos, Tools.Want.DROPS);
    }

    boolean dig(Minecraft client, LocalPlayer player, BlockPos pos, Tools.Want want) {
        return dig(client, player, pos, want, true);
    }

    /** @param roam whether the player may move to a better place next to this one, when standing in water */
    private boolean dig(Minecraft client, LocalPlayer player, BlockPos pos, Tools.Want want, boolean roam) {
        boolean water = player.isInWater();
        if (water && (anchor == null || !pos.equals(anchoredFor) || flatDistance(player, anchor) > WASHED_AWAY)) {
            anchor = anchor(player, pos, roam);
            anchoredFor = pos;
            surface = surfaceAt(player, anchor.x, anchor.z) + EYES_OUT;
            afloat = canAimAfloat(player, anchor.x, anchor.z, pos);
        }
        BlockHitResult hit = aim(player, pos, true);
        press(client.options.keyAttack, false);
        halt(client);
        press(client.options.keyShift, isHanging(player));
        if (water) {
            // A stream would carry the player off, and every new start on a block is from the beginning.
            boolean deep = isDeep(player);
            // Digging takes five times as long without ground to stand on, and five times as long again with the head
            // under water. So float at the surface when the block is in reach from there, or else go down to the ground.
            // Holding on to the key all the time would lift the player out of the water, and the block out of reach.
            press(client.options.keyJump, deep && (!roam ? player.getY() < standing - 0.2
                    : afloat ? player.getEyeY() < surface : pos.getY() > player.getEyeY() + 1));
        }
        if (hit == null) {
            if (water) {
                steer(client.options, player, anchor.x, anchor.z);
                press(client.options.keyShift, isDeep(player) && roam && !afloat && pos.getY() < player.getY());
            }
            return false;
        }
        face(player, hit.getLocation());
        if (water) {
            steer(client.options, player, anchor.x, anchor.z);
            // Sinking by itself takes too long, and all the while the block breaks five times as slowly.
            press(client.options.keyShift, !player.onGround() && isDeep(player)
                    && (roam ? !afloat && pos.getY() <= player.getEyeY() + 1 : player.getY() > standing + 0.4));
        }
        if (player.raycastHitResult(1, player) instanceof BlockHitResult now
                && now.getType() == HitResult.Type.BLOCK && now.getBlockPos().equals(hit.getBlockPos())) {
            Tools.equip(client, level.getBlockState(hit.getBlockPos()), want);
            strike(client, player, now);
        }
        return true;
    }

    private void strike(Minecraft client, LocalPlayer player, BlockHitResult hit) {
        striking = true;
        rush(client, player);
        if (client.gui.screen() == null) {
            // Closing a screen keeps the game from hitting anything until the key has been up for a moment.
            client.missTime = 0;
            press(client.options.keyAttack, true);
        } else if (client.gameMode.continueDestroyBlock(hit.getBlockPos(), hit.getDirection())) {
            // The key does nothing while a screen is open.
            player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
            player.connection.send(ServerboundPunchPacket.INSTANCE);
        }
    }

    /** Leaves out the game's pause after every block, where that is allowed. */
    private void rush(Minecraft client, LocalPlayer player) {
        if (hasBreakPause()) {
            return;
        }
        MultiPlayerGameModeAccessor mode = (MultiPlayerGameModeAccessor) client.gameMode;
        mode.pathwalker$setDestroyDelay(0);
        if (isWorn(mode.pathwalker$getDestroyingItem(), player.getMainHandItem())) {
            // The wear from the block before arrives only now, and the game would take it for another tool.
            mode.pathwalker$setDestroyingItem(player.getMainHandItem());
        }
    }

    /** Whether two stacks are the same tool but for how much it has been used. */
    private static boolean isWorn(ItemStack before, ItemStack now) {
        if (!ItemStack.isSameItem(before, now) || !now.isDamageableItem() || before.getDamageValue() == now.getDamageValue()) {
            return false;
        }
        ItemStack same = before.copy();
        same.setDamageValue(now.getDamageValue());
        return ItemStack.isSameItemSameComponents(same, now);
    }

    boolean canAim(LocalPlayer player, BlockPos pos) {
        return canAim(player, player.getEyePosition(), pos);
    }

    /** Whether the player could work on a block with their eyes at this place. */
    boolean canAim(LocalPlayer player, Vec3 eye, BlockPos pos) {
        return aim(player, eye, pos, true) != null;
    }

    /** Whether the player can see and reach a block, with nothing in between. */
    boolean canUse(LocalPlayer player, BlockPos pos) {
        return aim(player, pos, false) != null;
    }

    /** The same with the player's eyes at another place. */
    boolean canUse(LocalPlayer player, Vec3 eye, BlockPos pos) {
        return aim(player, eye, pos, false) != null;
    }

    /** Where to click on a block with the eyes at this place, or null when it is out of sight or reach. */
    BlockHitResult aimAt(LocalPlayer player, Vec3 eye, BlockPos pos) {
        return aim(player, eye, pos, false);
    }

    /** Doors and gates not to close behind the player, since a building plan shows them open. */
    void leaveOpen(java.util.Collection<BlockPos> doors) {
        this.doors.leaveOpen(doors);
    }

    /** Right-clicks a block without turning to it, so that the player can keep going. False when it is out of sight or reach. */
    boolean click(Minecraft client, LocalPlayer player, BlockPos pos) {
        BlockHitResult hit = aim(player, pos, false);
        if (hit != null) {
            client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        }
        return hit != null;
    }

    /** Right-clicks a block. */
    void use(Minecraft client, LocalPlayer player, BlockPos pos) {
        BlockHitResult hit = aim(player, pos, false);
        if (hit != null) {
            face(player, hit.getLocation());
            client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        }
    }

    boolean canPlaceOn(LocalPlayer player, BlockPos support) {
        return aimAtTop(player, support) != null;
    }

    /** Places the block in the player's hand on top of another. */
    void placeOn(Minecraft client, LocalPlayer player, BlockPos support) {
        BlockHitResult hit = aimAtTop(player, support);
        if (hit != null) {
            face(player, hit.getLocation());
            client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        }
    }

    /** A click on the top of a block, or on grass or similar standing there that would be replaced. */
    private BlockHitResult aimAtTop(LocalPlayer player, BlockPos support) {
        Vec3 eye = player.getEyePosition();
        Vec3 top = Vec3.atBottomCenterOf(support.above());
        Vec3 end = eye.add(top.subtract(eye).normalize().scale(player.blockInteractionRange()));
        BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        boolean onTop = hit.getBlockPos().equals(support) && hit.getDirection() == Direction.UP;
        return hit.getType() == HitResult.Type.BLOCK && (onTop || hit.getBlockPos().equals(support.above())) ? hit : null;
    }

    /** The world as it is now, with nothing kept from earlier. */
    WorldView look(LocalPlayer player) {
        return look(player, state -> false);
    }

    private WorldView look(LocalPlayer player, Predicate<BlockState> keep) {
        List<Waypoints.Waypoint> areas = new ArrayList<>(waypoints.protecting(Minecraft.getInstance()));
        if (job != null && job.site() != null) {
            areas.add(job.site());
        }
        return new WorldView(player, config, areas, job == null ? null : job.zone(), keep).withoutVines(job != null && job.isFelling());
    }

    /** Whether the water is deep enough for the player's head to be under when standing on the ground. */
    private boolean isDeep(LocalPlayer player) {
        Pos p = feet(player);
        int y = p.y();
        while (y > p.y() - 3 && view.now(p.x(), y - 1, p.z()).water()) {
            y--;
        }
        return view.now(p.x(), y, p.z()).water() && (view.now(p.x(), y + 1, p.z()).water() || view.now(p.x(), y - 1, p.z()).top() <= 0);
    }

    /** Lets go of every key, but holds on to a vine or a ladder and to a place in water that streams. */
    void stay(Minecraft client, LocalPlayer player) {
        release(client);
        if (!player.isInWater()) {
            press(client.options.keyShift, isHanging(player));
            return;
        }
        if (anchor == null || flatDistance(player, anchor) > WASHED_AWAY) {
            anchor = player.position();
        }
        press(client.options.keyJump, isDeep(player));
        steer(client.options, player, anchor.x, anchor.z);
    }

    /** Whether the player would slide down a vine or a ladder without sneaking. On scaffolding that does the opposite. */
    static boolean isHanging(LocalPlayer player) {
        return !player.onGround() && !player.isInWater() && player.onClimbable() && !player.getInBlockState().is(Blocks.SCAFFOLDING);
    }

    /** Where to stay while working on a block in water: near by, in sight of it, and out of the water if possible. */
    private Vec3 anchor(LocalPlayer player, BlockPos pos, boolean roam) {
        Pos feet = feet(player);
        Vec3 best = player.position();
        double least = Double.POSITIVE_INFINITY;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Pos p = new Pos(feet.x() + dx, feet.y(), feet.z() + dz);
                Cell floor = view.now(p.x(), p.y() - 1, p.z());
                boolean wet = view.now(p).water(), under = pos.getX() == p.x() && pos.getZ() == p.z() && pos.getY() < p.y();
                if (dx != 0 || dz != 0) {
                    if (!roam || under || !isFree(p) || !isFree(new Pos(p.x(), p.y(), feet.z())) || !isFree(new Pos(feet.x(), p.y(), p.z()))
                            || floor.danger() || !wet && floor.top() <= 0) {
                        continue;
                    }
                }
                Vec3 eye = new Vec3(p.x() + 0.5, player.getEyeY(), p.z() + 0.5);
                double cost = Math.hypot(eye.x - player.getX(), eye.z - player.getZ()) + (wet ? 2 : 0) + (under ? 2 : 0);
                if (cost < least && canAim(player, eye, pos)) {
                    best = new Vec3(eye.x, player.getY(), eye.z);
                    least = cost;
                }
            }
        }
        return best;
    }

    private boolean isFree(Pos p) {
        Cell feet = view.now(p), head = view.now(p.x(), p.y() + 1, p.z());
        return feet.passable() && !feet.danger() && head.passable() && !head.danger();
    }

    /** Whether the player could break a block while floating with the head out of the water. */
    private boolean canAimAfloat(LocalPlayer player, double x, double z, BlockPos pos) {
        int y = surfaceAt(player, x, z);
        Cell above = view.now((int) Math.floor(x), y, (int) Math.floor(z));
        // The player bobs up and down a little.
        return above.passable() && !above.danger() && canAim(player, new Vec3(x, y + EYES_OUT, z), pos)
                && canAim(player, new Vec3(x, y + EYES_OUT + BOBBING, z), pos);
    }

    /** The lowest block above the water at a place next to the player. */
    private int surfaceAt(LocalPlayer player, double x, double z) {
        return surfaceAt(view, x, feet(player).y(), z);
    }

    private static int surfaceAt(WorldView view, double x, int y, double z) {
        while (view.now((int) Math.floor(x), y, (int) Math.floor(z)).water()) {
            y++;
        }
        return y;
    }

    static boolean isUnderWater(LocalPlayer player) {
        return !breathesWater(player) && player.isUnderWater();
    }

    /**
     * Whether the player can hold their breath for as long as it takes to break a block. Always true when that can be
     * done with the head out of the water.
     */
    boolean hasBreathFor(LocalPlayer player, BlockPos pos) {
        if (breathesWater(player) || !player.isInWater()) {
            return true;
        }
        boolean dives = isDeep(player) && !canAimAfloat(player, player.getX(), player.getZ(), pos);
        BlockState state = level.getBlockState(pos);
        // Down, and up again in time.
        int depth = Math.max(0, surfaceAt(player, player.getX(), player.getZ()) - pos.getY() - 2);
        return !dives || Tools.breakTicks(player, state, state.getDestroySpeed(level, pos))
                / player.getAttributeValue(Attributes.SUBMERGED_MINING_SPEED)
                < player.getMaxAirSupply() - Math.max(LOW_AIR, RISE_SPARE + RISE_TICKS * depth) - SINK_TICKS * depth - 20;
    }

    /** Lets go of every key, staying afloat in water. */
    void rest(Minecraft client) {
        release(client);
        press(client.options.keyJump, client.player.isInWater());
    }

    /**
     * Finds a point on a block that the player can see and reach. When {@code clearing}, a plant in the way that
     * breaks instantly may be returned instead, unless it is protected.
     */
    private BlockHitResult aim(LocalPlayer player, BlockPos pos, boolean clearing) {
        return aim(player, player.getEyePosition(), pos, clearing);
    }

    private BlockHitResult aim(LocalPlayer player, Vec3 eye, BlockPos pos, boolean clearing) {
        Level level = player.level();
        BlockState state = level.getBlockState(pos);
        var shape = state.getShape(level, pos);
        if (shape.isEmpty()) {
            return null;
        }
        AABB box = shape.bounds().move(pos);
        Vec3 center = box.getCenter();
        List<Vec3> points = new ArrayList<>();
        points.add(center);
        for (Direction d : Direction.values()) {
            points.add(center.add(d.getStepX() * box.getXsize() * 0.45, d.getStepY() * box.getYsize() * 0.45,
                    d.getStepZ() * box.getZsize() * 0.45));
        }
        double range = player.blockInteractionRange();
        BlockHitResult plant = null;
        for (Vec3 point : points) {
            Vec3 end = eye.add(point.subtract(eye).normalize().scale(range));
            BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (hit.getType() != HitResult.Type.BLOCK) {
                continue;
            }
            if (hit.getBlockPos().equals(pos)) {
                if (!clearing || isHitFacing(player, eye, hit, range)) {
                    return hit;
                }
                continue;
            }
            // Clearing the way is only worth it when the block itself can be broken from here after that.
            if (clearing && plant == null && isClearable(level, hit.getBlockPos(), state) && isHitFacing(player, eye, hit, range)
                    && level.clip(new Cleared(eye, end, player, level, state)) instanceof BlockHitResult behind
                    && behind.getType() == HitResult.Type.BLOCK && behind.getBlockPos().equals(pos)) {
                plant = hit;
            }
        }
        return plant;
    }

    /**
     * Grass and flowers, and also carpets, rails and signs, which take only a moment.
     *
     * @param behind the block to get at, since leaves are only cleared away for the wood of a tree
     */
    private boolean isClearable(Level level, BlockPos pos, BlockState behind) {
        BlockState state = level.getBlockState(pos);
        float hardness = state.getDestroySpeed(level, pos);
        // Scaffolding does as well, but the player may be standing on it.
        return !state.is(Blocks.SCAFFOLDING) && hardness >= 0 && hardness <= 1
                && (state.getCollisionShape(level, pos).isEmpty() || view.now(pos.getX(), pos.getY(), pos.getZ()).passable()
                || behind.is(BlockTags.LOGS) && Target.Block.isGrownLeaf(state))
                && !view.isProtected(state, pos);
    }

    /**
     * Whether the game finds the same block when the player turns to this point. It works with rounded angles, so that
     * a point close to an edge or at the end of the reach can be missed.
     */
    private static boolean isHitFacing(LocalPlayer player, Vec3 eye, BlockHitResult hit, double range) {
        float[] a = angles(eye, hit.getLocation());
        Vec3 end = eye.add(net.minecraft.world.entity.Entity.calculateViewVector(a[1], a[0]).scale(range));
        BlockHitResult now = player.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        return now.getType() == HitResult.Type.BLOCK && now.getBlockPos().equals(hit.getBlockPos());
    }

    /** Looks through everything that can be cleared out of the way. */
    private final class Cleared extends ClipContext {
        private final Level level;
        private final BlockState behind;

        Cleared(Vec3 from, Vec3 to, LocalPlayer player, Level level, BlockState behind) {
            super(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player);
            this.level = level;
            this.behind = behind;
        }

        @Override
        public VoxelShape getBlockShape(BlockState state, BlockGetter getter, BlockPos pos) {
            VoxelShape shape = super.getBlockShape(state, getter, pos);
            return shape.isEmpty() || isClearable(level, pos, behind) ? Shapes.empty() : shape;
        }
    }

    static float[] angles(Vec3 eye, Vec3 point) {
        double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
        return new float[] {
            (float) Math.toDegrees(Math.atan2(-dx, dz)),
            (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)))
        };
    }

    static void face(LocalPlayer player, Vec3 point) {
        float[] a = angles(player.getEyePosition(), point);
        player.setYRot(player.getYRot() + Mth.wrapDegrees(a[0] - player.getYRot()));
        player.setXRot(a[1]);
    }

    static void turn(LocalPlayer player, float yaw, float pitch) {
        player.setYRot(player.getYRot() + Math.clamp(Mth.wrapDegrees(yaw - player.getYRot()), -TURN, TURN));
        player.setXRot(player.getXRot() + Math.clamp(pitch - player.getXRot(), -10, 10));
    }

    static float facing(LocalPlayer player, double x, double z) {
        float yaw = angles(player.position(), new Vec3(x, player.getY(), z))[0];
        return Math.abs(Mth.wrapDegrees(yaw - player.getYRot()));
    }

    static boolean wet(Level level, int x, int y, int z) {
        return level.getFluidState(new BlockPos(x, y, z)).is(FluidTags.WATER);
    }

    private static double flatDistance(LocalPlayer player, Vec3 p) {
        return Math.hypot(player.getX() - p.x, player.getZ() - p.z);
    }

    static double flatDistance(LocalPlayer player, Pos p) {
        return Math.hypot(player.getX() - p.x() - 0.5, player.getZ() - p.z() - 0.5);
    }

    /** The path position for where the player stands. Slabs and similar count as the block above them. */
    static Pos feet(LocalPlayer player) {
        if (player.getVehicle() != null) {
            return new Pos(Mth.floor(player.getX()), Mth.floor(player.getVehicle().getY() + 0.1), Mth.floor(player.getZ()));
        }
        boolean floating = player.isInWater() || player.onClimbable();
        double y = floating && !player.onGround() ? player.getY() : player.getY() + 0.65;
        return new Pos(Mth.floor(player.getX()), Mth.floor(y), Mth.floor(player.getZ()));
    }

    /** Like {@link #feet}, but when standing on a block's edge with the centre over a drop, uses that block. */
    private static Pos startOf(LocalPlayer player, WorldView view, Skills skills) {
        if (skills.mount() != null) {
            return Riding.at(Riding.horse(player), view, skills.mount());
        }
        Pos feet = feet(player);
        if (!player.onGround() || view.now(feet).water() || view.now(feet).climbable()
                || view.now(feet.x(), feet.y() - 1, feet.z()).top() > 0) {
            return feet;
        }
        Pos best = feet;
        double nearest = 1;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Pos p = new Pos(feet.x() + dx, feet.y(), feet.z() + dz);
                double d = flatDistance(player, p);
                if (d < nearest && view.now(p).passable() && view.now(p.x(), p.y() - 1, p.z()).top() > 0) {
                    nearest = d;
                    best = p;
                }
            }
        }
        return best;
    }

    static void halt(Minecraft client) {
        Options keys = client.options;
        press(keys.keyUp, false);
        press(keys.keyDown, false);
        press(keys.keyLeft, false);
        press(keys.keyRight, false);
        press(keys.keyJump, false);
        press(keys.keyShift, false);
        press(keys.keySprint, false);
    }

    private static void release(Minecraft client) {
        halt(client);
        press(client.options.keyAttack, false);
    }

    /** Sets a key, including the ones the player has switched to toggle mode, where setting it down flips it. */
    static void press(KeyMapping key, boolean down) {
        if (key.isDown() != down) {
            key.setDown(down);
            if (key.isDown() != down) {
                key.setDown(true);
            }
        }
    }
}
