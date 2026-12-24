package pathwalker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A building read from a file: those of WorldEdit (.schem), Litematica (.litematic) and the game's own structure blocks
 * (.nbt). Files from older versions of the game are brought up to date.
 */
final class Schematic {
    static final Path FOLDER = FabricLoader.getInstance().getGameDir().resolve("schematics");
    private static final List<String> ENDINGS = List.of(".schem", ".litematic", ".nbt");
    /** Since this version of the data, block states are saved as "id" and "properties" instead of "Name" and "Properties". */
    private static final int RENAMED = 5006;
    private static final int MAX_FOLDERS = 4;
    private static final long MAX_BYTES = 256L << 20;
    private static final int MAX_SIDE = 512;
    private static final int MAX_VOLUME = 8_000_000;

    /** Something is wrong with the file, in words for the player. */
    static final class Unreadable extends Exception {
        Unreadable(String message) {
            super(message);
        }
    }

    /** All blocks except air, with 0 as the lowest x, y and z of any of them. */
    private final Map<BlockPos, BlockState> blocks;
    /** Kinds of blocks this version of the game doesn't have. */
    private final List<String> unknown;
    private final BlockPos size;

    private Schematic(Map<BlockPos, BlockState> blocks, List<String> unknown) {
        BlockPos low = blocks.keySet().stream().reduce(BlockPos::min).orElse(BlockPos.ZERO);
        BlockPos high = blocks.keySet().stream().reduce(BlockPos::max).orElse(BlockPos.ZERO);
        this.blocks = new HashMap<>();
        blocks.forEach((pos, state) -> this.blocks.put(pos.subtract(low), state));
        this.unknown = unknown;
        this.size = high.subtract(low).offset(1, 1, 1);
    }

    Map<BlockPos, BlockState> blocks() {
        return blocks;
    }

    List<String> unknown() {
        return unknown;
    }

    BlockPos size() {
        return size;
    }

    Schematic rotated(Rotation rotation) {
        Map<BlockPos, BlockState> turned = new HashMap<>();
        blocks.forEach((pos, state) -> turned.put(pos.rotate(rotation), state.rotate(rotation)));
        return new Schematic(turned, unknown);
    }

    // Files

    /** The names of all files in the folder, relative to it. */
    static List<String> names() {
        if (!Files.isDirectory(FOLDER)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(FOLDER, MAX_FOLDERS)) {
            return files.filter(Files::isRegularFile).map(p -> FOLDER.relativize(p).toString().replace('\\', '/'))
                    .filter(name -> ENDINGS.stream().anyMatch(name.toLowerCase(Locale.ROOT)::endsWith)).sorted().toList();
        } catch (IOException e) {
            PathwalkerClient.LOGGER.warn("Could not look into {}", FOLDER, e);
            return List.of();
        }
    }

    static Schematic load(String name) throws Unreadable {
        // Only names from the list, so that nothing outside the folder is read.
        List<String> names = names();
        String found = names.stream().filter(n -> n.equalsIgnoreCase(name)).findFirst()
                .or(() -> names.stream().filter(n -> n.substring(0, n.lastIndexOf('.')).equalsIgnoreCase(name)).findFirst())
                .orElse(null);
        if (found == null) {
            throw new Unreadable(name.toLowerCase(Locale.ROOT).endsWith(".schematic")
                    ? "I can't read .schematic files, which are from before Minecraft 1.13. Save it as .schem, .litematic or .nbt."
                    : "There is no schematic called " + name + " in " + FOLDER + ".");
        }
        try {
            CompoundTag file = NbtIo.readCompressed(FOLDER.resolve(found), NbtAccounter.create(MAX_BYTES));
            Schematic schematic = found.toLowerCase(Locale.ROOT).endsWith(".schem") ? sponge(file)
                    : found.toLowerCase(Locale.ROOT).endsWith(".litematic") ? litematic(file) : structure(file);
            if (schematic.blocks.isEmpty()) {
                throw new Unreadable(found + " has no blocks in it that I know.");
            }
            return schematic;
        } catch (IOException | RuntimeException e) {
            PathwalkerClient.LOGGER.warn("Could not read {}", found, e);
            throw new Unreadable("I can't read " + found + ". The file seems to be damaged or of another kind.");
        }
    }

