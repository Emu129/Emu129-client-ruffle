package relay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Relie un client de bureau à un serveur Emu129 hébergé derrière HTTPS, par le même chemin que la version navigateur.
 *
 *  - 127.0.0.1:14500  connexion, vers wss://serveur/ws/login
 *  - 127.0.0.1:15555  jeu, vers wss://serveur/ws/game
 *  - 127.0.0.1:18080  fichiers lang, vers https://serveur/dofus/
 *
 * Le serveur annonce au client l'adresse de son port de jeu : le relais y met la sienne à la place.
 *
 * Lancement : java -m relay/relay.Relay <https://serveur> [--update-client] <commande du client...>
 * Avec --update-client, le dossier courant (le client) est d'abord mis à jour depuis le site : voir ClientUpdater.
 * Le relais s'arrête avec le client. Journal : emu129-relay.log, dans le dossier temporaire, ou le fichier donné par
 * -Demu129.log=<fichier>.
 *
 * Pour l'Uplauncher, qui lance lui-même les fenêtres du jeu et s'occupe des mises à jour et de la connexion :
 * java -m relay/relay.Relay <https://serveur> --serve
 * Le relais écrit READY quand ses ports sont ouverts, ou PORT_IN_USE et s'arrête (code 3). Il s'arrête quand son entrée
 * standard se ferme : même si l'Uplauncher plante, il ne reste jamais seul.
 */
public class Relay {
    static final int LOGIN_PORT = 14500;
    static final int GAME_PORT = 15555;
    static final int HTTP_PORT = 18080;

    static final Path LOG_FILE = Path.of(System.getProperty("emu129.log",
            Path.of(System.getProperty("java.io.tmpdir"), "emu129-relay.log").toString()));
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    static String server;

    static final String USAGE = "usage: Relay <https://server> [--update-client] <client command...>";

    public static void main(String[] args) throws Exception {
        System.exit(run(args));
    }

    /** Fait tout le travail du relais et rend le code de sortie du programme. */
    static int run(String[] args) throws IOException, InterruptedException {
        if (args.length < 2 || !args[0].matches("https?://[A-Za-z0-9.-]+(:[0-9]+)?/?")) {
            System.err.println(USAGE);
            return 2;
        }
        server = args[0].replaceFirst("/$", "");
        if (args[1].equals("--serve")) return serve(System.in, System.out);
        boolean updateClient = args[1].equals("--update-client");
        List<String> command = List.copyOf(Arrays.asList(args).subList(updateClient ? 2 : 1, args.length));
        if (command.isEmpty()) {
            System.err.println(USAGE);
            return 2;
        }
        Files.deleteIfExists(LOG_FILE);
        Listeners listeners = null;
        try {
            listeners = start();
            log("Relay ready for " + server);
            // Seulement ici : si un port est déjà pris, un client tourne peut-être déjà dans ce dossier.
            if (updateClient) new ClientUpdater(server, Path.of(""), HTTP).update();
        } catch (IOException e) {
            // Le client s'ouvre quand même : le serveur « Local » n'a pas besoin du relais, et « En ligne » passe par
            // le relais du client déjà ouvert.
            log("Relay not started, a port is already in use (client already open?)", e);
        }
        try {
            // Connexion par Authelia si le serveur la propose et que le joueur la choisit (EMU129-90). Elle ne dépend
            // pas des ports du relais : elle marche aussi quand un autre client tient déjà le relais.
            command = DesktopLogin.withParameters(command, DesktopLogin.parameters(server));
            Process client = new ProcessBuilder(withFrameRate(command)).inheritIO().start();
            return client.waitFor();
        } finally {
            if (listeners != null) listeners.close();
        }
    }

    /** Relais seul, sans client : voir la documentation de la classe. S'arrête quand l'entrée se ferme. */
    static int serve(InputStream input, PrintStream output) throws IOException {
        Files.deleteIfExists(LOG_FILE);
        Listeners listeners;
        try {
            listeners = start();
        } catch (IOException e) {
            log("Relay not started, a port is already in use (another client open?)", e);
            output.println("PORT_IN_USE");
            return 3;
        }
        try (listeners) {
            log("Relay ready for " + server);
            output.println("READY");
            input.transferTo(OutputStream.nullOutputStream());
            log("Relay stopped");
            return 0;
        }
    }

    /**
     * Pack Remastered (EMU129-86) : ses animations sont faites pour 60 images/s. La cadence d'un film Flash est fixée
     * au démarrage, donc Ruffle est lancé à 60 images/s, sauf si le joueur a choisi le pack « Classique » dans les
     * options du jeu (réglage enregistré, lu dans le dossier de sauvegarde de Ruffle). framerate60 prévient le loader.
     */
    static List<String> withFrameRate(List<String> command) {
        int directory = command.indexOf("--save-directory");
        if (directory < 0 || directory + 1 >= command.size() - 1) return command;
        Path options = Path.of(command.get(directory + 1), "127.0.0.1", "client", "loader.swf", "ANKOPTIONSSO.sol");
        if (isClassicPack(options)) return command;
        List<String> result = new ArrayList<>(command);
        result.addAll(result.size() - 1, List.of("--frame-rate", "60", "-Pframerate60=true"));
        return result;
    }

