package web;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

/** Relaie en TCP, vers le port de connexion ou un port de jeu d'Emu129, une connexion WebSocket du navigateur. */
final class WebSocketRelay {
    static final int MAX_FRAME = 1 << 20;
    static final int TIMEOUT_MS = 10_000;
    private static final String GAME_PATH = "/ws/game";

    private final Settings settings;

    WebSocketRelay(Settings settings) {
        this.settings = settings;
    }

    void relay(Socket s, InputStream rawIn, OutputStream out, Map<String, String> headers, String path)
            throws IOException {
        Optional<InetSocketAddress> destination = destination(path);
        if (destination.isEmpty()) {
            Http.text(out, 404, "not found");
            return;
        }
        InetSocketAddress server = destination.get();
        // Un autre site ouvert dans le même navigateur ne doit pas pouvoir utiliser ce relais.
        String origin = headers.get("origin");
        String key = headers.get("sec-websocket-key");
        if (key == null || origin == null || !origin.replaceFirst("^https?://", "").equalsIgnoreCase(headers.get("host"))) {
            Http.text(out, 403, "origin refused");
            return;
        }
        String response = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptKey(key) + "\r\n";
        String protocol = headers.get("sec-websocket-protocol");
        if (protocol != null) response += "Sec-WebSocket-Protocol: " + protocol.split(",")[0].trim() + "\r\n";
        out.write((response + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();

        try (Socket tcp = new Socket()) {
            try {
                tcp.connect(server, TIMEOUT_MS);
            } catch (IOException e) {
                Log.log("Emu129 server unreachable at " + server.getHostString() + ":" + server.getPort() + ": " + e.getMessage());
                writeFrame(out, 0x8, new byte[0]);
                return;
            }
            tcp.setTcpNoDelay(true);
            s.setTcpNoDelay(true);
            InputStream fromServer = tcp.getInputStream();
            OutputStream toServer = tcp.getOutputStream();
            toServer.write(announcement(settings.trustedProxies()
                    .playerAddress(s.getInetAddress(), headers.get("x-forwarded-for")), server.getPort()));
            Thread.ofVirtual().start(() -> toBrowser(s, fromServer, out));
            toServer(new DataInputStream(rawIn), toServer, out);
        }
    }

    /**
     * Première ligne envoyée au serveur : l'adresse du joueur, qu'il ne verrait pas derrière ce relais (protocole
     * PROXY v1). Notre adresse et le port du joueur n'y servent à rien : ils sont laissés à zéro.
     */
    static byte[] announcement(InetAddress player, int serverPort) {
        String families = player instanceof Inet6Address ? "TCP6 %s :: 0 %d" : "TCP4 %s 0.0.0.0 0 %d";
        return ("PROXY " + families.formatted(player.getHostAddress(), serverPort) + "\r\n")
                .getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Adresse du serveur pour ce chemin ; vide pour tout ce qui n'est pas dans les réglages. */
    private Optional<InetSocketAddress> destination(String path) {
        if (path.equals("/ws/login")) return Optional.of(new InetSocketAddress(settings.emuHost(), settings.loginPort()));
        // Sans port : une version de bureau d'avant les serveurs multiples.
        if (path.equals(GAME_PATH)) return Optional.of(address(settings.gameServers().getFirst()));
        return settings.gameServers().stream().filter(server -> path.equals(GAME_PATH + "/" + server.port()))
                .findFirst().map(WebSocketRelay::address);
    }

    private static InetSocketAddress address(GameServer server) {
        return new InetSocketAddress(server.host(), server.port());
    }

    static String acceptKey(String key) throws IOException {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)));
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    static void toBrowser(Socket s, InputStream fromServer, OutputStream out) {
        byte[] buffer = new byte[65_536];
        try (s) {
            int n;
            while ((n = fromServer.read(buffer)) > 0) writeFrame(out, 0x2, Arrays.copyOf(buffer, n));
            writeFrame(out, 0x8, new byte[0]);
        } catch (IOException e) {
            // une des deux connexions est fermée
        }
    }

    static void toServer(DataInputStream in, OutputStream toServer, OutputStream out) throws IOException {
        while (true) {
            int b0 = in.read();
            if (b0 < 0) return;
            int b1 = in.readUnsignedByte();
            int code = b0 & 0x0f;
            long length = b1 & 0x7f;
            if (length == 126) length = in.readUnsignedShort();
            else if (length == 127) length = in.readLong();
            if (length < 0 || length > MAX_FRAME || (b1 & 0x80) == 0) throw new IOException("frame refused");
            byte[] mask = new byte[4];
            in.readFully(mask);
            byte[] d = new byte[(int) length];
            in.readFully(d);
            for (int i = 0; i < d.length; i++) d[i] ^= mask[i % 4];
            if (code == 0x8) return;
            if (code == 0x9) writeFrame(out, 0xA, d);
            else if (code <= 0x2) {
                toServer.write(d);
                toServer.flush();
            }
        }
    }

    static void writeFrame(OutputStream out, int code, byte[] d) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(d.length + 10);
        b.write(0x80 | code);
        if (d.length < 126) b.write(d.length);
        else if (d.length < 65_536) {
            b.write(126);
            b.write(d.length >> 8);
            b.write(d.length);
        } else {
            b.write(127);
            for (int i = 7; i >= 0; i--) b.write((int) ((long) d.length >> (8 * i)));
        }
        b.write(d);
        synchronized (out) {
            out.write(b.toByteArray());
            out.flush();
        }
    }
}
