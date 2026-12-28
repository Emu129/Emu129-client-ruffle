package relay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

/** Écrit dans la connexion du client ce que le serveur envoie. */
final class ClientWriter implements WebSocket.Listener {
    /** Java n'annonce pas toujours une connexion coupée sans message de fin : seul un envoi qui échoue la révèle. */
    private static final Duration PING_INTERVAL = Duration.ofSeconds(5);

    private final Socket client;
    /** Sur la connexion au port de connexion seulement ; null ailleurs, où rien n'est réécrit. */
    private final GameAddressRewriter gameAddress;
    private final RelayLog log;
    private final Duration pingInterval;
    /** Début d'un message de connexion dont la fin n'est pas encore arrivée. */
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

    ClientWriter(Socket client, GameAddressRewriter gameAddress, RelayLog log) {
        this(client, gameAddress, log, PING_INTERVAL);
    }

    ClientWriter(Socket client, GameAddressRewriter gameAddress, RelayLog log, Duration pingInterval) {
        this.client = client;
        this.gameAddress = gameAddress;
        this.log = log;
        this.pingInterval = pingInterval;
    }

    @Override
    public void onOpen(WebSocket remote) {
        remote.request(1);
        Thread.ofVirtual().start(() -> watch(remote));
    }

    /** Demande régulièrement au site s'il est encore là, et déconnecte le client dès que la connexion est perdue. */
    private void watch(WebSocket remote) {
        try {
            while (true) {
                Thread.sleep(pingInterval);
                if (client.isClosed()) return;
                remote.sendPing(ByteBuffer.allocate(0)).join();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (CompletionException e) {
            if (!client.isClosed()) onError(remote, e.getCause());
        }
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket remote, ByteBuffer data, boolean last) {
        byte[] d = new byte[data.remaining()];
        data.get(d);
        try {
            client.getOutputStream().write(gameAddress != null ? completeMessages(d) : d);
            remote.request(1);
        } catch (IOException e) {
            remote.abort();
        }
        return null;
    }

    /** Messages complets reçus jusqu'ici, terminés par un octet nul. */
    private byte[] completeMessages(byte[] received) throws IOException {
        ByteArrayOutputStream ready = new ByteArrayOutputStream();
        for (byte b : received) {
            if (b != 0) {
                pending.write(b);
            } else {
                ready.writeBytes(gameAddress.rewrite(pending.toString(StandardCharsets.UTF_8))
                        .getBytes(StandardCharsets.UTF_8));
                ready.write(0);
                pending.reset();
            }
        }
        return ready.toByteArray();
    }

    @Override
    public CompletionStage<?> onClose(WebSocket remote, int code, String reason) {
        close();
        return null;
    }

    @Override
    public void onError(WebSocket remote, Throwable error) {
        log.log("Connection to the server lost", error);
        close();
    }

    void close() {
        try {
            client.close();
        } catch (IOException e) {
            // déjà fermée
        }
    }
}
