package web;

import java.time.LocalTime;
import java.time.temporal.ChronoUnit;

/** Journal du serveur de la page : la sortie standard du conteneur. */
final class Log {
    private Log() {
    }

    static synchronized void log(String message) {
        System.out.println(LocalTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + message);
    }
}
