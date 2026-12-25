package pathwalker;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;

/**
 * One step of a procedure. It comes from ChatGPT, so nothing in it is taken on trust: there are only these actions, and
 * every name in them has to exist.
 *
 * @param what     a block, item, mob, place or file in its full form, or an empty text
 * @param amount   how many the player should have in the end, or how many to hunt or catch
 * @param counting other items that count towards the amount
 * @param waypoint where the chests or the site are, or an empty text
 * @param storage  a second waypoint, with materials to build with, or an empty text
 */
record Step(Action action, String what, int amount, List<Item> counting, String waypoint, String storage) {
    private static final int MAX_ITEMS = 36 * 64;
    private static final int MAX_CRAFTED = 999;
    private static final int MAX_CATCH = 500;
    private static final String PLACE = "-?\\d{1,8}( -?\\d{1,4})? -?\\d{1,8}";
    private static final String KIND = "#?[a-z0-9_.-]+(:[a-z0-9_./-]+)?";

    enum Action {
        CHECK_CHESTS, TAKE, MINE, CRAFT, HUNT, FISH, GOTO_WAYPOINT, GOTO_BLOCK, GOTO_MOB, GOTO_STRUCTURE, GOTO_BIOME, GOTO_POSITION,
        PUT_AWAY, SORT_CHESTS, BUILD_STARTER_HOME, BUILD_SCHEMATIC,
        /** Tells ChatGPT how things stand by then and asks how to go on. */
        DECIDE_NEXT;

        /** The way it is called in the answer. */
        String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Whether the step changes what is in chests, so that they have to be looked into again. */
        boolean changesChests() {
            return this == CRAFT || this == PUT_AWAY || this == SORT_CHESTS || this == BUILD_STARTER_HOME || this == BUILD_SCHEMATIC;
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
        return new Step(action, switch (action) {
            case MINE, GOTO_BLOCK -> BlockMatcher.normalize(what).orElseThrow(() -> new Invalid("There is no block called " + shown(what) + "."));
            case TAKE, CRAFT -> BuiltInRegistries.ITEM.getKey(item(what)).toString();
            case HUNT, GOTO_MOB -> mob(what);
            case GOTO_STRUCTURE, GOTO_BIOME -> matching(what, KIND, "no structure or biome");
            case GOTO_POSITION -> matching(what, PLACE, "not a position such as 100 64 -20");
            case BUILD_SCHEMATIC -> schematic(what);
            default -> "";
        }, switch (action) {
            case TAKE, MINE -> amount(object, action, MAX_ITEMS);
            case CRAFT -> amount(object, action, MAX_CRAFTED);
            case HUNT, FISH -> amount(object, action, MAX_CATCH);
            default -> 0;
        }, action == Action.TAKE || action == Action.MINE || action == Action.CRAFT ? counting(object) : List.of(), switch (action) {
            case CHECK_CHESTS, TAKE, PUT_AWAY, SORT_CHESTS -> waypoint(text(object, "waypoint"), client, waypoints, true);
            case CRAFT -> text(object, "waypoint").isEmpty() ? "" : waypoint(text(object, "waypoint"), client, waypoints, true);
            case GOTO_WAYPOINT, BUILD_STARTER_HOME, BUILD_SCHEMATIC -> waypoint(text(object, "waypoint"), client, waypoints, false);
            default -> "";
        }, (action == Action.BUILD_STARTER_HOME || action == Action.BUILD_SCHEMATIC) && !text(object, "storage").isEmpty()
                ? waypoint(text(object, "storage"), client, waypoints, true) : "");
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
            case BUILD_STARTER_HOME -> "build starter_home" + from + stored;
            case BUILD_SCHEMATIC -> "build schematic " + BuildCommand.quoted(what) + from + stored;
            case CHECK_CHESTS, TAKE, DECIDE_NEXT -> null;
        };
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
            case BUILD_STARTER_HOME -> "Build a starter home at " + waypoint + stored;
            case BUILD_SCHEMATIC -> "Build " + what + " at " + waypoint + stored;
            case DECIDE_NEXT -> "Ask ChatGPT how to go on";
        };
    }
}
