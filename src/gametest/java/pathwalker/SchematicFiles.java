package pathwalker;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Small buildings to test with, and the three kinds of files they can be saved as. */
final class SchematicFiles {
    private SchematicFiles() { }

    static BlockState state(String text) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, "minecraft:" + text, false).blockState();
        } catch (CommandSyntaxException e) {
            throw new IllegalArgumentException(text, e);
        }
    }

    /** Puts a building together from boxes of blocks. */
    static final class Design {
        final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();

        Design box(int x1, int y1, int z1, int x2, int y2, int z2, String block) {
            for (BlockPos p : BlockPos.betweenClosed(x1, y1, z1, x2, y2, z2)) {
                blocks.put(p.immutable(), state(block));
            }
            return this;
        }

        Design at(int x, int y, int z, String block) {
            return box(x, y, z, x, y, z, block);
        }

        BlockPos size() {
            return blocks.keySet().stream().reduce(BlockPos.ZERO, BlockPos::max).offset(1, 1, 1);
        }

        BlockState get(int x, int y, int z) {
            return blocks.getOrDefault(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
        }
    }

    /** A cottage of 7 by 7 with a gabled roof and all kinds of blocks that have to be placed in a certain way. */
    static Design cottage() {
        Design d = new Design();
        d.box(0, 0, 0, 6, 0, 6, "cobblestone").box(1, 0, 1, 5, 0, 5, "oak_planks");
        d.box(0, 1, 0, 6, 3, 6, "spruce_planks").box(1, 1, 1, 5, 3, 5, "air");
        for (int[] c : new int[][] {{0, 0}, {6, 0}, {0, 6}, {6, 6}}) {
            d.box(c[0], 1, c[1], c[0], 3, c[1], "oak_log");
        }
        d.at(3, 1, 6, "oak_door[facing=north,half=lower,hinge=right]").at(3, 2, 6, "oak_door[facing=north,half=upper,hinge=right]");
        d.at(0, 2, 3, "glass_pane[north=true,south=true]").at(6, 2, 3, "glass_pane[north=true,south=true]").at(3, 2, 0, "glass");
        for (int i = 0; i <= 3; i++) {
            d.box(i, 4 + i, 0, i, 4 + i, 6, i == 3 ? "oak_slab[type=bottom]" : "oak_stairs[facing=east]");
            if (i < 3) {
                d.box(6 - i, 4 + i, 0, 6 - i, 4 + i, 6, "oak_stairs[facing=west]");
                d.box(i + 1, 4 + i, 0, 5 - i, 4 + i, 0, "spruce_planks").box(i + 1, 4 + i, 6, 5 - i, 4 + i, 6, "spruce_planks");
            }
        }
        d.box(1, 3, 3, 5, 3, 3, "spruce_log[axis=x]").at(3, 2, 3, "lantern[hanging=true]");
        d.at(1, 1, 1, "red_bed[facing=north,part=head]").at(1, 1, 2, "red_bed[facing=north,part=foot]");
        d.at(5, 1, 1, "chest[facing=west,type=left]").at(5, 1, 2, "chest[facing=west,type=right]").at(5, 1, 4, "furnace[facing=west]");
        d.at(1, 1, 5, "candle[candles=3]").at(5, 1, 5, "smooth_stone_slab[type=double]").at(5, 2, 5, "potted_poppy");
        d.at(1, 2, 4, "wall_torch[facing=east]").at(3, 1, 2, "red_carpet").at(1, 3, 1, "oak_stairs[facing=north,half=top]");
        d.at(4, 2, 5, "oak_button[face=wall,facing=north]").at(1, 1, 4, "barrel[facing=up]").at(5, 2, 2, "ladder[facing=west]");
        d.at(5, 1, 3, "oak_trapdoor[facing=west,half=bottom]");
        d.blocks.values().removeIf(BlockState::isAir);
        return d;
    }

    /** A timber frame with logs, stairs and trapdoors that face every way, many of them with nothing to click on. */
    static Design frame() {
        Design d = new Design();
        d.box(2, 0, 2, 8, 6, 8, "white_wool").box(3, 0, 3, 7, 6, 7, "air").box(5, 0, 8, 5, 1, 8, "air");
        for (int[] c : new int[][] {{2, 2}, {8, 2}, {2, 8}, {8, 8}}) {
            d.box(c[0], 0, c[1], c[0], 6, c[1], "oak_log[axis=y]");
        }
        for (int y : new int[] {3, 6}) {
            d.box(3, y, 2, 7, y, 2, "oak_log[axis=x]").box(3, y, 8, 7, y, 8, "oak_log[axis=x]");
            d.box(2, y, 3, 2, y, 7, "oak_log[axis=z]").box(8, y, 3, 8, y, 7, "oak_log[axis=z]");
        }
        d.box(4, 3, 3, 4, 3, 7, "spruce_log[axis=z]").box(6, 3, 3, 6, 3, 7, "spruce_log[axis=z]");
        // Brackets below the beams, eaves, and shutters both the way they come on a wall and the other way round.
        d.at(3, 2, 9, "oak_stairs[facing=north,half=top]").at(7, 2, 9, "oak_stairs[facing=east,half=top]");
        d.at(3, 2, 1, "oak_stairs[facing=south,half=top]").at(7, 2, 1, "oak_stairs[facing=west,half=top]");
        d.box(2, 6, 9, 8, 6, 9, "spruce_stairs[facing=south,half=top]").box(2, 6, 1, 8, 6, 1, "spruce_stairs[facing=north,half=top]");
        d.box(1, 6, 2, 1, 6, 8, "spruce_stairs[facing=west,half=top]").box(9, 6, 2, 9, 6, 8, "spruce_stairs[facing=east,half=top]");
        d.at(1, 1, 3, "oak_trapdoor[facing=west,half=bottom,open=true]").at(1, 1, 5, "oak_trapdoor[facing=west,half=top,open=true]");
        d.at(1, 1, 7, "oak_trapdoor[facing=east,half=bottom]").at(9, 1, 3, "oak_trapdoor[facing=east,half=top]");
        d.at(9, 1, 5, "oak_trapdoor[facing=north,half=top]").at(9, 4, 5, "oak_trapdoor[facing=west,half=top]");
        d.at(5, 4, 9, "oak_trapdoor[facing=north,half=top]").at(3, 4, 9, "oak_trapdoor[facing=south,half=bottom,open=true]");
        d.at(5, 4, 1, "oak_trapdoor[facing=south,half=bottom]").at(3, 4, 1, "oak_trapdoor[facing=east,half=top]");
        // Logs that touch the wall with their sides only.
        d.at(1, 4, 3, "stripped_oak_log[axis=y]").at(1, 4, 7, "stripped_oak_log[axis=z]").at(9, 3, 7, "stripped_oak_log[axis=z]");
        d.blocks.values().removeIf(BlockState::isAir);
        return d;
    }

    static void write(String name, Design design) {
        write(name, design, SharedConstants.getCurrentVersion().dataVersion().version(), Map.of());
    }

    /** @param names what to call some blocks instead, as older versions did. Only for .nbt files */
    static void write(String name, Design design, int version, Map<String, String> names) {
        List<BlockState> palette = new ArrayList<>(List.of(Blocks.AIR.defaultBlockState()));
        design.blocks.values().stream().distinct().filter(s -> !s.isAir()).forEach(palette::add);
        BlockPos size = design.size();
        CompoundTag file = name.endsWith(".schem") ? sponge(design, palette, size, version)
                : name.endsWith(".litematic") ? litematic(design, palette, size, version) : structure(design, palette, size, version);
        file.getListOrEmpty("palette").compoundStream().forEach(state -> names.forEach((now, then) -> {
            if (state.getStringOr("id", "").equals("minecraft:" + now)) {
                state.remove("id");
                state.putString("Name", "minecraft:" + then);
            }
        }));
        try {
            Files.createDirectories(Schematic.FOLDER.resolve(name).getParent());
            NbtIo.writeCompressed(file, Schematic.FOLDER.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static CompoundTag sponge(Design design, List<BlockState> palette, BlockPos size, int version) {
        CompoundTag names = new CompoundTag();
        for (BlockState state : palette) {
            names.putInt(BlockStateParser.serialize(state), palette.indexOf(state));
        }
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (int y = 0; y < size.getY(); y++) {
            for (int z = 0; z < size.getZ(); z++) {
                for (int x = 0; x < size.getX(); x++) {
                    int value = palette.indexOf(design.get(x, y, z));
                    for (; value > 127; value >>>= 7) {
                        data.write(value & 127 | 128);
                    }
                    data.write(value);
                }
            }
        }
        CompoundTag blocks = new CompoundTag(), schematic = new CompoundTag(), file = new CompoundTag();
        blocks.put("Palette", names);
        blocks.putByteArray("Data", data.toByteArray());
        schematic.putInt("Version", 3);
        schematic.putInt("DataVersion", version);
        schematic.putShort("Width", (short) size.getX());
        schematic.putShort("Height", (short) size.getY());
        schematic.putShort("Length", (short) size.getZ());
        schematic.put("Blocks", blocks);
        file.put("Schematic", schematic);
        return file;
    }

    private static CompoundTag vector(int x, int y, int z) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("x", x);
        tag.putInt("y", y);
        tag.putInt("z", z);
        return tag;
    }

    /** With a negative size, as Litematica saves it when the second corner lies before the first one. */
    private static CompoundTag litematic(Design design, List<BlockState> palette, BlockPos size, int version) {
        int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
        long[] data = new long[(size.getX() * size.getY() * size.getZ() * bits + 63) / 64];
        int i = 0;
        for (int y = 0; y < size.getY(); y++) {
            for (int z = 0; z < size.getZ(); z++) {
                for (int x = 0; x < size.getX(); x++, i++) {
                    long value = palette.indexOf(design.get(x, y, z));
                    for (int bit = 0; bit < bits; bit++) {
                        int at = i * bits + bit;
                        data[at / 64] |= (value >> bit & 1) << at % 64;
                    }
                }
            }
        }
        ListTag states = new ListTag();
        palette.forEach(state -> states.add(NbtUtils.writeBlockState(state)));
        CompoundTag region = new CompoundTag(), regions = new CompoundTag(), file = new CompoundTag();
        region.put("Position", vector(20, 5, 7));
        region.put("Size", vector(-size.getX(), size.getY(), -size.getZ()));
        region.put("BlockStatePalette", states);
        region.putLongArray("BlockStates", data);
        regions.put("main", region);
        file.putInt("MinecraftDataVersion", version);
        file.put("Regions", regions);
        return file;
    }

    private static CompoundTag structure(Design design, List<BlockState> palette, BlockPos size, int version) {
        ListTag states = new ListTag(), blocks = new ListTag();
        palette.forEach(state -> states.add(NbtUtils.writeBlockState(state)));
        design.blocks.forEach((p, state) -> {
            CompoundTag block = new CompoundTag();
            block.put("pos", ints(p.getX(), p.getY(), p.getZ()));
            block.putInt("state", palette.indexOf(state));
            blocks.add(block);
        });
        CompoundTag file = new CompoundTag();
        file.putInt("DataVersion", version);
        file.put("size", ints(size.getX(), size.getY(), size.getZ()));
        file.put("palette", states);
        file.put("blocks", blocks);
        file.put("entities", new ListTag());
        return file;
    }

    private static ListTag ints(int... values) {
        ListTag list = new ListTag();
        for (int value : values) {
            list.add(IntTag.valueOf(value));
        }
        return list;
    }
}
