package web;

import java.util.function.UnaryOperator;

/** Réglages lus dans les variables d'environnement, décrites dans le README. */
record Settings(String emuHost, int loginPort, int gamePort, int httpPort, String gameAddress, String bindAddress,
        int port) {
    static Settings from(UnaryOperator<String> environment) {
        return new Settings(host(environment, "EMU_HOST", "127.0.0.1"), number(environment, "EMU_LOGIN_PORT", 450),
                number(environment, "EMU_GAME_PORT", 5555), number(environment, "EMU_HTTP_PORT", 8080),
                host(environment, "EMU_PUBLIC_ADDRESS", "127.0.0.1"), host(environment, "BIND_ADDRESS", "127.0.0.1"),
                number(environment, "PORT", 8000));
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
        if (!v.matches("[0-9]{1,5}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 65_535) {
            throw new IllegalArgumentException(name + " is invalid: " + v);
        }
        return Integer.parseInt(v);
    }
}
