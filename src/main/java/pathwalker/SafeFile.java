package pathwalker;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes the mod's files so that a crash or a full disk halfway never leaves one cut off. */
final class SafeFile {
    private SafeFile() { }

    /** Writes next to the file first and swaps the two only once all of it is there. */
    static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path fresh = file.resolveSibling(file.getFileName() + ".new");
        Files.writeString(fresh, text);
        try {
            Files.move(fresh, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Keeps a file that could not be read under another name, so that the next save doesn't wipe out what the player had. */
    static Path setAside(Path file) {
        Path backup = file.resolveSibling(file.getFileName() + ".broken");
        try {
            Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            PathwalkerClient.LOGGER.error("Could not keep a copy of {}", file, e);
        }
        return backup;
    }
}
