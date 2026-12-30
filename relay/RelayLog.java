package relay;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Journal du relais, dans un fichier que le joueur peut envoyer. */
final class RelayLog {
    static final int MAX_SIZE = 1_000_000;

    private final Path file;

    RelayLog(Path file) {
        this.file = file;
    }

    /** Fichier donné par -Demu129.log, sinon emu129-relay.log dans le dossier temporaire. */
    static Path defaultFile() {
        return Path.of(System.getProperty("emu129.log",
                Path.of(System.getProperty("java.io.tmpdir"), "emu129-relay.log").toString()));
    }

    /**
     * Garde les lancements précédents : un joueur déconnecté relance le jeu avant d'envoyer son journal. Un journal devenu
     * trop gros est mis de côté, à la place de celui qui l'était déjà.
     */
    void startRun() throws IOException {
        if (Files.exists(file) && Files.size(file) > MAX_SIZE) {
            Files.move(file, file.resolveSibling(file.getFileName() + ".old"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    void log(String message, Throwable error) {
        StringWriter detail = new StringWriter();
        error.printStackTrace(new PrintWriter(detail));
        log(message + System.lineSeparator() + detail);
    }

    synchronized void log(String message) {
        try {
            Files.write(file, List.of(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + message),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println(message);
        }
    }
}
