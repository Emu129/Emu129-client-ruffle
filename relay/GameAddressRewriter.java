package relay;

/**
 * Met l'adresse du relais dans l'annonce du serveur de jeu : le client doit passer par le relais, et non joindre
 * lui-même le serveur.
 */
final class GameAddressRewriter {
    private final int relayPort;

    GameAddressRewriter(int relayPort) {
        this.relayPort = relayPort;
    }

    /**
     * Remplace l'adresse du serveur de jeu par celle du relais. AXK : IP sur 8 caractères, port sur 3, puis ticket.
     * AYK : ip:port;ticket, en clair.
     */
    String rewrite(String message) {
        String ticket;
        if (message.startsWith("AXK") && message.length() > 14) ticket = message.substring(14);
        else if (message.startsWith("AYK")) ticket = message.substring(message.indexOf(';') + 1);
        else return message;
        return "AYK127.0.0.1:" + relayPort + ";" + ticket;
    }
}
