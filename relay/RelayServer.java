package relay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Les ports ouverts pour le client, et leur relais vers un site : voir Relay pour leur liste. */
final class RelayServer {
    static final int LOGIN_PORT = 14500;
    static final int GAME_PORT = 15555;
    static final int HTTP_PORT = 18080;
    private static final String LOGIN_PATH = "/ws/login";
    /** Premier message d'un serveur de jeu : le client y répond par son ticket. */
    private static final byte[] GAME_GREETING = {'H', 'G', 0};
    private static final int MAX_FIRST_MESSAGE = 1024;

    private final String site;
    private final HttpClient http;
    private final RelayLog log;

    RelayServer(String site, HttpClient http, RelayLog log) {
        this.site = site;
        this.http = http;
        this.log = log;
    }

    /** Les ports ouverts du relais. */
    record Listeners(ServerSocket login, ServerSocket game, HttpServer http) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            http.stop(0);
            login.close();
            game.close();
        }
    }

    Listeners start() throws IOException {
        return start(LOGIN_PORT, GAME_PORT, HTTP_PORT);
    }

    /** Ouvre les trois ports, ou aucun : le client ne doit pas parler à deux serveurs différents. */
    Listeners start(int loginPort, int gamePort, int httpPort) throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ServerSocket login = new ServerSocket(loginPort, 5, loopback);
        ServerSocket game = null;
        HttpServer files;
        try {
            game = new ServerSocket(gamePort, 5, loopback);
            files = HttpServer.create(new InetSocketAddress(loopback, httpPort), 0);
        } catch (IOException e) {
            login.close();
            if (game != null) game.close();
            throw e;
        }
        files.createContext("/dofus/", this::serveFile);
        files.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        files.start();
        // Le serveur de connexion annonce celui de jeu : ses messages sont relus, ceux du jeu passent tels quels.
        GameRoutes routes = new GameRoutes();
        int localGamePort = game.getLocalPort();
        GameAddressRewriter gameAddress = new GameAddressRewriter((port, ticket) -> {
            routes.announce(port, ticket);
            return localGamePort;
        });
        listen(login, client -> relayLogin(client, gameAddress));
        listen(game, client -> relayGame(client, routes));
        return new Listeners(login, game, files);
    }

    private void listen(ServerSocket listener, Consumer<Socket> relay) {
        Thread.ofPlatform().daemon().start(() -> {
            while (true) {
                try {
                    Socket client = listener.accept();
                    Thread.ofVirtual().start(() -> relay.accept(client));
                } catch (IOException e) {
                    // fermé par le relais lui-même quand il s'arrête : rien à signaler
                    if (!listener.isClosed()) log.log("Port closed", e);
                    return;
                }
            }
        });
    }

    private void relayLogin(Socket client, GameAddressRewriter gameAddress) {
        relay(client, LOGIN_PATH, new ClientWriter(client, gameAddress, log), new byte[0]);
    }

    /**
     * Le serveur de jeu parle le premier, mais seul le ticket du client dit quel serveur joindre : le relais salue donc
     * à sa place, lit le ticket, puis rejoint le bon serveur, dont le salut n'est plus transmis.
     */
    private void relayGame(Socket client, GameRoutes routes) {
        byte[] ticket;
        try {
            client.getOutputStream().write(GAME_GREETING);
            ticket = readMessage(client.getInputStream());
        } catch (IOException e) {
            ticket = new byte[0];
        }
        if (ticket.length == 0) {
            // le client est reparti sans rien demander
            close(client);
            return;
        }
        String path = routes.pathFor(new String(ticket, StandardCharsets.UTF_8).trim());
        relay(client, path, ClientWriter.afterGreeting(client, log), ticket);
    }

    /** Le premier message du client, avec sa fin de ligne ; vide s'il ferme avant de l'avoir terminé. */
    private static byte[] readMessage(InputStream in) throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (message.size() < MAX_FIRST_MESSAGE) {
            int b = in.read();
            if (b < 0) return new byte[0];
            message.write(b);
            if (b == '\n' || b == 0) break;
        }
        return message.toByteArray();
    }

    private static void close(Socket client) {
        try {
            client.close();
        } catch (IOException e) {
            // déjà fermée
        }
    }

    /** @param firstMessage déjà lu du client, à transmettre dès que le serveur a parlé */
    private void relay(Socket client, String path, ClientWriter toClient, byte[] firstMessage) {
        try (client) {
            client.setTcpNoDelay(true);
            WebSocket remote;
            try {
                remote = connect(path, toClient);
            } catch (CompletionException e) {
                log.log("Cannot connect to " + site + path, e);
                return;
            }
            log.log("Connected to " + path);
            long connectedAt = System.nanoTime();
            try {
                if (firstMessage.length > 0) {
                    toClient.awaitGreeting();
                    remote.sendBinary(ByteBuffer.wrap(firstMessage), true).join();
                }
                byte[] buffer = new byte[65_536];
                int n;
                while ((n = client.getInputStream().read(buffer)) > 0) {
                    remote.sendBinary(ByteBuffer.wrap(buffer, 0, n), true).join();
                }
                // une connexion fermée d'ici l'a été par ClientWriter, qui a déjà noté pourquoi
                if (!client.isClosed()) log.log("The game closed its connection to " + path);
            } catch (IOException e) {
                if (!client.isClosed()) log.log("Connection with the game lost", e);
            } catch (CompletionException e) {
                if (!client.isClosed()) log.log("Cannot send to " + site + path, e);
            } finally {
                remote.abort();
                log.log("End of " + path + " after " + Duration.ofNanos(System.nanoTime() - connectedAt).toSeconds() + " s");
            }
        } catch (IOException e) {
            log.log("Connection with the game lost", e);
        }
    }

    private WebSocket connect(String path, ClientWriter toClient) {
        return http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .header("Origin", site)
                .buildAsync(URI.create(site.replaceFirst("^http", "ws") + path), toClient)
                .join();
    }

    private void serveFile(HttpExchange exchange) throws IOException {
        try (exchange) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(site + exchange.getRequestURI().getRawPath()))
                    .timeout(Duration.ofSeconds(30)).build();
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) log.log(response.statusCode() + " for " + request.uri());
            response.headers().firstValue("Content-Type")
                    .ifPresent(type -> exchange.getResponseHeaders().set("Content-Type", type));
            byte[] body = response.body();
            exchange.sendResponseHeaders(response.statusCode(), body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            log.log("Cannot fetch file from " + site, e);
            throw e;
        }
    }
}
