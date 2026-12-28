package pathwalker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import baritone.Baritone;
import baritone.api.BaritoneAPI;
import baritone.api.Settings;
import baritone.api.event.events.PathEvent;
import baritone.api.event.events.TickEvent;
import baritone.api.event.listener.AbstractGameEventListener;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.movement.IMovement;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.input.Input;
import baritone.behavior.PathingBehavior;
import baritone.pathing.movement.Movement;
import baritone.pathing.movement.movements.MovementAscend;
import baritone.pathing.movement.movements.MovementDescend;
import baritone.pathing.movement.movements.MovementDiagonal;
import baritone.pathing.movement.movements.MovementDownward;
import baritone.pathing.movement.movements.MovementFall;
import baritone.pathing.movement.movements.MovementParkour;
import baritone.pathing.movement.movements.MovementPillar;
import baritone.pathing.movement.movements.MovementTraverse;
import baritone.pathing.path.PathExecutor;
import baritone.utils.BlockStateInterface;
import baritone.utils.PathingCommandContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import pathwalker.core.Move;
import pathwalker.core.Path;
import pathwalker.core.Pos;
import pathwalker.core.Step;

/**
 * Has Baritone do the walking, digging and placing of a trip on foot.
 *
 * <p>{@link Walker} comes first in every tick. It gives Baritone the turn with {@link #drive}, and in a tick where it
 * does something else instead Baritone waits. Baritone's own tick comes after that within the same tick of the game.
 * What it breaks and places goes through {@link Gate} and from there to {@link #mayBreak} and {@link #mayUse}.
 */
final class Pilot {
    enum State {
        SEARCHING, GOING, ARRIVED,
        /** There is no way that Baritone can find or follow. */
        LOST
    }

    /** For how many ticks the way costs are kept, which take the blocks as they are but the inventory as it was. */
    private static final int RULES_TICKS = 5;
    private static final int STUCK_TICKS = 200;
    /** How much longer than expected a single step may take. */
    private static final int TIMEOUT_TICKS = 100;
    /** The same as {@link #STUCK_TICKS} for going to and fro where the player has been already. */
    private static final int LOST_TICKS = 600;
    private static final int MAX_STARTS = 6;
    private static final int MAX_REFUSALS = 3;
    /** Letting go in the middle of a jump or fall takes no longer than this. */
    private static final int LETTING_GO_TICKS = 60;
    /** How many steps before a block has to be placed to have one in the hotbar. */
    private static final int READY_STEPS = 6;
    /** From how far before the middle of the first block of a bridge to look out for the edge. */
    private static final double NEAR_EDGE = 1.2;
    /** Blocks per tick at which it stops in time by itself. */
    private static final double SLOW = 0.08;
    /** How many steps before a bridge at the foot of a slope to stop running. */
    private static final int SLOW_STEPS = 6;
    private static final int BUCKET_FALL = 100;
    /** How many times longer breaking a block takes while swimming, and the longest to wait for that, in ticks. */
    private static final int AFLOAT = 5;
    private static final int MAX_PATIENCE = 2_000;
    /** How long to search, in milliseconds, for a trip that is only worth it when the way is short. */
    private static final long SHORT_SEARCH = 60;
    /** The game itself waits for this many ticks after every block. */
    private static final int PAUSE = 6;

    private final Walker walker;
    private final Config config;
    private Baritone baritone;
    private PathingBehavior behavior;

    private RouteGoal goal;
    /** Where the trip was going that is over while the player is still in the air or the like. */
    private RouteGoal ending;
    /** Whether only a complete way will do. */
    private boolean strict;
    private boolean turn;
    /** Whether to run in jumps. */
    private boolean jumping;
    private boolean failed;
    /** Whether the route is to be planned again, because a step of it was refused. */
    private boolean dropping;
    private int refusals;
    private RouteRules rules;
    private int rulesAge;
    private IPath copied;
    private Path path;
    private int index;
    private final Map<Pos, Integer> starts = new HashMap<>();
    private Vec3 lastPlace = Vec3.ZERO;
    /** For how many ticks the player has been about there. */
    private int idle;
    /** For how many ticks nothing new has happened: no new ground, no other block broken or placed. */
    private int stale;
    private final Set<Pos> been = new HashSet<>();
    private final Set<BlockPos> changed = new HashSet<>();
    /** Whether a block was placed. */
    private boolean struck;
    /** What was hit since something last happened, and for how long that may take. */
    private final Map<BlockPos, Integer> digging = new HashMap<>();
    private int lettingGo;
    /** Where a block is about to be placed. */
    private BlockPos placing;
    /** How many trips and how many failures there were, for the log and the tests. */
    static int trips;
    static int losses;
    /** How often something was refused at the last moment. */
    static int refused;