    private static void check(long x, long y, long z) throws Unreadable {
        if (x <= 0 || y <= 0 || z <= 0) {
            throw new Unreadable("The schematic has no size.");
        }
        if (Math.max(x, Math.max(y, z)) > MAX_SIDE || x * y * z > MAX_VOLUME) {
            throw new Unreadable("The schematic is too large, " + x + " by " + y + " by " + z + " blocks.");
        }
    }

    /** Collects the blocks of a file. */
    private static final class Reader {
        private final Map<BlockPos, BlockState> blocks = new HashMap<>();
        private final List<String> unknown = new ArrayList<>();

        /** Turns a list of block states into those of this version of the game. Null for those it doesn't know. */
        List<BlockState> palette(List<CompoundTag> states, int version) {
            ListTag list = new ListTag();
            states.forEach(state -> list.add(named(state, version)));
            CompoundTag structure = new CompoundTag();
            structure.put("palette", list);
            structure.put("blocks", new ListTag());
            structure.put("entities", new ListTag());
            ListTag now = DataFixTypes.STRUCTURE.updateToCurrentVersion(DataFixers.getDataFixer(), structure, version)
                    .getListOrEmpty("palette");
            List<BlockState> palette = new ArrayList<>();
            for (int i = 0; i < states.size(); i++) {
                CompoundTag tag = now.getCompoundOrEmpty(i);
                String name = tag.getStringOr("id", "");
                BlockState state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK, tag);
                if (state.isAir() && !name.endsWith("air")) {
                    unknown.add(name);
                }
                palette.add(state);
            }
            return palette;
        }

        /** The names that go with the version. Not every program that writes these files keeps to them. */
        private static CompoundTag named(CompoundTag state, int version) {
            String id = state.getString("id").or(() -> state.getString("Name")).orElse("minecraft:air");
            CompoundTag properties = state.getCompound("properties").or(() -> state.getCompound("Properties")).orElse(null);
            CompoundTag tag = new CompoundTag();
            tag.putString(version < RENAMED ? "Name" : "id", id);
            if (properties != null) {
                tag.put(version < RENAMED ? "Properties" : "properties", properties);
            }
            return tag;
        }

        void put(BlockPos pos, BlockState state) {
            if (!state.isAir() && !state.is(Blocks.STRUCTURE_VOID)) {
                blocks.put(pos, state);
            }
        }

