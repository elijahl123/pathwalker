package pathwalker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** Harvests what is ripe around a waypoint, plants it again, picks up what falls and may walk to a waypoint afterwards. */
final class FarmJob implements Job {
    /** How far around a waypoint without a protected area to look. */
    static final int RADIUS = 24;
    static final int MAX_RADIUS = 128;
    private static final int HEIGHT = 32;
    /** Cocoa beans and berries may fall from high up. */
    private static final int FALL = 8;

    private static final int NEAR = 8;
    private static final int MAX_JOURNEYS = 3;
    private static final int LOOK_TICKS = 10;
    /** No block further away than this can be reached. */
    private static final double REACH = 6;
    /** How close to go to a plant when that is possible, so that many more are in reach from there. */
    private static final double CLOSE = 2.2;
    /** Items this much further away than a plant are still picked up first, because planting may take them. */
    private static final double DROPS_FIRST = 2;
    private static final int PICK_TICKS = 4;
    private static final int TURN_TICKS = 2;
    /** How often the game lets a player place something when the key is held. */
    private static final int PLACE_TICKS = 4;
    private static final int FALL_TICKS = 10;
    private static final int MAX_DIG_TICKS = 400;
    private static final int MAX_TRIES = 3;
    private static final double FACE_EDGE = 0.35;
    /** With fewer empty slots than this, the plants are harvested one at a time. */
    private static final int SPARE_SLOTS = 4;

    private enum Trip { NONE, AREA, PLANT, DROP, HOME }

    /** A place where something was harvested. */
    private record Bed(BlockPos pos, Crop crop, BlockState was) { }

    private final Walker walker;
    private final Predicate<BlockState> keep;
    private final String name;
    private final Waypoints.Waypoint area;
    private final Target home;
    private final Pickup pickup;
    /** Goes close to a plant, and only as close as it has to. */
    private Reach near;
    private Reach far;

    private final Set<BlockPos> ripe = new HashSet<>();
    private final Map<BlockPos, Bed> bare = new HashMap<>();
    private final Map<BlockPos, Bed> planted = new HashMap<>();
    /** Harvested or given up already, so not to be looked at again. */
    private final Set<BlockPos> done = new HashSet<>();
    private final Map<BlockPos, Integer> tries = new HashMap<>();
    private final Set<ChunkPos> visited = new HashSet<>();
    private final Map<String, Integer> harvested = new TreeMap<>();
    private Trip trip = Trip.NONE;
    private BlockPos current;
    private boolean onlyFar;
    private BlockPos digging;
    private BlockState dug;
    private int digTicks;
    private BlockPos aimed;
    private int pause;
    /** How long to wait for what was harvested last to show up on the ground. */
    private int falling;
    private int journeys;
    private boolean looked;
    private boolean unripe;
    private int replanted;
    private int lost;
    private int unreachable;
    /** How many were left because there was no room for what they give. */
    private int left;
    private boolean announced;
    private String homeProblem;

    /**
     * @param area the waypoint, with the area to harvest as its protected area
     * @param home where to go afterwards, or null to stay
     */
    FarmJob(Walker walker, Config config, String name, Waypoints.Waypoint area, Target home) {
        this.walker = walker;
        this.keep = WorldView.protection(config);
        this.name = name;
        this.area = area;
        this.home = home;
        this.pickup = new Pickup(walker, 3, FALL, item -> true);
        this.near = new Reach(walker);
        this.far = new Reach(walker);
    }

    /** The waypoint with the area that is harvested around it. */
    static Waypoints.Waypoint area(Waypoints.Waypoint waypoint, int radius) {
        int x = radius > 0 ? radius : waypoint.isProtecting() ? waypoint.protectX() : RADIUS;
        int z = radius > 0 ? radius : waypoint.isProtecting() ? waypoint.protectZ() : RADIUS;
        return new Waypoints.Waypoint(waypoint.dimension(), waypoint.x(), waypoint.y(), waypoint.z(), Math.min(x, MAX_RADIUS), Math.min(z, MAX_RADIUS));
    }

    /** Fences and the like around the fields stay as they are. */
    @Override
    public Waypoints.Waypoint site() {
        return area;
    }

    @Override
    public boolean worksBehindScreen() {
        return false;
    }

