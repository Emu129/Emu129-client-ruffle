package relay;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Le serveur de jeu où mène chaque ticket. Tous les serveurs passent par le même port de cet ordinateur : l'Uplauncher
 * n'autorise que lui, et refuse au jeu tout port ouvert au hasard (EMU129-419). C'est donc le ticket présenté par le
 * client, propre à chaque entrée en jeu, qui dit lequel il veut, même avec plusieurs fenêtres ouvertes.
 */
final class GameRoutes {
    /** Sans port : le site mène alors à son premier serveur de jeu. */
    private static final String DEFAULT_PATH = "/ws/game";
    private static final String TICKET_MESSAGE = "AT";

    private final Map<String, String> pathsByTicket = new ConcurrentHashMap<>();

    /** Le site vient de donner ce ticket pour le serveur de jeu qui écoute, chez lui, sur ce port. */
    void announce(int gamePort, String ticket) {
        pathsByTicket.put(ticket, DEFAULT_PATH + "/" + gamePort);
    }

    /** Le chemin du serveur que demande le premier message du client. Un ticket ne sert qu'une fois. */
    String pathFor(String firstMessage) {
        if (!firstMessage.startsWith(TICKET_MESSAGE)) return DEFAULT_PATH;
        String path = pathsByTicket.remove(firstMessage.substring(TICKET_MESSAGE.length()));
        return path == null ? DEFAULT_PATH : path;
    }
}
