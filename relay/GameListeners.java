package relay;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Les ports ouverts pour le jeu : un par serveur de jeu annoncé, car le client n'envoie rien qui dise lequel il veut.
 * Le premier serveur annoncé prend le port ouvert au départ ; les autres ont chacun un port libre, ouvert à l'annonce.
 */
final class GameListeners implements AutoCloseable {
    /** Relaie les connexions d'un port vers le chemin que le site donne à ce serveur. */
    @FunctionalInterface
    interface Listening {
        void listen(ServerSocket listener, Supplier<String> path);
    }

    private static final String PATH = "/ws/game";

    private final ServerSocket first;
    private final Listening listening;
    private final Map<Integer, ServerSocket> byGamePort = new HashMap<>();
    private volatile String firstPath = PATH;

    GameListeners(ServerSocket first, Listening listening) {
        this.first = first;
        this.listening = listening;
        listening.listen(first, () -> firstPath);
    }

    ServerSocket first() {
        return first;
    }

    /** Le port de cet ordinateur qui mène au serveur de jeu qui écoute, sur le site, sur ce port-là. */
    synchronized int localPort(int gamePort) throws IOException {
        ServerSocket known = byGamePort.get(gamePort);
        if (known != null) return known.getLocalPort();
        if (first.isClosed()) throw new IOException("relay stopped");
        String path = PATH + "/" + gamePort;
        ServerSocket opened = first;
        if (byGamePort.isEmpty()) {
            firstPath = path;
        } else {
            opened = new ServerSocket(0, 5, first.getInetAddress());
            listening.listen(opened, () -> path);
        }
        byGamePort.put(gamePort, opened);
        return opened.getLocalPort();
    }

    @Override
    public synchronized void close() throws IOException {
        first.close();
        for (ServerSocket listener : byGamePort.values()) listener.close();
    }
}