    @Override
    public List<BlockPos> queue() {
        return current == null ? List.of() : List.of(current);
    }

    @Override
    public String after() {
        return home != null && !announced ? "return to " + home.name() : null;
    }

    @Override
    public String title() {
        return "farming at " + name;
    }

    @Override
    public void resume(Minecraft client, LocalPlayer player) {
        // The player looks somewhere else now.
        aimed = null;
    }

    @Override
    public void close() { }

    @Override
    public void failed(String reason) {
        switch (trip) {
            case PLANT -> (onlyFar ? far : near).failed();
            case DROP -> pickup.failed();
            case HOME -> homeProblem = reason;
            case AREA, NONE -> { }
        }
        trip = trip == Trip.HOME ? Trip.HOME : Trip.NONE;
    }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        if (trip == Trip.HOME) {
            if (homeProblem == null) {
                walker.done(client, "Back at " + home.name() + ".");
            } else {
                walker.stop(client, "I didn't get back to " + home.name() + ". " + homeProblem);
            }
            return;
        }
        trip = Trip.NONE;
        falling = Math.max(0, falling - 1);
        if (pause > 0) {
            pause--;
            return;
        }
        if (!looked) {
            arrive(client);
            return;
        }
        if (digging != null) {
            dig(client, player);
        } else if (!harvest(client, player) && !plant(client, player)) {
            move(client, player);
        }
    }

    /** Goes to where the area can be seen. */
    private void arrive(Minecraft client) {
        BlockPos middle = new BlockPos(area.x(), area.y(), area.z());
        if (!Reach.isLoaded(client, middle)) {
            if (++journeys > MAX_JOURNEYS) {
                walker.stop(client, "I can't get to " + name + ".");
                return;
            }
            travel(client, Trip.AREA, new Target.Place(name, new Goal.Near(new Pos(area.x(), area.y(), area.z()), NEAR)));
            // The server may still be sending what is there.
            pause = LOOK_TICKS;
            return;
        }
        looked = true;
        look(client);
    }

    private void travel(Minecraft client, Trip kind, Target target) {
        trip = kind;
        walker.travel(client, target);
    }

    /** Looks for what is ripe wherever the land is loaded. */
    private void look(Minecraft client) {
        for (ChunkPos c : chunks()) {
            LevelChunk chunk = client.level.getChunkSource().getChunkNow(c.x(), c.z());
            if (chunk == null) {
                continue;
            }
            visited.add(c);
            BlockScan.scan(chunk, state -> Crop.of(state) != null, p -> {
                BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
                BlockState state = client.level.getBlockState(pos);
                if (!area.protects(p.x(), p.z()) || Math.abs(p.y() - area.y()) > HEIGHT || done.contains(pos) || keep.test(state)) {
                    return;
                }
                Crop crop = Crop.of(state);
                if (crop.isRipe(client.level, pos)) {
                    ripe.add(pos);
                } else if (crop != Crop.FRUIT) {
                    unripe = true;
                }
            });
        }
    }

    private List<ChunkPos> chunks() {
        List<ChunkPos> all = new ArrayList<>();
        for (int x = area.x() - area.protectX() >> 4; x <= area.x() + area.protectX() >> 4; x++) {
            for (int z = area.z() - area.protectZ() >> 4; z <= area.z() + area.protectZ() >> 4; z++) {
                all.add(new ChunkPos(x, z));
            }
        }
        return all;
    }

    // Harvesting

    private static double distance(LocalPlayer player, BlockPos pos) {
        return Vec3.atCenterOf(pos).distanceTo(player.getEyePosition());
    }

    private static List<BlockPos> inReach(LocalPlayer player, Set<BlockPos> places) {
        return places.stream().filter(p -> distance(player, p) <= REACH).sorted(Comparator.comparingDouble(p -> distance(player, p))).toList();
    }

    /** Harvests one plant that is in reach. False when there is none. */
    private boolean harvest(Minecraft client, LocalPlayer player) {
        for (BlockPos pos : inReach(player, ripe)) {
            BlockState state = player.level().getBlockState(pos);
            Crop crop = Crop.of(state);
            if (crop == null || !crop.isRipe(player.level(), pos)) {
                // It has gone in the meantime.
                ripe.remove(pos);
                continue;
            }
            if (!hasRoom(player, crop.gives(state))) {
                ripe.remove(pos);
                done.add(pos);
                left++;
                continue;
            }
            if (isTight(player) && (canPlant(player) || falling > 0 || !pickup.open(player).isEmpty())) {
                return false;
            }
            BlockHitResult hit = walker.aimAt(player, player.getEyePosition(), pos);
            if (hit == null) {
                continue;
            }
            Walker.face(player, hit.getLocation());
            if (crop.isPicked()) {
                Hands.free(player);
                client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
                player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
                pause = PICK_TICKS;
                harvested(client, new Bed(pos, crop, state));
            } else if (state.getDestroySpeed(player.level(), pos) > 0) {
                digging = pos;
                digTicks = 0;
                dig(client, player);
            } else {
                int slot = luckiest(player);
                if (slot >= 0) {
                    Tools.hold(client, slot);
                }
                client.gameMode.startDestroyBlock(pos, hit.getDirection());
                player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
                if (player.level().getBlockState(pos).getBlock() != state.getBlock()) {
                    harvested(client, new Bed(pos, crop, state));
                } else if (tries.merge(pos, 1, Integer::sum) >= MAX_TRIES) {
                    giveUp(pos);
                }
            }
            return true;
        }
        return false;
    }

    /** Whether to harvest one at a time, so that nothing stays on the ground and the seeds are sure to fit. */
    private static boolean isTight(LocalPlayer player) {
        return free(player) < SPARE_SLOTS;
    }

    private boolean canPlant(LocalPlayer player) {
        return bare.values().stream().anyMatch(bed -> hasSeed(player, bed));
    }

    private static int free(LocalPlayer player) {
        int free = 0;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            free += player.getInventory().getItem(slot).isEmpty() ? 1 : 0;
        }
        return free;
    }

    /** Whether at least one of each of these items fits in the inventory. */
    static boolean hasRoom(LocalPlayer player, Set<Item> items) {
        return free(player) >= items.stream().filter(i -> player.getInventory().getSlotWithRemainingSpace(new ItemStack(i)) < 0).count();
    }

    /** Works on something that takes a moment, such as a melon. */
    private void dig(Minecraft client, LocalPlayer player) {
        BlockState state = player.level().getBlockState(digging);
        Crop crop = Crop.of(state);
        if (crop == null) {
            harvested(client, new Bed(digging, Crop.of(dug), dug));
            digging = null;
            return;
        }
        dug = state;
        if (walker.aimAt(player, player.getEyePosition(), digging) == null || !walker.dig(client, player, digging) || ++digTicks > MAX_DIG_TICKS) {
            if (tries.merge(digging, 1, Integer::sum) >= MAX_TRIES) {
                giveUp(digging);
            }
            digging = null;
        }
    }

    private void harvested(Minecraft client, Bed bed) {
        ripe.remove(bed.pos);
        done.add(bed.pos);
        falling = FALL_TICKS;
        pickup.add(bed.pos);
        harvested.merge(bed.was.getBlock().getName().getString(), 1, Integer::sum);
        if (bed.crop.isReplanted()) {
            bare.put(bed.pos, bed);
        }
        int done = harvested.values().stream().mapToInt(i -> i).sum();
        Status.progress(client, "Harvested " + done + " of " + (done + ripe.size()));
    }

    private void giveUp(BlockPos pos) {
        if (ripe.remove(pos) || bare.remove(pos) != null) {
            unreachable++;
        }
        done.add(pos);
    }

    /** The slot with the tool that makes plants give the most, or -1 when none does. Plants don't wear it out. */
    private static int luckiest(LocalPlayer player) {
        Holder<Enchantment> fortune = player.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.FORTUNE);
        int best = -1, most = 0;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            int level = EnchantmentHelper.getItemEnchantmentLevel(fortune, player.getInventory().getItem(slot));
            if (level > most) {
                best = slot;
                most = level;
            }
        }
        return best;
    }

    // Planting

    private static boolean hasSeed(LocalPlayer player, Bed bed) {
        return player.getAbilities().instabuild || Hands.find(player, bed.crop.seed(bed.was)) >= 0;
    }

    /** Plants one that is in reach. False when there is none. */
    private boolean plant(Minecraft client, LocalPlayer player) {
        for (BlockPos pos : inReach(player, bare.keySet())) {
            Bed bed = bare.get(pos);
            if (!canGrow(player.level(), bed)) {
                bare.remove(pos);
                lost++;
                continue;
            }
            BlockHitResult hit = hasSeed(player, bed) ? aimAtBed(player, player.getEyePosition(), bed) : null;
            if (hit == null || !Hands.hold(client, player, bed.crop.seed(bed.was))) {
                continue;
            }
            Walker.face(player, hit.getLocation());
            if (bed.crop == Crop.COCOA && !pos.equals(aimed)) {
                // Which side it grows on depends on where the server thinks the player looks.
                aimed = pos;
                pause = TURN_TICKS;
                return true;
            }
            aimed = null;
            if (client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) {
                player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
                bare.remove(pos);
                planted.put(pos, bed);
            } else if (tries.merge(pos, 1, Integer::sum) >= MAX_TRIES) {
                giveUp(pos);
            }
            pause = walker.hasBreakPause() ? PLACE_TICKS - 1 : 0;
            return true;
        }
        return false;
    }

    /** Whether the ground is still right and nothing is in the way. */
    private static boolean canGrow(Level level, Bed bed) {
        return level.getBlockState(bed.pos).canBeReplaced() && bed.crop.young(bed.was).canSurvive(level, bed.pos);
    }

    /** Where to click to plant here again, or null when that can't be done from there. */
    private static BlockHitResult aimAtBed(LocalPlayer player, Vec3 eye, Bed bed) {
        Direction side = bed.crop.side(bed.was);
        BlockPos ground = bed.pos.relative(side.getOpposite());
        AABB box = player.level().getBlockState(ground).getShape(player.level(), ground).bounds().move(ground);
        Vec3 center = box.getCenter();
        Vec3 middle = center.add(side.getStepX() * box.getXsize() / 2, side.getStepY() * box.getYsize() / 2, side.getStepZ() * box.getZsize() / 2);
        List<Vec3> points = new ArrayList<>(List.of(middle));
        for (Direction d : Direction.values()) {
            if (d.getAxis() != side.getAxis()) {
                points.add(middle.add(Vec3.atLowerCornerOf(d.getUnitVec3i()).scale(FACE_EDGE)));
            }
        }
        for (Vec3 point : points) {
            Vec3 end = eye.add(point.subtract(eye).normalize().scale(player.blockInteractionRange()));
            BlockHitResult hit = player.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(ground) && hit.getDirection() == side) {
                return hit;
            }
        }
        return null;
    }

    /** What was planted but isn't there, because the server didn't agree or something has trampled it. */
    private void checkPlanted(Level level) {
        for (Bed bed : planted.values()) {
            if (level.getBlockState(bed.pos).getBlock() == bed.crop.young(bed.was).getBlock()) {
                replanted++;
            } else if (tries.merge(bed.pos, 1, Integer::sum) < MAX_TRIES && canGrow(level, bed)) {
                bare.put(bed.pos, bed);
            } else {
                lost++;
            }
        }
        planted.clear();
    }

    // Moving on

    /** Sets off to whatever is nearest: something ripe, a bed that is still empty or an item on the ground. */
    private void move(Minecraft client, LocalPlayer player) {
        if (current != null && !ripe.contains(current) && !(bare.containsKey(current) && hasSeed(player, bare.get(current)))) {
            current = null;
        }
        boolean tight = isTight(player);
        List<ItemEntity> drops = tight || current == null ? pickup.open(player) : List.of();
        if (tight && (!drops.isEmpty() || falling > 0 || canPlant(player)) && ripe.contains(current)) {
            current = null;
        }
        if (current == null) {
            BlockPos next = nearest(player, tight);
            ItemEntity drop = drops.stream().filter(item -> item.tickCount >= Pickup.DROP_TICKS).findFirst().orElse(null);
            if (drop != null && (next == null || drop.distanceTo(player) <= distance(player, next) + DROPS_FIRST || tight)) {
                trip = Trip.DROP;
                pickup.travel(client, player);
                return;
            }
            boolean waiting = !drops.isEmpty() || falling > 0;
            if (next == null || tight && waiting && !bare.containsKey(next)) {
                if (waiting) {
                    // Nothing can be picked up yet.
                    return;
                }
                finish(client, player);
                return;
            }
            current = next;
            onlyFar = false;
            near = new Reach(walker);
            far = new Reach(walker);
        }
        go(client, player);
    }

    /** @param bedsFirst whether to leave what is ripe until everything is planted */
    private BlockPos nearest(LocalPlayer player, boolean bedsFirst) {
        List<BlockPos> all = new ArrayList<>(bedsFirst && canPlant(player) ? Set.of() : ripe);
        bare.values().stream().filter(bed -> hasSeed(player, bed)).forEach(bed -> all.add(bed.pos));
        return all.stream().min(Comparator.comparingDouble(p -> distance(player, p))).orElse(null);
    }

    private void go(Minecraft client, LocalPlayer player) {
        BlockPos pos = current;
        Bed bed = bare.get(pos);
        trip = Trip.PLANT;
        Reach.Result result = (onlyFar ? far : near).go(client, player, pos, (eye, body, now) ->
                (now || onlyFar || eye.distanceTo(new Vec3(pos.getX() + 0.5, eye.y, pos.getZ() + 0.5)) <= CLOSE)
                        && (bed == null ? walker.aimAt(player, eye, pos) : aimAtBed(player, eye, bed)) != null);
        if (result != Reach.Result.BUSY) {
            trip = Trip.NONE;
        }
        if (result == Reach.Result.FAILED && !onlyFar) {
            onlyFar = true;
        } else if (result == Reach.Result.FAILED || result == Reach.Result.THERE && tries.merge(pos, 1, Integer::sum) >= MAX_TRIES) {
            giveUp(pos);
            current = null;
        }
    }

    /** Looks once more, as something may have ripened or come into view, and then ends. */
    private void finish(Minecraft client, LocalPlayer player) {
        checkPlanted(player.level());
        pickup.clear();
        if (nearest(player, false) != null) {
            return;
        }
        look(client);
        if (!ripe.isEmpty()) {
            return;
        }
        if (left == 0) {
            ChunkPos next = chunks().stream().filter(c -> !visited.contains(c)).min(Comparator.comparingDouble(c ->
                    Math.hypot(c.getMiddleBlockX() - player.getX(), c.getMiddleBlockZ() - player.getZ()))).orElse(null);
            if (next != null) {
                visited.add(next);
                travel(client, Trip.AREA, new Target.Place("the rest of " + name, new Goal.Column(next.getMiddleBlockX(), next.getMiddleBlockZ())));
                pause = LOOK_TICKS;
                return;
            }
        }
        end(client);
    }

    private void end(Minecraft client) {
        boolean good = left == 0 && bare.isEmpty() && lost == 0 && unreachable == 0 && !(harvested.isEmpty() && !unripe);
        String result = summary();
        if (home == null) {
            if (good) {
                walker.done(client, result);
            } else {
                walker.stop(client, result);
            }
            return;
        }
        if (!announced) {
            announced = true;
            Status.step(client, "Returning to " + home.name());
            if (!good) {
                Walker.say(client, result + " Returning to " + home.name() + ".", ChatFormatting.YELLOW);
            }
        }
        travel(client, Trip.HOME, home);
    }

    private String summary() {
        if (harvested.isEmpty() && left == 0 && unreachable == 0) {
            return unripe ? "Nothing is ripe around " + name + " yet." : "There are no crops around " + name + ".";
        }
        StringBuilder text = new StringBuilder(harvested.isEmpty() ? "Harvested nothing." : "Harvested " + harvested.entrySet().stream()
                .map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", ")) + (replanted == 0 ? "." : " and planted " + replanted + " again."));
        if (left > 0) {
            text.append(" Your inventory is full, so I left ").append(left).append(".");
        }
        if (!bare.isEmpty()) {
            Set<String> seeds = bare.values().stream().map(b -> Recipes.name(b.crop.seed(b.was))).collect(Collectors.toSet());
            text.append(" ").append(bare.size()).append(bare.size() == 1 ? " place is" : " places are").append(" still empty, because there are no ")
                    .append(String.join(" or ", seeds)).append(" left.");
        }
        if (lost > 0) {
            text.append(" ").append(lost).append(lost == 1 ? " place" : " places").append(" couldn't be planted again.");
        }
        if (unreachable > 0) {
            text.append(" I couldn't get to ").append(unreachable).append(" more.");
        }
        return text.toString();
    }
}
