package pathwalker;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Notices when the server didn't accept a block that was placed. The game takes the item out of the hand at once, and
 * when the server then says no, which it does without a word when it has the player a step behind, only the block comes
 * back. From then on the inventory on screen is one short, or shows something in a slot that holds something else. So
 * whenever a placed block is gone again, the server is asked what the player really carries.
 */
public final class Refused {
    /** For how many ticks to watch whether a block is still there. A server that is busy can take that long to say no. */
    private static final int LATE = 600;
    private static final int APART = 5;

    private record Click(BlockPos pos, BlockState before, BlockState placed, long tick) { }

    private static final List<Click> CLICKS = new ArrayList<>();
    private static Item held;
    private static int count;
    private static BlockPos on;
    private static BlockPos beside;
    private static BlockState onBefore;
    private static BlockState besideBefore;
    private static long ticks;
    private static long asked = -APART;
    /** How often the inventory was asked for again, for tests. */
    static int times;
    /** How often the server has sent everything the player carries. An answer to {@link #ask} makes it go up. */
    static volatile int answers;

    private Refused() { }

    /** Called just before the game clicks on a block with what is in a hand. */
    public static void before(LocalPlayer player, InteractionHand hand, BlockHitResult hit) {
        ItemStack stack = player.getItemInHand(hand);
        held = stack.getItem();
        count = stack.getCount();
        on = hit.getBlockPos();
        beside = on.relative(hit.getDirection());
        onBefore = player.level().getBlockState(on);
        besideBefore = player.level().getBlockState(beside);
    }

    /** Called right after that. */
    public static void after(LocalPlayer player, InteractionHand hand) {
        if (held == null || on == null) {
            return;
        }
        ItemStack stack = player.getItemInHand(hand);
        boolean used = !player.getAbilities().instabuild && (stack.isEmpty() || stack.is(held)) && stack.getCount() < count;
        if (used) {
            // Whichever of the two places has changed is where the game put it.
            for (BlockPos pos : List.of(beside, on)) {
                BlockState before = pos == on ? onBefore : besideBefore, now = player.level().getBlockState(pos);
                if (now != before) {
                    CLICKS.add(new Click(pos, before, now, ticks));
                    break;
                }
            }
        }
        held = null;
        on = null;
    }

    static void tick(Minecraft client) {
        ticks++;
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            CLICKS.clear();
            return;
        }
        boolean gone = false;
        for (Iterator<Click> all = CLICKS.iterator(); all.hasNext();) {
            Click click = all.next();
            long age = ticks - click.tick;
            if (age >= 2) {
                BlockState now = client.level.getBlockState(click.pos);
                if (now == click.before && now != click.placed) {
                    PathwalkerClient.LOGGER.info("The server didn't take the block placed at {}, asking what you really carry",
                            click.pos.toShortString());
                    gone = true;
                    all.remove();
                    continue;
                }
            }
            if (age >= LATE) {
                all.remove();
            }
        }
        if (gone && ticks - asked >= APART) {
            asked = ticks;
            ask(player);
        }
    }

    /** Called when the server has sent everything the player carries. */
    public static void answered() {
        answers++;
    }

    /** Has the server send everything the player carries again. */
    public static void ask(LocalPlayer player) {
        times++;
        AbstractContainerMenu menu = player.containerMenu;
        // A click on nothing, numbered so that the server takes it for out of date and sends everything again.
        player.connection.send(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(menu.containerId,
                menu.getStateId() - 1, (short) -1, (byte) 0, ContainerInput.PICKUP,
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), net.minecraft.network.HashedStack.EMPTY));
    }
}