    Pilot(Walker walker, Config config) {
        this.walker = walker;
        this.config = config;
    }

    /**
     * Makes Baritone keep to itself: no commands, no messages, nothing drawn. Its own file of settings doesn't count. Call
     * once, when the game has started.
     */
    static void hush() {
        Settings s = BaritoneAPI.getSettings();
        s.allSettings.forEach(Settings.Setting::reset);
        s.chatControl.value = false;
        s.chatControlAnyway.value = false;
        s.prefixControl.value = false;
        s.chatDebug.value = Lag.DEBUG;
        s.logger.value = message -> PathwalkerClient.LOGGER.info("Baritone: {}", message.getString());
        s.notifier.value = (message, error) -> { };
        s.toaster.value = (title, message) -> { };
        s.renderPath.value = false;
        s.renderGoal.value = false;
        s.renderSelectionBoxes.value = false;
        s.renderSelection.value = false;
        s.doBedWaypoints.value = false;
        s.doDeathWaypoints.value = false;
        // Only what is loaded counts, as for the searches of this mod. It would also write files into every world.
        s.chunkCaching.value = false;
        s.repackOnAnyBlockChange.value = false;
        // The player sees where they are looking, as with everything else this mod does.
        s.freeLook.value = false;
        // What to keep away from is in the costs, see RouteRules.
        s.avoidance.value = false;
        s.randomLooking.value = 0D;
        s.randomLooking113.value = 0D;
        // Tools and blocks come from the whole inventory by the rules of this mod, see mayBreak and mayUse.
        s.autoTool.value = false;
        s.allowInventory.value = false;
        // The same goes for landings in poured out water.
        s.allowWaterBucketFall.value = false;
    }

    private void configure(LocalPlayer player) {
        Settings s = BaritoneAPI.getSettings();
        boolean unhurt = player.getAbilities().invulnerable, parkour = walker.canParkour(player);
        s.allowBreak.value = config.breaking;
        s.allowPlace.value = config.placing;
        s.allowSprint.value = config.sprint;
        // Leaves may be gone before the player lands on them.
        s.allowParkour.value = parkour && !walker.isFelling();
        s.allowParkourAscend.value = parkour && !walker.isFelling();
        jumping = parkour;
        s.allowSwimming.value = parkour;
        s.maxFallHeightNoWater.value = unhurt ? BUCKET_FALL : config.maxFall;
        s.maxFallHeightBucket.value = BUCKET_FALL;
        s.blockBreakSpeed.value = walker.hasBreakPause() ? PAUSE : 1;
        s.blockBreakAdditionalPenalty.value = 1D + (walker.hasBreakPause() ? PAUSE : 1);
        s.primaryTimeoutMS.value = strict ? (Long) SHORT_SEARCH : s.primaryTimeoutMS.defaultValue;
        s.failureTimeoutMS.value = strict ? (Long) SHORT_SEARCH : s.failureTimeoutMS.defaultValue;
    }

    private void start() {
        if (baritone != null) {
            return;
        }
        baritone = (Baritone) BaritoneAPI.getProvider().getPrimaryBaritone();
        behavior = baritone.getPathingBehavior();
        baritone.getPathingControlManager().registerProcess(new Process());
        // Comes after everything Baritone does in a tick.
        baritone.getGameEventHandler().registerEventListener(new AbstractGameEventListener() {
            @Override
            public void onTick(TickEvent event) {
                Gate.open();
                turn = false;
                if (isBeforeGap()) {
                    baritone.getInputOverrideHandler().setInputForceState(Input.SNEAK, true);
                }
            }

            @Override
            public void onPathEvent(PathEvent event) {
                if (goal == null) {
                    return;
                }
                if (event == PathEvent.CALC_FAILED) {
                    failed = true;
                } else if (event == PathEvent.CALC_FINISHED_NOW_EXECUTING) {
                    failed |= starts.merge(area(feet()), 1, Integer::sum) > MAX_STARTS;
                }
            }
        });
    }

