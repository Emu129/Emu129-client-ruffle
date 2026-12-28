package relay;

import java.io.IOException;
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
import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Les ports ouverts pour le client, et leur relais vers un site : voir Relay pour leur liste. */
final class RelayServer {
    static final int LOGIN_PORT = 14500;
    static final int GAME_PORT = 15555;
    static final int HTTP_PORT = 18080;

    private final String site;
    private final HttpClient http;
    private final RelayLog log;

    RelayServer(String site, HttpClient http, RelayLog log) {
        this.site = site;
        this.http = http;
        this.log = log;
    }

    /** Les ports ouverts du relais. */
    record Listeners(ServerSocket login, GameListeners games, HttpServer http) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            http.stop(0);
            login.close();
            games.close();
        }

        /** Le port de jeu ouvert dès le départ. */
        ServerSocket game() {
            return games.first();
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
        GameListeners games = new GameListeners(game, (listener, path) -> listen(listener, path, null));
        listen(login, () -> "/ws/login", new GameAddressRewriter(games::localPort));
        return new Listeners(login, games, files);
    }

    private void listen(ServerSocket listener, Supplier<String> path, GameAddressRewriter gameAddress) {
        Thread.ofPlatform().daemon().start(() -> {
            while (true) {
                try {
                    Socket client = listener.accept();
                    Thread.ofVirtual().start(() -> relay(client, path.get(), gameAddress));
                } catch (IOException e) {
                    // fermé par le relais lui-même quand il s'arrête : rien à signaler
                    if (!listener.isClosed()) log.log("Port closed", e);
                    return;
                }
            }
        });
    }

    private void relay(Socket client, String path, GameAddressRewriter gameAddress) {
        try (client) {
            client.setTcpNoDelay(true);
            WebSocket remote = connect(client, path, gameAddress);
            try {
                byte[] buffer = new byte[65_536];
                int n;
                while ((n = client.getInputStream().read(buffer)) > 0) {
                    remote.sendBinary(ByteBuffer.wrap(buffer, 0, n), true).join();
                }
            } catch (IOException e) {
                // le client a fermé sa connexion, ou le serveur la sienne
            } finally {
                remote.abort();
            }
        } catch (IOException | CompletionException e) {
            log.log("Cannot connect to " + site + path, e);
        }
    }

    private WebSocket connect(Socket client, String path, GameAddressRewriter gameAddress) {
        ClientWriter toClient = new ClientWriter(client, gameAddress, log);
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
