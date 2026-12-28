package relay;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Journal du relais, dans un fichier que le joueur peut envoyer. */
final class RelayLog {
    private final Path file;

    RelayLog(Path file) {
        this.file = file;
    }

    /** Fichier donné par -Demu129.log, sinon emu129-relay.log dans le dossier temporaire. */
    static Path defaultFile() {
        return Path.of(System.getProperty("emu129.log",
                Path.of(System.getProperty("java.io.tmpdir"), "emu129-relay.log").toString()));
    }

    /** Efface le journal du lancement précédent. */
    void clear() throws IOException {
        Files.deleteIfExists(file);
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