    private static Pos area(Pos p) {
        return new Pos(p.x() >> 2, p.y() >> 2, p.z() >> 2);
    }

    private static Pos pos(BlockPos p) {
        return new Pos(p.getX(), p.getY(), p.getZ());
    }

    /** Where the player is by Baritone's reckoning. */
    Pos feet() {
        return pos(baritone.getPlayerContext().playerFeet());
    }

    // Taking and giving the turn

    /** Whether a trip is under way here. */
    boolean engaged() {
        return goal != null;
    }

    /** Whether the player is in the middle of something that Baritone has to finish, such as a jump. */
    boolean busy() {
        PathExecutor now = behavior == null ? null : behavior.getCurrent();
        if (now == null) {
            return false;
        }
        // Not asking the behavior, which calls a run made of jumps unsafe from its beginning to its end.
        List<IMovement> movements = now.getPath().movements();
        return isInAir() || now.getPosition() < movements.size() && !movements.get(now.getPosition()).safeToCancel();
    }

    /**
     * Whether the player comes to the edge from which a bridge is to be put up with too much speed to stop there. That happens on the
     * way down a slope, and on stairs and slabs, where Baritone only begins to hold on once it is over the edge.
     */
    private boolean isBeforeGap() {
        PathExecutor now = goal == null ? null : behavior.getCurrent();
        LocalPlayer player = baritone.getPlayerContext().player();
        if (now == null || player == null) {
            return false;
        }
        List<IMovement> movements = now.getPath().movements();
        int at = now.getPosition();
        for (int i = at; i <= Math.min(at + 1, movements.size() - 1); i++) {
            BetterBlockPos edge = movements.get(i).getSrc(), beyond = movements.get(i).getDest();
            double left = Math.max(Math.abs(player.getX() - beyond.x - 0.5), Math.abs(player.getZ() - beyond.z - 0.5));
            if (movements.get(i) instanceof MovementTraverse && left < NEAR_EDGE && player.getY() < edge.y + 0.6 && player.getY() > edge.y - 0.6
                    && player.getDeltaMovement().horizontalDistance() > SLOW && player.level().getBlockState(beyond.below()).canBeReplaced()) {
                return true;
            }
        }
        return false;
    }

    /** Letting go of the keys there would mean coming down somewhere else. Baritone itself doesn't mind. */
    private boolean isInAir() {
        LocalPlayer player = baritone.getPlayerContext().player();
        return player != null && !player.onGround() && !player.isInWater() && !player.onClimbable();
    }

    /**
     * Begins a trip.
     *
     * @param strict whether only a short and complete way will do
     */
    void head(LocalPlayer player, pathwalker.core.Goal to, boolean strict) {
        start();
        this.strict = strict;
        trips++;
        turnTo(player, to);
    }

    /**
     * Forgets what has been tried. For a new target only: an item can keep drifting to and fro out of reach, and coming up
     * for air again and again doesn't get anybody anywhere either.
     */
    void anew() {
        idle = stale = 0;
        digging.clear();
        been.clear();
        changed.clear();
        struck = false;
    }

    /** Changes the goal, or takes up changed settings. What is left of the route stays if it still leads there. */
    void turnTo(LocalPlayer player, pathwalker.core.Goal to) {
        goal = new RouteGoal(to, walker.level(), Walker.feet(player));
        configure(player);
        rules = null;
        failed = false;
        refusals = 0;
        starts.clear();
    }

    /** Whether the route is about to be planned again. */
    boolean isDropping() {
        return dropping;
    }

    /** Plans the route again, because something has changed. */
    void again() {
        dropping = true;
        rules = null;
    }

