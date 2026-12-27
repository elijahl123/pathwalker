package pathwalker;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import pathwalker.core.Goal;
import pathwalker.core.Pos;

/** The area around a waypoint where the player keeps things: goes there and sees which chests, crafting tables and furnaces there are. */
final class Storage {
    /** Chests may take a moment to show after a long trip. */
    private static final int LOOK_TICKS = 10;
    private static final int NEAR = 5;

    enum Result { BUSY, FOUND, FAILED }

    /**
     * Where to craft and smelt. Empty where any table or furnace will do.
     *
     * @param tables   the crafting tables to use
     * @param furnaces the furnaces to use
     * @param newFurnace whether the furnaces around can't be reached, so that a new one is needed
     */
    record Workshop(Set<BlockPos> tables, Set<BlockPos> furnaces, boolean newFurnace) {
        static final Workshop ANY = new Workshop(Set.of(), Set.of(), false);

    }

    private final Walker walker;
    private final String name;
    private final Waypoints.Waypoint waypoint;
    private List<Chests.Chest> chests = List.of();
    private Workshop workshop = Workshop.ANY;
    private boolean travelled;
    private boolean unreachable;
    private boolean done;
    private boolean found;
    private int looking;

    Storage(Walker walker, String name, Waypoints.Waypoint waypoint) {
        this.walker = walker;
        this.name = name;
        this.waypoint = waypoint;
    }

    String name() {
        return name;
    }

    Waypoints.Waypoint place() {
        return waypoint;
    }

    /** Whether the player has been there, or could not get there. */
    boolean isDone() {
        return done;
    }

    /** Whether the player has been there, so that it can be reached. */
    boolean isFound() {
        return found;
    }

    /** Goes there again. */
    void goBack(Minecraft client) {
        walker.travel(client, new Target.Place(name, new Goal.Near(new Pos(waypoint.x(), waypoint.y(), waypoint.z()), NEAR)));
    }

    /** Whether the player is on the way there. */
    boolean isVisiting() {
        return travelled && !done;
    }

    boolean isNear(LocalPlayer player) {
        return Math.abs(player.getY() - waypoint.y()) <= Chests.HEIGHT && (waypoint.protects(player.getBlockX(), player.getBlockZ())
                || Math.hypot(player.getX() - waypoint.x(), player.getZ() - waypoint.z()) <= NEAR);
    }

    void failed() {
        unreachable = true;
    }

    List<Chests.Chest> chests() {
        return chests;
    }

    Workshop workshop() {
        return workshop;
    }

    /** Doesn't use what can't be reached any more. False when that is not why something failed. */
    boolean dropped(String reason) {
        if (CraftingJob.NO_TABLE.equals(reason) && !workshop.tables.isEmpty()) {
            workshop = new Workshop(Set.of(), workshop.furnaces, false);
        } else if (SmeltingJob.NO_FURNACE.equals(reason) && !workshop.furnaces.isEmpty()) {
            workshop = new Workshop(workshop.tables, Set.of(), true);
        } else {
            if (reason == null) {
                // Now there is a new one, if it was needed.
                workshop = new Workshop(workshop.tables, workshop.furnaces, false);
            }
            return false;
        }
        return true;
    }

    /** Goes there and looks around. To be called every tick until that has worked or failed. */
    Result visit(Minecraft client, LocalPlayer player) {
        if (!isNear(player)) {
            if (travelled || unreachable) {
                done = true;
                return Result.FAILED;
            }
            travelled = true;
            goBack(client);
            return Result.BUSY;
        }
        travelled = true;
        if (looking++ < LOOK_TICKS) {
            return Result.BUSY;
        }
        done = true;
        found = true;
        chests = Chests.find(client.level, player, waypoint);
        workshop = new Workshop(find(client, player, Blocks.CRAFTING_TABLE), find(client, player, Blocks.FURNACE), false);
        PathwalkerClient.LOGGER.info("The storage at {} has {} chests, {}", name, chests.size(), workshop);
        return Result.FOUND;
    }

    private Set<BlockPos> find(Minecraft client, LocalPlayer player, Block block) {
        Set<BlockPos> found = new HashSet<>();
        int view = client.options.getEffectiveRenderDistance() + 1;
        for (int dx = -view; dx <= view; dx++) {
            for (int dz = -view; dz <= view; dz++) {
                LevelChunk chunk = client.level.getChunkSource().getChunkNow((player.getBlockX() >> 4) + dx, (player.getBlockZ() >> 4) + dz);
                if (chunk != null) {
                    BlockScan.scan(chunk, state -> state.is(block), p -> {
                        if (waypoint.protects(p.x(), p.z()) && Math.abs(p.y() - waypoint.y()) <= Chests.HEIGHT) {
                            found.add(new BlockPos(p.x(), p.y(), p.z()));
                        }
                    });
                }
            }
        }
        return found;
    }
}