    /** Cherche la valeur « classic » juste après la clé AssetsPack (format AMF du fichier .sol). */
    static boolean isClassicPack(Path options) {
        try {
            String data = new String(Files.readAllBytes(options), StandardCharsets.ISO_8859_1);
            int key = data.indexOf("AssetsPack");
            return key >= 0 && data.substring(key, Math.min(data.length(), key + 24)).contains("classic");
        } catch (IOException e) {
            return false; // pas encore de réglages : pack Remastered par défaut
        }
    }

    /** Les trois ports ouverts du relais. */
    record Listeners(ServerSocket login, ServerSocket game, HttpServer http) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            http.stop(0);
            login.close();
            game.close();
        }
    }

    static Listeners start() throws IOException {
        return start(LOGIN_PORT, GAME_PORT, HTTP_PORT);
    }

    /** Ouvre les trois ports, ou aucun : le client ne doit pas parler à deux serveurs différents. */
    static Listeners start(int loginPort, int gamePort, int httpPort) throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ServerSocket login = new ServerSocket(loginPort, 5, loopback);
        ServerSocket game = null;
        HttpServer http;
        try {
            game = new ServerSocket(gamePort, 5, loopback);
            http = HttpServer.create(new InetSocketAddress(loopback, httpPort), 0);
        } catch (IOException e) {
            login.close();
            if (game != null) game.close();
            throw e;
        }
        http.createContext("/dofus/", Relay::serveFile);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.start();
        listen(login, "/ws/login");
        listen(game, "/ws/game");
        return new Listeners(login, game, http);
    }

    static void listen(ServerSocket listener, String path) {
        Thread.ofPlatform().daemon().start(() -> {
            while (true) {
                try {
                    Socket client = listener.accept();
                    Thread.ofVirtual().start(() -> relay(client, path));
                } catch (IOException e) {
                    // fermé par le relais lui-même quand il s'arrête : rien à signaler
                    if (!listener.isClosed()) log("Port closed", e);
                    return;
                }
            }
        });
    }

    static void relay(Socket client, String path) {
        try (client) {
            client.setTcpNoDelay(true);
            WebSocket remote = connect(client, path);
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
            log("Cannot connect to " + server + path, e);
        }
    }

    static WebSocket connect(Socket client, String path) {
        return HTTP.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .header("Origin", server)
                .buildAsync(URI.create(server.replaceFirst("^http", "ws") + path), new ToClient(client, path.equals("/ws/login")))
                .join();
    }

    /** Écrit dans la connexion du client ce que le serveur envoie. */
    static final class ToClient implements WebSocket.Listener {
        private final Socket client;
        private final boolean login;
        /** Début d'un message de connexion dont la fin n'est pas encore arrivée. */
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

        ToClient(Socket client, boolean login) {
            this.client = client;
            this.login = login;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket remote, ByteBuffer data, boolean last) {
            byte[] d = new byte[data.remaining()];
            data.get(d);
            try {
                client.getOutputStream().write(login ? completeMessages(d) : d);
                remote.request(1);
            } catch (IOException e) {
                remote.abort();
            }
            return null;
        }

        /** Messages complets reçus jusqu'ici, terminés par un octet nul. */
        private byte[] completeMessages(byte[] received) {
            ByteArrayOutputStream ready = new ByteArrayOutputStream();
            for (byte b : received) {
                if (b != 0) {
                    pending.write(b);
                } else {
                    ready.writeBytes(withRelayAddress(pending.toString(StandardCharsets.UTF_8))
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
            log("Connection to the server lost", error);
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

    /**
     * Remplace l'adresse du serveur de jeu par celle du relais. AXK : IP sur 8 caractères, port sur 3, puis ticket.
     * AYK : ip:port;ticket, en clair.
     */
    static String withRelayAddress(String message) {
        String ticket;
        if (message.startsWith("AXK") && message.length() > 14) ticket = message.substring(14);
        else if (message.startsWith("AYK")) ticket = message.substring(message.indexOf(';') + 1);
        else return message;
        return "AYK127.0.0.1:" + GAME_PORT + ";" + ticket;
    }

    static void serveFile(HttpExchange exchange) throws IOException {
        try (exchange) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(server + exchange.getRequestURI().getRawPath()))
                    .timeout(Duration.ofSeconds(30)).build();
            HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) log(response.statusCode() + " for " + request.uri());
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
            log("Cannot fetch file from " + server, e);
            throw e;
        }
    }

    static void log(String message, Throwable error) {
        StringWriter detail = new StringWriter();
        error.printStackTrace(new PrintWriter(detail));
        log(message + System.lineSeparator() + detail);
    }

    static synchronized void log(String message) {
        try {
            Files.write(LOG_FILE, List.of(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + message),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println(message);
        }
    }
}