    /** Ends the trip. In the middle of a jump or the like, Baritone first gets the player to a safe place. */
    void release() {
        if (goal != null) {
            ending = busy() ? goal : null;
            lettingGo = 0;
        }
        goal = null;
        turn = false;
        dropping = false;
        forget();
        if (ending == null && behavior != null && !busy() && (behavior.getCurrent() != null || behavior.getInProgress().isPresent())) {
            behavior.secretInternalSegmentCancel();
        }
    }

    private void forget() {
        copied = null;
        path = null;
        index = 0;
    }

    /** Ends the trip at once, for when anything else would be worse. */
    void force() {
        release();
        ending = null;
        if (behavior != null && (behavior.getCurrent() != null || behavior.getInProgress().isPresent())) {
            behavior.forceCancel();
        }
    }

    /** Whether the trip is over but Baritone still has to get the player to a safe place. */
    boolean isLettingGo() {
        return goal == null && behavior != null && behavior.getCurrent() != null;
    }

    /** Call at the end of every tick of the walker. */
    void watch() {
        if (isLettingGo() && ++lettingGo > LETTING_GO_TICKS) {
            force();
        }
        if (behavior != null && (goal != null || behavior.getCurrent() != null)) {
            Gate.watch(this);
        }
    }

    /** Gives Baritone the turn in this tick, unless the trip is over. */
    State drive(Minecraft client, LocalPlayer player) {
        await();
        copy();
        if (failed) {
            losses++;
            return State.LOST;
        }
        boolean still = behavior.getCurrent() == null;
        if (still && (goal.isReached(feet()) || goal.isReached(Walker.feet(player)))) {
            return State.ARRIVED;
        }
        if (strict && path != null && !path.complete() || isStuck(player)) {
            losses++;
            return State.LOST;
        }
        if (path != null) {
            prepare(client, player);
        }
        turn = true;
        return path == null ? State.SEARCHING : State.GOING;
    }

    /** Tests run many times faster than usual, so they give a search as much time in every tick as it really has. */
    private void await() {
        long begin = System.nanoTime();
        Lag.waiting = SearchTask.patience > 0;
        for (long end = begin + SearchTask.patience; behavior.getInProgress().isPresent() && System.nanoTime() < end; ) {
            Thread.onSpinWait();
        }
        Lag.waited += System.nanoTime() - begin;
        Lag.waiting = false;
    }

    private boolean isStuck(LocalPlayer player) {
        // Only what is new counts. Bobbing in the water, hitting a block again and again or a new way to the same place don't.
        boolean news = been.add(Walker.feet(player)) || struck;
        struck = false;
        for (BlockPos p : List.copyOf(digging.keySet())) {
            if (player.level().getBlockState(p).isAir() || !player.level().getFluidState(p).isEmpty()) {
                digging.remove(p);
                news |= changed.add(p);
            }
        }
        double dx = player.getX() - lastPlace.x, dz = player.getZ() - lastPlace.z;
        if (news) {
            stale = 0;
            digging.clear();
        }
        if (news || dx * dx + dz * dz > 1) {
            lastPlace = player.position();
            idle = 0;
        }
        idle++;
        stale++;
        int patience = Math.min(MAX_PATIENCE, digging.values().stream().mapToInt(Integer::intValue).sum());
        // Baritone reckons with how long digging takes on dry land.
        BaritoneAPI.getSettings().movementTimeoutTicks.value = TIMEOUT_TICKS + patience;
        if (idle <= STUCK_TICKS + patience && stale <= LOST_TICKS + patience) {
            return false;
        }
        PathwalkerClient.LOGGER.info("Baritone got stuck at {}, step {} of {}{}", player.position(), index, path == null ? 0 : path.steps().size(),
                path == null || index + 1 >= path.steps().size() ? "" : ", " + describe(player, path.steps().get(index + 1)));
        return true;
    }

    /** The next step and the blocks there, to find out later why it didn't work. */
    private static String describe(LocalPlayer player, Step next) {
        BlockPos feet = new BlockPos(next.pos().x(), next.pos().y(), next.pos().z());
        return next + " on " + player.level().getBlockState(feet.below()) + " into " + player.level().getBlockState(feet) + " and "
                + player.level().getBlockState(feet.above());
    }

