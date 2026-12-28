package web;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Réglages lus dans les variables d'environnement, décrites dans le README.
 *
 * @param gamePorts un port par serveur de jeu : le relais n'en joint aucun autre
 */
record Settings(String emuHost, int loginPort, List<Integer> gamePorts, int httpPort, String gameAddress, String bindAddress,
        int port) {
    static Settings from(UnaryOperator<String> environment) {
        return new Settings(host(environment, "EMU_HOST", "127.0.0.1"), number(environment, "EMU_LOGIN_PORT", 450),
                gamePorts(environment), number(environment, "EMU_HTTP_PORT", 8080),
                host(environment, "EMU_PUBLIC_ADDRESS", "127.0.0.1"), host(environment, "BIND_ADDRESS", "127.0.0.1"),
                number(environment, "PORT", 8000));
    }

    /** « 5555 » pour un seul serveur de jeu, « 5555,5556 » pour deux. */
    private static List<Integer> gamePorts(UnaryOperator<String> environment) {
        String name = "EMU_GAME_PORT";
        String v = value(environment, name, "5555");
        return Stream.of(v.split(",", -1)).map(port -> port(name, port.trim(), v)).distinct().toList();
    }

    private static String value(UnaryOperator<String> environment, String name, String defaultValue) {
        String v = environment.apply(name);
        return v == null || v.isBlank() ? defaultValue : v.trim();
    }

    private static String host(UnaryOperator<String> environment, String name, String defaultValue) {
        String v = value(environment, name, defaultValue);
        if (!v.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException(name + " is invalid: " + v);
        }
        return v;
    }

    private static int number(UnaryOperator<String> environment, String name, int defaultValue) {
        String v = value(environment, name, String.valueOf(defaultValue));
        return port(name, v, v);
    }

    private static int port(String name, String v, String setting) {
        if (!v.matches("[0-9]{1,5}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 65_535) {
            throw new IllegalArgumentException(name + " is invalid: " + setting);
        }
        return Integer.parseInt(v);
    }
}
