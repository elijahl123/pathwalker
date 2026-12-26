package pathwalker;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Goes to a block and does something with it there, then perhaps to the next one. */
abstract class SiteJob implements Job {
    private static final int MAX_JOURNEYS = 3;
    /** Lets the server send what is there. */
    private static final int LOOK_TICKS = 10;

    protected final Walker walker;
    protected Site site;
    protected final Reach reach;
    /** The blocks that are left to try, or null before the player has looked. */
    private Deque<BlockPos> left;
    protected BlockPos current;
    /** Whether the player is there and at work. */
    protected boolean acting;
    protected int pause;
    /** Why the last one didn't work out. */
    protected String problem;
    private int journeys;
    private int looking;

    SiteJob(Walker walker, Site site) {
        this.walker = walker;
        this.site = site;
        this.reach = new Reach(walker);
    }

    /** The blocks to try, the best first. */
    abstract List<BlockPos> choose(Minecraft client, LocalPlayer player);

    /** Whether it can be done to the current block from somewhere. */
    abstract boolean canDo(LocalPlayer player, Vec3 eye, AABB body, boolean now);

    /** Called every tick once the player is there, until {@link #next} or the end of the job. */
    abstract void act(Minecraft client, LocalPlayer player);

    /** Called when there is no block left to try. */
    abstract void finish(Minecraft client, LocalPlayer player);

    /** Goes on with the next block. */
    protected void next() {
        acting = false;
        current = null;
    }

    /** Has a new look at what is there before the next one. */
    protected void lookAgain() {
        next();
        left = null;
        looking = LOOK_TICKS;
    }

    @Override
    public boolean worksBehindScreen() {
        return false;
    }

    @Override
    public void failed(String reason) {
        if (current != null) {
            reach.failed();
        } else {
            journeys = MAX_JOURNEYS;
        }
    }

    @Override
    public String title() {
        return "the work at a " + site.kind();
    }

    @Override
    public void close() { }

    @Override
    public void work(Minecraft client, LocalPlayer player) {
        walker.stay(client, player);
        if (pause > 0) {
            pause--;
            return;
        }
        if (acting) {
            act(client, player);
            return;
        }
        if (left == null) {
            Target journey = site.journey(client, player);
            if (journey != null) {
                if (++journeys > MAX_JOURNEYS) {
                    walker.stop(client, "I can't get to " + (site.at() == null ? site.name() : Site.place(site.at())) + ".");
                    return;
                }
                looking = 0;
                walker.travel(client, journey);
                return;
            }
            if (looking++ < (journeys > 0 ? LOOK_TICKS : 0)) {
                return;
            }
            site = site.identified(client.level);
            left = new ArrayDeque<>(choose(client, player));
            if (!walker.active()) {
                return;
            }
        }
        if (current == null) {
            current = left.poll();
            if (current == null) {
                finish(client, player);
                return;
            }
        }
        switch (reach.go(client, player, current, (eye, body, now) -> canDo(player, eye, body, now))) {
            case BUSY -> { }
            case THERE -> acting = true;
            case FAILED -> {
                problem = "I can't get to a place next to the " + site.kind() + " at " + Site.place(current) + ".";
                next();
            }
        }
    }
}
