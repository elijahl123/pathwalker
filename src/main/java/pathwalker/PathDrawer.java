package pathwalker;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import pathwalker.core.Cell;
import pathwalker.core.Path;
import pathwalker.core.Pos;
import pathwalker.core.Step;

/** Shows the rest of the path in the world. Everything is visible through blocks, so the route can always be seen. */
final class PathDrawer {
    private static final int LINE = Status.ROUTE;
    private static final int DIG = Status.WORK;
    private static final int DIG_FILL = 0x40FF7733;
    private static final int GOAL = Status.GOAL;
    private static final int GOAL_FILL = 0x4044FF66;
    private static final int QUEUE = Status.WAITING;
    private static final int QUEUE_FILL = 0x30FFDD33;
    private static final int NOW = Status.WORK;
    private static final int NOW_FILL = 0x60FF7733;
    /** Keeps the line just clear of the ground. */
    private static final double LIFT = 0.15;
    private static final int MAX_STEPS = 256;

    private PathDrawer() { }

    /**
     * Call once per tick: what is drawn stays on screen until the next one.
     *
     * @param index the step the player has reached
     * @param goal  the box to mark as the destination, or null
     */
    static void draw(Minecraft client, WorldView view, Path path, int index, AABB goal) {
        // While the server has time frozen, the game keeps old shapes instead of replacing them each tick.
        if (!client.level.tickRateManager().runsNormally()) {
            return;
        }
        List<Step> steps = path.steps();
        int last = Math.min(steps.size() - 1, index + MAX_STEPS);
        try (Gizmos.TemporaryCollection ignored = client.collectPerTickGizmos()) {
            Set<Pos> digging = new HashSet<>();
            Vec3 from = client.player.position().add(0, LIFT, 0);
            for (int i = index + 1; i <= last; i++) {
                Vec3 to = point(view, steps.get(i).pos());
                if (steps.get(i).move().rides()) {
                    to = to.add(0.5, 0, 0.5);
                }
                Gizmos.line(from, to, LINE, 4).setAlwaysOnTop();
                from = to;
                for (Pos p : steps.get(i).clearance(steps.get(i - 1).pos())) {
                    Cell cell = view.now(p);
                    if (!cell.passable() && !cell.door() && cell.loaded() && digging.add(p)) {
                        Gizmos.cuboid(new BlockPos(p.x(), p.y(), p.z()), 0.01F,
                                GizmoStyle.strokeAndFill(DIG, 2, DIG_FILL)).setAlwaysOnTop();
                    }
                }
            }
            if (goal != null) {
                Gizmos.cuboid(goal.inflate(0.03), GizmoStyle.strokeAndFill(GOAL, 3, GOAL_FILL)).setAlwaysOnTop();
            }
        }
    }

    /**
     * Marks the blocks that will be mined together, and call once per tick.
     *
     * @param working whether the first of them is being broken, which gets another colour
     */
    static void drawQueue(Minecraft client, List<BlockPos> queue, boolean working) {
        if (queue.isEmpty() || !client.level.tickRateManager().runsNormally()) {
            return;
        }
        try (Gizmos.TemporaryCollection ignored = client.collectPerTickGizmos()) {
            for (int i = 0; i < queue.size(); i++) {
                Gizmos.cuboid(queue.get(i), 0.02F, i == 0 && working ? GizmoStyle.strokeAndFill(NOW, 3, NOW_FILL)
                        : GizmoStyle.strokeAndFill(QUEUE, 2, QUEUE_FILL)).setAlwaysOnTop();
            }
        }
    }

    /** The middle of the surface the player will stand on, which is lower on slabs and similar. */
    private static Vec3 point(WorldView view, Pos p) {
        double top = view.now(p.x(), p.y() - 1, p.z()).top();
        return new Vec3(p.x() + 0.5, p.y() + (top > 0 ? top - 1 : 0) + LIFT, p.z() + 0.5);
    }
}
