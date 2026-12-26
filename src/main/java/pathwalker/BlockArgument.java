package pathwalker;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import net.minecraft.network.chat.Component;

/** A block name or #tag up to the next space, so that more arguments can follow it. Gives the full form. */
final class BlockArgument implements ArgumentType<String> {
    private static final DynamicCommandExceptionType UNKNOWN = new DynamicCommandExceptionType(
            name -> Component.literal("There is no block or tag called " + name + "." + GotoCommand.blocksLike(String.valueOf(name))));

    @Override
    public String parse(StringReader reader) throws CommandSyntaxException {
        int start = reader.getCursor();
        while (reader.canRead() && reader.peek() != ' ') {
            reader.skip();
        }
        String text = reader.getString().substring(start, reader.getCursor());
        return BlockMatcher.normalize(text).orElseThrow(() -> {
            reader.setCursor(start);
            return UNKNOWN.createWithContext(reader, text);
        });
    }
}