    private RouteRules rules(LocalPlayer player) {
        if (rules == null || rulesAge++ >= RULES_TICKS) {
            rulesAge = 0;
            List<Item> places = walker.scaffold(player);
            BaritoneAPI.getSettings().acceptableThrowawayItems.value = places;
            boolean bucket = config.bucket && !player.getAbilities().invulnerable && BucketLanding.ready(player);
            boolean sprint = config.sprint && (player.getFoodData().hasEnoughFood() || player.getAbilities().mayfly);
            rules = new RouteRules(baritone, player, walker.routeView(player), !places.isEmpty(), bucket, sprint);
        }
        return rules;
    }

    /** Takes part in the choice of who steers, and only wants to in a tick in which the walker has said so. */
    private final class Process implements IBaritoneProcess {
        @Override
        public boolean isActive() {
            return goal != null || ending != null;
        }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            boolean air = isInAir() && behavior.getCurrent() != null;
            // Without the turn there is no next jump, or it would never come to a stop.
            BaritoneAPI.getSettings().sprintJumping.value = jumping && (turn || air);
            if (goal == null) {
                RouteGoal last = ending;
                if (!air) {
                    ending = null;
                    return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
                }
                return new PathingCommandContext(last, PathingCommandType.REVALIDATE_GOAL_AND_PATH, rules);
            }
            if (dropping && !air) {
                if (busy()) {
                    return new PathingCommand(goal, PathingCommandType.CANCEL_AND_SET_GOAL);
                }
                dropping = false;
                behavior.secretInternalSegmentCancel();
            }
            if (!turn && !air) {
                return new PathingCommand(goal, PathingCommandType.REQUEST_PAUSE);
            }
            return new PathingCommandContext(goal, PathingCommandType.REVALIDATE_GOAL_AND_PATH, rules(baritone.getPlayerContext().player()));
        }

        @Override
        public boolean isTemporary() {
            return false;
        }

        @Override
        public void onLostControl() {
            // Leaving the world, for example.
            goal = null;
            ending = null;
        }

