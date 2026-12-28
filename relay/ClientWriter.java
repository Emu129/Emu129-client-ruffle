package relay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletionStage;

/** Écrit dans la connexion du client ce que le serveur envoie. */
final class ClientWriter implements WebSocket.Listener {
    private final Socket client;
    /** Sur la connexion au port de connexion seulement ; null ailleurs, où rien n'est réécrit. */
    private final GameAddressRewriter gameAddress;
    private final RelayLog log;
    /** Début d'un message de connexion dont la fin n'est pas encore arrivée. */
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

    ClientWriter(Socket client, GameAddressRewriter gameAddress, RelayLog log) {
        this.client = client;
        this.gameAddress = gameAddress;
        this.log = log;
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
