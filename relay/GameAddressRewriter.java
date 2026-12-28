package relay;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Met l'adresse du relais dans l'annonce du serveur de jeu : le client doit passer par le relais, et non joindre
 * lui-même le serveur.
 */
final class GameAddressRewriter {
    /** Le port du relais qui mène à un serveur de jeu, d'après le port que celui-ci annonce. */
    @FunctionalInterface
    interface LocalPorts {
        int localPort(int gamePort) throws IOException;
    }

    /** IP sur 8 caractères, port sur 3, puis ticket. */
    private static final Pattern ENCRYPTED = Pattern.compile("AXK.{8}([\\w-]{3})(.+)", Pattern.DOTALL);
    /** ip:port;ticket, en clair. */
    private static final Pattern PLAIN = Pattern.compile("AYK[^:;]*:([0-9]{1,5});(.*)", Pattern.DOTALL);
    /** Les 64 « chiffres » du client, dans l'ordre. */
    private static final String DIGITS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_";

    private final LocalPorts localPorts;

    GameAddressRewriter(LocalPorts localPorts) {
        this.localPorts = localPorts;
    }

    /** Remplace l'adresse du serveur de jeu par celle du relais ; les autres messages restent tels quels. */
    String rewrite(String message) throws IOException {
        Matcher encrypted = ENCRYPTED.matcher(message);
        if (encrypted.matches()) return announce(decodePort(encrypted.group(1)), encrypted.group(2));
        Matcher plain = PLAIN.matcher(message);
        if (plain.matches()) return announce(Integer.parseInt(plain.group(1)), plain.group(2));
        return message;
    }

    private String announce(int gamePort, String ticket) throws IOException {
        return "AYK127.0.0.1:" + localPorts.localPort(gamePort) + ";" + ticket;
    }

    private static int decodePort(String encoded) {
        int port = 0;
        for (char digit : encoded.toCharArray()) port = port * DIGITS.length() + DIGITS.indexOf(digit);
        return port;
    }
}