        @Override
        public String displayName0() {
            return "Pathwalker to " + goal;
        }
    }

    // What the route looks like

    /** The route as far as it is known, or null. */
    Path path() {
        return path;
    }

    int index() {
        return index;
    }

    private void copy() {
        PathExecutor now = behavior.getCurrent();
        if (now == null) {
            forget();
            return;
        }
        if (now.getPath() != copied) {
            copied = now.getPath();
            path = convert(copied, goal.isReached(pos(copied.getDest())));
        }
        index = Math.clamp(now.getPosition(), 0, path.steps().size() - 1);
    }

    private Path convert(IPath route, boolean complete) {
        List<Step> steps = new ArrayList<>();
        steps.add(new Step(pos(route.getSrc()), Move.START));
        BlockStateInterface blocks = new BlockStateInterface(baritone.getPlayerContext());
        for (IMovement movement : route.movements()) {
            steps.add(new Step(pos(movement.getDest()), move((Movement) movement, blocks)));
        }
        return new Path(List.copyOf(steps), complete);
    }

    private static Move move(Movement movement, BlockStateInterface blocks) {
        BetterBlockPos from = movement.getSrc();
        return switch (movement) {
            case MovementPillar p -> blocks.get0(from).getFluidState().isEmpty()
                    ? movement.toPlace(blocks).isEmpty() ? Move.CLIMB_UP : Move.PILLAR : Move.SWIM_UP;
            case MovementAscend a -> Move.UP;
            case MovementDescend d -> Move.DROP;
            case MovementFall f -> Move.DROP;
            case MovementDownward d -> Move.DIG_DOWN;
            case MovementDiagonal d -> Move.DIAGONAL;
            case MovementParkour p -> Move.LEAP;
            default -> movement.toPlace(blocks).isEmpty() ? Move.WALK : Move.BRIDGE;
        };
    }

    // What it does to blocks

    /** Sees to it that there is a block in the hotbar, which is where Baritone looks, in time for a step that needs one, and that it goes slowly enough. */
    private void prepare(Minecraft client, LocalPlayer player) {
        List<Step> steps = path.steps();
        // Coming down a slope at a run it would go over the edge before the first block of a bridge is there.
        boolean running = true;
        for (int i = index + 1; i < Math.min(steps.size(), index + SLOW_STEPS); i++) {
            running &= steps.get(i).move() != Move.BRIDGE || steps.get(i - 1).move() != Move.DROP;
        }
        BaritoneAPI.getSettings().allowSprint.value = config.sprint && running;
        boolean needed = false;
        for (int i = index + 1; i < Math.min(steps.size(), index + READY_STEPS); i++) {
            needed |= steps.get(i).move().places();
        }
        if (!needed || player.containerMenu != player.inventoryMenu) {
            return;
        }
        List<Item> places = BaritoneAPI.getSettings().acceptableThrowawayItems.value;
        int into = -1;
        for (int slot = 8; slot >= 0; slot--) {
            var stack = player.getInventory().getItem(slot);
            if (places.contains(stack.getItem())) {
                return;
            }
            if (stack.isEmpty() || slot != player.getInventory().getSelectedSlot() && !stack.isDamageableItem()
                    && (into < 0 || !player.getInventory().getItem(into).isEmpty())) {
                into = slot;
            }
        }
        int slot = walker.scaffoldSlot(player);
        if (slot >= 9) {
            Tools.swap(client, slot, into < 0 ? (player.getInventory().getSelectedSlot() + 1) % 9 : into);
        }
    }

    /** Refuses something at the last moment. The route is planned again, and after a few times this is not the way to go. */
    private boolean refuse(BlockPos pos, String what) {
        if (goal == null || dropping) {
            // On the way out of a trip that is over, there is nothing to break or place any more.
            return false;
        }
        refused++;
        PathwalkerClient.LOGGER.info("Refused to {} at {}, planning again", what, pos.toShortString());
        dropping = true;
        failed |= ++refusals >= MAX_REFUSALS;
        return false;
    }

    /** Asked before every hit on a block. */
    boolean mayBreak(BlockPos pos) {
        LocalPlayer player = baritone.getPlayerContext().player();
        BlockState state = player.level().getBlockState(pos);
        if (goal == null || Minecraft.getInstance().isPaused()) {
            return false;
        }
        if (!walker.mayBreak(player, pos, state)) {
            return refuse(pos, "break " + state.getBlock().getName().getString());
        }
        digging.computeIfAbsent(pos.immutable(), p -> patience(player, state));
        walker.breaking(player, pos, state);
        return true;
    }

    /** For how many ticks to go on with a block at most. */
    private static int patience(LocalPlayer player, BlockState state) {
        double ticks = Tools.breakTicks(player, state, state.getDestroySpeed(player.level(), player.blockPosition()));
        return (int) Math.min(MAX_PATIENCE, ticks * (player.isInWater() ? 2 * AFLOAT : 2));
    }

    /** Asked before every click on a block. */
    boolean mayUse(LocalPlayer player, InteractionHand hand, BlockHitResult hit) {
        placing = null;
        if (goal == null || hand != InteractionHand.MAIN_HAND || Minecraft.getInstance().isPaused()) {
            return false;
        }
        BlockPos on = hit.getBlockPos();
        BlockState state = player.level().getBlockState(on);
        if (!player.isSecondaryUseActive() && (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock)) {
            walker.opening(on, state);
            return true;
        }
        if (player.getMainHandItem().getItem() instanceof BucketItem) {
            // Taking back the water of a landing, which BucketLanding does.
            return false;
        }
        int slot = walker.scaffoldSlot(player);
        if (slot < 0) {
            return refuse(on, "place anything");
        }
        Tools.hold(Minecraft.getInstance(), slot);
        BlockPlaceContext context = new BlockPlaceContext(player, hand, player.getMainHandItem(), hit);
        BlockPos spot = context.getClickedPos();
        if (!context.canPlace() || !walker.mayPlace(player, spot)
                || !player.isSecondaryUseActive() && !Placement.isHarmless(player.level(), on, state)) {
            return refuse(spot, "place a block");
        }
        placing = spot;
        return true;
    }

    void used(InteractionResult result) {
        if (placing != null && result.consumesAction()) {
            struck = changed.add(placing);
            walker.placed(placing);
        }
        placing = null;
    }
}