        Schematic done() {
            return new Schematic(blocks, unknown);
        }
    }

    /** Turns "minecraft:oak_stairs[facing=north,half=top]" into the form that the game uses. */
    private static CompoundTag parse(String text) {
        CompoundTag state = new CompoundTag();
        int bracket = text.indexOf('[');
        state.putString("Name", bracket < 0 ? text : text.substring(0, bracket));
        if (bracket >= 0) {
            CompoundTag properties = new CompoundTag();
            for (String property : text.substring(bracket + 1, text.lastIndexOf(']')).split(",")) {
                String[] parts = property.split("=", 2);
                if (parts.length == 2) {
                    properties.putString(parts[0].trim(), parts[1].trim());
                }
            }
            state.put("Properties", properties);
        }
        return state;
    }

    /** Versions 1 to 3 of the format of WorldEdit, by Sponge. */
    private static Schematic sponge(CompoundTag file) throws Unreadable {
        CompoundTag root = file.contains("Schematic") ? file.getCompoundOrEmpty("Schematic") : file;
        CompoundTag holder = root.contains("Blocks") ? root.getCompoundOrEmpty("Blocks") : root;
        int width = root.getShortOr("Width", (short) 0) & 0xffff, height = root.getShortOr("Height", (short) 0) & 0xffff;
        int length = root.getShortOr("Length", (short) 0) & 0xffff;
        check(width, height, length);
        CompoundTag names = holder.getCompoundOrEmpty("Palette");
        byte[] data = holder.getByteArray(root.contains("Blocks") ? "Data" : "BlockData").orElse(new byte[0]);
        Map<Integer, CompoundTag> byNumber = new HashMap<>();
        names.forEach((name, number) -> byNumber.put(names.getIntOr(name, 0), parse(name)));
        int most = byNumber.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
        if (most < 0 || most > MAX_VOLUME) {
            throw new Unreadable("The schematic has no list of blocks.");
        }
        List<CompoundTag> states = new ArrayList<>();
        for (int i = 0; i <= most; i++) {
            states.add(byNumber.getOrDefault(i, parse("minecraft:air")));
        }
        Reader reader = new Reader();
        // Version 1 doesn't always say, but it came with Minecraft 1.13.
        List<BlockState> palette = reader.palette(states, root.getIntOr("DataVersion", 1519));
        int at = 0;
        for (int i = 0; i < width * height * length; i++) {
            int value = 0;
            for (int shift = 0; ; shift += 7) {
                byte b = data[at++];
                value |= (b & 0x7f) << shift;
                if (b >= 0) {
                    break;
                }
            }
            reader.put(new BlockPos(i % width, i / (width * length), i / width % length), palette.get(value));
        }
        return reader.done();
    }

    private static BlockPos vector(CompoundTag tag) {
        return new BlockPos(tag.getIntOr("x", 0), tag.getIntOr("y", 0), tag.getIntOr("z", 0));
    }

    private static Schematic litematic(CompoundTag file) throws Unreadable {
        Reader reader = new Reader();
        int version = file.getIntOr("MinecraftDataVersion", 1519);
        CompoundTag regions = file.getCompoundOrEmpty("Regions");
        for (String name : regions.keySet()) {
            CompoundTag region = regions.getCompoundOrEmpty(name);
            BlockPos corner = vector(region.getCompoundOrEmpty("Position")), size = vector(region.getCompoundOrEmpty("Size"));
            int width = Math.abs(size.getX()), height = Math.abs(size.getY()), length = Math.abs(size.getZ());
            check(width, height, length);
            // A negative size means that the position is the other corner.
            BlockPos low = corner.offset(Math.min(0, size.getX() + 1), Math.min(0, size.getY() + 1), Math.min(0, size.getZ() + 1));
            List<BlockState> palette = reader.palette(region.getListOrEmpty("BlockStatePalette").compoundStream().toList(), version);
            long[] data = region.getLongArray("BlockStates").orElse(new long[0]);
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
            long mask = (1L << bits) - 1;
            for (int i = 0; i < width * height * length; i++) {
                long bit = (long) i * bits;
                int first = (int) (bit >> 6), offset = (int) (bit & 63);
                long value = data[first] >>> offset;
                if (offset + bits > 64) {
                    value |= data[first + 1] << 64 - offset;
                }
                reader.put(low.offset(i % width, i / (width * length), i / width % length), palette.get((int) (value & mask)));
            }
        }
        Schematic schematic = reader.done();
        check(schematic.size.getX(), schematic.size.getY(), schematic.size.getZ());
        return schematic;
    }

    private static Schematic structure(CompoundTag file) throws Unreadable {
        ListTag size = file.getListOrEmpty("size");
        check(size.getIntOr(0, 0), size.getIntOr(1, 0), size.getIntOr(2, 0));
        Reader reader = new Reader();
        ListTag states = file.contains("palettes") ? file.getListOrEmpty("palettes").getListOrEmpty(0) : file.getListOrEmpty("palette");
        List<BlockState> palette = reader.palette(states.compoundStream().toList(), NbtUtils.getDataVersion(file, 1519));
        file.getListOrEmpty("blocks").compoundStream().forEach(block -> {
            ListTag pos = block.getListOrEmpty("pos");
            reader.put(new BlockPos(pos.getIntOr(0, 0), pos.getIntOr(1, 0), pos.getIntOr(2, 0)), palette.get(block.getIntOr("state", 0)));
        });
        return reader.done();
    }
}
