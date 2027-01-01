package relay;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Faux site Emu129 pour les tests du relais : il accepte les WebSocket comme le fait le serveur de la page, et laisse
 * le test jouer le serveur de jeu. Écrit sans rien reprendre de web/WebSocketRelay.java, pour que les deux se vérifient.
 */
final class FakeSite implements AutoCloseable {
    /** Une connexion WebSocket ouverte par le relais. */
    static final class Connection {
        final String path;
        final Map<String, String> headers;
        private final Socket socket;
        private final DataInputStream in;

        Connection(String path, Map<String, String> headers, Socket socket, DataInputStream in) {
            this.path = path;
            this.headers = headers;
            this.socket = socket;
            this.in = in;
        }

        /** Envoie une trame binaire, non masquée comme celles d'un serveur. */
        void send(byte[] data) throws IOException {
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x82);
            if (data.length < 126) frame.write(data.length);
            else {
                frame.write(126);
                frame.write(data.length >> 8);
                frame.write(data.length);
            }
            frame.writeBytes(data);
            socket.getOutputStream().write(frame.toByteArray());
            socket.getOutputStream().flush();
        }

        void send(String text) throws IOException {
            send(text.getBytes(StandardCharsets.UTF_8));
        }

        /** Contenu de la prochaine trame de données, ou null si le relais a fermé la connexion. */
        byte[] receive() throws IOException {
            return receive(0x2);
        }

        /** Comme receive(), pour les trames d'un seul type : 0x2 pour les données, 0x9 pour un ping. */
        byte[] receive(int expected) throws IOException {
            while (true) {
                int first = in.read();
                if (first < 0) return null;
                int second = in.readUnsignedByte();
                long length = second & 0x7f;
                if (length == 126) length = in.readUnsignedShort();
                else if (length == 127) length = in.readLong();
                if ((second & 0x80) == 0) throw new IOException("a client must mask its frames");
                byte[] mask = in.readNBytes(4);
                byte[] data = in.readNBytes((int) length);
                for (int i = 0; i < data.length; i++) data[i] ^= mask[i % 4];
                int code = first & 0x0f;
                if (code == 0x8) return null;
                if (code == expected) return data;
            }
        }

        /** Ferme comme le vrai serveur : une trame de fin, puis la connexion. */
        void close() throws IOException {
            socket.getOutputStream().write(new byte[] {(byte) 0x88, 0});
            socket.close();
        }
    }

    private final ServerSocket listener = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    private final BlockingQueue<Connection> connections = new LinkedBlockingQueue<>();
    /** Garde les connexions : Java ferme une Socket que plus rien ne référence, et le relais y verrait une coupure. */
    private final Queue<Socket> sockets = new ConcurrentLinkedQueue<>();
    /** Quand il est faux, le site ferme toute connexion sans répondre. */
    volatile boolean answering = true;

    FakeSite() throws IOException {
        Thread.ofVirtual().start(() -> {
            while (true) {
                try {
                    Socket socket = listener.accept();
                    sockets.add(socket);
                    Thread.ofVirtual().start(() -> accept(socket));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    String address() {
        return "http://127.0.0.1:" + listener.getLocalPort();
    }

    Connection nextConnection() throws InterruptedException {
        Connection connection = connections.poll(10, TimeUnit.SECONDS);
        if (connection == null) throw new IllegalStateException("the relay did not connect");
        return connection;
    }

    boolean hasNoConnection() {
        return connections.isEmpty();
    }

    private void accept(Socket socket) {
        try {
            if (!answering) {
                socket.close();
                return;
            }
            socket.setSoTimeout(10_000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            String path = readLine(in).split(" ")[1];
            Map<String, String> headers = new HashMap<>();
            String line;
            while (!(line = readLine(in)).isEmpty()) {
                int colon = line.indexOf(':');
                headers.put(line.substring(0, colon).toLowerCase(), line.substring(colon + 1).trim());
            }
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(
                    (headers.get("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                            .getBytes(StandardCharsets.ISO_8859_1)));
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            connections.add(new Connection(path, headers, socket, in));
        } catch (Exception e) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // déjà fermée
            }
        }
    }

    private static String readLine(DataInputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') line.write(c);
        }
        return line.toString(StandardCharsets.ISO_8859_1);
    }

    @Override
    public void close() throws IOException {
        listener.close();
    }
}
