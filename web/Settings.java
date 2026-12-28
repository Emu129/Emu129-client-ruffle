package web;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Réglages lus dans les variables d'environnement, décrites dans le README.
 *
 * @param gameServers le relais n'en joint aucun autre
 * @param trustedProxies crus quand ils disent pour quel joueur ils se connectent
 */
record Settings(String emuHost, int loginPort, List<GameServer> gameServers, int httpPort, String gameAddress,
        String bindAddress, int port, TrustedProxies trustedProxies) {
    private static final String GAME_PORT = "EMU_GAME_PORT";
    private static final String TRUSTED_PROXIES = "TRUSTED_PROXIES";

    static Settings from(UnaryOperator<String> environment) {
        return new Settings(host(environment, "EMU_HOST", "127.0.0.1"), number(environment, "EMU_LOGIN_PORT", 450),
                gameServers(environment), number(environment, "EMU_HTTP_PORT", 8080),
                host(environment, "EMU_PUBLIC_ADDRESS", "127.0.0.1"), host(environment, "BIND_ADDRESS", "127.0.0.1"),
                number(environment, "PORT", 8000), trustedProxies(environment));
    }

    private static TrustedProxies trustedProxies(UnaryOperator<String> environment) {
        String v = value(environment, TRUSTED_PROXIES, "");
        try {
            return TrustedProxies.parse(v);
        } catch (IllegalArgumentException e) {
            throw invalid(TRUSTED_PROXIES, v);
        }
    }

    List<Integer> gamePorts() {
        return gameServers.stream().map(GameServer::port).toList();
    }

    /** « 5555 » pour un seul serveur de jeu, « 5555,5556 » pour deux ; « jeu:5555 » s'il est ailleurs que la connexion. */
    private static List<GameServer> gameServers(UnaryOperator<String> environment) {
        String v = value(environment, GAME_PORT, "5555");
        String defaultHost = host(environment, "EMU_HOST", "127.0.0.1");
        List<GameServer> servers = Stream.of(v.split(",", -1)).map(server -> gameServer(server.trim(), defaultHost, v))
                .toList();
        // Le client ne connaît que le port : deux serveurs ne peuvent pas avoir le même.
        if (servers.stream().map(GameServer::port).distinct().count() < servers.size()) throw invalid(GAME_PORT, v);
        return servers;
    }

    private static GameServer gameServer(String v, String defaultHost, String setting) {
        int colon = v.lastIndexOf(':');
        String host = colon < 0 ? defaultHost : v.substring(0, colon);
        if (!isHost(host)) throw invalid(GAME_PORT, setting);
        return new GameServer(host, port(GAME_PORT, v.substring(colon + 1), setting));
    }

    private static String value(UnaryOperator<String> environment, String name, String defaultValue) {
        String v = environment.apply(name);
        return v == null || v.isBlank() ? defaultValue : v.trim();
    }

    private static String host(UnaryOperator<String> environment, String name, String defaultValue) {
        String v = value(environment, name, defaultValue);
        if (!isHost(v)) throw invalid(name, v);
        return v;
    }

    private static boolean isHost(String v) {
        return v.matches("[A-Za-z0-9._-]+");
    }

    private static IllegalArgumentException invalid(String name, String v) {
        return new IllegalArgumentException(name + " is invalid: " + v);
    }

    private static int number(UnaryOperator<String> environment, String name, int defaultValue) {
        String v = value(environment, name, String.valueOf(defaultValue));
        return port(name, v, v);
    }

    private static int port(String name, String v, String setting) {
        if (!v.matches("[0-9]{1,5}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 65_535) {
            throw invalid(name, setting);
        }
        return Integer.parseInt(v);
    }
}
