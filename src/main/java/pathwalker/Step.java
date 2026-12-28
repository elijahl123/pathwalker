package pathwalker;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;

/**
 * One step of a procedure. It comes from ChatGPT, so nothing in it is taken on trust: there are only these actions, and
 * every name in them has to exist.
 *
 * @param what     a block, item, mob, place or file in its full form, or an empty text
 * @param amount   how many the player should have in the end, or how many to hunt or catch
 * @param counting other items that count towards the amount
 * @param waypoint where the chests or the site are, or an empty text
 * @param storage  a second waypoint, with materials to build with or where things are moved to, or an empty text
 * @param block    the kind of block to do something with, in its full form, or an empty text
 * @param at       where that block is, or null for the nearest
 * @param slot     which slot, by its name or number, or an empty text
 * @param other    what to replace or to have in hand, or null
 */
record Step(Action action, String what, int amount, List<Item> counting, String waypoint, String storage, String block, BlockPos at, String slot,
            Item other) {
    private static final int MAX_ITEMS = 36 * 64;
    private static final int MAX_CRAFTED = 999;
    private static final int MAX_CATCH = 500;
    private static final int MAX_TIMES = 64;
    private static final int MAX_SECONDS = 600;
    private static final String CONTAINER_SLOTS = "input|fuel|output|ingredient|bottle|[1-9]\\d?";
    private static final Map<String, EquipmentSlot> WORN = Map.of("head", EquipmentSlot.HEAD, "chest", EquipmentSlot.CHEST, "legs", EquipmentSlot.LEGS,
            "feet", EquipmentSlot.FEET, "offhand", EquipmentSlot.OFFHAND, "hand", EquipmentSlot.MAINHAND);
    private static final String PLACE = "-?\\d{1,8}( -?\\d{1,4})? -?\\d{1,8}";
    private static final String KIND = "#?[a-z0-9_.-]+(:[a-z0-9_./-]+)?";

    enum Action {
        CHECK_CHESTS, TAKE, MINE, CRAFT, HUNT, FISH, GOTO_WAYPOINT, GOTO_BLOCK, GOTO_MOB, GOTO_STRUCTURE, GOTO_BIOME, GOTO_POSITION,
        PUT_AWAY, SORT_CHESTS, TRANSFER_STORAGE, FARM, BUILD_STARTER_HOME, BUILD_SCHEMATIC,
        OPEN, PUT_IN, TAKE_OUT, REPLACE, PLACE, BREAK, USE_BLOCK, USE_ON_MOB, USE_ITEM, EQUIP, TAKE_OFF, DROP, WAIT,
        /** Tells ChatGPT how things stand by then and asks how to go on. */
        DECIDE_NEXT;

        /** The way it is called in the answer. */
        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Why a step can't be used. */
    static final class Invalid extends Exception {
        Invalid(String message) {
            super(message);
        }
    }

    static Step read(JsonElement json, Minecraft client, Waypoints waypoints) throws Invalid {
        if (!(json instanceof JsonObject object)) {
            throw new Invalid("A step is not an object.");
        }
        String name = text(object, "action");
        Action action = null;
        for (Action each : Action.values()) {
            action = each.id().equals(name) ? each : action;
        }
        if (action == null) {
            throw new Invalid("There is no action called " + shown(name) + ".");
        }
        String what = text(object, "what");
        String block = block(object, action), slot = text(object, "slot");
        BlockPos at = position(text(object, "at"));
        Item other = action == Action.REPLACE || action == Action.USE_BLOCK || action == Action.USE_ON_MOB
                ? text(object, "other_item").isEmpty() ? null : item(text(object, "other_item")) : null;
        if ((action == Action.BREAK || action == Action.USE_BLOCK) && block.isEmpty() && at == null) {
            throw new Invalid(name + " needs a block or a place in at.");
        }
        if (action == Action.REPLACE && other == null && slot.isEmpty()) {
            throw new Invalid("replace needs a slot or an other_item to replace.");
        }
        return new Step(action, switch (action) {
            case MINE, GOTO_BLOCK -> BlockMatcher.normalize(what).orElseThrow(() -> new Invalid("There is no block called " + shown(what) + "."));
            case TAKE, CRAFT, PUT_IN, REPLACE, USE_ITEM, EQUIP, DROP -> BuiltInRegistries.ITEM.getKey(item(what)).toString();
            case PLACE -> placeable(what);
            case OPEN, TAKE_OUT, TAKE_OFF -> what.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(item(what)).toString();
            case HUNT, GOTO_MOB, USE_ON_MOB -> mob(what);
            case GOTO_STRUCTURE, GOTO_BIOME -> matching(what, KIND, "no structure or biome");
            case GOTO_POSITION -> matching(what, PLACE, "not a position such as 100 64 -20");
            case BUILD_SCHEMATIC -> schematic(what);
            default -> "";
        }, switch (action) {
            case TAKE, MINE -> amount(object, action, MAX_ITEMS);
            case CRAFT -> amount(object, action, MAX_CRAFTED);
            case HUNT, FISH -> amount(object, action, MAX_CATCH);
            case WAIT -> amount(object, action, MAX_SECONDS);
            case PUT_IN, TAKE_OUT, REPLACE, DROP -> isGiven(object, "amount") ? amount(object, action, MAX_ITEMS) : 0;
            case PLACE, BREAK, USE_BLOCK, USE_ON_MOB, USE_ITEM -> isGiven(object, "amount") ? amount(object, action, MAX_TIMES) : 1;
            default -> 0;
        }, action == Action.TAKE || action == Action.MINE || action == Action.CRAFT ? counting(object) : List.of(), switch (action) {
            case CHECK_CHESTS, TAKE, PUT_AWAY, SORT_CHESTS, TRANSFER_STORAGE -> waypoint(text(object, "waypoint"), client, waypoints, true);
            case CRAFT -> text(object, "waypoint").isEmpty() ? "" : waypoint(text(object, "waypoint"), client, waypoints, true);
            case GOTO_WAYPOINT, FARM, BUILD_STARTER_HOME, BUILD_SCHEMATIC -> waypoint(text(object, "waypoint"), client, waypoints, false);
            case OPEN, PUT_IN, TAKE_OUT, REPLACE, PLACE, BREAK, USE_BLOCK -> text(object, "waypoint").isEmpty() ? ""
                    : waypoint(text(object, "waypoint"), client, waypoints, false);
            default -> "";
        }, action == Action.TRANSFER_STORAGE || (action == Action.BUILD_STARTER_HOME || action == Action.BUILD_SCHEMATIC) && !text(object, "storage").isEmpty()
                ? waypoint(text(object, "storage"), client, waypoints, true) : "", block, at, switch (action) {
            case PUT_IN, TAKE_OUT, REPLACE -> slot.isEmpty() ? "" : matching(slot, CONTAINER_SLOTS, "no slot of a container");
            case EQUIP, TAKE_OFF -> slot.isEmpty() ? "" : matching(slot, String.join("|", WORN.keySet()), "no place to wear something");
            default -> "";
        }, other);
    }

    private static String block(JsonObject object, Action action) throws Invalid {
        String text = text(object, "block");
        if (action != Action.OPEN && action != Action.PUT_IN && action != Action.TAKE_OUT && action != Action.REPLACE && action != Action.BREAK
                && action != Action.USE_BLOCK) {
            return "";
        }
        if (text.isEmpty() && (action == Action.BREAK || action == Action.USE_BLOCK)) {
            // It is called that for the other actions.
            text = text(object, "what");
        }
        if (text.isEmpty()) {
            return text(object, "at").isEmpty() && action != Action.BREAK && action != Action.USE_BLOCK ? Site.STORAGE : "";
        }
        String name = text;
        return BlockMatcher.normalize(name).orElseThrow(() -> new Invalid("There is no block called " + shown(name) + "."));
    }

    private static BlockPos position(String text) throws Invalid {
        if (text.isEmpty()) {
            return null;
        }
        String[] parts = matching(text.replace(",", " ").replaceAll(" +", " ").trim(), "-?\\d{1,8} -?\\d{1,4} -?\\d{1,8}", "not a place such as 100 64 -20").split(" ");
        return new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
    }

    private static String placeable(String name) throws Invalid {
        if (!(item(name) instanceof BlockItem item)) {
            throw new Invalid(shown(name) + " can't be placed as a block.");
        }
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static boolean isGiven(JsonObject object, String name) {
        return !text(object, name).isEmpty();
    }

    // Reading

    private static String text(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString().trim() : "";
    }

    /** Something from an answer that is safe and short enough to show. */
    static String shown(String text) {
        String clean = text.replace('\u00a7', ' ').replaceAll("\\p{C}", " ").trim();
        return clean.isEmpty() ? "nothing" : clean.length() > 60 ? clean.substring(0, 60) + "..." : clean;
    }

    private static int amount(JsonObject object, Action action, int most) throws Invalid {
        try {
            int amount = object.get("amount").getAsInt();
            if (amount >= 1 && amount <= most) {
                return amount;
            }
        } catch (RuntimeException e) {
            // Not a number.
        }
        throw new Invalid(action.id() + " needs an amount from 1 to " + most + ".");
    }

    private static Item item(String name) throws Invalid {
        Identifier id = Identifier.tryParse(name);
        Optional<Item> item = id == null || name.isEmpty() ? Optional.empty() : BuiltInRegistries.ITEM.getOptional(id);
        return item.orElseThrow(() -> new Invalid("There is no item called " + shown(name) + "."));
    }

    private static List<Item> counting(JsonObject object) throws Invalid {
        List<Item> items = new ArrayList<>();
        if (object.get("counting") instanceof JsonArray names) {
            for (JsonElement name : names) {
                items.add(item(name.isJsonPrimitive() ? name.getAsString().trim() : ""));
            }
        }
        // The item itself always counts.
        String what = text(object, "what");
        items.removeIf(i -> BuiltInRegistries.ITEM.getKey(i).equals(Identifier.tryParse(what)));
        return items.stream().distinct().toList();
    }

    private static String mob(String name) throws Invalid {
        Identifier id = Identifier.tryParse(name);
        if (id == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(id)) {
            throw new Invalid("There is no mob called " + shown(name) + ".");
        }
        return id.toString();
    }

    private static String matching(String text, String form, String problem) throws Invalid {
        if (!text.matches(form)) {
            throw new Invalid(shown(text) + " is " + problem + ".");
        }
        return text;
    }

    private static String schematic(String name) throws Invalid {
        return Schematic.names().stream().filter(n -> n.equalsIgnoreCase(name)).findFirst()
                .orElseThrow(() -> new Invalid("There is no schematic called " + shown(name) + "."));
    }

    private static String waypoint(String name, Minecraft client, Waypoints waypoints, boolean chests) throws Invalid {
        Waypoints.Waypoint waypoint = waypoints.here(client).get(name);
        if (waypoint == null || !waypoint.isHere(client)) {
            throw new Invalid("There is no waypoint called " + shown(name) + " in this dimension.");
        }
        if (chests && !waypoint.isProtecting()) {
            throw new Invalid("The waypoint " + name + " has no protected area, so its chests can't be used.");
        }
        return name;
    }

    // Using

    Item item() {
        return BuiltInRegistries.ITEM.getValue(Identifier.parse(what));
    }

    /** How many the player should have of the thing itself, less what the player has of the others. */
    int wanted(LocalPlayer player) {
        return amount - counting.stream().mapToInt(player.getInventory()::countItem).sum();
    }

    /** The command that does this, without the slash, or null when it takes no command. */
    String command(int count) {
        String from = waypoint.isEmpty() ? "" : " " + waypoint;
        String stored = storage.isEmpty() ? "" : " storage " + storage;
        return switch (action) {
            case MINE -> "mine " + what + " " + count;
            case CRAFT -> "craft " + what + " " + count + from;
            case HUNT -> "hunt " + what + " " + amount;
            case FISH -> "fish " + amount;
            case GOTO_WAYPOINT -> "goto waypoint" + from;
            case GOTO_BLOCK -> "goto block " + what;
            case GOTO_MOB -> "goto mob " + what;
            case GOTO_STRUCTURE -> "goto structure " + what;
            case GOTO_BIOME -> "goto biome " + what;
            case GOTO_POSITION -> "goto " + (what.split(" ").length == 3 ? "pos " : "xz ") + what;
            case PUT_AWAY -> "putaway" + from;
            case SORT_CHESTS -> "sortchests" + from;
            case TRANSFER_STORAGE -> "transferstorage" + from + " " + storage;
            case FARM -> "farm" + from;
            case BUILD_STARTER_HOME -> "build starter_home" + from + stored;
            case BUILD_SCHEMATIC -> "build schematic " + BuildCommand.quoted(what) + from + stored;
            default -> null;
        };
    }

    /**
     * The work itself, for what takes no command, or null.
     *
     * @param last whether nothing comes after it, so that what was opened can stay open
     */
    Job job(Minecraft client, Walker walker, Config config, Waypoints waypoints, boolean last) {
        if (command(1) != null) {
            return null;
        }
        Item item = what.isEmpty() || action == Action.USE_ON_MOB ? null : item();
        Site site = new Site(block, at, at == null ? waypoint : "", at != null || waypoint.isEmpty() ? null : waypoints.here(client).get(waypoint));
        return switch (action) {
            case OPEN -> new ContainerJob(walker, site, ContainerJob.Act.OPEN, item, 0, "", null, last);
            case PUT_IN -> new ContainerJob(walker, site, ContainerJob.Act.PUT_IN, item, amount, slot, null, false);
            case TAKE_OUT -> new ContainerJob(walker, site, ContainerJob.Act.TAKE_OUT, item, amount, slot, null, false);
            case REPLACE -> new ContainerJob(walker, site, ContainerJob.Act.REPLACE, item, amount, slot, other, false);
            case PLACE -> new PlaceJob(walker, site, item, amount);
            case BREAK -> new BreakJob(walker, config, site, amount);
            case USE_BLOCK -> new UseJob(walker, site, other, amount, last);
            case USE_ON_MOB -> new MobJob(walker, BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse(what)), other, amount, last);
            case USE_ITEM -> new HandJob(walker, HandJob.Act.USE_ITEM, item, amount, null);
            case EQUIP -> new HandJob(walker, HandJob.Act.EQUIP, item, 1, WORN.get(slot));
            case TAKE_OFF -> new HandJob(walker, HandJob.Act.TAKE_OFF, item, 1, WORN.get(slot));
            case DROP -> new HandJob(walker, HandJob.Act.DROP, item, amount, null);
            case WAIT -> new HandJob(walker, HandJob.Act.WAIT, null, amount, null);
            default -> null;
        };
    }

    private String site() {
        return new Site(block, at, at == null ? waypoint : "", null).text();
    }

    private String slotText() {
        return slot.isEmpty() ? "" : slot.matches("\\d+") ? ", slot " + slot + "," : " (" + slot + ")";
    }

    private String held() {
        return (other == null ? "" : " with " + Recipes.name(other)) + (amount > 1 ? ", " + amount + " times" : "");
    }

    /** The item with its number. */
    private String some() {
        return (amount == 0 ? what.isEmpty() ? "everything" : "all " : amount + " ") + (what.isEmpty() ? "" : Recipes.name(item()));
    }

    /** What the player gets to read. */
    @Override
    public String toString() {
        String kind = what.replace("minecraft:", "").replace('_', ' ');
        String others = counting.isEmpty() ? "" : ", counting " + counting.stream().map(Recipes::name).collect(Collectors.joining(" and ")) + " too";
        String chests = "the chests around " + waypoint;
        String stored = storage.isEmpty() ? "" : " with materials from " + storage;
        return switch (action) {
            case CHECK_CHESTS -> "Look into " + chests;
            case TAKE -> "Take " + Recipes.name(item()) + " out of " + chests + " until you have " + amount + others;
            case MINE -> "Mine " + kind + " until you have " + amount + others;
            case CRAFT -> "Make " + Recipes.name(item()) + " until you have " + amount + others + (waypoint.isEmpty() ? "" : ", also with what is in " + chests);
            case HUNT -> "Hunt " + amount + " " + kind;
            case FISH -> "Fish until " + amount + " things are caught";
            case GOTO_WAYPOINT -> "Go to " + waypoint;
            case GOTO_BLOCK, GOTO_MOB, GOTO_STRUCTURE, GOTO_BIOME, GOTO_POSITION -> "Go to " + kind;
            case PUT_AWAY -> "Put everything but your hotbar into " + chests;
            case SORT_CHESTS -> "Sort " + chests;
            case TRANSFER_STORAGE -> "Move everything in " + chests + " to those around " + storage;
            case FARM -> "Harvest and replant the crops around " + waypoint;
            case BUILD_STARTER_HOME -> "Build a starter home at " + waypoint + stored;
            case BUILD_SCHEMATIC -> "Build " + what + " at " + waypoint + stored;
            case DECIDE_NEXT -> "Ask ChatGPT how to go on";
            case OPEN -> "Open the " + site() + (what.isEmpty() ? "" : " that has " + Recipes.name(item()) + " in it");
            case PUT_IN -> "Put " + some() + " into the " + site() + slotText();
            case TAKE_OUT -> "Take " + some() + " out of the " + site() + slotText();
            case REPLACE -> "Replace " + (other == null ? "what is" : Recipes.name(other)) + " in the " + site() + slotText() + " with " + some();
            case PLACE -> "Place " + some() + (at != null ? " at " + Site.place(at) : waypoint.isEmpty() ? " near you" : " around " + waypoint);
            case BREAK -> "Break " + (amount > 1 ? amount + " " : "the ") + site();
            case USE_BLOCK -> "Use the " + site() + held();
            case USE_ON_MOB -> "Use " + (other == null ? "an empty hand" : Recipes.name(other)) + " on " + amount + " " + kind;
            case USE_ITEM -> "Use " + Recipes.name(item()) + (amount > 1 ? " " + amount + " times" : "");
            case EQUIP -> (slot.contains("hand") ? "Hold " : "Put on or hold ") + Recipes.name(item()) + (slot.equals("offhand") ? " in the other hand" : "");
            case TAKE_OFF -> "Take off " + (what.isEmpty() ? slot.isEmpty() ? "everything you wear" : "what you wear there (" + slot + ")" : Recipes.name(item()));
            case DROP -> "Drop " + some();
            case WAIT -> "Wait for " + amount + (amount == 1 ? " second" : " seconds");
        };
    }
}
